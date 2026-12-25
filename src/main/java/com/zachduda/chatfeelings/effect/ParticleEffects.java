package com.zachduda.chatfeelings.effect;

import com.zachduda.chatfeelings.platform.Scheduler;
import com.zachduda.chatfeelings.util.Log;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;

/**
 * Shows the particle effects named in {@link ParticlePresets} around a player.
 * <p>
 * Particles are looked up by name, trying the current name first and the pre-1.20.5 name second, so the
 * same jar works across server versions. Must be called on the player's own thread (see {@link Scheduler}).
 */
public final class ParticleEffects {
    private static final Particle HEART = find("HEART");
    private static final Particle CRIT = find("CRIT");
    private static final Particle ENCHANTED_HIT = find("ENCHANTED_HIT", "CRIT_MAGIC");
    private static final Particle DAMAGE_INDICATOR = find("DAMAGE_INDICATOR");
    private static final Particle HAPPY_VILLAGER = find("HAPPY_VILLAGER", "VILLAGER_HAPPY");
    private static final Particle ANGRY_VILLAGER = find("ANGRY_VILLAGER", "VILLAGER_ANGRY");
    private static final Particle SWEEP_ATTACK = find("SWEEP_ATTACK");
    private static final Particle LAVA = find("LAVA");
    private static final Particle END_ROD = find("END_ROD");
    private static final Particle SPLASH = find("SPLASH", "WATER_SPLASH");
    private static final Particle CLOUD = find("CLOUD");
    private static final Particle SMOKE = find("SMOKE", "SMOKE_NORMAL");
    private static final Particle LARGE_SMOKE = find("LARGE_SMOKE", "SMOKE_LARGE");
    private static final Particle WITCH = find("WITCH", "SPELL_WITCH");
    private static final Particle DRIPPING_WATER = find("DRIPPING_WATER", "DRIP_WATER");
    private static final Particle FALLING_WATER = find("FALLING_WATER", "WATER_DROP");
    private static final Particle EXPLOSION = find("EXPLOSION", "EXPLOSION_LARGE");
    private static final Particle GLOW_SQUID_INK = find("GLOW_SQUID_INK");
    private static final Particle BLOCK = find("BLOCK", "BLOCK_CRACK");

    /** Runs a task on a player's thread some ticks from now, like {@link Scheduler#entityLater}. */
    @FunctionalInterface
    public interface Later {
        void run(Player player, Runnable task, long ticks);
    }

    private final Later later;
    private final Map<String, Boolean> failedPresets = new ConcurrentHashMap<>();

    public ParticleEffects(Later later) {
        this.later = later;
    }

    /**
     * Shows a preset around the target of a feeling.
     *
     * @param onlyThem true to show it to nobody else, since it would give away where an invisible player is
     */
    public void play(Player target, String preset, boolean onlyThem) {
        if (preset != null && !preset.equals(ParticlePresets.NONE)) {
            final Show show = new Show(target, preset, onlyThem);
            show.guarded(show::play);
        }
    }

    /** Shows a small effect around the sender too, for feelings that take two. */
    public void playToSender(Player sender, String preset, boolean onlyThem) {
        if (preset != null) {
            final Show show = new Show(sender, preset, onlyThem);
            show.guarded(show::playToSender);
        }
    }

    /** One preset being shown around one player. */
    private final class Show {
        private final Player player;
        private final String preset;
        private final boolean onlyThem;

        Show(Player player, String preset, boolean onlyThem) {
            this.player = player;
            this.preset = preset;
            this.onlyThem = onlyThem;
        }

        void play() {
            switch (preset) {
                case "hug" -> at(HEART, 1, 9, 1.0, 0.5, 1.0);
                case "snuggle" -> animate(10, 2, i -> one(HEART, around(0.8, 0.2 + 0.2 * i, i / 5.0)));
                case "kiss" -> animate(3, 4, i -> one(HEART, cheek().add(0, 0.12 * i, 0)));
                case "pat" -> animate(4, 6, i -> {
                    if (i < 3) {
                        spawn(HAPPY_VILLAGER, aboveHead(), 4, 0.2, 0.05, 0.2, 0);
                    } else {
                        one(HEART, aboveHead());
                    }
                });
                case "boop" -> boop();
                case "slap" -> {
                    one(SWEEP_ATTACK, head());
                    spawn(CRIT, head(), 8, 0.3, 0.2, 0.3, 0.3);
                    pieces(Material.HAY_BLOCK, head(), 14, 0.25, 0.2, 0.25, 0.1); // spaghetti
                }
                case "punch" -> animate(9, 2, i -> flash(SWEEP_ATTACK));
                case "shake" -> animate(5, 2, i -> flash(i % 2 == 0 ? ANGRY_VILLAGER : SWEEP_ATTACK));
                case "wave" -> animate(5, 2, i -> flash(i % 2 == 0 ? HAPPY_VILLAGER : SWEEP_ATTACK));
                case "poke" -> at(HAPPY_VILLAGER, 1, 15, 0.4, 0.4, 0.4);
                case "highfive" -> at(ENCHANTED_HIT, 1, 30, 0.4, 0.4, 0.4);
                case "facepalm" -> spawn(CLOUD, above(1), 3, 0.4, 0.4, 0.4, 0.0001);
                case "yell" -> at(EXPLOSION, 1, 1, 0.2, 0.5, 0.2);
                case "bite" -> at(CRIT, 1, 30, 0.4, 0.4, 0.4);
                case "stab" -> {
                    spawn(DAMAGE_INDICATOR, above(1.2), 3, 0.2, 0.2, 0.2, 0.1);
                    pieces(Material.RED_CONCRETE, above(1.1), 12, 0.15, 0.2, 0.15, 0);
                }
                case "murder" -> {
                    after(5, () -> at(LAVA, 1, 5, 0.0, 0.6, 0.0));
                    pieces(Material.RED_CONCRETE, above(0.8), 30, 0.2, 0.3, 0.2, 0);
                }
                case "boi" -> at(END_ROD, 1, 40, 0, 0, 0);
                case "dab" -> at(END_ROD, 1, 20, 0.4, 0.4, 0.4);
                case "cry" -> at(SPLASH, 1.5, 100, 0.4, 0.4, 0.4);
                case "lick" -> {
                    at(DRIPPING_WATER, 2, 10, 0.2, 0.5, 0.2);
                    at(FALLING_WATER, 1, 24, 1.0, 0.5, 1.0);
                }
                case "scorn" -> {
                    spawn(LARGE_SMOKE, head(), 6, 0.25, 0.15, 0.25, 0.01);
                    spawn(ANGRY_VILLAGER, aboveHead(), 2, 0.3, 0.1, 0.3, 0);
                }
                case "stalk" -> animate(12, 3, i -> spawn(SMOKE, around(1.6, 0.1, i / 12.0), 3, 0.08, 0.02, 0.08, 0));
                case "sus" -> animate(12, 2, i -> one(WITCH, around(0.5, player.getEyeHeight() + 0.1, i / 8.0)));
                case "welcomeback" -> {
                    if (GLOW_SQUID_INK != null) {
                        spawn(GLOW_SQUID_INK, above(1.3), 20, 2.0, 1.0, 2.0, 0.001);
                    } else {
                        at(END_ROD, 1, 40, 0, 0, 0);
                    }
                }
                default -> Log.debug("Unknown particle preset: " + preset);
            }
        }

        void playToSender() {
            switch (preset) {
                case "hug", "snuggle" -> at(HEART, 1.2, 3, 0.5, 0.4, 0.5);
                case "highfive" -> at(ENCHANTED_HIT, 1.2, 12, 0.4, 0.4, 0.4);
                default -> {
                }
            }
        }

        /** Sparks flying out from the tip of their nose. */
        private void boop() {
            final Location nose = head().add(player.getEyeLocation().getDirection().multiply(0.45));
            final Vector right = right();
            for (int i = 0; i < 8; i++) {
                final double angle = Math.PI * i / 4;
                spawn(END_ROD, nose, 0, right.getX() * Math.cos(angle), Math.sin(angle), right.getZ() * Math.cos(angle), 0.05);
            }
        }

        /** Runs {@code frame} now and then every {@code interval} ticks, {@code frames} times in total. */
        private void animate(int frames, long interval, IntConsumer frame) {
            frame.accept(0);
            for (int i = 1; i < frames; i++) {
                final int step = i;
                after(interval * i, () -> frame.accept(step));
            }
        }

        private void after(long ticks, Runnable frame) {
            later.run(player, () -> {
                if (player.isOnline()) {
                    guarded(frame);
                }
            }, ticks);
        }

        /** Errors are logged once per preset rather than disabling particles. */
        void guarded(Runnable frame) {
            try {
                frame.run();
            } catch (RuntimeException err) {
                if (failedPresets.putIfAbsent(preset, Boolean.TRUE) == null) {
                    Log.warn("Couldn't show the '" + preset + "' particles; they'll be skipped.", err);
                }
            }
        }

        private Location above(double height) {
            return player.getLocation().add(0, height, 0);
        }

        private Location head() {
            return player.getEyeLocation();
        }

        private Location aboveHead() {
            return head().add(0, 0.5, 0);
        }

        private Location cheek() {
            return head().add(right().multiply(0.35)).subtract(0, 0.1, 0);
        }

        /** Points to the player's right, level with the ground. */
        private Vector right() {
            final double yaw = Math.toRadians(player.getLocation().getYaw());
            return new Vector(-Math.cos(yaw), 0, -Math.sin(yaw));
        }

        /** A spot on a circle around the player, {@code turns} of the way along it. */
        private Location around(double radius, double height, double turns) {
            final double angle = 2 * Math.PI * turns;
            return player.getLocation().add(radius * Math.cos(angle), height, radius * Math.sin(angle));
        }

        private void one(Particle particle, Location loc) {
            spawn(particle, loc, 1, 0, 0, 0, 0);
        }

        private void flash(Particle particle) {
            at(particle, 1, 1, 0.5, 1.0, 0.5);
        }

        /** Speed 1 is what Bukkit's shorter spawnParticle overloads use. */
        private void at(Particle particle, double height, int count, double dx, double dy, double dz) {
            spawn(particle, above(height), count, dx, dy, dz, 1.0);
        }

        private void pieces(Material block, Location loc, int count, double dx, double dy, double dz, double speed) {
            spawn(BLOCK, loc, count, dx, dy, dz, speed, block.createBlockData());
        }

        private void spawn(Particle particle, Location loc, int count, double dx, double dy, double dz, double speed) {
            spawn(particle, loc, count, dx, dy, dz, speed, null);
        }

        private <T> void spawn(Particle particle, Location loc, int count, double dx, double dy, double dz, double speed, T data) {
            if (particle == null) {
                return; // doesn't exist on this server version
            }
            if (onlyThem) {
                player.spawnParticle(particle, loc, count, dx, dy, dz, speed, data);
            } else {
                player.getWorld().spawnParticle(particle, loc, count, dx, dy, dz, speed, data);
            }
        }
    }

    /** Reads a Particle constant by name, so a renamed or missing constant can't stop the class from loading. */
    private static Particle find(String... names) {
        for (String name : names) {
            try {
                final Object value = Particle.class.getField(name).get(null);
                if (value instanceof Particle particle) {
                    return particle;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // try the next name
            }
        }
        return null;
    }
}
