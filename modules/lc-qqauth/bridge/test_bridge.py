"""Local tests; AstrBot is stubbed and no network is used."""
import asyncio
import importlib.util
import json
import pathlib
import socket
import ssl
import sys
import tempfile
import threading
import time
import types
import unittest
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch

api = types.ModuleType("astrbot.api")
api.AstrBotConfig = dict
warnings = []
api.logger = types.SimpleNamespace(info=lambda _: None, warning=warnings.append)
events = types.ModuleType("astrbot.api.event")
events.AstrMessageEvent = object
class MessageChain:
    def __init__(self):
        self.chain = []
        self.text = ""
    def at(self, name, qq):
        self.mention = At(qq)
        self.chain.append(self.mention)
        return self
    def message(self, text):
        self.chain.append(Plain(text))
        self.text += text
        return self
    def use_markdown(self, enabled):
        self.markdown = enabled
        return self
events.MessageChain = MessageChain
class Filters:
    PlatformAdapterType = types.SimpleNamespace(QQOFFICIAL=1, QQOFFICIAL_WEBHOOK=2, AIOCQHTTP=4)
    EventMessageType = types.SimpleNamespace(GROUP_MESSAGE=1, PRIVATE_MESSAGE=2)
    @staticmethod
    def platform_adapter_type(value):
        def decorate(fn):
            fn.adapter_types = value
            return fn
        return decorate
    @staticmethod
    def event_message_type(*args): return lambda fn: fn
events.filter = Filters
stars = types.ModuleType("astrbot.api.star")
stars.Context = object
class Star:
    def __init__(self, context): pass
stars.Star = Star
web = types.ModuleType("astrbot.api.web")
class WebRequest:
    payload = None
    async def json(self, default=None):
        return self.payload if self.payload is not None else default
web.request = WebRequest()
def json_response(data, status_code=200, headers=None):
    return types.SimpleNamespace(data=data, status_code=status_code, headers=headers or {})
web.json_response = json_response
web.error_response = lambda message, status_code=400: json_response(
    {"status": "error", "message": message}, status_code=status_code)
for name, module in [("astrbot", types.ModuleType("astrbot")), ("astrbot.api", api),
                     ("astrbot.api.event", events), ("astrbot.api.star", stars), ("astrbot.api.web", web)]:
    sys.modules[name] = module
components = types.ModuleType("astrbot.api.message_components")
class At:
    def __init__(self, qq): self.qq = qq
class Plain:
    def __init__(self, text): self.text = text
components.At, components.Plain = At, Plain
sys.modules["astrbot.api.message_components"] = components
plugin_root = pathlib.Path(__file__).resolve().parent / "astrbot_plugin_qqauth"
spec = importlib.util.spec_from_file_location("qqauth_bridge", plugin_root / "main.py")
bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bridge)

class Event:
    def __init__(self, group="g", sender="actual", text="改密 123456"):
        self.group, self.sender, self.message_str, self.stopped = group, sender, text, False
    def get_group_id(self): return self.group
    def get_sender_id(self): return self.sender
    def stop_event(self): self.stopped = True
    def plain_result(self, text): return text

class SavedConfig(dict):
    def __init__(self, values=None):
        super().__init__(values or {})
        self.saved = []
        self.fail = False
    def save_config(self):
        if self.fail:
            raise OSError("must not expose private details")
        self.saved.append(dict(self))

class Tests(unittest.IsolatedAsyncioTestCase):
    def test_command_normalization(self):
        self.assertEqual("/改密 123456", bridge.normalize_command("改密 123456", [("/改密", "改密")]))
        self.assertEqual("/验证 123456", bridge.normalize_command("/验证 123456", [("/验证", "验证")]))
        self.assertEqual("/验证 123456", bridge.normalize_command("绑定 123456", [("/绑定", "验证")]))
        self.assertIsNone(bridge.normalize_command("绑定者 123456", [("/绑定", "验证")]))
        self.assertIsNone(bridge.normalize_command("chat", [("", "验证")]))
        self.assertIsNone(bridge.normalize_command("//验证 123456", [("/验证", "验证")]))

    def test_default_address_matches_server(self):
        schema = json.loads((plugin_root / "_conf_schema.json").read_text(encoding="utf-8"))
        self.assertEqual("http://127.0.0.1:12312/qqauth/group", bridge.DEFAULT_URL)
        self.assertEqual(bridge.DEFAULT_URL, schema["qqauth_url"]["default"])
        self.assertIs(schema["qqauth_token"]["secret"], True)
        self.assertEqual(bridge.DEFAULT_ERROR_REPLY, schema["error_reply"]["default"])
        self.assertEqual(7, bridge.QQAuthBridge.on_group_message.adapter_types)
        server_config = (plugin_root.parents[1] / "src/main/resources/config.yml").read_text(encoding="utf-8")
        self.assertIn("port: 12312", server_config)

    def test_base_address_and_trailing_slash(self):
        for address in ["http://127.0.0.1:12312", "http://127.0.0.1:12312/",
                        "http://127.0.0.1:12312/qqauth/group/"]:
            self.assertEqual(bridge.DEFAULT_URL, bridge.bridge_url(address))
        self.assertEqual("https://bridge.example/proxy/qqauth/group",
                         bridge.bridge_url("https://bridge.example/proxy/qqauth/group"))
        for address in ["localhost:12312", "ws://localhost:12312", "http://user:password@localhost"]:
            with self.assertRaises(ValueError):
                bridge.bridge_url(address)
    async def test_identity_and_reset_reply(self):
        plugin = bridge.QQAuthBridge(None, {"group_id": "g"})
        payloads = []
        def post(payload):
            payloads.append(payload)
            return {"ok": True, "handled": True, "reply": "success"}
        plugin._post_json = post
        event = Event()
        self.assertEqual(["success"], [item async for item in plugin.on_group_message(event)])
        self.assertTrue(event.stopped)
        self.assertEqual({"group_id":"g", "sender_id":"actual", "message":"/改密 123456"}, payloads[0])
        await plugin.terminate()
        self.assertEqual([], [item async for item in plugin.on_group_message(Event())])

    async def test_custom_prefix_is_converted_to_server_command(self):
        plugin = bridge.QQAuthBridge(None, {"group_id": "g", "bind_prefix": "/绑定"})
        payloads = []
        plugin._post_json = lambda payload: (payloads.append(payload) or {"ok": True, "handled": True, "reply": "已绑定"})
        result = [item async for item in plugin.on_group_message(Event(text="绑定 123456"))]
        self.assertEqual(["已绑定"], result)
        self.assertEqual("/验证 123456", payloads[0]["message"])

    async def test_account_commands_and_group_recovery_preserve_sender(self):
        plugin = bridge.QQAuthBridge(None, {"group_id": "g", "emergency_freeze_prefix": "/冻结"})
        payloads = []
        plugin._post_json = lambda payload: (payloads.append(payload) or {"ok":True,"handled":True,"reply":"完成"})
        for command in ["账号状态", "冻结", "解除冻结", "查询", "恢复 12345678"]:
            event = Event(text=command)
            self.assertEqual(["完成"], [item async for item in plugin.on_group_message(event)])
            self.assertTrue(event.stopped)
            self.assertEqual("actual", payloads[-1]["sender_id"])
        self.assertEqual("/紧急冻结", payloads[1]["message"])
        self.assertEqual("/恢复 12345678", payloads[-1]["message"])

    async def test_optional_private_recovery_uses_configured_binding_group(self):
        plugin = bridge.QQAuthBridge(None, {"group_id":"g"})
        payloads = []
        plugin._post_json = lambda payload: (payloads.append(payload) or {"ok":True,"handled":True,"reply":"完成"})
        event = Event(group="", text="/恢复 12345678")
        self.assertEqual(["完成"], [item async for item in plugin.on_private_message(event)])
        self.assertTrue(event.stopped)
        self.assertEqual({"group_id":"g","sender_id":"actual","message":"/恢复 12345678"}, payloads[0])
        ordinary = Event(group="", text="/查询")
        self.assertEqual([], [item async for item in plugin.on_private_message(ordinary)])
        self.assertFalse(ordinary.stopped)

    def test_monitor_sustain_cooldown_and_recovery(self):
        alarm = bridge.HealthAlarm({})
        normal = {"available":True,"instance_id":"one","tps":20.0,"mspt":20}
        self.assertEqual([], alarm.observe(normal, 100))
        slow = dict(normal, tps=10.0)
        self.assertEqual([], alarm.observe(slow, 105))
        self.assertEqual([], alarm.observe(dict(slow, mspt=80), 120))
        alert = alarm.observe(slow, 165)
        self.assertEqual(1, len(alert))
        self.assertIn("TPS", alert[0])
        self.assertEqual([], alarm.observe(slow, 170))
        self.assertEqual(1, len(alarm.observe(slow, 465)))
        restored = alarm.observe(normal, 470)
        self.assertEqual(1, len(restored))
        self.assertIn("已恢复", restored[0])
        self.assertEqual([], alarm.observe(normal, 475))

    def test_monitor_stall_stop_restart_and_missing_metrics(self):
        alarm = bridge.HealthAlarm({})
        normal = {"available":True,"instance_id":"one","tps":None,"mspt":None}
        self.assertEqual([], alarm.observe(normal, 100))
        stale = dict(normal, available=False, tps=20, mspt=20)
        self.assertEqual([], alarm.observe(stale, 110))
        alert = alarm.observe(stale, 125)[0]
        self.assertIn("主线程", alert)
        self.assertIn("暂不可用", alert)
        self.assertNotIn("TPS：20", alert)
        self.assertEqual([], alarm.observe(None, 130))
        self.assertEqual([], alarm.observe(None, 150))  # Existing incident still respects cooldown.
        restarted = alarm.observe(dict(normal, instance_id="two"), 160)
        self.assertTrue(any("进程已重启" in message for message in restarted))
        self.assertTrue(any("已恢复" in message for message in restarted))

    def test_monitor_http_uses_same_token_and_sibling_endpoint(self):
        paths = []
        def respond(handler):
            paths.append((handler.path, handler.headers.get("X-QQAuth-Token")))
            handler.send_response(200)
            handler.end_headers()
            handler.wfile.write(b'{"ok":true,"available":false,"instance_id":"one","sampled_at":1000}')
        plugin = bridge.QQAuthBridge(None, {"qqauth_url":self.server(respond),"qqauth_token":"unit-token"})
        self.assertFalse(plugin._request_json({}, True)["available"])
        self.assertEqual([("/qqauth/monitor","unit-token")], paths)

    async def test_monitor_initialization_and_termination(self):
        plugin = bridge.QQAuthBridge(None, {})
        await plugin.initialize()
        self.assertIsNone(plugin._monitor_task)
        await plugin.terminate()
        invalid = bridge.QQAuthBridge(None, {"monitor_enabled":True,"monitor_session":"p:GroupMessage:g",
                                                "monitor_interval_seconds":0})
        with self.assertRaises(ValueError):
            await invalid.initialize()

    async def test_qq_official_alert_restores_group_route_after_restart(self):
        session = "qqbot:GroupMessage:group-openid"
        cached_scenes = {}
        platform = types.SimpleNamespace(
            meta=lambda: types.SimpleNamespace(name="qq_official"),
            remember_session_scene=cached_scenes.__setitem__,
            _session_scene=cached_scenes, _allow_group_proactive_send=True,
        )

        async def send_message(destination, message):
            self.assertEqual({"group-openid": "group"}, cached_scenes)
            self.assertEqual(session, destination)
            self.assertEqual("server alert", message.text)
            self.assertTrue(message.markdown)
            return True

        def get_platform_inst(platform_id):
            self.assertEqual("qqbot", platform_id)
            return platform

        context = types.SimpleNamespace(get_platform_inst=get_platform_inst, send_message=send_message)
        plugin = bridge.QQAuthBridge(context, {"monitor_session": session, "monitor_qq_official_group": True})
        async def strict(platform, group, text, message_id=None):
            self.assertEqual({"group-openid": "group"}, cached_scenes)
            self.assertEqual("group-openid", group)
            self.assertEqual("server alert", text)
            self.assertIsNone(message_id)
            return True
        plugin._strict_markdown = strict
        self.assertTrue(await plugin._send_alert("server alert"))

    def test_web_routes_are_scoped_to_plugin(self):
        routes = []
        context = types.SimpleNamespace(register_web_api=lambda *args: routes.append(args))
        bridge.QQAuthBridge(context, {})
        self.assertEqual([
            ("/astrbot_plugin_qqauth/status", ["GET"]),
            ("/astrbot_plugin_qqauth/settings", ["POST"]),
            ("/astrbot_plugin_qqauth/test-alert", ["POST"]),
            ("/astrbot_plugin_qqauth/templates", ["GET"]),
        ], [(path, methods) for path, _, methods, _ in routes])
        metadata = (plugin_root / "metadata.yaml").read_text(encoding="utf-8")
        self.assertIn("version: " + bridge.VERSION, metadata)
        self.assertIn("target: plugin_page", metadata)
        self.assertTrue((plugin_root / "views/settings/index.html").is_file())

    async def test_web_settings_preserve_token_and_verification_group(self):
        config = SavedConfig({"qqauth_token": "private-unit-token", "group_id": "verification-group"})
        plugin = bridge.QQAuthBridge(None, config)
        web.request.payload = {"monitor_session": "test-platform:GroupMessage:management-group",
                               "qqauth_token": ""}
        response = await plugin.web_settings()
        self.assertEqual(200, response.status_code)
        self.assertTrue(response.data["saved"])
        self.assertEqual("private-unit-token", config["qqauth_token"])
        self.assertEqual("verification-group", config["group_id"])
        self.assertEqual("management-group", config["monitor_session"].rsplit(":", 1)[1])
        self.assertEqual(1, len(config.saved))
        self.assertTrue(response.data["settings"]["token_configured"])
        self.assertNotIn("qqauth_token", response.data["settings"])
        self.assertNotIn("private-unit-token", json.dumps(response.data))
        web.request.payload = {"qqauth_token": "replacement-token"}
        response = await plugin.web_settings()
        self.assertEqual("replacement-token", config.saved[-1]["qqauth_token"])
        self.assertNotIn("replacement-token", json.dumps(response.data))
        self.assertEqual("no-store", response.headers["Cache-Control"])

    async def test_web_settings_validation_and_failed_save_leave_config_untouched(self):
        config = SavedConfig({"qqauth_token": "private-unit-token", "group_id": "g"})
        plugin = bridge.QQAuthBridge(None, config)
        original = dict(config)
        for changes in [
            None, [], {"unknown": True}, {"monitor_enabled": "true"},
            {"monitor_interval_seconds": 0}, {"timeout_seconds": 61},
            {"monitor_min_tps": float("nan")}, {"monitor_sustain_seconds": True},
            {"monitor_enabled": True}, {"monitor_session": "platform:FriendMessage:user"},
            {"bind_prefix": "/same", "unbind_prefix": "same"},
            {"bind_prefix": "绑定 参数"}, {"qqauth_url": "https://user:secret@example.invalid"},
        ]:
            web.request.payload = changes
            response = await plugin.web_settings()
            self.assertEqual(400, response.status_code, str(changes))
            self.assertEqual(original, config)
        self.assertEqual([], config.saved)
        config.fail = True
        web.request.payload = {"group_id": "other"}
        response = await plugin.web_settings()
        self.assertEqual(500, response.status_code)
        self.assertEqual(original, config)
        self.assertNotIn("private", json.dumps(response.data))

    async def test_web_settings_preserve_native_wildcard_disable_semantics(self):
        config = SavedConfig({"group_id": "verification-group"})
        plugin = bridge.QQAuthBridge(None, config)
        web.request.payload = {"group_id": "*"}
        response = await plugin.web_settings()
        self.assertEqual(200, response.status_code)
        self.assertEqual("*", response.data["settings"]["group_id"])
        self.assertEqual("*", config.saved[-1]["group_id"])
        plugin._post_json = lambda payload: self.fail("Disabled groups must not forward messages")
        event = Event(group="any-group", text="/验证 123456")
        self.assertEqual([], [item async for item in plugin.on_group_message(event)])
        self.assertFalse(event.stopped)

    async def test_saved_monitor_settings_take_effect_without_reload(self):
        config = SavedConfig({"qqauth_token": "unit-token", "group_id": "original", "group_mute_sync_enabled": False})
        plugin = bridge.QQAuthBridge(None, config)
        async def wait_for_cancel(alerts_enabled):
            self.assertTrue(alerts_enabled)
            await asyncio.Future()
        plugin._monitor_loop = wait_for_cancel
        web.request.payload = {"monitor_enabled": True, "monitor_session": "platform:GroupMessage:group"}
        response = await plugin.web_settings()
        self.assertEqual(200, response.status_code)
        task = plugin._monitor_task
        self.assertFalse(task.done())
        self.assertTrue(response.data["monitor"]["running"])
        web.request.payload = {"monitor_enabled": False}
        response = await plugin.web_settings()
        self.assertEqual(200, response.status_code)
        self.assertTrue(task.cancelled())
        self.assertIsNone(plugin._monitor_task)
        self.assertFalse(response.data["monitor"]["running"])
        self.assertEqual("original", config["group_id"])
        await plugin.terminate()

    async def test_test_alert_uses_existing_plugin_sender_even_when_monitor_disabled(self):
        plugin = bridge.QQAuthBridge(None, {"monitor_session": "platform:GroupMessage:group"})
        sent = []
        async def send(text):
            sent.append(text)
            return True
        plugin._send_alert = send
        response = await plugin.web_test_alert()
        self.assertEqual(200, response.status_code)
        self.assertTrue(response.data["sent"])
        self.assertEqual(1, len(sent))
        self.assertIn("QQAuth 测试告警", sent[0])
        self.assertIsNotNone(plugin._last_alert_at)
        self.assertIsNone(plugin._monitor_task)

    async def test_test_alert_failure_and_shutdown_are_reported_without_secret_details(self):
        plugin = bridge.QQAuthBridge(None, {})
        self.assertEqual(400, (await plugin.web_test_alert()).status_code)
        plugin.config["monitor_session"] = "platform:GroupMessage:group"
        async def missing(_): return False
        plugin._send_alert = missing
        self.assertEqual(502, (await plugin.web_test_alert()).status_code)
        async def fail(_): raise ValueError("private-session-and-token")
        plugin._send_alert = fail
        response = await plugin.web_test_alert()
        self.assertEqual(502, response.status_code)
        self.assertNotIn("private", json.dumps(response.data))
        await plugin.terminate()
        self.assertEqual(503, (await plugin.web_test_alert()).status_code)
        self.assertEqual(503, (await plugin.web_status()).status_code)
        web.request.payload = {}
        self.assertEqual(503, (await plugin.web_settings()).status_code)

    async def test_status_never_shows_stale_or_stalled_metrics(self):
        plugin = bridge.QQAuthBridge(None, {"qqauth_token": "unit-secret"})
        plugin._monitor_task = asyncio.create_task(asyncio.sleep(60))
        plugin._last_poll_at = time.time()
        plugin._snapshot = {"available": True, "tps": 20, "mspt": 40}
        response = await plugin.web_status()
        self.assertEqual(20, response.data["monitor"]["sample"]["tps"])
        self.assertNotIn("unit-secret", json.dumps(response.data))
        plugin._snapshot["available"] = False
        response = await plugin.web_status()
        self.assertIsNone(response.data["monitor"]["sample"]["tps"])
        plugin._last_poll_at -= 120
        response = await plugin.web_status()
        self.assertFalse(response.data["monitor"]["fresh"])
        self.assertIsNone(response.data["monitor"]["sample"])
        await plugin.terminate()

    async def test_markdown_always_enabled_and_old_result_compatibility(self):
        class MarkdownResult:
            def __init__(self, text):
                self.text, self.enabled = text, None
            def use_markdown(self, enabled):
                self.enabled = enabled
                return self
        plugin = bridge.QQAuthBridge(None, {"group_id": "g"})
        plugin._post_json = lambda payload: {"ok": True, "handled": True, "reply": "**账号状态**"}
        for enabled in (True, False):
            plugin.config["reply_markdown"] = enabled
            event = Event(text="/账号状态")
            event.plain_result = MarkdownResult
            results = [item async for item in plugin.on_group_message(event)]
            self.assertEqual(1, len(results))
            self.assertTrue(results[0].enabled)
            self.assertTrue(event.stopped)
        legacy = Event(text="/账号状态")
        self.assertEqual(["**账号状态**"], [item async for item in plugin.on_group_message(legacy)])

    async def test_alert_forces_markdown_despite_legacy_option(self):
        messages = []
        async def send(_, message):
            messages.append(message)
            return True
        context = types.SimpleNamespace(send_message=send)
        plugin = bridge.QQAuthBridge(context, {"monitor_session": "platform:GroupMessage:group",
                                              "reply_markdown": False})
        self.assertTrue(await plugin._send_alert("test"))
        self.assertTrue(messages[0].markdown)

    async def test_allowlist_and_ordinary_chat(self):
        for config, event in [({}, Event()), ({"group_id":"*"}, Event()), ({"group_id":"g"}, Event(group="wrong")),
                              ({"group_id":"g"}, Event(text="chat"))]:
            plugin = bridge.QQAuthBridge(None, config)
            plugin._post_json = lambda payload: self.fail("Must not forward")
            self.assertEqual([], [item async for item in plugin.on_group_message(event)])
            self.assertFalse(event.stopped)
    async def test_overload_and_unhandled_silent(self):
        plugin = bridge.QQAuthBridge(None, {"group_id":"g"})
        for _ in range(4): await plugin._slots.acquire()
        event = Event()
        self.assertEqual([], [item async for item in plugin.on_group_message(event)])
        self.assertTrue(event.stopped)
        for _ in range(4): plugin._slots.release()
        plugin._post_json = lambda payload: {"ok":True,"handled":False,"reply":"ignored"}
        self.assertEqual([], [item async for item in plugin.on_group_message(Event())])

    async def test_failure_reply_can_be_customized_or_disabled(self):
        warnings.clear()
        plugin = bridge.QQAuthBridge(None, {"group_id": "g", "error_reply": "稍后再试"})
        def fail(payload):
            raise urllib.error.HTTPError("http://secret.invalid/123456", 401, "Unauthorized", {}, None)
        plugin._post_json = fail
        event = Event(text="验证 123456")
        self.assertEqual(["稍后再试"], [item async for item in plugin.on_group_message(event)])
        self.assertTrue(event.stopped)
        self.assertIn("HTTP 401", warnings[-1])
        self.assertNotIn("123456", warnings[-1])
        plugin.config["error_reply"] = ""
        self.assertEqual([], [item async for item in plugin.on_group_message(Event())])

    def test_safe_diagnostics(self):
        self.assertIn("证书", bridge.failure_reason(urllib.error.URLError(ssl.SSLError("secret"))))
        self.assertIn("超时", bridge.failure_reason(TimeoutError("secret")))
        self.assertIn("端口", bridge.failure_reason(urllib.error.URLError("secret")))
        self.assertNotIn("secret", bridge.failure_reason(ValueError("secret")))
        self.assertIn("连接被拒绝", bridge.failure_reason(urllib.error.URLError(ConnectionRefusedError())))
        self.assertIn("域名解析失败", bridge.failure_reason(urllib.error.URLError(socket.gaierror())))

    def test_http_request_and_response(self):
        received = []
        def respond(handler):
            size = int(handler.headers["Content-Length"])
            received.append((handler.path, handler.headers.get("X-QQAuth-Token"), json.loads(handler.rfile.read(size))))
            data = json.dumps({"ok": True, "handled": True, "reply": "验证成功"}).encode("utf-8")
            handler.send_response(200)
            handler.send_header("Content-Type", "application/json")
            handler.send_header("Content-Length", str(len(data)))
            handler.end_headers()
            handler.wfile.write(data)
        url = self.server(respond)
        plugin = bridge.QQAuthBridge(None, {"qqauth_url": url.removesuffix("/qqauth/group"), "qqauth_token": "test-token"})
        payload = {"group_id": "g", "sender_id": "real", "message": "/验证 123456"}
        self.assertEqual("验证成功", plugin._post_json(payload)["reply"])
        self.assertEqual(("/qqauth/group", "test-token", payload), received[0])

    def test_http_errors_and_redirect_rejection(self):
        seen = []
        def respond(handler):
            seen.append(handler.path)
            handler.send_response(302 if handler.path == "/qqauth/group" else 200)
            handler.send_header("Location", "/redirected")
            handler.end_headers()
        plugin = bridge.QQAuthBridge(None, {"qqauth_url": self.server(respond), "qqauth_token": "test-token"})
        with self.assertRaises(urllib.error.HTTPError) as error:
            plugin._post_json({"group_id": "g", "sender_id": "real", "message": "/验证 123456"})
        self.assertEqual(302, error.exception.code)
        self.assertEqual(["/qqauth/group"], seen)
        error.exception.close()

    def test_invalid_server_response(self):
        def respond(handler):
            handler.send_response(200)
            handler.end_headers()
            handler.wfile.write(b'{"ok":true,"handled":"yes","reply":"done"}')
        plugin = bridge.QQAuthBridge(None, {"qqauth_url": self.server(respond), "qqauth_token": "test-token"})
        with self.assertRaises(ValueError):
            plugin._post_json({"group_id": "g", "sender_id": "real", "message": "/验证 123456"})

    def server(self, respond):
        class Handler(BaseHTTPRequestHandler):
            def do_POST(self): respond(self)
            def log_message(self, *args): pass
        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(thread.join, 3)
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return f"http://127.0.0.1:{server.server_port}/qqauth/group"

class ModerationTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)

    def plugin(self, config=None, platforms=None):
        context = types.SimpleNamespace(get_platform_inst=lambda key: (platforms or {}).get(key))
        plugin = bridge.QQAuthBridge(context, config or {})
        plugin._state_path = pathlib.Path(self.directory.name) / "group-sync.json"
        return plugin

    async def test_adapter_failures_preserve_successful_heartbeat_and_retry_events(self):
        for stage in ("delivery", "reconcile"):
            with self.subTest(stage=stage):
                plugin = self.plugin({"monitor_session": "staff:GroupMessage:group",
                                      "monitor_failure_seconds": 1})
                snapshot = {"ok": True, "available": True, "instance_id": "game",
                            "sampled_at": 1000, "tps": 20, "mspt": 1, "events": []}
                plugin._request_json = lambda *args: snapshot
                calls = []
                async def deliver(*args, **kwargs):
                    calls.append("delivery")
                    if stage == "delivery": raise RuntimeError("adapter unavailable")
                async def reconcile(*args, **kwargs):
                    calls.append("reconcile")
                    if stage == "reconcile": raise RuntimeError("adapter unavailable")
                async def stop(_):
                    plugin._closed = True
                plugin._deliver_events, plugin._reconcile_mutes = deliver, reconcile
                with patch.object(bridge.asyncio, "sleep", side_effect=stop):
                    await plugin._monitor_loop(True)
                self.assertIs(snapshot, plugin._snapshot)
                self.assertIsNone(plugin._bridge_error)
                self.assertIsNotNone(plugin._last_alert_error)
                self.assertEqual(["delivery", "reconcile"], calls)
                self.assertEqual([], plugin._pending_acks)
                self.assertEqual(0, plugin._pending_alerts)

    async def test_failed_http_poll_still_reports_unreachable_without_processing_old_events(self):
        plugin = self.plugin()
        def fail(*args): raise urllib.error.URLError(ConnectionRefusedError())
        async def forbidden(*args, **kwargs): self.fail("Failed polls must not process stale events")
        async def stop(_): plugin._closed = True
        plugin._request_json = fail
        plugin._deliver_events = plugin._reconcile_mutes = forbidden
        with patch.object(bridge.asyncio, "sleep", side_effect=stop):
            await plugin._monitor_loop(True)
        self.assertIsNone(plugin._snapshot)
        self.assertIn("连接被拒绝", plugin._bridge_error)

    def test_alarm_uses_configured_name_without_a_game_snapshot(self):
        self.assertIn("Miyora", bridge.render_template({"server_name": "Miyora 星梦・月汐"},
                                                      "alarm", {"content": "offline"}))
        self.assertIn("Realm", bridge.render_template({"server_name": "Miyora"}, "alarm",
                                                       {"server_name": "Realm", "content": "online"}))

    def event(self, text, components=None, admin=False, role="member", pid="bot", group="other"):
        event = Event(group=group, sender="12345", text=text)
        event.get_platform_id = lambda: pid
        event.get_message_id = lambda: "message-unique"
        event.is_admin = lambda: admin
        event.get_self_id = lambda: "bot-user"
        event.message_obj = types.SimpleNamespace(raw_message={"sender": {"role": role}})
        if components is not None:
            event.get_messages = lambda: components
        return event

    @staticmethod
    def platform(name):
        return types.SimpleNamespace(meta=lambda: types.SimpleNamespace(name=name))

    def test_typed_mentions_and_raw_duration(self):
        event = self.event("not-used", [At("bot-user"), Plain("/mute "), At("qq-openid"),
                                          Plain(" 2month 多次刷屏")])
        command = bridge.moderation_command(event, {})
        self.assertEqual({"action": "mute", "target_type": "qq", "target": "qq-openid",
                          "duration": "2month", "reason": "多次刷屏"}, command)
        named = bridge.moderation_command(self.event("/ban Player_Name 1y reason"), {})
        self.assertEqual("name", named["target_type"])
        self.assertEqual("1y", named["duration"])

    def test_ban_permanent_omitted_duration_and_warn_reason(self):
        for text, duration, reason in (
            ("ban Player_Name", "", ""),
            ("/封禁 Player_Name 多次恶意刷屏", "", "多次恶意刷屏"),
            ("ban Player_Name 12h 多次恶意刷屏", "12h", "多次恶意刷屏"),
            ("ban Player_Name 1.5h 在服务端拒绝无效时长", "1.5h", "在服务端拒绝无效时长"),
            ("ban Player_Name -- 5 recent incidents", "", "5 recent incidents"),
        ):
            with self.subTest(text=text):
                parsed = bridge.moderation_command(self.event(text), {})
                self.assertEqual((duration, reason), (parsed["duration"], parsed["reason"]))
        parsed = bridge.moderation_command(self.event("", [Plain("/警告 "), At("openid"), Plain(" 1d reason")]), {})
        self.assertEqual({"action": "warn", "target_type": "qq", "target": "openid",
                          "duration": "", "reason": "1d reason"}, parsed)

    def test_display_text_cannot_become_a_qq_identity(self):
        for text in ("cx @12345", "cx @玩家(12345)"):
            with self.assertRaises(ValueError):
                bridge.moderation_command(self.event(text), {})
        command = bridge.moderation_command(self.event("cx 12345"), {})
        self.assertEqual("name", command["target_type"])
        with self.assertRaises(ValueError):
            bridge.moderation_command(self.event("", [Plain("cx "), At("one"), At("two")]), {})

    async def test_all_group_moderation_preserves_identity_and_stable_request(self):
        plugin = self.plugin({"group_id": "bound", "identity_routes": '{"bound":"bot","foreign":"another-bot"}'})
        payloads = []
        plugin._post_moderation = lambda payload: (payloads.append(payload) or {
            "ok": True, "handled": True, "reply": "已封禁", "data": {"player": "Player_Name", "id": "1"}})
        for _ in range(2):
            event = self.event("/封禁 Player_Name 30m 违规", admin=True)
            self.assertEqual(["已封禁"], [item async for item in plugin.on_group_message(event)])
            self.assertTrue(event.stopped)
        self.assertEqual(payloads[0]["request_id"], payloads[1]["request_id"])
        self.assertEqual(64, len(payloads[0]["request_id"]))
        self.assertEqual("other", payloads[0]["group_id"])
        self.assertEqual("12345", payloads[0]["sender_id"])
        self.assertTrue(payloads[0]["actor_admin"])
        self.assertEqual("30m", payloads[0]["duration"])
        self.assertEqual(["bound", "other"], payloads[0]["binding_groups"])
        self.assertTrue(plugin._state_path.is_file())

    @classmethod
    def official_platform(cls, proactive=True):
        platform = cls.platform("qq_official")
        platform._session_scene = {}
        platform.remember_session_scene = platform._session_scene.__setitem__
        platform._allow_group_proactive_send = proactive
        return platform

    @staticmethod
    def applied_warning(bindings, count=4):
        return {"ok": True, "handled": True, "status": "applied",
                "reply": "**处罚结果**\n已警告",
                "message_key": "mod_result_warn",
                "message_args": {"server_name": "Test Realm", "player": "PlayerName", "reason": "刷屏",
                                 "warning_line": {"message_key": "mod_warn_count", "message_args": {"count": count}}},
                "data": {"id": "warn-entry", "action": "WARN", "server_name": "Test Realm",
                         "player": "PlayerName", "reason": "刷屏", "warning_count": count,
                         "operator": "QQ:12345", "created_at": 1796356800000, "expires_at": 0,
                         "bindings": bindings}}

    async def test_unbound_warning_counts_persist_and_require_server_authorization(self):
        platform = self.official_platform(proactive=False)
        config = {"player_mute_notice_session": "bot:GroupMessage:other",
                  "monitor_session": "staff:GroupMessage:management",
                  "template_mod_result_warn": "**管理组警告结果** {player}{warning_line}"}
        plugin = self.plugin(config, {"bot": platform})
        calls, sent, alerts = [], [], []

        def moderation(payload):
            calls.append(payload)
            if not payload["actor_admin"]:
                return {"ok": True, "handled": True, "reply": "**无权操作**",
                        "message_key": "mod_forbidden", "message_args": {}}
            return {"ok": True, "handled": True, "status": "unbound", "reply": "**未绑定游戏账号**",
                    "message_key": "mod_warn_unbound", "message_args": {},
                    "data": {"server_name": "Test Realm"}}

        async def request(adapter, method, path, payload=None):
            self.assertIs(platform, adapter)
            self.assertEqual("POST", method)
            self.assertEqual("/v2/groups/other/messages", path)
            self.assertEqual(2, payload["msg_type"])
            sent.append((payload["msg_id"], payload["markdown"]["content"]))
            return {"id": "qq-accepted"}

        async def alert(text):
            alerts.append(text)
            return True

        plugin._post_moderation = moderation
        plugin._official_request = request
        plugin._send_alert = alert
        components = [Plain("/warn "), At("unbound"), Plain(" 刷屏")]
        restricted = self.event("", components)
        self.assertEqual([], [result async for result in plugin.on_group_message(restricted)])
        self.assertIn("无权操作", sent[-1][1])
        self.assertNotIn("<qqbot-at-user", sent[-1][1])
        self.assertEqual({}, plugin._group_warning_counts)
        self.assertEqual([], alerts)

        event = self.event("", components, admin=True)
        event.get_message_id = lambda: "authorized"
        for _ in range(2):
            self.assertEqual([], [result async for result in plugin.on_group_message(event)])
        self.assertEqual(2, len(sent))
        self.assertEqual(1, len(alerts))
        message_id, text = sent[-1]
        self.assertEqual("authorized", message_id)
        self.assertIn('**警告 · <qqbot-at-user id="unbound" />**', text)
        self.assertEqual(1, text.count("<qqbot-at-user"))
        self.assertNotIn("群成员", text)
        self.assertIn("Test Realm", text)
        self.assertIn("**已警告**：1 次", text)
        self.assertNotIn("管理组警告结果", text)
        self.assertIn("**管理组警告结果**", alerts[0])
        self.assertIn("**累计警告**：1 次", alerts[0])
        self.assertNotIn("<qqbot-at-user", alerts[0])
        self.assertEqual(["warn", "warn"], [item["action"] for item in calls])

        restored = self.plugin(config, {"bot": platform})
        restored._load_state()
        restored._post_moderation = moderation
        restored._official_request = request
        restored._send_alert = alert
        self.assertEqual([], [result async for result in restored.on_group_message(event)])
        self.assertEqual(2, len(sent))
        self.assertEqual(1, len(alerts))
        event.get_message_id = lambda: "new-message"
        self.assertEqual([], [result async for result in restored.on_group_message(event)])
        self.assertIn("**已警告**：2 次", sent[-1][1])
        self.assertIn("**累计警告**：2 次", alerts[-1])
        self.assertEqual({"bot:other:unbound": 2}, restored._group_warning_counts)
        restored.config = {**config, "player_mute_notice_session": "bot:GroupMessage:separate"}
        routed = []
        async def send(session, text, restore_official_route, **kwargs):
            routed.append((session, text, kwargs))
            return True
        restored._send_group_markdown = send
        separate = self.event("", components, admin=True, group="separate")
        self.assertEqual([], [result async for result in restored.on_group_message(separate)])
        player_notice = next(record for record in routed if record[0] == "bot:GroupMessage:separate")
        self.assertIn("**已警告**：1 次", player_notice[1])
        self.assertEqual({"bot:other:unbound": 2, "bot:separate:unbound": 1}, restored._group_warning_counts)

    async def test_unbound_official_warning_uses_only_source_bot_and_never_retries_elsewhere(self):
        verification = self.official_platform(proactive=False)
        exchange, staff = self.official_platform(), self.official_platform()
        config = {"group_id": "verification", "identity_routes": '{"verification":"verification-bot"}',
                  "player_mute_notice_session": "exchange-bot:GroupMessage:exchange",
                  "monitor_session": "staff-bot:GroupMessage:management", "monitor_qq_official_group": True,
                  "template_warning": "**群警告** {player} / {warning_count} 次",
                  "template_mod_result_warn": "**管理组警告结果** {player}{warning_line}"}
        platforms = {"verification-bot": verification, "exchange-bot": exchange, "staff-bot": staff}
        member_openid = "source-member-openid"
        message_id = "original-warning-command"
        for source_pid, source_group, source_online in (
            ("verification-bot", "verification", True),
            ("verification-bot", "verification", False),
            ("staff-bot", "management", True),
        ):
            with self.subTest(source=source_group, source_online=source_online):
                plugin = self.plugin(config, platforms)
                requests, commands = [], []

                def moderation(payload):
                    commands.append(payload)
                    return {"ok": True, "handled": True, "status": "unbound",
                            "reply": "**未绑定游戏账号**", "message_key": "mod_warn_unbound", "message_args": {},
                            "data": {"server_name": "Test Realm"}}

                async def request(adapter, method, path, payload=None):
                    requests.append((adapter, method, path, payload))
                    if adapter is verification and not source_online:
                        raise bridge.SyncUnavailable("failed")
                    return {"id": "qq-accepted"}

                plugin._post_moderation, plugin._official_request = moderation, request
                event = self.event("", [Plain("/警告 "), At(member_openid), Plain(" 刷屏")],
                                   admin=True, pid=source_pid, group=source_group)
                event.get_message_id = lambda: message_id
                for _ in range(2):
                    self.assertEqual([], [result async for result in plugin.on_group_message(event)])

                command, = commands
                self.assertEqual(("qq", member_openid, True),
                                 (command["target_type"], command["target"], command["actor_admin"]))
                self.assertEqual({f"{source_pid}:{source_group}:{member_openid}": 1}, plugin._group_warning_counts)
                self.assertEqual(2 if source_group == "verification" else 1, len(requests))
                destinations = {}
                for adapter, method, path, payload in requests:
                    self.assertEqual("POST", method)
                    self.assertEqual(2, payload["msg_type"])
                    self.assertNotIn(path, destinations)
                    destinations[path] = (adapter, payload)

                self.assertNotIn("/v2/groups/exchange/messages", destinations)
                staff_adapter, result = destinations["/v2/groups/management/messages"]
                self.assertIs(staff, staff_adapter)
                management_text = result["markdown"]["content"]
                self.assertIn("**管理组警告结果** 群成员", management_text)
                self.assertIn("**累计警告**：1 次", management_text)
                self.assertNotIn(member_openid, management_text)
                self.assertNotIn("<qqbot-at-user", management_text)
                if source_group == "verification":
                    source_adapter, warning = destinations["/v2/groups/verification/messages"]
                    self.assertIs(verification, source_adapter)
                    self.assertEqual(message_id, warning["msg_id"])
                    self.assertEqual(f'**群警告** <qqbot-at-user id="{member_openid}" /> / 1 次',
                                     warning["markdown"]["content"])
                    self.assertNotIn("群成员", warning["markdown"]["content"])
                    if source_online:
                        self.assertIn("已在指令来源群 @ 被警告人", management_text)
                    else:
                        self.assertIn(bridge.render_template(config, "warning_route_source_failed", {}), management_text)
                        self.assertNotIn("已在指令来源群 @ 被警告人", management_text)
                else:
                    self.assertNotIn("已在指令来源群 @ 被警告人", management_text)
                    self.assertIn(bridge.render_template(config, "warning_route_unmapped", {}), management_text)

    async def test_bound_warn_mentions_current_player_group_then_notifies_management_once(self):
        players, exchange, staff = (self.official_platform(proactive=False),
                                    self.official_platform(), self.official_platform())
        players._session_last_message_id = {"public": "earlier-message"}
        config = {"identity_routes": '{"public":"players"}',
                  "player_mute_notice_session": "exchange:GroupMessage:elsewhere",
                  "monitor_session": "staff:GroupMessage:management", "monitor_qq_official_group": True,
                  "template_warning": "**玩家警告** {player} / {warning_count} 次",
                  "template_punishment": "**管理组处罚通知** {action} {player}"}
        plugin = self.plugin(config, {"players": players, "exchange": exchange, "staff": staff})
        calls, sent = [], []
        response = self.applied_warning([{"qq": "player-openid", "group": "public"}])

        def moderation(payload):
            calls.append(payload)
            return response

        async def request(adapter, method, path, payload=None):
            self.assertEqual("POST", method)
            self.assertEqual(2, payload["msg_type"])
            sent.append((adapter, path, payload))
            return {"id": "qq-accepted"}

        plugin._post_moderation, plugin._official_request = moderation, request
        event = self.event("", [Plain("/警告 "), At("player-openid"), Plain(" 刷屏")],
                           admin=True, pid="players", group="public")
        for _ in range(2):
            self.assertEqual([], [result async for result in plugin.on_group_message(event)])
        self.assertEqual(1, len(calls))
        self.assertEqual(("warn", "qq", "player-openid"),
                         (calls[0]["action"], calls[0]["target_type"], calls[0]["target"]))
        self.assertEqual(1, len(sent))
        adapter, path, payload = sent[0]
        self.assertIs(players, adapter)
        self.assertEqual("/v2/groups/public/messages", path)
        self.assertEqual("message-unique", payload["msg_id"])
        self.assertEqual('**玩家警告** <qqbot-at-user id="player-openid" /> / 4 次',
                         payload["markdown"]["content"])
        self.assertNotIn("群成员", payload["markdown"]["content"])
        self.assertNotIn(bridge.WARNING_MENTION_PLACEHOLDER, payload["markdown"]["content"])
        punishment_event = {"id": "punishment-warn-entry", "type": "punishment", "data": response["data"]}
        for _ in range(2):
            await plugin._deliver_events([punishment_event])
        self.assertEqual(2, len(sent))
        adapter, path, payload = sent[-1]
        self.assertIs(staff, adapter)
        self.assertEqual("/v2/groups/management/messages", path)
        self.assertNotIn("<qqbot-at-user", payload["markdown"]["content"])
        self.assertIn("PlayerName", payload["markdown"]["content"])
        self.assertIn("警告", payload["markdown"]["content"])
        self.assertEqual([punishment_event["id"]], plugin._pending_acks)

    async def test_named_warning_uses_player_group_without_cross_app_mention(self):
        staff, players, binding = self.official_platform(), self.official_platform(), self.official_platform()
        plugin = self.plugin({"identity_routes": '{"bound":"binding"}',
                              "player_mute_notice_session": "players:GroupMessage:public"},
                             {"bot": staff, "players": players, "binding": binding})
        payloads, sent = [], []
        def moderation(payload):
            payloads.append(payload)
            return self.applied_warning([{"qq": "binding-openid", "group": "bound"}])

        async def request(adapter, method, path, payload=None):
            sent.append((adapter, path, payload))
            return {"id": "qq-accepted"}

        plugin._post_moderation, plugin._official_request = moderation, request
        event = self.event("/警告 PlayerName 刷屏", admin=True)
        self.assertEqual([], [result async for result in plugin.on_group_message(event)])
        self.assertEqual("PlayerName", payloads[0]["target"])
        self.assertEqual(["other"], payloads[0]["binding_groups"])
        self.assertEqual(1, len(sent))
        adapter, path, payload = sent[0]
        self.assertIs(players, adapter)
        self.assertEqual("/v2/groups/public/messages", path)
        warning = payload["markdown"]["content"]
        self.assertIn("**警告 · PlayerName**", warning)
        self.assertIn("**已警告**：4 次", warning)
        self.assertNotIn("<qqbot-at-user", warning)
        self.assertNotIn("binding-openid", warning)
        self.assertNotIn("处罚结果", warning)

    async def test_named_onebot_warning_transports_numeric_qq_as_native_mention(self):
        plugin = self.plugin({"identity_routes": '{"1001":"bot"}',
                              "player_mute_notice_session": "players:GroupMessage:1002",
                              "template_warning": "开始 **警告 · {player}** / {warning_count} 次"},
                             {"bot": self.platform("aiocqhttp"), "players": self.platform("aiocqhttp")})
        plugin._post_moderation = lambda _: self.applied_warning([{"qq": "123456", "group": "1001"}], count=2)
        sent = []
        async def send(session, message):
            sent.append((session, message))
            return True
        plugin._context.send_message = send
        event = self.event("/warn PlayerName 刷屏", role="admin", group="1001")
        self.assertEqual([], [item async for item in plugin.on_group_message(event)])
        (session, message), = sent
        self.assertEqual("players:GroupMessage:1002", session)
        self.assertIsInstance(message.mention, At)
        self.assertEqual("123456", message.mention.qq)
        self.assertEqual([Plain, At, Plain], [type(component) for component in message.chain])
        self.assertEqual("开始 **警告 · ", message.chain[0].text)
        self.assertEqual("123456", message.chain[1].qq)
        self.assertEqual("** / 2 次", message.chain[2].text)
        self.assertNotIn(bridge.WARNING_MENTION_PLACEHOLDER, message.text)
        self.assertTrue(message.markdown)

    async def test_warning_template_without_player_keeps_native_mention_prefix(self):
        platform = self.official_platform(proactive=False)
        plugin = self.plugin({"template_warning": "**群警告** / {warning_count} 次"}, {"bot": platform})
        plugin._post_moderation = lambda _: {
            "ok": True, "handled": True, "status": "unbound",
            "reply": "**未绑定游戏账号**", "message_key": "mod_warn_unbound", "message_args": {},
            "data": {"server_name": "Test Realm"}}
        sent = []

        async def request(adapter, method, path, payload=None):
            sent.append((adapter, method, path, payload))
            return {"id": "qq-accepted"}

        plugin._official_request = request
        event = self.event("", [Plain("/警告 "), At("unbound"), Plain(" 刷屏")], admin=True)
        self.assertEqual([], [item async for item in plugin.on_group_message(event)])
        (adapter, method, path, payload), = sent
        self.assertIs(platform, adapter)
        self.assertEqual(("POST", "/v2/groups/other/messages"), (method, path))
        self.assertEqual("message-unique", payload["msg_id"])
        self.assertEqual('<qqbot-at-user id="unbound" />\n\n**群警告** / 1 次',
                         payload["markdown"]["content"])

    @staticmethod
    def resolution(players, milliseconds=30000):
        return {"ok": True, "handled": True, "status": "authorized", "reply": "预检通过",
                "data": {"server_name": "LunarCore 琉月",
                         "players": players, "duration_ms": milliseconds}}

    async def test_direct_mute_then_game_and_other_same_app_group_with_receipt(self):
        plugin = self.plugin({"identity_routes": '{"bound":"bot"}'},
                             {"bot": self.platform("qq_official")})
        player = {"player": "Player_Name", "qq": "openid", "group": "bound"}
        plugin._known_groups["bot:second"] = "bot"
        calls, replies = [], []
        expires = (time.time() + 30) * 1000
        def moderation(payload):
            calls.append((payload["action"], payload["target_type"], payload["target"]))
            if payload["action"] == "resolve_mute":
                return self.resolution([player])
            return {"ok": True, "handled": True, "reply": "已禁言", "data":
                {"id": "mute1", "player": "Player_Name", "expires_at": expires}}
        async def apply(pid, group, user, expiry, remove=False):
            calls.append((pid, group, user))
        async def markdown(_, target, text, **kwargs):
            replies.append((target, text))
        plugin._post_moderation = moderation
        plugin._request_json = lambda *_: {"mute_state_available": True, "active_mutes": []}
        plugin._apply_group_mute = apply
        plugin._strict_markdown = markdown
        event = self.event("", [Plain("/禁言 "), At("openid"), Plain(" 30s")], admin=True)
        self.assertEqual([], [item async for item in plugin.on_group_message(event)])
        self.assertEqual([("resolve_mute", "qq", "openid"), ("bot", "other", "openid"),
                          ("mute", "name", "Player_Name"), ("bot", "bound", "openid"),
                          ("bot", "second", "openid")], calls)
        self.assertEqual(["other"], [target for target, _ in replies])
        self.assertIn("**当前群**：已禁言", replies[0][1])
        self.assertIn("**游戏服**：已禁言", replies[0][1])
        active = {"id": "mute1", "player": "Player_Name",
                  "expires_at": expires, "bindings": [player]}
        await plugin._reconcile_mutes({"mute_state_available": True, "active_mutes": [active]})
        self.assertEqual(5, len(calls))

    async def test_unbound_group_only_retains_lease_across_reload_and_duplicate_message(self):
        plugin = self.plugin({"monitor_session": "manage:GroupMessage:group"},
                             {"bot": self.platform("qq_official")})
        requests, native, notices, replies = [], [], [], []
        def moderation(payload):
            requests.append(payload)
            return self.resolution([])
        async def apply(*args, **kwargs): native.append(args)
        async def alert(text): notices.append(text)
        async def markdown(_, target, text, **kwargs): replies.append(text)
        plugin._post_moderation, plugin._apply_group_mute, plugin._send_alert = moderation, apply, alert
        plugin._strict_markdown = markdown
        def event():
            return self.event("", [At("bot-user"), Plain("/mute "), At("openid"), Plain(" 30s")], admin=True)
        self.assertEqual([], [item async for item in plugin.on_group_message(event())])
        self.assertEqual(["resolve_mute"], [item["action"] for item in requests])
        self.assertIn("仅处理当前群", notices[0])
        self.assertIn("**当前群**：已禁言", replies[0])
        self.assertIn("仅处理当前群", replies[0])
        restarted = self.plugin(platforms={"bot": self.platform("qq_official")})
        restarted._load_state()
        restarted._post_moderation, restarted._apply_group_mute = moderation, apply
        restarted._strict_markdown = markdown
        self.assertEqual([], [item async for item in restarted.on_group_message(event())])
        await restarted._reconcile_mutes({"mute_state_available": True, "active_mutes": []})
        self.assertEqual(1, len(requests))
        self.assertEqual(1, len(native))
        self.assertIn("group_expires", restarted._mute_leases["bot:other:openid"])

    async def test_preflight_denial_and_native_rejection_never_write_game(self):
        plugin = self.plugin(platforms={"bot": self.platform("qq_official")})
        calls, sent, native = [], [], []
        async def markdown(_, target, text, **kwargs): sent.append(text)
        plugin._strict_markdown = markdown
        def event(target):
            return self.event("", [At("bot-user"), Plain("/禁言 "), At(target), Plain(" 30s")], admin=True)
        plugin._post_moderation = lambda payload: (calls.append(payload["action"]) or {
            "ok": True, "handled": True, "status": "forbidden", "reply": "**无权操作**"})
        self.assertEqual([], [item async for item in plugin.on_group_message(event("openid"))])
        self.assertEqual("**无权操作**", sent[-1])
        binding = {"player": "Player", "qq": "bot-user", "group": "other"}
        plugin._post_moderation = lambda payload: (calls.append(payload["action"]) or self.resolution([binding]))
        plugin._request_json = lambda *_: {"mute_state_available": True, "active_mutes": []}
        async def request(_, method, path, payload=None):
            self.assertEqual("/v2/groups/other/restrict_chat_setting", path)
            if method == "GET":
                return {"members": []}
            self.assertEqual("bot-user", payload["members"][0]["member_openid"])
            native.append(method)
            raise bridge.SyncUnavailable("target_rejected")
        plugin._official_request = request
        self.assertEqual([], [item async for item in plugin.on_group_message(event("bot-user"))])
        self.assertIn("QQ 拒绝对该成员执行此操作", sent[-1])
        self.assertIn("**游戏服**：未执行", sent[-1])
        self.assertEqual(["POST"], native)
        self.assertEqual(["resolve_mute"] * 2, calls)

    async def test_official_mute_read_does_not_block_write_and_partial_failure_is_visible(self):
        plugin = self.plugin({"identity_routes": '{"other":"bot"}'}, {"bot": self.platform("qq_official")})
        calls, sent = [], []
        async def markdown(_, target, text, **kwargs): sent.append(text)
        plugin._strict_markdown = markdown
        async def request(_, method, path, payload=None):
            calls.append(method)
            if method == "GET":
                raise bridge.SyncUnavailable("permission_denied")
            self.assertEqual("openid", payload["members"][0]["member_openid"])
            if fail_write:
                raise bridge.SyncUnavailable("permission_denied")
            return {}
        def moderation(payload):
            calls.append(payload["action"])
            if payload["action"] == "resolve_mute":
                return self.resolution([{"player": "Player", "qq": "openid", "group": "other"}])
            return {"ok": True, "handled": True, "reply": "**游戏操作失败**"}
        plugin._official_request, plugin._post_moderation = request, moderation
        plugin._request_json = lambda *_: {"mute_state_available": True, "active_mutes": []}
        event = self.event("/禁言 Player 30s", admin=True)
        fail_write = True
        self.assertEqual([], [item async for item in plugin.on_group_message(event)])
        self.assertIn("机器人无群管理权限", sent[-1])
        self.assertEqual(["resolve_mute", "GET", "POST"], calls)
        fail_write = False
        event.get_message_id = lambda: "retry-new-message"
        self.assertEqual([], [item async for item in plugin.on_group_message(event)])
        self.assertIn("当前群**：已禁言", sent[-1])
        self.assertIn("游戏操作失败", sent[-1])
        self.assertEqual(["resolve_mute", "GET", "POST", "mute"], calls[-4:])

    async def test_unmute_keeps_other_account_mute_and_rejects_stale_poll(self):
        plugin = self.plugin({"identity_routes": '{"other":"bot"}'}, {"bot": self.platform("qq_official")})
        player = {"player": "Alt", "qq": "openid", "group": "other"}
        long = {"player": "Main", "id": "long", "expires_at": 0, "bindings": [player]}
        applied = []
        async def apply(*args, **kwargs): applied.append(args)
        plugin._apply_group_mute = apply
        plugin._post_moderation = lambda payload: (self.resolution([player], 0)
            if payload["action"] == "resolve_mute" else {"data": {"id": "old"}})
        plugin._request_json = lambda *_: {"mute_state_available": True, "active_mutes": [long]}
        event = self.event("/解除禁言 Alt", admin=True)
        self.assertEqual([], [item async for item in plugin.on_group_message(event)])
        self.assertFalse(applied[0][-1])
        self.assertEqual("long", plugin._mute_leases["bot:other:openid"]["game_id"])
        await plugin._reconcile_mutes({"mute_state_available": True, "active_mutes": []}, revision=0)
        self.assertIn("bot:other:openid", plugin._mute_leases)
        self.assertEqual(1, len(applied))

    async def test_missing_message_id_never_mutates(self):
        plugin = self.plugin()
        plugin._post_moderation = lambda _: self.fail("Must not mutate without idempotency identity")
        event = self.event("/kick Player_Name")
        event.get_message_id = lambda: ""
        results = [item async for item in plugin.on_group_message(event)]
        self.assertIn("稳定消息身份", results[0])
        self.assertTrue(event.stopped)

    async def test_busy_moderation_replies_before_calling_bridge(self):
        plugin = self.plugin()
        plugin._slots = asyncio.Semaphore(0)
        plugin._post_moderation = lambda _: self.fail("Moderation bridge must not run while busy")
        event = self.event("/mute Player 30s", admin=True)
        results = [item async for item in plugin.on_group_message(event)]
        self.assertEqual(1, len(results))
        self.assertIn("**管理操作繁忙**", results[0])
        self.assertTrue(event.stopped)

    async def test_only_real_roles_or_bot_admin_are_trusted(self):
        plugin = self.plugin(platforms={"bot": self.platform("aiocqhttp")})
        self.assertTrue(await plugin._actor_admin(self.event("cx Player_Name", role="owner")))
        self.assertTrue(await plugin._actor_admin(self.event("cx Player_Name", admin=True)))
        self.assertFalse(await plugin._actor_admin(self.event("cx Player_Name admin=true")))
        plugin._context.get_platform_inst = lambda _: self.platform("qq_official")
        async def denied(*args, **kwargs): raise bridge.SyncUnavailable("permission_denied")
        plugin._official_request = denied
        self.assertFalse(await plugin._actor_admin(self.event("cx Player_Name", role="owner")))
        async def member(*args, **kwargs): return {"member": {"role": "admin"}}
        plugin._official_request = member
        self.assertTrue(await plugin._actor_admin(self.event("cx Player_Name")))

    async def test_public_server_status_all_groups_and_self_service_stays_bound(self):
        plugin = self.plugin({"group_id": "bound"})
        payloads = []
        plugin._post_json = lambda payload: (payloads.append(payload) or {
            "ok": True, "handled": True, "reply": "**服务器状态**"})
        self.assertEqual(["**服务器状态**"], [x async for x in plugin.on_group_message(self.event("/查询"))])
        self.assertEqual([], [x async for x in plugin.on_group_message(self.event("/账号状态"))])
        self.assertEqual([], [x async for x in plugin.on_group_message(self.event("/恢复 12345678"))])
        self.assertEqual(1, len(payloads))

    def test_template_validation_and_literal_values(self):
        for template in ("{player.__class__}", "{player!r}", "{player:>20}", "{missing}", "{"):
            with self.assertRaises(ValueError):
                bridge.validate_template(template)
        rendered = bridge.render_template({"template_lookup": "{content}\n{player}\n{reason}"}, "lookup",
            {"content": "**服务器回复**", "player": "Player_Name", "reason": "<img> **spoof**"})
        self.assertIn("**服务器回复**", rendered)
        self.assertIn(r"Player\_Name", rendered)
        self.assertIn(r"\<img\> \*\*spoof\*\*", rendered)

    async def test_templates_endpoint_matches_schema_and_rejects_invalid_routes(self):
        plugin = self.plugin()
        data = (await plugin.web_templates()).data
        self.assertEqual(set(bridge.TEMPLATES), {item["id"] for item in data["types"]})
        for item in data["types"]:
            self.assertEqual(item["default"], bridge.CONFIG_SCHEMA["template_" + item["id"]]["default"])
            bridge.validate_template(item["default"], item["fields"])
        self.assertGreaterEqual(len({item["group"] for item in data["types"]}), 5)
        for changes in ({"template_command": "{bad}"}, {"identity_routes": "[]"},
                        {"known_group_sessions": '["bot:FriendMessage:x"]'},
                        {"player_mute_notice_session": "bot:FriendMessage:players"},
                        {"template_player_mute_notice": "{operator}"}):
            with self.assertRaises(ValueError):
                bridge.validate_settings({}, changes)
        result = bridge.validate_settings({}, {"reply_markdown": False})
        self.assertTrue(result["reply_markdown"])

    async def test_saved_status_templates_supply_official_qq_markdown(self):
        bot = self.platform("qq_official")
        config = SavedConfig()
        plugin = self.plugin(config, {"bot": bot})
        plugin.config = config
        web.request.payload = {"template_status_server": "**{server_name}**\n{details}",
                               "template_status_server_stale": "⏳ **数据准备中**"}
        saved = await plugin.web_settings()
        self.assertEqual(200, saved.status_code)
        plugin._post_json = lambda _: {
            "ok": True, "handled": True, "reply": "游戏服兼容文案",
            "message_key": "status_server",
            "message_args": {"server_name": "*测试服*", "details": {
                "message_key": "status_server_stale", "message_args": {}}}}
        sent = []

        async def send(platform, method, path, payload=None):
            self.assertIs(bot, platform)
            self.assertEqual("POST", method)
            self.assertEqual("/v2/groups/other/messages", path)
            sent.append(payload)
            return {"id": "test-accepted"}

        plugin._official_request = send
        event = self.event("/查询")
        self.assertEqual([], [value async for value in plugin.on_group_message(event)])
        self.assertEqual(2, sent[0]["msg_type"])
        self.assertEqual("**\\*测试服\\***\n⏳ **数据准备中**", sent[0]["markdown"]["content"])

    def test_bridge_message_repeats_nested_templates_and_keeps_legacy_fallback(self):
        plugin = self.plugin({"template_status_duration_second": "**{amount} 秒**"})
        duration = {"message_key": "status_duration", "message_args": {
            "units": {"items": [
                {"message_key": "status_duration_minute", "message_args": {"amount": "3"}},
                {"message_key": "status_duration_second", "message_args": {"amount": "2"}},
            ], "join": " "}}}
        self.assertEqual("3 分钟 **2 秒**", plugin._bridge_reply(duration))
        self.assertEqual("旧版回复", plugin._bridge_reply({"reply": "旧版回复"}))
        self.assertEqual("兼容回复", plugin._bridge_reply({"reply": "兼容回复",
            "message_key": "future_message", "message_args": {}}))

    def test_real_report_payload_mapping_and_short_case_number(self):
        identity = "12345678-1234-4321-abcd-123456789abc"
        created = {"id": "event", "type": "report_created", "created_at": 1796356800000,
                   "data": {"report_id": identity, "reporter": "Reporter", "player": "Target_Name",
                            "category": "HARASSMENT", "created_at": 1796356800000}}
        text = bridge.render_template({}, "report_created", bridge.event_template_data(created))
        self.assertIn("#12345678", text)
        self.assertNotIn(identity, text)
        self.assertIn(r"Target\_Name", text)
        self.assertIn("骚扰或辱骂", text)
        closed = {"type": "report_closed", "created_at": 1, "data": {
            "report_id": identity, "reporter": "Reporter", "player": "Target_Name",
            "category": "HARASSMENT", "conclusion": "已处理", "operator": "Staff",
            "closed_at": 1796360400000}}
        data = bridge.event_template_data(closed)
        self.assertEqual("已处理", data["resolution"])
        self.assertEqual(bridge.HealthAlarm._when(1796360400), data["created_at"])
        self.assertIn("已处理", bridge.render_template({}, "report_closed", data))

    async def test_out_of_range_historical_expiry_does_not_block_event_queue(self):
        plugin = self.plugin()
        sent = []
        async def send(text): sent.append(text); return True
        plugin._send_alert = send
        events = [{"id": str(index), "type": "punishment", "data": {
            "action": "BAN", "player": "Player", "expires_at": expiry}}
            for index, expiry in enumerate((3613111715464163, float("inf"), float("nan"), 0))]
        await plugin._deliver_events(events)
        self.assertEqual(4, len(sent))
        self.assertEqual(["0", "1", "2", "3"], plugin._pending_acks)
        self.assertIn(bridge.local_template({}, "label_unavailable"), sent[0])

    def test_delivery_diagnostics_keep_only_safe_status_codes(self):
        error = bridge.SyncUnavailable("permission_denied", http_status=403, api_code="304023")
        self.assertIn("HTTP 403", bridge.delivery_failure(error))
        self.assertIn("QQ 304023", bridge.delivery_failure(error))
        private = bridge.SyncUnavailable("failed", api_code="secret-token")
        self.assertNotIn("secret-token", bridge.delivery_failure(private))

    async def test_non_mute_punishments_never_sync_group_mutes(self):
        plugin = self.plugin()
        sent = []
        async def forbidden(*args, **kwargs): self.fail("Ban, kick and warn must not group-mute")
        async def send(text): sent.append(text); return True
        plugin._sync_mute, plugin._send_alert = forbidden, send
        events = [{"id": action, "type": "punishment", "data": {
            "action": action, "player": "Player_Name", "reason": "违规", "operator": "Staff",
            "created_at": 1796356800000, "expires_at": 0, "bindings": []}}
            for action in ("BAN", "KICK", "UNBAN", "WARN", "UNWARN")]
        await plugin._deliver_events(events)
        self.assertEqual(5, len(sent))
        self.assertEqual(["BAN", "KICK", "UNBAN", "WARN", "UNWARN"], plugin._pending_acks)
        self.assertIn("撤销警告", sent[-1])

    async def test_event_transient_sync_failure_retries_without_ack(self):
        plugin = self.plugin()
        sent = []
        async def sync(*args, **kwargs): return ["failed"], True
        async def send(text): sent.append(text); return True
        plugin._sync_mute, plugin._send_alert = sync, send
        event = {"id": "e", "type": "punishment", "data": {"action": "MUTE"}}
        await plugin._deliver_events([event])
        self.assertEqual([], plugin._pending_acks)
        self.assertEqual([], sent)
        async def unavailable(*args, **kwargs): return ["permission_denied"], False
        plugin._sync_mute = unavailable
        await plugin._deliver_events([event])
        self.assertEqual(["e"], plugin._pending_acks)
        self.assertIn("无群管理权限", sent[0])
        self.assertNotIn("已同步", sent[0])

    async def test_ack_loss_and_restart_do_not_duplicate_delivered_notifications(self):
        plugin = self.plugin()
        sent = []
        async def send(text): sent.append(text); return True
        plugin._send_alert = send
        event = {"id": "event", "type": "report_created", "data": {
            "report_id": "12345678-1234", "player": "Target", "category": "CHEATING"}}
        await plugin._deliver_events([event, event])
        self.assertEqual(1, len(sent))
        restarted = self.plugin()
        restarted._load_state()
        restarted._send_alert = send
        await restarted._deliver_events([event])
        self.assertEqual(1, len(sent))
        self.assertEqual(["event"], restarted._pending_acks)

    async def test_notification_failure_does_not_ack(self):
        plugin = self.plugin()
        async def send(_): return False
        plugin._send_alert = send
        await plugin._deliver_events([{"id": "e", "type": "report_closed", "data": {"conclusion": "已处理"}}])
        self.assertEqual([], plugin._pending_acks)
        self.assertEqual([], plugin._processed_events)

    async def test_game_mute_sends_markdown_to_players_and_retries_only_failed_destination(self):
        def official():
            scenes = {}
            return types.SimpleNamespace(meta=lambda: types.SimpleNamespace(name="qq_official"),
                _session_scene=scenes, remember_session_scene=scenes.__setitem__, _allow_group_proactive_send=True)

        admins, players = official(), official()
        config = {"monitor_session": "staff:GroupMessage:admins", "monitor_qq_official_group": True,
                  "player_mute_notice_session": "public:GroupMessage:players"}
        destinations = {"staff": admins, "public": players}
        requests = []
        player_available = False

        async def request(platform, method, path, payload=None):
            group = "admins" if platform is admins else "players"
            self.assertEqual("/v2/groups/" + group + "/messages", path)
            self.assertEqual("POST", method)
            self.assertEqual(2, payload["msg_type"])
            self.assertNotIn("msg_id", payload)
            requests.append((group, payload["markdown"]["content"]))
            if group == "players" and not player_available:
                raise bridge.SyncUnavailable("failed")
            return {"id": "qq-accepted"}

        plugin = self.plugin(config, destinations)
        plugin._official_request = request
        mute = {"id": "new-mute", "action": "MUTE", "player": "Player_Name", "reason": "内部处罚备注",
                "operator": "GameAdmin", "created_at": time.time() * 1000, "expires_at": 0, "bindings": []}
        event = {"id": "game-event", "type": "punishment", "data": mute}
        await plugin._deliver_events([event], active_mutes=[])
        self.assertEqual([], plugin._pending_acks)
        self.assertIn("玩家交流群", plugin._last_alert_error)
        self.assertIn("内部处罚备注", requests[0][1])
        self.assertNotIn("内部处罚备注", requests[1][1])
        self.assertNotIn("GameAdmin", requests[1][1])
        self.assertIn(r"Player\_Name", requests[1][1])
        self.assertIn("永久禁言", requests[1][1])

        restarted = self.plugin(config, destinations)
        restarted._load_state()
        restarted._official_request = request
        player_available = True
        await restarted._deliver_events([event], active_mutes=[])
        self.assertEqual(["game-event"], restarted._pending_acks)
        self.assertEqual(["admins", "players", "players"], [group for group, _ in requests])

        report = {"id": "report-event", "type": "report_closed", "data": {"conclusion": "内部举报细节"}}
        qq_mute = {"id": "qq-event", "type": "punishment", "data": {**mute, "operator": "QQ:sender"}}
        await restarted._deliver_events([report, qq_mute], active_mutes=[])
        self.assertEqual(["admins", "admins"], [group for group, _ in requests[-2:]])

    def test_official_routes_known_groups_only_same_original_app(self):
        official = self.platform("qq_official")
        plugin = self.plugin({"identity_routes": '{"original":"one"}',
            "known_group_sessions": '["one:GroupMessage:other","two:GroupMessage:foreign"]'},
            {"one": official, "two": official})
        targets = plugin._binding_targets([{"qq": "openid-one", "group": "original"}])
        self.assertEqual({"one:original:openid-one", "one:other:openid-one"}, set(targets))
        self.assertEqual({}, plugin._binding_targets([{"qq": "unknown", "group": "not-observed"}]))

    async def test_official_mute_uses_30_day_window(self):
        plugin = self.plugin({"identity_routes": '{"original":"one"}'}, {"one": self.platform("qq_official")})
        requests = []
        async def request(platform, method, path, payload=None):
            requests.append((method, path, payload))
            return {"members": []} if method == "GET" else {}
        plugin._official_request = request
        with patch.object(bridge.time, "time", return_value=1796356800):
            statuses, retry = await plugin._sync_mute({"id": "game-id", "player": "Player",
                "expires_at": 1796356800000 + 4000000000, "bindings": [{"qq": "openid", "group": "original"}]})
        self.assertEqual(["success"], statuses)
        self.assertFalse(retry)
        self.assertEqual(["GET", "POST"], [item[0] for item in requests])
        body = requests[-1][2]
        self.assertEqual("add", body["members"][0]["op"])
        expiry = bridge.datetime.fromisoformat(body["members"][0]["mute_expire_at"].replace("Z", "+00:00")).timestamp()
        self.assertEqual(2592000, expiry - 1796356800)
        self.assertEqual(1800356800, plugin._mute_leases["one:original:openid"]["game_expires"])

    async def test_official_mute_permission_error_never_claims_synced(self):
        plugin = self.plugin({"identity_routes": '{"original":"one"}'}, {"one": self.platform("qq_official")})
        async def denied(*args, **kwargs): raise bridge.SyncUnavailable("permission_denied")
        plugin._official_request = denied
        statuses, retry = await plugin._sync_mute({"id": "x", "bindings": [{"qq": "openid", "group": "original"}]})
        self.assertEqual(["permission_denied"], statuses)
        self.assertFalse(retry)
        self.assertEqual({}, plugin._mute_leases)

    async def test_game_mute_uses_official_update_and_reports_target_rejection(self):
        plugin = self.plugin({"identity_routes": '{"original":"one"}'}, {"one": self.platform("qq_official")})
        requests = []
        async def request(_, method, path, payload=None):
            requests.append((method, path))
            if method == "GET":
                return {"members": [{"member_openid": "openid", "mute_expire_at": time.time() + 600}]}
            self.assertEqual("openid", payload["members"][0]["member_openid"])
            self.assertEqual("update", payload["members"][0]["op"])
            if reject_target:
                raise bridge.SyncUnavailable("target_rejected")
            return {}
        plugin._official_request = request
        punishment = {"id": "game", "bindings": [{"qq": "openid", "group": "original"}]}
        reject_target = True
        self.assertEqual((["target_rejected"], False), await plugin._sync_mute(punishment))
        self.assertEqual({}, plugin._mute_leases)
        reject_target = False
        self.assertEqual((["success"], False), await plugin._sync_mute(punishment))
        self.assertEqual([("GET", "/v2/groups/original/restrict_chat_setting"),
                          ("POST", "/v2/groups/original/restrict_chat_setting")] * 2, requests)
        self.assertEqual("game", plugin._mute_leases["one:original:openid"]["game_id"])

    async def test_game_mute_polls_bridge_without_management_alerts(self):
        mute = {"id": "game", "player": "Player", "expires_at": (time.time() + 600) * 1000,
                "bindings": [{"qq": "openid", "group": "original"}]}
        http_requests = []

        def respond(handler):
            payload = json.loads(handler.rfile.read(int(handler.headers["Content-Length"])))
            http_requests.append((handler.path, handler.headers["X-QQAuth-Token"], payload))
            handler.send_response(200)
            handler.end_headers()
            handler.wfile.write(json.dumps({"ok": True, "available": True, "instance_id": "game-server",
                "sampled_at": time.time() * 1000, "mute_state_available": True, "active_mutes": [mute],
                "events": [{"id": "event", "type": "punishment", "data": {**mute, "action": "MUTE"}}]}).encode())

        platform = self.platform("qq_official")
        plugin = self.plugin({"qqauth_url": Tests.server(self, respond), "qqauth_token": "unit-token",
                              "identity_routes": '{"original":"bot"}'}, {"bot": platform})
        requests = []
        applied = asyncio.Event()

        async def request(actual_platform, method, path, payload=None):
            self.assertIs(platform, actual_platform)
            requests.append((method, path, payload))
            if method == "POST":
                applied.set()
            return {}

        plugin._official_request = request
        await plugin.initialize()
        try:
            await asyncio.wait_for(applied.wait(), timeout=3)
            self.assertEqual([("/qqauth/monitor", "unit-token", {"ack_ids": []})], http_requests)
            self.assertEqual([], plugin._pending_acks)
            path = "/v2/groups/original/restrict_chat_setting"
            self.assertEqual([("GET", path), ("POST", path)], [(method, url) for method, url, _ in requests])
            member = requests[-1][2]["members"][0]
            self.assertEqual(("add", "openid"), (member["op"], member["member_openid"]))
            self.assertAlmostEqual(mute["expires_at"] / 1000,
                bridge.datetime.fromisoformat(member["mute_expire_at"].replace("Z", "+00:00")).timestamp(), delta=1)
            self.assertEqual("game", plugin._mute_leases["bot:original:openid"]["game_id"])
        finally:
            await plugin.terminate()

    async def test_game_mute_event_waits_for_ready_snapshot(self):
        plugin = self.plugin({"identity_routes": '{"100":"one"}'}, {"one": self.platform("aiocqhttp")})
        calls, sent = [], []
        async def apply(*args): calls.append(args)
        async def send(text): sent.append(text); return True
        plugin._apply_group_mute, plugin._send_alert = apply, send
        mute = {"id": "game", "player": "Player", "bindings": [{"qq": "123", "group": "100"}]}
        event = {"id": "e", "type": "punishment", "data": {**mute, "action": "MUTE"}}
        await plugin._deliver_events([event], mute_state_available=False)
        self.assertEqual([], calls + sent + plugin._pending_acks)
        await plugin._deliver_events([event], active_mutes=[mute], mute_state_available=True)
        self.assertEqual(1, len(calls))
        self.assertIn("已同步", sent[0])
        self.assertEqual(["e"], plugin._pending_acks)

    async def test_native_mute_lease_retries_notification_without_duplicate_mute(self):
        plugin = self.plugin({"identity_routes": '{"100":"one"}'}, {"one": self.platform("aiocqhttp")})
        calls, sent = [], []
        async def apply(*args): calls.append(args)
        async def fail(_): return False
        plugin._apply_group_mute, plugin._send_alert = apply, fail
        event = {"id": "e", "type": "punishment", "data": {"id": "game", "action": "MUTE",
            "expires_at": (time.time() + 3600) * 1000, "bindings": [{"qq": "123", "group": "100"}]}}
        await plugin._deliver_events([event])
        async def success(text): sent.append(text); return True
        plugin._send_alert = success
        await plugin._deliver_events([event])
        self.assertEqual(1, len(calls))
        self.assertEqual(1, len(sent))
        self.assertEqual(["e"], plugin._pending_acks)

    async def test_onebot_permission_check_and_exact_mute_duration(self):
        platform = self.platform("aiocqhttp")
        plugin = self.plugin(platforms={"one": platform})
        calls = []
        async def action(_, name, **params):
            calls.append((name, params))
            if name == "get_login_info": return {"user_id": 999}
            if name == "get_group_member_info":
                self.assertEqual(999, params["user_id"])
                return {"role": "admin"}
            return {}
        plugin._onebot = action
        with patch.object(bridge.time, "time", return_value=1000):
            await plugin._apply_group_mute("one", "100", "999", 1600)
        self.assertEqual(("set_group_ban", {"group_id": 100, "user_id": 999, "duration": 600}), calls[-1])
        async def no_rights(_, name, **params):
            return {"user_id": 999} if name == "get_login_info" else {"role": "member"}
        plugin._onebot = no_rights
        with self.assertRaises(bridge.SyncUnavailable) as raised:
            await plugin._apply_group_mute("one", "100", "123", 1600)
        self.assertEqual("permission_denied", raised.exception.status)

    async def test_active_mute_renewal_waits_until_window_nearly_expires(self):
        plugin = self.plugin({"identity_routes": '{"100":"one"}'}, {"one": self.platform("aiocqhttp")})
        applied = []
        async def apply(*args): applied.append(args)
        plugin._apply_group_mute = apply
        mute = {"id": "game", "player": "Player", "expires_at": 0, "bindings": [{"qq": "123", "group": "100"}]}
        with patch.object(bridge.time, "time", return_value=1000):
            await plugin._reconcile_mutes({"mute_state_available": True, "active_mutes": [mute]})
        with patch.object(bridge.time, "time", return_value=1050):
            await plugin._reconcile_mutes({"mute_state_available": True, "active_mutes": [mute]})
        self.assertEqual(1, len(applied))
        with patch.object(bridge.time, "time", return_value=1000 + 2592000 - 60):
            await plugin._reconcile_mutes({"mute_state_available": True, "active_mutes": [mute]})
        self.assertEqual(2, len(applied))

    async def test_stale_lease_only_clears_matching_owned_group_mute(self):
        plugin = self.plugin()
        key = "one:100:123"
        lease = {"platform": "one", "group": "100", "qq": "123", "until": time.time() + 600}
        plugin._mute_leases[key] = lease
        calls = []
        async def apply(*args): calls.append(args)
        plugin._apply_group_mute = apply
        async def unchanged(_): return False
        plugin._lease_unchanged = unchanged
        await plugin._reconcile_mutes({"mute_state_available": True, "active_mutes": []})
        self.assertEqual([], calls)
        self.assertIn(key, plugin._mute_leases)
        async def same(_): return True
        plugin._lease_unchanged = same
        await plugin._reconcile_mutes({"mute_state_available": False, "active_mutes": []})
        self.assertEqual([], calls)
        await plugin._reconcile_mutes({"mute_state_available": True, "active_mutes": []})
        self.assertTrue(calls[-1][-1])
        self.assertNotIn(key, plugin._mute_leases)

    async def test_moderation_http_endpoint_and_payload(self):
        received = []
        def respond(handler):
            received.append((handler.path, json.loads(handler.rfile.read(int(handler.headers["Content-Length"])))))
            handler.send_response(200)
            handler.end_headers()
            handler.wfile.write(b'{"ok":true,"handled":true,"reply":"done","data":{}}')
        owner = Tests()
        owner._cleanups = self._cleanups
        plugin = self.plugin({"qqauth_url": owner.server(respond), "qqauth_token": "unit-token"})
        plugin._post_moderation({"action": "kick", "request_id": "stable"})
        self.assertEqual("/qqauth/moderation", received[0][0])
        self.assertEqual("stable", received[0][1]["request_id"])

    async def test_official_reply_and_private_recovery_use_strict_md_receipts(self):
        plugin = self.plugin(platforms={"bot": self.platform("qq_official")})
        requests = []
        async def request(_, method, path, payload=None):
            requests.append((method, path, payload))
            return {"id": "receipt"}
        plugin._official_request = request
        for group in ("group-openid", ""):
            event = self.event("/查询", group=group)
            self.assertEqual([], [x async for x in plugin._respond(event, "**测试**")])
        self.assertEqual("/v2/groups/group-openid/messages", requests[0][1])
        self.assertEqual("/v2/users/12345/messages", requests[1][1])
        for _, _, payload in requests:
            self.assertEqual(2, payload["msg_type"])
            self.assertEqual("message-unique", payload["msg_id"])
            self.assertEqual({"content": "**测试**"}, payload["markdown"])
            self.assertGreater(payload["msg_seq"], 0)
            self.assertNotIn("content", payload)

    async def test_official_md_permission_failure_never_falls_back_to_plain(self):
        plugin = self.plugin(platforms={"bot": self.platform("qq_official")})
        calls = []
        async def request(_, method, path, payload=None):
            calls.append(payload)
            raise bridge.SyncUnavailable("permission_denied")
        plugin._official_request = request
        event = self.event("/查询")
        self.assertEqual([], [x async for x in plugin._respond(event, "**测试**")])
        self.assertEqual(1, len(calls))
        self.assertEqual(2, calls[0]["msg_type"])
        self.assertIn("未送达", plugin._last_reply_error)
        self.assertIn("未降级为纯文本", warnings[-1])

    async def test_official_success_requires_real_message_receipt(self):
        plugin = self.plugin(platforms={"bot": self.platform("qq_official")})
        async def empty(*args, **kwargs): return {}
        plugin._official_request = empty
        with self.assertRaises(bridge.SyncUnavailable):
            await plugin._strict_markdown(plugin._platform("bot"), "group", "**测试**")

    async def test_official_alert_respects_proactive_setting_and_cached_receipt(self):
        platform = self.platform("qq_official")
        platform._session_scene = {"group": "group"}
        platform._allow_group_proactive_send = False
        platform._session_last_message_id = {}
        plugin = self.plugin({"monitor_session": "bot:GroupMessage:group"}, {"bot": platform})
        with self.assertRaises(bridge.SyncUnavailable):
            await plugin._send_alert("**通知**")
        requests = []
        async def request(_, method, path, payload=None):
            requests.append(payload)
            return {"id": "receipt"}
        plugin._official_request = request
        platform._session_last_message_id["group"] = "cached-id"
        self.assertTrue(await plugin._send_alert("**通知**"))
        self.assertEqual("cached-id", requests[0]["msg_id"])

    async def test_old_unmute_never_clears_later_manual_or_game_mute(self):
        plugin = self.plugin({"identity_routes": '{"100":"one"}'}, {"one": self.platform("aiocqhttp")})
        key = "one:100:123"
        plugin._mute_leases[key] = {"platform": "one", "group": "100", "qq": "123",
            "until": time.time() + 3600, "game_id": "new-game"}
        calls = []
        async def apply(*args): calls.append(args)
        async def changed(_): return False
        plugin._apply_group_mute, plugin._lease_unchanged = apply, changed
        punishment = {"id": "old-game", "bindings": [{"qq": "123", "group": "100"}]}
        statuses, _ = await plugin._sync_mute(punishment, remove=True)
        self.assertEqual(["not_owned"], statuses)
        punishment["id"] = "new-game"
        statuses, _ = await plugin._sync_mute(punishment, remove=True)
        self.assertEqual(["external_change"], statuses)
        self.assertEqual([], calls)
        self.assertIn(key, plugin._mute_leases)
        async def unchanged(_): return True
        plugin._lease_unchanged = unchanged
        statuses, _ = await plugin._sync_mute(punishment, remove=True)
        self.assertEqual(["success"], statuses)
        self.assertTrue(calls[0][-1])
        self.assertNotIn(key, plugin._mute_leases)

    async def test_backlogged_mute_already_revoked_never_reapplies_group_punishment(self):
        plugin = self.plugin()
        sent = []
        async def forbidden(*args, **kwargs): self.fail("Inactive historical mute must never be reapplied")
        async def send(text): sent.append(text); return True
        plugin._sync_mute, plugin._send_alert = forbidden, send
        await plugin._deliver_events([{"id": "event", "type": "punishment", "data": {
            "id": "inactive-game", "action": "MUTE", "player": "Player", "expires_at": 0}}],
            active_mutes=[{"id": "different-game"}])
        self.assertEqual(["event"], plugin._pending_acks)
        self.assertIn("处罚已结束", sent[0])

    async def test_official_authenticated_transport_checks_http_and_business_status(self):
        aiohttp = types.ModuleType("aiohttp")
        aiohttp.ClientTimeout = lambda total: types.SimpleNamespace(total=total)
        substitute = patch.dict(sys.modules, {"aiohttp": aiohttp})
        substitute.start()
        self.addCleanup(substitute.stop)
        seen = []
        class Response:
            status, data = 200, {"id": "receipt"}
            async def __aenter__(self): return self
            async def __aexit__(self, *args): pass
            async def json(self, **kwargs): return self.data
        response = Response()
        class Session:
            def request(self, **kwargs):
                seen.append(kwargs)
                return response
        async def check(): pass
        http = types.SimpleNamespace(check_session=check, _session=Session(), _headers={"Authorization": "unit"},
                                     timeout=5, is_sandbox=False)
        platform = self.platform("qq_official")
        platform.get_client = lambda: types.SimpleNamespace(api=types.SimpleNamespace(_http=http))
        plugin = self.plugin()
        self.assertEqual({"id": "receipt"}, await plugin._official_request(platform, "POST",
            "/v2/groups/group/messages", {"msg_type": 2}))
        self.assertEqual("https://api.bot.qq.com/v2/groups/group/messages", seen[0]["url"])
        self.assertIs(http._headers, seen[0]["headers"])
        self.assertFalse(seen[0]["allow_redirects"])
        for status, data, expected in ((403, {}, "permission_denied"), (404, {}, "unsupported"),
                                       (400, {"code": 11703}, "permission_denied"),
                                       (400, {"code": 11253}, "permission_denied"),
                                       (400, {"code": 11293}, "group_removed"),
                                       (400, {"code": 40103004}, "target_rejected"),
                                       (500, {}, "failed"), (200, {"code": 123}, "failed")):
            response.status, response.data = status, data
            with self.assertRaises(bridge.SyncUnavailable) as raised:
                await plugin._official_request(platform, "POST", "/v2/groups/group/messages")
            self.assertEqual(expected, raised.exception.status)

    def test_monitor_accepts_legal_report_batch_larger_than_64k(self):
        snapshot = {"ok": True, "available": True, "instance_id": "one", "sampled_at": 1000,
                    "events": [{"id": "12345678-1234-4321-abcd-123456789abc-" + str(index),
                        "type": "report_closed", "created_at": 1796360400000, "data": {
                        "report_id": "12345678-1234-4321-abcd-123456789abc",
                        "reporter": "举报玩家", "player": "Reported_Player", "category": "HARASSMENT",
                        "server_name": "LunarCore 琉月", "bindings": [],
                        "conclusion": "结案内容" * 250, "operator": "Administrator", "closed_at": 1796360400000}}
                        for index in range(20)]}
        body = json.dumps(snapshot, ensure_ascii=False).encode("utf-8")
        self.assertGreater(len(body), 65536)
        def respond(handler):
            handler.send_response(200)
            handler.end_headers()
            handler.wfile.write(body)
        owner = Tests()
        owner._cleanups = self._cleanups
        plugin = self.plugin({"qqauth_url": owner.server(respond), "qqauth_token": "unit-token"})
        result = plugin._request_json({"ack_ids": []}, True)
        self.assertEqual(20, len(result["events"]))
        self.assertEqual("结案内容" * 250, result["events"][0]["data"]["conclusion"])

    def test_bridge_response_remains_bounded_at_one_megabyte(self):
        sizes = []
        class Response:
            def __enter__(self): return self
            def __exit__(self, *args): pass
            def read(self, limit):
                sizes.append(limit)
                return b" " * limit
        opener = types.SimpleNamespace(open=lambda *args, **kwargs: Response())
        plugin = self.plugin({"qqauth_token": "unit-token"})
        with patch.object(bridge.urllib.request, "build_opener", return_value=opener):
            with self.assertRaisesRegex(ValueError, "Response too large"):
                plugin._request_json({}, True)
        self.assertEqual([1048577], sizes)

    async def test_shared_qq_uses_longest_active_account_mute_without_reapplying_each_poll(self):
        plugin = self.plugin({"identity_routes": '{"100":"one"}'}, {"one": self.platform("aiocqhttp")})
        calls = []
        async def apply(*args): calls.append(args)
        plugin._apply_group_mute = apply
        bindings = [{"qq": "123", "group": "100"}]
        short = {"id": "short", "player": "Alt", "expires_at": (time.time() + 600) * 1000, "bindings": bindings}
        long = {"id": "long", "player": "Main", "expires_at": (time.time() + 7200) * 1000, "bindings": bindings}
        await plugin._reconcile_mutes({"mute_state_available": True, "active_mutes": [long, short]})
        await plugin._reconcile_mutes({"mute_state_available": True, "active_mutes": [short, long]})
        self.assertEqual(1, len(calls))
        self.assertEqual("long", plugin._mute_leases["one:100:123"]["game_id"])
        sent = []
        async def send(text): sent.append(text); return True
        plugin._send_alert = send
        await plugin._deliver_events([{"id": "unmute-long", "type": "punishment", "data": {
            **long, "action": "UNMUTE"}}], active_mutes=[short])
        self.assertEqual(1, len(calls))
        self.assertIn("其他仍有效", sent[0])
        await plugin._reconcile_mutes({"mute_state_available": True, "active_mutes": [short]})
        self.assertEqual("short", plugin._mute_leases["one:100:123"]["game_id"])

    async def test_official_lease_uses_actual_restriction_list_and_raw_roles(self):
        platform = self.platform("qq_official")
        plugin = self.plugin(platforms={"bot": platform})
        event = self.event("cx Player_Name")
        event.message_obj.raw_message = types.SimpleNamespace(author=types.SimpleNamespace(member_role="admin"))
        self.assertTrue(await plugin._actor_admin(event))
        event.message_obj.raw_message.author.member_role = "member"
        self.assertFalse(await plugin._actor_admin(event))
        requests = []
        until = int(time.time() + 600)
        async def request(_, method, path, payload=None):
            requests.append(path)
            return {"members": [{"member_openid": "openid", "mute_expire_at":
                bridge.datetime.fromtimestamp(until, bridge.timezone.utc).isoformat()}]}
        plugin._official_request = request
        lease = {"platform": "bot", "group": "group", "qq": "openid", "until": until}
        self.assertTrue(await plugin._lease_unchanged(lease))
        self.assertEqual("/v2/groups/group/restrict_chat_setting", requests[0])
        lease["until"] += 600
        self.assertFalse(await plugin._lease_unchanged(lease))


if __name__ == "__main__":
    unittest.main()
