package de.jadenk.nexonet.node.update;

import de.jadenk.nexonet.node.util.Json;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdaterTest {

    @Test
    void comparesVersionsNumerically() {
        assertTrue(Updater.newer("1.0.10", "1.0.9"));
        assertTrue(Updater.newer("v1.1.0", "1.0.4"));
        assertTrue(Updater.newer("2.0.0", "1.9.9"));
        assertFalse(Updater.newer("1.0.4", "1.0.4"));
        assertFalse(Updater.newer("1.0.3", "1.0.4"));
        assertFalse(Updater.newer("1.0.5", "dev"));
        assertFalse(Updater.newer("1.0.5-beta", "1.0.4"));
    }

    @Test
    void readsJarAndChecksumsFromRelease() {
        Updater.Release release = Updater.parse(Json.tree("""
                {"tag_name": "v1.0.5", "body": "### Behoben\\n- Etwas", "html_url": "https://github.com/JadnK/NexoNet/releases/tag/v1.0.5",
                 "published_at": "2026-12-20T18:00:00Z",
                 "assets": [
                   {"name": "NexoNet-1.0.5.jar", "browser_download_url": "https://example.invalid/NexoNet-1.0.5.jar"},
                   {"name": "NexoNet.jar", "browser_download_url": "https://example.invalid/NexoNet.jar"},
                   {"name": "SHA256SUMS", "browser_download_url": "https://example.invalid/SHA256SUMS"}
                 ]}
                """));
        assertEquals("1.0.5", release.version());
        assertEquals("https://example.invalid/NexoNet.jar", release.jarUrl());
        assertEquals("https://example.invalid/SHA256SUMS", release.sumsUrl());
        assertTrue(release.notes().contains("Behoben"));
    }
}
