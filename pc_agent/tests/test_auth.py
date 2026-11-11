"""鉴权用例（PLAN §7.1 的 PC 协议清单：鉴权）。"""

import asyncio

from aiohttp.test_utils import TestClient, TestServer

from auth import extract_bearer, is_authorized
from config import parse_config
from debug import DebugChannel
from main import build_app
from ws_server import ConnectionHub

TOKEN = "test-token"


def _make_config(token=TOKEN, debug=False):
    return parse_config({"token": token, "port": 8765, "debug": {"enabled": debug}})


def test_extract_bearer_variants():
    assert extract_bearer({"Authorization": "Bearer abc"}) == "abc"
    assert extract_bearer({"Authorization": "bearer abc"}) == "abc"
    assert extract_bearer({"Authorization": "Bearer  abc "}) == "abc"
    assert extract_bearer({"Authorization": "Basic abc"}) is None
    assert extract_bearer({"Authorization": ""}) is None
    assert extract_bearer({}) is None


def test_empty_token_means_no_auth():
    assert is_authorized({}, "") is True
    assert is_authorized({"Authorization": "Bearer whatever"}, "") is True


def test_status_requires_token():
    async def scenario():
        hub = ConnectionHub("1.0", "PC")
        client = TestClient(TestServer(build_app(_make_config(), hub, DebugChannel(False))))
        await client.start_server()
        try:
            resp = await client.get("/status")
            assert resp.status == 401
            assert await resp.json() == {"error": "unauthorized"}

            resp = await client.get("/status", headers={"Authorization": "Bearer wrong"})
            assert resp.status == 401

            resp = await client.get("/status", headers={"Authorization": f"Bearer {TOKEN}"})
            assert resp.status == 200
            assert await resp.json() == {"state": "on", "agentVersion": "1.0"}
        finally:
            await client.close()

    asyncio.run(scenario())


def test_ws_handshake_rejected_without_token():
    async def scenario():
        hub = ConnectionHub("1.0", "PC")
        client = TestClient(TestServer(build_app(_make_config(), hub, DebugChannel(False))))
        await client.start_server()
        try:
            resp = await client.get("/ws")
            assert resp.status == 401
            resp = await client.get("/ws", headers={"Authorization": "Bearer wrong"})
            assert resp.status == 401
            assert hub.count == 0
        finally:
            await client.close()

    asyncio.run(scenario())


def test_empty_token_allows_unanuthenticated_ws():
    async def scenario():
        hub = ConnectionHub("1.0", "PC")
        client = TestClient(TestServer(build_app(_make_config(token=""), hub, DebugChannel(False))))
        await client.start_server()
        try:
            ws = await client.ws_connect("/ws")
            frame = await asyncio.wait_for(ws.receive_json(), 5)
            assert frame["type"] == "hello"
            await ws.close()
        finally:
            await client.close()

    asyncio.run(scenario())
