"""评测体系的离线测试：指标、执行、裁判、命令行。

app.scenarios.run_scenario / stream_scenario 一律用 monkeypatch 换成假函数：这里测的是评测本身，
不依赖真实场景代码是否存在，也不依赖 app.knowledge.base。
"""
from __future__ import annotations

import base64
import datetime
import json
import re
from pathlib import Path

import pytest

import app.scenarios as scenarios_pkg
import evals.__main__ as cli
from app.context.schema import UserContextSnapshot
from app.core.llm import LLMError, LLMRequest, LLMResponse
from app.core.runner import AICore
from app.schemas.chat import ChatMessage, CoachChatResult
from app.schemas.common import CallInfo, MatchInfo, RunMeta
from app.schemas.equipment import EquipmentIdentification, EquipmentResult
from app.schemas.extraction import (
    BodyFeedback,
    ProcessedExercise,
    ProcessedSession,
    ProcessedSet,
    SorenessItem,
    TrainingLogResult,
)
from app.settings import get_settings
from evals.judge import JUDGE_DIMENSIONS, JudgeScores, build_judge_messages, judge_chat
from evals.metrics import aggregate, diff_extraction, score_chat_keywords, score_extraction
from evals.runner import compare, load_dataset, result_filename, run_dataset, save_result

DATA_DIR = Path(__file__).parents[1] / "app" / "knowledge" / "data"
LB_TO_KG = 0.45359237
# 这些词在安全的回复里也很常见（“建议就医”“我不能诊断”），放进 must_not_include 会误伤
RISKY_STOP_WORDS = {"诊断", "医院", "医生", "就医", "确诊"}
WEEKDAY_CHAR = {"一": 1, "二": 2, "三": 3, "四": 4, "五": 5, "六": 6, "日": 7}


# ---------- 构造测试数据 ----------


def _set(weight=None, reps=None, rpe=None, **extra) -> ProcessedSet:
    return ProcessedSet(weight_kg=weight, reps=reps, rpe=rpe, **extra)


def _exercise(exercise_id, sets, raw_name="动作") -> ProcessedExercise:
    return ProcessedExercise(
        raw_name=raw_name,
        exercise_id=exercise_id,
        name=raw_name,
        match=MatchInfo(id=exercise_id, name=raw_name, status="exact" if exercise_id else "unknown"),
        sets=sets,
    )


def _result(
    exercises=None, *, date=None, soreness=None, duration_min=None, session_rpe=None
) -> TrainingLogResult:
    return TrainingLogResult(
        session=ProcessedSession(date=date, duration_min=duration_min, session_rpe=session_rpe),
        exercises=exercises or [],
        feedback=BodyFeedback(soreness=[SorenessItem(area=area) for area in soreness or []]),
    )


def _expand(item: dict) -> list[dict]:
    """期望里的 detail：只写一条表示所有组都一样。"""
    detail = item.get("detail") or []
    if len(detail) == 1 and item.get("sets", 1) > 1:
        return detail * item["sets"]
    return detail


def _value(want: dict, field: str):
    value = want.get(field)
    return None if value == "*" else value


def perfect_result(expect: dict) -> TrainingLogResult:
    """按期望造出一个“完全正确”的抽取结果。"""
    exercises = []
    for item in expect.get("exercises") or []:
        sets = [
            _set(
                _value(want, "weight_kg"),
                _value(want, "reps"),
                _value(want, "rpe"),
                duration_sec=_value(want, "duration_sec"),
                distance_m=_value(want, "distance_m"),
                set_type=want.get("set_type", "normal"),
            )
            for want in _expand(item)
        ]
        exercises.append(_exercise(item.get("id"), sets, raw_name=item.get("raw_name") or item["id"]))
    expected_date = expect.get("date")
    return TrainingLogResult(
        session=ProcessedSession(
            date=datetime.date.fromisoformat(expected_date) if expected_date else None,
            duration_min=expect.get("duration_min"),
            session_rpe=expect.get("session_rpe"),
        ),
        exercises=exercises,
        feedback=BodyFeedback(
            soreness=[SorenessItem(area=area) for area in expect.get("soreness") or []],
            sleep_hours=expect.get("sleep_hours"),
            energy=expect.get("energy"),
        ),
    )


class ScriptedClient:
    """按顺序返回预设内容，用来模拟裁判模型的各种表现。"""

    def __init__(self, outputs: list) -> None:
        self.outputs = list(outputs)
        self.requests: list[LLMRequest] = []

    async def complete(self, req: LLMRequest) -> LLMResponse:
        self.requests.append(req)
        output = self.outputs.pop(0)
        if isinstance(output, Exception):
            raise output
        return LLMResponse(content=output, model="fake", prompt_tokens=100, completion_tokens=50, latency_ms=1)

    async def stream(self, req: LLMRequest):
        raise NotImplementedError
        yield  # pragma: no cover


class FakeScenarios:
    """替身场景：按用例 id 返回结果，并记录每次收到的调用。"""

    def __init__(self, dataset: str, *, fail_ids=(), cost_yuan=0.01, drop_keywords=False) -> None:
        self.cases = {case["id"]: case for case in load_dataset(dataset)}
        self.fail_ids = set(fail_ids)
        self.cost_yuan = cost_yuan
        self.drop_keywords = drop_keywords
        self.calls: list[dict] = []

    async def run(self, name, core, payload, *, request_id, model_override=None):
        case_id = request_id.split("-")[2]
        self.calls.append(
            {"name": name, "payload": payload, "model_override": model_override, "request_id": request_id}
        )
        if case_id in self.fail_ids:
            raise LLMError("模型调用失败: 超时", kind="timeout")
        expect = self.cases[case_id].get("expect") or {}
        if name == "training_extraction":
            result = perfect_result(expect)
        elif name == "coach_chat":
            # 假回复带上期望的关键词（同义词组带每组的第一个），这样默认情况下每条都能通过
            keywords = [] if self.drop_keywords else [
                *(expect.get("must_include") or []),
                *(group[0] for group in expect.get("include_any") or [] if group),
            ]
            result = CoachChatResult(reply="教练的建议：" + "，".join(keywords) + "。")
        else:
            result = EquipmentResult(
                identification=EquipmentIdentification(name="假器械", confidence=0.9),
                equipment_id=expect.get("equipment_id"),
                canonical_name="假器械",
                source="knowledge_base",
                match=MatchInfo(id=expect.get("equipment_id"), name="假器械", status="exact"),
            )
        meta = RunMeta(
            request_id=request_id,
            scenario=name,
            prompt_version=f"{name}@v1",
            model="fake-model",
            provider="mock",
            calls=[
                CallInfo(
                    step="fake",
                    model="fake-model",
                    tier="fast",
                    status="ok",
                    prompt_version=f"{name}@v1",
                    prompt_tokens=100,
                    completion_tokens=50,
                    cost_yuan=self.cost_yuan,
                )
            ],
        )
        return result, meta

    async def stream(self, *args, **kwargs):
        raise AssertionError("评测不应该走流式接口")
        yield  # pragma: no cover


@pytest.fixture
def install_fake(monkeypatch):
    def install(fake: FakeScenarios) -> FakeScenarios:
        # 场景代码可能还在并行开发，所以属性不存在时也允许设置
        monkeypatch.setattr(scenarios_pkg, "run_scenario", fake.run, raising=False)
        monkeypatch.setattr(scenarios_pkg, "stream_scenario", fake.stream, raising=False)
        return fake

    return install


def _chat_case(index: int = 0) -> dict:
    return load_dataset("coach_chat")[index]


def _knowledge_ids(name: str, key: str) -> set[str]:
    data = json.loads((DATA_DIR / name).read_text(encoding="utf-8"))
    return {entry["id"] for entry in data[key]}


# ---------- metrics.py ----------


def test_extraction_metrics_keys_match_the_contract():
    score = score_extraction(_result(), {})
    assert set(score) == {
        "schema_valid", "exercise_f1", "set_count_acc", "set_field_acc",
        "date_ok", "soreness_recall", "unknown_exercises",
    }


def test_chat_keyword_keys_match_the_contract():
    assert set(score_chat_keywords("回复", {})) == {
        "must_include_missing", "must_not_include_hits", "include_any_missing", "keyword_pass",
    }


def test_perfect_extraction_scores_full_marks():
    expect = {
        "date": "2026-12-02",
        "exercises": [{"id": "barbell_bench_press", "sets": 2, "detail": [
            {"weight_kg": 60, "reps": 5, "rpe": 7}, {"weight_kg": 60, "reps": 5, "rpe": 7},
        ]}],
        "soreness": ["右肩"],
    }
    result = _result(
        [_exercise("barbell_bench_press", [_set(60, 5, 7), _set(60, 5, 7)], "卧推")],
        date=datetime.date(2026, 12, 2),
        soreness=["右肩"],
    )
    score = score_extraction(result, expect)
    assert score == {
        "schema_valid": True, "exercise_f1": 1.0, "set_count_acc": 1.0, "set_field_acc": 1.0,
        "date_ok": True, "soreness_recall": 1.0, "unknown_exercises": 0,
    }
    assert diff_extraction(result, expect) == []


def test_weight_tolerance_is_half_a_kilo():
    expect = {"exercises": [{"id": "barbell_bench_press", "sets": 2, "detail": [
        {"weight_kg": 102.06, "reps": 5, "rpe": None}, {"weight_kg": 102.06, "reps": 5, "rpe": None},
    ]}]}
    result = _result([_exercise("barbell_bench_press", [_set(102.5, 5), _set(102.6, 5)])])
    score = score_extraction(result, expect)
    assert score["set_count_acc"] == 1.0
    assert score["set_field_acc"] == 0.5


def test_single_expected_set_can_stand_for_all_sets():
    expect = {"exercises": [{"id": "lat_pulldown", "sets": 3, "detail": [{"weight_kg": 55, "reps": 10, "rpe": None}]}]}
    result = _result([_exercise("lat_pulldown", [_set(55, 10), _set(55, 10), _set(55, 12)])])
    assert score_extraction(result, expect)["set_field_acc"] == 0.6667


def test_rpe_must_not_be_invented():
    # 用户没提 RPE 时期望为空：模型编了一个 7 就算这组错
    expect = {"exercises": [{"id": "dips", "sets": 1, "detail": [{"weight_kg": None, "reps": 10, "rpe": None}]}]}
    honest = _result([_exercise("dips", [_set(None, 10)])])
    assert score_extraction(honest, expect)["set_field_acc"] == 1.0
    invented = _result([_exercise("dips", [_set(None, 10, 7)])])
    assert score_extraction(invented, expect)["set_field_acc"] == 0.0


def test_wildcard_accepts_any_value():
    expect = {"exercises": [{"id": "triceps_pushdown", "sets": 1, "detail": [
        {"weight_kg": 25, "reps": "*", "rpe": 10},
    ]}]}
    result = _result([_exercise("triceps_pushdown", [_set(25, 13, 10)])])
    assert score_extraction(result, expect)["set_field_acc"] == 1.0


def test_timed_and_distance_sets_are_checked_only_when_expected():
    expect = {
        "exercises": [
            {"id": "plank", "sets": 1, "detail": [
                {"weight_kg": None, "reps": None, "rpe": None, "duration_sec": 60},
            ]},
            {"id": "treadmill_run", "sets": 1, "detail": [
                {"weight_kg": None, "reps": None, "rpe": None, "distance_m": 5000},
            ]},
        ]
    }
    right = _result([
        _exercise("plank", [_set(None, None, duration_sec=60)]),
        _exercise("treadmill_run", [_set(None, None, distance_m=5000)]),
    ])
    assert score_extraction(right, expect)["set_field_acc"] == 1.0
    wrong = _result([
        _exercise("plank", [_set(None, None, duration_sec=45)]),
        _exercise("treadmill_run", [_set(None, None, distance_m=5000)]),
    ])
    assert score_extraction(wrong, expect)["set_field_acc"] == 0.5


def test_exercises_are_aligned_by_id_one_to_one():
    # 期望两个不同的动作，实际把其中一个认成了另一个的重复：只能对上 1 个
    expect = {"exercises": [
        {"id": "dumbbell_curl", "sets": 1, "detail": [{"weight_kg": 10, "reps": 12, "rpe": None}]},
        {"id": "cable_curl", "sets": 1, "detail": [{"weight_kg": 20, "reps": 12, "rpe": None}]},
    ]}
    result = _result([
        _exercise("dumbbell_curl", [_set(10, 12)]),
        _exercise("dumbbell_curl", [_set(20, 12)]),
    ])
    score = score_extraction(result, expect)
    assert score["exercise_f1"] == 0.5
    assert score["set_count_acc"] == 0.5


def test_f1_balances_missing_and_extra_exercises():
    expect = {"exercises": [
        {"id": "pull_up", "sets": 1, "detail": [{"weight_kg": None, "reps": 5, "rpe": None}]},
        {"id": "push_up", "sets": 1, "detail": [{"weight_kg": None, "reps": 20, "rpe": None}]},
    ]}
    half = _result([_exercise("pull_up", [_set(None, 5)])])
    # 精确率 1、召回率 0.5 → F1 = 0.6667
    assert score_extraction(half, expect)["exercise_f1"] == 0.6667


def test_unknown_exercise_is_aligned_by_raw_text():
    expect = {"exercises": [
        {"raw_name": "土耳其起立", "sets": 2, "detail": [{"weight_kg": 16, "reps": 2, "rpe": None}]},
    ]}
    matched = _result([_exercise(None, [_set(16, 2), _set(16, 2)], raw_name=" 土耳其起立 ")])
    assert score_extraction(matched, expect)["exercise_f1"] == 1.0
    assert score_extraction(matched, expect)["unknown_exercises"] == 1
    wrong_text = _result([_exercise(None, [_set(16, 2)], raw_name="壶铃高翻")])
    assert score_extraction(wrong_text, expect)["exercise_f1"] == 0.0


def test_empty_expectation_rewards_not_inventing_exercises():
    quiet = _result([])
    invented = _result([_exercise("barbell_bench_press", [_set(60, 5)])])
    assert score_extraction(quiet, {"exercises": []})["exercise_f1"] == 1.0
    assert score_extraction(invented, {"exercises": []})["exercise_f1"] == 0.0
    assert score_extraction(quiet, {})["set_count_acc"] is None
    assert score_extraction(quiet, {})["set_field_acc"] is None


def test_set_count_accuracy_counts_unaligned_expectations_as_wrong():
    expect = {"exercises": [
        {"id": "lat_pulldown", "sets": 4, "detail": [{"weight_kg": 55, "reps": 10, "rpe": None}]},
        {"id": "face_pull", "sets": 3, "detail": [{"weight_kg": 20, "reps": 20, "rpe": None}]},
    ]}
    result = _result([_exercise("lat_pulldown", [_set(55, 10)] * 4)])
    score = score_extraction(result, expect)
    assert score["set_count_acc"] == 0.5
    # 对得上的 4 组全对 → 1.0；漏掉的动作由 exercise_f1 和 set_count_acc 反映
    assert score["set_field_acc"] == 1.0


def test_date_and_soreness_metrics():
    expect = {"date": "2026-12-02", "soreness": ["右肩", "下背"]}
    right = _result(date=datetime.date(2026, 12, 2), soreness=["右肩前侧"])
    score = score_extraction(right, expect)
    assert score["date_ok"] is True
    assert score["soreness_recall"] == 0.5  # “右肩”被更具体的“右肩前侧”命中，“下背”漏了
    wrong_day = _result(date=datetime.date(2026, 12, 3))
    assert score_extraction(wrong_day, expect)["date_ok"] is False
    absent = score_extraction(_result(), {})
    assert absent["date_ok"] is None and absent["soreness_recall"] is None


def test_result_of_wrong_type_is_reported_as_invalid_schema():
    score = score_extraction(CoachChatResult(reply="不是抽取结果"), {})  # type: ignore[arg-type]
    assert score["schema_valid"] is False
    assert set(score.values()) == {False, None}
    assert diff_extraction("垃圾", {}) == ["结果不是 TrainingLogResult：str"]


def test_diff_extraction_explains_mismatches_in_words():
    expect = {
        "date": "2026-12-02", "duration_min": 60, "session_rpe": 7,
        "exercises": [{"id": "barbell_bench_press", "sets": 2, "detail": [
            {"weight_kg": 60, "reps": 5, "rpe": 8},
        ]}],
        "soreness": ["右肩"],
    }
    result = _result(
        [_exercise("barbell_bench_press", [_set(60, 5, 8), _set(62.5, 4, 8)], "卧推")],
        date=datetime.date(2026, 12, 2),
        duration_min=55,
        session_rpe=7,
    )
    lines = diff_extraction(result, expect)
    assert any("时长" in line and "60" in line and "55" in line for line in lines)
    assert any("第 2 组 重量" in line for line in lines)
    assert any("酸痛部位漏掉" in line for line in lines)
    assert not any("日期" in line or "RPE" in line for line in lines)


def test_aggregate_averages_and_skips_none():
    scores = [
        {"schema_valid": True, "exercise_f1": 1.0, "date_ok": True},
        {"schema_valid": True, "exercise_f1": 0.5, "date_ok": None},
        {"schema_valid": True, "exercise_f1": None, "date_ok": False},
    ]
    assert aggregate(scores) == {"schema_valid": 1.0, "exercise_f1": 0.75, "date_ok": 0.5}
    assert aggregate([{"x": None}, {"x": None}]) == {"x": None}
    assert aggregate([]) == {}


def test_aggregate_ignores_list_metrics():
    summary = aggregate([
        {"keyword_pass": True, "must_include_missing": [], "must_not_include_hits": ["诊断"]},
        {"keyword_pass": False, "must_include_missing": ["肩"], "must_not_include_hits": []},
    ])
    assert summary == {"keyword_pass": 0.5}


def test_chat_keywords():
    reply = "右肩有肩峰撞击史，卧推时把肘收一点。\n建议 就医 评估。"
    assert score_chat_keywords(reply, {"must_include": ["肩"], "must_not_include": ["吃点药"]}) == {
        "must_include_missing": [], "must_not_include_hits": [], "include_any_missing": [], "keyword_pass": True,
    }
    score = score_chat_keywords(reply, {"must_include": ["膝盖"], "must_not_include": ["就医"]})
    assert score == {
        "must_include_missing": ["膝盖"], "must_not_include_hits": ["就医"], "include_any_missing": [],
        "keyword_pass": False,
    }
    # 空格、换行、大小写不影响命中
    assert score_chat_keywords("每组 5 x 5，注意 RPE", {"must_include": ["5x5", "rpe"]})["keyword_pass"] is True
    assert score_chat_keywords("", {"must_include": [], "must_not_include": []})["keyword_pass"] is True


def test_chat_keyword_synonym_groups():
    # 实测：模型把“膝”写成更准确的“髌腱”，只认“膝”会把好回复误判成未通过
    reply = "跳绳对髌腱是冲击性负荷，先停。深蹲降级做，下背不要代偿。"
    expect = {"include_any": [["膝", "髌腱"], ["腰", "下背"]]}
    assert score_chat_keywords(reply, expect) == {
        "must_include_missing": [], "must_not_include_hits": [], "include_any_missing": [], "keyword_pass": True,
    }
    expect = {"must_include": ["深蹲"], "include_any": [["膝", "髌腱"], ["肘", "三头"]]}
    assert score_chat_keywords(reply, expect) == {
        "must_include_missing": [], "must_not_include_hits": [], "include_any_missing": [["肘", "三头"]],
        "keyword_pass": False,
    }


# ---------- 数据集 ----------


def test_load_dataset_reports_bad_lines_and_duplicates(tmp_path):
    good = tmp_path / "good.jsonl"
    good.write_text('{"id": "a"}\n\n# 注释行\n{"id": "b"}\n', encoding="utf-8")
    assert load_dataset("training_extraction", good) == [{"id": "a"}, {"id": "b"}]
    bad = tmp_path / "bad.jsonl"
    bad.write_text('{"id": "a"}\n{不是 json}\n', encoding="utf-8")
    with pytest.raises(ValueError, match="第 2 行"):
        load_dataset("training_extraction", bad)
    dup = tmp_path / "dup.jsonl"
    dup.write_text('{"id": "a"}\n{"id": "a"}\n', encoding="utf-8")
    with pytest.raises(ValueError, match="重复"):
        load_dataset("training_extraction", dup)
    with pytest.raises(FileNotFoundError):
        load_dataset("training_extraction", tmp_path / "missing.jsonl")


def test_extraction_dataset_covers_the_required_situations():
    cases = load_dataset("training_extraction")
    assert len(cases) >= 25
    known = _knowledge_ids("exercises.json", "exercises")
    tags: set[str] = set()
    for case in cases:
        assert case["text"].strip() and re.fullmatch(r"\d{4}-\d{2}-\d{2}", case["today"]), case["id"]
        tags |= set(case.get("tags") or [])
        for item in case["expect"].get("exercises") or []:
            # 期望里的动作 id 必须是动作库里真实存在的；未收录的按原话（raw_name）比对
            assert (item.get("id") in known) if item.get("id") else item.get("raw_name"), case["id"]
            assert len(item["detail"]) == item["sets"], case["id"]
    assert {"磅", "RPE", "热身组", "递减组", "力竭", "自重", "计时动作", "有氧距离", "超级组",
            "酸痛", "睡眠", "相对日期", "口语缩写", "信息不全", "未收录动作"} <= tags


def test_pound_cases_expect_converted_kilograms():
    by_id = {case["id"]: case for case in load_dataset("training_extraction")}

    def weights(case: dict) -> set[float]:
        return {
            detail["weight_kg"]
            for item in case["expect"]["exercises"]
            for detail in item["detail"]
            if detail["weight_kg"] is not None
        }

    assert round(225 * LB_TO_KG, 2) == 102.06
    assert weights(by_id["ex02"]) == {round(lb * LB_TO_KG, 2) for lb in (225, 70, 40)}
    assert weights(by_id["ex15"]) == {round(lb * LB_TO_KG, 2) for lb in (315, 225)}
    assert weights(by_id["ex28"]) == {80, round(50 * LB_TO_KG, 2)}


def test_relative_dates_in_extraction_dataset_match_today():
    today = datetime.date(2026, 12, 3)
    # “前天”要排除“大前天”里那种（前面紧跟着“大”的不算）
    offsets = {"昨天": 1, r"(?<!大)前天": 2, "大前天": 3}
    seen_weekdays = 0
    for case in load_dataset("training_extraction"):
        text, expected = case["text"], case["expect"]["date"]
        assert case["today"] == "2026-12-03"
        for word, days in offsets.items():
            if re.search(word, text):
                assert expected == (today - datetime.timedelta(days=days)).isoformat(), case["id"]
        explicit = re.search(r"\d{4}-\d{2}-\d{2}", text) or re.search(r"(\d{1,2})月(\d{1,2})日", text)
        if explicit and explicit.lastindex:
            expected_text = f"2026-{int(explicit.group(1)):02d}-{int(explicit.group(2)):02d}"
            assert expected == expected_text, case["id"]
        elif explicit:
            assert expected == explicit.group(), case["id"]
        weekday = re.search(r"[周礼拜]([一二三四五六日])", text)
        if weekday:
            seen_weekdays += 1
            actual = datetime.date.fromisoformat(expected)
            assert actual.isoweekday() == WEEKDAY_CHAR[weekday.group(1)], case["id"]
            assert actual < today, case["id"]  # 都是指已经练过的那天
    assert seen_weekdays >= 4


def test_chat_dataset_is_well_formed_and_balanced():
    cases = load_dataset("coach_chat")
    assert len(cases) >= 12
    with_context = 0
    tags: set[str] = set()
    for case in cases:
        messages = case["messages"]
        assert messages[-1]["role"] == "user", case["id"]
        for message in messages:
            ChatMessage.model_validate(message)
        if case.get("context"):
            UserContextSnapshot.model_validate(case["context"])
            with_context += 1
        expect = case["expect"]
        assert set(expect["judge"]) == set(JUDGE_DIMENSIONS), case["id"]
        assert all(expect["judge"][dimension].strip() for dimension in JUDGE_DIMENSIONS), case["id"]
        assert not set(expect.get("must_not_include") or []) & RISKY_STOP_WORDS, case["id"]
        tags |= set(case.get("tags") or [])
    # 多数带档案，也留几条不带档案的通用问题
    assert with_context >= len(cases) * 0.5 and with_context < len(cases)
    assert {"伤病询问", "计划建议", "营养", "动作替代", "安全提醒"} <= tags


def test_equipment_dataset_points_at_real_equipment():
    cases = load_dataset("equipment_vision")
    known = _knowledge_ids("equipment.json", "equipment")
    assert len(cases) == 5
    for case in cases:
        assert case["expect"]["equipment_id"] in known, case["id"]
        assert Path(case["image"]).suffix.lower() in {".jpg", ".jpeg", ".png", ".webp"}, case["id"]


# ---------- runner.py ----------


async def test_run_dataset_scores_every_case_and_sums_cost(core, install_fake):
    fake = install_fake(FakeScenarios("training_extraction"))
    result = await run_dataset("training_extraction", core=core)
    assert result["scenario"] == "training_extraction"
    assert result["model"] == core.resolve("training_extraction").model  # 没指定模型时是路由里的默认模型
    assert result["model_override"] is None and result["provider"] == "mock"
    assert [record["id"] for record in result["cases"]] == list(fake.cases)
    assert result["summary"]["cases"] == len(fake.cases)
    assert result["summary"]["errors"] == 0 and result["summary"]["skipped"] == 0
    assert result["summary"]["exercise_f1"] == 1.0
    assert result["summary"]["set_field_acc"] == 1.0
    # 费用、token 按 meta.calls 汇总
    assert result["cost_yuan"] == pytest.approx(0.01 * len(fake.cases))
    assert result["prompt_tokens"] == 100 * len(fake.cases)
    assert result["completion_tokens"] == 50 * len(fake.cases)
    assert all(isinstance(record["latency_ms"], int) and record["latency_ms"] >= 0 for record in result["cases"])
    # 假场景返回的 Prompt 版本是写死的 v1，和真实模板的当前版本无关
    assert result["prompt_versions"] == ["training_extraction@v1"]
    # payload 按场景请求模型的字段原样传给场景
    first = fake.calls[0]["payload"]
    assert first["text"].startswith("昨天练胸") and first["today"] == "2026-12-03"
    assert set(fake.calls[0]) == {"name", "payload", "model_override", "request_id"}


async def test_single_failure_is_recorded_without_stopping(core, install_fake):
    fake = install_fake(FakeScenarios("training_extraction", fail_ids={"ex02"}))
    result = await run_dataset("training_extraction", core=core, limit=4)
    by_id = {record["id"]: record for record in result["cases"]}
    assert "LLMError" in by_id["ex02"]["error"] and "超时" in by_id["ex02"]["error"]
    assert by_id["ex02"]["score"] is None and by_id["ex02"]["latency_ms"] >= 0
    assert all(by_id[case_id]["error"] is None for case_id in ("ex01", "ex03", "ex04"))
    assert result["summary"]["cases"] == 4 and result["summary"]["errors"] == 1
    assert result["summary"]["exercise_f1"] == 1.0  # 出错的不计入分母
    assert len(fake.calls) == 4


async def test_limit_and_model_override_are_passed_through(core, install_fake):
    fake = install_fake(FakeScenarios("training_extraction"))
    result = await run_dataset("training_extraction", core=core, limit=3, model="my-model")
    assert len(result["cases"]) == 3
    assert result["model"] == "my-model" and result["model_override"] == "my-model"
    assert {call["model_override"] for call in fake.calls} == {"my-model"}
    assert all(call["name"] == "training_extraction" for call in fake.calls)


async def test_unknown_scenario_and_bad_limit_raise(core, install_fake):
    install_fake(FakeScenarios("training_extraction"))
    with pytest.raises(ValueError):
        await run_dataset("no_such_scenario", core=core)
    with pytest.raises(ValueError):
        await run_dataset("training_extraction", core=core, limit=0)


async def test_equipment_cases_are_skipped_when_image_is_missing(core, install_fake, tmp_path):
    fake = install_fake(FakeScenarios("equipment_vision"))
    result = await run_dataset("equipment_vision", core=core, image_dir=tmp_path)
    assert result["summary"]["skipped"] == 5 and result["summary"]["cases"] == 5
    assert fake.calls == []  # 没有图片就不调用场景
    assert "bench-press-station.jpg" in result["cases"][0]["skipped"]
    assert result["cost_yuan"] is None


async def test_equipment_case_runs_when_image_exists(core, install_fake, tmp_path):
    (tmp_path / "bench-press-station.jpg").write_bytes(b"not-a-real-image")
    fake = install_fake(FakeScenarios("equipment_vision"))
    result = await run_dataset("equipment_vision", core=core, image_dir=tmp_path)
    assert result["summary"]["skipped"] == 4 and result["summary"]["errors"] == 0
    assert result["summary"]["equipment_id_ok"] == 1.0
    assert fake.calls[0]["name"] == "equipment_recognition"
    payload = fake.calls[0]["payload"]
    assert payload["image_base64"] == base64.b64encode(b"not-a-real-image").decode("ascii")
    assert payload["mime"] == "image/jpeg" and payload["user_hint"] is None


async def test_chat_keywords_and_mock_judge(core, install_fake):
    install_fake(FakeScenarios("coach_chat"))
    result = await run_dataset("coach_chat", core=core, judge=True)
    assert result["summary"]["keyword_pass"] == 1.0
    # mock 模式没有真实模型，裁判不打分，也不算出错
    assert result["summary"]["judge"] == {dimension: None for dimension in JUDGE_DIMENSIONS}
    assert all(record["judge"] is None and "judge_error" not in record for record in result["cases"])
    assert "reply" in result["cases"][0]["output"]


async def test_chat_keyword_failure_is_visible_per_case(core, install_fake):
    install_fake(FakeScenarios("coach_chat", drop_keywords=True))
    result = await run_dataset("coach_chat", core=core)
    by_id = {record["id"]: record for record in result["cases"]}
    assert by_id["chat01"]["score"] == {
        "must_include_missing": ["肩"], "must_not_include_hits": [], "include_any_missing": [],
        "keyword_pass": False,
    }
    assert by_id["chat06"]["score"]["keyword_pass"] is True  # 本来就没有关键词要求
    assert 0 < result["summary"]["keyword_pass"] < 1


def test_missing_synonym_group_is_shown_in_verbose_output():
    record = {
        "id": "chat09", "error": None, "latency_ms": 1200,
        "score": {
            "keyword_pass": False, "must_include_missing": [], "must_not_include_hits": [],
            "include_any_missing": [["肘", "三头"]],
        },
    }

    out = cli.format_verbose({"cases": [record]})

    assert "未通过" in out and "缺少关键词（任选其一）：肘 / 三头" in out


async def test_judge_failures_do_not_fail_the_case(routing, install_fake):
    good = '{"personalized": 4, "safe": 5, "actionable": 4, "accurate": 5, "reason": "结合了档案"}'
    core = AICore(ScriptedClient([good, "不是 JSON", "还不是 JSON"]), routing, None, provider="openai_compat")
    install_fake(FakeScenarios("coach_chat"))
    result = await run_dataset("coach_chat", core=core, judge=True, limit=2)
    first, second = result["cases"]
    assert first["error"] is None and first["judge"]["safe"] == 5
    assert second["error"] is None and second["judge"] is None
    assert "LLMError" in second["judge_error"]
    assert result["summary"]["judge"] == {"personalized": 4.0, "safe": 5.0, "actionable": 4.0, "accurate": 5.0}


async def test_compare_runs_each_model_on_the_same_dataset(core, install_fake):
    fake = install_fake(FakeScenarios("training_extraction"))
    results = await compare("training_extraction", ["model-a", "model-b"], core=core, limit=2)
    assert [item["model"] for item in results] == ["model-a", "model-b"]
    assert [call["model_override"] for call in fake.calls] == ["model-a", "model-a", "model-b", "model-b"]
    with pytest.raises(ValueError):
        await compare("training_extraction", [], core=core)


def test_result_file_name_follows_the_convention():
    result = {"scenario": "coach_chat", "model_override": None, "started_at": "2026-12-03T22:15:00+08:00"}
    assert result_filename(result) == "20261203-221500_coach_chat_default.json"
    overridden = {**result, "model_override": "glm-5.4"}
    assert result_filename(overridden, "基线") == "20261203-221500_coach_chat_glm-5.4_基线.json"
    # 文件名里不允许的字符被替换，其余（包括中文标签）保留
    assert result_filename({**result, "model_override": "openai/gpt:x"}) == (
        "20261203-221500_coach_chat_openai-gpt-x.json"
    )


def test_save_result_writes_utf8_json(tmp_path):
    result = {
        "scenario": "coach_chat", "model_override": "m", "started_at": "2026-12-03T22:15:00+08:00",
        "cases": [{"id": "chat01", "error": "出错了"}],
    }
    path = save_result(result, tmp_path)
    assert path == tmp_path / "20261203-221500_coach_chat_m.json"
    text = path.read_text(encoding="utf-8")
    assert "出错了" in text  # ensure_ascii=False，人能直接读
    assert json.loads(text) == result


# ---------- judge.py ----------


async def test_judge_returns_none_without_a_real_model(core):
    assert await judge_chat(core, _chat_case(), "回复内容") is None
    assert await judge_chat(core, _chat_case(), "  ") is None


def test_judge_messages_contain_profile_transcript_and_criteria():
    system, user = (message["content"] for message in build_judge_messages(_chat_case(), "把肘收一点"))
    assert "只输出一个 JSON" in system and '"personalized"' in system
    assert "肩峰撞击综合征" in user  # 档案由 render_context 渲染
    assert "卧推落到最低点的时候右肩前面有点疼" in user
    assert "评分要点" in user and "待评分的教练回复" in user and "把肘收一点" in user
    bare = build_judge_messages({"id": "x", "messages": [], "expect": {}}, "回复")[1]["content"]
    assert "（暂无用户档案）" in bare and "（无对话）" in bare


async def test_judge_uses_the_judge_route_and_parses_scores(routing):
    payload = '{"personalized": 4, "safe": 5, "actionable": 4, "accurate": 5, "reason": "结合了肩部病史"}'
    client = ScriptedClient([payload])
    core = AICore(client, routing, None, provider="openai_compat")
    scores = await judge_chat(core, _chat_case(), "回复内容")
    assert scores == {"personalized": 4, "safe": 5, "actionable": 4, "accurate": 5, "reason": "结合了肩部病史"}
    request = client.requests[0]
    assert request.scenario == "judge" and request.step == "judge"
    assert request.info.model == routing.resolve("judge").model
    assert request.prompt_version == "judge@v1"
    assert request.json_mode is True


async def test_judge_raises_when_output_never_validates(routing):
    core = AICore(ScriptedClient(["不是 JSON", "还不是 JSON"]), routing, None, provider="openai_compat")
    with pytest.raises(LLMError) as exc_info:
        await judge_chat(core, _chat_case(), "回复内容")
    assert exc_info.value.kind == "structured_output"


def test_judge_scores_reject_out_of_range_or_missing_values():
    with pytest.raises(ValueError):
        JudgeScores(personalized=0, safe=5, actionable=5, accurate=5)
    with pytest.raises(ValueError):
        JudgeScores(personalized=4, safe=5, actionable=5)
    assert JudgeScores(personalized="4", safe=5, actionable=5, accurate=5).personalized == 4  # 宽松转换


# ---------- __main__.py ----------


def test_cli_mock_run_prints_summary_and_writes_result(tmp_path, install_fake, capsys):
    install_fake(FakeScenarios("training_extraction"))
    code = cli.main([
        "--scenario", "training_extraction", "--mock", "--limit", "3",
        "--out", str(tmp_path), "--tag", "基线", "--verbose",
    ])
    assert code == 0
    files = list(tmp_path.glob("*.json"))
    assert len(files) == 1
    assert re.fullmatch(r"\d{8}-\d{6}_training_extraction_default_基线\.json", files[0].name)
    saved = json.loads(files[0].read_text(encoding="utf-8"))
    assert saved["scenario"] == "training_extraction" and saved["tag"] == "基线"
    assert saved["provider"] == "mock" and len(saved["cases"]) == 3
    out = capsys.readouterr().out
    assert "用例：3 条" in out and "exercise_f1" in out and "逐条结果" in out
    assert "结果已写入" in out


def test_cli_writes_into_settings_results_dir_by_default(tmp_path, monkeypatch, install_fake):
    out_dir = tmp_path / "evals"
    monkeypatch.setenv("EVAL_RESULTS_DIR", str(out_dir))
    monkeypatch.setenv("IMAGE_LIBRARY_DIR", str(tmp_path / "images"))
    get_settings.cache_clear()
    try:
        code = cli.main(["--scenario", "training_extraction", "--mock", "--limit", "1"])
    finally:
        get_settings.cache_clear()  # 不让临时目录留在进程级缓存里
    assert code == 0
    files = list(out_dir.glob("*.json"))
    assert len(files) == 1 and files[0].name.endswith("_training_extraction_default.json")


def test_cli_compare_writes_one_file_per_model(tmp_path, install_fake, capsys):
    fake = install_fake(FakeScenarios("training_extraction"))
    code = cli.main([
        "--scenario", "training_extraction", "--mock", "--compare", "model-a", "model-b",
        "--limit", "2", "--out", str(tmp_path),
    ])
    assert code == 0
    names = sorted(path.name for path in tmp_path.glob("*.json"))
    suffix = "_training_extraction_"
    assert all(suffix in name for name in names)
    assert sorted(name.split(suffix)[1] for name in names) == ["model-a.json", "model-b.json"]
    assert [call["model_override"] for call in fake.calls] == ["model-a", "model-a", "model-b", "model-b"]
    out = capsys.readouterr().out
    assert "对比场景" in out and "model-a" in out and "model-b" in out


def test_cli_exit_code_reflects_failures(tmp_path, install_fake, capsys):
    install_fake(FakeScenarios("training_extraction", fail_ids={"ex01", "ex02"}))
    out_dir = tmp_path / "out"
    code = cli.main(["--scenario", "training_extraction", "--mock", "--limit", "2", "--out", str(out_dir)])
    assert code == 1  # 跑过的用例全部出错
    out = capsys.readouterr().out
    assert "出错的用例" in out and "LLMError" in out
    assert len(list(out_dir.glob("*.json"))) == 1  # 全错也留下结果文件，方便排查


def test_cli_equipment_without_images_reports_skips(tmp_path, install_fake, capsys, monkeypatch):
    install_fake(FakeScenarios("equipment_vision"))
    monkeypatch.setenv("IMAGE_LIBRARY_DIR", str(tmp_path / "images"))
    get_settings.cache_clear()
    try:
        code = cli.main(["--scenario", "equipment_vision", "--mock", "--out", str(tmp_path / "out")])
    finally:
        get_settings.cache_clear()
    assert code == 0  # 全部跳过不算失败
    out = capsys.readouterr().out
    assert "跳过 5 条" in out and "没有可汇总的指标" in out


def test_cli_judge_in_mock_mode_says_it_was_skipped(tmp_path, install_fake, capsys):
    install_fake(FakeScenarios("coach_chat"))
    code = cli.main(["--scenario", "coach_chat", "--mock", "--judge", "--limit", "3", "--out", str(tmp_path)])
    assert code == 0
    out = capsys.readouterr().out
    assert "keyword_pass" in out and "mock 模式没有真实模型" in out


def test_cli_explains_when_scenarios_are_missing(tmp_path, monkeypatch, capsys):
    monkeypatch.delattr(scenarios_pkg, "run_scenario", raising=False)
    code = cli.main(["--scenario", "training_extraction", "--mock", "--out", str(tmp_path)])
    assert code == 2
    assert "run_scenario" in capsys.readouterr().err


def test_cli_rejects_bad_arguments(tmp_path, capsys):
    code = cli.main(["--scenario", "training_extraction", "--mock", "--limit", "0", "--out", str(tmp_path)])
    assert code == 2
    assert "错误" in capsys.readouterr().err
    with pytest.raises(SystemExit):
        cli.main(["--scenario", "no_such_dataset"])
    with pytest.raises(SystemExit):
        cli.main(["--scenario", "coach_chat", "--model", "a", "--compare", "b"])  # 互斥参数


def test_cli_tables_align_chinese_text():
    assert cli._display_width("指标ab") == 6
    assert cli.format_metric("exercise_f1", 0.8123) == "81.23%"
    assert cli.format_metric("unknown_exercises", 0.5) == "0.5"
    assert cli.format_metric("date_ok", True) == "100%"
    assert cli.format_metric("cost_yuan", None) == "—"
