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
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ExportImportTest {
    @TempDir Path temp;

    /** A small network: a static survival server and a lobby with dauerhafte Dateien, all on the head "head". */
    private Path exportFrom(Path dataDir) throws Exception {
        Files.createDirectories(dataDir);
        try (Database db = new Database(dataDir.resolve("nexonet.db"))) {
            db.migrate();
            var events = new EventBus();
            var settings = new SettingsService(db);
            var tasks = new TaskService(db, events);
            var lobby = ServiceTask.defaults("Lobby", Environment.PAPER);
            lobby.enabled = false;
            tasks.create(lobby);
            var survival = ServiceTask.defaults("Survival", Environment.PAPER);
            survival.staticServices = true;
            survival.enabled = false;
            tasks.create(survival);
            settings.set("static.node.survival-1", "head");
            var nodes = new NodeManager(db, events, "head");
            var audit = new AuditLog(db, events);
            var services = new ServiceManager(tasks, nodes, settings, events, audit, 100);
            var jobs = new JobManager(events);
            var config = new NodeConfig();
            config.nodeName = "head";
            config.save(dataDir.resolve("config.json"));
            var runtimes = new JavaRuntimes(dataDir.resolve("java"), config, dataDir.resolve("config.json"));
            var host = new LocalServiceHost("head", config, dataDir, null, runtimes, services);
            nodes.setLocal(new LocalNodeHandle("head", host, null, "127.0.0.1"));
            var templates = new TemplateService(dataDir.resolve("templates"));
            templates.ensureDefaults();
            templates.create("Lobby");
            Files.writeString(templates.root().resolve("Lobby").resolve("config.yml"), "lobby-template");
            Path world = Files.createDirectories(dataDir.resolve("services").resolve("static").resolve("Survival-1").resolve("world"));
            Files.writeString(world.resolve("level.dat"), "welt");
            Path kept = Files.createDirectories(dataDir.resolve("services").resolve("persistent").resolve("lobby"));
            Files.writeString(kept.resolve("stats.yml"), "dauerhaft");
            Path custom = Files.createDirectories(dataDir.resolve("software").resolve("custom"));
            Files.writeString(custom.resolve("eigen.jar"), "jar");
            var head = new HeadServices(dataDir, config, null, db, events, settings, null, null, audit, tasks,
                    templates, null, runtimes, jobs, nodes, services, null, null, null, null, null, null, null,
                    null, null, null, null, 0);
            try {
                return new NexoNetExport(head).create(new NexoNetExport.Options(List.of(), false, false), step -> { });
            } finally {
                jobs.shutdown();
                host.shutdown();
                services.shutdown();
            }
        }
    }

    private static Path freshInstall(Path dataDir, boolean withAccount) throws Exception {
        Files.createDirectories(dataDir);
        var config = new NodeConfig();
        config.nodeName = "node-1";
        config.web.port = 9123; // machine settings of the new installation stay
        config.save(dataDir.resolve("config.json"));
        try (Database db = new Database(dataDir.resolve("nexonet.db"))) {
            db.migrate();
            if (withAccount) {
                new de.jadenk.nexonet.node.auth.UserService(db).createUser("admin", "sehrsicher123", List.of());
            }
        }
        new TemplateService(dataDir.resolve("templates")).ensureDefaults();
        return dataDir;
    }

    @Test
    void exportGoesCompletelyIntoAFreshInstallation() throws Exception {
        Path archive = exportFrom(temp.resolve("old"));
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            assertNotNull(zip.getEntry("manifest.json"));
            assertNotNull(zip.getEntry("nexonet.db"));
            assertNotNull(zip.getEntry("nodes/head/static/Survival-1/world/level.dat"));
            assertNotNull(zip.getEntry("nodes/head/persistent/lobby/stats.yml"));
            assertNotNull(zip.getEntry("templates/Lobby/config.yml"));
            assertNotNull(zip.getEntry("software/custom/eigen.jar"));
        }

        Path fresh = freshInstall(temp.resolve("new"), false);
        try (var in = Files.newInputStream(archive)) {
            var manifest = ImportService.stage(fresh, in);
            assertEquals("head", manifest.head());
        }
        ImportService.applyPending(fresh);

        assertEquals("", ImportService.failure(fresh));
        assertFalse(Files.exists(fresh.resolve("import").resolve("APPLY")));
        assertTrue(Files.exists(fresh.resolve("import").resolve("RESULT.json")));
        assertEquals("welt", Files.readString(fresh.resolve("services/static/Survival-1/world/level.dat")));
        assertEquals("dauerhaft", Files.readString(fresh.resolve("services/persistent/lobby/stats.yml")));
        assertEquals("lobby-template", Files.readString(fresh.resolve("templates/Lobby/config.yml")));
        assertEquals("jar", Files.readString(fresh.resolve("software/custom/eigen.jar")));
        NodeConfig config = NodeConfig.load(fresh.resolve("config.json"));
        assertEquals("head", config.nodeName, "the data refers to the head by name");
        assertEquals(9123, config.web.port, "machine settings stay");
        try (Database db = new Database(fresh.resolve("nexonet.db"))) {
            db.migrate();
            var tasks = new TaskService(db, new EventBus());
            assertTrue(tasks.find("Survival").orElseThrow().staticServices);
            assertTrue(tasks.find("Lobby").isPresent());
            assertEquals("head", new SettingsService(db).get("static.node.survival-1"));
        }
    }

    @Test
    void installationWithAccountsIsNeverOverwritten() throws Exception {
        Path archive = exportFrom(temp.resolve("old"));
        Path used = freshInstall(temp.resolve("used"), true);
        Files.writeString(used.resolve("templates").resolve("global-server").resolve("eigen.txt"), "bleibt");
        try (var in = Files.newInputStream(archive)) {
            ImportService.stage(used, in);
        }
        ImportService.applyPending(used);
        assertFalse(ImportService.failure(used).isEmpty(), "the reason is kept for the setup page");
        assertFalse(Files.exists(used.resolve("import").resolve("APPLY")));
        assertEquals("bleibt", Files.readString(used.resolve("templates/global-server/eigen.txt")));
        assertEquals("node-1", NodeConfig.load(used.resolve("config.json")).nodeName);
        try (Database db = new Database(used.resolve("nexonet.db"))) {
            db.migrate();
            assertEquals(1, new de.jadenk.nexonet.node.auth.UserService(db).countUsers());
        }
    }

    @Test
    void incompleteOrForeignArchivesAreRefusedOnUpload() throws Exception {
        Path archive = exportFrom(temp.resolve("old"));
        // drop the static server from an otherwise valid export: the manifest still names it
        Path broken = temp.resolve("broken.zip");
        try (ZipFile zip = new ZipFile(archive.toFile());
             var out = new ZipOutputStream(Files.newOutputStream(broken))) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.getName().startsWith("nodes/head/static/")) {
                    continue;
                }
                out.putNextEntry(new ZipEntry(entry.getName()));
                zip.getInputStream(entry).transferTo(out);
                out.closeEntry();
            }
        }
        Path fresh = freshInstall(temp.resolve("new"), false);
        try (var in = Files.newInputStream(broken)) {
            var error = assertThrows(IOException.class, () -> ImportService.stage(fresh, in));
            assertTrue(error.getMessage().contains("Survival-1"), error.getMessage());
        }
        assertFalse(Files.exists(fresh.resolve("import").resolve("APPLY")));

        Path notAnExport = temp.resolve("other.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(notAnExport))) {
            out.putNextEntry(new ZipEntry("hallo.txt"));
            out.write("x".getBytes());
            out.closeEntry();
        }
        try (var in = Files.newInputStream(notAnExport)) {
            assertThrows(IOException.class, () -> ImportService.stage(fresh, in));
        }
        try (var in = Files.newInputStream(fresh.resolve("config.json"))) {
            assertThrows(IOException.class, () -> ImportService.stage(fresh, in), "not even a zip");
        }
    }
}
