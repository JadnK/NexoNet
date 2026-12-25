package de.jadenk.nexonet.node.service;

import de.jadenk.nexonet.node.task.Environment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything a node needs to start one service. Created by the head node from a task and sent
 * to the node that runs the service.
 */
public final class ServiceSpec {

    public String name;
    public String task;
    public Environment environment;
    public String version;
    public String build;
    public String customJar;
    public int memoryMb;
    public int preferredPort;
    public int maxPlayers;
    public boolean staticService;
    public boolean standalone;
    /**
     * Part of the network: global templates, ranks, bans. Off (servers in their own tab, e.g. for friends):
     * neither the NexoNet bridge nor LuckPerms is put on the server.
     */
    public boolean networkFeatures = true;

    /** Game server outside the network: gets no bridge and no LuckPerms. Proxies keep the bridge for their server list. */
    public boolean apartFromNetwork() {
        return !networkFeatures && environment != null && !environment.proxy();
    }
    public boolean whitelist;
    public List<String> templates = new ArrayList<>();
    /** Dynamic services: paths restored before start and saved after stop. */
    public volatile List<String> persistentPaths = new ArrayList<>();
    public String jvmPreset;
    public List<String> jvmFlags = new ArrayList<>();
    public List<String> processArgs = new ArrayList<>();
    public String javaRuntime;
    /** VELOCITY or BUNGEECORD – how the network's proxies forward player data. */
    public String proxyType;
    public String forwardingSecret;
    public String guardToken;
    /** Secret the bridge plugin of this service authenticates with. Valid for this service only. */
    public String bridgeToken;
    public boolean eulaAccepted;
    public Map<String, String> env = new LinkedHashMap<>();
    /** %nexonet_db_…% values for config files; empty if the task has no database access. */
    public Map<String, String> placeholders = new LinkedHashMap<>();
    /** Network database for LuckPerms' storage (Ränge → LuckPerms auf Netzwerk-DB); empty = leave LuckPerms alone. */
    public Map<String, String> luckpermsStorage = new LinkedHashMap<>();
}
