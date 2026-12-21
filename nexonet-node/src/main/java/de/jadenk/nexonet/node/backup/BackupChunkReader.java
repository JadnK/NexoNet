package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.util.SafeFs;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;

/** Bounded file reads for transferring a stopped service without loading whole files into memory. */
public final class BackupChunkReader {
    public static final int CHUNK_SIZE = 256 * 1024;

    private BackupChunkReader() {}

    public static byte[] read(SafeFs fs, String relative, long offset, long expectedSize, long expectedModified) throws IOException {
        if (offset < 0 || expectedSize < 0 || offset > expectedSize) throw new IOException("Ungültige Backup-Position");
        Path file = fs.resolve(relative);
        BasicFileAttributes before = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        check(before, expectedSize, expectedModified);
        int size = (int) Math.min(CHUNK_SIZE, expectedSize - offset);
        ByteBuffer buffer = ByteBuffer.allocate(size);
        try (SeekableByteChannel channel = Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            channel.position(offset);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) throw new IOException("Datei während des Backups verkürzt: " + relative);
            }
        }
        check(Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS), expectedSize, expectedModified);
        return buffer.array();
    }

    private static void check(BasicFileAttributes attrs, long size, long modified) throws IOException {
        if (!attrs.isRegularFile() || attrs.size() != size || attrs.lastModifiedTime().toMillis() != modified) {
            throw new IOException("Datei ist kein regulärer Eintrag oder wurde während des Backups geändert");
        }
    }
}
