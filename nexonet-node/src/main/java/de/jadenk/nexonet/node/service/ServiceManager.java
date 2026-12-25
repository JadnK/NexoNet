package de.jadenk.nexonet.node.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.cluster.ClusterServer;
import de.jadenk.nexonet.node.cluster.NodeHandle;
import de.jadenk.nexonet.node.cluster.NodeManager;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.task.ServiceTask;
import de.jadenk.nexonet.node.task.TaskService;
import de.jadenk.nexonet.node.util.Ids;
import de.jadenk.nexonet.node.util.Json;
import de.jadenk.nexonet.node.util.Threads;
import de.jadenk.nexonet.node.util.RingBuffer;
import de.jadenk.nexonet.protocol.Protocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Head-node orchestration: assigns services to nodes, tracks their live state, keeps the
 * consoles and connects everything together – proxies are told about every backend that comes
 * up or goes down, so sub-servers join the network without any manual configuration.
 */
public final class ServiceManager implements NodeEvents, ClusterServer.SyncHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ServiceManager.class);

    private final TaskService tasks;
    private final NodeManager nodes;
    private final SettingsService settings;
    /** In-game ranks; set after construction because the rank service broadcasts through this manager. */
    private volatile de.jadenk.nexonet.node.ranks.RankService ranks;

    private volatile de.jadenk.nexonet.node.ranks.PlayerHistory playerHistory;
    private volatile de.jadenk.nexonet.node.moderation.PunishmentService punishments;
    private volatile de.jadenk.nexonet.node.pluginapi.PluginApi pluginApi;
    private volatile long lastApiPush;
    private volatile boolean apiDirty;

    private volatile de.jadenk.nexonet.node.netdb.NetworkDatabase networkDatabase;

    public void setNetworkDatabase(de.jadenk.nexonet.node.netdb.NetworkDatabase database) {
        this.networkDatabase = database;
    }

    public void setPluginApi(de.jadenk.nexonet.node.pluginapi.PluginApi api) {
        this.pluginApi = api;
    }

    /** Plugins listening to events get the current services, at most every 1.5 seconds. */
    private void pushApiEvents() {
        List<ServiceInfo> listeners = services.values().stream().filter(s -> s.apiSubscribed && s.bridgeConnected).toList();
        if (listeners.isEmpty()) {
            apiDirty = false;
            return;
        }
        ObjectNode event = Json.object();
        event.put("t", Protocol.API_EVENT);
        event.set("services", Json.toTree(listWithStopped()));
        for (ServiceInfo listener : listeners) {
            try {
                nodeOf(listener).sendBridge(listener.name, event);
            } catch (IOException | RuntimeException e) {
                LOG.debug("API-Event an {} nicht zugestellt", listener.name);
            }
        }
        apiDirty = false;
        lastApiPush = System.currentTimeMillis();
    }

    /** A plugin on {@code info} starts listening to events: it gets the services right away and on every change. */
    public void subscribe(ServiceInfo info) {
        info.apiSubscribed = true;
        apiDirty = true;
        lastApiPush = 0;
        pushApiEvents();
    }
    private volatile de.jadenk.nexonet.node.notify.Notifier notifier;

    public void setPunishments(de.jadenk.nexonet.node.moderation.PunishmentService punishments) {
        this.punishments = punishments;
    }

    public void setNotifier(de.jadenk.nexonet.node.notify.Notifier notifier) {
        this.notifier = notifier;
    }

    private void notify(de.jadenk.nexonet.node.notify.Notifier.Kind kind, String title, String text) {
        var n = notifier;
        if (n != null) {
            n.send(kind, title, text);
        }
    }

    public void setPlayerHistory(de.jadenk.nexonet.node.ranks.PlayerHistory history) {
        this.playerHistory = history;
    }

    public void setRanks(de.jadenk.nexonet.node.ranks.RankService ranks) {
        this.ranks = ranks;
    }

    /**
     * Sends network data (ranks, bans and mutes) to the bridge of every running server and proxy – except those
     * of tasks that are kept apart from the network.
     */
    public void broadcastToBridges(JsonNode message) {
        for (ServiceInfo info : services.values()) {
            if (info.bridgeConnected && networkFeatures(info)) {
                nodes.handle(info.node).ifPresent(handle -> handle.sendBridge(info.name, message));
            }
        }
    }
    private final EventBus events;
    private final AuditLog audit;
    private final int consoleLines;
    private final Map<String, ServiceInfo> services = new ConcurrentHashMap<>();
    private final EvacuationReservations evacuationReservations = new EvacuationReservations();
    private final Map<String, RingBuffer<String>> consoles = new ConcurrentHashMap<>();
    private final Set<String> restartRequests = ConcurrentHashMap.newKeySet();
    private final Map<String, Object> fileLocks = new ConcurrentHashMap<>();
    private final Set<String> backingUp = ConcurrentHashMap.newKeySet();
    private final Set<String> backingUpTasks = ConcurrentHashMap.newKeySet();
    private final Map<String, Deque<Long>> crashes = new ConcurrentHashMap<>();
    private final Map<String, Long> backoffUntil = new ConcurrentHashMap<>();
    private final Map<String, String> taskStatus = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nexonet-services");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean dirty;
    private final Set<String> proxyUpdates = ConcurrentHashMap.newKeySet();

    public ServiceManager(TaskService tasks, NodeManager nodes, SettingsService settings, EventBus events,
                          AuditLog audit, int consoleLines) {
        this.tasks = tasks;
        this.nodes = nodes;
        this.settings = settings;
        this.events = events;
        this.audit = audit;
        this.consoleLines = consoleLines;
        tasks.onChange(this::taskChanged);
        nodes.onDisconnect(this::nodeDisconnected);
        scheduler.scheduleAtFixedRate(this::flush, 500, 500, TimeUnit.MILLISECONDS);
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    public Object fileLock(String name) {
        return fileLocks.computeIfAbsent(key(name), ignored -> new Object());
    }

    @FunctionalInterface
    public interface StoppedStaticWork {
        void run(NodeHandle node, ServiceInfo info) throws IOException;
    }

    public void withStoppedStaticBackup(String name, StoppedStaticWork work) throws IOException {
        withStaticFiles(name, true, work);
    }

    /**
     * Files of a stopped static service, kept from changes while {@code work} runs. Without {@code requireHeld}
     * the caller keeps the service from starting (see {@link #withTaskStopped}).
     */
    public void withStaticFiles(String name, boolean requireHeld, StoppedStaticWork work) throws IOException {
        synchronized (fileLock(name)) {
            ServiceInfo info;
            NodeHandle node;
            synchronized (this) {
                info = findAny(name).orElseThrow(() -> new IOException("Service nicht gefunden"));
                if (!info.staticService || info.state != ServiceState.STOPPED || (requireHeld && !info.held)) {
                    throw new IOException(requireHeld
                            ? "Nur manuell angehaltene statische Services können gesichert werden"
                            : "Service " + info.name + " ist nicht gestoppt");
                }

                node = filesNode(info.name);
                if (!backingUp.add(key(info.name))) {
                    throw new IOException("Backup für diesen Service läuft bereits");
                }
            }
            try {
                work.run(node, info);
            } finally {
                backingUp.remove(key(info.name));
            }
        }
    }

    @FunctionalInterface
    public interface StoppedDynamicWork {
        void run(ServiceTask task) throws IOException;
    }

    public void withStoppedDynamicBackup(String name, StoppedDynamicWork work) throws IOException {
        ServiceTask task;
        synchronized (this) {
            task = tasks.copy(name).orElseThrow(() -> new IOException("Task nicht gefunden"));
            if (task.staticServices) throw new IOException("Task ist nicht dynamisch");
            if (task.enabled) throw new IOException("Dynamischen Task vor dem Backup deaktivieren");
            if (!byTask(task.name).isEmpty()) throw new IOException("Alle Services des Tasks müssen gestoppt sein");
            if (!backingUpTasks.add(key(task.name))) throw new IOException("Task wird bereits gesichert");
        }
        try {
            work.run(task);
        } finally {
            backingUpTasks.remove(key(task.name));
        }
    }

    @FunctionalInterface
    public interface LockedWork {
        void run() throws IOException;
    }

    /** {@code /dc-verify} from a proxy; returns the text for the player. */
    @FunctionalInterface
    public interface DiscordVerifier {
        String verify(String uuid, String name, String code);
    }

    private volatile DiscordVerifier discordVerifier;
    private volatile java.util.function.BooleanSupplier discordActive = () -> false;

    public void setDiscord(DiscordVerifier verifier, java.util.function.BooleanSupplier active) {
        discordVerifier = verifier;
        discordActive = active == null ? () -> false : active;
    }

    /** Called by the restart schedule for tasks that back up on their nightly restart. */
    @FunctionalInterface
    public interface RestartBackup {
        void run(String task, List<String> running);
    }

    private volatile RestartBackup restartBackup;

    public void setRestartBackup(RestartBackup handler) {
        restartBackup = handler;
    }

    public RestartBackup restartBackup() {
        return restartBackup;
    }

    /**
     * Locks the task against starts (the auto-scaler included), stops all its services and waits until they are
     * gone, then runs {@code work}. The lock is lifted afterwards; starting again is up to the caller.
     */
    public void withTaskStopped(String taskName, java.util.function.Consumer<String> progress, LockedWork work)
            throws IOException {
        ServiceTask task;
        synchronized (this) {
            task = tasks.copy(taskName).orElseThrow(() -> new IOException("Task nicht gefunden"));
            if (everythingLocked) throw new IOException("Ein vollständiger Export läuft");
            if (!backingUpTasks.add(key(task.name))) {
                throw new IOException("Task wird bereits gesichert oder wiederhergestellt");
            }
        }
        try {
            List<String> running = byTask(task.name).stream().map(i -> i.name).sorted().toList();
            if (!running.isEmpty()) {
                progress.accept("Services werden gestoppt: " + String.join(", ", running));
                for (String name : running) {
                    try {
                        stop(name);
                    } catch (IOException | RuntimeException e) {
                        LOG.debug("Stop von {} für das Backup fehlgeschlagen: {}", name, e.getMessage());
                    }
                }
                long deadline = System.currentTimeMillis() + java.util.concurrent.TimeUnit.MINUTES.toMillis(3);
                while (!byTask(task.name).isEmpty()) {
                    if (System.currentTimeMillis() > deadline) {
                        throw new IOException("Nicht innerhalb von drei Minuten gestoppt: "
                                + String.join(", ", byTask(task.name).stream().map(i -> i.name).sorted().toList()));
                    }
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Abgebrochen");
                    }
                }
            }
            work.run();
        } finally {
            backingUpTasks.remove(key(task.name));
        }
    }

    /** The task while {@link #withTaskStopped} holds it: locked and without services. */
    public synchronized ServiceTask lockedTask(String name) throws IOException {
        ServiceTask task = tasks.copy(name).orElseThrow(() -> new IOException("Task nicht gefunden"));
        if (!backingUpTasks.contains(key(task.name))) throw new IOException("Task ist nicht für ein Backup gesperrt");
        if (!byTask(task.name).isEmpty()) throw new IOException("Alle Services des Tasks müssen gestoppt sein");
        return task;
    }

    /**
     * For restoring a dynamic backup: the task is deactivated with no services (or no longer exists), and every
     * task in {@code alsoStopped} – those sharing a template that gets replaced – has no services either. None of
     * them starts until {@code work} is done.
     */
    public void withRestoreLock(String target, java.util.Collection<String> alsoStopped, LockedWork work) throws IOException {
        java.util.Set<String> locked = new java.util.LinkedHashSet<>();
        synchronized (this) {
            Optional<ServiceTask> task = tasks.copy(target);
            if (task.isPresent()) {
                if (task.get().staticServices) throw new IOException("Task " + target + " ist statisch");
                if (task.get().enabled) throw new IOException("Task " + target + " vor der Wiederherstellung deaktivieren");
            }
            java.util.Set<String> names = new java.util.LinkedHashSet<>();
            names.add(target);
            names.addAll(alsoStopped);
            for (String name : names) {
                if (!byTask(name).isEmpty()) {
                    throw new IOException(name.equalsIgnoreCase(target)
                            ? "Alle Services von " + target + " müssen gestoppt sein"
                            : "Task " + name + " nutzt ein Template, das ersetzt wird – seine Services müssen gestoppt sein");
                }
            }
            for (String name : names) {
                if (!backingUpTasks.add(key(name))) {
                    locked.forEach(backingUpTasks::remove);
                    throw new IOException("Task " + name + " wird gerade gesichert oder wiederhergestellt");
                }
                locked.add(key(name));
            }
        }
        try {
            work.run();
        } finally {
            locked.forEach(backingUpTasks::remove);
        }
    }

    private volatile boolean everythingLocked;

    /** Says why a service must not start on a node right now (e.g. imported data not delivered yet), or null. */
    @FunctionalInterface
    public interface StartGuard {
        String blocked(String node, ServiceTask task, String service);
    }

    private volatile StartGuard startGuard;

    public void setStartGuard(StartGuard guard) {
        this.startGuard = guard;
    }

    /** For a complete export: no service runs anywhere, and none starts until {@code work} is done. */
    public void withEverythingStopped(LockedWork work) throws IOException {
        withEverythingStopped(false, null, work);
    }

    /**
     * Runs work while no service runs anywhere and none may start. With {@code stopRunning} the running services are
     * stopped first – starts are locked before that, so the auto-scaler cannot bring them back – and the auto-scaler
     * starts them again afterwards like after any stop. Without it, running services are an error.
     */
    public void withEverythingStopped(boolean stopRunning, java.util.function.Consumer<String> progress, LockedWork work)
            throws IOException {
        synchronized (this) {
            if (everythingLocked) throw new IOException("Ein Export läuft bereits");
            if (!stopRunning && !services.isEmpty()) {
                throw new IOException("Für einen vollständigen Export müssen alle Services gestoppt sein – es laufen noch: "
                        + runningNames());
            }
            everythingLocked = true;
        }
        try {
            if (!services.isEmpty()) {
                stopEverything(progress == null ? step -> { } : progress);
            }
            work.run();
        } finally {
            everythingLocked = false;
        }
    }

    private String runningNames() {
        return String.join(", ", services.values().stream().map(i -> i.name).sorted().toList());
    }

    private void stopEverything(java.util.function.Consumer<String> progress) throws IOException {
        broadcast("Das Netzwerk wird für eine Sicherung kurz gestoppt.");
        progress.accept("Alle Services werden gestoppt: " + runningNames());
        for (ServiceInfo info : new ArrayList<>(services.values())) {
            try {
                stop(info.name);
            } catch (IOException | RuntimeException e) {
                LOG.debug("Stop von {} für den Export fehlgeschlagen: {}", info.name, e.getMessage());
            }
        }
        long deadline = System.currentTimeMillis() + java.util.concurrent.TimeUnit.MINUTES.toMillis(3);
        while (!services.isEmpty()) {
            if (System.currentTimeMillis() > deadline) {
                throw new IOException("Diese Services haben nicht innerhalb von drei Minuten gestoppt: " + runningNames()
                        + ". Der Export wurde nicht erstellt.");
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Export abgebrochen");
            }
        }
    }

    public boolean everythingLocked() {
        return everythingLocked;
    }

    /* ---------------------------------------------------------------- queries */

    public List<ServiceInfo> list() {
        List<ServiceInfo> list = new ArrayList<>(services.values());
        list.sort(Comparator.comparing((ServiceInfo s) -> s.task.toLowerCase(Locale.ROOT)).thenComparing(s -> naturalKey(s.name)));
        return list;
    }

    private static String naturalKey(String name) {
        int dash = name.lastIndexOf('-');
        if (dash > 0 && name.substring(dash + 1).matches("\\d+")) {
            return name.substring(0, dash).toLowerCase(Locale.ROOT) + String.format("%06d", Integer.parseInt(name.substring(dash + 1)));
        }
        return name.toLowerCase(Locale.ROOT);
    }

    public Optional<ServiceInfo> find(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(services.get(key(name)));
    }

    /** Static services of a task that have saved files somewhere, mapped to their node. */
    public Map<String, String> staticData(String task) {
        Map<String, String> result = new java.util.TreeMap<>();
        String prefix = key(task) + "-";
        settings.rawWithPrefix("static.node.").forEach((service, node) -> {
            if (service.startsWith(prefix)) {
                result.put(service, node);
            }
        });
        return result;
    }

    /* ---------------------------------------------------------------- stopped static services */

    private static final String HELD = "static.held.";

    /** The task a static service belongs to, from its name ("CityBuild-1" → CityBuild). */
    private Optional<ServiceTask> staticTask(String name) {
        int dash = name.lastIndexOf('-');
        if (dash <= 0 || !name.substring(dash + 1).matches("\\d{1,5}")) {
            return Optional.empty();
        }
        String taskKey = key(name.substring(0, dash));
        return tasks.list().stream().filter(t -> t.staticServices && key(t.name).equals(taskKey)).findFirst();
    }

    /** Static services with saved files that are not running – they stay manageable in the panel. */
    public List<ServiceInfo> stoppedStatic() {
        List<ServiceInfo> result = new ArrayList<>();
        settings.rawWithPrefix("static.node.").forEach((service, node) -> {
            if (services.containsKey(service)) {
                return;
            }
            staticTask(service).ifPresent(task -> {
                ServiceInfo info = new ServiceInfo();
                info.name = task.name + service.substring(service.lastIndexOf('-'));
                info.task = task.name;
                info.node = node;
                info.environment = task.environment;
                info.memoryMb = task.memoryMb;
                info.maxPlayers = task.maxPlayers;
                info.staticService = true;
                info.standalone = task.standalone;
                info.noBridge = !task.networkFeatures && !task.environment.proxy();
                info.version = task.version;
                info.build = task.build;
                info.state = ServiceState.STOPPED;
                info.held = settings.raw(HELD + service).isPresent();
                info.message = info.held ? "Angehalten – startet erst, wenn du ihn startest" : "Gestoppt";
                result.add(info);
            });
        });
        return result;
    }

    /** Running services plus stopped static ones, for the panel and the API. */
    public List<ServiceInfo> listWithStopped() {
        List<ServiceInfo> list = new ArrayList<>(services.values());
        list.addAll(stoppedStatic());
        list.sort(Comparator.comparing((ServiceInfo s) -> s.task.toLowerCase(Locale.ROOT)).thenComparing(s -> naturalKey(s.name)));
        return list;
    }

    /** A running service or a stopped static one. */
    public Optional<ServiceInfo> findAny(String name) {
        Optional<ServiceInfo> running = find(name);
        if (running.isPresent() || name == null) {
            return running;
        }
        return stoppedStatic().stream().filter(s -> s.name.equalsIgnoreCase(name)).findFirst();
    }

    /** Node holding the files of a service – also of a stopped static one. */
    public NodeHandle filesNode(String name) throws IOException {
        Optional<ServiceInfo> running = find(name);
        if (running.isPresent()) {
            return nodeOf(running.get());
        }
        String nodeName = settings.raw("static.node." + key(name))
                .orElseThrow(() -> new IOException("Service " + name + " nicht gefunden"));
        return nodes.handle(nodeName).filter(NodeHandle::connected)
                .orElseThrow(() -> new IOException("Node " + nodeName + " ist nicht verbunden"));
    }

    /** Hands changed "Dauerhafte Dateien" to the running services of a task, so their next stop saves them. */
    public void updatePersistentPaths(ServiceTask task) {
        if (task.staticServices) {
            return;
        }
        for (ServiceInfo info : byTask(task.name)) {
            try {
                nodeOf(info).updatePersistentPaths(info.name, task.persistentPaths);
                if (info.spec != null) {
                    info.spec.persistentPaths = List.copyOf(task.persistentPaths);
                }
            } catch (IOException | RuntimeException e) {
                LOG.warn("{}: dauerhafte Pfade nicht übernommen ({}) – gilt ab dem nächsten Start", info.name, e.getMessage());
            }
        }
    }

    /** Stopped static services of a task that wait for a manual start; the auto-scaler counts them as online. */
    public int heldCount(String task) {
        return (int) stoppedStatic().stream().filter(s -> s.held && s.task.equalsIgnoreCase(task)).count();
    }

    /** Stops a service from the panel or the API: a static one then waits until it is started again by hand. */
    public void stopAndHold(String name) throws IOException {
        ServiceInfo info = require(name);
        if (info.staticService) {
            settings.set(HELD + key(info.name), "true");
        }
        stop(info.name);
    }

    /** Starts a stopped static service again, on the node that holds its files. */
    public ServiceInfo startStatic(String name) throws IOException {
        ServiceTask task = staticTask(name).orElseThrow(() -> new IOException(name + " ist kein statischer Service"));
        String exact = task.name + name.substring(name.lastIndexOf('-'));
        return startNamed(task, exact, null);
    }

    /** Deletes the saved files of a stopped static service on the node it last ran on. */
    public synchronized void deleteStaticData(String name) throws IOException {
        if (backingUp.contains(key(name))) {
            throw new IOException("Service wird gerade gesichert");
        }
        if (services.containsKey(key(name))) {
            throw new IOException(name + " läuft noch – stoppe den Service zuerst");
        }
        String nodeName = settings.raw("static.node." + key(name)).orElse(nodes.localName());
        NodeHandle node = nodes.handle(nodeName)
                .orElseThrow(() -> new IOException("Node " + nodeName + " ist gerade nicht verbunden"));
        node.deleteStaticService(name);
        settings.remove("static.node." + key(name));
        settings.remove(HELD + key(name));
        markDirty();
    }

    public List<ServiceInfo> byTask(String task) {
        return services.values().stream().filter(s -> s.task.equalsIgnoreCase(task)).toList();
    }

    public List<String> console(String name, int lines) {
        RingBuffer<String> buffer = consoles.get(key(name));
        return buffer == null ? List.of() : buffer.tail(Math.max(1, Math.min(consoleLines, lines)));
    }

    public Map<String, String> taskStatus() {
        return Map.copyOf(taskStatus);
    }

    public void setTaskStatus(String task, String status) {
        if (status == null) {
            taskStatus.remove(task);
        } else {
            taskStatus.put(task, status);
        }
    }

    public int reservedOn(String node) {
        return services.values().stream().filter(s -> s.node.equalsIgnoreCase(node)).mapToInt(s -> s.memoryMb).sum();
    }

    public int countOn(String node) {
        return (int) services.values().stream().filter(s -> s.node.equalsIgnoreCase(node)).count();
    }

    public int onlinePlayers() {
        return services.values().stream().filter(ServiceInfo::proxy).mapToInt(s -> s.onlinePlayers).sum();
    }

    public boolean backedOff(String task) {
        Long until = backoffUntil.get(key(task));
        return until != null && until > System.currentTimeMillis();
    }

    /* ---------------------------------------------------------------- lifecycle */

    public ServiceInfo start(ServiceTask task) throws IOException {
        return startNamed(task, null, null, null);
    }

    /** Extra settings for one new service – from the plugin API or the REST API. */
    public record Overrides(List<String> templates, Map<String, String> env, Integer memoryMb, Integer maxPlayers,
                            Map<String, String> properties) {

        public Overrides {
            templates = templates == null ? List.of() : List.copyOf(templates);
            env = env == null ? Map.of() : Map.copyOf(env);
            properties = properties == null ? Map.of() : Map.copyOf(properties);
            if (templates.size() > 10 || templates.stream().anyMatch(t -> !t.matches("[A-Za-z0-9_\\-]{1,32}"))) {
                throw new IllegalArgumentException("Ungültige Templates (höchstens 10)");
            }
            if (env.size() > 30) {
                throw new IllegalArgumentException("Höchstens 30 Umgebungsvariablen");
            }
            env.forEach((key, value) -> {
                if (!key.matches("[A-Z_][A-Z0-9_]{0,63}") || key.startsWith("NEXONET_") || value == null || value.length() > 500) {
                    throw new IllegalArgumentException("Ungültige Umgebungsvariable: " + key);
                }
            });
            if (memoryMb != null && (memoryMb < 256 || memoryMb > 65536)) {
                throw new IllegalArgumentException("Speicher muss zwischen 256 und 65536 MB liegen");
            }
            if (maxPlayers != null && (maxPlayers < 1 || maxPlayers > 10000)) {
                throw new IllegalArgumentException("Spielerlimit muss zwischen 1 und 10000 liegen");
            }
            properties.forEach(ServiceManager::checkProperty);
        }

        public boolean empty() {
            return templates.isEmpty() && env.isEmpty() && memoryMb == null && maxPlayers == null && properties.isEmpty();
        }
    }

    public ServiceInfo start(ServiceTask task, Overrides overrides) throws IOException {
        if (overrides != null && !overrides.empty() && task.staticServices) {
            throw new IOException("Eigene Einstellungen pro Start gibt es nur für dynamische Tasks");
        }
        return startNamed(task, null, null, overrides);
    }

    static void checkProperty(String key, String value) {
        if (key == null || !key.matches("[A-Za-z0-9_.\\-]{1,32}")) {
            throw new IllegalArgumentException("Ungültiger Eigenschaftsname: " + key);
        }
        if (value != null && (value.length() > 256 || value.chars().anyMatch(c -> c < 32))) {
            throw new IllegalArgumentException("Wert für " + key + " ist zu lang (höchstens 256 Zeichen)");
        }
    }

    /** A plugin sets a property of its own service (null removes it). */
    public void setProperty(ServiceInfo info, String key, String value) {
        checkProperty(key, value);
        if (value == null) {
            info.properties.remove(key);
        } else {
            if (!info.properties.containsKey(key) && info.properties.size() >= 32) {
                throw new IllegalArgumentException("Höchstens 32 Eigenschaften pro Service");
            }
            info.properties.put(key, value);
        }
        markDirty();
    }

    private ServiceInfo startNamed(ServiceTask task, String forcedName, String preferredNode) throws IOException {
        return startNamed(task, forcedName, preferredNode, null);
    }

    private synchronized ServiceInfo startNamed(ServiceTask task, String forcedName, String preferredNode, Overrides overrides)
            throws IOException {
        if (backingUpTasks.contains(key(task.name))) throw new IOException("Task wird gerade gesichert oder wiederhergestellt");
        if (everythingLocked) throw new IOException("Ein vollständiger Export läuft – Services starten danach wieder");
        if (!task.environment.proxy() && !settings.eulaAccepted()) {
            throw new IOException("Die Minecraft-EULA wurde noch nicht akzeptiert (Einstellungen → Netzwerk)");
        }
        String name = forcedName != null ? forcedName : nextName(task);
        if (backingUp.contains(key(name))) {
            throw new IOException("Service wird gerade gesichert");
        }
        if (services.containsKey(key(name))) {
            throw new IOException("Service " + name + " läuft bereits");
        }
        if (task.staticServices && preferredNode == null) {
            preferredNode = settings.raw("static.node." + key(name)).orElse(null);
        }
        if (task.staticServices) {
            settings.remove(HELD + key(name)); // started again – the auto-scaler may look after it
        }
        NodeHandle node = nodes.select(task, preferredNode, this::reservedOn, this::countOn);
        StartGuard guard = startGuard;
        String blocked = guard == null ? null : guard.blocked(node.name(), task, name);
        if (blocked != null) {
            throw new IOException(blocked);
        }

        ServiceSpec spec = new ServiceSpec();
        spec.name = name;
        spec.task = task.name;
        spec.environment = task.environment;
        spec.version = task.version;
        spec.build = task.build;
        spec.customJar = task.customJar;
        spec.memoryMb = task.memoryMb;
        spec.preferredPort = task.startPort;
        spec.maxPlayers = task.maxPlayers;
        spec.staticService = task.staticServices;
        spec.standalone = task.standalone;
        spec.networkFeatures = task.networkFeatures;
        spec.whitelist = task.whitelist;
        spec.templates = new ArrayList<>(task.effectiveTemplates());
        spec.persistentPaths = new ArrayList<>(task.persistentPaths);
        spec.env = new java.util.LinkedHashMap<>(task.environmentVariables);
        de.jadenk.nexonet.node.netdb.NetworkDatabase netdb = networkDatabase;
        if (netdb != null && task.networkFeatures && "true".equals(settings.get(LuckPermsStorage.SETTING))) {
            netdb.access().ifPresent(a -> spec.luckpermsStorage = new java.util.LinkedHashMap<>(
                    LuckPermsStorage.values(a.kind().id, a.address(), a.database(), a.user(), a.password())));
        }
        if (task.databaseAccess && netdb != null) {
            netdb.access().ifPresent(access -> {
                spec.env.putAll(de.jadenk.nexonet.node.netdb.NetworkDatabase.environment(access));
                spec.placeholders = new java.util.LinkedHashMap<>(de.jadenk.nexonet.node.netdb.NetworkDatabase.placeholders(access));
            });
        }
        if (overrides != null) {
            spec.templates.addAll(overrides.templates());
            spec.env.putAll(overrides.env());
            if (overrides.memoryMb() != null) {
                spec.memoryMb = overrides.memoryMb();
            }
            if (overrides.maxPlayers() != null) {
                spec.maxPlayers = overrides.maxPlayers();
            }
        }
        spec.jvmPreset = task.jvmPreset;
        spec.jvmFlags = new ArrayList<>(task.jvmFlags);
        spec.processArgs = new ArrayList<>(task.processArgs);
        spec.javaRuntime = task.javaRuntime;
        spec.proxyType = settings.proxyType().name();
        spec.forwardingSecret = settings.forwardingSecret();
        spec.guardToken = settings.guardToken();
        spec.bridgeToken = Ids.token(32);
        spec.eulaAccepted = settings.eulaAccepted();

        ServiceInfo info = new ServiceInfo();
        info.name = name;
        info.task = task.name;
        info.node = node.name();
        info.environment = task.environment;
        info.memoryMb = spec.memoryMb;
        info.maxPlayers = spec.maxPlayers;
        info.staticService = task.staticServices;
        info.standalone = task.standalone;
        info.noBridge = spec.apartFromNetwork();
        info.version = task.version;
        info.build = task.build;
        info.bridgeToken = spec.bridgeToken;
        if (overrides != null) {
            info.properties.putAll(overrides.properties());
            info.overrides = overrides;
        }
        info.spec = spec;
        info.state = ServiceState.PREPARING;
        // Proxies reach backends through the internal address the backend's node advertises.
        info.host = node.stats().address();
        services.put(key(name), info);
        consoles.put(key(name), new RingBuffer<>(consoleLines));
        markDirty();
        try {
            node.startService(spec);
        } catch (IOException | RuntimeException e) {
            services.remove(key(name));
            markDirty();
            throw e instanceof IOException io ? io : new IOException(e.getMessage(), e);
        }
        if (task.staticServices) {
            settings.set("static.node." + key(name), node.name());
        }
        LOG.info("Starte {} auf {}", name, node.name());
        return info;
    }

    private String nextName(ServiceTask task) throws IOException {
        Set<Integer> used = new HashSet<>();
        for (ServiceInfo info : byTask(task.name)) {
            int dash = info.name.lastIndexOf('-');
            try {
                used.add(Integer.parseInt(info.name.substring(dash + 1)));
            } catch (NumberFormatException ignored) {
                // custom name
            }
        }
        int limit = task.maxOnline == -1 ? 10_000 : task.maxOnline;
        for (int i = 1; i <= limit; i++) {
            if (!used.contains(i)) {
                return task.name + "-" + i;
            }
        }
        throw new IOException("Höchstanzahl von " + task.name + " erreicht (" + task.maxOnline + ")");
    }

    private NodeHandle nodeOf(ServiceInfo info) throws IOException {
        return nodes.handle(info.node).filter(NodeHandle::connected)
                .orElseThrow(() -> new IOException("Node " + info.node + " ist nicht verbunden"));
    }

    private ServiceInfo require(String name) throws IOException {
        return find(name).orElseThrow(() -> new IOException("Service " + name + " nicht gefunden"));
    }

    public void stop(String name) throws IOException {
        ServiceInfo info = require(name);
        nodeOf(info).stopService(info.name);
    }

    public void kill(String name) throws IOException {
        ServiceInfo info = require(name);
        nodeOf(info).killService(info.name);
    }

    public void restart(String name) throws IOException {
        ServiceInfo info = require(name);
        String key = key(info.name);
        restartRequests.add(key);
        try {
            nodeOf(info).stopService(info.name);
        } catch (IOException | RuntimeException e) {
            restartRequests.remove(key);
            throw e;
        }
    }

    /** Warns players of one service, rather than the whole network. */
    public void announceServiceRestart(ServiceInfo info, int seconds, String reason) throws IOException {
        if (info.proxy()) {
            if (!info.bridgeConnected) throw new IOException("Proxy-Bridge nicht verbunden");
            nodeOf(info).sendBridge(info.name, Json.object().put("t", Protocol.BROADCAST)
                    .put("message", info.name + " startet in " + seconds + " Sekunden neu: " + reason));
        } else if (info.bridgeConnected && !info.bridgeOutdated) {
            nodeOf(info).sendBridge(info.name, Json.object().put("t", Protocol.RESTART_NOTICE)
                    .put("seconds", seconds).put("reason", reason).put("title", "Server startet neu"));
        } else {
            command(info.name, "say Server startet in " + seconds + " Sekunden neu: " + reason);
        }
    }

    public void command(String name, String line) throws IOException {
        ServiceInfo info = require(name);
        if (line == null || line.isBlank()) {
            throw new IOException("Leerer Befehl");
        }
        nodeOf(info).command(info.name, line.trim());
    }

    public NodeHandle nodeFor(String name) throws IOException {
        return nodeOf(require(name));
    }

    /** Stops all services of a task, e.g. before the task is deleted. */
    public void stopTask(String task) {
        for (ServiceInfo info : byTask(task)) {
            try {
                stop(info.name);
            } catch (IOException e) {
                LOG.debug("Stop von {} fehlgeschlagen: {}", info.name, e.getMessage());
            }
        }
    }

    /* ---------------------------------------------------------------- players */

    private Optional<ServiceInfo> proxyOf(String uuid) {
        return services.values().stream()
                .filter(ServiceInfo::proxy)
                .filter(s -> s.players.stream().anyMatch(p -> p.uuid().equalsIgnoreCase(uuid)))
                .findFirst();
    }

    public void sendPlayer(String uuid, String target) throws IOException {
        ServiceInfo targetInfo = require(target);
        if (targetInfo.proxy()) {
            throw new IOException("Spieler können nur auf Server verschoben werden, nicht auf Proxies");
        }
        ServiceInfo proxy = proxyOf(uuid).orElseThrow(() -> new IOException("Spieler ist auf keinem Proxy online"));
        nodeOf(proxy).sendBridge(proxy.name, Json.object().put("t", Protocol.CONNECT_PLAYER).put("uuid", uuid)
                .put("target", targetInfo.name));
    }

    /** Allocate destinations centrally so concurrent proxies do not reserve the same slots. */
    public void evacuateService(ServiceInfo source, java.util.Set<String> excluded) {
        int sent = 0;
        for (ServiceInfo proxy : services.values()) {
            if (!proxy.proxy() || proxy.state != ServiceState.RUNNING || !proxy.bridgeConnected) continue;
            if (!proxy.coordinatedEvacuation) {
                LOG.warn("{}: Proxy-Bridge unterstützt koordinierte Spieler-Verschiebung nicht; Proxy neu starten", proxy.name);
                continue;
            }
            var handle = nodes.handle(proxy.node).filter(NodeHandle::connected);
            if (handle.isEmpty()) continue;
            sent++;
            for (ServiceInfo.PlayerInfo player : proxy.players) {
                if (player.server() == null || !player.server().equalsIgnoreCase(source.name)) continue;
                Optional<EvacuationReservations.Reservation> reservation;
                synchronized (evacuationReservations) {
                    List<EvacuationReservations.Lobby> lobbies = services.values().stream()
                            .filter(info -> !info.proxy() && !info.standalone && info.state == ServiceState.RUNNING)
                            .filter(info -> !info.name.equalsIgnoreCase(source.name))
                            .filter(info -> excluded.stream().noneMatch(name -> name.equalsIgnoreCase(info.name)))
                            .flatMap(info -> tasks.find(info.task).stream().filter(task -> task.fallback && !task.maintenance)
                                    .map(task -> new EvacuationReservations.Lobby(info.name, task.fallbackPriority,
                                            info.onlinePlayers, info.maxPlayers)))
                            .toList();
                    reservation = evacuationReservations.reserve(player.uuid(), proxy.name, lobbies, System.currentTimeMillis());
                }
                if (reservation.isEmpty()) {
                    LOG.warn("Keine freie Lobby für {} vor Neustart von {}", player.name(), source.name);
                    continue;
                }
                var r = reservation.get();
                ObjectNode message = Json.object().put("t", Protocol.EVACUATE_SERVICE)
                        .put("source", source.name).put("reservation", r.id())
                        .put("uuid", r.player()).put("target", r.lobby());
                try {
                    handle.get().sendBridge(proxy.name, message);
                } catch (RuntimeException e) {
                    evacuationReservations.failed(r.id(), proxy.name);
                    LOG.warn("Spieler-Verschiebung für {} nicht zugestellt: {}", player.name(), e.getMessage());
                }
            }
        }
        if (sent == 0) LOG.warn("{}: Keine geeignete verbundene Proxy-Bridge für Spieler-Verschiebung", source.name);
    }

    public void kickPlayer(String uuid, String reason) throws IOException {
        ServiceInfo proxy = proxyOf(uuid).orElseThrow(() -> new IOException("Spieler ist auf keinem Proxy online"));
        nodeOf(proxy).sendBridge(proxy.name, Json.object().put("t", Protocol.KICK_PLAYER).put("uuid", uuid)
                .put("reason", reason == null || reason.isBlank() ? "Vom Server geworfen" : reason));
    }

    /** False for servers of tasks kept apart from the network: no ranks, network bans and mutes. */
    public boolean networkFeatures(ServiceInfo info) {
        return tasks.find(info.task).map(t -> t.networkFeatures).orElse(true);
    }

    /**
     * Tells every running game server that NexoNet restarts in {@code seconds}: servers with a current bridge
     * show a countdown, older ones get a console {@code say}. Proxies are left out, so nobody sees it twice.
     *
     * @return how many players are online on the servers that were told
     */
    public int announceRestart(int seconds, String reason) {
        int players = 0;
        for (ServiceInfo info : services.values()) {
            if (info.proxy() || info.state != ServiceState.RUNNING) {
                continue;
            }
            players += info.onlinePlayers;
            if (info.bridgeConnected && !info.bridgeOutdated) {
                nodes.handle(info.node).ifPresent(h -> h.sendBridge(info.name, Json.object()
                        .put("t", Protocol.RESTART_NOTICE).put("seconds", seconds).put("reason", reason)));
            } else {
                try {
                    command(info.name, "say NexoNet startet in " + seconds + " Sekunden neu - " + reason);
                } catch (IOException | RuntimeException e) {
                    LOG.debug("Neustart-Hinweis an {} nicht möglich: {}", info.name, e.getMessage());
                }
            }
        }
        return players;
    }

    public int broadcast(String message) {
        int count = 0;
        for (ServiceInfo info : services.values()) {
            if (info.proxy() && info.bridgeConnected) {
                nodes.handle(info.node).ifPresent(h -> h.sendBridge(info.name,
                        Json.object().put("t", Protocol.BROADCAST).put("message", message)));
                count++;
            }
        }
        return count;
    }

    /* ---------------------------------------------------------------- node events */

    @Override
    public void serviceState(String node, ServiceUpdate update) {
        ServiceInfo info = services.get(key(update.service()));
        if (info == null || !info.node.equalsIgnoreCase(node)) {
            return;
        }
        ServiceState previous = info.state;
        info.state = update.state();
        if (update.port() > 0) {
            info.port = update.port();
        }
        if (update.pid() > 0) {
            info.pid = update.pid();
        }
        info.exitCode = update.exitCode();
        if (update.message() != null) {
            info.message = update.message();
        }
        if (info.host == null) {
            info.host = nodes.handle(node).map(h -> h.stats().address()).orElse(null);
        }
        if (update.state() == ServiceState.RUNNING && previous != ServiceState.RUNNING) {
            info.startedAt = System.currentTimeMillis();
            info.lastPlayerSeen = System.currentTimeMillis();
            LOG.info("{} läuft auf {}:{}", info.name, node, info.port);
            notifyProxies(info);
        }
        if (!update.state().alive()) {
            services.remove(key(info.name), info);
            removeFromProxies(info);
            if (update.state() == ServiceState.CRASHED) {
                recordCrash(info);
                notify(de.jadenk.nexonet.node.notify.Notifier.Kind.CRASH, info.name + " ist abgestürzt",
                        (info.message == null ? "Unerwartet beendet" : info.message) + " · Node " + info.node
                                + (info.staticService ? "" : " · der Auto-Scaler startet bei Bedarf einen neuen"));
            }
            if (restartRequests.remove(key(info.name))) {
                tasks.find(info.task).ifPresent(task -> scheduler.schedule(() -> {
                    try {
                        startNamed(task, info.name, info.staticService ? info.node : null, info.overrides);
                    } catch (IOException e) {
                        LOG.warn("Neustart von {} fehlgeschlagen: {}", info.name, e.getMessage());
                    }
                }, 1, TimeUnit.SECONDS));
            }
        }
        markDirty();
    }

    private void recordCrash(ServiceInfo info) {
        Deque<Long> list = crashes.computeIfAbsent(key(info.task), k -> new ArrayDeque<>());
        long now = System.currentTimeMillis();
        synchronized (list) {
            list.addLast(now);
            while (!list.isEmpty() && now - list.peekFirst() > 120_000) {
                list.removeFirst();
            }
            if (list.size() >= 3) {
                backoffUntil.put(key(info.task), now + 60_000);
                taskStatus.put(info.task, "Mehrere Abstürze in kurzer Zeit – automatische Starts pausieren 60 Sekunden");
                audit.system("service.crashloop", info.task, info.message);
                notify(de.jadenk.nexonet.node.notify.Notifier.Kind.CRASHLOOP, info.task + ": mehrere Abstürze hintereinander",
                        "Automatische Starts pausieren 60 Sekunden. Letzter Fehler: " + (info.message == null ? "unbekannt" : info.message));
                list.clear();
            }
        }
    }

    @Override
    public void serviceLog(String node, String service, List<String> lines) {
        ServiceInfo info = services.get(key(service));
        if (info != null && !info.node.equalsIgnoreCase(node)) {
            return;
        }
        RingBuffer<String> buffer = consoles.computeIfAbsent(key(service), k -> new RingBuffer<>(consoleLines));
        buffer.addAll(lines);
        events.publish("console:" + key(service), lines);
    }

    @Override
    public void serviceStats(String node, String service, double cpu, long rss) {
        ServiceInfo info = services.get(key(service));
        if (info != null && info.node.equalsIgnoreCase(node)) {
            info.cpu = cpu;
            info.rss = rss;
            markDirty();
        }
    }

    @Override
    public void bridgeConnected(String node, String service) {
        ServiceInfo info = services.get(key(service));
        if (info == null) {
            return;
        }
        info.bridgeConnected = true;
        nodes.handle(node).ifPresent(handle -> {
            ObjectNode welcome = Json.object();
            welcome.put("t", Protocol.WELCOME);
            welcome.put("service", info.name);
            welcome.put("task", info.task);
            welcome.put("node", info.node);
            welcome.put("proxy", info.proxy());
            welcome.set("network", network(info));
            handle.sendBridge(info.name, welcome);
            if (info.proxy()) {
                handle.sendBridge(info.name, servicesMessage());
            }
            // Servers kept apart from the network (e.g. hosted for friends) get neither ranks nor bans and mutes.
            boolean network = networkFeatures(info);
            de.jadenk.nexonet.node.ranks.RankService r = ranks;
            if (r != null && network) {
                handle.sendBridge(info.name, r.snapshot());
            }
            de.jadenk.nexonet.node.moderation.PunishmentService p = punishments;
            if (p != null && network) {
                handle.sendBridge(info.name, p.snapshot());
            }
        });
        markDirty();
    }

    @Override
    public void bridgeDisconnected(String node, String service) {
        ServiceInfo info = services.get(key(service));
        if (info != null) {
            info.bridgeConnected = false;
            info.coordinatedEvacuation = false;
            markDirty();
        }
        de.jadenk.nexonet.node.ranks.RankService r = ranks;
        if (r != null) {
            r.bridgeDisconnected(service);
        }
    }

    @Override
    public void bridgeMessage(String node, String service, JsonNode message) {
        ServiceInfo info = services.get(key(service));
        if (info == null || !info.node.equalsIgnoreCase(node)) {
            return;
        }
        switch (message.path("t").asText()) {
            case Protocol.PLAYERS -> {
                List<ServiceInfo.PlayerInfo> players = new ArrayList<>();
                for (JsonNode player : message.path("players")) {
                    if (players.size() >= 5000) {
                        break;
                    }
                    players.add(new ServiceInfo.PlayerInfo(player.path("u").asText(), player.path("n").asText(),
                            player.path("s").asText(null)));
                }
                int before = info.onlinePlayers;
                info.players = List.copyOf(players);
                var history = playerHistory;
                if (history != null && info.proxy()) {
                    try {
                        history.seen(info.players);
                    } catch (RuntimeException e) {
                        LOG.debug("Spielerverlauf nicht gespeichert", e);
                    }
                }
                synchronized (evacuationReservations) {
                    info.onlinePlayers = Math.max(0, message.path("online").asInt(players.size()));
                    if (message.has("max")) {
                        info.maxPlayers = message.path("max").asInt(info.maxPlayers);
                    }
                    if (!info.proxy()) evacuationReservations.observed(info.name, players);
                }
                if (info.onlinePlayers > 0) {
                    info.lastPlayerSeen = System.currentTimeMillis();
                }
                if (before != info.onlinePlayers && !info.proxy()) {
                    proxyUpdates.add(key(info.name));
                }
            }
            case Protocol.API_REQUEST -> {
                var api = pluginApi;
                if (api != null) {
                    api.handle(info, message, reply -> {
                        try {
                            nodeOf(info).sendBridge(info.name, reply);
                        } catch (IOException e) {
                            LOG.debug("API-Antwort an {} nicht zugestellt", info.name);
                        }
                    });
                }
                return;
            }
            case Protocol.DISCORD_VERIFY -> {
                DiscordVerifier verifier = discordVerifier;
                if (!info.proxy() || !networkFeatures(info)) return;
                String uuid = message.path("uuid").asText("");
                String player = message.path("name").asText("");
                String code = message.path("code").asText("");
                Threads.daemon("discord-verify", () -> {
                    String text = verifier == null ? "<red>Die Discord-Verknüpfung ist nicht eingerichtet."
                            : verifier.verify(uuid, player, code);
                    ObjectNode reply = Json.object().put("t", Protocol.DISCORD_RESULT).put("uuid", uuid).put("message", text);
                    nodes.handle(info.node).ifPresent(h -> h.sendBridge(info.name, reply));
                });
                return;
            }
            case Protocol.PROXY_COMMANDS -> {
                {
                    List<String> commands = new ArrayList<>();
                    for (JsonNode command : message.path("list")) {
                        String name = command.asText("").toLowerCase(Locale.ROOT);
                        if (name.matches("[a-z0-9_\\-.:]{1,48}") && commands.size() < 500) {
                            commands.add(name);
                        }
                    }
                    info.proxyCommands = List.copyOf(commands);
                }
            }
            case Protocol.PERM_CHANGE, Protocol.PERM_STATUS -> {
                de.jadenk.nexonet.node.ranks.RankService r = ranks;
                if (r != null && networkFeatures(info)) { // their own LuckPerms stays theirs
                    r.onBridgeMessage(info, message);
                }
            }
            case Protocol.METRICS -> {
                if (message.has("tps")) {
                    info.tps = message.path("tps").asDouble();
                }
                if (message.has("mspt")) {
                    info.mspt = message.path("mspt").asDouble();
                }
                info.heapUsed = message.path("heapUsed").asLong(info.heapUsed);
                info.heapMax = message.path("heapMax").asLong(info.heapMax);
            }
            case Protocol.READY -> {
                // The node marks the service running; here only the bridge version is noted.
                info.bridgeVersion = message.path("version").asText("");
                info.coordinatedEvacuation = info.proxy() && message.path("coordinatedEvacuation").asBoolean(false);
                String head = de.jadenk.nexonet.node.Version.get();
                info.bridgeOutdated = !head.equals("dev") && !head.equals(info.bridgeVersion);
            }
            case Protocol.EVACUATE_RESULT -> {
                if (info.proxy() && !message.path("success").asBoolean(false)) {
                    evacuationReservations.failed(message.path("reservation").asText(""), info.name);
                }
            }
            default -> {
                // PONG needs no action
            }
        }
        markDirty();
    }

    /* ---------------------------------------------------------------- cluster sync */

    @Override
    public void sync(String node, List<ClusterServer.SyncedService> reported) {
        Set<String> seen = new HashSet<>();
        for (ClusterServer.SyncedService synced : reported) {
            ServiceSpec spec = synced.spec();
            if (spec == null || spec.name == null) {
                continue;
            }
            seen.add(key(spec.name));
            ServiceInfo info = services.get(key(spec.name));
            if (info == null) {
                info = new ServiceInfo();
                info.name = spec.name;
                info.task = spec.task;
                info.node = node;
                info.environment = spec.environment;
                info.memoryMb = spec.memoryMb;
                info.maxPlayers = spec.maxPlayers;
                info.staticService = spec.staticService;
                info.standalone = spec.standalone;
                info.noBridge = spec.apartFromNetwork();
                info.version = spec.version;
                info.build = spec.build;
                info.bridgeToken = spec.bridgeToken;
                info.spec = spec;
                info.message = "Nach Neuverbindung übernommen";
                services.put(key(spec.name), info);
                consoles.putIfAbsent(key(spec.name), new RingBuffer<>(consoleLines));
                LOG.info("Service {} von Node {} übernommen", spec.name, node);
            }
            info.state = synced.state();
            info.port = synced.port();
            info.pid = synced.pid();
            if (info.state == ServiceState.RUNNING) {
                notifyProxies(info);
            }
        }
        for (ServiceInfo info : List.copyOf(services.values())) {
            if (info.node.equalsIgnoreCase(node) && !seen.contains(key(info.name))) {
                info.state = ServiceState.CRASHED;
                info.message = "Während der Trennung beendet";
                services.remove(key(info.name), info);
                removeFromProxies(info);
            }
        }
        markDirty();
    }

    private void nodeDisconnected(String node) {
        notify(de.jadenk.nexonet.node.notify.Notifier.Kind.NODE, "Node " + node + " ist getrennt",
                "Ihre Services sind nicht erreichbar, bis sich die Node wieder verbindet.");
        for (ServiceInfo info : services.values()) {
            if (info.node.equalsIgnoreCase(node)) {
                info.message = "Node getrennt – warte auf Neuverbindung";
                info.bridgeConnected = false;
            }
        }
        markDirty();
        scheduler.schedule(() -> {
            if (nodes.handle(node).map(NodeHandle::connected).orElse(false)) {
                return;
            }
            for (ServiceInfo info : List.copyOf(services.values())) {
                if (info.node.equalsIgnoreCase(node)) {
                    services.remove(key(info.name), info);
                    removeFromProxies(info);
                    LOG.warn("{} gilt als verloren (Node {} getrennt)", info.name, node);
                }
            }
            markDirty();
        }, 90, TimeUnit.SECONDS);
    }

    /* ---------------------------------------------------------------- proxy updates */

    private ObjectNode view(ServiceInfo info) {
        Optional<ServiceTask> task = tasks.find(info.task);
        ObjectNode node = Json.object();
        node.put("name", info.name);
        node.put("task", info.task);
        node.put("host", info.host == null ? "127.0.0.1" : info.host);
        node.put("port", info.port);
        node.put("state", info.state.name());
        node.put("environment", info.environment.name());
        node.put("proxy", info.proxy());
        node.put("standalone", info.standalone);
        node.put("fallback", task.map(t -> t.fallback).orElse(false));
        node.put("fallbackPriority", task.map(t -> t.fallbackPriority).orElse(0));
        node.put("maintenance", task.map(t -> t.maintenance).orElse(false));
        node.put("onlinePlayers", info.onlinePlayers);
        node.put("maxPlayers", info.maxPlayers);
        return node;
    }

    private ObjectNode servicesMessage() {
        ObjectNode message = Json.object();
        message.put("t", Protocol.SERVICES);
        ArrayNode list = message.putArray("list");
        for (ServiceInfo info : services.values()) {
            if (!info.proxy() && !info.standalone && info.state == ServiceState.RUNNING) {
                list.add(view(info));
            }
        }
        message.put("onlinePlayers", onlinePlayers());
        return message;
    }

    private ObjectNode network(ServiceInfo proxy) {
        ObjectNode network = Json.object();
        network.put("t", Protocol.NETWORK);
        network.put("name", settings.get("network.name"));
        network.put("motd", settings.get("network.motd"));
        network.put("motd2", settings.get("network.motdSecondLine"));
        network.put("maintenanceMotd", settings.get("network.maintenanceMotd"));
        network.put("maintenanceKick", settings.get("network.maintenanceKick"));
        network.put("fullKick", settings.get("network.fullKick"));
        network.put("noFallbackKick", settings.get("network.noFallbackKick"));
        network.put("maxPlayers", settings.integer("network.maxPlayers", 500));
        network.put("globalPlayerCount", settings.bool("network.globalPlayerCount"));
        network.put("hubCommand", settings.bool("network.hubCommand"));
        network.put("discord", discordActive.getAsBoolean());
        network.set("commands", Json.tree(settings.get("network.commandRules").isBlank() ? "[]" : settings.get("network.commandRules")));
        network.put("commandDenied", settings.get("network.commandDenied"));
        network.put("onlinePlayers", onlinePlayers());
        network.put("maintenance", de.jadenk.nexonet.node.scheduler.MaintenanceSchedule
                .parse(settings.get("network.maintenanceSchedule")).active(java.time.Instant.now())
                || (proxy != null && tasks.find(proxy.task).map(t -> t.maintenance).orElse(false)));
        return network;
    }

    private void notifyProxies(ServiceInfo info) {
        if (info.proxy() || info.standalone) {
            return;
        }
        ObjectNode message = Json.object();
        message.put("t", Protocol.SERVICE_UPDATE);
        message.set("service", view(info));
        message.put("onlinePlayers", onlinePlayers());
        broadcastToProxies(message);
    }

    private void removeFromProxies(ServiceInfo info) {
        if (info.proxy() || info.standalone) {
            return;
        }
        broadcastToProxies(Json.object().put("t", Protocol.SERVICE_REMOVE).put("name", info.name));
    }

    private void broadcastToProxies(JsonNode message) {
        for (NodeHandle handle : nodes.connected()) {
            handle.broadcastProxies(message);
        }
    }

    /** Commands the running proxies know, for the rule editor in the panel. */
    public java.util.SortedSet<String> proxyCommands() {
        java.util.SortedSet<String> all = new java.util.TreeSet<>();
        services.values().stream().filter(ServiceInfo::proxy).forEach(info -> all.addAll(info.proxyCommands));
        return all;
    }

    /** What the console of a service can complete: its commands, players and service names. */
    public java.util.Map<String, Object> completions(ServiceInfo info) {
        java.util.LinkedHashSet<String> players = new java.util.LinkedHashSet<>();
        info.players.forEach(p -> players.add(p.name()));
        services.values().forEach(other -> other.players.forEach(p -> players.add(p.name())));
        java.util.SortedSet<String> commands = new java.util.TreeSet<>(info.proxyCommands);
        return java.util.Map.of("commands", commands, "players", List.copyOf(players),
                "services", services.values().stream().map(s -> s.name).sorted().toList());
    }

    /** Sends network settings and the global player count to every proxy. Called periodically. */
    public void refreshProxies() {
        for (ServiceInfo info : services.values()) {
            if (info.proxy() && info.bridgeConnected) {
                nodes.handle(info.node).ifPresent(h -> h.sendBridge(info.name, network(info)));
            }
        }
    }

    private void taskChanged(ServiceTask task) {
        for (ServiceInfo info : byTask(task.name)) {
            if (info.proxy() && info.bridgeConnected) {
                nodes.handle(info.node).ifPresent(h -> h.sendBridge(info.name, network(info)));
            } else if (info.state == ServiceState.RUNNING) {
                notifyProxies(info);
            }
        }
    }

    private void markDirty() {
        dirty = true;
    }

    private void flush() {
        try {
            if (!proxyUpdates.isEmpty()) {
                for (String name : List.copyOf(proxyUpdates)) {
                    proxyUpdates.remove(name);
                    ServiceInfo info = services.get(name);
                    if (info != null && info.state == ServiceState.RUNNING) {
                        notifyProxies(info);
                    }
                }
            }
            if (dirty) {
                dirty = false;
                apiDirty = true;
                events.publish(EventBus.SERVICES, listWithStopped());
            }
            if (apiDirty && System.currentTimeMillis() - lastApiPush >= 1500) {
                pushApiEvents();
            }
        } catch (RuntimeException e) {
            LOG.debug("Flush fehlgeschlagen", e);
        }
    }

    public void shutdown() {
        scheduler.shutdownNow();
    }
}
