package com.zachduda.chatfeelings.hook;

import com.earth2me.essentials.Essentials;
import com.earth2me.essentials.User;
import org.bukkit.plugin.Plugin;

import java.util.UUID;

/** Only loaded when Essentials is installed. */
final class EssentialsHook extends HookSupport {
    private final Essentials essentials;

    EssentialsHook(Plugin plugin) {
        this.essentials = (Essentials) plugin;
    }

    @Override
    public String name() {
        return "Essentials";
    }

    @Override
    public String mutedMessageKey() {
        return "Player-Muted-Via-Essentials";
    }

    @Override
    public boolean isMuted(UUID uuid, String ip) {
        return safely("mute", () -> {
            final User user = essentials.getUser(uuid);
            return user != null && user.isMuted() && !hasExpired(user.getMuteTimeout());
        });
    }

    /** Essentials only clears an expired mute once the player is active again. A permanent mute has no timeout. */
    static boolean hasExpired(long muteTimeout) {
        return muteTimeout > 0 && muteTimeout < System.currentTimeMillis();
    }

    @Override
    public boolean isBanned(UUID uuid, String ip) {
        return safely("ban", () -> {
            final User user = essentials.getUser(uuid);
            return user != null && user.getBase() != null && user.getBase().isBanned();
        });
    }

    @Override
    public long banLength(UUID uuid) {
        return 0; // Essentials bans go in the server's ban list, which VanillaBanHook reads
    }

    /** Reads the user's own vanish flag: getVanishedPlayers() would copy the whole vanished list on every call. */
    boolean isVanished(UUID uuid) {
        return safely("vanish", () -> {
            final User user = essentials.getUser(uuid);
            return user != null && user.isVanished();
        });
    }
}
