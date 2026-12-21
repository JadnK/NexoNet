package de.jadenk.nexonet.bridge.bungee;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.jadenk.nexonet.bridge.BridgeClient;
import de.jadenk.nexonet.bridge.BridgeTransport;
import de.jadenk.nexonet.bridge.Punishments;
import de.jadenk.nexonet.bridge.ServiceDirectory;
import de.jadenk.nexonet.bridge.Text;
import de.jadenk.nexonet.protocol.Protocol;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.ServerPing;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.event.ChatEvent;
import net.md_5.bungee.api.event.LoginEvent;
import net.md_5.bungee.api.event.TabCompleteEvent;
import net.md_5.bungee.api.event.PostLoginEvent;
import net.md_5.bungee.api.event.ProxyPingEvent;
import net.md_5.bungee.api.event.ServerConnectEvent;
import net.md_5.bungee.api.event.ServerKickEvent;
import net.md_5.bungee.api.plugin.Command;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.event.EventHandler;
import net.md_5.bungee.event.EventPriority;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * BungeeCord side of the bridge. Besides registering servers it attaches the NexoNet guard
 * token to every login, so backends can tell real proxy connections from spoofed ones.
 */
public final class BungeeBridge extends Plugin implements Listener, BridgeClient.Handler, ServiceDirectory.Registry {

    private final Set<String> registered = ConcurrentHashMap.newKeySet();
    private final ServiceDirectory directory = new ServiceDirectory(this);
    private final Punishments punishments = new Punishments();
    private BridgeTransport api;
    private BridgeClient client;
    private de.jadenk.nexonet.bridge.ranks.Ranks ranks;
    private String guardToken;
    private volatile boolean guardWarned;

    private static BaseComponent text(String mini) {
        return TextComponent.fromLegacy(Text.legacy(mini));
    }

    @Override
    public void onEnable() {
        directory.onChange(this::enforceMaintenance);
        guardToken = Protocol.env(Protocol.ENV_GUARD_TOKEN);
        client = BridgeClient.fromEnvironment(new BridgeClient.Log() {
            @Override
            public void info(String message) {
                getLogger().info(message);
            }

            @Override
            public void warn(String message) {
                getLogger().warning(message);
            }
        }, this);
        if (client == null) {
            getLogger().info("Nicht von NexoNet gestartet – Bridge bleibt inaktiv.");
            return;
        }
        getProxy().getPluginManager().registerListener(this, this);
        getProxy().getPluginManager().registerCommand(this, new Command("hub", null, "lobby", "l") {
            @Override
            public void execute(CommandSender sender, String[] args) {
                if (!(sender instanceof ProxiedPlayer player)) {
                    return;
                }
                String current = player.getServer() == null ? "" : player.getServer().getInfo().getName();
                if (directory.get(current).map(ServiceDirectory.Entry::fallback).orElse(false)) {
                    player.sendMessage(text("<gray>Du bist bereits in einer Lobby."));
                    return;
                }
                Optional<ServerInfo> lobby = fallback(player, Set.of(current));
                if (lobby.isPresent()) {
                    player.connect(lobby.get());
                } else {
                    player.sendMessage(text(directory.text("noFallbackKick", "<red>Keine Lobby erreichbar.")));
                }
            }
        });
        getProxy().getPluginManager().registerCommand(this, new Command("dc-verify") {
            @Override
            public void execute(CommandSender sender, String[] args) {
                if (!(sender instanceof ProxiedPlayer player)) {
                    return;
                }
                if (!directory.flag("discord", false)) {
                    player.sendMessage(text("<red>Die Discord-Verknüpfung ist nicht eingerichtet."));
                    return;
                }
                JsonObject request = BridgeClient.message(Protocol.DISCORD_VERIFY);
                request.addProperty("uuid", player.getUniqueId().toString());
                request.addProperty("name", player.getName());
                request.addProperty("code", args.length == 0 ? "" : args[0]);
                client.send(request);
            }
        });
        ranks = de.jadenk.nexonet.bridge.ranks.Ranks.create(this, client, new BridgeClient.Log() {
            @Override
            public void info(String message) {
                getLogger().info(message);
            }

            @Override
            public void warn(String message) {
                getLogger().warning(message);
            }
        }, getProxy().getPluginManager().getPlugin("LuckPerms") != null);
        client.start();
        // Plugins on this server reach NexoNet through the bridge: NexoNetApi.get()
        api = new BridgeTransport(client, () -> false);
        api.register();
        client.scheduler().scheduleAtFixedRate(this::reportPlayers, 2, 3, TimeUnit.SECONDS);
        client.scheduler().scheduleAtFixedRate(this::reportMetrics, 5, 10, TimeUnit.SECONDS);
    }

    @Override
    public void onDisable() {
        if (ranks != null) {
            ranks.close();
        }
        if (api != null) {
            api.unregister();
        }
        if (client != null) {
            client.stop();
        }
    }

    /* ---------------------------------------------------------------- registry */

    @Override
    public void register(ServiceDirectory.Entry entry) {
        ProxyServer bungee = getProxy();
        ServerInfo info = bungee.constructServerInfo(entry.name(), new InetSocketAddress(entry.host(), entry.port()),
                entry.name(), false);
        // The server map of BungeeCord's config is live; this is how proxies add servers at runtime.
        bungee.getServers().put(entry.name(), info);
        registered.add(entry.name());
        getLogger().info("Server " + entry.name() + " angemeldet (" + entry.host() + ":" + entry.port() + ")");
    }

    @Override
    public void unregister(String name) {
        if (registered.remove(name)) {
            getProxy().getServers().remove(name);
            getLogger().info("Server " + name + " abgemeldet");
        }
    }

    /**
     * Maintenance switched on: players without {@code nexonet.maintenance.bypass} leave right away –
     * network maintenance kicks them, maintenance of a task sends them from its servers to a lobby.
     */
    private void enforceMaintenance() {
        if (client == null) {
            return;
        }
        boolean network = directory.maintenance();
        for (ProxiedPlayer player : getProxy().getPlayers()) {
            if (player.hasPermission(Protocol.PERM_MAINTENANCE_BYPASS)) {
                continue;
            }
            if (network) {
                player.disconnect(text(directory.text("maintenanceKick", "<red>Wartungsarbeiten")));
                continue;
            }
            if (player.getServer() == null) {
                continue;
            }
            String name = player.getServer().getInfo().getName();
            if (directory.get(name).filter(ServiceDirectory.Entry::maintenance).isEmpty()) {
                continue;
            }
            Optional<ServerInfo> lobby = fallback(player, Set.of(name));
            if (lobby.isPresent()) {
                player.connect(lobby.get());
                player.sendMessage(text("<yellow>" + name + " ist jetzt in Wartung – du wurdest in die Lobby geschickt."));
            } else {
                player.disconnect(text("<red>" + name + " ist gerade in Wartung, und keine andere Lobby ist frei."));
            }
        }
    }

    private Optional<ServerInfo> fallback(ProxiedPlayer player, Set<String> exclude) {
        boolean bypass = player != null && player.hasPermission(Protocol.PERM_MAINTENANCE_BYPASS);
        return directory.fallback(exclude, bypass, entry -> getProxy().getServerInfo(entry.name()) != null)
                .map(entry -> getProxy().getServerInfo(entry.name()));
    }

    private void evacuate(JsonObject message) {
        if (message.has("reservation")) {
            evacuateAssigned(message);
            return;
        }
        String source = BridgeClient.string(message, "source", "");
        if (source.isBlank()) return;
        Set<String> excluded = ServiceDirectory.evacuationExclusions(message);
        Map<String, Integer> assigned = new HashMap<>();
        for (ProxiedPlayer player : getProxy().getPlayers()) {
            if (player.getServer() == null || !player.getServer().getInfo().getName().equalsIgnoreCase(source)) continue;
            var lobby = directory.evacuationLobby(excluded, assigned, e -> getProxy().getServerInfo(e.name()) != null);
            if (lobby.isEmpty()) {
                getLogger().warning("Keine freie Lobby für " + player.getName() + " vor Neustart von " + source);
                continue;
            }
            String destination = lobby.get().name();
            assigned.merge(destination, 1, Integer::sum);
            ServerInfo server = getProxy().getServerInfo(destination);
            if (server != null) player.connect(server, (success, error) -> {
                if (!Boolean.TRUE.equals(success) || error != null) {
                    getLogger().warning("Lobby-Wechsel für " + player.getName() + " vor Neustart von " + source + " fehlgeschlagen");
                } else {
                    player.sendMessage(text("<yellow>Dein Server startet neu. Du wurdest in eine Lobby verschoben."));
                }
            });
        }
    }

    private void evacuateAssigned(JsonObject message) {
        String reservation = BridgeClient.string(message, "reservation", "");
        String source = BridgeClient.string(message, "source", "");
        String target = BridgeClient.string(message, "target", "");
        var player = player(message);
        ServerInfo server = getProxy().getServerInfo(target);
        boolean validTarget = directory.get(target).map(entry -> entry.fallback() && !entry.maintenance()
                && !entry.name().equalsIgnoreCase(source)).orElse(false);
        if (reservation.isBlank() || player.isEmpty() || server == null || !validTarget
                || player.get().getServer() == null || !player.get().getServer().getInfo().getName().equalsIgnoreCase(source)) {
            client.evacuationResult(reservation, false);
            return;
        }
        player.get().connect(server, (success, error) -> {
            boolean moved = Boolean.TRUE.equals(success) && error == null;
            client.evacuationResult(reservation, moved);
            if (moved) player.get().sendMessage(text("<yellow>Dein Server startet neu. Du wurdest in eine Lobby verschoben."));
            else getLogger().warning("Lobby-Wechsel für " + player.get().getName() + " vor Neustart von " + source + " fehlgeschlagen");
        });
    }

    /* ---------------------------------------------------------------- events */

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLogin(LoginEvent event) {
        if (guardToken != null && !event.isCancelled()) {
            attachGuardToken(event);
        }
    }

    /** Adds the guard token as a profile property. Uses reflection because LoginResult is internal API. */
    private void attachGuardToken(LoginEvent event) {
        try {
            Object connection = event.getConnection();
            Method getProfile = connection.getClass().getMethod("getLoginProfile");
            Object profile = getProfile.invoke(connection);
            Method getProperties;
            if (profile == null) {
                Class<?> resultClass = Class.forName("net.md_5.bungee.connection.LoginResult");
                getProperties = resultClass.getMethod("getProperties");
                Object empty = Array.newInstance(getProperties.getReturnType().getComponentType(), 0);
                UUID uuid = event.getConnection().getUniqueId();
                profile = resultClass.getConstructor(String.class, String.class, getProperties.getReturnType())
                        .newInstance(uuid.toString().replace("-", ""), event.getConnection().getName(), empty);
                Field field = connection.getClass().getDeclaredField("loginProfile");
                field.setAccessible(true);
                field.set(connection, profile);
            } else {
                getProperties = profile.getClass().getMethod("getProperties");
            }
            Object[] properties = (Object[]) getProperties.invoke(profile);
            Class<?> propertyClass = getProperties.getReturnType().getComponentType();
            Object guard = propertyClass.getConstructor(String.class, String.class, String.class)
                    .newInstance(Protocol.GUARD_PROPERTY, guardToken, "");
            Object updated = Array.newInstance(propertyClass, (properties == null ? 0 : properties.length) + 1);
            if (properties != null) {
                System.arraycopy(properties, 0, updated, 0, properties.length);
            }
            Array.set(updated, Array.getLength(updated) - 1, guard);
            profile.getClass().getMethod("setProperties", getProperties.getReturnType()).invoke(profile, updated);
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!guardWarned) {
                guardWarned = true;
                getLogger().warning("Guard-Token konnte nicht angehängt werden (" + e + "). Backends lehnen Spieler ab – "
                        + "bitte BungeeCord aktualisieren oder Velocity nutzen.");
            }
        }
    }

    @EventHandler
    public void onPostLogin(PostLoginEvent event) {
        ProxiedPlayer player = event.getPlayer();
        Optional<Punishments.Entry> ban = punishments.ban(player.getUniqueId());
        if (ban.isPresent()) {
            player.disconnect(text(Punishments.banScreen(ban.get())));
            return;
        }
        if (directory.maintenance() && !player.hasPermission(Protocol.PERM_MAINTENANCE_BYPASS)) {
            player.disconnect(text(directory.text("maintenanceKick", "<red>Wartungsarbeiten")));
            return;
        }
        int max = directory.number("maxPlayers", Integer.MAX_VALUE);
        if (directory.flag("globalPlayerCount", true) && directory.onlinePlayers() > max
                && !player.hasPermission(Protocol.PERM_FULL_BYPASS)) {
            player.disconnect(text(directory.text("fullKick", "<red>Das Netzwerk ist voll.")));
        }
    }

    @EventHandler
    public void onServerConnect(ServerConnectEvent event) {
        ProxiedPlayer player = event.getPlayer();
        if (event.getReason() == ServerConnectEvent.Reason.JOIN_PROXY || event.getTarget().getName().equals("nexonet-fallback")) {
            Optional<ServerInfo> lobby = fallback(player, Set.of());
            if (lobby.isPresent()) {
                event.setTarget(lobby.get());
            } else {
                event.setCancelled(true);
                player.disconnect(text(directory.text("noFallbackKick", "<red>Keine Lobby erreichbar.")));
            }
            return;
        }
        Optional<ServiceDirectory.Entry> entry = directory.get(event.getTarget().getName());
        if (entry.isPresent() && entry.get().maintenance() && !player.hasPermission(Protocol.PERM_MAINTENANCE_BYPASS)) {
            event.setCancelled(true);
            player.sendMessage(text("<red>" + entry.get().name() + " ist gerade in Wartung."));
        }
    }

    @EventHandler
    public void onKick(ServerKickEvent event) {
        String from = event.getKickedFrom().getName();
        Optional<ServerInfo> lobby = fallback(event.getPlayer(), Set.of(from));
        if (lobby.isPresent()) {
            event.setCancelServer(lobby.get());
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPing(ProxyPingEvent event) {
        if (client == null || !client.connected()) {
            return;
        }
        ServerPing ping = event.getResponse();
        boolean maintenance = directory.maintenance();
        String motd = maintenance ? directory.text("maintenanceMotd", "<red>Wartung")
                : directory.text("motd", "") + (directory.text("motd2", "").isBlank() ? "" : "\n" + directory.text("motd2", ""));
        if (!motd.isBlank()) {
            ping.setDescriptionComponent(text(motd));
        }
        if (directory.flag("globalPlayerCount", true) && ping.getPlayers() != null) {
            ping.getPlayers().setOnline(directory.onlinePlayers());
            ping.getPlayers().setMax(directory.number("maxPlayers", ping.getPlayers().getMax()));
        }
        if (maintenance) {
            ping.setVersion(new ServerPing.Protocol("Wartung", -1));
        }
        event.setResponse(ping);
    }

    /* ---------------------------------------------------------------- reports */

    private void reportPlayers() {
        if (client == null || !client.connected()) {
            return;
        }
        JsonObject message = BridgeClient.message(Protocol.PLAYERS);
        message.addProperty("online", getProxy().getOnlineCount());
        JsonArray list = new JsonArray();
        for (ProxiedPlayer player : getProxy().getPlayers()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("u", player.getUniqueId().toString());
            entry.addProperty("n", player.getName());
            if (player.getServer() != null) {
                entry.addProperty("s", player.getServer().getInfo().getName());
            }
            list.add(entry);
        }
        message.add("players", list);
        client.send(message);
    }

    private void reportMetrics() {
        if (client != null && client.connected()) {
            JsonObject metrics = BridgeClient.message(Protocol.METRICS);
            BridgeClient.addMemory(metrics);
            client.send(metrics);
        }
    }

    /** Proxy-Befehle from the panel: blocks commands for players without permission (also backend commands). */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(ChatEvent event) {
        if (client == null || event.isCancelled() || !event.isCommand() || !(event.getSender() instanceof ProxiedPlayer player)) {
            return;
        }
        if (!directory.commandAllowed(event.getMessage(), player::hasPermission)) {
            event.setCancelled(true);
            player.sendMessage(text(directory.commandDenied()));
        }
    }

    /** Blocked commands are not completed with Tab either. */
    @EventHandler
    public void onTabComplete(TabCompleteEvent event) {
        if (client != null && event.getSender() instanceof ProxiedPlayer player
                && !directory.commandAllowed(event.getCursor(), player::hasPermission)) {
            event.setCancelled(true);
        }
    }

    /* ---------------------------------------------------------------- node messages */

    @Override
    public void onWelcome(JsonObject welcome) {
        if (api != null) {
            api.onWelcome();
        }
        if (welcome.has("network")) {
            directory.setNetwork(welcome.getAsJsonObject("network"));
        }
        client.send(BridgeClient.ready());
        JsonObject commands = BridgeClient.message(Protocol.PROXY_COMMANDS);
        JsonArray list = new JsonArray();
        getProxy().getPluginManager().getCommands().stream().map(java.util.Map.Entry::getKey).sorted().limit(500).forEach(list::add);
        commands.add("list", list);
        client.send(commands);
        if (ranks != null) {
            ranks.onWelcome();
        }
    }

    @Override
    public void onMessage(String type, JsonObject message) {
        if (api != null && api.handle(type, message)) {
            return;
        }
        switch (type) {
            case Protocol.CONNECT_PLAYER -> player(message).ifPresent(player -> {
                ServerInfo target = getProxy().getServerInfo(BridgeClient.string(message, "target", ""));
                if (target != null) {
                    player.connect(target);
                }
            });
            case Protocol.EVACUATE_SERVICE -> evacuate(message);
            case Protocol.KICK_PLAYER -> player(message).ifPresent(player ->
                    player.disconnect(text("<red>" + BridgeClient.string(message, "reason", "Vom Server geworfen"))));
            case Protocol.DISCORD_RESULT -> player(message).ifPresent(player ->
                    player.sendMessage(text(BridgeClient.string(message, "message", ""))));
            case Protocol.BROADCAST -> getProxy().broadcast(text("<gold>[" + directory.text("name", "Netzwerk") + "] <white>"
                    + BridgeClient.string(message, "message", "")));
            case Protocol.PUNISHMENTS -> {
                punishments.update(message);
                for (ProxiedPlayer player : getProxy().getPlayers()) {
                    punishments.ban(player.getUniqueId()).ifPresent(ban -> player.disconnect(text(Punishments.banScreen(ban))));
                }
            }
            case Protocol.PERM_SYNC -> {
                if (ranks != null) {
                    ranks.apply(message);
                }
            }
            default -> directory.handle(type, message);
        }
    }

    private Optional<ProxiedPlayer> player(JsonObject message) {
        try {
            return Optional.ofNullable(getProxy().getPlayer(UUID.fromString(BridgeClient.string(message, "uuid", ""))));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Override
    public void onDisconnected() {
        if (api != null) {
            api.onDisconnected();
        }
        // servers keep running; the next services list syncs the state
    }
}
