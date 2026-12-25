package com.zachduda.chatfeelings.command;

import com.zachduda.chatfeelings.util.Log;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.hover.content.Text;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Chat lines that do something when clicked. The console just gets the text. */
final class ClickableText {
    private ClickableText() {
    }

    /** Clicking puts {@code command} in the player's chat box. */
    static void suggest(CommandSender to, String line, String hover, String command) {
        send(to, line, hover, ClickEvent.Action.SUGGEST_COMMAND, command);
    }

    /** Clicking runs {@code command}. */
    static void run(CommandSender to, String line, String command) {
        send(to, line, "", ClickEvent.Action.RUN_COMMAND, command);
    }

    /** Clicking copies {@code text}. */
    static void copy(CommandSender to, String line, String text) {
        send(to, line, "", ClickEvent.Action.COPY_TO_CLIPBOARD, text);
    }

    @SuppressWarnings("deprecation") // the replacement for fromLegacyText isn't on every supported version
    private static void send(CommandSender to, String line, String hover, ClickEvent.Action action, String value) {
        if (to instanceof Player player) {
            try {
                final TextComponent text = new TextComponent(TextComponent.fromLegacyText(line));
                text.setClickEvent(new ClickEvent(action, value));
                if (!hover.isBlank()) {
                    text.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new Text(TextComponent.fromLegacyText(hover))));
                }
                player.spigot().sendMessage(text);
                return;
            } catch (RuntimeException | LinkageError unsupported) {
                Log.debug("Couldn't send clickable text: " + unsupported);
            }
        }
        to.sendMessage(line);
    }
}
