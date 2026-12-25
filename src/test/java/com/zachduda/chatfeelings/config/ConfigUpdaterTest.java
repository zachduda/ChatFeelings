package com.zachduda.chatfeelings.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigUpdaterTest {
    /** The config.yml packaged in the jar. */
    static YamlConfiguration shippedConfig() throws Exception {
        try (InputStream in = ConfigUpdaterTest.class.getResourceAsStream("/config.yml")) {
            assertNotNull(in, "config.yml isn't packaged");
            final YamlConfiguration c = new YamlConfiguration();
            c.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            return c;
        }
    }

    /** If config.yml's Version fell behind, fresh installs would run old migrations (which turn on feeling permissions). */
    @Test
    void shippedConfigNeedsNoMigration() throws Exception {
        final YamlConfiguration c = shippedConfig();
        assertEquals(ConfigUpdater.VERSION, c.getInt("Version"));
        final String before = c.saveToString();
        ConfigUpdater.migrate(c);
        assertEquals(before, c.saveToString());
    }

    @Test
    void migratesOldVersions() {
        final YamlConfiguration c = new YamlConfiguration();
        c.set("Version", 4);
        c.set("Other.Bypass-Version-Block", true);
        c.set("General.No-Violent-Cmds-When-Sleeping", true);
        ConfigUpdater.migrate(c);
        assertEquals(ConfigUpdater.VERSION, c.getInt("Version"));
        assertNull(c.get("Other.Bypass-Version-Block"));
        assertNull(c.get("General.No-Violent-Cmds-When-Sleeping"));
        assertTrue(c.getBoolean("Other.CF-Alias"));
        assertEquals(10, c.getInt("General.Cooldowns.Ignore-List.Seconds"));
    }

    @Test
    void currentVersionIsLeftAlone() {
        final YamlConfiguration c = new YamlConfiguration();
        c.set("Version", ConfigUpdater.VERSION);
        c.set("General.Use-Feeling-Permissions", false);
        ConfigUpdater.migrate(c);
        assertFalse(c.getBoolean("General.Use-Feeling-Permissions"));
    }

    @Test
    void zeroRadiusIsDisabled() {
        final YamlConfiguration c = new YamlConfiguration();
        c.set("General.Radius.Enabled", true);
        c.set("General.Radius.Radius-In-Blocks", 0);
        ConfigUpdater.migrate(c);
        assertFalse(c.getBoolean("General.Radius.Enabled"));
        assertEquals(35, c.getInt("General.Radius.Radius-In-Blocks"));
    }

    @Test
    void radiusOfHalfABlockIsFine() {
        final YamlConfiguration c = new YamlConfiguration();
        c.set("General.Radius.Enabled", true);
        c.set("General.Radius.Radius-In-Blocks", 0.5);
        ConfigUpdater.migrate(c);
        assertTrue(c.getBoolean("General.Radius.Enabled"));
        assertEquals(0.5, c.getDouble("General.Radius.Radius-In-Blocks"));
    }

    @Test
    void migrationKeepsWhatTheAdminChose() {
        final YamlConfiguration c = new YamlConfiguration();
        c.set("Version", 5);
        c.set("General.Use-Feeling-Permissions", false);
        c.set("General.Multi-Version-Support", true);
        c.set("Other.CF-Alias", false);
        c.set("General.Cooldowns.Ignore-List.Seconds", 60);
        ConfigUpdater.migrate(c);
        assertFalse(c.getBoolean("General.Use-Feeling-Permissions"));
        assertTrue(c.getBoolean("General.Multi-Version-Support"));
        assertFalse(c.getBoolean("Other.CF-Alias"));
        assertEquals(60, c.getInt("General.Cooldowns.Ignore-List.Seconds"));
    }

    @Test
    void olderConfigsGetTheCommentsOfTheShippedOne() throws Exception {
        final YamlConfiguration c = new YamlConfiguration();
        c.loadFromString("Version: 8\nGeneral:\n  # Mine\n  Particles: false\n  Radius:\n    Enabled: true\n");
        c.setDefaults(shippedConfig());
        c.options().copyDefaults(true);
        ConfigUpdater.migrate(c);

        final YamlConfiguration saved = new YamlConfiguration();
        saved.loadFromString(c.saveToString());
        assertEquals(List.of("Mine"), saved.getComments("General.Particles"));
        assertFalse(saved.getBoolean("General.Particles"));
        assertTrue(saved.getBoolean("General.Radius.Enabled"));
        for (String path : List.of("General.Radius", "General.Use-Feeling-Permissions", "Other.Storage.Type")) {
            assertEquals(shippedConfig().getComments(path), saved.getComments(path), path);
        }
        assertEquals(shippedConfig().getKeys(true), saved.getKeys(true));
    }

    @Test
    void newConfigsHaveEveryComment() throws Exception {
        final YamlConfiguration c = new YamlConfiguration();
        c.setDefaults(shippedConfig());
        c.options().copyDefaults(true);
        ConfigUpdater.migrate(c);
        ConfigUpdater.trackServerVersion(c, "26.3");

        final YamlConfiguration saved = new YamlConfiguration();
        saved.loadFromString(c.saveToString());
        for (String path : shippedConfig().getKeys(true)) {
            assertEquals(shippedConfig().getComments(path), saved.getComments(path), path);
        }
        assertEquals("26.3", saved.getString("LVU"));
        assertEquals(ConfigUpdater.VERSION, saved.getInt("Version"));
    }

    @Test
    void valuesOfTheWrongKindAreReported() throws Exception {
        final YamlConfiguration c = shippedConfig();
        assertEquals(List.of(), ConfigUpdater.mistakes(c, shippedConfig()));
        c.set("General.Sounds", "yep");
        c.set("General.Cooldowns.Feelings.Seconds", "10s");
        c.set("General.Disabled-Sending-Worlds", "lobby");
        c.set("Other.Storage.Type", "SQLite");
        c.set("Other.Storage.MySQL.Password", 1234); // reads as text just fine
        assertEquals(List.of(
                "'General.Cooldowns.Feelings.Seconds' must be a number, not '10s'. Using 10.",
                "'General.Sounds' must be true or false, not 'yep'. Using true.",
                "'General.Disabled-Sending-Worlds' must be a list, not 'lobby'. Using [].",
                "'Other.Storage.Type' must be YAML or MySQL, not 'SQLite'. Using YAML."),
                ConfigUpdater.mistakes(c, shippedConfig()));
    }

    @Test
    void valuesOutOfRangeAreReported() throws Exception {
        final YamlConfiguration c = shippedConfig();
        c.set("General.Radius.Enabled", true);
        c.set("General.Radius.Radius-In-Blocks", 0);
        c.set("Other.Player-Files.Cleanup-After-Days", 0);
        final List<String> mistakes = ConfigUpdater.mistakes(c, shippedConfig());
        assertEquals(2, mistakes.size(), mistakes.toString());
        assertTrue(mistakes.get(0).startsWith("'General.Radius.Radius-In-Blocks' must be more than 0."));
        assertTrue(mistakes.get(1).startsWith("'Other.Player-Files.Cleanup-After-Days' must be at least 1."));
    }
}
