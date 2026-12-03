"""QQAuth AstrBot bridge. Copyright (c) 2026 QQAuth contributors.
SPDX-License-Identifier: MIT. See LICENSE.
"""
import asyncio
import json
import math
import socket
import ssl
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit, urlunsplit

from astrbot.api import AstrBotConfig, logger
from astrbot.api.event import AstrMessageEvent, MessageChain, filter
from astrbot.api.star import Context, Star
from astrbot.api.web import error_response, json_response, request


COMMANDS = (("bind_prefix", "验证"), ("unbind_prefix", "解绑"),
            ("password_reset_prefix", "改密"), ("account_status_prefix", "账号状态"),
            ("emergency_freeze_prefix", "紧急冻结"), ("unfreeze_prefix", "解除冻结"),
            ("recovery_prefix", "恢复"), ("server_status_prefix", "查询"))
DEFAULT_URL = "http://127.0.0.1:12312/qqauth/group"
DEFAULT_ERROR_REPLY = "QQ 验证服务暂不可用，请稍后重试。"
PLUGIN_NAME = "astrbot_plugin_qqauth"
VERSION = "2.2.2"
CONFIG_SCHEMA = json.loads((Path(__file__).parent / "_conf_schema.json").read_text(encoding="utf-8"))
NUMERIC_SETTINGS = {
    "monitor_interval_seconds": (1, 60), "monitor_min_tps": (0, 20),
    "monitor_max_mspt": (1, 60000), "monitor_sustain_seconds": (1, 3600),
    "monitor_failure_seconds": (1, 3600), "monitor_cooldown_seconds": (1, 86400),
    "timeout_seconds": (1, 60),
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
            if not isinstance(value, str) or len(value) > (4096 if key == "qqauth_token" else 2048):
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
    session = candidate["monitor_session"]
    if session:
        platform_id, separator, group_id = session.partition(":GroupMessage:")
        if (not platform_id or ":" in platform_id or not separator or not group_id
                or ":" in group_id or any(character.isspace() for character in session)):
            raise ValueError("管理组会话格式须为 平台ID:GroupMessage:群ID")
    if candidate["monitor_enabled"] and not session:
        raise ValueError("启用监控前须填写管理组会话")
    if candidate["monitor_enabled"] and not candidate["qqauth_token"]:
        raise ValueError("启用监控前须设置桥接密钥")
    return candidate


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
            errors.append("桥接不可达（服务器停止或网络异常）")
        elif snapshot.get("available") is not True:
            errors.append("服务器主线程心跳未更新")
        else:
            for key, threshold, compare, label in [
                ("tps", float(self.config.get("monitor_min_tps", 15)), lambda a, b: a < b, "TPS 持续偏低"),
                ("mspt", float(self.config.get("monitor_max_mspt", 60)), lambda a, b: a > b, "MSPT 持续偏高"),
            ]:
                value = snapshot.get(key)
                if isinstance(value, (int, float)) and math.isfinite(value) and compare(value, threshold):
                    errors.append(label)
        result = []
        instance = snapshot.get("instance_id") if snapshot else None
        if instance is not None:
            if self.instance is not None and instance != self.instance:
                result.append("服务器进程已重启\n发现时间：" + self._when(now)
                              + "\n上次正常：" + self._when(self.last_normal)
                              + "\n" + self._metrics(snapshot))
            self.instance = instance
        if not errors:
            if self.alerted:
                result.append("服务器状态已恢复\n恢复时间：" + self._when(now)
                              + "\n异常持续：" + str(max(0, int(now - self.first))) + " 秒\n"
                              + self._metrics(snapshot))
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
            result.append("服务器异常：" + signature + "\n首次发现：" + self._when(self.first)
                          + "\n已持续：" + str(max(0, int(now - self.first))) + " 秒"
                          + "\n上次正常：" + self._when(self.last_normal) + "\n" + self._metrics(snapshot))
        return result

    @staticmethod
    def _when(value):
        return "暂不可用" if value is None else datetime.fromtimestamp(value, timezone.utc).astimezone().isoformat(timespec="seconds")

    @staticmethod
    def _metrics(snapshot):
        if not snapshot or snapshot.get("available") is not True:
            return "TPS/MSPT：暂不可用（未使用旧指标）"
        return "TPS：" + str(snapshot.get("tps") if snapshot.get("tps") is not None else "暂不可用") + "，MSPT：" + str(
            snapshot.get("mspt") if snapshot.get("mspt") is not None else "暂不可用")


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
        self._pending_alerts = 0
        register = getattr(context, "register_web_api", None)
        if callable(register):
            for endpoint, handler, method, description in [
                ("status", self.web_status, "GET", "QQAuth 桥接配置与监控状态"),
                ("settings", self.web_settings, "POST", "保存 QQAuth 桥接配置"),
                ("test-alert", self.web_test_alert, "POST", "向已配置管理组发送测试告警"),
            ]:
                register(f"/{PLUGIN_NAME}/{endpoint}", handler, [method], description)

    async def initialize(self):
        await self._start_monitor()

    async def _start_monitor(self):
        monitor_session = str(self.config.get("monitor_session", "")).strip()
        if self.config.get("monitor_enabled", False) and monitor_session:
            if self.config.get("monitor_qq_official_group", False):
                platform_id, separator, group_openid = monitor_session.partition(":GroupMessage:")
                if not platform_id or not separator or not group_openid or ":" in group_openid:
                    raise ValueError("Invalid QQ Official group monitor_session")
            for key, default, minimum, maximum in [
                ("monitor_interval_seconds", 5, 1, 60), ("monitor_min_tps", 15, 0, 20),
                ("monitor_max_mspt", 60, 1, 60000), ("monitor_sustain_seconds", 60, 1, 3600),
                ("monitor_failure_seconds", 15, 1, 3600), ("monitor_cooldown_seconds", 300, 1, 86400),
            ]:
                value = float(self.config.get(key, default))
                if not math.isfinite(value) or not minimum <= value <= maximum:
                    raise ValueError("Invalid " + key)
            self._monitor_task = asyncio.create_task(self._monitor_loop(), name="qqauth-server-monitor")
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
            },
        }

    async def web_status(self):
        if self._closed:
            return error_response("插件正在关闭，请重载后再试", status_code=503)
        return json_response(self._public_status(), headers={"Cache-Control": "no-store"})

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
            text = ("QQAuth 测试告警\n发送时间：" + HealthAlarm._when(time.time())
                    + "\n这是一条来自 QQAuth 管理页面的测试消息。")
            try:
                sent = await self._send_alert(text)
                if sent is False:
                    self._last_alert_error = "未找到管理组会话对应的机器人"
                    return error_response(self._last_alert_error, status_code=502)
            except Exception as error:
                self._last_alert_error = "测试告警发送失败，请检查机器人连接与管理群发言权限"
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
            markdown(bool(self.config.get("reply_markdown", True)))
        return result

    @filter.platform_adapter_type(filter.PlatformAdapterType.AIOCQHTTP |
                                  filter.PlatformAdapterType.QQOFFICIAL |
                                  filter.PlatformAdapterType.QQOFFICIAL_WEBHOOK)
    @filter.event_message_type(filter.EventMessageType.GROUP_MESSAGE)
    async def on_group_message(self, event: AstrMessageEvent):
        if self._closed:
            return
        group_id = str(event.get_group_id() or "").strip()
        allowed = str(self.config.get("group_id", "")).strip()
        if not allowed or allowed == "*" or allowed != group_id:
            return
        message = normalize_command(event.message_str, ((self.config.get(key, "/" + command), command)
            for key, command in COMMANDS))
        if message is None:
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
                yield self._reply(event, reply)
            return
        if not self._closed and response.get("handled") is True:
            reply = response.get("reply", "")
            if isinstance(reply, str) and reply:
                yield self._reply(event, reply)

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
                yield self._reply(event, response["reply"])
        except Exception as error:
            logger.warning("QQAuth 恢复桥接：" + failure_reason(error))
            if isinstance(error, urllib.error.HTTPError):
                error.close()
            reply = str(self.config.get("error_reply", DEFAULT_ERROR_REPLY))
            if reply and not self._closed:
                yield self._reply(event, reply)

    def _post_json(self, payload):
        return self._request_json(payload, monitor=False)

    def _request_json(self, payload, monitor=False):
        url = bridge_url(self.config.get("qqauth_url", DEFAULT_URL))
        if monitor:
            parsed = urlsplit(url)
            url = urlunsplit(parsed._replace(path=parsed.path.removesuffix("/group") + "/monitor"))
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
            body = response.read(65537)
        if len(body) > 65536:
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
        session = str(self.config["monitor_session"]).strip()
        if self.config.get("monitor_qq_official_group", False):
            platform_id, _, group_openid = session.partition(":GroupMessage:")
            platform = self._context.get_platform_inst(platform_id)
            if platform is None:
                return False
            remember_scene = getattr(platform, "remember_session_scene", None)
            if (platform.meta().name not in ("qq_official", "qq_official_webhook")
                    or not callable(remember_scene)):
                raise ValueError("QQ Official group routing is unavailable on this adapter")
            # The configured group openid restores the route before any incoming event.
            remember_scene(group_openid, "group")
        message = MessageChain().message(text)
        markdown = getattr(message, "use_markdown", None)
        if callable(markdown):
            markdown(bool(self.config.get("reply_markdown", True)))
        return await self._context.send_message(session, message)

    async def _monitor_loop(self):
        alarm = HealthAlarm(self.config)
        pending = []
        try:
            while not self._closed:
                try:
                    snapshot = await asyncio.to_thread(self._request_json, {}, True)
                    self._last_success_at = time.time()
                    self._bridge_error = None
                except Exception as error:
                    snapshot = None
                    self._bridge_error = failure_reason(error)
                    if isinstance(error, urllib.error.HTTPError):
                        error.close()
                self._last_poll_at = time.time()
                self._snapshot = snapshot
                pending.extend(alarm.observe(snapshot, time.time()))
                # Keep a bounded queue during bot-adapter outages and retry unsent notifications.
                pending = pending[-10:]
                self._pending_alerts = len(pending)
                while pending and not self._closed:
                    try:
                        sent = await self._send_alert(pending[0])
                        if sent is False:
                            self._last_alert_error = "未找到管理组会话对应的机器人"
                            break
                        pending.pop(0)
                        self._pending_alerts = len(pending)
                        self._last_alert_at = time.time()
                        self._last_alert_error = None
                    except Exception as error:
                        self._last_alert_error = "管理组通知发送失败，请检查机器人连接与群发言权限"
                        logger.warning("QQAuth 监控通知未送达：" + type(error).__name__)
                        break
                await asyncio.sleep(max(1, min(60, float(self.config.get("monitor_interval_seconds", 5)))))
        except asyncio.CancelledError:
            pass

    async def terminate(self):
        self._closed = True
        await self._stop_monitor()
