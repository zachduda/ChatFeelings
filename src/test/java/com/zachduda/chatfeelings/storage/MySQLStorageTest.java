package com.zachduda.chatfeelings.storage;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Runs against a real MySQL/MariaDB when CF_TEST_MYSQL is set to "host:port:database:user:password", otherwise
 * only the tests that need no database run.
 */
class MySQLStorageTest {
    private static final String ENV = System.getenv("CF_TEST_MYSQL");

    @TempDir
    File dir;

    private final String prefix = "t" + Long.toHexString(System.nanoTime()) + "_";
    private final List<MySQLStorage> opened = new ArrayList<>();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    private static String[] env() {
        assumeTrue(ENV != null && !ENV.isBlank(), "CF_TEST_MYSQL isn't set");
        return ENV.split(":", 5);
    }

    private MySQLStorage open() throws SQLException {
        final String[] e = env();
        final MySQLStorage storage = new MySQLStorage(e[0], Integer.parseInt(e[1]), e[2], e[3], e[4], false, prefix, "");
        storage.init();
        opened.add(storage);
        return storage;
    }

    private Connection raw() throws SQLException {
        final String[] e = env();
        return DriverManager.getConnection("jdbc:mysql://" + e[0] + ":" + e[1] + "/" + e[2]
                + "?useSSL=false&allowPublicKeyRetrieval=true", e[3], e[4]);
    }

    private void sql(String statement) throws SQLException {
        try (Connection c = raw(); Statement st = c.createStatement()) {
            st.execute(statement);
        }
    }

    private long count(String query) throws SQLException {
        try (Connection c = raw(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(query)) {
            return rs.next() ? rs.getLong(1) : 0;
        }
    }

    @AfterEach
    void dropTables() throws SQLException {
        opened.forEach(MySQLStorage::close);
        if (ENV == null || ENV.isBlank()) {
            return;
        }
        for (String table : List.of("ignores", "stats", "global_stats", "meta", "players")) {
            sql("DROP TABLE IF EXISTS " + prefix + table);
        }
    }

    private void writeYamlPlayer(UUID uuid, String name, int hugs) throws Exception {
        final YamlConfiguration fc = new YamlConfiguration();
        fc.set("UUID", uuid.toString());
        fc.set("Username", name);
        fc.set("Last-On", 1000L);
        fc.set("Muted", true);
        fc.set("Ignoring", List.of(bob.toString(), "not-a-uuid"));
        fc.set("Stats.Sent.Hug", hugs);
        fc.set("Stats.Sent.hug", 1);
        fc.set("Stats.Sent.Total", hugs + 1);
        final File data = new File(dir, "Data");
        data.mkdirs();
        fc.save(new File(data, uuid + ".yml"));
        final YamlConfiguration global = new YamlConfiguration();
        global.set("Feelings.Sent.Hug", 10);
        global.save(new File(data, YamlStorage.GLOBAL_FILE));
    }

    @Test
    void urlLetsPropertiesOverrideDefaults() {
        final String url = MySQLStorage.buildUrl("db.local", 3307, "cf", false, false, "?useSSL=true&serverTimezone=UTC");
        assertTrue(url.startsWith("jdbc:mysql://db.local:3307/cf?"));
        assertTrue(url.contains("useSSL=true"));
        assertFalse(url.contains("useSSL=false"));
        assertTrue(url.contains("serverTimezone=UTC"));
        assertTrue(url.contains("rewriteBatchedStatements=true"));
        assertTrue(url.contains("allowPublicKeyRetrieval=false"));
    }

    @Test
    void unsafeHostAndDatabaseAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new MySQLStorage("host/evil", 3306, "cf", "u", "p", false, "cf_", ""));
        assertThrows(IllegalArgumentException.class,
                () -> new MySQLStorage("localhost", 3306, "cf?x=1", "u", "p", false, "cf_", ""));
        assertThrows(IllegalArgumentException.class,
                () -> new MySQLStorage("localhost", 0, "cf", "u", "p", false, "cf_", ""));
    }

    @Test
    void playerDataRoundTrip() throws Exception {
        final MySQLStorage s = open();
        assertNull(s.load(alice));
        s.recordLogin(alice, "Alice", "1.2.3.4", 1000L);
        assertTrue(s.setMuted(alice, true));
        assertTrue(s.setMuted(alice, true), "setting the same value still finds the player");
        assertFalse(s.setMuted(bob, true));
        assertEquals(Boolean.FALSE, s.toggleAllowFeelings(alice));
        assertEquals(Boolean.TRUE, s.toggleIgnoring(alice, bob));
        s.incrementSent(alice, "Hug");
        s.incrementSent(alice, "Hug");
        s.recordLogin(alice, "AliceRenamed", null, 2000L);

        final PlayerData d = s.load(alice);
        assertEquals("AliceRenamed", d.getUsername());
        assertNull(d.getIp());
        assertTrue(d.isMuted());
        assertFalse(d.isAllowingFeelings());
        assertTrue(d.isIgnoring(bob));
        assertEquals(2, d.getSent("Hug"));
        assertEquals(2, d.getTotalSent());
        assertEquals(alice, s.findUUIDByName("alicerenamed"));

        s.incrementGlobalSent("Hug");
        assertEquals(1, s.getGlobalSent().get("Hug"));
        s.flush();
        s.incrementGlobalSent("Hug");
        assertEquals(2, s.getGlobalSent().get("Hug"));
        s.flush();
        assertEquals(2, count("SELECT sent FROM " + prefix + "global_stats WHERE feeling = 'Hug'"));

        assertFalse(s.deleteIfUnchanged(alice, 1000L));
        assertTrue(s.deleteIfUnchanged(alice, 2000L));
        assertEquals(0, count("SELECT COUNT(*) FROM " + prefix + "stats"));
    }

    @Test
    void schemaVersionIsRecordedAndInitIsRepeatable() throws Exception {
        open();
        open();
        assertEquals(MySQLStorage.SCHEMA_VERSION,
                count("SELECT value FROM " + prefix + "meta WHERE name = 'schema_version'"));
    }

    @Test
    void yamlIsImportedOnlyOnce() throws Exception {
        writeYamlPlayer(alice, "Alice", 4);
        final MySQLStorage s = open();
        assertEquals(1, s.importFromYaml(dir));

        final PlayerData d = s.load(alice);
        assertTrue(d.isMuted());
        assertEquals(5, d.getSent("Hug"), "keys differing only by case are added together");
        assertEquals(1, d.getIgnoring().size(), "invalid UUIDs aren't imported");
        assertEquals(10, s.getGlobalSent().get("Hug"));

        // Emptied later (ie: everyone purged): the old files must not come back, nor the global stats double.
        sql("DELETE FROM " + prefix + "players");
        assertEquals(-1, open().importFromYaml(dir));
        assertNull(s.load(alice));
        assertEquals(10, s.getGlobalSent().get("Hug"));
    }

    @Test
    void tablesInUseBeforeTheMarkerCountAsImported() throws Exception {
        final MySQLStorage s = open();
        s.recordLogin(bob, "Bob", null, 1L);
        writeYamlPlayer(alice, "Alice", 4);
        assertEquals(-1, s.importFromYaml(dir));
        assertNull(s.load(alice));
        assertEquals(1, count("SELECT COUNT(*) FROM " + prefix + "meta WHERE name = 'yaml_import'"));
    }

    @Test
    void outageJournalIsReplayed() throws Exception {
        final MySQLStorage mysql = open();
        mysql.recordLogin(alice, "Alice", "1.1.1.1", 5000L);
        mysql.importFromYaml(dir); // marks the database as set up

        final OutageJournal journal = new OutageJournal(dir);
        final JournalingStorage fallback = new JournalingStorage(new YamlStorage(dir), journal);
        fallback.recordLogin(alice, "AliceOld", "2.2.2.2", 4000L); // older than MySQL's: name kept
        fallback.recordLogin(bob, "Bob", "3.3.3.3", 6000L);
        assertTrue(fallback.setMuted(bob, true));
        assertEquals(Boolean.FALSE, fallback.toggleAllowFeelings(bob));
        assertEquals(Boolean.TRUE, fallback.toggleIgnoring(bob, alice));
        fallback.incrementSent(bob, "Hug");
        fallback.incrementSent(bob, "Hug");
        fallback.incrementGlobalSent("Hug");
        assertTrue(journal.exists());

        StorageFactory.applyOutageJournal(mysql, journal, false);
        assertFalse(journal.exists());

        assertEquals("Alice", mysql.load(alice).getUsername());
        final PlayerData b = mysql.load(bob);
        assertNotNull(b);
        assertTrue(b.isMuted());
        assertFalse(b.isAllowingFeelings());
        assertTrue(b.isIgnoring(alice));
        assertEquals(2, b.getSent("Hug"));
        assertEquals(2, b.getTotalSent());
        assertEquals(1, mysql.getGlobalSent().get("Hug"));
    }

    @Test
    void droppedConnectionsAreRetried() throws Exception {
        final MySQLStorage s = open();
        s.recordLogin(alice, "Alice", null, 1L);
        final String user = env()[3];
        final List<Long> ids = new ArrayList<>();
        try (Connection c = raw(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT id FROM information_schema.processlist WHERE user = '" + user
                     + "' AND id <> CONNECTION_ID()")) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        }
        for (long id : ids) {
            try {
                sql("KILL " + id);
            } catch (SQLException alreadyGone) {
                // fine
            }
        }
        assertEquals("Alice", s.load(alice).getUsername());
    }

    @Test
    void factoryFallsBackWithJournalThenReplays() throws Exception {
        final String[] e = env();
        final YamlConfiguration c = new YamlConfiguration();
        c.set("Other.Storage.Type", "MySQL");
        c.set("Other.Storage.MySQL.Host", e[0]);
        c.set("Other.Storage.MySQL.Port", 1);
        c.set("Other.Storage.MySQL.Database", e[2]);
        c.set("Other.Storage.MySQL.Username", e[3]);
        c.set("Other.Storage.MySQL.Password", e[4]);
        c.set("Other.Storage.MySQL.Table-Prefix", prefix);

        open().importFromYaml(dir); // tables exist and are marked as set up

        final PlayerStorage down = StorageFactory.create(c, dir);
        assertInstanceOf(JournalingStorage.class, down);
        down.recordLogin(bob, "Bob", null, 10L);
        down.close();

        c.set("Other.Storage.MySQL.Port", Integer.parseInt(e[1]));
        final PlayerStorage up = StorageFactory.create(c, dir);
        assertInstanceOf(MySQLStorage.class, up);
        opened.add((MySQLStorage) up);
        assertEquals("Bob", up.load(bob).getUsername());
        assertFalse(new OutageJournal(dir).exists());
        assertEquals(Map.of(), up.getGlobalSent());
    }
}
