package de.jadenk.nexonet.node.db;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Embedded SQLite database of the head node. A single connection is shared and guarded by a
 * lock; the panel's write volume is tiny, so this keeps things simple and avoids SQLITE_BUSY.
 */
public final class Database implements AutoCloseable {

    @FunctionalInterface
    public interface RowMapper<T> {
        T map(ResultSet rs) throws SQLException;
    }

    @FunctionalInterface
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private static final String[] MIGRATIONS = {
            // 1: initial schema
            """
            CREATE TABLE users (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                username TEXT NOT NULL UNIQUE COLLATE NOCASE,
                password_hash TEXT NOT NULL,
                totp_secret TEXT,
                totp_enabled INTEGER NOT NULL DEFAULT 0,
                disabled INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                last_login_at INTEGER,
                password_changed_at INTEGER NOT NULL
            );
            CREATE TABLE roles (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL UNIQUE COLLATE NOCASE,
                description TEXT NOT NULL DEFAULT '',
                color TEXT NOT NULL DEFAULT '#8fa39a',
                permissions TEXT NOT NULL DEFAULT '[]',
                system INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            );
            CREATE TABLE user_roles (
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                role_id INTEGER NOT NULL REFERENCES roles(id) ON DELETE CASCADE,
                PRIMARY KEY (user_id, role_id)
            );
            CREATE TABLE sessions (
                id_hash TEXT PRIMARY KEY,
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                last_seen_at INTEGER NOT NULL,
                ip TEXT,
                user_agent TEXT
            );
            CREATE TABLE tasks (
                name TEXT PRIMARY KEY COLLATE NOCASE,
                data TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            );
            CREATE TABLE settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );
            CREATE TABLE audit (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                ts INTEGER NOT NULL,
                user_id INTEGER,
                username TEXT,
                ip TEXT,
                action TEXT NOT NULL,
                target TEXT,
                details TEXT
            );
            CREATE INDEX audit_ts ON audit(ts DESC);
            """,
            // 2: cluster nodes
            """
            CREATE TABLE nodes (
                name TEXT PRIMARY KEY COLLATE NOCASE,
                secret TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                last_seen_at INTEGER,
                address TEXT
            );
            """,
            // 3: personal API tokens
            """
            CREATE TABLE api_tokens (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                name TEXT NOT NULL,
                token_hash TEXT NOT NULL UNIQUE,
                prefix TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                expires_at INTEGER,
                last_used_at INTEGER
            );
            """,
            // 4: in-game ranks (LuckPerms groups), player ranks and changes made in game
            """
            CREATE TABLE rank_groups (
                name TEXT PRIMARY KEY,
                nodes TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            );
            CREATE TABLE rank_users (
                uuid TEXT PRIMARY KEY,
                name TEXT,
                nodes TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            );
            CREATE TABLE rank_pending (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                kind TEXT NOT NULL,
                target TEXT NOT NULL,
                label TEXT,
                nodes TEXT,
                deleted INTEGER NOT NULL DEFAULT 0,
                service TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                UNIQUE (kind, target)
            );
            """,
            // 5: ranks that already existed on a server (import), and what the panel decided against
            """
            ALTER TABLE rank_pending ADD COLUMN imported INTEGER NOT NULL DEFAULT 0;
            CREATE TABLE rank_forced (
                kind TEXT NOT NULL,
                target TEXT NOT NULL,
                PRIMARY KEY (kind, target)
            );
            """,
            // 6: players that were online once, to manage them while offline
            """
            CREATE TABLE players_seen (
                uuid TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                last_seen INTEGER NOT NULL,
                last_server TEXT
            );
            CREATE INDEX players_seen_name ON players_seen (name);
            """,
            // 7: network-wide bans and mutes
            """
            CREATE TABLE punishments (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                kind TEXT NOT NULL,
                uuid TEXT NOT NULL,
                name TEXT NOT NULL,
                reason TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                expires_at INTEGER,
                created_by TEXT NOT NULL,
                revoked_at INTEGER,
                revoked_by TEXT
            );
            CREATE INDEX punishments_uuid ON punishments (uuid);
            """,
            // 8: per-user access limit (tasks, wildcards, #categories); '[]' = everything the roles allow
            """
            ALTER TABLE users ADD COLUMN access TEXT NOT NULL DEFAULT '[]';
            """,
            // 9: addresses and short-lived, single-use password reset tokens
            """
            ALTER TABLE users ADD COLUMN email TEXT NOT NULL DEFAULT '';
            CREATE UNIQUE INDEX users_email ON users(email COLLATE NOCASE) WHERE email <> '';
            CREATE TABLE password_resets (
                user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
                token_hash TEXT NOT NULL UNIQUE,
                expires_at INTEGER NOT NULL
            );
            """,
            // 10: Minecraft accounts linked to Discord, and ranks that came from (or were in step with) Discord roles
            """
            CREATE TABLE discord_links (
                uuid TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                discord_id TEXT NOT NULL UNIQUE,
                discord_name TEXT NOT NULL,
                linked_at INTEGER NOT NULL
            );
            CREATE TABLE discord_sync (
                uuid TEXT NOT NULL REFERENCES discord_links(uuid) ON DELETE CASCADE,
                grp TEXT NOT NULL,
                PRIMARY KEY (uuid, grp)
            );
            """,
            // 11: playtime – in total, per task – first visit and number of visits
            """
            ALTER TABLE players_seen ADD COLUMN first_seen INTEGER;
            ALTER TABLE players_seen ADD COLUMN playtime INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE players_seen ADD COLUMN sessions INTEGER NOT NULL DEFAULT 0;
            CREATE TABLE player_playtime (
                uuid TEXT NOT NULL,
                task TEXT NOT NULL,
                seconds INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (uuid, task)
            );
            """,
            // 12: both sides of a Discord link as they were at the last sync, so only changes are passed on
            """
            CREATE TABLE discord_state (
                uuid TEXT NOT NULL REFERENCES discord_links(uuid) ON DELETE CASCADE,
                kind TEXT NOT NULL,
                value TEXT NOT NULL,
                PRIMARY KEY (uuid, kind, value)
            );
            """,
            // 13: browsers that may skip the 2FA code for a while ("Für 30 Tage merken"); bound to the 2FA secret
            """
            CREATE TABLE trusted_devices (
                id_hash TEXT PRIMARY KEY,
                user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                secret_hash TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                last_used_at INTEGER NOT NULL,
                ip TEXT,
                user_agent TEXT
            );
            CREATE INDEX trusted_devices_user ON trusted_devices(user_id);
            """,
            // 14: tickets of the Discord bot (Discord → Bot → Tickets), with the transcript once closed
            """
            CREATE TABLE discord_tickets (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                channel_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                user_name TEXT NOT NULL,
                category TEXT NOT NULL,
                answers TEXT NOT NULL DEFAULT '[]',
                opened_at INTEGER NOT NULL,
                claimed_by TEXT,
                closed_at INTEGER,
                closed_by TEXT,
                transcript TEXT
            );
            CREATE INDEX discord_tickets_channel ON discord_tickets(channel_id);
            CREATE INDEX discord_tickets_open ON discord_tickets(user_id, closed_at);
            """,
            // 15: state of the bot's features (Discord → Funktionen): warnings, levels, giveaways, polls, reminders
            """
            CREATE TABLE discord_warnings (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id TEXT NOT NULL,
                user_name TEXT NOT NULL,
                moderator TEXT NOT NULL,
                reason TEXT NOT NULL,
                created_at INTEGER NOT NULL
            );
            CREATE INDEX discord_warnings_user ON discord_warnings(user_id);
            CREATE TABLE discord_levels (
                user_id TEXT PRIMARY KEY,
                user_name TEXT NOT NULL,
                xp INTEGER NOT NULL DEFAULT 0,
                messages INTEGER NOT NULL DEFAULT 0,
                voice_minutes INTEGER NOT NULL DEFAULT 0,
                last_xp_at INTEGER NOT NULL DEFAULT 0
            );
            CREATE INDEX discord_levels_xp ON discord_levels(xp DESC);
            CREATE TABLE discord_giveaways (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                channel_id TEXT NOT NULL,
                message_id TEXT NOT NULL DEFAULT '',
                prize TEXT NOT NULL,
                winners INTEGER NOT NULL,
                host TEXT NOT NULL,
                role_id TEXT NOT NULL DEFAULT '',
                entrants TEXT NOT NULL DEFAULT '[]',
                ends_at INTEGER NOT NULL,
                ended INTEGER NOT NULL DEFAULT 0,
                result TEXT NOT NULL DEFAULT '[]'
            );
            CREATE TABLE discord_polls (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                channel_id TEXT NOT NULL,
                message_id TEXT NOT NULL DEFAULT '',
                question TEXT NOT NULL,
                options TEXT NOT NULL,
                votes TEXT NOT NULL DEFAULT '{}',
                author TEXT NOT NULL,
                ends_at INTEGER NOT NULL,
                ended INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE discord_reminders (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                channel_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                text TEXT NOT NULL,
                due_at INTEGER NOT NULL
            );
            CREATE TABLE discord_kv (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );
            """,
    };

    private final Connection connection;
    private final ReentrantLock lock = new ReentrantLock();

    public Database(Path file) throws SQLException {
        this.connection = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA busy_timeout=5000");
            statement.execute("PRAGMA synchronous=NORMAL");
        }
    }

    public void migrate() throws SQLException {
        withLock(c -> {
            try (Statement statement = c.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER NOT NULL)");
            }
            int current = 0;
            try (Statement statement = c.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT MAX(version) FROM schema_version")) {
                if (rs.next()) {
                    current = rs.getInt(1);
                }
            }
            for (int i = current; i < MIGRATIONS.length; i++) {
                c.setAutoCommit(false);
                try (Statement statement = c.createStatement()) {
                    for (String sql : MIGRATIONS[i].split(";")) {
                        if (!sql.isBlank()) {
                            statement.execute(sql);
                        }
                    }
                    statement.execute("INSERT INTO schema_version (version) VALUES (" + (i + 1) + ")");
                    c.commit();
                } catch (SQLException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            }
            return null;
        });
    }

    public <T> T withLock(Work<T> work) throws SQLException {
        lock.lock();
        try {
            return work.run(connection);
        } finally {
            lock.unlock();
        }
    }

    public <T> T transaction(Work<T> work) {
        try {
            return withLock(c -> {
                c.setAutoCommit(false);
                try {
                    T result = work.run(c);
                    c.commit();
                    return result;
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                } finally {
                    c.setAutoCommit(true);
                }
            });
        } catch (SQLException e) {
            throw new DatabaseException(e);
        }
    }

    public <T> List<T> query(String sql, RowMapper<T> mapper, Object... params) {
        try {
            return withLock(c -> query(c, sql, mapper, params));
        } catch (SQLException e) {
            throw new DatabaseException(e);
        }
    }

    public static <T> List<T> query(Connection c, String sql, RowMapper<T> mapper, Object... params) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql)) {
            bind(statement, params);
            try (ResultSet rs = statement.executeQuery()) {
                List<T> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(mapper.map(rs));
                }
                return result;
            }
        }
    }

    public <T> Optional<T> one(String sql, RowMapper<T> mapper, Object... params) {
        List<T> result = query(sql, mapper, params);
        return result.isEmpty() ? Optional.empty() : Optional.ofNullable(result.get(0));
    }

    public int update(String sql, Object... params) {
        try {
            return withLock(c -> update(c, sql, params));
        } catch (SQLException e) {
            throw new DatabaseException(e);
        }
    }

    public static int update(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql)) {
            bind(statement, params);
            return statement.executeUpdate();
        }
    }

    public long insert(String sql, Object... params) {
        try {
            return withLock(c -> insert(c, sql, params));
        } catch (SQLException e) {
            throw new DatabaseException(e);
        }
    }

    public static long insert(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bind(statement, params);
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : -1;
            }
        }
    }

    private static void bind(PreparedStatement statement, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            Object param = params[i];
            if (param instanceof Boolean bool) {
                statement.setInt(i + 1, bool ? 1 : 0);
            } else {
                statement.setObject(i + 1, param);
            }
        }
    }

    public static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    @Override
    public void close() {
        lock.lock();
        try {
            connection.close();
        } catch (SQLException ignored) {
            // closing anyway
        } finally {
            lock.unlock();
        }
    }

    public static final class DatabaseException extends RuntimeException {
        public DatabaseException(Throwable cause) {
            super(cause.getMessage(), cause);
        }
    }
}
