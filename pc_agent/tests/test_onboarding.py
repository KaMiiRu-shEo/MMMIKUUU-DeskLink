"""任务 90E 单测：首启判定、自解锁边界、教程页静态资源。

刻意**不使用 tmp_path**：本会话的受限身份对系统临时目录没有列目录权限，
用 tmp_path 的用例在这里会以 ACL 错误收尾（台账；不是代码问题）。
这里全部拿仓库里现成的文件当样本，跑完不留任何临时文件、不占端口、不碰托盘。
"""

from __future__ import annotations

import re
from pathlib import Path

import main
import ui_routes
import unblock
from config import parse_config

TESTS_DIR = Path(__file__).resolve().parent
# 这两个样本只用于「存在 / 不存在」的判断，不会被改写：
# 一个真实的 config.json 夹具（存在），一个父目录都不存在的同名路径（不存在）。
EXISTING_FILE = TESTS_DIR / "fixtures" / "config.json"
MISSING_FILE = TESTS_DIR / "fixtures" / "missing" / "config.json"
WEB_DIR = ui_routes.WEB_DIR


# ---------- ① 首启判定：只看 config.json 是否存在 ----------

def test_first_run_only_depends_on_config_existence():
    assert main.is_first_run(MISSING_FILE) is True
    assert main.is_first_run(EXISTING_FILE) is False
    # 重复调用结果一致（纯函数，不缓存、不写文件）
    assert main.is_first_run(MISSING_FILE) is True


def test_should_auto_open_console():
    # 没有 config.json：首次运行，自动打开（而且是教程页）
    assert main.should_auto_open_console(MISSING_FILE) is True
    # 已有 config.json：不再自动弹浏览器，等托盘点击
    assert main.should_auto_open_console(EXISTING_FILE) is False
    # 开机自启（--silent）：永远不弹
    assert main.should_auto_open_console(MISSING_FILE, silent=True) is False
    assert main.should_auto_open_console(EXISTING_FILE, silent=True) is False


def test_starter_config_is_valid_and_has_no_new_fields():
    """首次运行补的起始配置必须能被 config.py 原样接受，且字段集合不变。"""
    raw = main.build_starter_config()
    assert set(raw) == {"token", "port", "pcName", "logLevel", "debug", "collectors"}
    assert re.fullmatch(r"[0-9a-f]{32}", raw["token"]), "token 应是 32 位小写十六进制"
    config = parse_config(raw)
    assert config.port == 8765
    assert config.token == raw["token"]


# ---------- ② 自解锁：不存在时跳过、幂等、不抛 ----------

def test_unblock_self_missing_target_is_skipped():
    result = unblock.unblock_self(MISSING_FILE)
    assert result.removed == 0
    assert result.failed == 0
    assert result.skipped == 1
    # 启动日志要的就是这一句
    assert result.summary() == "解除锁定：0 个文件 / 跳过 1 个"


def test_unblock_self_is_idempotent_without_mark():
    # 普通文件本来就没有 Zone.Identifier：删除失败被当成「跳过」，不报错、不抛
    first = unblock.unblock_self(EXISTING_FILE, scan_directory=False)
    second = unblock.unblock_self(EXISTING_FILE, scan_directory=False)
    assert first == second
    assert first.removed == 0
    assert first.failed == 0
    assert first.skipped == 1


def test_unblock_self_never_raises_on_bad_target():
    # 非法路径也只能返回结果，不许把异常抛给启动流程
    result = unblock.unblock_self("Z:\\90e\\不存在的路径\\x.exe")
    assert isinstance(result, unblock.UnblockResult)
    assert result.removed == 0


# ---------- ③ 教程页：文件存在 + 能过后缀白名单 ----------

def test_onboarding_files_exist_and_pass_static_whitelist():
    for name in ("onboarding.html", "onboarding.css", "onboarding.js"):
        path = WEB_DIR / name
        assert path.is_file(), "缺少教程页文件：{}".format(name)
        # 与 /ui/{file} 的后缀白名单逐字核对：不合法就会 403
        assert ui_routes.check_static_name(name) == name


def test_onboarding_page_covers_full_flow_and_smartscreen():
    html = (WEB_DIR / "onboarding.html").read_text(encoding="utf-8")
    assert "/ui/tokens.css" in html
    assert "/ui/onboarding.css" in html
    assert "/ui/onboarding.js" in html
    # 全流程四步的关键词：端口/token、二维码、手机扫码、在线
    for keyword in ("token", "显示二维码", "扫码导入", "在线"):
        assert keyword in html, keyword
    # SmartScreen 那一次怎么点，必须写清楚
    assert "更多信息" in html
    assert "仍要运行" in html
    assert "Zone.Identifier" in html
    # 底部进入控制台的按钮
    assert "我已看懂，进入控制台" in html


def test_onboarding_css_uses_only_token_variables():
    css = (WEB_DIR / "onboarding.css").read_text(encoding="utf-8")
    assert "var(--" in css
    # 硬性要求 2：不许重复定义色值（十六进制一个都不许有）
    assert re.search(r"#[0-9A-Fa-f]{3,8}\b", css) is None
    assert "rgba(" not in css
    assert "linear-gradient(" not in css


def test_index_html_has_first_run_redirect_and_elevate_entry():
    html = (WEB_DIR / "index.html").read_text(encoding="utf-8")
    assert "firstRun" in html
    assert "/ui/onboarding.html" in html
    assert "canSubscribe1074" in html
    assert "/api/elevate" in html
    # 人工拍板（2026-11-19）：控制台页脚留「首次配置教程」入口；提示条可点「×」本次启动不再显示
    assert "首次配置教程" in html
    assert "elevate-dismiss" in html
