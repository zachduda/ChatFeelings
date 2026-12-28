package com.zachduda.chatfeelings.storage;

import com.zachduda.chatfeelings.util.Log;
import org.bukkit.configuration.file.FileConfiguration;

import javax.net.ssl.SSLException;
import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Locale;

public final class StorageFactory {
    private static final String MYSQL = "Other.Storage.MySQL.";

    private StorageFactory() {
    }

    // YAML or MYSQL
    public static String configuredType(FileConfiguration config) {
        return switch (config.getString("Other.Storage.Type", "YAML").trim().toUpperCase(Locale.ROOT)) {
            case "MYSQL", "MARIADB" -> "MYSQL";
            default -> "YAML";
        };
    }

    public static PlayerStorage create(FileConfiguration config, File dataFolder) {
        if (!configuredType(config).equals("MYSQL")) {
            return new YamlStorage(dataFolder);
        }

        MySQLStorage mysql = null;
        try {
            mysql = connect(config);
            catchUp(mysql, config, dataFolder);
            Log.info("Connected to MySQL for player data storage.");
            return mysql;
        } catch (SQLException | IOException | RuntimeException err) {
            if (mysql != null) {
                mysql.close();
            }
            Log.warn("Unable to connect to MySQL", err);
            Log.warn("------------------------------------------------------------------");
            Log.warn("MySQL " + advice(err));
            Log.warn("Until it works, ChatFeelings uses the Data folder and copies what changed into MySQL afterwards.");
            Log.warn("It keeps trying, so no restart is needed. If you fix Other.Storage in config.yml, use /cf reload.");
            Log.warn("------------------------------------------------------------------");
            return new JournalingStorage(new YamlStorage(dataFolder), new OutageJournal(dataFolder), err);
        }
    }

    static MySQLStorage connect(FileConfiguration config) throws SQLException {
        final boolean useSsl = config.getBoolean(MYSQL + "Use-SSL", false);
        final MySQLStorage mysql = new MySQLStorage(
                config.getString(MYSQL + "Host", "localhost"),
                config.getInt(MYSQL + "Port", 3306),
                config.getString(MYSQL + "Database", "chatfeelings"),
                config.getString(MYSQL + "Username", "root"),
                config.getString(MYSQL + "Password", ""),
                useSsl,
                config.getBoolean(MYSQL + "Allow-Public-Key-Retrieval", !useSsl),
                config.getString(MYSQL + "Table-Prefix", "cf_"),
                config.getString(MYSQL + "Properties", ""));
        try {
            mysql.init();
            return mysql;
        } catch (SQLException | RuntimeException err) {
            mysql.close();
            throw err;
        }
    }

    // Copies in what MySQL is missing: the whole Data folder if it's new, or else what changed during an outage.
    static void catchUp(MySQLStorage mysql, FileConfiguration config, File dataFolder) throws SQLException, IOException {
        int imported = -1;
        if (config.getBoolean(MYSQL + "Import-From-YAML", true)) {
            imported = mysql.importFromYaml(dataFolder);
            if (imported > 0) {
                Log.notice("Imported " + imported + " player file(s) from the Data folder into MySQL. "
                        + "The old files were left in place as a backup.");
            }
        }
        final OutageJournal journal = new OutageJournal(dataFolder);
        if (!journal.exists()) {
            return;
        }
        if (imported < 0) { // an import already includes them
            final OutageJournal.Changes changes = journal.read();
            mysql.replay(changes);
            Log.notice("Copied " + changes.entries() + " change(s) made while MySQL was unreachable into MySQL.");
        }
        journal.archive();
    }

    static String advice(Exception err) {
        if (err instanceof IllegalArgumentException) {
            return "isn't set up right: " + err.getMessage();
        }
        if (isUnreachable(err)) {
            return "can't be reached. Is it running, and are Host and Port right?";
        }
        final String state = err instanceof SQLException sql ? sql.getSQLState() : null;
        if ("28000".equals(state)) {
            return "refused the login. Check Username and Password.";
        }
        if ("42000".equals(state)) {
            return "doesn't let that user use the database. Check Database and the user's rights.";
        }
        return "can't be used yet, the console has the details.";
    }

   // fallback
    static boolean isUnreachable(Exception err) {
        final Throwable root = MySQLStorage.rootCause(err);
        return err instanceof SQLException && root instanceof IOException && !(root instanceof SSLException);
    }
}
