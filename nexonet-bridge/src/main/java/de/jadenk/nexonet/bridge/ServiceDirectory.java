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

    private volatile Runnable onChange = () -> { };

    public ServiceDirectory(Registry registry) {
        this.registry = registry;
    }

    /** Runs after every update of the services or the network settings (e.g. to enforce maintenance). */
    public void onChange(Runnable listener) {
        this.onChange = listener == null ? () -> { } : listener;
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
                return; // not for the directory
            }
        }
        try {
            onChange.run();
        } catch (RuntimeException e) {
            // a listener must never break the directory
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
                .filter(e -> exclude.stream().noneMatch(name -> name.equalsIgnoreCase(e.name())))
                .filter(e -> maintenanceBypass || !e.maintenance())
                .filter(e -> !e.full())
                .filter(available)
                .max(Comparator.comparingInt(Entry::fallbackPriority)
                        .thenComparing(Comparator.comparingInt(Entry::onlinePlayers).reversed()));
    }

    public Optional<Entry> evacuationLobby(Set<String> exclude, Map<String, Integer> assigned, Predicate<Entry> available) {
        return fallback(exclude, false, entry -> available.test(entry)
                && (entry.maxPlayers() <= 0 || entry.onlinePlayers() + assigned.getOrDefault(entry.name(), 0) < entry.maxPlayers()));
    }

    public static Set<String> evacuationExclusions(JsonObject message) {
        Set<String> excluded = new HashSet<>();
        String source = BridgeClient.string(message, "source", "");
        if (!source.isEmpty()) excluded.add(source);
        JsonArray list = message.has("exclude") && message.get("exclude").isJsonArray() ? message.getAsJsonArray("exclude") : null;
        if (list != null) {
            for (JsonElement element : list) {
                if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) excluded.add(element.getAsString());
            }
        }
        return excluded;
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

    /* ---------------------------------------------------------------- command rules */

    private volatile JsonObject rulesSource;
    private volatile Map<String, String> rules = Map.of();

    /**
     * Whether a player may run a command typed on the proxy. Rules come from the panel
     * (Einstellungen → Proxy-Befehle): ALL = everyone, PERMISSION = only with
     * {@code nexonet.command.<name>}, NOBODY = blocked for every player. Commands without a rule are allowed.
     *
     * @param typed the command line without the leading slash, e.g. {@code server Lobby-1} or {@code bukkit:pl}
     */
    public boolean commandAllowed(String typed, Predicate<String> hasPermission) {
        String label = commandLabel(typed);
        if (label.isEmpty()) {
            return true;
        }
        Map<String, String> current = rules();
        String rule = current.get(label);
        String rulesLabel = label;
        int colon = label.indexOf(':');
        if (rule == null && colon >= 0 && colon < label.length() - 1) {
            rulesLabel = label.substring(colon + 1); // bukkit:plugins follows the rule for plugins
            rule = current.get(rulesLabel);
        }
        if (rule == null || rule.equals("ALL")) {
            return true;
        }
        return rule.equals("PERMISSION") && hasPermission.test(Protocol.PERM_COMMAND_PREFIX + rulesLabel);
    }

    public String commandDenied() {
        return text("commandDenied", "<red>Diesen Befehl darfst du nicht benutzen.");
    }

    public static String commandLabel(String typed) {
        String line = typed == null ? "" : typed.strip();
        while (line.startsWith("/")) {
            line = line.substring(1);
        }
        int space = line.indexOf(' ');
        return (space < 0 ? line : line.substring(0, space)).toLowerCase(java.util.Locale.ROOT);
    }

    private Map<String, String> rules() {
        JsonObject current = network;
        if (current != rulesSource) {
            Map<String, String> parsed = new java.util.HashMap<>();
            if (current.has("commands") && current.get("commands").isJsonArray()) {
                for (var element : current.getAsJsonArray("commands")) {
                    if (element.isJsonObject()) {
                        String command = BridgeClient.string(element.getAsJsonObject(), "command", "");
                        String mode = BridgeClient.string(element.getAsJsonObject(), "mode", "ALL");
                        if (!command.isBlank()) {
                            parsed.put(command.toLowerCase(java.util.Locale.ROOT), mode);
                        }
                    }
                }
            }
            rules = Map.copyOf(parsed);
            rulesSource = current;
        }
        return rules;
    }

    public boolean maintenance() {
        return flag("maintenance", false);
    }

    public int onlinePlayers() {
        return onlinePlayers;
    }
}
