const form = document.getElementById("settings-form");
const fields = document.getElementById("fields");
const notice = document.getElementById("notice");
const save = document.getElementById("save");
const refresh = document.getElementById("refresh");
const testAlert = document.getElementById("test-alert");
const bridge = window.AstrBotPluginView;
let loaded = false;
let busy = false;
let baseline = {};
let savedSession = "";
let templates = null;
let preferredTemplate = "";
const templateDrafts = new Map();
const templateSearch = document.getElementById("template-search");
const templateType = document.getElementById("template-type");
const templateEditor = document.getElementById("template-editor");
const templateReset = document.getElementById("template-reset");
const templatePreview = document.getElementById("template-preview");
const templateError = document.getElementById("template-error");
const templateFields = document.getElementById("template-fields");

const commands = [
  ["bind_prefix", "绑定", "/验证"],
  ["unbind_prefix", "解绑", "/解绑"],
  ["password_reset_prefix", "修改密码", "/改密"],
  ["account_status_prefix", "账号状态", "/账号状态"],
  ["emergency_freeze_prefix", "紧急冻结", "/紧急冻结"],
  ["unfreeze_prefix", "解除冻结", "/解除冻结"],
  ["recovery_prefix", "提交恢复码", "/恢复"],
  ["server_status_prefix", "服务器查询", "/查询"],
  ["lookup_prefix", "管理员查询", "cx"],
  ["mute_prefix", "禁言", "/禁言"],
  ["ban_prefix", "封禁", "/封禁"],
  ["warn_prefix", "警告", "/警告"],
  ["kick_prefix", "踢出", "/踢出"],
  ["unmute_prefix", "解除禁言", "/解除禁言"],
  ["unban_prefix", "解封", "/解封"],
];
for (const [name, label, placeholder] of commands) {
  const element = document.createElement("label");
  element.append(document.createTextNode(label));
  const input = document.createElement("input");
  Object.assign(input, { name, type: "text", maxLength: 65, required: true, placeholder });
  input.autocomplete = "off";
  element.append(input);
  document.getElementById("command-fields").append(element);
}

function values() {
  const result = {};
  for (const input of form.elements) {
    if (!input.name) continue;
    result[input.name] = input.type === "checkbox" ? input.checked
      : input.type === "number" ? Number(input.value) : input.value.trim();
  }
  if (!result.qqauth_token) delete result.qqauth_token;
  for (const [id, draft] of templateDrafts) result["template_" + id] = draft.trim();
  result.reply_markdown = true;
  return result;
}

function inlineMarkdown(element, text) {
  const pattern = /(`[^`\n]+`|\*\*[^*\n]+\*\*)/g;
  let last = 0;
  for (const match of text.matchAll(pattern)) {
    element.append(document.createTextNode(text.slice(last, match.index)));
    const code = match[0].startsWith("`");
    const part = document.createElement(code ? "code" : "strong");
    part.textContent = match[0].slice(code ? 1 : 2, code ? -1 : -2);
    element.append(part);
    last = match.index + match[0].length;
  }
  element.append(document.createTextNode(text.slice(last)));
}

const templateTokens = /\{\{|\}\}|\{([a-z_][a-z0-9_]*)\}|[{}]/g;

function currentTemplate() {
  return templates.types.find(item => item.id === templateType.value);
}

function templateProblem(source, allowedFields) {
  for (const [token, field] of source.matchAll(templateTokens)) {
    if (token === "{{" || token === "}}" || allowedFields.includes(field)) continue;
    return "模板包含未知字段或未闭合的花括号";
  }
  return "";
}

function previewTemplate(template) {
  const source = templateEditor.value;
  const allowedFields = template.fields ?? templates.fields;
  const error = templateProblem(source, allowedFields);
  templateError.textContent = error;
  templateEditor.setCustomValidity(error);
  templateReset.disabled = source === template.default;
  const sample = { ...templates.sample, ...template.sample };
  const rendered = source.replace(templateTokens, (token, field) => {
    if (token === "{{") return "{";
    if (token === "}}") return "}";
    return allowedFields.includes(field) ? String(sample[field] ?? token) : token;
  });
  templatePreview.replaceChildren();
  if (!rendered) return;
  for (const block of rendered.split(/\n\s*\n/)) {
    const heading = /^(#{1,6})\s+/.test(block);
    const element = document.createElement(heading ? "h3" : "p");
    inlineMarkdown(element, heading ? block.replace(/^#{1,6}\s+/, "") : block);
    templatePreview.append(element);
  }
}

function selectTemplate() {
  const template = currentTemplate();
  templateEditor.disabled = !template;
  if (!template) {
    templateEditor.value = "";
    templateEditor.setCustomValidity("");
    templateReset.disabled = true;
    templateError.textContent = "";
    templateFields.replaceChildren();
    templatePreview.replaceChildren();
    return;
  }
  templateEditor.value = templateDrafts.get(template.id);
  const labels = (template.fields ?? templates.fields).map(field => {
    const label = document.createElement("span");
    label.textContent = "{" + field + "}";
    return label;
  });
  templateFields.replaceChildren(...labels);
  previewTemplate(template);
}

function filterTemplates() {
  const query = templateSearch.value.trim().normalize("NFKC").toLowerCase();
  const terms = query.split(/\s+/);
  const matches = templates.types.filter(item => {
    if (!query) return true;
    const text = `${item.label} ${item.group ?? ""} template_${item.id} ${item.default}`
      .normalize("NFKC").toLowerCase();
    return terms.every(term => text.includes(term));
  });
  const groups = new Map();
  const active = templateType.value;
  for (const item of matches) {
    const label = item.group || "通用消息";
    if (!groups.has(label)) {
      const group = document.createElement("optgroup");
      group.label = label;
      groups.set(label, group);
    }
    const option = document.createElement("option");
    option.value = item.id;
    option.textContent = item.label;
    groups.get(label).append(option);
  }
  templateType.replaceChildren(...groups.values());
  templateType.disabled = !matches.length;
  const match = matches.find(item => item.id === preferredTemplate)
    ?? matches.find(item => item.id === active)
    ?? matches[0];
  templateType.value = match?.id ?? "";
  document.getElementById("template-results").textContent = matches.length
    ? `${matches.length} 条模板`
    : "没有匹配的消息模板";
  selectTemplate();
}

function updateTemplateDraft() {
  const template = currentTemplate();
  if (!template) return;
  templateDrafts.set(template.id, templateEditor.value);
  previewTemplate(template);
}

templateSearch.addEventListener("input", filterTemplates);
templateSearch.addEventListener("keydown", (event) => {
  if (event.key === "Enter" && !event.isComposing) event.preventDefault();
});
templateType.addEventListener("change", () => {
  preferredTemplate = templateType.value;
  selectTemplate();
});
templateEditor.addEventListener("input", updateTemplateDraft);
templateReset.addEventListener("click", () => {
  templateEditor.value = currentTemplate().default;
  updateTemplateDraft();
  updateControls();
});

function dirty() {
  return loaded && JSON.stringify(values()) !== JSON.stringify(baseline);
}

function updateControls() {
  const changed = dirty();
  fields.disabled = !loaded || busy;
  refresh.disabled = !loaded || busy;
  save.disabled = !loaded || busy || !changed;
  testAlert.disabled = !loaded || busy || changed || !savedSession;
  testAlert.title = changed ? "保存更改后可发送测试告警" : !savedSession ? "请先保存管理组会话" : "";
  document.getElementById("save-state").textContent = busy ? "正在处理" : changed ? "有未保存的更改" : "配置已保存";
}

function message(text, kind = "") {
  notice.textContent = text;
  notice.dataset.kind = kind;
}

function time(value) {
  return typeof value === "number" && value > 0
    ? new Date(value * 1000).toLocaleString("zh-CN", { hour12: false }) : "暂无记录";
}

function renderStatus(data) {
  const monitor = data.monitor;
  const state = document.getElementById("monitor-state");
  const sample = monitor.sample;
  let label = "监控已关闭";
  let kind = "";
  if (monitor.running) {
    label = !monitor.fresh ? "等待采样" : !monitor.bridge_reachable ? "桥接不可达"
      : sample?.available ? "监控运行中" : "心跳未更新";
    kind = !monitor.fresh ? "" : sample?.available ? "success" : "error";
  } else if (data.settings.monitor_enabled) {
    label = "监控未运行";
    kind = "error";
  }
  state.textContent = label;
  state.dataset.kind = kind;
  document.getElementById("version").textContent = `AstrBot 桥接 ${data.version}`;
  document.getElementById("bridge-status").textContent = !monitor.fresh ? "未采样"
    : monitor.bridge_reachable ? "已连接" : "连接失败";
  document.getElementById("metrics").textContent = sample?.available
    ? `${sample.tps ?? "暂不可用"} / ${sample.mspt ?? "暂不可用"} ms` : "暂不可用";
  document.getElementById("last-poll").textContent = time(monitor.last_poll_at);
  document.getElementById("last-alert").textContent = time(monitor.last_alert_at);
  document.getElementById("pending-alerts").textContent = String(monitor.pending_alerts);
  document.getElementById("last-error").textContent = [monitor.last_error, monitor.last_alert_error, monitor.last_reply_error].filter(Boolean).join("；") || "无";
}

function fill(data) {
  for (const [name, value] of Object.entries(data.settings)) {
    const input = form.elements.namedItem(name);
    if (!input) continue;
    if (input.type === "checkbox") input.checked = value === true;
    else input.value = value ?? "";
  }
  for (const item of templates.types) {
    templateDrafts.set(item.id, data.settings["template_" + item.id] ?? item.default);
  }
  form.elements.namedItem("qqauth_token").value = "";
  document.getElementById("token-state").textContent = data.settings.token_configured
    ? "已设置；留空保留现有密钥" : "尚未设置桥接密钥";
  savedSession = data.settings.monitor_session;
  loaded = true;
  filterTemplates();
  baseline = values();
  renderStatus(data);
}

async function operation(action) {
  busy = true;
  updateControls();
  try {
    await action();
  } catch (error) {
    message(error.message || "请求失败，请刷新页面重试", "error");
  } finally {
    busy = false;
    updateControls();
  }
}

form.addEventListener("input", updateControls);
form.addEventListener("change", updateControls);
form.addEventListener("submit", (event) => {
  event.preventDefault();
  if (!form.reportValidity()) return;
  const invalid = templates.types.find(item =>
    templateProblem(templateDrafts.get(item.id), item.fields ?? templates.fields));
  if (invalid) {
    preferredTemplate = invalid.id;
    templateSearch.value = "";
    filterTemplates();
    templateEditor.reportValidity();
    return;
  }
  const settings = values();
  for (const item of templates.types) {
    const key = "template_" + item.id;
    if (settings[key] === baseline[key]) delete settings[key];
  }
  operation(async () => {
    const data = await bridge.apiPost("settings", settings);
    fill(data);
    message("配置已保存，监控设置已应用", "success");
  });
});
refresh.addEventListener("click", () => operation(async () => {
  const data = await bridge.apiGet("status");
  if (!dirty()) fill(data);
  else renderStatus(data);
  message("运行状态已更新", "success");
}));
testAlert.addEventListener("click", () => operation(async () => {
  await bridge.apiPost("test-alert", {});
  renderStatus(await bridge.apiGet("status"));
  message("测试告警已提交到已保存的管理组", "success");
}));
window.addEventListener("beforeunload", (event) => {
  if (dirty()) {
    event.preventDefault();
    event.returnValue = "";
  }
});

try {
  if (!bridge) throw new Error("请从 AstrBot 的插件可视化视图打开此页面");
  await bridge.ready();
  templates = await bridge.apiGet("templates");
  fill(await bridge.apiGet("status"));
  message("");
  updateControls();
} catch (error) {
  message(error.message || "配置加载失败，请重新打开插件视图", "error");
}
