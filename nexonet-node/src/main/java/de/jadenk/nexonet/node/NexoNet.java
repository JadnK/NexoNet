package de.jadenk.nexonet.node;

import de.jadenk.nexonet.node.audit.AuditLog;
import de.jadenk.nexonet.node.auth.SessionService;
import de.jadenk.nexonet.node.auth.UserService;
import de.jadenk.nexonet.node.bridge.BridgeServer;
import de.jadenk.nexonet.node.cli.ConsoleCommands;
import de.jadenk.nexonet.node.cluster.ClusterClient;
import de.jadenk.nexonet.node.cluster.ClusterServer;
import de.jadenk.nexonet.node.cluster.LocalNodeHandle;
import de.jadenk.nexonet.node.cluster.NodeManager;
import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.db.Database;
import de.jadenk.nexonet.node.events.EventBus;
import de.jadenk.nexonet.node.jobs.JobManager;
import de.jadenk.nexonet.node.marketplace.MarketplaceService;
import de.jadenk.nexonet.node.scheduler.AutoScaler;
import de.jadenk.nexonet.node.service.LocalServiceHost;
import de.jadenk.nexonet.node.service.ServiceManager;
import de.jadenk.nexonet.node.service.ServiceResources;
import de.jadenk.nexonet.node.service.ServiceSpec;
import de.jadenk.nexonet.node.settings.SettingsService;
import de.jadenk.nexonet.node.software.JavaRuntimes;
import de.jadenk.nexonet.node.software.SoftwareRepository;
import de.jadenk.nexonet.node.task.TaskService;
import de.jadenk.nexonet.node.template.TemplateService;
import de.jadenk.nexonet.node.util.Ids;
import de.jadenk.nexonet.node.util.SafeFs;
import de.jadenk.nexonet.node.update.Updater;
import de.jadenk.nexonet.node.ranks.RankService;
import de.jadenk.nexonet.node.web.WebServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Entry point. The same jar runs as head node (web panel, database, orchestration – and usually
 * services as well) or as worker node that only runs services for a head.
 *
 * <pre>
 *   java -jar NexoNet.jar                                   # head node in the current folder
 *   java -jar NexoNet.jar --worker --head ws://10.0.0.1:2560 --name node-2 --secret …
 * </pre>
 */
public final class NexoNet {

    private static Logger log;
    /** Players see this countdown on every server before an update restarts NexoNet. */
    static final int RESTART_COUNTDOWN_SECONDS = 10;
    /** Kept for the relaunch after an update. */
    private static String[] programArgs = new String[0];

    private final List<Runnable> shutdownSteps = new ArrayList<>();

    /** Ends the process from a separate thread so the caller (e.g. an HTTP request) can finish. */
    static void exitAsync(int code) {
        Thread thread = new Thread(() -> System.exit(code), "nexonet-exit");
        thread.setDaemon(false);
        thread.start();
    }

    public static void main(String[] args) throws Exception {
        programArgs = args.clone();
        Arguments arguments = Arguments.parse(args);
        if (arguments.version) {
            System.out.println("NexoNet " + Version.get());
            return;
        }
        if (arguments.help) {
            printHelp();
            return;
        }
        Path dataDir = arguments.dataDir.toAbsolutePath().normalize();
        Files.createDirectories(dataDir);
        System.setProperty("nexonet.logs", dataDir.resolve("logs").toString());
        log = LoggerFactory.getLogger(NexoNet.class);
        new NexoNet().run(dataDir, arguments);
    }

    private static void printHelp() {
        System.out.println("""
                NexoNet %s – Minecraft-Cloud mit Web-Panel

                  java -jar NexoNet.jar [Optionen]

                Optionen:
                  --data <ordner>       Datenordner (Standard: aktueller Ordner oder $NEXONET_DATA)
                  --port <port>         Port des Web-Panels (Standard 8080, wird in config.json gespeichert)
                  --worker              Als Worker-Node starten (ohne Web-Panel)
                  --head <adresse>      wss://host:port des Head-Nodes (nur mit --worker)
                  --allow-insecure-cluster  WS im geschützten VPN ausdrücklich erlauben
                  --name <name>         Name dieser Node
                  --secret <secret>     Secret der Node aus dem Panel (nur mit --worker)
                  --version             Version anzeigen
                """.formatted(Version.get()));
    }

    private void run(Path dataDir, Arguments arguments) throws Exception {
        // an import checked on the setup page takes the place of the empty installation before anything is loaded
        de.jadenk.nexonet.node.backup.ImportService.applyPending(dataDir);
        Path configFile = dataDir.resolve("config.json");
        boolean firstStart = !Files.exists(configFile);
        NodeConfig config = NodeConfig.load(configFile);
        boolean changed = arguments.applyTo(config);
        if (changed || firstStart) {
            config.save(configFile);
        }
        restrict(configFile);
        log.info("NexoNet {} startet als {} '{}' in {}", Version.get(),
                config.role == NodeConfig.Role.HEAD ? "Head-Node" : "Worker-Node", config.nodeName, dataDir);

        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown, "nexonet-shutdown"));
        JavaRuntimes java = new JavaRuntimes(dataDir.resolve("java"), config, configFile);
        java.detect();

        if (config.role == NodeConfig.Role.WORKER) {
            startWorker(dataDir, config, java);
        } else {
            startHead(dataDir, config, configFile, java);
        }
    }

    /* ---------------------------------------------------------------- worker */

    private void startWorker(Path dataDir, NodeConfig config, JavaRuntimes java) throws IOException {
        if (config.cluster.headAddress.isBlank() || config.cluster.secret.isBlank()) {
            log.error("Worker braucht --head und --secret (oder cluster.headAddress/cluster.secret in config.json)");
            System.exit(2);
        }
        ClusterClient client = new ClusterClient(config, dataDir);
        LocalServiceHost host = new LocalServiceHost(config.nodeName, config, dataDir, client, java, client);
        BridgeServer bridge = new BridgeServer(config.nodeName, config, host, client);
        bridge.start();
        client.bind(host, bridge);
        // Workers follow the head node's version automatically.
        Updater updater = new Updater(programArgs, NexoNet::exitAsync);
        client.setUpdater(updater);
        client.onHeadVersion(updater::followHead);
        client.start();
        shutdownSteps.add(host::shutdown);
        shutdownSteps.add(client::stop);
        shutdownSteps.add(bridge::stop);
        new ConsoleCommands(null, host).start();
    }

    /* ---------------------------------------------------------------- head */

    private void startHead(Path dataDir, NodeConfig config, Path configFile, JavaRuntimes java) throws Exception {
        Path dbFile = dataDir.resolve("nexonet.db");
        Database db = new Database(dbFile);
        db.migrate();
        restrict(dbFile);
        shutdownSteps.add(db::close);

        EventBus events = new EventBus();
        SettingsService settings = new SettingsService(db);
        UserService users = new UserService(db);
        users.ensureDefaultRoles();
        if (settings.raw("migration.taskEditSplit").isEmpty()) {
            int roles = users.splitTaskEditGrants();
            settings.set("migration.taskEditSplit", "1");
            settings.set("migration.taskJavaSplit", "1"); // the split above already includes tasks.java …
            settings.set("migration.taskBuildSplit", "1"); // … and tasks.build
            if (roles > 0) {
                log.info("{} Rolle(n) mit tasks.edit behalten Speicher, Software, Java und Erweitertes (neue Teilrechte vergeben)", roles);
            }
        }
        if (settings.raw("migration.taskJavaSplit").isEmpty()) {
            int roles = users.grantAlongside("tasks.software", "tasks.java");
            settings.set("migration.taskJavaSplit", "1");
            if (roles > 0) {
                log.info("{} Rolle(n) mit tasks.software behalten Java und Startparameter (tasks.java vergeben)", roles);
            }
        }
        if (settings.raw("migration.taskBuildSplit").isEmpty()) {
            int roles = users.grantAlongside("tasks.software", "tasks.build");
            settings.set("migration.taskBuildSplit", "1");
            if (roles > 0) {
                log.info("{} Rolle(n) mit tasks.software behalten den Build (tasks.build vergeben)", roles);
            }
        }
        SessionService sessions = new SessionService(db, settings::sessionTtl);
        AuditLog audit = new AuditLog(db, events);
        TaskService tasks = new TaskService(db, events);
        de.jadenk.nexonet.node.auth.PermissionSet.useIndex(tasks);
        TemplateService templates = new TemplateService(dataDir.resolve("templates"));
        templates.ensureDefaults();
        de.jadenk.nexonet.node.util.FileAccess.check(dataDir);
        SoftwareRepository software = new SoftwareRepository(dataDir.resolve("software"), java);
        JobManager jobs = new JobManager(events);
        shutdownSteps.add(jobs::shutdown);
        NodeManager nodes = new NodeManager(db, events, config.nodeName);
        ServiceManager services = new ServiceManager(tasks, nodes, settings, events, audit, config.services.consoleBufferLines);
        MarketplaceService marketplace = new MarketplaceService(dataDir.resolve("cache").resolve("marketplace"));

        ServiceResources resources = new ServiceResources() {
            @Override
            public SoftwareRepository.Resolved software(ServiceSpec spec, JobManager.Reporter reporter) throws IOException {
                return software.ensure(spec.environment.software(), spec.version, spec.build, spec.customJar, reporter);
            }

            @Override
            public void copyTemplate(String template, Path target, boolean keepExisting) throws IOException {
                if (!templates.exists(template)) throw new IOException("Template nicht gefunden: " + template);
                templates.copyInto(template, target, keepExisting ? SafeFs.ONLY_PLUGIN_JARS : SafeFs.ALWAYS);
            }
        };

        LocalServiceHost host = null;
        BridgeServer bridge = null;
        if (config.resources.hostServices) {
            host = new LocalServiceHost(config.nodeName, config, dataDir, resources, java, services);
            bridge = new BridgeServer(config.nodeName, config, host, services);
            bridge.start();
            nodes.setLocal(new LocalNodeHandle(config.nodeName, host, bridge, config.advertisedInternalHost()));
        }

        ClusterServer cluster = new ClusterServer(config, nodes, services, services, templates, software);
        if (nodes.hasWorkers()) {
            cluster.start();
        }

        AutoScaler autoScaler = new AutoScaler(tasks, services);
        de.jadenk.nexonet.node.scheduler.RestartScheduler restarts =
                new de.jadenk.nexonet.node.scheduler.RestartScheduler(tasks, services, settings);
        de.jadenk.nexonet.node.scheduler.MaintenanceScheduler maintenance =
                new de.jadenk.nexonet.node.scheduler.MaintenanceScheduler(settings, services);
        Updater updater = new Updater(programArgs, NexoNet::exitAsync);
        // In-game ranks: NexoNet keeps them and pushes them to LuckPerms on every server and proxy.
        RankService ranks = new RankService(db, audit, settings);
        ranks.setBroadcaster(services::broadcastToBridges);
        services.setRanks(ranks);
        de.jadenk.nexonet.node.ranks.PlayerHistory playerHistory = new de.jadenk.nexonet.node.ranks.PlayerHistory(db);
        services.setPlayerHistory(playerHistory);
        // Discord notifications and network-wide bans and mutes
        de.jadenk.nexonet.node.notify.MailService mail = new de.jadenk.nexonet.node.notify.MailService(settings, users);
        shutdownSteps.add(mail::shutdown);
        de.jadenk.nexonet.node.notify.Notifier notifier = new de.jadenk.nexonet.node.notify.Notifier(settings, mail);
        services.setNotifier(notifier);
        ranks.setOnPending(text -> notifier.send(de.jadenk.nexonet.node.notify.Notifier.Kind.PENDING,
                "Rang-Änderung aus dem Spiel wartet auf Freigabe", text + " – Panel → Ränge → Aus dem Spiel"));
        updater.onAvailable(release -> notifier.send(de.jadenk.nexonet.node.notify.Notifier.Kind.UPDATE,
                "NexoNet " + release.version() + " ist verfügbar", "Installiert ist " + Version.get()
                        + ". Im Panel unter Einstellungen → Updates installieren."));
        de.jadenk.nexonet.node.moderation.PunishmentService punishments = new de.jadenk.nexonet.node.moderation.PunishmentService(db);
        punishments.setBroadcaster(services::broadcastToBridges);
        services.setPunishments(punishments);
        de.jadenk.nexonet.node.netdb.NetworkDatabase netdb = new de.jadenk.nexonet.node.netdb.NetworkDatabase(settings, config, dataDir);
        services.setNetworkDatabase(netdb);
        netdb.startIfManaged(de.jadenk.nexonet.node.backup.ImportService.pendingNetdb(dataDir));
        HeadServices.SetupState setup = new HeadServices.SetupState(null);
        HeadServices head = new HeadServices(dataDir, config, configFile, db, events, settings, users, sessions, audit,
                tasks, templates, software, java, jobs, nodes, services, marketplace, cluster, autoScaler, updater, ranks,
                playerHistory, notifier, mail, punishments, netdb, setup, System.currentTimeMillis());

        // Plugins on the servers call the network through their bridge – checked against the task's API grants.
        services.setPluginApi(new de.jadenk.nexonet.node.pluginapi.PluginApi(head));
        WebServer web = new WebServer(head);
        web.start();

        // Order matters on shutdown: stop scheduling, stop servers, then close the database.
        final LocalServiceHost finalHost = host;
        final BridgeServer finalBridge = bridge;
        shutdownSteps.add(0, () -> {
            autoScaler.stop();
            restarts.stop();
            maintenance.stop();
            if (finalHost != null) {
                finalHost.shutdown();
            }
            services.shutdown();
            web.stop();
            cluster.stop();
            if (finalBridge != null) {
                finalBridge.stop();
            }
        });

        if (users.countUsers() == 0) {
            String token = Ids.readableCode(12);
            setup.set(token);
            Path tokenFile = dataDir.resolve("setup-token.txt");
            Files.writeString(tokenFile, token + "\n");
            restrict(tokenFile);
            String url = "http://<server-ip>:" + config.web.port + "/setup";
            log.info("""

                    ┌───────────────────────────────────────────────────────────┐
                      NexoNet ist bereit für die Einrichtung.
                      Öffne {} im Browser
                      und gib diesen Setup-Code ein:   {}
                      (steht auch in setup-token.txt)
                    └───────────────────────────────────────────────────────────┘""", url, token);
        }
        autoScaler.start();
        restarts.start();
        maintenance.start();
        // Players get a 10 second countdown on every server before an update restarts NexoNet (and its servers).
        updater.beforeRestart(() -> {
            int players = services.announceRestart(RESTART_COUNTDOWN_SECONDS, "Softwareupdate");
            if (players > 0) {
                log.info("Update: {} Spieler online – Neustart in {} Sekunden", players, RESTART_COUNTDOWN_SECONDS);
                try {
                    Thread.sleep(RESTART_COUNTDOWN_SECONDS * 1000L + 500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        updater.startAutoCheck(() -> !"false".equals(settings.get("updates.check")));
        if (!config.resources.hostServices) {
            log.info("Diese Head-Node startet selbst keine Services – nur verbundene Worker werden genutzt.");
        }
        audit.system("node.start", config.nodeName, "Version " + Version.get());
        new ConsoleCommands(head, host).start();
    }

    private void shutdown() {
        if (log != null) {
            log.info("NexoNet fährt herunter …");
        }
        for (Runnable step : shutdownSteps) {
            try {
                step.run();
            } catch (RuntimeException e) {
                if (log != null) {
                    log.warn("Fehler beim Herunterfahren: {}", e.getMessage());
                }
            }
        }
        // After an update without systemd: start the new version once everything is released.
        Updater.runPendingRelaunch();
    }

    /** Owner-only permissions for files with secrets (no-op on Windows). */
    static void restrict(Path file) {
        try {
            if (Files.exists(file)) {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            }
        } catch (UnsupportedOperationException | IOException ignored) {
            // not a POSIX file system
        }
    }

    /* ---------------------------------------------------------------- arguments */

    static final class Arguments {
        Path dataDir;
        boolean worker;
        boolean version;
        boolean help;
        boolean allowInsecureCluster;
        String head;
        String name;
        String secret;
        Integer port;

        static Arguments parse(String[] args) {
            Arguments a = new Arguments();
            String env = System.getenv("NEXONET_DATA");
            a.dataDir = env == null || env.isBlank() ? Path.of("") : Path.of(env);
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg.toLowerCase(Locale.ROOT)) {
                    case "--data" -> a.dataDir = Path.of(next(args, ++i, arg));
                    case "--worker" -> a.worker = true;
                    case "--allow-insecure-cluster" -> a.allowInsecureCluster = true;
                    case "--head" -> a.head = next(args, ++i, arg);
                    case "--name" -> a.name = next(args, ++i, arg);
                    case "--secret" -> a.secret = next(args, ++i, arg);
                    case "--port" -> a.port = Integer.parseInt(next(args, ++i, arg));
                    case "--version", "-v" -> a.version = true;
                    case "--help", "-h" -> a.help = true;
                    default -> {
                        System.err.println("Unbekannte Option: " + arg);
                        a.help = true;
                    }
                }
            }
            return a;
        }

        private static String next(String[] args, int index, String option) {
            if (index >= args.length) {
                throw new IllegalArgumentException(option + " braucht einen Wert");
            }
            return args[index];
        }

        boolean applyTo(NodeConfig config) {
            boolean changed = false;
            if (worker) {
                config.role = NodeConfig.Role.WORKER;
                changed = true;
            }
            if (allowInsecureCluster) {
                config.cluster.allowInsecureTransport = true;
                changed = true;
            }
            if (head != null) {
                config.cluster.headAddress = head;
                changed = true;
            }
            if (secret != null) {
                config.cluster.secret = secret;
                changed = true;
            }
            if (name != null) {
                if (!name.matches("[A-Za-z0-9_\\-]{2,32}")) {
                    throw new IllegalArgumentException("Ungültiger Node-Name: " + name);
                }
                config.nodeName = name;
                changed = true;
            }
            if (port != null) {
                config.web.port = port;
                changed = true;
            }
            return changed;
        }
    }
}
