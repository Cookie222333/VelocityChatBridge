package cn.velochat.bridge;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent.ChatResult;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class ChatListener {
    private static final long PENDING_TTL_NANOS = 3_000_000_000L;

    private final ProxyServer server;
    private final PluginConfig config;
    private final ChatFormat formatter;
    private final LuckPermsHook luckPerms;
    private final Logger logger;
    private final AtomicReference<String> signedSyncName;
    private volatile PluginConfig.SignedChat signedChat;
    private volatile PluginConfig.BackendChat effectiveBackendChat;

    private final AtomicBoolean tailReady = new AtomicBoolean(false);
    private final Map<UUID, Pending> pendingBroadcast = new ConcurrentHashMap<>();
    private final AtomicLong bridged = new AtomicLong();
    private final AtomicLong bypassed = new AtomicLong();
    private final AtomicLong rescued = new AtomicLong();
    private final Set<String> bypassWarned = ConcurrentHashMap.newKeySet();
    private volatile boolean firstBridgeLogged;
    private volatile Probe lastProbe;
    private final Map<UUID, Long> riskyDeny = new ConcurrentHashMap<>();
    private final AtomicLong flipped = new AtomicLong();
    private final AtomicInteger suspiciousKicks = new AtomicInteger();
    private volatile boolean autoFellBack;

    public ChatListener(
            ProxyServer server,
            PluginConfig config,
            ChatFormat formatter,
            LuckPermsHook luckPerms,
            PluginConfig.SignedChat signedChat,
            AtomicReference<String> signedSyncName,
            Logger logger
    ) {
        this.server = server;
        this.config = config;
        this.formatter = formatter;
        this.luckPerms = luckPerms;
        this.signedChat = signedChat == PluginConfig.SignedChat.AUTO
                ? PluginConfig.SignedChat.PASSTHROUGH
                : signedChat;
        this.effectiveBackendChat = config.backendChat();
        this.signedSyncName = signedSyncName;
        this.logger = logger;
    }

    public Probe lastProbe() {
        return this.lastProbe;
    }

    public void markTailReady() {
        this.tailReady.set(true);
    }

    public boolean tailReady() {
        return this.tailReady.get();
    }

    public void setTailReadyForTest(boolean ready) {
        this.tailReady.set(ready);
    }

    public void injectRiskyDenyForTest(UUID id) {
        this.riskyDeny.put(id, System.nanoTime());
    }

    public PluginConfig.SignedChat effectiveSignedChat() {
        return this.signedChat;
    }

    public void setSignedChat(PluginConfig.SignedChat mode) {
        this.signedChat = mode;
    }

    public PluginConfig.BackendChat effectiveBackendChat() {
        return this.effectiveBackendChat;
    }

    public void setBackendChat(PluginConfig.BackendChat mode) {
        this.effectiveBackendChat = mode;
    }

    public boolean signedSyncPresent() {
        return this.signedSyncName.get() != null;
    }

    public String signedSyncName() {
        return this.signedSyncName.get();
    }

    @Subscribe(priority = Short.MIN_VALUE + 1)
    public void onPlayerChat(PlayerChatEvent event) {
        if (!event.getResult().isAllowed()) {
            return;
        }

        Player player = event.getPlayer();
        String rawMessage = event.getMessage();
        if (rawMessage == null || rawMessage.isBlank()) {
            return;
        }

        if (this.effectiveBackendChat == PluginConfig.BackendChat.SILENT) {
            if (!this.config.cancelEvent()) {
                this.bypassed.incrementAndGet();
                this.probe(player, "cancel-event-false", "allowed(未接管)");
            } else {
                String serverName = this.resolveServerName(player);
                Component prefix = this.luckPerms.prefix(player);
                Component line = this.formatter.render(serverName, prefix, player.getUsername(), rawMessage);
                this.broadcast(line);
                this.bridged.incrementAndGet();
                this.probe(player, "backend-silent", "allowed(已由代理端广播, 子服静默)");
                if (!this.firstBridgeLogged) {
                    this.firstBridgeLogged = true;
                    this.logger.info(
                            "首条聊天已接管(子服静默模式) | 子服: {} | 前缀: {} | 事件保持 allowed(不踢人), 代理端广播 1 条",
                            serverName,
                            prefix == null ? "无" : "有"
                    );
                }
            }
            return;
        }

        if (!this.tailReady.get()) {
            this.bypassed.incrementAndGet();
            this.probe(player, "tail-not-ready", "allowed(未接管)");
            return;
        }

        String bypassReason = this.bypassReason(player);
        if (bypassReason != null) {
            this.bypassed.incrementAndGet();
            this.warnBypass(bypassReason, player);
            this.probe(player, bypassReason, "allowed(未接管)");
            return;
        }

        event.setResult(ChatResult.denied());
        String serverName = this.resolveServerName(player);
        Component prefix = this.luckPerms.prefix(player);
        Component line = this.formatter.render(serverName, prefix, player.getUsername(), rawMessage);
        UUID id = player.getUniqueId();
        boolean signed = this.mightCarrySignature(player);
        if (id != null) {
            long now = System.nanoTime();
            this.pendingBroadcast.put(id, new Pending(line, now, signed));
            if (signed) {
                this.riskyDeny.put(id, now);
            }
        }

        this.probe(player, "cancel", "denied(待尾部确认)");
        if (!this.firstBridgeLogged) {
            this.firstBridgeLogged = true;
            this.logger.info(
                    "首条聊天已接管 | 子服: {} | 前缀: {} | 等待尾部确认最终结果",
                    serverName,
                    prefix == null ? "无" : "有"
            );
        }
    }

    public void onPlayerChatTail(PlayerChatEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        if (id == null) {
            return;
        }

        Pending pending = this.pendingBroadcast.remove(id);
        if (pending == null || System.nanoTime() - pending.atNanos() > PENDING_TTL_NANOS) {
            return;
        }

        boolean allowed = event.getResult().isAllowed();
        if (allowed) {
            this.riskyDeny.remove(id);
            long count = this.flipped.incrementAndGet();
            this.broadcast(pending.line());
            this.bridged.incrementAndGet();
            this.probe(player, "tail-flipped", "allowed(已由同步插件接管并广播)");
            if (count <= 3L) {
                if (this.signedSyncPresent()) {
                    this.logger.info("取消已被 {} 接管：消息由子服丢弃，代理端广播 1 条。", this.signedSyncName());
                } else {
                    this.logger.warn("玩家 {} 的取消结果被其他插件改回 allowed，已按子服会收到消息处理。", player.getUsername());
                }
            }
        } else if (pending.mightBeSigned()) {
            event.setResult(ChatResult.allowed());
            this.riskyDeny.remove(id);
            long count = this.rescued.incrementAndGet();
            this.probe(player, "tail-rescue", "allowed(兜底放行, 避免踢人)");
            if (count <= 3L) {
                this.logger.warn(
                        "玩家 {} 的取消在尾部仍为 denied；消息带签名，已改回 allowed 避免被 Velocity 断开。格式将由子服决定（只有一条）。请核对 SignedVelocity 双端版本是否一致。",
                        player.getUsername()
                );
            }
        } else {
            this.broadcast(pending.line());
            this.bridged.incrementAndGet();
            this.probe(player, "tail-denied", "denied(已广播)");
        }
    }

    private void broadcast(Component line) {
        for (Player viewer : this.server.getAllPlayers()) {
            viewer.sendMessage(line);
        }
    }

    public long flippedCount() {
        return this.flipped.get();
    }

    public long rescuedCount() {
        return this.rescued.get();
    }

    public int suspiciousKickCount() {
        return this.suspiciousKicks.get();
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (id == null) {
            return;
        }

        this.pendingBroadcast.remove(id);
        Long deniedAt = this.riskyDeny.remove(id);
        if (deniedAt != null && System.nanoTime() - deniedAt <= PENDING_TTL_NANOS) {
            int count = this.suspiciousKicks.incrementAndGet();
            this.logger.warn(
                    "玩家 {} 在聊天被取消后 3 秒内断开（第 {} 次）。若控制台同时出现 \"A plugin tried to cancel a signed chat message\"，说明签名同步链路没有生效。",
                    event.getPlayer().getUsername(),
                    count
            );
            if (count >= 3 && !this.autoFellBack) {
                this.autoFellBack = true;
                this.signedChat = PluginConfig.SignedChat.PASSTHROUGH;
                this.logger.error(
                        "已连续 {} 次出现「取消即掉线」，自动降级签名策略为 passthrough：1.19.1+ 玩家的聊天改为放行给子服（格式不统一，但不会再踢人）。请确认 SignedVelocity 在代理端与子服端是同一版本，且子服端确实加载成功。",
                        count
                );
            }
        }
    }

    public boolean autoFellBack() {
        return this.autoFellBack;
    }

    private void probe(Player player, String branch, String result) {
        this.lastProbe = new Probe(
                player.getUsername(),
                String.valueOf(player.getProtocolVersion()),
                this.mightCarrySignature(player),
                branch,
                result,
                System.currentTimeMillis()
        );
    }

    private String bypassReason(Player player) {
        if (!this.config.cancelEvent()) {
            return "cancel-event-false";
        }
        if (!this.mightCarrySignature(player)) {
            return null;
        }
        return switch (this.signedChat) {
            case PASSTHROUGH -> "signed-chat";
            case AUTO -> this.signedSyncPresent() ? null : "signed-chat-no-sync";
            case FORCE -> null;
        };
    }

    static boolean isSignedProtocol(Player player) {
        try {
            ProtocolVersion version = player.getProtocolVersion();
            if (version == null || version == ProtocolVersion.UNKNOWN) {
                return true;
            }
            return version.compareTo(ProtocolVersion.MINECRAFT_1_19_1) >= 0;
        } catch (RuntimeException ex) {
            return true;
        }
    }

    private boolean mightCarrySignature(Player player) {
        return isSignedProtocol(player);
    }

    private void warnBypass(String reason, Player player) {
        String key = reason.startsWith("signed-chat") ? reason : player.getUsername();
        if (this.bypassWarned.add(key)) {
            switch (reason) {
                case "cancel-event-false" -> this.logger.warn(
                        "cancel-event=false：本插件不会取消也不广播，聊天由子服原版输出（格式不会统一）。若你看到同一句话出现两条，原因是该开关被关掉了，请把它改回 true。"
                );
                case "signed-chat-no-sync" -> this.logger.warn(
                        "玩家 {} 的客户端版本 >= 1.19.1，聊天带签名；取消它会被 Velocity 判为非法协议状态并踢人，且未检测到 SignedVelocity，已放行由子服广播（该玩家格式不统一，但不会踢人）。要统一格式：在代理端与子服端同时安装同一版本的 SignedVelocity。",
                        player.getUsername()
                );
                default -> this.logger.warn(
                        "玩家 {} 的聊天带签名（signed-chat=passthrough），已放行由子服广播，格式不统一。",
                        player.getUsername()
                );
            }
        }
    }

    private String resolveServerName(Player player) {
        Optional<ServerConnection> connection = player.getCurrentServer();
        return connection.isEmpty()
                ? this.config.unknownServer()
                : this.config.displayName(connection.get().getServerInfo().getName());
    }

    public long bridgedCount() {
        return this.bridged.get();
    }

    public long bypassedCount() {
        return this.bypassed.get();
    }

    private record Pending(Component line, long atNanos, boolean mightBeSigned) {
    }

    public record Probe(
            String player,
            String protocol,
            boolean mightBeSigned,
            String branch,
            String result,
            long epochMillis
    ) {
        private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

        public String summary() {
            String at = Instant.ofEpochMilli(this.epochMillis)
                    .atZone(ZoneId.systemDefault())
                    .toLocalTime()
                    .format(TIME);
            return this.player
                    + " | 协议 " + this.protocol
                    + " | 可能签名 " + (this.mightBeSigned ? "是" : "否")
                    + " | 分支 " + this.branch
                    + " | 结果 " + this.result
                    + " | " + at;
        }
    }
}
