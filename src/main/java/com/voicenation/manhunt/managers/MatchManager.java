package com.voicenation.manhunt.managers;

import com.voicenation.manhunt.VoiceNationManhunt;
import com.voicenation.manhunt.WorldManager;
import com.voicenation.manhunt.database.DatabaseManager;
import com.voicenation.manhunt.managers.LobbyQueueManager.RoleChoice;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.EnderDragon;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

public final class MatchManager {
    public enum GameState { WAITING, STARTING, WAITING_FOR_RUNNER, HEADSTART, INGAME, ENDING }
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
    private final Set<UUID> livingRunners = ConcurrentHashMap.newKeySet();
    private final Set<UUID> livingHunters = ConcurrentHashMap.newKeySet();

    private volatile GameState gameState = GameState.WAITING;
    private MatchSettings matchSettings = new MatchSettings();
    private long matchStartedAt;
    private long matchEndedAt;
    private long headstartEndsAt;
    private BukkitTask matchTask;
    private BukkitTask resetTask;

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

    public MatchSettings matchSettings() {
        return matchSettings;
    }

    public TrackerCompassManager trackerCompassManager() {
        return trackerCompassManager;
    }

    public void countdownStarted() {
        requireMainThread();
        if (gameState == GameState.WAITING) gameState = GameState.STARTING;
    }

    public void countdownCancelled() {
        requireMainThread();
        if (gameState == GameState.STARTING) gameState = GameState.WAITING;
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
            gameState = GameState.WAITING;
            return false;
        }

        this.matchSettings = settings;
        clearMatchData();
        trackerCompassManager.clearMatchData();
        assignTeams(players);
        Map<UUID, Location> spawnLocations = createSpawnFormation(players, gameWorld);
        worldManager.markPlayersForReset(players.stream().map(Player::getUniqueId).toList());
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
        } catch (RuntimeException failure) {
            clearMatchData();
            gameState = GameState.WAITING;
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
        gameState = GameState.WAITING_FOR_RUNNER;
        enforceHunterFreeze();
        matchStartedAt = 0;
        matchEndedAt = 0;
        headstartEndsAt = 0;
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
        if (isSpectator(playerId)) return "3";
        Team team = teams.get(playerId);
        if (team == Team.SPEEDRUNNER) return "1";
        if (team == Team.HUNTER) return "2";
        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.getGameMode() == GameMode.SPECTATOR) return "3";
        return "4";
    }

    public String timePlaceholder() {
        if (matchStartedAt == 0) return "00:00";
        long end = matchEndedAt == 0 ? System.currentTimeMillis() : matchEndedAt;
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
        if (gameState == GameState.WAITING || gameState == GameState.STARTING || gameState == GameState.ENDING) return;
        UUID playerId = player.getUniqueId();
        boolean runnerLeft = livingRunners.remove(playerId);
        boolean hunterLeft = livingHunters.remove(playerId);
        if (runnerLeft) trackerCompassManager.runnerEliminated(playerId);
        if (runnerLeft && livingRunners.isEmpty()) endMatch(Team.HUNTER);
        else if (hunterLeft && livingHunters.isEmpty() && !livingRunners.isEmpty()) endMatch(Team.SPEEDRUNNER);
    }

    public void dragonKilled(EnderDragon dragon) {
        if (dragon.getType() == EntityType.ENDER_DRAGON
                && dragon.getWorld().equals(worldManager.getCurrentEndWorld())
                && gameState != GameState.WAITING && gameState != GameState.STARTING
                && gameState != GameState.ENDING) {
            endMatch(Team.SPEEDRUNNER);
        }
    }

    public void shutdown() {
        if (matchTask != null) matchTask.cancel();
        if (resetTask != null) resetTask.cancel();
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
        gameState = GameState.HEADSTART;
        headstartEndsAt = matchStartedAt + TimeUnit.SECONDS.toMillis(matchSettings.headstart().seconds());
        for (Player hunter : onlinePlayers(livingHunters)) applyHeadstartBlindness(hunter);
        enforceHunterFreeze();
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

        Location runnerCenter = averageLocation(world, runners, locations, center);
        for (int index = 0; index < hunters.size(); index++) {
            double angle = 2.0 * Math.PI * index / hunters.size();
            double x = runnerCenter.getX() + 5.0 * Math.cos(angle);
            double z = runnerCenter.getZ() + 5.0 * Math.sin(angle);
            Location spawn = worldManager.findSafeSurfaceLocation(world, x, z, occupied);
            spawn.setDirection(runnerCenter.toVector().subtract(spawn.toVector()));
            locations.put(hunters.get(index).getUniqueId(), spawn);
            occupied.add(spawn);
        }
        return locations;
    }

    private Location averageLocation(World world, List<Player> runners,
                                     Map<UUID, Location> spawnLocations, Location fallback) {
        if (runners.isEmpty()) return fallback.clone();
        double x = 0;
        double y = 0;
        double z = 0;
        for (Player runner : runners) {
            Location location = spawnLocations.get(runner.getUniqueId());
            x += location.getX();
            y += location.getY();
            z += location.getZ();
        }
        return new Location(world, x / runners.size(), y / runners.size(), z / runners.size());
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
        gameState = GameState.INGAME;
        headstartEndsAt = 0;
        for (UUID hunterId : livingHunters) {
            Player hunter = Bukkit.getPlayer(hunterId);
            if (hunter == null) continue;
            hunter.removePotionEffect(PotionEffectType.SLOWNESS);
            hunter.removePotionEffect(PotionEffectType.BLINDNESS);
        }
        broadcast("<green>Hunters are released. The match is in progress!</green>");
    }

    private void tickMatch() {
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
        Component countdown = MINI_MESSAGE.deserialize("<yellow>Hunters released in <white>"
                + secondsRemaining + "s</white></yellow>");
        for (UUID hunterId : livingHunters) {
            Player hunter = Bukkit.getPlayer(hunterId);
            if (hunter != null) hunter.sendActionBar(countdown);
        }
    }

    private void endMatch(Team winningTeam) {
        if (gameState == GameState.WAITING || gameState == GameState.STARTING || gameState == GameState.ENDING) return;
        gameState = GameState.ENDING;
        matchEndedAt = System.currentTimeMillis();
        if (matchTask != null) {
            matchTask.cancel();
            matchTask = null;
        }
        for (Player player : livingPlayers()) {
            player.removePotionEffect(PotionEffectType.SLOWNESS);
            player.removePotionEffect(PotionEffectType.BLINDNESS);
        }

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
        resetTask = Bukkit.getScheduler().runTaskLater(plugin, this::resetAfterMatch, ROUND_CLEANUP_TICKS);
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
            gameState = GameState.WAITING;
            queueManager.matchReset();
        }));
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
        teams.clear();
        playerNames.clear();
        runnerSpawns.clear();
        hunterSpawns.clear();
        livingRunners.clear();
        livingHunters.clear();
    }

    private void broadcast(String message) {
        Component component = MINI_MESSAGE.deserialize(PREFIX + message);
        for (Player player : Bukkit.getOnlinePlayers()) player.sendMessage(component);
    }

    private void requireMainThread() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Match state must be changed on the main thread.");
    }
}
