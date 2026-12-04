"""私教对话。"""
from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

from app.context.schema import UserContextSnapshot


class _Base(BaseModel):
    model_config = ConfigDict(extra="ignore")


class ChatMessage(_Base):
    role: Literal["user", "assistant"]
    content: str = Field(min_length=1, max_length=4000)


class CoachChatRequest(_Base):
    # 最后一条必须是 user
    messages: list[ChatMessage] = Field(min_length=1, max_length=60)
    context: UserContextSnapshot | None = None
    summary: str | None = Field(None, description="更早对话的滚动摘要，由业务后端保存并回传")
    model: str | None = Field(None, description="覆盖默认模型")


class CoachChatResult(_Base):
    reply: str
    summary: str | None = Field(None, description="对话变长时返回新的滚动摘要，业务后端保存后下次回传")
    summary_updated: bool = False
    safety_flags: list[str] = Field([], description="pain_or_injury_mentioned / medical_topic")
    new_pain_areas: list[str] = Field([], description="这次新提到的疼痛部位，提示用户更新档案")
    disclaimer: str | None = Field(None, description="涉及疼痛或医疗话题时返回的免责声明")
