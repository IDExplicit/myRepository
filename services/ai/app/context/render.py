"""把用户档案快照渲染成紧凑的文本块注入 Prompt。目标：300–500 token，只放对训练建议有用的信息。"""
from __future__ import annotations

from typing import Any

from app.context.schema import UserContextSnapshot

SEX_LABEL = {"male": "男", "female": "女", "other": "未说明"}
STATUS_LABEL = {"active": "当前存在", "history": "既往"}

NO_CONTEXT = "（暂无用户档案）"


def _num(value: float) -> str:
    return f"{value:g}"


def _session_line(session: Any) -> str:
    text = f"{session.date:%m-%d} {session.name or '训练'}"
    if session.rpe is not None:
        text += f"（RPE {_num(session.rpe)}）"
    if session.note:
        text += f"：{session.note}"
    return text


def render_context(snapshot: UserContextSnapshot | None) -> str:
    if snapshot is None:
        return NO_CONTEXT

    lines = ["【用户档案】"]

    basic = []
    if snapshot.sex:
        basic.append(SEX_LABEL.get(snapshot.sex, snapshot.sex))
    if snapshot.age is not None:
        basic.append(f"{snapshot.age} 岁")
    metrics = snapshot.body_metrics
    if metrics:
        if metrics.height_cm is not None and metrics.weight_kg is not None:
            basic.append(f"{_num(metrics.height_cm)}cm / {_num(metrics.weight_kg)}kg")
        if metrics.body_fat_pct is not None:
            basic.append(f"体脂 {_num(metrics.body_fat_pct)}%" + (f"（{metrics.measured_on}）" if metrics.measured_on else ""))
    if basic:
        lines.append("- 基本信息：" + "，".join(basic))

    goal = []
    if snapshot.goal:
        goal.append(f"目标：{snapshot.goal}")
    if snapshot.experience_level:
        goal.append(f"经验：{snapshot.experience_level}")
    schedule = []
    if snapshot.training_days_per_week:
        schedule.append(f"每周 {snapshot.training_days_per_week} 练")
    if snapshot.session_length_min:
        schedule.append(f"每次约 {snapshot.session_length_min} 分钟")
    if schedule:
        goal.append("；".join(schedule))
    if goal:
        lines.append("- " + "；".join(goal))

    if snapshot.available_equipment:
        lines.append("- 可用器械：" + "、".join(snapshot.available_equipment))

    injuries = []
    for injury in snapshot.injuries:
        text = f"{injury.area} {injury.description}（{STATUS_LABEL.get(injury.status, injury.status)}）"
        if injury.medical_advice:
            text += f"，医嘱：{injury.medical_advice}"
        injuries.append(text)
    if injuries:
        lines.append("- 伤病史：" + "；".join(injuries))

    pains = []
    for pain in snapshot.pain_notes:
        text = pain.area + (f"（{pain.when}）" if pain.when else "")
        if pain.severity is not None:
            text += f" 程度 {pain.severity}/5"
        pains.append(text)
    if pains:
        lines.append("- 近期不适：" + "；".join(pains))

    if snapshot.recent_4_week_volume:
        lines.append(
            "- 近 4 周训练量：" + " / ".join(f"{v.muscle} {v.hard_sets} 组" for v in snapshot.recent_4_week_volume)
        )
    if snapshot.recent_sessions:
        lines.append("- 最近训练：" + "；".join(_session_line(s) for s in snapshot.recent_sessions[:6]))
    if snapshot.current_plan:
        lines.append("- 当前计划：" + snapshot.current_plan)

    extras = list(snapshot.preferences) + ([snapshot.notes] if snapshot.notes else [])
    if extras:
        lines.append("- 偏好与备注：" + "；".join(extras))

    return "\n".join(lines)
