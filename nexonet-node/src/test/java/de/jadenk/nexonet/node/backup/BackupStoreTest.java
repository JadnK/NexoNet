package de.jadenk.nexonet.node.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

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

    @Test
    void listsAndOpensOnlyValidArchives() throws Exception {
        Path source = Files.createDirectory(temp.resolve("world"));
        Files.writeString(source.resolve("data"), "original");
        BackupStore store = new BackupStore(temp.resolve("backup"));
        assertTrue(store.list().isEmpty());
        Path archive = store.create("CityBuild-1", source, 5);
        var backups = store.list();
        assertEquals(1, backups.size());
        assertEquals("CityBuild-1", backups.get(0).service());
        assertEquals(archive.getFileName().toString(), backups.get(0).file());
        assertEquals(Files.size(archive), backups.get(0).size());
        try (var in = store.open(backups.get(0).service(), backups.get(0).file())) {
            assertArrayEquals(Files.readAllBytes(archive), in.readAllBytes());
        }
        assertThrows(IOException.class, () -> store.open("../CityBuild-1", archive.getFileName().toString()));
        assertThrows(IOException.class, () -> store.open("CityBuild-1", "../" + archive.getFileName()));
    }

    @Test
    void restoresVerifiedBackupToNewDirectoryWithoutReplacingExistingData() throws Exception {
        Path source = Files.createDirectory(temp.resolve("world"));
        Files.createDirectory(source.resolve("region"));
        Files.writeString(source.resolve("region").resolve("r.0.0.mca"), "world data");
        BackupStore store = new BackupStore(temp.resolve("backup"));
        Path archive = store.create("CityBuild-1", source, 5);
        Path restored = temp.resolve("restored");
        store.restoreToNewDirectory(archive, restored, 1024);
        assertEquals("world data", Files.readString(restored.resolve("region").resolve("r.0.0.mca")));
        assertThrows(IOException.class, () -> store.restoreToNewDirectory(archive, restored, 1024));
        assertEquals("world data", Files.readString(restored.resolve("region").resolve("r.0.0.mca")));
    }

    @Test
    void rejectsOversizedAndEscapingArchivesWithoutPublishingPartialRestore() throws Exception {
        BackupStore store = new BackupStore(temp.resolve("backup"));
        Path archive = temp.resolve("bad.zip");
        try (OutputStream out = Files.newOutputStream(archive); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("../outside"));
            zip.write("malicious".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        Path target = temp.resolve("restored");
        assertThrows(IOException.class, () -> store.restoreToNewDirectory(archive, target, 1024));
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(temp.resolve("outside")));

        Path source = Files.createDirectory(temp.resolve("source"));
        Files.writeString(source.resolve("file"), "too large");
        Path good = store.create("test", source, 5);
        assertThrows(IOException.class, () -> store.restoreToNewDirectory(good, target, 1));
        assertFalse(Files.exists(target));
        try (var files = Files.list(temp)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".nexonet-restore-")));
        }
    }

    @Test
    void extractsOnlyNamesFromVerifiedCentralDirectory() throws Exception {
        Path archive = temp.resolve("mismatch.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("regular.txt"));
            zip.write("verified".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        byte[] bytes = Files.readAllBytes(archive);
        System.arraycopy("../evil.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8), 0, bytes, 30, 11);
        Files.write(archive, bytes);
        Path target = temp.resolve("restored");
        new BackupStore(temp.resolve("backup")).restoreToNewDirectory(archive, target, 1024);
        assertEquals("verified", Files.readString(target.resolve("regular.txt")));
        assertFalse(Files.exists(temp.resolve("evil.txt")));
    }

    @Test
    void rejectsAmbiguousAndPlatformSpecificPaths() throws Exception {
        BackupStore store = new BackupStore(temp.resolve("backup"));
        for (String name : java.util.List.of("a/../file", "a//file", "C:/file", "a\\file", "/absolute")) {
            Path archive = temp.resolve("bad.zip");
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(1);
                zip.closeEntry();
            }
            Path target = temp.resolve("restored");
            assertThrows(IOException.class, () -> store.restoreToNewDirectory(archive, target, 1024), name);
            assertFalse(Files.exists(target));
        }
    }

    @Test
    void rejectsDuplicateFileAndDirectoryNames() throws Exception {
        Path archive = temp.resolve("duplicate.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("folder/"));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("folder"));
            zip.write(1);
            zip.closeEntry();
        }
        Path target = temp.resolve("restored");
        assertThrows(IOException.class, () -> new BackupStore(temp.resolve("backup"))
                .restoreToNewDirectory(archive, target, 1024));
        assertFalse(Files.exists(target));
    }

    @Test
    void failedSixthBackupKeepsAllFiveExistingArchives() throws Exception {
        Path source = Files.createDirectory(temp.resolve("source"));
        Files.writeString(source.resolve("data"), "original");
        BackupStore store = new BackupStore(temp.resolve("backup"));
        for (int i = 0; i < 5; i++) {
            store.create("CityBuild-1", source, 5);
        }
        try {
            Files.createSymbolicLink(source.resolve("link"), source.resolve("data"));
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            org.junit.jupiter.api.Assumptions.abort("Symlinks sind auf diesem System nicht verfügbar");
        }
        assertThrows(IOException.class, () -> store.create("CityBuild-1", source, 5));
        try (var files = Files.list(temp.resolve("backup").resolve("CityBuild-1"))) {
            var names = files.map(path -> path.getFileName().toString()).toList();
            assertEquals(5, names.size());
            assertTrue(names.stream().allMatch(name -> name.endsWith(".zip")));
        }
    }
}
