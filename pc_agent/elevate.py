"""以管理员身份重启自己（任务 90D）。

背景
----
Windows 上非管理员读 System 事件日志可能被拒，于是拿不到 1074（关机事件）。
控制台会显示「以管理员重启」按钮，调 POST /api/elevate；本模块只做一件事：

    ShellExecuteW(None, "runas", <当前程序>, <同样的参数>, <工作目录>, SW_SHOWNORMAL)

用户点「是」→ 系统弹 UAC 并启动一个管理员权限的新实例；
用户点「否」→ ShellExecuteW 返回 5（ERROR_ACCESS_DENIED），本模块把它翻成中文原因，
**不抛异常、不影响当前服务**。

为什么要「重启」而不是原地提权
------------------------------
Windows 不允许一个已经在运行的进程把自己的令牌换成管理员；唯一正规做法是
用 runas 启动一个新进程，旧进程退出。旧进程退出由 schedule_self_exit() 负责：
它不调用 os._exit 之外的收尾逻辑（主程序里的托盘/站点清理跑不到），
因为本模块不能改 main.py（90E 的写入范围）。进程退出时 Windows 会自动释放
互斥体、监听端口与托盘图标，所以对用户来说等同于「重启了一下」。

新进程为什么加 --silent
----------------------
用户是在控制台页面点按钮的，浏览器已经开着；新实例再加 --silent 就不会又弹一个
标签页。原有参数（例如 --config、--no-tray）原样保留。

目录约定
--------
- 打包后（sys.frozen）：启动 sys.executable（onedir 里的 DeskLinkAgent.exe）；
- 源码运行：启动 pythonw.exe + main.py（避免管理员窗口多出一个黑框）。
"""

from __future__ import annotations

import asyncio
import ctypes
import logging
import os
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

log = logging.getLogger("desklink.elevate")

IS_WINDOWS = sys.platform == "win32"
SW_SHOWNORMAL = 1
# 旧进程退出前留一点时间，让 /api/elevate 的 HTTP 响应先写回浏览器。
# 新进程要初始化 Python、导入 aiohttp/pystray 之后才会检查单实例互斥体，
# 这个时间远大于 0.25 秒；所以这里只等一个响应往返的时间就够了。
EXIT_DELAY_SECONDS = 0.25

# ShellExecuteW 的返回值 <= 32 都表示失败；常见码翻成中文，其余给通用提示。
SHELL_ERROR_MESSAGES = {
    0: "系统资源不足，无法启动管理员进程",
    2: "找不到程序文件",
    3: "找不到程序所在目录",
    5: "你取消了管理员授权（UAC 窗口点了「否」），程序继续以普通权限运行",
    8: "内存不足，无法启动管理员进程",
    26: "文件共享冲突，无法启动管理员进程",
    27: "文件关联不完整，无法启动管理员进程",
    28: "DDE 操作超时",
    29: "DDE 操作失败",
    30: "DDE 操作忙",
    31: "没有可用的文件关联",
    32: "找不到所需的 DLL",
}


@dataclass(frozen=True)
class ElevateResult:
    """一次提权重启请求的结果。message 一律是中文，可直接显示给用户。"""

    ok: bool
    message: str
    # ok / cancelled / failed / unsupported
    code: str = ""
    # ShellExecuteW 的原始返回码（<= 32 为失败；0 表示没拿到返回值）
    return_code: int = 0
    executable: str = ""
    arguments: str = ""


def is_elevated() -> bool:
    """当前进程是否已有管理员权限。任何异常都按「否」处理，绝不影响状态接口。"""
    if not IS_WINDOWS:
        return False
    try:
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:  # noqa: BLE001 - 查询失败只说明不知道，不能拖垮 /api/status
        return False


def _main_script() -> Path:
    """源码运行时 main.py 的位置（与 elevate.py 同目录）。"""
    return Path(__file__).resolve().with_name("main.py")


def _current_launch() -> tuple[str, list[str], str]:
    """算出「重启自己」要执行的程序、参数与工作目录。失败时抛 RuntimeError（中文）。"""
    frozen = bool(getattr(sys, "frozen", False))
    python_exe = Path(sys.executable).resolve()
    args = list(sys.argv[1:])

    if frozen:
        executable = python_exe
        work_dir = python_exe.parent
    else:
        # 源码运行时优先用 pythonw.exe：管理员新进程不会附带一个黑窗口。
        # 找不到（极简环境）就退回当前解释器，功能不受影响。
        gui_python = python_exe.with_name("pythonw.exe")
        executable = gui_python if gui_python.is_file() else python_exe
        main_py = _main_script()
        if not main_py.is_file():
            raise RuntimeError("找不到主程序文件：{}".format(main_py))
        args = [str(main_py)] + args
        work_dir = main_py.parent

    # 新实例不自动打开浏览器：控制台页面已经开着，避免多弹一个标签页。
    if "--silent" not in args:
        args.append("--silent")

    return str(executable), args, str(work_dir)


def _shell_execute(executable: str, arguments: str, work_dir: str) -> int:
    """调用 ShellExecuteW(..., "runas", ...)；单独包一层，单测可以替换它。

    返回值为 HINSTANCE 指针：> 32 表示成功启动，<= 32 是错误码。
    显式设置 restype，避免 64 位下把句柄截断成 32 位。
    """
    shell32 = ctypes.windll.shell32
    shell32.ShellExecuteW.restype = ctypes.c_void_p
    shell32.ShellExecuteW.argtypes = [
        ctypes.c_void_p,  # hwnd
        ctypes.c_wchar_p,  # lpOperation
        ctypes.c_wchar_p,  # lpFile
        ctypes.c_wchar_p,  # lpParameters
        ctypes.c_wchar_p,  # lpDirectory
        ctypes.c_int,  # nShowCmd
    ]
    handle = shell32.ShellExecuteW(None, "runas", executable, arguments, work_dir, SW_SHOWNORMAL)
    return int(handle or 0)


def relaunch_elevated() -> ElevateResult:
    """请求系统以管理员身份启动一个新实例；**用户取消时返回中文原因，不抛异常**。"""
    if not IS_WINDOWS:
        return ElevateResult(
            ok=False,
            message="当前系统不是 Windows，无法以管理员身份重启",
            code="unsupported",
        )

    try:
        executable, args, work_dir = _current_launch()
    except Exception as exc:  # noqa: BLE001 - 准备阶段失败也要给中文原因
        log.warning("准备提权重启命令失败：%s", exc)
        return ElevateResult(ok=False, message="准备以管理员重启失败：{}".format(exc), code="failed")

    arguments = subprocess.list2cmdline(args)
    try:
        return_code = _shell_execute(executable, arguments, work_dir)
    except Exception as exc:  # noqa: BLE001 - ctypes 调用失败不许炸服务
        log.exception("调用 ShellExecuteW 失败")
        return ElevateResult(
            ok=False,
            message="调用系统提权接口失败：{}".format(exc),
            code="failed",
            executable=executable,
            arguments=arguments,
        )

    if return_code <= 32:
        message = SHELL_ERROR_MESSAGES.get(return_code)
        if message is None:
            message = "系统拒绝启动管理员进程（ShellExecuteW 返回码 {}）".format(return_code)
        # 5 = ERROR_ACCESS_DENIED：绝大多数情况是用户在 UAC 里点了「否」
        code = "cancelled" if return_code == 5 else "failed"
        log.warning("申请管理员权限未成功：%s（ShellExecuteW 返回码=%d）", message, return_code)
        return ElevateResult(
            ok=False,
            message=message,
            code=code,
            return_code=return_code,
            executable=executable,
            arguments=arguments,
        )

    log.info("已请求以管理员身份重启：%s %s", executable, arguments)
    return ElevateResult(
        ok=True,
        message="已请求以管理员身份重启，当前进程即将退出，新进程会在几秒内接管",
        code="ok",
        return_code=return_code,
        executable=executable,
        arguments=arguments,
    )


def _exit_now() -> None:
    """真正的退出动作：关日志、释放 GIL 之前直接结束进程。

    用 os._exit 而不是 sys.exit：这里没有主程序的收尾栈可走（main.py 不许改），
    而且必须在任何后台线程继续写日志之前把进程结束掉。Windows 会负责关闭
    互斥体、socket 与托盘图标。
    """
    log.info("以管理员身份重启：当前进程退出（新进程已由系统启动）")
    try:
        logging.shutdown()
    except Exception:  # noqa: BLE001 - 退出阶段不抛
        pass
    os._exit(0)


def schedule_self_exit(delay: float = EXIT_DELAY_SECONDS) -> bool:
    """在事件循环里安排「稍后退出」，让 HTTP 响应先发出去。

    返回 False 表示拿不到正在运行的事件循环（例如在非异步上下文调用）；
    调用方应把这件事告诉用户，而不是假装成功。
    """
    try:
        loop = asyncio.get_running_loop()
    except RuntimeError:
        log.error("无法安排退出：当前没有运行中的 asyncio 事件循环")
        return False
    try:
        loop.call_later(max(0.0, float(delay)), _exit_now)
    except Exception as exc:  # noqa: BLE001 - 安排失败也不许抛
        log.error("安排退出失败：%s", exc)
        return False
    return True
