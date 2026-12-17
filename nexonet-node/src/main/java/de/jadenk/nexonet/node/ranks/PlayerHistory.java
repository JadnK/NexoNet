package de.jadenk.nexonet.node.ranks;

import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.service.ServiceInfo;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Players that were online at some point – so they can be managed in the panel while offline. */
public final class PlayerHistory {

    public record Seen(String uuid, String name, long lastSeen, String lastServer) {
    }

    private static final long WRITE_EVERY_MS = 60_000;

    private final Database db;
    private final Map<String, Long> lastWrite = new ConcurrentHashMap<>();

    public PlayerHistory(Database db) {
        this.db = db;
    }

    /** Called with a proxy's player list (bridge data – checked, and written at most once a minute per player). */
    public void seen(List<ServiceInfo.PlayerInfo> players) {
        long now = System.currentTimeMillis();
        for (ServiceInfo.PlayerInfo player : players) {
            String uuid = player.uuid() == null ? "" : player.uuid().toLowerCase(Locale.ROOT);
            String name = player.name() == null ? "" : player.name();
            if (!uuid.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                    || !name.matches("[A-Za-z0-9_.]{1,20}")) {
                continue;
            }
            Long previous = lastWrite.get(uuid);
            if (previous != null && now - previous < WRITE_EVERY_MS) {
                continue;
            }
            lastWrite.put(uuid, now);
            String server = player.server() != null && player.server().matches("[A-Za-z0-9_\\-]{1,48}") ? player.server() : null;
            db.update("INSERT INTO players_seen (uuid, name, last_seen, last_server) VALUES (?, ?, ?, ?) "
                    + "ON CONFLICT(uuid) DO UPDATE SET name = excluded.name, last_seen = excluded.last_seen, "
                    + "last_server = COALESCE(excluded.last_server, players_seen.last_server)", uuid, name, now, server);
        }
    }

    /** Known players, newest first; {@code query} filters by name (case-insensitive). */
    public List<Seen> search(String query, int limit) {
        String like = "%" + (query == null ? "" : query.trim().toLowerCase(Locale.ROOT).replace("%", "").replace("_", "\\_")) + "%";
        return db.query("SELECT uuid, name, last_seen, last_server FROM players_seen WHERE lower(name) LIKE ? ESCAPE '\\' "
                        + "ORDER BY last_seen DESC LIMIT ?",
                rs -> new Seen(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4)), like, Math.max(1, Math.min(500, limit)));
    }
}
