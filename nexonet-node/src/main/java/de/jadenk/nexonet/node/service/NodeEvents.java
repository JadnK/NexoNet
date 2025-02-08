package de.jadenk.nexonet.node.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * Callbacks from a node's local services and bridge connections. On the head node they go
 * straight to the {@link ServiceManager}; on a worker they are forwarded over the cluster link.
 */
public interface NodeEvents {

    record ServiceUpdate(String service, ServiceState state, int port, long pid, Integer exitCode, String message) {
    }

    void serviceState(String node, ServiceUpdate update);

    void serviceLog(String node, String service, List<String> lines);

    void serviceStats(String node, String service, double cpu, long rss);

    void bridgeConnected(String node, String service);

    void bridgeDisconnected(String node, String service);

    void bridgeMessage(String node, String service, JsonNode message);
}
