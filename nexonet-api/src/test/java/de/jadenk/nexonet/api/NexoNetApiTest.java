package de.jadenk.nexonet.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NexoNetApiTest {

    private HttpServer server;
    private NexoNetApi api;
    private final Map<String, String> requests = new ConcurrentHashMap<>();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String key = exchange.getRequestMethod() + " " + exchange.getRequestURI();
            requests.put(key, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String body;
            int status = 200;
            if (!"Bearer nxt_test".equals(auth)) {
                status = 401;
                body = "{\"error\":\"Nicht angemeldet\"}";
            } else {
                body = switch (key) {
                    case "GET /api/services" -> "[{\"name\":\"BedWars-1\",\"task\":\"BedWars\",\"state\":\"RUNNING\","
                            + "\"environment\":\"PAPER\",\"onlinePlayers\":3,\"maxPlayers\":8,"
                            + "\"players\":[{\"uuid\":\"069a79f4-44e9-4726-a5be-fca90e38aaf5\",\"name\":\"Notch\",\"server\":\"BedWars-1\"}]},"
                            + "{\"name\":\"Proxy-1\",\"task\":\"Proxy\",\"state\":\"RUNNING\",\"environment\":\"VELOCITY\"}]";
                    case "POST /api/services" -> "{\"started\":[\"BedWars-2\"]}";
                    case "GET /api/services/BedWars-2" -> "{\"name\":\"BedWars-2\",\"task\":\"BedWars\",\"state\":\"RUNNING\"}";
                    case "GET /api/services/Gibts-Nicht" -> {
                        status = 404;
                        yield "{\"error\":\"Service nicht gefunden\"}";
                    }
                    case "POST /api/services/BedWars-1/stop", "POST /api/players/069a79f4-44e9-4726-a5be-fca90e38aaf5/send" -> "{\"ok\":true}";
                    case "GET /api/tasks/Lobby" -> {
                        status = 403;
                        yield "{\"error\":\"Keine Berechtigung\"}";
                    }
                    default -> {
                        status = 404;
                        yield "{\"error\":\"unbekannt\"}";
                    }
                };
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        api = NexoNetApi.builder().url("http://127.0.0.1:" + server.getAddress().getPort() + "/api/").token("nxt_test").build();
    }

    @AfterEach
    void stop() {
        api.close();
        server.stop(0);
    }

    @Test
    void readsServicesAndPlayers() {
        List<Service> services = api.services();
        assertEquals(2, services.size());
        Service bedwars = services.get(0);
        assertTrue(bedwars.running());
        assertTrue(bedwars.hasSpace());
        assertFalse(bedwars.proxy());
        assertTrue(services.get(1).proxy(), "proxy derived from environment");
        assertEquals("Notch", bedwars.players().get(0).name());
        assertEquals(1, api.services("bedwars").size());
    }

    @Test
    void startsWaitsSendsAndStops() {
        String name = api.startService("BedWars");
        assertEquals("BedWars-2", name);
        assertTrue(requests.get("POST /api/services").contains("\"task\":\"BedWars\""));
        assertEquals(ServiceState.RUNNING, api.awaitRunning(name, Duration.ofSeconds(5)).state());
        api.sendPlayer(java.util.UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"), name);
        assertTrue(requests.get("POST /api/players/069a79f4-44e9-4726-a5be-fca90e38aaf5/send").contains("BedWars-2"));
        api.stopService("BedWars-1");
        assertTrue(requests.containsKey("POST /api/services/BedWars-1/stop"));
    }

    @Test
    void reportsErrorsWithStatus() {
        assertTrue(api.service("Gibts-Nicht").isEmpty());
        NexoNetException e = assertThrows(NexoNetException.class, () -> api.task("Lobby"));
        assertTrue(e.forbidden());
        assertEquals("Keine Berechtigung", e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> NexoNetApi.builder().url("http://x").token("falsch").build());
    }

    @Test
    void asyncRunsOffThread() throws Exception {
        assertEquals(2, api.async(() -> api.services().size()).get().intValue());
    }
}
