package de.jadenk.nexonet.node.task;

import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.util.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Stores tasks in the database and keeps an in-memory copy for the scheduler. */
public final class TaskService implements de.jadenk.nexonet.node.auth.ScopeIndex {

    private final Database db;
    private final EventBus events;
    private final Map<String, ServiceTask> tasks = new ConcurrentHashMap<>();
    private final List<Consumer<ServiceTask>> changeListeners = new CopyOnWriteArrayList<>();

    public TaskService(Database db, EventBus events) {
        this.db = db;
        this.events = events;
        db.query("SELECT data FROM tasks", rs -> {
            ServiceTask task = Json.read(rs.getString(1), ServiceTask.class);
            tasks.put(key(task.name), task);
            return null;
        });
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    public void onChange(Consumer<ServiceTask> listener) {
        changeListeners.add(listener);
    }

    public List<ServiceTask> list() {
        List<ServiceTask> list = new ArrayList<>(tasks.values());
        list.sort(Comparator.comparingInt((ServiceTask t) -> t.startOrder).thenComparing(t -> t.name.toLowerCase(Locale.ROOT)));
        return list;
    }

    @Override
    public String categoryOf(String task) {
        return find(task).map(t -> t.category == null ? "" : t.category).orElse("");
    }

    @Override
    public java.util.Set<String> tasksUsingTemplate(String template) {
        java.util.Set<String> result = new java.util.LinkedHashSet<>();
        if (template == null || template.equals("global-server") || template.equals("global-proxy")) {
            return result;
        }
        for (ServiceTask task : tasks.values()) {
            if (task.templates != null && task.templates.stream().anyMatch(t -> t.equalsIgnoreCase(template))) {
                result.add(task.name);
            }
        }
        return result;
    }

    /** Categories in use, sorted. */
    public List<String> categories() {
        return tasks.values().stream().map(t -> t.category == null ? "" : t.category).filter(c -> !c.isEmpty())
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    public Optional<ServiceTask> find(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(tasks.get(key(name)));
    }

    /** Returns a deep copy so callers cannot mutate the cached instance by accident. */
    public Optional<ServiceTask> copy(String name) {
        return find(name).map(task -> Json.read(Json.write(task), ServiceTask.class));
    }

    public synchronized ServiceTask create(ServiceTask task) {
        task.validate();
        if (tasks.containsKey(key(task.name))) {
            throw new IllegalArgumentException("Ein Task mit diesem Namen existiert bereits");
        }
        long now = System.currentTimeMillis();
        db.update("INSERT INTO tasks (name, data, created_at, updated_at) VALUES (?, ?, ?, ?)",
                task.name, Json.write(task), now, now);
        tasks.put(key(task.name), task);
        changed(task);
        return task;
    }

    public synchronized ServiceTask update(String name, ServiceTask task) {
        ServiceTask existing = find(name).orElseThrow(() -> new IllegalArgumentException("Task nicht gefunden"));
        task.name = existing.name;
        task.validate();
        db.update("UPDATE tasks SET data = ?, updated_at = ? WHERE name = ?",
                Json.write(task), System.currentTimeMillis(), existing.name);
        tasks.put(key(task.name), task);
        changed(task);
        return task;
    }

    public synchronized void delete(String name) {
        ServiceTask existing = find(name).orElseThrow(() -> new IllegalArgumentException("Task nicht gefunden"));
        db.update("DELETE FROM tasks WHERE name = ?", existing.name);
        tasks.remove(key(existing.name));
        events.publish(EventBus.TASKS, list());
    }

    public synchronized ServiceTask setMaintenance(String name, boolean maintenance) {
        ServiceTask task = copy(name).orElseThrow(() -> new IllegalArgumentException("Task nicht gefunden"));
        task.maintenance = maintenance;
        return update(name, task);
    }

    public synchronized ServiceTask setEnabled(String name, boolean enabled) {
        ServiceTask task = copy(name).orElseThrow(() -> new IllegalArgumentException("Task nicht gefunden"));
        task.enabled = enabled;
        return update(name, task);
    }

    private void changed(ServiceTask task) {
        for (Consumer<ServiceTask> listener : changeListeners) {
            listener.accept(task);
        }
        events.publish(EventBus.TASKS, list());
    }
}
