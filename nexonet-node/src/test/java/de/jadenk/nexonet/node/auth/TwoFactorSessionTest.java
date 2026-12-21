package de.jadenk.nexonet.node.auth;

import static org.junit.jupiter.api.Assertions.*;

import de.jadenk.nexonet.node.db.Database;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TwoFactorSessionTest {
    @TempDir Path dir;

    @Test
    void enablingTwoFactorRevokesOtherSessionsAndRejectsStaleLogins() throws Exception {
        try (Database db = new Database(dir.resolve("sessions.db"))) {
            db.migrate();
            UserService users = new UserService(db);
            SessionService sessions = new SessionService(db, () -> Duration.ofHours(1));
            var user = users.createUser("Alice", "password-for-test", List.of());
            String current = sessions.create(user.id(), "127.0.0.1", "test");
            String other = sessions.create(user.id(), "127.0.0.1", "test");
            String credential = sessions.credentialSnapshot("Alice").orElseThrow();

            assertTrue(users.enableTotp(user.id(), "ABCDEFGHIJKLMNOP", current));
            assertTrue(sessions.validate(current).isPresent());
            assertTrue(sessions.validate(other).isEmpty());
            assertTrue(sessions.createAfterLogin(user.id(), "127.0.0.1", "test", false, null, credential).isEmpty());
            assertTrue(sessions.createAfterLogin(user.id(), "127.0.0.1", "test", true, "wrong", credential).isEmpty());
            assertTrue(sessions.createAfterLogin(user.id(), "127.0.0.1", "test", true, "ABCDEFGHIJKLMNOP", credential).isPresent());
            assertFalse(users.enableTotp(user.id(), "DIFFERENTSECRET", current));
            users.setPassword(user.id(), "another-password");
            assertTrue(sessions.createAfterLogin(user.id(), "127.0.0.1", "test", true, "ABCDEFGHIJKLMNOP", credential).isEmpty());
        }
    }
}
