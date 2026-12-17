package de.jadenk.nexonet.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One server or proxy – running, starting, stopping, or a stopped static one.
 *
 * @param name          service name, e.g. {@code BedWars-3}
 * @param task          task it belongs to, e.g. {@code BedWars}
 * @param node          node it runs on
 * @param state         current state
 * @param environment   server software, e.g. {@code PAPER} or {@code VELOCITY}
 * @param host          address the proxy connects to
 * @param port          port of the server
 * @param proxy         whether this is a proxy
 * @param staticService whether its files are kept between starts
 * @param onlinePlayers players on this service
 * @param maxPlayers    player limit
 * @param players       players on this service (on a proxy: everyone connected through it)
 * @param properties    values plugins set with {@link NexoNetApi#setProperty(String, String)}, e.g. {@code state=WAITING}
 * @param message       last status message, e.g. why it crashed; may be {@code null}
 * @param startedAt     when it was last up and running (epoch millis), 0 if not yet
 */
public record Service(String name, String task, String node, ServiceState state, String environment, String host, int port,
                      boolean proxy, boolean staticService, int onlinePlayers, int maxPlayers, List<Player> players,
                      Map<String, String> properties, String message, long startedAt) {

    /** Whether the server is up and players can join. */
    public boolean running() {
        return state == ServiceState.RUNNING;
    }

    /** Whether there is room for one more player. */
    public boolean hasSpace() {
        return onlinePlayers < maxPlayers;
    }

    /** A property a plugin on this service set, e.g. {@code property("state")}. */
    public Optional<String> property(String key) {
        return Optional.ofNullable(properties.get(key));
    }

    /** Whether a property has exactly this value, e.g. {@code is("state", "WAITING")}. */
    public boolean is(String key, String value) {
        return value != null && value.equals(properties.get(key));
    }
}
