package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.util.SafeFs;
import de.jadenk.nexonet.node.cluster.NodeHandle;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Storage for complete, independently verified server archives. */
public final class BackupStore {
    private static final String ARCHIVE_PATTERN = "\\d{19}-[0-9a-f-]{36}\\.zip";
    private final Path root;

    public record Entry(String service, String file, long createdAt, long size) {}

    public BackupStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /**
     * The caller must ensure the source is quiescent for the entire operation.
     * Existing backups are pruned only after the new archive has been verified and published.
     */
    public synchronized Path create(String service, Path source, int retain) throws IOException {
        Path base = source.toAbsolutePath().normalize();
        if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS) || root.startsWith(base) || base.startsWith(root)) {
            throw new IOException("Ungültiger Sicherungsordner");
        }
        return createArchive(service, retain, zip -> Files.walkFileTree(base, new SimpleFileVisitor<>() {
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
                if (!attrs.isRegularFile()) throw new IOException("Nicht unterstützter Dateityp: " + file);
                zip.putNextEntry(new ZipEntry(base.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, zip);
                zip.closeEntry();
                return FileVisitResult.CONTINUE;
            }
        }));
    }

    public synchronized Path createRemote(String service, NodeHandle node, int retain) throws IOException {
        return createArchive(service, retain, zip -> writeRemote(zip, node, service, "", 0));
    }

    @FunctionalInterface
    public interface BackupCheck {
        void verify() throws IOException;
    }

    public synchronized Path createDynamic(String task, String taskJson, Path templatesRoot,
                                           List<String> templates, List<NodeHandle> nodes, BackupCheck check)
            throws IOException {
        if (task == null || !task.matches("[A-Za-z0-9_-]{1,24}")) throw new IOException("Ungültiger Task");
        return createArchive(task, 5, zip -> {
            List<BackupCheck> checks = new java.util.ArrayList<>();
            zip.putNextEntry(new ZipEntry("task.json"));
            zip.write(taskJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
            for (String template : templates) {
                if (template == null || !template.matches("[A-Za-z0-9_-]{1,32}"))
                    throw new IOException("Ungültiges Template");
                Path root = templatesRoot.resolve(template);
                if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Template fehlt: " + template);
                SafeFs fs = new SafeFs(root);
                String prefix = "templates/" + template + "/";
                zip.putNextEntry(new ZipEntry(prefix));
                zip.closeEntry();
                writeStableTree(zip, prefix, "", 0, fs::list,
                        (path, offset, size, modified) -> BackupChunkReader.read(fs, path, offset, size, modified), checks);
            }
            for (NodeHandle node : nodes) {
                if (!node.name().matches("[A-Za-z0-9_-]{1,32}")) throw new IOException("Ungültiger Node-Name");
                String prefix = "nodes/" + node.name() + "/persistent/";
                zip.putNextEntry(new ZipEntry(prefix));
                zip.closeEntry();
                writeStableTree(zip, prefix, "", 0, path -> node.listPersistentBackup(task, path),
                        (path, offset, size, modified) -> node.readPersistentBackup(task, path, offset, size, modified), checks);
            }
            for (BackupCheck verify : checks) verify.verify();
            check.verify();
        });
    }

    @FunctionalInterface
    interface DirectoryReader {
        List<SafeFs.FileEntry> list(String path) throws IOException;
    }

    @FunctionalInterface
    interface ChunkReader {
        byte[] read(String path, long offset, long size, long modified) throws IOException;
    }

    static void writeStableTree(ZipOutputStream zip, String prefix, String directory, int depth,
                                        DirectoryReader directories, ChunkReader chunks, List<BackupCheck> checks) throws IOException {
        if (depth > 128) throw new IOException("Verzeichnisstruktur für Backup zu tief");
        List<SafeFs.FileEntry> before = directories.list(directory);
        for (SafeFs.FileEntry entry : before) {
            String name = entry.name();
            if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")
                    || name.contains("/") || name.contains("\\") || name.contains("\0")) {
                throw new IOException("Ungültiger Dateiname im Backup");
            }
            String path = directory.isEmpty() ? name : directory + "/" + name;
            if (!path.equals(entry.path())) throw new IOException("Ungültiger Dateipfad im Backup");
            if (entry.directory()) {
                zip.putNextEntry(new ZipEntry(prefix + path + "/"));
                zip.closeEntry();
                writeStableTree(zip, prefix, path, depth + 1, directories, chunks, checks);
            } else {
                if (entry.size() < 0) throw new IOException("Ungültige Dateigröße");
                zip.putNextEntry(new ZipEntry(prefix + path));
                long offset = 0;
                do {
                    byte[] data = chunks.read(path, offset, entry.size(), entry.modified());
                    int expected = (int) Math.min(BackupChunkReader.CHUNK_SIZE, entry.size() - offset);
                    if (data.length != expected) throw new IOException("Unvollständige Backup-Daten: " + path);
                    zip.write(data);
                    offset += data.length;
                } while (offset < entry.size());
                zip.closeEntry();
            }
        }
        if (!before.equals(directories.list(directory))) throw new IOException("Dateien während des Backups geändert: " + directory);
        checks.add(() -> {
            if (!before.equals(directories.list(directory))) throw new IOException("Dateien während des Backups geändert: " + directory);
        });
    }

    @FunctionalInterface
    interface ZipWriter {
        void write(ZipOutputStream zip) throws IOException;
    }

    synchronized Path createArchive(String service, int retain, ZipWriter writer) throws IOException {
        if (service == null || !service.matches("[A-Za-z0-9_-]{1,100}") || retain < 1) {
            throw new IllegalArgumentException("Ungültiger Service-Name oder Aufbewahrungswert");
        }
        if (Files.exists(root, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Backup-Ordner ist kein Verzeichnis");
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
                    .filter(name -> name.matches(ARCHIVE_PATTERN))
                    .mapToLong(name -> Long.parseLong(name.substring(0, 19))).max().orElse(0);
            sequence = Math.max(sequence, Math.addExact(last, 1));
        }
        String id = String.format(java.util.Locale.ROOT, "%019d", sequence) + "-" + UUID.randomUUID();
        Path temp = Files.createTempFile(directory, ".backup-", ".part");
        Path archive = directory.resolve(id + ".zip");
        try {
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(temp))) {
                writer.write(zip);
            }
            verify(temp, Long.MAX_VALUE);
            Files.move(temp, archive, StandardCopyOption.ATOMIC_MOVE);
            prune(directory, retain);
            return archive;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void writeRemote(ZipOutputStream zip, NodeHandle node, String service, String directory, int depth)
            throws IOException {
        if (depth > 128) throw new IOException("Verzeichnisstruktur für Backup zu tief");
        for (SafeFs.FileEntry entry : node.listFiles(service, directory)) {
            String name = entry.name();
            if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")
                    || name.contains("/") || name.contains("\\") || name.contains("\0")) {
                throw new IOException("Ungültiger Dateiname im Worker-Backup");
            }
            String path = directory.isEmpty() ? name : directory + "/" + name;
            if (!path.equals(entry.path())) throw new IOException("Ungültiger Dateipfad im Worker-Backup");
            if (entry.directory()) {
                zip.putNextEntry(new ZipEntry(path + "/"));
                zip.closeEntry();
                writeRemote(zip, node, service, path, depth + 1);
            } else {
                if (entry.size() < 0) throw new IOException("Ungültige Dateigröße im Worker-Backup");
                zip.putNextEntry(new ZipEntry(path));
                long offset = 0;
                do {
                    byte[] data = node.readBackupChunk(service, path, offset, entry.size(), entry.modified());
                    int expected = (int) Math.min(BackupChunkReader.CHUNK_SIZE, entry.size() - offset);
                    if (data.length != expected) throw new IOException("Unvollständige Backup-Daten: " + path);
                    zip.write(data);
                    offset += data.length;
                } while (offset < entry.size());
                zip.closeEntry();
            }
        }
    }

    public synchronized List<Entry> list() throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return List.of();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Backup-Ordner ist kein Verzeichnis");
        java.util.ArrayList<Entry> result = new java.util.ArrayList<>();
        try (var directories = Files.list(root)) {
            for (Path dir : directories.toList()) {
                if (!dir.getFileName().toString().matches("[A-Za-z0-9_-]{1,100}")
                        || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
                try (var files = Files.list(dir)) {
                    for (Path file : files.toList()) {
                        String name = file.getFileName().toString();
                        if (name.matches(ARCHIVE_PATTERN) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                            result.add(new Entry(dir.getFileName().toString(), name, Long.parseLong(name.substring(0, 19)),
                                    Files.size(file)));
                        }
                    }
                }
            }
        }
        result.sort(Comparator.comparingLong(Entry::createdAt).reversed());
        return result;
    }

    public synchronized InputStream open(String service, String file) throws IOException {
        return Files.newInputStream(archivePath(service, file));
    }

    /** The checked path of a stored archive, for reading it in place (restore, export). */
    public synchronized Path path(String service, String file) throws IOException {
        return archivePath(service, file);
    }

    private Path archivePath(String service, String file) throws IOException {
        if (service == null || !service.matches("[A-Za-z0-9_-]{1,100}") || file == null || !file.matches(ARCHIVE_PATTERN)) {
            throw new IOException("Ungültiges Backup");
        }
        Path dir = root.resolve(service);
        Path archive = dir.resolve(file);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Backup nicht gefunden");
        }
        return archive;
    }

    public synchronized void restore(String service, String file, Path target, long maxTotalBytes) throws IOException {
        restoreToNewDirectory(archivePath(service, file), target, maxTotalBytes);
    }

    /**
     * Restores into a new directory without replacing existing data. The caller is responsible
     * for keeping the service stopped and for switching the restored directory into use.
     */
    public synchronized void restoreToNewDirectory(Path archive, Path target, long maxTotalBytes) throws IOException {
        if (maxTotalBytes < 0) {
            throw new IllegalArgumentException("Ungültige maximale Archivgröße");
        }
        Path destination = target.toAbsolutePath().normalize();
        Path parent = destination.getParent();
        if (parent == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)
                || Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Wiederherstellungsziel muss ein neues Verzeichnis sein");
        }
        if (!Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Backup-Archiv nicht gefunden");
        }
        Path staging = Files.createTempDirectory(parent, ".nexonet-restore-");
        try {
            try (ZipFile zip = new ZipFile(archive.toFile())) {
                var entries = zip.entries();
                var names = new java.util.HashSet<String>();
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                int count = 0;
                while (entries.hasMoreElements()) {
                    if (++count > 1_000_000) throw new IOException("Archiv enthält zu viele Einträge");
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    String clean = entry.isDirectory() && name.endsWith("/")
                            ? name.substring(0, name.length() - 1) : name;
                    if (clean.isEmpty() || clean.startsWith("/") || clean.contains("\\")
                            || clean.contains(":") || clean.indexOf('\0') >= 0
                            || java.util.Arrays.stream(clean.split("/", -1))
                            .anyMatch(part -> part.isEmpty() || part.equals(".") || part.equals(".."))
                            || !names.add(clean)) {
                        throw new IOException("Ungültiger oder doppelter Archiveintrag: " + name);
                    }
                    Path output = staging.resolve(clean).normalize();
                    if (!output.startsWith(staging)) throw new IOException("Ungültiger Archiveintrag: " + name);
                    if (entry.isDirectory()) {
                        Files.createDirectories(output);
                    } else {
                        Files.createDirectories(output.getParent());
                    }
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                    long size = 0;
                    try (InputStream in = zip.getInputStream(entry);
                         var out = entry.isDirectory() ? java.io.OutputStream.nullOutputStream()
                                 : Files.newOutputStream(output, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            if (read > maxTotalBytes - total) throw new IOException("Archiv ist entpackt zu groß");
                            total += read;
                            size += read;
                            crc.update(buffer, 0, read);
                            out.write(buffer, 0, read);
                        }
                    }
                    if (size != entry.getSize() || crc.getValue() != entry.getCrc()
                            || (entry.isDirectory() && size != 0)) {
                        throw new IOException("Backup-Prüfung fehlgeschlagen: " + name);
                    }
                }
            }
            Files.move(staging, destination);
        } finally {
            SafeFs.deleteRecursively(staging);
        }
    }

    private static void verify(Path archive, long maxTotalBytes) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            var entries = zip.entries();
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                long size = 0;
                try (InputStream in = zip.getInputStream(entry)) {
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        if (count > maxTotalBytes - total) {
                            throw new IOException("Archiv ist entpackt zu groß");
                        }
                        total += count;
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
            archives = files.filter(path -> path.getFileName().toString().matches(ARCHIVE_PATTERN))
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing((Path path) -> path.getFileName().toString()).reversed())
                    .toList();
        }
        for (int i = retain; i < archives.size(); i++) {
            Files.delete(archives.get(i));
        }
    }
}
