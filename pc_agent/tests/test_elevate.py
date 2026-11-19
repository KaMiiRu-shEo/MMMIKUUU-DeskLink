"""elevate.py 的提权用例（任务 90D）。

真正的 UAC 弹窗无法在自动化里点，所以这里把 ShellExecuteW 换成假函数，
重点验证三件事：用户取消（返回 5）时给中文原因且不抛异常；成功时返回 ok；
源码/打包两种启动方式拼出的命令正确（带 --silent、源码模式指向 main.py）。
"""

import asyncio
import sys

import elevate


def test_is_elevated_returns_bool():
    assert isinstance(elevate.is_elevated(), bool)


def test_non_windows_is_unsupported(monkeypatch):
    monkeypatch.setattr(elevate, "IS_WINDOWS", False)
    result = elevate.relaunch_elevated()
    assert result.ok is False
    assert result.code == "unsupported"
    assert "Windows" in result.message


def test_user_cancel_returns_chinese_without_raising(monkeypatch):
    monkeypatch.setattr(elevate, "IS_WINDOWS", True)
    monkeypatch.setattr(
        elevate,
        "_current_launch",
        lambda: (r"C:\Fake\DeskLinkAgent.exe", ["--silent"], r"C:\Fake"),
    )
    monkeypatch.setattr(elevate, "_shell_execute", lambda *args: 5)

    result = elevate.relaunch_elevated()
    assert result.ok is False
    assert result.code == "cancelled"
    assert result.return_code == 5
    assert "取消" in result.message
    assert "继续以普通权限运行" in result.message


def test_generic_shell_error_is_translated(monkeypatch):
    monkeypatch.setattr(elevate, "IS_WINDOWS", True)
    monkeypatch.setattr(
        elevate,
        "_current_launch",
        lambda: (r"C:\Fake\DeskLinkAgent.exe", ["--silent"], r"C:\Fake"),
    )
    monkeypatch.setattr(elevate, "_shell_execute", lambda *args: 31)

    result = elevate.relaunch_elevated()
    assert result.ok is False
    assert result.code == "failed"
    assert result.return_code == 31
    assert "文件关联" in result.message


def test_success_returns_ok(monkeypatch):
    monkeypatch.setattr(elevate, "IS_WINDOWS", True)
    monkeypatch.setattr(
        elevate,
        "_current_launch",
        lambda: (r"C:\Fake\DeskLinkAgent.exe", ["--silent"], r"C:\Fake"),
    )
    monkeypatch.setattr(elevate, "_shell_execute", lambda *args: 42)

    result = elevate.relaunch_elevated()
    assert result.ok is True
    assert result.code == "ok"
    assert result.return_code == 42
    assert "管理员" in result.message


def test_current_launch_source_mode_uses_main_py(monkeypatch):
    monkeypatch.setattr(sys, "frozen", False, raising=False)
    monkeypatch.setattr(sys, "argv", ["main.py", "--no-tray"])

    executable, args, work_dir = elevate._current_launch()
    assert args[0].endswith("main.py")
    assert args[1] == "--no-tray"
    assert args[-1] == "--silent", "重启时补 --silent，避免额外弹一个浏览器标签"
    assert work_dir.endswith("pc_agent")
    assert executable.lower().endswith("python.exe") or executable.lower().endswith("pythonw.exe")


def test_current_launch_frozen_mode_uses_exe(monkeypatch):
    monkeypatch.setattr(sys, "frozen", True, raising=False)
    monkeypatch.setattr(sys, "executable", r"C:\Fake\DeskLinkAgent\DeskLinkAgent.exe")
    monkeypatch.setattr(sys, "argv", ["DeskLinkAgent.exe", "--silent"])

    executable, args, work_dir = elevate._current_launch()
    assert executable.endswith("DeskLinkAgent.exe")
    assert args == ["--silent"], "已有 --silent 时不许重复追加"
    assert work_dir.endswith("DeskLinkAgent")


def test_schedule_without_event_loop_returns_false():
    assert elevate.schedule_self_exit(60) is False


def test_schedule_in_running_loop_returns_true(monkeypatch):
    monkeypatch.setattr(elevate, "_exit_now", lambda: None)

    async def scenario():
        assert elevate.schedule_self_exit(999) is True

    asyncio.run(scenario())
