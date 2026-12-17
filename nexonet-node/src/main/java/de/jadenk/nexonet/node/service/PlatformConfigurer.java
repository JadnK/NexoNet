package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.task.Environment;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.representer.Representer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes the network-relevant settings into a service's config files before it starts:
 * ports, bind address, online mode and proxy forwarding. This is what keeps backends from being
 * joined directly: they bind to the internal address and only accept players that come through
 * a proxy with the network's forwarding secret.
 */
public final class PlatformConfigurer {

    private PlatformConfigurer() {
    }

    public static void configure(ServiceSpec spec, Path dir, String bindHost, int port, Consumer<String> log)
            throws IOException {
        configure(spec, dir, bindHost, port, log, false);
    }

    /**
     * @param existingStatic a static server that already ran before: its own whitelist setting
     *                       (e.g. "/whitelist on" in game) is kept unless the task enforces the whitelist
     */
    public static void configure(ServiceSpec spec, Path dir, String bindHost, int port, Consumer<String> log,
                                 boolean existingStatic) throws IOException {
        Files.createDirectories(dir);
        switch (spec.environment) {
            case VELOCITY -> velocity(spec, dir, bindHost, port, log);
            case BUNGEECORD -> bungee(spec, dir, bindHost, port, log);
            default -> backend(spec, dir, bindHost, port, log, existingStatic);
        }
        if (!spec.environment.proxy()) {
            Files.writeString(dir.resolve("eula.txt"),
                    "# Accepted in the NexoNet panel (https://aka.ms/MinecraftEULA)\neula=" + spec.eulaAccepted + "\n");
        }
    }

    /* ---------------------------------------------------------------- backends */

    private static void backend(ServiceSpec spec, Path dir, String bindHost, int port, Consumer<String> log,
                                boolean existingStatic) throws IOException {
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("server-port", String.valueOf(port));
        properties.put("query.port", String.valueOf(port));
        properties.put("server-ip", bindHost.equals("0.0.0.0") ? "" : bindHost);
        properties.put("max-players", String.valueOf(spec.maxPlayers));
        properties.put("online-mode", String.valueOf(spec.standalone));
        // Dynamic servers and new static servers get the task's value, so neither the server version's
        // default nor a template switches it on unnoticed. A static server that already has its own
        // setting keeps it, unless the task enforces the whitelist.
        boolean serverDecides = existingStatic && !spec.whitelist
                && hasProperty(dir.resolve("server.properties"), "white-list");
        if (serverDecides) {
            log.accept("Whitelist: Einstellung des Servers bleibt (statischer Server)");
        } else {
            properties.put("white-list", String.valueOf(spec.whitelist));
            properties.put("enforce-whitelist", String.valueOf(spec.whitelist));
        }
        if (!spec.standalone) {
            properties.put("prevent-proxy-connections", "false");
        }
        updateProperties(dir.resolve("server.properties"), properties);

        if (spec.standalone) {
            log.accept("Standalone-Server: online-mode=true, erreichbar unter Port " + port);
            if (spec.environment != Environment.FABRIC && spec.environment != Environment.CUSTOM) {
                setYaml(dir.resolve("spigot.yml"), "settings.bungeecord", false);
            }
            if (spec.environment.supportsModernForwarding()) {
                setYaml(paperGlobal(dir, spec.version), velocityPath(spec.version, "enabled"), false);
            }
            return;
        }

        boolean velocity = "VELOCITY".equalsIgnoreCase(spec.proxyType);
        switch (spec.environment) {
            case PAPER, PURPUR, FOLIA -> {
                Path paper = paperGlobal(dir, spec.version);
                setYaml(paper, velocityPath(spec.version, "enabled"), velocity);
                setYaml(paper, velocityPath(spec.version, "online-mode"), true);
                setYaml(paper, velocityPath(spec.version, "secret"), velocity ? spec.forwardingSecret : "");
                setYaml(dir.resolve("spigot.yml"), "settings.bungeecord", !velocity);
                log.accept(velocity
                        ? "Velocity Modern Forwarding aktiv, Server lauscht nur auf " + bindHost + ":" + port
                        : "BungeeCord-Forwarding mit NexoNet-Guard aktiv, Server lauscht nur auf " + bindHost + ":" + port);
            }
            case SPIGOT -> {
                setYaml(dir.resolve("spigot.yml"), "settings.bungeecord", true);
                if (velocity) {
                    log.accept("Hinweis: Spigot unterstützt kein Velocity Modern Forwarding. Stelle in Velocity für diesen Server "
                            + "auf 'legacy' um oder nutze Paper. Der Server ist nur intern erreichbar (" + bindHost + ").");
                } else {
                    log.accept("Hinweis: Spigot kennt kein PlayerHandshakeEvent – der NexoNet-Guard greift nur auf Paper. "
                            + "Der Server ist nur intern erreichbar (" + bindHost + ").");
                }
            }
            case FABRIC -> {
                Path fabricProxy = dir.resolve("config").resolve("FabricProxy-Lite.toml");
                if (velocity && !Files.exists(fabricProxy)) {
                    Files.createDirectories(fabricProxy.getParent());
                    Files.writeString(fabricProxy, "hackOnlineMode = true\nhackEarlySend = false\nhackMessageChain = true\n"
                            + "disconnectMessage = \"This server requires you to connect with Velocity.\"\n"
                            + "secret = \"" + spec.forwardingSecret + "\"\n");
                }
                log.accept("Fabric braucht die Mod FabricProxy-Lite im Template, damit Velocity-Forwarding funktioniert.");
            }
            default -> log.accept("Eigene Jar: nur server.properties wurde angepasst.");
        }
    }

    /** Paper 1.19+ (and 26.x) use config/paper-global.yml, older versions paper.yml. */
    private static Path paperGlobal(Path dir, String version) {
        return modernPaper(version) ? dir.resolve("config").resolve("paper-global.yml") : dir.resolve("paper.yml");
    }

    private static String velocityPath(String version, String key) {
        return modernPaper(version) ? "proxies.velocity." + key : "settings.velocity-support." + key;
    }

    static boolean modernPaper(String version) {
        if (version == null) {
            return true;
        }
        String[] parts = version.split("[.\\-]");
        try {
            int major = Integer.parseInt(parts[0]);
            if (major >= 26) {
                return true;
            }
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return minor >= 19;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /* ---------------------------------------------------------------- Velocity */

    private static void velocity(ServiceSpec spec, Path dir, String bindHost, int port, Consumer<String> log)
            throws IOException {
        boolean modern = "VELOCITY".equalsIgnoreCase(spec.proxyType);
        Path toml = dir.resolve("velocity.toml");
        String bind = bindHost + ":" + port;
        if (!Files.exists(toml)) {
            String template;
            try (InputStream in = PlatformConfigurer.class.getResourceAsStream("/platform/velocity.toml")) {
                if (in == null) {
                    throw new IOException("velocity.toml-Vorlage fehlt");
                }
                template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            template = template.replace("${bind}", bind)
                    .replace("${maxPlayers}", String.valueOf(spec.maxPlayers))
                    .replace("${forwarding}", modern ? "modern" : "legacy");
            Files.writeString(toml, template);
        } else {
            String content = Files.readString(toml);
            content = replaceTomlKey(content, "bind", "\"" + bind + "\"");
            content = replaceTomlKey(content, "online-mode", "true");
            content = replaceTomlKey(content, "show-max-players", String.valueOf(spec.maxPlayers));
            content = replaceTomlKey(content, "player-info-forwarding-mode", "\"" + (modern ? "modern" : "legacy") + "\"");
            content = replaceTomlKey(content, "forwarding-secret-file", "\"forwarding.secret\"");
            Files.writeString(toml, content);
        }
        Files.writeString(dir.resolve("forwarding.secret"), spec.forwardingSecret == null ? "" : spec.forwardingSecret);
        log.accept("Velocity lauscht auf " + bind + " (Forwarding: " + (modern ? "modern" : "legacy") + ")");
        if (!modern) {
            log.accept("Hinweis: Das Netzwerk steht auf BungeeCord-Forwarding. Für Velocity-Proxies empfiehlt sich 'Velocity' in den Einstellungen.");
        }
    }

    static String replaceTomlKey(String content, String key, String value) {
        Pattern pattern = Pattern.compile("(?m)^" + Pattern.quote(key) + "\\s*=.*$");
        Matcher matcher = pattern.matcher(content);
        String line = key + " = " + value;
        if (matcher.find()) {
            return matcher.replaceFirst(Matcher.quoteReplacement(line));
        }
        // Insert before the first table so the key stays in the root section.
        int table = content.indexOf("\n[");
        if (table < 0) {
            return content + "\n" + line + "\n";
        }
        return content.substring(0, table + 1) + line + "\n" + content.substring(table + 1);
    }

    /* ---------------------------------------------------------------- BungeeCord */

    @SuppressWarnings("unchecked")
    private static void bungee(ServiceSpec spec, Path dir, String bindHost, int port, Consumer<String> log)
            throws IOException {
        Path file = dir.resolve("config.yml");
        Map<String, Object> config = loadYaml(file);
        config.put("ip_forward", true);
        config.put("online_mode", true);

        Map<String, Object> servers = config.get("servers") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : new LinkedHashMap<>();
        Map<String, Object> placeholder = new LinkedHashMap<>();
        placeholder.put("motd", "NexoNet");
        placeholder.put("address", "127.0.0.1:1");
        placeholder.put("restricted", false);
        // NexoNet registers every server itself; old entries ("lobby" from a copied config) would appear twice.
        servers.keySet().removeIf(name -> !name.equals("nexonet-fallback"));
        servers.put("nexonet-fallback", placeholder);
        config.put("servers", servers);

        List<Object> listeners = config.get("listeners") instanceof List<?> list ? (List<Object>) list : new ArrayList<>();
        Map<String, Object> listener = !listeners.isEmpty() && listeners.get(0) instanceof Map<?, ?> first
                ? (Map<String, Object>) first : new LinkedHashMap<>();
        listener.put("host", bindHost + ":" + port);
        listener.put("query_port", port);
        listener.put("max_players", spec.maxPlayers);
        listener.putIfAbsent("motd", "&7Ein Netzwerk mit &eNexoNet");
        listener.putIfAbsent("tab_list", "GLOBAL_PING");
        listener.putIfAbsent("query_enabled", false);
        listener.putIfAbsent("proxy_protocol", false);
        listener.putIfAbsent("forced_hosts", new LinkedHashMap<>());
        listener.putIfAbsent("ping_passthrough", false);
        listener.putIfAbsent("bind_local_address", true);
        listener.putIfAbsent("tab_size", 60);
        listener.put("force_default_server", false);
        listener.put("priorities", new ArrayList<>(List.of("nexonet-fallback")));
        if (listeners.isEmpty()) {
            listeners.add(listener);
        } else {
            listeners.set(0, listener);
        }
        config.put("listeners", listeners);
        writeYaml(file, config);
        log.accept("BungeeCord lauscht auf " + bindHost + ":" + port + " (ip_forward + NexoNet-Guard)");
        if ("VELOCITY".equalsIgnoreCase(spec.proxyType)) {
            log.accept("Hinweis: Das Netzwerk steht auf Velocity-Forwarding, BungeeCord kann das nicht. Stelle in den Einstellungen auf BungeeCord um.");
        }
    }

    /* ---------------------------------------------------------------- helpers */

    private static boolean hasProperty(Path file, String key) throws IOException {
        if (!Files.exists(file)) {
            return false;
        }
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.startsWith(key + "=") || trimmed.startsWith(key + " =") || trimmed.startsWith(key + ":")) {
                return true;
            }
        }
        return false;
    }

    static void updateProperties(Path file, Map<String, String> values) throws IOException {
        List<String> lines = Files.exists(file) ? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8)) : new ArrayList<>();
        Map<String, String> remaining = new LinkedHashMap<>(values);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int eq = line.indexOf('=');
            if (line.startsWith("#") || eq < 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            if (remaining.containsKey(key)) {
                lines.set(i, key + "=" + remaining.remove(key));
            }
        }
        remaining.forEach((key, value) -> lines.add(key + "=" + value));
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> loadYaml(Path file) throws IOException {
        if (!Files.exists(file)) {
            return new LinkedHashMap<>();
        }
        Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(file));
        return loaded instanceof Map<?, ?> map ? new LinkedHashMap<>((Map<String, Object>) map) : new LinkedHashMap<>();
    }

    static void writeYaml(Path file, Map<String, Object> data) throws IOException {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        options.setPrettyFlow(true);
        Yaml yaml = new Yaml(new Representer(options), options);
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(file, yaml.dump(data));
    }

    @SuppressWarnings("unchecked")
    static void setYaml(Path file, String path, Object value) throws IOException {
        Map<String, Object> root = loadYaml(file);
        String[] keys = path.split("\\.");
        Map<String, Object> current = root;
        for (int i = 0; i < keys.length - 1; i++) {
            Object next = current.get(keys[i]);
            if (!(next instanceof Map<?, ?>)) {
                next = new LinkedHashMap<String, Object>();
                current.put(keys[i], next);
            }
            current = (Map<String, Object>) next;
        }
        current.put(keys[keys.length - 1], value);
        writeYaml(file, root);
    }
}
