# Discord-MC-Chat v3 中文技术手册

Discord-MC-Chat（DMCC，旧称 MC-Discord-Chat、MCDiscordChat / MCDC）在 Minecraft Java 专用服务器和 Discord 之间转发消息。既可以把一个游戏服接到一个 Discord 聊天频道，也可以用独立中心连接多个游戏服，共用机器人、账号绑定和管理命令。

本文对应 **`v3` 分支、Minecraft Java 26.4.1、Java 25**。以下说明以当前代码和默认模板为准。正式版本以 JAR 内的 `dmcc_version.txt` 为准；启动横幅和 `info` 还会显示构建提交号（见 §8.6）。同一版本号的不同构建也可能使用不同的配置和网络协议。

> [!IMPORTANT]
> **本服普通玩家聊天的显示方式已经改变。** DMCC 不再取消原版广播，再把中心拼好的整行发回本服。**玩家姓名、姓名的 Discord 角色色、来源服名称前缀、时间戳及等级等外层装饰**现在交给 Minecraft 或原有聊天模组。如需原有的姓名颜色或服名前缀，请在本服聊天模组中配置。DMCC 的本服解析只增强可确认的正文；跨服模板、Discord Webhook、正文中的提及颜色和独立命令回显是不同功能。

> [!WARNING]
> 主配置版本为单服及独立中心 4、子服 2；自定义消息版本 3，网络协议 3。中心与子服使用同一构建，按本文列出的版本使用新模板。不要仅修改 `version` 数字，不要把控制台频道与公共聊天频道设为同一频道。**普通聊天审核不等于命令记录、日志镜像、进退服消息也受相同保护。** 上线前请阅读第 3、5、9、12 节。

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
15. [完整配置字段速查与组合推演](#15-reference)

**按任务阅读：** 首装从 [2.3](#02-install) 开始，再核对[哪些路径会对外发送](#04-routing)；已有聊天模组先看[公开资格](#05-public)与[正文边界](#06-format)；开放管理能力之前先查[权限](#08-commands)和[控制台](#09-console)。维护者排查一次发言时，按[状态表](#05-state)记录它最后到达的阶段，同时核对实际投递和频道记录。

<a id="01-modes"></a>
## 1. 选择运行模式

### 1.1 先区分三种“客户端”

| 名称 | 实际运行位置 | 负责什么 |
|---|---|---|
| Minecraft 玩家客户端 | 玩家的电脑 | 输入聊天，显示服务器发送的玩家或系统消息。玩家无需安装 DMCC。 |
| DMCC Client（来源服、子服） | Minecraft 专用服务器 JVM | 通过原版类与 Mixin 观察游戏事件、增强本服正文、确认普通广播、执行本服命令，向中心并从中心收发数据。 |
| DMCC Server（中心） | 单服同一 JVM，或独立 Java 进程 | 维护 JDA、Discord 频道和 Webhook、绑定关系、远程命令及跨服路由。 |

“来源服”指产生某一条消息的整台 Minecraft 服务器。“回显到来源服”通常会让来源服所有玩家看到；“来源服提及提醒”只应发给这次消息中可确认的接收者。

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

单服也通过本机 TCP 连接中心和子端。中心先绑定 `127.0.0.1` 的临时端口，生成本次进程内部使用的共享值，随后 `Internal` 建连。**本服正常发言不等待这次通信的返回。**

```text
单服
  玩家 ⇄ Minecraft 专用服 / DMCC Client ⇄ 本地 DMCC Server ⇄ Discord

多服
  SMP / DMCC Client ─┐
  CMP / DMCC Client ─┼─ TCP ─ 独立 DMCC Server ⇄ Discord
  其他 DMCC Client ──┘           └─ 根据事件类型排除来源后转发
```

只有一台服时优先选 `single_server`。要共用账号数据、Discord 机器人或跨服转发时选一个 `standalone` 配合若干 `multi_server_client`。不要同时让多个中心以同一机器人身份管理相同的游戏服和频道。

### 1.3 为什么单服也使用中心和子端

同一条消息有三个不同的所有者。**游戏服**知道发言者、过滤结果、在线连接与现有模板；**中心**知道 Discord 目标、账号和其他子服；**玩家客户端**最终决定怎样显示收到的内容。单服只是把前两者放到同一进程，没有取消这个分工。因此有三个很实用的判断：

- 能在本服看到消息，不能证明中心已收到；中心收到了也不能证明 Discord 已送达。排查时分别核对游戏投递、路由、发送与频道记录。
- 渲染失败应影响显示能力，不应使正常玩家聊天依赖外部网络；相反，审核或可见性无法确认时，不能因为成功解析了文字就把它送出服。
- 显示词典只支持本地排版，不能用来授予 OP、确认绑定、决定发言资格或展开角色成员。跨服消息由中心独立生成，玩家的签名聊天包保留在来源服。

### 1.4 从入口到就绪：日志分别说明什么

| 阶段 | 实际动作 | 失败时的排查入口 |
|---|---|---|
| 确定环境 | `EnvironmentUtils` 探测是否存在游戏运行类；`dmcc_version.txt` 提供程序版本。独立中心要求有控制台 | 双击立即退出、无交互终端、错误的中间 JAR、Java 版本 |
| 装载设置 | 先加载内部翻译，再按模式验证主配置和语言。命令注册在配置检查之后执行，即使设置无效，游戏端仍有机会用重载修复 | 区分“生成模板后等待填写”和“无法通过校验”；不要反复重启未修改的默认配置 |
| 建立中心 | 先加载绑定记录，成功后才登录 Discord、更新应用命令、启动昵称管理并绑定普通频道；网络监听成功后再启动监控 | 绑定文件无效会中止初始化，请保留原件并核对备份。JDA 就绪不表示子服已经在线 |
| 建立子端 | 单服使用 `Internal`，多服使用配置名称。第一次登录成功后才在 `NetworkManager` 注册客户端 | 排查初始连接和认证错误；连接成功日志也不证明某一条消息已投递 |
| 游戏事件就绪 | 游戏侧监听器只注册一次。实际游戏服启动后提供状态快照、统计和翻译上下文。初次登录可能早于监听注册，所以解析快照存于核心状态 | `/info` 的临时缺项与真正游戏服离线并非同义；确认游戏启动及子端登录两项 |

初始化使用专用执行器，但调用方会等待初始化结果。`multi_server_client` 不创建 JDA；单服和独立中心才持有机器人连接。自动检查更新和定期看板任务由中心调度。

<a id="02-install"></a>
## 2. 安装、首次启动和最小配置

### 2.1 运行要求

- 当前两个加载器的游戏版本声明都是 **26.4.1**。Fabric Loader 最低 `0.20.1`，NeoForge 最低 `26.4.1.14-beta`。使用 Java 25；编译目标同为 25。
- 下载或构建完整合包 `Discord-MC-Chat-<版本>.jar`。同一个合包包含 Fabric、NeoForge 两个入口和独立中心主类。不要把 `core` 或 `common` 的中间产物单独当成模组。
- 不要求玩家安装客户端模组。DMCC 的聊天逻辑不注册 Fabric API 或 NeoForge 聊天事件。其他聊天、权限模组有自己的依赖，按那些模组的要求安装。
- 所有相对路径以当前进程工作目录为基准。游戏服和独立中心应各用各的目录。多服的账号数据库、Discord 凭据和自定义消息模板位于中心，不要复制到所有游戏服。

### 2.2 Discord 侧准备

1. 为部署准备独立的 Bot，加入需要桥接的 Discord 服务器并允许应用命令。把 Bot Token 只写在中心的 `discord.bot.token`，不要填应用 ID、客户端密钥或 Webhook 地址。
2. 代码请求 `MESSAGE_CONTENT`、`GUILD_MEMBERS` 和 `GUILD_MESSAGE_REACTIONS`。在应用的 Bot 设置中为所需的特权 Intent 授权，特别是消息内容与服务器成员。无法建立会话时先查 JDA 启动日志。
3. 为聊天频道授予查看、读取历史和发送消息的必要权限。使用伪用户或多服 Webhook 时需要管理 Webhook；日志附件需要发送文件；看板修改需要管理相应频道；昵称同步另需管理昵称且受角色层级限制。只给实际功能所需的权限。
4. 建议先建一个只供测试的聊天频道，并用**带引号的频道 ID**配置。另建管理员可见的控制台频道；不需要控制台桥接时直接关闭整个功能。机器人能读取的内容、能发送的内容、用户能调用的命令是三套权限。
5. 检查 `discord.allow_mentions`。默认列表只有 `users`；不要在未经评估的公共服上放开 `roles` 或 `everyone`。这个列表不会限制 Minecraft 本地的声音和标题。

### 2.3 单服：从空目录开始

1. 把合包放入专用服 `mods/`，按正常方式启动游戏服。DMCC 在 `config/discord_mc_chat/` 下生成模式文件；默认 `single_server`。首次生成主配置后会提示编辑，此时还没有正常桥接。
2. 编辑 `config.yml`。填写 Bot Token 和 `discord.chat_channel`。用两个方向的布尔开关控制普通聊天，把不用的其他事件频道设为 `""`，关闭没配置的看板、自动更新通知、MSPT 告警或控制台功能。不要保留示例频道名并期待它被当成禁用值。
3. 只想试聊天时，先关闭默认的未绑定玩家冻结策略。**新配置不预授管理权限**，按第 8 节给可信管理员配置 `permissions.user_mappings` 或 `role_mappings`。游戏模式回显、Discord 斜杠命令播报、日志转发和控制台命令执行仍默认开启；普通玩家的原始命令默认不回显、不转发到 Discord 或其他游戏服。
4. 在 Minecraft 控制台执行 `dmcc reload`，或由有权限的玩家执行 `/dmcc reload`。缺少所选语言模板时中心会创建该文件。检查 Bot 就绪、命令注册和 `Internal` 认证成功三项日志。
5. 用无提及的普通玩家发言验证两个方向，每次只发一条。不要用 `/say` 代替普通发言测试。核对本服只有一行、Discord 只有一条；关闭一个目标时再核对其他路径没有被误关。

以下为**按路径编辑的局部示例**。请在对应模式自动生成的模板中修改，保留示例未列出的字段。

```yaml
language: "zh_cn"
discord:
  bot:
    token: "<仅在本机填写>"
  chat_channel: "123456789012345678"
  allow_mentions: ["users"]
broadcasts:
  discord_to_minecraft:
    chat: true
    command: false
  minecraft_to_discord:
    player:
      chat: true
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

把合包放入新的独立目录，在有交互控制台的终端启动：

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
discord:
  chat_channel: "123456789012345678"
broadcasts:
  minecraft_to_minecraft:
    player:
      chat: true
      command: false
```

- 中心首次生成配置时会替换共享值占位符。请用实际凭据替换尖括号占位符。新建或更换共享值后，所有指向它的子服都要同步配置。
- `servers` 列出所有允许连接的子服。`name` 唯一且与子端完全一致，`minecraft_version` 与实际游戏版本字符串精确比较。`"26.4"` 不能代替 `"26.4.1"`。`avatar_url` 是子服身份的头像；`color` 是远服前缀颜色。
- 同机可用回环地址；异机应绑定受保护的私网接口，子服填写可达的中心地址。当前 TCP 连接没有 TLS 加密。
- 跨服事件路由 `broadcasts.minecraft_to_minecraft.*` 与 Discord 相互独立。跨服 `player.command` 默认关闭，其他跨服事件默认开启。

**每一台子服：** 在游戏服工作目录选择以下模式，然后使用该模式的主配置。不要把中心模板直接发给子服。

```yaml
# mode.yml
version: 1  # Do not edit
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

切换模式前先备份并移出旧模式的主配置，再让新模式生成对应模板。每台子服有自己的 `permissions.command_levels`。中心准备好后再启动或重载子端。用 `/info` 检查在线子服，依次发 SMP → Discord、SMP → CMP、Discord → 两服三组普通消息。来源服不应再收到跨服整行副本。

<a id="03-config"></a>
## 3. 配置结构与默认值

### 3.1 文件与版本

| 相对进程工作目录的路径 | 适用模式 | 当前配置版本 | 内容 |
|---|---|---:|---|
| `config/discord_mc_chat/mode.yml` | 游戏服 | 1 | 在两种游戏模式间选择，初始为单服 |
| `config/discord_mc_chat/config.yml` | `single_server` | 4 | 一体化配置，含 Discord 和本服设置 |
| 同上 | `standalone` | 4 | 中心连接、子服、跨服、Discord 和解析配置 |
| 同上 | `multi_server_client` | 2 | 子服身份、连接、子服命令权限 |
| `config/discord_mc_chat/custom_messages/en_us.yml` | 中心 | 3 | 英文消息模板 |
| `config/discord_mc_chat/custom_messages/zh_cn.yml` | 中心 | 3 | 简体中文消息模板 |
| `config/discord_mc_chat/account_linking/links.json` | 中心 | — | 持久化绑定数据，不属于可随意重新生成的配置 |
| `config/discord_mc_chat/cache/lang/` | 游戏服 | — | 游戏语言资源缓存 |
| `config/discord_mc_chat/cache/log/` | 独立中心 | — | 终端收到的远端文件缓存 |

仓库模板在 `core/src/main/resources/config/`。三个 `config_<mode>.yml` 是构建资源，实际工作目录的主文件都叫 `config.yml`。内置程序提示位于 `core/src/main/resources/lang/`，与服主可编辑的 `custom_messages` 分开维护。

`ModeManager` 确定模式（内部枚举 `Mode`），`ConfigManager` 选择主模板并按声明顺序建立 `ServerDirectory` 只读索引，`I18nManager` 加载语言和当前语言的消息模板。子端只需要内部翻译，不加载完整自定义文案。系统 Locale 能匹配内置文件时用对应代码，否则默认 `en_us`。可在中心指定 `language: "zh_cn"` 或 `"en_us"`。

**文件生成规则。** 模式文件不存在或长度为零会从资源创建并继续读取；主配置缺失或为空会写入对应模式的模板后停止本次初始化，独立中心还会生成共享值。当前语言的消息文件缺失时可以生成后继续。若文件存在但语法有误，不会自动拿模板覆盖它。键值为 `""`、`[]`、`false` 和 YAML 的 `null` 也不能互换：字符串频道通常用 `""` 停用，集合用 `[]`，开关用布尔值。校验器允许数组位置为 null，不意味着所有使用方都把 null 当成有效业务配置。

`discord.bot.token`、`multi_server.server_name`、`multi_server.connection.shared_secret` 在相应模式中必须填入有效值。端口用 1–65535 的整数，权限等级用 −1 到 4 的整数。运行前另查频道重名、正则行为、端口占用和 Bot 实际权限。切换语言时也要检查对应的文案文件。

`YamlUtils` 校验整数版本、缺键、多键、节点类型、必要占位符是否已填写。对模板中的非空数组，逐项参照第一个示例元素检查结构。默认留空的用户与角色映射由内置 `schema/permission_mappings.json` 提供条目结构。使用 `[]` 表达空列表；不要把 `false` 写成字符串，也不要让纯数字频道 ID 变成数字。主配置的 `mode` 必须和实际模式相符。当前不自动迁移、合并或覆盖旧配置。部署时备份旧文件，使用新模板重新配置，保留独立的账号数据；不要只改版本号。

#### 从旧模板迁入当前配置

正常停服，分别备份配置目录、中心的 `account_linking/links.json` 和启用 OP 同步时的 `ops.json`。保留原位的绑定文件，移开旧 YAML，用当前合包生成各模式的新模板。按上表核对版本，再逐项填回已有值。多服使用网络协议 **3**，请同时更新中心和所有子服，先启动中心。

| 旧设置 | 迁入新模板时怎么填 |
|---|---|
| `broadcasts.minecraft_to_discord.player.chat` 中的频道名或 ID | 把字符串移至 `discord.chat_channel`，原路径改填布尔值。原值为空且希望继续停用时，让频道留空并关闭正向开关。反向 `broadcasts.discord_to_minecraft.chat` 独立控制。 |
| 其他事件频道 | 要跟随普通聊天频道的，使用 `"{chat_channel}"`；原来独立的频道保留名称或带引号的 ID，原本停用的继续留空。单独核对命令记录与控制台的接收范围。 |
| `command_permission_levels` | 所有模式迁至 `permissions.command_levels`。 |
| `account_linking.op_sync` | 将 `user_mappings`、`role_mappings`、`sync_op_level_to_minecraft` 移到 `permissions` 下，保留实际使用的授权，去掉演示条目。绑定、昵称、提及、头像和角色色仍在 `account_linking` 下。 |
| 自定义文案第 2 版 | `xxxxx_to_minecraft` → `minecraft_display`，`minecraft_to_xxxxx` → `minecraft_events`，其中 `server.start/stop` → `server.started/stopped`；`activity` → `bot_activity`、`channel_topic_updating` → `channel_topics`、`voice_channels_updating` → `voice_channels`。这三个看板与状态改名只针对文案。 |

如果原来使用第 2 版单服或独立中心主配置，再核对下面两项：

- `account_linking.mention_notifications.source_player_chat` → `account_linking.mention_notifications.notify_on_same_server_mentions`。同服玩家互相 @ 现在默认有提醒。想保持原来的静默效果，请将新键设为 `false`。
- `broadcasts.standard_chat_filters_are_preferences` → `broadcasts.forward_chat_when_sender_is_ignored`。默认仍为 `false`，开启条件见[第 5.3 节](#05-preferences)。

### 3.2 按问题找到开关

| 要做什么 | 位置 | 作用边界 |
|---|---|---|
| 停用普通聊天频道绑定 | `discord.chat_channel: ""` | 同时停用双向普通聊天及该频道的互动和引用目标；跨服路由独立 |
| 只关 MC → Discord 普通发言 | `broadcasts.minecraft_to_discord.player.chat: false` | 保留入站和其他事件的 `"{chat_channel}"` 引用，停止下发该频道的动态显示词典 |
| 关闭 Discord → MC 普通新消息 | `broadcasts.discord_to_minecraft.chat: false` | 不代替 `reaction`、`edit`、`delete`、`command` 各自开关 |
| 关闭普通跨服聊天 | `broadcasts.minecraft_to_minecraft.player.chat: false` | 仅独立中心；不影响 Discord 与来源服原生聊天 |
| 不增强本服正文 | `message_parsing.minecraft_local` 六项都设为 `false` | 不取消原版、不关闭正常桥接、也不代替通知开关 |
| 关闭中心对 MC 正文的某种转换 | `message_parsing.minecraft_relay.<能力>` | 作用于跨服和使用该解析器的中心输出，不影响本服正文 |
| 关闭同服玩家之间的 @ 提醒 | `account_linking.mention_notifications.notify_on_same_server_mentions: false` | 不影响本地提及颜色、远服和 Discord 入站通知 |
| 关闭全部 DMCC 提及通知 | `account_linking.mention_notifications.enable: false` | 不关闭 Discord 自身的原生提醒 |
| 关闭玩家命令回显 | `broadcasts.echo_player_command_to_source: false` | 不替代命令频道、跨服命令记录及日志镜像开关 |
| 关闭游戏模式变化回显 | `broadcasts.echo_player_change_game_mode_to_source: false` | 仅停本服额外提示 |
| 有人屏蔽发言者时仍转发公开聊天 | `broadcasts.forward_chat_when_sender_is_ignored: true` | 仅当名单缩减只因个人屏蔽时开启；默认 `false` |

`message_parsing.overwrite_minecraft_source_messages`、`message_parsing.minecraft_to_minecraft` 和自定义消息根节点 `overwrite` 已移除。注意：**`broadcasts.minecraft_to_minecraft` 仍存在**，前者描述解析能力，后者描述是否传给其他子服。

### 3.3 不要把示例目标误当作安全的初始策略

填写公共频道后，多项事件会默认向它发送消息。首次配置建议按下列顺序开放，能把故障定位到具体的一层：

1. 只配置一个受控测试频道和所需的普通聊天方向。把不需要的事件频道置空，独立中心同时检查 `broadcasts.minecraft_to_minecraft` 下所有事件。先保留 `forward_chat_when_sender_is_ignored: false`。
2. 关闭不需要的 `console_forwarding.enable`、`execute_messages_from_channel`、`discord_to_minecraft.command`、命令回显；不需要的 `channel_for_standalone` 置空。分别核对日志发送与频道命令两个开关。
3. 先关闭不需要的看板、MSPT 和自动更新。检查 `account_linking.require_linking`，防止在尚未连好机器人时意外限制玩家。确认测试环境的真实 OP 同步和昵称同步都按计划设置。
4. 用普通短句验证双向，再依次启用自定义格式、提及、跨服、管理命令和日志。每增加一种输出都要核对**实际接收范围**，不要只查 Bot 的在线状态。

主配置按点号路径读取，最多缓存约 256 个拆分后的路径，不缓存配置值；加载成功后通过整体替换发布新的配置树。`getString`、`getInt`、`getDouble`、`getBoolean` 有带默认值的重载，但它们不绕过启动阶段的模板检查。完整字段和各模式差异见[第 15 节](#15-reference)。

<a id="04-routing"></a>
## 4. 频道绑定、方向与事件路由

### 4.1 普通聊天只绑定一个明确的 Discord 频道

中心启动时解析 `discord.chat_channel`。全数字字符串只按频道 ID 查找，不回退到数字名称。其他值按名称忽略大小写匹配，且必须唯一；多个同名结果即使只有一个可发言也不猜。空值、未找到、名称歧义会停用该普通聊天绑定。生产环境优先用 ID。

两个方向默认都开启，使用同一个频道：

| `broadcasts.minecraft_to_discord.player.chat` | `broadcasts.discord_to_minecraft.chat` | 有效绑定下的普通聊天 |
|---|---|---|
| `true` | `true` | 双向（Bot 需能发言） |
| `true` | `false` | 从游戏发往 Discord |
| `false` | `true` | 从 Discord 发往游戏 |
| `false` | `false` | 不桥接普通聊天；编辑、表态、删除、命令与其他事件仍有各自的设置 |

中心在本次 JDA 会话内固定解析后的频道 ID。只读频道仍可接收入站消息和互动，不能作为发送目标。MC → Discord 普通聊天关闭或绑定不可写时，子服只使用静态显示设置。变更频道、修复初始化时的不可写状态或删除后新建同名频道，都应重载中心重新绑定。

### 4.2 Minecraft → Discord 与跨服事件表

下面的路径相对于 `broadcasts.minecraft_to_discord`。**仅 `player.chat` 填布尔值**。其他事件填写 `"{chat_channel}"`（复用已绑定的聊天频道）、带引号的频道 ID、频道名或 `""`（停发该项）。`{chat_channel}` 要占满整个字符串；关闭普通玩家发言外发后，其他事件仍能按此引用发送。独立中心的 `broadcasts.minecraft_to_minecraft` 使用同一组路径，值均为布尔，排除来源服。

```yaml
broadcasts:
  minecraft_to_discord:
    player:
      chat: true
      join: "{chat_channel}"
      die: "123456789012345678"
      command: ""
```

例如上面把加入公告送到公共频道，死亡消息送到另一频道，原始命令不发往 Discord。`mspt_monitoring.channel`、`check_for_updates.channel` 和话题更新列表也接受 `"{chat_channel}"`。控制台频道请单独填写，不使用此引用。

| 相对键 | 事件 | 注意事项 |
|---|---|---|
| `server.started` / `server.stopped` | 游戏服启动、停止 | 非独立中心进程状态本身 |
| `player.join` / `player.quit` | 实际加入、移除玩家 | 不解释隐身模组模拟的系统提示 |
| `player.chat` | 标准公开玩家发言 | 需经过第 5 节的确认 |
| `player.command` | 玩家输入的命令记录 | Discord 默认 `""`、跨服默认 `false`；与命令输出独立 |
| `player.die` | 玩家死亡方法入口 | 使用游戏翻译文本，不复核死亡公告规则或队伍可见性 |
| `player.advancement` | 进度、挑战、目标 | 模板另区分 `task`、`challenge`、`goal` |
| `player.change_game_mode` | 原版命令尝试设置游戏模式 | 本服独立回显另有开关，事件只代表尝试 |
| `source.say` | `/say` 广播输出 | 独立的命令输出 |
| `source.me` | `/me` 动作消息 | 使用动作模板 |
| `source.msg` | 明确面向 `@a` 的 `/msg`、`/tell`、`/w` | 不把私聊或恰好选中全员的其他选择器升级为广播 |
| `source.tell_raw` | `/tellraw @a` | 不通用的逐玩家组件不向外推断 |

示例：SMP、CMP 同时连接中心，SMP 有 Alice 和 Bob，CMP 有 Carol。Alice 发布获准消息，`player.chat` 两个目标都开启时，SMP 仍由本地聊天流程显示，Discord 收到一条，CMP 收到一条中心生成的跨服消息。Bob 的提及标题或声音属于通知，不计作第二条聊天。若关闭跨服，Carol 不收到该消息，SMP 仍可正常聊天。

### 4.3 Discord → Minecraft

`broadcasts.discord_to_minecraft` 下的五个开关分别控制 `chat`、`reaction`、`edit`、`delete`、`command`，默认均为 `true`。新消息先过滤机器人自身、系统消息与 Webhook，先处理控制台专用入口，再考虑普通聊天频道；不要假设所有第三方 Bot 消息都被过滤。

- 普通消息使用 `minecraft_display.user_message`；回复先显示引用行，再显示本条。Discord 转发快照按引用渲染，另显示转发者提示。
- 表态事件处理新增的 reaction，能够获取原消息时附加引用。编辑会尝试展示旧内容、编辑提示和新内容；删除依赖缓存还原上下文。按访问顺序淘汰的消息缓存上限 200 项，缓存失效、重启或缺少历史记录时不保证还原原文。
- 普通聊天、编辑、删除和表态受绑定 ID 与当前 JDA 实例约束。`command` 是斜杠命令的独立广播，不等于普通聊天；可能含参数，不能用关闭 `chat` 来代替关闭它。
- 反向消息由中心转给连接的游戏服，作为已渲染的系统内容投递；不会重新进入玩家的 `FutureChain` 形成桥接循环。当前没有把 Discord 频道逐个映射到第三方的局部、队伍或管理员频道。

### 4.4 Bot、Webhook 和头像

`discord.webhook.enable_fake_user_style` 默认开启。开启时使用玩家式 Webhook 用户名与正文；关闭后单服通常由 Bot 直接发送，独立中心仍可用子服身份的 Webhook。中心按频道复用或创建名为 `DMCC Webhook` 的 Webhook。模板和权限决定最终显示；机器人发言权限不代替管理 Webhook 权限。

- `discord.webhook.avatar_url` 的玩家占位符：`{player_name}`、`{player_uuid}`、`{player_textures}`。纹理信息来自服务器掌握的 GameProfile；没有纹理时后者回退到玩家名，不保证头像服务能识别离线 UUID 或跨平台身份。
- `account_linking.discord_user_avatar_for_webhooks` 默认关闭。打开时优先尝试绑定 Discord 用户的头像；缺失时再按模板处理。`multi_server.servers[].avatar_url` 用于子服身份，不等于玩家的皮肤源。
- `discord.allow_mentions` 控制 Discord 发送端允许的 `users`、`roles`、`everyone`，最后一项同时包含 `@here`。保留链接文字不等于禁止 Discord 对原始内容进行原生识别。对外部用户提供的文本，默认只放行用户提及，不要随意开放群体提醒。

#### 4.4.1 同一条发言在 Discord 上使用谁的身份

| 运行模式 | `enable_fake_user_style` | 发送者 | 消息格式 |
|---|---:|---|---|
| 单服 | `true` | 玩家式 Webhook | 用户名与正文分开套 `enabled_fake_user_style.single_server` |
| 单服 | `false` | 机器人本身 | 使用 `disabled_fake_user_style.single_server` 的整行文字 |
| 独立中心 | `true` | 玩家式 Webhook | 默认用户名为 `[子服] 显示名`，正文独立 |
| 独立中心 | `false` | 子服式 Webhook | Webhook 名为子服名，玩家名在整行文字中，不会自动退回 Bot 直发 |

玩家式 Webhook 的显示名为空时，用户名模板可使用 `<>` 作为回退。中心记录日志用的是非伪用户整行模板，并按行清理 Markdown；日志出现位置在异步发送完成之前。因此日志里看到 `<Alice>`、频道中只看到 `Alice` 作为消息作者并不矛盾。

玩家头像设置、以子服身份发言的头像和正文姓名模板是三项独立选择。未配置子服头像时使用 Bot 自身头像。玩家纹理的提取与缓存见第 4.8 节。

中心按频道 ID 缓存 Webhook（128 项、5 分钟）。重新查找时要求名称为 `DMCC Webhook`，且创建者是当前 Bot；找不到才尝试新建。查询、创建或异步发送失败会清除相关缓存，供**后续消息**重新查找；原消息不会自动补发。玩家频道按第 4.1 节固定 ID；其他事件显式指定频道时仍可能按名称优先、其次数字 ID 的方式查找，重名时不要依赖列表顺序。

### 4.5 游戏事件何时成立：输入、尝试、完成并非同义词

DMCC 不通过检索游戏聊天栏或日志还原游戏事件。`minecraft/common` 在特定原版方法中观察行为，`MinecraftEventHandler` 再把事件转换为数据。除第 5 节的普通玩家聊天外，以下事件使用 `MinecraftEventPacket`，其内容是事件类型与字符串占位符。**事件的触发点决定了它能够证明什么。** 关闭某个 Discord 频道只阻止相应目标的发送，不会撤销发生在来源服的游戏行为，也不等于消除发往中心的事件。

| 路由键 | 原版观察点 | 当前语义和附带处理 |
|---|---|---|
| `server.started` | `MinecraftServer.runServer` 内第一次调用 `Util.getNanos()` 前 | 上报游戏服启动，安装统计与状态提供器，随后加载语言资源。启动通知不等于语言资源都已就绪。中心收到后请求刷新 Bot 状态。 |
| `server.stopped` | `runServer` 内调用 `stopServer()` **之前** | 来源服发 `SERVER_STOPPING`。中心使用停止文案；单服还尝试更新离线看板，随后关闭该连接。这里没有证明世界已保存或进程已退出。 |
| 无对应路由 | `runServer` 内调用 `onServerExit()` 前 | `ServerStopped` 是本机清理阶段，清理提及票据、冻结状态，关闭 DMCC 和事件辅助线程；不会再发第二条停服播报。 |
| `player.join` | `PlayerList.placeNewPlayer` 返回 | 修复上次异常退出可能残留的冻结状态，发送加入事件，再单独请求绑定检查。中心对该客户端连接第一次加入请求 OP 同步，加入与离开均会请求刷新 Bot 状态。 |
| `player.quit` | `PlayerList.remove` 返回 | 先解除该玩家的冻结，再发送离开事件。隐身切换发出的模拟进退服提示不等于真的调用了这两个方法。 |
| `player.die` | `ServerPlayer.die` 入口 | 读取战斗追踪器生成的死亡组件，交给游戏端翻译器。不复核死亡提示的实际接收名单。 |
| `player.advancement` | `PlayerAdvancements.award` 内 `AdvancementRewards.grant` 调用后 | 在来源服检查显示信息、公告标志、完成状态与游戏规则，见下文。 |
| `player.change_game_mode` | `GameModeCommand.setGameMode` 的逐玩家方法入口 | 记录命令尝试设置的目标模式，在布尔返回值产生前就已发事件。不能据此断言变更成功，直接由其他代码修改模式也不一定经过此处。 |
| `player.command` | `performUnsignedChatCommand`、`performSignedChatCommand` 入口 | 取原始命令文字并加上开头的 `/`。不能据此认定命令已成功执行；中心排除规则、回显和结果事件见第 9 节。 |

**进度公告的四个必要条件：** 进度存在 `DisplayInfo`，`announceToChat()` 为真，`AdvancementProgress.isDone()` 为真，玩家所在世界的 `GameRules.SHOW_ADVANCEMENT_MESSAGES` 为真。只推进一个条件、未提供展示信息或关闭原版进度公告时，不应仅凭频道已配置就期望有通知。类型由展示信息决定：`TASK → task`、`CHALLENGE → challenge`、`GOAL → goal`。三种类型共用 `player.advancement` 路由，但分别取 `minecraft_events.player.advancement` 下的对应文案；中心不会收到本次满足条件的 `criterion` 字段。

> [!CAUTION]
> **不要把系统事件当成实际游戏内可见范围的副本。** 例如当前死亡事件处理器没有复核 `SHOW_DEATH_MESSAGES`、队伍死亡消息范围或隐身状态；加入、离开也不以原版公告是否最终可见为条件。只有进度公告在本路径额外检查上面四项。若部署依赖限制这些信息，请关闭对应 Discord 频道和跨服路由，并检查控制台、玩家列表、看板及独立回显，不要仅关闭普通聊天。

`/dmcc reload` 重建的是 DMCC 的配置和服务，不会让游戏重走 `runServer`，也不等于玩家重新加入。原版资源重载另有两条通知：`Commands.registerVanillaCommands` 结束时把 `/dmcc` 加入本次 Brigadier 分派器；`ReloadableServerResources.loadResources` 返回的 future 结束时触发 `TranslationManager.reload()`。后者通过 `whenComplete` 注册，即使原资源任务异常结束也可能执行，不能用“翻译刷新”日志证明资源重载成功。若改动命令权限后客户端命令树仍显示旧候选，请分别核对当前分派器注册时的条件和执行时的权限检查。

### 4.6 事件字段如何变成两种输出

同一路由键可以对应不同的文案键。各模板仅能使用对应事件提供的变量。下表列出来源服发送给中心的字段。

| 事件 | 主要字段 | 中心生成内容的方式 |
|---|---|---|
| 启动、停止 | 空占位符表 | 取 `minecraft_events.server.started`、`minecraft_events.server.stopped`，与广播事件名相同。 |
| 加入、离开 | `player_name`、`display_name` | 取 `minecraft_events.player.join`、`player.quit`。`player_name` 是 `getName()` 的字符串，`display_name` 是包含显示名改动后的 `getDisplayName()` 字符串；名字中的组件样式不会成为这些字符串的一部分。 |
| 死亡、进度、模式 | 两种名称，另加 `death_message`、`type/title/description` 或 `mode` | `mode` 取目标游戏模式的长显示名。死亡消息、进度标题和描述、模式名称先由游戏端翻译，中心再替换文案。这里的 `type/title/description` 表示三个独立键。 |
| `/say`、面向全员的私信命令输出 | `player_uuid`、两种名称、`player_textures`、`message` | 使用命令来源身份和原版已解析的 `decoratedContent()`。无玩家实体的来源，UUID 与纹理字段为空。Discord 使用用户消息风格；远服用 `minecraft_display.user_message`。 |
| `/me` | 两种名称、`player_textures`、`action` | 中心先把来源显示名和动作拼成一条文本并去掉首尾空白；Discord 把解析后的整段放进 `minecraft_events.source.me` 的 `{action}`，远服按系统消息包裹这段动作。模板若再写一次姓名可能重复。 |
| `/tellraw @a` | `player_uuid`、两种名称、`message`、`component_json` | 只有满足第 9.1 节条件后才桥接。Discord 收到翻译文字，远服优先使用原生组件通道，见第 4.7 节。 |
| 玩家命令记录 | `player_uuid`、两种名称、`player_textures`、`command` | 排除规则命中后本记录停止处理。否则 Discord 以反引号包裹命令，MC 使用一个普通文本片段，不从命令参数建立新的提及通知对象。 |

以进度挑战为例：先在来源服用游戏资源解析标题和描述，再在中心选 `minecraft_events.player.advancement.challenge` 并代入姓名、标题、描述。Discord 分支用该文案发送；若启用了跨服，中心还会按 `minecraft_relay` 生成 Minecraft 正文片段，再放进 `minecraft_display.system_message`。即使 Discord 频道空白，另一分支仍可生成跨服提示。**改变 `system_message` 只能改变包裹层，不会改变原服已有的原版公告。**

一般系统事件在单服以 Bot 发送，在多服以子服身份的 Webhook 发送。`enable_fake_user_style` 不把每一种系统公告都变成玩家发言。中心生成的若干系统、命令输出也可携带按中心解析器得到的提及信息；`notify_on_same_server_mentions` 以及第 5 节的事件 ID、重放抑制与来源服短时票据专为普通玩家聊天设计，不能外推至全部 `MinecraftEventPacket`。

### 4.7 远服如何还原 Minecraft 组件

普通跨服消息和 Discord 入站消息主要通过 `TextSegment` 列表传输。游戏端从空根组件开始，为每段创建文字组件并按需赋予颜色、粗体、斜体、下划线、删除线、混淆样式、打开 URL 和文字悬停。每段独立构造，颜色解析失败时不赋该颜色，无法构造的 URL 点击事件会被跳过。分段只保留受支持的样式和交互，不重新签名。

`/tellraw @a` 是一个特例。它需要保留原生组件本身，而不能把某个接收者解析出的私有结果当通用消息：

1. 来源服在确认目标及内容通用后，使用 `ComponentSerialization.CODEC` 与当前游戏服注册表生成 JSON，同时保留翻译文字。注册表操作对象按服务器实例缓存；中心不需要加载 Minecraft 类。
2. 编码无结果时，中心按翻译文字构造远服系统分段。编码成功时，中心把内部占位标记放在 `system_message` 的 `{message}` 位置，随包携带原生 JSON、占位标记和供控制台显示的文字。**不要把内部标记写进自定义模板。**
3. 接收服在游戏线程按自己的注册表解码，成功后用原生组件副本替换标记，保留模板前后的片段。若两服的注册表或组件类型不一致导致目标解码失败，当前回退到已有分段；分段里可能仍含占位标记。`componentText` 供子服控制台记录时替换，游戏显示分支不保证使用这份后备文字。遇到控制台正常、游戏显示异常时，应检查两端模组、数据包和组件格式是否一致。
4. 远服将内容作为系统消息发送给执行时在线的玩家，不伪造原发送者的签名。接收服如果已更换服务器实例或 DMCC 会话，已排入游戏线程的旧 `MinecraftRelayMessageEvent` 被丢弃。该回调中，正文与提醒另行判断：到达后排队满 5 秒或连接已不再实时，不再触发附加提醒。该时限从接收服排队时起算。

### 4.8 皮肤标识与本地提醒的表现细节

- `player_textures` 的实际输入是来源服 `GameProfile` 中第一项 `textures` 属性。`SkinUtils` 解码 Base64 JSON，取 `textures.SKIN.url` 并去掉 `http://textures.minecraft.net/texture/` 或 HTTPS 同路径的前缀。没有皮肤、格式异常、其他域名等情形，玩家来源回退为 `getName()` 的文字；非玩家命令来源为空。头像服务只收到代入后的地址，签名属性、图片和 Base64 数据不随模板提交。
- 纹理缓存以 UUID 和属性值共同为键，同一玩家改变纹理后可命中新值；达到 512 项时整表清理再写入。不要求客户端安装皮肤模组，但若改动只存在于玩家本地，服务器就没有相应纹理信息可用。
- DMCC 提及提示由金色粗体文字和单独的声音包组成。`action_bar` 使用动作栏，`chat` 发送系统提示，其余值（含空样式）回退到标题；标题动画参数依次为淡入 10、停留 70、淡出 20 tick，不主动发送新的副标题。声音使用玩家所在位置的 `NOTE_BLOCK_PLING`、`MASTER` 声源、音量 `1.0`、音高 `2.0`。客户端本地音量和 UI 设置仍可能让用户听不到或看不到提示。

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

这里的“投递”是服务器已调用对应连接发送方法，无法证明玩家客户端显示或 Discord 送达。聊天可信状态、是否有签名、一个 `void` 方法返回或某个事件回调达到末端，都不足以单独证明公开。

<a id="05-preferences"></a>
### 5.3 有人屏蔽发言者时，还要转发吗？

如果 Bob 屏蔽了 Alice，聊天模组可能在广播前把 Bob 从收件名单中移除。DMCC 默认不向 Discord 或其他服转发这条消息，因为单看名单无法知道 Bob 为什么被移除。只有确认这种删人**完全出于接收者个人的忽略或静音设置**，才将 `broadcasts.forward_chat_when_sender_is_ignored` 设为 `true`。独立中心的设置适用于所有子服。

| 场景 | `false` | `true`，且部署符合声明 |
|---|---|---|
| 标准广播遍历所有在线玩家，Bob 在原版设置中关闭普通聊天 | 仍按原版可见性处理，不补响给 Bob | 相同 |
| 玩家列表在遍历前移除了忽略 Alice 的 Bob，其他接收者正常 | 无法确定缩减原因，保守不外发 | 允许 Alice 的公开消息继续桥接，但不补发给 Bob |
| 审核明确拒绝、掩码非空、自定义频道分流、正常遍历中应发未发 | 不外发 | 仍不外发 |
| 另一模组直接在标准循环中按管理员权限、阵营、距离、世界删人 | 不要开启此声明 | **不满足使用前提，有扩大受众风险** |

如果某个服把频道权限筛选和个人偏好放在同一个原版列表修改点，仅观察原版数据可能无法区分。即使在线玩家恰好都是管理员，收件人名单也可能与真正的全服消息相同。先确认自定义频道是否在标准广播之外分流；不能确认时保持默认。对极其敏感的环境，在完成实际审核和范围验证前应停用对应公共路由。DMCC 不读取特定模组的内部频道或权限状态。

### 5.4 来源服边界

原版消息的 `signedBody`、签名链和过滤结果属于本服。获准外发的是进入标准广播且通过复核的 `decoratedContent()` 文字快照；签名原文、整行模板和 DMCC 本地增强结果都留在本服。第三方在较早阶段已经展开的别名可能进入桥接文本。普通聊天事件不携带原始消息对象供后续监听器重新解释。跨网络传输的是可移植数据，不传 Minecraft 或 JDA 对象。

<a id="05-state"></a>
### 5.5 一次发言的状态表与否决条件

这张表用于阅读 `ChatAttempt` 和 `BroadcastEvidence`，仅说明内部实现。每个状态只能从规定的上一步进入。`INVALID` 为终态，即使外层方法后续正常返回，也不能重新放行；成功消费同样使本次证据不可复用。

| 状态 | 正常路径需要的证据 | 常见否决原因 |
|---|---|---|
| `FILTERED` | 过滤完成回调确实运行，最初结果为放行 | Future 已关闭、异常、过滤非空或无有效结果 |
| `ARMED` | 确认普通玩家消息，发言者 UUID 匹配，掩码仍为空 | 把解码成功当作公开、误入另一个发言者的消息 |
| `PLAYER` | 进入原版私有玩家广播的正常路径，结束再次装饰观察窗口 | 替代流程在此前退出、调用顺序不符 |
| `ROUTED` | 玩家重载确实将普通 `CHAT` 交给内部广播；登记当时的在线玩家 UUID | 拒绝或分流后只返回外层、命令来源、重复名单或消息身份不一致 |
| `LOOP` | 在该次工厂调用记录正文和用于显示的副本，遍历每个接收者；`FULL` 接收者要有对应投递证据 | 重复、名单外收件人、前一个应发未发、目标被替换、正文为空或丢失已有装饰 |
| `FINISHED` | 仍是原始广播中的消息与类型，正文未变，有可确认的发送，没有悬而未决的接收者 | 没有可确认的玩家投递，或缺少许可的名单缩减 |
| `COMPLETE` | 原版限频调用已正常经过，整个 Consumer 返回时再复核消息、连接代次和目的地 | 原始处理抛错、会话已经更换，或没有公开目标且无需来源通知 |

`roster` 是进入标准循环前的参照名单；`visited` 是实际遍历到的人；`delivered` 只记确认进入原版连接发送的玩家。`Predicate.test` 的返回值描述该接收者是否需要文本过滤，不表示允许公开。原版自己也可能对发送者应用 `filter(false)`，所以最终给某人的副本是空掩码，不能推翻最初的过滤结论。

发送时还会核对本次收件连接、消息链索引、发送者、签名与打包正文、原有可见组件，以及本轮实际送到连接的包对象。`BodyProjector.isVisible` 只能否决明显被替换或不可见的正文，不能从其他包中认定公开发言。若某一人在 `visit` 后没有关联的玩家包，个人偏好声明也不能把这次缺失当作正常跳过。反过来，未被遍历的人是否可作为个人偏好跳过，才由第 5.3 节的声明控制。

### 5.6 用一条消息检查各个输出

设 A 服玩家发送 `**集合** <t:1:T>`，B 为另一台已连接的子服。假设上游没有消费语法、正文可编辑，示例时区为 UTC、语言为 `en_GB`。每次只改变一个开关：

| 改变 | A 服普通聊天 | Discord | B 服 |
|---|---|---|---|
| 两个目标与正文解析全开 | 原有姓名外壳，粗体“集合”和 `[00:00:01]` | 保留 Discord 的 Markdown 与时间戳语法 | 单独的跨服模板及已解析正文 |
| 仅关 `minecraft_local.timestamps` | 仍显示原始时间戳标记 | 不变 | 不变 |
| 仅关 `minecraft_relay.markdown` | 不变 | 不变 | 星号按普通文字保留 |
| 仅关跨服 `player.chat` | 不变 | 不变 | 无此条 |
| 无任何公开目标 | 本地处理仍继续 | 无此条 | 无此条；若本服有合规提及请求，可独立查词 |
| 被审核否决 | 是否显示拒绝提示由审核方决定 | 无此条 | 无此条，也没有普通聊天补发 |

上表只描述 `player.chat`。若另设控制台镜像、第三方 Bot 或其他桥接插件，应在独立管线上分别核对，不能用其中一个频道的截图代替另一个。

<a id="06-format"></a>
## 6. 正文解析、模板与第三方兼容

### 6.1 四个解析方向

| `message_parsing` 子节点 | 解析输入 | 输出 | 配置位置 |
|---|---|---|---|
| `minecraft_local` | 本服已有正文组件 | 用于本服显示的组件副本 | 中心设置，子端使用只读快照 |
| `minecraft_relay` | 中心接收的公开语义文本或相关系统文案 | 跨服及中心生成的 MC 分段 | 中心 |
| `minecraft_to_discord` | 同一条获准的语义文本 | Discord 用户、角色、Emoji 等语法 | 中心 |
| `discord_to_minecraft` | Discord 消息、快照、附件和事件 | MC 分段、引用、通知 | 中心 |

`minecraft_local` 和 `minecraft_relay` 共享语法实现，六项默认均为 `true`，但各自独立读取。路由由 `broadcasts` 控制；更新提示等中心生成的 MC 内容在单服也会用到它。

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

MC 来源的解析先由 `ChatLinks` 识别 HTTP(S) 目标和 Markdown 链接范围。在这些范围内不再把路径中的 `@`、下划线、冒号别名当作另一种语法。`hyperlinks: false` 只关闭主动添加的链接效果，不取消对地址的保护。无可用主机、包含用户信息或无法确认目标的输入不添加新点击行为。此实现面向聊天，覆盖常用链接写法。

```text
输入：@TestUser https://example.invalid/@TestUser <t:1:T>
本服示意：[@TestUser] https://example.invalid/@TestUser [00:00:01]
          └─ 可识别的独立提及         └─ 路径不产生第二次提及
```

示例假设词典命中，使用 `en_GB`、UTC。实际时间由中心语言、时区及消息级时间决定。时间戳格式为 `<t:秒数>` 或 `<t:秒数:样式>`，时间单位为秒。`t/T` 为短/中时间，`d/D` 为短/长日期，`s/S` 为短日期配短/中时间，`f` 为默认长日期与短时间，`F` 为完整日期与短时间，`R` 为相对时间。相对时间是解析时的文字快照，不在聊天窗口中持续刷新。

本地不从 `getString()` 的整个结果重建模板。解析只针对可安全修改的普通文字；父级颜色、粗体等可继承。现有 click、hover、insertion、混淆样式、翻译、物品等节点不作为可任意编辑的文字。跨样式的半个 URL、半个用户名或 Emoji 不重新当作完整标记；存在歧义时保留原文。Unicode 表情优先使用 Discord 别名，再尝试 GitHub、Slack，最后保留原字符。

#### 6.2.1 MC 来源的词法处理顺序

| 步骤 | 实现与例子 | 边界 |
|---|---|---|
| 记录地址和标签区间 | `ChatLinks.scan` 在原始 UTF-16 文本中定位 HTTP(S)、`[说明](地址)`、`[说明](<地址>)`、尖括号和裸地址。分别跟踪圆括号和方括号深度，裸地址末尾的常用标点不并入目标 | 带嵌套方括号的标签不一定识别。无法解析的已识别范围可保留为不可点击文字，不把域名当作可信站点证明 |
| 寻找样式边界 | `***` 同时切换粗斜体，`**` 粗体、`*` 与 `_` 斜体、`__` 下划线、`~~` 删除线、双竖线混淆。按行处理，已开启的状态可以沿同一输入的换行延续 | 查找闭合位置时遮蔽链接和冒号别名内部字符。按分隔符惰性建立后续位置表，避免从每个字符向后反复扫描。不要假设支持入站 Discord 的代码块处理 |
| 整行修饰 | 去掉前导空白后，1–6 个 `#` 加空白和内容可使行加粗；`> ` 开头可使其着灰 | 此处只处理正文行，不改整行模板或玩家身份 |
| 处理普通片段 | 按开关处理提及 → 时间戳 → 自定义表情别名 → Unicode 表情。每次拆分复制上一步已有的样式，链接片段不再参与这些转换 | 时间戳无法转为有效时间时保留原文。用户、角色颜色或 Emoji 颜色可能覆盖较早的默认文字颜色 |
| 按目标输出 | MC 侧用 `TextSegment` 或本地组件副本表示；Discord 侧对非链接范围另做别名提及和已知自定义表情 ID 转换 | 不把本服高亮、`[@名字]`、本地化时间、物品提示或模板整行送回 Discord 重新解析 |

时间取值是自 Unix 纪元起的整数秒。相对时间按绝对秒差逐级选秒、分、时、日、30 日月、365 日年，向下取整，不按日历月或跨零点计算。`minecraft_local` 使用此次快照的语言和时区，在同一份正文计划中固定当前秒；`minecraft_relay` 使用中心的时间和语言。两边在不同时间解析，尤其是断线补发，相对时间不要求逐字一致。

#### 6.2.2 名称匹配、通知与重名

本地词典、中心提及表、Discord 原生提及有不同的数据来源。只看名字被染色，不能判断具体用户已经收到通知。

- 本服按语言无关的小写键尝试最长匹配，别名最多 100 个 UTF-16 单元；可显示已核准的大小写与颜色，但没有 UUID 或提及授权。多个目标共用同名别名时，显示目录把它标为歧义，不随意选人。
- 中心发现候选时才建立本次解析用的表。先复制绑定名称，再取 JDA 缓存的用户名、成员有效名称和角色名；相同小写键由先登记的目标保留，`everyone` 与 `here` 保留为群体语法。查询按首字符分组、长度从长到短试匹配。中心的名称集合可能跨多个 Discord 服务器，**不能以本地目录的去重规则推断中心消歧**；同名时优先调整命名，别把昵称作为权限凭证。
- 普通提及右侧紧接字母、数字或 `_` 时不截短匹配；`x@TestUser` 不触发提及。通知从未套本地样式的语义文本收集，额外排除直接跟在 `@`、`<`、反斜线或 `/` 后的 `@` 等情况。角色只在实际命中时展开，用户与角色的 UUID 用集合合并。角色、成员或缓存变化会影响解析结果。
- 只有通知而没有公共目标时，已知别名允许包含空格；未知形式仅尝试 1–32 个 ASCII 字母、数字或下划线组成的单词。中心逐个检查完整词条，不把相邻单词拼成另一个用户；因输入、数量或词典限制可能不响，不能据此推断聊天被拒绝。
- Discord 自定义表情命中后可转为 `<:name:id>` 或 `<a:name:id>`；普通 jemoji 别名能在 MC 中着色，不表示中心必然拥有对应的 Discord 自定义表情。`custom_emojis` 与 `unicode_emojis` 分开，样式开关不反向禁止其他模组先展开表情。

### 6.3 两种本地展示路径

1. **原版正文副本。** 在 `PlayerList` 内部创建 `OutgoingChatMessage` 的特定调用上修改用于显示的入参，使用 `withUnsignedContent` 保留原有签名字段和掩码。不会全局修改工厂，否则第三方自己第二次构造整行时可能重复解析。
2. **观察第三方再次装饰。** 在普通聊天过滤后的有限范围观察继承装饰器结果，不修改它。若模板已经完成，按非空 `ComponentContents` 的对象身份追踪普通文字，编码前只对可信的显示副本做局部替换。浅复制可以保留内部载荷身份，重新解析同文通常不会。只有模板的可见槽与旁白槽、发言者证据、完整唯一的正文序列和行尾位置均符合要求才修改。逐人禁色时不在此路径重新加色。
3. **无法定位时。** 多次重算、丢失引用、重复使用、尾随模板文字、复杂交互、深度或大小超过预算等情况，保持原有显示。是否可以外发另有可见性检查；有些特殊布局即使肉眼看似公开也可能被保守拒绝。不会退回“先取消，再由中心补整行”。

当前 `BodyLayout` 对单次检查设有 256 个节点、20 层、4,096 个文字单元的预算；编辑结果另限制 512 个片段、16,384 个文字单元。这些预算限制组件处理开销，平台自身另有消息长度限制。

#### 为什么必须在编码之前处理

一个文字节点可以由外层 `MutableComponent`、内部内容载荷、样式与兄弟节点组成。26.4.1 中 `copy()` 可换一个外层对象和兄弟列表，同时保留原有内容对象。DMCC 记录非空载荷的对象身份，同文的两个不同对象仍按不同片段处理。这使同文前缀和正文能够区分；一旦被重新编码、展平或重新创建载荷，就不能依此找回原位置。`EMPTY` 可能被共享，不能单独当标识。

第三方准备整行时，第二次装饰的结果被只读观察，不在其返回前改写。若执行了多次装饰，本次不选择“第一条同文”。最终的 `ChatType.Bound` 可能把整行放在 `SENDER` 槽而非 `CONTENT` 槽：`%s`、`%1$s` 选第一个实际参数，`%2$s` 选第二个，不能仅按参数总数判断。当前实现只在显示和旁白都以单一发送者槽呈现、没有额外目标、能在正文之前确认真实姓名载荷或对应玩家实体、完整正文位于末尾且锁定状态一致时修改该副本。关闭颜色的接收者在此路径直接保留其原有模板。

判断“能否编辑”比“是否仍能看见已核准的正文”更严格。原版 `CHAT` 按整篇正文核对，已格式化的单槽形式允许完整连续片段和单纯重新着色；不能把名称或悬停里碰巧出现的字符串当作正文。非空翻译节点可以按同键、同回退及有限的简单参数核对等价性，但不会把翻译参数当普通文字逐项改写。

**重复正文与正文在前。** 对已经关联的玩家投递，如果显示和旁白都用单一发送者槽、没有额外目标，DMCC 还会核对本次唯一一次再次装饰的结果。即使关闭本服解析，仍可用该结果核对可见性。只有它与获准正文一致、模板保留完整的正文载荷和独立发言者证据时，才额外识别以下布局：

- 姓名在前，正文载荷按原顺序完整重复，最后一份在行尾，例如 `<姓名> 正文 / 正文`。一条玩家输入只提交一次，不按模板重复次数提交。
- 正文从首个非空节点开始，姓名收尾，例如 `正文 [SC] <姓名>`。姓名后可有空白或闭合符号，不能再跟另一段消息。

这两种布局只做可见性核对，不在原模板上强行增强；审核、受众、过滤和投递检查仍须全部通过。载荷只有部分重复、被重新创建、再次装饰有歧义或动态坐标重算结果变化时，游戏里可见也可能不转发。不能从任意第三方模板反推公开权限。

### 6.4 安装其他聊天模组时

| 处理行为 / 验收对象 | DMCC 的预期配合 | 必须单独确认 |
|---|---|---|
| Beautified Chat [Server] | 请保留 BCS 的 `sendAsPlayerChat=true`（默认值）。时间、姓名和正文仍由它拼装，`overwriteOtherModColours` 可按需设置，强制颜色会覆盖 DMCC 颜色 | 设为 `false` 后改用系统消息，本服仍可能有正文增强，但没有可确认的玩家投递，不通过普通聊天路径转发到 Discord 或其他游戏服。DMCC 不自动修改 BCS 配置 |
| Styled Chat | 建议姓名在前、正文唯一且在行尾，可保留原有别名，并投影未被上游消费的正文能力 | 重复、正文在前或有尾缀时可能只转发而不增强，见上节。关闭颜色偏好相关装饰、缓存命中、重新生成姓名、动态坐标变化或空模板等情况仍可能退让或不外发 |
| Advanced Chat | 自行分流并取消标准路径的频道不作为全服聊天 | 个人忽略设置参考第 5.3 节；不映射管理员频道或 Socialspy |
| Vanish | 尊重实际拒绝，不把“隐身”自行等同于禁止发言 | 关闭自身禁止聊天后，其他模组仍可能拒绝；模拟进退服是另一条路径 |
| BanHammer | 在收包或允许广播阶段被拒绝的普通发言不应成为公开事件 | 必须测试禁言生效、解除后恢复以及断线不补发被拒内容 |

以上按行为说明兼容目标，实际效果仍需按部署版本验证。DMCC 不使用它们的类、缓存、配置或事件接口。两个排版模组分别验收，不要求它们相互套两层模板。上游已消费的 Markdown、Emoji 或占位符不会自动复原；两家语法有重叠时，由服主选择保留哪一项本地转换。

### 6.5 Discord 富内容入站

除上表外，`discord_to_minecraft` 还提供 `attachments`、`stickers`、`embeds`、`components`、`ansi_code_blocks`、`polls`。可把附件与其他富内容转为 MC 可读的标签、链接或提示，不会直接在原版聊天中播放视频、渲染 Discord 按钮或运行其交互。剧透以混淆及提示等方式表达，内容仍可见。

超过 6 行时先保留前 5 行并加一行 `...`；含宽字符时主消息与引用的长度预算分别是 200、20，否则为 400、40。引用只预览一行。多行主消息可显示 `|` 和换行。附件与附加文案独立处理，不应把屏幕折行数当成桥接次数。

### 6.6 Discord 入站的处理顺序与截断边界

`broadcasts.discord_to_minecraft.*` 决定是否转发某类事件，`message_parsing.discord_to_minecraft.*` 决定如何表示其中的内容。两个层次不能互换。以普通新消息为例：

```text
DiscordEventHandler.onMessageReceived
  → 排除自身的新消息；系统消息、Webhook 不作为普通新发言转发
  → 检查两个控制台入口；已消费的命令不再走普通聊天
  → 检查 chat 开关、当前 JDA 实例和绑定频道 ID
  → 普通消息：正文 + 可选回复预览；转发消息：第一份快照预览 + 转发提示
  → 从这条 Discord 消息自身的提及元数据计算通知
  → DiscordRelayPacket(CHAT) → 所有连接中的 DMCC Client
  → 游戏线程：引用行 → 主行 → 可选提及提醒
```

这里不按子服的角色、距离或第三方频道划分受众。中心和多服子端还会记录渲染后片段的纯文字形式；混淆显示并不会让日志里的文字消失。若内容不应被每个连接的游戏服看到，不能把它所在的 Discord 频道作为公共聊天来源。

长度限制作用于**待解析的 Discord 原始正文**，与游戏窗口宽度、渲染后的总字符数无关。`truncateMainRaw`、`truncateReplyRaw` 和 `enforceSingleLine` 的顺序会影响实际结果：

| 阶段 | 实际规则 | 容易误判的地方 |
|---|---|---|
| 主消息行数 | 按换行符分割，保留尾部空行；不超过 6 行时不动，超过时只留前 5 行，第 6 行为 `...` | 聊天窗口自动折行不参与计数 |
| 主消息长度 | 行数处理后再截取前 200 或 400 个 UTF-16 单元，截断时另加 `...` | 预算由**原输入**判断，后面被截掉的宽字符也可能使整条采用较短预算 |
| 引用预览 | 在首个换行与 20/40 单元中取较早位置，必要时追加 `...`；首字符为换行时使用 `...` | 解析后若生成额外换行，只保留首行并添加省略号，不展开整个对话链 |
| 多行外观 | 普通主消息截断后仍含换行，才在 `{message}` 处插入 `\|` 标志并将正文移至下一行 | 编辑后的内容使用 `edited_message`，不会额外套用这一步 |
| 富内容 | 正文截断和解析以后才追加附件、贴纸等；引用还会执行单行约束 | 最终文本可长于上述预算；截断可能切开一段 Markdown，未闭合标记不一定能还原 |

只要输入含汉字、平假名、片假名、韩文，或落在半角/全角形式、CJK 符号和标点区块，就采用 200/20 的较短预算。判断按 Unicode 码点进行，而长度和截取位置按 Java 字符串计算。截取会避免把高代理项单独留在末尾，不保证保留每一组由多个码点构成的字形。

### 6.7 Discord 文字、代码和样式的组合

入站解析的 12 个开关在单服和独立中心的默认模板中均开启。下列规则描述 `DiscordMessageParser`；MC 输入的链接处理另见第 6.2 节。

| 输入或配置 | Minecraft 表示与限制 |
|---|---|
| `markdown` | 识别成对的 `***`、`**`、`*`、`_`、`__`、`~~` 和双竖线。支持递归嵌套；反斜线可转义下一字符。按行识别标题和引用：标题行加粗，引用行灰色，原前导标记仍在 |
| 行内代码 | 成对的单反引号转换为方括号包裹的文字，例如 `` `list` `` → `[list]`。普通围栏代码块显示 `<code lang=[java]>`、缩进正文和 `</code>`；只显示文字，不执行代码 |
| `ansi_code_blocks` | **还要求 `markdown: true`**。语言名为 `ansi` 的围栏块可解释真实 ANSI SGR 控制序列，支持 0 重置，1/3/4/9 加粗、斜体、下划线、删除线，以及 30–37 的前景色映射。不支持的参数不会产生相应样式。关闭 ANSI 但保留 Markdown 时走普通代码块 |
| `mentions` | 用户 `<@ID>`、`<@!ID>` → `[@显示名]`，角色 `<@&ID>` → `[@角色名]`，频道 `<#ID>` → `[#频道名]`。用户优先用该服务器内的有效显示名，成员不可用时用用户名；无法从消息提及对象匹配时可保留数字 ID。角色和成员用可取到的主色，频道用黄色 |
| 群体语法与剧透 | 只有 Discord 消息的提及元数据标记了群体提及时，才将对应 `@everyone`、`@here` 作为群体显示标记。即使关闭 Markdown，开启 `mentions` 后仍对用双竖线完整包裹的提及有专门处理；不要依赖关闭 Markdown 来关闭提醒 |
| `timestamps`、`hyperlinks` | 时间格式见第 6.2 节，解析失败保留原标记。Markdown 链接先于裸链接，链接段带蓝色、下划线、目标和悬停提示。已成为链接的片段不再继续拆表情 |
| `custom_emojis` | 静态 `<:name:ID>` 和动态 `<a:name:ID>` 都显示为黄色 `:name:`，不播放动画；jemoji 认识的 Discord 别名也可着色。未识别的 `:word:` 保留原文 |
| `unicode_emojis` | 独立于自定义表情开关，按最长序列查找；可连同肤色和组合符一起转换，未识别部分仍为普通文字 |

Markdown 开启时先拆围栏和行内样式，再在分段中处理用户、角色、频道、群体、时间、链接及表情；关闭时先收集提及和时间戳的字符区间，按起点排序并跳过重叠项，再做链接与表情处理。代码块经过样式阶段后仍可能进入后续转换，不能把代码或剧透当作“原样透传、禁止识别提及”的开关。若只想禁止声音和标题，改第 7.4 节的通知总开关。

### 6.8 附件、贴纸、嵌入、组件与投票

普通 Discord 消息按“正文 → 附件 → 贴纸 → 嵌入 → 交互组件 → 投票”的顺序追加内容，已有内容与后续标签之间用空格分隔。没有正文也可以只显示附件等标签；若关闭全部对应开关，普通模板可能只剩发言者和前缀。

| 配置键 | 展示示例 | 提取和交互规则 |
|---|---|---|
| `attachments` | `<attachment type=[image] name=[map.png]>` | 类型依次判断为 `image`、`video` 或 `file`。标签各部分均链接到附件 URL。Discord 标为剧透或文件名以 `SPOILER_` 开头时，只混淆文件名，悬停可看原名 |
| `stickers` | `<sticker name=[Wave]>` | 黄色名称标签，不下载或播放贴纸 |
| `embeds` | `<embed title=[公告]>` | 优先取标题；没有标题时用描述前 50 个 UTF-16 单元，过长另加 `...`。有 URL 的标签可点击，无 URL 时为黄色。若正文中的剧透内容去除部分格式字符后等于该 URL，标题也可混淆；不展开完整字段列表 |
| `components` | `<components>` | 一条消息存在交互组件时追加一个标记，不复制按钮动作、选项或应用交互 |
| `polls` | `<poll question=[何时开服？]>` | 只展示问题，不列参与者、候选项、票数，不提供投票入口；转发快照路径不附加该标签 |

附件和带 URL 的嵌入标签自行建立点击事件，不依赖正文的 `hyperlinks` 开关。若要隐藏附件或嵌入链接，应分别关闭 `attachments` 或 `embeds`。同一网页可能同时出现正文链接和 Discord 生成的嵌入标签，请区分正文与嵌入内容。

### 6.9 回复、转发、表态、编辑和删除的上下文

Minecraft 侧按事件**追加**提示，不会改写或撤回已显示的历史聊天。下表中的模板键除主行外都位于 `custom_messages/<语言>.yml` 的 `discord_to_minecraft` 下。

| 事件 | 优先读取的数据 | 游戏内顺序与缺失回退 |
|---|---|---|
| 普通回复 | 事件携带的被回复消息；没有时按被引用消息 ID 查本地缓存 | `response` → `minecraft_display.user_message`。没有可用上下文仍显示当前主行，不为这次缓存未命中额外请求历史消息 |
| Discord 原生转发 | 消息引用类型为 `FORWARD` 时使用第一份快照 | 快照经 `response` 显示，作者位使用本地化的“已转发”标记和灰色，再输出 `forwarded` 标明实际转发者。快照缺失或无可显示片段仍可发转发提示，不推测原作者 |
| 新增表态 | 需要事件中有成员；向 Discord 异步取目标消息，回调时复核 JDA 会话及频道 | 成功：`response` → `reaction`；取不到目标时仍发 `reaction`。Unicode 使用偏好别名，自定义表态用 `:name:`，不走普通正文的表情开关；移除表态没有对应的桥接事件 |
| 编辑 | 以消息 ID 查旧缓存；系统消息和机器人自身的更新跳过 | 命中且原始文字未变时跳过，包括只改元数据的情况。否则依次显示可用的旧 `response`、`edit`、`edited_message`，然后缓存新版。旧缓存缺失不会阻止显示新内容 |
| 删除 | 从缓存取出并移除该 ID | 命中时显示旧 `response` → `delete`，名称是**被删消息的作者**，不能据此判断谁执行了删除；命中系统消息时忽略。未命中时只有“未知用户”的删除提示 |

缓存是每个 `DiscordEventHandler` 持有的同步访问顺序 LRU，容量 200，按消息 ID 存作者名、角色色、原文字、预先渲染的单行引用片段及系统消息标志。访问会更新顺序，没有固定时间有效期，也没有跨重载持久化。普通新消息通过路由后缓存；部分系统消息、Webhook 或已由控制台逻辑消费的消息也可能在**绑定聊天频道内**被缓存，这不意味着曾向 Minecraft 发送过普通主行。没有完整消息上下文时优先复用已渲染片段；只能用缓存原文或转发快照重建时，不具备相同的服务器成员上下文，提及可能保持原始语法。

**示例：** `chat: false`、`edit: true`、`delete: true` 不代表该频道完全静默。普通新消息可以不显示，编辑仍可能发出提示和新正文；缓存未命中的删除也可能显示未知用户提示。若要停用普通消息和互动，应同时检查 `chat`、`reaction`、`edit`、`delete`。斜杠命令播报由 `command` 另行控制，控制台输入也有独立开关。只有 `CHAT` 分支把提及通知元数据交给游戏端；引用预览不会再单独计算一遍通知，编辑、删除和表态也不会按普通新消息再提醒一次。

<a id="07-link"></a>
## 7. 账号绑定、提及、角色色与昵称

### 7.1 数据归属与验证码

绑定以 Minecraft UUID 和 Discord 用户 ID 为准，显示名只用于展示和检索。一个 Minecraft UUID 最多属于一个 Discord 账号；一个 Discord 账号可以关联的游戏账号数量由 `account_linking.max_minecraft_accounts_per_discord_user` 限制，默认 `1`，`0` 表示不限制。中心在磁盘保存绑定记录并维护 UUID 反向索引。不要把服务器上的绑定记录当作可公开的示例配置。

1. 玩家在游戏内执行 `/dmcc link`，子端把**当前玩家**的 UUID 和名称交给中心；不接受由 Discord 用户自行填写另一个游戏名完成绑定。
2. 未绑定玩家取得 6 位一次性验证码，有效期 5 分钟，字符集合不含 `I`、`O`、`0`、`1`。未过期时再次请求沿用同一码并刷新有效期；中心重启或重载会清空待验证状态。
3. 在 Discord 使用 `/link` 的 `code` 选项提交。中心先消费验证码，再检查 UUID 和账号上限；如果因上限失败，处理完账号关系后请重新取码。不要在公共聊天、工单或截图中发送验证码。
4. 成功后中心保存关系、触发相应同步并广播绑定状态，已冻结的在线角色可以解除限制。已经绑定的玩家主动使用 `/dmcc link` 可查看状态；Discord 使用 `/link` 而不填验证码也可查询自己的绑定。
5. `/dmcc unlink` 针对当前游戏账号；Discord `/unlink` 解除调用者的所有关联账号。`/links` 是管理查询，查本人状态请用 `/link`。Discord 的命令回复和可选的命令播报不应当作私密通信。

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
| `freeze`（默认） | 入服后限制移动、攻击、放置、物品栏和载具等交互，保留聊天、命令和绑定入口 | 通过服务器纠正移动，可能表现为回弹，游戏模式不变。冻结期间的保护在解除或退出时恢复 |
| `kick` | 登录阶段拒绝未绑定者，并在断开提示中说明如何绑定 | 先尊重原版封禁、白名单和满员判断；未实际进服就没有正常的加入、离开事件 |

`LoginGate` 在后续 tick 检查结果，不在服务端主线程阻塞等网络。没有子端实例时立即放行；已有实例但断线时可能要等约 5 秒才放行。中心失联不会自动解冻已被冻结的玩家。**需要严格准入时仍要使用服务器自身的白名单和访问控制。** 在线解绑不会追溯冻结或踢出，下一次进服重新判断。绑定门禁的故障放行与聊天公开资格不明时不外发是两项不同策略。

### 7.3 本服只读快照

`RenderProfiles` 启动时先发布静态开关、语言、中心 JVM 默认时区和链接提示。若本地启用了提及或自定义表情，后台立即尝试构建显示词典，此后每轮结束约 30 秒后刷新；即使内容不变也发送新的快照。子端只读取一次性发布的不可变数据，不在玩家发言时向中心、Mojang 或 Discord 请求解析。

- 只考虑普通玩家聊天频道所属服务器中已有绑定、当前缓存命中且可见该频道的成员。别名显示其自身的原有大小写和颜色，不下发玩家 UUID、Discord ID、完整成员表、角色成员表或游戏名到 Discord 名的绑定映射。
- 角色限定为可提及、非托管、非公共默认角色且可访问频道；表情限定为可用、非托管且无角色限制。重名别名不猜。别名和 Emoji 名各最多 512 个，还受序列化体积预算限制，不保证收录全部成员或表情。
- 关闭普通玩家聊天外发、未配置唯一可写频道、缓存未热或刷新失败时使用静态解析设置。断连立即移除动态目录；连续 90 秒无有效刷新也不再使用旧词典。已知的静态规则仍可生效。中心重建后重新下发，快照更新本身不等同于换连接。
- 词典只供显示。真实提及 ID、角色成员和通知 UUID 在中心按需解析，使用成员缓存和已保存的绑定名称；未命中不会为了这一条普通发言同步检索历史玩家名。因缓存、重名和上限，本地提及高亮可能比中心可解析的范围小。

### 7.4 提及显示和提醒

| 配置 | 默认 | 直接决定的效果 |
|---|---:|---|
| `message_parsing.minecraft_local.mentions` | `true` | 来源服正文中的提及视觉增强 |
| `message_parsing.minecraft_relay.mentions` | `true` | 中心生成的 MC 提及分段及普通跨服提及提醒资格 |
| `message_parsing.minecraft_to_discord.mentions` | `true` | 是否主动把可识别的别名转成 Discord 提及标记 |
| `account_linking.mention_notifications.enable` | `true` | DMCC 提及提醒总开关 |
| `account_linking.mention_notifications.notify_on_same_server_mentions` | `true` | 被同服玩家在普通聊天中 @ 时是否收到提醒，需同时开启总开关 |
| `account_linking.mention_notifications.style` | `title` | `title` 标题、`action_bar` 动作栏或 `chat` 系统提示，附带声音 |
| `account_linking.use_discord_role_color_for_mc_chats` | `true` | 中心为 MC 消息构造姓名片段时是否使用绑定角色颜色，不修改来源服原生姓名 |

Alice 和 Bob 同服时，Alice 在普通聊天里发 `@Bob`，符合接收条件的 Bob 默认会看到标题并听到提示音。个人和角色提醒依赖被提及者的绑定 UUID；仅有同名的在线玩家不会收到个人提醒。`@everyone`、`@here` 可以通知未绑定的接收者，本服仍受下面的可见性检查限制。只关闭 `notify_on_same_server_mentions`，Bob 仍可收到来自 Discord 和其他服的提醒；关闭 `enable` 才会停用全部游戏内提及提醒。两项都不影响正文高亮或 Discord 自身的通知。

**来源服提醒流程：**

1. 普通玩家广播确认后，来源服以新事件 ID 留下本轮实际观察到的玩家连接集合及中心连接代次。仅短时保留，最多 256 张票据。
2. 有公开目标时利用该次已批准的正文解析通知；没有 Discord 和跨服目标、只开启本服通知时，只实时提交可能的提及词条和显示名，不发送整句、皮肤或在线名单。此类 `MentionLookup` 不进入补发队列。正文超过 4,096 个 UTF-16 单元不做此类提取；词条最多 32 个，已知别名最长 100 个单元，未知只尝试受限的单词形式。
3. 中心将账号和角色展开为去重 UUID 集合，或返回群体标志。一次性 `SourceMentionNotice` 不包含普通聊天行，也不由空白系统消息模拟。
4. 来源服在游戏线程复核中心连接代次、票据、原游戏连接、玩家未断开和 `FULL` 聊天可见性。处理时只取提及目标与原接收会话的交集；`@everyone` / `@here` 也不绕过此集合。超出 5 秒、重复、断线换代或重放都不补响。

Discord 入站通知采用 Discord 消息本身的用户、角色和群体提及信息；角色展开受 JDA 成员缓存影响。远服和 Discord 入站沿各自的系统消息投递路径处理，不会在远服自动重建第三方频道、忽略名单或 Socialspy 规则。若某一条消息本不允许跨服，不能靠接收端隐藏来补救。

### 7.5 昵称同步

`account_linking.nickname_sync.enable` 默认关闭。开启后，中心会按模板管理绑定成员的昵称，并尝试清除未绑定成员的昵称。`{player_name}`、`{effective_name}` 用于选中的游戏名，`{discord_name}` 为 Discord 用户名。多账号时关注最近的绑定记录和游戏内名称更新。结果会清理换行、控制字符并按 Discord 昵称上限截断。

启动和中心重载会全量扫描，成员加入、资料变化、绑定变更还会触发相应的同步；每 5 分钟只复查已绑定用户。开启后 JDA 会请求完整成员分块，较大 Discord 服务器可能需要更长启动时间。检查管理昵称权限、机器人角色层级、服务器所有者和机器人账号限制。**该选项会改变真实 Discord 昵称。**

### 7.6 自动检查、主动取码和状态推送的区别

同一个玩家可能先后看到登录断开提示、入服系统消息和手动查询结果。排查时先确认是谁发起了请求，以及当时是否已有游戏中的 `ServerPlayer`。`CommandPackets.Link.RequestPacket` 含 UUID、游戏名和 `joinCheck`；中心据此选择回应方式，不用扫描聊天或从显示名反查身份。

| 入口 | 中心消费的状态 | 玩家看到或收到的结果 |
|---|---|---|
| `kick` 登录预检 | 先检查原版是否允许登录；若允许，按 UUID 等待中心答复 | 已绑定继续登录；未绑定时带码断开。此时还没有游戏世界中的角色，答复由 `LoginGate` 优先接收 |
| 游戏服实际加入 | `PlayerJoin` 先做状态修复、投递加入事件，再发 `joinCheck=true` 的绑定查询 | 已绑定时不打扰；未绑定且开启提醒才发码。选择 `freeze` 时同时冻结。关闭强制绑定不表示停止同步已知玩家名 |
| 玩家主动 `/dmcc link` | `joinCheck=false`，即使未启用入服提醒也可以请求 | 已绑定时显示 Discord 名称和 `/dmcc unlink` 建议；否则给出当前验证码。手动请求不会让已在线的玩家新进入冻结状态 |
| Discord `/link`，未填 `code` | 按命令调用者的 Discord ID 查本人名下的游戏账号 | 列出数量及名称，未绑定时给出相应提示；不消费验证码 |
| Discord `/link`，已填 `code` | 先消费有效验证码，再校验 UUID 是否已有归属、该 Discord 用户是否已达上限 | 成功后请求写盘、触发 OP 和昵称同步，并向已连接的各游戏服推送该 UUID 已绑定；失败时按原因提示，不会自动改绑原归属 |
| 手动解绑 | 游戏内按本人的 UUID，Discord 按调用者 ID | 游戏内只移除一个角色，Discord 移除本人全部关联。只有实际移除了关系才触发相应同步；不追溯已完成的入服判断 |

**验证码的生命周期。** `VerificationCodeManager` 只在中心内存中保存“验证码 → UUID、请求时玩家名、到期毫秒”和“UUID → 验证码”两张表。生成、刷新、消费和清理共用一把锁，避免同一码被两个请求同时消费。请求或消费时顺手清除过期记录；消费按 `Locale.ROOT` 转大写，英文字母不区分大小写。刷新会更新记录中的游戏名。Discord 回复“无效”可能是输入错误、已过期、已使用或中心已经重载；若刚刚收到“已达上限”，解决上限问题后也需重新取码。

**交互提示。** 游戏内未绑定消息中的 Discord 命令按钮使用 `CopyToClipboard` 复制命令文本，`/dmcc link` 和 `/dmcc unlink` 使用 `SuggestCommand` 填入游戏输入框，需手动执行。Discord 命令回复和管理员 `/links` 查询都可能显示身份信息；实际启用前审查命令播报、日志与频道权限。管理查询按 Discord 用户分组，含 Discord 名称与 ID、游戏名与 UUID、按中心 JVM 时区格式化的绑定时间，末尾分别统计绑定数和 Discord 账号数。

### 7.7 绑定文件的内容、持久化和备份

`config/discord_mc_chat/account_linking/links.json` 是中心维护的**业务数据**。以下只有虚构标识，展示结构而非导入模板：

```json
{
  "100000000000000001": [
    {
      "minecraftUuid": "00000000-0000-4000-8000-000000000001",
      "playerName": "ExamplePlayer",
      "linkedAt": 1700000000000
    }
  ]
}
```

- 根对象键为 Discord ID 字符串，值为关联记录数组。`linkedAt` 是创建绑定的 Unix 时间戳，单位为**毫秒**，与聊天标签 `<t:秒数>` 不同。Discord 名称不作为持久键。玩家改名后，中心在后续绑定查询中更新 `playerName`，但保留 `linkedAt`，不把更名视为重新绑定。
- 中心在 Discord 启动前加载绑定表。只有文件不存在才新建空表。零字节、无效 JSON、重复归属、损坏数据等会中止初始化，防止误用空表同步昵称或覆盖旧数据。缺少 `playerName` 时可从旧 `offlinePlayerName` 补入，下一次写入统一使用 `playerName`。回滚前另存新增绑定。
- 一次变更同时更新内存中的两套索引。`getAllLinks()` 提供不可变快照。后台写入器合并相邻变更，锁内复制待写数据，锁外写入同目录临时文件，再原子替换正式文件。命令成功表示内存中的绑定关系已更新，磁盘写入可能仍在进行。
- 写入失败时保留待保存状态，运行中约 5 秒后重试。正常重载或停机先停写入队列，等待当前写入结束，再尝试刷新未保存版本；失败会记录错误。文件系统需支持同目录原子替换。没有待写修改时，重载会读取手动编辑后的文件。出现失败提示请先核查工作目录、文件权限、可用空间和备份，勿直接强杀进程。

**备份建议：** 在中心正常退出后备份绑定文件、对应配置和原版 OP 列表，限制读写权限。需要人工修复时核对每个 UUID 只出现一次、`linkedAt` 单位正确、名字属于该 UUID。不要让两个中心同时写同一路径；运行中手改可能被下一次异步写出覆盖。恢复后在管理员可见环境抽查绑定总数、一个多账号用户及一个已更名角色，再启用有写权限的同步功能。

### 7.8 登录门禁与冻结的实现边界

`kick` 在原版登录完成前生效，`freeze` 在玩家入服后按查询结果生效。

**登录中的 `kick`：** `MixinServerLoginPacketListenerImpl` 在 `verifyLoginAndFinishConnectionSetup` 前检查。若 `canPlayerLogin` 已有拒绝理由，交还原版处理。否则首次检查在中心客户端存在时记录待答复的连接和开始时间；未完成时仅暂缓本次登录步骤，下一 tick 再判断，并非阻塞游戏线程。没有客户端实例时直接放行；已有实例但断线、无回应等情况可能等到约 5 秒超时才放行。进入拒绝分支后，连接关闭前不会每 tick 重发一份请求。已通过预检的玩家实际进服后仍有正常加入事件和绑定状态查询。

**已入服的 `freeze`：**

- 保存当前维度、坐标、朝向以及原永久无敌标志，启用临时保护；同维度再次冻结不重置锚点。再次冻结时若维度已变，会重建位置锚点并保留原无敌状态。不会切换生存、创造或旁观模式。
- 抛弃受限移动包，在同维度收到移动时最多每秒纠正一次位置及朝向，所以短暂移动后被拉回是预期现象。物品使用、攻击、放置、方块交互、选中物品、容器点击、配方、载具、划船、玩家输入等也有对应拦截。客户端的短暂动作不代表服务端接受了该操作。
- 聊天、求助和命令入口仍可用，权限照常检查；第三方命令仍需独立授权。中心不响应时不会冻结新玩家；**断线不会自动解冻**。若绑定成功时未收到状态推送，先确认中心已连通和绑定状态，再重新进服复查。
- 成功绑定推送只解除当前在线且确实被冻结的对应 UUID。解除或离服时按锚点恢复原无敌标志，游戏服停止时清空内存记录。`repairOnJoin` 还会清除玩家数据中残留的永久无敌标志；这也可能影响其他模组有意设置的状态，依赖同一标志的服务器需额外验证。

### 7.9 昵称的选取顺序、作用范围与失败处理

昵称同步按 Bot 所在的 Discord 服务器逐个处理，**不限于绑定了 `discord.chat_channel` 的那一个服务器**。开启前应确认 Bot 在其他社区中的角色层级和管理范围。仅关闭这项功能会停止后续自动修改，不会自动还原过去已写入的昵称。

| 时机 | 处理对象 | 关键区别 |
|---|---|---|
| 启动、中心重载 | 所在各 Discord 服务器中可处理的缓存成员，包括未绑定者 | 缓存明显不足时请求加载成员，单次加载超时 60 秒；加载后仍不完整会告警。不要把扫描统计中的“已更新”当作每次异步写入都已获成功回执 |
| 加入 Discord 服务器 | 加入者 | 清除该服务器与该用户的不存在缓存，安排重新检查 |
| 成员更新 | 已绑定或已有昵称的成员 | 以 Discord ID 合并约 1.5 秒内的重复更新；目标相同时不再调用修改接口 |
| 成功绑定、解绑或已绑定角色进服 | 对应的 Discord 用户 | 重新计算最新可用的游戏名；仍有其他绑定时不会直接把用户当作未绑定 |
| 约每 5 分钟 | **已有绑定的 Discord 用户** | 用于修正遗漏事件和暂时失败，不定时清除未绑定成员的昵称 |

多角色按 `linkedAt` **由新到旧**尝试，不按最近上线时间排序。每个角色先取本进程已知的最新游戏名，再取文件内的 `playerName`；只有仍然缺名时才尝试 UUID 查询。离线模式常见的版本 3 UUID 不发起 Mojang 网络请求；其他查询单次上限 5 秒，失败记录约 60 秒后才重试。新角色解析失败可继续尝试较旧绑定。全部失败时跳过本次改名，不能用 UUID 或 `N/A` 覆盖现有昵称。这里的后备查询服务于账号管理，和普通聊天使用只读显示快照不同。

例如先绑定 `Alex`，再绑定 `Steve`，模板是 `+{effective_name}`。即使 `Alex` 今天又上线，也仍优先显示 `+Steve`；解除 `Steve` 的绑定后改用 `+Alex`，解除最后一个绑定才尝试清除昵称。`{effective_name}` 在**昵称模板**中与 `{player_name}` 使用同一个游戏名；`{discord_name}` 才是 Discord 用户名。控制字符被替换为空格并清理首尾空白，按 Unicode 码点截断到 JDA 的昵称长度上限；空模板或绑定用户渲染后为空时跳过，保留已有昵称。

JDA 必须处于已连接状态，Bot 具有管理昵称权限且能管理目标成员。Bot 账号跳过；服务器所有者或角色层级不允许修改时，只有确实需要写入才提示。成员优先读缓存，单人重新查询最长约 10 秒；该服务器与用户的查询失败会短暂缓存约 60 秒。同类权限和写入问题按原因与目标合并告警。昵称错误时先查绑定顺序和模板，再查权限、成员缓存与异步结果，不要用反复重载代替排查。

### 7.10 四个独立的刷新时钟

| 对象 | 何时重算 | 不应据此推断 |
|---|---|---|
| Discord 侧命令凭证 | 处理当前请求时按用户、角色、绑定和目标服计算 | 已获得游戏内真实 OP |
| 原版 OP 名单 | 启用同步后，绑定关系实际改变或某客户端连接下首次收到 `PLAYER_JOIN` 时安排全量同步 | 每次 Discord 成员更新或每 5 分钟都刷新 OP |
| Discord 昵称 | 见第 7.9 节，使用独立后台队列 | 改名成功就意味着角色、绑定或 OP 已改变 |
| 来源服显示词典 | 登录下发、后台刷新、连接变化与过期 | 某次本地高亮命中就证明允许提及、可以外发或有命令权限 |

启用真实 OP 同步前尤其要注意：中心后台任务按绑定用户解析 Discord 身份，无法解析的账号可能被略过。游戏服按**目标全集**处理结果，先排除非正等级，再移除不在目标集合内的已有 OP；因此缺失项不等于“保留原权限”。添加或更新时依赖原版 UUID 对应的名字缓存，缺失会警告并跳过该项。新旧映射相同时省去保存与刷新；有变化时尝试保存并向在线玩家重发权限级别。先保留独立管理控制台，确认绑定表和身份来源完整，再开启第 8.4 节所述的写入功能。

<a id="08-commands"></a>
## 8. 权限模型与全部命令

### 8.1 权限如何计算

`permissions.command_levels` 规定每条 DMCC 命令所需的最低等级。缺失键本来就会触发模板校验；运行时普通命令查不到阈值时按 4 处理。等级取值：`-1` 允许未绑定的 Discord 用户，`0` 是普通玩家或已获得基础映射的用户，`1`–`4` 对应原版不同管理级别。设为 `-1` 不会授予管理员身份。

`permissions.user_mappings` 和 `permissions.role_mappings` 默认均为 `[]`。模板中的注释示例不会授予权限。即使关闭真实 OP 同步，映射仍决定 Discord 用户的 DMCC 权限；未绑定且没有匹配映射的用户也能凭默认 `link: -1` 完成首次绑定。`OpLevelResolver` 按以下规则计算：

1. 查 `permissions.user_mappings`，按用户 ID 或用户名精确匹配。
2. 对当前 Discord 成员拥有的角色，查 `role_mappings`，按角色 ID 或名称精确匹配。多个匹配项，包括直接用户映射，取**最大值**，用户项不保证覆盖角色项。
3. 若目标为特定子服，每条命中的映射先取该服 `server_overrides` 中的 `op_level`；没有对应覆盖则回退到该项顶层值。中心自身的权限使用顶层值。
4. 有绑定且结果小于 0 时，至少为 0；没有绑定也没有映射时为 -1。绑定不会压低更高的管理等级。

```yaml
# standalone 主配置片段。角色 ID 用字符串，server 名要和服务器清单完全一致。
permissions:
  sync_op_level_to_minecraft: false
  role_mappings:
    - role: "123456789012345678"
      op_level: 0
      server_overrides:
        - server: "CMP"
          op_level: 2
```

以上成员在中心和无额外配置的 SMP 上为 0，在 CMP 上为 2，仍可能因其他匹配项获得更高等级。优先用稳定 ID，不依赖可重名或可修改的名称。按用户授权时用 `user_mappings` 和 `user` 字段。独立中心的每个映射都要保留 `server_overrides`，无覆盖则填 `[]`；单服不填写这个键。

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

`at` 可以是已配置且在线的子服名，或 `all_online_clients`。多服分别执行，一个子服失败不会撤销其他服的操作。委托请求有独立请求 ID，中心对每个远程执行或控制台响应最多等约 30 秒；子服部分任务使用 10 秒超时。**超时不代表命令一定没有执行**，不要直接重复有副作用的操作。`at` 同时决定补全目标与各服使用的 OP 凭证；详见第 8.8 节。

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

`permissions.sync_op_level_to_minecraft` 默认关闭。**打开后还会管理 Minecraft 实际 OP 列表。** 中心在绑定变更、相应客户端连接后的首次玩家加入等时机计算目标权限。单服通过内部事件、多服通过 `OpSyncPacket` 下发。接收端只把正等级列为目标，移除不在目标集合中的已有 OP，添加或更新可解析的账号并刷新在线玩家权限。手动授予的 OP 可能在下一次同步被回收；名字缓存缺失也可能暂时无法写入。先备份原版 OP 列表并保留独立控制台管理手段。

### 8.5 同一条指令从哪个入口执行？结果发到哪里？

先区分**调用中心上的 DMCC 命令**、**委托子服执行 DMCC 命令**、**在游戏服执行 Minecraft 指令**。例如要查看中心和所有子服的概况，用中心 `/info`；要让某台游戏服用自己的视角回答，用 `/execute at:SMP command:info`；要执行 Minecraft 自带的玩家列表命令，用 `/console at:SMP command:list`。这里的 `at:`、`command:` 表示 Discord 的选项框，独立终端则输入 `execute SMP info` 或 `console SMP list`，不写选项名。

| 入口 | 如何确定身份与目标 | 回复和限制 |
|---|---|---|
| 游戏内玩家、Minecraft 服务端控制台 | Brigadier 先检查 `/dmcc` 根节点与子节点；`MinecraftCommands` 再按命令源从 4 到 1 探测权限，无命中按 0 | 按换行拆成原版文字反馈，不向其他管理员广播该条反馈。有玩家实体才能取本人绑定码或解除自己的游戏账号 |
| Discord 斜杠命令 | `JdaCommandSender` 保留原始用户、成员与频道，先算中心等级，指定子服执行时能再按目标服解析等级 | 先延迟应答，再通过交互回复；回复可被其他人看到。多服委托可另由目标服身份的 Webhook 在调用频道返回结果 |
| 绑定到游戏服的 Discord 控制台频道 | `MessageCommandSender` 将整段文本作为 Minecraft 指令；单服按顶层等级，多服在入口已按绑定的目标服算级 | 入口反馈发到原频道；多服的远端结果再以子服身份回送，不能另选 `at` |
| 独立中心的 Discord 控制台频道 | `StandaloneConsoleCommandSender` 采用顶层映射，保留频道和等级，不带原始 Discord 身份上下文 | 用中心 Webhook 回复。`execute` / `console` 继续传这个等级，不像斜杠命令那样重新套每服覆盖。对依赖 `server_overrides` 的部署，应优先用斜杠命令，并严格限制此频道 |
| 独立中心本地终端 | 本地操作者默认等级 4，不代表某个 Discord 用户或游戏角色 | 文本逐行写日志；远程附件落入终端缓存。不能用本地终端完成需要 Discord 用户身份的绑定确认 |

`CommandLineParser` 供独立终端和中心控制台频道共用：去首尾空白、去一个前导 `/`、把命令名转小写。一般按空白分词；`execute` 会先把目标之后的剩余文本作为一个参数传给 `ExecuteCommand`，再在那里分出 DMCC 子命令和参数。引号不能把带空格的任意参数合并为一个参数。`console` 负责重组 Minecraft 指令行，剥去起始 `/`；以 `dmcc` 开头的指令会被该入口拒绝。需要操作 DMCC 时直接用它的命令或 `execute`。

`CommandManager` 串行处理 DMCC 命令。重载时暂停接收请求，过期排队任务不会改用新配置执行。先按名字查本模式注册表，再检查本地阈值、参数数量，最后执行具体命令。`Command.args()` 描述一般参数；允许额外参数的命令自行验证。**进入命令队列不代表业务成功**：游戏内 Brigadier 入口将任务交给 DMCC 后通常就返回 `1`，具体结果稍后反馈；请以随后收到的业务回复为准。

`help` 按命令名排序，依次过滤发送者上下文、游戏内可见性和本地权限；不同入口看到的列表不必一致。比如 `log` 不给本地发送者展示，`console`、`links`、`whitelist` 不在游戏内帮助中展示；`link` 和 `unlink` 依赖玩家或 Discord 用户上下文。`/execute SMP help` 的发送者是承载远端回复的对象；它不能替代某位玩家领取验证码。Discord 帮助中 `link` 会列出 `code`，实际斜杠入口允许省略该选项。

### 8.6 `info`、`stats` 和 `links` 的数据口径

**`info` 显示当前可取得的状态快照。** 它并行发起信息快照查询、当前进程可用的 JDA 状态查询，以及已连接客户端的延迟采样。游戏服信息等待和连接延迟采样各有约 3 秒预算，REST 测时另行完成，不能把 3 秒理解为整条命令的硬上限。

启动横幅、游戏内 `/dmcc info`、Discord `/info` 和独立中心终端 `info` 的版本行均指**执行命令的进程**。例如 `3.0.0-beta.3 (1234abcd)` 表示正式版本和构建时 Git 提交号前 8 位；`1234abcd-dirty` 表示构建时还有未提交改动；`unknown` 表示没有可用的提交信息。

独立中心还会在每个响应的子服名后标注该连接自报的构建，例如 `- [SMP] (1234abcd)`。双方来源已知时，完整提交号或 `dirty` 状态不同会标记 `⚠`，只提示核对，不影响连接。旧子服没有上报时显示 `unknown`，不套用中心的提交号。没有警告不代表两个文件相同，尤其是来源未知或双方都带 `-dirty` 时；确认部署一致请比较 JAR 的 SHA-256。

| 指标 | 计算方式与解读 |
|---|---|
| 运行时间与内存 | 使用 JVM uptime；已用内存为 `totalMemory - freeMemory`，总量为 JVM 当前分配的 `totalMemory`，按 MiB 展示。请与主机总内存和 `-Xmx` 上限区分；只重载 DMCC 不会把 JVM 运行时间清零 |
| 在线子服数 | 中心以收到的快照数统计，本次响应按服务器名忽略大小写排序；总数按 `ServerDirectory` 中不同服名的数量，未配置有效总数时回退到响应数。超时或断开的子服可能缺席 |
| 在线玩家与玩家延迟 | 游戏线程约每秒采一次轻量快照，忙时最多保留一个采样任务。在线人数取玩家列表计数；延迟表使用显示名，重名时附加 ` #2` 等序号供展示 |
| 曾加入玩家 | 后台在启动后扫描世界统计目录，此后每轮结束约 5 分钟再刷新一次。计入 `minecraft:custom → minecraft:play_time` 大于 0 的有效玩家文件。首次扫描完成前可能显示 0；原版存盘时机和清理统计会影响数值 |
| MSPT 与 TPS | 平均 tick 纳秒数换算为毫秒。TPS 估算为 `1000 / max(目标每 tick 毫秒数, 实测 MSPT, 1)`；冲刺时目标项按 0，冻结时 TPS 直接置 0，无固定 20 上限 |
| 网络延迟 | 玩家到游戏服、子服到 DMCC 中心、Bot 的 Gateway 与 REST 是不同链路。REST 测量失败可显示 `-1`；游戏子端自身不登录 JDA，不展示 Bot 部分 |

**`stats` 查询当前世界的累计原始整数值。** `type` 和 `stat` 缺少命名空间时各自补 `minecraft:`。例如 `/dmcc stats custom jump` 等价于 `/dmcc stats minecraft:custom minecraft:jump`；`/dmcc stats mined stone` 查询石头开采量。多服要选择目标服，例如在独立终端输入 `execute SMP stats mined stone`。对全部在线服执行会得到多份各服排行榜，不会把同一玩家的数值跨服相加。

`stats` 在命令线程最多等约 1 秒取得在线统计快照，再扫描磁盘文件，按 UUID 合并游戏线程采集的在线值，在线为 0 也会覆盖旧磁盘值。查询不再触发全体玩家存盘。排行榜只列正值，按值从高到低显示全部记录，同名玩家分别保留，缺失名称用 UUID。数值保持原始单位，不把 tick 或距离自动换算成小时或公里。注册表存在候选不代表已有玩家累计过该项。

**`links` 列出所有绑定关系，包括离线玩家。** 按 Discord 账户分组，包含 Discord 名和 ID、各关联玩家名和 UUID、中心默认时区的绑定时间，分别统计绑定条目数和 Discord 账户数。名称在查询时解析，缓存或外部服务不可用时可能回退为原始标识。只在受控的管理频道执行。

### 8.7 委托执行、游戏命令源与超时

| 步骤 | `/execute`：DMCC 子命令 | `/console`：Minecraft 指令 |
|---|---|---|
| 中心入口 | 检查 `permissions.command_levels.execute`，解析在线目标 | 检查 `permissions.command_levels.console`；单服直接转给本地游戏端，多服解析在线目标 |
| 游戏服执行 | 目标端用收到的等级进入本地 `CommandManager.executeAndWait`，再次检查子命令权限和参数 | 通过 `MinecraftCommandExecutionEvent` 切到服务器线程，由原版命令分派器检查命令源权限。子端不再调用 DMCC 的 `console` 子命令 |
| 回应 | 收集多次文字回复和可选附件，跨服附件名前加子服名 | 收集实际 Minecraft 命令反馈；无输出时提示检查目标服日志，不能据此推断失败 |

`all_online_clients` 使用解析时的在线集合；指定名称则检查配置白名单及在线状态。中心给每个目标单独生成请求 ID，逐个发送并等待，因此慢服会延后后续子服，也可能延后本进程的其他 DMCC 命令。远程执行和远程控制台的中心等待均为**每个目标**约 30 秒，子端收集响应通常最多等 10 秒，超时可能只返回此前捕获的部分文本。`/dmcc update` 在多服子端另走向中心的检查请求，最多等约 30 秒；它并不下载或安装新版本。

Minecraft 指令由名为 `DMCC` 的虚拟命令源执行，位置为服务器重生点所在方块的低坐标角，维度取重生维度，旋转为零，没有对应的玩家实体。`DmccRconConsoleSource` 借用原版输出收集能力，**不要求另开 RCON 服务**。传给游戏的权限等级至少是 0；若把 `console` 门槛调到 `-1`，允许进入的访客执行的也是原版 0 级命令。相对坐标、依赖执行实体的命令和以玩家身份运行的命令可能与玩家在游戏内直接输入结果不同。

`whitelist` 是刻意设计的例外：DMCC 先检查自己的 `whitelist` 阈值，再用临时等级 4 的命令源执行 `whitelist add <player>`，由 Minecraft 处理解析和反馈。只代理添加操作，不给调用者永久 OP。若保持默认阈值 0，具备该等级的人能为指定游戏名申请加入，**不要求目标名等于调用者的绑定名**。

原生反馈以纯文字逐行收集；执行结束时已有输出就立即返回，不会无限追踪后来产生的异步输出。如果当时为空，调度器按 100 毫秒间隔轮询，最多约 5 秒，检测到输出后额外留一个间隔收尾。此预算与外层命令超时不同。`reload` 会关闭并重建当前 DMCC，`shutdown` 成功后移除独立中心的关闭钩子、关闭日志再退出 JVM；原来的 Discord 交互可能已失效，收不到最后一句成功回复时先核对进程日志和新会话。

### 8.8 参数补全与回复分段

Discord 补全先按顶层权限检查当前斜杠命令。无权、数据源未就绪或未及时应答时，可能没有任何候选。以下是各入口实际的数据源：

| 正在填写的选项 | 候选如何产生 |
|---|---|
| `execute.at`、`console.at` | 优先提供与输入匹配的 `all_online_clients`，再列当前连接名称，忽略大小写做包含匹配 |
| `execute.command` | 目标环境的 DMCC 注册表与权限阈值。命令名按前缀筛选；`link`、`unlink` 不参与远程补全。`stats` 可继续补类型与项目，`log` 补文件，`whitelist` 仅给出格式或回显输入，不枚举真实玩家名单 |
| `console.command` | 游戏服用 `ConsoleSuggestionContext` 向原版命令树请求完整输入候选，可用当前世界、在线玩家、队伍、目标、声音、维度和注册表。没有玩家实体，部分仅客户端可知的自定义候选或后处理效果为空 |
| `log.file` | 当前运行目录 `logs/` 下的 `.log`、`.log.gz` 普通文件，以**文件名逆序**列出，不按修改时间；直接斜杠输入做包含匹配。跨服取文件要在 `execute.command` 里补 `log` 的参数 |
| `stats.type`、`stats.stat` | 当前游戏的统计类型注册表及选中类型对应的条目注册表；填项目时先选类型。游戏内 `/dmcc stats` 使用原版资源标识符补全 |

单服通过 `Internal` 请求补全；独立中心先选择 `at`，未选目标返回空候选。指定服只查询该连接；选择 `all_online_clients` 时按每服权限分别请求，合并去重后最多 25 项。响应通过请求编号和原连接配对，迟到的旧候选不能填进新请求。最终权限以执行时目标服的检查为准。

中心异步等候补全，预算约 2 秒。游戏服在服务器线程构造原版上下文并发起 Brigadier 补全，候选通过异步结果返回，游戏线程不等待建议列表。子端的补全工作线程最多等约 500 毫秒，超时可返回空。候选按“当前输入本身、加空格后的下一级、当前候选”排序去重，根命令还要通过 `canUse`。

Discord 长命令回复按代码块拆分，统一换行为 LF，并把正文内连续三个反引号替换为三个单引号，防止提前结束代码块。每块为外层标记预留 8 个字符，正文预算 1,992 个 UTF-16 单元；优先在换行处分割并避免切开代理对。附件随第一块发送。与实时控制台按行过滤、再分批输出不同，**命令回复和文件不能假设已经应用控制台过滤器**。`/log` 对普通文件先检查体积，对 gzip 文件边解压边计数；不存在、不可读、超限或解压失败都可能表现为找不到文件，解压成功的附件名去掉 `.gz`。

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
- 玩家原始命令的 Discord 目标默认为 `""`，跨服转发和 `broadcasts.echo_player_command_to_source` 默认关闭。`broadcasts.echo_player_change_game_mode_to_source` 默认开启。两类回显一旦启用，都会发给来源服全体玩家（包括非 OP），即使相应 Discord 频道为空也可回显。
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
| 远服的 `[SMP] <Alice>` 和默认正文颜色 | `minecraft_display.user_message`，以及服务器清单的 `color` |
| Discord 的 Webhook 名和文字 | `minecraft_to_discord.user_message.enabled_fake_user_style.standalone` 中的 `username` 与 `content` |
| 不使用伪用户风格时的 Discord 整行 | `minecraft_to_discord.user_message.disabled_fake_user_style.<模式>` |
| 命令记录与游戏模式变化的来源服附加行 | `echo_to_source.<模式>.user_message`、`system_message` |

`<模式>` 对应负责渲染的中心，取值 `single_server` 或 `standalone`。编辑当前语言的文件后重载中心；旧模板的分组迁移见第 3.1 节。

### 10.2 Minecraft 分段模板

每个分段用一行 YAML 行内映射（Flow Mapping）表示，保留 `text`、`bold`、`color` 三个键。颜色可用原版颜色名或带引号的 `"#RRGGBB"`。`{message}` 代表插入已解析的正文片段。同一 `text` 中多次写入会逐处插入，前后文字均保留。只解析原模板：玩家名字或正文中出现的 `{message}`、`{role_color}` 等不会再当作模板变量。

```yaml
minecraft_display:
  mentioned: "{effective_name} 提及了你！"
  user_message:
    - { text: "[{server}] ", bold: true, color: "{server_color}" }
    - { text: "<{effective_name}> ", bold: false, color: "{role_color}" }
    - { text: "{message}", bold: false, color: "gray" }
```

中心将正文片段复制后应用默认颜色，不清除已经存在的链接、提及、Emoji 等颜色。`bold` 描述模板自身的静态文字，不应当作给所有正文强制加粗的全局选项。反向普通消息的来源名为 `Discord`，来源颜色为 `blue`。`use_discord_role_color_for_mc_chats` 控制中心处理 MC 发言者名字时的角色色；反向 Discord 成员颜色由入站解析器另行取得。缓存中无对应颜色时可使用 `white`。

### 10.3 模板分组和变量

自定义文案使用运行时占位符 `{name}`。变量只在相应的事件上下文中存在；下表不代表任意模板都能访问所有变量。不要在模板里放 Bot Token、共享值或敏感账号信息。

| 模板组 | 子键或常用占位符 | 说明 |
|---|---|---|
| `minecraft_display` | `mentioned`、`user_message`、`system_message` | 提及提示、普通 MC 分段、系统分段；可用 `{message}`、`{effective_name}`、`{role_color}`、`{server}`、`{server_color}` 等 |
| `echo_to_source` | `standalone`、`single_server` 下的用户和系统分段 | 命令记录用 `{display_name}`、`{role_color}`、`{message}`；系统行用 `{message}`；多服还可加 `{server}`、`{server_color}` |
| `discord_to_minecraft` | `response`、`forwarded`、`command`、`reaction`、`edit`、`edited_message`、`delete` | 引用、转发、命令、表态、编辑和删除；按事件使用 `{effective_name}`、`{role_color}`、`{message}`、`{command}`、`{emoji}` |
| `minecraft_events.server` | `started`、`stopped` | 游戏服启动、停止提示 |
| `minecraft_events.player` | `join`、`quit`、`die`、`advancement.*`、`change_game_mode` | `{display_name}`、`{death_message}`、`{title}`、`{description}`、`{mode}` |
| `minecraft_events.source.me` | `{action}` | 由中心生成的动作文本 |
| `minecraft_to_discord.user_message` | `enabled_fake_user_style`、`disabled_fake_user_style` | 按模式生成用户名、正文或整行；作者字段包括 `{player_name}`、`{player_uuid}`、`{display_name}`、`{player_textures}` |
| `bot_activity` | `all_servers_offline`、`at_least_one_server_online` | `{online_player_count}`、`{max_player_count}` |
| `channel_topics`、`voice_channels` | 在线与全离线文案、`server_status`、`player_count` | 按模板使用 `{online_player_count}`、`{max_player_count}`、`{players_ever_joined}`、`{online_server_count}`、`{online_server_list}`、`{server_started_time}`、`{last_update_time}` |
| `mspt_monitoring` | `first_exceeded`、`still_exceeded`、`first_recovered` | `{mspt}`、`{threshold}`、`{next_check_time}` |
| `console_forwarding` | `started`、`stopped` 下的运行模式 | 多服可显示 `{server}`，只用于开始和停止通知 |

### 10.4 三种不同的语言来源

1. **程序翻译**：配置校验、命令回复和日志由 `I18nManager` 从内置 `lang/<语言>.yml` 载入。它先建立一份完整映射，再替换旧映射。
2. **桥接模板**：中心读取 `custom_messages/<语言>.yml`，允许保留未改动的默认文本；缺键、不识别的键和类型问题会阻止加载。
3. **游戏翻译**：进度、死亡等事件需要把游戏组件转成可转发文本。`TranslationManager` 优先使用 `cache/lang/<语言>-<游戏版本>.json`，缺失时尝试取得对应版本的语言资产；然后扫描 `mods/*.jar`、已选数据包和服务器 `resourcepacks/` 中的资源归档，以 `assets/<命名空间>/lang/<语言>.json` 补充缺失键。目标语言加载后，再用 `en_us` 填补空缺。若资源包只在玩家电脑上，服务器不一定能解析同一翻译键。

游戏翻译是尽力处理；找不到翻译时可能显示键或原句。不要依赖客户端自己的语言设置改变 Discord 文字。普通玩家公开事件保留的是已验证的语义文字，**不会为每条发言重新下载语言文件**，也不会把外层模板的所有 hover、物品、交互事件传到 Discord。

### 10.5 修改模板前先分清四种占位符

| 写法 | 解释者 | 示例与注意事项 |
|---|---|---|
| `{message}`、`{effective_name}` 等 | 各模板调用点 | 仅当前事件提供的具名变量可以替换，不存在通用脚本引擎。颜色位置同样可引用提供的颜色变量 |
| `{}`、`{0}`、`{1}` | `StringUtils.format` | 内部翻译按顺序或索引传参，索引支持译文换序，参数值中的占位符保留原文。不要把它们放入具名消息模板期待按自定义顺序生效 |
| `%s`、`%1$s` | 游戏语言键及相应格式处理 | 位置从 1 开始。翻译键缺失时仍可尝试将参数代入原句；非法格式可保留未展开文本。不要在同一句混用索引格式和顺序花括号 |
| `${version}` 等 | Gradle 资源处理 | 仅在指定构建资源中展开，YAML 不经过 Gradle 替换 |

游戏服首次启动同步准备翻译。原版重载资源时，或语言改变后下一次查询时，游戏线程读取已选数据包，后台处理缓存、下载、模组及资源包归档；完成前继续使用原快照。新请求会取代旧任务的发布资格。

游戏侧按语言和游戏版本组合缓存名。缓存读取异常会尝试移除无效缓存，再请求相应语言资源；归档只识别 `assets/<namespace>/lang/<语言>.json`。来源间采用保留已有值的方式补缺，不能依靠把相同键复制到多个文件实现稳定的最终覆盖。翻译表在完整加载后整体发布；同一份表的缺失键只警告一次。下载日志显示写入文件的实际字节数。模组 JAR 无法打开和归档内部翻译读取失败有不同提示，请按文件名检查归档、语言路径与命名空间。原版数据包重载回调和 DMCC 配置重载的触发时机不同。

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

MSPT 是处理 tick 的耗时；TPS、MSPT、玩家延迟、DMCC 连接延迟和 JDA 延迟应分别看。发生告警时先用 `/info` 确定哪个子服异常，再查该服日志。告警模板中的 `next_check_time` 适合用 Discord 相对时间表示。

### 11.3 更新检查

`check_for_updates.enable` 默认开启。单服和独立中心启动后安排自动检查，基础周期 21,600 秒（6 小时）。子端没有独立轮询。根据版本清单和适用的 Minecraft 版本判断可用更新。第一次发现新版本会通知，同一版本持续可用时约每四次自动检查再提醒一次。手动 `/update` 不使用这项自动提醒节流。

通知会尝试在控制台、Discord 和 MC 展示。`check_for_updates.channel` 留空时可回退到玩家聊天频道，因此**留空并不等于彻底禁止更新通知**。更新器不会自动替换正在运行的模组。无法访问版本清单时区分网络、版本兼容和配置错误，不要因此反复重启游戏服。

### 11.4 看板的统计口径：三个数字为什么对不上

`DiscordEventHandler.onReady` 触发 Bot 状态刷新和看板调度。认证成功、断开、游戏服启动、玩家加入和退出等还会请求刷新 Bot 状态：取消上一次周期计划，立刻安排一次，再从每次执行结束后等 30 秒。**这不会让频道话题和语音频道名也立即刷新。** 两项看板开关都关时不启动看板任务；Bot 状态和活动文字也有各自的开关。活动文字通过 `Activity.playing` 展示，空模板跳过更新，不等于清除已有活动。

这些功能分别请求最新可用的游戏服快照。`NetworkManager.requestInfoSnapshot(3)` 等待本轮预期的子服，收到全部响应、目标断开或到达约 3 秒期限后返回已收到的部分。`BotPresenceManager` 与 `ChannelUpdateManager` 只把 `maxPlayerCount > 0` 的有效响应计为在线服。**Netty 连接数、有效响应数、配置白名单条目数可以各不相同。**

| 看板占位符 | 当前值的来源 | 阅读时注意 |
|---|---|---|
| `{online_player_count}` | 各有效响应的在线人数之和 | 单服按在线玩家数计，不因显示名相同合并；不对跨服身份去重 |
| `{max_player_count}` | 参与本轮聚合的服务器容量之和 | 只合计本轮有效响应 |
| `{players_ever_joined}` | 各有效服中 `minecraft:custom` / `minecraft:play_time` 统计结果条目数之和 | 同一玩家在两服均有记录可计两次 |
| `{online_server_count}`、`{online_server_list}` | 有效服数量和按名称忽略大小写排序后以逗号、空格连接的列表 | 空结果为 0 和空串。在线单服的内部名是 `Internal` |
| `{server_started_time}` | 本轮采样时的 Unix 秒减去有效服的最大非负 JVM 运行秒数，结果最低为 0 | 接近当前样本中最早启动的子服进程时间。全离线为 0 |
| `{last_update_time}` | 开始收集这次看板快照时的 Unix 秒 | 模板可以使用 `<t:{last_update_time}:R>` |

例如 SMP 报 `2/20`、历史 80 人、已运行 2 小时，CMP 报 `1/10`、历史 40 人、已运行 30 分钟：看板为 `3/30`、历史 120、服名 `CMP, SMP`、启动时间约为两小时前。下一轮若只收到 CMP 的响应，就可能暂时变成 `1/10`、历史 40。**看板历史数下降不等于玩家数据被删除。**

#### 频道解析与更新时序

- `channel_updating.channel_topic_updating.channels` 逐项解析。`"{chat_channel}"` 直接使用普通频道的绑定 ID，话题管理权限单独检查。其余目标先按文字频道名忽略大小写取首个匹配，找不到且为数字时再按 ID 查找；空条目会报对应列表位置。`voice_channel_updating` 下两个目标只接受数字语音频道 ID，单独查找和修改。不要设置重名频道，也不要把状态与人数指向同一个语音频道。
- 在线时话题和状态频道名从 `at_least_one_server_online.<模式>` 选文案，人数频道名直接读 `at_least_one_server_online`。全离线时读各自的 `all_servers_offline`。文案为空会跳过该项，不会把原内容清空。
- 定期更新使用异步请求。单服有有效在线响应时，修改请求设置 10 秒超时，异步失败回调不重复打印告警；其他周期更新的失败会记警告。一个周期没有修改成功不等于调度器已停止。
- 单服收到停服事件、独立中心真正关停时，会尝试同步写入离线文案；相同内容跳过，单次修改设置 10 秒超时。多个目标逐个处理，总等待时间可能更长。独立中心重载不主动发一轮关服看板。普通聊天转发独立于看板和 Bot 状态展示。

### 11.5 MSPT 如何进入、延续和结束一轮告警

游戏服把平均每 tick 耗时从纳秒换算成毫秒。`/info` 中的 TPS 是估算值：非冻结时取 `1000 / max(目标毫秒每 tick, 1, 实测 MSPT)`；冲刺时忽略目标间隔，冻结时 TPS 直接为 0。这里的 1 毫秒下限是为了防止尚无样本时除零。`MsptMonitor` 判定的是 **MSPT**；如果修改了游戏 tick rate，请按实际预算设置阈值。

`interval_seconds` 至少为 1。启动后先等一个基础间隔再查；**60 秒是每个子服自本次连接起的豁免期**。重连会让该服重新进入豁免期。中心维护上一轮超标的服务器名集合，通过集合差分选择每个服的文案：

| 上轮 | 本轮 | 处理 |
|---|---|---|
| 正常 | 超标 | 发 `first_exceeded` |
| 超标 | 超标 | 发 `still_exceeded` |
| 超标 | 有响应且已恢复 | 发 `first_recovered` |
| 正常 | 正常 | 不发 |

当整个快照为空时，按基础间隔再查，不发送恢复通知。部分服没回应时，不会为缺少当前数据的服编造恢复数值；该服重新有数据时，可能作为一次新超标处理。豁免期内的服也从上一轮超标集合中排除。

**退避间隔由整轮共享，而非每个服各有一个计时器。** 基础值 10 秒时，首次超标后的下次间隔为 10 秒，之后持续超标时依次为 20、40、80、160、320、640 秒，随后封顶。新出现的超标服会收到自己的首次提示，但只要这一轮仍在持续，不单独恢复到 10 秒；全部恢复才重置。`{mspt}` 和 `{threshold}` 以两位小数格式化，`{next_check_time}` 是预计下次检查的 Unix 秒，不保证 Discord 到达时仍有完全相同的剩余秒数。

告警仅发到 `mspt_monitoring.channel`，为空不会回退到公共聊天。可用时单服用 Bot、多服用对应子服的 Webhook 身份，日志把 Discord 时间戳转换成可读文字。关闭 `enable` 才停止调度；只清空频道仍会采样。

### 11.6 更新清单、结果状态及通知去向

`UpdateCheckManager` 用 `HttpUtils.getNoCache` 向 jsDelivr 请求仓库中的 `update/versions.json`（当前代码里的引用为 `@vv3`），不以本地工作树、JAR 文件名或 Git 提交时间代替在线清单。请求带 `no-cache`、`no-store` 和 `max-age=0`；共用 HTTP 客户端的连接、读取、整次调用超时分别为 10、20、30 秒。手动检查和自动任务调用同一判定逻辑。

1. 单服使用游戏实际版本；独立中心取配置 **`multi_server.servers[0].minecraft_version`**，不取请求方的子服版本，不综合所有在线服。子服执行 `/dmcc update` 时需要已就绪的连接，向中心发送带请求 ID 的查询，最多等约 30 秒，查询在中心专用线程执行；断开时报告中心不可用，不入补发队列。
2. 扫描整个 `versions` 数组，只处理 `compatibility` 包含完整目标版本且 `version` 非空的记录。取比当前版本更高的最高兼容版本；只有没有更高候选且存在兼容的当前版本条目时才返回 `UP_TO_DATE`。记录顺序不影响版本选择。
3. 排序比较去掉 `+` 后的构建信息，按分段比较数值或文本，项目常用顺序如 `3.0.0-beta.2 < 3.0.0-beta.10 < 3.0.0`。比较规则适用于本项目版本。`published_at` 用于展示，不参与排序。
4. `AVAILABLE` 表示有可通知候选；`NO_COMPATIBLE` 也可能来自版本缺失、清单格式不合预期或只有更旧的条目；`FAILED` 表示手动检查的请求或解析异常。自动检查异常记日志，已被重载取代的任务不再发布完成结果。`notes` 先取配置语言，空内容回退 `en_us`，按行转换为 Discord 引用；完整文案还使用 `download_url`、`changelog_url` 和 `published_at`。

首次自动检查无需再等六小时。某版本在第 1、5、9……次被自动判为有更新时发完整通知；更换候选版本会重置该轮计数。该计数在内存中，重载停止旧调度与重启整个 JVM 并不等价。`check_for_updates.enable: false` 只阻止自动调度；有权限的人仍可手动检查。手动执行会返回短结果，**查到更新时还会触发完整通知，不只是私下查询**。

| 输出 | 选址与格式 |
|---|---|
| 控制台 | 逐行 `WARN` 输出，时间戳转为普通可读文字 |
| Discord | `check_for_updates.channel` 默认 `"{chat_channel}"`，取普通聊天的绑定频道。指定其他目标时，留空或无法解析为可发送频道可回退到该绑定；发送后的失败不自动重发 |
| Minecraft | 由中心按系统正文解析成分段，单服发到 `Internal`，独立中心发给所有已连接子服。走系统通知路径，不依赖普通跨服聊天开关，也不携带这一轮的来源服提及票据 |

### 11.7 日志从哪里来，什么时候会重读或停止

第 9.3 节介绍了如何配置控制台。排查“为什么看到历史内容”“为什么终端还在打印而 Discord 不动”时，要区分日志产生、文件采集、中心过滤、频道投递和命令回复五个环节。

```text
Minecraft 环境：游戏日志（含 DMCC 转接的日志）→ logs/latest.log
  → ConsoleLogTailer → ConsoleLogBatchPacket → 中心 → 子服对应控制台频道
独立中心：LoggerImpl → logs/DMCC_yyyyMMdd_HHmmss.log
  → StandaloneConsoleForwarder → 中心 → channel_for_standalone
终端或频道中的命令 → 命令分发、权限检查 → 发送者回复接口（不等同于日志批次）
```

**产生日志。** `Logger` 通过 SLF4J 取得 `discord_mc_chat` 记录器；合包中的 `ServiceProvider`、`LoggerFactory`、`LoggerImpl` 负责适配。游戏环境转给宿主的 SLF4J；独立中心按进程工作目录创建并追加 UTF-8 文件，同步显示 `[时:分:秒] [线程/级别]: 消息`。DMCC 提供者关闭 TRACE 和 DEBUG，保留 INFO、WARN、ERROR；其中普通消息的控制字符被转义，异常堆栈仍可占多行。`--disable-ascii` 只关闭终端级别颜色，不停止写盘、不关闭转发，也不负责脱敏。

| 事件 | 游戏服 `ConsoleLogTailer` | 独立中心 `StandaloneConsoleForwarder` |
|---|---|---|
| 初次启动即启用 | 登录后按中心下发的开关启动，从 `latest.log` 开头读取，可能包括登录前或配置完成前的历史 | 读取当前进程日志，不批量扫描历次 `DMCC_*.log`；首次从头，包含启动历史 |
| 断开或重载 | 普通断开继续采集。重载到同一中心身份保留进度，收到禁用指令后再启用会跳过已有历史；改中心地址、端口或服名后丢弃原行，从首次轮询的文件末尾开始。单服使用稳定的 `single_server/Internal` 身份 | 关闭时清空待发；同频道重载保留读取进度，更换频道配置或停用再启用时从当前末尾开始 |
| 轮转、截断 | 当新旧文件标识均可用且不同，或文件变短到小于已读位置，从头再读；不主动清空此前待发的行 | 同样重置指针，并清空旧文件尚未发送的行 |
| 目标不可用 | 中心解析不到控制台频道时可将该子服标为禁发，下一次开始转发通知时重新尝试 | 开始通知无法发送、频道失效或异步 Webhook 失败会使转发器停发；修复配置或权限后重载 |

两者都通过 `LogTailBuffer` 按**字节位置**增量读文件，忽略空白行，单行最多取 6,000 个 UTF-16 单元。每轮先读入有界行缓冲，再打包；即使一直在线，启动历史或一秒内突然增长超过 1,000 行也可能丢掉最旧部分。文件暂时消失时可等重建，但若文件系统不给稳定标识，或新文件在下次轮询前已长到超过旧指针，不能保证识别所有轮转。如需审计请另外保存原始日志。

**过滤与切分。** 中心按 `filter_regex` 的先后顺序对上一条规则的输出继续替换；空项和非文本项跳过，无效正则记警告后跳过，不会整批拒绝。原始日志和已从子服传给中心的批次并未因此脱敏。中心再把回车、换行改为空格，反引号改成单引号，每段正文至多 1,200 个 UTF-16 单元，包进 Discord 行内代码，按包含分隔换行在内约 1,800 单元一条重新分组。一次游戏服批次可能拆成多条 Discord 消息。

**频道映射与终端。** 子服向外转发选择 `console_forwarding.channels` 中第一个 `server` 与来源名匹配的条目；反向接收文本则按顺序取第一个频道 ID 或不区分大小写名称匹配的目标。同一子服可配置多个输入频道；子端只知道中心连接身份，无法据此识别同一中心内的频道改动。单服对应 `Internal`。独立中心自己的控制台入口优先于子服和普通聊天，配置为非空后，匹配到该入口的普通文本即使因开关关闭而不执行，也不会继续当作公共聊天。不要让一个频道承担多个用途，亦不要将普通玩家频道的唯一性校验套用到这些映射上。

独立终端和中心控制台频道共用 `CommandLineParser`：去首尾空白和可选的一个 `/`，命令名转小写，普通参数按连续空白切分，`execute <目标> <子命令>` 将目标后的整段作为一个参数传入下一层。解析器不支持通用引号分组或管道语义。终端标准输入遇 EOF 后读取线程结束，不能据此认定整个中心已正常关停。独立控制台频道的回复使用 `DMCC` Webhook，长结果使用代码块（每块预留 8 个围栏字符，正文至多 1,992 个 UTF-16 单元，优先按换行切分并避免截断代理对），附件附在首块。**命令回复与附件不使用 `filter_regex`。**

**正常关停。** `StandaloneDMCC` 注册 JVM 关闭钩子；独立 `shutdown` 命令成功执行 `DMCC.shutdown()` 后移除该钩子、关闭日志写入器并退出，避免重复清理。独立控制台镜像先停采集、等待其线程最多约 2 秒，清缓冲，若此前已启动则尝试发送停止提示；随后关闭中心网络、监控、账号和 JDA 相关服务。停止提示仅代表镜像生命周期变化，不代表全部历史日志、命令结果或聊天已成功送达。若高频重载或关停延迟较长，先分别检查频道编辑、同步 Webhook、后台线程和 JDA 关闭等待，不要把第 12.4 节的单项等待时间当成整个进程的总上限。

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

- 客户端发出 `serverName`、DMCC 版本、游戏运行版本和聊天协议修订，并在握手中附带可选的 `gitCommit` 和 `gitDirty` 诊断字段。当前 `ChatPackets.PROTOCOL = 3`。独立中心按白名单、在线重名、应用版本和游戏版本精确检查。登录成功前按服名原子登记连接；两个同名子服同时启动时只有一个可取得该名称。单服限制为内部名称 `Internal`，并使用同样的聊天协议检查。提交号不参与认证、版本比较或路由判定。
- 质询响应使用现有的 `SHA-256(质询 + 共享值)` 约定。**没有 TLS，内容不加密。** 不要在公共网络上裸露连接端口；限制到受信任的主机、私网或受保护的隧道。各子端共享同一中心信任边界，不能把已认证客户端当成相互隔离的租户。
- Java 序列化不兼容时可能先出现包解码失败，未必能够显示友好的版本错误。请比较中心和子端的完整构建指纹。协议修订、主配置版本、语言模板版本、模组版本和 Minecraft 版本是不同维度。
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
| 空闲检测 | 子端写空闲 15 秒发送保活，中心读空闲 30 秒关闭连接 | 连接失败按退避策略重试，延迟上限 512 秒 |
| 来源队列 | 最多 2,000 项 | 普通公开聊天实时和补发共用 FIFO；其他可缓存事件只在发送失败等情况下加入，满时丢最旧项 |
| 积压速度 | 每批最多 5 项，间隔 250 毫秒 | 实时聊天不额外按此速率限速，但不能超越积压 |
| 中心工作队列 | 有序单工作线程，待办上限 2,000 | 普通聊天不在 Netty 事件循环执行 Discord 渲染；拥塞、关闭时可能丢弃未处理任务 |
| 其他游戏事件和游戏日志 → Discord | `DiscordDelivery` 单线程，最多 256 项待办 | 与普通聊天队列分开。满时丢弃新提交的任务，拥塞警告每分钟最多一次。停机在关闭 JDA 前按等待预算排空任务，已交给 Discord 的异步请求另计 |
| 中心去重 | 最近 8,192 个 `(来源, 事件 ID)` | 相同 ID 重试在有效范围内不会重复分发；相同正文不同 ID 正常保留 |
| 来源提醒 | 5 秒、一次性、最多 256 条 | 过期、重复、断线换代、重放均不重新播放 |

TCP 建立后的首次登录和已运行连接的意外断开不同。显式拒绝通常表示配置、版本或身份不符，客户端不会靠无限重试解决。检查日志并修正后重载。正常连接失去时会尝试重连；没有已确认路由时，不为将来某个未知中心保存普通发言。

客户端身份包含中心地址、端口与服务器名；单服使用不依赖临时端口的稳定身份。聊天路由还绑定来源、确定的 Discord 目标、配置的其他服名单及个人筛选声明。改变身份或路由时旧聊天不能自动流入新目标。新建游戏连接与已下线的旧会话不同，即使 UUID 相同也不该收到旧来源通知。已离线、写失败、连接更替或等待过久的普通聊天按重放处理；`PublicPlayerChat` 重放保留原 ID，不再补画本服整行，不附带历史 MC 提及提醒。其他游戏事件包、原始命令记录和 Discord 原生提及按各自规则处理。

**可靠性边界：** 队列仅驻留内存。中心只面向处理该事件时已有的其他服连接，不维护每个离线目的服的离线邮箱。已成功交给本地网络栈的消息不等于 Discord 已送达；网络中断、重放窗口外的重试、中心重启、队列上限、Discord 失败和关闭可影响最终结果。当前保证目标是一次逻辑提交与有限窗口去重，不承诺端到端 exactly-once。

### 12.4 重载与停机

- `/dmcc reload` 在本游戏服重载；Discord `/reload` 或独立终端 `reload` 作用于运行该入口的中心。要指定子服可使用 `/execute SMP reload`。改动模组 JAR、Mixin、加载器或游戏版本必须完整重启，不能靠 DMCC 重载替换类。
- `DMCC.reload()` 先关闭再初始化，并非事务式热切换。若新配置加载失败，旧服务不会自动恢复。先在副本核对设置，保留可用的完整备份，尤其是配置、消息模板和绑定数据。游戏内监听按模组初始化一次，不能在每次网络重连时重复注册。
- 短暂重载可保留同身份积压；真正停服会丢弃剩余队列。重载也会使请求、验证码、旧显示目录和待通知资格失效。若需要保留消息，先等待积压排空再关服。
- `shutdown.graceful_shutdown` 默认开启。适用的后台执行器和 JDA 可等待最多约 10 分钟，关闭后相应等待缩短到约 5 秒。这不适用于每个任务，也不代表所有聊天必送达。独立中心用 `shutdown` 结束；游戏服按正常关服流程保存世界。

### 12.5 请求和响应如何配对

不要把所有双向数据都理解成“发一个请求，收到同一个 ID 的响应”。包的关联方式决定了它是否可以重试，以及为什么某些界面只能给出部分结果。

| 数据组 | 方向与主要字段 | 如何配对、何时结束 |
|---|---|---|
| `AuthPackets` | 客户端名称、应用版本、游戏版本、聊天协议、可选构建来源；中心质询与登录结果 | 按当前连接处理。`LoginSuccessPacket` 一并给出语言、聊天路由、是否有发布目标、来源提醒与个人筛选策略、显示快照、控制台开关及绑定策略。重复或无有效快照的成功包不作为第二次就绪 |
| `CommandPackets.Execute` | 中心发 `requestId`、等级、DMCC 命令名、参数数组；子服回文本和可选文件名、字节数组 | 单次请求对应一个等待项；可将多次回复合并为换行文本，远端文件加服名前缀。迟到结果不能恢复已经结束的用户交互 |
| `CommandPackets.Console` | 中心发 `requestId`、等级、Minecraft 指令行；子服回文本 | 等待游戏执行事件的完成信号或子端收集超时；只返回本次输出 |
| `CommandPackets.Update` | 子端发 `requestId`，中心回检查结果文字 | 通过中心单独的更新检查线程执行；网络线程不等待 HTTP |
| `CommandPackets.Info` | 每个目标各带 `requestId`；响应含对应编号、游戏版本、在线/容量、玩家延迟表、历史人数、TPS、MSPT、运行秒数和内存 | 中心以原连接的服名和握手构建信息汇总，用本地单调时钟计算请求往返耗时，包含处理时间，不依赖两台机器校时 |
| `Execute/Console.AutoComplete` | 每个目标的请求编号、输入文字、等级 → 对应编号和候选列表 | 按类型、请求编号和连接隔离；未选多服目标时无候选，超时后不再接收迟到应答 |
| `Link`、`Unlink`、`Link.StatePacket` | UUID、玩家名、入服检查标志，回复带绑定状态、可选码或关联名称；成功绑定可向多服广播状态 | 按玩家和用途分发；不使用普通聊天的通知票据。`Link.OpSyncPacket` 另传 UUID → 级别的完整目标表 |
| `MiscPackets` | `KeepAlivePacket`、`LatencyPingPacket`、`LatencyPongPacket` | 保活只刷新空闲状态；延迟采样通过回显的毫秒时间匹配等待项，取非负往返耗时；断连会释放等待项 |

`SnapshotRequests` 为状态、DMCC 命令补全和 Minecraft 补全分别关联请求与原始连接。写失败、断开、超时或中心清理都会结束相应等待，重连使用同一个服名也不能代替旧连接回复。状态快照可以只返回部分服务器；没有下游且有本地客户端时可从游戏提供器读取，尚无提供器时使用默认值。

### 12.6 实时、排队和重放的分界

`ChatSession` 保存一次登录的所有者标识。更新词典保留标识，登录或断开会更新标识。聊天开始时捕获的旧状态不能跨过断开重新提交；断线期间**新产生**的普通公开消息若有上次确认的路由，可作为重放候选。这与“认证前先暂存任意聊天，首次连接后再决定送哪里”不同。

| 时刻 | 普通公开聊天 | 其他数据 |
|---|---|---|
| 从未登录或完整清理后没有路由 | 原版显示仍继续，不收养为某个未来目标的发言 | 部分 Minecraft 事件和日志可暂存；即时查询、认证及通知不能补发 |
| 当前连接已认证、可写且无积压 | 进入同一 FIFO，由本代写入器按序送出 | 普通其他包可走当前连接的直接写入路径，不与聊天保证全局顺序 |
| 断线、不可写、已等待至少 5 秒，或重试跨连接 | 重放标志只针对该发言的投递，不修改事件 ID；受批次节流，不再要求 MC 提醒 | 其他可补发包不自带普通聊天的事件去重和提醒抑制 |
| 修改中心地址/名称或更换普通路由 | 客户端身份变化会清除原身份积压；同身份的新路由另外剔除旧路由聊天 | 显示目录刷新、改变模板颜色本身不构成更换公开路由 |
| 写完成回调迟到 | 仅当前写入器仍拥有原队首时才移除或把失败项放回首位 | 已被容量淘汰、换代或清空的项不能由旧回调重新插入 |

路由标识由来源服名、已解析的 Discord 发送 ID、个人偏好声明、启用跨服时排序后的其他服名称构成。它用于防止错投，不参与授权。只改服务器列表的排列顺序不会改变路由；修改目标或筛选声明会改变路由。`notify_on_same_server_mentions` 是否开启不改变公开目标。**配置名单**决定有没有跨服路由，**中心收到每条消息时的活跃连接**决定本次具体发给哪些服。名单中存在别服但它离线时，中心仍可能收到公开消息，并不会等对方上线再送。

中心按来源和事件 ID 在有序工作线程内去重，之后再执行目标操作。如果处理很慢，后来发言也会等待。到达中心后的 5 秒新鲜度和来源票据的 5 秒有效期各自计时，远服回游戏线程时还复查本地代次和等待时长。对于实时目标，通知、远服渲染与 Discord 提交分别处理，单个目标异常不以“回源补画”补偿。排队期间换服、写入失败、去重后某一目的地失败，都没有跨目标事务或持久化重试保证。`chat_busy`、丢弃和重试提示是故障线索；部分队列提示按类型每分钟最多记录一次，日志条数不等于丢包个数。

### 12.7 线程、事件与缓存的设计约束

| 边界 | 现在怎么做 | 修改时避免什么 |
|---|---|---|
| 游戏线程与 `FutureChain` | 过滤完成时绑定一次发言的作用域；本地组件只用当前不可变配置。回送游戏的事件切回 `server.execute` | 不在主线程等待中心解析、成员 REST 或网络回执，不用跨异步回调的裸 `ThreadLocal` |
| `EventManager` | 按事件的**精确运行时类**查 `CopyOnWriteArrayList`，在调用线程依次同步通知。某个处理器抛 `Exception` 会记录并继续通知后续处理器 | 父类或接口监听器不会自动收到子类；`post` 不返回授权结果、完成证明或网络回执。只注册一次，重载时不会清空所有业务监听 |
| 核心与游戏模块 | `CoreEvents` 传命令执行/补全、绑定与 OP 状态、Discord 和跨服渲染。命令执行携带完成 future，补全携带可追加结果列表。来源提醒通过独立包事件处理 | 不要把 MC 或 JDA 对象塞进可序列化 DTO。游戏事件中的连接对象不能在中心保存或用于另一个会话 |
| Netty、JDA 与工作线程 | 连接读写、聊天有序任务、后台刷新、命令、JDA 事件及回调各有职责。线程工厂继承项目类加载器，使模组环境中的服务发现可用 | 不要在 Netty 线程等待自己退出。JDA 事件串行不代表异步 REST 回调、不同队列和游戏执行全部有序 |
| 程序关闭 | 清理网络引用并唤醒等待者，停止客户端、中心、命令、验证码等。Netty 关闭参数为 500 ms 静默期与 5 s 超时，两个中心事件循环组并行发起关闭 | 各项预算独立计算。重载会复用静态 HTTP 客户端，不能永久关闭它的分派执行器 |

下面的缓存与第 7.3 节的本地显示目录是不同的东西：

| 缓存或数据 | 容量、时效与失效 | 影响 |
|---|---|---|
| `DiscordEntities` 用户正缓存、用户/成员查询失败缓存 | 各 4,096 项，60 秒；失败记录不覆盖 JDA 新命中的结果 | 某些管理查询、绑定头像可以走 REST，普通正文的本地解析没有这条路径 |
| Discord 名称缓存 | 4,096 项，访问顺序淘汰，无固定 TTL，可跨 JDA 重建保留 | 名称显示可能晚于用户改名；不作为绑定主键 |
| Webhook、控制台过滤正则、命令排除正则 | Webhook 128 项、5 分钟；已编译控制台正则最多 256 项；命令排除正则最多 64 项 | 无效规则不应依赖缓存消除错误。三类缓存互不提供授权 |
| 游戏显示字典 | 规范化小写键后，别名与表情各保留最多 512 个字典键，按键顺序稳定裁剪。别名估算预算 36 KiB，表情 12 KiB | 一个目标的多种拼写会占用多个键；同名歧义和字节预算可导致少于上限，不能当完整成员目录 |
| Mojang 名称 | UUID 版本 3 直接用离线后备；网络查询使用最多 5 秒的派生客户端，正负缓存各上限 4,096，失败 TTL 60 秒 | 供仍需要补名字的功能使用，不能靠不断提及强迫补查 |

连接池、Webhook 请求与后台查询都有自己的生命周期。普通聊天的纯解析不主动为未知名字做同步 REST，**不意味着向 Discord 发送的全过程无网络等待**：例如首次取得或创建 Webhook、开启绑定用户头像后的缓存未命中都可能耗时。观察到本服正常、Discord 间歇延迟时，应先把中心工作队列、JDA、权限与目标服务区分开。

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

先在单独测试环境发 `demo <t:1:T>`。其他解析器若没有消费这段文字，本服应保留原模板并显示时间；Discord 应收到原时间戳语法。关掉 `minecraft_local.timestamps` 再发一次，只有 DMCC 本地增强应该消失。用固定时区比较；模板自己的发送时间和正文中的时间戳是两个位置。

### 13.2 多服公开聊天，关闭命令传播

在独立中心同时检查下列路径，不要只清空一个 Discord 频道：

```yaml
discord:
  chat_channel: "123456789012345678"
broadcasts:
  forward_chat_when_sender_is_ignored: false
  discord_to_minecraft:
    chat: true
    command: false
  minecraft_to_discord:
    player:
      chat: true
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
| Discord 能进游戏，但游戏不能发往 Discord | `broadcasts.minecraft_to_discord.player.chat` 是否开启、Bot 能否发言、是否需要管理 Webhook | 测普通原版输入；检查审核、过滤、频道分流、是否改用纯系统消息、目标 ID 是否在启动时固定 |
| 游戏能发 Discord，但反向没有消息 | `discord_to_minecraft.chat`、消息内容 Intent、实际频道 ID | 自身/Webhook/系统消息、控制台频道优先级，以及子服是否有已连接会话 |
| 同名频道只有某一边能用 | 优先改成明确的数字 ID 字符串 | 检查权限，重载中心；不要只改 Discord 名称就推断已重新绑定 |
| 来源服少了 DMCC 服名前缀或姓名颜色 | 先看文首重大变化 | 调整本服格式模组；不要改远服分段模板试图改变来源服外壳 |
| 正文时间戳或 Markdown 没效果 | 方向是否是 `minecraft_local`，上游是否已消费 | 是否重用缓存、正文带交互、重算不唯一、禁色或模板非标准；比较开/关和原版对照 |
| 只有某玩家忽略发送者时无法桥接 | 观察是否是标准循环遍历前删人 | 阅读第 5.3 节，不能为了补转发盲目放宽权限与范围限制 |
| 提及高亮正常但没有声音 | 总开关、来源提醒开关、实际 UUID 绑定 | 是否在本次可见集合、是否更换会话、是否超时或重放；区分 Discord 自己的提醒 |
| 用户名或 Emoji 刚修改后未命中 | 是否开启玩家聊天外发且绑定频道可写，等待下一次刷新 | 名称歧义、是否可见且已绑定、角色/表情限制、字典预算和缓存缺失 |
| `/say` 等看起来有两条 | 区分命令输入、原生输出、DMCC 回显及日志 | 分别关闭 `player.command`、`source.say` 等对应路径，按事件而非换行计数 |
| 进入游戏后不能移动 | `require_linking` 是否开启 `freeze` | `/dmcc link` 取码，检查中心会话和 Discord `/link`；不要靠重复重启绕过绑定 |
| 未绑定玩家连验证码都拿不到 | 是否在 DMCC 登录检查前就被原版拒绝 | 先解决白名单、封禁、满员；再核对绑定策略和权限 |
| 手动 OP 或昵称被还原 | 是否启用 `permissions.sync_op_level_to_minecraft` 或 `nickname_sync` | 检查映射、绑定、角色层级和最近一次校准；先备份再改策略 |
| 进度或死亡显示翻译键 | 目标语言、对应版本缓存、资源包位置 | 归档是否包含 `assets/<namespace>/lang/`，检查加载错误而非只看客户端显示 |
| 搭建后延迟或漏转发 | 网络状态、重连、队列上限、目标变更或过期 | 区分中心收到、Webhook 提交与频道实际出现，不用单条日志当回执 |

### 13.4 向维护者提供可复核的问题报告

建议一次只改变一个开关或一个模组，记录：

1. 游戏版本、Java 版本、加载器和 `info` 版本行（包括括号内提交号和可能的 `-dirty`）；中心与每个子服分开记录。排查同版本不同包时，附完整 DMCC 文件名与 SHA-256。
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

`gradle.properties` 是版本清单，当前游戏目标 26.4.1，Java release 25，JDA 6.8.0，Netty 4.2.22.Final，Jackson 3.3.1，jemoji 2.1.0，JUnit 6.1.3。版本声明与实际部署必须对应。正式构建不要求服主自己下载这些核心库放到 `mods/`。

`core:shadowJar` 合并服务描述、裁剪和重定位依赖，`core:mergeJars` 再加入三个 Minecraft 子模块，保留独立模式主清单。`core:assemble` 通过 `copyMergedJar` 将当前成品复制到根目录 `build/`。因此 **common 调用 core 的接口应避免直接暴露被 Shadow 重定位的依赖类型**，否则未合包时可编译，合包后可能链接失败。原版 Mixin 目标签名中的游戏自带 Netty 与中心私有的重定位 Netty 不能混为一谈。

### 14.2 开发者快速定位

以下名称均相对仓库根目录。`C` 表示 `core/src/main/java/com/xujiayao/discord_mc_chat/`；`M` 表示 `minecraft/common/src/main/java/com/xujiayao/discord_mc_chat/minecraft/`。

| 任务 | 首先阅读 | 核对事项 |
|---|---|---|
| 启动、重载、线程终止 | `M/MinecraftModBootstrap.java`、`C/DMCC.java`、`C/server/ServerDMCC.java` | 初始化顺序、监听只注册一次、旧任务不能投递到新连接 |
| 选择模式和模板校验 | `C/config/{Mode,ModeManager,ConfigManager,ServerDirectory,I18nManager}.java`、`C/utils/YamlUtils.java` | 版本独立、数组元素校验、语言模板只在中心加载 |
| 普通玩家入口 | `M/mixins/MixinServerGamePacketListenerImpl.java`、`MixinPlayerList.java` | Consumer 执行时绑定，只识别玩家重载，保留过滤及限频 |
| 装饰与最终投递 | `M/mixins/MixinDedicatedChat.java`、`MixinChatConnection.java` | 组合父类已有返回值；连接发送后才记录证据，不以 getter 调用当许可 |
| 公开资格 | `M/chat/{ChatAttempt,BroadcastEvidence,NoticeWindow}.java` | 观察顺序、非法转移、初始与最终掩码、实际连接、一次性消费 |
| 正文合并 | `M/chat/{BodyProjector,BodyLayout,LocalBodyText}.java` | 文字载荷、发言者证据、样式继承、复杂节点和无修改回退 |
| 原生命令输出 | `M/chat/{CommandBroadcast,TellRawBroadcast}.java`、`M/mixins/MixinCommandBroadcast.java` 及四个命令 Mixin | 不二次解析、不改变返回值，不把个人组件上报为全员内容 |
| 游戏事件和回送 | `M/events/{MinecraftEvents,MinecraftEventHandler}.java`、`C/events/{CoreEvents,EventManager}.java` | 精确类型分发；切回游戏线程；独立处理通知和回显 |
| 双向解析器 | `C/server/message/{MinecraftMessageParser,MessageParserCommon,ChatLinks,DiscordMessageParser,MessageTemplateRenderer}.java` | 保护链接、区分渲染与真实通知、避免本服网络依赖 |
| 快照 | `C/network/message/LocalRenderProfile.java`、`C/server/RenderProfiles.java`、`C/server/discord/{CachedChatDirectory,DisplayDirectory}.java` | 首次静态值、后台刷新、去歧义、容量和有效期 |
| 传输 | `C/network/packets/{AuthPackets,ChatPackets,EventPackets}.java`、`C/network/serialization/` | 协议修订、字段可序列化、白名单和帧大小 |
| 连接与补发 | `C/client/{ChatSession,ClientHandler,ClientDMCC,NettyClient,PendingPacketQueue}.java` | 目标身份、认证就绪、失效回调、队列容量与速度 |
| 中心转发 | `C/server/{ServerHandler,PlayerChatRoute,PublicChatDispatcher}.java`、`C/network/{NetworkManager,SnapshotRequests}.java` | 事件去重、不同目标、远端连接快照、不补画来源普通聊天 |
| Discord | `C/server/discord/{DiscordManager,DiscordEventHandler,DiscordDelivery,DiscordEntities}.java` | 绑定 ID、Webhook、回执、Bot 权限、回复与缓存、允许提及 |
| 绑定和授权 | `C/server/linking/{LinkedAccountManager,LinkFile,OpSyncManager,VerificationCodeManager}.java`、`C/server/discord/{OpLevelResolver,NicknameSyncManager}.java`、`M/linking/{LoginGate,PlayerFreezeManager,MinecraftLinkHandler}.java` | 登录超时、角色映射、解绑、昵称和 OP 回收 |
| 命令与终端 | `C/commands/`、`C/standalone/`、`M/commands/{MinecraftCommands,ConsoleCommands,ConsoleSuggestions}.java` | 入口差异、委托权限、自动补全与响应超时 |
| 监控与翻译 | `C/server/discord/{BotPresenceManager,ChannelUpdateManager,MsptMonitor}.java`、`C/update/`、`M/events/MinecraftServerInfo.java`、`M/translations/` | 轮询、限流、资源缓存及语言回退 |

#### 14.2.1 按 Mixin 注册表排查注入问题

以下按职责列出 `dmcc.mixins.json` 中的全部 16 个类。先找原版方法，再看变换后的调用点。**不要仅凭方法名相同就把不同重载当作同一条路。**

| Mixin | 观察或改写的边界 | 排障重点 |
|---|---|---|
| `MixinMinecraftServer` | 游戏启动、停止前、退出前 | 区分停服提示和实际资源释放 |
| `MixinCommands` | 注册原版命令后注册 `/dmcc` | 当前命令树、权限条件和执行器分别排查 |
| `MixinReloadableServerResources` | 资源加载 future 完成回调 | 事件时机不代表资源重载成功 |
| `MixinServerLoginPacketListenerImpl` | 登录完成前的绑定预检 | 先看原版拒绝原因，再看等待、断开和放行 |
| `MixinServerGamePacketListenerImpl` | 聊天 Consumer、进入玩家广播、限频后的完成点、逐包观察；还负责冻结和命令输入 | 不要为一个聊天冲突改变整个类的优先级，避免影响移动、交互与命令 |
| `MixinPlayerList` | 加入、移除、普通玩家重载转入内部广播、工厂入参、遍历、末端 | 先确认走了玩家重载，再检查内部广播和逐人投递 |
| `MixinDedicatedChat` | 专用服继承的 `getChatDecorator()`，组合 `super` 结果 | 仅观察上下文内的再次装饰；补丁运行时可能改走其他装饰入口 |
| `MixinChatConnection` | 在 `ServerCommonPacketListenerImpl.send` 内观察 `Connection.send` 之后的相关玩家包 | 不把调用前记录当作写出证明；不反查系统消息 |
| `MixinCommandBroadcast` | 命令来源重载和共用内部广播末端 | 只处理相应命令观察范围，不替普通玩家通路授权 |
| `MixinSayCommand`、`MixinEmoteCommands` | 包装原版已解析的消息回调 | 一次解析、保留原版返回值、遵守取消 |
| `MixinMsgCommand` | 明确的全员私信命令及原有发送结束 | 不扩大私聊范围，不主动重解析 |
| `MixinTellRawCommand` | 原命令执行、实际目标、逐人组件和返回数 | 不能拿第一个玩家的结果代表所有人 |
| `MixinGameModeCommand` | 设置模式尝试 | 只记录设置尝试 |
| `MixinPlayerAdvancements` | 发放进度奖励后 | 仍检查展示、公告、完成和世界规则 |
| `MixinServerPlayer` | 死亡方法入口 | 不代表客户端死亡提示可见范围 |

#### 14.2.2 对一条新功能做跨层检查

以增加一种 MC 来源语法为例：先明确它改变的是正文、外层、可点击区域还是通知目标；若它只影响显示，就不应增加网络权限。分别为 `parseLocal`、`parsePublicChat` 与不启用该项的对照写样例。必须检查已存在的父级样式、分段边界、富文本、空目录、与链接相邻和重复执行的情况。如果需要新快照字段，核对 DTO、序列化、首次登录和后续刷新；若只影响中心渲染，不应给子端添加 JDA 依赖。最后用合包而非单模块输出验证。

以增加一个普通事件为例：先确定记录的是尝试还是完成、授权在哪个进程、是否允许重放、接收范围是否真是全服，再选 `MinecraftEvents`、`CoreEvents` 和包类型。决定是否向来源服回显、是否带提及元数据、是否需要新的频道目标和占位符。分别检查单服、多服、空频道和服务器关闭；不要为方便而把新事件套进 `PublicPlayerChat` 或控制台文本。

### 14.3 构建与非实机测试

使用仓库自带 Gradle Wrapper 和 JDK 25。在 Windows PowerShell 中从仓库根目录运行：

```powershell
java -version
.\gradlew.bat :core:test --rerun
.\gradlew.bat :minecraft:fabric:compileJava :minecraft:neoforge:compileJava
.\gradlew.bat :core:mergeJars build
Get-FileHash -Algorithm SHA256 .\build\Discord-MC-Chat-*.jar
git diff --check
```

其他平台使用 `./gradlew`。首次解析构建插件、Mojang 游戏依赖、NeoForge 工件及 Maven 库需要可用的依赖源；缓存齐全后可加 `--offline`。不要在正在运行的正式服务器目录中直接编译或覆盖 JAR。`build` 成功表示任务图成功，不表示实际 Discord 投递已完成。

仓库常驻测试只保留 `SmokeTest`，负责读取并打印程序版本。开发阶段的专项测试留在清理前的 Git 提交中；回查时使用当时配套源码。下面列出扩展验证的建议范围，`build` 不会自动执行整张表。

| 检查层 | 专项验证方法 | 无法单独证明的事项 |
|---|---|---|
| 核心配置与正文 | 生成三种模式，检查空映射与分服覆盖、独立收发、双语键与占位符、多段正文、链接和时间 | 上游是否已经消费同一段格式 |
| 数据与频道 | 测绑定表损坏、写入失败、重载、频道重名与只读、显示词典失效 | 真实 Bot 权限、缓存完整度 |
| 协议与生命周期 | 通过内存 Channel 检查同名连接、乱序响应、不同目标、重放、连接换代和关闭 | 外部 Discord 送达、实际跨机故障 |
| 可用性冒烟 | `SmokeTest` 读取并打印构建版本 | 不能用打印版本证明机器人、登录或 Mixin 生效 |
| 原版组件与准入 | 重复正文、样式继承、过滤、受众和通知票据的正反例 | 完整加载器和第三方 Mixin 的执行顺序 |
| 命令与性能 | 逐人组件、原命令返回值、异步补全超时、历史统计与在线值合并 | 实际服务器负载、第三方命令与玩家接收 |
| 产物核对 | 检查两个入口、`dmcc.mixins.json`、语言、模板、服务描述和 jemoji 数据。用合包类再执行解析与内存编解码 | 客户端可见性和网络送达 |

`SmokeTest` 的 JUnit 报告位于 `core/build/reports/tests/test/`。`NO-SOURCE` 表示任务没有测试源码；`UP-TO-DATE` 表示复用既有输出。

`minecraft/common/src/main/resources/dmcc.mixins.json` 要求 Java 25，开启 `required` 与默认至少匹配一次。更新 Minecraft 时要重新检查回调描述符、玩家/命令重载、内部循环、发送路径和原生返回值。原版与加载器补丁可能使用不同捕获参数顺序，装饰器为空的提前返回必须保留。不能只看原版源码或 Mixin 优先级推断实际结果。优先用原版类和通用 Mixin；若无法分辨第三方意图，先保留拒绝与退让边界，再评估是否有必要单独支持。

#### 从源码到发布候选

- Wrapper 当前指向 Gradle 9.9.4；根工程统一 UTF-8、Java 25、JUnit Platform。仅对版本、许可、构建标识和两种加载器元数据等指定资源展开变量。YAML 原样打包，换行和正则遵循 YAML 转义。`minecraft/common` 使用 `serverOnlyMinecraftJar()`，客户端独有类型不应成为编译依赖。`compileOnly` 提供的 Mixin 注解不等于聊天业务使用了加载器 API。
- Fabric 入口由 `fabric.mod.json` 的 `server` 声明；NeoForge 入口和依赖范围由对应入口类与 `META-INF/neoforge.mods.toml` 描述。两个加载器共用 `dmcc.mixins.json`。`core` 的 manifest 入口是 `com.xujiayao.discord_mc_chat.standalone.StandaloneDMCC`，合并时保留该清单。
- `shadowJar` 合并服务描述并重定位 JDA、Netty、SLF4J、Jackson、OkHttp、jemoji 等依赖与必要资源。`mergeJars` 先放主清单，再放三个游戏模块自己的条目，最后放其余 Shadow 内容并排除重复项；按库保留可用的许可和声明文件；不要用单一 `core:jar` 的输出替代成品。
- `:core:processResources` 在构建时用本地 Git 读取 HEAD 和工作树状态，作为增量构建输入写入 `dmcc_build.properties`。已暂存、未暂存及未忽略的未跟踪文件都算改动；仅有未推送的提交不算。源码 ZIP、没有提交或没有可用 Git 时仍可构建，显示 `unknown`。运行时不调用 Git，也不联网获取提交号。
- `.github/workflows/build.yml` 在 push 时使用 Ubuntu 与 Temurin 25，执行 `clean`、`build`，用提交号前 8 位标记下载归档，JAR 文件名不变。发布前确认合包中 `git.commit` 等于目标提交的完整 ID、`git.dirty=false`，并记录合包 SHA-256。不要把旧包或 `unknown` 构建当作已核实的发布产物。
- 需要新增事件时，先说明它是本地反馈、普通发言、原始命令、执行结果还是独立系统事件；再设计准入、接收者、离线重放、配置、模板和文案。同步补充对应模式的资源与测试，变化的配置版本递增。只改变文档时不调整配置版本。

### 14.4 实机验收清单（与单元测试分开）

在获授权的独立测试环境进行。不要把测试服连接到正常运营的同一个机器人进程；不要把控制台、真实玩家资料、群体提及或私聊作为测试内容。建议用可区分的无害样本和受控账户，保留测试 JAR 的实际哈希及最小配置片段。

| 用例 | 需要独立观察的结果 |
|---|---|
| 无第三方聊天模组，Fabric / NeoForge 分别验证 | 普通签名及允许的无签名玩家聊天正常显示一次；Discord 启用时新增一次。不能用 `/say` 替代此检查 |
| 正常输入与明确拒绝对照 | 正常样本可外发；被拒样本不进入公开事件、发送包、补发队列、跨服或提及通知；保留原有拒绝提示 |
| Vanish、禁言和解禁 | 默认隐身拒绝、允许隐身发言时的其他审核、禁言、解除后恢复；不重放过去被拒的正文 |
| 频道范围与个人偏好 | 管理员频道即使全员都是管理员也不发公共目标；局部频道不外发；个人忽略分别测默认与明确声明，排除者不收到本服补响 |
| 部分/完全过滤和逐人替换 | 发送者能看到副本也不能恢复受限原文；未知替代保留本服行为，不猜公开资格 |
| BCS、Styled Chat 分别开关 | 时间、级别、名字或前缀只出现一次；别名及物品仍在；同一条消息存在至少一种由 DMCC 开关决定的正文效果。另测重复正文、正文在前、有尾缀时的显示与单次转发，及纯系统投递不外发 |
| 单服与两台以上子服 | 对照 Discord 空/启用、跨服关/开、来源提醒关/开，分别统计每台服务器的正文与通知次数 |
| 重入、同文、离线和换目标 | 连发两条同文都保留；中心断开时不吞本服消息；同目标重连不补画和补响，变更目标不串服 |
| 命令与系统事件 | 原生命令返回值与接收范围不变；核对精确 `@a`、私聊、动态组件、独立回显和原始命令日志各自路径 |
| Discord 反向与互动 | 引用、转发、表态、编辑、删除、Webhook 防回环、频道歧义、只读权限与允许提及策略 |

验收应记录“通过、失败、未测、因配置主动退让”，同时描述观察位置。正常公开消息完全丢失、关闭全部本服解析才保住模板、只看到中心日志就认为 Discord 已收到，都不构成通过。对模板兼容和审核保护分别得出结论，再决定是否发布。

<a id="15-reference"></a>
## 15. 完整配置字段速查与组合推演

### 15.1 三种 `config.yml` 模板的字段对照

这里按仓库的 `config_single_server.yml`、`config_standalone.yml`、`config_multi_server_client.yml` 和内置权限条目结构展开所有主配置叶路径（两类映射预设为空，表中仍列出填写时的子字段），分别有 **101、127、15** 个，合并相同路径后为 **131** 个。`[]` 表示数组中每一项的字段；标量列表只列一个路径。“—”表示此模式没有这个键，不应手工补入。`示例值` 和 `示例频道` 表示模板含占位数据或演示条目，不代表已配置可用目标。标量 `version` 和各等级需填整数。`mode.yml` 的两个键见第 2.4 节，双语消息结构另见第 10 节。

#### 15.1.1 基础字段

| 完整路径 | 类型 | 单服 | 中心 | 子端 |
|---|---|---|---|---|
| `version` | 数值 | `4` | `4` | `2` |
| `mode` | 字符串 | `single_server` | `standalone` | `multi_server_client` |
| `language` | 字符串 | 自动检测 | 自动检测 | — |

#### 15.1.2 机器人与发送身份

| 完整路径 | 类型 | 单服 | 中心 | 子端 |
|---|---|---|---|---|
| `discord.bot.token` | 字符串 | 必填 | 必填 | — |
| `discord.bot.enable_status` | 布尔 | `true` | `true` | — |
| `discord.bot.enable_activity` | 布尔 | `true` | `true` | — |
| `discord.chat_channel` | 字符串 | 示例频道 | 示例频道 | — |
| `discord.webhook.enable_fake_user_style` | 布尔 | `true` | `true` | — |
| `discord.webhook.avatar_url` | 字符串 | MC-Heads（§4.4） | MC-Heads（§4.4） | — |
| `discord.allow_mentions` | 列表 | `users` | `users` | — |

#### 15.1.3 事件路由、筛选与回显

| 完整路径 | 类型 | 单服 | 中心 | 子端 |
|---|---|---|---|---|
| `broadcasts.forward_chat_when_sender_is_ignored` | 布尔 | `false` | `false` | — |
| `broadcasts.discord_to_minecraft.chat` | 布尔 | `true` | `true` | — |
| `broadcasts.discord_to_minecraft.reaction` | 布尔 | `true` | `true` | — |
| `broadcasts.discord_to_minecraft.edit` | 布尔 | `true` | `true` | — |
| `broadcasts.discord_to_minecraft.delete` | 布尔 | `true` | `true` | — |
| `broadcasts.discord_to_minecraft.command` | 布尔 | `true` | `true` | — |
| `broadcasts.minecraft_to_discord.server.started` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.minecraft_to_discord.server.stopped` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.minecraft_to_discord.player.join` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.minecraft_to_discord.player.quit` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.minecraft_to_discord.player.chat` | 布尔 | `true` | `true` | — |
| `broadcasts.minecraft_to_discord.player.command` | 字符串 | `""` | `""` | — |
| `broadcasts.minecraft_to_discord.player.die` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.minecraft_to_discord.player.advancement` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.minecraft_to_discord.player.change_game_mode` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.minecraft_to_discord.source.say` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.minecraft_to_discord.source.tell_raw` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.minecraft_to_discord.source.msg` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.minecraft_to_discord.source.me` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `broadcasts.excluded_commands` | 列表 | 12 条（§9） | 12 条（§9） | — |
| `broadcasts.echo_player_command_to_source` | 布尔 | `false` | `false` | — |
| `broadcasts.echo_player_change_game_mode_to_source` | 布尔 | `true` | `true` | — |
| `broadcasts.minecraft_to_minecraft.server.started` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.server.stopped` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.player.join` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.player.quit` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.player.chat` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.player.command` | 布尔 | — | `false` | — |
| `broadcasts.minecraft_to_minecraft.player.die` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.player.advancement` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.player.change_game_mode` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.source.say` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.source.tell_raw` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.source.msg` | 布尔 | — | `true` | — |
| `broadcasts.minecraft_to_minecraft.source.me` | 布尔 | — | `true` | — |

#### 15.1.4 四个解析方向

| 完整路径 | 类型 | 单服 | 中心 | 子端 |
|---|---|---|---|---|
| `message_parsing.discord_to_minecraft.markdown` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.attachments` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.stickers` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.unicode_emojis` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.custom_emojis` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.mentions` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.hyperlinks` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.embeds` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.components` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.timestamps` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.ansi_code_blocks` | 布尔 | `true` | `true` | — |
| `message_parsing.discord_to_minecraft.polls` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_to_discord.custom_emojis` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_to_discord.mentions` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_local.markdown` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_local.unicode_emojis` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_local.custom_emojis` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_local.mentions` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_local.hyperlinks` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_local.timestamps` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_relay.markdown` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_relay.unicode_emojis` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_relay.custom_emojis` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_relay.mentions` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_relay.hyperlinks` | 布尔 | `true` | `true` | — |
| `message_parsing.minecraft_relay.timestamps` | 布尔 | `true` | `true` | — |

#### 15.1.5 监测、控制台与进程管理

| 完整路径 | 类型 | 单服 | 中心 | 子端 |
|---|---|---|---|---|
| `mspt_monitoring.enable` | 布尔 | `true` | `true` | — |
| `mspt_monitoring.interval_seconds` | 数值 | `10` | `10` | — |
| `mspt_monitoring.threshold` | 数值 | `50` | `50` | — |
| `mspt_monitoring.channel` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `console_forwarding.enable` | 布尔 | `true` | `true` | — |
| `console_forwarding.execute_messages_from_channel` | 布尔 | `true` | `true` | — |
| `console_forwarding.filter_regex` | 列表 | 2 条（§9） | 2 条（§9） | — |
| `console_forwarding.channel` | 字符串 | 示例频道 | — | — |
| `channel_updating.interval_minutes` | 数值 | `10` | `10` | — |
| `channel_updating.channel_topic_updating.enable` | 布尔 | `true` | `true` | — |
| `channel_updating.channel_topic_updating.channels` | 列表 | 示例频道列表 | 示例频道列表 | — |
| `channel_updating.voice_channel_updating.enable` | 布尔 | `true` | `true` | — |
| `channel_updating.voice_channel_updating.server_status_channel_id` | 字符串 | 示例频道 | 示例频道 | — |
| `channel_updating.voice_channel_updating.player_count_channel_id` | 字符串 | 示例频道 | 示例频道 | — |
| `check_for_updates.enable` | 布尔 | `true` | `true` | — |
| `check_for_updates.channel` | 字符串 | `"{chat_channel}"` | `"{chat_channel}"` | — |
| `shutdown.graceful_shutdown` | 布尔 | `true` | `true` | — |
| `console_forwarding.channel_for_standalone` | 字符串 | — | `console-dmcc` | — |
| `console_forwarding.channels[].server` | 字符串 | — | 示例值 | — |
| `console_forwarding.channels[].channel` | 字符串 | — | 示例值 | — |

#### 15.1.6 绑定、权限与提醒

| 完整路径 | 类型 | 单服 | 中心 | 子端 |
|---|---|---|---|---|
| `permissions.sync_op_level_to_minecraft` | 布尔 | `false` | `false` | — |
| `permissions.user_mappings[].user` | 字符串 | 空列表 | 空列表 | — |
| `permissions.user_mappings[].op_level` | 数值 | 空列表 | 空列表 | — |
| `permissions.role_mappings[].role` | 字符串 | 空列表 | 空列表 | — |
| `permissions.role_mappings[].op_level` | 数值 | 空列表 | 空列表 | — |
| `account_linking.mention_notifications.enable` | 布尔 | `true` | `true` | — |
| `account_linking.mention_notifications.notify_on_same_server_mentions` | 布尔 | `true` | `true` | — |
| `account_linking.mention_notifications.style` | 字符串 | `title` | `title` | — |
| `account_linking.discord_user_avatar_for_webhooks` | 布尔 | `false` | `false` | — |
| `account_linking.use_discord_role_color_for_mc_chats` | 布尔 | `true` | `true` | — |
| `account_linking.require_linking.enable` | 布尔 | `true` | `true` | — |
| `account_linking.require_linking.unlinked_player_action` | 字符串 | `freeze` | `freeze` | — |
| `account_linking.max_minecraft_accounts_per_discord_user` | 数值 | `1` | `1` | — |
| `account_linking.nickname_sync.enable` | 布尔 | `false` | `false` | — |
| `account_linking.nickname_sync.template` | 字符串 | `+{effective_name}` | `+{effective_name}` | — |
| `permissions.user_mappings[].server_overrides[].server` | 字符串 | — | 空列表 | — |
| `permissions.user_mappings[].server_overrides[].op_level` | 数值 | — | 空列表 | — |
| `permissions.role_mappings[].server_overrides[].server` | 字符串 | — | 空列表 | — |
| `permissions.role_mappings[].server_overrides[].op_level` | 数值 | — | 空列表 | — |

#### 15.1.7 命令最低等级

| 完整路径 | 类型 | 单服 | 中心 | 子端 |
|---|---|---|---|---|
| `permissions.command_levels.console` | 数值 | `0` | `0` | — |
| `permissions.command_levels.help` | 数值 | `-1` | `-1` | `-1` |
| `permissions.command_levels.info` | 数值 | `-1` | `-1` | `-1` |
| `permissions.command_levels.link` | 数值 | `-1` | `-1` | `-1` |
| `permissions.command_levels.links` | 数值 | `4` | `4` | — |
| `permissions.command_levels.log` | 数值 | `4` | `4` | `4` |
| `permissions.command_levels.reload` | 数值 | `4` | `4` | `4` |
| `permissions.command_levels.stats` | 数值 | `-1` | — | `-1` |
| `permissions.command_levels.unlink` | 数值 | `0` | `0` | `0` |
| `permissions.command_levels.update` | 数值 | `-1` | `-1` | `-1` |
| `permissions.command_levels.whitelist` | 数值 | `0` | — | `0` |
| `permissions.command_levels.execute` | 数值 | — | `-1` | — |
| `permissions.command_levels.shutdown` | 数值 | — | `4` | — |

#### 15.1.8 多服连接与名单

| 完整路径 | 类型 | 单服 | 中心 | 子端 |
|---|---|---|---|---|
| `multi_server.connection.host` | 字符串 | — | `127.0.0.1` | `127.0.0.1` |
| `multi_server.connection.port` | 数值 | — | `5000` | `5000` |
| `multi_server.connection.shared_secret` | 字符串 | — | 首次生成 | 必填 |
| `multi_server.servers[].name` | 字符串 | — | 示例值 | — |
| `multi_server.servers[].minecraft_version` | 字符串 | — | 示例值 | — |
| `multi_server.servers[].avatar_url` | 字符串 | — | 示例值 | — |
| `multi_server.servers[].color` | 字符串 | — | 示例值 | — |
| `multi_server.server_name` | 字符串 | — | — | 必填 |

### 15.2 哪些组合最容易产生意外结果

| 想达到的效果 | 需要同时核对的条件 | 仍然不会发生的事 |
|---|---|---|
| 保留本服原生行，只有远服转换 Markdown | 本地 `markdown: false`，中心 `minecraft_relay.markdown: true`，跨服 `player.chat: true`，有另一台活跃子服 | 已被上游消费的星号不会凭空恢复；本服也不会收到中心重排的行 |
| 只在本服增强，不把普通发言送出服 | 正向 `player.chat`、跨服 `player.chat`、同服提醒均关；另查玩家命令、日志和其他事件 | 不会自动停用机器人、命令、更新或账号同步；关闭正向普通聊天后没有来自该频道的动态显示词典 |
| 不公开整句，但需要本服提醒 | 两个公开目标都关，通知总开关与 `notify_on_same_server_mentions` 都开（默认）；中心可达且通过公开准入 | 不向中心送整句，但会实时提交发言者显示名和有限词条。若要求不传任何相关数据，应关来源提醒 |
| 只把 Discord 的普通新消息送进游戏 | 设置 `discord.chat_channel`，反向 `chat` 开，正向 `player.chat` 关；另查互动、命令及其他事件路由 | 只读频道可保留反向；清空绑定会让该频道上的双向普通聊天和互动都失效 |
| 开启多服但不要看到来源服的玩家命令 | Discord 命令目标置空、跨服 `player.command: false`、来源命令回显关，再评估 `source.*`、控制台与斜杠命令播报 | 不会阻止原版执行，也不能保证命令记录从未经过中心 |
| 只让管理角色查询敏感日志 | 提高 `log` 等级，核对中心与所有子端阈值、每服覆盖、控制台与附件接收频道 | 补全结果不授予权限，日志过滤不自动覆盖文件，绑定本身不代表管理员 |

### 15.3 排障记录模板

```text
构建：提交 / JAR SHA-256 / Minecraft / Java / 加载器 / 模组清单
拓扑：来源服 / 独立中心或 Internal / 在线目标 / 频道是否可读可写
输入：普通聊天或具体命令；只保留无害测试标记
策略：审核位置 / 频道类型 / 个人筛选声明 / 掩码 / 命令记录与日志开关
显示：模板标志 / 正文增益开、关对照 / 每位接收者的可见性和颜色偏好
输出：本服新增行 / 审核反馈 / 独立通知 / Discord 实到 / 各远服实到
时序：本地时间和时区 / 断开、登录、重载、补发顺序 / 是否更换目标
结论：已复现 / 未复现 / 未执行 / 配置预期退让；记录依据和仍缺的对照
```

把“本服消息正常”“正文效果正确”“允许公开”“每个目标实际送达”“没有不应有的提醒”作为五项独立结论。这样即使只改变一项配置，下一次对照也能解释差异。
