package de.jadenk.nexonet.node.task;

import de.jadenk.nexonet.node.software.SoftwareType;

/** The kind of server a task runs. Decides which software is downloaded and how it is configured. */
public enum Environment {

    PAPER("Paper", SoftwareType.PAPER, false, true, "stop"),
    PURPUR("Purpur", SoftwareType.PURPUR, false, true, "stop"),
    FOLIA("Folia", SoftwareType.FOLIA, false, true, "stop"),
    SPIGOT("Spigot", SoftwareType.SPIGOT, false, true, "stop"),
    FABRIC("Fabric", SoftwareType.FABRIC, false, false, "stop"),
    VELOCITY("Velocity", SoftwareType.VELOCITY, true, true, "shutdown"),
    BUNGEECORD("BungeeCord", SoftwareType.BUNGEECORD, true, true, "end"),
    CUSTOM("Eigene Jar", SoftwareType.CUSTOM, false, false, "stop");

    private final String displayName;
    private final SoftwareType software;
    private final boolean proxy;
    private final boolean bridge;
    private final String stopCommand;

    Environment(String displayName, SoftwareType software, boolean proxy, boolean bridge, String stopCommand) {
        this.displayName = displayName;
        this.software = software;
        this.proxy = proxy;
        this.bridge = bridge;
        this.stopCommand = stopCommand;
    }

    public String displayName() {
        return displayName;
    }

    public SoftwareType software() {
        return software;
    }

    public boolean proxy() {
        return proxy;
    }

    /** Whether the NexoNet bridge plugin can be installed (Bukkit, Velocity or Bungee plugin API). */
    public boolean bridge() {
        return bridge;
    }

    public String stopCommand() {
        return stopCommand;
    }

    /** Paper-based servers understand Velocity modern forwarding natively. */
    public boolean supportsModernForwarding() {
        return this == PAPER || this == PURPUR || this == FOLIA;
    }

    public boolean usesNogui() {
        return !proxy && this != CUSTOM;
    }
}
