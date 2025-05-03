package de.jadenk.nexonet.node.audit;

import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/** Append-only log of every action taken in the panel or by the system. */
public final class AuditLog {

    public record Entry(long id, long ts, Long userId, String username, String ip, String action, String target,
                        String details) {
    }

    private static final Logger LOG = LoggerFactory.getLogger("audit");

    private final Database db;
    private final EventBus events;

    public AuditLog(Database db, EventBus events) {
        this.db = db;
        this.events = events;
    }

    public void log(AccessContext ctx, String action, String target, String details) {
        Long userId = ctx == null ? null : ctx.userId();
        String username = ctx == null ? "system" : ctx.username();
        String ip = ctx == null ? null : ctx.ip();
        write(userId, username, ip, action, target, details);
    }

    public void log(AccessContext ctx, String action, String target) {
        log(ctx, action, target, null);
    }

    public void system(String action, String target, String details) {
        write(null, "system", null, action, target, details);
    }

    public void anonymous(String username, String ip, String action, String details) {
        write(null, username, ip, action, null, details);
    }

    private void write(Long userId, String username, String ip, String action, String target, String details) {
        long ts = System.currentTimeMillis();
        String cleanDetails = details == null ? null : details.substring(0, Math.min(details.length(), 2000));
        long id = db.insert("INSERT INTO audit (ts, user_id, username, ip, action, target, details) VALUES (?, ?, ?, ?, ?, ?, ?)",
                ts, userId, username, ip, action, target, cleanDetails);
        LOG.info("{} {} {}{}", username, action, target == null ? "" : target,
                cleanDetails == null ? "" : " (" + cleanDetails + ")");
        events.publish(EventBus.AUDIT, new Entry(id, ts, userId, username, ip, action, target, cleanDetails));
    }

    public List<Entry> list(int limit, Long before, String user, String action) {
        StringBuilder sql = new StringBuilder("SELECT * FROM audit WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (before != null) {
            sql.append(" AND id < ?");
            params.add(before);
        }
        if (user != null && !user.isBlank()) {
            sql.append(" AND username LIKE ?");
            params.add("%" + user.trim() + "%");
        }
        if (action != null && !action.isBlank()) {
            sql.append(" AND action LIKE ?");
            params.add(action.trim() + "%");
        }
        sql.append(" ORDER BY id DESC LIMIT ?");
        params.add(Math.max(1, Math.min(500, limit)));
        return db.query(sql.toString(), rs -> new Entry(
                rs.getLong("id"), rs.getLong("ts"), Database.nullableLong(rs, "user_id"), rs.getString("username"),
                rs.getString("ip"), rs.getString("action"), rs.getString("target"), rs.getString("details")),
                params.toArray());
    }
}
