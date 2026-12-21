package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.cluster.NodeHandle;
import de.jadenk.nexonet.node.service.PluginInspector;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.util.SafeFs;
import io.javalin.Javalin;
import de.jadenk.nexonet.node.service.ServiceManager;
import de.jadenk.nexonet.node.service.ServiceState;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Services: listing, power actions, console, files, plugins and players. */
final class ServiceRoutes {

    private final HeadServices s;

    ServiceRoutes(HeadServices services) {
        this.s = services;
    }

    private ServiceInfo service(Context ctx, AccessContext access, Permission permission) {
        ServiceInfo info = s.services().findAny(ctx.pathParam("name"))
                .orElseThrow(() -> new NotFoundResponse("Service nicht gefunden"));
        if (!access.can(Permission.SERVICES_VIEW, info.task)) {
            throw new NotFoundResponse("Service nicht gefunden");
        }
        access.require(permission, info.task);
        return info;
    }

    void register(Javalin app) {
        app.get("/api/services", ctx -> {
            AccessContext access = Api.access(ctx);
            ctx.json(s.services().listWithStopped().stream().filter(i -> access.can(Permission.SERVICES_VIEW, i.task)).toList());
        });

        app.post("/api/services", ctx -> {
            AccessContext access = Api.access(ctx);
            JsonNode body = Api.body(ctx);
            ServiceTask task = s.tasks().find(Api.required(body, "task"))
                    .orElseThrow(() -> new NotFoundResponse("Task nicht gefunden"));
            access.require(Permission.SERVICES_POWER, task.name);
            int count = Math.max(1, Math.min(20, body.path("count").asInt(1)));
            ServiceManager.Overrides overrides = overrides(body);
            List<String> started = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                started.add(s.services().start(task, overrides).name);
            }
            s.audit().log(access, "service.start", task.name, String.join(", ", started));
            ctx.status(201).json(Map.of("started", started));
        });

        app.get("/api/services/{name}", ctx -> {
            AccessContext access = Api.access(ctx);
            ctx.json(service(ctx, access, Permission.SERVICES_VIEW));
        });

        for (String action : List.of("stop", "restart", "kill")) {
            app.post("/api/services/{name}/" + action, ctx -> {
                AccessContext access = Api.access(ctx);
                ServiceInfo info = service(ctx, access, Permission.SERVICES_POWER);
                switch (action) {
                    case "stop" -> s.services().stopAndHold(info.name);
                    case "restart" -> s.services().restart(info.name);
                    default -> s.services().kill(info.name);
                }
                s.audit().log(access, "service." + action, info.name);
                ctx.json(Api.ok());
            });
        }

        app.post("/api/services/{name}/start", ctx -> {
            AccessContext access = Api.access(ctx);
            ServiceInfo info = service(ctx, access, Permission.SERVICES_POWER);
            if (info.state != ServiceState.STOPPED || !info.staticService) {
                throw new BadRequestResponse(info.name + " läuft bereits");
            }
            ServiceInfo started = s.services().startStatic(info.name);
            s.audit().log(access, "service.start", info.task, started.name);
            ctx.json(Map.of("started", List.of(started.name)));
        });

        app.post("/api/services/{name}/command", ctx -> {
            AccessContext access = Api.access(ctx);
            ServiceInfo info = service(ctx, access, Permission.SERVICES_COMMAND);
            String line = Api.required(Api.body(ctx), "line");
            s.services().command(info.name, line);
            s.audit().log(access, "service.command", info.name, line);
            ctx.json(Api.ok());
        });

        app.get("/api/services/{name}/completions", ctx -> {
            AccessContext access = Api.access(ctx);
            ServiceInfo info = service(ctx, access, Permission.SERVICES_CONSOLE);
            ctx.json(s.services().completions(info));
        });

        app.get("/api/services/{name}/console", ctx -> {
            AccessContext access = Api.access(ctx);
            ServiceInfo info = service(ctx, access, Permission.SERVICES_CONSOLE);
            ctx.json(s.services().console(info.name, Api.intQuery(ctx, "lines", 500)));
        });

        FileRoutes.register(app, "/api/services/{name}", new FileRoutes.Resolver() {
            @Override
            public FileRoutes.Target resolve(Context ctx, AccessContext access, FileRoutes.Mode mode) throws IOException {
                ServiceInfo info = service(ctx, access, Permission.SERVICES_VIEW);
                switch (mode) {
                    case READ -> {
                        if (!access.can(Permission.SERVICES_FILES, info.task) && !access.can(Permission.SERVICES_PLUGINS, info.task)) {
                            access.require(Permission.SERVICES_FILES, info.task);
                        }
                    }
                    case WRITE -> access.require(Permission.SERVICES_FILES, info.task);
                    case PLUGINS -> access.require(Permission.SERVICES_PLUGINS, info.task);
                }
                return remote(s.services().filesNode(info.name), info.name, s.services().fileLock(info.name));
            }

            @Override
            public String label(Context ctx) {
                return ctx.pathParam("name");
            }
        }, s.audit(), "service");

        app.get("/api/players", ctx -> {
            AccessContext access = Api.access(ctx);
            List<ObjectNode> players = new ArrayList<>();
            for (ServiceInfo info : s.services().list()) {
                if (!info.proxy() || !access.can(Permission.SERVICES_VIEW, info.task)) {
                    continue;
                }
                for (ServiceInfo.PlayerInfo player : info.players) {
                    ObjectNode node = Json.object();
                    node.put("uuid", player.uuid());
                    node.put("name", player.name());
                    node.put("server", player.server());
                    node.put("proxy", info.name);
                    players.add(node);
                }
            }
            ctx.json(players);
        });

        app.get("/api/players/known", ctx -> {
            AccessContext access = Api.access(ctx);
            if (!access.canAny(Permission.SERVICES_VIEW) && !access.can(Permission.RANKS_VIEW)) {
                throw new io.javalin.http.ForbiddenResponse("Keine Berechtigung");
            }
            java.util.Set<String> online = new java.util.HashSet<>();
            s.services().list().stream().filter(ServiceInfo::proxy)
                    .forEach(p -> p.players.forEach(pl -> online.add(pl.uuid().toLowerCase(java.util.Locale.ROOT))));
            List<ObjectNode> result = new ArrayList<>();
            // someone limited to some tasks only sees players that were last on one of them
            boolean narrow = access.permissions().limited() && !access.can(Permission.RANKS_VIEW);
            for (var seen : s.playerHistory().search(ctx.queryParam("q"), Api.intQuery(ctx, "limit", 200))) {
                if (narrow && (seen.lastServer() == null
                        || !access.can(Permission.SERVICES_VIEW, seen.lastServer().replaceFirst("-\\d+$", "")))) {
                    continue;
                }
                ObjectNode node = Json.object();
                node.put("uuid", seen.uuid());
                node.put("name", seen.name());
                node.put("lastSeen", seen.lastSeen());
                node.put("lastServer", seen.lastServer());
                node.put("online", online.contains(seen.uuid()));
                result.add(node);
            }
            ctx.json(result);
        });

        app.get("/api/players/{uuid}/profile", ctx -> {
            AccessContext access = Api.access(ctx);
            if (!access.canAny(Permission.SERVICES_VIEW) && !access.can(Permission.RANKS_VIEW)) {
                throw new io.javalin.http.ForbiddenResponse("Keine Berechtigung");
            }
            String uuid = uuid(ctx);
            var profile = s.playerHistory().profile(uuid).orElse(null);
            boolean narrow = access.permissions().limited() && !access.can(Permission.RANKS_VIEW);
            if (narrow && (profile == null || profile.lastServer() == null
                    || !access.can(Permission.SERVICES_VIEW, profile.lastServer().replaceFirst("-\\d+$", "")))) {
                throw new io.javalin.http.ForbiddenResponse("Keine Berechtigung");
            }
            ObjectNode node = Json.object();
            node.put("uuid", uuid);
            if (profile != null) {
                node.put("name", profile.name());
                if (profile.firstSeen() != null) node.put("firstSeen", profile.firstSeen());
                node.put("lastSeen", profile.lastSeen());
                node.put("lastServer", profile.lastServer());
                node.put("playtime", profile.playtime());
                node.put("sessions", profile.sessions());
                var tasks = node.putArray("tasks");
                // someone limited to some tasks only sees the time spent on those
                profile.tasks().stream().filter(t -> access.can(Permission.SERVICES_VIEW, t.task()))
                        .forEach(t -> tasks.addObject().put("task", t.task()).put("seconds", t.seconds()));
            }
            if (access.can(Permission.DISCORD_MANAGE) || access.can(Permission.RANKS_VIEW)) {
                s.db().one("SELECT discord_name, discord_id, linked_at FROM discord_links WHERE uuid = ?", rs -> {
                    node.putObject("discord").put("name", rs.getString(1)).put("id", rs.getString(2))
                            .put("linkedAt", rs.getLong(3));
                    return true;
                }, uuid);
            }
            ctx.json(node);
        });

        app.post("/api/players/{uuid}/send", ctx -> {
            AccessContext access = Api.access(ctx);
            String target = Api.required(Api.body(ctx), "target");
            ServiceInfo info = s.services().find(target).orElseThrow(() -> new NotFoundResponse("Ziel-Service nicht gefunden"));
            access.require(Permission.SERVICES_PLAYERS, info.task);
            s.services().sendPlayer(uuid(ctx), info.name);
            s.audit().log(access, "player.send", ctx.pathParam("uuid"), "→ " + info.name);
            ctx.json(Api.ok());
        });

        app.post("/api/players/{uuid}/kick", ctx -> {
            AccessContext access = Api.access(ctx);
            String uuid = uuid(ctx);
            ServiceInfo proxy = s.services().list().stream()
                    .filter(ServiceInfo::proxy)
                    .filter(i -> i.players.stream().anyMatch(p -> p.uuid().equalsIgnoreCase(uuid)))
                    .findFirst().orElseThrow(() -> new NotFoundResponse("Spieler ist nicht online"));
            access.require(Permission.SERVICES_PLAYERS, proxy.task);
            String reason = Api.body(ctx).path("reason").asText("");
            s.services().kickPlayer(uuid, reason);
            s.audit().log(access, "player.kick", uuid, reason);
            ctx.json(Api.ok());
        });

        app.post("/api/network/broadcast", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SERVICES_COMMAND);
            String message = Api.required(Api.body(ctx), "message");
            if (message.length() > 256) {
                throw new BadRequestResponse("Nachricht ist zu lang (max. 256 Zeichen)");
            }
            int proxies = s.services().broadcast(message);
            s.audit().log(access, "network.broadcast", null, message);
            ctx.json(Map.of("ok", true, "proxies", proxies));
        });
    }

    /** Optional extra settings for new services: templates, env, memoryMb, maxPlayers, properties. */
    static ServiceManager.Overrides overrides(JsonNode body) {
        try {
            return new ServiceManager.Overrides(
                    body.has("templates") ? Json.mapper().convertValue(body.get("templates"), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() { }) : null,
                    body.has("env") ? Json.mapper().convertValue(body.get("env"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() { }) : null,
                    body.hasNonNull("memoryMb") ? body.get("memoryMb").asInt() : null,
                    body.hasNonNull("maxPlayers") ? body.get("maxPlayers").asInt() : null,
                    body.has("properties") ? Json.mapper().convertValue(body.get("properties"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() { }) : null);
        } catch (IllegalArgumentException e) {
            throw new BadRequestResponse(e.getMessage());
        }
    }

    private static String uuid(Context ctx) {
        String uuid = ctx.pathParam("uuid");
        if (!uuid.matches("[0-9a-fA-F\\-]{32,36}")) {
            throw new BadRequestResponse("Ungültige UUID");
        }
        return uuid;
    }

    static FileRoutes.Target remote(NodeHandle node, String service, Object fileLock) {
        return new FileRoutes.Target() {
            @Override
            public List<SafeFs.FileEntry> list(String path) throws IOException {
                return node.listFiles(service, path == null ? "" : path);
            }

            @Override
            public byte[] read(String path, long max) throws IOException {
                return node.readFile(service, path, max);
            }

            @Override
            public void write(String path, byte[] data) throws IOException {
                synchronized (fileLock) {
                    node.writeFile(service, path, data);
                }
            }

            @Override
            public void delete(String path) throws IOException {
                synchronized (fileLock) {
                    node.deleteFile(service, path);
                }
            }

            @Override
            public void mkdir(String path) throws IOException {
                synchronized (fileLock) {
                    node.mkdir(service, path);
                }
            }

            @Override
            public void rename(String from, String to) throws IOException {
                synchronized (fileLock) {
                    node.rename(service, from, to);
                }
            }

            @Override
            public List<PluginInspector.PluginInfo> plugins() throws IOException {
                return node.plugins(service);
            }
        };
    }
}
