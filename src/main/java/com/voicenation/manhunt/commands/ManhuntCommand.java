package com.voicenation.manhunt.commands;

import com.voicenation.manhunt.managers.LobbyQueueManager;
import com.voicenation.manhunt.managers.LobbyQueueManager.RatioOption;
import com.voicenation.manhunt.managers.LobbyQueueManager.RoleChoice;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

public final class ManhuntCommand implements CommandExecutor, TabCompleter {
    private static final String PREFIX =
            "<gradient:#E03CE0:#FF55FF><bold>VoiceNation</bold></gradient> <dark_gray>┃ <gray>";
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final List<String> SUBCOMMANDS = List.of("role", "vote", "start", "extend", "autostart");

    private final LobbyQueueManager queueManager;

    public ManhuntCommand(LobbyQueueManager queueManager) {
        this.queueManager = queueManager;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            tell(sender, "This command can only be used by a player.");
            return true;
        }
        if (args.length == 0) {
            sendUsage(player);
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "role" -> chooseRole(player, args);
            case "vote" -> castVote(player, args);
            case "start" -> start(player, args);
            case "extend" -> extend(player, args);
            case "autostart" -> setAutoStart(player, args);
            default -> sendUsage(player);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return matching(SUBCOMMANDS, args[0]);
        if (args.length != 2) return List.of();

        return switch (args[0].toLowerCase(Locale.ROOT)) {
            case "role" -> matching(List.of("speedrunner", "hunter", "random"), args[1]);
            case "vote" -> matching(queueManager.ratioOptions().stream()
                    .map(option -> option.label().toLowerCase(Locale.ROOT)).toList(), args[1]);
            case "autostart" -> matching(List.of("on", "off", "toggle"), args[1]);
            default -> List.of();
        };
    }

    private void chooseRole(Player player, String[] args) {
        if (args.length != 2) {
            tell(player, "Usage: /manhunt role <speedrunner|hunter|random>");
            return;
        }
        RoleChoice choice = switch (args[1].toLowerCase(Locale.ROOT)) {
            case "speedrunner" -> RoleChoice.SPEEDRUNNER;
            case "hunter" -> RoleChoice.HUNTER;
            case "random" -> RoleChoice.RANDOM;
            default -> null;
        };
        if (choice == null) {
            tell(player, "Choose speedrunner, hunter, or random.");
            return;
        }
        if (!queueManager.setRoleChoice(player, choice)) {
            tell(player, "You must be an eligible player in waiting_lobby to choose a role.");
            return;
        }
        tell(player, "Your preferred role is now <white>" + choice.label() + "</white>.");
        playClick(player);
    }

    private void castVote(Player player, String[] args) {
        if (args.length != 2) {
            tell(player, "Usage: /manhunt vote <1vx|10:90|20:80|30:70|40:60|50:50|2vx>");
            return;
        }
        String selected = args[1].toLowerCase(Locale.ROOT);
        RatioOption option = queueManager.ratioOptions().stream()
                .filter(candidate -> candidate.label().equalsIgnoreCase(selected))
                .findFirst().orElse(null);
        if (option == null) {
            tell(player, "That team ratio is not available.");
            return;
        }
        if (!queueManager.castRatioVote(player, option)) {
            tell(player, "You cannot vote in this round or are not in the waiting queue.");
            return;
        }
        tell(player, "Your vote for <white>" + option.label() + "</white> was recorded.");
        playClick(player);
    }

    private void start(Player player, String[] args) {
        if (args.length != 1) {
            tell(player, "Usage: /manhunt start");
            return;
        }
        if (queueManager.startManually(player)) {
            tell(player, "The countdown has been started or shortened to 5 seconds.");
            playClick(player);
        }
    }

    private void extend(Player player, String[] args) {
        if (args.length != 1) {
            tell(player, "Usage: /manhunt extend");
            return;
        }
        if (queueManager.extendCountdown(player)) {
            tell(player, "The countdown was extended by 15 seconds.");
            playClick(player);
        }
    }

    private void setAutoStart(Player player, String[] args) {
        if (args.length > 2) {
            tell(player, "Usage: /manhunt autostart [on|off|toggle]");
            return;
        }
        boolean enabled;
        if (args.length == 1 || args[1].equalsIgnoreCase("toggle")) {
            enabled = !queueManager.autoStartEnabled();
        } else if (args[1].equalsIgnoreCase("on")) {
            enabled = true;
        } else if (args[1].equalsIgnoreCase("off")) {
            enabled = false;
        } else {
            tell(player, "Usage: /manhunt autostart [on|off|toggle]");
            return;
        }
        if (queueManager.setAutoStart(player, enabled)) {
            tell(player, "Auto-Start is now " + (enabled ? "<green>ON</green>." : "<gray>OFF</gray>."));
            playClick(player);
        }
    }

    private List<String> matching(List<String> values, String prefix) {
        String normalizedPrefix = prefix.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(normalizedPrefix)).toList();
    }

    private void sendUsage(Player player) {
        tell(player, "Usage: /manhunt <role|vote|start|extend|autostart>");
    }

    private void tell(CommandSender sender, String message) {
        sender.sendMessage(MINI_MESSAGE.deserialize(PREFIX + message));
    }

    private void playClick(Player player) {
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.8f, 1.0f);
    }
}
