package com.zachduda.chatfeelings.api;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * The v4 name, misspelled. Still fired, so v4 listeners keep working; listen to {@link FeelingReceiveEvent} instead.
 */
@Deprecated(since = "5.0.0")
public class FeelingRecieveEvent extends FeelingReceiveEvent {
    public FeelingRecieveEvent(Player target, CommandSender sender, String feeling) {
        super(target, sender, feeling);
    }
}
