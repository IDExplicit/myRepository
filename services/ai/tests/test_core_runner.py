import json

import pytest

from app.core.call_log import CallLog
from app.core.llm import LLMError, LLMRequest, LLMResponse
from app.core.mock import EXTRACTION
from app.core.routing import RoutingConfig, cost_of
from app.core.runner import AICore, Run
from app.schemas.extraction import ExtractedLog

VALID = json.dumps(EXTRACTION, ensure_ascii=False)


class ScriptedClient:
    """按顺序返回预设内容，用来模拟模型的各种表现。"""

    def __init__(self, outputs):
        self.outputs = list(outputs)
        self.requests = []

    async def complete(self, req):
        self.requests.append(req)
        output = self.outputs.pop(0)
        if isinstance(output, Exception):
            raise output
        return LLMResponse(content=output, model="fake", prompt_tokens=100, completion_tokens=50, latency_ms=1)

    async def stream(self, req):
        raise NotImplementedError


def _request(core, scenario="training_extraction", step="extract"):
    return LLMRequest(
        messages=[{"role": "user", "content": "测试"}],
        scenario=scenario,
        step=step,
        prompt_version=f"{scenario}@test",
        info=core.resolve(scenario),
    )


async def test_structured_repairs_invalid_output_once(routing, call_log):
    client = ScriptedClient(['{"session": {}, "exercises": "写错了"}', VALID])
    core = AICore(client, routing, call_log, provider="mock")
    run = Run("req-1")

    obj, resp = await core.structured(run, _request(core), ExtractedLog)

    assert obj.exercises[0].raw_name == "卧推"
    assert resp.content == VALID
    # 第一次不合格，第二次带着错误说明重试
    assert [c.step for c in run.calls] == ["extract", "extract.repair1"]
    assert "没有通过校验" in client.requests[1].messages[-1]["content"]
    assert client.requests[1].messages[-2] == {"role": "assistant", "content": '{"session": {}, "exercises": "写错了"}'}
    rows = CallLog(call_log.path).recent()
    assert len(rows) == 2


async def test_structured_gives_up_after_repairs(routing, call_log):
    client = ScriptedClient(["不是 JSON", "还是不是 JSON"])
    core = AICore(client, routing, call_log, max_repairs=1)
    run = Run("req-2")

    with pytest.raises(LLMError) as exc_info:
        await core.structured(run, _request(core), ExtractedLog)

    assert exc_info.value.kind == "structured_output"
    assert len(run.calls) == 2


async def test_client_error_is_recorded_and_raised(routing, call_log):
    client = ScriptedClient([LLMError("模型调用失败: 超时", kind="timeout")])
    core = AICore(client, routing, call_log)

    with pytest.raises(LLMError):
        await core.complete(Run("req-3"), _request(core))

    rows = CallLog(call_log.path).recent()
    assert rows[0]["status"] == "error"
    assert "超时" in rows[0]["error"]
    assert rows[0]["request_id"] == "req-3"


async def test_stream_records_final_response(core):
    run = Run("req-4")
    req = _request(core, scenario="coach_chat", step="reply")

    events = [item async for item in core.stream(run, req)]

    assert events[-1][0] == "final"
    assert "".join(text for kind, text in events[:-1]) == events[-1][1].content
    assert run.calls[-1].status == "ok"
    assert run.calls[-1].completion_tokens is not None


def test_cost_uses_official_prices(routing):
    info = routing.info_for("glm-4.6v")
    assert info.input_price == 1 and info.output_price == 3
    assert cost_of(info, 1_000_000, 1_000_000) == 4.0
    assert cost_of(routing.info_for("unknown-model"), 10, 10) is None


async def test_log_failure_does_not_break_request(routing):
    class BrokenLog:
        def insert(self, entry):
            raise RuntimeError("disk full")

    client = ScriptedClient([VALID])
    core = AICore(client, routing, BrokenLog())
    run = Run("req-5")

    obj, _ = await core.structured(run, _request(core), ExtractedLog)

    assert isinstance(obj, ExtractedLog)
    assert len(run.calls) == 1


def test_tier_override_changes_model():
    config = RoutingConfig.load(overrides={"strong": "glm-5.3"})
    assert config.resolve("judge").model == "glm-5.3"
    # 其他档位不受影响
    assert config.resolve("coach_chat").model == "glm-5.3-flashx"


def test_default_routing_matches_design():
    config = RoutingConfig.load()
    # 2026-12-04 的付费模型评测里，fast 档的 glm-5.3-flashx 速度最快、准确率与旗舰持平
    extraction = config.resolve("training_extraction")
    assert extraction.model == "glm-5.3-flashx"
    assert config.resolve("coach_chat").model == "glm-5.3-flashx"
    identify = config.resolve("equipment_identify")
    assert identify.model == "glm-5.3-flashx" and identify.vision is True
    assert config.resolve("judge").model == "glm-5.4"
    assert config.resolve("coach_chat", "glm-5.4").model == "glm-5.4"


def test_every_routed_model_is_in_price_table():
    config = RoutingConfig.load()
    for scenario in config.scenarios:
        assert config.resolve(scenario).model in config.models, scenario


def test_missing_model_raises_key_error():
    with pytest.raises(KeyError):
        RoutingConfig(models={}, tiers={}, scenarios={}).resolve("training_extraction")
