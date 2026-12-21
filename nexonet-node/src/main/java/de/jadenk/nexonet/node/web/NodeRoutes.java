package de.jadenk.nexonet.node.web;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.util.LinkedHashMap;
import java.util.Map;

/** Cluster nodes: list, add (with join command), rotate secret, remove. */
final class NodeRoutes {

    private final HeadServices s;

    NodeRoutes(HeadServices services) {
        this.s = services;
    }

    private String joinAddress(Context ctx) {
        String address = s.settings().get("cluster.advertisedAddress");
        if (address.isEmpty()) {
            address = defaultAddress(ctx.host(), s.config().cluster.port);
        }
        return address;
    }

    static String defaultAddress(String authority, int port) {
        try {
            java.net.URI uri = java.net.URI.create("http://" + (authority == null ? "" : authority));
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !uri.getRawPath().isEmpty() || uri.getPort() > 65535) {
                throw new IllegalArgumentException();
            }
            return "wss://" + uri.getHost() + ":" + port;
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Ungültiger Panel-Host; Cluster-Adresse in den Einstellungen setzen");
        }
    }

    private Map<String, Object> joinInfo(String address, String name, String secret) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", name);
        result.put("secret", secret);
        result.put("headAddress", address);
        result.put("version", de.jadenk.nexonet.node.Version.get());
        result.put("command", "java -jar NexoNet.jar --worker --head " + address + " --name " + name + " --secret " + secret);
        return result;
    }

    void register(Javalin app) {
        app.get("/api/nodes", ctx -> {
            Api.access(ctx).require(Permission.NODES_VIEW);
            ctx.json(s.nodes().views());
        });

        app.post("/api/nodes", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.NODES_MANAGE);
            String name = Api.required(Api.body(ctx), "name").trim();
            String address = joinAddress(ctx);
            String secret = s.nodes().register(name);
            s.cluster().start();
            s.audit().log(access, "node.create", name);
            ctx.status(201).json(joinInfo(address, name, secret));
        });

        app.post("/api/nodes/{name}/rotate", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.NODES_MANAGE);
            String name = ctx.pathParam("name");
            String address = joinAddress(ctx);
            String secret = s.nodes().rotateSecret(name);
            s.audit().log(access, "node.rotate", name);
            ctx.json(joinInfo(address, name, secret));
        });

        app.post("/api/nodes/{name}/update", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.NODES_MANAGE);
            String name = ctx.pathParam("name");
            var handle = s.nodes().handle(name).orElseThrow(() -> new IllegalArgumentException("Node nicht verbunden"));
            if (!(handle instanceof de.jadenk.nexonet.node.cluster.RemoteNodeHandle remote) || !remote.connected()) {
                throw new IllegalArgumentException("Nur verbundene Worker können hier aktualisiert werden");
            }
            remote.updateToHead();
            s.audit().log(access, "node.update", name, "Update auf Head-Version angefordert");
            ctx.status(202).json(Api.ok());
        });

        app.delete("/api/nodes/{name}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.NODES_MANAGE);
            s.nodes().unregister(ctx.pathParam("name"));
            s.audit().log(access, "node.delete", ctx.pathParam("name"));
            ctx.json(Api.ok());
        });
    }
}
