package com.voicenation.manhunt.expansions;

import com.voicenation.manhunt.integrations.PlaytimeCache;
import com.voicenation.manhunt.managers.LobbyQueueManager;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

public final class ManhuntExpansion extends PlaceholderExpansion {
    private final JavaPlugin plugin;
    private final PlaytimeCache playtimeCache;
    private final LobbyQueueManager lobbyQueueManager;

    public ManhuntExpansion(JavaPlugin plugin, PlaytimeCache playtimeCache,
                            LobbyQueueManager lobbyQueueManager) {
        this.plugin = plugin;
        this.playtimeCache = playtimeCache;
        this.lobbyQueueManager = lobbyQueueManager;
    }

    @Override
    public String getIdentifier() {
        return "voicenation";
    }

    @Override
    public String getAuthor() {
        return String.join(", ", plugin.getDescription().getAuthors());
    }

    @Override
    public String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String parameters) {
        if (parameters == null) return null;
        return switch (parameters.toLowerCase(java.util.Locale.ROOT)) {
            case "playtime" -> formatPlaytime(cachedPlaytime(player));
            case "playtime_seconds" -> Long.toString(cachedPlaytime(player));
            case "manhunt_role" -> player == null || player.getUniqueId() == null
                    ? "Random" : lobbyQueueManager.rolePlaceholder(player.getUniqueId());
            case "manhunt_role_order" -> player == null || player.getUniqueId() == null
                    ? "4" : lobbyQueueManager.roleOrderPlaceholder(player.getUniqueId());
            case "manhunt_tab_prefix" -> player == null || player.getUniqueId() == null
                    ? "" : lobbyQueueManager.tabPrefixPlaceholder(player.getUniqueId());
            case "manhunt_time" -> lobbyQueueManager.timePlaceholder();
            case "manhunt_alive" -> lobbyQueueManager.alivePlaceholder();
            case "manhunt_state" -> lobbyQueueManager.statePlaceholder();
            default -> null;
        };
    }

    private long cachedPlaytime(OfflinePlayer player) {
        return player == null || player.getUniqueId() == null ? 0 : playtimeCache.seconds(player.getUniqueId());
    }

    private String formatPlaytime(long totalSeconds) {
        long seconds = Math.max(0, totalSeconds);
        return (seconds / 3600) + "h " + (seconds % 3600 / 60) + "m";
    }
}
