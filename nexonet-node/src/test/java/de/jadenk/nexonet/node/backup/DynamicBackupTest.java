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
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class DynamicBackupTest {
    @TempDir Path temp;

    @Test
    void capturesTemplatesAndPersistentFilesAndRejectsOfflineNodes() throws Exception {
        try (Database db = new Database(temp.resolve("head.db"))) {
            db.migrate();
            var events = new EventBus();
            var settings = new SettingsService(db);
            var tasks = new TaskService(db, events);
            var task = ServiceTask.defaults("Lobby", Environment.PAPER);
            task.enabled = false;
            tasks.create(task);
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
            Files.writeString(templates.root().resolve("Lobby").resolve("config.yml"), "template");
            Path persistent = Files.createDirectories(temp.resolve("services").resolve("persistent").resolve("lobby").resolve("world"));
            Files.writeString(persistent.resolve("level.dat"), "persistent");
            var head = new HeadServices(temp, config, null, db, events, settings, null, null, audit, tasks,
                    templates, null, runtimes, jobs, nodes, services, null, null, null, null, null, null, null,
                    null, null, null, null, 0);
            var dynamic = new DynamicBackup(head);
            try {
                Path archive = dynamic.create("Lobby");
                try (ZipFile zip = new ZipFile(archive.toFile())) {
                    assertNotNull(zip.getEntry("task.json"));
                    assertNotNull(zip.getEntry("templates/global-server/README.txt"));
                    assertEquals("template", new String(zip.getInputStream(zip.getEntry("templates/Lobby/config.yml")).readAllBytes()));
                    assertEquals("persistent", new String(zip.getInputStream(zip.getEntry("nodes/head/persistent/world/level.dat")).readAllBytes()));
                    assertNull(zip.getEntry("services/running/Lobby-1"));
                }
                settings.set(BackupScheduler.configKey("Lobby"),
                        de.jadenk.nexonet.node.util.Json.write(new BackupSchedule(true, "00:00", "UTC")));
                var scheduler = new BackupScheduler(head, new BackupStore(temp.resolve("backup")), dynamic);
                try {
                    scheduler.tick();
                    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
                    while (settings.get("backup.dynamic.last.lobby").isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
                    assertEquals(java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString(),
                            settings.get("backup.dynamic.last.lobby"));
                    assertEquals(2, dynamic.list().size());
                } finally {
                    scheduler.stop();
                }
                nodes.register("worker");
                assertThrows(IOException.class, () -> dynamic.create("Lobby"));
                assertEquals(2, dynamic.list().size());
                nodes.unregister("worker");
                tasks.setEnabled("Lobby", true);
                assertThrows(IOException.class, () -> dynamic.create("Lobby"));
                assertEquals(2, dynamic.list().size());
                tasks.setEnabled("Lobby", false);
                var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
                var entered = new java.util.concurrent.CountDownLatch(1);
                var release = new java.util.concurrent.CountDownLatch(1);
                try {
                    var future = executor.submit(() -> {
                        services.withStoppedDynamicBackup("Lobby", ignored -> {
                            entered.countDown();
                            try {
                                if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("Timeout");
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IOException(e);
                            }
                        });
                        return null;
                    });
                    assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
                    assertThrows(IOException.class, () -> services.start(tasks.find("Lobby").orElseThrow()));
                    assertThrows(IOException.class, () -> dynamic.create("Lobby"));
                    release.countDown();
                    future.get(5, java.util.concurrent.TimeUnit.SECONDS);
                } finally {
                    release.countDown();
                    executor.shutdownNow();
                }
            } finally {
                jobs.shutdown();
                host.shutdown();
                services.shutdown();
            }
        }
    }
}
