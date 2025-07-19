package de.jadenk.nexonet.node.cluster;

import de.jadenk.nexonet.node.util.Ids;

import java.util.Map;

/**
 * HMAC-based authentication between head and worker nodes. The per-node secret never travels
 * over the wire: the WebSocket handshake answers a random challenge, HTTP requests carry a
 * signature over node name, timestamp and path.
 */
public final class ClusterAuth {

    public static final String HEADER_NODE = "X-NexoNet-Node";
    public static final String HEADER_TIME = "X-NexoNet-Time";
    public static final String HEADER_SIGNATURE = "X-NexoNet-Signature";

    private ClusterAuth() {
    }

    public static String wsMac(String secret, String node, String nonce) {
        return Ids.hmacSha256Hex(secret, "ws\n" + node.toLowerCase() + "\n" + nonce);
    }

    public static Map<String, String> httpHeaders(String node, String secret, String pathAndQuery) {
        String time = Long.toString(System.currentTimeMillis() / 1000);
        return Map.of(HEADER_NODE, node, HEADER_TIME, time,
                HEADER_SIGNATURE, Ids.hmacSha256Hex(secret, "http\n" + node.toLowerCase() + "\n" + time + "\n" + pathAndQuery));
    }

    public static boolean verifyHttp(String secret, String node, String time, String signature, String pathAndQuery) {
        if (secret == null || node == null || time == null || signature == null) {
            return false;
        }
        try {
            long sent = Long.parseLong(time);
            if (Math.abs(System.currentTimeMillis() / 1000 - sent) > 120) {
                return false;
            }
        } catch (NumberFormatException e) {
            return false;
        }
        String expected = Ids.hmacSha256Hex(secret, "http\n" + node.toLowerCase() + "\n" + time + "\n" + pathAndQuery);
        return Ids.constantTimeEquals(expected, signature);
    }
}
