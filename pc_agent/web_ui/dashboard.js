/* DeskLink 控制台 · 面板页（任务 28）
 *
 * 只负责「面板」tab：连接信息、二维码、服务启停、日志尾。
 * 约束：
 *   - token 默认只渲染六个圆点，点「显示」才把明文写进 DOM；
 *   - 二维码默认不出图，显示 60 秒后自动清空 <img> 并清理计时器；
 *   - 日志只用 textContent 逐行写入，绝不把日志原文当 HTML 拼接；
 *   - 页面不可见、切到设置 tab、页面关闭时，都停轮询并清计时器。
 * 依赖 app.js 暴露的 window.DeskLink.apiGet / apiPost（不修改它的函数）。
 */
"use strict";

(function () {
  // ---------- 固定参数 ----------

  // 页面可见且面板在前台时，每 5 秒拉一次 /api/status
  var STATUS_POLL_MS = 5000;
  // 二维码从显示出图到自动隐藏的秒数
  var QR_SECONDS = 60;
  // 日志默认行数（2026-11-17 使用者拍板：100 行）
  var LOG_TAIL = 100;
  // 「整串复制」是否带 http://（2026-11-17 使用者拍板：带，格式与托盘一致）
  var CONNECT_INCLUDE_SCHEME = true;

  var FIELD_LABELS = {
    pcName: "电脑名称",
    host: "本机 IP",
    port: "服务端口",
    token: "token",
    readyPort: "就绪端口"
  };

  // ---------- 运行期状态 ----------

  var refs = {};
  var state = {
    initialized: false,
    panelActive: false,
    status: null,
    token: "",
    tokenVisible: false,
    statusInFlight: false,
    polling: false,
    pollTimer: 0,
    lastStatusError: false,
    serviceBusy: false,
    servicePhase: "idle",
    servicePending: false,
    serviceBusyUntil: 0,
    serviceRefreshTimer: 0,
    logsInFlight: false,
    logsLoadedOnce: false,
    logPath: "",
    qrVisible: false,
    qrLoading: false,
    qrTimer: 0,
    qrDeadline: 0,
    qrRequest: 0
  };

  // 复制按钮「已复制」提示的定时器，收尾时统一清掉
  var copyTimers = new Map();

  // ---------- 基础小工具 ----------

  function byId(id) {
    return document.getElementById(id);
  }

  function setText(node, text) {
    if (!node) {
      return;
    }
    node.textContent = text === null || text === undefined ? "" : String(text);
  }

  function pad2(value) {
    return value < 10 ? "0" + value : String(value);
  }

  function formatClock(date) {
    return pad2(date.getHours()) + ":" + pad2(date.getMinutes()) + ":" + pad2(date.getSeconds());
  }

  function errorText(err) {
    if (!err) {
      return "未知错误";
    }
    if (typeof err.message === "string" && err.message) {
      return err.message;
    }
    return String(err);
  }

  function getApi() {
    var bridge = window.DeskLink;
    if (!bridge || typeof bridge.apiGet !== "function" || typeof bridge.apiPost !== "function") {
      throw new Error("页面骨架脚本还没加载好，请刷新页面");
    }
    return bridge;
  }

  function isPanelActive() {
    return !!state.panelActive && !!refs.panel && !refs.panel.hidden && !document.hidden;
  }

  // ---------- 缓存 DOM ----------

  function cacheRefs() {
    refs.panel = byId("tab-panel");
    refs.sync = byId("dash-sync");
    refs.syncText = byId("dash-sync-text");

    refs.pcName = byId("info-pc-name");
    refs.host = byId("info-host");
    refs.port = byId("info-port");
    refs.token = byId("info-token");
    refs.readyPort = byId("info-ready-port");
    refs.tokenToggle = byId("token-toggle");
    refs.tokenToggleText = byId("token-toggle-text");
    refs.tokenCopy = byId("info-token-copy");
    refs.copyConnection = byId("copy-connection");
    refs.infoCopyButtons = Array.prototype.slice.call(
      document.querySelectorAll("#tab-panel [data-copy-field]")
    );

    refs.qrToggle = byId("qr-toggle");
    refs.qrToggleText = byId("qr-toggle-text");
    refs.qrStage = byId("qr-stage");
    refs.qrImg = byId("qr-img");
    refs.qrNote = byId("qr-note");

    refs.serviceState = byId("service-state");
    refs.serviceStateText = byId("service-state-text");
    refs.statPeers = byId("stat-peers");
    refs.statPower = byId("stat-power");
    refs.svcStart = byId("svc-start");
    refs.svcStop = byId("svc-stop");
    refs.svcRestart = byId("svc-restart");
    refs.serviceNote = byId("service-note");

    refs.logsMeta = byId("logs-meta");
    refs.logsRefresh = byId("logs-refresh");
    refs.logsPathToggle = byId("logs-path-toggle");
    refs.logPathBox = byId("log-path-box");
    refs.logPath = byId("log-path");
    refs.logPathCopy = byId("log-path-copy");
    refs.logLines = byId("log-lines");
    refs.logEmpty = byId("log-empty");
    refs.logUpdated = byId("log-updated");

    refs.copyFeedback = byId("copy-feedback");
  }

  // ---------- 顶部同步状态 ----------

  function setSync(kind, text) {
    if (!refs.sync) {
      return;
    }
    if (kind) {
      refs.sync.setAttribute("data-state", kind);
    } else {
      refs.sync.removeAttribute("data-state");
    }
    setText(refs.syncText, text);
  }

  // ---------- 剪贴板 ----------

  function fallbackCopy(text) {
    var area = document.createElement("textarea");
    area.value = text;
    area.setAttribute("readonly", "readonly");
    area.style.position = "fixed";
    area.style.top = "0";
    area.style.left = "0";
    area.style.opacity = "0";
    document.body.appendChild(area);
    var copied = false;
    try {
      area.select();
      area.setSelectionRange(0, area.value.length);
      copied = document.execCommand("copy");
    } catch (err) {
      copied = false;
    }
    document.body.removeChild(area);
    return copied;
  }

  async function writeClipboard(text) {
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      try {
        await navigator.clipboard.writeText(text);
        return;
      } catch (err) {
        // 权限被拒时继续走下面的兜底，页面要能在普通浏览器里复制
      }
    }
    if (!fallbackCopy(text)) {
      throw new Error("浏览器拒绝了剪贴板访问");
    }
  }

  function setFeedback(text) {
    setText(refs.copyFeedback, text);
  }

  function flashButton(button, text, duration) {
    if (!button) {
      return;
    }
    var label = button.querySelector(".btn-text");
    if (!label) {
      return;
    }
    if (!button.dataset.defaultLabel) {
      button.dataset.defaultLabel = label.textContent;
    }
    var oldTimer = copyTimers.get(button);
    if (oldTimer) {
      clearTimeout(oldTimer);
    }
    label.textContent = text;
    var timer = window.setTimeout(function () {
      label.textContent = button.dataset.defaultLabel;
      copyTimers.delete(button);
    }, duration || 1600);
    copyTimers.set(button, timer);
  }

  async function copyWithFeedback(button, text, label, successText) {
    if (!text) {
      setFeedback("没有可复制的内容");
      flashButton(button, "无内容", 1200);
      return;
    }
    try {
      await writeClipboard(text);
      setFeedback(successText || "已复制" + label);
      flashButton(button, "已复制");
    } catch (err) {
      setFeedback("复制失败——" + errorText(err));
      flashButton(button, "复制失败", 2000);
    }
  }

  function copyValue(field) {
    var data = state.status || {};
    if (field === "token") {
      return state.token;
    }
    var value = data[field];
    return value === null || value === undefined ? "" : String(value);
  }

  function buildConnectionLine() {
    var data = state.status;
    if (!data || !data.host) {
      return "";
    }
    var prefix = CONNECT_INCLUDE_SCHEME ? "http://" : "";
    var tokenPart = state.token || "<未设置>";
    return prefix + data.host + ":" + data.port + "  token=" + tokenPart;
  }

  // ---------- token ----------

  function renderToken() {
    var hasToken = !!state.token;
    if (!state.status) {
      setText(refs.token, "••••••");
      refs.token.classList.remove("is-plain");
      refs.tokenToggle.disabled = true;
      refs.tokenToggle.setAttribute("aria-pressed", "false");
      refs.tokenToggle.setAttribute("aria-label", "显示 token");
      setText(refs.tokenToggleText, "显示");
      if (refs.tokenCopy) {
        refs.tokenCopy.disabled = true;
      }
      return;
    }

    if (!hasToken) {
      setText(refs.token, "未设置");
    } else if (state.tokenVisible) {
      setText(refs.token, state.token);
    } else {
      setText(refs.token, "••••••");
    }
    refs.token.classList.toggle("is-plain", hasToken && state.tokenVisible);
    refs.tokenToggle.disabled = !hasToken;
    refs.tokenToggle.setAttribute("aria-pressed", state.tokenVisible ? "true" : "false");
    refs.tokenToggle.setAttribute("aria-label", state.tokenVisible ? "隐藏 token" : "显示 token");
    setText(refs.tokenToggleText, state.tokenVisible ? "隐藏" : "显示");
    if (refs.tokenCopy) {
      refs.tokenCopy.disabled = !hasToken;
    }
  }

  function updateCopyButtons() {
    var ready = !!state.status;
    refs.infoCopyButtons.forEach(function (button) {
      var field = button.getAttribute("data-copy-field");
      button.disabled = !ready || (field === "token" && !state.token);
    });
    if (refs.copyConnection) {
      refs.copyConnection.disabled = !ready;
    }
  }

  function toggleToken() {
    if (!state.status || !state.token) {
      return;
    }
    state.tokenVisible = !state.tokenVisible;
    renderToken();
    setFeedback(
      state.tokenVisible
        ? "token 已显示——离开面板或页面不可见时会自动打码"
        : "token 已打码"
    );
  }

  function maskToken() {
    if (!state.tokenVisible) {
      return;
    }
    state.tokenVisible = false;
    renderToken();
  }

  // ---------- 状态轮询 ----------

  function startPolling() {
    if (state.polling) {
      return;
    }
    state.polling = true;
    loadStatus();
    state.pollTimer = window.setInterval(function () {
      if (document.hidden || !state.panelActive) {
        return;
      }
      loadStatus();
    }, STATUS_POLL_MS);
  }

  function stopPolling(reason) {
    if (state.pollTimer) {
      clearInterval(state.pollTimer);
      state.pollTimer = 0;
    }
    state.polling = false;
    setSync("paused", reason ? "已暂停——" + reason : "已暂停");
  }

  function applyStatus(data) {
    state.status = data;
    setText(refs.pcName, data.pcName || "未命名");
    setText(refs.host, data.host || "—");
    setText(refs.port, data.port === null || data.port === undefined ? "—" : String(data.port));
    setText(
      refs.readyPort,
      data.readyPort === null || data.readyPort === undefined ? "—" : String(data.readyPort)
    );

    var nextToken = typeof data.token === "string" ? data.token : "";
    if (nextToken !== state.token) {
      // token 变了先打码，避免 old 明文留在 DOM 里
      state.token = nextToken;
      state.tokenVisible = false;
    }
    renderToken();

    if (data.logPath) {
      setLogPath(data.logPath);
    }
    renderService();
    updateCopyButtons();
  }

  async function loadStatus() {
    if (state.statusInFlight) {
      return;
    }
    state.statusInFlight = true;
    if (!state.status) {
      setSync("", "正在同步……");
    }
    var failure = null;
    try {
      var data = await getApi().apiGet("/api/status");
      if (!data || typeof data !== "object") {
        throw new Error("状态接口没有返回对象");
      }
      var hadError = state.lastStatusError;
      state.lastStatusError = false;
      applyStatus(data);
      if (isPanelActive()) {
        setSync("ok", "已同步 " + formatClock(new Date()));
      }
      if (hadError) {
        setServiceNote("", "");
      }
    } catch (err) {
      failure = err;
      state.lastStatusError = true;
      if (isPanelActive()) {
        setSync("error", "同步失败——" + errorText(err));
      }
      setServiceNote("状态读取失败——" + errorText(err), "error");
    } finally {
      state.statusInFlight = false;
      // 启停操作完成后要等满 1 秒再刷新；刷新回来才解除按钮禁用
      if (state.servicePending && Date.now() >= state.serviceBusyUntil) {
        state.servicePending = false;
        state.serviceBusy = false;
        state.servicePhase = "idle";
        renderService();
        if (failure) {
          setServiceNote("服务状态刷新失败——" + errorText(failure), "error");
        }
      }
    }
  }

  // ---------- 服务 ----------

  function powerLabel(raw, running) {
    if (!running) {
      return "—";
    }
    var value = typeof raw === "string" ? raw.trim().toLowerCase() : "";
    if (value === "on") {
      return "已开机";
    }
    if (value === "off") {
      return "已关机";
    }
    if (!value) {
      return "未知";
    }
    return String(raw);
  }

  function renderService() {
    var data = state.status;
    var running = !!(data && data.running);
    var phase = state.servicePhase;
    var lamp = "unknown";
    var label = "读取中";

    if (data) {
      if (phase === "starting") {
        lamp = "starting";
        label = "启动中";
      } else if (running) {
        lamp = "running";
        label = "运行中";
      } else {
        lamp = "stopped";
        label = "已停止";
      }
    }

    refs.serviceState.setAttribute("data-state", lamp);
    setText(refs.serviceStateText, label);

    if (data) {
      var peers = Number(data.peers);
      setText(refs.statPeers, isFinite(peers) ? String(Math.max(0, Math.floor(peers))) : "0");
      setText(refs.statPower, powerLabel(data.powerState, running));
      refs.statPeers.setAttribute("data-raw", String(data.peers));
      refs.statPower.setAttribute(
        "data-raw",
        typeof data.powerState === "string" ? data.powerState : ""
      );
    } else {
      setText(refs.statPeers, "—");
      setText(refs.statPower, "读取中");
      refs.statPeers.removeAttribute("data-raw");
      refs.statPower.removeAttribute("data-raw");
    }

    var busy = state.serviceBusy;
    refs.svcStart.disabled = busy || !data || running;
    refs.svcStop.disabled = busy || !data || !running;
    refs.svcRestart.disabled = busy || !data || !running;
  }

  function setServiceNote(text, kind) {
    setText(refs.serviceNote, text || "");
    if (kind) {
      refs.serviceNote.setAttribute("data-kind", kind);
    } else {
      refs.serviceNote.removeAttribute("data-kind");
    }
  }

  async function runServiceAction(action) {
    if (state.serviceBusy) {
      return;
    }
    if (!state.status) {
      setServiceNote("状态还没读到——请稍后再试", "error");
      return;
    }
    var names = { start: "启动", stop: "停止", restart: "重启" };
    state.serviceBusy = true;
    state.servicePending = true;
    state.servicePhase = action === "stop" ? "stopping" : "starting";
    state.serviceBusyUntil = Date.now() + 1000;
    renderService();
    setServiceNote("正在" + names[action] + "服务……", "info");

    try {
      var payload = await getApi().apiPost("/api/service", { action: action });
      if (!payload || payload.ok !== true) {
        throw new Error((payload && payload.message) || "服务接口返回失败");
      }
      setServiceNote(payload.message || names[action] + "成功", "ok");
      state.serviceRefreshTimer = window.setTimeout(function () {
        state.serviceRefreshTimer = 0;
        loadStatus();
      }, 1000);
    } catch (err) {
      state.servicePending = false;
      state.serviceBusy = false;
      state.servicePhase = "idle";
      state.serviceBusyUntil = 0;
      renderService();
      setServiceNote(names[action] + "失败——" + errorText(err), "error");
      loadStatus();
    }
  }

  // ---------- 二维码 ----------

  function setQrLabel(text) {
    setText(refs.qrToggleText, text);
  }

  function clearQrTimer() {
    if (state.qrTimer) {
      clearInterval(state.qrTimer);
      state.qrTimer = 0;
    }
    state.qrDeadline = 0;
  }

  function hideQr() {
    state.qrRequest += 1;
    clearQrTimer();
    state.qrVisible = false;
    if (refs.qrStage) {
      refs.qrStage.hidden = true;
    }
    if (refs.qrImg) {
      // 必须把 src 摘掉，不然 data URL 里仍然躺着 token
      refs.qrImg.removeAttribute("src");
      refs.qrImg.alt = "DeskLink 配对二维码";
    }
    if (refs.qrToggle) {
      refs.qrToggle.setAttribute("aria-expanded", "false");
      refs.qrToggle.disabled = false;
    }
    setQrLabel("显示二维码（60 秒）");
  }

  function updateQrCountdown() {
    if (!state.qrVisible) {
      clearQrTimer();
      return;
    }
    var remain = Math.max(0, Math.ceil((state.qrDeadline - Date.now()) / 1000));
    if (remain <= 0) {
      hideQr();
      setFeedback("二维码已到时自动隐藏");
      return;
    }
    setQrLabel("隐藏二维码（剩 " + remain + " 秒）");
  }

  function startQrCountdown() {
    clearQrTimer();
    state.qrDeadline = Date.now() + QR_SECONDS * 1000;
    updateQrCountdown();
    state.qrTimer = window.setInterval(updateQrCountdown, 1000);
  }

  async function toggleQr() {
    if (state.qrVisible) {
      hideQr();
      setFeedback("二维码已隐藏");
      return;
    }
    if (state.qrLoading) {
      return;
    }
    state.qrLoading = true;
    var requestId = state.qrRequest + 1;
    state.qrRequest = requestId;
    refs.qrToggle.disabled = true;
    setQrLabel("正在生成……");
    setText(refs.qrNote, "");

    try {
      var data = await getApi().apiGet("/api/qr");
      if (requestId !== state.qrRequest || !isPanelActive()) {
        // 请求途中页面已切走 / 已隐藏：丢弃结果，不把二维码留在 DOM 里
        setQrLabel("显示二维码（60 秒）");
        return;
      }
      var src = data && typeof data.pngDataUrl === "string" ? data.pngDataUrl : "";
      if (src.indexOf("data:image/png;base64,") !== 0) {
        throw new Error("二维码数据格式不正确");
      }
      refs.qrImg.src = src;
      refs.qrStage.hidden = false;
      refs.qrToggle.setAttribute("aria-expanded", "true");
      state.qrVisible = true;
      startQrCountdown();
    } catch (err) {
      setText(refs.qrNote, "二维码生成失败——" + errorText(err));
      setQrLabel("显示二维码（60 秒）");
    } finally {
      state.qrLoading = false;
      refs.qrToggle.disabled = false;
    }
  }

  // ---------- 日志 ----------

  function setLogPath(path) {
    state.logPath = path ? String(path) : "";
    setText(refs.logPath, state.logPath || "尚未读取");
    refs.logPathCopy.disabled = !state.logPath;
    refs.logsPathToggle.disabled = !state.logPath;
  }

  function setLogEmpty(text, kind) {
    setText(refs.logEmpty, text || "");
    refs.logEmpty.hidden = !text;
    refs.logEmpty.classList.toggle("is-error", kind === "error");
  }

  function renderLogs(lines) {
    var fragment = document.createDocumentFragment();
    for (var i = 0; i < lines.length; i += 1) {
      var row = document.createElement("div");
      row.className = "log-line";

      var no = document.createElement("span");
      no.className = "log-no";
      no.textContent = String(i + 1);

      var text = document.createElement("span");
      text.className = "log-text";
      // 关键：日志原文一律走 textContent，HTML 字符由浏览器转义
      text.textContent = String(lines[i]);

      row.appendChild(no);
      row.appendChild(text);
      fragment.appendChild(row);
    }
    refs.logLines.textContent = "";
    refs.logLines.appendChild(fragment);
    if (lines.length) {
      setLogEmpty("", "");
    } else {
      setLogEmpty("日志文件还是空的——服务有动作后会写入内容。", "info");
    }
  }

  async function loadLogs() {
    if (state.logsInFlight) {
      return;
    }
    state.logsInFlight = true;
    refs.logsRefresh.disabled = true;
    var label = refs.logsRefresh.querySelector(".btn-text");
    if (label) {
      label.textContent = "读取中";
    }
    if (!refs.logLines.firstChild) {
      setLogEmpty("正在读取日志……", "info");
    }

    try {
      var data = await getApi().apiGet("/api/logs?tail=" + encodeURIComponent(String(LOG_TAIL)));
      if (!data || data.ok !== true) {
        throw new Error((data && data.message) || "日志接口返回失败");
      }
      var lines = Array.isArray(data.lines) ? data.lines : [];
      renderLogs(lines);
      state.logsLoadedOnce = true;
      if (data.logPath) {
        setLogPath(data.logPath);
      }
      setText(refs.logsMeta, "最近 " + (data.tail || LOG_TAIL) + " 行");
      setText(refs.logUpdated, "更新于 " + formatClock(new Date()));
    } catch (err) {
      state.logsLoadedOnce = false;
      setLogEmpty("日志读取失败——" + errorText(err), "error");
      setText(refs.logUpdated, "读取失败");
    } finally {
      state.logsInFlight = false;
      refs.logsRefresh.disabled = false;
      if (label) {
        label.textContent = "刷新";
      }
    }
  }

  function toggleLogPath() {
    var open = refs.logPathBox.hidden;
    refs.logPathBox.hidden = !open;
    refs.logsPathToggle.setAttribute("aria-expanded", open ? "true" : "false");
  }

  // ---------- 轮询开关与生命周期 ----------

  function onPanelActive() {
    if (!state.initialized) {
      return;
    }
    if (document.hidden) {
      stopPolling("页面不可见");
      return;
    }
    startPolling();
    if (!state.logsLoadedOnce) {
      loadLogs();
    }
  }

  function onPanelInactive(reason) {
    stopPolling(reason || "面板未激活");
    hideQr();
    maskToken();
  }

  function handleVisibilityChange() {
    if (document.hidden) {
      // 只停轮询、清敏感内容；保留「当前在面板 tab」这一事实，回到前台若还在面板就恢复
      stopPolling("页面不可见");
      hideQr();
      maskToken();
      return;
    }
    state.panelActive = !!refs.panel && !refs.panel.hidden;
    if (state.panelActive) {
      onPanelActive();
    }
  }

  function handleTabChange(event) {
    var tab = event && event.detail ? event.detail.tab : "";
    if (tab === "panel") {
      state.panelActive = true;
      onPanelActive();
    } else if (tab === "settings") {
      state.panelActive = false;
      onPanelInactive("面板未激活");
    }
  }

  function cleanup() {
    state.panelActive = false;
    stopPolling("页面已关闭");
    hideQr();
    maskToken();
    if (state.serviceRefreshTimer) {
      clearTimeout(state.serviceRefreshTimer);
      state.serviceRefreshTimer = 0;
    }
    copyTimers.forEach(function (timer) {
      clearTimeout(timer);
    });
    copyTimers.clear();
  }

  // ---------- 绑定事件 ----------

  function bindEvents() {
    refs.tokenToggle.addEventListener("click", toggleToken);
    refs.copyConnection.addEventListener("click", function () {
      var line = buildConnectionLine();
      var success = state.token
        ? "已复制整串连接信息"
        : "已复制整串连接信息——token 为空，请先在设置页填写";
      copyWithFeedback(refs.copyConnection, line, "整串连接信息", success);
    });

    refs.infoCopyButtons.forEach(function (button) {
      button.addEventListener("click", function () {
        var field = button.getAttribute("data-copy-field");
        copyWithFeedback(button, copyValue(field), FIELD_LABELS[field] || "内容");
      });
    });

    refs.qrToggle.addEventListener("click", toggleQr);

    refs.svcStart.addEventListener("click", function () {
      runServiceAction("start");
    });
    refs.svcStop.addEventListener("click", function () {
      runServiceAction("stop");
    });
    refs.svcRestart.addEventListener("click", function () {
      runServiceAction("restart");
    });

    refs.logsRefresh.addEventListener("click", loadLogs);
    refs.logsPathToggle.addEventListener("click", toggleLogPath);
    refs.logPathCopy.addEventListener("click", function () {
      copyWithFeedback(refs.logPathCopy, state.logPath, "日志路径");
    });

    document.addEventListener("visibilitychange", handleVisibilityChange);
    document.addEventListener("desklink:tabchange", handleTabChange);
    window.addEventListener("pagehide", cleanup);
    window.addEventListener("beforeunload", cleanup);
  }

  // ---------- 启动 ----------

  function init() {
    if (state.initialized) {
      return;
    }
    cacheRefs();
    if (!refs.panel) {
      return;
    }
    state.initialized = true;
    bindEvents();
    setLogPath("");
    renderToken();
    renderService();
    updateCopyButtons();
    setSync("", "等待同步");

    // 与 app.js 的 initialTab() 保持一致：settings 直接进设置；其它都按 panel
    var hash = (window.location.hash || "").replace("#", "");
    if (hash === "settings") {
      state.panelActive = false;
      onPanelInactive("面板未激活");
    } else {
      state.panelActive = true;
      onPanelActive();
    }
  }

  if (document.readyState === "complete") {
    init();
  } else {
    document.addEventListener("DOMContentLoaded", init, { once: true });
  }
})();
