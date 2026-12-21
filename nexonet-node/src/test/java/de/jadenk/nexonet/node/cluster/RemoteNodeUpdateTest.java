package de.jadenk.nexonet.node.cluster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.jadenk.nexonet.node.Version;
import de.jadenk.nexonet.node.util.Json;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class RemoteNodeUpdateTest {
    @Test
    void sendsOnlyHeadVersionAndSurfacesWorkerErrors() throws Exception {
        AtomicReference<RemoteNodeHandle> handle = new AtomicReference<>();
        AtomicReference<String> request = new AtomicReference<>();
        handle.set(new RemoteNodeHandle("worker", "local", raw -> {
            request.set(raw);
            var message = Json.tree(raw);
            handle.get().completeRpc(Json.object().put("id", message.path("id").asLong())
                    .put("ok", false).put("error", "Update nicht verfügbar"));
        }, () -> {}));
        IOException error = assertThrows(IOException.class, () -> handle.get().updateToHead());
        assertTrue(error.getMessage().contains("Update nicht verfügbar"));
        var message = Json.tree(request.get());
        assertEquals("node.update", message.path("method").asText());
        assertEquals(Version.get(), message.path("params").path("version").asText());
    }
}
