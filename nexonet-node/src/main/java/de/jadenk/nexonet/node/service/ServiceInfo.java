package de.jadenk.nexonet.node.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import de.jadenk.nexonet.node.task.Environment;

import java.util.List;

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
    /** A stopped static service that waits for a manual start. */
    public volatile boolean held;
    /** Version of the NexoNet bridge on this server; empty for bridges older than 1.3.0. */
    public volatile String bridgeVersion;
    /** The bridge is older than the head – rules like Proxy-Befehle need a restart of this service. */
    public volatile boolean bridgeOutdated;
    /** Commands registered on this proxy, as its bridge reported them. */
    @JsonIgnore
    public volatile List<String> proxyCommands = List.of();
    @JsonIgnore
    public volatile ServiceSpec spec;

    public boolean proxy() {
        return environment != null && environment.proxy();
    }
}
