package de.jadenk.nexonet.node;

import de.jadenk.nexonet.node.util.SafeFs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeFsTest {

    @TempDir
    Path root;

    @Test
    void rejectsTraversal() {
        SafeFs fs = new SafeFs(root.resolve("template"));
        assertThrows(IOException.class, () -> fs.resolve("../secret.txt"));
        assertThrows(IOException.class, () -> fs.resolve("plugins/../../config.json"));
    }

    @Test
    void absolutePathsStayInsideRoot() throws IOException {
        Path dir = root.resolve("template");
        Files.createDirectories(dir);
        SafeFs fs = new SafeFs(dir);
        assertTrue(fs.resolve("/etc/passwd").startsWith(dir));
    }

    @Test
    void rejectsSymlinkEscape() throws IOException {
        Path dir = Files.createDirectories(root.resolve("template"));
        Path outside = Files.createDirectories(root.resolve("outside"));
        Files.writeString(outside.resolve("secret.txt"), "x");
        try {
            Files.createSymbolicLink(dir.resolve("link"), outside);
        } catch (UnsupportedOperationException | IOException e) {
            return; // file system without symlinks
        }
        SafeFs fs = new SafeFs(dir);
        assertThrows(IOException.class, () -> fs.read("link/secret.txt", 100));
    }

    @Test
    void writeAndRead() throws IOException {
        SafeFs fs = new SafeFs(Files.createDirectories(root.resolve("t")));
        fs.write("plugins/config.yml", "a: 1".getBytes(StandardCharsets.UTF_8));
        assertEquals("a: 1", new String(fs.read("plugins/config.yml", 100), StandardCharsets.UTF_8));
        assertEquals(1, fs.list("plugins").size());
    }

    @Test
    void unzipBlocksZipSlip() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("../../evil.txt"));
            zip.write("x".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        SafeFs fs = new SafeFs(Files.createDirectories(root.resolve("t")));
        assertThrows(IOException.class, () -> fs.unzip("", new ByteArrayInputStream(bytes.toByteArray()), 1000));
        assertFalse(Files.exists(root.resolve("evil.txt")));
    }

    @Test
    void cannotDeleteRoot() throws IOException {
        SafeFs fs = new SafeFs(Files.createDirectories(root.resolve("t")));
        assertThrows(IOException.class, () -> fs.delete(""));
    }
}
