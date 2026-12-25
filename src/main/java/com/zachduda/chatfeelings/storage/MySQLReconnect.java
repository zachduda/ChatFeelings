package com.zachduda.chatfeelings.storage;

import com.zachduda.chatfeelings.util.Log;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps trying to reach a MySQL server that couldn't be used on startup, then moves player data over from the YAML
 * files that stood in for it.
 */
public final class MySQLReconnect {
    private static final Duration RETRY = Duration.ofSeconds(15);
    /**
     * For problems that waiting doesn't solve. Some hosts block whoever keeps failing to log in, and saving waits
     * during each try to copy.
     */
    private static final Duration SLOW_RETRY = Duration.ofMinutes(5);
    private static final int MAX_WARNINGS = 10;

    private final PlayerDataService data;
    private final File dataFolder;
    private final Runnable onConnected;
    private final ReentrantLock trying = new ReentrantLock();
    /** Problems that were already logged as a warning. */
    private final Set<String> reported = ConcurrentHashMap.newKeySet();
    /** Not the server's or ChatFeelings' own pool, since stopping would wait for a try that takes long. */
    private final ScheduledExecutorService thread = Executors.newSingleThreadScheduledExecutor(task -> {
        final Thread t = new Thread(task, "ChatFeelings MySQL Reconnect");
        t.setDaemon(true);
        return t;
    });
    private volatile FileConfiguration config;
    private volatile long notBefore;
    private volatile boolean stopped = false;

    /** @param onConnected runs in the background once MySQL is in use, unless {@link #tryNow} got it connected */
    public MySQLReconnect(PlayerDataService data, FileConfiguration config, File dataFolder, Runnable onConnected) {
        this.data = data;
        this.config = config;
        this.dataFolder = dataFolder;
        this.onConnected = onConnected;
        if (data.storage() instanceof JournalingStorage fallback) {
            isNew(fallback.cause());
            waitAfter(fallback.cause(), false);
        }
    }

    public void start() {
        thread.scheduleWithFixedDelay(() -> {
            try {
                retry();
            } catch (Throwable err) {
                if (!stopped) {
                    Log.severe("An error occurred while trying to connect to MySQL", err);
                }
            }
        }, RETRY.toMillis(), RETRY.toMillis(), TimeUnit.MILLISECONDS);
    }

    public void stop() {
        stopped = true;
        thread.shutdown();
    }

    void retry() {
        if (System.currentTimeMillis() < notBefore || !trying.tryLock()) {
            return;
        }
        try {
            if (stopped) {
                return;
            }
            final Exception problem = moveToMySQL();
            if (problem == null) {
                if (!data.isFallback()) {
                    onConnected.run();
                }
            } else if (!stopped && isNew(problem)) {
                Log.warn("MySQL " + StorageFactory.advice(problem), problem);
            } else {
                Log.debug("Still can't use MySQL: " + problem.getMessage());
            }
        } finally {
            trying.unlock();
        }
    }

    /**
     * Blocking: tries right away with new settings.
     *
     * @return what's wrong, for an admin, or null if MySQL is in use or no longer configured
     */
    public String tryNow(FileConfiguration newConfig) {
        trying.lock();
        try {
            config = newConfig;
            final Exception problem = moveToMySQL();
            if (problem == null) {
                return null;
            }
            isNew(problem);
            Log.warn("Unable to connect to MySQL", problem);
            return "MySQL " + StorageFactory.advice(problem) + " Until it works, player data is kept in the Data folder.";
        } finally {
            trying.unlock();
        }
    }

    /** @return what went wrong, or null if MySQL is in use now or there's nothing to do */
    private Exception moveToMySQL() {
        final FileConfiguration settings = config;
        if (stopped || !data.isFallback() || !StorageFactory.configuredType(settings).equals("MYSQL")) {
            return null;
        }
        MySQLStorage connected = null;
        try {
            final MySQLStorage mysql = StorageFactory.connect(settings);
            connected = mysql;
            if (!stopped && data.replaceFallback(mysql, () -> StorageFactory.catchUp(mysql, settings, dataFolder))) {
                Log.notice("Connected to MySQL, so player data is stored there from now on.");
                stop();
            }
            return null;
        } catch (SQLException | IOException | RuntimeException err) {
            waitAfter(err, connected != null);
            return err;
        } finally {
            if (connected != null && data.storage() != connected) {
                connected.close();
            }
        }
    }

    private void waitAfter(Exception problem, boolean copying) {
        final boolean soon = StorageFactory.isUnreachable(problem) && !copying;
        notBefore = soon ? 0L : System.currentTimeMillis() + SLOW_RETRY.toMillis();
    }

    private boolean isNew(Exception problem) {
        return reported.size() < MAX_WARNINGS && reported.add(String.valueOf(problem.getMessage()));
    }
}
