package com.zachduda.chatfeelings.storage;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLHandshakeException;
import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageFactoryTest {
    @TempDir
    File dir;

    private static String type(String configured) {
        final YamlConfiguration c = new YamlConfiguration();
        c.set("Other.Storage.Type", configured);
        return StorageFactory.configuredType(c);
    }

    @Test
    void storageTypeIsNormalized() {
        assertEquals("MYSQL", type(" mysql "));
        assertEquals("MYSQL", type("MariaDB"));
        assertEquals("YAML", type("postgres"), "unknown types keep the default");
        assertEquals("YAML", StorageFactory.configuredType(new YamlConfiguration()));
    }

    private static MySQLStorage mysql(String tablePrefix) {
        return new MySQLStorage("127.0.0.1", 1, "chatfeelings", "root", "", false, tablePrefix, "");
    }

    /** The prefix is pasted into SQL statements, so only letters, digits and '_' may get through. */
    @Test
    void unsafeTablePrefixesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> mysql("cf_; DROP TABLE cf_players; --"));
        assertThrows(IllegalArgumentException.class, () -> mysql("cf-"));
        assertThrows(IllegalArgumentException.class, () -> mysql("a".repeat(33)));
        assertThrows(IllegalArgumentException.class, () -> mysql(null));
        assertDoesNotThrow(() -> mysql(""));
        assertDoesNotThrow(() -> mysql("Survival_1_"));
    }

    private static void assertAdvice(String expected, Exception err) {
        assertTrue(StorageFactory.advice(err).contains(expected), StorageFactory.advice(err));
    }

    @Test
    void adviceFitsTheProblem() {
        assertAdvice("can't be reached", new SQLException("x", "08S01", new ConnectException("Connection refused")));
        assertAdvice("the console has the details", new SQLException("x", "08S01", new SSLHandshakeException("bad certificate")));
        assertAdvice("the console has the details", new SQLException("Too many connections", "08004"));
        assertAdvice("Check Username and Password", new SQLException("Access denied", "28000"));
        assertAdvice("Check Database", new SQLException("Unknown database", "42000"));
        assertAdvice("the console has the details", new IOException("couldn't read the journal"));
        assertAdvice("Port must be between", assertThrows(IllegalArgumentException.class, () ->
                new MySQLStorage("localhost", 0, "chatfeelings", "root", "", false, "", "")));
    }

    @Test
    void brokenMySQLSettingsFallBackToYaml() {
        final YamlConfiguration c = new YamlConfiguration();
        c.set("Other.Storage.Type", "MySQL");
        c.set("Other.Storage.MySQL.Host", "127.0.0.1");
        c.set("Other.Storage.MySQL.Port", 1); // nothing listens here
        c.set("Other.Storage.MySQL.Table-Prefix", "bad prefix!");
        assertInstanceOf(JournalingStorage.class, StorageFactory.create(c, dir));

        c.set("Other.Storage.MySQL.Table-Prefix", "cf_");
        assertInstanceOf(JournalingStorage.class, StorageFactory.create(c, dir), "an unreachable database doesn't stop startup");
    }
}
