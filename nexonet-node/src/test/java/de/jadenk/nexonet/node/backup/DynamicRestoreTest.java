package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.cluster.LocalNodeHandle;
import de.jadenk.nexonet.node.cluster.NodeManager;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.service.LocalServiceHost;
import de.jadenk.nexonet.node.service.ServiceManager;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.software.JavaRuntimes;
import de.jadenk.nexonet.node.task.Environment;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.task.TaskService;
import de.jadenk.nexonet.node.template.TemplateService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DynamicRestoreTest {
    @TempDir Path temp;

    @Test
    void restoresTemplatesPersistentFilesAndConfigurationAndRefusesWhatItMustNotTouch() throws Exception {
        try (Database db = new Database(temp.resolve("head.db"))) {
            db.migrate();
            var events = new EventBus();
            var settings = new SettingsService(db);
            var tasks = new TaskService(db, events);
            var lobby = ServiceTask.defaults("Lobby", Environment.PAPER);
            lobby.enabled = false;
            lobby.memoryMb = 1024;
            tasks.create(lobby);
            var bedwars = ServiceTask.defaults("BedWars", Environment.PAPER); // shares global-server with the lobby
            tasks.create(bedwars);
            var nodes = new NodeManager(db, events, "head");
            var audit = new AuditLog(db, events);
            var services = new ServiceManager(tasks, nodes, settings, events, audit, 100);
            var jobs = new JobManager(events);
            var config = new NodeConfig();
            var runtimes = new JavaRuntimes(temp.resolve("java"), config, temp.resolve("config.json"));
            var host = new LocalServiceHost("head", config, temp, null, runtimes, services);
            nodes.setLocal(new LocalNodeHandle("head", host, null, "127.0.0.1"));
            var templates = new TemplateService(temp.resolve("templates"));
            templates.ensureDefaults();
            templates.create("Lobby");
            Path lobbyConfig = templates.root().resolve("Lobby").resolve("config.yml");
            Files.writeString(lobbyConfig, "v1");
            Path globalReadme = templates.root().resolve("global-server").resolve("README.txt");
            String globalBefore = Files.readString(globalReadme);
            Path world = Files.createDirectories(temp.resolve("services").resolve("persistent").resolve("lobby").resolve("world"));
            Files.writeString(world.resolve("level.dat"), "p1");
            var head = new HeadServices(temp, config, null, db, events, settings, null, null, audit, tasks,
                    templates, null, runtimes, jobs, nodes, services, null, null, null, null, null, null, null,
                    null, null, null, null, 0);
            try {
                String file = new DynamicBackup(head).create("Lobby").getFileName().toString();

                // things change after the backup
                Files.writeString(lobbyConfig, "v2");
                Files.writeString(globalReadme, "global geändert");
                Files.writeString(world.resolve("level.dat"), "p2");
                Files.writeString(world.resolve("neu.txt"), "nach dem Backup");
                var changed = tasks.copy("Lobby").orElseThrow();
                changed.memoryMb = 2048;
                tasks.update("Lobby", changed);

                var restore = new DynamicRestore(head, new BackupStore(temp.resolve("backup").resolve(".dynamic")));
                var plan = restore.plan("Lobby", file);
                var global = plan.templates().stream().filter(t -> t.name().equals("global-server")).findFirst().orElseThrow();
                assertTrue(global.shared(), "global-server is used by BedWars too");
                assertTrue(global.usedBy().contains("BedWars"));
                var own = plan.templates().stream().filter(t -> t.name().equals("Lobby")).findFirst().orElseThrow();
                assertFalse(own.shared());

                // the target task must be deactivated
                tasks.setEnabled("Lobby", true);
                assertThrows(IOException.class, () -> restore.restore("Lobby", file,
                        new DynamicRestore.Choice(List.of("Lobby"), List.of()), step -> { }));
                tasks.setEnabled("Lobby", false);
                assertEquals("v2", Files.readString(lobbyConfig), "nothing changed by the refused attempt");

                // a node that is registered but not connected is never left out on its own
                nodes.register("worker");
                var offline = assertThrows(IOException.class, () -> restore.restore("Lobby", file,
                        new DynamicRestore.Choice(List.of("Lobby"), List.of()), step -> { }));
                assertTrue(offline.getMessage().contains("worker"), offline.getMessage());
                assertEquals("p2", Files.readString(world.resolve("level.dat")));

                // explicitly left out: the restore goes through
                var result = restore.restore("Lobby", file, new DynamicRestore.Choice(List.of("Lobby"), List.of("worker")),
                        step -> { });
                assertEquals(List.of("worker"), result.skippedNodes());
                assertTrue(result.warnings().isEmpty(), result.warnings().toString());
                assertEquals("v1", Files.readString(lobbyConfig));
                assertEquals("p1", Files.readString(world.resolve("level.dat")));
                assertFalse(Files.exists(world.resolve("neu.txt")), "state of the backup, not a merge");
                assertEquals("global geändert", Files.readString(globalReadme), "shared template only when chosen");
                var restored = tasks.copy("Lobby").orElseThrow();
                assertEquals(1024, restored.memoryMb);
                assertFalse(restored.enabled, "the operator activates it again");

                // the former files are kept, and nothing is blocked any more
                String previousWorld = result.previous().get("Node head");
                assertEquals("p2", Files.readString(Path.of(previousWorld).resolve("world").resolve("level.dat")));
                templates.fs("Lobby");
                DirectorySwap.requireNoPending(temp.resolve("services").resolve("persistent").resolve("lobby"));
                assertTrue(templates.list().stream().noneMatch(t -> t.name().startsWith(".")), "work folders are no templates");

                // the shared template on request – BedWars has no services, so it may be replaced
                restore.restore("Lobby", file, new DynamicRestore.Choice(List.of("global-server"), List.of("worker")),
                        step -> { });
                assertEquals(globalBefore, Files.readString(globalReadme));
            } finally {
                jobs.shutdown();
                host.shutdown();
                services.shutdown();
            }
        }
    }
}
