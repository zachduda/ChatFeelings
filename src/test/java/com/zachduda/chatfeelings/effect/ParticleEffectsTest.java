package com.zachduda.chatfeelings.effect;

import com.zachduda.chatfeelings.feeling.BuiltinFeelings;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParticleEffectsTest {
    private final List<String> shownToEveryone = new ArrayList<>();
    private final List<String> shownToPlayer = new ArrayList<>();
    private final World world = proxy(World.class, shownToEveryone);
    private final Player player = proxy(Player.class, shownToPlayer);
    /** Shows every later frame right away. */
    private final ParticleEffects effects = new ParticleEffects((p, frame, ticks) -> frame.run());

    private <T> T proxy(Class<T> type, List<String> shown) {
        return type.cast(Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "spawnParticle" -> shown.add(args[0].toString()) ? null : null;
                    case "getWorld" -> world;
                    case "getLocation" -> new Location(null, 0, 64, 0, 90, 0);
                    case "getEyeLocation" -> new Location(null, 0, 65.62, 0, 90, 0);
                    case "getEyeHeight" -> 1.62;
                    case "isOnline" -> true;
                    default -> throw new UnsupportedOperationException(method.getName());
                }));
    }

    @Test
    void everyBuiltinFeelingHasAnEffect() {
        for (String name : BuiltinFeelings.NAMES) {
            shownToEveryone.clear();
            effects.play(player, name, false);
            assertFalse(shownToEveryone.isEmpty(), name);
            assertEquals(List.of(), shownToPlayer, name);
        }
    }

    @Test
    void hiddenPlayersAreTheOnlyOnesToSeeTheirs() {
        for (String name : BuiltinFeelings.NAMES) {
            shownToPlayer.clear();
            effects.play(player, name, true);
            effects.playToSender(player, name, true);
            assertFalse(shownToPlayer.isEmpty(), name);
        }
        assertEquals(List.of(), shownToEveryone);
    }

    @Test
    void sendersOnlyGetOneForFeelingsThatTakeTwo() {
        effects.playToSender(player, "slap", false);
        effects.playToSender(player, null, false);
        assertEquals(List.of(), shownToEveryone);
        effects.playToSender(player, "hug", false);
        assertTrue(shownToEveryone.contains("HEART"));
    }
}
