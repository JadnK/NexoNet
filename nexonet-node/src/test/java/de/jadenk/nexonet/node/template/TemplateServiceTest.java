package de.jadenk.nexonet.node.template;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TemplateServiceTest {

    @TempDir
    Path tmp;

    @Test
    void countsFilesSizeAndPlugins() throws Exception {
        TemplateService templates = new TemplateService(tmp);
        templates.create("Lobby");
        Files.writeString(tmp.resolve("Lobby/plugins/a.jar"), "12345");
        Files.createDirectories(tmp.resolve("Lobby/world/region"));
        Files.writeString(tmp.resolve("Lobby/world/region/r.0.0.mca"), "123");
        Files.createDirectories(tmp.resolve(".nexonet-restore"));
        templates.changed("Lobby"); // files were written behind the service's back

        assertEquals(List.of("Lobby"), templates.names());
        TemplateService.TemplateInfo info = templates.list().get(0);
        assertEquals(2, info.files());
        assertEquals(8, info.size());
        assertEquals(1, info.plugins());
    }

    @Test
    void keepsCountsUntilTheTemplateChanges() throws Exception {
        TemplateService templates = new TemplateService(tmp);
        templates.create("Lobby");
        Files.writeString(tmp.resolve("Lobby/a.txt"), "1");
        templates.changed("Lobby"); // the background count at start may have run before a.txt existed
        assertEquals(1, templates.list().get(0).files());

        Files.writeString(tmp.resolve("Lobby/b.txt"), "2");
        assertEquals(1, templates.list().get(0).files(), "still the cached count");

        templates.changed("Lobby");
        assertEquals(2, templates.list().get(0).files());
    }

    @Test
    void newAndDeletedTemplatesShowUpAtOnce() throws Exception {
        TemplateService templates = new TemplateService(tmp);
        templates.create("A");
        assertEquals(1, templates.list().size());
        templates.create("B");
        assertEquals(List.of("A", "B"), templates.list().stream().map(TemplateService.TemplateInfo::name).toList());
        templates.delete("A");
        assertEquals(List.of("B"), templates.list().stream().map(TemplateService.TemplateInfo::name).toList());
    }
}
