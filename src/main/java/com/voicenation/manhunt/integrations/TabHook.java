package com.voicenation.manhunt.integrations;

import com.voicenation.manhunt.GameManager;
import com.voicenation.manhunt.database.DatabaseManager;
import me.neznamy.tab.api.TabAPI;
import me.neznamy.tab.api.TabPlayer;
import me.neznamy.tab.api.placeholder.PlaceholderManager;
import me.neznamy.tab.api.placeholder.PlayerPlaceholder;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.logging.Level;

public final class TabHook implements AutoCloseable {
    private final JavaPlugin plugin;
    private final GameManager game;
    private final DatabaseManager database;
    private final ConcurrentMap<UUID, Long> playtimes = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, Long> refreshAt = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> refreshing = ConcurrentHashMap.newKeySet();
    private final List<PlayerPlaceholder> placeholders = new ArrayList<>();
    private PlaceholderManager manager;
    private boolean closed;

    public TabHook(JavaPlugin plugin, GameManager game, DatabaseManager database) {
        this.plugin = plugin;
        this.game = game;
        this.database = database;
    }

    public void register() {
        if (manager != null) throw new IllegalStateException("Manhunt TAB placeholders are already registered.");
        TabAPI api = TabAPI.getInstance();
        if (api == null) throw new IllegalStateException("TAB is enabled but its API is unavailable.");
        manager = api.getPlaceholderManager();
        register("%voicenation_playtime%", player -> playtime(player.getUniqueId(), false));
        register("%voicenation_playtime_seconds%", player -> playtime(player.getUniqueId(), true));
        register("%voicenation_manhunt_role%", player -> game.rolePlaceholder(player.getUniqueId()));
        register("%voicenation_manhunt_time%", player -> game.timePlaceholder());
        register("%voicenation_manhunt_alive%", player -> game.alivePlaceholder());
        register("%voicenation_manhunt_state%", player -> game.statePlaceholder());
    }

    private void register(String identifier, java.util.function.Function<TabPlayer, String> value) {
        placeholders.add(manager.registerPlayerPlaceholder(identifier, 1000, value));
    }

    private String playtime(UUID uuid, boolean seconds) {
        long now = System.currentTimeMillis();
        if (!closed && now >= refreshAt.getOrDefault(uuid, 0L) && refreshing.add(uuid)) {
            refreshAt.put(uuid, now + 30_000);
            database.totalPlaytime(uuid).whenComplete((total, failure) -> {
                refreshing.remove(uuid);
                if (closed) return;
                if (failure != null) {
                    plugin.getLogger().log(Level.WARNING, "Could not refresh TAB playtime for " + uuid + ".", failure);
                    refreshAt.put(uuid, System.currentTimeMillis() + 10_000);
                } else {
                    playtimes.put(uuid, Math.max(0, total));
                }
            });
        }
        long total = playtimes.getOrDefault(uuid, 0L);
        return seconds ? Long.toString(total) : (total / 3600) + "h " + (total % 3600 / 60) + "m";
    }

    @Override
    public void close() {
        closed = true;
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
        playtimes.clear();
        refreshAt.clear();
        refreshing.clear();
        manager = null;
    }
}
