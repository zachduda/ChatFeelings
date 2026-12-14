package com.zachduda.chatfeelings.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

class FeelingReceiveEventTest {
    /** Listeners of either name are registered on, and called from, the same handler list. */
    @Test
    @SuppressWarnings("deprecation")
    void oldEventNameSharesTheNewHandlerList() {
        final FeelingRecieveEvent event = new FeelingRecieveEvent(null, null, "Hug");
        assertInstanceOf(FeelingReceiveEvent.class, event);
        assertSame(FeelingReceiveEvent.getHandlerList(), event.getHandlers());
    }
}
