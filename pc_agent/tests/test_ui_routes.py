"""控制台站点 / UI 后端用例（任务 27）。

覆盖任务书点名的四条：
1) 非本机 IP 访问 /ui 与 /api/status 返回 403，且文案是中文；
2) PUT /api/config 非法端口被拒且原文件不变；
3) POST /api/service start -> stop -> start 三轮后，服务站点 8765 仍可用、控制台 8766 全程可用；
4) GET /api/qr 的 payload 与配置一致、pngDataUrl 是合法 PNG。

另外补了静态文件白名单、日志尾、开机自启、原子写失败回滚等边界。
不依赖真机；开机自启用例把 autostart 模块函数替换成假实现，绝不碰真实注册表。
"""

import asyncio
import base64
import json
from unittest import mock
from urllib.parse import parse_qs, urlparse

import aiohttp
import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer, make_mocked_request

import autostart
import ui_routes
from config import load_config
from runtime import AgentRuntime, local_ipv4

TOKEN = "test-token-27"
BASE_CONFIG = {
    "token": TOKEN,
    "port": 8765,
    "pcName": "TEST-PC",
    "logLevel": "INFO",
    "debug": {"enabled": False, "mockPerfIntervalMs": 1500},
    "collectors": {
        "afterburner": {
            "enabled": False,
            "host": "127.0.0.1",
            "port": 82,
            "username": "MSIAfterburner",
            "password": "",
        }
    },
}


def _make_app(tmp_path, overrides=None, log_name="agent.log"):
    """在临时目录里写一份 config.json，并组装控制台 Application。"""
    raw = json.loads(json.dumps(BASE_CONFIG))
    if overrides:
        raw.update(overrides)
    config_path = tmp_path / "config.json"
    config_path.write_text(json.dumps(raw, ensure_ascii=False, indent=2), encoding="utf-8")
    config = load_config(config_path)
    runtime = AgentRuntime()
    app = ui_routes.build_ui_app(
        runtime=runtime,
        config_path=config_path,
        log_path=tmp_path / log_name,
        config=config,
    )
    return app, runtime, config_path, config


def _mocked(path, remote):
    """造一个来源 IP 可控的请求对象（aiohttp 的 TestServer 来源恒为 127.0.0.1）。"""
    transport = mock.Mock()
    transport.get_extra_info.side_effect = (
        lambda key: (remote, 54321) if key == "peername" else None
    )
    return make_mocked_request("GET", path, transport=transport)


def _run(test_func):
    """用例内部统一用 asyncio.run，与项目既有测试风格一致（不引 pytest-asyncio）。"""
    asyncio.run(test_func())


def test_is_local_request_accepts_only_loopback():
    for remote in ("127.0.0.1", "::1", "::ffff:127.0.0.1"):
        assert ui_routes.is_local_request(_mocked("/ui", remote)), remote
    for remote in ("192.168.1.4", "10.0.0.1", "::ffff:192.168.1.4", "0.0.0.0", "", None):
        assert not ui_routes.is_local_request(_mocked("/ui", remote)), remote
    assert ui_routes.normalize_remote("[::1]") == "::1"
    assert ui_routes.normalize_remote("::ffff:127.0.0.1") == "127.0.0.1"
    assert ui_routes.normalize_remote("not-an-ip") is None


def test_non_local_ip_gets_403_chinese(tmp_path):
    """任务书第 ① 条：非本机 IP 访问 /ui 与 /api/status 都是 403 + 中文。"""

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        state = app[ui_routes.CONSOLE_STATE_KEY]
        for remote in ("192.168.1.4", "10.1.2.3", "::ffff:192.168.1.4"):
            response = await ui_routes.handle_index(_mocked("/ui", remote), state=state)
            assert response.status == 403
            assert ui_routes.FORBIDDEN_TEXT in response.text

            response = await ui_routes.handle_status(_mocked("/api/status", remote), state=state)
            assert response.status == 403
            payload = json.loads(response.text)
            assert payload["message"] == ui_routes.FORBIDDEN_TEXT
            assert payload["error"] == "forbidden"

            # 写接口同样先过门禁（连请求体都不读）
            response = await ui_routes.handle_put_config(_mocked("/api/config", remote), state=state)
            assert response.status == 403
            response = await ui_routes.handle_clear_logs(_mocked("/api/logs", remote), state=state)
            assert response.status == 403

        # 本机来源不能被误伤
        response = await ui_routes.handle_index(_mocked("/ui", "127.0.0.1"), state=state)
        assert response.status == 200
        response = await ui_routes.handle_status(_mocked("/api/status", "::1"), state=state)
        assert response.status == 200

    _run(scenario)


def test_real_lan_ip_gets_403(tmp_path):
    """用一个临时监听在 0.0.0.0 上的应用，拿本机局域网 IP 真连一次，验证来源判定。"""

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        runner = web.AppRunner(app, access_log=None)
        await runner.setup()
        site = web.TCPSite(runner, host="0.0.0.0", port=0)
        await site.start()
        # 端口 0 交给系统分配，从监听 socket 上取回实际端口（仅测试用）
        port = site._server.sockets[0].getsockname()[1]
        lan = local_ipv4()
        try:
            async with aiohttp.ClientSession(trust_env=False) as session:
                async with session.get("http://127.0.0.1:%d/ui" % port) as response:
                    assert response.status == 200, "本机访问必须放行"
                if lan == "127.0.0.1":
                    # 机器没有局域网地址时，退回判定函数做等价断言
                    assert not ui_routes.is_local_request(_mocked("/ui", "192.168.1.4"))
                    return
                async with session.get("http://%s:%d/ui" % (lan, port)) as response:
                    assert response.status == 403, "局域网来源必须是 403"
                    assert ui_routes.FORBIDDEN_TEXT in await response.text()
                async with session.get("http://%s:%d/api/status" % (lan, port)) as response:
                    assert response.status == 403
                    assert (await response.json())["message"] == ui_routes.FORBIDDEN_TEXT
        finally:
            await runner.cleanup()

    _run(scenario)


def test_index_skeleton_and_redirect(tmp_path):
    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            response = await client.get("/ui")
            assert response.status == 200
            html = await response.text()
            # 任务 32 收口：旧占位注释已经被真实页面替换，断言跟着改成真实锚点。
            # 两个 tab、两个挂载点、三个脚本与面板样式都必须真的在页面里。
            assert 'id="tab-panel"' in html
            assert 'id="tab-settings"' in html
            assert 'id="settings-mount"' in html
            assert "面板" in html and "设置" in html
            assert "tokens.css" in html and "app.js" in html
            assert "/ui/dashboard.css" in html and "/ui/dashboard.js" in html
            assert "/ui/settings.js" in html
            assert "/ui/settings.css" not in html, "设置页样式由 settings.js 按需注入"

            response = await client.get("/", allow_redirects=False)
            assert response.status == 302
            assert response.headers["Location"] == "/ui"

            response = await client.get("/ui/tokens.css")
            assert response.status == 200
            assert response.headers["Content-Type"].startswith("text/css")
            css = await response.text()
            assert "#0B0B10" in css, "tokens.css 是色值唯一来源"

            response = await client.get("/ui/app.js")
            assert response.status == 200
            assert response.headers["Content-Type"].startswith("application/javascript")

            # 任务 32：打包后靠 ui_routes.WEB_DIR 找文件，这 4 个也必须是 200，
            # 否则 exe 里会出现「面板能开、设置页 404」这种只在打包后才暴露的问题。
            for name, content_type in (
                ("dashboard.css", "text/css"),
                ("dashboard.js", "application/javascript"),
                ("settings.html", "text/html"),
                ("settings.js", "application/javascript"),
                ("settings.css", "text/css"),
            ):
                response = await client.get("/ui/" + name)
                assert response.status == 200, name
                assert response.headers["Content-Type"].startswith(content_type), name
        finally:
            await client.close()

    _run(scenario)


def test_static_whitelist_blocks_traversal(tmp_path):
    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            for name in ("config.py", "a%5Cb.js", "..%2Fconfig.json", "%2E%2E%2Fconfig.json"):
                response = await client.get("/ui/" + name)
                assert response.status == 403, name
                assert ui_routes.FORBIDDEN_TEXT in await response.text()
            response = await client.get("/ui/nope.js")
            assert response.status == 404
        finally:
            await client.close()

    assert ui_routes.check_static_name("tokens.css") == "tokens.css"
    assert ui_routes.check_static_name("index.html") == "index.html"
    for bad in ("../config.json", "a\\b.js", "config.json", ".env", "", " config.js", "x" * 200):
        assert ui_routes.check_static_name(bad) is None, bad

    _run(scenario)


def test_put_config_rejects_invalid_values_and_keeps_file(tmp_path):
    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        before = config_path.read_bytes()
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            cases = [
                ({"port": 99999}, "1–65535"),
                ({"port": 0}, "1–65535"),
                ({"port": "8765"}, "1–65535"),
                ({"readyPort": 70000}, "1–65535"),
                ({"token": "abc$%"}, "token"),
                ({"token": 123}, "token"),
                ({"logLevel": "NOPE"}, "logLevel"),
            ]
            for patch, keyword in cases:
                response = await client.put("/api/config", json=patch)
                payload = await response.json()
                assert response.status == 400, patch
                assert payload["ok"] is False and keyword in payload["message"], (patch, payload)
                assert config_path.read_bytes() == before, "非法输入不得改动原文件"
            assert not list(tmp_path.glob("*.tmp")), "失败后不得残留临时文件"
        finally:
            await client.close()

    _run(scenario)


def test_put_config_saves_and_reports_restart(tmp_path):
    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            response = await client.put("/api/config", json={"token": "new-token_1", "readyPort": 4450})
            payload = await response.json()
            assert response.status == 200 and payload["ok"] is True
            assert payload["restartRequired"] is True, "改了 token 必须提示重启"
            saved = json.loads(config_path.read_text(encoding="utf-8"))
            assert saved["token"] == "new-token_1"
            assert saved["readyPort"] == 4450
            assert saved["collectors"]["afterburner"]["username"] == "MSIAfterburner", "未提交的字段必须保留"

            # 只改 readyPort：只影响面板显示，不需要重启
            response = await client.put("/api/config", json={"readyPort": 4451})
            payload = await response.json()
            assert response.status == 200 and payload["restartRequired"] is False
            assert json.loads(config_path.read_text(encoding="utf-8"))["readyPort"] == 4451
        finally:
            await client.close()

    _run(scenario)


def test_atomic_write_failure_keeps_original(tmp_path, monkeypatch):
    config_path = tmp_path / "config.json"
    config_path.write_text('{"token": "keep-me", "port": 8765}', encoding="utf-8")
    before = config_path.read_bytes()

    def boom(source, target):
        raise OSError("模拟替换失败")

    monkeypatch.setattr(ui_routes, "_replace_file", boom)
    with pytest.raises(OSError):
        ui_routes.atomic_write_json(config_path, {"token": "new", "port": 8765})
    assert config_path.read_bytes() == before, "替换失败时原文件必须一个字节都不变"
    assert not list(tmp_path.glob("*.tmp")), "失败后临时文件要被清掉"


def test_status_payload_fields_and_ready_port(tmp_path):
    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path, overrides={"readyPort": 4450})
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            response = await client.get("/api/status")
            payload = await response.json()
            assert list(payload.keys()) == [
                "running",
                "pcName",
                "host",
                "port",
                "token",
                "readyPort",
                "peers",
                "powerState",
                "agentVersion",
                "logPath",
                # 任务 90D：末尾追加三个首启/免提权字段（只增不改）
                "firstRun",
                "elevated",
                "canSubscribe1074",
            ]
            assert payload["running"] is False
            assert payload["peers"] == 0
            assert payload["powerState"] == "off"
            assert payload["pcName"] == "TEST-PC"
            assert payload["port"] == 8765
            assert payload["token"] == TOKEN
            assert payload["readyPort"] == 4450
            assert payload["agentVersion"] == "1.0"
            assert payload["host"] == local_ipv4()
            assert payload["logPath"].endswith("agent.log")

            response = await client.get("/api/config")
            raw = await response.json()
            assert raw["readyPort"] == 4450 and raw["token"] == TOKEN
        finally:
            await client.close()

    _run(scenario)


def test_qr_payload_matches_config_and_png_header(tmp_path):
    """任务书第 ④ 条。"""

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            response = await client.get("/api/qr")
            assert response.status == 200
            payload = await response.json()
            assert set(payload.keys()) == {"payload", "pngDataUrl"}

            parsed = urlparse(payload["payload"])
            assert parsed.scheme == "desklink"
            assert parsed.netloc == "connect"
            query = parse_qs(parsed.query)
            assert query["host"] == [local_ipv4()]
            assert query["port"] == ["8765"]
            assert query["token"] == [TOKEN]

            data_url = payload["pngDataUrl"]
            assert data_url.startswith("data:image/png;base64,")
            raw = base64.b64decode(data_url.split(",", 1)[1])
            assert raw[:8] == b"\x89PNG\r\n\x1a\n"
            assert raw[12:16] == b"IHDR"
            width = int.from_bytes(raw[16:20], "big")
            height = int.from_bytes(raw[20:24], "big")
            assert width == height and width >= 200
        finally:
            await client.close()

    _run(scenario)


def test_logs_tail_default_and_clamp(tmp_path):
    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        (tmp_path / "agent.log").write_text(
            "\n".join("line-%d" % index for index in range(1, 601)) + "\n", encoding="utf-8"
        )
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            response = await client.get("/api/logs?tail=3")
            payload = await response.json()
            assert payload["lines"] == ["line-598", "line-599", "line-600"]
            assert payload["tail"] == 3

            response = await client.get("/api/logs")
            payload = await response.json()
            assert payload["tail"] == 100
            assert len(payload["lines"]) == 100 and payload["lines"][-1] == "line-600"

            response = await client.get("/api/logs?tail=9999")
            payload = await response.json()
            assert payload["tail"] == 500 and len(payload["lines"]) == 500

            response = await client.get("/api/logs?tail=abc")
            assert response.status == 400
        finally:
            await client.close()

    _run(scenario)


def test_autostart_endpoints_use_module_without_touching_registry(tmp_path, monkeypatch):
    calls = []
    state = {"enabled": False}

    monkeypatch.setattr(autostart, "is_enabled", lambda: state["enabled"])
    monkeypatch.setattr(autostart, "stored_command", lambda: '"C:\\fake\\pythonw.exe" "main.py"' if state["enabled"] else None)
    monkeypatch.setattr(autostart, "describe", lambda: '"C:\\fake\\pythonw.exe" "main.py"')

    def fake_enable():
        calls.append("enable")
        state["enabled"] = True

    def fake_disable():
        calls.append("disable")
        state["enabled"] = False

    monkeypatch.setattr(autostart, "enable", fake_enable)
    monkeypatch.setattr(autostart, "disable", fake_disable)

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            response = await client.get("/api/autostart")
            payload = await response.json()
            assert response.status == 200
            assert payload["ok"] is True and payload["enabled"] is False
            assert payload["keyPath"] == autostart.RUN_KEY_DISPLAY

            response = await client.put("/api/autostart", json={"enabled": True})
            payload = await response.json()
            assert response.status == 200 and payload["enabled"] is True
            assert calls == ["enable"]

            response = await client.put("/api/autostart", json={"action": "disable"})
            payload = await response.json()
            assert response.status == 200 and payload["enabled"] is False
            assert calls == ["enable", "disable"]

            response = await client.put("/api/autostart", json={"enabled": "yes"})
            assert response.status == 400
            assert calls == ["enable", "disable"], "参数非法时不许动注册表"
        finally:
            await client.close()

    _run(scenario)


def test_delete_logs_clears_file(tmp_path):
    """按使用者拍板：新增 DELETE /api/logs，一键清空日志。"""

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        log_path = tmp_path / "agent.log"
        log_path.write_text("旧的一行\n旧的第二行\n", encoding="utf-8")
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            response = await client.delete("/api/logs")
            payload = await response.json()
            assert response.status == 200 and payload["ok"] is True
            assert log_path.read_bytes() == b"", "清空后文件必须是 0 字节"

            response = await client.get("/api/logs")
            assert (await response.json())["lines"] == []

            # 幂等：再清一次也不报错
            response = await client.delete("/api/logs")
            assert response.status == 200

            # 文件本来就不存在：按成功处理，提示「无需清空」
            log_path.unlink()
            response = await client.delete("/api/logs")
            payload = await response.json()
            assert response.status == 200 and "无需清空" in payload["message"]
        finally:
            await client.close()

    _run(scenario)


def test_qr_rate_limit_one_request_per_second(tmp_path, monkeypatch):
    """按使用者拍板：/api/qr 加 1 秒最小间隔，重复请求 429。"""

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            first = await client.get("/api/qr")
            assert first.status == 200

            second = await client.get("/api/qr")
            assert second.status == 429
            payload = await second.json()
            assert payload["ok"] is False and "太频繁" in payload["message"]
            assert second.headers.get("Retry-After")

            # 间隔调成 0 后必须放行（证明限流不是写死地拒绝）
            monkeypatch.setattr(ui_routes, "QR_MIN_INTERVAL_SECONDS", 0.0)
            third = await client.get("/api/qr")
            assert third.status == 200
        finally:
            await client.close()

    _run(scenario)


def test_service_start_stop_start_three_rounds_keeps_both_sites(tmp_path):
    """任务书第 ③ 条：三轮启停后服务站点仍可用、控制台站点全程可用。"""

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        console_runner = web.AppRunner(app, access_log=None)
        await console_runner.setup()
        console_site = web.TCPSite(console_runner, host=ui_routes.CONSOLE_HOST, port=ui_routes.CONSOLE_PORT)
        console_base = "http://%s:%d" % (ui_routes.CONSOLE_HOST, ui_routes.CONSOLE_PORT)
        await console_site.start()
        try:
            async with aiohttp.ClientSession(trust_env=False) as session:
                for round_index in range(3):
                    async with session.post(console_base + "/api/service", json={"action": "start"}) as response:
                        payload = await response.json()
                    assert response.status == 200, payload
                    assert payload["ok"] is True and payload["status"]["running"] is True

                    # 服务站点可用；鉴权语义没变：带 token 200、不带 401
                    headers = {"Authorization": "Bearer " + TOKEN}
                    async with session.get("http://127.0.0.1:8765/status", headers=headers) as response:
                        assert response.status == 200
                        assert await response.json() == {"state": "on", "agentVersion": "1.0"}
                    async with session.get("http://127.0.0.1:8765/status") as response:
                        assert response.status == 401, "不许改动 /status 的 Bearer 鉴权"

                    async with session.post(console_base + "/api/service", json={"action": "stop"}) as response:
                        payload = await response.json()
                    assert response.status == 200
                    assert payload["ok"] is True and payload["status"]["running"] is False

                    # 8765 必须真的释放（第二轮不会撞 WinError 10048）
                    with pytest.raises(aiohttp.ClientConnectorError):
                        await session.get("http://127.0.0.1:8765/status")

                    # 8766 全程可用
                    async with session.get(console_base + "/ui") as response:
                        assert response.status == 200, "停服务后控制台页面必须还能打开"

                # 第三轮之后再启动一次，确认端口没有泄漏
                async with session.post(console_base + "/api/service", json={"action": "start"}) as response:
                    payload = await response.json()
                assert payload["status"]["running"] is True
                headers = {"Authorization": "Bearer " + TOKEN}
                async with session.get("http://127.0.0.1:8765/status", headers=headers) as response:
                    assert response.status == 200
        finally:
            await runtime.stop()
            await console_runner.cleanup()

    _run(scenario)



# ---------- 任务 90D：首启 / 提权接口 ----------


def test_status_first_run_and_elevation_fields(tmp_path):
    """三个新字段可用；firstRun 严格跟着 config.json 是否存在走。"""

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            payload = await (await client.get("/api/status")).json()
            assert payload["firstRun"] is False, "config.json 存在时不是首启"
            assert isinstance(payload["elevated"], bool)
            assert isinstance(payload["canSubscribe1074"], bool)

            # 把配置移走 = 90E 要验证的「第一次运行」场景
            config_path.unlink()
            payload = await (await client.get("/api/status")).json()
            assert payload["firstRun"] is True
            assert payload["running"] is False
            assert payload["readyPort"] == 445, "配置缺失时仍要有可用的默认就绪端口"
        finally:
            await client.close()

    _run(scenario)


def test_elevate_user_cancel_returns_chinese_and_keeps_service_alive(tmp_path, monkeypatch):
    """用户点 UAC「否」（ShellExecuteW 返回 5）：409 + 中文原因，绝不安排退出。"""

    scheduled = []

    monkeypatch.setattr(ui_routes.elevate, "is_elevated", lambda: False)
    monkeypatch.setattr(
        ui_routes.elevate,
        "relaunch_elevated",
        lambda: ui_routes.elevate.ElevateResult(
            ok=False,
            message="你取消了管理员授权（UAC 窗口点了「否」），程序继续以普通权限运行",
            code="cancelled",
            return_code=5,
        ),
    )
    monkeypatch.setattr(ui_routes.elevate, "schedule_self_exit", lambda: scheduled.append("exit") or True)

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            response = await client.post("/api/elevate", json={})
            assert response.status == 409
            payload = await response.json()
            assert payload["ok"] is False
            assert payload["code"] == "cancelled"
            assert "取消" in payload["message"]
            assert payload["returnCode"] == 5
            assert scheduled == [], "用户取消时不许安排进程退出"

            # 服务没崩：状态页与首页都还能访问
            assert (await client.get("/api/status")).status == 200
            assert (await client.get("/ui")).status == 200
        finally:
            await client.close()

    _run(scenario)


def test_elevate_success_schedules_self_exit(tmp_path, monkeypatch):
    scheduled = []
    monkeypatch.setattr(ui_routes.elevate, "is_elevated", lambda: False)
    monkeypatch.setattr(
        ui_routes.elevate,
        "relaunch_elevated",
        lambda: ui_routes.elevate.ElevateResult(
            ok=True,
            message="已请求以管理员身份重启，当前进程即将退出",
            code="ok",
            return_code=42,
        ),
    )
    monkeypatch.setattr(ui_routes.elevate, "schedule_self_exit", lambda: scheduled.append("exit") or True)

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            response = await client.post("/api/elevate", json={})
            assert response.status == 200
            payload = await response.json()
            assert payload["ok"] is True and payload["code"] == "ok"
            assert scheduled == ["exit"], "提权成功后必须安排旧进程退出，否则新实例会撞单实例"
        finally:
            await client.close()

    _run(scenario)


def test_elevate_when_already_admin_does_not_launch_again(tmp_path, monkeypatch):
    monkeypatch.setattr(ui_routes.elevate, "is_elevated", lambda: True)

    def boom():
        raise AssertionError("已经是管理员时不许再启动新实例")

    monkeypatch.setattr(ui_routes.elevate, "relaunch_elevated", boom)
    monkeypatch.setattr(ui_routes.elevate, "schedule_self_exit", boom)

    async def scenario():
        app, runtime, config_path, config = _make_app(tmp_path)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            response = await client.post("/api/elevate", json={})
            assert response.status == 409
            payload = await response.json()
            assert payload["ok"] is False and payload["code"] == "already_elevated"
            assert payload["elevated"] is True
            assert (await client.get("/api/status")).status == 200
        finally:
            await client.close()

    _run(scenario)
