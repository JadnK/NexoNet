package de.jadenk.nexonet.node.web;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.backup.BackupStore;
import de.jadenk.nexonet.node.backup.BackupSchedule;
import de.jadenk.nexonet.node.backup.BackupScheduler;
import de.jadenk.nexonet.node.backup.DatabaseBackup;
import de.jadenk.nexonet.node.backup.DynamicBackup;
import de.jadenk.nexonet.node.backup.DynamicRestore;
import de.jadenk.nexonet.node.backup.ImportService;
import de.jadenk.nexonet.node.backup.NexoNetExport;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.backup.StaticBackupRestore;
import de.jadenk.nexonet.node.cluster.LocalNodeHandle;
import de.jadenk.nexonet.node.cluster.RemoteNodeHandle;
import de.jadenk.nexonet.node.service.ServiceState;
import io.javalin.Javalin;

import java.io.IOException;

final class BackupRoutes {
    private final HeadServices s;
    private final BackupStore store;
    private final DatabaseBackup databaseBackup;
    private final DynamicBackup dynamicBackup;
    private final DynamicRestore dynamicRestore;
    private final NexoNetExport export;
    private final ImportService imports;
    private final BackupScheduler scheduler;

    BackupRoutes(HeadServices s) {
        this.s = s;
        this.store = new BackupStore(s.dataDir().resolve("backup"));
        this.databaseBackup = new DatabaseBackup(s.dataDir().resolve("backup"), s.db());
        this.dynamicBackup = new DynamicBackup(s);
        this.dynamicRestore = new DynamicRestore(s, new BackupStore(s.dataDir().resolve("backup").resolve(".dynamic")));
        this.export = new NexoNetExport(s);
        this.imports = new ImportService(s);
        this.scheduler = new BackupScheduler(s, store, dynamicBackup);
    }

    void start() {
        scheduler.start();
        s.services().setRestartBackup(new de.jadenk.nexonet.node.backup.RestartBackup(s, store, dynamicBackup));
        // imported files of a worker arrive before anything of them starts there
        s.services().setStartGuard(imports::blocked);
        s.nodes().onConnect(node -> {
            if (imports.waitingFor(node)) {
                deliverJob(node, "system");
            }
        });
    }

    private de.jadenk.nexonet.node.jobs.JobManager.Job deliverJob(String node, String user) {
        return s.jobs().submit("Import-Daten an " + node + " zustellen", user, reporter -> {
            var delivered = imports.deliver(node, step -> reporter.progress(-1, step));
            s.audit().system("import.deliver", node, String.join(", ", delivered));
            reporter.progress(1, "Zugestellt: " + String.join(", ", delivered));
        });
    }

    void stop() { scheduler.stop(); }

    /*
     * backup.manage is a global right, but a backup holds every file of a task: someone limited to some tasks
     * (Zugriff pro Benutzer) only sees and handles backups of those. The SQLite backup holds password hashes,
     * 2FA secrets and access data of the whole network, so it needs a user without any limit.
     */
    private static boolean inside(AccessContext access, String task) {
        return access.permissions().withinLimit(Permission.Scope.TASK, task);
    }

    private static void requireTask(AccessContext access, String task) {
        access.require(Permission.BACKUP_MANAGE);
        if (!inside(access, task)) {
            throw new io.javalin.http.NotFoundResponse("Nicht gefunden");
        }
    }

    private static void requireUnlimited(AccessContext access) {
        access.require(Permission.BACKUP_MANAGE);
        if (access.permissions().limited()) {
            throw new io.javalin.http.ForbiddenResponse("Datenbank-Backups und Exporte enthalten Zugangsdaten des ganzen "
                    + "Netzwerks – nur für Benutzer ohne Zugriffsbeschränkung");
        }
    }

    /** The task a static service belongs to (also for backups of services that no longer exist). */
    private String taskOf(String service) {
        return s.services().findAny(service).map(info -> info.task).orElse(service.replaceFirst("-\\d+$", ""));
    }

    void register(Javalin app) {
        app.get("/api/dynamic-backups", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            ctx.json(dynamicBackup.list().stream().filter(entry -> inside(access, entry.service())).toList());
        });

        app.get("/api/dynamic-backups/tasks", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            ctx.json(s.tasks().list().stream().filter(task -> !task.staticServices && inside(access, task.name))
                    .map(task -> java.util.Map.of("name", task.name, "enabled", task.enabled,
                            "running", s.services().byTask(task.name).size())).toList());
        });

        app.post("/api/dynamic-backups", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            String name = Api.required(Api.body(ctx), "task");
            requireTask(access, name);
            var job = s.jobs().submit("Backup dynamischer Task " + name, access.username(), reporter -> {
                reporter.progress(-1, "Templates und dauerhafte Task-Dateien werden gesichert");
                var archive = dynamicBackup.create(name);
                s.audit().log(access, "backup.dynamic.create", name, archive.getFileName().toString());
                reporter.progress(1, "Dynamisches Task-Backup erstellt");
            });
            ctx.status(202).json(job);
        });

        app.get("/api/dynamic-backups/{task}/{file}", ctx -> {
            var access = Api.access(ctx);
            String task = ctx.pathParam("task");
            String file = ctx.pathParam("file");
            requireTask(access, task);
            var input = dynamicBackup.open(task, file);
            s.audit().log(access, "backup.dynamic.download", task, file);
            ctx.header("Cache-Control", "no-store");
            ctx.header("Content-Disposition", "attachment; filename=\"dynamic-" + task + "-" + file + "\"");
            ctx.contentType("application/zip");
            ctx.result(input);
        });

        app.get("/api/dynamic-backups/{task}/{file}/plan", ctx -> {
            var access = Api.access(ctx);
            String task = ctx.pathParam("task");
            requireTask(access, task);
            ctx.json(dynamicRestore.plan(task, ctx.pathParam("file")));
        });

        app.post("/api/dynamic-backups/{task}/{file}/restore", ctx -> {
            var access = Api.access(ctx);
            String task = ctx.pathParam("task");
            String file = ctx.pathParam("file");
            requireTask(access, task);
            var body = Api.body(ctx);
            java.util.List<String> templates = new java.util.ArrayList<>();
            body.path("templates").forEach(n -> templates.add(n.asText()));
            java.util.List<String> skipNodes = new java.util.ArrayList<>();
            body.path("skipNodes").forEach(n -> skipNodes.add(n.asText()));
            dynamicRestore.plan(task, file); // a broken or foreign archive fails here, before a job is queued
            var job = s.jobs().submit("Wiederherstellung dynamischer Task " + task, access.username(), reporter -> {
                var result = dynamicRestore.restore(task, file, new DynamicRestore.Choice(templates, skipNodes),
                        step -> reporter.progress(-1, step));
                s.audit().log(access, "backup.dynamic.restore", task, file + "; " + String.join(", ", result.restored())
                        + (result.skippedNodes().isEmpty() ? "" : "; ausgelassen: " + String.join(", ", result.skippedNodes()))
                        + "; bisherige Dateien: " + result.previous());
                StringBuilder done = new StringBuilder("Wiederhergestellt: ").append(String.join(", ", result.restored()));
                if (!result.skippedNodes().isEmpty()) {
                    done.append(". Ausgelassen: ").append(String.join(", ", result.skippedNodes()));
                }
                result.previous().forEach((part, path) -> done.append(". ").append(part).append(" vorher: ").append(path));
                result.warnings().forEach(w -> done.append(". Achtung: ").append(w));
                done.append(". Der Task ist deaktiviert – aktiviere ihn, wenn alles passt.");
                reporter.progress(1, done.toString());
            });
            ctx.status(202).json(job);
        });

        /* ---------------- complete export */

        app.post("/api/export", ctx -> {
            var access = Api.access(ctx);
            requireUnlimited(access);
            access.require(Permission.SETTINGS_MANAGE);
            var body = Api.body(ctx);
            java.util.List<String> excludeNodes = new java.util.ArrayList<>();
            body.path("excludeNodes").forEach(n -> excludeNodes.add(n.asText()));
            var options = new NexoNetExport.Options(excludeNodes, body.path("excludeExternalDatabase").asBoolean(false),
                    body.path("stopServices").asBoolean(false));
            var job = s.jobs().submit("Vollständiger NexoNet-Export", access.username(), reporter -> {
                var archive = export.create(options, step -> reporter.progress(-1, step));
                s.audit().log(access, "export.create", archive.getFileName().toString(),
                        (excludeNodes.isEmpty() ? "" : "ohne Nodes " + String.join(", ", excludeNodes) + "; ")
                                + (options.excludeExternalDatabase() ? "externe Datenbank nicht enthalten" : ""));
                reporter.progress(1, "Export erstellt – herunterladen unter Backups → Export");
            });
            ctx.status(202).json(job);
        });

        app.get("/api/export", ctx -> {
            var access = Api.access(ctx);
            requireUnlimited(access);
            access.require(Permission.SETTINGS_MANAGE);
            java.util.Map<String, Object> info = new java.util.LinkedHashMap<>();
            info.put("exports", export.list());
            info.put("running", s.services().list().stream().map(i -> i.name).sorted().toList());
            info.put("nodes", s.nodes().views().stream().map(v -> java.util.Map.of("name", v.name(), "connected", v.connected()))
                    .toList());
            info.put("netdb", s.netdb() == null ? "OFF" : s.netdb().mode().name());
            info.put("locked", s.services().everythingLocked());
            ctx.json(info);
        });

        app.get("/api/export/{file}", ctx -> {
            var access = Api.access(ctx);
            requireUnlimited(access);
            access.require(Permission.SETTINGS_MANAGE);
            String file = ctx.pathParam("file");
            var input = export.open(file);
            s.audit().log(access, "export.download", file, null);
            ctx.header("Cache-Control", "no-store");
            ctx.header("Content-Disposition", "attachment; filename=\"nexonet-export-" + file + "\"");
            ctx.contentType("application/zip");
            ctx.result(input);
        });

        /* ---------------- import: only into a fresh installation, with the setup code */

        app.get("/api/setup/import", ctx -> ctx.json(java.util.Map.of(
                "available", s.users().countUsers() == 0,
                "failed", ImportService.failure(s.dataDir()))));

        app.post("/api/setup/import", ctx -> {
            if (s.users().countUsers() > 0) {
                throw new io.javalin.http.ConflictResponse("Import ist nur in einer neuen Installation möglich – hier gibt es schon Benutzer");
            }
            String expected = s.setup().token();
            String given = java.util.Objects.requireNonNullElse(ctx.header("X-Setup-Token"), "")
                    .toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
            if (expected == null || !de.jadenk.nexonet.node.util.Ids.constantTimeEquals(expected.replace("-", ""), given)) {
                s.audit().anonymous("", Api.ip(ctx, s.config()), "setup.import.failed", "Falscher Setup-Code");
                throw new io.javalin.http.ForbiddenResponse("Der Setup-Code stimmt nicht. Er steht in der Konsole der Node und in setup-token.txt.");
            }
            NexoNetExport.Manifest manifest;
            try (var body = ctx.req().getInputStream()) {
                manifest = ImportService.stage(s.dataDir(), body);
            } catch (java.io.IOException e) {
                throw new io.javalin.http.BadRequestResponse("Import abgelehnt: " + e.getMessage());
            }
            s.audit().anonymous("", Api.ip(ctx, s.config()), "setup.import",
                    "Export von NexoNet " + manifest.version() + " (Head " + manifest.head() + ") geprüft, wird beim Neustart angewendet");
            ctx.json(java.util.Map.of("version", manifest.version(), "head", manifest.head(),
                    "exportedAt", manifest.createdAt(), "restarting", true));
            s.updater().restartNow(1500);
        });

        app.get("/api/import", ctx -> {
            requireUnlimited(Api.access(ctx));
            ctx.json(imports.status());
        });

        app.post("/api/import/nodes/{node}/deliver", ctx -> {
            var access = Api.access(ctx);
            requireUnlimited(access);
            ctx.status(202).json(deliverJob(ctx.pathParam("node"), access.username()));
        });

        app.post("/api/import/nodes/{node}/discard", ctx -> {
            var access = Api.access(ctx);
            requireUnlimited(access);
            String node = ctx.pathParam("node");
            imports.discard(node);
            s.audit().log(access, "import.discard", node, "Import-Daten der Node verworfen");
            ctx.json(imports.status());
        });

        app.post("/api/import/netdb/restore", ctx -> {
            var access = Api.access(ctx);
            requireUnlimited(access);
            access.require(Permission.DATABASE_MANAGE);
            var job = s.jobs().submit("Netzwerk-Datenbank aus dem Import einspielen", access.username(), reporter -> {
                reporter.progress(-1, "Container wird geprüft, Dumps werden eingespielt");
                var names = imports.restoreNetdb();
                s.audit().log(access, "import.netdb", String.join(", ", names), null);
                reporter.progress(1, "Eingespielt: " + String.join(", ", names));
            });
            ctx.status(202).json(job);
        });

        app.post("/api/import/netdb/discard", ctx -> {
            var access = Api.access(ctx);
            requireUnlimited(access);
            access.require(Permission.DATABASE_MANAGE);
            imports.discardNetdb();
            s.audit().log(access, "import.netdb.discard", "netdb", "Datenbank-Dumps aus dem Import verworfen");
            ctx.json(imports.status());
        });

        app.get("/api/database-backups", ctx -> {
            requireUnlimited(Api.access(ctx));
            ctx.json(databaseBackup.list());
        });

        app.post("/api/database-backups", ctx -> {
            var access = Api.access(ctx);
            requireUnlimited(access);
            var job = s.jobs().submit("Backup NexoNet-Datenbank", access.username(), reporter -> {
                reporter.progress(-1, "SQLite-Snapshot wird erstellt und geprüft");
                var archive = databaseBackup.create();
                s.audit().log(access, "backup.database.create", "nexonet.db", archive.getFileName().toString());
                reporter.progress(1, "Datenbank-Backup erstellt (kein vollständiges NexoNet-Backup)");
            });
            ctx.status(202).json(job);
        });

        app.get("/api/database-backups/{file}", ctx -> {
            var access = Api.access(ctx);
            requireUnlimited(access);
            String file = ctx.pathParam("file");
            var input = databaseBackup.open(file);
            s.audit().log(access, "backup.database.download", "nexonet.db", file);
            ctx.header("Cache-Control", "no-store");
            ctx.header("Content-Disposition", "attachment; filename=\"nexonet-database-" + file + "\"");
            ctx.contentType("application/zip");
            ctx.result(input);
        });

        app.get("/api/backups/schedules", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            ctx.json(s.tasks().list().stream().filter(task -> inside(access, task.name)).map(task ->
                    java.util.Map.of("task", task.name, "config", scheduler.schedule(task.name),
                            "status", task.staticServices ? s.services().staticData(task.name).keySet().stream().collect(
                                    java.util.stream.Collectors.toMap(name -> name,
                                            name -> s.settings().get(BackupScheduler.statusKey(name))))
                                    : java.util.Map.of(task.name, s.settings().get(BackupScheduler.statusKey("dynamic:" + task.name))))).toList());
        });

        app.put("/api/backups/schedules/{task}", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            var task = s.tasks().find(ctx.pathParam("task"))
                    .orElseThrow(() -> new io.javalin.http.NotFoundResponse("Task nicht gefunden"));
            requireTask(access, task.name);
            BackupSchedule schedule = Api.body(ctx, BackupSchedule.class);
            schedule.validate();
            s.settings().set(BackupScheduler.configKey(task.name), de.jadenk.nexonet.node.util.Json.write(schedule));
            s.audit().log(access, "backup.schedule", task.name, de.jadenk.nexonet.node.util.Json.write(schedule));
            ctx.json(schedule);
        });

        app.get("/api/backups", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            ctx.json(store.list().stream().filter(entry -> inside(access, taskOf(entry.service()))).toList());
        });

        app.get("/api/backups/candidates", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            ctx.json(s.services().listWithStopped().stream()
                    .filter(info -> info.staticService && info.state == ServiceState.STOPPED && info.held)
                    .filter(info -> inside(access, info.task))
                    .filter(info -> s.nodes().handle(info.node).map(node -> node.connected()).orElse(false))
                    .map(info -> java.util.Map.of("name", info.name, "local",
                            s.nodes().handle(info.node).map(node -> node.local()).orElse(false))).toList());
        });

        app.post("/api/backups", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            String name = Api.required(Api.body(ctx), "service");
            requireTask(access, taskOf(name));
            var job = s.jobs().submit("Backup " + name, access.username(), reporter ->
                    s.services().withStoppedStaticBackup(name, (node, info) -> {
                        reporter.progress(-1, "Backup wird erstellt und geprüft");
                        var archive = node instanceof LocalNodeHandle local
                                ? store.create(info.name, local.host().files(info.name).root(), 5)
                                : store.createRemote(info.name, node, 5);
                        s.audit().log(access, "backup.create", info.name, archive.getFileName().toString());
                        reporter.progress(1, "Backup erstellt");
                    }));
            ctx.status(202).json(job);
        });

        app.get("/api/backups/{service}/{file}", ctx -> {
            var access = Api.access(ctx);
            String service = ctx.pathParam("service");
            String file = ctx.pathParam("file");
            requireTask(access, taskOf(service));
            var input = store.open(service, file);
            s.audit().log(access, "backup.download", service, file);
            ctx.header("Cache-Control", "no-store");
            ctx.header("Content-Disposition", "attachment; filename=\"" + service + "-" + file + "\"");
            ctx.contentType("application/zip");
            ctx.result(input);
        });

        app.post("/api/backups/{service}/{file}/restore", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            String name = ctx.pathParam("service");
            String file = ctx.pathParam("file");
            requireTask(access, taskOf(name));
            var job = s.jobs().submit("Backup wiederherstellen " + name, access.username(), reporter ->
                    s.services().withStoppedStaticBackup(name, (node, info) -> {
                        reporter.progress(-1, "Backup wird geprüft und wiederhergestellt");
                        String previous;
                        if (node instanceof LocalNodeHandle local) {
                            previous = StaticBackupRestore.restore(store, info.name, file,
                                    local.host().files(info.name).root()).toString();
                        } else if (node instanceof RemoteNodeHandle remote) {
                            String[] result = new String[1];
                            s.cluster().withBackupDownload(node.name(), store.open(info.name, file),
                                    token -> result[0] = remote.restoreBackup(info.name, token));
                            previous = result[0];
                        } else {
                            throw new IOException("Unbekannter Node-Typ");
                        }
                        s.audit().log(access, "backup.restore", info.name, file + "; bisherige Dateien: " + previous);
                        reporter.progress(1, "Wiederhergestellt; bisherige Dateien: " + previous);
                    }));
            ctx.status(202).json(job);
        });
    }
}
