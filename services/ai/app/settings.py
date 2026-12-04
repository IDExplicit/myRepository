"""AI 服务配置：全部来自环境变量或 services/ai/.env，不写死在代码里。"""
from __future__ import annotations

from functools import lru_cache
from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict

SERVICE_ROOT = Path(__file__).resolve().parents[1]
REPO_ROOT = SERVICE_ROOT.parents[1]
DATA_DIR = REPO_ROOT / "data"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=(SERVICE_ROOT / ".env",),
        env_file_encoding="utf-8",
        extra="ignore",
    )

    zhipu_api_key: str = ""
    zhipu_base_url: str = "https://open.bigmodel.cn/api/paas/v4"
    # openai_compat：真实调用智谱；mock：离线假数据，用于测试和调试台演示
    llm_provider: str = "openai_compat"

    # 留空则使用 app/core/models.yaml 里的默认模型
    model_fast: str = ""
    model_strong: str = ""
    model_free_text: str = ""
    model_free_vision: str = ""
    model_vision: str = ""

    # 免费模型在高峰期单次抽取可能超过 90 秒；超时放弃后服务端还在生成、占着并发名额，所以宁可多等
    request_timeout_s: float = 180.0
    # 限流（429）的重试次数，每次等待逐次翻倍。只用免费模型时 1305 很常见，建议在 .env 里设 MAX_RETRIES=5
    max_retries: int = 3
    max_repairs: int = 1
    json_mode: bool = True

    ai_internal_token: str = "dev-internal-token"
    playground_enabled: bool = True
    log_level: str = "INFO"

    db_path: Path = DATA_DIR / "ai" / "calls.db"
    eval_results_dir: Path = DATA_DIR / "evals" / "results"
    image_library_dir: Path = DATA_DIR / "images" / "equipment"

    @property
    def has_api_key(self) -> bool:
        return bool(self.zhipu_api_key.strip())

    @property
    def effective_provider(self) -> str:
        """没配置 Key 时自动退回 mock，保证服务总能启动。"""
        if self.llm_provider.strip().lower() == "mock" or not self.has_api_key:
            return "mock"
        return "openai_compat"

    def tier_overrides(self) -> dict[str, str]:
        raw = {
            "fast": self.model_fast,
            "strong": self.model_strong,
            "free_text": self.model_free_text,
            "free_vision": self.model_free_vision,
            "vision": self.model_vision,
        }
        return {tier: model.strip() for tier, model in raw.items() if model.strip()}


@lru_cache
def get_settings() -> Settings:
    return Settings()
