# -*- mode: python ; coding: utf-8 -*-
r"""DeskLink PC Agent 的 PyInstaller 打包脚本（任务 31）。

怎么用（**不要**手敲 PyInstaller，直接走一键脚本）：

    powershell -ExecutionPolicy Bypass -File scripts\build-exe.ps1

它做的事等价于：

    .venv\Scripts\python.exe scripts\make-icon.py
    .venv\Scripts\python.exe -m PyInstaller pc_agent\desklink.spec --noconfirm

这个 spec 只决定「怎么打包」，不碰任何业务逻辑：

1. onefile —— 打成单个 exe，用户拿到一个文件就能双击；
2. windowed（下面 EXE 的 console=False）—— 双击不弹黑窗口；
3. datas 把 pc_agent/web_ui 整个打进包里，控制台页面、tokens.css 才有得看；
4. icon + 版本信息 —— 资源管理器里显示自己的图标与「产品名 / 版本号」。

两个路径概念，别搞混（搞混就会出「页面 404」或「配置保存后重启就丢」）：

- **只读资源**（web_ui、图标）在包里：运行时的 `sys._MEIPASS`，退出即删，随便读；
- **可写数据**（config.json、logs）必须在 exe 同目录：运行时的 `sys.executable` 的父目录。
  这条由 pc_agent/config.py 与 pc_agent/main.py 负责，spec 不参与。

SPECPATH 由 PyInstaller 注入，是**这个 spec 文件所在目录**（也就是 pc_agent/）；
datas 里的相对路径也是按它解释的，所以从哪个目录调用这个 spec 都一样。
"""

import sys
from pathlib import Path

# ---- 目录与文件名（改 exe 名字只改这一行；build-exe.ps1 会自动认 dist 里唯一的 exe）----
EXE_NAME = "DeskLinkAgent"

PROJECT_DIR = Path(SPECPATH).resolve()  # ...\MMMIKUUU\pc_agent
REPO_ROOT = PROJECT_DIR.parent  # ...\MMMIKUUU
ASSETS_DIR = PROJECT_DIR / "assets"
ICON_PATH = ASSETS_DIR / "desklink.ico"
WORK_DIR = REPO_ROOT / "build"  # 中间产物（已 gitignore）
DIST_DIR = REPO_ROOT / "dist"  # 最终 exe（已 gitignore）

# ---- 版本号只认一个地方：config.py 的 AGENT_VERSION，不在 spec 里再抄一遍 ----
sys.path.insert(0, str(PROJECT_DIR))
from config import AGENT_VERSION  # noqa: E402  - 必须在 sys.path 之后导入

_VERSION_PARTS = [int(part) for part in AGENT_VERSION.split(".") if part.isdigit()]
_VERSION_PARTS += [0] * (4 - len(_VERSION_PARTS))
FILE_VERSION = tuple(_VERSION_PARTS[:4])  # 例如 (1, 0, 0, 0)
VERSION_TEXT = ".".join(str(part) for part in FILE_VERSION)


def _version_info_text() -> str:
    """生成 PyInstaller 的版本资源文件内容（也就是 exe 属性里的「详细信息」）。"""
    return """VSVersionInfo(
  ffi=FixedFileInfo(
    filevers={version_tuple},
    prodvers={version_tuple},
    mask=0x3f,
    flags=0x0,
    OS=0x40004,
    fileType=0x1,
    subtype=0x0,
    date=(0, 0)
  ),
  kids=[
    StringFileInfo(
      [
        StringTable(
          '080404b0',
          [StringStruct('CompanyName', 'MMMIKUUU contributors'),
           StringStruct('FileDescription', 'DeskLink PC Agent（电脑端守护进程）'),
           StringStruct('FileVersion', '{version_text}'),
           StringStruct('InternalName', '{exe_name}'),
           StringStruct('LegalCopyright', 'MMMIKUUU contributors'),
           StringStruct('OriginalFilename', '{exe_name}.exe'),
           StringStruct('ProductName', 'DeskLink PC Agent'),
           StringStruct('ProductVersion', '{version_text}'),
           StringStruct('Comments', '手机远程控制电脑：托盘常驻 + 本机控制台 + WOL 唤醒')])
      ]
    ),
    VarFileInfo([VarStruct('Translation', [2052, 1200])])
  ]
)
""".format(version_tuple=FILE_VERSION, version_text=VERSION_TEXT, exe_name=EXE_NAME)


# 版本资源文件放 build/ 里现生成：版本号永远跟着 config.AGENT_VERSION 走，不会两边不一致。
WORK_DIR.mkdir(parents=True, exist_ok=True)
VERSION_FILE = WORK_DIR / "version_info.txt"
VERSION_FILE.write_text(_version_info_text(), encoding="utf-8")

# ---- 托盘与图标需要的隐藏导入 ----
# pystray 的后端是"运行时按平台挑的"（pystray/__init__.py 里的 backend()），
# PyInstaller 静态扫不出来，必须在这里点名，否则 exe 起来没有托盘图标、也不报错。
# 图标相关：PIL 的 C 扩展与 Windows 图标写出插件同理，显式列出来更稳。
HIDDEN_IMPORTS = [
    "pystray._base",
    "pystray._util",
    "pystray._util.win32",
    "pystray._win32",
    "PIL.Image",
    "PIL.ImageDraw",
    "PIL.ImageFont",
    "PIL.IcoImagePlugin",
    "PIL._imaging",
    "win32api",
    "win32con",
    "win32event",
    "win32evtlog",
    "pywintypes",
]

# 明显用不到、打进去只会让 exe 变胖的东西（pytest 是开发期依赖，绝不能进包）
EXCLUDES = [
    "pytest",
    "_pytest",
    "pytest_asyncio",
    "tests",
    "tkinter",
    "PIL.ImageTk",
    "numpy",
    "pandas",
    "matplotlib",
    "scipy",
]

a = Analysis(
    ["main.py"],  # 入口相对 spec 目录（spec_dir）解析
    pathex=[str(PROJECT_DIR)],
    binaries=[],
    # 网页面板整目录打进去：运行时 pc_agent/ui_routes.py 会去 sys._MEIPASS/web_ui 找
    datas=[("web_ui", "web_ui")],
    hiddenimports=HIDDEN_IMPORTS,
    hookspath=[],
    hooksconfig={},
    runtime_hooks=[],
    excludes=EXCLUDES,
    noarchive=False,
    optimize=0,
)

pyz = PYZ(a.pure)

exe = EXE(
    pyz,
    a.scripts,
    a.binaries,
    a.datas,
    [],
    name=EXE_NAME,
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,  # 不用 UPX：压缩后更容易被杀软误报，也拖慢首次解包
    upx_exclude=[],
    runtime_tmpdir=None,  # None = 系统临时目录；配置与日志不放这里（见文件头说明）
    console=False,  # 关键：windowed，双击不弹黑窗口
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
    icon=str(ICON_PATH),
    version=str(VERSION_FILE),
)
