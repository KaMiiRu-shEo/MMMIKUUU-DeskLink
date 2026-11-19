"""power.py 的降级用例（任务 90D）。

任务硬要求：1074 订阅失败**不许抛到上层**，必须有中文日志（含原始异常文本），
并且结果要能被 /api/status 的 canSubscribe1074 读到。这里用假 win32evtlog
把「pywin32 缺失 / 权限拒绝 / 未知异常」三种情况各跑一遍，不依赖真实事件日志。
"""

import asyncio
import logging
import sys
import types

import pytest

import power


def _fake_module(subscribe):
    """造一个最小可用的 win32evtlog 假模块。"""
    module = types.ModuleType("win32evtlog")
    module.EvtSubscribeToFutureEvents = 1
    module.EvtSubscribeActionDeliver = 1
    module.EvtSubscribe = subscribe
    module.EvtClose = lambda handle: None
    return module


@pytest.fixture(autouse=True)
def _isolate_status(monkeypatch):
    """每个用例都从「默认乐观状态」开始，避免模块级快照互相污染。"""
    monkeypatch.setattr(power, "_STATUS", power.SubscriptionStatus())


def _watcher():
    return power.ShutdownWatcher(asyncio.new_event_loop(), lambda: None)


def test_default_status_is_optimistic():
    status = power.subscription_status()
    assert status.can_subscribe is True
    assert status.attempted is False
    assert power.can_subscribe_1074() is True


def test_start_catches_unexpected_bug_and_degrades(monkeypatch):
    """连 _start_impl 里都不敢保证的异常，start() 也必须兜住。"""
    watcher = _watcher()

    def boom():
        raise RuntimeError("内部意外错误")

    monkeypatch.setattr(watcher, "_start_impl", boom)
    assert watcher.start() is False

    status = power.subscription_status()
    assert status.can_subscribe is False
    assert status.attempted is True
    assert "RuntimeError" in status.reason
    assert "内部意外错误" in status.detail


def test_missing_pywin32_is_degraded_with_chinese_log(monkeypatch, caplog):
    # sys.modules 里放 None 会让 import 抛 ImportError，模拟没装 pywin32
    monkeypatch.setitem(sys.modules, "win32evtlog", None)
    watcher = _watcher()

    with caplog.at_level(logging.WARNING, logger="power"):
        assert watcher.start() is False

    status = power.subscription_status()
    assert status.can_subscribe is False
    assert "pywin32" in status.reason
    assert "win32evtlog" in status.detail
    assert "已降级" in caplog.text
    assert "原始异常" in caplog.text


def test_permission_denied_records_winerror_5(monkeypatch, caplog):
    """非管理员读 System 日志被拒（错误码 5）——真机最常见的一种。"""

    class AccessDenied(Exception):
        winerror = 5

        def __init__(self):
            super().__init__(5, "EvtSubscribe", "拒绝访问。")

    def subscribe(*args, **kwargs):
        raise AccessDenied()

    monkeypatch.setitem(sys.modules, "win32evtlog", _fake_module(subscribe))
    watcher = _watcher()

    with caplog.at_level(logging.WARNING, logger="power"):
        assert watcher.start() is False

    status = power.subscription_status()
    assert status.can_subscribe is False
    assert "权限" in status.reason and "5" in status.reason
    assert "拒绝访问" in status.detail
    assert "powershell" not in status.detail  # 原始文本就是异常文本，不做二次包装
    assert "已降级" in caplog.text
    assert "拒绝访问" in caplog.text


def test_unknown_exception_is_degraded(monkeypatch, caplog):
    def subscribe(*args, **kwargs):
        raise RuntimeError("通道坏了")

    monkeypatch.setitem(sys.modules, "win32evtlog", _fake_module(subscribe))
    watcher = _watcher()

    with caplog.at_level(logging.WARNING, logger="power"):
        assert watcher.start() is False

    status = power.subscription_status()
    assert status.can_subscribe is False
    assert "RuntimeError" in status.reason
    assert "通道坏了" in status.detail
    assert "已降级" in caplog.text


def test_success_records_capability_and_form(monkeypatch):
    handle = object()

    def subscribe(*args, **kwargs):
        return handle

    monkeypatch.setitem(sys.modules, "win32evtlog", _fake_module(subscribe))
    watcher = _watcher()

    assert watcher.start() is True
    assert watcher.started is True
    assert watcher.call_form == "kwargs"

    status = power.subscription_status()
    assert status.can_subscribe is True
    assert status.attempted is True
    assert status.form == "kwargs"
    assert power.can_subscribe_1074() is True

    watcher.stop()
    # 停订阅不改变「能不能订阅」这个能力结论
    assert power.can_subscribe_1074() is True
