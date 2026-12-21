package de.jadenk.nexonet.node.cluster;

import de.jadenk.nexonet.node.backup.DirectorySwap;
import de.jadenk.nexonet.node.backup.NodeRestore;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.service.LocalServiceHost;
import de.jadenk.nexonet.node.software.JavaRuntimes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** The steps of a multi-step restore (dynamic backups, import) on a worker, over the real cluster port. */
class WorkerMultiStepRestoreTest {
    @TempDir Path temp;

    private Path archive(String text) throws IOException {
        Path zip = temp.resolve("part-" + UUID.randomUUID() + ".zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("data.txt"));
            out.write(text.getBytes());
            out.closeEntry();
        }
        return zip;
    }

    @Test
    @Timeout(30)
    void preparesCommitsRollsBackAndFinishesOnAWorker() throws Exception {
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
            var runtimes = new JavaRuntimes(workerDir.resolve("java"), workerConfig, workerDir.resolve("config.json"));
            var host = new LocalServiceHost("worker", workerConfig, workerDir, client, runtimes, client);
            client.bind(host, null);
            Path persistent = Files.createDirectories(workerDir.resolve("services").resolve("persistent").resolve("lobby"));
            Files.writeString(persistent.resolve("data.txt"), "alt");
            var steps = new NodeRestore(server);
            try {
                server.start();
                client.start();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while (nodes.handle("worker").isEmpty() && System.nanoTime() < deadline) Thread.sleep(25);
                var remote = nodes.handle("worker").orElseThrow();

                // prepare + rollback: the worker keeps its files
                String first = UUID.randomUUID().toString();
                steps.prepare(remote, "persistent", "Lobby", first, archive("backup"));
                assertEquals("alt", Files.readString(persistent.resolve("data.txt")));
                assertFalse(steps.commit(remote, "persistent", "Lobby", first).isEmpty());
                assertEquals("backup", Files.readString(persistent.resolve("data.txt")));
                assertThrows(IOException.class, () -> DirectorySwap.requireNoPending(persistent), "blocked while open");
                steps.rollback(remote, "persistent", "Lobby", first);
                assertEquals("alt", Files.readString(persistent.resolve("data.txt")));
                DirectorySwap.requireNoPending(persistent);

                // prepare + commit + finish: restored, former files kept
                String second = UUID.randomUUID().toString();
                steps.prepare(remote, "persistent", "Lobby", second, archive("backup"));
                Path previous = Path.of(steps.commit(remote, "persistent", "Lobby", second));
                steps.finish(remote, "persistent", "Lobby", second);
                assertEquals("backup", Files.readString(persistent.resolve("data.txt")));
                assertEquals("alt", Files.readString(previous.resolve("data.txt")));
                DirectorySwap.requireNoPending(persistent);

                // a static service that does not exist yet (import onto a new worker)
                String third = UUID.randomUUID().toString();
                steps.prepare(remote, "static", "Survival-1", third, archive("welt"));
                steps.commit(remote, "static", "Survival-1", third);
                steps.finish(remote, "static", "Survival-1", third);
                assertEquals("welt", Files.readString(workerDir.resolve("services").resolve("static")
                        .resolve("Survival-1").resolve("data.txt")));

                // invalid names never reach the file system
                assertThrows(IOException.class, () -> steps.prepare(remote, "persistent", "../escape",
                        UUID.randomUUID().toString(), archive("x")));
                assertThrows(IOException.class, () -> steps.prepare(remote, "other", "Lobby",
                        UUID.randomUUID().toString(), archive("x")));
            } finally {
                client.stop();
                server.stop();
                host.shutdown();
            }
        }
    }
}
