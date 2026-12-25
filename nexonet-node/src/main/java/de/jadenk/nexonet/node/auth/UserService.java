package de.jadenk.nexonet.node.auth;

import de.jadenk.nexonet.node.util.Ids;
import at.favre.lib.crypto.bcrypt.BCrypt;
import com.fasterxml.jackson.core.type.TypeReference;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.util.Ids;
import de.jadenk.nexonet.node.util.Json;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Panel users and roles, stored in the head node database. */
public final class UserService {

    public record Role(long id, String name, String description, String color, List<String> permissions,
                       boolean system, long createdAt) {
    }

    /**
     * A panel user. {@code access} limits every task and template permission of the roles to these tasks,
     * wildcards and {@code #categories}; empty means no limit.
     */
    public record User(long id, String username, String email, boolean totpEnabled, boolean disabled, long createdAt,
                       Long lastLoginAt, List<Role> roles, List<String> access) {

        public List<String> grants() {
            List<String> grants = new ArrayList<>();
            for (Role role : roles) {
                grants.addAll(role.permissions());
            }
            return grants;
        }
    }

    public static final String ADMIN_ROLE = "Administrator";
    private static final int BCRYPT_COST = 12;
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };
    /** Used to keep login timing identical for unknown usernames. */
    private static final String DUMMY_HASH = BCrypt.withDefaults().hashToString(BCRYPT_COST, "nexonet".toCharArray());

    private final Database db;

    public UserService(Database db) {
        this.db = db;
    }

    /* ---------------------------------------------------------------- validation */

    public static void validateUsername(String username) {
        if (username == null || !username.matches("[A-Za-z0-9_.\\-]{3,32}")) {
            throw new IllegalArgumentException("Benutzername: 3–32 Zeichen, nur Buchstaben, Zahlen, Punkt, Unterstrich und Bindestrich");
        }
    }

    public static void validatePassword(String password) {
        if (password == null || password.length() < 10) {
            throw new IllegalArgumentException("Das Passwort muss mindestens 10 Zeichen lang sein");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("Das Passwort darf höchstens 72 Byte lang sein");
        }
    }

    public static String validateEmail(String email, boolean required) {
        String value = email == null ? "" : email.trim();
        if (value.isEmpty() && !required) return "";
        try {
            jakarta.mail.internet.InternetAddress address = new jakarta.mail.internet.InternetAddress(value, true);
            address.validate();
            if (value.length() > 254 || !value.equals(address.getAddress()) || !value.contains("@")
                    || value.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("Ungültige E-Mail-Adresse");
            }
        } catch (jakarta.mail.internet.AddressException e) {
            throw new IllegalArgumentException("Ungültige E-Mail-Adresse");
        }
        return value;
    }

    public void setEmail(long userId, String email) {
        String value = validateEmail(email, true);
        if (!value.isEmpty() && db.one("SELECT id FROM users WHERE email = ? COLLATE NOCASE AND id <> ?",
                rs -> rs.getLong(1), value, userId).isPresent()) {
            throw new IllegalArgumentException("Diese E-Mail-Adresse wird bereits verwendet");
        }
        db.transaction(c -> {
            Database.update(c, "UPDATE users SET email = ? WHERE id = ?", value, userId);
            Database.update(c, "DELETE FROM password_resets WHERE user_id = ?", userId);
            return null;
        });
    }

    private static String hash(String password) {
        return BCrypt.withDefaults().hashToString(BCRYPT_COST, password.toCharArray());
    }

    private static boolean matches(String password, String hash) {
        if (password == null || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            BCrypt.verifyer().verify("x".toCharArray(), DUMMY_HASH);
            return false;
        }
        return BCrypt.verifyer().verify(password.toCharArray(), hash).verified;
    }

    /* ---------------------------------------------------------------- users */

    public long countUsers() {
        return db.one("SELECT COUNT(*) FROM users", rs -> rs.getLong(1)).orElse(0L);
    }

    public List<User> listUsers() {
        Map<Long, List<Role>> roles = rolesByUser();
        return db.query("SELECT * FROM users ORDER BY username COLLATE NOCASE",
                rs -> mapUser(rs, roles.getOrDefault(rs.getLong("id"), List.of())));
    }

    public Optional<User> findUser(long id) {
        Map<Long, List<Role>> roles = rolesByUser();
        return db.one("SELECT * FROM users WHERE id = ?",
                rs -> mapUser(rs, roles.getOrDefault(rs.getLong("id"), List.of())), id);
    }

    public Optional<User> findUser(String username) {
        Map<Long, List<Role>> roles = rolesByUser();
        return db.one("SELECT * FROM users WHERE username = ?",
                rs -> mapUser(rs, roles.getOrDefault(rs.getLong("id"), List.of())), username);
    }

    /** Returns the user when the password is correct. Runs in constant time for unknown users. */
    public Optional<User> verifyPassword(String username, String password) {
        Optional<String[]> row = db.one("SELECT id, password_hash FROM users WHERE username = ?",
                rs -> new String[]{String.valueOf(rs.getLong(1)), rs.getString(2)}, username);
        if (row.isEmpty()) {
            matches(password == null ? "" : password, DUMMY_HASH);
            return Optional.empty();
        }
        if (!matches(password, row.get()[1])) {
            return Optional.empty();
        }
        return findUser(Long.parseLong(row.get()[0]));
    }

    public boolean checkPassword(long userId, String password) {
        return db.one("SELECT password_hash FROM users WHERE id = ?", rs -> rs.getString(1), userId)
                .map(hash -> matches(password, hash))
                .orElse(false);
    }

    public User createUser(String username, String password, Collection<Long> roleIds) {
        return createUser(username, password, roleIds, List.of());
    }

    public User createUser(String username, String password, Collection<Long> roleIds, List<String> access) {
        return createUser(username, password, "", roleIds, access);
    }

    public User createUser(String username, String password, String email, Collection<Long> roleIds, List<String> access) {
        return createUser(username, password, email, roleIds, access, null, 0);
    }

    public User createInvitedUser(String username, String email, Collection<Long> roleIds, List<String> access,
                                  String token, long expiresAt) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}") || expiresAt <= System.currentTimeMillis())
            throw new IllegalArgumentException("Ungültiger Einladungslink");
        validateEmail(email, true);
        return createUser(username, Ids.token(32), email, roleIds, access, token, expiresAt);
    }

    private User createUser(String username, String password, String email, Collection<Long> roleIds, List<String> access,
                            String invitationToken, long expiresAt) {
        validateUsername(username);
        validatePassword(password);
        String cleanEmail = validateEmail(email, false);
        if (!cleanEmail.isEmpty() && db.one("SELECT id FROM users WHERE email = ? COLLATE NOCASE",
                rs -> rs.getLong(1), cleanEmail).isPresent()) {
            throw new IllegalArgumentException("Diese E-Mail-Adresse wird bereits verwendet");
        }
        String accessJson = Json.write(cleanAccess(access));
        if (findUser(username).isPresent()) {
            throw new IllegalArgumentException("Benutzername ist bereits vergeben");
        }
        long now = System.currentTimeMillis();
        String hash = hash(password);
        long id = db.transaction(c -> {
            long newId = Database.insert(c,
                    "INSERT INTO users (username, password_hash, created_at, password_changed_at, access, email) VALUES (?, ?, ?, ?, ?, ?)",
                    username, hash, now, now, accessJson, cleanEmail);
            for (Long roleId : new LinkedHashSet<>(roleIds)) {
                Database.update(c, "INSERT INTO user_roles (user_id, role_id) VALUES (?, ?)", newId, roleId);
            }
            if (invitationToken != null) {
                Database.update(c, "INSERT INTO password_resets (user_id, token_hash, expires_at) VALUES (?, ?, ?)",
                        newId, Ids.sha256Hex(invitationToken), expiresAt);
            }
            return newId;
        });
        return findUser(id).orElseThrow();
    }

    public void setRoles(long userId, Collection<Long> roleIds) {
        db.transaction(c -> {
            Database.update(c, "DELETE FROM user_roles WHERE user_id = ?", userId);
            for (Long roleId : new LinkedHashSet<>(roleIds)) {
                Database.update(c, "INSERT INTO user_roles (user_id, role_id) VALUES (?, ?)", userId, roleId);
            }
            return null;
        });
    }

    public void setAccess(long userId, List<String> access) {
        db.update("UPDATE users SET access = ? WHERE id = ?", Json.write(cleanAccess(access)), userId);
    }

    /** Checks and cleans an access limit: tasks, wildcards ({@code BedWars*}) or categories ({@code #Freunde}). */
    public static List<String> cleanAccess(List<String> access) {
        List<String> clean = new ArrayList<>();
        if (access == null) {
            return clean;
        }
        for (String entry : access) {
            String value = entry == null ? "" : entry.trim();
            if (value.isEmpty()) {
                continue;
            }
            if (!value.matches(PermissionSet.SCOPE_PATTERN)) {
                throw new IllegalArgumentException("Ungültiger Zugriff: " + entry + " (Task, Task* oder #Kategorie)");
            }
            if (clean.stream().noneMatch(value::equalsIgnoreCase)) {
                clean.add(value);
            }
        }
        if (clean.size() > 100) {
            throw new IllegalArgumentException("Höchstens 100 Einträge beim Zugriff");
        }
        return clean;
    }

    public void setDisabled(long userId, boolean disabled) {
        db.transaction(c -> {
            Database.update(c, "UPDATE users SET disabled = ? WHERE id = ?", disabled, userId);
            if (disabled) Database.update(c, "DELETE FROM password_resets WHERE user_id = ?", userId);
            return null;
        });
    }

    public Optional<User> findByEmail(String email) {
        return db.one("SELECT id FROM users WHERE email = ? COLLATE NOCASE AND email <> ''",
                rs -> rs.getLong(1), email).flatMap(this::findUser);
    }

    public void createPasswordReset(long userId, String token, long expiresAt) {
        db.update("INSERT INTO password_resets (user_id, token_hash, expires_at) VALUES (?, ?, ?) "
                        + "ON CONFLICT(user_id) DO UPDATE SET token_hash = excluded.token_hash, expires_at = excluded.expires_at",
                userId, de.jadenk.nexonet.node.util.Ids.sha256Hex(token), expiresAt);
    }

    public record PasswordResetState(String hash, long expiresAt) {}

    public Optional<PasswordResetState> replacePasswordReset(long userId, String email, String token, long expiresAt) {
        return db.transaction(c -> {
            if (Database.query(c, "SELECT id FROM users WHERE id = ? AND email = ? AND disabled = 0",
                    rs -> rs.getLong(1), userId, email).isEmpty()) {
                throw new IllegalArgumentException("Konto oder E-Mail-Adresse wurde inzwischen geändert");
            }
            List<PasswordResetState> previous = Database.query(c,
                    "SELECT token_hash, expires_at FROM password_resets WHERE user_id = ?",
                    rs -> new PasswordResetState(rs.getString(1), rs.getLong(2)), userId);
            Database.update(c, "INSERT INTO password_resets (user_id, token_hash, expires_at) VALUES (?, ?, ?) "
                            + "ON CONFLICT(user_id) DO UPDATE SET token_hash = excluded.token_hash, expires_at = excluded.expires_at",
                    userId, Ids.sha256Hex(token), expiresAt);
            return previous.stream().findFirst();
        });
    }

    public void restorePasswordReset(long userId, String failedToken, Optional<PasswordResetState> previous) {
        db.transaction(c -> {
            if (previous.isPresent()) {
                PasswordResetState state = previous.get();
                Database.update(c, "UPDATE password_resets SET token_hash = ?, expires_at = ? WHERE user_id = ? AND token_hash = ?",
                        state.hash(), state.expiresAt(), userId, Ids.sha256Hex(failedToken));
            } else {
                Database.update(c, "DELETE FROM password_resets WHERE user_id = ? AND token_hash = ?",
                        userId, Ids.sha256Hex(failedToken));
            }
            return null;
        });
    }

    public boolean resetPassword(String token, String password) {
        validatePassword(password);
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) return false;
        String hashed = hash(password);
        String tokenHash = de.jadenk.nexonet.node.util.Ids.sha256Hex(token);
        return db.transaction(c -> {
            List<Long> users = Database.query(c, "SELECT r.user_id FROM password_resets r JOIN users u ON u.id = r.user_id "
                            + "WHERE r.token_hash = ? AND r.expires_at > ? AND u.disabled = 0",
                    rs -> rs.getLong(1), tokenHash, System.currentTimeMillis());
            if (users.isEmpty()) return false;
            long id = users.get(0);
            Database.update(c, "DELETE FROM password_resets WHERE user_id = ?", id);
            Database.update(c, "UPDATE users SET password_hash = ?, password_changed_at = ? WHERE id = ?",
                    hashed, System.currentTimeMillis(), id);
            Database.update(c, "DELETE FROM sessions WHERE user_id = ?", id);
            Database.update(c, "DELETE FROM trusted_devices WHERE user_id = ?", id);
            return true;
        });
    }

    public void setPassword(long userId, String password) {
        validatePassword(password);
        String hashed = hash(password);
        db.transaction(c -> {
            Database.update(c, "UPDATE users SET password_hash = ?, password_changed_at = ? WHERE id = ?",
                    hashed, System.currentTimeMillis(), userId);
            Database.update(c, "DELETE FROM password_resets WHERE user_id = ?", userId);
            // remembered browsers skip the 2FA code – after a new password they ask again
            Database.update(c, "DELETE FROM trusted_devices WHERE user_id = ?", userId);
            return null;
        });
    }

    public void deleteUser(long userId) {
        db.update("DELETE FROM users WHERE id = ?", userId);
    }

    public void touchLogin(long userId) {
        db.update("UPDATE users SET last_login_at = ? WHERE id = ?", System.currentTimeMillis(), userId);
    }

    public Optional<String> totpSecret(long userId) {
        return db.one("SELECT totp_secret FROM users WHERE id = ?", rs -> rs.getString(1), userId);
    }

    public void setTotp(long userId, String secret, boolean enabled) {
        db.update("UPDATE users SET totp_secret = ?, totp_enabled = ? WHERE id = ?", secret, enabled, userId);
    }

    public boolean enableTotp(long userId, String secret, String currentSession) {
        return db.transaction(c -> {
            int changed = Database.update(c, "UPDATE users SET totp_secret = ?, totp_enabled = 1 "
                    + "WHERE id = ? AND disabled = 0 AND totp_enabled = 0", secret, userId);
            if (changed == 0) return false;
            if (currentSession == null) {
                Database.update(c, "DELETE FROM sessions WHERE user_id = ?", userId);
            } else {
                Database.update(c, "DELETE FROM sessions WHERE user_id = ? AND id_hash <> ?", userId, Ids.sha256Hex(currentSession));
            }
            return true;
        });
    }

    public PermissionSet permissions(User user) {
        if (user == null || user.disabled()) {
            return PermissionSet.EMPTY;
        }
        return PermissionSet.of(user.grants(), user.access());
    }

    /** Number of enabled users that hold the wildcard permission. */
    public long activeAdminCount() {
        return listUsers().stream()
                .filter(u -> !u.disabled())
                .filter(u -> permissions(u).isAdmin())
                .count();
    }

    private User mapUser(ResultSet rs, List<Role> roles) throws SQLException {
        return new User(
                rs.getLong("id"),
                rs.getString("username"),
                rs.getString("email"),
                rs.getInt("totp_enabled") == 1,
                rs.getInt("disabled") == 1,
                rs.getLong("created_at"),
                Database.nullableLong(rs, "last_login_at"),
                roles,
                List.copyOf(Json.read(rs.getString("access"), STRING_LIST)));
    }

    /* ---------------------------------------------------------------- roles */

    private Map<Long, List<Role>> rolesByUser() {
        Map<Long, Role> roles = new LinkedHashMap<>();
        for (Role role : listRoles()) {
            roles.put(role.id(), role);
        }
        Map<Long, List<Role>> result = new LinkedHashMap<>();
        db.query("SELECT user_id, role_id FROM user_roles", rs -> {
            Role role = roles.get(rs.getLong(2));
            if (role != null) {
                result.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(role);
            }
            return null;
        });
        return result;
    }

    public List<Role> listRoles() {
        return db.query("SELECT * FROM roles ORDER BY system DESC, name COLLATE NOCASE", UserService::mapRole);
    }

    public Optional<Role> findRole(long id) {
        return db.one("SELECT * FROM roles WHERE id = ?", UserService::mapRole, id);
    }

    public Optional<Role> findRole(String name) {
        return db.one("SELECT * FROM roles WHERE name = ?", UserService::mapRole, name);
    }

    public Role createRole(String name, String description, String color, List<String> permissions) {
        validateRoleName(name);
        if (findRole(name).isPresent()) {
            throw new IllegalArgumentException("Eine Rolle mit diesem Namen existiert bereits");
        }
        List<String> clean = cleanGrants(permissions);
        long id = db.insert("INSERT INTO roles (name, description, color, permissions, created_at) VALUES (?, ?, ?, ?, ?)",
                name.trim(), description == null ? "" : description.trim(), cleanColor(color), Json.write(clean),
                System.currentTimeMillis());
        return findRole(id).orElseThrow();
    }

    public Role updateRole(long id, String name, String description, String color, List<String> permissions) {
        Role existing = findRole(id).orElseThrow(() -> new IllegalArgumentException("Rolle nicht gefunden"));
        validateRoleName(name);
        Optional<Role> clash = findRole(name);
        if (clash.isPresent() && clash.get().id() != id) {
            throw new IllegalArgumentException("Eine Rolle mit diesem Namen existiert bereits");
        }
        List<String> clean = existing.system() ? existing.permissions() : cleanGrants(permissions);
        String finalName = existing.system() ? existing.name() : name.trim();
        db.update("UPDATE roles SET name = ?, description = ?, color = ?, permissions = ? WHERE id = ?",
                finalName, description == null ? "" : description.trim(), cleanColor(color), Json.write(clean), id);
        return findRole(id).orElseThrow();
    }

    public void deleteRole(long id) {
        Role role = findRole(id).orElseThrow(() -> new IllegalArgumentException("Rolle nicht gefunden"));
        if (role.system()) {
            throw new IllegalArgumentException("Systemrollen können nicht gelöscht werden");
        }
        db.update("DELETE FROM roles WHERE id = ?", id);
    }

    public void ensureDefaultRoles() {
        long now = System.currentTimeMillis();
        if (findRole(ADMIN_ROLE).isEmpty()) {
            db.insert("INSERT INTO roles (name, description, color, permissions, system, created_at) VALUES (?, ?, ?, ?, 1, ?)",
                    ADMIN_ROLE, "Voller Zugriff auf alles", "#e3b23c", Json.write(List.of("*")), now);
        }
        if (listRoles().size() == 1) {
            db.insert("INSERT INTO roles (name, description, color, permissions, created_at) VALUES (?, ?, ?, ?, ?)",
                    "Moderator", "Konsole und Spieler aller Server, ohne Dateien", "#58b56f",
                    Json.write(List.of("services.view", "services.console", "services.command", "services.players",
                            "services.power", "tasks.view")), now);
            db.insert("INSERT INTO roles (name, description, color, permissions, created_at) VALUES (?, ?, ?, ?, ?)",
                    "Beobachter", "Nur lesender Zugriff auf Services und Nodes", "#8fa39a",
                    Json.write(List.of("services.view", "tasks.view", "nodes.view")), now);
        }
    }

    /**
     * 1.9.0 split task editing: tasks.edit alone no longer covers memory, software and the advanced settings.
     * Roles that had tasks.edit get the three new rights with the same scope once, so nothing changes for them.
     *
     * @return how many roles were changed
     */
    public int splitTaskEditGrants() {
        int changed = 0;
        for (Role role : listRoles()) {
            List<String> grants = new ArrayList<>(role.permissions());
            boolean touched = false;
            for (String grant : role.permissions()) {
                int at = grant.indexOf('@');
                String key = at < 0 ? grant : grant.substring(0, at);
                if (!key.equals("tasks.edit")) {
                    continue;
                }
                String scope = at < 0 ? "" : grant.substring(at);
                for (String extra : List.of("tasks.resources", "tasks.software", "tasks.build", "tasks.java", "tasks.advanced")) {
                    if (!grants.contains(extra + scope)) {
                        grants.add(extra + scope);
                        touched = true;
                    }
                }
            }
            if (touched) {
                db.update("UPDATE roles SET permissions = ? WHERE id = ?", Json.write(grants), role.id());
                changed++;
            }
        }
        return changed;
    }

    /**
     * When a right is split up, roles that had {@code from} also get {@code to} with the same scope, once, so they
     * keep what they could do (1.9.1: tasks.software → tasks.java, 1.9.2: tasks.software → tasks.build).
     *
     * @return how many roles were changed
     */
    public int grantAlongside(String from, String to) {
        int changed = 0;
        for (Role role : listRoles()) {
            List<String> grants = new ArrayList<>(role.permissions());
            boolean touched = false;
            for (String grant : role.permissions()) {
                int at = grant.indexOf('@');
                if (!(at < 0 ? grant : grant.substring(0, at)).equals(from)) {
                    continue;
                }
                String extra = to + (at < 0 ? "" : grant.substring(at));
                if (!grants.contains(extra)) {
                    grants.add(extra);
                    touched = true;
                }
            }
            if (touched) {
                db.update("UPDATE roles SET permissions = ? WHERE id = ?", Json.write(grants), role.id());
                changed++;
            }
        }
        return changed;
    }

    private static void validateRoleName(String name) {
        if (name == null || name.isBlank() || name.trim().length() > 40) {
            throw new IllegalArgumentException("Rollenname: 1–40 Zeichen");
        }
    }

    private static String cleanColor(String color) {
        return color != null && color.matches("#[0-9a-fA-F]{6}") ? color.toLowerCase() : "#8fa39a";
    }

    private static List<String> cleanGrants(List<String> permissions) {
        List<String> clean = new ArrayList<>();
        if (permissions == null) {
            return clean;
        }
        for (String grant : permissions) {
            String normalized = PermissionSet.normalize(grant);
            if (normalized == null) {
                throw new IllegalArgumentException("Ungültige Berechtigung: " + grant);
            }
            if (!clean.contains(normalized)) {
                clean.add(normalized);
            }
        }
        return clean;
    }

    private static Role mapRole(ResultSet rs) throws SQLException {
        return new Role(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("color"),
                Json.read(rs.getString("permissions"), STRING_LIST),
                rs.getInt("system") == 1,
                rs.getLong("created_at"));
    }
}
