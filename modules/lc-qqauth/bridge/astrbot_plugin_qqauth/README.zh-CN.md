# QQAuth 的 AstrBot 插件

2.3.10 支持在 AstrBot 配置中编辑 QQ 默认消息，对应 LunarCore LC 0.2.0。这个插件把 AstrBot 的 QQ 群消息转给 Minecraft 服务器上的 QQAuth，支持 QQ 官方机器人和 OneBot/NapCat。支持自助验证、账号安全、公开服务器查询和群管理命令。

## 安装

1. 在游戏服的 QQAuth 配置中，把 `integration.mode` 设为 `astrbot`。`integration.group-id` 填验证群 ID：OneBot/NapCat 填群号，QQ 官方机器人填 `group_openid`。首次启动会生成 `integration.astrbot.token`；不要把它发到群里。改完服务器配置后重载 QQAuth 模块。
2. 在 AstrBot 插件页面填写[本仓库地址](https://github.com/X-LunarPale/astrbot_plugin_qqauth)安装；也可以把仓库放进 `data/plugins/astrbot_plugin_qqauth/` 后重启 AstrBot。若上传 ZIP，压缩包内第一层应是 `astrbot_plugin_qqauth/`。
3. 打开 AstrBot 的插件设置，把 `group_id` 填成相同的群 ID，把 `qqauth_token` 填成游戏服生成的密钥。密钥输入框会隐藏内容。
4. AstrBot 和游戏服都直接运行在同一台机器时，默认地址 `http://127.0.0.1:12312/qqauth/group` 可用。**如果 AstrBot 在 Docker 或另一台机器，不能照用 127.0.0.1**；请填游戏服对 AstrBot 可访问的地址，同时调整游戏服的 `integration.astrbot.bind-address`，只对可信网络开放。
5. 在指定群里发送 `/验证 000000`，应收到“验证码无效”之类的回复。然后用玩家进服时获取的真实验证码测试。自助验证与账号安全限原绑定群，`/查询` 和授权管理命令支持机器人接入的所有群。

QQAuth 的桥接默认端口是 `12312`，与 Web 面板、游戏、RCON 端口互相独立。跨机器还需映射或开放这个端口。若地址填的是 Web 或 RCON 端口，修改 URL 并不能把它变为 QQAuth 接口。

AstrBot 使用 OneBot/NapCat 时，游戏服仍选择 `integration.mode: astrbot`。QQAuth 的 `onebot` 模式是由游戏服直连 OneBot，不经过本插件。QQ 官方机器人的 `group_openid` 和用户 openid 与群号、QQ 号不是同一个身份；更换接入方式不会自动转换旧绑定。

## 配置项

| 项目 | 填什么 |
|---|---|
| `qqauth_url` | QQAuth HTTP 地址，默认端口 `12312`；省略路径时自动补齐 `/qqauth/group` |
| `qqauth_token` | 游戏服 `integration.astrbot.token` 的值 |
| `group_id` | 与游戏服 `integration.group-id` 相同的群号或 QQ 官方群 ID |
| `bind_prefix`、`unbind_prefix`、`password_reset_prefix` | 群里的命令名称；改成别名后插件会转换成服务器识别的三个命令 |
| `timeout_seconds` | 连接等待时间，默认 5 秒 |
| `tls_ca_file` | 使用自建 HTTPS 证书时可填受信任证书文件 |
| `error_reply` | 连接失败时给群里的提示；留空则不回复 |
| `account_status_prefix`、`emergency_freeze_prefix`、`unfreeze_prefix`、`recovery_prefix`、`server_status_prefix` | 账号查询、冻结、申请解冻、提交恢复码和服务器状态命令的别名 |
| `monitor_enabled`、`monitor_session` | 启用独立监控并指定管理群会话；默认关闭。会话格式为 `平台ID:GroupMessage:群ID` |
| `monitor_qq_official_group` | 管理群使用 QQ 官方机器人时开启，并填写该机器人收到的 `group_openid`。群设置需允许机器人主动发言 |
| `monitor_interval_seconds` | 轮询间隔，默认 5 秒 |
| `monitor_min_tps`、`monitor_max_mspt` | 性能阈值，默认 TPS 15、MSPT 60 |
| `monitor_sustain_seconds`、`monitor_failure_seconds` | 性能异常和心跳/连接异常持续时长，默认 60 秒、15 秒 |
| `monitor_cooldown_seconds` | 同一异常重复通知间隔，默认 300 秒 |
| `moderation_enabled`、`lookup_prefix`、`mute_prefix`、`ban_prefix`、`warn_prefix`、`kick_prefix`、`unmute_prefix`、`unban_prefix` | 启用管理命令及各命令别名 |
| `group_mute_sync_enabled` | 是否同步游戏禁言；不把游戏封禁或踢出同步成 QQ 群禁言 |
| `identity_routes` | JSON 对象，把原绑定群 ID 指向原绑定机器人的平台 ID |
| `known_group_sessions` | 可选 JSON 数组，填已经确认的 `平台ID:GroupMessage:群ID`，与收到真实群消息时记录的群合并 |
| `template_*` | 命令、查询、处罚、举报、告警和错误消息的 Markdown 模板 |

## 群管理与处罚同步

所有接入群支持 `cx <@QQ 或玩家名>`、`/禁言 <目标> <时长> [原因]`、
`/封禁 <目标> [时长] [原因]`、`/警告 <目标> [原因]`、`/踢出 <目标> [原因]`、
`/解除禁言 <目标> [原因]` 和 `/解封 <目标> [原因]`。也支持 `mute`、`ban`、`warn`、`kick`、`unmute`、`unban`。
游戏服解析 `s/m/h/d/w/month/y` 和永久值。
提及身份只读取真实的 `At.qq` 组件，文本 `@12345` 不会被当成 QQ 身份。

省略封禁时长时，游戏账号会被永久封禁。数字开头的原因可以在前面加 `--`。
警告只发送通知并累计次数。已绑定玩家使用游戏服的警告记录，未绑定成员按 QQ 群单独计数。
管理组接收处罚结果。`warn @成员` 仅由执行指令的机器人在来源群发送一次 `template_warning` 警告，
模板中的 `{player}` 会替换为原生 @，其他机器人不再另发一份。现有自定义警告正文保留。
按游戏名发起的警告发送到 `player_mute_notice_session` 指定的交流群，包含原因和累计次数。
若按游戏名警告时，绑定身份仅属于另一个 QQ 官方机器人，交流群会在警告中显示游戏名。
在管理组发起命令时，警告仅在能确认对应成员身份的情况下发送到配置的玩家交流群。
管理组仍仅接收结果。OpenID 只用于生成原生 @。

机器人管理员、适配器返回的真实群主/群管理员，以及游戏服授权管理员满足任一项即可；
最终权限仍由游戏服核对。QQ 官方成员角色接口未开放或无权限时，不把消息文字或昵称当作管理员。
每次操作以原平台、群、消息 ID 和动作生成稳定请求 ID，重发事件不会再次处罚游戏玩家。
管理接口为同 token、同端口的 `POST /qqauth/moderation`。

`/禁言` 和 `/解除禁言` 由游戏服预检权限和目标，再执行当前 QQ 群操作。当前群操作成功后，
桥接向唯一绑定的游戏账号同步。真实 `@` 未绑定成员仅操作当前群。玩家名需要能定位到
当前机器人在群中的对应身份。目标能否禁言由平台决定。发起群会收到包含群操作和游戏服
同步结果的 Markdown 回执，成功处罚由配置的管理组接收通知。

开启 `group_mute_sync_enabled` 并设置桥接密钥后，即使关闭管理组告警，游戏服执行
`/mute` 或 `/unmute` 也会同步到玩家绑定的 QQ 群身份。

为 `player_mute_notice_session` 填写玩家交流群的 `平台ID:GroupMessage:群ID` 后，
游戏服禁言和解除禁言会在该群发布 Markdown 公告。可在消息模板页编辑「玩家交流群禁言公告」，
使用服务器、玩家、操作、时间和禁言状态字段。

监控启用后，`POST /qqauth/monitor` 同时读取处罚与举报事件。通知送达已配置的群，
且群同步已完成或准确记录为不支持/无权限后才发送 `ack_ids`。网络错误会重试，
本地已送达记录防止确认丢失或重启后重复通知。重试不调用游戏处罚接口。

只有 `MUTE/UNMUTE` 尝试群禁言，`BAN/KICK/WARN/UNBAN/UNWARN` 只通知。
OneBot 核对机器人的群角色后调用 `set_group_ban`。QQ 官方复用已认证客户端调用
`POST /v2/groups/{group}/restrict_chat_setting`，当前群操作以平台响应为准。

QQ 官方 openid 只在原机器人应用内复用，不跨平台 ID 猜测身份。
例如 `identity_routes` 可填 `{"原绑定群openid":"原绑定机器人平台ID"}`，
`known_group_sessions` 可填 `["原绑定机器人平台ID:GroupMessage:其他群openid"]`。
只尝试同平台内已经配置或收到真实消息的群；不会声称已枚举官方未提供的群列表。
QQ 官方和 OneBot 单次禁言最多 30 天，长期或永久的游戏或群聊禁言会在窗口接近到期时续期，
游戏处罚的真实期限保持不变。原绑定应用或群成员权限不足时无法代替官方授权。

同步状态保存在 AstrBot 工作目录下的
`data/plugin_data/astrbot_plugin_qqauth/group-sync.json`，包含已知群、发送记录和本插件施加的禁言窗口，
不含桥接 token。后台解除禁言仅处理匹配原处罚 ID、且群中到期时间仍符合本插件记录的窗口。
直接群命令执行当前群操作，并保留同一 QQ 下其他游戏账号的有效禁言。

连接失败时看 AstrBot 日志：`HTTP 401` 表示密钥不一致，`HTTP 404` 通常是路径或端口错误，“连接被拒绝”通常是 QQAuth 未启动或地址、端口不对，“请求超时”通常是端口映射、防火墙或网络不通。游戏服启动日志会显示实际监听地址。日志不会打印密钥和验证码。

## 冻结与恢复

`/紧急冻结` 只作用于发送者在当前群绑定的账号。`/解除冻结` 后仍无法进入游戏，玩家需连接服务器，在连接拒绝页获取 8 位恢复码，再使用绑定 QQ 在原验证群发送 `/恢复 <验证码>`。回复不回显验证码。默认 300 秒过期、一次性使用、最多错误 5 次，重连不重置这些限制。验证成功后还须重新连接并输入登录密码，管理员封禁或锁定不会因此解除。

可选私聊 `/恢复` 沿用配置的绑定群，仍要求发送者与原绑定标识完全相同；QQ 官方私聊与群场景的 openid 可能不同，身份不能对应时使用群内提交。

## 服务器监控

启用 `monitor_enabled` 并填写实际管理群 `monitor_session` 后，插件独立轮询同地址的 `/qqauth/monitor`，沿用原 token，无需新增端口。即使 Minecraft 主线程卡住仍可读取心跳年龄；游戏进程退出时由 AstrBot 的连接失败判定告警。

持续低 TPS、高 MSPT、主线程心跳中断、桥接不可达、进程重启和异常恢复会通知管理群。指标过期时显示暂不可用。网络故障与服务器停止不能单凭连接失败区分，通知会据实标为桥接不可达。未配置目标会话时不发送告警。重载插件会重建监控状态；监控需在 AstrBot 本身正常运行时工作。

## 本地测试

在仓库根目录运行：

```sh
python -B -m unittest discover -s tests -p test_bridge.py -v
```

这些测试只使用本机临时 HTTP 服务；实际 QQ 群和玩家进服流程仍需接入后验证。

由 QQAuth 协作者共同开发，许可见 [LICENSE](LICENSE)。

## 可视化配置（2.3.0）

在支持插件可视化视图的 AstrBot 中，打开插件详情页的「QQAuth 桥接配置」，
也可从「扩展功能」进入。页面沿用 AstrBot 的 Dashboard 登录和插件视图鉴权，
不单独监听端口。

页面可修改桥接地址、原验证群、命令别名、失败回复、管理路由、管理组会话和监控阈值。
在「消息模板」中搜索条目，可分别编辑验证失败、权限提示、账号与服务器状态、处罚、举报和运行告警。
每条 Markdown 消息都可以预览、查看可用变量或恢复默认，也能在 AstrBot 原生插件配置中修改对应的 `template_*`。
旧版游戏服返回的文字仍可套用通用命令或状态格式。替换桥接密钥的字段留空时保留原值。
管理组会话与验证群分别保存，调整告警目标不会变更验证群或已有账号绑定。
保存通过 `AstrBotConfig.save_config()` 落盘并立即应用，监控状态会重新计算。

「运行状态」显示监控是否运行、桥接连接、最近轮询、可用 TPS/MSPT 和通知结果。
未采样、停止监控或心跳过期时不展示旧性能指标。「发送测试告警」向已保存的管理组发送
配置的测试消息，沿用插件 `_send_alert()` 和 AstrBot 的当前机器人连接。
发送失败会保留错误提示。QQ 官方管理群仍须允许机器人主动发言。

所有命令回复与主动通知始终使用 Markdown。`reply_markdown` 仅保留旧配置兼容，设为 false 也不降级。
QQ 官方消息直接使用已认证客户端发送 `msg_type: 2` 和 `markdown`，
回复保留原消息 ID 与序号，主动通知遵循原适配器的群场景与主动发言开关。
只有官方返回真实消息 ID 才认定送达；Markdown 权限不足会记录发送失败，绝不悄悄改成纯文本。
OneBot 沿用其现有消息渲染能力。

模板字段包括 `{content}`、`{server_name}`、`{player}`、`{action}`、`{reason}`、`{operator}`、
`{created_at}`、`{expires_at}`、`{duration}`、`{status}`、`{sync_status}`、`{report_id}`、
`{reporter}`、`{target}`、`{description}` 和 `{resolution}`。`{content}` 保留游戏服已经排版的回复，
其余动态值会转义 Markdown；不支持表达式、属性访问或格式指令。举报编号展示前 8 位。

页面通过宿主注入的 `window.AstrBotPluginView` 调用以下插件 API；
实际请求路径前缀为 `/api/v1/plugins/extensions/astrbot_plugin_qqauth/`：

| 方法与路径 | 用途 |
|---|---|
| `GET status` | 读取不含密钥的配置和监控状态 |
| `POST settings` | 验证并保存现有配置字段，省略或留空的密钥保持原值 |
| `POST test-alert` | 使用当前已保存的管理组会话发送测试告警 |
| `GET templates` | 获取可编辑的消息类型、字段列表和预览示例 |

在 LunarCore-LC 仓库根目录运行桥接测试：

```sh
python -B -m unittest discover -s modules/lc-qqauth/bridge -p test_bridge.py -v
```

本机已有 Playwright 和 Chromium 时，可运行 `python -B modules/lc-qqauth/bridge/verify_webui.py`
检查桌面和手机页面。浏览器测试使用宿主接口替身，不向实际 QQ 群发送消息。
