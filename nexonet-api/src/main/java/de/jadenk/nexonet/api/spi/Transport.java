package de.jadenk.nexonet.api.spi;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.function.Consumer;

/**
 * How the API reaches NexoNet: through the bridge of the server it runs on, or over HTTP with a token.
 * Not for plugins – they use {@link de.jadenk.nexonet.api.NexoNetApi}.
 */
public interface Transport extends AutoCloseable {

    /**
     * Runs one API operation and waits for the answer.
     *
     * @throws de.jadenk.nexonet.api.NexoNetException when NexoNet refuses it or cannot be reached
     */
    JsonElement call(String op, JsonObject args);

    /** Delivers the full service list now and on every change (events). */
    void subscribe(Consumer<JsonArray> services);

    /** Whether this transport talks through the bridge (no panel address or token). */
    boolean bridged();

    @Override
    default void close() {
    }
}
