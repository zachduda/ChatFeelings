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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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

    /** MariaDB's driver only accepts its own prefix. */
    @Test
    void urlMatchesTheDriver() throws Exception {
        final MySQLStorage storage = new MySQLStorage("localhost", 3306, "cf", "u", "p", false, "cf_", "");
        final String mysql = storage.urlFor("com.mysql.cj.jdbc.Driver");
        assertTrue(mysql.startsWith("jdbc:mysql://localhost:3306/cf?"));
        assertTrue(mysql.contains("rewriteBatchedStatements=true"));
        final String mariadb = storage.urlFor("org.mariadb.jdbc.Driver");
        assertTrue(mariadb.startsWith("jdbc:mariadb://localhost:3306/cf?"));
        assertTrue(mariadb.contains("rewriteBatchedStatements=false"));
    }

    @Test
    void anUnreachableDatabaseIsNotAMissingPlayer() {
        final MySQLStorage storage = new MySQLStorage("127.0.0.1", 1, "cf", "u", "p", false, "cf_", "");
        assertThrows(StorageException.class, () -> storage.load(alice));
        assertThrows(StorageException.class, () -> storage.findUUIDByName("Alice"));
        assertThrows(StorageException.class, () -> storage.setMuted(alice, true));
        assertThrows(StorageException.class, () -> storage.toggleIgnoring(alice, bob));
        assertThrows(StorageException.class, storage::listAll);
        assertFalse(storage.recordLogin(alice, "Alice", null, 1000L));
    }

    @Test
    void unsafeHostAndDatabaseAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new MySQLStorage("host/evil", 3306, "cf", "u", "p", false, "cf_", ""));
        assertThrows(IllegalArgumentException.class,
                () -> new MySQLStorage("localhost", 3306, "cf?x=1", "u", "p", false, "cf_", ""));
        assertThrows(IllegalArgumentException.class,
                () -> new MySQLStorage("localhost", 0, "cf", "u", "p", false, "cf_", ""));
        for (String host : List.of("db.local:3306", "[::1]:3306")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new MySQLStorage(host, 3306, "cf", "u", "p", false, "cf_", ""), host);
        }
        for (String host : List.of("::1", "[::1]", "fe80::1%eth0", "10.0.0.5")) {
            assertDoesNotThrow(() -> new MySQLStorage(host, 3306, "cf", "u", "p", false, "cf_", ""), host);
        }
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
        final JournalingStorage fallback = new JournalingStorage(new YamlStorage(dir), journal, null);
        fallback.recordLogin(alice, "AliceOld", "2.2.2.2", 4000L); // older than MySQL's: name kept
        fallback.recordLogin(bob, "Bob", "3.3.3.3", 6000L);
        assertTrue(fallback.setMuted(bob, true));
        assertEquals(Boolean.FALSE, fallback.toggleAllowFeelings(bob));
        assertEquals(Boolean.TRUE, fallback.toggleIgnoring(bob, alice));
        fallback.incrementSent(bob, "Hug");
        fallback.incrementSent(bob, "Hug");
        fallback.incrementGlobalSent("Hug");
        final UUID stranger = UUID.randomUUID(); // no login recorded, so there's nothing to add these to
        journal.append(OutageJournal.SENT, stranger.toString(), "Hug");
        journal.append(OutageJournal.IGNORE, stranger.toString(), alice.toString(), "true");
        assertTrue(journal.exists());

        StorageFactory.catchUp(mysql, new YamlConfiguration(), dir);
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
        assertNull(mysql.load(stranger));
    }

    @Test
    void replayedChangesAddToWhatIsThere() throws Exception {
        final MySQLStorage mysql = open();
        for (UUID player : List.of(alice, bob)) {
            mysql.recordLogin(player, "Player", null, 1L);
            mysql.toggleIgnoring(player, alice);
            mysql.incrementSent(player, "Hug");
        }
        final OutageJournal journal = new OutageJournal(dir);
        final UUID carol = UUID.randomUUID();
        for (UUID player : List.of(alice, bob, carol)) { // enough for the driver to send them as one statement
            for (int i = 0; i < 3; i++) {
                journal.append(OutageJournal.SENT, player.toString(), "Hug");
                journal.append(OutageJournal.SENT, player.toString(), "Slap");
            }
            journal.append(OutageJournal.IGNORE, player.toString(), alice.toString(), "false");
            journal.append(OutageJournal.IGNORE, player.toString(), bob.toString(), "true");
            journal.append(OutageJournal.MUTE, player.toString(), "true");
        }
        journal.append(OutageJournal.LOGIN, carol.toString(), "Carol", "", "5"); // written last, still counted
        mysql.replay(journal.read());

        for (UUID player : List.of(alice, bob)) {
            final PlayerData d = mysql.load(player);
            assertEquals(Map.of("Hug", 4, "Slap", 3), d.getSentStats());
            assertEquals(7, d.getTotalSent());
            assertEquals(Set.of(bob.toString()), d.getIgnoring());
            assertTrue(d.isMuted());
        }
        assertEquals(6, mysql.load(carol).getTotalSent());
        assertTrue(mysql.load(carol).isMuted());
    }

    @Test
    void aReplayThatDeadlocksIsTriedAgain() throws Exception {
        final MySQLStorage mysql = open();
        final OutageJournal journal = new OutageJournal(dir);
        final List<String> both = Stream.of(alice, bob).map(UUID::toString).sorted().toList();
        for (String player : both) {
            mysql.recordLogin(UUID.fromString(player), "Player", null, 1L);
            journal.append(OutageJournal.SENT, player, "Hug");
        }
        final OutageJournal.Changes changes = journal.read();
        try (Connection other = raw(); Statement st = other.createStatement()) {
            other.setAutoCommit(false);
            for (int i = 0; i < 50; i++) { // MySQL undoes whichever changed less
                st.execute("INSERT INTO " + prefix + "global_stats VALUES ('Other" + i + "', 1)");
            }
            st.execute("UPDATE " + prefix + "players SET ip = 'x' WHERE uuid = '" + both.get(1) + "'");
            final CompletableFuture<Void> replay = CompletableFuture.runAsync(() -> {
                try {
                    mysql.replay(changes);
                } catch (SQLException err) {
                    throw new IllegalStateException(err);
                }
            });
            Thread.sleep(500); // it has the first player now and waits for the second
            st.execute("UPDATE " + prefix + "players SET ip = 'x' WHERE uuid = '" + both.get(0) + "'");
            other.commit();
            replay.get(20, TimeUnit.SECONDS);
        }
        for (String player : both) {
            assertEquals(1, mysql.load(UUID.fromString(player)).getSent("Hug"));
        }
    }

    @Test
    void aFailedImportCanBeTriedAgain() throws Exception {
        writeYamlPlayer(alice, "Alice", 4);
        final MySQLStorage s = open();
        sql("RENAME TABLE " + prefix + "global_stats TO " + prefix + "gone");
        assertThrows(SQLException.class, () -> s.importFromYaml(dir));
        sql("RENAME TABLE " + prefix + "gone TO " + prefix + "global_stats");
        assertNull(s.load(alice));
        assertEquals(1, s.importFromYaml(dir));
        assertEquals("Alice", s.load(alice).getUsername());
    }

    @Test
    void droppedConnectionsAreRetried() throws Exception {
        final MySQLStorage s = open();
        s.recordLogin(alice, "Alice", null, 1L);
        final List<CompletableFuture<PlayerData>> busy = new ArrayList<>();
        for (int i = 0; i < 40; i++) { // so there's more than one connection to lose
            busy.add(CompletableFuture.supplyAsync(() -> s.load(alice), task -> new Thread(task).start()));
        }
        for (CompletableFuture<PlayerData> load : busy) {
            load.get(10, TimeUnit.SECONDS);
        }
        final String user = env()[3];
        final List<Long> ids = new ArrayList<>();
        try (Connection c = raw(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT id FROM information_schema.processlist WHERE user = '" + user
                     + "' AND id <> CONNECTION_ID()")) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        }
        try (Connection c = raw(); Statement st = c.createStatement()) {
            for (long id : ids) {
                try {
                    st.execute("KILL " + id);
                } catch (SQLException alreadyGone) {
                    // fine
                }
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
