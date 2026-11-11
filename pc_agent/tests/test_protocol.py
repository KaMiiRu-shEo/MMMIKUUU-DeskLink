"""协议用例（PLAN §7.1：未知 type、hello 字段、collector 默认不发、debug 关闭忽略）。"""

import asyncio

from aiohttp.test_utils import TestClient, TestServer

from collectors.afterburner import AfterburnerCollector
from config import parse_config
from debug import DebugChannel
from main import build_app
from ws_server import ConnectionHub

TOKEN = "test-token"


def _make_config(debug=False):
    return parse_config({"token": TOKEN, "port": 8765, "debug": {"enabled": debug}})


async def _connect(client):
    return await client.ws_connect("/ws", headers={"Authorization": f"Bearer {TOKEN}"})


async def _receive(ws, timeout=5):
    return await asyncio.wait_for(ws.receive_json(), timeout)


def test_hello_then_power_on_connect():
    async def scenario():
        hub = ConnectionHub("1.0", "MY-PC")
        client = TestClient(TestServer(build_app(_make_config(), hub, DebugChannel(False))))
        await client.start_server()
        try:
            ws = await _connect(client)
            hello = await _receive(ws)
            assert hello["type"] == "hello"
            assert hello["data"] == {"agentVersion": "1.0", "pcName": "MY-PC"}
            assert isinstance(hello["ts"], int)

            power = await _receive(ws)
            assert power["type"] == "power"
            assert power["data"] == {"state": "on"}

            assert hub.count == 1
            await ws.close()
        finally:
            await client.close()

    asyncio.run(scenario())


def test_ping_gets_pong():
    async def scenario():
        hub = ConnectionHub("1.0", "PC")
        client = TestClient(TestServer(build_app(_make_config(), hub, DebugChannel(False))))
        await client.start_server()
        try:
            ws = await _connect(client)
            await _receive(ws)  # hello
            await _receive(ws)  # power
            await ws.send_json({"type": "ping", "ts": 1, "data": {}})
            assert (await _receive(ws))["type"] == "pong"
            await ws.close()
        finally:
            await client.close()

    asyncio.run(scenario())


def test_unknown_type_is_ignored():
    async def scenario():
        hub = ConnectionHub("1.0", "PC")
        client = TestClient(TestServer(build_app(_make_config(), hub, DebugChannel(False))))
        await client.start_server()
        try:
            ws = await _connect(client)
            await _receive(ws)
            await _receive(ws)
            await ws.send_json({"type": "no-such-type", "data": {"x": 1}})
            await ws.send_json({"type": "ping", "data": {}})
            nxt = await _receive(ws)
            assert nxt["type"] == "pong", "未知 type 必须静默忽略，下一帧应直接是 pong"
            await ws.close()
        finally:
            await client.close()

    asyncio.run(scenario())


def test_request_status_returns_current_power():
    async def scenario():
        hub = ConnectionHub("1.0", "PC")
        hub.set_power("off")
        client = TestClient(TestServer(build_app(_make_config(), hub, DebugChannel(False))))
        await client.start_server()
        try:
            ws = await _connect(client)
            await _receive(ws)
            power = await _receive(ws)
            assert power["data"] == {"state": "off"}
            await ws.send_json({"type": "requestStatus", "data": {}})
            again = await _receive(ws)
            assert again["type"] == "power"
            assert again["data"] == {"state": "off"}
            await ws.close()
        finally:
            await client.close()

    asyncio.run(scenario())


def test_debug_disabled_ignores_frames():
    async def scenario():
        hub = ConnectionHub("1.0", "PC")
        client = TestClient(TestServer(build_app(_make_config(), hub, DebugChannel(False))))
        await client.start_server()
        try:
            ws = await _connect(client)
            await _receive(ws)
            await _receive(ws)
            await ws.send_json({"type": "debug", "data": {"action": "mockPower", "params": {"state": "off"}}})
            await ws.send_json({"type": "ping", "data": {}})
            nxt = await _receive(ws)
            assert nxt["type"] == "pong", "debug 关闭时必须完全忽略，不能回 power"
            await ws.close()
        finally:
            await client.close()

    asyncio.run(scenario())


def test_debug_enabled_answers_dump_state():
    async def scenario():
        hub = ConnectionHub("1.0", "PC")
        channel = DebugChannel(True, 1500, [])
        client = TestClient(TestServer(build_app(_make_config(debug=True), hub, channel)))
        await client.start_server()
        try:
            ws = await _connect(client)
            await _receive(ws)
            await _receive(ws)
            await ws.send_json({"type": "debug", "data": {"action": "dumpState", "params": {}}})
            reply = await _receive(ws)
            assert reply["type"] == "debug"
            result = reply["data"]["result"]
            assert result["power"] == "on"
            assert result["connections"] == 1
            assert "collectors" in result
            await ws.close()
        finally:
            await client.close()

    asyncio.run(scenario())


def test_collector_disabled_emits_nothing():
    async def scenario():
        collector = AfterburnerCollector(None)
        assert collector.enabled is False
        assert await collector.collect() == {}
        await collector.close()

    asyncio.run(scenario())


def test_broadcast_reaches_two_clients_and_count_drops():
    """T1.3 验收：2 个客户端各自收到广播；断开后 hub 计数归零。"""

    async def scenario():
        hub = ConnectionHub("1.0", "PC")
        client = TestClient(TestServer(build_app(_make_config(), hub, DebugChannel(False))))
        await client.start_server()
        try:
            ws1 = await _connect(client)
            ws2 = await _connect(client)
            for ws in (ws1, ws2):
                await _receive(ws)  # hello
                await _receive(ws)  # power
            assert hub.count == 2

            await hub.broadcast("power", {"state": "off"})
            for ws in (ws1, ws2):
                frame = await _receive(ws)
                assert frame["type"] == "power"
                assert frame["data"] == {"state": "off"}

            await ws1.close()
            await ws2.close()
            for _ in range(30):
                if hub.count == 0:
                    break
                await asyncio.sleep(0.1)
            assert hub.count == 0, "客户端断开后连接计数必须归零"
        finally:
            await client.close()

    asyncio.run(scenario())


def test_afterburner_parses_lowercase_fields():
    xml = """
    <HardwareMonitor>
      <HardwareMonitorEntry>
        <srcName>CPU usage</srcName>
        <srcUnits>%</srcUnits>
        <data>37.5</data>
      </HardwareMonitorEntry>
      <HardwareMonitorEntry>
        <srcName>GPU temperature</srcName>
        <srcUnits>°C</srcUnits>
        <data>62</data>
      </HardwareMonitorEntry>
      <HardwareMonitorEntry>
        <srcName>Unknown metric</srcName>
        <data>1</data>
      </HardwareMonitorEntry>
    </HardwareMonitor>
    """
    metrics = AfterburnerCollector.parse_metrics(xml)
    assert metrics == {"cpu_usage": 37.5, "gpu_temp": 62}
