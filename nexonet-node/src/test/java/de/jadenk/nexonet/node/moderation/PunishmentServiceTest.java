package de.jadenk.nexonet.node.moderation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.notify.Notifier;
import de.jadenk.nexonet.protocol.Protocol;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PunishmentServiceTest {

    private static final String UUID = "069a79f4-44e9-4726-a5be-fca90e38aaf5";

    @TempDir
    Path dir;

    private PunishmentService punishments;
    private final List<JsonNode> sent = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        Database db = new Database(dir.resolve("test.db"));
        db.migrate();
        punishments = new PunishmentService(db);
        punishments.setBroadcaster(sent::add);
    }

    @Test
    void banIsSentToBridgesAndCanBeLifted() {
        var ban = punishments.create("ban", UUID, "Notch", "Cheating", 3600, "jaden");
        assertTrue(ban.active(System.currentTimeMillis()));
        JsonNode snapshot = sent.get(sent.size() - 1);
        assertEquals(Protocol.PUNISHMENTS, snapshot.path("t").asText());
        assertEquals(UUID, snapshot.path("bans").path(0).path("u").asText());
        assertTrue(snapshot.path("mutes").isEmpty());

        punishments.revoke(ban.id(), "jaden");
        assertTrue(punishments.active().isEmpty());
        assertTrue(sent.get(sent.size() - 1).path("bans").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> punishments.revoke(ban.id(), "jaden"));
    }

    @Test
    void newPunishmentReplacesTheOldOneOfTheSameKind() {
        punishments.create("mute", UUID, "Notch", "Spam", 600, "jaden");
        var permanent = punishments.create("mute", UUID, "Notch", "Spam, nochmal", 0, "jaden");
        assertNull(permanent.expiresAt());
        assertEquals(1, punishments.active().size());
        assertEquals(2, punishments.history(UUID).size());
        assertFalse(punishments.history(UUID).get(1).active(System.currentTimeMillis()));
    }

    @Test
    void rejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> punishments.create("kick", UUID, "Notch", "x", 0, "jaden"));
        assertThrows(IllegalArgumentException.class, () -> punishments.create("ban", "kein-uuid", "Notch", "x", 0, "jaden"));
        assertThrows(IllegalArgumentException.class, () -> punishments.create("ban", UUID, "Notch", " ", 0, "jaden"));
        assertThrows(IllegalArgumentException.class, () -> punishments.create("ban", UUID, "Notch", "x\ny", 0, "jaden"));
    }

    @Test
    void onlyDiscordWebhooksAreAccepted() {
        assertTrue("https://discord.com/api/webhooks/123456789012345678/abcdefghijklmnopqrstuvwxyz_-ABCDE".matches(Notifier.WEBHOOK_PATTERN));
        assertFalse("https://evil.example/api/webhooks/123456789012345678/abcdefghijklmnopqrstuvwxyz".matches(Notifier.WEBHOOK_PATTERN));
        assertFalse("http://discord.com/api/webhooks/123456789012345678/abcdefghijklmnopqrstuvwxyz".matches(Notifier.WEBHOOK_PATTERN));
    }
}
