package de.jadenk.nexonet.node.software;

/** Server software NexoNet can download (or build) on its own. */
public enum SoftwareType {

    PAPER("Paper", "Schneller Spigot-Fork, Standard für die meisten Server", false),
    PURPUR("Purpur", "Paper-Fork mit vielen Gameplay-Optionen", false),
    FOLIA("Folia", "Paper mit Multithreading über Regionen, für sehr große Server", false),
    SPIGOT("Spigot", "Wird lokal mit BuildTools aus den Quellen gebaut (dauert einige Minuten)", false),
    FABRIC("Fabric", "Mod-Loader für Vanilla-nahe Server, ohne Bridge-Plugin", false),
    VELOCITY("Velocity", "Moderner Proxy, empfohlen", true),
    BUNGEECORD("BungeeCord", "Klassischer Proxy von SpigotMC", true),
    CUSTOM("Eigene Jar", "Hochgeladene Server-Jar", false);

    private final String displayName;
    private final String description;
    private final boolean proxy;

    SoftwareType(String displayName, String description, boolean proxy) {
        this.displayName = displayName;
        this.description = description;
        this.proxy = proxy;
    }

    public String displayName() {
        return displayName;
    }

    public String description() {
        return description;
    }

    public boolean proxy() {
        return proxy;
    }

    public String folder() {
        return name().toLowerCase();
    }
}
