package com.voicenation.manhunt.gui;

import com.voicenation.manhunt.VoiceNationManhunt;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.File;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class GuiTitleBuilder {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Key DEFAULT_FONT = Key.key("voicenation", "gui");
    private static final String DEFAULT_PREFIX = "\uF808";
    private static final int TRANSPARENT_SLOT_MODEL_DATA = 1001;
    private static final Set<String> INVALID_COLOR_WARNINGS = ConcurrentHashMap.newKeySet();

    private final VoiceNationManhunt plugin;
    private volatile YamlConfiguration textures;

    public GuiTitleBuilder(VoiceNationManhunt plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        File configFile = new File(plugin.getDataFolder(), "gui-textures.yml");
        textures = YamlConfiguration.loadConfiguration(configFile);
        INVALID_COLOR_WARNINGS.clear();
    }

    public Component build(Player player, String menuId, String fallbackMiniMessage) {
        Component fallback = MINI_MESSAGE.deserialize(fallbackMiniMessage);
        ConfigurationSection menu = textures.getConfigurationSection(menuId);
        if (menu == null || !menu.getBoolean("enabled", false)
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

    public void applyCustomModelData(ItemStack item, String menuId, String itemId) {
        int customModelData = textures.getInt(
                menuId + ".items." + itemId + ".custom-model-data",
                textures.getInt(menuId + ".items.default.custom-model-data", 0));
        if (customModelData <= 0) return;

        ItemMeta meta = item.getItemMeta();
        if (meta == null) return;
        meta.setCustomModelData(customModelData);
        item.setItemMeta(meta);
    }

    public void hideFillerIfEnabled(ItemStack item, String menuId) {
        if (item == null || !textures.getBoolean(menuId + ".enabled", false)) return;
        item.setType(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return;
        meta.displayName(Component.empty());
        meta.setCustomModelData(TRANSPARENT_SLOT_MODEL_DATA);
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
