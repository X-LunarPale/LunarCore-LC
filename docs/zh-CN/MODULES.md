# 模块使用

[English](../en-US/MODULES.md) | [GitHub 模块目录](../../module-market/README.md)

模块是一组可单独安装的功能。核心内置 `essentials` 基础命令，其他模块按需安装。

## 使用市场

1. 进入“模块管理 → 模块市场”，搜索或选择分类。
2. 点击“安装”或“更新”，必需的依赖模块会一起下载。
3. 出现“等待重启”后，完整停止并重新启动服务器。
4. 回到“已安装”确认状态。

每次只处理一组变更。可先“取消变更”再重新选择。市场只提供与当前核心匹配的官方模块；更新核心见[安装与升级](INSTALL.md)。

在“已安装”页启用、禁用或重载模块时，请等待当前操作完成。禁用需要确认，取消不会修改模块。列表读取失败会显示“重试”；更新失败时仍显示上次读取的模块，不能据此判断本次操作结果。

## WebUI 外观增强

安装并启用 `lc-webui-effects.jar` 后，在面板顶部的“外观效果”菜单分别开启“液态玻璃”和“全动效”。两项默认关闭，选择保存在当前浏览器。系统开启“减少动态效果”时会停用新增动效。

## 创作者认证

将同一次构建的核心、`lc-chat.jar` 和 `lc-creator.jar` 一起更新。把主城 NPC 的点击动作设为以点击者的身份执行 `lc:renzheng`，玩家点击 NPC 即可打开原版游戏表单，也可直接使用 `/renzheng` 或 `/rz`。玩家选择抖音、哔哩哔哩、小红书或微信视频号，再填写平台账号名、公开 ID 和官方主页链接。

申请时可选填自己的前缀，例如 `producerP名`。通过后，玩家的公开聊天和 TAB 显示紫色前缀，玩家也可用 `/rz` 修改。在聊天中把光标放在标识上可查看账号资料，点击可打开主页。管理员在面板的“创作者认证”中审核，并可逐条修改和预览前缀。留空时显示服务器的默认前缀。

使用第三方 TAB 插件时，将 `%lc_creator_badge%` 加到该插件的玩家名格式中。世界名可用 `%lc_chat_world_name%`，PlayerTitle 称号可用 `%playerTitle_use%`。使用 LC 聊天的玩家列表时可在格式中用 `{creator}` 指定认证前缀的位置。

## 玩家举报

将同一次构建的核心与 `lc-report.jar` 一起更新。把兼容当前 Paper 版本的 [FlashbackServer](https://github.com/Zeffut/FlashbackServer) 放入 `plugins/`，把 `lc-report.jar` 放入 `plugins/LunarCore/modules/`，然后启动服务器。

Paper 26.3 build 238 可使用创作者与举报构建包所附的 `FlashbackServer-1.2.4-lc.1-paper26.3-b238.jar`。已安装 SimplyFlashback 时可保留它的 `/replay`，兼容版的管理命令为 `/flashbackserverreplay`。

玩家用 `/report` 打开游戏内菜单，选择在线玩家和举报原因。提交时开始录制被举报者，约 30 秒后保存回放。被举报者中途退出时会尝试保存已录制的部分。录制不可用时，举报记录仍会保留。

有 `report.review` 权限的面板账号可在“玩家举报”中查看记录并下载 `.zip`。在同版本的 Minecraft 客户端安装 [Flashback](https://modrinth.com/mod/flashback)，将压缩包原样放入该游戏实例的 `flashback/replays/` 目录，再从 Flashback 回放列表中打开。

## 卸载

卸载只移除 JAR，不删除模块配置、数据库和世界。仍被其他模块依赖时，需先卸载依赖者。基础命令不能在市场卸载。

## 公开下载与投稿

v0.1.0-pre.3 的源码、模块市场与发布附件位于公开仓库 [LunarCore-LC](https://github.com/X-LunarPale/LunarCore-LC)。网页下载和面板安装无需登录 GitHub，也不需要令牌。

所有人都可以通过 PR 或 Issues [投稿模块](../../CONTRIBUTING.md)。社区作者在自己的公开 Release 上传文件，市场目录提供下载链接。社区模块目前需手动安装；面板一键安装提供与核心一起发布的官方模块。

## 需要额外配置的功能

- 建筑地标必须安装领地模块。
- 签到的金币奖励、付费领地购买和出售物品需要经济模块。
- 反作弊需要另装兼容的 GrimAC。
- AI 需要模型服务地址、模型名与密钥。
- 性能优化默认关闭。
- QQ 认证需要群号与机器人连接，安装后不会自动启用。
- 地形模块需要 `LC-Terrain-Agent.jar` 和启动参数，见[安装说明](INSTALL.md)。
- 结构美化管理模块需要另装 `LunarCoreStructures.jar`，生成插件不包含在核心中，见[结构美化](STRUCTURES.md)。

QQ 认证配置完成后，停服把 `modules.qqauth-autostart` 设为 `true`，并仅从 `modules.disabled` 中移除 `qqauth`，保留其他禁用项。启用或重载可能断开玩家连接。

## 独立插件

`LcMultiverseWeb.jar` 与 `LcPlayerTitleWeb.jar` 放入 `plugins/`，分别需要 Multiverse 或 PlayerTitle。它们不是内部模块，也不包含第三方插件本体。
