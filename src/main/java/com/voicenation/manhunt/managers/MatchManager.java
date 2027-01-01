package com.voicenation.manhunt.managers;

import com.voicenation.manhunt.VoiceNationManhunt;
import com.voicenation.manhunt.WorldManager;
import com.voicenation.manhunt.database.DatabaseManager;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.FireworkEffect;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;

public final class MatchManager {
    public enum GameState { WAITING, STARTING, WAITING_FOR_RUNNER, HEADSTART, INGAME, PAUSED, ENDING }
    public enum Team { SPEEDRUNNER, HUNTER, SPECTATOR }

    private static final String PREFIX =
            "<gradient:#E03CE0:#FF55FF><bold>VoiceNation</bold></gradient> <dark_gray>┃ <gray>";
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final long ROUND_CLEANUP_TICKS = 10L * 20L;

    private final VoiceNationManhunt plugin;
    private final WorldManager worldManager;
    private final DatabaseManager database;
    private final LobbyQueueManager queueManager;
    private final TrackerCompassManager trackerCompassManager;
    private final Map<UUID, Team> teams = new ConcurrentHashMap<>();
    private final Map<UUID, String> playerNames = new ConcurrentHashMap<>();
    private final Map<UUID, Location> runnerSpawns = new HashMap<>();
    private final Map<UUID, Location> hunterSpawns = new HashMap<>();
    private final Map<UUID, ReconnectSnapshot> reconnectSessions = new HashMap<>();
    private final Map<UUID, BukkitTask> reconnectExpiryTasks = new HashMap<>();
    private final Map<UUID, Integer> rejoinCounts = new HashMap<>();
    private final Map<UUID, Long> lastRejoinTimestampMs = new HashMap<>();
    private final Map<UUID, Location> frozenLocations = new HashMap<>();
    private final Map<UUID, Location> podiumFrozenLocations = new HashMap<>();
    private final Set<UUID> livingRunners = ConcurrentHashMap.newKeySet();
    private final Set<UUID> livingHunters = ConcurrentHashMap.newKeySet();
    private final Set<UUID> tabDepartedPlayers = ConcurrentHashMap.newKeySet();

    private volatile GameState gameState = GameState.WAITING;
    private Consumer<GameState> stateChangeListener = ignored -> {};
    private MatchSettings matchSettings = new MatchSettings();
    private long matchStartedAt;
    private long matchEndedAt;
    private long headstartEndsAt;
    private long pausedAt;
    private long stateEnteredAtMillis = System.currentTimeMillis();
    private boolean recoveryInProgress;
    private GameState pausedFromState;
    private BukkitTask matchTask;
    private BukkitTask resetTask;
    private BukkitTask fireworkTask;

    public MatchManager(VoiceNationManhunt plugin, WorldManager worldManager,
                        DatabaseManager database, LobbyQueueManager queueManager) {
        this.plugin = plugin;
        this.worldManager = worldManager;
        this.database = database;
        this.queueManager = queueManager;
        trackerCompassManager = new TrackerCompassManager(plugin, this, worldManager);
    }

    public GameState gameState() {
        return gameState;
    }

    public long stateDurationMillis() {
        return Math.max(0, System.currentTimeMillis() - stateEnteredAtMillis);
    }

    public boolean recoveryInProgress() {
        return recoveryInProgress;
    }

    public boolean hasOnlineRunner() {
        return !onlinePlayers(livingRunners).isEmpty();
    }

    public boolean hasOnlineHunter() {
        return !onlinePlayers(livingHunters).isEmpty();
    }

    public boolean hasActiveReconnectGrace(Team team) {
        long now = System.currentTimeMillis();
        return reconnectSessions.values().stream()
                .anyMatch(snapshot -> snapshot.team() == team && snapshot.expiresAt() > now);
    }

    private int maxRejoinsPerMatch() {
        return Math.max(0, plugin.getConfig().getInt("reconnect.max-rejoins-per-match", 3));
    }

    private int reconnectCooldownSeconds() {
        return Math.max(0, plugin.getConfig().getInt("reconnect.cooldown-seconds", 300));
    }

    private static String formatCooldown(int seconds) {
        int minutes = seconds / 60;
        int remainingSeconds = seconds % 60;
        if (minutes > 0 && remainingSeconds == 0) return minutes + "m";
        if (minutes == 0) return seconds + "s";
        return minutes + "m " + remainingSeconds + "s";
    }

    private static String formatCooldownLabel(int seconds) {
        int minutes = seconds / 60;
        int remainingSeconds = seconds % 60;
        if (minutes > 0 && remainingSeconds == 0) {
            return minutes + "-minute" + (minutes == 1 ? "" : "s");
        }
        if (minutes == 0) {
            return seconds + "-second" + (seconds == 1 ? "" : "s");
        }
        return minutes + "-minute" + (minutes == 1 ? "" : "s")
                + " " + remainingSeconds + "-second" + (remainingSeconds == 1 ? "" : "s");
    }

    public void markPlayerDeparted(UUID playerId) {
        tabDepartedPlayers.add(playerId);
    }

    public void markPlayerReturned(UUID playerId) {
        tabDepartedPlayers.remove(playerId);
    }

    public void recoverToWaiting(String reason) {
        requireMainThread();
        if (gameState == GameState.WAITING || recoveryInProgress) return;
        recoveryInProgress = true;
        plugin.getLogger().warning("Resetting Manhunt server to WAITING: " + reason);

        if (matchTask != null) {
            matchTask.cancel();
            matchTask = null;
        }
        if (resetTask != null) {
            resetTask.cancel();
            resetTask = null;
        }
        if (fireworkTask != null) {
            fireworkTask.cancel();
            fireworkTask = null;
        }
        for (UUID playerId : teams.keySet()) {
            worldManager.markPlayersForReset(List.of(playerId));
        }
        clearMatchData();
        trackerCompassManager.clearMatchData();
        matchSettings = new MatchSettings();
        matchStartedAt = 0;
        matchEndedAt = 0;
        headstartEndsAt = 0;
        pausedAt = 0;
        pausedFromState = null;
        queueManager.resetForRecovery();

        worldManager.resetGameWorlds().whenComplete((world, failure) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (failure != null) {
                        recoveryInProgress = false;
                        plugin.getLogger().log(Level.SEVERE,
                                "Could not finish the emergency Manhunt world reset.", failure);
                        return;
                    }
                    transitionTo(GameState.WAITING);
                    recoveryInProgress = false;
                    for (Player player : Bukkit.getOnlinePlayers()) {
                        queueManager.playerEnteredLobby(player);
                    }
                    plugin.publishManhuntStatus();
                }));
    }

    public void setStateChangeListener(Consumer<GameState> listener) {
        requireMainThread();
        stateChangeListener = java.util.Objects.requireNonNull(listener, "listener");
        stateChangeListener.accept(gameState);
    }

    public MatchSettings matchSettings() {
        return matchSettings;
    }

    public TrackerCompassManager trackerCompassManager() {
        return trackerCompassManager;
    }

    public void countdownStarted() {
        requireMainThread();
        if (gameState == GameState.WAITING) transitionTo(GameState.STARTING);
    }

    public void countdownCancelled() {
        requireMainThread();
        if (gameState == GameState.STARTING) transitionTo(GameState.WAITING);
    }

    public boolean startMatch(List<Player> candidates, MatchSettings settings) {
        requireMainThread();
        if (gameState != GameState.STARTING) {
            throw new IllegalStateException("A Manhunt match can only start after the lobby countdown.");
        }
        World gameWorld = worldManager.getCurrentGameWorld();
        if (gameWorld == null) throw new IllegalStateException("The generated Manhunt world is not ready.");
        List<Player> players = candidates.stream().filter(Player::isOnline).toList();
        if (players.size() < queueManager.minPlayers()) {
            transitionTo(GameState.WAITING);
            return false;
        }

        this.matchSettings = settings;
        clearMatchData();
        trackerCompassManager.clearMatchData();
        assignTeams(players);
        Map<UUID, Location> spawnLocations = createSpawnFormation(players, gameWorld);
        try {
            for (Player player : players) {
                worldManager.resetPlayerProgress(player);
                player.setGameMode(GameMode.SURVIVAL);
                player.setFallDistance(0f);
                Location spawn = spawnLocations.get(player.getUniqueId());
                if (spawn == null || !player.teleport(spawn)) {
                    throw new IllegalStateException("Could not teleport " + player.getName()
                            + " to the generated Manhunt world.");
                }
                playerNames.put(player.getUniqueId(), player.getName());
                if (teams.get(player.getUniqueId()) == Team.SPEEDRUNNER) {
                    livingRunners.add(player.getUniqueId());
                    runnerSpawns.put(player.getUniqueId(), player.getLocation().clone());
                } else {
                    livingHunters.add(player.getUniqueId());
                    hunterSpawns.put(player.getUniqueId(), player.getLocation().clone());
                }
            }
            worldManager.markPlayersForReset(players.stream().map(Player::getUniqueId).toList());
        } catch (RuntimeException failure) {
            clearMatchData();
            transitionTo(GameState.WAITING);
            plugin.getLogger().log(Level.SEVERE, "Could not safely start the Manhunt match.", failure);
            worldManager.resetGameWorlds().whenComplete((ignored, resetFailure) -> {
                if (resetFailure != null) {
                    plugin.getLogger().log(Level.SEVERE, "Could not roll back a failed Manhunt start.", resetFailure);
                    return;
                }
                Bukkit.getScheduler().runTask(plugin, queueManager::matchReset);
            });
            return false;
        }

        trackerCompassManager.clearMatchData();
        livingHunters.stream().map(Bukkit::getPlayer).filter(java.util.Objects::nonNull)
                .forEach(trackerCompassManager::giveTracker);
        transitionTo(GameState.WAITING_FOR_RUNNER);
        enforceHunterFreeze();
        matchStartedAt = 0;
        matchEndedAt = 0;
        headstartEndsAt = 0;
        pausedAt = 0;
        pausedFromState = null;
        broadcast("<yellow>Manhunt is ready. Speedrunners move first to release the Hunters.</yellow>");
        matchTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickMatch, 20L, 20L);
        return true;
    }

    public boolean hasPlayer(UUID playerId) {
        return teams.containsKey(playerId);
    }

    public Team team(UUID playerId) {
        return teams.get(playerId);
    }

    public boolean isSpeedrunner(UUID playerId) {
        return teams.get(playerId) == Team.SPEEDRUNNER && livingRunners.contains(playerId);
    }

    public boolean isHunter(UUID playerId) {
        return teams.get(playerId) == Team.HUNTER && livingHunters.contains(playerId);
    }

    public boolean isSpectator(UUID playerId) {
        return teams.get(playerId) == Team.SPECTATOR;
    }

    public boolean isLivingParticipant(UUID playerId) {
        return livingRunners.contains(playerId) || livingHunters.contains(playerId);
    }

    public boolean isPaused() {
        return gameState == GameState.PAUSED;
    }

    public Location frozenLocation(UUID playerId) {
        Location location = gameState == GameState.ENDING
                ? podiumFrozenLocations.get(playerId) : frozenLocations.get(playerId);
        return location == null ? null : location.clone();
    }

    public boolean tryRejoin(Player player) {
        requireMainThread();
        UUID playerId = player.getUniqueId();
        ReconnectSnapshot snapshot = reconnectSessions.get(playerId);
        if (snapshot == null) return false;
        if (snapshot.expiresAt() <= System.currentTimeMillis()) {
            expireReconnect(playerId);
            return false;
        }
        worldManager.markPlayersForReset(List.of(playerId));
        teams.put(playerId, snapshot.team());
        if (snapshot.team() == Team.SPEEDRUNNER) livingRunners.add(playerId);
        else if (snapshot.team() == Team.HUNTER) livingHunters.add(playerId);
        if (!player.teleport(snapshot.location())) {
            plugin.getLogger().warning("Could not restore " + player.getName() + " to their Manhunt position.");
            return false;
        }
        restoreSnapshot(player, snapshot);
        reconnectSessions.remove(playerId);
        markPlayerReturned(playerId);
        int rejoinCount = rejoinCounts.merge(playerId, 1, Integer::sum);
        lastRejoinTimestampMs.put(playerId, System.currentTimeMillis());
        BukkitTask expiry = reconnectExpiryTasks.remove(playerId);
        if (expiry != null) expiry.cancel();
        playerNames.put(playerId, player.getName());
        if (gameState == GameState.PAUSED) frozenLocations.put(playerId, player.getLocation().clone());
        int maxRejoins = maxRejoinsPerMatch();
        int cooldownSeconds = reconnectCooldownSeconds();
        player.sendMessage(MINI_MESSAGE.deserialize(PREFIX
                + "<yellow>Reconnected! Remaining rejoins in this match: <white>"
                + Math.max(0, maxRejoins - rejoinCount) + "/" + maxRejoins
                + "</white> (next rejoin available in " + formatCooldown(cooldownSeconds) + ").</yellow>"));
        if (gameState == GameState.PAUSED
                && onlinePlayers(livingRunners).size() > 0 && onlinePlayers(livingHunters).size() > 0) {
            resumeMatch();
        }
        return true;
    }

    public void preparePodiumViewer(Player player) {
        if (gameState != GameState.ENDING || !player.isOnline()) return;
        Location viewerSpawn = worldManager.getPodiumViewerSpawn();
        Location current = player.getLocation();
        if ((!current.getWorld().equals(viewerSpawn.getWorld())
                || current.distanceSquared(viewerSpawn) > 0.0001) && !player.teleport(viewerSpawn)) {
            plugin.getLogger().warning("Could not move " + player.getName() + " to the Manhunt podium.");
            return;
        }
        podiumFrozenLocations.put(player.getUniqueId(), player.getLocation().clone());
        player.setAllowFlight(true);
        player.setFlying(true);
        player.getInventory().setArmorContents(null);
        player.getInventory().setItemInMainHand(null);
        player.getInventory().setItemInOffHand(null);
        player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, 20 * 12,
                0, true, false, false));
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (!player.equals(other)) player.hidePlayer(plugin, other);
        }
    }

    public boolean isFrozenHunter(UUID playerId) {
        return isHunter(playerId)
                && (gameState == GameState.WAITING_FOR_RUNNER || gameState == GameState.HEADSTART);
    }

    public List<Player> livingPlayers() {
        List<Player> players = new ArrayList<>();
        for (UUID playerId : teams.keySet()) {
            if (!isLivingParticipant(playerId)) continue;
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) players.add(player);
        }
        return List.copyOf(players);
    }

    public List<Player> livingRunners() {
        return onlinePlayers(livingRunners);
    }

    public Location hunterSpawn(UUID playerId) {
        Location location = hunterSpawns.get(playerId);
        return location == null ? worldManager.getCurrentGameWorld().getSpawnLocation() : location.clone();
    }

    public String statePlaceholder() {
        return gameState.name();
    }

    public String rolePlaceholder(UUID playerId) {
        Team team = teams.get(playerId);
        if (team == Team.SPEEDRUNNER) return "Speedrunner";
        if (team == Team.HUNTER) return "Hunter";
        if (team == Team.SPECTATOR) return "Spectator";
        return queueManager.rolePlaceholder(playerId);
    }

    public String roleOrderPlaceholder(UUID playerId) {
        if (tabDepartedPlayers.contains(playerId)) return "0";
        if (isSpectator(playerId)) return "3";
        Team team = teams.get(playerId);
        if (team == Team.SPEEDRUNNER) return "1";
        if (team == Team.HUNTER) return "2";
        return "4";
    }

    public String tabPrefixPlaceholder(UUID playerId) {
        if (gameState != GameState.WAITING_FOR_RUNNER && gameState != GameState.HEADSTART
                && gameState != GameState.INGAME && gameState != GameState.PAUSED) return "";
        Team team = teams.get(playerId);
        if (team == null) return "";
        return switch (team) {
            case SPEEDRUNNER -> "<green><bold>[RUNNER]</bold></green> ";
            case HUNTER -> "<red><bold>[HUNTER]</bold></red> ";
            case SPECTATOR -> "<gray>[SPEC]</gray> ";
        };
    }

    public String timePlaceholder() {
        if (matchStartedAt == 0) return "00:00";
        long end = matchEndedAt != 0 ? matchEndedAt
                : gameState == GameState.PAUSED ? pausedAt : System.currentTimeMillis();
        long totalSeconds = Math.max(0, TimeUnit.MILLISECONDS.toSeconds(end - matchStartedAt));
        long hours = totalSeconds / 3600;
        long minutes = totalSeconds % 3600 / 60;
        long seconds = totalSeconds % 60;
        return hours > 0
                ? String.format(java.util.Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
                : String.format(java.util.Locale.ROOT, "%02d:%02d", totalSeconds / 60, seconds);
    }

    public String alivePlaceholder() {
        if (teams.isEmpty()) return "0v0";
        return livingRunners.size() + "v" + livingHunters.size();
    }

    public void runnerMoved(Player player, Location destination) {
        if (gameState != GameState.WAITING_FOR_RUNNER || !isSpeedrunner(player.getUniqueId())) return;
        Location spawn = runnerSpawns.get(player.getUniqueId());
        if (spawn != null && destination.getWorld().equals(spawn.getWorld())
                && Math.hypot(destination.getX() - spawn.getX(), destination.getZ() - spawn.getZ()) > 0.35) {
            releaseHunters();
        }
    }

    public void runnerHit(Player player) {
        onRunnerStartedAction(player);
    }

    public void onRunnerStartedAction(Player player) {
        if (gameState == GameState.WAITING_FOR_RUNNER && isSpeedrunner(player.getUniqueId())) {
            releaseHunters();
        }
    }

    public void enforceHunterFreeze() {
        if (gameState != GameState.WAITING_FOR_RUNNER && gameState != GameState.HEADSTART) return;
        for (UUID hunterId : livingHunters) {
            Player hunter = Bukkit.getPlayer(hunterId);
            if (hunter == null || !hunter.isOnline()) continue;
            if (hunter.isInsideVehicle()) hunter.leaveVehicle();
            Location spawn = hunterSpawn(hunterId);
            Location current = hunter.getLocation();
            if (!hunter.getWorld().equals(spawn.getWorld())
                    || current.distanceSquared(spawn) > 0.35 * 0.35) {
                spawn.setYaw(current.getYaw());
                spawn.setPitch(current.getPitch());
                hunter.teleport(spawn);
            }
            hunter.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 40, 255, false, false, false));
            if (gameState == GameState.WAITING_FOR_RUNNER) {
                hunter.removePotionEffect(PotionEffectType.BLINDNESS);
            } else if (hunter.getPotionEffect(PotionEffectType.BLINDNESS) == null) {
                applyHeadstartBlindness(hunter);
            }
        }
    }

    public void runnerEliminated(Player player) {
        UUID playerId = player.getUniqueId();
        if (!livingRunners.remove(playerId)) return;
        trackerCompassManager.runnerEliminated(playerId);
        if (matchSettings.runnerDeathMode() == MatchSettings.RunnerDeathMode.BECOME_HUNTER) {
            teams.put(playerId, Team.HUNTER);
            hunterSpawns.put(playerId, worldManager.getCurrentGameWorld().getSpawnLocation());
        } else {
            teams.put(playerId, Team.SPECTATOR);
        }
        if (livingRunners.isEmpty()) endMatch(Team.HUNTER);
    }

    public void hunterEliminated(Player player) {
        livingHunters.remove(player.getUniqueId());
    }

    public void hunterRespawned(Player player) {
        UUID playerId = player.getUniqueId();
        if (teams.get(playerId) == Team.HUNTER && gameState != GameState.ENDING) {
            livingHunters.add(playerId);
            if (gameState == GameState.HEADSTART) applyHeadstartBlindness(player);
        }
    }

    public void playerQuit(Player player) {
        UUID playerId = player.getUniqueId();
        markPlayerDeparted(playerId);
        frozenLocations.remove(playerId);
        if (gameState != GameState.WAITING_FOR_RUNNER && gameState != GameState.HEADSTART
                && gameState != GameState.INGAME && gameState != GameState.PAUSED) return;
        if (!hasPlayer(playerId)) return;
        if (!isLivingParticipant(playerId)) return;
        Team team = teams.get(playerId);
        long now = System.currentTimeMillis();
        int maxRejoins = maxRejoinsPerMatch();
        int cooldownSeconds = reconnectCooldownSeconds();
        long cooldownMillis = TimeUnit.SECONDS.toMillis(cooldownSeconds);
        long lastRejoin = lastRejoinTimestampMs.getOrDefault(playerId, 0L);
        boolean limitReached = rejoinCounts.getOrDefault(playerId, 0) >= maxRejoins;
        boolean cooldownActive = lastRejoin > 0 && now - lastRejoin < cooldownMillis;
        if (limitReached || cooldownActive) {
            String reason = limitReached && cooldownActive
                    ? "rejoin limit of " + maxRejoins + " reached and cooldown active"
                    : limitReached ? "rejoin limit of " + maxRejoins + " reached"
                    : formatCooldownLabel(cooldownSeconds) + " cooldown active";
            forfeitPlayer(playerId, player, true, PREFIX
                    + "<red>You cannot rejoin this match (" + reason + ").</red>");
            return;
        }
        worldManager.markPlayersForReset(List.of(playerId));
        int timeoutSeconds = Math.max(1, plugin.getConfig().getInt("reconnect-timeout-seconds", 60));
        long expiresAt = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(timeoutSeconds);
        reconnectSessions.put(playerId, captureSnapshot(player, team, expiresAt));
        BukkitTask previous = reconnectExpiryTasks.put(playerId, Bukkit.getScheduler().runTaskLater(plugin,
                () -> expireReconnect(playerId), timeoutSeconds * 20L));
        if (previous != null) previous.cancel();
        if (team == Team.SPEEDRUNNER && onlineCount(livingRunners, playerId) == 0
                || team == Team.HUNTER && onlineCount(livingHunters, playerId) == 0) {
            pauseMatch(player, timeoutSeconds);
        }
    }

    public boolean forfeitPlayer(Player player, boolean clearProxySession) {
        return forfeitPlayer(player.getUniqueId(), player, clearProxySession,
                PREFIX + "<red>You left this Manhunt match and cannot rejoin it.</red>");
    }

    public boolean forfeitPlayer(UUID playerId, boolean clearProxySession) {
        return forfeitPlayer(playerId, Bukkit.getPlayer(playerId), clearProxySession, null);
    }

    private boolean forfeitPlayer(UUID playerId, Player player, boolean clearProxySession, String message) {
        requireMainThread();
        if ((gameState != GameState.WAITING_FOR_RUNNER && gameState != GameState.HEADSTART
                && gameState != GameState.INGAME && gameState != GameState.PAUSED)
                || !isLivingParticipant(playerId)) return false;

        Team team = teams.remove(playerId);
        if (team == Team.SPEEDRUNNER) livingRunners.remove(playerId);
        else if (team == Team.HUNTER) livingHunters.remove(playerId);
        else return false;

        tabDepartedPlayers.add(playerId);
        frozenLocations.remove(playerId);
        reconnectSessions.remove(playerId);
        BukkitTask expiry = reconnectExpiryTasks.remove(playerId);
        if (expiry != null) expiry.cancel();
        worldManager.markPlayersForReset(List.of(playerId));
        if (message != null && player != null && player.isOnline()) {
            player.sendMessage(MINI_MESSAGE.deserialize(message));
        }
        if (clearProxySession) plugin.clearProxyReconnectSession(playerId);

        if (livingRunners.isEmpty()) {
            endMatch(Team.HUNTER);
        } else if (livingHunters.isEmpty()) {
            endMatch(Team.SPEEDRUNNER);
        } else if (gameState == GameState.PAUSED
                && onlineCount(livingRunners, null) > 0 && onlineCount(livingHunters, null) > 0) {
            resumeMatch();
        }
        return true;
    }

    public void clearPlayerVisibility(Player player) {
        requireMainThread();
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.equals(player)) viewer.showPlayer(plugin, player);
        }
    }

    public void dragonKilled(EnderDragon dragon) {
        if (dragon.getType() == EntityType.ENDER_DRAGON
                && dragon.getWorld().equals(worldManager.getCurrentEndWorld())
                && gameState != GameState.WAITING && gameState != GameState.STARTING
                && gameState != GameState.PAUSED && gameState != GameState.ENDING) {
            endMatch(Team.SPEEDRUNNER);
        }
    }

    public void shutdown() {
        if (matchTask != null) matchTask.cancel();
        if (resetTask != null) resetTask.cancel();
        if (fireworkTask != null) fireworkTask.cancel();
        reconnectExpiryTasks.values().forEach(BukkitTask::cancel);
        reconnectExpiryTasks.clear();
        trackerCompassManager.clearMatchData();
    }

    private void assignTeams(List<Player> players) {
        int runnerCount = matchSettings.ratio().speedrunnerCount(players.size());
        List<Player> requestedRunners = new ArrayList<>();
        List<Player> requestedHunters = new ArrayList<>();
        List<Player> randomPlayers = new ArrayList<>();
        for (Player player : players) {
            switch (queueManager.roleChoice(player.getUniqueId())) {
                case SPEEDRUNNER -> requestedRunners.add(player);
                case HUNTER -> requestedHunters.add(player);
                case RANDOM -> randomPlayers.add(player);
            }
        }
        Collections.shuffle(requestedRunners);
        Collections.shuffle(randomPlayers);
        Collections.shuffle(requestedHunters);
        List<Player> runners = new ArrayList<>(runnerCount);
        fillSlots(runners, requestedRunners, runnerCount);
        fillSlots(runners, randomPlayers, runnerCount);
        fillSlots(runners, requestedHunters, runnerCount);
        Set<UUID> runnerIds = runners.stream().map(Player::getUniqueId)
                .collect(java.util.stream.Collectors.toSet());
        for (Player player : players) {
            UUID playerId = player.getUniqueId();
            teams.put(playerId, runnerIds.contains(playerId) ? Team.SPEEDRUNNER : Team.HUNTER);
        }
    }

    private void fillSlots(List<Player> target, List<Player> candidates, int targetSize) {
        for (Player candidate : candidates) {
            if (target.size() >= targetSize) return;
            target.add(candidate);
        }
    }

    private void releaseHunters() {
        if (gameState != GameState.WAITING_FOR_RUNNER) return;
        worldManager.beginMatchWorlds();
        matchStartedAt = System.currentTimeMillis();
        if (matchSettings.headstart().seconds() <= 0) {
            releaseIntoIngame();
            return;
        }
        transitionTo(GameState.HEADSTART);
        headstartEndsAt = matchStartedAt + TimeUnit.SECONDS.toMillis(matchSettings.headstart().seconds());
        for (Player hunter : onlinePlayers(livingHunters)) applyHeadstartBlindness(hunter);
        enforceHunterFreeze();
        sendHeadstartCountdown(matchSettings.headstart().seconds());
        broadcast("<yellow>Speedrunner headstart: <white>" + matchSettings.headstart().seconds()
                + " seconds</white>. Hunters are released when it ends.</yellow>");
    }

    private Map<UUID, Location> createSpawnFormation(List<Player> players, World world) {
        Location center = worldManager.getSafeSpawnLocation(world);
        List<Player> runners = players.stream()
                .filter(player -> teams.get(player.getUniqueId()) == Team.SPEEDRUNNER)
                .toList();
        List<Player> hunters = players.stream()
                .filter(player -> teams.get(player.getUniqueId()) == Team.HUNTER)
                .toList();
        List<Location> occupied = new ArrayList<>();
        Map<UUID, Location> locations = new HashMap<>();

        double runnerRadius = runners.size() <= 1 ? 0
                : Math.max(0.75, 1.5 / (2.0 * Math.sin(Math.PI / runners.size())));
        for (int index = 0; index < runners.size(); index++) {
            double angle = -Math.PI / 2.0 + 2.0 * Math.PI * index / runners.size();
            double x = center.getX() + Math.cos(angle) * runnerRadius;
            double z = center.getZ() + Math.sin(angle) * runnerRadius;
            Location spawn = worldManager.findSafeSurfaceLocation(world, x, z, occupied);
            locations.put(runners.get(index).getUniqueId(), spawn);
            occupied.add(spawn);
        }

        Location runnerCenter = runners.isEmpty() ? center.clone()
                : locations.get(runners.get(0).getUniqueId()).clone();
        for (int index = 0; index < hunters.size(); index++) {
            double angle = 2.0 * Math.PI * index / hunters.size();
            double x = runnerCenter.getX() + 2.5 * Math.cos(angle);
            double z = runnerCenter.getZ() + 2.5 * Math.sin(angle);
            Location spawn = worldManager.findHunterSpawnLocation(world, x, z, runnerCenter);
            Location hunterEyes = spawn.clone().add(0, 1.62, 0);
            Location runnerEyes = runnerCenter.clone().add(0, 1.62, 0);
            spawn.setDirection(runnerEyes.toVector().subtract(hunterEyes.toVector()));
            locations.put(hunters.get(index).getUniqueId(), spawn);
        }
        return locations;
    }

    private void applyHeadstartBlindness(Player hunter) {
        long remainingMillis = headstartEndsAt - System.currentTimeMillis();
        int durationTicks = (int) Math.max(1, (remainingMillis + 49L) / 50L);
        if (remainingMillis > 0) {
            hunter.addPotionEffect(new PotionEffect(
                    PotionEffectType.BLINDNESS, durationTicks, 0, false, false, false));
        }
    }

    private void releaseIntoIngame() {
        transitionTo(GameState.INGAME);
        headstartEndsAt = 0;
        for (UUID hunterId : livingHunters) {
            Player hunter = Bukkit.getPlayer(hunterId);
            if (hunter == null) continue;
            hunter.removePotionEffect(PotionEffectType.SLOWNESS);
            hunter.removePotionEffect(PotionEffectType.BLINDNESS);
        }
        for (Player player : participantsOnline()) {
            player.playSound(player.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 0.8f, 1.0f);
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
            player.sendActionBar(MINI_MESSAGE.deserialize("<green>The Hunters are released!</green>"));
        }
        broadcast("<green>Hunters are released. The match is in progress!</green>");
    }

    private void tickMatch() {
        if (gameState == GameState.PAUSED) {
            tickPause();
            return;
        }
        if (gameState == GameState.WAITING_FOR_RUNNER) {
            enforceHunterFreeze();
            return;
        }
        if (gameState != GameState.HEADSTART) return;
        enforceHunterFreeze();
        long remainingMillis = headstartEndsAt - System.currentTimeMillis();
        int secondsRemaining = (int) Math.max(0,
                (remainingMillis + 999L) / 1000L);
        if (secondsRemaining <= 0) {
            releaseIntoIngame();
            return;
        }
        sendHeadstartCountdown(secondsRemaining);
    }

    private void sendHeadstartCountdown(int secondsRemaining) {
        Component hunterMessage = MINI_MESSAGE.deserialize("<red>⏳ HEADSTART: <yellow>Released in <white>"
                + secondsRemaining + "s</white>!</yellow></red>");
        Component runnerMessage = MINI_MESSAGE.deserialize("<green>⚡ LEAD: <yellow>"
                + secondsRemaining + "s until the Hunters start!</yellow></green>");
        for (Player hunter : onlinePlayers(livingHunters)) {
            hunter.sendActionBar(hunterMessage);
            if (secondsRemaining <= 5) {
                hunter.playSound(hunter.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, 0.6f, 1.8f);
            }
        }
        for (Player runner : onlinePlayers(livingRunners)) runner.sendActionBar(runnerMessage);
    }

    private void tickPause() {
        long remaining = reconnectSessions.values().stream()
                .mapToLong(ReconnectSnapshot::expiresAt)
                .min().orElse(System.currentTimeMillis());
        long remainingMillis = Math.max(0, remaining - System.currentTimeMillis());
        int secondsRemaining = (int) ((remainingMillis + 999L) / 1000L);
        Component message = MINI_MESSAGE.deserialize("<gold>⏸ MATCH PAUSED: <yellow>Waiting for reconnect ("
                + secondsRemaining + "s)...</yellow></gold>");
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.sendActionBar(message);
        }
    }

    private void pauseMatch(Player departingPlayer, int timeoutSeconds) {
        if (gameState == GameState.PAUSED || gameState == GameState.ENDING) return;
        pausedFromState = gameState;
        transitionTo(GameState.PAUSED);
        pausedAt = System.currentTimeMillis();
        worldManager.setMatchDaylightCycle(false);
        frozenLocations.clear();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getUniqueId().equals(departingPlayer.getUniqueId())) continue;
            frozenLocations.put(player.getUniqueId(), player.getLocation().clone());
        }
        Component announcement = MINI_MESSAGE.deserialize(PREFIX + "<gold>⏸ MATCH PAUSED: <yellow>"
                + MINI_MESSAGE.escapeTags(departingPlayer.getName()) + " left the game! <white>"
                + timeoutSeconds + " seconds</white> to rejoin with <aqua>/rejoin</aqua> or "
                + "<aqua>/reconnect</aqua>.</yellow></gold>");
        for (Player player : participantsOnline()) {
            if (!player.getUniqueId().equals(departingPlayer.getUniqueId())) player.sendMessage(announcement);
        }
        tickPause();
    }

    private void resumeMatch() {
        if (gameState != GameState.PAUSED) return;
        long pauseDuration = System.currentTimeMillis() - pausedAt;
        if (matchStartedAt > 0) matchStartedAt += pauseDuration;
        if (headstartEndsAt > 0) headstartEndsAt += pauseDuration;
        transitionTo(pausedFromState == null ? GameState.INGAME : pausedFromState);
        if (gameState == GameState.HEADSTART || gameState == GameState.INGAME) {
            worldManager.setMatchDaylightCycle(true);
        }
        pausedAt = 0;
        pausedFromState = null;
        frozenLocations.clear();
        broadcast("<green>The match has resumed.</green>");
    }

    private void endMatch(Team winningTeam) {
        if (gameState == GameState.WAITING || gameState == GameState.STARTING || gameState == GameState.ENDING) return;
        transitionTo(GameState.ENDING);
        matchEndedAt = System.currentTimeMillis();
        if (matchTask != null) {
            matchTask.cancel();
            matchTask = null;
        }
        for (Player player : livingPlayers()) {
            player.removePotionEffect(PotionEffectType.SLOWNESS);
            player.removePotionEffect(PotionEffectType.BLINDNESS);
        }
        cancelReconnectSessions();

        List<UUID> winners = teams.entrySet().stream()
                .filter(entry -> entry.getValue() == winningTeam)
                .map(Map.Entry::getKey)
                .toList();
        announceWinner(winningTeam, winners);
        for (UUID winner : winners) {
            String username = playerNames.getOrDefault(winner, winner.toString());
            database.incrementManhuntScore(winner, username).whenComplete((ignored, failure) -> {
                if (failure != null) plugin.getLogger().log(Level.WARNING,
                        "Could not update the Manhunt leaderboard for " + username + ".", failure);
            });
        }
        startPodiumCeremony(winners);
        resetTask = Bukkit.getScheduler().runTaskLater(plugin, this::resetAfterMatch, ROUND_CLEANUP_TICKS);
    }

    private void startPodiumCeremony(List<UUID> winners) {
        World podium = worldManager.getPodiumWorld();
        removePodiumMannequins(podium);
        Location viewerSpawn = worldManager.getPodiumViewerSpawn();
        List<Player> onlinePlayers = List.copyOf(Bukkit.getOnlinePlayers());
        podiumFrozenLocations.clear();
        for (Player viewer : onlinePlayers) {
            if (!viewer.teleport(viewerSpawn)) {
                plugin.getLogger().warning("Could not move " + viewer.getName() + " to the Manhunt podium.");
                continue;
            }
            preparePodiumViewer(viewer);
        }
        for (Player viewer : onlinePlayers) {
            if (!viewer.getWorld().equals(podium)) continue;
            viewer.playSound(viewer.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1.0f);
            viewer.playSound(viewer.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.2f);
            viewer.playSound(viewer.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 0.8f, 1.0f);
        }

        List<UUID> sortedWinners = winners.stream()
                .sorted(java.util.Comparator.comparing(
                        id -> playerNames.getOrDefault(id, id.toString()), String.CASE_INSENSITIVE_ORDER))
                .toList();
        List<Location> podiumPositions = new ArrayList<>(worldManager.getPodiumPositions());
        while (podiumPositions.size() < sortedWinners.size()) {
            int index = podiumPositions.size() - 7;
            double x = index % 7 - 3 + 0.5;
            double z = 14.5 + index / 7 * 2.0;
            Location extra = new Location(podium, x, 64.0, z, 180f, 0f);
            podium.getBlockAt(extra.getBlockX(), extra.getBlockY() - 1, extra.getBlockZ())
                    .setType(org.bukkit.Material.COPPER_BLOCK, false);
            podium.getBlockAt(extra.getBlockX(), extra.getBlockY(), extra.getBlockZ())
                    .setType(org.bukkit.Material.AIR, false);
            podium.getBlockAt(extra.getBlockX(), extra.getBlockY() + 1, extra.getBlockZ())
                    .setType(org.bukkit.Material.AIR, false);
            podiumPositions.add(extra);
        }
        for (int index = 0; index < sortedWinners.size(); index++) {
            UUID winnerId = sortedWinners.get(index);
            String name = playerNames.getOrDefault(winnerId, winnerId.toString());
            Location position = podiumPositions.get(index).clone();
            position.setYaw(180f);
            Mannequin mannequin = (Mannequin) podium.spawnEntity(position, EntityType.MANNEQUIN);
            mannequin.setImmovable(true);
            mannequin.setInvulnerable(true);
            mannequin.customName(null);
            mannequin.setCustomNameVisible(false);
            TextDisplay label = podium.spawn(position.clone().add(0, 2.15, 0), TextDisplay.class);
            label.setBillboard(Display.Billboard.CENTER);
            label.setSeeThrough(false);
            label.setShadowed(true);
            label.text(Component.text(name));
            loadWinnerProfile(mannequin, winnerId, name);
        }
        if (fireworkTask != null) fireworkTask.cancel();
        fireworkTask = Bukkit.getScheduler().runTaskTimer(plugin, this::launchPodiumFirework, 0L, 15L);
    }

    private void loadWinnerProfile(Mannequin mannequin, UUID winnerId, String name) {
        var profile = Bukkit.createProfile(winnerId, name);
        mannequin.setProfile(ResolvableProfile.resolvableProfile(profile));
        profile.update().whenComplete((updated, failure) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (!plugin.isEnabled() || !mannequin.isValid()) return;
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING, "Could not load the Manhunt winner skin for " + name + ".", failure);
                return;
            }
            mannequin.setProfile(ResolvableProfile.resolvableProfile(updated));
        }));
    }

    private void launchPodiumFirework() {
        if (gameState != GameState.ENDING) return;
        World podium = worldManager.getPodiumWorld();
        int side = ThreadLocalRandom.current().nextInt(3) - 1;
        Location launch = new Location(podium, side * 3.0 + 0.5, 65.0, 13.5);
        Firework firework = (Firework) podium.spawnEntity(launch, EntityType.FIREWORK_ROCKET);
        FireworkMeta meta = firework.getFireworkMeta();
        meta.setPower(ThreadLocalRandom.current().nextInt(1, 3));
        meta.addEffect(FireworkEffect.builder().with(FireworkEffect.Type.BALL_LARGE)
                .withColor(Color.fromRGB(224, 60, 224), Color.fromRGB(255, 85, 255), Color.fromRGB(255, 215, 0))
                .withFade(Color.WHITE).trail(true).build());
        meta.addEffect(FireworkEffect.builder().with(FireworkEffect.Type.STAR)
                .withColor(Color.fromRGB(224, 60, 224), Color.fromRGB(255, 85, 255), Color.fromRGB(255, 215, 0))
                .flicker(true).build());
        firework.setFireworkMeta(meta);
        firework.setSilent(true);
    }

    private void removePodiumMannequins(World podium) {
        for (Mannequin mannequin : podium.getEntitiesByClass(Mannequin.class)) mannequin.remove();
        for (TextDisplay display : podium.getEntitiesByClass(TextDisplay.class)) display.remove();
    }

    private void announceWinner(Team winningTeam, List<UUID> winners) {
        String teamName = winningTeam == Team.SPEEDRUNNER ? "Speedrunners" : "Hunters";
        String winnerNames = winners.stream().map(playerNames::get)
                .filter(java.util.Objects::nonNull)
                .map(MINI_MESSAGE::escapeTags)
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .collect(java.util.stream.Collectors.joining(", "));
        if (winnerNames.isEmpty()) winnerNames = "No players";
        Component replayButton = MINI_MESSAGE.deserialize(
                        "<gray>[<aqua>Watch replay</aqua> <dark_gray>(Coming soon)</dark_gray>]</gray>")
                .clickEvent(ClickEvent.suggestCommand("/mh replay"));
        Component summary = MINI_MESSAGE.deserialize(PREFIX + "<gold>" + teamName + " win!</gold> "
                        + "<gray>Players: <white>" + winnerNames + "</white> ┃ "
                        + "Match duration: <white>" + timePlaceholder() + "</white> ")
                .append(replayButton);
        for (Player player : Bukkit.getOnlinePlayers()) player.sendMessage(summary);
    }

    private void resetAfterMatch() {
        resetTask = null;
        if (fireworkTask != null) {
            fireworkTask.cancel();
            fireworkTask = null;
        }
        removePodiumMannequins(worldManager.getPodiumWorld());
        List<Player> onlinePlayers = List.copyOf(Bukkit.getOnlinePlayers());
        for (Player viewer : onlinePlayers) {
            viewer.removePotionEffect(PotionEffectType.INVISIBILITY);
            for (Player other : onlinePlayers) {
                if (!viewer.equals(other)) viewer.showPlayer(plugin, other);
            }
        }
        podiumFrozenLocations.clear();
        try {
            worldManager.teleportPlayersToWaitingLobby();
        } catch (RuntimeException failure) {
            plugin.getLogger().log(Level.SEVERE, "Could not return players from the Manhunt podium.", failure);
            resetTask = Bukkit.getScheduler().runTaskLater(plugin, this::resetAfterMatch, 20L);
            return;
        }
        for (Player viewer : onlinePlayers) {
            viewer.setFlying(false);
            viewer.setAllowFlight(false);
        }
        worldManager.markPlayersForReset(teams.keySet());
        worldManager.resetGameWorlds().whenComplete((world, failure) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (failure != null) {
                plugin.getLogger().log(Level.SEVERE, "Could not reset the Manhunt worlds after the match.", failure);
                return;
            }
            clearMatchData();
            trackerCompassManager.clearMatchData();
            matchSettings = new MatchSettings();
            matchStartedAt = 0;
            matchEndedAt = 0;
            headstartEndsAt = 0;
            pausedAt = 0;
            pausedFromState = null;
            transitionTo(GameState.WAITING);
            queueManager.matchReset();
        }));
    }

    private ReconnectSnapshot captureSnapshot(Player player, Team team, long expiresAt) {
        PlayerInventory inventory = player.getInventory();
        return new ReconnectSnapshot(team, player.getLocation().clone(),
                cloneItems(inventory.getStorageContents()), cloneItems(inventory.getArmorContents()),
                inventory.getItemInOffHand() == null ? null : inventory.getItemInOffHand().clone(),
                inventory.getHeldItemSlot(), player.getGameMode(), player.getExp(), player.getLevel(), player.getTotalExperience(),
                player.getHealth(), player.getFoodLevel(), player.getSaturation(), player.getExhaustion(),
                List.copyOf(player.getActivePotionEffects()), expiresAt);
    }

    private void restoreSnapshot(Player player, ReconnectSnapshot snapshot) {
        PlayerInventory inventory = player.getInventory();
        inventory.setStorageContents(cloneItems(snapshot.storage()));
        inventory.setArmorContents(cloneItems(snapshot.armor()));
        inventory.setItemInOffHand(snapshot.offhand() == null ? null : snapshot.offhand().clone());
        inventory.setHeldItemSlot(snapshot.heldItemSlot());
        player.setGameMode(snapshot.gameMode());
        player.setExp(snapshot.exp());
        player.setLevel(snapshot.level());
        player.setTotalExperience(snapshot.totalExperience());
        var maxHealth = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
        double health = maxHealth == null ? snapshot.health() : Math.min(snapshot.health(), maxHealth.getValue());
        player.setHealth(Math.max(1.0, health));
        player.setFoodLevel(snapshot.foodLevel());
        player.setSaturation(snapshot.saturation());
        player.setExhaustion(snapshot.exhaustion());
        for (PotionEffect effect : List.copyOf(player.getActivePotionEffects())) {
            player.removePotionEffect(effect.getType());
        }
        snapshot.effects().forEach(player::addPotionEffect);
    }

    private ItemStack[] cloneItems(ItemStack[] items) {
        ItemStack[] copy = new ItemStack[items.length];
        for (int index = 0; index < items.length; index++) {
            copy[index] = items[index] == null ? null : items[index].clone();
        }
        return copy;
    }

    private void expireReconnect(UUID playerId) {
        ReconnectSnapshot snapshot = reconnectSessions.remove(playerId);
        BukkitTask task = reconnectExpiryTasks.remove(playerId);
        if (task != null) task.cancel();
        if (snapshot == null) return;
        plugin.clearProxyReconnectSession(playerId);
        if (gameState == GameState.ENDING) return;
        if (snapshot.team() == Team.SPEEDRUNNER) {
            livingRunners.remove(playerId);
            trackerCompassManager.runnerEliminated(playerId);
            if (livingRunners.isEmpty()) {
                endMatch(Team.HUNTER);
                return;
            }
        } else if (snapshot.team() == Team.HUNTER) {
            livingHunters.remove(playerId);
            if (livingHunters.isEmpty() && !livingRunners.isEmpty()) {
                endMatch(Team.SPEEDRUNNER);
                return;
            }
        }
        if (gameState == GameState.PAUSED
                && onlineCount(livingRunners, null) > 0 && onlineCount(livingHunters, null) > 0) {
            resumeMatch();
        }
    }

    private int onlineCount(Set<UUID> playerIds, UUID excluded) {
        int count = 0;
        for (UUID playerId : playerIds) {
            if (playerId.equals(excluded)) continue;
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) count++;
        }
        return count;
    }

    private List<Player> participantsOnline() {
        List<Player> players = new ArrayList<>();
        for (UUID playerId : teams.keySet()) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) players.add(player);
        }
        return List.copyOf(players);
    }

    private void cancelReconnectSessions() {
        reconnectExpiryTasks.values().forEach(BukkitTask::cancel);
        reconnectExpiryTasks.clear();
        reconnectSessions.clear();
    }

    private List<Player> onlinePlayers(Set<UUID> playerIds) {
        List<Player> players = new ArrayList<>();
        for (UUID playerId : playerIds) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) players.add(player);
        }
        return List.copyOf(players);
    }

    private void clearMatchData() {
        cancelReconnectSessions();
        teams.clear();
        playerNames.clear();
        rejoinCounts.clear();
        lastRejoinTimestampMs.clear();
        tabDepartedPlayers.clear();
        runnerSpawns.clear();
        hunterSpawns.clear();
        livingRunners.clear();
        livingHunters.clear();
        frozenLocations.clear();
        podiumFrozenLocations.clear();
    }

    private void broadcast(String message) {
        Component component = MINI_MESSAGE.deserialize(PREFIX + message);
        for (Player player : Bukkit.getOnlinePlayers()) player.sendMessage(component);
    }

    private void transitionTo(GameState state) {
        if (gameState == state) return;
        gameState = state;
        stateEnteredAtMillis = System.currentTimeMillis();
        stateChangeListener.accept(state);
    }

    private void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Match state must be changed on the main thread.");
    }

    private record ReconnectSnapshot(Team team, Location location, ItemStack[] storage, ItemStack[] armor,
                                     ItemStack offhand, int heldItemSlot, GameMode gameMode, float exp, int level,
                                     int totalExperience, double health, int foodLevel, float saturation,
                                     float exhaustion, List<PotionEffect> effects, long expiresAt) { }
}
