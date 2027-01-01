package com.voicenation.manhunt.integrations;

import com.voicenation.manhunt.managers.LobbyQueueManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.logging.Level;

public final class TabHook implements AutoCloseable {
    private static final String TAB_API_CLASS = "me.neznamy.tab.api.TabAPI";

    private final JavaPlugin plugin;
    private final PlaytimeCache playtimeCache;
    private final LobbyQueueManager lobbyQueueManager;
    private TabApiRegistration registration;

    public TabHook(JavaPlugin plugin, PlaytimeCache playtimeCache,
                   LobbyQueueManager lobbyQueueManager) {
        this.plugin = plugin;
        this.playtimeCache = playtimeCache;
        this.lobbyQueueManager = lobbyQueueManager;
    }

    public boolean register() {
        if (registration != null) {
            throw new IllegalStateException("Manhunt TAB placeholders are already registered.");
        }
        if (!isTabApiAvailable()) return false;
        try {
            registration = TabApiRegistration.register(plugin, playtimeCache, lobbyQueueManager);
            return registration != null;
        } catch (Exception | LinkageError failure) {
            plugin.getLogger().log(Level.FINE,
                    "TAB API is unavailable on this backend; TAB-Bridge will use PlaceholderAPI placeholders.",
                    failure);
            return false;
        }
    }

    @Override
    public void close() {
        AutoCloseable current = registration;
        registration = null;
        if (current == null) return;
        try {
            current.close();
        } catch (Exception | LinkageError failure) {
            plugin.getLogger().log(Level.WARNING, "Could not unregister Manhunt TAB placeholders.", failure);
        }
    }

    public void clearPlayerVisibility(Player leavingPlayer) {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!viewer.equals(leavingPlayer)) viewer.showPlayer(plugin, leavingPlayer);
        }
    }

    public void resetRoleOrder(Player player) {
        TabApiRegistration current = registration;
        if (current != null) current.resetRoleOrder(player);
    }

    private boolean isTabApiAvailable() {
        try {
            Class.forName(TAB_API_CLASS, false, TabHook.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError failure) {
            plugin.getLogger().log(Level.FINE,
                    "TAB API is unavailable on this backend; TAB-Bridge will use PlaceholderAPI placeholders.",
                    failure);
            return false;
        }
    }

    private static String formatPlaytime(long totalSeconds) {
        long seconds = Math.max(0, totalSeconds);
        return (seconds / 3600) + "h " + (seconds % 3600 / 60) + "m";
    }

    private static final class TabApiRegistration implements AutoCloseable {
        private final JavaPlugin plugin;
        private final me.neznamy.tab.api.placeholder.PlaceholderManager manager;
        private final List<me.neznamy.tab.api.placeholder.PlayerPlaceholder> placeholders = new ArrayList<>();
        private me.neznamy.tab.api.placeholder.PlayerPlaceholder roleOrderPlaceholder;

        private TabApiRegistration(JavaPlugin plugin,
                                   me.neznamy.tab.api.placeholder.PlaceholderManager manager) {
            this.plugin = plugin;
            this.manager = manager;
        }

        private static TabApiRegistration register(JavaPlugin plugin, PlaytimeCache playtimeCache,
                                                  LobbyQueueManager lobbyQueueManager) {
            me.neznamy.tab.api.TabAPI api = me.neznamy.tab.api.TabAPI.getInstance();
            if (api == null) return null;

            TabApiRegistration registration = new TabApiRegistration(plugin, api.getPlaceholderManager());
            try {
                registration.register("%voicenation_playtime%",
                        player -> formatPlaytime(playtimeCache.seconds(player.getUniqueId())));
                registration.register("%voicenation_playtime_seconds%",
                        player -> Long.toString(playtimeCache.seconds(player.getUniqueId())));
                registration.register("%voicenation_manhunt_role%",
                        player -> roleColor(lobbyQueueManager.rolePlaceholder(player.getUniqueId())));
                registration.roleOrderPlaceholder = registration.register("%voicenation_manhunt_role_order%",
                        player -> lobbyQueueManager.roleOrderPlaceholder(player.getUniqueId()));
                registration.register("%voicenation_manhunt_tab_prefix%",
                        player -> lobbyQueueManager.tabPrefixPlaceholder(player.getUniqueId()));
                registration.register("%voicenation_manhunt_time%", player -> lobbyQueueManager.timePlaceholder());
                registration.register("%voicenation_manhunt_alive%", player -> lobbyQueueManager.alivePlaceholder());
                registration.register("%voicenation_manhunt_state%", player -> lobbyQueueManager.statePlaceholder());
                return registration;
            } catch (RuntimeException | LinkageError failure) {
                registration.close();
                throw failure;
            }
        }

        private me.neznamy.tab.api.placeholder.PlayerPlaceholder register(
                String identifier, Function<me.neznamy.tab.api.TabPlayer, String> value) {
            me.neznamy.tab.api.placeholder.PlayerPlaceholder placeholder =
                    manager.registerPlayerPlaceholder(identifier, 1000, value);
            placeholders.add(placeholder);
            return placeholder;
        }

        private void resetRoleOrder(Player player) {
            if (roleOrderPlaceholder == null) return;
            try {
                me.neznamy.tab.api.TabAPI api = me.neznamy.tab.api.TabAPI.getInstance();
                if (api == null) return;
                me.neznamy.tab.api.TabPlayer tabPlayer = api.getPlayer(player.getUniqueId());
                if (tabPlayer != null) roleOrderPlaceholder.updateValue(tabPlayer, "0");
            } catch (RuntimeException | LinkageError failure) {
                plugin.getLogger().log(Level.FINE,
                        "Could not immediately reset the departing player's TAB role-order value.", failure);
            }
        }

        private static String roleColor(String role) {
            return switch (role) {
                case "Speedrunner" -> "&aSpeedrunner";
                case "Hunter" -> "&cHunter";
                case "Spectator" -> "&7Spectator";
                default -> "&eRandom";
            };
        }

        @Override
        public void close() {
            for (me.neznamy.tab.api.placeholder.PlayerPlaceholder placeholder : placeholders) {
                try {
                    manager.unregisterPlaceholder(placeholder);
                } catch (RuntimeException | LinkageError failure) {
                    plugin.getLogger().log(Level.WARNING, "Could not unregister TAB placeholder "
                            + placeholder.getIdentifier() + ".", failure);
                }
            }
            placeholders.clear();
        }
    }
}
