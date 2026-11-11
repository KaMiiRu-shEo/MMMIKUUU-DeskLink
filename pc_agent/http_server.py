"""HTTP 路由模块（T1.2）。与 ws_server 共用同一 Application / 同一端口（F-01）。

``GET /status`` -> ``{"state": "on"|"off", "agentVersion": "1.0"}``
错误/缺失 token -> 401 ``{"error":"unauthorized"}``
"""

from __future__ import annotations

import logging
from typing import Any

from aiohttp import web

from auth import is_authorized, unauthorized

log = logging.getLogger(__name__)


async def status(request: web.Request, *, hub: Any, token: str) -> web.Response:
    if not is_authorized(request.headers, token):
        log.warning("HTTP /status 鉴权失败（remote=%s）", request.remote)
        return unauthorized()
    return web.json_response({"state": hub.power_state, "agentVersion": hub.agent_version})
