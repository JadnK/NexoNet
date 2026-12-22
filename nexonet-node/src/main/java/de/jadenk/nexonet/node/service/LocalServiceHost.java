package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.util.Threads;
import de.jadenk.nexonet.node.Version;
import de.jadenk.nexonet.node.cluster.NodeHandle;
import de.jadenk.nexonet.node.backup.StaticBackupRestore;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.software.JavaRuntimes;
import de.jadenk.nexonet.node.util.Ids;
import de.jadenk.nexonet.node.util.SafeFs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.GlobalMemory;
import oshi.software.os.OSProcess;
import oshi.software.os.OperatingSystem;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Runs the services assigned to this node. Exists on every node that hosts services – the head
 * node uses it directly, workers drive it through the cluster connection.
 */
public final class LocalServiceHost {

    private static final Logger LOG = LoggerFactory.getLogger(LocalServiceHost.class);

    private final String nodeName;
    private final NodeConfig config;
    private final Path dataDir;
    private final ServiceResources resources;
    private final JavaRuntimes java;
    private final NodeEvents events;
    private final Map<String, LocalService> services = new ConcurrentHashMap<>();
    private final java.util.Set<String> restoring = new java.util.HashSet<>();
    private final Map<String, List<String>> pendingLogs = new ConcurrentHashMap<>();
    private final ExecutorService executor = Threads.pool("nexonet-launch");
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread thread = new Thread(r, "nexonet-host");
        thread.setDaemon(true);
        return thread;
    });
    private final SystemInfo systemInfo = new SystemInfo();
    private final Map<Long, OSProcess> lastProcessSnapshot = new ConcurrentHashMap<>();
    private final long startedAt = System.currentTimeMillis();
    private volatile long[] lastCpuTicks;
    private volatile double cpuLoad;
    private volatile Path bridgeJar;
    private final ServiceProcesses processes;

    public LocalServiceHost(String nodeName, NodeConfig config, Path dataDir, ServiceResources resources,
                            JavaRuntimes java, NodeEvents events) throws IOException {
        this.nodeName = nodeName;
        this.config = config;
        this.dataDir = dataDir;
        this.resources = resources;
        this.java = java;
        this.events = events;
        Files.createDirectories(runningDir());
        Files.createDirectories(staticDir());
        this.processes = new ServiceProcesses(dataDir, runAsUser());
        // Servers of a previous run that kept running without NexoNet (crash of the node, killed wrapper):
        // they are stopped – they save their worlds – before anything is started or cleaned up.
        List<ServiceProcesses.Found> orphans = processes.all();
        if (!orphans.isEmpty()) {
            LOG.warn("{} Server liefen noch ohne NexoNet und werden beendet: {}", orphans.size(),
                    orphans.stream().map(f -> f.service() + " (PID " + f.pid() + ")").toList());
            orphans.parallelStream().forEach(f -> processes.end(f, Math.max(10, config.services.stopTimeoutSeconds)));
        }
        // Leftovers of dynamic services from a previous run (e.g. after a hard crash of the node).
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(runningDir())) {
            for (Path leftover : stream) {
                deleteServiceDir(leftover);
            }
        }
        if (runAsUser() != null) {
            // Static servers stopped by an older version or a crash of the node may still hold private files.
            scheduler.execute(() -> {
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(staticDir())) {
                    for (Path dir : stream) {
                        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                            reclaim(dir);
                        }
                    }
                } catch (IOException e) {
                    LOG.warn("Statische Service-Ordner konnten nicht freigegeben werden: {}", e.getMessage());
                }
            });
        }
        scheduler.scheduleAtFixedRate(this::flushLogs, 200, 200, TimeUnit.MILLISECONDS);
        scheduler.scheduleAtFixedRate(this::sampleStats, 3, 5, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(this::checkStrays, 60, 60, TimeUnit.SECONDS);
    }

    ServiceProcesses processes() {
        return processes;
    }

    /** Whether a found process is the one NexoNet runs for that service (or a child of it). */
    private boolean tracked(ServiceProcesses.Found found) {
        LocalService service = services.get(key(found.service()));
        if (service == null) return false;
        long pid = service.pid();
        if (pid == found.pid()) return true;
        return ProcessHandle.of(pid).map(p -> p.descendants().anyMatch(d -> d.pid() == found.pid())).orElse(false);
    }

    /**
     * Ends processes of {@code service} that NexoNet does not run (any more). Returns how many there were.
     * Waits until they are gone.
     */
    int endStrays(String service, int graceSeconds) {
        List<ServiceProcesses.Found> strays = processes.all().stream()
                .filter(f -> f.service().equalsIgnoreCase(service) && !tracked(f))
                .toList();
        for (ServiceProcesses.Found stray : strays) {
            LOG.warn("Service {} lief noch ohne NexoNet (PID {}) – wird beendet", stray.service(), stray.pid());
            processes.end(stray, graceSeconds);
        }
        return strays.size();
    }

    private final java.util.Set<Long> ending = ConcurrentHashMap.newKeySet();

    /** Every minute: a server that runs although NexoNet shows it stopped is ended. */
    private void checkStrays() {
        try {
            for (ServiceProcesses.Found found : processes.all()) {
                if (tracked(found) || !ending.add(found.pid())) continue;
                // a service may just be starting: look again a moment later before acting
                executor.submit(() -> {
                    try {
                        Thread.sleep(5_000);
                        if (ProcessHandle.of(found.pid()).map(ProcessHandle::isAlive).orElse(false) && !tracked(found)) {
                            LOG.warn("Service {} lief ohne NexoNet (PID {}) – wird beendet", found.service(), found.pid());
                            processes.end(found, Math.max(10, config.services.stopTimeoutSeconds));
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        ending.remove(found.pid());
                    }
                });
            }
        } catch (RuntimeException e) {
            LOG.debug("Prozess-Prüfung fehlgeschlagen: {}", e.getMessage());
        }
    }

    /* ---------------------------------------------------------------- accessors */

    String nodeName() {
        return nodeName;
    }

    NodeConfig config() {
        return config;
    }

    ServiceResources resources() {
        return resources;
    }

    JavaRuntimes java() {
        return java;
    }

    Path runningDir() {
        return dataDir.resolve("services").resolve("running");
    }

    Path staticDir() {
        return dataDir.resolve("services").resolve("static");
    }

    /** Kept files and folders of a dynamic task ("Dauerhafte Dateien"). */
    Path persistentDir(String task) {
        return dataDir.resolve("services").resolve("persistent").resolve(task.toLowerCase(Locale.ROOT));
    }

    Path crashDir() {
        return dataDir.resolve("services").resolve("crashes");
    }

    String runAsUser() {
        String user = config.services.runAsUser;
        if (user == null || user.isBlank() || System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            return null;
        }
        return user.trim();
    }

    /**
     * Deletes a service directory. With {@code runAsUser}, a server may have created files that
     * NexoNet cannot remove (e.g. written with mode 600); the service user then hands them back
     * to the shared group first.
     */
    void deleteServiceDir(Path dir) throws IOException {
        try {
            SafeFs.deleteRecursively(dir);
        } catch (IOException e) {
            if (runAsUser() == null || !Files.exists(dir)) {
                throw e;
            }
            reclaim(dir);
            SafeFs.deleteRecursively(dir);
        }
    }

    /** Lets the service user make everything below {@code dir} group-writable again. No-op without runAsUser. */
    void reclaim(Path dir) {
        String user = runAsUser();
        if (user == null || !Files.exists(dir)) {
            return;
        }
        try {
            Process chmod = new ProcessBuilder("sudo", "-n", "-u", user, "chmod", "-R", "g+rwX", dir.toString())
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!chmod.waitFor(60, TimeUnit.SECONDS)) {
                chmod.destroyForcibly();
                LOG.warn("Freigabe von {} als {} dauert zu lange – abgebrochen", dir, user);
            } else if (chmod.exitValue() != 0) {
                LOG.warn("Konnte {} nicht vollständig als {} freigeben (Exit-Code {}) – sudo-Regel prüfen, siehe docs/hardening.md",
                        dir, user, chmod.exitValue());
            }
        } catch (IOException e) {
            LOG.warn("Konnte {} nicht als {} freigeben: {}", dir, user, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    synchronized Path bridgeJar() throws IOException {
        if (bridgeJar == null || !Files.isRegularFile(bridgeJar)) {
            bridgeJar = resources.bridgeJar(dataDir.resolve("cache"));
        }
        return bridgeJar;
    }

    void schedule(Runnable task, long seconds) {
        scheduler.schedule(task, seconds, TimeUnit.SECONDS);
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    /* ---------------------------------------------------------------- lifecycle */

    public synchronized void start(ServiceSpec spec) throws IOException {
        if (spec.name == null || !spec.name.matches("[A-Za-z0-9_\\-]{1,40}")) {
            throw new IllegalArgumentException("Ungültiger Service-Name");
        }
        requireNotRestoring(spec.name);
        if (spec.staticService) StaticBackupRestore.requireNoPendingRestore(staticDir().resolve(spec.name));
        else de.jadenk.nexonet.node.backup.DirectorySwap.requireNoPending(persistentDir(spec.task));
        if (!config.resources.hostServices) {
            throw new IOException("Diese Node startet keine Services (resources.hostServices=false)");
        }
        LocalService existing = services.get(key(spec.name));
        if (existing != null) {
            throw new IOException("Service " + spec.name + " läuft bereits auf dieser Node");
        }
        if (reservedMemoryMb() + spec.memoryMb > config.resources.maxMemoryMb) {
            throw new IOException("Nicht genug Arbeitsspeicher auf " + nodeName + " (" + reservedMemoryMb() + " von "
                    + config.resources.maxMemoryMb + " MB belegt)");
        }
        if (services.size() >= config.resources.maxServices) {
            throw new IOException("Maximale Anzahl Services auf " + nodeName + " erreicht");
        }
        Path dir = spec.staticService ? staticDir().resolve(spec.name) : runningDir().resolve(spec.name);
        LocalService service = new LocalService(this, spec, dir);
        services.put(key(spec.name), service);
        executor.submit(service::launch);
    }

    public void stop(String name) {
        find(name).ifPresent(LocalService::stop);
    }

    public void kill(String name) {
        find(name).ifPresent(LocalService::kill);
    }

    public boolean command(String name, String line) {
        return find(name).map(s -> s.command(line)).orElse(false);
    }

    /** A running dynamic service takes over the task's new kept paths for its next stop. */
    public void updatePersistentPaths(String name, List<String> paths) {
        find(name).ifPresent(service -> {
            if (!service.spec().staticService) {
                service.spec().persistentPaths = List.copyOf(paths);
            }
        });
    }

    public Optional<LocalService> find(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(services.get(key(name)));
    }

    public Collection<LocalService> all() {
        return services.values();
    }

    /** Finds the service a bridge token belongs to (constant-time comparison). */
    public Optional<LocalService> byToken(String token) {
        LocalService match = null;
        for (LocalService service : services.values()) {
            if (Ids.constantTimeEquals(service.spec().bridgeToken, token)) {
                match = service;
            }
        }
        return Optional.ofNullable(match);
    }

    public int reservedMemoryMb() {
        return services.values().stream().mapToInt(s -> s.spec().memoryMb).sum();
    }

    public void markRunning(String name, String source) {
        find(name).ifPresent(s -> s.markRunning(source));
    }

    /** Files of a running service, or of a stopped static service. */
    public SafeFs files(String name) throws IOException {
        if (name != null && name.matches("[A-Za-z0-9_\\-]{1,40}")) {
            StaticBackupRestore.requireNoPendingRestore(staticDir().resolve(name));
        }
        Optional<LocalService> service = find(name);
        if (service.isPresent()) {
            return new SafeFs(service.get().dir());
        }
        Path staticDir = staticDir().resolve(name);
        if (name.matches("[A-Za-z0-9_\\-]{1,40}") && Files.isDirectory(staticDir)) {
            return new SafeFs(staticDir);
        }
        throw new IOException("Service " + name + " hat auf " + nodeName + " keine Dateien");
    }

    public List<PluginInspector.PluginInfo> plugins(String name) throws IOException {
        return PluginInspector.inspect(files(name).root().resolve("plugins"));
    }

    public synchronized void beginBackupRestore(String name) throws IOException {
        if (name == null || !name.matches("[A-Za-z0-9_\\-]{1,40}")) {
            throw new IOException("Ungültiger Service-Name");
        }

        requireNotRestoring(name);
        if (find(name).isPresent()) throw new IOException("Service läuft noch");
        Path directory = staticDir().resolve(name);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Statisches Service-Verzeichnis nicht gefunden");
        }
        StaticBackupRestore.requireNoPendingRestore(directory);
        restoring.add(key(name));
    }

    private SafeFs persistentBackupFiles(String task) throws IOException {
        if (task == null || !task.matches(de.jadenk.nexonet.node.task.ServiceTask.NAME_PATTERN)) {
            throw new IOException("Ungültiger Task-Name");
        }
        if (services.values().stream().anyMatch(service -> service.spec().task.equalsIgnoreCase(task))) {
            throw new IOException("Auf Node " + nodeName + " läuft noch ein Service des Tasks " + task);
        }
        Path root = persistentDir(task);
        if (Files.exists(root, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Ungültiges Verzeichnis für dauerhafte Task-Dateien");
        }
        return new SafeFs(root);
    }

    public synchronized List<SafeFs.FileEntry> listPersistentBackup(String task, String path) throws IOException {
        SafeFs fs = persistentBackupFiles(task);
        if (!Files.exists(fs.root(), LinkOption.NOFOLLOW_LINKS) && (path == null || path.isEmpty())) return List.of();
        return fs.list(path);
    }

    public synchronized byte[] readPersistentBackup(String task, String path, long offset, long size, long modified)
            throws IOException {
        return de.jadenk.nexonet.node.backup.BackupChunkReader.read(persistentBackupFiles(task), path, offset, size, modified);
    }

    /* ---------------------------------------------------------------- multi-step restore (dynamic, import) */

    /** The largest restore a node accepts in one go. */
    private static final long MAX_RESTORE_BYTES = 1024L * 1024 * 1024 * 1024;

    /**
     * The directory a restore step works on: the dauerhafte Dateien of a task ({@code persistent}) or the files of a
     * static service ({@code static}). Refused while anything of it runs on this node.
     */
    private synchronized Path restoreTarget(String kind, String name) throws IOException {
        if ("persistent".equals(kind)) {
            if (name == null || !name.matches(de.jadenk.nexonet.node.task.ServiceTask.NAME_PATTERN)) {
                throw new IOException("Ungültiger Task-Name");
            }
            if (services.values().stream().anyMatch(s -> s.spec().task.equalsIgnoreCase(name))) {
                throw new IOException("Auf Node " + nodeName + " läuft noch ein Service des Tasks " + name);
            }
            return persistentDir(name);
        }
        if ("static".equals(kind)) {
            if (name == null || !name.matches("[A-Za-z0-9_\\-]{1,40}")) {
                throw new IOException("Ungültiger Service-Name");
            }
            requireNotRestoring(name);
            if (find(name).isPresent()) {
                throw new IOException(name + " läuft noch auf Node " + nodeName);
            }
            return staticDir().resolve(name);
        }
        throw new IOException("Unbekannte Art der Wiederherstellung: " + kind);
    }

    /** Unpacks {@code archive} next to the target; nothing is replaced yet. */
    public void prepareRestore(String kind, String name, String id, Path archive) throws IOException {
        Path target = restoreTarget(kind, name);
        de.jadenk.nexonet.node.backup.DirectorySwap.prepare(target, id, fresh ->
                new de.jadenk.nexonet.node.backup.BackupStore(target.getParent())
                        .restoreToNewDirectory(archive, fresh, MAX_RESTORE_BYTES));
    }

    /** Swaps the prepared content in; returns where the former content lies ("" when there was none). */
    public synchronized String commitRestore(String kind, String name, String id) throws IOException {
        Path previous = de.jadenk.nexonet.node.backup.DirectorySwap.commit(restoreTarget(kind, name), id);
        return previous == null ? "" : previous.toString();
    }

    public synchronized void finishRestore(String kind, String name, String id) throws IOException {
        de.jadenk.nexonet.node.backup.DirectorySwap.finish(restoreTarget(kind, name), id);
    }

    public synchronized void rollbackRestore(String kind, String name, String id) throws IOException {
        de.jadenk.nexonet.node.backup.DirectorySwap.rollback(restoreTarget(kind, name), id);
    }

    public void discardRestore(String kind, String name, String id) throws IOException {
        de.jadenk.nexonet.node.backup.DirectorySwap.discard(restoreTarget(kind, name), id);
    }

    public synchronized void endBackupRestore(String name) {
        restoring.remove(key(name));
    }

    public synchronized void requireNotRestoring(String name) throws IOException {
        if (name != null && restoring.contains(key(name))) {
            throw new IOException("Wiederherstellung läuft noch auf der Node");
        }
    }

    public synchronized void deleteStatic(String name) throws IOException {
        requireNotRestoring(name);
        if (find(name).isPresent()) {
            throw new IOException("Service läuft noch");
        }
        if (!name.matches("[A-Za-z0-9_\\-]{1,40}")) {
            throw new IllegalArgumentException("Ungültiger Name");
        }
        // The panel keys static services in lower case; the folder keeps the original spelling.
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(staticDir())) {
            for (Path dir : stream) {
                if (dir.getFileName().toString().equalsIgnoreCase(name)) {
                    StaticBackupRestore.requireNoPendingRestore(dir);
                    deleteServiceDir(dir);
                }
            }
        }
    }

    /* ---------------------------------------------------------------- callbacks from LocalService */

    void log(LocalService service, String line) {
        pendingLogs.computeIfAbsent(service.name(), k -> new ArrayList<>());
        List<String> list = pendingLogs.get(service.name());
        synchronized (list) {
            list.add(line);
        }
    }

    private void flushLogs() {
        for (Map.Entry<String, List<String>> entry : pendingLogs.entrySet()) {
            List<String> lines;
            List<String> list = entry.getValue();
            synchronized (list) {
                if (list.isEmpty()) {
                    continue;
                }
                lines = new ArrayList<>(list);
                list.clear();
            }
            try {
                events.serviceLog(nodeName, entry.getKey(), lines);
            } catch (RuntimeException e) {
                LOG.debug("Log-Weitergabe fehlgeschlagen", e);
            }
        }
    }

    void stateChanged(LocalService service, ServiceState state, Integer exitCode, String message) {
        flushLogs();
        events.serviceState(nodeName, new NodeEvents.ServiceUpdate(service.name(), state, service.port(),
                service.pid(), exitCode, message));
    }

    void removed(LocalService service) {
        services.remove(key(service.name()), service);
        pendingLogs.remove(service.name());
    }

    /** Finds a free port at or above {@code preferred} that no other local service uses. */
    synchronized int allocatePort(int preferred, String bindHost, String serviceName) throws IOException {
        List<Integer> used = services.values().stream()
                .filter(s -> !s.name().equalsIgnoreCase(serviceName))
                .map(LocalService::port)
                .toList();
        for (int port = preferred; port < Math.min(65535, preferred + 2000); port++) {
            if (used.contains(port) || port == config.network.bridgePort || port == config.web.port
                    || port == config.cluster.port) {
                continue;
            }
            if (isFree(bindHost, port)) {
                return port;
            }
        }
        throw new IOException("Kein freier Port ab " + preferred);
    }

    /**
     * Waits up to {@code timeoutMs} until {@code port} is free – e.g. while the previous proxy process of
     * the same service still shuts down. Returns early when it is free; never fails.
     */
    void awaitPortFree(int port, String bindHost, String serviceName, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            boolean usedByOther;
            synchronized (this) {
                usedByOther = services.values().stream()
                        .anyMatch(s -> !s.name().equalsIgnoreCase(serviceName) && s.port() == port && s.state().alive());
            }
            if (usedByOther) {
                return; // another running service owns it – allocatePort picks the next one
            }
            if (isFree(bindHost, port)) {
                return;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static boolean isFree(String host, int port) {
        try (ServerSocket socket = new ServerSocket()) {
            // Like Minecraft and Velocity themselves: a socket in TIME_WAIT from the last run does not block.
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(InetAddress.getByName(host), port));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    void pruneCrashLogs() throws IOException {
        Path dir = crashDir();
        if (!Files.isDirectory(dir)) {
            return;
        }
        List<Path> logs = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.log")) {
            stream.forEach(logs::add);
        }
        if (logs.size() <= 100) {
            return;
        }
        logs.sort(Comparator.comparingLong(p -> p.toFile().lastModified()));
        for (int i = 0; i < logs.size() - 100; i++) {
            Files.deleteIfExists(logs.get(i));
        }
    }

    /* ---------------------------------------------------------------- statistics */

    private void sampleStats() {
        try {
            CentralProcessor cpu = systemInfo.getHardware().getProcessor();
            long[] ticks = cpu.getSystemCpuLoadTicks();
            if (lastCpuTicks != null) {
                cpuLoad = cpu.getSystemCpuLoadBetweenTicks(lastCpuTicks);
            }
            lastCpuTicks = ticks;
            OperatingSystem os = systemInfo.getOperatingSystem();
            // OSHI counts one fully used core as 1.0, so a busy server reads 2.0 or more on a multi-core machine.
            // The panel shows the share of the whole machine instead, like the node's own CPU value.
            int cores = Math.max(1, cpu.getLogicalProcessorCount());
            Map<Long, OSProcess> seen = new HashMap<>();
            for (LocalService service : services.values()) {
                long pid = service.javaPid();
                if (pid <= 0) {
                    continue;
                }
                OSProcess process = os.getProcess((int) pid);
                if (process == null) {
                    continue;
                }
                OSProcess previous = lastProcessSnapshot.get(pid);
                double load = previous == null ? 0 : process.getProcessCpuLoadBetweenTicks(previous);
                seen.put(pid, process);
                events.serviceStats(nodeName, service.name(), Math.max(0, Math.min(1, load / cores)), process.getResidentSetSize());
            }
            lastProcessSnapshot.clear();
            lastProcessSnapshot.putAll(seen);
        } catch (RuntimeException | LinkageError e) {
            LOG.debug("Statistik nicht verfügbar: {}", e.getMessage());
        }
    }

    public NodeHandle.NodeStats stats(String address) {
        long total = 0;
        long available = 0;
        int cores = Runtime.getRuntime().availableProcessors();
        String osName = System.getProperty("os.name") + " " + System.getProperty("os.version");
        try {
            GlobalMemory memory = systemInfo.getHardware().getMemory();
            total = memory.getTotal();
            available = memory.getAvailable();
            cores = systemInfo.getHardware().getProcessor().getLogicalProcessorCount();
            osName = systemInfo.getOperatingSystem().toString();
        } catch (RuntimeException | LinkageError ignored) {
            // OSHI unsupported
        }
        return new NodeHandle.NodeStats(nodeName, true, Version.get(), osName, System.getProperty("os.arch"), cores,
                cpuLoad, total, available, reservedMemoryMb(), config.resources.maxMemoryMb, services.size(),
                config.resources.maxServices, System.currentTimeMillis() - startedAt, address,
                java.list().stream().map(JavaRuntimes.Runtime::feature).distinct().sorted().toList());
    }

    /* ---------------------------------------------------------------- shutdown */

    public void shutdown() {
        LOG.info("Stoppe {} Services …", services.size());
        for (LocalService service : services.values()) {
            service.stop();
        }
        long deadline = System.currentTimeMillis() + (config.services.stopTimeoutSeconds + 5L) * 1000;
        while (!services.isEmpty() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        for (LocalService service : services.values()) {
            service.kill();
        }
        flushLogs();
        scheduler.shutdownNow();
        executor.shutdownNow();
    }
}
