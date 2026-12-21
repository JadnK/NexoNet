package de.jadenk.nexonet.node.web;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class NodeRoutesTest {
    @Test
    void derivesValidHostWithoutLosingIpv6OrAcceptingInjectedPaths() {
        assertEquals("wss://head.example:2560", NodeRoutes.defaultAddress("head.example:8080", 2560));
        assertEquals("wss://[::1]:2560", NodeRoutes.defaultAddress("[::1]:8080", 2560));
        for (String invalid : new String[]{"", "evil@example.com", "head.example/path", "head.example:99999"}) {
            assertThrows(IllegalArgumentException.class, () -> NodeRoutes.defaultAddress(invalid, 2560));
        }
    }
}
