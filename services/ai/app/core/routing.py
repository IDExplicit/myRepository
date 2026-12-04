"""模型路由：场景 → 档位 → 具体模型，以及按官方定价估算单次费用。"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
from typing import Any

import yaml

MODELS_FILE = Path(__file__).with_name("models.yaml")


@dataclass(frozen=True)
class ModelInfo:
    model: str
    tier: str
    vision: bool
    # always：思考不可关闭；optional：可按需开启；unknown：待核实，按 optional 处理
    thinking: str
    input_price: float | None  # 元 / 百万 tokens
    output_price: float | None


@dataclass(frozen=True)
class RoutingConfig:
    models: dict[str, dict[str, Any]]
    tiers: dict[str, str]
    scenarios: dict[str, str]

    @classmethod
    def load(
        cls, path: Path | None = None, overrides: dict[str, str] | None = None
    ) -> RoutingConfig:
        raw = yaml.safe_load((path or MODELS_FILE).read_text(encoding="utf-8")) or {}
        tiers = dict(raw.get("tiers") or {})
        if overrides:
            tiers.update({tier: model for tier, model in overrides.items() if model})
        return cls(
            models=dict(raw.get("models") or {}),
            tiers=tiers,
            scenarios=dict(raw.get("scenarios") or {}),
        )

    def info_for(self, model: str, tier: str = "override") -> ModelInfo:
        meta = self.models.get(model, {})
        return ModelInfo(
            model=model,
            tier=tier,
            vision=bool(meta.get("vision")),
            thinking=str(meta.get("thinking", "unknown")),
            input_price=meta.get("input"),
            output_price=meta.get("output"),
        )

    def resolve(self, scenario: str, model_override: str | None = None) -> ModelInfo:
        tier = self.scenarios.get(scenario, "fast")
        model = (model_override or self.tiers.get(tier) or "").strip()
        if not model:
            raise KeyError(f"场景 {scenario!r} 没有可用模型，请检查 models.yaml 或 .env")
        return self.info_for(model, tier)

    def catalog(self) -> list[dict[str, Any]]:
        """全部模型及其能力，供调试台的下拉框使用。"""
        return [{"model": name, **meta} for name, meta in self.models.items()]


def cost_of(info: ModelInfo, prompt_tokens: int | None, completion_tokens: int | None) -> float | None:
    if None in (info.input_price, info.output_price, prompt_tokens, completion_tokens):
        return None
    assert info.input_price is not None and info.output_price is not None
    assert prompt_tokens is not None and completion_tokens is not None
    return round(
        (prompt_tokens * info.input_price + completion_tokens * info.output_price) / 1_000_000, 6
    )
