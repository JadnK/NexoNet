package de.jadenk.nexonet.node.web;

import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.service.ServiceState;
import de.jadenk.nexonet.node.task.Environment;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.template.TemplateService;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.NotFoundResponse;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Tasks (service groups): create, configure, maintenance, delete. */
final class TaskRoutes {

    private final HeadServices s;

    TaskRoutes(HeadServices services) {
        this.s = services;
    }

    private ObjectNode view(ServiceTask task) {
        ObjectNode node = (ObjectNode) Json.toTree(task);
        List<ServiceInfo> services = s.services().byTask(task.name);
        node.put("servicesTotal", services.size());
        node.put("servicesRunning", services.stream().filter(i -> i.state == ServiceState.RUNNING).count());
        node.put("onlinePlayers", services.stream().mapToInt(i -> i.onlinePlayers).sum());
        node.put("status", s.services().taskStatus().get(task.name));
        return node;
    }

    /** Settings that need a right beyond tasks.edit, with the names the panel shows. */
    static final Map<Permission, Map<String, String>> LOCKED_FIELDS = Map.of(
            Permission.TASKS_EDIT, fields("maintenance", "Wartung", "enabled", "Automatisch starten", "whitelist", "Whitelist",
                    "fallback", "Lobby (Fallback)", "fallbackPriority", "Lobby-Priorität"),
            Permission.TASKS_RESOURCES, fields("memoryMb", "Arbeitsspeicher", "minOnline", "Mindestanzahl",
                    "maxOnline", "Höchstanzahl", "maxPlayers", "Spieler pro Service", "startPort", "Start-Port",
                    "nodes", "Nodes", "startOrder", "Startreihenfolge", "autoScale", "Auto-Scale",
                    "autoRestart", "Automatischer Neustart"),
            Permission.TASKS_SOFTWARE, fields("environment", "Art", "version", "Version", "customJar", "Eigene Jar"),
            Permission.TASKS_BUILD, fields("build", "Build"),
            Permission.TASKS_JAVA, fields("javaRuntime", "Java", "jvmPreset", "JVM-Voreinstellung",
                    "jvmFlags", "JVM-Flags", "processArgs", "Programm-Argumente", "environmentVariables", "Umgebungsvariablen"),
            Permission.TASKS_ADVANCED, fields("templates", "Templates", "persistentPaths", "Dauerhafte Pfade",
                    "staticServices", "Statische Services", "standalone", "Ohne Proxy", "networkFeatures",
                    "Netzwerk-Funktionen", "apiPermissions", "Plugin-API", "databaseAccess", "Datenbank-Zugang"));

    private static Map<String, String> fields(String... pairs) {
        Map<String, String> map = new java.util.LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    /** Every right that lets someone open a task for editing; each one only covers its own fields. */
    static final List<Permission> EDIT_RIGHTS = List.of(Permission.TASKS_EDIT, Permission.TASKS_RESOURCES,
            Permission.TASKS_SOFTWARE, Permission.TASKS_BUILD, Permission.TASKS_JAVA, Permission.TASKS_ADVANCED,
            Permission.TASKS_CATEGORY);

    static boolean canEditSomething(AccessContext access, String task) {
        return EDIT_RIGHTS.stream().anyMatch(p -> access.can(p, task));
    }

    /** Refuses changes to settings the caller may not touch, naming them and the missing right. */
    static void requireFieldRights(AccessContext access, ServiceTask existing, ServiceTask update) {
        com.fasterxml.jackson.databind.JsonNode before = Json.toTree(existing);
        com.fasterxml.jackson.databind.JsonNode after = Json.toTree(update);
        boolean versionChanged = !java.util.Objects.equals(before.get("version"), after.get("version"));
        // a field no group knows (a newer setting) counts as basic setting, so nothing slips through unchecked
        java.util.Set<String> known = new java.util.HashSet<>(List.of("name", "category"));
        LOCKED_FIELDS.values().forEach(group -> known.addAll(group.keySet()));
        Map<Permission, Map<String, String>> groups = new java.util.LinkedHashMap<>(LOCKED_FIELDS);
        Map<String, String> others = new java.util.LinkedHashMap<>(LOCKED_FIELDS.get(Permission.TASKS_EDIT));
        after.fieldNames().forEachRemaining(field -> {
            if (!known.contains(field)) {
                others.put(field, field);
            }
        });
        groups.put(Permission.TASKS_EDIT, others);
        for (Map.Entry<Permission, Map<String, String>> group : groups.entrySet()) {
            if (access.can(group.getKey(), existing.name)) {
                continue;
            }
            List<String> changed = new java.util.ArrayList<>();
            group.getValue().forEach((field, label) -> {
                if (java.util.Objects.equals(before.get(field), after.get(field))) {
                    return;
                }
                // a new version brings its own builds: back to "latest" is part of changing the version
                if (field.equals("build") && versionChanged && "latest".equals(after.path("build").asText())) {
                    return;
                }
                changed.add(label);
            });
            if (!changed.isEmpty()) {
                throw new io.javalin.http.ForbiddenResponse(String.join(", ", changed) + " darfst du nicht ändern (fehlendes Recht "
                        + group.getKey().key() + ")");
            }
        }
    }

    /** tasks.manage is a global right; someone limited to some tasks still only touches those. */
    private static void requireInside(AccessContext access, String task) {
        if (!access.permissions().withinLimit(Permission.Scope.TASK, task)) {
            throw new NotFoundResponse("Task nicht gefunden");
        }
    }

    private ServiceTask task(String name) {
        return s.tasks().find(name).orElseThrow(() -> new NotFoundResponse("Task nicht gefunden"));
    }

    void register(Javalin app) {
        app.get("/api/environments", ctx -> ctx.json(Arrays.stream(Environment.values()).map(e -> Map.of(
                "id", e.name(), "name", e.displayName(), "proxy", e.proxy(), "bridge", e.bridge(),
                "software", e.software().name())).toList()));

        app.get("/api/tasks", ctx -> {
            AccessContext access = Api.access(ctx);
            ctx.json(s.tasks().list().stream()
                    .filter(t -> access.can(Permission.TASKS_VIEW, t.name) || access.can(Permission.SERVICES_VIEW, t.name))
                    .map(this::view).toList());
        });

        app.get("/api/tasks/{name}", ctx -> {
            AccessContext access = Api.access(ctx);
            ServiceTask task = task(ctx.pathParam("name"));
            access.require(Permission.TASKS_VIEW, task.name);
            ctx.json(view(task));
        });

        app.post("/api/tasks", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.TASKS_MANAGE);
            ServiceTask task = Api.body(ctx, ServiceTask.class);
            if (task.templates == null || task.templates.isEmpty()) {
                ServiceTask defaults = ServiceTask.defaults(task.name, task.environment == null ? Environment.PAPER : task.environment);
                task.templates = defaults.templates;
            }
            task.validate();
            if (!access.permissions().limitAllows(task.name, task.category)) {
                throw new io.javalin.http.ForbiddenResponse("Du darfst nur Tasks in deinem Bereich anlegen: "
                        + String.join(", ", access.permissions().limit()));
            }
            for (String template : task.templates) {
                if (template.equals(task.name) || template.equals(TemplateService.GLOBAL_SERVER)
                        || template.equals(TemplateService.GLOBAL_PROXY)) {
                    s.templates().createIfMissing(template);
                }
            }
            s.tasks().create(task);
            s.audit().log(access, "task.create", task.name, task.environment + " " + task.version
                    + (task.category.isEmpty() ? "" : " · Kategorie " + task.category));
            ctx.status(201).json(view(task));
        });

        app.put("/api/tasks/{name}", ctx -> {
            AccessContext access = Api.access(ctx);
            ServiceTask existing = task(ctx.pathParam("name"));
            if (!canEditSomething(access, existing.name)) {
                access.require(Permission.TASKS_EDIT, existing.name); // throws with the usual message
            }
            ServiceTask update = Api.body(ctx, ServiceTask.class);
            update.name = existing.name;
            try {
                update.validate(); // normalized like the stored task, so untouched fields compare equal
            } catch (IllegalArgumentException e) {
                throw new BadRequestResponse(e.getMessage());
            }
            requireFieldRights(access, existing, update);
            String oldCategory = existing.category == null ? "" : existing.category;
            String newCategory = update.category == null ? "" : update.category.trim();
            if (!oldCategory.equalsIgnoreCase(newCategory)) {
                // the category decides who sees the task: tasks.category for this task, or tasks.manage
                if (!access.can(Permission.TASKS_CATEGORY, existing.name) && !access.can(Permission.TASKS_MANAGE)) {
                    throw new io.javalin.http.ForbiddenResponse("Kategorie darfst du nicht ändern (fehlendes Recht tasks.category)");
                }
                if (!access.permissions().limitAllows(existing.name, newCategory)) {
                    throw new io.javalin.http.ForbiddenResponse("Damit läge der Task außerhalb deines Bereichs");
                }
            }
            ServiceTask saved = s.tasks().update(existing.name, update);
            s.services().updatePersistentPaths(saved);
            s.audit().log(access, "task.update", saved.name);
            ctx.json(view(saved));
        });

        app.post("/api/tasks/{name}/maintenance", ctx -> {
            AccessContext access = Api.access(ctx);
            ServiceTask existing = task(ctx.pathParam("name"));
            access.require(Permission.TASKS_EDIT, existing.name);
            boolean enabled = Api.body(ctx).path("enabled").asBoolean();
            s.tasks().setMaintenance(existing.name, enabled);
            s.audit().log(access, enabled ? "task.maintenance.on" : "task.maintenance.off", existing.name);
            s.notifier().send(de.jadenk.nexonet.node.notify.Notifier.Kind.MAINTENANCE,
                    existing.name + (enabled ? ": Wartung an" : ": Wartung aus"),
                    (existing.environment.proxy() ? "Das ganze Netzwerk" : "Alle Server von " + existing.name)
                            + (enabled ? " – Spieler ohne Bypass wurden in die Lobby geschickt bzw. gekickt." : " sind wieder offen.")
                            + " · von " + access.username());
            ctx.json(view(task(existing.name)));
        });

        app.post("/api/tasks/{name}/enabled", ctx -> {
            AccessContext access = Api.access(ctx);
            ServiceTask existing = task(ctx.pathParam("name"));
            access.require(Permission.TASKS_EDIT, existing.name);
            boolean enabled = Api.body(ctx).path("enabled").asBoolean();
            s.tasks().setEnabled(existing.name, enabled);
            s.audit().log(access, enabled ? "task.enable" : "task.disable", existing.name);
            ctx.json(view(task(existing.name)));
        });

        app.get("/api/tasks/{name}/static", ctx -> {
            AccessContext access = Api.access(ctx);
            ServiceTask task = task(ctx.pathParam("name"));
            access.require(Permission.SERVICES_VIEW, task.name);
            ctx.json(s.services().staticData(task.name));
        });

        app.delete("/api/tasks/{name}/static/{service}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.TASKS_MANAGE);
            ServiceTask task = task(ctx.pathParam("name"));
            requireInside(access, task.name);
            String service = ctx.pathParam("service");
            if (!service.toLowerCase(Locale.ROOT).startsWith(task.name.toLowerCase(Locale.ROOT) + "-")) {
                throw new BadRequestResponse("Der Service gehört nicht zu diesem Task");
            }
            s.services().deleteStaticData(service);
            s.audit().log(access, "service.deleteData", service);
            ctx.json(Api.ok());
        });

        app.delete("/api/tasks/{name}", ctx -> {
            AccessContext access = Api.access(ctx);
            access.require(Permission.TASKS_MANAGE);
            ServiceTask existing = task(ctx.pathParam("name"));
            requireInside(access, existing.name);
            s.tasks().delete(existing.name);
            s.services().stopTask(existing.name);
            s.audit().log(access, "task.delete", existing.name);
            ctx.json(Api.ok());
        });
    }
}
