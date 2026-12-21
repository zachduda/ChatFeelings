package com.zachduda.chatfeelings.storage;

import com.zachduda.chatfeelings.util.Log;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Locale;

public final class StorageFactory {
    private StorageFactory() {
    }

    /** The backend configured under Other.Storage.Type, normalized to "YAML" or "MYSQL". */
    public static String configuredType(FileConfiguration config) {
        final String type = config.getString("Other.Storage.Type", "YAML").trim().toUpperCase(Locale.ROOT);
        return (type.equals("MYSQL") || type.equals("MARIADB")) ? "MYSQL" : "YAML";
    }

    /**
     * Builds the configured storage backend. If MySQL is selected but can't be reached, this logs why and falls
     * back to YAML so the plugin keeps working, recording every change so it can be copied into MySQL later.
     */
    public static PlayerStorage create(FileConfiguration config, File dataFolder) {
        if (!configuredType(config).equals("MYSQL")) {
            return new YamlStorage(dataFolder);
        }

        final String base = "Other.Storage.MySQL.";
        MySQLStorage mysql = null;
        try {
            final boolean useSsl = config.getBoolean(base + "Use-SSL", false);
            mysql = new MySQLStorage(
                    config.getString(base + "Host", "localhost"),
                    config.getInt(base + "Port", 3306),
                    config.getString(base + "Database", "chatfeelings"),
                    config.getString(base + "Username", "root"),
                    config.getString(base + "Password", ""),
                    useSsl,
                    config.getBoolean(base + "Allow-Public-Key-Retrieval", !useSsl),
                    config.getString(base + "Table-Prefix", "cf_"),
                    config.getString(base + "Properties", ""));
            mysql.init();
            Log.info("Connected to MySQL for player data storage.");

            int imported = -1;
            if (config.getBoolean(base + "Import-From-YAML", true)) {
                imported = mysql.importFromYaml(dataFolder);
                if (imported > 0) {
                    Log.notice("Imported " + imported + " player file(s) from the Data folder into MySQL. "
                            + "The old files were left in place as a backup.");
                }
            }
            applyOutageJournal(mysql, new OutageJournal(dataFolder), imported >= 0);
            return mysql;
        } catch (Exception err) {
            if (mysql != null) {
                mysql.close();
            }
            Log.warn("Unable to connect to MySQL", err);
            Log.warn("------------------------------------------------------------------");
            Log.warn("ChatFeelings is using YAML files in the Data folder until MySQL can be reached.");
            Log.warn("Mutes, ignores and stats changed meanwhile are recorded in Data/" + OutageJournal.FILE
                    + " and copied into MySQL on the first restart that connects. Check Other.Storage in config.yml.");
            Log.warn("------------------------------------------------------------------");
            return new JournalingStorage(new YamlStorage(dataFolder), new OutageJournal(dataFolder));
        }
    }

    /** @param imported true if the Data folder was just imported, which already includes the journaled changes */
    static void applyOutageJournal(MySQLStorage mysql, OutageJournal journal, boolean imported) {
        if (!journal.exists()) {
            return;
        }
        if (imported) {
            journal.archive();
            return;
        }
        try {
            final int applied = mysql.replay(journal.read());
            journal.archive();
            Log.notice("Copied " + applied + " change(s) made while MySQL was unreachable into MySQL.");
        } catch (IOException | SQLException err) {
            Log.warn("Couldn't copy the changes in Data/" + OutageJournal.FILE + " into MySQL. "
                    + "They'll be tried again on the next restart.", err);
        }
    }
}
