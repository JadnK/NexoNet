package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.task.Environment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Points LuckPerms on a server at the network database ("LuckPerms auf Netzwerk-DB" in the panel): before each
 * start, storage-method and the data: block of LuckPerms' config.yml are set to the network database. Lines are
 * changed in place, so comments and every other setting stay as they are; without a config.yml a short one is
 * written and LuckPerms fills in the rest with its defaults.
 */
public final class LuckPermsStorage {

    /** Setting key: "true" = NexoNet sets the storage of every LuckPerms. */
    public static final String SETTING = "ranks.luckpermsNetworkDb";

    static final String TYPE = "type";
    static final String ADDRESS = "address";
    static final String DATABASE = "database";
    static final String USER = "username";
    static final String PASSWORD = "password";
    private static final String PREFIX_LINE = "table-prefix: 'luckperms_'";

    private static final Pattern TOP_LEVEL = Pattern.compile("^([A-Za-z0-9_\\-]+)\\s*:(.*)$");
    private static final Pattern CHILD = Pattern.compile("^(\\s+)([A-Za-z0-9_\\-]+)\\s*:(.*)$");

    private LuckPermsStorage() {
    }

    /** The values put into a service's spec. */
    public static Map<String, String> values(String type, String address, String database, String user, String password) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(TYPE, type);
        map.put(ADDRESS, address);
        map.put(DATABASE, database);
        map.put(USER, user);
        map.put(PASSWORD, password == null ? "" : password);
        return map;
    }

    /** Writes the storage settings if LuckPerms is installed on this service. */
    public static void apply(ServiceSpec spec, Path dir, Consumer<String> log) throws IOException {
        Map<String, String> values = spec.luckpermsStorage;
        Environment env = spec.environment;
        if (values == null || values.isEmpty() || env == null || env == Environment.FABRIC || env == Environment.CUSTOM) {
            return;
        }
        Path plugins = dir.resolve("plugins");
        if (!hasLuckPerms(plugins)) {
            return;
        }
        // Velocity uses a lower-case data folder, Paper and BungeeCord "LuckPerms".
        Path folder = plugins.resolve(env == Environment.VELOCITY ? "luckperms" : "LuckPerms");
        Path config = folder.resolve("config.yml");
        Files.createDirectories(folder);
        String before = Files.exists(config) ? Files.readString(config, StandardCharsets.UTF_8) : null;
        String after = rewrite(before, values);
        if (!after.equals(before)) {
            Files.writeString(config, after, StandardCharsets.UTF_8);
        }
        log.accept("LuckPerms speichert in der Netzwerk-Datenbank (" + values.get(TYPE) + ", " + values.get(ADDRESS)
                + "/" + values.get(DATABASE) + ")");
    }

    static boolean hasLuckPerms(Path plugins) throws IOException {
        if (!Files.isDirectory(plugins)) {
            return false;
        }
        try (Stream<Path> files = Files.list(plugins)) {
            return files.anyMatch(p -> {
                String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                return name.endsWith(".jar") && name.contains("luckperms");
            });
        }
    }

    /** config.yml text with storage-method and data: set; null = no file yet. */
    static String rewrite(String text, Map<String, String> values) {
        Map<String, String> data = new LinkedHashMap<>();
        for (String key : List.of(ADDRESS, DATABASE, USER, PASSWORD)) {
            data.put(key, values.get(key));
        }
        String storage = values.get(TYPE).toLowerCase(Locale.ROOT);

        if (text == null || text.isBlank()) {
            StringBuilder out = new StringBuilder("# Von NexoNet geschrieben: LuckPerms nutzt die Netzwerk-Datenbank.\n"
                    + "# Alle anderen Einstellungen nimmt LuckPerms mit Standardwerten.\n");
            out.append("storage-method: ").append(quote(storage)).append('\n');
            out.append("data:\n");
            data.forEach((k, v) -> out.append("  ").append(k).append(": ").append(quote(v)).append('\n'));
            out.append("  ").append(PREFIX_LINE).append('\n');
            return out.toString();
        }

        String newline = text.contains("\r\n") ? "\r\n" : "\n";
        List<String> lines = new ArrayList<>(List.of(text.split("\r?\n", -1)));
        boolean storageSet = false;
        int dataStart = -1;
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = TOP_LEVEL.matcher(lines.get(i));
            if (!m.matches()) {
                continue;
            }
            if (m.group(1).equals("storage-method")) {
                lines.set(i, "storage-method: " + quote(storage));
                storageSet = true;
            } else if (m.group(1).equals("data") && m.group(2).trim().isEmpty() && dataStart < 0) {
                dataStart = i;
            }
        }
        if (dataStart < 0) {
            int end = lines.size();
            if (end > 0 && lines.get(end - 1).isEmpty()) {
                end--;
            }
            List<String> block = new ArrayList<>();
            block.add("data:");
            data.forEach((k, v) -> block.add("  " + k + ": " + quote(v)));
            block.add("  " + PREFIX_LINE);
            lines.addAll(end, block);
        } else {
            Map<String, String> missing = new LinkedHashMap<>(data);
            boolean prefixSeen = false;
            String indent = null;
            for (int i = dataStart + 1; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.isBlank() || line.stripLeading().startsWith("#")) {
                    continue;
                }
                if (!Character.isWhitespace(line.charAt(0))) {
                    break; // next top-level key: the data: block has ended
                }
                Matcher m = CHILD.matcher(line);
                if (!m.matches()) {
                    continue;
                }
                if (indent == null) {
                    indent = m.group(1);
                }
                if (!m.group(1).equals(indent)) {
                    continue; // deeper, e.g. pool-settings entries
                }
                String key = m.group(2);
                if (data.containsKey(key)) {
                    lines.set(i, indent + key + ": " + quote(data.get(key)));
                    missing.remove(key);
                } else if (key.equals("table-prefix")) {
                    prefixSeen = true;
                }
            }
            String in = indent == null ? "  " : indent;
            List<String> insert = new ArrayList<>();
            missing.forEach((k, v) -> insert.add(in + k + ": " + quote(v)));
            if (!prefixSeen) {
                insert.add(in + PREFIX_LINE);
            }
            lines.addAll(dataStart + 1, insert);
        }
        if (!storageSet) {
            lines.add(0, "storage-method: " + quote(storage));
        }
        return String.join(newline, lines);
    }

    static String quote(String value) {
        return "'" + (value == null ? "" : value.replace("'", "''")) + "'";
    }
}
