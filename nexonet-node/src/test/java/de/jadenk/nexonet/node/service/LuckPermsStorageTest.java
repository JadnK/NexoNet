package de.jadenk.nexonet.node.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.jadenk.nexonet.node.task.Environment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

class LuckPermsStorageTest {
    @TempDir Path dir;

    private static final Map<String, String> DB =
            LuckPermsStorage.values("mariadb", "10.0.0.5:3306", "nexonet", "nexo", "ge'heim");

    private static final String STOCK = """
            # LuckPerms config
            server: global
            # How the plugin should store data
            storage-method: h2

            data:
              # Define the address and port for the database.
              address: localhost
              database: minecraft
              username: root
              password: ''
              pool-settings:
                maximum-pool-size: 10
                # address: should not be touched
              table-prefix: 'lp_'
              mongodb-collection-prefix: ''

            split-storage:
              enabled: false
            """;

    @SuppressWarnings("unchecked")
    @Test
    void rewritesStockConfigInPlace() {
        String out = LuckPermsStorage.rewrite(STOCK, DB);
        Map<String, Object> yaml = new Yaml().load(out);
        assertEquals("mariadb", yaml.get("storage-method"));
        Map<String, Object> data = (Map<String, Object>) yaml.get("data");
        assertEquals("10.0.0.5:3306", data.get("address"));
        assertEquals("nexonet", data.get("database"));
        assertEquals("nexo", data.get("username"));
        assertEquals("ge'heim", data.get("password"));
        assertEquals("lp_", data.get("table-prefix"));
        assertTrue(out.contains("# How the plugin should store data"));
        assertTrue(out.contains("# address: should not be touched"));
        assertEquals(10, ((Map<String, Object>) data.get("pool-settings")).get("maximum-pool-size"));
        assertEquals(out, LuckPermsStorage.rewrite(out, DB));
    }

    @SuppressWarnings("unchecked")
    @Test
    void writesMinimalConfigOrMissingParts() {
        Map<String, Object> fresh = new Yaml().load(LuckPermsStorage.rewrite(null, DB));
        assertEquals("mariadb", fresh.get("storage-method"));
        assertEquals("luckperms_", ((Map<String, Object>) fresh.get("data")).get("table-prefix"));

        Map<String, Object> partial = new Yaml().load(LuckPermsStorage.rewrite("server: lobby\n", DB));
        assertEquals("lobby", partial.get("server"));
        assertEquals("nexo", ((Map<String, Object>) partial.get("data")).get("username"));
    }

    @Test
    void appliesOnlyWhereLuckPermsIsInstalled() throws Exception {
        ServiceSpec spec = new ServiceSpec();
        spec.environment = Environment.VELOCITY;
        spec.luckpermsStorage = DB;
        List<String> log = new ArrayList<>();
        LuckPermsStorage.apply(spec, dir, log::add);
        assertFalse(Files.exists(dir.resolve("plugins/luckperms/config.yml")));

        Files.createDirectories(dir.resolve("plugins"));
        Files.writeString(dir.resolve("plugins/LuckPerms-Velocity-5.4.jar"), "");
        LuckPermsStorage.apply(spec, dir, log::add);
        assertTrue(Files.readString(dir.resolve("plugins/luckperms/config.yml")).contains("storage-method: 'mariadb'"));
        assertEquals(1, log.size());

        spec.environment = Environment.PAPER;
        LuckPermsStorage.apply(spec, dir, log::add);
        assertTrue(Files.exists(dir.resolve("plugins/LuckPerms/config.yml")));
    }
}
