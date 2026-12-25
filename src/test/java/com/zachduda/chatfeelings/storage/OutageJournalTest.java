package com.zachduda.chatfeelings.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutageJournalTest {
    @TempDir
    File dir;

    private final String alice = UUID.randomUUID().toString();
    private final String bob = UUID.randomUUID().toString();

    @Test
    void entriesAddUpPerPlayer() throws Exception {
        final OutageJournal journal = new OutageJournal(dir);
        journal.append(OutageJournal.LOGIN, alice, "Alice", "1.1.1.1", "20");
        journal.append(OutageJournal.LOGIN, alice, "OldName", "1.1.1.1", "10");
        journal.append(OutageJournal.MUTE, alice, "true");
        journal.append(OutageJournal.MUTE, alice, "false");
        journal.append(OutageJournal.ALLOW, alice, "false");
        journal.append(OutageJournal.IGNORE, alice, bob, "true");
        journal.append(OutageJournal.SENT, alice, "Hug");
        journal.append(OutageJournal.SENT, alice, "Hug");
        journal.append(OutageJournal.GLOBAL, "Hug");

        final OutageJournal.Changes changes = journal.read();
        assertEquals("Alice", changes.logins.get(alice).username(), "the latest login counts");
        assertEquals(Map.of(alice, false), changes.muted);
        assertEquals(Map.of(alice, false), changes.allowing);
        assertEquals(Map.of(alice, Map.of(bob, true)), changes.ignoring);
        assertEquals(Map.of(alice, Map.of("Hug", 2)), changes.sent);
        assertEquals(Map.of("Hug", 1), changes.global);
        assertEquals(9, changes.entries());
    }

    /** One bad line must not keep everything else from being copied. */
    @Test
    void entriesThatMakeNoSenseAreSkipped() throws Exception {
        final OutageJournal journal = new OutageJournal(dir);
        journal.append(OutageJournal.GLOBAL, "Hug");
        Files.write(journal.file().toPath(), (String.join("\n", "", "mute", "mute\tnobody\ttrue", "sent\t" + alice, "what\tis\tthis",
                "login\t" + alice + "\tAlice\t\tyesterday", "global\t" + "x".repeat(65), "") + "\n").getBytes(), StandardOpenOption.APPEND);
        Files.write(journal.file().toPath(), new byte[]{(byte) 0xff, (byte) 0xfe, '\n'}, StandardOpenOption.APPEND);
        journal.append(OutageJournal.GLOBAL, "Hug");

        final OutageJournal.Changes changes = journal.read();
        assertEquals(Map.of("Hug", 2), changes.global);
        assertEquals(2, changes.entries());
        assertEquals(Map.of(), changes.logins);
    }

    /** The last entry decides what's copied, so it has to be the change that was saved last. */
    @Test
    void entriesAreInTheOrderTheChangesWereSaved() throws Exception {
        final OutageJournal journal = new OutageJournal(dir);
        final JournalingStorage storage = new JournalingStorage(new YamlStorage(dir), journal, null);
        final UUID player = UUID.fromString(alice);
        storage.recordLogin(player, "Alice", null, 1L);
        final List<CompletableFuture<Void>> running = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            running.add(CompletableFuture.runAsync(() -> {
                for (int j = 0; j < 25; j++) {
                    storage.toggleAllowFeelings(player);
                    storage.toggleIgnoring(player, UUID.fromString(bob));
                }
            }, task -> new Thread(task).start()));
        }
        for (CompletableFuture<Void> r : running) {
            r.get(20, TimeUnit.SECONDS);
        }
        boolean allow = false;
        boolean ignore = true;
        int checked = 0;
        for (String line : Files.readAllLines(journal.file().toPath())) {
            if (line.startsWith(OutageJournal.ALLOW)) {
                assertTrue(line.endsWith("\t" + allow), "every other one is false");
                allow = !allow;
                checked++;
            } else if (line.startsWith(OutageJournal.IGNORE)) {
                assertTrue(line.endsWith("\t" + ignore), "every other one is true");
                ignore = !ignore;
                checked++;
            }
        }
        assertEquals(400, checked);
    }

    @Test
    void anUnmuteRightAfterAMuteIsWrittenDownLast() throws Exception {
        final CountDownLatch muted = new CountDownLatch(1);
        final AtomicBoolean first = new AtomicBoolean(true);
        final YamlStorage yaml = new YamlStorage(dir) {
            @Override
            public synchronized boolean setMuted(UUID uuid, boolean mute) {
                final boolean saved = super.setMuted(uuid, mute);
                muted.countDown();
                return saved;
            }

            @Override
            public PlayerData load(UUID uuid) { // between saving and the journal
                if (first.compareAndSet(true, false)) {
                    try {
                        Thread.sleep(300);
                    } catch (InterruptedException err) {
                        throw new IllegalStateException(err);
                    }
                }
                return super.load(uuid);
            }
        };
        final OutageJournal journal = new OutageJournal(dir);
        final JournalingStorage storage = new JournalingStorage(yaml, journal, null);
        final UUID player = UUID.fromString(alice);
        storage.recordLogin(player, "Alice", null, 1L);
        final CompletableFuture<Boolean> mute = CompletableFuture.supplyAsync(() -> storage.setMuted(player, true));
        assertTrue(muted.await(10, TimeUnit.SECONDS));
        assertTrue(storage.setMuted(player, false));
        assertTrue(mute.get(10, TimeUnit.SECONDS));
        assertEquals(Map.of(alice, false), journal.read().muted);
    }
}
