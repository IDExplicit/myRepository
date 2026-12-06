"""各场景共用的数据结构。"""
from __future__ import annotations

from typing import Generic, Literal, TypeVar

from pydantic import BaseModel, Field

# exact：标准名 / alias：别名 / fuzzy：模糊匹配 / ambiguous：多个候选 / unknown：未收录
MatchStatus = Literal["exact", "alias", "fuzzy", "ambiguous", "unknown"]


class CandidateRef(BaseModel):
    """有歧义时的候选动作。带上 ID，用户选中后业务后端就能直接入库。

    muscles 和 caution 是「选了它之后该入库的值」：动作匹配时由场景层按动作库和用户档案填好
    （器械匹配没有这两项，muscles 留空）。这样用户选中候选后前端直接取用，不用再问 AI 服务一次。
    """

    id: str
    name: str
    muscles: list[str] = Field(default_factory=list)
    caution: str | None = None


class MatchInfo(BaseModel):
    """知识库匹配结果。ambiguous 时 candidates 给出候选，前端应让用户选择。"""

    id: str | None = None
    name: str
    status: MatchStatus
    score: float = Field(0, ge=0, le=1)
    candidates: list[CandidateRef] = []


class CallInfo(BaseModel):
    """一次模型调用的摘要，随响应返回给调试台。"""

    step: str
    model: str
    tier: str
    prompt_version: str | None = None
    attempt: int = 1
    status: str
    latency_ms: int | None = None
    prompt_tokens: int | None = None
    completion_tokens: int | None = None
    cost_yuan: float | None = None
    prompt: str | None = None
    output: str | None = None
    error: str | None = None


class RunMeta(BaseModel):
    request_id: str
    scenario: str
    prompt_version: str
    model: str | None = None
    provider: str
    safety_flags: list[str] = []
    advisories: list[str] = []
    calls: list[CallInfo] = []


T = TypeVar("T")


class Envelope(BaseModel, Generic[T]):
    """所有接口的统一响应：data 是场景结果，meta 是这次执行的调用信息。"""

    data: T
    meta: RunMeta


class ApiError(BaseModel):
    code: str
    message: str
    request_id: str | None = None
