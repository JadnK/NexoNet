package de.jadenk.nexonet.node.web;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.backup.BackupStore;
import de.jadenk.nexonet.node.backup.StaticBackupRestore;
import de.jadenk.nexonet.node.cluster.LocalNodeHandle;
import de.jadenk.nexonet.node.service.ServiceState;
import io.javalin.Javalin;

import java.io.IOException;

final class BackupRoutes {
    private final HeadServices s;
    private final BackupStore store;

    BackupRoutes(HeadServices s) {
        this.s = s;
        this.store = new BackupStore(s.dataDir().resolve("backup"));
    }

    void register(Javalin app) {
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
                        if (!(node instanceof LocalNodeHandle local)) throw new IOException("Node ist nicht lokal");
                        reporter.progress(-1, "Backup wird geprüft und wiederhergestellt");
                        var previous = StaticBackupRestore.restore(store, info.name, file, local.host().files(info.name).root());
                        s.audit().log(access, "backup.restore", info.name, file + "; bisherige Dateien: " + previous);
                        reporter.progress(1, "Wiederhergestellt; bisherige Dateien: " + previous);
                    }));
            ctx.status(202).json(job);
        });
    }
}
