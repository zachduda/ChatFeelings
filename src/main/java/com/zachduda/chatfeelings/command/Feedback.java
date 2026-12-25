package com.zachduda.chatfeelings.command;

import com.zachduda.chatfeelings.config.Messages;
import com.zachduda.chatfeelings.config.Settings;
import com.zachduda.chatfeelings.platform.Scheduler;
import com.zachduda.chatfeelings.util.Log;
import com.zachduda.chatfeelings.util.Text;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.function.Supplier;

/** Sends coloured messages and the little UI sounds that go with command replies. Messages left blank aren't sent. */
public final class Feedback {
    private final Supplier<Settings> settings;
    private final Supplier<Messages> messages;
    private final Scheduler scheduler;

    public Feedback(Supplier<Settings> settings, Supplier<Messages> messages, Scheduler scheduler) {
        this.settings = settings;
        this.messages = messages;
        this.scheduler = scheduler;
    }

    public Messages messages() {
        return messages.get();
    }

    /** Sends a message as-is (after colouring), even a blank one. Safe from any thread. */
    public void send(CommandSender to, String message) {
        to.sendMessage(Text.color(message));
    }

    /** Sends a message after the configured prefix. */
    public void prefixed(CommandSender to, String message) {
        if (!isBlank(message)) {
            to.sendMessage(prefix(message));
        }
    }

    private String prefix(String message) {
        return Text.color(messages.get().get("Prefix")) + Text.color(message);
    }

    /** Sends a messages.yml entry after the prefix. See {@link Messages#get} for the placeholders. */
    public void message(CommandSender to, String key, String... placeholders) {
        prefixed(to, messages.get().get(key, placeholders));
    }

    /** Sends a messages.yml entry without the prefix. */
    public void line(CommandSender to, String key, String... placeholders) {
        final String message = messages.get().get(key, placeholders);
        if (!isBlank(message)) {
            send(to, message);
        }
    }

    /** {@link #line}, and clicking it runs {@code command}. */
    public void lineRunning(CommandSender to, String command, String key, String... placeholders) {
        final String message = messages.get().get(key, placeholders);
        if (!isBlank(message)) {
            ClickableText.run(to, Text.color(message), command);
        }
    }

    /** {@link #message}, and clicking it copies {@code text}. */
    public void messageCopying(CommandSender to, String text, String key, String... placeholders) {
        final String message = messages.get().get(key, placeholders);
        if (!isBlank(message)) {
            ClickableText.copy(to, prefix(message), text);
        }
    }

    /** {@link #send}, and clicking it puts {@code command} in the player's chat box. */
    public void sendSuggesting(CommandSender to, String message, String hover, String command) {
        ClickableText.suggest(to, Text.color(message), Text.color(hover), command);
    }

    public static boolean isBlank(String message) {
        return Text.strip(message).isBlank();
    }

    public void noPermission(CommandSender to) {
        message(to, "No-Permission");
        bass(to);
    }

    public void pop(CommandSender to) {
        play(to, Sound.ENTITY_CHICKEN_EGG, 2.0F, 2.0F);
    }

    public void bass(CommandSender to) {
        play(to, Sound.BLOCK_NOTE_BLOCK_BASS, 2.0F, 1.3F);
    }

    public void levelUp(CommandSender to) {
        play(to, Sound.ENTITY_PLAYER_LEVELUP, 2.0F, 2.0F);
    }

    private void play(CommandSender to, Sound sound, float volume, float pitch) {
        if (!settings.get().sounds() || !(to instanceof Player player)) {
            return;
        }
        scheduler.entity(player, () -> {
            try {
                player.playSound(player.getLocation(), sound, SoundCategory.PLAYERS, volume, pitch);
            } catch (RuntimeException err) {
                Log.debug("Couldn't play a sound to " + player.getName() + ": " + err);
            }
        });
    }
}
