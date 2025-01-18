package de.jadenk.nexonet.node.software;

import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.util.Bytes;
import de.jadenk.nexonet.node.util.Http;
import de.jadenk.nexonet.node.util.Ids;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.util.SafeFs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Local cache of server jars: {@code software/<type>/<version>/<build>/<file>.jar} with a
 * {@code meta.json} next to it. Downloads are verified against the checksum the API publishes.
 */
public final class SoftwareRepository {

    private static final Logger LOG = LoggerFactory.getLogger(SoftwareRepository.class);
    private static final Duration VERSION_TTL = Duration.ofMinutes(10);
    private static final Duration LATEST_TTL = Duration.ofMinutes(30);

    public record Cached(SoftwareType type, String version, String build, String fileName, long size,
                         String sha256, Integer javaMin, long downloadedAt) {
    }

    public record Resolved(Path jar, String build, Integer javaMin) {
    }

    private record Timed<T>(T value, long at) {
        boolean fresh(Duration ttl) {
            return System.currentTimeMillis() - at < ttl.toMillis();
        }
    }

    private final Path root;
    private final JavaRuntimes java;
    private final Map<SoftwareType, SoftwareProvider> providers = new EnumMap<>(SoftwareType.class);
    private final Map<String, Timed<List<SoftwareProvider.VersionInfo>>> versionCache = new ConcurrentHashMap<>();
    private final Map<String, Timed<List<SoftwareProvider.BuildInfo>>> buildCache = new ConcurrentHashMap<>();
    private final Map<String, Timed<SoftwareProvider.Download>> latestCache = new ConcurrentHashMap<>();
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    public SoftwareRepository(Path root, JavaRuntimes java) throws IOException {
        this.root = root;
        this.java = java;
        Files.createDirectories(root);
        Files.createDirectories(customDir());
        register(new Providers.Fill(SoftwareType.PAPER, "paper"));
        register(new Providers.Fill(SoftwareType.FOLIA, "folia"));
        register(new Providers.Fill(SoftwareType.VELOCITY, "velocity"));
        register(new Providers.Purpur());
        register(new Providers.BungeeCord());
        register(new Providers.Fabric());
        register(new Providers.Spigot());
    }

    private void register(SoftwareProvider provider) {
        providers.put(provider.type(), provider);
    }

    public Path root() {
        return root;
    }

    public Path customDir() {
        return root.resolve("custom");
    }

    public SoftwareProvider provider(SoftwareType type) {
        SoftwareProvider provider = providers.get(type);
        if (provider == null) {
            throw new IllegalArgumentException(type.displayName() + " wird nicht automatisch heruntergeladen");
        }
        return provider;
    }

    public List<SoftwareProvider.VersionInfo> versions(SoftwareType type) throws IOException {
        if (type == SoftwareType.CUSTOM) {
            return customJars().stream().map(name -> new SoftwareProvider.VersionInfo(name, true, null)).toList();
        }
        String key = type.name();
        Timed<List<SoftwareProvider.VersionInfo>> cached = versionCache.get(key);
        if (cached != null && cached.fresh(VERSION_TTL)) {
            return cached.value();
        }
        List<SoftwareProvider.VersionInfo> versions = provider(type).versions();
        versionCache.put(key, new Timed<>(versions, System.currentTimeMillis()));
        return versions;
    }

    public List<SoftwareProvider.BuildInfo> builds(SoftwareType type, String version) throws IOException {
        if (type == SoftwareType.CUSTOM) {
            return List.of(new SoftwareProvider.BuildInfo("-", 0, "STABLE"));
        }
        String key = type + ":" + version;
        Timed<List<SoftwareProvider.BuildInfo>> cached = buildCache.get(key);
        if (cached != null && cached.fresh(Duration.ofMinutes(5))) {
            return cached.value();
        }
        List<SoftwareProvider.BuildInfo> builds = provider(type).builds(version);
        buildCache.put(key, new Timed<>(builds, System.currentTimeMillis()));
        return builds;
    }

    private static void validatePart(String value, String what) {
        if (value == null || !value.matches("[A-Za-z0-9._+\\-]{1,64}")) {
            throw new IllegalArgumentException("Ungültige " + what + ": " + value);
        }
    }

    /** Makes sure the jar exists locally and returns its path. Downloads (or builds) it if needed. */
    public Resolved ensure(SoftwareType type, String version, String build, String customJar,
                           JobManager.Reporter reporter) throws IOException {
        if (type == SoftwareType.CUSTOM) {
            validatePart(customJar, "Datei");
            Path jar = customDir().resolve(customJar);
            if (!Files.isRegularFile(jar)) {
                throw new IOException("Eigene Jar nicht gefunden: " + customJar);
            }
            return new Resolved(jar, "-", null);
        }
        validatePart(version, "Version");
        String requested = build == null || build.isBlank() ? "latest" : build;
        validatePart(requested, "Build");

        if (type == SoftwareType.SPIGOT) {
            return buildSpigot(version, reporter);
        }

        SoftwareProvider.Download download;
        try {
            download = resolveDownload(type, version, requested);
        } catch (IOException e) {
            if (requested.equals("latest")) {
                Optional<Cached> newest = cached().stream()
                        .filter(c -> c.type() == type && c.version().equals(version))
                        .max(Comparator.comparingLong(Cached::downloadedAt));
                if (newest.isPresent()) {
                    reporter.log("Download-API nicht erreichbar, nutze vorhandenen Build " + newest.get().build());
                    Cached c = newest.get();
                    return new Resolved(jarPath(type, version, c.build(), c.fileName()), c.build(), c.javaMin());
                }
            }
            throw e;
        }
        validatePart(download.build(), "Build");
        String fileName = download.fileName().replaceAll("[^A-Za-z0-9._+\\-]", "_");
        Path jar = jarPath(type, version, download.build(), fileName);
        Object lock = locks.computeIfAbsent(jar.toString(), k -> new Object());
        synchronized (lock) {
            if (!Files.isRegularFile(jar)) {
                reporter.log("Lade " + type.displayName() + " " + version + " (Build " + download.build() + ")");
                long[] last = {0};
                Http.download(download.url(), jar, download.hashAlgorithm(), download.hash(), (done, total) -> {
                    if (done - last[0] > 4 * 1_048_576 || done == total) {
                        last[0] = done;
                        reporter.progress(total > 0 ? (double) done / total : -1,
                                Bytes.human(done) + (total > 0 ? " / " + Bytes.human(total) : ""));
                    }
                });
                writeMeta(jar, new Cached(type, version, download.build(), fileName, Files.size(jar),
                        Ids.sha256Hex(Files.readAllBytes(jar)), download.javaMin(), System.currentTimeMillis()));
                reporter.log("Gespeichert: " + root.relativize(jar));
            }
        }
        return new Resolved(jar, download.build(), download.javaMin());
    }

    private SoftwareProvider.Download resolveDownload(SoftwareType type, String version, String build) throws IOException {
        if (!build.equals("latest")) {
            Optional<Cached> existing = find(type, version, build);
            if (existing.isPresent()) {
                Cached c = existing.get();
                return new SoftwareProvider.Download(null, c.fileName(), null, null, c.build(), c.javaMin());
            }
            return provider(type).resolve(version, build);
        }
        String key = type + ":" + version;
        Timed<SoftwareProvider.Download> cached = latestCache.get(key);
        if (cached != null && cached.fresh(LATEST_TTL)) {
            return cached.value();
        }
        SoftwareProvider.Download download = provider(type).resolve(version, build);
        latestCache.put(key, new Timed<>(download, System.currentTimeMillis()));
        return download;
    }

    private Path jarPath(SoftwareType type, String version, String build, String fileName) {
        return root.resolve(type.folder()).resolve(version).resolve(build).resolve(fileName);
    }

    private static void writeMeta(Path jar, Cached meta) throws IOException {
        Files.writeString(jar.resolveSibling("meta.json"), Json.pretty(meta));
    }

    public Optional<Cached> find(SoftwareType type, String version, String build) {
        Path dir = root.resolve(type.folder()).resolve(version).resolve(build);
        Path meta = dir.resolve("meta.json");
        if (!Files.isRegularFile(meta)) {
            return Optional.empty();
        }
        try {
            Cached cached = Json.read(Files.readString(meta), Cached.class);
            return Files.isRegularFile(dir.resolve(cached.fileName())) ? Optional.of(cached) : Optional.empty();
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    public Path jarOf(Cached cached) {
        return jarPath(cached.type(), cached.version(), cached.build(), cached.fileName());
    }

    public List<Cached> cached() {
        List<Cached> result = new ArrayList<>();
        for (SoftwareType type : SoftwareType.values()) {
            Path typeDir = root.resolve(type.folder());
            if (type == SoftwareType.CUSTOM || !Files.isDirectory(typeDir)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(typeDir, 3)) {
                walk.filter(p -> p.getFileName().toString().equals("meta.json")).forEach(meta -> {
                    try {
                        result.add(Json.read(Files.readString(meta), Cached.class));
                    } catch (IOException | RuntimeException ignored) {
                        // corrupt meta file
                    }
                });
            } catch (IOException ignored) {
                // skip
            }
        }
        result.sort(Comparator.comparing((Cached c) -> c.type().name()).thenComparing(Cached::downloadedAt, Comparator.reverseOrder()));
        return result;
    }

    public void delete(SoftwareType type, String version, String build) throws IOException {
        validatePart(version, "Version");
        validatePart(build, "Build");
        SafeFs.deleteRecursively(root.resolve(type.folder()).resolve(version).resolve(build));
    }

    /* ---------------------------------------------------------------- custom jars */

    public List<String> customJars() throws IOException {
        List<String> names = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(customDir(), "*.jar")) {
            for (Path path : stream) {
                names.add(path.getFileName().toString());
            }
        }
        names.sort(String::compareToIgnoreCase);
        return names;
    }

    public String saveCustom(String fileName, InputStream in) throws IOException {
        String clean = fileName == null ? "" : Path.of(fileName).getFileName().toString().replaceAll("[^A-Za-z0-9._+\\-]", "_");
        if (!clean.endsWith(".jar") || clean.length() > 64) {
            throw new IllegalArgumentException("Bitte eine .jar-Datei hochladen (max. 64 Zeichen im Namen)");
        }
        new SafeFs(customDir()).writeStream(clean, in, 512L * 1024 * 1024);
        return clean;
    }

    public void deleteCustom(String fileName) throws IOException {
        validatePart(fileName, "Datei");
        Files.deleteIfExists(customDir().resolve(fileName));
    }

    /* ---------------------------------------------------------------- Spigot via BuildTools */

    private Resolved buildSpigot(String version, JobManager.Reporter reporter) throws IOException {
        String fileName = "spigot-" + version + ".jar";
        Path jar = jarPath(SoftwareType.SPIGOT, version, "buildtools", fileName);
        Integer javaMin = SoftwareProvider.javaFor(version);
        Object lock = locks.computeIfAbsent(jar.toString(), k -> new Object());
        synchronized (lock) {
            if (Files.isRegularFile(jar)) {
                return new Resolved(jar, "buildtools", javaMin);
            }
            Path toolsDir = root.resolve("buildtools");
            Path buildTools = toolsDir.resolve("BuildTools.jar");
            if (!Files.isRegularFile(buildTools)
                    || System.currentTimeMillis() - Files.getLastModifiedTime(buildTools).toMillis() > Duration.ofDays(7).toMillis()) {
                reporter.log("Lade BuildTools von SpigotMC");
                Http.download(Providers.Spigot.BUILD_TOOLS_URL, buildTools, null, null, null);
            }
            JavaRuntimes.Runtime runtime = java.select("auto", javaMin);
            Path work = toolsDir.resolve("work");
            Files.createDirectories(work);
            Path out = jar.getParent();
            Files.createDirectories(out);
            reporter.log("Baue Spigot " + version + " mit Java " + runtime.feature() + " – das dauert einige Minuten");
            reporter.progress(-1, "BuildTools läuft");
            Process process = new ProcessBuilder(runtime.path(), "-Xmx1536M", "-jar", buildTools.toString(),
                    "--rev", version, "--compile", "SPIGOT", "--output-dir", out.toString(), "--final-name", fileName)
                    .directory(work.toFile())
                    .redirectErrorStream(true)
                    .start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    reporter.log(line);
                }
            }
            try {
                if (!process.waitFor(60, TimeUnit.MINUTES) || process.exitValue() != 0) {
                    process.destroyForcibly();
                    throw new IOException("BuildTools ist fehlgeschlagen (Exit-Code " + process.exitValue() + "). Ist git installiert?");
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException("BuildTools abgebrochen", e);
            }
            if (!Files.isRegularFile(jar)) {
                throw new IOException("BuildTools hat keine " + fileName + " erzeugt");
            }
            writeMeta(jar, new Cached(SoftwareType.SPIGOT, version, "buildtools", fileName, Files.size(jar),
                    Ids.sha256Hex(Files.readAllBytes(jar)), javaMin, System.currentTimeMillis()));
            LOG.info("Spigot {} gebaut", version);
            return new Resolved(jar, "buildtools", javaMin);
        }
    }
}
