"""开关机事件（T1.4）。

**1074 是唯一可靠的关机检测通道**（FEASIBILITY F-08）：
``SetConsoleCtrlHandler`` 对交互式进程按微软文档「系统发关闭事件时进程已不存在」，
``atexit`` 只在解释器正常退出时触发 —— 两者都不能当兜底，所以这里只订阅 1074。

硬断电/蓝屏/复位物理上不产生 1074，由手机端「8s 无入站帧判离线 → 自动冻结」自愈；
睡眠只产生 PBT_APMSUSPEND、不产生 1074，因此不发 ``power.off``（F-07）。

pywin32 的 ``EvtSubscribe`` 在版本间关键字参数支持不一致，这里按候选签名依次尝试，
成功哪个就记哪个，失败则降级为「无监听」但服务照常运行。
"""

from __future__ import annotations

import asyncio
import logging
from typing import Any, Awaitable, Callable

log = logging.getLogger(__name__)

CHANNEL = "System"
SHUTDOWN_EVENT_ID = 1074
QUERY = f"*[System[(EventID={SHUTDOWN_EVENT_ID})]]"


class ShutdownWatcher:
    """订阅 System 日志的 1074，命中后把回调投递回 asyncio 事件循环。"""

    def __init__(self, loop: asyncio.AbstractEventLoop, on_shutdown: Callable[[], Awaitable[None]]) -> None:
        self._loop = loop
        self._on_shutdown = on_shutdown
        self._handle: Any = None
        self._started = False
        self._form = ""

    @property
    def started(self) -> bool:
        return self._started

    @property
    def call_form(self) -> str:
        """实际生效的 EvtSubscribe 调用形式，便于日志与验收记录。"""
        return self._form

    def start(self) -> bool:
        try:
            import win32evtlog
        except Exception as exc:  # noqa: BLE001 - pywin32 缺失或导入失败都不能拖垮服务
            log.warning("pywin32 不可用，关机事件监听已禁用（%s）", exc)
            return False

        candidates: list[tuple[str, Callable[[], Any]]] = [
            (
                "kwargs",
                lambda: win32evtlog.EvtSubscribe(
                    ChannelPath=CHANNEL,
                    Flags=win32evtlog.EvtSubscribeToFutureEvents,
                    Query=QUERY,
                    Callback=self._on_event,
                ),
            ),
            (
                "positional-doc",
                lambda: win32evtlog.EvtSubscribe(
                    None,
                    None,
                    CHANNEL,
                    QUERY,
                    None,
                    None,
                    self._on_event,
                    win32evtlog.EvtSubscribeToFutureEvents,
                ),
            ),
            (
                "positional-alt",
                lambda: win32evtlog.EvtSubscribe(
                    CHANNEL,
                    QUERY,
                    win32evtlog.EvtSubscribeToFutureEvents,
                    self._on_event,
                ),
            ),
        ]

        for name, call in candidates:
            try:
                self._handle = call()
            except TypeError:
                continue
            except Exception as exc:  # noqa: BLE001 - 订阅失败只降级
                log.warning("EvtSubscribe(%s) 失败：%s", name, exc)
                continue
            self._form = name
            self._started = True
            log.info("已订阅 System 日志 Event ID %d（EvtSubscribe 形式=%s）", SHUTDOWN_EVENT_ID, name)
            return True

        log.warning("所有 EvtSubscribe 调用形式均失败，关机事件监听已禁用")
        return False

    def _on_event(self, action: int, context: Any, event: Any) -> int:
        """pywin32 回调，运行在 pywin32 自己的线程上，必须回到事件循环。"""
        try:
            import win32evtlog

            deliver = getattr(win32evtlog, "EvtSubscribeActionDeliver", 1)
        except Exception:  # noqa: BLE001
            deliver = 1

        if action != deliver:
            log.warning("事件订阅回调返回异常状态：%r", action)
            return 0

        event_id = None
        try:
            if hasattr(event, "EventID"):
                event_id = int(event.EventID)
            elif isinstance(event, str):
                event_id = int(event)
        except Exception:  # noqa: BLE001
            event_id = None

        if event_id not in (None, SHUTDOWN_EVENT_ID):
            return 0

        log.info("捕获到 Event ID %d，准备推送 power.off", SHUTDOWN_EVENT_ID)
        self._loop.call_soon_threadsafe(self._schedule_shutdown)
        return 0

    def _schedule_shutdown(self) -> None:
        self._loop.create_task(self._on_shutdown())

    def stop(self) -> None:
        if self._handle is None:
            return
        try:
            import win32evtlog

            win32evtlog.EvtClose(self._handle)
        except Exception:  # noqa: BLE001 - 关闭阶段不抛
            pass
        finally:
            self._handle = None
            self._started = False
