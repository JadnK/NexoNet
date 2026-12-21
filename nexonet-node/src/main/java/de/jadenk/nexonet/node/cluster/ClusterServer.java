package de.jadenk.nexonet.node.cluster;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.service.NodeEvents;
import de.jadenk.nexonet.node.service.ServiceSpec;
import de.jadenk.nexonet.node.service.ServiceState;
import de.jadenk.nexonet.node.software.SoftwareRepository;
import de.jadenk.nexonet.node.software.SoftwareType;
import de.jadenk.nexonet.node.template.TemplateService;
import de.jadenk.nexonet.node.util.Ids;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.UnauthorizedResponse;
import io.javalin.websocket.WsContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Head side of the cluster: workers connect here, authenticate with their node secret and then
 * receive RPCs (start/stop services, file access) while reporting their events back.
 */
public final class ClusterServer {

    private static final Logger LOG = LoggerFactory.getLogger(ClusterServer.class);

    public record SyncedService(ServiceSpec spec, ServiceState state, int port, long pid) {
    }

    public interface SyncHandler {
        void sync(String node, List<SyncedService> services);
    }

    private static final class Session {
        final String nonce = Ids.token(24);
        final Object lock = new Object();
        volatile RemoteNodeHandle handle;
    }

    private final NodeConfig config;
    private final NodeManager nodes;
    private final NodeEvents events;
    private final SyncHandler syncHandler;
    private final TemplateService templates;
    private final SoftwareRepository software;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, BackupDownload> backupDownloads = new ConcurrentHashMap<>();
    private Javalin app;

    private static final class BackupDownload {
        final String node;
        final InputStream input;
        final java.util.concurrent.atomic.AtomicBoolean claimed = new java.util.concurrent.atomic.AtomicBoolean();

        BackupDownload(String node, InputStream input) {
            this.node = node;
            this.input = input;
        }
    }

    @FunctionalInterface
    public interface BackupDownloadWork {
        void run(String token) throws java.io.IOException;
    }

    public void withBackupDownload(String node, InputStream input, BackupDownloadWork work) throws java.io.IOException {
        String token = Ids.token(32);
        BackupDownload download = new BackupDownload(node, input);
        backupDownloads.put(token, download);
        try (input) {
            work.run(token);
        } finally {
            backupDownloads.remove(token, download);
        }
    }

    public ClusterServer(NodeConfig config, NodeManager nodes, NodeEvents events, SyncHandler syncHandler,
                         TemplateService templates, SoftwareRepository software) {
        this.config = config;
        this.nodes = nodes;
        this.events = events;
        this.syncHandler = syncHandler;
        this.templates = templates;
        this.software = software;
    }

    public synchronized boolean running() {
        return app != null;
    }

    public synchronized void start() {
        if (app != null) {
            return;
        }
        app = Javalin.create(cfg -> {
            cfg.showJavalinBanner = false;
            cfg.jetty.modifyWebSocketServletFactory(factory -> {
                factory.setMaxTextMessageSize(160L * 1024 * 1024);
                factory.setIdleTimeout(Duration.ofMinutes(3));
            });
        });
        app.ws("/cluster", ws -> {
            ws.onConnect(ctx -> {
                Session session = new Session();
                sessions.put(ctx.sessionId(), session);
                ctx.enableAutomaticPings(25, TimeUnit.SECONDS);
                send(ctx, session, Json.object().put("t", "challenge").put("nonce", session.nonce)
                        .put("probe", true));
            });
            ws.onMessage(ctx -> handle(ctx, ctx.message()));
            ws.onClose(ctx -> closed(ctx.sessionId()));
            ws.onError(ctx -> closed(ctx.sessionId()));
        });
        app.get("/cluster/template", this::template);
        app.get("/cluster/software/resolve", this::resolveSoftware);
        app.get("/cluster/software/download", this::downloadSoftware);
        app.get("/cluster/backup", this::backupDownload);
        app.start(config.cluster.bindHost, config.cluster.port);
        LOG.info("Cluster-Port offen auf {}:{}", config.cluster.bindHost, config.cluster.port);
    }

    public synchronized void stop() {
        if (app != null) {
            app.stop();
            app = null;
        }
    }

    private static String remote(WsContext ctx) {
        try {
            return String.valueOf(ctx.session.getRemoteAddress()).replaceFirst("^/", "");
        } catch (RuntimeException e) {
            return "?";
        }
    }

    private void send(WsContext ctx, Session session, JsonNode message) {
        String text = Json.write(message);
        synchronized (session.lock) {
            if (ctx.session.isOpen()) {
                ctx.send(text);
            }
        }
    }

    private void handle(WsContext ctx, String raw) {
        Session session = sessions.get(ctx.sessionId());
        if (session == null) {
            ctx.closeSession(4000, "unknown session");
            return;
        }
        JsonNode message;
        try {
            message = Json.tree(raw);
        } catch (RuntimeException e) {
            ctx.closeSession(4000, "invalid json");
            return;
        }
        String type = message.path("t").asText();
        RemoteNodeHandle handle = session.handle;
        if (handle == null) {
            if (!type.equals("auth")) {
                ctx.closeSession(4001, "auth required");
                return;
            }
            String node = message.path("node").asText();
            String secret = nodes.secretOf(node).orElse(null);
            if (secret == null || !Ids.constantTimeEquals(ClusterAuth.wsMac(secret, node, session.nonce), message.path("mac").asText())) {
                LOG.warn("Abgelehnte Node-Verbindung von {} (Name '{}')", remote(ctx), node);
                send(ctx, session, Json.object().put("t", "error").put("message", "Authentifizierung fehlgeschlagen"));
                ctx.closeSession(4003, "forbidden");
                return;
            }
            if (message.path("probe").asBoolean(false)) {
                send(ctx, session, Json.object().put("t", "probe_ok").put("head", config.nodeName)
                        .put("version", de.jadenk.nexonet.node.Version.get()));
                ctx.closeSession(1000, "probe complete");
                return;
            }
            RemoteNodeHandle created = new RemoteNodeHandle(node, remote(ctx),
                    text -> {
                        synchronized (session.lock) {
                            if (ctx.session.isOpen()) {
                                ctx.send(text);
                            }
                        }
                    },
                    () -> ctx.closeSession(4004, "closed by head"));
            session.handle = created;
            nodes.attach(created);
            send(ctx, session, Json.object().put("t", "welcome").put("head", config.nodeName)
                    .put("version", de.jadenk.nexonet.node.Version.get()));
            LOG.info("Node {} verbunden ({})", node, remote(ctx));
            return;
        }
        String node = handle.name();
        switch (type) {
            case "rpc_result" -> handle.completeRpc(message);
            case "node_stats" -> {
                handle.updateStats(Json.convert(message.path("stats"), NodeHandle.NodeStats.class));
                nodes.publish();
            }
            case "service_state" -> events.serviceState(node, Json.convert(message.path("update"), NodeEvents.ServiceUpdate.class));
            case "service_log" -> {
                List<String> lines = new ArrayList<>();
                message.path("lines").forEach(l -> lines.add(l.asText()));
                events.serviceLog(node, message.path("service").asText(), lines);
            }
            case "service_stats" -> events.serviceStats(node, message.path("service").asText(),
                    message.path("cpu").asDouble(), message.path("rss").asLong());
            case "bridge_connected" -> events.bridgeConnected(node, message.path("service").asText());
            case "bridge_disconnected" -> events.bridgeDisconnected(node, message.path("service").asText());
            case "bridge_message" -> events.bridgeMessage(node, message.path("service").asText(), message.path("message"));
            case "sync" -> {
                List<SyncedService> services = new ArrayList<>();
                for (JsonNode entry : message.path("services")) {
                    services.add(Json.convert(entry, SyncedService.class));
                }
                syncHandler.sync(node, services);
            }
            default -> LOG.debug("Unbekannte Nachricht von {}: {}", node, type);
        }
    }

    private void closed(String sessionId) {
        Session session = sessions.remove(sessionId);
        if (session != null && session.handle != null) {
            LOG.info("Node {} getrennt", session.handle.name());
            nodes.detach(session.handle);
        }
    }

    /* ---------------------------------------------------------------- HTTP for workers */

    private String authorize(Context ctx) {
        String node = ctx.header(ClusterAuth.HEADER_NODE);
        String path = ctx.path() + (ctx.queryString() == null ? "" : "?" + ctx.queryString());
        String secret = node == null ? null : nodes.secretOf(node).orElse(null);
        if (!ClusterAuth.verifyHttp(secret, node, ctx.header(ClusterAuth.HEADER_TIME),
                ctx.header(ClusterAuth.HEADER_SIGNATURE), path)) {
            throw new UnauthorizedResponse("invalid node signature");
        }

        return node;
    }

    private void backupDownload(Context ctx) {
        String node = authorize(ctx);
        String token = ctx.queryParam("token");
        BackupDownload download = token == null ? null : backupDownloads.get(token);
        if (download == null || !download.node.equals(node) || !download.claimed.compareAndSet(false, true)) {
            throw new UnauthorizedResponse("backup download not available");
        }
        ctx.header("Cache-Control", "no-store");
        ctx.contentType("application/zip");
        ctx.result(download.input);
    }

    private void template(Context ctx) throws Exception {
        authorize(ctx);
        String name = ctx.queryParam("name");
        if (!templates.exists(name)) {
            ctx.status(404).result("template not found");
            return;
        }
        ctx.contentType("application/zip");
        templates.zip(name, ctx.outputStream());
    }

    private SoftwareRepository.Resolved ensure(Context ctx) throws Exception {
        authorize(ctx);
        SoftwareType type = SoftwareType.valueOf(ctx.queryParam("type"));
        return software.ensure(type, ctx.queryParam("version"), ctx.queryParam("build"), ctx.queryParam("custom"),
                JobManager.Reporter.NONE);
    }

    private void resolveSoftware(Context ctx) throws Exception {
        SoftwareRepository.Resolved resolved = ensure(ctx);
        ObjectNode result = Json.object();
        result.put("build", resolved.build());
        result.put("fileName", resolved.jar().getFileName().toString());
        if (resolved.javaMin() != null) {
            result.put("javaMin", resolved.javaMin());
        }
        result.put("sha256", Ids.sha256Hex(Files.readAllBytes(resolved.jar())));
        ctx.json(result);
    }

    private void downloadSoftware(Context ctx) throws Exception {
        SoftwareRepository.Resolved resolved = ensure(ctx);
        ctx.contentType("application/java-archive");
        ctx.header("Content-Length", String.valueOf(Files.size(resolved.jar())));
        try (InputStream in = Files.newInputStream(resolved.jar())) {
            in.transferTo(ctx.outputStream());
        }
    }
}
