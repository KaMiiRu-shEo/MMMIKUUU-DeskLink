"""托盘图标与右键菜单（任务 30）。

职责边界
--------
- 本文件只做「桌面入口」：画图标、建菜单、把点击翻译成动作；
- 服务站点仍归 ``runtime.AgentRuntime``，控制台站点仍归 ``main.run_agent()``；
- 本类不持有 aiohttp 对象，也不直接关控制台：「退出」只调用 ``request_exit``，
  真正的收尾顺序（停服务 → 停控制台 → 停托盘）由 ``main.run_agent()`` 统一做，
  这样托盘退出与 Ctrl+C、系统关机走的是同一条路径，不会漏关端口。

线程模型
--------
pystray 在独立 daemon 线程里跑自己的 Win32 消息循环，菜单回调也在这个线程执行；
而 ``AgentRuntime.start/stop`` 是协程，必须回到主事件循环执行，所以这里用
``asyncio.run_coroutine_threadsafe()`` 投递，动作结束后 ``update_menu()`` 刷新置灰状态。

菜单六项
--------
打开控制台 / 复制连接信息 / 启动服务 / 停止服务 / 开机自启 / 退出。
「启动服务」「停止服务」按 ``runtime.running`` 置灰；「开机自启」是勾选式，
勾选状态每次打开菜单时实时读注册表；左键单击（含双击）图标 = 打开控制台
（pystray 的 ``default=True``，Win32 后端在左键抬起时触发）。
"""

from __future__ import annotations

import asyncio
import logging
import threading
import time
import webbrowser
from typing import Any, Callable

import autostart
from config import AgentConfig, ConfigError
from runtime import AgentRuntime, AgentStartError, local_ipv4
from ui_routes import CONSOLE_HOST, CONSOLE_PORT

log = logging.getLogger("desklink.tray")

# 控制台地址只在这里拼一次，端口跟着 ui_routes.py 走，不在托盘里写死 8766
CONSOLE_URL = "http://{}:{}/ui".format(CONSOLE_HOST, CONSOLE_PORT)

# 图标几何参数：32×32、深底圆角方块 + 青色圆环，不引任何图片资源
ICON_SIZE = 32
ICON_SCALE = 4  # 先画 128×128 再缩小，圆环边缘更平滑
ICON_BACKGROUND = (11, 11, 16, 255)  # 与控制台 tokens.css 的 --bg（#0B0B10）同色
ICON_ACCENT = (34, 211, 238, 255)  # 与 --accent（#22D3EE）同色
ICON_CORNER_RADIUS = 7
ICON_RING_INSET = 7
ICON_RING_WIDTH = 3

# 托盘提示文字；show_peers=True 时额外显示当前连接数
TOOLTIP_BASE = "DeskLink PC Agent"
TOOLTIP_REFRESH_SECONDS = 2.0
# 启动托盘后等这么久再检查消息循环是否活着：权限不足时 pystray 会在线程里抛异常
TRAY_STARTUP_CHECK_SECONDS = 0.3


class Tray:
    """pystray 托盘。托盘是可选能力：启动失败只告警，服务照常常驻。

    :param config: 启动时的配置；服务没在跑时用它复制连接信息、启动服务。
    :param runtime: 可反复启停的服务站点运行时。
    :param loop: 主 asyncio 事件循环（协程必须投递回这里执行）。
    :param request_exit: 线程安全的退出回调，参数是中文原因；只置退出事件，
        真正的停服务 / 停控制台由 main.run_agent() 按顺序完成。
    :param config_loader: 可选；从磁盘重读配置。控制台改过 config.json 后，
        托盘再点「启动服务」就会用新配置，而不是启动时的旧对象。
    :param show_peers: 是否在托盘提示里显示「已连接 N 台」（使用者拍板，默认关）。
    """

    def __init__(
        self,
        config: AgentConfig,
        runtime: AgentRuntime,
        *,
        loop: asyncio.AbstractEventLoop,
        request_exit: Callable[[str], None],
        config_loader: Callable[[], AgentConfig] | None = None,
        show_peers: bool = False,
    ) -> None:
        self._config = config
        self._runtime = runtime
        self._loop = loop
        self._request_exit = request_exit
        self._config_loader = config_loader
        self._show_peers = show_peers

        self._icon: Any = None
        self._thread: threading.Thread | None = None
        self._startup_error: BaseException | None = None
        self._exit_requested = False
        self._tooltip_stop = threading.Event()
        self._tooltip_thread: threading.Thread | None = None

    # ---------- 图标与菜单 ----------

    def build_image(self) -> Any:
        """画 32×32 托盘图标：深底圆角方块 + 青色圆环 + 中心小点。"""
        from PIL import Image, ImageDraw

        size = ICON_SIZE * ICON_SCALE
        image = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        draw = ImageDraw.Draw(image)

        # 深底：铺满正方形并留出圆角，任务栏深浅两色背景下都看得清
        draw.rounded_rectangle(
            (0, 0, size - 1, size - 1),
            radius=ICON_CORNER_RADIUS * ICON_SCALE,
            fill=ICON_BACKGROUND,
        )

        # 青色圆环：表达「电脑 ↔ 手机」的链路，几何图形，不用文字和图片
        inset = ICON_RING_INSET * ICON_SCALE
        draw.ellipse(
            (inset, inset, size - 1 - inset, size - 1 - inset),
            outline=ICON_ACCENT,
            width=ICON_RING_WIDTH * ICON_SCALE,
        )

        # 中心小点：16×16 缩略时圆环不至于糊成一个圆圈
        center = size / 2
        radius = 1.5 * ICON_SCALE
        draw.ellipse(
            (center - radius, center - radius, center + radius, center + radius),
            fill=ICON_ACCENT,
        )
        return image.resize((ICON_SIZE, ICON_SIZE), Image.LANCZOS)

    def build_menu(self) -> Any:
        """建六项菜单。enabled/checked 都是可调用对象，菜单打开时实时求值。"""
        import pystray

        return pystray.Menu(
            pystray.MenuItem("打开控制台", self._open_console, default=True),
            pystray.MenuItem("复制连接信息", self._copy_connection),
            pystray.Menu.SEPARATOR,
            # 已运行 -> 「启动服务」置灰；已停止 -> 「停止服务」置灰
            pystray.MenuItem(
                "启动服务",
                self._start_service,
                enabled=lambda _item: not self._runtime.running,
            ),
            pystray.MenuItem(
                "停止服务",
                self._stop_service,
                enabled=lambda _item: self._runtime.running,
            ),
            pystray.Menu.SEPARATOR,
            # 勾选状态直接反射注册表，控制台 /api/autostart 改过也会跟着变
            pystray.MenuItem(
                "开机自启",
                self._toggle_autostart,
                checked=lambda _item: self._autostart_enabled(),
            ),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("退出", self._quit),
        )

    # ---------- 生命周期 ----------

    def start(self) -> bool:
        """创建图标并在 daemon 线程里跑消息循环；失败返回 False，不抛。"""
        if self._icon is not None:
            return True
        try:
            import pystray

            icon = pystray.Icon(
                "DeskLink",
                self.build_image(),
                self.tooltip(),
                self.build_menu(),
            )
        except Exception as exc:  # noqa: BLE001 - 托盘是可选能力
            log.warning("托盘不可用，服务继续以无窗口方式运行：%s", exc)
            return False

        self._icon = icon
        try:
            self._thread = threading.Thread(
                target=self._run_icon,
                args=(icon,),
                name="desklink-tray",
                daemon=True,
            )
            self._thread.start()
        except Exception as exc:  # noqa: BLE001
            log.warning("托盘线程启动失败，服务继续运行：%s", exc)
            self._icon = None
            return False

        # pystray 的窗口在子线程里创建；权限不足（受限桌面/沙箱）时异常只出现在子线程，
        # 这里稍等片刻确认消息循环真的活着，避免日志谎报「托盘已启动」。
        time.sleep(TRAY_STARTUP_CHECK_SECONDS)
        if not self._thread.is_alive():
            log.warning("托盘消息循环未能启动：%s", self._startup_error or "未知原因")
            self._icon = None
            self._thread = None
            return False

        self._start_tooltip_loop()
        log.info("托盘已启动（左键/双击打开控制台，右键打开六项菜单）")
        return True

    def _run_icon(self, icon: Any) -> None:
        """在 daemon 线程里跑 pystray 消息循环；异常记下来供 start() 判断。"""
        try:
            icon.run()
        except Exception as exc:  # noqa: BLE001 - 托盘失败不许影响服务
            self._startup_error = exc
            log.warning("托盘消息循环异常退出：%s", exc)

    def stop(self) -> None:
        """停托盘；重复调用安全。"""
        self._tooltip_stop.set()
        icon, self._icon = self._icon, None
        if icon is not None:
            try:
                icon.stop()
            except Exception:  # noqa: BLE001 - 退出阶段不抛
                pass
        self._thread = None

    # ---------- 菜单动作 ----------

    def _open_console(self) -> None:
        """「打开控制台」/ 左键双击：用默认浏览器打开 127.0.0.1:8766/ui。"""
        self.open_console()

    def open_console(self) -> bool:
        """打开控制台，返回是否真的交给了浏览器。"""
        try:
            opened = webbrowser.open(CONSOLE_URL)
        except Exception as exc:  # noqa: BLE001 - 打不开浏览器不影响服务
            log.warning("打开控制台失败（请手动打开 %s）：%s", CONSOLE_URL, exc)
            return False
        if opened is False:
            log.warning("系统没有可用的浏览器，请手动打开 %s", CONSOLE_URL)
            return False
        log.info("已打开控制台：%s", CONSOLE_URL)
        return True

    def _copy_connection(self) -> None:
        """「复制连接信息」：把 http://<本机IP>:8765  token=<token> 放进剪贴板。"""
        self.copy_connection()

    def copy_connection(self) -> bool:
        """复制连接信息，返回是否成功。"""
        text = self.connection_text()
        try:
            import win32clipboard

            win32clipboard.OpenClipboard()
            try:
                win32clipboard.EmptyClipboard()
                win32clipboard.SetClipboardText(text)
            finally:
                win32clipboard.CloseClipboard()
        except Exception as exc:  # noqa: BLE001
            log.warning("复制连接信息失败：%s", exc)
            return False
        # 不把 token 写进日志：日志文件可能被一起发出去
        log.info("连接信息已复制到剪贴板（含 token）")
        return True

    def connection_text(self) -> str:
        """当前要复制的连接串。服务在跑时用服务实际使用的配置。"""
        config = self._effective_config()
        host = local_ipv4()
        token = config.token or "<未设置>"
        return "http://{}:{}  token={}".format(host, config.port, token)

    def _effective_config(self) -> AgentConfig:
        """服务在跑就用它的配置；否则尽量从磁盘重读（控制台可能刚保存过）。"""
        running = self._runtime.current_config
        if running is not None:
            return running
        if self._config_loader is None:
            return self._config
        try:
            return self._config_loader()
        except (ConfigError, OSError) as exc:
            log.warning("重读配置失败，托盘改用启动时的配置：%s", exc)
            return self._config

    def _start_service(self) -> None:
        """「启动服务」：投递到主事件循环，真正的 start 是协程。"""
        log.info("托盘：正在启动服务…")
        self._schedule(self._start_service_async())

    async def _start_service_async(self) -> None:
        """启动服务站点；失败只记中文原因，托盘继续可用。"""
        try:
            config = self._effective_config()
            await self._runtime.start(config)
            log.info("托盘：服务已启动（端口 %d）", config.port)
        except (ConfigError, AgentStartError) as exc:
            log.error("托盘启动服务失败：%s", exc)
        except Exception as exc:  # noqa: BLE001 - 托盘回调不允许把异常抛进消息循环
            log.exception("托盘启动服务出现未预期错误：%s", exc)
        finally:
            self._refresh()

    def _stop_service(self) -> None:
        """「停止服务」：停服务站点，控制台 8766 不受影响。"""
        log.info("托盘：正在停止服务…")
        self._schedule(self._stop_service_async())

    async def _stop_service_async(self) -> None:
        """停止服务站点；这里不广播 power.off（与网页控制台停服务一致）。"""
        try:
            await self._runtime.stop()
            log.info("托盘：服务已停止（控制台仍可用）")
        except Exception as exc:  # noqa: BLE001
            log.exception("托盘停止服务失败：%s", exc)
        finally:
            self._refresh()

    def _toggle_autostart(self) -> None:
        """「开机自启」：勾选即 enable，取消即 disable，幂等。"""
        try:
            if self._autostart_enabled():
                autostart.disable()
                log.info("开机自启已关闭（值 %s 已删除）", autostart.VALUE_NAME)
            else:
                autostart.enable()
                log.info("开机自启已开启：%s", autostart.stored_command() or autostart.describe())
        except autostart.AutostartError as exc:
            log.warning("切换开机自启失败：%s", exc)
        finally:
            self._refresh()

    def _quit(self) -> None:
        """「退出」：只发退出请求；停服务 → 停控制台 → 停托盘由 main 统一做。"""
        if self._exit_requested:
            return
        self._exit_requested = True
        log.info("托盘：收到退出请求，准备先停服务、再停控制台")
        try:
            self._request_exit("托盘退出")
        except Exception as exc:  # noqa: BLE001
            log.warning("发送退出请求失败：%s", exc)

    # ---------- 内部工具 ----------

    def _schedule(self, coroutine: Any) -> None:
        """把协程投递回主事件循环；循环已关闭时关掉协程，避免告警。"""
        try:
            asyncio.run_coroutine_threadsafe(coroutine, self._loop)
        except RuntimeError as exc:
            coroutine.close()
            log.warning("主循环已停止，托盘操作被忽略：%s", exc)

    def _autostart_enabled(self) -> bool:
        """读开机自启状态；注册表坏数据/非 Windows 一律按未开启显示。"""
        try:
            return autostart.is_enabled()
        except autostart.AutostartError as exc:
            log.warning("读取开机自启状态失败：%s", exc)
            return False

    def _refresh(self) -> None:
        """动作结束后刷新菜单置灰与勾选状态。"""
        icon = self._icon
        if icon is None:
            return
        try:
            icon.update_menu()
        except Exception as exc:  # noqa: BLE001 - 刷新失败不影响服务
            log.debug("刷新托盘菜单失败（忽略）：%s", exc)
        self._update_tooltip()

    def tooltip(self) -> str:
        """托盘悬停文字。show_peers=True 时显示「已连接 N 台」/「服务已停止」。"""
        if not self._show_peers:
            return TOOLTIP_BASE
        if not self._runtime.running:
            return "{} · 服务已停止".format(TOOLTIP_BASE)
        return "{} · 已连接 {} 台".format(TOOLTIP_BASE, self._runtime.status()["peers"])

    def _start_tooltip_loop(self) -> None:
        """连接数提示需要定时刷新；不显示连接数时不起线程。"""
        if not self._show_peers or self._tooltip_thread is not None:
            return

        def refresh_loop() -> None:
            while not self._tooltip_stop.wait(TOOLTIP_REFRESH_SECONDS):
                self._update_tooltip()

        self._tooltip_thread = threading.Thread(
            target=refresh_loop,
            name="desklink-tray-tooltip",
            daemon=True,
        )
        self._tooltip_thread.start()

    def _update_tooltip(self) -> None:
        icon = self._icon
        if icon is None:
            return
        try:
            icon.title = self.tooltip()
        except Exception as exc:  # noqa: BLE001
            log.debug("刷新托盘提示失败（忽略）：%s", exc)
