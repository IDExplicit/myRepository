"""模型调用封装：所有大模型调用都经过这里（统一重试、超时、参数回退、用量记录）。"""
from __future__ import annotations

import asyncio
import re
import time
from collections.abc import AsyncIterator
from dataclasses import dataclass, replace
from typing import TYPE_CHECKING, Any, Protocol

import openai
from openai import AsyncOpenAI

from app.core.log import get_logger
from app.core.mock import mock_content
from app.core.routing import ModelInfo

if TYPE_CHECKING:
    from app.settings import Settings

log = get_logger(__name__)

# 智谱的 temperature 取值范围是 (0, 1)，不能用 0
MIN_TEMPERATURE = 0.1
MAX_TEMPERATURE = 1.0

# 智谱用 HTTP 429 同时表达“限流”和“欠费 / 超量”，只能按响应体里的业务码区分（开放平台“错误码”页）：
#   1302 账户并发已满、1305 该模型访问量过大 —— 等一等就能恢复
#   1113 余额不足或无可用资源包、1308 / 1310 达到用量上限、1313 公平使用策略限流 —— 重试没用，要等人处理
ACCOUNT_RATE_LIMIT_CODES = frozenset({"1302"})
BILLING_CODES = frozenset({"1113"})
QUOTA_CODES = frozenset({"1308", "1310", "1313"})
# 重试等待 (首次等待秒数, 单次等待上限)，之后每次翻倍。
# 限流时官方建议“增加重试间隔，避免立即高频重试”；超时的请求在服务端往往还在生成、占着并发名额
# （限制按并发数算），马上重试只会再被拒，所以这两类都比普通网络错误等得久。
RETRY_DELAYS_S = (0.6, 8.0)
TIMEOUT_DELAYS_S = (2.0, 15.0)
RATE_LIMIT_DELAYS_S = (3.0, 15.0)
ACCOUNT_LIMIT_DELAYS_S = (5.0, 30.0)

_CJK_RE = re.compile(r"[\u3400-\u9fff\u3000-\u303f\uff00-\uffef]")


def estimate_tokens(text: str) -> int:
    """粗略估算 token 数：中文约 1.6 字一个 token，其余约 4 字符一个。仅在接口没返回用量时使用。"""
    cjk = len(_CJK_RE.findall(text))
    return max(1, round(cjk / 1.6 + (len(text) - cjk) / 4))


@dataclass
class LLMRequest:
    messages: list[dict[str, Any]]
    scenario: str
    step: str
    prompt_version: str
    info: ModelInfo
    temperature: float = 0.3
    max_tokens: int | None = None
    json_mode: bool = False
    # "enabled" / "disabled"：对思考可选的模型打开或关闭思考；None 不发送该参数，用模型默认行为
    thinking: str | None = None


@dataclass
class LLMResponse:
    content: str
    model: str
    prompt_tokens: int | None
    completion_tokens: int | None
    latency_ms: int
    finish_reason: str | None = None
    attempt: int = 1
    usage_estimated: bool = False


class LLMError(Exception):
    """模型调用失败。

    kind：timeout | rate_limit | auth | not_found | bad_request | structured_output
          | billing（余额不足）| quota（用量达到上限）| error
    """

    def __init__(self, message: str, *, kind: str = "error", status: int | None = None) -> None:
        super().__init__(message)
        self.kind = kind
        self.status = status


class LLMClient(Protocol):
    async def complete(self, req: LLMRequest) -> LLMResponse: ...

    def stream(self, req: LLMRequest) -> AsyncIterator[tuple[str, Any]]: ...


def messages_to_text(messages: list[dict[str, Any]]) -> str:
    """把 messages 还原成可读文本（图片只保留大小），用于调用记录和调试台展示。"""
    blocks = []
    for message in messages:
        content = message.get("content")
        if isinstance(content, str):
            body = content
        else:
            parts = []
            for part in content or []:
                if part.get("type") == "text":
                    parts.append(part.get("text", ""))
                elif part.get("type") == "image_url":
                    size_kb = len(part.get("image_url", {}).get("url", "")) * 3 // 4 // 1024
                    parts.append(f"[image {size_kb} KB]")
            body = "\n".join(parts)
        blocks.append(f"## {message.get('role')}\n{body}")
    return "\n\n".join(blocks)


def _clamp_temperature(value: float) -> float:
    return min(MAX_TEMPERATURE, max(MIN_TEMPERATURE, value))


def error_code(exc: Exception) -> str | None:
    """取出智谱错误响应里的业务码（如 "1305"）；拿不到返回 None。"""
    body = getattr(exc, "body", None)
    code = body.get("code") if isinstance(body, dict) else None
    return str(code) if code is not None else None


def _retry_delays(exc: Exception) -> tuple[float, float]:
    """按错误类型给出 (首次等待秒数, 单次等待上限)。"""
    if isinstance(exc, openai.APITimeoutError):
        return TIMEOUT_DELAYS_S
    if isinstance(exc, openai.RateLimitError):
        if error_code(exc) in ACCOUNT_RATE_LIMIT_CODES:
            return ACCOUNT_LIMIT_DELAYS_S
        return RATE_LIMIT_DELAYS_S
    return RETRY_DELAYS_S


class OpenAICompatClient:
    """通过 OpenAI 兼容端点调用智谱。换供应商只需改 base_url 和模型名。"""

    def __init__(
        self,
        api_key: str,
        base_url: str,
        *,
        timeout_s: float = 180.0,
        max_retries: int = 3,
        json_mode: bool = True,
        client: Any = None,
    ) -> None:
        # 重试由这里自己控制，才能把每次尝试都记进日志
        self._client = client or AsyncOpenAI(api_key=api_key, base_url=base_url, timeout=timeout_s, max_retries=0)
        self.max_retries = max_retries
        self.json_mode = json_mode

    def _kwargs(self, req: LLMRequest, *, stream: bool = False) -> dict[str, Any]:
        kwargs: dict[str, Any] = {
            "model": req.info.model,
            "messages": req.messages,
            "temperature": _clamp_temperature(req.temperature),
        }
        if req.max_tokens:
            kwargs["max_tokens"] = req.max_tokens
        if req.json_mode and self.json_mode:
            kwargs["response_format"] = {"type": "json_object"}
        if req.thinking == "enabled" and req.info.thinking != "always":
            kwargs["extra_body"] = {"thinking": {"type": "enabled"}}
        elif req.thinking == "disabled" and req.info.thinking not in ("always", "never"):
            # always 的模型关不掉（实测 glm-4.7-flash 接受这个参数，但照样思考），never 的模型没有思考可关
            kwargs["extra_body"] = {"thinking": {"type": "disabled"}}
        if stream:
            kwargs["stream"] = True
        return kwargs

    @staticmethod
    def _unsupported_param(exc: openai.BadRequestError) -> str | None:
        message = str(exc).lower()
        for key in ("response_format", "thinking"):
            if key in message:
                return key
        return None

    @staticmethod
    def _retryable(exc: Exception) -> bool:
        if isinstance(exc, openai.RateLimitError):
            # 429 里只有速率限制和平台容量问题值得重试；欠费、超量要等人处理
            return error_code(exc) not in BILLING_CODES | QUOTA_CODES
        if isinstance(exc, openai.APIConnectionError):
            return True
        return isinstance(exc, openai.APIStatusError) and exc.status_code >= 500

    @staticmethod
    def _retry_delay(exc: Exception, attempt: int) -> float:
        first, cap = _retry_delays(exc)
        if isinstance(exc, openai.RateLimitError) and exc.response is not None:
            retry_after = exc.response.headers.get("retry-after")
            if retry_after:
                try:
                    return min(cap, max(0.0, float(retry_after)))
                except ValueError:
                    pass  # 不是秒数（比如 HTTP 日期），按默认节奏
        return min(cap, first * (2 ** (attempt - 1)))

    def _translate(self, exc: Exception, model: str | None = None) -> LLMError:
        if isinstance(exc, LLMError):
            return exc
        kind = "error"
        message = f"模型调用失败: {exc}"
        name = f"模型 {model} " if model else ""
        if isinstance(exc, openai.APITimeoutError):
            kind = "timeout"
        elif isinstance(exc, openai.RateLimitError):
            code = error_code(exc)
            if code in BILLING_CODES:
                kind = "billing"
                message = (
                    f"{name}按量付费，但账户余额不足或没有可用的资源包（智谱错误码 {code}）。"
                    "请到开放平台充值，或在模型路由里把这个场景改到免费模型。"
                )
            elif code in QUOTA_CODES:
                kind = "quota"
                message = f"{name}的用量已达到上限（智谱错误码 {code}），短时间内重试没有用。{exc}"
            else:
                kind = "rate_limit"
        elif isinstance(exc, openai.AuthenticationError):
            kind = "auth"
        elif isinstance(exc, openai.NotFoundError):
            kind = "not_found"
        elif isinstance(exc, openai.BadRequestError):
            kind = "bad_request"
        return LLMError(message, kind=kind, status=getattr(exc, "status_code", None))

    def _drop_unsupported(self, exc: openai.BadRequestError, kwargs: dict[str, Any]) -> bool:
        """模型不支持某个可选参数时去掉它并返回 True，由调用方重试。"""
        unsupported = self._unsupported_param(exc)
        if unsupported == "response_format" and "response_format" in kwargs:
            kwargs.pop("response_format")
            log.warning("模型不支持 response_format，已去掉该参数重试")
            return True
        if unsupported == "thinking" and "extra_body" in kwargs:
            kwargs.pop("extra_body")
            log.warning("模型不支持 thinking 参数，已去掉该参数重试")
            return True
        return False

    @staticmethod
    def _response(req: LLMRequest, resp: Any, latency_ms: int, attempt: int) -> LLMResponse:
        choice = resp.choices[0] if resp.choices else None
        usage = resp.usage
        return LLMResponse(
            content=(choice.message.content or "") if choice else "",
            model=resp.model or req.info.model,
            prompt_tokens=usage.prompt_tokens if usage else None,
            completion_tokens=usage.completion_tokens if usage else None,
            latency_ms=latency_ms,
            finish_reason=choice.finish_reason if choice else None,
            attempt=attempt,
        )

    async def _create(self, model: str, kwargs: dict[str, Any]) -> tuple[Any, int]:
        """发请求，返回 (响应或流, 第几次尝试成功)。还没开始读响应，重试是安全的。"""
        attempt = 0
        while True:
            attempt += 1
            try:
                return await self._client.chat.completions.create(**kwargs), attempt
            except openai.BadRequestError as exc:
                if self._drop_unsupported(exc, kwargs):
                    continue
                raise self._translate(exc, model) from exc
            except Exception as exc:
                if self._retryable(exc) and attempt <= self.max_retries:
                    delay = self._retry_delay(exc, attempt)
                    log.warning("模型调用失败，%.1f 秒后重试（%d/%d）: %s", delay, attempt, self.max_retries, exc)
                    await asyncio.sleep(delay)
                    continue
                raise self._translate(exc, model) from exc

    async def complete(self, req: LLMRequest) -> LLMResponse:
        started = time.perf_counter()
        resp, attempt = await self._create(req.info.model, self._kwargs(req))
        # 耗时包含重试等待：这是调用方实际等的时间
        latency_ms = int((time.perf_counter() - started) * 1000)
        return self._response(req, resp, latency_ms, attempt)

    async def stream(self, req: LLMRequest) -> AsyncIterator[tuple[str, Any]]:
        """依次产出 ("delta", 文本片段)，最后产出 ("final", LLMResponse)。"""
        started = time.perf_counter()
        stream, attempt = await self._create(req.info.model, self._kwargs(req, stream=True))

        usage = None
        parts: list[str] = []
        try:
            async for chunk in stream:
                if getattr(chunk, "usage", None):
                    usage = chunk.usage
                if not chunk.choices:
                    continue
                text = getattr(chunk.choices[0].delta, "content", None)
                if text:
                    parts.append(text)
                    yield ("delta", text)
        except Exception as exc:
            raise self._translate(exc) from exc

        latency_ms = int((time.perf_counter() - started) * 1000)
        content = "".join(parts)
        if usage:
            response = LLMResponse(
                content=content,
                model=req.info.model,
                prompt_tokens=usage.prompt_tokens,
                completion_tokens=usage.completion_tokens,
                latency_ms=latency_ms,
                finish_reason="stop",
                attempt=attempt,
            )
        else:
            # 流式接口没返回用量时只能估算
            response = LLMResponse(
                content=content,
                model=req.info.model,
                prompt_tokens=estimate_tokens(messages_to_text(req.messages)),
                completion_tokens=estimate_tokens(content),
                latency_ms=latency_ms,
                finish_reason="stop",
                usage_estimated=True,
                attempt=attempt,
            )
        yield ("final", response)


class MockClient:
    """离线假客户端：不访问网络，按场景返回固定内容。用于测试和调试台演示。"""

    async def complete(self, req: LLMRequest) -> LLMResponse:
        await asyncio.sleep(0.05)
        content = mock_content(req)
        return LLMResponse(
            content=content,
            model=f"mock-{req.info.model}",
            prompt_tokens=estimate_tokens(messages_to_text(req.messages)),
            completion_tokens=estimate_tokens(content),
            latency_ms=50,
            finish_reason="stop",
        )

    async def stream(self, req: LLMRequest) -> AsyncIterator[tuple[str, Any]]:
        response = await self.complete(req)
        chunks = [response.content[i : i + 8] for i in range(0, len(response.content), 8)]
        for chunk in chunks:
            await asyncio.sleep(0.02)
            yield ("delta", chunk)
        yield ("final", replace(response, latency_ms=50 + 20 * len(chunks)))


def build_client(settings: Settings) -> LLMClient:
    if settings.effective_provider == "mock":
        return MockClient()
    return OpenAICompatClient(
        settings.zhipu_api_key,
        settings.zhipu_base_url,
        timeout_s=settings.request_timeout_s,
        max_retries=settings.max_retries,
        json_mode=settings.json_mode,
    )
