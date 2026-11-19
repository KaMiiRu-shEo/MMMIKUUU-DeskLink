"""DeskLink PC Agent 入口（T0.3 / T1.2 / T1.7）。

单进程、无窗口、托盘常驻：

    python main.py --version          # 版本号
    python main.py --check-config     # 只校验配置
    python main.py                    # 首次运行：生成 config.json 并打开教程页；之后只起托盘
    python main.py --silent           # 开机自启用：不自动打开浏览器
    python main.py --no-tray          # 无托盘（排查用）

首启体验（任务 90E）
-------------------
「每次启动都弹配置面板」的修法是：**只有 config.json 不存在时才自动打开浏览器**
（而且直接打开首次配置教程页），配置已存在就安静地起托盘，控制台由托盘菜单打开。
没有 config.json 时不再直接报错退出，而是先生成一份带随机 token 的起始配置——
否则服务起不来、教程页也没有端口和 token 可看。

启动时还会调用 ``unblock.unblock_self()`` 删除自身的「网络标记」（Zone.Identifier），
让 Windows SmartScreen 只拦第一次；详见 ``unblock.py`` 的说明。这一步的任何失败
只写 WARNING，绝不允许影响启动。

端口 8765 上同时提供 ``/ws`` 与 ``/status``（F-01：单一 aiohttp 应用，不另起 websockets）。

任务 27 起拆成两个站点：
- **控制台站点** 127.0.0.1:8766（``/ui`` 与 ``/api/*``）由本文件常驻持有，进程活着它就在；
- **服务站点** 0.0.0.0:8765（``/ws`` 与 ``/status``）交给 runtime.AgentRuntime，可反复启停。

关闭行为（任务 30）
------------------
浏览器关标签 ≠ 退出：8765 与 8766 只在进程退出时释放（托盘「退出」、Ctrl+C、
系统关机）。单实例冲突时**不静默退出**，而是打开控制台再退出。
"""

from __future__ import annotations

import argparse
import asyncio
import logging
import secrets
import signal
import sys
import webbrowser
from functools import partial
from logging.handlers import RotatingFileHandler
from pathlib import Path
from typing import Any, Sequence

from aiohttp import web

import unblock
from config import AGENT_VERSION, DEFAULT_PORT, AgentConfig, ConfigError, load_config, resolve_config_path
from debug import DebugChannel
from http_server import status as status_handler
from runtime import AgentRuntime, AgentStartError, local_ipv4
from tray import Tray
from ui_routes import CONSOLE_HOST, CONSOLE_PORT, atomic_write_json, build_ui_app
from ws_server import ConnectionHub, handle_client

log = logging.getLogger("desklink")

MUTEX_NAME = r"Local\DeskLinkAgent"
# 控制台地址：托盘、单实例二次启动、启动时自动打开都只用这一份
CONSOLE_URL = "http://{}:{}/ui".format(CONSOLE_HOST, CONSOLE_PORT)
# 首次配置教程页（任务 90E）：首启时直接打开它，避免首页再跳一次
ONBOARDING_URL = "http://{}:{}/ui/onboarding.html".format(CONSOLE_HOST, CONSOLE_PORT)
# 使用者拍板（2026-11-17）：托盘 tooltip 不显示连接数；开机自启默认关闭（不自动写注册表）
TRAY_SHOW_PEERS = False
LOG_FORMAT = "%(asctime)s %(levelname)-7s %(name)s: %(message)s"
def _log_dir() -> Path:
    """日志目录（任务 31）：源码运行 = 项目根/logs（原行为不变）；打包后 = exe 同目录/logs。

    onefile 打包的 `__file__` 落在临时解包目录（`sys._MEIPASS`，退出即删），
    日志写进去等于没写，所以打包后必须用 `sys.executable` 的父目录。
    配置与日志放同一个可写目录，用户排查问题时一眼就能找到。
    """
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent / "logs"
    return Path(__file__).resolve().parents[1] / "logs"


# 日志落盘位置固定为 <可写目录>\logs\agent.log，与启动时的当前目录无关。
LOG_DIR = _log_dir()
LOG_FILE = LOG_DIR / "agent.log"
LOG_MAX_BYTES = 5 * 1024 * 1024  # 单个日志文件 5MB 后轮转
LOG_BACKUP_COUNT = 3  # 最多保留 3 个历史日志（agent.log.1 ~ agent.log.3）


def build_app(config: AgentConfig, hub: ConnectionHub, debug_channel: DebugChannel) -> web.Application:
    """组装路由。测试直接调用它，避免依赖托盘/pywin32。"""
    app = web.Application()
    app.router.add_get(
        "/ws",
        partial(handle_client, hub=hub, token=config.token, debug_channel=debug_channel),
    )
    app.router.add_get("/status", partial(status_handler, hub=hub, token=config.token))
    return app


class SingleInstance:
    """同名互斥体保证双击两次只有一个进程（T1.7）。"""

    ERROR_ALREADY_EXISTS = 183

    def __init__(self, name: str = MUTEX_NAME) -> None:
        self._name = name
        self._mutex: Any = None

    def acquire(self) -> bool:
        import win32api
        import win32event

        self._mutex = win32event.CreateMutex(None, False, self._name)
        return win32api.GetLastError() != self.ERROR_ALREADY_EXISTS

    def release(self) -> None:
        if self._mutex is None:
            return
        try:
            import win32api

            win32api.CloseHandle(self._mutex)
        except Exception:  # noqa: BLE001 - 退出阶段不抛
            pass
        finally:
            self._mutex = None


def _open_console(url: str = CONSOLE_URL) -> None:
    """用默认浏览器打开控制台；失败只告警，绝不影响服务。"""
    try:
        opened = webbrowser.open(url)
    except Exception as exc:  # noqa: BLE001 - 浏览器问题不许拖垮常驻进程
        log.warning("打开浏览器失败，请手动打开 %s：%s", url, exc)
        return
    if opened is False:
        log.warning("系统没有可用的浏览器，请手动打开 %s", url)


# ---------- 首启判定（纯函数，单测直接调用，不碰托盘/网络）----------

def is_first_run(config_path: str | Path) -> bool:
    """是不是首次运行：**只看 config.json 是否存在**。

    这是任务 90E 的唯一口径：不读文件内容、不看版本号、不引入新配置字段
    （硬性要求 5）。自动打开浏览器与弹出教程页都以此为准，避免两处判据打架。
    """
    try:
        return not Path(config_path).exists()
    except OSError:
        # 路径本身非法（例如空字符串）时按「不是首启」处理，交给 load_config 报错
        return False


def should_auto_open_console(config_path: str | Path, *, silent: bool = False) -> bool:
    """启动时要不要自动打开浏览器。

    - 没有 config.json（首次运行）→ 打开，并且打开的是教程页；
    - 已经有 config.json → 不打开，安静地起托盘，等用户从托盘菜单点；
    - ``--silent``（开机自启）→ 永远不打开。

    任何情况下「已配置好」的用户都不会再被浏览器窗口打扰。
    """
    if silent:
        return False
    return is_first_run(config_path)


# ---------- 首次运行：生成起始配置 ----------

def build_starter_config() -> dict[str, Any]:
    """生成一份能直接启动的起始配置。

    字段与 ``config.example.json`` / ``config.py`` 的 6 组严格一致，**不新增任何字段**。
    token 用 32 位小写十六进制随机串（与设置页「随机生成」同格式），避免空 token 裸奔。
    """
    return {
        "token": secrets.token_hex(16),
        "port": DEFAULT_PORT,
        "pcName": "",
        "logLevel": "INFO",
        "debug": {"enabled": False, "mockPerfIntervalMs": 1500},
        "collectors": {
            "afterburner": {
                "enabled": False,
                "host": "127.0.0.1",
                "port": 82,
                "username": "MSIAfterburner",
                "password": "",
            }
        },
    }


def create_starter_config(config_path: str | Path) -> bool:
    """首次运行时补一份 config.json（已存在就一个字节都不动）。

    复用控制台的 ``atomic_write_json``（临时文件 + fsync + os.replace），
    这样教程页里直接就能看到真实的端口与 token，设置页也能正常读写。
    返回是否真的创建了；失败只写 WARNING，由调用方决定后续（不在这里抛）。
    """
    path = Path(config_path)
    try:
        if path.exists():
            return False
        atomic_write_json(path, build_starter_config())
        return True
    except Exception as exc:  # noqa: BLE001 - 生成失败交给 load_config 报原文
        log.warning("首次运行：无法生成起始配置 %s：%s", path, exc)
        return False


async def run_agent(
    config: AgentConfig,
    *,
    use_tray: bool = True,
    open_console_on_start: bool = False,
    first_run: bool = False,
    show_peers: bool = False,
) -> int:
    """薄壳：先起常驻的控制台站点，再起可启停的服务站点，最后等退出信号。

    顺序不能反：控制台必须先于服务站点起来，页面才有地方展示「启动失败」的原因；
    控制台也不归 AgentRuntime 管，所以「停止服务」之后刷新 /ui 仍然能打开。
    """
    loop = asyncio.get_running_loop()
    stop_event = asyncio.Event()
    runtime = AgentRuntime()

    async def request_exit(reason: str) -> None:
        """收到退出信号 / 托盘退出：只置退出事件，真正的收尾在下面按顺序做。"""
        if stop_event.is_set():
            return
        log.info("准备退出：%s", reason)
        stop_event.set()

    # 1) 控制台站点（127.0.0.1:8766）——进程活着它就在
    config_path = config.source or resolve_config_path(None)
    console_app = build_ui_app(runtime=runtime, config_path=config_path, log_path=LOG_FILE, config=config)
    console_runner = web.AppRunner(console_app, access_log=None)
    await console_runner.setup()
    console_site = web.TCPSite(console_runner, host=CONSOLE_HOST, port=CONSOLE_PORT)
    try:
        await console_site.start()
    except OSError as exc:
        log.error("控制台监听 %s:%d 失败：%s（端口被占用？）", CONSOLE_HOST, CONSOLE_PORT, exc)
        await console_runner.cleanup()
        return 2
    log.info("控制台已启动：http://%s:%d/ui（只允许本机访问）", CONSOLE_HOST, CONSOLE_PORT)

    # 2) 服务站点（0.0.0.0:<port>）——交给 AgentRuntime，GUI 里可反复启停
    try:
        await runtime.start(config, on_shutdown=stop_event.set)
    except AgentStartError as exc:
        log.error("%s", exc)
        await console_runner.cleanup()
        return 2

    host = local_ipv4()
    log.info("DeskLink PC Agent v%s 已启动，pcName=%s", AGENT_VERSION, config.effective_pc_name)
    log.info("  WS      ws://%s:%d/ws", host, config.port)
    log.info("  HTTP    http://%s:%d/status", host, config.port)
    log.info("  控制台  http://%s:%d/ui", CONSOLE_HOST, CONSOLE_PORT)

    # 3) 托盘（可选能力，失败只告警）。托盘动作全部投递回本事件循环执行。
    tray: Tray | None = None
    if use_tray:
        tray = Tray(
            config,
            runtime,
            loop=loop,
            # 托盘线程不能直接跑协程：先回到事件循环，再排一个 Task
            request_exit=lambda reason: loop.call_soon_threadsafe(
                lambda: asyncio.ensure_future(request_exit(reason))
            ),
            # 控制台可能刚改过 config.json：重新读盘，别拿启动时的旧配置起服务
            config_loader=lambda: load_config(config_path),
            show_peers=show_peers,
        )
        if tray.start():
            log.info("托盘已就绪：右键图标打开菜单，左键/双击直接打开控制台")
        else:
            log.warning("托盘不可用：服务继续运行，控制台仍可手动打开 %s", CONSOLE_URL)

    # 只有首启才自动打开浏览器，而且直接开教程页；配置已存在就安静地等托盘点击
    if open_console_on_start:
        target = ONBOARDING_URL if first_run else CONSOLE_URL
        if first_run:
            log.info("首次运行：自动打开教程页 %s", target)
        else:
            log.info("自动打开控制台 %s", target)
        _open_console(target)
    elif first_run:
        log.info("首次运行但没有自动打开浏览器（静默启动）：教程页 %s", ONBOARDING_URL)
    else:
        log.info("配置已存在：不自动打开浏览器；需要时从托盘菜单打开 %s", CONSOLE_URL)

    # 4) Ctrl+C / SIGTERM 也走同一条退出路径（Windows 上 add_signal_handler 不可用，失败忽略）
    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, lambda: asyncio.ensure_future(request_exit("收到退出信号")))
        except (NotImplementedError, RuntimeError):
            pass

    await stop_event.wait()

    # 5) 收尾顺序（任务 30 硬性要求）：先停服务并广播 power.off，再停控制台，最后停托盘。
    #    每一步都单独兜底：前一步失败也必须继续释放后面的端口，退出后 8765/8766 不许残留。
    try:
        await runtime.stop(announce_power_off=True)
    except Exception as exc:  # noqa: BLE001 - 退出阶段不抛
        log.exception("停止服务站点失败（继续退出）：%s", exc)
    try:
        await console_runner.cleanup()
    except Exception as exc:  # noqa: BLE001
        log.exception("停止控制台站点失败（继续退出）：%s", exc)
    if tray is not None:
        tray.stop()
    log.info("已退出")
    return 0


def _setup_logging(level: str) -> None:
    """同时输出到控制台与 logs/agent.log；文件按 5MB 轮转、保留 3 个。"""
    numeric_level = getattr(logging, level, logging.INFO)
    root = logging.getLogger()
    root.setLevel(numeric_level)

    # 控制台：main() 开头的 basicConfig 已经挂过 StreamHandler，这里只补缺，避免重复打印。
    has_console = any(
        isinstance(handler, logging.StreamHandler) and not isinstance(handler, logging.FileHandler)
        for handler in root.handlers
    )
    if not has_console:
        console = logging.StreamHandler()
        console.setFormatter(logging.Formatter(LOG_FORMAT))
        root.addHandler(console)

    # 文件：目录不存在就先创建；创建失败时只告警，保证服务仍能以控制台模式启动。
    try:
        LOG_DIR.mkdir(parents=True, exist_ok=True)
        target = str(LOG_FILE)
        file_handler = next(
            (
                handler
                for handler in root.handlers
                if isinstance(handler, RotatingFileHandler) and handler.baseFilename == target
            ),
            None,
        )
        if file_handler is None:
            file_handler = RotatingFileHandler(
                LOG_FILE,
                maxBytes=LOG_MAX_BYTES,
                backupCount=LOG_BACKUP_COUNT,
                encoding="utf-8",
            )
            file_handler.setFormatter(logging.Formatter(LOG_FORMAT))
            root.addHandler(file_handler)
        file_handler.setLevel(numeric_level)
    except OSError as exc:
        logging.getLogger("desklink").warning("日志文件不可用，仅保留控制台输出：%s", exc)


def _ensure_utf8_stdio() -> None:
    """输出被管道捕获时，Windows 会按本地代码页编码中文；这里统一成 UTF-8（控制台不受影响）。"""
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure is None:
            continue
        try:
            if stream.isatty():
                continue
            reconfigure(encoding="utf-8", errors="replace")
        except Exception:  # noqa: BLE001 - 输出编码问题不得影响启动
            pass


def main(argv: Sequence[str] | None = None) -> int:
    _ensure_utf8_stdio()
    parser = argparse.ArgumentParser(prog="pc_agent", description="DeskLink PC Agent")
    parser.add_argument("--version", action="version", version=f"DeskLink PC Agent {AGENT_VERSION}")
    parser.add_argument("--config", metavar="PATH", help="配置文件路径（默认脚本同目录 config.json）")
    parser.add_argument("--check-config", action="store_true", help="只校验配置并退出")
    parser.add_argument("--silent", action="store_true", help="静默启动（开机自启用）：不自动打开浏览器")
    parser.add_argument("--no-tray", action="store_true", help="不启动托盘图标")
    args = parser.parse_args(argv)

    logging.basicConfig(level=logging.INFO, format=LOG_FORMAT)

    if args.check_config:
        path = resolve_config_path(args.config)
        try:
            config = load_config(path)
        except ConfigError as exc:
            print(f"[配置错误] {exc}", file=sys.stderr)
            return 1
        print(f"[配置通过] {path}")
        print(f"  端口      {config.port}")
        print(f"  token     {'已设置' if config.token else '空（不校验，仅限局域网调试）'}")
        print(f"  pcName    {config.effective_pc_name}")
        print(f"  logLevel  {config.log_level}")
        print(f"  Debug     {'开启' if config.debug.enabled else '关闭'}")
        print(f"  Afterburner {'启用' if config.afterburner.enabled else '未启用（默认）'}")
        return 0

    config_path = resolve_config_path(args.config)

    # 首启判定必须发生在「生成起始配置」之前：文件一写下去下一轮就不是首启了。
    # 两个值都是纯函数的结果，单测直接调用即可，不需要托盘或网络。
    first_run = is_first_run(config_path)
    auto_open_console = should_auto_open_console(config_path, silent=args.silent)

    created_starter = False
    if first_run:
        # 没有 config.json：先补一份带随机 token 的起始配置。
        # 不补的话 load_config 会直接报错退出，服务与教程页都没机会出现。
        created_starter = create_starter_config(config_path)

    try:
        config = load_config(config_path)
    except ConfigError as exc:
        logging.getLogger("desklink").error("%s", exc)
        return 1

    _setup_logging(config.log_level)

    # 自解锁（任务 90E）：删除自身 exe 与同目录文件上的网络标记。
    # 放在日志就绪之后、起服务之前；任何失败都只写 WARNING，启动照常继续。
    try:
        unlocked = unblock.unblock_self()
        log.info("%s", unlocked.summary())
        if unlocked.failed:
            log.warning(
                "解除锁定：%d 个文件失败（不影响启动，原因见上面的 WARNING）",
                unlocked.failed,
            )
    except Exception as exc:  # noqa: BLE001 - 双保险：unblock 自己已兜底，这里再兜一层
        log.warning("解除锁定失败（不影响启动）：%s", exc)

    if first_run:
        if created_starter:
            log.info(
                "首次运行：没有 %s，已生成起始配置（随机 token，教程页会显示）；配置好后下次启动不再自动弹浏览器",
                config_path,
            )
        else:
            log.info("首次运行：%s 刚刚出现，按已有配置启动", config_path)

    if sys.platform == "win32":
        guard = SingleInstance()
        try:
            if not guard.acquire():
                # 第二次双击不许静默退出：把已有的控制台打开，让用户看到「它已经在跑了」
                log.info("已有一个 DeskLink PC Agent 在运行，本次改为打开控制台：%s", CONSOLE_URL)
                _open_console(CONSOLE_URL)
                return 0
        except Exception as exc:  # noqa: BLE001 - 互斥体失败不阻塞主功能
            log.warning("单实例互斥体不可用：%s", exc)

    try:
        return asyncio.run(
            run_agent(
                config,
                use_tray=not args.no_tray,
                open_console_on_start=auto_open_console,
                first_run=first_run,
                show_peers=TRAY_SHOW_PEERS,
            )
        )
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
