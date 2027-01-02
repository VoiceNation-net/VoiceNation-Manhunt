package com.voicenation.manhunt.gui;

import com.voicenation.manhunt.VoiceNationManhunt;
import org.bukkit.NamespacedKey;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class GuiTitleBuilder {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Key DEFAULT_FONT = Key.key("voicenation", "gui");
    private static final String DEFAULT_PREFIX = "\uF808";
    private static final Set<String> INVALID_COLOR_WARNINGS = ConcurrentHashMap.newKeySet();
    private static final Set<String> INVALID_ITEM_MODEL_WARNINGS = ConcurrentHashMap.newKeySet();
    private static final String[] SETTINGS_SUBMENU_DEFAULTS = {
            """
                    settings-compass:
                      enabled: true
                      font: "voicenation:gui"
                      negative-space-prefix: "\\uF808"
                      glyph: "\\uE028"
                      title-color: "#FFFFFF"
                      overlay-title: ""
                      items:
                        default:
                          item-model: "voicenation:icon_map_vote"
                        slot-18:
                          item-model: "voicenation:icon_back"
                    """,
            """
                    settings-time:
                      enabled: true
                      font: "voicenation:gui"
                      negative-space-prefix: "\\uF808"
                      glyph: "\\uE029"
                      title-color: "#FFFFFF"
                      overlay-title: ""
                      items:
                        default:
                          item-model: "voicenation:icon_settings_time"
                        slot-18:
                          item-model: "voicenation:icon_back"
                    """,
            """
                    settings-lives:
                      enabled: true
                      font: "voicenation:gui"
                      negative-space-prefix: "\\uF808"
                      glyph: "\\uE02A"
                      title-color: "#FFFFFF"
                      overlay-title: ""
                      items:
                        default:
                          item-model: "voicenation:icon_settings_lives"
                        slot-18:
                          item-model: "voicenation:icon_back"
                    """,
            """
                    settings-portal:
                      enabled: true
                      font: "voicenation:gui"
                      negative-space-prefix: "\\uF808"
                      glyph: "\\uE02B"
                      title-color: "#FFFFFF"
                      overlay-title: ""
                      items:
                        default:
                          item-model: "voicenation:icon_settings_dragon"
                        slot-18:
                          item-model: "voicenation:icon_back"
                    """
    };

    private final VoiceNationManhunt plugin;
    private volatile YamlConfiguration textures;

    public GuiTitleBuilder(VoiceNationManhunt plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        File configFile = new File(plugin.getDataFolder(), "gui-textures.yml");
        YamlConfiguration loaded = YamlConfiguration.loadConfiguration(configFile);
        int configVersion = loaded.getInt("config-version", 0);
        if (configVersion < 3) {
            try {
                String contents = Files.readString(configFile.toPath(), StandardCharsets.UTF_8);
                if (configVersion < 2) {
                    contents = contents.replaceAll("(?m)^([ \\t]*enabled:[ \\t]*)false[ \\t]*$", "$1true");
                }
                contents = contents
                        .replace("voicenation:icon_runner", "voicenation:icon_role_runner")
                        .replace("voicenation:icon_hunter", "voicenation:icon_role_hunter");
                if ("voicenation:icon_settings".equals(
                        loaded.getString("game-settings.items.default.item-model", ""))) {
                    contents = contents.replace(
                            "    default:\n      item-model: \"voicenation:icon_settings\"\n",
                            "    slot-10:\n      item-model: \"voicenation:icon_settings_compass\"\n"
                                    + "    slot-12:\n      item-model: \"voicenation:icon_settings_time\"\n"
                                    + "    slot-14:\n      item-model: \"voicenation:icon_settings_lives\"\n"
                                    + "    slot-16:\n      item-model: \"voicenation:icon_settings_dragon\"\n");
                }
                for (String defaults : SETTINGS_SUBMENU_DEFAULTS) {
                    String section = defaults.stripLeading();
                    String menuId = section.substring(0, section.indexOf(':'));
                    if (!loaded.contains(menuId)) contents = contents.stripTrailing() + "\n\n" + section;
                }
                if (loaded.contains("config-version")) {
                    contents = contents.replaceAll("(?m)^config-version:[^\\r\\n]*$", "config-version: 3");
                } else {
                    contents = contents.stripTrailing() + "\n\nconfig-version: 3\n";
                }
                Files.writeString(configFile.toPath(), contents, StandardCharsets.UTF_8);
            } catch (IOException exception) {
                throw new IllegalStateException("Could not migrate gui-textures.yml to version 3.", exception);
            }
            loaded = YamlConfiguration.loadConfiguration(configFile);
        }
        textures = loaded;
        INVALID_COLOR_WARNINGS.clear();
        INVALID_ITEM_MODEL_WARNINGS.clear();
    }

    public boolean isEnabled(String menuId) {
        return textures.getBoolean(menuId + ".enabled", true);
    }

    public Component build(Player player, String menuId, String fallbackMiniMessage) {
        Component fallback = MINI_MESSAGE.deserialize(fallbackMiniMessage);
        ConfigurationSection menu = textures.getConfigurationSection(menuId);
        if (menu == null || !menu.getBoolean("enabled", true)
                || player.getUniqueId().getMostSignificantBits() == 0L) {
            return fallback;
        }

        String glyph = decodeUnicodeEscapes(menu.getString("glyph", ""));
        if (glyph.isEmpty()) return fallback;
        String color = menu.getString("title-color", "#FFFFFF");
        if (!"#FFFFFF".equalsIgnoreCase(color) && INVALID_COLOR_WARNINGS.add(menuId)) {
            plugin.getLogger().warning("GUI texture title-color for '" + menuId
                    + "' must remain #FFFFFF; rendering it white.");
        }

        Key font = fontKey(menu.getString("font", "voicenation:gui"), menuId);
        String prefix = decodeUnicodeEscapes(menu.getString("negative-space-prefix", DEFAULT_PREFIX));
        Component title = Component.text(prefix + glyph).font(font).color(NamedTextColor.WHITE);
        String overlay = decodeUnicodeEscapes(menu.getString("overlay-title", ""));
        if (!overlay.isEmpty()) {
            title = title.append(Component.text(overlay, NamedTextColor.WHITE));
        }
        return title;
    }

    public void applyItemModel(ItemStack item, String menuId, String itemId) {
        if (!textures.getBoolean(menuId + ".enabled", true)) return;
        String itemModel = textures.getString(menuId + ".items." + itemId + ".item-model",
                textures.getString(menuId + ".items.default.item-model", ""));
        if (itemModel == null || itemModel.isBlank()) return;
        NamespacedKey key = NamespacedKey.fromString(itemModel);
        if (key == null) {
            if (INVALID_ITEM_MODEL_WARNINGS.add(menuId + ":" + itemId)) {
                plugin.getLogger().warning("Invalid GUI item-model for '" + menuId + "." + itemId
                        + "': " + itemModel);
            }
            return;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return;
        meta.setItemModel(key);
        item.setItemMeta(meta);
    }

    private Key fontKey(String value, String menuId) {
        try {
            String[] parts = value.split(":", 2);
            return parts.length == 2 ? Key.key(parts[0], parts[1]) : Key.key("minecraft", parts[0]);
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Invalid GUI font for '" + menuId + "'; using voicenation:gui.");
            return DEFAULT_FONT;
        }
    }

    private String decodeUnicodeEscapes(String value) {
        StringBuilder decoded = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            if (value.charAt(index) == '\\' && index + 5 < value.length()
                    && value.charAt(index + 1) == 'u') {
                int codeUnit = 0;
                boolean valid = true;
                for (int digitIndex = index + 2; digitIndex <= index + 5; digitIndex++) {
                    int digit = Character.digit(value.charAt(digitIndex), 16);
                    if (digit < 0) {
                        valid = false;
                        break;
                    }
                    codeUnit = (codeUnit << 4) | digit;
                }
                if (valid) {
                    decoded.append((char) codeUnit);
                    index += 5;
                    continue;
                }
            }
            decoded.append(value.charAt(index));
        }
        return decoded.toString();
    }
}
