"""启动时自动删除「网络标记」（Zone.Identifier），让 SmartScreen 只拦第一次（任务 90E）。

为什么需要它
------------
从网上下载的 exe / zip 会被 Windows 打上「网络标记」：文件多出一个备用数据流
``文件路径:Zone.Identifier``，内容里写着它来自互联网。带这个标记的 exe 第一次运行时，
Windows 会弹蓝框「Windows 已保护你的电脑」；开机自启如果走的是这个 exe，同样会被拦，
表现就是「静默启动失败」。

标记是**文件属性**，不在 exe 代码里，所以程序自己就能删：在程序第一次成功跑起来之后，
删掉自己与同目录文件的 ``Zone.Identifier``，等同于「右键 → 属性 → 勾选解除锁定」。
删掉后对这个文件永久生效，对所有用户都一样；之后双击与开机自启都不会再被拦。

实现约定
--------
1. **优先用 ctypes 调 Win32 的 ``DeleteFileW("完整路径:Zone.Identifier")``**，
   不依赖 PowerShell，也不起子进程（``subprocess`` 只在测试/人工复核时用）。
2. **幂等**：文件本来就没有标记时，``DeleteFileW`` 返回失败、错误码是
   ``ERROR_FILE_NOT_FOUND``；这里当成「跳过」，不进日志、不报错。
3. **绝不阻断启动**：任何异常（权限不足、文件被占用、ctypes 不可用、路径非法）
   都被兜住，最多写一条 ``WARNING``；调用方拿到的永远是 ``UnblockResult``。
4. 源码运行（没有打包）时不碰 ``python.exe``：那不是「我们自己的 exe」，
   去删解释器的网络标记既不合适也没有意义，直接返回 0。
"""

from __future__ import annotations

import ctypes
import logging
import os
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Iterator

log = logging.getLogger("desklink.unblock")

# Windows 的备用数据流写法：文件名 + 冒号 + 流名
ZONE_IDENTIFIER_SUFFIX = ":Zone.Identifier"

# Win32 错误码（只挑这里会遇到的几个）
_ERROR_FILE_NOT_FOUND = 2
_ERROR_PATH_NOT_FOUND = 3
_ERROR_ACCESS_DENIED = 5
_ERROR_SHARING_VIOLATION = 32
_ERROR_INVALID_NAME = 123

# 这些错误说明「本来就没有标记」或「文件已经不在了」，属于正常跳过，不算失败
_SKIPPED_ERRORS = frozenset(
    {
        _ERROR_FILE_NOT_FOUND,
        _ERROR_PATH_NOT_FOUND,
        _ERROR_INVALID_NAME,
    }
)

# 打包成 onedir 后，依赖文件在 exe 同目录的 _internal 里；这些文件也可能被单独标记
INTERNAL_DIR_NAME = "_internal"

# kernel32 句柄只初始化一次；初始化失败（理论上只发生在非 Windows）时保持 None
_kernel32: ctypes.WinDLL | None = None
_kernel32_error: str = ""


@dataclass(frozen=True)
class UnblockResult:
    """一次自解锁的结果：删掉几个、跳过几个、失败几个。"""

    removed: int = 0
    skipped: int = 0
    failed: int = 0

    @property
    def handled(self) -> int:
        """检查过的文件总数（含跳过与失败），便于日志与测试排查。"""
        return self.removed + self.skipped + self.failed

    def summary(self) -> str:
        """启动日志用的固定措辞（任务要求原样写这两段数字）。"""
        return "解除锁定：{} 个文件 / 跳过 {} 个".format(self.removed, self.skipped)


def _load_kernel32() -> ctypes.WinDLL | None:
    """加载 kernel32 并声明 DeleteFileW 的签名；失败只记一次，不抛。"""
    global _kernel32, _kernel32_error
    if _kernel32 is not None or _kernel32_error:
        return _kernel32
    if sys.platform != "win32":
        _kernel32_error = "当前系统不是 Windows，没有 Zone.Identifier"
        log.debug("自解锁跳过：%s", _kernel32_error)
        return None
    try:
        # use_last_error=True：之后用 ctypes.get_last_error() 读到的才是这次调用的错误码
        dll = ctypes.WinDLL("kernel32", use_last_error=True)
        delete_file = dll.DeleteFileW
        delete_file.argtypes = [ctypes.c_wchar_p]
        delete_file.restype = ctypes.c_int
        _kernel32 = dll
        return dll
    except Exception as exc:  # noqa: BLE001 - 任何加载失败都不许影响启动
        _kernel32_error = str(exc)
        log.warning("加载 kernel32 失败，本次不自动解除锁定：%s", exc)
        return None


def _delete_zone_identifier(target: Path) -> tuple[str, int]:
    """删除一个文件的 Zone.Identifier 流。

    返回 ``("removed" | "skipped" | "failed", win32错误码)``；
    函数内部不抛异常，调用方只需要按结果计数。
    """
    dll = _load_kernel32()
    if dll is None:
        return "skipped", 0
    try:
        stream_path = str(target) + ZONE_IDENTIFIER_SUFFIX
        if dll.DeleteFileW(stream_path):
            return "removed", 0
        code = ctypes.get_last_error()
        if code in _SKIPPED_ERRORS:
            return "skipped", code
        return "failed", code
    except Exception as exc:  # noqa: BLE001 - 单个文件出问题不能中断整轮
        log.warning("解除锁定失败：%s（%s）", target, exc)
        return "failed", -1


def _error_text(code: int) -> str:
    """把 Win32 错误码翻译成中文说明；翻译不出来就退回系统原文。"""
    if code == _ERROR_ACCESS_DENIED:
        return "权限不足（文件可能是系统文件，或当前用户不能修改）"
    if code == _ERROR_SHARING_VIOLATION:
        return "文件正被其他程序占用"
    if code == -1:
        return "未预期的异常"
    try:
        return ctypes.FormatError(code) or "未知错误 {}".format(code)
    except Exception:  # noqa: BLE001
        return "未知错误 {}".format(code)


def _iter_directory_files(root: Path, *, recursive: bool) -> Iterator[Path]:
    """列出目录下的普通文件；目录不存在、没权限时安静地返回空。"""
    stack = [root]
    while stack:
        current = stack.pop()
        try:
            with os.scandir(current) as entries:
                for entry in entries:
                    try:
                        if entry.is_dir(follow_symlinks=False):
                            if recursive:
                                stack.append(Path(entry.path))
                            continue
                        if entry.is_file(follow_symlinks=False):
                            yield Path(entry.path)
                    except OSError:
                        # 单个条目读不到（权限/符号链接）就跳过它
                        continue
        except OSError as exc:
            log.debug("自解锁：跳过读不了的目录 %s（%s）", current, exc)


def _default_exe_path() -> Path | None:
    """当前 exe 的路径；源码运行时返回 None（不去动 python.exe）。"""
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve()
    return None


def _targets_for(exe_path: Path, *, include_internal: bool, scan_directory: bool) -> list[Path]:
    """收集要检查的文件：exe 本身 + 同目录文件 +（可选）_internal 递归。去重并保持稳定顺序。"""
    candidates: list[Path] = []
    if exe_path.is_file():
        candidates.append(exe_path)
        scan_root = exe_path.parent
    else:
        # 传入目录时（排查用）就把这个目录当成扫描根
        scan_root = exe_path
    if scan_directory:
        candidates.extend(_iter_directory_files(scan_root, recursive=False))
        internal = scan_root / INTERNAL_DIR_NAME
        if include_internal and internal.is_dir():
            candidates.extend(_iter_directory_files(internal, recursive=True))

    # 同一个文件可能既在「exe 本身」又在目录列表里；按规范化路径去重
    seen: set[str] = set()
    unique: list[Path] = []
    for item in candidates:
        try:
            key = os.path.normcase(str(item.resolve()))
        except OSError:
            key = os.path.normcase(str(item))
        if key in seen:
            continue
        seen.add(key)
        unique.append(item)
    return unique


def unblock_self(
    target: str | Path | None = None,
    *,
    include_internal: bool = True,
    scan_directory: bool = True,
) -> UnblockResult:
    """删除自身（及同目录文件）的网络标记，返回处理结果；任何情况下都不抛异常。

    :param target: 要处理的 exe（或目录）；默认 = 打包后的 ``sys.executable``。
        源码运行时默认返回全 0，避免去删 ``python.exe`` 的标记。
    :param include_internal: 是否连 ``_internal`` 子目录一起处理（onedir 打包的依赖）。
        建议保持 True：个别 DLL 被单独标记时，Windows 仍可能弹一次检查。
    :param scan_directory: 是否扫描 exe 同目录的文件；单测传 False 只检查指定文件。
    """
    removed = skipped = failed = 0
    try:
        if target is None:
            exe_path = _default_exe_path()
            if exe_path is None:
                log.debug("自解锁跳过：源码运行，没有需要解除锁定的 exe")
                return UnblockResult()
        else:
            exe_path = Path(target).expanduser()

        if not exe_path.exists():
            # 文件不存在：没有可解锁的对象，按「跳过 1 个」返回（单测锁定的行为）
            log.debug("自解锁跳过：目标不存在 %s", exe_path)
            return UnblockResult(skipped=1)

        files = _targets_for(exe_path, include_internal=include_internal, scan_directory=scan_directory)
        for item in files:
            outcome, code = _delete_zone_identifier(item)
            if outcome == "removed":
                removed += 1
                log.debug("已解除锁定：%s", item)
            elif outcome == "skipped":
                skipped += 1
            else:
                failed += 1
                # 权限不足 / 被占用：只写 WARNING，不抛、不阻断启动
                log.warning(
                    "解除锁定失败：%s（Windows 错误 %s：%s）",
                    item,
                    code,
                    _error_text(code),
                )
    except Exception as exc:  # noqa: BLE001 - 最后一道兜底：启动不能因解锁失败而失败
        log.warning("解除锁定流程异常（不影响启动）：%s", exc)
        return UnblockResult(removed=removed, skipped=skipped, failed=failed)

    return UnblockResult(removed=removed, skipped=skipped, failed=failed)
