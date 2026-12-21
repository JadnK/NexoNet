package de.jadenk.nexonet.node.config;

import de.jadenk.nexonet.node.util.Json;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Local configuration of a node, stored as {@code config.json} in the data directory.
 * Everything that is shared across the cluster (tasks, users, settings) lives in the head
 * node's database instead.
 */
public final class NodeConfig {

    public enum Role { HEAD, WORKER }

    public String nodeName = "node-1";
    public Role role = Role.HEAD;
    public Web web = new Web();
    public Network network = new Network();
    public Cluster cluster = new Cluster();
    public Resources resources = new Resources();
    public Services services = new Services();
    /** Additional Java installations that were added by hand. Auto-detected ones are not stored. */
    public List<String> javaPaths = new ArrayList<>();

    public static final class Web {
        public String host = "0.0.0.0";
        public int port = 8080;
        /** Set when the panel runs behind a reverse proxy that sets X-Forwarded-For. */
        public boolean trustForwardedHeaders = false;
        /** Mark session cookies as Secure. Enable when the panel is only reachable via HTTPS. */
        public boolean secureCookies = false;
    }

    public static final class Network {
        /** Address proxies (and standalone servers) bind to. */
        public String publicHost = "0.0.0.0";
        /**
         * Address backend servers bind to and that proxies use to reach them. Keep this on
         * 127.0.0.1 for a single machine, or use a private network address in a cluster.
         * Never put a public address here: backends run in offline mode behind the proxy.
         */
        public String internalHost = "127.0.0.1";
        /** Loopback port of the bridge channel that services report to. */
        public int bridgePort = 2550;
    }

    public static final class Cluster {
        public String bindHost = "0.0.0.0";
        public int port = 2560;
        /** Worker only: wss://host:port of the head node. */
        public String headAddress = "";
        /** Explicit opt-in for unencrypted transport through an independently protected network. */
        public boolean allowInsecureTransport = false;
        /** Worker only: secret issued by the head node when the node was added. */
        public String secret = "";
    }

    public static final class Resources {
        /** Memory that services on this node may use in total. */
        public int maxMemoryMb = defaultMemory();
        public int maxServices = 64;
        /** Whether this node runs services at all (a head node can be panel-only). */
        public boolean hostServices = true;
    }

    public static final class Services {
        /**
         * Linux only: run service processes as this system user (via sudo) so plugins on a
         * sub-server cannot read the node database, config or templates. See docs/hardening.md.
         */
        public String runAsUser = "";
        public int stopTimeoutSeconds = 30;
        public int consoleBufferLines = 2000;
        public boolean keepCrashLogs = true;
        /** Download a matching Eclipse Temurin when a server needs a Java version that is not installed. */
        public boolean autoDownloadJava = true;
    }

    private static int defaultMemory() {
        try {
            var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
            long total = os.getTotalMemorySize() / (1024 * 1024);
            return (int) Math.max(1024, total - 1536);
        } catch (Throwable t) {
            return 4096;
        }
    }

    public static NodeConfig load(Path file) throws IOException {
        if (!Files.exists(file)) {
            NodeConfig config = new NodeConfig();
            config.save(file);
            return config;
        }
        NodeConfig config = Json.read(Files.readString(file), NodeConfig.class);
        if (config.web == null) config.web = new Web();
        if (config.network == null) config.network = new Network();
        if (config.cluster == null) config.cluster = new Cluster();
        if (config.resources == null) config.resources = new Resources();
        if (config.services == null) config.services = new Services();
        if (config.javaPaths == null) config.javaPaths = new ArrayList<>();
        return config;
    }

    public synchronized void save(Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, Json.pretty(this));
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /** Host that proxies on the same machine use to reach backends on this node. */
    public String advertisedInternalHost() {
        String host = network.internalHost;
        return host == null || host.isBlank() || host.equals("0.0.0.0") ? "127.0.0.1" : host;
    }
}
