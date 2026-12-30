package com.voicenation.manhunt.listeners;

import com.destroystokyo.paper.event.block.BlockDestroyEvent;
import com.voicenation.manhunt.WorldManager;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Marker;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockCanBuildEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.weather.ThunderChangeEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.RayTraceResult;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class WaitingLobbyProtectionListener implements Listener {
    private static final String WAITING_LOBBY = "waiting_lobby";
    private static final String INTERACTABLE_TAG = "interactable";
    private static final String ADMIN_PERMISSION = "voicenation.manhunt.admin";
    private static final String BUILD_PERMISSION = "voicenation.lobby.build";

    private final JavaPlugin plugin;
    private final WorldManager worldManager;
    private final LobbyGuiListener lobbyGuiListener;
    private final NamespacedKey lobbyHotbarKey;
    private final Set<UUID> joiningPlayers = new HashSet<>();

    public WaitingLobbyProtectionListener(JavaPlugin plugin, WorldManager worldManager,
                                          LobbyGuiListener lobbyGuiListener) {
        this.plugin = plugin;
        this.worldManager = worldManager;
        this.lobbyGuiListener = lobbyGuiListener;
        this.lobbyHotbarKey = new NamespacedKey(plugin, "lobby_hotbar_item");
    }

    public void protectLoadedCushions() {
        World world = Bukkit.getWorld(WAITING_LOBBY);
        if (world == null) return;
        for (Chunk chunk : world.getLoadedChunks()) protectEntities(chunk);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (isWaitingLobby(event.getWorld())) protectEntities(event.getChunk());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onEntitySpawn(EntitySpawnEvent event) {
        protectEntity(event.getEntity());
    }

    private void protectEntities(Chunk chunk) {
        for (Entity entity : chunk.getEntities()) protectEntity(entity);
    }

    private void protectEntity(Entity entity) {
        if (isWaitingLobby(entity.getWorld())
                && (entity.getType() == EntityType.CUSHION || entity.getType() == EntityType.INTERACTION)) {
            entity.setInvulnerable(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPrePlayerAttackEarly(PrePlayerAttackEntityEvent event) {
        protectPrePlayerAttack(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPrePlayerAttack(PrePlayerAttackEntityEvent event) {
        protectPrePlayerAttack(event);
    }

    private void protectPrePlayerAttack(PrePlayerAttackEntityEvent event) {
        Entity target = event.getAttacked();
        if (!isWaitingLobby(target.getWorld()) || target.getType() == EntityType.CUSHION) return;
        event.setCancelled(!canBuild(event.getPlayer()) && !hasInteractableMarker(target));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onBlockBreakEarly(BlockBreakEvent event) {
        protectBlockBreak(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBlockBreak(BlockBreakEvent event) {
        protectBlockBreak(event);
    }

    private void protectBlockBreak(BlockBreakEvent event) {
        if (!isWaitingLobby(event.getBlock().getWorld()) || canBuild(event.getPlayer())) return;
        event.setCancelled(true);
        event.setDropItems(false);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onBlockDamageEarly(BlockDamageEvent event) {
        protectBlockDamage(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBlockDamage(BlockDamageEvent event) {
        protectBlockDamage(event);
    }

    private void protectBlockDamage(BlockDamageEvent event) {
        if (isWaitingLobby(event.getBlock().getWorld())) {
            event.setCancelled(!canBuild(event.getPlayer()));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onBlockDestroyEarly(BlockDestroyEvent event) {
        protectBlockDestroy(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBlockDestroy(BlockDestroyEvent event) {
        protectBlockDestroy(event);
    }

    private void protectBlockDestroy(BlockDestroyEvent event) {
        if (isWaitingLobby(event.getBlock().getWorld())) {
            event.setCancelled(true);
            event.setWillDrop(false);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (isWaitingLobby(event.getBlock().getWorld())) {
            event.setCancelled(!canBuild(event.getPlayer()));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBlockCanBuild(BlockCanBuildEvent event) {
        if (isWaitingLobby(event.getBlock().getWorld()) && !event.isBuildable()
                && event.getBlock().isPassable() && canBuild(event.getPlayer())) {
            event.setBuildable(true);
        }
    }

    @EventHandler
    public void onBlockFade(BlockFadeEvent event) {
        if (isWaitingLobby(event.getBlock().getWorld())) event.setCancelled(true);
    }

    @EventHandler
    public void onBlockBurn(BlockBurnEvent event) {
        if (isWaitingLobby(event.getBlock().getWorld())) event.setCancelled(true);
    }

    @EventHandler
    public void onBlockSpread(BlockSpreadEvent event) {
        if (isWaitingLobby(event.getBlock().getWorld())) event.setCancelled(true);
    }

    @EventHandler
    public void onLeavesDecay(LeavesDecayEvent event) {
        if (isWaitingLobby(event.getBlock().getWorld())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onDamageEarly(EntityDamageEvent event) {
        protectDamage(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onDamage(EntityDamageEvent event) {
        protectDamage(event);
    }

    private void protectDamage(EntityDamageEvent event) {
        if (isWaitingLobby(event.getEntity().getWorld())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onDamageByEntityEarly(EntityDamageByEntityEvent event) {
        protectDamage(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        protectDamage(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        if (isWaitingLobby(event.getRightClicked().getWorld())) {
            event.setCancelled(!canBuild(event.getPlayer()) && !hasInteractableMarker(event.getRightClicked()));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onHangingBreakByEntity(HangingBreakByEntityEvent event) {
        protectHangingBreak(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onHangingBreakEarly(HangingBreakEvent event) {
        protectHangingBreak(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onHangingBreak(HangingBreakEvent event) {
        protectHangingBreak(event);
    }

    private void protectHangingBreak(HangingBreakEvent event) {
        if (isWaitingLobby(event.getEntity().getWorld())
                && (!(event instanceof HangingBreakByEntityEvent byEntity)
                || !(byEntity.getRemover() instanceof Player player) || !canBuild(player))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onVehicleDestroyEarly(VehicleDestroyEvent event) {
        protectVehicleDestroy(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onVehicleDestroy(VehicleDestroyEvent event) {
        protectVehicleDestroy(event);
    }

    private void protectVehicleDestroy(VehicleDestroyEvent event) {
        if (isWaitingLobby(event.getVehicle().getWorld())
                && (!(event.getAttacker() instanceof Player player) || !canBuild(player))) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onHunger(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player && isWaitingLobby(player.getWorld())) {
            event.setFoodLevel(20);
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent event) {
        if (isWaitingLobby(event.getPlayer().getWorld())) event.setCancelled(true);
    }

    @EventHandler
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && isWaitingLobby(player.getWorld())) {
            event.setCancelled(!canBuild(player));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onLeftClickEarly(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (isLobbyHotbarItem(event.getItem())) return;
        if ((event.getAction() == Action.LEFT_CLICK_BLOCK || event.getAction() == Action.LEFT_CLICK_AIR)
                && isWaitingLobby(player.getWorld()) && !canBuild(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (isWaitingLobby(player.getWorld()) && isLobbyHotbarItem(event.getItem())
                && (event.getAction() == Action.LEFT_CLICK_AIR || event.getAction() == Action.LEFT_CLICK_BLOCK
                || event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK)) {
            event.setCancelled(false);
            return;
        }
        if (!isWaitingLobby(player.getWorld()) || canBuild(player)) return;
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && hasInteractableMarker(event.getClickedBlock())) {
            event.setCancelled(false);
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onEntityInteractEarly(PlayerInteractEntityEvent event) {
        protectEntityInteraction(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onEntityInteract(PlayerInteractEntityEvent event) {
        protectEntityInteraction(event);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onEntityInteractAtEarly(PlayerInteractAtEntityEvent event) {
        protectEntityInteraction(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onEntityInteractAt(PlayerInteractAtEntityEvent event) {
        protectEntityInteraction(event);
    }

    private void protectEntityInteraction(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        Entity target = event.getRightClicked();
        if (isWaitingLobby(player.getWorld())) {
            event.setCancelled(!canBuild(player) && !hasInteractableMarker(target));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onEntityMountEarly(EntityMountEvent event) {
        protectEntityMount(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onEntityMount(EntityMountEvent event) {
        protectEntityMount(event);
    }

    private void protectEntityMount(EntityMountEvent event) {
        Entity mount = event.getMount();
        if (event.getEntity() instanceof Player player && isWaitingLobby(mount.getWorld())) {
            event.setCancelled(!canBuild(player) && !hasInteractableMarker(mount));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPlayerAnimationEarly(PlayerAnimationEvent event) {
        protectAnimation(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPlayerAnimation(PlayerAnimationEvent event) {
        protectAnimation(event);
    }

    private void protectAnimation(PlayerAnimationEvent event) {
        Player player = event.getPlayer();
        if (isWaitingLobby(player.getWorld()) && !canBuild(player) && !isInteractableLookTarget(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && isWaitingLobby(player.getWorld()) && !canBuild(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && isWaitingLobby(player.getWorld()) && !canBuild(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onSwapHandItems(PlayerSwapHandItemsEvent event) {
        if (isWaitingLobby(event.getPlayer().getWorld()) && !canBuild(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        if (isWaitingLobby(event.getLocation().getWorld())) event.setCancelled(true);
    }

    @EventHandler
    public void onWeather(WeatherChangeEvent event) {
        if (isWaitingLobby(event.getWorld())) event.setCancelled(true);
    }

    @EventHandler
    public void onThunder(ThunderChangeEvent event) {
        if (isWaitingLobby(event.getWorld())) event.setCancelled(true);
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        joiningPlayers.add(player.getUniqueId());
        if (isWaitingLobby(player.getWorld())) {
            normalizePlayer(player, false);
            return;
        }
    }

    @EventHandler
    public void onPlayerQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        joiningPlayers.remove(event.getPlayer().getUniqueId());
    }

    public void finishPlayerJoin(Player player) {
        joiningPlayers.remove(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerGameModeChange(PlayerGameModeChangeEvent event) {
        Player player = event.getPlayer();
        if (event.getNewGameMode() != GameMode.SURVIVAL || !isWaitingLobby(player.getWorld())) return;

        player.getInventory().clear();
        player.getInventory().setArmorContents(new ItemStack[4]);
        player.getInventory().setItemInOffHand(null);
        player.setItemOnCursor(null);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && !joiningPlayers.contains(player.getUniqueId())
                    && isWaitingLobby(player.getWorld())
                    && player.getGameMode() == GameMode.SURVIVAL) {
                lobbyGuiListener.refreshHotbar(player);
            }
        });
    }

    @EventHandler
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (isWaitingLobby(player.getWorld())) {
            boolean initialJoinTeleport = joiningPlayers.contains(player.getUniqueId());
            normalizePlayer(player, !initialJoinTeleport);
        }
    }

    private void normalizePlayer(Player player, boolean preserveAdminMode) {
        if (!isWaitingLobby(player.getWorld())) return;
        boolean admin = player.hasPermission(ADMIN_PERMISSION) || player.hasPermission(BUILD_PERMISSION);
        if (preserveAdminMode && admin && (player.getGameMode() == GameMode.CREATIVE
                || player.getGameMode() == GameMode.SPECTATOR)) return;
        player.setGameMode(GameMode.SURVIVAL);
        player.setHealth(player.getMaxHealth());
        player.setFoodLevel(20);
        player.setSaturation(20.0f);
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() == null || !isWaitingLobby(event.getPlayer().getWorld())
                || event.getTo().getY() >= plugin.getConfig().getDouble("void-y-threshold", -64.0)) return;
        teleportToWaitingLobbySpawn(event.getPlayer());
    }

    @EventHandler
    public void onVoidDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)
                || event.getCause() != EntityDamageEvent.DamageCause.VOID
                || !isWaitingLobby(player.getWorld())
                || player.getLocation().getY() >= plugin.getConfig().getDouble("void-y-threshold", -64.0)) return;
        event.setCancelled(true);
        teleportToWaitingLobbySpawn(player);
    }

    private void teleportToWaitingLobbySpawn(Player player) {
        if (!player.teleport(worldManager.getWaitingLobbySpawn())) {
            plugin.getLogger().warning("Could not return " + player.getName() + " to the waiting-lobby spawn.");
        }
    }

    private boolean canBuild(Player player) {
        return player.getGameMode() == GameMode.CREATIVE
                && (player.hasPermission(ADMIN_PERMISSION) || player.hasPermission(BUILD_PERMISSION));
    }

    private boolean hasInteractableMarker(Block block) {
        return block != null && hasInteractableMarker(block.getWorld(), block.getX(), block.getY(), block.getZ());
    }

    private boolean hasInteractableMarker(Entity entity) {
        Location location = entity.getLocation();
        return hasInteractableMarker(location.getWorld(), location.getBlockX(), location.getBlockY(),
                location.getBlockZ());
    }

    private boolean hasInteractableMarker(Location location) {
        return hasInteractableMarker(location.getWorld(), location.getBlockX(), location.getBlockY(),
                location.getBlockZ());
    }

    private boolean hasInteractableMarker(World world, int blockX, int blockY, int blockZ) {
        if (world == null || !isWaitingLobby(world)) return false;
        for (Marker marker : world.getEntitiesByClass(Marker.class)) {
            if (!marker.getScoreboardTags().contains(INTERACTABLE_TAG)) continue;
            Location location = marker.getLocation();
            if (location.getBlockX() == blockX && location.getBlockY() == blockY
                    && location.getBlockZ() == blockZ) return true;
        }
        return false;
    }

    private boolean isInteractableLookTarget(Player player) {
        RayTraceResult entityTrace = player.getWorld().rayTraceEntities(
                player.getEyeLocation(), player.getEyeLocation().getDirection(), 5.0, 0.1,
                entity -> entity != player);
        if (entityTrace != null && entityTrace.getHitEntity() != null) {
            return hasInteractableMarker(entityTrace.getHitEntity());
        }
        return hasInteractableMarker(player.getTargetBlockExact(5));
    }

    private boolean isWaitingLobby(World world) {
        return world != null && world.getName().equalsIgnoreCase(WAITING_LOBBY);
    }

    private boolean isLobbyHotbarItem(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(lobbyHotbarKey, PersistentDataType.STRING);
    }
}
