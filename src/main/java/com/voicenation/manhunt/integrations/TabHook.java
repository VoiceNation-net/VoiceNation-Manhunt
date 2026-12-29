package com.voicenation.manhunt.integrations;

import me.neznamy.tab.api.TabAPI;
import me.neznamy.tab.api.TabPlayer;
import me.neznamy.tab.api.placeholder.PlaceholderManager;
import me.neznamy.tab.api.placeholder.PlayerPlaceholder;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

public final class TabHook implements AutoCloseable {
    private final JavaPlugin plugin;
    private final PlaytimeCache playtimeCache;
    private final List<PlayerPlaceholder> placeholders = new ArrayList<>();
    private PlaceholderManager manager;

    public TabHook(JavaPlugin plugin, PlaytimeCache playtimeCache) {
        this.plugin = plugin;
        this.playtimeCache = playtimeCache;
    }

    public void register() {
        if (manager != null) throw new IllegalStateException("Manhunt TAB placeholders are already registered.");
        TabAPI api = TabAPI.getInstance();
        if (api == null) throw new IllegalStateException("TAB is enabled but its API is unavailable.");
        manager = api.getPlaceholderManager();
        register("%voicenation_playtime%", player -> formatPlaytime(playtimeCache.seconds(player.getUniqueId())));
        register("%voicenation_playtime_seconds%", player -> Long.toString(
                playtimeCache.seconds(player.getUniqueId())));
        register("%voicenation_manhunt_role%", player -> "&eWaiting");
        register("%voicenation_manhunt_time%", player -> "00:00");
        register("%voicenation_manhunt_alive%", player -> "0v0");
        register("%voicenation_manhunt_state%", player -> "Waiting");
    }

    private void register(String identifier, java.util.function.Function<TabPlayer, String> value) {
        placeholders.add(manager.registerPlayerPlaceholder(identifier, 1000, value));
    }

    private String formatPlaytime(long totalSeconds) {
        long seconds = Math.max(0, totalSeconds);
        return (seconds / 3600) + "h " + (seconds % 3600 / 60) + "m";
    }

    @Override
    public void close() {
        if (manager != null) {
            for (PlayerPlaceholder placeholder : placeholders) {
                try {
                    manager.unregisterPlaceholder(placeholder);
                } catch (RuntimeException exception) {
                    plugin.getLogger().log(Level.WARNING, "Could not unregister TAB placeholder "
                            + placeholder.getIdentifier() + ".", exception);
                }
            }
        }
        placeholders.clear();
        manager = null;
    }
}
