package com.zachduda.chatfeelings.feeling;

import com.zachduda.chatfeelings.api.FeelingGlobalNotifyEvent;
import com.zachduda.chatfeelings.api.FeelingReceiveEvent;
import com.zachduda.chatfeelings.api.FeelingRecieveEvent;
import com.zachduda.chatfeelings.api.FeelingSendEvent;
import com.zachduda.chatfeelings.command.Feedback;
import com.zachduda.chatfeelings.command.Permissions;
import com.zachduda.chatfeelings.config.Settings;
import com.zachduda.chatfeelings.effect.ParticleEffects;
import com.zachduda.chatfeelings.hook.NicknameResolver;
import com.zachduda.chatfeelings.hook.PunishmentHook;
import com.zachduda.chatfeelings.hook.Punishments;
import com.zachduda.chatfeelings.hook.VanishCheck;
import com.zachduda.chatfeelings.platform.Scheduler;
import com.zachduda.chatfeelings.storage.PlayerData;
import com.zachduda.chatfeelings.storage.PlayerDataService;
import com.zachduda.chatfeelings.storage.StorageException;
import com.zachduda.chatfeelings.util.Cooldowns;
import com.zachduda.chatfeelings.util.Log;
import com.zachduda.chatfeelings.util.Players;
import com.zachduda.chatfeelings.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

public final class FeelingService {
    private final Supplier<Settings> settings;
    private final Scheduler scheduler;
    private final FeelingRegistry registry;
    private final PlayerDataService data;
    private final Punishments punishments;
    private final VanishCheck vanish;
    private final NicknameResolver names;
    private final Permissions permissions;
    private final Cooldowns cooldowns;
    private final Feedback feedback;
    private final ParticleEffects particles;

    public FeelingService(Supplier<Settings> settings, Scheduler scheduler,
                          FeelingRegistry registry, PlayerDataService data, Punishments punishments,
                          VanishCheck vanish, NicknameResolver names, Permissions permissions, Cooldowns cooldowns,
                          Feedback feedback, ParticleEffects particles) {
        this.settings = settings;
        this.scheduler = scheduler;
        this.registry = registry;
        this.data = data;
        this.punishments = punishments;
        this.vanish = vanish;
        this.names = names;
        this.permissions = permissions;
        this.cooldowns = cooldowns;
        this.feedback = feedback;
        this.particles = particles;
    }

    private final class Attempt {
        final CommandSender sender;
        final Player senderPlayer;
        final String senderIp;
        final Feeling feeling;
        final String typedTarget;
        final boolean holdsCooldown;
        final long reservedAt;
        final long cooldownMillis;
        /** Set on the sender's thread just before delivery, since a nickname placeholder may read the sender. */
        volatile String senderName;

        Attempt(CommandSender sender, Feeling feeling, String typedTarget, boolean holdsCooldown,
                long reservedAt, long cooldownMillis) {
            this.sender = sender;
            this.senderPlayer = sender instanceof Player p ? p : null;
            this.senderIp = senderPlayer != null ? Players.ipOf(senderPlayer) : null;
            this.feeling = feeling;
            this.typedTarget = typedTarget;
            this.holdsCooldown = holdsCooldown;
            this.reservedAt = reservedAt;
            this.cooldownMillis = cooldownMillis;
        }

        void fail(String messageKey, String... placeholders) {
            releaseCooldown();
            feedback.message(sender, messageKey, placeholders);
            feedback.bass(sender);
        }

        void targetGone() {
            fail("Player-Offline", "%player%", typedTarget);
        }

        void releaseCooldown() {
            if (holdsCooldown) {
                cooldowns.cancelFeeling(senderPlayer.getUniqueId(), reservedAt, cooldownMillis);
            }
        }
    }

    public void send(CommandSender sender, String commandName, String[] args) {
        final Settings s = settings.get();
        final Feeling feeling = registry.get(commandName);
        if (feeling == null) {
            feedback.message(sender, "Emote-Disabled");
            feedback.bass(sender);
            return;
        }

        final Player senderPlayer = sender instanceof Player p ? p : null;
        if (senderPlayer != null && s.useFeelingPermissions() && !permissions.canUse(sender, feeling)) {
            feedback.noPermission(sender);
            return;
        }

        if (!feeling.enabled()) {
            feedback.message(sender, "Emote-Disabled");
            feedback.bass(sender);
            return;
        }

        final long now = System.currentTimeMillis();
        final long cooldownMillis = s.feelingCooldownSeconds() * 1000L;
        final boolean holdsCooldown = senderPlayer != null && s.feelingCooldownEnabled() && cooldownMillis > 0
                && !permissions.has(sender, "chatfeelings.bypasscooldowns", true);
        if (holdsCooldown) {
            final long remaining = cooldowns.reserveFeeling(senderPlayer.getUniqueId(), now, cooldownMillis);
            if (remaining > 0) {
                feedback.message(sender, "Cooldown-Active", "%time%", ((remaining + 999) / 1000) + "s");
                feedback.bass(sender);
                return;
            }
        }

        final Attempt attempt = new Attempt(sender, feeling, args.length > 0 ? args[0] : "", holdsCooldown, now, cooldownMillis);
        if (args.length == 0) {
            attempt.fail("No-Player");
            return;
        }
        if (senderPlayer != null && !s.canSendIn(senderPlayer.getWorld().getName())) {
            attempt.fail("Sending-World-Disabled");
            return;
        }
        if (args[0].equalsIgnoreCase("console")) {
            attempt.fail("Console-Not-Player");
            return;
        }
        final Player target = findTarget(sender, args[0]);
        if (target == null) {
            attempt.targetGone();
            return;
        }
        if (s.preventSelfFeelings() && target.equals(sender)) {
            attempt.fail("Sender-Is-Target", "%command%", selfVerb(feeling.name()));
            return;
        }

        final Location senderLocation = senderPlayer != null && s.radiusEnabled() ? senderPlayer.getLocation() : null;
        scheduler.entity(target, () -> checkTarget(attempt, target, senderLocation), attempt::targetGone);
    }

    /** The player with that name, or else the closest match among the other players the sender can see. */
    private static Player findTarget(CommandSender sender, String typed) {
        final Player exact = Bukkit.getPlayerExact(typed);
        if (exact != null) {
            return exact;
        }
        final String start = typed.toLowerCase(Locale.ROOT);
        Player closest = null;
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getName().toLowerCase(Locale.ROOT).startsWith(start) && !online.equals(sender)
                    && (closest == null || online.getName().length() < closest.getName().length())
                    && VanishCheck.visibleTo(sender, online)) {
                closest = online;
            }
        }
        return closest != null ? closest : Bukkit.getPlayer(typed);
    }

    private void checkTarget(Attempt a, Player target, Location senderLocation) {
        final Settings s = settings.get();
        if (!target.isOnline() || vanish.isVanished(target)) {
            a.targetGone();
            return;
        }
        if (!s.canReceiveIn(target.getWorld().getName())) {
            a.fail("Receiving-World-Disabled");
            return;
        }
        if (senderLocation != null && (!target.getWorld().equals(senderLocation.getWorld())
                || senderLocation.distance(target.getLocation()) > s.radius())) {
            Log.debug(a.sender.getName() + " was outside the radius of " + s.radius() + " blocks.");
            a.fail("Outside-Of-Radius", "%player%", target.getName(), "%command%", a.feeling.name());
            return;
        }
        scheduler.async(() -> checkPlayerData(a, target));
    }

    private void checkPlayerData(Attempt a, Player target) {
        if (a.senderPlayer != null) {
            final UUID sender = a.senderPlayer.getUniqueId();
            final PunishmentHook mutedBy = punishments.findMute(sender, a.senderIp);
            if (mutedBy != null) {
                Log.debug(a.sender.getName() + " tried to use /" + a.feeling.name() + ", but is muted by " + mutedBy.name() + ".");
                a.fail("Is-Muted");
                return;
            }
        }

        final PlayerData own;
        final PlayerData targetData;
        try {
            own = a.senderPlayer != null ? data.getForCheck(a.senderPlayer.getUniqueId()) : null;
            targetData = data.getForCheck(target.getUniqueId());
        } catch (StorageException unavailable) {
            // Unknown mute or ignore state: refuse rather than let a muted or ignored player through.
            Log.debug("Couldn't check player data for " + a.sender.getName() + "'s /" + a.feeling.name() + ": " + unavailable.getMessage());
            a.fail("Storage-Unavailable");
            return;
        }
        if (own != null && own.isMuted()) {
            Log.debug(a.sender.getName() + " tried to use /" + a.feeling.name() + ", but was muted (via CF).");
            a.fail("Is-Muted");
            return;
        }
        if (targetData != null) {
            if (a.senderPlayer != null && targetData.isIgnoring(a.senderPlayer.getUniqueId())) {
                Log.debug("Not sending feeling to " + target.getName() + " because they are ignoring " + a.sender.getName());
                a.fail("Target-Is-Ignoring", "%player%", target.getName());
                return;
            }
            if (!targetData.isAllowingFeelings()) {
                Log.debug("Blocking feeling because " + target.getName() + " is blocking ALL.");
                a.fail("Target-Is-Ignoring-All");
                return;
            }
        }

        final List<Player> recipients = settings.get().globalFeelings()
                ? globalRecipients(a, target, targetData) : List.of();
        scheduler.forSender(a.sender, () -> fireSendEvent(a, target, recipients));
    }

    private List<Player> globalRecipients(Attempt a, Player target, PlayerData targetData) {
        final List<Player> recipients = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            final PlayerData onlineData = online.getUniqueId().equals(target.getUniqueId())
                    ? targetData : data.getCached(online.getUniqueId());
            final boolean isSender = online.equals(a.senderPlayer);
            if (onlineData != null && !onlineData.isAllowingFeelings() && !isSender) {
                Log.debug(online.getName() + " is blocking all feelings. Skipping Global Msg!");
                continue;
            }
            if (a.senderPlayer != null && onlineData != null && onlineData.isIgnoring(a.senderPlayer.getUniqueId())) {
                Log.debug(online.getName() + " is blocking feelings from " + a.sender.getName() + ". Skipping global msg!");
                continue;
            }
            recipients.add(online);
        }
        return recipients;
    }

    private void fireSendEvent(Attempt a, Player target, List<Player> recipients) {
        if (a.senderPlayer != null && !a.senderPlayer.isOnline()) {
            // Folia drops this task for a player who left; Spigot/Paper still run it, so match that here.
            Log.debug(a.sender.getName() + " left before their /" + a.feeling.name() + " was sent.");
            a.releaseCooldown();
            return;
        }
        final FeelingSendEvent event = new FeelingSendEvent(a.sender, target, a.feeling.displayName());
        call(event);
        if (event.isCancelled()) {
            Log.debug("A plugin cancelled " + a.sender.getName() + "'s /" + a.feeling.name() + " via FeelingSendEvent.");
            a.releaseCooldown();
            return;
        }
        a.senderName = names.displayName(a.sender);
        scheduler.entity(target, () -> deliver(a, target, recipients), a::targetGone);
    }

    @SuppressWarnings("deprecation")
    private void deliver(Attempt a, Player target, List<Player> recipients) {
        if (!target.isOnline()) {
            a.targetGone();
            return;
        }
        final Feeling f = a.feeling;

        // The old subclass reaches listeners of both names, so plugins built against v4 keep working.
        final FeelingReceiveEvent received = new FeelingRecieveEvent(target, a.sender, f.displayName());
        call(received);
        if (received.isCancelled()) {
            Log.debug("A plugin cancelled " + a.sender.getName() + "'s /" + f.name() + " via FeelingReceiveEvent.");
            a.releaseCooldown();
            return;
        }

        final Settings s = settings.get();
        final String senderName = a.senderName != null ? a.senderName : names.displayName(a.sender);
        final String targetName = names.displayName(target); // on the target's own thread
        if (!s.globalFeelings()) {
            tell(target, f.targetMessage().replace("%player%", senderName));
            tell(a.sender, f.senderMessage().replace("%player%", targetName));
        } else if (!Feedback.isBlank(f.globalMessage())) {
            tellEveryone(a, target, recipients, s,
                    Text.color(f.globalMessage().replace("%sender%", senderName).replace("%target%", targetName)));
        }

        if (s.violentCommandHarm() && f.violent()) {
            harm(target);
        }
        if (s.particles()) {
            particles.play(target, f.particle(), vanish.isConcealed(target));
            if (a.senderPlayer != null && !a.senderPlayer.equals(target)) {
                scheduler.entity(a.senderPlayer, () ->
                        particles.playToSender(a.senderPlayer, f.particle(), vanish.isConcealed(a.senderPlayer)));
            }
        }
        if (s.sounds()) {
            playSounds(a.senderPlayer, a.feeling, target, s);
        }
        if (a.senderPlayer != null) {
            final UUID sender = a.senderPlayer.getUniqueId();
            scheduler.async(() -> data.recordFeelingSent(sender, f.displayName()));
        }
    }

    /** A message left blank in the feeling's file isn't sent. */
    private void tell(CommandSender to, String message) {
        if (!Feedback.isBlank(message)) {
            feedback.send(to, message);
        }
    }

    private void tellEveryone(Attempt a, Player target, List<Player> recipients, Settings s, String message) {
        for (Player recipient : recipients) {
            if (a.senderPlayer == null) {
                recipient.sendMessage(message);
                continue;
            }
            scheduler.entity(recipient, () -> {
                final FeelingGlobalNotifyEvent notify =
                        new FeelingGlobalNotifyEvent(recipient, a.sender, target, a.feeling.displayName());
                call(notify);
                if (!notify.isCancelled()) {
                    recipient.sendMessage(message);
                }
            });
        }
        if (s.globalBroadcastToConsole()) {
            Bukkit.getConsoleSender().sendMessage(message);
        }
    }

    /** Hurts the target a tiny bit. On their last half heart they only flash red, so it never kills. */
    private static void harm(Player target) {
        if (target.isSleeping() || target.isDead()) {
            return;
        }
        try {
            if (target.getHealth() > 1) {
                target.damage(0.01D);
            } else {
                target.playHurtAnimation(0);
            }
        } catch (RuntimeException err) {
            Log.debug("Unable to damage player " + target.getName() + ": " + err);
        }
    }

    private void playSounds(Player sender, Feeling feeling, Player target, Settings s) {
        final Player alsoTo = target.equals(sender) ? null : sender; // once is enough for a feeling to yourself
        final FeelingSound first = feeling.sound1();
        if (first.isPlayable()) {
            play(target, first.sound(), first.volume(), first.pitch());
            playToSender(alsoTo, first);
        }
        final FeelingSound second = feeling.sound2();
        if (second.isPlayable()) {
            final boolean musicDisc = second.name().toUpperCase(Locale.ROOT).contains("DISC");
            if (musicDisc && s.multiVersionSupport()) {
                // Plays a substitute instead of a disc, which would otherwise need stopping on older clients.
                play(target, Sound.AMBIENT_CAVE, 2.0F, 0.5F);
            } else {
                play(target, second.sound(), second.volume(), second.pitch());
                if (!musicDisc) {
                    playToSender(alsoTo, second);
                }
            }
        }
    }

    private void playToSender(Player sender, FeelingSound sound) {
        if (sender != null) {
            scheduler.entity(sender, () -> play(sender, sound.sound(), sound.volume(), sound.pitch()));
        }
    }

    /** Must run on {@code player}'s thread. */
    private static void play(Player player, Sound sound, float volume, float pitch) {
        try {
            player.playSound(player.getLocation(), sound, SoundCategory.PLAYERS, volume, pitch);
        } catch (RuntimeException err) {
            Log.debug("Couldn't play a feeling sound to " + player.getName() + ": " + err);
        }
    }

    private static void call(Event event) {
        try {
            Bukkit.getPluginManager().callEvent(event);
        } catch (RuntimeException err) {
            Log.warn("Error while calling " + event.getEventName(), err);
        }
    }

    private static String selfVerb(String feeling) {
        return switch (feeling) {
            case "welcomeback" -> "welcome-back";
            case "yell" -> "yell at";
            case "cry" -> "cry on";
            case "wave" -> "wave at";
            case "dab" -> "dab on";
            case "facepalm" -> "facepalm at";
            case "boi" -> "inhale at";
            case "sus" -> "be suspicious of";
            default -> feeling;
        };
    }
}
