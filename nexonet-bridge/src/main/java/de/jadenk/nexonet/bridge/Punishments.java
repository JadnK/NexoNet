package de.jadenk.nexonet.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Active bans and mutes from NexoNet. Proxies enforce bans, servers enforce mutes. */
public final class Punishments {

    public record Entry(String reason, long expires) {

        boolean active(long now) {
            return expires <= 0 || expires > now;
        }

        /** "dauerhaft" or "bis 24.12.2026 18:00". */
        public String until() {
            return expires <= 0 ? "dauerhaft" : "bis " + new SimpleDateFormat("dd.MM.yyyy HH:mm").format(new Date(expires));
        }
    }

    private volatile Map<UUID, Entry> bans = Map.of();
    private volatile Map<UUID, Entry> mutes = Map.of();

    public void update(JsonObject message) {
        bans = read(message, "bans");
        mutes = read(message, "mutes");
    }

    private static Map<UUID, Entry> read(JsonObject message, String key) {
        Map<UUID, Entry> result = new HashMap<>();
        if (message.has(key) && message.get(key).isJsonArray()) {
            for (JsonElement element : message.getAsJsonArray(key)) {
                JsonObject o = element.getAsJsonObject();
                try {
                    UUID uuid = UUID.fromString(BridgeClient.string(o, "u", ""));
                    long expires = o.has("e") ? o.get("e").getAsLong() : 0;
                    result.put(uuid, new Entry(BridgeClient.string(o, "r", ""), expires));
                } catch (IllegalArgumentException ignored) {
                    // skip broken entry
                }
            }
        }
        return Map.copyOf(result);
    }

    public Optional<Entry> ban(UUID player) {
        return Optional.ofNullable(bans.get(player)).filter(e -> e.active(System.currentTimeMillis()));
    }

    public Optional<Entry> mute(UUID player) {
        return Optional.ofNullable(mutes.get(player)).filter(e -> e.active(System.currentTimeMillis()));
    }

    /** Kick screen for a banned player (MiniMessage). */
    public static String banScreen(Entry ban) {
        return "<red><bold>Du bist vom Netzwerk gebannt.</bold>\n\n<gray>Grund: <white>" + escape(ban.reason())
                + "\n<gray>Dauer: <white>" + ban.until();
    }

    public static String muteMessage(Entry mute) {
        return "<red>Du bist gemutet (" + mute.until() + "). <gray>Grund: " + escape(mute.reason());
    }

    /** The reason comes from the panel – keep MiniMessage tags in it from formatting the screen. */
    private static String escape(String text) {
        return text.replace("<", "‹").replace(">", "›");
    }
}
