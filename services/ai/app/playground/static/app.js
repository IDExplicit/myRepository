"use strict";
// 调试台前端：原生 JS，不依赖任何外部库。渲染用到的字段名以 services/ai/app/schemas/*.py 为准。

const API = "/playground/api";
const STORAGE_KEY = "ai-playground.context";
const ESCAPES = { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" };

// 页面范围内共享的状态
const state = {
  config: null, // GET /config 的结果
  context: null, // 解析出来的用户档案对象；文本框为空或 JSON 不合法时为 null
};
const chat = { messages: [], summary: null, busy: false };
const equip = { base64: null }; // 浏览器里压缩好的 JPEG（纯 base64，不带 data: 前缀）

const EXTRACT_SAMPLES = [
  {
    label: "推日：胸 + 肩 + 三头",
    text: "昨天练胸，卧推60kg 5组每组5次，最后一组力竭。上斜哑铃卧推 22.5kg 4x10，蝴蝶机夹胸 3x15。练完右肩前侧有点酸。",
  },
  {
    label: "下肢：带日期和睡眠",
    text: "12月1日 下肢：深蹲 80kg 5x5 RPE8，罗马尼亚硬拉 60kg 3x8，腿举 120kg 3x12，腿弯举 35kg 3x12。膝盖有点紧。昨晚只睡了6小时。",
  },
  {
    label: "拉日：有没记组数的动作",
    text: "今天练背，高位下拉 50kg 4x10，坐姿划船 45kg 3x12，面拉没记组数。硬拉 100kg 1x5，下背有点紧。精力一般。",
  },
  {
    label: "肩部：磅为单位",
    text: "周三早上练肩：哑铃肩推 15磅 3x10，侧平举 8kg 4x15，反向飞鸟 5kg 3x15。今天状态很好，精力4分。",
  },
  {
    label: "腿 + 酸痛反馈",
    text: "上周五练腿：史密斯深蹲 60kg 3x10，保加利亚分腿蹲 每边10kg 3x8，提踵 4x20。今天大腿酸痛4分，走路都费劲。",
  },
  {
    label: "有歧义的「划船」",
    text: "今天练了划船 50kg 3x10，卧推 60kg 3x8，最后跑了 20 分钟。",
  },
  {
    label: "手臂 + 核心：计时类动作",
    text: "手臂加核心：杠铃弯举 30kg 3x10，绳索下压 25kg 3x12，平板支撑 3组每组60秒，卷腹 3x20。",
  },
];

const MATCH_LABEL = { exact: "精确匹配", alias: "别名匹配", fuzzy: "模糊匹配", ambiguous: "有歧义", unknown: "未收录" };
const SET_TYPE_LABEL = { warmup: "热身", bodyweight: "自重", dropset: "递减组", failure: "力竭", timed: "计时", distance: "距离" };
const THINKING_LABEL = { always: "思考不可关闭", optional: "思考可选", unknown: "思考能力待核实" };

// ---------- 小工具 ----------

function $(id) {
  return document.getElementById(id);
}

// 所有来自服务端和模型的文本都要经过这里再进 innerHTML
function esc(value) {
  return String(value ?? "").replace(/[&<>"']/g, (ch) => ESCAPES[ch]);
}

function isBlank(value) {
  return value === null || value === undefined;
}

function todayLocal() {
  const now = new Date();
  const pad = (n) => String(n).padStart(2, "0");
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

function fmtCost(yuan) {
  return isBlank(yuan) ? "—" : `¥${Number(Number(yuan).toFixed(6))}`;
}

function fmtLatency(ms) {
  return isBlank(ms) ? "—" : `${ms} ms`;
}

function tokenPair(call) {
  const input = isBlank(call.prompt_tokens) ? "—" : call.prompt_tokens;
  const output = isBlank(call.completion_tokens) ? "—" : call.completion_tokens;
  return `${input} / ${output}`;
}

function fmtTime(ts) {
  if (!ts) return "—";
  const date = new Date(ts);
  return Number.isNaN(date.getTime()) ? String(ts) : date.toLocaleString("zh-CN", { hour12: false });
}

function fmtBytes(bytes) {
  return bytes >= 1024 * 1024 ? `${(bytes / 1024 / 1024).toFixed(2)} MB` : `${Math.round(bytes / 1024)} KB`;
}

function percent(value) {
  return `${Math.round(Math.max(0, Math.min(1, Number(value) || 0)) * 100)}%`;
}

function chip(text, warn) {
  return `<span class="chip${warn ? " chip-warn" : ""}">${esc(text)}</span>`;
}

// [标签, 已转义的 HTML] 列表 → <dl>
function kv(items) {
  return items.map(([label, html]) => `<dt>${esc(label)}</dt><dd>${html}</dd>`).join("");
}

function section(title, body, className = "") {
  return `<section class="result-section ${className}"><h3>${esc(title)}</h3>${body}</section>`;
}

function listBlock(items, emptyText, className = "") {
  if (!items || !items.length) return `<p class="muted">${esc(emptyText)}</p>`;
  return `<ul class="list ${className}">${items.map((item) => `<li>${esc(item)}</li>`).join("")}</ul>`;
}

function orderedList(items) {
  if (!items || !items.length) return '<p class="muted">—</p>';
  return `<ol class="list">${items.map((item) => `<li>${esc(item)}</li>`).join("")}</ol>`;
}

function rawJson(data) {
  return `<details class="raw"><summary>原始 JSON</summary><pre>${esc(JSON.stringify(data, null, 2))}</pre></details>`;
}

function alertHtml(kind, title, message = "") {
  return `<div class="alert alert-${kind}"><div class="alert-title">${esc(title)}</div>${
    message ? `<div class="alert-body">${esc(message)}</div>` : ""
  }</div>`;
}

// ---------- 网络请求 ----------

class ApiError extends Error {
  constructor(status, code, message) {
    super(message);
    this.name = "ApiError";
    this.status = status;
    this.code = code;
  }
}

// FastAPI 自带的校验错误是 {"detail": [...]}，也汇总成一句可读的话
function describePayload(payload) {
  if (!payload || typeof payload !== "object") return "响应不是 JSON";
  if (typeof payload.detail === "string") return payload.detail;
  if (Array.isArray(payload.detail)) {
    return payload.detail.map((item) => `${(item.loc || []).join(".")}: ${item.msg}`).join("；");
  }
  try {
    return JSON.stringify(payload).slice(0, 500);
  } catch (err) {
    return String(payload);
  }
}

async function errorFromResponse(response) {
  let payload = null;
  try {
    payload = await response.json();
  } catch (err) {
    // 不是 JSON（例如网关返回的错误页），下面按状态码生成提示
  }
  const error = payload && payload.error;
  return new ApiError(
    response.status,
    error && error.code ? error.code : `http_${response.status}`,
    error && error.message ? error.message : describePayload(payload)
  );
}

async function api(path, { method = "GET", body } = {}) {
  const response = await fetch(`${API}${path}`, {
    method,
    headers: body === undefined ? {} : { "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  if (!response.ok) throw await errorFromResponse(response);
  return response.json();
}

// 用 fetch 流式读取 SSE：按空行切分事件，逐个交给 onEvent；onEvent 返回 false 表示不再读取
async function readSse(path, body, onEvent) {
  const response = await fetch(`${API}${path}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
  if (!response.ok) throw await errorFromResponse(response);
  if (!response.body || !response.body.getReader) {
    throw new ApiError(0, "unsupported", "当前浏览器不支持流式读取响应");
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder("utf-8");
  let buffer = "";
  let stopped = false;

  const dispatch = (frame) => {
    const data = frame
      .split("\n")
      .filter((line) => line.startsWith("data:"))
      .map((line) => line.slice(5).replace(/^ /, ""))
      .join("\n");
    if (!data) return;
    let event;
    try {
      event = JSON.parse(data);
    } catch (err) {
      event = { type: "error", code: "bad_event", message: `收到无法解析的事件：${data.slice(0, 200)}` };
    }
    if (onEvent(event) === false) stopped = true;
  };

  while (!stopped) {
    const { value, done } = await reader.read();
    if (done) break;
    // stream 模式：多字节的中文字符可能正好被切在两个数据块之间，不能各自独立解码
    buffer += decoder.decode(value, { stream: true });
    let index;
    while ((index = buffer.indexOf("\n\n")) !== -1 && !stopped) {
      dispatch(buffer.slice(0, index));
      buffer = buffer.slice(index + 2);
    }
  }
  if (stopped) {
    await reader.cancel();
    return;
  }
  buffer += decoder.decode();
  if (buffer.trim()) dispatch(buffer);
}

// ---------- 提示与按钮状态 ----------

function showNotice(kind, title, message = "") {
  const box = document.createElement("div");
  box.className = `alert alert-${kind}`;
  const head = document.createElement("div");
  head.className = "alert-title";
  head.textContent = title;
  const close = document.createElement("button");
  close.type = "button";
  close.className = "alert-close";
  close.setAttribute("aria-label", "关闭");
  close.textContent = "×";
  close.addEventListener("click", () => box.remove());
  head.appendChild(close);
  box.appendChild(head);
  if (message) {
    const body = document.createElement("div");
    body.className = "alert-body";
    body.textContent = message;
    box.appendChild(body);
  }
  $("notice-area").appendChild(box);
}

function clearNotices() {
  $("notice-area").innerHTML = "";
}

function errorMessage(err) {
  return err && err.message ? err.message : String(err);
}

// 失败必须让用户看到：读取响应里的 error.message，而不是静默
function showError(title, err) {
  const suffix = err instanceof ApiError ? `（HTTP ${err.status} · ${err.code}）` : "";
  showNotice("error", `${title}${suffix}`, errorMessage(err));
}

// 请求进行中：按钮禁用并改文案，结束后恢复
async function withBusy(button, busyText, action) {
  const label = button.textContent;
  button.disabled = true;
  button.textContent = busyText;
  try {
    return await action();
  } finally {
    button.disabled = false;
    button.textContent = label;
  }
}

// ---------- 顶部状态栏与左侧栏 ----------

function selectedModel() {
  return $("model-select").value || null;
}

function selectedModelInfo() {
  const name = selectedModel();
  return name && state.config ? state.config.models.find((item) => item.model === name) : undefined;
}

function renderMode(config) {
  const badge = $("mode-badge");
  badge.textContent = config.mock ? "离线 MOCK" : "在线 LIVE";
  badge.classList.toggle("badge-mock", config.mock);
  badge.classList.toggle("badge-live", !config.mock);

  const key = $("key-status");
  key.textContent = config.has_key ? "API Key 已配置" : "API Key 未配置";
  key.classList.toggle("badge-warn", !config.has_key);

  $("mode-desc").textContent = config.mock
    ? "所有场景返回固定的示例数据，不调用模型，不产生费用"
    : `真实调用模型 · ${config.provider} · ${config.base_url}`;
}

function modelLabel(item) {
  const priced = !isBlank(item.input) && !isBlank(item.output);
  const abilities = [item.vision ? "支持视觉" : "纯文本", THINKING_LABEL[item.thinking] || `思考:${item.thinking}`];
  return [
    item.model,
    priced ? `输入 ¥${item.input} / 输出 ¥${item.output}（元/百万 token）` : "价格未知",
    ...abilities,
    item.note || "",
  ]
    .filter(Boolean)
    .join(" · ");
}

function renderModelOptions(models) {
  const select = $("model-select");
  select.innerHTML = "";
  const routed = document.createElement("option");
  routed.value = "";
  routed.textContent = "按场景路由（默认）";
  select.appendChild(routed);
  // mock 模式下也照常列出全部模型，方便对照路由配置
  for (const item of models || []) {
    const option = document.createElement("option");
    option.value = item.model;
    option.textContent = modelLabel(item);
    select.appendChild(option);
  }
}

function renderModelHint(config) {
  const tiers = config.tiers || {};
  const lines = Object.entries(config.scenarios || {}).map(([scenario, tier]) => {
    const model = tiers[tier] ? `（${esc(tiers[tier])}）` : "（未配置模型）";
    return `<div><span class="mono">${esc(scenario)}</span> → ${esc(tier)} ${model}</div>`;
  });
  $("model-hint").innerHTML = `<div>默认路由（场景 → 档位 → 模型）：</div>${lines.join("")}`;
}

// 器械识别要带图，选了纯文本模型时提醒一句，而不是让用户对着报错猜
function updateVisionWarning() {
  const box = $("equip-model-warning");
  const model = selectedModelInfo();
  if (!model || model.vision) {
    box.hidden = true;
    return;
  }
  box.textContent = `所选模型 ${model.model} 不支持视觉，器械识别很可能失败。建议改选带“支持视觉”的模型，或用“按场景路由”。`;
  box.hidden = false;
}

async function loadConfig() {
  const config = await api("/config");
  state.config = config;
  renderMode(config);
  renderModelOptions(config.models);
  renderModelHint(config);
  updateVisionWarning();
}

// 用户档案：内容变更即保存到 localStorage，下次打开自动恢复；JSON 不合法时标红，并且发请求不带档案
function readContext() {
  const text = $("ctx-textarea").value.trim();
  if (!text) return { status: "empty", value: null };
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch (err) {
    return { status: "invalid", value: null, error: err.message };
  }
  if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) {
    return { status: "invalid", value: null, error: "必须是一个 JSON 对象" };
  }
  return { status: "valid", value: parsed };
}

function refreshContext() {
  const result = readContext();
  state.context = result.value;
  const input = $("ctx-textarea");
  const status = $("ctx-status");
  input.classList.toggle("is-invalid", result.status === "invalid");
  status.className = `hint ${result.status === "invalid" ? "hint-error" : result.status === "valid" ? "hint-ok" : ""}`;
  if (result.status === "valid") {
    status.textContent = `档案有效（${Object.keys(result.value).length} 个字段），会随每次请求发送`;
  } else if (result.status === "invalid") {
    status.textContent = `JSON 不合法，本次不会带档案：${result.error}`;
  } else {
    status.textContent = "未使用用户档案";
  }
}

function saveContext() {
  try {
    localStorage.setItem(STORAGE_KEY, $("ctx-textarea").value);
  } catch (err) {
    // 隐私模式等场景下 localStorage 不可写：不影响本次使用，只是刷新后不恢复
  }
}

async function loadSampleContext() {
  await withBusy($("ctx-load-sample"), "载入中…", async () => {
    try {
      const snapshot = await api("/sample-context");
      $("ctx-textarea").value = JSON.stringify(snapshot, null, 2);
      saveContext();
      refreshContext();
    } catch (err) {
      showError("载入示例档案失败", err);
    }
  });
}

function initContext() {
  const input = $("ctx-textarea");
  try {
    const saved = localStorage.getItem(STORAGE_KEY);
    if (saved) input.value = saved;
  } catch (err) {
    // 读不到就算了，按空档案处理
  }
  refreshContext();

  input.addEventListener("input", () => {
    saveContext();
    refreshContext();
  });
  $("ctx-clear").addEventListener("click", () => {
    input.value = "";
    saveContext();
    refreshContext();
  });
  $("ctx-load-sample").addEventListener("click", loadSampleContext);
  $("model-select").addEventListener("change", updateVisionWarning);
}

// 公共的请求体：档案（合法时才带）+ 模型覆盖（选了才带）
function basePayload() {
  const payload = {};
  if (state.context) payload.context = state.context;
  const model = selectedModel();
  if (model) payload.model = model;
  return payload;
}

// ---------- 标签页 ----------

function initTabs() {
  document.querySelectorAll(".tab-btn").forEach((button) => {
    button.addEventListener("click", () => activateTab(button.dataset.tab));
  });
}

function activateTab(name) {
  document.querySelectorAll(".tab-btn").forEach((button) => {
    const active = button.dataset.tab === name;
    button.classList.toggle("is-active", active);
    button.setAttribute("aria-selected", String(active));
  });
  document.querySelectorAll(".panel").forEach((panel) => {
    panel.hidden = panel.id !== `panel-${name}`;
  });
}

// ---------- 训练记录抽取 ----------

function matchBadge(match) {
  const status = (match && match.status) || "unknown";
  const highlight = status === "unknown" || status === "ambiguous" ? " badge-alert" : "";
  return `<span class="badge badge-match${highlight}" title="匹配分值 ${esc(match && match.score)}">${
    esc(MATCH_LABEL[status] || status)
  }</span>`;
}

function renderSession(session) {
  const date = session.date
    ? `${session.date}${session.date_text ? `（原话：${session.date_text}）` : ""}`
    : session.date_text
      ? `${session.date_text}（没有解析出日期）`
      : "—";
  return `<dl class="kv">${kv([
    ["日期", esc(date)],
    ["训练名称", esc(session.name || "—")],
    ["时长", isBlank(session.duration_min) ? "—" : `${esc(session.duration_min)} 分钟`],
    ["部位", esc((session.body_parts || []).join("、") || "—")],
    ["地点", esc(session.location || "—")],
    ["整体 RPE", isBlank(session.session_rpe) ? "—" : esc(session.session_rpe)],
  ])}</dl>`;
}

function setCell(set) {
  const parts = [];
  if (!isBlank(set.weight_kg)) parts.push(`${set.weight_kg} kg`);
  if (!isBlank(set.reps)) parts.push(`${set.reps} 次`);
  if (!isBlank(set.duration_sec)) parts.push(`${set.duration_sec} 秒`);
  if (!isBlank(set.distance_m)) parts.push(`${set.distance_m} m`);
  const type = SET_TYPE_LABEL[set.set_type] ? `<span class="tag">${esc(SET_TYPE_LABEL[set.set_type])}</span>` : "";
  const converted = set.unit_converted ? '<span class="tag" title="由磅换算而来">lb→kg</span>' : "";
  const rpe = isBlank(set.rpe) ? "" : `<div class="muted">RPE ${esc(set.rpe)}</div>`;
  const note = set.note ? `<div class="muted">${esc(set.note)}</div>` : "";
  return `<td><div class="set-cell"><div>${esc(parts.join(" × ") || "—")}${converted}${type}</div>${rpe}${note}</div></td>`;
}

function renderExerciseName(exercise) {
  const match = exercise.match || {};
  const renamed = exercise.name && exercise.name !== exercise.raw_name
    ? `<div class="muted">归一化为：${esc(exercise.name)}</div>`
    : "";
  const id = exercise.exercise_id ? `<div class="muted mono">${esc(exercise.exercise_id)}</div>` : "";
  const muscles = (exercise.muscles || []).length
    ? `<div>${exercise.muscles.map((muscle) => chip(muscle)).join("")}</div>`
    : "";
  // 有歧义时把候选列出来，方便判断归一化是不是选错了
  const candidates = match.status === "ambiguous" && (match.candidates || []).length
    ? `<div class="muted">候选：${match.candidates.map((candidate) => chip(candidate.name, true)).join("")}</div>`
    : "";
  const caution = exercise.caution ? `<div class="alert alert-warning alert-inline">${esc(exercise.caution)}</div>` : "";
  return `<div class="exercise-name"><div><strong>${esc(exercise.raw_name)}</strong> ${matchBadge(match)}</div>${renamed}${id}${muscles}${candidates}${caution}</div>`;
}

// 动作 × 组数的表格：行是动作，列是第几组
function renderExerciseTable(exercises) {
  if (!exercises.length) return '<p class="muted">没有识别到动作</p>';
  const setCount = Math.max(...exercises.map((exercise) => (exercise.sets || []).length));
  const head = ["#", "动作", ...Array.from({ length: setCount }, (_, index) => `第 ${index + 1} 组`), "备注"];
  const rows = exercises.map((exercise, index) => {
    const sets = exercise.sets || [];
    const cells = Array.from({ length: setCount }, (_, position) =>
      sets[position] ? setCell(sets[position]) : '<td class="cell-empty">—</td>'
    );
    return `<tr><td>${index + 1}</td><td class="wrap exercise-cell">${renderExerciseName(exercise)}</td>${cells.join("")}<td class="wrap">${esc(exercise.note || "")}</td></tr>`;
  });
  return `<div class="table-wrap"><table class="data-table"><thead><tr>${head.map((title) => `<th>${esc(title)}</th>`).join("")}</tr></thead><tbody>${rows.join("")}</tbody></table></div>`;
}

function renderFeedback(feedback) {
  const items = [];
  for (const soreness of feedback.soreness || []) {
    const detail = [soreness.area, soreness.severity ? `${soreness.severity}/5` : "", soreness.note || ""]
      .filter(Boolean)
      .join(" ");
    items.push(["酸痛", esc(detail)]);
  }
  if (!isBlank(feedback.sleep_hours)) {
    items.push(["睡眠", esc(`${feedback.sleep_hours} 小时${isBlank(feedback.sleep_quality) ? "" : `（质量 ${feedback.sleep_quality}/5）`}`)]);
  }
  if (!isBlank(feedback.energy)) items.push(["精力", esc(`${feedback.energy}/5`)]);
  if (feedback.notes) items.push(["备注", esc(feedback.notes)]);
  return items.length ? `<dl class="kv">${kv(items)}</dl>` : '<p class="muted">没有记录身体反馈</p>';
}

function renderExtraction(data) {
  return [
    section("会话信息", renderSession(data.session || {})),
    section("动作与组数", renderExerciseTable(data.exercises || [])),
    section("身体反馈", renderFeedback(data.feedback || {})),
    section("提示", listBlock(data.warnings, "没有提示", "list-warnings")),
    section("需要你确认", listBlock(data.unresolved, "没有需要确认的内容", "list-unresolved"), "section-unresolved"),
    rawJson(data),
  ].join("");
}

async function runExtract() {
  const text = $("extract-text").value.trim();
  if (!text) {
    showNotice("warning", "请先输入训练记录");
    return;
  }
  const result = $("extract-result");
  const date = $("extract-date").value;
  result.innerHTML = "";
  clearNotices();

  await withBusy($("extract-run"), "抽取中…", async () => {
    try {
      const payload = { ...basePayload(), text, today: date || undefined };
      const body = await api("/run/training_extraction", { method: "POST", body: payload });
      result.innerHTML = renderExtraction(body.data);
      renderCalls(body.meta, "training_extraction");
    } catch (err) {
      showError("训练抽取失败", err);
    } finally {
      refreshLogTables();
    }
  });
}

function initExtract() {
  const select = $("extract-sample");
  for (const [index, sample] of EXTRACT_SAMPLES.entries()) {
    const option = document.createElement("option");
    option.value = String(index);
    option.textContent = sample.label;
    select.appendChild(option);
  }
  select.addEventListener("change", () => {
    if (select.value) $("extract-text").value = EXTRACT_SAMPLES[Number(select.value)].text;
    select.value = ""; // 复位，同一条示例可以反复选
  });
  $("extract-date").value = todayLocal();
  $("extract-run").addEventListener("click", runExtract);
}

// ---------- 器械识别 ----------

function blobToDataUrl(blob) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result);
    reader.onerror = () => reject(new Error("读取图片失败"));
    reader.readAsDataURL(blob);
  });
}

// 上传前在浏览器里压缩：最长边 ≤ maxSide，JPEG 质量 quality。只发 base64，不发原图
function compressImage(file, maxSide = 1280, quality = 0.85) {
  return new Promise((resolve, reject) => {
    const url = URL.createObjectURL(file);
    const image = new Image();
    image.onload = async () => {
      URL.revokeObjectURL(url);
      try {
        const scale = Math.min(1, maxSide / Math.max(image.width, image.height));
        const canvas = document.createElement("canvas");
        canvas.width = Math.max(1, Math.round(image.width * scale));
        canvas.height = Math.max(1, Math.round(image.height * scale));
        const context = canvas.getContext("2d");
        // JPEG 没有透明通道，透明区域填白而不是变成黑色
        context.fillStyle = "#fff";
        context.fillRect(0, 0, canvas.width, canvas.height);
        context.drawImage(image, 0, 0, canvas.width, canvas.height);
        const blob = await new Promise((done) => canvas.toBlob(done, "image/jpeg", quality));
        if (!blob) throw new Error("浏览器无法把图片编码成 JPEG");
        const dataUrl = await blobToDataUrl(blob);
        resolve({
          base64: dataUrl.slice(dataUrl.indexOf(",") + 1),
          dataUrl,
          width: canvas.width,
          height: canvas.height,
          bytes: blob.size,
          origWidth: image.width,
          origHeight: image.height,
        });
      } catch (err) {
        reject(err);
      }
    };
    image.onerror = () => {
      URL.revokeObjectURL(url);
      reject(new Error("浏览器无法解码这张图片，请换一张 JPG / PNG / WebP"));
    };
    image.src = url;
  });
}

function clearImage() {
  equip.base64 = null;
  $("equip-preview").hidden = true;
  $("equip-preview").removeAttribute("src");
  $("equip-file-info").textContent = "还没有选择图片";
}

async function handleImage(file) {
  const input = $("equip-file");
  if (file && !file.type.startsWith("image/")) {
    showNotice("warning", "不支持的文件", "请选择图片文件");
    return;
  }
  if (!file) return;

  try {
    const compressed = await compressImage(file);
    equip.base64 = compressed.base64;
    const preview = $("equip-preview");
    preview.src = compressed.dataUrl;
    preview.hidden = false;
    $("equip-file-info").textContent = `${file.name}：${compressed.origWidth}×${compressed.origHeight}（${fmtBytes(file.size)}）→ 压缩后 ${compressed.width}×${compressed.height}（${fmtBytes(compressed.bytes)}）`;
  } catch (err) {
    clearImage();
    showError("图片处理失败", err);
  } finally {
    input.value = ""; // 清掉选择，同一张图重选时也会触发 change
  }
}

function confidenceBar(value) {
  const pct = Math.round(Math.max(0, Math.min(1, Number(value) || 0)) * 100);
  const level = pct < 50 ? "meter-low" : pct < 75 ? "meter-mid" : "";
  return `<div class="meter" title="把握度 ${pct}%"><div class="meter-fill ${level}" style="width:${pct}%"></div></div>`;
}

function renderEquipmentIdentity(data) {
  const identification = data.identification || {};
  const match = data.match || {};
  const unidentified = data.source === "unknown";
  const known = data.source === "knowledge_base";
  const sourceBadge = unidentified
    ? '<span class="badge badge-warn">未识别</span>'
    : known
      ? '<span class="badge badge-ok">知识库</span>'
      : '<span class="badge badge-alert">仅模型 · 未经核对</span>';
  const renamed = identification.name && identification.name !== data.canonical_name
    ? `「${esc(identification.name)}」${known ? "，已对应到上面的知识库条目" : ""}`
    : "—";
  const candidates = (identification.candidates || []).length
    ? `<h4>候选</h4><ul class="list candidates">${identification.candidates.map((candidate) => `<li><span>${esc(candidate.name)}</span>${confidenceBar(candidate.confidence)}<span class="muted">${esc(percent(candidate.confidence))}</span></li>`).join("")}</ul>`
    : "";
  return `<dl class="kv">${kv([
    ["名称", `<strong>${esc(data.canonical_name || identification.name || "—")}</strong> ${sourceBadge} ${matchBadge(match)}`],
    ["模型识别名称", renamed],
    ["识别把握度", `<div class="meter-row">${confidenceBar(identification.confidence)}<span>${esc(percent(identification.confidence))}</span></div>`],
    ["器械 ID", data.equipment_id ? `<span class="mono">${esc(data.equipment_id)}</span>` : unidentified ? "—" : "未收录"],
    ["分类", esc(data.category || identification.category || "—")],
    ["画面中可见的结构", esc((identification.visible_parts || []).join("、") || "—")],
    ["模型描述", esc(identification.description || "—")],
  ])}</dl>${candidates}`;
}

function renderGuide(guide, targetMuscles, source) {
  if (source === "unknown") {
    return '<p class="muted">没认出器械，所以没有使用资料。</p>';
  }
  if (!guide) {
    return alertHtml("warning", "知识库未收录", "这件器械没有知识库资料，页面上的使用建议都来自模型，未经核对。");
  }
  const errors = guide.common_errors || [];
  const errorTable = errors.length
    ? `<div class="table-wrap"><table class="data-table"><thead><tr><th>常见错误</th><th>矫正方法</th><th>短期风险</th><th>长期风险</th></tr></thead><tbody>${
      errors.map((item) => `<tr><td class="wrap">${esc(item.error)}</td><td class="wrap">${esc(item.fix)}</td><td class="wrap">${esc(item.short_term_risk || "—")}</td><td class="wrap">${esc(item.long_term_risk || "—")}</td></tr>`).join("")
    }</tbody></table></div>`
    : '<p class="muted">没有记录常见错误</p>';
  const alternatives = (guide.alternatives || []).length
    ? `<ul class="list">${guide.alternatives.map((item) => `<li><strong>${esc(item.name)}</strong>${item.reason ? `：${esc(item.reason)}` : ""}</li>`).join("")}</ul>`
    : '<p class="muted">没有替代方案</p>';
  const variations = guide.variations || {};
  const variationItems = [["easier", "降阶"], ["harder", "进阶"]]
    .filter(([key]) => variations[key])
    .map(([key, label]) => `<li><strong>${label}</strong>：${esc(variations[key])}</li>`)
    .join("");
  return [
    `<dl class="kv">${kv([["目标肌群", esc((targetMuscles || []).join("、") || "—")], ["呼吸", esc(guide.breathing || "—")]])}</dl>`,
    `<h4>体位摆放</h4>${orderedList(guide.setup)}`,
    `<h4>动作流程</h4>${orderedList(guide.steps)}`,
    `<h4>常见错误</h4>${errorTable}`,
    `<h4>替代方案</h4>${alternatives}`,
    `<h4>难度变式</h4>${variationItems ? `<ul class="list">${variationItems}</ul>` : '<p class="muted">—</p>'}`,
  ].join("");
}

function personalizationBlock(title, items, className = "") {
  if (!items || !items.length) return "";
  return `<h4>${esc(title)}</h4><ul class="list ${className}">${items.map((item) => `<li>${esc(item)}</li>`).join("")}</ul>`;
}

function renderPersonalization(personalization) {
  if (!personalization) return '<p class="muted">没有做个性化（这次请求没有带用户档案）</p>';
  // suitable 为 false 时要一眼看到：这是安全相关的结论
  const warning = personalization.suitable === false
    ? alertHtml("danger", "以你目前的伤病情况，不适合使用这件器械", "请先看下面的调整建议和注意事项，或换成替代方案。")
    : "";
  return warning + [
    personalizationBlock("个性化建议", personalization.personal_notes),
    personalizationBlock("针对你的调整", personalization.modifications),
    personalizationBlock("需要立即停止并注意的情况", personalization.cautions, "list-caution"),
  ].join("");
}

function renderEquipment(data) {
  // 没认出器械时没有使用资料，也不该有个性化提示
  const unidentified = data.source === "unknown";
  return [
    section("识别结果", renderEquipmentIdentity(data)),
    section("使用资料", renderGuide(data.guide, data.target_muscles, data.source)),
    unidentified ? "" : section("个性化提示", renderPersonalization(data.personalization)),
    section("提示", listBlock(data.warnings, "没有提示", "list-warnings")),
    rawJson(data),
  ].join("");
}

async function runEquipment() {
  if (!equip.base64) {
    showNotice("warning", "请先选择一张器械图片");
    $("equip-dropzone").focus();
    return;
  }
  const hint = $("equip-hint").value.trim();
  const result = $("equip-result");
  result.innerHTML = "";
  clearNotices();

  await withBusy($("equip-run"), "识别中…", async () => {
    try {
      const payload = {
        ...basePayload(),
        image_base64: equip.base64,
        mime: "image/jpeg", // 浏览器里已经统一压成 JPEG
        user_hint: hint || null,
      };
      const body = await api("/run/equipment_recognition", { method: "POST", body: payload });
      result.innerHTML = renderEquipment(body.data);
      renderCalls(body.meta, "equipment_recognition");
    } catch (err) {
      showError("器械识别失败", err);
    } finally {
      refreshLogTables();
    }
  });
}

function initEquipment() {
  const dropzone = $("equip-dropzone");
  const fileInput = $("equip-file");
  dropzone.addEventListener("click", () => fileInput.click());
  dropzone.addEventListener("keydown", (event) => {
    if (event.key === "Enter" || event.key === " ") {
      event.preventDefault();
      fileInput.click();
    }
  });
  fileInput.addEventListener("change", () => handleImage(fileInput.files[0]));
  dropzone.addEventListener("dragover", (event) => {
    event.preventDefault();
    dropzone.classList.add("is-dragover");
  });
  dropzone.addEventListener("dragleave", () => dropzone.classList.remove("is-dragover"));
  dropzone.addEventListener("drop", (event) => {
    event.preventDefault();
    dropzone.classList.remove("is-dragover");
    handleImage(event.dataTransfer.files[0]);
  });
  // 拖到放置区外面时不要让浏览器直接打开图片，否则页面状态全丢
  document.addEventListener("dragover", (event) => event.preventDefault());
  document.addEventListener("drop", (event) => event.preventDefault());
  $("equip-run").addEventListener("click", runEquipment);
}

// ---------- 私教对话 ----------

function scrollChat() {
  const list = $("chat-messages");
  list.scrollTop = list.scrollHeight;
}

// 对话列表里的占位说明只在没有任何消息时显示
function dropChatPlaceholder() {
  const empty = $("chat-messages").querySelector(".chat-empty");
  if (empty) empty.remove();
}

function appendMessage(role, text) {
  dropChatPlaceholder();
  const box = document.createElement("div");
  box.className = `msg msg-${role}`;
  const who = document.createElement("div");
  who.className = "msg-who";
  who.textContent = role === "user" ? "我" : "教练";
  const body = document.createElement("div");
  body.className = "msg-body";
  body.textContent = text;
  box.append(who, body);
  $("chat-messages").appendChild(box);
  scrollChat();
  return { box, body };
}

// 正在流式输出的那条回复：逐字追加，并允许往上加提示条、往下加 meta
function beginAssistantReply() {
  const reply = appendMessage("assistant", "");
  reply.text = "";
  reply.failed = false;
  reply.body.classList.add("is-pending");

  reply.append = (text) => {
    reply.body.classList.remove("is-pending");
    reply.text += text;
    reply.body.textContent = reply.text;
    scrollChat();
  };
  reply.addAdvisories = (advisories) => {
    for (const text of advisories) {
      const bar = document.createElement("div");
      bar.className = "alert alert-danger chat-advisory";
      bar.textContent = text;
      reply.box.prepend(bar);
    }
  };
  reply.addFooter = (html) => {
    const footer = document.createElement("div");
    footer.className = "msg-meta";
    footer.innerHTML = html;
    reply.box.appendChild(footer);
    scrollChat();
  };
  reply.fail = (code, message) => {
    reply.failed = true;
    reply.body.classList.remove("is-pending");
    if (!reply.text) reply.body.hidden = true;
    const box = document.createElement("div");
    box.className = "alert alert-danger";
    box.textContent = `回复失败${code ? `（${code}）` : ""}：${message}`;
    reply.box.appendChild(box);
    scrollChat();
  };
  return reply;
}

function renderChatMeta(event) {
  const flags = event.safety_flags || [];
  const painAreas = event.new_pain_areas || [];
  const summaryState = event.summary_updated ? "已更新" : "未更新";
  const summary = event.summary
    ? `<details><summary>查看摘要（${summaryState}）</summary><pre>${esc(event.summary)}</pre></details>`
    : `<span class="muted">对话摘要：${summaryState}</span>`;
  return [
    `<div><span class="meta-label">安全标记</span>${flags.length ? flags.map((flag) => chip(flag, true)).join("") : '<span class="muted">无</span>'}</div>`,
    painAreas.length
      ? `<div><span class="meta-label">新提到的疼痛部位</span>${painAreas.map((area) => chip(area, true)).join("")}<span class="muted">档案里没有记录，建议更新档案</span></div>`
      : "",
    event.disclaimer ? `<div class="meta-disclaimer">${esc(event.disclaimer)}</div>` : "",
    `<div><span class="meta-label">滚动摘要</span>${summary}</div>`,
  ].join("");
}

function setChatBusy(busy) {
  chat.busy = busy;
  $("chat-send").disabled = busy;
  $("chat-send").textContent = busy ? "回复中…" : "发送";
  $("chat-clear").disabled = busy;
}

function clearChat() {
  if (chat.busy) return;
  chat.messages = [];
  chat.summary = null;
  $("chat-messages").innerHTML =
    '<div class="chat-empty">对话已清空。开始新的一轮：会带上左侧的用户档案。</div>';
}

async function sendChat() {
  if (chat.busy) return;
  const input = $("chat-input");
  const text = input.value.trim();
  if (!text) return;

  clearNotices();
  const userMessage = { role: "user", content: text };
  chat.messages.push(userMessage);
  const userBubble = appendMessage("user", text);
  input.value = "";
  const reply = beginAssistantReply();

  const payload = {
    ...basePayload(),
    // 全部历史都发给后端；只取最近若干条是场景自己的事
    messages: chat.messages.map((message) => ({ role: message.role, content: message.content })),
    summary: chat.summary, // 上一次 meta 给的滚动摘要，原样回传
  };

  setChatBusy(true);
  let completed = false;
  try {
    await readSse("/coach-chat/stream", payload, (event) => {
      switch (event.type) {
        case "start":
          // 警示症状的就医提醒必须先于回复内容出现
          if ((event.advisories || []).length) reply.addAdvisories(event.advisories);
          return true;
        case "delta":
          reply.append(event.text || "");
          return true;
        case "meta":
          completed = true;
          chat.summary = isBlank(event.summary) ? null : event.summary;
          reply.addFooter(renderChatMeta(event));
          renderCalls(event, "coach_chat");
          return true;
        case "error":
          reply.fail(event.code, event.message);
          return false; // 约定：出错时以 error 事件结束
        default:
          return true;
      }
    });
  } catch (err) {
    reply.fail(err.code, errorMessage(err));
  } finally {
    setChatBusy(false);
  }

  if (completed) {
    chat.messages.push({ role: "assistant", content: reply.text });
  } else {
    // 既没有 meta 也没有 error 事件就结束了（连接被掐断）：不能让气泡一直停在“…”
    if (!reply.failed) reply.fail("incomplete", "连接中断：没有收到完整的回复");
    // 这一轮没有完成：从历史里拿掉这条消息，原文放回输入框，改一下就能重发
    const last = chat.messages.length - 1;
    if (chat.messages[last] === userMessage) chat.messages.pop();
    userBubble.box.classList.add("msg-failed");
    if (!input.value) input.value = text;
  }
  refreshLogTables();
}

function initChat() {
  $("chat-send").addEventListener("click", sendChat);
  $("chat-clear").addEventListener("click", clearChat);
  $("chat-input").addEventListener("keydown", (event) => {
    // 中文输入法选词时的 Enter 不是发送：isComposing 为真（个别浏览器用 keyCode 229）
    if (event.key !== "Enter" || event.shiftKey || event.isComposing || event.keyCode === 229) return;
    event.preventDefault();
    sendChat();
  });
}

// ---------- 本次调用 / 最近调用 / 用量统计 ----------

function renderCall(call) {
  const ok = call.status === "ok";
  return `<details class="call${ok ? "" : " call-error"}">
    <summary>
      <span class="call-step">${esc(call.step || "—")}</span>
      <span class="call-model">${esc(call.model || "—")}</span>
      <span class="chip">${esc(call.tier || "—")}</span>
      ${call.prompt_version ? `<span class="chip">${esc(call.prompt_version)}</span>` : ""}
      <span class="call-metric">尝试 ${esc(isBlank(call.attempt) ? "—" : call.attempt)}</span>
      <span class="status ${ok ? "status-ok" : "status-error"}">${ok ? "成功" : "失败"}</span>
      <span class="call-metric">${esc(fmtLatency(call.latency_ms))}</span>
      <span class="call-metric">token ${esc(tokenPair(call))}</span>
      <span class="call-metric">费用 ${esc(fmtCost(call.cost_yuan))}</span>
    </summary>
    <div class="call-detail">
      ${call.error ? alertHtml("danger", "调用出错", call.error) : ""}
      <h4>Prompt</h4>
      <pre>${esc(isBlank(call.prompt) ? "（没有记录）" : call.prompt)}</pre>
      <h4>模型原始输出</h4>
      <pre>${esc(isBlank(call.output) ? "（没有记录）" : call.output)}</pre>
    </div>
  </details>`;
}

// meta 是 run 接口返回的 RunMeta，或对话流里的 meta 事件（后者没有 scenario 字段）
function renderCalls(meta, scenario) {
  const head = $("calls-meta");
  const list = $("calls-list");
  if (!meta) {
    head.innerHTML = "";
    list.innerHTML = '<p class="hint">运行任意场景后，这里显示每次模型调用的 Prompt 与原始输出。</p>';
    return;
  }
  head.innerHTML = `<dl class="kv">${kv([
    ["request_id", `<span class="mono">${esc(meta.request_id || "—")}</span>`],
    ["场景", esc(meta.scenario || scenario || "—")],
    ["模型", esc(meta.model || "—")],
    ["供应商", esc(meta.provider || "—")],
    ["Prompt 版本", esc(meta.prompt_version || "—")],
  ])}</dl>${(meta.safety_flags || []).length ? `<div>安全标记：${meta.safety_flags.map((flag) => chip(flag, true)).join("")}</div>` : ""}${
    (meta.advisories || []).length ? alertHtml("danger", "就医提醒", meta.advisories.join("\n")) : ""
  }`;
  const calls = meta.calls || [];
  list.innerHTML = calls.length ? calls.map(renderCall).join("") : '<p class="hint">这次执行没有模型调用。</p>';
}

function renderRecent(calls) {
  $("recent-tbody").innerHTML =
    (calls || []).map((call) => `<tr class="${call.status === "ok" ? "" : "row-error"}">
      <td>${esc(fmtTime(call.ts))}</td>
      <td class="mono">${esc(call.request_id || "—")}</td>
      <td>${esc(call.scenario || "—")}</td>
      <td>${esc(call.step || "—")}</td>
      <td>${esc(call.model || "—")}</td>
      <td><span class="status ${call.status === "ok" ? "status-ok" : "status-error"}">${esc(call.status)}</span></td>
      <td>${esc(fmtLatency(call.latency_ms))}</td>
      <td>${esc(tokenPair(call))}</td>
      <td>${esc(fmtCost(call.cost_yuan))}</td>
    </tr>`).join("") || '<tr><td colspan="9" class="cell-empty">还没有调用记录</td></tr>';
}

function renderStats(rows) {
  $("stats-tbody").innerHTML =
    (rows || []).map((row) => `<tr>
      <td>${esc(row.scenario)}</td>
      <td>${esc(row.model || "—")}</td>
      <td>${esc(row.calls)}</td>
      <td>${esc(row.ok_calls)}</td>
      <td>${isBlank(row.avg_latency_ms) ? "—" : `${esc(Math.round(row.avg_latency_ms))} ms`}</td>
      <td>${esc(isBlank(row.prompt_tokens) ? "—" : row.prompt_tokens)}</td>
      <td>${esc(isBlank(row.completion_tokens) ? "—" : row.completion_tokens)}</td>
      <td>${esc(fmtCost(row.cost_yuan))}</td>
    </tr>`).join("") || '<tr><td colspan="8" class="cell-empty">这段时间没有调用</td></tr>';
}

// 每次运行后刷新；连续触发时排队执行，避免先发出的旧结果覆盖后发出的新结果
let logRefresh = Promise.resolve();

function refreshLogTables() {
  logRefresh = logRefresh
    .then(async () => {
      const [recent, stats] = await Promise.all([
        api("/recent-calls?limit=50"),
        api(`/stats?days=${$("stats-days").value}`),
      ]);
      renderRecent(recent.calls);
      renderStats(stats.stats);
    })
    .catch((err) => showError("读取调用日志失败", err));
  return logRefresh;
}

// ---------- 启动 ----------

async function init() {
  initTabs();
  initContext();
  initExtract();
  initEquipment();
  initChat();
  $("recent-refresh").addEventListener("click", refreshLogTables);
  $("stats-days").addEventListener("change", refreshLogTables);

  try {
    await loadConfig();
  } catch (err) {
    showError("读取调试台配置失败", err);
  }
  refreshLogTables();
}

init().catch((err) => showError("页面初始化失败", err));
