package de.jadenk.nexonet.api.spi;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.jadenk.nexonet.api.Database;
import de.jadenk.nexonet.api.NexoNetApi;
import de.jadenk.nexonet.api.NexoNetException;
import de.jadenk.nexonet.api.Player;
import de.jadenk.nexonet.api.Punishment;
import de.jadenk.nexonet.api.Service;
import de.jadenk.nexonet.api.ServiceRequest;
import de.jadenk.nexonet.api.ServiceState;
import de.jadenk.nexonet.api.Subscription;
import de.jadenk.nexonet.api.Task;
import de.jadenk.nexonet.api.TaskRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The one implementation of {@link NexoNetApi}; the transport decides bridge or HTTP. Not for plugins. */
public final class DefaultNexoNetApi implements NexoNetApi {

    private static final Gson GSON = new Gson();

    private final Transport transport;
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "nexonet-api");
        thread.setDaemon(true);
        return thread;
    });

    private final List<Consumer<Service>> starts = new CopyOnWriteArrayList<>();
    private final List<Consumer<Service>> stops = new CopyOnWriteArrayList<>();
    private final List<Consumer<Service>> updates = new CopyOnWriteArrayList<>();
    private final List<Consumer<Player>> joins = new CopyOnWriteArrayList<>();
    private final List<Consumer<Player>> quits = new CopyOnWriteArrayList<>();
    private final List<Consumer<Player>> switches = new CopyOnWriteArrayList<>();
    private volatile boolean subscribed;
    private Map<String, Service> lastServices;
    private Map<UUID, Player> lastPlayers;

    public DefaultNexoNetApi(Transport transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    @Override
    public boolean bridged() {
        return transport.bridged();
    }

    private JsonElement call(String op, Object... pairs) {
        JsonObject args = new JsonObject();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            Object value = pairs[i + 1];
            if (value != null) {
                args.add((String) pairs[i], value instanceof JsonElement e ? e : GSON.toJsonTree(value));
            }
        }
        return transport.call(op, args);
    }

    /* ---------------------------------------------------------------- services */

    @Override
    public List<Service> services() {
        List<Service> result = new ArrayList<>();
        for (JsonElement element : call("services").getAsJsonArray()) {
            result.add(service(element.getAsJsonObject()));
        }
        return result;
    }

    @Override
    public List<Service> services(String task) {
        return services().stream().filter(s -> s.task().equalsIgnoreCase(task)).toList();
    }

    @Override
    public Optional<Service> service(String name) {
        try {
            return Optional.of(service(call("service", "name", name).getAsJsonObject()));
        } catch (NexoNetException e) {
            if (e.notFound()) {
                return Optional.empty();
            }
            throw e;
        }
    }

    @Override
    public Service self() {
        return service(call("self").getAsJsonObject());
    }

    @Override
    public String startService(String task) {
        return startServices(task, 1).get(0);
    }

    @Override
    public List<String> startServices(String task, int count) {
        return started(call("start", "task", task, "count", checkCount(count)));
    }

    @Override
    public String startService(ServiceRequest request) {
        return startServices(request, 1).get(0);
    }

    @Override
    public List<String> startServices(ServiceRequest request, int count) {
        JsonObject overrides = new JsonObject();
        overrides.add("templates", GSON.toJsonTree(request.templates()));
        overrides.add("env", GSON.toJsonTree(request.env()));
        overrides.add("properties", GSON.toJsonTree(request.properties()));
        if (request.memoryMb() != null) {
            overrides.addProperty("memoryMb", request.memoryMb());
        }
        if (request.maxPlayers() != null) {
            overrides.addProperty("maxPlayers", request.maxPlayers());
        }
        return started(call("start", "task", request.task(), "count", checkCount(count), "overrides", overrides));
    }

    private static int checkCount(int count) {
        if (count < 1 || count > 20) {
            throw new IllegalArgumentException("count muss zwischen 1 und 20 liegen");
        }
        return count;
    }

    private static List<String> started(JsonElement result) {
        List<String> names = new ArrayList<>();
        result.getAsJsonObject().getAsJsonArray("started").forEach(e -> names.add(e.getAsString()));
        return names;
    }

    @Override
    public void startStaticService(String name) {
        call("startStatic", "name", name);
    }

    @Override
    public void stopService(String name) {
        call("stop", "name", name);
    }

    @Override
    public void restartService(String name) {
        call("restart", "name", name);
    }

    @Override
    public void killService(String name) {
        call("kill", "name", name);
    }

    @Override
    public void command(String service, String line) {
        call("command", "name", service, "line", line);
    }

    @Override
    public List<String> console(String service, int lines) {
        List<String> result = new ArrayList<>();
        call("console", "name", service, "lines", Math.max(1, lines)).getAsJsonArray().forEach(e -> result.add(e.getAsString()));
        return result;
    }

    @Override
    public void deleteStaticService(String task, String service) {
        call("deleteStatic", "task", task, "name", service);
    }

    @Override
    public Service awaitRunning(String name, Duration timeout) {
        return awaitState(name, ServiceState.RUNNING, timeout);
    }

    @Override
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
                throw new NexoNetException(name + " läuft nicht mehr" + (why.isEmpty() ? "" : ": " + why));
            }
            if (service.isEmpty() && !state.alive()) {
                // A dynamic service disappears right after stopping.
                return new Service(name, "", "", ServiceState.STOPPED, "", "", 0, false, false, 0, 0, List.of(), Map.of(), null, 0);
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

    @Override
    public void setProperty(String key, String value) {
        call("property", "key", key, "value", Objects.requireNonNull(value, "value – removeProperty zum Entfernen"));
    }

    @Override
    public void removeProperty(String key) {
        call("property", "key", key);
    }

    /* ---------------------------------------------------------------- tasks */

    @Override
    public List<Task> tasks() {
        List<Task> result = new ArrayList<>();
        for (JsonElement element : call("tasks").getAsJsonArray()) {
            result.add(task(element.getAsJsonObject()));
        }
        return result;
    }

    @Override
    public Optional<Task> task(String name) {
        try {
            return Optional.of(task(call("task", "name", name).getAsJsonObject()));
        } catch (NexoNetException e) {
            if (e.notFound()) {
                return Optional.empty();
            }
            throw e;
        }
    }

    @Override
    public Task createTask(TaskRequest request) {
        return task(call("createTask", "task", GSON.toJsonTree(request.fields())).getAsJsonObject());
    }

    @Override
    public Task updateTask(String name, TaskRequest changes) {
        return task(call("updateTask", "name", name, "task", GSON.toJsonTree(changes.fields())).getAsJsonObject());
    }

    @Override
    public void deleteTask(String name) {
        call("deleteTask", "name", name);
    }

    @Override
    public void setMaintenance(String task, boolean maintenance) {
        call("maintenance", "name", task, "value", maintenance);
    }

    @Override
    public void setEnabled(String task, boolean enabled) {
        call("enabled", "name", task, "value", enabled);
    }

    /* ---------------------------------------------------------------- players */

    @Override
    public List<Player> players() {
        List<Player> result = new ArrayList<>();
        for (JsonElement element : call("players").getAsJsonArray()) {
            JsonObject o = element.getAsJsonObject();
            result.add(new Player(UUID.fromString(string(o, "uuid")), string(o, "name"), string(o, "server"), string(o, "proxy")));
        }
        return result;
    }

    @Override
    public Optional<Player> player(String name) {
        return players().stream().filter(p -> p.name().equalsIgnoreCase(name)).findFirst();
    }

    @Override
    public Optional<Player> player(UUID uuid) {
        return players().stream().filter(p -> p.uuid().equals(uuid)).findFirst();
    }

    @Override
    public void sendPlayer(UUID player, String service) {
        call("send", "uuid", player.toString(), "target", service);
    }

    @Override
    public void kickPlayer(UUID player, String reason) {
        call("kick", "uuid", player.toString(), "reason", reason == null ? "" : reason);
    }

    @Override
    public void broadcast(String miniMessage) {
        call("broadcast", "message", miniMessage);
    }

    /* ---------------------------------------------------------------- bans and mutes */

    @Override
    public Punishment ban(UUID player, String name, String reason, Duration duration) {
        return punish("ban", player, name, reason, duration);
    }

    @Override
    public Punishment mute(UUID player, String name, String reason, Duration duration) {
        return punish("mute", player, name, reason, duration);
    }

    private Punishment punish(String kind, UUID player, String name, String reason, Duration duration) {
        long seconds = duration == null ? 0 : Math.max(1, duration.toSeconds());
        return punishment(call("punish", "kind", kind, "uuid", player.toString(), "name", name, "reason", reason,
                "duration", seconds).getAsJsonObject());
    }

    @Override
    public boolean unban(UUID player) {
        return call("unpunish", "kind", "ban", "uuid", player.toString()).getAsJsonObject().get("lifted").getAsBoolean();
    }

    @Override
    public boolean unmute(UUID player) {
        return call("unpunish", "kind", "mute", "uuid", player.toString()).getAsJsonObject().get("lifted").getAsBoolean();
    }

    @Override
    public List<Punishment> punishments(UUID player) {
        List<Punishment> result = new ArrayList<>();
        call("punishments", "uuid", player.toString()).getAsJsonArray().forEach(e -> result.add(punishment(e.getAsJsonObject())));
        return result;
    }

    @Override
    public List<Punishment> activePunishments() {
        List<Punishment> result = new ArrayList<>();
        call("punishments").getAsJsonArray().forEach(e -> result.add(punishment(e.getAsJsonObject())));
        return result;
    }

    @Override
    public Optional<Database> database() {
        JsonElement result = call("database");
        if (result == null || !result.isJsonObject()) {
            return Optional.empty();
        }
        JsonObject o = result.getAsJsonObject();
        return Optional.of(new Database(string(o, "type"), string(o, "host"), integer(o, "port"), string(o, "database"),
                string(o, "user"), string(o, "password"), string(o, "url")));
    }

    /* ---------------------------------------------------------------- events */

    @Override
    public Subscription onServiceStart(Consumer<Service> listener) {
        return listen(starts, listener);
    }

    @Override
    public Subscription onServiceStop(Consumer<Service> listener) {
        return listen(stops, listener);
    }

    @Override
    public Subscription onServiceUpdate(Consumer<Service> listener) {
        return listen(updates, listener);
    }

    @Override
    public Subscription onPlayerJoin(Consumer<Player> listener) {
        return listen(joins, listener);
    }

    @Override
    public Subscription onPlayerQuit(Consumer<Player> listener) {
        return listen(quits, listener);
    }

    @Override
    public Subscription onPlayerSwitch(Consumer<Player> listener) {
        return listen(switches, listener);
    }

    private <T> Subscription listen(List<Consumer<T>> list, Consumer<T> listener) {
        list.add(Objects.requireNonNull(listener, "listener"));
        synchronized (this) {
            if (!subscribed) {
                subscribed = true;
                transport.subscribe(this::onServices);
            }
        }
        return () -> list.remove(listener);
    }

    /** Compares the new service list with the last one and fires the matching events. */
    synchronized void onServices(JsonArray list) {
        Map<String, Service> now = new LinkedHashMap<>();
        for (JsonElement element : list) {
            Service service = service(element.getAsJsonObject());
            now.put(service.name().toLowerCase(Locale.ROOT), service);
        }
        Map<UUID, Player> players = new HashMap<>();
        for (Service service : now.values()) {
            if (service.proxy()) {
                for (Player p : service.players()) {
                    players.put(p.uuid(), new Player(p.uuid(), p.name(), p.server(), service.name()));
                }
            }
        }
        Map<String, Service> before = lastServices;
        Map<UUID, Player> playersBefore = lastPlayers;
        lastServices = now;
        lastPlayers = players;
        if (before == null) {
            return; // first snapshot: nothing happened yet, it is just the starting point
        }
        for (Map.Entry<String, Service> entry : now.entrySet()) {
            Service old = before.get(entry.getKey());
            Service current = entry.getValue();
            if (old == null || !old.equals(current)) {
                fire(updates, current);
            }
            // A start counts by its start time, so a service that is stopped right away still reports it.
            boolean started = current.startedAt() > 0 && (old == null || old.startedAt() != current.startedAt());
            if (started || (current.running() && old != null && !old.running())) {
                fire(starts, current);
            }
            if (!current.state().alive() && old != null && old.state().alive()) {
                fire(stops, current);
            }
        }
        for (Map.Entry<String, Service> entry : before.entrySet()) {
            if (!now.containsKey(entry.getKey()) && entry.getValue().state().alive()) {
                Service gone = entry.getValue();
                fire(stops, new Service(gone.name(), gone.task(), gone.node(), ServiceState.STOPPED, gone.environment(), gone.host(),
                        gone.port(), gone.proxy(), gone.staticService(), 0, gone.maxPlayers(), List.of(), gone.properties(), null,
                        gone.startedAt()));
            }
        }
        for (Player player : players.values()) {
            Player old = playersBefore.get(player.uuid());
            if (old == null) {
                fire(joins, player);
            } else if (player.server() != null && !player.server().equals(old.server())) {
                fire(switches, player);
            }
        }
        for (Player old : playersBefore.values()) {
            if (!players.containsKey(old.uuid())) {
                fire(quits, old);
            }
        }
    }

    private <T> void fire(List<Consumer<T>> listeners, T value) {
        for (Consumer<T> listener : listeners) {
            try {
                listener.accept(value);
            } catch (RuntimeException e) {
                System.err.println("[NexoNet-API] Fehler in einem Event-Listener: " + e);
            }
        }
    }

    /* ---------------------------------------------------------------- async */

    @Override
    public <T> CompletableFuture<T> async(Supplier<T> call) {
        return CompletableFuture.supplyAsync(call, executor);
    }

    @Override
    public CompletableFuture<Void> async(Runnable call) {
        return CompletableFuture.runAsync(call, executor);
    }

    @Override
    public void close() {
        executor.shutdownNow();
        transport.close();
    }

    /* ---------------------------------------------------------------- json */

    public static Service service(JsonObject o) {
        List<Player> players = new ArrayList<>();
        if (o.has("players") && o.get("players").isJsonArray()) {
            for (JsonElement element : o.getAsJsonArray("players")) {
                JsonObject p = element.getAsJsonObject();
                players.add(new Player(UUID.fromString(string(p, "uuid")), string(p, "name"), string(p, "server"), null));
            }
        }
        Map<String, String> properties = new LinkedHashMap<>();
        if (o.has("properties") && o.get("properties").isJsonObject()) {
            o.getAsJsonObject("properties").entrySet().forEach(e -> properties.put(e.getKey(), e.getValue().getAsString()));
        }
        String environment = string(o, "environment");
        boolean proxy = o.has("proxy") ? bool(o, "proxy")
                : environment != null && List.of("VELOCITY", "BUNGEECORD", "WATERFALL").contains(environment.toUpperCase(Locale.ROOT));
        return new Service(string(o, "name"), string(o, "task"), string(o, "node"), ServiceState.parse(string(o, "state")),
                environment, string(o, "host"), integer(o, "port"), proxy, bool(o, "staticService"),
                integer(o, "onlinePlayers"), integer(o, "maxPlayers"), List.copyOf(players), Map.copyOf(properties),
                string(o, "message"), o.has("startedAt") && !o.get("startedAt").isJsonNull() ? o.get("startedAt").getAsLong() : 0);
    }

    public static Task task(JsonObject o) {
        List<String> templates = new ArrayList<>();
        if (o.has("templates") && o.get("templates").isJsonArray()) {
            o.getAsJsonArray("templates").forEach(e -> templates.add(e.getAsString()));
        }
        return new Task(string(o, "name"), string(o, "environment"), string(o, "version"), integer(o, "memoryMb"),
                integer(o, "minOnline"), integer(o, "maxOnline"), integer(o, "maxPlayers"), bool(o, "staticServices"),
                bool(o, "enabled"), bool(o, "maintenance"), bool(o, "fallback"), List.copyOf(templates));
    }

    static Punishment punishment(JsonObject o) {
        return new Punishment(o.get("id").getAsLong(), string(o, "kind"), UUID.fromString(string(o, "uuid")), string(o, "name"),
                string(o, "reason"), o.get("createdAt").getAsLong(), longOrNull(o, "expiresAt"), string(o, "createdBy"),
                longOrNull(o, "revokedAt"));
    }

    static String string(JsonObject o, String key) {
        JsonElement value = o.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    private static Long longOrNull(JsonObject o, String key) {
        JsonElement value = o.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsLong();
    }

    private static int integer(JsonObject o, String key) {
        JsonElement value = o.get(key);
        return value == null || value.isJsonNull() ? 0 : value.getAsInt();
    }

    private static boolean bool(JsonObject o, String key) {
        JsonElement value = o.get(key);
        return value != null && !value.isJsonNull() && value.getAsBoolean();
    }
}
