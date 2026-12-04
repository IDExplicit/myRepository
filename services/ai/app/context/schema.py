"""用户上下文快照：由 Java 业务后端从数据库组装，随每次 AI 请求传入。AI 服务自己不查业务库。"""
from __future__ import annotations

import datetime
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field


class _Base(BaseModel):
    # 后端新增的字段直接忽略，避免旧版 AI 服务整体校验失败
    model_config = ConfigDict(extra="ignore")


class InjuryNote(_Base):
    area: str = Field(description="部位，如“右肩”")
    description: str = Field(description="伤病名称或说明")
    status: Literal["active", "history"] = Field("history", description="active：当前存在；history：既往")
    medical_advice: str | None = Field(None, description="医嘱或禁忌")


class PainNote(_Base):
    area: str
    when: str | None = Field(None, description="出现时机，如“卧推底部”")
    severity: int | None = Field(None, ge=1, le=5)


class BodyMetrics(_Base):
    height_cm: float | None = None
    weight_kg: float | None = None
    body_fat_pct: float | None = None
    measured_on: datetime.date | None = None


class RecentSession(_Base):
    # 字段名 date 与类型同名，类型必须写成 datetime.date
    date: datetime.date
    name: str | None = None
    rpe: float | None = Field(None, ge=1, le=10)
    note: str | None = None


class MuscleVolume(_Base):
    muscle: str = Field(description="部位，如“胸”“背”")
    sessions: int = 0
    hard_sets: int = Field(0, description="正式组数，不含热身")


class UserContextSnapshot(_Base):
    nickname: str | None = None
    age: int | None = None
    sex: Literal["male", "female", "other"] | None = None
    goal: str | None = Field(None, description="增肌 / 减脂 / 力量 / 体能 / 体态改善")
    experience_level: str | None = Field(None, description="新手 / 初级 / 中级 / 高级")
    training_days_per_week: int | None = None
    session_length_min: int | None = None
    available_equipment: list[str] = []
    injuries: list[InjuryNote] = []
    pain_notes: list[PainNote] = []
    body_metrics: BodyMetrics | None = None
    recent_4_week_volume: list[MuscleVolume] = []
    recent_sessions: list[RecentSession] = []
    current_plan: str | None = None
    preferences: list[str] = Field([], description="饮食禁忌、训练偏好等")
    notes: str | None = None
