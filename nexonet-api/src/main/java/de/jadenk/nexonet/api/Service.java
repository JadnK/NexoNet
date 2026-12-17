package de.jadenk.nexonet.api;

import java.util.List;

/**
 * One running (or starting, or stopping) server or proxy.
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
 * @param message       last status message, e.g. why it crashed; may be {@code null}
 */
public record Service(String name, String task, String node, ServiceState state, String environment, String host, int port,
                      boolean proxy, boolean staticService, int onlinePlayers, int maxPlayers, List<Player> players,
                      String message) {

    /** Whether the server is up and players can join. */
    public boolean running() {
        return state == ServiceState.RUNNING;
    }

    /** Whether there is room for one more player. */
    public boolean hasSpace() {
        return onlinePlayers < maxPlayers;
    }
}
