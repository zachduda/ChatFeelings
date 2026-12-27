package com.zachduda.chatfeelings.hook;

import me.leoko.advancedban.manager.PunishmentManager;
import me.leoko.advancedban.manager.UUIDManager;
import me.leoko.advancedban.utils.Punishment;
import org.bukkit.Bukkit;

import java.util.Locale;
import java.util.UUID;

/** Only loaded when AdvancedBan is installed. */
final class AdvancedBanHook extends HookSupport {
    @Override
    public String name() {
        return "AdvancedBan";
    }

    @Override
    public String mutedMessageKey() {
        return "Player-Muted-Via-AdvancedBan";
    }

    @Override
    public boolean isMuted(UUID uuid, String ip) {
        return safely("mute", () -> PunishmentManager.get().isMuted(currentId(uuid)));
    }

    @Override
    public boolean isBanned(UUID uuid, String ip) {
        return safely("ban", () -> PunishmentManager.get().isBanned(currentId(uuid)));
    }

    @Override
    public long banLength(UUID uuid) {
        return safelyLength(() -> {
            final Punishment ban = PunishmentManager.get().getBan(currentId(uuid));
            return ban == null ? 0 : length(ban);
        });
    }

    static long length(Punishment ban) {
        return ban.getType().isTemp() ? ban.getEnd() - ban.getStart() : PERMANENT;
    }

    private static String currentId(UUID uuid) {
        final boolean byName = UUIDManager.get().getMode() == UUIDManager.FetcherMode.DISABLED;
        return id(uuid, byName ? Bukkit.getOfflinePlayer(uuid).getName() : null);
    }

    /** AdvancedBan stores UUIDs without dashes, or lower-case names when its UUID fetcher is turned off. */
    static String id(UUID uuid, String name) {
        return name != null ? name.toLowerCase(Locale.ROOT) : uuid.toString().replace("-", "");
    }
}
