# LunarCore 琉月

**[v1.0.3 Release](https://github.com/X-LunarPale/LunarCore-LC/releases/tag/v1.0.3)** · Paper 26.4 · Java 25 · [MITNC-1.0](MITNC-1.0) / [retained GPL-3.0-only](LICENSE-GPL-3.0)

MITNC-1.0 covers authorized original work. Combined core artifacts and other GPL-covered material retain their existing permissions. See [License](#license).

**Note: Most of this project is created by AI and their Agents such as GPT-6.1-Sol, GPT-6-Astra, Claude-Opus-5.5, Deepseek-V4.1-Flash! Most have passed manual testing!**

If you encounter any issues, please **submit an issue!**

[简体中文](README.md) | [Releases](https://github.com/X-LunarPale/LunarCore-LC/releases) | [Install and upgrade](docs/en-US/INSTALL.md) | [GitHub module market](module-market/README.en.md) | [Contribute](CONTRIBUTING.en.md)

LunarCore 琉月 (LC) provides basic commands and a web panel for Minecraft survival servers. Install economy, land claims, chat, AI and other features separately.

## Install

1. Download [LunarCore-1.0.3.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/LunarCore-1.0.3.jar) and place it in the server's `plugins/` folder.
2. Start the server and wait for its libraries to download.
3. Open `http://127.0.0.1:8765` on the server computer. Follow the console login instructions and change the password.
4. Install features under **Modules → Module market**, then fully restart.

The core includes basic commands, the panel, accounts, database access and operation logs. Optional module JARs belong in `plugins/LunarCore/modules/`, not directly in `plugins/`.

Upgrading keeps existing modules, settings, databases and worlds. Stop and back up first; see [Install and upgrade](docs/en-US/INSTALL.md).

## Features

| Area | Features |
|---|---|
| Core | Web panel, players, console, accounts, roles, optional two-step verification |
| Basic commands | Flight, healing, items, workstations, time, weather and kits |
| Survival | Economy, daily rewards, land claims, votes, journal, building landmarks |
| Players | Teleportation, chat and multiple AI characters, titles, scoreboard |
| Protection | Punishments, anti-xray, GrimAC settings, game permissions, QQ authentication |
| Server | Worlds, terrain, performance, server-list text |
| Panel appearance | Optional Liquid Glass and Full motion with separate switches |

## LuckPerms Permissions

In-game permissions use official **LuckPerms**. The LC permission module bridges the WebUI to LuckPerms; user, group, inheritance and temporary-permission changes are saved directly to LP.

Place LuckPerms in `plugins/`, install **LuckPerms bridge** from the LC module market, then fully restart. On Windows, run `.\tools\install-luckperms.ps1 -ServerDirectory "D:\Minecraft"` to download the latest release. Use `/lp` for in-game administration. LC command permissions use `lc.*`; existing permission-module records are imported when the bridge first connects. See [Permissions](docs/en-US/PERMISSIONS.md).

## Module Market

The [GitHub module market](module-market/README.en.md) provides descriptions and individual downloads. The panel supports installation, updates, removal and cancellation. It handles one set of changes at a time and downloads required modules together. Fully restart when **Restart required** appears. Removal keeps settings and data.

The public repository and module downloads need no token. Everyone can [submit community modules](CONTRIBUTING.en.md) through a PR or the Issues form. See [Modules](docs/en-US/MODULES.md).

## Guides

- [Panel, AI and QQ authentication](docs/en-US/USAGE.md)
- [FAQ and current limitations](docs/en-US/FAQ.md)
- [Release notes](docs/en-US/RELEASE.md)
- [Development and builds](DEVELOPMENT.en.md)
- [Documentation and historical records](docs/README.en.md)

Third-party compatibility, terrain rendering and multiplayer behavior still need target-server checks. A sudden crash may require manual reconciliation of economy and land records; see the FAQ.

## License

Original LunarCore code is available under [MITNC-1.0 (MIT + NO CLAUDE)](MITNC-1.0) where its copyright holders have authorized those terms. The license allows commercial use and excludes Anthropic and the other parties listed in Section 2.

The API, combined core artifacts, terrain module, performance module (including the LagFixer port), QQAuth, structures web bridge and GPL contributions without permission to relicense retain [GPL-3.0-only](LICENSE-GPL-3.0) permissions. The core includes its API, essentials module and WebUI. Existing combined distributions and their corresponding source retain GPL permissions, to which the MITNC exclusion does not apply. Separately licensed files and [third-party code](THIRD-PARTY-NOTICES.md) retain their own terms. Earlier releases keep their original licenses. Releases include corresponding source. See the [scope record](docs/zh-CN/LICENSE-MIGRATION.md).
