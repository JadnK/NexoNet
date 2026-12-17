package de.jadenk.nexonet.node.web;

import de.jadenk.nexonet.node.util.Threads;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.auth.AccessContext;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.auth.SessionService;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Json;
import io.javalin.Javalin;
import io.javalin.websocket.WsContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Live updates for the panel over one WebSocket per browser tab. Clients subscribe to topics;
 * every message is filtered by the user's permissions before it is sent.
 */
final class LiveSocket {

    private static final Logger LOG = LoggerFactory.getLogger(LiveSocket.class);

    private static final class Client {
        final WsContext ctx;
        final Set<String> topics = ConcurrentHashMap.newKeySet();
        final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>();
        final String token;
        final String ip;
        volatile AccessContext access;
        volatile boolean open = true;

        Client(WsContext ctx, AccessContext access, String token, String ip) {
            this.ctx = ctx;
            this.access = access;
            this.token = token;
            this.ip = ip;
        }
    }

    private final HeadServices s;
    private final WebServer web;
    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-live");
        thread.setDaemon(true);
        return thread;
    });

    LiveSocket(HeadServices services, WebServer web) {
        this.s = services;
        this.web = web;
    }

    void register(Javalin app) {
        app.ws("/api/ws", ws -> {
            ws.onConnect(this::connect);
            ws.onMessage(ctx -> message(ctx.sessionId(), ctx.message()));
            ws.onClose(ctx -> close(ctx.sessionId()));
            ws.onError(ctx -> close(ctx.sessionId()));
        });
        s.events().subscribe("*", this::dispatch);
        scheduler.scheduleAtFixedRate(this::revalidate, 30, 30, TimeUnit.SECONDS);
    }

    private static String cookie(WsContext ctx, String name) {
        String header = ctx.header("Cookie");
        if (header == null) {
            return null;
        }
        for (String part : header.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith(name + "=")) {
                return trimmed.substring(name.length() + 1);
            }
        }
        return null;
    }

    /**
     * Blocks cross-site WebSocket connections. Default ports are ignored, and behind a
     * trusted reverse proxy the forwarded host counts as well.
     */
    private boolean sameOrigin(String origin, String host, String forwardedHost) {
        String originHost;
        try {
            URI uri = URI.create(origin);
            if (uri.getHost() == null) {
                return false;
            }
            int port = uri.getPort();
            boolean defaultPort = port == -1 || (port == 80 && "http".equals(uri.getScheme()))
                    || (port == 443 && "https".equals(uri.getScheme()));
            originHost = defaultPort ? uri.getHost() : uri.getHost() + ":" + port;
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (stripDefaultPort(host).equalsIgnoreCase(originHost)) {
            return true;
        }
        return forwardedHost != null && s.config().web.trustForwardedHeaders
                && stripDefaultPort(forwardedHost.split(",")[0].trim()).equalsIgnoreCase(originHost);
    }

    private static String stripDefaultPort(String host) {
        return host.endsWith(":80") || host.endsWith(":443") ? host.substring(0, host.lastIndexOf(':')) : host;
    }

    private void connect(WsContext ctx) {
        // Reject cross-site WebSocket connections.
        String origin = ctx.header("Origin");
        String host = ctx.header("Host");
        if (origin != null && host != null && !sameOrigin(origin, host, ctx.header("X-Forwarded-Host"))) {
            LOG.warn("Live-Verbindung abgelehnt: Origin {} passt nicht zu Host {}. Hinter einem Reverse-Proxy "
                    + "den Host-Header weitergeben oder web.trustForwardedHeaders aktivieren.", origin, host);
            ctx.closeSession(4003, "origin");
            return;
        }
        String token = cookie(ctx, SessionService.COOKIE);
        String ip = String.valueOf(ctx.session.getRemoteAddress());
        Optional<AccessContext> access = web.resolveSession(token, ip);
        if (access.isEmpty()) {
            ctx.closeSession(4001, "unauthorized");
            return;
        }
        Client client = new Client(ctx, access.get(), token, ip);
        clients.put(ctx.sessionId(), client);
        ctx.enableAutomaticPings(20, TimeUnit.SECONDS);
        Threads.daemon("live-" + ctx.sessionId(), () -> pump(client));
    }

    private void pump(Client client) {
        while (client.open) {
            try {
                String message = client.queue.poll(5, TimeUnit.SECONDS);
                if (message != null && client.ctx.session.isOpen()) {
                    client.ctx.send(message);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                LOG.debug("Live-Update konnte nicht gesendet werden: {}", e.getMessage());
            }
        }
    }

    private void enqueue(Client client, String topic, Object data, boolean backlog) {
        if (client.queue.size() > 2000) {
            client.open = false;
            client.ctx.closeSession(1013, "too slow");
            return;
        }
        ObjectNode message = Json.object();
        message.put("topic", topic);
        message.set("data", Json.toTree(data));
        if (backlog) {
            message.put("backlog", true);
        }
        client.queue.add(Json.write(message));
    }

    private void close(String sessionId) {
        Client client = clients.remove(sessionId);
        if (client != null) {
            client.open = false;
        }
    }

    private void message(String sessionId, String raw) {
        Client client = clients.get(sessionId);
        if (client == null) {
            return;
        }
        JsonNode message;
        try {
            message = Json.tree(raw);
        } catch (RuntimeException e) {
            return;
        }
        String op = message.path("op").asText();
        String topic = message.path("topic").asText();
        switch (op) {
            case "sub" -> subscribe(client, topic);
            case "unsub" -> client.topics.remove(topic.toLowerCase(Locale.ROOT));
            case "cmd" -> command(client, message);
            default -> {
                // ignore
            }
        }
    }

    private void subscribe(Client client, String topic) {
        AccessContext access = client.access;
        String key = topic.toLowerCase(Locale.ROOT);
        if (key.startsWith("console:")) {
            Optional<ServiceInfo> info = s.services().find(topic.substring("console:".length()));
            if (info.isEmpty() || !access.can(Permission.SERVICES_CONSOLE, info.get().task)) {
                enqueue(client, "error", Map.of("message", "Keine Berechtigung für diese Konsole"), false);
                return;
            }
            client.topics.add(key);
            enqueue(client, key, s.services().console(info.get().name, 1000), true);
            return;
        }
        switch (key) {
            case EventBus.SERVICES -> {
                client.topics.add(key);
                enqueue(client, key, filterServices(access, s.services().listWithStopped()), false);
            }
            case EventBus.TASKS -> client.topics.add(key);
            case EventBus.NODES -> {
                if (access.can(Permission.NODES_VIEW)) {
                    client.topics.add(key);
                    enqueue(client, key, s.nodes().views(), false);
                }
            }
            case EventBus.JOBS -> client.topics.add(key);
            case EventBus.AUDIT -> {
                if (access.can(Permission.AUDIT_VIEW)) {
                    client.topics.add(key);
                }
            }
            default -> enqueue(client, "error", Map.of("message", "Unbekanntes Thema " + topic), false);
        }
    }

    private void command(Client client, JsonNode message) {
        String service = message.path("service").asText();
        String line = message.path("line").asText();
        Optional<ServiceInfo> info = s.services().find(service);
        if (info.isEmpty() || !client.access.can(Permission.SERVICES_COMMAND, info.get().task)) {
            enqueue(client, "error", Map.of("message", "Keine Berechtigung für Befehle auf " + service), false);
            return;
        }
        try {
            s.services().command(info.get().name, line);
            s.audit().log(client.access, "service.command", info.get().name, line);
        } catch (Exception e) {
            enqueue(client, "error", Map.of("message", e.getMessage() == null ? "Befehl fehlgeschlagen" : e.getMessage()), false);
        }
    }

    private static List<ServiceInfo> filterServices(AccessContext access, List<ServiceInfo> list) {
        return list.stream().filter(i -> access.can(Permission.SERVICES_VIEW, i.task)).toList();
    }

    @SuppressWarnings("unchecked")
    private void dispatch(String topic, Object payload) {
        String key = topic.toLowerCase(Locale.ROOT);
        for (Client client : clients.values()) {
            if (!client.topics.contains(key)) {
                continue;
            }
            AccessContext access = client.access;
            switch (key) {
                case EventBus.SERVICES -> enqueue(client, key, filterServices(access, (List<ServiceInfo>) payload), false);
                case EventBus.TASKS -> enqueue(client, key, ((List<ServiceTask>) payload).stream()
                        .filter(t -> access.can(Permission.TASKS_VIEW, t.name)).map(t -> t.name).toList(), false);
                case EventBus.JOBS -> {
                    JobManager.Job job = (JobManager.Job) payload;
                    if (access.permissions().isAdmin() || job.owner.equals(access.username())) {
                        enqueue(client, key, job, false);
                    }
                }
                case EventBus.AUDIT -> enqueue(client, key, (AuditLog.Entry) payload, false);
                default -> enqueue(client, key, payload, false);
            }
        }
    }

    /** Sessions can be revoked and roles can change – re-check every connection regularly. */
    private void revalidate() {
        for (Map.Entry<String, Client> entry : clients.entrySet()) {
            Client client = entry.getValue();
            Optional<AccessContext> access = web.resolveSession(client.token, client.ip);
            if (access.isEmpty()) {
                client.open = false;
                client.ctx.closeSession(4001, "session ended");
                clients.remove(entry.getKey());
            } else {
                client.access = access.get();
                client.topics.removeIf(topic -> topic.startsWith("console:")
                        && s.services().find(topic.substring(8)).map(i -> !client.access.can(Permission.SERVICES_CONSOLE, i.task)).orElse(false));
            }
        }
    }
}
