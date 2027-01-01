package de.jadenk.nexonet.node.discord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FeatureRuntimeTest {
    @TempDir Path temp;

    static final String GUILD = "100000000000000001";
    static final String USER = "300000000000000001";
    static final String MOD = "300000000000000002";
    static final String CHANNEL = "500000000000000001";
    static final String LOG = "500000000000000002";
    static final String LEVEL5 = "200000000000000005";
    static final String LEVEL10 = "200000000000000010";
    static final String ADMIN_ROLE = "200000000000000001";

    record Call(String method, String path, JsonNode body) {
    }

    final List<Call> calls = new CopyOnWriteArrayList<>();
    final AtomicInteger ids = new AtomicInteger(100);
    Javalin fake;
    Database db;
    ScheduledExecutorService worker;
    BotFeatures bot;
    FeatureRuntime rt;

    @BeforeEach
    void setUp() throws Exception {
        fake = Javalin.create();
        fake.before(ctx -> {
            String raw = ctx.body();
            calls.add(new Call(ctx.method().name(), ctx.path().replaceFirst("^/api", ""), raw.isBlank() ? null : Json.tree(raw)));
        });
        fake.get("/api/users/@me", ctx -> ctx.json(Map.of("id", "400000000000000001", "username", "Bot")));
        fake.get("/api/guilds/{g}", ctx -> ctx.json(Map.of("id", GUILD, "name", "Testserver", "owner_id", "999999999999999999",
                "approximate_member_count", 42, "approximate_presence_count", 7)));
        fake.get("/api/guilds/{g}/roles", ctx -> ctx.json(List.of(
                Map.of("id", GUILD, "name", "@everyone", "permissions", "0"),
                Map.of("id", ADMIN_ROLE, "name", "Admin", "permissions", String.valueOf(1L << 3)))));
        fake.get("/api/guilds/{g}/channels", ctx -> ctx.json(List.of()));
        fake.get("/api/channels/{c}", ctx -> ctx.json(Map.of("id", ctx.pathParam("c"), "parent_id", "500000000000000099",
                "permission_overwrites", List.of(Map.of("id", GUILD, "type", 0, "allow", "0", "deny", "0")))));
        fake.get("/api/channels/{c}/messages", ctx -> ctx.json(List.of(
                Map.of("id", String.valueOf((System.currentTimeMillis() - 1420070400000L) << 22), "author", Map.of("id", USER), "pinned", false),
                Map.of("id", String.valueOf((System.currentTimeMillis() - 1420070400000L - 1000) << 22), "author", Map.of("id", MOD), "pinned", false),
                Map.of("id", String.valueOf((System.currentTimeMillis() - 1420070400000L - 2000) << 22), "author", Map.of("id", USER), "pinned", false))));
        fake.get("/api/invites/{code}", ctx -> ctx.json(Map.of("guild", Map.of("id", ctx.pathParam("code").equals("own") ? GUILD : "1"))));
        fake.post("/api/*", ctx -> ctx.json(Map.of("id", "7000000000000" + ids.incrementAndGet())));
        fake.patch("/api/*", ctx -> ctx.json(Map.of()));
        fake.put("/api/*", ctx -> ctx.status(204));
        fake.delete("/api/*", ctx -> ctx.status(204));
        fake.start(0);

        db = new Database(temp.resolve("t.db"));
        db.migrate();
        worker = Executors.newSingleThreadScheduledExecutor();
        DiscordClient client = new DiscordClient("token", "http://127.0.0.1:" + fake.port() + "/api", null);
        FeatureRuntime.Network network = new FeatureRuntime.Network() {
            public int players() {
                return 12;
            }

            public int services() {
                return 3;
            }

            public Map<String, List<String>> playersByServer() {
                return Map.of("lobby-1", List.of("Jaden", "Max"));
            }
        };
        bot = new BotFeatures(new SettingsService(db), db, () -> client, () -> GUILD, worker, network);
        rt = bot.runtime;
        rt.botUserId = "400000000000000001";
        rt.loadGuild(true);
        calls.clear();
    }

    @AfterEach
    void tearDown() {
        worker.shutdownNow();
        fake.stop();
        db.close();
    }

    private void enable(String id, Map<String, Object> options) {
        BotConfig config = bot.config();
        BotConfig copy = Json.read(Json.write(config), BotConfig.class);
        BotConfig.FeatureState state = new BotConfig.FeatureState();
        state.enabled = true;
        ObjectNode o = FeatureCatalog.defaults(FeatureCatalog.find(id).orElseThrow());
        options.forEach((k, v) -> o.set(k, Json.toTree(v)));
        state.options = o;
        copy.features.put(id, state);
        bot.save(copy);
    }

    private static ObjectNode message(String id, String userId, String content, List<String> roles) {
        ObjectNode d = Json.object().put("id", id).put("guild_id", GUILD).put("channel_id", CHANNEL).put("content", content).put("type", 0);
        d.putObject("author").put("id", userId).put("username", userId.equals(USER) ? "jaden" : "mod");
        ArrayNode r = d.putObject("member").putArray("roles");
        roles.forEach(r::add);
        d.putArray("attachments");
        d.putArray("embeds");
        d.putArray("mentions");
        d.putArray("mention_roles");
        return d;
    }

    private List<Call> calls(String method, String start) {
        return calls.stream().filter(c -> c.method().equals(method) && c.path().startsWith(start)).toList();
    }

    @Test
    void catalogHasAtLeastFiftyFeaturesAndChecksSettings() {
        assertTrue(FeatureCatalog.FEATURES.size() >= 50, "nur " + FeatureCatalog.FEATURES.size());
        for (FeatureCatalog.Feature f : FeatureCatalog.FEATURES) {
            assertTrue(FeatureCatalog.CATEGORIES.stream().anyMatch(c -> c.id().equals(f.category())), f.id());
            FeatureCatalog.defaults(f); // every default passes its own check
        }
        BotConfig config = new BotConfig();
        BotConfig.FeatureState state = new BotConfig.FeatureState();
        state.enabled = true;
        state.options = Json.object().put("min", 9999);
        config.features.put("level.xp", state);
        var e = assertThrows(IllegalArgumentException.class, config::validate);
        assertTrue(e.getMessage().contains("XP mindestens"), e.getMessage());

        // a required channel only matters when the feature is on
        BotConfig off = new BotConfig();
        BotConfig.FeatureState logOff = new BotConfig.FeatureState();
        off.features.put("log.join", logOff);
        off.features.put("does.not.exist", new BotConfig.FeatureState());
        off.validate();
        assertFalse(off.features.containsKey("does.not.exist"));
        off.features.get("log.join").enabled = true;
        assertThrows(IllegalArgumentException.class, off::validate);
    }

    @Test
    void wordFilterWithWildcards() {
        assertTrue(FeatureRuntime.wordMatches("das ist spam hier", "spam"));
        assertFalse(FeatureRuntime.wordMatches("spamming", "spam"));
        assertTrue(FeatureRuntime.wordMatches("spamming", "spam*"));
        assertTrue(FeatureRuntime.wordMatches("hey dumbhacker", "*hack*"));
        assertFalse(FeatureRuntime.wordMatches("nichts", "*hack*"));
    }

    @Test
    void automodDeletesWarnsAndLeavesStaffAlone() throws Exception {
        enable("automod.words", Map.of("words", List.of("noob*"), "action", "warn", "notice", false));
        enable("automod.invites", Map.of("notice", false));
        enable("mod.log", Map.of("channel", LOG));

        rt.onMessage(message("11", USER, "du noobkind", List.of()));
        assertEquals(1, calls("DELETE", "/channels/" + CHANNEL + "/messages/11").size());
        assertEquals(1, db.one("SELECT COUNT(*) FROM discord_warnings WHERE user_id = ?", rs -> rs.getInt(1), USER).orElse(0));
        assertTrue(calls("POST", "/channels/" + LOG + "/messages").get(0).body().toString().contains("Verbotenes Wort"));

        calls.clear();
        rt.onMessage(message("12", USER, "komm auf discord.gg/own", List.of()));
        assertTrue(calls("DELETE", "/channels/").isEmpty(), "eigene Einladung ist erlaubt");
        rt.onMessage(message("13", USER, "komm auf discord.gg/fremd", List.of()));
        assertEquals(1, calls("DELETE", "/channels/" + CHANNEL + "/messages/13").size());

        calls.clear();
        rt.onMessage(message("14", MOD, "noob", List.of(ADMIN_ROLE)));
        assertTrue(calls("DELETE", "/channels/").isEmpty(), "Admins sind ausgenommen");
    }

    @Test
    void spamAndCapsFilters() throws Exception {
        enable("automod.caps", Map.of("minLength", 10, "percent", 70, "notice", false));
        enable("automod.spam", Map.of("messages", 3, "seconds", 10, "duplicates", 3, "notice", false, "action", "timeout", "timeoutMinutes", 5));
        rt.onMessage(message("21", USER, "HALLO LEUTE WAS GEHT", List.of()));
        assertEquals(1, calls("DELETE", "/channels/" + CHANNEL + "/messages/21").size());
        calls.clear();
        rt.onMessage(message("22", USER, "hi", List.of()));
        rt.onMessage(message("23", USER, "hi", List.of()));
        rt.onMessage(message("24", USER, "hi", List.of()));
        assertEquals(1, calls("DELETE", "/channels/" + CHANNEL + "/messages/24").size());
        JsonNode timeout = calls("PATCH", "/guilds/" + GUILD + "/members/" + USER).get(0).body();
        assertTrue(timeout.path("communication_disabled_until").asText().startsWith("20"));
    }

    @Test
    void levelsGiveXpAnnounceAndReward() throws Exception {
        enable("level.xp", Map.of("min", 300, "max", 300, "cooldown", 60));
        enable("level.announce", Map.of());
        enable("level.rewards", Map.of("rewards", List.of(Map.of("level", 1, "role", LEVEL5), Map.of("level", 10, "role", LEVEL10)), "stack", true));
        assertEquals(0, FeatureRuntime.level(99));
        assertEquals(1, FeatureRuntime.level(100));
        assertEquals(2, FeatureRuntime.level(255));

        rt.onMessage(message("31", USER, "hallo", List.of()));
        assertEquals(300L, db.one("SELECT xp FROM discord_levels WHERE user_id = ?", rs -> rs.getLong(1), USER).orElse(0L));
        assertTrue(calls("POST", "/channels/" + CHANNEL + "/messages").stream().anyMatch(c -> c.body().toString().contains("Level 2")));
        assertEquals(1, calls("PUT", "/guilds/" + GUILD + "/members/" + USER + "/roles/" + LEVEL5).size());
        assertTrue(calls("PUT", "/guilds/" + GUILD + "/members/" + USER + "/roles/" + LEVEL10).isEmpty());

        // cooldown: the next message counts, but gives no XP
        rt.onMessage(message("32", USER, "nochmal", List.of()));
        assertEquals(300L, db.one("SELECT xp FROM discord_levels WHERE user_id = ?", rs -> rs.getLong(1), USER).orElse(0L));
        assertEquals(2, db.one("SELECT messages FROM discord_levels WHERE user_id = ?", rs -> rs.getInt(1), USER).orElse(0));
    }

    @Test
    void countingAndResponderAndReact() throws Exception {
        enable("channel.counting", Map.of("channel", CHANNEL, "resetOnFail", true));
        rt.onMessage(message("41", USER, "1", List.of()));
        rt.onMessage(message("42", MOD, "2", List.of()));
        assertEquals("2:" + MOD, rt.state("count." + CHANNEL));
        rt.onMessage(message("43", MOD, "3", List.of()));
        assertEquals("0:", rt.state("count." + CHANNEL), "zweimal hintereinander setzt zurück");

        BotConfig config = Json.read(Json.write(bot.config()), BotConfig.class);
        config.features.remove("channel.counting");
        bot.save(config);
        enable("auto.responder", Map.of("rules", List.of(Map.of("trigger", "ip", "match", "contains", "response", "play.greenore.de, {user}!", "reply", true)), "cooldown", 30));
        enable("auto.react", Map.of("rules", List.of(Map.of("trigger", "gg", "channel", "", "emoji", "🎉"))));
        calls.clear();
        rt.onMessage(message("44", USER, "wie ist die IP?", List.of()));
        JsonNode answer = calls("POST", "/channels/" + CHANNEL + "/messages").get(0).body();
        assertEquals("play.greenore.de, <@" + USER + ">!", answer.path("content").asText());
        assertEquals("44", answer.path("message_reference").path("message_id").asText());
        rt.onMessage(message("45", USER, "ip bitte", List.of()));
        assertEquals(1, calls("POST", "/channels/" + CHANNEL + "/messages").size(), "Abklingzeit");
        rt.onMessage(message("46", USER, "gg", List.of()));
        assertEquals(1, calls("PUT", "/channels/" + CHANNEL + "/messages/46/reactions/").size());
    }

    @Test
    void logsForEditsDeletesRolesAndBoosts() throws Exception {
        enable("log.messageEdit", Map.of("channel", LOG));
        enable("log.messageDelete", Map.of("channel", LOG));
        enable("log.roles", Map.of("channel", LOG));
        enable("members.boost", Map.of("channel", CHANNEL));
        rt.onMessage(message("51", USER, "vorher", List.of()));
        rt.onMessageUpdate(Json.object().put("id", "51").put("guild_id", GUILD).put("content", "nachher"));
        rt.onMessageDelete(Json.object().put("id", "51").put("guild_id", GUILD).put("channel_id", CHANNEL));
        List<Call> logged = calls("POST", "/channels/" + LOG + "/messages");
        assertTrue(logged.get(0).body().toString().contains("vorher") && logged.get(0).body().toString().contains("nachher"));
        assertTrue(logged.get(1).body().toString().contains("gelöscht"));

        ObjectNode update = Json.object().put("guild_id", GUILD).put("nick", "").put("premium_since", "2027-01-01T10:00:00Z");
        update.putObject("user").put("id", USER).put("username", "jaden");
        update.putArray("roles").add(LEVEL5);
        calls.clear();
        rt.onMemberUpdate(update);
        assertTrue(calls("POST", "/channels/" + LOG + "/messages").get(0).body().toString().contains(LEVEL5));
        assertTrue(calls("POST", "/channels/" + CHANNEL + "/messages").get(0).body().toString().contains("Boost"));
    }

    @Test
    void tempVoiceChannelIsCreatedAndRemoved() throws Exception {
        String lobby = "600000000000000001";
        enable("voice.temp", Map.of("lobby", lobby, "name", "🔊 {user.name}", "limit", 4));
        ObjectNode join = Json.object().put("guild_id", GUILD).put("user_id", USER).put("channel_id", lobby);
        join.putObject("member").putObject("user").put("id", USER).put("username", "jaden");
        rt.onVoiceState(join);
        JsonNode created = calls("POST", "/guilds/" + GUILD + "/channels").get(0).body();
        assertEquals("🔊 jaden", created.path("name").asText());
        assertEquals(4, created.path("user_limit").asInt());
        String newChannel = "7000000000000" + ids.get();
        assertTrue(calls("PATCH", "/guilds/" + GUILD + "/members/" + USER).get(0).body().path("channel_id").asText().equals(newChannel));

        ObjectNode inNew = join.deepCopy().put("channel_id", newChannel);
        rt.onVoiceState(inNew);
        ObjectNode leave = join.deepCopy();
        leave.putNull("channel_id");
        rt.onVoiceState(leave);
        assertEquals(1, calls("DELETE", "/channels/" + newChannel).size());
        assertTrue(rt.state("voice.temp") == null);
    }

    private static ObjectNode command(String name, String userId, String permissions, Map<String, Object> options) {
        ObjectNode d = Json.object().put("id", String.valueOf((System.currentTimeMillis() - 1420070400000L) << 22)).put("token", "tok")
                .put("type", 2).put("guild_id", GUILD).put("channel_id", CHANNEL).put("application_id", "400000000000000001");
        ObjectNode data = d.putObject("data").put("name", name);
        ArrayNode opts = data.putArray("options");
        options.forEach((k, v) -> opts.addObject().put("name", k).set("value", Json.toTree(v)));
        data.putObject("resolved").putObject("users").putObject(USER).put("id", USER).put("username", "jaden");
        ObjectNode member = d.putObject("member").put("permissions", permissions);
        member.putObject("user").put("id", userId).put("username", userId.equals(MOD) ? "mod" : "jaden");
        member.putArray("roles");
        return d;
    }

    private JsonNode lastReply() {
        return calls.stream().filter(c -> c.path().startsWith("/interactions/")).reduce((a, b) -> b).orElseThrow().body();
    }

    @Test
    void warnCommandPunishesAtThreshold() throws Exception {
        enable("mod.warn", Map.of("threshold", 2, "punishment", "timeout", "punishMinutes", 30, "dm", false));
        assertTrue(bot.onInteraction(command("warn", MOD, String.valueOf(1L << 40), Map.of("nutzer", USER, "grund", "Spam"))));
        assertTrue(lastReply().path("data").path("content").asText().contains("1. Verwarnung"));
        assertTrue(calls("PATCH", "/guilds/" + GUILD + "/members/" + USER).isEmpty());
        bot.onInteraction(command("warn", MOD, String.valueOf(1L << 40), Map.of("nutzer", USER, "grund", "Spam")));
        assertEquals(1, calls("PATCH", "/guilds/" + GUILD + "/members/" + USER).size());

        // without the right: refused
        calls.clear();
        bot.onInteraction(command("warn", USER, "0", Map.of("nutzer", MOD, "grund", "x")));
        assertTrue(lastReply().path("data").path("content").asText().contains("fehlt dir das Recht"));
        // disabled command
        assertFalse(bot.onInteraction(command("nonexistent", MOD, "8", Map.of())));
    }

    @Test
    void pollVoteAndEnd() throws Exception {
        enable("cmd.poll", Map.of());
        bot.onInteraction(command("poll", USER, "0", Map.of("frage", "Pizza?", "antworten", "Ja, Nein, Vielleicht")));
        JsonNode posted = calls("POST", "/channels/" + CHANNEL + "/messages").get(0).body();
        assertEquals(3, posted.path("components").get(0).path("components").size());
        long pollId = db.one("SELECT id FROM discord_polls", rs -> rs.getLong(1)).orElseThrow();

        ObjectNode vote = Json.object().put("id", "1").put("token", "t").put("type", 3).put("guild_id", GUILD).put("channel_id", CHANNEL);
        vote.putObject("data").put("custom_id", "nx:pv:" + pollId + ":0");
        vote.putObject("member").putObject("user").put("id", USER);
        calls.clear();
        bot.onInteraction(vote);
        JsonNode update = lastReply();
        assertEquals(7, update.path("type").asInt());
        assertTrue(update.toString().contains("100 % (1)"));

        db.update("UPDATE discord_polls SET ends_at = 0");
        calls.clear();
        rt.commands.tick();
        assertTrue(calls("PATCH", "/channels/" + CHANNEL + "/messages/").get(0).body().toString().contains("Beendet"));
    }

    @Test
    void giveawayJoinAndDraw() throws Exception {
        enable("cmd.giveaway", Map.of());
        bot.onInteraction(command("giveaway", MOD, String.valueOf(1L << 5), Map.of("preis", "VIP-Rang", "minuten", 10)));
        long id = db.one("SELECT id FROM discord_giveaways", rs -> rs.getLong(1)).orElseThrow();
        ObjectNode join = Json.object().put("id", "1").put("token", "t").put("type", 3).put("guild_id", GUILD).put("channel_id", CHANNEL);
        join.putObject("data").put("custom_id", "nx:gj:" + id);
        join.putObject("member").putArray("roles");
        ((ObjectNode) join.get("member")).putObject("user").put("id", USER);
        bot.onInteraction(join);
        assertTrue(lastReply().path("data").path("content").asText().contains("dabei"));
        db.update("UPDATE discord_giveaways SET ends_at = 0");
        calls.clear();
        rt.commands.tick();
        assertTrue(calls("POST", "/channels/" + CHANNEL + "/messages").get(0).body().toString().contains("<@" + USER + ">"));
        assertEquals("[\"" + USER + "\"]", db.one("SELECT result FROM discord_giveaways", rs -> rs.getString(1)).orElseThrow());
    }

    @Test
    void reminderAndNetworkCommands() throws Exception {
        enable("cmd.remind", Map.of());
        enable("nexo.online", Map.of());
        bot.onInteraction(command("remind", USER, "0", Map.of("minuten", 5, "text", "Pizza holen")));
        db.update("UPDATE discord_reminders SET due_at = 0");
        calls.clear();
        rt.commands.tick();
        assertTrue(calls("POST", "/channels/" + CHANNEL + "/messages").get(0).body().path("content").asText().contains("Pizza holen"));
        assertEquals(0, db.one("SELECT COUNT(*) FROM discord_reminders", rs -> rs.getInt(1)).orElse(1));

        bot.onInteraction(command("online", USER, "0", Map.of()));
        assertTrue(lastReply().toString().contains("lobby-1") && lastReply().toString().contains("Jaden"));
    }

    @Test
    void commandsOfEnabledFeaturesAreRegistered() throws Exception {
        enable("mod.ban", Map.of());
        enable("mod.lock", Map.of());
        enable("fun.8ball", Map.of());
        List<String> names = FeatureCommands.definitions(bot.config()).stream().map(c -> c.path("name").asText()).toList();
        assertEquals(List.of("ban", "lock", "unlock", "8ball"), names);
        JsonNode ban = FeatureCommands.definitions(bot.config()).get(0);
        assertEquals(String.valueOf(1L << 2), ban.path("default_member_permissions").asText());

        // own command with the same name as an enabled feature is refused
        BotConfig config = Json.read(Json.write(bot.config()), BotConfig.class);
        BotConfig.Command own = new BotConfig.Command();
        own.name = "ban";
        own.response = BotConfig.Message.text("x");
        config.commands.add(own);
        assertThrows(IllegalArgumentException.class, () -> bot.save(config));
    }
}
