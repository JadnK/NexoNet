package de.jadenk.nexonet.api;

/** A registered event listener. {@link #cancel()} removes it again. */
public interface Subscription extends AutoCloseable {

    void cancel();

    @Override
    default void close() {
        cancel();
    }
}
