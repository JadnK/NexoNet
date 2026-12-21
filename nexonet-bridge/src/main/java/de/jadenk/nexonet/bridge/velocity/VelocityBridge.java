package de.jadenk.nexonet.bridge.velocity;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.inject.Inject;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.command.PlayerAvailableCommandsEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import de.jadenk.nexonet.bridge.BridgeClient;
import de.jadenk.nexonet.bridge.BridgeTransport;
import de.jadenk.nexonet.bridge.Punishments;
import de.jadenk.nexonet.bridge.ServiceDirectory;
import de.jadenk.nexonet.protocol.Protocol;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Velocity side of the bridge: backends are registered as soon as they are running, players
 * land on a lobby, get redirected when a server goes down and see the network-wide MOTD.
 */
public final class VelocityBridge implements BridgeClient.Handler, ServiceDirectory.Registry {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Set<String> registered = ConcurrentHashMap.newKeySet();
    private final ServiceDirectory directory = new ServiceDirectory(this);
    private final Punishments punishments = new Punishments();
    private BridgeTransport api;
    private BridgeClient client;
    private de.jadenk.nexonet.bridge.ranks.Ranks ranks;

    @Inject
    public VelocityBridge(ProxyServer proxy, Logger logger) {
        this.proxy = proxy;
        this.logger = logger;
    }

    private static Component text(String mini) {
        try {
            return MiniMessage.miniMessage().deserialize(mini == null ? "" : mini);
        } catch (RuntimeException e) {
            return Component.text(mini == null ? "" : mini);
        }
    }

    @Subscribe
    public void onInitialize(ProxyInitializeEvent event) {
        directory.onChange(this::enforceMaintenance);
        client = BridgeClient.fromEnvironment(new BridgeClient.Log() {
            @Override
            public void info(String message) {
                logger.info(message);
            }

            @Override
            public void warn(String message) {
                logger.warn(message);
            }
        }, this);
        if (client == null) {
            logger.info("Nicht von NexoNet gestartet – Bridge bleibt inaktiv.");
            return;
        }
        ranks = de.jadenk.nexonet.bridge.ranks.Ranks.create(this, client, new BridgeClient.Log() {
            @Override
            public void info(String message) {
                logger.info(message);
            }

            @Override
            public void warn(String message) {
                logger.warn(message);
            }
        }, proxy.getPluginManager().getPlugin("luckperms").isPresent());
        client.start();
        // Plugins on this server reach NexoNet through the bridge: NexoNetApi.get()
        api = new BridgeTransport(client, () -> false);
        api.register();
        client.scheduler().scheduleAtFixedRate(this::reportPlayers, 2, 3, TimeUnit.SECONDS);
        client.scheduler().scheduleAtFixedRate(this::reportMetrics, 5, 10, TimeUnit.SECONDS);
        registerHubCommand();
        registerDiscordCommand();
    }

    /** {@code /dc-verify CODE}: links the player with the Discord account that asked for the code. */
    private void registerDiscordCommand() {
        proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("dc-verify").plugin(this).build(),
                new SimpleCommand() {
                    @Override
                    public void execute(Invocation invocation) {
                        if (!(invocation.source() instanceof Player player)) {
                            return;
                        }
                        if (!directory.flag("discord", false)) {
                            player.sendMessage(text("<red>Die Discord-Verknüpfung ist nicht eingerichtet."));
                            return;
                        }
                        String[] args = invocation.arguments();
                        JsonObject request = BridgeClient.message(Protocol.DISCORD_VERIFY);
                        request.addProperty("uuid", player.getUniqueId().toString());
                        request.addProperty("name", player.getUsername());
                        request.addProperty("code", args.length == 0 ? "" : args[0]);
                        client.send(request);
                    }

                    @Override
                    public boolean hasPermission(Invocation invocation) {
                        return directory.flag("discord", false);
                    }
                });
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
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

    private void registerHubCommand() {
        proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder("hub").aliases("lobby", "l").plugin(this).build(),
                new SimpleCommand() {
                    @Override
                    public void execute(Invocation invocation) {
                        if (!(invocation.source() instanceof Player player)) {
                            return;
                        }
                        if (!directory.flag("hubCommand", true)) {
                            player.sendMessage(text("<red>Dieser Befehl ist deaktiviert."));
                            return;
                        }
                        String current = player.getCurrentServer().map(s -> s.getServerInfo().getName()).orElse("");
                        if (directory.get(current).map(ServiceDirectory.Entry::fallback).orElse(false)) {
                            player.sendMessage(text("<gray>Du bist bereits in einer Lobby."));
                            return;
                        }
                        Optional<RegisteredServer> lobby = fallback(player, Set.of(current));
                        if (lobby.isEmpty()) {
                            player.sendMessage(text(directory.text("noFallbackKick", "<red>Keine Lobby erreichbar.")));
                            return;
                        }
                        player.createConnectionRequest(lobby.get()).fireAndForget();
                    }

                    @Override
                    public boolean hasPermission(Invocation invocation) {
                        return true;
                    }
                });
    }

    private void reportCommands() {
        JsonObject message = BridgeClient.message(Protocol.PROXY_COMMANDS);
        JsonArray list = new JsonArray();
        proxy.getCommandManager().getAliases().stream().sorted().limit(500).forEach(list::add);
        message.add("list", list);
        client.send(message);
    }

    /** Proxy-Befehle from the panel: blocks commands for players without permission (also backend commands). */
    @Subscribe(priority = Short.MAX_VALUE)
    public void onCommand(CommandExecuteEvent event) {
        if (client == null || !(event.getCommandSource() instanceof Player player)) {
            return;
        }
        if (!directory.commandAllowed(event.getCommand(), player::hasPermission)) {
            event.setResult(CommandExecuteEvent.CommandResult.denied());
            player.sendMessage(text(directory.commandDenied()));
        }
    }

    /** Blocked commands do not show up in tab completion either. */
    @Subscribe
    public void onAvailableCommands(PlayerAvailableCommandsEvent event) {
        if (client == null) {
            return;
        }
        Player player = event.getPlayer();
        event.getRootNode().getChildren().removeIf(node -> !directory.commandAllowed(node.getName(), player::hasPermission));
    }

    /* ---------------------------------------------------------------- registry */

    @Override
    public void register(ServiceDirectory.Entry entry) {
        proxy.getServer(entry.name()).ifPresent(existing -> proxy.unregisterServer(existing.getServerInfo()));
        proxy.registerServer(new ServerInfo(entry.name(), new InetSocketAddress(entry.host(), entry.port())));
        registered.add(entry.name());
        logger.info("Server {} angemeldet ({}:{})", entry.name(), entry.host(), entry.port());
        removeForeignServers();
    }

    /**
     * Servers from the [servers] section of velocity.toml (e.g. "lobby" from an old config) would show up
     * next to NexoNet's Lobby-1 in /server and as fallback. NexoNet registers every server itself.
     */
    private void removeForeignServers() {
        for (RegisteredServer server : List.copyOf(proxy.getAllServers())) {
            String name = server.getServerInfo().getName();
            if (!registered.contains(name)) {
                proxy.unregisterServer(server.getServerInfo());
                logger.info("Server {} aus velocity.toml entfernt – NexoNet meldet die Server selbst an", name);
            }
        }
    }

    @Override
    public void unregister(String name) {
        if (registered.remove(name)) {
            proxy.getServer(name).ifPresent(server -> proxy.unregisterServer(server.getServerInfo()));
            logger.info("Server {} abgemeldet", name);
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
        for (Player player : proxy.getAllPlayers()) {
            if (player.hasPermission(Protocol.PERM_MAINTENANCE_BYPASS)) {
                continue;
            }
            if (network) {
                player.disconnect(text(directory.text("maintenanceKick", "<red>Wartungsarbeiten")));
                continue;
            }
            player.getCurrentServer().ifPresent(connection -> {
                String name = connection.getServerInfo().getName();
                if (directory.get(name).filter(ServiceDirectory.Entry::maintenance).isEmpty()) {
                    return;
                }
                Optional<RegisteredServer> lobby = fallback(player, Set.of(name));
                if (lobby.isPresent()) {
                    player.createConnectionRequest(lobby.get()).fireAndForget();
                    player.sendMessage(text("<yellow>" + name + " ist jetzt in Wartung – du wurdest in die Lobby geschickt."));
                } else {
                    player.disconnect(text("<red>" + name + " ist gerade in Wartung, und keine andere Lobby ist frei."));
                }
            });
        }
    }

    private Optional<RegisteredServer> fallback(Player player, Set<String> exclude) {
        boolean bypass = player.hasPermission(Protocol.PERM_MAINTENANCE_BYPASS);
        return directory.fallback(exclude, bypass, entry -> proxy.getServer(entry.name()).isPresent())
                .flatMap(entry -> proxy.getServer(entry.name()));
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
        for (Player player : proxy.getAllPlayers()) {
            if (player.getCurrentServer().map(c -> c.getServerInfo().getName().equalsIgnoreCase(source)).orElse(false)) {
                var lobby = directory.evacuationLobby(excluded, assigned, e -> proxy.getServer(e.name()).isPresent());
                if (lobby.isEmpty()) {
                    logger.warn("Keine freie Lobby für {} vor Neustart von {}", player.getUsername(), source);
                    continue;
                }
                String destination = lobby.get().name();
                assigned.merge(destination, 1, Integer::sum);
                proxy.getServer(destination).ifPresent(server -> player.createConnectionRequest(server).connect()
                        .whenComplete((result, error) -> {
                            if (error != null || !result.isSuccessful()) {
                                logger.warn("Lobby-Wechsel für {} vor Neustart von {} fehlgeschlagen", player.getUsername(), source);
                            } else {
                                player.sendMessage(text("<yellow>Dein Server startet neu. Du wurdest in eine Lobby verschoben."));
                            }
                        }));
            }
        }
    }

    private void evacuateAssigned(JsonObject message) {
        String reservation = BridgeClient.string(message, "reservation", "");
        String source = BridgeClient.string(message, "source", "");
        String target = BridgeClient.string(message, "target", "");
        var player = player(message);
        var server = proxy.getServer(target);
        boolean validTarget = directory.get(target).map(entry -> entry.fallback() && !entry.maintenance()
                && !entry.name().equalsIgnoreCase(source)).orElse(false);
        if (reservation.isBlank() || player.isEmpty() || server.isEmpty() || !validTarget
                || player.get().getCurrentServer().map(connection ->
                !connection.getServerInfo().getName().equalsIgnoreCase(source)).orElse(true)) {
            client.evacuationResult(reservation, false);
            return;
        }
        player.get().createConnectionRequest(server.get()).connect().whenComplete((result, error) -> {
            boolean success = error == null && result != null && result.isSuccessful();
            client.evacuationResult(reservation, success);
            if (success) player.get().sendMessage(text("<yellow>Dein Server startet neu. Du wurdest in eine Lobby verschoben."));
            else logger.warn("Lobby-Wechsel für {} vor Neustart von {} fehlgeschlagen", player.get().getUsername(), source);
        });
    }

    /* ---------------------------------------------------------------- events */

    @Subscribe
    public void onLogin(LoginEvent event) {
        if (client == null) {
            return;
        }
        Player player = event.getPlayer();
        Optional<Punishments.Entry> ban = punishments.ban(player.getUniqueId());
        if (ban.isPresent()) {
            event.setResult(ResultedEvent.ComponentResult.denied(text(Punishments.banScreen(ban.get()))));
            return;
        }
        if (directory.maintenance() && !player.hasPermission(Protocol.PERM_MAINTENANCE_BYPASS)) {
            event.setResult(ResultedEvent.ComponentResult.denied(text(directory.text("maintenanceKick", "<red>Wartungsarbeiten"))));
            return;
        }
        int max = directory.number("maxPlayers", Integer.MAX_VALUE);
        if (directory.flag("globalPlayerCount", true) && directory.onlinePlayers() >= max
                && !player.hasPermission(Protocol.PERM_FULL_BYPASS)) {
            event.setResult(ResultedEvent.ComponentResult.denied(text(directory.text("fullKick", "<red>Das Netzwerk ist voll."))));
        }
    }

    @Subscribe
    public void onChooseInitialServer(PlayerChooseInitialServerEvent event) {
        if (client == null) {
            return;
        }
        Optional<RegisteredServer> lobby = fallback(event.getPlayer(), Set.of());
        if (lobby.isPresent()) {
            event.setInitialServer(lobby.get());
        } else if (event.getInitialServer().isEmpty()) {
            event.getPlayer().disconnect(text(directory.text("noFallbackKick", "<red>Keine Lobby erreichbar.")));
        }
    }

    @Subscribe
    public void onPreConnect(ServerPreConnectEvent event) {
        String target = event.getOriginalServer().getServerInfo().getName();
        Optional<ServiceDirectory.Entry> entry = directory.get(target);
        if (entry.isPresent() && entry.get().maintenance()
                && !event.getPlayer().hasPermission(Protocol.PERM_MAINTENANCE_BYPASS)) {
            event.setResult(ServerPreConnectEvent.ServerResult.denied());
            event.getPlayer().sendMessage(text("<red>" + target + " ist gerade in Wartung."));
        }
    }

    @Subscribe
    public void onKicked(KickedFromServerEvent event) {
        if (client == null || event.getPlayer().getCurrentServer().isEmpty() && event.kickedDuringServerConnect()) {
            return;
        }
        String from = event.getServer().getServerInfo().getName();
        Component reason = event.getServerKickReason().orElse(Component.text("Verbindung zum Server verloren"));
        Optional<RegisteredServer> lobby = fallback(event.getPlayer(), Set.of(from));
        if (lobby.isPresent()) {
            event.setResult(KickedFromServerEvent.RedirectPlayer.create(lobby.get(), reason));
        }
    }

    @Subscribe
    public void onPing(ProxyPingEvent event) {
        if (client == null || !client.connected()) {
            return;
        }
        ServerPing.Builder builder = event.getPing().asBuilder();
        boolean maintenance = directory.maintenance();
        String motd = maintenance ? directory.text("maintenanceMotd", "<red>Wartung")
                : directory.text("motd", "") + (directory.text("motd2", "").isBlank() ? "" : "\n" + directory.text("motd2", ""));
        if (!motd.isBlank()) {
            builder.description(text(motd));
        }
        if (directory.flag("globalPlayerCount", true)) {
            builder.onlinePlayers(directory.onlinePlayers());
            builder.maximumPlayers(directory.number("maxPlayers", builder.getMaximumPlayers()));
        }
        if (maintenance) {
            builder.version(new ServerPing.Version(-1, "Wartung"));
        }
        event.setPing(builder.build());
    }

    /* ---------------------------------------------------------------- reports */

    private void reportPlayers() {
        if (client == null || !client.connected()) {
            return;
        }
        JsonObject message = BridgeClient.message(Protocol.PLAYERS);
        message.addProperty("online", proxy.getPlayerCount());
        message.addProperty("max", proxy.getConfiguration().getShowMaxPlayers());
        JsonArray list = new JsonArray();
        for (Player player : proxy.getAllPlayers()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("u", player.getUniqueId().toString());
            entry.addProperty("n", player.getUsername());
            player.getCurrentServer().ifPresent(server -> entry.addProperty("s", server.getServerInfo().getName()));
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
        removeForeignServers();
        reportCommands();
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
            case Protocol.CONNECT_PLAYER -> player(message).ifPresent(player ->
                    proxy.getServer(BridgeClient.string(message, "target", "")).ifPresent(server ->
                            player.createConnectionRequest(server).fireAndForget()));
            case Protocol.EVACUATE_SERVICE -> evacuate(message);
            case Protocol.KICK_PLAYER -> player(message).ifPresent(player ->
                    player.disconnect(text("<red>" + BridgeClient.string(message, "reason", "Vom Server geworfen"))));
            case Protocol.DISCORD_RESULT -> player(message).ifPresent(player ->
                    player.sendMessage(text(BridgeClient.string(message, "message", ""))));
            case Protocol.BROADCAST -> proxy.sendMessage(text("<gold>[" + directory.text("name", "Netzwerk") + "] <white>"
                    + BridgeClient.string(message, "message", "")));
            case Protocol.PUNISHMENTS -> {
                punishments.update(message);
                // A ban takes effect right away for players who are online.
                for (Player player : proxy.getAllPlayers()) {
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

    private Optional<Player> player(JsonObject message) {
        try {
            return proxy.getPlayer(UUID.fromString(BridgeClient.string(message, "uuid", "")));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Override
    public void onDisconnected() {
        if (api != null) {
            api.onDisconnected();
        }
        // Keep the registered servers – they are still running. The next "services" message syncs.
    }
}
