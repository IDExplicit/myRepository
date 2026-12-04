import json
from pathlib import Path

from app.core.llm import LLMRequest, estimate_tokens
from app.core.runner import Run
from app.schemas.equipment import EquipmentIdentification, Personalization
from app.schemas.extraction import ExtractedLog

DATA_DIR = Path(__file__).parents[1] / "app" / "knowledge" / "data"


def _request(core, scenario, step):
    return LLMRequest(
        messages=[{"role": "user", "content": "测试"}],
        scenario=scenario,
        step=step,
        prompt_version=f"{scenario}@test",
        info=core.resolve(scenario),
    )


async def test_mock_output_passes_schema_for_every_structured_scenario(core):
    run = Run("req-mock")

    log, _ = await core.structured(run, _request(core, "training_extraction", "extract"), ExtractedLog)
    identify, _ = await core.structured(run, _request(core, "equipment_identify", "identify"), EquipmentIdentification)
    personalize, _ = await core.structured(run, _request(core, "equipment_personalize", "personalize"), Personalization)

    assert len(log.exercises) == 3
    assert identify.confidence > 0
    assert isinstance(personalize.suitable, bool)


def test_mock_identification_matches_seed_knowledge_base():
    from app.core.mock import IDENTIFICATION

    data = json.loads((DATA_DIR / "equipment.json").read_text(encoding="utf-8"))
    names = {item["name"] for item in data["equipment"]}
    assert IDENTIFICATION["name"] in names


async def test_mock_stream_yields_deltas_then_final(core):
    run = Run("req-stream")

    events = [item async for item in core.stream(run, _request(core, "coach_chat", "reply"))]

    assert events[-1][0] == "final"
    assert all(kind == "delta" for kind, _ in events[:-1])
    assert len(events) > 3
    # 响应里标记为 mock 模型；调用记录里记的是配置的模型名
    assert events[-1][1].model.startswith("mock-")
    assert run.calls[-1].model == "glm-5.3-flashx"


def test_estimate_tokens_counts_chinese_and_ascii():
    assert estimate_tokens("你好") >= 1
    assert estimate_tokens("") == 1
    assert estimate_tokens("a" * 40) == 10
