package com.zachduda.chatfeelings.hook;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class PunishmentsTest {
    private static final long CLEANUP = TimeUnit.DAYS.toMillis(185);

    private static PunishmentHook banned(long length) {
        return new HookSupport() {
            public String name() { return "test"; }
            public String mutedMessageKey() { return null; }
            public boolean isMuted(UUID uuid, String ip) { return false; }
            public boolean isBanned(UUID uuid, String ip) { return true; }
            public long banLength(UUID uuid) { return length; }
        };
    }

    private static PunishmentHook longBan(int days, Long... lengths) {
        final List<PunishmentHook> hooks = Arrays.stream(lengths).map(PunishmentsTest::banned).toList();
        return new Punishments(hooks, null, false, false).findLongBan(UUID.randomUUID(), days);
    }

    @Test
    void onlyPermanentAndLongTempBansCount() {
        assertNotNull(longBan(185, PunishmentHook.PERMANENT));
        assertNotNull(longBan(185, CLEANUP + 1));
        assertNull(longBan(185, CLEANUP), "not longer than the cleanup days");
        assertNull(longBan(185, 0L), "not banned, or the length is unknown");
        assertNotNull(longBan(185, 1000L, PunishmentHook.PERMANENT), "any source with a long enough ban");
    }

    @Test
    void unusableCleanupDaysLeaveOnlyPermanentBans() {
        for (int days : new int[]{0, -1}) {
            assertNull(longBan(days, 0L));
            assertNull(longBan(days, CLEANUP));
            assertNotNull(longBan(days, PunishmentHook.PERMANENT));
        }
    }
}
