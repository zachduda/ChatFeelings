package com.zachduda.chatfeelings.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerDataServiceTest {
    @TempDir
    File dir;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @Test
    void cachedDataFollowsWrites() {
        final YamlStorage storage = new YamlStorage(dir);
        final PlayerDataService service = new PlayerDataService(storage);
        service.recordLogin(alice, "Alice", null, 1000L);
        assertNull(service.peek(alice), "nothing cached until loaded");
        service.markOnline(alice);
        assertNotNull(service.loadOnline(alice));

        assertTrue(service.setMuted(alice, true));
        assertTrue(service.peek(alice).isMuted());
        assertEquals(Boolean.TRUE, service.toggleIgnoring(alice, bob));
        assertTrue(service.peek(alice).isIgnoring(bob));
        assertEquals(Boolean.FALSE, service.toggleAllowFeelings(alice));
        assertFalse(service.peek(alice).isAllowingFeelings());

        service.recordFeelingSent(alice, "Hug");
        assertEquals(1, service.peek(alice).getSent("Hug"));
        assertEquals(1, service.peek(alice).getTotalSent());
        assertEquals(1, service.globalSentSnapshot().get("Hug"));

        // The cache agrees with what's on disk.
        final PlayerData stored = storage.load(alice);
        assertTrue(stored.isMuted());
        assertTrue(stored.isIgnoring(bob));
        assertFalse(stored.isAllowingFeelings());
        assertEquals(1, stored.getSent("Hug"));

        service.markOffline(alice);
        assertNull(service.peek(alice));
    }

    @Test
    void lateJoinLoadDoesNotKeepAQuitPlayerCachedAsOnline() {
        final PlayerDataService service = new PlayerDataService(new YamlStorage(dir));
        service.recordLogin(alice, "Alice", null, 1000L);
        service.markOnline(alice);
        service.markOffline(alice);   // quit before the join's background load finished
        service.loadOnline(alice);    // ...which finishes now
        assertFalse(service.isOnline(alice));
        assertNull(service.peek(alice), "nothing is left behind for a player who already left");
    }

    /** A storage that throws StorageException while down[0] is true. */
    private PlayerStorage flaky(YamlStorage real, boolean[] down) {
        return new PlayerStorage() {
            public String getName() { return "flaky"; }
            public PlayerData load(UUID uuid) {
                if (down[0]) {
                    throw new StorageException("database unreachable", null);
                }
                return real.load(uuid);
            }
            public UUID findUUIDByName(String username) { return real.findUUIDByName(username); }
            public boolean recordLogin(UUID uuid, String username, String ip, long lastOn) {
                return !down[0] && real.recordLogin(uuid, username, ip, lastOn);
            }
            public boolean setMuted(UUID uuid, boolean muted) { return real.setMuted(uuid, muted); }
            public Boolean toggleAllowFeelings(UUID uuid) { return real.toggleAllowFeelings(uuid); }
            public Boolean toggleIgnoring(UUID owner, UUID target) { return real.toggleIgnoring(owner, target); }
            public void incrementSent(UUID uuid, String feeling) { real.incrementSent(uuid, feeling); }
            public void incrementGlobalSent(String feeling) { real.incrementGlobalSent(feeling); }
            public java.util.Map<String, Integer> getGlobalSent() { return real.getGlobalSent(); }
            public java.util.List<PlayerData> loadAll() { return real.loadAll(); }
            public void delete(UUID uuid) { real.delete(uuid); }
        };
    }

    @Test
    void storageErrorsKeepTheCachedDataInsteadOfForgettingThePlayer() {
        final YamlStorage real = new YamlStorage(dir);
        real.recordLogin(alice, "Alice", null, 1000L);
        real.setMuted(alice, true);
        final boolean[] down = {false};
        final PlayerDataService service = new PlayerDataService(flaky(real, down));
        service.markOnline(alice);
        service.loadOnline(alice);

        down[0] = true;
        final PlayerData duringOutage = service.load(alice);
        assertNotNull(duringOutage, "the cached record is used while storage is down");
        assertTrue(duringOutage.isMuted(), "a muted player stays muted during an outage");
        assertNotNull(service.peek(alice), "the cache isn't cleared by a failed read");
        assertNull(service.get(bob), "an unknown player is still unknown");

        down[0] = false;
        final AtomicInteger runs = new AtomicInteger();
        service.prefetch(bob, task -> runs.incrementAndGet());
        assertEquals(0, runs.get(), "placeholders back off for a few seconds after a storage error");
        assertNotNull(service.load(alice), "direct reads work again as soon as storage is back");
    }

    /** Otherwise a new player who joins during an outage has no data (stats, ignores) until they rejoin. */
    @Test
    void aLoginThatCouldNotBeSavedIsSavedOnceStorageIsBack() {
        final YamlStorage real = new YamlStorage(dir);
        final boolean[] down = {true};
        final PlayerDataService service = new PlayerDataService(flaky(real, down));
        service.markOnline(alice);
        service.recordLogin(alice, "Alice", null, 1000L);
        service.recordLogin(bob, "Bob", null, 1000L);
        service.flush();
        assertNull(real.load(alice));

        down[0] = false;
        service.flush();
        assertEquals("Alice", real.load(alice).getUsername());
        assertEquals("Bob", real.load(bob).getUsername());

        real.delete(bob);
        service.flush();
        assertNull(real.load(bob), "each login is only saved once");
    }

    @Test
    void decisionsAreNotMadeWithoutData() {
        final boolean[] down = {true};
        final PlayerDataService service = new PlayerDataService(flaky(new YamlStorage(dir), down));
        assertThrows(StorageException.class, () -> service.load(alice), "not the same as a player who never joined");
    }

    @Test
    void failedReadIsNotRememberedAsAMissingPlayer() {
        final YamlStorage real = new YamlStorage(dir);
        final boolean[] down = {true};
        final PlayerDataService service = new PlayerDataService(flaky(real, down), 0L);
        assertNull(service.get(bob));

        down[0] = false;
        real.recordLogin(bob, "Bob", null, 1000L);
        final AtomicInteger runs = new AtomicInteger();
        service.prefetch(bob, task -> {
            runs.incrementAndGet();
            task.run();
        });
        assertEquals(1, runs.get(), "once storage is back, placeholders load the player again");
        assertNotNull(service.peek(bob));
    }

    @Test
    void purgeDeleteSkipsPlayersWhoJoinedSinceTheListWasTaken() {
        final YamlStorage storage = new YamlStorage(dir);
        final PlayerDataService service = new PlayerDataService(storage);
        storage.recordLogin(alice, "Alice", null, 1000L);
        storage.recordLogin(bob, "Bob", null, 1000L);
        final PlayerData aliceListed = storage.load(alice);
        final PlayerData bobListed = storage.load(bob);

        storage.recordLogin(alice, "Alice", null, 5000L); // Alice joins mid-purge
        assertFalse(service.deleteIfUnchanged(aliceListed));
        assertNotNull(storage.load(alice));

        service.markOnline(bob); // online players are never purged
        assertFalse(service.deleteIfUnchanged(bobListed));
        service.markOffline(bob);
        assertTrue(service.deleteIfUnchanged(bobListed));
        assertNull(storage.load(bob));
    }

    @Test
    void prefetchLoadsOnceAndRemembersMissingPlayers() {
        final PlayerDataService service = new PlayerDataService(new YamlStorage(dir));
        service.recordLogin(alice, "Alice", null, 1000L);
        final AtomicInteger runs = new AtomicInteger();

        service.prefetch(alice, task -> {
            runs.incrementAndGet();
            task.run();
        });
        assertNotNull(service.peek(alice));
        service.prefetch(alice, task -> runs.incrementAndGet()); // already cached
        assertEquals(1, runs.get());

        service.prefetch(bob, Runnable::run); // no record
        service.prefetch(bob, task -> runs.incrementAndGet()); // recently missing: not retried
        assertEquals(1, runs.get());
        assertNull(service.peek(bob));
    }

    @Test
    void getCachedOnlyReadsStorageForUncachedPlayers() {
        final AtomicInteger loads = new AtomicInteger();
        final YamlStorage storage = new YamlStorage(dir) {
            @Override
            public synchronized PlayerData load(UUID uuid) {
                loads.incrementAndGet();
                return super.load(uuid);
            }
        };
        final PlayerDataService service = new PlayerDataService(storage);
        storage.recordLogin(alice, "Alice", null, 1000L);
        storage.recordLogin(bob, "Bob", null, 1000L);
        service.markOnline(alice);
        service.loadOnline(alice);
        loads.set(0);

        assertEquals("Alice", service.getCached(alice).getUsername());
        assertEquals(0, loads.get(), "a cached player isn't re-read");
        assertEquals("Bob", service.getCached(bob).getUsername());
        assertEquals(1, loads.get(), "an uncached player is loaded");
    }

    @Test
    void playerDataCopies() {
        final PlayerData base = new PlayerData(alice, "Alice", null, 1L, true, false,
                java.util.Set.of(), java.util.Map.of("Hug", 2), 2);
        assertTrue(base.withMuted(true).isMuted());
        assertFalse(base.withAllowingFeelings(false).isAllowingFeelings());
        assertTrue(base.withIgnoring(bob, true).isIgnoring(bob));
        assertFalse(base.withIgnoring(bob, true).withIgnoring(bob, false).isIgnoring(bob));
        final PlayerData sent = base.withSentIncremented("Hug").withSentIncremented("Slap");
        assertEquals(3, sent.getSent("Hug"));
        assertEquals(1, sent.getSent("Slap"));
        assertEquals(4, sent.getTotalSent());
        assertEquals(2, base.getSent("Hug"), "copies don't change the original");
    }

    @Test
    void checksFailWhenStorageIsDownAndNothingIsCached() {
        final YamlStorage real = new YamlStorage(dir);
        real.recordLogin(alice, "Alice", null, 1000L);
        final boolean[] down = {true};
        final PlayerDataService service = new PlayerDataService(flaky(real, down), 0L);
        assertNull(service.get(alice), "plain reads still fall back to nothing");
        assertThrows(StorageException.class, () -> service.getForCheck(alice));

        down[0] = false;
        service.markOnline(alice);
        assertNotNull(service.loadOnline(alice));
        down[0] = true;
        assertNotNull(service.getForCheck(alice), "cached data is used while storage is down");
    }

    @Test
    void metricsUseStoredTotalsWithoutASharedDatabase() {
        final PlayerDataService yaml = new PlayerDataService(new YamlStorage(dir));
        yaml.recordFeelingSent(null, "Hug");
        assertEquals(1, yaml.metricsSnapshot().get("Hug"));
    }

    /** Like after a startup without MySQL. */
    private PlayerDataService onFallback() {
        return new PlayerDataService(new JournalingStorage(new YamlStorage(dir), new OutageJournal(dir), new SQLException("down")));
    }

    /** Stands in for MySQL, so these tests need no database. */
    private YamlStorage target() {
        return new YamlStorage(new File(dir, "target"));
    }

    private void copyJournal(PlayerStorage to) throws IOException {
        final OutageJournal journal = new OutageJournal(dir);
        final OutageJournal.Changes changes = journal.read();
        changes.logins.forEach((uuid, login) -> to.recordLogin(UUID.fromString(uuid), login.username(), login.ip(), login.lastOn()));
        changes.muted.forEach((uuid, muted) -> to.setMuted(UUID.fromString(uuid), muted));
        changes.sent.forEach((uuid, sent) -> sent.forEach((feeling, count) -> {
            for (int i = 0; i < count; i++) {
                to.incrementSent(UUID.fromString(uuid), feeling);
            }
        }));
        changes.global.forEach((feeling, count) -> {
            for (int i = 0; i < count; i++) {
                to.incrementGlobalSent(feeling);
            }
        });
        journal.archive();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException err) {
            throw new IllegalStateException(err);
        }
    }

    @Test
    void nothingIsLostWhenMovingWhilePlayersSendFeelings() throws Exception {
        final PlayerDataService service = onFallback();
        final YamlStorage mysql = target();
        service.recordLogin(alice, "Alice", null, 1000L);
        final int threads = 4;
        final int each = 150;
        final CountDownLatch halfway = new CountDownLatch(threads * each / 2);
        final List<CompletableFuture<Void>> players = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            players.add(CompletableFuture.runAsync(() -> {
                for (int i = 0; i < each; i++) {
                    service.recordFeelingSent(alice, "Hug");
                    halfway.countDown();
                }
            }, task -> new Thread(task).start()));
        }
        await(halfway);
        assertTrue(service.replaceFallback(mysql, () -> copyJournal(mysql)));
        for (CompletableFuture<Void> player : players) {
            player.get(20, TimeUnit.SECONDS);
        }
        assertFalse(service.isFallback());
        assertEquals(threads * each, mysql.load(alice).getSent("Hug"));
        assertEquals(Map.of("Hug", threads * each), mysql.getGlobalSent());
        assertEquals(threads * each, service.globalSent("Hug"));
        assertFalse(new OutageJournal(dir).exists());
    }

    @Test
    void onlySavesWaitForAMove() throws Exception {
        final PlayerDataService service = onFallback();
        final YamlStorage mysql = target();
        for (UUID uuid : List.of(alice, bob)) {
            service.recordLogin(uuid, "Player", null, 1000L);
        }
        service.markOnline(alice);
        final CountDownLatch copying = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);
        final CompletableFuture<Boolean> move = CompletableFuture.supplyAsync(() -> {
            try {
                return service.replaceFallback(mysql, () -> {
                    copyJournal(mysql);
                    copying.countDown();
                    await(finish);
                });
            } catch (SQLException | IOException err) {
                throw new IllegalStateException(err);
            }
        });
        await(copying);
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertNotNull(service.get(alice));
            assertNotNull(service.getForCheck(alice));
            assertNotNull(service.loadOnline(alice));
            assertNotNull(service.load(bob));
            service.flush();
        });
        assertNull(service.peek(bob), "the old data isn't cached");
        final CompletableFuture<Boolean> mute = CompletableFuture.supplyAsync(() -> service.setMuted(bob, true));
        Thread.sleep(100);
        assertFalse(mute.isDone());

        finish.countDown();
        assertTrue(move.get(10, TimeUnit.SECONDS));
        assertTrue(mute.get(10, TimeUnit.SECONDS));
        assertTrue(mysql.load(bob).isMuted());
        assertNotNull(service.peek(alice), "players who joined meanwhile are loaded");
    }

    @Test
    void whatMySQLHasReplacesTheOldDataAfterAMove() throws Exception {
        final PlayerDataService service = onFallback();
        final YamlStorage mysql = target();
        mysql.recordLogin(alice, "Alice", null, 1L);
        mysql.setMuted(alice, true);
        mysql.recordLogin(bob, "Bob", null, 1L);
        mysql.incrementGlobalSent("Slap");
        service.recordLogin(alice, "Alice", null, 1000L);
        service.recordFeelingSent(null, "Hug");
        service.markOnline(alice);
        service.loadOnline(alice);
        service.prefetch(bob, Runnable::run); // now known to be missing
        assertFalse(service.getForCheck(alice).isMuted());

        assertTrue(service.replaceFallback(mysql, () -> { }));
        assertTrue(service.peek(alice).isMuted());
        assertTrue(service.getForCheck(alice).isMuted());
        assertEquals(Map.of("Slap", 1), service.globalSentSnapshot());
        service.prefetch(bob, Runnable::run);
        assertNotNull(service.peek(bob));
        assertFalse(service.replaceFallback(target(), () -> { }), "only the fallback is replaced");
    }

    @Test
    void aMoveThatFailsChangesNothing() throws Exception {
        final PlayerDataService service = onFallback();
        final YamlStorage mysql = target();
        service.recordLogin(alice, "Alice", null, 1000L);
        assertThrows(SQLException.class, () -> service.replaceFallback(mysql, () -> {
            throw new SQLException("lost the connection");
        }));
        assertTrue(service.isFallback());
        assertTrue(service.setMuted(alice, true));

        assertTrue(service.replaceFallback(mysql, () -> copyJournal(mysql)));
        assertTrue(mysql.load(alice).isMuted());
    }

    @Test
    void shuttingDownWaitsForAMoveAndCallsOffALaterOne() throws Exception {
        final AtomicInteger closed = new AtomicInteger();
        final YamlStorage mysql = new YamlStorage(new File(dir, "target")) {
            @Override
            public void close() {
                closed.incrementAndGet();
                super.close();
            }
        };
        final PlayerDataService service = onFallback();
        final CountDownLatch copying = new CountDownLatch(1);
        final CompletableFuture<Void> shutdown = CompletableFuture.runAsync(() -> {
            await(copying);
            service.close();
        });
        assertTrue(service.replaceFallback(mysql, () -> {
            copying.countDown();
            final long until = System.currentTimeMillis() + 200L;
            while (!service.isClosed() || System.currentTimeMillis() < until) {
                Thread.onSpinWait();
            }
            assertFalse(shutdown.isDone());
            assertEquals(0, closed.get());
        }));
        shutdown.get(10, TimeUnit.SECONDS);
        assertTrue(closed.get() > 0);

        final PlayerDataService stopped = onFallback();
        stopped.close();
        assertFalse(stopped.replaceFallback(target(), () -> {
            throw new SQLException("shouldn't be copied");
        }));
    }

    @Test
    void aLoadThatRacesAMuteDoesNotStayUnmuted() {
        final YamlStorage real = new YamlStorage(dir);
        final PlayerDataService[] service = new PlayerDataService[1];
        final boolean[] muteDuringLoad = new boolean[1];
        service[0] = new PlayerDataService(new YamlStorage(dir) {
            @Override
            public synchronized PlayerData load(UUID uuid) {
                final PlayerData data = super.load(uuid);
                if (muteDuringLoad[0]) {
                    muteDuringLoad[0] = false;
                    service[0].setMuted(uuid, true);
                }
                return data;
            }
        });
        real.recordLogin(alice, "Alice", null, 1000L);
        service[0].markOnline(alice);
        muteDuringLoad[0] = true;
        assertFalse(service[0].loadOnline(alice).isMuted(), "read before the mute");
        service[0].prefetch(alice, Runnable::run);
        assertTrue(service[0].peek(alice).isMuted(), "placeholders reload a stale entry");
        assertTrue(service[0].getForCheck(alice).isMuted());
    }
}
