package com.voicenation.manhunt;

import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.attribute.Attribute;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.stream.Stream;
import java.util.concurrent.ConcurrentHashMap;

public final class WorldManager implements Listener {
    private static final double MIN_SPAWN_SEPARATION = 1.5;
    private static final String MATCH_PREFIX = "manhunt_";
    private static final String WAITING_LOBBY = "waiting_lobby";
    private static final String PODIUM_WORLD = "podium_world";
    private static final String WORLD_NAME_PATTERN = "[A-Za-z0-9_-]+";
    private static final List<String> LEGACY_WORLDS = List.of("world", "world_nether", "world_the_end");
    private static final List<String> PROTECTED_WORLDS =
            List.of("world", "world_nether", "world_the_end", WAITING_LOBBY, PODIUM_WORLD,
                    "waiting_lobby_nether", "waiting_lobby_the_end");
    private static final List<String> WAITING_LOBBY_DIMENSION_WORLDS =
            List.of("waiting_lobby_nether", "waiting_lobby_the_end");
    private static final Set<String> SYSTEM_DIRECTORIES = Set.of(
            "cache", "config", "libraries", "logs", "plugins", "versions", "bundler", "crash-reports");

    private final JavaPlugin plugin;
    private final Path worldContainer;
    private final File pendingResetFile;
    private final AtomicLong lastMatchId = new AtomicLong();
    private final AtomicBoolean resetInProgress = new AtomicBoolean();
    private Consumer<UUID> playerProgressResetListener = ignored -> {};
    private final Set<String> deletingWorlds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<UUID> pendingResetUuids = ConcurrentHashMap.newKeySet();
    private World waitingLobby;
    private World podiumWorld;
    private volatile World currentGameWorld;
    private volatile World currentNetherWorld;
    private volatile World currentEndWorld;
    private CompletableFuture<World> initialization;

    public WorldManager(JavaPlugin plugin) {
        this.plugin = plugin;
        worldContainer = plugin.getServer().getWorldContainer().toPath().toAbsolutePath().normalize();
        pendingResetFile = plugin.getDataFolder().toPath().resolve("pending-resets.yml").toFile();
        loadPendingResetUuids();
    }

    public void setPlayerProgressResetListener(Consumer<UUID> listener) {
        playerProgressResetListener = java.util.Objects.requireNonNull(listener, "listener");
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    public CompletableFuture<World> initialize() {
        if (initialization != null) return initialization;
        try {
            waitingLobby = loadWaitingLobby();
            podiumWorld = loadPodiumWorld();
            unloadWaitingLobbyDimensions();
            teleportAndUnloadOrphanedGameWorlds();
            List<String> unloadedLegacyWorlds = LEGACY_WORLDS.stream()
                    .filter(name -> Bukkit.getWorld(name) == null)
                    .toList();
            CompletableFuture<Void> cleanup = CompletableFuture.runAsync(() -> {
                deleteAllOldGameWorldFolders();
                deleteEmptyLegacyWorldFolders(unloadedLegacyWorlds);
                deleteWaitingLobbyDimensionFolders();
            });
            initialization = cleanup.thenCompose(ignored -> onMainThread(this::createMatchGeneration));
        } catch (RuntimeException exception) {
            initialization = CompletableFuture.failedFuture(exception);
        }
        return initialization;
    }

    public World getCurrentGameWorld() {
        return currentGameWorld;
    }

    public World getCurrentNetherWorld() {
        return currentNetherWorld;
    }

    public World getCurrentEndWorld() {
        return currentEndWorld;
    }

    public boolean isGameWorld(World world) {
        return world != null && (world.equals(currentGameWorld)
                || world.equals(currentNetherWorld) || world.equals(currentEndWorld));
    }

    public void resetPlayerProgress(Player player) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Player progress must be reset on the main thread.");
        }
        if (player == null) throw new IllegalArgumentException("A player is required.");

        player.setStatistic(Statistic.TIME_SINCE_DEATH, 0);
        for (Statistic statistic : Statistic.values()) {
            switch (statistic.getType()) {
                case UNTYPED -> {
                    if (statistic != Statistic.PLAY_ONE_MINUTE
                            && statistic != Statistic.TOTAL_WORLD_TIME
                            && statistic != Statistic.TIME_SINCE_REST) {
                        player.setStatistic(statistic, 0);
                    }
                }
                case ITEM -> {
                    for (Material material : Material.values()) {
                        if (material.isItem() && !material.isLegacy()
                                && player.getStatistic(statistic, material) > 0) {
                            player.setStatistic(statistic, material, 0);
                        }
                    }
                }
                case BLOCK -> {
                    for (Material material : Material.values()) {
                        if (material.isBlock() && !material.isLegacy()
                                && player.getStatistic(statistic, material) > 0) {
                            player.setStatistic(statistic, material, 0);
                        }
                    }
                }
                case ENTITY -> {
                    for (EntityType type : EntityType.values()) {
                        if (type.isAlive() && player.getStatistic(statistic, type) > 0) {
                            player.setStatistic(statistic, type, 0);
                        }
                    }
                }
            }
        }

        var advancements = Bukkit.advancementIterator();
        while (advancements.hasNext()) {
            AdvancementProgress progress = player.getAdvancementProgress(advancements.next());
            for (String criterion : List.copyOf(progress.getAwardedCriteria())) {
                progress.revokeCriteria(criterion);
            }
        }

        player.undiscoverRecipes(List.copyOf(player.getDiscoveredRecipes()));
        player.getInventory().clear();
        player.getInventory().setArmorContents(null);
        player.getInventory().setItemInOffHand(null);
        player.setItemOnCursor(null);
        player.getEnderChest().clear();
        for (Material material : List.of(Material.ENDER_PEARL, Material.SHIELD, Material.CHORUS_FRUIT,
                Material.WIND_CHARGE, Material.GOLDEN_APPLE, Material.ENCHANTED_GOLDEN_APPLE)) {
            player.setCooldown(material, 0);
        }
        for (PotionEffect effect : List.copyOf(player.getActivePotionEffects())) {
            player.removePotionEffect(effect.getType());
        }
        player.setAbsorptionAmount(0.0);
        player.setFireTicks(0);
        player.setFreezeTicks(0);
        player.setRemainingAir(player.getMaximumAir());
        player.setArrowsInBody(0);
        player.setBeeStingerCooldown(0);
        player.setExp(0f);
        player.setLevel(0);
        player.setTotalExperience(0);
        var maxHealth = player.getAttribute(Attribute.MAX_HEALTH);
        player.setHealth(maxHealth == null ? player.getMaxHealth() : maxHealth.getValue());
        player.setFoodLevel(20);
        player.setSaturation(5f);
        player.setExhaustion(0f);
        player.setFallDistance(0f);
        player.setNoDamageTicks(0);
        player.setPortalCooldown(0);
        player.setRespawnLocation(null, true);
        player.leaveVehicle();
        player.eject();
        player.releaseLeftShoulderEntity();
        player.releaseRightShoulderEntity();
        UUID playerId = player.getUniqueId();
        if (pendingResetUuids.remove(playerId)) {
            try {
                persistPendingResetUuids();
            } catch (RuntimeException failure) {
                pendingResetUuids.add(playerId);
                throw failure;
            }
        }
        playerProgressResetListener.accept(playerId);
    }

    public void resetPendingPlayerProgress(Player player) {
        if (pendingResetUuids.contains(player.getUniqueId())) resetPlayerProgress(player);
    }

    public void markPlayersForReset(Collection<UUID> playerIds) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Player reset tracking must be updated on the main thread.");
        }
        List<UUID> added = new ArrayList<>();
        for (UUID playerId : playerIds) {
            if (pendingResetUuids.add(playerId)) added.add(playerId);
        }
        try {
            persistPendingResetUuids();
        } catch (RuntimeException failure) {
            pendingResetUuids.removeAll(added);
            throw failure;
        }
    }

    private void loadPendingResetUuids() {
        if (!pendingResetFile.isFile()) return;
        YamlConfiguration configuration = YamlConfiguration.loadConfiguration(pendingResetFile);
        for (String value : configuration.getStringList("pending-uuids")) {
            try {
                pendingResetUuids.add(UUID.fromString(value));
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().warning("Ignoring invalid UUID in pending-resets.yml: " + value);
            }
        }
    }

    private void persistPendingResetUuids() {
        YamlConfiguration configuration = new YamlConfiguration();
        configuration.set("pending-uuids", pendingResetUuids.stream()
                .map(UUID::toString).sorted().toList());
        Path target = pendingResetFile.toPath();
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            configuration.save(temporary.toFile());
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException | FileAlreadyExistsException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanupFailure) {
                exception.addSuppressed(cleanupFailure);
            }
            throw new UncheckedIOException("Could not persist pending Manhunt player resets.", exception);
        }
    }

    public void beginMatchWorlds() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Match worlds must be reset on the main thread.");
        }
        for (World world : new World[] {currentGameWorld, currentNetherWorld, currentEndWorld}) {
            if (world == null) continue;
            resetOverworldClockAndWeather(world, 0L, true);
            world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, true);
            world.setGameRule(GameRule.DO_WEATHER_CYCLE, true);
        }
    }

    public void setMatchDaylightCycle(boolean enabled) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Match world rules must be updated on the main thread.");
        }
        for (World world : new World[] {currentGameWorld, currentNetherWorld, currentEndWorld}) {
            if (world != null) world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, enabled);
        }
    }

    public void teleportPlayersToWaitingLobby() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Players must be teleported on the main thread.");
        }
        Location destination = getWaitingLobbySpawn();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.teleport(destination)) {
                throw new IllegalStateException("Could not return " + player.getName() + " to waiting_lobby.");
            }
        }
    }

    public World getWaitingLobby() {
        if (waitingLobby == null) throw new IllegalStateException("The waiting lobby is not loaded yet.");
        return waitingLobby;
    }

    public World getPodiumWorld() {
        if (podiumWorld == null) throw new IllegalStateException("The podium world is not loaded yet.");
        return podiumWorld;
    }

    public boolean isPodiumWorld(World world) {
        return world != null && world.equals(podiumWorld);
    }

    public Location getPodiumViewerSpawn() {
        var section = plugin.getConfig().getConfigurationSection("podium-viewer-spawn");
        if (section == null) return new Location(getPodiumWorld(), 0.5, 64.0, 0.5, 0f, 0f);
        return new Location(getPodiumWorld(), section.getDouble("x", 0.5), section.getDouble("y", 64.0),
                section.getDouble("z", 0.5), (float) section.getDouble("yaw", 0.0),
                (float) section.getDouble("pitch", 0.0));
    }

    public List<Location> getPodiumPositions() {
        List<Location> positions = new ArrayList<>();
        for (Map<?, ?> position : plugin.getConfig().getMapList("podium-positions")) {
            positions.add(new Location(getPodiumWorld(), number(position.get("x"), 0.5),
                    number(position.get("y"), 66.0), number(position.get("z"), 8.5),
                    (float) number(position.get("yaw"), 180.0), (float) number(position.get("pitch"), 0.0)));
        }
        if (positions.isEmpty()) {
            positions.add(new Location(getPodiumWorld(), 0.5, 66.0, 8.5, 180f, 0f));
            positions.add(new Location(getPodiumWorld(), 2.5, 65.0, 8.5, 180f, 0f));
            positions.add(new Location(getPodiumWorld(), -1.5, 64.0, 8.5, 180f, 0f));
        }
        return List.copyOf(positions);
    }

    public void setPodiumViewerSpawn(Location location) {
        if (location == null || !isPodiumWorld(location.getWorld())) {
            throw new IllegalArgumentException("The podium viewer spawn must be in podium_world.");
        }
        plugin.getConfig().set("podium-viewer-spawn.x", location.getX());
        plugin.getConfig().set("podium-viewer-spawn.y", location.getY());
        plugin.getConfig().set("podium-viewer-spawn.z", location.getZ());
        plugin.getConfig().set("podium-viewer-spawn.yaw", location.getYaw());
        plugin.getConfig().set("podium-viewer-spawn.pitch", location.getPitch());
        plugin.saveConfig();
    }

    public List<World> listableWorlds() {
        return Bukkit.getWorlds().stream()
                .filter(world -> !isDisabledWorldName(world.getName()))
                .toList();
    }

    public Location getWaitingLobbySpawn() {
        World fallbackWorld = getWaitingLobby();
        var savedSpawn = plugin.getConfig().getConfigurationSection("waiting-lobby-spawn");
        if (savedSpawn == null) return centeredSpawn(fallbackWorld);

        String worldName = savedSpawn.getString("world", fallbackWorld.getName());
        World spawnWorld = worldName == null ? null : Bukkit.getWorld(worldName);
        if (spawnWorld == null && worldName != null
                && !isDisabledWorldName(worldName) && !isActiveMatchName(worldName)) {
            try {
                Path savedWorldFolder = resolveWorldFolder(worldName);
                if (Files.isDirectory(savedWorldFolder)) {
                    spawnWorld = new WorldCreator(worldName).createWorld();
                }
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().log(Level.WARNING, "Ignoring an unsafe waiting-lobby spawn world name.", exception);
            }
        }
        if (spawnWorld == null || isDisabledWorldName(worldName) || isActiveMatchName(worldName)) {
            return centeredSpawn(fallbackWorld);
        }
        return new Location(spawnWorld,
                savedSpawn.getDouble("x", 0.5),
                savedSpawn.getDouble("y", 64.0),
                savedSpawn.getDouble("z", 0.5),
                (float) savedSpawn.getDouble("yaw", 0.0),
                (float) savedSpawn.getDouble("pitch", 0.0));
    }

    public void setWaitingLobbySpawn(Location location) {
        if (location == null || location.getWorld() == null) {
            throw new IllegalArgumentException("A world location is required.");
        }
        if (isGameWorld(location.getWorld())) {
            throw new IllegalArgumentException("The waiting-lobby spawn cannot be set in the active match worlds.");
        }
        if (isDisabledWorldName(location.getWorld().getName())) {
            throw new IllegalArgumentException("The waiting-lobby spawn cannot be set in a disabled world.");
        }
        plugin.getConfig().set("waiting-lobby-spawn.world", location.getWorld().getName());
        plugin.getConfig().set("waiting-lobby-spawn.x", location.getX());
        plugin.getConfig().set("waiting-lobby-spawn.y", location.getY());
        plugin.getConfig().set("waiting-lobby-spawn.z", location.getZ());
        plugin.getConfig().set("waiting-lobby-spawn.yaw", location.getYaw());
        plugin.getConfig().set("waiting-lobby-spawn.pitch", location.getPitch());
        plugin.saveConfig();
        location.getWorld().setSpawnLocation(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    public World createWorld(String worldName, String requestedType) {
        validateWorldName(worldName);
        String normalizedType = requestedType.toLowerCase(Locale.ROOT);
        if (!normalizedType.equals("void") && !normalizedType.equals("normal")) {
            throw new IllegalArgumentException("World type must be void or normal.");
        }
        if (isReservedName(worldName)) {
            throw new IllegalArgumentException("That world name is reserved for the active match or waiting lobby.");
        }

        boolean voidWorld = normalizedType.equals("void");
        World world = Bukkit.getWorld(worldName);
        boolean savedAsVoid = isConfiguredVoidWorld(worldName);
        if (world == null && Files.isDirectory(resolveWorldFolder(worldName)) && savedAsVoid && !voidWorld) {
            throw new IllegalArgumentException("The saved world already uses a different generator type.");
        }
        if (world != null) {
            boolean currentlyVoid = world.getGenerator() instanceof VoidChunkGenerator;
            if (currentlyVoid != voidWorld) {
                throw new IllegalArgumentException("The loaded world already uses a different generator type.");
            }
        } else {
            WorldCreator creator = new WorldCreator(worldName)
                    .environment(World.Environment.NORMAL)
                    .type(voidWorld ? WorldType.FLAT : WorldType.NORMAL);
            if (voidWorld) creator.generator(new VoidChunkGenerator());
            world = creator.createWorld();
            if (world == null) throw new IllegalStateException("Bukkit could not create or load that world.");
        }
        if (voidWorld) prepareVoidWorld(world);
        recordVoidWorld(worldName, voidWorld);
        return world;
    }

    public World loadExistingWorld(String worldName) {
        validateWorldName(worldName);
        if (isDisabledWorldName(worldName)) {
            throw new IllegalArgumentException("That world is disabled.");
        }
        World world = Bukkit.getWorld(worldName);
        boolean voidWorld = isConfiguredVoidWorld(worldName);
        if (world != null) {
            if (voidWorld && !(world.getGenerator() instanceof VoidChunkGenerator)) {
                throw new IllegalStateException("The loaded world is missing its configured void generator.");
            }
            return world;
        }
        if (isActiveMatchName(worldName)) {
            throw new IllegalArgumentException("That match world is not currently loaded.");
        }
        Path folder = resolveWorldFolder(worldName);
        if (!Files.isDirectory(folder)) throw new IllegalArgumentException("No saved world has that name.");
        WorldCreator creator = new WorldCreator(worldName);
        if (voidWorld) {
            creator.environment(World.Environment.NORMAL).type(WorldType.FLAT).generator(new VoidChunkGenerator());
        }
        world = creator.createWorld();
        if (world == null) throw new IllegalStateException("Bukkit could not load that world.");
        if (voidWorld) prepareVoidWorld(world);
        return world;
    }

    public Location getSafeSpawnLocation(World world) {
        if (world == null) throw new IllegalArgumentException("A world is required.");
        if (world.getGenerator() instanceof VoidChunkGenerator) return centeredSpawn(world);

        Location worldSpawn = world.getSpawnLocation();
        int originX = worldSpawn.getBlockX();
        int originZ = worldSpawn.getBlockZ();
        for (int radius = 0; radius <= 1024; radius += 32) {
            int diagonal = (int) (radius * 0.70710678118);
            int[][] offsets = {
                    {radius, 0}, {-radius, 0}, {0, radius}, {0, -radius},
                    {diagonal, diagonal}, {-diagonal, diagonal},
                    {diagonal, -diagonal}, {-diagonal, -diagonal}
            };
            for (int[] offset : offsets) {
                Location safe = safeLocationAt(world, originX + offset[0], originZ + offset[1]);
                if (safe != null) return safe;
            }
        }
        throw new IllegalStateException("Could not find a safe land spawn in world '" + world.getName() + "'.");
    }

    public Location findSafeSurfaceLocation(World world, double x, double z, List<Location> occupied) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Safe spawn locations must be resolved on the main thread.");
        }
        if (world == null) throw new IllegalArgumentException("A world is required.");
        if (!Double.isFinite(x) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("Spawn coordinates must be finite.");
        }
        for (double[] candidate : spawnCandidates(x, z, 4.0)) {
            Location safe = safeSurfaceAt(world, candidate[0], candidate[1]);
            if (safe != null && isSeparated(safe, occupied)) return safe;
        }
        for (double[] candidate : spawnCandidates(x, z, 8.0)) {
            Location fallback = placeFallbackSurface(world, candidate[0], candidate[1], occupied);
            if (fallback != null) return fallback;
        }
        throw new IllegalStateException("Could not create a safe spawn surface in world '" + world.getName() + "'.");
    }

    public Location findHunterSpawnLocation(World world, double x, double z, Location runnerCenter) {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Hunter spawn locations must be resolved on the main thread.");
        }
        if (world == null || runnerCenter == null || !world.equals(runnerCenter.getWorld())) {
            throw new IllegalArgumentException("Hunter and runner spawns must use the same world.");
        }
        if (!Double.isFinite(x) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("Spawn coordinates must be finite.");
        }

        int blockX = (int) Math.floor(x);
        int blockZ = (int) Math.floor(z);
        int highestSolidY = world.getHighestBlockYAt(blockX, blockZ);
        int safeGroundY = world.getMinHeight() - 1;
        for (int groundY = highestSolidY; groundY >= world.getMinHeight(); groundY--) {
            if (groundY + 2 >= world.getMaxHeight()) continue;
            Block ground = world.getBlockAt(blockX, groundY, blockZ);
            Block feet = world.getBlockAt(blockX, groundY + 1, blockZ);
            Block head = world.getBlockAt(blockX, groundY + 2, blockZ);
            Material groundType = ground.getType();
            if (!groundType.isSolid() || ground.isLiquid() || isHazardous(groundType)
                    || groundType.name().endsWith("_LEAVES")) continue;
            if (!feet.getType().isAir() || !head.getType().isAir()) continue;
            safeGroundY = groundY;
            break;
        }
        int naturalFeetY = safeGroundY + 1;
        if (safeGroundY >= world.getMinHeight()
                && Math.abs(naturalFeetY - runnerCenter.getY()) <= 4.0) {
            Location spawn = new Location(world, x, naturalFeetY, z);
            clearHunterSightline(world, runnerCenter, spawn);
            return spawn;
        }

        int feetY = runnerCenter.getBlockY();
        int supportY = feetY - 1;
        if (supportY < world.getMinHeight() || feetY + 1 >= world.getMaxHeight()) {
            throw new IllegalStateException("The runners' height cannot support a safe hunter spawn.");
        }
        Location fallback = new Location(world, x, feetY, z);
        Material support = world.getEnvironment() == World.Environment.NORMAL
                ? Material.GRASS_BLOCK : Material.STONE;
        world.getBlockAt(blockX, supportY, blockZ).setType(support, false);
        world.getBlockAt(blockX, feetY, blockZ).setType(Material.AIR, false);
        world.getBlockAt(blockX, feetY + 1, blockZ).setType(Material.AIR, false);
        clearHunterSightline(world, runnerCenter, fallback);
        return fallback;
    }

    private void clearHunterSightline(World world, Location runnerCenter, Location hunterSpawn) {
        double startX = hunterSpawn.getX();
        double startY = hunterSpawn.getY() + 1.62;
        double startZ = hunterSpawn.getZ();
        double deltaX = runnerCenter.getX() - startX;
        double deltaY = runnerCenter.getY() - hunterSpawn.getY();
        double deltaZ = runnerCenter.getZ() - startZ;
        int steps = (int) Math.ceil(Math.sqrt(deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ) * 4.0);
        for (int step = 1; step < steps; step++) {
            double progress = (double) step / steps;
            int x = (int) Math.floor(startX + deltaX * progress);
            int y = (int) Math.floor(startY + deltaY * progress);
            int z = (int) Math.floor(startZ + deltaZ * progress);
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) continue;
            Block obstruction = world.getBlockAt(x, y, z);
            if (!obstruction.isPassable()) obstruction.setType(Material.AIR, false);
        }
    }

    public List<String> availableWorldNames() {
        List<String> names = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            if (world.getName().matches(WORLD_NAME_PATTERN) && !isSystemDirectory(world.getName())
                    && !isDisabledWorldName(world.getName())) {
                names.add(world.getName());
            }
        }
        try (Stream<Path> folders = Files.list(worldContainer)) {
            folders.filter(Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.matches(WORLD_NAME_PATTERN))
                    .filter(name -> !isSystemDirectory(name))
                    .filter(name -> !isDisabledWorldName(name))
                    .filter(name -> isWorldFolder(resolveWorldFolder(name)))
                    .forEach(names::add);
        } catch (IOException exception) {
            plugin.getLogger().log(Level.WARNING, "Could not list saved world folders for tab completion.", exception);
        }
        return names.stream().distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    public List<String> deletableWorldNames() {
        return availableWorldNames().stream()
                .filter(name -> !isProtectedWorldName(name))
                .filter(name -> !isActiveGameWorldName(name))
                .toList();
    }

    public CompletableFuture<World> resetGameWorlds() {
        if (!Bukkit.isPrimaryThread()) {
            return onMainThread(this::resetGameWorlds).thenCompose(future -> future);
        }
        if (initialization != null && !initialization.isDone()) {
            return initialization.thenCompose(ignored ->
                    onMainThread(this::resetGameWorlds).thenCompose(future -> future));
        }
        if (initialization == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("World manager has not initialized."));
        }
        if (initialization.isCompletedExceptionally()) return initialization;
        if (!resetInProgress.compareAndSet(false, true)) {
            return CompletableFuture.failedFuture(new IllegalStateException("A match-world reset is already running."));
        }

        List<String> oldWorldNames = currentGameWorldNames();
        try {
            for (Player player : Bukkit.getOnlinePlayers()) resetPlayerProgress(player);
            teleportPlayersFrom(oldWorldNames);
            unloadWorlds(oldWorldNames);
            currentGameWorld = null;
            currentNetherWorld = null;
            currentEndWorld = null;
        } catch (RuntimeException exception) {
            resetInProgress.set(false);
            return CompletableFuture.failedFuture(exception);
        }

        CompletableFuture<Void> deleteOldFolders = CompletableFuture.runAsync(
                () -> deleteWorldFolders(oldWorldNames));
        World newGameWorld;
        try {
            newGameWorld = createMatchGeneration();
        } catch (RuntimeException exception) {
            resetInProgress.set(false);
            return CompletableFuture.failedFuture(exception);
        }
        return deleteOldFolders.thenApply(ignored -> newGameWorld)
                .whenComplete((world, failure) -> resetInProgress.set(false));
    }

    public CompletableFuture<Void> deleteWorld(String worldName) {
        validateWorldName(worldName);
        if (resetInProgress.get()) {
            throw new IllegalStateException("World deletion is unavailable while match worlds are resetting.");
        }
        if (isProtectedWorldName(worldName) || isActiveGameWorldName(worldName)
                || isWaitingLobbySpawnWorld(worldName)) {
            throw new IllegalArgumentException("That world is protected and cannot be deleted.");
        }
        World world = Bukkit.getWorld(worldName);
        if (world == null && !Files.isDirectory(resolveWorldFolder(worldName))) {
            throw new IllegalArgumentException("No saved world has that name.");
        }
        String normalizedName = worldName.toLowerCase(Locale.ROOT);
        if (!deletingWorlds.add(normalizedName)) {
            throw new IllegalStateException("That world is already being deleted.");
        }
        if (world != null) {
            try {
                Location destination = getWaitingLobbySpawn();
                for (Player player : List.copyOf(world.getPlayers())) {
                    if (!player.teleport(destination)) {
                        throw new IllegalStateException("Could not move all players out of that world.");
                    }
                }
                if (!Bukkit.unloadWorld(world, false)) {
                    throw new IllegalStateException("Bukkit could not unload that world.");
                }
            } catch (RuntimeException exception) {
                deletingWorlds.remove(normalizedName);
                throw exception;
            }
        }
        return CompletableFuture.runAsync(() -> deleteWorldFolders(List.of(worldName)))
                .thenCompose(ignored -> onMainThread(() -> {
                    recordVoidWorld(worldName, false);
                    return (Void) null;
                }))
                .whenComplete((ignored, failure) -> deletingWorlds.remove(normalizedName));
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerJoin(PlayerJoinEvent event) {
        resetPendingPlayerProgress(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerPortal(PlayerPortalEvent event) {
        World source = event.getFrom().getWorld();
        World destination = null;
        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if (cause == PlayerTeleportEvent.TeleportCause.NETHER_PORTAL) {
            if (source.equals(currentGameWorld)) destination = currentNetherWorld;
            else if (source.equals(currentNetherWorld)) destination = currentGameWorld;
        } else if (cause == PlayerTeleportEvent.TeleportCause.END_PORTAL) {
            if (source.equals(currentGameWorld)) destination = currentEndWorld;
            else if (source.equals(currentEndWorld)) destination = currentGameWorld;
        }
        if (destination == null) return;

        Location proposed = event.getTo();
        if (proposed == null) proposed = getSafeSpawnLocation(destination);
        event.setTo(new Location(destination, proposed.getX(), proposed.getY(), proposed.getZ(),
                proposed.getYaw(), proposed.getPitch()));
    }

    private World loadWaitingLobby() {
        World world = Bukkit.getWorld(WAITING_LOBBY);
        if (world == null) {
            world = new WorldCreator(WAITING_LOBBY)
                    .environment(World.Environment.NORMAL)
                    .type(WorldType.FLAT)
                    .generator(new VoidChunkGenerator())
                    .createWorld();
        }
        if (world == null) throw new IllegalStateException("Could not load or create waiting_lobby.");
        waitingLobby = world;
        if (!(world.getGenerator() instanceof VoidChunkGenerator)) {
            plugin.getLogger().warning("waiting_lobby is loaded without VoiceNation-Manhunt's VoidChunkGenerator; "
                    + "configure it in bukkit.yml before first world generation.");
        }
        prepareVoidWorld(world);
        return world;
    }

    private World loadPodiumWorld() {
        Path worldFolder = resolveWorldFolder(PODIUM_WORLD);
        boolean newlyCreated = Bukkit.getWorld(PODIUM_WORLD) == null && !Files.exists(worldFolder);
        World world = Bukkit.getWorld(PODIUM_WORLD);
        if (world == null) {
            world = new WorldCreator(PODIUM_WORLD)
                    .environment(World.Environment.NORMAL)
                    .type(WorldType.FLAT)
                    .generator(new VoidChunkGenerator())
                    .createWorld();
        }
        if (world == null) throw new IllegalStateException("Could not load or create podium_world.");
        podiumWorld = world;
        if (!(world.getGenerator() instanceof VoidChunkGenerator)) {
            plugin.getLogger().warning("podium_world is loaded without VoiceNation-Manhunt's VoidChunkGenerator.");
        }
        preparePodiumWorld(world);
        removePodiumViewerPlatform(world);
        if (newlyCreated) buildPodium(world);
        return world;
    }

    private void preparePodiumWorld(World world) {
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        world.setGameRule(GameRule.DO_FIRE_TICK, false);
        world.setGameRule(GameRule.LOCATOR_BAR, false);
        resetOverworldClockAndWeather(world, 18000L, true);
    }

    private void buildPodium(World world) {
        List<Location> positions = getPodiumPositions();
        for (int index = 0; index < positions.size(); index++) {
            Location position = positions.get(index);
            int x = position.getBlockX();
            int y = position.getBlockY() - 1;
            int z = position.getBlockZ();
            Material podiumMaterial = switch (index) {
                case 0 -> Material.GOLD_BLOCK;
                case 1 -> Material.IRON_BLOCK;
                default -> Material.COPPER_BLOCK;
            };
            world.getBlockAt(x, y, z).setType(podiumMaterial, false);
            world.getBlockAt(x, y + 1, z).setType(Material.AIR, false);
            world.getBlockAt(x, y + 2, z).setType(Material.AIR, false);
        }
        world.setSpawnLocation(0, 64, 0);
    }

    private void removePodiumViewerPlatform(World world) {
        for (int x = -4; x <= 4; x++) {
            for (int z = -3; z <= 3; z++) {
                world.getBlockAt(x, 63, z).setType(Material.AIR, false);
            }
        }
        Location viewerSpawn = getPodiumViewerSpawn();
        int x = viewerSpawn.getBlockX();
        int y = viewerSpawn.getBlockY();
        int z = viewerSpawn.getBlockZ();
        for (int blockY = y - 1; blockY <= y + 1; blockY++) {
            if (blockY >= world.getMinHeight() && blockY < world.getMaxHeight()) {
                world.getBlockAt(x, blockY, z).setType(Material.AIR, false);
            }
        }
    }

    private double number(Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    private void prepareVoidWorld(World world) {
        boolean uninitialized = world.getBlockAt(0, 63, 0).getType().isAir();
        if (uninitialized) {
            for (int x = -2; x <= 2; x++) {
                for (int z = -2; z <= 2; z++) {
                    world.getBlockAt(x, 63, z).setType(Material.QUARTZ_BLOCK, false);
                }
            }
            world.setSpawnLocation(0, 64, 0);
        }
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        world.setGameRule(GameRule.DO_FIRE_TICK, false);
        world.setGameRule(GameRule.ANNOUNCE_ADVANCEMENTS, false);
        world.setGameRule(GameRule.LOCATOR_BAR, false);
        resetOverworldClockAndWeather(world, 6000L, false);
    }

    private void teleportAndUnloadOrphanedGameWorlds() {
        List<World> oldWorlds = Bukkit.getWorlds().stream()
                .filter(world -> isActiveMatchName(world.getName()))
                .toList();
        List<String> oldNames = oldWorlds.stream().map(World::getName).toList();
        teleportPlayersFrom(oldNames);
        unloadWorlds(oldNames);
    }

    private void unloadWaitingLobbyDimensions() {
        Location destination = getWaitingLobbySpawn();
        for (String worldName : WAITING_LOBBY_DIMENSION_WORLDS) {
            World world = Bukkit.getWorld(worldName);
            if (world == null) continue;
            for (Player player : List.copyOf(world.getPlayers())) {
                if (!player.teleport(destination)) {
                    throw new IllegalStateException("Could not move players out of " + worldName + ".");
                }
            }
            if (!Bukkit.unloadWorld(world, false)) {
                throw new IllegalStateException("Could not unload " + worldName + ".");
            }
        }
    }

    private void teleportPlayersFrom(List<String> worldNames) {
        Location destination = getWaitingLobbySpawn();
        if (worldNames.stream().anyMatch(name -> name.equalsIgnoreCase(destination.getWorld().getName()))) {
            throw new IllegalStateException("The waiting-lobby spawn cannot be inside a match world being reset.");
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (worldNames.contains(player.getWorld().getName()) && !player.teleport(destination)) {
                throw new IllegalStateException("Could not move all players to waiting_lobby before world cleanup.");
            }
        }
    }

    private void unloadWorlds(List<String> worldNames) {
        for (String worldName : worldNames) {
            World world = Bukkit.getWorld(worldName);
            if (world != null && !Bukkit.unloadWorld(world, false)) {
                throw new IllegalStateException("Could not unload old match world '" + worldName + "'.");
            }
        }
    }

    private World createMatchGeneration() {
        long seed = new Random().nextLong();
        String baseName = MATCH_PREFIX + nextMatchId();
        World game = null;
        World nether = null;
        World end = null;
        try {
            game = createMatchWorld(baseName, World.Environment.NORMAL, WorldType.NORMAL, seed);
            nether = createMatchWorld(baseName + "_nether", World.Environment.NETHER, WorldType.NORMAL, seed);
            end = createMatchWorld(baseName + "_the_end", World.Environment.THE_END, WorldType.NORMAL, seed);
            Location spawn = getSafeSpawnLocation(game);
            game.setSpawnLocation(spawn.getBlockX(), spawn.getBlockY(), spawn.getBlockZ());
            currentGameWorld = game;
            currentNetherWorld = nether;
            currentEndWorld = end;
            return game;
        } catch (RuntimeException exception) {
            for (World created : new World[] {game, nether, end}) {
                if (created != null) Bukkit.unloadWorld(created, false);
            }
            throw exception;
        }
    }

    private World createMatchWorld(String name, World.Environment environment, WorldType type, long seed) {
        World world = new WorldCreator(name).environment(environment).type(type).seed(seed).createWorld();
        if (world == null) throw new IllegalStateException("Could not create match world '" + name + "'.");
        world.getWorldBorder().reset();
        resetOverworldClockAndWeather(world, 0L, true);
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setGameRule(GameRule.LOCATOR_BAR, false);
        world.setGameRule(GameRule.DO_IMMEDIATE_RESPAWN, true);
        return world;
    }

    private void resetOverworldClockAndWeather(World world, long time, boolean setFullTime) {
        if (world.getEnvironment() != World.Environment.NORMAL) return;

        try {
            world.setTime(time);
            if (setFullTime) world.setFullTime(time);
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().log(Level.WARNING, "Could not reset the clock for world '"
                    + world.getName() + "'.", exception);
        }

        try {
            world.setStorm(false);
            world.setThundering(false);
            world.setClearWeatherDuration(20 * 60 * 15);
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().log(Level.WARNING, "Could not reset the weather for world '"
                    + world.getName() + "'.", exception);
        }
    }

    private long nextMatchId() {
        long now = System.currentTimeMillis() / 1000L;
        return lastMatchId.updateAndGet(previous -> Math.max(now, previous + 1));
    }

    private List<String> currentGameWorldNames() {
        List<String> names = new ArrayList<>(3);
        if (currentGameWorld != null) names.add(currentGameWorld.getName());
        if (currentNetherWorld != null) names.add(currentNetherWorld.getName());
        if (currentEndWorld != null) names.add(currentEndWorld.getName());
        return names;
    }

    private void deleteAllOldGameWorldFolders() {
        try (Stream<Path> folders = Files.list(worldContainer)) {
            List<String> names = folders.filter(Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .filter(WorldManager::isActiveMatchName)
                    .toList();
            deleteWorldFolders(names);
        } catch (IOException exception) {
            throw new UncheckedIOException("Could not enumerate old match-world folders.", exception);
        }
    }

    private void deleteEmptyLegacyWorldFolders(List<String> worldNames) {
        for (String worldName : worldNames) {
            Path folder = resolveWorldFolder(worldName);
            if (!Files.isDirectory(folder)) continue;
            try (Stream<Path> entries = Files.list(folder)) {
                if (entries.findAny().isEmpty()) Files.deleteIfExists(folder);
            } catch (IOException exception) {
                throw new UncheckedIOException("Could not remove empty legacy world folder " + folder + ".", exception);
            }
        }
    }

    private void deleteWorldFolders(List<String> worldNames) {
        for (String worldName : worldNames) {
            deleteFolder(resolveWorldFolder(worldName), worldContainer);
        }
    }

    private void deleteWaitingLobbyDimensionFolders() {
        Path waitingLobbyFolder = resolveWorldFolder(WAITING_LOBBY);
        Path dimensionsFolder = waitingLobbyFolder.resolve("dimensions").resolve("minecraft");
        for (String dimension : List.of("the_nether", "the_end")) {
            deleteFolder(dimensionsFolder.resolve(dimension).normalize(), waitingLobbyFolder);
        }
    }

    private void deleteFolder(Path folder, Path allowedParent) {
        if (!folder.startsWith(allowedParent) || folder.equals(allowedParent)) {
            throw new IllegalArgumentException("Refusing to delete an unsafe world folder.");
        }
        if (!Files.exists(folder)) return;
        try (Stream<Path> paths = Files.walk(folder)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException exception) {
                    throw new UncheckedIOException("Could not delete world path " + path + ".", exception);
                }
            });
        } catch (IOException exception) {
            throw new UncheckedIOException("Could not walk world folder " + folder + ".", exception);
        }
    }

    private Location safeLocationAt(World world, int x, int z) {
        Biome biome = world.getBiome(x, world.getMaxHeight() - 1, z);
        if (world.getEnvironment() == World.Environment.NORMAL
                && (biome.name().contains("OCEAN") || biome.name().contains("RIVER"))) return null;
        int highest = world.getHighestBlockYAt(x, z);
        int floor = Math.max(world.getMinHeight() + 1, highest - 64);
        for (int y = highest; y >= floor; y--) {
            Block ground = world.getBlockAt(x, y, z);
            Block feet = world.getBlockAt(x, y + 1, z);
            Block head = world.getBlockAt(x, y + 2, z);
            if (!ground.getType().isSolid() || ground.isLiquid() || isHazardous(ground.getType())) continue;
            if (!feet.isPassable() || feet.isLiquid() || !head.isPassable() || head.isLiquid()) continue;
            return new Location(world, x + 0.5, y + 1.0, z + 0.5);
        }
        return null;
    }

    private Location safeSurfaceAt(World world, double x, double z) {
        int blockX = (int) Math.floor(x);
        int blockZ = (int) Math.floor(z);
        Biome biome = world.getBiome(blockX, world.getMaxHeight() - 1, blockZ);
        if (world.getEnvironment() == World.Environment.NORMAL
                && (biome.name().contains("OCEAN") || biome.name().contains("RIVER"))) return null;
        int highest = world.getHighestBlockYAt(blockX, blockZ);
        if (highest + 2 >= world.getMaxHeight()) return null;
        int floor = Math.max(world.getMinHeight() + 1, highest - 2);
        for (int y = highest; y >= floor; y--) {
            Block ground = world.getBlockAt(blockX, y, blockZ);
            Block feet = world.getBlockAt(blockX, y + 1, blockZ);
            Block head = world.getBlockAt(blockX, y + 2, blockZ);
            Material groundType = ground.getType();
            if (!groundType.isSolid() || ground.isLiquid() || isHazardous(groundType)
                    || groundType.name().endsWith("_LEAVES")) continue;
            if (!feet.getType().isAir() || !head.getType().isAir()
                    || isHazardous(feet.getType()) || isHazardous(head.getType())) continue;
            return new Location(world, x, y + 1.0, z);
        }
        return null;
    }

    private List<double[]> spawnCandidates(double x, double z, double maxRadius) {
        List<double[]> candidates = new ArrayList<>();
        candidates.add(new double[] {x, z});
        for (double radius = 0.5; radius <= maxRadius; radius += 0.5) {
            for (int direction = 0; direction < 16; direction++) {
                double angle = 2.0 * Math.PI * direction / 16.0;
                candidates.add(new double[] {
                        x + Math.cos(angle) * radius,
                        z + Math.sin(angle) * radius
                });
            }
        }
        return candidates;
    }

    private boolean isSeparated(Location candidate, List<Location> occupied) {
        for (Location existing : occupied) {
            if (Math.hypot(candidate.getX() - existing.getX(), candidate.getZ() - existing.getZ())
                    + 1.0e-6 < MIN_SPAWN_SEPARATION) return false;
        }
        return true;
    }

    private Location placeFallbackSurface(World world, double x, double z, List<Location> occupied) {
        int blockX = (int) Math.floor(x);
        int blockZ = (int) Math.floor(z);
        int supportY = Math.max(world.getMinHeight() + 1, world.getHighestBlockYAt(blockX, blockZ) + 1);
        if (supportY + 2 >= world.getMaxHeight()) return null;
        Location location = new Location(world, x, supportY + 1.0, z);
        if (!isSeparated(location, occupied)) return null;

        Material support = world.getEnvironment() == World.Environment.NORMAL
                ? Material.GRASS_BLOCK : Material.STONE;
        world.getBlockAt(blockX, supportY, blockZ).setType(support, false);
        world.getBlockAt(blockX, supportY + 1, blockZ).setType(Material.AIR, false);
        world.getBlockAt(blockX, supportY + 2, blockZ).setType(Material.AIR, false);
        return location;
    }

    private boolean isHazardous(Material material) {
        return switch (material) {
            case LAVA, BEDROCK, MAGMA_BLOCK, CACTUS, FIRE, SOUL_FIRE, CAMPFIRE, SOUL_CAMPFIRE,
                    POWDER_SNOW, SWEET_BERRY_BUSH, WITHER_ROSE, POINTED_DRIPSTONE -> true;
            default -> false;
        };
    }

    private boolean isWaitingLobbySpawnWorld(String worldName) {
        String configuredName = plugin.getConfig().getString("waiting-lobby-spawn.world", WAITING_LOBBY);
        return configuredName != null && configuredName.equalsIgnoreCase(worldName);
    }

    private boolean isConfiguredVoidWorld(String worldName) {
        return plugin.getConfig().getStringList("void-worlds").stream()
                .anyMatch(name -> name.equalsIgnoreCase(worldName));
    }

    private void recordVoidWorld(String worldName, boolean voidWorld) {
        List<String> worlds = new ArrayList<>(plugin.getConfig().getStringList("void-worlds"));
        boolean exists = worlds.stream().anyMatch(name -> name.equalsIgnoreCase(worldName));
        boolean changed = false;
        if (voidWorld && !exists) {
            worlds.add(worldName);
            changed = true;
        } else if (!voidWorld && exists) {
            worlds.removeIf(name -> name.equalsIgnoreCase(worldName));
            changed = true;
        }
        if (changed) {
            plugin.getConfig().set("void-worlds", worlds);
            plugin.saveConfig();
        }
    }

    private boolean isProtectedWorldName(String worldName) {
        return PROTECTED_WORLDS.stream().anyMatch(name -> name.equalsIgnoreCase(worldName));
    }

    private boolean isActiveGameWorldName(String worldName) {
        return isWorldNamed(currentGameWorld, worldName)
                || isWorldNamed(currentNetherWorld, worldName)
                || isWorldNamed(currentEndWorld, worldName);
    }

    private boolean isWorldNamed(World world, String worldName) {
        return world != null && world.getName().equalsIgnoreCase(worldName);
    }

    private boolean isWorldFolder(Path folder) {
        return Files.isRegularFile(folder.resolve("level.dat"))
                || Files.exists(folder.resolve("region"))
                || Files.exists(folder.resolve("DIM-1"))
                || Files.exists(folder.resolve("DIM1"))
                || Files.exists(folder.resolve("data"));
    }

    private boolean isSystemDirectory(String name) {
        return SYSTEM_DIRECTORIES.contains(name.toLowerCase(Locale.ROOT));
    }

    private boolean isLegacyWorldName(String worldName) {
        return LEGACY_WORLDS.stream().anyMatch(name -> name.equalsIgnoreCase(worldName));
    }

    private boolean isDisabledWorldName(String worldName) {
        return isLegacyWorldName(worldName)
                || WAITING_LOBBY_DIMENSION_WORLDS.stream().anyMatch(name -> name.equalsIgnoreCase(worldName));
    }

    private boolean isReservedName(String worldName) {
        return isProtectedWorldName(worldName) || isActiveMatchName(worldName);
    }

    private Path resolveWorldFolder(String worldName) {
        validateWorldName(worldName);
        Path folder = worldContainer.resolve(worldName).normalize();
        if (!folder.startsWith(worldContainer) || folder.equals(worldContainer)) {
            throw new IllegalArgumentException("Refusing an unsafe world name.");
        }
        return folder;
    }

    private static boolean isActiveMatchName(String worldName) {
        return worldName.toLowerCase(Locale.ROOT).startsWith(MATCH_PREFIX);
    }

    private static void validateWorldName(String worldName) {
        if (worldName == null || !worldName.matches(WORLD_NAME_PATTERN)) {
            throw new IllegalArgumentException("World names may contain only letters, numbers, underscores, and hyphens.");
        }
    }

    private static Location centeredSpawn(World world) {
        Location spawn = world.getSpawnLocation();
        return new Location(world, spawn.getBlockX() + 0.5, spawn.getY(), spawn.getBlockZ() + 0.5,
                spawn.getYaw(), spawn.getPitch());
    }

    private <T> CompletableFuture<T> onMainThread(java.util.concurrent.Callable<T> operation) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                future.complete(operation.call());
            } catch (Exception exception) {
                future.completeExceptionally(exception);
            }
        };
        if (Bukkit.isPrimaryThread()) task.run();
        else if (!plugin.isEnabled()) {
            future.completeExceptionally(new IllegalStateException("Plugin disabled before world operation completed."));
        } else Bukkit.getScheduler().runTask(plugin, task);
        return future;
    }
}
