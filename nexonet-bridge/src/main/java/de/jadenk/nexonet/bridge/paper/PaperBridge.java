package de.jadenk.nexonet.bridge.paper;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.jadenk.nexonet.bridge.BridgeClient;
import de.jadenk.nexonet.bridge.BridgeTransport;
import de.jadenk.nexonet.bridge.Punishments;
import de.jadenk.nexonet.bridge.ServiceDirectory;
import de.jadenk.nexonet.protocol.Protocol;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bridge for Paper, Purpur, Folia and Spigot. Reports readiness, players and TPS to the node.
 * Uses its own thread instead of the Bukkit scheduler, so it also works on Folia.
 */
public final class PaperBridge extends JavaPlugin implements Listener, BridgeClient.Handler {

    private final Map<UUID, String> players = new ConcurrentHashMap<>();
    private final de.jadenk.nexonet.bridge.Punishments punishments = new de.jadenk.nexonet.bridge.Punishments();
    private BridgeTransport api;
    private final AtomicBoolean playersDirty = new AtomicBoolean(true);
    private volatile boolean ready;
    private BridgeClient client;
    private de.jadenk.nexonet.bridge.ranks.Ranks ranks;

    @Override
    public void onEnable() {
        String guardToken = Protocol.env(Protocol.ENV_GUARD_TOKEN);
        if (guardToken != null) {
            registerGuard(guardToken);
        }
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
        for (Player player : Bukkit.getOnlinePlayers()) {
            players.put(player.getUniqueId(), player.getName());
        }
        getServer().getPluginManager().registerEvents(this, this);
        ranks = de.jadenk.nexonet.bridge.ranks.Ranks.create(this, client, new BridgeClient.Log() {
            @Override
            public void info(String message) {
                getLogger().info(message);
            }

            @Override
            public void warn(String message) {
                getLogger().warning(message);
            }
        }, getServer().getPluginManager().isPluginEnabled("LuckPerms"));
        client.start();
        // Plugins on this server reach NexoNet through the bridge: NexoNetApi.get()
        api = new BridgeTransport(client, org.bukkit.Bukkit::isPrimaryThread);
        api.register();
        client.scheduler().scheduleAtFixedRate(this::reportPlayers, 2, 2, TimeUnit.SECONDS);
        client.scheduler().scheduleAtFixedRate(this::reportMetrics, 5, 10, TimeUnit.SECONDS);
    }

    private void registerGuard(String token) {
        try {
            // PlayerHandshakeEvent only exists on Paper and its forks.
            Class.forName("com.destroystokyo.paper.event.player.PlayerHandshakeEvent");
            getServer().getPluginManager().registerEvents(new GuardListener(token, getLogger()), this);
            getLogger().info("NexoNet-Guard aktiv: nur Spieler über die Netzwerk-Proxies werden angenommen.");
        } catch (ClassNotFoundException | LinkageError e) {
            getLogger().warning("NexoNet-Guard nicht verfügbar (kein Paper) – der Server ist nur durch die interne Bindung geschützt.");
        }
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

    @EventHandler
    public void onLoad(ServerLoadEvent event) {
        if (event.getType() == ServerLoadEvent.LoadType.STARTUP) {
            ready = true;
            sendReady();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        players.put(event.getPlayer().getUniqueId(), event.getPlayer().getName());
        playersDirty.set(true);
    }

    /** Commands that send messages to others – blocked while a player is muted. */
    private static final Set<String> MESSAGE_COMMANDS = Set.of("msg", "tell", "w", "whisper", "r", "reply", "m", "t", "me",
            "say", "mail", "minecraft:msg", "minecraft:tell", "minecraft:w", "minecraft:me", "minecraft:say", "essentials:msg",
            "essentials:r", "essentials:mail", "teammsg", "tm", "minecraft:teammsg");

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onChat(org.bukkit.event.player.AsyncPlayerChatEvent event) {
        punishments.mute(event.getPlayer().getUniqueId()).ifPresent(mute -> {
            event.setCancelled(true);
            event.getPlayer().sendMessage(legacy(Punishments.muteMessage(mute)));
        });
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(org.bukkit.event.player.PlayerCommandPreprocessEvent event) {
        String label = ServiceDirectory.commandLabel(event.getMessage());
        if (!MESSAGE_COMMANDS.contains(label)) {
            return;
        }
        punishments.mute(event.getPlayer().getUniqueId()).ifPresent(mute -> {
            event.setCancelled(true);
            event.getPlayer().sendMessage(legacy(Punishments.muteMessage(mute)));
        });
    }

    /** Minimal MiniMessage → legacy colours for the mute notice (Spigot has no Adventure). */
    private static String legacy(String mini) {
        return de.jadenk.nexonet.bridge.Text.legacy(mini); // all colour tags, not just the three of the mute notice
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        players.remove(event.getPlayer().getUniqueId());
        playersDirty.set(true);
    }

    private void sendReady() {
        if (client != null && client.connected()) {
            client.send(BridgeClient.ready());
            // The panel console completes these with Tab.
            JsonObject commands = BridgeClient.message(Protocol.PROXY_COMMANDS);
            JsonArray list = new JsonArray();
            getServer().getCommandMap().getKnownCommands().keySet().stream().sorted().limit(1500).forEach(list::add);
            commands.add("list", list);
            client.send(commands);
        }
    }

    private void reportPlayers() {
        if (client == null || !client.connected() || !playersDirty.getAndSet(false)) {
            return;
        }
        JsonObject message = BridgeClient.message(Protocol.PLAYERS);
        message.addProperty("online", players.size());
        message.addProperty("max", Bukkit.getMaxPlayers());
        JsonArray list = new JsonArray();
        players.forEach((uuid, name) -> {
            JsonObject player = new JsonObject();
            player.addProperty("u", uuid.toString());
            player.addProperty("n", name);
            list.add(player);
        });
        message.add("players", list);
        client.send(message);
    }

    private void reportMetrics() {
        if (client == null || !client.connected()) {
            return;
        }
        JsonObject metrics = BridgeClient.message(Protocol.METRICS);
        try {
            double tps = Bukkit.getServer().getTPS()[0];
            metrics.addProperty("tps", Math.min(20.0, Math.round(tps * 100) / 100.0));
            metrics.addProperty("mspt", Math.round(Bukkit.getServer().getAverageTickTime() * 100) / 100.0);
        } catch (Throwable ignored) {
            // Spigot has no TPS API
        }
        BridgeClient.addMemory(metrics);
        client.send(metrics);
    }

    @Override
    public void onWelcome(JsonObject welcome) {
        if (api != null) {
            api.onWelcome();
        }
        playersDirty.set(true);
        if (ready) {
            sendReady();
        }
        if (ranks != null) {
            ranks.onWelcome();
        }
    }

    @Override
    public void onMessage(String type, JsonObject message) {
        if (api != null && api.handle(type, message)) {
            return;
        }
        // Player management happens on the proxies; backends only take the ranks.
        if (Protocol.PERM_SYNC.equals(type) && ranks != null) {
            ranks.apply(message);
        }
        if (Protocol.PUNISHMENTS.equals(type)) {
            punishments.update(message); // mutes: the server blocks chat (signed chat cannot be stopped on the proxy)
        }
        if (Protocol.RESTART_NOTICE.equals(type)) {
            restartCountdown(Math.max(1, Math.min(120, message.has("seconds") ? message.get("seconds").getAsInt() : 10)),
                    BridgeClient.string(message, "reason", "Softwareupdate"),
                    BridgeClient.string(message, "title", "NexoNet startet neu"));
        }
    }

    private java.util.concurrent.ScheduledFuture<?> countdown;

    /** Title every second and chat lines at the start and for the last five seconds, on the bridge thread (Folia-safe). */
    @SuppressWarnings("deprecation") // the String variant also runs on Spigot, which has no Adventure
    private synchronized void restartCountdown(int seconds, String reason, String heading) {
        if (countdown != null) {
            countdown.cancel(false);
        }
        java.util.concurrent.atomic.AtomicInteger left = new java.util.concurrent.atomic.AtomicInteger(seconds);
        countdown = client.scheduler().scheduleAtFixedRate(() -> {
            int s = left.getAndDecrement();
            if (s <= 0) {
                synchronized (this) {
                    if (countdown != null) {
                        countdown.cancel(false);
                    }
                }
                return;
            }
            String time = s == 1 ? "1 Sekunde" : s + " Sekunden";
            String title = legacy("<gold>" + heading);
            // no closing tags: in legacy colours they reset to white instead of returning to the colour before
            String subtitle = legacy("<gray>in <white>" + time + " <gray>· " + reason);
            String chat = legacy("<gold>[NexoNet] <white>Neustart in <yellow>" + time + " <gray>– " + reason);
            for (Player player : Bukkit.getOnlinePlayers()) {
                try {
                    player.sendTitle(title, subtitle, s == seconds ? 10 : 0, 30, 5);
                    if (s == seconds || s <= 5) {
                        player.sendMessage(chat);
                    }
                } catch (RuntimeException ignored) {
                    // player left in the meantime
                }
            }
        }, 0, 1, TimeUnit.SECONDS);
    }

    @Override
    public void onDisconnected() {
        if (api != null) {
            api.onDisconnected();
        }
        playersDirty.set(true);
    }
}
