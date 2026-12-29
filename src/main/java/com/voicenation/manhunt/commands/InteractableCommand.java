package com.voicenation.manhunt.commands;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Marker;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class InteractableCommand implements CommandExecutor, TabCompleter {
    private static final String PERMISSION = "voicenation.manhunt.admin";
    private static final String WAITING_LOBBY = "waiting_lobby";
    private static final String SCOREBOARD_TAG = "interactable";
    private static final String PREFIX =
            "<gradient:#E03CE0:#FF55FF><bold>VoiceNation</bold></gradient> <dark_gray>┃ <gray>";
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final JavaPlugin plugin;

    public InteractableCommand(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            tell(sender, "You do not have permission to use this command.");
            return true;
        }
        if (!(sender instanceof Player player)) {
            tell(sender, "Only players can use this command.");
            return true;
        }
        if (!player.getWorld().getName().equalsIgnoreCase(WAITING_LOBBY)) {
            tell(player, "This command can only be used in waiting_lobby.");
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("remove")) {
            removeNearbyMarkers(player);
            return true;
        }
        if (args.length != 3) {
            tell(player, "Usage: /interactable <x> <y> <z> or /interactable remove");
            return true;
        }

        try {
            Location playerLocation = player.getLocation();
            double x = coordinate(args[0], playerLocation.getX());
            double y = coordinate(args[1], playerLocation.getY());
            double z = coordinate(args[2], playerLocation.getZ());
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new NumberFormatException();
            }
            Location location = new Location(player.getWorld(),
                    Math.floor(x) + 0.5, Math.floor(y) + 0.5, Math.floor(z) + 0.5);
            Marker marker = (Marker) player.getWorld().spawnEntity(location, EntityType.MARKER);
            if (!marker.addScoreboardTag(SCOREBOARD_TAG)) {
                marker.remove();
                tell(player, "The interactable marker could not be created.");
                return true;
            }
            tell(player, "Created an interactable marker at <white>"
                    + format(location.getX()) + ", " + format(location.getY()) + ", " + format(location.getZ())
                    + "</white>.");
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
        } catch (NumberFormatException exception) {
            tell(player, "Coordinates must be valid finite numbers or use ~ for your position.");
        } catch (IllegalArgumentException exception) {
            tell(player, "The interactable marker could not be created at those coordinates.");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!(sender instanceof Player player) || !sender.hasPermission(PERMISSION) || args.length == 0
                || !player.getWorld().getName().equalsIgnoreCase(WAITING_LOBBY)) {
            return List.of();
        }
        if (args.length == 1) {
            List<String> suggestions = new ArrayList<>();
            suggestions.add("~");
            suggestions.add(Integer.toString(targetBlock(player, 0)));
            suggestions.add("remove");
            return matching(suggestions, args[0]);
        }
        if (args.length <= 3) {
            return matching(List.of("~", Integer.toString(targetBlock(player, args.length - 1))),
                    args[args.length - 1]);
        }
        return List.of();
    }

    private void removeNearbyMarkers(Player player) {
        Location playerLocation = player.getLocation();
        int removed = 0;
        for (Entity entity : player.getNearbyEntities(2.0, 2.0, 2.0)) {
            if (entity.getType() == EntityType.MARKER && entity.getScoreboardTags().contains(SCOREBOARD_TAG)
                    && entity.getLocation().distanceSquared(playerLocation) <= 4.0) {
                entity.remove();
                removed++;
            }
        }
        tell(player, "Removed <white>" + removed + "</white> interactable marker"
                + (removed == 1 ? "" : "s") + " nearby.");
        if (removed > 0) player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
    }

    private static double coordinate(String input, double origin) {
        if (input.startsWith("~")) {
            String offset = input.substring(1);
            return offset.isEmpty() ? origin : origin + Double.parseDouble(offset);
        }
        return Double.parseDouble(input);
    }

    private static int targetBlock(Player player, int axis) {
        Block target = player.getTargetBlockExact(100);
        Location location = target == null ? player.getLocation() : target.getLocation();
        return switch (axis) {
            case 0 -> location.getBlockX();
            case 1 -> location.getBlockY();
            default -> location.getBlockZ();
        };
    }

    private static List<String> matching(List<String> values, String prefix) {
        String normalizedPrefix = prefix.toLowerCase(Locale.ROOT);
        return values.stream()
                .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(normalizedPrefix))
                .toList();
    }

    private static String format(double coordinate) {
        return String.format(Locale.ROOT, "%.2f", coordinate);
    }

    private void tell(CommandSender sender, String message) {
        sender.sendMessage(MINI_MESSAGE.deserialize(PREFIX + message));
    }
}
