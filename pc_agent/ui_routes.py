"""控制台站点路由（任务 27）。

**两个站点互不影响**：本文件只挂在控制台站点 127.0.0.1:8766 上；服务站点 0.0.0.0:8765
仍由 main.build_app() 提供 /ws 与 /status（Bearer token 鉴权一个字没改）。

安全边界
--------
控制台能改配置、能停服务，所以只允许本机访问：每个路由第一步都过 is_local_request()，
只接受 127.0.0.1 / ::1 / ::ffff:127.0.0.1，其它来源一律 403，中文提示
「本控制台只允许在本机通过 127.0.0.1 打开」。**不走向手机那套 Bearer token**。

接口契约（字段名冻结，任务 28 面板页 / 任务 29 设置页按这里实现）
----------------------------------------------------------------
GET  /                     302 跳 /ui
GET  /ui                   控制台页面（web_ui/index.html）
GET  /ui/{file}            静态文件，只允许 .html/.js/.css/.svg/.png，防目录穿越
GET  /api/status           {running, pcName, host, port, token, readyPort, peers,
                            powerState, agentVersion, logPath,
                            firstRun, elevated, canSubscribe1074}   ← 后三个由任务 90D 增加
GET  /api/config           当前 config.json 的全部字段（原样 JSON）
PUT  /api/config           校验后原子写回 config.json -> {ok, message, restartRequired}
POST /api/service          body {"action":"start"|"stop"|"restart"} -> {ok, message, status}
GET  /api/logs?tail=N      最近 N 行日志，默认 100、上限 500 -> {ok, lines[], tail, logPath}
DELETE /api/logs           清空日志文件 -> {ok, message, logPath}
GET  /api/qr               {payload, pngDataUrl}（纯 Python 生成二维码；1 秒内重复请求返回 429）
GET  /api/autostart        {ok, enabled, command, keyPath}
PUT  /api/autostart        body {"enabled": true|false} -> {ok, enabled, command, message, keyPath}
POST /api/elevate          「以管理员身份重启」-> {ok, message, code, elevated, ...}
                           用户点 UAC「否」时返回中文原因且服务不崩（任务 90D）

写配置的两条硬约束：
1. 先校验再落盘：端口 1–65535、token 只允许 [A-Za-z0-9_-]、就绪端口 1–65535，
   其余字段交给 config.parse_config() 深度校验；不合法直接 400，原文件一个字不动。
2. 原子写：tempfile 建临时文件 -> json.dump -> fsync -> os.replace()。中途失败删临时文件。
"""

from __future__ import annotations

import html
import ipaddress
import json
import logging
import os
import re
import sys
import tempfile
import time
from functools import partial
from pathlib import Path
from typing import Any
from urllib.parse import quote

from aiohttp import web

import autostart
import elevate
import power
import qr
from config import AgentConfig, ConfigError, load_config, parse_config
from runtime import AgentRuntime, AgentStartError

log = logging.getLogger("desklink.ui")

# 控制台站点固定绑回环地址，端口固定 8766（不暴露到局域网等于不交出控制权）
CONSOLE_HOST = "127.0.0.1"
CONSOLE_PORT = 8766

def _web_dir() -> Path:
    """控制台前端目录，查找顺序（任务 31）：

    1. `sys._MEIPASS/web_ui` —— 打包成 exe 后，文件是 spec 的 datas 解出来的副本；
    2. `Path(__file__).parent/web_ui` —— 源码运行时（以及任何没打包的场合）。

    打包后 `__file__` 落在临时解包目录，直接用会指错地方（页面就 404），
    所以必须先认 `sys._MEIPASS`；它不存在时再退回脚本同级目录。
    """
    meipass = getattr(sys, "_MEIPASS", None)
    if meipass:
        packaged = Path(meipass) / "web_ui"
        if packaged.is_dir():
            return packaged
    return Path(__file__).resolve().parent / "web_ui"


# 前端静态资源目录（打包成 exe 后也能找到，查找顺序见 _web_dir）
WEB_DIR = _web_dir()

# 只允许这几种后缀；其它一律 403（.py/.json/.ini 之类不给下载）
ALLOWED_SUFFIXES = {".html", ".js", ".css", ".svg", ".png"}

# 后缀 -> MIME。不用 FileResponse 是为了把 .js 的 Content-Type 钉死成规范要求的
# application/javascript（部分 Python/Windows 环境会猜成 text/plain）
MIME_TYPES = {
    ".html": "text/html",
    ".js": "application/javascript",
    ".css": "text/css",
    ".svg": "image/svg+xml",
    ".png": "image/png",
}

# 控制台自己认的「就绪端口」：手机用它判断电脑是否已开机完成。
# 本机实测 445（SMB）比 3389 可靠（执行进度.md 第 9A 条），config.json 里可以覆盖。
DEFAULT_READY_PORT = 445

DEFAULT_LOG_TAIL = 100
MAX_LOG_TAIL = 500

# 二维码最小请求间隔（秒）。本机控制台风险低，但页面被脚本轮询时会反复生成图片，加一道闸。
QR_MIN_INTERVAL_SECONDS = 1.0

# 允许的来源地址（规范化之后比较）
LOCAL_ADDRESSES = {"127.0.0.1", "::1"}

FORBIDDEN_TEXT = "本控制台只允许在本机通过 127.0.0.1 打开"

# token 只允许字母、数字、下划线、短横线（与手机端填写习惯一致）
TOKEN_PATTERN = re.compile(r"^[A-Za-z0-9_-]*$")

SERVICE_ACTIONS = ("start", "stop", "restart")

# 错误页模板：颜色全部引用 /ui/tokens.css 的变量，本文件里不出现裸色值
_PAGE_TEMPLATE = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>__TITLE__</title>
<link rel="stylesheet" href="/ui/tokens.css">
<style>
  /* 每个 var() 都带系统色兜底：局域网来源打开 403 页时拿不到 tokens.css，页面也必须清晰可读；
     这里仍然不出现任何裸色值（Canvas / CanvasText / GrayText / LinkText 是 CSS 系统色） */
  body { box-sizing: border-box; margin: 0; min-height: 100vh; display: grid; place-items: center; padding: var(--space-6, 24px); background: var(--bg, Canvas); color: var(--text, CanvasText); font-family: var(--font-sans, system-ui, sans-serif); }
  .card { box-sizing: border-box; width: 100%; max-width: 560px; padding: var(--space-8, 32px); background: var(--surface, Canvas); border: 1px solid var(--border, GrayText); border-radius: var(--radius-md, 8px); }
  .code { margin: 0 0 var(--space-3, 12px); font-size: var(--font-28, 28px); color: var(--accent, LinkText); font-variant-numeric: tabular-nums; }
  h1 { margin: 0 0 var(--space-3, 12px); font-size: var(--font-20, 20px); }
  p { margin: 0 0 var(--space-2, 8px); font-size: var(--font-14, 14px); line-height: 1.7; color: var(--text-muted, GrayText); }
  .hint { color: var(--text-muted, GrayText); }
</style>
</head>
<body>
  <main class="card">
    <p class="code">__CODE__</p>
    <h1>__HEADING__</h1>
    <p>__MESSAGE__</p>
    <p class="hint">__HINT__</p>
  </main>
</body>
</html>
"""


# ---------- 来源 IP 判定 ----------

def normalize_remote(remote: Any) -> str | None:
    """把 aiohttp 给的来源地址规范化：IPv4 映射的 IPv6（::ffff:127.0.0.1）还原成 IPv4。"""
    if remote is None:
        return None
    text = str(remote).strip()
    if not text:
        return None
    if text.startswith("[") and text.endswith("]"):
        text = text[1:-1]
    try:
        address = ipaddress.ip_address(text)
    except ValueError:
        return None
    if isinstance(address, ipaddress.IPv6Address) and address.ipv4_mapped is not None:
        return str(address.ipv4_mapped)
    return str(address)


def is_local_request(request: Any) -> bool:
    """控制台的唯一门禁：来源必须是本机回环地址。"""
    return normalize_remote(getattr(request, "remote", None)) in LOCAL_ADDRESSES


# ---------- 响应小工具 ----------

def _json(data: Any, status: int = 200, headers: dict[str, str] | None = None) -> web.Response:
    """统一用 UTF-8 中文输出，避免 curl 里看到 \\uXXXX 转义。"""
    return web.json_response(
        data,
        status=status,
        headers=headers,
        dumps=lambda value: json.dumps(value, ensure_ascii=False),
    )


def _page(status: int, code: str, heading: str, message: str, hint: str = "") -> web.Response:
    """生成带令牌样式的错误页（403 / 404 / 500 共用）。"""
    body = (
        _PAGE_TEMPLATE.replace("__TITLE__", heading + " · DeskLink 控制台")
        .replace("__CODE__", html.escape(code))
        .replace("__HEADING__", html.escape(heading))
        .replace("__MESSAGE__", html.escape(message))
        .replace("__HINT__", html.escape(hint))
    )
    return web.Response(
        text=body,
        status=status,
        content_type="text/html",
        charset="utf-8",
        headers={"Cache-Control": "no-store"},
    )


def forbidden_page(request: Any, *, reason: str = "") -> web.Response:
    """403 页面。文案固定为 FORBIDDEN_TEXT，reason 用来说明具体被拦的原因。"""
    remote = str(getattr(request, "remote", "") or "未知")
    hint = "来源 IP：{}。如果你确实在本机，请用 http://127.0.0.1:8766/ui 打开。".format(remote)
    if reason:
        hint = reason + "。" + hint
    return _page(403, "403 · 拒绝访问", "本控制台只允许在本机打开", FORBIDDEN_TEXT, hint)


def not_found_page(message: str) -> web.Response:
    """404 页面。"""
    return _page(404, "404 · 找不到", "找不到这个页面", message, "请回到 /ui 首页重新操作。")


def _error_page(message: str) -> web.Response:
    """500 页面（静态文件读不到等）。"""
    return _page(500, "500 · 出错了", "控制台内部错误", message, "详情见 logs/agent.log。")


def _deny(request: Any, *, as_json: bool) -> web.Response | None:
    """非本机请求统一在这里拦掉；返回 None 表示放行。"""
    if is_local_request(request):
        return None
    log.warning(
        "控制台请求被拒绝：remote=%s path=%s（只允许本机 127.0.0.1）",
        getattr(request, "remote", None),
        getattr(request, "path", ""),
    )
    if as_json:
        return _json({"ok": False, "error": "forbidden", "message": FORBIDDEN_TEXT}, status=403)
    return forbidden_page(request)


def _static_response(suffix: str, data: bytes) -> web.Response:
    """按后缀返回静态文件，文本类强制 UTF-8。"""
    content_type = MIME_TYPES.get(suffix.lower(), "application/octet-stream")
    headers = {"X-Content-Type-Options": "nosniff", "Cache-Control": "no-store"}
    if content_type.startswith("text/") or content_type in ("application/javascript", "image/svg+xml"):
        return web.Response(body=data, content_type=content_type, charset="utf-8", headers=headers)
    return web.Response(body=data, content_type=content_type, headers=headers)


def check_static_name(name: str) -> str | None:
    """校验 /ui/{file} 里的文件名：只允许单层文件名 + 白名单后缀。

    返回 None 表示不合法（含路径分隔符、盘符、以点开头、后缀不在白名单）。
    真正的目录穿越由 _resolve_static() 再做一次 resolve + 父目录比对兜底。
    """
    text = str(name or "")
    if not text or text != text.strip() or len(text) > 120:
        return None
    if any(ch in text for ch in ("/", "\\", ":", "\x00")):
        return None
    if text in (".", "..") or text.startswith("."):
        return None
    if Path(text).suffix.lower() not in ALLOWED_SUFFIXES:
        return None
    return text


def _resolve_static(name: str) -> Path | None:
    """把合法文件名解析成 web_ui 下的真实文件；不存在或越界返回 None。"""
    candidate = (WEB_DIR / name).resolve()
    try:
        candidate.relative_to(WEB_DIR.resolve())
    except ValueError:
        return None
    if not candidate.is_file():
        return None
    return candidate


# ---------- 控制台运行期状态 ----------

class ConsoleState:
    """被所有路由共享的控制台状态。config 保存成功后会换成新对象。"""

    def __init__(
        self, *, runtime: AgentRuntime, config_path: str | Path, log_path: str | Path, config: AgentConfig
    ) -> None:
        self.runtime = runtime
        self.config_path = Path(config_path)
        self.log_path = Path(log_path)
        self.config = config
        # 最近一次生成二维码的单调时钟时间（用于 /api/qr 的 1 秒限流）
        self.qr_last_at = 0.0

    def effective_config(self) -> AgentConfig:
        """服务在跑就用它实际使用的配置，否则用内存里最新的（保存过的）配置。"""
        return self.runtime.current_config or self.config

    def read_raw_config(self) -> dict[str, Any]:
        """按原样读 config.json（保留未知字段，如 readyPort）。"""
        try:
            text = self.config_path.read_text(encoding="utf-8-sig")
        except OSError as exc:
            raise ConfigError("读取配置文件失败：{}（{}）".format(self.config_path, exc)) from exc
        try:
            raw = json.loads(text)
        except json.JSONDecodeError as exc:
            raise ConfigError(
                "配置文件不是合法 JSON：{} 第 {} 行第 {} 列（{}）".format(
                    self.config_path, exc.lineno, exc.colno, exc.msg
                )
            ) from exc
        if not isinstance(raw, dict):
            raise ConfigError("配置文件根节点必须是 JSON 对象")
        return raw

    def reload(self) -> AgentConfig:
        """从磁盘重读配置（启动/重启服务前调用，让刚保存的修改立即生效）。"""
        self.config = load_config(self.config_path)
        return self.config


# Application 里存 ConsoleState 的键（aiohttp 3.9+ 推荐 AppKey，避免字符串键撞车）
CONSOLE_STATE_KEY: web.AppKey[ConsoleState] = web.AppKey("console_state", ConsoleState)


# ---------- 配置写入 ----------

def ready_port_of(raw: dict[str, Any]) -> int:
    """从原始配置里取就绪端口；没写或写坏了就退回 445。"""
    value = raw.get("readyPort", DEFAULT_READY_PORT)
    if isinstance(value, bool) or not isinstance(value, int) or not 1 <= value <= 65535:
        return DEFAULT_READY_PORT
    return value


def _deep_merge(base: dict[str, Any], patch: dict[str, Any]) -> dict[str, Any]:
    """递归合并（debug / collectors 这类嵌套对象按字段合并，不整块覆盖）。"""
    merged = dict(base)
    for key, value in patch.items():
        if isinstance(value, dict) and isinstance(merged.get(key), dict):
            merged[key] = _deep_merge(merged[key], value)
        else:
            merged[key] = value
    return merged


def _check_port_value(value: Any, label: str) -> None:
    """端口校验：bool 不算整数（True 会被当成 1，必须挡掉）。"""
    if isinstance(value, bool) or not isinstance(value, int):
        raise ConfigError("{} 必须是 1–65535 的整数，当前是 {!r}".format(label, value))
    if not 1 <= value <= 65535:
        raise ConfigError("{} 必须在 1–65535 之间，当前是 {}".format(label, value))


def validate_config_patch(current: dict[str, Any], patch: dict[str, Any]) -> dict[str, Any]:
    """校验改动并返回合并后的完整配置（不落盘）。"""
    if not isinstance(patch, dict):
        raise ConfigError("请求体必须是 JSON 对象")
    merged = _deep_merge(current, patch)

    token = merged.get("token")
    if not isinstance(token, str):
        raise ConfigError("token 必须是字符串")
    if not TOKEN_PATTERN.fullmatch(token):
        raise ConfigError("token 只能包含字母、数字、下划线 _ 和短横线 -（不能有空格或别的符号）")

    _check_port_value(merged.get("port"), "port（服务端口）")
    if "readyPort" in merged:
        _check_port_value(merged.get("readyPort"), "readyPort（就绪端口）")
    return merged


def _replace_file(source: str, target: Path) -> None:
    """单独包一层 os.replace，单测可以把它换成「替换瞬间失败」来验证原文件不受影响。"""
    os.replace(source, target)


def atomic_write_json(path: str | Path, data: dict[str, Any]) -> None:
    """原子写 JSON：临时文件写完并 fsync 后再 os.replace，中途失败不会留下半个文件。"""
    target = Path(path)
    target.parent.mkdir(parents=True, exist_ok=True)
    temp_name = ""
    try:
        descriptor, temp_name = tempfile.mkstemp(
            prefix="." + target.name + ".", suffix=".tmp", dir=str(target.parent)
        )
        with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as handle:
            json.dump(data, handle, ensure_ascii=False, indent=2)
            handle.write("\n")
            handle.flush()
            os.fsync(handle.fileno())
        _replace_file(temp_name, target)
        temp_name = ""  # 已经替换成功，临时文件不存在了，不用再删
    finally:
        if temp_name:
            try:
                os.remove(temp_name)
            except OSError:
                pass


def _service_snapshot(config: AgentConfig) -> tuple[Any, ...]:
    """服务端真正会读取的字段快照；readyPort 只影响面板显示，不算「需要重启」。"""
    return (config.token, config.port, config.pc_name, config.log_level, config.debug, config.afterburner)


# ---------- 数据查询 ----------

def tail_lines(path: str | Path, count: int) -> list[str]:
    """读文件最后 count 行（从尾部按块倒读，不把整个日志读进内存）。"""
    target = Path(path)
    if count <= 0 or not target.is_file():
        return []
    block = 64 * 1024
    with target.open("rb") as handle:
        handle.seek(0, os.SEEK_END)
        position = handle.tell()
        data = b""
        while position > 0 and data.count(b"\n") <= count:
            step = min(block, position)
            position -= step
            handle.seek(position)
            data = handle.read(step) + data
    text = data.decode("utf-8", errors="replace")
    lines = text.splitlines()
    return lines[-count:]


def clear_log_file(path: str | Path) -> bool:
    """把日志文件清空（截断为 0 字节）。文件不存在返回 False，不算错误。"""
    target = Path(path)
    if not target.is_file():
        return False
    # 日志 handler 以追加方式持有同一个文件；截断不会影响它后续继续追加
    with target.open("w", encoding="utf-8"):
        pass
    return True


def is_first_run(state: ConsoleState) -> bool:
    """是否「首次运行」：只看 config.json 是否存在（任务 90D / 90E 的唯一判据）。

    不引入新配置字段、不看版本号、不写标记文件——90E 的教程页就按这个字段决定跳不跳。
    文件存在但内容坏了不算首启（那是「配置错误」，应该让用户去改，而不是当新用户）。
    """
    try:
        return not state.config_path.exists()
    except OSError:
        # 路径都查不了（极端权限问题）时按首启处理：让教程页出来，总比什么都不提示好
        return True


def status_payload(state: ConsoleState) -> dict[str, Any]:
    """GET /api/status 的完整响应体（字段名冻结，顺序按任务书写）。

    任务 90D 在末尾追加三个字段（只增不改，旧字段名与顺序都保留）：
    - firstRun：没有 config.json 时为 true（90E 据此跳教程页）；
    - elevated：当前进程是否管理员（只读查询，失败按 false）；
    - canSubscribe1074：power.py 的最近一次订阅结果（false 时 90E 显示「以管理员重启」）。
    """
    config = state.effective_config()
    try:
        raw = state.read_raw_config()
    except ConfigError:
        raw = {}
    runtime_status = state.runtime.status()
    return {
        "running": runtime_status["running"],
        "pcName": config.effective_pc_name,
        "host": runtime_status["host"],
        "port": config.port,
        "token": config.token,
        "readyPort": ready_port_of(raw),
        "peers": runtime_status["peers"],
        "powerState": runtime_status["powerState"],
        "agentVersion": runtime_status["agentVersion"],
        "logPath": str(state.log_path),
        # ---- 任务 90D 新增（v0.12 首启与免提权）----
        "firstRun": is_first_run(state),
        "elevated": elevate.is_elevated(),
        "canSubscribe1074": power.can_subscribe_1074(),
    }


async def _read_json_object(request: web.Request) -> dict[str, Any] | web.Response:
    """读请求体并解析成 JSON 对象；出错时直接返回一个 400 响应。"""
    try:
        text = await request.text()
    except Exception as exc:  # noqa: BLE001 - 请求体读取失败按客户端错误处理
        return _json({"ok": False, "message": "读取请求体失败：{}".format(exc)}, status=400)
    text = text.strip()
    if not text:
        return _json({"ok": False, "message": "请求体不能为空，需要 JSON 对象"}, status=400)
    try:
        payload = json.loads(text)
    except json.JSONDecodeError as exc:
        return _json(
            {"ok": False, "message": "请求体不是合法 JSON：第 {} 行第 {} 列（{}）".format(exc.lineno, exc.colno, exc.msg)},
            status=400,
        )
    if not isinstance(payload, dict):
        return _json({"ok": False, "message": "请求体必须是 JSON 对象"}, status=400)
    return payload


# ---------- 页面路由 ----------

async def handle_root(request: web.Request, *, state: ConsoleState) -> web.Response:
    """GET /：跳转到 /ui。"""
    denied = _deny(request, as_json=False)
    if denied is not None:
        return denied
    return web.Response(status=302, headers={"Location": "/ui", "Cache-Control": "no-store"})


async def handle_index(request: web.Request, *, state: ConsoleState) -> web.Response:
    """GET /ui：返回控制台页面骨架。"""
    denied = _deny(request, as_json=False)
    if denied is not None:
        return denied
    index_path = WEB_DIR / "index.html"
    try:
        data = index_path.read_bytes()
    except OSError as exc:
        log.error("读不到控制台页面 %s：%s", index_path, exc)
        return _error_page("读不到控制台页面文件：{}".format(index_path))
    return _static_response(".html", data)


async def handle_static(request: web.Request, *, state: ConsoleState) -> web.Response:
    """GET /ui/{file}：只发白名单后缀的静态文件。"""
    denied = _deny(request, as_json=False)
    if denied is not None:
        return denied
    name = check_static_name(request.match_info.get("file", ""))
    if name is None:
        return forbidden_page(request, reason="只允许 .html / .js / .css / .svg / .png 这几种静态文件，且不能带目录")
    path = _resolve_static(name)
    if path is None:
        return not_found_page("找不到静态文件：{}".format(request.match_info.get("file", "")))
    try:
        data = path.read_bytes()
    except OSError as exc:
        log.error("读取静态文件失败 %s：%s", path, exc)
        return _error_page("读取静态文件失败：{}".format(name))
    return _static_response(path.suffix, data)


# ---------- API 路由 ----------

async def handle_status(request: web.Request, *, state: ConsoleState) -> web.Response:
    """GET /api/status。"""
    denied = _deny(request, as_json=True)
    if denied is not None:
        return denied
    return _json(status_payload(state))


async def handle_get_config(request: web.Request, *, state: ConsoleState) -> web.Response:
    """GET /api/config：原样返回 config.json 里的全部字段。"""
    denied = _deny(request, as_json=True)
    if denied is not None:
        return denied
    try:
        return _json(state.read_raw_config())
    except ConfigError as exc:
        return _json({"ok": False, "message": str(exc)}, status=500)


async def handle_put_config(request: web.Request, *, state: ConsoleState) -> web.Response:
    """PUT /api/config：校验 -> 原子写盘 -> 返回是否需要重启。"""
    denied = _deny(request, as_json=True)
    if denied is not None:
        return denied

    payload = await _read_json_object(request)
    if isinstance(payload, web.Response):
        return payload

    try:
        current = state.read_raw_config()
        merged = validate_config_patch(current, payload)
        new_config = parse_config(merged, source=state.config_path)
    except ConfigError as exc:
        # 校验失败：原文件一个字节都不动
        return _json({"ok": False, "message": str(exc), "restartRequired": False}, status=400)

    try:
        old_config = parse_config(current, source=state.config_path)
    except ConfigError:
        old_config = None  # 原文件本来就坏了：只要能保存成功，就算需要重启

    try:
        atomic_write_json(state.config_path, merged)
    except OSError as exc:
        log.error("写入配置失败：%s", exc)
        return _json(
            {"ok": False, "message": "写入配置文件失败：{}（原文件未改动）".format(exc), "restartRequired": False},
            status=500,
        )

    restart_required = old_config is None or _service_snapshot(old_config) != _service_snapshot(new_config)
    state.config = new_config
    log.info("配置已更新：%s（restartRequired=%s）", state.config_path, restart_required)
    message = "配置已保存，需要重启服务才生效" if restart_required else "配置已保存"
    return _json({"ok": True, "message": message, "restartRequired": restart_required})


async def handle_service(request: web.Request, *, state: ConsoleState) -> web.Response:
    """POST /api/service：启动 / 停止 / 重启服务站点（控制台站点不受影响）。"""
    denied = _deny(request, as_json=True)
    if denied is not None:
        return denied

    payload = await _read_json_object(request)
    if isinstance(payload, web.Response):
        return payload

    action = payload.get("action")
    if action not in SERVICE_ACTIONS:
        return _json(
            {"ok": False, "message": "action 只能是 start / stop / restart", "status": status_payload(state)},
            status=400,
        )

    runtime = state.runtime
    try:
        if action == "start":
            if runtime.running:
                message = "服务已经在运行"
            else:
                await runtime.start(state.reload())
                message = "服务已启动"
        elif action == "stop":
            if not runtime.running:
                message = "服务本来就没有在运行"
            else:
                await runtime.stop()
                message = "服务已停止"
        else:
            config = state.reload()
            await runtime.stop()
            await runtime.start(config)
            message = "服务已重启"
    except (AgentStartError, ConfigError) as exc:
        log.error("启停服务失败（action=%s）：%s", action, exc)
        return _json({"ok": False, "message": str(exc), "status": status_payload(state)}, status=500)
    except Exception as exc:  # noqa: BLE001 - 兜底：页面必须能拿到中文原因
        log.exception("启停服务出现未预期错误（action=%s）", action)
        return _json(
            {"ok": False, "message": "启停服务失败：{}".format(exc), "status": status_payload(state)},
            status=500,
        )

    log.info("控制台操作服务：%s -> %s", action, message)
    return _json({"ok": True, "message": message, "status": status_payload(state)})


async def handle_logs(request: web.Request, *, state: ConsoleState) -> web.Response:
    """GET /api/logs?tail=N：最近 N 行日志（默认 100，上限 500）。"""
    denied = _deny(request, as_json=True)
    if denied is not None:
        return denied

    raw_tail = request.query.get("tail")
    if raw_tail is None or raw_tail == "":
        tail = DEFAULT_LOG_TAIL
    else:
        try:
            tail = int(raw_tail)
        except (TypeError, ValueError):
            return _json({"ok": False, "message": "tail 必须是整数（默认 100，最大 500）"}, status=400)
        tail = max(1, min(tail, MAX_LOG_TAIL))

    lines = tail_lines(state.log_path, tail)
    return _json({"ok": True, "lines": lines, "tail": tail, "logPath": str(state.log_path)})


async def handle_clear_logs(request: web.Request, *, state: ConsoleState) -> web.Response:
    """DELETE /api/logs：清空日志文件（只清文件，不动内存里的日志配置）。"""
    denied = _deny(request, as_json=True)
    if denied is not None:
        return denied
    try:
        cleared = clear_log_file(state.log_path)
    except OSError as exc:
        log.error("清空日志失败：%s", exc)
        return _json(
            {"ok": False, "message": "清空日志失败：{}（文件可能正被其他程序占用）".format(exc)},
            status=500,
        )
    log.info("控制台清空了日志文件：%s", state.log_path)
    return _json(
        {
            "ok": True,
            "message": "日志已清空" if cleared else "日志文件还不存在，无需清空",
            "logPath": str(state.log_path),
        }
    )


async def handle_qr(request: web.Request, *, state: ConsoleState) -> web.Response:
    """GET /api/qr：给手机扫码用的配对二维码（payload + PNG data URL）。"""
    denied = _deny(request, as_json=True)
    if denied is not None:
        return denied

    # 1 秒限流：连续点两次「显示二维码」时第二次直接给 429，避免被脚本轮询
    now = time.monotonic()
    elapsed = now - state.qr_last_at
    if state.qr_last_at and elapsed < QR_MIN_INTERVAL_SECONDS:
        wait = QR_MIN_INTERVAL_SECONDS - elapsed
        return _json(
            {"ok": False, "message": "二维码请求太频繁，请 {:.1f} 秒后再试".format(wait)},
            status=429,
            headers={"Retry-After": str(max(1, int(wait + 0.999)))},
        )
    state.qr_last_at = now

    config = state.effective_config()
    host = str(state.runtime.status()["host"])
    payload = "desklink://connect?host={}&port={}&token={}".format(
        quote(host, safe=""), config.port, quote(config.token, safe="")
    )
    try:
        code = qr.encode(payload)
    except qr.QrError as exc:
        return _json({"ok": False, "message": "二维码生成失败：{}".format(exc)}, status=500)
    return _json({"payload": payload, "pngDataUrl": code.png_data_url()})


async def handle_get_autostart(request: web.Request, *, state: ConsoleState) -> web.Response:
    """GET /api/autostart：读开机自启状态。"""
    denied = _deny(request, as_json=True)
    if denied is not None:
        return denied
    try:
        enabled = autostart.is_enabled()
        command = autostart.stored_command() or autostart.describe()
    except autostart.AutostartError as exc:
        return _json(
            {"ok": False, "enabled": False, "message": str(exc), "keyPath": autostart.RUN_KEY_DISPLAY},
            status=500,
        )
    return _json(
        {"ok": True, "enabled": enabled, "command": command, "keyPath": autostart.RUN_KEY_DISPLAY}
    )


async def handle_put_autostart(request: web.Request, *, state: ConsoleState) -> web.Response:
    """PUT /api/autostart：开关开机自启（body 用 enabled，也兼容 action）。"""
    denied = _deny(request, as_json=True)
    if denied is not None:
        return denied

    payload = await _read_json_object(request)
    if isinstance(payload, web.Response):
        return payload

    if "enabled" in payload:
        target = payload.get("enabled")
    elif payload.get("action") in ("enable", "disable"):
        target = payload.get("action") == "enable"
    else:
        return _json(
            {"ok": False, "message": "请求体需要 {\"enabled\": true|false}，或 {\"action\": \"enable\"|\"disable\"}"},
            status=400,
        )
    if not isinstance(target, bool):
        return _json({"ok": False, "message": "enabled 必须是 true 或 false"}, status=400)

    try:
        if target:
            autostart.enable()
        else:
            autostart.disable()
        enabled = autostart.is_enabled()
        command = autostart.stored_command() or autostart.describe()
    except autostart.AutostartError as exc:
        return _json(
            {"ok": False, "enabled": target, "message": str(exc), "keyPath": autostart.RUN_KEY_DISPLAY},
            status=500,
        )

    log.info("开机自启已%s", "开启" if enabled else "关闭")
    return _json(
        {
            "ok": True,
            "enabled": enabled,
            "command": command,
            "message": "已开启开机自启" if enabled else "已关闭开机自启",
            "keyPath": autostart.RUN_KEY_DISPLAY,
        }
    )


async def handle_elevate(request: web.Request, *, state: ConsoleState) -> web.Response:
    """POST /api/elevate：请求以管理员身份重启自己（任务 90D）。

    三种结局都必须是「服务不崩、有中文原因」：
    - 已经是管理员：409 + 中文说明（不需要重启）；
    - 用户点了 UAC「否」：409 + 中文原因（code=cancelled）；
    - 其它失败：500 + 中文原因。

    成功时先把 JSON 响应写回浏览器，再由 elevate.schedule_self_exit() 安排本进程退出；
    系统会同时启动一个管理员权限的新实例（带 --silent）。旧进程退出后端口与互斥体
    由 Windows 自动释放，新实例随后接管。
    """
    denied = _deny(request, as_json=True)
    if denied is not None:
        return denied

    if elevate.is_elevated():
        message = "当前已经是管理员权限，无需重启"
        log.info("控制台请求提权重启：%s", message)
        return _json(
            {
                "ok": False,
                "code": "already_elevated",
                "message": message,
                "elevated": True,
                "canSubscribe1074": power.can_subscribe_1074(),
            },
            status=409,
        )

    try:
        result = elevate.relaunch_elevated()
    except Exception as exc:  # noqa: BLE001 - 提权失败绝不许拖垮控制台
        log.exception("以管理员身份重启时出现未预期异常")
        return _json(
            {
                "ok": False,
                "code": "failed",
                "message": "以管理员身份重启失败：{}".format(exc),
                "elevated": False,
                "canSubscribe1074": power.can_subscribe_1074(),
            },
            status=500,
        )

    if not result.ok:
        # 用户取消不是服务器故障，但也不是成功：用 409 让页面走「显示中文原因」的分支。
        status = 409 if result.code == "cancelled" else 500
        log.warning(
            "控制台请求提权重启未成功：%s（code=%s，ShellExecuteW 返回码=%d）",
            result.message,
            result.code,
            result.return_code,
        )
        return _json(
            {
                "ok": False,
                "code": result.code,
                "message": result.message,
                "elevated": False,
                "canSubscribe1074": power.can_subscribe_1074(),
                "returnCode": result.return_code,
            },
            status=status,
        )

    # 先安排退出，再把响应交给 aiohttp：本函数返回后响应会被写出，0.25 秒后才执行 os._exit。
    if not elevate.schedule_self_exit():
        log.error("已请求提权，但无法安排当前进程退出，请用户手动退出后重试")
        return _json(
            {
                "ok": False,
                "code": "exit_not_scheduled",
                "message": "已请求以管理员身份重启，但无法安排当前进程退出；请手动退出托盘后重新打开程序",
                "elevated": False,
                "canSubscribe1074": power.can_subscribe_1074(),
            },
            status=500,
        )

    log.info("控制台请求提权重启：%s；当前进程将在 %.2f 秒后退出", result.message, elevate.EXIT_DELAY_SECONDS)
    return _json(
        {
            "ok": True,
            "code": "ok",
            "message": result.message,
            "elevated": False,
            "canSubscribe1074": power.can_subscribe_1074(),
            "returnCode": result.return_code,
        }
    )


# ---------- 组装 ----------

def build_ui_app(
    *,
    runtime: AgentRuntime,
    config_path: str | Path,
    log_path: str | Path,
    config: AgentConfig,
) -> web.Application:
    """把控制台路由挂到一个新的 aiohttp Application 上（只挂 127.0.0.1:8766）。"""
    state = ConsoleState(runtime=runtime, config_path=config_path, log_path=log_path, config=config)
    app = web.Application(client_max_size=64 * 1024)
    app[CONSOLE_STATE_KEY] = state  # 便于测试与排查时取用

    app.router.add_get("/", partial(handle_root, state=state))
    app.router.add_get("/ui", partial(handle_index, state=state))
    app.router.add_get("/ui/{file}", partial(handle_static, state=state))
    app.router.add_get("/api/status", partial(handle_status, state=state))
    app.router.add_get("/api/config", partial(handle_get_config, state=state))
    app.router.add_put("/api/config", partial(handle_put_config, state=state))
    app.router.add_post("/api/service", partial(handle_service, state=state))
    app.router.add_get("/api/logs", partial(handle_logs, state=state))
    app.router.add_delete("/api/logs", partial(handle_clear_logs, state=state))
    app.router.add_get("/api/qr", partial(handle_qr, state=state))
    app.router.add_get("/api/autostart", partial(handle_get_autostart, state=state))
    app.router.add_put("/api/autostart", partial(handle_put_autostart, state=state))
    # 任务 90D：以管理员身份重启（用户点 UAC「否」时只返回中文原因，服务不崩）
    app.router.add_post("/api/elevate", partial(handle_elevate, state=state))
    return app
