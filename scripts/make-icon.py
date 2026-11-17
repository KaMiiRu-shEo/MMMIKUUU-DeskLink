r"""生成 DeskLink 的 exe 图标（任务 31）。

纯几何图形，**不引任何外部图片**：深底 #0B0B10 + 青色圆环 #22D3EE，
和托盘图标（`pc_agent/tray.py` 里的 `Tray.build_image`）同一套比例，
只是画得更大：exe 图标要 256×256，托盘图标只要 32×32。

用法（在仓库根目录）：

    .venv\Scripts\python.exe scripts\make-icon.py

产出：

    pc_agent/assets/desklink.ico   16 / 32 / 48 / 256 四个尺寸的多尺寸图标

为什么先画 1024 再缩小：小画布直接画圆环边缘会发毛，放大画完再降采样边缘更干净，
缩到 16×16 也不会糊成一坨（点阵绘制只有 16 个像素可用）。
"""

from __future__ import annotations

import sys
from pathlib import Path

from PIL import Image, ImageDraw

# ---- 颜色（与 pc_agent/tray.py、web_ui/tokens.css 同一套）----
BACKGROUND = (11, 11, 16, 255)  # #0B0B10 深底
ACCENT = (34, 211, 238, 255)  # #22D3EE 青色

# ---- 尺寸 ----
MASTER_SIZE = 1024  # 先画 1024×1024 的母图
BASE_SIZE = 256  # 最终存进 ico 的最大尺寸
ICON_SIZES = [(16, 16), (32, 32), (48, 48), (256, 256)]  # Windows 实际会用到的那几档

# ---- 几何比例（全部相对 1024 画布，改了这里四个尺寸一起变）----
CORNER_RADIUS_RATIO = 7 / 32  # 圆角半径：与托盘图标 7/32 一致
RING_INSET_RATIO = 7 / 32  # 圆环外沿到画布边的距离
RING_WIDTH_RATIO = 3 / 32  # 圆环线宽
DOT_RADIUS_RATIO = 1.5 / 32  # 中心小点半径（16×16 时圆环不至于糊成圈）

# 输出位置：仓库根 / pc_agent / assets / desklink.ico
REPO_ROOT = Path(__file__).resolve().parents[1]
ASSETS_DIR = REPO_ROOT / "pc_agent" / "assets"
ICON_PATH = ASSETS_DIR / "desklink.ico"


def draw_master() -> Image.Image:
    """画 1024×1024 的母图：深底圆角方块 + 青色圆环 + 中心小点。"""
    size = MASTER_SIZE
    image = Image.new("RGBA", (size, size), (0, 0, 0, 0))  # 四角透明，圆角才好看
    draw = ImageDraw.Draw(image)

    # 1) 深底：铺满正方形，四角留圆角
    radius = int(round(size * CORNER_RADIUS_RATIO))
    draw.rounded_rectangle((0, 0, size - 1, size - 1), radius=radius, fill=BACKGROUND)

    # 2) 青色圆环：表达「电脑 ↔ 手机」的链路
    inset = int(round(size * RING_INSET_RATIO))
    width = int(round(size * RING_WIDTH_RATIO))
    draw.ellipse(
        (inset, inset, size - 1 - inset, size - 1 - inset),
        outline=ACCENT,
        width=width,
    )

    # 3) 中心小点：缩到 16×16 时圆环会糊，留个点在视觉上还是「环」
    center = size / 2
    dot = size * DOT_RADIUS_RATIO
    draw.ellipse((center - dot, center - dot, center + dot, center + dot), fill=ACCENT)
    return image


def main() -> int:
    """画图并写盘；成功打印尺寸信息，失败打印中文原因并返回非 0。"""
    try:
        from PIL import __version__ as pillow_version
    except Exception:  # noqa: BLE001 - 只用于打印，拿不到不影响出图
        pillow_version = "未知"

    ASSETS_DIR.mkdir(parents=True, exist_ok=True)

    # 母图降采样到 256（LANCZOS：比默认的重采样锐利，缩到 16×16 更稳）
    base = draw_master().resize((BASE_SIZE, BASE_SIZE), Image.LANCZOS)
    # 存成多尺寸 ico：Pillow 会按 sizes 里的每一档再缩一次写进同一个文件
    base.save(ICON_PATH, format="ICO", sizes=ICON_SIZES)

    size_bytes = ICON_PATH.stat().st_size
    print(f"[图标] 已生成 {ICON_PATH}")
    print(f"[图标] 嵌入尺寸：{' / '.join(str(w) for w, _h in ICON_SIZES)}（256 母图降采样）")
    print(f"[图标] 颜色：深底 #0B0B10，圆环 #22D3EE；Pillow {pillow_version}")
    print(f"[图标] 文件大小：{size_bytes} 字节")
    return 0


if __name__ == "__main__":
    sys.exit(main())
