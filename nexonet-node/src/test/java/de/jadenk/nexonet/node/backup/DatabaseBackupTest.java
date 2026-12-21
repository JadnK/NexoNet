package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.db.Database;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseBackupTest {
    @TempDir Path temp;

    @Test
    void capturesCommittedWalDataWithoutIncludingUnrelatedFiles() throws Exception {
        Path dbFile = temp.resolve("live.db");
        try (Database db = new Database(dbFile)) {
            db.migrate();
            db.update("INSERT INTO settings (key, value) VALUES (?, ?)", "snapshot-test", "from-wal");
            assertTrue(Files.exists(temp.resolve("live.db-wal")));
            var backup = new DatabaseBackup(temp.resolve("backup"), db);
            Path archive = backup.create();
            db.update("UPDATE settings SET value = ? WHERE key = ?", "after-snapshot", "snapshot-test");

            Path copy = temp.resolve("copy.db");
            try (var zip = new ZipFile(archive.toFile())) {
                assertEquals(1, zip.size());
                var entry = zip.getEntry("nexonet.db");
                assertNotNull(entry);
                try (var input = zip.getInputStream(entry)) {
                    Files.copy(input, copy);
                }
            }
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + copy);
                 var statement = connection.createStatement();
                 var result = statement.executeQuery("SELECT value FROM settings WHERE key='snapshot-test'")) {
                assertTrue(result.next());
                assertEquals("from-wal", result.getString(1));
            }
            assertEquals(1, backup.list().size());
            try (var input = backup.open(archive.getFileName().toString())) {
                assertNotEquals(-1, input.read());
            }
            assertThrows(IOException.class, () -> backup.open("../live.db"));
        }
    }

    @Test
    void retainsFiveSnapshotsAndKeepsServerBackupNamespaceSeparate() throws Exception {
        try (Database db = new Database(temp.resolve("live.db"))) {
            db.migrate();
            Path root = temp.resolve("backup");
            var backup = new DatabaseBackup(root, db);
            Path first = backup.create();
            for (int i = 0; i < 5; i++) backup.create();
            assertFalse(Files.exists(first));
            assertEquals(5, backup.list().size());
            assertTrue(new BackupStore(root).list().isEmpty());
            try (var files = Files.list(root)) {
                assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".database-snapshot-")));
            }
        }
    }

    @Test
    void failedSnapshotKeepsPreviousArchiveAndCleansStaging() throws Exception {
        Database db = new Database(temp.resolve("live.db"));
        db.migrate();
        Path root = temp.resolve("backup");
        var backup = new DatabaseBackup(root, db);
        Path archive = backup.create();
        db.close();
        assertThrows(IOException.class, backup::create);
        assertTrue(Files.exists(archive));
        assertEquals(1, backup.list().size());
        try (var files = Files.list(root)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".database-snapshot-")));
        }
    }
}
