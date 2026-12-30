package com.voicenation.manhunt.commands;

import com.voicenation.manhunt.managers.MatchManager;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class RejoinCommand implements CommandExecutor {
    private static final String PREFIX =
            "<gradient:#E03CE0:#FF55FF><bold>VoiceNation</bold></gradient> <dark_gray>┃ <gray>";
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final MatchManager matches;

    public RejoinCommand(MatchManager matches) {
        this.matches = matches;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(MINI_MESSAGE.deserialize(PREFIX + "<red>This command can only be used by a player.</red>"));
            return true;
        }
        if (args.length != 0 || !matches.tryRejoin(player, true)) {
            player.sendMessage(MINI_MESSAGE.deserialize(
                    PREFIX + "<red>You do not have an active Manhunt session to rejoin.</red>"));
        }
        return true;
    }
}
