package de.jadenk.nexonet.node.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BotFeaturesTest {
    @TempDir Path temp;

    static final String GUILD = "100000000000000001";
    static final String USER = "300000000000000001";
    static final String STAFF = "300000000000000002";
    static final String SUPPORT_ROLE = "200000000000000009";
    static final String RED = "200000000000000011";
    static final String BLUE = "200000000000000012";

    record Call(String method, String path, JsonNode body, String raw) {
    }

    final List<Call> calls = new CopyOnWriteArrayList<>();
    final AtomicInteger ids = new AtomicInteger(500);
    volatile boolean messageGone;
    Javalin fake;
    Database db;
    ScheduledExecutorService worker;
    BotFeatures bot;
    SettingsService settings;

    @BeforeEach
    void setUp() throws Exception {
        fake = Javalin.create();
        fake.before(ctx -> {
            JsonNode body = null;
            String raw = ctx.body();
            if (ctx.contentType() != null && ctx.contentType().startsWith("application/json") && !raw.isBlank()) body = Json.tree(raw);
            calls.add(new Call(ctx.method().name(), ctx.path().replaceFirst("^/api", ""), body, raw));
        });
        fake.get("/api/users/@me", ctx -> ctx.json(Map.of("id", "400000000000000001", "username", "NexoBot")));
        fake.get("/api/guilds/{g}", ctx -> ctx.json(Map.of("id", GUILD, "name", "Testserver", "approximate_member_count", 42)));
        fake.post("/api/guilds/{g}/channels", ctx -> ctx.json(Map.of("id", "600000000000000" + ids.incrementAndGet())));
        fake.post("/api/channels/{c}/messages", ctx -> ctx.json(Map.of("id", "700000000000000" + ids.incrementAndGet())));
        fake.patch("/api/channels/{c}/messages/{m}", ctx -> {
            if (messageGone) ctx.status(404).json(Map.of("message", "Unknown Message"));
            else ctx.json(Map.of("id", ctx.pathParam("m")));
        });
        fake.get("/api/channels/{c}/messages", ctx -> ctx.json(List.of(
                Map.of("id", "2", "timestamp", "2027-01-01T00:02:00Z", "content", "Danke, ist erledigt",
                        "author", Map.of("id", STAFF, "username", "staff"), "embeds", List.of(), "attachments", List.of()),
                Map.of("id", "1", "timestamp", "2027-01-01T00:01:00Z", "content", "Mein Haus ist weg",
                        "author", Map.of("id", USER, "username", "jaden"), "embeds", List.of(), "attachments", List.of()))));
        fake.delete("/api/channels/{c}", ctx -> ctx.status(204));
        fake.put("/api/guilds/{g}/members/{u}/roles/{r}", ctx -> ctx.status(204));
        fake.delete("/api/guilds/{g}/members/{u}/roles/{r}", ctx -> ctx.status(204));
        fake.post("/api/users/@me/channels", ctx -> ctx.json(Map.of("id", "800000000000000001")));
        fake.post("/api/interactions/{id}/{token}/callback", ctx -> ctx.status(204));
        fake.patch("/api/webhooks/{app}/{token}/messages/@original", ctx -> ctx.json(Map.of()));
        fake.post("/api/applications/{app}/guilds/{g}/commands", ctx ->
                ctx.json(Map.of("id", "9" + Json.tree(ctx.body()).path("name").asText().length())));
        fake.delete("/api/applications/{app}/guilds/{g}/commands/{id}", ctx -> ctx.status(204));
        fake.start(0);

        db = new Database(temp.resolve("t.db"));
        db.migrate();
        settings = new SettingsService(db);
        worker = Executors.newSingleThreadScheduledExecutor();
        DiscordClient client = new DiscordClient("token", "http://127.0.0.1:" + fake.port() + "/api", null);
        bot = new BotFeatures(settings, db, () -> client, () -> GUILD, worker);
        bot.onReady("400000000000000001", "Testserver");
        calls.clear();
    }

    @AfterEach
    void tearDown() {
        worker.shutdownNow();
        fake.stop();
        db.close();
    }

    private List<Call> calls(String method, String pathStart) {
        return calls.stream().filter(c -> c.method().equals(method) && c.path().startsWith(pathStart)).toList();
    }

    private static JsonNode lastCallback(List<Call> calls) {
        return calls.stream().filter(c -> c.path().startsWith("/interactions/")).reduce((a, b) -> b).orElseThrow().body();
    }

    private static ObjectNode interaction(int type, String customId, String userId, String channel, List<String> roles, String permissions) {
        ObjectNode d = Json.object().put("id", "1").put("token", "tok").put("type", type).put("guild_id", GUILD)
                .put("channel_id", channel).put("application_id", "400000000000000001");
        d.putObject("data").put("custom_id", customId);
        ObjectNode member = d.putObject("member").put("permissions", permissions);
        member.putObject("user").put("id", userId).put("username", userId.equals(USER) ? "jaden" : "staff");
        var r = member.putArray("roles");
        roles.forEach(r::add);
        return d;
    }

    private BotConfig ticketsConfig() {
        BotConfig config = new BotConfig();
        config.tickets.enabled = true;
        config.tickets.panelChannel = "500000000000000001";
        config.tickets.logChannel = "500000000000000002";
        config.tickets.supportRoles.add(SUPPORT_ROLE);
        config.tickets.pingRoles.add(SUPPORT_ROLE);
        BotConfig.TicketCategory bug = BotConfig.TicketCategory.of("bug", "Bug melden", "🐛", "danger");
        BotConfig.Question q = new BotConfig.Question();
        q.label = "Was ist passiert?";
        q.paragraph = true;
        bug.questions.add(q);
        config.tickets.categories.add(bug);
        return config;
    }

    @Test
    void welcomeGivesRolesPostsAndSendsDm() throws Exception {
        BotConfig config = new BotConfig();
        config.welcome.enabled = true;
        config.welcome.channel = "500000000000000003";
        config.welcome.dm = true;
        config.welcome.roles.add(RED);
        config.welcome.goodbyeEnabled = true;
        config.welcome.goodbyeChannel = "500000000000000004";
        bot.save(config);

        ObjectNode member = Json.object().put("guild_id", GUILD);
        member.putObject("user").put("id", USER).put("username", "jaden").put("global_name", "Jaden");
        bot.onMemberAdd(member);

        assertEquals(1, calls("PUT", "/guilds/" + GUILD + "/members/" + USER + "/roles/" + RED).size());
        JsonNode welcome = calls("POST", "/channels/500000000000000003/messages").get(0).body();
        assertTrue(welcome.path("embeds").get(0).path("description").asText().contains("<@" + USER + ">"));
        assertTrue(welcome.path("embeds").get(0).path("description").asText().contains("42"));
        assertTrue(welcome.path("embeds").get(0).path("title").asText().contains("Testserver"));
        assertEquals(USER, welcome.path("allowed_mentions").path("users").get(0).asText());
        assertEquals(1, calls("POST", "/channels/800000000000000001/messages").size());

        bot.onMemberRemove(member);
        assertTrue(calls("POST", "/channels/500000000000000004/messages").get(0).body().path("content").asText().contains("Jaden"));

        member.put("guild_id", "999999999999999999");
        calls.clear();
        bot.onMemberAdd(member);
        assertTrue(calls.isEmpty());
    }

    @Test
    void ticketFlowFromPanelToTranscript() throws Exception {
        bot.save(ticketsConfig());
        bot.publish("tickets", "");
        JsonNode panel = calls("POST", "/channels/500000000000000001/messages").get(0).body();
        var buttons = panel.path("components").get(0).path("components");
        assertEquals(2, buttons.size());
        assertEquals("nx:to:support", buttons.get(0).path("custom_id").asText());
        assertEquals(4, buttons.get(1).path("style").asInt());

        // a category with a question opens a form first
        assertTrue(bot.onInteraction(interaction(3, "nx:to:bug", USER, "500000000000000001", List.of(), "0")));
        JsonNode modal = lastCallback(calls);
        assertEquals(9, modal.path("type").asInt());
        assertEquals("nx:tf:bug", modal.path("data").path("custom_id").asText());

        ObjectNode submit = interaction(5, "nx:tf:bug", USER, "500000000000000001", List.of(), "0");
        ObjectNode input = Json.object().put("custom_id", "q0").put("value", "Mein Haus ist weg");
        ((ObjectNode) submit.get("data")).putArray("components").addObject().putArray("components").add(input);
        calls.clear();
        bot.onInteraction(submit);
        JsonNode channel = calls("POST", "/guilds/" + GUILD + "/channels").get(0).body();
        assertEquals("ticket-0001", channel.path("name").asText());
        assertEquals(String.valueOf(1L << 10), channel.path("permission_overwrites").get(0).path("deny").asText());
        assertTrue(channel.path("permission_overwrites").toString().contains(SUPPORT_ROLE));
        Call opened = calls.stream().filter(c -> c.method().equals("POST") && c.path().matches("/channels/6\\d+/messages")).findFirst().orElseThrow();
        assertTrue(opened.body().path("content").asText().contains("<@&" + SUPPORT_ROLE + ">"));
        assertTrue(opened.body().toString().contains("Mein Haus ist weg"));
        String ticketChannel = opened.path().split("/")[2];
        assertTrue(calls("PATCH", "/webhooks/").get(0).body().path("content").asText().contains(ticketChannel));
        assertEquals(1, bot.tickets(10).size());

        // only one open ticket per person
        calls.clear();
        bot.onInteraction(interaction(3, "nx:to:support", USER, "500000000000000001", List.of(), "0"));
        assertTrue(lastCallback(calls).path("data").path("content").asText().contains("schon ein offenes Ticket"));
        assertTrue(calls("POST", "/guilds/").isEmpty());

        // the user may not claim, the team may – once
        bot.onInteraction(interaction(3, "nx:tk", USER, ticketChannel, List.of(), "0"));
        assertTrue(lastCallback(calls).path("data").path("content").asText().contains("nur das Team"));
        bot.onInteraction(interaction(3, "nx:tk", STAFF, ticketChannel, List.of(SUPPORT_ROLE), "0"));
        assertTrue(lastCallback(calls).path("data").path("content").asText().contains("kümmert sich"));
        assertEquals("staff", bot.tickets(10).get(0).claimedBy());

        // close: confirm, then transcript to the log channel and the channel goes
        bot.onInteraction(interaction(3, "nx:tc", USER, ticketChannel, List.of(), "0"));
        assertEquals("nx:tcy", lastCallback(calls).path("data").path("components").get(0).path("components").get(0).path("custom_id").asText());
        calls.clear();
        bot.onInteraction(interaction(3, "nx:tcy", USER, ticketChannel, List.of(), "0"));
        Call log = calls("POST", "/channels/500000000000000002/messages").get(0);
        assertTrue(log.raw().contains("filename=\"ticket-1.txt\""));
        String transcript = bot.transcript(1).orElseThrow();
        assertTrue(transcript.indexOf("Mein Haus ist weg") < transcript.indexOf("Danke, ist erledigt"), transcript);
        assertTrue(transcript.contains("Was ist passiert?: Mein Haus ist weg"));
        assertTrue(bot.tickets(10).get(0).closedAt() != null);
        worker.submit(() -> { }).get(6, TimeUnit.SECONDS);
        Thread.sleep(4500);
        assertEquals(1, calls("DELETE", "/channels/" + ticketChannel).size());

        // closed: a second close does nothing
        calls.clear();
        bot.onInteraction(interaction(3, "nx:tcy", USER, ticketChannel, List.of(), "0"));
        assertTrue(lastCallback(calls).path("data").path("content").asText().contains("schon geschlossen"));
    }

    @Test
    void roleMenuTogglesAndSingleModeSwaps() throws Exception {
        BotConfig config = new BotConfig();
        BotConfig.RoleMenu menu = new BotConfig.RoleMenu();
        menu.id = "farben";
        menu.channel = "500000000000000005";
        menu.single = true;
        for (String role : List.of(RED, BLUE)) {
            BotConfig.RoleButton b = new BotConfig.RoleButton();
            b.role = role;
            b.label = role.equals(RED) ? "Rot" : "Blau";
            menu.buttons.add(b);
        }
        config.roleMenus.add(menu);
        bot.save(config);

        bot.onInteraction(interaction(3, "nx:r:farben:" + BLUE, USER, "500000000000000005", List.of(RED), "0"));
        assertEquals(1, calls("DELETE", "/guilds/" + GUILD + "/members/" + USER + "/roles/" + RED).size());
        assertEquals(1, calls("PUT", "/guilds/" + GUILD + "/members/" + USER + "/roles/" + BLUE).size());
        assertEquals(64, lastCallback(calls).path("data").path("flags").asInt());

        calls.clear();
        bot.onInteraction(interaction(3, "nx:r:farben:" + BLUE, USER, "500000000000000005", List.of(BLUE), "0"));
        assertEquals(1, calls("DELETE", "/guilds/" + GUILD + "/members/" + USER + "/roles/" + BLUE).size());
        assertTrue(calls("PUT", "/guilds/").isEmpty());

        // a role that is not in the menu is refused
        calls.clear();
        bot.onInteraction(interaction(3, "nx:r:farben:200000000000000099", USER, "x", List.of(), "0"));
        assertTrue(calls("PUT", "/guilds/").isEmpty());
        // not ours
        assertFalse(bot.onInteraction(interaction(3, "other-bot:thing", USER, "x", List.of(), "0")));
    }

    @Test
    void publishEditsAndRepostsWhenDeleted() throws Exception {
        BotConfig config = new BotConfig();
        BotConfig.Post post = new BotConfig.Post();
        post.id = "regeln";
        post.channel = "500000000000000006";
        post.message = BotConfig.Message.embed("Regeln", "Sei nett.", 0xFF0000);
        BotConfig.LinkButton link = new BotConfig.LinkButton();
        link.label = "Website";
        link.url = "https://example.org";
        post.links.add(link);
        config.messages.add(post);
        bot.save(config);

        String first = bot.publish("message", "regeln");
        assertEquals(5, calls("POST", "/channels/500000000000000006/messages").get(0).body()
                .path("components").get(0).path("components").get(0).path("style").asInt());
        assertEquals(first, bot.publish("message", "regeln"));
        assertEquals(1, calls("PATCH", "/channels/500000000000000006/messages/" + first).size());

        // saving from the panel (without message id) keeps the known one
        BotConfig again = bot.config();
        again.messages.get(0).messageId = "";
        bot.save(again);
        assertEquals(first, bot.config().messages.get(0).messageId);

        messageGone = true;
        String second = bot.publish("message", "regeln");
        assertFalse(second.equals(first));
    }

    @Test
    void ownCommandsAreSyncedAndAnswered() throws Exception {
        BotConfig config = new BotConfig();
        BotConfig.Command ip = new BotConfig.Command();
        ip.name = "ip";
        ip.description = "Server-Adresse";
        ip.response = BotConfig.Message.text("Verbinde dich mit play.example.org, {user}!");
        ip.ephemeral = true;
        config.commands.add(ip);
        bot.save(config);
        worker.submit(() -> { }).get(5, TimeUnit.SECONDS);
        assertEquals("ip", calls("POST", "/applications/").get(0).body().path("name").asText());

        ObjectNode d = interaction(2, "", USER, "5", List.of(), "0");
        ((ObjectNode) d.get("data")).put("name", "ip");
        calls.clear();
        assertTrue(bot.onInteraction(d));
        JsonNode answer = lastCallback(calls);
        assertEquals(4, answer.path("type").asInt());
        assertEquals(64, answer.path("data").path("flags").asInt());
        assertTrue(answer.path("data").path("content").asText().contains("<@" + USER + ">"));

        // removed in the panel: deleted in Discord
        config.commands.clear();
        calls.clear();
        bot.save(config);
        worker.submit(() -> { }).get(5, TimeUnit.SECONDS);
        assertEquals(1, calls("DELETE", "/applications/").size());
    }

    @Test
    void validationNamesTheProblem() {
        BotConfig config = ticketsConfig();
        config.tickets.categories.get(1).questions.addAll(List.of(new BotConfig.Question(), new BotConfig.Question(),
                new BotConfig.Question(), new BotConfig.Question(), new BotConfig.Question()));
        var e = assertThrows(IllegalArgumentException.class, config::validate);
        assertTrue(e.getMessage().contains("5 Fragen"), e.getMessage());

        BotConfig big = new BotConfig();
        big.welcome.enabled = true;
        big.welcome.channel = "500000000000000003";
        big.welcome.message.embeds.get(0).description = "x".repeat(4097);
        assertThrows(IllegalArgumentException.class, big::validate);

        BotConfig cmd = new BotConfig();
        BotConfig.Command c = new BotConfig.Command();
        c.name = "mc-verify";
        c.response = BotConfig.Message.text("x");
        cmd.commands.add(c);
        assertThrows(IllegalArgumentException.class, cmd::validate);
    }
}
