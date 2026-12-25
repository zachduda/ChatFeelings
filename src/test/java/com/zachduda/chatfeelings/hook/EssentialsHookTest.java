package com.zachduda.chatfeelings.hook;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EssentialsHookTest {
    /** Essentials only clears an expired mute once the player does something, so the time has to be checked too. */
    @Test
    void temporaryMutesEndOnTime() {
        final long now = System.currentTimeMillis();
        assertTrue(EssentialsHook.hasExpired(now - 1000));
        assertFalse(EssentialsHook.hasExpired(now + 60_000));
        assertFalse(EssentialsHook.hasExpired(0), "0 is a permanent mute");
    }
}
