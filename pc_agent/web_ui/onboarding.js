/* DeskLink 控制台 · 首次配置教程页交互（任务 90E）
 *
 * 只做四件事：
 * 1) 读 /api/status，把电脑名称 / IP / 端口 / token 填进只读表格；
 * 2) token 默认打码，可显示、可复制；
 * 3) 「显示二维码」按需请求 /api/qr（后端有 1 秒限流，429 的中文原因原样显示）；
 * 4) 「我已看懂，进入控制台」写一个本标签页标记后跳 /ui，
 *    避免后端 firstRun 仍为 true 时被首页又弹回教程页。
 *
 * 不依赖 app.js（它是控制台骨架的冻结件），所有网络失败都翻译成中文，不把英文异常抛给用户。
 */
"use strict";

(function () {
  var ONBOARDED_KEY = "desklink.onboarded";
  var state = {
    status: null,
    token: "",
    tokenVisible: false
  };

  function el(id) {
    return document.getElementById(id);
  }

  function setText(id, value) {
    var node = el(id);
    if (node) {
      node.textContent = value;
    }
  }

  function setStatus(text, kind) {
    var line = el("status-line");
    if (!line) {
      return;
    }
    line.textContent = text;
    if (kind) {
      line.setAttribute("data-state", kind);
    } else {
      line.removeAttribute("data-state");
    }
  }

  function setQrNote(text, kind) {
    var note = el("qr-note");
    if (!note) {
      return;
    }
    note.textContent = text;
    if (kind === "error") {
      note.setAttribute("data-state", "error");
    } else {
      note.removeAttribute("data-state");
    }
  }

  // 教程页的三个出口都先写标记：本标签页之后打开 /ui 不会再被弹回来
  function markOnboarded() {
    try {
      window.sessionStorage.setItem(ONBOARDED_KEY, "1");
    } catch (err) {
      // 隐私模式下 sessionStorage 可能被拒；跳转仍然要生效
    }
  }

  // ---------- token ----------

  function renderToken() {
    var node = el("val-token");
    var toggle = el("token-toggle");
    if (!node || !toggle) {
      return;
    }
    if (!state.token) {
      node.textContent = "（未设置）";
      toggle.disabled = true;
      toggle.textContent = "显示";
      toggle.setAttribute("aria-pressed", "false");
      return;
    }
    node.textContent = state.tokenVisible ? state.token : "••••••••••••";
    toggle.disabled = false;
    toggle.textContent = state.tokenVisible ? "隐藏" : "显示";
    toggle.setAttribute("aria-pressed", state.tokenVisible ? "true" : "false");
  }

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

  async function copyText(text) {
    if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
      try {
        await navigator.clipboard.writeText(text);
        return;
      } catch (err) {
        // 没有用户手势 / 权限被拒时继续走兜底
      }
    }
    if (!fallbackCopy(text)) {
      throw new Error("浏览器拒绝了剪贴板访问");
    }
  }

  async function copyToken(button) {
    if (!state.token) {
      return;
    }
    var original = button.textContent;
    button.disabled = true;
    try {
      await copyText(state.token);
      button.textContent = "已复制";
    } catch (err) {
      // 复制失败时直接把 token 显示出来，让用户手动选中
      state.tokenVisible = true;
      renderToken();
      button.textContent = "请手动选中复制";
    }
    window.setTimeout(function () {
      button.disabled = false;
      button.textContent = original;
    }, 1800);
  }

  // ---------- 顶部状态 ----------

  function fillStatus(status) {
    state.status = status;
    state.token = typeof status.token === "string" ? status.token : "";
    setText("val-pcname", status.pcName || "—");
    setText("val-host", status.host || "—");
    setText("val-port", status.port === undefined || status.port === null ? "—" : String(status.port));
    setText("port-hint", status.port === undefined || status.port === null ? "8765" : String(status.port));
    renderToken();

    if (state.token) {
      var portText =
        status.port === undefined || status.port === null ? "—" : String(status.port);
      setStatus("已读取电脑端配置：" + (status.pcName || "本机") + " · 服务端口 " + portText + "。", "ok");
    } else {
      setStatus(
        "已读取配置，但 token 是空的：手机端会无法连接。请先到设置页生成一个 token。",
        "error"
      );
    }
  }

  async function loadStatus() {
    try {
      var response = await fetch("/api/status", {
        headers: { Accept: "application/json" },
        cache: "no-store"
      });
      var payload = null;
      try {
        payload = await response.json();
      } catch (err) {
        payload = null;
      }
      if (!response.ok || !payload) {
        setStatus("读不到电脑端配置（HTTP " + response.status + "），请确认 DeskLink 还在运行。", "error");
        return;
      }
      fillStatus(payload);
    } catch (err) {
      setStatus("连不上电脑端控制台，请确认 DeskLink 还在运行，然后刷新本页。", "error");
      setQrNote("读不到配置，暂时无法生成二维码。", "error");
    }
  }

  // ---------- 二维码 ----------

  function showQrStage() {
    var stage = el("qr-stage");
    var button = el("qr-button");
    var hide = el("qr-hide");
    if (!stage || !button || !hide) {
      return;
    }
    stage.hidden = false;
    hide.hidden = false;
    button.hidden = true;
  }

  async function loadQr() {
    var button = el("qr-button");
    var img = el("qr-img");
    if (!button || !img) {
      return;
    }
    // 已经生成过：只是重新显示，避免重复请求（后端 1 秒限流）
    if (img.getAttribute("src")) {
      showQrStage();
      return;
    }

    button.disabled = true;
    button.textContent = "正在生成…";
    setQrNote("正在生成二维码……", "");
    try {
      var response = await fetch("/api/qr", {
        headers: { Accept: "application/json" },
        cache: "no-store"
      });
      var payload = null;
      try {
        payload = await response.json();
      } catch (err) {
        payload = null;
      }
      if (!response.ok || !payload || !payload.pngDataUrl) {
        var reason =
          payload && typeof payload.message === "string" && payload.message
            ? payload.message
            : "二维码生成失败（HTTP " + response.status + "）";
        setQrNote(reason, "error");
        return;
      }
      img.src = payload.pngDataUrl;
      showQrStage();
      setQrNote("二维码已显示，扫完请点「收起」。它包含 token，请勿截图分享。", "");
    } catch (err) {
      setQrNote("连不上控制台，二维码没有生成成功。请确认 DeskLink 还在运行后重试。", "error");
    } finally {
      button.disabled = false;
      button.textContent = "显示二维码";
    }
  }

  function hideQr() {
    var stage = el("qr-stage");
    var button = el("qr-button");
    var hide = el("qr-hide");
    if (!stage || !button || !hide) {
      return;
    }
    stage.hidden = true;
    hide.hidden = true;
    button.hidden = false;
    setQrNote("二维码已收起。需要再次扫码时点「显示二维码」。", "");
  }

  // ---------- 绑定 ----------

  function bind() {
    var tokenToggle = el("token-toggle");
    if (tokenToggle) {
      tokenToggle.addEventListener("click", function () {
        state.tokenVisible = !state.tokenVisible;
        renderToken();
      });
    }

    var tokenCopy = el("token-copy");
    if (tokenCopy) {
      tokenCopy.addEventListener("click", function () {
        copyToken(tokenCopy);
      });
    }

    var qrButton = el("qr-button");
    if (qrButton) {
      qrButton.addEventListener("click", loadQr);
    }

    var qrHide = el("qr-hide");
    if (qrHide) {
      qrHide.addEventListener("click", hideQr);
    }

    var enter = el("enter-console");
    if (enter) {
      enter.addEventListener("click", function () {
        markOnboarded();
        window.location.href = "/ui";
      });
    }

    // 三个「离开教程页」的链接：写上标记再跳，避免首页按 firstRun 把用户弹回来
    ["skip-link", "settings-link", "settings-link-2"].forEach(function (id) {
      var link = el(id);
      if (link) {
        link.addEventListener("click", markOnboarded);
      }
    });
  }

  bind();
  loadStatus();
})();
