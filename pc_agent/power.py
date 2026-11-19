"""开关机事件（T1.4；任务 90D 增加「订阅失败优雅降级」）。

**1074 是唯一可靠的关机检测通道**（FEASIBILITY F-08）：
SetConsoleCtrlHandler 对交互式进程按微软文档「系统发关闭事件时进程已不存在」，
atexit 只在解释器正常退出时触发 —— 两者都不能当兜底，所以这里只订阅 1074。

硬断电/蓝屏/复位物理上不产生 1074，由手机端「8s 无入站帧判离线 → 自动冻结」自愈；
睡眠只产生 PBT_APMSUSPEND、不产生 1074，因此不发 power.off（F-07）。

任务 90D：非管理员读 System 日志可能被拒（pywintypes.error，错误码 5）。
以前订阅失败只写一行英文日志就返回；现在要求：

1. **绝不把异常抛到上层**——任何一种失败都只降级，服务和托盘照常运行；
2. **写中文日志，并带上原始异常文本**，方便用户把日志发回来定位；
3. **把结果记成一份不可变快照**，由 subscription_status() / can_subscribe_1074() 查询，
   /api/status 的 canSubscribe1074 就是读这里，界面据此提示「以管理员重启」。

降级后的行为差异（报告里也写了）：拿不到 1074 时，电脑关机/重启不会立刻推 power.off；
手机端要等 8 秒无入站帧才判离线并自动冻结，也就是「电脑关机 → 手机熄屏/冻结」从约 3 秒变成约 8 秒。
除此之外没有功能损失：WOL、连接、控制台、启停服务都不受影响。

状态为什么放在模块级：AgentRuntime 每次启停都会 new 一个 ShutdownWatcher，
而控制台站点（8766）独立于服务站点（8765）存在，路由拿不到 runtime 私有的 watcher 实例。
所以用**一个模块级、只读快照 + 锁**来记录「最近一次订阅尝试的结果」，只暴露查询函数，
不散落一堆可写全局变量；快照本身是 frozen dataclass，读到的对象不会被中途改掉。
"""

from __future__ import annotations

import asyncio
import logging
import threading
import time
from dataclasses import dataclass
from typing import Any, Awaitable, Callable

log = logging.getLogger(__name__)

CHANNEL = "System"
SHUTDOWN_EVENT_ID = 1074
QUERY = f"*[System[(EventID={SHUTDOWN_EVENT_ID})]]"


@dataclass(frozen=True)
class SubscriptionStatus:
    """最近一次 1074 订阅尝试的结果快照（只读，供 /api/status 查询）。"""

    # 还没尝试过时按「可用」处理：正常启动流程里控制台会先起来、服务随后订阅，
    # 页面上如果先看到 false 会误报一条「无权限」提示，所以默认乐观。
    can_subscribe: bool = True
    # 面向用户/日志的中文原因（成功时为空串）
    reason: str = ""
    # 原始异常文本（成功时为空串）——排查时必须能拿到原文
    detail: str = ""
    # 实际生效（或最后尝试）的 EvtSubscribe 调用形式
    form: str = ""
    # 尝试时间（time.time() 秒）；0 表示还没尝试过
    checked_at: float = 0.0
    channel: str = CHANNEL
    event_id: int = SHUTDOWN_EVENT_ID

    @property
    def attempted(self) -> bool:
        """是否已经尝试过订阅（避免把「还没开始」误当成「试过且失败」）。"""
        return self.checked_at > 0.0


# 模块级唯一快照 + 锁（见文件头「状态为什么放在模块级」）。
_STATUS_LOCK = threading.Lock()
_STATUS = SubscriptionStatus()


def subscription_status() -> SubscriptionStatus:
    """返回最近一次订阅结果的只读快照；任何模块都可以安全调用。"""
    with _STATUS_LOCK:
        return _STATUS


def can_subscribe_1074() -> bool:
    """能否订阅 1074（/api/status 的 canSubscribe1074 字段直接用它）。"""
    return subscription_status().can_subscribe


def _record(can_subscribe: bool, *, reason: str = "", detail: str = "", form: str = "") -> None:
    """在锁内整体替换快照（不原地改字段，读到的旧对象始终自洽）。"""
    global _STATUS
    snapshot = SubscriptionStatus(
        can_subscribe=can_subscribe,
        reason=reason,
        detail=detail,
        form=form,
        checked_at=time.time(),
        channel=CHANNEL,
        event_id=SHUTDOWN_EVENT_ID,
    )
    with _STATUS_LOCK:
        _STATUS = snapshot


def _winerror_of(exc: BaseException) -> int | None:
    """尽量从异常里取出 Windows 错误码（pywintypes.error 在 args[0] 里也有）。"""
    value = getattr(exc, "winerror", None)
    if isinstance(value, int) and not isinstance(value, bool):
        return value
    args = getattr(exc, "args", ())
    if args and isinstance(args[0], int) and not isinstance(args[0], bool):
        return args[0]
    return None


def _describe_failure(exc: BaseException | None) -> tuple[str, str]:
    """把异常翻成「中文原因 + 原始文本」，日志与状态共用同一套口径。"""
    if exc is None:
        return "订阅 System 日志失败（未知原因）", "无异常对象"
    detail = str(exc) or repr(exc)
    winerror = _winerror_of(exc)
    if winerror == 5:
        return "当前进程没有读取 System 日志的权限（Windows 错误码 5）", detail
    if winerror is not None:
        return "订阅 System 日志失败（Windows 错误码 {}）".format(winerror), detail
    if isinstance(exc, TypeError):
        return "EvtSubscribe 调用形式与当前 pywin32 不兼容（TypeError）", detail
    return "订阅 System 日志失败（{}）".format(type(exc).__name__), detail


class ShutdownWatcher:
    """订阅 System 日志的 1074，命中后把回调投递回 asyncio 事件循环。

    订阅失败不会抛异常：start() 返回 False，同时把中文原因与原始异常写进日志，
    并更新模块级快照（subscription_status()）。
    """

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
        """尝试订阅；**任何失败都只降级**，返回 False，不向调用方抛异常。"""
        try:
            return self._start_impl()
        except Exception as exc:  # noqa: BLE001 - 90D 硬要求：订阅失败绝不许拖垮服务
            reason, detail = _describe_failure(exc)
            _record(False, reason=reason, detail=detail, form=self._form)
            self._started = False
            log.warning(
                "关机事件监听已降级：订阅 System 日志时出现未预期异常（%s）。原始异常：%s。"
                "电脑关机时手机端将等约 8 秒按断链判定（预期降级），服务与控制台不受影响。",
                reason,
                detail,
            )
            return False

    def _start_impl(self) -> bool:
        """真正的订阅流程；异常统一由 start() 兜住。"""
        try:
            import win32evtlog
        except Exception as exc:  # noqa: BLE001 - pywin32 缺失或导入失败都不能拖垮服务
            reason, detail = _describe_failure(exc)
            reason = "pywin32 不可用（导入 win32evtlog 失败）"
            _record(False, reason=reason, detail=detail)
            log.warning(
                "关机事件监听已降级：%s。原始异常：%s。"
                "电脑关机时手机端将等约 8 秒按断链判定（预期降级），服务与控制台不受影响。",
                reason,
                detail,
            )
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

        last_error: BaseException | None = None
        last_form = ""
        # 最终快照优先记「有意义的失败」：权限拒绝/具体错误 > 参数签名不匹配（TypeError）。
        # 否则三种形式都试完后，最后的 TypeError 会把真正的「拒绝访问」覆盖掉。
        best_error: BaseException | None = None
        best_form = ""
        for name, call in candidates:
            try:
                self._handle = call()
            except TypeError as exc:
                # TypeError 只可能是「这个版本的 pywin32 不认这组参数」，换下一种签名
                last_error = exc
                last_form = name
                log.info("EvtSubscribe(%s) 调用形式不被当前 pywin32 接受（%s），尝试下一种", name, exc)
                continue
            except Exception as exc:  # noqa: BLE001 - 订阅失败只降级
                last_error = exc
                last_form = name
                best_error = exc
                best_form = name
                reason, detail = _describe_failure(exc)
                # 错误码 5 是权限问题，与调用形式无关：再试另外两种签名只会多两条 TypeError，直接收口。
                if _winerror_of(exc) == 5:
                    log.warning(
                        "订阅 System 日志失败（EvtSubscribe 形式=%s）：%s。原始异常：%s。"
                        "权限问题与调用形式无关，停止尝试。",
                        name,
                        reason,
                        detail,
                    )
                    break
                log.warning(
                    "订阅 System 日志失败（EvtSubscribe 形式=%s）：%s。原始异常：%s。继续尝试下一种形式。",
                    name,
                    reason,
                    detail,
                )
                continue
            self._form = name
            self._started = True
            _record(True, form=name)
            log.info("关机事件监听已就绪：已订阅 System 日志 Event ID %d（EvtSubscribe 形式=%s）", SHUTDOWN_EVENT_ID, name)
            return True

        # 三种形式都失败：统一写一条中文降级说明（带原始异常文本），并记状态。
        # best_error 存在时优先用它（通常是权限/具体错误），否则才用最后一次 TypeError。
        final_error = best_error if best_error is not None else last_error
        final_form = best_form if best_error is not None else last_form
        reason, detail = _describe_failure(final_error)
        _record(False, reason=reason, detail=detail, form=final_form)
        self._started = False
        log.warning(
            "关机事件监听已降级：无法订阅 System 日志的 %d（%s）。原始异常：%s。"
            "电脑关机时手机端将等约 8 秒按断链判定（预期降级），服务与控制台不受影响。",
            SHUTDOWN_EVENT_ID,
            reason,
            detail,
        )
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
        """停止订阅；**不重置模块级状态**——能力有没有变，不因为停一次服务而改变。"""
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
