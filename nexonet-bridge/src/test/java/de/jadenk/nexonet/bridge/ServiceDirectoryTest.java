package de.jadenk.nexonet.bridge;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.jadenk.nexonet.protocol.Protocol;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ServiceDirectoryTest {
    @Test
    void evacuationAvoidsSourceExcludedFullAndMaintenanceLobbies() {
        ServiceDirectory directory = new ServiceDirectory(new ServiceDirectory.Registry() {
            public void register(ServiceDirectory.Entry entry) {}
            public void unregister(String name) {}
        });
        JsonArray list = new JsonArray();
        list.add(entry("source", 100, false, 0, 10));
        list.add(entry("restarting", 90, false, 0, 10));
        list.add(entry("maintenance", 80, true, 0, 10));
        list.add(entry("full", 70, false, 10, 10));
        list.add(entry("available", 10, false, 8, 10));
        JsonObject update = new JsonObject();
        update.add("list", list);
        directory.handle(Protocol.SERVICES, update);
        Set<String> excluded = Set.of("SOURCE", "restarting");
        assertEquals("available", directory.evacuationLobby(excluded, Map.of(), e -> true).orElseThrow().name());
        assertTrue(directory.evacuationLobby(excluded, Map.of("available", 2), e -> true).isEmpty());
        assertTrue(directory.evacuationLobby(excluded, Map.of(), e -> false).isEmpty());
    }

    @Test
    void sourceIsAlwaysExcluded() {
        JsonObject message = new JsonObject();
        message.addProperty("source", "Lobby-1");
        JsonArray excluded = new JsonArray();
        excluded.add("Lobby-2");
        message.add("exclude", excluded);
        assertEquals(Set.of("Lobby-1", "Lobby-2"), ServiceDirectory.evacuationExclusions(message));
    }

    private static JsonObject entry(String name, int priority, boolean maintenance, int players, int max) {
        JsonObject entry = new JsonObject();
        entry.addProperty("name", name);
        entry.addProperty("port", 40000);
        entry.addProperty("fallback", true);
        entry.addProperty("fallbackPriority", priority);
        entry.addProperty("maintenance", maintenance);
        entry.addProperty("onlinePlayers", players);
        entry.addProperty("maxPlayers", max);
        return entry;
    }
}
