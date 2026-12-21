package de.jadenk.nexonet.node.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class EvacuationReservationsTest {
    @Test
    void sharesCapacityAcrossProxiesAndReleasesFailuresAndObservedPlayers() {
        var reservations = new EvacuationReservations();
        var lobby = new EvacuationReservations.Lobby("Lobby-1", 10, 4, 5);
        var first = reservations.reserve("player-1", "proxy-1", List.of(lobby), 0).orElseThrow();
        assertTrue(reservations.reserve("player-2", "proxy-2", List.of(lobby), 0).isEmpty());
        reservations.failed(first.id(), "proxy-2");
        assertTrue(reservations.reserve("player-2", "proxy-2", List.of(lobby), 0).isEmpty());
        reservations.failed(first.id(), "proxy-1");
        var second = reservations.reserve("player-2", "proxy-2", List.of(lobby), 0).orElseThrow();
        reservations.observed("Lobby-1", List.of(new ServiceInfo.PlayerInfo("player-2", "Player", null)));
        assertTrue(reservations.reserve("player-3", "proxy-1", List.of(lobby), 1).isPresent());
        reservations.failed(second.id(), "proxy-2");
    }

    @Test
    void parallelReservationsCannotExceedCapacityAndExpire() throws Exception {
        var reservations = new EvacuationReservations();
        var lobby = new EvacuationReservations.Lobby("Lobby-1", 1, 0, 1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> reservations.reserve("one", "proxy-1", List.of(lobby), 100));
            var two = pool.submit(() -> reservations.reserve("two", "proxy-2", List.of(lobby), 100));
            assertNotEquals(one.get().isPresent(), two.get().isPresent());
        }
        assertTrue(reservations.reserve("three", "proxy-1", List.of(lobby), 60_100).isPresent());
    }
}
