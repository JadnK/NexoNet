package de.jadenk.nexonet.node.discord;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.ranks.RankService;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.service.ServiceState;
import de.jadenk.nexonet.node.util.Ids;
import de.jadenk.nexonet.node.util.Json;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Discord connection of the network: players link their Minecraft account with {@code /mc-verify} in Discord and
 * {@code /dc-verify CODE} in the game, ranks become Discord roles (and chosen roles become ranks), and one message
 * in a channel shows the network status.
 */
public final class DiscordService {
    private static final Logger LOG = LoggerFactory.getLogger(DiscordService.class);
    public static final String COMMAND = "mc-verify";
    static final long CODE_TTL_MILLIS = TimeUnit.MINUTES.toMillis(5);
    private static final Pattern SNOWFLAKE = Pattern.compile("\\d{5,25}");
    private static final Pattern CODE = Pattern.compile("[A-Z0-9]{6}");

    public enum Direction { TO_DISCORD, FROM_DISCORD, BOTH }

    /** One rank ↔ role pair. */
    public record Mapping(String group, String role, Direction direction) {
    }

    public record Link(String uuid, String name, String discordId, String discordName, long linkedAt) {
    }

    record PendingCode(String discordId, String discordName, long expiresAt) {
    }

    public record Status(boolean enabled, boolean tokenSet, boolean connected, String state, String bot,
                         String guild, String guildName, boolean membersIntent, boolean commandRegistered,
                         String statusChannel, List<Mapping> mappings, String lastError, int links, boolean contentIntent) {
    }

    public record Settings(String token, String guild, String statusChannel, boolean enabled, List<Mapping> mappings) {
    }

    private final HeadServices s;
    private final String apiBase;
    private final Map<String, PendingCode> codes = new ConcurrentHashMap<>();
    private final Map<String, List<Long>> attempts = new ConcurrentHashMap<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-discord");
        thread.setDaemon(true);
        return thread;
    });

    private volatile DiscordClient client;
    private volatile boolean connected;
    private volatile String state = "Aus";
    private volatile String bot = "";
    private volatile String guildName = "";
    private volatile boolean commandRegistered;
    private volatile String lastError = "";
    private volatile ScheduledFuture<?> pendingResync;
    private final BotFeatures features;

    public DiscordService(HeadServices s) {
        this(s, System.getProperty("nexonet.discord.api", "https://discord.com/api/v10"));
    }

    DiscordService(HeadServices s, String apiBase) {
        this.s = s;
        this.apiBase = apiBase;
        this.features = new BotFeatures(s.settings(), s.db(), () -> client, this::guild, worker, new FeatureRuntime.Network() {
            @Override
            public int players() {
                return s.services() == null ? 0 : s.services().onlinePlayers();
            }

            @Override
            public int services() {
                return s.services() == null ? 0 : (int) s.services().list().stream()
                        .filter(i -> i.state == de.jadenk.nexonet.node.service.ServiceState.RUNNING).count();
            }

            @Override
            public Map<String, List<String>> playersByServer() {
                Map<String, List<String>> out = new java.util.TreeMap<>();
                if (s.services() == null) return out;
                for (var info : s.services().list()) {
                    if (info.environment != null && info.environment.proxy()) continue;
                    if (info.players == null || info.players.isEmpty()) continue;
                    out.put(info.name, info.players.stream().map(p -> p.name()).sorted().toList());
                }
                return out;
            }
        });
    }

    /* ---------------------------------------------------------------- lifecycle and settings */

    public synchronized void start() {
        worker.scheduleWithFixedDelay(() -> guard(this::resyncAll), 2, 5, TimeUnit.MINUTES);
        worker.scheduleWithFixedDelay(() -> guard(this::updateStatusMessage), 20, 60, TimeUnit.SECONDS);
        worker.scheduleWithFixedDelay(this::dropExpiredCodes, 1, 1, TimeUnit.MINUTES);
        if (s.ranks() != null) s.ranks().setOnChange(this::scheduleResync);
        reconnect();
    }

    public synchronized void stop() {
        DiscordClient old = client;
        client = null;
        if (old != null) old.stop();
        worker.shutdownNow();
    }

    private synchronized void reconnect() {
        DiscordClient old = client;
        client = null;
        if (old != null) old.stop();
        connected = false;
        commandRegistered = false;
        String token = s.settings().get("discord.token");
        if (!s.settings().bool("discord.enabled") || token.isBlank()) {
            state = token.isBlank() ? "Kein Bot-Token" : "Aus";
            return;
        }
        state = "Verbinde …";
        DiscordClient created = new DiscordClient(token, apiBase, new DiscordClient.Listener() {
            @Override
            public void ready(String applicationId, String botName) {
                bot = botName;
                runLater(() -> onReady(applicationId));
            }

            @Override
            public void dispatch(String type, JsonNode data) {
                if (type.equals("INTERACTION_CREATE")) {
                    runLater(() -> guard(() -> onInteraction(data)));
                } else if (type.equals("GUILD_MEMBER_UPDATE")) {
                    runLater(() -> guard(() -> onMemberUpdate(data)));
                    runLater(() -> guard(() -> features.runtime.onMemberUpdate(data)));
                } else if (type.equals("GUILD_MEMBER_ADD")) {
                    runLater(() -> guard(() -> features.onMemberAdd(data)));
                    runLater(() -> guard(() -> features.runtime.onMemberAdd(data)));
                } else if (type.equals("GUILD_MEMBER_REMOVE")) {
                    runLater(() -> guard(() -> features.onMemberRemove(data)));
                    runLater(() -> guard(() -> features.runtime.onMemberRemove(data)));
                } else {
                    FeatureRuntime rt = features.runtime;
                    switch (type) {
                        case "MESSAGE_CREATE" -> runLater(() -> guard(() -> rt.onMessage(data)));
                        case "MESSAGE_UPDATE" -> runLater(() -> guard(() -> rt.onMessageUpdate(data)));
                        case "MESSAGE_DELETE" -> runLater(() -> guard(() -> rt.onMessageDelete(data)));
                        case "GUILD_BAN_ADD" -> runLater(() -> guard(() -> rt.onBan(data, true)));
                        case "GUILD_BAN_REMOVE" -> runLater(() -> guard(() -> rt.onBan(data, false)));
                        case "VOICE_STATE_UPDATE" -> runLater(() -> guard(() -> rt.onVoiceState(data)));
                        case "CHANNEL_CREATE" -> runLater(() -> guard(() -> rt.onChannel(data, true)));
                        case "CHANNEL_DELETE" -> runLater(() -> guard(() -> rt.onChannel(data, false)));
                        case "GUILD_CREATE" -> runLater(() -> guard(() -> rt.onGuildCreate(data)));
                        default -> { }
                    }
                }
            }

            @Override
            public void status(String text, boolean isConnected) {
                connected = isConnected;
                state = text;
            }
        });
        client = created;
        created.start();
    }

    private void runLater(Runnable task) {
        try {
            worker.execute(task);
        } catch (RuntimeException ignored) {
            // stopped
        }
    }

    /** Saves the settings; an empty token keeps the stored one. Reconnects the bot. */
    public synchronized void configure(Settings settings) {
        String guild = settings.guild() == null ? "" : settings.guild().trim();
        String channel = settings.statusChannel() == null ? "" : settings.statusChannel().trim();
        if (!guild.isEmpty() && !SNOWFLAKE.matcher(guild).matches()) {
            throw new IllegalArgumentException("Die Server-ID besteht nur aus Ziffern");
        }
        if (!channel.isEmpty() && !SNOWFLAKE.matcher(channel).matches()) {
            throw new IllegalArgumentException("Die Kanal-ID besteht nur aus Ziffern");
        }
        if (settings.enabled() && guild.isEmpty()) {
            throw new IllegalArgumentException("Ohne Server-ID kann der Bot nicht arbeiten");
        }
        List<Mapping> clean = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Mapping mapping : settings.mappings() == null ? List.<Mapping>of() : settings.mappings()) {
            String group = RankService.groupName(mapping.group());
            String role = mapping.role() == null ? "" : mapping.role().trim();
            if (!SNOWFLAKE.matcher(role).matches()) throw new IllegalArgumentException("Ungültige Rollen-ID für " + group);
            if (!seen.add(group + "|" + role)) continue;
            clean.add(new Mapping(group, role, mapping.direction() == null ? Direction.TO_DISCORD : mapping.direction()));
        }
        if (clean.size() > 100) throw new IllegalArgumentException("Höchstens 100 Zuordnungen");
        String token = settings.token() == null ? "" : settings.token().trim();
        if (!token.isEmpty()) {
            if (token.length() < 50 || token.length() > 100 || !token.matches("[A-Za-z0-9_.\\-]+")) {
                throw new IllegalArgumentException("Das sieht nicht nach einem Bot-Token aus");
            }
        }
        if (settings.enabled() && token.isEmpty() && s.settings().get("discord.token").isBlank()) {
            throw new IllegalArgumentException("Ohne Bot-Token kann der Bot nicht arbeiten");
        }
        if (!token.isEmpty()) s.settings().set("discord.token", token);
        if (!guild.equals(s.settings().get("discord.guild")) || !channel.equals(s.settings().get("discord.statusChannel"))) {
            s.settings().remove("discord.statusMessage");
        }
        s.settings().set("discord.guild", guild);
        s.settings().set("discord.statusChannel", channel);
        s.settings().set("discord.enabled", Boolean.toString(settings.enabled()));
        s.settings().set("discord.roles", Json.write(clean));
        lastError = "";
        guildName = "";
        reconnect();
        scheduleResync();
        s.services().refreshProxies();
    }

    public synchronized void removeToken() {
        s.settings().remove("discord.token");
        s.settings().set("discord.enabled", "false");
        reconnect();
        s.services().refreshProxies();
    }

    public boolean active() {
        return s.settings().bool("discord.enabled") && !s.settings().get("discord.token").isBlank();
    }

    public List<Mapping> mappings() {
        String raw = s.settings().get("discord.roles");
        if (raw.isBlank()) return List.of();
        try {
            return Json.read(raw, new TypeReference<List<Mapping>>() { });
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    public Status status() {
        DiscordClient c = client;
        return new Status(s.settings().bool("discord.enabled"), !s.settings().get("discord.token").isBlank(), connected,
                state, bot, s.settings().get("discord.guild"), guildName,
                c == null || c.membersIntent(), commandRegistered, s.settings().get("discord.statusChannel"),
                mappings(), lastError, links().size(), c == null || c.contentIntent());
    }

    /* ---------------------------------------------------------------- guild data for the panel */

    public List<Map<String, Object>> roles() throws IOException {
        DiscordClient c = requireClient();
        List<Map<String, Object>> roles = new ArrayList<>();
        for (JsonNode role : c.get("/guilds/" + guild() + "/roles")) {
            if (role.path("managed").asBoolean(false) || role.path("id").asText().equals(guild())) continue;
            roles.add(Map.of("id", role.path("id").asText(), "name", role.path("name").asText(),
                    "color", role.path("color").asInt(0), "position", role.path("position").asInt(0)));
        }
        roles.sort((a, b) -> Integer.compare((int) b.get("position"), (int) a.get("position")));
        return roles;
    }

    public List<Map<String, Object>> channels() throws IOException {
        DiscordClient c = requireClient();
        List<Map<String, Object>> channels = new ArrayList<>();
        for (JsonNode channel : c.get("/guilds/" + guild() + "/channels")) {
            int type = channel.path("type").asInt(-1);
            if (type != 0 && type != 5 && type != 4 && type != 2) continue; // text, announcement, categories, voice
            channels.add(Map.of("id", channel.path("id").asText(), "name", channel.path("name").asText(),
                    "position", channel.path("position").asInt(0), "type", type == 4 ? "category" : type == 2 ? "voice" : "text",
                    "parent", channel.path("parent_id").asText("")));
        }
        channels.sort((a, b) -> Integer.compare((int) a.get("position"), (int) b.get("position")));
        return channels;
    }

    /* ---------------------------------------------------------------- bot features (Discord → Bot) */

    public BotConfig botConfig() {
        return features.copy();
    }

    public BotConfig saveBotConfig(BotConfig config) {
        return features.save(config);
    }

    public String publish(String kind, String id) throws IOException {
        return features.publish(kind, id);
    }

    public void testWelcome(String kind) throws IOException {
        features.testWelcome(kind);
    }

    public List<BotFeatures.Ticket> tickets(int limit) {
        return features.tickets(limit);
    }

    public Optional<String> ticketTranscript(long id) {
        return features.transcript(id);
    }

    public com.fasterxml.jackson.databind.node.ObjectNode featureCatalog() {
        return FeatureCatalog.describe();
    }

    /** Whether Discord sends message texts (needed for auto-mod and friends). */
    public boolean contentIntent() {
        DiscordClient c = client;
        return c == null || c.contentIntent();
    }

    private DiscordClient requireClient() throws IOException {
        DiscordClient c = client;
        if (c == null) throw new IOException("Der Discord-Bot ist nicht aktiv");
        return c;
    }

    private String guild() {
        return s.settings().get("discord.guild");
    }

    /* ---------------------------------------------------------------- gateway events */

    private void onReady(String applicationId) {
        DiscordClient c = client;
        if (c == null) return;
        try {
            guildName = c.get("/guilds/" + guild()).path("name").asText("");
        } catch (IOException e) {
            lastError = "Server " + guild() + " nicht erreichbar – ist der Bot dort eingeladen? (" + e.getMessage() + ")";
            return;
        }
        try {
            // creates or updates only this one guild command; the bot's other commands stay as they are
            ObjectNode command = Json.object()
                    .put("name", COMMAND)
                    .put("description", "Verknüpft deinen Minecraft-Account mit Discord")
                    .put("type", 1);
            c.post("/applications/" + applicationId + "/guilds/" + guild() + "/commands", command);
            commandRegistered = true;
        } catch (IOException e) {
            lastError = "/" + COMMAND + " konnte nicht angelegt werden: " + e.getMessage()
                    + " – den Bot mit dem Scope „applications.commands“ einladen";
        }
        scheduleResync();
        guard(this::updateStatusMessage);
        guard(() -> features.onReady(applicationId, guildName));
    }

    void onInteraction(JsonNode d) throws IOException {
        if (d.path("type").asInt() != 2 || !COMMAND.equals(d.path("data").path("name").asText())) {
            features.onInteraction(d); // buttons, forms and own commands of the panel; anything else: not ours
            return;
        }
        String reply;
        if (!guild().equals(d.path("guild_id").asText())) {
            reply = "Dieser Befehl funktioniert nur auf dem Discord-Server des Netzwerks.";
        } else {
            JsonNode user = d.path("member").path("user");
            String discordId = user.path("id").asText();
            // shown in the game as MiniMessage: no tags from Discord
            String discordName = user.path("username").asText(discordId).replaceAll("[^A-Za-z0-9_.]", "");
            if (discordName.isEmpty()) discordName = discordId;
            String code = newCode(discordId, discordName);
            reply = linkByDiscord(discordId)
                    .map(l -> "Du bist mit **" + l.name() + "** verknüpft. Mit dem neuen Code verknüpfst du neu.\n")
                    .orElse("")
                    + "Gib auf dem Minecraft-Server ein:\n```\n/dc-verify " + code + "\n```Der Code gilt 5 Minuten.";
        }
        ObjectNode response = Json.object().put("type", 4);
        response.putObject("data").put("content", reply).put("flags", 64); // only the user sees it
        requireClient().post("/interactions/" + d.path("id").asText() + "/" + d.path("token").asText() + "/callback", response);
    }

    private void onMemberUpdate(JsonNode d) throws IOException {
        if (!guild().equals(d.path("guild_id").asText())) return;
        Optional<Link> link = linkByDiscord(d.path("user").path("id").asText());
        if (link.isPresent()) sync(link.get());
    }

    /* ---------------------------------------------------------------- linking */

    String newCode(String discordId, String discordName) {
        codes.values().removeIf(code -> code.discordId().equals(discordId));
        String code;
        do {
            code = Ids.readableCode(6).replace("-", "");
        } while (codes.containsKey(code));
        codes.put(code, new PendingCode(discordId, discordName, System.currentTimeMillis() + CODE_TTL_MILLIS));
        return code;
    }

    private void dropExpiredCodes() {
        long now = System.currentTimeMillis();
        codes.values().removeIf(code -> code.expiresAt() < now);
        attempts.values().forEach(list -> {
            synchronized (list) {
                list.removeIf(at -> at < now - 60_000);
            }
        });
        attempts.values().removeIf(List::isEmpty);
    }

    /** {@code /dc-verify CODE} from a proxy. Returns the text for the player (MiniMessage). */
    public String verify(String rawUuid, String name, String rawCode) {
        if (!active()) return "<red>Die Discord-Verknüpfung ist auf diesem Netzwerk nicht eingerichtet.";
        String uuid = rawUuid == null ? "" : rawUuid.trim().toLowerCase(Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || name == null || !name.matches("[A-Za-z0-9_.*\\-]{1,32}")) {
            return "<red>Verknüpfung nicht möglich.";
        }
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT).replace("-", "");
        if (code.isEmpty()) {
            return linkByUuid(uuid).map(l -> "<gray>Du bist mit Discord <white>" + l.discordName()
                            + "<gray> verknüpft. Neu verknüpfen: <white>/mc-verify<gray> in Discord.")
                    .orElse("<gray>Schreib <white>/mc-verify<gray> auf unserem Discord-Server und gib dann hier "
                            + "<white>/dc-verify CODE<gray> ein.");
        }
        List<Long> tries = attempts.computeIfAbsent(uuid, k -> new ArrayList<>());
        synchronized (tries) {
            long now = System.currentTimeMillis();
            tries.removeIf(at -> at < now - 60_000);
            if (tries.size() >= 5) return "<red>Zu viele Versuche. Warte eine Minute.";
            tries.add(now);
        }
        PendingCode pending = CODE.matcher(code).matches() ? codes.get(code) : null;
        if (pending == null || pending.expiresAt() < System.currentTimeMillis()) {
            if (pending != null) codes.remove(code);
            return "<red>Der Code ist ungültig oder abgelaufen. Hol dir mit <white>/mc-verify<red> in Discord einen neuen.";
        }
        if (!codes.remove(code, pending)) {
            return "<red>Der Code wurde gerade schon benutzt.";
        }
        // one Discord account per Minecraft account and the other way round: a new link replaces the old one
        s.db().update("DELETE FROM discord_links WHERE discord_id = ? AND uuid <> ?", pending.discordId(), uuid);
        if (linkByUuid(uuid).filter(l -> !l.discordId().equals(pending.discordId())).isPresent()) {
            s.db().update("DELETE FROM discord_sync WHERE uuid = ?", uuid);
            s.db().update("DELETE FROM discord_state WHERE uuid = ?", uuid);
        }
        s.db().update("INSERT INTO discord_links (uuid, name, discord_id, discord_name, linked_at) VALUES (?, ?, ?, ?, ?) "
                        + "ON CONFLICT(uuid) DO UPDATE SET name = excluded.name, discord_id = excluded.discord_id, "
                        + "discord_name = excluded.discord_name, linked_at = excluded.linked_at",
                uuid, name, pending.discordId(), pending.discordName(), System.currentTimeMillis());
        s.audit().system("discord.link", name, "Discord " + pending.discordName() + " (" + pending.discordId() + ")");
        runLater(() -> linkByUuid(uuid).ifPresent(link -> guard(() -> sync(link))));
        return "<green>Verknüpft mit Discord <white>" + pending.discordName() + "<green>. Deine Rollen werden übernommen.";
    }

    public List<Link> links() {
        return s.db().query("SELECT uuid, name, discord_id, discord_name, linked_at FROM discord_links ORDER BY name COLLATE NOCASE",
                rs -> new Link(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5)));
    }

    public Optional<Link> linkByUuid(String uuid) {
        return s.db().one("SELECT uuid, name, discord_id, discord_name, linked_at FROM discord_links WHERE uuid = ?",
                rs -> new Link(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5)), uuid);
    }

    Optional<Link> linkByDiscord(String discordId) {
        return s.db().one("SELECT uuid, name, discord_id, discord_name, linked_at FROM discord_links WHERE discord_id = ?",
                rs -> new Link(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5)), discordId);
    }

    /** Removes a link. Ranks that only came from Discord roles are taken back; Discord roles stay as they are. */
    public void unlink(String uuid) {
        Link link = linkByUuid(uuid).orElseThrow(() -> new IllegalArgumentException("Keine Verknüpfung für diesen Spieler"));
        Set<String> granted = new HashSet<>(s.db().query("SELECT grp FROM discord_sync WHERE uuid = ?", rs -> rs.getString(1), uuid));
        Set<String> remove = new HashSet<>();
        for (Mapping mapping : mappings()) {
            if (mapping.direction() == Direction.FROM_DISCORD && granted.contains(mapping.group())) remove.add(mapping.group());
        }
        s.db().update("DELETE FROM discord_links WHERE uuid = ?", uuid);
        if (!remove.isEmpty()) changeGroups(uuid, link.name(), Set.of(), remove);
    }

    /* ---------------------------------------------------------------- rank ↔ role sync */

    private void scheduleResync() {
        ScheduledFuture<?> previous = pendingResync;
        if (previous != null && !previous.isDone()) return;
        try {
            pendingResync = worker.schedule(() -> guard(this::resyncAll), 3, TimeUnit.SECONDS);
        } catch (RuntimeException ignored) {
            // stopped
        }
    }

    void resyncAll() throws IOException {
        if (client == null || !connected || mappings().isEmpty()) return;
        for (Link link : links()) {
            try {
                sync(link);
            } catch (DiscordClient.DiscordException e) {
                if (e.status() == 401) throw e;
                lastError = link.name() + ": " + e.getMessage() + hint(e);
            }
        }
    }

    private static String hint(DiscordClient.DiscordException e) {
        return e.status() == 403
                ? " – der Bot braucht „Rollen verwalten“ und seine Rolle muss über den zugeordneten Rollen stehen" : "";
    }

    /**
     * Passes on what changed since the last sync – a rank given or taken in the game, a role given or taken in
     * Discord – and nothing else. A role someone gives by hand in Discord stays, even when the player does not have
     * the matching rank in the game, and the other way round.
     */
    void sync(Link link) throws IOException {
        List<Mapping> mappings = mappings();
        DiscordClient c = client;
        if (c == null || mappings.isEmpty()) return;
        JsonNode member;
        try {
            member = c.get("/guilds/" + guild() + "/members/" + link.discordId());
        } catch (DiscordClient.DiscordException e) {
            if (e.status() == 404) return; // left the server: nothing to mirror
            throw e;
        }
        Set<String> roles = new HashSet<>();
        member.path("roles").forEach(r -> roles.add(r.asText()));
        Set<String> granted = new HashSet<>(s.db().query("SELECT grp FROM discord_sync WHERE uuid = ?",
                rs -> rs.getString(1), link.uuid()));
        Set<String> lastGroups = new HashSet<>(s.db().query(
                "SELECT value FROM discord_state WHERE uuid = ? AND kind = 'group'", rs -> rs.getString(1), link.uuid()));
        Set<String> lastRoles = new HashSet<>(s.db().query(
                "SELECT value FROM discord_state WHERE uuid = ? AND kind = 'role'", rs -> rs.getString(1), link.uuid()));
        // only ranks the player was given himself: an owner who inherits "bürger" does not get the bürger role
        Set<String> direct = directGroups(link.uuid());
        Set<String> held = direct.isEmpty() ? Set.of("default") : direct;
        Plan plan = plan(mappings, roles, held, direct, lastGroups, lastRoles, granted);

        String base = "/guilds/" + guild() + "/members/" + link.discordId() + "/roles/";
        for (String role : plan.addRoles()) c.put(base + role);
        for (String role : plan.removeRoles()) c.delete(base + role);
        if (!plan.addGroups().isEmpty() || !plan.removeGroups().isEmpty()) {
            changeGroups(link.uuid(), link.name(), plan.addGroups(), plan.removeGroups());
            s.audit().system("discord.ranks", link.name(), String.join(" ", plan.addGroups().stream().map(g -> "+" + g).toList())
                    + " " + String.join(" ", plan.removeGroups().stream().map(g -> "-" + g).toList()));
        }
        for (String group : plan.mark()) {
            s.db().update("INSERT OR IGNORE INTO discord_sync (uuid, grp) VALUES (?, ?)", link.uuid(), group);
        }
        for (String group : plan.unmark()) {
            s.db().update("DELETE FROM discord_sync WHERE uuid = ? AND grp = ?", link.uuid(), group);
        }
        // remember both sides as they are now, so the next sync only sees what changes from here on
        Set<String> nowGroups = new HashSet<>(held);
        nowGroups.addAll(plan.addGroups());
        nowGroups.removeAll(plan.removeGroups());
        Set<String> nowRoles = new HashSet<>(roles);
        nowRoles.addAll(plan.addRoles());
        nowRoles.removeAll(plan.removeRoles());
        Set<String> mappedGroups = new HashSet<>();
        Set<String> mappedRoles = new HashSet<>();
        mappings.forEach(m -> {
            mappedGroups.add(m.group());
            mappedRoles.add(m.role());
        });
        nowGroups.retainAll(mappedGroups);
        nowRoles.retainAll(mappedRoles);
        s.db().update("DELETE FROM discord_state WHERE uuid = ?", link.uuid());
        for (String group : nowGroups) {
            s.db().update("INSERT OR IGNORE INTO discord_state (uuid, kind, value) VALUES (?, 'group', ?)", link.uuid(), group);
        }
        for (String role : nowRoles) {
            s.db().update("INSERT OR IGNORE INTO discord_state (uuid, kind, value) VALUES (?, 'role', ?)", link.uuid(), role);
        }
    }

    record Plan(Set<String> addRoles, Set<String> removeRoles, Set<String> addGroups, Set<String> removeGroups,
                Set<String> mark, Set<String> unmark) {
    }

    /**
     * What to pass on for one player. {@code lastGroups}/{@code lastRoles}: both sides at the last sync (empty for a
     * new link, so linking only adds). {@code granted}: ranks that came from a Discord role.
     */
    static Plan plan(List<Mapping> mappings, Set<String> roles, Set<String> held, Set<String> direct,
                     Set<String> lastGroups, Set<String> lastRoles, Set<String> granted) {
        Set<String> addGroups = new LinkedHashSet<>();
        Set<String> removeGroups = new LinkedHashSet<>();
        Set<String> addRoles = new LinkedHashSet<>();
        Set<String> removeRoles = new LinkedHashSet<>();
        Set<String> mark = new HashSet<>();
        Set<String> unmark = new HashSet<>();
        for (Mapping m : mappings) {
            boolean hasRole = roles.contains(m.role());
            boolean hasGroup = held.contains(m.group());
            boolean rankGiven = hasGroup && !lastGroups.contains(m.group());
            boolean rankTaken = !hasGroup && lastGroups.contains(m.group());
            boolean roleGiven = hasRole && !lastRoles.contains(m.role());
            boolean roleTaken = !hasRole && lastRoles.contains(m.role());
            boolean toDiscord = m.direction() != Direction.FROM_DISCORD;
            boolean fromDiscord = m.direction() != Direction.TO_DISCORD;
            if (toDiscord && rankGiven && !hasRole) addRoles.add(m.role());
            if (toDiscord && rankTaken && hasRole && !roleGiven) removeRoles.add(m.role());
            if (fromDiscord && roleGiven && !hasGroup && !rankTaken) {
                addGroups.add(m.group());
                mark.add(m.group());
            }
            if (fromDiscord && roleTaken && hasGroup && !rankGiven && direct.contains(m.group())
                    // one-way: only a rank that came from Discord goes again; both ways: the rank follows the role
                    && (m.direction() == Direction.BOTH || granted.contains(m.group()))) {
                removeGroups.add(m.group());
                unmark.add(m.group());
            }
            if (!hasGroup && granted.contains(m.group())) unmark.add(m.group());
        }
        // what one mapping adds is never taken away by another
        removeRoles.removeAll(addRoles);
        removeGroups.removeAll(addGroups);
        unmark.removeAll(mark);
        return new Plan(addRoles, removeRoles, addGroups, removeGroups, mark, unmark);
    }

    private void changeGroups(String uuid, String name, Set<String> add, Set<String> remove) {
        RankService ranks = s.ranks();
        List<RankService.RankNode> nodes = new ArrayList<>(ranks.member(uuid).map(RankService.Member::nodes).orElse(List.of()));
        nodes.removeIf(n -> n.contexts().isEmpty() && n.key().startsWith("group.")
                && remove.contains(n.key().substring("group.".length())));
        for (String group : add) {
            if (ranks.group(group).isEmpty()) continue; // a rank deleted in the meantime is not created again
            nodes.add(new RankService.RankNode("group." + group, true, Map.of(), null));
        }
        ranks.saveMember(uuid, name, nodes);
    }

    /** Ranks a player holds directly, everywhere and not expired. */
    private Set<String> directGroups(String uuid) {
        long now = System.currentTimeMillis() / 1000;
        Set<String> groups = new HashSet<>();
        s.ranks().member(uuid).ifPresent(member -> member.nodes().forEach(n -> {
            if (n.value() && n.contexts().isEmpty() && n.key().startsWith("group.")
                    && (n.expiry() == null || n.expiry() > now)) {
                groups.add(n.key().substring("group.".length()));
            }
        }));
        return groups;
    }

    /* ---------------------------------------------------------------- status message */

    void updateStatusMessage() throws IOException {
        DiscordClient c = client;
        String channel = s.settings().get("discord.statusChannel");
        if (c == null || !connected || channel.isBlank()) return;
        ObjectNode body = Json.object().put("content", "");
        ArrayNode embeds = body.putArray("embeds");
        embeds.add(statusEmbed());
        String message = s.settings().get("discord.statusMessage");
        if (!message.isBlank()) {
            try {
                c.patch("/channels/" + channel + "/messages/" + message, body);
                return;
            } catch (DiscordClient.DiscordException e) {
                if (e.status() != 404) {
                    lastError = "Status-Nachricht: " + e.getMessage();
                    return;
                }
                // deleted: post a new one
            }
        }
        try {
            JsonNode created = c.post("/channels/" + channel + "/messages", body);
            s.settings().set("discord.statusMessage", created.path("id").asText());
        } catch (DiscordClient.DiscordException e) {
            lastError = "Status-Kanal: " + e.getMessage()
                    + (e.status() == 403 ? " – der Bot braucht dort „Nachrichten senden“ und „Links einbetten“" : "");
        }
    }

    ObjectNode statusEmbed() {
        List<ServiceInfo> all = s.services().list();
        List<ServiceInfo> running = all.stream()
                .filter(i -> !i.proxy() && !i.standalone && i.state == ServiceState.RUNNING)
                .toList();
        boolean anyProxy = all.stream().anyMatch(i -> i.proxy() && i.state == ServiceState.RUNNING);
        boolean maintenance = de.jadenk.nexonet.node.scheduler.MaintenanceSchedule
                .parse(s.settings().get("network.maintenanceSchedule")).active(Instant.now());
        int online = s.services().onlinePlayers();
        int max = s.settings().integer("network.maxPlayers", 500);
        ObjectNode embed = Json.object();
        String name = s.settings().get("network.name");
        embed.put("title", name.isBlank() ? "Netzwerk-Status" : name);
        String headline = !anyProxy ? "🔴 Offline" : maintenance ? "🟠 Wartungsarbeiten" : "🟢 Online";
        embed.put("description", "**" + headline + "**\n" + online + " / " + max + " Spieler online");
        embed.put("color", !anyProxy ? 0xD4523F : maintenance ? 0xE3B23C : 0x4FB36A);
        ArrayNode fields = embed.putArray("fields");
        running.stream().limit(24).forEach(info -> fields.addObject()
                .put("name", info.name)
                .put("value", info.onlinePlayers + (info.maxPlayers > 0 ? " / " + info.maxPlayers : "") + " Spieler")
                .put("inline", true));
        if (running.size() > 24) {
            fields.addObject().put("name", "…").put("value", "und " + (running.size() - 24) + " weitere").put("inline", true);
        }
        embed.putObject("footer").put("text", "Aktualisiert");
        embed.put("timestamp", Instant.now().toString());
        return embed;
    }

    /* ---------------------------------------------------------------- helpers */

    interface Work {
        void run() throws IOException;
    }

    private void guard(Work work) {
        try {
            work.run();
        } catch (DiscordClient.DiscordException e) {
            lastError = e.getMessage() + hint(e);
            LOG.warn("Discord: {}", lastError);
        } catch (IOException | RuntimeException e) {
            lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            LOG.warn("Discord: {}", lastError);
        }
    }
}
