"""AICore：场景代码与模型之间的唯一入口。负责结构化输出的校验与修复重试、调用日志。"""
from __future__ import annotations

from collections.abc import AsyncIterator
from dataclasses import dataclass, field, replace
from typing import Any, TypeVar

from pydantic import BaseModel, ValidationError

from app.core.call_log import CallLog, CallLogEntry
from app.core.llm import LLMClient, LLMError, LLMRequest, LLMResponse, messages_to_text
from app.core.log import get_logger
from app.core.routing import ModelInfo, RoutingConfig, cost_of
from app.core.structured import extract_json
from app.schemas.common import CallInfo

log = get_logger(__name__)
T = TypeVar("T", bound=BaseModel)

# 进调用记录的 Prompt / 输出长度上限
PROMPT_PREVIEW_CHARS = 12000
OUTPUT_PREVIEW_CHARS = 12000
DB_PREVIEW_CHARS = 4000

REPAIR_PROMPT = (
    "上面的 JSON 没有通过校验：\n{errors}\n"
    "请修正问题后重新输出完整 JSON。只输出 JSON，不要解释，不要 Markdown 代码块。"
)


@dataclass
class Run:
    """一次场景执行：收集其中所有模型调用，用于响应 meta 和调试台展示。"""

    request_id: str
    model_override: str | None = None
    calls: list[CallInfo] = field(default_factory=list)


def describe_validation_error(exc: Exception) -> str:
    if isinstance(exc, ValidationError):
        return "\n".join(
            f"{'.'.join(str(p) for p in item['loc'])}: {item['msg']}"
            for item in exc.errors(include_url=False)[:8]
        )
    return str(exc)[:500]


class AICore:
    def __init__(
        self,
        client: LLMClient,
        routing: RoutingConfig,
        call_log: CallLog | None = None,
        *,
        max_repairs: int = 1,
        provider: str = "openai_compat",
    ) -> None:
        self.client = client
        self.routing = routing
        self.call_log = call_log
        self.max_repairs = max_repairs
        self.provider = provider

    def resolve(self, scenario: str, model_override: str | None = None) -> ModelInfo:
        return self.routing.resolve(scenario, model_override)

    async def complete(self, run: Run, req: LLMRequest) -> LLMResponse:
        try:
            resp = await self.client.complete(req)
        except LLMError as exc:
            self._record(run, req, status="error", error=str(exc))
            raise
        self._record(run, req, status="ok", resp=resp)
        return resp

    async def structured(self, run: Run, req: LLMRequest, schema: type[T]) -> tuple[T, LLMResponse]:
        """调用模型并校验为 schema；不通过时把错误信息发回去让它修一次。"""
        messages = list(req.messages)
        req.json_mode = True
        error_text = ""
        for attempt in range(self.max_repairs + 1):
            step = req.step if attempt == 0 else f"{req.step}.repair{attempt}"
            resp = await self.complete(run, replace(req, messages=messages, step=step))
            try:
                obj = schema.model_validate(extract_json(resp.content))
                return obj, resp
            except ValueError as exc:
                error_text = describe_validation_error(exc)
                log.warning("结构化输出校验失败（第 %d 次）: %s", attempt + 1, error_text[:300])
                messages = messages + [
                    {"role": "assistant", "content": resp.content},
                    {"role": "user", "content": REPAIR_PROMPT.format(errors=error_text)},
                ]
        raise LLMError(
            f"模型输出在 {self.max_repairs + 1} 次尝试后仍不符合要求：{error_text[:300]}",
            kind="structured_output",
        )

    async def stream(self, run: Run, req: LLMRequest) -> AsyncIterator[tuple[str, Any]]:
        try:
            async for kind, payload in self.client.stream(req):
                if kind == "final":
                    self._record(run, req, status="ok", resp=payload)
                yield kind, payload
        except LLMError as exc:
            self._record(run, req, status="error", error=str(exc))
            raise

    def _record(
        self,
        run: Run,
        req: LLMRequest,
        *,
        status: str,
        resp: LLMResponse | None = None,
        error: str | None = None,
    ) -> None:
        info = CallInfo(
            step=req.step,
            model=req.info.model,
            tier=req.info.tier,
            prompt_version=req.prompt_version,
            attempt=resp.attempt if resp else 0,
            status=status,
            latency_ms=resp.latency_ms if resp else None,
            prompt_tokens=resp.prompt_tokens if resp else None,
            completion_tokens=resp.completion_tokens if resp else None,
            cost_yuan=cost_of(req.info, resp.prompt_tokens, resp.completion_tokens) if resp else None,
            prompt=messages_to_text(req.messages)[:PROMPT_PREVIEW_CHARS],
            output=resp.content[:OUTPUT_PREVIEW_CHARS] if resp else None,
            error=error,
        )
        run.calls.append(info)
        if self.call_log is None:
            return
        try:
            self.call_log.insert(
                CallLogEntry.now(
                    scenario=req.scenario,
                    step=req.step,
                    request_id=run.request_id,
                    prompt_version=req.prompt_version,
                    tier=req.info.tier,
                    model=req.info.model,
                    attempt=info.attempt,
                    status=status,
                    latency_ms=info.latency_ms,
                    prompt_tokens=info.prompt_tokens,
                    completion_tokens=info.completion_tokens,
                    cost_yuan=info.cost_yuan,
                    input_preview=info.prompt[:DB_PREVIEW_CHARS],
                    output_text=info.output[:DB_PREVIEW_CHARS] if info.output else None,
                    error=error,
                )
            )
        except Exception as exc:  # noqa: BLE001 日志写失败不能影响主流程，任何异常都只记一条警告
            log.warning("写入调用日志失败: %s", exc)
