package de.jadenk.nexonet.api;

/** A request to NexoNet failed: no connection, no permission, unknown task or service, or a timeout. */
public class NexoNetException extends RuntimeException {

    private final int status;

    public NexoNetException(String message) {
        this(message, 0, null);
    }

    public NexoNetException(String message, int status, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    /** HTTP status from NexoNet (e.g. 403 without permission, 404 unknown), or 0 if there was no answer. */
    public int status() {
        return status;
    }

    /** NexoNet answered 403: the API token's account lacks the permission for this. */
    public boolean forbidden() {
        return status == 403;
    }

    /** NexoNet answered 404: the task, service or player does not exist. */
    public boolean notFound() {
        return status == 404;
    }
}
