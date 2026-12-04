"""场景注册表。HTTP 层、调试台、评测都只通过这里调用场景，不直接 import 具体的场景模块。"""
from __future__ import annotations

from collections.abc import AsyncIterator, Awaitable, Callable
from dataclasses import dataclass
from typing import Any

from pydantic import BaseModel

from app.core.runner import AICore
from app.scenarios.coach_chat import run_coach_chat, stream_coach_chat
from app.scenarios.equipment_recognition import run_equipment_recognition
from app.scenarios.training_extraction import run_training_extraction
from app.schemas.chat import CoachChatRequest, CoachChatResult
from app.schemas.common import RunMeta
from app.schemas.equipment import EquipmentRequest, EquipmentResult
from app.schemas.extraction import ExtractionRequest, TrainingLogResult

RunFunction = Callable[..., Awaitable[tuple[BaseModel, RunMeta]]]
StreamFunction = Callable[..., AsyncIterator[dict[str, Any]]]


@dataclass(frozen=True)
class Scenario:
    name: str
    title: str
    request_model: type[BaseModel]
    result_model: type[BaseModel]
    run: RunFunction
    # 目前只有私教对话支持流式
    stream: StreamFunction | None = None


def _define(
    name: str,
    title: str,
    request: type[BaseModel],
    result: type[BaseModel],
    run: RunFunction,
    stream: StreamFunction | None = None,
) -> Scenario:
    return Scenario(name, title, request, result, run, stream)


SCENARIOS: dict[str, Scenario] = {
    scenario.name: scenario
    for scenario in (
        _define(
            "training_extraction", "训练记录抽取",
            ExtractionRequest, TrainingLogResult, run_training_extraction,
        ),
        _define(
            "equipment_recognition", "器械识别",
            EquipmentRequest, EquipmentResult, run_equipment_recognition,
        ),
        _define(
            "coach_chat", "私教对话",
            CoachChatRequest, CoachChatResult, run_coach_chat, stream_coach_chat,
        ),
    )
}


def _scenario(name: str) -> Scenario:
    try:
        return SCENARIOS[name]
    except KeyError:
        raise KeyError(f"未注册的场景：{name!r}") from None


async def run_scenario(
    name: str, core: AICore, payload: dict, *, request_id: str, model_override: str | None = None
) -> tuple[BaseModel, RunMeta]:
    """按场景的请求模型校验 payload（非法时抛 pydantic.ValidationError），返回 (结果模型实例, RunMeta)。"""
    scenario = _scenario(name)
    request = scenario.request_model.model_validate(payload)
    return await scenario.run(core, request, request_id=request_id, model_override=model_override)


async def stream_scenario(
    name: str, core: AICore, payload: dict, *, request_id: str, model_override: str | None = None
) -> AsyncIterator[dict[str, Any]]:
    """仅 coach_chat 支持；其他场景抛 ValueError。产出接口约定第 6 节定义的 SSE 事件 dict。"""
    scenario = _scenario(name)
    if scenario.stream is None:
        raise ValueError(f"场景 {name!r} 不支持流式输出")
    request = scenario.request_model.model_validate(payload)
    assert scenario.stream is not None
    async for event in scenario.stream(
        core, request, request_id=request_id, model_override=model_override
    ):
        yield event


def scenario_names() -> list[str]:
    return list(SCENARIOS)


def scenario_title(name: str) -> str:
    return _scenario(name).title


def request_model(name: str) -> type[BaseModel]:
    """ExtractionRequest / EquipmentRequest / CoachChatRequest"""
    return _scenario(name).request_model


def result_model(name: str) -> type[BaseModel]:
    """TrainingLogResult / EquipmentResult / CoachChatResult"""
    return _scenario(name).result_model


__all__ = [
    "SCENARIOS",
    "Scenario",
    "request_model",
    "result_model",
    "run_scenario",
    "scenario_names",
    "scenario_title",
    "stream_scenario",
]
