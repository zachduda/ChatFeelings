package com.zachduda.chatfeelings.feeling;

import org.bukkit.configuration.ConfigurationSection;

import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Gives existing files of built-in feelings the current defaults. Only values that still are what 5.0.0 and earlier
 * wrote get replaced, so anything an admin customized stays as it is.
 */
final class FeelingUpgrades {
    static final int VERSION = 2;

    /** The old defaults of a feeling whose sounds or particles have changed since. Sound2 was always "None". */
    private record Old(String sound, double volume, double pitch, String particle) {
    }

    private static final Map<String, Old> OLD = Map.ofEntries(
            Map.entry("slap", new Old("ENTITY.BLAZE.HURT", 2.0, 0.7, "punch")),
            Map.entry("highfive", new Old("ENTITY.VILLAGER.YES", 2.0, 1.0, "highfive")),
            Map.entry("facepalm", new Old("ENTITY.VILLAGER.NO", 2.0, 1.0, "facepalm")),
            Map.entry("bite", new Old("ENTITY.ZOMBIE.ATTACK_WOODEN_DOOR", 2.0, 2.0, "bite")),
            Map.entry("snuggle", new Old("ENTITY.CAT.PURR", 2.0, 1.0, "hug")),
            Map.entry("stab", new Old("ENTITY.GENERIC.HURT", 2.0, 0.7, "murder")),
            Map.entry("kiss", new Old("ENTITY.ARROW.HIT_PLAYER", 2.0, 1.0, "hug")),
            Map.entry("murder", new Old("ENTITY.BLAZE.DEATH", 1.0, 0.7, "murder")),
            Map.entry("boi", new Old("ENTITY.CHICKEN.EGG", 2.0, 0.1, "boi")),
            Map.entry("dab", new Old("ENTITY.CHICKEN.EGG", 2.0, 0.1, "dab")),
            Map.entry("scorn", new Old("ENTITY.ENDERMAN.STARE", 2.0, 0.8, "None")),
            Map.entry("pat", new Old("ENTITY.WOLF.PANT", 2.0, 0.8, "hug")),
            Map.entry("stalk", new Old("AMBIENT.CAVE", 2.0, 2.0, "None")),
            Map.entry("sus", new Old(null, 0, 0, "None")), // its sounds haven't changed
            Map.entry("boop", new Old("ENTITY.CHICKEN.EGG", 2.0, 2.0, "dab")));

    private static final Map<String, String> OLD_GLOBAL_MESSAGES = Map.of(
            "bite", "&#FF8C6B&l%sender% &r&7sank their teeth into &4&l%target%&r&7's skin",
            "snuggle", "&#c3ff9b&l%sender% &r&7snuggles &2&l%target% &r&7them with hugs. &#FF8C6BAwww &4❤",
            "wave", "&#c3ff9b&l%sender% &r&7waves adieu to &2&l%target%.");

    private FeelingUpgrades() {
    }

    /**
     * @param availableSound swaps a default sound for its fallback on servers that don't have it
     * @return true if the file needs saving
     */
    static boolean apply(ConfigurationSection file, BuiltinFeelings.Defaults now, UnaryOperator<String> availableSound) {
        if (file.getInt("Version") >= VERSION) {
            return false;
        }
        final Old old = OLD.get(now.name());
        if (old != null) {
            if (old.sound() != null && isSound(file, "Sounds.Sound1", old)
                    && SoundResolver.isSilent(file.getString("Sounds.Sound2.Name"))) {
                setSound(file, "Sounds.Sound1", availableSound.apply(now.sound1()), now.volume1(), now.pitch1());
                setSound(file, "Sounds.Sound2", availableSound.apply(now.sound2()), now.volume2(), now.pitch2());
            }
            if (old.particle().equalsIgnoreCase(file.getString("Particle"))) {
                file.set("Particle", now.particle());
            }
        }
        final String global = OLD_GLOBAL_MESSAGES.get(now.name());
        if (global != null && global.equals(file.getString("Msgs.Global"))) {
            file.set("Msgs.Global", now.global());
        }
        file.set("Version", VERSION);
        return true;
    }

    private static boolean isSound(ConfigurationSection file, String path, Old old) {
        final String name = file.getString(path + ".Name");
        return name != null && SoundResolver.normalize(name).equals(SoundResolver.normalize(old.sound()))
                && file.getDouble(path + ".Volume") == old.volume() && file.getDouble(path + ".Pitch") == old.pitch();
    }

    private static void setSound(ConfigurationSection file, String path, String name, double volume, double pitch) {
        file.set(path + ".Name", name);
        file.set(path + ".Volume", volume);
        file.set(path + ".Pitch", pitch);
    }
}
