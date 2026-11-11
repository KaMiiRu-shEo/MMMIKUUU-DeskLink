"""MSI Afterburner Remote Server 采集器（T1.5 / T8.2，首版默认关闭）。

启用条件（缺一不可，见 FEASIBILITY C-2 / F-18）：
1. Afterburner 设置里开启 *Remote Server*，端口默认 **82**（不是 8765）；
2. 用户名固定 ``MSIAfterburner``，密码在 Remote Server 页生成；
3. ``http://<pc>:82/mahm`` 返回 XML，且 XML 里的条目是
   ``<HardwareMonitorEntry>``，**子字段是驼峰小写** ``srcName`` / ``srcUnits`` / ``data``；
   按 ``<SrcName>`` 解析会全部为空 —— 这是设计书原文没写、实测踩到的坑；
4. 响应**没有** ``Content-Type``，必须按文本解析，不能信 headers。

未启用（默认）时：``enabled = False``，``collect()`` 直接返回 ``{}``，
不上报任何 ``perf`` 帧，启动日志打印「跳过」。

字段映射（设计书 §5.5）示例：
    CPU usage        -> cpu_usage      (%)
    CPU temperature  -> cpu_temp       (°C)
    GPU usage        -> gpu_usage      (%)
    GPU temperature  -> gpu_temp       (°C)
    Memory usage     -> mem_used       (MB)
    RAM usage        -> mem_used
    Fan speed        -> fan_cpu        (rpm)
按 ``srcName`` 精确匹配，不按出现顺序取索引（条目顺序随用户勾选项变化）。
"""

from __future__ import annotations

import logging
import xml.etree.ElementTree as ET
from typing import Any

import aiohttp

from collectors.base import Collector

log = logging.getLogger(__name__)

# srcName（原样小写驼峰） -> 设计书 §5.5 字段名
FIELD_MAP: dict[str, str] = {
    "CPU usage": "cpu_usage",
    "CPU temperature": "cpu_temp",
    "GPU usage": "gpu_usage",
    "GPU temperature": "gpu_temp",
    "RAM usage": "mem_total",
    "Memory usage": "mem_used",
    "Fan speed": "fan_cpu",
    "Fan tachometer": "fan_cpu",
}


class AfterburnerCollector(Collector):
    name = "afterburner"

    def __init__(self, config: Any = None) -> None:
        # 首版固定关闭；T8 只要求骨架可编译、默认不发帧
        self.enabled = False
        self._config = config
        self._session: aiohttp.ClientSession | None = None

    async def collect(self) -> dict[str, Any]:
        if not self.enabled:
            return {}
        cfg = self._config
        if cfg is None:
            return {}
        try:
            if self._session is None or self._session.closed:
                timeout = aiohttp.ClientTimeout(total=3)
                self._session = aiohttp.ClientSession(timeout=timeout)
            url = f"http://{cfg.host}:{cfg.port}/mahm"
            auth = aiohttp.BasicAuth(cfg.username, cfg.password) if cfg.password else None
            async with self._session.get(url, auth=auth) as resp:
                if resp.status != 200:
                    log.warning("Afterburner 返回 HTTP %s，跳过本次采样", resp.status)
                    return {}
                text = await resp.text(errors="ignore")
            return self.parse_metrics(text)
        except Exception as exc:  # noqa: BLE001 - 采集失败不得影响主服务
            log.warning("Afterburner 采样失败：%s", exc)
            return {}

    @staticmethod
    def parse_metrics(xml_text: str) -> dict[str, Any]:
        """把 /mahm 的 XML 解析成设计书 §5.5 的指标字典；解析不了就返回空字典。"""
        try:
            root = ET.fromstring(xml_text)
        except ET.ParseError as exc:
            log.warning("Afterburner XML 解析失败：%s", exc)
            return {}

        metrics: dict[str, Any] = {}
        for entry in root.iter():
            if entry.tag.rsplit("}", 1)[-1] != "HardwareMonitorEntry":
                continue
            fields = {child.tag.rsplit("}", 1)[-1]: (child.text or "").strip() for child in entry}
            src_name = fields.get("srcName", "")
            if not src_name:
                continue
            mapped = FIELD_MAP.get(src_name)
            if not mapped:
                continue
            value = _to_number(fields.get("data", ""))
            if value is not None:
                metrics[mapped] = value
        return metrics

    async def close(self) -> None:
        if self._session is not None and not self._session.closed:
            await self._session.close()


def _to_number(text: str) -> float | int | None:
    text = text.strip()
    if not text:
        return None
    try:
        number = float(text)
    except ValueError:
        return None
    return int(number) if number.is_integer() else round(number, 2)
