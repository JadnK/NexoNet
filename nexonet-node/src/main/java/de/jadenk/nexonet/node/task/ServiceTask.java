package de.jadenk.nexonet.node.task;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A task (CloudNet: "group") describes how services of one kind are started: software,
 * memory, how many are kept online, which templates are copied in and so on.
 */
public final class ServiceTask {

    public static final String NAME_PATTERN = "[A-Za-z0-9_\\-]{1,24}";
    public static final String CATEGORY_PATTERN = "[A-Za-z0-9_\\-]{1,24}";

    public String name;
    /**
     * Separates groups of servers in the panel, e.g. "Freunde" for servers hosted on the side. Empty = the main
     * network. Panel users can be limited to a category ({@code #Freunde}).
     */
    public String category = "";
    public Environment environment = Environment.PAPER;
    /** Minecraft or proxy version, e.g. {@code 1.21.4}. */
    public String version = "1.21.4";
    /** Build number or {@code latest}. */
    public String build = "latest";
    /** File name of an uploaded jar when {@link Environment#CUSTOM} is used. */
    public String customJar = "";

    public int memoryMb = 1024;
    public int minOnline = 1;
    /** -1 means unlimited. */
    public int maxOnline = 3;
    public int maxPlayers = 50;
    public int startPort = 40000;

    /** Static services keep their files between restarts; dynamic ones start fresh from templates. */
    public boolean staticServices = false;
    /**
     * Standalone servers are reachable directly from the internet with their own online mode,
     * without a proxy in front of them.
     */
    public boolean standalone = false;
    /**
     * Ranks, network bans and mutes and the global template (global-server / global-proxy). Off for servers that
     * are kept apart from the network, e.g. ones hosted for friends with their own plugins and permissions.
     */
    public boolean networkFeatures = true;
    public boolean enabled = true;
    public boolean maintenance = false;
    /** Vanilla whitelist of backend servers; NexoNet writes it on every start. Off by default. */
    public boolean whitelist = false;
    /** Players are sent to fallback services (lobbies) when they join or get kicked. */
    public boolean fallback = false;
    public int fallbackPriority = 0;

    public List<String> templates = new ArrayList<>();
    /** Dynamic tasks: files and folders kept between starts, e.g. "plugins/LuckPerms" or "world". */
    public List<String> persistentPaths = new ArrayList<>();
    /** What plugins on this task's servers may do through the plugin API, as panel grants (e.g. services.power@BedWars). */
    public List<String> apiPermissions = new ArrayList<>();
    /** Servers of this task get the network database credentials (placeholders, environment, Java API). */
    public boolean databaseAccess;
    /** {@code aikar}, {@code velocity} or {@code none}. */
    public String jvmPreset = "aikar";
    public List<String> jvmFlags = new ArrayList<>();
    public List<String> processArgs = new ArrayList<>();
    /** Id of a Java runtime or {@code auto}. */
    public String javaRuntime = "auto";
    /** Nodes allowed to run this task. Empty = any node. */
    public List<String> nodes = new ArrayList<>();
    public Map<String, String> environmentVariables = new LinkedHashMap<>();
    /** Lower numbers start first (proxies before lobbies before game servers). */
    public int startOrder = 10;

    public AutoScale autoScale = new AutoScale();
    public AutoRestart autoRestart = new AutoRestart();

    public static final class AutoRestart {
        public boolean enabled = false;
        /** Time and weekdays in the configured time zone; ISO weekdays: Monday = 1. */
        public String time = "04:00";
        public String zone = "Europe/Berlin";
        public List<Integer> days = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7));
        public int warningSeconds = 60;
        public String message = "Geplanter Server-Neustart";
        public boolean movePlayers = false;
        /** Stop, back up (static servers or the dynamic task), then start again instead of a plain restart. */
        public boolean backup = false;
    }

    public static final class AutoScale {
        public boolean enabled = false;
        /** Start another service when all running ones are at least this full (percent). */
        public int playerThreshold = 80;
        /** Stop surplus services that were empty for this long. 0 disables. */
        public int idleStopSeconds = 300;
    }

    public static ServiceTask defaults(String name, Environment environment) {
        ServiceTask task = new ServiceTask();
        task.name = name;
        task.environment = environment;
        if (environment.proxy()) {
            task.version = environment == Environment.VELOCITY ? "3.4.0-SNAPSHOT" : "latest";
            task.memoryMb = 512;
            task.maxOnline = 1;
            task.maxPlayers = 500;
            task.startPort = 25565;
            task.jvmPreset = "velocity";
            task.startOrder = 0;
            task.templates.add("global-proxy");
        } else {
            task.templates.add("global-server");
        }
        task.templates.add(name);
        return task;
    }

    /** Panel permissions a task may hand to its plugins. */
    public static final java.util.Set<String> API_GRANTS = java.util.Set.of("services.power", "services.command",
            "services.console", "services.players", "tasks.edit", "tasks.manage", "players.punish");

    static boolean isGlobalTemplate(String name) {
        return name.equals("global-server") || name.equals("global-proxy");
    }

    /**
     * Templates a new service of this task gets. The global template of its kind (global-server or global-proxy)
     * always comes first, even if the task's list lacks it – older tasks were saved without it, and then shared
     * plugins such as LuckPerms never reached their servers. A static task gets only global templates.
     */
    public List<String> effectiveTemplates() {
        List<String> out = new ArrayList<>();
        if (!networkFeatures) {
            // kept apart from the network: none of the shared plugins (LuckPerms …) of the global templates
            for (String template : templates) {
                if (!isGlobalTemplate(template) && !staticServices && !out.contains(template)) {
                    out.add(template);
                }
            }
            return out;
        }
        out.add(environment != null && environment.proxy() ? "global-proxy" : "global-server");
        for (String template : templates) {
            if ((!staticServices || isGlobalTemplate(template)) && !out.contains(template)) {
                out.add(template);
            }
        }
        return out;
    }

    public void validate() {
        if (autoRestart == null) autoRestart = new AutoRestart();
        try {
            if (autoRestart.time == null || !autoRestart.time.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
                throw new IllegalArgumentException("Neustart-Uhrzeit: HH:mm");
            java.time.ZoneId.of(autoRestart.zone);
        } catch (java.time.DateTimeException | NullPointerException e) {
            throw new IllegalArgumentException("Ungültige Zeitzone für den automatischen Neustart");
        }
        if (autoRestart.days == null || autoRestart.days.isEmpty()
                || autoRestart.days.stream().anyMatch(d -> d == null || d < 1 || d > 7))
            throw new IllegalArgumentException("Mindestens einen gültigen Wochentag auswählen");
        autoRestart.days = new ArrayList<>(new java.util.LinkedHashSet<>(autoRestart.days));
        if (autoRestart.warningSeconds < 0 || autoRestart.warningSeconds > 120)
            throw new IllegalArgumentException("Neustart-Vorwarnung: 0 bis 120 Sekunden");
        if (autoRestart.message == null || autoRestart.message.isBlank() || autoRestart.message.length() > 120
                || autoRestart.message.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Neustart-Nachricht: 1–120 Zeichen, ohne Zeilenumbrüche");
        if (name == null || !name.matches(NAME_PATTERN)) {
            throw new IllegalArgumentException("Task-Name: 1–24 Zeichen, nur Buchstaben, Zahlen, _ und -");
        }
        category = category == null ? "" : category.trim();
        if (!category.isEmpty() && !category.matches(CATEGORY_PATTERN)) {
            throw new IllegalArgumentException("Kategorie: bis 24 Zeichen, nur Buchstaben, Zahlen, _ und - (keine Leerzeichen)");
        }
        if (environment == null) {
            throw new IllegalArgumentException("Umgebung fehlt");
        }
        if (version == null || version.isBlank() || !version.matches("[A-Za-z0-9._\\-]{1,40}")) {
            throw new IllegalArgumentException("Ungültige Version");
        }
        if (build == null || build.isBlank()) {
            build = "latest";
        }
        if (!build.matches("[A-Za-z0-9._\\-]{1,40}")) {
            throw new IllegalArgumentException("Ungültiger Build");
        }
        if (environment == Environment.CUSTOM && (customJar == null || customJar.isBlank())) {
            throw new IllegalArgumentException("Für eigene Jars muss eine hochgeladene Datei gewählt werden");
        }
        if (memoryMb < 256 || memoryMb > 262_144) {
            throw new IllegalArgumentException("Arbeitsspeicher: 256 MB bis 256 GB");
        }
        if (minOnline < 0 || minOnline > 500) {
            throw new IllegalArgumentException("Mindestanzahl: 0 bis 500");
        }
        if (maxOnline != -1 && (maxOnline < 1 || maxOnline > 500)) {
            throw new IllegalArgumentException("Höchstanzahl: 1 bis 500 oder -1 für unbegrenzt");
        }
        if (maxOnline != -1 && minOnline > maxOnline) {
            throw new IllegalArgumentException("Mindestanzahl ist größer als die Höchstanzahl");
        }
        if (maxPlayers < 1 || maxPlayers > 100_000) {
            throw new IllegalArgumentException("Maximale Spieler: 1 bis 100000");
        }
        if (startPort < 1024 || startPort > 65000) {
            throw new IllegalArgumentException("Start-Port: 1024 bis 65000");
        }
        if (staticServices && maxOnline == -1) {
            throw new IllegalArgumentException("Statische Services brauchen eine feste Höchstanzahl");
        }
        if (environment.proxy() && standalone) {
            standalone = false;
        }
        if (templates == null) templates = new ArrayList<>();
        if (persistentPaths == null) persistentPaths = new ArrayList<>();
        if (apiPermissions == null) apiPermissions = new ArrayList<>();
        List<String> grants = new ArrayList<>();
        for (String grant : apiPermissions) {
            String normalized = de.jadenk.nexonet.node.auth.PermissionSet.normalize(grant == null ? "" : grant.trim());
            String key = normalized == null ? "" : normalized.split("@", 2)[0];
            if (normalized == null || !API_GRANTS.contains(key)) {
                throw new IllegalArgumentException("Dieses Recht gibt es für die Plugin-API nicht: " + grant);
            }
            if (!grants.contains(normalized)) {
                grants.add(normalized);
            }
        }
        apiPermissions = grants;
        List<String> cleanPaths = new ArrayList<>();
        for (String path : persistentPaths) {
            String clean = path == null ? "" : path.replace('\\', '/').trim();
            while (clean.startsWith("/")) {
                clean = clean.substring(1);
            }
            while (clean.endsWith("/")) {
                clean = clean.substring(0, clean.length() - 1);
            }
            if (clean.isEmpty()) {
                continue;
            }
            if (!clean.matches("[A-Za-z0-9_\\-. /]{1,200}") || clean.equals(".") || clean.contains("..")) {
                throw new IllegalArgumentException("Ungültiger dauerhafter Pfad: " + path);
            }
            if (!cleanPaths.contains(clean)) {
                cleanPaths.add(clean);
            }
        }
        if (cleanPaths.size() > 50) {
            throw new IllegalArgumentException("Höchstens 50 dauerhafte Pfade");
        }
        persistentPaths = staticServices ? new ArrayList<>() : cleanPaths;
        if (staticServices) {
            // Static servers are managed through their own files; only the global templates add plugins.
            templates.removeIf(t -> !isGlobalTemplate(t));
        }
        if (jvmFlags == null) jvmFlags = new ArrayList<>();
        if (processArgs == null) processArgs = new ArrayList<>();
        if (nodes == null) nodes = new ArrayList<>();
        if (environmentVariables == null) environmentVariables = new LinkedHashMap<>();
        if (autoScale == null) autoScale = new AutoScale();
        for (String template : templates) {
            if (!template.matches("[A-Za-z0-9_\\-]{1,32}")) {
                throw new IllegalArgumentException("Ungültiger Template-Name: " + template);
            }
        }
        for (String flag : jvmFlags) {
            if (!flag.startsWith("-")) {
                throw new IllegalArgumentException("JVM-Flags müssen mit - beginnen: " + flag);
            }
            if (flag.startsWith("-javaagent") || flag.startsWith("-agentpath") || flag.startsWith("-agentlib")) {
                throw new IllegalArgumentException("Java-Agents sind aus Sicherheitsgründen nur über Templates möglich: " + flag);
            }
        }
        for (String key : environmentVariables.keySet()) {
            // NEXONET_* is set by NexoNet itself (bridge token, service name) – except the two for the plugin API.
            boolean api = key.equals("NEXONET_API_URL") || key.equals("NEXONET_API_TOKEN");
            if (!key.matches("[A-Z_][A-Z0-9_]{0,63}") || (key.startsWith("NEXONET_") && !api)) {
                throw new IllegalArgumentException("Ungültige Umgebungsvariable: " + key);
            }
        }
        if (jvmPreset == null || !(jvmPreset.equals("aikar") || jvmPreset.equals("velocity") || jvmPreset.equals("none"))) {
            jvmPreset = environment.proxy() ? "velocity" : "aikar";
        }
        if (autoScale.playerThreshold < 10 || autoScale.playerThreshold > 100) {
            throw new IllegalArgumentException("Auto-Scale-Schwelle: 10 bis 100 %");
        }
        if (autoScale.idleStopSeconds < 0) {
            autoScale.idleStopSeconds = 0;
        }
    }
}
