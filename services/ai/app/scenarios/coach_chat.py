"""私教对话：结合用户档案回复并维护滚动摘要；疼痛、伤病、就医提醒由代码层兜底。"""
from __future__ import annotations

from collections.abc import AsyncIterator
from typing import Any

from app.context.render import render_context
from app.core.llm import LLMError, LLMRequest
from app.core.log import get_logger
from app.core.runner import AICore, Run
from app.core.safety import disclaimer_for, new_pain_areas, red_flag_advisories, safety_flags
from app.prompts import prompt_version, render_prompt
from app.schemas.chat import CoachChatRequest, CoachChatResult
from app.schemas.common import RunMeta

log = get_logger(__name__)

SCENARIO = "coach_chat"
SUMMARY_SCENARIO = "conversation_summary"
# 带给模型的历史条数（不含最后一条用户消息）
HISTORY_LIMIT = 12
# 对话达到这个条数，或之前已有摘要时，才更新滚动摘要
SUMMARY_MIN_MESSAGES = 6


def _check_last_is_user(payload: CoachChatRequest) -> None:
    if payload.messages[-1].role != "user":
        raise ValueError("最后一条消息必须是 user")


def _reply_request(
    core: AICore, payload: CoachChatRequest, model_override: str | None
) -> LLMRequest:
    system = render_prompt(SCENARIO, "system", context_block=render_context(payload.context))
    messages: list[dict[str, Any]] = [{"role": "system", "content": system}]
    if payload.summary:
        messages.append({"role": "system", "content": f"【此前对话摘要】\n{payload.summary}"})
    history = payload.messages[:-1][-HISTORY_LIMIT:]
    messages += [{"role": item.role, "content": item.content} for item in history]
    messages.append({"role": "user", "content": payload.messages[-1].content})
    info = core.resolve(SCENARIO, model_override or payload.model)
    return LLMRequest(
        messages=messages,
        scenario=SCENARIO,
        step="reply",
        prompt_version=prompt_version(SCENARIO),
        info=info,
        temperature=0.7,
    )


async def _summarize(
    core: AICore, run: Run, payload: CoachChatRequest, reply: str
) -> tuple[str | None, bool]:
    """返回 (新摘要, 是否更新)。不需要或生成失败时为 (None, False)。"""
    if len(payload.messages) < SUMMARY_MIN_MESSAGES and not payload.summary:
        return None, False

    # 摘要要覆盖到最新这一轮，所以把刚生成的回复也拼进去
    speaker = {"user": "用户", "assistant": "教练"}
    lines = [f"{speaker[item.role]}：{item.content}" for item in payload.messages]
    lines.append(f"教练：{reply}")
    transcript = "\n".join(lines)
    req = LLMRequest(
        messages=[
            {"role": "system", "content": render_prompt(SUMMARY_SCENARIO, "system")},
            {
                "role": "user",
                "content": render_prompt(
                    SUMMARY_SCENARIO,
                    "user",
                    previous_summary=payload.summary,
                    transcript=transcript,
                ),
            },
        ],
        scenario=SUMMARY_SCENARIO,
        step="summarize",
        prompt_version=prompt_version(SUMMARY_SCENARIO),
        info=core.resolve(SUMMARY_SCENARIO),
        temperature=0.2,
    )
    try:
        response = await core.complete(run, req)
    except LLMError as exc:
        # 回复已经生成，摘要只是给下一轮省 token 用的：失败时降级，业务后端继续沿用旧摘要
        log.warning("滚动摘要生成失败 request_id=%s: %s", run.request_id, exc)
        return None, False
    text = (response.content or "").strip()
    return (text, True) if text else (None, False)


async def _finish(
    core: AICore, run: Run, payload: CoachChatRequest, model: str, reply: str
) -> tuple[CoachChatResult, RunMeta]:
    last_user = payload.messages[-1].content
    flags = safety_flags(last_user, reply)
    summary, summary_updated = await _summarize(core, run, payload, reply)
    result = CoachChatResult(
        reply=reply,
        summary=summary,
        summary_updated=summary_updated,
        safety_flags=flags,
        new_pain_areas=new_pain_areas(last_user, payload.context),
        disclaimer=disclaimer_for(flags),
    )
    meta = RunMeta(
        request_id=run.request_id,
        scenario=SCENARIO,
        prompt_version=prompt_version(SCENARIO),
        model=model,
        provider=core.provider,
        safety_flags=flags,
        advisories=red_flag_advisories(last_user),
        calls=run.calls,
    )
    return result, meta


async def run_coach_chat(
    core: AICore, payload: CoachChatRequest, *, request_id: str, model_override: str | None = None
) -> tuple[CoachChatResult, RunMeta]:
    _check_last_is_user(payload)
    run = Run(request_id, model_override)
    req = _reply_request(core, payload, model_override)
    response = await core.complete(run, req)
    return await _finish(core, run, payload, req.info.model, response.content or "")


async def stream_coach_chat(
    core: AICore, payload: CoachChatRequest, *, request_id: str, model_override: str | None = None
) -> AsyncIterator[dict[str, Any]]:
    """产出 SSE 事件 dict：start → 若干 delta → meta；模型出错时以 error 结束。"""
    _check_last_is_user(payload)
    run = Run(request_id, model_override)
    last_user = payload.messages[-1].content
    # 就医提醒必须先于回复内容到达客户端
    yield {"type": "start", "request_id": request_id, "advisories": red_flag_advisories(last_user)}

    req = _reply_request(core, payload, model_override)
    parts: list[str] = []
    try:
        async for kind, chunk in core.stream(run, req):
            if kind == "delta":
                parts.append(chunk)
                yield {"type": "delta", "text": chunk}
    except LLMError as exc:
        log.warning("流式回复中断 request_id=%s kind=%s: %s", request_id, exc.kind, exc)
        yield {"type": "error", "code": "llm_error", "message": str(exc)}
        return

    result, meta = await _finish(core, run, payload, req.info.model, "".join(parts))
    yield {
        **meta.model_dump(),
        "type": "meta",
        "summary": result.summary,
        "summary_updated": result.summary_updated,
        "new_pain_areas": result.new_pain_areas,
        "disclaimer": result.disclaimer,
    }
