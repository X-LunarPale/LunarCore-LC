# LunarCore v1.0.3

[简体中文](../zh-CN/RELEASE.md) | [Home](../../README.en.md)

This release targets Paper 26.4 and Java 25. Start with the [core JAR](https://github.com/X-LunarPale/LunarCore-LC/releases/download/v1.0.3/LunarCore-1.0.3.jar). For upgrades, stop the server, back up your data, update the core and installed modules together, then restart.

- Fixes teleport requests moving players out of caves to the surface by preserving a safe exact destination.
- Menus hide buttons for unregistered commands while retaining placeholders. The WebUI accepts punishment durations in Chinese.
- AstrBot bridge 2.3.11 separates group notification and mute synchronization errors from successful game server heartbeats to prevent false outage alerts.
- Includes editable chest menus through `/cd` and `/menu`, with authentication options for command login or the custom login screen.
- Applies the scoped license update from PR #28. Authorized original work uses [MITNC-1.0](../../MITNC-1.0). Combined core artifacts and other retained scopes continue to provide [GPL-3.0-only](../../LICENSE-GPL-3.0) permissions. See [License scope](../zh-CN/LICENSE-MIGRATION.md).
- Fixes release packaging after the license file rename, verifies license contents inside JARs and includes `SHA256SUMS` for downloaded assets.

## Attachments

| File | Purpose |
|---|---|
| `LunarCore-1.0.3.jar` | Core for `plugins/` |
| `lc-*.jar` | Optional modules for `plugins/LunarCore/modules/` |
| `lc-webui-effects.jar` | Optional Liquid Glass and Full motion |
| `LunarCore-modules-1.0.3.zip` | Official optional modules and the structure management module |
| `LunarCore-1.0.3-source.zip` | Source and build files |
| `LunarCore-1.0.3.zip` | Core, modules, source and installation guide |
| `LC-Terrain-Agent.jar` | Terrain startup agent, placed in the server directory |
| `lc-structures-web.jar` | Structure management; download the generation plugin separately |
| `LcMultiverseWeb.jar`, `LcPlayerTitleWeb.jar` | Optional standalone plugins |
| `module-market.json` | Module versions, dependencies and downloads |
| `MITNC-1.0`, `LICENSE-GPL-3.0`, `LICENSE-SCOPE.md` | Full license texts and scope |
| `SHA256SUMS` | SHA-256 checksums for release assets |

See [Installation](INSTALL.md) for upgrade steps and [Modules](MODULES.md) for optional features.

## v1.0.0 history

- Updated native terrain generation, performance controls, world management, anti-cheat presets and inventory icons. Terrain requires the matching `LC-Terrain-Agent.jar`.
- Redesigned sign-in, navigation, dashboard and console. Search with Ctrl / Cmd + K, compare five metrics at a point in time, and use Enter or Shift + Enter to navigate log matches.
- Forms support per-field undo and save feedback. Confirmation dialogs fit wide screens and wrap long text on phones.
- The core includes essential commands. Install other modules as needed. External dependencies such as the structures generator, LuckPerms, GrimAC and replay services are separate downloads.

## v0.2.0 history

- QQ group administration adds `cx <@mention or player>` lookup and mute, ban, kick, unmute and unban commands, including durations and reasons. The game server makes the final authorization decision for bot administrators, genuine group administrators and game-server administrators. Verification and account recovery remain in the original binding group.
- Punishment, report submission and report closure events can notify the management group. Notifications remain queued until delivery is acknowledged and resume after bot outages; notification retries do not repeat game punishments. Only mute/unmute mirror QQ group restrictions; bans, kicks and warnings send notifications only.
- The report panel adds open/closed status and a resolution. Authorized administrators can close a case with an operator and timestamp; repeated closure cannot overwrite the result. Offline reporters receive their pending result notice after joining.
- The LC WebUI QQAuth account table shows freeze, pending recovery, administrator lock, login, ban and mute states together, with punishment reasons, operators, creation and expiry times. An account's latest 20 punishment records load on demand. Unavailable punishment state is marked unknown, and account UUIDs are hidden.
- Player inventories use bundled Minecraft item textures across storage, hotbar, armor and offhand. Unknown materials show a question mark instead of a generic icon pretending to identify the item.
- The existing AstrBot bridge updates to 2.3.0 with a configuration view and editable message templates for commands, player lookup, server status, punishments, reports, alarms and errors. Templates support safe previews, field validation and restoring defaults. An empty token replacement keeps the existing secret; management and verification groups remain separate settings.
- All AstrBot replies and proactive notifications require Markdown; the legacy `reply_markdown` option cannot disable it. QQ Official sends native Markdown and requires an actual returned message ID before reporting success. Permission and API failures are recorded without silently falling back to plain text. OneBot rendering remains adapter-dependent.

## Other 0.2.0 Updates

- NPC RTP gains independent daily periods, time zones and overnight opening windows per world, with a WebUI editor and current entry state. Access is checked at entry and before the final teleport. Restart/reload reconciliation uses the current clock; existing NPC state commands can run through open/close hooks and are retried on failure. Ordinary `/rtp` keeps its existing behavior.
- Player management gains a visual online inventory covering storage, hotbar, armor and offhand. Existing items support color-code or MiniMessage names, amounts, damage and enchantments up to level 255. Stack limits and enchantment applicability/conflicts are validated; custom data is read-only.
- Inventory reading and editing use separate `core.players.inventory.view` and `core.players.inventory.manage` permissions. Saves require confirmation and compare the slot version on the game thread. Offline players or changed items reject stale writes, and audits include before/after data.
- WebUI motion is organized across pages, sidebars, menus, dialogs and controls, including cleanup during rapid navigation and reduced-motion/low-performance fallbacks. Player lists and inventory editing gain mobile layouts with adjusted touch targets, scrolling and dialog sizes.
- Existing `/ec` and `/echest` open the vanilla personal ender chest. A configurable clickable join entry and default personal permission are added; viewing or modifying another player's chest still requires separate authorization.
- The existing QQAuth/AstrBot bridge adds `/账号状态`, `/紧急冻结`, `/解除冻结`, `/恢复 <code>` and `/查询`. Freeze and pending-recovery states persist. Recovery requires connecting to the game for a code, then submitting it from the bound QQ account in the original verification group; password login is still required afterward. Codes expire, are single-use and limit failed attempts. Administrator locks remain independent.
- Server status marks expired metrics unavailable. AstrBot can independently poll main-thread heartbeats, TPS and MSPT, then send sustained-incident, restart and recovery notices to the configured management group with cooldowns.
- Fixes shared-Nether returns from extreme-terrain and other worlds falling back to `world`. Successful entry saves the source-world UUID; default returns restore it while retaining vanilla coordinates and portal searches. Unloaded sources cancel the return, and management teleports do not reuse stale origins. Players already in the Nether before upgrading must re-enter to establish a record.
- New installation of LagFixer and inventory rollback plugins is cancelled. No additional third-party plugin dependency is introduced.

See [Usage](USAGE.md) for operation and deployment details. The target game server, existing AstrBot bridge and actual third-party portal/NPC integration still require environment verification.

## Previous Version: 0.1.0-pre.3

- The optional WebUI effects module adds separate **Liquid Glass** and **Full motion** switches under **Visual effects** in the panel header. Both are off by default, and each browser remembers its own settings.
- Liquid Glass gives the sign-in form, floating header, and appearance menu clearer edges. Panel content passes under the header as you scroll, so you can see it bend at the edge.
- Full motion adds spring transitions to page changes, tabs, menus, dialogs, mobile navigation and common controls. It skips the extra animations when the system requests reduced motion.
- The dashboard displays several trend charts together. The module list shows versions, statuses and details again. The console shows how many logs match the filter, and the server page links to management tools.
- The WebUI uses shadows to mark selections, with softer corners and updated spring animations.
- Delegated operators can run only allowed commands in the Web console. Panel administrators can adjust `commands.web-allow` and `commands.web-deny` in `config.yml`. Denied commands take priority.
- NPCs can send players to a random spot in a specified world. The update fixes safe landing searches for `/back` and allows per-world `/rtp` ranges.
- Fixes terrain world loading and Multiverse integration. Nether and End access can be restricted per world.
- Adds scheduled maintenance settings and fixes display issues in chat, the player list and the scoreboard.

## Upgrade

A full server restart is required. Stop the server, replace the core and any modules being updated with matching versions, and keep existing settings, databases, account bindings and worlds. Do not apply this update through hot reload. Fully start the server and check Modules. AstrBot deployments can update their existing bridge to 2.3.11 from `modules/lc-qqauth/bridge/astrbot_plugin_qqauth/` in the source archive. No new third-party plugin is required.

QQ Official user and group identities are not shared between different appids. Openids received by another bot cannot be substituted into existing bindings. Group mute synchronization requires the original appid's platform route, a valid binding, actual member information and sufficient bot permissions. Proactive notifications also require the group to allow bot messages. Unmatched identities, unsupported APIs and missing permissions must be reported as unsynchronized or failed, never as success.

Terrain still needs `-javaagent:LC-Terrain-Agent.jar` before `-jar` in the Java command. Fully restart after updating the agent.
