package de.jadenk.nexonet.node.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import de.jadenk.nexonet.node.task.Environment;

import java.util.List;
import java.util.Map;

/** The head node's live view of one service, as shown in the panel. */
public final class ServiceInfo {

    public record PlayerInfo(String uuid, String name, String server) {
    }

    public String name;
    public String task;
    public String node;
    public Environment environment;
    public volatile ServiceState state = ServiceState.PREPARING;
    public volatile String host;
    public volatile int port;
    public volatile long pid;
    public int memoryMb;
    public boolean staticService;
    public boolean standalone;
    /** Game server outside the network: runs without bridge, so no players, TPS or plugin API in the panel. */
    public boolean noBridge;
    public String version;
    public volatile String build;

    public volatile int onlinePlayers;
    public volatile int maxPlayers;
    public volatile List<PlayerInfo> players = List.of();
    public volatile Double tps;
    public volatile Double mspt;
    public volatile long heapUsed;
    public volatile long heapMax;
    public volatile double cpu;
    public volatile long rss;

    public volatile boolean bridgeConnected;
    public volatile long createdAt = System.currentTimeMillis();
    public volatile long startedAt;
    public volatile long lastPlayerSeen = System.currentTimeMillis();
    public volatile String message;
    public volatile Integer exitCode;

    @JsonIgnore
    public volatile String bridgeToken;
    /** Set by plugins through the API (e.g. state=WAITING, map=Castle); visible to all plugins and the panel. */
    public final Map<String, String> properties = new java.util.concurrent.ConcurrentHashMap<>();
    /** A plugin on this server listens to API events. */
    @JsonIgnore
    public volatile boolean apiSubscribed;
    /** Extra settings this service was started with – kept for a restart. */
    @JsonIgnore
    public volatile ServiceManager.Overrides overrides;
    /** A stopped static service that waits for a manual start. */
    public volatile boolean held;
    /** Version of the NexoNet bridge on this server; empty for bridges older than 1.3.0. */
    public volatile String bridgeVersion;
    /** The bridge is older than the head – rules like Proxy-Befehle need a restart of this service. */
    public volatile boolean bridgeOutdated;
    @JsonIgnore
    public volatile boolean coordinatedEvacuation;
    /** Commands registered on this proxy, as its bridge reported them. */
    @JsonIgnore
    public volatile List<String> proxyCommands = List.of();
    @JsonIgnore
    public volatile ServiceSpec spec;

    public boolean proxy() {
        return environment != null && environment.proxy();
    }
}
