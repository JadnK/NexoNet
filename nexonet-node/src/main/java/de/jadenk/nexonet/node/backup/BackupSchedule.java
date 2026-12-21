package de.jadenk.nexonet.node.backup;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;

/** Daily backup schedule for manually held static services. */
public record BackupSchedule(boolean enabled, String time, String zone) {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm")
            .withResolverStyle(ResolverStyle.STRICT);

    public static BackupSchedule defaults() {
        return new BackupSchedule(false, "04:00", "Europe/Berlin");
    }

    public void validate() {
        try {
            LocalTime.parse(time, TIME);
            ZoneId.of(zone);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Ungültige Uhrzeit oder Zeitzone", e);
        }
    }

    public LocalDate dueDate(Instant now) {
        if (!enabled) return null;
        var current = now.atZone(ZoneId.of(zone));
        var day = current.toLocalDate();
        return now.isBefore(day.atTime(LocalTime.parse(time, TIME)).atZone(current.getZone()).toInstant()) ? null : day;
    }
}
