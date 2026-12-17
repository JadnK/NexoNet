package de.jadenk.nexonet.bridge.ranks;

import com.google.gson.JsonObject;
import de.jadenk.nexonet.bridge.BridgeClient;
import de.jadenk.nexonet.protocol.Protocol;

/**
 * In-game ranks from NexoNet, applied through LuckPerms. Without LuckPerms on this server it does
 * nothing except telling NexoNet so.
 */
public interface Ranks {

    /** Reports whether LuckPerms runs here. Called after every (re)connect. */
    void onWelcome();

    /** Applies NexoNet's full state of ranks and player ranks. */
    void apply(JsonObject sync);

    void close();

    /**
     * @param plugin          the platform plugin instance (needed to subscribe to LuckPerms events)
     * @param luckPermsLoaded whether LuckPerms is installed and enabled on this server
     */
    static Ranks create(Object plugin, BridgeClient client, BridgeClient.Log log, boolean luckPermsLoaded) {
        if (luckPermsLoaded) {
            try {
                // Loaded reflectively so servers without LuckPerms never touch its classes.
                return (Ranks) Class.forName("de.jadenk.nexonet.bridge.ranks.RankSync")
                        .getConstructor(Object.class, BridgeClient.class, BridgeClient.Log.class)
                        .newInstance(plugin, client, log);
            } catch (ReflectiveOperationException | LinkageError e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                log.warn("LuckPerms gefunden, aber die Anbindung an NexoNet ist fehlgeschlagen: " + cause);
            }
        }
        return new Ranks() {
            @Override
            public void onWelcome() {
                JsonObject status = BridgeClient.message(Protocol.PERM_STATUS);
                status.addProperty("luckperms", "");
                client.send(status);
            }

            @Override
            public void apply(JsonObject sync) {
                // no LuckPerms on this server
            }

            @Override
            public void close() {
            }
        };
    }
}
