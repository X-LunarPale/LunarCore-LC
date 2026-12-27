# LunarCore 琉月 Module Market

[简体中文](README.md) | [Installation](../docs/en-US/MODULES.md) | [All downloads](https://github.com/X-LunarPale/LunarCore-LC/releases/tag/v1.0.3)

Public downloads require no login or token. [Community modules](community/) · [Submit a module](../CONTRIBUTING.en.md) · [Submission form](https://github.com/X-LunarPale/LunarCore-LC/issues/new?template=module-submission.yml)

These modules are for LunarCore **v1.0.3**, Java 25 and Paper 26.4. The core includes basic commands. Install other modules as needed.

## Install

Use **Modules → Module market** in the panel. For manual installation, stop the server and put module JARs in `plugins/LunarCore/modules/`, then start. Do not place them directly in `plugins/`.

Replace older files instead of keeping duplicate JARs. Removal can keep settings and data. Install required dependencies together.

## Survival

| Module | Purpose | Download |
|---|---|---|
| Economy | Balances, transfers, rankings and optional Vault support | [lc-economy.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-economy.jar) |
| Daily rewards | Check-in rewards; money rewards need economy | [lc-signin.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-signin.jar) |
| Land claims | Claims, members and protection; paid purchases need economy | [lc-land.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-land.jar) |
| Gameplay votes | Vote on gameplay changes | [lc-vote.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-vote.jar) |
| Exploration journal | Record biomes, advancements and fishing | [lc-journal.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-journal.jar) |
| Building landmarks | Submit and review builds; requires land | [lc-landmarks.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-landmarks.jar) |

## Players

| Module | Purpose | Download |
|---|---|---|
| Teleportation | Homes, requests, warps and spawn | [lc-teleport.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-teleport.jar) |
| Chat and AI | Messages, mail, chat formats, multiple AI characters and memory | [lc-chat.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-chat.jar) |
| Creator verification | In-game applications, panel review and badges; requires Chat and AI | [lc-creator.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-creator.jar) |
| Titles | Create, grant, revoke and equip titles | [lc-titles.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-titles.jar) |
| Scoreboard | Sidebar and top information bar | [lc-scoreboard.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-scoreboard.jar) |

## Protection

| Module | Purpose | Download |
|---|---|---|
| Punishments | Bans, mutes, warnings and history | [lc-ban.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-ban.jar) |
| Player reports | In-game reports, panel review and optional FlashbackServer replays | [lc-report.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-report.jar) |
| Anti-xray | Paper settings and mining alerts | [lc-antixray.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-antixray.jar) |
| Anti-cheat | GrimAC status and settings; install GrimAC separately | [lc-anticheat.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-anticheat.jar) |
| Game permissions | Groups, temporary permissions and checks | [lc-permissions.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-permissions.jar) |
| QQ authentication | Group and account authentication; starts disabled | [lc-qqauth.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-qqauth.jar) |

## Server

| Module | Purpose | Download |
|---|---|---|
| Worlds | Create, load, unload and configure worlds | [lc-world.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-world.jar) |
| Terrain | Separate worlds, climate and terrain search; requires the [startup agent](../modules/lc-terrain/README.en.md) | [lc-terrain.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-terrain.jar) |
| Performance | Metrics, cleanup and optional optimizations, initially disabled | [lc-performance.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-performance.jar) |
| Server list | Description text, colors and variables | [lc-motd.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-motd.jar) |
| WebUI effects | Switch on Liquid Glass and Full motion separately under Visual effects in the panel header | [lc-webui-effects.jar](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/lc-webui-effects.jar) |

## Other Downloads

- [Core](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/LunarCore-1.0.3.jar)
- [All optional modules](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/LunarCore-modules-1.0.3.zip)
- [Corresponding source](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/LunarCore-1.0.3-source.zip)

Multiverse and PlayerTitle management integrations are standalone plugins for `plugins/` and need their respective third-party plugins. See [Modules](../docs/en-US/MODULES.md).

## Publishing and Contributions

Everyone can publish a module: upload its JAR to your public Release, then add its entry under `community/` through a PR or use the Issues form. Provide purpose, supported versions, dependencies, license, source and download links. Run the included catalog checker before submitting.

The official modules above support in-panel installation. Community modules use manual installation. Catalog entries are merged through PRs without a repository access token. The [project license](../MITNC-1.0) specifies where MITNC-1.0 applies and which modules retain GPL v3. Community modules have their own licenses.
