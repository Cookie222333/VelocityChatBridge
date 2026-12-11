package cn.velochat.bridge;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

public final class VcbCommand implements SimpleCommand {
    public static final String PERMISSION = "velocitychatbridge.admin";

    private final ProxyServer server;
    private final PluginConfig config;
    private final LuckPermsHook luckPerms;
    private final ChatListener listener;
    private final String version;
    private final AtomicReference<String> signedSync;

    public VcbCommand(
            ProxyServer server,
            PluginConfig config,
            LuckPermsHook luckPerms,
            ChatListener listener,
            String version,
            AtomicReference<String> signedSync
    ) {
        this.server = server;
        this.config = config;
        this.luckPerms = luckPerms;
        this.listener = listener;
        this.version = version;
        this.signedSync = signedSync;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        if (!source.hasPermission(PERMISSION)) {
            source.sendMessage(Component.text("缺少权限 " + PERMISSION, NamedTextColor.RED));
            return;
        }

        String[] args = invocation.arguments();
        if (args.length >= 2 && "mode".equalsIgnoreCase(args[0])) {
            this.switchMode(source, args[1]);
            return;
        }
        if (args.length >= 2 && "backend".equalsIgnoreCase(args[0])) {
            this.switchBackend(source, args[1]);
            return;
        }

        source.sendMessage(Component.text("VelocityChatBridge " + this.version, NamedTextColor.AQUA));
        PluginConfig.BackendChat backend = this.listener.effectiveBackendChat();
        source.sendMessage(line(
                "子服聊天模式",
                backend.name().toLowerCase(Locale.ROOT)
                        + (backend == PluginConfig.BackendChat.SILENT
                        ? "（子服静默, 代理端放行+广播, 无需 SV）"
                        : "（子服原版/SignedVelocity）")
                        + (backend != this.config.backendChat()
                        ? " [热切换, 配置是 " + this.config.backendChat().name().toLowerCase(Locale.ROOT) + "]"
                        : "")
        ));
        source.sendMessage(line("取消事件", String.valueOf(this.config.cancelEvent())));
        source.sendMessage(line(
                "签名策略",
                this.listener.effectiveSignedChat().name().toLowerCase(Locale.ROOT)
                        + "（配置 " + this.config.signedChat().name().toLowerCase(Locale.ROOT) + "）"
        ));

        String syncName = this.signedSync.get();
        source.sendMessage(line(
                "签名同步插件",
                syncName == null
                        ? "未检测到（1.19.1+ 玩家的聊天将放行、格式不统一）"
                        : syncName + "（代理端已装）"
        ));
        source.sendMessage(line(
                "取消去向",
                syncName == null
                        ? "本插件直接取消"
                        : "由 " + syncName + " 改回 allowed 并通知子服丢弃（不会踢人）"
        ));
        if (this.listener.autoFellBack()) {
            source.sendMessage(Component.text("  注意: 已因「取消即掉线」自动降级为 passthrough", NamedTextColor.YELLOW));
        }

        source.sendMessage(line("前缀格式", this.config.prefixFormat().name().toLowerCase(Locale.ROOT)));
        source.sendMessage(line("LuckPerms", this.luckPerms.isAvailable() ? "已接入" : "未接入"));
        source.sendMessage(line("尾部确认器", this.listener.tailReady() ? "已就绪" : "启动中(约 1 秒)"));
        source.sendMessage(line("已接管 / 已放行", this.listener.bridgedCount() + " / " + this.listener.bypassedCount()));
        source.sendMessage(line("取消被改回 / 兜底放行", this.listener.flippedCount() + " / " + this.listener.rescuedCount()));
        source.sendMessage(line("疑似踢人", String.valueOf(this.listener.suspiciousKickCount())));
        if (this.listener.rescuedCount() > 0L) {
            source.sendMessage(Component.text(
                    "  注意: 存在「取消被改回失败」；这些消息由子服原版广播，格式不统一但绝不会踢人。请核对 SignedVelocity 双端版本。",
                    NamedTextColor.YELLOW
            ));
        }

        ChatListener.Probe probe = this.listener.lastProbe();
        if (probe == null) {
            source.sendMessage(line("最近一条", "本插件尚未处理过任何聊天"));
        } else {
            source.sendMessage(line("最近一条", probe.summary()));
        }

        if (source instanceof Player player) {
            source.sendMessage(line("你的协议", String.valueOf(player.getProtocolVersion())));
            source.sendMessage(line("你的判定", this.describe(player)));
        } else {
            source.sendMessage(line("在线玩家", String.valueOf(this.server.getAllPlayers().size())));
        }

        source.sendMessage(Component.text(
                "  /vcb mode <auto|passthrough|force> 热切换签名策略 | /vcb backend <vanilla|silent> 热切换子服聊天模式",
                NamedTextColor.DARK_GRAY
        ));
    }

    private void switchMode(CommandSource source, String raw) {
        PluginConfig.SignedChat mode;
        try {
            mode = PluginConfig.SignedChat.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            source.sendMessage(Component.text("未知模式 " + raw + "，可选 auto / passthrough / force", NamedTextColor.RED));
            return;
        }

        PluginConfig.SignedChat effective = switch (mode) {
            case AUTO -> this.listener.signedSyncPresent()
                    ? PluginConfig.SignedChat.FORCE
                    : PluginConfig.SignedChat.PASSTHROUGH;
            case FORCE -> PluginConfig.SignedChat.FORCE;
            case PASSTHROUGH -> PluginConfig.SignedChat.PASSTHROUGH;
        };

        if (effective == PluginConfig.SignedChat.FORCE && !this.listener.signedSyncPresent()) {
            source.sendMessage(Component.text(
                    "提示: 未检测到 SignedVelocity；1.19.1+ 玩家的取消会在尾部自动兜底放行，不会踢人，但格式由子服决定。",
                    NamedTextColor.YELLOW
            ));
        }

        this.listener.setSignedChat(effective);
        source.sendMessage(Component.text(
                "签名策略已切换为 " + effective.name().toLowerCase(Locale.ROOT) + "（仅本次运行有效，重启后回落到 config.yml）",
                NamedTextColor.GREEN
        ));
    }

    private void switchBackend(CommandSource source, String raw) {
        PluginConfig.BackendChat mode;
        try {
            mode = PluginConfig.BackendChat.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            source.sendMessage(Component.text("未知模式 " + raw + "，可选 vanilla / silent", NamedTextColor.RED));
            return;
        }

        this.listener.setBackendChat(mode);
        if (mode == PluginConfig.BackendChat.SILENT) {
            source.sendMessage(Component.text(
                    "已切换为 silent：代理端不再取消事件、直接广播。★ 请确认每个子服都装了 Fabric Chat Silencer，否则每个子服会出现两条。",
                    NamedTextColor.GREEN
            ));
        } else {
            source.sendMessage(Component.text(
                    "已切换为 vanilla：按 signed-chat 策略处理，子服原版/SignedVelocity 负责子服端输出。",
                    NamedTextColor.GREEN
            ));
        }
        source.sendMessage(Component.text("（仅本次运行有效；永久生效请改 config.yml 的 backend-chat）", NamedTextColor.DARK_GRAY));
    }

    private String describe(Player player) {
        if (this.listener.effectiveBackendChat() == PluginConfig.BackendChat.SILENT) {
            return "接管(子服静默: 事件 allowed 不踢人, 代理端广播 1 条, 无需 SignedVelocity)";
        }
        if (!this.config.cancelEvent()) {
            return "放行(cancel-event=false)";
        }
        if (!ChatListener.isSignedProtocol(player)) {
            return "接管(协议早于 1.19.1，无签名聊天，取消安全)";
        }

        PluginConfig.SignedChat mode = this.listener.effectiveSignedChat();
        if (mode == PluginConfig.SignedChat.PASSTHROUGH) {
            return "放行(1.19.1+ 签名聊天, 策略 passthrough：不广播、不踢人)";
        }
        if (mode == PluginConfig.SignedChat.AUTO && !this.listener.signedSyncPresent()) {
            return "放行(1.19.1+ 签名聊天且无 SignedVelocity：取消会被踢)";
        }

        String name = this.signedSync.get();
        return "接管(1.19.1+ 签名聊天, 由 " + (name == null ? "同步插件" : name) + " 通知子服丢弃)";
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            return List.of("mode", "backend");
        }
        if (args.length == 2 && "mode".equalsIgnoreCase(args[0])) {
            return List.of("auto", "passthrough", "force");
        }
        if (args.length == 2 && "backend".equalsIgnoreCase(args[0])) {
            return List.of("vanilla", "silent");
        }
        return List.of();
    }

    private static Component line(String key, String value) {
        return Component.text("  " + key + ": ", NamedTextColor.GRAY)
                .append(Component.text(value, NamedTextColor.WHITE));
    }
}
