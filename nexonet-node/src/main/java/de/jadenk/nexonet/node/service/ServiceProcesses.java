package de.jadenk.nexonet.node.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds and ends server processes of this installation by their markers on the command line
 * ({@code -Dnexonet.service=<name>}, {@code -Dnexonet.home=<data dir>}), also when they run as another user
 * ({@code services.runAsUser}) and no longer belong to NexoNet – e.g. after a crash of the node or when only
 * {@code sudo} was killed. That way no server runs while the panel shows it stopped.
 */
final class ServiceProcesses {
    private static final Logger LOG = LoggerFactory.getLogger(ServiceProcesses.class);
    static final String SERVICE_MARKER = "-Dnexonet.service=";
    static final String HOME_MARKER = "-Dnexonet.home=";
    private static final Pattern SERVICE = Pattern.compile("-Dnexonet\\.service=([A-Za-z0-9_\\-]{1,64})");

    /** One server process: its pid, the service it runs, and the user it runs as. */
    record Found(long pid, String service, String user) {
    }

    private final String home;
    private final String runAsUser;

    ServiceProcesses(Path dataDir, String runAsUser) {
        this.home = dataDir.toAbsolutePath().normalize().toString();
        this.runAsUser = runAsUser;
    }

    String homeMarker() {
        return HOME_MARKER + home;
    }

    /** All server processes of this installation (not of other NexoNet installations on the same machine). */
    List<Found> all() {
        List<Found> found = new ArrayList<>();
        long self = ProcessHandle.current().pid();
        ProcessHandle.allProcesses().forEach(handle -> {
            if (handle.pid() == self) return;
            ProcessHandle.Info info = handle.info();
            Optional<String[]> args = info.arguments();
            Optional<String> service = args.isPresent() && args.get().length > 0
                    ? match(info.command().orElse(""), List.of(args.get()))
                    : info.commandLine().flatMap(this::match);
            service.ifPresent(name -> found.add(new Found(handle.pid(), name, info.user().orElse(""))));
        });
        return found;
    }

    /** The service of a process, given its executable and arguments (exact, also with spaces in paths). */
    Optional<String> match(String command, List<String> args) {
        if (command.endsWith("/sudo") || command.endsWith("\\sudo") || command.equals("sudo")) return Optional.empty();
        String service = null;
        String marker = null;
        boolean jarInHome = false;
        for (String arg : args) {
            if (arg.startsWith(SERVICE_MARKER)) service = arg.substring(SERVICE_MARKER.length());
            else if (arg.startsWith(HOME_MARKER)) marker = arg.substring(HOME_MARKER.length());
            else if (arg.startsWith(home + "/") || arg.startsWith(home + "\\")) jarInHome = true;
        }
        if (service == null || !service.matches("[A-Za-z0-9_\\-]{1,64}")) return Optional.empty();
        // started by an older version without the marker: the server jar lies in our data directory
        boolean ours = marker != null ? marker.equals(home) : jarInHome;
        return ours ? Optional.of(service) : Optional.empty();
    }

    /** Same from a plain command line, where the operating system gives no argument list. */
    Optional<String> match(String commandLine) {
        if (!commandLine.contains(SERVICE_MARKER)) return Optional.empty();
        String first = commandLine.strip().split("\\s+", 2)[0];
        if (first.endsWith("/sudo") || first.equals("sudo")) return Optional.empty();
        Matcher service = SERVICE.matcher(commandLine);
        if (!service.find()) return Optional.empty();
        boolean ours = commandLine.contains(HOME_MARKER)
                ? commandLine.contains(HOME_MARKER + home + " ") || commandLine.endsWith(HOME_MARKER + home)
                : commandLine.contains(" " + home + "/") || commandLine.contains(" " + home + "\\");
        return ours ? Optional.of(service.group(1)) : Optional.empty();
    }

    /**
     * Ends a process: first asks it to stop (SIGTERM – Minecraft servers save and shut down), after
     * {@code graceSeconds} it is killed. Returns whether it is gone.
     */
    boolean end(Found process, int graceSeconds) {
        Optional<ProcessHandle> handle = ProcessHandle.of(process.pid());
        if (handle.isEmpty() || !handle.get().isAlive()) return true;
        signal(process, false);
        if (waitGone(handle.get(), graceSeconds)) return true;
        LOG.warn("Prozess {} ({}) reagiert nicht – wird hart beendet", process.pid(), process.service());
        signal(process, true);
        return waitGone(handle.get(), 10);
    }

    /** Kills at once (SIGKILL), e.g. after the stop timeout. */
    void kill(Found process) {
        signal(process, true);
    }

    private void signal(Found process, boolean force) {
        ProcessHandle handle = ProcessHandle.of(process.pid()).orElse(null);
        if (handle == null) return;
        String self = System.getProperty("user.name", "");
        boolean own = process.user().isEmpty() || process.user().equals(self)
                || process.user().endsWith("\\" + self); // Windows: DOMAIN\\user
        if (own || runAsUser == null) {
            if (force) handle.destroyForcibly();
            else handle.destroy();
            return;
        }
        // a process of the service user may only be signalled as that user
        try {
            Process kill = new ProcessBuilder("sudo", "-n", "-u", runAsUser, "kill", "-s", force ? "KILL" : "TERM",
                    Long.toString(process.pid()))
                    .redirectErrorStream(true)
                    .start();
            kill.getInputStream().readAllBytes();
            if (!kill.waitFor(15, TimeUnit.SECONDS)) {
                kill.destroyForcibly();
            } else if (kill.exitValue() != 0) {
                LOG.warn("Konnte Prozess {} ({}) nicht als {} beenden – sudo-Regel prüfen, siehe docs/hardening.md",
                        process.pid(), process.service(), runAsUser);
            }
        } catch (IOException e) {
            LOG.warn("Konnte Prozess {} nicht beenden: {}", process.pid(), e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean waitGone(ProcessHandle handle, int seconds) {
        try {
            handle.onExit().get(Math.max(1, seconds), TimeUnit.SECONDS);
            return true;
        } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e) {
            return !handle.isAlive();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return !handle.isAlive();
        }
    }
}
