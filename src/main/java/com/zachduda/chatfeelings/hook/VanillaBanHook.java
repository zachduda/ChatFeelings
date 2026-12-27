package com.zachduda.chatfeelings.hook;

import org.bukkit.BanEntry;
import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.profile.PlayerProfile;

import java.util.Date;
import java.util.UUID;

/** The server's own ban list. Only used for data cleanup; vanilla has no mutes. */
final class VanillaBanHook extends HookSupport {
    @Override
    public String name() {
        return "Vanilla";
    }

    @Override
    public String mutedMessageKey() {
        return null;
    }

    @Override
    public boolean isMuted(UUID uuid, String ip) {
        return false;
    }

    @Override
    public boolean isBanned(UUID uuid, String ip) {
        return safely("ban", () -> Bukkit.getOfflinePlayer(uuid).isBanned());
    }

    @Override
    public long banLength(UUID uuid) {
        return safelyLength(() -> {
            final OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
            final BanEntry<?> ban = player.isBanned() ? entry(player) : null;
            if (ban == null) {
                return 0;
            }
            final Date end = ban.getExpiration();
            return end == null ? PERMANENT : end.getTime() - ban.getCreated().getTime();
        });
    }

    @SuppressWarnings("deprecation") // bans are only listed by name on older servers
    private static BanEntry<?> entry(OfflinePlayer player) {
        try {
            final BanList<PlayerProfile> bans = Bukkit.getBanList(BanList.Type.PROFILE);
            return bans.getBanEntry(Bukkit.createPlayerProfile(player.getUniqueId()));
        } catch (LinkageError olderServer) {
            final String name = player.getName();
            return name == null ? null : Bukkit.getBanList(BanList.Type.NAME).getBanEntry(name);
        }
    }
}
