package de.jadenk.nexonet.api;

import de.jadenk.nexonet.api.spi.DefaultNexoNetApi;
import de.jadenk.nexonet.api.spi.HttpTransport;
import de.jadenk.nexonet.api.spi.NexoNetProvider;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The NexoNet API for plugins and other Java programs.
 *
 * <p><b>In a plugin on a NexoNet server or proxy</b> – nothing to configure:
 *
 * <pre>{@code
 * NexoNetApi api = NexoNetApi.get();   // talks to NexoNet through the bridge of this server
 * api.async(() -> api.startService("BedWars")).thenAccept(name -> ...);
 * }</pre>
 *
 * Add the library as {@code compileOnly} and declare a dependency on the bridge
 * ({@code depend: [NexoNetBridge]} in plugin.yml / bungee.yml, {@code @Dependency(id = "nexonet-bridge")} on
 * Velocity) – the bridge brings the API classes along.
 *
 * <p><b>Outside the network</b> (a bot, a website backend): {@code NexoNetApi.builder().url(...).token(...).build()}.
 *
 * <p>Reading works everywhere. What a plugin may change is set per task in the panel (task → "Plugin-API");
 * without a grant a call fails with {@link NexoNetException#forbidden()}.
 *
 * <p>Every method waits for NexoNet. On a Minecraft server never call them on the main thread – use
 * {@link #async(Supplier)}; through the bridge a call on the main thread is refused.
 */
public interface NexoNetApi extends AutoCloseable {

    /** Environment variable with the panel address, e.g. {@code https://panel.example.de}. */
    String ENV_URL = "NEXONET_API_URL";
    /** Environment variable with the API token ({@code nxt_...}). */
    String ENV_TOKEN = "NEXONET_API_TOKEN";

    /**
     * The API of the NexoNet server or proxy this plugin runs on.
     *
     * @throws IllegalStateException if this is not a NexoNet server, or the plugin does not depend on the bridge
     */
    static NexoNetApi get() {
        NexoNetApi api = NexoNetProvider.get();
        if (api == null) {
            throw new IllegalStateException("Die NexoNet-Bridge ist nicht geladen. Läuft das Plugin auf einem NexoNet-Server? "
                    + "nexonet-api als compileOnly einbinden (nicht mit ins Jar packen) und depend: [NexoNetBridge] in die "
                    + "plugin.yml schreiben – auf Velocity @Dependency(id = \"nexonet-bridge\").");
        }
        return api;
    }

    /** Whether {@link #get()} works here – i.e. this runs on a NexoNet server with the bridge. */
    static boolean available() {
        return NexoNetProvider.get() != null;
    }

    /** Connects over HTTP with a panel address and API token – for programs outside the network. */
    static Builder builder() {
        return new Builder();
    }

    /**
     * Reads address and token from {@value #ENV_URL} and {@value #ENV_TOKEN}.
     *
     * @throws IllegalStateException if one of the variables is missing
     */
    static NexoNetApi fromEnvironment() {
        String url = System.getenv(ENV_URL);
        String token = System.getenv(ENV_TOKEN);
        if (url == null || url.isBlank() || token == null || token.isBlank()) {
            throw new IllegalStateException(ENV_URL + " und " + ENV_TOKEN + " müssen gesetzt sein");
        }
        return builder().url(url).token(token).build();
    }

    /** Name of the service this code runs in (e.g. {@code BedWars-3}), if NexoNet started it. */
    static Optional<String> currentService() {
        return Optional.ofNullable(System.getenv("NEXONET_SERVICE")).filter(s -> !s.isBlank());
    }

    /** Task of the service this code runs in (e.g. {@code BedWars}), if NexoNet started it. */
    static Optional<String> currentTask() {
        return Optional.ofNullable(System.getenv("NEXONET_TASK")).filter(s -> !s.isBlank());
    }

    /** Whether this API talks through the bridge (true) or over HTTP with a token (false). */
    boolean bridged();

    /* ---------------------------------------------------------------- services */

    /** All services, including stopped static ones. */
    List<Service> services();

    /** Services of one task, e.g. all {@code BedWars} rounds. */
    List<Service> services(String task);

    /** One service by name, or empty if it does not exist (anymore). */
    Optional<Service> service(String name);

    /**
     * The service this code runs in.
     *
     * @throws NexoNetException outside a NexoNet service
     */
    Service self();

    /** Starts a new service of a task and returns its name right away; it is still preparing then. */
    String startService(String task);

    /** Starts {@code count} new services (1–20) of a task and returns their names. */
    List<String> startServices(String task, int count);

    /** Starts a new service with its own settings (templates, environment, properties …). Dynamic tasks only. */
    String startService(ServiceRequest request);

    /** Starts {@code count} services with the same settings. */
    List<String> startServices(ServiceRequest request, int count);

    /** Starts a stopped static service again (e.g. {@code CityBuild-1}). */
    void startStaticService(String name);

    /** Stops a service. A dynamic service is deleted after stopping; a static one keeps its files. */
    void stopService(String name);

    void restartService(String name);

    /** Ends the process immediately, without saving worlds. */
    void killService(String name);

    /** Runs a console command on a service, e.g. {@code command("BedWars-3", "say Runde startet")}. */
    void command(String service, String line);

    /** The last {@code lines} console lines of a service. */
    List<String> console(String service, int lines);

    /** Deletes the saved files of a stopped static service (its world, configs, ...). */
    void deleteStaticService(String task, String service);

    /**
     * Waits until a service is running.
     *
     * @throws NexoNetException if it stops or crashes, or the time runs out
     */
    Service awaitRunning(String name, Duration timeout);

    /** Waits until a service reaches {@code state} (checks every second). */
    Service awaitState(String name, ServiceState state, Duration timeout);

    /**
     * Sets a property of the service this code runs in – e.g. {@code setProperty("state", "WAITING")}. Every plugin
     * sees it in {@link Service#properties()} at once. Up to 32 properties, values up to 256 characters.
     */
    void setProperty(String key, String value);

    /** Removes a property of the service this code runs in. */
    void removeProperty(String key);

    /* ---------------------------------------------------------------- tasks */

    List<Task> tasks();

    Optional<Task> task(String name);

    /** Creates a task. Needs {@code tasks.manage} for this task in the panel ("Plugin-API"). */
    Task createTask(TaskRequest request);

    /** Changes the fields set in {@code changes}; everything else stays. */
    Task updateTask(String name, TaskRequest changes);

    /** Deletes a task and stops its services. */
    void deleteTask(String name);

    /** Switches maintenance of a task on or off. */
    void setMaintenance(String task, boolean maintenance);

    /** Enables or disables a task; a disabled task gets no new services. */
    void setEnabled(String task, boolean enabled);

    /* ---------------------------------------------------------------- players */

    /** Everyone online in the network. */
    List<Player> players();

    /** An online player by name (ignoring case). */
    Optional<Player> player(String name);

    Optional<Player> player(UUID uuid);

    /** Sends a player to another server, e.g. into a freshly started BedWars round. */
    void sendPlayer(UUID player, String service);

    void kickPlayer(UUID player, String reason);

    /** Sends a chat message to everyone in the network (MiniMessage, at most 256 characters). */
    void broadcast(String miniMessage);

    /* ---------------------------------------------------------------- bans and mutes */

    /** Bans a player network-wide; {@code duration} {@code null} = permanent. Kicks them if online. */
    Punishment ban(UUID player, String name, String reason, Duration duration);

    /** Mutes a player network-wide; {@code duration} {@code null} = permanent. */
    Punishment mute(UUID player, String name, String reason, Duration duration);

    /** Lifts an active ban; {@code false} if there was none. */
    boolean unban(UUID player);

    /** Lifts an active mute; {@code false} if there was none. */
    boolean unmute(UUID player);

    /** All bans and mutes of a player, newest first. */
    List<Punishment> punishments(UUID player);

    /** Everything in force right now. */
    List<Punishment> activePunishments();

    /* ---------------------------------------------------------------- database */

    /**
     * The network database set up in the panel (Datenbank), empty if there is none. Needs database access for this
     * server's task – otherwise a {@link NexoNetException} with {@code forbidden()}.
     */
    Optional<Database> database();

    /* ---------------------------------------------------------------- events */

    /** A service is up (state RUNNING). Runs on a NexoNet thread. */
    Subscription onServiceStart(Consumer<Service> listener);

    /** A service stopped, crashed or was removed. */
    Subscription onServiceStop(Consumer<Service> listener);

    /** Anything about a service changed: state, players, properties. */
    Subscription onServiceUpdate(Consumer<Service> listener);

    /** A player joined the network. */
    Subscription onPlayerJoin(Consumer<Player> listener);

    /** A player left the network. */
    Subscription onPlayerQuit(Consumer<Player> listener);

    /** A player switched to another server ({@link Player#server()} is the new one). */
    Subscription onPlayerSwitch(Consumer<Player> listener);

    /* ---------------------------------------------------------------- async */

    /**
     * Runs a call off the current thread, e.g.
     * {@code api.async(() -> api.startService("BedWars")).thenAccept(name -> ...)}.
     * The callback runs on a NexoNet thread – switch back to the main thread before touching the world.
     */
    <T> CompletableFuture<T> async(Supplier<T> call);

    /** Like {@link #async(Supplier)} for calls without a result. */
    CompletableFuture<Void> async(Runnable call);

    @Override
    void close();

    /** Settings for an HTTP connection with panel address and API token. */
    final class Builder {

        private String url;
        private String token;
        private Duration timeout = Duration.ofSeconds(15);

        Builder() {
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
            return new DefaultNexoNetApi(new HttpTransport(url, token, timeout));
        }
    }
}
