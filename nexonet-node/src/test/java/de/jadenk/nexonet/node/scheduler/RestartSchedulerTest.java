package de.jadenk.nexonet.node.scheduler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.task.TaskService;
import de.jadenk.nexonet.node.task.Environment;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.cluster.NodeManager;
import de.jadenk.nexonet.node.service.ServiceManager;
import de.jadenk.nexonet.node.settings.SettingsService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RestartSchedulerTest {
    @TempDir Path dir;

    @Test
    void recoversAnUnfinishedWarningAfterSchedulerRestart() throws Exception {
        try (Database db = new Database(dir.resolve("scheduler.db"))) {
            db.migrate();
            var events = new EventBus();
            var settings = new SettingsService(db);
            var tasks = new TaskService(db, events);
            var services = new ServiceManager(tasks, new NodeManager(db, events, "head"), settings, events, null, 100);
            try {
                var target = Instant.now().truncatedTo(ChronoUnit.MINUTES);
                var time = target.atZone(ZoneOffset.UTC);
                var task = ServiceTask.defaults("Lobby", Environment.PAPER);
                task.autoRestart.enabled = true;
                task.autoRestart.zone = "UTC";
                task.autoRestart.time = time.toLocalTime().toString();
                task.autoRestart.warningSeconds = 60;
                tasks.create(task);
                var first = new RestartScheduler(tasks, services, settings);
                first.schedule(task, target.minusSeconds(30));
                assertEquals("", settings.get("restart.last.lobby"));
                first.stop();

                var second = new RestartScheduler(tasks, services, settings);
                try {
                    second.schedule(task, target);
                    long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
                    while (settings.get("restart.last.lobby").isEmpty() && System.nanoTime() < until) {
                        Thread.sleep(10);
                    }
                    assertEquals(time.toLocalDate().toString(), settings.get("restart.last.lobby"));
                } finally {
                    second.stop();
                }
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void respectsTimeZoneAndDaylightSavingTransitions() {
        var schedule = new ServiceTask.AutoRestart();
        schedule.zone = "Europe/Berlin";
        schedule.time = "04:00";
        assertEquals(60_000, RestartScheduler.delayMillis(schedule, LocalDate.of(2026, 1, 1),
                Instant.parse("2026-01-01T02:59:00Z")));
        assertEquals(60_000, RestartScheduler.delayMillis(schedule, LocalDate.of(2026, 7, 1),
                Instant.parse("2026-07-01T01:59:00Z")));
        schedule.time = "02:30";
        assertEquals(60_000, RestartScheduler.delayMillis(schedule, LocalDate.of(2026, 3, 29),
                Instant.parse("2026-03-29T01:29:00Z")));
        assertEquals(60_000, RestartScheduler.delayMillis(schedule, LocalDate.of(2026, 10, 25),
                Instant.parse("2026-10-25T00:29:00Z")));
    }

    @Test
    void detectsOtherTasksRestartingAtSameInstantAcrossTimeZones() {
        var schedule = new ServiceTask.AutoRestart();
        assertFalse(schedule.movePlayers);
        schedule.enabled = true;
        schedule.zone = "Europe/Berlin";
        schedule.time = "04:00";
        schedule.days = java.util.List.of(1);
        assertTrue(RestartScheduler.restartsNear(schedule, Instant.parse("2026-01-05T03:00:00Z")));
        assertFalse(RestartScheduler.restartsNear(schedule, Instant.parse("2026-01-06T03:00:00Z")));
        assertFalse(RestartScheduler.restartsNear(schedule, Instant.parse("2026-01-05T03:00:11Z")));
    }

    @Test
    void givesTransfersTenSecondsEvenWithoutAdvanceWarning() {
        assertEquals(50_000, RestartScheduler.moveDelayMillis(60_000));
        assertEquals(0, RestartScheduler.moveDelayMillis(5_000));
        assertEquals(0, RestartScheduler.moveDelayMillis(-1));
    }
}
