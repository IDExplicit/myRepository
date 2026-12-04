"""器械识别：模型只负责“看出是什么”（感知），知识库负责“怎么用”（知识），模型再结合档案做个性化（表达）。"""
from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

from app.context.schema import UserContextSnapshot
from app.schemas.common import MatchInfo


class _Base(BaseModel):
    model_config = ConfigDict(extra="ignore")


class Candidate(_Base):
    name: str
    confidence: float = Field(0, ge=0, le=1)


class EquipmentIdentification(_Base):
    """视觉模型的输出。"""

    name: str = Field(description="器械的中文通用名称")
    category: str | None = None
    confidence: float = Field(0, ge=0, le=1, description="识别把握，0–1")
    visible_parts: list[str] = Field([], description="画面中能确认的结构特征")
    candidates: list[Candidate] = Field([], description="不确定时的候选器械")
    description: str | None = None


class Personalization(_Base):
    """结合用户档案后的个性化提示，文本模型的输出。"""

    suitable: bool = Field(True, description="以用户目前的伤病情况是否适合使用")
    personal_notes: list[str] = []
    modifications: list[str] = Field([], description="针对用户的调整建议")
    cautions: list[str] = Field([], description="需要立即停止并注意的情况")


class CommonError(_Base):
    error: str
    fix: str
    short_term_risk: str = Field("", description="短期不适风险")
    long_term_risk: str = Field("", description="长期慢性损伤隐患")


class Alternative(_Base):
    name: str
    reason: str


class Guide(_Base):
    """来自知识库的使用资料；未收录时为空。"""

    setup: list[str] = Field([], description="体位摆放与器械调节")
    steps: list[str] = Field([], description="动作流程")
    breathing: str | None = Field(None, description="呼吸节奏")
    common_errors: list[CommonError] = Field([], description="常见代偿错误")
    alternatives: list[Alternative] = Field([], description="伤病适配的替代方案")
    variations: dict[str, str] = Field({}, description="难度变式：easier / harder")


class EquipmentResult(_Base):
    identification: EquipmentIdentification
    equipment_id: str | None = Field(None, description="知识库 ID；未收录时为 null")
    canonical_name: str = Field(description="知识库标准名称；未收录时等于识别名称")
    source: Literal["knowledge_base", "model_only", "unknown"] = Field(
        description="knowledge_base：资料来自知识库；model_only：知识库未收录，内容由模型生成，未经核对；"
        "unknown：模型没能认出器械（不是健身器械、太模糊等），没有可用资料"
    )
    match: MatchInfo
    category: str | None = None
    target_muscles: list[str] = []
    guide: Guide | None = None
    personalization: Personalization | None = None
    warnings: list[str] = []


class EquipmentRequest(_Base):
    image_base64: str = Field(description="图片 base64，可带 data:image/jpeg;base64, 前缀")
    mime: Literal["image/jpeg", "image/png", "image/webp"] = "image/jpeg"
    user_hint: str | None = Field(None, max_length=200, description="用户的补充说明")
    context: UserContextSnapshot | None = None
    model: str | None = Field(None, description="覆盖识别步骤使用的模型")
    personalize_model: str | None = Field(None, description="覆盖个性化步骤使用的模型")
