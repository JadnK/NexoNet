package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.backup.StaticBackupRestore;
import de.jadenk.nexonet.node.config.NodeConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WorkerRestoreGuardTest {
    @TempDir Path temp;

    @Test
    void blocksStartDeleteAndConflictingRestore() throws Exception {
        var host = new LocalServiceHost("worker", new NodeConfig(), temp, null, null, null);
        try {
            Path service = Files.createDirectory(temp.resolve("services").resolve("static").resolve("World-1"));
            var spec = new ServiceSpec();
            spec.name = "World-1";
            spec.staticService = true;
            host.beginBackupRestore(spec.name);
            assertThrows(IOException.class, () -> host.start(spec));
            assertThrows(IOException.class, () -> host.deleteStatic(spec.name));
            assertThrows(IOException.class, () -> host.beginBackupRestore(spec.name));
            assertThrows(IOException.class, () -> host.requireNotRestoring(spec.name));
            host.endBackupRestore(spec.name);

            Files.writeString(StaticBackupRestore.pendingMarker(service), "incomplete");
            assertThrows(IOException.class, () -> host.start(spec));
            assertThrows(IOException.class, () -> host.deleteStatic(spec.name));
            assertThrows(IOException.class, () -> host.beginBackupRestore(spec.name));
            assertThrows(IOException.class, () -> host.files(spec.name));
            assertTrue(Files.isDirectory(service));
        } finally {
            host.shutdown();
        }
    }
}
