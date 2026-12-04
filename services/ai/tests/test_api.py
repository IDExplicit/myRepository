"""HTTP 接口：鉴权、统一错误格式、三个场景接口、SSE、请求 ID、文档、调试台挂载。全部离线。"""
from __future__ import annotations

import base64
import json
import re
import sys
import types
from http import HTTPStatus

import pytest
from fastapi import APIRouter
from fastapi.testclient import TestClient
from test_scenarios import image_b64

from app.core.llm import LLMError
from app.core.mock import CHAT_TEXT
from app.core.runner import AICore
from app.knowledge import KnowledgeDataError
from app.main import APP_VERSION, create_app
from app.schemas.chat import CoachChatResult
from app.schemas.common import CallInfo, Envelope
from app.schemas.equipment import EquipmentResult
from app.schemas.extraction import TrainingLogResult

# 复用 test_scenarios 里的离线夹具（固定的小知识库 seed_kbs、脚本化假客户端 scripted），
# conftest 里只保留约定好的 app / client。
pytest_plugins = ["test_scenarios"]

BASE = "/internal/v1/ai"
EXTRACTION = {"text": "今天练胸，卧推 60kg 5x5", "today": "2026-12-03"}
CHAT = {"messages": [{"role": "user", "content": "这周怎么安排？"}]}
LAST_IS_ASSISTANT = {
    "messages": [
        {"role": "user", "content": "你好"},
        {"role": "assistant", "content": "你好，有什么可以帮你？"},
    ]
}
CHAT_EMPTY = {"messages": [{"role": "user", "content": ""}]}
NOT_AN_IMAGE = base64.b64encode(b"hello world").decode("ascii")
# 缺少令牌、错误的令牌、空的令牌
BAD_TOKEN_HEADERS = [{}, {"X-Internal-Token": "wrong-token"}, {"X-Internal-Token": ""}]
ERROR_KEYS = {"code", "message", "request_id"}


def playground_paths(app) -> list[str]:
    paths = [getattr(route, "path", "") for route in app.router.routes]
    return [path for path in paths if path.startswith("/playground")]


def sse_events(response) -> list[dict]:
    return [json.loads(frame[len("data: ") :]) for frame in response.text.split("\n\n") if frame]


def authorized_client(settings, core, **kwargs) -> TestClient:
    return TestClient(
        create_app(settings=settings, core=core),
        headers={"X-Internal-Token": settings.ai_internal_token},
        **kwargs,
    )


# ---------- 鉴权 ----------


@pytest.mark.parametrize(
    ("method", "path", "payload"),
    [
        ("get", f"{BASE}/scenarios", None),
        ("post", f"{BASE}/training-extraction", EXTRACTION),
        ("post", f"{BASE}/coach-chat/stream", CHAT),
    ],
)
@pytest.mark.parametrize("headers", BAD_TOKEN_HEADERS)
def test_missing_or_wrong_token_is_401_in_unified_format(app, method, path, payload, headers):
    response = TestClient(app).request(method, path, json=payload, headers=headers)

    assert response.status_code == HTTPStatus.UNAUTHORIZED
    assert response.json() == {
        "error": {
            "code": "unauthorized",
            "message": "内部令牌无效",
            "request_id": response.headers["X-Request-Id"],
        }
    }


def test_empty_configured_token_disables_auth(settings, app, seed_kbs):
    settings.ai_internal_token = ""

    response = TestClient(app).post(f"{BASE}/training-extraction", json=EXTRACTION)

    assert response.status_code == 200


# ---------- 三个场景接口 ----------


def test_training_extraction_returns_envelope(client, seed_kbs, sample_context):
    snapshot = sample_context.model_dump(mode="json")
    response = client.post(f"{BASE}/training-extraction", json={**EXTRACTION, "context": snapshot})

    assert response.status_code == 200
    assert set(response.json()) == {"data", "meta"}
    envelope = Envelope[TrainingLogResult].model_validate(response.json())
    assert envelope.data.session.date.isoformat() == "2026-12-03"
    assert envelope.data.exercises[0].exercise_id == "barbell_bench_press"
    assert envelope.data.exercises[0].caution is not None
    assert (envelope.meta.scenario, envelope.meta.provider) == ("training_extraction", "mock")
    assert [call.step for call in envelope.meta.calls] == ["extract"]
    assert all(isinstance(call, CallInfo) for call in envelope.meta.calls)


def test_equipment_recognition_returns_envelope(client, seed_kbs, sample_context):
    response = client.post(
        f"{BASE}/equipment-recognition",
        json={"image_base64": image_b64(), "context": sample_context.model_dump(mode="json")},
    )

    assert response.status_code == 200
    envelope = Envelope[EquipmentResult].model_validate(response.json())
    assert envelope.data.source == "knowledge_base"
    assert envelope.data.equipment_id == "flat_bench_press_station"
    assert envelope.data.guide is not None and envelope.data.personalization is not None
    assert [call.step for call in envelope.meta.calls] == ["identify", "personalize"]


def test_coach_chat_returns_envelope(client, seed_kbs):
    response = client.post(f"{BASE}/coach-chat", json=CHAT)

    assert response.status_code == 200
    envelope = Envelope[CoachChatResult].model_validate(response.json())
    assert envelope.data.reply == CHAT_TEXT
    assert envelope.data.summary_updated is False
    assert [call.step for call in envelope.meta.calls] == ["reply"]


# ---------- 422 ----------


@pytest.mark.parametrize(
    ("path", "body", "fragment"),
    [
        (f"{BASE}/training-extraction", {"text": ""}, "text"),
        (f"{BASE}/training-extraction", {}, "text"),
        (f"{BASE}/coach-chat", {"messages": []}, "messages"),
        (f"{BASE}/coach-chat", CHAT_EMPTY, "messages.0.content"),
        (f"{BASE}/equipment-recognition", {"image_base64": "x", "mime": "image/gif"}, "mime"),
    ],
)
def test_validation_errors_use_unified_format(client, seed_kbs, path, body, fragment):
    response = client.post(path, json=body)

    assert response.status_code == HTTPStatus.UNPROCESSABLE_ENTITY
    body = response.json()
    assert set(body) == {"error"} and "detail" not in body
    assert set(body["error"]) == ERROR_KEYS
    assert body["error"]["code"] == "validation_error"
    assert fragment in body["error"]["message"]
    assert body["error"]["request_id"] == response.headers["X-Request-Id"]


def test_malformed_json_is_422(client):
    response = client.post(
        f"{BASE}/training-extraction",
        content=b"{not json",
        headers={"Content-Type": "application/json"},
    )

    assert response.status_code == HTTPStatus.UNPROCESSABLE_ENTITY
    assert response.json()["error"]["code"] == "validation_error"


def test_scenario_input_errors_are_422_not_500(client, seed_kbs):
    response = client.post(f"{BASE}/equipment-recognition", json={"image_base64": NOT_AN_IMAGE})

    assert response.status_code == HTTPStatus.UNPROCESSABLE_ENTITY
    assert response.json()["error"]["code"] == "validation_error"
    assert "损坏" in response.json()["error"]["message"]

    response = client.post(f"{BASE}/coach-chat", json=LAST_IS_ASSISTANT)
    assert response.status_code == HTTPStatus.UNPROCESSABLE_ENTITY
    assert "最后一条消息必须是 user" in response.json()["error"]["message"]

    # 流式接口同理：要在输出开始前按普通 HTTP 错误返回，而不是给出一个挂起的流
    response = client.post(f"{BASE}/coach-chat/stream", json=LAST_IS_ASSISTANT)
    assert response.status_code == HTTPStatus.UNPROCESSABLE_ENTITY
    assert response.headers["content-type"].startswith("application/json")
    assert response.json()["error"]["code"] == "validation_error"


def test_unknown_route_is_404_in_unified_format(client):
    response = client.get(f"{BASE}/nope")

    assert response.status_code == HTTPStatus.NOT_FOUND
    assert set(response.json()) == {"error"}
    assert response.json()["error"]["code"] == "not_found"
    assert response.json()["error"]["request_id"] == response.headers["X-Request-Id"]


# ---------- 502 / 500 ----------


def test_llm_error_is_502(settings, scripted, seed_kbs):
    core = scripted.core([LLMError("模型调用失败: 超时", kind="timeout")])
    client = authorized_client(settings, core)
    response = client.post(f"{BASE}/training-extraction", json=EXTRACTION)

    assert response.status_code == HTTPStatus.BAD_GATEWAY
    assert response.json() == {
        "error": {
            "code": "llm_error",
            "message": "模型调用失败: 超时",
            "request_id": response.headers["X-Request-Id"],
        }
    }


def test_unexpected_error_is_500_without_internal_details(app, settings, monkeypatch, seed_kbs):
    import app.scenarios.equipment_recognition as scenario

    def broken() -> None:
        raise KnowledgeDataError("器械库第 19 项不是对象：'__PART__'")

    # 知识库数据错误是服务端的问题：不能被当成“调用方参数不合法”的 422
    monkeypatch.setattr(scenario, "get_equipment_kb", broken)
    client = TestClient(
        app, raise_server_exceptions=False, headers={"X-Internal-Token": settings.ai_internal_token}
    )

    response = client.post(f"{BASE}/equipment-recognition", json={"image_base64": image_b64()})

    assert response.status_code == HTTPStatus.INTERNAL_SERVER_ERROR
    assert response.json() == {
        "error": {
            "code": "internal_error",
            "message": "服务内部错误，请稍后重试",
            "request_id": response.headers["X-Request-Id"],
        }
    }
    assert "__PART__" not in response.text


# ---------- SSE ----------


def test_stream_returns_sse_events_in_order(client, seed_kbs, sample_context):
    snapshot = sample_context.model_dump(mode="json")
    response = client.post(f"{BASE}/coach-chat/stream", json={**CHAT, "context": snapshot})

    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/event-stream")
    assert response.headers["cache-control"] == "no-cache"
    assert response.headers["x-accel-buffering"] == "no"
    # 中文原样输出，不做 \u 转义；每个事件是 "data: <json>\n\n"
    assert "\\u" not in response.text
    assert response.text.startswith('data: {"type": "start"') and response.text.endswith("\n\n")

    events = sse_events(response)
    assert events[0]["type"] == "start"
    assert events[0]["request_id"] == response.headers["X-Request-Id"]
    assert events[-1]["type"] == "meta"
    assert events[1:-1] and all(event["type"] == "delta" for event in events[1:-1])
    assert "".join(event["text"] for event in events[1:-1]) == CHAT_TEXT

    meta = events[-1]
    assert {
        "type", "request_id", "prompt_version", "model", "provider", "calls",
        "summary", "summary_updated", "safety_flags", "new_pain_areas", "disclaimer",
    } <= set(meta)
    assert set(meta["calls"][0]) == set(CallInfo.model_fields)


def test_stream_can_be_consumed_incrementally(client, seed_kbs):
    with client.stream("POST", f"{BASE}/coach-chat/stream", json=CHAT) as response:
        assert response.status_code == 200
        raw = b"".join(response.iter_bytes())

    text = raw.decode("utf-8")
    frames = [json.loads(frame[len("data: ") :]) for frame in text.split("\n\n") if frame]
    assert frames[0]["type"] == "start"
    assert frames[-1]["type"] == "meta"


def test_stream_reports_model_failure_as_error_event(settings, scripted, seed_kbs):
    core = scripted.core([LLMError("模型调用失败: 超时", kind="timeout")])

    response = authorized_client(settings, core).post(f"{BASE}/coach-chat/stream", json=CHAT)

    # 响应头已经发出，状态码只能是 200，错误用 error 事件表达并结束流
    assert response.status_code == 200
    assert sse_events(response) == [
        {"type": "start", "request_id": response.headers["X-Request-Id"], "advisories": []},
        {"type": "error", "code": "llm_error", "message": "模型调用失败: 超时"},
    ]


# ---------- 请求 ID ----------


def test_request_id_is_echoed_and_used_in_meta(client, seed_kbs):
    response = client.post(
        f"{BASE}/training-extraction", json=EXTRACTION, headers={"X-Request-Id": "java-req-0001"}
    )

    assert response.headers["X-Request-Id"] == "java-req-0001"
    assert response.json()["meta"]["request_id"] == "java-req-0001"


def test_request_id_is_generated_when_missing_or_invalid(client, seed_kbs):
    response = client.post(f"{BASE}/training-extraction", json=EXTRACTION)
    generated = response.headers["X-Request-Id"]

    assert re.fullmatch(r"[0-9a-f]{12}", generated)
    assert response.json()["meta"]["request_id"] == generated

    # 不合法的请求头（含空格）被忽略并重新生成，响应头里只出现一次
    response = client.post(
        f"{BASE}/training-extraction", json=EXTRACTION, headers={"X-Request-Id": "bad id"}
    )
    assert response.headers["X-Request-Id"] != "bad id"
    assert response.headers.get_list("X-Request-Id") == [response.headers["X-Request-Id"]]


# ---------- healthz / scenarios / 文档 ----------


def test_healthz_needs_no_token(client):
    response = TestClient(client.app).get("/healthz")

    assert response.status_code == 200
    assert response.json() == {"status": "ok", "provider": "mock", "version": APP_VERSION}


def test_scenarios_endpoint_lists_three_scenarios(client):
    response = client.get(f"{BASE}/scenarios")

    assert response.status_code == 200
    scenarios = response.json()["scenarios"]
    assert [(item["name"], item["title"]) for item in scenarios] == [
        ("training_extraction", "训练记录抽取"),
        ("equipment_recognition", "器械识别"),
        ("coach_chat", "私教对话"),
    ]
    for item in scenarios:
        assert set(item) == {"name", "title", "request_schema", "result_schema"}
        assert item["request_schema"]["type"] == "object"
        assert item["result_schema"]["type"] == "object"
    by_name = {item["name"]: item for item in scenarios}
    assert "text" in by_name["training_extraction"]["request_schema"]["properties"]
    assert "reply" in by_name["coach_chat"]["result_schema"]["properties"]


def test_openapi_and_docs_are_served_without_token(app):
    client = TestClient(app)
    response = client.get("/internal/openapi.json")

    assert response.status_code == 200
    schema = response.json()
    assert schema["info"]["version"] == APP_VERSION
    assert {
        f"{BASE}/scenarios",
        f"{BASE}/training-extraction",
        f"{BASE}/equipment-recognition",
        f"{BASE}/coach-chat",
        f"{BASE}/coach-chat/stream",
    } <= set(schema["paths"])
    # 内部接口都要求令牌，文档页可以直接 Authorize 后试调
    assert schema["components"]["securitySchemes"]["internal_token"]["name"] == "X-Internal-Token"
    for path, item in schema["paths"].items():
        if path.startswith(BASE):
            assert all(op["security"] == [{"internal_token": []}] for op in item.values())
    # 导出的结构是具体的 Envelope，而不是泛型的 object
    assert {
        "Envelope_TrainingLogResult_",
        "Envelope_EquipmentResult_",
        "Envelope_CoachChatResult_",
        "TrainingLogResult",
    } <= set(schema["components"]["schemas"])
    stream = schema["paths"][f"{BASE}/coach-chat/stream"]["post"]["responses"]["200"]
    assert "text/event-stream" in stream["content"]

    docs = client.get("/internal/docs")
    assert docs.status_code == 200
    assert docs.headers["content-type"].startswith("text/html")
    assert "/internal/openapi.json" in docs.text
    # 默认的 /docs、/openapi.json 不再暴露
    assert client.get("/docs").status_code == 404
    assert client.get("/openapi.json").status_code == 404


# ---------- 应用工厂 ----------


def test_create_app_keeps_settings_and_core_on_state(app, settings, core):
    assert app.state.settings is settings
    assert app.state.core is core


def test_create_app_builds_a_mock_core_when_not_injected(settings, seed_kbs):
    app = create_app(settings=settings)

    assert isinstance(app.state.core, AICore)
    assert app.state.core.provider == "mock"
    response = TestClient(app, headers={"X-Internal-Token": settings.ai_internal_token}).post(
        f"{BASE}/training-extraction", json=EXTRACTION
    )
    assert response.status_code == 200


def test_lifespan_starts_and_loads_knowledge(settings, core, seed_kbs):
    with TestClient(create_app(settings=settings, core=core)) as client:
        assert client.get("/healthz").status_code == 200


# ---------- 调试台挂载 ----------


def test_real_playground_routes_are_mounted(settings, core):
    pytest.importorskip("app.playground.routes")

    client = TestClient(create_app(settings=settings, core=core))

    response = client.get("/playground/api/config")
    assert response.status_code == 200
    assert response.json()["provider"] == "mock"


def test_playground_import_failure_does_not_break_startup(settings, core, monkeypatch, caplog):
    monkeypatch.setitem(sys.modules, "app.playground.routes", None)  # 让导入失败

    app = create_app(settings=settings, core=core)

    assert playground_paths(app) == []
    assert TestClient(app).get("/healthz").status_code == 200
    assert "调试台" in caplog.text


def test_playground_is_not_mounted_when_disabled(settings, core):
    settings.playground_enabled = False

    app = create_app(settings=settings, core=core)

    assert playground_paths(app) == []


@pytest.mark.parametrize("has_prefix", [True, False])
def test_playground_prefix_is_added_only_when_missing(settings, core, monkeypatch, has_prefix):
    router = APIRouter(prefix="/playground") if has_prefix else APIRouter()

    @router.get("/api/ping")
    def ping() -> dict[str, str]:
        return {"pong": "ok"}

    module = types.ModuleType("app.playground.routes")
    module.router = router  # type: ignore[attr-defined]
    monkeypatch.setitem(sys.modules, "app.playground.routes", module)

    client = TestClient(create_app(settings=settings, core=core))

    assert client.get("/playground/api/ping").json() == {"pong": "ok"}
    assert client.get("/api/ping").status_code == 404
