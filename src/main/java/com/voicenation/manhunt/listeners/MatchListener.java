package com.voicenation.manhunt.listeners;

import com.voicenation.manhunt.VoiceNationManhunt;
import com.voicenation.manhunt.WorldManager;
import com.voicenation.manhunt.managers.MatchManager;
import com.voicenation.manhunt.managers.MatchManager.Team;
import com.voicenation.manhunt.managers.TrackerCompassManager;
import com.voicenation.manhunt.util.RankMessageFormatter;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.projectiles.ProjectileSource;

import java.util.List;
import java.util.UUID;

public final class MatchListener implements Listener {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final VoiceNationManhunt plugin;
    private final MatchManager matchManager;
    private final WorldManager worldManager;
    private final TrackerCompassManager trackerCompassManager;
    private final NamespacedKey spectatorItemKey;
    private final NamespacedKey spectatorTargetKey;

    public MatchListener(VoiceNationManhunt plugin, MatchManager matchManager, WorldManager worldManager) {
        this.plugin = plugin;
        this.matchManager = matchManager;
        this.worldManager = worldManager;
        trackerCompassManager = matchManager.trackerCompassManager();
        spectatorItemKey = new NamespacedKey(plugin, "manhunt_spectator_teleporter");
        spectatorTargetKey = new NamespacedKey(plugin, "manhunt_spectator_target");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        if (event.getTo() == null) return;
        if (worldManager.isPodiumWorld(player.getWorld()) && event.getTo().getY() < -64.0) {
            event.setTo(worldManager.getPodiumViewerSpawn());
            return;
        }
        var anchor = matchManager.frozenLocation(player.getUniqueId());
        if (anchor != null) {
            Location destination = anchor.clone();
            destination.setYaw(event.getTo().getYaw());
            destination.setPitch(event.getTo().getPitch());
            if (hasPositionChanged(event.getTo(), destination)) {
                event.setTo(destination);
            }
            return;
        }
        if (!worldManager.isGameWorld(player.getWorld())) return;
        if (matchManager.isFrozenHunter(player.getUniqueId())) {
            if (hasPositionChanged(event.getFrom(), event.getTo())) {
                var spawn = matchManager.hunterSpawn(player.getUniqueId());
                spawn.setYaw(event.getTo().getYaw());
                spawn.setPitch(event.getTo().getPitch());
                event.setTo(spawn);
            }
            return;
        }
        matchManager.runnerMoved(player, event.getTo());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPlayerInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (matchManager.gameState() == MatchManager.GameState.WAITING_FOR_RUNNER
                && worldManager.isGameWorld(player.getWorld()) && event.getClickedBlock() != null) {
            event.setCancelled(true);
            if (event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND
                    || !trackerCompassManager.isTracker(event.getItem())) return;
        }
        if (worldManager.isPodiumWorld(player.getWorld()) || matchManager.isPaused()) {
            event.setCancelled(true);
            return;
        }
        if (!matchManager.hasPlayer(player.getUniqueId())) return;
        if (event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
        ItemStack item = event.getItem();
        if (isSpectatorTool(item)) {
            event.setCancelled(true);
            openSpectatorMenu(player);
            return;
        }
        if (trackerCompassManager.isTracker(item)) {
            event.setCancelled(true);
            if (event.getAction() == Action.LEFT_CLICK_AIR || event.getAction() == Action.LEFT_CLICK_BLOCK) {
                trackerCompassManager.cycleTarget(player);
            } else if (event.getAction() == Action.RIGHT_CLICK_AIR
                    || event.getAction() == Action.RIGHT_CLICK_BLOCK) {
                trackerCompassManager.updateTracker(player);
            }
            return;
        }
        if (matchManager.isFrozenHunter(player.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        if (matchManager.gameState() == MatchManager.GameState.WAITING_FOR_RUNNER
                && worldManager.isGameWorld(player.getWorld())) {
            event.setCancelled(true);
            if (event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND
                    || !trackerCompassManager.isTracker(player.getInventory().getItem(event.getHand()))) return;
        }
        if (worldManager.isPodiumWorld(player.getWorld()) || matchManager.isPaused()) {
            event.setCancelled(true);
            return;
        }
        if (!matchManager.hasPlayer(player.getUniqueId())) return;
        if (event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
        ItemStack item = player.getInventory().getItem(event.getHand());
        if (isSpectatorTool(item)) {
            event.setCancelled(true);
            openSpectatorMenu(player);
        } else if (trackerCompassManager.isTracker(item)) {
            event.setCancelled(true);
            trackerCompassManager.updateTracker(player);
        } else if (matchManager.isFrozenHunter(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (matchManager.gameState() != MatchManager.GameState.WAITING_FOR_RUNNER
                || !worldManager.isGameWorld(event.getEntity().getWorld())) return;
        Player attacker = attackingPlayer(event.getDamager());
        if (attacker != null && matchManager.isSpeedrunner(attacker.getUniqueId())
                && event.getEntity() instanceof Player victim
                && matchManager.isHunter(victim.getUniqueId())) {
            event.setCancelled(true);
            matchManager.onRunnerStartedAction(attacker);
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        if (worldManager.isPodiumWorld(event.getEntity().getWorld()) || matchManager.isPaused()) {
            event.setCancelled(true);
            return;
        }
        Player attacker = attackingPlayer(event.getDamager());
        if (matchManager.gameState() == MatchManager.GameState.WAITING_FOR_RUNNER
                && worldManager.isGameWorld(event.getEntity().getWorld())) {
            if (attacker != null && matchManager.isSpeedrunner(attacker.getUniqueId())
                    && event.getEntity() instanceof Player victim
                    && matchManager.isHunter(victim.getUniqueId())) {
                event.setCancelled(true);
                matchManager.onRunnerStartedAction(attacker);
                return;
            }
            event.setCancelled(true);
            return;
        }
        if (attacker != null && matchManager.isFrozenHunter(attacker.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (attacker != null && matchManager.isSpeedrunner(attacker.getUniqueId())
                && event.getFinalDamage() > 0) {
            matchManager.runnerHit(attacker);
        }
        if (event.getEntity() instanceof Player victim
                && matchManager.isFrozenHunter(victim.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onEntityDamage(EntityDamageEvent event) {
        if (event instanceof EntityDamageByEntityEvent) return;
        if (worldManager.isPodiumWorld(event.getEntity().getWorld()) || matchManager.isPaused()) {
            event.setCancelled(true);
            return;
        }
        if (event.getEntity() instanceof Player victim
                && matchManager.isFrozenHunter(victim.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBlockBreak(org.bukkit.event.block.BlockBreakEvent event) {
        if (worldManager.isPodiumWorld(event.getBlock().getWorld()) || matchManager.isPaused()
                || (matchManager.gameState() == MatchManager.GameState.WAITING_FOR_RUNNER
                && worldManager.isGameWorld(event.getBlock().getWorld()))
                || matchManager.isFrozenHunter(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBlockPlace(org.bukkit.event.block.BlockPlaceEvent event) {
        if (worldManager.isPodiumWorld(event.getBlock().getWorld()) || matchManager.isPaused()
                || (matchManager.gameState() == MatchManager.GameState.WAITING_FOR_RUNNER
                && worldManager.isGameWorld(event.getBlock().getWorld()))
                || matchManager.isFrozenHunter(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        var anchor = matchManager.frozenLocation(player.getUniqueId());
        if (anchor != null && (event.getTo() == null || event.getTo().getWorld() == null
                || !event.getTo().getWorld().equals(anchor.getWorld())
                || event.getTo().distanceSquared(anchor) > 0.0001)) {
            event.setCancelled(true);
            return;
        }
        if (!matchManager.isFrozenHunter(player.getUniqueId()) || event.getTo() == null) return;
        var spawn = matchManager.hunterSpawn(player.getUniqueId());
        if (event.getTo().getWorld() == null || !event.getTo().getWorld().equals(spawn.getWorld())
                || event.getTo().distanceSquared(spawn) > 0.35 * 0.35) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (event.getEntered() instanceof Player player
                && (matchManager.isPaused() || worldManager.isPodiumWorld(player.getWorld())
                || matchManager.isFrozenHunter(player.getUniqueId()))) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        if (matchManager.isPaused() || worldManager.isPodiumWorld(event.getPlayer().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRunnerPortal(PlayerPortalEvent event) {
        trackerCompassManager.recordRunnerPortal(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        event.deathMessage(null);
        Bukkit.broadcast(RankMessageFormatter.killed(player, player.getKiller(), plugin));
        if (!matchManager.hasPlayer(player.getUniqueId()) || !worldManager.isGameWorld(player.getWorld())) return;
        event.getDrops().removeIf(trackerCompassManager::isTracker);
        if (matchManager.isSpeedrunner(player.getUniqueId())) {
            matchManager.runnerEliminated(player);
            return;
        }
        if (matchManager.isHunter(player.getUniqueId())) {
            matchManager.hunterEliminated(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (matchManager.gameState() == MatchManager.GameState.ENDING) {
            event.setRespawnLocation(worldManager.getPodiumViewerSpawn());
            Bukkit.getScheduler().runTask(plugin, () -> matchManager.preparePodiumViewer(player));
            return;
        }
        Team team = matchManager.team(player.getUniqueId());
        if (team != Team.HUNTER && team != Team.SPECTATOR) return;
        var spawn = team == Team.HUNTER
                ? matchManager.hunterSpawn(player.getUniqueId())
                : worldManager.getCurrentGameWorld().getSpawnLocation();
        event.setRespawnLocation(spawn);
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) return;
            if (team == Team.HUNTER) {
                player.setGameMode(GameMode.SURVIVAL);
                matchManager.hunterRespawned(player);
                trackerCompassManager.giveTracker(player);
            } else {
                player.setGameMode(GameMode.SPECTATOR);
                giveSpectatorTool(player);
                if (matchManager.gameState() != MatchManager.GameState.ENDING) openSpectatorMenu(player);
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPlayerDrop(PlayerDropItemEvent event) {
        ItemStack dropped = event.getItemDrop().getItemStack();
        if (worldManager.isPodiumWorld(event.getPlayer().getWorld()) || matchManager.isPaused()
                || trackerCompassManager.isTracker(dropped) || isSpectatorTool(dropped)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onItemPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player
                && (matchManager.isPaused() || worldManager.isPodiumWorld(player.getWorld()))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && (matchManager.isPaused() || worldManager.isPodiumWorld(player.getWorld()))) {
            event.setCancelled(true);
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder() instanceof SpectatorMenuHolder)) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;
        ItemStack item = event.getCurrentItem();
        if (item == null || !item.hasItemMeta()) return;
        String targetValue = item.getItemMeta().getPersistentDataContainer()
                .get(spectatorTargetKey, PersistentDataType.STRING);
        if (targetValue == null) return;
        UUID targetId;
        try {
            targetId = UUID.fromString(targetValue);
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("A Manhunt spectator menu contained an invalid target UUID.");
            return;
        }
        Player target = Bukkit.getPlayer(targetId);
        if (target == null || !target.isOnline() || !matchManager.isLivingParticipant(targetId)) {
            openSpectatorMenu(player);
            return;
        }
        player.setGameMode(GameMode.SPECTATOR);
        if (!player.teleport(target.getLocation())) {
            player.sendMessage(MINI_MESSAGE.deserialize("<red>Could not teleport to that player.</red>"));
        }
        player.closeInventory();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player
                && (matchManager.isPaused() || worldManager.isPodiumWorld(player.getWorld()))) {
            event.setCancelled(true);
            return;
        }
        if (event.getView().getTopInventory().getHolder() instanceof SpectatorMenuHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        matchManager.playerQuit(event.getPlayer());
    }

    @EventHandler
    public void onEntityDeath(EntityDeathEvent event) {
        if (event.getEntityType() == EntityType.ENDER_DRAGON
                && event.getEntity() instanceof org.bukkit.entity.EnderDragon dragon) {
            matchManager.dragonKilled(dragon);
        }
    }

    private Player attackingPlayer(Entity damager) {
        if (damager instanceof Player player) return player;
        if (!(damager instanceof Projectile projectile)) return null;
        ProjectileSource shooter = projectile.getShooter();
        return shooter instanceof Player player ? player : null;
    }

    private boolean hasPositionChanged(org.bukkit.Location from, org.bukkit.Location to) {
        return !from.getWorld().equals(to.getWorld())
                || from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ();
    }

    private boolean isSpectatorTool(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(spectatorItemKey, PersistentDataType.BYTE);
    }

    private void giveSpectatorTool(Player player) {
        ItemStack tool = new ItemStack(Material.COMPASS);
        ItemMeta meta = tool.getItemMeta();
        meta.displayName(MINI_MESSAGE.deserialize("<aqua>Teleport to a player</aqua>")
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
        meta.getPersistentDataContainer().set(spectatorItemKey, PersistentDataType.BYTE, (byte) 1);
        tool.setItemMeta(meta);
        player.getInventory().setItem(4, tool);
    }

    private void openSpectatorMenu(Player spectator) {
        if (!matchManager.isSpectator(spectator.getUniqueId())) return;
        SpectatorMenuHolder holder = new SpectatorMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, 54,
                plugin.guiTitleBuilder().build(spectator, "main-menu",
                        "<aqua>Teleport to a living player</aqua>"));
        holder.inventory = inventory;
        if (!plugin.guiTitleBuilder().isEnabled("main-menu")) {
            ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
            ItemMeta fillerMeta = filler.getItemMeta();
            fillerMeta.displayName(MINI_MESSAGE.deserialize("")
                    .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            filler.setItemMeta(fillerMeta);
            plugin.guiTitleBuilder().applyCustomModelData(filler, "main-menu", "filler");
            for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, filler);
        }

        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25,
                28, 29, 30, 31, 32, 33, 34, 37, 38, 39, 40, 41, 42, 43,
                46, 47, 48, 49, 50, 51, 52};
        List<Player> targets = matchManager.livingPlayers().stream()
                .filter(player -> !player.getUniqueId().equals(spectator.getUniqueId()))
                .sorted(java.util.Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER))
                .toList();
        for (int index = 0; index < Math.min(slots.length, targets.size()); index++) {
            Player target = targets.get(index);
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            ItemMeta meta = head.getItemMeta();
            meta.displayName(MINI_MESSAGE.deserialize("<yellow>" + MINI_MESSAGE.escapeTags(target.getName())
                    + "</yellow>").decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            meta.getPersistentDataContainer().set(
                    spectatorTargetKey, PersistentDataType.STRING, target.getUniqueId().toString());
            head.setItemMeta(meta);
            plugin.guiTitleBuilder().applyCustomModelData(head, "main-menu", "slot-" + slots[index]);
            inventory.setItem(slots[index], head);
        }
        spectator.openInventory(inventory);
    }

    private static final class SpectatorMenuHolder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
