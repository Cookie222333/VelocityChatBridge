# VelocityChatBridge

Velocity 代理端跨服聊天插件：统一所有子服的聊天格式（支持 MiniMessage 模板、子服显示名映射、LuckPerms 前缀）并在全服广播。

推荐与配套子服静默插件组合使用（彻底解决 Minecraft 1.19.1+ / 26.1–26.4 签名聊天被取消踢人问题）：
- **Fabric 子服**：[fabric-chat-silencer](https://github.com/Cookie222333/fabric-chat-silencer)（MC 26.1–26.4）
- **Paper / Purpur / Folia 子服**：[PaperChatSilencer](https://github.com/Cookie222333/PaperChatSilencer)（MC 1.21.x / 26.1–26.4）

## 1. 兼容版本

单个 JAR（Java 21 字节码，Adventure 4 & 5 双 ABI 兼容）同时支持：

- **Minecraft 客户端 / 子服**：`26.1`、`26.1.1`、`26.1.2`、`26.2`、`26.3`、`26.4`（以及更早版本，取决于 Velocity 本体支持范围）
- **Velocity 代理端**：`3.5.x`（Java 21/25）及 `4.0.x – 4.3.x`（Java 25，含 4.3.2+ 对 MC 26.4 的支持）
- **可选依赖**：`LuckPerms`（Velocity 版，用于读取玩家前缀）

> 提示：若子服包含 Minecraft 26.4，请将 Velocity 代理端升级至支持 26.4 的版本（如 Velocity 4.3.2+）。

## 2. 安装与推荐部署方式

### 2.1 推荐方案：子服静默模式（无需 SignedVelocity）

1. 将 `VelocityChatBridge-1.7.2.jar` 放入 Velocity 代理端 `plugins/` 目录。
2. 在每个 Fabric 子服（26.1–26.4）的 `mods/` 目录安装 [fabric-chat-silencer](https://github.com/Cookie222333/fabric-chat-silencer) 及对应版本的 Fabric API。
3. 启动代理端生成 `plugins/velocity-chat-bridge/config.yml`，将 `backend-chat` 修改为 `"silent"`：
   ```yaml
   backend-chat: "silent"
   ```
4. 重启代理端，或游戏内直接执行 `/vcb backend silent` 热切换。

此模式下 Velocity 不取消 `PlayerChatEvent`（绝不会触发签名聊天踢人），子服静默吞掉本地广播，代理端统一广播 1 条格式化消息。

### 2.2 常用命令

需要权限 `velocitychatbridge.admin`（或代理端控制台执行）：

- `/vcb`（别名 `/vcbstatus`）：查看当前模式、签名策略、LuckPerms 状态、统计计数与最近一条聊天的判定详情
- `/vcb backend <vanilla|silent>`：热切换子服聊天模式
- `/vcb mode <auto|passthrough|force>`：热切换签名聊天处理策略（仅 `vanilla` 模式生效）

### 2.3 重复消息 / 无消息排查

- **同一句话出现两条**：
  - 检查 `config.yml` 中 `cancel-event` 是否为 `true`；
  - 若使用 `backend-chat: "silent"`，请确认每个子服都已安装并启用 `fabric-chat-silencer`；
  - 若使用 `backend-chat: "vanilla"` + SignedVelocity，请确认代理端与子服端的 SignedVelocity 版本完全一致且子服已加载成功。
- **发言后看不到任何聊天**：
  - 子服安装了 `fabric-chat-silencer`，但代理端 `config.yml` 仍是 `backend-chat: "vanilla"` 且没有 SignedVelocity 时，消息会被子服吞掉且代理端放行不广播；请改为 `backend-chat: "silent"`。
- **使用 `/vcb` 诊断**：输入 `/vcb` 查看 `最近一条` 的协议、签名判定、分支与结果即可定位原因。

## 3. 本地构建

```bash
# 默认构建（Java 21 字节码，兼容 Velocity 3.5.x 与 4.0-4.3.x）
./gradlew build

# 针对 Velocity 4.3.1 / 4.3.2-SNAPSHOT (MC 26.4, Adventure 5, Java 25) 验证编译
./gradlew build --no-configuration-cache -Pvelocity_api_version=4.3.2-SNAPSHOT -Pjava_release=25
```

构建产物位于 `build/libs/`。

## License

[MIT](LICENSE)
