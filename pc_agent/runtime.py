"""服务站点运行时（任务 27）。

把「启动服务」从 main.py 里抽出来，做成可以反复 start/stop 的对象：

- **服务站点** = 0.0.0.0:<config.port>（默认 8765），挂 /ws 与 /status，归本类管；
- **控制台站点** = 127.0.0.1:8766，挂 /ui 与 /api/*，由 main.py 持有，进程活着它就在。

「停止服务」只关服务站点，控制台页面因此不会跟着死，还能再点「启动」。
每次 stop() 都会依次：停关机监听 → 关全部 WS 连接 → 关 Debug 通道 → 关采集器 →
site.stop() → runner.cleanup()，全部 await 完才返回，所以第二次 start() 不会撞
WinError 10048（端口没释放）。
"""

from __future__ import annotations

import asyncio
import logging
import socket
from typing import Any, Callable

from aiohttp import web

from config import AGENT_VERSION, AgentConfig
from power import ShutdownWatcher
from ws_server import ConnectionHub

log = logging.getLogger("desklink.runtime")

SERVICE_HOST = "0.0.0.0"  # 服务站点绑所有网卡，手机才连得上


class AgentStartError(Exception):
    """服务站点启动失败（端口被占用等）。消息直接面向用户，不做二次包装。"""


def local_ipv4() -> str:
    """取本机用于局域网通信的地址；取不到就退回主机名。托盘与控制台都用它。"""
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


class AgentRuntime:
    """可反复启停的服务站点。控制台站点不归它管，所以停服务不影响页面。"""

    def __init__(self) -> None:
        # 启停必须串行：GUI 连点两下「启动」也不能同时 bind 同一个端口
        self._lock = asyncio.Lock()
        self._config: AgentConfig | None = None
        self._runner: web.AppRunner | None = None
        self._site: web.TCPSite | None = None
        self._watcher: ShutdownWatcher | None = None
        self._hub: ConnectionHub | None = None
        self._debug: Any = None
        self._collectors: list[Any] = []
        self._on_shutdown: Callable[[], None] | None = None

    @property
    def running(self) -> bool:
        """服务站点是否在监听。"""
        return self._runner is not None

    @property
    def current_config(self) -> AgentConfig | None:
        """正在运行的服务用的配置；服务没起时返回 None。"""
        return self._config if self.running else None

    async def start(self, config: AgentConfig, *, on_shutdown: Callable[[], None] | None = None) -> None:
        """启动服务站点。已经在跑时只记一条日志，不重复 bind。"""
        async with self._lock:
            if self.running:
                log.warning("服务已在运行，忽略重复启动（端口未重复绑定）")
                return

            # 延迟导入：main.py 里也有本模块的 import，模块级互导会成环
            from collectors.afterburner import AfterburnerCollector
            from debug import DebugChannel
            from main import build_app

            loop = asyncio.get_running_loop()
            hub = ConnectionHub(AGENT_VERSION, config.effective_pc_name)
            collectors = [AfterburnerCollector(config.afterburner)]
            debug_channel = DebugChannel(
                config.debug.enabled, config.debug.mock_perf_interval_ms, collectors
            )
            app = build_app(config, hub, debug_channel)
            runner = web.AppRunner(app, access_log=None)
            await runner.setup()
            site = web.TCPSite(runner, host=SERVICE_HOST, port=config.port)
            try:
                await site.start()
            except OSError as exc:
                # 端口被占用：把自己刚建的 runner 清掉，再把中文原因抛给调用方
                await runner.cleanup()
                raise AgentStartError(
                    "监听 {}:{} 失败：{}（端口被占用？用 netstat -ano | findstr :{} 查）".format(
                        SERVICE_HOST, config.port, exc, config.port
                    )
                ) from exc

            # 监听成功后才接管内部状态，保证 stop() 总能完整收尾
            self._config = config
            self._hub = hub
            self._debug = debug_channel
            self._collectors = collectors
            self._runner = runner
            self._site = site
            self._on_shutdown = on_shutdown

            watcher = ShutdownWatcher(loop, self._handle_windows_shutdown)
            self._watcher = watcher
            if not watcher.start():
                log.warning("关机事件监听未生效：关机时手机端将依靠 8s 断链自愈")

            log.info(
                "DeskLink 服务站点已启动：%s:%d（pcName=%s）", SERVICE_HOST, config.port, hub.pc_name
            )
            if not config.token:
                log.warning("token 为空：本机对局域网完全开放，仅限调试；请在 config.json 设置 token")
            if not config.debug.enabled:
                log.info("Debug 通道关闭（debug.enabled=false）")
            if not collectors[0].enabled:
                log.info("采集器 afterburner 未启用，跳过 perf 推送")

    async def stop(self, *, announce_power_off: bool = False) -> None:
        """停止服务站点并释放端口。重复调用安全；announce_power_off 只在进程退出时用。"""
        async with self._lock:
            if announce_power_off:
                await self.announce_power_off()
            await self._release()
            log.info("DeskLink 服务站点已停止")

    async def _release(self) -> None:
        """按「先断连接、再停监听、最后清 runner」的顺序释放全部资源。"""
        watcher, self._watcher = self._watcher, None
        if watcher is not None:
            watcher.stop()

        hub, self._hub = self._hub, None
        if hub is not None:
            await hub.close_all()

        debug_channel, self._debug = self._debug, None
        if debug_channel is not None:
            await debug_channel.close()

        collectors, self._collectors = self._collectors, []
        for collector in collectors:
            try:
                await collector.close()
            except Exception as exc:  # noqa: BLE001 - 收尾阶段不抛
                log.debug("关闭采集器失败（忽略）：%s", exc)

        site, self._site = self._site, None
        if site is not None:
            try:
                await site.stop()  # 先摘掉监听 socket
            except Exception as exc:  # noqa: BLE001
                log.debug("停止监听失败（忽略）：%s", exc)

        runner, self._runner = self._runner, None
        if runner is not None:
            await runner.cleanup()  # 再清 app 与连接池，端口彻底归还

        self._config = None
        self._on_shutdown = None

    async def announce_power_off(self) -> None:
        """广播一帧 power.off（进程退出/系统关机时用，GUI 停服务不用）。"""
        hub = self._hub
        if hub is None or hub.power_state == "off":
            return
        hub.set_power("off")
        await hub.broadcast("power", {"state": "off"})
        await asyncio.sleep(0.2)  # 给手机一点时间收帧，再断连接

    async def _handle_windows_shutdown(self) -> None:
        """System 日志 1074：先推 power.off，再通知外层准备退出。"""
        log.info("收到 Windows 关机事件：推送 power.off 后准备退出")
        try:
            await self.announce_power_off()
        finally:
            if self._on_shutdown is not None:
                try:
                    self._on_shutdown()
                except Exception:  # noqa: BLE001 - 回调异常不许挡住关机
                    log.exception("关机回调执行失败")

    def status(self) -> dict[str, Any]:
        """服务端口的实时状态。字段名给 /api/status 与 /api/service 复用。"""
        hub = self._hub
        return {
            "running": self.running,
            "peers": hub.count if hub is not None else 0,
            "powerState": hub.power_state if hub is not None else "off",
            "agentVersion": AGENT_VERSION,
            "host": local_ipv4(),
        }
