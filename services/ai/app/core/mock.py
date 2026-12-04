"""mock 模式下各场景返回的固定内容。每一项都必须能通过对应结构的校验（有测试保证）。"""
from __future__ import annotations

import json
from typing import Any


def _sets(weight: float, reps: int, count: int, **extra: Any) -> list[dict[str, Any]]:
    base = {
        "weight": weight,
        "unit": "kg",
        "reps": reps,
        "rpe": None,
        "set_type": "normal",
        "duration_sec": None,
        "distance_m": None,
        "note": None,
    }
    return [{**base, **extra} for _ in range(count)]


EXTRACTION: dict[str, Any] = {
    "session": {
        "name": "上肢推",
        "date_text": "今天",
        "duration_min": 65,
        "body_parts": ["胸", "肩", "肱三头肌"],
        "location": "健身房",
        "session_rpe": 7,
    },
    "exercises": [
        {"raw_name": "卧推", "sets": _sets(60, 5, 5, rpe=7), "note": None},
        {"raw_name": "哑铃肩推", "sets": _sets(17.5, 10, 3), "note": None},
        {"raw_name": "三头下压", "sets": _sets(35, 12, 3), "note": None},
    ],
    "feedback": {
        "soreness": [{"area": "右肩前侧", "severity": 2, "note": "卧推底部轻微不适"}],
        "energy": 4,
        "sleep_hours": 7.5,
        "sleep_quality": 3,
        "notes": None,
    },
    "ambiguous": [],
}

IDENTIFICATION: dict[str, Any] = {
    "name": "杠铃平板卧推架",
    "category": "自由重量",
    "confidence": 0.86,
    "visible_parts": ["平板凳", "杠铃支架", "杠铃", "配重片"],
    "candidates": [
        {"name": "杠铃平板卧推架", "confidence": 0.86},
        {"name": "史密斯机", "confidence": 0.1},
    ],
    "description": "带支架的平板卧推凳，凳子上方架着一根杠铃。",
}

PERSONALIZATION: dict[str, Any] = {
    "suitable": True,
    "personal_notes": [
        "你有右肩肩峰撞击史，卧推时把肘部收向身体约 45°，减少肩前侧挤压。",
        "你的目标是增肌，建议每组留 1–2 次余量（RPE 7–8）。",
    ],
    "modifications": ["可以先用哑铃卧推热身，再上杠铃。"],
    "cautions": ["如果肩前侧出现刺痛，立即停止这一组。"],
}

CHAT_TEXT = (
    "从你档案看，你的目标是增肌、每周练 4 次，右肩有肩峰撞击史，所以安排上我建议这样：\n"
    "1. 推类动作（卧推、肩推）把肘部收向身体约 45°，组数各降 1 组，给肩留余量；\n"
    "2. 每次训练最后加 3 组面拉，补上肩后束和上背的量；\n"
    "3. 下周开始把下肢训练量提到和上肢一致，目前腿的组数只有胸的一半。\n"
    "如果训练中右肩出现刺痛而不是普通酸痛，就停掉那个动作，换成不痛的替代动作。"
)

SUMMARY_TEXT = (
    "用户目标增肌，每周 4 练；右肩有肩峰撞击史，卧推底部偶有不适。"
    "教练建议推类动作收肘、控制行程，并加入面拉；尚未确定下周下肢训练的安排。"
)


def mock_content(req: Any) -> str:
    scenario = req.scenario
    if scenario == "training_extraction":
        return json.dumps(EXTRACTION, ensure_ascii=False, indent=1)
    if scenario == "equipment_identify":
        return json.dumps(IDENTIFICATION, ensure_ascii=False, indent=1)
    if scenario == "equipment_personalize":
        return json.dumps(PERSONALIZATION, ensure_ascii=False, indent=1)
    if scenario == "conversation_summary":
        return SUMMARY_TEXT
    if scenario == "coach_chat":
        return CHAT_TEXT
    return "{}"
