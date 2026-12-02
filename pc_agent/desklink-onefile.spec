# -*- mode: python ; coding: utf-8 -*-
r"""DeskLink PC Agent 的**单文件**打包脚本（任务 91 新增，是 desklink.spec 的单文件版兄弟）。

对应产物：dist\DeskLinkAgent.exe（一个 exe 就是一整套程序）

怎么用（在仓库根目录）：

    .venv\Scripts\python.exe -m PyInstaller pc_agent\desklink-onefile.spec --noconfirm

为什么同时保留文件夹版（desklink.spec）
--------------------------------------
单文件版启动时会把自身携带的 Python 运行时、DLL、web_ui 解压到
%TEMP%\_MEIxxxx 目录，退出即删。好处是「就一个 exe，好拷好发」；
代价是**临时目录不可写时启动直接失败**，报：

    Could not create temporary directory!

撞上这种情况（磁盘满、杀软拦截、组策略限制、低权限令牌……）只能改用文件夹版：
运行时摊在 exe 旁边的 _internal\ 里，启动不解包，从根上不会出现那句报错。

所以两个 spec 是「同一份代码、两种打包形态」，不是新旧关系：
- scripts\build-exe.ps1   → 文件夹版（推荐，稳）
- 本文件（手动调 PyInstaller）→ 单文件版（省事，有上面那个前提）

两者的 exe 都读「exe 同目录的 config.json」，日志写「exe 同目录的 logs\」，
这两条由 pc_agent/config.py 与 pc_agent/main.py 用 sys.executable 保证，与 spec 无关。
"""

from pathlib import Path

EXE_NAME = "DeskLinkAgent"

PROJECT_DIR = Path(SPECPATH).resolve()  # ...\MMMIKUUU\pc_agent
REPO_ROOT = PROJECT_DIR.parent
ASSETS_DIR = PROJECT_DIR / "assets"
ICON_PATH = ASSETS_DIR / "desklink.ico"
WORK_DIR = REPO_ROOT / "build"
DIST_DIR = REPO_ROOT / "dist"

# 版本资源与文件夹版保持一致：只改 exe 属性里的版本号，不动 config.py 的 AGENT_VERSION
RESOURCE_VERSION = "0.1.0"
_VERSION_PARTS = [int(p) for p in RESOURCE_VERSION.split(".") if p.isdigit()]
_VERSION_PARTS += [0] * (4 - len(_VERSION_PARTS))
FILE_VERSION = tuple(_VERSION_PARTS[:4])


def _version_info_text() -> str:
    """生成 exe 属性「详细信息」里的版本资源。"""
    return """VSVersionInfo(
  ffi=FixedFileInfo(
    filevers={v}, prodvers={v}, mask=0x3f, flags=0x0, OS=0x40004,
    fileType=0x1, subtype=0x0, date=(0, 0)
  ),
  kids=[
    StringFileInfo(
      [
        StringTable(
          '080404b0',
          [StringStruct('CompanyName', 'MMMIKUUU contributors'),
           StringStruct('FileDescription', 'DeskLink PC Agent（电脑端守护进程，单文件版）'),
           StringStruct('FileVersion', '{t}'),
           StringStruct('InternalName', '{n}'),
           StringStruct('LegalCopyright', 'MMMIKUUU contributors'),
           StringStruct('OriginalFilename', '{n}.exe'),
           StringStruct('ProductName', 'DeskLink PC Agent（电脑端）'),
           StringStruct('ProductVersion', '{t}'),
           StringStruct('Comments', '手机远程控制电脑：托盘常驻 + 本机控制台 + WOL 唤醒')])
      ]
    ),
    VarFileInfo([VarStruct('Translation', [2052, 1200])])
  ]
)
""".format(v=FILE_VERSION, t=RESOURCE_VERSION, n=EXE_NAME)


WORK_DIR.mkdir(parents=True, exist_ok=True)
VERSION_FILE = WORK_DIR / "version_info_onefile.txt"
VERSION_FILE.write_text(_version_info_text(), encoding="utf-8")

# pystray 的后端是运行时按平台挑的，静态扫描扫不到，必须点名，否则 exe 起来没托盘也不报错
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

# 开发期依赖绝不能进包（pytest 会把整棵测试树拖进来）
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
    ["main.py"],
    pathex=[str(PROJECT_DIR)],
    binaries=[],
    # 网页面板整目录收进包；单文件运行时由 _MEIPASS/web_ui 命中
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

# 单文件的关键：a.binaries 与 a.datas 直接交给 EXE（不再有 COLLECT），
# 它们会被压进 exe 尾部，启动时解包到 %TEMP%\_MEIxxxx。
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
    upx=False,
    runtime_tmpdir=None,
    console=False,  # windowed：双击不弹黑窗口；排查启动失败时可临时改 True 看报错
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
    icon=str(ICON_PATH),
    version=str(VERSION_FILE),
)
