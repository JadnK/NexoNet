package de.jadenk.nexonet.api;

import java.util.List;

/**
 * A task: the blueprint NexoNet starts services from.
 *
 * @param name           task name, e.g. {@code BedWars}
 * @param environment    server software, e.g. {@code PAPER}
 * @param version        Minecraft or proxy version
 * @param memoryMb       memory per service in MB
 * @param minOnline      services NexoNet keeps online
 * @param maxOnline      upper limit of services (-1 = no limit)
 * @param maxPlayers     player limit per service
 * @param staticServices whether services keep their files
 * @param enabled        whether NexoNet starts services for it
 * @param maintenance    whether only players with the bypass permission may join
 * @param fallback       whether players land here (lobby)
 * @param templates      templates copied into every new service
 */
public record Task(String name, String environment, String version, int memoryMb, int minOnline, int maxOnline,
                   int maxPlayers, boolean staticServices, boolean enabled, boolean maintenance, boolean fallback,
                   List<String> templates) {
}
