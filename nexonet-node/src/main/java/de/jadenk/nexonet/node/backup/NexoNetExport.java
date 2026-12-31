package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.Version;
import de.jadenk.nexonet.node.cluster.NodeHandle;
import de.jadenk.nexonet.node.netdb.NetworkDatabase;
import de.jadenk.nexonet.node.service.ServiceInfo;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.util.SafeFs;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * A complete export of a NexoNet network – to move it to another machine or to keep a full backup:
 *
 * <pre>
 * manifest.json                          what is inside, and what was left out on purpose
 * nexonet.db                             users, roles, tasks, settings, ranks, punishments … (consistent snapshot)
 * config.json                            the head's node configuration (for reference; not applied on import)
 * templates/&lt;template&gt;/…
 * software/custom/…                      uploaded server jars
 * nodes/&lt;node&gt;/static/&lt;service&gt;/…       files of static services, from every node
 * nodes/&lt;node&gt;/persistent/&lt;task&gt;/…       dauerhafte Dateien of dynamic tasks, from every node
 * netdb/&lt;database&gt;.sql                    the network database, when NexoNet manages it
 * </pre>
 *
 * <p>Consistency: every service has to be stopped, none starts and the panel takes no changes while the export runs.
 * A node that is not connected, or an external network database, is never skipped silently – the operator has to
 * exclude it explicitly, and the manifest records that.
 */
public final class NexoNetExport {

    public static final int FORMAT = 1;
    private static final String BUCKET = "nexonet";

    public record NodeManifest(String name, List<String> staticServices, List<String> persistentTasks) {
    }

    public record NetDb(String mode, String kind, List<String> databases, boolean included, String note) {
    }

    public record Manifest(int format, String version, long createdAt, String head, List<NodeManifest> nodes,
                           List<String> excludedNodes, NetDb netdb) {
    }

    /** Explicit exclusions; nothing else is ever left out. */
    public record Options(List<String> excludeNodes, boolean excludeExternalDatabase, boolean stopServices) {
        public Options {
            excludeNodes = excludeNodes == null ? List.of() : List.copyOf(excludeNodes);
        }
    }

    public interface Progress {
        void step(String message);
    }

    private final HeadServices s;
    private final BackupStore store;

    public NexoNetExport(HeadServices s) {
        this.s = s;
        this.store = new BackupStore(s.dataDir().resolve("backup").resolve(".export"));
    }

    public List<BackupStore.Entry> list() throws IOException {
        return store.list();
    }

    public InputStream open(String file) throws IOException {
        return store.open(BUCKET, file);
    }

    public Path path(String file) throws IOException {
        return store.path(BUCKET, file);
    }

    public Path create(Options options, Progress progress) throws IOException {
        Path[] result = new Path[1];
        s.services().withEverythingStopped(options.stopServices(), progress::step, () -> result[0] = createLocked(options, progress));
        return result[0];
    }

    private Path createLocked(Options options, Progress progress) throws IOException {
        // which nodes – nothing is left out unless the operator said so
        List<NodeHandle> nodes = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        for (var view : s.nodes().views()) {
            if (options.excludeNodes().stream().anyMatch(n -> n.equalsIgnoreCase(view.name()))) {
                excluded.add(view.name());
                continue;
            }
            if (!view.connected()) {
                throw new IOException("Node " + view.name() + " ist nicht verbunden – verbinden oder beim Export ausdrücklich ausnehmen");
            }
            nodes.add(s.nodes().handle(view.name()).orElseThrow(() -> new IOException("Node " + view.name() + " wurde getrennt")));
        }
        for (String name : options.excludeNodes()) {
            if (excluded.stream().noneMatch(n -> n.equalsIgnoreCase(name))) {
                throw new IOException("Node " + name + " gibt es nicht");
            }
        }
        List<ServiceInfo> statics = s.services().stoppedStatic();
        for (ServiceInfo info : statics) {
            boolean known = s.nodes().views().stream().anyMatch(v -> v.name().equalsIgnoreCase(info.node));
            if (!known) {
                throw new IOException("Statischer Service " + info.name + " liegt auf Node " + info.node
                        + ", die nicht mehr registriert ist – Node wieder verbinden oder die Daten des Services löschen");
            }
        }

        // the network database
        NetworkDatabase.Mode mode = s.netdb() == null ? NetworkDatabase.Mode.OFF : s.netdb().mode();
        Path workDir = s.dataDir().resolve("backup").resolve(".export-work-" + UUID.randomUUID());
        Files.createDirectories(workDir);
        try {
            List<String> databases = List.of();
            NetDb netdb;
            if (mode == NetworkDatabase.Mode.MANAGED) {
                progress.step("Netzwerk-Datenbank wird gesichert");
                databases = s.netdb().dumpManaged(workDir.resolve("netdb"));
                netdb = new NetDb(mode.name(), s.netdb().access().map(a -> a.kind().id).orElse(""), databases, true, "");
            } else if (mode == NetworkDatabase.Mode.EXTERNAL) {
                if (!options.excludeExternalDatabase()) {
                    throw new IOException("Die Netzwerk-Datenbank ist extern – NexoNet kann sie nicht sichern. Sichere sie "
                            + "selbst und bestätige beim Export, dass sie nicht enthalten ist");
                }
                String address = s.netdb().access().map(a -> a.kind().id + " " + a.address()).orElse("");
                netdb = new NetDb(mode.name(), s.netdb().access().map(a -> a.kind().id).orElse(""), List.of(), false,
                        "Externe Datenbank " + address + " ist nicht enthalten (beim Export bestätigt)");
            } else {
                netdb = new NetDb(mode.name(), "", List.of(), false, "Keine Netzwerk-Datenbank eingerichtet");
            }

            progress.step("NexoNet-Datenbank wird gesichert");
            Path db = workDir.resolve("nexonet.db");
            DatabaseBackup.snapshot(s.db(), db);
            long createdAt = System.currentTimeMillis();
            List<String> databasesFinal = databases;

            return store.createArchive(BUCKET, 3, zip -> {
                List<BackupStore.BackupCheck> checks = new ArrayList<>();
                file(zip, "nexonet.db", db);
                Path config = s.dataDir().resolve("config.json");
                if (Files.isRegularFile(config, LinkOption.NOFOLLOW_LINKS)) {
                    file(zip, "config.json", config);
                }
                for (String name : databasesFinal) {
                    file(zip, "netdb/" + name + ".sql", workDir.resolve("netdb").resolve(name + ".sql"));
                }

                progress.step("Templates werden gesichert");
                for (String template : s.templates().names()) {
                    SafeFs fs = s.templates().fs(template);
                    local(zip, "templates/" + template + "/", fs, checks);
                }
                Path custom = s.dataDir().resolve("software").resolve("custom");
                if (Files.isDirectory(custom, LinkOption.NOFOLLOW_LINKS)) {
                    local(zip, "software/custom/", new SafeFs(custom), checks);
                }

                List<NodeManifest> nodeManifests = new ArrayList<>();
                for (NodeHandle node : nodes) {
                    if (!node.name().matches("[A-Za-z0-9_-]{1,32}")) {
                        throw new IOException("Ungültiger Node-Name: " + node.name());
                    }
                    List<String> staticNames = new ArrayList<>();
                    for (ServiceInfo info : statics) {
                        if (!info.node.equalsIgnoreCase(node.name())) {
                            continue;
                        }
                        progress.step("Statischer Service " + info.name + " auf " + node.name() + " wird gesichert");
                        String prefix = "nodes/" + node.name() + "/static/" + info.name + "/";
                        dir(zip, prefix);
                        BackupStore.writeStableTree(zip, prefix, "", 0, path -> node.listFiles(info.name, path),
                                (path, offset, size, modified) -> node.readBackupChunk(info.name, path, offset, size, modified),
                                checks);
                        staticNames.add(info.name);
                    }
                    List<String> persistentTasks = new ArrayList<>();
                    for (ServiceTask task : s.tasks().list()) {
                        if (task.staticServices || node.listPersistentBackup(task.name, "").isEmpty()) {
                            continue;
                        }
                        progress.step("Dauerhafte Dateien von " + task.name + " auf " + node.name() + " werden gesichert");
                        // named like the folder on the node (lower case), so an import puts it where NexoNet looks
                        String prefix = "nodes/" + node.name() + "/persistent/" + task.name.toLowerCase(java.util.Locale.ROOT) + "/";
                        dir(zip, prefix);
                        BackupStore.writeStableTree(zip, prefix, "", 0, path -> node.listPersistentBackup(task.name, path),
                                (path, offset, size, modified) -> node.readPersistentBackup(task.name, path, offset, size, modified),
                                checks);
                        persistentTasks.add(task.name);
                    }
                    nodeManifests.add(new NodeManifest(node.name(), staticNames, persistentTasks));
                }
                for (BackupStore.BackupCheck check : checks) {
                    check.verify();
                }
                for (NodeHandle node : nodes) {
                    if (!node.connected()) {
                        throw new IOException("Node " + node.name() + " wurde während des Exports getrennt");
                    }
                }
                Manifest manifest = new Manifest(FORMAT, Version.get(), createdAt, s.nodes().localName(), nodeManifests,
                        excluded, netdb);
                zip.putNextEntry(new ZipEntry("manifest.json"));
                zip.write(Json.write(manifest).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
                progress.step("Export wird geprüft");
            });
        } finally {
            SafeFs.deleteRecursively(workDir);
        }
    }

    private static void dir(ZipOutputStream zip, String name) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.closeEntry();
    }

    private static void file(ZipOutputStream zip, String name, Path file) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        Files.copy(file, zip);
        zip.closeEntry();
    }

    private static void local(ZipOutputStream zip, String prefix, SafeFs fs, List<BackupStore.BackupCheck> checks)
            throws IOException {
        dir(zip, prefix);
        BackupStore.writeStableTree(zip, prefix, "", 0, fs::list,
                (path, offset, size, modified) -> BackupChunkReader.read(fs, path, offset, size, modified), checks);
    }
}
