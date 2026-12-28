package com.voicenation.manhunt;

import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.plugin.java.JavaPlugin;

public final class VoidWorldManager {
    private final JavaPlugin plugin;

    public VoidWorldManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public World loadWaitingLobby() {
        String worldName = plugin.getConfig().getString("waiting-lobby.world", "waiting_lobby");
        World world = plugin.getServer().getWorld(worldName);
        if (world == null) {
            world = new WorldCreator(worldName).generator(new VoidChunkGenerator()).createWorld();
            if (world == null) throw new IllegalStateException("Could not create waiting lobby world " + worldName);
            createPlatform(world);
            world.setSpawnLocation(0, 65, 0);
            plugin.getConfig().set("waiting-lobby.x", 0.5);
            plugin.getConfig().set("waiting-lobby.y", 65.0);
            plugin.getConfig().set("waiting-lobby.z", 0.5);
            plugin.getConfig().set("waiting-lobby.yaw", 0.0);
            plugin.getConfig().set("waiting-lobby.pitch", 0.0);
            plugin.saveConfig();
        }
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        world.setGameRule(GameRule.DO_FIRE_TICK, false);
        world.setGameRule(GameRule.ANNOUNCE_ADVANCEMENTS, false);
        world.setTime(6000);
        world.setStorm(false);
        world.setThundering(false);
        return world;
    }

    public World createVoidWorld(String name) {
        if (!name.matches("[A-Za-z0-9_-]{1,32}")) {
            throw new IllegalArgumentException("World names may contain only letters, numbers, underscores, and hyphens.");
        }
        if (plugin.getServer().getWorld(name) != null) {
            throw new IllegalArgumentException("That world is already loaded.");
        }
        World world = new WorldCreator(name).generator(new VoidChunkGenerator()).createWorld();
        if (world == null) throw new IllegalStateException("Could not create world " + name);
        createPlatform(world);
        world.setSpawnLocation(0, 65, 0);
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        world.setGameRule(GameRule.DO_FIRE_TICK, false);
        world.setGameRule(GameRule.ANNOUNCE_ADVANCEMENTS, false);
        world.setTime(6000);
        return world;
    }

    private void createPlatform(World world) {
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) world.getBlockAt(x, 64, z).setType(Material.QUARTZ_BLOCK, false);
        }
    }

    public Location waitingLobbySpawn() {
        World world = plugin.getServer().getWorld(plugin.getConfig().getString("waiting-lobby.world", "waiting_lobby"));
        if (world == null) throw new IllegalStateException("The waiting lobby world is unavailable.");
        return new Location(world, plugin.getConfig().getDouble("waiting-lobby.x", 0.5),
                plugin.getConfig().getDouble("waiting-lobby.y", 65.0),
                plugin.getConfig().getDouble("waiting-lobby.z", 0.5),
                (float) plugin.getConfig().getDouble("waiting-lobby.yaw", 0.0),
                (float) plugin.getConfig().getDouble("waiting-lobby.pitch", 0.0));
    }
}
