package de.jadenk.nexonet.node.cluster;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.service.PluginInspector;
import de.jadenk.nexonet.node.service.ServiceSpec;
import de.jadenk.nexonet.node.util.SafeFs;

import java.io.IOException;
import java.util.List;

/** The head node's handle on a node that runs services – itself or a connected worker. */
public interface NodeHandle {

    record NodeStats(String name, boolean connected, String version, String os, String arch, int cores,
                     double cpuLoad, long memoryTotal, long memoryAvailable, int reservedMb, int maxMemoryMb,
                     int services, int maxServices, long uptimeMs, String address, List<Integer> javaVersions) {

        public static NodeStats offline(String name, String address) {
            return new NodeStats(name, false, null, null, null, 0, 0, 0, 0, 0, 0, 0, 0, 0, address, List.of());
        }
    }

    String name();

    boolean local();

    boolean connected();

    NodeStats stats();

    void startService(ServiceSpec spec) throws IOException;

    void stopService(String service) throws IOException;

    void killService(String service) throws IOException;

    /** New "Dauerhafte Dateien" of the task – a running dynamic service saves these when it stops. */
    void updatePersistentPaths(String service, java.util.List<String> paths) throws IOException;

    void command(String service, String line) throws IOException;

    void sendBridge(String service, JsonNode message);

    void broadcastProxies(JsonNode message);

    List<SafeFs.FileEntry> listFiles(String service, String path) throws IOException;

    byte[] readFile(String service, String path, long maxBytes) throws IOException;

    byte[] readBackupChunk(String service, String path, long offset, long size, long modified) throws IOException;

    default List<SafeFs.FileEntry> listPersistentBackup(String task, String path) throws IOException {
        throw new IOException("Node unterstützt dynamische Backups nicht");
    }

    default byte[] readPersistentBackup(String task, String path, long offset, long size, long modified) throws IOException {
        throw new IOException("Node unterstützt dynamische Backups nicht");
    }

    void writeFile(String service, String path, byte[] data) throws IOException;

    void deleteFile(String service, String path) throws IOException;

    void mkdir(String service, String path) throws IOException;

    void rename(String service, String from, String to) throws IOException;

    List<PluginInspector.PluginInfo> plugins(String service) throws IOException;

    void deleteStaticService(String service) throws IOException;
}
