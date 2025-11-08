package de.jadenk.nexonet.node.marketplace;

import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.util.Bytes;
import de.jadenk.nexonet.node.util.Http;
import de.jadenk.nexonet.node.util.Ids;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Searches plugin repositories and downloads plugin jars into templates or services. */
public final class MarketplaceService {

    @FunctionalInterface
    public interface PluginTarget {
        void write(String fileName, byte[] jar) throws IOException;
    }

    private record CachedSearch(PluginSource.SearchResult result, long at) {
    }

    private final Map<String, PluginSource> sources = new LinkedHashMap<>();
    private final Path tempDir;
    private final Map<String, CachedSearch> searchCache = new ConcurrentHashMap<>();

    public MarketplaceService(Path tempDir) throws IOException {
        this.tempDir = tempDir;
        Files.createDirectories(tempDir);
        for (PluginSource source : List.of(new Sources.Modrinth(), new Sources.Hangar(), new Sources.Spiget())) {
            sources.put(source.id(), source);
        }
    }

    public List<Map<String, String>> sources() {
        return sources.values().stream().map(s -> Map.of("id", s.id(), "name", s.displayName())).toList();
    }

    public PluginSource source(String id) {
        PluginSource source = sources.get(id);
        if (source == null) {
            throw new IllegalArgumentException("Unbekannte Quelle: " + id);
        }
        return source;
    }

    private static String platform(String platform) {
        return switch (platform == null ? "" : platform) {
            case "velocity", "bungeecord", "fabric" -> platform;
            default -> "paper";
        };
    }

    public PluginSource.SearchResult search(String source, String query, String platform, int page) throws IOException {
        String cleanQuery = query == null ? "" : query.trim();
        if (cleanQuery.length() > 80) {
            throw new IllegalArgumentException("Suchbegriff ist zu lang");
        }
        String key = source + "|" + cleanQuery.toLowerCase() + "|" + platform(platform) + "|" + page;
        CachedSearch cached = searchCache.get(key);
        if (cached != null && System.currentTimeMillis() - cached.at() < Duration.ofMinutes(5).toMillis()) {
            return cached.result();
        }
        PluginSource.SearchResult result = source(source).search(cleanQuery, platform(platform), Math.max(0, Math.min(page, 50)));
        if (searchCache.size() > 500) {
            searchCache.clear();
        }
        searchCache.put(key, new CachedSearch(result, System.currentTimeMillis()));
        return result;
    }

    public List<PluginSource.ProjectVersion> versions(String source, String projectId, String platform) throws IOException {
        return source(source).versions(projectId, platform(platform));
    }

    /** Downloads the chosen version, verifies it and hands it to {@code target}. Runs inside a job. */
    public String install(String source, String projectId, String versionId, String platform, PluginTarget target,
                          JobManager.Reporter reporter) throws IOException {
        reporter.progress(-1, "Suche Version");
        Optional<PluginSource.ProjectVersion> match = versions(source, projectId, platform).stream()
                .filter(v -> versionId == null || versionId.isBlank() || v.id().equals(versionId))
                .findFirst();
        PluginSource.ProjectVersion version = match.orElseThrow(() -> new IOException("Version nicht gefunden"));
        String fileName = Path.of(version.fileName()).getFileName().toString().replaceAll("[^A-Za-z0-9._+\\-]", "_");
        if (!fileName.toLowerCase().endsWith(".jar")) {
            fileName = fileName + ".jar";
        }
        Path tmp = tempDir.resolve(Ids.token(9) + ".jar");
        try {
            reporter.log("Lade " + fileName + " von " + source(source).displayName());
            Http.download(version.downloadUrl(), tmp, version.hashAlgorithm(), version.hash(),
                    (done, total) -> reporter.progress(total > 0 ? (double) done / total : -1, Bytes.human(done)));
            byte[] data = Files.readAllBytes(tmp);
            if (data.length < 4 || data[0] != 'P' || data[1] != 'K') {
                throw new IOException("Der Download ist keine Jar-Datei (vermutlich eine Webseite). Bitte manuell von "
                        + version.downloadUrl() + " herunterladen und hochladen.");
            }
            if (version.hash() == null) {
                reporter.log("Hinweis: Diese Quelle liefert keine Prüfsumme – SHA-256: " + Ids.sha256Hex(data));
            }
            target.write(fileName, data);
            reporter.log("Installiert: plugins/" + fileName + " (" + Bytes.human(data.length) + ")");
            return fileName;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Copies a stream into memory with a size limit (for uploads to remote services). */
    public static byte[] readLimited(InputStream in, long max) throws IOException {
        byte[] data = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, max + 1));
        if (data.length > max) {
            throw new IOException("Datei ist größer als " + Bytes.human(max));
        }
        return data;
    }
}
