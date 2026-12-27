<h1 style="text-align:center">LunarCore 琉月核心</h1>

**[v1.0.3 正式版](https://github.com/X-LunarPale/LunarCore-LC/releases/tag/v1.0.3)** · Paper 26.4 · Java 25 · [MITNC-1.0](MITNC-1.0) / [保留的 GPL-3.0-only](LICENSE-GPL-3.0)

MITNC-1.0 适用于已获授权的原创内容。核心组合制品及其他 GPL 范围继续保留原授权，详见[许可说明](#许可)。

**注意：本项目绝大多数由AI-Agent创作！已通过插件及其模块装载兼容性人工测试！**

若出现问题，请**及时提交issue**！

[English](README.en.md) | [发行列表](https://github.com/X-LunarPale/LunarCore-LC/releases) | [安装与升级](docs/zh-CN/INSTALL.md) | [GitHub 模块市场](module-market/README.md) | [参与开发](CONTRIBUTING.md)

LunarCore 琉月 为 Minecraft 生存服务器提供基础命令和网页管理面板。经济、领地、聊天与 AI 等功能可以单独安装。

## 安装

1. 下载 [LunarCore-1.0.3.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/LunarCore-1.0.3.jar)，放入服务端的 `plugins/`。
2. 启动服务器，等待依赖下载完成。
3. 在服务器所在电脑打开 `http://127.0.0.1:8765`，按控制台提示登录并修改密码。
4. 在“模块管理 → 模块市场”安装需要的功能，下载完成后完整重启。

核心只包含基础命令模块，以及面板、账号、数据库和操作记录。附加模块 JAR 放在 `plugins/LunarCore/modules/`，不能直接放入 `plugins/`。

旧版升级会保留已有模块、配置、数据库和世界。先停服并备份，步骤见[安装与升级](docs/zh-CN/INSTALL.md)。

## 功能

| 范围 | 功能 |
|---|---|
| 核心 | 网页管理、玩家管理、控制台、账号与角色、可选两步验证 |
| 基础命令 | 飞行、治疗、物品、工作台、时间、天气与礼包 |
| 生存 | 经济、签到、领地、玩法投票、探索手册、建筑地标 |
| 玩家 | 传送、聊天与多 AI、称号、计分板 |
| 保护 | 处罚、反矿透、GrimAC 配置、游戏权限、QQ 认证 |
| 服务器 | 世界管理、宏伟地形、性能、服务器列表文字 |
| 面板外观 | 选装液态玻璃和全动效，两项可分别开启 |

## LuckPerms 权限

游戏权限使用官方 **LuckPerms**。LC 权限模块提供 WebUI 桥接，面板中的用户、权限组、继承和临时授权直接保存到 LuckPerms。

将官方 LuckPerms 放入 `plugins/`，在 LC 模块市场安装“LuckPerms 权限桥接”，然后完整重启。Windows 可运行 `.\tools\install-luckperms.ps1 -ServerDirectory "D:\Minecraft"` 下载最新版。游戏内使用 `/lp` 管理权限，LC 命令节点统一为 `lc.*`；旧权限模块的数据会在首次连接后迁入 LP。详见[权限设置](docs/zh-CN/PERMISSIONS.md)。

## 模块市场

[GitHub 模块市场](module-market/README.md) 提供模块说明和独立下载。面板支持安装、更新、卸载与取消变更；每次处理一组变更，需要的依赖会一起下载。显示“等待重启”后，完整重启即可应用。卸载保留模块配置和数据。

公开仓库与模块下载无需令牌。所有人均可[提交社区模块](CONTRIBUTING.md)，也可通过 Issues 填表投稿。详见[模块使用](docs/zh-CN/MODULES.md)。

## 使用文档

- [面板、AI 与 QQ 认证](docs/zh-CN/USAGE.md)
- [常见问题与当前限制](docs/zh-CN/FAQ.md)
- [本版更新](docs/zh-CN/RELEASE.md)
- [开发与构建](DEVELOPMENT.md)
- [文档目录](docs/README.md)

与第三方插件的兼容、地形显示和多人游戏体验仍需在目标服务器确认；突然崩溃时经济与领地记录可能需要人工核账，详见常见问题。

## 许可

经权利人授权的 LunarCore 原创代码采用 [MITNC-1.0（MIT + NO CLAUDE）](MITNC-1.0)。该许可允许商业使用，但不向 Anthropic 及第 2 条列明的其他主体授权。

API、核心组合制品、地形模块、性能模块（含 LagFixer 移植）、QQAuth、结构美化桥接模块及未获改证授权的 GPL 贡献仍保留 [GPL-3.0-only](LICENSE-GPL-3.0) 许可。核心包含 API、基础模块和 WebUI，既有组合制品及对应源码保留 GPL 授权，MITNC 排除条款不适用于这些 GPL 授权。另有许可声明的文件和[第三方代码](THIRD-PARTY-NOTICES.md)保留原许可。已发布版本的许可不变，发布附件包含对应源码。具体范围见[迁移说明](docs/zh-CN/LICENSE-MIGRATION.md)。
