package de.jadenk.nexonet.node.cluster;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ClusterAddressTest {
    @Test
    void requiresSecureTransportUnlessExplicitlyAllowed() {
        assertEquals("wss://head.example:443/cluster", ClusterAddress.websocket("head.example:443", false).toString());
        assertEquals("wss://cluster.example.org/cluster", ClusterAddress.websocket("wss://cluster.example.org", false).toString());
        assertEquals("ws://head.example/cluster", ClusterAddress.websocket("ws://head.example", true).toString());
        assertEquals("wss://[::1]:443/cluster", ClusterAddress.websocket("wss://[::1]:443", false).toString());
        assertThrows(IllegalArgumentException.class, () -> ClusterAddress.websocket("ws://head.example:2560", false));
        assertEquals("ws://head.example:2560/cluster", ClusterAddress.websocket("ws://head.example:2560", true).toString());
        for (String invalid : new String[]{"", "http://host", "wss://user@host", "wss://host/path",
                "wss://host?q=1", "wss://host:65536"}) {
            assertThrows(IllegalArgumentException.class, () -> ClusterAddress.websocket(invalid, false), invalid);
        }
    }
}
