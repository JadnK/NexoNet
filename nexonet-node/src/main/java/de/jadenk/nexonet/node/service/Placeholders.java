package de.jadenk.nexonet.node.service;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Replaces {@code %nexonet_db_host%} and friends in a server's config files before it starts. Only text configs in
 * the server folder itself, in {@code config/} and in {@code plugins/} are touched – never worlds or logs.
 */
final class Placeholders {

    static final String MARKER = "%nexonet_db_";
    private static final Set<String> EXTENSIONS = Set.of("yml", "yaml", "properties", "conf", "toml", "json", "cfg",
            "ini", "txt", "hocon", "env");
    private static final long MAX_SIZE = 1024 * 1024;
    private static final int MAX_DEPTH = 5;

    /** Files changed, and files with placeholders that could not be filled. */
    record Result(int replaced, int unfilled) {
    }

    private Placeholders() {
    }

    /**
     * @param values placeholder to value; empty when the task has no database access – then nothing is replaced,
     *               only counted
     */
    static Result apply(Path serverDir, Map<String, String> values) throws IOException {
        int[] counts = new int[2];
        try (var stream = Files.list(serverDir)) {
            for (Path file : stream.toList()) {
                handle(file, Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS), values, counts);
            }
        }
        for (String sub : new String[] {"config", "plugins"}) {
            Path dir = serverDir.resolve(sub);
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            Files.walkFileTree(dir, Set.of(), MAX_DEPTH, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    handle(file, attrs, values, counts);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        return new Result(counts[0], counts[1]);
    }

    private static void handle(Path file, BasicFileAttributes attrs, Map<String, String> values, int[] counts)
            throws IOException {
        if (!attrs.isRegularFile() || attrs.size() > MAX_SIZE) {
            return;
        }
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot < 0 || !EXTENSIONS.contains(name.substring(dot + 1))) {
            return;
        }
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (MalformedInputException notUtf8) {
            return;
        }
        if (!text.contains(MARKER)) {
            return;
        }
        if (values.isEmpty()) {
            counts[1]++;
            return;
        }
        String result = text;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            result = result.replace(entry.getKey(), entry.getValue());
        }
        if (!result.equals(text)) {
            Files.writeString(file, result, StandardCharsets.UTF_8);
            counts[0]++;
        }
        if (result.contains(MARKER)) {
            counts[1]++;
        }
    }
}
