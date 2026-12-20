package de.jadenk.nexonet.node.pluginapi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.auth.Permission;
import de.jadenk.nexonet.node.auth.PermissionSet;
import de.jadenk.nexonet.node.moderation.PunishmentService.Punishment;
import de.jadenk.nexonet.node.notify.Notifier;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.service.ServiceManager;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.protocol.Protocol;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The plugin API on the head: plugins on a server call it through their bridge, without panel URL or token.
 *
 * <p>Reading (services, tasks, players) is open to every server. Anything that changes the network needs a
 * grant on the caller's task ("Plugin-API" in the task editor) – a server cannot give itself rights, so a
 * plugin on one server never controls the network unless an admin allowed exactly that.
 */
public final class PluginApi {

    private static final Logger LOG = LoggerFactory.getLogger(PluginApi.class);
    private static final int MAX_PER_SECOND = 40;

    private final HeadServices s;
    private final ExecutorService worker = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "nexonet-plugin-api");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, Deque<Long>> calls = new ConcurrentHashMap<>();

    public PluginApi(HeadServices services) {
        this.s = services;
    }

    /** Thrown inside an operation; becomes {@code ok:false} with a status like HTTP. */
    static final class ApiError extends RuntimeException {
        final int status;

        ApiError(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    public void handle(ServiceInfo caller, JsonNode message, Consumer<JsonNode> reply) {
        long id = message.path("id").asLong(-1);
        String op = message.path("op").asText("");
        JsonNode args = message.path("args");
        if (!allowCall(caller.name)) {
            reply.accept(error(id, 429, "Zu viele API-Aufrufe – höchstens " + MAX_PER_SECOND + " pro Sekunde"));
            return;
        }
        worker.execute(() -> {
            ObjectNode result;
            try {
                Object data = call(caller, op, args);
                result = Json.object();
                result.put("t", Protocol.API_RESULT);
                result.put("id", id);
                result.put("ok", true);
                result.set("data", Json.toTree(data == null ? Map.of() : data));
            } catch (ApiError e) {
                result = error(id, e.status, e.getMessage());
            } catch (IllegalArgumentException e) {
                result = error(id, 400, e.getMessage());
            } catch (IOException e) {
                result = error(id, 409, e.getMessage());
            } catch (RuntimeException e) {
                LOG.warn("Plugin-API {} von {}: {}", op, caller.name, e.toString());
                result = error(id, 500, "Interner Fehler: " + e.getMessage());
            }
            reply.accept(result);
        });
    }

    private boolean allowCall(String service) {
        long now = System.currentTimeMillis();
        Deque<Long> list = calls.computeIfAbsent(service.toLowerCase(Locale.ROOT), k -> new ArrayDeque<>());
        synchronized (list) {
            while (!list.isEmpty() && now - list.peekFirst() > 1000) {
                list.removeFirst();
            }
            if (list.size() >= MAX_PER_SECOND) {
                return false;
            }
            list.addLast(now);
            return true;
        }
    }

    private static ObjectNode error(long id, int status, String text) {
        ObjectNode result = Json.object();
        result.put("t", Protocol.API_RESULT);
        result.put("id", id);
        result.put("ok", false);
        result.put("status", status);
        result.put("error", text == null ? "Fehler" : text);
        return result;
    }

    /* ---------------------------------------------------------------- operations */

    private Object call(ServiceInfo caller, String op, JsonNode a) throws IOException {
        PermissionSet grants = s.tasks().find(caller.task).map(t -> PermissionSet.of(t.apiPermissions)).orElse(PermissionSet.EMPTY);
        ServiceManager services = s.services();
        return switch (op) {
            // reading – open to every server
            case "services" -> services.listWithStopped();
            case "service" -> services.findAny(text(a, "name")).orElseThrow(() -> new ApiError(404, "Service nicht gefunden"));
            case "self" -> services.find(caller.name).orElse(caller);
            case "tasks" -> s.tasks().list().stream().map(PluginApi::taskView).toList();
            case "task" -> taskView(s.tasks().find(text(a, "name")).orElseThrow(() -> new ApiError(404, "Task nicht gefunden")));
            case "players" -> players();
            case "punishments" -> a.hasNonNull("uuid") ? s.punishments().history(text(a, "uuid")) : s.punishments().active();
            case "database" -> database(caller);
            case "subscribe" -> {
                services.subscribe(services.find(caller.name).orElse(caller));
                yield null;
            }
            // the caller's own service
            case "property" -> {
                services.setProperty(services.find(caller.name).orElse(caller), text(a, "key"),
                        a.path("value").isNull() || a.path("value").isMissingNode() ? null : a.path("value").asText());
                yield null;
            }
            // changes – need a grant on the caller's task
            case "start" -> {
                ServiceTask task = task(a);
                need(grants, Permission.SERVICES_POWER, task.name, caller);
                int count = Math.max(1, Math.min(20, a.path("count").asInt(1)));
                ServiceManager.Overrides overrides = overrides(a);
                List<String> started = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    started.add(services.start(task, overrides).name);
                }
                log(caller, "service.start", task.name, String.join(", ", started));
                yield Map.of("started", started);
            }
            case "startStatic" -> {
                ServiceInfo target = target(a);
                need(grants, Permission.SERVICES_POWER, target.task, caller);
                log(caller, "service.start", target.name, null);
                yield Map.of("started", List.of(services.startStatic(target.name).name));
            }
            case "stop", "restart", "kill" -> {
                ServiceInfo target = target(a);
                need(grants, Permission.SERVICES_POWER, target.task, caller);
                switch (op) {
                    case "stop" -> services.stop(target.name);
                    case "restart" -> services.restart(target.name);
                    default -> services.kill(target.name);
                }
                log(caller, "service." + op, target.name, null);
                yield null;
            }
            case "command" -> {
                ServiceInfo target = target(a);
                need(grants, Permission.SERVICES_COMMAND, target.task, caller);
                String line = text(a, "line");
                services.command(target.name, line);
                log(caller, "service.command", target.name, line);
                yield null;
            }
            case "console" -> {
                ServiceInfo target = target(a);
                need(grants, Permission.SERVICES_CONSOLE, target.task, caller);
                yield services.console(target.name, Math.max(1, Math.min(1000, a.path("lines").asInt(100))));
            }
            case "deleteStatic" -> {
                ServiceTask task = task(a);
                needGlobal(grants, Permission.TASKS_MANAGE, caller);
                String name = text(a, "name");
                if (!name.toLowerCase(Locale.ROOT).startsWith(task.name.toLowerCase(Locale.ROOT) + "-")) {
                    throw new IllegalArgumentException("Der Service gehört nicht zu diesem Task");
                }
                services.deleteStaticData(name);
                log(caller, "service.deleteData", name, null);
                yield null;
            }
            case "send" -> {
                ServiceInfo target = services.find(text(a, "target")).orElseThrow(() -> new ApiError(404, "Ziel-Service nicht gefunden"));
                need(grants, Permission.SERVICES_PLAYERS, target.task, caller);
                services.sendPlayer(uuid(a), target.name);
                yield null;
            }
            case "kick" -> {
                String uuid = uuid(a);
                ServiceInfo proxy = services.list().stream().filter(ServiceInfo::proxy)
                        .filter(i -> i.players.stream().anyMatch(p -> p.uuid().equalsIgnoreCase(uuid)))
                        .findFirst().orElseThrow(() -> new ApiError(404, "Spieler ist nicht online"));
                need(grants, Permission.SERVICES_PLAYERS, proxy.task, caller);
                services.kickPlayer(uuid, a.path("reason").asText(""));
                log(caller, "player.kick", uuid, a.path("reason").asText(""));
                yield null;
            }
            case "broadcast" -> {
                needGlobal(grants, Permission.SERVICES_COMMAND, caller);
                String text = text(a, "message");
                if (text.length() > 256) {
                    throw new IllegalArgumentException("Nachricht ist zu lang (max. 256 Zeichen)");
                }
                yield Map.of("proxies", services.broadcast(text));
            }
            case "punish" -> {
                needGlobal(grants, Permission.PLAYERS_PUNISH, caller);
                Punishment p = s.punishments().create(text(a, "kind"), text(a, "uuid"), text(a, "name"), text(a, "reason"),
                        a.path("duration").asLong(0), "Plugin auf " + caller.name);
                log(caller, "player." + p.kind(), p.name(), p.reason());
                s.notifier().send(Notifier.Kind.PUNISH, p.name() + (p.kind().equals("ban") ? " wurde gebannt" : " wurde gemutet"),
                        "Grund: " + p.reason() + " · von einem Plugin auf " + caller.name);
                yield p;
            }
            case "unpunish" -> {
                needGlobal(grants, Permission.PLAYERS_PUNISH, caller);
                yield Map.of("lifted", s.punishments().revokeActive(text(a, "uuid"), text(a, "kind"), "Plugin auf " + caller.name).isPresent());
            }
            case "createTask" -> {
                needGlobal(grants, Permission.TASKS_MANAGE, caller);
                ServiceTask task = Json.convert(a.path("task"), ServiceTask.class);
                if (task.templates == null || task.templates.isEmpty()) {
                    task.templates = ServiceTask.defaults(task.name, task.environment).templates;
                }
                task.validate();
                for (String template : task.templates) {
                    s.templates().createIfMissing(template);
                }
                task.apiPermissions = new ArrayList<>(); // rights for plugins are only given in the panel
                task.databaseAccess = false;
                task.category = ""; // categories decide panel access, so only the panel sets them
                task.validate();
                ServiceTask created = s.tasks().create(task);
                log(caller, "task.create", created.name, null);
                yield taskView(created);
            }
            case "updateTask" -> {
                ServiceTask existing = task(a);
                need(grants, Permission.TASKS_EDIT, existing.name, caller);
                // Only the fields the plugin sends change; the rest stays as it is.
                if (!a.path("task").isObject()) {
                    throw new IllegalArgumentException("task fehlt");
                }
                ObjectNode changes = ((ObjectNode) a.path("task")).deepCopy();
                changes.remove(List.of("name", "apiPermissions", "databaseAccess", "category"));
                ServiceTask update = Json.mapper().readerForUpdating(s.tasks().copy(existing.name).orElseThrow()).readValue(changes);
                update.apiPermissions = existing.apiPermissions; // rights for plugins are only given in the panel
                update.databaseAccess = existing.databaseAccess;
                update.category = existing.category;
                ServiceTask saved = s.tasks().update(existing.name, update);
                services.updatePersistentPaths(saved);
                log(caller, "task.update", saved.name, null);
                yield taskView(saved);
            }
            case "deleteTask" -> {
                ServiceTask existing = task(a);
                needGlobal(grants, Permission.TASKS_MANAGE, caller);
                s.tasks().delete(existing.name);
                services.stopTask(existing.name);
                log(caller, "task.delete", existing.name, null);
                yield null;
            }
            case "maintenance", "enabled" -> {
                ServiceTask existing = task(a);
                need(grants, Permission.TASKS_EDIT, existing.name, caller);
                boolean on = a.path("value").asBoolean();
                yield taskView(op.equals("maintenance") ? s.tasks().setMaintenance(existing.name, on) : s.tasks().setEnabled(existing.name, on));
            }
            default -> throw new ApiError(400, "Unbekannte API-Funktion: " + op + " – Bridge und Head auf dieselbe Version bringen");
        };
    }

    /** What plugins see of a task – without environment variables, JVM flags or API rights (may hold secrets). */
    /** Credentials of the network database – only for servers whose task has database access. */
    private Object database(ServiceInfo caller) {
        ServiceTask task = s.tasks().find(caller.task).orElseThrow(() -> new ApiError(404, "Task nicht gefunden"));
        if (!task.databaseAccess) {
            throw new ApiError(403, caller.task + " hat keinen Datenbank-Zugang – im Panel unter Datenbank freigeben");
        }
        return s.netdb().access().map(d -> {
            Map<String, Object> view = new java.util.LinkedHashMap<>();
            view.put("type", d.kind().id);
            view.put("host", d.host());
            view.put("port", d.port());
            view.put("database", d.database());
            view.put("user", d.user());
            view.put("password", d.password());
            view.put("url", d.jdbcUrl());
            return (Object) view;
        }).orElse(null);
    }

    static Map<String, Object> taskView(ServiceTask t) {
        java.util.LinkedHashMap<String, Object> view = new java.util.LinkedHashMap<>();
        view.put("name", t.name);
        view.put("environment", t.environment);
        view.put("version", t.version);
        view.put("memoryMb", t.memoryMb);
        view.put("minOnline", t.minOnline);
        view.put("maxOnline", t.maxOnline);
        view.put("maxPlayers", t.maxPlayers);
        view.put("staticServices", t.staticServices);
        view.put("enabled", t.enabled);
        view.put("maintenance", t.maintenance);
        view.put("fallback", t.fallback);
        view.put("templates", t.templates);
        return view;
    }

    private List<Map<String, Object>> players() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ServiceInfo proxy : s.services().list()) {
            if (!proxy.proxy()) {
                continue;
            }
            for (ServiceInfo.PlayerInfo player : proxy.players) {
                java.util.HashMap<String, Object> entry = new java.util.HashMap<>();
                entry.put("uuid", player.uuid());
                entry.put("name", player.name());
                entry.put("server", player.server());
                entry.put("proxy", proxy.name);
                result.add(entry);
            }
        }
        return result;
    }

    private void need(PermissionSet grants, Permission permission, String scope, ServiceInfo caller) {
        if (!grants.has(permission, scope)) {
            throw new ApiError(403, caller.task + " darf das nicht: " + permission.key() + "@" + scope
                    + " – im Panel am Task " + caller.task + " unter „Plugin-API“ freigeben");
        }
    }

    private void needGlobal(PermissionSet grants, Permission permission, ServiceInfo caller) {
        if (!grants.hasGlobal(permission)) {
            throw new ApiError(403, caller.task + " darf das nicht: " + permission.key()
                    + " – im Panel am Task " + caller.task + " unter „Plugin-API“ freigeben");
        }
    }

    private void log(ServiceInfo caller, String action, String target, String details) {
        s.audit().system("api." + action, target, "Plugin auf " + caller.name + (details == null ? "" : " · " + details));
    }

    private ServiceTask task(JsonNode a) {
        String name = a.hasNonNull("task") && a.get("task").isTextual() ? a.get("task").asText() : text(a, "name");
        return s.tasks().find(name).orElseThrow(() -> new ApiError(404, "Task " + name + " nicht gefunden"));
    }

    private ServiceInfo target(JsonNode a) {
        String name = text(a, "name");
        return s.services().findAny(name).orElseThrow(() -> new ApiError(404, "Service " + name + " nicht gefunden"));
    }

    private static String uuid(JsonNode a) {
        String uuid = text(a, "uuid").toLowerCase(Locale.ROOT);
        if (!uuid.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("Ungültige UUID");
        }
        return uuid;
    }

    private static String text(JsonNode a, String field) {
        JsonNode value = a.path(field);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException(field + " fehlt");
        }
        return value.asText();
    }

    private static ServiceManager.Overrides overrides(JsonNode a) {
        if (!a.has("overrides") || a.get("overrides").isNull()) {
            return null;
        }
        JsonNode o = a.get("overrides");
        return new ServiceManager.Overrides(
                o.has("templates") ? Json.mapper().convertValue(o.get("templates"), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() { }) : null,
                o.has("env") ? Json.mapper().convertValue(o.get("env"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() { }) : null,
                o.hasNonNull("memoryMb") ? o.get("memoryMb").asInt() : null,
                o.hasNonNull("maxPlayers") ? o.get("maxPlayers").asInt() : null,
                o.has("properties") ? Json.mapper().convertValue(o.get("properties"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() { }) : null);
    }
}
