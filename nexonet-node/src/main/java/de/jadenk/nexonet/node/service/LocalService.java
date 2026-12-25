package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.util.SafeFs;
import de.jadenk.nexonet.node.util.Threads;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.software.JavaRuntimes;
import de.jadenk.nexonet.node.software.SoftwareRepository;
import de.jadenk.nexonet.node.task.Environment;
import de.jadenk.nexonet.node.util.RingBuffer;
import de.jadenk.nexonet.protocol.Protocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** One server process on this node: preparation, process lifecycle and console I/O. */
public final class LocalService {

    private static final Logger LOG = LoggerFactory.getLogger(LocalService.class);

    private static final List<String> AIKAR = List.of(
            "-XX:+UseG1GC", "-XX:+ParallelRefProcEnabled", "-XX:MaxGCPauseMillis=200",
            "-XX:+UnlockExperimentalVMOptions", "-XX:+DisableExplicitGC", "-XX:+AlwaysPreTouch",
            "-XX:G1HeapWastePercent=5", "-XX:G1MixedGCCountTarget=4", "-XX:G1MixedGCLiveThresholdPercent=90",
            "-XX:G1RSetUpdatingPauseTimePercent=5", "-XX:SurvivorRatio=32", "-XX:+PerfDisableSharedMem",
            "-XX:MaxTenuringThreshold=1", "-Dusing.aikars.flags=https://mcflags.emc.gs", "-Daikars.new.flags=true");
    private static final List<String> AIKAR_SMALL = List.of("-XX:G1NewSizePercent=30", "-XX:G1MaxNewSizePercent=40",
            "-XX:G1HeapRegionSize=8M", "-XX:G1ReservePercent=20", "-XX:InitiatingHeapOccupancyPercent=15");
    private static final List<String> AIKAR_LARGE = List.of("-XX:G1NewSizePercent=40", "-XX:G1MaxNewSizePercent=50",
            "-XX:G1HeapRegionSize=16M", "-XX:G1ReservePercent=15", "-XX:InitiatingHeapOccupancyPercent=20");
    private static final List<String> VELOCITY = List.of("-XX:+UseG1GC", "-XX:G1HeapRegionSize=4M",
            "-XX:+UnlockExperimentalVMOptions", "-XX:+ParallelRefProcEnabled", "-XX:+AlwaysPreTouch");
    private static final List<String> KEPT_ENV = List.of("PATH", "LANG", "LC_ALL", "TZ", "HOME", "USER", "TMPDIR",
            "SystemRoot", "SYSTEMROOT", "windir", "TEMP", "TMP", "COMSPEC", "PATHEXT", "USERPROFILE", "APPDATA",
            "LOCALAPPDATA", "ProgramData", "NUMBER_OF_PROCESSORS", "PROCESSOR_ARCHITECTURE");

    private final LocalServiceHost host;
    private final ServiceSpec spec;
    private final Path dir;
    private final RingBuffer<String> recent = new RingBuffer<>(400);
    private final Object processLock = new Object();

    private volatile ServiceState state = ServiceState.PREPARING;
    private volatile Process process;
    private volatile long pid;
    private volatile int port;
    private volatile boolean stopRequested;
    private volatile boolean killed;
    /** The console printed the software's shutdown line (/stop in the game or console). */
    private volatile boolean shutdownSeen;
    /** The console printed a crash (watchdog, out of memory …); beats {@link #shutdownSeen}. */
    private volatile boolean crashSeen;
    private volatile long startedAt;

    LocalService(LocalServiceHost host, ServiceSpec spec, Path dir) {
        this.host = host;
        this.spec = spec;
        this.dir = dir;
    }

    public ServiceSpec spec() {
        return spec;
    }

    public String name() {
        return spec.name;
    }

    public Path dir() {
        return dir;
    }

    public ServiceState state() {
        return state;
    }

    public int port() {
        return port;
    }

    public long pid() {
        return pid;
    }

    public long startedAt() {
        return startedAt;
    }

    /** PID of the actual Java process (differs from {@link #pid} when started through sudo). */
    long javaPid() {
        Process p = process;
        if (p == null) {
            return 0;
        }
        return p.descendants().reduce((a, b) -> b).map(ProcessHandle::pid).orElse(p.pid());
    }

    private void console(String line) {
        recent.add(line);
        host.log(this, line);
    }

    private void system(String message) {
        console("[NexoNet] " + message);
    }

    private void setState(ServiceState newState, Integer exitCode, String message) {
        state = newState;
        host.stateChanged(this, newState, exitCode, message);
    }

    /* ---------------------------------------------------------------- start */

    void launch() {
        try {
            setState(ServiceState.PREPARING, null, null);
            boolean proxy = spec.environment.proxy();
            String bindHost = proxy || spec.standalone ? host.config().network.publicHost : host.config().network.internalHost;
            if (proxy || spec.standalone) {
                // Players connect to this port: wait for it after a restart instead of moving to the next one.
                host.awaitPortFree(spec.preferredPort, bindHost, spec.name, 20_000);
            }
            port = host.allocatePort(spec.preferredPort, bindHost, spec.name);
            setState(ServiceState.PREPARING, null, "Port " + port);

            // A static server keeps its own files after the first start; templates then only add what is
            // missing and update plugin jars, so worlds, edited configs and server.properties survive.
            boolean keepExisting = spec.staticService && Files.isDirectory(dir);
            if (!spec.staticService) {
                host.deleteServiceDir(dir);
            } else {
                host.reclaim(dir);
            }
            Files.createDirectories(dir);
            for (String template : spec.templates) {
                if (stopRequested) {
                    throw new AbortedException();
                }
                system(keepExisting ? "Ergänze aus Template " + template + " (vorhandene Dateien bleiben)" : "Kopiere Template " + template);
                host.resources().copyTemplate(template, dir, keepExisting);
            }
            restorePersistent();
            Placeholders.Result filled = Placeholders.apply(dir, spec.placeholders == null ? Map.of() : spec.placeholders);
            if (filled.replaced() > 0) {
                system("Datenbank-Zugang in " + filled.replaced() + " Datei(en) eingesetzt");
            }
            if (filled.unfilled() > 0) {
                system(spec.placeholders == null || spec.placeholders.isEmpty()
                        ? "Datenbank-Platzhalter gefunden, aber Task " + spec.task
                                + " hat keinen Datenbank-Zugang (Panel → Datenbank)"
                        : "Unbekannte Datenbank-Platzhalter in " + filled.unfilled() + " Datei(en)");
            }

            JobManager.Reporter reporter = new JobManager.Reporter() {
                @Override
                public void log(String line) {
                    system(line);
                }

                @Override
                public void progress(double fraction, String message) {
                    if (message != null && fraction >= 0) {
                        system(String.format(Locale.ROOT, "%3.0f %% %s", fraction * 100, message));
                    }
                }
            };
            SoftwareRepository.Resolved software = host.resources().software(spec, reporter);
            JavaRuntimes.Runtime java;
            try {
                java = host.java().select(spec.javaRuntime, software.javaMin());
            } catch (JavaRuntimes.NoSuitableJavaException missing) {
                if (!host.config().services.autoDownloadJava) {
                    throw missing;
                }
                system("Java " + missing.required() + " fehlt auf dieser Node – lade Eclipse Temurin automatisch");
                host.java().download(missing.required(), reporter);
                java = host.java().select(spec.javaRuntime, software.javaMin());
            }
            system("Nutze Java " + java.version() + " (" + java.path() + ")");

            if (stopRequested) {
                throw new AbortedException();
            }
            PlatformConfigurer.configure(spec, dir, bindHost, port, this::system, keepExisting);
            if (!spec.apartFromNetwork()) {
                LuckPermsStorage.apply(spec, dir, this::system);
            } else {
                for (String removed : NetworkPlugins.strip(dir)) {
                    system("Nicht im Netzwerk: " + removed + " entfernt");
                }
            }
            if (spec.environment.bridge() && !spec.apartFromNetwork()) {
                Path plugins = dir.resolve("plugins");
                Files.createDirectories(plugins);
                Files.copy(host.bridgeJar(), plugins.resolve("nexonet-bridge.jar"), StandardCopyOption.REPLACE_EXISTING);
            }
            Files.createDirectories(dir.resolve(".nexonet"));
            Files.writeString(dir.resolve(".nexonet").resolve("README.txt"),
                    "Dieser Ordner wird von NexoNet verwaltet. Service: " + spec.name + ", Task: " + spec.task + "\n");

            if (host.endStrays(spec.name, Math.max(5, host.config().services.stopTimeoutSeconds)) > 0) {
                system("Ein alter Prozess dieses Services lief noch ohne NexoNet und wurde beendet");
            }
            List<String> command = buildCommand(java, software.jar());
            ProcessBuilder builder = new ProcessBuilder(command)
                    .directory(dir.toFile())
                    .redirectErrorStream(true);
            prepareEnvironment(builder.environment());
            if (host.runAsUser() != null) {
                List<Path> foreign = makeGroupWritable(dir, host.runAsUser());
                if (!foreign.isEmpty()) {
                    // Typically uploaded over SFTP by another login: NexoNet cannot change their permissions,
                    // and the server user may not be able to read them.
                    String self = System.getProperty("user.name");
                    system("Achtung: " + foreign.size() + " Datei(en) gehören einem anderen Benutzer, z. B. "
                            + dir.relativize(foreign.get(0)).toString().replace('\\', '/')
                            + ". Der Server darf sie womöglich nicht lesen. Einmalig reparieren mit: sudo chown -R "
                            + self + ":" + self + " " + dir + " – danach neu starten. SFTP richtig einrichten: docs/hardening.md");
                }
            }

            synchronized (processLock) {
                if (stopRequested) {
                    throw new AbortedException();
                }
                setState(ServiceState.STARTING, null, null);
                system("Starte " + spec.environment.displayName() + " " + spec.version + " mit " + spec.memoryMb + " MB");
                process = builder.start();
                pid = process.pid();
                startedAt = System.currentTimeMillis();
            }
            setState(ServiceState.STARTING, null, null);
            Threads.daemon("console-" + spec.name, this::pumpOutput);
            process.onExit().thenAccept(p -> onExit(p.exitValue()));
        } catch (AbortedException e) {
            system("Start abgebrochen");
            finish(ServiceState.STOPPED, null, "Start abgebrochen");
        } catch (Throwable t) {
            String message = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            system("Start fehlgeschlagen: " + message);
            LOG.warn("Service {} konnte nicht starten: {}", spec.name, message);
            finish(ServiceState.CRASHED, null, message);
        }
    }

    private List<String> buildCommand(JavaRuntimes.Runtime java, Path jar) {
        List<String> command = new ArrayList<>();
        String runAs = host.runAsUser();
        if (runAs != null) {
            command.addAll(List.of("sudo", "-n", "-u", runAs,
                    "--preserve-env=" + String.join(",", Protocol.ENV_SERVICE, Protocol.ENV_TASK, Protocol.ENV_TOKEN,
                            Protocol.ENV_BRIDGE_URL, Protocol.ENV_GUARD_TOKEN, Protocol.ENV_NODE), "--"));
        }
        command.add(java.path());
        int memory = spec.memoryMb;
        switch (spec.jvmPreset == null ? "aikar" : spec.jvmPreset) {
            case "aikar" -> {
                command.add("-Xms" + memory + "M");
                command.add("-Xmx" + memory + "M");
                command.addAll(AIKAR);
                command.addAll(memory >= 12_288 ? AIKAR_LARGE : AIKAR_SMALL);
            }
            case "velocity" -> {
                command.add("-Xms" + Math.max(128, memory / 2) + "M");
                command.add("-Xmx" + memory + "M");
                command.addAll(VELOCITY);
            }
            default -> {
                command.add("-Xms" + Math.max(128, memory / 2) + "M");
                command.add("-Xmx" + memory + "M");
            }
        }
        command.addAll(spec.jvmFlags);
        command.add("-Dfile.encoding=UTF-8");
        command.add("-Dnexonet.service=" + spec.name);
        command.add(host.processes().homeMarker());
        if (spec.environment == Environment.VELOCITY || spec.environment == Environment.BUNGEECORD) {
            command.add("-Dterminal.jline=false");
            command.add("-Dterminal.ansi=true");
        }
        command.add("-jar");
        command.add(jar.toAbsolutePath().toString());
        if (spec.environment.usesNogui()) {
            command.add("nogui");
        }
        command.addAll(spec.processArgs);
        return command;
    }

    private void prepareEnvironment(Map<String, String> env) {
        Map<String, String> keep = new java.util.HashMap<>();
        for (String key : KEPT_ENV) {
            String value = env.get(key);
            if (value != null) {
                keep.put(key, value);
            }
        }
        // Do not leak the node's own environment (secrets, tokens) into server processes.
        env.clear();
        env.putAll(keep);
        env.putAll(spec.env);
        env.put(Protocol.ENV_SERVICE, spec.name);
        env.put(Protocol.ENV_TASK, spec.task);
        env.put(Protocol.ENV_NODE, host.nodeName());
        if (spec.environment.bridge() && !spec.apartFromNetwork()) {
            env.put(Protocol.ENV_TOKEN, spec.bridgeToken);
            env.put(Protocol.ENV_BRIDGE_URL, "ws://127.0.0.1:" + host.config().network.bridgePort + "/bridge");
        }
        if ("BUNGEECORD".equalsIgnoreCase(spec.proxyType) && !spec.standalone) {
            env.put(Protocol.ENV_GUARD_TOKEN, spec.guardToken);
        }
    }

    /** Opens the service directory for the shared group; returns files owned by someone else than us or the server user. */
    private static List<Path> makeGroupWritable(Path dir, String serverUser) throws IOException {
        String self = System.getProperty("user.name");
        List<Path> foreign = new java.util.ArrayList<>();
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    chmod(d, "rwxrwx---");
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile()) {
                        chmod(f, "rw-rw----");
                    }
                    return FileVisitResult.CONTINUE;
                }

                /** Files the service user created (static services) belong to it; those were handed back by reclaim(). */
                private void chmod(Path p, String mode) {
                    try {
                        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString(mode));
                    } catch (IOException e) {
                        try {
                            String owner = Files.getOwner(p).getName();
                            if (!owner.equals(self) && !owner.equals(serverUser)) {
                                foreign.add(p);
                            }
                        } catch (IOException ignored) {
                            // cannot tell
                        }
                    }
                }
            });
        } catch (UnsupportedOperationException ignored) {
            // not POSIX
        }
        return foreign;
    }

    private void pumpOutput() {
        Process p = process;
        if (p == null) {
            return;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                console(line);
                if (state == ServiceState.STARTING && isReadyLine(line)) {
                    markRunning("Konsole");
                }
                switch (ShutdownWatch.line(spec.environment, line)) {
                    case STOPPING -> shutdownSeen = true;
                    case CRASH -> crashSeen = true;
                    default -> {
                    }
                }
            }
        } catch (IOException ignored) {
            // process ended
        }
    }

    private boolean isReadyLine(String line) {
        if (spec.environment == Environment.BUNGEECORD) {
            return line.contains("Listening on /");
        }
        return line.contains("Done (") && line.contains(")!");
    }

    void markRunning(String source) {
        if (state == ServiceState.STARTING) {
            setState(ServiceState.RUNNING, null, "Bereit (" + source + ")");
        }
    }

    /* ---------------------------------------------------------------- stop */

    void stop() {
        synchronized (processLock) {
            stopRequested = true;
            Process p = process;
            if (p == null || !p.isAlive()) {
                return;
            }
            if (state != ServiceState.STOPPING) {
                setState(ServiceState.STOPPING, null, null);
            }
            system("Stoppe Service");
            writeCommand(spec.environment.stopCommand());
        }
        int timeout = Math.max(5, host.config().services.stopTimeoutSeconds);
        host.schedule(() -> {
            if (process != null && process.isAlive()) {
                system("Stop-Timeout nach " + timeout + " s – beende Prozess");
                kill();
            }
        }, timeout);
    }

    void kill() {
        synchronized (processLock) {
            stopRequested = true;
            killed = true;
            Process p = process;
            if (p == null) {
                return;
            }
            // under runAsUser the server is a child of sudo and belongs to the service user: killing only sudo
            // would leave it running while the panel shows it stopped
            p.descendants().forEach(d -> host.processes().kill(
                    new ServiceProcesses.Found(d.pid(), spec.name, d.info().user().orElse(""))));
            p.destroyForcibly();
        }
    }

    boolean command(String line) {
        if (line == null || line.isBlank() || line.length() > 2000) {
            return false;
        }
        Process p = process;
        if (p == null || !p.isAlive()) {
            return false;
        }
        String clean = line.replace("\r", "").replace("\n", " ");
        if (ShutdownWatch.isStopCommand(spec.environment, clean)) {
            // a stop from the panel console is a stop, not a crash: same path as the stop button
            console("> " + clean);
            stop();
            return true;
        }
        console("> " + clean);
        return writeCommand(clean);
    }

    private boolean writeCommand(String line) {
        Process p = process;
        if (p == null) {
            return false;
        }
        try {
            OutputStream out = p.getOutputStream();
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void onExit(int exitCode) {
        // the process NexoNet started is gone – make sure the server itself is too, before the panel says so
        host.endStrays(spec.name, killed ? 5 : Math.max(5, host.config().services.stopTimeoutSeconds));
        // stopped from the panel, or shut down cleanly from inside (/stop in the game, a plugin calling shutdown)
        boolean fromInside = !stopRequested && shutdownSeen && !crashSeen && exitCode == 0;
        boolean expected = stopRequested || fromInside;
        system("Prozess beendet (Exit-Code " + exitCode + ")" + (killed ? " – erzwungen" : "")
                + (fromInside ? " – vom Server selbst gestoppt" : ""));
        finish(expected ? ServiceState.STOPPED : ServiceState.CRASHED, exitCode,
                expected ? (fromInside ? "Auf dem Server gestoppt (/stop)" : null)
                        : "Unerwartet beendet (Exit-Code " + exitCode + ")");
    }

    private void finish(ServiceState finalState, Integer exitCode, String message) {
        if (finalState == ServiceState.CRASHED && host.config().services.keepCrashLogs) {
            writeCrashLog();
        }
        if (!spec.staticService) {
            try {
                waitForExit();
                savePersistent();
                host.deleteServiceDir(dir);
            } catch (IOException e) {
                LOG.debug("Konnte {} nicht löschen: {}", dir, e.getMessage());
            }
        } else {
            // Plugins like spark leave private files (mode 600) of the service user behind; hand them back to
            // the shared group right away, so backups, exports and the file manager can read the stopped server.
            waitForExit();
            host.reclaim(dir);
        }
        setState(finalState, exitCode, message);
        host.removed(this);
    }

    /** Copies the task's kept files and folders over the fresh service directory (they win over templates). */
    private void restorePersistent() throws IOException {
        if (spec.staticService || spec.persistentPaths == null || spec.persistentPaths.isEmpty()) {
            return;
        }
        SafeFs store = new SafeFs(host.persistentDir(spec.task));
        SafeFs target = new SafeFs(dir);
        for (String path : spec.persistentPaths) {
            Path from = store.resolve(path);
            if (!Files.exists(from)) {
                continue;
            }
            Path to = target.resolve(path);
            SafeFs.deleteRecursively(to);
            if (Files.isDirectory(from)) {
                SafeFs.copyRecursively(from, to);
            } else {
                Files.createDirectories(to.getParent());
                Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
            }
            system("Dauerhaft: " + path + " wiederhergestellt");
        }
    }

    /** Saves the task's kept files and folders before the directory of a dynamic service is deleted. */
    private void savePersistent() {
        if (spec.persistentPaths == null || spec.persistentPaths.isEmpty() || !Files.isDirectory(dir)) {
            return;
        }
        host.reclaim(dir);
        for (String path : spec.persistentPaths) {
            try {
                SafeFs source = new SafeFs(dir);
                Path from = source.resolve(path);
                if (!Files.exists(from)) {
                    continue; // never wipe a saved copy because this run did not have the path
                }
                Path storeRoot = host.persistentDir(spec.task);
                Files.createDirectories(storeRoot);
                Path to = new SafeFs(storeRoot).resolve(path);
                Path temp = to.resolveSibling(to.getFileName() + ".nexonet-tmp");
                SafeFs.deleteRecursively(temp);
                if (Files.isDirectory(from)) {
                    SafeFs.copyRecursively(from, temp);
                } else {
                    Files.createDirectories(temp.getParent());
                    Files.copy(from, temp, StandardCopyOption.REPLACE_EXISTING);
                }
                // Swap in only after the copy is complete – a failed copy keeps the old state.
                SafeFs.deleteRecursively(to);
                Files.move(temp, to);
                system("Dauerhaft: " + path + " gesichert");
            } catch (IOException | RuntimeException e) {
                LOG.warn("{}: {} konnte nicht gesichert werden: {}", spec.name, path, e.getMessage());
            }
        }
    }

    private void waitForExit() {
        Process p = process;
        if (p != null) {
            try {
                p.waitFor(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void writeCrashLog() {
        try {
            Path crashDir = host.crashDir();
            Files.createDirectories(crashDir);
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            Path file = crashDir.resolve(spec.name + "-" + stamp + ".log");
            Path latest = dir.resolve("logs").resolve("latest.log");
            if (Files.isRegularFile(latest)) {
                Files.copy(latest, file, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.write(file, recent.tail(400), StandardCharsets.UTF_8);
            }
            host.pruneCrashLogs();
        } catch (IOException e) {
            LOG.debug("Crash-Log für {} nicht geschrieben: {}", spec.name, e.getMessage());
        }
    }

    private static final class AbortedException extends Exception {
    }
}
