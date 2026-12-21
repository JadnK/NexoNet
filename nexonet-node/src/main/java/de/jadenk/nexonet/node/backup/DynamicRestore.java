package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.cluster.NodeHandle;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.util.SafeFs;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Restores a dynamic task backup ({@link DynamicBackup}): task configuration, templates and the dauerhafte Dateien on
 * every node, as one operation.
 *
 * <p>Everything is unpacked and checked first, then swapped in (nodes, templates, configuration). If one part fails,
 * the parts already swapped are put back. A template that other tasks use as well is only replaced when the operator
 * chose it and all those tasks are stopped. A node of the backup or of the cluster is never left out silently: it has
 * to be connected, or the operator excludes it by name.
 */
public final class DynamicRestore {

    private static final long MAX_BYTES = 1024L * 1024 * 1024 * 1024;

    /** A template in the backup: who else uses it, who of them runs, and whether it can be replaced right now. */
    public record TemplatePart(String name, boolean exists, List<String> usedBy, List<String> running, boolean shared) {
    }

    /**
     * A node concerned by the restore: in the backup, or in the cluster today (then its current dauerhafte Dateien of
     * the task are replaced by the backup's state, i.e. by nothing when the node was not part of it).
     */
    public record NodePart(String name, boolean inBackup, boolean registered, boolean connected, int files) {
    }

    public record Plan(String task, String file, long createdAt, boolean taskExists, boolean taskEnabled, int taskRunning,
                       List<TemplatePart> templates, List<NodePart> nodes) {
    }

    /** What the operator chose: templates to replace, nodes to leave out (by name, never implicitly). */
    public record Choice(List<String> templates, List<String> skipNodes) {
        public Choice {
            templates = templates == null ? List.of() : List.copyOf(templates);
            skipNodes = skipNodes == null ? List.of() : List.copyOf(skipNodes);
        }
    }

    public record Result(List<String> restored, Map<String, String> previous, List<String> skippedNodes,
                         List<String> warnings) {
    }

    public interface Progress {
        void step(String message);
    }

    private final HeadServices s;
    private final BackupStore store;
    private final NodeRestore nodes;

    public DynamicRestore(HeadServices s, BackupStore store) {
        this.s = s;
        this.store = store;
        this.nodes = new NodeRestore(s.cluster());
    }

    /* ---------------------------------------------------------------- plan */

    private record Contents(ServiceTask task, List<String> templates, Map<String, Integer> nodeFiles) {
    }

    private static Contents read(Path archive, String expectedTask) throws IOException {
        ServiceTask task = null;
        java.util.Set<String> templates = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, Integer> nodeFiles = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                String[] parts = name.split("/", -1);
                if (name.equals("task.json")) {
                    try (var in = zip.getInputStream(entry)) {
                        task = Json.read(new String(in.readNBytes(1024 * 1024), java.nio.charset.StandardCharsets.UTF_8),
                                ServiceTask.class);
                    }
                } else if (parts.length >= 3 && parts[0].equals("templates") && parts[1].matches("[A-Za-z0-9_-]{1,32}")) {
                    templates.add(parts[1]);
                } else if (parts.length >= 4 && parts[0].equals("nodes") && parts[1].matches("[A-Za-z0-9_-]{1,32}")
                        && parts[2].equals("persistent")) {
                    nodeFiles.merge(parts[1], entry.isDirectory() || parts[parts.length - 1].isEmpty() ? 0 : 1, Integer::sum);
                } else {
                    throw new IOException("Kein dynamisches Task-Backup (unerwarteter Eintrag " + name + ")");
                }
            }
        }
        if (task == null) {
            throw new IOException("Backup enthält keine Task-Konfiguration (task.json)");
        }
        if (task.name == null || !task.name.equalsIgnoreCase(expectedTask)) {
            throw new IOException("Backup gehört zu Task " + task.name + ", nicht zu " + expectedTask);
        }
        if (task.staticServices) {
            throw new IOException("Backup enthält einen statischen Task");
        }
        return new Contents(task, List.copyOf(templates), nodeFiles);
    }

    public Plan plan(String task, String file) throws IOException {
        Path archive = store.path(task, file);
        Contents contents = read(archive, task);
        var current = s.tasks().copy(task);
        List<TemplatePart> templates = new ArrayList<>();
        for (String template : contents.templates()) {
            List<String> usedBy = new ArrayList<>();
            List<String> running = new ArrayList<>();
            for (ServiceTask other : s.tasks().list()) {
                boolean uses = other.effectiveTemplates().stream().anyMatch(t -> t.equalsIgnoreCase(template));
                if (uses || other.name.equalsIgnoreCase(task)) {
                    if (uses) {
                        usedBy.add(other.name);
                    }
                    if (uses && !s.services().byTask(other.name).isEmpty()) {
                        running.add(other.name);
                    }
                }
            }
            boolean shared = usedBy.stream().anyMatch(t -> !t.equalsIgnoreCase(task));
            templates.add(new TemplatePart(template, s.templates().exists(template), usedBy, running, shared));
        }
        Map<String, NodePart> nodeParts = new LinkedHashMap<>();
        for (var view : s.nodes().views()) {
            nodeParts.put(view.name().toLowerCase(Locale.ROOT), new NodePart(view.name(),
                    contents.nodeFiles().containsKey(view.name()), true, view.connected(),
                    contents.nodeFiles().getOrDefault(view.name(), 0)));
        }
        contents.nodeFiles().forEach((node, files) -> nodeParts.putIfAbsent(node.toLowerCase(Locale.ROOT),
                new NodePart(node, true, false, false, files)));
        long createdAt = Long.parseLong(file.substring(0, 19));
        return new Plan(contents.task().name, file, createdAt, current.isPresent(), current.map(t -> t.enabled).orElse(false),
                current.map(t -> s.services().byTask(t.name).size()).orElse(0), templates, List.copyOf(nodeParts.values()));
    }

    /* ---------------------------------------------------------------- restore */

    public Result restore(String task, String file, Choice choice, Progress progress) throws IOException {
        Plan plan = plan(task, file);
        Path archive = store.path(task, file);
        for (String chosen : choice.templates()) {
            if (plan.templates().stream().noneMatch(t -> t.name().equalsIgnoreCase(chosen))) {
                throw new IOException("Template " + chosen + " ist nicht im Backup");
            }
        }
        for (String skipped : choice.skipNodes()) {
            if (plan.nodes().stream().noneMatch(n -> n.name().equalsIgnoreCase(skipped))) {
                throw new IOException("Node " + skipped + " betrifft dieses Backup nicht");
            }
        }
        List<NodePart> targets = new ArrayList<>();
        for (NodePart node : plan.nodes()) {
            if (choice.skipNodes().stream().anyMatch(n -> n.equalsIgnoreCase(node.name()))) {
                continue;
            }
            if (!node.registered()) {
                throw new IOException("Node " + node.name() + " aus dem Backup gibt es nicht mehr – ausdrücklich auslassen, "
                        + "um ihre dauerhaften Dateien nicht wiederherzustellen");
            }
            if (!node.connected()) {
                throw new IOException("Node " + node.name() + " ist nicht verbunden – verbinden oder ausdrücklich auslassen");
            }
            targets.add(node);
        }
        List<TemplatePart> templates = plan.templates().stream()
                .filter(t -> choice.templates().stream().anyMatch(c -> c.equalsIgnoreCase(t.name()))).toList();
        java.util.Set<String> alsoStopped = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        templates.forEach(t -> alsoStopped.addAll(t.usedBy()));
        alsoStopped.removeIf(t -> t.equalsIgnoreCase(task));

        Result[] result = new Result[1];
        s.services().withRestoreLock(task, alsoStopped, () -> result[0] = restoreLocked(task, archive, plan, templates,
                targets, choice.skipNodes(), progress));
        return result[0];
    }

    private record Committed(String kind, String name, NodeHandle node, Path template) {
    }

    private Result restoreLocked(String task, Path archive, Plan plan, List<TemplatePart> templates, List<NodePart> targets,
                                 List<String> skipped, Progress progress) throws IOException {
        String id = UUID.randomUUID().toString();
        Path work = s.dataDir().resolve("backup").resolve(".restore-" + id);
        Files.createDirectories(work);
        Path staging = work.resolve("archive");
        List<Runnable> discards = new ArrayList<>();
        try {
            progress.step("Backup wird entpackt und geprüft");
            store.restoreToNewDirectory(archive, staging, MAX_BYTES);
            ServiceTask restored = read(archive, task).task();
            restored.validate();
            if (restored.staticServices) {
                throw new IOException("Backup enthält einen statischen Task");
            }
            var before = s.tasks().copy(task);
            restored.name = before.map(t -> t.name).orElse(restored.name);
            restored.enabled = false; // the operator decides when it runs again

            // prepare: nothing in use changes yet
            Map<String, NodeHandle> handles = new LinkedHashMap<>();
            for (NodePart node : targets) {
                NodeHandle handle = s.nodes().handle(node.name()).filter(NodeHandle::connected)
                        .orElseThrow(() -> new IOException("Node " + node.name() + " wurde getrennt"));
                progress.step("Dauerhafte Dateien für " + node.name() + " werden übertragen");
                Path zip = work.resolve("node-" + node.name().toLowerCase(Locale.ROOT) + ".zip");
                Path nodeDir = child(staging.resolve("nodes"), node.name());
                if (node.inBackup() && nodeDir == null) {
                    throw new IOException("Dauerhafte Dateien von " + node.name() + " fehlen im entpackten Backup");
                }
                zipDirectory(nodeDir == null ? work.resolve("empty") : nodeDir.resolve("persistent"), zip);
                nodes.prepare(handle, "persistent", restored.name, id, zip);
                discards.add(() -> quietly(() -> nodes.discard(handle, "persistent", restored.name, id)));
                handles.put(node.name(), handle);
            }
            for (TemplatePart template : templates) {
                Path target = s.templates().root().resolve(template.name());
                Path source = staging.resolve("templates").resolve(archiveName(staging, template.name()));
                DirectorySwap.prepare(target, id, fresh -> relocate(source, fresh));
                discards.add(() -> quietly(() -> DirectorySwap.discard(target, id)));
            }

            // commit: swap everything in, undo on the first failure
            List<Committed> committed = new ArrayList<>();
            Map<String, String> previous = new LinkedHashMap<>();
            try {
                for (var entry : handles.entrySet()) {
                    progress.step("Dauerhafte Dateien auf " + entry.getKey() + " werden umgeschaltet");
                    String former = nodes.commit(entry.getValue(), "persistent", restored.name, id);
                    committed.add(new Committed("node", entry.getKey(), entry.getValue(), null));
                    previous.put("Node " + entry.getKey(), former.isEmpty() ? "(keine bisherigen Dateien)" : former);
                }
                for (TemplatePart template : templates) {
                    progress.step("Template " + template.name() + " wird umgeschaltet");
                    Path target = s.templates().root().resolve(template.name());
                    Path former = DirectorySwap.commit(target, id);
                    committed.add(new Committed("template", template.name(), null, target));
                    previous.put("Template " + template.name(), former == null ? "(neu angelegt)" : former.toString());
                }
                progress.step("Task-Konfiguration wird wiederhergestellt");
                if (before.isPresent()) {
                    s.tasks().update(before.get().name, restored);
                } else {
                    s.tasks().create(restored);
                }
            } catch (IOException | RuntimeException e) {
                List<String> stuck = new ArrayList<>();
                for (int i = committed.size() - 1; i >= 0; i--) {
                    Committed part = committed.get(i);
                    try {
                        if (part.node() != null) {
                            nodes.rollback(part.node(), "persistent", restored.name, id);
                        } else {
                            DirectorySwap.rollback(part.template(), id);
                        }
                    } catch (IOException | RuntimeException back) {
                        e.addSuppressed(back);
                        stuck.add(part.kind() + " " + part.name());
                    }
                }
                discards.forEach(Runnable::run);
                if (!stuck.isEmpty()) {
                    throw new IOException("Wiederherstellung fehlgeschlagen (" + e.getMessage() + "). Nicht zurückgesetzt: "
                            + String.join(", ", stuck) + " – dort blockiert eine Markierung den Start, bis die Ordner geprüft sind", e);
                }
                throw new IOException("Wiederherstellung fehlgeschlagen, alles ist wieder wie vorher: " + e.getMessage(), e);
            }

            // finish: lift the markers
            List<String> warnings = new ArrayList<>();
            for (Committed part : committed) {
                try {
                    if (part.node() != null) {
                        nodes.finish(part.node(), "persistent", restored.name, id);
                    } else {
                        DirectorySwap.finish(part.template(), id);
                    }
                } catch (IOException | RuntimeException e) {
                    warnings.add(part.kind() + " " + part.name() + ": Markierung nicht entfernt (" + e.getMessage()
                            + ") – Daten sind wiederhergestellt, der Start bleibt dort bis zur Prüfung gesperrt");
                }
            }
            List<String> restoredParts = new ArrayList<>();
            restoredParts.add("Task-Konfiguration");
            templates.forEach(t -> restoredParts.add("Template " + t.name()));
            handles.keySet().forEach(n -> restoredParts.add("Dauerhafte Dateien auf " + n));
            return new Result(restoredParts, previous, List.copyOf(skipped), warnings);
        } catch (IOException | RuntimeException e) {
            discards.forEach(Runnable::run);
            throw e;
        } finally {
            SafeFs.deleteRecursively(work);
        }
    }

    /** The template folder as spelled in the archive (names are matched without regard to case). */
    private static String archiveName(Path staging, String template) throws IOException {
        Path found = child(staging.resolve("templates"), template);
        if (found == null) {
            throw new IOException("Template " + template + " fehlt im Backup");
        }
        return found.getFileName().toString();
    }

    /** A sub-folder whose name matches without regard to case, or {@code null}. */
    static Path child(Path parent, String name) throws IOException {
        if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try (var list = Files.list(parent)) {
            return list.filter(p -> p.getFileName().toString().equalsIgnoreCase(name)).findFirst().orElse(null);
        }
    }

    /** Moves a folder; across file systems it is copied instead. */
    static void relocate(Path source, Path target) throws IOException {
        try {
            Files.move(source, target);
        } catch (IOException e) {
            SafeFs.copyRecursively(source, target);
        }
    }

    /** Zips the files below {@code dir} (an absent folder gives an empty archive: the target becomes empty). */
    static void zipDirectory(Path dir, Path zipFile) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipFile))) {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) throws IOException {
                    if (!d.equals(dir)) {
                        zip.putNextEntry(new ZipEntry(dir.relativize(d).toString().replace('\\', '/') + "/"));
                        zip.closeEntry();
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (!attrs.isRegularFile()) {
                        throw new IOException("Nicht unterstützter Dateityp: " + file);
                    }
                    zip.putNextEntry(new ZipEntry(dir.relativize(file).toString().replace('\\', '/')));
                    Files.copy(file, zip);
                    zip.closeEntry();
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }

    @FunctionalInterface
    private interface Step {
        void run() throws IOException;
    }

    private static void quietly(Step step) {
        try {
            step.run();
        } catch (IOException | RuntimeException ignored) {
            // cleanup of unused prepared copies; the next restore uses a new id
        }
    }
}
