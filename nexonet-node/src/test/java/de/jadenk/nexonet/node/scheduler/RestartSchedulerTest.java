package de.jadenk.nexonet.node.scheduler;

import static org.junit.jupiter.api.Assertions.assertEquals;

import de.jadenk.nexonet.node.task.ServiceTask;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class RestartSchedulerTest {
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
}
