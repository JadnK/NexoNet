package de.jadenk.nexonet.node.util;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Platform-thread helpers. NexoNet deliberately avoids virtual threads for work that blocks on
 * process pipes or inside synchronized sections: on small machines (2 cores) a few server
 * consoles would otherwise pin every carrier thread and stall the whole node.
 */
public final class Threads {

    private Threads() {
    }

    public static ExecutorService pool(String name) {
        AtomicInteger counter = new AtomicInteger();
        return new ThreadPoolExecutor(0, 256, 60, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, name + "-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    public static Thread daemon(String name, Runnable runnable) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
