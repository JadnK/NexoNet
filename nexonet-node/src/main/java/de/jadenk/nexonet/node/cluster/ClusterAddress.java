package de.jadenk.nexonet.node.cluster;

import java.net.URI;

final class ClusterAddress {
    private ClusterAddress() {}

    static URI websocket(String address, boolean allowInsecure) {
        String base = address == null ? "" : address.trim().replaceAll("/+$", "");
        if (!base.contains("://")) base = "wss://" + base;
        URI uri = URI.create(base);
        if (!("ws".equalsIgnoreCase(uri.getScheme()) || "wss".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || (uri.getPath() != null && !uri.getPath().isEmpty())
                || uri.getPort() > 65535) {
            throw new IllegalArgumentException("Cluster-Adresse muss wss://host:port ohne Pfad sein");
        }
        if ("ws".equalsIgnoreCase(uri.getScheme()) && !allowInsecure) {
            throw new IllegalArgumentException("Unverschlüsseltes ws:// ist deaktiviert. WSS einrichten oder "
                    + "cluster.allowInsecureTransport nur in einem geschützten VPN explizit aktivieren");
        }
        return URI.create(uri.getScheme().toLowerCase(java.util.Locale.ROOT) + "://" + uri.getRawAuthority() + "/cluster");
    }
}
