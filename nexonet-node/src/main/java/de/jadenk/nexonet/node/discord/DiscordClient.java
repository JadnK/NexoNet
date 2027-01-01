package de.jadenk.nexonet.node.discord;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.util.Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A small Discord bot client: REST plus one gateway session for slash commands and member updates.
 *
 * <p>The bot may already run elsewhere (tickets and the like): NexoNet only adds its own guild command and never
 * replaces the bot's other commands. A second gateway session of the same bot is allowed; both receive the events,
 * each answers only its own commands.
 */
public final class DiscordClient {
    private static final Logger LOG = LoggerFactory.getLogger(DiscordClient.class);
    static final int INTENT_GUILDS = 1;
    static final int INTENT_GUILD_MEMBERS = 1 << 1;
    static final int INTENT_GUILD_MODERATION = 1 << 2;
    static final int INTENT_GUILD_VOICE_STATES = 1 << 7;
    static final int INTENT_GUILD_MESSAGES = 1 << 9;
    static final int INTENT_MESSAGE_CONTENT = 1 << 15;
    /** Not privileged: always asked for. */
    static final int INTENTS_BASE = INTENT_GUILDS | INTENT_GUILD_MODERATION | INTENT_GUILD_VOICE_STATES | INTENT_GUILD_MESSAGES;

    public interface Listener {
        void ready(String applicationId, String botName);

        void dispatch(String type, JsonNode data);

        void status(String text, boolean connected);
    }

    /** A Discord API error with the HTTP status, e.g. 403 for a role above the bot's own. */
    public static final class DiscordException extends IOException {
        private final int status;

        DiscordException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private final String token;
    private final String apiBase;
    private final Listener listener;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-discord-gateway");
        thread.setDaemon(true);
        return thread;
    });

    private volatile boolean running;
    private volatile WebSocket socket;
    private volatile ScheduledFuture<?> heartbeat;
    private volatile boolean acked = true;
    private volatile Long sequence;
    private volatile String sessionId;
    private volatile String resumeUrl;
    private volatile String gatewayUrl;
    private volatile int intents = INTENTS_BASE | INTENT_GUILD_MEMBERS | INTENT_MESSAGE_CONTENT;
    private volatile boolean membersIntent = true;
    private volatile boolean contentIntent = true;
    private volatile ObjectNode presence;
    private volatile int attempt;
    /** Bumped for every connection, so callbacks of an old socket do nothing. */
    private volatile int generation;

    public DiscordClient(String token, String apiBase, Listener listener) {
        this.token = token;
        this.apiBase = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
        this.listener = listener;
    }

    /** Whether Discord allowed the member intent (role changes arrive at once; otherwise they are polled). */
    public boolean membersIntent() {
        return membersIntent;
    }

    /** Whether Discord allowed the message content intent (needed for auto-mod, auto-answers, counting …). */
    public boolean contentIntent() {
        return contentIntent;
    }

    /** The bot's status ("Spielt …"); sent now and after every reconnect. */
    public void setPresence(String text, int type) {
        ObjectNode d = Json.object().put("status", "online").put("afk", false);
        d.putNull("since");
        d.putArray("activities").addObject().put("name", text).put("type", type);
        presence = d;
        int gen = generation;
        if (socket != null) send(gen, Json.object().put("op", 3).<ObjectNode>set("d", d));
    }

    public JsonNode put(String path, Object body) throws IOException {
        return request("PUT", path, body);
    }

    public void start() {
        running = true;
        executor.execute(this::connect);
    }

    public void stop() {
        running = false;
        generation++;
        ScheduledFuture<?> beat = heartbeat;
        if (beat != null) beat.cancel(false);
        WebSocket ws = socket;
        if (ws != null) {
            try {
                ws.sendClose(1000, "stop");
            } catch (RuntimeException ignored) {
                // already closed
            }
        }
        executor.shutdownNow();
    }

    /* ---------------------------------------------------------------- REST */

    public JsonNode get(String path) throws IOException {
        return request("GET", path, null);
    }

    public JsonNode post(String path, Object body) throws IOException {
        return request("POST", path, body);
    }

    public JsonNode patch(String path, Object body) throws IOException {
        return request("PATCH", path, body);
    }

    public JsonNode put(String path) throws IOException {
        return request("PUT", path, null);
    }

    public JsonNode delete(String path) throws IOException {
        return request("DELETE", path, null);
    }

    /** A message with one file attached (e.g. a ticket transcript). */
    public JsonNode postFile(String path, Object payload, String fileName, byte[] data) throws IOException {
        String boundary = "nexonet" + Long.toHexString(ThreadLocalRandom.current().nextLong());
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        String safeName = fileName.replaceAll("[^A-Za-z0-9._-]", "_");
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"payload_json\"\r\n"
                + "Content-Type: application/json\r\n\r\n" + Json.write(payload) + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"files[0]\"; filename=\"" + safeName
                + "\"\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(data);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(apiBase + path))
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bot " + token)
                .header("User-Agent", "DiscordBot (https://github.com/JadnK/NexoNet, 1)")
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Abgebrochen");
        }
        if (response.statusCode() >= 200 && response.statusCode() < 300) {
            return response.body() == null || response.body().isBlank() ? Json.object() : Json.tree(response.body());
        }
        throw new DiscordException(response.statusCode(), "Discord " + response.statusCode() + ": " + response.body());
    }

    JsonNode request(String method, String path, Object body) throws IOException {
        for (int tries = 0; ; tries++) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(apiBase + path))
                    .timeout(Duration.ofSeconds(20))
                    .header("Authorization", "Bot " + token)
                    .header("User-Agent", "DiscordBot (https://github.com/JadnK/NexoNet, 1)");
            if (body != null) {
                builder.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8));
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> response;
            try {
                response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Abgebrochen");
            }
            int status = response.statusCode();
            if (status == 429 && tries < 3) {
                double wait = 1;
                try {
                    wait = Json.tree(response.body()).path("retry_after").asDouble(1);
                } catch (RuntimeException ignored) {
                    // no JSON body
                }
                try {
                    Thread.sleep((long) Math.min(30_000, Math.max(100, wait * 1000)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Abgebrochen");
                }
                continue;
            }
            if (status >= 200 && status < 300) {
                return response.body() == null || response.body().isBlank() ? Json.object() : Json.tree(response.body());
            }
            String message = response.body();
            try {
                message = Json.tree(response.body()).path("message").asText(message);
            } catch (RuntimeException ignored) {
                // keep the raw text
            }
            throw new DiscordException(status, "Discord " + status + ": " + message);
        }
    }

    /* ---------------------------------------------------------------- gateway */

    private void connect() {
        if (!running) return;
        int gen = ++generation;
        try {
            String base = resumeUrl != null && sessionId != null ? resumeUrl : gatewayUrl();
            URI uri = URI.create(base + (base.contains("?") ? "&" : "/?") + "v=10&encoding=json");
            http.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(15))
                    .buildAsync(uri, new SocketListener(gen))
                    .whenComplete((ws, error) -> {
                        if (error != null) {
                            executeQuietly(() -> fail(gen, "Gateway nicht erreichbar: " + rootMessage(error), true));
                        }
                    });
        } catch (DiscordException e) {
            if (e.status() == 401) {
                running = false;
                listener.status("Der Bot-Token ist ungültig", false);
                return;
            }
            fail(gen, e.getMessage(), true);
        } catch (IOException | RuntimeException e) {
            fail(gen, "Discord nicht erreichbar: " + rootMessage(e), true);
        }
    }

    private String gatewayUrl() throws IOException {
        if (gatewayUrl == null) {
            gatewayUrl = get("/gateway/bot").path("url").asText("wss://gateway.discord.gg");
        }
        return gatewayUrl;
    }

    private void executeQuietly(Runnable task) {
        try {
            executor.execute(task);
        } catch (RuntimeException ignored) {
            // stopped
        }
    }

    private void fail(int gen, String reason, boolean retry) {
        if (gen != generation) return;
        ScheduledFuture<?> beat = heartbeat;
        if (beat != null) beat.cancel(false);
        listener.status(reason, false);
        if (!running || !retry) return;
        long delay = Math.min(60, 1L << Math.min(5, attempt++)) + ThreadLocalRandom.current().nextInt(3);
        LOG.info("Discord: {} – neuer Versuch in {} s", reason, delay);
        try {
            executor.schedule(this::connect, delay, TimeUnit.SECONDS);
        } catch (RuntimeException ignored) {
            // stopped
        }
    }

    private void send(int gen, ObjectNode payload) {
        WebSocket ws = socket;
        if (ws == null || gen != generation) return;
        synchronized (this) {
            ws.sendText(Json.write(payload), true).join();
        }
    }

    private void onPayload(int gen, JsonNode payload) {
        if (gen != generation) return;
        int op = payload.path("op").asInt(-1);
        switch (op) {
            case 10 -> { // HELLO
                long interval = payload.path("d").path("heartbeat_interval").asLong(41_250);
                acked = true;
                ScheduledFuture<?> old = heartbeat;
                if (old != null) old.cancel(false);
                heartbeat = executor.scheduleAtFixedRate(() -> beat(gen),
                        (long) (interval * ThreadLocalRandom.current().nextDouble()), interval, TimeUnit.MILLISECONDS);
                if (sessionId != null && sequence != null) {
                    ObjectNode resume = Json.object().put("op", 6);
                    resume.putObject("d").put("token", token).put("session_id", sessionId).put("seq", sequence);
                    send(gen, resume);
                } else {
                    ObjectNode identify = Json.object().put("op", 2);
                    ObjectNode d = identify.putObject("d").put("token", token).put("intents", intents);
                    d.putObject("properties").put("os", "linux").put("browser", "nexonet").put("device", "nexonet");
                    send(gen, identify);
                }
            }
            case 11 -> acked = true;
            case 1 -> beatNow(gen);
            case 7 -> reconnect(gen, "Discord verlangt eine neue Verbindung"); // RECONNECT
            case 9 -> { // INVALID_SESSION
                if (!payload.path("d").asBoolean(false)) {
                    sessionId = null;
                    sequence = null;
                    resumeUrl = null;
                }
                executor.schedule(() -> reconnect(gen, "Sitzung ungültig"), 1 + ThreadLocalRandom.current().nextInt(4),
                        TimeUnit.SECONDS);
            }
            case 0 -> {
                if (payload.hasNonNull("s")) sequence = payload.get("s").asLong();
                String type = payload.path("t").asText();
                JsonNode d = payload.path("d");
                if (type.equals("READY")) {
                    sessionId = d.path("session_id").asText(null);
                    resumeUrl = d.path("resume_gateway_url").asText(null);
                    attempt = 0;
                    String app = d.path("application").path("id").asText(d.path("user").path("id").asText());
                    listener.status("Verbunden", true);
                    ObjectNode p = presence;
                    if (p != null) send(generation, Json.object().put("op", 3).<ObjectNode>set("d", p));
                    listener.ready(app, d.path("user").path("username").asText("Bot"));
                } else if (type.equals("RESUMED")) {
                    attempt = 0;
                    listener.status("Verbunden", true);
                } else {
                    listener.dispatch(type, d);
                }
            }
            default -> {
                // unknown opcode
            }
        }
    }

    private void beat(int gen) {
        if (gen != generation) return;
        if (!acked) {
            reconnect(gen, "Keine Antwort von Discord"); // zombie connection
            return;
        }
        beatNow(gen);
    }

    private void beatNow(int gen) {
        acked = false;
        ObjectNode beat = Json.object().put("op", 1);
        if (sequence == null) beat.putNull("d");
        else beat.put("d", sequence);
        try {
            send(gen, beat);
        } catch (RuntimeException e) {
            reconnect(gen, "Senden fehlgeschlagen");
        }
    }

    private void reconnect(int gen, String reason) {
        if (gen != generation) return;
        WebSocket ws = socket;
        generation++;
        ScheduledFuture<?> beat = heartbeat;
        if (beat != null) beat.cancel(false);
        if (ws != null) {
            try {
                ws.sendClose(4900, "reconnect");
            } catch (RuntimeException ignored) {
                // already gone
            }
        }
        listener.status(reason + " – verbinde neu", false);
        if (running) executor.schedule(this::connect, 1, TimeUnit.SECONDS);
    }

    private void closed(int gen, int code, String reason) {
        if (gen != generation) return;
        switch (code) {
            case 4004 -> {
                running = false;
                fail(gen, "Der Bot-Token ist ungültig", false);
            }
            case 4014 -> {
                // a privileged intent is off in the developer portal: first go on without message content,
                // then also without members
                if (contentIntent) {
                    contentIntent = false;
                    intents = intents & ~INTENT_MESSAGE_CONTENT;
                    sessionId = null;
                    sequence = null;
                    resumeUrl = null;
                    fail(gen, "„Message Content Intent“ ist im Developer Portal aus – Auto-Mod, Auto-Antworten und Zählen gehen nicht", true);
                    return;
                }
                membersIntent = false;
                intents = intents & ~INTENT_GUILD_MEMBERS;
                sessionId = null;
                sequence = null;
                resumeUrl = null;
                fail(gen, "„Server Members Intent“ ist im Developer Portal aus – Rollen werden regelmäßig abgefragt", true);
            }
            case 4010, 4011, 4012, 4013 -> {
                running = false;
                fail(gen, "Discord lehnt die Verbindung ab (" + code + ")", false);
            }
            case 4007, 4009 -> {
                sessionId = null;
                sequence = null;
                resumeUrl = null;
                fail(gen, "Sitzung abgelaufen", true);
            }
            default -> fail(gen, "Verbindung getrennt (" + code
                    + (reason == null || reason.isBlank() ? "" : ", " + reason) + ")", true);
        }
    }

    private static String rootMessage(Throwable error) {
        Throwable t = error;
        while (t.getCause() != null) t = t.getCause();
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    private final class SocketListener implements WebSocket.Listener {
        private final int gen;
        private final StringBuilder buffer = new StringBuilder();

        SocketListener(int gen) {
            this.gen = gen;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            socket = webSocket;
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String text = buffer.toString();
                buffer.setLength(0);
                try {
                    JsonNode payload = Json.tree(text);
                    executeQuietly(() -> {
                        try {
                            onPayload(gen, payload);
                        } catch (RuntimeException e) {
                            LOG.warn("Discord-Ereignis nicht verarbeitet: {}", e.getMessage(), e);
                        }
                    });
                } catch (RuntimeException e) {
                    LOG.debug("Unlesbare Nachricht vom Discord-Gateway");
                }
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            executeQuietly(() -> closed(gen, statusCode, reason));
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            executeQuietly(() -> fail(gen, "Verbindungsfehler: " + rootMessage(error), true));
        }
    }
}
