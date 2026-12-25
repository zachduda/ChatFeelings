package com.zachduda.chatfeelings.config;

import com.zachduda.chatfeelings.util.Log;
import com.zachduda.chatfeelings.util.McVersion;
import com.zachduda.chatfeelings.util.YamlFiles;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Brings config.yml up to date: adds missing keys, applies version migrations and writes the header. */
public final class ConfigUpdater {
    static final int VERSION = 9;
    private static final String DISCORD = "zachduda.com/discord";
    private static final Set<String> STORAGE_TYPES = Set.of("YAML", "MYSQL", "MARIADB");

    private ConfigUpdater() {
    }

    /** What's wrong with config.yml (see {@link YamlFiles.Loaded#problem}), or null if it can be loaded. */
    public static String problem(JavaPlugin plugin) {
        return YamlFiles.load(file(plugin)).problem();
    }

    private static File file(JavaPlugin plugin) {
        return new File(plugin.getDataFolder(), "config.yml");
    }

    /**
     * Updates the plugin's loaded config and saves it, unless config.yml couldn't be parsed.
     *
     * @return settings with a value that can't be used, already logged
     */
    public static List<String> update(JavaPlugin plugin) {
        final String problem = problem(plugin);
        final FileConfiguration c = plugin.getConfig();
        final List<String> mistakes = mistakes(c, c.getDefaults()).stream().map(m -> "config.yml: " + m).toList();

        c.options().copyDefaults(true);
        migrate(c);
        trackServerVersion(c, McVersion.current().majorMinor("."));
        c.set("Version", VERSION); // right below LVU in a new file
        YamlFiles.setHeader(c, List.of(
                "Thanks for downloading ChatFeelings!",
                "Each feeling's messages & sounds are in the Feelings folder. Other messages are in messages.yml.",
                "Having trouble? Join our support discord: " + DISCORD));

        if (problem == null) {
            YamlFiles.saveIfChanged(c, file(plugin));
        } else {
            Log.warn("config.yml " + problem + ", so default settings are being used until that's fixed. "
                    + "The file was not changed.");
        }
        mistakes.forEach(Log::warn);
        return mistakes;
    }

    static void migrate(FileConfiguration c) {
        if (c.getBoolean("General.Radius.Enabled") && c.getDouble("General.Radius.Radius-In-Blocks") <= 0) {
            c.set("General.Radius.Radius-In-Blocks", 35);
            c.set("General.Radius.Enabled", false);
        }

        if (!c.contains("Version", true)) {
            return;
        }
        final int version = c.getInt("Version");
        if (version == VERSION) {
            return;
        }
        if (version <= 4) {
            c.set("Other.Bypass-Version-Block", null);
        }
        if (version < 6) {
            c.set("General.No-Violent-Cmds-When-Sleeping", null);
            setIfAbsent(c, "General.Cooldowns.Ignore-List.Enabled", true);
            setIfAbsent(c, "General.Cooldowns.Ignore-List.Seconds", 10);
        }
        if (version < 7) {
            c.set("Cooldowns.Ignore-List.Enabled", null);
            c.set("Cooldowns.Ignore-List.Seconds", null);
        }
        if (version < 8) {
            // Feelings always needed a permission before this could be turned off.
            setIfAbsent(c, "General.Use-Feeling-Permissions", true);
            setIfAbsent(c, "General.Multi-Version-Support", false);
            setIfAbsent(c, "Other.CF-Alias", true);
        }
        if (version < 9 && c.getDefaults() != null) {
            addComments(c, c.getDefaults());
        }
        c.set("Version", VERSION);
    }

    private static void setIfAbsent(FileConfiguration c, String path, Object value) {
        if (!c.contains(path, true)) {
            c.set(path, value);
        }
    }

    /** Copies the comments that explain each setting, wherever the file doesn't have its own. */
    static void addComments(FileConfiguration c, ConfigurationSection shipped) {
        for (String path : shipped.getKeys(true)) {
            if (!shipped.isConfigurationSection(path)) {
                setIfAbsent(c, path, shipped.get(path));
            }
            if (c.getComments(path).isEmpty()) {
                c.setComments(path, shipped.getComments(path));
            }
        }
    }

    /** Settings that can't be used: the wrong kind of value (true/false, number, list), or one out of range. */
    static List<String> mistakes(ConfigurationSection c, ConfigurationSection shipped) {
        final List<String> out = new ArrayList<>();
        if (shipped == null) {
            return out;
        }
        for (String path : shipped.getKeys(true)) {
            final Object expected = shipped.get(path);
            final Object actual = c.get(path);
            final String kind = kind(expected);
            if (kind != null && actual != null && !kind.equals(kind(actual))) {
                out.add("'" + path + "' must be " + kind + ", not '" + actual + "'. Using " + expected + ".");
            }
        }
        final String type = c.getString("Other.Storage.Type", "YAML");
        if (!STORAGE_TYPES.contains(type.trim().toUpperCase(Locale.ROOT))) {
            out.add("'Other.Storage.Type' must be YAML or MySQL, not '" + type + "'. Using YAML.");
        }
        if (c.getBoolean("General.Radius.Enabled") && c.getDouble("General.Radius.Radius-In-Blocks") <= 0) {
            out.add("'General.Radius.Radius-In-Blocks' must be more than 0. The radius was turned off.");
        }
        if (c.getBoolean("Other.Player-Files.Cleanup") && c.getInt("Other.Player-Files.Cleanup-After-Days") < 1) {
            out.add("'Other.Player-Files.Cleanup-After-Days' must be at least 1. Nothing is cleaned up until it is.");
        }
        return out;
    }

    private static String kind(Object value) {
        if (value instanceof Boolean) {
            return "true or false";
        }
        if (value instanceof Number) {
            return "a number";
        }
        return value instanceof List<?> ? "a list" : null;
    }

    /** Warns once when the server's Minecraft version changes, since sound names may need updating. */
    static void trackServerVersion(FileConfiguration c, String current) {
        final String last = c.getString("LVU");
        if (last != null && !last.isEmpty() && !last.equals(current)) {
            Log.info("--------------------[ Server Version Updated ]----------------------");
            Log.warn("Your server was running " + last + " and is now running " + current + ".");
            Log.warn("Sound names in the Feelings folder may need to be changed if any sounds stop working.");
            Log.info("------------------------------------------------------------------");
        }
        c.set("LVU", current);
        if (c.getComments("LVU").isEmpty() && c.getDefaults() != null) {
            c.setComments("LVU", c.getDefaults().getComments("LVU")); // setting a new key loses its comment
        }
    }
}
