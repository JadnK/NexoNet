package de.jadenk.nexonet.node.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.jadenk.nexonet.node.db.Database;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TrustedDeviceTest {
    @TempDir Path dir;

    @Test
    void rememberedBrowserIsBoundToUserSecretAndPassword() throws Exception {
        try (Database db = new Database(dir.resolve("t.db"))) {
            db.migrate();
            UserService users = new UserService(db);
            SessionService sessions = new SessionService(db, () -> Duration.ofHours(1));
            var alice = users.createUser("Alice", "password-for-test", List.of());
            var bob = users.createUser("Bob", "password-for-test", List.of());

            String token = sessions.trustDevice(alice.id(), "SECRETAAAAAAAAAA", "127.0.0.1", "test");
            assertTrue(sessions.isTrusted(token, alice.id(), "SECRETAAAAAAAAAA"));
            assertFalse(sessions.isTrusted(token, bob.id(), "SECRETAAAAAAAAAA"));
            assertFalse(sessions.isTrusted(token, alice.id(), "OTHERSECRETBBBBB"));
            assertFalse(sessions.isTrusted("nope", alice.id(), "SECRETAAAAAAAAAA"));
            assertFalse(sessions.isTrusted(null, alice.id(), "SECRETAAAAAAAAAA"));
            assertEquals(1, sessions.trustedDeviceCount(alice.id()));

            users.setPassword(alice.id(), "another-password");
            assertFalse(sessions.isTrusted(token, alice.id(), "SECRETAAAAAAAAAA"));

            String again = sessions.trustDevice(alice.id(), "SECRETAAAAAAAAAA", "127.0.0.1", "test");
            sessions.forgetDevices(alice.id());
            assertFalse(sessions.isTrusted(again, alice.id(), "SECRETAAAAAAAAAA"));
            assertEquals(0, sessions.trustedDeviceCount(alice.id()));
        }
    }
}
