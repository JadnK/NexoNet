package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.marketplace.MarketplaceService;
import de.jadenk.nexonet.node.service.ServiceInfo;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.NotFoundResponse;

/** Plugin marketplace: Modrinth, Hangar and SpigotMC. Installs into templates or services. */
final class MarketplaceRoutes {

    private final HeadServices s;

    MarketplaceRoutes(HeadServices services) {
        this.s = services;
    }

    void register(Javalin app) {
        app.get("/api/marketplace/sources", ctx -> {
            Api.access(ctx).require(Permission.MARKETPLACE_USE);
            ctx.json(s.marketplace().sources());
        });

        app.get("/api/marketplace/search", ctx -> {
            Api.access(ctx).require(Permission.MARKETPLACE_USE);
            ctx.json(s.marketplace().search(Api.query(ctx, "source"), ctx.queryParam("q"), ctx.queryParam("platform"),
                    Api.intQuery(ctx, "page", 0)));
        });

        app.get("/api/marketplace/{source}/{id}/versions", ctx -> {
            Api.access(ctx).require(Permission.MARKETPLACE_USE);
            ctx.json(s.marketplace().versions(ctx.pathParam("source"), ctx.pathParam("id"), ctx.queryParam("platform")));
        });

        app.post("/api/marketplace/install", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.MARKETPLACE_USE);
            JsonNode body = Api.body(ctx);
            String source = Api.required(body, "source");
            String projectId = Api.required(body, "projectId");
            String versionId = body.path("versionId").asText(null);
            String platform = body.path("platform").asText("paper");
            String targetType = Api.required(body, "targetType");
            String targetName = Api.required(body, "targetName");

            MarketplaceService.PluginTarget target;
            if (targetType.equals("template")) {
                if (!s.templates().exists(targetName)) {
                    throw new NotFoundResponse("Template nicht gefunden");
                }
                access.require(Permission.TEMPLATES_PLUGINS, targetName);
                target = (file, data) -> s.templates().fs(targetName).write("plugins/" + file, data);
            } else if (targetType.equals("service")) {
                ServiceInfo info = s.services().find(targetName).orElseThrow(() -> new NotFoundResponse("Service nicht gefunden"));
                access.require(Permission.SERVICES_PLUGINS, info.task);
                target = (file, data) -> s.services().nodeFor(info.name).writeFile(info.name, "plugins/" + file, data);
            } else {
                throw new BadRequestResponse("Ziel muss 'template' oder 'service' sein");
            }
            JobManager.Job job = s.jobs().submit("Plugin " + projectId + " → " + targetName, access.username(),
                    reporter -> {
                        String file = s.marketplace().install(source, projectId, versionId, platform, target, reporter);
                        s.audit().log(access, "marketplace.install", targetType + ":" + targetName, source + " " + file);
                    });
            ctx.status(202).json(job);
        });
    }
}
