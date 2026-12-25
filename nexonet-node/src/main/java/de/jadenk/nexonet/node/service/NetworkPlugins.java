package de.jadenk.nexonet.node.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Plugins that only make sense inside the network: the NexoNet bridge and LuckPerms (whose ranks NexoNet hands out).
 * Servers kept apart from the network (own tab, "Netzwerk-Funktionen" off) get neither – static servers that had
 * them from earlier lose the jars on the next start. Plugin data folders stay.
 */
final class NetworkPlugins {

    private NetworkPlugins() {
    }

    /** Removes the jars; returns their file names. */
    static List<String> strip(Path serviceDir) throws IOException {
        Path plugins = serviceDir.resolve("plugins");
        List<String> removed = new ArrayList<>();
        if (!Files.isDirectory(plugins)) {
            return removed;
        }
        List<Path> jars;
        try (Stream<Path> files = Files.list(plugins)) {
            jars = files.filter(p -> isNetworkPlugin(p.getFileName().toString())).toList();
        }
        for (Path jar : jars) {
            if (Files.isRegularFile(jar) && Files.deleteIfExists(jar)) {
                removed.add(jar.getFileName().toString());
            }
        }
        return removed;
    }

    static boolean isNetworkPlugin(String fileName) {
        String name = fileName.toLowerCase(Locale.ROOT);
        return name.endsWith(".jar") && (name.equals("nexonet-bridge.jar") || name.startsWith("luckperms"));
    }
}
