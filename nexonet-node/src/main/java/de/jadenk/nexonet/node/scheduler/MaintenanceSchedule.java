package de.jadenk.nexonet.node.scheduler;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.util.Json;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** A single network-wide schedule, independent of manual task maintenance. */
public final class MaintenanceSchedule {
    public record Window(Instant start, Instant end) {}

    private final boolean enabled;
    private final boolean weekly;
    private final ZoneId zone;
    private final LocalDate date;
    private final LocalTime start;
    private final LocalTime end;
    private final List<Integer> days;
    private final int warningMinutes;

    private MaintenanceSchedule(JsonNode node) {
        if (!node.isObject() || !node.path("enabled").isBoolean()) throw new IllegalArgumentException("Ungültiger Wartungsplan");
        enabled = node.path("enabled").asBoolean();
        if (!enabled) {
            weekly = false;
            zone = ZoneId.of("UTC");
            date = null;
            start = end = LocalTime.MIDNIGHT;
            days = List.of();
            warningMinutes = 0;
            return;
        }
        try {
            String mode = node.path("mode").asText();
            if (!mode.equals("once") && !mode.equals("weekly")) throw new IllegalArgumentException("Ungültige Wiederholung");
            weekly = mode.equals("weekly");
            zone = ZoneId.of(node.path("zone").asText());
            start = LocalTime.parse(node.path("start").asText());
            end = LocalTime.parse(node.path("end").asText());
            if (start.equals(end)) throw new IllegalArgumentException("Beginn und Ende müssen verschieden sein");
            date = weekly ? null : LocalDate.parse(node.path("date").asText());
            JsonNode selected = node.path("days");
            List<Integer> parsed = new ArrayList<>();
            if (weekly) {
                if (!selected.isArray()) throw new IllegalArgumentException("Wähle mindestens einen Wochentag");
                for (JsonNode day : selected) {
                    if (!day.isInt() || day.asInt() < 1 || day.asInt() > 7 || parsed.contains(day.asInt()))
                        throw new IllegalArgumentException("Ungültiger Wochentag");
                    parsed.add(day.asInt());
                }
                if (parsed.isEmpty()) throw new IllegalArgumentException("Wähle mindestens einen Wochentag");
            }
            days = List.copyOf(parsed);
            JsonNode warning = node.path("warningMinutes");
            if (!warning.isInt() || warning.asInt() < 0 || warning.asInt() > 1440)
                throw new IllegalArgumentException("Vorwarnung: 0 bis 1440 Minuten");
            warningMinutes = warning.asInt();
        } catch (java.time.DateTimeException e) {
            throw new IllegalArgumentException("Ungültiges Datum, Uhrzeit oder Zeitzone", e);
        }
    }

    public static MaintenanceSchedule parse(String json) {
        try {
            return new MaintenanceSchedule(Json.tree(json));
        } catch (java.io.UncheckedIOException | NullPointerException e) {
            throw new IllegalArgumentException("Ungültiger Wartungsplan", e);
        }
    }

    private Window window(LocalDate day) {
        if (weekly ? !days.contains(day.getDayOfWeek().getValue()) : !day.equals(date)) return null;
        Instant from = LocalDateTime.of(day, start).atZone(zone).toInstant();
        Instant until = LocalDateTime.of(end.isAfter(start) ? day : day.plusDays(1), end).atZone(zone).toInstant();
        return until.isAfter(from) ? new Window(from, until) : null;
    }

    public boolean active(Instant now) {
        if (!enabled) return false;
        LocalDate today = now.atZone(zone).toLocalDate();
        for (LocalDate day : List.of(today.minusDays(1), today)) {
            Window w = window(day);
            if (w != null && !now.isBefore(w.start()) && now.isBefore(w.end())) return true;
        }
        return false;
    }

    public Window warning(Instant now) {
        if (!enabled || warningMinutes == 0) return null;
        LocalDate today = now.atZone(zone).toLocalDate();
        for (LocalDate day : List.of(today, today.plusDays(1))) {
            Window w = window(day);
            if (w != null && now.isBefore(w.start()) && !now.isBefore(w.start().minus(Duration.ofMinutes(warningMinutes)))) return w;
        }
        return null;
    }
}
