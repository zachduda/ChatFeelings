package com.zachduda.chatfeelings.storage;

import com.zachduda.chatfeelings.util.Log;
import com.zachduda.chatfeelings.util.Text;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.File;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Stores player data in MySQL/MariaDB through a small connection pool. Every change is a single atomic statement
 * or transaction, so several servers (and several threads) can share the tables safely.
 */
public class MySQLStorage implements PlayerStorage {
    /** Bump when the tables change, and add the step to {@link #migrateSchema}. */
    static final int SCHEMA_VERSION = 1;

    private static final Pattern SAFE_PREFIX = Pattern.compile("^[A-Za-z0-9_]{0,32}$");
    private static final Pattern SAFE_HOST = Pattern.compile("^[A-Za-z0-9._\\-:\\[\\]%]+$");
    private static final Pattern SAFE_DATABASE = Pattern.compile("^[A-Za-z0-9_$\\-]{1,64}$");
    private static final String[] DRIVERS = {"com.mysql.cj.jdbc.Driver", "com.mysql.jdbc.Driver", "org.mariadb.jdbc.Driver"};
    private static final long RECONNECT_BACKOFF_MILLIS = 5_000L;
    private static final String META_SCHEMA = "schema_version";
    private static final String META_IMPORT = "yaml_import";

    private final String url;
    private final String username;
    private final String password;

    private final String players;
    private final String ignores;
    private final String stats;
    private final String globalStats;
    private final String meta;

    /** Server-wide counts not yet written, saved in one batch by {@link #flush} like YAML does. */
    private final PendingCounts pendingGlobalSent = new PendingCounts();
    /** Held by {@link #flush} and {@link #getGlobalSent}, so a batch being written is never missed or counted twice. */
    private final Object globalLock = new Object();

    private volatile HikariDataSource pool;
    private volatile long reconnectAllowedAt = 0L;
    private volatile boolean closed = false;

    public MySQLStorage(String host, int port, String database, String username, String password,
                        boolean useSsl, String tablePrefix, String extraProperties) {
        this(host, port, database, username, password, useSsl, !useSsl, tablePrefix, extraProperties);
    }

    public MySQLStorage(String host, int port, String database, String username, String password,
                        boolean useSsl, boolean allowPublicKeyRetrieval, String tablePrefix, String extraProperties) {
        if (tablePrefix == null || !SAFE_PREFIX.matcher(tablePrefix).matches()) {
            throw new IllegalArgumentException("Table-Prefix may only contain letters, numbers and underscores (max 32).");
        }
        if (host == null || !SAFE_HOST.matcher(host.trim()).matches()) {
            throw new IllegalArgumentException("Host must be a host name or IP address, without a port or slashes.");
        }
        if (database == null || !SAFE_DATABASE.matcher(database.trim()).matches()) {
            throw new IllegalArgumentException("Database may only contain letters, numbers, '_', '$' and '-'.");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Port must be between 1 and 65535.");
        }
        this.players = tablePrefix + "players";
        this.ignores = tablePrefix + "ignores";
        this.stats = tablePrefix + "stats";
        this.globalStats = tablePrefix + "global_stats";
        this.meta = tablePrefix + "meta";
        this.url = buildUrl(host.trim(), port, database.trim(), useSsl, allowPublicKeyRetrieval, extraProperties);
        this.username = username == null ? "" : username;
        this.password = password == null ? "" : password;
    }

    /** Defaults first, then the admin's Properties, which win when both set the same parameter. */
    static String buildUrl(String host, int port, String database, boolean useSsl, boolean allowPublicKeyRetrieval,
                           String extraProperties) {
        final Map<String, String> params = new LinkedHashMap<>();
        params.put("useSSL", Boolean.toString(useSsl));
        params.put("allowPublicKeyRetrieval", Boolean.toString(allowPublicKeyRetrieval));
        params.put("characterEncoding", "utf8");
        params.put("useUnicode", "true");
        params.put("rewriteBatchedStatements", "true");
        params.put("connectTimeout", "5000");
        params.put("socketTimeout", "15000");
        if (extraProperties != null) {
            for (String pair : extraProperties.trim().split("&")) {
                String p = pair.trim();
                if (p.startsWith("?")) {
                    p = p.substring(1);
                }
                if (p.isEmpty()) {
                    continue;
                }
                final int eq = p.indexOf('=');
                final String key = eq < 0 ? p : p.substring(0, eq);
                params.keySet().removeIf(k -> k.equalsIgnoreCase(key));
                params.put(key, eq < 0 ? "" : p.substring(eq + 1));
            }
        }
        final StringBuilder sb = new StringBuilder("jdbc:mysql://").append(host).append(':').append(port)
                .append('/').append(database);
        char sep = '?';
        for (Map.Entry<String, String> e : params.entrySet()) {
            sb.append(sep).append(e.getKey());
            if (!e.getValue().isEmpty()) {
                sb.append('=').append(e.getValue());
            }
            sep = '&';
        }
        return sb.toString();
    }

    String url() {
        return url;
    }

    @Override
    public String getName() {
        return "MySQL";
    }

    public void init() throws SQLException {
        final HikariConfig hc = new HikariConfig();
        hc.setPoolName("ChatFeelings-MySQL");
        hc.setDriverClassName(loadDriver());
        hc.setJdbcUrl(url);
        hc.setUsername(username);
        hc.setPassword(password);
        hc.setMaximumPoolSize(4);
        hc.setMinimumIdle(1);
        hc.setConnectionTimeout(5_000L);
        hc.setValidationTimeout(2_000L);
        hc.setMaxLifetime(30 * 60_000L);
        hc.setKeepaliveTime(5 * 60_000L);
        try {
            pool = new HikariDataSource(hc);
        } catch (RuntimeException err) {
            throw new SQLException("Couldn't connect to MySQL: " + rootMessage(err), "08001", err);
        }

        try (Connection c = pool.getConnection(); Statement st = c.createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + players + " ("
                    + "uuid CHAR(36) NOT NULL PRIMARY KEY,"
                    + "username VARCHAR(64) NOT NULL,"
                    + "ip VARCHAR(64) NULL,"
                    + "last_on BIGINT NOT NULL,"
                    + "allow_feelings TINYINT(1) NOT NULL DEFAULT 1,"
                    + "muted TINYINT(1) NOT NULL DEFAULT 0,"
                    + "total_sent INT NOT NULL DEFAULT 0,"
                    + "INDEX idx_" + players + "_username (username)"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + ignores + " ("
                    + "uuid CHAR(36) NOT NULL,"
                    + "ignored_uuid CHAR(36) NOT NULL,"
                    + "PRIMARY KEY (uuid, ignored_uuid),"
                    + "FOREIGN KEY (uuid) REFERENCES " + players + "(uuid) ON DELETE CASCADE"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + stats + " ("
                    + "uuid CHAR(36) NOT NULL,"
                    + "feeling VARCHAR(64) NOT NULL,"
                    + "sent INT NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY (uuid, feeling),"
                    + "FOREIGN KEY (uuid) REFERENCES " + players + "(uuid) ON DELETE CASCADE"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + globalStats + " ("
                    + "feeling VARCHAR(64) NOT NULL PRIMARY KEY,"
                    + "sent BIGINT NOT NULL DEFAULT 0"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS " + meta + " ("
                    + "name VARCHAR(64) NOT NULL PRIMARY KEY,"
                    + "value VARCHAR(255) NOT NULL"
                    + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            migrateSchema(c);
        }
    }

    private void migrateSchema(Connection c) throws SQLException {
        final String stored = getMeta(c, META_SCHEMA);
        final int version;
        try {
            version = stored == null ? 1 : Integer.parseInt(stored.trim()); // tables from before versioning are v1
        } catch (NumberFormatException bad) {
            throw new SQLException("The " + meta + " table has an invalid schema_version: " + stored);
        }
        if (version > SCHEMA_VERSION) {
            Log.warn("The MySQL tables were set up by a newer version of ChatFeelings (schema " + version
                    + "). Update ChatFeelings on this server to avoid problems.");
            return;
        }
        // Upgrade steps go here, ie: if (version < 2) { ALTER TABLE ... }
        if (stored == null || version != SCHEMA_VERSION) {
            setMeta(c, META_SCHEMA, Integer.toString(SCHEMA_VERSION));
        }
    }

    private String getMeta(Connection c, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT value FROM " + meta + " WHERE name = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private void setMeta(Connection c, String name, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + meta + " (name, value) VALUES (?, ?)"
                + " ON DUPLICATE KEY UPDATE value = ?")) {
            ps.setString(1, name);
            ps.setString(2, value);
            ps.setString(3, value);
            ps.executeUpdate();
        }
    }

    private static String loadDriver() throws SQLException {
        for (String driver : DRIVERS) {
            try {
                Class.forName(driver);
                return driver;
            } catch (ClassNotFoundException ignored) {
                // try the next one
            }
        }
        throw new SQLException("No MySQL JDBC driver found on this server.");
    }

    private static String rootMessage(Throwable err) {
        Throwable t = err;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() != null ? t.getMessage() : t.toString();
    }

    private Connection conn() throws SQLException {
        final HikariDataSource ds = pool;
        if (closed || ds == null) {
            throw new SQLException("ChatFeelings' MySQL storage isn't open.", "08003");
        }
        if (System.currentTimeMillis() < reconnectAllowedAt) {
            throw new BackingOff();
        }
        try {
            return ds.getConnection();
        } catch (SQLException err) {
            reconnectAllowedAt = System.currentTimeMillis() + RECONNECT_BACKOFF_MILLIS;
            throw err;
        }
    }

    /** Thrown instead of waiting on the pool while the reconnect back-off is active. Logged quietly. */
    private static final class BackingOff extends SQLException {
        BackingOff() {
            super("The MySQL server was unreachable a moment ago; not retrying yet.", "08001");
        }
    }

    static boolean isConnectionError(SQLException err) {
        if (err instanceof BackingOff) {
            return false;
        }
        final String state = err.getSQLState();
        return err instanceof SQLRecoverableException || (state != null && state.startsWith("08"));
    }

    private void error(String action, SQLException err) {
        if (err instanceof BackingOff) {
            Log.debug("Skipped MySQL while it's unreachable: couldn't " + action + ".");
            return;
        }
        Log.warn("MySQL error while trying to " + action + ": " + err.getMessage(), err);
    }

    @FunctionalInterface
    private interface SqlFunction<T> {
        T apply(Connection c) throws SQLException;
    }

    /**
     * Runs {@code body} on a pooled connection. With {@code retry}, a dropped connection is retried once on a fresh
     * one; only for work that's safe to repeat, since a commit that succeeded may still report a lost connection.
     */
    private <T> T run(boolean retry, SqlFunction<T> body) throws SQLException {
        try (Connection c = conn()) {
            return body.apply(c);
        } catch (SQLException err) {
            if (!retry || !isConnectionError(err)) {
                throw err;
            }
            Log.debug("Lost the MySQL connection, retrying once: " + err.getMessage());
            try (Connection c = conn()) {
                return body.apply(c);
            }
        }
    }

    /** Runs {@code body} inside a transaction, rolling back on failure. */
    private static <T> T transaction(Connection c, SqlFunction<T> body) throws SQLException {
        c.setAutoCommit(false);
        try {
            final T result = body.apply(c);
            c.commit();
            return result;
        } catch (SQLException | RuntimeException err) {
            try {
                c.rollback();
            } catch (SQLException ignored) {
                // the pool discards broken connections
            }
            throw err;
        } finally {
            try {
                c.setAutoCommit(true);
            } catch (SQLException ignored) {
                // see above
            }
        }
    }

    private PlayerData readPlayer(Connection c, ResultSet rs) throws SQLException {
        final String uuidStr = rs.getString("uuid");
        final UUID uuid;
        try {
            uuid = UUID.fromString(uuidStr);
        } catch (IllegalArgumentException bad) {
            return null;
        }

        final Set<String> ignoring = new LinkedHashSet<>();
        final Map<String, Integer> sent = new HashMap<>();
        // Ignore list and stats in one round trip: 'i' rows are ignored players, 's' rows are per-feeling counts.
        try (PreparedStatement ps = c.prepareStatement("SELECT 'i', ignored_uuid, 0 FROM " + ignores + " WHERE uuid = ?"
                + " UNION ALL SELECT 's', feeling, sent FROM " + stats + " WHERE uuid = ?")) {
            ps.setString(1, uuidStr);
            ps.setString(2, uuidStr);
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    if ("i".equals(rows.getString(1))) {
                        ignoring.add(rows.getString(2));
                    } else {
                        sent.put(rows.getString(2), rows.getInt(3));
                    }
                }
            }
        }

        return new PlayerData(uuid, rs.getString("username"), rs.getString("ip"), rs.getLong("last_on"),
                rs.getBoolean("allow_feelings"), rs.getBoolean("muted"), ignoring, sent, rs.getInt("total_sent"));
    }

    @Override
    public PlayerData load(UUID uuid) {
        try {
            return run(true, c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT * FROM " + players + " WHERE uuid = ?")) {
                    ps.setString(1, uuid.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? readPlayer(c, rs) : null;
                    }
                }
            });
        } catch (SQLException err) {
            error("load player " + uuid, err);
            throw new StorageException("Couldn't load player " + uuid + " from MySQL", err);
        }
    }

    @Override
    public UUID findUUIDByName(String username) {
        try {
            return run(true, c -> {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT uuid FROM " + players + " WHERE username = ? ORDER BY last_on DESC LIMIT 1")) {
                    ps.setString(1, username);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            return null;
                        }
                        try {
                            return UUID.fromString(rs.getString(1));
                        } catch (IllegalArgumentException bad) {
                            return null;
                        }
                    }
                }
            });
        } catch (SQLException err) {
            error("look up " + username, err);
            return null;
        }
    }

    @Override
    public void recordLogin(UUID uuid, String username, String ip, long lastOn) {
        try {
            run(true, c -> {
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + players
                        + " (uuid, username, ip, last_on) VALUES (?, ?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE username = ?, ip = ?, last_on = ?")) {
                    ps.setString(1, uuid.toString());
                    ps.setString(2, username);
                    ps.setString(3, ip);
                    ps.setLong(4, lastOn);
                    ps.setString(5, username);
                    ps.setString(6, ip);
                    ps.setLong(7, lastOn);
                    return ps.executeUpdate();
                }
            });
        } catch (SQLException err) {
            error("save " + username + "'s data", err);
        }
    }

    @Override
    public boolean setMuted(UUID uuid, boolean muted) {
        try {
            return run(true, c -> {
                try (PreparedStatement ps = c.prepareStatement("UPDATE " + players + " SET muted = ? WHERE uuid = ?")) {
                    ps.setBoolean(1, muted);
                    ps.setString(2, uuid.toString());
                    return ps.executeUpdate() > 0; // Connector/J reports matched rows, so an unchanged value counts
                }
            });
        } catch (SQLException err) {
            error("change mute status of " + uuid, err);
            return false;
        }
    }

    @Override
    public Boolean toggleAllowFeelings(UUID uuid) {
        try {
            return run(false, c -> transaction(c, tx -> {
                Boolean current = null;
                try (PreparedStatement ps = tx.prepareStatement("SELECT allow_feelings FROM " + players + " WHERE uuid = ? FOR UPDATE")) {
                    ps.setString(1, uuid.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            current = rs.getBoolean(1);
                        }
                    }
                }
                if (current == null) {
                    return null;
                }
                try (PreparedStatement ps = tx.prepareStatement("UPDATE " + players + " SET allow_feelings = ? WHERE uuid = ?")) {
                    ps.setBoolean(1, !current);
                    ps.setString(2, uuid.toString());
                    ps.executeUpdate();
                }
                return !current;
            }));
        } catch (SQLException err) {
            error("toggle ignoring all for " + uuid, err);
            return null;
        }
    }

    @Override
    public Boolean toggleIgnoring(UUID owner, UUID target) {
        try {
            return run(false, c -> transaction(c, tx -> {
                try (PreparedStatement ps = tx.prepareStatement("SELECT 1 FROM " + players + " WHERE uuid = ? FOR UPDATE")) {
                    ps.setString(1, owner.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            return null;
                        }
                    }
                }
                try (PreparedStatement del = tx.prepareStatement("DELETE FROM " + ignores + " WHERE uuid = ? AND ignored_uuid = ?")) {
                    del.setString(1, owner.toString());
                    del.setString(2, target.toString());
                    if (del.executeUpdate() > 0) {
                        return false;
                    }
                }
                try (PreparedStatement ins = tx.prepareStatement("INSERT INTO " + ignores + " (uuid, ignored_uuid) VALUES (?, ?)")) {
                    ins.setString(1, owner.toString());
                    ins.setString(2, target.toString());
                    ins.executeUpdate();
                }
                return true;
            }));
        } catch (SQLException err) {
            error("update ignore list for " + owner, err);
            return null;
        }
    }

    @Override
    public void incrementSent(UUID uuid, String capitalizedFeeling) {
        try {
            // Retried: at worst a lost acknowledgement counts one feeling twice, rather than dropping it.
            run(true, c -> transaction(c, tx -> {
                addSent(tx, uuid.toString(), capitalizedFeeling, 1);
                return null;
            }));
        } catch (SQLException err) {
            error("update stats for " + uuid, err);
        }
    }

    private void addSent(Connection c, String uuid, String feeling, int count) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + players + " SET total_sent = total_sent + ? WHERE uuid = ?")) {
            ps.setInt(1, count);
            ps.setString(2, uuid);
            if (ps.executeUpdate() == 0) {
                return; // no record for this player
            }
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + stats + " (uuid, feeling, sent) VALUES (?, ?, ?)"
                + " ON DUPLICATE KEY UPDATE sent = sent + ?")) {
            ps.setString(1, uuid);
            ps.setString(2, feeling);
            ps.setInt(3, count);
            ps.setInt(4, count);
            ps.executeUpdate();
        }
    }

    @Override
    public void incrementGlobalSent(String capitalizedFeeling) {
        pendingGlobalSent.add(capitalizedFeeling);
    }

    /** What's in the database plus the counts not written yet. */
    @Override
    public Map<String, Integer> getGlobalSent() {
        final Map<String, Integer> out = new HashMap<>();
        synchronized (globalLock) {
            try {
                run(true, c -> {
                    try (PreparedStatement ps = c.prepareStatement("SELECT feeling, sent FROM " + globalStats);
                         ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            out.put(rs.getString(1), (int) Math.min(Integer.MAX_VALUE, rs.getLong(2)));
                        }
                    }
                    return null;
                });
            } catch (SQLException err) {
                out.clear();
                error("read global stats", err);
            }
            pendingGlobalSent.addTo(out);
        }
        return out;
    }

    /** Adds the pending counts to the database in one transaction. If that fails they're kept for the next try. */
    @Override
    public void flush() {
        if (closed || pendingGlobalSent.isEmpty()) {
            return;
        }
        synchronized (globalLock) {
            final Map<String, Integer> batch = pendingGlobalSent.drain();
            try {
                run(false, c -> transaction(c, tx -> {
                    addGlobal(tx, batch);
                    return null;
                }));
            } catch (SQLException err) {
                error("save global stats", err);
                pendingGlobalSent.restore(batch);
            }
        }
    }

    private void addGlobal(Connection c, Map<String, ? extends Number> counts) throws SQLException {
        if (counts.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + globalStats + " (feeling, sent) VALUES (?, ?)"
                + " ON DUPLICATE KEY UPDATE sent = sent + ?")) {
            for (Map.Entry<String, ? extends Number> e : counts.entrySet()) {
                ps.setString(1, e.getKey());
                ps.setLong(2, e.getValue().longValue());
                ps.setLong(3, e.getValue().longValue());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    @Override
    public List<PlayerData> loadAll() {
        try {
            return run(true, c -> {
                final Map<String, Set<String>> allIgnores = new HashMap<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT uuid, ignored_uuid FROM " + ignores);
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        allIgnores.computeIfAbsent(rs.getString(1), k -> new LinkedHashSet<>()).add(rs.getString(2));
                    }
                }
                final Map<String, Map<String, Integer>> allStats = new HashMap<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT uuid, feeling, sent FROM " + stats);
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        allStats.computeIfAbsent(rs.getString(1), k -> new HashMap<>()).put(rs.getString(2), rs.getInt(3));
                    }
                }
                return readPlayers(c, "SELECT * FROM " + players, allIgnores, allStats);
            });
        } catch (SQLException err) {
            error("load all players", err);
            return new ArrayList<>();
        }
    }

    @Override
    public List<PlayerData> listAll() {
        try {
            return run(true, c -> readPlayers(c,
                    "SELECT uuid, username, ip, last_on, allow_feelings, muted, total_sent FROM " + players, Map.of(), Map.of()));
        } catch (SQLException err) {
            error("list players", err);
            return new ArrayList<>();
        }
    }

    private static List<PlayerData> readPlayers(Connection c, String sql, Map<String, Set<String>> allIgnores,
                                                Map<String, Map<String, Integer>> allStats) throws SQLException {
        final List<PlayerData> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                final String uuidStr = rs.getString("uuid");
                try {
                    out.add(new PlayerData(UUID.fromString(uuidStr), rs.getString("username"), rs.getString("ip"),
                            rs.getLong("last_on"), rs.getBoolean("allow_feelings"), rs.getBoolean("muted"),
                            allIgnores.getOrDefault(uuidStr, Set.of()), allStats.getOrDefault(uuidStr, Map.of()),
                            rs.getInt("total_sent")));
                } catch (IllegalArgumentException bad) {
                    Log.debug("Skipping MySQL row with invalid UUID: " + uuidStr);
                }
            }
        }
        return out;
    }

    @Override
    public void delete(UUID uuid) {
        try {
            run(true, c -> {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + players + " WHERE uuid = ?")) {
                    ps.setString(1, uuid.toString());
                    return ps.executeUpdate(); // ignores & stats cascade
                }
            });
        } catch (SQLException err) {
            error("delete " + uuid, err);
        }
    }

    @Override
    public boolean deleteIfUnchanged(UUID uuid, long expectedLastOn) {
        try {
            return run(false, c -> {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + players + " WHERE uuid = ? AND last_on = ?")) {
                    ps.setString(1, uuid.toString());
                    ps.setLong(2, expectedLastOn);
                    return ps.executeUpdate() > 0; // ignores & stats cascade
                }
            });
        } catch (SQLException err) {
            error("delete " + uuid, err);
            return false;
        }
    }

    @Override
    public void close() {
        flush();
        closed = true;
        final HikariDataSource ds = pool;
        if (ds != null) {
            ds.close();
        }
    }

    // ------------------------------------------------------------------------------------------

    private boolean tablesEmpty(Connection c) throws SQLException {
        for (String table : List.of(players, globalStats)) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + table + " LIMIT 1");
                 ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Keys that only differ by case (ie: from a hand edit) are added together under the name ChatFeelings uses. */
    private static Map<String, Integer> normalizeFeelingKeys(Map<String, Integer> counts) {
        final Map<String, Integer> out = new HashMap<>();
        counts.forEach((feeling, sent) -> out.merge(Text.capitalize(feeling.toLowerCase(Locale.ROOT)), sent, Integer::sum));
        return out;
    }

    /**
     * Copies the YAML Data folder into MySQL the first time ChatFeelings uses this database. Whether that happened is
     * recorded in the meta table, so it never runs again (not even if the tables are emptied later), and two servers
     * starting at once can't both import. Tables that already had data before this marker existed count as imported.
     * YAML is kept intact.
     *
     * @return how many players were imported, or -1 if no import was done
     */
    public int importFromYaml(File pluginDataFolder) {
        final YamlStorage yaml = new YamlStorage(pluginDataFolder);
        try {
            return run(false, c -> transaction(c, tx -> {
                try (PreparedStatement mark = tx.prepareStatement("INSERT IGNORE INTO " + meta + " (name, value) VALUES (?, ?)")) {
                    mark.setString(1, META_IMPORT);
                    mark.setString(2, Long.toString(System.currentTimeMillis()));
                    if (mark.executeUpdate() == 0) {
                        return -1; // decided before, by this server or another
                    }
                }
                if (!tablesEmpty(tx) || !yaml.getFolder().exists()) {
                    return -1;
                }
                final List<PlayerData> all = yaml.loadAll();
                final Map<String, Integer> global = normalizeFeelingKeys(YamlStorage.readGlobalSent(
                        new File(yaml.getFolder(), YamlStorage.GLOBAL_FILE)));

                try (PreparedStatement p = tx.prepareStatement("INSERT IGNORE INTO " + players
                        + " (uuid, username, ip, last_on, allow_feelings, muted, total_sent) VALUES (?, ?, ?, ?, ?, ?, ?)");
                     PreparedStatement ig = tx.prepareStatement("INSERT IGNORE INTO " + ignores + " (uuid, ignored_uuid) VALUES (?, ?)");
                     PreparedStatement st = tx.prepareStatement("INSERT IGNORE INTO " + stats + " (uuid, feeling, sent) VALUES (?, ?, ?)")) {
                    for (PlayerData d : all) {
                        final String u = d.getUuid().toString();
                        p.setString(1, u);
                        p.setString(2, d.getUsername());
                        p.setString(3, d.getIp());
                        p.setLong(4, d.getLastOn());
                        p.setBoolean(5, d.isAllowingFeelings());
                        p.setBoolean(6, d.isMuted());
                        p.setInt(7, d.getTotalSent());
                        p.addBatch();

                        for (String ignored : d.getIgnoring()) {
                            if (!isUuid(ignored)) {
                                Log.debug("Not importing an invalid UUID in " + d.getUsername() + "'s ignore list: " + ignored);
                                continue;
                            }
                            ig.setString(1, u);
                            ig.setString(2, ignored);
                            ig.addBatch();
                        }
                        for (Map.Entry<String, Integer> e : normalizeFeelingKeys(d.getSentStats()).entrySet()) {
                            st.setString(1, u);
                            st.setString(2, e.getKey());
                            st.setInt(3, e.getValue());
                            st.addBatch();
                        }
                    }
                    // Parents first so the foreign keys are satisfied.
                    p.executeBatch();
                    ig.executeBatch();
                    st.executeBatch();
                }
                addGlobal(tx, global);
                return all.size();
            }));
        } catch (SQLException err) {
            error("import the YAML Data folder", err);
            return -1;
        }
    }

    private static boolean isUuid(String s) {
        try {
            return s != null && s.length() == 36 && UUID.fromString(s) != null;
        } catch (IllegalArgumentException bad) {
            return false;
        }
    }

    /**
     * Applies changes recorded by an {@link OutageJournal} while this database was unreachable, in one transaction.
     * Logins only move a player's name and last-on time forward; sent counts are added.
     *
     * @return how many entries were applied
     */
    int replay(List<String[]> entries) throws SQLException {
        return run(false, c -> transaction(c, tx -> {
            final Map<String, Map<String, Integer>> sent = new LinkedHashMap<>();
            final Map<String, Long> global = new HashMap<>();
            int applied = 0;
            try (PreparedStatement login = tx.prepareStatement("INSERT INTO " + players
                    + " (uuid, username, ip, last_on) VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE"
                    + " username = IF(last_on <= ?, ?, username), ip = IF(last_on <= ?, ?, ip), last_on = GREATEST(last_on, ?)");
                 PreparedStatement mute = tx.prepareStatement("UPDATE " + players + " SET muted = ? WHERE uuid = ?");
                 PreparedStatement allow = tx.prepareStatement("UPDATE " + players + " SET allow_feelings = ? WHERE uuid = ?");
                 PreparedStatement ignoreOn = tx.prepareStatement("INSERT IGNORE INTO " + ignores
                         + " (uuid, ignored_uuid) SELECT uuid, ? FROM " + players + " WHERE uuid = ?");
                 PreparedStatement ignoreOff = tx.prepareStatement("DELETE FROM " + ignores + " WHERE uuid = ? AND ignored_uuid = ?")) {
                for (String[] e : entries) {
                    try {
                        switch (e[0]) {
                            case OutageJournal.LOGIN -> {
                                final long lastOn = Long.parseLong(e[4]);
                                final String ip = e[3].isEmpty() ? null : e[3];
                                login.setString(1, uuid(e[1]));
                                login.setString(2, e[2]);
                                login.setString(3, ip);
                                login.setLong(4, lastOn);
                                login.setLong(5, lastOn);
                                login.setString(6, e[2]);
                                login.setLong(7, lastOn);
                                login.setString(8, ip);
                                login.setLong(9, lastOn);
                                login.executeUpdate();
                            }
                            case OutageJournal.MUTE -> {
                                mute.setBoolean(1, Boolean.parseBoolean(e[2]));
                                mute.setString(2, uuid(e[1]));
                                mute.executeUpdate();
                            }
                            case OutageJournal.ALLOW -> {
                                allow.setBoolean(1, Boolean.parseBoolean(e[2]));
                                allow.setString(2, uuid(e[1]));
                                allow.executeUpdate();
                            }
                            case OutageJournal.IGNORE -> {
                                if (Boolean.parseBoolean(e[3])) {
                                    ignoreOn.setString(1, uuid(e[2]));
                                    ignoreOn.setString(2, uuid(e[1]));
                                    ignoreOn.executeUpdate();
                                } else {
                                    ignoreOff.setString(1, uuid(e[1]));
                                    ignoreOff.setString(2, uuid(e[2]));
                                    ignoreOff.executeUpdate();
                                }
                            }
                            case OutageJournal.SENT -> sent.computeIfAbsent(uuid(e[1]), k -> new HashMap<>()).merge(e[2], 1, Integer::sum);
                            case OutageJournal.GLOBAL -> global.merge(e[1], 1L, Long::sum);
                            default -> {
                                Log.debug("Skipping unknown journal entry: " + String.join(" ", e));
                                continue;
                            }
                        }
                        applied++;
                    } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException bad) {
                        Log.debug("Skipping malformed journal entry: " + String.join(" ", e));
                    }
                }
            }
            for (Map.Entry<String, Map<String, Integer>> player : sent.entrySet()) {
                for (Map.Entry<String, Integer> feeling : player.getValue().entrySet()) {
                    addSent(tx, player.getKey(), feeling.getKey(), feeling.getValue());
                }
            }
            addGlobal(tx, global);
            return applied;
        }));
    }

    private static String uuid(String s) {
        return UUID.fromString(s).toString();
    }
}
