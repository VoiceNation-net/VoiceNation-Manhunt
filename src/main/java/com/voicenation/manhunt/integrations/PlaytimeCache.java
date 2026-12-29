package com.voicenation.manhunt.integrations;

import com.voicenation.manhunt.database.DatabaseManager;
import org.bukkit.Bukkit;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

public final class PlaytimeCache {
    private static final long REFRESH_INTERVAL_TICKS = 60L * 20L;

    private final JavaPlugin plugin;
    private final DatabaseManager database;
    private final ConcurrentMap<UUID, Long> otherServerPlaytime = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> refreshing = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final BukkitTask refreshTask;

    public PlaytimeCache(JavaPlugin plugin, DatabaseManager database) {
        this.plugin = plugin;
        this.database = database;
        refreshTask = Bukkit.getScheduler().runTaskTimer(plugin, this::refreshOnlinePlayers,
                1L, REFRESH_INTERVAL_TICKS);
        refreshOnlinePlayers();
    }

    public long seconds(UUID uuid) {
        if (uuid == null) return 0;
        Player player = Bukkit.getPlayer(uuid);
        long localPlaytime = player == null
                ? 0 : Math.max(0, player.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20L);
        return otherServerPlaytime.getOrDefault(uuid, 0L) + localPlaytime;
    }

    public void refresh(UUID uuid) {
        if (uuid == null || closed.get() || !plugin.isEnabled() || !refreshing.add(uuid)) return;
        database.otherServerPlaytime(uuid).whenComplete((seconds, failure) -> {
            refreshing.remove(uuid);
            if (closed.get()) return;
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING,
                        "Could not refresh playtime from other servers for " + uuid + ".", failure);
                return;
            }
            otherServerPlaytime.put(uuid, Math.max(0, seconds));
        });
    }

    public void shutdown() {
        closed.set(true);
        refreshTask.cancel();
        refreshing.clear();
        otherServerPlaytime.clear();
    }

    private void refreshOnlinePlayers() {
        if (!closed.get()) {
            for (Player player : Bukkit.getOnlinePlayers()) refresh(player.getUniqueId());
        }
    }
}
