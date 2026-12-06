"""训练记录后处理：日期解析、磅换算、力竭、未收录动作、伤病提醒。纯函数，全部离线。"""
from __future__ import annotations

import datetime as dt
import json

import pytest

from app.context.schema import UserContextSnapshot
from app.core.mock import EXTRACTION
from app.knowledge import ExerciseKB, get_exercise_kb
from app.scenarios.postprocess import (
    FAILURE_RPE,
    LB_WARNING,
    date_warning,
    process_log,
    resolve_date,
    to_kg,
)
from app.schemas.extraction import (
    ExtractedLog,
    ProcessedExercise,
    ProcessedSession,
    TrainingLogResult,
)

TODAY = dt.date(2026, 12, 3)  # 周四


def _exercise(
    exercise_id: str,
    name: str,
    aliases: list[str],
    muscles: list[str],
    stress: dict[str, str],
    avoid_if: list[str] | None = None,
    easier: list[str] | None = None,
) -> dict:
    return {
        "id": exercise_id,
        "name": name,
        "aliases": aliases,
        "muscles": muscles,
        "equipment": ["杠铃"],
        "stress": stress,
        "avoid_if": avoid_if or [],
        "easier": easier or [],
    }


KB_DATA = {
    "version": 1,
    "exercises": [
        _exercise(
            "barbell_bench_press", "杠铃卧推", ["卧推", "平板卧推"], ["胸", "肱三头肌"],
            {"肩": "中", "腕": "中"}, ["肩峰撞击", "肩袖"], ["dumbbell_bench_press"],
        ),
        _exercise("dumbbell_bench_press", "哑铃卧推", [], ["胸"], {"肩": "低"}),
        _exercise("dumbbell_shoulder_press", "哑铃肩推", [], ["肩"], {"肩": "中"}, ["肩峰撞击"]),
        _exercise("triceps_pushdown", "三头下压", [], ["肱三头肌"], {"肘": "中"}),
        _exercise(
            "barbell_back_squat", "杠铃深蹲", ["深蹲"], ["股四头肌", "臀"],
            {"腰": "高", "膝": "高"}, ["腰突", "膝痛"], ["leg_press"],
        ),
        _exercise("leg_press", "腿举", ["倒蹬"], ["股四头肌"], {"膝": "中"}),
        # “飞鸟”被两个动作共用
        _exercise("db_fly", "哑铃飞鸟", ["飞鸟"], ["胸"], {"肩": "中"}),
        _exercise("cable_fly", "绳索飞鸟", ["飞鸟"], ["胸"], {"肩": "低"}),
    ],
}


def set_item(
    weight: float | None = None,
    unit: str | None = None,
    reps: int | None = None,
    rpe: float | None = None,
    set_type: str = "normal",
) -> dict:
    return {"weight": weight, "unit": unit, "reps": reps, "rpe": rpe, "set_type": set_type}


def make_log(
    *exercises: tuple[str, list[dict]],
    date_text: str | None = None,
    ambiguous: list[str] | None = None,
    name: str = "练胸",
    soreness: list[dict] | None = None,
) -> ExtractedLog:
    return ExtractedLog.model_validate(
        {
            "session": {
                "name": name, "date_text": date_text, "duration_min": 60, "body_parts": ["胸"],
                "location": "健身房", "session_rpe": 7,
            },
            "exercises": [{"raw_name": raw, "sets": sets} for raw, sets in exercises],
            "feedback": {
                "soreness": soreness or [], "energy": 3, "sleep_hours": 7, "sleep_quality": 3
            },
            "ambiguous": ambiguous or [],
        }
    )


@pytest.fixture
def kb(tmp_path):
    path = tmp_path / "exercises.json"
    path.write_text(json.dumps(KB_DATA, ensure_ascii=False), encoding="utf-8")
    return ExerciseKB.load(path)


def _process(
    kb: ExerciseKB,
    log: ExtractedLog,
    text: str | None = None,
    context: UserContextSnapshot | None = None,
) -> TrainingLogResult:
    return process_log(log, today=TODAY, context=context, kb=kb, text=text)


# ---------- resolve_date ----------


@pytest.mark.parametrize(
    ("date_text", "expected"),
    [
        ("2026-12-01", dt.date(2026, 12, 1)),
        ("2026年12月1日", dt.date(2026, 12, 1)),
        ("12月1日", dt.date(2026, 12, 1)),
        ("12月1号", dt.date(2026, 12, 1)),
        ("12.1", dt.date(2026, 12, 1)),
        ("12/1", dt.date(2026, 12, 1)),
        ("今天", TODAY),
        ("昨天", dt.date(2026, 12, 2)),
        ("前天", dt.date(2026, 12, 1)),
        ("大前天", dt.date(2026, 11, 30)),
        ("周三", dt.date(2026, 12, 2)),
        ("星期三", dt.date(2026, 12, 2)),
        ("礼拜四", TODAY),
        ("本周三", dt.date(2026, 12, 2)),
        ("这周三", dt.date(2026, 12, 2)),
        ("上周三", dt.date(2026, 11, 25)),
        ("上上周三", dt.date(2026, 11, 18)),
    ],
)
def test_resolve_date_supports_common_writings(date_text, expected):
    assert resolve_date("", date_text, TODAY) == expected


def test_weekday_without_modifier_is_the_most_recent_past_one():
    # 2026-12-03 是周四：“周五”“周日”都指上周
    assert resolve_date("", "周五", TODAY) == dt.date(2026, 11, 27)
    assert resolve_date("", "周日", TODAY) == dt.date(2026, 11, 29)
    # 周日记在周一：就是昨天
    assert resolve_date("", "周日", dt.date(2026, 12, 7)) == dt.date(2026, 12, 6)


def test_this_week_weekday_in_the_future_is_not_resolved():
    # 今天周四，“这周五”还没到：训练不可能发生在将来
    assert resolve_date("", "这周五", TODAY) is None
    assert resolve_date("", "周五", dt.date(2026, 12, 4)) == dt.date(2026, 12, 4)


def test_dates_cross_year_boundary():
    new_year = dt.date(2026, 1, 3)  # 周六

    assert resolve_date("", "12月31日", new_year) == dt.date(2025, 12, 31)
    assert resolve_date("12月28日练的", None, new_year) == dt.date(2025, 12, 28)
    assert resolve_date("", "上周三", dt.date(2026, 1, 1)) == dt.date(2025, 12, 24)
    assert resolve_date("", "1月2日", new_year) == dt.date(2026, 1, 2)


@pytest.mark.parametrize("date_text", ["月初", "13月45日", "2月30日", "", None])
def test_unparseable_date_text_returns_none(date_text):
    assert resolve_date("", date_text, TODAY) is None


def test_date_is_found_in_full_text_when_date_text_is_empty():
    assert resolve_date("12.1 练胸，卧推 60kg 5x5", None, TODAY) == dt.date(2026, 12, 1)
    assert resolve_date("上周三晚上练的腿", None, TODAY) == dt.date(2026, 11, 25)


@pytest.mark.parametrize(
    "text",
    ["哑铃肩推 17.5kg 3x10", "哑铃肩推 17.5 公斤 3x10", "12.10.8 做了三组", "卧推 5/3/1", "平板支撑 60 秒"],
)
def test_numbers_followed_by_units_are_not_dates(text):
    assert resolve_date(text, None, TODAY) is None


def test_date_text_wins_over_full_text():
    assert resolve_date("今天补记昨天的训练", "昨天", TODAY) == dt.date(2026, 12, 2)
    # date_text 解析不出来时退回全文
    assert resolve_date("上周三练的", "月初", TODAY) == dt.date(2026, 11, 25)


@pytest.mark.parametrize(
    ("date_text", "expected"),
    [
        ("今儿", TODAY), ("今日", TODAY), ("今晚", TODAY),
        ("昨晚", dt.date(2026, 12, 2)),
        ("早上", TODAY), ("晚上", TODAY),
    ],
)
def test_colloquial_words_and_time_of_day(date_text, expected):
    # 实测：模型把“今儿”“早上”“晚上”原样抄进 date_text，代码不认识就解析成了 null
    assert resolve_date("", date_text, TODAY) == expected


def test_last_week_weekday_is_the_previous_calendar_week():
    # 2026-12-03 是周四：上周五是 6 天前，不是 13 天前
    assert resolve_date("", "上周五", TODAY) == dt.date(2026, 11, 27)
    assert resolve_date("", "上周日", TODAY) == dt.date(2026, 11, 29)
    assert resolve_date("", "上周一", dt.date(2026, 12, 7)) == dt.date(2026, 11, 30)
    assert resolve_date("", "上上周五", TODAY) == dt.date(2026, 11, 20)
    assert resolve_date("", "上上上周五", TODAY) == dt.date(2026, 11, 13)


@pytest.mark.parametrize(
    ("text", "date_text"),
    [
        ("上个月最后一个星期五的下午练的胸", "上个月最后一个星期五"),  # 句子里还有时段词，也不能被当成今天
        ("前年冬天刚办完健身卡那会儿的十二月份的第一个星期五练的胸", None),
        ("月底的周五练的背", "月底的周五"),
        ("第三个周三练了腿", None),
        ("去年冬天的周五", None),
        ("半年前的周三", None),
        ("下周三练胸", "下周三"),  # 还没发生
    ],
)
def test_weekday_with_other_modifiers_is_not_guessed(text, date_text):
    # 实测：“上个月最后一个星期五”曾被悄悄解析成本周的星期五，而且没有任何提示。
    # 复合说法确定性代码不猜：解析不出来，日期让用户在确认卡片上选
    assert resolve_date(text, date_text, TODAY) is None
    if date_text:
        assert date_warning(date_text, text, TODAY) == f"无法解析训练日期“{date_text}”"


@pytest.mark.parametrize(
    ("date_text", "expected"),
    [
        ("这周的周三", dt.date(2026, 12, 2)),
        ("我是周三练的", dt.date(2026, 12, 2)),
        ("周三下午练的", dt.date(2026, 12, 2)),
    ],
)
def test_weekday_in_ordinary_sentences_still_resolves(date_text, expected):
    assert resolve_date("", date_text, TODAY) == expected


@pytest.mark.parametrize(
    "text",
    [
        "推日：卧推 100 5x5（@9），推肩 40 3x8，二头 12.5 3x12",  # 没写单位的重量
        "上肢推：卧推 72.5kg 5x5 @8，75分钟，整体 RPE 7.5。",  # RPE
        "全程 55 分钟，RPE 6.5，精力 4/5。",  # 评分
    ],
)
def test_numbers_inside_a_sentence_are_not_dates(text):
    # 实测：模型把没写日期的 date_text 留空后，全文扫描曾把这些数字当成 12 月 5 日、7 月 5 日、4 月 5 日
    assert resolve_date(text, None, TODAY) is None


def test_numeric_date_at_the_start_of_a_sentence_is_found_in_full_text():
    assert resolve_date("卧推 60kg 5x5，12.1 补记", None, TODAY) == dt.date(2026, 12, 1)


def test_date_invented_by_the_model_is_rejected():
    text = "卧推热身 40kg 2组x10，正式组 60kg 5x5"
    # 实测：有模型会给没写日期的原话直接填上今天
    assert resolve_date(text, "2026-12-03", TODAY) is None
    assert resolve_date(text, "今天", TODAY) is None
    # 原话里确实写了日期：模型照抄、或者换算过，都照常解析
    assert resolve_date("12/1 练的", "12/1", TODAY) == dt.date(2026, 12, 1)
    assert resolve_date("我12/1练的", "12/1", TODAY) == dt.date(2026, 12, 1)
    assert resolve_date("早上跑步机跑了 5 公里", "2026-12-03 早上", TODAY) == TODAY


# ---------- to_kg ----------


def test_to_kg_converts_pounds():
    assert to_kg(135, "lb") == (61.23, True)
    assert to_kg(100, "lb") == (45.36, True)
    assert to_kg(17.5, "lb") == (7.94, True)


def test_to_kg_leaves_kg_and_empty_values_alone():
    assert to_kg(60, "kg") == (60, False)
    assert to_kg(60, None) == (60, False)
    assert to_kg(None, "lb") == (None, False)


# ---------- process_log ----------


def test_pounds_are_converted_and_reported_once(kb):
    log = make_log(
        ("卧推", [set_item(135, "lb", 5), set_item(145, "lb", 5)]),
        ("深蹲", [set_item(225, "lb", 5)]),
        date_text="今天",
    )

    result = _process(kb, log)

    bench, squat = result.exercises
    assert bench.sets[0].weight_kg == 61.23 and bench.sets[0].unit_converted is True
    assert squat.sets[0].weight_kg == 102.06
    # 两个动作都有磅，整份记录只提示一次
    assert result.warnings.count(LB_WARNING) == 1
    assert result.warnings == [LB_WARNING]


def test_bodyweight_sets_have_no_weight(kb):
    log = make_log(("杠铃卧推", [set_item(None, None, 20, set_type="bodyweight")]), date_text="今天")

    first = _process(kb, log).exercises[0].sets[0]

    assert (first.weight_kg, first.unit_converted, first.reps, first.set_type) == (
        None, False, 20, "bodyweight"
    )


def test_failure_sets_without_rpe_get_rpe_10(kb):
    log = make_log(
        (
            "卧推",
            [
                set_item(60, "kg", 8, set_type="failure"),
                set_item(60, "kg", 6, rpe=9, set_type="failure"),
            ],
        ),
        date_text="今天",
    )

    first, second = _process(kb, log).exercises[0].sets

    assert first.rpe == FAILURE_RPE == 10
    assert first.set_type == "failure"
    assert second.rpe == 9  # 用户自己写了 RPE 就尊重原话


def test_unknown_exercise_goes_to_warnings_and_unresolved(kb):
    log = make_log(
        ("卧推", [set_item(60, "kg", 5)]), ("壶铃风车", [set_item(16, "kg", 10)]), date_text="今天"
    )

    result = _process(kb, log)

    kettle = result.exercises[1]
    assert kettle.exercise_id is None
    assert kettle.name == "壶铃风车"  # 未收录时标准名等于原话
    assert kettle.match.status == "unknown"
    assert kettle.caution is None and kettle.muscles == []
    assert kettle.sets[0].weight_kg == 16
    assert any("壶铃风车" in warning and "未收录" in warning for warning in result.warnings)
    assert any("壶铃风车" in item for item in result.unresolved)


def test_ambiguous_exercise_needs_user_choice(kb):
    log = make_log(("飞鸟", [set_item(10, "kg", 12)]), date_text="今天", ambiguous=["飞鸟没写组数"])

    result = _process(kb, log)

    fly = result.exercises[0]
    assert fly.exercise_id is None and fly.name == "飞鸟"
    assert fly.match.status == "ambiguous"
    assert sorted(c.name for c in fly.match.candidates) == ["哑铃飞鸟", "绳索飞鸟"]
    # 候选带 ID：用户选中后业务后端直接按 ID 入库
    assert sorted(c.id for c in fly.match.candidates) == ["cable_fly", "db_fly"]
    # 模型的 ambiguous 在前，代码补出的在后
    assert result.unresolved == ["飞鸟没写组数", "“飞鸟”可能是：哑铃飞鸟、绳索飞鸟，请选择"]


def test_adjacent_duplicate_exercise_is_merged(kb):
    # 实测：模型把同一个动作输出成“有组数的一条 + 一条空的”两条同名记录
    log = make_log(
        ("三头下压", [set_item(40, "kg", 10)]),
        ("三头下压", []),
        ("杠铃卧推", [set_item(60, "kg", 5)]),
        date_text="今天",
    )

    result = _process(kb, log)

    assert [exercise.raw_name for exercise in result.exercises] == ["三头下压", "杠铃卧推"]
    assert len(result.exercises[0].sets) == 1


def test_adjacent_duplicates_keep_every_set_and_note(kb):
    log = ExtractedLog.model_validate(
        {
            "session": {
                "name": "练手臂", "date_text": "今天", "duration_min": 40, "body_parts": ["肱三头肌"],
                "location": "健身房", "session_rpe": 7,
            },
            "exercises": [
                {"raw_name": "三头下压", "sets": [set_item(40, "kg", 10)], "note": "第一组很轻松"},
                {"raw_name": "三头下压", "sets": [set_item(30, "kg", 12), set_item(20, "kg", 15)], "note": "递减组"},
            ],
            "feedback": {"soreness": [], "energy": 3, "sleep_hours": 7, "sleep_quality": 3},
            "ambiguous": [],
        }
    )

    exercise = _process(kb, log).exercises[0]

    assert [(s.weight_kg, s.reps) for s in exercise.sets] == [(40, 10), (30, 12), (20, 15)]
    assert exercise.note == "第一组很轻松；递减组"


def test_same_exercise_done_again_later_is_not_merged(kb):
    # 中途又回来做几组同一个动作是正常的，两条之间隔着别的动作时保持原样
    log = make_log(
        ("深蹲", [set_item(60, "kg", 5)]),
        ("卧推", [set_item(60, "kg", 5)]),
        ("深蹲", [set_item(60, "kg", 5)]),
        date_text="今天",
    )

    result = _process(kb, log)

    assert [exercise.raw_name for exercise in result.exercises] == ["深蹲", "卧推", "深蹲"]


def _timed(seconds: int) -> dict:
    return {"weight": None, "unit": None, "reps": None, "rpe": None, "set_type": "timed", "duration_sec": seconds}


def _cardio_log(*exercises: tuple[str, list[dict]], duration_min: int | None = None) -> ExtractedLog:
    return ExtractedLog.model_validate(
        {
            "session": {"name": "有氧", "date_text": "今天", "duration_min": duration_min},
            "exercises": [{"raw_name": raw, "sets": sets} for raw, sets in exercises],
        }
    )


def test_single_timed_exercise_gives_the_session_its_duration(kb):
    # “早上跑步机跑了 5 公里，用时 32 分钟”：整次只有一个计时动作，它的时长就是整次时长
    log = _cardio_log(("跑步机", [_timed(1920)]))

    assert _process(kb, log).session.duration_min == 32


def test_stated_duration_wins_over_timed_sets(kb):
    log = _cardio_log(("跑步机", [_timed(1200)]), ("椭圆机", [_timed(1200)]), duration_min=45)

    assert _process(kb, log).session.duration_min == 45


def test_duration_is_left_empty_when_several_exercises_were_done(kb):
    # 各动作的时长在各自的组里；要不要相加由应用层决定
    log = _cardio_log(("椭圆机", [_timed(2400)]), ("动感单车", [_timed(1200)]))

    assert _process(kb, log).session.duration_min is None
    assert [s.duration_sec for s in _process(kb, log).exercises[0].sets] == [2400]


def test_duration_stays_empty_without_timed_sets(kb):
    log = _cardio_log(("卧推", [set_item(60, "kg", 5)]))

    assert _process(kb, log).session.duration_min is None


def test_unparseable_date_is_reported(kb):
    log = make_log(("卧推", []), date_text="月初")

    result = _process(kb, log, text="月初练的")

    assert result.session.date is None
    assert result.session.date_text == "月初"
    assert "无法解析训练日期“月初”" in result.warnings


def test_missing_date_is_reported(kb):
    result = _process(kb, make_log(("卧推", [])))

    assert result.session.date is None
    assert "未提供训练日期，请手动选择" in result.warnings


def test_invented_date_is_reported(kb):
    result = _process(kb, make_log(("卧推", []), date_text="2026-12-03"), text="卧推 60kg 5x5")

    assert result.session.date is None
    assert result.session.date_text == "2026-12-03"
    assert "原话里没有提到训练日期，模型自行填了“2026-12-03”，未采用，请手动选择" in result.warnings


def test_date_comes_from_date_text_or_raw_text(kb):
    assert _process(kb, make_log(("卧推", []), date_text="昨天")).session.date == dt.date(2026, 12, 2)
    assert _process(kb, make_log(("卧推", [])), text="上周三练的").session.date == dt.date(2026, 11, 25)


def test_date_is_searched_in_model_notes_when_raw_text_is_missing(kb):
    log = ExtractedLog.model_validate(
        {"session": {}, "exercises": [{"raw_name": "杠铃卧推", "sets": [], "note": "12.1 补记"}]}
    )

    assert _process(kb, log).session.date == dt.date(2026, 12, 1)


def test_caution_is_added_from_user_injuries(kb, sample_context):
    log = make_log(("卧推", [set_item(60, "kg", 5)]), ("深蹲", []), date_text="今天")

    result = _process(kb, log, context=sample_context)

    bench, squat = result.exercises
    assert bench.exercise_id == "barbell_bench_press"
    assert bench.name == "杠铃卧推"
    assert (bench.match.status, bench.match.score) == ("alias", 0.95)
    assert bench.muscles == ["胸", "肱三头肌"]
    # 样例档案有肩峰撞击史：卧推给出提醒，并点名替代动作
    assert bench.caution is not None
    assert "肩峰撞击" in bench.caution and "哑铃卧推" in bench.caution
    # 档案里没有腰膝问题，深蹲不给提醒
    assert squat.caution is None


def test_no_context_means_no_caution(kb):
    result = _process(kb, make_log(("卧推", []), date_text="今天"))

    assert result.exercises[0].caution is None


def test_session_and_feedback_are_passed_through(kb):
    log = make_log(
        ("卧推", [set_item(60, "kg", 5, rpe=7)]),
        date_text="昨天",
        name="上肢推",
        soreness=[{"area": "右肩前侧", "severity": 2, "note": "轻微不适"}],
    )

    result = _process(kb, log)

    assert result.session == ProcessedSession(
        date=dt.date(2026, 12, 2),
        date_text="昨天",
        name="上肢推",
        duration_min=60,
        body_parts=["胸"],
        location="健身房",
        session_rpe=7,
    )
    assert result.feedback.soreness[0].area == "右肩前侧"
    assert result.exercises[0].sets[0].rpe == 7
    assert result.warnings == [] and result.unresolved == []


# ---------- 候选带 muscles / caution ----------
# 用户在小程序里选中候选后，入库的就是候选带的 muscles / caution。知识层只做匹配，
# 这两项由 process_log 按动作库和用户档案补，否则选完的动作没有部位、没有伤病提醒


def test_ambiguous_candidates_carry_muscles(kb):
    log = make_log(("飞鸟", [set_item(10, "kg", 12)]), date_text="今天")

    fly = _process(kb, log).exercises[0]

    # 候选带的部位就是各自条目里的；动作本身还没有归属，部位和提醒仍是空的
    assert sorted((c.id, c.muscles, c.caution) for c in fly.match.candidates) == [
        ("cable_fly", ["胸"], None), ("db_fly", ["胸"], None),
    ]
    assert fly.muscles == [] and fly.caution is None


@pytest.mark.parametrize(
    ("raw", "status"),
    [("杠铃卧推", "exact"), ("卧推", "alias"), ("杠铃深顿", "fuzzy"), ("壶铃风车", "unknown")],
)
def test_other_match_statuses_are_untouched(kb, raw, status, sample_context):
    exercise = _process(kb, make_log((raw, []), date_text="今天"), context=sample_context).exercises[0]

    # 只有 ambiguous 才去补候选。其余几种的 match 就是 normalize 的结果，部位和提醒照旧按命中的条目算
    assert exercise.match == kb.normalize(raw)
    assert (exercise.match.status, exercise.match.candidates) == (status, [])
    entry = kb.get(exercise.exercise_id) if exercise.exercise_id else None
    assert exercise.muscles == (list(entry["muscles"]) if entry else [])
    assert exercise.caution == kb.caution_for(entry, sample_context)


# ---------- 真实动作库里的歧义：「划船」----------
# 「划船」被坐姿绳索划船、杠铃划船、哑铃划船、坐姿划船机、划船机共用，又没有器械词、部位词可以消歧，
# 是用户真的会碰到的歧义。动作库还在扩充，这里不断言候选有哪些，只断言每个候选带的值是对的


def _rowing_exercise(context: UserContextSnapshot | None) -> ProcessedExercise:
    log = make_log(("划船", [set_item(50, "kg", 10)]), date_text="今天")
    return process_log(log, today=TODAY, context=context, kb=get_exercise_kb()).exercises[0]


def _injury_context(area: str, description: str) -> UserContextSnapshot:
    return UserContextSnapshot.model_validate(
        {"injuries": [{"area": area, "description": description, "status": "history"}]}
    )


@pytest.mark.parametrize(
    "context", [None, UserContextSnapshot(nickname="小明")], ids=["no-context", "context-without-injuries"]
)
def test_live_rowing_candidates_carry_muscles_and_no_caution_without_hit(context):
    kb = get_exercise_kb()
    row = _rowing_exercise(context)
    match = row.match

    assert (match.status, match.id) == ("ambiguous", None)
    assert row.exercise_id is None and row.muscles == [] and row.caution is None
    # 候选还是 normalize 给出的那些（顺序、id、name 都没动），只是多了部位和提醒
    raw = kb.normalize("划船")
    assert match.score == raw.score
    assert [(c.id, c.name) for c in match.candidates] == [(c.id, c.name) for c in raw.candidates]
    assert len(match.candidates) >= 2
    for candidate in match.candidates:
        assert candidate.muscles == kb.get(candidate.id)["muscles"]
        # 没有档案、或者档案里没有伤病：都不给提醒
        assert candidate.caution is None


@pytest.mark.parametrize(
    ("area", "description"),
    [("腰", "腰椎间盘突出（腰突）"), ("右肩", "肩袖损伤")],
    ids=["lower-back", "rotator-cuff"],
)
def test_live_rowing_candidate_values_equal_a_direct_match(area, description):
    kb = get_exercise_kb()
    context = _injury_context(area, description)

    # 候选带的提醒就是拿它的条目直接问 caution_for 的结果：选了它，等于当时就匹配到了它
    for candidate in _rowing_exercise(context).match.candidates:
        entry = kb.get(candidate.id)
        assert candidate.caution == kb.caution_for(entry, context)

        direct = process_log(
            make_log((entry["name"], []), date_text="今天"), today=TODAY, context=context, kb=kb
        ).exercises[0]
        assert direct.exercise_id == candidate.id
        assert (direct.muscles, direct.caution) == (candidate.muscles, candidate.caution)


def test_live_rowing_candidates_each_get_their_own_caution():
    # 现在的数据里，杠铃划船 / 哑铃划船 / 划船机的 avoid_if 提到腰突，有提醒；坐姿绳索划船 / 坐姿划船机没有。
    # 两类都得有，才说明提醒是按候选各自算的，不是整个动作共用一句
    kb = get_exercise_kb()
    candidates = _rowing_exercise(_injury_context("腰", "腰椎间盘突出（腰突）")).match.candidates

    with_caution = [c for c in candidates if c.caution]
    assert with_caution and len(with_caution) < len(candidates)
    for candidate in with_caution:
        assert kb.get(candidate.id)["name"] in candidate.caution


# ---------- MockClient 的固定输出 ----------


def test_mock_extraction_is_processed(kb, sample_context):
    log = ExtractedLog.model_validate(EXTRACTION)

    result = _process(kb, log, text="今天练胸，卧推 60kg 5x5", context=sample_context)

    assert isinstance(result, TrainingLogResult)
    assert result.session.date == TODAY  # date_text 是“今天”
    assert [exercise.exercise_id for exercise in result.exercises] == [
        "barbell_bench_press", "dumbbell_shoulder_press", "triceps_pushdown",
    ]
    bench = result.exercises[0]
    assert bench.raw_name == "卧推" and bench.name == "杠铃卧推"
    assert [(s.weight_kg, s.reps, s.rpe) for s in bench.sets] == [(60, 5, 7)] * 5
    assert bench.caution is not None and "肩" in bench.caution
    assert result.warnings == [] and result.unresolved == []


def test_mock_extraction_against_live_knowledge_base():
    # 约定保留的种子别名：卧推 → barbell_bench_press
    result = process_log(
        ExtractedLog.model_validate(EXTRACTION),
        today=TODAY,
        context=None,
        kb=get_exercise_kb(),
        text="今天练胸",
    )

    assert result.exercises[0].exercise_id == "barbell_bench_press"
