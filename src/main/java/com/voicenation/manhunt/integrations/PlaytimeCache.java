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
    private final ConcurrentMap<UUID, Long> localServerPlaytime = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, LocalPlaytimeProgress> localProgress = new ConcurrentHashMap<>();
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
        long localPlaytime = player == null ? cachedLocalServerSeconds(uuid) : localServerSeconds(player);
        return otherServerPlaytime.getOrDefault(uuid, 0L) + localPlaytime;
    }

    public long localServerSeconds(Player player) {
        UUID uuid = player.getUniqueId();
        long statisticSeconds = Math.max(0, player.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20L);
        long databaseSeconds = localServerPlaytime.getOrDefault(uuid, 0L);
        LocalPlaytimeProgress progress = localProgress.compute(uuid, (ignored, current) -> {
            long effectiveSeconds = Math.max(statisticSeconds, databaseSeconds);
            if (current != null) {
                long elapsedStatisticSeconds = statisticSeconds >= current.lastStatisticSeconds()
                        ? statisticSeconds - current.lastStatisticSeconds() : 0;
                effectiveSeconds = Math.max(effectiveSeconds,
                        addSaturated(current.effectiveSeconds(), elapsedStatisticSeconds));
            }
            return new LocalPlaytimeProgress(statisticSeconds, effectiveSeconds);
        });
        return progress.effectiveSeconds();
    }

    public void refresh(UUID uuid) {
        if (uuid == null || closed.get() || !plugin.isEnabled() || !refreshing.add(uuid)) return;
        database.otherServerPlaytime(uuid).thenCombine(database.localServerPlaytime(uuid),
                PlaytimeValues::new).whenComplete((values, failure) -> {
            refreshing.remove(uuid);
            if (closed.get()) return;
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING,
                        "Could not refresh playtime from other servers for " + uuid + ".", failure);
                return;
            }
            otherServerPlaytime.put(uuid, Math.max(0, values.otherServers()));
            localServerPlaytime.put(uuid, Math.max(0, values.localServer()));
        });
    }

    public void refreshLocalServerPlaytime(UUID uuid) {
        if (uuid == null || closed.get() || !plugin.isEnabled()) return;
        database.localServerPlaytime(uuid).whenComplete((seconds, failure) -> {
            if (closed.get()) return;
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING,
                        "Could not refresh local-server playtime for " + uuid + ".", failure);
                return;
            }
            localServerPlaytime.put(uuid, Math.max(0, seconds));
        });
    }

    public void shutdown() {
        closed.set(true);
        refreshTask.cancel();
        refreshing.clear();
        otherServerPlaytime.clear();
        localServerPlaytime.clear();
        localProgress.clear();
    }

    private void refreshOnlinePlayers() {
        if (!closed.get()) {
            for (Player player : Bukkit.getOnlinePlayers()) refresh(player.getUniqueId());
        }
    }

    private long cachedLocalServerSeconds(UUID uuid) {
        LocalPlaytimeProgress progress = localProgress.get(uuid);
        return Math.max(localServerPlaytime.getOrDefault(uuid, 0L),
                progress == null ? 0 : progress.effectiveSeconds());
    }

    private static long addSaturated(long value, long increment) {
        return Long.MAX_VALUE - value < increment ? Long.MAX_VALUE : value + increment;
    }

    private record PlaytimeValues(long otherServers, long localServer) {}
    private record LocalPlaytimeProgress(long lastStatisticSeconds, long effectiveSeconds) {}
}
