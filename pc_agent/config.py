"""配置加载与校验（T1.1）。

配置来源优先级：--config 指定路径 > 环境变量 DESKLINK_CONFIG > 脚本同目录 config.json。

校验规则（PLAN §6.2）：
- ``token`` 字段缺失 -> 启动失败（明确提示，防裸奔）；
- ``token`` 存在但为空串 -> 允许启动，但由调用方打 WARN（仅限局域网调试）；
- ``port`` 必须是 1..65535 的整数，否则启动失败；
- 其余字段有默认值，未知键只告警不失败（向前兼容）。
"""

from __future__ import annotations

import json
import os
import socket
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

AGENT_VERSION = "1.0"
DEFAULT_PORT = 8765
DEFAULT_CONFIG_NAME = "config.json"
CONFIG_ENV_VAR = "DESKLINK_CONFIG"
VALID_LOG_LEVELS = ("DEBUG", "INFO", "WARNING", "WARN", "ERROR", "CRITICAL")


class ConfigError(Exception):
    """配置缺失或非法。消息直接面向用户，不做二次包装。"""


@dataclass(frozen=True)
class DebugConfig:
    enabled: bool = False
    mock_perf_interval_ms: int = 1500


@dataclass(frozen=True)
class AfterburnerConfig:
    enabled: bool = False
    host: str = "127.0.0.1"
    port: int = 82
    username: str = "MSIAfterburner"
    password: str = ""


@dataclass(frozen=True)
class AgentConfig:
    token: str = ""
    port: int = DEFAULT_PORT
    pc_name: str = ""
    log_level: str = "INFO"
    debug: DebugConfig = field(default_factory=DebugConfig)
    afterburner: AfterburnerConfig = field(default_factory=AfterburnerConfig)
    source: Path | None = None

    @property
    def effective_pc_name(self) -> str:
        return self.pc_name or socket.gethostname()


def default_config_path() -> Path:
    """config.json 的默认位置（任务 31）。

    - **打包成 exe 后**：exe 同目录（`Path(sys.executable).parent`）。
      PyInstaller 的 onefile 会把所有文件解到一个临时目录（`sys._MEIPASS`），
      每次启动路径都不一样、退出就删，配置写进去等于没写——用户改完重启就丢。
    - **源码运行时**：仍是 pc_agent 同目录（原行为不变）。

    判断依据是 `sys.frozen`（PyInstaller 起的进程里为 True），不是 `__file__`。
    """
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().with_name(DEFAULT_CONFIG_NAME)
    return Path(__file__).resolve().with_name(DEFAULT_CONFIG_NAME)


def resolve_config_path(cli_path: str | None) -> Path:
    """按优先级解析配置文件路径。显式指定的路径不存在时由 load_config 报错。"""
    if cli_path:
        return Path(cli_path).expanduser()
    env_path = os.environ.get(CONFIG_ENV_VAR)
    if env_path:
        return Path(env_path).expanduser()
    return default_config_path()


def _require_mapping(value: Any, where: str) -> dict[str, Any]:
    if value is None:
        return {}
    if not isinstance(value, dict):
        raise ConfigError(f"{where} 必须是 JSON 对象，当前是 {type(value).__name__}")
    return value


def _get_bool(raw: dict[str, Any], key: str, default: bool, where: str) -> bool:
    if key not in raw:
        return default
    value = raw[key]
    if not isinstance(value, bool):
        raise ConfigError(f"{where}.{key} 必须是 true/false，当前是 {value!r}")
    return value


def _get_int(raw: dict[str, Any], key: str, default: int, where: str, low: int, high: int) -> int:
    if key not in raw:
        return default
    value = raw[key]
    if isinstance(value, bool) or not isinstance(value, int):
        raise ConfigError(f"{where}.{key} 必须是整数，当前是 {value!r}")
    if not low <= value <= high:
        raise ConfigError(f"{where}.{key} 必须在 {low}..{high} 之间，当前是 {value}")
    return value


def _get_str(raw: dict[str, Any], key: str, default: str, where: str) -> str:
    if key not in raw:
        return default
    value = raw[key]
    if not isinstance(value, str):
        raise ConfigError(f"{where}.{key} 必须是字符串，当前是 {value!r}")
    return value


def parse_config(raw: Any, *, source: Path | None = None) -> AgentConfig:
    """把已解析的 JSON 对象转成 AgentConfig；所有校验失败都抛 ConfigError。"""
    root = _require_mapping(raw, "配置根")
    if "token" not in root:
        raise ConfigError(
            "配置缺少必填字段 token：请在 config.json 里填入手机与电脑共享的随机字符串"
            "（参考 config.example.json）。"
        )
    token = _get_str(root, "token", "", "配置根")
    port = _get_int(root, "port", DEFAULT_PORT, "配置根", 1, 65535)
    pc_name = _get_str(root, "pcName", "", "配置根").strip()
    log_level = _get_str(root, "logLevel", "INFO", "配置根").upper()
    if log_level not in VALID_LOG_LEVELS:
        raise ConfigError(f"logLevel 必须是 {', '.join(VALID_LOG_LEVELS)} 之一，当前是 {log_level!r}")

    debug_raw = _require_mapping(root.get("debug"), "debug")
    debug = DebugConfig(
        enabled=_get_bool(debug_raw, "enabled", False, "debug"),
        mock_perf_interval_ms=_get_int(debug_raw, "mockPerfIntervalMs", 1500, "debug", 100, 60000),
    )

    collectors_raw = _require_mapping(root.get("collectors"), "collectors")
    ab_raw = _require_mapping(collectors_raw.get("afterburner"), "collectors.afterburner")
    afterburner = AfterburnerConfig(
        enabled=_get_bool(ab_raw, "enabled", False, "collectors.afterburner"),
        host=_get_str(ab_raw, "host", "127.0.0.1", "collectors.afterburner"),
        port=_get_int(ab_raw, "port", 82, "collectors.afterburner", 1, 65535),
        username=_get_str(ab_raw, "username", "MSIAfterburner", "collectors.afterburner"),
        password=_get_str(ab_raw, "password", "", "collectors.afterburner"),
    )

    return AgentConfig(
        token=token,
        port=port,
        pc_name=pc_name,
        log_level=log_level,
        debug=debug,
        afterburner=afterburner,
        source=source,
    )


def load_config(path: str | Path | None = None) -> AgentConfig:
    """读取并校验配置文件。路径缺失、JSON 损坏、字段非法都抛 ConfigError。"""
    config_path = Path(path) if path is not None else resolve_config_path(None)
    if not config_path.exists():
        raise ConfigError(
            f"找不到配置文件：{config_path}\n"
            f"请复制 config.example.json 为 config.json 并填入 token。"
        )
    try:
        text = config_path.read_text(encoding="utf-8-sig")
    except OSError as exc:
        raise ConfigError(f"读取配置文件失败：{config_path}（{exc}）") from exc
    try:
        raw = json.loads(text)
    except json.JSONDecodeError as exc:
        raise ConfigError(f"配置文件不是合法 JSON：{config_path} 第 {exc.lineno} 行第 {exc.colno} 列（{exc.msg}）") from exc
    return parse_config(raw, source=config_path)
