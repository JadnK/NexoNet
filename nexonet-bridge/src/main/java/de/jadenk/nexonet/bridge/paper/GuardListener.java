package de.jadenk.nexonet.bridge.paper;

import com.destroystokyo.paper.event.player.PlayerHandshakeEvent;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.jadenk.nexonet.protocol.Protocol;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * BungeeCord forwards player data in the handshake without any signature. Anybody who can reach a
 * backend could claim to be an admin. The NexoNet BungeeCord bridge adds a secret property to
 * every login; this listener rejects every handshake without it and removes it again before the
 * profile reaches other plugins.
 */
final class GuardListener implements Listener {

    private final byte[] token;
    private final Logger logger;

    GuardListener(String token, Logger logger) {
        this.token = token.getBytes(StandardCharsets.UTF_8);
        this.logger = logger;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onHandshake(PlayerHandshakeEvent event) {
        String[] parts = event.getOriginalHandshake().split("\00");
        if (parts.length != 4) {
            reject(event, "ohne Proxy-Daten");
            return;
        }
        JsonArray filtered = new JsonArray();
        boolean valid = false;
        try {
            for (JsonElement element : JsonParser.parseString(parts[3]).getAsJsonArray()) {
                JsonObject property = element.getAsJsonObject();
                if (Protocol.GUARD_PROPERTY.equals(property.get("name").getAsString())) {
                    byte[] value = property.get("value").getAsString().getBytes(StandardCharsets.UTF_8);
                    valid = valid || MessageDigest.isEqual(value, token);
                } else {
                    filtered.add(property);
                }
            }
        } catch (RuntimeException e) {
            reject(event, "mit ungültigen Proxy-Daten");
            return;
        }
        if (!valid) {
            reject(event, "mit falschem oder fehlendem Guard-Token");
            return;
        }
        event.setServerHostname(parts[0]);
        event.setSocketAddressHostname(parts[1]);
        event.setUniqueId(uuid(parts[2]));
        event.setPropertiesJson(filtered.toString());
        event.setCancelled(false);
    }

    @SuppressWarnings("deprecation")
    private void reject(PlayerHandshakeEvent event, String why) {
        logger.warning("Verbindung " + why + " abgelehnt – nur Spieler über die Netzwerk-Proxies dürfen beitreten.");
        event.setFailMessage("Bitte verbinde dich über die Adresse des Netzwerks.");
        event.setFailed(true);
    }

    private static UUID uuid(String raw) {
        if (raw.length() == 32) {
            raw = raw.substring(0, 8) + "-" + raw.substring(8, 12) + "-" + raw.substring(12, 16) + "-"
                    + raw.substring(16, 20) + "-" + raw.substring(20);
        }
        return UUID.fromString(raw);
    }
}
