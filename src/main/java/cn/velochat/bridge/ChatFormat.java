package cn.velochat.bridge;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

import java.util.List;
import java.util.regex.Pattern;

public final class ChatFormat {
    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final List<String> TAGS = List.of("server", "prefix", "player", "message");

    private final String templateWithPrefix;
    private final String templateWithoutPrefix;

    public ChatFormat(PluginConfig config) {
        this.templateWithPrefix = normalize(config.format());
        this.templateWithoutPrefix = normalize(config.formatWithoutPrefix());
    }

    public Component render(String serverName, Component prefix, String playerName, String message) {
        TagResolver.Builder tags = TagResolver.builder()
                .tag("server", Tag.inserting(Component.text(serverName)))
                .tag("player", Tag.inserting(Component.text(playerName)))
                .tag("message", Tag.inserting(Component.text(message)));

        String template = this.templateWithoutPrefix;
        if (prefix != null) {
            tags.tag("prefix", Tag.inserting(prefix));
            template = this.templateWithPrefix;
        }

        try {
            return MINI_MESSAGE.deserialize(template, tags.build());
        } catch (RuntimeException ex) {
            return Component.text()
                    .append(Component.text("[" + serverName + "] ", TextColor.color(0x555555)))
                    .append(prefix == null ? Component.empty() : prefix.append(Component.text(" ")))
                    .append(Component.text(playerName + ": " + message, NamedTextColor.WHITE))
                    .build();
        }
    }

    private static String normalize(String template) {
        String result = template;
        for (String tag : TAGS) {
            result = result.replaceAll(
                    Pattern.quote("<" + tag + ">") + "(?!</" + tag + ">)",
                    "<" + tag + "></" + tag + ">"
            );
        }
        return result;
    }
}
