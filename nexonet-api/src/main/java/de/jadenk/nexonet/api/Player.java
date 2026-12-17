package de.jadenk.nexonet.api;

import java.util.UUID;

/**
 * A player online in the network.
 *
 * @param uuid   the player's UUID
 * @param name   the player's name
 * @param server the server the player is on; may be {@code null} while switching
 * @param proxy  the proxy the player is connected to; {@code null} in a service's player list
 */
public record Player(UUID uuid, String name, String server, String proxy) {
}
