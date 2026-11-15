"""纯 Python 二维码（QR Code）生成（任务 27）。

为什么手写：本项目硬性要求「不许新增任何依赖」，而控制台要给手机出一张配对二维码。
本文件只实现「字节模式 + 纠错等级 M + 版本 1–10」，足以放下
desklink://connect?host=..&port=..&token=.. 这种长度（M 级版本 10 最多 213 字节），
内容超长时抛 QrError，由调用方翻译成中文提示。

算法依据 ISO/IEC 18004，顺序是：
1. 选版本；2. 生成数据码字（模式 / 长度 / 数据 / 终止符 / 填充字节）；
3. 分块并算 Reed-Solomon 纠错码字；4. 交织；5. 画功能图形；6. 按之字形填数据；
7. 试 8 种掩码、按四条罚分规则取总分最低的一种；8. 写格式信息与版本信息。

除生成外还提供 function_mask() 与 QrCode.to_png()：前者给单测做「按规范反解」，
后者用 zlib + struct 直接拼 PNG（同样零依赖）。二维码图片是 8 像素/模块、四周 4 模块留白。
"""

from __future__ import annotations

import base64
import struct
import zlib

# 纠错等级 M 的 2 位编码（两位分别是 L=01 / M=00 / Q=11 / H=10）
EC_LEVEL_BITS_M = 0b00

# 版本 1..10 的总码字数（数据码字 + 纠错码字）
TOTAL_CODEWORDS = {
    1: 26,
    2: 44,
    3: 70,
    4: 100,
    5: 134,
    6: 172,
    7: 196,
    8: 242,
    9: 292,
    10: 346,
}

# 每个纠错块的纠错码字数（等级 M）
EC_CODEWORDS_PER_BLOCK = {
    1: 10,
    2: 16,
    3: 26,
    4: 18,
    5: 24,
    6: 16,
    7: 18,
    8: 22,
    9: 22,
    10: 26,
}

# 纠错块数量（等级 M）
NUM_BLOCKS = {1: 1, 2: 1, 3: 1, 4: 2, 5: 2, 6: 4, 7: 4, 8: 4, 9: 5, 10: 5}

# 校正图形中心坐标（版本 2 起才存在）
ALIGNMENT_POSITIONS = {
    1: (),
    2: (6, 18),
    3: (6, 22),
    4: (6, 26),
    5: (6, 30),
    6: (6, 34),
    7: (6, 22, 38),
    8: (6, 24, 42),
    9: (6, 26, 46),
    10: (6, 28, 50),
}

# 数据区填完后剩余的「补齐位」数量（版本 1 为 0）
REMAINDER_BITS = {1: 0, 2: 7, 3: 7, 4: 7, 5: 7, 6: 7, 7: 0, 8: 0, 9: 0, 10: 0}

# 版本信息只在版本 7 及以上出现
MIN_VERSION_WITH_VERSION_INFO = 7

# 生成时默认的像素放大倍数与四周留白模块数（规范建议留白 4 模块）
DEFAULT_SCALE = 8
DEFAULT_QUIET_ZONE = 4


class QrError(Exception):
    """二维码生成失败（内容过长等）。消息直接面向用户，不做二次包装。"""


def _set_function(modules: list[list[bool]], funcs: list[list[bool]], x: int, y: int, dark: bool) -> None:
    """写一个功能图形模块，并标记它「不是数据区」。越界直接忽略（定位图形会探出边界）。"""
    size = len(modules)
    if 0 <= x < size and 0 <= y < size:
        modules[y][x] = dark
        funcs[y][x] = True


def _format_bits(ec_bits: int, mask: int) -> int:
    """算 15 位格式信息：5 位数据 + 10 位 BCH，最后异或 0x5412（规范要求的掩码）。"""
    data = (ec_bits << 3) | mask
    remainder = data
    for _ in range(10):
        remainder = (remainder << 1) ^ ((remainder >> 9) * 0x537)
    return ((data << 10) | remainder) ^ 0x5412


def _version_bits(version: int) -> int:
    """算 18 位版本信息：6 位版本号 + 12 位 BCH（生成多项式 0x1F25）。"""
    remainder = version
    for _ in range(12):
        remainder = (remainder << 1) ^ ((remainder >> 11) * 0x1F25)
    return (version << 12) | remainder


def _draw_format_bits(modules: list[list[bool]], funcs: list[list[bool]], mask: int) -> None:
    """按规范写 15 位格式信息（两份）+ 固定黑点。"""
    size = len(modules)
    bits = _format_bits(EC_LEVEL_BITS_M, mask)

    def put(x: int, y: int, index: int) -> None:
        _set_function(modules, funcs, x, y, ((bits >> index) & 1) == 1)

    # 第一份：从左上角定位图形内侧，沿第 8 列向下、再沿第 8 行向左
    for i in range(6):
        put(8, i, i)
    put(8, 7, 6)
    put(8, 8, 7)
    put(7, 8, 8)
    for i in range(9, 15):
        put(14 - i, 8, i)

    # 第二份：右上角沿第 8 行向左、左下角沿第 8 列向上
    for i in range(8):
        put(size - 1 - i, 8, i)
    for i in range(8, 15):
        put(8, size - 15 + i, i)

    # 固定黑点：第 8 列、倒数第 8 行，恒为深色
    _set_function(modules, funcs, 8, size - 8, True)


def _build_base_matrix(version: int) -> tuple[list[list[bool]], list[list[bool]]]:
    """画好所有功能图形，返回 (模块图, 功能图形占位图)。"""
    size = version * 4 + 17
    modules = [[False] * size for _ in range(size)]
    funcs = [[False] * size for _ in range(size)]

    # 定时图形：第 6 行与第 6 列交替深浅
    for i in range(size):
        _set_function(modules, funcs, 6, i, i % 2 == 0)
        _set_function(modules, funcs, i, 6, i % 2 == 0)

    # 三个定位图形（含 1 模块宽的浅色分隔带），dist=2 与 dist=4 为浅色
    for center_x, center_y in ((3, 3), (size - 4, 3), (3, size - 4)):
        for dy in range(-4, 5):
            for dx in range(-4, 5):
                distance = max(abs(dx), abs(dy))
                _set_function(modules, funcs, center_x + dx, center_y + dy, distance != 2 and distance != 4)

    # 校正图形：5×5，中心深、内圈浅、外圈深；与三个定位图形重合的位置要跳过
    skipped = {(6, 6), (6, size - 7), (size - 7, 6)}
    for center_x in ALIGNMENT_POSITIONS[version]:
        for center_y in ALIGNMENT_POSITIONS[version]:
            if (center_x, center_y) in skipped:
                continue
            for dy in range(-2, 3):
                for dx in range(-2, 3):
                    _set_function(modules, funcs, center_x + dx, center_y + dy, max(abs(dx), abs(dy)) != 1)

    # 格式信息占位（先按掩码 0 写，选定掩码后会重写）
    _draw_format_bits(modules, funcs, 0)

    # 版本信息（版本 7 起）
    if version >= MIN_VERSION_WITH_VERSION_INFO:
        bits = _version_bits(version)
        for i in range(18):
            dark = ((bits >> i) & 1) == 1
            a = size - 11 + i % 3
            b = i // 3
            _set_function(modules, funcs, a, b, dark)
            _set_function(modules, funcs, b, a, dark)

    return modules, funcs


def function_mask(version: int) -> list[list[bool]]:
    """返回功能图形占位图（True = 该格留给功能图形，不能放数据）。单测按它反解二维码。"""
    return _build_base_matrix(version)[1]


def _pick_version(byte_length: int) -> int:
    """选能装下内容的最小版本。"""
    for version in range(1, 11):
        data_codewords = TOTAL_CODEWORDS[version] - EC_CODEWORDS_PER_BLOCK[version] * NUM_BLOCKS[version]
        count_bits = 8 if version <= 9 else 16
        capacity = (data_codewords * 8 - 4 - count_bits) // 8
        if byte_length <= capacity:
            return version
    raise QrError(
        "内容太长，放不进二维码（本实现支持 M 级版本 1–10，最多 213 字节；请缩短地址或 token）"
    )


def _data_codewords(payload: bytes, version: int) -> list[int]:
    """生成数据码字：字节模式 + 长度 + 数据 + 终止符 + 补零 + 填充字节 0xEC/0x11。"""
    data_codewords = TOTAL_CODEWORDS[version] - EC_CODEWORDS_PER_BLOCK[version] * NUM_BLOCKS[version]
    capacity_bits = data_codewords * 8
    bits: list[int] = []

    def push(value: int, length: int) -> None:
        for shift in range(length - 1, -1, -1):
            bits.append((value >> shift) & 1)

    push(0b0100, 4)  # 模式指示符：字节模式
    push(len(payload), 8 if version <= 9 else 16)  # 字符计数
    for byte in payload:
        push(byte, 8)

    # 终止符最多 4 位（空间不够就少写几位）
    for _ in range(min(4, capacity_bits - len(bits))):
        bits.append(0)
    # 补零到整字节
    while len(bits) % 8:
        bits.append(0)

    # 用 0xEC / 0x11 交替填满数据区
    pad_bytes = (0xEC, 0x11)
    index = 0
    while len(bits) < capacity_bits:
        push(pad_bytes[index % 2], 8)
        index += 1

    codewords: list[int] = []
    for start in range(0, len(bits), 8):
        value = 0
        for bit in bits[start : start + 8]:
            value = (value << 1) | bit
        codewords.append(value)
    return codewords


# ---------- GF(256) 与 Reed-Solomon ----------

_GF_EXP: list[int] = [0] * 256
_GF_LOG: list[int] = [0] * 256


def _init_gf() -> None:
    """预计算 GF(256) 的对数/指数表（约简多项式 0x11D）。"""
    value = 1
    for power in range(255):
        _GF_EXP[power] = value
        _GF_LOG[value] = power
        value <<= 1
        if value & 0x100:
            value ^= 0x11D
    _GF_EXP[255] = 1


_init_gf()


def _gf_mul(left: int, right: int) -> int:
    """GF(256) 乘法：任一侧为 0 直接返回 0。"""
    if left == 0 or right == 0:
        return 0
    return _GF_EXP[(_GF_LOG[left] + _GF_LOG[right]) % 255]


def _gf_pow(base: int, exponent: int) -> int:
    """GF(256) 幂运算，单测做综合判定要用。"""
    if exponent == 0:
        return 1
    return _GF_EXP[(_GF_LOG[base] * exponent) % 255]


def _rs_divisor(degree: int) -> list[int]:
    """算 Reed-Solomon 生成多项式的系数（省略最高次项 1）。"""
    result = [0] * degree
    result[degree - 1] = 1
    root = 1
    for _ in range(degree):
        for j in range(degree):
            result[j] = _gf_mul(result[j], root)
            if j + 1 < degree:
                result[j] ^= result[j + 1]
        root = _gf_mul(root, 0x02)
    return result


def _rs_remainder(data: list[int], divisor: list[int]) -> list[int]:
    """用生成多项式做除法，得到纠错码字（余数）。"""
    result = [0] * len(divisor)
    for byte in data:
        factor = byte ^ result[0]
        result = result[1:] + [0]
        for index in range(len(result)):
            result[index] ^= _gf_mul(divisor[index], factor)
    return result


def _add_ecc_and_interleave(data: list[int], version: int) -> list[int]:
    """按块算纠错码字并按规范交织，得到最终码字序列。"""
    num_blocks = NUM_BLOCKS[version]
    ec_length = EC_CODEWORDS_PER_BLOCK[version]
    total = TOTAL_CODEWORDS[version]
    short_block_length = total // num_blocks
    num_short_blocks = num_blocks - total % num_blocks
    divisor = _rs_divisor(ec_length)

    blocks: list[list[int]] = []
    cursor = 0
    for index in range(num_blocks):
        data_length = short_block_length - ec_length + (0 if index < num_short_blocks else 1)
        block_data = data[cursor : cursor + data_length]
        cursor += data_length
        ecc = _rs_remainder(block_data, divisor)
        blocks.append(block_data + ecc)

    result: list[int] = []
    # 数据码字：按列取，短块在后面的列自动跳过
    for column in range(short_block_length + 1):
        for block in blocks:
            if column < len(block) - ec_length:
                result.append(block[column])
    # 纠错码字：同样按列取
    for column in range(ec_length):
        for block in blocks:
            result.append(block[len(block) - ec_length + column])
    assert len(result) == total, "交织后的码字数必须等于该版本的总码字数"
    return result


# ---------- 掩码与罚分 ----------

def _mask_matches(mask: int, x: int, y: int) -> bool:
    """第 mask 号掩码在此坐标是否要取反（x=列，y=行）。"""
    if mask == 0:
        return (x + y) % 2 == 0
    if mask == 1:
        return y % 2 == 0
    if mask == 2:
        return x % 3 == 0
    if mask == 3:
        return (x + y) % 3 == 0
    if mask == 4:
        return (y // 2 + x // 3) % 2 == 0
    if mask == 5:
        return (x * y) % 2 + (x * y) % 3 == 0
    if mask == 6:
        return ((x * y) % 2 + (x * y) % 3) % 2 == 0
    if mask == 7:
        return ((x + y) % 2 + (x * y) % 3) % 2 == 0
    raise QrError("掩码编号只能是 0–7")


def _apply_mask(modules: list[list[bool]], funcs: list[list[bool]], mask: int) -> None:
    """把非功能图形区域按掩码取反。"""
    size = len(modules)
    for y in range(size):
        for x in range(size):
            if not funcs[y][x] and _mask_matches(mask, x, y):
                modules[y][x] = not modules[y][x]


def _run_penalty(line: list[bool]) -> int:
    """罚分规则 1：同色连续 5 个起，每多 1 个再加 1 分。"""
    score = 0
    run_length = 1
    for index in range(1, len(line)):
        if line[index] == line[index - 1]:
            run_length += 1
        else:
            if run_length >= 5:
                score += 3 + (run_length - 5)
            run_length = 1
    if run_length >= 5:
        score += 3 + (run_length - 5)
    return score


def _finder_like_penalty(line: list[bool]) -> int:
    """罚分规则 3：出现 1011101 且一侧有 4 个浅色模块，每处 40 分（符号外按浅色算）。"""
    extended = [False] * 4 + list(line) + [False] * 4
    pattern_a = [True, False, True, True, True, False, True, False, False, False, False]
    pattern_b = [False, False, False, False, True, False, True, True, True, False, True]
    count = 0
    for start in range(len(extended) - 10):
        window = extended[start : start + 11]
        if window == pattern_a or window == pattern_b:
            count += 1
    return count * 40


def _penalty(modules: list[list[bool]]) -> int:
    """四条罚分规则总分。分数越低，掩码越好（只影响观感与可读性，不影响能否解码）。"""
    size = len(modules)
    score = 0

    # 规则 1 / 3：逐行、逐列
    for row in modules:
        score += _run_penalty(list(row))
        score += _finder_like_penalty(list(row))
    for x in range(size):
        column = [modules[y][x] for y in range(size)]
        score += _run_penalty(column)
        score += _finder_like_penalty(column)

    # 规则 2：2×2 同色块
    for y in range(size - 1):
        for x in range(size - 1):
            color = modules[y][x]
            if color == modules[y][x + 1] == modules[y + 1][x] == modules[y + 1][x + 1]:
                score += 3

    # 规则 4：深色比例每偏离 50% 满 5%，加 10 分
    dark = sum(1 for row in modules for module in row if module)
    total = size * size
    score += (abs(dark * 100 - total * 50) // (5 * total)) * 10
    return score


def _draw_codewords(
    modules: list[list[bool]], funcs: list[list[bool]], codewords: list[int], version: int
) -> None:
    """按之字形（两列一组，从右往左交替上下）把码字填进非功能图形区域。"""
    size = len(modules)
    total_bits = len(codewords) * 8
    bit_index = 0
    right = size - 1
    while right >= 1:
        if right == 6:  # 第 6 列是定时图形，整列跳过
            right = 5
        for vertical in range(size):
            for offset in range(2):
                x = right - offset
                upward = ((right + 1) & 2) == 0
                y = size - 1 - vertical if upward else vertical
                if not funcs[y][x] and bit_index < total_bits:
                    byte = codewords[bit_index >> 3]
                    modules[y][x] = ((byte >> (7 - (bit_index & 7))) & 1) == 1
                    bit_index += 1
        right -= 2
    assert bit_index == total_bits, "数据位数必须正好填满可用区域"


class QrCode:
    """一张二维码：版本、掩码与模块图（True = 深色）。"""

    def __init__(self, version: int, mask: int, modules: list[list[bool]]) -> None:
        self.version = version
        self.mask = mask
        self.modules = modules

    @property
    def size(self) -> int:
        """边长（模块数）。"""
        return len(self.modules)

    def to_png(self, *, scale: int = DEFAULT_SCALE, quiet_zone: int = DEFAULT_QUIET_ZONE) -> bytes:
        """渲染成 PNG 字节（8 位灰度，0 = 黑，255 = 白）。"""
        if scale < 1:
            raise QrError("放大倍数至少为 1")
        if quiet_zone < 0:
            raise QrError("留白模块数不能为负")
        dimension = (self.size + quiet_zone * 2) * scale

        raw = bytearray()
        for pixel_y in range(dimension):
            raw.append(0)  # 每行的过滤器类型固定为 0
            module_y = pixel_y // scale - quiet_zone
            for pixel_x in range(dimension):
                module_x = pixel_x // scale - quiet_zone
                if 0 <= module_x < self.size and 0 <= module_y < self.size:
                    dark = self.modules[module_y][module_x]
                else:
                    dark = False
                raw.append(0 if dark else 255)

        def chunk(tag: bytes, data: bytes) -> bytes:
            return (
                struct.pack(">I", len(data))
                + tag
                + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
            )

        header = struct.pack(">IIBBBBB", dimension, dimension, 8, 0, 0, 0, 0)
        return (
            b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", header)
            + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
            + chunk(b"IEND", b"")
        )

    def png_data_url(self, *, scale: int = DEFAULT_SCALE, quiet_zone: int = DEFAULT_QUIET_ZONE) -> str:
        """渲染成可直接塞进 img src 的 data URL。"""
        encoded = base64.b64encode(self.to_png(scale=scale, quiet_zone=quiet_zone)).decode("ascii")
        return "data:image/png;base64," + encoded


def encode(payload: str) -> QrCode:
    """把一段文本编码成二维码（字节模式 + 纠错等级 M）。"""
    if not isinstance(payload, str):
        raise QrError("二维码内容必须是字符串")
    data = payload.encode("utf-8")
    if not data:
        raise QrError("二维码内容不能为空")
    version = _pick_version(len(data))
    codewords = _add_ecc_and_interleave(_data_codewords(data, version), version)
    modules, funcs = _build_base_matrix(version)
    _draw_codewords(modules, funcs, codewords, version)

    best: tuple[int, int, list[list[bool]]] | None = None
    for mask in range(8):
        trial = [row[:] for row in modules]
        _apply_mask(trial, funcs, mask)
        _draw_format_bits(trial, funcs, mask)
        score = _penalty(trial)
        if best is None or score < best[0]:
            best = (score, mask, trial)
    assert best is not None
    return QrCode(version, best[1], best[2])
