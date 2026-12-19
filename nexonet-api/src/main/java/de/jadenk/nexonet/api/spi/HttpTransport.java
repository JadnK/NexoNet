package de.jadenk.nexonet.api.spi;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.jadenk.nexonet.api.NexoNetException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** The API over HTTP with a panel address and API token – for programs outside the network. */
public final class HttpTransport implements Transport {

    private static final Gson GSON = new Gson();

    private final URI base;
    private final String token;
    private final Duration timeout;
    private final HttpClient http;
    private ScheduledExecutorService poller;

    public HttpTransport(String url, String token, Duration timeout) {
        String clean = Objects.requireNonNull(url, "url").trim();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (clean.endsWith("/api")) {
            clean = clean.substring(0, clean.length() - 4);
        }
        this.base = URI.create(clean + "/");
        this.token = Objects.requireNonNull(token, "token").trim();
        if (!this.token.startsWith("nxt_")) {
            throw new IllegalArgumentException("Ein NexoNet-API-Token beginnt mit nxt_ (Panel → Konto → API-Tokens)");
        }
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    @Override
    public boolean bridged() {
        return false;
    }

    @Override
    public JsonElement call(String op, JsonObject a) {
        return switch (op) {
            case "services" -> get("api/services");
            case "service" -> get("api/services/" + path(s(a, "name")));
            case "self" -> {
                String self = System.getenv("NEXONET_SERVICE");
                if (self == null || self.isBlank()) {
                    throw new NexoNetException("Dieses Programm läuft in keinem NexoNet-Service", 404, null);
                }
                yield get("api/services/" + path(self));
            }
            case "tasks" -> get("api/tasks");
            case "task" -> get("api/tasks/" + path(s(a, "name")));
            case "players" -> get("api/players");
            case "punishments" -> a.has("uuid") ? get("api/punishments?uuid=" + path(s(a, "uuid"))) : get("api/punishments");
            case "database" -> {
                JsonElement result = get("api/database/connection");
                yield result.isJsonObject() ? result.getAsJsonObject().get("database") : null;
            }
            case "property" -> throw new NexoNetException("Eigenschaften setzt ein Plugin über die Bridge (NexoNetApi.get())", 400, null);
            case "start" -> {
                JsonObject body = new JsonObject();
                body.addProperty("task", s(a, "task"));
                body.add("count", a.get("count"));
                if (a.has("overrides")) {
                    a.getAsJsonObject("overrides").entrySet().forEach(e -> body.add(e.getKey(), e.getValue()));
                }
                yield post("api/services", body);
            }
            case "startStatic" -> post("api/services/" + path(s(a, "name")) + "/start", new JsonObject());
            case "stop", "restart", "kill" -> post("api/services/" + path(s(a, "name")) + "/" + op, new JsonObject());
            case "command" -> post("api/services/" + path(s(a, "name")) + "/command", obj("line", s(a, "line")));
            case "console" -> get("api/services/" + path(s(a, "name")) + "/console?lines=" + a.get("lines").getAsInt());
            case "deleteStatic" -> request("DELETE", "api/tasks/" + path(s(a, "task")) + "/static/" + path(s(a, "name")), null);
            case "send" -> post("api/players/" + path(s(a, "uuid")) + "/send", obj("target", s(a, "target")));
            case "kick" -> post("api/players/" + path(s(a, "uuid")) + "/kick", obj("reason", s(a, "reason")));
            case "broadcast" -> post("api/network/broadcast", obj("message", s(a, "message")));
            case "punish" -> {
                JsonObject body = a.deepCopy();
                yield post("api/punishments", body);
            }
            case "unpunish" -> post("api/punishments/revoke-active", a.deepCopy());
            case "createTask" -> post("api/tasks", a.getAsJsonObject("task"));
            case "updateTask" -> {
                // The panel replaces a task as a whole – start from the current settings and apply the changes.
                String name = s(a, "name");
                JsonObject task = get("api/tasks/" + path(name)).getAsJsonObject();
                a.getAsJsonObject("task").entrySet().forEach(e -> task.add(e.getKey(), e.getValue()));
                task.addProperty("name", name);
                yield request("PUT", "api/tasks/" + path(name), task);
            }
            case "deleteTask" -> request("DELETE", "api/tasks/" + path(s(a, "name")), null);
            case "maintenance", "enabled" -> post("api/tasks/" + path(s(a, "name")) + "/" + op, obj("enabled", a.get("value").getAsBoolean()));
            default -> throw new NexoNetException("Unbekannte Funktion " + op, 400, null);
        };
    }

    @Override
    public synchronized void subscribe(Consumer<JsonArray> services) {
        if (poller != null) {
            return;
        }
        poller = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "nexonet-api-events");
            thread.setDaemon(true);
            return thread;
        });
        poller.scheduleWithFixedDelay(() -> {
            try {
                services.accept(get("api/services").getAsJsonArray());
            } catch (RuntimeException e) {
                // NexoNet briefly not reachable – try again next time
            }
        }, 0, 2, TimeUnit.SECONDS);
    }

    @Override
    public synchronized void close() {
        if (poller != null) {
            poller.shutdownNow();
        }
    }

    /* ---------------------------------------------------------------- http */

    private JsonElement get(String path) {
        return request("GET", path, null);
    }

    private JsonElement post(String path, JsonObject body) {
        return request("POST", path, body);
    }

    private JsonElement request(String method, String path, JsonObject body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path))
                .timeout(timeout)
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .header("User-Agent", "nexonet-api");
        if (body != null) {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(GSON.toJson(body), StandardCharsets.UTF_8));
        } else {
            request.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new NexoNetException("NexoNet unter " + base + " nicht erreichbar: " + e.getMessage(), 0, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NexoNetException("Anfrage an NexoNet unterbrochen", 0, e);
        }
        String text = response.body() == null ? "" : response.body();
        JsonElement json;
        try {
            json = text.isBlank() ? new JsonObject() : JsonParser.parseString(text);
        } catch (RuntimeException e) {
            throw new NexoNetException("Keine gültige Antwort von NexoNet (HTTP " + response.statusCode() + ")", response.statusCode(), e);
        }
        if (response.statusCode() >= 400) {
            String error = json.isJsonObject() && json.getAsJsonObject().has("error")
                    ? json.getAsJsonObject().get("error").getAsString()
                    : "HTTP " + response.statusCode();
            throw new NexoNetException(error, response.statusCode(), null);
        }
        return json;
    }

    private static JsonObject obj(String key, Object value) {
        JsonObject o = new JsonObject();
        o.add(key, GSON.toJsonTree(value));
        return o;
    }

    private static String s(JsonObject a, String key) {
        JsonElement value = a.get(key);
        if (value == null || value.isJsonNull()) {
            throw new IllegalArgumentException(key + " fehlt");
        }
        return value.getAsString();
    }

    private static String path(String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

}
