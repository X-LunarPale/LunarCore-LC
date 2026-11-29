# Use Modules

[简体中文](../zh-CN/MODULES.md) | [GitHub catalog](../../module-market/README.en.md)

A module is a feature set installed separately. The core includes `essentials` basic commands. Install other modules as needed.

## Market

1. Open **Modules → Module market** and search or filter by category.
2. Select **Install** or **Update**. Required modules download together.
3. Fully stop and start the server when **Restart required** appears.
4. Check the **Installed** tab.

The market handles one set of changes at a time. Cancel pending changes to choose again. It offers official modules matching the current core. See [Installation](INSTALL.md) for core upgrades.

On the Installed tab, wait for an enable, disable or reload operation to finish. Disabling requires confirmation; cancelling leaves the module unchanged. Failed reads offer Retry. If a refresh fails, the previous list remains visible and does not confirm the result of the latest operation.

## WebUI Effects

After installing and enabling `lc-webui-effects.jar`, open **Visual effects** in the panel header. **Liquid Glass** and **Full motion** are off by default. Each setting applies to the current browser. The extra animations are disabled when the system requests reduced motion.

## Creator Verification

Update LunarCore, `lc-chat.jar` and `lc-creator.jar` from the same build. Set the hub NPC's click action to run `lc:renzheng` as the clicking player. Players can also use `/renzheng` or `/rz` to open the vanilla Minecraft form. They choose Douyin, Bilibili, Xiaohongshu or WeChat Channels, then enter their account name, public ID and official profile link.

Players can enter their own badge text, such as `Producer Name`, on the application. Once approved, the purple badge appears in public chat and the TAB player list, and players can edit it with `/rz`. In chat, hover over the badge for account details or click it to visit the approved profile. Administrators can review applications and edit and preview each badge in **Creator verification**. Leaving the field empty uses the server default.

For a third-party TAB plugin, add `%lc_creator_badge%` to its player name format. Use `%lc_chat_world_name%` for the world name and `%playerTitle_use%` for the PlayerTitle title. Use `{creator}` to place the badge in the LC chat module's TAB format.

## Player Reports

Update LunarCore and `lc-report.jar` from the same build. Add a [FlashbackServer](https://github.com/Zeffut/FlashbackServer) build compatible with your Paper version to `plugins/`, place `lc-report.jar` in `plugins/LunarCore/modules/`, and start the server.

For Paper 26.3 build 238, the creator and report bundle includes `FlashbackServer-1.2.4-lc.1-paper26.3-b238.jar`. SimplyFlashback keeps its `/replay` command, and the bundled build uses `/flashbackserverreplay` for administration.

Players use `/report` to open an in-game menu, select an online player, and choose a reason. Submitting a report starts recording the reported player and saves the replay after about 30 seconds. If the player disconnects early, the module tries to save what it has recorded. The report is saved even when recording is unavailable.

Panel accounts with `report.review` can open **Player reports** to review entries and download `.zip` replays. With [Flashback](https://modrinth.com/mod/flashback) on the same Minecraft version, place the ZIP in `flashback/replays/` inside your game instance folder, then open it from the Flashback replay list.

## Removal

Removal deletes only the JAR, keeping settings, databases and worlds. Remove dependent modules first. Basic commands cannot be removed through the market.

## Public Downloads and Submissions

The v0.1.0-pre.3 source, module market and release assets are public in [LunarCore-LC](https://github.com/X-LunarPale/LunarCore-LC). Browser downloads and panel installation require neither a GitHub login nor a token.

Everyone can [submit modules](../../CONTRIBUTING.en.md) through a PR or Issues. Authors upload files to their own public Releases; the catalog links to those files. Community modules currently use manual installation. The panel installer offers official modules released with the core.

## Additional Setup

- Building landmarks requires land claims.
- Money rewards, paid land purchases and item sales require economy.
- Anti-cheat needs compatible GrimAC installed separately.
- AI needs a model service address, model name and key.
- Performance optimizations start disabled.
- QQ authentication needs a group and bot connection and does not start automatically.
- Terrain needs `LC-Terrain-Agent.jar` and a startup argument; see [Installation](INSTALL.md).
- The structure management module needs `LunarCoreStructures.jar` installed separately. The generation plugin is not included in the core; see [Structure upgrades](STRUCTURES.md).

After configuring QQ authentication, stop the server, set `modules.qqauth-autostart` to `true` and remove only `qqauth` from `modules.disabled`. Keep other disabled entries. Enabling or reloading may disconnect players.

## Standalone Plugins

`LcMultiverseWeb.jar` and `LcPlayerTitleWeb.jar` belong in `plugins/`, requiring Multiverse and PlayerTitle respectively. They are separate from internal modules and do not include the third-party plugins.
