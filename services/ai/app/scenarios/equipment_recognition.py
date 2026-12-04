"""器械识别：感知（视觉模型看图）→ 知识（器械库给出用法）→ 表达（文本模型结合档案做个性化）。"""
from __future__ import annotations

import json
from typing import Any

from pydantic import ValidationError

from app.context.render import render_context
from app.core.llm import LLMError, LLMRequest
from app.core.log import get_logger
from app.core.routing import ModelInfo
from app.core.runner import AICore, Run, describe_validation_error
from app.core.structured import schema_hint
from app.knowledge import EquipmentKB, KnowledgeDataError, get_equipment_kb, get_exercise_kb
from app.prompts import prompt_version, render_prompt
from app.scenarios.image import prepare_image
from app.schemas.common import MatchInfo, RunMeta
from app.schemas.equipment import (
    EquipmentIdentification,
    EquipmentRequest,
    EquipmentResult,
    Guide,
    Personalization,
)

log = get_logger(__name__)

SCENARIO = "equipment_recognition"
IDENTIFY_SCENARIO = "equipment_identify"
PERSONALIZE_SCENARIO = "equipment_personalize"

# 识别把握低于这个值时提示用户确认，并尝试候选名称
LOW_CONFIDENCE = 0.5
MIN_CANDIDATE_CONFIDENCE = 0.35
# 模型表示“认不出”时用的名称（Prompt v2 约定写“无法识别”）。实测面对不是器械的图片，
# 视觉模型会从器械库里挑第一项硬答，所以认不出必须成为一条明确的出路。
UNIDENTIFIED_NAMES = frozenset({"无法识别", "无法确定", "认不出", "不是健身器械", "非健身器械"})
# 送给个性化模型的条目字段：只给它写提示用得到的事实
SLIM_FIELDS = (
    "name", "category", "target_muscles", "setup", "steps", "breathing",
    "common_errors", "alternatives", "avoid_if", "variations",
)
MODEL_ONLY_FIELDS = ("name", "category", "description", "visible_parts")


def _lookup(
    kb: EquipmentKB, ident: EquipmentIdentification
) -> tuple[dict[str, Any] | None, MatchInfo, str | None]:
    """返回 (命中的条目, 匹配信息, 低把握提示)。主识别名查不到时，按把握从高到低依次试候选。"""
    match = kb.lookup(ident.name)
    entry = kb.get(match.id) if match.id else None
    via_candidate = False
    if entry is None:
        candidates = sorted(ident.candidates, key=lambda item: -item.confidence)
        for candidate in candidates:
            if candidate.confidence < MIN_CANDIDATE_CONFIDENCE:
                continue
            alternative = kb.lookup(candidate.name)
            if alternative.id and kb.get(alternative.id) is not None:
                entry, match, via_candidate = kb.get(alternative.id), alternative, True
                break

    note = None
    if ident.confidence < LOW_CONFIDENCE:
        grip = f"{ident.confidence:.0%}"
        if entry is None:
            note = f"模型对识别结果的把握较低（{grip}），知识库里也没有匹配的器械"
        elif via_candidate:
            note = f"模型对识别结果的把握较低（{grip}），"
            note += f"已按候选“{entry['name']}”匹配到知识库，请确认"
        else:
            note = f"模型对识别结果的把握较低（{grip}），请确认是不是这台器械"
    return entry, match, note


def is_unidentified(ident: EquipmentIdentification) -> bool:
    """模型有没有明说“认不出”。只看名称：confidence 缺省是 0，拿它判断会误伤漏填把握的识别。"""
    name = ident.name.strip().strip("「」“”\"'。.!！? ")
    return name in UNIDENTIFIED_NAMES


def _unidentified(ident: EquipmentIdentification) -> EquipmentResult:
    reason = (ident.description or "画面里没有看清健身器械").strip().rstrip("。.!！? ")
    return EquipmentResult(
        identification=ident,
        equipment_id=None,
        canonical_name=ident.name,
        source="unknown",
        match=MatchInfo(name=ident.name, status="unknown"),
        warnings=[f"没能认出这件器械：{reason}。换个角度再拍一张，或者直接告诉我它的名字。"],
    )


def _equipment_json(entry: dict[str, Any] | None, ident: EquipmentIdentification) -> str:
    """知识库条目的精简 JSON；未收录时只能把模型看到的内容给它。"""
    source: dict[str, Any] = entry if entry is not None else ident.model_dump()
    fields = SLIM_FIELDS if entry is not None else MODEL_ONLY_FIELDS
    slim = {field: source[field] for field in fields if source.get(field) is not None}
    return json.dumps(slim, ensure_ascii=False)


async def _personalize(
    core: AICore, run: Run, payload: EquipmentRequest, equipment_json: str
) -> Personalization | None:
    info = core.resolve(PERSONALIZE_SCENARIO, payload.personalize_model)
    req = LLMRequest(
        messages=[
            {"role": "system", "content": render_prompt(PERSONALIZE_SCENARIO, "system")},
            {
                "role": "user",
                "content": render_prompt(
                    PERSONALIZE_SCENARIO,
                    "user",
                    equipment_json=equipment_json,
                    context_block=render_context(payload.context),
                    schema_text=schema_hint(Personalization),
                ),
            },
        ],
        scenario=PERSONALIZE_SCENARIO,
        step="personalize",
        prompt_version=prompt_version(PERSONALIZE_SCENARIO),
        info=info,
        temperature=0.3,
    )
    try:
        personalization, _ = await core.structured(run, req, Personalization)
    except LLMError as exc:
        # 识别结果和使用资料已经拿到，个性化只是补充：失败时降级，不让整个请求失败
        log.warning("器械个性化提示生成失败 request_id=%s: %s", run.request_id, exc)
        return None
    return personalization


def _already_covered(cautions: list[str], sentence: str, keyword: str | None) -> bool:
    """模型已经针对同一个伤病关键词写过提醒时，不再重复追加规则给出的那句。"""
    key = keyword or sentence
    return any(key in item for item in cautions)


def _guide(entry: dict[str, Any]) -> Guide:
    try:
        return Guide.model_validate(entry)
    except ValidationError as exc:
        # 是知识库数据不符合结构，不是调用方的问题，所以不能让 pydantic 的 ValueError 冒出去
        detail = describe_validation_error(exc).replace("\n", "；")
        raise KnowledgeDataError(f"器械 {entry.get('id')} 的资料不符合 Guide 结构：{detail}") from exc


async def run_equipment_recognition(
    core: AICore, payload: EquipmentRequest, *, request_id: str, model_override: str | None = None
) -> tuple[EquipmentResult, RunMeta]:
    run = Run(request_id, model_override)
    equipment_kb, exercise_kb = get_equipment_kb(), get_exercise_kb()

    # 1. 感知：先压缩图片，再让视觉模型认器械
    data_url, _size = prepare_image(payload.image_base64, payload.mime)
    prompt = render_prompt(
        IDENTIFY_SCENARIO,
        "user",
        schema_text=schema_hint(EquipmentIdentification),
        equipment_catalog=equipment_kb.catalog_text(),
        user_hint=payload.user_hint,
    )
    info = core.resolve(IDENTIFY_SCENARIO, model_override or payload.model)
    req = LLMRequest(
        messages=[
            {
                "role": "user",
                "content": [
                    {"type": "image_url", "image_url": {"url": data_url}},
                    {"type": "text", "text": prompt},
                ],
            }
        ],
        scenario=IDENTIFY_SCENARIO,
        step="identify",
        prompt_version=prompt_version(IDENTIFY_SCENARIO),
        info=info,
        temperature=0.2,
    )
    identification, _ = await core.structured(run, req, EquipmentIdentification)

    if is_unidentified(identification):
        # 认不出就不往下走：不查知识库、不做个性化，免得硬套一个最像的条目
        return _unidentified(identification), _meta(request_id, core, run, info)

    # 2. 知识：到器械库里查用法
    entry, match, note = _lookup(equipment_kb, identification)
    warnings = [note] if note else []
    if entry is None:
        warnings.append(f"知识库未收录“{identification.name}”，以下内容由模型生成，未经知识库核对")

    # 3. 表达：有用户档案时才做个性化
    personalization: Personalization | None = None
    if payload.context is not None:
        equipment_json = _equipment_json(entry, identification)
        personalization = await _personalize(core, run, payload, equipment_json)
        if personalization is None:
            warnings.append("个性化提示暂时不可用，以下为通用资料")
        elif entry is not None:
            # 用知识库规则补一条伤病提醒，避免模型漏说
            keyword = exercise_kb.caution_keyword(entry, payload.context)
            caution = exercise_kb.caution_for(entry, payload.context)
            if caution and not _already_covered(personalization.cautions, caution, keyword):
                personalization.cautions.append(caution)

    if entry is not None:
        result = EquipmentResult(
            identification=identification,
            equipment_id=entry["id"],
            canonical_name=entry["name"],
            source="knowledge_base",
            match=match,
            category=entry.get("category"),
            target_muscles=list(entry.get("target_muscles") or []),
            guide=_guide(entry),
            personalization=personalization,
            warnings=warnings,
        )
    else:
        result = EquipmentResult(
            identification=identification,
            equipment_id=None,
            canonical_name=identification.name,
            source="model_only",
            match=match,
            category=identification.category,
            target_muscles=[],
            guide=None,
            personalization=personalization,
            warnings=warnings,
        )

    return result, _meta(request_id, core, run, info)


def _meta(request_id: str, core: AICore, run: Run, info: ModelInfo) -> RunMeta:
    return RunMeta(
        request_id=request_id,
        scenario=SCENARIO,
        prompt_version=prompt_version(IDENTIFY_SCENARIO),
        model=info.model,
        provider=core.provider,
        calls=run.calls,
    )
