package de.jadenk.nexonet.node.template;

import de.jadenk.nexonet.node.util.SafeFs;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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

    private final Path root;

    public TemplateService(Path root) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        Files.createDirectories(this.root);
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

    public List<TemplateInfo> list() throws IOException {
        List<TemplateInfo> result = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root, Files::isDirectory)) {
            for (Path dir : stream) {
                // working folders of a restore (.nexonet-…) are no templates
                if (dir.getFileName().toString().matches("[A-Za-z0-9_\\-]{1,32}")) {
                    result.add(info(dir));
                }
            }
        }
        result.sort(Comparator.comparing(t -> t.name().toLowerCase()));
        return result;
    }

    private TemplateInfo info(Path dir) throws IOException {
        long size = 0;
        int files = 0;
        long modified = Files.getLastModifiedTime(dir).toMillis();
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (Files.isRegularFile(p)) {
                    files++;
                    size += Files.size(p);
                    modified = Math.max(modified, Files.getLastModifiedTime(p).toMillis());
                }
            }
        }
        int plugins = 0;
        Path pluginDir = dir.resolve("plugins");
        if (Files.isDirectory(pluginDir)) {
            try (Stream<Path> list = Files.list(pluginDir)) {
                plugins = (int) list.filter(p -> p.getFileName().toString().endsWith(".jar")).count();
            }
        }
        return new TemplateInfo(dir.getFileName().toString(), size, files, plugins, modified);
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
