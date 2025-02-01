package de.jadenk.nexonet.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.jadenk.nexonet.protocol.Protocol;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * The proxy's picture of the network: which backend services are running and where. Changes are
 * forwarded to the platform so servers are registered and removed automatically.
 */
public final class ServiceDirectory {

    public record Entry(String name, String task, String host, int port, boolean fallback, int fallbackPriority,
                        boolean maintenance, int onlinePlayers, int maxPlayers) {

        static Entry of(JsonObject json) {
            return new Entry(BridgeClient.string(json, "name", ""), BridgeClient.string(json, "task", ""),
                    BridgeClient.string(json, "host", "127.0.0.1"), BridgeClient.integer(json, "port", 0),
                    BridgeClient.bool(json, "fallback", false), BridgeClient.integer(json, "fallbackPriority", 0),
                    BridgeClient.bool(json, "maintenance", false), BridgeClient.integer(json, "onlinePlayers", 0),
                    BridgeClient.integer(json, "maxPlayers", 0));
        }

        public boolean full() {
            return maxPlayers > 0 && onlinePlayers >= maxPlayers;
        }
    }

    public interface Registry {
        void register(Entry entry);

        void unregister(String name);
    }

    private final Registry registry;
    private final Map<String, Entry> services = new ConcurrentHashMap<>();
    private volatile JsonObject network = new JsonObject();
    private volatile int onlinePlayers;

    public ServiceDirectory(Registry registry) {
        this.registry = registry;
    }

    public void handle(String type, JsonObject message) {
        if (message.has("onlinePlayers")) {
            onlinePlayers = BridgeClient.integer(message, "onlinePlayers", onlinePlayers);
        }
        switch (type) {
            case Protocol.SERVICES -> replaceAll(message.getAsJsonArray("list"));
            case Protocol.SERVICE_UPDATE -> update(Entry.of(message.getAsJsonObject("service")));
            case Protocol.SERVICE_REMOVE -> remove(BridgeClient.string(message, "name", ""));
            case Protocol.NETWORK -> network = message;
            default -> {
                // not for the directory
            }
        }
    }

    public void setNetwork(JsonObject network) {
        if (network != null) {
            this.network = network;
            onlinePlayers = BridgeClient.integer(network, "onlinePlayers", onlinePlayers);
        }
    }

    private void replaceAll(JsonArray list) {
        Set<String> seen = new HashSet<>();
        if (list != null) {
            for (JsonElement element : list) {
                Entry entry = Entry.of(element.getAsJsonObject());
                seen.add(entry.name());
                update(entry);
            }
        }
        for (String name : Set.copyOf(services.keySet())) {
            if (!seen.contains(name)) {
                remove(name);
            }
        }
    }

    private void update(Entry entry) {
        if (entry.name().isEmpty() || entry.port() <= 0) {
            return;
        }
        Entry previous = services.put(entry.name(), entry);
        if (previous == null || !previous.host().equals(entry.host()) || previous.port() != entry.port()) {
            if (previous != null) {
                registry.unregister(previous.name());
            }
            registry.register(entry);
        }
    }

    private void remove(String name) {
        if (services.remove(name) != null) {
            registry.unregister(name);
        }
    }

    public Optional<Entry> get(String name) {
        return Optional.ofNullable(services.get(name));
    }

    public Collection<Entry> all() {
        return services.values();
    }

    public boolean isManaged(String name) {
        return services.containsKey(name);
    }

    /**
     * Best lobby for a player: fallback services that are not full, not in maintenance (unless
     * the player may bypass it) and not excluded – highest priority first, then the emptiest.
     */
    public Optional<Entry> fallback(Set<String> exclude, boolean maintenanceBypass, Predicate<Entry> available) {
        return services.values().stream()
                .filter(Entry::fallback)
                .filter(e -> !exclude.contains(e.name()))
                .filter(e -> maintenanceBypass || !e.maintenance())
                .filter(e -> !e.full())
                .filter(available)
                .max(Comparator.comparingInt(Entry::fallbackPriority)
                        .thenComparing(Comparator.comparingInt(Entry::onlinePlayers).reversed()));
    }

    public String text(String key, String fallback) {
        String value = BridgeClient.string(network, key, fallback);
        return value == null || value.isBlank() ? fallback : value;
    }

    public boolean flag(String key, boolean fallback) {
        return BridgeClient.bool(network, key, fallback);
    }

    public int number(String key, int fallback) {
        return BridgeClient.integer(network, key, fallback);
    }

    public boolean maintenance() {
        return flag("maintenance", false);
    }

    public int onlinePlayers() {
        return onlinePlayers;
    }
}
