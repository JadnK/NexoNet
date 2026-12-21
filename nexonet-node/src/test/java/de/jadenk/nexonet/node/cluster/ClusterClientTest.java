package de.jadenk.nexonet.node.cluster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.util.Json;
import java.lang.reflect.Proxy;
import java.net.http.WebSocket;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClusterClientTest {
    @TempDir Path temp;

    @Test
    void challengeIsAnsweredOnItsSocketBeforeConnectionIsPublished() throws Exception {
        NodeConfig config = new NodeConfig();
        config.cluster.headAddress = "wss://head.example:2560";
        config.nodeName = "worker";
        config.cluster.secret = "test-secret";
        ClusterClient client = new ClusterClient(config, temp);
        CountDownLatch sent = new CountDownLatch(1);
        AtomicReference<String> text = new AtomicReference<>();
        WebSocket socket = (WebSocket) Proxy.newProxyInstance(WebSocket.class.getClassLoader(),
                new Class<?>[]{WebSocket.class}, (proxy, method, args) -> {
                    if (method.getName().equals("sendText")) {
                        text.set(args[0].toString());
                        sent.countDown();
                        return CompletableFuture.completedFuture(proxy);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        try {
            client.handle(socket, Json.object().put("t", "challenge").put("nonce", "test-nonce"));
            org.junit.jupiter.api.Assertions.assertTrue(sent.await(5, TimeUnit.SECONDS));
            assertNotNull(text.get());
            var message = Json.tree(text.get());
            assertEquals("auth", message.path("t").asText());
            assertEquals("worker", message.path("node").asText());
            assertEquals(ClusterAuth.wsMac("test-secret", "worker", "test-nonce"), message.path("mac").asText());
        } finally {
            client.stop();
        }
    }
}
