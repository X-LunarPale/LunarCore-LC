# QQAuth for AstrBot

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
5. Send `/验证 000000` in the configured QQ group. The server should respond that the code is invalid. Then test a real code displayed when joining Minecraft. Other groups and ordinary chat are ignored.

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

AstrBot's logs give short connection hints without printing tokens or verification codes: HTTP 401 means mismatched token; 404 usually means a wrong path or port; refused connections usually mean QQAuth is not running or the host/port is wrong; timeouts suggest port forwarding, firewall or network issues. The game server logs its actual listening address. On a request failure, players only receive the configured `error_reply`.

## Test

From the repository root, run:

```sh
python -B -m unittest discover -s tests -p test_bridge.py -v
```

These tests use a local HTTP server, not a real QQ group. Real QQ messages and the Minecraft join flow still need a live check.

Copyright (c) 2026 QQAuth contributors. See [LICENSE](LICENSE).

## Configuration View (2.2.2)

On AstrBot builds supporting plugin views, open **QQAuth 桥接配置** from the plugin's
details or **Extensions**. The view uses the existing Dashboard login and plugin
view authorization; it does not open another port.

The page edits the bridge URL, original verification group, all command aliases,
error reply, Markdown switch, management session and monitoring thresholds.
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

`reply_markdown` defaults to `true` for replies and alerts when supported by the
message object. Older message objects retain their existing sending behavior.

The host-injected `window.AstrBotPluginView` SDK calls three authenticated APIs under
`/api/v1/plugins/extensions/astrbot_plugin_qqauth/`:

| Method and Endpoint | Purpose |
|---|---|
| `GET status` | Current configuration without the token, plus monitoring state |
| `POST settings` | Validate and persist existing settings; omitted or empty tokens are preserved |
| `POST test-alert` | Send a fixed test notification using the saved management session |

From the LunarCore-LC repository root:

```sh
python -B -m unittest discover -s modules/lc-qqauth/bridge -p test_bridge.py -v
```

With Playwright and Chromium already available, run
`python -B modules/lc-qqauth/bridge/verify_webui.py` for desktop/mobile form checks.
This uses a mock host SDK and never sends actual QQ messages.
