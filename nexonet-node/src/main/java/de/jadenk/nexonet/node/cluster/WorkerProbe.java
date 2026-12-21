package de.jadenk.nexonet.node.cluster;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.util.Json;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

/** Authenticates without registering a worker or disturbing an existing connection. */
public final class WorkerProbe {
    private WorkerProbe() {
    }

    public static void main(String[] args) {
        if (args.length != 2 || !args[1].matches("[A-Za-z0-9_\\-]{2,32}")) {
            System.err.println("Aufruf: WorkerProbe <ws://head:port> <node-name>");
            System.exit(2);
        }
        try {
            String secret = new BufferedReader(new InputStreamReader(System.in)).readLine();
            if (secret == null || secret.isBlank()) throw new IllegalArgumentException("Secret fehlt");
            System.out.println("Verbindung und Anmeldung erfolgreich: " + check(args[0], args[1], secret));
        } catch (Exception e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            System.err.println("Worker-Test fehlgeschlagen: " + cause);
            System.exit(1);
        }
    }

    static String check(String address, String name, String secret) throws Exception {
        String base = address.replaceAll("/+$", "");
        URI uri = URI.create(base + "/cluster");
        if (!("ws".equals(uri.getScheme()) || "wss".equals(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || !"/cluster".equals(uri.getPath())) {
            throw new IllegalArgumentException("Head-Adresse muss ws://host:port oder wss://host:port sein");
        }
        CompletableFuture<String> result = new CompletableFuture<>();
        WebSocket socket = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
                .newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                .buildAsync(uri, new WebSocket.Listener() {
                    private final StringBuilder buffer = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                        buffer.append(data);
                        if (last) {
                            try {
                                JsonNode msg = Json.tree(buffer.toString());
                                buffer.setLength(0);
                                switch (msg.path("t").asText()) {
                                    case "challenge" -> {
                                        if (!msg.path("probe").asBoolean()) {
                                            result.completeExceptionally(new IllegalStateException(
                                                    "Head unterstützt diesen Test noch nicht; zuerst Head aktualisieren"));
                                        } else {
                                            ws.sendText(Json.write(Json.object().put("t", "auth").put("probe", true)
                                                    .put("node", name).put("mac",
                                                            ClusterAuth.wsMac(secret, name, msg.path("nonce").asText()))), true);
                                        }
                                    }
                                    case "probe_ok" -> result.complete(msg.path("head").asText() + " (Version "
                                            + msg.path("version").asText() + ")");
                                    case "error" -> result.completeExceptionally(new IllegalStateException(msg.path("message").asText()));
                                    default -> result.completeExceptionally(new IllegalStateException("Unerwartete Antwort vom Head"));
                                }
                            } catch (RuntimeException e) {
                                result.completeExceptionally(e);
                            }
                        }
                        ws.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
                        result.completeExceptionally(new IllegalStateException("Verbindung geschlossen: " + statusCode + " " + reason));
                        return null;
                    }

                    @Override
                    public void onError(WebSocket ws, Throwable error) {
                        result.completeExceptionally(error);
                    }
                }).get(12, TimeUnit.SECONDS);
        try {
            return result.get(15, TimeUnit.SECONDS);
        } finally {
            socket.abort();
        }
    }
}
