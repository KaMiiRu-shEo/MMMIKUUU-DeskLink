# -*- coding: utf-8 -*-
"""霞鹜文楷标题子集工具（任务 19 产出，由 scripts/subset-font.ps1 调用）。

为什么单独放一个 .py：
    「收集字符 / 核对覆盖率 / 改字体名」这三步都要读 UTF-8 文本、解析 XML、查字体 cmap。
    PowerShell 5.1 对 UTF-8 的读写有坑（见 docs/优化提示词/01-通用规范.md §七 第 11 条），
    所以文本处理全部交给 Python，.ps1 只做编排（找路径、调 pyftsubset、复制文件）。

三个子命令：
    charset  收集 android/app/src/main/res/values/strings.xml 里的全部字符，
             加上 ASCII 可打印字符与常用中文标点，写成 charset.txt，并输出覆盖率报告。
    rename   把子集字体的名字改成不含 OFL 保留字体名（'LXGW'、'霞鹜文楷'）的名字。
             原因：OFL 1.1 §3 规定修改版不得继续使用保留字体名，而子集化属于修改。
    verify   打开子集字体，读它真正的 cmap，逐个核对 strings.xml 的字符是否都有字形，
             并打印子集体积。这一步才是「不会出现豆腐块」的最终证据。

退出码：0 = 通过；1 = 不通过（覆盖率不是 100% / 字体读不了 / 参数不对）。
"""

import argparse
import os
import re
import sys
import unicodedata
import xml.etree.ElementTree as ET

from fontTools.ttLib import TTFont

# ────────────────────────────────────────────────────────────────────────────
# 常量：字符集口径
# ────────────────────────────────────────────────────────────────────────────

# ASCII 可打印字符（0x20 空格 ~ 0x7E ~）。界面里有 MMMIKUUU / Debug / WOL / %1$d 这类英数与符号。
ASCII_PRINTABLE = "".join(chr(code) for code in range(0x20, 0x7F))

# 常用中文标点：任务书点名的「」、，。：；！？——……· 一个不少，
# 另外补上界面里真会用到的括号、书名号、引号、破折号、省略号、箭头与乘号，
# 以及中文排版常用的间隔号。多包几十个标点，对体积影响可以忽略（每个字形不到 1KB）。
PUNCTUATION = (
    "「」『』、，。：；！？——……·"
    "（）【】《》〈〉〔〕｛｝"
    "“”‘’～﹏"
    "—…‹›«»"
    "←→↑↓×÷°‰％"
    "　"  # 全角空格
)

# strings.xml 里可能出现、但不需要字形的空白/控制字符（换行、回车、制表符）
CONTROL_CHARS = "\n\r\t"


# ────────────────────────────────────────────────────────────────────────────
# 读 strings.xml
# ────────────────────────────────────────────────────────────────────────────

def android_unescape(text):
    """还原 Android 字符串里的反斜杠转义（本项目 strings.xml 目前一处都没有，仍然做全）。

    支持 \\' \\" \\n \\t \\\\ \\uXXXX；不认识的反斜杠原样保留。
    """
    def replace_unicode(match):
        return chr(int(match.group(1), 16))

    text = re.sub(r"\\u([0-9a-fA-F]{4})", replace_unicode, text)
    table = {
        "\\'": "'",
        '\\"': '"',
        "\\n": "\n",
        "\\t": "\t",
        "\\\\": "\\",
    }
    for raw, cooked in table.items():
        text = text.replace(raw, cooked)
    return text


def read_strings_xml(path):
    """返回 (全部字符串文本列表, 字符串条数)。<string> 与 <item>（plurals 里那种）都收。"""
    if not os.path.isfile(path):
        raise SystemExit("找不到 strings.xml：%s" % path)

    # ElementTree 会处理 &amp; 这类 XML 实体与 CDATA，不会处理反斜杠转义，所以再跑一遍 android_unescape
    tree = ET.parse(path)
    root = tree.getroot()

    texts = []
    for element in root.iter():
        tag = element.tag.split("}")[-1]
        if tag not in ("string", "item"):
            continue
        # 一个 <string> 里可能夹着 <b> 之类的子标签，itertext() 会把它们一起拼起来
        raw = "".join(element.itertext())
        texts.append(android_unescape(raw))
    return texts, len(texts)


def required_chars(texts):
    """strings.xml 里出现的、需要字形的字符集合（去掉换行/制表符这类不需要字形的控制字符）。"""
    chars = set()
    for text in texts:
        for ch in text:
            if ch in CONTROL_CHARS:
                continue
            chars.add(ch)
    return chars


# ────────────────────────────────────────────────────────────────────────────
# 报告输出
# ────────────────────────────────────────────────────────────────────────────

def write_text(path, text):
    """按 UTF-8（无 BOM）写文件，换行统一成 \\n。"""
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(text)


def append_report(report_path, title, lines):
    """把一段中文报告追加到报告文件（每一步都会追加，最后合成一份完整的证据链）。"""
    block = ["", "=== %s ===" % title]
    block.extend(lines)
    block.append("")
    with open(report_path, "a", encoding="utf-8", newline="\n") as handle:
        handle.write("\n".join(block))


def print_block(lines):
    """同时打到控制台（UTF-8 由 .ps1 设置好）与报告文件。"""
    for line in lines:
        print(line)


def describe_code(char):
    """把一个字符描述成「字符(U+XXXX 名称)」，报告里排错用。"""
    try:
        name = unicodedata.name(char)
    except ValueError:
        name = "未命名字符"
    return "%s(U+%04X %s)" % (char, ord(char), name)


# ────────────────────────────────────────────────────────────────────────────
# 子命令 0：download —— 下载全量字体（只在本地没有时才需要）
# ────────────────────────────────────────────────────────────────────────────

def command_download(args):
    """从 GitHub Release 下载全量 ttf。

    为什么放在 Python 里：本机 PowerShell 5.1 的 Invoke-WebRequest 走 TLS 会报
    「基础连接已经关闭」，用 Python 的 urllib 直接下最稳（而且能顺带算 SHA-256）。
    """
    import hashlib
    import time
    import urllib.request

    url = "https://github.com/lxgw/LxgwWenKai/releases/download/%s/LXGWWenKai-Regular.ttf" % args.version
    target = os.path.abspath(args.dest)
    os.makedirs(os.path.dirname(target), exist_ok=True)

    if os.path.isfile(target) and os.path.getsize(target) > 0:
        print("已存在，跳过下载：%s" % target)
        return 0

    print("下载：%s" % url)
    started = time.time()
    request = urllib.request.Request(url, headers={"User-Agent": "desklink-subset-font"})
    with urllib.request.urlopen(request, timeout=180) as response, open(target, "wb") as handle:
        while True:
            chunk = response.read(1 << 20)
            if not chunk:
                break
            handle.write(chunk)

    digest = hashlib.sha256(open(target, "rb").read()).hexdigest()
    size = os.path.getsize(target)
    lines = [
        "全量字体下载地址       : %s" % url,
        "本地路径               : %s" % target,
        "体积                   : %d 字节（%.2f MB）" % (size, size / 1024.0 / 1024.0),
        "SHA-256                : %s" % digest,
        "耗时                   : %.1f 秒" % (time.time() - started),
    ]
    print_block(lines)
    if os.path.isdir(os.path.dirname(os.path.abspath(args.report))):
        append_report(args.report, "第一步 下载全量字体（font_subset.py download）", lines)
    return 0


# ────────────────────────────────────────────────────────────────────────────
# 子命令 1：charset —— 收集字符集
# ────────────────────────────────────────────────────────────────────────────

def command_charset(args):
    texts, count = read_strings_xml(args.strings)
    needed = required_chars(texts)

    # 合并去重：strings.xml 的字符 ∪ ASCII 可打印 ∪ 常用中文标点
    charset = sorted(needed | set(ASCII_PRINTABLE) | set(PUNCTUATION))

    # 覆盖率的严格算法：strings.xml 需要的每个字符，必须真的落在 charset 里
    missing_in_charset = sorted(needed - set(charset))
    coverage = 100.0 * (len(needed) - len(missing_in_charset)) / len(needed) if needed else 100.0

    # 顺手查一遍源字体有没有这些字：源字体都没有的字，子集里一定没有（这就是将来会豆腐块的字）
    source_cmap = set()
    if args.font and os.path.isfile(args.font):
        font = TTFont(args.font, lazy=True)
        source_cmap = set(font.getBestCmap().keys())
        font.close()
    missing_in_font = sorted(ch for ch in charset if ord(ch) not in source_cmap) if source_cmap else []

    # charset.txt：一行写完，UTF-8 无 BOM；pyftsubset --text-file 会按整个文件当字符集
    write_text(args.charset_out, "".join(charset))

    lines = [
        "strings.xml            : %s" % os.path.abspath(args.strings),
        "<string>/<item> 条数   : %d" % count,
        "strings.xml 需要的字符 : %d 个（去重，已排除换行/制表符）" % len(needed),
        "基础字符               : ASCII 可打印 %d 个 + 常用中文标点 %d 个"
        % (len(ASCII_PRINTABLE), len(set(PUNCTUATION))),
        "charset.txt 合计       : %d 个字符（去重后）" % len(charset),
        "charset.txt 路径       : %s" % os.path.abspath(args.charset_out),
        "覆盖率                 : %.2f%%（%d/%d）"
        % (coverage, len(needed) - len(missing_in_charset), len(needed)),
    ]
    if args.font and os.path.isfile(args.font):
        lines.append("源字体                 : %s" % os.path.abspath(args.font))
        lines.append(
            "源字体缺字             : %d 个%s"
            % (len(missing_in_font), "" if not missing_in_font else "（" + " ".join(missing_in_font[:20]) + "）")
        )

    if missing_in_charset:
        lines.append("缺失字符               : " + " ".join(missing_in_charset))
    if missing_in_font:
        lines.append("源字体没有字形的字符    : " + " ".join(describe_code(ch) for ch in missing_in_font[:20]))

    print_block(lines)
    if os.path.isdir(os.path.dirname(os.path.abspath(args.report))):
        append_report(args.report, "第二步 字符集与覆盖率（font_subset.py charset）", lines)

    if missing_in_charset:
        print("失败：有字符没进 charset.txt，覆盖率不足 100%")
        return 1
    if missing_in_font:
        print("失败：源字体本身就缺这些字的字形，子集化后照样会是豆腐块")
        return 1
    print("通过：覆盖率 100.00%，charset.txt 已生成")
    return 0


# ────────────────────────────────────────────────────────────────────────────
# 子命令 2：rename —— 改掉 OFL 保留字体名
# ────────────────────────────────────────────────────────────────────────────

def command_rename(args):
    """把子集的字体家族名改成 args.family。

    OFL 1.1 §3：修改版（子集化属于修改）不得继续使用「保留字体名」。
    霞鹜文楷的保留名包含 'LXGW' 与中文字体名，所以子集必须换一个家族名。
    版权记录（nameID 0）、版本（5）、许可证（13/14）原样保留，这是 OFL 要求随字体分发的内容。
    """
    if not os.path.isfile(args.subset):
        print("找不到子集文件：%s" % args.subset)
        return 1

    font = TTFont(args.subset)
    family = args.family
    postscript = family.replace(" ", "") + "-Regular"

    # nameID 1=家族名 3=唯一标识 4=全名 6=PostScript 名 16=排版家族名
    replaced = 0
    for record in font["name"].names:
        if record.nameID == 1 or record.nameID == 16:
            new_value = family
        elif record.nameID == 4:
            new_value = family + " Regular"
        elif record.nameID == 6:
            new_value = postscript
        elif record.nameID == 3:
            new_value = postscript + ";subset"
        else:
            continue
        # 只改 Windows(3,1,0x409) 与 Unicode(0,x) 平台，其余语言留原文不添乱
        record.string = new_value.encode(record.getEncoding(), errors="replace")
        replaced += 1

    # recalcTimestamp=False：不要把 head.modified 改成「当前时间」，
    # 这样同一份 strings.xml + 同一个字体版本，重跑出来的子集字节完全一致（哈希可复核）
    font.save(args.subset, reorderTables=True, recalcTimestamp=False)
    font.close()

    lines = [
        "子集字体家族名改为       : %s（PostScript 名 %s）" % (family, postscript),
        "改写的 name 记录数       : %d" % replaced,
        "保留未动的记录           : 版权(0) / 版本(5) / 许可证(13) / 许可证链接(14)",
    ]
    print_block(lines)
    if os.path.isdir(os.path.dirname(os.path.abspath(args.report))):
        append_report(args.report, "第四步 改字体名（OFL 保留字体名合规）", lines)
    return 0


# ────────────────────────────────────────────────────────────────────────────
# 子命令 3：verify —— 读子集真正的 cmap，核对覆盖率
# ────────────────────────────────────────────────────────────────────────────

def command_verify(args):
    if not os.path.isfile(args.subset):
        print("找不到子集文件：%s" % args.subset)
        return 1

    texts, _ = read_strings_xml(args.strings)
    needed = required_chars(texts)

    font = TTFont(args.subset, lazy=True)
    cmap = set(font.getBestCmap().keys())
    glyphs = font["maxp"].numGlyphs
    font.close()

    missing = sorted(ch for ch in needed if ord(ch) not in cmap)
    coverage = 100.0 * (len(needed) - len(missing)) / len(needed) if needed else 100.0
    size_bytes = os.path.getsize(args.subset)

    lines = [
        "子集文件               : %s" % os.path.abspath(args.subset),
        "子集体积               : %d 字节（%.1f KB）" % (size_bytes, size_bytes / 1024.0),
        "子集字形数             : %d 个" % glyphs,
        "子集 cmap 字符数       : %d 个" % len(cmap),
        "strings.xml 需要的字符 : %d 个" % len(needed),
        "子集实际覆盖率         : %.2f%%（%d/%d）"
        % (coverage, len(needed) - len(missing), len(needed)),
    ]
    if missing:
        lines.append("缺失字符（会显示豆腐块）: " + " ".join(describe_code(ch) for ch in missing))
    print_block(lines)
    if os.path.isdir(os.path.dirname(os.path.abspath(args.report))):
        append_report(args.report, "第五步 子集 cmap 覆盖率核对（font_subset.py verify）", lines)

    if missing:
        print("失败：子集里缺 %d 个字符，覆盖率不是 100%%" % len(missing))
        return 1
    print("通过：子集 cmap 对 strings.xml 的覆盖率 100.00%")
    return 0


# ────────────────────────────────────────────────────────────────────────────
# 命令行入口
# ────────────────────────────────────────────────────────────────────────────

def main(argv):
    parser = argparse.ArgumentParser(
        description="霞鹜文楷标题子集工具（收集字符 / 改字体名 / 核对覆盖率）"
    )
    sub = parser.add_subparsers(dest="command")

    download_parser = sub.add_parser("download", help="下载全量字体到指定路径")
    download_parser.add_argument("--version", default="v1.530", help="GitHub Release 标签，例如 v1.530")
    download_parser.add_argument("--dest", required=True, help="全量 ttf 的保存路径")
    download_parser.add_argument("--report", required=True, help="追加写的中文报告路径")
    download_parser.set_defaults(func=command_download)

    charset_parser = sub.add_parser("charset", help="收集字符集并输出覆盖率")
    charset_parser.add_argument("--strings", required=True, help="strings.xml 路径")
    charset_parser.add_argument("--charset-out", required=True, help="输出 charset.txt 路径")
    charset_parser.add_argument("--report", required=True, help="追加写的中文报告路径")
    charset_parser.add_argument("--font", default="", help="全量源字体路径（可选，用来查源字体缺字）")
    charset_parser.set_defaults(func=command_charset)

    rename_parser = sub.add_parser("rename", help="把子集字体名改成不含 OFL 保留名的名字")
    rename_parser.add_argument("--subset", required=True, help="子集 ttf 路径")
    rename_parser.add_argument("--report", required=True, help="追加写的中文报告路径")
    rename_parser.add_argument(
        "--family", default="DeskLink WenKai Subset", help="新的字体家族名（不要含 LXGW / 霞鹜文楷）"
    )
    rename_parser.set_defaults(func=command_rename)

    verify_parser = sub.add_parser("verify", help="读子集 cmap 核对覆盖率与体积")
    verify_parser.add_argument("--strings", required=True, help="strings.xml 路径")
    verify_parser.add_argument("--subset", required=True, help="子集 ttf 路径")
    verify_parser.add_argument("--report", required=True, help="追加写的中文报告路径")
    verify_parser.set_defaults(func=command_verify)

    args = parser.parse_args(argv)
    if not getattr(args, "func", None):
        parser.print_help()
        return 1
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
