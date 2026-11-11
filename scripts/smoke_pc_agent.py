"""T1.2 冒烟：真起 main.py 子进程，用真实 socket 验证 /status 与 WS 握手。

不依赖 pytest，只用 stdlib + aiohttp，可直接在目标 Python 上跑：

    python scripts/smoke_pc_agent.py --python "py -3.11"   # 或省略 --python 用当前解释器

判定：四项全 PASS 才打印 SMOKE PASS（退出码 0）。
"""

from __future__ import annotations

import argparse
import asyncio
import json
import os
import socket
import subprocess
import sys
import tempfile
import time
from pathlib import Path

import aiohttp

ROOT = Path(__file__).resolve().parents[1]
AGENT_MAIN = ROOT / "pc_agent" / "main.py"
TOKEN = "smoke-token"


def free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


async def wait_until_listening(port: int, deadline: float = 15.0) -> bool:
    end = time.monotonic() + deadline
    while time.monotonic() < end:
        try:
            reader, writer = await asyncio.open_connection("127.0.0.1", port)
        except OSError:
            await asyncio.sleep(0.2)
            continue
        writer.close()
        await writer.wait_closed()
        try:
            reader.feed_eof()
        except Exception:  # noqa: BLE001
            pass
        return True
    return False


async def run_checks(port: int) -> list[tuple[str, bool, str]]:
    results: list[tuple[str, bool, str]] = []
    base = f"http://127.0.0.1:{port}"
    timeout = aiohttp.ClientTimeout(total=5)

    async with aiohttp.ClientSession(timeout=timeout) as session:
        async with session.get(f"{base}/status") as resp:
            body = await resp.text()
            results.append(("GET /status without token -> 401", resp.status == 401 and "unauthorized" in body, f"{resp.status} {body[:60]}"))

        async with session.get(f"{base}/status", headers={"Authorization": f"Bearer {TOKEN}"}) as resp:
            data = await resp.json()
            ok = resp.status == 200 and data.get("state") == "on" and data.get("agentVersion") == "1.0"
            results.append(("GET /status with token -> 200 on/1.0", ok, f"{resp.status} {json.dumps(data, ensure_ascii=False)}"))

        ws = await session.ws_connect(f"{base}/ws", headers={"Authorization": f"Bearer {TOKEN}"})
        hello = await ws.receive_json(timeout=5)
        power = await ws.receive_json(timeout=5)
        results.append(
            (
                "WS handshake -> hello(agentVersion, pcName) then power.on",
                hello.get("type") == "hello" and "agentVersion" in hello.get("data", {}) and power.get("type") == "power" and power.get("data", {}).get("state") == "on",
                f"{json.dumps(hello, ensure_ascii=False)} / {json.dumps(power, ensure_ascii=False)}",
            )
        )
        await ws.send_json({"type": "ping", "ts": 1, "data": {}})
        pong = await ws.receive_json(timeout=5)
        results.append(("ping -> pong", pong.get("type") == "pong", json.dumps(pong, ensure_ascii=False)))
        await ws.close()

        try:
            await session.ws_connect(f"{base}/ws", headers={"Authorization": "Bearer wrong"})
        except aiohttp.WSServerHandshakeError as exc:
            results.append(("WS wrong token -> handshake 401", exc.status == 401, f"status={exc.status}"))
        else:
            results.append(("WS wrong token -> handshake 401", False, "handshake unexpectedly succeeded"))

    return results


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--python", default=sys.executable, help="用于启动 Agent 的解释器")
    parser.add_argument("--port", type=int, default=0, help="0 表示随机空闲端口")
    args = parser.parse_args()

    port = args.port or free_port()
    workdir = Path(tempfile.mkdtemp(prefix="desklink-smoke-"))
    config_path = workdir / "config.json"
    config_path.write_text(
        json.dumps({"token": TOKEN, "port": port, "pcName": "SMOKE-PC", "logLevel": "INFO", "debug": {"enabled": False}}),
        encoding="utf-8",
    )
    log_path = workdir / "agent.log"

    cmd = [*args.python.split(), str(AGENT_MAIN), "--config", str(config_path), "--no-tray"]
    with open(log_path, "w", encoding="utf-8") as log_file:
        proc = subprocess.Popen(cmd, stdout=log_file, stderr=subprocess.STDOUT, cwd=str(ROOT / "pc_agent"))

    try:
        if not asyncio.run(wait_until_listening(port)):
            print("Agent 未能在 15s 内监听端口，日志尾部：")
            print(log_path.read_text(encoding="utf-8", errors="replace")[-2000:])
            return 1

        results = asyncio.run(run_checks(port))
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            proc.kill()

    failed = 0
    for name, ok, detail in results:
        print(f"[{'PASS' if ok else 'FAIL'}] {name}")
        if not ok:
            failed += 1
            print(f"       {detail}")

    print()
    if failed:
        print(f"SMOKE FAILED（{failed} 项），日志：{log_path}")
        return 1
    print("SMOKE PASS")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
