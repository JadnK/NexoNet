package de.jadenk.nexonet.node.software;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.util.Archives;
import de.jadenk.nexonet.node.util.Http;
import de.jadenk.nexonet.node.util.Ids;
import de.jadenk.nexonet.node.util.SafeFs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Finds installed Java runtimes and downloads Eclipse Temurin when a server version needs a
 * newer Java than the machine has (Minecraft 26.x needs Java 25, 1.20.5+ needs Java 21).
 */
public final class JavaRuntimes {

    private static final Logger LOG = LoggerFactory.getLogger(JavaRuntimes.class);

    public record Runtime(String id, String path, int feature, String version, String vendor, boolean managed) {
    }

    private final Path managedDir;
    private final NodeConfig config;
    private final Path configFile;
    private final List<Runtime> runtimes = new CopyOnWriteArrayList<>();

    public JavaRuntimes(Path managedDir, NodeConfig config, Path configFile) throws IOException {
        this.managedDir = managedDir;
        this.config = config;
        this.configFile = configFile;
        Files.createDirectories(managedDir);
    }

    public List<Runtime> list() {
        List<Runtime> list = new ArrayList<>(runtimes);
        list.sort(Comparator.comparingInt(Runtime::feature).reversed().thenComparing(Runtime::path));
        return list;
    }

    public synchronized void detect() {
        Set<Path> candidates = new LinkedHashSet<>();
        ProcessHandle.current().info().command().ifPresent(cmd -> candidates.add(Path.of(cmd)));
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            candidates.add(executable(Path.of(javaHome)));
        }
        boolean windows = isWindows();
        List<Path> searchRoots = new ArrayList<>(List.of(managedDir, Path.of("/usr/lib/jvm"), Path.of("/opt/java"),
                Path.of("/usr/local/java"), Path.of("/Library/Java/JavaVirtualMachines")));
        if (windows) {
            for (String base : List.of("C:\\Program Files\\Java", "C:\\Program Files\\Eclipse Adoptium",
                    "C:\\Program Files\\Zulu", "C:\\Program Files\\Microsoft")) {
                searchRoots.add(Path.of(base));
            }
        }
        for (Path root : searchRoots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
                for (Path dir : stream) {
                    Path home = Files.isDirectory(dir.resolve("Contents/Home")) ? dir.resolve("Contents/Home") : dir;
                    candidates.add(executable(home));
                }
            } catch (IOException ignored) {
                // unreadable folder
            }
        }
        for (String path : config.javaPaths) {
            candidates.add(Path.of(path));
        }

        List<Runtime> found = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Path candidate : candidates) {
            if (!Files.isRegularFile(candidate)) {
                continue;
            }
            try {
                Path real = candidate.toRealPath();
                if (!seen.add(real.toString())) {
                    continue;
                }
                probe(real).ifPresent(found::add);
            } catch (IOException ignored) {
                // broken symlink
            }
        }
        runtimes.clear();
        runtimes.addAll(found);
        LOG.info("Java-Laufzeiten gefunden: {}", found.stream().map(r -> r.feature() + " (" + r.path() + ")").toList());
    }

    private static Path executable(Path home) {
        return home.resolve("bin").resolve(isWindows() ? "java.exe" : "java");
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private Optional<Runtime> probe(Path java) {
        try {
            Process process = new ProcessBuilder(java.toString(), "-XshowSettings:properties", "-version")
                    .redirectErrorStream(true)
                    .start();
            String output;
            try (InputStream in = process.getInputStream()) {
                output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return Optional.empty();
            }
            String spec = property(output, "java.specification.version");
            String version = property(output, "java.version");
            String vendor = property(output, "java.vendor");
            if (spec == null) {
                return Optional.empty();
            }
            int feature = spec.startsWith("1.") ? Integer.parseInt(spec.substring(2)) : Integer.parseInt(spec);
            boolean managed = java.startsWith(managedDir.toAbsolutePath());
            String id = "java" + feature + "-" + Ids.sha256Hex(java.toString()).substring(0, 6);
            return Optional.of(new Runtime(id, java.toString(), feature, version == null ? spec : version,
                    vendor == null ? "?" : vendor, managed));
        } catch (IOException | NumberFormatException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    private static String property(String output, String key) {
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith(key + " =")) {
                return trimmed.substring(key.length() + 2).trim();
            }
        }
        return null;
    }

    public Optional<Runtime> find(String id) {
        return runtimes.stream().filter(r -> r.id().equals(id)).findFirst();
    }

    /**
     * Picks a runtime: the configured one if it exists, otherwise the smallest Java version that
     * is at least {@code minFeature}.
     */
    public Runtime select(String preferred, Integer minFeature) throws IOException {
        if (preferred != null && !preferred.isBlank() && !preferred.equals("auto")) {
            Optional<Runtime> runtime = find(preferred);
            if (runtime.isPresent()) {
                return runtime.get();
            }
        }
        int min = minFeature == null ? 17 : minFeature;
        return runtimes.stream()
                .filter(r -> r.feature() >= min)
                .min(Comparator.comparingInt(Runtime::feature))
                .orElseThrow(() -> new NoSuitableJavaException(min));
    }

    public synchronized Runtime addPath(String path) throws IOException {
        Path java = Path.of(path.trim());
        if (Files.isDirectory(java)) {
            java = executable(java);
        }
        if (!Files.isRegularFile(java)) {
            throw new IllegalArgumentException("Keine Java-Datei gefunden unter " + java);
        }
        Runtime runtime = probe(java.toRealPath()).orElseThrow(() -> new IllegalArgumentException("Das ist keine funktionierende Java-Installation"));
        if (!config.javaPaths.contains(runtime.path())) {
            config.javaPaths.add(runtime.path());
            config.save(configFile);
        }
        detect();
        return runtime;
    }

    public synchronized void remove(String id) throws IOException {
        Runtime runtime = find(id).orElseThrow(() -> new IllegalArgumentException("Java-Laufzeit nicht gefunden"));
        if (runtime.managed()) {
            Path home = Path.of(runtime.path()).getParent().getParent();
            if (home.startsWith(managedDir.toAbsolutePath())) {
                SafeFs.deleteRecursively(home);
            }
        } else {
            config.javaPaths.remove(runtime.path());
            config.save(configFile);
        }
        detect();
    }

    /** Downloads the newest Eclipse Temurin JRE of {@code feature} from the Adoptium API. */
    public synchronized Runtime download(int feature, JobManager.Reporter reporter) throws IOException {
        if (feature < 8 || feature > 99) {
            throw new IllegalArgumentException("Ungültige Java-Version");
        }
        Optional<Runtime> alreadyThere = runtimes.stream().filter(r -> r.managed() && r.feature() == feature).findFirst();
        if (alreadyThere.isPresent()) {
            // Another service downloaded it while we were waiting for the lock.
            return alreadyThere.get();
        }
        String os = isWindows() ? "windows" : System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac") ? "mac" : "linux";
        String arch = switch (System.getProperty("os.arch", "").toLowerCase(Locale.ROOT)) {
            case "aarch64", "arm64" -> "aarch64";
            default -> "x64";
        };
        reporter.progress(-1, "Suche Temurin " + feature + " für " + os + "/" + arch);
        JsonNode assets = Http.getJson("https://api.adoptium.net/v3/assets/latest/" + feature
                + "/hotspot?architecture=" + arch + "&image_type=jre&os=" + os + "&vendor=eclipse");
        if (!assets.isArray() || assets.isEmpty()) {
            // Some versions have no JRE build for every platform; fall back to the JDK.
            assets = Http.getJson("https://api.adoptium.net/v3/assets/latest/" + feature
                    + "/hotspot?architecture=" + arch + "&image_type=jdk&os=" + os + "&vendor=eclipse");
        }
        if (!assets.isArray() || assets.isEmpty()) {
            throw new IOException("Adoptium bietet Java " + feature + " für dieses System nicht an");
        }
        JsonNode pkg = assets.get(0).path("binary").path("package");
        String link = pkg.path("link").asText();
        String fileName = pkg.path("name").asText("java.tar.gz");
        String release = assets.get(0).path("release_name").asText("java-" + feature).replaceAll("[^A-Za-z0-9._+\\-]", "_");
        Path archive = managedDir.resolve(".downloads").resolve(fileName);
        reporter.log("Lade " + fileName);
        Http.download(link, archive, "SHA-256", pkg.path("checksum").asText(null),
                (done, total) -> reporter.progress(total > 0 ? (double) done / total * 0.9 : -1,
                        "Download " + (done / 1_048_576) + " MB"));
        Path target = managedDir.resolve("temurin-" + release);
        SafeFs.deleteRecursively(target);
        reporter.progress(0.92, "Entpacke");
        Archives.extract(archive, target, true);
        Files.deleteIfExists(archive);
        Path home = Files.isDirectory(target.resolve("Contents/Home")) ? target.resolve("Contents/Home") : target;
        Path java = executable(home);
        if (!Files.isRegularFile(java)) {
            throw new IOException("Entpacktes Archiv enthält kein bin/java");
        }
        java.toFile().setExecutable(true);
        detect();
        Runtime runtime = runtimes.stream().filter(r -> r.path().startsWith(target.toAbsolutePath().toString()))
                .findFirst().orElseThrow(() -> new IOException("Java " + feature + " wurde entpackt, startet aber nicht"));
        reporter.log("Java " + runtime.version() + " ist bereit");
        return runtime;
    }

    public static final class NoSuitableJavaException extends IOException {
        private final int required;

        public NoSuitableJavaException(int required) {
            super("Keine passende Java-Version installiert (mindestens Java " + required
                    + "). Unter Software → Java kann sie mit einem Klick heruntergeladen werden.");
            this.required = required;
        }

        public int required() {
            return required;
        }
    }
}
