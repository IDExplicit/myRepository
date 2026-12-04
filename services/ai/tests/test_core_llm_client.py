"""模型客户端的重试与错误分类：不访问网络，用假的 SDK 客户端按顺序抛异常或返回结果。"""
from __future__ import annotations

from types import SimpleNamespace

import httpx2
import openai
import pytest

from app.core import llm
from app.core.llm import LLMError, LLMRequest, OpenAICompatClient
from app.core.routing import ModelInfo

URL = "https://api.test/chat/completions"
OK_CONTENT = '{"ok": true}'


def _status_error(code: int, body: dict | None, headers: dict | None = None) -> openai.RateLimitError:
    response = httpx2.Response(code, request=httpx2.Request("POST", URL), headers=headers)
    return openai.RateLimitError(f"Error code: {code} - {body}", response=response, body=body)


def _rate_limited(code: str = "1305") -> openai.RateLimitError:
    return _status_error(429, {"code": code, "message": "该模型当前访问量过大，请您稍后再试"})


def _ok(content: str = OK_CONTENT) -> SimpleNamespace:
    choice = SimpleNamespace(message=SimpleNamespace(content=content), finish_reason="stop")
    usage = SimpleNamespace(prompt_tokens=10, completion_tokens=5)
    return SimpleNamespace(choices=[choice], usage=usage, model="m")


class FakeStream:
    def __init__(self, *parts: str) -> None:
        self.parts = parts

    def __aiter__(self):
        async def generate():
            for part in self.parts:
                delta = SimpleNamespace(content=part)
                yield SimpleNamespace(usage=None, choices=[SimpleNamespace(delta=delta)])

        return generate()


class FakeCompletions:
    """按顺序给出预设结果：异常就抛出，否则作为响应返回。"""

    def __init__(self, *outcomes) -> None:
        self.outcomes = list(outcomes)
        self.calls: list[dict] = []

    async def create(self, **kwargs):
        self.calls.append(kwargs)
        outcome = self.outcomes.pop(0)
        if isinstance(outcome, Exception):
            raise outcome
        return outcome


def _client(*outcomes, max_retries: int = 3) -> tuple[OpenAICompatClient, FakeCompletions]:
    completions = FakeCompletions(*outcomes)
    client = OpenAICompatClient(
        "key",
        "https://api.test/v1",
        max_retries=max_retries,
        client=SimpleNamespace(chat=SimpleNamespace(completions=completions)),
    )
    return client, completions


def _request(thinking: str | None = None, model_thinking: str = "optional") -> LLMRequest:
    info = ModelInfo(
        model="m", tier="fast", vision=False, thinking=model_thinking, input_price=0, output_price=0
    )
    return LLMRequest(
        messages=[{"role": "user", "content": "hi"}],
        scenario="s",
        step="x",
        prompt_version="v1",
        info=info,
        thinking=thinking,
    )


@pytest.fixture
def sleeps(monkeypatch):
    """拦掉真实等待，只记录每次打算睡多久。"""
    delays: list[float] = []

    async def fake_sleep(delay: float) -> None:
        delays.append(delay)

    monkeypatch.setattr(llm, "asyncio", SimpleNamespace(sleep=fake_sleep))
    return delays


async def test_rate_limit_is_retried_with_longer_backoff(sleeps):
    client, completions = _client(_rate_limited(), _rate_limited(), _ok())

    response = await client.complete(_request())

    assert response.content == OK_CONTENT
    assert response.attempt == 3
    assert sleeps == [3.0, 6.0]
    assert len(completions.calls) == 3


async def test_account_rate_limit_waits_longest(sleeps):
    client, _ = _client(_rate_limited("1302"), _rate_limited("1302"), _ok())

    response = await client.complete(_request())

    assert response.attempt == 3
    assert sleeps == [5.0, 10.0]


async def test_network_errors_use_short_backoff(sleeps):
    request = httpx2.Request("POST", URL)
    client, _ = _client(openai.APIConnectionError(request=request), openai.APIConnectionError(request=request), _ok())

    response = await client.complete(_request())

    assert response.attempt == 3
    assert sleeps == [0.6, 1.2]


async def test_timeouts_wait_longer(sleeps):
    # 超时的请求在服务端往往还在生成、占着并发名额，马上重试只会再被拒
    request = httpx2.Request("POST", URL)
    client, _ = _client(openai.APITimeoutError(request=request), openai.APITimeoutError(request=request), _ok())

    response = await client.complete(_request())

    assert response.attempt == 3
    assert sleeps == [2.0, 4.0]


async def test_billing_error_is_not_retried(sleeps):
    client, completions = _client(_status_error(429, {"code": "1113", "message": "余额不足或无可用资源包,请充值。"}))

    with pytest.raises(LLMError) as caught:
        await client.complete(_request())

    assert caught.value.kind == "billing"
    assert "1113" in str(caught.value)
    assert "充值" in str(caught.value)
    assert len(completions.calls) == 1
    assert sleeps == []


@pytest.mark.parametrize("code", sorted(llm.QUOTA_CODES))
async def test_quota_errors_are_not_retried(sleeps, code):
    client, completions = _client(_status_error(429, {"code": code, "message": "已达上限"}))

    with pytest.raises(LLMError) as caught:
        await client.complete(_request())

    assert caught.value.kind == "quota"
    assert len(completions.calls) == 1
    assert sleeps == []


async def test_retry_after_header_is_honored(sleeps):
    client, _ = _client(_status_error(429, {"code": "1302"}, headers={"retry-after": "3"}), _ok())

    response = await client.complete(_request())

    assert response.attempt == 2
    assert sleeps == [3.0]


async def test_gives_up_after_max_retries(sleeps):
    client, completions = _client(*[_rate_limited() for _ in range(4)], max_retries=2)

    with pytest.raises(LLMError) as caught:
        await client.complete(_request())

    assert caught.value.kind == "rate_limit"
    assert len(completions.calls) == 3
    assert sleeps == [3.0, 6.0]


async def test_stream_retries_before_any_output(sleeps):
    client, _ = _client(_rate_limited(), FakeStream("你", "好"))

    events = [item async for item in client.stream(_request())]

    assert [kind for kind, _ in events] == ["delta", "delta", "final"]
    assert events[-1][1].content == "你好"
    assert events[-1][1].attempt == 2
    assert sleeps == [3.0]


@pytest.mark.parametrize(
    ("thinking", "model_thinking", "expected"),
    [
        ("disabled", "optional", {"thinking": {"type": "disabled"}}),
        ("disabled", "unknown", {"thinking": {"type": "disabled"}}),
        ("disabled", "always", None),
        ("disabled", "never", None),
        ("enabled", "optional", {"thinking": {"type": "enabled"}}),
        ("enabled", "always", None),
        (None, "optional", None),
    ],
)
async def test_thinking_parameter_follows_request_and_model(sleeps, thinking, model_thinking, expected):
    client, completions = _client(_ok())

    await client.complete(_request(thinking=thinking, model_thinking=model_thinking))

    assert completions.calls[0].get("extra_body") == expected


async def test_unsupported_thinking_parameter_is_dropped(sleeps):
    request = httpx2.Request("POST", URL)
    bad = openai.BadRequestError(
        "Error code: 400 - 参数非法: thinking",
        response=httpx2.Response(400, request=request),
        body={"error": {"message": "参数非法: thinking"}},
    )
    client, completions = _client(bad, _ok())

    await client.complete(_request(thinking="disabled"))

    assert "extra_body" in completions.calls[0]
    assert "extra_body" not in completions.calls[1]
