# Discord-MC-Chat v3 中文技术手册

Discord-MC-Chat（DMCC，旧称 MC-Discord-Chat、MCDiscordChat / MCDC）在 Minecraft Java 专用服务器和 Discord 之间转发消息。既可以把一个游戏服接到一个 Discord 聊天频道，也可以用独立中心连接多个游戏服，共用机器人、账号绑定和管理命令。

本文对应 **`v3` 分支、Minecraft Java 26.4.1、Java 25**。它描述当前代码和默认模板，不是旧版安装教程。运行版本以实际 JAR 内的 `dmcc_version.txt` 为准；同一个 beta 版本字符串的不同构建也可能使用不同的配置和网络协议。

> [!IMPORTANT]
> **本服普通玩家聊天的显示方式已经改变。** DMCC 不再取消原版广播，再把中心拼好的整行发回本服。**玩家姓名、姓名的 Discord 角色色、来源服名称前缀、时间戳及等级等外层装饰**现在交给 Minecraft 或原有聊天模组。原来由 DMCC 添加的姓名颜色或服名前缀可能消失，这不是漏装资源包。DMCC 的本服解析只增强可确认的正文；跨服模板、Discord Webhook、正文中的提及颜色和独立命令回显是不同功能。

> [!WARNING]
> 本版对配置和聊天协议做了破坏性更改。中心与子服使用同一构建，按本文列出的版本使用新模板。不要仅修改 `version` 数字，不要把控制台频道与公共聊天频道设为同一频道。**普通聊天审核不等于命令记录、日志镜像、进退服消息也受相同保护。** 上线前请阅读第 3、5、9、12 节。

## 目录

1. [选择运行模式](#01-modes)
2. [安装、首次启动和最小配置](#02-install)
3. [配置结构与默认值](#03-config)
4. [频道绑定、方向与事件路由](#04-routing)
5. [普通玩家聊天：从输入到公开提交](#05-public)
6. [正文解析、模板与第三方兼容](#06-format)
7. [账号绑定、提及、角色色与昵称](#07-link)
8. [权限模型与全部命令](#08-commands)
9. [命令输出、独立回显与控制台](#09-console)
10. [自定义文案、占位符与翻译](#10-language)
11. [状态看板、MSPT 与更新检查](#11-monitor)
12. [网络协议、断线、重载与数据边界](#12-wire)
13. [部署示例与故障排查](#13-operations)
14. [源码地图、构建、测试与验收](#14-engineering)

<a id="01-modes"></a>
## 1. 选择运行模式

### 1.1 先区分三种“客户端”

| 名称 | 实际运行位置 | 负责什么 |
|---|---|---|
| Minecraft 玩家客户端 | 玩家的电脑 | 输入聊天，显示服务器发送的玩家或系统消息。玩家无需安装 DMCC。 |
| DMCC Client（来源服、子服） | Minecraft 专用服务器 JVM | 通过原版类与 Mixin 观察游戏事件、增强本服正文、确认普通广播、执行本服命令，向中心并从中心收发数据。 |
| DMCC Server（中心） | 单服同一 JVM，或独立 Java 进程 | 维护 JDA、Discord 频道和 Webhook、绑定关系、远程命令及跨服路由。 |

“来源服”指产生某一条消息的整台 Minecraft 服务器，不是发言者本人。“回显到来源服”通常会让来源服所有玩家看到；“来源服提及提醒”只应发给这次消息中可确认的接收者。

### 1.2 三种模式

| 特性 | `single_server` | `multi_server_client` | `standalone` |
|---|---|---|---|
| 放在哪里 | 单个游戏服的 `mods/` | 每个游戏服的 `mods/` | 独立目录，在终端中启动 JAR |
| DMCC 角色 | 同时运行中心和名为 `Internal` 的客户端 | 只运行客户端 | 只运行中心 |
| Discord Bot Token | 需要 | 不需要 | 需要 |
| 连接目标 | 进程内双方通过回环 TCP 通信 | 指向独立中心 | 监听子服连接 |
| 管理普通聊天解析设置 | 是 | 接收中心快照 | 是，对连接的子服统一下发 |
| 游戏内 `/dmcc` | 有 | 有 | 没有游戏世界 |
| 注册 Discord 命令 | 是 | 否，可接收中心委托 | 是 |
| 转发到其他 Minecraft 服 | 否 | 按中心决策接收 | 决定哪些事件发给其他服 |

单服即使只运行一个 JVM，也不是在 Mixin 内直接调用 Discord。中心先绑定 `127.0.0.1` 的临时端口，生成本次进程内部使用的共享值，随后 `Internal` 建连。**本服正常发言不等待这次通信的返回。**

```text
单服
  玩家 ⇄ Minecraft 专用服 / DMCC Client ⇄ 本地 DMCC Server ⇄ Discord

多服
  SMP / DMCC Client ─┐
  CMP / DMCC Client ─┼─ TCP ─ 独立 DMCC Server ⇄ Discord
  其他 DMCC Client ──┘           └─ 根据事件类型排除来源后转发
```

只有一台服时优先选 `single_server`。要共用账号数据、Discord 机器人或跨服转发时选一个 `standalone` 配合若干 `multi_server_client`。不要同时让多个中心以同一机器人身份管理相同的游戏服和频道。

<a id="02-install"></a>
## 2. 安装、首次启动和最小配置

### 2.1 运行要求

- 当前两个加载器的游戏版本声明都是 **26.4.1**。Fabric Loader 最低 `0.20.1`，NeoForge 最低 `26.4.1.7-beta`。使用 Java 25；编译目标同为 25。
- 下载或构建完整合包 `Discord-MC-Chat-<版本>.jar`。同一个合包包含 Fabric、NeoForge 两个入口和独立中心主类。不要把 `core` 或 `common` 的中间产物单独当成模组。
- 不要求玩家安装客户端模组。DMCC 的聊天逻辑不注册 Fabric API 或 NeoForge 聊天事件。其他聊天、权限模组有自己的依赖，按那些模组的要求安装；这些依赖不是 DMCC 的可选聊天后端。
- 所有相对路径以当前进程工作目录为基准。游戏服和独立中心应各用各的目录。多服的账号数据库、Discord 凭据和自定义消息模板位于中心，不要复制到所有游戏服。

### 2.2 Discord 侧准备

1. 为部署准备独立的 Bot，加入需要桥接的 Discord 服务器并允许应用命令。把 Bot Token 只写在中心的 `discord.bot.token`，不要填应用 ID、客户端密钥或 Webhook 地址。
2. 代码请求 `MESSAGE_CONTENT`、`GUILD_MEMBERS` 和 `GUILD_MESSAGE_REACTIONS`。在应用的 Bot 设置中为所需的特权 Intent 授权，特别是消息内容与服务器成员。无法建立会话时先查 JDA 启动日志。
3. 为聊天频道授予查看、读取历史和发送消息的必要权限。使用伪用户或多服 Webhook 时需要管理 Webhook；日志附件需要发送文件；看板修改需要管理相应频道；昵称同步另需管理昵称且受角色层级限制。只给实际功能所需的权限。
4. 建议先建一个只供测试的聊天频道，并用**带引号的频道 ID**配置。另建管理员可见的控制台频道；不需要控制台桥接时直接关闭整个功能。机器人能读取的内容、能发送的内容、用户能调用的命令是三套权限。
5. 检查 `discord.allow_mentions`。默认列表只有 `users`；不要在未经评估的公共服上放开 `roles` 或 `everyone`。这个列表不会限制 Minecraft 本地的声音和标题。

### 2.3 单服：从空目录开始

1. 把合包放入专用服 `mods/`，按正常方式启动游戏服。DMCC 在 `config/discord_mc_chat/` 下生成模式文件；默认 `single_server`。首次生成主配置后会提示编辑，此时还没有正常桥接。
2. 编辑 `config.yml`。填写 Bot Token 和 `broadcasts.minecraft_to_discord.player.chat`。把不用的事件频道设为 `""`，关闭没配置的看板、自动更新通知、MSPT 告警或控制台功能。不要保留示例频道名并期待它被当成禁用值。
3. 明确决定是否强制绑定。模板中默认启用并选择 `freeze`，只想试聊天时建议先关。检查两项独立回显、Discord 斜杠命令播报、玩家命令频道，避免把管理员文本发到公共频道。
4. 在 Minecraft 控制台执行 `dmcc reload`，或由有权限的玩家执行 `/dmcc reload`。缺少所选语言模板时中心会创建该文件。检查 Bot 就绪、命令注册和 `Internal` 认证成功三项日志。
5. 用无提及的普通玩家发言验证两个方向，每次只发一条。不要用 `/say` 代替普通发言测试。核对本服只有一行、Discord 只有一条；关闭一个目标时再核对其他路径没有被误关。

以下为**按路径编辑的局部示例**。所有示例都不是完整配置；应在对应模式自动生成的模板中修改，不能拿代码块覆盖整份文件。

```yaml
language: "zh_cn"
discord:
  bot:
    token: "<仅在本机填写>"
  allow_mentions: ["users"]
broadcasts:
  discord_to_minecraft:
    chat: true
    command: false
  minecraft_to_discord:
    player:
      chat: "123456789012345678"
      command: ""
  echo_player_command_to_source: false
  echo_player_change_game_mode_to_source: false
console_forwarding:
  enable: false
  execute_messages_from_channel: false
account_linking:
  require_linking:
    enable: false
```

### 2.4 多服：先中心，后子服

在一个新的独立目录中放置合包。用有交互控制台的终端启动，而不是双击 JAR：

```shell
java -jar Discord-MC-Chat-3.0.0-beta.3.jar
```

需要关闭终端 ANSI 颜色时，在 JAR 名之后加 `--disable-ascii`。实际文件名按构建调整。独立模式没有游戏环境，自动选择 `standalone`，不读取 `mode.yml`。首次生成配置后进程可能因尚未配置而退出；编辑好后再次执行命令。

**中心的配置要点：**

```yaml
multi_server:
  connection:
    host: "127.0.0.1"
    port: 5000
    shared_secret: "<中心生成或配置的共享值>"
  servers:
    - name: "SMP"
      minecraft_version: "26.4.1"
      avatar_url: ""
      color: "yellow"
    - name: "CMP"
      minecraft_version: "26.4.1"
      avatar_url: ""
      color: "green"
broadcasts:
  minecraft_to_minecraft:
    player:
      chat: true
      command: false
```

- 中心首次生成配置时会替换共享值占位符。示例中的尖括号不是有效凭据。新建或更换共享值后，所有指向它的子服都要同步配置。
- `servers` 是连接白名单，不是发现服务。`name` 唯一且与子端完全一致，`minecraft_version` 与实际游戏版本字符串精确比较。`"26.4"` 不能代替 `"26.4.1"`。`avatar_url` 是子服身份的头像；`color` 是远服前缀颜色。
- 同机可用回环地址；异机应绑定受保护的私网接口，子服填写可达的中心地址。当前 TCP 不是 TLS，不能把认证成功当成传输加密。
- 单独核对所有 `broadcasts.minecraft_to_minecraft.*`。在模板中多个事件默认开启，尤其是 `player.command`，Discord 频道留空并不会同时关掉跨服。

**每一台子服：** 在游戏服工作目录选择以下模式，然后使用该模式的主配置。不要把中心模板直接发给子服。

```yaml
# mode.yml
version: 1
mode: multi_server_client
```

```yaml
# 子服 config.yml 的连接部分
multi_server:
  server_name: "SMP"
  connection:
    host: "127.0.0.1"
    port: 5000
    shared_secret: "<与中心一致>"
```

切换模式前先备份并移出旧模式的主配置，再让新模式生成对应模板。每台子服有自己的 `command_permission_levels`。中心准备好后再启动或重载子端。用 `/info` 检查在线子服，依次发 SMP → Discord、SMP → CMP、Discord → 两服三组普通消息。来源服不应再收到跨服整行副本。

<a id="03-config"></a>
## 3. 配置结构与默认值

### 3.1 文件与版本

| 相对进程工作目录的路径 | 适用模式 | 当前配置版本 | 内容 |
|---|---|---:|---|
| `config/discord_mc_chat/mode.yml` | 游戏服 | 1 | 在两种游戏模式间选择，初始为单服 |
| `config/discord_mc_chat/config.yml` | `single_server` | 2 | 一体化配置，含 Discord 和本服设置 |
| 同上 | `standalone` | 2 | 中心连接、子服、跨服、Discord 和解析配置 |
| 同上 | `multi_server_client` | 1 | 子服身份、连接、子服命令权限 |
| `config/discord_mc_chat/custom_messages/en_us.yml` | 中心 | 2 | 英文消息模板 |
| `config/discord_mc_chat/custom_messages/zh_cn.yml` | 中心 | 2 | 简体中文消息模板 |
| `config/discord_mc_chat/account_linking/links.json` | 中心 | — | 持久化绑定数据，不属于可随意重新生成的配置 |
| `config/discord_mc_chat/cache/lang/` | 游戏服 | — | 游戏语言资源缓存 |
| `config/discord_mc_chat/cache/log/` | 独立中心 | — | 终端收到的远端文件缓存 |

仓库模板在 `core/src/main/resources/config/`。三个 `config_<mode>.yml` 是构建资源，实际工作目录的主文件都叫 `config.yml`。内置程序提示位于 `core/src/main/resources/lang/`，和服主可编辑的 `custom_messages` 不是同一套文件。

`ModeManager` 确定模式，`ConfigManager` 选择主模板，`I18nManager` 加载语言和当前语言的消息模板。子端只需要内部翻译，不加载完整自定义文案。系统 Locale 能匹配内置文件时用对应代码，否则默认 `en_us`。可在中心指定 `language: "zh_cn"` 或 `"en_us"`。

`YamlUtils` 校验整数版本、缺键、多键、节点类型、必要占位符是否已填写。对于模板中的非空数组，逐项参照第一个示例元素检查结构。使用 `[]` 表达空列表；不要把 `false` 写成字符串，也不要让纯数字频道 ID 变成数字。主配置的 `mode` 必须和实际模式相符。当前不自动迁移、合并或覆盖旧配置。部署时备份旧文件，使用新模板重新配置，保留独立的账号数据；不要只改版本号。

### 3.2 按问题找到开关

| 要做什么 | 位置 | 作用边界 |
|---|---|---|
| 关闭普通聊天频道 | `broadcasts.minecraft_to_discord.player.chat: ""` | 同时失去反向普通聊天及依赖该频道的互动入口，不影响跨服开关 |
| 关闭 Discord → MC 普通新消息 | `broadcasts.discord_to_minecraft.chat: false` | 不代替 `reaction`、`edit`、`delete`、`command` 各自开关 |
| 关闭普通跨服聊天 | `broadcasts.minecraft_to_minecraft.player.chat: false` | 仅独立中心；不影响 Discord 与来源服原生聊天 |
| 不增强本服正文 | `message_parsing.minecraft_local` 六项都设为 `false` | 不取消原版、不关闭正常桥接、也不代替通知开关 |
| 关闭中心对 MC 正文的某种转换 | `message_parsing.minecraft_relay.<能力>` | 作用于跨服和使用该解析器的中心输出，不影响本服正文 |
| 关闭本服玩家聊天附加提醒 | `account_linking.mention_notifications.source_player_chat: false` | 不影响本地提及颜色、远服和 Discord 入站通知 |
| 关闭全部 DMCC 提及通知 | `account_linking.mention_notifications.enable: false` | 不关闭 Discord 自身的原生提醒 |
| 关闭玩家命令回显 | `broadcasts.echo_player_command_to_source: false` | 不替代命令频道、跨服命令记录及日志镜像开关 |
| 关闭游戏模式变化回显 | `broadcasts.echo_player_change_game_mode_to_source: false` | 仅停本服额外提示 |
| 允许已确认的个人忽略筛选 | `broadcasts.standard_chat_filters_are_preferences: true` | 仅在理解第 5 节前提后使用；默认 `false` |

`message_parsing.overwrite_minecraft_source_messages`、`message_parsing.minecraft_to_minecraft` 和自定义消息根节点 `overwrite` 已移除。注意：**`broadcasts.minecraft_to_minecraft` 仍存在**，前者描述解析能力，后者描述是否传给其他子服。

<a id="04-routing"></a>
## 4. 频道绑定、方向与事件路由

### 4.1 普通聊天只绑定一个明确的 Discord 频道

中心启动时解析 `broadcasts.minecraft_to_discord.player.chat`。全数字字符串只按频道 ID 查找，不回退到数字名称。其他值按名称忽略大小写匹配，且必须唯一；多个同名结果即使只有一个可发言也不猜。空值、未找到、名称歧义会停用该普通聊天绑定。生产环境优先用 ID。

中心在这次 JDA 会话内固定解析后的频道 ID。频道能读取但机器人不能发言时，仍有可能接收反向普通消息、编辑、删除和表态，但不会用它作为 MC → Discord 的发送目标，也不会向子服提供该频道的显示词典。改变配置、修复初始化时的不可写状态、删除后新建同名频道，都应重载中心重新绑定。普通玩家消息和其他事件频道的选择逻辑不要混用。

### 4.2 Minecraft → Discord 与跨服事件表

以下是 `broadcasts.minecraft_to_discord` 之下的路径，值为频道 ID、名称或空字符串。独立中心还在 `broadcasts.minecraft_to_minecraft` 下提供对应的布尔路由。两套目标独立；跨服排除来源服。

| 相对键 | 事件 | 注意事项 |
|---|---|---|
| `server.started` / `server.stopped` | 游戏服启动、停止 | 非独立中心进程状态本身 |
| `player.join` / `player.quit` | 实际加入、移除玩家 | 不解释隐身模组模拟的系统提示 |
| `player.chat` | 标准公开玩家发言 | 需经过第 5 节的确认 |
| `player.command` | 玩家输入的命令记录 | 先于命令输出；需单独过滤 |
| `player.die` | 玩家死亡 | 使用游戏翻译文本 |
| `player.advancement` | 进度、挑战、目标 | 模板另区分 `task`、`challenge`、`goal` |
| `player.change_game_mode` | 游戏模式变化 | 本服独立回显另有开关 |
| `source.say` | `/say` 广播输出 | 不是普通玩家聊天 |
| `source.me` | `/me` 动作消息 | 使用动作模板 |
| `source.msg` | 明确面向 `@a` 的 `/msg`、`/tell`、`/w` | 不把私聊或恰好选中全员的其他选择器升级为广播 |
| `source.tell_raw` | `/tellraw @a` | 不通用的逐玩家组件不向外推断 |

示例：SMP、CMP 同时连接中心，SMP 有 Alice 和 Bob，CMP 有 Carol。Alice 发布获准消息，`player.chat` 两个目标都开启时，SMP 仍由本地聊天流程显示，Discord 收到一条，CMP 收到一条中心生成的跨服消息。Bob 的提及标题或声音属于通知，不是来源服又收到了一条聊天。若关闭跨服，Carol 不收到该消息，SMP 仍可正常聊天。

### 4.3 Discord → Minecraft

`broadcasts.discord_to_minecraft` 下的五个开关分别控制 `chat`、`reaction`、`edit`、`delete`、`command`，默认均为 `true`。新消息先过滤机器人自身、系统消息与 Webhook，先处理控制台专用入口，再考虑普通聊天频道；不要假设所有第三方 Bot 消息都被过滤。

- 普通消息使用 `xxxxx_to_minecraft.user_message`；回复先显示引用行，再显示本条。Discord 转发快照按引用渲染，另显示转发者提示。
- 表态事件处理新增的 reaction，能够获取原消息时附加引用。编辑会尝试展示旧内容、编辑提示和新内容；删除依赖缓存还原上下文。最新消息缓存上限 200 项，缓存失效、重启或缺少历史记录时不保证还原原文。
- 普通聊天、编辑、删除和表态受绑定 ID 与当前 JDA 实例约束。`command` 是斜杠命令的独立广播，不等于普通聊天；可能含参数，不能用关闭 `chat` 来代替关闭它。
- 反向消息由中心转给连接的游戏服，作为已渲染的系统内容投递；不会重新进入玩家的 `FutureChain` 形成桥接循环。当前没有把 Discord 频道逐个映射到第三方的局部、队伍或管理员频道。

### 4.4 Bot、Webhook 和头像

`discord.webhook.enable_fake_user_style` 默认开启。开启时使用玩家式 Webhook 用户名与正文；关闭后单服通常由 Bot 直接发送，独立中心仍可用子服身份的 Webhook。中心按频道复用或创建名为 `DMCC Webhook` 的 Webhook。模板和权限决定最终显示；机器人发言权限不代替管理 Webhook 权限。

- `discord.webhook.avatar_url` 的玩家占位符：`{player_name}`、`{player_uuid}`、`{player_textures}`。纹理信息来自服务器掌握的 GameProfile；没有纹理时后者回退到玩家名，不保证头像服务能识别离线 UUID 或跨平台身份。
- `account_linking.discord_user_avatar_for_webhooks` 默认关闭。打开时优先尝试绑定 Discord 用户的头像；缺失时再按模板处理。`multi_server.servers[].avatar_url` 用于子服身份，不等于玩家的皮肤源。
- `discord.allow_mentions` 控制 Discord 发送端允许的 `users`、`roles`、`everyone`，最后一项同时包含 `@here`。保留链接文字不等于禁止 Discord 对原始内容进行原生识别。对外部用户提供的文本，默认只放行用户提及，不要随意开放群体提醒。

<a id="05-public"></a>
## 5. 普通玩家聊天：从输入到公开提交

### 5.1 本服显示和公开提交是两个决定

对玩家直接输入的非命令聊天，DMCC 不在私有广播方法开头发送事件，也不通过 `cancel()` 截断原版。以下是正常路径的概念图，箭头代表观察顺序，不表示每个模组必须执行每个回调。

```text
玩家输入 → 原版验证、初次装饰、异步文本过滤
  → FutureChain 真正执行过滤结果回调时创建 ChatAttempt
    → 确认发言身份、初始掩码，观察可能的再次装饰
    → 原版私有广播，绑定普通 CHAT
      → PlayerList 的 ServerPlayer 重载（可被审核拒绝或频道分流）
        → 内部 Predicate 重载（与命令共用，不能仅靠此处识别来源）
          → 用于显示的正文副本 → 原有接收者遍历和投递
          → 观察实际关联的玩家包进入原版连接发送
        → 内部广播正常结束
      → 原有限频调用正常经过
  → 外部回调正常返回，复核身份、正文、范围与当前路由
    → 至多一个 PublicPlayerChat，或者仅需要时发 MentionLookup
```

`ScopedValue` 绑定在实际回调执行期，不跨越异步等待保存线程状态。异常、关闭的回调、外部提前返回、非普通玩家来源、重入导致证据冲突，不通过公开提交条件。禁言发生在解码前或广播入口都不需要由 DMCC 读取处罚数据库。

`BroadcastEvidence` 依次记录过滤、进入、转入内部重载、循环、完成和消费。实际比较发送者、消息链、签名（可空）、原始消息体、广播类型与过滤状态。它不按昵称、日志前缀、重复文本、时间窗或 System Message 猜测聊天。独立连续两次相同发言有两个事件 ID。

### 5.2 哪些消息不能外发

| 条件 | 处理方式 |
|---|---|
| 第三方在进入正常玩家广播前拒绝 | 没有完整证据，普通公开路径不提交 |
| 选中第三方频道，由它自行发给部分或全部人再取消标准广播 | 不把它的日志、包或收件人数当作公共授权 |
| 部分或完全过滤 | 不从签名原文恢复，也不把作用于原文的掩码套到展开后的时间和别名上 |
| 发送者自己的副本没有掩码，但初始消息有掩码 | 初始过滤仍生效 |
| 逐人输出中有明显脱敏、隐藏、身份不匹配或应发送却被跳过 | 不从其他人的副本拼出一条公共消息 |
| 只剩系统消息、无法关联到正常玩家投递、零个可确认的玩家包 | 不扫描系统消息，不补发；可能导致保守漏转 |
| 显示增强遇到无法编辑的节点，但原有公开正文和投递仍然可确认 | 保留本地原样；显示失败本身不否决转发 |
| 合法公开发言，中心断开且此前有同目标路由 | 本服照常；允许的公开事件按第 12 节处理 |

这里的“投递”是服务器已调用对应连接发送方法，不是玩家网络回执、客户端显示证明或 Discord 送达确认。聊天可信状态、是否有签名、一个 `void` 方法返回或某个事件回调达到末端，都不足以单独证明公开。

### 5.3 个人接收偏好：何时可以声明

`broadcasts.standard_chat_filters_are_preferences` 是**服务器对标准公开循环的行为声明**，默认 `false`，不是忽略审核的开关。独立模式下它适用于所有连接的子服。

| 场景 | `false` | `true`，且部署符合声明 |
|---|---|---|
| 标准广播遍历所有在线玩家，Bob 在原版设置中关闭普通聊天 | 仍按原版可见性处理，不补响给 Bob | 相同 |
| 玩家列表在遍历前移除了忽略 Alice 的 Bob，其他接收者正常 | 无法确定缩减原因，保守不外发 | 允许 Alice 的公开消息继续桥接，但不补发给 Bob |
| 审核明确拒绝、掩码非空、自定义频道分流、正常遍历中应发未发 | 不外发 | 仍不外发 |
| 另一模组直接在标准循环中按管理员权限、阵营、距离、世界删人 | 不要开启此声明 | **不满足使用前提，有扩大受众风险** |

如果某个服把频道权限筛选和个人偏好放在同一个原版列表修改点，仅观察原版数据可能无法区分。即使在线玩家恰好都是管理员，收件人名单也可能与真正的全服消息相同。先确认自定义频道是否在标准广播之外分流；不能确认时保持默认。对极其敏感的环境，在完成实际审核和范围验证前应停用对应公共路由。DMCC 不读取特定模组的内部频道或权限状态。

### 5.4 来源服边界

原版消息的 `signedBody`、签名链和过滤结果属于本服。获准外发的是进入标准广播且通过复核的 `decoratedContent()` 文字快照；不是签名原文、不是整个模板、也不是 DMCC 的本地增强结果。第三方在较早阶段已经展开的别名可能进入桥接文本。普通聊天事件不携带原始消息对象供后续监听器重新解释。跨网络传输的是可移植数据，不传 Minecraft 或 JDA 对象。

<a id="06-format"></a>
## 6. 正文解析、模板与第三方兼容

### 6.1 四个解析方向

| `message_parsing` 子节点 | 解析输入 | 输出 | 配置位置 |
|---|---|---|---|
| `minecraft_local` | 本服已有正文组件 | 用于本服显示的组件副本 | 中心设置，子端使用只读快照 |
| `minecraft_relay` | 中心接收的公开语义文本或相关系统文案 | 跨服及中心生成的 MC 分段 | 中心 |
| `minecraft_to_discord` | 同一条获准的语义文本 | Discord 用户、角色、Emoji 等语法 | 中心 |
| `discord_to_minecraft` | Discord 消息、快照、附件和事件 | MC 分段、引用、通知 | 中心 |

`minecraft_local` 和 `minecraft_relay` 共享语法实现，六项默认均为 `true`，但各自独立读取。`minecraft_relay` 不是路由开关；更新提示等中心生成的 MC 内容在单服也会用到它。

| 子键 | 本服 / 中心 MC 输出 | MC → Discord | Discord → MC |
|---|---|---|---|
| `markdown` | 粗体、斜体、下划线、删除线、剧透、标题及引用 | 原文本交由 Discord 解释 | Markdown、代码等按入站解析器处理 |
| `mentions` | 可识别时显示带颜色的用户或角色；群体标记独立判断 | 转换匹配的用户、角色与群体语法 | 识别用户、角色、频道与群体 |
| `timestamps` | Discord 时间戳转换为本地化文字 | 保留语法 | 转换为 MC 可读文字 |
| `hyperlinks` | HTTP(S) 裸链接及 Markdown 链接，可附 hover | 保留目标地址 | 按入站规则处理 |
| `custom_emojis` | 保留已识别 `:name:` 文本并着色 | 已知自定义表情可生成含 ID 的语法 | 自定义表情转为 MC 表示 |
| `unicode_emojis` | 用 jemoji 最长序列匹配并优先选 Discord 别名 | 保留 Unicode | 按入站开关转换 |

表中“保留”不表示存在这个方向的对应配置项。`minecraft_to_discord` 只有 `mentions`、`custom_emojis` 两项。不要给严格校验的模板自行添加其他键。

### 6.2 先划边界，再做增强

MC 来源的解析先由 `ChatLinks` 识别 HTTP(S) 目标和 Markdown 链接范围。在这些范围内不再把路径中的 `@`、下划线、冒号别名当作另一种语法。`hyperlinks: false` 只关闭主动添加的链接效果，不取消对地址的保护。无可用主机、包含用户信息或无法确认目标的输入不添加新点击行为。此实现面向聊天，不是完整的浏览器 URL 或 CommonMark 解析器。

```text
输入：@TestUser https://example.invalid/@TestUser <t:1:T>
本服示意：[@TestUser] https://example.invalid/@TestUser [00:00:01]
          └─ 可识别的独立提及         └─ 路径不产生第二次提及
```

示例假设词典命中，使用 `en_GB`、UTC。实际时间由中心语言、时区及消息级时间决定。时间戳格式为 `<t:秒数>` 或 `<t:秒数:样式>`，秒数不是毫秒。`t/T` 为短/中时间，`d/D` 为短/长日期，`s/S` 为短日期配短/中时间，`f` 为默认长日期与短时间，`F` 为完整日期与短时间，`R` 为相对时间。相对时间是解析时的文字快照，不在聊天窗口中持续刷新。

本地不从 `getString()` 的整个结果重建模板。解析只针对可安全修改的普通文字；父级颜色、粗体等可继承。现有 click、hover、insertion、混淆样式、翻译、物品等节点不作为可任意编辑的文字。跨样式的半个 URL、半个用户名或 Emoji 不重新当作完整标记；存在歧义时保留原文。Unicode 表情优先使用 Discord 别名，再尝试 GitHub、Slack，最后保留原字符。

### 6.3 两种本地展示路径

1. **原版正文副本。** 在 `PlayerList` 内部创建 `OutgoingChatMessage` 的特定调用上修改用于显示的入参，使用 `withUnsignedContent` 保留原有签名字段和掩码。不会全局修改工厂，否则第三方自己第二次构造整行时可能重复解析。
2. **观察第三方再次装饰。** 在普通聊天过滤后的有限范围观察继承装饰器结果，不修改它。若模板已经完成，按非空 `ComponentContents` 的对象身份追踪普通文字，编码前只对可信的显示副本做局部替换。浅复制可以保留内部载荷身份，重新解析同文通常不会。只有模板的可见槽与旁白槽、发言者证据、完整唯一的正文序列和行尾位置均符合要求才修改。逐人禁色时不在此路径重新加色。
3. **无法定位时。** 多次重算、丢失引用、重复使用、尾随模板文字、复杂交互、深度或大小超过预算等情况，保持原有显示。是否可以外发另有可见性检查；有些特殊布局即使肉眼看似公开也可能被保守拒绝。不会退回“先取消，再由中心补整行”。

当前 `BodyLayout` 对单次检查设有 256 个节点、20 层、4,096 个文字单元的预算；编辑结果另限制 512 个片段、16,384 个文字单元。它们是防止异常组件占用过多处理时间的上限，不是 Minecraft 或 Discord 消息长度承诺。

### 6.4 安装其他聊天模组时

| 处理行为 / 验收对象 | DMCC 的预期配合 | 必须单独确认 |
|---|---|---|
| Beautified Chat [Server] | 它继续拼装时间、名字和正文，可读取 DMCC 的显示副本 | 强制颜色可以覆盖 DMCC 颜色；改用纯系统消息时可能有正常本服显示而没有公开桥接 |
| Styled Chat | 正常先姓名后正文的模板可尝试保留原有别名，并投影未被上游消费的正文能力 | 关闭颜色偏好相关装饰、缓存命中、重新生成姓名、动态坐标变化、重复正文、正文在前、空模板时可能退让或不外发 |
| Advanced Chat | 自行分流并取消标准路径的频道不作为全服聊天 | 个人忽略设置参考第 5.3 节；不映射管理员频道或 Socialspy |
| Vanish | 尊重实际拒绝，不把“隐身”自行等同于禁止发言 | 关闭自身禁止聊天后，其他模组仍可能拒绝；模拟进退服是另一条路径 |
| BanHammer | 在收包或允许广播阶段被拒绝的普通发言不应成为公开事件 | 必须测试禁言生效、解除后恢复以及断线不补发被拒内容 |

这些是按行为描述的兼容目标，不是运行时模组名单或全版本实机保证。DMCC 不使用它们的类、缓存、配置或事件接口。两个排版模组分别验收，不要求它们相互套两层模板。上游已消费的 Markdown、Emoji 或占位符不会自动复原；两家语法有重叠时，由服主选择保留哪一项本地转换。

### 6.5 Discord 富内容入站

除上表外，`discord_to_minecraft` 还提供 `attachments`、`stickers`、`embeds`、`components`、`ansi_code_blocks`、`polls`。可把附件与其他富内容转为 MC 可读的标签、链接或提示，不会直接在原版聊天中播放视频、渲染 Discord 按钮或运行其交互。剧透以混淆及提示等方式表达，不是保密机制。

主消息截断逻辑最多保留 6 行；含宽字符时主消息与引用的长度预算分别是 200、20，否则为 400、40。引用只预览一行。多行主消息可显示 `|` 和换行。附件与附加文案独立处理，不应把屏幕折行数当成桥接次数。

<a id="07-link"></a>
## 7. 账号绑定、提及、角色色与昵称

### 7.1 数据归属与验证码

绑定以 Minecraft UUID 和 Discord 用户 ID 为准，显示名只用于展示和检索。一个 Minecraft UUID 最多属于一个 Discord 账号；一个 Discord 账号可以关联的游戏账号数量由 `account_linking.max_minecraft_accounts_per_discord_user` 限制，默认 `1`，`0` 表示不限制。中心在磁盘保存绑定记录并维护 UUID 反向索引。不要把服务器上的绑定记录当作可公开的示例配置。

1. 玩家在游戏内执行 `/dmcc link`，子端把**当前玩家**的 UUID 和名称交给中心；不接受由 Discord 用户自行填写另一个游戏名完成绑定。
2. 未绑定玩家取得 6 位一次性验证码，有效期 5 分钟，字符集合不含 `I`、`O`、`0`、`1`。未过期时再次请求沿用同一码并刷新有效期；中心重启或重载会清空待验证状态。
3. 在 Discord 使用 `/link` 的 `code` 选项提交。中心先消费验证码，再检查 UUID 和账号上限；如果因上限失败，处理完账号关系后请重新取码。不要在公共聊天、工单或截图中发送验证码。
4. 成功后中心保存关系、触发相应同步并广播绑定状态，已冻结的在线角色可以解除限制。已经绑定的玩家主动使用 `/dmcc link` 可查看状态；Discord 使用 `/link` 而不填验证码也可查询自己的绑定。
5. `/dmcc unlink` 针对当前游戏账号；Discord `/unlink` 解除调用者的所有关联账号。`/links` 是管理查询，不是普通个人查询。Discord 的命令回复和可选的命令播报不应当作私密通信。

### 7.2 入服策略

```yaml
account_linking:
  require_linking:
    enable: true
    unlinked_player_action: "freeze"
  max_minecraft_accounts_per_discord_user: 1
  nickname_sync:
    enable: false
    template: "+{effective_name}"
```

| 条件 | 玩家体验 | 管理含义 |
|---|---|---|
| `enable: false` | 不强制也不主动提示，可自行取码 | 初次排查聊天可先关 |
| `none` | 提示绑定，仍能正常游戏 | 提醒而非准入机制 |
| `freeze`（默认） | 入服后限制移动、攻击、放置、物品栏和载具等交互，保留聊天、命令和绑定入口 | 通过服务器纠正移动，可能表现为回弹；不是修改玩家游戏模式。冻结期间的保护在解除或退出时恢复 |
| `kick` | 登录阶段拒绝未绑定者，并在断开提示中说明如何绑定 | 先尊重原版封禁、白名单和满员判断；未实际进服就没有正常的加入、离开事件 |

`LoginGate` 让登录过程在后续 tick 再检查结果，不在服务端主线程阻塞等网络；没有可用连接或约 5 秒仍无判断时放行。冻结同样不能把不可达的中心当作拒绝所有玩家的理由。**需要严格准入时仍要使用服务器自身的白名单和访问控制。** 在线解绑不会追溯冻结或踢出，下一次进服重新判断。绑定门禁的故障放行与聊天公开资格不明时不外发是两项不同策略。

### 7.3 本服只读快照

`RenderProfiles` 启动时先发布静态开关、语言、中心 JVM 默认时区和链接提示。若本地启用了提及或自定义表情，后台立即尝试构建显示词典，此后每轮结束约 30 秒后刷新；即使内容不变也发送新的快照。子端只读取一次性发布的不可变数据，不在玩家发言时向中心、Mojang 或 Discord 请求解析。

- 只考虑普通玩家聊天频道所属服务器中已有绑定、当前缓存命中且可见该频道的成员。别名显示其自身的原有大小写和颜色，不下发玩家 UUID、Discord ID、完整成员表、角色成员表或游戏名到 Discord 名的绑定映射。
- 角色限定为可提及、非托管、非公共默认角色且可访问频道；表情限定为可用、非托管且无角色限制。重名别名不猜。别名和 Emoji 名各最多 512 个，还受序列化体积预算限制，不保证收录全部成员或表情。
- 未配置唯一可写频道、缓存未热或刷新失败时使用静态解析设置。断连立即移除动态目录；连续 90 秒无有效刷新也不再使用旧词典。已知的静态规则仍可生效。中心重建后重新下发，快照更新本身不等同于换连接。
- 词典不是授权表。真实提及 ID、角色成员和通知 UUID 在中心按需解析，使用成员缓存和已保存的绑定名称；未命中不会为了这一条普通发言同步检索历史玩家名。因缓存、重名和上限，本地提及高亮可能比中心可解析的范围小。

### 7.4 提及显示和提醒

| 配置 | 默认 | 直接决定的效果 |
|---|---:|---|
| `message_parsing.minecraft_local.mentions` | `true` | 来源服正文中的提及视觉增强 |
| `message_parsing.minecraft_relay.mentions` | `true` | 中心生成的 MC 提及分段及普通跨服提及提醒资格 |
| `message_parsing.minecraft_to_discord.mentions` | `true` | 是否主动把可识别的别名转成 Discord 提及标记 |
| `account_linking.mention_notifications.enable` | `true` | DMCC 提及提醒总开关 |
| `account_linking.mention_notifications.source_player_chat` | `false` | 经允许的本服普通玩家聊天是否额外提醒 |
| `account_linking.mention_notifications.style` | `title` | `title` 标题、`action_bar` 动作栏或 `chat` 系统提示，附带声音 |
| `account_linking.use_discord_role_color_for_mc_chats` | `true` | 中心为 MC 消息构造姓名片段时是否使用绑定角色颜色，不修改来源服原生姓名 |

以 Alice 提及 Bob 为例：Bob 可以看到本服消息但关了 DMCC 标题时，`[@Bob]` 仍可能有颜色；服主关闭提及染色、保留来源提醒时，Bob 仍可能收到标题。Discord 的 `allow_mentions` 只管 Discord 发送，不代替本服的可见性检查。

**来源服提醒流程：**

1. 普通玩家广播确认后，来源服以新事件 ID 留下本轮实际观察到的玩家连接集合及中心连接代次。仅短时保留，最多 256 张票据。
2. 有公开目标时利用该次已批准的正文解析通知；没有 Discord 和跨服目标、只开启本服通知时，只实时提交可能的提及词条和显示名，不发送整句、皮肤或在线名单。此类 `MentionLookup` 不进入补发队列。正文超过 4,096 个 UTF-16 单元不做此类提取；词条最多 32 个，已知别名最长 100 个单元，未知只尝试受限的单词形式。
3. 中心将账号和角色展开为去重 UUID 集合，或返回群体标志。一次性 `SourceMentionNotice` 不包含普通聊天行，也不由空白系统消息模拟。
4. 来源服在游戏线程复核中心连接代次、票据、原游戏连接、玩家未断开和 `FULL` 聊天可见性。处理时只取提及目标与原接收会话的交集；`@everyone` / `@here` 也不绕过此集合。超出 5 秒、重复、断线换代或重放都不补响。

Discord 入站通知采用 Discord 消息本身的用户、角色和群体提及信息，而不是用显示文本反推；角色展开受 JDA 成员缓存影响。远服和 Discord 入站沿各自的系统消息投递路径处理，不会在远服自动重建第三方频道、忽略名单或 Socialspy 规则。若某一条消息本不允许跨服，不能靠接收端隐藏来补救。

### 7.5 昵称同步

`account_linking.nickname_sync.enable` 默认关闭。开启后，中心会按模板管理绑定成员的昵称，并尝试清除未绑定成员的昵称。`{player_name}`、`{effective_name}` 用于选中的游戏名，`{discord_name}` 为 Discord 用户名。多账号时关注最近的绑定记录和游戏内名称更新。结果会清理换行、控制字符并按 Discord 昵称上限截断。

启动、重载、成员加入或资料变化、绑定变更以及约每 5 分钟的全量校准都可能触发同步。开启后 JDA 会请求完整成员分块，较大 Discord 服务器可能需要更长启动时间。检查管理昵称权限、机器人角色层级、服务器所有者和机器人账号限制。**该选项会改变真实 Discord 昵称，不是聊天显示预览。**

<a id="08-commands"></a>
## 8. 权限模型与全部命令

### 8.1 权限如何计算

`command_permission_levels` 规定每条 DMCC 命令所需的最低等级。缺失键本来就会触发模板校验；运行时普通命令查不到阈值时按 4 处理。等级取值：`-1` 允许未绑定的 Discord 用户，`0` 是普通玩家或已获得基础映射的用户，`1`–`4` 对应原版不同管理级别。`-1` 不是管理员权限。

Discord 用户的可用 OP 凭证由 `OpLevelResolver` 计算：

1. 查 `account_linking.op_sync.user_mappings`，按用户 ID 或用户名精确匹配。
2. 对当前 Discord 成员拥有的角色，查 `role_mappings`，按角色 ID 或名称精确匹配。多个匹配项，包括直接用户映射，取**最大值**，不是“用户项无条件覆盖角色”。
3. 若目标为特定子服，每条命中的映射先取该服 `server_overrides` 中的 `op_level`；没有对应覆盖则回退到该项顶层值。中心自身的权限使用顶层值。
4. 有绑定且结果小于 0 时，至少为 0；没有绑定也没有映射时为 -1。绑定不会压低更高的管理等级。

```yaml
# standalone 主配置片段。角色 ID 用字符串，server 名要和服务器清单完全一致。
account_linking:
  op_sync:
    sync_op_level_to_minecraft: false
    role_mappings:
      - role: "123456789012345678"
        op_level: 0
        server_overrides:
          - server: "CMP"
            op_level: 2
```

以上成员在中心和无额外配置的 SMP 上为 0，在 CMP 上为 2，仍可能因其他匹配项获得更高等级。优先用稳定 ID，不依赖可重名或可修改的名称。用户和角色两类映射的模板结构不同，数组内的必需字段以当前模式模板为准，无覆盖时使用 `server_overrides: []`。

### 8.2 Discord 斜杠命令与独立中心命令

表中“单服”和“中心”指直接注册在 Discord 的命令。子服不登录 Discord，委托方式另列。`<...>` 是必填，`[...]` 是可选；Discord 实际界面使用命名选项。斜杠命令不要求以 `dmcc` 作为前缀。

| Discord 命令 | 单服 | 中心 | 默认等级 | 用途 |
|---|:---:|:---:|---:|---|
| `/help` | 是 | 是 | -1 | 按发送者权限与入口显示帮助 |
| `/info` | 是 | 是 | -1 | 版本、运行时间、JVM 内存、连接延迟、在线玩家、TPS/MSPT 等；中心聚合子服 |
| `/stats <type> <stat>` | 是 | 委托 | -1 | 查游戏统计排行榜，提供类型和条目补全 |
| `/link [code]` | 是 | 是 | -1 | 不带码看本人状态；带码确认绑定 |
| `/unlink` | 是 | 是 | 0 | 解除当前 Discord 账号关联的所有游戏账号 |
| `/links` | 是 | 是 | 4 | 查询绑定数据，注意回复可见范围 |
| `/whitelist <player>` | 是 | 委托 | 0 | 白名单代理；按社区准入需要调整默认门槛 |
| `/log <file>` | 是 | 是 | 4 | 读取所在进程日志；取子服日志需委托 |
| `/reload` | 是 | 是 | 4 | 重载当前 DMCC；中心重载不等于重启所有子服 |
| `/update` | 是 | 是 | -1 | 主动检查更新，不自动替换 JAR |
| `/console <command>` | 是 | 否 | 0 | 在本服以调用者对应权限执行 Minecraft 命令 |
| `/console <at> <command>` | 否 | 是 | 0 | 在指定在线子服执行 Minecraft 命令 |
| `/execute <at> <command>` | 否 | 是 | -1 | 将 **DMCC 命令**委托给指定子服，由子服再检查 |
| `/shutdown` | 否 | 是 | 4 | 关闭独立中心，不等同于关闭游戏服 |

`console` 的阈值只控制能否使用入口，不把调用者提升成服务器控制台的权限。`execute` 的入口默认允许未绑定用户，但不等于他们能执行 `reload`、`log` 等子命令。子端会用收到的凭证对照本服配置。帮助和自动补全也有可见性过滤，不能将“帮助里看不到”当作唯一的授权机制。

```text
/execute SMP info                  查询 SMP 上的 DMCC 信息
/execute CMP stats minecraft:custom minecraft:jump
/execute SMP log latest.log        由 SMP 的 log 阈值决定
/console SMP list                  执行原版 list，而非 DMCC 的 info
/execute all_online_clients info    对当前在线子服逐一处理
```

`at` 可以是已配置且在线的子服名，或 `all_online_clients`。后一种不是事务，不会因为一个子服失败就撤销其他服的操作。委托请求有独立请求 ID，中心对每个远程执行或控制台响应最多等约 30 秒；子服部分任务使用 10 秒超时。**超时不代表命令一定没有执行**，不要直接重复有副作用的操作。自动补全通常最多给出 25 项；`execute` 和 `console` 的远端候选也受目标服与权限影响。

### 8.3 游戏内命令

游戏内命令树由 `MinecraftCommands` 注册；`/dmcc` 等同于帮助。不要把 Discord 的所有斜杠命令都加上 `/dmcc` 尝试。控制台输入游戏命令时通常不写开头的 `/`。

| 游戏内命令 | 模板阈值 | 说明 |
|---|---:|---|
| `/dmcc`、`/dmcc help` | -1 | 显示适用于当前入口的命令 |
| `/dmcc info` | -1 | 查看当前模式可提供的信息 |
| `/dmcc stats <type> <stat>` | -1 | 统计类型和项目来自游戏注册表 |
| `/dmcc link` | -1 | 玩家取码或查看已绑定状态 |
| `/dmcc unlink` | 0 | 只解除当前游戏角色 |
| `/dmcc update` | -1 | 请求更新检查，子端可向中心请求 |
| `/dmcc reload` | 4 | 重载本进程 DMCC 配置及服务 |

普通游戏玩家拥有原版等级 0，`-1` 与 `0` 在游戏中都可对一般玩家开放，但在 Discord 中有实际区别。根命令自身也检查帮助权限。`console`、`execute`、`links`、`log`、`whitelist` 和 `shutdown` 不在游戏命令树中。需要调用其他游戏管理指令时使用有权限的原版控制台或受控的 `/console`，没有独立的 DMCC `/stop` 快捷命令。

### 8.4 白名单与真实 OP 同步

若先要求绑定才能进服，同时白名单又不允许新人进服，就要提供独立准入途径。例如先给已审核的 Discord 角色映射等级 0，让成员使用 `/whitelist` 代理加白名单，再进服取绑定码。若不希望普通已绑定成员也可以添加其他名字，请提高 `whitelist` 最低等级并改由管理员处理。

`account_linking.op_sync.sync_op_level_to_minecraft` 默认关闭。**打开后它管理的是 Minecraft 实际 OP 列表，而不是单纯为 Discord 命令计算凭证。** 中心在绑定变更、相应客户端连接后的首次玩家加入等时机计算目标权限。单服通过内部事件、多服通过 `OpSyncPacket` 下发。接收端只把正等级列为目标，移除不在目标集合中的已有 OP，添加或更新可解析的账号并刷新在线玩家权限。手动授予的 OP 可能在下一次同步被回收；名字缓存缺失也可能暂时无法写入。先备份原版 OP 列表并保留独立控制台管理手段。

<a id="09-console"></a>
## 9. 命令输出、独立回显与控制台

### 9.1 一次命令可能产生多条不同的事件

以 `/say hello` 为例：命令输入可能产生 `player.command`；原版执行结果可能产生 `source.say`；服务器日志若开了镜像，还可能在控制台频道出现。它们属于不同的功能，不能按文字相近去重。要只保留输出，请排除相应命令记录，并检查跨服与独立回显。

| 来源 | 处理点 | 不应产生的额外行为 |
|---|---|---|
| 普通发言 | 第 5 节的玩家回调和内部广播 | 不生成命令、没有本服整行回显 |
| `/say`、`/me` | 复用原版已解析消息，记录命令来源重载进入内部广播及正常结束 | 不阻断原命令，不把命令输出混作 `player.chat` |
| `/msg @a`、`/tell @a`、`/w @a` | 只观察明确的全员命令、已解析回调、原生发送完成和全员目标 | 不重复解析、不把私聊或带筛选条件的选择器当作公共输出 |
| `/tellraw @a` | 逐人观察原生解析与发送，检查目标、原返回数量和每份组件是否与原参数一致 | 不固定返回 1，不取第一名玩家的个性化组件冒充全服正文 |

`/tellraw` 的选择器、计分板等内容可能随接收者或上下文变化。即使本服所有玩家都成功看到，中心也可能不转发不通用的组件。可转发时保留原生组件 JSON、文字表示与远服模板插槽。命令分支是防止移除旧覆盖时误吞或重复执行的保护，不代表对任意第三方命令都已实现权限语义同步。

### 9.2 命令记录与泄露风险

- `PLAYER_COMMAND` 是原始输入记录。中心以带 `/` 的完整字符串匹配 `broadcasts.excluded_commands`，使用 Java 正则全串匹配。模板包含部分私聊、队聊和认证命令；不自动认识自定义 `/r`、`/reply`、管理员频道命令、别名或命名空间写法。
- 排除发生在中心，**不能保证匹配到的原始命令没有到过中心或队列**。若不信任中心，不能靠这个过滤器将它当成安全边界。例外正则对 `@a` 的放行也不等同于严格的原版目标检查。
- `broadcasts.echo_player_command_to_source`、`broadcasts.echo_player_change_game_mode_to_source` 默认均开启，适用于来源服全体玩家（包括非 OP）。即使相应 Discord 频道为空也可回显。它们不是“只回给发送者”。
- Minecraft 玩家命令记录向 Discord 的发送窗口为 10 秒最多 10 条；并不限制普通玩家聊天，也不负责保护命令文本。Discord 斜杠命令的 `broadcasts.discord_to_minecraft.command` 是另一条路径，可附带输入选项，不能假定只广播成功执行的命令。

对有私密频道或认证命令的部署，建议初始关闭 `player.command` 的 Discord 和跨服路由、两个方向不需要的命令播报、玩家命令独立回显和控制台镜像。逐项检查管理员可见范围，再决定是否开放。普通聊天的 `#236` 保护不覆盖这些独立路径。

### 9.3 游戏服日志、独立中心日志与反向输入

| 配置 | 单服 | 独立中心 |
|---|---|---|
| `console_forwarding.enable` | 控制游戏日志转发 | 控制中心与子服控制台功能 |
| `execute_messages_from_channel` | 控制从控制台频道执行文本 | 同时影响子服命令与独立中心控制台输入 |
| `channel` | 单服专用控制台频道 | 不使用 |
| `channels[]` | 不使用 | 每项 `server` 与 `channel` 绑定子服控制台 |
| `channel_for_standalone` | 不使用 | 中心自身控制台频道，空字符串禁用 |
| `filter_regex[]` | 日志替换规则 | 由中心应用日志替换规则 |

两个启用开关在主模板中默认均为 `true`。**只想读日志请将 `execute_messages_from_channel` 设为 `false`**。Minecraft 侧 `ConsoleLogTailer` 跟踪 `latest.log` 文件位置，识别轮转或截断；独立中心 `StandaloneConsoleForwarder` 还可读取本次进程的 DMCC 日志，包括启动历史。轮询周期约 1 秒，本地暂存最多 1,000 行，每批最多 80 行、约 6,000 字符。发送前按规则把命中内容替换为 `redacted`，再拆分长行和消息。

不能把正则当作可靠脱敏：测试自定义规则是否实际匹配，尤其注意 YAML 对反斜杠的转义。系统或其他模组写入日志的被拒聊天、命令参数、身份信息、验证码、异常堆栈都可能经其他通道出现。`/log` 的文件附件也不等同于逐行过滤过的控制台流。控制台频道只允许受信任的管理员查看和发言。

独立中心本地终端不需要斜杠，可以输入 `help`、`info`、`execute SMP info`、`shutdown` 等命令。独立中心控制台频道的文本按 DMCC 命令解释，子服控制台频道的文本按目标 Minecraft 命令解释；普通玩家聊天频道不能兼任其一。本地终端不支持直接 `log`，应查看中心 `logs/`。终端通过 `execute` 收到的远程附件写入 `cache/log/`，尽力只保留最近 10 个文件。

`/log` 从日志目录读取，`.gz` 会解压；单文件读取上限 8 MiB（含解压结果）。跨服响应还受第 12 节的传输帧大小限制；本地能读不代表远程一定能发送。只在有权限的私密管理环境中使用，不能把含凭据的文件作为公开故障报告。

<a id="10-language"></a>
## 10. 自定义文案、占位符与翻译

### 10.1 先判断要改的是哪一层

假设本服原本显示 `12:34 | Alice: hello`，其他服务器希望看到 `[SMP] <Alice> hello`，Discord 希望以 `[SMP] Alice` 的名字发出正文 `hello`。这三个位置不共享一个模板：

| 位置 | 改哪里 |
|---|---|
| 本服的 `12:34`、竖线和 `Alice` | Minecraft 数据和本服聊天格式模组；DMCC 不提供普通玩家整行模板 |
| 本服 `hello` 内的解析效果 | `message_parsing.minecraft_local`，必要时配合上游解析器配置 |
| 远服的 `[SMP] <Alice>` 和默认正文颜色 | `xxxxx_to_minecraft.user_message`，以及服务器清单的 `color` |
| Discord 的 Webhook 名和文字 | `minecraft_to_discord.user_message.enabled_fake_user_style.standalone` 中的 `username` 与 `content` |
| 不使用伪用户风格时的 Discord 整行 | `minecraft_to_discord.user_message.disabled_fake_user_style.<模式>` |
| 命令记录与游戏模式变化的来源服附加行 | `echo_to_source.<模式>.user_message`、`system_message` |

`xxxxx_to_minecraft` 和 `minecraft_to_xxxxx` 是模板中的**字面键名**，不要把 `xxxxx` 替换成服务器名。`<模式>` 是 `single_server` 或 `standalone`，不是填写 `multi_server_client`。编辑当前语言对应的文件后重载负责渲染的中心。

### 10.2 Minecraft 分段模板

分段数组按顺序拼接。每项保持 `text`、`bold`、`color` 三个键。颜色可用原版颜色名或 `"#RRGGBB"`，十六进制值需引号，避免 `#` 被当作注释。`{message}` 是插入已解析正文片段的位置，不是让整个模板再次走正文解析。建议只放一次，独占一段；同一个 `text` 内多次重复该占位符不保证按预期展开。

```yaml
xxxxx_to_minecraft:
  mentioned: "{effective_name} 提及了你！"
  user_message:
    - text: "[{server}] "
      bold: true
      color: "{server_color}"
    - text: "<{effective_name}> "
      bold: false
      color: "{role_color}"
    - text: "{message}"
      bold: false
      color: "gray"
```

中心将正文片段复制后应用默认颜色，不清除已经存在的链接、提及、Emoji 等颜色。`bold` 描述模板自身的静态文字，不应当作给所有正文强制加粗的全局选项。反向普通消息的来源名为 `Discord`，来源颜色为 `blue`。`use_discord_role_color_for_mc_chats` 控制中心处理 MC 发言者名字时的角色色；反向 Discord 成员颜色由入站解析器另行取得。缓存中无对应颜色时可使用 `white`。

### 10.3 模板分组和变量

占位符是运行时的 `{name}`，不是构建时的 `${...}`。变量只在相应的事件上下文中存在；下表不代表任意模板都能访问所有变量。不要在模板里放 Bot Token、共享值或敏感账号信息。

| 模板组 | 子键或常用占位符 | 说明 |
|---|---|---|
| `xxxxx_to_minecraft` | `mentioned`、`user_message`、`system_message` | 提及提示、普通 MC 分段、系统分段；可用 `{message}`、`{effective_name}`、`{role_color}`、`{server}`、`{server_color}` 等 |
| `echo_to_source` | `standalone`、`single_server` 下的用户和系统分段 | 命令记录用 `{display_name}`、`{role_color}`、`{message}`；系统行用 `{message}`；多服还可加 `{server}`、`{server_color}` |
| `discord_to_minecraft` | `response`、`forwarded`、`command`、`reaction`、`edit`、`edited_message`、`delete` | 引用、转发、命令、表态、编辑和删除；按事件使用 `{effective_name}`、`{role_color}`、`{message}`、`{command}`、`{emoji}` |
| `minecraft_to_xxxxx.server` | `start`、`stop` | 注意这里用 start/stop，路由键用 started/stopped |
| `minecraft_to_xxxxx.player` | `join`、`quit`、`die`、`advancement.*`、`change_game_mode` | `{display_name}`、`{death_message}`、`{title}`、`{description}`、`{mode}` |
| `minecraft_to_xxxxx.source.me` | `{action}` | 由中心生成的动作文本 |
| `minecraft_to_discord.user_message` | `enabled_fake_user_style`、`disabled_fake_user_style` | 按模式生成用户名、正文或整行；作者字段包括 `{player_name}`、`{player_uuid}`、`{display_name}`、`{player_textures}` |
| `activity` | `all_servers_offline`、`at_least_one_server_online` | `{online_player_count}`、`{max_player_count}` |
| `channel_topic_updating`、`voice_channels_updating` | 在线与全离线文案、`server_status`、`player_count` | 按模板使用 `{online_player_count}`、`{max_player_count}`、`{players_ever_joined}`、`{online_server_count}`、`{online_server_list}`、`{server_started_time}`、`{last_update_time}` |
| `mspt_monitoring` | `first_exceeded`、`still_exceeded`、`first_recovered` | `{mspt}`、`{threshold}`、`{next_check_time}` |
| `console_forwarding` | `started`、`stopped` 下的运行模式 | 多服可显示 `{server}`；不是日志逐行模板 |

### 10.4 三种不同的语言来源

1. **程序翻译**：配置校验、命令回复和日志由 `I18nManager` 从内置 `lang/<语言>.yml` 载入。它先建立一份完整映射，再替换旧映射。
2. **桥接模板**：中心读取 `custom_messages/<语言>.yml`，允许保留未改动的默认文本；缺键、不识别的键和类型问题会阻止加载。
3. **游戏翻译**：进度、死亡等事件需要把游戏组件转成可转发文本。`TranslationManager` 优先使用 `cache/lang/<语言>-<游戏版本>.json`，缺失时尝试取得对应版本的语言资产；然后扫描 `mods/*.jar`、已选数据包和服务器 `resourcepacks/` 中的资源归档，以 `assets/<命名空间>/lang/<语言>.json` 补充缺失键。目标语言加载后，再用 `en_us` 填补空缺。若资源包只在玩家电脑上，服务器不一定能解析同一翻译键。

游戏翻译是尽力处理；找不到翻译时可能显示键或原句。不要依赖客户端自己的语言设置改变 Discord 文字。普通玩家公开事件保留的是已验证的语义文字，**不会为每条发言重新下载语言文件**，也不会把外层模板的所有 hover、物品、交互事件传到 Discord。

<a id="11-monitor"></a>
## 11. 状态看板、MSPT 与更新检查

### 11.1 Bot 状态与频道看板

`discord.bot.enable_status` 与 `enable_activity` 分别控制在线状态和活动文字。中心汇总当前可获取的子服快照；没有有效在线服时为勿扰，有服但没有在线玩家时为空闲，有玩家时为在线。连接与玩家变化会请求刷新，另有约 30 秒的周期更新。不要依据一次显示为离线就断定游戏进程已经停止，信息请求超时也可能使快照暂缺。

| 设置 | 模板默认 | 行为 |
|---|---|---|
| `channel_updating.interval_minutes` | 10 | 首次约 10 秒后执行，随后按分钟固定延迟，最小 1 分钟 |
| `channel_updating.channel_topic_updating.enable` | `true` | 更新 `channels` 列表中的文字频道话题 |
| `channel_updating.voice_channel_updating.enable` | `true` | 分开更新服务器状态和在线人数两个语音频道名 |
| `server_status_channel_id`、`player_count_channel_id` | 示例字符串 | 位于 `voice_channel_updating` 下；使用带引号的不同 ID |

修改频道话题或名称会覆盖对应位置原文。只给专用看板频道授权；不用时关闭开关。频繁编辑可能导致 Discord 限速，缩短间隔不一定更快。关服还有额外的离线状态更新，更新失败或超时不等于游戏世界保存失败。

### 11.2 MSPT 告警

`mspt_monitoring` 下的 `enable`、`interval_seconds`、`threshold`、`channel` 控制监测。模板采用 10 秒基础间隔、50 毫秒阈值；比较条件是实际 MSPT **大于**阈值。某子服与中心连接不足 60 秒时有启动豁免。中心请求状态快照并区分首次超标、持续超标、首次恢复。持续超标时逐轮退避，最长 640 秒；整轮恢复后回到基础间隔。

MSPT 是处理 tick 的耗时，不是网络延迟；TPS、MSPT、玩家延迟、DMCC 连接延迟和 JDA 延迟应分别看。发生告警时先用 `/info` 确定哪个子服异常，再查该服日志。告警模板中的 `next_check_time` 适合用 Discord 相对时间表示。

### 11.3 更新检查

`check_for_updates.enable` 默认开启。单服和独立中心启动后安排自动检查，基础周期 21,600 秒（6 小时）。子端没有独立轮询。根据版本清单和适用的 Minecraft 版本判断可用更新。第一次发现新版本会通知，同一版本持续可用时约每四次自动检查再提醒一次。手动 `/update` 不使用这项自动提醒节流。

通知会尝试在控制台、Discord 和 MC 展示。`check_for_updates.channel` 留空时可回退到玩家聊天频道，因此**留空并不等于彻底禁止更新通知**。更新器不会自动替换正在运行的模组。无法访问版本清单时区分网络、版本兼容和配置错误，不要因此反复重启游戏服。

<a id="12-wire"></a>
## 12. 网络协议、断线、重载与数据边界

### 12.1 连接与认证

独立中心使用 `multi_server.connection.host/port` 监听 TCP，子端使用相同路径作为目标。当前实现使用 Netty，四字节长度前缀，单帧上限 1 MiB，载荷为受类型与资源限制的 Java 对象序列化。解码器检查类名范围、数组长度、引用数、深度（最多 32）及字节量；解码失败时关闭连接。不要通过放宽这些限制兼容第三方对象。

```text
Client                                       Server
  ├─ HandshakePacket ──────────────────────→ 检查聊天协议 / 名称 / 应用与游戏版本
  │                                          ↓
  ├← ChallengePacket ────────────────────── 生成一次性随机质询
  ├─ AuthResponsePacket ───────────────────→ 核对共享值对应的响应
  ├← LoginSuccessPacket ──────────────────── 语言、路由、解析快照、通知、绑定和控制台策略
  ├─ 会话与队列就绪，恢复与此路由相符的积压
  └← ProfileUpdate ──────────────────────── 后续可选的显示目录刷新
```

- 客户端发出 `serverName`、DMCC 版本、游戏运行版本和聊天协议修订。当前 `ChatPackets.PROTOCOL = 2`。独立中心按白名单、在线重名、应用版本和游戏版本精确检查。单服限制为内部名称 `Internal`，并使用同样的聊天协议检查。
- 质询响应使用现有的 `SHA-256(质询 + 共享值)` 约定。**没有 TLS，内容不加密。** 不要在公共网络上裸露连接端口；限制到受信任的主机、私网或受保护的隧道。各子端共享同一中心信任边界，不能把已认证客户端当成相互隔离的租户。
- Java 序列化不兼容时可能先出现包解码失败，未必能够显示友好的版本错误。中心和子端应比较完整构建指纹，而不是只看文件名。协议修订、主配置版本、语言模板版本、模组版本和 Minecraft 版本是不同维度。
- 连接建立并不代表可发业务包。`ClientHandler` 收到登录成功、确认语言和快照后才启用该连接的队列写入。`ChatSession` 整体发布会话，防止初次登录通知早于游戏事件监听注册而丢失。快照心跳保持原会话标识，断线或重建则撤销旧会话身份。

### 12.2 包类型与职责

| 数据 | 方向 | 内容与约束 |
|---|---|---|
| `PublicPlayerChat` | 来源服 → 中心 | 事件 ID、路由身份、作者 UUID、名称、显示名、头像所需信息、审核后的文字、是否重放。来源服名称以认证连接为准 |
| `ProfileUpdate` | 中心 → 子服 | 不可变 `LocalRenderProfile`，只有显示数据，不能授权公开或确认身份 |
| `MentionLookup` | 来源服 → 中心 | 仅本服提醒时的有界词条，不发聊天正文或在线玩家集合，不重放 |
| `SourceMentionNotice` | 中心 → 来源服 | 关联事件 ID、文本、样式和目标。只作为通知，不能触发整行回送 |
| `MinecraftEventPacket` | 子服 → 中心 | 游戏生命周期、进度、命令及系统输出等旧有独立事件；不再有 `PLAYER_CHAT` 枚举分支 |
| `MinecraftRelayPacket` | 中心 → 游戏服 | 跨服消息、系统输出、独立回显，可带原生组件占位和通知信息 |
| `DiscordRelayPacket` | 中心 → 游戏服 | Discord 普通消息、引用、编辑、删除、表态和命令播报 |
| `ConsoleLogBatchPacket` | 子服 → 中心 | 分批控制台行，独立于玩家发言审核 |
| 命令请求/响应、绑定查询、心跳和延迟包 | 按对应业务双向 | 有时效的请求不进入离线聊天补发队列 |

普通玩家聊天不会通过旧 `Map<String, String>` 事件重新获得发布资格。中心对公开包校验来源对应的路由、必要字段和非空内容，正文上限 4,096 个 UTF-16 单元；实际审核发生在来源服。**中心无法仅凭一个数据包重新证明第三方权限。**

### 12.3 排序、去重与断线恢复

| 机制 | 数值或规则 | 效果 |
|---|---|---|
| 初始登录 | 最多等待约 10 秒 | 初次失败检查中心启动顺序、地址与版本，修复后重载 |
| 空闲检测 | 15 秒写空闲保活、30 秒读空闲超时 | 长期无响应时断开；连接失败按退避策略重试，延迟上限 512 秒 |
| 来源队列 | 最多 2,000 项 | 普通公开聊天实时和补发共用 FIFO；其他可缓存事件只在发送失败等情况下加入，满时丢最旧项 |
| 积压速度 | 每批最多 5 项，间隔 250 毫秒 | 实时聊天不额外按此速率限速，但不能超越积压 |
| 中心工作队列 | 有序单工作线程，待办上限 2,000 | 普通聊天不在 Netty 事件循环执行 Discord 渲染；拥塞、关闭时可能丢弃未处理任务 |
| 中心去重 | 最近 8,192 个 `(来源, 事件 ID)` | 相同 ID 重试在有效范围内不会重复分发；相同正文不同 ID 正常保留 |
| 来源提醒 | 5 秒、一次性、最多 256 条 | 过期、重复、断线换代、重放均不重新播放 |

TCP 建立后的首次登录和已运行连接的意外断开不同。显式拒绝通常表示配置、版本或身份不符，客户端不会靠无限重试解决。检查日志并修正后重载。正常连接失去时会尝试重连；没有已确认路由时，不为将来某个未知中心保存普通发言。

客户端身份包含中心地址、端口与服务器名；单服使用不依赖临时端口的稳定身份。聊天路由还绑定来源、确定的 Discord 目标、配置的其他服名单及个人筛选声明。改变身份或路由时旧聊天不能自动流入新目标。新建游戏连接与已下线的旧会话不同，即使 UUID 相同也不该收到旧来源通知。已离线、写失败、连接更替或等待过久的普通聊天按重放处理；重放保留原 ID，不再补画本服整行，不附带历史提及提醒。

**可靠性边界：** 队列在内存，不是持久化消息中间件。中心只面向处理该事件时已有的其他服连接，不维护每个离线目的服的离线邮箱。已成功交给本地网络栈的消息不等于 Discord 已送达；网络中断、重放窗口外的重试、中心重启、队列上限、Discord 失败和关闭可影响最终结果。当前保证目标是一次逻辑提交与有限窗口去重，不承诺端到端 exactly-once。

### 12.4 重载与停机

- `/dmcc reload` 在本游戏服重载；Discord `/reload` 或独立终端 `reload` 作用于运行该入口的中心。要指定子服可使用 `/execute SMP reload`。改动模组 JAR、Mixin、加载器或游戏版本必须完整重启，不能靠 DMCC 重载替换类。
- `DMCC.reload()` 先关闭再初始化，并非事务式热切换。若新配置加载失败，旧服务不会自动恢复。先在副本核对设置，保留可用的完整备份，尤其是配置、消息模板和绑定数据。游戏内监听按模组初始化一次，不能在每次网络重连时重复注册。
- 短暂重载可保留同身份积压；真正停服会丢弃剩余队列。重载也会使请求、验证码、旧显示目录和待通知资格失效。若需要保留消息，先等待积压排空再关服。
- `shutdown.graceful_shutdown` 默认开启。适用的后台执行器和 JDA 可等待最多约 10 分钟，关闭后相应等待缩短到约 5 秒。这不适用于每个任务，也不代表所有聊天必送达。独立中心用 `shutdown` 结束；游戏服按正常关服流程保存世界。

<a id="13-operations"></a>
## 13. 部署示例与故障排查

### 13.1 本服已有聊天模板，DMCC 只补提及和时间

如果原有聊天模组已经处理 Markdown、链接和 Emoji，不要同时要求 DMCC 再消费相同标记。保留第三方的时间、等级和玩家名，单独打开需要的正文增益：

```yaml
message_parsing:
  minecraft_local:
    markdown: false
    unicode_emojis: false
    custom_emojis: false
    mentions: true
    hyperlinks: false
    timestamps: true
  minecraft_relay:
    markdown: true
    unicode_emojis: true
    custom_emojis: true
    mentions: true
    hyperlinks: true
    timestamps: true
```

先在单独测试环境发 `demo <t:1:T>`。其他解析器若没有消费这段文字，本服应保留原模板并显示时间；Discord 应收到适合其自身渲染的时间戳，不是本服已经本地化的字符串。关掉 `minecraft_local.timestamps` 再发一次，只有 DMCC 本地增强应该消失。用固定时区比较；模板自己的发送时间和正文中的时间戳是两个位置。

### 13.2 多服公开聊天，关闭命令传播

在独立中心同时检查下列路径，不要只清空一个 Discord 频道：

```yaml
broadcasts:
  standard_chat_filters_are_preferences: false
  discord_to_minecraft:
    chat: true
    command: false
  minecraft_to_discord:
    player:
      chat: "123456789012345678"
      command: ""
  minecraft_to_minecraft:
    player:
      chat: true
      command: false
  echo_player_command_to_source: false
console_forwarding:
  enable: false
  execute_messages_from_channel: false
```

这只关闭相应命令记录的目标、回显和控制台通道，不阻止玩家正常执行游戏命令，也不禁止中心收到该类事件。若还要禁用 `/say`、`/me`、`/msg @a`、`/tellraw @a` 的**输出**，需要对 `source.*` 另外设置 Discord 空值和跨服 `false`。不希望其他人看到游戏模式变化时，也要检查对应事件和独立回显。

### 13.3 诊断顺序

| 现象 | 先查 | 再查 |
|---|---|---|
| DMCC 生成配置后没有继续运行 | 是否首次生成模板、是否仍有占位凭据 | 模式、文件版本、缺键/多键、引号及数据类型；修正后重载或重启 |
| 独立中心刚启动就退出 | 是否使用带控制台的终端，工作目录是否正确 | 主配置、Bot 登录、命令注册、监听地址、端口是否被占用 |
| 子服连接被拒 | 中心白名单、重复名称、共享值、实际游戏版本 | 是否同一 DMCC 构建和协议；检查 `26.4.1` 的每一段，不要仅核对大版本 |
| Discord 能进游戏，但游戏不能发往 Discord | Bot 能否发言、是否需要管理 Webhook | 测普通原版输入；检查审核、过滤、频道分流、是否改用纯系统消息、目标 ID 是否在启动时固定 |
| 游戏能发 Discord，但反向没有消息 | `discord_to_minecraft.chat`、消息内容 Intent、实际频道 ID | 自身/Webhook/系统消息、控制台频道优先级，以及子服是否有已连接会话 |
| 同名频道只有某一边能用 | 优先改成明确的数字 ID 字符串 | 检查权限，重载中心；不要只改 Discord 名称就推断已重新绑定 |
| 来源服少了 DMCC 服名前缀或姓名颜色 | 先看文首重大变化 | 调整本服格式模组；不要改远服分段模板试图改变来源服外壳 |
| 正文时间戳或 Markdown 没效果 | 方向是否是 `minecraft_local`，上游是否已消费 | 是否重用缓存、正文带交互、重算不唯一、禁色或模板非标准；比较开/关和原版对照 |
| 只有某玩家忽略发送者时无法桥接 | 观察是否是标准循环遍历前删人 | 阅读第 5.3 节，不能为了补转发盲目放宽权限与范围限制 |
| 提及高亮正常但没有声音 | 总开关、来源提醒开关、实际 UUID 绑定 | 是否在本次可见集合、是否更换会话、是否超时或重放；区分 Discord 自己的提醒 |
| 用户名或 Emoji 刚修改后未命中 | 有无可写的普通聊天绑定，等待下一次刷新 | 名称歧义、是否可见且已绑定、角色/表情限制、字典预算和缓存缺失 |
| `/say` 等看起来有两条 | 区分命令输入、原生输出、DMCC 回显及日志 | 分别关闭 `player.command`、`source.say` 等对应路径，按事件而非换行计数 |
| 进入游戏后不能移动 | `require_linking` 是否开启 `freeze` | `/dmcc link` 取码，检查中心会话和 Discord `/link`；不要靠重复重启绕过绑定 |
| 未绑定玩家连验证码都拿不到 | 是否在 DMCC 登录检查前就被原版拒绝 | 先解决白名单、封禁、满员；再核对绑定策略和权限 |
| 手动 OP 或昵称被还原 | 是否启用 `op_sync` 或 `nickname_sync` | 检查映射、绑定、角色层级和最近一次校准；先备份再改策略 |
| 进度或死亡显示翻译键 | 目标语言、对应版本缓存、资源包位置 | 归档是否包含 `assets/<namespace>/lang/`，检查加载错误而非只看客户端显示 |
| 搭建后延迟或漏转发 | 网络状态、重连、队列上限、目标变更或过期 | 区分中心收到、Webhook 提交与频道实际出现，不用单条日志当回执 |

### 13.4 向维护者提供可复核的问题报告

建议一次只改变一个开关或一个模组，记录：

1. 游戏版本、Java 版本、加载器、完整 DMCC 文件名与 SHA-256；中心与每个子服分开记录。说明是发布版还是某个 Git 提交编译的版本。
2. 运行模式、受影响方向、配置版本、是否启用相关解析与通知。只提供必要的脱敏片段，不贴完整配置、真实链接表、验证码、Webhook 地址、会话信息或整个控制台转储。
3. 一条无敏感内容的普通消息作为正例，再用一条无敏感内容的受限样本作为负例。不要为了演示泄露而把真实私聊、管理频道记录或全体提及发到公共频道。
4. 各接收者的可见范围、每个目标实际新增的记录数、时区与时间、是否重载、是否重连、是否出现排队。链接预览、折行、编辑提示和声音不能算作独立聊天行。
5. 说明是否能在只保留必要依赖时复现。改变模组组合后完整重启，分别记录原版、各目标模组和组合对照。区分“未执行”和“执行但没有收到”。

<a id="14-engineering"></a>
## 14. 源码地图、构建、测试与验收

### 14.1 构建结构

| Gradle 模块 | 职责 | 依赖边界 |
|---|---|---|
| `:core` | 独立入口、配置、国际化、JDA、命令、解析、网络协议、中心和客户端状态 | 不把 `net.minecraft.*` 类型放进核心业务或传输对象；独立运行不需要游戏类 |
| `:minecraft:common` | 原版 Mixin、聊天判定、组件、游戏事件、Brigadier、翻译、登录门禁 | Loom 用专用服类编译。聊天逻辑只使用原版与通用 Mixin；不使用加载器聊天 API |
| `:minecraft:fabric` | `FabricDMCC` 入口与 `fabric.mod.json` | 复用 common JAR，不复制业务逻辑 |
| `:minecraft:neoforge` | `NeoForgeDMCC` 入口与 `META-INF/neoforge.mods.toml` | 使用 ModDevGradle 和对应 NeoForge 构建，复用相同 common JAR |

`gradle.properties` 是版本清单，当前游戏目标 26.4.1，Java release 25，JDA 6.7.0，Netty 4.2.20.Final，Jackson 3.3.0，jemoji 2.1.0，JUnit 6.1.3。版本声明与实际部署必须对应。正式构建不要求服主自己下载这些核心库放到 `mods/`。

`core:shadowJar` 合并服务描述、裁剪和重定位依赖，`core:mergeJars` 再加入三个 Minecraft 子模块，保留独立模式主清单。`core:build` 将结果复制到根目录 `build/`。因此 **common 调用 core 的接口应避免直接暴露被 Shadow 重定位的依赖类型**，否则未合包时可编译，合包后可能链接失败。原版 Mixin 目标签名中的游戏自带 Netty 与中心私有的重定位 Netty 不能混为一谈。

### 14.2 开发者快速定位

以下名称均相对仓库根目录。`C` 表示 `core/src/main/java/com/xujiayao/discord_mc_chat/`；`M` 表示 `minecraft/common/src/main/java/com/xujiayao/discord_mc_chat/minecraft/`。

| 任务 | 首先阅读 | 核对事项 |
|---|---|---|
| 启动、重载、线程终止 | `M/MinecraftModBootstrap.java`、`C/DMCC.java`、`C/server/ServerDMCC.java` | 初始化顺序、监听只注册一次、旧任务不能投递到新连接 |
| 选择模式和模板校验 | `C/config/{ModeManager,ConfigManager,I18nManager}.java`、`C/utils/YamlUtils.java` | 版本独立、数组元素校验、语言模板只在中心加载 |
| 普通玩家入口 | `M/mixins/MixinServerGamePacketListenerImpl.java`、`MixinPlayerList.java` | Consumer 执行时绑定，只识别玩家重载，保留过滤及限频 |
| 装饰与最终投递 | `M/mixins/MixinDedicatedChat.java`、`MixinChatConnection.java` | 组合父类已有返回值；连接发送后才记录证据，不以 getter 调用当许可 |
| 公开资格 | `M/chat/{ChatAttempt,BroadcastEvidence,NoticeWindow}.java` | 观察顺序、非法转移、初始与最终掩码、实际连接、一次性消费 |
| 正文合并 | `M/chat/{BodyProjector,BodyLayout,LocalBodyText}.java` | 文字载荷、发言者证据、样式继承、复杂节点和无修改回退 |
| 原生命令输出 | `M/chat/{CommandBroadcast,TellRawBroadcast}.java`、`M/mixins/MixinCommandBroadcast.java` 及四个命令 Mixin | 不二次解析、不改变返回值，不把个人组件上报为全员内容 |
| 游戏事件和回送 | `M/events/{MinecraftEvents,MinecraftEventHandler}.java`、`C/events/{CoreEvents,EventManager}.java` | 精确类型分发；切回游戏线程；独立通知不是聊天回显 |
| 双向解析器 | `C/server/message/{MinecraftMessageParser,MessageParserCommon,ChatLinks,DiscordMessageParser}.java` | 保护链接、区分渲染与真实通知、避免本服网络依赖 |
| 快照 | `C/network/message/LocalRenderProfile.java`、`C/server/RenderProfiles.java`、`C/server/discord/{CachedChatDirectory,DisplayDirectory}.java` | 首次静态值、后台刷新、去歧义、容量和有效期 |
| 传输 | `C/network/packets/{AuthPackets,ChatPackets,EventPackets}.java`、`C/network/serialization/` | 协议修订、字段可序列化、白名单和帧大小 |
| 连接与补发 | `C/client/{ChatSession,ClientHandler,ClientDMCC,NettyClient,PendingPacketQueue}.java` | 目标身份、认证就绪、失效回调、队列容量与速度 |
| 中心转发 | `C/server/{ServerHandler,PlayerChatRoute,PublicChatDispatcher}.java`、`C/network/NetworkManager.java` | 事件去重、不同目标、远端连接快照、不补画来源普通聊天 |
| Discord | `C/server/discord/{DiscordManager,DiscordEventHandler}.java` | 绑定 ID、Webhook、回执、Bot 权限、回复与缓存、允许提及 |
| 绑定和授权 | `C/server/linking/`、`C/server/discord/{OpLevelResolver,NicknameSyncManager}.java`、`M/linking/` | 登录超时、角色映射、解绑、昵称和 OP 回收 |
| 命令与终端 | `C/commands/`、`C/standalone/`、`M/commands/` | 入口差异、委托权限、自动补全与响应超时 |
| 监控与翻译 | `C/server/discord/{BotPresenceManager,ChannelUpdateManager,MsptMonitor}.java`、`C/update/`、`M/translations/` | 轮询、限流、资源缓存及语言回退 |

### 14.3 构建与非实机测试

使用仓库自带 Gradle Wrapper 和 JDK 25。在 Windows PowerShell 中从仓库根目录运行：

```powershell
java -version
.\gradlew.bat :core:test :minecraft:common:test
.\gradlew.bat :minecraft:fabric:compileJava :minecraft:neoforge:compileJava
.\gradlew.bat :core:mergeJars build
Get-FileHash -Algorithm SHA256 .\build\Discord-MC-Chat-*.jar
git diff --check
```

其他平台使用 `./gradlew`。首次解析构建插件、Mojang 游戏依赖、NeoForge 工件及 Maven 库需要可用的依赖源；缓存齐全后可加 `--offline`。不要在正在运行的正式服务器目录中直接编译或覆盖 JAR。`build` 成功表示任务图成功，不表示实际 Discord 投递已完成。

| 检查层 | 仓库测试或验证方法 | 无法单独证明的事项 |
|---|---|---|
| 核心配置与正文 | `ChatConfigTest`、`ChatLinksTest`、`LocalBodyTest`、`MessageTimingTest` | 上游是否已经消费同一段格式 |
| 数据与频道 | `DisplayDirectoryTest`、`RenderProfilesTest`、`PlayerChatChannelTest` | 真实 Bot 对目标服务器的权限、缓存完整度 |
| 协议与生命周期 | `PublicChatTest`、`PendingPacketQueueTest`、`ChatSessionTest`，使用内存 Channel | 外部 Discord 送达、实际跨机故障 |
| 原版组件与准入 | `BodyProjectorTest`、`BroadcastEvidenceTest`、`NoticeWindowTest` | 完整加载器和所有第三方 Mixin 的真实执行顺序 |
| 命令行为 | `CommandBroadcastTest`、`TellRawBroadcastTest` | 服务器实际权限、第三方命令或真实玩家接收 |
| 产物核对 | 检查两个入口、`dmcc.mixins.json`、语言、模板、服务描述和 jemoji 数据。用合包类再执行解析与内存编解码 | 客户端可见性和网络送达 |

测试 JVM 只初始化组件所需的内置注册表，不创建游戏世界。`test` 的工作目录在各模块 `build/` 内，避免测试日志写入源码目录。JUnit 报告分别在 `core/build/reports/tests/test/` 和 `minecraft/common/build/reports/tests/test/`。入口模块若显示 `NO-SOURCE`，代表没有该类测试，不是平台实机验收通过。`UP-TO-DATE` 表示任务复用了现有输出。

`minecraft/common/src/main/resources/dmcc.mixins.json` 要求 Java 25，开启 `required` 与默认至少匹配一次。更新 Minecraft 时要重新检查回调描述符、玩家/命令重载、内部循环、发送路径和原生返回值。原版与加载器补丁可能使用不同捕获参数顺序，装饰器为空的提前返回必须保留。不能只看原版源码或 Mixin 优先级推断实际结果。优先用原版类和通用 Mixin；若无法分辨第三方意图，先保留拒绝与退让边界，再评估是否有必要单独支持。

### 14.4 实机验收清单（与单元测试分开）

在获授权的独立测试环境进行。不要把测试服连接到正常运营的同一个机器人进程；不要把控制台、真实玩家资料、群体提及或私聊作为测试内容。建议用可区分的无害样本和受控账户，保留测试 JAR 的实际哈希及最小配置片段。

| 用例 | 需要独立观察的结果 |
|---|---|
| 无第三方聊天模组，Fabric / NeoForge 分别验证 | 普通签名及允许的无签名玩家聊天正常显示一次；Discord 启用时新增一次。不能用 `/say` 替代此检查 |
| 正常输入与明确拒绝对照 | 正常样本可外发；被拒样本不进入公开事件、发送包、补发队列、跨服或提及通知；保留原有拒绝提示 |
| Vanish、禁言和解禁 | 默认隐身拒绝、允许隐身发言时的其他审核、禁言、解除后恢复；不重放过去被拒的正文 |
| 频道范围与个人偏好 | 管理员频道即使全员都是管理员也不发公共目标；局部频道不外发；个人忽略分别测默认与明确声明，排除者不收到本服补响 |
| 部分/完全过滤和逐人替换 | 发送者能看到副本也不能恢复受限原文；未知替代保留本服行为，不猜公开资格 |
| BCS、Styled Chat 分别开关 | 时间、级别、名字或前缀只出现一次；别名及物品仍在；同一条消息存在至少一种由 DMCC 开关决定的正文效果。记录特殊配置中的退让 |
| 单服与两台以上子服 | 对照 Discord 空/启用、跨服关/开、来源提醒关/开，分别统计每台服务器的正文与通知次数 |
| 重入、同文、离线和换目标 | 连发两条同文都保留；中心断开时不吞本服消息；同目标重连不补画和补响，变更目标不串服 |
| 命令与系统事件 | 原生命令返回值与接收范围不变；核对精确 `@a`、私聊、动态组件、独立回显和原始命令日志各自路径 |
| Discord 反向与互动 | 引用、转发、表态、编辑、删除、Webhook 防回环、频道歧义、只读权限与允许提及策略 |

验收应记录“通过、失败、未测、因配置主动退让”，同时描述观察位置。正常公开消息完全丢失、关闭全部本服解析才保住模板、只看到中心日志就认为 Discord 已收到，都不构成通过。对模板兼容和审核保护分别得出结论，再决定是否发布。
