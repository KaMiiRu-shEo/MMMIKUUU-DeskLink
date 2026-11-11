"""WebSocket 路由与连接管理（T1.2 / T1.3）。

与 ``http_server`` 同属一个 aiohttp Application、同一个端口（F-01：不要另起
``websockets`` 服务，两个库各自 bind 会撞 WinError 10048）。

职责：
- 握手前做 Bearer 鉴权，失败直接 401（不建立连接）；
- 连上先推 ``hello``，紧接着补一帧当前 ``power`` 状态（防止连接早于状态变化）；
- 收 ``ping`` 回 ``pong``、收 ``requestStatus`` 回 ``power``、收 ``debug`` 交给 DebugChannel；
- 未知 type 静默忽略（PLAN §6.1）。
"""

from __future__ import annotations

import json
import logging
import time
from typing import Any

from aiohttp import WSMsgType, web

from auth import is_authorized, unauthorized

log = logging.getLogger(__name__)

MAX_FRAME_BYTES = 64 * 1024
PC_HEARTBEAT_SECONDS = 30  # §6.3 WS_HEARTBEAT_PC，仅兜底；手机 3s ping 保活


def frame(type_: str, data: dict[str, Any] | None = None, ts: int | None = None) -> dict[str, Any]:
    """消息信封（§6.1）。data 缺失按空对象。"""
    return {
        "type": type_,
        "ts": int(time.time() * 1000) if ts is None else ts,
        "data": {} if data is None else data,
    }


class ConnectionHub:
    """连接表 + 广播。计数用于 T1.3 验收（断开后归零）。"""

    def __init__(self, agent_version: str, pc_name: str) -> None:
        self.agent_version = agent_version
        self.pc_name = pc_name
        self.power_state = "on"
        self._clients: set[web.WebSocketResponse] = set()

    @property
    def count(self) -> int:
        return len(self._clients)

    def attach(self, ws: web.WebSocketResponse) -> None:
        self._clients.add(ws)
        log.info("客户端接入，当前连接数=%d", self.count)

    def detach(self, ws: web.WebSocketResponse) -> None:
        self._clients.discard(ws)
        log.info("客户端断开，当前连接数=%d", self.count)

    def set_power(self, state: str) -> None:
        self.power_state = state

    async def broadcast(self, type_: str, data: dict[str, Any] | None = None) -> None:
        if not self._clients:
            return
        text = json.dumps(frame(type_, data), ensure_ascii=False, separators=(",", ":"))
        for ws in list(self._clients):
            if ws.closed:
                self._clients.discard(ws)
                continue
            try:
                await ws.send_str(text)
            except (ConnectionResetError, RuntimeError) as exc:
                log.debug("广播到已失效连接：%s", exc)
                self._clients.discard(ws)

    async def close_all(self) -> None:
        for ws in list(self._clients):
            try:
                await ws.close(code=WSMsgType.CLOSE, message=b"agent shutdown")
            except Exception:  # noqa: BLE001 - 关闭阶段不抛
                pass
            self._clients.discard(ws)


async def handle_client(
    request: web.Request,
    *,
    hub: ConnectionHub,
    token: str,
    debug_channel: Any = None,
) -> web.StreamResponse:
    if not is_authorized(request.headers, token):
        log.warning("WS 握手被拒绝：鉴权失败（remote=%s）", request.remote)
        return unauthorized()

    ws = web.WebSocketResponse(heartbeat=PC_HEARTBEAT_SECONDS, max_msg_size=MAX_FRAME_BYTES)
    await ws.prepare(request)
    hub.attach(ws)

    try:
        await ws.send_json(frame("hello", {"agentVersion": hub.agent_version, "pcName": hub.pc_name}))
        await ws.send_json(frame("power", {"state": hub.power_state}))

        async for msg in ws:
            if msg.type == WSMsgType.TEXT:
                await _dispatch(msg.data, ws=ws, hub=hub, debug_channel=debug_channel)
            elif msg.type == WSMsgType.BINARY:
                log.debug("忽略二进制帧 %d 字节", len(msg.data))
            elif msg.type == WSMsgType.ERROR:
                log.warning("WS 异常：%s", ws.exception())
    finally:
        hub.detach(ws)
    return ws


async def _dispatch(raw: str, *, ws: web.WebSocketResponse, hub: ConnectionHub, debug_channel: Any) -> None:
    try:
        payload = json.loads(raw)
    except json.JSONDecodeError:
        log.debug("忽略非 JSON 帧：%.80s", raw)
        return
    if not isinstance(payload, dict):
        log.debug("忽略非对象帧：%.80s", raw)
        return

    msg_type = payload.get("type")
    data = payload.get("data")
    if not isinstance(data, dict):
        data = {}

    if msg_type == "ping":
        await ws.send_json(frame("pong", {}))
    elif msg_type == "requestStatus":
        await ws.send_json(frame("power", {"state": hub.power_state}))
    elif msg_type == "debug":
        if debug_channel is not None:
            await debug_channel.handle(data, ws=ws, hub=hub)
    else:
        log.debug("忽略未知消息类型：%r", msg_type)
