package de.jadenk.nexonet.node.notify;

import static org.junit.jupiter.api.Assertions.*;

import de.jadenk.nexonet.node.auth.UserService;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.settings.SettingsService;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MailServiceTest {
    @TempDir Path dir;

    @Test
    void disabledByDefaultAndRequiresSecurePanelUrl() throws Exception {
        try (Database db = new Database(dir.resolve("test.db"))) {
            db.migrate();
            SettingsService settings = new SettingsService(db);
            MailService mail = new MailService(settings, new UserService(db));
            assertFalse(mail.enabled());
            assertThrows(IllegalArgumentException.class, () -> mail.test("test@example.com"));
            assertThrows(IllegalArgumentException.class, () -> settings.update(Map.of("mail.publicUrl", "http://example.com")));
            assertThrows(IllegalArgumentException.class, () -> settings.update(Map.of("mail.security", "NONE")));
            settings.update(Map.of("mail.enabled", "true", "mail.host", "smtp.example.com",
                    "mail.from", "sender@example.com", "mail.publicUrl", "https://panel.example.com"));
            assertTrue(mail.resetAvailable());
            settings.update(Map.of("mail.enabled", "false"));
            assertFalse(mail.resetAvailable());
            mail.shutdown();
        }
    }

    @Test
    void htmlEscapesContentAndLinks() {
        String html = MailService.html("<network>", "<title>", "<script>alert('x')</script>", "https://example.com/?a=1&b=2");
        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("&lt;network&gt;"));
        assertTrue(html.contains("&lt;title&gt;"));
        assertTrue(html.contains("a=1&amp;b=2"));
        String invitation = MailService.html("Netzwerk", "Einladung", "Hallo", "https://example.com/#reset=token", "Passwort festlegen");
        assertTrue(invitation.contains(">Passwort festlegen</a>"));
        assertTrue(invitation.contains("https://example.com/#reset=token"));
    }

    @Test
    void invitationRequiresConfiguredMail() throws Exception {
        try (Database db = new Database(dir.resolve("invitation.db"))) {
            db.migrate();
            UserService users = new UserService(db);
            var user = users.createUser("Alice", "password-for-test", "alice@example.com", java.util.List.of(), java.util.List.of());
            MailService mail = new MailService(new SettingsService(db), users);
            assertThrows(IllegalArgumentException.class, () -> mail.invitation(user, "token"));
            mail.shutdown();
        }
    }
}
