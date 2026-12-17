package de.jadenk.nexonet.node.util;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * File operations confined to a root directory. Every user-supplied path goes through
 * {@link #resolve(String)}, which rejects traversal ({@code ..}), absolute paths and
 * symlinks that point outside of the root.
 */
public final class SafeFs {

    public static final long MAX_TEXT_SIZE = 4L * 1024 * 1024;

    private final Path root;

    public SafeFs(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    public Path resolve(String relative) throws IOException {
        String clean = relative == null ? "" : relative.replace('\\', '/').trim();
        while (clean.startsWith("/")) {
            clean = clean.substring(1);
        }
        if (clean.contains("\0")) {
            throw new IOException("Ungültiger Pfad");
        }
        Path resolved = root.resolve(clean).normalize();
        if (!resolved.startsWith(root)) {
            throw new IOException("Pfad liegt außerhalb des erlaubten Ordners");
        }
        // Follow existing symlinks and make sure the real location is still inside the root.
        Path existing = resolved;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        if (existing != null && Files.exists(root)) {
            Path realRoot = root.toRealPath();
            Path real = existing.toRealPath();
            if (!real.startsWith(realRoot)) {
                throw new IOException("Symlink zeigt außerhalb des erlaubten Ordners");
            }
        }
        return resolved;
    }

    public String relativize(Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }

    public List<FileEntry> list(String relative) throws IOException {
        Path dir = resolve(relative);
        if (!Files.isDirectory(dir)) {
            throw new NoSuchFileException(relative);
        }
        List<FileEntry> entries = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                BasicFileAttributes attrs = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                entries.add(new FileEntry(
                        child.getFileName().toString(),
                        relativize(child),
                        attrs.isDirectory(),
                        attrs.isDirectory() ? 0 : attrs.size(),
                        attrs.lastModifiedTime().toMillis()));
            }
        }
        entries.sort(Comparator.comparing(FileEntry::directory).reversed()
                .thenComparing(e -> e.name().toLowerCase()));
        return entries;
    }

    public byte[] read(String relative, long maxBytes) throws IOException {
        Path file = resolve(relative);
        if (!Files.isRegularFile(file)) {
            throw new NoSuchFileException(relative);
        }
        if (Files.size(file) > maxBytes) {
            throw new IOException("Datei ist zu groß (" + Bytes.human(Files.size(file)) + ")");
        }
        return Files.readAllBytes(file);
    }

    public InputStream open(String relative) throws IOException {
        Path file = resolve(relative);
        if (!Files.isRegularFile(file)) {
            throw new NoSuchFileException(relative);
        }
        return Files.newInputStream(file);
    }

    public void write(String relative, byte[] data) throws IOException {
        Path file = resolve(relative);
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling("." + file.getFileName() + ".tmp");
        Files.write(tmp, data);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public long writeStream(String relative, InputStream in, long maxBytes) throws IOException {
        Path file = resolve(relative);
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling("." + file.getFileName() + ".upload");
        long written = 0;
        try (OutputStream out = Files.newOutputStream(tmp)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                written += read;
                if (written > maxBytes) {
                    throw new IOException("Upload überschreitet " + Bytes.human(maxBytes));
                }
                out.write(buffer, 0, read);
            }
        } catch (IOException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        return written;
    }

    public void mkdir(String relative) throws IOException {
        Files.createDirectories(resolve(relative));
    }

    public void delete(String relative) throws IOException {
        Path target = resolve(relative);
        if (target.equals(root)) {
            throw new IOException("Der Wurzelordner kann nicht gelöscht werden");
        }
        deleteRecursively(target);
    }

    public void rename(String from, String to) throws IOException {
        Path source = resolve(from);
        Path target = resolve(to);
        if (source.equals(root) || target.equals(root)) {
            throw new IOException("Der Wurzelordner kann nicht verschoben werden");
        }
        if (Files.exists(target)) {
            throw new FileAlreadyExistsException(to);
        }
        Files.createDirectories(target.getParent());
        Files.move(source, target);
    }

    public void zip(String relative, OutputStream out) throws IOException {
        Path base = resolve(relative);
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            if (Files.isRegularFile(base)) {
                zip.putNextEntry(new ZipEntry(base.getFileName().toString()));
                Files.copy(base, zip);
                zip.closeEntry();
                return;
            }
            Files.walkFileTree(base, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (!dir.equals(base)) {
                        zip.putNextEntry(new ZipEntry(base.relativize(dir).toString().replace('\\', '/') + "/"));
                        zip.closeEntry();
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (attrs.isRegularFile()) {
                        zip.putNextEntry(new ZipEntry(base.relativize(file).toString().replace('\\', '/')));
                        Files.copy(file, zip);
                        zip.closeEntry();
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }
    }

    /** Extracts a zip archive into {@code relative}, rejecting entries that escape the target. */
    public int unzip(String relative, InputStream in, long maxTotalBytes) throws IOException {
        Path target = resolve(relative);
        Files.createDirectories(target);
        return extractZip(in, target, maxTotalBytes);
    }

    public static int extractZip(InputStream in, Path target, long maxTotalBytes) throws IOException {
        return extractZip(in, target, maxTotalBytes, ALWAYS);
    }

    public static int extractZip(InputStream in, Path target, long maxTotalBytes, Overwrite overwrite) throws IOException {
        Path base = target.toAbsolutePath().normalize();
        int count = 0;
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry entry;
            byte[] buffer = new byte[64 * 1024];
            while ((entry = zip.getNextEntry()) != null) {
                Path out = base.resolve(entry.getName()).normalize();
                if (!out.startsWith(base)) {
                    throw new IOException("Ungültiger Eintrag im Archiv: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                    continue;
                }
                if (Files.exists(out) && !overwrite.allowed(base.relativize(out).toString().replace('\\', '/'))) {
                    continue;
                }
                Files.createDirectories(out.getParent());
                try (OutputStream os = Files.newOutputStream(out)) {
                    int read;
                    while ((read = zip.read(buffer)) != -1) {
                        total += read;
                        if (total > maxTotalBytes) {
                            throw new IOException("Archiv ist entpackt zu groß");
                        }
                        os.write(buffer, 0, read);
                    }
                }
                count++;
            }
        }
        return count;
    }

    public static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (Files.isSymbolicLink(path) || !Files.isDirectory(path)) {
            Files.delete(path);
            return;
        }
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Decides whether a file that already exists in the target may be replaced (path relative, with '/'). */
    @FunctionalInterface
    public interface Overwrite {
        boolean allowed(String relativePath);
    }

    public static final Overwrite ALWAYS = path -> true;

    /**
     * For static servers after their first start: keep everything the server already has
     * (worlds, edited configs, server.properties), but let plugin jars from templates update.
     */
    public static final Overwrite ONLY_PLUGIN_JARS = SafeFs::pluginJar;

    public static boolean pluginJar(String relativePath) {
        String path = relativePath.replace('\\', '/');
        return path.startsWith("plugins/") && path.indexOf('/', "plugins/".length()) < 0
                && path.toLowerCase(java.util.Locale.ROOT).endsWith(".jar");
    }

    public static void copyRecursively(Path source, Path target) throws IOException {
        copyRecursively(source, target, ALWAYS);
    }

    public static void copyRecursively(Path source, Path target, Overwrite overwrite) throws IOException {
        if (!Files.exists(source)) {
            return;
        }
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(target.resolve(source.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (attrs.isRegularFile()) {
                    String relative = source.relativize(file).toString().replace('\\', '/');
                    Path out = target.resolve(relative);
                    if (Files.exists(out) && !overwrite.allowed(relative)) {
                        return FileVisitResult.CONTINUE;
                    }
                    Files.copy(file, out, StandardCopyOption.REPLACE_EXISTING);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public static long sizeOf(Path path) {
        if (!Files.exists(path)) {
            return 0;
        }
        try (var stream = Files.walk(path)) {
            return stream.filter(Files::isRegularFile).mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
    }

    public record FileEntry(String name, String path, boolean directory, long size, long modified) {
    }
}
