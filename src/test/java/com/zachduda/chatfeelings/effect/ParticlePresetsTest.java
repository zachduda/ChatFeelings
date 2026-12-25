package com.zachduda.chatfeelings.effect;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ParticlePresetsTest {
    @Test
    void acceptsBuiltinFeelingNames() {
        assertEquals("hug", ParticlePresets.normalize("HUG"));
        assertEquals("kiss", ParticlePresets.normalize(" Kiss "));
    }

    @Test
    void noneAndMissing() {
        assertEquals(ParticlePresets.NONE, ParticlePresets.normalize(null));
        assertEquals(ParticlePresets.NONE, ParticlePresets.normalize("None"));
        assertEquals(ParticlePresets.NONE, ParticlePresets.normalize("off"));
        assertNull(ParticlePresets.normalize("sparkles"));
    }
}
