"""测试夹具：全部离线，不访问真实模型。"""
from __future__ import annotations

import json
from pathlib import Path

import pytest

from app.context.schema import UserContextSnapshot
from app.core.call_log import CallLog
from app.core.llm import MockClient
from app.core.routing import RoutingConfig
from app.core.runner import AICore

FIXTURES_DIR = Path(__file__).parents[1] / "app" / "context" / "fixtures"


@pytest.fixture
def settings(tmp_path):
    from app.settings import Settings

    return Settings(
        zhipu_api_key="",
        llm_provider="mock",
        db_path=tmp_path / "calls.db",
        eval_results_dir=tmp_path / "evals",
        playground_enabled=True,
    )


@pytest.fixture
def routing():
    return RoutingConfig.load()


@pytest.fixture
def call_log(settings):
    log = CallLog(settings.db_path)
    log.init()
    return log


@pytest.fixture
def core(routing, call_log):
    return AICore(MockClient(), routing, call_log, provider="mock")


@pytest.fixture
def sample_context():
    raw = json.loads((FIXTURES_DIR / "sample_user.json").read_text(encoding="utf-8"))
    return UserContextSnapshot.model_validate(raw)


@pytest.fixture
def app(settings, core):
    """完整的 FastAPI 应用：注入 mock 的 core 和临时配置，不依赖 .env 和本地数据库。"""
    from app.main import create_app

    return create_app(settings=settings, core=core)


@pytest.fixture
def client(app, settings):
    """带内部令牌的测试客户端。要测“没有令牌 / 令牌错误”时，自己建一个不带令牌的 TestClient。"""
    from fastapi.testclient import TestClient

    return TestClient(app, headers={"X-Internal-Token": settings.ai_internal_token})
