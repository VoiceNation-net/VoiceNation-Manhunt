package com.voicenation.manhunt.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.user.User;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

public final class RankMessageFormatter {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final AtomicBoolean LUCKPERMS_WARNING_LOGGED = new AtomicBoolean();

    private RankMessageFormatter() { }

    public static Component joined(JavaPlugin plugin, Player player) {
        return Component.text("»", NamedTextColor.GREEN)
                .append(Component.text(" "))
                .append(playerIdentity(plugin, player))
                .append(Component.text(" joined the server.", NamedTextColor.GRAY));
    }

    public static Component left(JavaPlugin plugin, Player player) {
        return Component.text("«", NamedTextColor.RED)
                .append(Component.text(" "))
                .append(playerIdentity(plugin, player))
                .append(Component.text(" left the server.", NamedTextColor.GRAY));
    }

    public static Component killed(Player victim, Player killer, JavaPlugin plugin) {
        Component message = Component.text(killer == null ? "☠" : "⚔", NamedTextColor.RED)
                .append(Component.text(" "))
                .append(playerIdentity(plugin, victim));
        if (killer == null) {
            return message.append(Component.text(" died.", NamedTextColor.GRAY));
        }
        return message.append(Component.text(" was slain by ", NamedTextColor.GRAY))
                .append(playerIdentity(plugin, killer))
                .append(Component.text(".", NamedTextColor.GRAY));
    }

    private static Component playerIdentity(JavaPlugin plugin, Player player) {
        String prefix = luckPermsPrefix(plugin, player).strip();
        TextColor nameColor = lastPrefixColor(prefix);
        Component name = Component.text(player.getName()).color(nameColor);
        if (prefix.isEmpty()) return name;
        return parsePrefix(plugin, prefix)
                .append(Component.text(" "))
                .append(name);
    }

    private static String luckPermsPrefix(JavaPlugin plugin, Player player) {
        if (!Bukkit.getPluginManager().isPluginEnabled("LuckPerms")) return "";
        try {
            User user = LuckPermsProvider.get().getUserManager().getUser(player.getUniqueId());
            String prefix = user == null ? null : user.getCachedData().getMetaData().getPrefix();
            return prefix == null ? "" : prefix;
        } catch (IllegalStateException | LinkageError exception) {
            if (LUCKPERMS_WARNING_LOGGED.compareAndSet(false, true)) {
                plugin.getLogger().log(Level.WARNING,
                        "LuckPerms is enabled but its prefix service is unavailable; using gray names.", exception);
            }
            return "";
        }
    }

    private static Component parsePrefix(JavaPlugin plugin, String prefix) {
        try {
            if (prefix.indexOf('<') >= 0 && prefix.indexOf('>') > prefix.indexOf('<')) {
                return MINI_MESSAGE.deserialize(prefix);
            }
            if (prefix.indexOf('\u00a7') >= 0) {
                return LegacyComponentSerializer.legacySection().deserialize(prefix);
            }
            if (containsLegacyAmpersandCode(prefix)) {
                return LegacyComponentSerializer.legacyAmpersand().deserialize(prefix);
            }
            return Component.text(prefix);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.WARNING,
                    "Could not parse a LuckPerms prefix; rendering it as plain text.", exception);
            return Component.text(prefix);
        }
    }

    private static TextColor lastPrefixColor(String prefix) {
        TextColor last = NamedTextColor.GRAY;
        for (int index = 0; index < prefix.length();) {
            char current = prefix.charAt(index);
            if (current == '<') {
                int end = prefix.indexOf('>', index + 1);
                if (end < 0) break;
                TextColor color = miniMessageColor(prefix.substring(index + 1, end));
                if (color != null) last = color;
                index = end + 1;
            } else if ((current == '\u00a7' || current == '&') && index + 1 < prefix.length()) {
                LegacyColor legacy = legacyColor(prefix, index);
                if (legacy != null) {
                    last = legacy.color();
                    index = legacy.nextIndex();
                } else {
                    index += 2;
                }
            } else {
                index++;
            }
        }
        return last;
    }

    private static TextColor miniMessageColor(String tag) {
        String value = tag.trim().toLowerCase(java.util.Locale.ROOT);
        if (value.startsWith("/")) return null;
        if (value.startsWith("gradient:")) {
            String[] parts = value.split(":");
            for (int index = parts.length - 1; index > 0; index--) {
                TextColor color = parseColor(parts[index]);
                if (color != null) return color;
            }
            return null;
        }
        if (value.startsWith("color:")) value = value.substring("color:".length());
        return parseColor(value);
    }

    private static TextColor parseColor(String value) {
        if (value.startsWith("#")) {
            String hex = value.substring(1);
            if (hex.length() == 3) {
                hex = "" + hex.charAt(0) + hex.charAt(0)
                        + hex.charAt(1) + hex.charAt(1) + hex.charAt(2) + hex.charAt(2);
            }
            if (hex.length() != 6) return null;
            try {
                return TextColor.color(Integer.parseInt(hex, 16));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return switch (value) {
            case "black" -> NamedTextColor.BLACK;
            case "dark_blue" -> NamedTextColor.DARK_BLUE;
            case "dark_green" -> NamedTextColor.DARK_GREEN;
            case "dark_aqua" -> NamedTextColor.DARK_AQUA;
            case "dark_red" -> NamedTextColor.DARK_RED;
            case "dark_purple" -> NamedTextColor.DARK_PURPLE;
            case "gold" -> NamedTextColor.GOLD;
            case "gray", "grey" -> NamedTextColor.GRAY;
            case "dark_gray", "dark_grey" -> NamedTextColor.DARK_GRAY;
            case "blue" -> NamedTextColor.BLUE;
            case "green" -> NamedTextColor.GREEN;
            case "aqua" -> NamedTextColor.AQUA;
            case "red" -> NamedTextColor.RED;
            case "light_purple" -> NamedTextColor.LIGHT_PURPLE;
            case "yellow" -> NamedTextColor.YELLOW;
            case "white" -> NamedTextColor.WHITE;
            default -> null;
        };
    }

    private static LegacyColor legacyColor(String value, int index) {
        char marker = value.charAt(index);
        char code = Character.toLowerCase(value.charAt(index + 1));
        if (code == '#' && index + 8 <= value.length()) {
            TextColor hex = parseColor(value.substring(index + 1, index + 8));
            if (hex != null) return new LegacyColor(hex, index + 8);
        }
        if (code == 'x') {
            StringBuilder hex = new StringBuilder(6);
            int cursor = index + 2;
            for (int digit = 0; digit < 6; digit++) {
                if (cursor + 1 >= value.length() || value.charAt(cursor) != marker) return null;
                hex.append(value.charAt(cursor + 1));
                cursor += 2;
            }
            TextColor color = parseColor("#" + hex);
            return color == null ? null : new LegacyColor(color, cursor);
        }
        TextColor color = switch (code) {
            case '0' -> NamedTextColor.BLACK;
            case '1' -> NamedTextColor.DARK_BLUE;
            case '2' -> NamedTextColor.DARK_GREEN;
            case '3' -> NamedTextColor.DARK_AQUA;
            case '4' -> NamedTextColor.DARK_RED;
            case '5' -> NamedTextColor.DARK_PURPLE;
            case '6' -> NamedTextColor.GOLD;
            case '7' -> NamedTextColor.GRAY;
            case '8' -> NamedTextColor.DARK_GRAY;
            case '9' -> NamedTextColor.BLUE;
            case 'a' -> NamedTextColor.GREEN;
            case 'b' -> NamedTextColor.AQUA;
            case 'c' -> NamedTextColor.RED;
            case 'd' -> NamedTextColor.LIGHT_PURPLE;
            case 'e' -> NamedTextColor.YELLOW;
            case 'f' -> NamedTextColor.WHITE;
            default -> null;
        };
        return color == null ? null : new LegacyColor(color, index + 2);
    }

    private static boolean containsLegacyAmpersandCode(String value) {
        for (int index = 0; index + 1 < value.length(); index++) {
            if (value.charAt(index) == '&'
                    && "0123456789abcdefklmnorx#".indexOf(Character.toLowerCase(value.charAt(index + 1))) >= 0) {
                return true;
            }
        }
        return false;
    }

    private record LegacyColor(TextColor color, int nextIndex) { }
}
