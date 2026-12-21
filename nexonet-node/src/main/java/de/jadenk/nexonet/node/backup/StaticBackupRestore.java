package de.jadenk.nexonet.node.backup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;

/** Replaces a stopped static service while preserving its former directory for recovery. */
public final class StaticBackupRestore {
    private static final long MAX_RESTORE_BYTES = 1024L * 1024 * 1024 * 1024;

    private StaticBackupRestore() {}

    public static Path restore(BackupStore store, String service, String archive, Path serviceDirectory) throws IOException {
        Path current = serviceDirectory.toAbsolutePath().normalize();
        Path parent = current.getParent();
        if (parent == null || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Service-Verzeichnis nicht gefunden");
        }
        String suffix = UUID.randomUUID().toString();
        Path restored = parent.resolve(".nexonet-restore-" + suffix);
        Path previous = parent.resolve(".nexonet-previous-" + current.getFileName() + "-" + suffix);
        store.restore(service, archive, restored, MAX_RESTORE_BYTES);
        try {
            Files.move(current, previous);
        } catch (IOException e) {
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
            throw new IOException("Wiederherstellung fehlgeschlagen; bisherige Dateien wurden zurückgesetzt. "
                    + "Entpacktes Backup liegt unter " + restored, e);
        }
        return previous;
    }
}
