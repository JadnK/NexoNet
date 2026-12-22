package de.jadenk.nexonet.node.web;

import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.util.SafeFs;
import io.javalin.http.BadRequestResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileCopyTest {

    @TempDir
    Path tmp;

    private FileRoutes.Target folder(String name) throws Exception {
        Path root = Files.createDirectories(tmp.resolve(name));
        return FileRoutes.local(new SafeFs(root));
    }

    private void file(String folder, String path, String content) throws Exception {
        Path file = tmp.resolve(folder).resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private String read(String folder, String path) throws Exception {
        return Files.readString(tmp.resolve(folder).resolve(path));
    }

    /** A target without a local stream, like a service on another node. */
    private static FileRoutes.Target remoteLike(FileRoutes.Target local) {
        return new FileRoutes.Target() {
            public List<SafeFs.FileEntry> list(String path) throws java.io.IOException { return local.list(path); }
            public byte[] read(String path, long max) throws java.io.IOException { return local.read(path, max); }
            public void write(String path, byte[] data) throws java.io.IOException { local.write(path, data); }
            public void delete(String path) throws java.io.IOException { local.delete(path); }
            public void mkdir(String path) throws java.io.IOException { local.mkdir(path); }
            public void rename(String from, String to) throws java.io.IOException { local.rename(from, to); }
            public List<de.jadenk.nexonet.node.service.PluginInspector.PluginInfo> plugins() { return List.of(); }
        };
    }

    @Test
    void copiesFoldersAndFilesIntoAnotherTarget() throws Exception {
        FileRoutes.Target server = remoteLike(folder("server"));
        FileRoutes.Target template = folder("template");
        file("server", "plugins/LuckPerms/config.yml", "storage: h2");
        file("server", "plugins/LuckPerms/lang/de.yml", "hallo");
        file("server", "plugins/Essentials.jar", "jar");
        file("server", "plugins/nexonet-bridge.jar", "bridge");
        file("server", "server.properties", "motd=x");
        Files.createDirectories(tmp.resolve("server/plugins/LuckPerms/empty"));

        FileCopy.Plan plan = FileCopy.plan(server, List.of("plugins", "server.properties"), "", false);
        assertEquals(4, plan.files());
        assertTrue(plan.jars());
        FileCopy.Result result = FileCopy.run(plan, server, template, false, JobManager.Reporter.NONE);

        assertEquals(4, result.copied());
        assertEquals("storage: h2", read("template", "plugins/LuckPerms/config.yml"));
        assertEquals("hallo", read("template", "plugins/LuckPerms/lang/de.yml"));
        assertEquals("motd=x", read("template", "server.properties"));
        assertTrue(Files.isDirectory(tmp.resolve("template/plugins/LuckPerms/empty")));
        assertFalse(Files.exists(tmp.resolve("template/plugins/nexonet-bridge.jar")), "bridge is managed by NexoNet");
    }

    @Test
    void keepsExistingFilesUnlessOverwriteIsSet() throws Exception {
        FileRoutes.Target a = folder("a");
        FileRoutes.Target b = folder("b");
        file("a", "plugins/x/config.yml", "neu");
        file("a", "plugins/x/extra.yml", "extra");
        file("b", "configs/x/config.yml", "alt");

        FileCopy.Result kept = FileCopy.run(FileCopy.plan(a, List.of("plugins/x"), "configs", false), a, b, false, JobManager.Reporter.NONE);
        assertEquals(1, kept.copied());
        assertEquals(1, kept.skipped());
        assertEquals("alt", read("b", "configs/x/config.yml"));
        assertEquals("extra", read("b", "configs/x/extra.yml"));

        FileCopy.Result replaced = FileCopy.run(FileCopy.plan(a, List.of("plugins/x"), "configs", false), a, b, true, JobManager.Reporter.NONE);
        assertEquals(2, replaced.copied());
        assertEquals("neu", read("b", "configs/x/config.yml"));
    }

    @Test
    void copyWithinTheSameTargetGoesToAnotherFolder() throws Exception {
        FileRoutes.Target a = folder("same");
        file("same", "world/level.dat", "lvl");

        FileCopy.run(FileCopy.plan(a, List.of("world"), "backup", true), a, a, false, JobManager.Reporter.NONE);
        assertEquals("lvl", read("same", "backup/world/level.dat"));

        assertThrows(BadRequestResponse.class, () -> FileCopy.plan(a, List.of("world"), "", true));
        assertThrows(BadRequestResponse.class, () -> FileCopy.plan(a, List.of("world"), "world/inner", true));
    }

    @Test
    void rejectsMissingAndEscapingPaths() throws Exception {
        FileRoutes.Target a = folder("p");
        assertThrows(BadRequestResponse.class, () -> FileCopy.plan(a, List.of("fehlt.yml"), "", false));
        assertThrows(BadRequestResponse.class, () -> FileCopy.plan(a, List.of("../x"), "", false));
        assertThrows(BadRequestResponse.class, () -> FileCopy.plan(a, List.of(), "", false));
        assertThrows(BadRequestResponse.class, () -> FileCopy.cleanDir("../oben"));
        assertEquals("", FileCopy.cleanDir("/"));
        assertEquals("plugins/x", FileCopy.cleanDir("/plugins/x/"));
    }
}
