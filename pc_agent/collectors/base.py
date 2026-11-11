"""采集器抽象（T1.5）。

新增数据源 = 新增一个 Collector 子类，由 main.py 注册；未启用的采集器不得产生任何帧。
"""

from __future__ import annotations

import abc
from typing import Any


class Collector(abc.ABC):
    """性能数据采集器基类。"""

    name: str = "collector"
    enabled: bool = False

    @abc.abstractmethod
    async def collect(self) -> dict[str, Any]:
        """返回一次采样结果（字段见设计书 §5.5）；未启用的实现应返回空字典。"""
        raise NotImplementedError

    async def close(self) -> None:
        """释放资源；默认无操作。"""
        return None
