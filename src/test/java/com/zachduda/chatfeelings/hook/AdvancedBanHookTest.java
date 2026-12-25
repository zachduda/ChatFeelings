package com.zachduda.chatfeelings.hook;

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
}
