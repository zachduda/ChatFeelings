package com.zachduda.chatfeelings.storage;

import com.zachduda.chatfeelings.util.Log;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public final class PlayerDataService {
    private static final long SHARED_STORAGE_MAX_AGE_MILLIS = 15_000L;
    private static final long MISSING_RETRY_MILLIS = 5 * 60_000L;
    private static final long UNAVAILABLE_RETRY_MILLIS = 10_000L;
    private static final long SHARED_TOTALS_REFRESH_MILLIS = 60_000L;
    private static final long CLOSE_WAIT_SECONDS = 10L;

    private volatile PlayerStorage storage;
    private final PlayerDataCache cache;

    private final ReadWriteLock storageLock = new ReentrantReadWriteLock();
    private final long unavailableRetryMillis;
    private final Map<String, Integer> globalSent = new ConcurrentHashMap<>();
    private final Object globalSentLock = new Object();

    private final Map<String, Integer> sentHere = new ConcurrentHashMap<>();
    private final Map<UUID, Long> knownMissingUntil = new ConcurrentHashMap<>();
    private final Set<UUID> prefetching = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Login> unsavedLogins = new ConcurrentHashMap<>();
    private volatile boolean closed = false;
    private volatile long unavailableUntil = 0L;
    private volatile long nextTotalsRefresh = System.currentTimeMillis() + SHARED_TOTALS_REFRESH_MILLIS;

    private record Login(String username, String ip, long lastOn) {
    }

    private interface Hold extends AutoCloseable {
        @Override
        void close();
    }

    // Trasnferring missing copies into the storage method that's not up-to-date
    @FunctionalInterface
    interface CatchUp {
        void run() throws SQLException, IOException;
    }

    public PlayerDataService(PlayerStorage storage) {
        this(storage, UNAVAILABLE_RETRY_MILLIS);
    }

    PlayerDataService(PlayerStorage storage, long unavailableRetryMillis) {
        this.storage = storage;
        this.cache = new PlayerDataCache(maxCacheAge());
        this.unavailableRetryMillis = unavailableRetryMillis;
    }

    private long maxCacheAge() {
        return isSharedDatabase() ? SHARED_STORAGE_MAX_AGE_MILLIS : 0L;
    }

    // Saving
    private Hold hold() {
        storageLock.readLock().lock();
        return storageLock.readLock()::unlock;
    }

    private Hold tryHold() {
        return storageLock.readLock().tryLock() ? storageLock.readLock()::unlock : null;
    }

    boolean replaceFallback(PlayerStorage mysql, CatchUp catchUp) throws SQLException, IOException {
        storageLock.writeLock().lock();
        try {
            if (closed || !isFallback()) {
                return false;
            }
            storage.flush();
            catchUp.run();
            storage.close();
            storage = mysql;
            cache.storageChanged(maxCacheAge());
            knownMissingUntil.clear();
            unavailableUntil = 0L;
        } finally {
            storageLock.writeLock().unlock();
        }
        if (closed) {
            mysql.close(); // the shutdown didn't wait any longer
            return true;
        }
        loadGlobalSent();
        cache.online().forEach(this::loadOnline);
        return true;
    }

    public PlayerStorage storage() {
        return storage;
    }

    public boolean isSharedDatabase() {
        return storage instanceof MySQLStorage;
    }

    public boolean isFallback() {
        return storage instanceof JournalingStorage;
    }

    public PlayerData peek(UUID uuid) {
        return cache.peek(uuid);
    }

    public PlayerData get(UUID uuid) {
        try {
            return getForCheck(uuid);
        } catch (StorageException unavailable) {
            return null;
        }
    }

    public PlayerData getForCheck(UUID uuid) {
        if (!cache.needsRefresh(uuid)) {
            final PlayerData cached = cache.peek(uuid);
            if (cached != null) {
                return cached;
            }
        }
        return load(uuid);
    }

    public PlayerData getCached(UUID uuid) {
        final PlayerData cached = cache.peek(uuid);
        return cached != null ? cached : get(uuid);
    }

    private void markUnavailable() {
        unavailableUntil = System.currentTimeMillis() + unavailableRetryMillis;
    }

    private void rememberMissing(UUID uuid) {
        final long now = System.currentTimeMillis();
        knownMissingUntil.put(uuid, now + MISSING_RETRY_MILLIS);
        if (knownMissingUntil.size() > 512) {
            knownMissingUntil.values().removeIf(until -> until <= now);
        }
    }

    public void prefetch(UUID uuid, Executor executor) {
        if (!cache.needsRefresh(uuid) || System.currentTimeMillis() < unavailableUntil) {
            return;
        }
        final Long missingUntil = knownMissingUntil.get(uuid);
        if (missingUntil != null && missingUntil > System.currentTimeMillis()) {
            return;
        }
        if (prefetching.add(uuid)) {
            executor.execute(() -> {
                try {
                    get(uuid);
                } finally {
                    prefetching.remove(uuid);
                }
            });
        }
    }

    public PlayerData load(UUID uuid) {
        try (Hold hold = tryHold()) {
            final long stamp = cache.writeStamp();
            final PlayerData data = storage.load(uuid);
            if (hold != null) {
                cache.put(uuid, data, stamp);
                if (data == null) {
                    rememberMissing(uuid);
                } else {
                    knownMissingUntil.remove(uuid);
                }
            }
            return data;
        } catch (StorageException unavailable) {
            markUnavailable();
            final PlayerData cached = cache.peek(uuid);
            if (cached != null) {
                return cached;
            }
            throw unavailable;
        }
    }

    // non-blocking
    public void markOnline(UUID uuid) {
        cache.markOnline(uuid);
        knownMissingUntil.remove(uuid);
    }

    // non-blocking
    public void markOffline(UUID uuid) {
        cache.markOffline(uuid);
    }

    public boolean isOnline(UUID uuid) {
        return cache.isOnline(uuid);
    }

    // blocking
    public PlayerData loadOnline(UUID uuid) {
        try (Hold hold = tryHold()) {
            final long stamp = cache.writeStamp();
            final PlayerData data = storage.load(uuid);
            if (hold != null) {
                cache.putIfOnline(uuid, data, stamp);
            }
            return data;
        } catch (StorageException unavailable) {
            markUnavailable();
            return null; // loaded on demand later instead
        }
    }

    // blocking
    public UUID findUUID(String name) {
        final Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return online.getUniqueId();
        }
        return storage.findUUIDByName(name);
    }

    // blocing, may be null
    public String findName(UUID uuid) {
        final PlayerData data = get(uuid);
        return data == null ? null : data.getUsername();
    }

    // bloocking
    public void recordLogin(UUID uuid, String username, String ip, long lastOn) {
        try (Hold hold = hold()) {
            if (!storage.recordLogin(uuid, username, ip, lastOn)) {
                unsavedLogins.put(uuid, new Login(username, ip, lastOn));
                return;
            }
            unsavedLogins.remove(uuid);
            knownMissingUntil.remove(uuid);
            cache.update(uuid, d -> d.withLogin(username, ip, lastOn));
        }
    }

    private void retryUnsavedLogins() {
        for (Map.Entry<UUID, Login> e : unsavedLogins.entrySet()) {
            final Login login = e.getValue();
            if (!unsavedLogins.remove(e.getKey(), login)) {
                continue;
            }
            recordLogin(e.getKey(), login.username(), login.ip(), login.lastOn());
            if (unsavedLogins.containsKey(e.getKey())) {
                return; // still down
            }
        }
    }

    // blocking
    public boolean setMuted(UUID uuid, boolean muted) {
        try (Hold hold = hold()) {
            final boolean saved = storage.setMuted(uuid, muted);
            if (saved) {
                cache.update(uuid, d -> d.withMuted(muted));
            }
            return saved;
        }
    }

    // blocking
    public Boolean toggleAllowFeelings(UUID uuid) {
        try (Hold hold = hold()) {
            final Boolean allow = storage.toggleAllowFeelings(uuid);
            if (allow != null) {
                cache.update(uuid, d -> d.withAllowingFeelings(allow));
            }
            return allow;
        }
    }

    // blocking
    public Boolean toggleIgnoring(UUID owner, UUID target) {
        try (Hold hold = hold()) {
            final Boolean ignoring = storage.toggleIgnoring(owner, target);
            if (ignoring != null) {
                cache.update(owner, d -> d.withIgnoring(target, ignoring));
            }
            return ignoring;
        }
    }

    // blocking
    public void recordFeelingSent(UUID sender, String displayName) {
        try (Hold hold = hold()) {
            synchronized (globalSentLock) {
                storage.incrementGlobalSent(displayName);
                globalSent.merge(displayName, 1, Integer::sum);
            }
            sentHere.merge(displayName, 1, Integer::sum);
            if (sender != null) {
                storage.incrementSent(sender, displayName);
                cache.update(sender, d -> d.withSentIncremented(displayName));
            }
        }
    }

    // blocking
    public void loadGlobalSent() {
        synchronized (globalSentLock) {
            try {
                final Map<String, Integer> stored = storage.getGlobalSent();
                globalSent.keySet().retainAll(stored.keySet());
                globalSent.putAll(stored);
            } catch (StorageException unavailable) {
                Log.debug("Couldn't load the server-wide stats: " + unavailable.getMessage());
            }
        }
    }

    // non-blocking
    public int globalSent(String displayName) {
        return globalSent.getOrDefault(displayName, 0);
    }

    // non-blocking
    public int globalSentTotal() {
        return globalSent.values().stream().mapToInt(Integer::intValue).sum();
    }

    // non-blocking
    public Map<String, Integer> globalSentSnapshot() {
        return Map.copyOf(globalSent);
    }

    // non-blocking
    public Map<String, Integer> metricsSnapshot() {
        return isSharedDatabase() ? Map.copyOf(sentHere) : globalSentSnapshot();
    }

    // blocking
    public List<PlayerData> listAll() {
        return storage.listAll();
    }

    // blocking
    public boolean deleteIfUnchanged(PlayerData listed) {
        if (cache.isOnline(listed.getUuid())) {
            return false;
        }
        try (Hold hold = hold()) {
            final boolean deleted = storage.deleteIfUnchanged(listed.getUuid(), listed.getLastOn());
            if (deleted) {
                cache.invalidate(listed.getUuid());
            }
            return deleted;
        }
    }

    // blocking
    public int cleanupInvalid() {
        try (Hold hold = hold()) {
            return storage.cleanupInvalid();
        }
    }

    // blocking
    public void flush() {
        try (Hold hold = tryHold()) {
            if (hold == null) {
                return;
            }
            storage.flush();
            retryUnsavedLogins();
        }
        if (isSharedDatabase() && System.currentTimeMillis() >= nextTotalsRefresh) {
            nextTotalsRefresh = System.currentTimeMillis() + SHARED_TOTALS_REFRESH_MILLIS;
            loadGlobalSent();
        }
    }

    public boolean isClosed() {
        return closed;
    }

    public void close() {
        closed = true;
        boolean held = false;
        try {
            held = storageLock.readLock().tryLock(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        try {
            cache.clear();
            storage.close();
        } finally {
            if (held) {
                storageLock.readLock().unlock();
            }
        }
    }
}
