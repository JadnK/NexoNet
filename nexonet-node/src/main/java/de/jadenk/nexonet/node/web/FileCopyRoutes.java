package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Copies selected files and folders from a server or template into another server or template.
 * Small copies finish within the request, larger ones run as a background job.
 */
final class FileCopyRoutes {

    /** Copies up to this size are done right away, so the file manager can refresh immediately. */
    static final int DIRECT_FILES = 300;
    static final long DIRECT_BYTES = 64L * 1024 * 1024;

    private final HeadServices s;
    private final Map<String, FileRoutes.Resolver> kinds;

    FileCopyRoutes(HeadServices services, Map<String, FileRoutes.Resolver> kinds) {
        this.s = services;
        this.kinds = kinds;
    }

    private FileRoutes.Resolver kind(JsonNode node, String field) {
        FileRoutes.Resolver resolver = kinds.get(node.path("kind").asText(""));
        if (resolver == null || node.path("name").asText("").isBlank()) {
            throw new BadRequestResponse("Ungültiges " + field + ": template oder service mit Namen angeben");
        }
        return resolver;
    }

    private static String label(JsonNode node) {
        return (node.path("kind").asText().equals("template") ? "Template " : "Server ") + node.path("name").asText();
    }

    void register(Javalin app) {
        app.post("/api/files/copy", ctx -> {
            AccessContext access = Api.access(ctx);
            JsonNode body = Api.body(ctx);
            JsonNode from = body.path("source");
            JsonNode to = body.path("target");
            FileRoutes.Resolver sourceKind = kind(from, "source");
            FileRoutes.Resolver targetKind = kind(to, "target");
            String sourceName = from.path("name").asText();
            String targetName = to.path("name").asText();

            List<String> paths = new ArrayList<>();
            body.path("paths").forEach(p -> paths.add(p.asText()));
            String dir = FileCopy.cleanDir(body.path("dir").asText(""));
            boolean overwrite = body.path("overwrite").asBoolean(false);
            boolean same = sourceKind == targetKind && sourceName.equalsIgnoreCase(targetName);

            FileRoutes.Target source = sourceKind.resolve(sourceName, access, FileRoutes.Mode.READ);
            FileRoutes.Target target = targetKind.resolve(targetName, access, FileRoutes.Mode.WRITE);
            FileCopy.Plan plan = FileCopy.plan(source, paths, dir, same);
            if (plan.jars()) {
                // plugins are code that runs on the server: same rule as uploading a jar
                targetKind.resolve(targetName, access, FileRoutes.Mode.PLUGINS);
            }

            String what = paths.size() == 1 ? FileCopy.name(paths.get(0)) : paths.size() + " Einträge";
            String detail = label(from) + ": " + String.join(", ", paths) + " → " + label(to) + "/" + dir;
            if (plan.files() <= DIRECT_FILES && plan.bytes() <= DIRECT_BYTES) {
                FileCopy.Result result = FileCopy.run(plan, source, target, overwrite, JobManager.Reporter.NONE);
                s.audit().log(access, "files.copy", targetName, detail);
                ctx.json(Json.object().put("ok", true).put("copied", result.copied())
                        .put("skipped", result.skipped()).put("folders", result.folders()));
                return;
            }
            var job = s.jobs().submit(what + " nach " + label(to) + " kopieren", access.username(), reporter -> {
                reporter.progress(0, plan.files() + " Dateien");
                FileCopy.Result result = FileCopy.run(plan, source, target, overwrite, reporter);
                s.audit().log(access, "files.copy", targetName, detail);
                reporter.progress(1, result.copied() + " kopiert"
                        + (result.skipped() > 0 ? ", " + result.skipped() + " übersprungen" : ""));
            });
            ctx.status(202).json(Json.object().put("ok", true).put("job", job.id).put("files", plan.files()));
        });
    }
}
