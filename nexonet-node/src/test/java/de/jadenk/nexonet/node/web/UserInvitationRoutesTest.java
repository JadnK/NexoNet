package de.jadenk.nexonet.node.web;

import static org.junit.jupiter.api.Assertions.*;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.PermissionSet;
import de.jadenk.nexonet.node.auth.UserService;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.notify.MailService;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UserInvitationRoutesTest {
    @TempDir Path dir;

    @Test
    void creationWithoutMailIsRejectedAndSmtpFailureKeepsAccountForRetry() throws Exception {
        try (Database db = new Database(dir.resolve("routes.db"))) {
            db.migrate();
            SettingsService settings = new SettingsService(db);
            UserService users = new UserService(db);
            var admin = users.createUser("Admin", "password-for-test", List.of());
            var access = new AccessContext(admin, PermissionSet.of(List.of("*"), List.of()), "127.0.0.1", false, "");
            EventBus events = new EventBus();
            MailService mail = new MailService(settings, users);
            HeadServices head = new HeadServices(dir, null, null, db, events, settings, users, null,
                    new AuditLog(db, events), null, null, null, null, null, null, null, null, null,
                    null, null, null, null, null, mail, null, null, null, 0);
            Javalin app = Javalin.create();
            app.before(ctx -> ctx.attribute(Api.ACCESS, access));
            new UserRoutes(head).register(app);
            app.start(0);
            try {
                HttpClient client = HttpClient.newHttpClient();
                String base = "http://127.0.0.1:" + app.port();
                String body = "{\"username\":\"Alice\",\"email\":\"alice@example.com\",\"roleIds\":[],\"access\":[]}";
                var disabled = post(client, base + "/api/users", body);
                assertEquals(400, disabled.statusCode());
                assertTrue(users.findUser("Alice").isEmpty());

                int port;
                try (ServerSocket socket = new ServerSocket(0)) {
                    port = socket.getLocalPort();
                }
                settings.update(Map.of("mail.enabled", "true", "mail.host", "127.0.0.1", "mail.port", String.valueOf(port),
                        "mail.from", "sender@example.com", "mail.publicUrl", "https://panel.example.com"));
                var failed = post(client, base + "/api/users", body);
                assertEquals(502, failed.statusCode());
                assertTrue(Json.tree(failed.body()).path("userCreated").asBoolean());
                var invited = users.findUser("Alice").orElseThrow();
                assertEquals("alice@example.com", invited.email());
                String originalHash = db.one("SELECT token_hash FROM password_resets WHERE user_id = ?",
                        rs -> rs.getString(1), invited.id()).orElseThrow();
                var retry = post(client, base + "/api/users/" + invited.id() + "/invitation", "{}");
                assertEquals(502, retry.statusCode());
                assertEquals(originalHash, db.one("SELECT token_hash FROM password_resets WHERE user_id = ?",
                        rs -> rs.getString(1), invited.id()).orElseThrow());
                assertTrue(users.findUser("Alice").isPresent());

                var manual = post(client, base + "/api/users",
                        "{\"username\":\"Bob\",\"email\":\"bob@example.com\",\"password\":\"password-for-test\",\"roleIds\":[],\"access\":[]}");
                assertEquals(201, manual.statusCode());
                assertTrue(users.verifyPassword("Bob", "password-for-test").isPresent());
            } finally {
                app.stop();
                mail.shutdown();
            }
        }
    }

    private static HttpResponse<String> post(HttpClient client, String url, String json) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
