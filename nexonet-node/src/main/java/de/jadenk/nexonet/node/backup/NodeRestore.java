package de.jadenk.nexonet.node.backup;

import de.jadenk.nexonet.node.cluster.ClusterServer;
import de.jadenk.nexonet.node.cluster.LocalNodeHandle;
import de.jadenk.nexonet.node.cluster.NodeHandle;
import de.jadenk.nexonet.node.cluster.RemoteNodeHandle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The steps of {@link DirectorySwap} on any node: directly on the head, by RPC on a worker. A worker fetches the
 * archive for {@code prepare} through a one-time download token from the cluster port.
 *
 * <p>{@code kind} is {@code persistent} (dauerhafte Dateien of a task) or {@code static} (files of a static service).
 */
public final class NodeRestore {

    private final ClusterServer cluster;

    public NodeRestore(ClusterServer cluster) {
        this.cluster = cluster;
    }

    public void prepare(NodeHandle node, String kind, String name, String id, Path archive) throws IOException {
        if (node instanceof LocalNodeHandle local) {
            local.host().prepareRestore(kind, name, id, archive);
        } else if (node instanceof RemoteNodeHandle remote) {
            if (cluster == null) {
                throw new IOException("Cluster-Port ist nicht aktiv – Worker-Daten lassen sich nicht übertragen");
            }
            cluster.withBackupDownload(node.name(), Files.newInputStream(archive),
                    token -> remote.restoreStep("prepare", kind, name, id, token));
        } else {
            throw new IOException("Unbekannter Node-Typ: " + node.name());
        }
    }

    /** @return where the former content lies on that node ("" when there was none) */
    public String commit(NodeHandle node, String kind, String name, String id) throws IOException {
        if (node instanceof LocalNodeHandle local) {
            return local.host().commitRestore(kind, name, id);
        }
        return remote(node).restoreStep("commit", kind, name, id, null).path("previous").asText("");
    }

    public void finish(NodeHandle node, String kind, String name, String id) throws IOException {
        if (node instanceof LocalNodeHandle local) {
            local.host().finishRestore(kind, name, id);
        } else {
            remote(node).restoreStep("finish", kind, name, id, null);
        }
    }

    public void rollback(NodeHandle node, String kind, String name, String id) throws IOException {
        if (node instanceof LocalNodeHandle local) {
            local.host().rollbackRestore(kind, name, id);
        } else {
            remote(node).restoreStep("rollback", kind, name, id, null);
        }
    }

    public void discard(NodeHandle node, String kind, String name, String id) throws IOException {
        if (node instanceof LocalNodeHandle local) {
            local.host().discardRestore(kind, name, id);
        } else {
            remote(node).restoreStep("discard", kind, name, id, null);
        }
    }

    private static RemoteNodeHandle remote(NodeHandle node) throws IOException {
        if (node instanceof RemoteNodeHandle remote) {
            return remote;
        }
        throw new IOException("Unbekannter Node-Typ: " + node.name());
    }
}
