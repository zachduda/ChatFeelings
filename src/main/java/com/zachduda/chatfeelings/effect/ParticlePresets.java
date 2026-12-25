package com.zachduda.chatfeelings.effect;

import com.zachduda.chatfeelings.feeling.BuiltinFeelings;

import java.util.Locale;

/**
 * Names of the particle effects a feeling can use. Every built-in feeling has its own, so a custom feeling can say
 * {@code Particle: kiss} to borrow /kiss's hearts. Kept free of Bukkit classes so feeling files can be validated
 * without touching the server.
 */
public final class ParticlePresets {
    public static final String NONE = "none";

    private ParticlePresets() {
    }

    /**
     * @return the preset name, {@link #NONE} for no particles (also for a missing value), or null if the value
     * isn't recognized.
     */
    public static String normalize(String configured) {
        if (configured == null) {
            return NONE;
        }
        final String value = configured.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.equals(NONE) || value.equals("off")) {
            return NONE;
        }
        return BuiltinFeelings.isBuiltin(value) ? value : null;
    }

    public static boolean isValid(String configured) {
        return normalize(configured) != null;
    }
}
