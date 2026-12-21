package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.cluster.LocalNodeHandle;
import de.jadenk.nexonet.node.cluster.NodeManager;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.task.Environment;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.task.TaskService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class StaticBackupGuardTest {
    @TempDir Path temp;

    @Test
    void blocksStartAndDeletionUntilBackupEndsAndReleasesGuardOnFailure() throws Exception {
        try (Database db = new Database(temp.resolve("test.db"))) {
            db.migrate();
            var events = new EventBus();
            var settings = new SettingsService(db);
            settings.set("minecraft.eulaAccepted", "true");
            var tasks = new TaskService(db, events);
            var task = ServiceTask.defaults("World", Environment.PAPER);
            task.staticServices = true;
            tasks.create(task);
            settings.set("static.node.world-1", "head");
            settings.set("static.held.world-1", "true");
            var nodes = new NodeManager(db, events, "head");
            nodes.setLocal(new LocalNodeHandle("head", null, null, "127.0.0.1"));
            var services = new ServiceManager(tasks, nodes, settings, events, new AuditLog(db, events), 100);
            var executor = Executors.newSingleThreadExecutor();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            try {
                var result = executor.submit(() -> assertThrows(IOException.class, () ->
                        services.withStoppedStaticBackup("World-1", (node, info) -> {
                            entered.countDown();
                            try {
                                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Timeout");
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IOException(e);
                            }
                            throw new IOException("Testfehler");
                        })));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertTrue(assertThrows(IOException.class, () -> services.startStatic("World-1"))
                        .getMessage().contains("gesichert"));
                assertTrue(assertThrows(IOException.class, () -> services.deleteStaticData("World-1"))
                        .getMessage().contains("gesichert"));
                release.countDown();
                result.get(5, TimeUnit.SECONDS);
                services.withStoppedStaticBackup("World-1", (node, info) -> assertEquals("World-1", info.name));
            } finally {
                release.countDown();
                executor.shutdownNow();
                services.shutdown();
            }
        }
    }
}
