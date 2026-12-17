package de.jadenk.nexonet.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Settings for {@link NexoNetApi#createTask(TaskRequest)} and {@link NexoNetApi#updateTask(String, TaskRequest)}.
 * For an update only the fields you set change.
 *
 * <pre>{@code
 * api.createTask(TaskRequest.of("BedWars-Castle")
 *         .environment("PAPER").version("1.21.4")
 *         .memoryMb(2048).minOnline(0).maxOnline(10).maxPlayers(8)
 *         .templates("global-server", "bedwars", "map-castle"));
 * }</pre>
 */
public final class TaskRequest {

    private final Map<String, Object> fields = new LinkedHashMap<>();

    private TaskRequest(String name) {
        if (name != null) {
            fields.put("name", name);
        }
    }

    /** A new task with this name (for {@code createTask}). */
    public static TaskRequest of(String name) {
        return new TaskRequest(name);
    }

    /** Only changes (for {@code updateTask}). */
    public static TaskRequest changes() {
        return new TaskRequest(null);
    }

    /** PAPER, PURPUR, FOLIA, SPIGOT, FABRIC, VELOCITY, BUNGEECORD … */
    public TaskRequest environment(String environment) {
        return set("environment", environment);
    }

    public TaskRequest version(String version) {
        return set("version", version);
    }

    public TaskRequest memoryMb(int memoryMb) {
        return set("memoryMb", memoryMb);
    }

    public TaskRequest minOnline(int minOnline) {
        return set("minOnline", minOnline);
    }

    /** -1 = no limit. */
    public TaskRequest maxOnline(int maxOnline) {
        return set("maxOnline", maxOnline);
    }

    public TaskRequest maxPlayers(int maxPlayers) {
        return set("maxPlayers", maxPlayers);
    }

    public TaskRequest staticServices(boolean staticServices) {
        return set("staticServices", staticServices);
    }

    public TaskRequest fallback(boolean fallback) {
        return set("fallback", fallback);
    }

    public TaskRequest enabled(boolean enabled) {
        return set("enabled", enabled);
    }

    public TaskRequest templates(String... templates) {
        return set("templates", List.of(templates));
    }

    /** Any other task field by its JSON name (see the panel's task API). */
    public TaskRequest set(String field, Object value) {
        fields.put(field, value);
        return this;
    }

    public Map<String, Object> fields() {
        return Map.copyOf(fields);
    }
}
