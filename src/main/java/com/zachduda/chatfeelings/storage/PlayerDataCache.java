package com.zachduda.chatfeelings.storage;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;

/**
 * Caching Logic to avoid constantly writing updates to disk or waiting on disk for said updates.
 */
public final class PlayerDataCache {
    private static final long OFFLINE_EXPIRY_MILLIS = 5 * 60_000L;
    /** Max entries until cleanup */
    private static final int SWEEP_THRESHOLD = 512;
    private static final long OUTDATED = 0L;

    private record Entry(PlayerData data, long loadedAt, boolean online) {
    }

    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private final AtomicLong writes = new AtomicLong();
    private volatile long maxAgeMillis;

    public PlayerDataCache(long maxAgeMillis) {
        this.maxAgeMillis = maxAgeMillis;
    }

    // Call from the join event (or for players already online on startup).
    void markOnline(UUID uuid) {
        online.add(uuid);
    }

    // Call from the quit event: the player stops being online and their entry is dropped.
    void markOffline(UUID uuid) {
        online.remove(uuid);
        entries.remove(uuid);
    }

    boolean isOnline(UUID uuid) {
        return online.contains(uuid);
    }

    Set<UUID> online() {
        return Set.copyOf(online);
    }

    void storageChanged(long newMaxAgeMillis) {
        maxAgeMillis = newMaxAgeMillis;
        entries.replaceAll((uuid, e) -> new Entry(e.data(), OUTDATED, e.online()));
    }

    // non-blocking, null if nothing
    public PlayerData peek(UUID uuid) {
        final Entry e = entries.get(uuid);
        if (e == null) {
            return null;
        }
        if (!e.online() && System.currentTimeMillis() - e.loadedAt() > OFFLINE_EXPIRY_MILLIS) {
            entries.remove(uuid, e);
            return null;
        }
        return e.data();
    }

    boolean needsRefresh(UUID uuid) {
        final Entry e = entries.get(uuid);
        if (e == null || e.loadedAt() == OUTDATED) {
            return true;
        }
        final long age = System.currentTimeMillis() - e.loadedAt();
        return (maxAgeMillis > 0 && age > maxAgeMillis) || (!e.online() && age > OFFLINE_EXPIRY_MILLIS);
    }

    /** Take this before reading storage, then pass it to put. */
    long writeStamp() {
        return writes.get();
    }

    /** A read that overlapped a write may be stale, so it's marked to be loaded again. */
    private long loadedAt(long stamp, long now) {
        return writes.get() == stamp ? now : OUTDATED;
    }

    void put(UUID uuid, PlayerData data, long stamp) {
        final long now = System.currentTimeMillis();
        // The online check happens inside compute(), so it's ordered against markOffline's remove().
        entries.compute(uuid, (k, old) ->
                data == null ? null : new Entry(data, loadedAt(stamp, now), online.contains(k)));
        sweep(now);
    }

    void putIfOnline(UUID uuid, PlayerData data, long stamp) {
        final long now = System.currentTimeMillis();
        entries.compute(uuid, (k, old) -> !online.contains(k) ? old
                : (data == null ? null : new Entry(data, loadedAt(stamp, now), true)));
    }

    private void sweep(long now) {
        if (entries.size() > SWEEP_THRESHOLD) {
            entries.values().removeIf(e -> !e.online() && now - e.loadedAt() > OFFLINE_EXPIRY_MILLIS);
        }
    }

    void update(UUID uuid, UnaryOperator<PlayerData> change) {
        writes.incrementAndGet();
        entries.computeIfPresent(uuid, (k, e) -> new Entry(change.apply(e.data()), e.loadedAt(), e.online()));
    }

    public void invalidate(UUID uuid) {
        writes.incrementAndGet();
        entries.remove(uuid);
    }

    public void clear() {
        entries.clear();
        online.clear();
    }
}
