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
let browseAll = false;
let selectedMessage = "status_account";
let selectedPart = "";
let scenarioIndex = 0;
const templateCatalog = new Map();
const templateDrafts = new Map();
const templateSearch = document.getElementById("template-search");
const templateCommon = document.getElementById("template-common");
const templateAll = document.getElementById("template-all");
const templateList = document.getElementById("template-list");
const templateDetail = document.getElementById("template-detail");
const templateParts = document.getElementById("template-parts");
const templateScenario = document.getElementById("template-scenario");
const templateEditor = document.getElementById("template-editor");
const templateVariable = document.getElementById("template-variable");
const templateReset = document.getElementById("template-reset");
const templateSave = document.getElementById("template-save");
const templatePreview = document.getElementById("template-preview");
const templateError = document.getElementById("template-error");

const commonMessages = ["status_account", "status_server", "auth_bind_success", "warning",
  "mute_result", "player_mute_notice", "punishment", "report_created", "report_closed", "alarm_incident"];
const defaultParts = {
  status_account: "status_account_row",
  status_server: "status_server_online",
  mod_lookup: "mod_lookup_row",
};
const partNames = {
  status_account_row: "账号与状态",
  status_server_online: "在线明细",
  status_server_stale: "不可用提示",
  mod_lookup_row: "玩家信息",
};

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
  const unescape = value => value.replace(/\\([\\`*_{}\[\]()<>#+.!|~-])/g, "$1");
  const pattern = /\\([\\`*_{}\[\]()<>#+.!|~-])|(`[^`\n]+`|\*\*[^*\n]+\*\*)/g;
  let last = 0;
  for (const match of text.matchAll(pattern)) {
    element.append(document.createTextNode(text.slice(last, match.index)));
    if (match[1]) {
      element.append(document.createTextNode(match[1]));
    } else {
      const code = match[2].startsWith("`");
      const part = document.createElement(code ? "code" : "strong");
      part.textContent = unescape(match[2].slice(code ? 1 : 2, code ? -1 : -2));
      element.append(part);
    }
    last = match.index + match[0].length;
  }
  element.append(document.createTextNode(text.slice(last)));
}

const templateTokens = /\{\{|\}\}|\{([a-z_][a-z0-9_]*)\}|[{}]/g;

function fieldsFor(template) {
  return template.fields ?? templates.fields;
}

function templateProblem(source, allowedFields) {
  for (const [token, field] of source.matchAll(templateTokens)) {
    if (token === "{{" || token === "}}" || allowedFields.includes(field)) continue;
    return "模板包含未知字段或未闭合的花括号";
  }
  return "";
}

function exampleScenarios() {
  return templates.scenarios?.[selectedMessage] ?? [];
}

function renderExample(id, args) {
  const template = templateCatalog.get(id);
  if (!template) return "";
  const fields = fieldsFor(template);
  const draft = templateDrafts.get(id);
  const source = templateProblem(draft, fields) ? template.default : draft;
  const sample = { ...templates.sample, ...template.sample };
  function renderArg(value) {
    if (Array.isArray(value?.items)) return value.items.map(renderArg).join(value.join ?? "\n\n");
    if (value?.message_key) return renderExample(value.message_key, value.message_args);
    return String(value ?? "");
  }
  return source.replace(templateTokens, (token, field) => {
    if (token === "{{") return "{";
    if (token === "}}") return "}";
    if (!fields.includes(field)) return token;
    return args ? renderArg(args[field]) : String(sample[field] ?? token);
  });
}

function previewTemplate() {
  const part = templateCatalog.get(selectedPart);
  const error = templateProblem(templateEditor.value, fieldsFor(part));
  templateError.textContent = error;
  templateError.hidden = !error;
  templateEditor.setCustomValidity(error);
  templateReset.disabled = templateEditor.value === part.default;
  const rendered = renderExample(selectedMessage, exampleScenarios()[scenarioIndex]?.args);
  templatePreview.replaceChildren();
  if (!rendered) return;
  for (const block of rendered.trim().split(/\n\s*\n|(?=\n#{1,6}\s)/)) {
    const heading = block.trimStart().match(/^#{1,6}\s+([^\n]+)(?:\n|$)/);
    if (heading) {
      const title = document.createElement("h4");
      inlineMarkdown(title, heading[1]);
      templatePreview.append(title);
    }
    const text = heading ? block.trimStart().slice(heading[0].length) : block;
    if (!text) continue;
    const element = document.createElement("p");
    inlineMarkdown(element, text);
    templatePreview.append(element);
  }
}

function selectPart(id) {
  selectedPart = id;
  const template = templateCatalog.get(id);
  templateEditor.value = templateDrafts.get(id);
  for (const button of templateParts.querySelectorAll("button")) {
    button.setAttribute("aria-pressed", String(button.dataset.part === id));
  }
  const fields = fieldsFor(template);
  templateVariable.replaceChildren(new Option("插入变量", ""), ...fields.map(field => {
    const option = new Option(templates.field_labels?.[field] ?? field, field);
    option.title = `{${field}}`;
    return option;
  }));
  templateVariable.hidden = !fields.length;
  previewTemplate();
}

function messageParts() {
  const ids = new Set([selectedMessage]);
  function addPart(value) {
    if (Array.isArray(value?.items)) value.items.forEach(addPart);
    else if (templateCatalog.has(value?.message_key)) ids.add(value.message_key);
  }
  Object.values(exampleScenarios()[scenarioIndex]?.args ?? {}).forEach(addPart);
  return [...ids];
}

function renderParts() {
  const ids = messageParts();
  templateParts.hidden = ids.length === 1;
  const preferred = defaultParts[selectedMessage];
  templateParts.replaceChildren(...ids.map(id => {
    const button = document.createElement("button");
    button.type = "button";
    button.dataset.part = id;
    button.textContent = id === selectedMessage ? (preferred ? "标题与服务器名" : "消息正文")
      : partNames[id] ?? templateCatalog.get(id).label;
    return button;
  }));
  if (ids.includes(selectedPart)) selectPart(selectedPart);
  else if (ids.includes(preferred)) selectPart(preferred);
  else selectPart(preferred && ids.length > 1 ? ids[1] : selectedMessage);
}

function selectMessage(id) {
  if (id !== selectedMessage) {
    selectedMessage = id;
    selectedPart = "";
    scenarioIndex = 0;
  }
  for (const button of templateList.querySelectorAll("button")) {
    button.setAttribute("aria-current", String(button.dataset.template === id));
  }
  document.getElementById("template-name").textContent = templateCatalog.get(id).label;
  const scenarios = exampleScenarios();
  document.getElementById("template-scenarios").hidden = scenarios.length < 2;
  templateScenario.replaceChildren(...scenarios.map((item, index) => new Option(item.label, index)));
  templateScenario.value = String(scenarioIndex);
  renderParts();
}

function filterTemplates() {
  const query = templateSearch.value.trim().normalize("NFKC").toLowerCase();
  const terms = query.split(/\s+/);
  const all = browseAll || !!query;
  const matches = all ? templates.types.filter(item => {
    const text = `${item.label} ${item.group ?? ""} template_${item.id} ${item.default}`
      .normalize("NFKC").toLowerCase();
    return !query || terms.every(term => text.includes(term));
  }) : commonMessages.map(id => templateCatalog.get(id)).filter(Boolean);
  templateCommon.setAttribute("aria-pressed", String(!all));
  templateAll.setAttribute("aria-pressed", String(all));
  templateList.replaceChildren();
  const groups = new Map();
  for (const item of matches) {
    const label = all ? item.group || "通用格式" : "";
    if (!groups.has(label)) groups.set(label, []);
    const button = document.createElement("button");
    button.type = "button";
    button.dataset.template = item.id;
    button.textContent = item.label;
    groups.get(label).push(button);
  }
  for (const [label, buttons] of groups) {
    if (label) {
      const heading = document.createElement("h4");
      heading.textContent = label;
      templateList.append(heading);
    }
    templateList.append(...buttons);
  }
  const match = matches.find(item => item.id === selectedMessage) ?? matches[0];
  templateDetail.hidden = !match;
  templateEditor.disabled = !match;
  document.getElementById("template-results").textContent = matches.length
    ? `${matches.length} 条${all ? "消息" : "常用消息"}`
    : "没有匹配的消息模板";
  if (match) selectMessage(match.id);
}

function updateTemplateDraft() {
  templateDrafts.set(selectedPart, templateEditor.value);
  previewTemplate();
  updateControls();
}

templateSearch.addEventListener("input", filterTemplates);
templateSearch.addEventListener("keydown", (event) => {
  if (event.key === "Enter" && !event.isComposing) event.preventDefault();
});
for (const button of [templateCommon, templateAll]) {
  button.addEventListener("click", () => {
    browseAll = button === templateAll;
    templateSearch.value = "";
    filterTemplates();
  });
}
templateList.addEventListener("click", event => {
  const button = event.target.closest("button[data-template]");
  if (button) selectMessage(button.dataset.template);
});
templateParts.addEventListener("click", event => {
  const button = event.target.closest("button[data-part]");
  if (button) selectPart(button.dataset.part);
});
templateScenario.addEventListener("change", () => {
  scenarioIndex = Number(templateScenario.value);
  renderParts();
});
templateVariable.addEventListener("change", () => {
  const field = templateVariable.value;
  if (!field) return;
  const token = `{${field}}`;
  const { selectionStart, selectionEnd, value, maxLength } = templateEditor;
  if (value.length - selectionEnd + selectionStart + token.length <= maxLength) {
    templateEditor.setRangeText(token, selectionStart, selectionEnd, "end");
    updateTemplateDraft();
  }
  templateVariable.value = "";
  templateEditor.focus();
});
templateEditor.addEventListener("input", updateTemplateDraft);
templateReset.addEventListener("click", () => {
  templateEditor.value = templateCatalog.get(selectedPart).default;
  updateTemplateDraft();
});

function dirty() {
  return loaded && JSON.stringify(values()) !== JSON.stringify(baseline);
}

function updateControls() {
  const changed = dirty();
  fields.disabled = !loaded || busy;
  refresh.disabled = !loaded || busy;
  save.disabled = !loaded || busy || !changed;
  templateSave.disabled = save.disabled;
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
    templateProblem(templateDrafts.get(item.id), fieldsFor(item)));
  if (invalid) {
    if (!messageParts().includes(invalid.id)) {
      selectedMessage = invalid.id;
      scenarioIndex = 0;
    }
    if (!commonMessages.includes(selectedMessage)) browseAll = true;
    selectedPart = invalid.id;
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
  for (const item of templates.types) templateCatalog.set(item.id, item);
  fill(await bridge.apiGet("status"));
  message("");
  updateControls();
} catch (error) {
  message(error.message || "配置加载失败，请重新打开插件视图", "error");
}
