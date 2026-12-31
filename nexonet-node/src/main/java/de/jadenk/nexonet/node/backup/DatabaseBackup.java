package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.util.SafeFs;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

/** Separate, partial backup of the head's SQLite database, including committed WAL data. */
public final class DatabaseBackup {
    private static final String NAME = "database";
    private final Path directory;
    private final Database database;
    private final BackupStore store;

    public DatabaseBackup(Path backupRoot, Database database) {
        this.directory = backupRoot.toAbsolutePath().normalize().resolve(".system");
        this.database = database;
        this.store = new BackupStore(directory);
    }

    public synchronized Path create() throws IOException {
        Path root = directory.getParent();
        if (Files.exists(root, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Backup-Ordner ist kein Verzeichnis");
        }
        Files.createDirectories(root);
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Datenbank-Backup-Ordner ist kein Verzeichnis");
        }
        Files.createDirectories(directory);
        Path staging = Files.createTempDirectory(root, ".database-snapshot-");
        try {
            snapshot(database, staging.resolve("nexonet.db"));
            return store.create(NAME, staging, 5);
        } finally {
            SafeFs.deleteRecursively(staging);
        }
    }

    /** A consistent copy of the live database (committed WAL data included), checked for integrity. */
    public static void snapshot(Database database, Path target) throws IOException {
        try {
            database.withLock(connection -> {
                try (var statement = connection.prepareStatement("VACUUM INTO ?")) {
                    statement.setString(1, target.toString());
                    statement.execute();
                }
                return null;
            });
            check(target);
        } catch (SQLException e) {
            throw new IOException("Datenbank-Backup fehlgeschlagen: " + e.getMessage(), e);
        }
    }

    /** Fails unless {@code file} is an intact SQLite database. */
    public static void check(Path file) throws IOException {
        try (var copy = DriverManager.getConnection("jdbc:sqlite:" + file);
             var statement = copy.createStatement();
             var result = statement.executeQuery("PRAGMA integrity_check")) {
            if (!result.next() || !"ok".equals(result.getString(1)) || result.next()) {
                throw new IOException("SQLite-Integritätsprüfung fehlgeschlagen: " + file.getFileName());
            }
        } catch (SQLException e) {
            throw new IOException("Keine gültige SQLite-Datenbank: " + e.getMessage(), e);
        }
    }

    public List<BackupStore.Entry> list() throws IOException {
        return store.list();
    }

    public InputStream open(String file) throws IOException {
        return store.open(NAME, file);
    }

    public java.nio.file.Path path(String file) throws IOException {
        return store.path(NAME, file);
    }
}
