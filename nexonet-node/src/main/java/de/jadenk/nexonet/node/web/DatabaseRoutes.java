package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.netdb.DatabaseBrowser;
import de.jadenk.nexonet.node.netdb.Docker;
import de.jadenk.nexonet.node.netdb.NetworkDatabase;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** The network database page: set it up, see the credentials, decide which tasks get them. */
final class DatabaseRoutes {

    private final HeadServices s;
    private final DatabaseBrowser browser;

    DatabaseRoutes(HeadServices services) {
        this.s = services;
        this.browser = new DatabaseBrowser(services.netdb());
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

        // separate admin login for an external database (create/drop databases), blank user removes it
        app.put("/api/database/admin", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            JsonNode b = Api.body(ctx);
            valid(() -> {
                s.netdb().setAdmin(b.path("user").asText(""), b.path("password").asText(""));
                return null;
            });
            s.audit().log(access, "database.admin", b.path("user").asText(""));
            ctx.json(status(false));
        });

        // ---------------------------------------------------------------- contents: tables, rows, SQL

        app.post("/api/database/databases/{db}/drop", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            String name = ctx.pathParam("db");
            if (!name.equals(Api.body(ctx).path("confirm").asText())) {
                throw new BadRequestResponse("Zum Löschen den Namen der Datenbank eingeben");
            }
            valid(() -> {
                s.netdb().dropDatabase(name);
                return null;
            });
            s.audit().log(access, "database.schema.drop", name);
            ctx.json(status(false));
        });

        app.get("/api/database/db/{db}/tables", ctx -> {
            Api.access(ctx).require(Permission.DATABASE_MANAGE);
            String db = ctx.pathParam("db");
            ArrayNode out = Json.array();
            for (DatabaseBrowser.Table t : valid(() -> browser.tables(db))) {
                ObjectNode o = out.addObject().put("name", t.name()).put("type", t.type());
                if (t.rows() != null) {
                    o.put("rows", t.rows());
                }
                if (t.bytes() != null) {
                    o.put("bytes", t.bytes());
                }
            }
            ctx.json(out);
        });

        app.get("/api/database/db/{db}/table", ctx -> {
            Api.access(ctx).require(Permission.DATABASE_MANAGE);
            String db = ctx.pathParam("db");
            String table = param(ctx, "name");
            int offset = parseInt(ctx.queryParam("offset"), 0);
            int limit = parseInt(ctx.queryParam("limit"), 50);
            DatabaseBrowser.Page page = valid(() -> browser.rows(db, table, offset, limit, ctx.queryParam("sort"),
                    "desc".equals(ctx.queryParam("dir")), ctx.queryParam("q")));
            ObjectNode out = Json.object();
            out.put("total", page.total());
            ArrayNode columns = out.putArray("columns");
            for (DatabaseBrowser.Column c : page.columns()) {
                ObjectNode o = columns.addObject().put("name", c.name()).put("type", c.type()).put("nullable", c.nullable())
                        .put("key", c.key()).put("autoIncrement", c.autoIncrement()).put("binary", c.binary());
                o.put("default", c.defaultValue());
            }
            ArrayNode rows = out.putArray("rows");
            page.rows().forEach(row -> {
                ArrayNode r = rows.addArray();
                row.forEach(r::add);
            });
            ArrayNode cut = out.putArray("cut");
            page.cut().forEach(row -> {
                ArrayNode r = cut.addArray();
                row.forEach(r::add);
            });
            ctx.json(out);
        });

        app.post("/api/database/db/{db}/rows", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            String db = ctx.pathParam("db");
            JsonNode b = Api.body(ctx);
            String table = b.path("table").asText();
            String action = b.path("action").asText();
            Map<String, String> key = strings(b.path("key"));
            Map<String, String> values = strings(b.path("values"));
            valid(() -> {
                switch (action) {
                    case "insert" -> browser.insert(db, table, values);
                    case "update" -> browser.update(db, table, key, values);
                    case "delete" -> browser.delete(db, table, key);
                    default -> throw new IllegalArgumentException("insert, update oder delete");
                }
                return null;
            });
            s.audit().log(access, "database.row." + action, db + "." + table, key.isEmpty() ? null : key.toString());
            ctx.json(Map.of("ok", true));
        });

        app.post("/api/database/db/{db}/table-action", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            String db = ctx.pathParam("db");
            JsonNode b = Api.body(ctx);
            String table = b.path("table").asText();
            String action = b.path("action").asText();
            if (!table.equals(b.path("confirm").asText())) {
                throw new BadRequestResponse("Zur Bestätigung den Namen der Tabelle eingeben");
            }
            valid(() -> {
                switch (action) {
                    case "truncate" -> browser.truncate(db, table);
                    case "drop" -> browser.drop(db, table);
                    default -> throw new IllegalArgumentException("truncate oder drop");
                }
                return null;
            });
            s.audit().log(access, "database.table." + action, db + "." + table);
            ctx.json(Map.of("ok", true));
        });

        app.post("/api/database/db/{db}/query", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            String db = ctx.pathParam("db");
            String sql = Api.body(ctx).path("sql").asText();
            DatabaseBrowser.QueryResult result = valid(() -> browser.query(db, sql));
            String first = sql.strip().split("\\s+", 2)[0].toUpperCase(java.util.Locale.ROOT);
            if (!List.of("SELECT", "SHOW", "DESCRIBE", "DESC", "EXPLAIN", "WITH").contains(first)) {
                s.audit().log(access, "database.query", db, sql.length() > 300 ? sql.substring(0, 300) + "…" : sql);
            }
            ObjectNode out = Json.object();
            out.put("updated", result.updated()).put("more", result.more()).put("millis", result.millis());
            ArrayNode columns = out.putArray("columns");
            result.columns().forEach(columns::add);
            ArrayNode rows = out.putArray("rows");
            result.rows().forEach(row -> {
                ArrayNode r = rows.addArray();
                row.forEach(r::add);
            });
            ctx.json(out);
        });

        app.get("/api/database/db/{db}/export", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.DATABASE_MANAGE);
            String db = ctx.pathParam("db");
            String table = param(ctx, "name");
            valid(() -> browser.columns(db, table)); // 404-like error before the download starts
            s.audit().log(access, "database.export", db + "." + table);
            ctx.contentType("text/csv; charset=utf-8");
            ctx.header("Content-Disposition", "attachment; filename=\"" + (db + "-" + table).replaceAll("[^A-Za-z0-9_.-]", "_") + ".csv\"");
            Writer out = new OutputStreamWriter(ctx.outputStream(), StandardCharsets.UTF_8);
            out.write('\ufeff'); // so Excel reads the umlauts right
            browser.csv(db, table, out);
            out.flush();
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
        out.put("adminUser", db.adminUser());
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

    private static String param(io.javalin.http.Context ctx, String name) {
        String value = ctx.queryParam(name);
        if (value == null || value.isBlank()) {
            throw new BadRequestResponse(name + " fehlt");
        }
        return value;
    }

    private static int parseInt(String value, int fallback) {
        try {
            return value == null ? fallback : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** {"a": "1", "b": null} → map; numbers and booleans as text, null stays null. */
    private static Map<String, String> strings(JsonNode node) {
        Map<String, String> map = new LinkedHashMap<>();
        if (node != null && node.isObject()) {
            for (Map.Entry<String, JsonNode> e : node.properties()) {
                map.put(e.getKey(), e.getValue().isNull() ? null : e.getValue().asText());
            }
        }
        return map;
    }

    private static <T> T valid(Supplier<T> action) {
        try {
            return action.get();
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new BadRequestResponse(e.getMessage());
        }
    }
}
