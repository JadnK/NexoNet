package de.jadenk.nexonet.node.netdb;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Looks into the databases of the network database and edits their data, for the panel. Tables and columns are
 * only ever taken from the database's own metadata and quoted; values always go in as parameters.
 */
public final class DatabaseBrowser {

    /** Longer texts are cut in lists; the cell is then shown as read-only. */
    public static final int MAX_TEXT = 2000;
    public static final int MAX_PAGE = 500;
    public static final int MAX_QUERY_ROWS = 1000;

    public record Table(String name, Long rows, Long bytes, String type) {
    }

    public record Column(String name, String type, boolean nullable, boolean key, String defaultValue,
                         boolean autoIncrement, boolean binary) {
    }

    public record Page(List<Column> columns, List<List<String>> rows, List<List<Boolean>> cut, long total) {
    }

    public record QueryResult(List<String> columns, List<List<String>> rows, boolean more, int updated, long millis) {
    }

    private static final Set<Integer> BINARY = Set.of(Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB);

    private final NetworkDatabase db;

    public DatabaseBrowser(NetworkDatabase db) {
        this.db = db;
    }

    private boolean maria() {
        return db.access().orElseThrow(() -> new IllegalStateException("Keine Datenbank eingerichtet")).kind()
                == NetworkDatabase.Kind.MARIADB;
    }

    private Connection open(String database) {
        try {
            return db.connect(database);
        } catch (SQLException e) {
            throw new IllegalStateException(NetworkDatabase.readable(e));
        }
    }

    /** The database's own message (first line): it names the table, column or value that is wrong. */
    private static IllegalStateException fail(SQLException e) {
        String m = e.getMessage() == null ? e.toString() : e.getMessage();
        if (m.contains("Connection refused") || m.contains("Socket fail") || m.contains("Access denied")) {
            return new IllegalStateException(NetworkDatabase.readable(e));
        }
        return new IllegalStateException(m.lines().findFirst().orElse(m));
    }

    // --------------------------------------------------------------------------------------------- tables

    public List<Table> tables(String database) {
        try (Connection c = open(database)) {
            return tables(c);
        } catch (SQLException e) {
            throw fail(e);
        }
    }

    private List<Table> tables(Connection c) throws SQLException {
        boolean maria = maria();
        String sql = maria
                ? "SELECT TABLE_NAME, TABLE_ROWS, DATA_LENGTH + INDEX_LENGTH, TABLE_TYPE FROM information_schema.TABLES"
                        + " WHERE TABLE_SCHEMA = DATABASE() ORDER BY TABLE_NAME"
                : "SELECT n.nspname, c.relname, c.reltuples::bigint, pg_total_relation_size(c.oid), c.relkind"
                        + " FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
                        + " WHERE c.relkind IN ('r', 'v', 'p', 'm') AND n.nspname NOT IN ('pg_catalog', 'information_schema')"
                        + " AND n.nspname NOT LIKE 'pg_toast%' ORDER BY n.nspname, c.relname";
        List<Table> result = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                if (maria) {
                    result.add(new Table(rs.getString(1), nullableLong(rs, 2), nullableLong(rs, 3),
                            "VIEW".equals(rs.getString(4)) ? "view" : "table"));
                } else {
                    String schema = rs.getString(1);
                    String name = "public".equals(schema) ? rs.getString(2) : schema + "." + rs.getString(2);
                    Long rows = nullableLong(rs, 3);
                    String kind = rs.getString(5);
                    result.add(new Table(name, rows == null || rows < 0 ? null : rows, nullableLong(rs, 4),
                            "v".equals(kind) || "m".equals(kind) ? "view" : "table"));
                }
            }
        }
        return result;
    }

    private static Long nullableLong(ResultSet rs, int i) throws SQLException {
        long v = rs.getLong(i);
        return rs.wasNull() ? null : v;
    }

    /** The table as listed by the database itself; an error if there is none of that name. */
    private Table table(Connection c, String name) throws SQLException {
        return tables(c).stream().filter(t -> t.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Tabelle " + name + " gibt es nicht"));
    }

    private String[] schemaAndName(String table) {
        if (maria()) {
            return new String[] {null, table};
        }
        int dot = table.indexOf('.');
        return dot < 0 ? new String[] {"public", table} : new String[] {table.substring(0, dot), table.substring(dot + 1)};
    }

    String quote(String identifier) {
        return maria() ? "`" + identifier.replace("`", "``") + "`" : "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private String quoteTable(String table) {
        String[] parts = schemaAndName(table);
        return parts[0] == null ? quote(parts[1]) : quote(parts[0]) + "." + quote(parts[1]);
    }

    public List<Column> columns(String database, String table) {
        try (Connection c = open(database)) {
            return columns(c, database, table(c, table).name());
        } catch (SQLException e) {
            throw fail(e);
        }
    }

    private List<Column> columns(Connection c, String database, String table) throws SQLException {
        String[] parts = schemaAndName(table);
        DatabaseMetaData meta = c.getMetaData();
        String catalog = maria() ? database : null;
        Set<String> keys = new HashSet<>();
        try (ResultSet rs = meta.getPrimaryKeys(catalog, parts[0], parts[1])) {
            while (rs.next()) {
                keys.add(rs.getString("COLUMN_NAME"));
            }
        }
        List<Column> columns = new ArrayList<>();
        try (ResultSet rs = meta.getColumns(catalog, parts[0], parts[1], null)) {
            while (rs.next()) {
                String name = rs.getString("COLUMN_NAME");
                String type = rs.getString("TYPE_NAME").toLowerCase(Locale.ROOT);
                int size = rs.getInt("COLUMN_SIZE");
                int sqlType = rs.getInt("DATA_TYPE");
                String shown = type + (type.contains("char") && size > 0 && size < 100_000 ? "(" + size + ")" : "");
                columns.add(new Column(name, shown, rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls,
                        keys.contains(name), rs.getString("COLUMN_DEF"), "YES".equals(rs.getString("IS_AUTOINCREMENT")),
                        BINARY.contains(sqlType) || "bytea".equals(type)));
            }
        }
        return columns;
    }

    // ----------------------------------------------------------------------------------------------- rows

    public Page rows(String database, String table, int offset, int limit, String sort, boolean descending, String search) {
        try (Connection c = open(database)) {
            String t = table(c, table).name();
            List<Column> columns = columns(c, database, t);
            Column sortBy = sort == null ? null : columns.stream().filter(col -> col.name().equals(sort)).findFirst().orElse(null);
            if (sortBy == null) {
                // stable paging: by the primary key if there is one
                sortBy = columns.stream().filter(Column::key).findFirst().orElse(null);
                descending = false;
            }
            StringBuilder where = new StringBuilder();
            List<String> params = new ArrayList<>();
            if (search != null && !search.isBlank()) {
                String pattern = "%" + search.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                for (Column col : columns) {
                    if (col.binary()) {
                        continue;
                    }
                    where.append(where.isEmpty() ? " WHERE " : " OR ");
                    where.append(maria() ? "CAST(" + quote(col.name()) + " AS CHAR) LIKE ?"
                            : "CAST(" + quote(col.name()) + " AS TEXT) ILIKE ?");
                    params.add(pattern);
                }
            }
            long total;
            try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM " + quoteTable(t) + where)) {
                ps.setQueryTimeout(30);
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getLong(1);
                }
            }
            String order = sortBy == null ? "" : " ORDER BY " + quote(sortBy.name()) + (descending ? " DESC" : " ASC");
            int size = Math.max(1, Math.min(MAX_PAGE, limit));
            List<List<String>> rows = new ArrayList<>();
            List<List<Boolean>> cut = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + quoteTable(t) + where + order
                    + " LIMIT " + size + " OFFSET " + Math.max(0, offset))) {
                ps.setQueryTimeout(30);
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    read(rs, rows, cut, size);
                }
            }
            return new Page(columns, rows, cut, total);
        } catch (SQLException e) {
            throw fail(e);
        }
    }

    private static void bind(PreparedStatement ps, List<String> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            if (params.get(i) == null) {
                ps.setNull(i + 1, Types.NULL);
            } else {
                ps.setString(i + 1, params.get(i));
            }
        }
    }

    /** Reads up to {@code max} rows as text; returns true if there were more. */
    private static boolean read(ResultSet rs, List<List<String>> rows, List<List<Boolean>> cut, int max) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int n = meta.getColumnCount();
        boolean[] binary = new boolean[n];
        for (int i = 0; i < n; i++) {
            binary[i] = BINARY.contains(meta.getColumnType(i + 1)) || "bytea".equalsIgnoreCase(meta.getColumnTypeName(i + 1));
        }
        while (rs.next()) {
            if (rows.size() >= max) {
                return true;
            }
            List<String> row = new ArrayList<>(n);
            List<Boolean> rowCut = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                String value;
                boolean shortened = false;
                if (binary[i]) {
                    byte[] bytes = rs.getBytes(i + 1);
                    value = bytes == null ? null : "[" + bytes.length + " Bytes]";
                    shortened = bytes != null;
                } else {
                    value = rs.getString(i + 1);
                    if (value != null && value.length() > MAX_TEXT) {
                        value = value.substring(0, MAX_TEXT);
                        shortened = true;
                    }
                }
                row.add(value);
                rowCut.add(shortened);
            }
            rows.add(row);
            cut.add(rowCut);
        }
        return false;
    }

    // ------------------------------------------------------------------------------------------- changes

    /** "?" with a cast to the column type where Postgres needs one (it does not turn text into numbers itself). */
    private String placeholder(Column column) {
        if (maria()) {
            return "?";
        }
        String type = switch (column.type().replaceAll("\\(.*", "")) {
            case "serial" -> "int4";   // serial types are only shorthand for CREATE TABLE
            case "bigserial" -> "int8";
            case "smallserial" -> "int2";
            default -> column.type().replaceAll("\\(.*", "");
        };
        return type.matches("[a-z0-9_ ]+") ? "CAST(? AS " + type + ")" : "?";
    }

    private static Column column(List<Column> columns, String name) {
        return columns.stream().filter(c -> c.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Spalte " + name + " gibt es nicht"));
    }

    private static Table writable(Table table) {
        if (table.type().equals("view")) {
            throw new IllegalArgumentException(table.name() + " ist eine Ansicht (View) – Daten nur in den Tabellen ändern");
        }
        return table;
    }

    public void insert(String database, String table, Map<String, String> values) {
        if (values.isEmpty()) {
            throw new IllegalArgumentException("Keine Werte angegeben");
        }
        try (Connection c = open(database)) {
            String t = writable(table(c, table)).name();
            List<Column> columns = columns(c, database, t);
            List<String> names = new ArrayList<>();
            List<String> marks = new ArrayList<>();
            List<String> params = new ArrayList<>();
            for (Map.Entry<String, String> e : values.entrySet()) {
                Column col = column(columns, e.getKey());
                if (col.binary()) {
                    throw new IllegalArgumentException("Binärspalten lassen sich hier nicht setzen: " + col.name());
                }
                names.add(quote(col.name()));
                marks.add(placeholder(col));
                params.add(e.getValue());
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + quoteTable(t) + " (" + String.join(", ", names)
                    + ") VALUES (" + String.join(", ", marks) + ")")) {
                bind(ps, params);
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            throw fail(e);
        }
    }

    public void update(String database, String table, Map<String, String> key, Map<String, String> values) {
        if (!values.isEmpty()) {
            change(database, table, key, values);
        }
    }

    public void delete(String database, String table, Map<String, String> key) {
        change(database, table, key, null);
    }

    /** UPDATE (values != null) or DELETE of exactly one row, found by its full primary key. */
    private void change(String database, String table, Map<String, String> key, Map<String, String> values) {
        try (Connection c = open(database)) {
            String t = writable(table(c, table)).name();
            List<Column> columns = columns(c, database, t);
            List<Column> keys = columns.stream().filter(Column::key).toList();
            if (keys.isEmpty()) {
                throw new IllegalArgumentException("Die Tabelle hat keinen Primärschlüssel – Zeilen nur per SQL ändern");
            }
            List<String> params = new ArrayList<>();
            StringBuilder sql = new StringBuilder(values == null ? "DELETE FROM " : "UPDATE ").append(quoteTable(t));
            if (values != null) {
                List<String> sets = new ArrayList<>();
                for (Map.Entry<String, String> e : values.entrySet()) {
                    Column col = column(columns, e.getKey());
                    if (col.binary()) {
                        throw new IllegalArgumentException("Binärspalten lassen sich hier nicht ändern: " + col.name());
                    }
                    sets.add(quote(col.name()) + " = " + placeholder(col));
                    params.add(e.getValue());
                }
                sql.append(" SET ").append(String.join(", ", sets));
            }
            List<String> conditions = new ArrayList<>();
            for (Column k : keys) {
                if (key.get(k.name()) == null) {
                    throw new IllegalArgumentException("Schlüssel " + k.name() + " fehlt");
                }
                conditions.add(quote(k.name()) + " = " + placeholder(k));
                params.add(key.get(k.name()));
            }
            sql.append(" WHERE ").append(String.join(" AND ", conditions));
            boolean auto = c.getAutoCommit();
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
                bind(ps, params);
                int changed = ps.executeUpdate();
                if (changed != 1) {
                    c.rollback();
                    throw new IllegalStateException(changed == 0 ? "Die Zeile gibt es nicht mehr – neu laden"
                            : "Mehr als eine Zeile betroffen – nichts geändert");
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(auto);
            }
        } catch (SQLException e) {
            throw fail(e);
        }
    }

    public void truncate(String database, String table) {
        try (Connection c = open(database)) {
            String t = writable(table(c, table)).name();
            try (Statement st = c.createStatement()) {
                st.execute("TRUNCATE TABLE " + quoteTable(t));
            }
        } catch (SQLException e) {
            throw fail(e);
        }
    }

    public void drop(String database, String table) {
        try (Connection c = open(database)) {
            Table t = table(c, table);
            try (Statement st = c.createStatement()) {
                st.execute((t.type().equals("view") ? "DROP VIEW " : "DROP TABLE ") + quoteTable(t.name()));
            }
        } catch (SQLException e) {
            throw fail(e);
        }
    }

    // ---------------------------------------------------------------------------------------------- SQL

    /** Runs one SQL statement. Results are capped at {@link #MAX_QUERY_ROWS} rows; 60 s at most. */
    public QueryResult query(String database, String sql) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("Keine Abfrage");
        }
        long start = System.nanoTime();
        try (Connection c = open(database); Statement st = c.createStatement()) {
            st.setQueryTimeout(60);
            st.setMaxRows(MAX_QUERY_ROWS + 1);
            boolean hasRows = st.execute(sql.strip().replaceAll(";\\s*$", ""));
            long millis = (System.nanoTime() - start) / 1_000_000;
            if (!hasRows) {
                return new QueryResult(List.of(), List.of(), false, st.getUpdateCount(), millis);
            }
            try (ResultSet rs = st.getResultSet()) {
                ResultSetMetaData meta = rs.getMetaData();
                List<String> columns = new ArrayList<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    columns.add(meta.getColumnLabel(i));
                }
                List<List<String>> rows = new ArrayList<>();
                boolean more = read(rs, rows, new ArrayList<>(), MAX_QUERY_ROWS);
                return new QueryResult(columns, rows, more, -1, (System.nanoTime() - start) / 1_000_000);
            }
        } catch (SQLException e) {
            String m = e.getMessage() == null ? e.toString() : e.getMessage();
            throw new IllegalStateException(m.lines().findFirst().orElse(m));
        }
    }

    /** All rows of a table as CSV (semicolon, UTF-8), for the download button. */
    public void csv(String database, String table, java.io.Writer out) throws java.io.IOException {
        try (Connection c = open(database)) {
            String t = table(c, table).name();
            if (!maria()) {
                c.setAutoCommit(false); // lets the Postgres driver fetch in batches
            }
            try (Statement st = c.createStatement()) {
                st.setFetchSize(1000);
                try (ResultSet rs = st.executeQuery("SELECT * FROM " + quoteTable(t))) {
                    ResultSetMetaData meta = rs.getMetaData();
                    int n = meta.getColumnCount();
                    List<String> header = new ArrayList<>();
                    for (int i = 1; i <= n; i++) {
                        header.add(meta.getColumnLabel(i));
                    }
                    writeCsv(out, header);
                    while (rs.next()) {
                        List<String> row = new ArrayList<>(n);
                        for (int i = 1; i <= n; i++) {
                            row.add(rs.getString(i));
                        }
                        writeCsv(out, row);
                    }
                }
            }
        } catch (SQLException e) {
            throw fail(e);
        }
    }

    private static void writeCsv(java.io.Writer out, List<String> values) throws java.io.IOException {
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                out.write(';');
            }
            String v = values.get(i);
            if (v != null) {
                out.write('"');
                out.write(v.replace("\"", "\"\""));
                out.write('"');
            }
        }
        out.write("\r\n");
    }
}
