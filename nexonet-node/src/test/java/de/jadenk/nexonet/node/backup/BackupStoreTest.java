package de.jadenk.nexonet.node.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class BackupStoreTest {
    @TempDir Path temp;

    @Test
    void createsVerifiedArchivesAndRetainsOnlyFive() throws Exception {
        Path source = Files.createDirectory(temp.resolve("world"));
        Path file = source.resolve("level.dat");
        BackupStore store = new BackupStore(temp.resolve("backup"));
        Path latest = null;
        for (int i = 0; i < 6; i++) {
            Files.writeString(file, "version-" + i);
            latest = store.create("CityBuild-1", source, 5);
        }
        try (var entries = Files.list(temp.resolve("backup").resolve("CityBuild-1"))) {
            assertEquals(5, entries.count());
        }
        try (ZipFile zip = new ZipFile(latest.toFile())) {
            assertEquals("version-5", new String(zip.getInputStream(zip.getEntry("level.dat")).readAllBytes()));
        }
    }

    @Test
    void invalidInputNeverDeletesExistingBackups() throws Exception {
        Path source = Files.createDirectory(temp.resolve("world"));
        Files.writeString(source.resolve("data"), "original");
        BackupStore store = new BackupStore(temp.resolve("backup"));
        Path original = store.create("CityBuild-1", source, 5);
        assertThrows(IllegalArgumentException.class, () -> store.create("../outside", source, 5));
        assertThrows(java.io.IOException.class, () -> store.create("CityBuild-1", temp.resolve("missing"), 5));
        assertTrue(Files.exists(original));
    }
}
