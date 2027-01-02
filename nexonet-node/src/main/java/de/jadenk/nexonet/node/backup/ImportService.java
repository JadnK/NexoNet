package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.HeadServices;
import de.jadenk.nexonet.node.Version;
import de.jadenk.nexonet.node.cluster.NodeHandle;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.util.SafeFs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Brings a {@link NexoNetExport} into a fresh installation.
 *
 * <ol>
 *     <li>{@link #stage}: only before the first account exists and with the setup code – the upload is unpacked and
 *     checked completely, then marked for the next start.</li>
 *     <li>{@link #applyPending}: at start, before config and database are loaded, the head's part takes the place of
 *     the empty installation. Any error puts the empty installation back and is shown on the setup page.</li>
 *     <li>Parts of workers wait in {@code import/pending/} until the worker connects; they are delivered with the same
 *     multi-step restore as dynamic backups, and the worker starts none of those services before. The network
 *     database is loaded on request. Nothing is dropped unless the operator discards it explicitly.</li>
 * </ol>
 */
public final class ImportService {

    private static final Logger LOG = LoggerFactory.getLogger(ImportService.class);
    private static final long MAX_BYTES = 1024L * 1024 * 1024 * 1024;
    private static final String NAME = "[A-Za-z0-9_-]{1,40}";

    public record PendingNode(String node, boolean connected, List<String> staticServices, List<String> persistentTasks,
                              String lastError) {
    }

    public record Status(Map<String, Object> result, String failed, List<PendingNode> nodes, List<String> netdb,
                         String netdbKind, String netdbError) {
    }

    private final HeadServices s;
    private final NodeRestore steps;
    private final Map<String, String> errors = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile String netdbError = "";

    public ImportService(HeadServices s) {
        this.s = s;
        this.steps = new NodeRestore(s.cluster());
    }

    static Path dir(Path dataDir) {
        return dataDir.resolve("import");
    }

    /** Dumps of the network database an import left for this server. */
    public static Path pendingNetdb(Path dataDir) {
        return pendingRoot(dataDir).resolve("netdb");
    }

    private static Path pendingRoot(Path dataDir) {
        return dir(dataDir).resolve("pending");
    }

    /* ---------------------------------------------------------------- 1. upload (fresh install only) */

    /**
     * Unpacks and checks an uploaded export. The caller has made sure that no account exists yet and that the setup
     * code matched.
     *
     * @return the manifest of the export, which is applied at the next start
     */
    public static synchronized NexoNetExport.Manifest stage(Path dataDir, InputStream upload) throws IOException {
        Path dir = dir(dataDir);
        Files.createDirectories(dir);
        if (Files.exists(dir.resolve("APPLY"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Ein Import wartet bereits auf den Neustart");
        }
        Path zip = dir.resolve("upload-" + UUID.randomUUID() + ".zip");
        Path staged = dir.resolve("staged-" + UUID.randomUUID());
        try {
            try (OutputStream out = Files.newOutputStream(zip)) {
                byte[] buffer = new byte[256 * 1024];
                long total = 0;
                int read;
                while ((read = upload.read(buffer)) != -1) {
                    total += read;
                    if (total > MAX_BYTES) {
                        throw new IOException("Export ist zu groß");
                    }
                    out.write(buffer, 0, read);
                }
            }
            new BackupStore(dir).restoreToNewDirectory(zip, staged, MAX_BYTES);
            NexoNetExport.Manifest manifest = check(staged);
            Files.writeString(dir.resolve("APPLY"), staged.getFileName().toString(), StandardCharsets.UTF_8);
            Files.deleteIfExists(dir.resolve("FAILED.txt"));
            return manifest;
        } catch (IOException | RuntimeException e) {
            SafeFs.deleteRecursively(staged);
            throw e;
        } finally {
            Files.deleteIfExists(zip);
        }
    }

    /** Checks an unpacked export completely: format, version, database, and every part the manifest names. */
    static NexoNetExport.Manifest check(Path staged) throws IOException {
        Path manifestFile = staged.resolve("manifest.json");
        if (!Files.isRegularFile(manifestFile, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Kein NexoNet-Export (manifest.json fehlt)");
        }
        NexoNetExport.Manifest manifest;
        try {
            manifest = Json.read(Files.readString(manifestFile, StandardCharsets.UTF_8), NexoNetExport.Manifest.class);
        } catch (RuntimeException e) {
            throw new IOException("manifest.json ist ungültig", e);
        }
        if (manifest.format() != NexoNetExport.FORMAT) {
            throw new IOException("Unbekanntes Exportformat " + manifest.format());
        }
        if (newer(manifest.version(), Version.get())) {
            throw new IOException("Der Export stammt von NexoNet " + manifest.version() + " – installiere mindestens diese Version");
        }
        if (manifest.head() == null || !manifest.head().matches("[A-Za-z0-9_-]{1,32}")) {
            throw new IOException("Ungültiger Name der Head-Node im Export");
        }
        Path db = staged.resolve("nexonet.db");
        if (!Files.isRegularFile(db, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("nexonet.db fehlt im Export");
        }
        DatabaseBackup.check(db);
        for (NexoNetExport.NodeManifest node : manifest.nodes()) {
            if (!node.name().matches("[A-Za-z0-9_-]{1,32}")) {
                throw new IOException("Ungültiger Node-Name im Export: " + node.name());
            }
            for (String service : node.staticServices()) {
                requirePart(staged, node.name(), "static", service);
            }
            for (String task : node.persistentTasks()) {
                requirePart(staged, node.name(), "persistent", task == null ? null : task.toLowerCase(Locale.ROOT));
            }
        }
        if (manifest.netdb() != null && manifest.netdb().included()) {
            for (String name : manifest.netdb().databases()) {
                if (!name.matches("[a-z][a-z0-9_]{0,47}")
                        || !Files.isRegularFile(staged.resolve("netdb").resolve(name + ".sql"), LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Dump der Netzwerk-Datenbank " + name + " fehlt im Export");
                }
            }
        }
        return manifest;
    }

    private static void requirePart(Path staged, String node, String kind, String name) throws IOException {
        if (name == null || !name.matches(NAME)
                || !Files.isDirectory(staged.resolve("nodes").resolve(node).resolve(kind).resolve(name), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Teil " + kind + "/" + name + " von Node " + node + " fehlt im Export");
        }
    }

    static boolean newer(String candidate, String current) {
        int[] a = numbers(candidate);
        int[] b = numbers(current);
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) {
                return a[i] > b[i];
            }
        }
        return false;
    }

    private static int[] numbers(String version) {
        int[] result = new int[3];
        String[] parts = (version == null ? "" : version).replaceAll("[^0-9.].*$", "").split("\\.");
        for (int i = 0; i < 3 && i < parts.length; i++) {
            try {
                result[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignored) {
                result[i] = 0;
            }
        }
        return result;
    }

    /* ---------------------------------------------------------------- 2. apply at start */

    private record Move(Path source, Path target, Path kept) {
    }

    /**
     * Applies a staged import before anything else is loaded. On failure the empty installation is put back and the
     * reason is kept in {@code import/FAILED.txt}.
     */
    public static void applyPending(Path dataDir) {
        Path dir = dir(dataDir);
        Path apply = dir.resolve("APPLY");
        if (!Files.isRegularFile(apply, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Move> done = new ArrayList<>();
        Path staged = null;
        Path replaced = dir.resolve("replaced-" + System.currentTimeMillis());
        try {
            String stagedName = Files.readString(apply, StandardCharsets.UTF_8).trim();
            if (!stagedName.matches("staged-[0-9a-f-]{36}")) {
                throw new IOException("Ungültige Import-Markierung");
            }
            staged = dir.resolve(stagedName);
            NexoNetExport.Manifest manifest = check(staged);
            if (hasAccounts(dataDir.resolve("nexonet.db"))) {
                throw new IOException("Diese Installation hat inzwischen Benutzer – ein Import ist nur in einer neuen möglich");
            }
            LOG.info("Import aus NexoNet {} (Head {}) wird angewendet", manifest.version(), manifest.head());
            Files.createDirectories(replaced);
            Path headPart = staged.resolve("nodes").resolve(manifest.head());
            List<Move> moves = List.of(
                    new Move(staged.resolve("nexonet.db"), dataDir.resolve("nexonet.db"), replaced.resolve("nexonet.db")),
                    new Move(null, dataDir.resolve("nexonet.db-wal"), replaced.resolve("nexonet.db-wal")),
                    new Move(null, dataDir.resolve("nexonet.db-shm"), replaced.resolve("nexonet.db-shm")),
                    new Move(staged.resolve("templates"), dataDir.resolve("templates"), replaced.resolve("templates")),
                    new Move(staged.resolve("software").resolve("custom"), dataDir.resolve("software").resolve("custom"),
                            replaced.resolve("software-custom")),
                    new Move(headPart.resolve("static"), dataDir.resolve("services").resolve("static"), replaced.resolve("static")),
                    new Move(headPart.resolve("persistent"), dataDir.resolve("services").resolve("persistent"),
                            replaced.resolve("persistent")));
            for (Move move : moves) {
                boolean hadTarget = Files.exists(move.target(), LinkOption.NOFOLLOW_LINKS);
                if (hadTarget) {
                    Files.createDirectories(move.kept().getParent());
                    Files.move(move.target(), move.kept());
                }
                done.add(new Move(null, move.target(), hadTarget ? move.kept() : null));
                if (move.source() != null && Files.exists(move.source(), LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(move.target().getParent());
                    DynamicRestore.relocate(move.source(), move.target());
                    done.set(done.size() - 1, new Move(move.source(), move.target(), hadTarget ? move.kept() : null));
                }
            }

            // the head keeps its own machine settings; only its name comes from the export, the data refers to it
            Path configFile = dataDir.resolve("config.json");
            if (Files.exists(configFile, LinkOption.NOFOLLOW_LINKS)) {
                Files.copy(configFile, replaced.resolve("config.json"));
            }
            NodeConfig config = NodeConfig.load(configFile);
            config.nodeName = manifest.head();
            config.role = NodeConfig.Role.HEAD;
            config.save(configFile);

            // parts of the workers and the network database wait for delivery
            Path pending = pendingRoot(dataDir);
            if (Files.exists(pending, LinkOption.NOFOLLOW_LINKS)) {
                SafeFs.deleteRecursively(pending);
            }
            Files.createDirectories(pending.resolve("nodes"));
            List<String> pendingNodes = new ArrayList<>();
            for (NexoNetExport.NodeManifest node : manifest.nodes()) {
                if (node.name().equalsIgnoreCase(manifest.head())
                        || (node.staticServices().isEmpty() && node.persistentTasks().isEmpty())) {
                    continue;
                }
                DynamicRestore.relocate(staged.resolve("nodes").resolve(node.name()), pending.resolve("nodes").resolve(node.name()));
                pendingNodes.add(node.name());
            }
            if (manifest.netdb() != null && manifest.netdb().included() && !manifest.netdb().databases().isEmpty()) {
                DynamicRestore.relocate(staged.resolve("netdb"), pending.resolve("netdb"));
            }
            Files.writeString(pending.resolve("manifest.json"), Json.write(manifest), StandardCharsets.UTF_8);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("appliedAt", System.currentTimeMillis());
            result.put("version", manifest.version());
            result.put("exportedAt", manifest.createdAt());
            result.put("head", manifest.head());
            result.put("pendingNodes", pendingNodes);
            result.put("excludedNodes", manifest.excludedNodes());
            result.put("netdb", manifest.netdb());
            Files.writeString(dir.resolve("RESULT.json"), Json.write(result), StandardCharsets.UTF_8);
            Files.delete(apply);
            SafeFs.deleteRecursively(staged);
            SafeFs.deleteRecursively(replaced); // only the empty installation
            LOG.info("Import angewendet{}", pendingNodes.isEmpty() ? ""
                    : " – Daten für " + String.join(", ", pendingNodes) + " werden zugestellt, sobald die Nodes verbunden sind");
        } catch (IOException | RuntimeException e) {
            LOG.error("Import fehlgeschlagen, die leere Installation bleibt: {}", e.getMessage(), e);
            for (int i = done.size() - 1; i >= 0; i--) {
                Move move = done.get(i);
                try {
                    if (move.source() != null && Files.exists(move.target(), LinkOption.NOFOLLOW_LINKS)) {
                        Files.move(move.target(), move.source());
                    }
                    if (move.kept() != null) {
                        Files.move(move.kept(), move.target());
                    }
                } catch (IOException back) {
                    LOG.error("Zurücksetzen von {} fehlgeschlagen – bisherige Dateien liegen unter {}", move.target(), replaced);
                }
            }
            try {
                Files.writeString(dir.resolve("FAILED.txt"), e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(),
                        StandardCharsets.UTF_8);
                Files.deleteIfExists(apply);
                if (staged != null) {
                    SafeFs.deleteRecursively(staged);
                }
            } catch (IOException ignored) {
                // already logged
            }
        }
    }

    private static boolean hasAccounts(Path db) throws IOException {
        if (!Files.exists(db, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + db);
             var statement = connection.createStatement()) {
            try (var tables = statement.executeQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='users'")) {
                if (!tables.next()) {
                    return false;
                }
            }
            try (var count = statement.executeQuery("SELECT COUNT(*) FROM users")) {
                return count.next() && count.getLong(1) > 0;
            }
        } catch (SQLException e) {
            throw new IOException("Datenbank der Installation nicht lesbar: " + e.getMessage(), e);
        }
    }

    /** Why the last import attempt failed (shown on the setup page), or "". */
    public static String failure(Path dataDir) {
        try {
            Path failed = dir(dataDir).resolve("FAILED.txt");
            return Files.isRegularFile(failed) ? Files.readString(failed, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }

    /* ---------------------------------------------------------------- 3. delivery to workers */

    private Path nodeDir(String node) throws IOException {
        Path found = DynamicRestore.child(pendingRoot(s.dataDir()).resolve("nodes"), node);
        if (found == null) {
            throw new IOException("Für Node " + node + " stehen keine Import-Daten aus");
        }
        return found;
    }

    private static List<String> names(Path dir) throws IOException {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (var list = Files.list(dir)) {
            return list.map(p -> p.getFileName().toString()).filter(n -> n.matches(NAME)).sorted().toList();
        }
    }

    public Status status() throws IOException {
        Path dir = dir(s.dataDir());
        Map<String, Object> result = null;
        Path resultFile = dir.resolve("RESULT.json");
        if (Files.isRegularFile(resultFile, LinkOption.NOFOLLOW_LINKS)) {
            result = Json.read(Files.readString(resultFile, StandardCharsets.UTF_8),
                    new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>() { });
        }
        List<PendingNode> nodes = new ArrayList<>();
        for (String node : names(pendingRoot(s.dataDir()).resolve("nodes"))) {
            Path root = pendingRoot(s.dataDir()).resolve("nodes").resolve(node);
            boolean connected = s.nodes().handle(node).map(NodeHandle::connected).orElse(false);
            nodes.add(new PendingNode(node, connected, names(root.resolve("static")), names(root.resolve("persistent")),
                    errors.getOrDefault(node.toLowerCase(Locale.ROOT), "")));
        }
        List<String> netdb = new ArrayList<>();
        Path dumps = pendingRoot(s.dataDir()).resolve("netdb");
        if (Files.isDirectory(dumps, LinkOption.NOFOLLOW_LINKS)) {
            try (var list = Files.list(dumps)) {
                list.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".sql"))
                        .map(n -> n.substring(0, n.length() - 4)).sorted().forEach(netdb::add);
            }
        }
        String kind = s.netdb() == null ? "" : s.netdb().access().map(a -> a.kind().id).orElse("");
        return new Status(result, failure(s.dataDir()), nodes, netdb, kind, netdbError);
    }

    /** True while parts for {@code node} wait for delivery. */
    public boolean waitingFor(String node) {
        try {
            return DynamicRestore.child(pendingRoot(s.dataDir()).resolve("nodes"), node) != null;
        } catch (IOException e) {
            return false;
        }
    }

    /** Why a service must not start on {@code node}: its imported files have not arrived there yet. */
    public String blocked(String node, ServiceTask task, String service) {
        try {
            Path root = DynamicRestore.child(pendingRoot(s.dataDir()).resolve("nodes"), node);
            if (root == null) {
                return null;
            }
            boolean waiting = task.staticServices
                    ? DynamicRestore.child(root.resolve("static"), service) != null
                    : DynamicRestore.child(root.resolve("persistent"), task.name) != null;
            return waiting ? "Importierte Dateien für " + (task.staticServices ? service : task.name)
                    + " sind noch nicht auf Node " + node + " angekommen (Backups → Import)" : null;
        } catch (IOException e) {
            return "Import-Daten für Node " + node + " nicht lesbar: " + e.getMessage();
        }
    }

    /** Delivers everything waiting for {@code node}; all parts or none. */
    public synchronized List<String> deliver(String node, DynamicRestore.Progress progress) throws IOException {
        Path root = nodeDir(node);
        NodeHandle handle = s.nodes().handle(node).filter(NodeHandle::connected)
                .orElseThrow(() -> new IOException("Node " + node + " ist nicht verbunden"));
        record Part(String kind, String name, Path dir) {
        }
        List<Part> parts = new ArrayList<>();
        for (String service : names(root.resolve("static"))) {
            parts.add(new Part("static", service, root.resolve("static").resolve(service)));
        }
        for (String task : names(root.resolve("persistent"))) {
            parts.add(new Part("persistent", task, root.resolve("persistent").resolve(task)));
        }
        String id = UUID.randomUUID().toString();
        Path work = dir(s.dataDir()).resolve("deliver-" + id);
        Files.createDirectories(work);
        List<Part> prepared = new ArrayList<>();
        List<Part> committed = new ArrayList<>();
        try {
            for (Part part : parts) {
                progress.step(part.kind().equals("static") ? "Statischer Service " + part.name() + " wird übertragen"
                        : "Dauerhafte Dateien von " + part.name() + " werden übertragen");
                Path zip = work.resolve(part.kind() + "-" + part.name() + ".zip");
                DynamicRestore.zipDirectory(part.dir(), zip);
                steps.prepare(handle, part.kind(), part.name(), id, zip);
                prepared.add(part);
            }
            for (Part part : parts) {
                steps.commit(handle, part.kind(), part.name(), id);
                committed.add(part);
            }
        } catch (IOException | RuntimeException e) {
            List<String> stuck = new ArrayList<>();
            for (int i = committed.size() - 1; i >= 0; i--) {
                try {
                    steps.rollback(handle, committed.get(i).kind(), committed.get(i).name(), id);
                } catch (IOException | RuntimeException back) {
                    stuck.add(committed.get(i).name());
                }
            }
            for (Part part : prepared) {
                try {
                    steps.discard(handle, part.kind(), part.name(), id);
                } catch (IOException | RuntimeException ignored) {
                    // a new attempt uses a new id
                }
            }
            String message = "Zustellung an " + node + " fehlgeschlagen: " + e.getMessage()
                    + (stuck.isEmpty() ? "" : " – nicht zurückgesetzt: " + String.join(", ", stuck));
            errors.put(node.toLowerCase(Locale.ROOT), message);
            throw new IOException(message, e);
        } finally {
            SafeFs.deleteRecursively(work);
        }
        List<String> warnings = new ArrayList<>();
        for (Part part : committed) {
            try {
                steps.finish(handle, part.kind(), part.name(), id);
            } catch (IOException | RuntimeException e) {
                warnings.add(part.name() + ": " + e.getMessage());
            }
        }
        SafeFs.deleteRecursively(root);
        errors.remove(node.toLowerCase(Locale.ROOT));
        List<String> delivered = new ArrayList<>(parts.stream().map(p -> p.kind() + " " + p.name()).toList());
        warnings.forEach(w -> delivered.add("Achtung: " + w));
        return delivered;
    }

    /** Drops what waits for {@code node} – only on the operator's explicit request. */
    public synchronized void discard(String node) throws IOException {
        SafeFs.deleteRecursively(nodeDir(node));
        errors.remove(node.toLowerCase(Locale.ROOT));
    }

    /** Loads the exported network database into the managed container (created if it is missing). */
    public synchronized List<String> restoreNetdb() throws IOException {
        Path dumps = pendingRoot(s.dataDir()).resolve("netdb");
        List<String> names = status().netdb();
        if (names.isEmpty()) {
            throw new IOException("Keine Netzwerk-Datenbank aus dem Import ausstehend");
        }
        try {
            s.netdb().loadManagedDumps(dumps, names);
        } catch (IOException | RuntimeException e) {
            netdbError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            throw e;
        }
        netdbError = "";
        SafeFs.deleteRecursively(dumps);
        return names;
    }

    public synchronized void discardNetdb() throws IOException {
        SafeFs.deleteRecursively(pendingRoot(s.dataDir()).resolve("netdb"));
        netdbError = "";
    }
}
