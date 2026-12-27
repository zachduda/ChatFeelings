package com.zachduda.chatfeelings.hook;

import litebans.api.Database;
import litebans.api.Entry;

import java.util.UUID;

/** Only loaded when LiteBans is installed. Its checks query a database, so call them asynchronously. */
final class LiteBansHook extends HookSupport {
    @Override
    public String name() {
        return "LiteBans";
    }

    @Override
    public String mutedMessageKey() {
        return "Player-Muted-Via-LiteBans";
    }

    @Override
    public boolean isMuted(UUID uuid, String ip) {
        return safely("mute", () -> Database.get().isPlayerMuted(uuid, ip));
    }

    @Override
    public boolean isBanned(UUID uuid, String ip) {
        return safely("ban", () -> Database.get().isPlayerBanned(uuid, ip));
    }

    @Override
    public long banLength(UUID uuid) {
        return safelyLength(() -> {
            final Entry ban = Database.get().getBan(uuid, null, null); // global scope
            if (ban == null) {
                return 0;
            }
            return ban.isPermanent() ? PERMANENT : ban.getDuration();
        });
    }
}
