package com.zachduda.chatfeelings.storage;

import com.zachduda.chatfeelings.util.Log;
import com.zachduda.chatfeelings.util.Text;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.File;
import java.sql.Connection;
import java.sql.Driver;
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
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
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
    /** Set by the first failed connection and cleared by the next one that works, so an outage is logged once. */
    private final AtomicBoolean unreachable = new AtomicBoolean();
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
        if (host == null || !SAFE_HOST.matcher(host.trim()).matches() || hasPort(host)) {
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
        final String driver = loadDriver();
        checkLogin(driver);
        final HikariConfig hc = new HikariConfig();
        hc.setPoolName("ChatFeelings-MySQL");
        hc.setDriverClassName(driver);
        hc.setJdbcUrl(urlFor(driver));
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

    /** Tells what's wrong if MySQL can't be used. The pool wouldn't, and logs every try. */
    private void checkLogin(String driver) throws SQLException {
        final Properties login = new Properties();
        login.setProperty("user", username);
        login.setProperty("password", password);
        login.setProperty("socketTimeout", "5000"); // in case something else answers at that address
        try (Connection c = ((Driver) Class.forName(driver).getDeclaredConstructor().newInstance()).connect(urlFor(driver), login)) {
            if (c == null) {
                throw new SQLException("the driver doesn't support this address");
            }
        } catch (ReflectiveOperationException err) {
            throw new SQLException("Couldn't use the MySQL driver " + driver, err);
        } catch (SQLException err) {
            throw new SQLException("Couldn't connect to MySQL: " + rootMessage(err), err.getSQLState(), err);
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

    /** MariaDB's own driver refuses jdbc:mysql:// URLs, and rewrites some of our batches into invalid SQL. */
    String urlFor(String driver) {
        return driver.startsWith("org.mariadb.") ? url.replaceFirst("^jdbc:mysql:", "jdbc:mariadb:")
                .replace("rewriteBatchedStatements=true", "rewriteBatchedStatements=false") : url;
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

    /** "host:port", which the single colon sets apart from an IPv6 address. */
    private static boolean hasPort(String host) {
        final int colon = host.indexOf(':');
        return host.contains("]:") || (colon >= 0 && colon == host.lastIndexOf(':'));
    }

    static Throwable rootCause(Throwable err) {
        Throwable t = err;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t;
    }

    private static String rootMessage(Throwable err) {
        final Throwable root = rootCause(err);
        return root.getMessage() != null ? root.getMessage() : root.toString();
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
            final Connection c = ds.getConnection();
            if (unreachable.compareAndSet(true, false)) {
                Log.notice("MySQL can be reached again.");
            }
            return c;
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
        if (err instanceof BackingOff || isConnectionError(err)) {
            if (!(err instanceof BackingOff) && unreachable.compareAndSet(false, true)) {
                Log.warn("Lost the connection to MySQL while trying to " + action
                        + ". ChatFeelings keeps retrying, but can't save player data until it's back.", err);
            } else {
                Log.debug("Skipped MySQL while it's unreachable: couldn't " + action + ".");
            }
            return;
        }
        Log.warn("MySQL error while trying to " + action, err);
    }

    private StorageException unavailable(String action, SQLException err) {
        error(action, err);
        return new StorageException("Couldn't " + action + " in MySQL", err);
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
            final HikariDataSource ds = pool;
            if (ds != null) {
                ds.getHikariPoolMXBean().softEvictConnections(); // the other ones are probably gone too
            }
            try (Connection c = conn()) {
                return body.apply(c);
            } catch (BackingOff stillDown) {
                throw err;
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
            throw unavailable("load player " + uuid, err);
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
            throw unavailable("look up " + username, err);
        }
    }

    @Override
    public boolean recordLogin(UUID uuid, String username, String ip, long lastOn) {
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
            return true;
        } catch (SQLException err) {
            error("save " + username + "'s data", err);
            return false;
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
            throw unavailable("change mute status of " + uuid, err);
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
            throw unavailable("toggle ignoring all for " + uuid, err);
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
            throw unavailable("update ignore list for " + owner, err);
        }
    }

    @Override
    public void incrementSent(UUID uuid, String capitalizedFeeling) {
        try {
            // Retried: at worst a lost acknowledgement counts one feeling twice, rather than dropping it.
            run(true, c -> transaction(c, tx -> {
                addSent(tx, uuid.toString(), capitalizedFeeling);
                return null;
            }));
        } catch (SQLException err) {
            error("update stats for " + uuid, err);
        }
    }

    private void addSent(Connection c, String uuid, String feeling) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + players + " SET total_sent = total_sent + 1 WHERE uuid = ?")) {
            ps.setString(1, uuid);
            if (ps.executeUpdate() == 0) {
                return; // no record for this player
            }
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + stats + " (uuid, feeling, sent) VALUES (?, ?, 1)"
                + " ON DUPLICATE KEY UPDATE sent = sent + 1")) {
            ps.setString(1, uuid);
            ps.setString(2, feeling);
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
                            out.put(rs.getString(1), Math.clamp(rs.getLong(2), 0, Integer.MAX_VALUE));
                        }
                    }
                    return null;
                });
            } catch (SQLException err) {
                throw unavailable("read global stats", err);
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

    /** Sorted, so servers saving at once lock the rows in the same order. */
    private void addGlobal(Connection c, Map<String, ? extends Number> counts) throws SQLException {
        if (counts.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + globalStats + " (feeling, sent) VALUES (?, ?)"
                + " ON DUPLICATE KEY UPDATE sent = sent + ?")) {
            for (Map.Entry<String, ? extends Number> e : new TreeMap<>(counts).entrySet()) {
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
            throw unavailable("load all players", err);
        }
    }

    @Override
    public List<PlayerData> listAll() {
        try {
            return run(true, c -> readPlayers(c,
                    "SELECT uuid, username, ip, last_on, allow_feelings, muted, total_sent FROM " + players, Map.of(), Map.of()));
        } catch (SQLException err) {
            throw unavailable("list players", err);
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

    /**
     * Keys that only differ by case (ie: from a hand edit) are added together under the name ChatFeelings uses. Ones
     * too long for the tables can't be feelings and would make the import fail every time.
     */
    private static Map<String, Integer> normalizeFeelingKeys(Map<String, Integer> counts) {
        final Map<String, Integer> out = new HashMap<>();
        counts.forEach((feeling, sent) -> {
            if (feeling.length() <= 64) {
                out.merge(Text.capitalize(feeling.toLowerCase(Locale.ROOT)), sent, Integer::sum);
            }
        });
        return out;
    }

    /**
     * Copies the YAML Data folder into MySQL the first time ChatFeelings uses this database. Whether that happened is
     * recorded in the meta table, so it never runs again (not even if the tables are emptied later), and two servers
     * starting at once can't both import. Tables that already had data before this marker existed count as imported.
     * YAML is kept intact.
     *
     * @return how many players were imported, or -1 if there was nothing to do
     * @throws SQLException if it failed, in which case nothing was imported and it can be tried again
     */
    public int importFromYaml(File pluginDataFolder) throws SQLException {
        final YamlStorage yaml = new YamlStorage(pluginDataFolder);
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
    }

    private static boolean isUuid(String s) {
        try {
            return s != null && s.length() == 36 && UUID.fromString(s) != null;
        } catch (IllegalArgumentException bad) {
            return false;
        }
    }

    /**
     * Applies what an {@link OutageJournal} recorded while this database was unreachable, in one transaction. Logins
     * only move a player's name and last-on time forward; sent counts are added. Batched, since players may be
     * waiting for it.
     */
    void replay(OutageJournal.Changes changes) throws SQLException {
        try {
            replayOnce(changes);
        } catch (SQLException err) {
            if (!"40001".equals(err.getSQLState())) {
                throw err;
            }
            replayOnce(changes); // deadlock: another server was copying too, and MySQL undid this one
        }
    }

    private void replayOnce(OutageJournal.Changes changes) throws SQLException {
        run(false, c -> transaction(c, tx -> {
            try (PreparedStatement ps = tx.prepareStatement("INSERT INTO " + players
                    + " (uuid, username, ip, last_on) VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE"
                    + " username = IF(last_on <= ?, ?, username), ip = IF(last_on <= ?, ?, ip), last_on = GREATEST(last_on, ?)")) {
                for (Map.Entry<String, OutageJournal.Changes.Login> e : changes.logins.entrySet()) {
                    final OutageJournal.Changes.Login login = e.getValue();
                    ps.setString(1, e.getKey());
                    ps.setString(2, login.username());
                    ps.setString(3, login.ip());
                    ps.setLong(4, login.lastOn());
                    ps.setLong(5, login.lastOn());
                    ps.setString(6, login.username());
                    ps.setLong(7, login.lastOn());
                    ps.setString(8, login.ip());
                    ps.setLong(9, login.lastOn());
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            setFlags(tx, "muted", changes.muted);
            setFlags(tx, "allow_feelings", changes.allowing);
            replayIgnores(tx, changes.ignoring);
            replaySent(tx, changes.sent);
            addGlobal(tx, changes.global);
            return null;
        }));
    }

    private void setFlags(Connection c, String column, Map<String, Boolean> values) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + players + " SET " + column + " = ? WHERE uuid = ?")) {
            for (Map.Entry<String, Boolean> e : values.entrySet()) {
                ps.setBoolean(1, e.getValue());
                ps.setString(2, e.getKey());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void replayIgnores(Connection c, Map<String, Map<String, Boolean>> ignoring) throws SQLException {
        try (PreparedStatement on = c.prepareStatement("INSERT IGNORE INTO " + ignores
                + " (uuid, ignored_uuid) SELECT uuid, ? FROM " + players + " WHERE uuid = ?");
             PreparedStatement off = c.prepareStatement("DELETE FROM " + ignores + " WHERE ignored_uuid = ? AND uuid = ?")) {
            for (Map.Entry<String, Map<String, Boolean>> owner : ignoring.entrySet()) {
                for (Map.Entry<String, Boolean> target : owner.getValue().entrySet()) {
                    final PreparedStatement ps = target.getValue() ? on : off;
                    ps.setString(1, target.getKey());
                    ps.setString(2, owner.getKey());
                    ps.addBatch();
                }
            }
            on.executeBatch();
            off.executeBatch();
        }
    }

    /** Like {@link #addSent}, for many players at once. */
    private void replaySent(Connection c, Map<String, Map<String, Integer>> sent) throws SQLException {
        try (PreparedStatement total = c.prepareStatement("UPDATE " + players + " SET total_sent = total_sent + ? WHERE uuid = ?");
             PreparedStatement each = c.prepareStatement("INSERT INTO " + stats + " (uuid, feeling, sent) SELECT uuid, ?, ? FROM "
                     + players + " WHERE uuid = ? ON DUPLICATE KEY UPDATE sent = " + stats + ".sent + ?")) {
            for (Map.Entry<String, Map<String, Integer>> player : sent.entrySet()) {
                total.setInt(1, player.getValue().values().stream().mapToInt(Integer::intValue).sum());
                total.setString(2, player.getKey());
                total.addBatch();
                for (Map.Entry<String, Integer> feeling : player.getValue().entrySet()) {
                    each.setString(1, feeling.getKey());
                    each.setInt(2, feeling.getValue());
                    each.setString(3, player.getKey());
                    each.setInt(4, feeling.getValue());
                    each.addBatch();
                }
            }
            total.executeBatch();
            each.executeBatch();
        }
    }
}
