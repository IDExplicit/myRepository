"""训练记录抽取：模型只负责读懂原话，日期、换算、归一化这些确定性工作由 postprocess 完成。"""
from __future__ import annotations

import datetime as dt

from app.core.llm import LLMRequest
from app.core.runner import AICore, Run
from app.core.safety import red_flag_advisories, safety_flags
from app.core.structured import schema_hint
from app.knowledge import get_exercise_kb
from app.prompts import prompt_version, render_prompt
from app.scenarios import postprocess
from app.schemas.common import RunMeta
from app.schemas.extraction import (
    EXAMPLE_OUTPUT,
    ExtractedLog,
    ExtractionRequest,
    TrainingLogResult,
)

SCENARIO = "training_extraction"
# 输出结构说明只依赖 ExtractedLog，生成一次即可
SCHEMA_TEXT = schema_hint(ExtractedLog)


def _feedback_text(log: ExtractedLog) -> str:
    """模型抽出的身体反馈文字，和原话一起做安全标记。"""
    parts = [log.feedback.notes or ""]
    parts += [f"{item.area} {item.note or ''}".strip() for item in log.feedback.soreness]
    return "\n".join(part for part in parts if part)


async def run_training_extraction(
    core: AICore, payload: ExtractionRequest, *, request_id: str, model_override: str | None = None
) -> tuple[TrainingLogResult, RunMeta]:
    run = Run(request_id, model_override)
    today = payload.today or dt.date.today()
    kb = get_exercise_kb()

    system = render_prompt(
        SCENARIO,
        "system",
        exercise_catalog=kb.catalog_text(),
        schema_text=SCHEMA_TEXT,
        example_output=EXAMPLE_OUTPUT,
    )
    user = render_prompt(SCENARIO, "user", today=today.isoformat(), text=payload.text)
    info = core.resolve(SCENARIO, model_override or payload.model)
    req = LLMRequest(
        messages=[{"role": "system", "content": system}, {"role": "user", "content": user}],
        scenario=SCENARIO,
        step="extract",
        prompt_version=prompt_version(SCENARIO),
        info=info,
        temperature=0.2,
    )
    log, _ = await core.structured(run, req, ExtractedLog)

    result = postprocess.process_log(
        log, today=today, context=payload.context, kb=kb, text=payload.text
    )
    meta = RunMeta(
        request_id=request_id,
        scenario=SCENARIO,
        prompt_version=prompt_version(SCENARIO),
        model=info.model,
        provider=core.provider,
        safety_flags=safety_flags(payload.text, _feedback_text(log)),
        advisories=red_flag_advisories(payload.text),
        calls=run.calls,
    )
    return result, meta
