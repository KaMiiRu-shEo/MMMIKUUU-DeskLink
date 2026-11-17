"""开机自启（任务 27 建立读写契约，任务 30 接托盘菜单并补上 --silent）。

只写当前用户的注册表（HKEY_CURRENT_USER），**不需要管理员权限**，也不碰系统级键：
路径 HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run，值名 DeskLinkAgent。

写进去的命令行必须指向「当前实际运行方式」：
- 源码运行：用同一目录下的 pythonw.exe 启动 main.py 的绝对路径（python.exe 会弹黑窗）；
- 打包成 exe 后：直接写 exe 的绝对路径。
两种情况都带 --silent：开机时不自动打开浏览器，只起进程与托盘。
"""

from __future__ import annotations

import sys
from pathlib import Path

try:  # 非 Windows 下 import winreg 会失败；测试也可以把它替换成假对象
    import winreg
except ImportError:  # pragma: no cover - 本项目只在 Windows 上跑
    winreg = None  # type: ignore[assignment]

# 注册表位置（写进文档与接口展示时用同一份字符串，避免两处不一致）
RUN_KEY_PATH = r"Software\Microsoft\Windows\CurrentVersion\Run"
RUN_KEY_DISPLAY = "HKCU\\" + RUN_KEY_PATH
VALUE_NAME = "DeskLinkAgent"

# 开机自启固定带这个参数：main.py 收到后不自动打开浏览器（详见 README 关闭行为）
SILENT_FLAG = "--silent"


class AutostartError(Exception):
    """开机自启读写失败。消息直接面向用户，不做二次包装。"""


def _require_winreg():
    """拿 winreg；非 Windows 或导入失败时给一句中文原因。"""
    if winreg is None:
        raise AutostartError("开机自启只在 Windows 上可用（当前拿不到 winreg 模块）")
    return winreg


def main_script() -> Path:
    """入口脚本的绝对路径（开机自启要写绝对路径，否则工作目录不对会启动失败）。"""
    return Path(__file__).resolve().parent / "main.py"


def describe() -> str:
    """返回「现在这台机器应该写进注册表」的完整命令行（固定带 --silent）。"""
    executable = Path(sys.executable)
    if executable.name.lower().startswith("python"):
        # 源码运行：换成同目录的 pythonw.exe，避免开机弹黑窗
        windowless = executable.with_name("pythonw.exe")
        if windowless.is_file():
            executable = windowless
        return '"{}" "{}" {}'.format(executable, main_script(), SILENT_FLAG)
    # 打包后 sys.executable 就是 exe 自己
    return '"{}" {}'.format(executable, SILENT_FLAG)


def stored_command() -> str | None:
    """读回注册表里实际保存的命令行；不存在返回 None。"""
    winreg_module = _require_winreg()
    try:
        with winreg_module.OpenKey(winreg_module.HKEY_CURRENT_USER, RUN_KEY_PATH) as key:
            value, _kind = winreg_module.QueryValueEx(key, VALUE_NAME)
    except FileNotFoundError:
        return None
    except OSError as exc:
        raise AutostartError("读取开机自启失败：{}".format(exc)) from exc
    text = str(value or "").strip()
    return text or None


def is_enabled() -> bool:
    """是否已勾选开机自启。注册表里值存在但为空串（坏数据）按未开启处理。"""
    return stored_command() is not None


def enable() -> None:
    """写入开机自启。重复写入只是覆盖同一个值，幂等。"""
    winreg_module = _require_winreg()
    command = describe()
    try:
        with winreg_module.OpenKey(
            winreg_module.HKEY_CURRENT_USER, RUN_KEY_PATH, 0, winreg_module.KEY_SET_VALUE
        ) as key:
            winreg_module.SetValueEx(key, VALUE_NAME, 0, winreg_module.REG_SZ, command)
    except OSError as exc:
        raise AutostartError("写入开机自启失败：{}".format(exc)) from exc


def disable() -> None:
    """删除开机自启。本来就没有也算成功（幂等）。"""
    winreg_module = _require_winreg()
    try:
        with winreg_module.OpenKey(
            winreg_module.HKEY_CURRENT_USER, RUN_KEY_PATH, 0, winreg_module.KEY_SET_VALUE
        ) as key:
            winreg_module.DeleteValue(key, VALUE_NAME)
    except FileNotFoundError:
        return
    except OSError as exc:
        raise AutostartError("关闭开机自启失败：{}".format(exc)) from exc
