package de.jadenk.nexonet.node.service;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.util.Json;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Reads name, version and platform of plugin jars from their descriptor files. */
public final class PluginInspector {

    public record PluginInfo(String file, String name, String version, String platform, String description,
                             List<String> authors, boolean enabled, long size, boolean managed) {
    }

    private PluginInspector() {
    }

    public static List<PluginInfo> inspect(Path pluginsDir) throws IOException {
        List<PluginInfo> result = new ArrayList<>();
        if (!Files.isDirectory(pluginsDir)) {
            return result;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(pluginsDir)) {
            for (Path file : stream) {
                String name = file.getFileName().toString();
                boolean enabled = name.endsWith(".jar");
                if (!enabled && !name.endsWith(".jar.disabled")) {
                    continue;
                }
                result.add(inspectJar(file, enabled));
            }
        }
        result.sort(Comparator.comparing(p -> p.name().toLowerCase()));
        return result;
    }

    @SuppressWarnings("unchecked")
    static PluginInfo inspectJar(Path file, boolean enabled) {
        String fileName = file.getFileName().toString();
        long size = 0;
        try {
            size = Files.size(file);
        } catch (IOException ignored) {
            // keep 0
        }
        boolean managed = fileName.equals("nexonet-bridge.jar");
        try (ZipFile zip = new ZipFile(file.toFile())) {
            for (String descriptor : List.of("paper-plugin.yml", "plugin.yml", "bungee.yml")) {
                ZipEntry entry = zip.getEntry(descriptor);
                if (entry == null) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(
                            new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    if (loaded instanceof Map<?, ?> map) {
                        Map<String, Object> yaml = (Map<String, Object>) map;
                        String platform = descriptor.equals("bungee.yml") ? "BungeeCord"
                                : descriptor.equals("paper-plugin.yml") ? "Paper" : "Bukkit";
                        return new PluginInfo(fileName, str(yaml.get("name"), fileName), str(yaml.get("version"), "?"),
                                platform, str(yaml.get("description"), ""), authors(yaml), enabled, size, managed);
                    }
                }
            }
            ZipEntry velocity = zip.getEntry("velocity-plugin.json");
            if (velocity != null) {
                try (InputStream in = zip.getInputStream(velocity)) {
                    JsonNode json = Json.tree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    List<String> authors = new ArrayList<>();
                    json.path("authors").forEach(a -> authors.add(a.asText()));
                    return new PluginInfo(fileName, json.path("name").asText(json.path("id").asText(fileName)),
                            json.path("version").asText("?"), "Velocity", json.path("description").asText(""),
                            authors, enabled, size, managed);
                }
            }
            ZipEntry fabric = zip.getEntry("fabric.mod.json");
            if (fabric != null) {
                try (InputStream in = zip.getInputStream(fabric)) {
                    JsonNode json = Json.tree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    return new PluginInfo(fileName, json.path("name").asText(json.path("id").asText(fileName)),
                            json.path("version").asText("?"), "Fabric", json.path("description").asText(""),
                            List.of(), enabled, size, managed);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // not a valid jar – still list it
        }
        return new PluginInfo(fileName, fileName.replace(".disabled", ""), "?", "Unbekannt", "", List.of(), enabled, size, managed);
    }

    private static String str(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    private static List<String> authors(Map<String, Object> yaml) {
        List<String> authors = new ArrayList<>();
        Object author = yaml.get("author");
        if (author != null) {
            authors.add(String.valueOf(author));
        }
        Object list = yaml.get("authors");
        if (list instanceof List<?> values) {
            for (Object value : values) {
                authors.add(String.valueOf(value));
            }
        }
        return authors;
    }
}
