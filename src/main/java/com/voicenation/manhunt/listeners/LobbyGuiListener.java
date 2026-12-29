package com.voicenation.manhunt.listeners;

import com.voicenation.manhunt.VoiceNationManhunt;
import com.voicenation.manhunt.managers.LobbyQueueManager;
import com.voicenation.manhunt.managers.LobbyQueueManager.RatioOption;
import com.voicenation.manhunt.managers.LobbyQueueManager.RoleChoice;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

public final class LobbyGuiListener implements Listener {
    private static final String WAITING_LOBBY = "waiting_lobby";
    private static final String PREFIX =
            "<gradient:#E03CE0:#FF55FF><bold>VoiceNation</bold></gradient> <dark_gray>┃ <gray>";
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final VoiceNationManhunt plugin;
    private final LobbyQueueManager queueManager;
    private final NamespacedKey hotbarItemKey;

    public LobbyGuiListener(VoiceNationManhunt plugin, LobbyQueueManager queueManager) {
        this.plugin = plugin;
        this.queueManager = queueManager;
        this.hotbarItemKey = new NamespacedKey(plugin, "lobby_hotbar_item");
    }

    public void refreshOnlineHotbars() {
        for (Player player : Bukkit.getOnlinePlayers()) refreshHotbar(player);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (isWaitingLobby(player)) queueManager.refreshPartyData(player);
        refreshHotbar(player);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        queueManager.playerQuit(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (isWaitingLobby(event.getFrom()) && !isWaitingLobby(player)) {
            queueManager.playerLeftLobby(player);
            removeHotbarItems(player);
        } else if (!isWaitingLobby(event.getFrom()) && isWaitingLobby(player)) {
            queueManager.refreshPartyData(player);
        }
        refreshHotbar(player);
    }

    @EventHandler
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (event.getPlayer().isOnline()) refreshHotbar(event.getPlayer());
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onHotbarInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (!isWaitingLobby(player) || event.getHand() == null) return;
        String itemAction = hotbarAction(event.getItem());
        if (itemAction == null) return;
        event.setCancelled(true);
        if (event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
        switch (itemAction) {
            case "roles" -> openRoleSelection(player);
            case "settings" -> openSettings(player);
            case "ratios" -> openRatioVoting(player);
            case "hub" -> plugin.connectToHub(player);
            default -> { }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder() instanceof LobbyMenuHolder holder)) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != event.getView().getTopInventory()
                || !isWaitingLobby(player)) return;
        if (holder.menuType == MenuType.SETTINGS && !queueManager.canOpenSettings(player)) return;
        switch (holder.menuType) {
            case ROLES -> handleRoleClick(player, event.getSlot());
            case SETTINGS -> handleSettingsClick(player, event.getSlot());
            case RATIOS -> handleRatioClick(player, event.getSlot());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof LobbyMenuHolder) {
            event.setCancelled(true);
        }
    }

    private void refreshHotbar(Player player) {
        if (!isWaitingLobby(player)) {
            removeHotbarItems(player);
            return;
        }
        queueManager.requestPartyData(player);
        if (!queueManager.playerEnteredLobby(player)) {
            removeHotbarItems(player);
            return;
        }
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            removeHotbarItems(player);
            return;
        }
        player.getInventory().setItem(0, hotbarItem(Material.NETHER_STAR,
                "<gradient:#E03CE0:#FF55FF>Role selection</gradient>",
                List.of("<gray>Choose your preferred role."), "roles"));
        player.getInventory().setItem(8, hotbarItem(Material.RED_BED,
                "<red>Back to Lobby</red>",
                List.of("<gray>Connect to the network lobby."), "hub"));
        if (queueManager.canOpenSettings(player)) {
            player.getInventory().setItem(4, hotbarItem(Material.EMERALD,
                    "<green>Party settings & start</green>",
                    List.of("<gray>Control the queue and team ratio."), "settings"));
        } else {
            player.getInventory().setItem(4, hotbarItem(Material.PAPER,
                    "<aqua>Vote team ratio</aqua>",
                    List.of("<gray>Choose the speedrunner-to-hunter ratio."), "ratios"));
        }
    }

    private void removeHotbarItems(Player player) {
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            if (isHotbarItem(contents[slot])) player.getInventory().setItem(slot, null);
        }
    }

    private ItemStack hotbarItem(Material material, String name, List<String> lore, String action) {
        ItemStack item = createItem(material, name, lore);
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(hotbarItemKey, PersistentDataType.STRING, action);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createItem(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(MINI_MESSAGE.deserialize(name)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
        meta.lore(lore.stream().map(line -> MINI_MESSAGE.deserialize(line)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)).toList());
        item.setItemMeta(meta);
        return item;
    }

    private void openRoleSelection(Player player) {
        queueManager.requestPartyData(player);
        LobbyMenuHolder holder = new LobbyMenuHolder(MenuType.ROLES);
        Inventory inventory = Bukkit.createInventory(holder, 27,
                MINI_MESSAGE.deserialize("<light_purple>Role selection"));
        holder.inventory = inventory;
        fillMenu(inventory);
        setMenuItem(inventory, 11, Material.DIAMOND_BOOTS, "<green>Speedrunner</green>",
                List.of("<gray>Currently chosen: <white>" + queueManager.roleCount(RoleChoice.SPEEDRUNNER),
                        "<gray>Click to select this role."));
        setMenuItem(inventory, 13, Material.IRON_SWORD, "<red>Hunter</red>",
                List.of("<gray>Currently chosen: <white>" + queueManager.roleCount(RoleChoice.HUNTER),
                        "<gray>Click to select this role."));
        setMenuItem(inventory, 15, Material.AMETHYST_SHARD, "<yellow>Random</yellow>",
                List.of("<gray>Currently chosen: <white>" + queueManager.roleCount(RoleChoice.RANDOM),
                        "<gray>Click to leave your role to chance."));
        player.openInventory(inventory);
    }

    private void openSettings(Player player) {
        if (!queueManager.canOpenSettings(player)) return;
        queueManager.requestPartyData(player);
        LobbyMenuHolder holder = new LobbyMenuHolder(MenuType.SETTINGS);
        Inventory inventory = Bukkit.createInventory(holder, 27, MINI_MESSAGE.deserialize("<green>Party controls"));
        holder.inventory = inventory;
        fillMenu(inventory);
        setMenuItem(inventory, 11, Material.EMERALD, "<green>Start in 5 seconds</green>",
                List.of("<gray>Shorten or start the countdown.",
                        "<gray>Requires at least " + queueManager.minPlayers() + " players."));
        setMenuItem(inventory, 13, Material.CLOCK, "<yellow>Extend by 15 seconds</yellow>",
                List.of("<gray>Current countdown: <white>" + queueManager.secondsRemaining() + "s",
                        "<gray>Maximum countdown: <white>180s"));
        setMenuItem(inventory, 15, Material.PAPER, "<aqua>Team ratio voting</aqua>",
                List.of("<gray>Current result: <white>" + queueManager.currentRatioLabel(),
                        "<gray>Open all seven ratio options."));
        boolean autoStart = queueManager.autoStartEnabled();
        setMenuItem(inventory, 17, autoStart ? Material.LIME_DYE : Material.GRAY_DYE,
                autoStart ? "<green>Auto-Start: ON</green>" : "<gray>Auto-Start: OFF</gray>",
                List.of("<gray>Automatically start when enough players join.",
                        "<yellow>Click to turn it " + (autoStart ? "off." : "on.")));
        player.openInventory(inventory);
    }

    private void openRatioVoting(Player player) {
        LobbyMenuHolder holder = new LobbyMenuHolder(MenuType.RATIOS);
        Inventory inventory = Bukkit.createInventory(holder, 27, MINI_MESSAGE.deserialize("<aqua>Team ratio voting"));
        holder.inventory = inventory;
        fillMenu(inventory);
        LobbyQueueManager.RatioVoteSummary summary = queueManager.ratioVoteSummary();
        List<RatioOption> options = queueManager.ratioOptions();
        for (int index = 0; index < options.size(); index++) {
            RatioOption option = options.get(index);
            List<String> lore = new ArrayList<>();
            lore.add("<gray>Current result: <white>" + summary.option().label());
            lore.add("<gray>Votes: <white>" + summary.counts().getOrDefault(option, 0));
            RatioOption ownVote = queueManager.ratioVoteFor(player.getUniqueId());
            if (option == ownVote) lore.add("<green>Your current vote.");
            else if (queueManager.canVoteRatio(player)) lore.add("<yellow>Click to vote.");
            else lore.add("<dark_gray>You cannot vote in this round.");
            setMenuItem(inventory, 10 + index, Material.PAPER, "<aqua>" + option.label() + "</aqua>", lore);
        }
        player.openInventory(inventory);
    }

    private void handleRoleClick(Player player, int slot) {
        RoleChoice choice = switch (slot) {
            case 11 -> RoleChoice.SPEEDRUNNER;
            case 13 -> RoleChoice.HUNTER;
            case 15 -> RoleChoice.RANDOM;
            default -> null;
        };
        if (choice != null) {
            queueManager.setRoleChoice(player, choice);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
            player.closeInventory();
            return;
        }
    }

    private void handleSettingsClick(Player player, int slot) {
        if (!queueManager.canOpenSettings(player)) return;
        if (slot == 11) {
            if (queueManager.startManually(player)) {
                player.sendMessage(MINI_MESSAGE.deserialize(PREFIX
                        + "The countdown has been started or shortened to 5 seconds."));
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
                player.closeInventory();
            }
            return;
        }
        if (slot == 13) {
            if (queueManager.extendCountdown(player)) {
                player.sendMessage(MINI_MESSAGE.deserialize(PREFIX + "The countdown was extended by 15 seconds."));
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
                openSettings(player);
            }
            return;
        }
        if (slot == 15) {
            openRatioVoting(player);
            return;
        }
        if (slot == 17) {
            boolean enabled = !queueManager.autoStartEnabled();
            if (queueManager.setAutoStart(player, enabled)) {
                player.sendMessage(MINI_MESSAGE.deserialize(PREFIX
                        + "Auto-Start is now " + (enabled ? "<green>ON</green>." : "<gray>OFF</gray>.")));
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
                openSettings(player);
            }
        }
    }

    private void handleRatioClick(Player player, int slot) {
        if (slot < 10 || slot > 16) return;
        int index = slot - 10;
        List<RatioOption> options = queueManager.ratioOptions();
        if (index >= options.size() || !queueManager.castRatioVote(player, options.get(index))) return;
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
        openRatioVoting(player);
    }

    private void fillMenu(Inventory inventory) {
        ItemStack filler = createItem(Material.GRAY_STAINED_GLASS_PANE, "<dark_gray> </dark_gray>", List.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, filler);
    }

    private void setMenuItem(Inventory inventory, int slot, Material material, String name, List<String> lore) {
        inventory.setItem(slot, createItem(material, name, lore));
    }

    private String hotbarAction(ItemStack item) {
        if (!isHotbarItem(item)) return null;
        return item.getItemMeta().getPersistentDataContainer().get(hotbarItemKey, PersistentDataType.STRING);
    }

    private boolean isHotbarItem(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(hotbarItemKey, PersistentDataType.STRING);
    }

    private boolean isWaitingLobby(Player player) {
        return player.getWorld().getName().equalsIgnoreCase(WAITING_LOBBY);
    }

    private boolean isWaitingLobby(org.bukkit.World world) {
        return world.getName().equalsIgnoreCase(WAITING_LOBBY);
    }

    private enum MenuType { ROLES, SETTINGS, RATIOS }

    private static final class LobbyMenuHolder implements InventoryHolder {
        private final MenuType menuType;
        private Inventory inventory;

        private LobbyMenuHolder(MenuType menuType) {
            this.menuType = menuType;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
