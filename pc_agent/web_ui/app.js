/* DeskLink 控制台前端骨架（任务 27）
 *
 * 这个文件只做两件事：tab 切换 + 一个最小的 API 封装。
 * 任务 28（面板）与任务 29（设置）只许新增自己的页面文件，不许改下面这几个函数的签名：
 *   apiGet(path)          读 JSON
 *   apiPut(path, body)    发 PUT
 *   apiPost(path, body)   发 POST
 *   activateTab(name)     切到某个 tab（"panel" / "settings"）
 * 颜色一律用 CSS 变量（tokens.css 是唯一来源），本文件不出现任何色值。
 */
"use strict";

(function () {
  var TAB_NAMES = ["panel", "settings"];

  // 把后端返回的中文 message 变成 Error，页面只要 try/catch 就能显示原因
  function buildError(response, payload) {
    var message = "";
    if (payload && typeof payload.message === "string" && payload.message) {
      message = payload.message;
    } else {
      message = "请求失败：HTTP " + response.status;
    }
    var error = new Error(message);
    error.status = response.status;
    error.payload = payload;
    return error;
  }

  async function parseResponse(response) {
    var text = await response.text();
    var payload = null;
    if (text) {
      try {
        payload = JSON.parse(text);
      } catch (err) {
        payload = null;
      }
    }
    if (!response.ok) {
      throw buildError(response, payload);
    }
    return payload;
  }

  async function apiGet(path) {
    var response = await fetch(path, {
      headers: { Accept: "application/json" },
      cache: "no-store"
    });
    return parseResponse(response);
  }

  async function apiPut(path, body) {
    var response = await fetch(path, {
      method: "PUT",
      headers: { "Content-Type": "application/json", Accept: "application/json" },
      body: JSON.stringify(body === undefined ? {} : body)
    });
    return parseResponse(response);
  }

  async function apiPost(path, body) {
    var response = await fetch(path, {
      method: "POST",
      headers: { "Content-Type": "application/json", Accept: "application/json" },
      body: JSON.stringify(body === undefined ? {} : body)
    });
    return parseResponse(response);
  }

  function activateTab(name) {
    if (TAB_NAMES.indexOf(name) === -1) {
      name = "panel";
    }
    var buttons = document.querySelectorAll("[data-tab]");
    for (var i = 0; i < buttons.length; i += 1) {
      var active = buttons[i].getAttribute("data-tab") === name;
      buttons[i].setAttribute("aria-selected", active ? "true" : "false");
      buttons[i].tabIndex = active ? 0 : -1;
    }
    for (var j = 0; j < TAB_NAMES.length; j += 1) {
      var panel = document.getElementById("tab-" + TAB_NAMES[j]);
      if (panel) {
        panel.hidden = TAB_NAMES[j] !== name;
      }
    }
    if (window.location.hash !== "#" + name) {
      history.replaceState(null, "", "#" + name);
    }
    // 通知后续任务的页面：切到哪个 tab 了，方便它们按需拉数据 / 做未保存确认
    document.dispatchEvent(new CustomEvent("desklink:tabchange", { detail: { tab: name } }));
  }

  function bindTabs() {
    var buttons = document.querySelectorAll("[data-tab]");
    for (var i = 0; i < buttons.length; i += 1) {
      (function (button) {
        button.addEventListener("click", function () {
          activateTab(button.getAttribute("data-tab"));
        });
        button.addEventListener("keydown", function (event) {
          if (event.key !== "ArrowLeft" && event.key !== "ArrowRight") {
            return;
          }
          event.preventDefault();
          var current = button.getAttribute("data-tab");
          var index = TAB_NAMES.indexOf(current);
          var step = event.key === "ArrowRight" ? 1 : TAB_NAMES.length - 1;
          var next = TAB_NAMES[(index + step) % TAB_NAMES.length];
          activateTab(next);
          var target = document.querySelector('[data-tab="' + next + '"]');
          if (target) {
            target.focus();
          }
        });
      })(buttons[i]);
    }
  }

  function initialTab() {
    var hash = (window.location.hash || "").replace("#", "");
    return TAB_NAMES.indexOf(hash) === -1 ? "panel" : hash;
  }

  // 给任务 28/29 的脚本用；签名一旦定下不要再改
  window.DeskLink = {
    apiGet: apiGet,
    apiPut: apiPut,
    apiPost: apiPost,
    activateTab: activateTab
  };

  document.addEventListener("DOMContentLoaded", function () {
    bindTabs();
    activateTab(initialTab());
  });
})();
