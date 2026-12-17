package de.jadenk.nexonet.bridge.ranks;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.jadenk.nexonet.bridge.BridgeClient;
import de.jadenk.nexonet.protocol.Protocol;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.context.Context;
import net.luckperms.api.context.ContextCalculator;
import net.luckperms.api.context.ContextConsumer;
import net.luckperms.api.context.ContextSet;
import net.luckperms.api.context.ImmutableContextSet;
import net.luckperms.api.event.EventSubscription;
import net.luckperms.api.event.group.GroupCreateEvent;
import net.luckperms.api.event.group.GroupDeleteEvent;
import net.luckperms.api.event.node.NodeMutateEvent;
import net.luckperms.api.model.PermissionHolder;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.NodeBuilder;
import net.luckperms.api.node.NodeType;
import net.luckperms.api.node.matcher.NodeMatcher;
import net.luckperms.api.node.types.MetaNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Applies NexoNet's ranks through the LuckPerms API and reports changes made in game (/lp) back.
 *
 * <p>Ranks and players that came from NexoNet carry the meta node {@code nexonet.managed}; only
 * those are changed or removed here. Ranks and players that already existed on this server are never
 * overwritten: they are offered to the panel as an import, and only a decision there (accept, or reject
 * so NexoNet's state wins) changes them. Changes made in game become pending changes in the panel –
 * this server cannot hand out permissions to others.
 */
public final class RankSync implements Ranks {

    private static final String MARKER = "nexonet.managed";

    private final LuckPerms luckPerms;
    private final BridgeClient client;
    private final BridgeClient.Log log;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-ranks");
        thread.setDaemon(true);
        return thread;
    });
    /** Last known state per rank/player ("group:vip", "user:<uuid>") – changes equal to it are ours. */
    private final Map<String, String> known = new ConcurrentHashMap<>();
    private final Map<String, ScheduledFuture<?>> reports = new ConcurrentHashMap<>();
    private final List<EventSubscription<?>> subscriptions = new ArrayList<>();
    private final ContextCalculator<Object> calculator;
    private volatile boolean synced;
    /** Imports already reported on this connection (key + state), so a re-sync does not repeat them. */
    private final Set<String> imported = ConcurrentHashMap.newKeySet();
    private volatile boolean usersScanned;
    private volatile ScheduledFuture<?> statusTimer;
    private volatile int knownCount;

    public RankSync(Object plugin, BridgeClient client, BridgeClient.Log log) {
        this.luckPerms = LuckPermsProvider.get();
        this.client = client;
        this.log = log;
        String task = Protocol.env(Protocol.ENV_TASK);
        String service = BridgeClient.serviceName();
        this.calculator = new ContextCalculator<>() {
            @Override
            public void calculate(Object target, ContextConsumer consumer) {
                if (task != null) {
                    consumer.accept(Protocol.CONTEXT_TASK, task);
                }
                if (service != null) {
                    consumer.accept(Protocol.CONTEXT_SERVICE, service);
                }
            }

            @Override
            public ContextSet estimatePotentialContexts() {
                ImmutableContextSet.Builder builder = ImmutableContextSet.builder();
                if (task != null) {
                    builder.add(Protocol.CONTEXT_TASK, task);
                }
                if (service != null) {
                    builder.add(Protocol.CONTEXT_SERVICE, service);
                }
                return builder.build();
            }
        };
        luckPerms.getContextManager().registerCalculator(calculator);
        var events = luckPerms.getEventBus();
        subscriptions.add(events.subscribe(plugin, NodeMutateEvent.class, e -> scheduleReport(e.getTarget())));
        subscriptions.add(events.subscribe(plugin, GroupCreateEvent.class, e -> scheduleReport(e.getGroup())));
        subscriptions.add(events.subscribe(plugin, GroupDeleteEvent.class, e -> groupDeleted(e.getGroupName())));
        log.info("LuckPerms " + luckPerms.getPluginMetadata().getVersion() + " erkannt – Ränge kommen aus NexoNet"
                + (task == null ? "" : " (Kontext " + Protocol.CONTEXT_TASK + "=" + task + ")"));
    }

    @Override
    public void onWelcome() {
        imported.clear(); // a new connection (maybe a restarted head) gets the imports again
        usersScanned = false;
        sendStatus();
        if (statusTimer == null) {
            // LuckPerms learns permissions as plugins check them – refresh the suggestions now and then.
            statusTimer = client.scheduler().scheduleAtFixedRate(() -> {
                if (knownCount != knownPermissions().size()) {
                    sendStatus();
                }
            }, 5, 5, TimeUnit.MINUTES);
        }
    }

    private void sendStatus() {
        JsonObject status = BridgeClient.message(Protocol.PERM_STATUS);
        status.addProperty("luckperms", luckPerms.getPluginMetadata().getVersion());
        Set<String> known = knownPermissions();
        knownCount = known.size();
        JsonArray list = new JsonArray();
        known.stream().sorted().limit(5000).forEach(list::add);
        status.add("known", list);
        client.send(status);
    }

    private Set<String> knownPermissions() {
        try {
            return new HashSet<>(luckPerms.getPlatform().getKnownPermissions());
        } catch (RuntimeException e) {
            return Set.of();
        }
    }

    @Override
    public void apply(JsonObject sync) {
        worker.execute(() -> {
            try {
                applyNow(sync);
                synced = true;
            } catch (RuntimeException e) {
                log.warn("Ränge aus NexoNet konnten nicht übernommen werden: " + e);
            }
        });
    }

    private void applyNow(JsonObject sync) {
        // Ranks and players the panel decided on: this server follows NexoNet for them even if they
        // existed here before (rejected import) – otherwise existing data is never overwritten.
        Set<String> forcedGroups = new HashSet<>();
        for (JsonElement element : array(sync, "dropGroups")) {
            forcedGroups.add(element.getAsString());
        }
        Set<UUID> forcedUsers = new HashSet<>();
        for (JsonElement element : array(sync, "dropUsers")) {
            forcedUsers.add(UUID.fromString(element.getAsString()));
        }

        var groups = luckPerms.getGroupManager();
        groups.loadAllGroups().join();
        Set<String> wanted = new HashSet<>();
        for (JsonElement element : array(sync, "groups")) {
            JsonObject entry = element.getAsJsonObject();
            String name = entry.get("name").getAsString();
            wanted.add(name);
            List<Node> nodes = toNodes(array(entry, "nodes"));
            Group existing = groups.getGroup(name);
            if (existing != null && !managed(existing.getNodes()) && !forcedGroups.contains(name)
                    && hasData(existing.getNodes(), false) && !same(canonical(existing.getNodes()), canonical(nodes))) {
                reportImport(existing); // this server's own version – the panel decides, nothing is overwritten
                continue;
            }
            Group group = existing != null ? existing : groups.createAndLoadGroup(name).join();
            group.data().clear();
            nodes.forEach(node -> group.data().add(node));
            group.data().add(marker());
            known.put("group:" + name, canonical(group.getNodes()));
            groups.saveGroup(group).join();
        }
        for (Group group : new ArrayList<>(groups.getLoadedGroups())) {
            String name = group.getName();
            if (wanted.contains(name) || name.equals("default")) {
                continue;
            }
            if (managed(group.getNodes()) || forcedGroups.contains(name)) {
                known.remove("group:" + name);
                groups.deleteGroup(group).join();
            } else {
                reportImport(group);
            }
        }

        var users = luckPerms.getUserManager();
        Set<UUID> wantedUsers = new HashSet<>();
        for (JsonElement element : array(sync, "users")) {
            JsonObject entry = element.getAsJsonObject();
            UUID uuid = UUID.fromString(entry.get("uuid").getAsString());
            wantedUsers.add(uuid);
            List<Node> nodes = toNodes(array(entry, "nodes"));
            User existing = users.loadUser(uuid).join();
            if (!managed(existing.getNodes()) && !forcedUsers.contains(uuid) && hasData(existing.getNodes(), true)
                    && !same(canonicalUser(existing.getNodes()), canonicalUser(nodes))) {
                reportImport(existing);
                continue;
            }
            users.modifyUser(uuid, user -> {
                user.data().clear();
                nodes.forEach(node -> user.data().add(node));
                user.data().add(marker());
                known.put("user:" + uuid, canonical(user.getNodes()));
            }).join();
            if (entry.has("name") && !entry.get("name").isJsonNull()) {
                users.savePlayerData(uuid, entry.get("name").getAsString()).join();
            }
        }
        Set<UUID> clear = new HashSet<>(users.searchAll(NodeMatcher.metaKey(MARKER)).join().keySet());
        clear.addAll(forcedUsers);
        for (UUID uuid : clear) {
            if (!wantedUsers.contains(uuid)) {
                users.modifyUser(uuid, user -> {
                    user.data().clear();
                    known.put("user:" + uuid, canonical(user.getNodes()));
                }).join();
            }
        }
        // Players with ranks of their own that NexoNet does not know yet: offer them for import (once per connection).
        if (!usersScanned) {
            usersScanned = true;
            try {
                for (UUID uuid : importCandidates(users)) {
                    if (wantedUsers.contains(uuid) || clear.contains(uuid)) {
                        continue;
                    }
                    User user = users.loadUser(uuid).join();
                    if (!managed(user.getNodes()) && hasData(user.getNodes(), true)) {
                        reportImport(user);
                    }
                }
            } catch (RuntimeException e) {
                log.warn("Vorhandene Spieler-Ränge konnten nicht gelesen werden: " + e);
            }
        }
    }

    /** Players holding a rank other than "default", a prefix, suffix or meta – read from storage without loading everyone. */
    private static Set<UUID> importCandidates(net.luckperms.api.model.user.UserManager users) {
        Set<UUID> result = new HashSet<>();
        for (NodeType<?> type : List.of(NodeType.INHERITANCE, NodeType.PREFIX, NodeType.SUFFIX, NodeType.META)) {
            Map<UUID, ? extends Collection<? extends Node>> found;
            try {
                found = users.searchAll(NodeMatcher.type(type)).join();
            } catch (IllegalArgumentException unsupported) {
                continue;
            }
            found.forEach((uuid, nodes) -> {
                if (nodes.stream().anyMatch(n -> !isDefaultParent(n) && !isMarker(n))) {
                    result.add(uuid);
                }
            });
        }
        return result;
    }

    /** Sends data that existed on this server before NexoNet managed it, once per state and connection. */
    private void reportImport(PermissionHolder holder) {
        JsonObject change = BridgeClient.message(Protocol.PERM_CHANGE);
        String key;
        if (holder instanceof Group group) {
            key = "group:" + group.getName();
            change.addProperty("kind", "group");
            change.addProperty("name", group.getName());
        } else if (holder instanceof User user) {
            key = "user:" + user.getUniqueId();
            change.addProperty("kind", "user");
            change.addProperty("uuid", user.getUniqueId().toString());
            if (user.getUsername() != null) {
                change.addProperty("userName", user.getUsername());
            }
        } else {
            return;
        }
        String canonical = canonical(holder.getNodes());
        known.put(key, canonical);
        if (!imported.add(key + "|" + canonical)) {
            return;
        }
        change.addProperty("import", true);
        change.add("nodes", toJson(holder.getNodes()));
        client.send(change);
    }

    /* ---------------------------------------------------------------- changes in game */

    private void scheduleReport(PermissionHolder holder) {
        if (!synced) {
            return;
        }
        String key;
        if (holder instanceof Group group) {
            key = "group:" + group.getName();
        } else if (holder instanceof User user) {
            key = "user:" + user.getUniqueId();
        } else {
            return;
        }
        // Several node changes of one /lp command arrive one by one; report them together.
        ScheduledFuture<?> previous = reports.put(key, client.scheduler().schedule(() -> worker.execute(() -> report(key)),
                400, TimeUnit.MILLISECONDS));
        if (previous != null) {
            previous.cancel(false);
        }
    }

    private void report(String key) {
        reports.remove(key);
        try {
            JsonObject change = BridgeClient.message(Protocol.PERM_CHANGE);
            Collection<Node> nodes;
            if (key.startsWith("group:")) {
                String name = key.substring("group:".length());
                Group group = luckPerms.getGroupManager().getGroup(name);
                if (group == null) {
                    return;
                }
                nodes = group.getNodes();
                change.addProperty("kind", "group");
                change.addProperty("name", name);
            } else {
                UUID uuid = UUID.fromString(key.substring("user:".length()));
                User user = luckPerms.getUserManager().loadUser(uuid).join();
                nodes = user.getNodes();
                change.addProperty("kind", "user");
                change.addProperty("uuid", uuid.toString());
                if (user.getUsername() != null) {
                    change.addProperty("userName", user.getUsername());
                }
            }
            String canonical = canonical(nodes);
            if (canonical.equals(known.get(key))) {
                return; // our own sync, or nothing actually changed
            }
            known.put(key, canonical);
            change.add("nodes", toJson(nodes));
            client.send(change);
        } catch (RuntimeException e) {
            log.warn("Rang-Änderung konnte nicht an NexoNet gemeldet werden: " + e);
        }
    }

    private void groupDeleted(String name) {
        if (!synced || known.remove("group:" + name) == null) {
            return; // deleted by our own sync, or a rank NexoNet does not know
        }
        JsonObject change = BridgeClient.message(Protocol.PERM_CHANGE);
        change.addProperty("kind", "group");
        change.addProperty("name", name);
        change.addProperty("deleted", true);
        client.send(change);
    }

    /* ---------------------------------------------------------------- nodes */

    private static Node marker() {
        return MetaNode.builder(MARKER, "true").build();
    }

    private static boolean isMarker(Node node) {
        return node instanceof MetaNode meta && meta.getMetaKey().equals(MARKER);
    }

    /** Whether a group (or player) holds anything worth keeping; a player's own "group.default" does not count. */
    private static boolean hasData(Collection<Node> nodes, boolean user) {
        return nodes.stream().anyMatch(n -> !isMarker(n) && !(user && isDefaultParent(n)));
    }

    private static boolean isDefaultParent(Node node) {
        return node.getKey().equals("group.default") && node.getContexts().isEmpty();
    }

    /** LuckPerms lower-cases permissions and context values, so compare without case. */
    private static boolean same(String a, String b) {
        return a.toLowerCase(Locale.ROOT).equals(b.toLowerCase(Locale.ROOT));
    }

    private static String canonicalUser(Collection<Node> nodes) {
        return canonical(nodes.stream().filter(n -> !isDefaultParent(n)).toList());
    }

    private static boolean managed(Collection<Node> nodes) {
        return nodes.stream().anyMatch(RankSync::isMarker);
    }

    private static List<Node> toNodes(JsonArray array) {
        List<Node> nodes = new ArrayList<>();
        for (JsonElement element : array) {
            JsonObject entry = element.getAsJsonObject();
            NodeBuilder<?, ?> builder = Node.builder(entry.get("key").getAsString())
                    .value(!entry.has("value") || entry.get("value").getAsBoolean());
            if (entry.has("contexts") && entry.get("contexts").isJsonObject()) {
                for (Map.Entry<String, JsonElement> context : entry.getAsJsonObject("contexts").entrySet()) {
                    builder = builder.withContext(context.getKey(), context.getValue().getAsString());
                }
            }
            if (entry.has("expiry") && !entry.get("expiry").isJsonNull() && entry.get("expiry").getAsLong() > 0) {
                builder = builder.expiry(entry.get("expiry").getAsLong());
            }
            nodes.add(builder.build());
        }
        return nodes;
    }

    private static JsonArray toJson(Collection<Node> nodes) {
        List<Node> sorted = new ArrayList<>();
        for (Node node : nodes) {
            if (!isMarker(node)) {
                sorted.add(node);
            }
        }
        sorted.sort(Comparator.comparing(Node::getKey).thenComparing(n -> n.getContexts().toString()));
        JsonArray array = new JsonArray();
        for (Node node : sorted) {
            JsonObject entry = new JsonObject();
            entry.addProperty("key", node.getKey());
            entry.addProperty("value", node.getValue());
            JsonObject contexts = new JsonObject();
            Map<String, String> ordered = new TreeMap<>();
            for (Context context : node.getContexts()) {
                ordered.put(context.getKey(), context.getValue());
            }
            ordered.forEach(contexts::addProperty);
            entry.add("contexts", contexts);
            Instant expiry = node.getExpiry();
            if (expiry != null) {
                entry.addProperty("expiry", expiry.getEpochSecond());
            }
            array.add(entry);
        }
        return array;
    }

    private static String canonical(Collection<Node> nodes) {
        return toJson(nodes).toString();
    }

    private static JsonArray array(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonArray() ? object.getAsJsonArray(key) : new JsonArray();
    }

    @Override
    public void close() {
        if (statusTimer != null) {
            statusTimer.cancel(false);
        }
        subscriptions.forEach(EventSubscription::close);
        luckPerms.getContextManager().unregisterCalculator(calculator);
        reports.values().forEach(future -> future.cancel(false));
        worker.shutdownNow();
    }
}
