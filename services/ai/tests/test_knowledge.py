"""知识库：加载、归一化、分组目录、伤病提醒。

消歧和 ambiguous 用临时 JSON 文件测，不依赖 data/*.json 的扩充进度；只有最后一组用例检查种子数据里约定保留的条目。
"""
from __future__ import annotations

import json
from pathlib import Path

import pytest

from app.context.schema import UserContextSnapshot
from app.knowledge import (
    EquipmentKB,
    ExerciseKB,
    KnowledgeDataError,
    clear_knowledge_cache,
    get_equipment_kb,
    get_exercise_kb,
)
from app.schemas.common import MatchInfo


def _exercise(
    exercise_id: str,
    name: str,
    aliases: list[str],
    muscles: list[str],
    equipment: list[str],
    stress: dict[str, str] | None = None,
    avoid_if: list[str] | None = None,
    easier: list[str] | None = None,
) -> dict:
    return {
        "id": exercise_id,
        "name": name,
        "aliases": aliases,
        "muscles": muscles,
        "equipment": equipment,
        "stress": stress or {},
        "avoid_if": avoid_if or [],
        "easier": easier or [],
    }


# “飞鸟”“划船”“弯举”各被多个动作共用；“俯身划船”是两个动作共用的完整别名
SHARED = {
    "version": 1,
    "exercises": [
        _exercise("flye_db", "哑铃飞鸟", ["飞鸟", "胸部飞鸟"], ["胸"], ["哑铃"], {"肩": "中"}),
        _exercise("flye_cable", "绳索飞鸟", ["飞鸟"], ["胸"], ["绳索"], {"肩": "低"}),
        _exercise("flye_reverse", "反向飞鸟", ["飞鸟"], ["肩"], ["哑铃"], {"肩": "中"}),
        _exercise("row_bb", "杠铃划船", ["划船", "俯身划船"], ["背"], ["杠铃"], {"腰": "高"}),
        _exercise("row_db", "哑铃划船", ["划船", "俯身划船"], ["背"], ["哑铃"], {"腰": "中"}),
        _exercise("curl_leg", "腿弯举", ["弯举"], ["腘绳肌"], ["固定器械"]),
        _exercise("curl_db", "哑铃弯举", ["弯举"], ["肱二头肌"], ["哑铃"], {"肘": "低"}, ["肘内侧"]),
        _exercise(
            "squat_bb",
            "杠铃深蹲",
            ["深蹲", "蹲腿"],
            ["股四头肌", "臀"],
            ["杠铃"],
            {"腰": "高", "膝": "高"},
            ["腰突", "椎间盘", "膝痛"],
            ["leg_press"],
        ),
        _exercise("leg_press", "腿举", ["倒蹬"], ["股四头肌"], ["固定器械"], {"膝": "中"}),
        _exercise("rdl", "罗马尼亚硬拉", ["RDL", "罗马硬拉"], ["腘绳肌", "臀"], ["杠铃"], {"腰": "中"}),
    ],
}

EQUIPMENT = {
    "version": 1,
    "equipment": [
        {"id": "bench", "name": "杠铃平板卧推架", "aliases": ["卧推架", "卧推凳"]},
        # “深蹲架”既是史密斯机的别名，又是下面深蹲架的标准名
        {"id": "smith", "name": "史密斯机", "aliases": ["史密斯", "深蹲架"]},
        {"id": "rack", "name": "深蹲架", "aliases": []},
    ],
}


def _write(path: Path, data: dict) -> Path:
    path.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
    return path


def _load_exercises(tmp_path: Path, data: dict) -> ExerciseKB:
    return ExerciseKB.load(_write(tmp_path / "exercises.json", data))


def _snapshot(**kwargs) -> UserContextSnapshot:
    return UserContextSnapshot.model_validate(kwargs)


@pytest.fixture
def kb(tmp_path):
    return _load_exercises(tmp_path, SHARED)


# ---------- normalize ----------


def test_exact_standard_name(kb):
    match = kb.normalize("杠铃深蹲")

    assert match.status == "exact"
    assert match.score == 1.0
    assert match.id == "squat_bb"
    assert match.name == "杠铃深蹲"


def test_matching_ignores_case_space_and_edge_punctuation(kb):
    assert kb.normalize(" rdl ").status == "alias"  # 英文别名不区分大小写
    assert kb.normalize("ＲＤＬ").id == "rdl"  # 全角
    assert kb.normalize("杠铃深蹲。").status == "exact"


def test_alias(kb):
    match = kb.normalize("深蹲")

    assert (match.id, match.name, match.status, match.score) == ("squat_bb", "杠铃深蹲", "alias", 0.95)
    assert match.candidates == []


def test_shared_alias_is_disambiguated_by_equipment_word(kb):
    # 原文包含共用别名“飞鸟”；“绳索”只对应其中一个候选
    match = kb.normalize("绳索夹胸飞鸟")

    assert (match.id, match.status, match.score) == ("flye_cable", "alias", 0.85)


def test_shared_alias_is_disambiguated_by_body_part(kb):
    # “弯举”同时是腿弯举和哑铃弯举的别名，“二头”指向肱二头肌
    assert kb.normalize("二头弯举").id == "curl_db"


def test_disambiguation_narrows_by_equipment_then_body_part(kb):
    # “哑铃”先筛掉绳索飞鸟，剩下哑铃飞鸟和反向飞鸟，再用“肩”选出反向飞鸟
    assert kb.normalize("哑铃肩部飞鸟").id == "flye_reverse"


def test_shared_alias_without_clues_is_ambiguous(kb):
    match = kb.normalize("飞鸟")

    assert match.status == "ambiguous"
    assert match.id is None
    assert match.name == "飞鸟"
    assert [c.name for c in match.candidates] == ["哑铃飞鸟", "绳索飞鸟", "反向飞鸟"]


def test_shared_alias_exact_match_is_ambiguous_without_clues(kb):
    match = kb.normalize("俯身划船")

    assert (match.status, match.score) == ("ambiguous", 0.95)
    assert [(c.id, c.name) for c in match.candidates] == [("row_bb", "杠铃划船"), ("row_db", "哑铃划船")]


def test_clues_that_match_no_candidate_do_not_force_a_pick(kb):
    # 原文里的器械词（壶铃）和所有候选都对不上，部位词也分不出：仍然是 ambiguous，而不是随便选一个
    assert kb.normalize("壶铃飞鸟").status == "ambiguous"


def test_containment_takes_the_longest_term(kb):
    # 同时包含“深蹲”和“杠铃深蹲”，按最长的算
    match = kb.normalize("杠铃深蹲（宽站距）")
    assert (match.id, match.status, match.score) == ("squat_bb", "alias", 0.85)
    assert kb.normalize("倒蹬机").id == "leg_press"


def test_fuzzy_matches_typos(kb):
    match = kb.normalize("杠铃深顿")  # 相似度 0.75

    assert (match.id, match.status) == ("squat_bb", "fuzzy")
    assert match.score == pytest.approx(0.75 * 0.8)


def test_fuzzy_is_ambiguous_when_top_two_are_close(tmp_path):
    pair = [_exercise("a", "哑铃侧平举", [], ["肩"], []), _exercise("b", "杠铃侧平举", [], ["肩"], [])]
    kb = _load_exercises(tmp_path, {"exercises": pair})

    match = kb.normalize("铃片侧平举")  # 和两者都只差一个字

    assert match.status == "ambiguous"
    assert match.id is None
    assert sorted(c.name for c in match.candidates) == ["哑铃侧平举", "杠铃侧平举"]
    assert match.score == pytest.approx(0.8 * 0.8)


@pytest.mark.parametrize("raw", ["不存在的动作", "推", ""])
def test_unknown(kb, raw):
    match = kb.normalize(raw)

    assert match == MatchInfo(id=None, name=raw, status="unknown", score=0.0, candidates=[])


# ---------- catalog_text ----------


def test_catalog_text_groups_by_primary_muscle_in_canonical_order(kb):
    text = kb.catalog_text()
    lines = text.splitlines()

    # 胸、背、肩……的顺序固定，不随数据文件里的先后变化
    assert [line.split("：")[0] for line in lines] == ["胸", "背", "肩", "肱二头肌", "股四头肌", "腘绳肌"]
    assert lines[0] == "胸：哑铃飞鸟、绳索飞鸟"
    assert "背：杠铃划船、哑铃划船" in lines
    # 每个动作只按主部位出现一次
    assert text.count("罗马尼亚硬拉") == 1
    assert "腘绳肌：腿弯举、罗马尼亚硬拉" in lines


# ---------- caution_for ----------


def test_caution_for_hits_injury_description_and_names_joints_and_alternatives(kb):
    snapshot = _snapshot(injuries=[{"area": "腰", "description": "腰椎间盘突出", "status": "history"}])

    caution = kb.caution_for(kb.get("squat_bb"), snapshot)

    assert caution is not None
    assert kb.caution_keyword(kb.get("squat_bb"), snapshot) == "椎间盘"
    assert "椎间盘" in caution
    assert "杠铃深蹲" in caution
    assert "腰、膝" in caution  # 高负荷关节
    assert "腿举" in caution  # 替代动作的标准名


def test_caution_for_matches_pain_written_as_area_plus_timing(kb):
    # avoid_if 写的是“膝痛”，档案里部位（膝盖）和疼痛（下蹲时疼痛）是分开写的
    snapshot = _snapshot(pain_notes=[{"area": "膝盖", "when": "下蹲时疼痛", "severity": 3}])

    caution = kb.caution_for(kb.get("squat_bb"), snapshot)

    assert kb.caution_keyword(kb.get("squat_bb"), snapshot) == "膝痛"
    assert caution is not None and "膝" in caution


def test_caution_for_returns_none_without_hit(kb, sample_context):
    # 样例档案只有肩的问题，不会触发深蹲的腰膝提醒
    assert kb.caution_for(kb.get("squat_bb"), sample_context) is None
    assert kb.caution_for(kb.get("row_bb"), sample_context) is None  # avoid_if 为空
    assert kb.caution_for(kb.get("squat_bb"), None) is None
    assert kb.caution_for(None, sample_context) is None


def test_caution_for_does_not_invent_joints_or_alternatives(kb):
    # 哑铃弯举没有高 / 中负荷关节，也没有替代动作：提醒里不硬凑
    snapshot = _snapshot(injuries=[{"area": "左肘", "description": "肘内侧拉伤"}])

    caution = kb.caution_for(kb.get("curl_db"), snapshot)

    assert caution is not None
    assert "肘内侧" in caution and "哑铃弯举" in caution
    assert "负荷" not in caution and "换成" not in caution


def test_caution_for_accepts_equipment_entry(kb):
    # 器械条目没有 stress：关节负荷取关联动作，替代动作来自 alternatives
    station = {
        "id": "station",
        "name": "杠铃平板卧推架",
        "exercise_ids": ["squat_bb"],
        "avoid_if": ["腰突"],
        "alternatives": [{"name": "坐姿推胸器", "reason": "轨迹固定"}],
    }
    snapshot = _snapshot(injuries=[{"area": "腰", "description": "腰突"}])

    caution = kb.caution_for(station, snapshot)

    assert caution is not None
    assert "腰突" in caution and "杠铃平板卧推架" in caution
    assert "腰、膝" in caution
    assert "坐姿推胸器" in caution


# ---------- EquipmentKB ----------


@pytest.fixture
def equipment_kb(tmp_path):
    return EquipmentKB.load(_write(tmp_path / "equipment.json", EQUIPMENT))


def test_equipment_lookup_exact_alias_contains_unknown(equipment_kb):
    assert equipment_kb.lookup("杠铃平板卧推架") == MatchInfo(
        id="bench", name="杠铃平板卧推架", status="exact", score=1.0, candidates=[]
    )
    match = equipment_kb.lookup("卧推凳")
    assert (match.id, match.status, match.score) == ("bench", "alias", 0.95)

    match = equipment_kb.lookup("带支架的卧推凳")
    assert (match.id, match.status, match.score) == ("bench", "alias", 0.85)

    # 没有对应条目：status="unknown"、id=None
    assert equipment_kb.lookup("哑铃") == MatchInfo(id=None, name="哑铃", status="unknown", score=0.0)
    assert equipment_kb.get("bench")["name"] == "杠铃平板卧推架"
    assert equipment_kb.get("nope") is None


def test_equipment_lookup_prefers_exact_name_over_shared_alias(equipment_kb):
    # “深蹲架”是史密斯机的别名，也是深蹲架的标准名：标准名完全一致优先
    match = equipment_kb.lookup("深蹲架")

    assert (match.id, match.status, match.score) == ("rack", "exact", 1.0)


def test_equipment_shared_alias_is_ambiguous(tmp_path):
    kb = EquipmentKB.load(
        _write(
            tmp_path / "rowers.json",
            {
                "equipment": [
                    {"id": "seated_row", "name": "坐姿划船机", "aliases": ["划船机"]},
                    {"id": "water_row", "name": "水阻划船机", "aliases": ["划船机"]},
                ]
            },
        )
    )

    match = kb.lookup("划船机")

    assert match.status == "ambiguous"
    assert match.id is None
    assert sorted(c.name for c in match.candidates) == ["坐姿划船机", "水阻划船机"]
    # 器械匹配没有「选了它之后该入库的」部位和伤病提醒：候选的这两项留空
    assert all(c.muscles == [] and c.caution is None for c in match.candidates)


def test_equipment_catalog_text_lists_name_and_aliases(equipment_kb):
    assert equipment_kb.catalog_text() == "杠铃平板卧推架（卧推架、卧推凳）\n史密斯机（史密斯、深蹲架）\n深蹲架"


# ---------- 加载校验 ----------


def test_load_rejects_duplicate_ids(tmp_path):
    data = {"exercises": [_exercise("a", "甲", [], ["胸"], []), _exercise("a", "乙", [], ["胸"], [])]}

    with pytest.raises(KnowledgeDataError, match="重复ID"):
        _load_exercises(tmp_path, data)


def test_load_rejects_entries_that_are_not_objects(tmp_path):
    data = {"exercises": [_exercise("a", "甲", [], ["胸"], []), "__PART_2__"]}

    with pytest.raises(KnowledgeDataError, match="第 2 项不是对象"):
        _load_exercises(tmp_path, data)


def test_load_rejects_invalid_json(tmp_path):
    path = tmp_path / "exercises.json"
    path.write_text("{not json", encoding="utf-8")

    with pytest.raises(KnowledgeDataError, match="不是合法的 JSON"):
        ExerciseKB.load(path)


def test_load_warns_but_keeps_going_for_dangling_easier(tmp_path, caplog):
    data = {"exercises": [_exercise("a", "甲", [], ["胸"], [], easier=["ghost"])]}
    kb = _load_exercises(tmp_path, data)

    assert kb.get("a")["name"] == "甲"
    assert "ghost" in caplog.text


# ---------- 真实数据 ----------


def test_live_knowledge_keeps_seed_entries():
    # data/*.json 正在扩充，这里只检查约定保留的种子条目和别名
    exercises, equipment = get_exercise_kb(), get_equipment_kb()

    assert exercises.normalize("卧推").id == "barbell_bench_press"
    assert exercises.normalize("深蹲").id == "barbell_back_squat"
    assert exercises.normalize("高位下拉").id == "lat_pulldown"
    assert equipment.lookup("杠铃平板卧推架").id == "flat_bench_press_station"
    assert {"胸", "背", "肩"} <= {line.split("：")[0] for line in exercises.catalog_text().splitlines()}


def test_knowledge_is_cached_per_process():
    assert get_exercise_kb() is get_exercise_kb()
    assert get_equipment_kb() is get_equipment_kb()

    clear_knowledge_cache()

    assert get_exercise_kb() is not None
