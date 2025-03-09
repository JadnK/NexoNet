package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.software.JavaRuntimes;
import de.jadenk.nexonet.node.software.SoftwareType;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.UploadedFile;

import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

/** Server software downloads, custom jars and Java runtimes. */
final class SoftwareRoutes {

    private final HeadServices s;

    SoftwareRoutes(HeadServices services) {
        this.s = services;
    }

    private static SoftwareType type(String value) {
        try {
            return SoftwareType.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BadRequestResponse("Unbekannte Software: " + value);
        }
    }

    void register(Javalin app) {
        app.get("/api/software/types", ctx -> {
            Api.access(ctx);
            ctx.json(Arrays.stream(SoftwareType.values()).map(t -> Map.of("id", t.name(), "name", t.displayName(),
                    "description", t.description(), "proxy", t.proxy())).toList());
        });

        app.get("/api/software/{type}/versions", ctx -> {
            Api.access(ctx);
            ctx.json(s.software().versions(type(ctx.pathParam("type"))));
        });

        app.get("/api/software/{type}/versions/{version}/builds", ctx -> {
            Api.access(ctx);
            ctx.json(s.software().builds(type(ctx.pathParam("type")), ctx.pathParam("version")));
        });

        app.get("/api/software/cache", ctx -> {
            Api.access(ctx).require(Permission.SOFTWARE_VIEW);
            ctx.json(s.software().cached());
        });

        app.post("/api/software/download", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SOFTWARE_MANAGE);
            JsonNode body = Api.body(ctx);
            SoftwareType type = type(Api.required(body, "type"));
            String version = Api.required(body, "version");
            String build = body.path("build").asText("latest");
            JobManager.Job job = s.jobs().submit(type.displayName() + " " + version + " laden", access.username(),
                    reporter -> s.software().ensure(type, version, build, null, reporter));
            s.audit().log(access, "software.download", type + " " + version, build);
            ctx.status(202).json(job);
        });

        app.delete("/api/software/cache", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SOFTWARE_MANAGE);
            SoftwareType type = type(Api.query(ctx, "type"));
            s.software().delete(type, Api.query(ctx, "version"), Api.query(ctx, "build"));
            s.audit().log(access, "software.delete", type + " " + ctx.queryParam("version"), ctx.queryParam("build"));
            ctx.json(Api.ok());
        });

        app.get("/api/software/custom", ctx -> {
            Api.access(ctx);
            ctx.json(s.software().customJars());
        });

        app.post("/api/software/custom", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SOFTWARE_MANAGE);
            UploadedFile file = ctx.uploadedFile("file");
            if (file == null) {
                throw new BadRequestResponse("Keine Datei im Upload");
            }
            String name;
            try (InputStream in = file.content()) {
                name = s.software().saveCustom(file.filename(), in);
            }
            s.audit().log(access, "software.custom.upload", name);
            ctx.status(201).json(Map.of("name", name));
        });

        app.delete("/api/software/custom/{file}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SOFTWARE_MANAGE);
            s.software().deleteCustom(ctx.pathParam("file"));
            s.audit().log(access, "software.custom.delete", ctx.pathParam("file"));
            ctx.json(Api.ok());
        });

        /* ---------------------------------------------------------------- Java */

        app.get("/api/java", ctx -> {
            Api.access(ctx).require(Permission.SOFTWARE_VIEW);
            ctx.json(s.java().list());
        });

        app.post("/api/java/detect", ctx -> {
            Api.access(ctx).require(Permission.SOFTWARE_MANAGE);
            s.java().detect();
            ctx.json(s.java().list());
        });

        app.post("/api/java/path", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SOFTWARE_MANAGE);
            JavaRuntimes.Runtime runtime = s.java().addPath(Api.required(Api.body(ctx), "path"));
            s.audit().log(access, "java.add", runtime.path());
            ctx.json(runtime);
        });

        app.post("/api/java/download", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SOFTWARE_MANAGE);
            int feature = Api.body(ctx).path("feature").asInt();
            if (feature < 8 || feature > 99) {
                throw new BadRequestResponse("Ungültige Java-Version");
            }
            JobManager.Job job = s.jobs().submit("Java " + feature + " laden", access.username(),
                    reporter -> s.java().download(feature, reporter));
            s.audit().log(access, "java.download", "Java " + feature);
            ctx.status(202).json(job);
        });

        app.delete("/api/java/{id}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.SOFTWARE_MANAGE);
            s.java().remove(ctx.pathParam("id"));
            s.audit().log(access, "java.remove", ctx.pathParam("id"));
            ctx.json(Api.ok());
        });
    }
}
