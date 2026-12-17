package de.jadenk.nexonet.api.spi;

import de.jadenk.nexonet.api.NexoNetApi;

/** Where the NexoNet bridge registers the API of the server it runs on. Not for plugins. */
public final class NexoNetProvider {

    private static volatile NexoNetApi instance;

    private NexoNetProvider() {
    }

    public static void register(NexoNetApi api) {
        instance = api;
    }

    public static void unregister(NexoNetApi api) {
        if (instance == api) {
            instance = null;
        }
    }

    public static NexoNetApi get() {
        return instance;
    }
}
