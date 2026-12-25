package de.jadenk.nexonet.node.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.jadenk.nexonet.node.task.Environment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NetworkPluginsTest {
    @TempDir Path dir;

    @Test
    void stripsLuckPermsButKeepsBridgeDataAndOtherPlugins() throws Exception {
        Path plugins = Files.createDirectories(dir.resolve("plugins"));
        Files.writeString(plugins.resolve("nexonet-bridge.jar"), "");
        Files.writeString(plugins.resolve("LuckPerms-Bukkit-5.4.150.jar"), "");
        Files.writeString(plugins.resolve("EssentialsX-2.20.jar"), "");
        Files.createDirectories(plugins.resolve("LuckPerms"));
        Files.writeString(plugins.resolve("LuckPerms/config.yml"), "x");

        List<String> removed = NetworkPlugins.strip(dir);
        assertEquals(List.of("LuckPerms-Bukkit-5.4.150.jar"), removed);
        assertTrue(Files.exists(plugins.resolve("nexonet-bridge.jar")));
        assertFalse(Files.exists(plugins.resolve("LuckPerms-Bukkit-5.4.150.jar")));
        assertTrue(Files.exists(plugins.resolve("EssentialsX-2.20.jar")));
        assertTrue(Files.exists(plugins.resolve("LuckPerms/config.yml")));
        assertTrue(NetworkPlugins.strip(dir.resolve("nothing")).isEmpty());
    }

    @Test
    void onlyGameServersOutsideTheNetwork() {
        ServiceSpec spec = new ServiceSpec();
        spec.environment = Environment.PAPER;
        assertFalse(spec.apartFromNetwork());
        spec.networkFeatures = false;
        assertTrue(spec.apartFromNetwork());
        spec.environment = Environment.VELOCITY;
        assertFalse(spec.apartFromNetwork());
    }
}
