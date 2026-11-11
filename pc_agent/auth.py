"""Bearer 鉴权（PLAN §6.2）。

- HTTP 与 WS 共用同一套判定：``Authorization: Bearer <token>``；
- 失败一律 401 + ``{"error":"unauthorized"}``；
- PC 端 ``token`` 为空串时不校验（仅限局域网调试，启动时打 WARN）。
"""

from __future__ import annotations

from aiohttp import web

AUTH_HEADER = "Authorization"
UNAUTHORIZED_BODY = {"error": "unauthorized"}


def extract_bearer(headers: "web.Headers | dict[str, str]") -> str | None:
    """取出 Bearer token；缺失、格式错、非 Bearer 方案都返回 None。"""
    raw = headers.get(AUTH_HEADER) or ""
    raw = raw.strip()
    if not raw:
        return None
    scheme, _, token = raw.partition(" ")
    if scheme.lower() != "bearer":
        return None
    return token.strip()


def is_authorized(headers: "web.Headers | dict[str, str]", token: str) -> bool:
    if not token:
        return True
    return extract_bearer(headers) == token


def unauthorized() -> web.Response:
    return web.json_response(UNAUTHORIZED_BODY, status=401)
