package com.zachduda.chatfeelings.command;

import com.zachduda.chatfeelings.Main;
import com.zachduda.chatfeelings.config.Messages;
import com.zachduda.chatfeelings.config.Settings;
import com.zachduda.chatfeelings.feeling.Feeling;
import com.zachduda.chatfeelings.hook.PunishmentHook;
import com.zachduda.chatfeelings.platform.ServerPlatform;
import com.zachduda.chatfeelings.storage.PlayerData;
import com.zachduda.chatfeelings.storage.StorageException;
import com.zachduda.chatfeelings.util.Log;
import com.zachduda.chatfeelings.util.McVersion;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.util.StringUtil;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/** /chatfeelings (and /cf): help, stats, mute, ignore, reload and friends. */
public final class ChatFeelingsCommand implements TabExecutor {
    private static final long RELOAD_COOLDOWN_SECONDS = 10;
    /** /cf mutelist checks every player against punishment plugins or a database, so it's rate limited. */
    private static final long MUTE_LIST_COOLDOWN_SECONDS = 60;
    /** Reload problems shown in chat. The console always gets all of them. */
    private static final int MAX_PROBLEMS_SHOWN = 6;

    private final Main plugin;
    private final Feedback feedback;
    private final Permissions permissions;
    private final AtomicLong lastReload = new AtomicLong();
    private final AtomicLong lastMuteList = new AtomicLong();

    public ChatFeelingsCommand(Main plugin, Feedback feedback, Permissions permissions) {
        this.plugin = plugin;
        this.feedback = feedback;
        this.permissions = permissions;
    }

    private Messages msg() {
        return feedback.messages();
    }

    private Settings settings() {
        return plugin.getSettings();
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, String @NotNull [] args) {
        args = FeelingCommand.words(args);
        if (args.length == 0) {
            header(sender);
            feedback.lineRunning(sender, "/" + plugin.mainCommand() + " help", "Command-Hint", "%command%", plugin.mainCommand());
            feedback.send(sender, "");
            feedback.pop(sender);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "help" -> help(sender);
            case "version" -> version(sender);
            case "stats" -> stats(sender, args);
            case "reload" -> reload(sender);
            case "uuid" -> uuid(sender, args);
            case "mutelist" -> muteList(sender);
            case "mute" -> mute(sender, args, true);
            case "unmute" -> mute(sender, args, false);
            case "ignore" -> ignore(sender, args, false);
            case "unignore" -> ignore(sender, args, true);
            case "debug-generate-file" -> debugGenerateFile(sender);
            default -> {
                header(sender);
                feedback.line(sender, "Unknown-Command");
                feedback.send(sender, "");
                feedback.bass(sender);
            }
        }
        return true;
    }

    private void header(CommandSender sender) {
        feedback.send(sender, "");
        feedback.line(sender, "Prefix-Header");
    }

    private boolean denied(CommandSender sender, String node, boolean adminNode) {
        if (permissions.has(sender, node, adminNode)) {
            return false;
        }
        feedback.noPermission(sender);
        return true;
    }

    private void refuse(CommandSender sender, String key, String... placeholders) {
        feedback.message(sender, key, placeholders);
        feedback.bass(sender);
    }

    /** Runs {@code task} in the background, telling the sender if player data can't be reached. */
    private void background(CommandSender sender, Runnable onUnavailable, Runnable task) {
        plugin.getScheduler().async(() -> {
            try {
                task.run();
            } catch (StorageException unavailable) {
                Log.debug("Player data was unavailable for a command from " + sender.getName() + ": " + unavailable.getMessage());
                onUnavailable.run();
                refuse(sender, "Storage-Error");
            }
        });
    }

    private void background(CommandSender sender, Runnable task) {
        background(sender, () -> { }, task);
    }

    private void help(CommandSender sender) {
        header(sender);
        helpLine(sender, "help", "Help");
        if (permissions.has(sender, "chatfeelings.ignore")) {
            helpLine(sender, "ignore (player)", "Ignore");
            helpLine(sender, "ignore all", "Ignore-All");
        }
        if (permissions.has(sender, "chatfeelings.stats")) {
            helpLine(sender, "stats", "Stats");
        }
        if (permissions.has(sender, "chatfeelings.stats.others", true)) {
            helpLine(sender, "stats (player)", "Stats-Others");
        }
        if (permissions.has(sender, "chatfeelings.mute", true)) {
            helpLine(sender, "mute (player)", "Mute");
            helpLine(sender, "unmute (player)", "Unmute");
            helpLine(sender, "mutelist", "Mute-List");
        }
        if (permissions.has(sender, "chatfeelings.admin", true)) {
            helpLine(sender, "uuid (player)", "UUID");
            helpLine(sender, "version", "Plugin-Version");
            helpLine(sender, "reload", "Plugin-Reload");
        }
        feedback.sendSuggesting(sender, "&8&l> &#fcdcab&l/feelings &7" + msg().get("Command-Help.Descriptions.Feelings"), "", "/feelings");
        feedback.send(sender, "");
        feedback.pop(sender);
    }

    private void helpLine(CommandSender sender, String usage, String description) {
        final String command = "/" + plugin.mainCommand() + " " + usage;
        feedback.sendSuggesting(sender, "&8&l> &#f4fcab" + command + " &7" + msg().get("Command-Help.Descriptions." + description),
                "", command.replace("(player)", ""));
    }

    private void version(CommandSender sender) {
        header(sender);
        feedback.line(sender, "Version-Info", "%version%", plugin.getPluginVersion());
        if (permissions.has(sender, "chatfeelings.admin", true)) {
            feedback.line(sender, "Version-Details", "%platform%", ServerPlatform.name(plugin.getScheduler()),
                    "%minecraft%", McVersion.current().toShortString(), "%storage%", plugin.getPlayerData().storage().getName());
        }
        feedback.send(sender, "");
        feedback.pop(sender);
    }

    private void stats(CommandSender sender, String[] args) {
        if (denied(sender, "chatfeelings.stats", false)) {
            return;
        }
        if (args.length == 1) {
            if (!(sender instanceof Player player)) {
                feedback.message(sender, "No-Player");
                return;
            }
            final UUID own = player.getUniqueId();
            background(sender, () -> showStats(sender, own, true));
            return;
        }
        if (denied(sender, "chatfeelings.stats.others", true)) {
            return;
        }
        if (args[1].equalsIgnoreCase("console")) {
            refuse(sender, "Console-Not-Player");
            return;
        }
        final String lookup = args[1];
        background(sender, () -> {
            final UUID uuid = plugin.getPlayerData().findUUID(lookup);
            if (uuid == null) {
                refuse(sender, "Player-Never-Joined", "%player%", lookup);
                return;
            }
            showStats(sender, uuid, false);
        });
    }

    /** Runs in the background: may read storage. */
    private void showStats(CommandSender sender, UUID uuid, boolean own) {
        final PlayerData data = plugin.getPlayerData().getForCheck(uuid);
        if (data == null) {
            refuse(sender, "Folder-Not-Found");
            return;
        }
        final String name = data.getUsername();
        feedback.line(sender, own ? "Stats-Header-Own" : "Stats-Header-Other", "%player%", name);

        final int total = data.getTotalSent();
        if (total == 0) {
            feedback.line(sender, own ? "Stats-None-Own" : "Stats-None-Other", "%player%", name);
            feedback.pop(sender);
            return;
        }
        int listed = 0;
        for (Feeling f : plugin.getFeelings().all()) {
            final int sent = data.getSent(f.displayName());
            if (sent > 0) {
                listed += sent;
                statsLine(sender, f.statsLabel(), sent);
            }
        }
        if (total > listed) { // sent with custom feelings that have been removed since
            statsLine(sender, msg().get("Stats-Other-Feelings"), total - listed);
        }
        feedback.line(sender, own ? "Stats-Total-Own" : "Stats-Total-Other", "%player%", name, "%total%", Integer.toString(total));
        feedback.pop(sender);
    }

    private void statsLine(CommandSender sender, String label, int sent) {
        feedback.line(sender, "Stats-Line", "%feeling%", label, "%sent%", Integer.toString(sent));
    }

    private void reload(CommandSender sender) {
        if (denied(sender, "chatfeelings.admin", true)) {
            return;
        }
        final long now = System.currentTimeMillis();
        final long secondsLeft = (lastReload.get() / 1000 + RELOAD_COOLDOWN_SECONDS) - now / 1000;
        if (secondsLeft > 0) {
            refuse(sender, "Reload-Wait", "%time%", secondsLeft + "s");
            return;
        }
        lastReload.set(now);
        header(sender);

        // Reloading reads and writes several files, so keep it off the server threads.
        plugin.getScheduler().async(() -> {
            try {
                plugin.reloadAll(result -> showReload(sender, result, System.currentTimeMillis() - now));
            } catch (RuntimeException err) {
                Log.warn("Error occurred when trying to reload ChatFeelings", err);
                lastReload.set(0);
                feedback.line(sender, "Reload-Error");
                feedback.bass(sender);
            }
        });
    }

    private void showReload(CommandSender sender, Main.ReloadResult result, long took) {
        if (result.storageTypeChanged()) {
            feedback.line(sender, "Reload-Storage-Changed");
        }
        if (result.mysqlConnected()) {
            feedback.line(sender, "Reload-MySQL-Connected");
        }
        final String time = took >= 1000 ? (took / 1000.0) + "s" : took + "ms";
        if (sender instanceof Player) {
            Log.info("Configuration & Files reloaded by " + sender.getName() + " in " + time);
        }
        final List<String> problems = result.problems();
        if (problems.isEmpty()) {
            feedback.line(sender, "Reload", "%time%", time);
            feedback.send(sender, "");
            feedback.levelUp(sender);
            return;
        }
        lastReload.set(0); // so they can try again right after fixing it
        feedback.line(sender, "Reload-Problems", "%time%", time);
        problems.stream().limit(MAX_PROBLEMS_SHOWN)
                .forEach(problem -> feedback.line(sender, "Reload-Problem-Line", "%problem%", problem));
        if (problems.size() > MAX_PROBLEMS_SHOWN) {
            feedback.line(sender, "Reload-Problems-More", "%count%", Integer.toString(problems.size() - MAX_PROBLEMS_SHOWN));
        }
        feedback.line(sender, "Reload-Problems-Hint");
        feedback.send(sender, "");
        feedback.bass(sender);
    }

    private void uuid(CommandSender sender, String[] args) {
        if (denied(sender, "chatfeelings.admin", true)) {
            return;
        }
        if (args.length == 1) {
            refuse(sender, "No-Player");
            return;
        }
        if (args[1].equalsIgnoreCase("console")) {
            refuse(sender, "Console-Not-Player");
            return;
        }
        final String lookup = args[1];
        background(sender, () -> {
            final UUID uuid = plugin.getPlayerData().findUUID(lookup);
            if (uuid == null) {
                refuse(sender, "Player-Never-Joined", "%player%", lookup);
                return;
            }
            final String name = plugin.getPlayerData().findName(uuid);
            feedback.messageCopying(sender, uuid.toString(), "Player-UUID",
                    "%player%", name != null ? name : lookup, "%uuid%", uuid.toString());
            feedback.pop(sender);
        });
    }

    private void muteList(CommandSender sender) {
        if (denied(sender, "chatfeelings.mute", true)) {
            return;
        }
        final long now = System.currentTimeMillis();
        final long secondsLeft = (lastMuteList.get() / 1000 + MUTE_LIST_COOLDOWN_SECONDS) - now / 1000;
        if (secondsLeft > 0) {
            refuse(sender, "Mute-List-Wait", "%time%", secondsLeft + "s");
            return;
        }
        if (plugin.getPunishments().hasLiteBans() || plugin.getPunishments().hasAdvancedBan()
                || plugin.getPlayerData().isSharedDatabase()) {
            lastMuteList.set(now);
        }

        background(sender, () -> lastMuteList.set(0), () -> {
            final List<PlayerData> all = new ArrayList<>(plugin.getPlayerData().listAll());
            if (all.isEmpty()) {
                refuse(sender, "Folder-Not-Found");
                return;
            }
            all.sort(Comparator.comparing(PlayerData::getUsername, String.CASE_INSENSITIVE_ORDER));
            feedback.send(sender, "");
            feedback.line(sender, "Mute-List-Header");
            int totalMuted = 0;
            for (PlayerData data : all) {
                final PunishmentHook mutedBy = plugin.getPunishments().findMute(data.getUuid(), data.getIp());
                if (!data.isMuted() && mutedBy == null) {
                    continue;
                }
                totalMuted++;
                String line = msg().get("Mute-List-Player", "%player%", data.getUsername());
                if (mutedBy != null) {
                    line += " &#FF8C6B(" + mutedBy.name() + (data.isMuted() ? " & CF)" : ")");
                }
                feedback.send(sender, line);
            }
            feedback.line(sender, switch (totalMuted) {
                case 0 -> "Mute-List-Total-Zero";
                case 1 -> "Mute-List-Total-One";
                default -> "Mute-List-Total-Many";
            }, "%total%", Integer.toString(totalMuted));
            feedback.send(sender, "");
            feedback.pop(sender);
        });
    }

    private void mute(CommandSender sender, String[] args, boolean muting) {
        if (!permissions.has(sender, "chatfeelings.mute", true)) {
            feedback.noPermission(sender);
            if (settings().extraHelp()) {
                feedback.message(sender, "No-Perm-Mute-Suggestion");
            }
            return;
        }
        if (args.length == 1) {
            refuse(sender, muting ? "No-Player-Mute" : "No-Player-Unmute");
            return;
        }
        if (args[1].equalsIgnoreCase("console")) {
            refuse(sender, "Console-Not-Player");
            return;
        }
        if (muting && args[1].equalsIgnoreCase(sender.getName())) {
            refuse(sender, "Cant-Mute-Self");
            return;
        }

        final String lookup = args[1];
        background(sender, () -> {
            final UUID uuid = plugin.getPlayerData().findUUID(lookup);
            final PlayerData data = uuid == null ? null : plugin.getPlayerData().load(uuid);
            if (data == null) {
                refuse(sender, "Player-Never-Joined", "%player%", lookup);
                return;
            }
            final String name = data.getUsername();
            if (data.isMuted() != muting) {
                if (!plugin.getPlayerData().setMuted(uuid, muting)) {
                    refuse(sender, "Player-Never-Joined", "%player%", lookup);
                    return;
                }
                feedback.message(sender, muting ? "Player-Has-Been-Muted" : "Player-Has-Been-Unmuted", "%player%", name);
                feedback.pop(sender);
                final PunishmentHook alsoMutedBy = plugin.getPunishments().findMute(uuid, data.getIp());
                if (alsoMutedBy != null) {
                    if (muting) {
                        feedback.message(sender, "Extra-Mute-Present", "%player%", name);
                    } else if (alsoMutedBy.mutedMessageKey() != null) {
                        feedback.message(sender, alsoMutedBy.mutedMessageKey(), "%player%", name, "%player", name);
                    }
                }
                return;
            }

            if (muting) {
                refuse(sender, "Player-Already-Muted", "%player%", name);
                if (settings().extraHelp()) {
                    feedback.message(sender, "Already-Mute-Unmute-Suggestion");
                }
                return;
            }
            final PunishmentHook mutedBy = plugin.getPunishments().findMute(uuid, data.getIp());
            // Older messages.yml defaults used "%player" without the closing %, so handle both.
            refuse(sender, mutedBy != null && mutedBy.mutedMessageKey() != null ? mutedBy.mutedMessageKey() : "Player-Already-Unmuted",
                    "%player%", name, "%player", name);
        });
    }

    /** @param unignoring true for /cf unignore, which never starts ignoring anyone. /cf ignore toggles. */
    private void ignore(CommandSender sender, String[] args, boolean unignoring) {
        if (denied(sender, "chatfeelings.ignore", false)) {
            return;
        }
        if (!(sender instanceof Player player)) {
            feedback.message(sender, "Ignore-Players-Only");
            return;
        }
        final Settings s = settings();
        final UUID self = player.getUniqueId();
        final boolean skipsCooldowns = permissions.has(sender, "chatfeelings.bypasscooldowns", true);

        if (args.length == 1) {
            if (s.ignoreListCooldownEnabled() && !skipsCooldowns) {
                if (plugin.getCooldowns().isIgnoreListCooldown(self)) {
                    refuse(sender, "Ignore-List-Cooldown");
                    return;
                }
                plugin.getCooldowns().startIgnoreListCooldown(self, s.ignoreListCooldownSeconds());
            }
            background(sender, () -> showIgnoreList(sender, self));
            return;
        }

        if (args[1].equalsIgnoreCase(sender.getName())) {
            refuse(sender, "Cant-Ignore-Self");
            return;
        }
        if (args[1].equalsIgnoreCase("console")) {
            refuse(sender, "Console-Not-Player");
            return;
        }

        // Reserved here, on the command thread, so repeated commands can't all slip through while the first is
        // still saving. Handed back if the change doesn't go through, so a typo doesn't cost the wait.
        final long now = System.currentTimeMillis();
        final long cooldownMillis = s.ignoreCooldownSeconds() * 1000L;
        final boolean holdsCooldown = s.ignoreCooldownEnabled() && cooldownMillis > 0 && !skipsCooldowns;
        if (holdsCooldown && plugin.getCooldowns().reserveIgnore(self, now, cooldownMillis) > 0) {
            refuse(sender, "Ignore-Cooldown");
            return;
        }
        final Runnable releaseCooldown = () -> {
            if (holdsCooldown) {
                plugin.getCooldowns().cancelIgnore(self, now, cooldownMillis);
            }
        };

        final String lookup = args[1];
        background(sender, releaseCooldown, () -> {
            final boolean changed = lookup.equalsIgnoreCase("all")
                    ? ignoreAll(sender, self, unignoring) : ignorePlayer(sender, self, lookup, unignoring);
            if (changed) {
                feedback.pop(sender);
            } else {
                releaseCooldown.run();
                feedback.bass(sender);
            }
        });
    }

    /** Runs in the background. @return false if nothing was changed */
    private boolean ignoreAll(CommandSender sender, UUID self, boolean unignoring) {
        if (unignoring) {
            final PlayerData own = plugin.getPlayerData().load(self);
            if (own != null && own.isAllowingFeelings()) {
                feedback.message(sender, "Not-Ignoring-All");
                return false;
            }
        }
        final Boolean allowing = plugin.getPlayerData().toggleAllowFeelings(self);
        if (allowing == null) {
            feedback.message(sender, "Player-Data-Missing");
            return false;
        }
        feedback.message(sender, allowing ? "Ignoring-Off-All" : "Ignoring-On-All");
        return true;
    }

    /** Runs in the background. @return false if nothing was changed */
    private boolean ignorePlayer(CommandSender sender, UUID self, String lookup, boolean unignoring) {
        final UUID target = plugin.getPlayerData().findUUID(lookup);
        if (target == null) {
            feedback.message(sender, "Player-Never-Joined", "%player%", lookup);
            return false;
        }
        if (target.equals(self)) {
            feedback.message(sender, "Cant-Ignore-Self");
            return false;
        }
        final String name = nameOf(target); // as they spell it, not as typed
        if (unignoring) {
            final PlayerData own = plugin.getPlayerData().load(self);
            if (own != null && !own.isIgnoring(target)) {
                feedback.message(sender, "Not-Ignoring-Player", "%player%", name);
                if (!own.isAllowingFeelings()) {
                    feedback.line(sender, "Ignore-List-All");
                }
                return false;
            }
        }
        final Boolean nowIgnoring = plugin.getPlayerData().toggleIgnoring(self, target);
        if (nowIgnoring == null) {
            feedback.message(sender, "Player-Data-Missing");
            return false;
        }
        feedback.message(sender, nowIgnoring ? "Ignoring-On-Player" : "Ignoring-Off-Player", "%player%", name);
        return true;
    }

    /** Runs in the background: may read storage. */
    private void showIgnoreList(CommandSender sender, UUID self) {
        final PlayerData data = plugin.getPlayerData().load(self);
        if (data == null) {
            refuse(sender, "Folder-Not-Found");
            return;
        }
        feedback.send(sender, " ");
        feedback.line(sender, "Ignore-List-Header");
        if (!data.isAllowingFeelings()) {
            feedback.line(sender, "Ignore-List-All");
        } else if (data.getIgnoring().isEmpty()) {
            feedback.line(sender, "Ignore-List-None");
        }
        for (String ignored : data.getIgnoring()) {
            try {
                feedback.line(sender, "Ignore-List-Player", "%player%", nameOf(UUID.fromString(ignored)));
            } catch (IllegalArgumentException badUuid) {
                Log.debug("Skipping invalid UUID in " + sender.getName() + "'s ignore list: " + ignored);
            }
        }
        feedback.send(sender, " ");
        feedback.pop(sender);
    }

    /** Blocking. The server may still know a player whose ChatFeelings data was cleaned up. */
    private String nameOf(UUID uuid) {
        String name = plugin.getPlayerData().findName(uuid);
        if (name == null) {
            name = Bukkit.getOfflinePlayer(uuid).getName();
        }
        return name != null ? name : uuid.toString();
    }

    private void debugGenerateFile(CommandSender sender) {
        if (denied(sender, "chatfeelings.admin", true)) {
            return;
        }
        if (!Log.isDebug()) {
            feedback.prefixed(sender, "&7Enable debug mode in your config to use this.");
            feedback.bass(sender);
            return;
        }
        final long start = System.currentTimeMillis();
        plugin.getScheduler().async(() -> {
            final UUID uuid = UUID.randomUUID();
            if (!plugin.getPlayerData().storage().recordLogin(uuid, "User-" + uuid, "127.0.0.1", start)) {
                feedback.prefixed(sender, "&7See console. Test data creation failed.");
                feedback.bass(sender);
                return;
            }
            feedback.prefixed(sender, "&a&lDone! &7Player test data (" + plugin.getPlayerData().storage().getName()
                    + ") created in &f" + (System.currentTimeMillis() - start) + "ms");
            feedback.pop(sender);
        });
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, String @NotNull [] args) {
        if (args.length == 0 || args.length > 2) {
            return List.of();
        }
        final List<String> options = args.length == 1 ? subcommands(sender) : targets(sender, args[0].toLowerCase(Locale.ROOT));
        return StringUtil.copyPartialMatches(args[args.length - 1], options, new ArrayList<>());
    }

    private List<String> subcommands(CommandSender sender) {
        final List<String> options = new ArrayList<>(List.of("help"));
        if (permissions.has(sender, "chatfeelings.stats")) {
            options.add("stats");
        }
        if (permissions.has(sender, "chatfeelings.mute", true)) {
            options.addAll(List.of("mute", "unmute", "mutelist"));
        }
        if (permissions.has(sender, "chatfeelings.ignore")) {
            options.addAll(List.of("ignore", "unignore"));
        }
        if (permissions.has(sender, "chatfeelings.admin", true)) {
            options.addAll(List.of("reload", "version", "uuid"));
        }
        return options;
    }

    /** Only uses cached data, so it never waits for storage. */
    private List<String> targets(CommandSender sender, String subcommand) {
        final List<String> options = new ArrayList<>();
        switch (subcommand) {
            case "ignore", "unignore" -> {
                if (sender instanceof Player self && permissions.has(sender, "chatfeelings.ignore")) {
                    final boolean ignoring = subcommand.equals("ignore");
                    final PlayerData own = plugin.getPlayerData().peek(self.getUniqueId());
                    if (own == null || own.isAllowingFeelings() == ignoring) {
                        options.add("all");
                    }
                    options.addAll(online(sender, p -> !p.equals(self)
                            && (own == null || own.isIgnoring(p.getUniqueId()) != ignoring)));
                }
            }
            case "mute", "unmute" -> {
                if (permissions.has(sender, "chatfeelings.mute", true)) {
                    final boolean muting = subcommand.equals("mute");
                    options.addAll(online(sender, p -> {
                        final PlayerData data = plugin.getPlayerData().peek(p.getUniqueId());
                        return !(muting && p.equals(sender)) && (data == null || data.isMuted() != muting);
                    }));
                }
            }
            case "stats" -> {
                if (permissions.has(sender, "chatfeelings.stats.others", true)) {
                    options.addAll(online(sender, p -> true));
                }
            }
            case "uuid" -> {
                if (permissions.has(sender, "chatfeelings.admin", true)) {
                    options.addAll(online(sender, p -> true));
                }
            }
            default -> {
            }
        }
        return options;
    }

    private static List<String> online(CommandSender viewer, Predicate<Player> filter) {
        return FeelingCommand.visiblePlayerNames(viewer, filter);
    }
}
