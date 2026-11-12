"""假电脑端（**测试工具**，不是交付物）：可控地推 ``power.on`` / ``power.off`` 并模拟拔网线。

为什么需要它
------------
任务 08 要验「电脑一关，手机自动收摊；电脑一开，手机自动铺开」，但真关机会把正在
跑测试的这台电脑关掉。这个脚本假扮 DeskLink 电脑端，让人为控制电源帧与链路：

- **8765**：给手机用的接口（与真电脑端一致）——``/ws`` 与 ``/status``；
- **8766**：给测试者用的控制接口（单独一个端口，这样 ``/down`` 停掉 8765 之后还能把端口开回来）。

| 控制地址（8766） | 作用 |
|---|---|
| ``GET /on``     | 推一帧 ``power.on`` 并恢复回包（等于「电脑开机」） |
| ``GET /off``    | 推一帧 ``power.off``（等于「电脑收到 1074」） |
| ``GET /silent`` | 不再回 ``ping`` / ``requestStatus``，但 TCP 连接保持（等于「拔网线」） |
| ``GET /loud``   | 恢复回包（等于「插回网线」） |
| ``GET /down``   | 不回包**且**停掉 8765 监听（等于「拔网线 + 电脑端进程也没了」） |
| ``GET /up``     | 重新监听 8765 并推 ``power.on``（等于「插回网线」） |
| ``GET /close``  | 直接断开 WS（等于「电脑端进程被杀」） |
| ``GET /status`` | 看当前电源状态、silent 标记与连接数 |

它**不做 token 校验**（只在本机局域网测试用），也不实现 perf / debug 通道。
真关机验收是人工步骤，见 ``docs/验收报告/08-报告.md`` §七。

跑法::

    .venv\\Scripts\\python.exe scripts\\fake_pc_agent.py
    # 另一个窗口（控制走 8766，不影响被停掉的 8765）：
    curl http://127.0.0.1:8766/off
"""

from __future__ import annotations

import asyncio
import json
import logging
import time
from typing import Any

from aiohttp import WSMsgType, web

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("fake-pc")

# 假电脑的全局状态
STATE: dict[str, Any] = {
    "power": "on",      # 当前电源状态：on / off
    "silent": False,    # True = 不回任何帧（模拟拔网线）
    "clients": set(),   # 当前连着的手机会话
    "site": None,       # 8765 的监听器（/down 与 /up 开关它）
    "runner": None,
}


def now_ms() -> int:
    """毫秒时间戳，与协议里的 ``ts`` 一致。"""
    return int(time.time() * 1000)


async def broadcast_power() -> None:
    """把当前电源状态推给所有已连接的手机端。"""
    frame = {"type": "power", "ts": now_ms(), "data": {"state": STATE["power"]}}
    for ws in list(STATE["clients"]):
        try:
            await ws.send_json(frame)
            log.info("已推送 power.%s", STATE["power"])
        except Exception as exc:  # noqa: BLE001 - 测试工具，连接坏了就直接丢
            log.warning("推送失败：%s", exc)
            STATE["clients"].discard(ws)


# ----------------------------------------------------------------------
# 8765：手机端接口
# ----------------------------------------------------------------------

async def ws_handler(request: web.Request) -> web.WebSocketResponse:
    """WS 入口：握手即发 hello + 当前 power，之后按需回 pong / power。"""
    ws = web.WebSocketResponse(heartbeat=None)
    await ws.prepare(request)
    STATE["clients"].add(ws)
    log.info("手机端已连接（共 %d 个）", len(STATE["clients"]))

    await ws.send_json(
        {"type": "hello", "ts": now_ms(), "data": {"agentVersion": "fake-0.1", "pcName": "FAKE-PC"}}
    )
    await ws.send_json({"type": "power", "ts": now_ms(), "data": {"state": STATE["power"]}})

    async for msg in ws:
        if msg.type != WSMsgType.TEXT:
            continue
        try:
            frame = json.loads(msg.data)
        except json.JSONDecodeError:
            log.warning("收到非 JSON 帧：%r", msg.data[:80])
            continue

        kind = frame.get("type")
        if STATE["silent"]:
            # 模拟拔网线：收到什么都不回（手机端 8 秒后自己判离线）
            log.info("silent 模式：忽略 %s", kind)
            continue
        if kind == "ping":
            await ws.send_json({"type": "pong", "ts": now_ms(), "data": {}})
        elif kind == "requestStatus":
            await ws.send_json({"type": "power", "ts": now_ms(), "data": {"state": STATE["power"]}})
        else:
            log.info("忽略帧：%s", kind)

    STATE["clients"].discard(ws)
    log.info("手机端已断开（剩 %d 个）", len(STATE["clients"]))
    return ws


async def status_handler(request: web.Request) -> web.Response:
    """``/status``：给面板可见时的轮询用，字段与真电脑端一致。"""
    return web.json_response({"state": STATE["power"], "agentVersion": "fake-0.1"})


# ----------------------------------------------------------------------
# 8766：测试者控制接口
# ----------------------------------------------------------------------

async def control_handler(request: web.Request) -> web.Response:
    """控制入口：``/on`` ``/off`` ``/silent`` ``/loud`` ``/down`` ``/up`` ``/close`` ``/status``。"""
    cmd = request.match_info["cmd"]
    if cmd == "on":
        STATE["power"] = "on"
        STATE["silent"] = False
        await broadcast_power()
    elif cmd == "off":
        STATE["power"] = "off"
        await broadcast_power()
    elif cmd == "silent":
        STATE["silent"] = True
        log.info("进入 silent：不再回包，模拟拔网线")
    elif cmd == "loud":
        STATE["silent"] = False
        log.info("退出 silent：恢复回包，模拟插回网线")
    elif cmd == "down":
        # 真正的「拔网线」：既不再回包，也不再监听 8765，手机端重连会直接失败
        STATE["silent"] = True
        site = STATE.get("site")
        if site is not None:
            await site.stop()
            STATE["site"] = None
            log.info("已停止监听 8765（模拟网线拔掉 / 电脑端不在）")
    elif cmd == "up":
        await start_site()
        STATE["power"] = "on"
        STATE["silent"] = False
        await broadcast_power()
        log.info("已恢复监听 8765 并推送 power.on")
    elif cmd == "close":
        for ws in list(STATE["clients"]):
            await ws.close()
        STATE["clients"].clear()
        log.info("已主动断开所有连接")
    elif cmd != "status":
        return web.json_response({"error": "unknown command"}, status=404)

    return web.json_response(
        {"power": STATE["power"], "silent": STATE["silent"], "clients": len(STATE["clients"])}
    )


# ----------------------------------------------------------------------
# 启动
# ----------------------------------------------------------------------

async def start_site() -> None:
    """（重新）开始监听 8765；``/up`` 用它把手机端接口开回来。"""
    if STATE.get("site") is not None:
        return
    site = web.TCPSite(STATE["runner"], "0.0.0.0", 8765)
    await site.start()
    STATE["site"] = site
    log.info("正在监听 0.0.0.0:8765（手机端接口）")


async def heartbeat_loop() -> None:
    """每 5 秒给所有连接发一帧 ``pong``，顺便清理已经死掉、但从没报错的连接。

    为什么需要：手机重启/断网时 TCP 可能「静默死亡」（没有 FIN/RST），
    ``clients`` 里会留着幽灵条目，``/status`` 的数字就不准了。
    注意 **silent 模式不发**，否则会破坏「拔网线」的模拟。
    """
    while True:
        await asyncio.sleep(5)
        if STATE["silent"]:
            continue
        for ws in list(STATE["clients"]):
            try:
                await ws.send_json({"type": "pong", "ts": now_ms(), "data": {}})
            except Exception as exc:  # noqa: BLE001
                log.warning("心跳发送失败，移除已死的连接：%s", exc)
                STATE["clients"].discard(ws)


async def main() -> None:
    phone_app = web.Application()
    phone_app.router.add_get("/ws", ws_handler)
    phone_app.router.add_get("/status", status_handler)
    runner = web.AppRunner(phone_app)
    await runner.setup()
    STATE["runner"] = runner
    await start_site()

    control_app = web.Application()
    control_app.router.add_get("/{cmd}", control_handler)
    control_runner = web.AppRunner(control_app)
    await control_runner.setup()
    await web.TCPSite(control_runner, "0.0.0.0", 8766).start()

    log.info("假电脑端已启动：ws=ws://0.0.0.0:8765/ws 控制=http://127.0.0.1:8766/{on|off|silent|loud|down|up|close|status}")
    asyncio.create_task(heartbeat_loop())
    await asyncio.Event().wait()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        log.info("已退出")
