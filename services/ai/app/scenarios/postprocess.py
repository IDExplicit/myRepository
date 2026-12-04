"""训练记录的确定性后处理：日期解析、单位换算、动作名归一化。全部是纯函数，不调用模型。"""
from __future__ import annotations

import datetime as dt
import re

from app.context.schema import UserContextSnapshot
from app.knowledge.base import ExerciseKB
from app.schemas.extraction import (
    ExerciseItem,
    ExtractedLog,
    ProcessedExercise,
    ProcessedSession,
    ProcessedSet,
    TrainingLogResult,
)

LB_TO_KG = 0.45359237
# 模型把“做到力竭”记为 set_type=failure；力竭即 RPE 10，这里补上，免得每组都要用户再填
FAILURE_RPE = 10.0

LB_WARNING = "已将磅换算为公斤"

# 日期的几种说法 → 距今天数。“昨晚”指昨晚那次训练，算昨天
_RELATIVE_DAYS = {
    "大前天": 3, "前天": 2, "昨天": 1, "昨日": 1, "昨晚": 1,
    "今天": 0, "今日": 0, "今儿": 0, "今晚": 0,
}
# 长的在前，保证“大前天”不会被“前天”抢先匹配
_RELATIVE_RE = re.compile("|".join(sorted(_RELATIVE_DAYS, key=len, reverse=True)))
_WEEKDAY_RE = re.compile(r"(上上|上|这|本)?(?:周|星期|礼拜)([一二三四五六日天])")
_ISO_RE = re.compile(r"(?<!\d)(\d{4})\s*[-/.]\s*(\d{1,2})\s*[-/.]\s*(\d{1,2})(?!\d)")
_MONTH_DAY_RE = re.compile(r"(?<!\d)(\d{1,2})\s*月\s*(\d{1,2})\s*[日号]")
_YEAR_MONTH_DAY_RE = re.compile(r"(?<!\d)(\d{4})\s*年\s*(\d{1,2})\s*月\s*(\d{1,2})\s*[日号]")
_SLASH_RE = re.compile(r"(?<![\d/])(\d{1,2})/(\d{1,2})(?![\d/])")
_DOT_RE = re.compile(r"(?<![\d.])(\d{1,2})\.(\d{1,2})(?![\d.])")
# 紧跟重量 / 次数 / 时长单位的数字不是日期（如 12.5kg、12.5 公斤）
_UNIT_AFTER_RE = re.compile(
    r"\s*(?:kg|lb|lbs|km(?![a-z])|公斤|千克|磅|个|次|组|秒|分钟|小时|公里|千米|米)", re.IGNORECASE
)
# 在全文里找数字日期时，只认出现在句子开头的：“12.1 练胸”是日期，
# “二头 12.5 3x12”“RPE 7.5”“精力 4/5”这些句子中间的数字不是（实测都曾被误当成日期）
_CLAUSE_START_RE = re.compile(r"(?:^|[\n，。；、：！？!?,.;:])\s*$")
# 只说了时段（“早上”“晚上练”）就是今天。“睡前”是一种课的名称（“睡前核心”），不算日期
_TIME_OF_DAY_RE = re.compile(r"凌晨|清早|早晨|早上|上午|中午|午后|下午|傍晚|晚上|夜里")
_WEEKDAYS = {"一": 0, "二": 1, "三": 2, "四": 3, "五": 4, "六": 5, "日": 6, "天": 6}


def to_kg(weight: float | None, unit: str | None) -> tuple[float | None, bool]:
    """返回 (公斤重量, 是否由磅换算)。磅按国际磅换算并保留 2 位小数。"""
    if weight is None:
        return None, False
    if unit == "lb":
        return round(weight * LB_TO_KG, 2), True
    return weight, False


def _relative_date(text: str, today: dt.date) -> dt.date | None:
    match = _RELATIVE_RE.search(text)
    if match is None:
        return None
    return today - dt.timedelta(days=_RELATIVE_DAYS[match.group(0)])


def _weekday_date(text: str, today: dt.date) -> dt.date | None:
    for match in _WEEKDAY_RE.finditer(text):
        target = _WEEKDAYS[match.group(2)]
        modifier = match.group(1)
        if modifier in ("上", "上上"):
            # “上周X”是上一个日历周里的周X（周一起算），不是“最近的周X再往前一周”：
            # 周四说的上周五就是 6 天前，不是 13 天前
            weeks_back = 2 if modifier == "上上" else 1
            return today - dt.timedelta(days=today.weekday() + 7 * weeks_back - target)
        back = (today.weekday() - target) % 7
        if modifier and today.weekday() < target:
            # “这周三”还没到：训练不可能发生在将来，交给上层提示用户
            continue
        return today - dt.timedelta(days=back)
    return None


def _calendar_date(month: int, day: int, today: dt.date, year: int | None = None) -> dt.date | None:
    """月日 → 日期。没写年份时取最近的一次已过去的日期（跨年时落到去年）。"""
    if not 1 <= month <= 12 or not 1 <= day <= 31:
        return None
    try:
        candidate = dt.date(year or today.year, month, day)
        if year is None and candidate > today:
            candidate = dt.date(today.year - 1, month, day)
    except ValueError:
        return None
    return candidate


def _find_date(phrase: str, today: dt.date, *, strict: bool) -> dt.date | None:
    """按 相对说法 → 周几 → 年月日 → 月日 → 斜杠 / 点号 → 时段 的顺序找第一个能解析的日期。

    strict=True 用于在全文里找：后面跟着单位的数字、出现在句子中间的数字都不算日期。
    """
    if found := _relative_date(phrase, today):
        return found
    if found := _weekday_date(phrase, today):
        return found
    # 年月日的两种写法分组顺序一致：年、月、日
    for regex in (_ISO_RE, _YEAR_MONTH_DAY_RE):
        for match in regex.finditer(phrase):
            year, month, day = map(int, match.groups())
            if found := _calendar_date(month, day, today, year):
                return found
    for match in _MONTH_DAY_RE.finditer(phrase):
        month, day = map(int, match.groups())
        if found := _calendar_date(month, day, today):
            return found
    for regex in (_SLASH_RE, _DOT_RE):
        for match in regex.finditer(phrase):
            opens_clause = _CLAUSE_START_RE.search(phrase, 0, match.start()) is not None
            if strict and (_UNIT_AFTER_RE.match(phrase, match.end()) or not opens_clause):
                continue
            month, day = map(int, match.groups())
            if found := _calendar_date(month, day, today):
                return found
    if _TIME_OF_DAY_RE.search(phrase):
        return today
    return None


def _has_date_basis(text: str | None, date_text: str | None, today: dt.date) -> bool:
    """模型的 date_text 在原话里有没有依据：原话里有日期说法，或 date_text 就是从原话里抄下来的。"""
    if not text or not text.strip():
        return True  # 没有原话可核对，只能相信模型
    copied = "".join((date_text or "").split())
    if _find_date(text, today, strict=True) is not None:
        return True
    return bool(copied) and copied in "".join(text.split())


def resolve_date(text: str | None, date_text: str | None, today: dt.date) -> dt.date | None:
    """把“昨天”“上周三”“12月1日”这类说法解析成日期；解析不出来返回 None。

    先看模型摘出的 date_text，解析不出来再到全文里找。
    模型自己补的日期不作数：原话里没有任何日期说法、date_text 也不是从原话里抄的，就当作没提供，
    默认值留给应用层去定（实测有模型会给没写日期的原话直接填上今天）。
    """
    if date_text and date_text.strip():
        found = _find_date(date_text, today, strict=False)
        if found is not None:
            return found if _has_date_basis(text, date_text, today) else None
    if text:
        return _find_date(text, today, strict=True)
    return None


def date_warning(date_text: str | None, text: str | None, today: dt.date) -> str:
    """resolve_date 没有给出日期时，说明原因。"""
    if not (date_text and date_text.strip()):
        return "未提供训练日期，请手动选择"
    if _find_date(date_text, today, strict=False) is not None:
        return f"原话里没有提到训练日期，模型自行填了“{date_text}”，未采用，请手动选择"
    return f"无法解析训练日期“{date_text}”"


def _log_text(log: ExtractedLog) -> str:
    """调用方没有传原文时，用模型输出里的文字字段凑一份“全文”来找日期。"""
    parts = [log.session.name or "", log.session.date_text or "", log.feedback.notes or ""]
    parts += [item.note or "" for item in log.feedback.soreness]
    parts += [item.note or "" for item in log.exercises]
    parts += list(log.ambiguous)
    return "\n".join(part for part in parts if part)


def _session_duration_min(log: ExtractedLog) -> int | None:
    """整次时长：用户明说了就用模型抄下来的；整次只做了一个计时动作时，它的时长就是整次时长。

    做了多个动作时留空（各动作的时长在各自的组里），要不要相加由应用层决定。
    """
    if log.session.duration_min is not None:
        return log.session.duration_min
    if len(log.exercises) != 1:
        return None
    seconds = sum(s.duration_sec or 0 for s in log.exercises[0].sets)
    return round(seconds / 60) if seconds else None


def _merge_adjacent_duplicates(items: list[ExerciseItem]) -> list[ExerciseItem]:
    """把相邻的同名动作合成一条。

    实测模型偶尔把一个动作拆成两条输出，其中一条没有组数（“三头下压”6 组后面又跟了一条空的“三头下压”），
    留着会多出一条空记录。只合并相邻的：训练中途又回来做几组同一个动作时，两条之间隔着别的动作，那种保持原样。
    """
    merged: list[ExerciseItem] = []
    for item in items:
        previous = merged[-1] if merged else None
        if previous is not None and previous.raw_name.strip() == item.raw_name.strip():
            notes = list(dict.fromkeys(note for note in (previous.note, item.note) if note))
            merged[-1] = previous.model_copy(
                update={"sets": [*previous.sets, *item.sets], "note": "；".join(notes) or None}
            )
        else:
            merged.append(item)
    return merged


def _process_sets(item: ExerciseItem) -> tuple[list[ProcessedSet], bool]:
    sets: list[ProcessedSet] = []
    converted_any = False
    for s in item.sets:
        weight_kg, converted = to_kg(s.weight, s.unit)
        rpe = FAILURE_RPE if s.set_type == "failure" and s.rpe is None else s.rpe
        converted_any = converted_any or converted
        sets.append(
            ProcessedSet(
                weight_kg=weight_kg,
                unit_converted=converted,
                reps=s.reps,
                rpe=rpe,
                set_type=s.set_type,
                duration_sec=s.duration_sec,
                distance_m=s.distance_m,
                note=s.note,
            )
        )
    return sets, converted_any


def process_log(
    log: ExtractedLog,
    *,
    today: dt.date,
    context: UserContextSnapshot | None,
    kb: ExerciseKB,
    text: str | None = None,
) -> TrainingLogResult:
    """把模型输出变成可以直接入库的结果：解析日期、换算单位、归一化动作名、给出伤病提醒。

    text 是用户原话，只在模型没有给出 date_text 时用来找日期；不传则用模型输出里的文字字段。
    """
    warnings: list[str] = []
    unresolved: list[str] = [item.strip() for item in log.ambiguous if item and item.strip()]

    source = text if text is not None else _log_text(log)
    date_text = log.session.date_text
    resolved = resolve_date(source, date_text, today)
    if resolved is None:
        warnings.append(date_warning(date_text, source, today))

    converted_any = False
    exercises: list[ProcessedExercise] = []
    for item in _merge_adjacent_duplicates(log.exercises):
        match = kb.normalize(item.raw_name)
        entry = kb.get(match.id) if match.id else None
        sets, converted = _process_sets(item)
        converted_any = converted_any or converted
        if match.status == "unknown":
            warnings.append(f"“{item.raw_name}”未收录，已按原话记录")
            unresolved.append(f"“{item.raw_name}”未收录，请确认动作名称")
        elif match.status == "ambiguous":
            unresolved.append(f"“{item.raw_name}”可能是：{'、'.join(match.candidates)}，请选择")
        exercises.append(
            ProcessedExercise(
                raw_name=item.raw_name,
                exercise_id=match.id,
                name=entry["name"] if entry else item.raw_name,
                match=match,
                muscles=list(entry.get("muscles") or []) if entry else [],
                caution=kb.caution_for(entry, context) if entry else None,
                sets=sets,
                note=item.note,
            )
        )
    if converted_any:
        warnings.append(LB_WARNING)

    session = ProcessedSession(
        date=resolved,
        date_text=log.session.date_text,
        name=log.session.name,
        duration_min=_session_duration_min(log),
        body_parts=log.session.body_parts,
        location=log.session.location,
        session_rpe=log.session.session_rpe,
    )
    return TrainingLogResult(
        session=session,
        exercises=exercises,
        feedback=log.feedback,
        warnings=warnings,
        unresolved=unresolved,
    )
