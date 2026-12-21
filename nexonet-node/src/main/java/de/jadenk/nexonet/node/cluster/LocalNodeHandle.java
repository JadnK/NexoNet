package de.jadenk.nexonet.node.cluster;

import com.fasterxml.jackson.databind.JsonNode;
import de.jadenk.nexonet.node.bridge.BridgeServer;
import de.jadenk.nexonet.node.service.LocalServiceHost;
import de.jadenk.nexonet.node.service.PluginInspector;
import de.jadenk.nexonet.node.service.ServiceSpec;
import de.jadenk.nexonet.node.util.SafeFs;

import java.io.IOException;
import java.util.List;

/** The head node itself, when it also runs services. */
public final class LocalNodeHandle implements NodeHandle {

    private final String name;
    private final LocalServiceHost host;
    private final BridgeServer bridge;
    private final String address;

    public LocalNodeHandle(String name, LocalServiceHost host, BridgeServer bridge, String address) {
        this.name = name;
        this.host = host;
        this.bridge = bridge;
        this.address = address;
    }

    public LocalServiceHost host() {
        return host;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public boolean local() {
        return true;
    }

    @Override
    public boolean connected() {
        return true;
    }

    @Override
    public NodeStats stats() {
        return host.stats(address);
    }

    @Override
    public void startService(ServiceSpec spec) throws IOException {
        host.start(spec);
    }

    @Override
    public void stopService(String service) {
        host.stop(service);
    }

    @Override
    public void killService(String service) {
        host.kill(service);
    }

    @Override
    public void updatePersistentPaths(String service, java.util.List<String> paths) {
        host.updatePersistentPaths(service, paths);
    }

    @Override
    public void command(String service, String line) throws IOException {
        if (!host.command(service, line)) {
            throw new IOException("Service nimmt gerade keine Befehle an");
        }
    }

    @Override
    public void sendBridge(String service, JsonNode message) {
        bridge.send(service, message);
    }

    @Override
    public void broadcastProxies(JsonNode message) {
        bridge.broadcastProxies(message);
    }

    @Override
    public List<SafeFs.FileEntry> listFiles(String service, String path) throws IOException {
        return host.files(service).list(path);
    }

    @Override
    public byte[] readFile(String service, String path, long maxBytes) throws IOException {
        return host.files(service).read(path, maxBytes);
    }

    @Override
    public byte[] readBackupChunk(String service, String path, long offset, long size, long modified) throws IOException {
        return de.jadenk.nexonet.node.backup.BackupChunkReader.read(host.files(service), path, offset, size, modified);
    }

    @Override
    public List<SafeFs.FileEntry> listPersistentBackup(String task, String path) throws IOException {
        return host.listPersistentBackup(task, path);
    }

    @Override
    public byte[] readPersistentBackup(String task, String path, long offset, long size, long modified) throws IOException {
        return host.readPersistentBackup(task, path, offset, size, modified);
    }

    @Override
    public void writeFile(String service, String path, byte[] data) throws IOException {
        host.files(service).write(path, data);
    }

    @Override
    public void deleteFile(String service, String path) throws IOException {
        host.files(service).delete(path);
    }

    @Override
    public void mkdir(String service, String path) throws IOException {
        host.files(service).mkdir(path);
    }

    @Override
    public void rename(String service, String from, String to) throws IOException {
        host.files(service).rename(from, to);
    }

    @Override
    public List<PluginInspector.PluginInfo> plugins(String service) throws IOException {
        return host.plugins(service);
    }

    @Override
    public void deleteStaticService(String service) throws IOException {
        host.deleteStatic(service);
    }
}
