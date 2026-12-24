package de.jadenk.nexonet.node.ranks;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.representer.Representer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Ranks as YAML, in two shapes:
 * <ul>
 *     <li>LuckPerms group files ({@code groups/admin.yml} of the YAML storage): name, permissions, parents,
 *     prefixes, suffixes, meta</li>
 *     <li>NexoNet's own file with all ranks under {@code ranks:} – short to write by hand, and what the export
 *     produces</li>
 * </ul>
 */
public final class RankYaml {

    /** One rank read from a file, with what could not be taken over. */
    public record Parsed(String name, List<RankService.RankNode> nodes, String source, List<String> warnings) {
    }

    private RankYaml() {
    }

    private static Yaml loader() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(20);
        options.setCodePointLimit(5 * 1024 * 1024);
        return new Yaml(new SafeConstructor(options));
    }

    /** All ranks in one uploaded file. Throws IllegalArgumentException if it is neither shape. */
    public static List<Parsed> parse(String fileName, String text) {
        Object root;
        try {
            root = loader().load(text);
        } catch (YAMLException e) {
            String m = e.getMessage() == null ? "ungültiges YAML" : e.getMessage().lines().findFirst().orElse("");
            throw new IllegalArgumentException(fileName + ": " + m);
        }
        if (!(root instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(fileName + ": keine Ränge gefunden");
        }
        if (map.get("ranks") instanceof Map<?, ?> ranks) {
            List<Parsed> result = new ArrayList<>();
            for (Map.Entry<?, ?> e : ranks.entrySet()) {
                List<String> warnings = new ArrayList<>();
                Map<?, ?> def = e.getValue() instanceof Map<?, ?> m ? m : Map.of();
                result.add(new Parsed(String.valueOf(e.getKey()), own(def, warnings), fileName, warnings));
            }
            return result;
        }
        if (map.containsKey("uuid") || map.containsKey("primary-group")) {
            throw new IllegalArgumentException(fileName + ": ist ein Spieler aus LuckPerms, kein Rang");
        }
        if (map.containsKey("permissions") || map.containsKey("parents") || map.containsKey("prefixes")
                || map.containsKey("meta") || map.containsKey("name")) {
            String name = map.get("name") != null ? String.valueOf(map.get("name"))
                    : fileName.replaceAll(".*[/\\\\]", "").replaceAll("(?i)\\.ya?ml$", "");
            List<String> warnings = new ArrayList<>();
            return List.of(new Parsed(name, luckPerms(map, warnings), fileName, warnings));
        }
        throw new IllegalArgumentException(fileName + ": weder eine LuckPerms-Gruppe noch eine NexoNet-Rangliste (ranks:)");
    }

    /* ---------------------------------------------------------------- LuckPerms */

    private static List<RankService.RankNode> luckPerms(Map<?, ?> map, List<String> warnings) {
        List<RankService.RankNode> nodes = new ArrayList<>();
        for (Object entry : list(map.get("permissions"))) {
            node(entry, key -> key, nodes, warnings);
        }
        for (Object entry : list(map.get("parents"))) {
            node(entry, key -> "group." + key.toLowerCase(Locale.ROOT), nodes, warnings);
        }
        chat(map.get("prefixes"), "prefix", nodes, warnings);
        chat(map.get("suffixes"), "suffix", nodes, warnings);
        for (Object entry : list(map.get("meta"))) {
            if (entry instanceof Map<?, ?> m && m.size() == 1) {
                Map.Entry<?, ?> e = m.entrySet().iterator().next();
                Map<?, ?> attrs = e.getValue() instanceof Map<?, ?> a ? a : Map.of();
                Object value = e.getValue() instanceof Map<?, ?> ? attrs.get("value") : e.getValue();
                String key = String.valueOf(e.getKey());
                nodes.add(new RankService.RankNode(key.equals("weight") ? "weight." + value : "meta." + key + "." + value,
                        true, contexts(attrs.get("context"), warnings), expiry(attrs.get("expiry"))));
            }
        }
        return nodes;
    }

    /** "- key" or "- key: {value: false, context: {...}, expiry: 123}" */
    private static void node(Object entry, UnaryOperator<String> key,
                             List<RankService.RankNode> nodes, List<String> warnings) {
        if (entry instanceof Map<?, ?> m && m.size() == 1) {
            Map.Entry<?, ?> e = m.entrySet().iterator().next();
            Map<?, ?> attrs = e.getValue() instanceof Map<?, ?> a ? a : Map.of();
            Object value = attrs.get("value");
            nodes.add(new RankService.RankNode(key.apply(String.valueOf(e.getKey())),
                    value == null || Boolean.parseBoolean(String.valueOf(value)),
                    contexts(attrs.get("context"), warnings), expiry(attrs.get("expiry"))));
        } else if (entry != null) {
            nodes.add(new RankService.RankNode(key.apply(String.valueOf(entry)), true, Map.of(), null));
        }
    }

    /** "- '&c[Admin] ': {priority: 100, context: {...}}" */
    private static void chat(Object section, String type, List<RankService.RankNode> nodes, List<String> warnings) {
        for (Object entry : list(section)) {
            if (entry instanceof Map<?, ?> m && m.size() == 1) {
                Map.Entry<?, ?> e = m.entrySet().iterator().next();
                Map<?, ?> attrs = e.getValue() instanceof Map<?, ?> a ? a : Map.of();
                Object priority = attrs.containsKey("priority") ? attrs.get("priority") : 100;
                nodes.add(new RankService.RankNode(type + "." + priority + "." + e.getKey(), true,
                        contexts(attrs.get("context"), warnings), expiry(attrs.get("expiry"))));
            } else if (entry != null) {
                nodes.add(new RankService.RankNode(type + ".100." + entry, true, Map.of(), null));
            }
        }
    }

    /* ---------------------------------------------------------------- own format */

    private static List<RankService.RankNode> own(Map<?, ?> def, List<String> warnings) {
        List<RankService.RankNode> nodes = new ArrayList<>();
        Integer weight = null;
        if (def.get("weight") != null) {
            try {
                weight = Integer.parseInt(String.valueOf(def.get("weight")).trim());
                nodes.add(new RankService.RankNode("weight." + weight, true, Map.of(), null));
            } catch (NumberFormatException e) {
                warnings.add("weight ist keine Zahl: " + def.get("weight"));
            }
        }
        int defaultPriority = weight == null ? 100 : weight;
        ownChat(def.get("prefix"), "prefix", defaultPriority, nodes);
        ownChat(def.get("suffix"), "suffix", defaultPriority, nodes);
        for (Object parent : list(def.get("parents"))) {
            nodes.add(new RankService.RankNode("group." + String.valueOf(parent).toLowerCase(Locale.ROOT), true, Map.of(), null));
        }
        for (Object entry : list(def.get("permissions"))) {
            if (entry instanceof String s) {
                boolean negated = s.startsWith("-");
                nodes.add(new RankService.RankNode(negated ? s.substring(1) : s, !negated, Map.of(), null));
            } else if (entry instanceof Map<?, ?> m && m.containsKey("node")) {
                Object value = m.get("value");
                nodes.add(new RankService.RankNode(String.valueOf(m.get("node")),
                        value == null || Boolean.parseBoolean(String.valueOf(value)),
                        contexts(m.get("context"), warnings), expiry(m.get("expiry"))));
            } else if (entry instanceof Map<?, ?> m && m.size() == 1) {
                Map.Entry<?, ?> e = m.entrySet().iterator().next();
                String key = String.valueOf(e.getKey());
                boolean negated = key.startsWith("-");
                nodes.add(new RankService.RankNode(negated ? key.substring(1) : key, !negated,
                        contexts(e.getValue(), warnings), null));
            } else if (entry != null) {
                warnings.add("Recht nicht verstanden: " + entry);
            }
        }
        if (def.get("meta") instanceof Map<?, ?> meta) {
            for (Map.Entry<?, ?> e : meta.entrySet()) {
                nodes.add(new RankService.RankNode("meta." + e.getKey() + "." + e.getValue(), true, Map.of(), null));
            }
        }
        return nodes;
    }

    /** prefix: "&c[Admin] " | prefix: {text: "...", priority: 100} | prefix: [ ... ] */
    private static void ownChat(Object value, String type, int defaultPriority, List<RankService.RankNode> nodes) {
        List<?> entries = value instanceof List<?> l ? l : value == null ? List.of() : List.of(value);
        for (Object entry : entries) {
            if (entry instanceof Map<?, ?> m) {
                Object priority = m.containsKey("priority") ? m.get("priority") : defaultPriority;
                nodes.add(new RankService.RankNode(type + "." + priority + "." + m.get("text"), true, Map.of(), null));
            } else if (entry != null && !String.valueOf(entry).isEmpty()) {
                nodes.add(new RankService.RankNode(type + "." + defaultPriority + "." + entry, true, Map.of(), null));
            }
        }
    }

    /* ---------------------------------------------------------------- helpers */

    private static List<?> list(Object value) {
        return value instanceof List<?> l ? l : List.of();
    }

    private static Map<String, String> contexts(Object value, List<String> warnings) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            Object v = e.getValue();
            if (v instanceof List<?> l) {
                if (l.size() > 1) {
                    warnings.add("Kontext " + e.getKey() + " hat mehrere Werte, übernommen wird nur " + l.get(0));
                }
                v = l.isEmpty() ? null : l.get(0);
            }
            if (v != null) {
                result.put(String.valueOf(e.getKey()), String.valueOf(v));
            }
        }
        return result;
    }

    private static Long expiry(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /* ---------------------------------------------------------------- export */

    /** All ranks in NexoNet's own format; can be uploaded again. */
    public static String export(List<RankService.Group> groups) {
        Map<String, Object> ranks = new LinkedHashMap<>();
        for (RankService.Group group : groups) {
            ranks.put(group.name(), exportGroup(group.nodes()));
        }
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        options.setIndicatorIndent(0);
        options.setWidth(160);
        options.setAllowUnicode(true);
        Yaml yaml = new Yaml(new Representer(options), options);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ranks", ranks);
        return "# NexoNet-Ränge – im Panel unter Ränge wieder hochladbar.\n"
                + "# Recht: \"x.y\", verboten: \"-x.y\", nur auf einem Server: \"x.y: {server: lobby}\"\n"
                + yaml.dump(root);
    }

    private static Map<String, Object> exportGroup(List<RankService.RankNode> nodes) {
        Integer weight = null;
        List<Map<String, Object>> prefixes = new ArrayList<>();
        List<Map<String, Object>> suffixes = new ArrayList<>();
        List<String> parents = new ArrayList<>();
        List<Object> permissions = new ArrayList<>();
        Map<String, String> meta = new LinkedHashMap<>();
        for (RankService.RankNode n : nodes) {
            boolean plain = n.value() && n.contexts().isEmpty() && n.expiry() == null;
            String key = n.key();
            if (plain && key.startsWith("weight.") && weight == null && key.substring(7).matches("-?\\d+")) {
                weight = Integer.parseInt(key.substring(7));
                continue;
            }
            if (plain && (key.startsWith("prefix.") || key.startsWith("suffix."))) {
                String[] parts = key.split("\\.", 3);
                if (parts.length == 3 && parts[1].matches("-?\\d+")) {
                    Map<String, Object> chat = new LinkedHashMap<>();
                    chat.put("text", parts[2]);
                    chat.put("priority", Integer.parseInt(parts[1]));
                    (parts[0].equals("prefix") ? prefixes : suffixes).add(chat);
                    continue;
                }
            }
            if (plain && key.startsWith("group.")) {
                parents.add(key.substring(6));
                continue;
            }
            if (plain && key.startsWith("meta.") && key.indexOf('.', 5) > 5) {
                int dot = key.indexOf('.', 5);
                meta.put(key.substring(5, dot), key.substring(dot + 1));
                continue;
            }
            if (plain) {
                permissions.add(key);
            } else if (n.expiry() == null && n.contexts().isEmpty()) {
                permissions.add("-" + key);
            } else if (n.expiry() == null) {
                permissions.add(Map.of((n.value() ? "" : "-") + key, new LinkedHashMap<>(n.contexts())));
            } else {
                Map<String, Object> full = new LinkedHashMap<>();
                full.put("node", key);
                full.put("value", n.value());
                if (!n.contexts().isEmpty()) {
                    full.put("context", new LinkedHashMap<>(n.contexts()));
                }
                if (n.expiry() != null) {
                    full.put("expiry", n.expiry());
                }
                permissions.add(full);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (weight != null) {
            out.put("weight", weight);
        }
        int defaultPriority = weight == null ? 100 : weight;
        putChat(out, "prefix", prefixes, defaultPriority);
        putChat(out, "suffix", suffixes, defaultPriority);
        if (!parents.isEmpty()) {
            out.put("parents", parents);
        }
        if (!permissions.isEmpty()) {
            out.put("permissions", permissions);
        }
        if (!meta.isEmpty()) {
            out.put("meta", meta);
        }
        return out;
    }

    private static void putChat(Map<String, Object> out, String key, List<Map<String, Object>> chats, int defaultPriority) {
        if (chats.isEmpty()) {
            return;
        }
        if (chats.size() == 1) {
            Map<String, Object> chat = chats.get(0);
            out.put(key, ((Integer) chat.get("priority")) == defaultPriority ? chat.get("text") : chat);
        } else {
            out.put(key, chats);
        }
    }
}
