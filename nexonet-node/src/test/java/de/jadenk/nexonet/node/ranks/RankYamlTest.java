package de.jadenk.nexonet.node.ranks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.ranks.RankService.RankNode;
import de.jadenk.nexonet.node.settings.SettingsService;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RankYamlTest {
    @TempDir Path dir;

    private static final String LP_ADMIN = """
            name: admin
            permissions:
            - essentials.fly
            - worldedit.*:
                value: true
                context:
                  server:
                  - build
                  - lobby
            - minecraft.command.op:
                value: false
            - server.global.thing:
                context:
                  server: global
            parents:
            - mod
            prefixes:
            - '&c[Admin] ':
                priority: 100
            meta:
            - color:
                value: red
            - weight:
                value: 100
            """;

    private static final String OWN = """
            ranks:
              vip:
                weight: 10
                prefix: "&6[VIP] "
                parents: [default]
                permissions:
                  - essentials.hat
                  - "-essentials.fly"
                  - worldedit.wand: {server: build}
                  - "-essentials.god": {server: lobby}
                  - {node: kit.vip, value: true, expiry: 4102444800}
                meta:
                  color: gold
              default:
                permissions: [essentials.spawn]
            """;

    private static boolean has(List<RankNode> nodes, String key, boolean value) {
        return nodes.stream().anyMatch(n -> n.key().equals(key) && n.value() == value);
    }

    @Test
    void readsLuckPermsGroupFile() {
        var parsed = RankYaml.parse("groups/admin.yml", LP_ADMIN);
        assertEquals(1, parsed.size());
        var admin = parsed.get(0);
        assertEquals("admin", admin.name());
        assertTrue(has(admin.nodes(), "essentials.fly", true));
        assertTrue(has(admin.nodes(), "minecraft.command.op", false));
        assertTrue(has(admin.nodes(), "group.mod", true));
        assertTrue(has(admin.nodes(), "prefix.100.&c[Admin] ", true));
        assertTrue(has(admin.nodes(), "meta.color.red", true));
        assertTrue(has(admin.nodes(), "weight.100", true));
        RankNode we = admin.nodes().stream().filter(n -> n.key().equals("worldedit.*")).findFirst().orElseThrow();
        assertEquals(Map.of("server", "build"), we.contexts());
        assertEquals(1, admin.warnings().size(), admin.warnings().toString());
    }

    @Test
    void nameFromFileWhenMissingAndRejectsUsers() {
        assertEquals("builder", RankYaml.parse("C:\\lp\\groups\\builder.yml", "permissions:\n- a.b\n").get(0).name());
        assertThrows(IllegalArgumentException.class,
                () -> RankYaml.parse("u.yml", "uuid: x\nname: Jaden\nprimary-group: default\n"));
        assertThrows(IllegalArgumentException.class, () -> RankYaml.parse("x.yml", "foo: bar\n"));
        assertThrows(IllegalArgumentException.class, () -> RankYaml.parse("x.yml", "a: [\n"));
    }

    @Test
    void readsSingleRankFileInShortForm() {
        String owner = """
                weight: 1000
                prefix: "&4[Owner] "
                parents: [admin]
                permissions:
                  - "*"
                  - "-essentials.vanish.see"
                  - worldedit.*: {server: build}
                  - luckperms.*:
                      value: true
                      context: {server: lobby}
                meta:
                  color: dark_red
                """;
        var parsed = RankYaml.parse("ranks/owner.yml", owner);
        assertEquals(1, parsed.size());
        assertEquals("owner", parsed.get(0).name());
        var nodes = parsed.get(0).nodes();
        assertTrue(has(nodes, "weight.1000", true));
        assertTrue(has(nodes, "prefix.1000.&4[Owner] ", true));
        assertTrue(has(nodes, "group.admin", true));
        assertTrue(has(nodes, "*", true));
        assertTrue(has(nodes, "essentials.vanish.see", false));
        assertTrue(has(nodes, "meta.color.dark_red", true));
        assertEquals(Map.of("server", "build"),
                nodes.stream().filter(n -> n.key().equals("worldedit.*")).findFirst().orElseThrow().contexts());
        assertEquals(Map.of("server", "lobby"),
                nodes.stream().filter(n -> n.key().equals("luckperms.*")).findFirst().orElseThrow().contexts());
        assertEquals("Owner", RankYaml.parse("x.yml", "name: Owner\nweight: 5\n").get(0).name());
    }

    @Test
    void readsOwnFormat() {
        var parsed = RankYaml.parse("ranks.yml", OWN);
        assertEquals(2, parsed.size());
        var vip = parsed.get(0).nodes();
        assertTrue(has(vip, "weight.10", true));
        assertTrue(has(vip, "prefix.10.&6[VIP] ", true));
        assertTrue(has(vip, "group.default", true));
        assertTrue(has(vip, "essentials.hat", true));
        assertTrue(has(vip, "essentials.fly", false));
        assertTrue(has(vip, "meta.color.gold", true));
        assertEquals(Map.of("server", "build"),
                vip.stream().filter(n -> n.key().equals("worldedit.wand")).findFirst().orElseThrow().contexts());
        assertEquals(4102444800L, vip.stream().filter(n -> n.key().equals("kit.vip")).findFirst().orElseThrow().expiry());
    }

    @Test
    void exportReadsBackTheSame() throws Exception {
        try (Database db = new Database(dir.resolve("t.db"))) {
            db.migrate();
            RankService ranks = new RankService(db, new AuditLog(db, new EventBus()), new SettingsService(db));
            ranks.importGroups(RankYaml.parse("ranks.yml", OWN), true, false);
            ranks.importGroups(RankYaml.parse("admin.yml", LP_ADMIN), true, false);
            String yaml = RankYaml.export(ranks.groups());
            for (var p : RankYaml.parse("export.yml", yaml)) {
                var stored = ranks.group(p.name()).orElseThrow().nodes();
                assertEquals(new java.util.HashSet<>(stored), new java.util.HashSet<>(RankService.validate(p.nodes())),
                        p.name() + "\n" + yaml);
            }
        }
    }

    @Test
    void importPreviewMergeAndReplace() throws Exception {
        try (Database db = new Database(dir.resolve("t.db"))) {
            db.migrate();
            RankService ranks = new RankService(db, new AuditLog(db, new EventBus()), new SettingsService(db));
            AtomicInteger broadcasts = new AtomicInteger();
            ranks.setBroadcaster(m -> broadcasts.incrementAndGet());
            ranks.saveGroup("vip", List.of(new RankNode("old.perm", true, Map.of(), null)));
            broadcasts.set(0);

            var preview = ranks.importGroups(RankYaml.parse("ranks.yml", OWN), false, true);
            assertEquals(0, broadcasts.get());
            assertTrue(ranks.group("vip").orElseThrow().nodes().stream().noneMatch(n -> n.key().equals("essentials.hat")));
            var vipEntry = preview.stream().filter(e -> e.name().equals("vip")).findFirst().orElseThrow();
            assertEquals("update", vipEntry.action());
            assertEquals(0, vipEntry.removed());

            ranks.importGroups(RankYaml.parse("ranks.yml", OWN), false, false);
            assertEquals(1, broadcasts.get());
            var merged = ranks.group("vip").orElseThrow().nodes();
            assertTrue(has(merged, "old.perm", true));
            assertTrue(has(merged, "essentials.hat", true));

            var again = ranks.importGroups(RankYaml.parse("ranks.yml", OWN), false, true);
            assertTrue(again.stream().allMatch(e -> e.action().equals("unchanged")), again.toString());

            ranks.importGroups(RankYaml.parse("w.yml", "ranks:\n  vip:\n    weight: 20\n    prefix: {text: '&e[VIP] ', priority: 10}\n"),
                    false, false);
            var reweighted = ranks.group("vip").orElseThrow().nodes();
            assertEquals(1, reweighted.stream().filter(n -> n.key().startsWith("weight.")).count());
            assertTrue(has(reweighted, "weight.20", true));
            assertTrue(has(reweighted, "prefix.10.&e[VIP] ", true));
            assertFalse(has(reweighted, "prefix.10.&6[VIP] ", true));

            ranks.importGroups(RankYaml.parse("ranks.yml", OWN), true, false);
            assertFalse(has(ranks.group("vip").orElseThrow().nodes(), "old.perm", true));
        }
    }

    @Test
    void badNodesAreSkippedWithWarning() throws Exception {
        try (Database db = new Database(dir.resolve("t.db"))) {
            db.migrate();
            RankService ranks = new RankService(db, new AuditLog(db, new EventBus()), new SettingsService(db));
            String yaml = """
                    ranks:
                      team:
                        parents: [team]
                        permissions:
                          - good.perm
                          - bad.perm: {gamemode: creative}
                      "Bad Name!":
                        permissions: [x]
                    """;
            var result = ranks.importGroups(RankYaml.parse("r.yml", yaml), false, false);
            var team = result.stream().filter(e -> e.name().equals("team")).findFirst().orElseThrow();
            assertEquals("create", team.action());
            assertEquals(2, team.warnings().size(), team.warnings().toString());
            assertEquals(List.of(new RankNode("good.perm", true, Map.of(), null)), ranks.group("team").orElseThrow().nodes());
            assertTrue(result.stream().anyMatch(e -> e.action().equals("error")));
        }
    }
}
