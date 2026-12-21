package de.jadenk.nexonet.node.discord;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.cluster.NodeManager;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.ranks.RankService;
import de.jadenk.nexonet.node.service.ServiceManager;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.task.TaskService;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import io.javalin.websocket.WsContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class DiscordServiceTest {
    @TempDir Path temp;

    private static final String GUILD = "100000000000000001";
    private static final String VIP_ROLE = "200000000000000001";
    private static final String BOOSTER_ROLE = "200000000000000002";
    private static final String USER = "300000000000000001";
    private static final String UUID = "0f6c1b8e-1d2a-4c3b-9e8f-112233445566";
    private static final String TOKEN = "MTAwMDAwMDAwMDAwMDAwMDAx.GabcDe.abcdefghijklmnopqrstuvwxyz0123456789AB";

    /** A tiny Discord: gateway, guild, members, roles, interaction callbacks. */
    static final class FakeDiscord implements AutoCloseable {
        final Javalin app = Javalin.create();
        final Set<String> memberRoles = ConcurrentHashMap.newKeySet();
        final List<JsonNode> callbacks = new CopyOnWriteArrayList<>();
        final List<JsonNode> commands = new CopyOnWriteArrayList<>();
        final List<String> identifies = new CopyOnWriteArrayList<>();
        volatile WsContext socket;

        FakeDiscord() {
            app.get("/api/gateway/bot", ctx -> ctx.json(Map.of("url", "ws://127.0.0.1:" + app.port() + "/gw")));
            app.ws("/gw", ws -> {
                ws.onConnect(ctx -> {
                    socket = ctx;
                    ctx.send(Json.write(Map.of("op", 10, "d", Map.of("heartbeat_interval", 45_000))));
                });
                ws.onMessage(ctx -> {
                    JsonNode payload = Json.tree(ctx.message());
                    if (payload.path("op").asInt() == 2) {
                        identifies.add(payload.path("d").path("token").asText());
                        ctx.send(Json.write(Map.of("op", 0, "t", "READY", "s", 1, "d", Map.of(
                                "session_id", "abc", "resume_gateway_url", "ws://127.0.0.1:" + app.port() + "/gw",
                                "application", Map.of("id", "400000000000000001"),
                                "user", Map.of("id", "400000000000000001", "username", "NexoBot")))));
                    }
                });
            });
            app.get("/api/guilds/{g}", ctx -> ctx.json(Map.of("id", ctx.pathParam("g"), "name", "Testserver")));
            app.post("/api/applications/{app}/guilds/{g}/commands", ctx -> {
                commands.add(Json.tree(ctx.body()));
                ctx.json(Map.of("id", "1"));
            });
            app.post("/api/interactions/{id}/{token}/callback", ctx -> {
                callbacks.add(Json.tree(ctx.body()));
                ctx.status(204);
            });
            app.get("/api/guilds/{g}/members/{u}", ctx -> {
                if (!ctx.pathParam("u").equals(USER)) {
                    ctx.status(404).json(Map.of("message", "Unknown Member"));
                    return;
                }
                ctx.json(Map.of("user", Map.of("id", USER), "roles", List.copyOf(memberRoles)));
            });
            app.put("/api/guilds/{g}/members/{u}/roles/{r}", ctx -> {
                memberRoles.add(ctx.pathParam("r"));
                ctx.status(204);
            });
            app.delete("/api/guilds/{g}/members/{u}/roles/{r}", ctx -> {
                memberRoles.remove(ctx.pathParam("r"));
                ctx.status(204);
            });
            app.start(0);
        }

        String api() {
            return "http://127.0.0.1:" + app.port() + "/api";
        }

        void interaction(String user, String name) {
            ObjectNode d = Json.object().put("id", "500000000000000001").put("token", "tok").put("type", 2).put("guild_id", GUILD);
            d.putObject("data").put("name", "mc-verify");
            d.putObject("member").putObject("user").put("id", user).put("username", name);
            socket.send(Json.write(Map.of("op", 0, "t", "INTERACTION_CREATE", "s", 2, "d", d)));
        }

        @Override
        public void close() {
            app.stop();
        }
    }

    private static void waitFor(BooleanSupplier condition, String what) throws InterruptedException {
        long until = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > until) fail("Zeitüberschreitung: " + what);
            Thread.sleep(50);
        }
    }

    private static boolean has(RankService ranks, String group) {
        return ranks.member(UUID).orElseThrow().nodes().stream().anyMatch(n -> n.key().equals("group." + group));
    }

    @Test
    void verifyLinksAccountsAndMirrorsRanksBothWays() throws Exception {
        try (FakeDiscord fake = new FakeDiscord(); Database db = new Database(temp.resolve("nexonet.db"))) {
            db.migrate();
            var events = new EventBus();
            var settings = new SettingsService(db);
            var audit = new AuditLog(db, events);
            var tasks = new TaskService(db, events);
            var nodes = new NodeManager(db, events, "head");
            var services = new ServiceManager(tasks, nodes, settings, events, audit, 100);
            var ranks = new RankService(db, audit, settings);
            ranks.saveGroup("vip", List.of());
            ranks.saveGroup("booster", List.of());
            var head = new HeadServices(temp, null, null, db, events, settings, null, null, audit, tasks,
                    null, null, null, null, nodes, services, null, null, null, null, ranks, null, null,
                    null, null, null, null, 0);
            DiscordService discord = new DiscordService(head, fake.api());
            try {
                discord.configure(new DiscordService.Settings(TOKEN, GUILD, "", true, List.of(
                        new DiscordService.Mapping("vip", VIP_ROLE, DiscordService.Direction.TO_DISCORD),
                        new DiscordService.Mapping("booster", BOOSTER_ROLE, DiscordService.Direction.FROM_DISCORD))));
                discord.start();
                waitFor(() -> discord.status().commandRegistered(), "Befehl angelegt");
                assertEquals(TOKEN, fake.identifies.get(0));
                assertEquals("mc-verify", fake.commands.get(0).path("name").asText());
                assertTrue(discord.status().connected());
                assertEquals("Testserver", discord.status().guildName());

                // /mc-verify in Discord: an answer only the user sees, with the command for the game
                fake.interaction(USER, "jaden");
                waitFor(() -> !fake.callbacks.isEmpty(), "Antwort auf /mc-verify");
                JsonNode reply = fake.callbacks.get(0);
                assertEquals(4, reply.path("type").asInt());
                assertEquals(64, reply.path("data").path("flags").asInt());
                Matcher matcher = Pattern.compile("/dc-verify ([A-Z0-9]{6})").matcher(reply.path("data").path("content").asText());
                assertTrue(matcher.find(), reply.toString());
                String code = matcher.group(1);

                assertTrue(discord.verify(UUID, "Jaden", "AAAAAA").contains("ungültig"));
                assertTrue(discord.verify(UUID, "Jaden", code.toLowerCase()).contains("Verknüpft"));
                assertTrue(discord.verify(UUID, "Jaden", code).contains("ungültig"), "a code works once");
                assertEquals(USER, discord.linkByUuid(UUID).orElseThrow().discordId());

                // rank in the game → role in Discord
                ranks.saveMember(UUID, "Jaden", List.of(new RankService.RankNode("group.vip", true, Map.of(), null)));
                discord.resyncAll();
                assertTrue(fake.memberRoles.contains(VIP_ROLE));

                // role in Discord → rank in the game, and back again when the role goes
                fake.memberRoles.add(BOOSTER_ROLE);
                discord.resyncAll();
                assertTrue(has(ranks, "booster"));
                assertTrue(has(ranks, "vip"));
                fake.memberRoles.remove(BOOSTER_ROLE);
                discord.resyncAll();
                assertFalse(has(ranks, "booster"));

                // an inherited rank gives no role: owner inherits vip, only the owner rank counts
                ranks.saveGroup("owner", List.of(new RankService.RankNode("group.vip", true, Map.of(), null)));
                ranks.saveMember(UUID, "Jaden", List.of(new RankService.RankNode("group.owner", true, Map.of(), null)));
                discord.resyncAll();
                assertFalse(fake.memberRoles.contains(VIP_ROLE));

                // a role given by hand in Discord stays although the player does not have the rank
                fake.memberRoles.add(VIP_ROLE);
                discord.resyncAll();
                discord.resyncAll();
                assertTrue(fake.memberRoles.contains(VIP_ROLE));
                fake.memberRoles.remove(VIP_ROLE);

                // a rank given in the game is never taken away because a role is missing
                ranks.saveMember(UUID, "Jaden", List.of(new RankService.RankNode("group.booster", true, Map.of(), null)));
                discord.resyncAll();
                assertTrue(has(ranks, "booster"));
                // ... and vip, no longer held, takes its role away
                assertFalse(fake.memberRoles.contains(VIP_ROLE));
            } finally {
                discord.stop();
            }
        }
    }

    @Test
    void onlyChangesArePassedOn() {
        var both = List.of(new DiscordService.Mapping("vip", "1", DiscordService.Direction.BOTH));
        var to = List.of(new DiscordService.Mapping("buerger", "2", DiscordService.Direction.TO_DISCORD));
        Set<String> none = Set.of();
        // role given in Discord: rank follows
        var plan = DiscordService.plan(both, Set.of("1"), Set.of("default"), none, none, none, none);
        assertEquals(Set.of("vip"), plan.addGroups());
        // rank given in the game: role follows
        plan = DiscordService.plan(both, none, Set.of("vip"), Set.of("vip"), none, none, none);
        assertEquals(Set.of("1"), plan.addRoles());
        // role taken in Discord: rank goes too
        plan = DiscordService.plan(both, none, Set.of("vip"), Set.of("vip"), Set.of("vip"), Set.of("1"), none);
        assertEquals(Set.of("vip"), plan.removeGroups());
        assertTrue(plan.addRoles().isEmpty());
        // rank taken in the game: role goes too
        plan = DiscordService.plan(both, Set.of("1"), Set.of("default"), none, Set.of("vip"), Set.of("1"), none);
        assertEquals(Set.of("1"), plan.removeRoles());
        assertTrue(plan.addGroups().isEmpty());

        // a role given by hand in Discord stays, although the player does not have the rank (owner gets "bürger")
        plan = DiscordService.plan(to, Set.of("2"), Set.of("owner"), Set.of("owner"), none, none, none);
        assertTrue(plan.removeRoles().isEmpty());
        plan = DiscordService.plan(to, Set.of("2"), Set.of("owner"), Set.of("owner"), none, Set.of("2"), none);
        assertTrue(plan.removeRoles().isEmpty() && plan.addRoles().isEmpty());
        // ... and a role taken by hand is not forced back while the rank stays
        plan = DiscordService.plan(to, none, Set.of("buerger"), Set.of("buerger"), Set.of("buerger"), Set.of("2"), none);
        assertTrue(plan.addRoles().isEmpty());
        // nothing changed: nothing to do
        plan = DiscordService.plan(both, Set.of("1"), Set.of("vip"), Set.of("vip"), Set.of("vip"), Set.of("1"), none);
        assertTrue(plan.addRoles().isEmpty() && plan.removeRoles().isEmpty() && plan.addGroups().isEmpty()
                && plan.removeGroups().isEmpty());
    }

    @Test
    void verifyRefusesWhenNotSetUpAndLimitsGuessing() throws Exception {
        try (Database db = new Database(temp.resolve("n2.db"))) {
            db.migrate();
            var events = new EventBus();
            var settings = new SettingsService(db);
            var head = new HeadServices(temp, null, null, db, events, settings, null, null, new AuditLog(db, events),
                    null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                    null, null, null, null, 0);
            DiscordService discord = new DiscordService(head, "http://127.0.0.1:9");
            assertTrue(discord.verify(UUID, "Jaden", "ABCDEF").contains("nicht eingerichtet"));
            settings.set("discord.enabled", "true");
            settings.set("discord.token", TOKEN);
            for (int i = 0; i < 5; i++) assertTrue(discord.verify(UUID, "Jaden", "ZZZZZ" + i).contains("ungültig"));
            assertTrue(discord.verify(UUID, "Jaden", "ZZZZZZ").contains("Zu viele"));
            String code = discord.newCode(USER, "jaden");
            assertTrue(discord.verify("0f6c1b8e-1d2a-4c3b-9e8f-000000000000", "Other", code).contains("Verknüpft"));
            discord.stop();
        }
    }
}
