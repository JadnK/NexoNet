package de.jadenk.nexonet.node.events;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * In-process publish/subscribe used to push live updates (service list, consoles, jobs,
 * nodes) to the web panel. Topics are plain strings such as {@code services} or
 * {@code console:Lobby-1}; a listener registered for {@code *} receives every event.
 */
public final class EventBus {

    public static final String SERVICES = "services";
    public static final String NODES = "nodes";
    public static final String JOBS = "jobs";
    public static final String TASKS = "tasks";
    public static final String AUDIT = "audit";

    private static final Logger LOG = LoggerFactory.getLogger(EventBus.class);

    private final Map<String, List<BiConsumer<String, Object>>> listeners = new ConcurrentHashMap<>();

    public Runnable subscribe(String topic, BiConsumer<String, Object> listener) {
        listeners.computeIfAbsent(topic, t -> new CopyOnWriteArrayList<>()).add(listener);
        return () -> {
            List<BiConsumer<String, Object>> list = listeners.get(topic);
            if (list != null) {
                list.remove(listener);
            }
        };
    }

    public void publish(String topic, Object payload) {
        deliver(topic, topic, payload);
        deliver("*", topic, payload);
    }

    private void deliver(String key, String topic, Object payload) {
        List<BiConsumer<String, Object>> list = listeners.get(key);
        if (list == null) {
            return;
        }
        for (BiConsumer<String, Object> listener : list) {
            try {
                listener.accept(topic, payload);
            } catch (RuntimeException e) {
                LOG.debug("Event listener for {} failed", topic, e);
            }
        }
    }
}
