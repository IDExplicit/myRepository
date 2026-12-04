"""训练记录抽取：模型输出的原始结构（ExtractedLog）与代码处理后的结果（TrainingLogResult）。

原则：模型只负责“读懂原话”，数字按原话记录；换算、归一化、日期解析这些确定性的工作全部由代码完成。
"""
from __future__ import annotations

import datetime
import json
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field

from app.context.schema import UserContextSnapshot
from app.schemas.common import MatchInfo

SetType = Literal["normal", "warmup", "bodyweight", "dropset", "failure", "timed", "distance"]


class _Base(BaseModel):
    # 模型多输出的字段直接忽略，避免整体校验失败
    model_config = ConfigDict(extra="ignore")


class SetItem(_Base):
    weight: float | None = Field(None, description="重量数值，按原话记录，不换算")
    unit: Literal["kg", "lb"] | None = Field(None, description="重量单位，默认 kg")
    reps: int | None = Field(None, description="次数")
    rpe: float | None = Field(None, ge=1, le=10, description="主观强度，仅在用户提到时填写")
    set_type: SetType = Field("normal", description="组类型")
    duration_sec: int | None = Field(None, description="时长类动作的秒数")
    distance_m: int | None = Field(None, description="有氧距离，米")
    note: str | None = None


class ExerciseItem(_Base):
    raw_name: str = Field(description="动作名称，保留用户原话")
    sets: list[SetItem] = []
    note: str | None = None


class SorenessItem(_Base):
    area: str
    severity: int | None = Field(None, ge=1, le=5)
    note: str | None = None


class SessionInfo(_Base):
    name: str | None = Field(None, description="训练名称，如“上肢推”")
    date_text: str | None = Field(None, description="用户提到的日期原话，如“昨天”；不要推算")
    duration_min: int | None = None
    body_parts: list[str] = []
    location: str | None = None
    session_rpe: float | None = Field(None, ge=1, le=10)


class BodyFeedback(_Base):
    soreness: list[SorenessItem] = []
    energy: int | None = Field(None, ge=1, le=5)
    sleep_hours: float | None = Field(None, ge=0, le=24)
    sleep_quality: int | None = Field(None, ge=1, le=5)
    notes: str | None = None


class ExtractedLog(_Base):
    """模型直接输出的结构。"""

    session: SessionInfo
    exercises: list[ExerciseItem]
    feedback: BodyFeedback = Field(default_factory=BodyFeedback)
    ambiguous: list[str] = Field([], description="无法确定含义的内容")


class ProcessedSet(_Base):
    weight_kg: float | None = Field(None, description="换算后的公斤重量；自重或未说明为 null")
    unit_converted: bool = Field(False, description="是否由磅换算而来")
    reps: int | None = None
    rpe: float | None = Field(None, ge=1, le=10)
    set_type: SetType = "normal"
    duration_sec: int | None = None
    distance_m: int | None = None
    note: str | None = None


class ProcessedExercise(_Base):
    raw_name: str
    exercise_id: str | None = Field(None, description="动作库 ID；未收录时为 null")
    name: str = Field(description="标准名称；未收录时等于原话")
    match: MatchInfo
    muscles: list[str] = []
    caution: str | None = Field(None, description="结合用户档案给出的伤病提醒")
    sets: list[ProcessedSet] = []
    note: str | None = None


class ProcessedSession(_Base):
    # 注意：字段名 date 与类型同名，类型必须写成 datetime.date，否则注解会解析到字段自身
    date: datetime.date | None = Field(None, description="由代码根据 today 解析出的日期")
    date_text: str | None = None
    name: str | None = None
    duration_min: int | None = None
    body_parts: list[str] = []
    location: str | None = None
    session_rpe: float | None = Field(None, ge=1, le=10)


class TrainingLogResult(_Base):
    """代码处理后的结果，业务后端以它为准入库。"""

    session: ProcessedSession
    exercises: list[ProcessedExercise]
    feedback: BodyFeedback
    warnings: list[str] = Field([], description="代码产生的提示：单位换算、未收录动作等")
    unresolved: list[str] = Field([], description="模型无法确定的内容，前端应让用户确认")


class ExtractionRequest(_Base):
    text: str = Field(min_length=1, max_length=4000)
    today: datetime.date | None = Field(None, description="用于解析“昨天”“周三”等相对日期")
    context: UserContextSnapshot | None = Field(None, description="用户档案，用于给出伤病提醒")
    model: str | None = Field(None, description="覆盖默认模型")


def _example_set(weight: float, reps: int) -> dict[str, Any]:
    return {"weight": weight, "unit": "kg", "reps": reps, "rpe": None, "set_type": "normal",
            "duration_sec": None, "distance_m": None, "note": None}


def _example_output() -> str:
    """给模型看的输出示例。生成后立刻用 ExtractedLog 校验，保证示例和结构永远一致。"""

    def exercise(raw_name: str, weight: float | None, reps: int | None, count: int) -> str:
        if count == 0:
            return f'    {{"raw_name": "{raw_name}", "sets": [], "note": null}}'
        sets = ",\n".join("      " + json.dumps(_example_set(weight, reps), ensure_ascii=False) for _ in range(count))
        return f'    {{"raw_name": "{raw_name}", "sets": [\n{sets}\n    ], "note": null}}'

    session = {"name": "背", "date_text": "昨天", "duration_min": None, "body_parts": ["背"],
               "location": None, "session_rpe": None}
    feedback = {"soreness": [{"area": "下背", "severity": 2, "note": "有点酸"}], "energy": None,
                "sleep_hours": None, "sleep_quality": None, "notes": None}
    lines = [
        "{",
        "  " + json.dumps("session", ensure_ascii=False) + ": " + json.dumps(session, ensure_ascii=False) + ",",
        '  "exercises": [',
        exercise("高位下拉", 50, 10, 4) + ",",
        exercise("坐姿划船", 45, 12, 3) + ",",
        exercise("面拉", None, None, 0),
        "  ],",
        "  " + json.dumps("feedback", ensure_ascii=False) + ": " + json.dumps(feedback, ensure_ascii=False) + ",",
        "  " + json.dumps("ambiguous", ensure_ascii=False) + ": " + json.dumps(["面拉没有记录组数和次数"], ensure_ascii=False),
        "}",
    ]
    text = "\n".join(lines)
    ExtractedLog.model_validate(json.loads(text))
    return text


EXAMPLE_OUTPUT = _example_output()
