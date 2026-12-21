package de.jadenk.nexonet.protocol;

/**
 * Shared constants for the channel between a NexoNet node and the bridge plugin
 * running inside each service. Messages are JSON objects with a {@code t} (type) field.
 *
 * <p>The bridge channel is deliberately narrow: a service can only report its own state
 * and, if it is a proxy, receive the list of backend servers. It can never call the
 * management API that the web panel uses.
 */
public final class Protocol {

    public static final int VERSION = 1;

    /* Environment variables passed to every service process. */
    public static final String ENV_SERVICE = "NEXONET_SERVICE";
    public static final String ENV_TASK = "NEXONET_TASK";
    public static final String ENV_TOKEN = "NEXONET_TOKEN";
    public static final String ENV_BRIDGE_URL = "NEXONET_BRIDGE_URL";
    public static final String ENV_GUARD_TOKEN = "NEXONET_GUARD_TOKEN";
    public static final String ENV_NODE = "NEXONET_NODE";

    /** Login property used to authenticate BungeeCord handshakes on backend servers. */
    public static final String GUARD_PROPERTY = "nexonet-guard";

    /* In-game permissions checked by the proxy bridges. */
    public static final String PERM_MAINTENANCE_BYPASS = "nexonet.maintenance.bypass";
    public static final String PERM_FULL_BYPASS = "nexonet.full.bypass";
    public static final String PERM_HUB_COMMAND = "nexonet.command.hub";
    /** Proxy commands set to "only with permission" need {@code nexonet.command.<name>}. */
    public static final String PERM_COMMAND_PREFIX = "nexonet.command.";

    /* Message types: bridge -> node */
    public static final String HELLO = "hello";
    public static final String READY = "ready";
    public static final String PLAYERS = "players";
    public static final String METRICS = "metrics";
    public static final String PONG = "pong";
    /** A rank or player rank was changed in game (/lp) – only ever becomes a pending change. */
    public static final String PERM_CHANGE = "perm_change";
    /** Whether LuckPerms runs on this service, and which version. */
    public static final String PERM_STATUS = "perm_status";
    /** Commands registered on a proxy, so the panel can offer them as rules. */
    public static final String PROXY_COMMANDS = "proxy_commands";
    /** Head → bridges: active bans (enforced by proxies) and mutes (enforced by servers). */
    public static final String PUNISHMENTS = "punishments";
    /** Bridge → head: a call of the plugin API ({@code id}, {@code op}, {@code args}). */
    public static final String API_REQUEST = "api";
    /** Head → bridge: answer to {@link #API_REQUEST} ({@code id}, {@code ok}, {@code data} or {@code error}). */
    public static final String API_RESULT = "api_result";
    /** Head → bridge: current services for plugins that listen to events ({@code services}). */
    public static final String API_EVENT = "api_event";

    /* Ranks: node -> bridge, full state of all ranks and player ranks. */
    public static final String PERM_SYNC = "perm_sync";
    /** LuckPerms contexts the bridge provides, so permissions can be limited to a task or service. */
    public static final String CONTEXT_TASK = "nexonet-task";
    public static final String CONTEXT_SERVICE = "nexonet-service";

    /* Message types: node -> bridge */
    public static final String WELCOME = "welcome";
    public static final String SERVICES = "services";
    public static final String SERVICE_UPDATE = "service_update";
    public static final String SERVICE_REMOVE = "service_remove";
    public static final String NETWORK = "network";
    public static final String CONNECT_PLAYER = "connect_player";
    public static final String EVACUATE_SERVICE = "evacuate_service";
    public static final String EVACUATE_RESULT = "evacuate_result";
    public static final String KICK_PLAYER = "kick_player";
    public static final String BROADCAST = "broadcast";
    /** NexoNet restarts soon: {@code seconds} until then, {@code reason} for the players. Servers show a countdown. */
    public static final String RESTART_NOTICE = "restart_notice";
    /** Proxy → head: {@code /dc-verify CODE} of a player (uuid, name, code). */
    public static final String DISCORD_VERIFY = "discord_verify";
    /** Head → proxy: text for the player after {@code /dc-verify} (uuid, message). */
    public static final String DISCORD_RESULT = "discord_result";
    public static final String PING = "ping";
    public static final String ERROR = "error";

    /* Service states as reported to proxies. */
    public static final String STATE_RUNNING = "RUNNING";

    private Protocol() {
    }

    /** Returns the environment variable or {@code null} when unset or blank. */
    public static String env(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            value = System.getProperty(name.toLowerCase().replace('_', '.'));
        }
        return value == null || value.isBlank() ? null : value;
    }
}
