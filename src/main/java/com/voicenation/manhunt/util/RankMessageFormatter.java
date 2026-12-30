package com.voicenation.manhunt.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.user.User;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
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
        String prefix = trimTrailingPrefixWhitespace(legacyToMiniMessage(luckPermsPrefix(plugin, player)));
        TextColor nameColor = lastPrefixColor(prefix);
        Component name = Component.text(player.getName()).color(nameColor);
        if (prefix.isEmpty()) return name;
        return parsePrefix(plugin, prefix)
                .append(Component.text(" "))
                .append(name);
    }

    private static String trimTrailingPrefixWhitespace(String value) {
        int cursor = value.length();
        List<String> trailingTags = new ArrayList<>();
        while (cursor > 0) {
            while (cursor > 0 && Character.isWhitespace(value.charAt(cursor - 1))) cursor--;
            if (cursor > 0 && value.charAt(cursor - 1) == '>') {
                int tagStart = value.lastIndexOf('<', cursor - 1);
                if (tagStart >= 0) {
                    trailingTags.add(value.substring(tagStart, cursor));
                    cursor = tagStart;
                    continue;
                }
            }
            break;
        }
        if (cursor == 0) return "";
        StringBuilder trimmed = new StringBuilder(value.substring(0, cursor));
        for (int index = trailingTags.size() - 1; index >= 0; index--) {
            trimmed.append(trailingTags.get(index));
        }
        return trimmed.toString();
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
        String convertedPrefix = legacyToMiniMessage(prefix);
        try {
            if (convertedPrefix.indexOf('<') >= 0 && convertedPrefix.indexOf('>') > convertedPrefix.indexOf('<')) {
                return MINI_MESSAGE.deserialize(convertedPrefix);
            }
            return Component.text(convertedPrefix);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.WARNING,
                    "Could not parse a LuckPerms prefix; rendering it as plain text.", exception);
            return Component.text(convertedPrefix);
        }
    }

    private static String legacyToMiniMessage(String value) {
        StringBuilder converted = new StringBuilder(value.length());
        for (int index = 0; index < value.length();) {
            char marker = value.charAt(index);
            if ((marker != '&' && marker != '\u00a7') || index + 1 >= value.length()) {
                converted.append(marker);
                index++;
                continue;
            }

            char code = Character.toLowerCase(value.charAt(index + 1));
            if (code == '#' && index + 8 <= value.length()) {
                String hex = value.substring(index + 2, index + 8);
                if (isHex(hex)) {
                    converted.append("<#").append(hex).append('>');
                    index += 8;
                    continue;
                }
            }
            if (code == 'x') {
                StringBuilder hex = new StringBuilder(6);
                int cursor = index + 2;
                boolean valid = true;
                for (int digit = 0; digit < 6; digit++) {
                    if (cursor + 1 >= value.length() || value.charAt(cursor) != marker
                            || Character.digit(value.charAt(cursor + 1), 16) < 0) {
                        valid = false;
                        break;
                    }
                    hex.append(value.charAt(cursor + 1));
                    cursor += 2;
                }
                if (valid) {
                    converted.append("<#").append(hex).append('>');
                    index = cursor;
                    continue;
                }
            }

            String tag = legacyTag(code);
            if (tag == null) {
                converted.append(marker).append(value.charAt(index + 1));
            } else {
                converted.append('<').append(tag).append('>');
            }
            index += 2;
        }
        return converted.toString();
    }

    private static String legacyTag(char code) {
        return switch (code) {
            case '0' -> "black";
            case '1' -> "dark_blue";
            case '2' -> "dark_green";
            case '3' -> "dark_aqua";
            case '4' -> "dark_red";
            case '5' -> "dark_purple";
            case '6' -> "gold";
            case '7' -> "gray";
            case '8' -> "dark_gray";
            case '9' -> "blue";
            case 'a' -> "green";
            case 'b' -> "aqua";
            case 'c' -> "red";
            case 'd' -> "light_purple";
            case 'e' -> "yellow";
            case 'f' -> "white";
            case 'k' -> "obfuscated";
            case 'l' -> "bold";
            case 'm' -> "strikethrough";
            case 'n' -> "underlined";
            case 'o' -> "italic";
            case 'r' -> "reset";
            default -> null;
        };
    }

    private static boolean isHex(String value) {
        for (int index = 0; index < value.length(); index++) {
            if (Character.digit(value.charAt(index), 16) < 0) return false;
        }
        return true;
    }

    private static TextColor lastPrefixColor(String prefix) {
        TextColor last = NamedTextColor.GRAY;
        for (int index = 0; index < prefix.length();) {
            char current = prefix.charAt(index);
            if (current == '<') {
                int end = prefix.indexOf('>', index + 1);
                if (end < 0) break;
                String tag = prefix.substring(index + 1, end).trim();
                if (tag.equalsIgnoreCase("reset")) last = NamedTextColor.GRAY;
                TextColor color = miniMessageColor(tag);
                if (color != null) last = color;
                index = end + 1;
            } else if ((current == '\u00a7' || current == '&') && index + 1 < prefix.length()) {
                if (Character.toLowerCase(prefix.charAt(index + 1)) == 'r') {
                    last = NamedTextColor.GRAY;
                    index += 2;
                    continue;
                }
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

    private record LegacyColor(TextColor color, int nextIndex) { }
}
