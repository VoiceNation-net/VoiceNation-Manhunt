package com.voicenation.manhunt.commands;

import com.voicenation.manhunt.VoidChunkGenerator;
import com.voicenation.manhunt.WorldManager;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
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
import java.util.concurrent.CompletionException;

public final class WorldCommand implements CommandExecutor, TabCompleter {
    private static final String PERMISSION = "voicenation.manhunt.admin";
    private static final String PREFIX =
            "<gradient:#E03CE0:#FF55FF><bold>VoiceNation</bold></gradient> <dark_gray>┃ <gray>";
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final JavaPlugin plugin;
    private final WorldManager worlds;

    public WorldCommand(JavaPlugin plugin, WorldManager worlds) {
        this.plugin = plugin;
        this.worlds = worlds;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            send(sender, "<#E03CE0>You do not have permission to use this command.");
            return true;
        }
        if (args.length == 0) {
            send(sender, "Usage: <#FF55FF>/world create|tp|list|setspawn|setpodium|resetgame|delete");
            return true;
        }

        return switch (args[0].toLowerCase(Locale.ROOT)) {
            case "create" -> create(sender, args);
            case "tp" -> teleport(sender, args);
            case "list" -> list(sender, args);
            case "setspawn" -> setSpawn(sender, args);
            case "setpodium" -> setPodium(sender, args);
            case "resetgame" -> resetGame(sender, args);
            case "delete" -> delete(sender, args);
            default -> {
                send(sender, "Usage: <#FF55FF>/world create|tp|list|setspawn|setpodium|resetgame|delete");
                yield true;
            }
        };
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(PERMISSION)) return List.of();
        if (args.length == 1) {
            return filter(List.of("create", "tp", "list", "setspawn", "setpodium", "resetgame", "delete"), args[0]);
        }
        String subcommand = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2 && subcommand.equals("tp")) {
            return filter(worlds.availableWorldNames(), args[1]);
        }
        if (args.length == 2 && subcommand.equals("delete")) {
            return filter(worlds.deletableWorldNames(), args[1]);
        }
        if (args.length == 3 && subcommand.equals("create")) {
            return filter(List.of("void", "normal"), args[2]);
        }
        return List.of();
    }

    private boolean create(CommandSender sender, String[] args) {
        if (args.length != 3) {
            send(sender, "Usage: <#FF55FF>/world create worldName void|normal");
            return true;
        }
        if (!(sender instanceof Player player)) return playerOnly(sender);
        try {
            World world = worlds.createWorld(args[1], args[2]);
            if (!player.teleport(worlds.getSafeSpawnLocation(world))) {
                send(sender, "<#E03CE0>Could not teleport you to that world.");
                return true;
            }
            send(sender, "Created or loaded <#FF55FF>" + world.getName()
                    + "</#FF55FF> as <#E03CE0>" + args[2].toUpperCase(Locale.ROOT) + "</#E03CE0>.");
        } catch (IllegalArgumentException | IllegalStateException exception) {
            send(sender, "<#E03CE0>" + exception.getMessage());
        }
        return true;
    }

    private boolean teleport(CommandSender sender, String[] args) {
        if (args.length != 2) {
            send(sender, "Usage: <#FF55FF>/world tp worldName");
            return true;
        }
        if (!(sender instanceof Player player)) return playerOnly(sender);
        try {
            World world = worlds.loadExistingWorld(args[1]);
            if (!player.teleport(worlds.getSafeSpawnLocation(world))) {
                send(sender, "<#E03CE0>Could not teleport you to that world.");
                return true;
            }
            send(sender, "Teleported you to <#FF55FF>" + world.getName() + "</#FF55FF>.");
        } catch (IllegalArgumentException | IllegalStateException exception) {
            send(sender, "<#E03CE0>" + exception.getMessage());
        }
        return true;
    }

    private boolean list(CommandSender sender, String[] args) {
        if (args.length != 1) {
            send(sender, "Usage: <#FF55FF>/world list");
            return true;
        }
        send(sender, "Loaded worlds:");
        for (World world : worlds.listableWorlds()) {
            String type = world.getGenerator() instanceof VoidChunkGenerator ? "VOID" : "NORMAL";
            String name = MINI_MESSAGE.escapeTags(world.getName());
            String teleportButton = world.getName().matches("[A-Za-z0-9_-]+")
                    ? " <click:run_command:'/world tp " + world.getName()
                    + "'><#FF55FF>[Teleport]</#FF55FF></click>"
                    : "";
            send(sender, "<#E03CE0>" + name + "</#E03CE0> <dark_gray>┃ <gray>"
                    + type + " ┃ " + world.getPlayers().size() + " players "
                    + teleportButton);
        }
        return true;
    }

    private boolean setSpawn(CommandSender sender, String[] args) {
        if (args.length != 1) {
            send(sender, "Usage: <#FF55FF>/world setspawn");
            return true;
        }

        if (!(sender instanceof Player player)) return playerOnly(sender);
        try {
            worlds.setWaitingLobbySpawn(player.getLocation());
            send(sender, "Saved the waiting-lobby spawn in <#FF55FF>"
                    + MINI_MESSAGE.escapeTags(player.getWorld().getName()) + "</#FF55FF>.");
        } catch (IllegalArgumentException exception) {
            send(sender, "<#E03CE0>" + exception.getMessage());
        }
        return true;
    }

    private boolean setPodium(CommandSender sender, String[] args) {
        if (args.length != 1) {
            send(sender, "Usage: <#FF55FF>/world setpodium");
            return true;
        }
        if (!(sender instanceof Player player)) return playerOnly(sender);
        try {
            worlds.setPodiumViewerSpawn(player.getLocation());
            send(sender, "Saved the podium viewer spawn.");
        } catch (IllegalArgumentException exception) {
            send(sender, "<#E03CE0>" + exception.getMessage());
        }
        return true;
    }

    private boolean resetGame(CommandSender sender, String[] args) {
        if (args.length != 1) {
            send(sender, "Usage: <#FF55FF>/world resetgame");
            return true;
        }
        send(sender, "Resetting the match worlds...");
        worlds.resetGameWorlds().whenComplete((world, failure) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!plugin.isEnabled()) return;
                    if (failure != null) {
                        send(sender, "<#E03CE0>Match-world reset failed: " + errorMessage(failure));
                    } else {
                        send(sender, "Created a fresh match generation: <#FF55FF>"
                                + MINI_MESSAGE.escapeTags(world.getName()) + "</#FF55FF>.");
                    }
                }));
        return true;
    }

    private boolean delete(CommandSender sender, String[] args) {
        if (args.length != 2) {
            send(sender, "Usage: <#FF55FF>/world delete worldName");
            return true;
        }
        try {
            worlds.deleteWorld(args[1]).whenComplete((ignored, failure) ->
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        if (!plugin.isEnabled()) return;
                        if (failure != null) {
                            send(sender, "<#E03CE0>World deletion failed: " + errorMessage(failure));
                        } else {
                            send(sender, "Deleted world <#FF55FF>"
                                    + MINI_MESSAGE.escapeTags(args[1]) + "</#FF55FF>.");
                        }
                    }));
        } catch (IllegalArgumentException | IllegalStateException exception) {
            send(sender, "<#E03CE0>" + exception.getMessage());
        }
        return true;
    }

    private boolean playerOnly(CommandSender sender) {
        send(sender, "<#E03CE0>This subcommand can only be used by a player.");
        return true;
    }

    private void send(CommandSender sender, String message) {
        sender.sendMessage(MINI_MESSAGE.deserialize(PREFIX + message));
    }

    private List<String> filter(List<String> values, String prefix) {
        String normalized = prefix.toLowerCase(Locale.ROOT);
        List<String> matches = new ArrayList<>();
        for (String value : values) {
            if (value.toLowerCase(Locale.ROOT).startsWith(normalized)) matches.add(value);
        }
        return matches;
    }

    private String errorMessage(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        return cause.getMessage() == null ? "An unexpected error occurred." : cause.getMessage();
    }
}
