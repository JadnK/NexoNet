package de.jadenk.nexonet.node.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class StaticBackupRestoreTest {
    @TempDir Path temp;

    @Test
    void restoresBackupAndPreservesCurrentFiles() throws Exception {
        Path service = Files.createDirectory(temp.resolve("World-1"));
        Path data = service.resolve("level.dat");
        Files.writeString(data, "backup");
        BackupStore store = new BackupStore(temp.resolve("backup"));
        Path archive = store.create("World-1", service, 5);
        Files.writeString(data, "current");
        Files.writeString(service.resolve("new.txt"), "new");

        Path previous = StaticBackupRestore.restore(store, "World-1", archive.getFileName().toString(), service);
        assertEquals("backup", Files.readString(service.resolve("level.dat")));
        assertFalse(Files.exists(service.resolve("new.txt")));
        assertEquals("current", Files.readString(previous.resolve("level.dat")));
        assertEquals("new", Files.readString(previous.resolve("new.txt")));
        assertFalse(Files.exists(StaticBackupRestore.pendingMarker(service)));
    }

    @Test
    void rejectsWrongOrMissingBackupWithoutModifyingService() throws Exception {
        Path service = Files.createDirectory(temp.resolve("World-1"));
        Files.writeString(service.resolve("level.dat"), "current");
        BackupStore store = new BackupStore(temp.resolve("backup"));
        assertThrows(IOException.class, () -> StaticBackupRestore.restore(store, "World-1", "../bad.zip", service));
        assertEquals("current", Files.readString(service.resolve("level.dat")));
    }

    @Test
    void restoresTransferredArchiveAndRejectsCorruptArchive() throws Exception {
        Path service = Files.createDirectory(temp.resolve("World-1"));
        Files.writeString(service.resolve("level.dat"), "backup");
        BackupStore store = new BackupStore(temp.resolve("backup"));
        Path archive = store.create("World-1", service, 5);
        Files.writeString(service.resolve("level.dat"), "current");
        Path previous = StaticBackupRestore.restoreArchive(archive, service);
        assertEquals("backup", Files.readString(service.resolve("level.dat")));
        assertEquals("current", Files.readString(previous.resolve("level.dat")));

        Path corrupt = temp.resolve("corrupt.zip");
        Files.writeString(corrupt, "incomplete");
        assertThrows(IOException.class, () -> StaticBackupRestore.restoreArchive(corrupt, service));
        assertEquals("backup", Files.readString(service.resolve("level.dat")));
        assertFalse(Files.exists(StaticBackupRestore.pendingMarker(service)));
    }

    @Test
    void interruptedRestoreMarkerBlocksFurtherRestore() throws Exception {
        Path service = Files.createDirectory(temp.resolve("World-1"));
        Files.writeString(service.resolve("level.dat"), "current");
        Files.writeString(StaticBackupRestore.pendingMarker(service), "pending");
        assertThrows(IOException.class, () -> StaticBackupRestore.requireNoPendingRestore(service));
        assertThrows(IOException.class, () -> StaticBackupRestore.restoreArchive(temp.resolve("missing.zip"), service));
        assertEquals("current", Files.readString(service.resolve("level.dat")));
        assertTrue(Files.exists(StaticBackupRestore.pendingMarker(service)));
    }

    @Test
    void unsafeArchiveCannotReplaceExistingService() throws Exception {
        Path service = Files.createDirectory(temp.resolve("World-1"));
        Files.writeString(service.resolve("level.dat"), "current");
        Path archive = temp.resolve("unsafe.zip");
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("../outside"));
            zip.write("bad".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        assertThrows(IOException.class, () -> StaticBackupRestore.restoreArchive(archive, service));
        assertEquals("current", Files.readString(service.resolve("level.dat")));
        assertFalse(Files.exists(temp.resolve("outside")));
        assertFalse(Files.exists(StaticBackupRestore.pendingMarker(service)));
    }
}
