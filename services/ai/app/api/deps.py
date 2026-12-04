"""HTTP 层共用的依赖：从 app.state 取配置和 AICore，并做内部令牌校验。"""
from __future__ import annotations

from typing import Annotated

from fastapi import Header, HTTPException, Request, status

from app.core.runner import AICore
from app.settings import Settings


def get_core(request: Request) -> AICore:
    return request.app.state.core


def get_app_settings(request: Request) -> Settings:
    return request.app.state.settings


async def verify_token(
    request: Request,
    x_internal_token: Annotated[str | None, Header()] = None,
) -> None:
    """内部令牌为空时不校验（仅限本机开发）；否则请求头必须一致。"""
    expected = get_app_settings(request).ai_internal_token
    if expected and x_internal_token != expected:
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail={"code": "unauthorized", "message": "内部令牌无效"},
        )
