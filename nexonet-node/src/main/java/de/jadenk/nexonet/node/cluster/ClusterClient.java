package de.jadenk.nexonet.node.cluster;

import de.jadenk.nexonet.node.util.Threads;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.Version;
import de.jadenk.nexonet.node.bridge.BridgeServer;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.service.LocalService;
import de.jadenk.nexonet.node.service.LocalServiceHost;
import de.jadenk.nexonet.node.service.NodeEvents;
import de.jadenk.nexonet.node.service.ServiceResources;
import de.jadenk.nexonet.node.service.ServiceSpec;
import de.jadenk.nexonet.node.software.SoftwareRepository;
import de.jadenk.nexonet.node.util.Ids;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.util.SafeFs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Worker side of the cluster. Keeps a WebSocket to the head node open (reconnecting with
 * backoff), executes RPCs on the local {@link LocalServiceHost} and forwards local events.
 * Templates and server jars are fetched from the head over signed HTTP requests.
 */
public final class ClusterClient implements NodeEvents, ServiceResources {

    private static final Logger LOG = LoggerFactory.getLogger(ClusterClient.class);

    private final NodeConfig config;
    private final Path dataDir;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ExecutorService rpcExecutor = Threads.pool("nexonet-rpc");
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-cluster");
        thread.setDaemon(true);
        return thread;
    });
    private final Object sendLock = new Object();

    private volatile LocalServiceHost host;
    private volatile BridgeServer bridge;
    private volatile de.jadenk.nexonet.node.update.Updater updater;
    private volatile WebSocket socket;
    private volatile boolean authenticated;
    private volatile boolean running = true;
    private volatile int backoffSeconds = 2;

    public ClusterClient(NodeConfig config, Path dataDir) {
        ClusterAddress.websocket(config.cluster.headAddress, config.cluster.allowInsecureTransport);
        this.config = config;
        this.dataDir = dataDir;
    }

    public void bind(LocalServiceHost host, BridgeServer bridge) {
        this.host = host;
        this.bridge = bridge;
    }

    public void setUpdater(de.jadenk.nexonet.node.update.Updater updater) {
        this.updater = updater;
    }

    public boolean authenticated() {
        return authenticated;
    }

    private String wsUrl() {
        return ClusterAddress.websocket(config.cluster.headAddress, config.cluster.allowInsecureTransport).toString();
    }

    private String httpBase() {
        String ws = wsUrl();
        String base = ws.substring(0, ws.length() - "/cluster".length());
        return base.startsWith("wss://") ? "https://" + base.substring(6) : "http://" + base.substring(5);
    }

    public void start() {
        if (config.cluster.allowInsecureTransport && wsUrl().startsWith("ws://")) {
            LOG.warn("Cluster-Verbindung ist unverschlüsselt; nur über ein geschütztes VPN verwenden");
        }
        scheduler.execute(this::connect);
        scheduler.scheduleAtFixedRate(this::sendStats, 5, 5, TimeUnit.SECONDS);
    }

    public void stop() {
        running = false;
        WebSocket ws = socket;
        if (ws != null) {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown");
        }
        scheduler.shutdownNow();
        rpcExecutor.shutdownNow();
    }

    private void connect() {
        if (!running) {
            return;
        }
        try {
            LOG.info("Verbinde mit Head-Node {}", wsUrl());
            socket = http.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(15))
                    .buildAsync(URI.create(wsUrl()), new Listener())
                    .get(20, TimeUnit.SECONDS);
            backoffSeconds = 2;
        } catch (Exception e) {
            LOG.warn("Head-Node nicht erreichbar ({}), neuer Versuch in {} s", e.getMessage(), backoffSeconds);
            reconnectLater();
        }
    }

    private void reconnectLater() {
        authenticated = false;
        socket = null;
        if (!running) {
            return;
        }
        int delay = backoffSeconds;
        backoffSeconds = Math.min(30, backoffSeconds * 2);
        scheduler.schedule(this::connect, delay, TimeUnit.SECONDS);
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket) {
            socket = webSocket;
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String text = buffer.toString();
                buffer.setLength(0);
                try {
                    handle(webSocket, Json.tree(text));
                } catch (RuntimeException e) {
                    LOG.warn("Ungültige Nachricht vom Head: {}", e.getMessage());
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            LOG.warn("Verbindung zum Head getrennt ({} {})", statusCode, reason);
            if (statusCode == 4003) {
                LOG.error("Der Head-Node hat diese Node abgelehnt. Stimmen Name und Secret in config.json?");
            }
            reconnectLater();
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            LOG.warn("Cluster-Verbindung: {}", error.getMessage());
            reconnectLater();
        }
    }

    private void send(JsonNode message) {
        WebSocket ws = socket;
        if (ws == null) {
            return;
        }
        send(ws, message);
    }

    private void send(WebSocket ws, JsonNode message) {
        String text = Json.write(message);
        synchronized (sendLock) {
            try {
                ws.sendText(text, true).get(30, TimeUnit.SECONDS);
            } catch (Exception e) {
                LOG.debug("Senden fehlgeschlagen: {}", e.getMessage());
            }
        }
    }

    void handle(WebSocket ws, JsonNode message) {
        switch (message.path("t").asText()) {
            case "challenge" -> {
                ObjectNode auth = Json.object();
                auth.put("t", "auth");
                auth.put("node", config.nodeName);
                auth.put("version", Version.get());
                auth.put("mac", ClusterAuth.wsMac(config.cluster.secret, config.nodeName, message.path("nonce").asText()));
                rpcExecutor.submit(() -> send(ws, auth));
            }
            case "welcome" -> {
                authenticated = true;
                LOG.info("Mit Head-Node {} verbunden", message.path("head").asText());
                String headVersion = message.path("version").asText("");
                java.util.function.Consumer<String> follow = onHeadVersion;
                if (follow != null && !headVersion.isEmpty()) {
                    rpcExecutor.submit(() -> follow.accept(headVersion));
                }
                rpcExecutor.submit(() -> {
                    sendSync();
                    sendStats();
                });
            }
            case "error" -> LOG.error("Head-Node meldet: {}", message.path("message").asText());
            case "rpc" -> rpcExecutor.submit(() -> answer(ws, message));
            case "bridge_send" -> {
                BridgeServer b = bridge;
                if (b != null) {
                    b.send(message.path("service").asText(), message.path("message"));
                }
            }
            case "bridge_broadcast" -> {
                BridgeServer b = bridge;
                if (b != null) {
                    b.broadcastProxies(message.path("message"));
                }
            }
            default -> LOG.debug("Unbekannte Nachricht vom Head: {}", message.path("t").asText());
        }
    }

    private void sendSync() {
        LocalServiceHost h = host;
        if (h == null) {
            return;
        }
        ArrayNode services = Json.array();
        for (LocalService service : h.all()) {
            ObjectNode entry = Json.object();
            entry.set("spec", Json.toTree(service.spec()));
            entry.put("state", service.state().name());
            entry.put("port", service.port());
            entry.put("pid", service.pid());
            services.add(entry);
        }
        ObjectNode sync = Json.object();
        sync.put("t", "sync");
        sync.set("services", services);
        send(sync);
    }

    private void sendStats() {
        LocalServiceHost h = host;
        if (!authenticated || h == null) {
            return;
        }
        ObjectNode message = Json.object();
        message.put("t", "node_stats");
        message.set("stats", Json.toTree(h.stats(config.advertisedInternalHost())));
        send(message);
    }

    private void answer(WebSocket source, JsonNode request) {
        ObjectNode response = Json.object();
        response.put("t", "rpc_result");
        response.put("id", request.path("id").asLong());
        try {
            JsonNode result = dispatch(request.path("method").asText(), request.path("params"));
            response.put("ok", true);
            response.set("result", result == null ? Json.object() : result);
        } catch (Exception e) {
            response.put("ok", false);
            response.put("error", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        send(source, response);
    }

    private JsonNode dispatch(String method, JsonNode params) throws IOException {
        LocalServiceHost h = host;
        if (h == null) {
            throw new IOException("Node ist noch nicht bereit");
        }
        String service = params.path("service").asText(null);
        switch (method) {
            case "node.update" -> {
                var workerUpdater = updater;
                if (workerUpdater == null) throw new IOException("Updater ist nicht verfügbar");
                workerUpdater.updateWorker(params.path("version").asText());
            }
            case "service.start" -> h.start(Json.convert(params.path("spec"), ServiceSpec.class));
            case "service.stop" -> h.stop(service);
            case "service.kill" -> h.kill(service);
            case "service.persistent" -> {
                java.util.List<String> paths = new java.util.ArrayList<>();
                params.path("paths").forEach(p -> paths.add(p.asText()));
                h.updatePersistentPaths(service, paths);
            }
            case "service.command" -> {
                if (!h.command(service, params.path("line").asText())) {
                    throw new IOException("Service nimmt gerade keine Befehle an");
                }
            }
            case "service.deleteStatic" -> h.deleteStatic(service);
            case "fs.list" -> {
                synchronized (h) {
                    h.requireNotRestoring(service);
                    return Json.toTree(h.files(service).list(params.path("path").asText("")));
                }
            }
            case "fs.read" -> {
                synchronized (h) {
                    h.requireNotRestoring(service);
                    byte[] data = h.files(service).read(params.path("path").asText(), params.path("max").asLong(SafeFs.MAX_TEXT_SIZE));
                    return Json.object().put("data", Base64.getEncoder().encodeToString(data));
                }
            }
            case "backup.readChunk" -> {
                synchronized (h) {
                    h.requireNotRestoring(service);
                    if (h.find(service).isPresent()) throw new IOException("Service läuft noch auf der Worker-Node");
                    byte[] data = de.jadenk.nexonet.node.backup.BackupChunkReader.read(h.files(service),
                            params.path("path").asText(), params.path("offset").asLong(-1),
                            params.path("size").asLong(-1), params.path("modified").asLong(-1));
                    return Json.object().put("data", Base64.getEncoder().encodeToString(data));
                }
            }
            case "backup.restore" -> {
                return Json.object().put("previous", restoreBackup(h, service, params.path("token").asText()));
            }
            case "backup.prepare" -> {
                Path archive = downloadBackup(params.path("token").asText());
                try {
                    h.prepareRestore(params.path("kind").asText(), params.path("name").asText(), params.path("id").asText(), archive);
                } finally {
                    java.nio.file.Files.deleteIfExists(archive);
                }
            }
            case "backup.commit" -> {
                return Json.object().put("previous",
                        h.commitRestore(params.path("kind").asText(), params.path("name").asText(), params.path("id").asText()));
            }
            case "backup.finish" -> h.finishRestore(params.path("kind").asText(), params.path("name").asText(), params.path("id").asText());
            case "backup.rollback" -> h.rollbackRestore(params.path("kind").asText(), params.path("name").asText(), params.path("id").asText());
            case "backup.discard" -> h.discardRestore(params.path("kind").asText(), params.path("name").asText(), params.path("id").asText());
            case "backup.persistentList" -> {
                return Json.toTree(h.listPersistentBackup(params.path("task").asText(), params.path("path").asText("")));
            }
            case "backup.persistentChunk" -> {
                byte[] data = h.readPersistentBackup(params.path("task").asText(), params.path("path").asText(),
                        params.path("offset").asLong(-1), params.path("size").asLong(-1),
                        params.path("modified").asLong(-1));
                return Json.object().put("data", Base64.getEncoder().encodeToString(data));
            }
            case "fs.write" -> {
                synchronized (h) {
                    h.requireNotRestoring(service);
                    h.files(service).write(params.path("path").asText(),
                            Base64.getDecoder().decode(params.path("data").asText()));
                }
            }
            case "fs.delete" -> {
                synchronized (h) {
                    h.requireNotRestoring(service);
                    h.files(service).delete(params.path("path").asText());
                }
            }
            case "fs.mkdir" -> {
                synchronized (h) {
                    h.requireNotRestoring(service);
                    h.files(service).mkdir(params.path("path").asText());
                }
            }
            case "fs.rename" -> {
                synchronized (h) {
                    h.requireNotRestoring(service);
                    h.files(service).rename(params.path("from").asText(), params.path("to").asText());
                }
            }
            case "plugins.list" -> {
                return Json.toTree(h.plugins(service));
            }
            default -> throw new IOException("Unbekannte Methode " + method);
        }
        return null;
    }

    private String restoreBackup(LocalServiceHost h, String service, String token) throws IOException {
        h.beginBackupRestore(service);
        Path temp = null;
        try {
            temp = downloadBackup(token);
            Path previous = de.jadenk.nexonet.node.backup.StaticBackupRestore.restoreArchive(
                    temp, h.files(service).root());
            return previous.toString();
        } finally {
            try {
                if (temp != null) java.nio.file.Files.deleteIfExists(temp);
            } finally {
                h.endBackupRestore(service);
            }
        }
    }

    /** Fetches an archive the head offered under {@code token} into a temporary file (one hour at most). */
    private Path downloadBackup(String token) throws IOException {
        Path temp = java.nio.file.Files.createTempFile(dataDir, ".nexonet-backup-restore-", ".zip");
        boolean ok = false;
        try {
            HttpResponse<InputStream> response;
            try {
                response = http.send(signed("/cluster/backup?token=" + enc(token), Duration.ofHours(1)),
                        HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Backup-Übertragung wurde abgebrochen", e);
            }
            try (InputStream input = response.body()) {
                if (response.statusCode() != 200) {
                    throw new IOException("Backup-Übertragung abgelehnt: HTTP " + response.statusCode());
                }
                var timeout = scheduler.schedule(() -> {
                    try {
                        input.close();
                    } catch (IOException e) {
                        LOG.warn("Backup-Übertragung konnte nach Zeitüberschreitung nicht geschlossen werden", e);
                    }
                }, 55, TimeUnit.MINUTES);
                try {
                    try (var output = java.nio.file.Files.newOutputStream(temp)) {
                        byte[] buffer = new byte[256 * 1024];
                        long total = 0;
                        int count;
                        while ((count = input.read(buffer)) != -1) {
                            total += count;
                            if (total > 1024L * 1024 * 1024 * 1024) throw new IOException("Backup-Archiv ist zu groß");
                            output.write(buffer, 0, count);
                        }
                    }
                } finally {
                    timeout.cancel(false);
                }
            }
            ok = true;
            return temp;
        } finally {
            if (!ok) {
                java.nio.file.Files.deleteIfExists(temp);
            }
        }
    }

    /* ---------------------------------------------------------------- NodeEvents → head */

    private void event(ObjectNode message) {
        if (authenticated) {
            send(message);
        }
    }

    @Override
    public void serviceState(String node, ServiceUpdate update) {
        ObjectNode message = Json.object();
        message.put("t", "service_state");
        message.set("update", Json.toTree(update));
        event(message);
    }

    @Override
    public void serviceLog(String node, String service, List<String> lines) {
        ObjectNode message = Json.object();
        message.put("t", "service_log");
        message.put("service", service);
        ArrayNode array = message.putArray("lines");
        lines.forEach(array::add);
        event(message);
    }

    @Override
    public void serviceStats(String node, String service, double cpu, long rss) {
        event(Json.object().put("t", "service_stats").put("service", service).put("cpu", cpu).put("rss", rss));
    }

    @Override
    public void bridgeConnected(String node, String service) {
        event(Json.object().put("t", "bridge_connected").put("service", service));
    }

    @Override
    public void bridgeDisconnected(String node, String service) {
        event(Json.object().put("t", "bridge_disconnected").put("service", service));
    }

    @Override
    public void bridgeMessage(String node, String service, JsonNode message) {
        ObjectNode envelope = Json.object();
        envelope.put("t", "bridge_message");
        envelope.put("service", service);
        envelope.set("message", message);
        event(envelope);
    }

    /* ---------------------------------------------------------------- ServiceResources from head */

    private HttpRequest signed(String pathAndQuery, Duration timeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(httpBase() + pathAndQuery)).timeout(timeout).GET();
        for (Map.Entry<String, String> header : ClusterAuth.httpHeaders(config.nodeName, config.cluster.secret, pathAndQuery).entrySet()) {
            builder.header(header.getKey(), header.getValue());
        }
        return builder.build();
    }

    private static String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    @Override
    public SoftwareRepository.Resolved software(ServiceSpec spec, JobManager.Reporter reporter) throws IOException {
        String query = "type=" + enc(spec.environment.software().name()) + "&version=" + enc(spec.version)
                + "&build=" + enc(spec.build) + "&custom=" + enc(spec.customJar);
        try {
            HttpResponse<String> response = http.send(signed("/cluster/software/resolve?" + query, Duration.ofMinutes(60)),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("Head-Node: " + response.statusCode() + " " + response.body());
            }
            JsonNode info = Json.tree(response.body());
            String build = info.path("build").asText();
            String fileName = Path.of(info.path("fileName").asText("server.jar")).getFileName().toString();
            String sha256 = info.path("sha256").asText();
            Integer javaMin = info.has("javaMin") ? info.path("javaMin").asInt() : null;
            Path jar = dataDir.resolve("software").resolve(spec.environment.software().folder())
                    .resolve(spec.version.replaceAll("[^A-Za-z0-9._+\\-]", "_"))
                    .resolve(build.replaceAll("[^A-Za-z0-9._+\\-]", "_")).resolve(fileName);
            if (Files.isRegularFile(jar) && Ids.sha256Hex(Files.readAllBytes(jar)).equalsIgnoreCase(sha256)) {
                return new SoftwareRepository.Resolved(jar, build, javaMin);
            }
            reporter.log("Lade " + fileName + " vom Head-Node");
            String downloadQuery = "type=" + enc(spec.environment.software().name()) + "&version=" + enc(spec.version)
                    + "&build=" + enc(build) + "&custom=" + enc(spec.customJar);
            HttpResponse<InputStream> download = http.send(signed("/cluster/software/download?" + downloadQuery,
                    Duration.ofMinutes(30)), HttpResponse.BodyHandlers.ofInputStream());
            if (download.statusCode() != 200) {
                download.body().close();
                throw new IOException("Download vom Head-Node fehlgeschlagen: " + download.statusCode());
            }
            Files.createDirectories(jar.getParent());
            Path tmp = jar.resolveSibling(fileName + ".part");
            try (InputStream in = download.body()) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            if (!Ids.sha256Hex(Files.readAllBytes(tmp)).equalsIgnoreCase(sha256)) {
                Files.deleteIfExists(tmp);
                throw new IOException("Prüfsumme der Server-Jar vom Head stimmt nicht");
            }
            Files.move(tmp, jar, StandardCopyOption.REPLACE_EXISTING);
            return new SoftwareRepository.Resolved(jar, build, javaMin);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Abgebrochen", e);
        }
    }

    private volatile java.util.function.Consumer<String> onHeadVersion;

    /** Called with the head node's NexoNet version after every successful connect. */
    public void onHeadVersion(java.util.function.Consumer<String> listener) {
        this.onHeadVersion = listener;
    }

    @Override
    public void copyTemplate(String template, Path target, boolean keepExisting) throws IOException {
        try {
            HttpResponse<InputStream> response = http.send(signed("/cluster/template?name=" + enc(template),
                    Duration.ofMinutes(10)), HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() == 404) {
                response.body().close();
                throw new IOException("Template nicht gefunden: " + template);
            }
            if (response.statusCode() != 200) {
                response.body().close();
                throw new IOException("Template " + template + " konnte nicht geladen werden: " + response.statusCode());
            }
            try (InputStream in = response.body()) {
                SafeFs.extractZip(in, target, 8L * 1024 * 1024 * 1024, keepExisting ? SafeFs.ONLY_PLUGIN_JARS : SafeFs.ALWAYS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Abgebrochen", e);
        }
    }
}
