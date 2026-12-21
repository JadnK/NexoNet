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

    public record TaskTime(String task, long seconds) {
    }

    /** Everything known about one player's visits. {@code firstSeen} is null for players seen before 2.5.0. */
    public record Profile(String uuid, String name, Long firstSeen, long lastSeen, String lastServer, long playtime,
                          int sessions, List<TaskTime> tasks) {
    }

    private static final long WRITE_EVERY_MS = 60_000;
    /** Two reports further apart than this are not counted as time played (the player was away). */
    private static final long CONTINUOUS_MS = 3 * WRITE_EVERY_MS;
    /** Coming back after this long counts as a new visit. */
    private static final long NEW_SESSION_MS = 5 * 60_000;

    private final Database db;
    private final Map<String, Long> lastWrite = new ConcurrentHashMap<>();

    private final java.util.function.LongSupplier clock;

    public PlayerHistory(Database db) {
        this(db, System::currentTimeMillis);
    }

    PlayerHistory(Database db, java.util.function.LongSupplier clock) {
        this.db = db;
        this.clock = clock;
    }

    /** Called with a proxy's player list (bridge data – checked, and written at most once a minute per player). */
    public void seen(List<ServiceInfo.PlayerInfo> players) {
        long now = clock.getAsLong();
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
            // time since the last report counts as played when the player was there all along
            long played = previous != null && now - previous <= CONTINUOUS_MS ? (now - previous) / 1000 : 0;
            long before = db.one("SELECT last_seen FROM players_seen WHERE uuid = ?", rs -> rs.getLong(1), uuid).orElse(0L);
            int newSession = now - before > NEW_SESSION_MS ? 1 : 0;
            db.update("INSERT INTO players_seen (uuid, name, last_seen, last_server, first_seen, playtime, sessions) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT(uuid) DO UPDATE SET name = excluded.name, last_seen = excluded.last_seen, "
                    + "last_server = COALESCE(excluded.last_server, players_seen.last_server), "
                    + "first_seen = COALESCE(players_seen.first_seen, excluded.first_seen), "
                    + "playtime = players_seen.playtime + excluded.playtime, "
                    + "sessions = players_seen.sessions + excluded.sessions",
                    uuid, name, now, server, now, played, newSession);
            if (played > 0 && server != null) {
                db.update("INSERT INTO player_playtime (uuid, task, seconds) VALUES (?, ?, ?) "
                                + "ON CONFLICT(uuid, task) DO UPDATE SET seconds = player_playtime.seconds + excluded.seconds",
                        uuid, server.replaceFirst("-\\d+$", ""), played);
            }
        }
    }

    public java.util.Optional<Profile> profile(String rawUuid) {
        String uuid = rawUuid == null ? "" : rawUuid.toLowerCase(Locale.ROOT);
        List<TaskTime> tasks = db.query("SELECT task, seconds FROM player_playtime WHERE uuid = ? ORDER BY seconds DESC",
                rs -> new TaskTime(rs.getString(1), rs.getLong(2)), uuid);
        return db.one("SELECT uuid, name, first_seen, last_seen, last_server, playtime, sessions FROM players_seen WHERE uuid = ?",
                rs -> new Profile(rs.getString(1), rs.getString(2), rs.getObject(3) == null ? null : rs.getLong(3),
                        rs.getLong(4), rs.getString(5), rs.getLong(6), rs.getInt(7), tasks), uuid);
    }

    /** Known players, newest first; {@code query} filters by name (case-insensitive). */
    public List<Seen> search(String query, int limit) {
        String like = "%" + (query == null ? "" : query.trim().toLowerCase(Locale.ROOT).replace("%", "").replace("_", "\\_")) + "%";
        return db.query("SELECT uuid, name, last_seen, last_server FROM players_seen WHERE lower(name) LIKE ? ESCAPE '\\' "
                        + "ORDER BY last_seen DESC LIMIT ?",
                rs -> new Seen(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4)), like, Math.max(1, Math.min(500, limit)));
    }
}
