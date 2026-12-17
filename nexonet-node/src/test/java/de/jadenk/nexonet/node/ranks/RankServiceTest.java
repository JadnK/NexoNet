package de.jadenk.nexonet.node.ranks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.ranks.RankService.RankNode;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.protocol.Protocol;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RankServiceTest {

    private static final String UUID = "069a79f4-44e9-4726-a5be-fca90e38aaf5";

    @TempDir
    Path dir;

    private RankService ranks;
    private final List<JsonNode> sent = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        Database db = new Database(dir.resolve("test.db"));
        db.migrate();
        SettingsService settings = new SettingsService(db);
        ranks = new RankService(db, new AuditLog(db, new EventBus()), settings);
        ranks.setBroadcaster(sent::add);
    }

    private static RankNode node(String key) {
        return new RankNode(key, true, Map.of(), null);
    }

    private static ServiceInfo service(String name) {
        ServiceInfo info = new ServiceInfo();
        info.name = name;
        return info;
    }

    @Test
    void defaultGroupAlwaysExistsAndCannotBeDeleted() {
        assertTrue(ranks.group("default").isPresent());
        assertThrows(IllegalArgumentException.class, () -> ranks.deleteGroup("default"));
    }

    @Test
    void rejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> ranks.saveGroup("Bad Name!", List.of()));
        assertThrows(IllegalArgumentException.class, () -> ranks.saveGroup("vip", List.of(node("group.vip"))));
        assertThrows(IllegalArgumentException.class, () -> ranks.saveGroup("vip", List.of(node("a\nb"))));
        assertThrows(IllegalArgumentException.class,
                () -> ranks.saveGroup("vip", List.of(new RankNode("x", true, Map.of("evil", "1"), null))));
        assertThrows(IllegalArgumentException.class, () -> ranks.saveMember("not-a-uuid", "JadnK", List.of()));
    }

    @Test
    void dropsExpiredAndDuplicateNodes() {
        long past = System.currentTimeMillis() / 1000 - 10;
        List<RankNode> clean = RankService.validate(List.of(
                node("essentials.fly"), node("essentials.fly"), new RankNode("old", true, Map.of(), past)));
        assertEquals(1, clean.size());
        assertEquals("essentials.fly", clean.get(0).key());
    }

    @Test
    void keepsTrailingSpaceOfPrefix() {
        List<RankNode> clean = RankService.validate(List.of(node("prefix.10.&6[VIP] "), node(" essentials.fly ")));
        assertEquals("prefix.10.&6[VIP] ", clean.get(0).key());
        assertEquals("essentials.fly", clean.get(1).key());
    }

    @Test
    void keepsContextSpellingFromNexoNet() {
        List<RankNode> current = List.of(new RankNode("essentials.god", false, Map.of("nexonet-task", "Lobby"), null));
        List<RankNode> incoming = List.of(new RankNode("essentials.god", false, Map.of("nexonet-task", "lobby"), null));
        assertEquals("Lobby", RankService.alignContexts(incoming, current).get(0).contexts().get("nexonet-task"));
    }

    @Test
    void deletingAGroupRemovesItsInheritanceAndBroadcasts() {
        ranks.saveGroup("vip", List.of(node("essentials.fly")));
        ranks.saveGroup("admin", List.of(node("group.vip")));
        ranks.saveMember(UUID, "JadnK", List.of(node("group.vip")));
        sent.clear();

        ranks.deleteGroup("vip");

        assertTrue(ranks.group("admin").orElseThrow().nodes().isEmpty());
        assertTrue(ranks.member(UUID).orElseThrow().nodes().isEmpty());
        assertEquals(1, sent.size());
        assertEquals(Protocol.PERM_SYNC, sent.get(0).path("t").asText());
    }

    @Test
    void gameChangesWaitForApprovalByDefault() {
        ObjectNode change = Json.object()
                .put("t", Protocol.PERM_CHANGE)
                .put("kind", "group")
                .put("name", "hacker");
        change.putArray("nodes").addObject().put("key", "*").put("value", true);

        ranks.onBridgeMessage(service("Lobby-1"), change);

        assertFalse(ranks.group("hacker").isPresent(), "a server must not grant ranks on its own");
        assertEquals(1, ranks.pending().size());

        sent.clear();
        ranks.reject(ranks.pending().get(0).id());
        assertTrue(ranks.pending().isEmpty());
        assertEquals(1, sent.size(), "rejecting resets the servers");
        assertEquals("hacker", sent.get(0).path("dropGroups").path(0).asText(), "servers remove the rejected group");
    }

    @Test
    void acceptedGameChangeIsApplied() {
        ObjectNode change = Json.object()
                .put("t", Protocol.PERM_CHANGE)
                .put("kind", "user")
                .put("uuid", UUID)
                .put("userName", "JadnK");
        change.putArray("nodes").addObject().put("key", "group.default").put("value", true);
        ranks.onBridgeMessage(service("Lobby-1"), change);
        assertTrue(ranks.pending().isEmpty(), "only group.default is no change");

        ranks.saveGroup("vip", List.of());
        change.withArray("nodes").addObject().put("key", "group.vip").put("value", true);
        ranks.onBridgeMessage(service("Lobby-1"), change);
        ranks.accept(ranks.pending().get(0).id());

        assertTrue(ranks.member(UUID).orElseThrow().nodes().stream().anyMatch(n -> n.key().equals("group.vip")));
        assertEquals("JadnK", ranks.member(UUID).orElseThrow().name());
    }

    @Test
    void importOfExistingDefaultGroupWaitsAndRejectForcesNexoNetState() {
        ObjectNode existing = Json.object()
                .put("t", Protocol.PERM_CHANGE)
                .put("kind", "group")
                .put("name", "default")
                .put("import", true);
        existing.putArray("nodes").addObject().put("key", "essentials.home").put("value", true);

        ranks.onBridgeMessage(service("CityBuild-1"), existing);
        ranks.onBridgeMessage(service("CityBuild-1"), existing); // reported again after a reconnect

        assertEquals(1, ranks.pending().size());
        assertTrue(ranks.pending().get(0).imported());
        assertTrue(ranks.group("default").orElseThrow().nodes().isEmpty(), "nothing changes before a decision");

        ranks.accept(ranks.pending().get(0).id());
        assertEquals("essentials.home", ranks.group("default").orElseThrow().nodes().get(0).key());
        assertTrue(ranks.snapshot().path("dropGroups").isEmpty());

        ranks.onBridgeMessage(service("CityBuild-1"), existing.put("name", "builder"));
        ranks.reject(ranks.pending().get(0).id());
        assertEquals("builder", ranks.snapshot().path("dropGroups").path(0).asText(), "rejected imports stay decided");
    }

    @Test
    void tracksLuckPermsVersionPerServer() {
        ranks.onBridgeMessage(service("Proxy-1"), Json.object().put("t", Protocol.PERM_STATUS).put("luckperms", "5.4.145"));
        assertEquals("5.4.145", ranks.luckPermsStatus().get("proxy-1"));
        ranks.bridgeDisconnected("Proxy-1");
        assertFalse(ranks.luckPermsStatus().containsKey("proxy-1"));
    }
}
