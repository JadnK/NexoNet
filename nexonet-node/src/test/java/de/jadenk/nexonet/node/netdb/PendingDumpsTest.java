package de.jadenk.nexonet.node.netdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PendingDumpsTest {
    @TempDir Path dir;

    @Test
    void findsDumpsFromAnImport() throws Exception {
        assertTrue(NetworkDatabase.dumpNames(null).isEmpty());
        assertTrue(NetworkDatabase.dumpNames(dir.resolve("fehlt")).isEmpty());
        Files.writeString(dir.resolve("nexonet.sql"), "--");
        Files.writeString(dir.resolve("luckperms.sql"), "--");
        Files.writeString(dir.resolve("Bad Name.sql"), "--");
        Files.writeString(dir.resolve("notes.txt"), "--");
        assertEquals(List.of("luckperms", "nexonet"), NetworkDatabase.dumpNames(dir));
    }
}
