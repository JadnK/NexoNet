package de.jadenk.nexonet.node.cluster;

import de.jadenk.nexonet.node.backup.BackupStore;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.service.LocalServiceHost;
import de.jadenk.nexonet.node.software.JavaRuntimes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class WorkerBackupRestoreTest {
    @TempDir Path temp;

    @Test
    @Timeout(30)
    void transfersAndRestoresOverClusterAndRejectsBadDownloads() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        try (Database db = new Database(temp.resolve("head.db"))) {
            db.migrate();
            var nodes = new NodeManager(db, new EventBus(), "head");
            String secret = nodes.register("worker");
            var headConfig = new NodeConfig();
            headConfig.cluster.bindHost = "127.0.0.1";
            headConfig.cluster.port = port;
            var server = new ClusterServer(headConfig, nodes, null, (node, services) -> {}, null, null);
            var workerConfig = new NodeConfig();
            workerConfig.nodeName = "worker";
            workerConfig.cluster.headAddress = "ws://127.0.0.1:" + port;
            workerConfig.cluster.allowInsecureTransport = true;
            workerConfig.cluster.secret = secret;
            Path workerDir = Files.createDirectory(temp.resolve("worker"));
            var client = new ClusterClient(workerConfig, workerDir);
            var java = new JavaRuntimes(workerDir.resolve("java"), workerConfig, workerDir.resolve("config.json"));
            var host = new LocalServiceHost("worker", workerConfig, workerDir, client, java, client);
            client.bind(host, null);
            Path service = Files.createDirectory(workerDir.resolve("services").resolve("static").resolve("World-1"));
            Files.writeString(service.resolve("level.dat"), "backup");
            var store = new BackupStore(temp.resolve("backups"));
            Path archive = store.create("World-1", service, 5);
            Files.writeString(service.resolve("level.dat"), "current");
            try {
                server.start();
                client.start();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while (nodes.handle("worker").isEmpty() && System.nanoTime() < deadline) Thread.sleep(25);
                var remote = (RemoteNodeHandle) nodes.handle("worker").orElseThrow();
                server.withBackupDownload("worker", store.open("World-1", archive.getFileName().toString()), token -> {
                    Path previous = Path.of(remote.restoreBackup("World-1", token));
                    assertEquals("current", Files.readString(previous.resolve("level.dat")));
                });
                assertEquals("backup", Files.readString(service.resolve("level.dat")));

                assertThrows(IOException.class, () -> server.withBackupDownload("worker",
                        new ByteArrayInputStream("truncated".getBytes(StandardCharsets.UTF_8)),
                        token -> remote.restoreBackup("World-1", token)));
                assertEquals("backup", Files.readString(service.resolve("level.dat")));

                InputStream interrupted = new InputStream() {
                    private int remaining = 10;

                    @Override
                    public int read() throws IOException {
                        if (remaining-- > 0) return 1;
                        throw new IOException("simulierter Verbindungsabbruch");
                    }
                };
                assertThrows(IOException.class, () -> server.withBackupDownload("worker", interrupted,
                        token -> remote.restoreBackup("World-1", token)));
                assertEquals("backup", Files.readString(service.resolve("level.dat")));

                assertThrows(IOException.class, () -> server.withBackupDownload("another-worker",
                        store.open("World-1", archive.getFileName().toString()),
                        token -> remote.restoreBackup("World-1", token)));
                assertEquals("backup", Files.readString(service.resolve("level.dat")));
            } finally {
                client.stop();
                server.stop();
                host.shutdown();
            }
        }
    }
}
