package de.jadenk.nexonet.node.service;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Head-wide, short-lived reservations for concurrent scheduled evacuations. */
final class EvacuationReservations {
    record Lobby(String name, int priority, int online, int max) {}
    record Reservation(String id, String player, String proxy, String lobby, long expiresAt) {}

    private static final long TTL_MS = 60_000;
    private final Map<String, Reservation> reservations = new HashMap<>();

    synchronized Optional<Reservation> reserve(String player, String proxy, Collection<Lobby> lobbies, long now) {
        reservations.values().removeIf(reservation -> reservation.expiresAt() <= now);
        if (reservations.values().stream().anyMatch(r -> r.player().equalsIgnoreCase(player))) return Optional.empty();
        return lobbies.stream()
                .filter(lobby -> lobby.max() <= 0 || (long) lobby.online() + reservations.values().stream()
                        .filter(r -> r.lobby().equalsIgnoreCase(lobby.name())).count() < lobby.max())
                .max(Comparator.comparingInt(Lobby::priority).thenComparing(Comparator.comparingInt(Lobby::online).reversed()))
                .map(lobby -> {
                    var reservation = new Reservation(UUID.randomUUID().toString(), player, proxy, lobby.name(), now + TTL_MS);
                    reservations.put(reservation.id(), reservation);
                    return reservation;
                });
    }

    synchronized void failed(String id, String proxy) {
        Reservation reservation = reservations.get(id);
        if (reservation != null && reservation.proxy().equalsIgnoreCase(proxy)) reservations.remove(id);
    }

    synchronized void observed(String lobby, Collection<ServiceInfo.PlayerInfo> players) {
        reservations.values().removeIf(r -> r.lobby().equalsIgnoreCase(lobby)
                && players.stream().anyMatch(player -> player.uuid().equalsIgnoreCase(r.player())));
    }
}
