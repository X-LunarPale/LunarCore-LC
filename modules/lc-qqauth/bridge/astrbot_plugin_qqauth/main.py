"""QQAuth AstrBot bridge. Copyright (c) 2026 QQAuth contributors.
SPDX-License-Identifier: MIT. See LICENSE.
"""
import asyncio
import hashlib
import inspect
import json
import math
import os
import re
import socket
import ssl
import string
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import quote, urlsplit, urlunsplit

from astrbot.api import AstrBotConfig, logger
from astrbot.api.event import AstrMessageEvent, MessageChain, filter
from astrbot.api.message_components import At, Plain
from astrbot.api.star import Context, Star
from astrbot.api.web import error_response, json_response, request


COMMANDS = (("bind_prefix", "验证"), ("unbind_prefix", "解绑"),
            ("password_reset_prefix", "改密"), ("account_status_prefix", "账号状态"),
            ("emergency_freeze_prefix", "紧急冻结"), ("unfreeze_prefix", "解除冻结"),
            ("recovery_prefix", "恢复"), ("server_status_prefix", "查询"))
DEFAULT_URL = "http://127.0.0.1:12312/qqauth/group"
DEFAULT_SERVER_NAME = "LunarCore 琉月"
PLUGIN_NAME = "astrbot_plugin_qqauth"
VERSION = "2.3.11"
MAX_RESPONSE_BYTES = 1048576
MAX_MUTE_WINDOW = 30 * 86400
MODERATION_COMMANDS = (
    ("lookup_prefix", "lookup", "cx", ("cx",)),
    ("mute_prefix", "mute", "/禁言", ("禁言", "mute")),
    ("ban_prefix", "ban", "/封禁", ("封禁", "ban")),
    ("warn_prefix", "warn", "/警告", ("警告", "warn")),
    ("kick_prefix", "kick", "/踢出", ("踢出", "kick")),
    ("unmute_prefix", "unmute", "/解除禁言", ("解除禁言", "unmute")),
    ("unban_prefix", "unban", "/解封", ("解封", "unban")),
)
PUNISHMENT_ACTIONS = {"MUTE", "BAN", "KICK", "UNMUTE", "UNBAN", "WARN", "UNWARN"}
TEMPLATE_FIELDS = ("content", "server_name", "player", "action", "reason", "operator",
                   "created_at", "expires_at", "duration", "status", "sync_status",
                   "report_id", "reporter", "target", "description", "resolution")
PLAYER_NOTICE_FIELDS = ("server_name", "player", "action", "created_at", "status")
WARNING_FIELDS = ("server_name", "player", "reason", "warning_count")
WARNING_MENTION_PLACEHOLDER = "\0qqauth-warning-member\0"
CONFIG_SCHEMA = json.loads((Path(__file__).parent / "_conf_schema.json").read_text(encoding="utf-8"))
DEFAULT_ERROR_REPLY = CONFIG_SCHEMA["error_reply"]["default"]
TEMPLATES = {key.removeprefix("template_"): spec for key, spec in CONFIG_SCHEMA.items()
             if key.startswith("template_")}
TEMPLATE_SAMPLE = {"content": "命令已处理。",
                   "server_name": DEFAULT_SERVER_NAME, "player": "Player_Name",
                   "action": "禁言", "reason": "违反群聊规则", "operator": "管理员",
                   "created_at": "2026-12-04 12:00:00", "expires_at": "2026-12-04 13:00:00",
                   "duration": "1 小时", "status": "已处理", "sync_status": "已同步", "warning_count": "2",
                   "report_id": "42", "reporter": "Reporter", "target": "Player_Name",
                   "description": "聊天刷屏", "resolution": "已核实并处理",
                   "command": "/验证", "time": "2026-12-04 12:00:00",
                   "last_normal": "2026-12-04 11:59:00", "elapsed_seconds": "60",
                   "metrics": "TPS：14.2，MSPT：85.0", "conditions": "TPS 持续偏低",
                   "tps": "19.9", "mspt": "33.4", "group_status": "已禁言", "game_status": "已禁言",
                   "other_line": "\n🔗 **其他群**：已同步", "reason_line": "\n📝 **原因**：违反群聊规则",
                   "error_detail": "机器人无群管理权限", "group_reminder": "已在绑定群 @ 玩家",
                   "event_type": "服务器通知", "details": "📋 **状态**：🟢 在线\n👥 **玩家**：3 / 30",
                   "accounts": "👤 **账号**：Player_Name\n📋 **状态**：🟢 在线 · 已登录",
                   "states": "🟢 在线 · 已登录", "online": "3", "maximum": "30", "uptime": "2 小时",
                   "version": "26.4", "amount": "2", "count": "2", "value": "19.9",
                   "units": "2 小时 3 分钟", "remaining": "1 天", "qq": "示例 QQ",
                   "players": "Player_Name、Builder_02", "duration_line": "\n⏱ **时长**：1 小时",
                   "warning_line": "\n📋 **累计警告**：2 次"}
TEMPLATE_FIELD_LABELS = {
    "accounts": "账号列表", "action": "处罚动作", "amount": "时间数量", "command": "命令",
    "conditions": "异常原因", "content": "消息正文", "count": "数量", "created_at": "发生时间",
    "description": "举报内容", "details": "服务器详情", "duration": "时长", "duration_line": "时长行",
    "elapsed_seconds": "持续秒数", "error_detail": "错误详情", "event_type": "事件类型",
    "expires_at": "到期时间", "game_status": "游戏服结果", "group_reminder": "群提醒结果",
    "group_status": "当前群结果", "last_normal": "上次正常时间", "maximum": "人数上限",
    "metrics": "运行指标", "mspt": "MSPT", "online": "在线人数", "operator": "操作者",
    "other_line": "其他群结果行", "player": "玩家名", "players": "玩家列表", "qq": "绑定 QQ",
    "reason": "原因", "reason_line": "原因行", "remaining": "剩余时长", "report_id": "举报编号",
    "reporter": "举报人", "resolution": "处理结果", "server_name": "服务器名称", "states": "账号状态",
    "status": "状态", "sync_status": "同步结果", "target": "对象", "time": "时间", "tps": "TPS",
    "units": "时长组合", "uptime": "运行时长", "value": "数值", "version": "游戏版本",
    "warning_count": "累计警告次数", "warning_line": "警告次数行",
}
NUMERIC_SETTINGS = {
    "monitor_interval_seconds": (1, 60), "monitor_min_tps": (0, 20),
    "monitor_max_mspt": (1, 60000), "monitor_sustain_seconds": (1, 3600),
    "monitor_failure_seconds": (1, 3600), "monitor_cooldown_seconds": (1, 86400),
    "timeout_seconds": (1, 60),
}


def template_preview_scenarios():
    def message(kind, **args):
        return {"message_key": kind, "message_args": args}

    def joined(separator, *items):
        return {"items": list(items), "join": separator}

    def scenario(label, **args):
        return {"label": label, "args": args}

    def wrapped(kind, scenarios):
        return [scenario(example["label"], content=message(kind, **example["args"]))
                for example in scenarios]

    def duration(*units):
        return message("status_duration", units=joined(" ", *(
            message("status_duration_" + unit, amount=amount) for unit, amount in units)))

    player = TEMPLATE_SAMPLE["player"]
    reason = TEMPLATE_SAMPLE["reason"]
    server_name = DEFAULT_SERVER_NAME
    logged_in = message("status_online_logged_in")
    offline = message("status_offline")
    account_rows = [
        scenario("在线且已登录", player=player, states=joined(" · ", logged_in)),
        scenario("已冻结", player=player, states=joined(" · ", message("status_frozen"), offline)),
        scenario("已封禁", player=player, states=joined(" · ",
                 message("status_account_banned", reason=reason, remaining=duration(("day", 1))), offline)),
    ]
    account_scenarios = [scenario(example["label"], server_name=server_name,
                         accounts=joined("\n\n", message("status_account_row", **example["args"])))
                         for example in account_rows]

    server_online = {
        "online": 3, "maximum": 30, "tps": message("status_server_tps_value", value="19.90"),
        "mspt": message("status_server_mspt_value", value="33.40"), "uptime": duration(("hour", 2), ("minute", 3)),
        "version": message("status_server_version_value", version=TEMPLATE_SAMPLE["version"]),
    }
    unavailable = message("status_value_unavailable")
    server_missing_metrics = {**server_online, "tps": unavailable, "mspt": unavailable}
    server_scenarios = [
        scenario("服务器在线", server_name=server_name, details=message("status_server_online", **server_online)),
        scenario("数据暂不可用", server_name=server_name, details=message("status_server_stale")),
        scenario("部分指标不可用", server_name=server_name,
                 details=message("status_server_online", **server_missing_metrics)),
    ]

    lookup_rows = [
        scenario("已绑定玩家", player=player, states=joined(" · ", logged_in),
                 qq=message("status_lookup_qq_value", qq="示例 QQ")),
        scenario("已禁言玩家", player="Builder_02", states=joined(" · ", offline,
                 message("status_lookup_muted", reason=reason, remaining=duration(("minute", 30)))),
                 qq=message("status_lookup_qq_unbound")),
    ]
    lookup_scenarios = [
        scenario("已绑定玩家", server_name=server_name,
                 players=joined("\n\n", message("mod_lookup_row", **lookup_rows[0]["args"]))),
        scenario("多条查询结果", server_name=server_name,
                 players=joined("\n\n", *(message("mod_lookup_row", **row["args"]) for row in lookup_rows))),
    ]

    alarm_time = {"time": TEMPLATE_SAMPLE["time"], "last_normal": TEMPLATE_SAMPLE["last_normal"]}
    alarm_scenarios = [
        scenario("性能下降", **alarm_time, elapsed_seconds=60,
                 conditions=joined("；", message("alarm_low_tps"), message("alarm_high_mspt")),
                 metrics=message("alarm_metrics", tps=14.2, mspt=85)),
        scenario("心跳中断", **alarm_time, elapsed_seconds=15, conditions=message("alarm_heartbeat"),
                 metrics=message("alarm_metrics_unavailable")),
    ]
    mute_scenarios = [
        scenario("禁言成功", server_name=server_name, player=player, action=message("label_action_mute"),
                 group_status=message("mute_applied"), game_status=message("mute_applied"),
                 other_line=joined("\n", "", message("mute_other_line", sync_status=message("sync_success"))),
                 reason_line=joined("\n", "", message("mute_reason_line", reason=reason))),
        scenario("群权限不足", server_name=server_name, player=player, action=message("label_action_mute"),
                 group_status=message("mute_native_failure", error_detail=message("sync_permission_denied")),
                 game_status=message("mute_not_applied")),
    ]
    warning_receipt = message("mod_result_warn", server_name=server_name, reason=reason,
                              player=message("warning_unbound_player"),
                              warning_line=message("mod_warn_count", count=2))
    return {
        "command": [
            scenario("验证成功", content=message("auth_bind_success", player=player, command="验证")),
            scenario("恢复成功", content=message("auth_recovery_success")),
        ],
        "lookup": wrapped("mod_lookup", lookup_scenarios),
        "server_status": wrapped("status_server", server_scenarios),
        "error": [scenario("管理操作繁忙", content=message("moderation_busy"))],
        "status_account": account_scenarios,
        "status_account_row": account_rows,
        "status_server": server_scenarios,
        "status_server_online": [scenario("指标齐全", **server_online),
                                 scenario("部分指标不可用", **server_missing_metrics)],
        "mod_lookup": lookup_scenarios,
        "mod_lookup_row": lookup_rows,
        "alarm_incident": alarm_scenarios,
        "alarm": [*wrapped("alarm_incident", alarm_scenarios),
                  scenario("测试告警", content=message("alarm_test", time=alarm_time["time"]))],
        "mute_result": mute_scenarios,
        "warning_route_result": [
            scenario("已送达玩家交流群", content=warning_receipt, group_reminder=message("warning_route_delivered")),
            scenario("仅在来源群提醒", content=warning_receipt,
                     group_reminder=message("warning_route_source_mentioned")),
            scenario("缺少群成员身份", content=warning_receipt, group_reminder=message("warning_route_unmapped")),
        ],
    }


def validate_settings(current, changes):
    """Validate a complete candidate before touching the live configuration."""
    if not isinstance(changes, dict) or any(key not in CONFIG_SCHEMA for key in changes):
        raise ValueError("配置格式无效或包含不支持的字段")
    candidate = {key: current.get(key, spec.get("default", ""))
                 for key, spec in CONFIG_SCHEMA.items()}
    supplied = dict(candidate)
    supplied.update(changes)
    for key, value in supplied.items():
        spec = CONFIG_SCHEMA[key]
        label = spec["description"]
        if spec["type"] == "bool":
            if not isinstance(value, bool):
                raise ValueError(label + "必须为开关值")
        elif spec["type"] in ("int", "float"):
            minimum, maximum = NUMERIC_SETTINGS[key]
            if (isinstance(value, bool) or not isinstance(value, (int, float))
                    or not minimum <= value <= maximum
                    or (spec["type"] == "int" and not isinstance(value, int))):
                raise ValueError(label + f"须在 {minimum} 至 {maximum} 之间")
        else:
            maximum_length = 8192 if key.startswith("template_") else 4096 if key == "qqauth_token" else 2048
            if not isinstance(value, str) or len(value) > maximum_length:
                raise ValueError(label + "格式无效或过长")
            value = value.strip()
            if key == "qqauth_token" and not value:
                continue
        candidate[key] = value
    candidate["qqauth_url"] = bridge_url(candidate["qqauth_url"])
    aliases = []
    for key, _ in COMMANDS:
        alias = str(candidate[key]).removeprefix("/")
        if not alias or len(alias) > 64 or "/" in alias or any(character.isspace() for character in alias):
            raise ValueError(CONFIG_SCHEMA[key]["description"] + "须为一个完整的命令名称")
        if alias in aliases:
            raise ValueError("不同命令不能使用相同别名")
        aliases.append(alias)
    for key, _, default, _ in MODERATION_COMMANDS:
        alias = str(candidate.get(key, default)).removeprefix("/")
        if not alias or len(alias) > 64 or "/" in alias or any(ch.isspace() for ch in alias) or alias in aliases:
            raise ValueError("管理命令须为不重复的完整名称")
        aliases.append(alias)
    for kind, spec in TEMPLATES.items():
        validate_template(candidate.get("template_" + kind, spec["default"]), template_fields(kind))
    identity_routes(candidate.get("identity_routes", "{}"))
    known_group_sessions(candidate.get("known_group_sessions", "[]"))
    candidate["reply_markdown"] = True
    for key in ("monitor_session", "player_mute_notice_session"):
        session = candidate[key]
        if session and not re.fullmatch(r"[^:\s]+:GroupMessage:[^:\s]+", session):
            raise ValueError(CONFIG_SCHEMA[key]["description"] + "须使用 平台ID:GroupMessage:群ID")
    if candidate["monitor_enabled"] and not candidate["monitor_session"]:
        raise ValueError("启用监控前须填写管理组会话")
    if candidate["monitor_enabled"] and not candidate["qqauth_token"]:
        raise ValueError("启用监控前须设置桥接密钥")
    return candidate


def template_fields(kind):
    if kind == "player_mute_notice":
        return PLAYER_NOTICE_FIELDS
    if kind == "warning":
        return WARNING_FIELDS
    return TEMPLATES[kind].get("fields", TEMPLATE_FIELDS)


def validate_template(template, fields=TEMPLATE_FIELDS):
    try:
        for _, field, spec, conversion in string.Formatter().parse(template):
            if field is not None and (field not in fields or spec or conversion):
                raise ValueError("消息模板只能使用已列出的字段，不支持表达式或格式指令")
    except ValueError as error:
        raise ValueError("消息模板格式无效：" + str(error)) from None


def markdown_text(value):
    return re.sub(r"([\\`*_{}\[\]()<>#+.!|~-])", r"\\\1", str(value).replace("\r", " ").replace("\n", " "))


def identity_routes(value):
    try:
        result = json.loads(value)
    except (ValueError, TypeError):
        raise ValueError("绑定路由须为 JSON 对象：{\"绑定群ID\":\"原绑定机器人平台ID\"}") from None
    if not isinstance(result, dict) or any(not isinstance(k, str) or not k or not isinstance(v, str)
                                         or not v or ":" in v for k, v in result.items()):
        raise ValueError("绑定路由须为绑定群 ID 到原绑定机器人平台 ID 的对象")
    return result


def known_group_sessions(value):
    try:
        result = json.loads(value)
    except (ValueError, TypeError):
        raise ValueError("已知群会话须为 JSON 数组") from None
    if not isinstance(result, list) or len(result) > 256:
        raise ValueError("已知群会话须为最多 256 项的 JSON 数组")
    for session in result:
        if not isinstance(session, str) or not re.fullmatch(r"[^:\s]+:GroupMessage:[^:\s]+", session):
            raise ValueError("已知群会话须使用 平台ID:GroupMessage:群ID")
    return result


class RenderedMarkdown(str):
    """A trusted fragment already rendered from a configured template."""


def render_template(config, kind, data):
    default = TEMPLATES[kind]["default"]
    template = str(config.get("template_" + kind, default))
    fields = template_fields(kind)
    try:
        validate_template(template, fields)
    except ValueError:
        # AstrBot's native settings editor can bypass the bridge form's validation.
        template = default
    values = {}
    for field in fields:
        value = data.get(field, "")
        if field == "server_name" and not value:
            value = str(config.get("server_name", "")).strip() or DEFAULT_SERVER_NAME
        values[field] = value if isinstance(value, RenderedMarkdown) else markdown_text(value)
    # Existing outer templates also accept a formatted reply from older game modules.
    if "content" in values:
        values["content"] = str(data.get("content", ""))
    return RenderedMarkdown(template.format_map(values))


def render_bridge_message(config, message):
    kind = message.get("message_key")
    args = message.get("message_args")
    if not isinstance(kind, str) or kind not in TEMPLATES or not isinstance(args, dict):
        raise ValueError("Unknown QQAuth message template")

    def render_arg(value):
        if isinstance(value, dict):
            if isinstance(value.get("items"), list):
                separator = value.get("join", "\n\n")
                if separator not in ("\n", "\n\n", "", " ", " · ", "、", "；", "，"):
                    raise ValueError("Invalid QQAuth message separator")
                return RenderedMarkdown(separator.join(render_arg(item) for item in value["items"]))
            return render_bridge_message(config, value)
        # Bridge arguments are plain text, even for the legacy `content` field.
        return RenderedMarkdown(markdown_text(value if value is not None else ""))

    return render_template(config, kind, {key: render_arg(args[key]) for key in template_fields(kind) if key in args})


def platform_id(event):
    getter = getattr(event, "get_platform_id", None)
    value = getter() if callable(getter) else getattr(getattr(event, "platform_meta", None), "id", "")
    return str(value or "")


def moderation_command(event, config):
    """At identities come only from typed components, never display text."""
    getter = getattr(event, "get_messages", None)
    components = getter() if callable(getter) else None
    parts = []
    if components:
        self_getter = getattr(event, "get_self_id", None)
        self_id = str(self_getter() if callable(self_getter) else "")
        text = ""
        for component in components:
            if isinstance(component, At):
                user = str(component.qq)
                parts.extend(text.split())
                if user not in ("qq_official", self_id) or len(parts) == 1:
                    parts.append(component)
                text = ""
            elif isinstance(component, Plain):
                text += component.text
        parts.extend(text.split())
    else:
        parts = str(event.message_str or "").split()
    if not parts or not isinstance(parts[0], str):
        return None
    action = None
    label = parts[0].removeprefix("/")
    for key, name, default, builtins in MODERATION_COMMANDS:
        if label in {str(config.get(key, default)).removeprefix("/"), *builtins}:
            action = name
            break
    if action is None:
        return None
    if len(parts) < 2:
        usage = {"mute": "moderation_usage_mute", "ban": "moderation_usage_ban"}.get(action, "moderation_usage")
        raise ValueError(render_template(config, usage, {"command": parts[0]}))
    target_type = "qq" if isinstance(parts[1], At) else "name"
    target = str(parts[1].qq or "") if target_type == "qq" else parts[1]
    if target_type == "name" and not re.fullmatch(r"[A-Za-z0-9_]{3,16}", target):
        raise ValueError(render_template(config, "moderation_invalid_target", {}))
    if (not target or target in ("all", "qq_official") or len(target) > 128
            or any(isinstance(part, At) for part in parts[2:])):
        raise ValueError(render_template(config, "moderation_multiple_targets", {}))
    duration = ""
    rest = parts[2:]
    if action == "mute":
        if not rest:
            raise ValueError(render_template(config, "moderation_missing_duration", {}))
        duration, rest = rest[0], rest[1:]
    elif action == "ban" and rest:
        first = rest[0].lower()
        if first == "--":
            rest = rest[1:]
        elif first in ("perm", "permanent", "永久") or re.fullmatch(
                r"[+-]?(?:[0-9]|\.[0-9])[a-z0-9+.,:_/-]*", first):
            duration, rest = rest[0], rest[1:]
    return {"action": action, "target_type": target_type, "target": target,
            "duration": duration, "reason": " ".join(rest)}


class SyncUnavailable(Exception):
    def __init__(self, status, *, http_status=None, api_code=None):
        self.status = status
        self.http_status = http_status
        self.api_code = str(api_code) if str(api_code).isdigit() else None
        super().__init__(status)


def local_template(config, kind, **fields):
    return render_template(config, kind, fields)


def sync_status_text(config, statuses):
    if not statuses:
        return local_template(config, "sync_not_required")
    return RenderedMarkdown("；".join(local_template(config, "sync_" + status) for status in statuses))


def epoch_seconds(value):
    try:
        number = float(value or 0)
        return number / 1000 if number > 100000000000 else number
    except (ValueError, TypeError):
        return 0


def mute_window(expiry, now):
    return min(expiry or now + MAX_MUTE_WINDOW, now + MAX_MUTE_WINDOW)


def current_window(lease, expiry, now):
    until = lease.get("until", 0)
    if expiry and expiry <= now + MAX_MUTE_WINDOW:
        return until > now and abs(until - expiry) <= 3
    return until > now + 120


def group_expiry(lease, now):
    if "group_expires" in lease:
        expiry = lease["group_expires"]
        if not expiry or expiry > now:
            return expiry
    return None


def longest_expiry(first, second):
    return max(first, second) if first and second else 0


def notification_data(data, config=None):
    config = {} if config is None else config
    result = dict(data)
    for key in ("created_at", "expires_at"):
        value = epoch_seconds(result.get(key))
        result[key] = (HealthAlarm._when(value, config) if value else local_template(
            config, "label_permanent" if key == "expires_at" else "label_unavailable"))
    action = str(result.get("action", "")).upper()
    result["action"] = (local_template(config, "label_action_" + action.lower())
                        if action in PUNISHMENT_ACTIONS else action)
    return result


def event_template_data(event, config=None):
    config = {} if config is None else config
    raw = event.get("data") if isinstance(event.get("data"), dict) else {}
    values = {**raw, "created_at": raw.get("closed_at", raw.get("created_at", event.get("created_at")))}
    if event.get("type") in ("report_created", "report_closed"):
        values["report_id"] = str(raw.get("report_id", ""))[:8]
        values["target"] = raw.get("player", "")
        category = str(raw.get("category", ""))
        values["description"] = (local_template(config, "report_category_" + category.lower())
                                 if category in ("CHEATING", "HARASSMENT", "GRIEFING", "SCAM", "OTHER") else category)
        values["resolution"] = raw.get("conclusion", "")
    return notification_data(values, config)


def delivery_failure(error):
    details = ""
    if isinstance(error, SyncUnavailable):
        details = "（" + error.status
        if error.http_status is not None:
            details += "，HTTP " + str(error.http_status)
        if error.api_code is not None:
            details += "，QQ " + error.api_code
        details += "）"
    if isinstance(error, SyncUnavailable) and error.status == "permission_denied":
        return "QQ 官方接口权限不足，请检查 Markdown 与群发言权限；未降级为纯文本" + details
    if isinstance(error, SyncUnavailable) and error.status == "group_removed":
        return "机器人不在目标群中，请更新群会话路由或将机器人加入该群" + details
    return "通知未送达，请检查机器人连接与群发言权限；QQ 官方消息未降级为纯文本" + details


def bridge_url(value):
    """Accept a server base address as well as the full bridge endpoint."""
    parsed = urlsplit(str(value).strip())
    if parsed.scheme not in ("http", "https") or not parsed.hostname or parsed.username or parsed.password:
        raise ValueError("Invalid bridge URL")
    path = parsed.path.rstrip("/")
    return urlunsplit(parsed._replace(path=path or "/qqauth/group"))


def normalize_command(message, prefixes):
    """Accept configured aliases, but forward the three commands QQAuth understands."""
    text = (message or "").strip().removeprefix("/")
    for configured, command in prefixes:
        bare = str(configured).strip().removeprefix("/")
        if bare and (text == bare or (text.startswith(bare) and text[len(bare):len(bare)+1].isspace())):
            return "/" + command + text[len(bare):]
    return None


def failure_reason(error):
    """Return a useful diagnostic without logging the URL, token or verification code."""
    if isinstance(error, urllib.error.HTTPError):
        return {
            400: "HTTP 400：请求格式不匹配，请核对 QQAuth 模块版本",
            401: "HTTP 401：桥接密钥不一致",
            403: "HTTP 403：接口访问被拒绝，请检查反向代理配置",
            404: "HTTP 404：接口地址应以 /qqauth/group 结尾",
            413: "HTTP 413：消息过长",
        }.get(error.code, f"HTTP {error.code}：QQAuth 服务返回错误")
    if isinstance(error, (TimeoutError, asyncio.TimeoutError)):
        return "请求超时，请检查 QQAuth 服务是否运行"
    if isinstance(error, ssl.SSLError):
        return "HTTPS 证书校验失败，请检查证书或 tls_ca_file"
    if isinstance(error, urllib.error.URLError):
        if isinstance(error.reason, ssl.SSLError):
            return "HTTPS 证书校验失败，请检查证书或 tls_ca_file"
        if isinstance(error.reason, TimeoutError):
            return "请求超时，请检查 QQAuth 监听地址、端口映射和防火墙"
        if isinstance(error.reason, ConnectionRefusedError):
            return "连接被拒绝：请检查 QQAuth 是否启用及桥接端口；Docker/异机不能使用 127.0.0.1"
        if isinstance(error.reason, socket.gaierror):
            return "域名解析失败，请检查 QQAuth 地址"
        return "无法连接 QQAuth，请检查桥接地址和端口；该接口不使用 Web 或 RCON 端口"
    if isinstance(error, ValueError):
        return "桥接配置或服务响应无效，请检查 QQAuth 地址、密钥和日志"
    return "请求失败，请检查 QQAuth 服务日志"


class HealthAlarm:
    """A poll-based state machine; its clock runs outside the Minecraft process."""
    def __init__(self, config):
        self.config = config
        self.instance = None
        self.first = None
        self.last_normal = None
        self.last_alert = None
        self.alerted = False
        self.signature = None
        self.conditions = {}

    def observe(self, snapshot, now):
        errors = []
        if snapshot is None:
            errors.append("alarm_unreachable")
        elif snapshot.get("available") is not True:
            errors.append("alarm_heartbeat")
        else:
            for key, threshold, compare, condition in [
                ("tps", float(self.config.get("monitor_min_tps", 15)), lambda a, b: a < b, "alarm_low_tps"),
                ("mspt", float(self.config.get("monitor_max_mspt", 60)), lambda a, b: a > b, "alarm_high_mspt"),
            ]:
                value = snapshot.get(key)
                if isinstance(value, (int, float)) and math.isfinite(value) and compare(value, threshold):
                    errors.append(condition)
        result = []
        instance = snapshot.get("instance_id") if snapshot else None
        if instance is not None:
            if self.instance is not None and instance != self.instance:
                result.append(local_template(self.config, "alarm_restarted", time=self._when(now, self.config),
                    last_normal=self._when(self.last_normal, self.config), metrics=self._metrics(snapshot)))
            self.instance = instance
        if not errors:
            if self.alerted:
                result.append(local_template(self.config, "alarm_recovered", time=self._when(now, self.config),
                    elapsed_seconds=max(0, int(now - self.first)), metrics=self._metrics(snapshot)))
            self.first = None
            self.last_alert = None
            self.alerted = False
            self.signature = None
            self.conditions.clear()
            self.last_normal = now
            return result
        signature = "；".join(errors)
        if self.first is None:
            self.first = now
        for condition in list(self.conditions):
            if condition not in errors:
                del self.conditions[condition]
        for condition in errors:
            self.conditions.setdefault(condition, now)
        delay = float(self.config.get("monitor_failure_seconds", 15) if snapshot is None or snapshot.get("available") is not True
                      else self.config.get("monitor_sustain_seconds", 60))
        cooldown = float(self.config.get("monitor_cooldown_seconds", 300))
        sustained = [condition for condition in errors if now - self.conditions[condition] >= delay]
        if sustained and (self.last_alert is None or now - self.last_alert >= cooldown):
            self.alerted = True
            self.last_alert = now
            self.signature = signature
            labels = RenderedMarkdown("；".join(local_template(self.config, condition) for condition in errors))
            result.append(local_template(self.config, "alarm_incident", conditions=labels,
                time=self._when(self.first, self.config), elapsed_seconds=max(0, int(now - self.first)),
                last_normal=self._when(self.last_normal, self.config), metrics=self._metrics(snapshot)))
        return result

    @staticmethod
    def _when(value, config=None):
        if value is None:
            return local_template({} if config is None else config, "label_unavailable")
        try:
            return RenderedMarkdown(datetime.fromtimestamp(value, timezone.utc).astimezone().isoformat(timespec="seconds"))
        except (ValueError, OverflowError, OSError):
            return local_template({} if config is None else config, "label_unavailable")

    def _metrics(self, snapshot):
        if not snapshot or snapshot.get("available") is not True:
            return local_template(self.config, "alarm_metrics_unavailable")
        metrics = {}
        for key in ("tps", "mspt"):
            value = snapshot.get(key)
            if isinstance(value, (int, float)):
                value = RenderedMarkdown(str(value))
            elif value is None:
                value = local_template(self.config, "label_unavailable")
            metrics[key] = value
        return local_template(self.config, "alarm_metrics", **metrics)


class QQAuthBridge(Star):
    def __init__(self, context: Context, config: AstrBotConfig):
        super().__init__(context)
        self.config = config
        self._context = context
        self._slots = asyncio.Semaphore(4)
        self._closed = False
        self._monitor_task = None
        self._settings_lock = asyncio.Lock()
        self._last_poll_at = None
        self._last_success_at = None
        self._snapshot = None
        self._bridge_error = None
        self._last_alert_at = None
        self._last_alert_error = None
        self._last_reply_error = None
        self._pending_alerts = 0
        self._state_path = Path("data/plugin_data") / PLUGIN_NAME / "group-sync.json"
        self._known_groups = {}
        self._mute_leases = {}
        self._group_commands = {}
        self._group_warning_counts = {}
        self._mute_revision = 0
        self._processed_events = []
        self._event_deliveries = {}
        self._pending_acks = []
        self._sync_retry_at = {}
        self._sync_lock = asyncio.Lock()
        register = getattr(context, "register_web_api", None)
        if callable(register):
            for endpoint, handler, method, description in [
                ("status", self.web_status, "GET", "QQAuth 桥接配置与监控状态"),
                ("settings", self.web_settings, "POST", "保存 QQAuth 桥接配置"),
                ("test-alert", self.web_test_alert, "POST", "向已配置管理组发送测试告警"),
                ("templates", self.web_templates, "GET", "消息模板字段与预览示例"),
            ]:
                register(f"/{PLUGIN_NAME}/{endpoint}", handler, [method], description)

    async def initialize(self):
        self._load_state()
        await self._start_monitor()

    def _load_state(self):
        try:
            state = json.loads(self._state_path.read_text(encoding="utf-8"))
            self._known_groups = {str(k): str(v) for k, v in state.get("groups", {}).items()}
            self._mute_leases = {str(k): v for k, v in state.get("leases", {}).items() if isinstance(v, dict)}
            self._group_commands = {str(k): v for k, v in state.get("group_commands", {}).items()
                                    if isinstance(v, dict)}
            self._group_warning_counts = {str(k): v for k, v in state.get("warning_counts", {}).items()
                                          if type(v) is int and v > 0}
            self._processed_events = [str(value) for value in state.get("processed", [])][-500:]
            self._event_deliveries = {str(k): v for k, v in state.get("deliveries", {}).items()
                                      if isinstance(v, list)}
        except FileNotFoundError:
            pass
        except (OSError, ValueError, TypeError, AttributeError):
            logger.warning("QQAuth 群同步记录读取失败，将保留现有群禁言")

    def _save_state(self):
        self._state_path.parent.mkdir(parents=True, exist_ok=True)
        temporary = self._state_path.with_suffix(".tmp")
        temporary.write_text(json.dumps({"groups": self._known_groups, "leases": self._mute_leases,
                                         "group_commands": self._group_commands,
                                         "warning_counts": self._group_warning_counts,
                                         "processed": self._processed_events[-500:],
                                         "deliveries": self._event_deliveries}, ensure_ascii=False),
                             encoding="utf-8")
        os.replace(temporary, self._state_path)

    def _remember_group(self, event):
        pid, group = platform_id(event), str(event.get_group_id() or "")
        if pid and group and self._known_groups.get(pid + ":" + group) != pid:
            self._known_groups[pid + ":" + group] = pid
            if len(self._known_groups) > 256:
                del self._known_groups[next(iter(self._known_groups))]
            self._save_state()

    async def _start_monitor(self):
        monitor_session = str(self.config.get("monitor_session", "")).strip()
        alerts_enabled = bool(self.config.get("monitor_enabled", False) and monitor_session)
        poll_enabled = (self.config.get("group_mute_sync_enabled", True)
                        or str(self.config.get("player_mute_notice_session", "")).strip())
        if alerts_enabled or (poll_enabled and str(self.config.get("qqauth_token", "")).strip()):
            if alerts_enabled and self.config.get("monitor_qq_official_group", False):
                platform_id, separator, group_openid = monitor_session.partition(":GroupMessage:")
                if not platform_id or not separator or not group_openid or ":" in group_openid:
                    raise ValueError("Invalid QQ Official group monitor_session")
            for key, default, minimum, maximum in [
                ("monitor_interval_seconds", 5, 1, 60), ("monitor_min_tps", 15, 0, 20),
                ("monitor_max_mspt", 60, 1, 60000), ("monitor_sustain_seconds", 60, 1, 3600),
                ("monitor_failure_seconds", 15, 1, 3600), ("monitor_cooldown_seconds", 300, 1, 86400),
            ]:
                if key != "monitor_interval_seconds" and not alerts_enabled:
                    continue
                value = float(self.config.get(key, default))
                if not math.isfinite(value) or not minimum <= value <= maximum:
                    raise ValueError("Invalid " + key)
            self._monitor_task = asyncio.create_task(self._monitor_loop(alerts_enabled), name="qqauth-server-monitor")
            logger.info("QQAuth 独立监控已启动")

    async def _stop_monitor(self):
        task, self._monitor_task = self._monitor_task, None
        if task is not None:
            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass
        self._pending_alerts = 0

    def _public_status(self):
        settings = {key: self.config.get(key, spec.get("default", ""))
                    for key, spec in CONFIG_SCHEMA.items() if key != "qqauth_token"}
        settings["token_configured"] = bool(str(self.config.get("qqauth_token", "")).strip())
        running = self._monitor_task is not None and not self._monitor_task.done()
        fresh = (running and self._last_poll_at is not None
                 and time.time() - self._last_poll_at <= max(
                     3 * float(self.config.get("monitor_interval_seconds", 5)),
                     float(self.config.get("timeout_seconds", 5)) + 5))
        snapshot = self._snapshot if fresh else None
        sample = None
        if snapshot:
            sample = {key: snapshot.get(key) for key in (
                "available", "sampled_at", "heartbeat_age_ms", "uptime_ms")}
            for key in ("tps", "mspt", "online", "maximum"):
                sample[key] = snapshot.get(key) if snapshot.get("available") is True else None
        return {
            "version": VERSION, "settings": settings,
            "monitor": {
                "running": running, "fresh": bool(fresh),
                "bridge_reachable": (self._snapshot is not None) if fresh else None,
                "last_poll_at": self._last_poll_at, "last_success_at": self._last_success_at,
                "last_error": self._bridge_error, "sample": sample,
                "pending_alerts": self._pending_alerts,
                "last_alert_at": self._last_alert_at, "last_alert_error": self._last_alert_error,
                "last_reply_error": self._last_reply_error,
            },
        }

    async def web_status(self):
        if self._closed:
            return error_response("插件正在关闭，请重载后再试", status_code=503)
        return json_response(self._public_status(), headers={"Cache-Control": "no-store"})

    async def web_templates(self):
        return json_response({"types": [{"id": key, "label": spec["description"], "default": spec["default"],
                                         "fields": template_fields(key), "group": spec.get("group", "通用格式")}
                                        for key, spec in TEMPLATES.items()],
                              "fields": list(TEMPLATE_FIELDS), "sample": TEMPLATE_SAMPLE,
                              "field_labels": TEMPLATE_FIELD_LABELS, "scenarios": template_preview_scenarios()},
                             headers={"Cache-Control": "no-store"})

    async def web_settings(self):
        payload = await request.json(default=None)
        async with self._settings_lock:
            if self._closed:
                return error_response("插件正在关闭，请重载后再试", status_code=503)
            try:
                candidate = validate_settings(self.config, payload)
            except ValueError as error:
                return error_response(str(error), status_code=400)
            previous = dict(self.config)
            self.config.update(candidate)
            try:
                self.config.save_config()
            except Exception:
                self.config.clear()
                self.config.update(previous)
                logger.warning("QQAuth 配置保存失败")
                return error_response("配置保存失败，请检查 AstrBot 配置目录权限", status_code=500)
            await self._stop_monitor()
            self._snapshot = None
            self._last_poll_at = None
            self._bridge_error = None
            await self._start_monitor()
            return json_response({"saved": True, **self._public_status()},
                                 headers={"Cache-Control": "no-store"})

    async def web_test_alert(self):
        async with self._settings_lock:
            if self._closed:
                return error_response("插件正在关闭，请重载后再试", status_code=503)
            session = str(self.config.get("monitor_session", "")).strip()
            if not session:
                return error_response("请先保存管理组会话", status_code=400)
            text = local_template(self.config, "alarm_test", time=HealthAlarm._when(time.time(), self.config))
            try:
                sent = await self._send_alert(render_template(self.config, "alarm", {"content": text}))
                if sent is False:
                    self._last_alert_error = "未找到管理组会话对应的机器人"
                    return error_response(self._last_alert_error, status_code=502)
            except Exception as error:
                self._last_alert_error = delivery_failure(error)
                logger.warning("QQAuth 测试告警未送达：" + type(error).__name__)
                return error_response(self._last_alert_error, status_code=502)
            self._last_alert_at = time.time()
            self._last_alert_error = None
            return json_response({"sent": True, "sent_at": self._last_alert_at},
                                 headers={"Cache-Control": "no-store"})

    def _reply(self, event, text):
        result = event.plain_result(text)
        markdown = getattr(result, "use_markdown", None)
        if callable(markdown):
            markdown(True)
        return result

    async def _respond(self, event, text):
        platform = self._platform(platform_id(event))
        if self._adapter_name(platform) not in ("qq_official", "qq_official_webhook"):
            yield self._reply(event, text)
            return
        group = str(event.get_group_id() or "")
        target = group or str(event.get_sender_id() or "")
        message_getter = getattr(event, "get_message_id", None)
        message_value = message_getter() if callable(message_getter) else getattr(
            getattr(event, "message_obj", None), "message_id", "")
        message_id = str(message_value or "")
        try:
            if not target or not message_id:
                raise SyncUnavailable("unmapped")
            await self._strict_markdown(platform, target, text, group=bool(group), message_id=message_id)
            self._last_reply_error = None
        except Exception as error:
            self._last_reply_error = "QQ 官方 Markdown 回复未送达：" + delivery_failure(error)
            logger.warning(self._last_reply_error + "；未降级为纯文本")

    async def _strict_markdown(self, platform, target, text, group=True, message_id=None):
        payload = {"msg_type": 2, "markdown": {"content": text},
                   "msg_seq": int.from_bytes(os.urandom(2), "big") % 10000 + 1}
        if message_id:
            payload["msg_id"] = message_id
        result = await self._official_request(platform, "POST", "/v2/" + ("groups" if group else "users")
            + "/" + quote(target, safe="") + "/messages", payload)
        if not result.get("id"):
            raise SyncUnavailable("failed")
        return True

    @staticmethod
    def _official_mention(mention, text):
        if mention in ("all", "qq_official") or not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", mention):
            raise SyncUnavailable("unmapped")
        return f'<qqbot-at-user id="{mention}" />\n\n{text}'

    async def _actor_admin(self, event):
        checker = getattr(event, "is_admin", None)
        if callable(checker):
            value = checker()
            if inspect.isawaitable(value):
                value = await value
            if value is True:
                return True
        platform = self._platform(platform_id(event))
        name = self._adapter_name(platform)
        if name == "aiocqhttp":
            raw = getattr(getattr(event, "message_obj", None), "raw_message", None)
            sender = raw.get("sender", {}) if isinstance(raw, dict) else {}
            return isinstance(sender, dict) and sender.get("role") in ("owner", "admin")
        if name in ("qq_official", "qq_official_webhook"):
            raw = getattr(getattr(event, "message_obj", None), "raw_message", None)
            author = getattr(raw, "author", None)
            role = getattr(author, "member_role", "")
            if not role:
                raw_data = raw if isinstance(raw, dict) else getattr(raw, "raw_data", None)
                if isinstance(raw_data, dict) and isinstance(raw_data.get("author"), dict):
                    role = raw_data["author"].get("member_role", "")
            role = str(getattr(role, "value", role) or "").lower()
            if role in ("owner", "admin", "member"):
                return role in ("owner", "admin")
            try:
                result = await self._official_request(platform, "GET", "/v2/groups/"
                    + quote(str(event.get_group_id()), safe="") + "/members/"
                    + quote(str(event.get_sender_id()), safe=""))
                # Only the role returned by the authenticated member API is trusted.
                member = result.get("member", result.get("data", result))
                return isinstance(member, dict) and member.get("member_role", member.get("role")) in ("owner", "admin")
            except Exception:
                return False
        return False

    def _platform(self, pid):
        getter = getattr(self._context, "get_platform_inst", None)
        return getter(pid) if callable(getter) else None

    @staticmethod
    def _adapter_name(platform):
        meta = getattr(platform, "meta", None)
        return str(getattr(meta() if callable(meta) else None, "name", ""))

    @staticmethod
    def _client(platform):
        getter = getattr(platform, "get_client", None)
        return getter() if callable(getter) else getattr(platform, "bot", None)

    async def _official_request(self, platform, method, path, payload=None):
        client = self._client(platform)
        http = getattr(getattr(client, "api", None), "_http", None)
        if http is None:
            raise SyncUnavailable("unsupported")
        from aiohttp import ClientTimeout
        await http.check_session()
        host = "sandbox.api.bot.qq.com" if getattr(http, "is_sandbox", False) else "api.bot.qq.com"
        kwargs = {"json": payload} if payload is not None else {}
        async with http._session.request(method=method, url="https://" + host + path,
                headers=http._headers, timeout=ClientTimeout(total=min(15, float(http.timeout))),
                allow_redirects=False, **kwargs) as response:
            try:
                data = await response.json(content_type=None)
            except (ValueError, TypeError):
                if response.status not in (204, 401, 403, 404, 405, 501):
                    raise SyncUnavailable("failed") from None
                data = {}
            code = str(data.get("code")) if isinstance(data, dict) else ""
            def failed(status):
                return SyncUnavailable(status, http_status=response.status, api_code=code)

            if code == "40103004":
                raise failed("target_rejected")
            if code == "11293":
                raise failed("group_removed")
            if code in ("11703", "11253", "304023"):
                raise failed("permission_denied")
            if response.status in (401, 403):
                raise failed("permission_denied")
            if response.status in (404, 405, 501):
                raise failed("unsupported")
            if response.status not in (200, 201, 202, 204):
                raise failed("failed")
            if not isinstance(data, dict):
                raise failed("failed")
            if data.get("code") not in (None, 0, "0"):
                raise failed("failed")
            return data

    async def _onebot(self, platform, action, **params):
        client = self._client(platform)
        caller = getattr(client, "call_action", None)
        if not callable(caller):
            caller = getattr(getattr(client, "api", None), "call_action", None)
        if not callable(caller):
            raise SyncUnavailable("unsupported")
        result = await asyncio.wait_for(caller(action=action, **params), timeout=10)
        if isinstance(result, dict) and result.get("status") == "failed":
            raise SyncUnavailable("failed")
        return result.get("data", result) if isinstance(result, dict) else result

    @filter.platform_adapter_type(filter.PlatformAdapterType.AIOCQHTTP |
                                  filter.PlatformAdapterType.QQOFFICIAL |
                                  filter.PlatformAdapterType.QQOFFICIAL_WEBHOOK)
    @filter.event_message_type(filter.EventMessageType.GROUP_MESSAGE)
    async def on_group_message(self, event: AstrMessageEvent):
        if self._closed:
            return
        group_id = str(event.get_group_id() or "").strip()
        if not group_id:
            return
        self._remember_group(event)
        if self.config.get("moderation_enabled", True):
            try:
                command = moderation_command(event, self.config)
            except ValueError as error:
                event.stop_event()
                async for result in self._respond(event, render_template(self.config, "error", {"content": str(error)})):
                    yield result
                return
            if command is not None:
                event.stop_event()
                sender = str(event.get_sender_id() or "").strip()
                if not sender:
                    return
                if self._slots.locked():
                    async for result in self._respond(event, render_template(self.config, "error",
                            {"content": local_template(self.config, "moderation_busy")})):
                        yield result
                    return
                message_getter = getattr(event, "get_message_id", None)
                message_value = message_getter() if callable(message_getter) else getattr(
                    getattr(event, "message_obj", None), "message_id", "")
                message_id = str(message_value or "")
                pid = platform_id(event)
                if not message_id or not pid:
                    async for result in self._respond(event, render_template(self.config, "error",
                            {"content": local_template(self.config, "moderation_missing_message_id")})):
                        yield result
                    return
                request_id = hashlib.sha256((pid + "\0" + group_id + "\0" + message_id
                                             + "\0" + command["action"]).encode()).hexdigest()
                payload = {**command, "group_id": group_id, "sender_id": sender, "platform_id": pid,
                           "request_id": request_id, "actor_admin": await self._actor_admin(event)}
                try:
                    if command["action"] in ("ban", "warn"):
                        payload["binding_groups"] = self._moderation_binding_groups(pid, group_id)
                    async with self._slots:
                        if command["action"] in ("mute", "unmute"):
                            response = await self._group_mute_command(payload)
                        elif command["action"] == "warn":
                            response = await self._group_warn_command(payload, message_id=message_id)
                        else:
                            response = await asyncio.to_thread(self._post_moderation, payload)
                    data = response.get("data") if isinstance(response.get("data"), dict) else {}
                    silent = command["action"] in ("kick", "unban") and bool(data.get("id"))
                    if response.get("handled") is True and response.get("reply") and not silent and not self._closed:
                        kind = "lookup" if command["action"] == "lookup" else "command"
                        text = render_template(self.config, kind,
                                               {**notification_data(data, self.config),
                                                "content": self._bridge_reply(response)})
                        if text:
                            async for result in self._respond(event, text):
                                yield result
                except Exception as error:
                    logger.warning("QQAuth 管理桥接：" + failure_reason(error))
                    if isinstance(error, urllib.error.HTTPError):
                        error.close()
                    reply = str(self.config.get("error_reply", DEFAULT_ERROR_REPLY))
                    if reply and not self._closed:
                        async for result in self._respond(event, render_template(self.config, "error", {"content": reply})):
                            yield result
                return
        allowed = str(self.config.get("group_id", "")).strip()
        message = normalize_command(event.message_str, ((self.config.get(key, "/" + command), command)
            for key, command in COMMANDS))
        if message is None:
            return
        if message != "/查询" and (not allowed or allowed == "*" or allowed != group_id):
            return
        # Codes must not enter the normal LLM pipeline, including overload cases.
        event.stop_event()
        sender = str(event.get_sender_id() or "").strip()
        if not sender or self._slots.locked():
            return
        payload = {"group_id": group_id, "sender_id": sender, "message": message}
        try:
            async with self._slots:
                response = await asyncio.to_thread(self._post_json, payload)
        except Exception as error:
            logger.warning("QQAuth 桥接：" + failure_reason(error))
            if isinstance(error, urllib.error.HTTPError):
                error.close()
            reply = str(self.config.get("error_reply", DEFAULT_ERROR_REPLY))
            if reply and not self._closed:
                async for result in self._respond(event, render_template(self.config, "error", {"content": reply})):
                    yield result
            return
        if not self._closed and response.get("handled") is True:
            reply = self._bridge_reply(response)
            if reply:
                async for result in self._respond(event, render_template(self.config,
                        "server_status" if message == "/查询" else "command", {"content": reply})):
                    yield result

    @filter.platform_adapter_type(filter.PlatformAdapterType.AIOCQHTTP |
                                  filter.PlatformAdapterType.QQOFFICIAL |
                                  filter.PlatformAdapterType.QQOFFICIAL_WEBHOOK)
    @filter.event_message_type(filter.EventMessageType.PRIVATE_MESSAGE)
    async def on_private_message(self, event: AstrMessageEvent):
        if self._closed:
            return
        message = normalize_command(event.message_str, [(self.config.get("recovery_prefix", "/恢复"), "恢复")])
        if message is None:
            return
        event.stop_event()
        group = str(self.config.get("group_id", "")).strip()
        sender = str(event.get_sender_id() or "").strip()
        if not group or group == "*" or not sender or self._slots.locked():
            return
        try:
            async with self._slots:
                response = await asyncio.to_thread(self._post_json,
                    {"group_id": group, "sender_id": sender, "message": message})
            if not self._closed and response.get("handled") is True and response.get("reply"):
                text = self._bridge_reply(response)
                if text:
                    async for result in self._respond(event, render_template(self.config, "command", {"content": text})):
                        yield result
        except Exception as error:
            logger.warning("QQAuth 恢复桥接：" + failure_reason(error))
            if isinstance(error, urllib.error.HTTPError):
                error.close()
            reply = str(self.config.get("error_reply", DEFAULT_ERROR_REPLY))
            if reply and not self._closed:
                async for result in self._respond(event, render_template(self.config, "error", {"content": reply})):
                    yield result

    def _bridge_reply(self, response):
        fallback = response.get("reply")
        if "message_key" in response:
            try:
                return render_bridge_message(self.config, response)
            except (ValueError, TypeError, AttributeError):
                logger.warning("QQAuth 桥接消息模板无法匹配，使用兼容文案")
        return RenderedMarkdown(fallback) if isinstance(fallback, str) else ""

    def _post_json(self, payload):
        return self._request_json(payload, monitor=False)

    def _post_moderation(self, payload):
        return self._request_json(payload, endpoint="moderation")

    async def _group_warn_command(self, payload, *, message_id):
        async with self._sync_lock:
            request_id = payload["request_id"]
            if request_id in self._group_commands:
                return {**self._group_commands[request_id], "reply": ""}
            response = await asyncio.to_thread(self._post_moderation, payload)
            data = response.get("data")
            if response.get("ok") is not True or not isinstance(data, dict):
                return response
            outcome = response.get("status")
            pid, group = payload["platform_id"], payload["group_id"]
            qq_only = outcome == "unbound" and payload["target_type"] == "qq"
            if qq_only:
                identity = f"{pid}:{group}:{payload['target']}"
                count = self._group_warning_counts.get(identity, 0) + 1
                data = {**data, "player": local_template(self.config, "warning_unbound_player"),
                        "warning_count": count,
                        "reason": payload.get("reason") or local_template(self.config, "warning_default_reason")}
                self._group_warning_counts[identity] = count
            elif outcome != "applied":
                return response

            # Duplicate QQ events must not count or notify twice.
            result = self._remember_group_command(request_id, {"ok": True, "handled": True,
                "status": "warned", "reply": "", "data": data})
            group_reminder = await self._send_warning_notices(payload, data, qq_only=qq_only, message_id=message_id)
            staff_session = str(self.config.get("monitor_session", "")).strip()

            # Bound warnings already have a durable management notification in the game outbox.
            if qq_only and staff_session:
                warning_line = local_template(self.config, "mod_warn_count", count=count)
                text = render_template(self.config, "mod_result_warn",
                                       {**data, "warning_line": RenderedMarkdown("\n" + warning_line.lstrip("\n"))})
                receipt = render_template(self.config, "warning_route_result",
                    {"content": text, "group_reminder": group_reminder})
                try:
                    if await self._send_alert(receipt) is False:
                        raise SyncUnavailable("unmapped")
                    self._last_alert_at = time.time()
                    self._last_alert_error = None
                except Exception as error:
                    self._last_alert_error = "管理组警告结果未送达：" + delivery_failure(error)
                    logger.warning(self._last_alert_error)
            return result

    async def _send_warning_notices(self, payload, data, *, qq_only, message_id):
        origin = f"{payload['platform_id']}:GroupMessage:{payload['group_id']}"
        staff_session = str(self.config.get("monitor_session", "")).strip()
        player_session = str(self.config.get("player_mute_notice_session", "")).strip() or origin
        # The issuing bot owns the identity from a typed @; do not notify through a second app.
        session = origin if payload["target_type"] == "qq" and origin != staff_session else player_session
        if session == staff_session:
            return local_template(self.config, "warning_route_unmapped")

        mention = self._warning_recipient(payload, data.get("bindings"), session)
        if qq_only and not mention:
            return local_template(self.config, "warning_route_unmapped")
        success = "warning_route_delivered" if mention else "warning_route_posted"
        failure = "warning_route_failed"
        if session == origin and session != player_session:
            success, failure = "warning_route_source_mentioned", "warning_route_source_failed"

        count = data.get("warning_count")
        if count is None:
            count = local_template(self.config, "status_value_unavailable")
        fields = {**data, "warning_count": count}
        if mention:
            fields["player"] = RenderedMarkdown(WARNING_MENTION_PLACEHOLDER)
        text = render_template(self.config, "warning", fields)
        try:
            if await self._send_group_markdown(session, text, True, mention=mention,
                    mention_placeholder=WARNING_MENTION_PLACEHOLDER,
                    message_id=message_id if session == origin else None) is False:
                raise SyncUnavailable("unmapped")
        except Exception as error:
            self._last_reply_error = local_template(self.config, failure) + "：" + delivery_failure(error)
            logger.warning("QQAuth " + self._last_reply_error)
            return local_template(self.config, failure)
        self._last_reply_error = None
        return local_template(self.config, success)

    def _warning_recipient(self, payload, bindings, session):
        pid, _, _ = session.partition(":GroupMessage:")
        onebot = self._adapter_name(self._platform(pid)) == "aiocqhttp"
        if payload["target_type"] == "qq":
            source = payload["platform_id"]
            target = payload["target"]
            if pid == source or (onebot and target.isdecimal()
                                 and self._adapter_name(self._platform(source)) == "aiocqhttp"):
                return target
        # QQ Official OpenIDs belong to a single app. OneBot numeric QQ IDs are portable.
        users = {user for bot, _, user in self._binding_targets(bindings).values()
                 if bot == pid or (onebot and self._adapter_name(self._platform(bot)) == "aiocqhttp")}
        if len(users) == 1:
            return next(iter(users))
        return ""

    def _group_mute_reply(self, payload, data, group_status, game_status, other_status=""):
        action = payload["action"].upper()
        target = data.get("player") or (local_template(self.config, "mute_mentioned_player")
                                        if payload["target_type"] == "qq" else payload["target"])
        other_line = reason_line = ""
        if other_status:
            other_line = RenderedMarkdown("\n" + render_template(self.config, "mute_other_line", {
                "sync_status": other_status}))
        reason = payload.get("reason")
        if reason:
            reason_line = RenderedMarkdown("\n" + render_template(self.config, "mute_reason_line", {"reason": reason}))
        reply = render_template(self.config, "mute_result", {
            "server_name": data.get("server_name"), "player": target, "action": local_template(
                self.config, "label_action_" + action.lower()),
            "group_status": group_status, "game_status": game_status,
            "other_line": other_line, "reason_line": reason_line})
        return {"ok": True, "handled": True, "reply": reply,
                "data": {**data, "player": target, "action": action, "reason": reason or "",
                         "status": group_status, "sync_status": game_status}}

    def _remember_group_command(self, request_id, response):
        self._group_commands[request_id] = response
        if len(self._group_commands) > 500:
            del self._group_commands[next(iter(self._group_commands))]
        self._save_state()
        return response

    async def _group_mute_command(self, payload):
        async with self._sync_lock:
            request_id = payload["request_id"]
            if request_id in self._group_commands:
                return self._group_commands[request_id]
            action = payload["action"]
            remove = action == "unmute"
            preflight = await asyncio.to_thread(self._post_moderation,
                {**payload, "action": "resolve_mute", "mute_action": action})
            if preflight.get("status") != "authorized":
                return preflight
            data = preflight.get("data")
            if not isinstance(data, dict):
                raise ValueError("Invalid moderation resolution")
            players, duration = data.get("players"), data.get("duration_ms")
            if (not isinstance(players, list) or type(duration) is not int or duration < 0
                    or any(not isinstance(player, dict) or not isinstance(player.get("player"), str)
                           or not isinstance(player.get("qq"), str) or not isinstance(player.get("group"), str)
                           for player in players)):
                raise ValueError("Invalid moderation resolution")
            pid, group = payload["platform_id"], payload["group_id"]
            mentioned = payload["target_type"] == "qq"
            user = payload["target"] if mentioned else (players[0]["qq"] if len(players) == 1 else "")
            key = f"{pid}:{group}:{user}"
            matches = [player for player in players if key in self._binding_targets([player])]
            summary = {"server_name": data.get("server_name"),
                       "player": "、".join(player["player"] for player in matches)}
            def reply(group_status, game_status, other_status=""):
                return self._group_mute_reply(payload, summary, group_status, game_status, other_status)
            def text(kind, **fields):
                return local_template(self.config, "mute_" + kind, **fields)
            if not mentioned and len(matches) != 1:
                return reply(text("need_mention"), text("not_applied"))

            player = matches[0] if len(matches) == 1 else None
            active = []
            if matches:
                try:
                    snapshot = await asyncio.to_thread(self._request_json, {}, True)
                    if snapshot.get("mute_state_available") is True:
                        active = snapshot.get("active_mutes") or []
                except Exception as error:
                    logger.warning("QQAuth 禁言状态查询：" + failure_reason(error))
                    if isinstance(error, urllib.error.HTTPError):
                        error.close()
            previous = self._mute_leases.get(key, {})
            player_name = player["player"].lower() if player else ""
            others = [item for item in active if isinstance(item, dict)
                      and str(item.get("player", "")).lower() != player_name]
            other_targets = self._active_mute_targets(others)
            other_mute = other_targets.get(key)
            if remove and not player:
                # Without a unique account, only a group-only mute is affected.
                other_mute = self._active_mute_targets(active).get(key)
            now = time.time()
            expiry = now + duration / 1000 if duration else 0
            keep = remove and other_mute is not None
            desired = epoch_seconds(other_mute["expires_at"]) if keep else expiry
            if not remove and other_mute is not None:
                desired = longest_expiry(desired, epoch_seconds(other_mute.get("expires_at")))
            until = mute_window(desired, now) if not remove or keep else 0

            self._mute_revision += 1
            pending = text("pending")
            self._remember_group_command(request_id, reply(pending, pending))
            try:
                await self._apply_group_mute(pid, group, user, until, remove and not keep)
            except Exception as error:
                status = error.status if isinstance(error, SyncUnavailable) else "failed"
                if status == "failed":
                    detail = text("native_failed")
                elif "template_sync_" + status in CONFIG_SCHEMA:
                    detail = sync_status_text(self.config, [status])
                else:
                    detail = text("native_unknown")
                return self._remember_group_command(request_id, reply(
                    text("native_failure", error_detail=detail), text("not_applied")))
            success = text("removed" if remove else "applied")
            current_status = text("kept") if keep else success
            lease = {"platform": pid, "group": group, "qq": user, "until": until}
            if remove and not keep:
                prior = self._active_mute_targets(active).get(key) or {}
                game_id = str(prior.get("id") or previous.get("game_id") or "")
                self._mute_leases.pop(key, None)
                if game_id:
                    self._mute_leases[key] = {**lease, "game_id": game_id, "removed": True}
            elif keep:
                self._mute_leases[key] = {**lease, "game_id": str(other_mute.get("id", "")),
                    "game_expires": desired, "player": str(other_mute.get("player", ""))}
            else:
                self._mute_leases[key] = {**lease, "group_expires": expiry}
            self._remember_group_command(request_id, reply(current_status, text("sync_pending")))

            if not player:
                game_status = text("multiple_bound" if len(matches) > 1 else "group_only")
                response = self._remember_group_command(request_id, reply(current_status, game_status))
                if str(self.config.get("monitor_session", "")).strip():
                    try:
                        await self._send_alert(render_template(self.config, "punishment", notification_data({
                            **response["data"], "created_at": now, "expires_at": desired,
                            "operator": "QQ:" + payload["sender_id"],
                            "sync_status": text("group_only_sync", group_status=current_status,
                                                game_status=game_status)}, self.config)))
                    except Exception as error:
                        logger.warning("QQAuth 群处罚通知未送达：" + failure_reason(error))
                return response
            try:
                result = await asyncio.to_thread(self._post_moderation,
                    {**payload, "target_type": "name", "target": player["player"]})
            except Exception as error:
                logger.warning("QQAuth 游戏禁言同步：" + failure_reason(error))
                if isinstance(error, urllib.error.HTTPError):
                    error.close()
                return self._remember_group_command(request_id, reply(
                    current_status, text("game_unknown")))
            game = result.get("data")
            if not isinstance(game, dict) or not game.get("id"):
                return self._remember_group_command(request_id, reply(
                    current_status, text("game_failure",
                                         error_detail=self._bridge_reply(result) or text("game_missing"))))
            game_id = str(game["id"])
            if not remove:
                game_expiry = epoch_seconds(game.get("expires_at"))
                selected = other_mute if other_mute and longest_expiry(desired, game_expiry) != game_expiry else game
                self._mute_leases[key] = {**lease, "game_id": str(selected.get("id", "")),
                    "game_expires": epoch_seconds(selected.get("expires_at")), "player": selected.get("player", "")}
            elif not keep:
                self._mute_leases[key] = {**lease, "game_id": game_id, "removed": True}
            game_status = success
            self._remember_group_command(request_id, reply(current_status, game_status))
            punishment = {**game, "bindings": [player]}
            other_keys = set(self._binding_targets([player])) - {key}
            if not remove:
                other_keys -= {entry for entry, other in other_targets.items()
                               if longest_expiry(epoch_seconds(other.get("expires_at")), game_expiry) != game_expiry}
            if other_keys:
                statuses, _ = await self._sync_mute(punishment, remove=remove,
                    only_keys=other_keys, protected_keys=set(other_targets) if remove else None)
                return self._remember_group_command(request_id, reply(
                    current_status, game_status, sync_status_text(self.config, statuses) if statuses else ""))
            return self._group_commands[request_id]

    def _request_json(self, payload, monitor=False, endpoint=None):
        url = bridge_url(self.config.get("qqauth_url", DEFAULT_URL))
        if monitor or endpoint:
            parsed = urlsplit(url)
            url = urlunsplit(parsed._replace(path=parsed.path.removesuffix("/group") + "/" +
                                             ("monitor" if monitor else endpoint)))
        parsed_url = urlsplit(url)
        token = str(self.config.get("qqauth_token", "")).strip()
        timeout = float(self.config.get("timeout_seconds", 5))
        if not token or not 0 < timeout <= 60:
            raise ValueError("Invalid bridge settings")
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        if len(data) > 65536:
            raise ValueError("Message too large")
        request = urllib.request.Request(url, data=data, method="POST", headers={
            "Accept": "application/json", "Content-Type": "application/json; charset=utf-8", "X-QQAuth-Token": token})
        # Never forward the bridge token across a redirect. TLS verification stays enabled.
        class NoRedirect(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, req, fp, code, msg, headers, newurl):
                return None
        handlers = [NoRedirect]
        ca_file = str(self.config.get("tls_ca_file", "")).strip()
        if ca_file and parsed_url.scheme == "https":
            context = ssl.create_default_context(cafile=ca_file)
            handlers.append(urllib.request.HTTPSHandler(context=context))
        with urllib.request.build_opener(*handlers).open(request, timeout=timeout) as response:
            body = response.read(MAX_RESPONSE_BYTES + 1)
        if len(body) > MAX_RESPONSE_BYTES:
            raise ValueError("Response too large")
        result = json.loads(body.decode("utf-8"))
        if not isinstance(result, dict) or result.get("ok") is not True:
            raise ValueError("Invalid bridge response")
        if monitor:
            if (not isinstance(result.get("available"), bool) or not isinstance(result.get("instance_id"), str)
                    or not isinstance(result.get("sampled_at"), (int, float))):
                raise ValueError("Invalid monitor response")
        elif not isinstance(result.get("handled"), bool) or not isinstance(result.get("reply"), str):
            raise ValueError("Invalid bridge response")
        return result

    async def _send_alert(self, text):
        return await self._send_group_markdown(str(self.config["monitor_session"]).strip(), text,
                                               self.config.get("monitor_qq_official_group", False))

    async def _send_group_markdown(self, session, text, restore_official_route=False, mention="", *,
                                   message_id=None, mention_placeholder=""):
        pid, separator, group_openid = session.partition(":GroupMessage:")
        platform = self._platform(pid)
        adapter = self._adapter_name(platform)
        if platform is None and restore_official_route:
            return False
        if restore_official_route and adapter in ("qq_official", "qq_official_webhook"):
            remember_scene = getattr(platform, "remember_session_scene", None)
            if not separator or not callable(remember_scene):
                raise ValueError("QQ Official group routing is unavailable on this adapter")
            # The configured group openid restores the route before any incoming event.
            remember_scene(group_openid, "group")
        if adapter in ("qq_official", "qq_official_webhook"):
            if not separator or getattr(platform, "_session_scene", {}).get(group_openid) != "group":
                raise SyncUnavailable("unmapped")
            proactive = getattr(platform, "_allow_group_proactive_send", False)
            if not message_id and not proactive:
                message_id = getattr(platform, "_session_last_message_id", {}).get(group_openid)
            if not proactive and not message_id:
                raise SyncUnavailable("permission_denied")
            if mention:
                if mention_placeholder and mention_placeholder in text:
                    text = text.replace(mention_placeholder, self._official_mention(mention, "").rstrip())
                else:
                    text = self._official_mention(mention, text)
            return await self._strict_markdown(platform, group_openid, text, message_id=message_id)
        if mention and mention_placeholder and mention_placeholder in text:
            message = MessageChain()
            for index, part in enumerate(text.split(mention_placeholder)):
                if index:
                    message.at("", mention)
                if part:
                    message.message(part)
        else:
            message = MessageChain().at("", mention).message("\n" + text) if mention else MessageChain().message(text)
        markdown = getattr(message, "use_markdown", None)
        if callable(markdown):
            markdown(True)
        return await self._context.send_message(session, message)

    def _known_group_routes(self):
        known = dict(self._known_groups)
        for session in known_group_sessions(self.config.get("known_group_sessions", "[]")):
            pid, _, group = session.partition(":GroupMessage:")
            known[pid + ":" + group] = pid
        return known

    def _moderation_binding_groups(self, pid, group):
        routes = identity_routes(self.config.get("identity_routes", "{}"))
        groups = {binding_group for binding_group, bot in routes.items() if bot == pid}
        groups.update(key.removeprefix(pid + ":") for key, bot in self._known_group_routes().items() if bot == pid)
        return sorted(room for room in groups | {group} if routes.get(room, pid) == pid)

    def _binding_targets(self, bindings):
        targets = {}
        routes = identity_routes(self.config.get("identity_routes", "{}"))
        known = self._known_group_routes()
        for binding in bindings if isinstance(bindings, list) else []:
            if not isinstance(binding, dict):
                continue
            user, group = str(binding.get("qq", "")), str(binding.get("group", ""))
            if not user or not group:
                continue
            original = routes.get(group)
            if original:
                platforms = [original]
            else:
                platforms = [pid for key, pid in known.items() if key == pid + ":" + group]
                platforms = list(dict.fromkeys(platforms))
            for pid in platforms:
                platform = self._platform(pid)
                adapter = self._adapter_name(platform)
                if adapter in ("qq_official", "qq_official_webhook"):
                    # Openids are scoped to the original app; never search other apps.
                    targets[pid + ":" + group + ":" + user] = (pid, group, user)
                    for entry, known_pid in known.items():
                        if known_pid == pid:
                            known_group = entry.removeprefix(pid + ":")
                            targets[pid + ":" + known_group + ":" + user] = (pid, known_group, user)
                elif adapter == "aiocqhttp" and user.isdecimal():
                    if group.isdecimal():
                        targets[pid + ":" + group + ":" + user] = (pid, group, user)
                    for entry, known_pid in known.items():
                        known_group = entry.removeprefix(known_pid + ":")
                        if known_pid == pid and known_group.isdecimal():
                            targets[pid + ":" + known_group + ":" + user] = (pid, known_group, user)
        return targets

    async def _official_mute_expiry(self, platform, path, user):
        status = await self._official_request(platform, "GET", path)
        members = status.get("members", [])
        member = next((entry for entry in members if isinstance(entry, dict)
            and str(entry.get("member_openid", "")) == user), {})
        expiry = member.get("mute_expire_at")
        if isinstance(expiry, str) and expiry:
            return datetime.fromisoformat(expiry.replace("Z", "+00:00")).timestamp()
        return epoch_seconds(expiry)

    async def _apply_group_mute(self, pid, group, user, until, remove=False):
        platform = self._platform(pid)
        adapter = self._adapter_name(platform)
        if adapter in ("qq_official", "qq_official_webhook"):
            path = "/v2/groups/" + quote(group, safe="") + "/restrict_chat_setting"
            member = {"op": "del" if remove else "add", "member_openid": user}
            if not remove:
                try:
                    if await self._official_mute_expiry(platform, path, user) > time.time():
                        member["op"] = "update"
                except Exception:
                    pass  # Only the write response determines success.
                member["mute_expire_at"] = datetime.fromtimestamp(until, timezone.utc).isoformat(
                    timespec="seconds").replace("+00:00", "Z")
            await self._official_request(platform, "POST", path, {"members": [member]})
        elif adapter == "aiocqhttp" and group.isdecimal() and user.isdecimal():
            own = await self._onebot(platform, "get_login_info")
            if not isinstance(own, dict) or not str(own.get("user_id", "")).isdecimal():
                raise SyncUnavailable("permission_denied")
            own_member = await self._onebot(platform, "get_group_member_info",
                group_id=int(group), user_id=int(own["user_id"]), no_cache=True)
            if not isinstance(own_member, dict) or own_member.get("role") not in ("owner", "admin"):
                raise SyncUnavailable("permission_denied")
            await self._onebot(platform, "set_group_ban", group_id=int(group), user_id=int(user),
                               duration=0 if remove else max(1, min(MAX_MUTE_WINDOW, math.ceil(until - time.time()))))
        else:
            raise SyncUnavailable("unsupported")

    async def _lease_unchanged(self, lease):
        pid, group, user = lease["platform"], lease["group"], lease["qq"]
        platform = self._platform(pid)
        try:
            if self._adapter_name(platform) == "aiocqhttp":
                member = await self._onebot(platform, "get_group_member_info",
                    group_id=int(group), user_id=int(user), no_cache=True)
                actual = epoch_seconds(member.get("shut_up_timestamp"))
            else:
                actual = await self._official_mute_expiry(platform, "/v2/groups/" + quote(group, safe="")
                                                          + "/restrict_chat_setting", user)
            return abs(actual - lease["until"]) <= 3
        except Exception:
            return False

    def _active_mute_targets(self, active):
        selected = {}
        now = time.time()
        for punishment in active:
            if not isinstance(punishment, dict):
                continue
            expiry = epoch_seconds(punishment.get("expires_at"))
            if expiry and expiry <= now:
                continue
            for key in self._binding_targets(punishment.get("bindings")):
                previous = selected.get(key)
                if previous is None or ((expiry or math.inf), str(punishment.get("id", ""))) > (
                        epoch_seconds(previous.get("expires_at")) or math.inf, str(previous.get("id", ""))):
                    selected[key] = punishment
        return selected

    async def _sync_mute(self, punishment, remove=False, only_keys=None, protected_keys=None):
        if not self.config.get("group_mute_sync_enabled", True):
            return ["disabled"], False
        targets = self._binding_targets(punishment.get("bindings"))
        if not targets:
            return ["unmapped"], False
        if only_keys is not None:
            targets = {key: value for key, value in targets.items() if key in only_keys}
            if not targets:
                return ["still_active"], False
        statuses, retry = [], False
        now = time.time()
        expiry = epoch_seconds(punishment.get("expires_at"))
        for key, (pid, group, user) in targets.items():
            if remove and protected_keys and key in protected_keys:
                statuses.append("still_active")
                continue
            lease = self._mute_leases.get(key, {})
            local = group_expiry(lease, now)
            game_id = str(punishment.get("id", ""))
            if game_id and lease.get("game_id") == game_id and lease.get("removed"):
                statuses.append("group_removed")
                continue
            if remove:
                if local is not None:
                    statuses.append("still_active")
                    continue
                if not lease or not game_id or lease.get("game_id") != game_id:
                    statuses.append("not_owned")
                    continue
                if lease.get("until", 0) <= now:
                    self._mute_leases.pop(key, None)
                    self._save_state()
                    statuses.append("expired")
                    continue
                if not await self._lease_unchanged(lease):
                    statuses.append("external_change")
                    continue
            if not remove and expiry and expiry <= now:
                statuses.append("expired")
                continue
            desired = longest_expiry(expiry, local) if local is not None else expiry
            until = mute_window(desired, now)
            if not remove:
                next_lease = {"platform": pid, "group": group, "qq": user, "until": until,
                    "game_expires": expiry, "game_id": game_id, "player": str(punishment.get("player", ""))}
                if local is not None:
                    next_lease["group_expires"] = local
                if ((local is not None or (lease.get("game_id") == game_id and lease.get("game_expires") == expiry))
                        and current_window(lease, desired, now)):
                    self._mute_leases[key] = {**next_lease, "until": lease["until"]}
                    self._save_state()
                    statuses.append("success")
                    continue
            try:
                await self._apply_group_mute(pid, group, user, until, remove)
                statuses.append("success")
                if remove:
                    self._mute_leases.pop(key, None)
                else:
                    self._mute_leases[key] = next_lease
                self._save_state()
            except SyncUnavailable as error:
                statuses.append(error.status)
                retry = retry or error.status == "failed"
            except Exception:
                statuses.append("failed")
                retry = True
        return list(dict.fromkeys(statuses)), retry

    async def _reconcile_mutes(self, snapshot, revision=None):
        # A missing punishment service must never look like "all players unmuted".
        if not self.config.get("group_mute_sync_enabled", True) or snapshot.get("mute_state_available") is not True:
            return
        active = snapshot.get("active_mutes")
        if not isinstance(active, list):
            return
        selected = self._active_mute_targets(active)
        active_keys = set(selected)
        by_punishment = {}
        for key, punishment in selected.items():
            identity = str(punishment.get("id", ""))
            by_punishment.setdefault(identity, (punishment, set()))[1].add(key)
        now = time.time()
        async with self._sync_lock:
            if revision is not None and revision != self._mute_revision:
                return
            for identity, (punishment, keys) in by_punishment.items():
                if now < self._sync_retry_at.get(identity, 0):
                    continue
                statuses, retry = await self._sync_mute(punishment, only_keys=keys)
                if any(status not in ("success", "group_removed") for status in statuses):
                    self._sync_retry_at[identity] = now + (30 if retry else 300)
            for key, lease in list(self._mute_leases.items()):
                if key in active_keys:
                    continue
                local = group_expiry(lease, now)
                if local is not None:
                    if current_window(lease, local, now):
                        continue
                    if not await self._lease_unchanged(lease):
                        continue
                    try:
                        until = mute_window(local, now)
                        await self._apply_group_mute(lease["platform"], lease["group"], lease["qq"], until)
                        self._mute_leases[key] = {**lease, "until": until, "game_id": "", "game_expires": 0}
                    except Exception:
                        pass
                    continue
                if lease.get("until", 0) <= now:
                    del self._mute_leases[key]
                    continue
                # Never erase a later/manual group mute over our old lease.
                if not await self._lease_unchanged(lease):
                    continue
                try:
                    await self._apply_group_mute(lease["platform"], lease["group"], lease["qq"], 0, True)
                    del self._mute_leases[key]
                except Exception:
                    pass
            self._save_state()

    async def _deliver_events(self, events, active_mutes=None, revision=None, *, mute_state_available=None,
                              alerts_enabled=True):
        active_by_id = {str(item.get("id")): item for item in active_mutes if isinstance(item, dict)} if isinstance(
            active_mutes, list) else None
        active_targets = self._active_mute_targets(active_mutes) if isinstance(active_mutes, list) else {}
        player_session = str(self.config.get("player_mute_notice_session", "")).strip()
        if alerts_enabled and player_session == str(self.config.get("monitor_session", "")).strip():
            player_session = ""
        for event in events if isinstance(events, list) else []:
            if self._closed or not isinstance(event, dict) or not event.get("id"):
                continue
            identity = str(event["id"])
            if identity in self._processed_events:
                if identity not in self._pending_acks:
                    self._pending_acks.append(identity)
                continue
            kind = str(event.get("type", ""))
            raw = event.get("data") if isinstance(event.get("data"), dict) else {}
            action = str(raw.get("action", "")).upper()
            notify_players = (player_session and kind == "punishment" and action in ("MUTE", "UNMUTE")
                              and raw.get("player") and not str(raw.get("operator", "")).startswith("QQ:"))
            if not alerts_enabled and not notify_players:
                continue
            data = event_template_data(event, self.config)
            if kind == "punishment":
                statuses, retry = [], False
                if action in ("MUTE", "UNMUTE"):
                    async with self._sync_lock:
                        if revision is not None and revision != self._mute_revision:
                            continue
                        if self.config.get("group_mute_sync_enabled", True) and mute_state_available is False:
                            continue
                        punishment = {**raw, "id": raw.get("id", identity)}
                        only_keys = None
                        if action == "MUTE" and active_by_id is not None:
                            game_id = str(punishment["id"])
                            current = active_by_id.get(game_id)
                            if current is not None:
                                punishment = current
                                only_keys = {key for key, item in active_targets.items()
                                             if str(item.get("id")) == game_id}
                            elif self.config.get("group_mute_sync_enabled", True):
                                statuses = ["unmapped" if raw.get("bindings") == [] else "expired"]
                        if not statuses:
                            statuses, retry = await self._sync_mute(punishment, remove=action == "UNMUTE",
                                only_keys=only_keys,
                                protected_keys=set(active_targets) if action == "UNMUTE" else None)
                data["sync_status"] = sync_status_text(self.config, statuses)
                if retry:
                    # Final delivery is retried after the transient sync failure clears.
                    self._last_alert_error = sync_status_text(self.config, ["failed"])
                    continue
            elif kind not in ("report_created", "report_closed"):
                kind = "alarm"
                data["content"] = (str(raw["content"]) if "content" in raw else local_template(
                    self.config, "event_fallback", event_type=event.get("type", "")))
            deliveries = self._event_deliveries.get(identity, [])
            delivery_error = None
            if alerts_enabled and "admin" not in deliveries:
                try:
                    if await self._send_alert(render_template(self.config, kind, data)) is False:
                        raise SyncUnavailable("unmapped")
                    deliveries.append("admin")
                    if notify_players:
                        self._event_deliveries[identity] = deliveries
                        self._save_state()
                    self._last_alert_at = time.time()
                except Exception as error:
                    delivery_error = "管理组：" + delivery_failure(error)
                    logger.warning("QQAuth 管理组事件通知未送达：" + delivery_failure(error))
            if notify_players and "players" not in deliveries:
                try:
                    if action == "UNMUTE":
                        status = local_template(self.config, "player_notice_unmuted")
                    elif epoch_seconds(raw.get("expires_at")):
                        status = local_template(self.config, "player_notice_until", expires_at=data["expires_at"])
                    else:
                        status = local_template(self.config, "player_notice_permanent")
                    text = render_template(self.config, "player_mute_notice", {**data, "status": status})
                    if await self._send_group_markdown(player_session, text, True) is False:
                        raise SyncUnavailable("unmapped")
                    deliveries.append("players")
                except Exception as error:
                    delivery_error = "玩家交流群：" + delivery_failure(error)
                    logger.warning("QQAuth 玩家交流群公告未送达：" + delivery_failure(error))
            if delivery_error:
                if deliveries:
                    self._event_deliveries[identity] = deliveries
                    self._save_state()
                self._last_alert_error = delivery_error + "；事件将在下次轮询重试"
                continue
            self._event_deliveries.pop(identity, None)
            self._processed_events.append(identity)
            self._processed_events = self._processed_events[-500:]
            self._save_state()
            self._pending_acks.append(identity)
            self._last_alert_error = None

    async def _monitor_loop(self, alerts_enabled):
        alarm = HealthAlarm(self.config) if alerts_enabled else None
        pending = []
        try:
            while not self._closed:
                try:
                    acks = list(self._pending_acks)
                    revision = self._mute_revision
                    snapshot = await asyncio.to_thread(self._request_json, {"ack_ids": acks}, True)
                    self._pending_acks = [value for value in self._pending_acks if value not in acks]
                    self._last_success_at = time.time()
                    self._bridge_error = None
                except Exception as error:
                    snapshot = None
                    self._bridge_error = failure_reason(error)
                    if isinstance(error, urllib.error.HTTPError):
                        error.close()
                if snapshot is not None:
                    # Adapter and state-processing errors do not invalidate a successful game heartbeat.
                    try:
                        if alerts_enabled or str(self.config.get("player_mute_notice_session", "")).strip():
                            mute_state_available = snapshot.get("mute_state_available")
                            await self._deliver_events(snapshot.get("events", []),
                                snapshot.get("active_mutes") if mute_state_available is True else None,
                                revision, mute_state_available=mute_state_available, alerts_enabled=alerts_enabled)
                    except Exception as error:
                        self._last_alert_error = "事件处理：" + delivery_failure(error)
                        logger.warning("QQAuth 事件处理失败：" + type(error).__name__)
                    try:
                        await self._reconcile_mutes(snapshot, revision)
                    except Exception as error:
                        self._last_alert_error = "群禁言同步：" + delivery_failure(error)
                        logger.warning("QQAuth 群禁言同步失败：" + type(error).__name__)
                self._last_poll_at = time.time()
                self._snapshot = snapshot
                if alarm is not None:
                    pending.extend(alarm.observe(snapshot, time.time()))
                # Keep a bounded queue during bot-adapter outages and retry unsent notifications.
                pending = pending[-10:]
                self._pending_alerts = len(pending)
                while pending and not self._closed:
                    try:
                        sent = await self._send_alert(render_template(self.config, "alarm", {"content": pending[0]}))
                        if sent is False:
                            self._last_alert_error = "未找到管理组会话对应的机器人"
                            break
                        pending.pop(0)
                        self._pending_alerts = len(pending)
                        self._last_alert_at = time.time()
                        self._last_alert_error = None
                    except Exception as error:
                        self._last_alert_error = delivery_failure(error)
                        logger.warning("QQAuth 监控通知未送达：" + type(error).__name__)
                        break
                await asyncio.sleep(max(1, min(60, float(self.config.get("monitor_interval_seconds", 5)))))
        except asyncio.CancelledError:
            pass

    async def terminate(self):
        self._closed = True
        await self._stop_monitor()
