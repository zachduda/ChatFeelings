package com.zachduda.chatfeelings.util;

import org.bukkit.entity.Player;

import java.net.InetSocketAddress;

public final class Players {
    private Players() {
    }

    /** May be null. */
    public static String ipOf(Player player) {
        final InetSocketAddress address = player.getAddress();
        return address == null || address.getAddress() == null ? null : address.getAddress().getHostAddress();
    }
}
