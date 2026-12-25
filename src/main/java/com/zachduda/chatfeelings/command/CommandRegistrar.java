package com.zachduda.chatfeelings.command;

import com.zachduda.chatfeelings.feeling.Feeling;
import com.zachduda.chatfeelings.platform.Scheduler;
import com.zachduda.chatfeelings.util.Log;
import com.zachduda.chatfeelings.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.help.GenericCommandHelpTopic;
import org.bukkit.help.HelpMap;
import org.bukkit.help.HelpTopic;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.jetbrains.annotations.NotNull;
import space.arim.morepaperlib.MorePaperLib;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registers the commands that aren't in plugin.yml: one per custom feeling, plus the optional /cf alias.
 * <ul>
 *     <li>A name another plugin already uses is skipped with a warning, never taken over.</li>
 *     <li>Unregistering only removes commands this class registered.</li>
 *     <li>No permission is set on the commands themselves: Paper hides commands from players lacking it,
 *     which would make custom feelings op-only. Permissions are checked when the feeling runs, like the
 *     built-in ones.</li>
 * </ul>
 * All methods must be called on the main / global region thread.
 */
public final class CommandRegistrar {
    private static final String CF_ALIAS = "cf";
    private static final String ALL_NODE = "chatfeelings.all";

    private final Plugin plugin;
    private final MorePaperLib morePaperLib;
    private final Scheduler scheduler;
    private final String fallbackPrefix;
    private final Map<String, Command> ours = new ConcurrentHashMap<>();
    private final Map<String, HelpTopic> helpTopics = new HashMap<>();
    private final Set<String> addedPermissions = new HashSet<>();
    private final List<String> refused = new ArrayList<>();

    private CommandMap commandMap;
    private Map<String, Command> knownCommands;

    public CommandRegistrar(Plugin plugin, MorePaperLib morePaperLib, Scheduler scheduler) {
        this.plugin = plugin;
        this.morePaperLib = morePaperLib;
        this.scheduler = scheduler;
        this.fallbackPrefix = plugin.getName().toLowerCase(Locale.ROOT);
    }

    /** A command ChatFeelings registered at runtime. Identifiable so servers know which plugin owns it. */
    private final class DynamicCommand extends Command implements PluginIdentifiableCommand {
        private final TabExecutor executor;
        private final Command executeAs;

        /** @param executeAs the command passed to the executor (lets /cf behave exactly like /chatfeelings) */
        DynamicCommand(String name, String description, String usage, TabExecutor executor, Command executeAs) {
            super(name, description, usage, List.of());
            this.executor = executor;
            this.executeAs = executeAs;
        }

        @Override
        public boolean execute(@NotNull CommandSender sender, @NotNull String label, String @NotNull [] args) {
            return executor.onCommand(sender, executeAs != null ? executeAs : this, label, args);
        }

        @Override
        public @NotNull List<String> tabComplete(@NotNull CommandSender sender, @NotNull String alias, String @NotNull [] args) {
            final List<String> result = executor.onTabComplete(sender, executeAs != null ? executeAs : this, alias, args);
            return result != null ? result : List.of();
        }

        @Override
        public @NotNull Plugin getPlugin() {
            return plugin;
        }
    }

    private boolean ready() {
        if (commandMap != null) {
            return true;
        }
        try {
            commandMap = morePaperLib.commandRegistration().getServerCommandMap();
            if (commandMap instanceof SimpleCommandMap simple) {
                knownCommands = morePaperLib.commandRegistration().getCommandMapKnownCommands(simple);
            }
            return commandMap != null;
        } catch (RuntimeException err) {
            Log.warn("Unable to access the server's command map, so /cf and custom feelings can't be registered", err);
            return false;
        }
    }

    /**
     * Makes the registered commands match the given custom feelings and /cf setting.
     *
     * @param cfCommand        the /chatfeelings command, which /cf forwards to. Null leaves /cf as it is if it
     *                         isn't registered yet (it's only removed if cfAlias is false).
     * @param notifyPlayers    true after startup, to refresh online players' command lists
     * @return true if any command was added or removed
     */
    public boolean sync(Collection<Feeling> customFeelings, TabExecutor feelingExecutor, boolean cfAlias,
                        TabExecutor cfExecutor, Command cfCommand, boolean notifyPlayers) {
        refused.clear();
        if (!ready()) {
            return false;
        }
        final Map<String, Feeling> wanted = new HashMap<>();
        for (Feeling feeling : customFeelings) {
            wanted.put(feeling.name(), feeling);
        }
        boolean changed = false;
        boolean permissionsChanged = false;
        final List<String> added = new ArrayList<>();

        for (String label : List.copyOf(ours.keySet())) {
            final boolean stillWanted = label.equals(CF_ALIAS) ? cfAlias : wanted.containsKey(label);
            if (!stillWanted) {
                permissionsChanged |= unregister(label);
                changed = true;
            }
        }
        for (Feeling feeling : wanted.values()) {
            final String description = feeling.description() != null
                    ? Text.strip(feeling.description()) : "A custom feeling added via the Feelings folder.";
            final Command existing = ours.get(feeling.name());
            if (existing != null) {
                if (!description.equals(existing.getDescription())) {
                    existing.setDescription(description);
                    addHelpTopic(existing);
                }
            } else if (register(new DynamicCommand(feeling.name(), description, "/" + feeling.name() + " <player>",
                    feelingExecutor, null))) {
                permissionsChanged |= addPermission(feeling.name());
                added.add(feeling.name());
                changed = true;
            }
        }
        if (cfAlias && !ours.containsKey(CF_ALIAS) && cfCommand != null
                && register(new DynamicCommand(CF_ALIAS, "ChatFeelings primary (alias) command", "/cf", cfExecutor, cfCommand))) {
            added.add(CF_ALIAS);
            changed = true;
        }

        if (permissionsChanged) {
            recalculateAllNode();
        }
        if (changed && notifyPlayers) {
            reapplyServerAliases(added);
            refreshPlayers();
        }
        return changed;
    }

    /** The custom feelings the last {@link #sync} couldn't register, and why. */
    public List<String> refused() {
        return List.copyOf(refused);
    }

    /** Rebuilds commands.yml aliases that point to a command that was just added. */
    private void reapplyServerAliases(Collection<String> added) {
        if (added.isEmpty() || !(commandMap instanceof SimpleCommandMap simple)) {
            return;
        }
        try {
            for (String[] targets : Bukkit.getCommandAliases().values()) {
                for (String target : targets) {
                    String label = target.split(" ", 2)[0].toLowerCase(Locale.ROOT);
                    if (label.startsWith(fallbackPrefix + ":")) {
                        label = label.substring(fallbackPrefix.length() + 1);
                    }
                    if (added.contains(label)) {
                        simple.registerServerAliases();
                        return;
                    }
                }
            }
        } catch (RuntimeException err) {
            Log.debug("Couldn't rebuild the commands.yml aliases: " + err);
        }
    }

    private boolean register(DynamicCommand command) {
        final String label = command.getName();
        final Command existing = commandMap.getCommand(label);
        if (existing != null && !isOurs(existing)) {
            final String owner = existing instanceof PluginIdentifiableCommand pic ? pic.getPlugin().getName() : "the server";
            final String problem = "/" + label + " already belongs to " + owner + ". ";
            if (label.equals(CF_ALIAS)) {
                Log.warn(problem + "Use /chatfeelings instead, or turn off Other.CF-Alias in config.yml.");
            } else {
                refused.add(problem + "Rename Feelings/" + label + ".yml to use it.");
                Log.warn(refused.getLast());
            }
            return false;
        }
        if (existing != null) {
            removeFromMap(label, existing); // left over from an earlier load of ChatFeelings (ie: a plugin reload)
        }
        commandMap.register(fallbackPrefix, command);
        ours.put(label, command);
        addHelpTopic(command);
        Log.debug("Registered /" + label);
        return true;
    }

    /** True for commands registered by any load of ChatFeelings, including a previous one before a reload. */
    private boolean isOurs(Command command) {
        if (ours.containsValue(command)) {
            return true;
        }
        return command instanceof PluginIdentifiableCommand pic && pic.getPlugin().getName().equals(plugin.getName())
                && !(command instanceof PluginCommand);
    }

    /** @return true if chatfeelings.all lost a child, so its holders need recalculating */
    private boolean unregister(String label) {
        final Command command = ours.remove(label);
        if (command == null) {
            return false;
        }
        removeFromMap(label, command);
        command.unregister(commandMap);
        removeStaleHelpTopic(label);
        Log.debug("Unregistered /" + label);
        return removePermission(label);
    }

    private void addHelpTopic(Command command) {
        try {
            final HelpMap help = Bukkit.getHelpMap();
            final List<String> ignored = help.getIgnoredPlugins();
            if (ignored.contains("All") || ignored.contains(plugin.getName())) {
                return;
            }
            removeStaleHelpTopic(command.getName());
            if (help.getHelpTopic("/" + command.getName()) == null) {
                final HelpTopic topic = new GenericCommandHelpTopic(command);
                help.addTopic(topic);
                helpTopics.put(command.getName(), topic);
            }
        } catch (RuntimeException err) {
            Log.debug("Couldn't add a /help entry for /" + command.getName() + ": " + err);
        }
    }

    private void removeStaleHelpTopic(String label) {
        try {
            final HelpMap help = Bukkit.getHelpMap();
            final HelpTopic existing = help.getHelpTopic("/" + label);
            final HelpTopic known = helpTopics.remove(label);
            if (existing != null && (existing == known
                    || (existing instanceof GenericCommandHelpTopic && !existing.canSee(Bukkit.getConsoleSender())))) {
                help.getHelpTopics().remove(existing);
            }
        } catch (RuntimeException err) {
            Log.debug("Couldn't remove the old /help entry for /" + label + ": " + err);
        }
    }

    private void removeFromMap(String label, Command command) {
        if (knownCommands != null) {
            knownCommands.remove(label, command);
            knownCommands.remove(fallbackPrefix + ":" + label, command);
        }
    }

    /** Whether ChatFeelings registered this command, ie: a custom feeling whose name wasn't taken. Any thread. */
    public boolean isRegistered(String label) {
        return ours.containsKey(label);
    }

    /** Whether typing {@code label} runs a ChatFeelings command, instead of another plugin's with the same name. */
    public boolean owns(String label) {
        if (isRegistered(label)) {
            return true;
        }
        final PluginCommand command = Bukkit.getPluginCommand(label);
        return command != null && command.getPlugin().equals(plugin);
    }

    /** Removes everything this class registered. Called on disable. */
    public void unregisterAll() {
        if (commandMap == null) {
            return;
        }
        boolean permissionsChanged = false;
        for (String label : List.copyOf(ours.keySet())) {
            permissionsChanged |= unregister(label);
        }
        if (permissionsChanged) {
            recalculateAllNode();
        }
    }

    /**
     * Adds chatfeelings.&lt;feeling&gt; as a child of chatfeelings.all. The caller recalculates chatfeelings.all
     * afterwards, once for all the feelings it added rather than once each.
     *
     * @return true if chatfeelings.all changed
     */
    private boolean addPermission(String feeling) {
        final PluginManager pm = Bukkit.getPluginManager();
        final String node = "chatfeelings." + feeling;
        if (pm.getPermission(node) != null) {
            return false;
        }
        pm.addPermission(new Permission(node, "Allows using the custom /" + feeling + " feeling.", PermissionDefault.OP));
        addedPermissions.add(node);
        final Permission all = pm.getPermission(ALL_NODE);
        return all != null && all.getChildren().put(node, true) == null;
    }

    /** @return true if chatfeelings.all changed (see {@link #addPermission}) */
    private boolean removePermission(String feeling) {
        final PluginManager pm = Bukkit.getPluginManager();
        final String node = "chatfeelings." + feeling;
        if (!addedPermissions.remove(node)) {
            return false;
        }
        final Permission all = pm.getPermission(ALL_NODE);
        final boolean changed = all != null && all.getChildren().remove(node) != null;
        pm.removePermission(node);
        return changed;
    }

    private static void recalculateAllNode() {
        final Permission all = Bukkit.getPluginManager().getPermission(ALL_NODE);
        if (all != null) {
            all.recalculatePermissibles();
        }
    }

    /**
     * Sends the changed command list to online players. Spigot needs CraftServer#syncCommands to rebuild its
     * command tree, and it (like Paper's) already resends the tree to every player, so nothing else is needed.
     * Paper and Folia add commands to their tree as they're registered, and on Folia syncCommands would build
     * every player's tree here on the global thread, so there each player is refreshed on their own thread.
     */
    public void refreshPlayers() {
        if (!scheduler.isFolia() && syncServerCommands()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            scheduler.entity(player, player::updateCommands);
        }
    }

    private static boolean syncServerCommands() {
        try {
            Bukkit.getServer().getClass().getMethod("syncCommands").invoke(Bukkit.getServer());
            return true;
        } catch (ReflectiveOperationException | RuntimeException err) {
            Log.debug("Couldn't re-sync the server's command tree: " + err);
            return false;
        }
    }
}
