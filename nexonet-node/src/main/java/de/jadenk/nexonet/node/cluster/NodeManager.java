package de.jadenk.nexonet.node.cluster;

import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Ids;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/** Registered worker nodes and the currently connected node handles (head node only). */
public final class NodeManager {

    public record NodeView(String name, boolean local, boolean connected, NodeHandle.NodeStats stats,
                           Long lastSeenAt, Long createdAt) {
    }

    private final Database db;
    private final EventBus events;
    private final Map<String, NodeHandle> handles = new ConcurrentHashMap<>();
    private final List<Consumer<String>> disconnectListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<String>> connectListeners = new CopyOnWriteArrayList<>();
    private volatile LocalNodeHandle local;
    private final String localName;

    public NodeManager(Database db, EventBus events, String localName) {
        this.db = db;
        this.events = events;
        this.localName = localName;
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    public void setLocal(LocalNodeHandle handle) {
        this.local = handle;
        handles.put(key(handle.name()), handle);
    }

    public String localName() {
        return localName;
    }

    public void onDisconnect(Consumer<String> listener) {
        disconnectListeners.add(listener);
    }

    public void onConnect(Consumer<String> listener) {
        connectListeners.add(listener);
    }

    /* ---------------------------------------------------------------- registry */

    public boolean hasWorkers() {
        return db.one("SELECT COUNT(*) FROM nodes", rs -> rs.getLong(1)).orElse(0L) > 0;
    }

    public Optional<String> secretOf(String name) {
        return db.one("SELECT secret FROM nodes WHERE name = ?", rs -> rs.getString(1), name);
    }

    public String register(String name) {
        if (name == null || !name.matches("[A-Za-z0-9_\\-]{2,32}")) {
            throw new IllegalArgumentException("Node-Name: 2–32 Zeichen, nur Buchstaben, Zahlen, _ und -");
        }
        if (name.equalsIgnoreCase(localName) || secretOf(name).isPresent()) {
            throw new IllegalArgumentException("Eine Node mit diesem Namen existiert bereits");
        }
        String secret = Ids.token(32);
        db.update("INSERT INTO nodes (name, secret, created_at) VALUES (?, ?, ?)", name, secret, System.currentTimeMillis());
        publish();
        return secret;
    }

    public String rotateSecret(String name) {
        if (secretOf(name).isEmpty()) {
            throw new IllegalArgumentException("Node nicht gefunden");
        }
        String secret = Ids.token(32);
        db.update("UPDATE nodes SET secret = ? WHERE name = ?", secret, name);
        handle(name).filter(h -> h instanceof RemoteNodeHandle).ifPresent(h -> ((RemoteNodeHandle) h).close());
        return secret;
    }

    public void unregister(String name) {
        if (secretOf(name).isEmpty()) {
            throw new IllegalArgumentException("Node nicht gefunden");
        }
        handle(name).filter(h -> h instanceof RemoteNodeHandle).ifPresent(h -> ((RemoteNodeHandle) h).close());
        db.update("DELETE FROM nodes WHERE name = ?", name);
        publish();
    }

    void touch(String name, String address) {
        db.update("UPDATE nodes SET last_seen_at = ?, address = ? WHERE name = ?", System.currentTimeMillis(), address, name);
    }

    /* ---------------------------------------------------------------- connections */

    void attach(RemoteNodeHandle handle) {
        NodeHandle previous = handles.put(key(handle.name()), handle);
        if (previous instanceof RemoteNodeHandle old && old != handle) {
            old.disconnected();
            old.close();
        }
        touch(handle.name(), handle.address());
        connectListeners.forEach(l -> l.accept(handle.name()));
        publish();
    }

    void detach(RemoteNodeHandle handle) {
        handle.disconnected();
        if (handles.remove(key(handle.name()), handle)) {
            touch(handle.name(), handle.address());
            disconnectListeners.forEach(l -> l.accept(handle.name()));
            publish();
        }
    }

    public Optional<NodeHandle> handle(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(handles.get(key(name)));
    }

    public List<NodeHandle> connected() {
        List<NodeHandle> list = new ArrayList<>();
        for (NodeHandle handle : handles.values()) {
            if (handle.connected()) {
                list.add(handle);
            }
        }
        return list;
    }

    public List<NodeView> views() {
        List<NodeView> views = new ArrayList<>();
        if (local != null) {
            views.add(new NodeView(local.name(), true, true, local.stats(), System.currentTimeMillis(), null));
        }
        db.query("SELECT name, created_at, last_seen_at, address FROM nodes ORDER BY name COLLATE NOCASE", rs -> {
            String name = rs.getString("name");
            NodeHandle handle = handles.get(key(name));
            boolean connected = handle != null && handle.connected();
            NodeHandle.NodeStats stats = connected ? handle.stats() : NodeHandle.NodeStats.offline(name, rs.getString("address"));
            views.add(new NodeView(name, false, connected, stats, Database.nullableLong(rs, "last_seen_at"), rs.getLong("created_at")));
            return null;
        });
        return views;
    }

    /**
     * Picks the node for a new service: allowed by the task, connected, with enough free memory.
     * {@code reserved} returns the memory the head has already assigned to a node.
     */
    public NodeHandle select(ServiceTask task, String preferred, ToIntFunction<String> reserved,
                             ToIntFunction<String> serviceCount) throws IOException {
        List<NodeHandle> candidates = new ArrayList<>();
        for (NodeHandle handle : connected()) {
            if (!task.nodes.isEmpty() && task.nodes.stream().noneMatch(n -> n.equalsIgnoreCase(handle.name()))) {
                continue;
            }
            NodeHandle.NodeStats stats = handle.stats();
            if (stats.maxMemoryMb() <= 0) {
                continue;
            }
            if (reserved.applyAsInt(handle.name()) + task.memoryMb > stats.maxMemoryMb()) {
                continue;
            }
            if (serviceCount.applyAsInt(handle.name()) >= stats.maxServices()) {
                continue;
            }
            candidates.add(handle);
        }
        if (preferred != null) {
            for (NodeHandle candidate : candidates) {
                if (candidate.name().equalsIgnoreCase(preferred)) {
                    return candidate;
                }
            }
            if (handle(preferred).isEmpty() || !handle(preferred).get().connected()) {
                throw new IOException("Node " + preferred + " (Speicherort des statischen Services) ist nicht verbunden");
            }
        }
        return candidates.stream()
                .max(Comparator.comparingInt((NodeHandle h) -> h.stats().maxMemoryMb() - reserved.applyAsInt(h.name())))
                .orElseThrow(() -> new IOException("Keine Node mit genug freiem Speicher für " + task.name
                        + " (" + task.memoryMb + " MB)"));
    }

    public void publish() {
        events.publish(EventBus.NODES, views());
    }
}
