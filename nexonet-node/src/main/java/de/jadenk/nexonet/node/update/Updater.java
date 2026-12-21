package de.jadenk.nexonet.node.update;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.Version;
import de.jadenk.nexonet.node.util.Http;
import de.jadenk.nexonet.node.util.Threads;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks for newer NexoNet releases on GitHub and installs them: downloads NexoNet.jar, verifies it
 * against SHA256SUMS of the same release, swaps it in and restarts the node.
 */
public final class Updater {

    private static final Logger LOG = LoggerFactory.getLogger(Updater.class);
    public static final String REPO = "JadnK/NexoNet";
    /** Overridable with -Dnexonet.updateApi=… for testing against a local release server. */
    private static final String API = System.getProperty("nexonet.updateApi",
            "https://api.github.com/repos/" + REPO + "/releases");
    private static final Pattern VERSION = Pattern.compile("^v?(\\d+)\\.(\\d+)\\.(\\d+)$");
    /** systemd restarts NexoNet on this exit code (Restart=on-failure in nexonet.service). */
    public static final int RESTART_EXIT_CODE = 3;

    /** Set while an update waits for the shutdown to finish; started as the very last step. */
    private static volatile Runnable pendingRelaunch;

    public record Release(String version, String tag, String notes, String url, String jarUrl, String sumsUrl,
                          String publishedAt) {
    }

    public enum State { IDLE, DOWNLOADING, RESTARTING, FAILED }

    private final String[] programArgs;
    private final IntConsumer exit;
    private volatile Release latest;
    private volatile String announced;
    private volatile java.util.function.Consumer<Release> onAvailable = release -> { };
    /** Runs after the new version is in place and before the restart, e.g. to warn players. May block. */
    private volatile Runnable beforeRestart = () -> { };

    public void beforeRestart(Runnable hook) {
        this.beforeRestart = hook == null ? () -> { } : hook;
    }

    /** Called once per new version found by the automatic check. */
    public void onAvailable(java.util.function.Consumer<Release> listener) {
        this.onAvailable = listener == null ? release -> { } : listener;
    }
    private volatile long checkedAt;
    private volatile String error;
    private volatile State state = State.IDLE;
    private volatile String message;
    private volatile int progress = -1;

    /**
     * @param programArgs the arguments NexoNet was started with, reused when it relaunches itself
     * @param exit        ends the process with the given code (shutdown hooks still run)
     */
    public Updater(String[] programArgs, IntConsumer exit) {
        this.programArgs = programArgs.clone();
        this.exit = exit;
    }

    /* ---------------------------------------------------------------- checking */

    public void startAutoCheck(BooleanSupplier enabled) {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "nexonet-update-check");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            if (!enabled.getAsBoolean() || "dev".equals(blockerKind())) {
                return;
            }
            check();
            if (available()) {
                LOG.info("NexoNet {} ist verfügbar (installiert: {}) – im Panel unter Einstellungen → Updates installieren.",
                        latest.version(), Version.get());
                Release release = latest;
                if (!release.version().equals(announced)) {
                    announced = release.version();
                    onAvailable.accept(release);
                }
            }
        }, 20, TimeUnit.HOURS.toSeconds(6), TimeUnit.SECONDS);
    }

    public synchronized void check() {
        try {
            latest = parse(Http.getJson(API + "/latest", Map.of("Accept", "application/vnd.github+json")));
            error = null;
        } catch (IOException | RuntimeException e) {
            error = "Update-Prüfung fehlgeschlagen: " + e.getMessage();
            LOG.debug(error);
        }
        checkedAt = System.currentTimeMillis();
    }

    public Release release(String version) throws IOException {
        return parse(Http.getJson(API + "/tags/v" + version, Map.of("Accept", "application/vnd.github+json")));
    }

    static Release parse(JsonNode json) {
        String tag = json.path("tag_name").asText();
        String jar = null;
        String sums = null;
        for (JsonNode asset : json.path("assets")) {
            String name = asset.path("name").asText();
            if (name.equals("NexoNet.jar")) {
                jar = asset.path("browser_download_url").asText();
            } else if (name.equals("SHA256SUMS")) {
                sums = asset.path("browser_download_url").asText();
            }
        }
        return new Release(tag.startsWith("v") ? tag.substring(1) : tag, tag, json.path("body").asText(""),
                json.path("html_url").asText(), jar, sums, json.path("published_at").asText(null));
    }

    public Release latest() {
        return latest;
    }

    public boolean available() {
        Release release = latest;
        return release != null && release.jarUrl() != null && newer(release.version(), Version.get());
    }

    /** true when {@code candidate} is a higher x.y.z version than {@code current}. */
    public static boolean newer(String candidate, String current) {
        int[] a = parts(candidate);
        int[] b = parts(current);
        if (a == null || b == null) {
            return false;
        }
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) {
                return a[i] > b[i];
            }
        }
        return false;
    }

    private static int[] parts(String version) {
        Matcher m = VERSION.matcher(version == null ? "" : version.trim());
        if (!m.matches()) {
            return null;
        }
        return new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
    }

    /* ---------------------------------------------------------------- installing */

    private String blockerKind() {
        if (parts(Version.get()) == null) {
            return "dev";
        }
        if (Files.exists(Path.of("/.dockerenv"))) {
            return "docker";
        }
        Path jar = runningJar();
        if (jar == null) {
            return "nojar";
        }
        if (!Files.isWritable(jar.getParent()) || Files.exists(jar) && !Files.isWritable(jar)) {
            return "readonly";
        }
        return null;
    }

    /** Why this installation cannot update itself, or null. */
    public String blocker() {
        String kind = blockerKind();
        if (kind == null) {
            return null;
        }
        return switch (kind) {
            case "dev" -> "Entwicklungs-Build – automatische Updates gibt es nur für Release-Versionen.";
            case "docker" -> "NexoNet läuft in Docker. Aktualisiere mit „docker compose build --pull && docker compose up -d“.";
            case "nojar" -> "Die laufende NexoNet.jar wurde nicht gefunden.";
            default -> "Kein Schreibrecht für " + runningJar() + ".";
        };
    }

    public static Path runningJar() {
        try {
            Path path = Path.of(Updater.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.isRegularFile(path) && path.getFileName().toString().endsWith(".jar") ? path : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Downloads and verifies {@code release} in the background, then restarts NexoNet with it. */
    public synchronized void install(Release release) {
        if (state == State.DOWNLOADING || state == State.RESTARTING) {
            throw new IllegalStateException("Ein Update läuft bereits.");
        }
        String blocker = blocker();
        if (blocker != null) {
            throw new IllegalStateException(blocker);
        }
        if (release.jarUrl() == null) {
            throw new IllegalStateException("Das Release " + release.tag() + " enthält keine NexoNet.jar.");
        }
        state = State.DOWNLOADING;
        message = "Lade NexoNet " + release.version() + " herunter";
        progress = 0;
        Threads.daemon("nexonet-update", () -> run(release));
    }

    private void run(Release release) {
        try {
            Path jar = runningJar();
            String hash = expectedHash(release);
            Path download = jar.resolveSibling(jar.getFileName() + ".update");
            Http.download(release.jarUrl(), download, "SHA-256", hash, (done, total) -> {
                if (total > 0) {
                    progress = (int) Math.min(99, done * 100 / total);
                }
            });
            boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            if (!windows) {
                // The running JVM keeps the old file open; the new one takes its place right away.
                Files.move(download, jar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
            boolean systemd = System.getenv("INVOCATION_ID") != null;
            if (!systemd) {
                pendingRelaunch = relaunch(jar, windows ? download : null);
            }
            state = State.RESTARTING;
            message = "NexoNet " + release.version() + " ist installiert – die Server zählen herunter, dann startet NexoNet neu";
            progress = 100;
            try {
                beforeRestart.run();
            } catch (RuntimeException e) {
                LOG.warn("Neustart-Hinweis fehlgeschlagen: {}", e.getMessage());
            }
            message = "NexoNet " + release.version() + " ist installiert und startet neu";
            LOG.info("Update auf NexoNet {} installiert – starte neu{}", release.version(),
                    systemd ? " (über systemd)" : "");
            exit.accept(systemd ? RESTART_EXIT_CODE : 0);
        } catch (Exception e) {
            state = State.FAILED;
            message = "Update fehlgeschlagen: " + e.getMessage();
            progress = -1;
            LOG.error(message);
        }
    }

    private static String expectedHash(Release release) throws IOException {
        if (release.sumsUrl() == null) {
            throw new IOException("Das Release enthält keine SHA256SUMS");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(release.sumsUrl()))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", Http.userAgent())
                .GET()
                .build();
        String sums;
        try {
            HttpResponse<String> response = Http.client().send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new IOException("SHA256SUMS: HTTP " + response.statusCode());
            }
            sums = response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Abgebrochen", e);
        }
        for (String line : sums.split("\\R")) {
            String[] fields = line.trim().split("\\s+");
            if (fields.length == 2 && fields[1].replace("*", "").equals("NexoNet.jar")) {
                return fields[0];
            }
        }
        throw new IOException("Keine Prüfsumme für NexoNet.jar in SHA256SUMS");
    }

    /** Starts NexoNet again with the same JVM options and arguments, in the same terminal. */
    private Runnable relaunch(Path jar, Path windowsDownload) {
        String java = ProcessHandle.current().info().command().orElse("java");
        List<String> jvm = new ArrayList<>(ManagementFactory.getRuntimeMXBean().getInputArguments());
        // JAVA_TOOL_OPTIONS reach the new process through the environment anyway.
        String toolOptions = System.getenv("JAVA_TOOL_OPTIONS");
        if (toolOptions != null) {
            jvm.removeIf(toolOptions::contains);
        }
        List<String> command = new ArrayList<>();
        if (windowsDownload != null) {
            // A running jar is locked on Windows: wait for this process to end, then swap and start.
            StringBuilder line = new StringBuilder("ping -n 4 127.0.0.1 >nul & move /y \"")
                    .append(windowsDownload).append("\" \"").append(jar).append("\" >nul & \"").append(java).append('"');
            jvm.forEach(arg -> line.append(" \"").append(arg).append('"'));
            line.append(" -jar \"").append(jar).append('"');
            for (String arg : programArgs) {
                line.append(" \"").append(arg).append('"');
            }
            command.addAll(List.of("cmd", "/c", line.toString()));
        } else {
            command.add(java);
            command.addAll(jvm);
            command.add("-jar");
            command.add(jar.toString());
            command.addAll(List.of(programArgs));
        }
        return () -> {
            try {
                new ProcessBuilder(command).inheritIO().start();
            } catch (IOException e) {
                LOG.error("Neustart nach dem Update fehlgeschlagen – bitte NexoNet von Hand starten: {}", e.getMessage());
            }
        };
    }

    /**
     * Restarts NexoNet outside an update (e.g. to apply an import): under systemd by its exit code, otherwise by
     * starting the same jar again after the shutdown. Waits {@code delayMillis} first so an HTTP answer gets out.
     */
    public void restartNow(long delayMillis) {
        boolean systemd = System.getenv("INVOCATION_ID") != null;
        if (!systemd) {
            try {
                pendingRelaunch = relaunch(runningJar(), null);
            } catch (RuntimeException e) {
                LOG.warn("NexoNet kann sich nicht selbst neu starten ({}) – bitte von Hand starten", e.getMessage());
            }
        }
        Thread thread = new Thread(() -> {
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exit.accept(systemd ? RESTART_EXIT_CODE : 0);
        }, "nexonet-restart");
        thread.setDaemon(false);
        thread.start();
    }

    /** Called as the last step of the shutdown. */
    public static void runPendingRelaunch() {
        Runnable relaunch = pendingRelaunch;
        pendingRelaunch = null;
        if (relaunch != null) {
            relaunch.run();
        }
    }

    /* ---------------------------------------------------------------- workers */

    /** Starts an explicitly requested worker update, reporting errors before accepting it. */
    public void updateWorker(String headVersion) throws IOException {
        if (!newer(headVersion, Version.get())) {
            throw new IllegalStateException("Die Head-Version ist nicht neuer als diese Node.");
        }
        install(release(headVersion));
    }

    /** Workers follow the head: a newer head version is installed right away. */
    public void followHead(String headVersion) {
        if (!newer(headVersion, Version.get())) {
            if (newer(Version.get(), headVersion)) {
                LOG.warn("Die Head-Node läuft mit NexoNet {}, diese Node mit {} – bitte die Head-Node aktualisieren.",
                        headVersion, Version.get());
            }
            return;
        }
        String blocker = blocker();
        if (blocker != null) {
            LOG.warn("Head-Node läuft mit NexoNet {}, diese Node mit {}. {}", headVersion, Version.get(), blocker);
            return;
        }
        try {
            LOG.info("Head-Node läuft mit NexoNet {} – aktualisiere diese Node", headVersion);
            install(release(headVersion));
        } catch (IOException | IllegalStateException e) {
            LOG.error("Automatisches Update auf {} fehlgeschlagen: {}", headVersion, e.getMessage());
        }
    }

    /* ---------------------------------------------------------------- view */

    public Map<String, Object> view(boolean autoCheck) {
        Release release = latest;
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("current", Version.get());
        view.put("latest", release == null ? null : release.version());
        view.put("notes", release == null ? null : release.notes());
        view.put("url", release == null ? null : release.url());
        view.put("publishedAt", release == null ? null : release.publishedAt());
        view.put("available", available());
        view.put("checkedAt", checkedAt == 0 ? null : checkedAt);
        view.put("error", error);
        view.put("state", state.name());
        view.put("message", message);
        view.put("progress", progress);
        view.put("blocker", blocker());
        view.put("autoCheck", autoCheck);
        return view;
    }
}
