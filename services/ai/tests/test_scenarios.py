"""三个场景：用 MockClient 跑通、调用记录、流式事件、输入校验、降级，以及图片预处理。全部离线。"""
from __future__ import annotations

import base64
import io
import json
from collections.abc import AsyncIterator
from typing import Any

import pytest
from PIL import Image
from pydantic import ValidationError

import app.knowledge.base as knowledge_base
from app.core.llm import LLMError, LLMRequest, LLMResponse
from app.core.mock import CHAT_TEXT, IDENTIFICATION, PERSONALIZATION, SUMMARY_TEXT
from app.core.runner import AICore
from app.knowledge import EquipmentKB, ExerciseKB
from app.scenarios import (
    request_model,
    result_model,
    run_scenario,
    scenario_names,
    scenario_title,
    stream_scenario,
)
from app.scenarios.image import MAX_SIDE, prepare_image
from app.schemas.chat import CoachChatResult
from app.schemas.equipment import EquipmentResult
from app.schemas.extraction import TrainingLogResult

# 固定的小知识库：MockClient 返回的动作 / 器械名称都在里面，场景测试不依赖 data/*.json 的扩充进度
EXERCISES = {
    "version": 1,
    "exercises": [
        {
            "id": "barbell_bench_press", "name": "杠铃卧推", "aliases": ["卧推", "平板卧推"],
            "muscles": ["胸", "肱三头肌"], "equipment": ["杠铃", "卧推架"], "stress": {"肩": "中", "腕": "中"},
            "avoid_if": ["肩袖", "肩峰撞击"], "easier": ["dumbbell_bench_press"],
        },
        {"id": "dumbbell_bench_press", "name": "哑铃卧推", "aliases": ["哑铃推胸"], "muscles": ["胸"],
         "equipment": ["哑铃"], "stress": {"肩": "低"}, "avoid_if": [], "easier": []},
        {"id": "dumbbell_shoulder_press", "name": "哑铃肩推", "aliases": ["哑铃推肩"],
         "muscles": ["肩", "肱三头肌"], "equipment": ["哑铃"], "stress": {"肩": "中", "腕": "低"},
         "avoid_if": ["肩峰撞击"], "easier": []},
        {"id": "triceps_pushdown", "name": "三头下压", "aliases": ["绳索下压"], "muscles": ["肱三头肌"],
         "equipment": ["绳索"], "stress": {"肘": "中", "腕": "低"}, "avoid_if": ["肘尖"], "easier": []},
    ],
}
EQUIPMENT = {
    "version": 1,
    "equipment": [
        {
            "id": "flat_bench_press_station", "name": "杠铃平板卧推架", "aliases": ["卧推架", "卧推凳"],
            "category": "自由重量", "target_muscles": ["胸"], "exercise_ids": ["barbell_bench_press"],
            "setup": ["平凳放稳，杠铃在眼睛正上方"],
            "steps": ["肩胛骨后缩下沉", "下放到胸中下部"],
            "breathing": "下放吸气，推起呼气",
            "common_errors": [
                {"error": "肘部完全外展", "fix": "肘部收向身体约 45°", "short_term_risk": "肩前侧不适",
                 "long_term_risk": "肩峰撞击"}
            ],
            "avoid_if": ["肩峰撞击", "肩袖"],
            "alternatives": [{"name": "坐姿推胸器", "reason": "轨迹固定，对肩更友好"}],
            "variations": {"easier": "空杆", "harder": "加重"}, "notes": "大重量请人保护",
        },
        {"id": "smith_machine", "name": "史密斯机", "aliases": ["史密斯"], "category": "自由重量/辅助",
         "target_muscles": ["全身"], "exercise_ids": [], "setup": [], "steps": [], "breathing": None,
         "common_errors": [], "avoid_if": [], "alternatives": [], "variations": {}},
    ],
}


def _dump(data: dict) -> str:
    return json.dumps(data, ensure_ascii=False)


def image_b64(
    fmt: str = "JPEG",
    size: tuple[int, int] = (64, 48),
    mode: str = "RGB",
    truncate: bool = False,
) -> str:
    """现场用 Pillow 生成一张小图并 base64 编码；truncate=True 时截掉一半字节，模拟上传中断的图片。"""
    buffer = io.BytesIO()
    Image.new(mode, size, (200, 30, 30)).save(buffer, format=fmt)
    data = buffer.getvalue()
    if truncate:
        data = data[: len(data) // 2]
    return base64.b64encode(data).decode("ascii")


def chat_payload(history: int = 0, content: str = "这周怎么安排？", **extra: Any) -> dict:
    """history 条一问一答的历史，再加最后一条用户消息。"""
    messages = [
        {"role": "user" if index % 2 == 0 else "assistant", "content": f"第 {index + 1} 句"}
        for index in range(history)
    ]
    messages.append({"role": "user", "content": content})
    return {"messages": messages, **extra}


class ScriptedClient:
    """按调用顺序返回预设内容；预设是 Exception 时抛出。stream() 把 complete() 的结果整段吐出。"""

    def __init__(self, outputs: list[Any]) -> None:
        self.outputs = list(outputs)
        self.requests: list[LLMRequest] = []

    async def complete(self, req: LLMRequest) -> LLMResponse:
        self.requests.append(req)
        output = self.outputs.pop(0)
        if isinstance(output, Exception):
            raise output
        return LLMResponse(
            content=output, model="fake", prompt_tokens=10, completion_tokens=5, latency_ms=1
        )

    async def stream(self, req: LLMRequest) -> AsyncIterator[tuple[str, Any]]:
        response = await self.complete(req)
        yield "delta", response.content
        yield "final", response


@pytest.fixture
def seed_kbs(tmp_path, monkeypatch):
    """把进程内缓存换成上面的小知识库。"""
    exercise_path = tmp_path / "exercises.json"
    exercise_path.write_text(_dump(EXERCISES), encoding="utf-8")
    equipment_path = tmp_path / "equipment.json"
    equipment_path.write_text(_dump(EQUIPMENT), encoding="utf-8")
    exercises, equipment = ExerciseKB.load(exercise_path), EquipmentKB.load(equipment_path)
    monkeypatch.setattr(knowledge_base, "_exercise_kb", exercises)
    monkeypatch.setattr(knowledge_base, "_equipment_kb", equipment)
    return exercises, equipment


class Scripted:
    """持有脚本化假客户端：core(outputs) 换一组预设并返回用它组装的 AICore。"""

    def __init__(self, routing, call_log) -> None:
        self.routing = routing
        self.call_log = call_log
        self.client = ScriptedClient([])

    def core(self, outputs: list[Any]) -> AICore:
        self.client = ScriptedClient(outputs)
        return AICore(self.client, self.routing, self.call_log, provider="mock")

    @property
    def requests(self) -> list[LLMRequest]:
        return self.client.requests


@pytest.fixture
def scripted(routing, call_log):
    """可以检查发给模型的内容、并让模型按脚本失败或返回指定内容的 core 工厂。"""
    return Scripted(routing, call_log)


# ---------- 注册表 ----------


def test_registry_exposes_three_scenarios():
    assert scenario_names() == ["training_extraction", "equipment_recognition", "coach_chat"]
    assert [scenario_title(name) for name in scenario_names()] == ["训练记录抽取", "器械识别", "私教对话"]
    assert request_model("training_extraction").__name__ == "ExtractionRequest"
    assert request_model("equipment_recognition").__name__ == "EquipmentRequest"
    assert request_model("coach_chat").__name__ == "CoachChatRequest"
    assert result_model("training_extraction").__name__ == "TrainingLogResult"
    assert result_model("equipment_recognition").__name__ == "EquipmentResult"
    assert result_model("coach_chat").__name__ == "CoachChatResult"


async def test_unknown_scenario_raises_key_error(core):
    with pytest.raises(KeyError):
        await run_scenario("judge", core, {}, request_id="req-unknown")
    with pytest.raises(KeyError):
        [event async for event in stream_scenario("judge", core, {}, request_id="req-unknown")]


# ---------- training_extraction ----------


async def test_training_extraction_with_mock_client(core, seed_kbs, sample_context):
    result, meta = await run_scenario(
        "training_extraction",
        core,
        {"text": "今天练胸，卧推 60kg 5x5", "today": "2026-12-03", "context": sample_context.model_dump()},
        request_id="req-1",
    )

    assert isinstance(result, TrainingLogResult)
    assert result.session.date.isoformat() == "2026-12-03"
    assert result.exercises[0].exercise_id == "barbell_bench_press"
    assert result.exercises[0].caution is not None
    assert (meta.request_id, meta.scenario, meta.provider) == (
        "req-1", "training_extraction", "mock"
    )
    assert meta.prompt_version == "training_extraction@v3"
    assert meta.model == core.resolve("training_extraction").model


async def test_training_extraction_uses_today_when_payload_has_none(core, seed_kbs):
    from datetime import date

    result, _ = await run_scenario(
        "training_extraction", core, {"text": "今天练胸"}, request_id="req-today"
    )

    assert result.session.date == date.today()


# ---------- meta.calls ----------


async def test_meta_calls_describe_every_model_call(core, seed_kbs, sample_context):
    _, extraction = await run_scenario(
        "training_extraction", core, {"text": "卧推时肩膀疼"}, request_id="req-c"
    )
    _, equipment = await run_scenario(
        "equipment_recognition",
        core,
        {"image_base64": image_b64(), "context": sample_context.model_dump()},
        request_id="req-c",
    )
    _, chat = await run_scenario("coach_chat", core, chat_payload(history=5), request_id="req-c")

    assert [call.step for call in extraction.calls] == ["extract"]
    assert [call.step for call in equipment.calls] == ["identify", "personalize"]
    assert [call.step for call in chat.calls] == ["reply", "summarize"]
    for meta in (extraction, equipment, chat):
        assert meta.calls
        for call in meta.calls:
            assert call.status == "ok"
            assert call.model and call.tier and call.prompt_version
    # 原话和 Prompt 进了调用记录，调试台才看得到
    assert "卧推时肩膀疼" in extraction.calls[0].prompt
    assert "[image" in equipment.calls[0].prompt
    # 安全标记由代码规则给出：原话里有“疼”
    assert extraction.safety_flags == ["pain_or_injury_mentioned"]
    assert extraction.advisories == []


# ---------- equipment_recognition ----------


async def test_equipment_matches_knowledge_base_and_personalizes(core, seed_kbs, sample_context):
    result, meta = await run_scenario(
        "equipment_recognition",
        core,
        {
            "image_base64": image_b64(),
            "user_hint": "凳子上方有一根杠铃",
            "context": sample_context.model_dump(),
        },
        request_id="req-2",
    )

    assert isinstance(result, EquipmentResult)
    assert result.source == "knowledge_base"
    assert result.equipment_id == "flat_bench_press_station"
    assert result.canonical_name == "杠铃平板卧推架"
    assert (result.match.status, result.match.score) == ("exact", 1.0)
    assert (result.category, result.target_muscles) == ("自由重量", ["胸"])
    assert result.guide is not None
    assert result.guide.steps == ["肩胛骨后缩下沉", "下放到胸中下部"]
    assert result.guide.common_errors[0].fix == "肘部收向身体约 45°"
    assert result.guide.alternatives[0].name == "坐姿推胸器"
    assert result.identification.name == "杠铃平板卧推架"
    # 模型写的注意事项在前，知识库规则补的伤病提醒在后
    assert result.personalization is not None
    assert result.personalization.personal_notes == PERSONALIZATION["personal_notes"]
    assert result.personalization.cautions[0] == PERSONALIZATION["cautions"][0]
    assert len(result.personalization.cautions) == 2
    assert "肩峰撞击" in result.personalization.cautions[1]
    assert "坐姿推胸器" in result.personalization.cautions[1]
    assert result.warnings == []
    assert meta.prompt_version == "equipment_identify@v2"


async def test_equipment_sends_compressed_image_and_catalog(scripted, seed_kbs, sample_context):
    core = scripted.core([_dump(IDENTIFICATION), _dump(PERSONALIZATION)])
    wide_png = image_b64(fmt="PNG", size=(2000, 1200))

    await run_scenario(
        "equipment_recognition",
        core,
        {
            "image_base64": "data:image/png;base64," + wide_png,
            "user_hint": "带杠铃的凳子",
            "context": sample_context.model_dump(),
        },
        request_id="req-img",
    )

    identify, personalize = scripted.requests
    image_part, text_part = identify.messages[0]["content"]
    # 原图 2000 宽的 PNG 被压成最长边 1280 的 JPEG
    assert image_part["type"] == "image_url"
    assert image_part["image_url"]["url"].startswith("data:image/jpeg;base64,")
    data_url = image_part["image_url"]["url"]
    image = Image.open(io.BytesIO(base64.b64decode(data_url.split(",", 1)[1])))
    assert max(image.size) == MAX_SIDE and image.format == "JPEG"
    assert "杠铃平板卧推架（卧推架、卧推凳）" in text_part["text"]  # 器械目录
    assert "用户提示：带杠铃的凳子" in text_part["text"]
    assert (identify.scenario, identify.step) == ("equipment_identify", "identify")
    assert identify.json_mode is True

    assert (personalize.scenario, personalize.step) == ("equipment_personalize", "personalize")
    profile_prompt = personalize.messages[1]["content"]
    assert "肩峰撞击综合征" in profile_prompt  # 用户档案
    assert '"setup"' in profile_prompt and '"avoid_if"' in profile_prompt  # 精简后的器械资料
    assert '"notes"' not in profile_prompt


async def test_equipment_falls_back_to_candidates_when_unsure(scripted, seed_kbs):
    unsure = {
        "name": "带支架的平板凳",
        "category": "自由重量",
        "confidence": 0.45,
        "visible_parts": ["凳子", "支架"],
        "candidates": [
            {"name": "史密斯机", "confidence": 0.2},
            {"name": "杠铃平板卧推架", "confidence": 0.4},
        ],
        "description": "看不太清",
    }
    core = scripted.core([_dump(unsure)])

    # 主识别名不在库里：按把握从高到低试候选，把握低于 0.35 的史密斯机被跳过
    result, _ = await run_scenario(
        "equipment_recognition", core, {"image_base64": image_b64()}, request_id="req-cand"
    )

    assert (result.source, result.equipment_id) == ("knowledge_base", "flat_bench_press_station")
    assert result.canonical_name == "杠铃平板卧推架"
    assert result.match.status == "exact"  # 用候选名称再去查库的结果
    assert result.identification.name == "带支架的平板凳"  # 识别原话保留
    assert len(result.warnings) == 1
    assert "把握较低" in result.warnings[0] and "杠铃平板卧推架" in result.warnings[0]


async def test_equipment_warns_when_confidence_is_low_even_if_matched(scripted, seed_kbs):
    core = scripted.core([_dump({**IDENTIFICATION, "confidence": 0.4})])

    result, _ = await run_scenario(
        "equipment_recognition", core, {"image_base64": image_b64()}, request_id="req-low"
    )

    assert (result.source, result.equipment_id) == ("knowledge_base", "flat_bench_press_station")
    assert len(result.warnings) == 1 and "把握较低" in result.warnings[0]


async def test_equipment_is_model_only_when_nothing_matches(scripted, seed_kbs, sample_context):
    unknown = {
        "name": "风阻自行车",
        "category": "有氧器械",
        "confidence": 0.82,
        "visible_parts": ["风扇", "座椅", "脚踏"],
        "candidates": [{"name": "动感单车", "confidence": 0.1}],
        "description": "带风扇的动感单车",
    }
    core = scripted.core([_dump(unknown), _dump(PERSONALIZATION)])

    result, meta = await run_scenario(
        "equipment_recognition",
        core,
        {"image_base64": image_b64(), "context": sample_context.model_dump()},
        request_id="req-only",
    )

    assert result.source == "model_only"
    assert result.equipment_id is None and result.guide is None
    assert result.canonical_name == "风阻自行车" and result.category == "有氧器械"
    assert result.match.status == "unknown"
    assert any("未经知识库核对" in warning for warning in result.warnings)
    # 没有知识库条目也就没有规则提醒，个性化完全来自模型看到的内容
    assert result.personalization is not None
    assert result.personalization.cautions == PERSONALIZATION["cautions"]
    assert '"visible_parts"' in scripted.requests[1].messages[1]["content"]
    assert [call.step for call in meta.calls] == ["identify", "personalize"]


@pytest.mark.parametrize("name", ["无法识别", "不是健身器械", "“无法识别”。"])
async def test_equipment_admits_when_model_cannot_identify(scripted, seed_kbs, sample_context, name):
    # 实测：面对不是器械的图片，视觉模型会从器械目录里挑第一项硬答。Prompt v2 约定认不出时写“无法识别”
    core = scripted.core([
        _dump({"name": name, "confidence": 0.1, "candidates": [], "description": "画面里是几个色块，不是健身器械"})
    ])

    result, meta = await run_scenario(
        "equipment_recognition",
        core,
        {"image_base64": image_b64(), "context": sample_context.model_dump()},
        request_id="req-none",
    )

    assert result.source == "unknown"
    assert result.equipment_id is None and result.guide is None and result.personalization is None
    assert result.match.status == "unknown"
    assert len(result.warnings) == 1
    assert "没能认出" in result.warnings[0] and "色块" in result.warnings[0]
    # 认不出就不再做个性化；Prompt 里必须写着这条路
    (identify,) = scripted.requests
    assert [call.step for call in meta.calls] == ["identify"]
    assert "name 写成“无法识别”" in identify.messages[0]["content"][1]["text"]


async def test_equipment_without_context_skips_personalization(core, seed_kbs):
    result, meta = await run_scenario(
        "equipment_recognition", core, {"image_base64": image_b64()}, request_id="req-ctx"
    )

    assert result.personalization is None
    assert [call.step for call in meta.calls] == ["identify"]


async def test_equipment_rule_caution_is_not_duplicated(scripted, seed_kbs, sample_context):
    model_caution = "你有肩峰撞击史，注意肩部负荷，可改用坐姿推胸器。"
    personalized = {**PERSONALIZATION, "cautions": [model_caution]}
    core = scripted.core([_dump(IDENTIFICATION), _dump(personalized)])

    result, _ = await run_scenario(
        "equipment_recognition",
        core,
        {"image_base64": image_b64(), "context": sample_context.model_dump()},
        request_id="req-dup",
    )

    # 模型已经针对同一个伤病关键词写过提醒：不再追加规则的那句
    assert result.personalization is not None
    assert result.personalization.cautions == [model_caution]


async def test_personalize_failure_keeps_guide(scripted, seed_kbs, sample_context):
    core = scripted.core([_dump(IDENTIFICATION), LLMError("模型调用失败: 限流", kind="rate_limit")])

    result, meta = await run_scenario(
        "equipment_recognition",
        core,
        {"image_base64": image_b64(), "context": sample_context.model_dump()},
        request_id="req-degrade",
    )

    assert result.source == "knowledge_base" and result.guide is not None
    assert result.personalization is None
    assert any("个性化" in warning for warning in result.warnings)
    assert [(call.step, call.status) for call in meta.calls] == [
        ("identify", "ok"), ("personalize", "error")
    ]


# ---------- coach_chat ----------


async def test_coach_chat_with_mock_client(core, seed_kbs, sample_context):
    snapshot = sample_context.model_dump()
    result, meta = await run_scenario(
        "coach_chat",
        core,
        {"messages": [{"role": "user", "content": "这周怎么安排？"}], "context": snapshot},
        request_id="req-3",
    )

    assert isinstance(result, CoachChatResult)
    assert result.reply == CHAT_TEXT
    assert result.summary is None and result.summary_updated is False  # 只有一条消息，不更新摘要
    assert [call.step for call in meta.calls] == ["reply"]
    assert (meta.scenario, meta.prompt_version) == ("coach_chat", "coach_chat@v1")
    # 回复里提到“刺痛”：代码层给出免责声明
    assert "pain_or_injury_mentioned" in result.safety_flags
    assert result.disclaimer is not None
    assert result.new_pain_areas == []  # 用户这次没说疼


@pytest.mark.parametrize(
    "payload", [chat_payload(history=5), chat_payload(history=0, summary="用户想增肌")]
)
async def test_coach_chat_updates_summary_for_long_or_summarized_chats(core, seed_kbs, payload):
    result, meta = await run_scenario("coach_chat", core, payload, request_id="req-4")

    assert result.summary_updated is True and result.summary == SUMMARY_TEXT
    assert [call.step for call in meta.calls] == ["reply", "summarize"]
    assert meta.calls[1].prompt_version == "conversation_summary@v1"


async def test_chat_messages_carry_profile_summary_and_history(scripted, seed_kbs, sample_context):
    core = scripted.core([CHAT_TEXT, SUMMARY_TEXT])
    payload = chat_payload(history=16, summary="之前的摘要", context=sample_context.model_dump())

    await run_scenario("coach_chat", core, payload, request_id="req-msg")

    reply, summarize = scripted.requests
    sent = reply.messages
    assert sent[0]["role"] == "system" and "肩峰撞击综合征" in sent[0]["content"]
    assert sent[1] == {"role": "system", "content": "【此前对话摘要】\n之前的摘要"}
    # 只带最近 12 条历史 + 最后一条用户消息
    assert len(sent) == 2 + 12 + 1
    assert sent[-1] == payload["messages"][-1]
    assert sent[-2] == payload["messages"][-2]
    assert sent[2] == payload["messages"][4]  # 16 条历史里最早的 4 条被截掉
    assert (reply.scenario, reply.step, reply.temperature) == ("coach_chat", "reply", 0.7)

    # 摘要输入：之前的摘要 + 逐行拼接的对话（含刚生成的回复）
    summary_prompt = summarize.messages[1]["content"]
    assert "之前的摘要" in summary_prompt
    assert "用户：第 1 句" in summary_prompt and "教练：第 2 句" in summary_prompt
    assert CHAT_TEXT in summary_prompt
    assert (summarize.scenario, summarize.step, summarize.temperature) == (
        "conversation_summary", "summarize", 0.2
    )


async def test_chat_safety_flags_come_from_code_rules(scripted, seed_kbs, sample_context):
    core = scripted.core(["好的，先休息两天，看看情况。", "先停下来休息。"])
    payload = {
        "messages": [{"role": "user", "content": "深蹲的时候膝盖疼，要不要去医院？"}],
        "context": sample_context.model_dump(),
    }

    # 回复里没有任何疼痛 / 医疗词，标记只来自用户原话
    result, meta = await run_scenario("coach_chat", core, payload, request_id="req-safe")

    assert result.safety_flags == ["pain_or_injury_mentioned", "medical_topic"]
    assert result.new_pain_areas == ["膝盖"]  # 档案里只有肩
    assert result.disclaimer is not None
    assert meta.advisories == []

    red_flag = {"messages": [{"role": "user", "content": "练到一半突然胸痛"}]}
    _, meta = await run_scenario("coach_chat", core, red_flag, request_id="req-safe")

    assert len(meta.advisories) == 1 and "就医" in meta.advisories[0]


async def test_summary_failure_does_not_lose_the_reply(scripted, seed_kbs):
    core = scripted.core([CHAT_TEXT, LLMError("模型调用失败: 超时", kind="timeout")])

    payload = chat_payload(history=5)
    result, meta = await run_scenario("coach_chat", core, payload, request_id="req-degrade")

    assert result.reply == CHAT_TEXT
    assert result.summary is None and result.summary_updated is False
    assert [(call.step, call.status) for call in meta.calls] == [
        ("reply", "ok"), ("summarize", "error")
    ]


async def test_model_failure_propagates_as_llm_error(scripted, seed_kbs):
    core = scripted.core([LLMError("模型调用失败: 超时", kind="timeout")])

    payload = {"image_base64": image_b64()}
    with pytest.raises(LLMError) as exc_info:
        await run_scenario("equipment_recognition", core, payload, request_id="req-fail")

    assert exc_info.value.kind == "timeout"


async def test_model_override_wins_over_payload_model(core, seed_kbs, sample_context):
    _, meta = await run_scenario(
        "training_extraction",
        core,
        {"text": "卧推 60kg 5x5", "model": "glm-5.3"},
        request_id="req-m",
        model_override="glm-5.4",
    )
    assert meta.model == "glm-5.4" and meta.calls[0].model == "glm-5.4"

    _, meta = await run_scenario(
        "training_extraction", core, {"text": "卧推 60kg 5x5", "model": "glm-5.3"}, request_id="req-m"
    )
    assert meta.model == "glm-5.3"

    # 器械场景：model 覆盖识别一步，personalize_model 覆盖个性化一步
    _, meta = await run_scenario(
        "equipment_recognition",
        core,
        {
            "image_base64": image_b64(),
            "model": "glm-5v-turbo",
            "personalize_model": "glm-5.4",
            "context": sample_context.model_dump(),
        },
        request_id="req-m",
    )
    assert [call.model for call in meta.calls] == ["glm-5v-turbo", "glm-5.4"]


# ---------- 输入校验 ----------


async def test_invalid_payload_raises_validation_error(core, seed_kbs):
    with pytest.raises(ValidationError):
        await run_scenario("training_extraction", core, {"text": ""}, request_id="req-v")
    with pytest.raises(ValidationError):
        await run_scenario("coach_chat", core, {"messages": []}, request_id="req-v")
    payload = {"image_base64": "x", "mime": "image/gif"}
    with pytest.raises(ValidationError):
        await run_scenario("equipment_recognition", core, payload, request_id="req-v")


async def test_last_message_must_be_user(core, seed_kbs):
    payload = {
        "messages": [
            {"role": "user", "content": "你好"},
            {"role": "assistant", "content": "你好，有什么可以帮你？"},
        ]
    }

    with pytest.raises(ValueError, match="最后一条消息必须是 user"):
        await run_scenario("coach_chat", core, payload, request_id="req-last")
    with pytest.raises(ValueError, match="最后一条消息必须是 user"):
        events = stream_scenario("coach_chat", core, payload, request_id="req-last")
        [event async for event in events]


async def test_broken_image_raises_value_error(core, seed_kbs):
    not_an_image = base64.b64encode(b"hello world").decode("ascii")

    with pytest.raises(ValueError, match="损坏"):
        await run_scenario(
            "equipment_recognition", core, {"image_base64": not_an_image}, request_id="req-img"
        )
    truncated = {"image_base64": image_b64(truncate=True)}
    with pytest.raises(ValueError):
        await run_scenario("equipment_recognition", core, truncated, request_id="req-img")


async def test_only_coach_chat_can_stream(core, seed_kbs):
    payloads = {
        "training_extraction": {"text": "卧推"},
        "equipment_recognition": {"image_base64": image_b64()},
    }
    for name, payload in payloads.items():
        with pytest.raises(ValueError, match="不支持流式"):
            events = stream_scenario(name, core, payload, request_id="req-s")
            [event async for event in events]


# ---------- 流式 ----------


async def test_stream_events_go_start_deltas_meta(core, seed_kbs, sample_context):
    snapshot = sample_context.model_dump()
    payload = {"messages": [{"role": "user", "content": "你好"}], "context": snapshot}

    stream = stream_scenario("coach_chat", core, payload, request_id="req-stream")
    events = [event async for event in stream]

    assert events[0] == {"type": "start", "request_id": "req-stream", "advisories": []}
    assert events[-1]["type"] == "meta"
    deltas = events[1:-1]
    assert deltas
    assert all(set(event) == {"type", "text"} and event["type"] == "delta" for event in deltas)
    assert "".join(event["text"] for event in deltas) == CHAT_TEXT
    meta = events[-1]
    assert (meta["request_id"], meta["scenario"], meta["prompt_version"]) == (
        "req-stream", "coach_chat", "coach_chat@v1"
    )
    assert (meta["summary"], meta["summary_updated"], meta["new_pain_areas"]) == (None, False, [])
    assert meta["calls"][0]["step"] == "reply"
    assert meta["disclaimer"] is not None


async def test_stream_start_carries_advisories_before_the_reply(core, seed_kbs):
    payload = {"messages": [{"role": "user", "content": "练到一半突然胸痛，喘不上气"}]}

    events = [
        event async for event in stream_scenario("coach_chat", core, payload, request_id="req-flag")
    ]

    assert "就医" in events[0]["advisories"][0]


async def test_stream_ends_with_error_event_when_model_fails(scripted, seed_kbs):
    core = scripted.core([LLMError("模型调用失败: 超时", kind="timeout")])

    stream = stream_scenario("coach_chat", core, chat_payload(), request_id="req-err")
    events = [event async for event in stream]

    assert events == [
        {"type": "start", "request_id": "req-err", "advisories": []},
        {"type": "error", "code": "llm_error", "message": "模型调用失败: 超时"},
    ]


# ---------- 图片预处理 ----------


def test_prepare_image_downsizes_and_reencodes_as_jpeg():
    data_url, info = prepare_image(image_b64(size=(3000, 1500)))

    assert (info["width"], info["height"]) == (1280, 640)
    assert data_url.startswith("data:image/jpeg;base64,")
    assert info["bytes"] == len(base64.b64decode(data_url.split(",", 1)[1]))


def test_prepare_image_keeps_small_images_and_flattens_transparency():
    png = "data:image/png;base64," + image_b64(fmt="PNG")
    url_png, info_png = prepare_image(png, mime="image/jpeg")
    url_rgba, _ = prepare_image(image_b64(fmt="PNG", mode="RGBA"))

    assert (info_png["width"], info_png["height"]) == (64, 48)  # 只缩不放
    assert url_png.startswith("data:image/jpeg;base64,")  # 以前缀里声明的类型为准
    for url in (url_png, url_rgba):
        image = Image.open(io.BytesIO(base64.b64decode(url.split(",", 1)[1])))
        assert (image.format, image.mode) == ("JPEG", "RGB")


@pytest.mark.parametrize(
    "bad",
    [
        base64.b64encode(b"hello world").decode("ascii"),  # 不是图片
        "",  # 空
        base64.b64encode(b"\x00" * (16 * 1024 * 1024)).decode("ascii"),  # 解开后超过 15 MB
    ],
)
def test_prepare_image_rejects_invalid_images(bad):
    with pytest.raises(ValueError):
        prepare_image(bad)


def test_prepare_image_rejects_truncated_and_unsupported_images():
    gif = "data:image/gif;base64," + base64.b64encode(b"GIF89a").decode("ascii")

    with pytest.raises(ValueError):
        prepare_image(image_b64(truncate=True))
    with pytest.raises(ValueError, match="不支持的图片格式"):
        prepare_image(gif)
