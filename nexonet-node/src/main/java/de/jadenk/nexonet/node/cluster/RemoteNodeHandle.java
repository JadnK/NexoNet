package de.jadenk.nexonet.node.cluster;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.service.PluginInspector;
import de.jadenk.nexonet.node.service.ServiceSpec;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.util.SafeFs;

import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** A worker node connected to the head over the cluster WebSocket. Calls are RPCs. */
public final class RemoteNodeHandle implements NodeHandle {

    private final String name;
    private final String address;
    private final Consumer<String> sender;
    private final Runnable closer;
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();
    private volatile boolean connected = true;
    private volatile NodeStats stats;

    public RemoteNodeHandle(String name, String address, Consumer<String> sender, Runnable closer) {
        this.name = name;
        this.address = address;
        this.sender = sender;
        this.closer = closer;
        this.stats = NodeStats.offline(name, address);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public boolean local() {
        return false;
    }

    @Override
    public boolean connected() {
        return connected;
    }

    public String address() {
        return address;
    }

    public void updateStats(NodeStats stats) {
        this.stats = stats;
    }

    @Override
    public NodeStats stats() {
        NodeStats current = stats;
        if (!connected) {
            return NodeStats.offline(name, address);
        }
        return current;
    }

    void disconnected() {
        connected = false;
        for (CompletableFuture<JsonNode> future : pending.values()) {
            future.completeExceptionally(new IOException("Node " + name + " ist nicht mehr verbunden"));
        }
        pending.clear();
    }

    public void close() {
        closer.run();
    }

    public void updateToHead() throws IOException {
        call("node.update", Json.object().put("version", de.jadenk.nexonet.node.Version.get()), 60);
    }

    void send(JsonNode message) {
        sender.accept(Json.write(message));
    }

    void completeRpc(JsonNode message) {
        CompletableFuture<JsonNode> future = pending.remove(message.path("id").asLong());
        if (future == null) {
            return;
        }
        if (message.path("ok").asBoolean()) {
            future.complete(message.path("result"));
        } else {
            future.completeExceptionally(new IOException(message.path("error").asText("Fehler auf Node " + name)));
        }
    }

    private JsonNode call(String method, ObjectNode params, long timeoutSeconds) throws IOException {
        if (!connected) {
            throw new IOException("Node " + name + " ist nicht verbunden");
        }
        long id = ids.incrementAndGet();
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pending.put(id, future);
        ObjectNode message = Json.object();
        message.put("t", "rpc");
        message.put("id", id);
        message.put("method", method);
        message.set("params", params);
        send(message);
        try {
            return future.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Abgebrochen", e);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause().getMessage(), e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("Node " + name + " antwortet nicht");
        } finally {
            pending.remove(id);
        }
    }

    private static ObjectNode params(String service) {
        ObjectNode params = Json.object();
        params.put("service", service);
        return params;
    }

    @Override
    public void startService(ServiceSpec spec) throws IOException {
        ObjectNode params = Json.object();
        params.set("spec", Json.toTree(spec));
        call("service.start", params, 30);
    }

    @Override
    public void stopService(String service) throws IOException {
        call("service.stop", params(service), 15);
    }

    @Override
    public void killService(String service) throws IOException {
        call("service.kill", params(service), 15);
    }

    @Override
    public void updatePersistentPaths(String service, java.util.List<String> paths) throws IOException {
        ObjectNode params = params(service);
        params.set("paths", Json.tree(Json.write(paths)));
        call("service.persistent", params, 15);
    }

    @Override
    public void command(String service, String line) throws IOException {
        ObjectNode params = params(service);
        params.put("line", line);
        call("service.command", params, 15);
    }

    @Override
    public void sendBridge(String service, JsonNode message) {
        ObjectNode envelope = Json.object();
        envelope.put("t", "bridge_send");
        envelope.put("service", service);
        envelope.set("message", message);
        if (connected) {
            send(envelope);
        }
    }

    @Override
    public void broadcastProxies(JsonNode message) {
        ObjectNode envelope = Json.object();
        envelope.put("t", "bridge_broadcast");
        envelope.set("message", message);
        if (connected) {
            send(envelope);
        }
    }

    @Override
    public List<SafeFs.FileEntry> listFiles(String service, String path) throws IOException {
        ObjectNode params = params(service);
        params.put("path", path);
        return Json.mapper().convertValue(call("fs.list", params, 20), new TypeReference<>() {
        });
    }

    @Override
    public byte[] readFile(String service, String path, long maxBytes) throws IOException {
        ObjectNode params = params(service);
        params.put("path", path);
        params.put("max", maxBytes);
        return Base64.getDecoder().decode(call("fs.read", params, 120).path("data").asText());
    }

    @Override
    public byte[] readBackupChunk(String service, String path, long offset, long size, long modified) throws IOException {
        ObjectNode params = params(service);
        params.put("path", path);
        params.put("offset", offset);
        params.put("size", size);
        params.put("modified", modified);
        try {
            return Base64.getDecoder().decode(call("backup.readChunk", params, 120).path("data").asText());
        } catch (IllegalArgumentException e) {
            throw new IOException("Ungültige Backup-Daten von Node " + name, e);
        }
    }

    public String restoreBackup(String service, String token) throws IOException {
        ObjectNode params = params(service);
        params.put("token", token);
        try {
            String previous = call("backup.restore", params, 3600).path("previous").asText();
            if (previous.isBlank()) throw new IOException("Worker meldete keinen Sicherheitsordner");
            return previous;
        } catch (IOException e) {
            throw new IOException("Worker-Wiederherstellung fehlgeschlagen oder ihr Ergebnis ist unbekannt. "
                    + "Vor einem Neustart Auftrag und Dateien auf dem Worker prüfen: " + e.getMessage(), e);
        }
    }

    /**
     * One step of a multi-step restore on this worker ({@code backup.prepare}, {@code .commit}, {@code .finish},
     * {@code .rollback}, {@code .discard}). Prepare fetches the archive offered under {@code token}.
     */
    public JsonNode restoreStep(String step, String kind, String name, String id, String token) throws IOException {
        ObjectNode params = Json.object().put("kind", kind).put("name", name).put("id", id);
        if (token != null) {
            params.put("token", token);
        }
        return call("backup." + step, params, step.equals("prepare") ? 3600 : 120);
    }

    @Override
    public List<SafeFs.FileEntry> listPersistentBackup(String task, String path) throws IOException {
        ObjectNode params = Json.object().put("task", task).put("path", path);
        return Json.mapper().convertValue(call("backup.persistentList", params, 30), new TypeReference<>() {});
    }

    @Override
    public byte[] readPersistentBackup(String task, String path, long offset, long size, long modified) throws IOException {
        ObjectNode params = Json.object().put("task", task).put("path", path)
                .put("offset", offset).put("size", size).put("modified", modified);
        try {
            return Base64.getDecoder().decode(call("backup.persistentChunk", params, 120).path("data").asText());
        } catch (IllegalArgumentException e) {
            throw new IOException("Ungültige Backup-Daten von Node " + name, e);
        }
    }

    @Override
    public void writeFile(String service, String path, byte[] data) throws IOException {
        ObjectNode params = params(service);
        params.put("path", path);
        params.put("data", Base64.getEncoder().encodeToString(data));
        call("fs.write", params, 120);
    }

    @Override
    public void deleteFile(String service, String path) throws IOException {
        ObjectNode params = params(service);
        params.put("path", path);
        call("fs.delete", params, 30);
    }

    @Override
    public void mkdir(String service, String path) throws IOException {
        ObjectNode params = params(service);
        params.put("path", path);
        call("fs.mkdir", params, 20);
    }

    @Override
    public void rename(String service, String from, String to) throws IOException {
        ObjectNode params = params(service);
        params.put("from", from);
        params.put("to", to);
        call("fs.rename", params, 20);
    }

    @Override
    public List<PluginInspector.PluginInfo> plugins(String service) throws IOException {
        return Json.mapper().convertValue(call("plugins.list", params(service), 20), new TypeReference<>() {
        });
    }

    @Override
    public void deleteStaticService(String service) throws IOException {
        call("service.deleteStatic", params(service), 60);
    }
}
