package de.jadenk.nexonet.api;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * The network database NexoNet set up (Panel → Datenbank). A plugin only gets it if its task has database access.
 *
 * <pre>{@code
 * Database db = NexoNetApi.get().database().orElseThrow();
 * try (Connection c = db.connect()) { ... }
 * }</pre>
 *
 * <p>Better for many queries: hand {@link #url()}, {@link #user()} and {@link #password()} to a connection pool such as
 * HikariCP.
 *
 * @param type     {@code mariadb} or {@code postgresql} – the same names LuckPerms uses for storage-method
 * @param host     host as seen from this server
 * @param database the shared database ("nexonet"); others on the same server via {@link #url(String)}
 * @param url      JDBC URL; MariaDB uses the {@code jdbc:mysql://} scheme, whose driver ships with Paper
 */
public record Database(String type, String host, int port, String database, String user, String password, String url) {

    public boolean mariadb() {
        return "mariadb".equals(type);
    }

    public boolean postgresql() {
        return "postgresql".equals(type);
    }

    /** "host:port" */
    public String address() {
        return host + ":" + port;
    }

    /** JDBC URL for another database on the same server, e.g. one created in the panel for this plugin. */
    public String url(String otherDatabase) {
        return (mariadb() ? "jdbc:mysql://" : "jdbc:postgresql://") + host + ":" + port + "/" + otherDatabase;
    }

    /** Opens a new connection; the JDBC driver has to be on the class path (MySQL/MariaDB: Paper has one). */
    public Connection connect() throws SQLException {
        return DriverManager.getConnection(url, user, password);
    }

    /** Opens a connection to another database on the same server. */
    public Connection connect(String otherDatabase) throws SQLException {
        return DriverManager.getConnection(url(otherDatabase), user, password);
    }

    @Override
    public String toString() {
        return "Database[" + type + " " + address() + "/" + database + " user=" + user + "]";
    }
}
