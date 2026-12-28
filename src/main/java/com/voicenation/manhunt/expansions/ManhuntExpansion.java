package com.voicenation.manhunt.expansions;

import com.voicenation.manhunt.GameManager;
import com.voicenation.manhunt.database.DatabaseManager;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

public final class ManhuntExpansion extends PlaceholderExpansion {
    private final JavaPlugin plugin;
    private final GameManager game;
    private final DatabaseManager database;
    private final ConcurrentMap<UUID, Long> playtime = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, Long> refreshAt = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> refreshing = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();

    public ManhuntExpansion(JavaPlugin plugin, GameManager game, DatabaseManager database) {
        this.plugin = plugin;
        this.game = game;
        this.database = database;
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
            case "manhunt_role" -> player == null ? null : game.rolePlaceholder(player.getUniqueId());
            case "manhunt_time" -> game.timePlaceholder();
            case "manhunt_alive" -> game.alivePlaceholder();
            case "manhunt_state" -> game.statePlaceholder();
            default -> null;
        };
    }

    public String role(UUID uuid) {
        return game.rolePlaceholder(uuid);
    }

    public String time() {
        return game.timePlaceholder();
    }

    public String alive() {
        return game.alivePlaceholder();
    }

    public String state() {
        return game.statePlaceholder();
    }

    public String playtime(UUID uuid, boolean seconds) {
        long value = cachedPlaytime(uuid);
        return seconds ? Long.toString(value) : formatPlaytime(value);
    }

    public void shutdown() {
        closed.set(true);
        playtime.clear();
        refreshAt.clear();
        refreshing.clear();
    }

    private long cachedPlaytime(OfflinePlayer player) {
        return player == null || player.getUniqueId() == null ? 0 : cachedPlaytime(player.getUniqueId());
    }

    private long cachedPlaytime(UUID uuid) {
        long now = System.currentTimeMillis();
        if (!closed.get() && now >= refreshAt.getOrDefault(uuid, 0L) && refreshing.add(uuid)) {
            refreshAt.put(uuid, now + 30_000);
            database.totalPlaytime(uuid).whenComplete((seconds, failure) -> {
                refreshing.remove(uuid);
                if (closed.get()) return;
                if (failure != null) {
                    plugin.getLogger().log(Level.WARNING, "Could not refresh network playtime for " + uuid + ".", failure);
                    refreshAt.put(uuid, System.currentTimeMillis() + 10_000);
                } else {
                    playtime.put(uuid, Math.max(0, seconds));
                }
            });
        }
        return playtime.getOrDefault(uuid, 0L);
    }

    private String formatPlaytime(long totalSeconds) {
        long seconds = Math.max(0, totalSeconds);
        return (seconds / 3600) + "h " + (seconds % 3600 / 60) + "m";
    }
}
