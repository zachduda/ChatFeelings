package com.zachduda.chatfeelings.api;

import com.zachduda.chatfeelings.Main;
import com.zachduda.chatfeelings.feeling.Feeling;
import com.zachduda.chatfeelings.storage.PlayerData;
import com.zachduda.chatfeelings.util.Log;
import me.clip.placeholderapi.PlaceholderAPIPlugin;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.util.Locale;
import java.util.function.Function;

/**
 * PlaceholderAPI placeholders: %chatfeelings_total_sent%, %chatfeelings_total_hugs% etc., %chatfeelings_muted%,
 * %chatfeelings_incoming_allow%, and %chatfeelings_server_total_sent% and %chatfeelings_server_total_hugs% etc. for
 * everyone put together.
 */
@SuppressWarnings("unused")
public class Placeholders extends PlaceholderExpansion {
    private final Main plugin;
    private String yes = "true";
    private String no = "false";

    public Placeholders(Main plugin) {
        this.plugin = plugin;
        try {
            yes = PlaceholderAPIPlugin.booleanTrue();
            no = PlaceholderAPIPlugin.booleanFalse();
        } catch (RuntimeException | LinkageError err) {
            Log.info("Unable to hook into PAPI API for boolean results. Defaulting...");
        }
    }

    @Override
    public boolean canRegister() {
        return true;
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String getAuthor() {
        return plugin.getAuthor();
    }

    @Override
    public String getIdentifier() {
        return "chatfeelings";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginVersion();
    }

    @Override
    public String onRequest(OfflinePlayer player, String identifier) {
        final String id = identifier.toLowerCase(Locale.ROOT);
        if (id.startsWith("server_")) {
            return serverTotal(id.substring("server_".length()));
        }
        if (player == null) {
            return "";
        }
        final PlayerData data = plugin.getPlayerData().peek(player.getUniqueId());
        if (data == null) {
            plugin.getPlayerData().prefetch(player.getUniqueId(), plugin.getScheduler()::async);
        }

        if (id.equals("total_sent")) {
            return Integer.toString(data == null ? 0 : data.getTotalSent());
        }
        if (id.equals("incoming_allow")) {
            return (data == null || data.isAllowingFeelings()) ? yes : no;
        }
        if (id.equals("muted")) {
            return data != null && data.isMuted() ? yes : no;
        }
        final Feeling feeling = feelingFor(id, plugin.getFeelings()::get);
        if (feeling != null) {
            return Integer.toString(data == null ? 0 : data.getSent(feeling.displayName()));
        }
        return null;
    }

    private String serverTotal(String id) {
        if (id.equals("total_sent")) {
            return Integer.toString(plugin.getPlayerData().globalSentTotal());
        }
        final Feeling feeling = feelingFor(id, plugin.getFeelings()::get);
        return feeling == null ? null : Integer.toString(plugin.getPlayerData().globalSent(feeling.displayName()));
    }

    /**
     * The feeling a lower-case "total_&lt;feeling&gt;" identifier counts, also accepting the plural ("total_hugs",
     * "total_punches", "total_cries"), or null. Placeholders refresh constantly on scoreboards, so this is a couple
     * of map lookups rather than a scan of every feeling.
     */
    static Feeling feelingFor(String id, Function<String, Feeling> byName) {
        if (!id.startsWith("total_")) {
            return null;
        }
        final String name = id.substring("total_".length());
        Feeling feeling = byName.apply(name);
        if (feeling == null && name.endsWith("s")) {
            feeling = byName.apply(name.substring(0, name.length() - 1));
        }
        if (feeling == null && name.endsWith("es")) {
            feeling = byName.apply(name.substring(0, name.length() - 2));
        }
        if (feeling == null && name.endsWith("ies")) {
            feeling = byName.apply(name.substring(0, name.length() - 3) + "y");
        }
        return feeling;
    }
}
