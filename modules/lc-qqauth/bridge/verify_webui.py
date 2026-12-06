"""Optional browser check for the hosted plugin view; no QQ or live bridge requests."""
import argparse
import json
import tempfile
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parent / "astrbot_plugin_qqauth"
VIEW = ROOT / "views/settings"
OUTPUT = Path(tempfile.gettempdir()) / "qqauth-bridge-webui"


def run(browser, width):
    settings = {key: spec.get("default", "") for key, spec in
                json.loads((ROOT / "_conf_schema.json").read_text(encoding="utf-8")).items()
                if key != "qqauth_token"}
    settings.update({"group_id": "verification-fixture", "token_configured": True,
                     "monitor_session": "fixture:GroupMessage:management-fixture"})
    status = {
        "version": "2.3.0", "settings": settings,
        "monitor": {"running": False, "fresh": False, "bridge_reachable": None,
                    "last_poll_at": None, "last_success_at": None, "last_error": None,
                    "sample": None, "pending_alerts": 0, "last_alert_at": None,
                    "last_alert_error": None},
    }
    templates = {"types": [{"id": key.removeprefix("template_"), "label": spec["description"],
                            "default": spec["default"]} for key, spec in
                           json.loads((ROOT / "_conf_schema.json").read_text(encoding="utf-8")).items()
                           if key.startswith("template_")],
                 "fields": ["content", "server_name", "player", "action", "reason", "operator",
                            "created_at", "expires_at", "duration", "status", "sync_status",
                            "report_id", "reporter", "target", "description", "resolution"],
                 "sample": {"content": "**账号状态**", "server_name": "LunaAzure · 琉月·冰澜",
                            "player": "Player_Name", "action": "禁言", "reason": "违规",
                            "operator": "Staff", "created_at": "2026-12-04 12:00:00",
                            "expires_at": "2026-12-04 13:00:00", "sync_status": "已同步",
                            "warning_count": "2"}}
    next(item for item in templates["types"] if item["id"] == "warning")["fields"] = [
        "server_name", "player", "reason", "warning_count",
    ]
    context = browser.new_context(viewport={"width": width, "height": 900})
    context.add_init_script("""
      window.__calls = [];
      window.__status = %s;
      window.__templates = %s;
      window.AstrBotPluginView = {
        ready: async () => ({target: "plugin_page"}),
        apiGet: async endpoint => structuredClone(endpoint === "templates" ? window.__templates : window.__status),
        apiPost: async (endpoint, body) => {
          window.__calls.push({endpoint, body});
          if (endpoint === "test-alert") {
            if (window.__failTest) throw new Error("机器人暂时离线");
            window.__status.monitor.last_alert_at = 1000;
            return {sent: true, sent_at: 1000};
          }
          const {qqauth_token, ...publicSettings} = body;
          Object.assign(window.__status.settings, publicSettings);
          if (qqauth_token) window.__status.settings.token_configured = true;
          return {saved: true, ...structuredClone(window.__status)};
        }
      };
    """ % (json.dumps(status, ensure_ascii=False), json.dumps(templates, ensure_ascii=False)))
    page = context.new_page()
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))

    def resource(route):
        relative = urlsplit(route.request.url).path.lstrip("/") or "index.html"
        file = VIEW / relative
        route.fulfill(path=str(file))

    page.route("http://qqauth.test/**", resource)
    page.goto("http://qqauth.test/")
    expect(page.get_by_role("heading", name="QQAuth 桥接配置", exact=True)).to_be_visible()
    expect(page.locator('input[name="qqauth_token"]')).to_have_value("")
    expect(page.locator('input[name="warn_prefix"]')).to_have_value("/警告")
    expect(page.get_by_role("button", name="保存配置", exact=True)).to_be_disabled()
    expect(page.get_by_role("button", name="发送测试告警", exact=True)).to_be_enabled()
    session = page.locator('input[name="monitor_session"]')
    session.fill("fixture:GroupMessage:other-management-fixture")
    expect(page.get_by_role("button", name="发送测试告警", exact=True)).to_be_disabled()
    page.get_by_role("button", name="保存配置", exact=True).click()
    expect(page.get_by_text("配置已保存，监控设置已应用", exact=True)).to_be_visible()
    calls = page.evaluate("window.__calls")
    assert calls[0]["endpoint"] == "settings"
    assert calls[0]["body"]["group_id"] == "verification-fixture"
    assert "qqauth_token" not in calls[0]["body"]
    assert calls[0]["body"]["reply_markdown"] is True
    page.get_by_role("button", name="发送测试告警", exact=True).click()
    expect(page.get_by_text("测试告警已提交到已保存的管理组", exact=True)).to_be_visible()
    assert page.evaluate("window.__calls.filter(c => c.endpoint === 'test-alert').length") == 1
    page.evaluate("window.__failTest = true")
    page.get_by_role("button", name="发送测试告警", exact=True).click()
    expect(page.get_by_text("机器人暂时离线", exact=True)).to_be_visible()
    expect(page.get_by_role("button", name="发送测试告警", exact=True)).to_be_enabled()
    page.locator('input[name="qqauth_token"]').fill("replacement-fixture")
    page.get_by_role("button", name="保存配置", exact=True).click()
    expect(page.get_by_text("配置已保存，监控设置已应用", exact=True)).to_be_visible()
    expect(page.locator('input[name="qqauth_token"]')).to_have_value("")
    assert page.evaluate("window.__calls.at(-1).body.qqauth_token") == "replacement-fixture"
    page.locator("#template-type").select_option("warning")
    expect(page.locator("#template-preview")).to_contain_text("2 次")
    page.locator("#template-type").select_option("punishment")
    expect(page.locator("#template-preview")).to_contain_text("Player_Name")
    page.locator("#template-editor").fill("<img src=x onerror=window.__xss=true>\n**{player}**")
    expect(page.locator("#template-preview")).to_contain_text("<img")
    assert page.locator("#template-preview img").count() == 0
    assert page.evaluate("window.__xss") is None
    expect(page.locator("#template-preview strong")).to_have_text("Player_Name")
    page.get_by_role("button", name="保存配置", exact=True).click()
    expect(page.get_by_text("配置已保存，监控设置已应用", exact=True)).to_be_visible()
    assert "<img" in page.evaluate("window.__calls.at(-1).body.template_punishment")
    page.locator("#template-type").select_option("error")
    page.locator("#template-editor").fill("{unknown_field}")
    expect(page.locator("#template-error")).to_contain_text("未知字段")
    assert page.locator("#template-editor").evaluate("element => !element.checkValidity()")
    page.locator("#template-reset").click()
    expect(page.locator("#template-editor")).to_have_value("{content}")
    page.locator("#template-type").select_option("punishment")
    page.locator("#template-reset").click()
    expect(page.locator("#template-preview")).to_contain_text("处罚通知")
    session.fill("unsaved:GroupMessage:fixture")
    page.get_by_role("button", name="刷新状态", exact=True).click()
    expect(page.get_by_text("运行状态已更新", exact=True)).to_be_visible()
    expect(session).to_have_value("unsaved:GroupMessage:fixture")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), "horizontal overflow"
    assert not errors, errors
    page.screenshot(path=str(OUTPUT / f"settings-{width}.png"), full_page=True)
    print(json.dumps({"width": width, "save": True, "testAlert": True, "secretInputCleared": True,
                      "unsavedChangesPreserved": True, "templatePreview": True, "htmlInjectionBlocked": True,
                      "horizontalOverflow": False, "pageErrors": errors}))
    context.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    parser.add_argument("--widths", default="1440,1024,820,768,390,320")
    options = parser.parse_args()
    OUTPUT = options.output
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch()
        for width in map(int, options.widths.split(",")):
            run(browser, width)
        browser.close()
