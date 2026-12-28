package com.voicenation.manhunt;

import com.voicenation.manhunt.commands.VoidWorldCommand;
import com.voicenation.manhunt.database.DatabaseManager;
import com.voicenation.manhunt.expansions.ManhuntExpansion;
import com.voicenation.manhunt.integrations.TabHook;
import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

public final class VoiceNationManhunt extends JavaPlugin implements PluginMessageListener {
    private static final String CORE_CHANNEL = "voicenation:main";
    private static final String BUNGEE_CHANNEL = "BungeeCord";
    private static final int MAX_PLUGIN_MESSAGE_ARGUMENTS = 32767;
    private static final long PLAYTIME_SYNC_INTERVAL_TICKS = 5 * 60 * 20L;

    private final Set<CompletableFuture<Void>> pendingPlaytimeWrites = ConcurrentHashMap.newKeySet();
    private VoidWorldManager voidWorlds;
    private DatabaseManager database;
    private GameManager gameManager;
    private ManhuntExpansion expansion;
    private TabHook tabHook;
    private BukkitTask playtimeSyncTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        voidWorlds = new VoidWorldManager(this);
        try {
            voidWorlds.loadWaitingLobby();
        } catch (RuntimeException exception) {
            getLogger().log(Level.SEVERE, "Could not load the Manhunt waiting lobby.", exception);
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        database = new DatabaseManager(this);
        gameManager = new GameManager(this, voidWorlds, database);
        getServer().getPluginManager().registerEvents(new GameListener(this), this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, BUNGEE_CHANNEL);
        getServer().getMessenger().registerOutgoingPluginChannel(this, CORE_CHANNEL);
        getServer().getMessenger().registerIncomingPluginChannel(this, CORE_CHANNEL, this);
        VoidWorldCommand voidWorldCommand = new VoidWorldCommand(this, voidWorlds);
        var command = getCommand("voidworld");
        if (command == null) throw new IllegalStateException("Missing /voidworld in plugin.yml.");
        command.setExecutor(voidWorldCommand);
        command.setTabCompleter(voidWorldCommand);

        playtimeSyncTask = getServer().getScheduler().runTaskTimer(this,
                () -> Bukkit.getOnlinePlayers().forEach(this::synchronizePlaytime),
                PLAYTIME_SYNC_INTERVAL_TICKS, PLAYTIME_SYNC_INTERVAL_TICKS);
        database.start().whenComplete((ignored, failure) -> {
            if (failure != null) {
                getLogger().log(Level.SEVERE, "Could not connect to the VoiceNation database.", failure);
                Bukkit.getScheduler().runTask(this, () -> Bukkit.getPluginManager().disablePlugin(this));
            }
        });

        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            expansion = new ManhuntExpansion(this, gameManager, database);
            if (!expansion.register()) getLogger().warning("Could not register the Manhunt PlaceholderAPI expansion.");
        }
        if (Bukkit.getPluginManager().isPluginEnabled("TAB")) {
            tabHook = new TabHook(this, gameManager, database);
            tabHook.register();
        }
        getLogger().info("VoiceNation-Manhunt v" + getDescription().getVersion() + " enabled.");
    }

    @Override
    public void onDisable() {
        if (playtimeSyncTask != null) playtimeSyncTask.cancel();
        if (gameManager != null) gameManager.close();
        if (tabHook != null) tabHook.close();
        if (expansion != null) {
            expansion.shutdown();
            expansion.unregister();
        }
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
            getLogger().log(Level.WARNING, "Could not finish saving pending playtime values.", exception);
        }
        if (gameManager != null && gameManager.shouldResetWorlds()) cleanGameWorlds();
        if (database != null) database.close();
    }

    public GameManager gameManager() {
        return gameManager;
    }

    public void synchronizePlaytime(Player player) {
        long seconds = playtimeSeconds(player);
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

    public long playtimeSeconds(Player player) {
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
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeUTF("Connect");
            output.writeUTF(hub);
            player.sendPluginMessage(this, BUNGEE_CHANNEL, bytes.toByteArray());
        } catch (IOException exception) {
            getLogger().log(Level.WARNING, "Could not send player to the Velocity hub.", exception);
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
            Bukkit.getScheduler().runTask(this, () -> {
                if (!isEnabled()) return;
                if (action.equals("PLAYTIME_REQUEST")) {
                    handlePlaytimeRequest(values);
                } else if (action.equals("PARTY_RESERVE_PRIVATE")) {
                    handlePartyReservation(values);
                }
            });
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

    private void handlePartyReservation(List<String> values) {
        if (values.size() != 2 || !("true".equals(values.get(0)) || "false".equals(values.get(0)))) {
            getLogger().warning("Ignored PARTY_RESERVE_PRIVATE with an invalid argument count or enabled value.");
            return;
        }
        UUID leader;
        try {
            leader = UUID.fromString(values.get(1));
        } catch (IllegalArgumentException exception) {
            getLogger().warning("Ignored PARTY_RESERVE_PRIVATE with an invalid leader UUID.");
            return;
        }
        gameManager.reservePrivateParty(Boolean.parseBoolean(values.get(0)), leader);
    }

    private void sendCore(Player player, String action, String... values) {
        if (!player.isOnline()) return;
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeUTF(action);
            output.writeInt(values.length);
            for (String value : values) output.writeUTF(value);
            player.sendPluginMessage(this, CORE_CHANNEL, bytes.toByteArray());
        } catch (IOException exception) {
            getLogger().log(Level.WARNING, "Could not send VoiceNation-Core message.", exception);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            getLogger().log(Level.FINE, "Could not send VoiceNation-Core message after disconnect.", exception);
        }
    }

    private void cleanGameWorlds() {
        for (String worldName : List.of("world", "world_nether", "world_the_end")) {
            org.bukkit.World world = Bukkit.getWorld(worldName);
            if (world != null && !Bukkit.unloadWorld(world, false)) {
                getLogger().warning("Could not unload Manhunt world '" + worldName + "'; leaving its files intact.");
                continue;
            }
            Path folder = getServer().getWorldContainer().toPath().resolve(worldName).normalize();
            Path root = getServer().getWorldContainer().toPath().normalize();
            if (!folder.startsWith(root) || folder.equals(root)) {
                getLogger().severe("Refusing to delete an unsafe world folder: " + folder);
                continue;
            }
            if (!Files.exists(folder)) continue;
            try (var paths = Files.walk(folder)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            } catch (IOException exception) {
                getLogger().log(Level.SEVERE, "Could not delete Manhunt world folder " + folder + ".", exception);
            }
        }
    }
}
