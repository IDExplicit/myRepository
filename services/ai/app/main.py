"""FastAPI 入口：应用工厂、生命周期、请求 ID、统一错误格式。

启动：uvicorn app.main:app。测试里用 create_app(settings=..., core=...) 注入 mock 的 core 和临时配置。
"""
from __future__ import annotations

import os
import re
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from importlib.metadata import PackageNotFoundError, version
from typing import Any

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import HTMLResponse, JSONResponse
from pydantic import ValidationError
from starlette.datastructures import Headers, MutableHeaders
from starlette.exceptions import HTTPException
from starlette.types import ASGIApp, Message, Receive, Scope, Send

from app.api.deps import get_core
from app.api.routes import PREFIX, error_response, request_id_of, router, validation_message
from app.core.call_log import CallLog
from app.core.llm import LLMError, build_client
from app.core.log import configure_logging, get_logger, new_request_id, set_request_id
from app.core.routing import RoutingConfig
from app.core.runner import AICore, describe_validation_error
from app.knowledge import get_equipment_kb, get_exercise_kb
from app.settings import Settings, get_settings

log = get_logger(__name__)

# 合法的请求 ID：字母数字和 . _ : -，最长 64；不合规矩的请求头直接忽略并重新生成
_REQUEST_ID_RE = re.compile(r"^[A-Za-z0-9._:-]{1,64}$")
_STATUS_CODES = {404: "not_found", 405: "method_not_allowed", 413: "payload_too_large"}
TOKEN_SCHEME = "internal_token"

_DOCS_HTML = """<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8">
  <title>AI 服务接口文档</title>
  <link rel="stylesheet" href="https://cdn.jsdelivr.net/npm/swagger-ui-dist@5/swagger-ui.css">
</head>
<body>
  <div id="swagger-ui"></div>
  <script src="https://cdn.jsdelivr.net/npm/swagger-ui-dist@5/swagger-ui-bundle.js"></script>
  <script>
    window.onload = () => SwaggerUIBundle({
      url: "/internal/openapi.json",
      dom_id: "#swagger-ui",
      persistAuthorization: true,
    });
  </script>
</body>
</html>"""


def _version() -> str:
    try:
        return version("ai-fit-coach-ai")
    except PackageNotFoundError:
        return "0.1.0"


APP_VERSION = _version()


class RequestIdMiddleware:
    """给每个请求分配 request_id：优先用请求头 X-Request-Id，否则生成；并写回响应头。

    用纯 ASGI 中间件而不是 BaseHTTPMiddleware：SSE 响应不需要再多一层任务组和消息转发。
    """

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return
        incoming = Headers(scope=scope).get("x-request-id", "")
        request_id = incoming if _REQUEST_ID_RE.match(incoming) else new_request_id()
        # 日志前缀跟着这个请求走，一次执行里的模型调用都能串起来
        set_request_id(request_id)
        scope.setdefault("state", {})["request_id"] = request_id

        async def send_with_id(message: Message) -> None:
            if message["type"] == "http.response.start":
                # setdefault：处理函数已经带了 X-Request-Id 时不重复加
                MutableHeaders(scope=message).setdefault("X-Request-Id", request_id)
            await send(message)

        await self.app(scope, receive, send_with_id)


@asynccontextmanager
async def lifespan(app: FastAPI) -> AsyncIterator[None]:
    settings: Settings = app.state.settings
    core: AICore = app.state.core
    # pytest 自己管理日志处理器，测试里不接管，否则会清掉它的日志捕获
    if "PYTEST_CURRENT_TEST" not in os.environ:
        configure_logging(settings.log_level)
    log.info("AI 服务启动：provider=%s", core.provider)
    if core.provider == "mock":
        reason = "LLM_PROVIDER=mock" if settings.has_api_key else "未配置 API Key"
        log.warning("%s，当前为离线模式（模型返回固定假数据）", reason)
    # 知识库在启动时加载：数据有问题（JSON 损坏、ID 重复）在启动阶段暴露，而不是等到第一次请求
    get_exercise_kb()
    get_equipment_kb()
    yield


async def _http_exception_handler(request: Request, exc: HTTPException) -> JSONResponse:
    detail = exc.detail
    if isinstance(detail, dict) and detail.get("code"):
        code, message = str(detail["code"]), str(detail.get("message") or "")
    else:
        code = _STATUS_CODES.get(exc.status_code, "http_error")
        message = str(detail)
    return error_response(exc.status_code, code, message, request_id_of(request))


async def _validation_handler(request: Request, exc: RequestValidationError) -> JSONResponse:
    return error_response(422, "validation_error", validation_message(exc), request_id_of(request))


async def _value_error_handler(request: Request, exc: ValueError) -> JSONResponse:
    # 场景层用 ValueError 表示输入不合法（图片损坏、最后一条消息不是 user）；pydantic.ValidationError 也是它的子类
    if isinstance(exc, ValidationError):
        message = "参数校验失败：" + describe_validation_error(exc).replace("\n", "；")
    else:
        message = str(exc) or "请求参数不合法"
    return error_response(422, "validation_error", message, request_id_of(request))


async def _llm_error_handler(request: Request, exc: LLMError) -> JSONResponse:
    log.warning("模型调用失败 request_id=%s kind=%s: %s", request_id_of(request), exc.kind, exc)
    return error_response(502, "llm_error", str(exc), request_id_of(request))


async def _unhandled_handler(request: Request, exc: Exception) -> JSONResponse:
    log.exception(
        "未处理的异常 request_id=%s %s %s", request_id_of(request), request.method, request.url.path
    )
    # 不把堆栈和内部细节透给调用方
    return error_response(500, "internal_error", "服务内部错误，请稍后重试", request_id_of(request))


def healthz(request: Request) -> dict[str, str]:
    return {"status": "ok", "provider": get_core(request).provider, "version": APP_VERSION}


def openapi_json(request: Request) -> JSONResponse:
    return JSONResponse(request.app.openapi())


def docs() -> HTMLResponse:
    return HTMLResponse(_DOCS_HTML)


def _install_openapi(app: FastAPI) -> None:
    """在 FastAPI 生成的 OpenAPI 上补充内部令牌的 securityScheme，文档页才能直接 Authorize 后试调。"""
    generate = app.openapi

    def openapi() -> dict[str, Any]:
        schema = generate()
        components = schema.setdefault("components", {})
        components.setdefault("securitySchemes", {})[TOKEN_SCHEME] = {
            "type": "apiKey",
            "in": "header",
            "name": "X-Internal-Token",
            "description": "内部令牌，等于服务端配置的 AI_INTERNAL_TOKEN；服务端留空时不校验",
        }
        for path, item in schema.get("paths", {}).items():
            if path.startswith(PREFIX):
                for operation in item.values():
                    if isinstance(operation, dict):
                        operation.setdefault("security", [{TOKEN_SCHEME: []}])
        return schema

    app.openapi = openapi  # type: ignore[method-assign]


def _mount_playground(app: FastAPI, settings: Settings) -> None:
    if not settings.playground_enabled:
        return
    try:
        from app.playground.routes import router as playground_router
    except Exception as exc:  # noqa: BLE001  调试台是可选功能：模块还没写好、依赖缺失等任何导入错误都只记日志，不能影响服务启动
        log.warning("调试台未挂载（%s: %s）", type(exc).__name__, exc)
        return
    # 调试台路由自带 /playground 前缀；万一没带，由这里补上
    paths = [getattr(route, "path", "") for route in playground_router.routes]
    prefix = "" if any(path.startswith("/playground") for path in paths) else "/playground"
    app.include_router(playground_router, prefix=prefix)


def create_app(settings: Settings | None = None, core: AICore | None = None) -> FastAPI:
    if settings is None:
        settings = get_settings()
    if core is None:
        routing = RoutingConfig.load(overrides=settings.tier_overrides())
        call_log = CallLog(settings.db_path).init()
        core = AICore(
            build_client(settings),
            routing,
            call_log,
            max_repairs=settings.max_repairs,
            provider=settings.effective_provider,
        )

    app = FastAPI(
        title="AI 私教 · AI 服务",
        version=APP_VERSION,
        description=(
            "供 Java 业务后端调用的内部接口。除 `/healthz`、`/internal/openapi.json`、`/internal/docs` 外，"
            "请求头 `X-Internal-Token` 必须等于服务端配置的内部令牌。"
            "可选请求头 `X-Request-Id` 用于串联日志，响应头会原样带回。"
            "出错时统一返回 `{\"error\": {\"code\", \"message\", \"request_id\"}}`。"
        ),
        lifespan=lifespan,
        # OpenAPI 和文档改到 /internal 下，见下面的自定义路由
        openapi_url=None,
        docs_url=None,
        redoc_url=None,
    )
    app.state.settings = settings
    app.state.core = core
    app.add_middleware(RequestIdMiddleware)
    for exc_class, handler in (
        (HTTPException, _http_exception_handler),
        (RequestValidationError, _validation_handler),
        (ValueError, _value_error_handler),
        (LLMError, _llm_error_handler),
        (Exception, _unhandled_handler),
    ):
        app.add_exception_handler(exc_class, handler)

    app.include_router(router)
    app.add_api_route(
        "/healthz",
        healthz,
        summary="健康检查",
        description="返回服务状态、当前调用模式（mock / openai_compat）和版本号。不需要内部令牌。",
    )
    app.add_api_route("/internal/openapi.json", openapi_json, include_in_schema=False)
    app.add_api_route("/internal/docs", docs, include_in_schema=False)
    _install_openapi(app)
    _mount_playground(app, settings)
    return app


app = create_app()
