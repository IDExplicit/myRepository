"""调试台：由 AI 服务自己托管的开发工具页，用来快速迭代 Prompt、对比模型效果。

仅供开发调试，不对公网暴露。这里的接口只做“转发 + 兜底”：场景执行交给 app.scenarios，
出错时转成带 error 字段的 JSON 或 SSE 的 error 事件，不让 500 堆栈直接吐到页面上。
"""
from __future__ import annotations

import json
from collections.abc import AsyncIterator, Callable
from pathlib import Path
from typing import Annotated, Any

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response, status
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from pydantic import ValidationError

from app.api.deps import get_app_settings, get_core
from app.core.call_log import CallLog
from app.core.llm import LLMError
from app.core.log import get_logger, new_request_id
from app.core.runner import AICore, describe_validation_error
from app.prompts.registry import CURRENT
from app.schemas.chat import CoachChatRequest
from app.settings import Settings

log = get_logger(__name__)

STATIC_DIR = Path(__file__).with_name("static")
INDEX_FILE = STATIC_DIR / "index.html"
SAMPLE_CONTEXT_FILE = Path(__file__).parents[1] / "context" / "fixtures" / "sample_user.json"
# 页面从 index.html 拆出来的脚本和样式。只放行这几个文件名，不把整个目录暴露出去；
# MIME 类型写死，因为 Windows 注册表可能把 .js 登记成 text/plain，浏览器会拒绝执行
STATIC_FILES = {"app.js": "text/javascript", "style.css": "text/css"}

# 调试台能单独运行的场景，与 app.scenarios 里的场景名一致
RUNNABLE_SCENARIOS = ("training_extraction", "equipment_recognition", "coach_chat")
CHAT_SCENARIO = "coach_chat"

CoreDep = Annotated[AICore, Depends(get_core)]
SettingsDep = Annotated[Settings, Depends(get_app_settings)]
RecentLimit = Annotated[int, Query(ge=1, le=1000)]
StatsDays = Annotated[int, Query(ge=1, le=3650)]

router = APIRouter(prefix="/playground")


class _InvalidBody(Exception):
    """请求体本身不合法（不是 JSON、不是对象、model 类型不对），在进入场景之前就能确定。"""


def _error_response(
    status_code: int, code: str, message: str, request_id: str | None = None
) -> JSONResponse:
    error: dict[str, Any] = {"code": code, "message": message}
    if request_id:
        error["request_id"] = request_id
    return JSONResponse(
        status_code=status_code,
        content={"error": error},
        headers={"X-Request-Id": request_id or "-"},
    )


async def _read_json_object(request: Request) -> dict[str, Any]:
    try:
        payload = await request.json()
    except ValueError:  # JSONDecodeError / UnicodeDecodeError 都是 ValueError
        raise _InvalidBody("请求体不是合法的 JSON") from None
    if not isinstance(payload, dict):
        raise _InvalidBody("请求体必须是 JSON 对象")
    return payload


def _take_model_override(payload: dict[str, Any]) -> str | None:
    """取出并移除顶层的 model：它是调试台的覆盖入口，统一转成 model_override 传给场景，
    三个场景的覆盖方式才一致。器械场景的 personalize_model 是场景自己的字段，原样保留。"""
    model = payload.pop("model", None)
    if model is None or (isinstance(model, str) and not model.strip()):
        return None
    if not isinstance(model, str):
        raise _InvalidBody("model 必须是字符串")
    return model.strip()


def _describe_exception(exc: Exception) -> tuple[str, str]:
    """把场景抛出的异常转成 (code, message)。"""
    if isinstance(exc, LLMError):
        return "llm_error", str(exc)
    if isinstance(exc, ValidationError):
        return "validation_error", describe_validation_error(exc)
    # 带上异常类型名：KeyError 的 str() 只有一对引号，单看消息看不出是什么问题
    return "scenario_error", f"{type(exc).__name__}: {exc}"


def _sse_frame(event: dict[str, Any]) -> bytes:
    # json.dumps 会把文本里的换行转义成字面量 \n，所以一个事件一定是单行，可以安全地用空行分帧
    return f"data: {json.dumps(event, ensure_ascii=False)}\n\n".encode()


def _query_log(core: AICore, query: Callable[[CallLog], list[dict]]) -> list[dict]:
    """调用日志只是调试辅助：没配置或读不了都返回空列表，不能让页面报 500。"""
    if core.call_log is None:
        return []
    try:
        return query(core.call_log)
    except Exception as exc:  # noqa: BLE001 日志库损坏、磁盘问题等都只降级为空列表
        log.warning("读取调用日志失败: %s", exc)
        return []


@router.get("", response_class=FileResponse)
def get_index() -> FileResponse:
    # 每次请求都重新读文件：改完页面刷新即可，不用重启服务
    return FileResponse(INDEX_FILE, media_type="text/html", headers={"Cache-Control": "no-cache"})


@router.get("/static/{filename}", include_in_schema=False)
def get_static_file(filename: str) -> FileResponse:
    media_type = STATIC_FILES.get(filename)
    if media_type is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Not Found")
    return FileResponse(
        STATIC_DIR / filename, media_type=media_type, headers={"Cache-Control": "no-cache"}
    )


@router.get("/api/config")
async def get_config(settings: SettingsDep, core: CoreDep) -> JSONResponse:
    # effective_provider 已经包含“没配 Key 就退回 mock”的规则，以它为准判断页面是不是离线模式
    provider = settings.effective_provider
    return JSONResponse(
        content={
            "provider": provider,
            "mock": provider == "mock",
            "has_key": settings.has_api_key,
            "base_url": settings.zhipu_base_url,
            "models": core.routing.catalog(),
            "tiers": core.routing.tiers,
            "scenarios": core.routing.scenarios,
            "prompt_versions": dict(CURRENT),
        }
    )


@router.get("/api/sample-context")
def get_sample_context() -> JSONResponse:
    return JSONResponse(content=json.loads(SAMPLE_CONTEXT_FILE.read_text(encoding="utf-8")))


@router.get("/api/recent-calls")
def get_recent_calls(core: CoreDep, limit: RecentLimit = 50) -> JSONResponse:
    calls = _query_log(core, lambda call_log: call_log.recent(limit=limit))
    return JSONResponse(content={"calls": calls})


@router.get("/api/stats")
def get_stats(core: CoreDep, days: StatsDays = 30) -> JSONResponse:
    stats = _query_log(core, lambda call_log: call_log.stats(days=days))
    return JSONResponse(content={"stats": stats})


@router.post("/api/run/{scenario}")
async def run_scenario_endpoint(scenario: str, request: Request, core: CoreDep) -> Response:
    request_id = new_request_id()
    if scenario not in RUNNABLE_SCENARIOS:
        return _error_response(404, "unknown_scenario", f"未知的调试台场景：{scenario}", request_id)
    try:
        payload = await _read_json_object(request)
        model_override = _take_model_override(payload)
    except _InvalidBody as exc:
        return _error_response(422, "validation_error", str(exc), request_id)

    try:
        # 场景包由其他同事并行实现，可能还不可用；在这里才导入，保证调试台自身始终可导入、可单测
        from app.scenarios import run_scenario

        result, meta = await run_scenario(
            scenario, core, payload, request_id=request_id, model_override=model_override
        )
    except ValidationError as exc:
        return _error_response(422, "validation_error", describe_validation_error(exc), request_id)
    except Exception as exc:  # 场景包导入失败、模型调用失败等都算在场景这一侧，不能让 500 堆栈直接吐到页面上
        code, message = _describe_exception(exc)
        log.exception("调试台场景执行失败 request_id=%s scenario=%s", request_id, scenario)
        return _error_response(502, code, message, request_id)

    content = {"data": result.model_dump(mode="json"), "meta": meta.model_dump(mode="json")}
    return JSONResponse(content=content, headers={"X-Request-Id": request_id})


async def _sse_events(
    stream_scenario: Callable[..., AsyncIterator[dict[str, Any]]],
    core: AICore,
    payload: dict[str, Any],
    request_id: str,
    model_override: str | None,
) -> AsyncIterator[bytes]:
    # 走到这里响应头已经发出去了，没法再改状态码，只能用 error 事件把错误告诉页面
    try:
        async for event in stream_scenario(
            CHAT_SCENARIO, core, payload, request_id=request_id, model_override=model_override
        ):
            yield _sse_frame(event)
    except Exception as exc:
        code, message = _describe_exception(exc)
        log.exception("调试台流式对话失败 request_id=%s", request_id)
        yield _sse_frame({"type": "error", "code": code, "message": message})


@router.post("/api/coach-chat/stream")
async def coach_chat_stream_endpoint(request: Request, core: CoreDep) -> Response:
    request_id = new_request_id()
    try:
        payload = await _read_json_object(request)
        model_override = _take_model_override(payload)
        # 流一旦开始输出就无法再改状态码，所以请求体要先于输出校验，不合法时照常返回 422
        CoachChatRequest.model_validate(payload)
    except (_InvalidBody, ValidationError) as exc:
        message = str(exc) if isinstance(exc, _InvalidBody) else describe_validation_error(exc)
        return _error_response(422, "validation_error", message, request_id)

    try:
        # 同 run：场景包可能还不可用，只在处理函数内部导入
        from app.scenarios import stream_scenario
    except Exception as exc:
        code, message = _describe_exception(exc)
        log.exception("调试台无法加载场景包 request_id=%s", request_id)
        return _error_response(502, code, message, request_id)

    return StreamingResponse(
        _sse_events(stream_scenario, core, payload, request_id, model_override),
        media_type="text/event-stream",
        # no-cache 防止代理缓存；X-Accel-Buffering 关掉 Nginx 缓冲，否则页面收不到逐字输出
        headers={
            "Cache-Control": "no-cache",
            "X-Accel-Buffering": "no",
            "X-Request-Id": request_id,
        },
    )
