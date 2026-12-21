package de.jadenk.nexonet.node.backup;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Storage for complete, independently verified server archives. */
public final class BackupStore {
    private final Path root;

    public BackupStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /**
     * The caller must ensure the source is quiescent for the entire operation.
     * Existing backups are pruned only after the new archive has been verified and published.
     */
    public synchronized Path create(String service, Path source, int retain) throws IOException {
        if (service == null || !service.matches("[A-Za-z0-9_-]{1,100}") || retain < 1) {
            throw new IllegalArgumentException("Ungültiger Service-Name oder Aufbewahrungswert");
        }
        Path base = source.toAbsolutePath().normalize();
        if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS) || root.startsWith(base) || base.startsWith(root)) {
            throw new IOException("Ungültiger Sicherungsordner");
        }
        Files.createDirectories(root);
        Path directory = root.resolve(service);
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Backup-Ziel ist kein Verzeichnis");
        }
        Files.createDirectories(directory);
        long sequence = System.currentTimeMillis();
        try (var files = Files.list(directory)) {
            long last = files.map(path -> path.getFileName().toString())
                    .filter(name -> name.matches("\\d{19}-[0-9a-f-]{36}\\.zip"))
                    .mapToLong(name -> Long.parseLong(name.substring(0, 19))).max().orElse(0);
            sequence = Math.max(sequence, Math.addExact(last, 1));
        }
        String id = String.format(java.util.Locale.ROOT, "%019d", sequence) + "-" + UUID.randomUUID();
        Path temp = Files.createTempFile(directory, ".backup-", ".part");
        Path archive = directory.resolve(id + ".zip");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temp))) {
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
                        if (!attrs.isRegularFile()) {
                            throw new IOException("Nicht unterstützter Dateityp: " + file);
                        }
                        zip.putNextEntry(new ZipEntry(base.relativize(file).toString().replace('\\', '/')));
                        Files.copy(file, zip);
                        zip.closeEntry();
                        return FileVisitResult.CONTINUE;
                    }
                });
            }
            verify(temp);
            Files.move(temp, archive, StandardCopyOption.ATOMIC_MOVE);
            prune(directory, retain);
            return archive;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void verify(Path archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            var entries = zip.entries();
            byte[] buffer = new byte[64 * 1024];
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                long size = 0;
                try (InputStream in = zip.getInputStream(entry)) {
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        crc.update(buffer, 0, count);
                        size += count;
                    }
                }
                if (size != entry.getSize() || crc.getValue() != entry.getCrc()) {
                    throw new IOException("Backup-Prüfung fehlgeschlagen: " + entry.getName());
                }
            }
        }
    }

    private static void prune(Path directory, int retain) throws IOException {
        List<Path> archives;
        try (var files = Files.list(directory)) {
            archives = files.filter(path -> path.getFileName().toString().matches("\\d{19}-[0-9a-f-]{36}\\.zip"))
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing((Path path) -> path.getFileName().toString()).reversed())
                    .toList();
        }
        for (int i = retain; i < archives.size(); i++) {
            Files.delete(archives.get(i));
        }
    }
}
