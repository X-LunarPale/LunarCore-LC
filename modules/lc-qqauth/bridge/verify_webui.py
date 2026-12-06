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
    status["settings"].pop("template_status_account_row", None)
    return status, templates


def exercise_templates(page, templates, session):
    search = page.locator("#template-search")
    template_list = page.locator("#template-list")
    account = template_list.locator("button[data-template='status_account']")
    name = page.locator("#template-name")
    parts = page.locator("#template-parts")
    heading = parts.locator("button[data-part='status_account']")
    row = parts.locator("button[data-part='status_account_row']")
    editor = page.locator("#template-editor")
    preview = page.locator("#template-preview")
    scenario = page.locator("#template-scenario")
    reset = page.locator("#template-reset")
    save = page.locator("#template-save")
    if not save.count():
        save = page.locator("#save")
    calls = lambda: page.evaluate("window.__calls.length")
    row_default = "👤 **账号**：{player}\n📋 **状态**：{states}"
    heading_default = next(item["default"] for item in templates["types"] if item["id"] == "status_account")

    expect(name).to_contain_text("账号状态")
    expect(account).to_be_visible()
    expect(editor).to_have_value(row_default)
    expect(preview).to_contain_text("账号状态")
    expect(preview).to_contain_text("Player_Name")
    expect(preview).to_contain_text("已登录")
    expect(scenario).to_have_value("0")
    scenario.select_option("1")
    expect(preview).to_contain_text("已冻结")
    scenario.select_option("2")
    expect(preview).to_contain_text("已封禁")
    expect(save).to_be_disabled()

    heading.click()
    expect(editor).to_have_value(heading_default)
    heading_draft = heading_default.replace("**账号状态**", "**账号概览**")
    editor.fill(heading_draft)
    row.click()
    expect(editor).to_have_value(row_default)
    expect(preview).to_contain_text("账号概览")
    draft = "**玩家档案**：{player}\n📋 **状态**：{states}"
    editor.fill(draft)
    expect(preview).to_contain_text("玩家档案")
    expect(preview).to_contain_text("已封禁")

    cursor = draft.index("{player}")
    editor.evaluate("(element, cursor) => element.setSelectionRange(cursor, cursor)", cursor)
    page.locator("#template-variable").select_option("player")
    expect(editor).to_have_value(draft[:cursor] + "{player}" + draft[cursor:])
    editor.fill("<img src=x onerror=window.__xss=true>\n" + draft)
    expect(preview).to_contain_text("<img")
    expect(preview.locator("img")).to_have_count(0)
    assert page.evaluate("window.__xss") is None
    editor.fill(draft)
    heading.click()
    expect(editor).to_have_value(heading_draft)
    reset.click()
    expect(editor).to_have_value(heading_default)
    expect(preview).to_contain_text("玩家档案")

    page.locator("#template-all").click()
    search.fill("TEMPLATE_COMMAND")
    wrapper = template_list.locator("button[data-template='command']")
    expect(wrapper).to_be_visible()
    wrapper.click()
    expect(editor).to_have_value("{content}")

    search.fill("没有这个模板-qqauth-fixture")
    expect(page.locator("#template-results")).to_contain_text("没有匹配")
    expect(template_list.locator("button[data-template]")).to_have_count(0)
    expect(editor).to_be_hidden()
    calls_before_enter = calls()
    search.press("Enter")
    assert calls() == calls_before_enter
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), "search overflow"
    search.clear()
    page.locator("#template-common").click()
    account.click()
    row.click()
    expect(editor).to_have_value(draft)
    expect(preview).to_contain_text("账号状态")
    expect(preview).to_contain_text("玩家档案")

    save.click()
    expect(save).to_be_disabled()
    saved = page.evaluate("window.__calls.at(-1).body")
    assert {key: value for key, value in saved.items() if key.startswith("template_")} == {
        "template_status_account_row": draft,
    }

    row.click()
    editor.fill("{unknown_field}")
    expect(page.locator("#template-error")).to_contain_text("未知字段")
    assert editor.evaluate("element => !element.checkValidity()")
    heading.click()
    calls_before_invalid_save = calls()
    save.click()
    expect(editor).to_have_value("{unknown_field}")
    expect(editor).to_be_focused()
    assert calls() == calls_before_invalid_save
    reset.click()
    expect(editor).to_have_value(row_default)
    expect(save).to_be_enabled()

    session.fill("unsaved:GroupMessage:fixture")
    page.get_by_role("button", name="刷新状态", exact=True).click()
    expect(page.get_by_text("运行状态已更新", exact=True)).to_be_visible()
    expect(session).to_have_value("unsaved:GroupMessage:fixture")
    expect(editor).to_have_value(row_default)
    save.click()
    expect(save).to_be_disabled()
    assert page.evaluate("window.__calls.at(-1).body.template_status_account_row") == row_default
    expect(editor).to_have_value(row_default)
    scenario.select_option("0")
    expect(preview).to_contain_text("账号状态")
    expect(preview).to_contain_text("已登录")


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
    save = page.locator("#save")
    expect(save).to_be_disabled()
    expect(page.get_by_role("button", name="发送测试告警", exact=True)).to_be_enabled()
    session = page.locator('input[name="monitor_session"]')
    session.fill("fixture:GroupMessage:other-management-fixture")
    expect(page.get_by_role("button", name="发送测试告警", exact=True)).to_be_disabled()
    save.click()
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
    save.click()
    expect(page.get_by_text("配置已保存，监控设置已应用", exact=True)).to_be_visible()
    expect(page.locator('input[name="qqauth_token"]')).to_have_value("")
    assert page.evaluate("window.__calls.at(-1).body.qqauth_token") == "replacement-fixture"
    exercise_templates(page, templates, session)
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), "horizontal overflow"
    assert not errors, errors
    page.screenshot(path=str(OUTPUT / f"settings-{width}.png"), full_page=True)
    page.locator("section[aria-labelledby='templates-title']").screenshot(
        path=str(OUTPUT / f"templates-{width}.png"))
    print(json.dumps({"width": width, "save": True, "testAlert": True, "secretInputCleared": True,
                      "unsavedChangesPreserved": True, "templatePreview": True, "htmlInjectionBlocked": True,
                      "templates": len(templates["types"]), "searchAndReset": True,
                      "messageParts": True, "scenarios": True, "variableInsertion": True,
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
