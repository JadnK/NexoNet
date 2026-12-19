package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.netdb.Docker;
import de.jadenk.nexonet.node.netdb.NetworkDatabase;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import java.util.Map;
import java.util.function.Supplier;

/** The network database page: set it up, see the credentials, decide which tasks get them. */
final class DatabaseRoutes {

    private final HeadServices s;

    DatabaseRoutes(HeadServices services) {
        this.s = services;
    }

    void register(Javalin app) {
        app.get("/api/database", ctx -> {
            Api.access(ctx).require(Permission.DATABASE_MANAGE);
            ctx.json(status("true".equals(ctx.queryParam("secrets"))));
        });

        app.post("/api/database/external", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            JsonNode b = Api.body(ctx);
            NetworkDatabase.Kind kind = valid(() -> NetworkDatabase.Kind.parse(b.path("kind").asText()));
            String version = valid(() -> s.netdb().connectExternal(kind, b.path("host").asText().trim(),
                    b.path("port").asInt(kind.defaultPort), b.path("database").asText().trim(),
                    b.path("user").asText().trim(), b.path("password").asText()));
            s.audit().log(access, "database.connect", b.path("host").asText(), version);
            ctx.json(status(false));
        });

        app.post("/api/database/managed", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            NetworkDatabase.Kind kind = valid(() -> NetworkDatabase.Kind.parse(Api.body(ctx).path("kind").asText("mariadb")));
            valid(() -> {
                s.netdb().createManaged(kind);
                return null;
            });
            s.audit().log(access, "database.create", kind.id);
            ctx.json(status(false));
        });

        app.post("/api/database/test", ctx -> {
            Api.access(ctx).require(Permission.DATABASE_MANAGE);
            ctx.json(Map.of("version", valid(() -> s.netdb().test())));
        });

        app.post("/api/database/disconnect", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            s.netdb().disconnect();
            s.audit().log(access, "database.disconnect", null);
            ctx.json(status(false));
        });

        app.post("/api/database/container/{action}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            String action = ctx.pathParam("action");
            valid(() -> {
                switch (action) {
                    case "stop" -> s.netdb().stopManaged();
                    case "start" -> s.netdb().startManaged();
                    default -> throw new IllegalArgumentException("stop oder start");
                }
                return null;
            });
            s.audit().log(access, "database." + action, null);
            ctx.json(status(false));
        });

        app.post("/api/database/databases", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            String name = Api.body(ctx).path("name").asText().trim();
            valid(() -> {
                s.netdb().createDatabase(name);
                return null;
            });
            s.audit().log(access, "database.schema.create", name);
            ctx.json(status(false));
        });

        // which tasks get the credentials: {"tasks": {"Lobby": true, "BedWars": false}}
        app.put("/api/database/access", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            JsonNode tasks = Api.body(ctx).path("tasks");
            if (!tasks.isObject()) {
                throw new BadRequestResponse("tasks fehlt");
            }
            for (Map.Entry<String, JsonNode> entry : tasks.properties()) {
                ServiceTask task = s.tasks().copy(entry.getKey())
                        .orElseThrow(() -> new BadRequestResponse("Task " + entry.getKey() + " nicht gefunden"));
                boolean allowed = entry.getValue().asBoolean(false);
                if (task.databaseAccess != allowed) {
                    task.databaseAccess = allowed;
                    valid(() -> s.tasks().update(task.name, task));
                    s.audit().log(access, allowed ? "database.access.grant" : "database.access.revoke", task.name);
                }
            }
            ctx.json(status(false));
        });

        // for NexoNetApi.builder() over HTTP: the credentials themselves
        app.get("/api/database/connection", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            NetworkDatabase.Access a = s.netdb().access().orElse(null);
            ObjectNode out = Json.object();
            if (a == null) {
                out.putNull("database");
            } else {
                ObjectNode d = out.putObject("database");
                d.put("type", a.kind().id).put("host", a.host()).put("port", a.port()).put("database", a.database())
                        .put("user", a.user()).put("password", a.password()).put("url", a.jdbcUrl());
                s.audit().log(access, "database.credentials", null);
            }
            ctx.json(out);
        });
    }

    private ObjectNode status(boolean secrets) {
        NetworkDatabase db = s.netdb();
        ObjectNode out = Json.object();
        out.put("mode", db.mode().name());
        out.put("busy", db.busy());
        out.put("error", db.lastError());
        Docker.Result docker = db.docker();
        out.put("docker", docker.ok());
        out.put("dockerInfo", docker.output());
        out.put("container", db.container());
        out.put("containerState", db.containerState());
        out.put("dataFolder", db.dataFolder());
        db.access().ifPresent(a -> {
            out.put("kind", a.kind().id);
            out.put("host", a.host());
            out.put("port", a.port());
            out.put("database", a.database());
            out.put("user", a.user());
            out.put("url", a.jdbcUrl());
            if (secrets) {
                out.put("password", a.password());
            }
            try {
                out.put("version", db.test());
                ArrayNode list = out.putArray("databases");
                db.databases().forEach(list::add);
            } catch (RuntimeException e) {
                out.put("testError", e.getMessage());
            }
        });
        ArrayNode tasks = out.putArray("tasks");
        for (ServiceTask task : s.tasks().list()) {
            tasks.addObject().put("name", task.name).put("proxy", task.environment.proxy()).put("access", task.databaseAccess);
        }
        return out;
    }

    private static <T> T valid(Supplier<T> action) {
        try {
            return action.get();
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new BadRequestResponse(e.getMessage());
        }
    }
}
