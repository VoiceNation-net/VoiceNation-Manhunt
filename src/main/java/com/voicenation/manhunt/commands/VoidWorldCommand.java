package com.voicenation.manhunt.commands;

import com.voicenation.manhunt.Text;
import com.voicenation.manhunt.VoidWorldManager;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class VoidWorldCommand implements CommandExecutor, TabCompleter {
    private final JavaPlugin plugin;
    private final VoidWorldManager worlds;

    public VoidWorldCommand(JavaPlugin plugin, VoidWorldManager worlds) {
        this.plugin = plugin;
        this.worlds = worlds;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Text.message("<red>This command can only be used by a player."));
            return true;
        }
        if (!player.hasPermission("voicenation.manhunt.admin")) {
            player.sendMessage(Text.message("<red>You do not have permission to use this command."));
            return true;
        }
        if (args.length == 0) {
            player.sendMessage(Text.message("<red>Usage: /voidworld <create|tp|setspawn> [worldName]"));
            return true;
        }
        try {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "create" -> {
                    if (args.length != 2) throw new IllegalArgumentException("Usage: /voidworld create <worldName>");
                    World world = worlds.createVoidWorld(args[1]);
                    player.teleport(world.getSpawnLocation());
                    player.sendMessage(Text.message("<green>Created and teleported to void world "
                            + Text.escape(world.getName()) + "."));
                }
                case "tp" -> {
                    if (args.length != 2) throw new IllegalArgumentException("Usage: /voidworld tp <worldName>");
                    World world = Bukkit.getWorld(args[1]);
                    if (world == null) throw new IllegalArgumentException("That world is not loaded.");
                    player.teleport(world.getSpawnLocation());
                    player.sendMessage(Text.message("<green>Teleported to " + Text.escape(world.getName()) + "."));
                }
                case "setspawn" -> {
                    if (args.length != 1) throw new IllegalArgumentException("Usage: /voidworld setspawn");
                    Location location = player.getLocation();
                    plugin.getConfig().set("waiting-lobby.world", location.getWorld().getName());
                    plugin.getConfig().set("waiting-lobby.x", location.getX());
                    plugin.getConfig().set("waiting-lobby.y", location.getY());
                    plugin.getConfig().set("waiting-lobby.z", location.getZ());
                    plugin.getConfig().set("waiting-lobby.yaw", location.getYaw());
                    plugin.getConfig().set("waiting-lobby.pitch", location.getPitch());
                    plugin.saveConfig();
                    location.getWorld().setSpawnLocation(location);
                    player.sendMessage(Text.message("<green>Saved this location as the waiting lobby spawn."));
                }
                default -> player.sendMessage(Text.message("<red>Usage: /voidworld <create|tp|setspawn> [worldName]"));
            }
        } catch (IllegalArgumentException | IllegalStateException exception) {
            player.sendMessage(Text.message("<red>" + Text.escape(exception.getMessage())));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("voicenation.manhunt.admin")) return List.of();
        if (args.length == 1) return matching(List.of("create", "tp", "setspawn"), args[0]);
        if (args.length == 2 && (args[0].equalsIgnoreCase("create") || args[0].equalsIgnoreCase("tp"))) {
            return matching(Bukkit.getWorlds().stream().map(World::getName).toList(), args[1]);
        }
        return List.of();
    }

    private List<String> matching(List<String> values, String prefix) {
        String normalized = prefix.toLowerCase(Locale.ROOT);
        List<String> matches = new ArrayList<>();
        for (String value : values) {
            if (value.toLowerCase(Locale.ROOT).startsWith(normalized)) matches.add(value);
        }
        return matches;
    }
}
