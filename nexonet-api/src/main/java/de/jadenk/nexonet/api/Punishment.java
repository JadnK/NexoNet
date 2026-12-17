package de.jadenk.nexonet.api;

import java.util.UUID;

/**
 * A network-wide ban or mute.
 *
 * @param id        id, e.g. for the panel
 * @param kind      {@code ban} or {@code mute}
 * @param player    the player
 * @param name      the player's name when punished
 * @param reason    reason the player sees
 * @param createdAt when (epoch millis)
 * @param expiresAt until when (epoch millis), {@code null} = permanent
 * @param createdBy who – a panel user or "Plugin auf …"
 * @param revokedAt when lifted, {@code null} while in force or expired
 */
public record Punishment(long id, String kind, UUID player, String name, String reason, long createdAt, Long expiresAt,
                         String createdBy, Long revokedAt) {

    /** Whether it applies right now. */
    public boolean active() {
        return revokedAt == null && (expiresAt == null || expiresAt > System.currentTimeMillis());
    }

    public boolean ban() {
        return "ban".equals(kind);
    }
}
