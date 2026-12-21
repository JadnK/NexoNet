package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.util.SafeFs;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/**
 * Replaces a directory in steps that can be undone, for restores that touch several places at once
 * (templates on the head, dauerhafte Dateien on every node):
 *
 * <ol>
 *     <li>{@link #prepare}: the new content is unpacked next to the target – nothing is replaced yet.</li>
 *     <li>{@link #commit}: a marker is written, the target moves aside, the new content takes its place.</li>
 *     <li>{@link #finish} removes the marker once every part of the restore went through; {@link #rollback}
 *     puts the former content back instead.</li>
 * </ol>
 *
 * <p>While the marker exists, nothing may use the target (see {@link #requireNoPending}): an interrupted restore
 * is never mistaken for a finished one. The former content is kept as {@code .nexonet-previous-…} for recovery.
 * The marker uses the same name as {@link StaticBackupRestore}, so both block each other.
 */
public final class DirectorySwap {

    private static final String ID = "[0-9a-f-]{36}";

    private DirectorySwap() {
    }

    @FunctionalInterface
    public interface Extract {
        void into(Path freshDirectory) throws IOException;
    }

    public static Path marker(Path target) {
        return StaticBackupRestore.pendingMarker(target);
    }

    public static void requireNoPending(Path target) throws IOException {
        StaticBackupRestore.requireNoPendingRestore(target);
    }

    private static Path prepared(Path target, String id) {
        return sibling(target, ".nexonet-prepared-", id);
    }

    public static Path previous(Path target, String id) {
        return sibling(target, ".nexonet-previous-", id);
    }

    private static Path failed(Path target, String id) {
        return sibling(target, ".nexonet-failed-", id);
    }

    private static Path sibling(Path target, String prefix, String id) {
        Path normalized = target.toAbsolutePath().normalize();
        return normalized.getParent().resolve(prefix + normalized.getFileName().toString().toLowerCase(Locale.ROOT) + "-" + id);
    }

    private static void checkId(String id) throws IOException {
        if (id == null || !id.matches(ID)) {
            throw new IOException("Ungültige Wiederherstellungs-ID");
        }
    }

    /** Unpacks the new content next to {@code target}. Replaces nothing; {@link #discard} removes it again. */
    public static void prepare(Path target, String id, Extract extract) throws IOException {
        checkId(id);
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        Files.createDirectories(parent);
        requireNoPending(normalized);
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Ziel ist kein Verzeichnis: " + normalized);
        }
        Path prepared = prepared(normalized, id);
        if (Files.exists(prepared, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Wiederherstellung " + id + " ist schon vorbereitet");
        }
        try {
            extract.into(prepared);
            if (!Files.isDirectory(prepared, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(prepared); // an empty part of the backup: the target becomes empty
            }
        } catch (IOException | RuntimeException e) {
            SafeFs.deleteRecursively(prepared);
            throw e;
        }
    }

    /**
     * Swaps the prepared content in. The marker stays until {@link #finish} or {@link #rollback}.
     *
     * @return where the former content now lies, or {@code null} when there was none
     */
    public static Path commit(Path target, String id) throws IOException {
        checkId(id);
        Path normalized = target.toAbsolutePath().normalize();
        Path prepared = prepared(normalized, id);
        if (!Files.isDirectory(prepared, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Wiederherstellung " + id + " ist nicht vorbereitet");
        }
        requireNoPending(normalized);
        Path previous = previous(normalized, id);
        writeMarker(normalized, id, previous, prepared);
        boolean hadContent = Files.exists(normalized, LinkOption.NOFOLLOW_LINKS);
        try {
            if (hadContent) {
                Files.move(normalized, previous);
            }
        } catch (IOException e) {
            Files.deleteIfExists(marker(normalized));
            throw new IOException("Bisherige Dateien unter " + normalized + " ließen sich nicht verschieben", e);
        }
        try {
            Files.move(prepared, normalized);
        } catch (IOException e) {
            try {
                if (hadContent) {
                    Files.move(previous, normalized);
                }
                Files.deleteIfExists(marker(normalized));
            } catch (IOException back) {
                e.addSuppressed(back);
                throw new IOException("Umschalten fehlgeschlagen; bisherige Dateien liegen unter " + previous
                        + ", die Markierung " + marker(normalized) + " blockiert den Ordner bis zur Prüfung", e);
            }
            throw new IOException("Umschalten fehlgeschlagen, bisherige Dateien sind wieder da", e);
        }
        return hadContent ? previous : null;
    }

    /** The whole restore went through: the target is free again. The former content stays as a safety copy. */
    public static void finish(Path target, String id) throws IOException {
        checkId(id);
        Path normalized = target.toAbsolutePath().normalize();
        Path marker = marker(normalized);
        if (Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
            if (!readMarkerId(marker).equals(id)) {
                throw new IOException("Die Markierung " + marker + " gehört zu einer anderen Wiederherstellung");
            }
            Files.delete(marker);
        }
    }

    /** Undoes {@link #commit}: the restored content moves aside, the former content returns, the marker goes. */
    public static void rollback(Path target, String id) throws IOException {
        checkId(id);
        Path normalized = target.toAbsolutePath().normalize();
        Path marker = marker(normalized);
        if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
            discard(normalized, id); // never committed
            return;
        }
        if (!readMarkerId(marker).equals(id)) {
            throw new IOException("Die Markierung " + marker + " gehört zu einer anderen Wiederherstellung");
        }
        Path previous = previous(normalized, id);
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) {
            Files.move(normalized, failed(normalized, id));
        }
        if (Files.exists(previous, LinkOption.NOFOLLOW_LINKS)) {
            Files.move(previous, normalized);
        }
        Files.delete(marker);
        SafeFs.deleteRecursively(failed(normalized, id));
    }

    /** Removes prepared content that was never swapped in. */
    public static void discard(Path target, String id) throws IOException {
        checkId(id);
        SafeFs.deleteRecursively(prepared(target.toAbsolutePath().normalize(), id));
    }

    private static void writeMarker(Path target, String id, Path previous, Path prepared) throws IOException {
        Path marker = marker(target);
        try (FileChannel channel = FileChannel.open(marker, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            byte[] details = ("id=" + id + "\nZiel: " + target + "\nBisherige Dateien: " + previous
                    + "\nNeue Dateien: " + prepared + "\nEine Wiederherstellung wurde nicht abgeschlossen. Prüfe die Ordner, "
                    + "lösche danach diese Datei.\n").getBytes(StandardCharsets.UTF_8);
            ByteBuffer buffer = ByteBuffer.wrap(details);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        } catch (java.nio.file.FileAlreadyExistsException e) {
            throw new IOException("Für " + target + " ist schon eine Wiederherstellung offen: " + marker, e);
        }
    }

    private static String readMarkerId(Path marker) throws IOException {
        String first = Files.readAllLines(marker, StandardCharsets.UTF_8).stream().findFirst().orElse("");
        return first.startsWith("id=") ? first.substring(3).trim() : "";
    }
}
