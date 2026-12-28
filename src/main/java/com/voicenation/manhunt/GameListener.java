package com.voicenation.manhunt;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.event.block.Action;

public final class GameListener implements Listener {
    private final VoiceNationManhunt plugin;
    private final GameManager game;

    public GameListener(VoiceNationManhunt plugin) {
        this.plugin = plugin;
        game = plugin.gameManager();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.synchronizePlaytime(event.getPlayer());
        game.onJoin(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        plugin.synchronizePlaytime(event.getPlayer());
        game.onQuit(event.getPlayer());
    }

    @EventHandler
    public void onBlockBreak(BlockBreakEvent event) {
        if (!game.mayBuild(event.getPlayer(), event.getBlock().getWorld())) event.setCancelled(true);
    }

    @EventHandler
    public void onBlockPlace(BlockPlaceEvent event) {
        if (!game.mayBuild(event.getPlayer(), event.getBlock().getWorld())) event.setCancelled(true);
    }

    @EventHandler
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && game.shouldCancelDamage(player)) event.setCancelled(true);
    }

    @EventHandler
    public void onPlayerDamage(EntityDamageByEntityEvent event) {
        if (event.getEntity() instanceof Player victim && event.getDamager() instanceof Player attacker
                && game.shouldCancelPvp(attacker, victim)) event.setCancelled(true);
    }

    @EventHandler
    public void onFoodChange(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player && game.shouldCancelDamage(player)) event.setCancelled(true);
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent event) {
        ItemStack item = event.getItemDrop().getItemStack();
        if (game.isTracker(item) || (event.getPlayer().getWorld().getName()
                .equals(plugin.getConfig().getString("waiting-lobby.world", "waiting_lobby"))
                && !allowedCreativeAdmin(event.getPlayer()))) event.setCancelled(true);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = event.getItem();
        if (item == null || !item.hasItemMeta()) return;
        String key = item.getItemMeta().getPersistentDataContainer().get(
                new org.bukkit.NamespacedKey(plugin, "item"), PersistentDataType.STRING);
        if (key == null) {
            if (game.isTracker(item)) {
                event.setCancelled(true);
                game.useTracker(event.getPlayer());
            }
            return;
        }
        event.setCancelled(true);
        switch (key) {
            case "tracker" -> game.useTracker(event.getPlayer());
            case "role" -> game.openRoleMenu(event.getPlayer());
            case "hub" -> plugin.connectToHub(event.getPlayer());
            case "private-start" -> game.startPrivateRound(event.getPlayer());
            case "spectator-menu" -> game.openSpectatorMenu(event.getPlayer());
            default -> { }
        }
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (game.isGui(event.getView().getTopInventory())) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
                game.onInventoryClick(player, event.getView().getTopInventory(), event.getRawSlot());
            }
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (game.shouldFreeze(event.getPlayer()) && event.getTo() != null
                && (event.getFrom().getX() != event.getTo().getX()
                || event.getFrom().getY() != event.getTo().getY()
                || event.getFrom().getZ() != event.getTo().getZ())) {
            event.setTo(event.getFrom());
        }
    }

    @EventHandler
    public void onPortal(PlayerPortalEvent event) {
        Location destination = event.getTo();
        if (destination != null) game.onPortal(event.getPlayer(), destination);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        game.onPlayerDeath(event.getEntity());
    }

    @EventHandler
    public void onDragonDeath(EntityDeathEvent event) {
        if (event.getEntity() instanceof EnderDragon dragon) game.onDragonDeath(dragon.getWorld());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerRespawnEvent event) {
        event.setRespawnLocation(game.respawnLocation(event.getPlayer()));
        game.onRespawn(event.getPlayer());
    }

    private boolean allowedCreativeAdmin(Player player) {
        return player.getGameMode() == GameMode.CREATIVE && player.hasPermission("voicenation.manhunt.admin");
    }
}
