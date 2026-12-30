package com.voicenation.manhunt.listeners;

import com.voicenation.manhunt.VoiceNationManhunt;
import com.voicenation.manhunt.managers.LobbyQueueManager;
import com.voicenation.manhunt.managers.LobbyQueueManager.RoleChoice;
import com.voicenation.manhunt.managers.MatchSettings;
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
            case "settings" -> openSettingsOverview(player);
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
        if ((holder.menuType == MenuType.PARTY_SETTINGS
                || holder.menuType == MenuType.CATEGORY_OPTIONS && queueManager.isPartyRound())
                && !queueManager.canOpenSettings(player)) return;
        if ((holder.menuType == MenuType.PUBLIC_SETTINGS
                || holder.menuType == MenuType.CATEGORY_OPTIONS && !queueManager.isPartyRound())
                && !queueManager.canVoteSettings(player)) return;
        switch (holder.menuType) {
            case ROLES -> handleRoleClick(player, event.getSlot());
            case PARTY_SETTINGS, PUBLIC_SETTINGS -> handleCategoryClick(player, event.getSlot());
            case CATEGORY_OPTIONS -> handleOptionClick(player, holder.category, event.getSlot());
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
        if (queueManager.isPartyRound() && queueManager.canOpenSettings(player)) {
            player.getInventory().setItem(4, hotbarItem(Material.EMERALD,
                    "<green>Party controls</green>",
                    List.of("<gray>Set all four match rules."), "settings"));
        } else if (!queueManager.isPartyRound()) {
            player.getInventory().setItem(4, hotbarItem(Material.COMPARATOR,
                    "<aqua>Vote on match settings</aqua>",
                    List.of("<gray>Vote on all four match rules."), "settings"));
        } else if (isHotbarItem(player.getInventory().getItem(4))) {
            player.getInventory().setItem(4, null);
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
        LobbyMenuHolder holder = new LobbyMenuHolder(MenuType.ROLES, null);
        Inventory inventory = Bukkit.createInventory(holder, 27,
                MINI_MESSAGE.deserialize("<light_purple>Role selection"));
        holder.inventory = inventory;
        fillMenu(inventory);
        setMenuItem(inventory, 11, Material.DIAMOND_BOOTS, "<green>Speedrunner</green>",
                List.of("<gray>Currently chosen: <white>" + queueManager.roleCount(RoleChoice.SPEEDRUNNER),
                        "<gray>Click to select this role."));
        setMenuItem(inventory, 13, Material.AMETHYST_SHARD, "<yellow>Random</yellow>",
                List.of("<gray>Currently chosen: <white>" + queueManager.roleCount(RoleChoice.RANDOM),
                        "<gray>Click to leave your role to chance."));
        setMenuItem(inventory, 15, Material.IRON_SWORD, "<red>Hunter</red>",
                List.of("<gray>Currently chosen: <white>" + queueManager.roleCount(RoleChoice.HUNTER),
                        "<gray>Click to select this role."));
        player.openInventory(inventory);
    }

    private void openSettingsOverview(Player player) {
        boolean partyRound = queueManager.isPartyRound();
        if (partyRound ? !queueManager.canOpenSettings(player) : !queueManager.canVoteSettings(player)) return;
        MenuType menuType = partyRound ? MenuType.PARTY_SETTINGS : MenuType.PUBLIC_SETTINGS;
        LobbyMenuHolder holder = new LobbyMenuHolder(menuType, null);
        Inventory inventory = Bukkit.createInventory(holder, 27,
                MINI_MESSAGE.deserialize(partyRound ? "<green>Party controls" : "<aqua>Match settings voting"));
        holder.inventory = inventory;
        fillMenu(inventory);
        setMenuItem(inventory, 10, Material.COMPASS, "<aqua>Team ratio</aqua>",
                List.of("<gray>Current: <white>" + queueManager.ratioVoteSummary().option().label(),
                        "<gray>Set the runner-to-hunter ratio."));
        setMenuItem(inventory, 12, Material.CLOCK, "<yellow>Headstart duration</yellow>",
                List.of("<gray>Current: <white>" + queueManager.headstartVoteSummary().option().label(),
                        "<gray>Set the speedrunner headstart."));
        setMenuItem(inventory, 14, Material.TOTEM_OF_UNDYING, "<red>On runner death</red>",
                List.of("<gray>Current: <white>" + queueManager.runnerDeathVoteSummary().option().label(),
                        "<gray>Choose what happens when a runner dies."));
        setMenuItem(inventory, 16, Material.ENDER_EYE, "<light_purple>Portal tracking</light_purple>",
                List.of("<gray>Current: <white>" + queueManager.portalTrackingVoteSummary().option().label(),
                        "<gray>Choose whether portals are tracked."));
        player.openInventory(inventory);
    }

    private void openCategoryOptions(Player player, SettingCategory category) {
        boolean partyRound = queueManager.isPartyRound();
        if (partyRound ? !queueManager.canOpenSettings(player) : !queueManager.canVoteSettings(player)) return;
        LobbyMenuHolder holder = new LobbyMenuHolder(MenuType.CATEGORY_OPTIONS, category);
        Inventory inventory = Bukkit.createInventory(holder, 27,
                MINI_MESSAGE.deserialize(category.title + (partyRound ? " settings" : " voting")));
        holder.inventory = inventory;
        fillMenu(inventory);
        List<?> options = category.options(queueManager);
        int[] optionSlots = centeredOptionSlots(options.size());
        LobbyQueueManager.VoteSummary<?> summary = category.summary(queueManager);
        Object ownVote = category.ownVote(queueManager, player.getUniqueId());
        for (int index = 0; index < options.size(); index++) {
            Object option = options.get(index);
            List<String> lore = new ArrayList<>();
            lore.add("<gray>Current selection: <white>" + category.label(summary.option()));
            if (partyRound) {
                lore.add(option.equals(summary.option()) ? "<green>Currently selected." : "<yellow>Click to set.");
            } else {
                Integer votes = summary.counts().get(option);
                lore.add("<gray>Votes: <white>" + (votes == null ? 0 : votes));
                if (option.equals(ownVote)) lore.add("<green>Your current vote.");
                else lore.add("<yellow>Click to vote.");
            }
            setMenuItem(inventory, optionSlots[index], category.icon, "<aqua>"
                    + category.label(option) + "</aqua>", lore);
        }
        player.openInventory(inventory);
    }

    private void handleRoleClick(Player player, int slot) {
        RoleChoice choice = switch (slot) {
            case 11 -> RoleChoice.SPEEDRUNNER;
            case 13 -> RoleChoice.RANDOM;
            case 15 -> RoleChoice.HUNTER;
            default -> null;
        };
        if (choice != null) {
            queueManager.setRoleChoice(player, choice);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
            player.closeInventory();
            return;
        }
    }

    private void handleCategoryClick(Player player, int slot) {
        SettingCategory category = switch (slot) {
            case 10 -> SettingCategory.RATIO;
            case 12 -> SettingCategory.HEADSTART;
            case 14 -> SettingCategory.DEATH_MODE;
            case 16 -> SettingCategory.PORTAL_TRACKING;
            default -> null;
        };
        if (category != null) openCategoryOptions(player, category);
    }

    private void handleOptionClick(Player player, SettingCategory category, int slot) {
        if (category == null) return;
        List<?> options = category.options(queueManager);
        int[] optionSlots = centeredOptionSlots(options.size());
        int index = -1;
        for (int optionIndex = 0; optionIndex < optionSlots.length; optionIndex++) {
            if (optionSlots[optionIndex] == slot) {
                index = optionIndex;
                break;
            }
        }
        if (index < 0 || index >= options.size() || !category.apply(queueManager, player, options.get(index))) return;
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
        openCategoryOptions(player, category);
    }

    private int[] centeredOptionSlots(int count) {
        return switch (count) {
            case 2 -> new int[]{12, 14};
            case 3 -> new int[]{11, 13, 15};
            case 4 -> new int[]{10, 12, 14, 16};
            case 5 -> new int[]{11, 12, 13, 14, 15};
            case 7 -> new int[]{10, 11, 12, 13, 14, 15, 16};
            default -> throw new IllegalArgumentException("Unsupported centered GUI option count: " + count);
        };
    }

    private void fillMenu(Inventory inventory) {
        ItemStack filler = createItem(Material.GRAY_STAINED_GLASS_PANE, "", List.of());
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

    private enum MenuType { ROLES, PARTY_SETTINGS, PUBLIC_SETTINGS, CATEGORY_OPTIONS }

    private enum SettingCategory {
        RATIO("Team ratio", Material.COMPASS),
        HEADSTART("Headstart duration", Material.CLOCK),
        DEATH_MODE("On runner death", Material.TOTEM_OF_UNDYING),
        PORTAL_TRACKING("Portal tracking", Material.ENDER_EYE);

        private final String title;
        private final Material icon;

        SettingCategory(String title, Material icon) {
            this.title = title;
            this.icon = icon;
        }

        private List<?> options(LobbyQueueManager manager) {
            return switch (this) {
                case RATIO -> manager.ratioOptions();
                case HEADSTART -> List.of(MatchSettings.HeadstartOption.values());
                case DEATH_MODE -> List.of(MatchSettings.RunnerDeathMode.values());
                case PORTAL_TRACKING -> List.of(MatchSettings.PortalTrackingMode.values());
            };
        }

        private LobbyQueueManager.VoteSummary<?> summary(LobbyQueueManager manager) {
            return switch (this) {
                case RATIO -> manager.ratioVoteSummary();
                case HEADSTART -> manager.headstartVoteSummary();
                case DEATH_MODE -> manager.runnerDeathVoteSummary();
                case PORTAL_TRACKING -> manager.portalTrackingVoteSummary();
            };
        }

        private Object ownVote(LobbyQueueManager manager, java.util.UUID playerId) {
            return switch (this) {
                case RATIO -> manager.ratioVoteFor(playerId);
                case HEADSTART -> manager.headstartVoteFor(playerId);
                case DEATH_MODE -> manager.runnerDeathVoteFor(playerId);
                case PORTAL_TRACKING -> manager.portalTrackingVoteFor(playerId);
            };
        }

        private String label(Object option) {
            return switch (this) {
                case RATIO -> ((MatchSettings.RatioOption) option).label();
                case HEADSTART -> ((MatchSettings.HeadstartOption) option).label();
                case DEATH_MODE -> ((MatchSettings.RunnerDeathMode) option).label();
                case PORTAL_TRACKING -> ((MatchSettings.PortalTrackingMode) option).label();
            };
        }

        private boolean apply(LobbyQueueManager manager, Player player, Object option) {
            return switch (this) {
                case RATIO -> manager.setRatio(player, (MatchSettings.RatioOption) option);
                case HEADSTART -> manager.setHeadstart(player, (MatchSettings.HeadstartOption) option);
                case DEATH_MODE -> manager.setRunnerDeathMode(player, (MatchSettings.RunnerDeathMode) option);
                case PORTAL_TRACKING -> manager.setPortalTrackingMode(
                        player, (MatchSettings.PortalTrackingMode) option);
            };
        }
    }

    private static final class LobbyMenuHolder implements InventoryHolder {
        private final MenuType menuType;
        private final SettingCategory category;
        private Inventory inventory;

        private LobbyMenuHolder(MenuType menuType, SettingCategory category) {
            this.menuType = menuType;
            this.category = category;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
