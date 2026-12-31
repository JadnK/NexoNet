package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.cluster.NodeHandle;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Json;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Archives a disabled dynamic task's templates and per-node persistent data. */
public final class DynamicBackup {
    private final HeadServices s;
    private final BackupStore store;

    public DynamicBackup(HeadServices s) {
        this.s = s;
        this.store = new BackupStore(s.dataDir().resolve("backup").resolve(".dynamic"));
    }

    public Path create(String name) throws IOException {
        Path[] result = new Path[1];
        s.services().withStoppedDynamicBackup(name, task -> result[0] = create(task));
        return result[0];
    }

    /** For a backup on the nightly restart: the task stays enabled, {@code withTaskStopped} keeps it stopped. */
    public Path createWhileLocked(String name) throws IOException {
        ServiceTask task = s.services().lockedTask(name);
        if (task.staticServices) throw new IOException("Task ist nicht dynamisch");
        return create(task);
    }

    private Path create(ServiceTask task) throws IOException {
        Path[] result = new Path[1];
        {
            String json = Json.write(task);
            var views = s.nodes().views();
            if (views.stream().noneMatch(view -> view.name().equalsIgnoreCase(s.nodes().localName()))
                    && java.nio.file.Files.exists(s.dataDir().resolve("services").resolve("persistent")
                    .resolve(task.name.toLowerCase(java.util.Locale.ROOT)), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Head-Node hostet keine Services, enthält aber dauerhafte Task-Dateien");
            }
            List<NodeHandle> nodes = new ArrayList<>();
            for (var view : views) {
                if (!view.connected()) throw new IOException("Node " + view.name() + " ist nicht verbunden");
                nodes.add(s.nodes().handle(view.name()).orElseThrow(() -> new IOException("Node nicht verbunden: " + view.name())));
            }
            result[0] = store.createDynamic(task.name, json, s.templates().root(), task.effectiveTemplates(), nodes, () -> {
                var current = s.tasks().copy(task.name).orElseThrow(() -> new IOException("Task wurde gelöscht"));
                if (!json.equals(Json.write(current))) throw new IOException("Task wurde während des Backups geändert");
                var now = s.nodes().views();
                if (now.size() != nodes.size()) throw new IOException("Node-Liste wurde während des Backups geändert");
                for (NodeHandle node : nodes) {
                    if (!node.connected() || s.nodes().handle(node.name()).orElse(null) != node) {
                        throw new IOException("Node wurde während des Backups getrennt: " + node.name());
                    }
                    node.listPersistentBackup(task.name, "");
                }
            });
        }
        return result[0];
    }

    public List<BackupStore.Entry> list() throws IOException {
        return store.list();
    }

    public InputStream open(String task, String file) throws IOException {
        return store.open(task, file);
    }

    public java.nio.file.Path path(String task, String file) throws IOException {
        return store.path(task, file);
    }
}
