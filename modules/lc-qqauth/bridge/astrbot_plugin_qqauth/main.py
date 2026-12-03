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
from urllib.parse import urlsplit, urlunsplit

from astrbot.api import AstrBotConfig, logger
from astrbot.api.event import AstrMessageEvent, MessageChain, filter
from astrbot.api.star import Context, Star


COMMANDS = (("bind_prefix", "验证"), ("unbind_prefix", "解绑"),
            ("password_reset_prefix", "改密"), ("account_status_prefix", "账号状态"),
            ("emergency_freeze_prefix", "紧急冻结"), ("unfreeze_prefix", "解除冻结"),
            ("recovery_prefix", "恢复"), ("server_status_prefix", "查询"))
DEFAULT_URL = "http://127.0.0.1:12312/qqauth/group"
DEFAULT_ERROR_REPLY = "QQ 验证服务暂不可用，请稍后重试。"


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

    async def initialize(self):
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
                yield event.plain_result(reply)
            return
        if not self._closed and response.get("handled") is True:
            reply = response.get("reply", "")
            if isinstance(reply, str) and reply:
                yield event.plain_result(reply)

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
                yield event.plain_result(response["reply"])
        except Exception as error:
            logger.warning("QQAuth 恢复桥接：" + failure_reason(error))
            if isinstance(error, urllib.error.HTTPError):
                error.close()
            reply = str(self.config.get("error_reply", DEFAULT_ERROR_REPLY))
            if reply and not self._closed:
                yield event.plain_result(reply)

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
        return await self._context.send_message(session, MessageChain().message(text))

    async def _monitor_loop(self):
        alarm = HealthAlarm(self.config)
        pending = []
        try:
            while not self._closed:
                try:
                    snapshot = await asyncio.to_thread(self._request_json, {}, True)
                except Exception as error:
                    snapshot = None
                    if isinstance(error, urllib.error.HTTPError):
                        error.close()
                pending.extend(alarm.observe(snapshot, time.time()))
                # Keep a bounded queue during bot-adapter outages and retry unsent notifications.
                pending = pending[-10:]
                while pending and not self._closed:
                    try:
                        sent = await self._send_alert(pending[0])
                        if sent is False:
                            break
                        pending.pop(0)
                    except Exception as error:
                        logger.warning("QQAuth 监控通知未送达：" + type(error).__name__)
                        break
                await asyncio.sleep(max(1, min(60, float(self.config.get("monitor_interval_seconds", 5)))))
        except asyncio.CancelledError:
            pass

    async def terminate(self):
        self._closed = True
        if self._monitor_task is not None:
            self._monitor_task.cancel()
            await self._monitor_task
