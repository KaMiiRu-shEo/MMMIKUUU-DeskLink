"""开机自启读写单测（任务 30）。

**绝不碰真实注册表**：每个用例都用 monkeypatch 把 autostart.winreg 换成
FakeWinreg，所有读写只发生在内存字典里；测试结束后 monkeypatch 自动还原。

覆盖任务书点名的三条：
1) enable 写入的值名与命令行正确（含 --silent、含 pythonw 或 exe 路径）；
2) disable 后值不存在；
3) is_enabled 在值存在但命令行为空时返回 False（防御坏数据）。

另外补了「打包 exe 分支」与「非 Windows 拿不到 winreg」两条边界。
"""

from __future__ import annotations

from pathlib import Path

import pytest

import autostart


class FakeKey:
    """假的注册表键对象：只需要支持 with 语法。"""

    def __init__(self, registry: "FakeWinreg") -> None:
        self._registry = registry

    def __enter__(self) -> "FakeKey":
        return self

    def __exit__(self, exc_type, exc, traceback) -> bool:
        return False


class FakeWinreg:
    """假 winreg：只实现 autostart.py 实际用到的几个名字。

    值存在 self.values 字典里，键是值名、值是命令行；不接触任何真实句柄。
    """

    HKEY_CURRENT_USER = object()  # 哨兵，不用真实 HKEY
    KEY_SET_VALUE = 0x0002
    REG_SZ = 1

    def __init__(self, initial: dict[str, str] | None = None) -> None:
        self.values: dict[str, str] = dict(initial or {})
        # 记录每次 OpenKey 实际访问的键路径，锁定「只写当前用户的 Run 键」
        self.opened_paths: list[str] = []

    def OpenKey(self, root, path, reserved: int = 0, access: int = 0) -> FakeKey:
        assert root is self.HKEY_CURRENT_USER, "开机自启只能写 HKEY_CURRENT_USER"
        assert path == autostart.RUN_KEY_PATH, path
        self.opened_paths.append(path)
        return FakeKey(self)

    def QueryValueEx(self, key: FakeKey, name: str):
        if name not in self.values:
            # 与真实 winreg 一致：值不存在抛 FileNotFoundError
            raise FileNotFoundError(name)
        return self.values[name], self.REG_SZ

    def SetValueEx(self, key: FakeKey, name: str, reserved: int, kind: int, value: str) -> None:
        assert kind == self.REG_SZ, "自启命令行必须是 REG_SZ"
        self.values[name] = value

    def DeleteValue(self, key: FakeKey, name: str) -> None:
        if name not in self.values:
            raise FileNotFoundError(name)
        del self.values[name]


def _use_fake_registry(monkeypatch, initial: dict[str, str] | None = None) -> FakeWinreg:
    """把 autostart 的 winreg 换成内存假对象，并返回它方便断言。"""
    fake = FakeWinreg(initial)
    monkeypatch.setattr(autostart, "winreg", fake)
    return fake


def test_enable_writes_pythonw_with_silent(monkeypatch):
    """源码运行：命令行必须是 pythonw.exe + main.py 绝对路径 + --silent。"""
    fake = _use_fake_registry(monkeypatch)

    # 假解释器路径：sys.executable 指向 python.exe，describe() 会去找同目录的 pythonw.exe。
    # 这里只把 Path.is_file 对 pythonw.exe 返回 True，不创建任何真实文件。
    python = Path(r"C:\FakePython312\python.exe")
    pythonw = Path(r"C:\FakePython312\pythonw.exe")
    monkeypatch.setattr(autostart.sys, "executable", str(python))
    monkeypatch.setattr(Path, "is_file", lambda self: self == pythonw)

    assert autostart.is_enabled() is False
    autostart.enable()

    assert list(fake.values) == [autostart.VALUE_NAME]
    assert autostart.VALUE_NAME == "DeskLinkAgent"
    command = fake.values[autostart.VALUE_NAME]

    assert command.startswith('"{}"'.format(pythonw))
    assert '"{}"'.format(autostart.main_script()) in command
    assert command.endswith(autostart.SILENT_FLAG)
    assert "pythonw.exe" in command.lower()
    assert "python.exe" not in command.lower(), "不许用会弹黑窗的 python.exe"

    # 写进去之后读回：状态与命令行一致
    assert autostart.is_enabled() is True
    assert autostart.stored_command() == command


def test_enable_without_pythonw_falls_back_to_python(monkeypatch):
    """找不到 pythonw.exe 时退回 sys.executable，但仍必须带 --silent。"""
    fake = _use_fake_registry(monkeypatch)
    python = Path(r"C:\FakePython312\python.exe")
    monkeypatch.setattr(autostart.sys, "executable", str(python))
    monkeypatch.setattr(Path, "is_file", lambda self: False)

    autostart.enable()

    command = fake.values[autostart.VALUE_NAME]
    assert command.startswith('"{}"'.format(python))
    assert command.endswith("--silent")


def test_describe_uses_exe_path_when_packaged(monkeypatch):
    """打包成 exe 后：sys.executable 就是 exe 自己，命令行里不再拼 main.py。"""
    fake = _use_fake_registry(monkeypatch)
    exe = Path(r"C:\Program Files\DeskLink\DeskLink.exe")
    monkeypatch.setattr(autostart.sys, "executable", str(exe))

    command = autostart.describe()

    assert command == '"{}" --silent'.format(exe)
    assert "main.py" not in command
    assert fake.values == {}, "describe() 只生成字符串，不许写注册表"


def test_disable_removes_value_and_is_idempotent(monkeypatch):
    """disable 后值不存在；本来就没有时再删一次也算成功。"""
    fake = _use_fake_registry(
        monkeypatch,
        {autostart.VALUE_NAME: '"C:\\fake\\pythonw.exe" "main.py" --silent'},
    )
    assert autostart.is_enabled() is True

    autostart.disable()

    assert autostart.VALUE_NAME not in fake.values
    assert autostart.stored_command() is None
    assert autostart.is_enabled() is False

    # 幂等：第二次 disable 不抛异常
    autostart.disable()
    assert autostart.VALUE_NAME not in fake.values


def test_is_enabled_false_when_command_is_empty(monkeypatch):
    """注册表里有值但命令行为空（坏数据）：按未开启处理，不能当成已勾选。"""
    fake = _use_fake_registry(monkeypatch, {autostart.VALUE_NAME: "   \n\t"})

    assert autostart.VALUE_NAME in fake.values
    assert autostart.stored_command() is None
    assert autostart.is_enabled() is False


def test_autostart_error_when_winreg_missing(monkeypatch):
    """非 Windows / winreg 导入失败：给中文原因，不抛 ImportError。"""
    monkeypatch.setattr(autostart, "winreg", None)

    with pytest.raises(autostart.AutostartError) as excinfo:
        autostart.is_enabled()
    assert "Windows" in str(excinfo.value)

    with pytest.raises(autostart.AutostartError):
        autostart.enable()
    with pytest.raises(autostart.AutostartError):
        autostart.disable()
