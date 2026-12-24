package de.jadenk.nexonet.node.ranks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.util.Http;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.protocol.Protocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * In-game ranks (LuckPerms groups) and the ranks of players. NexoNet is the source of truth:
 * every change is pushed to the bridge of every server and proxy, which applies it through the
 * LuckPerms API. Changes made in game with /lp come back as "pending" and need approval in the
 * panel – a compromised server must not be able to hand out permissions network-wide.
 */
public final class RankService {

    private static final Logger LOG = LoggerFactory.getLogger(RankService.class);

    /** One LuckPerms node, e.g. {@code prefix.100.&c[Admin]}, {@code group.vip} or {@code essentials.fly}. */
    public record RankNode(String key, boolean value, Map<String, String> contexts, Long expiry) {
    }

    public record Group(String name, List<RankNode> nodes, long updatedAt) {
    }

    public record Member(String uuid, String name, List<RankNode> nodes, long updatedAt) {
    }

    public record Pending(long id, String kind, String target, String label, List<RankNode> nodes, boolean deleted,
                          String service, long createdAt, boolean imported) {
    }

    private static final Pattern GROUP_NAME = Pattern.compile("[a-z0-9_\\-]{1,36}");
    private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern CONTEXT_VALUE = Pattern.compile("[A-Za-z0-9_\\-.]{1,64}");
    public static final Set<String> CONTEXT_KEYS = Set.of(Protocol.CONTEXT_TASK, Protocol.CONTEXT_SERVICE, "server", "world");
    private static final int MAX_NODES = 2000;

    private final Database db;
    private final AuditLog audit;
    private final SettingsService settings;
    /** LuckPerms version per connected service, null = no LuckPerms there. */
    private final Map<String, String> luckperms = new ConcurrentHashMap<>();
    /** Permissions each server's LuckPerms knows (registered by plugins or seen in checks) – for autocompletion. */
    private final Map<String, Set<String>> knownPermissions = new ConcurrentHashMap<>();
    private volatile Consumer<JsonNode> broadcaster = message -> { };
    private volatile Consumer<String> onPending = text -> { };
    private volatile Runnable onChange = () -> { };

    /** Called after every change of ranks or player ranks, e.g. to mirror them to Discord roles. */
    public void setOnChange(Runnable listener) {
        this.onChange = listener == null ? () -> { } : listener;
    }

    /** Called when a change from the game waits for approval in the panel. */
    public void setOnPending(Consumer<String> listener) {
        this.onPending = listener == null ? text -> { } : listener;
    }

    public RankService(Database db, AuditLog audit, SettingsService settings) {
        this.db = db;
        this.audit = audit;
        this.settings = settings;
        if (db.one("SELECT name FROM rank_groups WHERE name = 'default'", rs -> rs.getString(1)).isEmpty()) {
            db.update("INSERT INTO rank_groups (name, nodes, updated_at) VALUES ('default', '[]', ?)", System.currentTimeMillis());
        }
    }

    /** Where snapshots go: every bridge of every server and proxy. */
    public void setBroadcaster(Consumer<JsonNode> broadcaster) {
        this.broadcaster = broadcaster;
    }

    /* ---------------------------------------------------------------- reading */

    public List<Group> groups() {
        List<Group> groups = new ArrayList<>(db.query("SELECT name, nodes, updated_at FROM rank_groups", rs ->
                new Group(rs.getString(1), parseNodes(rs.getString(2)), rs.getLong(3))));
        groups.sort(Comparator.comparingInt((Group g) -> weight(g.nodes())).reversed().thenComparing(Group::name));
        return groups;
    }

    public Optional<Group> group(String name) {
        return db.one("SELECT name, nodes, updated_at FROM rank_groups WHERE name = ?", rs ->
                new Group(rs.getString(1), parseNodes(rs.getString(2)), rs.getLong(3)), name.toLowerCase(Locale.ROOT));
    }

    public List<Member> members() {
        return db.query("SELECT uuid, name, nodes, updated_at FROM rank_users ORDER BY name COLLATE NOCASE", rs ->
                new Member(rs.getString(1), rs.getString(2), parseNodes(rs.getString(3)), rs.getLong(4)));
    }

    public Optional<Member> member(String uuid) {
        return db.one("SELECT uuid, name, nodes, updated_at FROM rank_users WHERE uuid = ?", rs ->
                new Member(rs.getString(1), rs.getString(2), parseNodes(rs.getString(3)), rs.getLong(4)), uuid);
    }

    public List<Pending> pending() {
        return db.query("SELECT id, kind, target, label, nodes, deleted, service, created_at, imported FROM rank_pending "
                        + "ORDER BY created_at",
                rs -> new Pending(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5) == null ? List.of() : parseNodes(rs.getString(5)), rs.getInt(6) == 1,
                        rs.getString(7), rs.getLong(8), rs.getInt(9) == 1));
    }

    public Map<String, String> luckPermsStatus() {
        return new TreeMap<>(luckperms);
    }

    public boolean autoAccept() {
        return "true".equals(settings.get("ranks.acceptGameChanges"));
    }

    static int weight(List<RankNode> nodes) {
        for (RankNode node : nodes) {
            if (node.key().startsWith("weight.") && node.contexts().isEmpty()) {
                try {
                    return Integer.parseInt(node.key().substring("weight.".length()));
                } catch (NumberFormatException ignored) {
                    return 0;
                }
            }
        }
        return 0;
    }

    /* ---------------------------------------------------------------- writing */

    public Group saveGroup(String rawName, List<RankNode> nodes) {
        String name = groupName(rawName);
        List<RankNode> clean = validate(nodes);
        for (RankNode node : clean) {
            if (node.key().equalsIgnoreCase("group." + name)) {
                throw new IllegalArgumentException("Ein Rang kann nicht von sich selbst erben");
            }
        }
        long now = System.currentTimeMillis();
        db.update("INSERT INTO rank_groups (name, nodes, updated_at) VALUES (?, ?, ?) "
                + "ON CONFLICT(name) DO UPDATE SET nodes = excluded.nodes, updated_at = excluded.updated_at",
                name, Json.write(clean), now);
        broadcast();
        return new Group(name, clean, now);
    }

    /** What an import did (or would do): one entry per rank. */
    public record ImportEntry(String name, String source, String action, int nodes, int added, int removed,
                              List<String> warnings, String error) {
    }

    /**
     * Takes over ranks read from YAML. merge keeps a rank's existing entries and adds the file's (the file wins
     * where both set the same permission); replace makes the rank exactly what the file says. With dryRun nothing
     * is written. One broadcast at the end, so all servers get the whole import at once.
     */
    public List<ImportEntry> importGroups(List<RankYaml.Parsed> parsed, boolean replace, boolean dryRun) {
        Map<String, RankYaml.Parsed> byName = new LinkedHashMap<>();
        List<ImportEntry> result = new ArrayList<>();
        for (RankYaml.Parsed p : parsed) {
            String name;
            try {
                name = groupName(p.name());
            } catch (IllegalArgumentException e) {
                result.add(new ImportEntry(p.name(), p.source(), "error", 0, 0, 0, p.warnings(), e.getMessage()));
                continue;
            }
            RankYaml.Parsed previous = byName.put(name, p);
            if (previous != null) {
                List<RankNode> both = new ArrayList<>(previous.nodes());
                both.addAll(p.nodes());
                List<String> warnings = new ArrayList<>(previous.warnings());
                warnings.addAll(p.warnings());
                warnings.add("kommt in " + previous.source() + " und " + p.source() + " vor – zusammengeführt");
                byName.put(name, new RankYaml.Parsed(name, both, previous.source(), warnings));
            }
        }
        Map<String, List<RankNode>> toWrite = new LinkedHashMap<>();
        for (Map.Entry<String, RankYaml.Parsed> e : byName.entrySet()) {
            String name = e.getKey();
            RankYaml.Parsed p = e.getValue();
            List<String> warnings = new ArrayList<>(p.warnings());
            List<RankNode> incoming = new ArrayList<>();
            for (RankNode node : p.nodes()) {
                Map<String, String> contexts = new TreeMap<>(node.contexts() == null ? Map.of() : node.contexts());
                // LuckPerms writes server=global for "everywhere"
                contexts.entrySet().removeIf(c -> c.getKey().equals("server") && c.getValue().equalsIgnoreCase("global")
                        || c.getKey().equals("world") && c.getValue().equalsIgnoreCase("global"));
                RankNode clean = new RankNode(node.key(), node.value(), contexts, node.expiry());
                if (clean.key() != null && clean.key().equalsIgnoreCase("group." + name)) {
                    warnings.add("erbt von sich selbst – übersprungen");
                    continue;
                }
                try {
                    incoming.addAll(validate(List.of(clean)));
                } catch (IllegalArgumentException ex) {
                    warnings.add(ex.getMessage() + " – übersprungen");
                }
            }
            Optional<Group> existing = group(name);
            List<RankNode> current = existing.map(Group::nodes).orElse(List.of());
            List<RankNode> target;
            if (replace || existing.isEmpty()) {
                target = incoming;
            } else {
                // Single-value settings from the file win: weight, a prefix/suffix of the same priority, a meta key.
                java.util.Set<String> replaced = new java.util.HashSet<>();
                for (RankNode n : incoming) {
                    String slot = slot(n);
                    if (slot != null) {
                        replaced.add(slot);
                    }
                }
                Map<String, RankNode> merged = new LinkedHashMap<>();
                for (RankNode n : current) {
                    String slot = slot(n);
                    if (slot != null && replaced.contains(slot)) {
                        continue;
                    }
                    merged.put(n.key().toLowerCase(Locale.ROOT) + "|" + n.contexts(), n);
                }
                for (RankNode n : incoming) {
                    merged.put(n.key().toLowerCase(Locale.ROOT) + "|" + n.contexts(), n);
                }
                target = new ArrayList<>(merged.values());
            }
            String error = null;
            try {
                target = validate(target);
            } catch (IllegalArgumentException ex) {
                error = ex.getMessage();
            }
            java.util.Set<RankNode> before = new java.util.HashSet<>(current);
            java.util.Set<RankNode> after = new java.util.HashSet<>(target);
            int added = (int) target.stream().filter(n -> !before.contains(n)).count();
            int removed = (int) current.stream().filter(n -> !after.contains(n)).count();
            String action = error != null ? "error" : existing.isEmpty() ? "create"
                    : added == 0 && removed == 0 ? "unchanged" : "update";
            result.add(new ImportEntry(name, p.source(), action, target.size(), added, removed, warnings, error));
            if (error == null && !action.equals("unchanged")) {
                toWrite.put(name, target);
            }
        }
        if (!dryRun && !toWrite.isEmpty()) {
            long now = System.currentTimeMillis();
            for (Map.Entry<String, List<RankNode>> e : toWrite.entrySet()) {
                db.update("INSERT INTO rank_groups (name, nodes, updated_at) VALUES (?, ?, ?) "
                        + "ON CONFLICT(name) DO UPDATE SET nodes = excluded.nodes, updated_at = excluded.updated_at",
                        e.getKey(), Json.write(e.getValue()), now);
            }
            broadcast();
        }
        return result;
    }

    /** weight / prefix.P / suffix.P / meta.key (with contexts) – entries where a rank has one value; else null. */
    static String slot(RankNode n) {
        String key = n.key();
        String base = null;
        if (key.startsWith("weight.")) {
            base = "weight";
        } else if (key.startsWith("prefix.") || key.startsWith("suffix.")) {
            int dot = key.indexOf('.', 7);
            base = dot > 0 ? key.substring(0, dot) : null;
        } else if (key.startsWith("meta.")) {
            int dot = key.indexOf('.', 5);
            base = dot > 5 ? key.substring(0, dot) : null;
        }
        return base == null ? null : base.toLowerCase(Locale.ROOT) + "|" + n.contexts();
    }

    public void deleteGroup(String rawName) {
        String name = groupName(rawName);
        if (name.equals("default")) {
            throw new IllegalArgumentException("Der Rang „default“ gehört zu LuckPerms und kann nicht gelöscht werden");
        }
        db.update("DELETE FROM rank_groups WHERE name = ?", name);
        // Remove inheritance of the deleted rank everywhere, so nothing points into nowhere.
        String parent = "group." + name;
        for (Group group : groups()) {
            if (group.nodes().stream().anyMatch(n -> n.key().equals(parent))) {
                db.update("UPDATE rank_groups SET nodes = ? WHERE name = ?",
                        Json.write(group.nodes().stream().filter(n -> !n.key().equals(parent)).toList()), group.name());
            }
        }
        for (Member member : members()) {
            if (member.nodes().stream().anyMatch(n -> n.key().equals(parent))) {
                db.update("UPDATE rank_users SET nodes = ? WHERE uuid = ?",
                        Json.write(member.nodes().stream().filter(n -> !n.key().equals(parent)).toList()), member.uuid());
            }
        }
        broadcast();
    }

    public Member saveMember(String rawUuid, String rawName, List<RankNode> nodes) {
        String uuid = uuid(rawUuid);
        String name = rawName == null || rawName.isBlank() ? null : playerName(rawName);
        List<RankNode> clean = validate(nodes);
        long now = System.currentTimeMillis();
        db.update("INSERT INTO rank_users (uuid, name, nodes, updated_at) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT(uuid) DO UPDATE SET name = COALESCE(excluded.name, rank_users.name), nodes = excluded.nodes, "
                + "updated_at = excluded.updated_at", uuid, name, Json.write(clean), now);
        broadcast();
        return member(uuid).orElseThrow();
    }

    public void deleteMember(String rawUuid) {
        db.update("DELETE FROM rank_users WHERE uuid = ?", uuid(rawUuid));
        broadcast();
    }

    /* ---------------------------------------------------------------- bridges */

    public ObjectNode snapshot() {
        ObjectNode message = Json.object();
        message.put("t", Protocol.PERM_SYNC);
        ArrayNode groups = message.putArray("groups");
        for (Group group : groups()) {
            ObjectNode entry = groups.addObject();
            entry.put("name", group.name());
            entry.set("nodes", Json.toTree(group.nodes()));
        }
        ArrayNode users = message.putArray("users");
        for (Member member : members()) {
            ObjectNode entry = users.addObject();
            entry.put("uuid", member.uuid());
            if (member.name() != null) {
                entry.put("name", member.name());
            }
            entry.set("nodes", Json.toTree(member.nodes()));
        }
        // Ranks and players the panel decided against: servers take NexoNet's state for them (or remove them),
        // even where they existed before NexoNet managed them.
        ArrayNode forcedGroups = message.putArray("dropGroups");
        ArrayNode forcedUsers = message.putArray("dropUsers");
        db.query("SELECT kind, target FROM rank_forced", rs -> {
            (rs.getString(1).equals("group") ? forcedGroups : forcedUsers).add(rs.getString(2));
            return null;
        });
        return message;
    }

    public void broadcast() {
        try {
            broadcaster.accept(snapshot());
        } catch (RuntimeException e) {
            LOG.warn("Ränge konnten nicht verteilt werden: {}", e.getMessage());
        }
        try {
            onChange.run();
        } catch (RuntimeException e) {
            LOG.warn("Rang-Änderung nicht weitergegeben: {}", e.getMessage());
        }
    }

    public void bridgeDisconnected(String service) {
        luckperms.remove(service.toLowerCase(Locale.ROOT));
        knownPermissions.remove(service.toLowerCase(Locale.ROOT));
    }

    /** All permissions the servers know plus NexoNet's own, sorted – suggestions for the rank editor. */
    public java.util.SortedSet<String> knownPermissions(java.util.Collection<String> commandRules) {
        java.util.SortedSet<String> all = new java.util.TreeSet<>();
        knownPermissions.values().forEach(all::addAll);
        all.add(Protocol.PERM_MAINTENANCE_BYPASS);
        all.add(Protocol.PERM_HUB_COMMAND);
        all.add("nexonet.full.bypass");
        commandRules.forEach(command -> all.add(Protocol.PERM_COMMAND_PREFIX + command));
        return all;
    }

    /** Messages from a bridge – untrusted: they only ever become pending changes or a status. */
    public void onBridgeMessage(ServiceInfo service, JsonNode message) {
        String type = message.path("t").asText();
        if (type.equals(Protocol.PERM_STATUS)) {
            String version = message.path("luckperms").asText("");
            if (version.isBlank()) {
                luckperms.remove(service.name.toLowerCase(Locale.ROOT));
            } else {
                luckperms.put(service.name.toLowerCase(Locale.ROOT), version.length() > 40 ? version.substring(0, 40) : version);
            }
            if (message.path("known").isArray()) {
                Set<String> known = new java.util.HashSet<>();
                for (JsonNode permission : message.path("known")) {
                    String key = permission.asText("");
                    if (known.size() < 5000 && key.matches("[A-Za-z0-9_.\\-*:]{1,200}")) {
                        known.add(key);
                    }
                }
                knownPermissions.put(service.name.toLowerCase(Locale.ROOT), known);
            }
            return;
        }
        if (!type.equals(Protocol.PERM_CHANGE)) {
            return;
        }
        try {
            gameChange(service.name, message);
        } catch (IllegalArgumentException e) {
            LOG.warn("Ungültige Rang-Änderung von {} verworfen: {}", service.name, e.getMessage());
        }
    }

    private void gameChange(String service, JsonNode message) {
        String kind = message.path("kind").asText();
        boolean deleted = message.path("deleted").asBoolean(false);
        boolean imported = !deleted && message.path("import").asBoolean(false);
        List<RankNode> nodes = deleted ? List.of() : validate(readNodes(message.path("nodes")));
        String target;
        String label;
        List<RankNode> current;
        boolean exists;
        if (kind.equals("group")) {
            target = groupName(message.path("name").asText());
            label = target;
            Optional<Group> group = group(target);
            exists = group.isPresent();
            current = group.map(Group::nodes).orElse(List.of());
        } else if (kind.equals("user")) {
            target = uuid(message.path("uuid").asText());
            String name = message.path("userName").asText("");
            label = PLAYER_NAME.matcher(name).matches() ? name : target;
            Optional<Member> member = member(target);
            exists = member.isPresent();
            current = member.map(Member::nodes).orElse(List.of());
            // A player without any rank besides "default" is nothing to manage.
            if (!exists && (deleted || nodes.stream().allMatch(n -> n.key().equals("group.default")))) {
                return;
            }
        } else {
            throw new IllegalArgumentException("Unbekannte Art " + kind);
        }
        // LuckPerms lower-cases context values ("Lobby" comes back as "lobby"); keep NexoNet's spelling.
        nodes = alignContexts(nodes, current);
        // LuckPerms adds group.default to players on its own – that alone is no change.
        boolean unchanged = kind.equals("user")
                ? sameNodes(withoutDefault(current), withoutDefault(nodes))
                : sameNodes(current, nodes);
        if (deleted ? !exists : exists && unchanged) {
            return;
        }
        if (deleted && kind.equals("group") && target.equals("default")) {
            return;
        }
        List<RankNode> reported = nodes;
        if (pending().stream().anyMatch(p -> p.kind().equals(kind) && p.target().equals(target)
                && p.deleted() == deleted && sameNodes(p.nodes(), reported))) {
            return; // reported again after a reconnect – already waiting
        }
        if (autoAccept()) {
            apply(kind, target, label, nodes, deleted);
            audit.system("ranks.game." + kind, label, "von " + service + " automatisch übernommen");
            return;
        }
        db.update("INSERT INTO rank_pending (kind, target, label, nodes, deleted, service, created_at, imported) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT(kind, target) DO UPDATE SET label = excluded.label, nodes = excluded.nodes, "
                        + "deleted = excluded.deleted, service = excluded.service, created_at = excluded.created_at, "
                        + "imported = excluded.imported",
                kind, target, label, deleted ? null : Json.write(nodes), deleted ? 1 : 0, service, System.currentTimeMillis(),
                imported ? 1 : 0);
        LOG.info("Rang-Änderung aus dem Spiel ({} {}) von {} wartet auf Freigabe im Panel", kind, label, service);
        onPending.accept((imported ? "Import" : "Änderung") + " von " + (kind.equals("group") ? "Rang " : "Spieler ") + label
                + " auf " + service);
    }

    private void apply(String kind, String target, String label, List<RankNode> nodes, boolean deleted) {
        if (kind.equals("group")) {
            if (deleted) {
                deleteGroup(target);
            } else {
                saveGroup(target, nodes);
            }
        } else if (deleted) {
            deleteMember(target);
        } else {
            saveMember(target, label.equals(target) ? null : label, nodes);
        }
    }

    public Pending accept(long id) {
        Pending pending = pendingById(id);
        db.update("DELETE FROM rank_pending WHERE id = ?", id);
        apply(pending.kind(), pending.target(), pending.label(), pending.nodes(), pending.deleted());
        return pending;
    }

    /** Discards an in-game change; the next snapshot puts that server back to NexoNet's state. */
    public Pending reject(long id) {
        Pending pending = pendingById(id);
        db.update("DELETE FROM rank_pending WHERE id = ?", id);
        // Data that only exists on that server (created in game, or there before NexoNet): from now on the
        // servers follow NexoNet for it – they remove it, or overwrite it with NexoNet's version.
        boolean unknown = pending.kind().equals("group") ? group(pending.target()).isEmpty() : member(pending.target()).isEmpty();
        if (pending.imported() || unknown) {
            db.update("INSERT OR IGNORE INTO rank_forced (kind, target) VALUES (?, ?)", pending.kind(), pending.target());
        }
        broadcast();
        return pending;
    }

    private Pending pendingById(long id) {
        return pending().stream().filter(p -> p.id() == id).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Änderung nicht gefunden"));
    }

    /* ---------------------------------------------------------------- players */

    /** Resolves a player name to a UUID: online players first, then known members, then Mojang. */
    public Optional<Map<String, String>> lookup(String rawName, List<ServiceInfo> services) throws IOException {
        String name = playerName(rawName);
        for (ServiceInfo service : services) {
            for (ServiceInfo.PlayerInfo player : service.players) {
                if (player.name().equalsIgnoreCase(name)) {
                    return Optional.of(Map.of("uuid", player.uuid(), "name", player.name()));
                }
            }
        }
        for (Member member : members()) {
            if (name.equalsIgnoreCase(member.name())) {
                return Optional.of(Map.of("uuid", member.uuid(), "name", member.name()));
            }
        }
        JsonNode profile;
        try {
            profile = Http.getJson("https://api.mojang.com/users/profiles/minecraft/" + name);
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().contains("404")) {
                return Optional.empty();
            }
            throw e;
        } catch (RuntimeException e) {
            return Optional.empty(); // Mojang answers unknown names with an empty body
        }
        String id = profile == null ? "" : profile.path("id").asText("");
        if (id.length() != 32) {
            return Optional.empty();
        }
        String uuid = id.substring(0, 8) + "-" + id.substring(8, 12) + "-" + id.substring(12, 16) + "-"
                + id.substring(16, 20) + "-" + id.substring(20);
        return Optional.of(Map.of("uuid", uuid, "name", profile.path("name").asText(name)));
    }

    /* ---------------------------------------------------------------- validation */

    public static String groupName(String raw) {
        String name = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!GROUP_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Rang-Namen: 1–36 Zeichen aus a–z, 0–9, _ und -");
        }
        return name;
    }

    static String uuid(String raw) {
        String uuid = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!UUID.matcher(uuid).matches()) {
            throw new IllegalArgumentException("Ungültige UUID");
        }
        return uuid;
    }

    static String playerName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (!PLAYER_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Ungültiger Spielername");
        }
        return name;
    }

    public static List<RankNode> readNodes(JsonNode array) {
        List<RankNode> nodes = new ArrayList<>();
        if (array == null || !array.isArray()) {
            return nodes;
        }
        for (JsonNode entry : array) {
            Map<String, String> contexts = new TreeMap<>();
            entry.path("contexts").properties().forEach(e -> contexts.put(e.getKey(), e.getValue().asText()));
            JsonNode expiry = entry.get("expiry");
            nodes.add(new RankNode(entry.path("key").asText(""), entry.path("value").asBoolean(true), contexts,
                    expiry == null || expiry.isNull() || expiry.asLong(0) <= 0 ? null : expiry.asLong()));
        }
        return nodes;
    }

    private static List<RankNode> parseNodes(String json) {
        return readNodes(Json.tree(json));
    }

    /** Checks keys, contexts and expiry; drops duplicates and expired nodes. */
    public static List<RankNode> validate(List<RankNode> nodes) {
        if (nodes.size() > MAX_NODES) {
            throw new IllegalArgumentException("Höchstens " + MAX_NODES + " Einträge pro Rang");
        }
        long now = System.currentTimeMillis() / 1000;
        Map<String, RankNode> unique = new LinkedHashMap<>();
        for (RankNode node : nodes) {
            String raw = node.key() == null ? "" : node.key();
            // Prefixes and suffixes often end with a space ("&6[VIP] ") – keep it there.
            String key = raw.matches("(?s)(prefix|suffix|meta|displayname)\\..*") ? raw : raw.strip();
            if (key.isBlank() || key.length() > 300 || key.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
                throw new IllegalArgumentException("Ungültige Berechtigung: „" + key + "“");
            }
            if (key.startsWith("group.") && !GROUP_NAME.matcher(key.substring(6)).matches()) {
                throw new IllegalArgumentException("Ungültiger Rang in „" + key + "“");
            }
            Map<String, String> contexts = new TreeMap<>();
            if (node.contexts() != null) {
                node.contexts().forEach((k, v) -> {
                    if (!CONTEXT_KEYS.contains(k) || v == null || !CONTEXT_VALUE.matcher(v).matches()) {
                        throw new IllegalArgumentException("Ungültiger Kontext " + k + "=" + v);
                    }
                    contexts.put(k, v);
                });
            }
            Long expiry = node.expiry();
            if (expiry != null && expiry <= now) {
                continue;
            }
            unique.put(key + "|" + contexts, new RankNode(key, node.value(), contexts, expiry));
        }
        return new ArrayList<>(unique.values());
    }

    /** Gives incoming nodes the context spelling of matching existing nodes (compared case-insensitively). */
    static List<RankNode> alignContexts(List<RankNode> incoming, List<RankNode> current) {
        Map<String, Map<String, String>> spelling = new HashMap<>();
        for (RankNode node : current) {
            spelling.put(contextKey(node), node.contexts());
        }
        List<RankNode> result = new ArrayList<>(incoming.size());
        for (RankNode node : incoming) {
            Map<String, String> known = node.contexts().isEmpty() ? null : spelling.get(contextKey(node));
            result.add(known == null ? node : new RankNode(node.key(), node.value(), known, node.expiry()));
        }
        return result;
    }

    private static String contextKey(RankNode node) {
        return node.key() + "|" + new TreeMap<>(node.contexts()).toString().toLowerCase(Locale.ROOT);
    }

    private static List<RankNode> withoutDefault(List<RankNode> nodes) {
        return nodes.stream().filter(n -> !(n.key().equals("group.default") && n.contexts().isEmpty())).toList();
    }

    static boolean sameNodes(List<RankNode> a, List<RankNode> b) {
        Comparator<RankNode> order = Comparator.comparing(RankNode::key).thenComparing(n -> n.contexts().toString());
        List<RankNode> x = new ArrayList<>(a);
        List<RankNode> y = new ArrayList<>(b);
        x.sort(order);
        y.sort(order);
        return x.equals(y);
    }
}
