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
    void staticCopyKeepsServerFilesButUpdatesPluginJars() throws IOException {
        Path template = root.resolve("tpl");
        Path server = root.resolve("server");
        Files.createDirectories(template.resolve("plugins/LuckPerms"));
        Files.writeString(template.resolve("plugins/LuckPerms.jar"), "v2");
        Files.writeString(template.resolve("plugins/LuckPerms/config.yml"), "template");
        Files.writeString(template.resolve("plugins/NewPlugin.jar"), "new");
        Files.writeString(template.resolve("server.properties"), "motd=template");
        Files.createDirectories(server.resolve("plugins/LuckPerms"));
        Files.writeString(server.resolve("plugins/LuckPerms.jar"), "v1");
        Files.writeString(server.resolve("plugins/LuckPerms/config.yml"), "edited in game");
        Files.writeString(server.resolve("server.properties"), "motd=mine");

        SafeFs.copyRecursively(template, server, SafeFs.ONLY_PLUGIN_JARS);

        assertEquals("v2", Files.readString(server.resolve("plugins/LuckPerms.jar")));
        assertEquals("new", Files.readString(server.resolve("plugins/NewPlugin.jar")));
        assertEquals("edited in game", Files.readString(server.resolve("plugins/LuckPerms/config.yml")));
        assertEquals("motd=mine", Files.readString(server.resolve("server.properties")));
    }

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
