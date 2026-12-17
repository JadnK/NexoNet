package de.jadenk.nexonet.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.jadenk.nexonet.api.NexoNetException;
import de.jadenk.nexonet.api.spi.DefaultNexoNetApi;
import de.jadenk.nexonet.api.spi.NexoNetProvider;
import de.jadenk.nexonet.api.spi.Transport;
import de.jadenk.nexonet.protocol.Protocol;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The plugin API of this server: calls go through the bridge connection to NexoNet – no panel address or
 * token. NexoNet decides by this server's task what a plugin may do.
 */
public final class BridgeTransport implements Transport {

    private final BridgeClient client;
    private final BooleanSupplier mainThread;
    private final AtomicLong ids = new AtomicLong();
    private final Map<Long, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    private volatile Consumer<JsonArray> listener;
    private DefaultNexoNetApi api;

    public BridgeTransport(BridgeClient client, BooleanSupplier mainThread) {
        this.client = client;
        this.mainThread = mainThread;
    }

    /** Makes the API available to plugins ({@code NexoNetApi.get()}). */
    public void register() {
        api = new DefaultNexoNetApi(this);
        NexoNetProvider.register(api);
    }

    public void unregister() {
        if (api != null) {
            NexoNetProvider.unregister(api);
            api.close();
        }
    }

    @Override
    public boolean bridged() {
        return true;
    }

    @Override
    public JsonElement call(String op, JsonObject args) {
        if (mainThread.getAsBoolean()) {
            throw new IllegalStateException("NexoNet-API nicht im Main-Thread aufrufen – nutze api.async(...) "
                    + "oder den Async-Scheduler, sonst hängt der Server, bis NexoNet antwortet.");
        }
        awaitConnection();
        long id = ids.incrementAndGet();
        CompletableFuture<JsonObject> future = new CompletableFuture<>();
        pending.put(id, future);
        JsonObject request = BridgeClient.message(Protocol.API_REQUEST);
        request.addProperty("id", id);
        request.addProperty("op", op);
        request.add("args", args);
        client.send(request);
        JsonObject result;
        try {
            result = future.get(20, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new NexoNetException("NexoNet hat nicht rechtzeitig geantwortet (" + op + ")", 0, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NexoNetException("Anfrage an NexoNet unterbrochen", 0, e);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof NexoNetException n ? n : new NexoNetException(String.valueOf(e.getCause()), 0, e.getCause());
        } finally {
            pending.remove(id);
        }
        if (!result.has("ok") || !result.get("ok").getAsBoolean()) {
            throw new NexoNetException(BridgeClient.string(result, "error", "Fehler"), BridgeClient.integer(result, "status", 0), null);
        }
        return result.has("data") ? result.get("data") : new JsonObject();
    }

    private void awaitConnection() {
        long deadline = System.currentTimeMillis() + 15_000;
        while (!client.connected()) {
            if (System.currentTimeMillis() > deadline) {
                throw new NexoNetException("Keine Verbindung zu NexoNet", 0, null);
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new NexoNetException("Anfrage an NexoNet unterbrochen", 0, e);
            }
        }
    }

    @Override
    public void subscribe(Consumer<JsonArray> services) {
        listener = services;
        sendSubscribe();
    }

    private void sendSubscribe() {
        if (listener == null || !client.connected()) {
            return;
        }
        JsonObject request = BridgeClient.message(Protocol.API_REQUEST);
        request.addProperty("id", ids.incrementAndGet());
        request.addProperty("op", "subscribe");
        request.add("args", new JsonObject());
        client.send(request);
    }

    /** API answers and events from NexoNet; returns whether the message was for the API. */
    public boolean handle(String type, JsonObject message) {
        if (Protocol.API_RESULT.equals(type)) {
            CompletableFuture<JsonObject> future = pending.get(message.has("id") ? message.get("id").getAsLong() : -1);
            if (future != null) {
                future.complete(message);
            }
            return true;
        }
        if (Protocol.API_EVENT.equals(type)) {
            Consumer<JsonArray> current = listener;
            if (current != null && message.has("services") && message.get("services").isJsonArray()) {
                current.accept(message.getAsJsonArray("services"));
            }
            return true;
        }
        return false;
    }

    /** After (re)connecting: listen to events again. */
    public void onWelcome() {
        sendSubscribe();
    }

    public void onDisconnected() {
        NexoNetException lost = new NexoNetException("Verbindung zu NexoNet unterbrochen", 0, null);
        pending.values().forEach(future -> future.completeExceptionally(lost));
    }
}
