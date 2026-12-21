package de.jadenk.nexonet.node.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DirectorySwapTest {
    @TempDir Path temp;

    private static void content(Path dir, String text) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("data.txt"), text);
    }

    @Test
    void commitKeepsMarkerUntilFinishAndKeepsFormerContent() throws Exception {
        Path target = temp.resolve("lobby");
        content(target, "alt");
        String id = UUID.randomUUID().toString();
        DirectorySwap.prepare(target, id, fresh -> content(fresh, "neu"));
        assertEquals("alt", Files.readString(target.resolve("data.txt")), "prepare replaces nothing");

        Path previous = DirectorySwap.commit(target, id);
        assertEquals("neu", Files.readString(target.resolve("data.txt")));
        assertEquals("alt", Files.readString(previous.resolve("data.txt")));
        assertThrows(IOException.class, () -> DirectorySwap.requireNoPending(target), "blocked until finished");

        DirectorySwap.finish(target, id);
        DirectorySwap.requireNoPending(target);
        assertTrue(Files.isDirectory(previous), "safety copy stays");
    }

    @Test
    void rollbackBringsFormerContentBack() throws Exception {
        Path target = temp.resolve("lobby");
        content(target, "alt");
        String id = UUID.randomUUID().toString();
        DirectorySwap.prepare(target, id, fresh -> content(fresh, "neu"));
        DirectorySwap.commit(target, id);
        DirectorySwap.rollback(target, id);
        assertEquals("alt", Files.readString(target.resolve("data.txt")));
        DirectorySwap.requireNoPending(target);
        try (var list = Files.list(temp)) {
            assertEquals(1, list.count(), "no leftovers besides the target");
        }
    }

    @Test
    void absentTargetIsCreatedAndRollbackRemovesItAgain() throws Exception {
        Path target = temp.resolve("persistent").resolve("bedwars");
        String id = UUID.randomUUID().toString();
        DirectorySwap.prepare(target, id, fresh -> content(fresh, "neu"));
        assertNull(DirectorySwap.commit(target, id), "nothing to keep");
        assertTrue(Files.exists(target.resolve("data.txt")));
        DirectorySwap.rollback(target, id);
        assertFalse(Files.exists(target));
    }

    @Test
    void emptyPartEmptiesTheTarget() throws Exception {
        Path target = temp.resolve("lobby");
        content(target, "alt");
        String id = UUID.randomUUID().toString();
        DirectorySwap.prepare(target, id, fresh -> { });
        DirectorySwap.commit(target, id);
        try (var list = Files.list(target)) {
            assertEquals(0, list.count());
        }
        DirectorySwap.finish(target, id);
    }

    @Test
    void openRestoreBlocksAnotherOne() throws Exception {
        Path target = temp.resolve("lobby");
        content(target, "alt");
        String first = UUID.randomUUID().toString();
        DirectorySwap.prepare(target, first, fresh -> content(fresh, "eins"));
        DirectorySwap.commit(target, first);
        String second = UUID.randomUUID().toString();
        assertThrows(IOException.class, () -> DirectorySwap.prepare(target, second, fresh -> content(fresh, "zwei")));
        assertThrows(IOException.class, () -> DirectorySwap.finish(target, second), "foreign id must not lift the marker");
        DirectorySwap.finish(target, first);
    }

    @Test
    void failedExtractLeavesNothingBehind() throws Exception {
        Path target = temp.resolve("lobby");
        content(target, "alt");
        String id = UUID.randomUUID().toString();
        assertThrows(IOException.class, () -> DirectorySwap.prepare(target, id, fresh -> {
            content(fresh, "halb");
            throw new IOException("Archiv kaputt");
        }));
        assertThrows(IOException.class, () -> DirectorySwap.commit(target, id));
        assertEquals("alt", Files.readString(target.resolve("data.txt")));
        try (var list = Files.list(temp)) {
            assertEquals(1, list.count());
        }
    }

    @Test
    void rejectsMalformedIds() {
        assertThrows(IOException.class, () -> DirectorySwap.prepare(temp.resolve("x"), "../../etc", fresh -> { }));
    }
}
