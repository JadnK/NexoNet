package de.jadenk.nexonet.api;

/** Lifecycle of a service, as NexoNet reports it. */
public enum ServiceState {
    /** Files are being copied and the server is set up. */
    PREPARING,
    /** The process runs, the server is still loading. */
    STARTING,
    /** The server is up and accepts players. */
    RUNNING,
    STOPPING,
    STOPPED,
    CRASHED,
    /** A state this version of the library does not know yet. */
    UNKNOWN;

    /** Whether the service still exists (it is not stopped or crashed). */
    public boolean alive() {
        return this != STOPPED && this != CRASHED;
    }

    /** Reads a state name from NexoNet; unknown names become {@link #UNKNOWN}. */
    public static ServiceState parse(String value) {
        try {
            return value == null ? UNKNOWN : valueOf(value);
        } catch (IllegalArgumentException e) {
            return UNKNOWN;
        }
    }
}
