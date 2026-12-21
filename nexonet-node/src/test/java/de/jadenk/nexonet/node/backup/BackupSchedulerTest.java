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
import de.jadenk.nexonet.node.task.Environment;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.task.TaskService;
import de.jadenk.nexonet.node.util.Json;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BackupSchedulerTest {
    @TempDir Path temp;

    @Test
    void dailyScheduleUsesTimezoneAndValidatesInput() {
        var plan = new BackupSchedule(true, "04:00", "Europe/Berlin");
        plan.validate();
        assertNull(plan.dueDate(Instant.parse("2026-01-01T02:59:59Z")));
        assertEquals(LocalDate.of(2026, 1, 1), plan.dueDate(Instant.parse("2026-01-01T03:00:00Z")));
        assertEquals(LocalDate.of(2026, 7, 1), plan.dueDate(Instant.parse("2026-07-01T02:00:00Z")));
        assertNull(new BackupSchedule(false, "04:00", "UTC").dueDate(Instant.now()));
        assertThrows(IllegalArgumentException.class, () -> new BackupSchedule(true, "24:00", "UTC").validate());
        assertThrows(IllegalArgumentException.class, () -> new BackupSchedule(true, "04:00", "invalid").validate());
    }

    @Test
    void scheduledHeldServiceIsBackedUpOncePerDayAndFailureDoesNotMarkDone() throws Exception {
        try (Database db = new Database(temp.resolve("test.db"))) {
            db.migrate();
            var events = new EventBus();
            var settings = new SettingsService(db);
            var tasks = new TaskService(db, events);
            var task = ServiceTask.defaults("World", Environment.PAPER);
            task.staticServices = true;
            tasks.create(task);
            settings.set("static.node.world-1", "head");
            settings.set("static.held.world-1", "true");
            settings.set(BackupScheduler.configKey("World"), Json.write(new BackupSchedule(true, "00:00", "UTC")));
            var nodes = new NodeManager(db, events, "head");
            var audit = new AuditLog(db, events);
            var services = new ServiceManager(tasks, nodes, settings, events, audit, 100);
            var jobs = new JobManager(events);
            var host = new LocalServiceHost("head", new NodeConfig(), temp, null, null, services);
            nodes.setLocal(new LocalNodeHandle("head", host, null, "127.0.0.1"));
            Path dir = Files.createDirectory(temp.resolve("services").resolve("static").resolve("World-1"));
            Files.writeString(dir.resolve("level.dat"), "world");
            var head = new HeadServices(temp, null, null, db, events, settings, null, null, audit, tasks,
                    null, null, null, jobs, nodes, services,
                    null, null, null, null, null, null, null, null, null, null, null, 0);
            var store = new BackupStore(temp.resolve("backup"));
            var scheduler = new BackupScheduler(head, store);
            try {
                scheduler.tick();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (settings.get("backup.last.world-1").isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
                assertEquals(LocalDate.now(java.time.ZoneOffset.UTC).toString(), settings.get("backup.last.world-1"));
                assertEquals(1, store.list().size());
                scheduler.tick();
                Thread.sleep(100);
                assertEquals(1, store.list().size());
                settings.set("static.node.world-2", "head");
                scheduler.tick();
                deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (settings.get(BackupScheduler.statusKey("world-2")).isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
                assertTrue(settings.get(BackupScheduler.statusKey("world-2")).startsWith("Fehlgeschlagen:"));
                assertEquals("", settings.get("backup.last.world-2"));
            } finally {
                scheduler.stop();
                jobs.shutdown();
                host.shutdown();
                services.shutdown();
            }
        }
    }
}
