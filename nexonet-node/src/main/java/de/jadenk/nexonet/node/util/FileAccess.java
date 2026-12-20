package de.jadenk.nexonet.node.util;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Explains "permission denied" in NexoNet's own folders. It usually happens when files were created or uploaded
 * over SSH/SFTP as root or as one's own user: they then belong to that user, and NexoNet (running as "nexonet")
 * may not write there.
 */
public final class FileAccess {

    private static final Logger LOG = LoggerFactory.getLogger(FileAccess.class);

    private FileAccess() {
    }

    /** The user NexoNet runs as. */
    public static String user() {
        return System.getProperty("user.name", "nexonet");
    }

    /** A readable message with the command that fixes it. */
    public static String explain(Path path, Path dataDir) {
        Path existing = path;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        Path shown = existing == null ? path : existing;
        String owner = "einem anderen Benutzer";
        try {
            owner = Files.getOwner(shown, LinkOption.NOFOLLOW_LINKS).getName();
        } catch (IOException | UnsupportedOperationException ignored) {
            // no owner information on this system
        }
        return "NexoNet (Benutzer " + user() + ") darf in " + shown.toAbsolutePath() + " nicht schreiben – der Ordner gehört "
                + owner + ". Das passiert, wenn per SSH/SFTP als anderer Benutzer Dateien angelegt oder hochgeladen "
                + "werden. Lösung auf dem Server: sudo chown -R " + user() + ":" + user() + " "
                + topFolder(shown, dataDir) + " (für Uploads per SFTP siehe Doku „Absicherung“, setfacl)";
    }

    /** The folder directly below the data folder, e.g. /opt/nexonet/templates. */
    private static Path topFolder(Path path, Path dataDir) {
        Path data = dataDir.toAbsolutePath().normalize();
        Path p = path.toAbsolutePath().normalize();
        if (!p.startsWith(data) || p.equals(data)) {
            return p;
        }
        return data.resolve(data.relativize(p).getName(0));
    }

    /** Logs a warning at start if NexoNet cannot write to its templates or static servers. */
    public static void check(Path dataDir) {
        List<Path> blocked = new ArrayList<>();
        for (String sub : new String[] {"templates", "services/static"}) {
            Path dir = dataDir.resolve(sub);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            if (!Files.isWritable(dir)) {
                blocked.add(dir);
            }
            try (DirectoryStream<Path> children = Files.newDirectoryStream(dir, Files::isDirectory)) {
                for (Path child : children) {
                    if (!Files.isWritable(child)) {
                        blocked.add(child);
                    }
                }
            } catch (IOException e) {
                blocked.add(dir);
            }
        }
        if (blocked.isEmpty()) {
            return;
        }
        String names = String.join(", ", blocked.stream().limit(8).map(p -> p.toAbsolutePath().toString()).toList())
                + (blocked.size() > 8 ? " …" : "");
        String fix = String.join(" ", blocked.stream().map(p -> topFolder(p, dataDir).toString()).distinct().toList());
        LOG.warn("NexoNet ({}) darf in diese Ordner nicht schreiben: {} – Templates anlegen und Dateien ändern schlägt "
                + "dort fehl. Lösung: sudo chown -R {}:{} {}", user(), names, user(), user(), fix);
    }
}
