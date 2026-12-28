package com.voicenation.manhunt;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

public final class Text {
    public static final String PREFIX =
            "<gradient:#E03CE0:#FF55FF><bold>VoiceNation</bold></gradient> <dark_gray>┃ <gray>";
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private Text() {}

    public static Component message(String body) {
        return MINI_MESSAGE.deserialize(PREFIX + body);
    }

    public static Component component(String markup) {
        return MINI_MESSAGE.deserialize(markup);
    }

    public static String escape(String input) {
        return MINI_MESSAGE.escapeTags(input == null ? "" : input);
    }

    public static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }
}
