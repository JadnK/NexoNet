package de.jadenk.nexonet.node.auth;

import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.util.Ids;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Browser sessions, personal API tokens and brute-force protection for the login.
 * Only SHA-256 hashes of session ids and tokens are stored.
 */
public final class SessionService {

    public static final String COOKIE = "nexonet_session";
    public static final String TOKEN_PREFIX = "nxt_";

    public record Session(String idHash, long userId, long createdAt, long expiresAt, long lastSeenAt,
                          String ip, String userAgent) {
    }

    public record ApiToken(long id, long userId, String name, String prefix, long createdAt, Long expiresAt,
                           Long lastUsedAt) {
    }

    public record CreatedToken(ApiToken token, String plaintext) {
    }

    private record Attempts(int failures, long lockedUntil, long windowStart) {
    }

    private final Database db;
    private final Supplier<Duration> sessionTtl;
    private final Map<String, Attempts> attempts = new ConcurrentHashMap<>();

    public SessionService(Database db, Supplier<Duration> sessionTtl) {
        this.db = db;
        this.sessionTtl = sessionTtl;
    }

    /* ---------------------------------------------------------------- sessions */

    public String create(long userId, String ip, String userAgent) {
        String token = Ids.token(32);
        long now = System.currentTimeMillis();
        db.update("INSERT INTO sessions (id_hash, user_id, created_at, expires_at, last_seen_at, ip, user_agent) VALUES (?, ?, ?, ?, ?, ?, ?)",
                Ids.sha256Hex(token), userId, now, now + sessionTtl.get().toMillis(), now, ip,
                userAgent == null ? null : userAgent.substring(0, Math.min(200, userAgent.length())));
        return token;
    }

    public Optional<String> credentialSnapshot(String username) {
        return db.one("SELECT password_hash FROM users WHERE username = ? COLLATE NOCASE",
                rs -> rs.getString(1), username);
    }

    public Optional<String> createAfterLogin(long userId, String ip, String userAgent, boolean totpEnabled,
                                             String totpSecret, String passwordHash) {
        String token = Ids.token(32);
        long now = System.currentTimeMillis();
        int inserted = db.update("INSERT INTO sessions (id_hash, user_id, created_at, expires_at, last_seen_at, ip, user_agent) "
                        + "SELECT ?, id, ?, ?, ?, ?, ? FROM users WHERE id = ? AND disabled = 0 AND totp_enabled = ? "
                        + "AND (? = 0 OR totp_secret = ?) AND password_hash = ?",
                Ids.sha256Hex(token), now, now + sessionTtl.get().toMillis(), now, ip,
                userAgent == null ? null : userAgent.substring(0, Math.min(200, userAgent.length())),
                userId, totpEnabled, totpEnabled, totpSecret, passwordHash);
        return inserted == 1 ? Optional.of(token) : Optional.empty();
    }

    /* ---------------------------------------------------------------- remembered devices (2FA) */

    public static final String TRUST_COOKIE = "nexonet_trust";
    public static final java.time.Duration TRUST_TTL = java.time.Duration.ofDays(30);

    /** Remembers this browser: the 2FA code is skipped for 30 days, as long as the 2FA secret stays the same. */
    public String trustDevice(long userId, String totpSecret, String ip, String userAgent) {
        String token = Ids.token(32);
        long now = System.currentTimeMillis();
        db.update("INSERT INTO trusted_devices (id_hash, user_id, secret_hash, created_at, expires_at, last_used_at, ip, user_agent) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                Ids.sha256Hex(token), userId, Ids.sha256Hex(totpSecret), now, now + TRUST_TTL.toMillis(), now, ip,
                userAgent == null ? null : userAgent.substring(0, Math.min(200, userAgent.length())));
        return token;
    }

    /** True if the token remembers this browser for this user and their current 2FA secret. */
    public boolean isTrusted(String token, long userId, String totpSecret) {
        if (token == null || token.isBlank() || totpSecret == null) {
            return false;
        }
        String hash = Ids.sha256Hex(token);
        long now = System.currentTimeMillis();
        boolean ok = db.one("SELECT 1 FROM trusted_devices WHERE id_hash = ? AND user_id = ? AND secret_hash = ? AND expires_at > ?",
                rs -> true, hash, userId, Ids.sha256Hex(totpSecret), now).isPresent();
        if (ok) {
            db.update("UPDATE trusted_devices SET last_used_at = ? WHERE id_hash = ?", now, hash);
        }
        return ok;
    }

    public int trustedDeviceCount(long userId) {
        return db.one("SELECT COUNT(*) FROM trusted_devices WHERE user_id = ? AND expires_at > ?",
                rs -> rs.getInt(1), userId, System.currentTimeMillis()).orElse(0);
    }

    public void forgetDevices(long userId) {
        db.update("DELETE FROM trusted_devices WHERE user_id = ?", userId);
    }

    public Optional<Session> validate(String token) {
        if (token == null || token.length() < 20 || token.length() > 100) {
            return Optional.empty();
        }
        String hash = Ids.sha256Hex(token);
        Optional<Session> session = db.one("SELECT * FROM sessions WHERE id_hash = ?", SessionService::mapSession, hash);
        long now = System.currentTimeMillis();
        if (session.isEmpty()) {
            return Optional.empty();
        }
        if (session.get().expiresAt() < now) {
            db.update("DELETE FROM sessions WHERE id_hash = ?", hash);
            return Optional.empty();
        }
        if (now - session.get().lastSeenAt() > 60_000) {
            db.update("UPDATE sessions SET last_seen_at = ?, expires_at = ? WHERE id_hash = ?",
                    now, now + sessionTtl.get().toMillis(), hash);
        }
        return session;
    }

    public void revoke(String token) {
        if (token != null) {
            db.update("DELETE FROM sessions WHERE id_hash = ?", Ids.sha256Hex(token));
        }
    }

    public void revokeByHash(long userId, String idHash) {
        db.update("DELETE FROM sessions WHERE id_hash = ? AND user_id = ?", idHash, userId);
    }

    public void revokeAll(long userId) {
        db.update("DELETE FROM sessions WHERE user_id = ?", userId);
        forgetDevices(userId);
    }

    public void revokeOthers(long userId, String keepToken) {
        db.update("DELETE FROM sessions WHERE user_id = ? AND id_hash <> ?", userId, Ids.sha256Hex(keepToken));
    }

    public List<Session> sessionsOf(long userId) {
        return db.query("SELECT * FROM sessions WHERE user_id = ? ORDER BY last_seen_at DESC",
                SessionService::mapSession, userId);
    }

    public void cleanup() {
        db.update("DELETE FROM sessions WHERE expires_at < ?", System.currentTimeMillis());
        db.update("DELETE FROM trusted_devices WHERE expires_at < ?", System.currentTimeMillis());
        long now = System.currentTimeMillis();
        attempts.entrySet().removeIf(e -> e.getValue().lockedUntil() < now && now - e.getValue().windowStart() > 3_600_000);
    }

    private static Session mapSession(ResultSet rs) throws SQLException {
        return new Session(rs.getString("id_hash"), rs.getLong("user_id"), rs.getLong("created_at"),
                rs.getLong("expires_at"), rs.getLong("last_seen_at"), rs.getString("ip"), rs.getString("user_agent"));
    }

    /* ---------------------------------------------------------------- API tokens */

    public CreatedToken createApiToken(long userId, String name, Integer days) {
        if (name == null || name.isBlank() || name.length() > 60) {
            throw new IllegalArgumentException("Name: 1–60 Zeichen");
        }
        String secret = TOKEN_PREFIX + Ids.token(32);
        long now = System.currentTimeMillis();
        Long expires = days == null || days <= 0 ? null : now + Duration.ofDays(days).toMillis();
        long id = db.insert("INSERT INTO api_tokens (user_id, name, token_hash, prefix, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?)",
                userId, name.trim(), Ids.sha256Hex(secret), secret.substring(0, 10), now, expires);
        ApiToken token = db.one("SELECT * FROM api_tokens WHERE id = ?", SessionService::mapToken, id).orElseThrow();
        return new CreatedToken(token, secret);
    }

    public Optional<ApiToken> validateApiToken(String secret) {
        if (secret == null || !secret.startsWith(TOKEN_PREFIX) || secret.length() > 100) {
            return Optional.empty();
        }
        Optional<ApiToken> token = db.one("SELECT * FROM api_tokens WHERE token_hash = ?", SessionService::mapToken,
                Ids.sha256Hex(secret));
        long now = System.currentTimeMillis();
        if (token.isEmpty() || (token.get().expiresAt() != null && token.get().expiresAt() < now)) {
            return Optional.empty();
        }
        if (token.get().lastUsedAt() == null || now - token.get().lastUsedAt() > 60_000) {
            db.update("UPDATE api_tokens SET last_used_at = ? WHERE id = ?", now, token.get().id());
        }
        return token;
    }

    public List<ApiToken> tokensOf(long userId) {
        return db.query("SELECT * FROM api_tokens WHERE user_id = ? ORDER BY created_at DESC",
                SessionService::mapToken, userId);
    }

    public boolean deleteApiToken(long userId, long id) {
        return db.update("DELETE FROM api_tokens WHERE id = ? AND user_id = ?", id, userId) > 0;
    }

    private static ApiToken mapToken(ResultSet rs) throws SQLException {
        return new ApiToken(rs.getLong("id"), rs.getLong("user_id"), rs.getString("name"), rs.getString("prefix"),
                rs.getLong("created_at"), Database.nullableLong(rs, "expires_at"),
                Database.nullableLong(rs, "last_used_at"));
    }

    /* ---------------------------------------------------------------- login throttle */

    /** Seconds until {@code key} may try again, or 0 when it is not locked. */
    public long lockedFor(String key) {
        Attempts state = attempts.get(key);
        if (state == null) {
            return 0;
        }
        long remaining = state.lockedUntil() - System.currentTimeMillis();
        return remaining > 0 ? (remaining + 999) / 1000 : 0;
    }

    public void recordFailure(String key) {
        long now = System.currentTimeMillis();
        attempts.compute(key, (k, old) -> {
            if (old == null || now - old.windowStart() > 15 * 60_000) {
                return new Attempts(1, 0, now);
            }
            int failures = old.failures() + 1;
            long lock = 0;
            if (failures >= 5) {
                // 30 s, 60 s, 120 s … capped at 15 minutes
                long seconds = Math.min(900, 30L << Math.min(5, failures - 5));
                lock = now + seconds * 1000;
            }
            return new Attempts(failures, lock, old.windowStart());
        });
    }

    public void resetFailures(String key) {
        attempts.remove(key);
    }
}
