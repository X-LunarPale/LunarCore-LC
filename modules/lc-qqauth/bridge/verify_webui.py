"""Optional browser check for the hosted plugin view; no QQ or live bridge requests."""
import argparse
import asyncio
import json
import runpy
import tempfile
from pathlib import Path
from string import Formatter
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parent / "astrbot_plugin_qqauth"
OUTPUT = Path(tempfile.gettempdir()) / "qqauth-bridge-webui"


def load_fixture(root):
    tests = root / "tests/test_bridge.py"
    if not tests.is_file():
        tests = root.parent / "test_bridge.py"
    bridge = runpy.run_path(str(tests))["bridge"]
    plugin = bridge.QQAuthBridge(None, {
        "group_id": "verification-fixture",
        "qqauth_token": "fixture-token",
        "monitor_session": "fixture:GroupMessage:management-fixture",
    })
    templates = asyncio.run(plugin.web_templates()).data
    status = asyncio.run(plugin.web_status()).data
    schema = json.loads((root / "_conf_schema.json").read_text(encoding="utf-8"))
    assert {key for key in schema if key.startswith("template_")} == {
        "template_" + item["id"] for item in templates["types"]
    }
    for item in templates["types"]:
        assert item["default"] == schema["template_" + item["id"]]["default"]
        sample = {**templates["sample"], **item.get("sample", {})}
        missing = {field for _, field, _, _ in Formatter().parse(item["default"])
                   if field is not None and field not in sample}
        assert not missing, (item["id"], missing)
    status["settings"].pop("template_punishment", None)
    return status, templates


def run(browser, width, view, status, templates):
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
        file = view / relative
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
    assert not any(key.startswith("template_") for key in calls[0]["body"])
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
    template_type = page.locator("#template-type")
    template_search = page.get_by_role("searchbox", name="搜索模板")
    editor = page.locator("#template-editor")
    reset = page.get_by_role("button", name="恢复当前模板默认内容")
    results = page.locator("#template-results")
    save = page.get_by_role("button", name="保存配置", exact=True)
    expect(template_type.locator("option")).to_have_count(len(templates["types"]))
    expect(template_type.locator("optgroup")).to_have_count(
        len({item.get("group") or "通用消息" for item in templates["types"]}))
    expect(results).to_have_text(f'{len(templates["types"])} 条模板')
    template_type.select_option("warning")
    expect(page.locator("#template-preview")).to_contain_text("2 次")
    template_search.fill("TEMPLATE_PUNISHMENT")
    expect(template_type).to_have_value("punishment")
    expect(save).to_be_disabled()
    expect(page.locator("#template-preview")).to_contain_text("Player_Name")
    expect(reset).to_be_disabled()
    editor.fill("<img src=x onerror=window.__xss=true>\n**{player}**")
    expect(page.locator("#template-preview")).to_contain_text("<img")
    assert page.locator("#template-preview img").count() == 0
    assert page.evaluate("window.__xss") is None
    expect(page.locator("#template-preview strong")).to_have_text("Player_Name")
    template_search.fill("没有这个模板-qqauth-fixture")
    expect(results).to_have_text("没有匹配的消息模板")
    expect(template_type).to_be_disabled()
    expect(editor).to_be_disabled()
    expect(reset).to_be_disabled()
    expect(save).to_be_enabled()
    calls_before_enter = page.evaluate("window.__calls.length")
    template_search.press("Enter")
    assert page.evaluate("window.__calls.length") == calls_before_enter
    template_search.clear()
    template_type.select_option("punishment")
    expect(editor).to_have_value("<img src=x onerror=window.__xss=true>\n**{player}**")
    save.click()
    expect(page.get_by_text("配置已保存，监控设置已应用", exact=True)).to_be_visible()
    assert "<img" in page.evaluate("window.__calls.at(-1).body.template_punishment")
    assert page.evaluate("""Object.keys(window.__calls.at(-1).body)
        .filter(key => key.startsWith("template_"))""") == ["template_punishment"]
    expect(save).to_be_disabled()
    template_type.select_option("error")
    editor.fill("{unknown_field}")
    expect(page.locator("#template-error")).to_contain_text("未知字段")
    assert editor.evaluate("element => !element.checkValidity()")
    template_search.fill("TEMPLATE_PUNISHMENT")
    calls_before_invalid_save = page.evaluate("window.__calls.length")
    save.click()
    expect(template_type).to_have_value("error")
    expect(template_search).to_have_value("")
    expect(editor).to_be_focused()
    assert page.evaluate("window.__calls.length") == calls_before_invalid_save
    reset.click()
    expect(editor).to_have_value("{content}")
    expect(save).to_be_disabled()
    template_type.select_option("punishment")
    reset.click()
    expect(page.locator("#template-preview")).to_contain_text("处罚通知")
    session.fill("unsaved:GroupMessage:fixture")
    page.get_by_role("button", name="刷新状态", exact=True).click()
    expect(page.get_by_text("运行状态已更新", exact=True)).to_be_visible()
    expect(session).to_have_value("unsaved:GroupMessage:fixture")
    expect(page.locator("#template-preview")).to_contain_text("处罚通知")
    save.click()
    expect(save).to_be_disabled()
    assert page.evaluate("window.__calls.at(-1).body.template_punishment") == next(
        item["default"] for item in templates["types"] if item["id"] == "punishment")
    expect(reset).to_be_disabled()
    template_search.fill("觉不匹配-qqauth-fixture")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), "search overflow"
    template_search.clear()
    template_type.select_option("punishment")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), "horizontal overflow"
    assert not errors, errors
    page.screenshot(path=str(OUTPUT / f"settings-{width}.png"), full_page=True)
    print(json.dumps({"width": width, "save": True, "testAlert": True, "secretInputCleared": True,
                      "unsavedChangesPreserved": True, "templatePreview": True, "htmlInjectionBlocked": True,
                      "templates": len(templates["types"]), "searchAndReset": True,
                      "horizontalOverflow": False, "pageErrors": errors}))
    context.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=OUTPUT)
    parser.add_argument("--widths", default="1440,1024,820,768,390,320")
    parser.add_argument("--plugin-root", type=Path, default=ROOT)
    options = parser.parse_args()
    OUTPUT = options.output
    OUTPUT.mkdir(parents=True, exist_ok=True)
    root = options.plugin_root.resolve()
    status, templates = load_fixture(root)
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch()
        for width in map(int, options.widths.split(",")):
            run(browser, width, root / "views/settings", status, templates)
        browser.close()
