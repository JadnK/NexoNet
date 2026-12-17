package de.jadenk.nexonet.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.jadenk.nexonet.api.spi.DefaultNexoNetApi;
import de.jadenk.nexonet.api.spi.Transport;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class EventsTest {

    /** A transport that records calls and lets the test push service lists. */
    static final class Fake implements Transport {
        final List<String> calls = new ArrayList<>();
        Consumer<JsonArray> listener;

        @Override
        public JsonElement call(String op, JsonObject args) {
            calls.add(op + " " + args);
            return JsonParser.parseString("{\"started\":[\"BedWars-1\"]}");
        }

        @Override
        public void subscribe(Consumer<JsonArray> services) {
            listener = services;
        }

        @Override
        public boolean bridged() {
            return true;
        }
    }

    private static JsonArray services(String json) {
        return JsonParser.parseString(json).getAsJsonArray();
    }

    @Test
    void firesServiceAndPlayerEvents() {
        Fake fake = new Fake();
        DefaultNexoNetApi api = new DefaultNexoNetApi(fake);
        List<String> events = new ArrayList<>();
        api.onServiceStart(s -> events.add("start " + s.name()));
        api.onServiceStop(s -> events.add("stop " + s.name()));
        api.onPlayerJoin(p -> events.add("join " + p.name() + "@" + p.server()));
        api.onPlayerSwitch(p -> events.add("switch " + p.name() + "@" + p.server()));
        api.onPlayerQuit(p -> events.add("quit " + p.name()));

        fake.listener.accept(services("[{\"name\":\"Proxy-1\",\"task\":\"Proxy\",\"state\":\"RUNNING\",\"environment\":\"VELOCITY\"},"
                + "{\"name\":\"BedWars-1\",\"task\":\"BedWars\",\"state\":\"STARTING\"}]"));
        assertTrue(events.isEmpty(), "the first list is only the starting point");

        fake.listener.accept(services("[{\"name\":\"Proxy-1\",\"task\":\"Proxy\",\"state\":\"RUNNING\",\"environment\":\"VELOCITY\","
                + "\"players\":[{\"uuid\":\"069a79f4-44e9-4726-a5be-fca90e38aaf5\",\"name\":\"Notch\",\"server\":\"Lobby-1\"}]},"
                + "{\"name\":\"BedWars-1\",\"task\":\"BedWars\",\"state\":\"STOPPING\",\"startedAt\":1000,\"properties\":{\"state\":\"WAITING\"}}]"));
        fake.listener.accept(services("[{\"name\":\"Proxy-1\",\"task\":\"Proxy\",\"state\":\"RUNNING\",\"environment\":\"VELOCITY\","
                + "\"players\":[{\"uuid\":\"069a79f4-44e9-4726-a5be-fca90e38aaf5\",\"name\":\"Notch\",\"server\":\"BedWars-1\"}]}]"));
        fake.listener.accept(services("[{\"name\":\"Proxy-1\",\"task\":\"Proxy\",\"state\":\"RUNNING\",\"environment\":\"VELOCITY\"}]"));

        assertEquals(List.of("start BedWars-1", "join Notch@Lobby-1", "stop BedWars-1", "switch Notch@BedWars-1", "quit Notch"), events);
    }

    @Test
    void serviceRequestSendsItsSettings() {
        Fake fake = new Fake();
        DefaultNexoNetApi api = new DefaultNexoNetApi(fake);
        api.startService(ServiceRequest.of("BedWars").template("map-castle").env("MAP", "Castle").property("map", "Castle").maxPlayers(8));
        String call = fake.calls.get(0);
        assertTrue(call.startsWith("start "));
        assertTrue(call.contains("\"templates\":[\"map-castle\"]"), call);
        assertTrue(call.contains("\"MAP\":\"Castle\""), call);
        assertTrue(call.contains("\"maxPlayers\":8"), call);
    }
}
