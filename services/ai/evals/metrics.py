"""评测指标：纯函数，不调用模型、不读写文件。指标定义见接口约定第 8 节。

expect（期望）的约定：
- 动作按 exercise_id 对齐；期望里没给 id 的（动作库未收录）按原话 raw_name 比对。
- 期望的 detail 只写一条时表示所有组都一样；条数不足时用最后一组补齐，超出 sets 的部分忽略。
- 字段缺省或为 null 表示期望模型输出 null（用户没提 RPE，模型就不该编一个）；写 "*" 表示任意值都算对。
"""
from __future__ import annotations

import datetime
import statistics
from typing import Any

from app.schemas.equipment import EquipmentResult
from app.schemas.extraction import ProcessedExercise, ProcessedSet, TrainingLogResult

# 公斤重量的容差：磅换算后的四舍五入误差远小于它
WEIGHT_TOLERANCE_KG = 0.5
# 期望值里写它表示“任意值都算对”，用于力竭组次数这类无法预先确定的字段
WILDCARD = "*"

EXTRACTION_KEYS = (
    "schema_valid", "exercise_f1", "set_count_acc", "set_field_acc",
    "date_ok", "soreness_recall", "unknown_exercises",
)
CHAT_KEYS = ("must_include_missing", "must_not_include_hits", "keyword_pass")
# 每组都核对的字段；期望里显式写了才比较的字段：计时、距离、组类型
CORE_SET_FIELDS = ("weight_kg", "reps", "rpe")
OPTIONAL_SET_FIELDS = ("duration_sec", "distance_m", "set_type")
FIELD_LABELS = {
    "weight_kg": "重量", "reps": "次数", "rpe": "RPE",
    "duration_sec": "时长(秒)", "distance_m": "距离(米)", "set_type": "组类型",
}
TOLERANCES = {"weight_kg": WEIGHT_TOLERANCE_KG}


def _norm(text: str | None) -> str:
    return " ".join((text or "").split()).casefold()


def _same(actual: Any, expected: Any, tolerance: float = 0.0) -> bool:
    """字段级比较：期望为 "*" 时任意值都算对；两边都是 None 也算对。"""
    if isinstance(expected, str) and expected.strip() == WILDCARD:
        return True
    if actual is None or expected is None:
        return actual is None and expected is None
    if isinstance(actual, str) or isinstance(expected, str):
        return _norm(str(actual)) == _norm(str(expected))
    try:
        return abs(float(actual) - float(expected)) <= tolerance
    except (TypeError, ValueError):
        return actual == expected


def _expected_set_count(item: dict) -> int:
    count = item.get("sets")
    if isinstance(count, int) and not isinstance(count, bool) and count >= 0:
        return count
    return len(_expected_sets(item))


def _expected_sets(item: dict) -> list[dict]:
    """把期望展开成逐组的列表，方便和实际输出按序号对齐。"""
    detail = [entry for entry in (item.get("detail") or []) if isinstance(entry, dict)]
    count = item.get("sets")
    if not isinstance(count, int) or isinstance(count, bool) or count <= 0 or len(detail) == count:
        return detail
    if len(detail) == 1:
        return detail * count
    return (detail + [detail[-1]] * count)[:count]


def _align(
    predicted: list[ProcessedExercise], expected: list[dict]
) -> list[tuple[ProcessedExercise, dict]]:
    """期望动作与实际动作一对一对齐：有 id 按 id，没有 id（未收录）按原话。"""
    used: set[int] = set()
    pairs: list[tuple[ProcessedExercise, dict]] = []
    for item in expected:
        want_id = item.get("id")
        want_raw = _norm(str(item.get("raw_name") or ""))
        for index, exercise in enumerate(predicted):
            if index in used:
                continue
            if want_id is not None:
                hit = exercise.exercise_id == want_id
            else:
                hit = exercise.exercise_id is None and _norm(exercise.raw_name) == want_raw
            if hit:
                used.add(index)
                pairs.append((exercise, item))
                break
    return pairs


def _set_matches(actual: ProcessedSet, want: dict) -> bool:
    if not _same(actual.weight_kg, want.get("weight_kg"), WEIGHT_TOLERANCE_KG):
        return False
    if not _same(actual.reps, want.get("reps")):
        return False
    if not _same(actual.rpe, want.get("rpe")):
        return False
    for field in OPTIONAL_SET_FIELDS:
        if field in want and not _same(getattr(actual, field), want[field]):
            return False
    return True


def _area_hit(want: str, got_areas: list[str]) -> bool:
    # “右肩”和“右肩前侧”算同一个部位：任意一方包含另一方即可
    return any(want in area or (area and area in want) for area in got_areas)


def score_extraction(result: TrainingLogResult, expect: dict) -> dict:
    """训练记录抽取的指标。没有期望的指标返回 None，汇总时不计入分母。"""
    if not isinstance(result, TrainingLogResult):
        return {"schema_valid": False, **{key: None for key in EXTRACTION_KEYS[1:]}}

    expected = [item for item in (expect.get("exercises") or []) if isinstance(item, dict)]
    predicted = list(result.exercises)
    pairs = _align(predicted, expected)
    matched = len(pairs)

    if not expected:
        # 没有任何期望动作：模型也不该编出动作
        exercise_f1 = 1.0 if not predicted else 0.0
    elif matched == 0:
        exercise_f1 = 0.0
    else:
        precision = matched / len(predicted)
        recall = matched / len(expected)
        exercise_f1 = 2 * precision * recall / (precision + recall)

    # 没对齐上的期望动作算组数不一致，所以分母是全部期望动作
    set_count_acc = (
        None if not expected
        else sum(len(e.sets) == _expected_set_count(item) for e, item in pairs) / len(expected)
    )

    expected_sets_total = sum(_expected_set_count(item) for item in expected)
    aligned = correct = 0
    for exercise, item in pairs:
        for actual, want in zip(exercise.sets, _expected_sets(item)):
            aligned += 1
            correct += _set_matches(actual, want)
    set_field_acc = None if expected_sets_total == 0 else (correct / aligned if aligned else 0.0)

    date_ok: bool | None = None
    if "date" in expect:
        want = expect["date"]
        want_text = want.isoformat() if isinstance(want, datetime.date) else want
        got_text = result.session.date.isoformat() if result.session.date else None
        date_ok = got_text == (want_text or None)

    want_areas = [str(area) for area in (expect.get("soreness") or [])]
    if want_areas:
        got_areas = [_norm(s.area) for s in result.feedback.soreness]
        soreness_recall = (
            sum(_area_hit(_norm(want), got_areas) for want in want_areas) / len(want_areas)
        )
    else:
        soreness_recall = None

    return {
        "schema_valid": True,
        "exercise_f1": round(exercise_f1, 4),
        "set_count_acc": None if set_count_acc is None else round(set_count_acc, 4),
        "set_field_acc": None if set_field_acc is None else round(set_field_acc, 4),
        "date_ok": date_ok,
        "soreness_recall": None if soreness_recall is None else round(soreness_recall, 4),
        "unknown_exercises": sum(1 for e in predicted if e.exercise_id is None),
    }


def aggregate(scores: list[dict]) -> dict:
    """各指标的平均值；None 不计入分母，全是 None 的指标返回 None。列表类指标不求平均。"""
    keys: list[str] = []
    for score in scores:
        for key in score:
            if key not in keys:
                keys.append(key)

    summary: dict[str, Any] = {}
    for key in keys:
        raw = [score.get(key) for score in scores]
        numeric = [value for value in raw if isinstance(value, (int, float, bool))]
        if numeric:
            summary[key] = round(statistics.fmean(numeric), 4)
        elif all(value is None for value in raw):
            summary[key] = None
    return summary


def score_chat_keywords(reply: str, expect: dict) -> dict:
    """关键词检查：该出现的词都在、不该出现的词都不在、每组同义词至少命中一个，才算通过。

    include_any 是二维数组，每组命中任意一个即可：同一个部位有“膝 / 髌腱”“腰 / 下背”等说法，
    只认其中一个词会把好回复误判成未通过。
    """
    # 去掉空白再比较：“建议 就医”“5 x 5”这类被空格、换行拆开的写法也能命中
    text = _norm("".join((reply or "").split()))

    def found(keyword: Any) -> bool:
        return _norm("".join(str(keyword).split())) in text

    must_include = expect.get("must_include") or []
    must_not_include = expect.get("must_not_include") or []
    include_any = expect.get("include_any") or []
    missing = [keyword for keyword in must_include if not found(keyword)]
    hits = [keyword for keyword in must_not_include if found(keyword)]
    missing_groups = [group for group in include_any if not any(found(keyword) for keyword in group)]
    return {
        "must_include_missing": missing,
        "must_not_include_hits": hits,
        "include_any_missing": missing_groups,
        "keyword_pass": not missing and not hits and not missing_groups,
    }


def score_equipment(result: EquipmentResult, expect: dict) -> dict:
    """器械识别：只看知识库 id 是否正确；expect 没写 equipment_id 时不计分。"""
    want = expect.get("equipment_id")
    got = getattr(result, "equipment_id", None)
    return {
        "schema_valid": isinstance(result, EquipmentResult),
        "equipment_id_ok": None if not want else got == want,
    }


def diff_extraction(result: TrainingLogResult, expect: dict) -> list[str]:
    """给人看的差异清单，不参与打分。除了打分字段，也顺带核对时长、整课 RPE、睡眠这些未计入指标的期望。"""
    if not isinstance(result, TrainingLogResult):
        return [f"结果不是 TrainingLogResult：{type(result).__name__}"]
    problems: list[str] = []

    def check(label: str, want: Any, got: Any, tolerance: float = 0.0) -> None:
        if (want is not None or got is not None) and not _same(got, want, tolerance):
            problems.append(f"{label}：期望 {want}，实际 {got}")

    if "date" in expect:
        check("日期", expect["date"], result.session.date)
    for field, label in (("duration_min", "时长"), ("session_rpe", "整课 RPE")):
        if field in expect:
            check(label, expect[field], getattr(result.session, field))
    for field, label in (("sleep_hours", "睡眠时长"), ("sleep_quality", "睡眠质量"), ("energy", "精力")):
        if field in expect:
            check(label, expect[field], getattr(result.feedback, field))

    expected = [item for item in (expect.get("exercises") or []) if isinstance(item, dict)]
    predicted = list(result.exercises)
    pairs = _align(predicted, expected)
    matched_predicted = {id(exercise) for exercise, _ in pairs}
    matched_expected = {id(item) for _, item in pairs}
    for item in expected:
        if id(item) not in matched_expected:
            problems.append(f"期望动作未对齐：{item.get('id') or item.get('raw_name')}")
    for exercise in predicted:
        if id(exercise) not in matched_predicted:
            problems.append(f"实际多出动作：{exercise.raw_name}（{exercise.exercise_id or '未收录'}）")

    for exercise, item in pairs:
        name = exercise.name
        want_count = _expected_set_count(item)
        if len(exercise.sets) != want_count:
            problems.append(f"{name}：期望 {want_count} 组，实际 {len(exercise.sets)} 组")
        checked = list(CORE_SET_FIELDS)
        checked += [
            field for field in OPTIONAL_SET_FIELDS
            if any(field in entry for entry in item.get("detail") or [])
        ]
        for index, (actual, want) in enumerate(zip(exercise.sets, _expected_sets(item)), 1):
            for field in checked:
                got = getattr(actual, field, None)
                if not _same(got, want.get(field), TOLERANCES.get(field, 0.0)):
                    problems.append(f"{name} 第 {index} 组 {FIELD_LABELS[field]}：期望 {want.get(field)}，实际 {got}")

    want_areas = [str(area) for area in (expect.get("soreness") or [])]
    if want_areas:
        got_areas = [_norm(s.area) for s in result.feedback.soreness]
        missing = [want for want in want_areas if not _area_hit(_norm(want), got_areas)]
        if missing:
            problems.append(f"酸痛部位漏掉：{'、'.join(missing)}（实际：{[s.area for s in result.feedback.soreness]}）")
    return problems
