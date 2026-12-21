package de.jadenk.nexonet.node.web;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.template.TemplateService;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;

import java.util.List;
import java.util.Map;

/** Templates: folders copied into services. File manager and plugin management. */
final class TemplateRoutes {

    private final HeadServices s;

    TemplateRoutes(HeadServices services) {
        this.s = services;
    }

    void register(Javalin app) {
        app.get("/api/templates", ctx -> {
            AccessContext access = Api.access(ctx);
            List<Map<String, Object>> result = s.templates().list().stream()
                    .filter(t -> access.can(Permission.TEMPLATES_VIEW, t.name()))
                    .map(t -> Map.<String, Object>of("name", t.name(), "size", t.size(), "files", t.files(),
                            "plugins", t.plugins(), "modified", t.modified(),
                            "usedBy", s.tasks().list().stream()
                                    .filter(task -> access.can(Permission.TASKS_VIEW, task.name))
                                    .filter(task -> task.effectiveTemplates().stream().anyMatch(name -> name.equalsIgnoreCase(t.name())))
                                    .map(task -> task.name).toList()))
                    .toList();
            ctx.json(result);
        });

        app.post("/api/templates", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.TEMPLATES_MANAGE);
            String name = Api.required(Api.body(ctx), "name");
            s.templates().create(name);
            s.audit().log(access, "template.create", name);
            ctx.status(201).json(Api.ok());
        });

        app.delete("/api/templates/{name}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.TEMPLATES_MANAGE);
            String name = ctx.pathParam("name");
            if (!s.templates().exists(name) || !access.permissions().withinLimit(Permission.Scope.TEMPLATE, name)) {
                throw new NotFoundResponse("Template nicht gefunden");
            }
            if (name.equalsIgnoreCase(TemplateService.GLOBAL_SERVER) || name.equalsIgnoreCase(TemplateService.GLOBAL_PROXY)) {
                throw new BadRequestResponse("Globale Standard-Templates können nicht gelöscht werden");
            }
            List<String> users = s.tasks().list().stream()
                    .filter(t -> t.templates.stream().anyMatch(template -> template.equalsIgnoreCase(name))
                            || t.effectiveTemplates().stream().anyMatch(template -> template.equalsIgnoreCase(name)))
                    .map(t -> t.name).toList();
            if (!users.isEmpty()) {
                throw new BadRequestResponse("Template wird noch genutzt von: " + String.join(", ", users));
            }
            s.templates().delete(name);
            s.audit().log(access, "template.delete", name);
            ctx.json(Api.ok());
        });

        FileRoutes.register(app, "/api/templates/{name}", new FileRoutes.Resolver() {
            @Override
            public FileRoutes.Target resolve(Context ctx, AccessContext access, FileRoutes.Mode mode) {
                String name = ctx.pathParam("name");
                if (!s.templates().exists(name) || !access.can(Permission.TEMPLATES_VIEW, name)) {
                    throw new NotFoundResponse("Template nicht gefunden");
                }
                switch (mode) {
                    case READ -> {
                    }
                    case WRITE -> access.require(Permission.TEMPLATES_EDIT, name);
                    case PLUGINS -> access.require(Permission.TEMPLATES_PLUGINS, name);
                }
                return FileRoutes.local(s.templates().fs(name));
            }

            @Override
            public String label(Context ctx) {
                return ctx.pathParam("name");
            }
        }, s.audit(), "template");
    }
}
