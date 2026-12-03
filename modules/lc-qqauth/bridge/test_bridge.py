"""Local tests; AstrBot is stubbed and no network is used."""
import asyncio
import importlib.util
import json
import pathlib
import socket
import ssl
import sys
import threading
import time
import types
import unittest
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

api = types.ModuleType("astrbot.api")
api.AstrBotConfig = dict
warnings = []
api.logger = types.SimpleNamespace(info=lambda _: None, warning=warnings.append)
events = types.ModuleType("astrbot.api.event")
events.AstrMessageEvent = object
class MessageChain:
    def message(self, text):
        self.text = text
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
        self.assertTrue(await plugin._send_alert("server alert"))

    def test_web_routes_are_scoped_to_plugin(self):
        routes = []
        context = types.SimpleNamespace(register_web_api=lambda *args: routes.append(args))
        bridge.QQAuthBridge(context, {})
        self.assertEqual([
            ("/astrbot_plugin_qqauth/status", ["GET"]),
            ("/astrbot_plugin_qqauth/settings", ["POST"]),
            ("/astrbot_plugin_qqauth/test-alert", ["POST"]),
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
        config = SavedConfig({"qqauth_token": "unit-token", "group_id": "original"})
        plugin = bridge.QQAuthBridge(None, config)
        async def wait_for_cancel():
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

    async def test_markdown_reply_toggle_and_old_result_compatibility(self):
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
            self.assertEqual(enabled, results[0].enabled)
            self.assertTrue(event.stopped)
        legacy = Event(text="/账号状态")
        self.assertEqual(["**账号状态**"], [item async for item in plugin.on_group_message(legacy)])

    async def test_alert_honors_disabled_markdown(self):
        messages = []
        async def send(_, message):
            messages.append(message)
            return True
        context = types.SimpleNamespace(send_message=send)
        plugin = bridge.QQAuthBridge(context, {"monitor_session": "platform:GroupMessage:group",
                                              "reply_markdown": False})
        self.assertTrue(await plugin._send_alert("test"))
        self.assertFalse(messages[0].markdown)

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

if __name__ == "__main__":
    unittest.main()
