"""电脑端 Debug 命令通道（T1.6，默认关闭，FEASIBILITY F-09）。

``debug.enabled=false`` 时：收到 ``debug`` 帧**完全忽略** —— 不回复、不建队列、只打 debug 日志。
``debug.enabled=true`` 时支持：

| action | 行为 |
|---|---|
| ``mockPower`` | 用 ``params.state`` 推一帧 ``power``（不改真实系统状态，也不改 hub 的当前状态） |
| ``mockPerf``  | 按 ``mockPerfIntervalMs`` 周期推随机 ``perf``，直到 ``mockPerf stop`` 或服务退出 |
| ``dumpState`` | 回一帧 ``debug``，data.result 含 power / 连接数 / 采集器状态 |

事件环形缓冲固定 200 条（设计书 §17.6），只存内存，不写文件不上传。
"""

from __future__ import annotations

import asyncio
import logging
import random
import time
from collections import deque
from typing import Any

log = logging.getLogger(__name__)

EVENT_BUFFER_SIZE = 200
PERF_FIELDS = (
    "cpu_usage",
    "cpu_temp",
    "gpu_usage",
    "gpu_temp",
    "mem_used",
    "mem_total",
    "net_up",
    "net_down",
    "disk_read",
    "disk_write",
    "fan_cpu",
    "fps",
)


class DebugChannel:
    def __init__(self, enabled: bool, mock_perf_interval_ms: int = 1500, collectors: Any = None) -> None:
        self.enabled = enabled
        self.mock_perf_interval_ms = max(100, int(mock_perf_interval_ms))
        self._collectors = collectors
        self._events: deque[dict[str, Any]] = deque(maxlen=EVENT_BUFFER_SIZE)
        self._mock_perf_task: asyncio.Task[None] | None = None

    @property
    def events(self) -> list[dict[str, Any]]:
        return list(self._events)

    def record(self, kind: str, **detail: Any) -> None:
        if not self.enabled:
            return
        self._events.append({"ts": int(time.time() * 1000), "kind": kind, **detail})

    async def handle(self, data: dict[str, Any], *, ws: Any, hub: Any) -> None:
        action = data.get("action")
        params = data.get("params") if isinstance(data.get("params"), dict) else {}

        if not self.enabled:
            log.debug("Debug 通道关闭，忽略 action=%r", action)
            return

        self.record("debug", action=action)

        if action == "mockPower":
            state = params.get("state")
            if state not in ("on", "off"):
                log.warning("mockPower 参数非法：state=%r（应为 on/off）", state)
                return
            await ws.send_json({"type": "power", "ts": int(time.time() * 1000), "data": {"state": state}})
        elif action == "mockPerf":
            if params.get("stop"):
                self._stop_mock_perf()
            else:
                self._start_mock_perf(hub)
        elif action == "dumpState":
            await self._dump_state(ws, hub)
        else:
            log.debug("未知 debug action：%r", action)

    def _start_mock_perf(self, hub: Any) -> None:
        if self._mock_perf_task is not None and not self._mock_perf_task.done():
            return
        self._mock_perf_task = asyncio.create_task(self._mock_perf_loop(hub))
        log.info("已开始推送模拟 perf（间隔 %dms）", self.mock_perf_interval_ms)

    def _stop_mock_perf(self) -> None:
        if self._mock_perf_task is not None and not self._mock_perf_task.done():
            self._mock_perf_task.cancel()
            log.info("已停止推送模拟 perf")
        self._mock_perf_task = None

    async def _mock_perf_loop(self, hub: Any) -> None:
        try:
            while True:
                await hub.broadcast("perf", {"metrics": random_metrics()})
                await asyncio.sleep(self.mock_perf_interval_ms / 1000)
        except asyncio.CancelledError:
            raise

    async def _dump_state(self, ws: Any, hub: Any) -> None:
        collectors: list[dict[str, Any]] = []
        if self._collectors is not None:
            for collector in self._collectors:
                collectors.append({"name": collector.name, "enabled": bool(collector.enabled)})
        result = {
            "power": hub.power_state,
            "connections": hub.count,
            "collectors": collectors,
            "pcName": hub.pc_name,
            "agentVersion": hub.agent_version,
        }
        await ws.send_json({"type": "debug", "ts": int(time.time() * 1000), "data": {"action": "dumpState", "result": result}})

    async def close(self) -> None:
        self._stop_mock_perf()


def random_metrics() -> dict[str, Any]:
    return {
        "cpu_usage": round(random.uniform(5, 95), 1),
        "cpu_temp": round(random.uniform(40, 90), 1),
        "gpu_usage": round(random.uniform(5, 99), 1),
        "gpu_temp": round(random.uniform(40, 85), 1),
        "mem_used": random.randint(4096, 16384),
        "mem_total": 32768,
        "net_up": round(random.uniform(0, 1000), 1),
        "net_down": round(random.uniform(0, 5000), 1),
        "disk_read": round(random.uniform(0, 500), 1),
        "disk_write": round(random.uniform(0, 300), 1),
        "fan_cpu": random.randint(800, 2200),
        "fps": random.randint(60, 240),
    }
