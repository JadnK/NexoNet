package de.jadenk.nexonet.node.web;

import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.util.SafeFs;
import io.javalin.http.BadRequestResponse;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Copies files and folders from one file manager target (template or service) to another. The work
 * is planned first, so permissions (plugin jars) and limits are checked before anything is written.
 */
final class FileCopy {

    static final int MAX_FILES = 50_000;

    record Item(String source, String dest, boolean directory, long size) {
    }

    record Plan(List<Item> items, int files, long bytes, boolean jars) {
    }

    record Result(int copied, int skipped, int folders) {
    }

    private FileCopy() {
    }

    static String parent(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? "" : path.substring(0, i);
    }

    static String name(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? path : path.substring(i + 1);
    }

    static String join(String dir, String file) {
        return dir.isEmpty() ? file : dir + "/" + file;
    }

    /** Normalizes a folder path; empty means the root. */
    static String cleanDir(String dir) {
        if (dir == null || dir.replace('\\', '/').replace("/", "").isBlank()) {
            return "";
        }
        return FileRoutes.cleanRelative(dir);
    }

    private static boolean isJar(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jar") || lower.endsWith(".jar.disabled");
    }

    /** The bridge plugin is placed into every server by NexoNet itself and is never copied. */
    private static boolean managed(String path) {
        return name(path).equalsIgnoreCase("nexonet-bridge.jar");
    }

    /**
     * Collects every file and folder below {@code paths} with its place below {@code dir} in the destination.
     *
     * @param sameTarget source and destination are the same template or service
     */
    static Plan plan(FileRoutes.Target source, List<String> paths, String dir, boolean sameTarget) throws IOException {
        if (paths == null || paths.isEmpty()) {
            throw new BadRequestResponse("Nichts ausgewählt");
        }
        List<Item> items = new ArrayList<>();
        Map<String, List<SafeFs.FileEntry>> listings = new HashMap<>();
        Set<String> seen = new HashSet<>();
        int[] files = {0};
        long[] bytes = {0};
        boolean[] jars = {false};
        for (String raw : paths) {
            String path = FileRoutes.cleanRelative(raw);
            if (!seen.add(path)) {
                continue;
            }
            String parent = parent(path);
            List<SafeFs.FileEntry> siblings = listings.get(parent);
            if (siblings == null) {
                siblings = source.list(parent);
                listings.put(parent, siblings);
            }
            SafeFs.FileEntry entry = siblings.stream().filter(e -> e.name().equals(name(path))).findFirst()
                    .orElseThrow(() -> new BadRequestResponse("Nicht gefunden: " + path));
            String dest = join(dir, entry.name());
            if (sameTarget && (dest.equals(path) || (entry.directory() && dest.startsWith(path + "/")))) {
                throw new BadRequestResponse(entry.directory()
                        ? "Ein Ordner kann nicht in sich selbst kopiert werden: " + path
                        : "Ziel und Quelle sind gleich: " + path);
            }
            collect(source, entry, dest, items, files, bytes, jars);
        }
        return new Plan(items, files[0], bytes[0], jars[0]);
    }

    private static void collect(FileRoutes.Target source, SafeFs.FileEntry entry, String dest, List<Item> items,
                                int[] files, long[] bytes, boolean[] jars) throws IOException {
        if (!entry.directory()) {
            if (managed(entry.path())) {
                return;
            }
            if (++files[0] > MAX_FILES) {
                throw new BadRequestResponse("Zu viele Dateien (mehr als " + MAX_FILES + ")");
            }
            bytes[0] += entry.size();
            jars[0] |= isJar(entry.name());
            items.add(new Item(entry.path(), dest, false, entry.size()));
            return;
        }
        items.add(new Item(entry.path(), dest, true, 0));
        for (SafeFs.FileEntry child : source.list(entry.path())) {
            collect(source, child, join(dest, child.name()), items, files, bytes, jars);
        }
    }

    /** Writes the plan into {@code target}. Existing files are kept unless {@code overwrite} is set. */
    static Result run(Plan plan, FileRoutes.Target source, FileRoutes.Target target, boolean overwrite,
                      JobManager.Reporter reporter) throws IOException {
        Map<String, Set<String>> existing = new HashMap<>();
        int copied = 0;
        int skipped = 0;
        int folders = 0;
        long done = 0;
        for (Item item : plan.items()) {
            if (item.directory()) {
                target.mkdir(item.dest());
                folders++;
                continue;
            }
            if (!overwrite && names(target, parent(item.dest()), existing).contains(name(item.dest()))) {
                skipped++;
            } else {
                try (InputStream in = source.open(item.source())) {
                    target.upload(item.dest(), in);
                }
                copied++;
            }
            done += item.size();
            if (plan.bytes() > 0) {
                reporter.progress((double) done / plan.bytes(), (copied + skipped) + " / " + plan.files() + " Dateien");
            }
        }
        return new Result(copied, skipped, folders);
    }

    private static Set<String> names(FileRoutes.Target target, String dir, Map<String, Set<String>> cache) {
        return cache.computeIfAbsent(dir, d -> {
            Set<String> result = new HashSet<>();
            try {
                target.list(d).forEach(e -> result.add(e.name()));
            } catch (IOException e) {
                // the folder does not exist yet: nothing to keep
            }
            return result;
        });
    }
}
