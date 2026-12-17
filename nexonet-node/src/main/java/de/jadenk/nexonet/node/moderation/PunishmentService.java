package de.jadenk.nexonet.node.moderation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.protocol.Protocol;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Network-wide bans and mutes. NexoNet keeps them; the proxies enforce bans, the servers mutes. */
public final class PunishmentService {

    public record Punishment(long id, String kind, String uuid, String name, String reason, long createdAt, Long expiresAt,
                             String createdBy, Long revokedAt, String revokedBy) {

        public boolean active(long now) {
            return revokedAt == null && (expiresAt == null || expiresAt > now);
        }
    }

    private static final String COLUMNS = "id, kind, uuid, name, reason, created_at, expires_at, created_by, revoked_at, revoked_by";
    private static final long MAX_SECONDS = 10L * 365 * 24 * 3600;

    private final Database db;
    private volatile Consumer<JsonNode> broadcaster = message -> { };

    public PunishmentService(Database db) {
        this.db = db;
    }

    public void setBroadcaster(Consumer<JsonNode> broadcaster) {
        this.broadcaster = broadcaster;
    }

    private Punishment row(java.sql.ResultSet rs) throws java.sql.SQLException {
        long expires = rs.getLong(7);
        boolean noExpiry = rs.wasNull();
        long revoked = rs.getLong(9);
        boolean notRevoked = rs.wasNull();
        return new Punishment(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getLong(6),
                noExpiry ? null : expires, rs.getString(8), notRevoked ? null : revoked, rs.getString(10));
    }

    /** Everything currently in force, newest first. */
    public List<Punishment> active() {
        long now = System.currentTimeMillis();
        return db.query("SELECT " + COLUMNS + " FROM punishments WHERE revoked_at IS NULL AND (expires_at IS NULL OR expires_at > ?) "
                + "ORDER BY created_at DESC", this::row, now);
    }

    public List<Punishment> history(String uuid) {
        return db.query("SELECT " + COLUMNS + " FROM punishments WHERE uuid = ? ORDER BY created_at DESC LIMIT 200",
                this::row, uuid(uuid));
    }

    /**
     * Bans or mutes a player. {@code seconds} 0 = permanent. An active punishment of the same kind is
     * replaced, so there is never more than one ban or mute per player.
     */
    public Punishment create(String kind, String uuid, String name, String reason, long seconds, String by) {
        if (!kind.equals("ban") && !kind.equals("mute")) {
            throw new IllegalArgumentException("Art muss ban oder mute sein");
        }
        String id = uuid(uuid);
        String player = name == null ? "" : name.trim();
        if (!player.matches("[A-Za-z0-9_.]{1,20}")) {
            throw new IllegalArgumentException("Ungültiger Spielername");
        }
        String text = reason == null ? "" : reason.trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("Gib einen Grund an – der Spieler sieht ihn");
        }
        if (text.length() > 200 || text.chars().anyMatch(c -> c < 32)) {
            throw new IllegalArgumentException("Der Grund darf höchstens 200 Zeichen haben");
        }
        if (seconds < 0 || seconds > MAX_SECONDS) {
            throw new IllegalArgumentException("Ungültige Dauer");
        }
        long now = System.currentTimeMillis();
        db.update("UPDATE punishments SET revoked_at = ?, revoked_by = ? WHERE uuid = ? AND kind = ? AND revoked_at IS NULL "
                + "AND (expires_at IS NULL OR expires_at > ?)", now, by + " (ersetzt)", id, kind, now);
        db.update("INSERT INTO punishments (kind, uuid, name, reason, created_at, expires_at, created_by) VALUES (?, ?, ?, ?, ?, ?, ?)",
                kind, id, player, text, now, seconds == 0 ? null : now + seconds * 1000, by);
        broadcast();
        return history(id).get(0);
    }

    public Punishment revoke(long id, String by) {
        Punishment existing = db.query("SELECT " + COLUMNS + " FROM punishments WHERE id = ?", this::row, id).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Strafe nicht gefunden"));
        if (!existing.active(System.currentTimeMillis())) {
            throw new IllegalArgumentException("Die Strafe ist schon aufgehoben oder abgelaufen");
        }
        db.update("UPDATE punishments SET revoked_at = ?, revoked_by = ? WHERE id = ?", System.currentTimeMillis(), by, id);
        broadcast();
        return existing;
    }

    /** Lifts the active ban or mute of a player, if there is one. */
    public java.util.Optional<Punishment> revokeActive(String uuid, String kind, String by) {
        long now = System.currentTimeMillis();
        java.util.Optional<Punishment> active = history(uuid).stream().filter(p -> p.kind().equals(kind) && p.active(now)).findFirst();
        active.ifPresent(p -> revoke(p.id(), by));
        return active;
    }

    /** What the bridges enforce: active bans for the proxies, active mutes for the servers. */
    public ObjectNode snapshot() {
        ObjectNode message = Json.object();
        message.put("t", Protocol.PUNISHMENTS);
        ArrayNode bans = message.putArray("bans");
        ArrayNode mutes = message.putArray("mutes");
        for (Punishment p : active()) {
            ObjectNode entry = (p.kind().equals("ban") ? bans : mutes).addObject();
            entry.put("u", p.uuid());
            entry.put("r", p.reason());
            if (p.expiresAt() != null) {
                entry.put("e", p.expiresAt());
            }
        }
        return message;
    }

    public void broadcast() {
        broadcaster.accept(snapshot());
    }

    private static String uuid(String uuid) {
        String id = uuid == null ? "" : uuid.trim().toLowerCase(Locale.ROOT);
        if (!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("Ungültige UUID");
        }
        return id;
    }
}
