package de.jadenk.nexonet.api;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Client for the NexoNet HTTP API – start, stop and query servers from a plugin or any Java program.
 *
 * <pre>{@code
 * NexoNetApi api = NexoNetApi.builder()
 *         .url("https://panel.example.de")
 *         .token("nxt_...")
 *         .build();
 *
 * String name = api.startService("BedWars");          // e.g. "BedWars-3"
 * api.awaitRunning(name, Duration.ofMinutes(2));
 * api.sendPlayer(player.getUniqueId(), name);
 * }</pre>
 *
 * <p>Every method blocks until NexoNet answers. On a Minecraft server never call them on the main
 * thread: use {@link #async(Supplier)} or the scheduler of your platform. Failures throw
 * {@link NexoNetException}.
 *
 * <p>The API token has the rights of the panel account it belongs to. Give a plugin its own account
 * with only what it needs, e.g. {@code services.view} and {@code services.power@BedWars}.
 */
public final class NexoNetApi implements AutoCloseable {

    /** Environment variable with the panel address, e.g. {@code https://panel.example.de}. */
    public static final String ENV_URL = "NEXONET_API_URL";
    /** Environment variable with the API token ({@code nxt_...}). */
    public static final String ENV_TOKEN = "NEXONET_API_TOKEN";

    private static final Gson GSON = new Gson();

    private final URI base;
    private final String token;
    private final Duration timeout;
    private final HttpClient http;
    private final ExecutorService executor;

    private NexoNetApi(Builder builder) {
        String url = Objects.requireNonNull(builder.url, "url").trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.endsWith("/api")) {
            url = url.substring(0, url.length() - 4);
        }
        this.base = URI.create(url + "/");
        this.token = Objects.requireNonNull(builder.token, "token").trim();
        if (!token.startsWith("nxt_")) {
            throw new IllegalArgumentException("Ein NexoNet-API-Token beginnt mit nxt_ (Panel → Konto → API-Tokens)");
        }
        this.timeout = builder.timeout;
        this.http = HttpClient.newBuilder().connectTimeout(builder.timeout).followRedirects(HttpClient.Redirect.NORMAL).build();
        this.executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "nexonet-api");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Starts a configuration: {@code NexoNetApi.builder().url(...).token(...).build()}. */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Reads address and token from {@value #ENV_URL} and {@value #ENV_TOKEN}. Set them on a task under
     * <i>Java &amp; Start → Umgebungsvariablen</i>, and every server of that task can use the API without a config file.
     *
     * @throws IllegalStateException if one of the variables is missing
     */
    public static NexoNetApi fromEnvironment() {
        String url = System.getenv(ENV_URL);
        String token = System.getenv(ENV_TOKEN);
        if (url == null || url.isBlank() || token == null || token.isBlank()) {
            throw new IllegalStateException(ENV_URL + " und " + ENV_TOKEN + " müssen gesetzt sein");
        }
        return builder().url(url).token(token).build();
    }

    /** Name of the service this code runs in (e.g. {@code BedWars-3}), if NexoNet started it. */
    public static Optional<String> currentService() {
        return Optional.ofNullable(System.getenv("NEXONET_SERVICE")).filter(s -> !s.isBlank());
    }

    /** Task of the service this code runs in (e.g. {@code BedWars}), if NexoNet started it. */
    public static Optional<String> currentTask() {
        return Optional.ofNullable(System.getenv("NEXONET_TASK")).filter(s -> !s.isBlank());
    }

    /* ---------------------------------------------------------------- services */

    /** All services the token may see. */
    public List<Service> services() {
        List<Service> result = new ArrayList<>();
        for (JsonElement element : get("api/services").getAsJsonArray()) {
            result.add(service(element.getAsJsonObject()));
        }
        return result;
    }

    /** Services of one task, e.g. all {@code BedWars} rounds. */
    public List<Service> services(String task) {
        return services().stream().filter(s -> s.task().equalsIgnoreCase(task)).toList();
    }

    /** One service by name, or empty if it does not exist (anymore). */
    public Optional<Service> service(String name) {
        try {
            return Optional.of(service(get("api/services/" + path(name)).getAsJsonObject()));
        } catch (NexoNetException e) {
            if (e.notFound()) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /**
     * Starts a new service of a task and returns its name right away; it is still preparing then.
     * Use {@link #awaitRunning(String, Duration)} to wait until players can join.
     */
    public String startService(String task) {
        return startServices(task, 1).get(0);
    }

    /** Starts {@code count} new services (1–20) of a task and returns their names. */
    public List<String> startServices(String task, int count) {
        if (count < 1 || count > 20) {
            throw new IllegalArgumentException("count muss zwischen 1 und 20 liegen");
        }
        JsonObject body = new JsonObject();
        body.addProperty("task", task);
        body.addProperty("count", count);
        List<String> names = new ArrayList<>();
        post("api/services", body).getAsJsonObject().getAsJsonArray("started").forEach(e -> names.add(e.getAsString()));
        return names;
    }

    /** Stops a service. A dynamic service is deleted after stopping; a static one keeps its files. */
    public void stopService(String name) {
        post("api/services/" + path(name) + "/stop", new JsonObject());
    }

    public void restartService(String name) {
        post("api/services/" + path(name) + "/restart", new JsonObject());
    }

    /** Ends the process immediately, without saving worlds. */
    public void killService(String name) {
        post("api/services/" + path(name) + "/kill", new JsonObject());
    }

    /** Runs a console command on a service, e.g. {@code command("BedWars-3", "say Runde startet")}. */
    public void command(String service, String line) {
        JsonObject body = new JsonObject();
        body.addProperty("line", line);
        post("api/services/" + path(service) + "/command", body);
    }

    /** The last {@code lines} console lines of a service. */
    public List<String> console(String service, int lines) {
        List<String> result = new ArrayList<>();
        get("api/services/" + path(service) + "/console?lines=" + Math.max(1, lines)).getAsJsonArray()
                .forEach(e -> result.add(e.getAsString()));
        return result;
    }

    /** Deletes the saved files of a stopped static service (its world, configs, ...). */
    public void deleteStaticService(String task, String service) {
        request("DELETE", "api/tasks/" + path(task) + "/static/" + path(service), null);
    }

    /**
     * Waits until a service is running.
     *
     * @throws NexoNetException if it stops or crashes, or the time runs out
     */
    public Service awaitRunning(String name, Duration timeout) {
        return awaitState(name, ServiceState.RUNNING, timeout);
    }

    /**
     * Waits until a service reaches {@code state} (checks every second).
     *
     * @throws NexoNetException if it ends up stopped or crashed instead, or the time runs out
     */
    public Service awaitState(String name, ServiceState state, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (true) {
            Optional<Service> service = service(name);
            if (service.isPresent() && service.get().state() == state) {
                return service.get();
            }
            boolean gone = service.isEmpty() || !service.get().state().alive();
            if (gone && state.alive()) {
                String why = service.map(Service::message).filter(m -> m != null && !m.isBlank()).orElse("");
                throw new NexoNetException(name + " läuft nicht mehr" + (why.isEmpty() ? "" : ": " + why), 0, null);
            }
            if (service.isEmpty() && !state.alive()) {
                // A dynamic service disappears right after stopping.
                return new Service(name, "", "", ServiceState.STOPPED, "", "", 0, false, false, 0, 0, List.of(), null);
            }
            if (System.nanoTime() > deadline) {
                throw new NexoNetException(name + " hat " + state + " nicht in " + timeout.toSeconds() + " s erreicht");
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new NexoNetException("Warten auf " + name + " unterbrochen", 0, e);
            }
        }
    }

    /* ---------------------------------------------------------------- tasks */

    public List<Task> tasks() {
        List<Task> result = new ArrayList<>();
        for (JsonElement element : get("api/tasks").getAsJsonArray()) {
            result.add(task(element.getAsJsonObject()));
        }
        return result;
    }

    public Optional<Task> task(String name) {
        try {
            return Optional.of(task(get("api/tasks/" + path(name)).getAsJsonObject()));
        } catch (NexoNetException e) {
            if (e.notFound()) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /** Switches maintenance of a task on or off. */
    public void setMaintenance(String task, boolean maintenance) {
        JsonObject body = new JsonObject();
        body.addProperty("enabled", maintenance);
        post("api/tasks/" + path(task) + "/maintenance", body);
    }

    /** Enables or disables a task; a disabled task gets no new services. */
    public void setEnabled(String task, boolean enabled) {
        JsonObject body = new JsonObject();
        body.addProperty("enabled", enabled);
        post("api/tasks/" + path(task) + "/enabled", body);
    }

    /* ---------------------------------------------------------------- players */

    /** Everyone online in the network. */
    public List<Player> players() {
        List<Player> result = new ArrayList<>();
        for (JsonElement element : get("api/players").getAsJsonArray()) {
            JsonObject o = element.getAsJsonObject();
            result.add(new Player(UUID.fromString(string(o, "uuid")), string(o, "name"), string(o, "server"), string(o, "proxy")));
        }
        return result;
    }

    /** An online player by name (ignoring case). */
    public Optional<Player> player(String name) {
        return players().stream().filter(p -> p.name().equalsIgnoreCase(name)).findFirst();
    }

    public Optional<Player> player(UUID uuid) {
        return players().stream().filter(p -> p.uuid().equals(uuid)).findFirst();
    }

    /** Sends a player to another server, e.g. into a freshly started BedWars round. */
    public void sendPlayer(UUID player, String service) {
        JsonObject body = new JsonObject();
        body.addProperty("target", service);
        post("api/players/" + player + "/send", body);
    }

    public void kickPlayer(UUID player, String reason) {
        JsonObject body = new JsonObject();
        body.addProperty("reason", reason == null ? "" : reason);
        post("api/players/" + player + "/kick", body);
    }

    /** Sends a chat message to everyone in the network (MiniMessage, at most 256 characters). */
    public void broadcast(String miniMessage) {
        JsonObject body = new JsonObject();
        body.addProperty("message", miniMessage);
        post("api/network/broadcast", body);
    }

    /* ---------------------------------------------------------------- async */

    /**
     * Runs a call off the current thread, e.g.
     * {@code api.async(() -> api.startService("BedWars")).thenAccept(name -> ...)}.
     * The callback runs on a NexoNet thread – switch back to the main thread before touching the world.
     */
    public <T> CompletableFuture<T> async(Supplier<T> call) {
        return CompletableFuture.supplyAsync(call, executor);
    }

    /** Like {@link #async(Supplier)} for calls without a result. */
    public CompletableFuture<Void> async(Runnable call) {
        return CompletableFuture.runAsync(call, executor);
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }

    /* ---------------------------------------------------------------- http */

    private JsonElement get(String path) {
        return request("GET", path, null);
    }

    private JsonElement post(String path, JsonObject body) {
        return request("POST", path, body);
    }

    private JsonElement request(String method, String path, JsonObject body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path))
                .timeout(timeout)
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .header("User-Agent", "nexonet-api");
        if (body != null) {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(GSON.toJson(body), StandardCharsets.UTF_8));
        } else {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new NexoNetException("NexoNet unter " + base + " nicht erreichbar: " + e.getMessage(), 0, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NexoNetException("Anfrage an NexoNet unterbrochen", 0, e);
        }
        String text = response.body() == null ? "" : response.body();
        JsonElement json;
        try {
            json = text.isBlank() ? new JsonObject() : JsonParser.parseString(text);
        } catch (RuntimeException e) {
            throw new NexoNetException("Keine gültige Antwort von NexoNet (HTTP " + response.statusCode() + ")",
                    response.statusCode(), e);
        }
        if (response.statusCode() >= 400) {
            String error = json.isJsonObject() && json.getAsJsonObject().has("error")
                    ? json.getAsJsonObject().get("error").getAsString()
                    : "HTTP " + response.statusCode();
            throw new NexoNetException(error, response.statusCode(), null);
        }
        return json;
    }

    private static String path(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /* ---------------------------------------------------------------- json */

    static Service service(JsonObject o) {
        List<Player> players = new ArrayList<>();
        if (o.has("players") && o.get("players").isJsonArray()) {
            for (JsonElement element : o.getAsJsonArray("players")) {
                JsonObject p = element.getAsJsonObject();
                players.add(new Player(UUID.fromString(string(p, "uuid")), string(p, "name"), string(p, "server"), null));
            }
        }
        String environment = string(o, "environment");
        boolean proxy = o.has("proxy") ? bool(o, "proxy")
                : environment != null && List.of("VELOCITY", "BUNGEECORD", "WATERFALL").contains(environment.toUpperCase(Locale.ROOT));
        return new Service(string(o, "name"), string(o, "task"), string(o, "node"), ServiceState.parse(string(o, "state")),
                environment, string(o, "host"), integer(o, "port"), proxy, bool(o, "staticService"),
                integer(o, "onlinePlayers"), integer(o, "maxPlayers"), List.copyOf(players), string(o, "message"));
    }

    static Task task(JsonObject o) {
        return new Task(string(o, "name"), string(o, "environment"), string(o, "version"), integer(o, "memoryMb"),
                integer(o, "minOnline"), integer(o, "maxOnline"), integer(o, "maxPlayers"), bool(o, "staticServices"),
                bool(o, "enabled"), bool(o, "maintenance"), bool(o, "fallback"));
    }

    private static String string(JsonObject o, String key) {
        JsonElement value = o.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    private static int integer(JsonObject o, String key) {
        JsonElement value = o.get(key);
        return value == null || value.isJsonNull() ? 0 : value.getAsInt();
    }

    private static boolean bool(JsonObject o, String key) {
        JsonElement value = o.get(key);
        return value != null && !value.isJsonNull() && value.getAsBoolean();
    }

    /** Settings for {@link NexoNetApi}. */
    public static final class Builder {

        private String url;
        private String token;
        private Duration timeout = Duration.ofSeconds(15);

        private Builder() {
        }

        /** Address of the panel, e.g. {@code https://panel.example.de} or {@code http://127.0.0.1:8080}. */
        public Builder url(String url) {
            this.url = url;
            return this;
        }

        /** API token from <i>Panel → Konto → API-Tokens</i>. */
        public Builder token(String token) {
            this.token = token;
            return this;
        }

        /** How long one request may take (default 15 seconds). */
        public Builder timeout(Duration timeout) {
            this.timeout = Objects.requireNonNull(timeout, "timeout");
            return this;
        }

        public NexoNetApi build() {
            return new NexoNetApi(this);
        }
    }
}
