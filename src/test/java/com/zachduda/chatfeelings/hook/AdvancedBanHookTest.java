package com.zachduda.chatfeelings.hook;

import me.leoko.advancedban.utils.Punishment;
import me.leoko.advancedban.utils.PunishmentType;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdvancedBanHookTest {
    private static final UUID NOTCH = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    /** AdvancedBan stores UUIDs without dashes, or lower-case names on servers without Mojang's UUIDs. */
    @Test
    void playersAreLookedUpTheWayAdvancedBanStoresThem() {
        assertEquals("069a79f444e94726a5befca90e38aaf5", AdvancedBanHook.id(NOTCH, null));
        assertEquals("notch", AdvancedBanHook.id(NOTCH, "Notch"));
    }

    @Test
    void banLengthRunsFromStartToEndUnlessPermanent() {
        assertEquals(4_000L, AdvancedBanHook.length(ban(PunishmentType.TEMP_BAN, 1_000L, 5_000L)));
        assertEquals(PunishmentHook.PERMANENT, AdvancedBanHook.length(ban(PunishmentType.BAN, 1_000L, -1L)));
    }

    private static Punishment ban(PunishmentType type, long start, long end) {
        return new Punishment("Notch", "notch", "", "Console", type, start, end, null, 1);
    }
}
