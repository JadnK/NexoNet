package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.cluster.NodeHandle;
import de.jadenk.nexonet.node.util.SafeFs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class RemoteBackupTest {
    @TempDir Path temp;

    @Test
    void copiesInBoundedChunksAndKeepsDirectories() throws Exception {
        Path source = Files.createDirectory(temp.resolve("worker"));
        Files.createDirectory(source.resolve("region"));
        Files.createDirectory(source.resolve("empty"));
        byte[] expected = new byte[BackupChunkReader.CHUNK_SIZE * 2 + 17];
        new java.util.Random(1).nextBytes(expected);
        Files.write(source.resolve("region").resolve("world.dat"), expected);
        AtomicInteger chunks = new AtomicInteger();
        NodeHandle node = fakeNode(new SafeFs(source), chunks, false);

        Path archive = new BackupStore(temp.resolve("backup")).createRemote("World-1", node, 5);
        assertEquals(3, chunks.get());
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            assertNotNull(zip.getEntry("empty/"));
            assertArrayEquals(expected, zip.getInputStream(zip.getEntry("region/world.dat")).readAllBytes());
        }
    }

    @Test
    void interruptedTransferPreservesPreviousArchiveAndRemovesPartialFile() throws Exception {
        Path source = Files.createDirectory(temp.resolve("worker"));
        Files.write(source.resolve("world.dat"), new byte[BackupChunkReader.CHUNK_SIZE + 1]);
        BackupStore store = new BackupStore(temp.resolve("backup"));
        Path previous = store.createRemote("World-1", fakeNode(new SafeFs(source), new AtomicInteger(), false), 1);
        assertThrows(IOException.class, () -> store.createRemote("World-1", fakeNode(new SafeFs(source), new AtomicInteger(), true), 1));
        assertTrue(Files.exists(previous));
        assertEquals(1, store.list().size());
        try (var files = Files.list(previous.getParent())) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void refusesChangedFilesAndInvalidOffsets() throws Exception {
        Path source = Files.createDirectory(temp.resolve("worker"));
        Path file = source.resolve("world.dat");
        Files.writeString(file, "old");
        SafeFs fs = new SafeFs(source);
        long modified = Files.getLastModifiedTime(file).toMillis();
        Files.writeString(file, "longer");
        assertThrows(IOException.class, () -> BackupChunkReader.read(fs, "world.dat", 0, 3, modified));
        assertThrows(IOException.class, () -> BackupChunkReader.read(fs, "world.dat", -1, 3, modified));
    }

    private static NodeHandle fakeNode(SafeFs fs, AtomicInteger chunks, boolean disconnect) {
        return (NodeHandle) Proxy.newProxyInstance(NodeHandle.class.getClassLoader(), new Class<?>[]{NodeHandle.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "listFiles" -> fs.list((String) args[1]);
                    case "readBackupChunk" -> {
                        if (chunks.incrementAndGet() > 1 && disconnect) throw new IOException("Node getrennt");
                        yield BackupChunkReader.read(fs, (String) args[1], (long) args[2], (long) args[3], (long) args[4]);
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
