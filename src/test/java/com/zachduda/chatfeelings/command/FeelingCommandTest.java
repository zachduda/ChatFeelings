package com.zachduda.chatfeelings.command;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class FeelingCommandTest {
    @Test
    void doubleSpacesDoNotBecomeArguments() {
        // How Spigot splits "/cf  ignore   Bob".
        assertArrayEquals(new String[]{"ignore", "Bob"}, FeelingCommand.words(new String[]{"", "ignore", "", "", "Bob"}));
        assertArrayEquals(new String[0], FeelingCommand.words(new String[]{"", ""}));
    }
}
