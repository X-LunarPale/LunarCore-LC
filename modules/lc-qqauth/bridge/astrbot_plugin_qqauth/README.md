# QQAuth for AstrBot

Version 2.3.10 targets LunarCore LC 0.2.0 with a configurable catalog of default QQ messages.
The bridge supports all-group administration, punishment and report notifications, and QQ mute synchronization.

Version 2.2 adds own-account `/账号状态`, emergency `/紧急冻结`,
`/解除冻结`, one-use `/恢复 <8-digit code>` and server `/查询`.
Recovery is supported in the original binding group; replies never echo the code.
The game connection screen supplies codes, with a default 300-second lifetime and
five incorrect attempts. Optional private recovery requires matching sender identities;
QQ Official private/group openids may differ.

Independent health polling is off by default. Set `monitor_enabled` and the
management group's `monitor_session` (`platform_id:GroupMessage:group_id`) for alerts
covering sustained low TPS/high MSPT, stalled main-thread heartbeats, bridge outages,
process restarts and recovery. It uses `/qqauth/monitor` with the existing token and
port. Defaults: poll every 5 seconds, performance duration 60 seconds, outage duration
15 seconds, repeat cooldown 300 seconds. Stale metrics are unavailable; connection
failure is not claimed to prove a server crash.

For a QQ Official alert group, enable `monitor_qq_official_group` and use the
bot's `group_openid` in the session. Allow proactive bot messages in that QQ group.

[简体中文说明](README.zh-CN.md)

This plugin connects QQ Official and OneBot/NapCat group messages in AstrBot to the QQAuth module on your Minecraft server. It handles `/验证`, `/解绑`, and `/改密`. It does not use AstrBot's AI model for verification codes.

## Set up

1. On the Minecraft server, enable QQAuth with `integration.mode: astrbot`. Set `integration.group-id` to the group number for OneBot/NapCat or `group_openid` for QQ Official. The module generates `integration.astrbot.token` on first startup; keep it private. Reload the module after editing its config.
2. Install this public repository from AstrBot's plugin page using its [GitHub URL](https://github.com/X-LunarPale/astrbot_plugin_qqauth), or place this repository at `data/plugins/astrbot_plugin_qqauth/` and restart AstrBot. For a ZIP upload, keep `astrbot_plugin_qqauth/` as the top-level directory.
3. In AstrBot's plugin settings, set `group_id` to the same group ID and `qqauth_token` to the module's token. The token field is hidden in AstrBot settings.
4. If both programs run directly on the same machine, leave `qqauth_url` at `http://127.0.0.1:12312/qqauth/group`. If AstrBot runs in Docker or on another host, `127.0.0.1` points to AstrBot itself: use the game server's reachable address and configure QQAuth's `integration.astrbot.bind-address` accordingly. Keep the endpoint on a trusted network or use HTTPS.
5. Send `/验证 000000` in the configured QQ group. The server should respond that the code is invalid. Then test a real code displayed when joining Minecraft. Verification/account actions stay in the original group; public `/查询` and authorized moderation commands work in all connected groups.

The bridge port defaults to `12312` and is separate from the Web panel, game and RCON ports. Forward or open that port when connecting from another host. A URL pointing to the Web or RCON port cannot reach this bridge.

Keep QQAuth in `astrbot` mode when AstrBot uses OneBot/NapCat. QQAuth's `onebot` mode connects directly to OneBot without this plugin. QQ Official group and user openids are different from group and QQ numbers; changing adapters does not convert existing bindings.

## Settings

| Setting | Meaning |
|---|---|
| `qqauth_url` | QQAuth HTTP address; default port is `12312`. A missing path becomes `/qqauth/group` |
| `qqauth_token` | Token from `integration.astrbot.token` on the Minecraft server |
| `group_id` | Exact group number or QQ Official `group_openid` also set on the server |
| `bind_prefix`, `unbind_prefix`, `password_reset_prefix` | Optional group command names; aliases are translated to QQAuth's `/验证`, `/解绑`, `/改密` |
| `timeout_seconds` | Request timeout; default 5 seconds |
| `tls_ca_file` | Optional CA file for a trusted HTTPS certificate |
| `error_reply` | Group reply when the server cannot be reached; set to empty to stay silent |
| `moderation_enabled` | Enable all-group admin lookup/mute/ban/kick/unmute/unban commands |
| `group_mute_sync_enabled` | Mirror only game MUTE/UNMUTE to QQ groups |
| `identity_routes` | JSON object mapping the original binding group to its original bot platform ID |
| `known_group_sessions` | Optional JSON array of confirmed `platform:GroupMessage:group` sessions |
| `template_*` | Markdown templates for commands, lookup, server status, punishment, reports, alarms and errors |

## Group Administration

Use `cx <@mention or player>`, `/mute <target> <duration> [reason]`,
`/ban <target> [duration] [reason]`, `/warn <target> [reason]`, `/kick <target> [reason]`,
`/unmute <target> [reason]`, or `/unban <target> [reason]`. Chinese aliases are
`禁言/封禁/警告/踢出/解除禁言/解封`. The game server parses durations (`s/m/h/d/w/month/y`).
Mentions use typed `At.qq` components, never display text pretending to be a QQ identity.

Omitting the ban duration makes the game ban permanent. Use `--` before a permanent ban reason starting with a number.
The management group receives the warning result. For `warn @member`, only the issuing bot
sends the public `template_warning` message in the originating group. The template's `{player}`
field becomes a native mention, with no additional warning from another bot.
Warnings by player name go to the group set in `player_mute_notice_session`.
QQ-only warnings count separately per group.
QQ Official bots use app-specific identities. A warning by player name with only a different
app's binding available displays the player's game name in the public notice.
The management group receives results rather than public warnings; commands there use the
configured player group when a matching recipient identity is available.
OpenIDs are used only in native mentions. Existing custom warning text is preserved.

Bot administrators, genuine adapter-supplied group owners/admins, or game-server
administrators may act; the game server makes the final authorization decision.
Stable platform/group/message/action request IDs prevent duplicate game punishments.
The endpoint is `POST /qqauth/moderation`, sharing the existing token and port.

For `/mute` and `/unmute`, the game server authorizes and resolves the target first.
The bridge then applies the restriction in the receiving QQ group before syncing a
uniquely bound game account. A real `@` of an unbound member affects only that group.
Player names require a known identity route to the current bot. The platform determines
whether a target can be muted. The issuing group receives a Markdown receipt with the
group action and game sync results. Successful punishments are reported to the
configured management group.

With `group_mute_sync_enabled` and a bridge token, game `/mute` and `/unmute`
sync to a bound player's QQ identity even when management alerts are disabled.

Set `player_mute_notice_session` to the player group's `platform_id:GroupMessage:group_id`
to announce game-origin mutes and unmutes there. Edit `template_player_mute_notice` in
the Markdown template editor. The public fields are the server, player, action, time,
and mute status.

Monitor polling consumes punishment/report events and sends `ack_ids` only after
the configured destinations receive their notifications and required QQ synchronization finishes.
Explicit unsupported/permission failures are reported accurately; transient failures retry.
Retries never call the game punishment endpoint. Delivered IDs and mute leases persist
in `data/plugin_data/astrbot_plugin_qqauth/group-sync.json` without tokens.

Only MUTE/UNMUTE affect QQ restrictions; bans, kicks and warnings are notifications.
OneBot checks the bot's group role and calls `set_group_ban`. QQ Official reuses its authenticated
client to call `/v2/groups/{group}/restrict_chat_setting`. The restriction response determines
the result of the command.
Openids only route within the original bot application/platform ID. Configure
`identity_routes` and optionally `known_group_sessions`; received real group events
also add known groups. No unsupported group enumeration or cross-app mapping is assumed.

Native mute windows are limited to 30 days and renewed near expiry for longer/permanent
game or group-only mutes. Automatic unmute requires a matching game punishment and
the same expiry as the plugin's saved restriction. A direct group unmute uses the
current group administrator's command and retains penalties for other bound accounts.

AstrBot's logs give short connection hints without printing tokens or verification codes: HTTP 401 means mismatched token; 404 usually means a wrong path or port; refused connections usually mean QQAuth is not running or the host/port is wrong; timeouts suggest port forwarding, firewall or network issues. The game server logs its actual listening address. On a request failure, players only receive the configured `error_reply`.

## Test

From the repository root, run:

```sh
python -B -m unittest discover -s tests -p test_bridge.py -v
```

These tests use a local HTTP server, not a real QQ group. Real QQ messages and the Minecraft join flow still need a live check.

Copyright (c) 2026 QQAuth contributors. See [LICENSE](LICENSE).

## Configuration View (2.3.0)

On AstrBot builds supporting plugin views, open **QQAuth 桥接配置** from the plugin's
details or **Extensions**. The view uses the existing Dashboard login and plugin
view authorization; it does not open another port.

The page edits the bridge URL, original verification group, all command aliases,
error reply, identity routes, management session and monitoring thresholds.
Search **消息模板** to edit individual Markdown messages, including validation failures,
permissions, player and server status, punishment and report notices, and monitoring alerts.
The editor previews the result, lists the available placeholders, and can restore the
default for each message. The same defaults are available as `template_*` entries in
AstrBot's plugin settings. Responses from older game modules use their supplied Markdown
in the general command or status format.
The token is write-only: leaving its replacement field empty preserves the current
value. Management and verification groups are separate settings. Changing the alert
target preserves the verification group and existing account bindings.
Saving calls `AstrBotConfig.save_config()` and applies monitoring settings immediately,
restarting the monitor's observations.

Status includes monitor activity, bridge connectivity, recent polling, available
TPS/MSPT and notification results. Unsampled, stopped or stale states never display
old performance metrics. **Send test alert** uses the saved management session and
the existing plugin `_send_alert()` path, even when monitoring is disabled.
QQ Official groups must still allow proactive bot messages.

All replies and notifications require Markdown. The legacy `reply_markdown` field
is retained for config compatibility and cannot disable it. QQ Official sends
`msg_type: 2` directly through its authenticated client, retaining reply `msg_id/msg_seq`
and native proactive routing rules. A real returned message ID is required for success;
permission failures are recorded, with no silent plain-text fallback. OneBot retains
its adapter's existing rendering.

Templates allow `{content}`, `{server_name}`, `{player}`, `{action}`, `{reason}`,
`{operator}`, `{created_at}`, `{expires_at}`, `{duration}`, `{status}`, `{sync_status}`,
`{report_id}`, `{reporter}`, `{target}`, `{description}`, `{resolution}`.
Only trusted game-formatted `{content}` remains Markdown; other values are escaped.
Expressions, attribute access and format directives are rejected. Report case numbers
display their first eight characters.

The host-injected `window.AstrBotPluginView` SDK calls authenticated APIs under
`/api/v1/plugins/extensions/astrbot_plugin_qqauth/`:

| Method and Endpoint | Purpose |
|---|---|
| `GET status` | Current configuration without the token, plus monitoring state |
| `POST settings` | Validate and persist existing settings; omitted or empty tokens are preserved |
| `POST test-alert` | Send a fixed test notification using the saved management session |
| `GET templates` | Template types, supported fields and preview examples |

From the LunarCore-LC repository root:

```sh
python -B -m unittest discover -s modules/lc-qqauth/bridge -p test_bridge.py -v
```

With Playwright and Chromium already available, run
`python -B modules/lc-qqauth/bridge/verify_webui.py` for desktop/mobile form checks.
This uses a mock host SDK and never sends actual QQ messages.
