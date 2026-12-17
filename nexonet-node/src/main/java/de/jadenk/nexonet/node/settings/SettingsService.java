package de.jadenk.nexonet.node.settings;

import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.util.Ids;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Network-wide settings stored as key/value pairs in the head database. */
public final class SettingsService {

    public enum ProxyType { VELOCITY, BUNGEECORD }

    /** Settings that the panel may read and change, with defaults. */
    public static final Map<String, String> EDITABLE = new LinkedHashMap<>();

    static {
        EDITABLE.put("network.name", "Mein Netzwerk");
        EDITABLE.put("network.proxy", "VELOCITY");
        EDITABLE.put("network.motd", "<gray>Ein Netzwerk mit <yellow>NexoNet</yellow>");
        EDITABLE.put("network.motdSecondLine", "");
        EDITABLE.put("network.maintenanceMotd", "<red>Wartungsarbeiten – wir sind gleich zurück");
        EDITABLE.put("network.maintenanceKick", "<red>Das Netzwerk wird gerade gewartet.");
        EDITABLE.put("network.fullKick", "<red>Das Netzwerk ist voll.");
        EDITABLE.put("network.noFallbackKick", "<red>Gerade ist kein Lobby-Server erreichbar. Versuche es gleich noch einmal.");
        EDITABLE.put("network.globalPlayerCount", "true");
        EDITABLE.put("network.maxPlayers", "500");
        EDITABLE.put("network.hubCommand", "true");
        // Proxy-Befehle: [{"command":"server","mode":"PERMISSION"}, ...] – ALL, PERMISSION or NOBODY
        EDITABLE.put("network.commandRules", "[]");
        EDITABLE.put("network.commandDenied", "<red>Diesen Befehl darfst du nicht benutzen.");
        EDITABLE.put("security.sessionHours", "12");
        EDITABLE.put("security.require2fa", "false");
        EDITABLE.put("updates.check", "true");
        EDITABLE.put("ranks.acceptGameChanges", "false");
        // Discord webhook for notifications, and which events are sent
        EDITABLE.put("notify.discordWebhook", "");
        for (String kind : List.of("crash", "crashloop", "node", "update", "pending", "maintenance", "punish")) {
            EDITABLE.put("notify.on." + kind, "true");
        }
    }

    private final Database db;
    private final Map<String, String> cache = new ConcurrentHashMap<>();

    public SettingsService(Database db) {
        this.db = db;
        db.query("SELECT key, value FROM settings", rs -> {
            cache.put(rs.getString(1), rs.getString(2));
            return null;
        });
    }

    public Optional<String> raw(String key) {
        return Optional.ofNullable(cache.get(key));
    }

    public String get(String key) {
        return cache.getOrDefault(key, EDITABLE.getOrDefault(key, ""));
    }

    public boolean bool(String key) {
        return Boolean.parseBoolean(get(key));
    }

    public int integer(String key, int fallback) {
        try {
            return Integer.parseInt(get(key).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Internal keys below {@code prefix} (prefix removed), e.g. the node of each static service. */
    public Map<String, String> rawWithPrefix(String prefix) {
        Map<String, String> result = new java.util.TreeMap<>();
        cache.forEach((k, v) -> {
            if (k.startsWith(prefix)) {
                result.put(k.substring(prefix.length()), v);
            }
        });
        return result;
    }

    public void remove(String key) {
        db.update("DELETE FROM settings WHERE key = ?", key);
        cache.remove(key);
    }

    public void set(String key, String value) {
        db.update("INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                key, value);
        cache.put(key, value);
    }

    public Map<String, String> editable() {
        Map<String, String> values = new LinkedHashMap<>();
        for (String key : EDITABLE.keySet()) {
            values.put(key, get(key));
        }
        return values;
    }

    public void update(Map<String, String> values) {
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (!EDITABLE.containsKey(entry.getKey())) {
                throw new IllegalArgumentException("Unbekannte Einstellung: " + entry.getKey());
            }
            String value = entry.getValue() == null ? "" : entry.getValue().trim();
            validate(entry.getKey(), value);
            set(entry.getKey(), value);
        }
    }

    private static void validate(String key, String value) {
        switch (key) {
            case "network.proxy" -> ProxyType.valueOf(value.toUpperCase());
            case "security.sessionHours" -> {
                int hours = Integer.parseInt(value);
                if (hours < 1 || hours > 24 * 30) {
                    throw new IllegalArgumentException("Sitzungsdauer: 1 bis 720 Stunden");
                }
            }
            case "network.maxPlayers" -> {
                if (Integer.parseInt(value) < 1) {
                    throw new IllegalArgumentException("Maximale Spieler muss mindestens 1 sein");
                }
            }
            case "network.commandRules" -> validateCommandRules(value);
            case "notify.discordWebhook" -> {
                if (!value.isEmpty() && !value.matches(de.jadenk.nexonet.node.notify.Notifier.WEBHOOK_PATTERN)) {
                    throw new IllegalArgumentException("Das ist keine Discord-Webhook-Adresse (https://discord.com/api/webhooks/…)");
                }
            }
            case "network.name" -> {
                if (value.isEmpty() || value.length() > 48) {
                    throw new IllegalArgumentException("Netzwerkname: 1–48 Zeichen");
                }
            }
            default -> {
                if (value.length() > 300) {
                    throw new IllegalArgumentException("Wert für " + key + " ist zu lang");
                }
            }
        }
    }

    private static void validateCommandRules(String value) {
        com.fasterxml.jackson.databind.JsonNode rules;
        try {
            rules = de.jadenk.nexonet.node.util.Json.tree(value.isEmpty() ? "[]" : value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Proxy-Befehle: ungültige Liste");
        }
        if (!rules.isArray() || rules.size() > 300) {
            throw new IllegalArgumentException("Proxy-Befehle: höchstens 300 Einträge");
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (com.fasterxml.jackson.databind.JsonNode rule : rules) {
            String command = rule.path("command").asText("");
            String mode = rule.path("mode").asText("");
            if (!command.matches("[a-z0-9_\\-.:]{1,48}")) {
                throw new IllegalArgumentException("Ungültiger Befehl „" + command + "“ – nur a–z, 0–9, _ - . : und ohne /");
            }
            if (!java.util.Set.of("ALL", "PERMISSION", "NOBODY").contains(mode)) {
                throw new IllegalArgumentException("Ungültige Einstellung für /" + command);
            }
            if (!seen.add(command)) {
                throw new IllegalArgumentException("/" + command + " steht doppelt in der Liste");
            }
        }
    }

    public ProxyType proxyType() {
        try {
            return ProxyType.valueOf(get("network.proxy").toUpperCase());
        } catch (IllegalArgumentException e) {
            return ProxyType.VELOCITY;
        }
    }

    public Duration sessionTtl() {
        return Duration.ofHours(Math.max(1, integer("security.sessionHours", 12)));
    }

    /** Velocity modern-forwarding secret shared by proxies and backends. Generated on first use. */
    public synchronized String forwardingSecret() {
        return raw("secret.forwarding").orElseGet(() -> {
            String secret = Ids.token(24);
            set("secret.forwarding", secret);
            return secret;
        });
    }

    /** Token that BungeeCord proxies attach to handshakes so backends can reject direct joins. */
    public synchronized String guardToken() {
        return raw("secret.guard").orElseGet(() -> {
            String token = Ids.token(32);
            set("secret.guard", token);
            return token;
        });
    }

    public synchronized void rotateProxySecrets() {
        set("secret.forwarding", Ids.token(24));
        set("secret.guard", Ids.token(32));
    }

    public boolean eulaAccepted() {
        return bool("minecraft.eulaAccepted");
    }
}
