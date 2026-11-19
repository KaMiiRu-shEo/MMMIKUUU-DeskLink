# -*- mode: python ; coding: utf-8 -*-
r"""DeskLink PC Agent 的 PyInstaller 打包脚本（任务 31 创建，任务 90D 改为文件夹版）。

怎么用（**不要**手敲 PyInstaller，直接走一键脚本）：

    powershell -ExecutionPolicy Bypass -File scripts\build-exe.ps1

它做的事等价于：

    .venv\Scripts\python.exe scripts\make-icon.py
    .venv\Scripts\python.exe -m PyInstaller pc_agent\desklink.spec --noconfirm

这个 spec 只决定「怎么打包」，不碰任何业务逻辑。

为什么是 onedir（文件夹版）而不是 onefile（单文件）——任务 90D 的核心改动
---------------------------------------------------------------------
onefile 的 exe 每次启动都要先把自身携带的 Python 运行时、DLL、web_ui 解包到
%TEMP% 下一个临时目录（_MEIxxxx），退出即删。只要临时目录不可写（磁盘满、杀软
拦截、组策略限制、低权限令牌……），启动就会报：

    Could not create temporary directory!

用「以管理员身份运行」能过，只是因为管理员恰好写得进临时目录，问题并没有消失。
onedir 把运行时和依赖**摊在 exe 旁边的文件夹里**，启动时直接读，不再解包，
所以从根上不会再有那句报错，也不需要管理员权限。

产物结构（dist\DeskLinkAgent\）：

    DeskLinkAgent.exe          双击这个
    _internal\                 运行时依赖（Python、DLL、web_ui），不要单独移动
    config.json                本机配置（由 build-exe.ps1 放进 exe 同目录）
    config.example.json        配置模板

两个路径概念，别搞混（搞混就会出「页面 404」或「配置保存后重启就丢」）：

- **只读资源**（web_ui、图标）在包内：运行时的 sys._MEIPASS。onedir 下它指向
  dist\DeskLinkAgent\_internal，所以 pc_agent/ui_routes.py 的 _web_dir() 仍然命中；
- **可写数据**（config.json、logs）必须在 exe 同目录：运行时的 sys.executable 的父目录。
  这条由 pc_agent/config.py 与 pc_agent/main.py 负责，spec 不参与。

SPECPATH 由 PyInstaller 注入，是**这个 spec 文件所在目录**（也就是 pc_agent/）；
datas 里的相对路径也是按它解释的，所以从哪个目录调用这个 spec 都一样。
"""

from pathlib import Path

# ---- 目录与文件名（改 exe 名字要同步改 scripts/build-exe.ps1 与 smoke-exe.ps1）----
EXE_NAME = "DeskLinkAgent"

PROJECT_DIR = Path(SPECPATH).resolve()  # ...\MMMIKUUU\pc_agent
REPO_ROOT = PROJECT_DIR.parent  # ...\MMMIKUUU
ASSETS_DIR = PROJECT_DIR / "assets"
ICON_PATH = ASSETS_DIR / "desklink.ico"
WORK_DIR = REPO_ROOT / "build"  # 中间产物（已 gitignore）
DIST_DIR = REPO_ROOT / "dist"  # 最终文件夹版（已 gitignore）

# ---- 版本资源：电脑端从 0.1.0 自己起步（任务 90D / 90F）----
# 注意：这里只改 **exe 文件属性里的版本资源**，不动 pc_agent/config.py 的 AGENT_VERSION。
# 原因：config.py 属于「配置字段冻结」的范围；/api/status 的 agentVersion 仍按原值返回，
# 等 90F 收号或 93 发布时再统一决定是否对齐。两处不一致已在 90D 报告里写明。
RESOURCE_VERSION = "0.1.0"

_VERSION_PARTS = [int(part) for part in RESOURCE_VERSION.split(".") if part.isdigit()]
_VERSION_PARTS += [0] * (4 - len(_VERSION_PARTS))
FILE_VERSION = tuple(_VERSION_PARTS[:4])  # (0, 1, 0, 0)
VERSION_TEXT = RESOURCE_VERSION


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
           StringStruct('ProductName', 'DeskLink PC Agent（电脑端）'),
           StringStruct('ProductVersion', '{version_text}'),
           StringStruct('Comments', '手机远程控制电脑：托盘常驻 + 本机控制台 + WOL 唤醒')])
      ]
    ),
    VarFileInfo([VarStruct('Translation', [2052, 1200])])
  ]
)
""".format(version_tuple=FILE_VERSION, version_text=VERSION_TEXT, exe_name=EXE_NAME)


# 版本资源文件放 build/ 里现生成：版本号永远跟着本文件的 RESOURCE_VERSION 走。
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

# 明显用不到、打进去只会让文件夹变大的东西（pytest 是开发期依赖，绝不能进包）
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
    ["main.py"],  # 入口相对 spec 目录（SPECPATH）解析
    pathex=[str(PROJECT_DIR)],
    binaries=[],
    # 网页面板整目录收进包：运行时 ui_routes.py 会去 sys._MEIPASS/web_ui 找。
    # onedir 下实际落点是 dist\DeskLinkAgent\_internal\web_ui\。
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

# onedir 的关键：EXE 只放入口与 PYZ，exclude_binaries=True 表示依赖不塞进 exe；
# 真正的 DLL / datas 由下面的 COLLECT 铺到 dist\DeskLinkAgent\ 里。
exe = EXE(
    pyz,
    a.scripts,
    [],
    exclude_binaries=True,
    name=EXE_NAME,
    debug=False,
    bootloader_ignore_signals=False,
    strip=False,
    upx=False,  # 不用 UPX：压缩后更容易被杀软误报，也拖慢启动
    console=False,  # 关键：windowed，双击不弹黑窗口
    disable_windowed_traceback=False,
    argv_emulation=False,
    target_arch=None,
    codesign_identity=None,
    entitlements_file=None,
    icon=str(ICON_PATH),
    version=str(VERSION_FILE),
)

# 收集运行时依赖，产出 dist\DeskLinkAgent\（PyInstaller 6 默认把依赖放进 _internal\）。
# 启动时不再解包到 %TEMP%，因此不会出现 "Could not create temporary directory!"。
coll = COLLECT(
    exe,
    a.binaries,
    a.datas,
    strip=False,
    upx=False,
    upx_exclude=[],
    name=EXE_NAME,
)
