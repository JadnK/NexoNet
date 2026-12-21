package de.jadenk.nexonet.node.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.service.LocalService;
import de.jadenk.nexonet.node.service.LocalServiceHost;
import de.jadenk.nexonet.node.service.NodeEvents;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.protocol.Protocol;
import io.javalin.Javalin;
import io.javalin.websocket.WsContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Loopback-only WebSocket that the NexoNet bridge plugin inside each service connects to.
 *
 * <p>Security model: every service gets its own random token through an environment variable.
 * A connection is bound to exactly one service by that token and may only send the few report
 * messages listed in {@link #ALLOWED}. There is no way to reach users, permissions, files or
 * other services from here – a compromised plugin on a sub-server cannot give itself rights.
 */
public final class BridgeServer {

    private static final Logger LOG = LoggerFactory.getLogger(BridgeServer.class);
    private static final Set<String> ALLOWED = Set.of(Protocol.READY, Protocol.PLAYERS, Protocol.METRICS, Protocol.PONG,
            Protocol.PERM_CHANGE, Protocol.PERM_STATUS, Protocol.PROXY_COMMANDS, Protocol.API_REQUEST, Protocol.DISCORD_VERIFY);
    private static final int MAX_MESSAGES_PER_10S = 120;

    private static final class Connection {
        final WsContext ctx;
        final Object lock = new Object();
        final long openedAt = System.currentTimeMillis();
        volatile String service;
        volatile boolean proxy;
        volatile long windowStart = System.currentTimeMillis();
        volatile int windowCount;

        Connection(WsContext ctx) {
            this.ctx = ctx;
        }
    }

    private final String nodeName;
    private final NodeConfig config;
    private final LocalServiceHost host;
    private final NodeEvents events;
    private final Map<String, Connection> bySession = new ConcurrentHashMap<>();
    private final Map<String, Connection> byService = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-bridge");
        thread.setDaemon(true);
        return thread;
    });
    private Javalin app;

    public BridgeServer(String nodeName, NodeConfig config, LocalServiceHost host, NodeEvents events) {
        this.nodeName = nodeName;
        this.config = config;
        this.host = host;
        this.events = events;
    }

    public void start() {
        app = Javalin.create(cfg -> {
            cfg.showJavalinBanner = false;
            cfg.jetty.modifyWebSocketServletFactory(factory -> {
                factory.setMaxTextMessageSize(512 * 1024);
                factory.setIdleTimeout(Duration.ofSeconds(90));
            });
        });
        app.ws("/bridge", ws -> {
            ws.onConnect(ctx -> bySession.put(ctx.sessionId(), new Connection(ctx)));
            ws.onMessage(ctx -> handle(ctx.sessionId(), ctx.message()));
            ws.onClose(ctx -> closed(ctx.sessionId()));
            ws.onError(ctx -> closed(ctx.sessionId()));
        });
        // Only reachable from processes on this machine.
        app.start("127.0.0.1", config.network.bridgePort);
        scheduler.scheduleAtFixedRate(this::housekeeping, 5, 5, TimeUnit.SECONDS);
        LOG.info("Bridge-Kanal lauscht auf 127.0.0.1:{}", config.network.bridgePort);
    }

    public void stop() {
        scheduler.shutdownNow();
        if (app != null) {
            app.stop();
        }
    }

    private static String key(String service) {
        return service.toLowerCase(Locale.ROOT);
    }

    private void handle(String sessionId, String raw) {
        Connection connection = bySession.get(sessionId);
        if (connection == null) {
            return;
        }
        if (raw.length() > 512 * 1024) {
            connection.ctx.closeSession(1009, "too large");
            return;
        }
        long now = System.currentTimeMillis();
        if (now - connection.windowStart > 10_000) {
            connection.windowStart = now;
            connection.windowCount = 0;
        }
        if (++connection.windowCount > MAX_MESSAGES_PER_10S) {
            LOG.warn("Bridge von {} sendet zu viele Nachrichten – Verbindung getrennt", connection.service);
            connection.ctx.closeSession(1008, "rate limit");
            return;
        }
        JsonNode message;
        try {
            message = Json.tree(raw);
        } catch (RuntimeException e) {
            connection.ctx.closeSession(1003, "invalid json");
            return;
        }
        String type = message.path("t").asText();
        if (connection.service == null) {
            authenticate(connection, type, message);
            return;
        }
        if (!ALLOWED.contains(type)) {
            LOG.debug("Bridge {} sendete nicht erlaubten Typ '{}'", connection.service, type);
            return;
        }
        if (type.equals(Protocol.READY)) {
            host.markRunning(connection.service, "Bridge");
        }
        events.bridgeMessage(nodeName, connection.service, message);
    }

    private void authenticate(Connection connection, String type, JsonNode message) {
        if (!type.equals(Protocol.HELLO)) {
            reject(connection, "hello erwartet");
            return;
        }
        Optional<LocalService> service = host.byToken(message.path("token").asText());
        if (service.isEmpty()) {
            LOG.warn("Bridge-Verbindung mit ungültigem Token abgelehnt");
            reject(connection, "ungültiges Token");
            return;
        }
        String name = service.get().name();
        connection.service = name;
        connection.proxy = service.get().spec().environment.proxy();
        Connection previous = byService.put(key(name), connection);
        if (previous != null && previous != connection) {
            previous.service = null;
            previous.ctx.closeSession(4009, "replaced");
        }
        LOG.info("Bridge von {} verbunden", name);
        events.bridgeConnected(nodeName, name);
    }

    private void reject(Connection connection, String reason) {
        send(connection, Json.object().put("t", Protocol.ERROR).put("message", reason));
        connection.ctx.closeSession(4003, reason);
    }

    private void closed(String sessionId) {
        Connection connection = bySession.remove(sessionId);
        if (connection == null || connection.service == null) {
            return;
        }
        if (byService.remove(key(connection.service), connection)) {
            events.bridgeDisconnected(nodeName, connection.service);
        }
    }

    private void send(Connection connection, JsonNode message) {
        String text = Json.write(message);
        synchronized (connection.lock) {
            try {
                if (connection.ctx.session.isOpen()) {
                    connection.ctx.send(text);
                }
            } catch (RuntimeException e) {
                LOG.debug("Senden an Bridge fehlgeschlagen: {}", e.getMessage());
            }
        }
    }

    public void send(String service, JsonNode message) {
        Connection connection = byService.get(key(service));
        if (connection != null) {
            send(connection, message);
        }
    }

    public void broadcastProxies(JsonNode message) {
        for (Connection connection : byService.values()) {
            if (connection.proxy) {
                send(connection, message);
            }
        }
    }

    public boolean connected(String service) {
        return byService.containsKey(key(service));
    }

    private void housekeeping() {
        long now = System.currentTimeMillis();
        for (Connection connection : bySession.values()) {
            if (connection.service == null && now - connection.openedAt > 10_000) {
                connection.ctx.closeSession(4001, "auth timeout");
            }
        }
        for (Connection connection : byService.values()) {
            send(connection, Json.object().put("t", Protocol.PING));
        }
    }
}
