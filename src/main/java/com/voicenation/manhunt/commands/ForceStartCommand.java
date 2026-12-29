package com.voicenation.manhunt.commands;

import com.voicenation.manhunt.managers.LobbyQueueManager;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

public final class ForceStartCommand implements CommandExecutor {
    private static final String PREFIX =
            "<gradient:#E03CE0:#FF55FF><bold>VoiceNation</bold></gradient> <dark_gray>┃ <gray>";

    private final LobbyQueueManager queueManager;

    public ForceStartCommand(LobbyQueueManager queueManager) {
        this.queueManager = queueManager;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("voicenation.manhunt.admin")) {
            sender.sendMessage(MiniMessage.miniMessage().deserialize(PREFIX + "You do not have permission to do that."));
            return true;
        }
        Player player = sender instanceof Player target ? target : null;
        boolean started = queueManager.startManually(player);
        if (started) {
            sender.sendMessage(MiniMessage.miniMessage().deserialize(PREFIX
                    + "The countdown has been started or shortened to 5 seconds."));
        } else if (player == null) {
            sender.sendMessage(MiniMessage.miniMessage().deserialize(PREFIX
                    + "The round could not be started. Check the player count and waiting-lobby state."));
        }
        return true;
    }
}
