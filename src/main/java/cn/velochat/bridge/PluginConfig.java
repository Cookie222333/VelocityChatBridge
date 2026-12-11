package cn.velochat.bridge;

import org.slf4j.Logger;
import org.spongepowered.configurate.ConfigurationNode;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class PluginConfig {
    private static final String DEFAULT_FORMAT =
            "<dark_gray>[</dark_gray><aqua><server></aqua><dark_gray>]</dark_gray> <prefix> <white><player></white><gray>: </gray><white><message></white>";
    private static final String DEFAULT_FORMAT_NO_PREFIX =
            "<dark_gray>[</dark_gray><aqua><server></aqua><dark_gray>]</dark_gray> <white><player></white><gray>: </gray><white><message></white>";
    private static final String DEFAULT_FILE = """
            # VelocityChatBridge —— 代理端聊天统一格式 / 跨服广播
            # 模板语法: MiniMessage (https://docs.advntr.dev/minimessage/format.html)
            # 可用占位标签: <server> <prefix> <player> <message>
            # 占位内容以组件插入, 玩家消息不会被解析为 MiniMessage。

            # 玩家有 LuckPerms 前缀时使用的格式
            format: "<dark_gray>[</dark_gray><aqua><server></aqua><dark_gray>]</dark_gray> <prefix> <white><player></white><gray>: </gray><white><message></white>"

            # 玩家没有前缀时使用的格式
            format-without-prefix: "<dark_gray>[</dark_gray><aqua><server></aqua><dark_gray>]</dark_gray> <white><player></white><gray>: </gray><white><message></white>"

            # 玩家正在切换子服(无当前子服)时显示的占位名称
            unknown-server: "切换中"

            # LuckPerms 前缀的解析方式:
            #   auto        自动判断(含 <red> 这类标签按 MiniMessage 解析, 否则按 & 传统色码)
            #   legacy      强制按 & 传统色码解析(LuckPerms 默认存法)
            #   minimessage 强制按 MiniMessage 解析, 并剥离 <click>/<hover> 等交互标签
            prefix-format: "auto"

            # 是否取消原版 PlayerChatEvent(阻止消息进入子服)。
            # 必须为 true 才能保证"全服只出现一条统一格式的消息";
            # 设为 false 时本插件既不取消也不广播(否则同一句话会出现两条), 聊天格式不会被统一。
            cancel-event: true

            # 子服聊天由谁输出(推荐方案):
            #   vanilla  默认。子服原版/SignedVelocity 负责子服端, 本插件按 signed-chat 策略处理。
            #   silent   子服已安装 Fabric Chat Silencer(吞掉玩家聊天广播)。此模式下本插件
            #            不取消事件(绝不踢人)、直接由代理端统一广播, 完全不需要 SignedVelocity。
            #            ★ 这是最稳的方案: 一条消息、格式统一、无 CANCEL 队列错位问题。
            backend-chat: "vanilla"

            # 签名聊天的处理策略(仅当 backend-chat: vanilla 且 cancel-event: true 时生效)。
            # 背景: 1.19.1 起客户端聊天包带签名, 代理端"取消"签名消息会被 Velocity 判定为
            # 非法协议状态并直接断开玩家(A plugin tried to cancel a signed chat message)。
            # 只有 SignedVelocity 这类"代理端取消 + 子服端执行"的插件(双端同版本)能合法做到取消。
            #   auto         有 SignedVelocity -> 取消(由它同步给子服执行, 不会踢人);
            #                没有 -> 放行(由子服广播, 格式不统一, 但不会踢人)。默认值。
            #   passthrough  1.19.1+ 玩家一律放行: 绝不踢人, 绝不重复, 但格式不统一。
            #   force        1.19.1+ 玩家一律取消: 没有 SignedVelocity 时玩家会被立刻断开,
            #                仅用于排障。
            signed-chat: "auto"

            # 子服显示名映射: velocity.toml 中的服务器名 -> 聊天中显示的名称
            server-aliases:
              lobby: "大厅"
              survival: "生存"
              resource: "资源"
            """;

    private final String format;
    private final String formatWithoutPrefix;
    private final String unknownServer;
    private final boolean cancelEvent;
    private final BackendChat backendChat;
    private final SignedChat signedChat;
    private final PrefixFormat prefixFormat;
    private final Map<String, String> serverAliases;

    private PluginConfig(
            String format,
            String formatWithoutPrefix,
            String unknownServer,
            boolean cancelEvent,
            BackendChat backendChat,
            SignedChat signedChat,
            PrefixFormat prefixFormat,
            Map<String, String> serverAliases
    ) {
        this.format = format;
        this.formatWithoutPrefix = formatWithoutPrefix;
        this.unknownServer = unknownServer;
        this.cancelEvent = cancelEvent;
        this.backendChat = backendChat;
        this.signedChat = signedChat;
        this.prefixFormat = prefixFormat;
        this.serverAliases = serverAliases;
    }

    public String format() {
        return this.format;
    }

    public String formatWithoutPrefix() {
        return this.formatWithoutPrefix;
    }

    public String unknownServer() {
        return this.unknownServer;
    }

    public boolean cancelEvent() {
        return this.cancelEvent;
    }

    public BackendChat backendChat() {
        return this.backendChat;
    }

    public SignedChat signedChat() {
        return this.signedChat;
    }

    public PrefixFormat prefixFormat() {
        return this.prefixFormat;
    }

    public String displayName(String serverName) {
        return this.serverAliases.getOrDefault(serverName, serverName);
    }

    public static PluginConfig load(Path dataDirectory, Logger logger) {
        Path file = dataDirectory.resolve("config.yml");
        try {
            Files.createDirectories(dataDirectory);
            if (Files.notExists(file)) {
                Files.writeString(file, DEFAULT_FILE, StandardCharsets.UTF_8);
            }

            ConfigurationNode root = YamlConfigurationLoader.builder().path(file).build().load();
            Map<String, String> aliases = new HashMap<>();
            for (Map.Entry<Object, ? extends ConfigurationNode> entry : root.node("server-aliases").childrenMap().entrySet()) {
                String key = String.valueOf(entry.getKey());
                String value = entry.getValue().getString(key);
                if (value != null && !value.isBlank()) {
                    aliases.put(key, value);
                }
            }

            if (!root.node("signed-velocity-mode").virtual()) {
                logger.warn("config.yml 里的 signed-velocity-mode 已在 v1.5.0 移除：takeover（在 SignedVelocity 之后重新取消）会让 1.19.1+ 玩家被踢，该键已被忽略，可以直接删除。");
            }
            if (root.node("backend-chat").virtual()) {
                logger.warn("config.yml 缺少 backend-chat，已按默认 vanilla 运行。若子服已装 Fabric Chat Silencer，请在该文件加一行 backend-chat: \"silent\"（或游戏内执行 /vcb backend silent 立即生效），否则玩家发言会被子服吞掉、代理又不广播，导致消息完全消失。");
            }

            return new PluginConfig(
                    requireNonBlank(root, "format", DEFAULT_FORMAT),
                    requireNonBlank(root, "format-without-prefix", DEFAULT_FORMAT_NO_PREFIX),
                    root.node("unknown-server").getString("切换中"),
                    root.node("cancel-event").getBoolean(true),
                    parseBackendChat(root.node("backend-chat").getString("vanilla"), logger),
                    parseSignedChat(root.node("signed-chat").getString("auto"), logger),
                    parsePrefixFormat(root.node("prefix-format").getString("auto"), logger),
                    Map.copyOf(aliases)
            );
        } catch (IOException | RuntimeException ex) {
            logger.error("读取 config.yml 失败，使用内置默认配置", ex);
            return defaults();
        }
    }

    public static PluginConfig defaults() {
        return new PluginConfig(
                DEFAULT_FORMAT,
                DEFAULT_FORMAT_NO_PREFIX,
                "切换中",
                true,
                BackendChat.VANILLA,
                SignedChat.AUTO,
                PrefixFormat.AUTO,
                Map.of()
        );
    }

    public static PluginConfig withBackendChat(BackendChat backendChat) {
        return new PluginConfig(
                DEFAULT_FORMAT,
                DEFAULT_FORMAT_NO_PREFIX,
                "切换中",
                true,
                backendChat,
                SignedChat.AUTO,
                PrefixFormat.AUTO,
                Map.of()
        );
    }

    private static BackendChat parseBackendChat(String raw, Logger logger) {
        if (raw == null || raw.isBlank()) {
            return BackendChat.VANILLA;
        }
        try {
            return BackendChat.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            logger.warn("backend-chat 取值 '{}' 无效，回退为 vanilla（可选 vanilla/silent）", raw);
            return BackendChat.VANILLA;
        }
    }

    private static SignedChat parseSignedChat(String raw, Logger logger) {
        if (raw == null || raw.isBlank()) {
            return SignedChat.AUTO;
        }
        try {
            return SignedChat.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            logger.warn("signed-chat 取值 '{}' 无效，回退为 auto（可选 auto/passthrough/force）", raw);
            return SignedChat.AUTO;
        }
    }

    private static PrefixFormat parsePrefixFormat(String raw, Logger logger) {
        if (raw == null || raw.isBlank()) {
            return PrefixFormat.AUTO;
        }
        try {
            return PrefixFormat.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            logger.warn("prefix-format 取值 '{}' 无效，回退为 auto（可选 auto/legacy/minimessage）", raw);
            return PrefixFormat.AUTO;
        }
    }

    private static String requireNonBlank(ConfigurationNode root, String key, String fallback) {
        String value = root.node(key).getString(fallback);
        return value != null && !value.isBlank() ? value : fallback;
    }

    public enum BackendChat {
        VANILLA,
        SILENT
    }

    public enum PrefixFormat {
        AUTO,
        LEGACY,
        MINIMESSAGE
    }

    public enum SignedChat {
        AUTO,
        PASSTHROUGH,
        FORCE
    }
}
