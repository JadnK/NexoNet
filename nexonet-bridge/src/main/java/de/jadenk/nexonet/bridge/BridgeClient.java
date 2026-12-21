package de.jadenk.nexonet.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.jadenk.nexonet.protocol.Protocol;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Connection from a service to its NexoNet node. Platform independent: Paper, Velocity and
 * BungeeCord all ship Gson and Java 11+, so the JDK WebSocket client is enough.
 */
public final class BridgeClient {

    public interface Log {
        void info(String message);

        void warn(String message);
    }

    public interface Handler {
        void onWelcome(JsonObject welcome);

        void onMessage(String type, JsonObject message);

        void onDisconnected();
    }

    private final String url;
    private final String token;
    private final Log log;
    private final Handler handler;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-bridge");
        thread.setDaemon(true);
        return thread;
    });
    private final Object sendLock = new Object();
    private volatile WebSocket socket;
    private volatile boolean welcomed;
    private volatile boolean running = true;
    private volatile int backoff = 1;
    private volatile boolean warnedOnce;

    private BridgeClient(String url, String token, Log log, Handler handler) {
        this.url = url;
        this.token = token;
        this.log = log;
        this.handler = handler;
    }

    /** Returns {@code null} when this server was not started by NexoNet. */
    public static BridgeClient fromEnvironment(Log log, Handler handler) {
        String url = Protocol.env(Protocol.ENV_BRIDGE_URL);
        String token = Protocol.env(Protocol.ENV_TOKEN);
        if (url == null || token == null) {
            return null;
        }
        return new BridgeClient(url, token, log, handler);
    }

    public static String serviceName() {
        String name = Protocol.env(Protocol.ENV_SERVICE);
        return name == null ? "unbekannt" : name;
    }

    public ScheduledExecutorService scheduler() {
        return scheduler;
    }

    public boolean connected() {
        return welcomed;
    }

    public void start() {
        scheduler.execute(this::connect);
    }

    public void stop() {
        running = false;
        WebSocket ws = socket;
        if (ws != null) {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown").get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // closing anyway
            }
        }
        scheduler.shutdownNow();
    }

    private void connect() {
        if (!running) {
            return;
        }
        try {
            socket = HttpClient.newHttpClient().newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .buildAsync(URI.create(url), new Listener())
                    .get(15, TimeUnit.SECONDS);
            JsonObject hello = new JsonObject();
            hello.addProperty("t", Protocol.HELLO);
            hello.addProperty("token", token);
            hello.addProperty("service", serviceName());
            hello.addProperty("protocol", Protocol.VERSION);
            send(hello);
            backoff = 1;
        } catch (Exception e) {
            if (!warnedOnce) {
                log.warn("NexoNet-Node nicht erreichbar (" + e.getMessage() + "), versuche es weiter …");
                warnedOnce = true;
            }
            retry();
        }
    }

    private void retry() {
        welcomed = false;
        socket = null;
        if (!running) {
            return;
        }
        int delay = backoff;
        backoff = Math.min(15, backoff * 2);
        try {
            scheduler.schedule(this::connect, delay, TimeUnit.SECONDS);
        } catch (RuntimeException ignored) {
            // scheduler shut down
        }
    }

    public void send(JsonObject message) {
        WebSocket ws = socket;
        if (ws == null) {
            return;
        }

        String text = message.toString();
        synchronized (sendLock) {
            try {
                ws.sendText(text, true).get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                // the listener reconnects
            }
        }
    }

    public void evacuationResult(String reservation, boolean success) {
        JsonObject result = message(Protocol.EVACUATE_RESULT);
        result.addProperty("reservation", reservation);
        result.addProperty("success", success);
        send(result);
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String text = buffer.toString();
                buffer.setLength(0);
                try {
                    handle(JsonParser.parseString(text).getAsJsonObject());
                } catch (RuntimeException e) {
                    log.warn("Ungültige Nachricht von NexoNet: " + e.getMessage());
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            disconnected(statusCode == 4003 ? "abgelehnt: " + reason : "getrennt");
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            disconnected(error.getMessage());
        }
    }

    private void disconnected(String reason) {
        boolean was = welcomed;
        welcomed = false;
        if (was) {
            log.warn("Verbindung zu NexoNet " + reason + " – verbinde neu");
            handler.onDisconnected();
        }
        retry();
    }

    private void handle(JsonObject message) {
        String type = message.has("t") ? message.get("t").getAsString() : "";
        switch (type) {
            case Protocol.WELCOME -> {
                welcomed = true;
                warnedOnce = false;
                log.info("Mit NexoNet verbunden als " + serviceName());
                handler.onWelcome(message);
            }
            case Protocol.PING -> {
                JsonObject pong = new JsonObject();
                pong.addProperty("t", Protocol.PONG);
                scheduler.execute(() -> send(pong));
            }
            case Protocol.ERROR -> log.warn("NexoNet meldet: " + (message.has("message") ? message.get("message").getAsString() : "?"));
            default -> handler.onMessage(type, message);
        }
    }

    /* ---------------------------------------------------------------- helpers */

    /** Version of this bridge jar (from plugin.yml), sent with READY so the panel can spot old bridges. */
    public static final String VERSION = readVersion();

    private static String readVersion() {
        try (var in = BridgeClient.class.getResourceAsStream("/plugin.yml")) {
            if (in != null) {
                for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                    if (line.startsWith("version:")) {
                        return line.substring(8).trim().replace("'", "").replace("\"", "");
                    }
                }
            }
        } catch (java.io.IOException ignored) {
            // unknown
        }
        return "";
    }

    /** READY with this bridge's version. */
    public static JsonObject ready() {
        JsonObject message = message(Protocol.READY);
        message.addProperty("version", VERSION);
        message.addProperty("coordinatedEvacuation", true);
        return message;
    }

    public static JsonObject message(String type) {
        JsonObject message = new JsonObject();
        message.addProperty("t", type);
        return message;
    }

    public static String string(JsonObject object, String key, String fallback) {
        return object != null && object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : fallback;
    }

    public static int integer(JsonObject object, String key, int fallback) {
        try {
            return object != null && object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsInt() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    public static boolean bool(JsonObject object, String key, boolean fallback) {
        try {
            return object != null && object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsBoolean() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    public static void addMemory(JsonObject metrics) {
        Runtime runtime = Runtime.getRuntime();
        metrics.addProperty("heapUsed", runtime.totalMemory() - runtime.freeMemory());
        metrics.addProperty("heapMax", runtime.maxMemory());
    }
}
