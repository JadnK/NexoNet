package de.jadenk.nexonet.node.template;

import de.jadenk.nexonet.node.util.SafeFs;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/**
 * Templates are plain folders on the head node. When a service starts, the templates of its
 * task are copied into the service folder in order, later ones overwriting earlier ones.
 */
public final class TemplateService {

    public record TemplateInfo(String name, long size, int files, int plugins, long modified) {
    }

    public static final String GLOBAL_SERVER = "global-server";
    public static final String GLOBAL_PROXY = "global-proxy";

    /** Sizes older than this are recounted in the background; the list shows the last count meanwhile. */
    static final long STATS_MAX_AGE_MS = 15_000;

    private record Counted(TemplateInfo info, long at) {
    }

    private final Path root;
    /** Counting files means walking whole templates (worlds included), so the result is kept. */
    private final Map<String, Counted> stats = new ConcurrentHashMap<>();
    private final Set<String> counting = ConcurrentHashMap.newKeySet();
    /** Bumped by {@link #changed}; a count that started before the bump is thrown away. */
    private final Map<String, Long> generation = new ConcurrentHashMap<>();
    private final ExecutorService counter = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "template-stats");
        t.setDaemon(true);
        return t;
    });

    public TemplateService(Path root) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        Files.createDirectories(this.root);
        // count once in the background, so the first visit of the templates page is fast too
        counter.execute(() -> {
            try {
                for (String name : names()) {
                    recount(name);
                }
            } catch (IOException ignored) {
                // counted on first use instead
            }
        });
    }

    public Path root() {
        return root;
    }

    public static void validateName(String name) {
        if (name == null || !name.matches("[A-Za-z0-9_\\-]{1,32}")) {
            throw new IllegalArgumentException("Template-Name: 1–32 Zeichen, nur Buchstaben, Zahlen, _ und -");
        }
    }

    public void ensureDefaults() throws IOException {
        for (String name : List.of(GLOBAL_SERVER, GLOBAL_PROXY)) {
            Path dir = root.resolve(name);
            if (!Files.exists(dir)) {
                Files.createDirectories(dir.resolve("plugins"));
                Files.writeString(dir.resolve("README.txt"), """
                        Dieses Template wird in jeden %s kopiert.
                        Lege hier Plugins und Konfigurationen ab, die überall gleich sein sollen.
                        Spätere Templates eines Tasks überschreiben Dateien aus diesem Template.
                        """.formatted(name.equals(GLOBAL_PROXY) ? "Proxy" : "Server"));
            }
        }
    }

    /** Template names only – cheap, for everything that does not show sizes. */
    public List<String> names() throws IOException {
        List<String> result = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root, Files::isDirectory)) {
            for (Path dir : stream) {
                // working folders of a restore (.nexonet-…) are no templates
                String name = dir.getFileName().toString();
                if (name.matches("[A-Za-z0-9_\\-]{1,32}")) {
                    result.add(name);
                }
            }
        }
        result.sort(Comparator.comparing(String::toLowerCase));
        return result;
    }

    /**
     * Templates with size, file count and plugins. Counts come from a cache: a template is counted once, after
     * that older counts are shown at once and recounted in the background.
     */
    public List<TemplateInfo> list() throws IOException {
        List<String> names = names();
        stats.keySet().retainAll(names);
        List<TemplateInfo> result = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (String name : names) {
            Counted counted = stats.get(name);
            if (counted == null) {
                result.add(recount(name));
                continue;
            }
            if (now - counted.at() > STATS_MAX_AGE_MS && counting.add(name)) {
                counter.execute(() -> {
                    try {
                        recount(name);
                    } catch (IOException ignored) {
                        // keep the old count
                    } finally {
                        counting.remove(name);
                    }
                });
            }
            result.add(counted.info());
        }
        return result;
    }

    /** Forgets the count of a template, e.g. after files were changed; the next list counts it again. */
    public void changed(String name) {
        generation.merge(name, 1L, Long::sum);
        stats.remove(name);
    }

    private TemplateInfo recount(String name) throws IOException {
        long before = generation.getOrDefault(name, 0L);
        TemplateInfo info = info(root.resolve(name));
        if (generation.getOrDefault(name, 0L) == before) {
            stats.put(name, new Counted(info, System.currentTimeMillis()));
        }
        return info;
    }

    private TemplateInfo info(Path dir) throws IOException {
        long[] size = {0};
        int[] files = {0};
        long[] modified = {Files.getLastModifiedTime(dir).toMillis()};
        // one pass, attributes read once per file (Files.walk + size + time would stat every file three times)
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    files[0]++;
                    size[0] += attrs.size();
                    modified[0] = Math.max(modified[0], attrs.lastModifiedTime().toMillis());
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        int plugins = 0;
        Path pluginDir = dir.resolve("plugins");
        if (Files.isDirectory(pluginDir)) {
            try (Stream<Path> list = Files.list(pluginDir)) {
                plugins = (int) list.filter(p -> p.getFileName().toString().endsWith(".jar")).count();
            }
        }
        return new TemplateInfo(dir.getFileName().toString(), size[0], files[0], plugins, modified[0]);
    }

    public boolean exists(String name) {
        try {
            validateName(name);
        } catch (IllegalArgumentException e) {
            return false;
        }
        return Files.isDirectory(root.resolve(name));
    }

    public void create(String name) throws IOException {
        validateName(name);
        Path dir = root.resolve(name);
        if (Files.exists(dir)) {
            throw new IllegalArgumentException("Template existiert bereits");
        }
        Files.createDirectories(dir.resolve("plugins"));
        changed(name);
    }

    public void createIfMissing(String name) throws IOException {
        validateName(name);
        Path dir = root.resolve(name);
        if (!Files.exists(dir)) {
            Files.createDirectories(dir.resolve("plugins"));
        }
    }

    public void delete(String name) throws IOException {
        validateName(name);
        SafeFs.deleteRecursively(root.resolve(name));
        changed(name);
    }

    public SafeFs fs(String name) {
        validateName(name);
        Path dir = root.resolve(name);
        requireNotRestoring(dir);
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("Template nicht gefunden: " + name);
        }
        return new SafeFs(dir);
    }

    /** A template whose restore was not finished must not reach a server half old, half new. */
    private static void requireNotRestoring(Path dir) {
        try {
            de.jadenk.nexonet.node.backup.DirectorySwap.requireNoPending(dir);
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage());
        }
    }

    public void copyInto(String name, Path target) throws IOException {
        copyInto(name, target, SafeFs.ALWAYS);
    }

    public void copyInto(String name, Path target, SafeFs.Overwrite overwrite) throws IOException {
        validateName(name);
        de.jadenk.nexonet.node.backup.DirectorySwap.requireNoPending(root.resolve(name));
        SafeFs.copyRecursively(root.resolve(name), target, overwrite);
    }

    public void zip(String name, OutputStream out) throws IOException {
        fs(name).zip("", out);
    }
}
