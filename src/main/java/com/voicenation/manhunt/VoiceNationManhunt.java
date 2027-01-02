package com.voicenation.manhunt;

import com.voicenation.manhunt.commands.InteractableCommand;
import com.voicenation.manhunt.commands.ManhuntCommand;
import com.voicenation.manhunt.commands.ForceStartCommand;
import com.voicenation.manhunt.commands.RejoinCommand;
import com.voicenation.manhunt.commands.WorldCommand;
import com.voicenation.manhunt.database.DatabaseManager;
import com.voicenation.manhunt.expansions.ManhuntExpansion;
import com.voicenation.manhunt.gui.GuiTitleBuilder;
import com.voicenation.manhunt.integrations.PlaytimeCache;
import com.voicenation.manhunt.integrations.TabHook;
import com.voicenation.manhunt.listeners.LobbyGuiListener;
import com.voicenation.manhunt.listeners.WaitingLobbyProtectionListener;
import com.voicenation.manhunt.listeners.MatchListener;
import com.voicenation.manhunt.managers.LobbyQueueManager;
import com.voicenation.manhunt.managers.MatchManager;
import com.voicenation.manhunt.util.RankMessageFormatter;
import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.Objects;

public final class VoiceNationManhunt extends JavaPlugin implements Listener, PluginMessageListener {
    private static final String CORE_CHANNEL = "voicenation:main";
    private static final String BUNGEE_CHANNEL = "BungeeCord";
    private static final int MAX_PLUGIN_MESSAGE_ARGUMENTS = 32767;
    private static final long PLAYTIME_SYNC_INTERVAL_TICKS = 60L * 20L;

    private final Set<CompletableFuture<Void>> pendingPlaytimeWrites = ConcurrentHashMap.newKeySet();
    private DatabaseManager database;
    private PlaytimeCache playtimeCache;
    private WorldManager worldManager;
    private LobbyQueueManager lobbyQueueManager;
    private MatchManager matchManager;
    private GuiTitleBuilder guiTitleBuilder;
    private WaitingLobbyProtectionListener protectionListener;
    private LobbyGuiListener lobbyGuiListener;
    private ManhuntExpansion expansion;
    private TabHook tabHook;
    private BukkitTask playtimeSyncTask;
    private BukkitTask matchStateSyncTask;
    private BukkitTask manhuntStatusSyncTask;
    private BukkitTask matchWatchdogTask;
    private CompletableFuture<World> worldInitialization;
    private String lastReportedMatchState;
    private long lastMatchStateSentAt;

    @Override
    public ChunkGenerator getDefaultWorldGenerator(String worldName, String id) {
        if ("waiting_lobby".equalsIgnoreCase(worldName)
                || "podium_world".equalsIgnoreCase(worldName)
                || "void".equalsIgnoreCase(id)
                || getConfig().getStringList("void-worlds").stream()
                .anyMatch(name -> name != null && name.equalsIgnoreCase(worldName))) {
            return new VoidChunkGenerator();
        }
        return null;
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResource("gui-textures.yml", false);
        boolean migratedConfig = false;
        if (getConfig().getInt("max-players", 16) == 8) {
            getConfig().set("max-players", 16);
            migratedConfig = true;
        }
        if (getConfig().getInt("lobby-countdown-seconds", 60) == 20) {
            getConfig().set("lobby-countdown-seconds", 60);
            migratedConfig = true;
        }
        if (getConfig().getInt("reconnect-timeout-seconds", 60) == 30) {
            getConfig().set("reconnect-timeout-seconds", 60);
            migratedConfig = true;
        }
        if (!getConfig().contains("reconnect.max-rejoins-per-match", true)) {
            getConfig().set("reconnect.max-rejoins-per-match", 3);
            migratedConfig = true;
        }
        if (!getConfig().contains("reconnect.cooldown-seconds", true)) {
            getConfig().set("reconnect.cooldown-seconds", 300);
            migratedConfig = true;
        }
        if (migratedConfig) {
            saveConfig();
        }
        worldManager = new WorldManager(this);
        lobbyQueueManager = new LobbyQueueManager(this);
        database = new DatabaseManager(this);
        matchManager = new MatchManager(this, worldManager, database, lobbyQueueManager);
        guiTitleBuilder = new GuiTitleBuilder(this);
        matchManager.setStateChangeListener(this::publishMatchState);
        lobbyQueueManager.attachMatchManager(matchManager);
        lobbyGuiListener = new LobbyGuiListener(this, lobbyQueueManager);
        protectionListener = new WaitingLobbyProtectionListener(this, worldManager, lobbyGuiListener);
        getServer().getPluginManager().registerEvents(protectionListener, this);
        getServer().getPluginManager().registerEvents(
                new MatchListener(this, matchManager, worldManager), this);
        getServer().getPluginManager().registerEvents(lobbyGuiListener, this);
        worldInitialization = new CompletableFuture<>();
        Bukkit.getScheduler().runTask(this, () -> worldManager.initialize().whenComplete((world, failure) -> {
            if (failure != null) {
                getLogger().log(Level.SEVERE, "Could not initialize Manhunt worlds.", failure);
                worldInitialization.completeExceptionally(failure);
                Bukkit.getScheduler().runTask(this, () -> Bukkit.getPluginManager().disablePlugin(this));
                return;
            }
            protectionListener.protectLoadedCushions();
            worldInitialization.complete(world);
            Bukkit.getScheduler().runTaskLater(this, lobbyGuiListener::refreshOnlineHotbars, 1L);
            publishManhuntStatus();
        }));
        playtimeCache = new PlaytimeCache(this, database);
        worldManager.setPlayerProgressResetListener(playtimeCache::refreshLocalServerPlaytime);

        getServer().getPluginManager().registerEvents(this, this);
        PluginCommand worldCommand = Objects.requireNonNull(getCommand("world"), "Missing /world in plugin.yml.");
        WorldCommand worldExecutor = new WorldCommand(this, worldManager);
        worldCommand.setExecutor(worldExecutor);
        worldCommand.setTabCompleter(worldExecutor);
        PluginCommand interactableCommand = Objects.requireNonNull(
                getCommand("interactable"), "Missing /interactable in plugin.yml.");
        InteractableCommand interactableExecutor = new InteractableCommand(this);
        interactableCommand.setExecutor(interactableExecutor);
        interactableCommand.setTabCompleter(interactableExecutor);
        PluginCommand forceStartCommand = Objects.requireNonNull(
                getCommand("forcestart"), "Missing /forcestart in plugin.yml.");
        forceStartCommand.setExecutor(new ForceStartCommand(lobbyQueueManager));
        PluginCommand manhuntCommand = Objects.requireNonNull(
                getCommand("manhunt"), "Missing /manhunt in plugin.yml.");
        ManhuntCommand manhuntExecutor = new ManhuntCommand(this, lobbyQueueManager);
        manhuntCommand.setExecutor(manhuntExecutor);
        manhuntCommand.setTabCompleter(manhuntExecutor);
        PluginCommand rejoinCommand = Objects.requireNonNull(getCommand("rejoin"), "Missing /rejoin in plugin.yml.");
        rejoinCommand.setExecutor(new RejoinCommand(matchManager));
        getServer().getMessenger().registerOutgoingPluginChannel(this, BUNGEE_CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, CORE_CHANNEL);
        getServer().getMessenger().registerIncomingPluginChannel(this, CORE_CHANNEL, this);

        database.start().whenComplete((ignored, failure) -> {
            if (failure != null) {
                getLogger().log(Level.SEVERE, "Could not connect to the VoiceNation database.", failure);
                if (isEnabled()) {
                    Bukkit.getScheduler().runTask(this, () -> Bukkit.getPluginManager().disablePlugin(this));
                }
                return;
            }
            if (isEnabled()) {
                Bukkit.getScheduler().runTask(this, () -> {
                    if (!isEnabled()) return;
                    playtimeSyncTask = getServer().getScheduler().runTaskTimer(this,
                            () -> Bukkit.getOnlinePlayers().forEach(this::synchronizePlaytime),
                            PLAYTIME_SYNC_INTERVAL_TICKS, PLAYTIME_SYNC_INTERVAL_TICKS);
                });
            }
        });

        Bukkit.getScheduler().runTask(this, this::registerAvailableIntegrations);
        matchStateSyncTask = Bukkit.getScheduler().runTaskTimer(this,
                () -> publishMatchState(matchManager.gameState()), 20L, 20L);
        manhuntStatusSyncTask = getServer().getScheduler().runTaskTimer(this,
                this::publishManhuntStatus, 1L, 3L * 20L);
        matchWatchdogTask = getServer().getScheduler().runTaskTimer(this,
                this::checkMatchWatchdog, 100L, 100L);
        Bukkit.getScheduler().runTask(this, this::publishManhuntStatus);
        getLogger().info("VoiceNation-Manhunt v" + getDescription().getVersion() + " enabled.");
    }

    @EventHandler
    public void onPluginEnable(PluginEnableEvent event) {
        String pluginName = event.getPlugin().getName();
        if (pluginName.equalsIgnoreCase("PlaceholderAPI")
                || pluginName.equalsIgnoreCase("TAB-Bridge")
                || pluginName.equalsIgnoreCase("TAB")) {
            registerAvailableIntegrations();
        }
    }

    private void registerAvailableIntegrations() {
        if (expansion == null && Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            ManhuntExpansion candidate = new ManhuntExpansion(this, playtimeCache, lobbyQueueManager);
            if (candidate.register()) {
                expansion = candidate;
            } else {
                getLogger().warning("Could not register the Manhunt PlaceholderAPI expansion.");
            }
        }

        boolean tabEnabled = Bukkit.getPluginManager().isPluginEnabled("TAB-Bridge")
                || Bukkit.getPluginManager().isPluginEnabled("TAB");
        if (tabHook == null && tabEnabled) {
            TabHook candidate = new TabHook(this, playtimeCache, lobbyQueueManager);
            if (candidate.register()) {
                tabHook = candidate;
            } else {
                candidate.close();
            }
        }
    }

    @Override
    public void onDisable() {
        if (playtimeSyncTask != null) playtimeSyncTask.cancel();
        if (matchStateSyncTask != null) matchStateSyncTask.cancel();
        if (manhuntStatusSyncTask != null) manhuntStatusSyncTask.cancel();
        if (matchWatchdogTask != null) matchWatchdogTask.cancel();
        if (tabHook != null) tabHook.close();
        if (matchManager != null) matchManager.shutdown();
        if (lobbyQueueManager != null) lobbyQueueManager.shutdown();
        if (playtimeCache != null) playtimeCache.shutdown();
        if (expansion != null) expansion.unregister();
        getServer().getMessenger().unregisterIncomingPluginChannel(this, CORE_CHANNEL, this);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, CORE_CHANNEL);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, BUNGEE_CHANNEL);
        try {
            CompletableFuture.allOf(pendingPlaytimeWrites.toArray(CompletableFuture[]::new))
                    .get(5, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            getLogger().log(Level.WARNING, "Interrupted while saving pending playtime values.", exception);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException exception) {
            getLogger().log(Level.WARNING, "Could not finish saving all pending playtime values.", exception);
        }
        if (database != null) database.close();
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        matchManager.markPlayerReturned(player.getUniqueId());
        matchManager.clearPlayerVisibility(player);
        event.joinMessage(RankMessageFormatter.joined(this, player));
        worldInitialization.whenComplete((world, failure) -> {
            if (failure != null || !isEnabled()) return;
            Bukkit.getScheduler().runTask(this, () -> {
                if (!player.isOnline()) return;
                worldManager.resetPendingPlayerProgress(player);
                if (matchManager.tryRejoin(player)) {
                    protectionListener.finishPlayerJoin(player);
                    lobbyGuiListener.clearPendingJoin(player);
                    return;
                }
                if (!player.teleport(worldManager.getWaitingLobbySpawn())) {
                    getLogger().warning("Could not teleport " + player.getName() + " to the waiting lobby on join.");
                    protectionListener.finishPlayerJoin(player);
                    lobbyGuiListener.clearPendingJoin(player);
                    return;
                }
                player.setGameMode(GameMode.SURVIVAL);
                Bukkit.getScheduler().runTaskLater(this, () -> {
                    if (!player.isOnline()) return;
                    protectionListener.finishPlayerJoin(player);
                    lobbyGuiListener.giveLobbyHotbar(player);
                }, 1L);
            });
        });
        playtimeCache.refresh(player.getUniqueId());
        synchronizePlaytime(player);
        publishManhuntStatus();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        matchManager.markPlayerDeparted(player.getUniqueId());
        if (tabHook == null) matchManager.clearPlayerVisibility(player);
        else {
            tabHook.resetRoleOrder(player);
            tabHook.clearPlayerVisibility(player);
        }
        event.quitMessage(RankMessageFormatter.left(this, player));
        synchronizePlaytime(player);
        if (Bukkit.getOnlinePlayers().size() <= 1) {
            publishManhuntStatus(player, 0);
        }
        Bukkit.getScheduler().runTaskLater(this, this::publishManhuntStatus, 1L);
        Bukkit.getScheduler().runTask(this, () -> {
            if (Bukkit.getOnlinePlayers().isEmpty()
                    && matchManager.gameState() != MatchManager.GameState.WAITING) {
                matchManager.recoverToWaiting("The server became empty.");
            }
        });
    }

    private void synchronizePlaytime(Player player) {
        long seconds = playtimeCache.localServerSeconds(player);
        UUID uuid = player.getUniqueId();
        CompletableFuture<Void> write = database.synchronizePlaytime(uuid, player.getName(),
                player.getName().startsWith("."), seconds);
        pendingPlaytimeWrites.add(write);
        write.whenComplete((ignored, failure) -> {
            pendingPlaytimeWrites.remove(write);
            if (failure != null) getLogger().log(Level.WARNING,
                    "Could not synchronize playtime for " + player.getName() + ".", failure);
        });
    }

    private void publishMatchState(MatchManager.GameState state) {
        if (matchManager.recoveryInProgress()) return;
        publishManhuntStatus();
        String stateName = state.name();
        boolean stateChanged = !stateName.equals(lastReportedMatchState);
        long now = System.currentTimeMillis();
        if (!stateChanged && now - lastMatchStateSentAt < 1_000L) return;
        List<Player> carriers = List.copyOf(Bukkit.getOnlinePlayers());
        if (carriers.isEmpty()) return;

        boolean sent = false;
        int carrierCount = stateChanged ? carriers.size() : 1;
        for (int index = 0; index < carrierCount; index++) {
            sent |= sendCore(carriers.get(index), "MATCH_STATE", stateName);
        }
        if (sent) {
            lastReportedMatchState = stateName;
            lastMatchStateSentAt = now;
        }
    }

    public void publishManhuntStatus() {
        if (!isEnabled() || lobbyQueueManager == null || matchManager == null
                || worldInitialization == null || !worldInitialization.isDone()
                || worldInitialization.isCompletedExceptionally()) return;
        List<Player> carriers = List.copyOf(Bukkit.getOnlinePlayers());
        if (carriers.isEmpty()) return;
        publishManhuntStatus(carriers.get(0), carriers.size());
        for (Player player : carriers) {
            sendCore(player, "MANHUNT_ROLE_UPDATE", player.getUniqueId().toString(),
                    matchManager.roleOrderPlaceholder(player.getUniqueId()));
        }
    }

    private void publishManhuntStatus(Player carrier, int onlineCount) {
        if (!isEnabled() || lobbyQueueManager == null || matchManager == null
                || worldInitialization == null || !worldInitialization.isDone()
                || worldInitialization.isCompletedExceptionally() || !carrier.isOnline()) return;
        boolean recovering = matchManager.recoveryInProgress();
        String state = onlineCount == 0 || recovering ? "WAITING" : matchManager.gameState().name();
        boolean partyLocked = onlineCount > 0 && !recovering && lobbyQueueManager.isPartyLocked();
        sendCore(carrier, "MANHUNT_STATUS", state, Integer.toString(onlineCount),
                Integer.toString(lobbyQueueManager.maxPlayers()), Boolean.toString(partyLocked),
                partyLocked ? lobbyQueueManager.allowedPlayerUuidsCsv() : "");
    }

    private void checkMatchWatchdog() {
        if (!isEnabled() || matchManager == null) return;
        MatchManager.GameState state = matchManager.gameState();
        if (state == MatchManager.GameState.WAITING) return;
        if (Bukkit.getOnlinePlayers().isEmpty()) {
            matchManager.recoverToWaiting("The watchdog found a non-WAITING state with no online players.");
            return;
        }
        if ((state == MatchManager.GameState.WAITING_FOR_RUNNER
                || state == MatchManager.GameState.HEADSTART
                || state == MatchManager.GameState.INGAME
                || state == MatchManager.GameState.PAUSED)
                && ((!matchManager.hasOnlineRunner()
                        && !matchManager.hasActiveReconnectGrace(MatchManager.Team.SPEEDRUNNER))
                || (!matchManager.hasOnlineHunter()
                        && !matchManager.hasActiveReconnectGrace(MatchManager.Team.HUNTER)))) {
            matchManager.recoverToWaiting(
                    "The watchdog found a missing team without an active reconnect grace period.");
            return;
        }

        long stateDuration = matchManager.stateDurationMillis();
        boolean timedOut = state == MatchManager.GameState.WAITING_FOR_RUNNER
                && stateDuration > TimeUnit.MINUTES.toMillis(3)
                || state == MatchManager.GameState.ENDING
                && stateDuration > TimeUnit.MINUTES.toMillis(3)
                || (state == MatchManager.GameState.INGAME || state == MatchManager.GameState.PAUSED)
                && stateDuration > TimeUnit.HOURS.toMillis(4);
        if (timedOut) {
            matchManager.recoverToWaiting("The watchdog timed out a stuck " + state + " state.");
        }
    }

    private long playtimeSeconds(Player player) {
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            String value = PlaceholderAPI.setPlaceholders(player, "%player_seconds_played%");
            if (value != null && !value.equals("%player_seconds_played%")) {
                try {
                    long seconds = Long.parseLong(value.trim());
                    if (seconds >= 0) return seconds;
                } catch (NumberFormatException exception) {
                    getLogger().log(Level.FINE, "The playtime placeholder did not return a whole number.", exception);
                }
            }
        }
        return Math.max(0, player.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20L);
    }

    public void connectToHub(Player player) {
        String hub = getConfig().getString("hub-server", "lobby");
        if (hub == null || hub.isBlank()) {
            getLogger().warning("Cannot connect players to the hub: hub-server is blank.");
            return;
        }
        matchManager.forfeitPlayer(player, true);
        sendConnect(player, hub);
    }

    public void clearProxyReconnectSession(UUID playerId) {
        Player target = Bukkit.getPlayer(playerId);
        if (target != null && sendCore(target, "MANHUNT_REJOIN_FORFEIT", playerId.toString())) return;
        for (Player carrier : Bukkit.getOnlinePlayers()) {
            if (!carrier.equals(target)
                    && sendCore(carrier, "MANHUNT_REJOIN_FORFEIT", playerId.toString())) return;
        }
        if (!Bukkit.getOnlinePlayers().isEmpty()) {
            getLogger().warning("Could not clear the proxy reconnect session for " + playerId + ".");
        }
    }

    public GuiTitleBuilder guiTitleBuilder() {
        return Objects.requireNonNull(guiTitleBuilder, "GUI title builder has not initialized.");
    }

    public void reloadManhuntConfiguration() {
        saveDefaultConfig();
        saveResource("gui-textures.yml", false);
        reloadConfig();
        guiTitleBuilder().reload();
    }

    private void sendConnect(Player player, String serverName) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeUTF("Connect");
            output.writeUTF(serverName);
            player.sendPluginMessage(this, BUNGEE_CHANNEL, bytes.toByteArray());
        } catch (IOException exception) {
            getLogger().log(Level.WARNING, "Could not send a Velocity connection request.", exception);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            getLogger().log(Level.FINE, "Could not connect a player after disconnect.", exception);
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player carrier, byte[] bytes) {
        if (!CORE_CHANNEL.equals(channel) || !isEnabled()) return;
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            String action = input.readUTF();
            int argumentCount = input.readInt();
            if (argumentCount < 0 || argumentCount > MAX_PLUGIN_MESSAGE_ARGUMENTS) {
                throw new IOException("Invalid VoiceNation payload argument count.");
            }
            List<String> values = new ArrayList<>(argumentCount);
            for (int i = 0; i < argumentCount; i++) values.add(input.readUTF());
            if (input.available() != 0) throw new IOException("Unexpected trailing VoiceNation payload bytes.");
            switch (action) {
                case "PLAYTIME_REQUEST" -> Bukkit.getScheduler().runTask(this, () -> {
                    if (isEnabled()) handlePlaytimeRequest(values);
                });
                case "PARTY_RESERVE_PRIVATE" -> Bukkit.getScheduler().runTask(this, () -> {
                    if (!isEnabled()) return;
                    lobbyQueueManager.handlePartyReservation(values);
                    lobbyGuiListener.refreshOnlineHotbars();
                });
                case "PARTY_DATA_RESPONSE" -> Bukkit.getScheduler().runTask(this, () -> {
                    if (!isEnabled()) return;
                    lobbyQueueManager.handlePartyDataResponse(values);
                    lobbyGuiListener.refreshOnlineHotbars();
                });
                case "MANHUNT_FORFEIT" -> handleManhuntForfeit(carrier, values);
                default -> { }
            }
        } catch (IOException exception) {
            getLogger().log(Level.WARNING, "Received an invalid VoiceNation-Core message.", exception);
        }
    }

    private void handlePlaytimeRequest(List<String> values) {
        if (values.size() != 2) {
            getLogger().warning("Core sent PLAYTIME_REQUEST with an invalid field count.");
            return;
        }

        UUID requestId;
        UUID playerId;
        try {
            requestId = UUID.fromString(values.get(0));
            playerId = UUID.fromString(values.get(1));
        } catch (IllegalArgumentException exception) {
            getLogger().warning("Core sent PLAYTIME_REQUEST with an invalid request or player UUID.");
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            getLogger().warning("Could not resolve the player for PLAYTIME_REQUEST.");
            return;
        }
        sendCore(player, "PLAYTIME_RESPONSE", requestId.toString(), playerId.toString(),
                Long.toString(playtimeSeconds(player)));
    }

    private void handleManhuntForfeit(Player carrier, List<String> values) {
        if (values.size() != 2 || values.get(1).isBlank()) {
            getLogger().warning("Core sent MANHUNT_FORFEIT with an invalid payload.");
            return;
        }
        UUID playerId;
        try {
            playerId = UUID.fromString(values.get(0));
        } catch (IllegalArgumentException exception) {
            getLogger().warning("Core sent MANHUNT_FORFEIT with an invalid player UUID.");
            return;
        }
        if (!playerId.equals(carrier.getUniqueId())) {
            getLogger().warning("Core sent MANHUNT_FORFEIT for a player other than its carrier.");
            return;
        }
        Runnable forfeit = () -> {
            if (!isEnabled()) return;
            Player player = Bukkit.getPlayer(playerId);
            if (player == null) matchManager.forfeitPlayer(playerId, false);
            else matchManager.forfeitPlayer(player, false);
        };
        if (Bukkit.isPrimaryThread()) forfeit.run();
        else Bukkit.getScheduler().runTask(this, forfeit);
    }

    private boolean sendCore(Player player, String action, String... values) {
        if (!player.isOnline()) return false;
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeUTF(action);
            output.writeInt(values.length);
            for (String value : values) output.writeUTF(value);
            player.sendPluginMessage(this, CORE_CHANNEL, bytes.toByteArray());
            return true;
        } catch (IOException exception) {
            getLogger().log(Level.WARNING, "Could not send VoiceNation-Core message.", exception);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            getLogger().log(Level.FINE, "Could not send VoiceNation-Core message after disconnect.", exception);
        }
        return false;
    }
}
