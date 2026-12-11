package cn.velochat.bridge;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.user.User;
import org.slf4j.Logger;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

public final class LuckPermsHook {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .build();
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final Pattern MINI_TAG = Pattern.compile("</?[a-z#][a-z0-9_:#-]{0,32}>", Pattern.CASE_INSENSITIVE);
    private static final int MAX_PREFIX_LENGTH = 128;

    private final ProxyServer server;
    private final Logger logger;
    private final PluginConfig.PrefixFormat prefixFormat;
    private final AtomicBoolean warned = new AtomicBoolean();
    private volatile LuckPerms luckPerms;

    public LuckPermsHook(ProxyServer server, Logger logger, PluginConfig.PrefixFormat prefixFormat) {
        this.server = server;
        this.logger = logger;
        this.prefixFormat = prefixFormat;
    }

    public boolean isAvailable() {
        return this.api() != null;
    }

    public Component prefix(Player player) {
        LuckPerms luckPermsApi = this.api();
        if (luckPermsApi == null) {
            return null;
        }

        User user = luckPermsApi.getUserManager().getUser(player.getUniqueId());
        if (user == null) {
            return null;
        }

        String prefix = user.getCachedData().getMetaData().getPrefix();
        return prefix != null && !prefix.isBlank() ? this.parse(prefix) : null;
    }

    Component parse(String rawPrefix) {
        String value = rawPrefix.strip();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > MAX_PREFIX_LENGTH) {
            value = value.substring(0, MAX_PREFIX_LENGTH);
        }

        boolean miniMessage = switch (this.prefixFormat) {
            case MINIMESSAGE -> true;
            case LEGACY -> false;
            case AUTO -> MINI_TAG.matcher(value).find();
        };

        if (miniMessage) {
            try {
                return sanitize(MINI.deserialize(value, TagResolver.standard()));
            } catch (RuntimeException ex) {
                return Component.text(value);
            }
        }
        return LEGACY.deserialize(value.replace('§', '&'));
    }

    static Component sanitize(Component component) {
        Component clean;
        if (component instanceof TextComponent text) {
            clean = Component.text(text.content());
        } else if (component instanceof TranslatableComponent translatable) {
            clean = Component.translatable(translatable.key());
        } else {
            clean = Component.empty();
        }

        clean = clean.style(safeStyle(component.style()));
        for (Component child : component.children()) {
            clean = clean.append(sanitize(child));
        }
        return clean;
    }

    private static Style safeStyle(Style style) {
        return Style.style()
                .color(style.color())
                .decorations(style.decorations())
                .shadowColor(style.shadowColor())
                .build();
    }

    private LuckPerms api() {
        LuckPerms current = this.luckPerms;
        if (current != null) {
            return current;
        }

        synchronized (this) {
            if (this.luckPerms != null) {
                return this.luckPerms;
            }
            if (this.server.getPluginManager().getPlugin("luckperms").isEmpty()) {
                this.warnOnce("未检测到 LuckPerms 插件，聊天前缀将为空。");
                return null;
            }
            try {
                this.luckPerms = LuckPermsProvider.get();
                return this.luckPerms;
            } catch (IllegalStateException ex) {
                this.warnOnce("LuckPerms 已安装但 API 尚未就绪，聊天前缀暂时为空：" + ex.getMessage());
                return null;
            }
        }
    }

    private void warnOnce(String message) {
        if (this.warned.compareAndSet(false, true)) {
            this.logger.warn(message);
        }
    }
}
