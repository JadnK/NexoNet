package de.jadenk.nexonet.node.cluster;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import java.net.ServerSocket;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkerProbeTest {
    @TempDir Path temp;

    @Test
    void authenticatesWithoutReplacingConnectedWorker() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        try (Database db = new Database(temp.resolve("test.db"))) {
            db.migrate();
            NodeManager nodes = new NodeManager(db, new EventBus(), "head");
            String secret = nodes.register("worker");
            RemoteNodeHandle existing = new RemoteNodeHandle("worker", "local", ignored -> {}, () -> {});
            nodes.attach(existing);
            NodeConfig config = new NodeConfig();
            config.cluster.bindHost = "127.0.0.1";
            config.cluster.port = port;
            ClusterServer server = new ClusterServer(config, nodes, null, null, null, null);
            server.start();
            try {
                String address = "ws://127.0.0.1:" + port;
                assertTrue(WorkerProbe.check(address, "worker", secret, true).contains(config.nodeName));
                assertSame(existing, nodes.handle("worker").orElseThrow());
                assertThrows(Exception.class, () -> WorkerProbe.check(address, "worker", "wrong", true));
                assertSame(existing, nodes.handle("worker").orElseThrow());
            } finally {
                server.stop();
            }
        }
    }

    @Test
    void workerConnectsAndAuthenticatesNormally() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        try (Database db = new Database(temp.resolve("worker.db"))) {
            db.migrate();
            NodeManager nodes = new NodeManager(db, new EventBus(), "head");
            String secret = nodes.register("worker");
            NodeConfig head = new NodeConfig();
            head.cluster.bindHost = "127.0.0.1";
            head.cluster.port = port;
            ClusterServer server = new ClusterServer(head, nodes, null, null, null, null);
            NodeConfig worker = new NodeConfig();
            worker.nodeName = "worker";
            worker.cluster.headAddress = "ws://127.0.0.1:" + port;
            worker.cluster.allowInsecureTransport = true;
            worker.cluster.secret = secret;
            ClusterClient client = new ClusterClient(worker, temp);
            server.start();
            try {
                client.start();
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
                while (!client.authenticated() && System.nanoTime() < deadline) {
                    Thread.sleep(25);
                }
                assertTrue(client.authenticated(), "Worker hat sich nicht angemeldet");
                assertFalse(nodes.handle("worker").isEmpty());
            } finally {
                client.stop();
                server.stop();
            }
        }
    }
}
