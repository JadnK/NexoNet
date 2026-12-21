package de.jadenk.nexonet.node.scheduler;

import static org.junit.jupiter.api.Assertions.*;

import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.settings.SettingsService;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MaintenanceScheduleTest {
    @TempDir Path dir;

    @Test
    void onceAndOvernightWindowsSurviveTimeBasedRecalculation() {
        var plan = MaintenanceSchedule.parse("""
                {"enabled":true,"mode":"once","date":"2026-01-05","start":"23:00","end":"01:00",
                 "zone":"Europe/Berlin","warningMinutes":30}
                """);
        assertFalse(plan.active(Instant.parse("2026-01-05T21:59:59Z")));
        assertNotNull(plan.warning(Instant.parse("2026-01-05T21:30:00Z")));
        assertTrue(plan.active(Instant.parse("2026-01-05T22:00:00Z")));
        assertTrue(plan.active(Instant.parse("2026-01-05T23:59:59Z")));
        assertFalse(plan.active(Instant.parse("2026-01-06T00:00:00Z")));
        assertNull(plan.warning(Instant.parse("2026-01-12T21:30:00Z")));
    }

    @Test
    void weeklyUsesLocalDayAndDaylightSaving() {
        var plan = MaintenanceSchedule.parse("""
                {"enabled":true,"mode":"weekly","days":[7],"start":"04:00","end":"05:00",
                 "zone":"Europe/Berlin","warningMinutes":15}
                """);
        assertTrue(plan.active(Instant.parse("2026-03-29T02:30:00Z")));
        assertNotNull(plan.warning(Instant.parse("2026-03-29T01:45:00Z")));
        assertTrue(plan.active(Instant.parse("2026-10-25T03:30:00Z")));
        assertFalse(plan.active(Instant.parse("2026-10-26T03:30:00Z")));
        assertFalse(MaintenanceSchedule.parse("{\"enabled\":false}").active(Instant.now()));
    }

    @Test
    void validatesSettingsAndAdvertisedAddress() throws Exception {
        try (Database db = new Database(dir.resolve("settings.db"))) {
            db.migrate();
            SettingsService settings = new SettingsService(db);
            for (String value : new String[]{"ws://host:2560", "wss://cluster.example.org:443", "ws://[::1]:2560",
                    "wss://cluster.example.org", "wss://cluster.example.org/", "ws://host", "wss://[::1]", ""}) {
                settings.update(Map.of("cluster.advertisedAddress", value));
                assertEquals(value, settings.get("cluster.advertisedAddress"));
                assertEquals(value, new SettingsService(db).get("cluster.advertisedAddress"));
            }
            for (String value : new String[]{"http://host:80", "host", "ws://user@host:2560", "ws://host:",
                    "ws://host:0", "ws://host:2560/path", "ws://host:65536", "ws://host:2560;echo"}) {
                assertThrows(IllegalArgumentException.class, () -> settings.update(Map.of("cluster.advertisedAddress", value)), value);
            }
            for (String value : new String[]{"{}", "not-json",
                    "{\"enabled\":true,\"mode\":\"weekly\",\"days\":[],\"start\":\"02:00\",\"end\":\"03:00\",\"zone\":\"UTC\",\"warningMinutes\":10}",
                    "{\"enabled\":true,\"mode\":\"once\",\"date\":\"2026-01-05\",\"start\":\"02:00\",\"end\":\"02:00\",\"zone\":\"UTC\",\"warningMinutes\":10}"}) {
                assertThrows(IllegalArgumentException.class, () -> settings.update(Map.of("network.maintenanceSchedule", value)), value);
            }
        }
    }
}
