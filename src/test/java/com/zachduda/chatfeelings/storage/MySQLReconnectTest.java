package com.zachduda.chatfeelings.storage;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Most of these need a database, see {@link MySQLStorageTest}. */
class MySQLReconnectTest {
    private static final String ENV = System.getenv("CF_TEST_MYSQL");
    private static final String MYSQL = "Other.Storage.MySQL.";

    @TempDir
    File dir;

    private final String prefix = "r" + Long.toHexString(System.nanoTime()) + "_";
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final AtomicInteger connected = new AtomicInteger();
    private final List<String> warnings = new CopyOnWriteArrayList<>();
    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord entry) {
            if (entry.getLevel().intValue() >= Level.WARNING.intValue()) {
                warnings.add(entry.getMessage());
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };
    private YamlConfiguration config;
    private PlayerDataService data;

    private static boolean hasDatabase() {
        return ENV != null && !ENV.isBlank();
    }

    @BeforeEach
    void setUp() {
        Logger.getLogger("ChatFeelings").addHandler(capture);
        final String[] e = (hasDatabase() ? ENV : "127.0.0.1:1:chatfeelings:root:").split(":", 5);
        config = new YamlConfiguration();
        config.set("Other.Storage.Type", "MySQL");
        config.set(MYSQL + "Host", e[0]);
        config.set(MYSQL + "Port", Integer.parseInt(e[1]));
        config.set(MYSQL + "Database", e[2]);
        config.set(MYSQL + "Username", e[3]);
        config.set(MYSQL + "Password", e[4]);
        config.set(MYSQL + "Table-Prefix", prefix);
    }

    @AfterEach
    void cleanUp() throws SQLException {
        Logger.getLogger("ChatFeelings").removeHandler(capture);
        if (data != null) {
            data.close();
        }
        if (hasDatabase()) {
            for (String table : List.of("ignores", "stats", "global_stats", "meta", "players")) {
                sql("DROP TABLE IF EXISTS " + prefix + table);
            }
        }
    }

    private void sql(String statement) throws SQLException {
        final String[] e = ENV.split(":", 5);
        try (Connection c = DriverManager.getConnection("jdbc:mysql://" + e[0] + ":" + e[1] + "/" + e[2]
                + "?useSSL=false&allowPublicKeyRetrieval=true", e[3], e[4]); Statement st = c.createStatement()) {
            st.execute(statement);
        }
    }

    /** Starts ChatFeelings' storage with one setting that keeps MySQL from being used. */
    private MySQLReconnect startWithout(String setting, Object broken) {
        config.set(MYSQL + setting, broken);
        data = new PlayerDataService(StorageFactory.create(config, dir));
        assertTrue(data.isFallback());
        return new MySQLReconnect(data, config, dir, connected::incrementAndGet);
    }

    private MySQLStorage mysql() {
        return assertInstanceOf(MySQLStorage.class, data.storage());
    }

    @Test
    void theSameProblemIsReportedOnce() {
        final MySQLReconnect reconnect = startWithout("Port", 1);
        assertFalse(warnings.isEmpty());
        warnings.clear();
        for (int i = 0; i < 3; i++) {
            reconnect.retry();
        }
        assertEquals(List.of(), warnings);
        assertTrue(reconnect.tryNow(config).contains("can't be reached"));
        assertEquals(1, warnings.size(), "an admin who asks is told again");
        assertTrue(data.isFallback());
        assertEquals(0, connected.get());
    }

    @Test
    void leavesYamlAloneWhenStoppedOrNoLongerWanted() {
        final MySQLReconnect reconnect = startWithout("Port", 1);
        config.set("Other.Storage.Type", "YAML");
        assertNull(reconnect.tryNow(config));
        reconnect.stop();
        config.set("Other.Storage.Type", "MySQL");
        assertNull(reconnect.tryNow(config));
        reconnect.retry();
        assertTrue(data.isFallback());
        assertEquals(0, connected.get());
    }

    @Test
    void movesOverOnceMySQLIsBack() {
        assumeTrue(hasDatabase(), "CF_TEST_MYSQL isn't set");
        final Object port = config.get(MYSQL + "Port");
        final MySQLReconnect reconnect = startWithout("Port", 1);
        data.markOnline(alice);
        data.recordLogin(alice, "Alice", null, 1000L);
        data.loadOnline(alice);
        data.recordFeelingSent(alice, "Hug");
        data.recordFeelingSent(null, "Hug"); // not in global.yml yet, which is imported
        reconnect.retry();
        assertTrue(data.isFallback());

        config.set(MYSQL + "Port", port);
        reconnect.retry();
        assertEquals(1, mysql().load(alice).getSent("Hug"));
        assertEquals(Map.of("Hug", 2), mysql().getGlobalSent());
        assertEquals(2, data.globalSent("Hug"));
        assertFalse(new OutageJournal(dir).exists());

        reconnect.retry();
        assertEquals(1, connected.get());
        data.recordFeelingSent(alice, "Hug");
        assertEquals(2, mysql().load(alice).getSent("Hug"));
    }

    @Test
    void addsToWhatMySQLAlreadyHas() throws Exception {
        assumeTrue(hasDatabase(), "CF_TEST_MYSQL isn't set");
        final Object port = config.get(MYSQL + "Port");
        final PlayerStorage before = StorageFactory.create(config, dir);
        before.recordLogin(alice, "Alice", null, 1L);
        before.setMuted(alice, true);
        before.incrementSent(alice, "Hug");
        before.close();
        new YamlStorage(dir).recordLogin(bob, "Bob", null, 1L); // MySQL never heard of Bob

        final MySQLReconnect reconnect = startWithout("Port", 1);
        data.markOnline(alice);
        data.recordLogin(alice, "Alice", null, 1000L);
        data.loadOnline(alice);
        data.recordFeelingSent(alice, "Hug");
        assertTrue(data.setMuted(bob, true));
        assertFalse(data.getForCheck(alice).isMuted());

        config.set(MYSQL + "Port", port);
        reconnect.retry();
        assertTrue(data.peek(alice).isMuted());
        assertEquals(2, data.peek(alice).getSent("Hug"));
        assertTrue(mysql().load(bob).isMuted());
    }

    @Test
    void refusedLoginsAreOnlyTriedAgainWhenAsked() {
        assumeTrue(hasDatabase(), "CF_TEST_MYSQL isn't set");
        final Object password = config.get(MYSQL + "Password");
        final MySQLReconnect reconnect = startWithout("Password", "wrong");
        assertTrue(reconnect.tryNow(config).contains("Check Username and Password"));

        config.set(MYSQL + "Password", password);
        reconnect.retry();
        assertTrue(data.isFallback());
        assertNull(reconnect.tryNow(config));
        assertFalse(data.isFallback());
        assertEquals(0, connected.get());
    }

    @Test
    void missingRightsAreExplained() {
        assumeTrue(hasDatabase(), "CF_TEST_MYSQL isn't set");
        final MySQLReconnect reconnect = startWithout("Database", "cf_missing");
        assertTrue(reconnect.tryNow(config).contains("Check Database"));
    }

    @Test
    void aFailedTryLeavesNoConnectionsOpen() throws Exception {
        assumeTrue(hasDatabase(), "CF_TEST_MYSQL isn't set");
        StorageFactory.create(config, dir).close();
        final Object port = config.get(MYSQL + "Port");
        final MySQLReconnect reconnect = startWithout("Port", 1);
        config.set(MYSQL + "Port", port);
        sql("UPDATE " + prefix + "meta SET value = 'x' WHERE name = 'schema_version'");
        assertTrue(reconnect.tryNow(config).contains("the console has the details"));
        final long until = System.currentTimeMillis() + 5_000L;
        while (poolThreads() > 0 && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }
        assertEquals(0, poolThreads());
    }

    private static long poolThreads() {
        return Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().startsWith("ChatFeelings-MySQL")).count();
    }

    @Test
    void aFailedCopyIsStartedOver() throws Exception {
        assumeTrue(hasDatabase(), "CF_TEST_MYSQL isn't set");
        StorageFactory.create(config, dir).close();
        final Object port = config.get(MYSQL + "Port");
        final MySQLReconnect reconnect = startWithout("Port", 1);
        data.recordLogin(alice, "Alice", null, 1000L);
        data.recordFeelingSent(alice, "Hug");

        config.set(MYSQL + "Port", port);
        sql("ALTER TABLE " + prefix + "global_stats CHANGE sent broken BIGINT");
        assertTrue(reconnect.tryNow(config).contains("the console has the details"));
        assertTrue(data.isFallback());
        data.recordFeelingSent(alice, "Hug");

        sql("ALTER TABLE " + prefix + "global_stats CHANGE broken sent BIGINT NOT NULL DEFAULT 0");
        assertNull(reconnect.tryNow(config));
        assertEquals(2, mysql().load(alice).getSent("Hug"));
        assertEquals(Map.of("Hug", 2), mysql().getGlobalSent());
    }
}
