"""包含匹配的降级规则：原话里出现了该动作本身不用的器械，说明是动作库没收录的另一个变式。"""
from __future__ import annotations

import json

import pytest

from app.knowledge import ExerciseKB, get_exercise_kb


def _exercise(exercise_id: str, name: str, aliases: list[str], muscles: list[str], equipment: list[str]) -> dict:
    return {"id": exercise_id, "name": name, "aliases": aliases, "muscles": muscles, "equipment": equipment}


KB = {
    "version": 1,
    "exercises": [
        _exercise("crunch", "卷腹", ["仰卧卷腹"], ["腹"], ["自重", "瑜伽垫"]),
        _exercise("face_pull", "面拉", [], ["肩"], ["绳索"]),
        _exercise("bench", "杠铃卧推", ["卧推"], ["胸"], ["杠铃", "卧推架"]),
        _exercise("squat_bb", "杠铃深蹲", ["深蹲"], ["股四头肌"], ["杠铃"]),
    ],
}


@pytest.fixture
def kb(tmp_path):
    path = tmp_path / "exercises.json"
    path.write_text(json.dumps(KB, ensure_ascii=False), encoding="utf-8")
    return ExerciseKB.load(path)


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        # 换了器械：是另一个变式，归到基础动作但要提示用户核对
        ("瑜伽球卷腹", ("crunch", "fuzzy", 0.7)),
        ("弹力带面拉", ("face_pull", "fuzzy", 0.7)),
        ("史密斯机卧推", ("bench", "fuzzy", 0.7)),
        # 器械没变，只是加了描述：仍然是确定的别名匹配
        ("瑜伽垫卷腹", ("crunch", "alias", 0.85)),
        ("绳索面拉", ("face_pull", "alias", 0.85)),
        ("杠铃卧推（宽握）", ("bench", "alias", 0.85)),
        ("杠铃深蹲（宽站距）", ("squat_bb", "alias", 0.85)),
    ],
)
def test_containment_is_downgraded_only_when_apparatus_changes(kb, raw, expected):
    match = kb.normalize(raw)

    assert (match.id, match.status, match.score) == expected


def test_real_knowledge_base_flags_stability_ball_crunch():
    kb = get_exercise_kb()
    plain = kb.normalize("卷腹")
    compound = kb.normalize("瑜伽球卷腹")

    assert plain.id == compound.id == "crunch"
    assert (plain.status, compound.status) == ("exact", "fuzzy")


def test_real_knowledge_base_keeps_cable_variants_as_alias():
    kb = get_exercise_kb()

    assert kb.normalize("绳索划船").status == "alias"
    assert kb.normalize("绳索面拉").status == "alias"
