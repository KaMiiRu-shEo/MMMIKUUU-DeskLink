"""二维码生成用例（任务 27）。纯本地、不联网、不依赖真机。

除了「能不能出图」，这里还按 ISO/IEC 18004 把生成的矩阵**反解**回来：
读格式信息 -> 去掩码 -> 之字形取码字 -> 反交织 -> 每块 RS 综合判定为 0 -> 解析字节模式。
反解出的内容必须与原文逐字节一致，否则说明编码/排布/纠错有一环是错的。
"""

import base64
import struct

import pytest

import qr

# 手机端实际会扫的那种长度：19 + 16 + 10 + 7 + 32 = 84 字节
PAYLOAD = "desklink://connect?host=192.168.1.2&port=8765&token=" + "a" * 32


def _mask_hit(mask: int, x: int, y: int) -> bool:
    """测试侧独立实现一份掩码公式（与生成侧互为校验）。"""
    return [
        (x + y) % 2 == 0,
        y % 2 == 0,
        x % 3 == 0,
        (x + y) % 3 == 0,
        (y // 2 + x // 3) % 2 == 0,
        (x * y) % 2 + (x * y) % 3 == 0,
        ((x * y) % 2 + (x * y) % 3) % 2 == 0,
        ((x + y) % 2 + (x * y) % 3) % 2 == 0,
    ][mask]


def _read_format(modules):
    """读回两份 15 位格式信息，返回 (纠错等级位, 掩码号)。"""
    size = len(modules)

    def first_copy(bit):
        if bit < 6:
            x, y = 8, bit
        elif bit == 6:
            x, y = 8, 7
        elif bit == 7:
            x, y = 8, 8
        elif bit == 8:
            x, y = 7, 8
        else:
            x, y = 14 - bit, 8
        return modules[y][x]

    def second_copy(bit):
        if bit < 8:
            x, y = size - 1 - bit, 8
        else:
            x, y = 8, size - 15 + bit
        return modules[y][x]

    bits = sum(1 << bit for bit in range(15) if first_copy(bit))
    assert bits == sum(1 << bit for bit in range(15) if second_copy(bit)), "两份格式信息必须一致"

    raw = bits ^ 0x5412
    data = raw >> 10
    remainder = data
    for _ in range(10):
        remainder = (remainder << 1) ^ ((remainder >> 9) * 0x537)
    assert ((data << 10) | remainder) == raw, "格式信息 BCH 校验失败"
    return data >> 3, data & 0x7


def _read_codewords(modules, version, mask):
    """去掩码后按之字形取回全部码字。"""
    size = len(modules)
    funcs = qr.function_mask(version)
    for y in range(size):
        for x in range(size):
            if not funcs[y][x] and _mask_hit(mask, x, y):
                modules[y][x] = not modules[y][x]

    bits = []
    right = size - 1
    while right >= 1:
        if right == 6:
            right = 5
        for vertical in range(size):
            for offset in range(2):
                x = right - offset
                upward = ((right + 1) & 2) == 0
                y = size - 1 - vertical if upward else vertical
                if not funcs[y][x]:
                    bits.append(1 if modules[y][x] else 0)
        right -= 2

    total = qr.TOTAL_CODEWORDS[version]
    assert len(bits) == total * 8 + qr.REMAINDER_BITS[version]
    codewords = []
    for start in range(0, total * 8, 8):
        value = 0
        for bit in bits[start : start + 8]:
            value = (value << 1) | bit
        codewords.append(value)
    return codewords


def _decode(code):
    """反解一张 QrCode，返回原始字节。"""
    modules = [row[:] for row in code.modules]
    version = code.version
    assert len(modules) == 17 + 4 * version

    ec_bits, mask = _read_format(modules)
    assert ec_bits == 0b00, "纠错等级应为 M"
    assert mask == code.mask

    codewords = _read_codewords(modules, version, mask)
    num_blocks = qr.NUM_BLOCKS[version]
    ec_length = qr.EC_CODEWORDS_PER_BLOCK[version]
    short_length = qr.TOTAL_CODEWORDS[version] // num_blocks
    num_short = num_blocks - qr.TOTAL_CODEWORDS[version] % num_blocks
    data_lengths = [short_length - ec_length + (0 if i < num_short else 1) for i in range(num_blocks)]

    blocks = [[] for _ in range(num_blocks)]
    cursor = 0
    for column in range(max(data_lengths)):
        for index in range(num_blocks):
            if column < data_lengths[index]:
                blocks[index].append(codewords[cursor])
                cursor += 1
    ec_blocks = [[] for _ in range(num_blocks)]
    for _column in range(ec_length):
        for index in range(num_blocks):
            ec_blocks[index].append(codewords[cursor])
            cursor += 1
    assert cursor == len(codewords)

    # RS 综合判定：每个块的码字多项式在 alpha^0..alpha^(ec-1) 处必须为 0
    for index in range(num_blocks):
        block = blocks[index] + ec_blocks[index]
        for power in range(ec_length):
            alpha = qr._gf_pow(2, power)
            value = 0
            for codeword in block:
                value = qr._gf_mul(value, alpha) ^ codeword
            assert value == 0, "第 %d 块在 alpha^%d 处综合不为 0" % (index, power)

    stream = []
    for block in blocks:
        for codeword in block:
            for shift in range(7, -1, -1):
                stream.append((codeword >> shift) & 1)

    mode = int("".join(str(bit) for bit in stream[:4]), 2)
    assert mode == 0b0100, "应为字节模式"
    count_bits = 8 if version <= 9 else 16
    length = int("".join(str(bit) for bit in stream[4 : 4 + count_bits]), 2)
    position = 4 + count_bits
    payload = bytearray()
    for _ in range(length):
        payload.append(int("".join(str(bit) for bit in stream[position : position + 8]), 2))
        position += 8
    return bytes(payload)


def test_function_mask_matches_codeword_table():
    """可用模块数必须等于「总码字 * 8 + 补齐位」，版本表与功能图形互为校验。"""
    for version in range(1, 11):
        funcs = qr.function_mask(version)
        free = sum(1 for row in funcs for flag in row if not flag)
        expected = qr.TOTAL_CODEWORDS[version] * 8 + qr.REMAINDER_BITS[version]
        assert free == expected, "版本 %d：可用模块 %d 与码字表 %d 不一致" % (version, free, expected)


def test_bch_constants_match_standard():
    """ISO/IEC 18004 表 D.1 的标准常量。"""
    assert qr._version_bits(7) == 0x07C94
    assert qr._version_bits(8) == 0x085BC
    assert qr._version_bits(9) == 0x09A99
    assert qr._version_bits(10) == 0x0A4D3
    assert qr._format_bits(0b00, 0) == 0x5412


def test_version_choice_and_overflow():
    assert qr.encode("A").version == 1
    assert qr.encode(PAYLOAD).version == 5
    assert qr.encode("x" * 213).version == 10
    with pytest.raises(qr.QrError):
        qr.encode("x" * 214)


def test_finder_patterns_timing_and_dark_module():
    """结构性检查：三个定位图形、定时图形、固定黑点。"""
    code = qr.encode(PAYLOAD)
    modules = code.modules
    size = code.size
    for corner_x, corner_y in ((0, 0), (size - 7, 0), (0, size - 7)):
        for offset in range(7):
            assert modules[corner_y][corner_x + offset], "定位图形上边框"
            assert modules[corner_y + 6][corner_x + offset], "定位图形下边框"
            assert modules[corner_y + offset][corner_x + 6], "定位图形右边框"
        assert not modules[corner_y + 1][corner_x + 1]
        assert modules[corner_y + 3][corner_x + 3], "定位图形中心"
    for index in range(8, size - 8):
        assert modules[6][index] == (index % 2 == 0), "横向定时图形"
        assert modules[index][6] == (index % 2 == 0), "纵向定时图形"
    assert modules[size - 8][8] is True, "固定黑点在 (行=size-8, 列=8)"


def test_decode_roundtrip():
    """生成后按规范反解，必须与原文逐字节一致。"""
    for payload in (
        PAYLOAD,
        "desklink://connect?host=10.0.0.5&port=8765&token=abc_DEF-123",
        "A",
        "x" * 100,
    ):
        code = qr.encode(payload)
        assert _decode(code) == payload.encode("utf-8")


def test_png_and_data_url():
    code = qr.encode(PAYLOAD)
    png = code.to_png()
    assert png[:8] == b"\x89PNG\r\n\x1a\n"
    assert png[12:16] == b"IHDR"
    width, height = struct.unpack(">II", png[16:24])
    assert width == height == (code.size + 2 * qr.DEFAULT_QUIET_ZONE) * qr.DEFAULT_SCALE
    assert png[-12:] == b"\x00\x00\x00\x00IEND\xaeB\x60\x82"
    data_url = code.png_data_url()
    assert data_url.startswith("data:image/png;base64,")
    assert base64.b64decode(data_url.split(",", 1)[1]) == png
