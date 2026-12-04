"""对 Java 业务后端暴露的内部接口：场景列表、三个场景接口、流式对话。"""
from __future__ import annotations

import json
from collections.abc import AsyncIterator
from functools import cache
from typing import Annotated, Any, cast

from fastapi import APIRouter, Depends, Request
from fastapi.responses import JSONResponse, StreamingResponse
from pydantic import BaseModel

from app.api.deps import get_core, verify_token
from app.core.log import get_logger, get_request_id, new_request_id
from app.core.runner import AICore
from app.scenarios import (
    request_model,
    result_model,
    run_scenario,
    scenario_names,
    scenario_title,
    stream_scenario,
)
from app.schemas.chat import CoachChatRequest, CoachChatResult
from app.schemas.common import ApiError, Envelope
from app.schemas.equipment import EquipmentRequest, EquipmentResult
from app.schemas.extraction import ExtractionRequest, TrainingLogResult

log = get_logger(__name__)

PREFIX = "/internal/v1/ai"
# no-cache 防止代理缓存流式响应；X-Accel-Buffering 关掉 Nginx 缓冲，否则客户端收不到逐字输出
SSE_HEADERS = {"Cache-Control": "no-cache", "X-Accel-Buffering": "no"}

# 所有 /internal/v1/ai 接口都要内部令牌（令牌配置为空时不校验，见 deps.verify_token）
router = APIRouter(prefix=PREFIX, dependencies=[Depends(verify_token)])
Core = Annotated[AICore, Depends(get_core)]


class ErrorResponse(BaseModel):
    """统一错误格式。"""

    error: ApiError


ERROR_RESPONSES: dict[int | str, dict[str, Any]] = {
    401: {"model": ErrorResponse, "description": "缺少内部令牌或令牌不匹配（code=unauthorized）"},
    422: {"model": ErrorResponse, "description": "请求参数不合法（code=validation_error）"},
    502: {"model": ErrorResponse, "description": "模型调用失败（code=llm_error）"},
}
STREAM_RESPONSES: dict[int | str, dict[str, Any]] = {
    200: {
        "description": "SSE 事件流：start → 若干 delta → meta；输出开始后出错以 error 事件结束",
        "content": {"text/event-stream": {"schema": {"type": "object"}}},
    },
    **ERROR_RESPONSES,
}


def error_response(
    status_code: int, code: str, message: str, request_id: str | None
) -> JSONResponse:
    body = ErrorResponse(error=ApiError(code=code, message=message, request_id=request_id))
    headers = {"X-Request-Id": request_id} if request_id else None
    return JSONResponse(body.model_dump(), status_code=status_code, headers=headers)


def validation_message(exc: Any) -> str:
    """把 FastAPI / Pydantic 的校验错误汇总成一句可读的话。"""
    sources = ("body", "query", "path", "header")
    parts = []
    for item in exc.errors():
        # 去掉 body / query 这类来源前缀，只留字段路径
        location = ".".join(str(p) for p in item.get("loc", ()) if p not in sources)
        parts.append(f"{location or '请求体'}: {item.get('msg')}")
    return "参数校验失败：" + "；".join(parts)


def request_id_of(request: Request) -> str:
    """RequestIdMiddleware 写进 request.state 的 request_id；没经过中间件时兜底生成一个。"""
    return getattr(request.state, "request_id", None) or new_request_id()


def sse_frame(event: dict[str, Any]) -> str:
    # json.dumps 会把文本里的换行转义成 \n，一个事件一定是单行，可以用空行分帧
    return "data: " + json.dumps(event, ensure_ascii=False) + "\n\n"


@cache
def _json_schema(model: type[BaseModel]) -> dict[str, Any]:
    return model.model_json_schema()


@router.get(
    "/scenarios",
    summary="场景列表",
    description="返回每个场景的中文名，以及请求和结果的 JSON Schema。",
    responses={401: ERROR_RESPONSES[401]},
)
def list_scenarios() -> dict[str, list[dict[str, Any]]]:
    return {
        "scenarios": [
            {
                "name": name,
                "title": scenario_title(name),
                "request_schema": _json_schema(request_model(name)),
                "result_schema": _json_schema(result_model(name)),
            }
            for name in scenario_names()
        ]
    }


@router.post(
    "/training-extraction",
    summary="训练记录抽取",
    description=(
        "把自然语言的训练记录转成结构化数据：模型负责读懂原话，"
        "代码完成单位换算、日期解析和动作名称归一化。"
    ),
    response_model=Envelope[TrainingLogResult],
    responses=ERROR_RESPONSES,
)
async def training_extraction(
    payload: ExtractionRequest, request: Request, core: Core
) -> Envelope[TrainingLogResult]:
    result, meta = await run_scenario(
        "training_extraction", core, payload.model_dump(), request_id=request_id_of(request)
    )
    return Envelope[TrainingLogResult](data=cast(TrainingLogResult, result), meta=meta)


@router.post(
    "/equipment-recognition",
    summary="器械识别",
    description="识别健身房器械照片并给出知识库里的使用资料；带用户档案时补充个性化提示和伤病提醒。",
    response_model=Envelope[EquipmentResult],
    responses=ERROR_RESPONSES,
)
async def equipment_recognition(
    payload: EquipmentRequest, request: Request, core: Core
) -> Envelope[EquipmentResult]:
    result, meta = await run_scenario(
        "equipment_recognition", core, payload.model_dump(), request_id=request_id_of(request)
    )
    return Envelope[EquipmentResult](data=cast(EquipmentResult, result), meta=meta)


@router.post(
    "/coach-chat",
    summary="私教对话（非流式）",
    description="结合用户档案和对话摘要生成回复，并返回安全标记、免责声明和可能更新的对话摘要。",
    response_model=Envelope[CoachChatResult],
    responses=ERROR_RESPONSES,
)
async def coach_chat(
    payload: CoachChatRequest, request: Request, core: Core
) -> Envelope[CoachChatResult]:
    result, meta = await run_scenario(
        "coach_chat", core, payload.model_dump(), request_id=request_id_of(request)
    )
    return Envelope[CoachChatResult](data=cast(CoachChatResult, result), meta=meta)


async def _sse_stream(
    first: dict[str, Any] | None, events: AsyncIterator[dict[str, Any]]
) -> AsyncIterator[str]:
    if first is not None:
        yield sse_frame(first)
    try:
        async for event in events:
            yield sse_frame(event)
    except Exception:
        # 响应头已经发出，没法再改状态码，只能用 error 事件收尾
        log.exception("流式对话异常 request_id=%s", get_request_id())
        yield sse_frame({"type": "error", "code": "internal_error", "message": "服务内部错误"})


@router.post(
    "/coach-chat/stream",
    summary="私教对话（流式）",
    description="SSE 事件流：start → 若干 delta → meta；输出开始后出错以 error 事件结束。",
    response_class=StreamingResponse,
    responses=STREAM_RESPONSES,
)
async def coach_chat_stream(
    payload: CoachChatRequest, request: Request, core: Core
) -> StreamingResponse:
    request_id = request_id_of(request)
    events = stream_scenario("coach_chat", core, payload.model_dump(), request_id=request_id)
    try:
        # 先取出第一个事件再开始输出：参数问题（比如最后一条不是 user）要按普通 HTTP 错误返回
        first = await anext(events)
    except StopAsyncIteration:
        first = None
    except BaseException:
        await events.aclose()
        raise
    return StreamingResponse(
        _sse_stream(first, events), media_type="text/event-stream", headers=SSE_HEADERS
    )
