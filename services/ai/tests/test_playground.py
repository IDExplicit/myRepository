"""调试台接口：全部离线。app.scenarios 用假函数替换，不依赖同事的实现进度。"""
from __future__ import annotations

import datetime
import json
import re
import subprocess
import sys
from pathlib import Path
from typing import Any

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient
from pydantic import ValidationError

from app import scenarios
from app.context.schema import UserContextSnapshot
from app.core.call_log import CallLogEntry
from app.core.llm import LLMError
from app.core.runner import AICore
from app.playground.routes import router
from app.prompts.registry import CURRENT
from app.schemas.common import CallInfo, RunMeta
from app.schemas.extraction import (
    BodyFeedback,
    ExtractionRequest,
    ProcessedSession,
    TrainingLogResult,
)

SERVICE_DIR = Path(__file__).parents[1]
JSON_HEADERS = {"Content-Type": "application/json"}

# 页面各区域依赖的元素 id：JS 靠它们找节点，改了名字页面就会失效
PAGE_IDS = [
    # 顶部状态栏
    "mode-badge",
    "key-status",
    # 左侧栏
    "ctx-textarea",
    "ctx-status",
    "ctx-load-sample",
    "ctx-clear",
    "model-select",
    "model-hint",
    # 标签页
    "tab-extract",
    "tab-equipment",
    "tab-chat",
    "panel-extract",
    "panel-equipment",
    "panel-chat",
    # 训练抽取
    "extract-text",
    "extract-date",
    "extract-sample",
    "extract-run",
    "extract-result",
    # 器械识别
    "equip-dropzone",
    "equip-file",
    "equip-preview",
    "equip-file-info",
    "equip-hint",
    "equip-model-warning",
    "equip-run",
    "equip-result",
    # 私教对话
    "chat-messages",
    "chat-input",
    "chat-send",
    "chat-clear",
    # 本次调用 / 最近调用 / 用量统计 / 提示
    "calls-meta",
    "calls-list",
    "recent-tbody",
    "recent-refresh",
    "stats-days",
    "stats-tbody",
    "notice-area",
]

STREAM_EVENTS: list[dict[str, Any]] = [
    {"type": "start", "request_id": "req-1", "advisories": ["你描述的情况可能需要及时就医评估"]},
    {"type": "delta", "text": "从你档案看，"},
    {"type": "delta", "text": "目标是增肌。\n1. 推类动作收肘；"},
    {
        "type": "meta",
        "request_id": "req-1",
        "prompt_version": "coach_chat@v1",
        "model": "glm-5.3-flash",
        "provider": "mock",
        "calls": [
            CallInfo(
                step="reply",
                model="glm-5.3-flash",
                tier="fast",
                prompt_version="coach_chat@v1",
                status="ok",
                latency_ms=120,
                prompt_tokens=300,
                completion_tokens=80,
            ).model_dump(mode="json")
        ],
        "summary": None,
        "summary_updated": False,
        "safety_flags": [],
        "new_pain_areas": [],
        "disclaimer": None,
    },
]

# 放在事件列表里表示“输出到一半时出错”
FAIL = object()


class FakeScenario:
    """替换 app.scenarios 的两个入口：记录收到的参数，按需返回结果或抛错。"""

    def __init__(self) -> None:
        self.run_args: list[dict[str, Any]] = []
        self.stream_args: list[dict[str, Any]] = []
        self.run_error: Exception | None = None
        self.stream_error: Exception | None = None
        self.events: list[Any] = []

    async def run(
        self,
        name: str,
        core: AICore,
        payload: dict[str, Any],
        *,
        request_id: str,
        model_override: str | None = None,
    ) -> tuple[TrainingLogResult, RunMeta]:
        self.run_args.append(
            {
                "name": name,
                "core": core,
                "payload": payload,
                "request_id": request_id,
                "model_override": model_override,
            }
        )
        if self.run_error is not None:
            raise self.run_error
        result = TrainingLogResult(
            session=ProcessedSession(date=datetime.date(2026, 12, 3), name="上肢推"),
            exercises=[],
            feedback=BodyFeedback(),
        )
        meta = RunMeta(
            request_id=request_id,
            scenario=name,
            prompt_version="training_extraction@v1",
            model="fake-model",
            provider="mock",
            calls=[CallInfo(step="extract", model="fake-model", tier="free_text", status="ok")],
        )
        return result, meta

    async def stream(
        self,
        name: str,
        core: AICore,
        payload: dict[str, Any],
        *,
        request_id: str,
        model_override: str | None = None,
    ):
        self.stream_args.append(
            {
                "name": name,
                "core": core,
                "payload": payload,
                "request_id": request_id,
                "model_override": model_override,
            }
        )
        for event in self.events:
            if event is FAIL:
                raise self.stream_error
            yield event


def _make_client(settings, core) -> TestClient:
    # 不经过 app.main：调试台要能脱离主应用单独挂载和测试
    app = FastAPI()
    app.include_router(router)
    app.state.settings = settings
    app.state.core = core
    return TestClient(app)


def _sse_body(events: list[dict[str, Any]]) -> str:
    return "".join(f"data: {json.dumps(event, ensure_ascii=False)}\n\n" for event in events)


def _parse_sse(text: str) -> list[dict[str, Any]]:
    return [json.loads(frame[len("data: ") :]) for frame in text.split("\n\n") if frame]


@pytest.fixture
def client(settings, core):
    return _make_client(settings, core)


@pytest.fixture
def fake(monkeypatch):
    fake = FakeScenario()
    # 场景包可能还没实现这两个函数，raising=False 让测试不依赖它的进度
    monkeypatch.setattr(scenarios, "run_scenario", fake.run, raising=False)
    monkeypatch.setattr(scenarios, "stream_scenario", fake.stream, raising=False)
    return fake


# ---------- 页面 ----------


def test_page_is_served_with_every_key_element(client):
    response = client.get("/playground")

    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/html")
    assert response.headers["cache-control"] == "no-cache"
    assert "/playground/static/app.js" in response.text
    assert 'href="/internal/docs"' in response.text
    ids = re.findall(r'\bid="([^"]+)"', response.text)
    assert len(ids) == len(set(ids)), "页面元素 id 不能重复"
    assert set(PAGE_IDS) <= set(ids), f"页面缺少元素 id：{sorted(set(PAGE_IDS) - set(ids))}"


def test_static_assets_are_served_with_explicit_mime_types(client):
    script = client.get("/playground/static/app.js")
    style = client.get("/playground/static/style.css")

    assert script.status_code == 200
    assert script.headers["content-type"].startswith("text/javascript")
    assert style.status_code == 200 and style.headers["content-type"].startswith("text/css")
    # 只放行页面自己的两个文件
    assert client.get("/playground/static/routes.py").status_code == 404
    assert client.get("/playground/static/unknown.txt").status_code == 404


# ---------- 配置与示例档案 ----------


def test_config_describes_routing_and_provider(client, routing):
    config = client.get("/playground/api/config").json()

    assert config["provider"] == "mock"
    assert config["mock"] is True
    assert config["has_key"] is False
    assert config["base_url"]
    assert config["models"] == routing.catalog()
    assert config["tiers"] == routing.tiers
    assert config["scenarios"] == routing.scenarios
    assert config["prompt_versions"] == CURRENT
    glm = next(item for item in config["models"] if item["model"] == "glm-5.4")
    assert {"model", "input", "output", "thinking", "vision", "note"} <= set(glm)


def test_config_reports_live_mode_when_key_is_present(settings, core):
    settings.llm_provider = "openai_compat"
    settings.zhipu_api_key = "sk-offline-test"

    config = _make_client(settings, core).get("/playground/api/config").json()

    assert config["provider"] == "openai_compat"
    assert config["mock"] is False
    assert config["has_key"] is True


def test_sample_context_validates_as_snapshot(client, sample_context):
    data = client.get("/playground/api/sample-context").json()

    snapshot = UserContextSnapshot.model_validate(data)
    assert snapshot.nickname == sample_context.nickname
    assert snapshot.injuries


# ---------- 调用日志 ----------


def test_recent_calls_and_stats_report_the_call_log(client, core):
    assert client.get("/playground/api/recent-calls").json() == {"calls": []}
    assert client.get("/playground/api/stats?days=7").json() == {"stats": []}

    core.call_log.insert(
        CallLogEntry.now(
            scenario="training_extraction",
            step="extract",
            request_id="req-a",
            model="glm-4.7-flash",
            status="ok",
            latency_ms=12,
            prompt_tokens=100,
            completion_tokens=50,
            cost_yuan=0.0,
        )
    )
    core.call_log.insert(
        CallLogEntry.now(
            scenario="coach_chat",
            step="reply",
            request_id="req-b",
            model="glm-5.3-flash",
            status="error",
            error="超时",
        )
    )

    calls = client.get("/playground/api/recent-calls").json()["calls"]
    assert [call["request_id"] for call in calls] == ["req-b", "req-a"]  # 最新的在前
    # 列以 CallLog.recent() 的 _LIST_FIELDS 为准（不含 attempt 和 Prompt / 输出正文）
    assert set(calls[0]) == {
        "id",
        "ts",
        "request_id",
        "scenario",
        "step",
        "prompt_version",
        "tier",
        "model",
        "status",
        "latency_ms",
        "prompt_tokens",
        "completion_tokens",
        "cost_yuan",
        "error",
    }
    assert calls[0]["status"] == "error" and calls[0]["error"] == "超时"
    assert len(client.get("/playground/api/recent-calls?limit=1").json()["calls"]) == 1

    stats = client.get("/playground/api/stats?days=30").json()["stats"]
    assert {(row["scenario"], row["model"]) for row in stats} == {
        ("training_extraction", "glm-4.7-flash"),
        ("coach_chat", "glm-5.3-flash"),
    }
    assert {
        "scenario",
        "model",
        "calls",
        "ok_calls",
        "avg_latency_ms",
        "prompt_tokens",
        "completion_tokens",
        "cost_yuan",
    } <= set(stats[0])
    assert next(row for row in stats if row["scenario"] == "coach_chat")["ok_calls"] == 0


def test_log_queries_never_fail(settings, core):
    class BrokenLog:
        def recent(self, limit: int = 50) -> list[dict]:
            raise RuntimeError("disk full")

        def stats(self, days: int = 30) -> list[dict]:
            raise RuntimeError("disk full")

    client = _make_client(settings, core)

    core.call_log = None
    assert client.get("/playground/api/recent-calls").json() == {"calls": []}
    assert client.get("/playground/api/stats").json() == {"stats": []}

    core.call_log = BrokenLog()  # type: ignore[assignment]
    assert client.get("/playground/api/recent-calls").json() == {"calls": []}
    assert client.get("/playground/api/stats").json() == {"stats": []}


# ---------- POST /api/run/{scenario} ----------


def test_run_passes_model_override_and_returns_envelope(client, fake, core, sample_context):
    payload = {
        "text": "今天卧推 60kg 5x5",
        "today": "2026-12-03",
        "context": sample_context.model_dump(mode="json"),
        "model": "glm-5.4",
    }

    response = client.post("/playground/api/run/training_extraction", json=payload)

    assert response.status_code == 200
    body = response.json()
    assert set(body) == {"data", "meta"}
    assert body["data"]["session"]["date"] == "2026-12-03"  # date 已经转成 JSON 能表示的字符串
    assert body["meta"]["request_id"] == fake.run_args[0]["request_id"]
    assert body["meta"]["calls"][0]["step"] == "extract"

    call = fake.run_args[0]
    assert call["name"] == "training_extraction"
    assert call["core"] is core
    assert call["model_override"] == "glm-5.4"
    assert "model" not in call["payload"]
    assert call["payload"]["text"] == "今天卧推 60kg 5x5"
    assert call["payload"]["context"]["nickname"] == "小明"
    assert re.fullmatch(r"[0-9a-f]{12}", call["request_id"])
    assert response.headers["X-Request-Id"] == call["request_id"]


def test_run_without_model_follows_scenario_routing(client, fake):
    client.post("/playground/api/run/training_extraction", json={"text": "卧推"})
    assert fake.run_args[0]["model_override"] is None

    for blank in (None, "", "   "):
        client.post("/playground/api/run/training_extraction", json={"text": "卧推", "model": blank})
    assert [call["model_override"] for call in fake.run_args[1:]] == [None, None, None]


def test_run_keeps_personalize_model_in_payload(client, fake):
    client.post(
        "/playground/api/run/equipment_recognition",
        json={"image_base64": "aGVsbG8=", "model": "glm-4.6v", "personalize_model": "glm-5.4"},
    )

    call = fake.run_args[0]
    assert call["model_override"] == "glm-4.6v"
    assert "model" not in call["payload"]
    # personalize_model 是器械场景请求自己的字段，必须原样留给场景
    assert call["payload"]["personalize_model"] == "glm-5.4"


def test_run_rejects_non_string_model(client, fake):
    response = client.post(
        "/playground/api/run/training_extraction", json={"text": "卧推", "model": 123}
    )

    assert response.status_code == 422
    assert response.json()["error"] == {
        "code": "validation_error",
        "message": "model 必须是字符串",
        "request_id": response.headers["X-Request-Id"],
    }
    assert fake.run_args == []


def test_run_unknown_scenario_is_404(client, fake):
    response = client.post("/playground/api/run/judge", json={"text": "任意内容"})

    assert response.status_code == 404
    error = response.json()["error"]
    assert set(response.json()) == {"error"}
    assert error["code"] == "unknown_scenario"
    assert "judge" in error["message"]
    assert fake.run_args == []


@pytest.mark.parametrize("body", [b"{not json", b"[1, 2]", b"", b'"text"'])
def test_run_rejects_malformed_body(client, fake, body):
    response = client.post(
        "/playground/api/run/training_extraction", content=body, headers=JSON_HEADERS
    )

    assert response.status_code == 422
    assert response.json()["error"]["code"] == "validation_error"
    assert fake.run_args == []


def test_run_turns_validation_error_into_422(client, fake):
    with pytest.raises(ValidationError) as exc_info:
        ExtractionRequest.model_validate({"text": ""})
    fake.run_error = exc_info.value

    response = client.post("/playground/api/run/training_extraction", json={"text": ""})

    assert response.status_code == 422
    error = response.json()["error"]
    assert error["code"] == "validation_error"
    assert "text" in error["message"]
    assert error["request_id"] == fake.run_args[0]["request_id"]


def test_run_turns_llm_error_into_502(client, fake):
    fake.run_error = LLMError("模型调用失败: 超时", kind="timeout")

    response = client.post("/playground/api/run/training_extraction", json={"text": "卧推"})

    assert response.status_code == 502
    assert response.json()["error"] == {
        "code": "llm_error",
        "message": "模型调用失败: 超时",
        "request_id": fake.run_args[0]["request_id"],
    }


def test_run_turns_other_exceptions_into_502_without_traceback(client, fake):
    fake.run_error = RuntimeError("场景内部出错")

    response = client.post("/playground/api/run/training_extraction", json={"text": "卧推"})

    assert response.status_code == 502
    assert response.json()["error"] == {
        "code": "scenario_error",
        "message": "RuntimeError: 场景内部出错",
        "request_id": fake.run_args[0]["request_id"],
    }
    assert "Traceback" not in response.text


def test_run_reports_unavailable_scenario_package(settings, core, monkeypatch):
    # 同事还没实现（或导入失败）时也不能冒出 500
    monkeypatch.delattr(scenarios, "run_scenario", raising=False)
    response = _make_client(settings, core).post(
        "/playground/api/run/coach_chat", json={"messages": [{"role": "user", "content": "你好"}]}
    )

    assert response.status_code == 502
    assert response.json()["error"]["code"] == "scenario_error"
    assert "ImportError" in response.json()["error"]["message"]


# ---------- POST /api/coach-chat/stream ----------


def test_stream_yields_sse_events(client, fake, sample_context):
    fake.events = STREAM_EVENTS
    payload = {
        "messages": [{"role": "user", "content": "你好"}],
        "context": sample_context.model_dump(mode="json"),
        "summary": "之前的摘要",
        "model": "glm-5.4",
    }

    response = client.post("/playground/api/coach-chat/stream", json=payload)

    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/event-stream")
    assert response.headers["cache-control"] == "no-cache"
    assert response.headers["x-accel-buffering"] == "no"
    assert response.text == _sse_body(STREAM_EVENTS)

    call = fake.stream_args[0]
    assert call["name"] == "coach_chat"
    assert call["model_override"] == "glm-5.4"
    assert "model" not in call["payload"]
    assert call["payload"]["messages"] == [{"role": "user", "content": "你好"}]
    assert call["payload"]["summary"] == "之前的摘要"
    assert call["payload"]["context"]["nickname"] == "小明"
    assert re.fullmatch(r"[0-9a-f]{12}", call["request_id"])

    client.post(
        "/playground/api/coach-chat/stream", json={"messages": [{"role": "user", "content": "再来"}]}
    )
    assert fake.stream_args[1]["model_override"] is None


def test_stream_ends_with_error_event_when_scenario_fails(client, fake):
    fake.events = [STREAM_EVENTS[0], FAIL]
    fake.stream_error = LLMError("模型调用失败: 超时", kind="timeout")

    response = client.post(
        "/playground/api/coach-chat/stream", json={"messages": [{"role": "user", "content": "你好"}]}
    )

    # 响应头已经发出去了，状态码只能是 200，错误用 error 事件表达
    assert response.status_code == 200
    assert response.text == _sse_body(
        [STREAM_EVENTS[0], {"type": "error", "code": "llm_error", "message": "模型调用失败: 超时"}]
    )


def test_stream_turns_other_exceptions_into_error_event(client, fake):
    fake.events = [FAIL]
    fake.stream_error = ValueError("最后一条消息必须是 user")

    response = client.post(
        "/playground/api/coach-chat/stream", json={"messages": [{"role": "user", "content": "你好"}]}
    )

    assert response.status_code == 200
    assert _parse_sse(response.text) == [
        {"type": "error", "code": "scenario_error", "message": "ValueError: 最后一条消息必须是 user"}
    ]


@pytest.mark.parametrize(
    "body",
    [
        b"{",
        b"[]",
        json.dumps({"messages": []}).encode(),
        json.dumps({"messages": [{"role": "user", "content": ""}]}).encode(),
        json.dumps(
            {"messages": [{"role": "user", "content": "你好"}], "context": {"sex": "unknown"}}
        ).encode(),
        json.dumps({"messages": [{"role": "user", "content": "你好"}], "model": 5}).encode(),
    ],
)
def test_stream_rejects_invalid_body_before_streaming(client, fake, body):
    response = client.post("/playground/api/coach-chat/stream", content=body, headers=JSON_HEADERS)

    assert response.status_code == 422
    assert response.json()["error"]["code"] == "validation_error"
    assert fake.stream_args == []


def test_stream_reports_unavailable_scenario_package(settings, core, monkeypatch):
    monkeypatch.delattr(scenarios, "stream_scenario", raising=False)
    response = _make_client(settings, core).post(
        "/playground/api/coach-chat/stream", json={"messages": [{"role": "user", "content": "你好"}]}
    )

    assert response.status_code == 502
    assert response.json()["error"]["code"] == "scenario_error"


# ---------- 模块边界 ----------


def test_routes_import_without_the_scenario_package():
    # 调试台必须能在 app.scenarios 还不可用时导入，否则主应用挂载调试台时会一起失败
    code = "import sys; sys.modules['app.scenarios'] = None; import app.playground.routes"

    subprocess.run([sys.executable, "-c", code], cwd=SERVICE_DIR, check=True, timeout=60)
