/* DeskLink 控制台 · 设置页逻辑（任务 29）
 *
 * 只做设置 tab：读取 /api/config、行内校验、保存 /api/config、按需重启。
 * 颜色不出现在这个文件里；视觉全部看 settings.css。
 *
 * 两个由使用者拍板的开关放在下面：
 *   COPY_GENERATED_TOKEN    已拍板：点「随机生成」后顺带复制到剪贴板
 *   AUTO_RESTART_AFTER_SAVE 已拍板：不自动重启，由用户点「立即重启服务」
 */
"use strict";

(function () {
  var TAB_SETTINGS = "settings";
  var TAB_PANEL = "panel";
  var LEAVE_CONFIRM = "有未保存的修改，确定离开设置吗？未保存的修改会丢失。";
  var RELOAD_CONFIRM = "确定重新读取 config.json 吗？未保存的修改会丢失。";

  // 使用者拍板（2026-11-17）：「随机生成」后自动复制；保存后不自动重启。
  var COPY_GENERATED_TOKEN = true;
  var AUTO_RESTART_AFTER_SAVE = false;

  // 表单默认值必须与 pc_agent/config.py 的默认值一致
  var DEFAULT_STATE = {
    token: "",
    port: "8765",
    pcName: "",
    logLevel: "INFO",
    debugEnabled: false,
    debugInterval: "1500",
    abEnabled: false,
    abHost: "127.0.0.1",
    abPort: "82",
    abUsername: "MSIAfterburner",
    abPassword: ""
  };

  var els = null;
  var baseline = null;
  var dirty = false;
  var loaded = false;
  var configLoading = false;
  var saving = false;
  var restarting = false;
  var restartPending = false;
  var fragmentPromise = null;
  var lastTab = "panel";
  var tabEventSeen = false;
  var noteTimer = 0;
  var savedAtText = "";

  // ---------- 1. 小工具 ----------

  function byId(id) {
    return document.getElementById(id);
  }

  function isPlainObject(value) {
    return !!value && typeof value === "object" && !Array.isArray(value);
  }

  function asText(value, fallback) {
    return typeof value === "string" ? value : fallback;
  }

  // 把数字字段转成输入框里的文本；坏值转成空串，让行内校验去拦，绝不显示 NaN
  function numberText(value, fallback) {
    if (typeof value === "number" && isFinite(value) && Math.floor(value) === value) {
      return String(value);
    }
    if (typeof value === "string" && value.trim() !== "") {
      return value.trim();
    }
    return String(fallback);
  }

  function timeText() {
    var now = new Date();
    function pad(number) {
      return number < 10 ? "0" + number : String(number);
    }
    return pad(now.getHours()) + ":" + pad(now.getMinutes()) + ":" + pad(now.getSeconds());
  }

  function makeMessageError(message) {
    var text = typeof message === "string" && message.trim() !== "" ? message : "操作失败，请稍后重试。";
    var error = new Error(text);
    // status 是数字表示这条消息来自我们自己的中文文案；网络错误没有这个字段
    error.status = 0;
    return error;
  }

  // 只把可信的中文后端消息显示出来；浏览器原生的英文网络错误统一换成中文
  function errorText(error) {
    var fallback = "无法连接控制台接口，请确认控制台仍在运行，然后重试。";
    var message = "";
    if (error && typeof error.status === "number" && typeof error.message === "string") {
      message = error.message.trim();
    } else if (error && error.payload && typeof error.payload.message === "string") {
      message = error.payload.message.trim();
    }
    if (message === "") {
      return fallback;
    }
    if (message === "undefined" || message.indexOf("NaN") !== -1) {
      return fallback;
    }
    if (/^(Failed to fetch|NetworkError|TypeError|Load failed)/i.test(message)) {
      return fallback;
    }
    return message;
  }

  function isBusy() {
    return configLoading || saving || restarting;
  }

  function currentTab() {
    var panel = document.getElementById("tab-settings");
    return panel && !panel.hidden ? TAB_SETTINGS : TAB_PANEL;
  }

  // ---------- 2. 表单状态 ----------

  function defaultState() {
    return {
      token: DEFAULT_STATE.token,
      port: DEFAULT_STATE.port,
      pcName: DEFAULT_STATE.pcName,
      logLevel: DEFAULT_STATE.logLevel,
      debugEnabled: DEFAULT_STATE.debugEnabled,
      debugInterval: DEFAULT_STATE.debugInterval,
      abEnabled: DEFAULT_STATE.abEnabled,
      abHost: DEFAULT_STATE.abHost,
      abPort: DEFAULT_STATE.abPort,
      abUsername: DEFAULT_STATE.abUsername,
      abPassword: DEFAULT_STATE.abPassword
    };
  }

  function stateFromConfig(raw) {
    var root = isPlainObject(raw) ? raw : {};
    var debugRaw = isPlainObject(root.debug) ? root.debug : {};
    var collectorsRaw = isPlainObject(root.collectors) ? root.collectors : {};
    var abRaw = isPlainObject(collectorsRaw.afterburner) ? collectorsRaw.afterburner : {};

    var logLevel = asText(root.logLevel, "INFO").trim().toUpperCase();
    if (logLevel === "") {
      logLevel = "INFO";
    }

    return {
      token: asText(root.token, DEFAULT_STATE.token),
      port: numberText(root.port, Number(DEFAULT_STATE.port)),
      pcName: asText(root.pcName, DEFAULT_STATE.pcName),
      logLevel: logLevel,
      debugEnabled: debugRaw.enabled === true,
      // 注意：JSON 里的键是 mockPerfIntervalMs（config.py 的数据类属性才叫 mock_perf_interval_ms）
      debugInterval: numberText(debugRaw.mockPerfIntervalMs, Number(DEFAULT_STATE.debugInterval)),
      abEnabled: abRaw.enabled === true,
      abHost: asText(abRaw.host, DEFAULT_STATE.abHost),
      abPort: numberText(abRaw.port, Number(DEFAULT_STATE.abPort)),
      abUsername: asText(abRaw.username, DEFAULT_STATE.abUsername),
      abPassword: asText(abRaw.password, DEFAULT_STATE.abPassword)
    };
  }

  function readState() {
    return {
      token: els.token.value === null ? "" : String(els.token.value),
      port: els.port.value === null ? "" : String(els.port.value),
      pcName: els.pcName.value === null ? "" : String(els.pcName.value),
      logLevel: els.logLevel.value === null ? "" : String(els.logLevel.value),
      debugEnabled: els.debugEnabled.checked === true,
      debugInterval: els.debugInterval.value === null ? "" : String(els.debugInterval.value),
      abEnabled: els.abEnabled.checked === true,
      abHost: els.abHost.value === null ? "" : String(els.abHost.value),
      abPort: els.abPort.value === null ? "" : String(els.abPort.value),
      abUsername: els.abUsername.value === null ? "" : String(els.abUsername.value),
      abPassword: els.abPassword.value === null ? "" : String(els.abPassword.value)
    };
  }

  function statesEqual(left, right) {
    if (!left || !right) {
      return false;
    }
    var keys = Object.keys(DEFAULT_STATE);
    for (var i = 0; i < keys.length; i += 1) {
      if (left[keys[i]] !== right[keys[i]]) {
        return false;
      }
    }
    return true;
  }

  function removeDynamicLogLevelOptions() {
    var options = els.logLevel.querySelectorAll("option[data-dynamic-option='true']");
    for (var i = options.length - 1; i >= 0; i -= 1) {
      options[i].parentNode.removeChild(options[i]);
    }
  }

  function setLogLevelValue(value) {
    removeDynamicLogLevelOptions();
    var wanted = typeof value === "string" && value !== "" ? value : "INFO";
    var exists = false;
    var options = els.logLevel.options;
    for (var i = 0; i < options.length; i += 1) {
      if (options[i].value === wanted) {
        exists = true;
        break;
      }
    }
    // 正常情况下只有需求里的四档；如果磁盘上已经是 WARN / CRITICAL，就补一个当前值，
    // 不允许在用户不知情的情况下把配置改成别的级别。
    if (!exists) {
      var option = document.createElement("option");
      option.value = wanted;
      option.textContent = wanted + "（当前配置）";
      option.setAttribute("data-dynamic-option", "true");
      els.logLevel.appendChild(option);
    }
    els.logLevel.value = wanted;
    if (els.logLevel.value !== wanted) {
      els.logLevel.value = "INFO";
    }
  }

  function applyState(state) {
    if (!els || !state) {
      return;
    }
    els.token.value = state.token;
    els.port.value = state.port;
    els.pcName.value = state.pcName;
    setLogLevelValue(state.logLevel);
    els.debugEnabled.checked = state.debugEnabled === true;
    els.debugInterval.value = state.debugInterval;
    els.abEnabled.checked = state.abEnabled === true;
    els.abHost.value = state.abHost;
    els.abPort.value = state.abPort;
    els.abUsername.value = state.abUsername;
    els.abPassword.value = state.abPassword;
    updateDependentUI();
  }

  // ---------- 3. 页面片段加载与元素收集 ----------

  function injectStylesheet() {
    if (document.querySelector("link[data-settings-style='true']")) {
      return;
    }
    var link = document.createElement("link");
    link.rel = "stylesheet";
    link.href = "/ui/settings.css";
    link.setAttribute("data-settings-style", "true");
    document.head.appendChild(link);
  }

  function collectElements() {
    var map = {
      page: byId("settings-page"),
      banner: byId("settings-banner"),
      bannerText: byId("settings-banner-text"),
      bannerClose: byId("settings-banner-close"),
      restartBtn: byId("settings-restart"),
      form: byId("settings-form"),
      loadState: byId("settings-load-state"),
      token: byId("config-token"),
      tokenReveal: byId("token-reveal"),
      tokenRandom: byId("token-random"),
      tokenNote: byId("token-note"),
      tokenError: byId("token-error"),
      port: byId("config-port"),
      portCurrent: byId("port-current"),
      portError: byId("port-error"),
      pcName: byId("config-pc-name"),
      logLevel: byId("config-log-level"),
      logLevelError: byId("log-level-error"),
      debugEnabled: byId("config-debug-enabled"),
      debugEnabledText: byId("debug-enabled-text"),
      debugInterval: byId("config-debug-interval"),
      debugLock: byId("debug-lock"),
      debugIntervalError: byId("debug-interval-error"),
      abEnabled: byId("config-ab-enabled"),
      abEnabledText: byId("ab-enabled-text"),
      abLock: byId("ab-lock"),
      abHost: byId("config-ab-host"),
      abHostError: byId("ab-host-error"),
      abPort: byId("config-ab-port"),
      abPortError: byId("ab-port-error"),
      abUsername: byId("config-ab-username"),
      abPassword: byId("config-ab-password"),
      saveState: byId("save-state"),
      reloadBtn: byId("settings-reload"),
      saveBtn: byId("settings-save")
    };
    var required = [
      "page", "banner", "bannerText", "bannerClose", "restartBtn", "form", "loadState",
      "token", "tokenReveal", "tokenRandom", "tokenNote", "tokenError",
      "port", "portCurrent", "portError", "pcName", "logLevel", "logLevelError",
      "debugEnabled", "debugEnabledText", "debugInterval", "debugLock", "debugIntervalError",
      "abEnabled", "abEnabledText", "abLock", "abHost", "abHostError", "abPort", "abPortError",
      "abUsername", "abPassword", "saveState", "reloadBtn", "saveBtn"
    ];
    for (var i = 0; i < required.length; i += 1) {
      if (!map[required[i]]) {
        return null;
      }
    }
    return map;
  }

  async function loadFragment() {
    injectStylesheet();
    var mount = byId("settings-mount") || byId("tab-settings");
    if (!mount) {
      return false;
    }
    try {
      var response = await fetch("/ui/settings.html", {
        cache: "no-store",
        headers: { Accept: "text/html" }
      });
      if (!response.ok) {
        throw new Error("HTTP " + String(response.status));
      }
      var html = await response.text();
      if (!html || html.indexOf("settings-page") === -1) {
        throw new Error("empty");
      }
      mount.innerHTML = html;
    } catch (error) {
      mount.innerHTML = '<div class="settings-fatal" role="alert">' +
        "<strong>设置页加载失败</strong>" +
        "<p>无法读取 /ui/settings.html。请刷新页面后重试；如果仍然失败，请查看 logs/agent.log。</p>" +
        "</div>";
      return false;
    }

    els = collectElements();
    if (!els) {
      mount.innerHTML = '<div class="settings-fatal" role="alert">' +
        "<strong>设置页结构不完整</strong>" +
        "<p>页面缺少必要的控件，请刷新页面后重试；如果仍然失败，请查看 logs/agent.log。</p>" +
        "</div>";
      return false;
    }

    bindEvents();
    applyState(defaultState());
    baseline = readState();
    dirty = false;
    loaded = false;
    updateDependentUI();
    updateLoadState("loading");
    updateSaveState();
    refreshDisabled();
    return true;
  }

  function ensureSettingsLoaded() {
    if (els) {
      return Promise.resolve(true);
    }
    if (fragmentPromise) {
      return fragmentPromise;
    }
    fragmentPromise = loadFragment().then(function (ok) {
      if (!ok) {
        fragmentPromise = null;
      }
      return ok;
    });
    return fragmentPromise;
  }

  // ---------- 4. 行内校验 ----------

  function validatePortText(value, label) {
    var text = value === null || value === undefined ? "" : String(value).trim();
    if (!/^\d+$/.test(text)) {
      return label + "必须是 1–65535 的整数";
    }
    var number = Number(text);
    if (!isFinite(number) || Math.floor(number) !== number || number < 1 || number > 65535) {
      return label + "必须在 1–65535 之间";
    }
    return "";
  }

  function validateIntervalText(value) {
    var text = value === null || value === undefined ? "" : String(value).trim();
    if (!/^\d+$/.test(text)) {
      return "模拟间隔必须是 100–60000 的整数（毫秒）";
    }
    var number = Number(text);
    if (!isFinite(number) || Math.floor(number) !== number || number < 100 || number > 60000) {
      return "模拟间隔必须在 100–60000 毫秒之间";
    }
    return "";
  }

  function fieldInput(name) {
    switch (name) {
      case "token": return els.token;
      case "port": return els.port;
      case "logLevel": return els.logLevel;
      case "debugInterval": return els.debugInterval;
      case "abHost": return els.abHost;
      case "abPort": return els.abPort;
      default: return null;
    }
  }

  function fieldError(name) {
    switch (name) {
      case "token": return els.tokenError;
      case "port": return els.portError;
      case "logLevel": return els.logLevelError;
      case "debugInterval": return els.debugIntervalError;
      case "abHost": return els.abHostError;
      case "abPort": return els.abPortError;
      default: return null;
    }
  }

  function validationMessage(name) {
    switch (name) {
      case "token": {
        var tokenValue = els.token.value.trim();
        if (tokenValue !== "" && !/^[A-Za-z0-9_-]+$/.test(tokenValue)) {
          return "token 只能包含字母、数字、下划线 _ 和短横线 -";
        }
        return "";
      }
      case "port":
        return validatePortText(els.port.value, "服务端口");
      case "logLevel":
        return els.logLevel.value ? "" : "请选择日志级别";
      case "debugInterval":
        return validateIntervalText(els.debugInterval.value);
      case "abHost":
        return els.abHost.value.trim() !== "" ? "" : "主机地址不能为空";
      case "abPort":
        return validatePortText(els.abPort.value, "采集器端口");
      default:
        return "";
    }
  }

  function applyFieldError(name, message) {
    var input = fieldInput(name);
    var error = fieldError(name);
    if (!input || !error) {
      return;
    }
    var field = input.closest(".field");
    if (message) {
      error.textContent = message;
      error.hidden = false;
      input.setAttribute("aria-invalid", "true");
      if (field) {
        field.classList.add("has-error");
      }
    } else {
      error.textContent = "";
      error.hidden = true;
      input.removeAttribute("aria-invalid");
      if (field) {
        field.classList.remove("has-error");
      }
    }
  }

  function validateField(name) {
    var message = validationMessage(name);
    applyFieldError(name, message);
    return message === "";
  }

  function clearAllErrors() {
    var names = ["token", "port", "logLevel", "debugInterval", "abHost", "abPort"];
    for (var i = 0; i < names.length; i += 1) {
      applyFieldError(names[i], "");
    }
  }

  function normalizeField(name) {
    if (!els) {
      return;
    }
    switch (name) {
      case "token":
        els.token.value = els.token.value.trim();
        break;
      case "pcName":
        els.pcName.value = els.pcName.value.trim();
        break;
      case "abHost":
        els.abHost.value = els.abHost.value.trim();
        break;
      case "port":
        if (validatePortText(els.port.value, "服务端口") === "") {
          els.port.value = String(Number(els.port.value));
        }
        break;
      case "debugInterval":
        if (validateIntervalText(els.debugInterval.value) === "") {
          els.debugInterval.value = String(Number(els.debugInterval.value));
        }
        break;
      case "abPort":
        if (validatePortText(els.abPort.value, "采集器端口") === "") {
          els.abPort.value = String(Number(els.abPort.value));
        }
        break;
      default:
        break;
    }
  }

  function normalizeAllFields() {
    normalizeField("token");
    normalizeField("pcName");
    normalizeField("port");
    normalizeField("debugInterval");
    normalizeField("abHost");
    normalizeField("abPort");
  }

  function focusFirstError(name) {
    var input = fieldInput(name);
    var error = fieldError(name);
    if (input && !input.disabled && typeof input.focus === "function") {
      try {
        input.focus({ preventScroll: true });
      } catch (focusError) {
        input.focus();
      }
    }
    if (error && typeof error.scrollIntoView === "function") {
      try {
        error.scrollIntoView({ block: "center", behavior: "smooth" });
      } catch (scrollError) {
        error.scrollIntoView();
      }
    }
  }

  function validateAll() {
    var order = ["token", "port", "logLevel", "debugInterval", "abHost", "abPort"];
    var firstBad = "";
    for (var i = 0; i < order.length; i += 1) {
      normalizeField(order[i]);
      if (!validateField(order[i]) && firstBad === "") {
        firstBad = order[i];
      }
    }
    if (firstBad !== "") {
      focusFirstError(firstBad);
      setSaveState("有字段未通过校验，请先修正", "error");
      return false;
    }
    return true;
  }

  // ---------- 5. 界面状态 ----------

  function setSaveState(text, tone) {
    if (!els) {
      return;
    }
    els.saveState.textContent = text;
    els.saveState.setAttribute("data-tone", tone);
  }

  function updateSaveState() {
    if (!els) {
      return;
    }
    if (configLoading) {
      setSaveState("正在读取配置…", "muted");
      return;
    }
    if (saving) {
      setSaveState("正在保存…", "dirty");
      return;
    }
    if (restarting) {
      setSaveState("正在重启服务…", "dirty");
      return;
    }
    if (!loaded) {
      setSaveState("读取失败，请点「重新加载」", "error");
      return;
    }
    if (dirty) {
      setSaveState("有未保存的修改", "dirty");
      return;
    }
    if (restartPending) {
      setSaveState(savedAtText ? "已保存 · " + savedAtText + "，需要重启服务" : "已保存，需要重启服务", "saved");
      return;
    }
    if (savedAtText) {
      setSaveState("已保存 · " + savedAtText, "saved");
      return;
    }
    setSaveState("已载入当前配置", "muted");
  }

  function updateLoadState(state) {
    if (!els) {
      return;
    }
    var value = state === "ready" || state === "error" ? state : "loading";
    els.loadState.setAttribute("data-state", value);
    if (value === "ready") {
      els.loadState.textContent = "已读取 config.json";
    } else if (value === "error") {
      els.loadState.textContent = "读取失败，请点底部的「重新加载」";
    } else {
      els.loadState.textContent = "正在读取配置…";
    }
  }

  function updatePortCurrent() {
    if (!els) {
      return;
    }
    var current = baseline && typeof baseline.port === "string" ? baseline.port : "";
    els.portCurrent.textContent = current !== "" ? "当前 " + current : "当前 未读取";
  }

  function updateDependentUI() {
    if (!els) {
      return;
    }
    var debugOn = els.debugEnabled.checked === true;
    var abOn = els.abEnabled.checked === true;

    els.debugEnabledText.textContent = debugOn ? "已开启" : "已关闭";
    els.debugLock.hidden = debugOn;
    var debugField = els.debugInterval.closest(".field");
    if (debugField) {
      debugField.classList.toggle("is-locked", !debugOn);
    }

    els.abEnabledText.textContent = abOn ? "已开启" : "已关闭";
    els.abLock.hidden = abOn;
    var abInputs = [els.abHost, els.abPort, els.abUsername, els.abPassword];
    for (var i = 0; i < abInputs.length; i += 1) {
      var field = abInputs[i].closest(".field");
      if (field) {
        field.classList.toggle("is-locked", !abOn);
      }
    }
    refreshDisabled();
  }

  function refreshActionLabels() {
    if (!els) {
      return;
    }
    els.saveBtn.textContent = saving ? "保存中…" : "保存";
    els.reloadBtn.textContent = configLoading ? "读取中…" : "重新加载";
    els.restartBtn.textContent = restarting ? "正在重启…" : "立即重启服务";
  }

  function refreshDisabled() {
    if (!els) {
      return;
    }
    var busyNow = isBusy();
    var locked = !loaded || busyNow;
    var mainControls = [
      els.token, els.port, els.pcName, els.logLevel, els.debugEnabled, els.abEnabled
    ];
    for (var i = 0; i < mainControls.length; i += 1) {
      mainControls[i].disabled = locked;
    }
    els.tokenReveal.disabled = locked;
    els.tokenRandom.disabled = locked;
    els.debugInterval.disabled = locked || els.debugEnabled.checked !== true;
    var abOn = els.abEnabled.checked === true;
    els.abHost.disabled = locked || !abOn;
    els.abPort.disabled = locked || !abOn;
    els.abUsername.disabled = locked || !abOn;
    els.abPassword.disabled = locked || !abOn;
    els.saveBtn.disabled = !loaded || busyNow;
    els.reloadBtn.disabled = busyNow;
    els.restartBtn.disabled = restarting;
    refreshActionLabels();
  }

  function updateDirty() {
    if (!els || !loaded || !baseline) {
      dirty = false;
      return;
    }
    dirty = !statesEqual(readState(), baseline);
  }

  function showBanner(tone, text, options) {
    if (!els) {
      return;
    }
    var opts = options || {};
    els.banner.hidden = false;
    els.banner.setAttribute("data-tone", tone);
    els.bannerText.textContent = text;
    els.restartBtn.hidden = opts.restart !== true;
    els.bannerClose.hidden = false;
    if (opts.scroll === true) {
      try {
        els.banner.scrollIntoView({ block: "nearest", behavior: "smooth" });
      } catch (scrollError) {
        els.banner.scrollIntoView();
      }
    }
  }

  function hideBanner() {
    if (!els) {
      return;
    }
    els.banner.hidden = true;
    els.bannerText.textContent = "";
    els.restartBtn.hidden = true;
  }

  function clearTokenNote() {
    if (!els) {
      return;
    }
    if (noteTimer) {
      window.clearTimeout(noteTimer);
      noteTimer = 0;
    }
    els.tokenNote.hidden = true;
    els.tokenNote.textContent = "";
  }

  function showTokenNote(text) {
    if (!els) {
      return;
    }
    els.tokenNote.hidden = false;
    els.tokenNote.textContent = text;
    if (noteTimer) {
      window.clearTimeout(noteTimer);
    }
    noteTimer = window.setTimeout(function () {
      if (els) {
        els.tokenNote.hidden = true;
        els.tokenNote.textContent = "";
      }
      noteTimer = 0;
    }, 5000);
  }

  function resetTokenVisibility() {
    if (!els) {
      return;
    }
    els.token.type = "password";
    els.tokenReveal.textContent = "显示";
    els.tokenReveal.setAttribute("aria-pressed", "false");
    els.tokenReveal.setAttribute("aria-label", "显示 token");
  }

  // ---------- 6. 读取与保存 ----------

  function buildPayload(state) {
    // 只发这 6 组字段：PUT 是深合并，config.json 里别的键（例如 readyPort）会原样保留
    return {
      token: state.token,
      port: Number(state.port),
      pcName: state.pcName.trim(),
      logLevel: state.logLevel,
      debug: {
        enabled: state.debugEnabled === true,
        mockPerfIntervalMs: Number(state.debugInterval)
      },
      collectors: {
        afterburner: {
          enabled: state.abEnabled === true,
          host: state.abHost.trim(),
          port: Number(state.abPort),
          username: state.abUsername,
          password: state.abPassword
        }
      }
    };
  }

  function loadConfig(options) {
    if (!els) {
      return Promise.resolve(false);
    }
    if (configLoading) {
      return Promise.resolve(false);
    }
    if (!window.DeskLink || typeof window.DeskLink.apiGet !== "function") {
      loaded = false;
      updateLoadState("error");
      showBanner("danger", "控制台脚本没有加载成功，请刷新页面后再试。", { scroll: true });
      updateSaveState();
      refreshDisabled();
      return Promise.resolve(false);
    }

    configLoading = true;
    updateSaveState();
    refreshDisabled();
    updateLoadState("loading");
    if (!options || options.keepBanner !== true) {
      hideBanner();
    }

    return window.DeskLink.apiGet("/api/config").then(function (payload) {
      if (!isPlainObject(payload)) {
        throw makeMessageError("控制台返回的配置格式不正确，请稍后重试。");
      }
      applyState(stateFromConfig(payload));
      baseline = readState();
      dirty = false;
      loaded = true;
      savedAtText = "";
      clearAllErrors();
      resetTokenVisibility();
      clearTokenNote();
      updateDependentUI();
      updatePortCurrent();
      updateLoadState("ready");
      hideBanner();
      if (restartPending) {
        showBanner("warning", "已保存，需要重启服务生效", { restart: true });
      }
      return true;
    }).catch(function (error) {
      loaded = false;
      updateLoadState("error");
      showBanner("danger", errorText(error), { scroll: true });
      return false;
    }).then(function (result) {
      configLoading = false;
      updateDependentUI();
      refreshDisabled();
      updateSaveState();
      return result;
    });
  }

  function saveConfig() {
    if (!els || !loaded || isBusy()) {
      return;
    }
    if (!window.DeskLink || typeof window.DeskLink.apiPut !== "function") {
      showBanner("danger", "控制台脚本没有加载成功，请刷新页面后再试。", { scroll: true });
      return;
    }

    normalizeAllFields();
    if (!validateAll()) {
      updateSaveState();
      return;
    }

    // 保存前的快照：一旦保存失败，必须恢复到这里，不能留半改状态
    var before = readState();
    var payload = buildPayload(before);
    var saveFailed = false;

    saving = true;
    hideBanner();
    updateSaveState();
    refreshDisabled();

    window.DeskLink.apiPut("/api/config", payload).then(function (result) {
      if (!result || result.ok !== true) {
        var message = result && typeof result.message === "string" && result.message !== ""
          ? result.message
          : "保存失败，请稍后重试。";
        throw makeMessageError(message);
      }

      baseline = readState();
      dirty = false;
      savedAtText = timeText();
      restartPending = result.restartRequired === true;
      updatePortCurrent();
      clearAllErrors();
      if (restartPending) {
        showBanner("warning", "已保存，需要重启服务生效", { restart: true });
      } else {
        showBanner("success", "已保存，配置已生效");
      }
      if (restartPending && AUTO_RESTART_AFTER_SAVE) {
        restartService(true);
      }
    }).catch(function (error) {
      saveFailed = true;
      // 关键：回滚到点「保存」之前的值
      applyState(before);
      clearAllErrors();
      updateDependentUI();
      updatePortCurrent();
      updateDirty();
      showBanner("danger", errorText(error), { scroll: true });
    }).then(function () {
      saving = false;
      updateDependentUI();
      refreshDisabled();
      if (saveFailed) {
        setSaveState("保存失败，已恢复保存前的值", "error");
      } else {
        updateSaveState();
      }
    });
  }

  function restartService(auto) {
    if (!els || !loaded || restarting) {
      return Promise.resolve(false);
    }
    if (!window.DeskLink || typeof window.DeskLink.apiPost !== "function") {
      showBanner("danger", "控制台脚本没有加载成功，请刷新页面后再试。", { restart: true, scroll: true });
      return Promise.resolve(false);
    }

    restarting = true;
    refreshDisabled();
    updateSaveState();
    showBanner("warning", auto === true ? "已保存，正在自动重启服务…" : "正在重启服务，请稍候…", { restart: true });

    return window.DeskLink.apiPost("/api/service", { action: "restart" }).then(function (result) {
      if (!result || result.ok !== true) {
        var message = result && typeof result.message === "string" && result.message !== ""
          ? result.message
          : "重启服务失败，请稍后重试。";
        throw makeMessageError(message);
      }
      restartPending = false;
      savedAtText = timeText();
      showBanner("success", "服务已重启，配置已生效");
      return true;
    }).catch(function (error) {
      showBanner("danger", "重启失败：" + errorText(error), { restart: true, scroll: true });
      setSaveState("重启失败，请稍后重试", "error");
      return false;
    }).then(function (ok) {
      restarting = false;
      refreshDisabled();
      if (ok) {
        updateSaveState();
        setSaveState(savedAtText ? "服务已重启 · " + savedAtText : "服务已重启", "saved");
      } else {
        setSaveState("重启失败，请稍后重试", "error");
      }
      return ok;
    });
  }

  function discardChanges() {
    if (!els || !baseline) {
      return;
    }
    applyState(baseline);
    clearAllErrors();
    clearTokenNote();
    resetTokenVisibility();
    updateDependentUI();
    updatePortCurrent();
    dirty = false;
    updateSaveState();
  }

  function openSettings() {
    ensureSettingsLoaded().then(function (ok) {
      if (!ok || !els || configLoading) {
        return;
      }
      if (!loaded || !dirty) {
        loadConfig({ keepBanner: true });
      }
    });
  }

  // ---------- 7. 事件 ----------

  function onFieldEdited(event) {
    if (!els || !loaded || isBusy()) {
      return;
    }
    var target = event.target;
    if (target === els.debugEnabled || target === els.abEnabled) {
      updateDependentUI();
    }
    var name = target && target.getAttribute ? target.getAttribute("data-validate") : "";
    if (name) {
      var error = fieldError(name);
      if (error && !error.hidden) {
        validateField(name);
      }
    }
    updateDirty();
    updateSaveState();
  }

  function onFocusOut(event) {
    if (!els || !loaded || isBusy()) {
      return;
    }
    var target = event.target;
    if (!target || !target.getAttribute) {
      return;
    }
    var name = target.getAttribute("data-validate");
    if (!name) {
      if (target === els.pcName) {
        normalizeField("pcName");
        updateDirty();
        updateSaveState();
      }
      return;
    }
    normalizeField(name);
    validateField(name);
    updateDirty();
    updateSaveState();
  }

  function toggleTokenVisibility() {
    if (!els || !loaded || isBusy()) {
      return;
    }
    var show = els.token.type === "password";
    els.token.type = show ? "text" : "password";
    els.tokenReveal.textContent = show ? "隐藏" : "显示";
    els.tokenReveal.setAttribute("aria-pressed", show ? "true" : "false");
    els.tokenReveal.setAttribute("aria-label", show ? "隐藏 token" : "显示 token");
  }

  function randomTokenHex() {
    var bytes = new Uint8Array(16);
    if (window.crypto && typeof window.crypto.getRandomValues === "function") {
      window.crypto.getRandomValues(bytes);
    } else {
      for (var i = 0; i < bytes.length; i += 1) {
        bytes[i] = Math.floor(Math.random() * 256);
      }
    }
    var hex = "";
    for (var j = 0; j < bytes.length; j += 1) {
      hex += (bytes[j] < 16 ? "0" : "") + bytes[j].toString(16);
    }
    return hex;
  }

  function fallbackCopy(text) {
    try {
      var area = document.createElement("textarea");
      area.value = text;
      area.setAttribute("readonly", "");
      area.style.position = "fixed";
      area.style.top = "0";
      area.style.left = "-9999px";
      document.body.appendChild(area);
      area.select();
      var ok = document.execCommand("copy");
      document.body.removeChild(area);
      return ok === true;
    } catch (error) {
      return false;
    }
  }

  function copyText(text) {
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      return navigator.clipboard.writeText(text).then(function () {
        return true;
      }).catch(function () {
        return fallbackCopy(text);
      });
    }
    return Promise.resolve(fallbackCopy(text));
  }

  function randomToken() {
    if (!els || !loaded || isBusy()) {
      return;
    }
    var token = randomTokenHex();
    els.token.value = token;
    validateField("token");
    updateDirty();
    updateSaveState();
    if (!COPY_GENERATED_TOKEN) {
      showTokenNote("已生成 32 位十六进制 token，记得点「保存」写入配置。");
      return;
    }
    copyText(token).then(function (ok) {
      if (ok) {
        showTokenNote("已生成 32 位十六进制 token，并已复制到剪贴板；记得点「保存」。");
      } else {
        showTokenNote("已生成 32 位十六进制 token；自动复制失败，请点「显示」后手动复制。");
      }
    });
  }

  function onReloadClick() {
    if (!els || isBusy()) {
      return;
    }
    if (dirty && !window.confirm(RELOAD_CONFIRM)) {
      return;
    }
    loadConfig({ keepBanner: false });
  }

  function onBannerClose() {
    hideBanner();
    restartPending = false;
    updateSaveState();
  }

  function onDocumentClick(event) {
    if (!els || !loaded || !dirty || isBusy()) {
      return;
    }
    var target = event.target;
    var button = target && target.closest ? target.closest("[data-tab]") : null;
    if (!button) {
      return;
    }
    if (button.getAttribute("data-tab") === TAB_SETTINGS) {
      return;
    }
    if (currentTab() !== TAB_SETTINGS) {
      return;
    }
    if (window.confirm(LEAVE_CONFIRM)) {
      // 用户确认丢弃：把表单恢复成已保存的值，再让 app.js 正常切 tab
      discardChanges();
      return;
    }
    event.preventDefault();
    event.stopPropagation();
  }

  function onDocumentKeyDown(event) {
    if (!els || !loaded || !dirty || isBusy()) {
      return;
    }
    if (event.key !== "ArrowLeft" && event.key !== "ArrowRight") {
      return;
    }
    var active = document.activeElement;
    if (!active || !active.getAttribute || !active.getAttribute("data-tab")) {
      return;
    }
    if (currentTab() !== TAB_SETTINGS) {
      return;
    }
    if (window.confirm(LEAVE_CONFIRM)) {
      discardChanges();
      return;
    }
    event.preventDefault();
    event.stopPropagation();
  }

  function onBeforeUnload(event) {
    if (!loaded || !dirty) {
      return;
    }
    event.preventDefault();
    event.returnValue = "";
    return "";
  }

  function onTabChange(event) {
    tabEventSeen = true;
    var detail = event && event.detail ? event.detail : {};
    var tab = detail.tab === TAB_SETTINGS ? TAB_SETTINGS : TAB_PANEL;
    var previous = lastTab;
    lastTab = tab;

    if (tab === TAB_SETTINGS) {
      if (previous !== TAB_SETTINGS) {
        openSettings();
      }
      return;
    }

    // 正常点击已经被捕获阶段的监听器拦过；这里兜底处理程序化切 tab
    if (previous === TAB_SETTINGS && loaded && dirty && els && !isBusy()) {
      if (window.confirm(LEAVE_CONFIRM)) {
        discardChanges();
      } else if (window.DeskLink && typeof window.DeskLink.activateTab === "function") {
        window.DeskLink.activateTab(TAB_SETTINGS);
      }
    }
  }

  function bindEvents() {
    if (!els) {
      return;
    }
    els.form.addEventListener("input", onFieldEdited);
    els.form.addEventListener("change", onFieldEdited);
    els.form.addEventListener("focusout", onFocusOut);
    els.form.addEventListener("submit", function (event) {
      event.preventDefault();
    });
    els.tokenReveal.addEventListener("click", toggleTokenVisibility);
    els.tokenRandom.addEventListener("click", randomToken);
    els.reloadBtn.addEventListener("click", onReloadClick);
    els.saveBtn.addEventListener("click", saveConfig);
    els.restartBtn.addEventListener("click", function () {
      restartService(false);
    });
    els.bannerClose.addEventListener("click", onBannerClose);
  }

  // 这几类监听器只装一次：即使页面片段重新载入，也不会重复触发
  document.addEventListener("desklink:tabchange", onTabChange);
  document.addEventListener("click", onDocumentClick, true);
  document.addEventListener("keydown", onDocumentKeyDown, true);
  window.addEventListener("beforeunload", onBeforeUnload);

  document.addEventListener("DOMContentLoaded", function () {
    lastTab = currentTab();
    // app.js 在它自己的 DOMContentLoaded 里会派发 tabchange；这里只做兜底
    if (!tabEventSeen && lastTab === TAB_SETTINGS) {
      openSettings();
    }
  });
})();
