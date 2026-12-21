package de.jadenk.nexonet.node.backup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

/** Replaces a stopped static service while preserving its former directory for recovery. */
public final class StaticBackupRestore {
    private static final long MAX_RESTORE_BYTES = 1024L * 1024 * 1024 * 1024;

    private StaticBackupRestore() {}

    public static Path restore(BackupStore store, String service, String archive, Path serviceDirectory) throws IOException {
        return restorePrepared(serviceDirectory, target -> store.restore(service, archive, target, MAX_RESTORE_BYTES));
    }

    public static Path restoreArchive(Path archive, Path serviceDirectory) throws IOException {
        BackupStore store = new BackupStore(serviceDirectory.getParent());
        return restorePrepared(serviceDirectory, target -> store.restoreToNewDirectory(archive, target, MAX_RESTORE_BYTES));
    }

    @FunctionalInterface
    private interface Extract {
        void into(Path target) throws IOException;
    }

    public static Path pendingMarker(Path serviceDirectory) {
        Path current = serviceDirectory.toAbsolutePath().normalize();
        return current.getParent().resolve(".nexonet-restore-pending-" + current.getFileName().toString().toLowerCase(Locale.ROOT));
    }

    public static void requireNoPendingRestore(Path serviceDirectory) throws IOException {
        Path marker = pendingMarker(serviceDirectory);
        if (Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Eine Wiederherstellung wurde möglicherweise unterbrochen; vor dem Start "
                    + "Dateien und Markierung prüfen: " + marker);
        }
    }

    private static Path restorePrepared(Path serviceDirectory, Extract extract) throws IOException {
        Path current = serviceDirectory.toAbsolutePath().normalize();
        Path parent = current.getParent();
        if (parent == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Service-Verzeichnis nicht gefunden");
        }
        String suffix = UUID.randomUUID().toString();
        Path restored = parent.resolve(".nexonet-restore-" + suffix);
        Path previous = parent.resolve(".nexonet-previous-" + current.getFileName() + "-" + suffix);
        requireNoPendingRestore(current);
        extract.into(restored);
        Path marker = pendingMarker(current);
        try (FileChannel channel = FileChannel.open(marker, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            byte[] details = ("Service: " + current + "\nBisherige Dateien: " + previous
                    + "\nBackup-Dateien: " + restored + "\n").getBytes(StandardCharsets.UTF_8);
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(details);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        try {
            Files.move(current, previous);
        } catch (IOException e) {
            Files.delete(marker);
            throw new IOException("Bisherige Dateien konnten nicht verschoben werden; Wiederherstellung liegt unter " + restored, e);
        }
        try {
            Files.move(restored, current);
        } catch (IOException e) {
            try {
                Files.move(previous, current);
            } catch (IOException rollback) {
                e.addSuppressed(rollback);
                throw new IOException("Wiederherstellung fehlgeschlagen; bisherige Dateien liegen unter "
                        + previous + ", neue Dateien unter " + restored, e);
            }
            Files.delete(marker);
            throw new IOException("Wiederherstellung fehlgeschlagen; bisherige Dateien wurden zurückgesetzt. "
                    + "Entpacktes Backup liegt unter " + restored, e);
        }
        Files.delete(marker);
        return previous;
    }
}
