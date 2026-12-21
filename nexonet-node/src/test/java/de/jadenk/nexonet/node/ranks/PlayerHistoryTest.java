package de.jadenk.nexonet.node.ranks;

import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.service.ServiceInfo;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class PlayerHistoryTest {
    @TempDir Path temp;
    private static final String UUID = "0f6c1b8e-1d2a-4c3b-9e8f-112233445566";

    @Test
    void countsPlaytimePerTaskAndVisits() throws Exception {
        try (Database db = new Database(temp.resolve("nexonet.db"))) {
            db.migrate();
            AtomicLong now = new AtomicLong(1_000_000_000_000L);
            PlayerHistory history = new PlayerHistory(db, now::get);
            var lobby = List.of(new ServiceInfo.PlayerInfo(UUID, "Jaden", "Lobby-1"));
            var survival = List.of(new ServiceInfo.PlayerInfo(UUID, "Jaden", "Survival-1"));

            history.seen(lobby);                        // joins: first visit, nothing played yet
            for (int i = 0; i < 3; i++) {               // three minutes in the lobby
                now.addAndGet(60_000);
                history.seen(lobby);
            }
            now.addAndGet(20_000);
            history.seen(lobby);                        // reports within the minute are not written again
            now.addAndGet(40_000);
            history.seen(survival);                     // one more minute, counted where the player is now
            now.addAndGet(60_000);
            history.seen(survival);

            var profile = history.profile(UUID).orElseThrow();
            assertEquals(5 * 60, profile.playtime());
            assertEquals(1, profile.sessions());
            assertEquals(1_000_000_000_000L, profile.firstSeen());
            assertEquals("Survival-1", profile.lastServer());
            assertEquals(List.of(new PlayerHistory.TaskTime("Survival", 120), new PlayerHistory.TaskTime("Lobby", 180))
                    .stream().sorted((a, b) -> Long.compare(b.seconds(), a.seconds())).toList(), profile.tasks());

            now.addAndGet(30 * 60_000);                 // away for half an hour: a new visit, the gap is not playtime
            history.seen(lobby);
            profile = history.profile(UUID).orElseThrow();
            assertEquals(5 * 60, profile.playtime());
            assertEquals(2, profile.sessions());
            assertEquals(1_000_000_000_000L, profile.firstSeen());
        }
    }
}
