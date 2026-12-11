package cn.velochat.bridge;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@Plugin(
        id = "velocity-chat-bridge",
        name = "VelocityChatBridge",
        version = "1.7.2",
        description = "统一子服聊天格式并在代理端跨服广播",
        authors = {"Cookie222333"},
        url = "https://github.com/Cookie222333/VelocityChatBridge",
        dependencies = {
                @Dependency(id = "luckperms", optional = true)
        }
)
public final class ChatBridgePlugin {
    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;
    private PluginConfig config;
    private LuckPermsHook luckPermsHook;

    @Inject
    public ChatBridgePlugin(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        this.config = PluginConfig.load(this.dataDirectory, this.logger);
        this.luckPermsHook = new LuckPermsHook(this.server, this.logger, this.config.prefixFormat());

        AtomicReference<String> signedSync = new AtomicReference<>(this.detectSignedSync());
        PluginConfig.SignedChat effective = this.resolveSignedChat(signedSync.get());
        ChatFormat formatter = new ChatFormat(this.config);
        ChatListener listener = new ChatListener(
                this.server,
                this.config,
                formatter,
                this.luckPermsHook,
                effective,
                signedSync,
                this.logger
        );

        this.server.getEventManager().register(this, listener);

        this.server.getScheduler().buildTask(this, () -> {
            this.server.getEventManager().register(this, PlayerChatEvent.class, Short.MIN_VALUE, listener::onPlayerChatTail);
            listener.markTailReady();
            this.logger.info("尾部确认器已就绪：聊天将先暂存、确认最终结果后再广播/兜底放行。");
        }).delay(1L, TimeUnit.SECONDS).schedule();

        this.server.getScheduler().buildTask(this, () -> {
            String before = signedSync.get();
            String after = this.detectSignedSync();
            if (after != null) {
                signedSync.set(after);
                if (before == null) {
                    if (this.config.signedChat() == PluginConfig.SignedChat.AUTO) {
                        PluginConfig.SignedChat reResolved = this.resolveSignedChat(after);
                        if (listener.effectiveSignedChat() != reResolved) {
                            listener.setSignedChat(reResolved);
                            this.logger.info(
                                    "复检时才发现 {}：签名策略已自动切换为 {}，现在开始接管聊天（尾部兜底保证不踢人、不重复）。",
                                    after,
                                    reResolved.name().toLowerCase(Locale.ROOT)
                            );
                        }
                    } else {
                        this.logger.info(
                                "复检时才发现 {}：配置签名策略为 {}，保持不变。",
                                after,
                                this.config.signedChat().name().toLowerCase(Locale.ROOT)
                        );
                    }
                }
            }
        }).delay(2L, TimeUnit.SECONDS).schedule();

        String version = ChatBridgePlugin.class.getAnnotation(Plugin.class).version();
        VcbCommand command = new VcbCommand(this.server, this.config, this.luckPermsHook, listener, version, signedSync);
        this.server.getCommandManager().register(
                this.server.getCommandManager().metaBuilder("vcb").aliases("vcbstatus").build(),
                command
        );

        this.logger.info(
                "VelocityChatBridge v{} 已加载 | 子服聊天: {} | 取消事件: {} | 签名策略: {} (配置 {} / 签名同步插件: {}) | 前缀格式: {} | LuckPerms: {}",
                version,
                this.config.backendChat().name().toLowerCase(Locale.ROOT),
                this.config.cancelEvent(),
                effective,
                this.config.signedChat(),
                signedSync.get() == null ? "未检测到" : signedSync.get(),
                this.config.prefixFormat(),
                this.luckPermsHook.isAvailable() ? "已接入" : "启动时未检测到（发言时会自动重试）"
        );
        this.logger.info("提示: 用 /vcb 查看运行时判定；重复消息排查见 README 第 2.3 节。");

        if (this.config.backendChat() == PluginConfig.BackendChat.SILENT) {
            this.logger.info(
                    "子服静默模式已启用：事件保持 allowed（不踢人）、代理端统一广播 1 条；请确认每个子服都装了 Fabric Chat Silencer，且 config.yml 里 enabled=true。此模式下无需 SignedVelocity，旧版请从 plugins/ 与 mods/ 移除。"
            );
        } else if (!this.config.cancelEvent()) {
            this.logger.warn(
                    "cancel-event=false：聊天不会被接管，格式不会统一（子服原版输出）。若你的现象是同一句话出现两条，请把它改回 true 后重启代理。"
            );
        } else {
            if (signedSync.get() == null) {
                this.logger.warn(
                        "未检测到 SignedVelocity：1.19.1+ 客户端的聊天带签名，代理端取消会被 Velocity 判为非法协议状态并踢人（A plugin tried to cancel a signed chat message）。本插件因此对这些玩家走放行分支：不会踢人，但他们的消息由子服原版广播、格式不统一。要统一格式，请在代理端与子服端安装同一版本的 SignedVelocity。"
                );
            } else {
                this.logger.info(
                        "已检测到 {}：1.19.1+ 的取消由它同步给子服执行（事件结果被改回 allowed 是正常现象，不会踢人）。若玩家仍看到两条，说明子服端没有生效 —— 请核对子服 mods/ 里的 SignedVelocity 是否为同一版本，并在子服启动日志里确认它已加载。",
                        signedSync.get()
                );
            }

            if (effective == PluginConfig.SignedChat.FORCE) {
                if (signedSync.get() == null) {
                    this.logger.warn(
                            "signed-chat=force 且未检测到 SignedVelocity：正版/离线模式客户端的聊天都被强制取消，玩家会被立即断开。仅用于排障，请尽快改回 auto。"
                    );
                }
            } else if (effective == PluginConfig.SignedChat.PASSTHROUGH) {
                this.logger.info("签名策略 passthrough：1.19.1+ 玩家的聊天放行给子服原版广播（不广播、不踢人、格式不统一）。");
            }
        }
    }

    private String detectSignedSync() {
        for (PluginContainer container : this.server.getPluginManager().getPlugins()) {
            String id = container.getDescription().getId();
            String name = container.getDescription().getName().orElse("");
            String haystack = (id + " " + name).toLowerCase(Locale.ROOT);
            if (haystack.contains("signedvelocity") || haystack.contains("unsignedvelocity")) {
                return name.isBlank() ? id : name;
            }
        }
        return null;
    }

    private PluginConfig.SignedChat resolveSignedChat(String signedSync) {
        return switch (this.config.signedChat()) {
            case FORCE -> PluginConfig.SignedChat.FORCE;
            case PASSTHROUGH -> PluginConfig.SignedChat.PASSTHROUGH;
            case AUTO -> signedSync == null ? PluginConfig.SignedChat.PASSTHROUGH : PluginConfig.SignedChat.FORCE;
        };
    }
}
