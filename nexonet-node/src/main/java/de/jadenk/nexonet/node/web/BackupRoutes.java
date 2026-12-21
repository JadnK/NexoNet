package de.jadenk.nexonet.node.web;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.backup.BackupStore;
import de.jadenk.nexonet.node.backup.BackupSchedule;
import de.jadenk.nexonet.node.backup.BackupScheduler;
import de.jadenk.nexonet.node.backup.DatabaseBackup;
import de.jadenk.nexonet.node.backup.DynamicBackup;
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
    private final BackupScheduler scheduler;

    BackupRoutes(HeadServices s) {
        this.s = s;
        this.store = new BackupStore(s.dataDir().resolve("backup"));
        this.databaseBackup = new DatabaseBackup(s.dataDir().resolve("backup"), s.db());
        this.dynamicBackup = new DynamicBackup(s);
        this.scheduler = new BackupScheduler(s, store, dynamicBackup);
    }

    void start() { scheduler.start(); }

    void stop() { scheduler.stop(); }

    void register(Javalin app) {
        app.get("/api/dynamic-backups", ctx -> {
            Api.access(ctx).require(Permission.BACKUP_MANAGE);
            ctx.json(dynamicBackup.list());
        });

        app.get("/api/dynamic-backups/tasks", ctx -> {
            Api.access(ctx).require(Permission.BACKUP_MANAGE);
            ctx.json(s.tasks().list().stream().filter(task -> !task.staticServices)
                    .map(task -> java.util.Map.of("name", task.name, "enabled", task.enabled,
                            "running", s.services().byTask(task.name).size())).toList());
        });

        app.post("/api/dynamic-backups", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            String name = Api.required(Api.body(ctx), "task");
            var job = s.jobs().submit("Backup dynamischer Task " + name, access.username(), reporter -> {
                reporter.progress(-1, "Templates und dauerhafte Task-Dateien werden gesichert");
                var archive = dynamicBackup.create(name);
                s.audit().log(access, "backup.dynamic.create", name, archive.getFileName().toString());
                reporter.progress(1, "Dynamisches Task-Backup erstellt");
            });
            ctx.status(202).json(job);
        });

        app.get("/api/dynamic-backups/{task}/{file}", ctx -> {
            Api.access(ctx).require(Permission.BACKUP_MANAGE);
            String task = ctx.pathParam("task");
            String file = ctx.pathParam("file");
            var input = dynamicBackup.open(task, file);
            ctx.header("Cache-Control", "no-store");
            ctx.header("Content-Disposition", "attachment; filename=\"dynamic-" + task + "-" + file + "\"");
            ctx.contentType("application/zip");
            ctx.result(input);
        });

        app.get("/api/database-backups", ctx -> {
            Api.access(ctx).require(Permission.BACKUP_MANAGE);
            ctx.json(databaseBackup.list());
        });

        app.post("/api/database-backups", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            var job = s.jobs().submit("Backup NexoNet-Datenbank", access.username(), reporter -> {
                reporter.progress(-1, "SQLite-Snapshot wird erstellt und geprüft");
                var archive = databaseBackup.create();
                s.audit().log(access, "backup.database.create", "nexonet.db", archive.getFileName().toString());
                reporter.progress(1, "Datenbank-Backup erstellt (kein vollständiges NexoNet-Backup)");
            });
            ctx.status(202).json(job);
        });

        app.get("/api/database-backups/{file}", ctx -> {
            Api.access(ctx).require(Permission.BACKUP_MANAGE);
            String file = ctx.pathParam("file");
            var input = databaseBackup.open(file);
            ctx.header("Cache-Control", "no-store");
            ctx.header("Content-Disposition", "attachment; filename=\"nexonet-database-" + file + "\"");
            ctx.contentType("application/zip");
            ctx.result(input);
        });

        app.get("/api/backups/schedules", ctx -> {
            Api.access(ctx).require(Permission.BACKUP_MANAGE);
            ctx.json(s.tasks().list().stream().map(task ->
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
            BackupSchedule schedule = Api.body(ctx, BackupSchedule.class);
            schedule.validate();
            s.settings().set(BackupScheduler.configKey(task.name), de.jadenk.nexonet.node.util.Json.write(schedule));
            s.audit().log(access, "backup.schedule", task.name, de.jadenk.nexonet.node.util.Json.write(schedule));
            ctx.json(schedule);
        });

        app.get("/api/backups", ctx -> {
            Api.access(ctx).require(Permission.BACKUP_MANAGE);
            ctx.json(store.list());
        });

        app.get("/api/backups/candidates", ctx -> {
            Api.access(ctx).require(Permission.BACKUP_MANAGE);
            ctx.json(s.services().listWithStopped().stream()
                    .filter(info -> info.staticService && info.state == ServiceState.STOPPED && info.held)
                    .filter(info -> s.nodes().handle(info.node).map(node -> node.connected()).orElse(false))
                    .map(info -> java.util.Map.of("name", info.name, "local",
                            s.nodes().handle(info.node).map(node -> node.local()).orElse(false))).toList());
        });

        app.post("/api/backups", ctx -> {
            var access = Api.access(ctx);
            access.require(Permission.BACKUP_MANAGE);
            String name = Api.required(Api.body(ctx), "service");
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
            Api.access(ctx).require(Permission.BACKUP_MANAGE);
            String service = ctx.pathParam("service");
            String file = ctx.pathParam("file");
            var input = store.open(service, file);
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
