package com.voicenation.manhunt;

import com.voicenation.manhunt.database.DatabaseManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.CompassMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

public final class GameManager {
    private static final String TRACKER_KEY = "tracker";
    private static final String ROLE_KEY = "role";
    private static final String HUB_KEY = "hub";
    private static final String PRIVATE_KEY = "private-start";
    private static final String SPECTATOR_KEY = "spectator-menu";

    private final JavaPlugin plugin;
    private final VoidWorldManager voidWorlds;
    private final DatabaseManager database;
    private final Map<UUID, PlayerRole> roles = new HashMap<>();
    private final Map<UUID, RolePreference> preferences = new HashMap<>();
    private final Map<UUID, String> roundNames = new HashMap<>();
    private final Map<String, Location> lastPortals = new HashMap<>();
    private final Map<UUID, Long> lastCompassUse = new HashMap<>();
    private final Set<UUID> aliveHunters = new HashSet<>();
    private final NamespacedKey itemKey;
    private BukkitTask ticker;
    private GameState state = GameState.WAITING;
    private UUID speedrunner;
    private UUID reservedLeader;
    private int countdown;
    private int headstartCountdown;
    private long roundStartedAt;

    public GameManager(JavaPlugin plugin, VoidWorldManager voidWorlds, DatabaseManager database) {
        this.plugin = plugin;
        this.voidWorlds = voidWorlds;
        this.database = database;
        itemKey = new NamespacedKey(plugin, "item");
        ticker = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    public GameState state() {
        return state;
    }

    public PlayerRole role(UUID uuid) {
        return roles.getOrDefault(uuid, PlayerRole.WAITING);
    }

    public String rolePlaceholder(UUID uuid) {
        return switch (role(uuid)) {
            case SPEEDRUNNER -> "<green>Speedrunner</green>";
            case HUNTER -> "<red>Hunter</red>";
            case SPECTATOR -> "<gray>Spectator</gray>";
            case WAITING -> "<yellow>Waiting</yellow>";
        };
    }

    public String statePlaceholder() {
        return switch (state) {
            case WAITING -> "Waiting";
            case STARTING -> "Starting";
            case HEADSTART -> "Headstart";
            case INGAME -> "Ingame";
            case ENDING -> "Ending";
        };
    }

    public String timePlaceholder() {
        long seconds = switch (state) {
            case HEADSTART -> headstartCountdown;
            case INGAME, ENDING -> Math.max(0, (System.currentTimeMillis() - roundStartedAt) / 1000);
            default -> 0;
        };
        long hours = seconds / 3600;
        long minutes = seconds % 3600 / 60;
        long remainder = seconds % 60;
        return hours > 0 ? "%02d:%02d:%02d".formatted(hours, minutes, remainder)
                : "%02d:%02d".formatted(minutes, remainder);
    }

    public String alivePlaceholder() {
        if (state == GameState.WAITING || state == GameState.STARTING) return waitingPlayers().size() + " players";
        return (speedrunner != null && isOnline(speedrunner) ? 1 : 0) + "v" + aliveHunters.size();
    }

    public void onJoin(Player player) {
        if (state == GameState.WAITING || state == GameState.STARTING) {
            roles.put(player.getUniqueId(), PlayerRole.WAITING);
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline() || !isWaitingState()) return;
                player.teleport(voidWorlds.waitingLobbySpawn());
                preparePlayer(player, GameMode.ADVENTURE);
                giveWaitingItems(player);
            });
        } else {
            roles.put(player.getUniqueId(), PlayerRole.SPECTATOR);
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline()) return;
                preparePlayer(player, GameMode.SPECTATOR);
                player.getInventory().clear();
                giveSpectatorMenu(player);
                player.sendMessage(Text.message("<yellow>The round is already in progress. You are spectating."));
            });
        }
    }

    public void onQuit(Player player) {
        UUID uuid = player.getUniqueId();
        roles.remove(uuid);
        preferences.remove(uuid);
        if (state == GameState.HEADSTART || state == GameState.INGAME) {
            if (uuid.equals(speedrunner)) {
                endRound(false, null, player.getName() + " left the game.");
            } else if (aliveHunters.remove(uuid) && aliveHunters.isEmpty()) {
                endRound(true, speedrunner, "All hunters left the game.");
            }
        }
        if (uuid.equals(reservedLeader)) reservedLeader = null;
        if (state == GameState.STARTING && waitingPlayers().size() < minPlayers()) resetCountdown();
    }

    public void selectPreference(Player player, RolePreference preference) {
        if (!isWaitingState()) {
            player.sendMessage(Text.message("<red>Roles can only be selected in the waiting lobby."));
            return;
        }
        preferences.put(player.getUniqueId(), preference);
        player.closeInventory();
        player.sendMessage(Text.message("<green>Your role preference is set to "
                + Text.escape(preference.name().toLowerCase(Locale.ROOT)) + "."));
    }

    public void openRoleMenu(Player player) {
        ManhuntGuiHolder holder = new ManhuntGuiHolder(ManhuntGuiHolder.Type.ROLE);
        Inventory inventory = Bukkit.createInventory(holder, 27,
                Component.text("Choose a role", NamedTextColor.LIGHT_PURPLE));
        holder.inventory(inventory);
        inventory.setItem(11, guiItem(Material.IRON_BOOTS, "<green>Speedrunner",
                "Choose Speedrunner when the round starts.", "speedrunner"));
        inventory.setItem(13, guiItem(Material.IRON_SWORD, "<red>Hunter",
                "Choose Hunter when the round starts.", "hunter"));
        inventory.setItem(15, guiItem(Material.NETHER_STAR, "<yellow>Random",
                "Let the game choose your role.", "random"));
        player.openInventory(inventory);
    }

    public void openSpectatorMenu(Player player) {
        ManhuntGuiHolder holder = new ManhuntGuiHolder(ManhuntGuiHolder.Type.SPECTATOR);
        Inventory inventory = Bukkit.createInventory(holder, 54,
                Component.text("Teleport to a player", NamedTextColor.GRAY));
        holder.inventory(inventory);
        int slot = 0;
        for (Player target : alivePlayers()) {
            if (slot >= inventory.getSize()) break;
            ItemStack item = new ItemStack(Material.PLAYER_HEAD);
            ItemMeta meta = item.getItemMeta();
            meta.displayName(Component.text(target.getName(), NamedTextColor.GREEN)
                    .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
            meta.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, target.getUniqueId().toString());
            item.setItemMeta(meta);
            inventory.setItem(slot++, item);
        }
        if (slot == 0) {
            inventory.setItem(22, guiItem(Material.BARRIER, "<gray>No living players", "There is nobody to spectate.", ""));
        }
        player.openInventory(inventory);
    }

    public void handleGuiClick(Player player, Inventory inventory, int rawSlot) {
        if (!(inventory.getHolder(false) instanceof ManhuntGuiHolder holder)
                || rawSlot < 0 || rawSlot >= inventory.getSize()) return;
        ItemStack item = inventory.getItem(rawSlot);
        if (item == null || !item.hasItemMeta()) return;
        String data = item.getItemMeta().getPersistentDataContainer().get(itemKey, PersistentDataType.STRING);
        if (holder.type() == ManhuntGuiHolder.Type.ROLE && data != null) {
            switch (data) {
                case "speedrunner" -> selectPreference(player, RolePreference.SPEEDRUNNER);
                case "hunter" -> selectPreference(player, RolePreference.HUNTER);
                case "random" -> selectPreference(player, RolePreference.RANDOM);
                default -> { }
            }
        } else if (holder.type() == ManhuntGuiHolder.Type.SPECTATOR && data != null) {
            try {
                Player target = Bukkit.getPlayer(UUID.fromString(data));
                if (target != null && target.isOnline() && isAlive(target.getUniqueId())) {
                    player.teleport(target.getLocation());
                    player.sendMessage(Text.message("<gray>Teleported to " + Text.escape(target.getName()) + "."));
                    player.closeInventory();
                }
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().log(Level.WARNING, "Invalid spectator target UUID in menu.", exception);
            }
        }
    }

    public boolean isGui(Inventory inventory) {
        return inventory.getHolder(false) instanceof ManhuntGuiHolder;
    }

    public void reservePrivateParty(boolean enabled, UUID leader) {
        if (enabled) {
            if (leader == null) {
                plugin.getLogger().warning("Ignored an invalid PARTY_RESERVE_PRIVATE reservation request.");
                return;
            }
            if (!isWaitingState()) {
                Player leaderPlayer = Bukkit.getPlayer(leader);
                if (leaderPlayer != null) {
                    leaderPlayer.sendMessage(Text.message("<red>This Manhunt server is already running a round."));
                }
                return;
            }
            reservedLeader = leader;
            if (state == GameState.STARTING) resetCountdown();
            Player leaderPlayer = Bukkit.getPlayer(leader);
            if (leaderPlayer != null) {
                giveWaitingItems(leaderPlayer);
                leaderPlayer.sendMessage(Text.message("<green>This server is reserved for your private party."));
            }
        } else if (reservedLeader != null && reservedLeader.equals(leader)) {
            reservedLeader = null;
            Player leaderPlayer = Bukkit.getPlayer(leader);
            if (leaderPlayer != null) {
                leaderPlayer.getInventory().removeItem(privateStartItem());
                leaderPlayer.sendMessage(Text.message("<gray>The private Manhunt reservation has been released."));
            }
        }
    }

    public void startPrivateRound(Player player) {
        if (!player.getUniqueId().equals(reservedLeader)) {
            player.sendMessage(Text.message("<red>Only the party leader can start this private round."));
            return;
        }
        if (!isWaitingState() || waitingPlayers().size() < minPlayers()) {
            player.sendMessage(Text.message("<red>Not enough players are available to start the round."));
            return;
        }
        startRound();
    }

    public boolean shouldFreeze(Player player) {
        return state == GameState.HEADSTART && role(player.getUniqueId()) == PlayerRole.HUNTER;
    }

    public boolean mayBuild(Player player, World world) {
        if (world.getName().equals(plugin.getConfig().getString("waiting-lobby.world", "waiting_lobby"))
                && isWaitingState()) return isAdminBuildAllowed(player);
        return !(state == GameState.HEADSTART && role(player.getUniqueId()) == PlayerRole.HUNTER);
    }

    public boolean shouldCancelDamage(Player player) {
        if (isWaitingState() && player.getWorld().getName()
                .equals(plugin.getConfig().getString("waiting-lobby.world", "waiting_lobby"))) {
            return !isAdminBuildAllowed(player);
        }
        return state == GameState.HEADSTART && role(player.getUniqueId()) == PlayerRole.HUNTER;
    }

    public boolean shouldCancelPvp(Player attacker, Player victim) {
        if (state == GameState.HEADSTART) return true;
        return isWaitingState() && !isAdminBuildAllowed(attacker);
    }

    public boolean isTracker(ItemStack item) {
        return item != null && item.getType() == Material.COMPASS && item.hasItemMeta()
                && TRACKER_KEY.equals(item.getItemMeta().getPersistentDataContainer()
                .get(itemKey, PersistentDataType.STRING));
    }

    public void useTracker(Player hunter) {
        if (role(hunter.getUniqueId()) != PlayerRole.HUNTER
                || (state != GameState.HEADSTART && state != GameState.INGAME)) return;
        long now = System.currentTimeMillis();
        long cooldown = Math.max(0, plugin.getConfig().getLong("compass-cooldown-ms", 1000));
        long last = lastCompassUse.getOrDefault(hunter.getUniqueId(), 0L);
        if (now - last < cooldown) return;
        lastCompassUse.put(hunter.getUniqueId(), now);
        Player runner = speedrunner == null ? null : Bukkit.getPlayer(speedrunner);
        if (runner == null || !runner.isOnline()) return;

        Location target;
        if (hunter.getWorld().equals(runner.getWorld())) {
            target = runner.getLocation();
            hunter.sendActionBar(Text.component("<red>Speedrunner: <white>"
                    + Math.round(hunter.getLocation().distance(target)) + " blocks"));
        } else {
            target = lastPortals.get(hunter.getWorld().getName());
            if (target == null || target.getWorld() == null || !target.getWorld().equals(hunter.getWorld())) {
                hunter.sendActionBar(Text.component("<gray>The Speedrunner has not used a portal in this dimension."));
                return;
            }
            hunter.sendActionBar(Text.component("<yellow>Last portal: <white>"
                    + Math.round(hunter.getLocation().distance(target)) + " blocks"));
        }
        ItemStack item = hunter.getInventory().getItemInMainHand();
        if (!isTracker(item)) item = hunter.getInventory().getItemInOffHand();
        if (item == null || !item.hasItemMeta()) return;
        CompassMeta meta = (CompassMeta) item.getItemMeta();
        meta.setLodestone(target);
        meta.setLodestoneTracked(false);
        item.setItemMeta(meta);
    }

    public void onPortal(Player player, Location destination) {
        if (player.getUniqueId().equals(speedrunner) && destination != null && destination.getWorld() != null) {
            lastPortals.put(destination.getWorld().getName(), destination.clone());
        }
    }

    public Location respawnLocation(Player player) {
        if (role(player.getUniqueId()) == PlayerRole.HUNTER && state != GameState.ENDING) {
            World world = Bukkit.getWorld("world");
            if (world != null) return world.getSpawnLocation();
        }
        return voidWorlds.waitingLobbySpawn();
    }

    public void onRespawn(Player player) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) return;
            if (state == GameState.HEADSTART || state == GameState.INGAME) {
                if (role(player.getUniqueId()) == PlayerRole.HUNTER && aliveHunters.contains(player.getUniqueId())) {
                    player.setGameMode(GameMode.SURVIVAL);
                    player.setHealth(player.getMaxHealth());
                    player.setFoodLevel(20);
                    giveTracker(player);
                    if (state == GameState.HEADSTART) freezeHunter(player);
                } else {
                    player.setGameMode(GameMode.SPECTATOR);
                    roles.put(player.getUniqueId(), PlayerRole.SPECTATOR);
                    giveSpectatorMenu(player);
                }
            } else {
                player.setGameMode(GameMode.ADVENTURE);
                giveWaitingItems(player);
            }
        });
    }

    public void onPlayerDeath(Player player) {
        UUID uuid = player.getUniqueId();
        if (state != GameState.HEADSTART && state != GameState.INGAME) return;
        if (uuid.equals(speedrunner)) {
            endRound(false, null, "The Speedrunner was eliminated.");
        } else if (aliveHunters.remove(uuid)) {
            roles.put(uuid, PlayerRole.SPECTATOR);
        }
    }

    public void onDragonDeath(World world) {
        if (state == GameState.INGAME && world.getEnvironment() == World.Environment.THE_END) {
            endRound(true, speedrunner, "The Ender Dragon was defeated.");
        }
    }

    public void onInventoryClick(Player player, Inventory clicked, int rawSlot) {
        if (isGui(clicked)) handleGuiClick(player, clicked, rawSlot);
    }

    public void close() {
        if (ticker != null) ticker.cancel();
    }

    public boolean shouldResetWorlds() {
        return state == GameState.HEADSTART || state == GameState.INGAME || state == GameState.ENDING;
    }

    private void tick() {
        switch (state) {
            case WAITING -> {
                if (reservedLeader == null && waitingPlayers().size() >= minPlayers()) {
                    state = GameState.STARTING;
                    countdown = lobbyCountdown();
                    broadcast("<green>Enough players joined. The round starts in <white>" + countdown + " seconds.");
                }
            }
            case STARTING -> {
                if (waitingPlayers().size() < minPlayers()) {
                    resetCountdown();
                    return;
                }
                countdown--;
                countdownFeedback(countdown);
                if (countdown <= 0) startRound();
            }
            case HEADSTART -> {
                headstartCountdown--;
                broadcastActionBar("<yellow>Hunter headstart: <white>" + headstartCountdown + "s");
                if (headstartCountdown <= 0) {
                    state = GameState.INGAME;
                    for (UUID hunter : aliveHunters) {
                        Player player = Bukkit.getPlayer(hunter);
                        if (player != null) {
                            player.removePotionEffect(PotionEffectType.SLOWNESS);
                            player.removePotionEffect(PotionEffectType.BLINDNESS);
                        }
                    }
                    broadcast("<green>The Speedrunner is released. Hunt them down!");
                }
            }
            default -> { }
        }
    }

    private void startRound() {
        List<Player> players = waitingPlayers();
        if (players.size() < minPlayers()) {
            resetCountdown();
            return;
        }
        if (players.size() > maxPlayers()) players = new ArrayList<>(players.subList(0, maxPlayers()));
        List<Player> requested = players.stream()
                .filter(player -> preferences.get(player.getUniqueId()) == RolePreference.SPEEDRUNNER).toList();
        List<Player> candidates = requested.isEmpty() ? players : requested;
        Player runner = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
        speedrunner = runner.getUniqueId();
        roles.clear();
        aliveHunters.clear();
        roundNames.clear();
        lastPortals.clear();
        for (Player player : players) {
            roundNames.put(player.getUniqueId(), player.getName());
            if (player.equals(runner)) {
                roles.put(player.getUniqueId(), PlayerRole.SPEEDRUNNER);
            } else {
                roles.put(player.getUniqueId(), PlayerRole.HUNTER);
                aliveHunters.add(player.getUniqueId());
            }
        }
        World gameWorld = Bukkit.getWorld("world");
        if (gameWorld == null) gameWorld = new WorldCreator("world").createWorld();
        if (gameWorld == null) {
            plugin.getLogger().severe("Could not load the Manhunt game world.");
            resetCountdown();
            return;
        }
        Location spawn = gameWorld.getSpawnLocation();
        for (Player player : players) {
            player.closeInventory();
            player.getInventory().clear();
            player.setGameMode(GameMode.SURVIVAL);
            player.setHealth(player.getMaxHealth());
            player.setFoodLevel(20);
            player.setSaturation(20);
            player.setFireTicks(0);
            player.teleport(spawn);
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (players.contains(player)) continue;
            roles.put(player.getUniqueId(), PlayerRole.SPECTATOR);
            player.getInventory().clear();
            player.setGameMode(GameMode.SPECTATOR);
            player.teleport(spawn);
            giveSpectatorMenu(player);
        }
        state = GameState.HEADSTART;
        headstartCountdown = Math.max(0, plugin.getConfig().getInt("headstart-seconds", 30));
        roundStartedAt = System.currentTimeMillis();
        for (UUID hunterId : aliveHunters) {
            Player hunter = Bukkit.getPlayer(hunterId);
            if (hunter != null) {
                freezeHunter(hunter);
                giveTracker(hunter);
            }
        }
        broadcast("<green>Round started. <yellow>" + Text.escape(runner.getName())
                + " <gray>is the Speedrunner.");
        if (headstartCountdown == 0) {
            state = GameState.INGAME;
            for (UUID hunterId : aliveHunters) {
                Player hunter = Bukkit.getPlayer(hunterId);
                if (hunter != null) {
                    hunter.removePotionEffect(PotionEffectType.SLOWNESS);
                    hunter.removePotionEffect(PotionEffectType.BLINDNESS);
                }
            }
        }
    }

    private void endRound(boolean speedrunnerWon, UUID winner, String reason) {
        if (state == GameState.ENDING || state == GameState.WAITING || state == GameState.STARTING) return;
        state = GameState.ENDING;
        List<DatabaseManager.PlayerRecord> winners = new ArrayList<>();
        if (speedrunnerWon && winner != null) {
            String name = roundNames.get(winner);
            if (name != null) winners.add(new DatabaseManager.PlayerRecord(winner, name));
        } else {
            for (UUID hunter : aliveHunters) {
                String name = roundNames.get(hunter);
                if (name != null) winners.add(new DatabaseManager.PlayerRecord(hunter, name));
            }
        }
        database.recordWinners(winners).whenComplete((ignored, failure) -> {
            if (failure != null) plugin.getLogger().log(Level.SEVERE, "Could not save Manhunt winners.", failure);
        });
        String winningSide = speedrunnerWon ? "The Speedrunner wins!" : "The Hunters win!";
        broadcast("<gold>" + winningSide + " <gray>" + Text.escape(reason));
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                ((VoiceNationManhunt) plugin).connectToHub(player);
            }
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "restart")) Bukkit.shutdown();
            }, 20L);
        }, 200L);
    }

    private void resetCountdown() {
        if (state == GameState.STARTING) broadcast("<yellow>Countdown stopped: not enough players.");
        state = GameState.WAITING;
        countdown = 0;
    }

    private void countdownFeedback(int seconds) {
        if (seconds <= 0) return;
        broadcastActionBar("<yellow>Round starts in <white>" + seconds + "s");
        for (Player player : waitingPlayers()) {
            player.setLevel(seconds);
            player.setExp(Math.max(0, Math.min(1, seconds / (float) Math.max(1, lobbyCountdown()))));
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, seconds <= 5 ? 1.5f : 1f);
        }
        if (seconds <= 5 || seconds % 5 == 0) broadcast("<yellow>Round starts in <white>" + seconds + " seconds.");
    }

    private void freezeHunter(Player player) {
        player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, Math.max(40, headstartCountdown * 20 + 20),
                254, false, false, false));
        player.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, Math.max(40, headstartCountdown * 20 + 20),
                0, false, false, false));
    }

    private void giveWaitingItems(Player player) {
        player.getInventory().clear();
        player.getInventory().setItem(0, guiItem(Material.COMPASS, "<light_purple>Choose your role",
                "Select Speedrunner, Hunter, or Random.", ROLE_KEY));
        player.getInventory().setItem(8, guiItem(Material.RED_BED, "<red>Back to the lobby",
                "Return to the VoiceNation lobby.", HUB_KEY));
        if (player.getUniqueId().equals(reservedLeader)) {
            player.getInventory().setItem(4, privateStartItem());
        }
    }

    private ItemStack privateStartItem() {
        return guiItem(Material.NETHER_STAR, "<gold>Start private round",
                "Start a round for your reserved party.", PRIVATE_KEY);
    }

    private void giveSpectatorMenu(Player player) {
        player.getInventory().setItem(0, guiItem(Material.COMPASS, "<gray>Living players",
                "Choose a player to teleport to.", SPECTATOR_KEY));
    }

    private void giveTracker(Player player) {
        ItemStack tracker = new ItemStack(Material.COMPASS);
        CompassMeta meta = (CompassMeta) tracker.getItemMeta();
        meta.displayName(Text.component("<red>Tracker Compass")
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
        meta.lore(List.of(Text.component("<gray>Right-click to track the Speedrunner.")
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)));
        meta.setUnbreakable(true);
        meta.addEnchant(Enchantment.VANISHING_CURSE, 1, true);
        meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_UNBREAKABLE);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, TRACKER_KEY);
        tracker.setItemMeta(meta);
        player.getInventory().setItem(0, tracker);
    }

    private ItemStack guiItem(Material material, String name, String description, String key) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Text.component(name).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
        meta.lore(List.of(Text.component("<gray>" + description)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE)));
        if (!key.isEmpty()) meta.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, key);
        item.setItemMeta(meta);
        return item;
    }

    private void preparePlayer(Player player, GameMode mode) {
        player.closeInventory();
        player.getInventory().clear();
        player.setGameMode(mode);
        player.setHealth(player.getMaxHealth());
        player.setFoodLevel(20);
        player.setSaturation(20);
        player.setFireTicks(0);
        player.setLevel(0);
        player.setExp(0);
        for (PotionEffect effect : player.getActivePotionEffects()) player.removePotionEffect(effect.getType());
    }

    private List<Player> waitingPlayers() {
        List<Player> waiting = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getWorld().getName()
                    .equals(plugin.getConfig().getString("waiting-lobby.world", "waiting_lobby"))
                    && role(player.getUniqueId()) == PlayerRole.WAITING) waiting.add(player);
        }
        waiting.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER));
        return waiting;
    }

    private Collection<Player> alivePlayers() {
        List<Player> living = new ArrayList<>();
        if (speedrunner != null && isOnline(speedrunner)) {
            Player runner = Bukkit.getPlayer(speedrunner);
            if (runner != null) living.add(runner);
        }
        for (UUID id : aliveHunters) {
            Player hunter = Bukkit.getPlayer(id);
            if (hunter != null) living.add(hunter);
        }
        return living;
    }

    private boolean isAlive(UUID uuid) {
        return uuid.equals(speedrunner) || aliveHunters.contains(uuid);
    }

    private boolean isOnline(UUID uuid) {
        Player player = Bukkit.getPlayer(uuid);
        return player != null && player.isOnline();
    }

    private boolean isWaitingState() {
        return state == GameState.WAITING || state == GameState.STARTING;
    }

    private boolean isAdminBuildAllowed(Player player) {
        return player.getGameMode() == GameMode.CREATIVE && player.hasPermission("voicenation.manhunt.admin");
    }

    private int minPlayers() {
        return Math.max(2, plugin.getConfig().getInt("min-players", 2));
    }

    private int maxPlayers() {
        return Math.max(minPlayers(), plugin.getConfig().getInt("max-players", 8));
    }

    private int lobbyCountdown() {
        return Math.max(1, plugin.getConfig().getInt("lobby-countdown-seconds", 20));
    }

    private void broadcast(String body) {
        Component message = Text.message(body);
        for (Player player : Bukkit.getOnlinePlayers()) player.sendMessage(message);
    }

    private void broadcastActionBar(String body) {
        Component message = Text.component(body);
        for (Player player : Bukkit.getOnlinePlayers()) player.sendActionBar(message);
    }
}
