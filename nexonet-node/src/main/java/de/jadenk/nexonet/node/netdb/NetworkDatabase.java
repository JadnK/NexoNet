package de.jadenk.nexonet.node.netdb;

import de.jadenk.nexonet.node.config.NodeConfig;
import de.jadenk.nexonet.node.settings.SettingsService;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The network database: one SQL database that plugins on all servers can share (LuckPerms, economy, stats …).
 * Either NexoNet runs it itself in Docker (MariaDB or PostgreSQL), or an existing one is connected. Servers only
 * get the credentials if their task is allowed to – as placeholders in config files, as environment variables and
 * through the Java API.
 */
public final class NetworkDatabase {

    private static final Logger LOG = LoggerFactory.getLogger(NetworkDatabase.class);
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    public static final String NAME_PATTERN = "[a-z][a-z0-9_]{0,47}";

    public enum Mode { OFF, MANAGED, EXTERNAL }

    public enum Kind {
        MARIADB("mariadb", 3306, "mariadb:11.4", "nexonet-mariadb", "/var/lib/mysql"),
        POSTGRESQL("postgresql", 5432, "postgres:17", "nexonet-postgres", "/var/lib/postgresql/data");

        /** Name plugins use for it (LuckPerms: storage-method). */
        public final String id;
        public final int defaultPort;
        final String image;
        final String container;
        final String dataPath;

        Kind(String id, int defaultPort, String image, String container, String dataPath) {
            this.id = id;
            this.defaultPort = defaultPort;
            this.image = image;
            this.container = container;
            this.dataPath = dataPath;
        }

        public static Kind parse(String value) {
            String v = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
            return switch (v) {
                case "MARIADB", "MYSQL" -> MARIADB;
                case "POSTGRESQL", "POSTGRES" -> POSTGRESQL;
                default -> throw new IllegalArgumentException("Unbekannte Datenbank: " + value + " (mariadb oder postgresql)");
            };
        }
    }

    /** What servers and plugins use to connect. */
    public record Access(Kind kind, String host, int port, String database, String user, String password) {

        public String address() {
            return host + ":" + port;
        }

        /**
         * JDBC URL for plugins. MariaDB is reached with the MySQL scheme, because that driver ships with Paper and
         * MariaDB speaks the same protocol.
         */
        public String jdbcUrl() {
            return jdbcUrl(database);
        }

        public String jdbcUrl(String name) {
            return kind == Kind.MARIADB ? "jdbc:mysql://" + host + ":" + port + "/" + name
                    : "jdbc:postgresql://" + host + ":" + port + "/" + name;
        }
    }

    private final SettingsService settings;
    private final NodeConfig config;
    private final Path dataDir;
    private volatile String busy;
    private volatile String lastError;

    public NetworkDatabase(SettingsService settings, NodeConfig config, Path dataDir) {
        this.settings = settings;
        this.config = config;
        this.dataDir = dataDir;
    }

    // ------------------------------------------------------------------------------------------------ state

    public Mode mode() {
        try {
            return Mode.valueOf(settings.get("netdb.mode").isBlank() ? "OFF" : settings.get("netdb.mode"));
        } catch (IllegalArgumentException e) {
            return Mode.OFF;
        }
    }

    private Kind kind() {
        return Kind.parse(settings.get("netdb.kind").isBlank() ? "MARIADB" : settings.get("netdb.kind"));
    }

    private int port() {
        return settings.integer("netdb.port", kind().defaultPort);
    }

    /** Credentials as servers see them, if a database is set up. */
    public Optional<Access> access() {
        if (mode() == Mode.OFF) {
            return Optional.empty();
        }
        String host = settings.get("netdb.serviceHost");
        if (host.isBlank()) {
            host = settings.get("netdb.host");
        }
        return Optional.of(new Access(kind(), host, port(), settings.get("netdb.name"), settings.get("netdb.user"),
                settings.get("netdb.password")));
    }

    /** {@code %nexonet_db_host%} and friends, for config files. */
    public static Map<String, String> placeholders(Access a) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("%nexonet_db_type%", a.kind().id);
        map.put("%nexonet_db_host%", a.host());
        map.put("%nexonet_db_port%", String.valueOf(a.port()));
        map.put("%nexonet_db_address%", a.address());
        map.put("%nexonet_db_name%", a.database());
        map.put("%nexonet_db_user%", a.user());
        map.put("%nexonet_db_password%", a.password());
        map.put("%nexonet_db_url%", a.jdbcUrl());
        return map;
    }

    /** NEXONET_DB_HOST and friends, for the server process. */
    public static Map<String, String> environment(Access a) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("NEXONET_DB_TYPE", a.kind().id);
        map.put("NEXONET_DB_HOST", a.host());
        map.put("NEXONET_DB_PORT", String.valueOf(a.port()));
        map.put("NEXONET_DB_NAME", a.database());
        map.put("NEXONET_DB_USER", a.user());
        map.put("NEXONET_DB_PASSWORD", a.password());
        map.put("NEXONET_DB_URL", a.jdbcUrl());
        return map;
    }

    public String busy() {
        return busy;
    }

    public String lastError() {
        return lastError;
    }

    // ---------------------------------------------------------------------------------------------- external

    /** Connects an existing database after a successful test. */
    public synchronized String connectExternal(Kind kind, String host, int port, String database, String user,
                                               String password) {
        if (host == null || !host.matches("[A-Za-z0-9.\\-:\\[\\]]{1,253}")) {
            throw new IllegalArgumentException("Ungültiger Host");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Ungültiger Port");
        }
        if (database == null || !database.matches("[A-Za-z0-9_\\-]{1,64}")) {
            throw new IllegalArgumentException("Ungültiger Datenbankname");
        }
        if (user == null || user.isBlank() || user.length() > 64 || password == null || password.length() > 256) {
            throw new IllegalArgumentException("Benutzer und Passwort angeben");
        }
        Access access = new Access(kind, host, port, database, user, password);
        String version = test(access, null, null);
        settings.set("netdb.kind", kind.name());
        settings.set("netdb.host", host);
        settings.set("netdb.serviceHost", host);
        settings.set("netdb.port", String.valueOf(port));
        settings.set("netdb.name", database);
        settings.set("netdb.user", user);
        settings.set("netdb.password", password);
        settings.remove("netdb.adminUser");
        settings.remove("netdb.adminPassword");
        settings.set("netdb.mode", Mode.EXTERNAL.name());
        lastError = null;
        return version;
    }

    // ----------------------------------------------------------------------------------------------- managed

    /** Where an import leaves dumps of the network database; loaded as soon as a new container runs. */
    private volatile Path pendingDumps;

    /** Starts creating a database in Docker in the background; {@link #busy()} tells how far it is. */
    public synchronized void createManaged(Kind kind) {
        if (busy != null) {
            throw new IllegalStateException("Läuft schon: " + busy);
        }
        Docker.Result docker = Docker.version();
        if (!docker.ok()) {
            throw new IllegalStateException("Docker nicht nutzbar: " + docker.output()
                    + ". Installiere Docker oder verbinde eine eigene Datenbank.");
        }
        busy = "Bereite " + (kind == Kind.MARIADB ? "MariaDB" : "PostgreSQL") + " vor …";
        lastError = null;
        Thread worker = new Thread(() -> {
            try {
                createManagedNow(kind);
                List<String> names = dumpNames(pendingDumps);
                if (!names.isEmpty()) {
                    busy = "Spiele " + String.join(", ", names) + " aus dem Import ein …";
                    try {
                        loadDumpsInto(kind, pendingDumps, names);
                        de.jadenk.nexonet.node.util.SafeFs.deleteRecursively(pendingDumps);
                        LOG.info("Netzwerk-Datenbank aus dem Import eingespielt: {}", String.join(", ", names));
                    } catch (IOException e) {
                        lastError = "Import der Netzwerk-Datenbank: " + e.getMessage();
                    }
                }
            } catch (RuntimeException e) {
                lastError = e.getMessage();
                LOG.warn("Datenbank konnte nicht erstellt werden: {}", e.getMessage());
            } finally {
                busy = null;
            }
        }, "nexonet-netdb");
        worker.setDaemon(true);
        worker.start();
    }

    private void createManagedNow(Kind kind) {
        String bind = bindHost();
        // a container NexoNet made earlier keeps its passwords under netdb.managed.<kind>.*
        String saved = "netdb.managed." + kind.id + ".";
        boolean reuse = !settings.get(saved + "password").isBlank() && Docker.state(kind.container) != null;
        int port;
        String adminPassword;
        String password;
        if (reuse) {
            port = settings.integer(saved + "port", kind.defaultPort);
            adminPassword = settings.get(saved + "adminPassword");
            password = settings.get(saved + "password");
            busy = "Starte den vorhandenen Container " + kind.container + " …";
            Docker.Result started = Docker.run(Duration.ofMinutes(1), "start", kind.container);
            if (!started.ok()) {
                throw new IllegalStateException("Container startet nicht: " + started.output());
            }
        } else {
            if (Docker.state(kind.container) != null) {
                throw new IllegalStateException("Es gibt schon einen Container " + kind.container
                        + ", dessen Passwort NexoNet nicht kennt. Entferne ihn (docker rm -f " + kind.container
                        + ") oder verbinde ihn als eigene Datenbank.");
            }
            port = freePort(bind, kind.defaultPort);
            adminPassword = password(28);
            password = password(28);
            Path data = dataDir.resolve("database").resolve(kind.id).toAbsolutePath();
            try {
                Files.createDirectories(data);
            } catch (IOException e) {
                throw new IllegalStateException("Ordner " + data + " lässt sich nicht anlegen: " + e.getMessage());
            }
            busy = "Lade das Image " + kind.image + " (beim ersten Mal einige Minuten) …";
            Docker.Result pulled = Docker.run(Duration.ofMinutes(15), "pull", kind.image);
            if (!pulled.ok()) {
                throw new IllegalStateException("Image " + kind.image + " nicht ladbar: " + last(pulled.output()));
            }
            busy = "Starte den Container …";
            List<String> args = new ArrayList<>(List.of("run", "-d", "--name", kind.container, "--restart",
                    "unless-stopped", "-p", bind + ":" + port + ":" + kind.defaultPort, "-v",
                    data + ":" + kind.dataPath, "--label", "managed-by=nexonet"));
            if (kind == Kind.MARIADB) {
                args.addAll(List.of("-e", "MARIADB_ROOT_PASSWORD=" + adminPassword, "-e", "MARIADB_DATABASE=nexonet",
                        "-e", "MARIADB_USER=nexonet", "-e", "MARIADB_PASSWORD=" + password, kind.image,
                        "--character-set-server=utf8mb4", "--collation-server=utf8mb4_unicode_ci"));
            } else {
                args.addAll(List.of("-e", "POSTGRES_USER=nexonet", "-e", "POSTGRES_PASSWORD=" + password, "-e",
                        "POSTGRES_DB=nexonet", kind.image));
            }
            Docker.Result run = Docker.run(Duration.ofMinutes(2), args.toArray(String[]::new));
            if (!run.ok()) {
                throw new IllegalStateException("Container startet nicht: " + last(run.output()));
            }
            settings.set(saved + "port", String.valueOf(port));
            settings.set(saved + "adminPassword", adminPassword);
            settings.set(saved + "password", password);
        }
        busy = "Warte, bis die Datenbank bereit ist …";
        String connectHost = bind.equals("0.0.0.0") ? "127.0.0.1" : bind;
        Access user = new Access(kind, connectHost, port, "nexonet", "nexonet", password);
        long until = System.currentTimeMillis() + 180_000;
        while (true) {
            try {
                test(user, null, null);
                break;
            } catch (IllegalStateException e) {
                if (System.currentTimeMillis() > until) {
                    throw new IllegalStateException("Datenbank antwortet nicht: " + e.getMessage());
                }
                sleep(2000);
            }
        }
        settings.set("netdb.kind", kind.name());
        settings.set("netdb.host", connectHost);
        settings.set("netdb.serviceHost", bind.equals("0.0.0.0") ? config.advertisedInternalHost() : connectHost);
        settings.set("netdb.port", String.valueOf(port));
        settings.set("netdb.name", "nexonet");
        settings.set("netdb.user", "nexonet");
        settings.set("netdb.password", password);
        settings.set("netdb.adminUser", kind == Kind.MARIADB ? "root" : "nexonet");
        settings.set("netdb.adminPassword", kind == Kind.MARIADB ? adminPassword : password);
        settings.set("netdb.mode", Mode.MANAGED.name());
        LOG.info("Datenbank bereit: {} auf {}:{}", kind.id, connectHost, port);
    }

    /** After a restart of NexoNet: makes sure the managed container runs. */
    public void startIfManaged() {
        startIfManaged(null);
    }

    /**
     * After a restart of NexoNet: makes sure the managed container runs. On a new server after an import the
     * container does not exist yet – if the import brought dumps of the network database ({@code pendingDumps}),
     * the container is created and the dumps are loaded right away, so the plugins find their data again.
     */
    public void startIfManaged(Path pendingDumps) {
        this.pendingDumps = pendingDumps;
        if (mode() != Mode.MANAGED) {
            return;
        }
        Thread t = new Thread(() -> {
            String container = kind().container;
            String state = Docker.state(container);
            if (state == null) {
                List<String> names = dumpNames(pendingDumps);
                if (!names.isEmpty()) {
                    LOG.info("Datenbank-Container {} fehlt – lege ihn an und spiele {} aus dem Import ein", container, String.join(", ", names));
                    try {
                        loadManagedDumps(pendingDumps, names);
                        de.jadenk.nexonet.node.util.SafeFs.deleteRecursively(pendingDumps);
                        lastError = null;
                        LOG.info("Netzwerk-Datenbank aus dem Import eingespielt – Server mit LuckPerms & Co. einmal neu starten");
                    } catch (IOException | RuntimeException e) {
                        lastError = "Import der Netzwerk-Datenbank: " + e.getMessage();
                        LOG.warn("Netzwerk-Datenbank aus dem Import nicht eingespielt: {}", e.getMessage());
                    }
                    return;
                }
                lastError = "Container " + container + " fehlt";
                LOG.warn("Datenbank-Container {} fehlt – im Panel unter Datenbank neu erstellen", container);
                return;
            }
            repairOwnership();
            if (!"running".equals(Docker.state(container))) {
                Docker.Result r = Docker.run(Duration.ofMinutes(1), "start", container);
                if (!r.ok()) {
                    lastError = r.output();
                    LOG.warn("Datenbank-Container {} startet nicht: {}", container, r.output());
                }
            }
        }, "nexonet-netdb-start");
        t.setDaemon(true);
        t.start();
    }

    /** Database names of the dumps in a folder (name.sql). */
    static List<String> dumpNames(Path dir) {
        List<String> names = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) return names;
        try (var list = Files.list(dir)) {
            list.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".sql"))
                    .map(n -> n.substring(0, n.length() - 4)).filter(n -> n.matches(NAME_PATTERN)).sorted().forEach(names::add);
        } catch (IOException e) {
            return List.of();
        }
        return names;
    }

    /** User the database runs as inside its container; its data folder must belong to it. */
    private static String containerUser(Kind kind) {
        return kind == Kind.MARIADB ? "mysql" : "postgres";
    }

    /**
     * The data folder of the managed container must belong to the database's user inside the container. A
     * {@code chown -R nexonet /opt/nexonet} (older install.sh) takes it away, and MariaDB/Postgres then fail with
     * "Permission denied" – at the latest on their next start. Gives it back, through Docker, which may do that.
     *
     * @return true if something had to be repaired
     */
    public synchronized boolean repairOwnership() {
        if (mode() != Mode.MANAGED) {
            return false;
        }
        Kind kind = kind();
        String user = containerUser(kind);
        String check = "if [ -n \"$(find " + kind.dataPath + " ! -user " + user + " -print -quit)\" ]; then chown -R "
                + user + ":" + user + " " + kind.dataPath + " && echo REPAIRED; fi";
        boolean running = "running".equals(Docker.state(kind.container));
        Docker.Result r = running
                ? Docker.run(Duration.ofMinutes(5), "exec", "-u", "0", kind.container, "sh", "-c", check)
                // not running (maybe because of exactly this): a throwaway container of the same image does it
                : Docker.run(Duration.ofMinutes(5), "run", "--rm", "-u", "0", "-v", dataFolder() + ":" + kind.dataPath,
                        "--entrypoint", "sh", kind.image, "-c", check);
        if (!r.ok()) {
            LOG.warn("Besitzrechte des Datenbank-Ordners nicht prüfbar: {}", last(r.output()));
            return false;
        }
        if (!r.output().contains("REPAIRED")) {
            return false;
        }
        LOG.warn("Der Datenbank-Ordner {} gehörte nicht mehr dem Datenbank-Benutzer {} im Container – repariert", dataFolder(), user);
        if (running) {
            Docker.run(Duration.ofMinutes(2), "restart", kind.container);
            waitUntilReady();
        }
        return true;
    }

    private void waitUntilReady() {
        long until = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < until) {
            try {
                test();
                return;
            } catch (IllegalStateException e) {
                sleep(2000);
            }
        }
    }

    public void stopManaged() {
        requireManaged();
        Docker.Result r = Docker.run(Duration.ofMinutes(1), "stop", kind().container);
        if (!r.ok()) {
            throw new IllegalStateException(r.output());
        }
    }

    public void startManaged() {
        requireManaged();
        Docker.Result r = Docker.run(Duration.ofMinutes(1), "start", kind().container);
        if (!r.ok()) {
            throw new IllegalStateException(r.output());
        }
    }

    private void requireManaged() {
        if (mode() != Mode.MANAGED) {
            throw new IllegalStateException("Die Datenbank wird nicht von NexoNet betrieben");
        }
    }

    /** Servers stop getting credentials. A managed container is stopped, its data stays. */
    public synchronized void disconnect() {
        if (mode() == Mode.MANAGED) {
            Docker.run(Duration.ofMinutes(1), "stop", kind().container);
        }
        settings.set("netdb.mode", Mode.OFF.name());
    }

    /** Name of NexoNet's own container while it is in use. */
    public String container() {
        return mode() == Mode.MANAGED ? kind().container : null;
    }

    public String containerState() {
        String container = container();
        return container == null ? null : Docker.state(container);
    }

    public String dataFolder() {
        return dataDir.resolve("database").resolve(kind().id).toAbsolutePath().toString();
    }

    public Docker.Result docker() {
        return Docker.version();
    }

    private String bindHost() {
        String host = config.network.internalHost;
        return host == null || host.isBlank() ? "127.0.0.1" : host;
    }

    // ------------------------------------------------------------------------------------------------- JDBC

    /** Server version, or IllegalStateException with a readable reason. */
    public String test() {
        Access access = access().orElseThrow(() -> new IllegalStateException("Keine Datenbank eingerichtet"));
        return test(admin(access), null, null);
    }

    private Access admin(Access access) {
        String user = settings.get("netdb.adminUser");
        String host = settings.get("netdb.host");
        return user.isBlank() ? new Access(access.kind(), host, access.port(), access.database(), access.user(),
                access.password())
                : new Access(access.kind(), host, access.port(), access.database(), user,
                        settings.get("netdb.adminPassword"));
    }

    private String test(Access access, String sql, List<String> out) {
        String database = access.kind() == Kind.MARIADB && sql != null ? "" : access.database();
        try (Connection c = open(access, database)) {
            DatabaseMetaData meta = c.getMetaData();
            String version = meta.getDatabaseProductName() + " " + meta.getDatabaseProductVersion();
            if (sql != null) {
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                    while (rs.next()) {
                        out.add(rs.getString(1));
                    }
                }
            }
            return version;
        } catch (SQLException e) {
            throw new IllegalStateException(readable(e));
        }
    }

    private static Connection open(Access a, String database) throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", a.user());
        props.setProperty("password", a.password());
        Connection c;
        if (a.kind() == Kind.MARIADB) {
            props.setProperty("connectTimeout", "5000");
            String url = "jdbc:mariadb://" + a.host() + ":" + a.port() + "/" + database;
            try {
                c = new org.mariadb.jdbc.Driver().connect(url, props);
            } catch (SQLException e) {
                // newer drivers insist on TLS; a server without it (local, own network) is used like the mysql client does
                if (e.getMessage() == null || !e.getMessage().contains("ssl not enabled in the server")) {
                    throw e;
                }
                props.setProperty("sslMode", "disable");
                c = new org.mariadb.jdbc.Driver().connect(url, props);
            }
        } else {
            props.setProperty("connectTimeout", "5");
            props.setProperty("loginTimeout", "5");
            c = new org.postgresql.Driver().connect("jdbc:postgresql://" + a.host() + ":" + a.port() + "/"
                    + (database.isBlank() ? "postgres" : database), props);
        }
        if (c == null) {
            throw new SQLException("Treiber lehnt die Adresse ab");
        }
        return c;
    }

    static String readable(SQLException e) {
        String m = e.getMessage() == null ? e.toString() : e.getMessage();
        if (m.contains("Access denied") && m.contains("to database")) {
            return "Dem Benutzer fehlen Rechte: " + m.lines().findFirst().orElse(m);
        }
        if (m.contains("Access denied") || m.contains("password authentication failed")) {
            return "Benutzer oder Passwort falsch";
        }
        if (m.contains("Connection refused") || m.contains("Socket fail") || m.contains("Could not connect")
                || m.contains("connect timed out") || m.contains("Connection to") && m.contains("refused")) {
            return "Datenbank nicht erreichbar (Host/Port prüfen)";
        }
        if (m.contains("Unknown database") || m.contains("does not exist")) {
            return "Die Datenbank gibt es auf dem Server nicht";
        }
        return m.lines().findFirst().orElse(m);
    }

    /**
     * A connection as the admin user to {@code database}, one of {@link #databases()}. For browsing and editing data in
     * the panel; the caller closes it.
     */
    public Connection connect(String database) throws SQLException {
        Access access = access().orElseThrow(() -> new IllegalStateException("Keine Datenbank eingerichtet"));
        if (!databases().contains(database)) {
            throw new IllegalArgumentException("Datenbank " + database + " gibt es nicht");
        }
        return open(admin(access), database);
    }

    /** Drops a database (not the main database NexoNet hands out). */
    public void dropDatabase(String name) {
        Access access = access().orElseThrow(() -> new IllegalStateException("Keine Datenbank eingerichtet"));
        if (!databases().contains(name)) {
            throw new IllegalArgumentException("Datenbank " + name + " gibt es nicht");
        }
        if (name.equals(access.database())) {
            throw new IllegalArgumentException("Die Netzwerk-Datenbank " + name + " kann nicht gelöscht werden – Plugins nutzen sie");
        }
        try (Connection c = open(admin(access), access.kind() == Kind.MARIADB ? "" : access.database());
             Statement st = c.createStatement()) {
            st.execute(access.kind() == Kind.MARIADB ? "DROP DATABASE `" + name.replace("`", "``") + "`"
                    : "DROP DATABASE \"" + name.replace("\"", "\"\"") + "\" WITH (FORCE)");
        } catch (SQLException e) {
            throw new IllegalStateException(readable(e));
        }
    }

    /** Admin user for creating and dropping databases, when the plugins' user may not; only for an own server. */
    public String adminUser() {
        return mode() == Mode.EXTERNAL ? settings.get("netdb.adminUser") : "";
    }

    /** Sets (or with a blank user removes) a separate admin login for an external database; it is tested first. */
    public synchronized void setAdmin(String user, String password) {
        Access access = access().orElseThrow(() -> new IllegalStateException("Keine Datenbank eingerichtet"));
        if (mode() != Mode.EXTERNAL) {
            throw new IllegalArgumentException("Nur bei einer eigenen Datenbank – die von NexoNet hat schon einen Admin");
        }
        if (user == null || user.isBlank()) {
            settings.remove("netdb.adminUser");
            settings.remove("netdb.adminPassword");
            return;
        }
        if (user.length() > 64 || password == null || password.length() > 256) {
            throw new IllegalArgumentException("Benutzer und Passwort angeben");
        }
        test(new Access(access.kind(), settings.get("netdb.host"), access.port(), access.database(), user.trim(), password),
                null, null);
        settings.set("netdb.adminUser", user.trim());
        settings.set("netdb.adminPassword", password);
    }

    /** Databases on the server (without system databases). */
    public List<String> databases() {
        Access access = access().orElseThrow(() -> new IllegalStateException("Keine Datenbank eingerichtet"));
        List<String> names = new ArrayList<>();
        String sql = access.kind() == Kind.MARIADB ? "SHOW DATABASES"
                : "SELECT datname FROM pg_database WHERE NOT datistemplate ORDER BY datname";
        test(admin(access), sql, names);
        Set<String> system = Set.of("information_schema", "mysql", "performance_schema", "sys", "postgres");
        names.removeIf(system::contains);
        return names;
    }

    /**
     * Dumps every database of the container NexoNet manages into {@code dir} as {@code <name>.sql} (consistent per
     * database). Fails – never skips – when Docker or the container is not usable.
     *
     * @return the dumped databases
     */
    public synchronized List<String> dumpManaged(java.nio.file.Path dir) throws java.io.IOException {
        if (mode() != Mode.MANAGED) {
            throw new java.io.IOException("Die Netzwerk-Datenbank wird nicht von NexoNet verwaltet");
        }
        Kind kind = kind();
        if (!"running".equals(Docker.state(kind.container))) {
            throw new java.io.IOException("Datenbank-Container " + kind.container + " läuft nicht – starten, dann erneut exportieren");
        }
        java.nio.file.Files.createDirectories(dir);
        List<String> names = databases();
        for (String name : names) {
            if (!name.matches(NAME_PATTERN)) {
                throw new java.io.IOException("Datenbank " + name + " hat einen Namen, den NexoNet nicht sichern kann");
            }
            java.nio.file.Path file = dir.resolve(name + ".sql");
            Docker.Result result = kind == Kind.MARIADB
                    ? Docker.runFiles(Duration.ofHours(2), null, file, "exec", "-e", "MYSQL_PWD=" + settings.get("netdb.adminPassword"),
                    kind.container, "mariadb-dump", "-uroot", "--single-transaction", "--routines", "--events",
                    "--triggers", "--add-drop-database", "--databases", name)
                    : Docker.runFiles(Duration.ofHours(2), null, file, "exec", kind.container, "pg_dump", "-U",
                    settings.get("netdb.user"), "--clean", "--if-exists", "--create", "-d", name);
            if (!result.ok() || java.nio.file.Files.size(file) == 0) {
                throw new java.io.IOException("Dump von " + name + " fehlgeschlagen: " + last(result.output()));
            }
        }
        return names;
    }

    /**
     * Loads dumps made by {@link #dumpManaged} into the managed container (created first if it is missing) and
     * gives the network user access to every database again.
     */
    public synchronized void loadManagedDumps(java.nio.file.Path dir, List<String> names) throws java.io.IOException {
        if (mode() != Mode.MANAGED) {
            throw new java.io.IOException("Die Netzwerk-Datenbank wird nicht von NexoNet verwaltet");
        }
        Kind kind = kind();
        if (!"running".equals(Docker.state(kind.container))) {
            // create or start it and wait until it answers – loading into a container that is still starting fails
            Docker.Result docker = Docker.version();
            if (!docker.ok()) {
                throw new java.io.IOException("Docker nicht nutzbar: " + docker.output());
            }
            if (busy != null) {
                throw new java.io.IOException("Läuft schon: " + busy);
            }
            busy = "Bereite " + (kind == Kind.MARIADB ? "MariaDB" : "PostgreSQL") + " für den Import vor …";
            try {
                if (Docker.state(kind.container) != null) repairOwnership();
                createManagedNow(kind);
            } catch (IllegalStateException e) {
                throw new java.io.IOException("Datenbank-Container ließ sich nicht starten: " + e.getMessage(), e);
            } finally {
                busy = null;
            }
        }
        loadDumpsInto(kind, dir, names);
    }

    private void loadDumpsInto(Kind kind, java.nio.file.Path dir, List<String> names) throws java.io.IOException {
        for (String name : names) {
            if (!name.matches(NAME_PATTERN)) {
                throw new java.io.IOException("Ungültiger Datenbankname im Import: " + name);
            }
            java.nio.file.Path file = dir.resolve(name + ".sql");
            if (!java.nio.file.Files.isRegularFile(file)) {
                throw new java.io.IOException("Dump für " + name + " fehlt");
            }
            Docker.Result result = kind == Kind.MARIADB
                    ? Docker.runFiles(Duration.ofHours(2), file, null, "exec", "-i", "-e",
                    "MYSQL_PWD=" + settings.get("netdb.adminPassword"), kind.container, "mariadb", "-uroot")
                    : Docker.runFiles(Duration.ofHours(2), file, null, "exec", "-i", kind.container, "psql", "-U",
                    settings.get("netdb.user"), "-d", "postgres", "-v", "ON_ERROR_STOP=1", "-q");
            if (!result.ok()) {
                throw new java.io.IOException("Einspielen von " + name + " fehlgeschlagen: " + last(result.output()));
            }
            createDatabase(name); // grants for the network user (the dump recreated the database)
        }
    }

    /** Creates another database the network user may use, e.g. one just for LuckPerms. */
    public void createDatabase(String name) {
        try {
            createDatabaseOnce(name);
        } catch (IllegalStateException e) {
            // "Can't get stat of './x' (Errcode: 13 …)": the data folder lost its owner – repair and try once more
            if (e.getMessage() != null && e.getMessage().contains("Errcode: 13") && repairOwnership()) {
                createDatabaseOnce(name);
            } else {
                throw e;
            }
        }
    }

    private void createDatabaseOnce(String name) {
        if (name == null || !name.matches(NAME_PATTERN)) {
            throw new IllegalArgumentException("Name: Kleinbuchstaben, Zahlen und _, beginnt mit einem Buchstaben");
        }
        Access access = access().orElseThrow(() -> new IllegalStateException("Keine Datenbank eingerichtet"));
        Access admin = admin(access);
        try (Connection c = open(admin, access.kind() == Kind.MARIADB ? "" : access.database());
             Statement st = c.createStatement()) {
            if (access.kind() == Kind.MARIADB) {
                st.execute("CREATE DATABASE IF NOT EXISTS `" + name + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
                if (!admin.user().equals(access.user())) {
                    // the plugins' user may exist for several hosts ('%', 'localhost', …): grant every one of them
                    List<String> hosts = new ArrayList<>();
                    try (java.sql.PreparedStatement ps = c.prepareStatement("SELECT Host FROM mysql.user WHERE User = ?")) {
                        ps.setString(1, access.user());
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                hosts.add(rs.getString(1));
                            }
                        }
                    } catch (SQLException e) {
                        hosts.add("%");
                    }
                    if (hosts.isEmpty()) {
                        hosts.add("%");
                    }
                    for (String host : hosts) {
                        st.execute("GRANT ALL PRIVILEGES ON `" + name + "`.* TO '" + access.user().replace("'", "")
                                + "'@'" + host.replace("'", "") + "'");
                    }
                }
            } else {
                try (ResultSet rs = st.executeQuery("SELECT 1 FROM pg_database WHERE datname = '" + name + "'")) {
                    if (rs.next()) {
                        return;
                    }
                }
                st.execute("CREATE DATABASE \"" + name + "\" OWNER \"" + access.user().replace("\"", "") + "\"");
            }
        } catch (SQLException e) {
            String reason = readable(e);
            String raw = e.getMessage() == null ? "" : e.getMessage();
            if (raw.contains("Errcode: 13")) {
                throw new IllegalStateException("Der Datenbank-Server darf in seinem Datenordner nicht schreiben ("
                        + raw.lines().findFirst().orElse(raw) + "). " + (mode() == Mode.MANAGED
                        ? "Der Ordner " + dataFolder() + " muss dem Benutzer " + containerUser(access.kind())
                                + " im Container gehören."
                        : "Prüfe die Besitzrechte des Datenordners auf dem Datenbank-Server."));
            }
            if (reason.contains("Rechte") || raw.contains("denied") || raw.contains("permission")) {
                String who = admin.user();
                throw new IllegalStateException("Der Benutzer " + who + " darf keine Datenbanken anlegen. "
                        + (access.kind() == Kind.MARIADB
                                ? "Auf dem Datenbank-Server: GRANT ALL PRIVILEGES ON *.* TO '" + who + "'@'%'; – oder unten einen Admin-Zugang eintragen."
                                : "Auf dem Datenbank-Server: ALTER USER \"" + who + "\" CREATEDB; – oder unten einen Admin-Zugang eintragen.")
                        + " (" + raw.lines().findFirst().orElse(raw) + ")");
            }
            throw new IllegalStateException(reason);
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private static String password(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    private static int freePort(String host, int preferred) {
        for (int port = preferred; port < preferred + 50; port++) {
            try (ServerSocket socket = new ServerSocket(port, 1, InetAddress.getByName(host))) {
                return port;
            } catch (IOException taken) {
                // next
            }
        }
        throw new IllegalStateException("Kein freier Port ab " + preferred);
    }

    private static String last(String output) {
        List<String> lines = output.lines().filter(l -> !l.isBlank()).toList();
        return lines.isEmpty() ? "unbekannter Fehler" : lines.get(lines.size() - 1);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("abgebrochen");
        }
    }
}
