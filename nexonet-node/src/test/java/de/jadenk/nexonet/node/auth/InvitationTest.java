package de.jadenk.nexonet.node.auth;

import static org.junit.jupiter.api.Assertions.*;

import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.util.Ids;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InvitationTest {
    @TempDir Path dir;

    @Test
    void invitedUserCanSetPasswordOnceAndTokenIsStoredHashed() throws Exception {
        try (Database db = new Database(dir.resolve("invite.db"))) {
            db.migrate();
            UserService users = new UserService(db);
            String token = Ids.token(32);
            var user = users.createInvitedUser("Alice", "alice@example.com", List.of(), List.of(),
                    token, System.currentTimeMillis() + 60_000);
            assertNotEquals(token, db.one("SELECT token_hash FROM password_resets WHERE user_id = ?",
                    rs -> rs.getString(1), user.id()).orElseThrow());
            assertTrue(users.verifyPassword("Alice", "password-for-test").isEmpty());
            assertTrue(users.resetPassword(token, "password-for-test"));
            assertTrue(users.verifyPassword("Alice", "password-for-test").isPresent());
            assertFalse(users.resetPassword(token, "another-password"));
        }
    }

    @Test
    void expiredReplacedAndRevokedLinksCannotSetPassword() throws Exception {
        try (Database db = new Database(dir.resolve("links.db"))) {
            db.migrate();
            UserService users = new UserService(db);
            String original = Ids.token(32);
            var user = users.createInvitedUser("Alice", "alice@example.com", List.of(), List.of(),
                    original, System.currentTimeMillis() + 60_000);
            String expired = Ids.token(32);
            users.createPasswordReset(user.id(), expired, System.currentTimeMillis() - 1);
            assertFalse(users.resetPassword(original, "password-for-test"));
            assertFalse(users.resetPassword(expired, "password-for-test"));
            String changed = Ids.token(32);
            users.createPasswordReset(user.id(), changed, System.currentTimeMillis() + 60_000);
            users.setEmail(user.id(), "new@example.com");
            assertFalse(users.resetPassword(changed, "password-for-test"));
            String disabled = Ids.token(32);
            users.createPasswordReset(user.id(), disabled, System.currentTimeMillis() + 60_000);
            users.setDisabled(user.id(), true);
            assertFalse(users.resetPassword(disabled, "password-for-test"));
        }
    }

    @Test
    void invalidInvitationDoesNotCreateAnAccount() throws Exception {
        try (Database db = new Database(dir.resolve("invalid.db"))) {
            db.migrate();
            UserService users = new UserService(db);
            assertThrows(IllegalArgumentException.class, () -> users.createInvitedUser("Alice", "", List.of(), List.of(),
                    Ids.token(32), System.currentTimeMillis() + 60_000));
            assertThrows(IllegalArgumentException.class, () -> users.createInvitedUser("Alice", "alice@example.com", List.of(), List.of(),
                    "invalid", System.currentTimeMillis() + 60_000));
            assertEquals(0, users.countUsers());
        }

    }

    @Test
    void failedResendRestoresPreviousLinkButNotAfterPasswordChange() throws Exception {
        try (Database db = new Database(dir.resolve("resend.db"))) {
            db.migrate();
            UserService users = new UserService(db);
            String original = Ids.token(32);
            var user = users.createInvitedUser("Alice", "alice@example.com", List.of(), List.of(),
                    original, System.currentTimeMillis() + 60_000);
            String replacement = Ids.token(32);
            var previous = users.replacePasswordReset(user.id(), user.email(), replacement, System.currentTimeMillis() + 60_000);
            users.restorePasswordReset(user.id(), replacement, previous);
            assertTrue(users.resetPassword(original, "password-for-test"));
            assertFalse(users.resetPassword(replacement, "password-for-test"));

            var next = users.replacePasswordReset(user.id(), user.email(), replacement, System.currentTimeMillis() + 60_000);
            users.setPassword(user.id(), "another-password");
            users.restorePasswordReset(user.id(), replacement, next);
            assertFalse(users.resetPassword(replacement, "password-for-test"));
        }
    }
}
