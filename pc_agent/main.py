"""DeskLink PC Agent 入口（T0.3 / T1.2 / T1.7）。

单进程、无窗口、托盘常驻：

    python main.py --version          # 版本号
    python main.py --check-config     # 只校验配置
    python main.py                    # 启动服务
    python main.py --no-tray          # 无托盘（排查用）

端口 8765 上同时提供 ``/ws`` 与 ``/status``（F-01：单一 aiohttp 应用，不另起 websockets）。
"""

from __future__ import annotations

import argparse
import asyncio
import logging
import signal
import socket
import sys
from functools import partial
from logging.handlers import RotatingFileHandler
from pathlib import Path
from typing import Any, Sequence

from aiohttp import web

from collectors.afterburner import AfterburnerCollector
from config import AGENT_VERSION, AgentConfig, ConfigError, load_config, resolve_config_path
from debug import DebugChannel
from http_server import status as status_handler
from power import ShutdownWatcher
from ws_server import ConnectionHub, handle_client

log = logging.getLogger("desklink")

MUTEX_NAME = r"Local\DeskLinkAgent"
LOG_FORMAT = "%(asctime)s %(levelname)-7s %(name)s: %(message)s"
# 日志落盘位置固定为项目根目录的 logs\agent.log，与启动时的当前目录无关。
LOG_DIR = Path(__file__).resolve().parents[1] / "logs"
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


def local_ipv4() -> str:
    """取本机用于局域网通信的地址；取不到就退回主机名。"""
    try:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            sock.connect(("8.8.8.8", 80))
            return sock.getsockname()[0]
        finally:
            sock.close()
    except OSError:
        try:
            return socket.gethostbyname(socket.gethostname())
        except OSError:
            return "127.0.0.1"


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


class TrayController:
    """pystray 托盘：状态 / 复制连接信息 / 退出。失败只告警，不拖垮服务。"""

    def __init__(self, config: AgentConfig, hub: ConnectionHub, request_stop: Any) -> None:
        self._config = config
        self._hub = hub
        self._request_stop = request_stop
        self._icon: Any = None

    def _image(self) -> Any:
        from PIL import Image, ImageDraw

        image = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
        draw = ImageDraw.Draw(image)
        draw.rounded_rectangle((4, 4, 60, 60), radius=14, fill=(76, 175, 80, 255))
        draw.text((24, 20), "D", fill=(255, 255, 255, 255))
        return image

    def _connection_text(self) -> str:
        host = local_ipv4()
        return f"http://{host}:{self._config.port}  token={self._config.token or '<未设置>'}"

    def _copy_connection(self) -> None:
        try:
            import win32clipboard

            win32clipboard.OpenClipboard()
            try:
                win32clipboard.EmptyClipboard()
                win32clipboard.SetClipboardText(self._connection_text())
            finally:
                win32clipboard.CloseClipboard()
            log.info("连接信息已复制到剪贴板")
        except Exception as exc:  # noqa: BLE001
            log.warning("复制连接信息失败：%s", exc)

    def _show_status(self) -> None:
        log.info(
            "状态：pcName=%s 连接数=%d power=%s 端口=%d",
            self._hub.pc_name,
            self._hub.count,
            self._hub.power_state,
            self._config.port,
        )

    def start(self) -> bool:
        try:
            import pystray

            menu = pystray.Menu(
                pystray.MenuItem("状态", lambda: self._show_status()),
                pystray.MenuItem("复制连接信息", lambda: self._copy_connection()),
                pystray.Menu.SEPARATOR,
                pystray.MenuItem("退出", lambda: self._request_stop()),
            )
            self._icon = pystray.Icon("DeskLink", self._image(), "DeskLink PC Agent", menu)
            import threading

            threading.Thread(target=self._icon.run, name="desklink-tray", daemon=True).start()
            return True
        except Exception as exc:  # noqa: BLE001 - 托盘是可选能力
            log.warning("托盘不可用，服务继续以无窗口方式运行：%s", exc)
            self._icon = None
            return False

    def stop(self) -> None:
        if self._icon is not None:
            try:
                self._icon.stop()
            except Exception:  # noqa: BLE001
                pass
            self._icon = None


async def run_agent(config: AgentConfig, *, use_tray: bool = True) -> int:
    loop = asyncio.get_running_loop()
    hub = ConnectionHub(AGENT_VERSION, config.effective_pc_name)
    collectors = [AfterburnerCollector(config.afterburner)]
    debug_channel = DebugChannel(config.debug.enabled, config.debug.mock_perf_interval_ms, collectors)

    app = build_app(config, hub, debug_channel)
    runner = web.AppRunner(app, access_log=None)
    await runner.setup()
    site = web.TCPSite(runner, host="0.0.0.0", port=config.port)
    try:
        await site.start()
    except OSError as exc:
        log.error("监听 0.0.0.0:%d 失败：%s（端口被占用？用 netstat -ano | findstr :%d 查）", config.port, exc, config.port)
        await runner.cleanup()
        return 2

    host = local_ipv4()
    log.info("DeskLink PC Agent v%s 已启动，pcName=%s", AGENT_VERSION, hub.pc_name)
    log.info("  WS      ws://%s:%d/ws", host, config.port)
    log.info("  HTTP    http://%s:%d/status", host, config.port)
    if not config.token:
        log.warning("token 为空：本机对局域网完全开放，仅限调试；请在 config.json 设置 token")
    if not config.debug.enabled:
        log.info("Debug 通道关闭（debug.enabled=false）")
    if not collectors[0].enabled:
        log.info("采集器 afterburner 未启用，跳过 perf 推送")

    stop_event = asyncio.Event()

    async def shutdown(reason: str) -> None:
        if stop_event.is_set():
            return
        log.info("准备退出：%s", reason)
        if hub.power_state != "off":
            hub.set_power("off")
            await hub.broadcast("power", {"state": "off"})
            await asyncio.sleep(0.2)
        stop_event.set()

    watcher = ShutdownWatcher(loop, lambda: shutdown("Event ID 1074"))
    if not watcher.start():
        log.warning("关机事件监听未生效：关机时手机端将依靠 8s 断链自愈")

    tray: TrayController | None = None
    if use_tray:
        tray = TrayController(config, hub, lambda: loop.call_soon_threadsafe(lambda: asyncio.ensure_future(shutdown("托盘退出"))))
        tray.start()

    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, lambda: asyncio.ensure_future(shutdown("收到退出信号")))
        except (NotImplementedError, RuntimeError):
            pass

    await stop_event.wait()

    watcher.stop()
    if tray is not None:
        tray.stop()
    await debug_channel.close()
    for collector in collectors:
        await collector.close()
    await hub.close_all()
    await runner.cleanup()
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

    try:
        config = load_config(resolve_config_path(args.config))
    except ConfigError as exc:
        logging.getLogger("desklink").error("%s", exc)
        return 1

    _setup_logging(config.log_level)

    if sys.platform == "win32":
        guard = SingleInstance()
        try:
            if not guard.acquire():
                log.error("已有一个 DeskLink PC Agent 在运行，本次启动退出")
                return 3
        except Exception as exc:  # noqa: BLE001 - 互斥体失败不阻塞主功能
            log.warning("单实例互斥体不可用：%s", exc)

    try:
        return asyncio.run(run_agent(config, use_tray=not args.no_tray))
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
