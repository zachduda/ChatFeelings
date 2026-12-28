package com.zachduda.chatfeelings.command;

import com.zachduda.chatfeelings.config.Settings;
import com.zachduda.chatfeelings.feeling.Feeling;
import com.zachduda.chatfeelings.feeling.FeelingRegistry;
import com.zachduda.chatfeelings.feeling.FeelingService;
import com.zachduda.chatfeelings.hook.VanishCheck;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.util.StringUtil;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Handles every feeling command (/hug, /slap, ... and custom feelings), whose name is the feeling's name. */
public final class FeelingCommand implements TabExecutor {
    private final FeelingService service;
    private final FeelingRegistry registry;
    private final Permissions permissions;
    private final Supplier<Settings> settings;

    public FeelingCommand(FeelingService service, FeelingRegistry registry, Permissions permissions,
                          Supplier<Settings> settings) {
        this.service = service;
        this.registry = registry;
        this.permissions = permissions;
        this.settings = settings;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, String @NotNull [] args) {
        service.send(sender, command.getName(), words(args));
        return true;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, String @NotNull [] args) {
        final Feeling feeling = registry.get(command.getName());
        if (args.length != 1 || feeling == null || !feeling.enabled() || !permissions.canUse(sender, feeling)) {
            return List.of();
        }
        final boolean allowSelf = !settings.get().preventSelfFeelings();
        return StringUtil.copyPartialMatches(args[0],
                visiblePlayerNames(sender, player -> allowSelf || !player.equals(sender)), new ArrayList<>());
    }

    /** Spigot passes an empty argument for every doubled space. */
    static String[] words(String[] args) {
        return Arrays.stream(args).filter(arg -> !arg.isEmpty()).toArray(String[]::new);
    }

    static List<String> visiblePlayerNames(CommandSender viewer, Predicate<Player> filter) {
        final List<String> names = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (VanishCheck.visibleTo(viewer, player) && filter.test(player)) {
                names.add(player.getName());
            }
        }
        return names;
    }
}
