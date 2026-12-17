package de.jadenk.nexonet.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A new service of a dynamic task with its own settings – e.g. a BedWars round on a specific map:
 *
 * <pre>{@code
 * api.startService(ServiceRequest.of("BedWars")
 *         .template("map-castle")          // copied after the task's templates
 *         .env("MAP", "Castle")             // System.getenv("MAP") in the round's plugin
 *         .property("map", "Castle")        // visible to every plugin at once
 *         .maxPlayers(8));
 * }</pre>
 */
public final class ServiceRequest {

    private final String task;
    private final List<String> templates = new ArrayList<>();
    private final Map<String, String> env = new LinkedHashMap<>();
    private final Map<String, String> properties = new LinkedHashMap<>();
    private Integer memoryMb;
    private Integer maxPlayers;

    private ServiceRequest(String task) {
        this.task = Objects.requireNonNull(task, "task");
    }

    /** Starts from the settings of {@code task}. */
    public static ServiceRequest of(String task) {
        return new ServiceRequest(task);
    }

    /** An extra template, copied after the task's own (later templates overwrite earlier files). */
    public ServiceRequest template(String template) {
        templates.add(template);
        return this;
    }

    /** An environment variable for the server process (not NEXONET_…). */
    public ServiceRequest env(String key, String value) {
        env.put(key, value);
        return this;
    }

    /** A service property set from the start, e.g. {@code property("mode", "4x2")}. */
    public ServiceRequest property(String key, String value) {
        properties.put(key, value);
        return this;
    }

    public ServiceRequest memoryMb(int memoryMb) {
        this.memoryMb = memoryMb;
        return this;
    }

    public ServiceRequest maxPlayers(int maxPlayers) {
        this.maxPlayers = maxPlayers;
        return this;
    }

    public String task() {
        return task;
    }

    public List<String> templates() {
        return List.copyOf(templates);
    }

    public Map<String, String> env() {
        return Map.copyOf(env);
    }

    public Map<String, String> properties() {
        return Map.copyOf(properties);
    }

    public Integer memoryMb() {
        return memoryMb;
    }

    public Integer maxPlayers() {
        return maxPlayers;
    }
}
