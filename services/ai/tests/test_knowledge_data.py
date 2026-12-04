"""知识库数据的约束校验（接口约定第 7 节 + 数据扩写约定）。

只读 JSON，不依赖 app.knowledge.base：数据是各模块共同的契约，加载代码改动时这里也要能独立跑。
"""
from __future__ import annotations

import json
import re
import unicodedata
from collections import defaultdict
from pathlib import Path

import pytest

DATA_DIR = Path(__file__).parents[1] / "app" / "knowledge" / "data"

# muscles[0]（主部位）只能取这些词
PRIMARY_MUSCLES = {
    "胸", "背", "肩", "斜方肌", "肱二头肌", "肱三头肌", "前臂", "核心", "腹", "下背",
    "臀", "股四头肌", "腘绳肌", "内收肌", "小腿", "心肺", "全身",
}
JOINTS = {"肩", "肘", "腕", "腰", "膝", "踝", "髋", "颈"}
STRESS_LEVELS = {"高", "中", "低"}
KINDS = {"力量", "核心稳定", "有氧", "全身", "拉伸放松"}

# 一个别名被多个动作共用时，运行时要么按器械词消歧、要么标成 ambiguous；数量多了说明别名起得太泛
MAX_SHARED_ALIASES = 15
MIN_EXERCISES = 60
MIN_EQUIPMENT = 20
MIN_COMMON_ERRORS = 3
ID_RE = re.compile(r"^[a-z][a-z0-9_]*$")
# 风险描述用“可能 / 易”这类措辞，不做医疗断言
ABSOLUTE_WORDS = ("一定", "必然", "肯定", "必定", "导致损伤")

# 种子数据（v0）的 id、标准名、别名：只允许增加，不允许删除或改名
SEED_EXERCISES = {
    "barbell_bench_press": ("杠铃卧推", ["卧推", "平板卧推", "平卧推", "杠铃平板卧推", "杠铃胸推"]),
    "incline_barbell_press": ("上斜杠铃卧推", ["上斜卧推", "上斜杠铃卧推", "上斜杠铃推胸"]),
    "dumbbell_bench_press": ("哑铃卧推", ["哑铃卧推", "哑铃平板卧推", "哑铃推胸"]),
    "incline_dumbbell_press": ("上斜哑铃卧推", ["上斜哑铃卧推", "上斜哑铃推", "上斜哑铃推胸"]),
    "machine_chest_press": ("坐姿推胸器", ["器械推胸", "坐姿推胸", "推胸机", "器械卧推", "坐姿胸推"]),
    "lat_pulldown": ("高位下拉", ["高位下拉", "坐姿下拉", "高位滑轮下拉", "背阔肌下拉"]),
    "seated_cable_row": ("坐姿绳索划船", ["坐姿划船", "绳索划船", "坐姿划船器"]),
    "pull_up": ("引体向上", ["引体", "单杠引体", "正手引体", "拉引体"]),
    "overhead_press": ("杠铃肩推", ["肩推", "推肩", "杠铃推举", "军推", "军事实力推", "站姿推举", "坐姿杠铃推举"]),
    "dumbbell_shoulder_press": ("哑铃肩推", ["哑铃肩推", "哑铃推肩", "坐姿哑铃推举", "哑铃推举"]),
    "lateral_raise": ("侧平举", ["侧平举", "哑铃侧平举", "侧飞鸟"]),
    "face_pull": ("面拉", ["面拉", "绳索面拉"]),
    "barbell_curl": ("杠铃弯举", ["杠铃弯举", "站姿杠铃弯举"]),
    "dumbbell_curl": ("哑铃弯举", ["哑铃弯举", "二头弯举", "弯举"]),
    "triceps_pushdown": ("三头下压", ["三头下压", "绳索下压", "直杆下压", "三头肌下压"]),
    "barbell_back_squat": ("杠铃深蹲", ["深蹲", "杠铃深蹲", "后蹲", "蹲腿", "颈后深蹲"]),
    "leg_press": ("腿举", ["腿举", "倒蹬", "腿举机", "倒蹬机"]),
    "romanian_deadlift": ("罗马尼亚硬拉", ["罗马尼亚硬拉", "罗马硬拉", "RDL"]),
    "hip_thrust": ("杠铃臀推", ["臀推", "杠铃臀桥", "臀冲"]),
    "plank": ("平板支撑", ["平板支撑", "平板", "肘撑"]),
    "treadmill_run": ("跑步机跑步", ["跑步", "跑步机", "慢跑", "跑步机快走"]),
}
SEED_EQUIPMENT = {
    "flat_bench_press_station": ("杠铃平板卧推架", ["卧推架", "平板卧推架", "杠铃卧推架", "卧推凳", "卧推台"]),
    "lat_pulldown_machine": ("高位下拉机", ["高位下拉", "高位下拉器", "坐姿下拉机", "下拉机"]),
    "smith_machine": ("史密斯机", ["史密斯", "史密斯架", "史密斯机"]),
}


def _load(name: str) -> dict:
    # 本机默认编码是 GBK，必须显式指定 utf-8
    return json.loads((DATA_DIR / name).read_text(encoding="utf-8"))


def _norm(text: str) -> str:
    """与加载器一致：忽略大小写和空白后再比较，避免“pull up / PULL UP”这种写法绕过唯一性检查。"""
    return "".join(unicodedata.normalize("NFKC", text).casefold().split())


def _filled(value: object) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _shared_aliases(entries: list[dict]) -> dict[str, list[str]]:
    """别名 → 拥有它的动作标准名（只保留被两个及以上不同动作共用的）。与自己的标准名相同的别名不算共用。"""
    owners: dict[str, set[str]] = defaultdict(set)
    for entry in entries:
        own = _norm(entry["name"])
        for alias in entry["aliases"]:
            if _norm(alias) != own:
                owners[_norm(alias)].add(entry["name"])
    return {alias: sorted(names) for alias, names in owners.items() if len(names) > 1}


@pytest.fixture(scope="module")
def exercises() -> list[dict]:
    return _load("exercises.json")["exercises"]


@pytest.fixture(scope="module")
def equipment() -> list[dict]:
    return _load("equipment.json")["equipment"]


def test_library_meets_minimum_size(exercises, equipment):
    assert len(exercises) >= MIN_EXERCISES, f"动作只有 {len(exercises)} 个"
    assert len(equipment) >= MIN_EQUIPMENT, f"器械只有 {len(equipment)} 个"


def test_every_primary_muscle_group_and_kind_is_covered(exercises):
    # 约定里列了 17 个主部位，每个都应该有动作，否则 catalog_text 的分组是空的
    assert {e["muscles"][0] for e in exercises} == PRIMARY_MUSCLES
    assert {e["kind"] for e in exercises} == KINDS


def test_ids_are_unique_and_well_formed(exercises, equipment):
    for entries, label in ((exercises, "动作"), (equipment, "器械")):
        ids = [entry["id"] for entry in entries]
        assert len(ids) == len(set(ids)), f"{label} id 重复"
        malformed = [i for i in ids if not ID_RE.match(i)]
        assert not malformed, f"{label} id 应为小写蛇形：{malformed}"


def test_exercise_required_fields_are_filled(exercises):
    for entry in exercises:
        eid = entry["id"]
        for field in ("name", "pattern", "kind"):
            assert _filled(entry.get(field)), f"{eid}: {field} 为空"
        for field in ("aliases", "muscles", "equipment"):
            values = entry.get(field)
            assert isinstance(values, list) and values, f"{eid}: {field} 为空"
            assert all(_filled(v) for v in values), f"{eid}: {field} 含空值"
        assert isinstance(entry.get("avoid_if"), list), f"{eid}: avoid_if 应为列表"
        assert isinstance(entry.get("easier"), list), f"{eid}: easier 应为列表"
        assert isinstance(entry.get("stress"), dict) and entry["stress"], f"{eid}: stress 为空"
        assert entry["kind"] in KINDS, f"{eid}: kind={entry['kind']!r} 不在约定取值内"
        aliases = entry["aliases"]
        assert len(aliases) == len(set(aliases)), f"{eid}: 别名重复 {aliases}"
        # 加载器比较别名前会忽略大小写和空白，所以归一化后也不能重复（标准名重复列为别名是允许的）
        normalized = [_norm(alias) for alias in aliases]
        assert len(normalized) == len(set(normalized)), f"{eid}: 别名在忽略大小写、空白后重复 {aliases}"


def test_primary_muscle_is_from_agreed_vocabulary(exercises):
    bad = {e["id"]: e["muscles"][0] for e in exercises if e["muscles"][0] not in PRIMARY_MUSCLES}
    assert not bad, f"muscles[0] 不在约定部位词表内：{bad}"


def test_stress_uses_agreed_joints_and_levels(exercises):
    bad = {}
    for entry in exercises:
        for joint, level in entry["stress"].items():
            if joint not in JOINTS or level not in STRESS_LEVELS:
                bad[f"{entry['id']}.{joint}"] = level
    assert not bad, f"stress 的关节名或负荷值不合法：{bad}"


def test_references_point_to_existing_exercises(exercises, equipment):
    known = {e["id"] for e in exercises}
    dangling = {}
    for entry in exercises:
        for ref in entry["easier"]:
            if ref not in known or ref == entry["id"]:
                dangling[f"{entry['id']}.easier"] = ref
    for item in equipment:
        for ref in item["exercise_ids"]:
            if ref not in known:
                dangling[f"{item['id']}.exercise_ids"] = ref
    assert not dangling, f"引用了不存在（或自己）的动作 id：{dangling}"


def test_standard_names_are_unique(exercises, equipment):
    for entries, label in ((exercises, "动作"), (equipment, "器械")):
        names = [_norm(e["name"]) for e in entries]
        assert len(names) == len(set(names)), f"{label}标准名（忽略大小写和空白后）重复"


def test_alias_never_equals_another_exercise_name(exercises):
    names = {_norm(e["name"]) for e in exercises}
    bad = []
    for entry in exercises:
        own = _norm(entry["name"])
        for alias in entry["aliases"]:
            if _norm(alias) != own and _norm(alias) in names:
                bad.append(f"{entry['id']} 的别名“{alias}”是别的动作的标准名")
    assert not bad, "\n".join(bad)


def test_shared_aliases_are_few_and_listed(exercises):
    shared = _shared_aliases(exercises)
    detail = "；".join(f"{alias} → {'、'.join(names)}" for alias, names in sorted(shared.items())) or "无"
    print(f"\n共用别名（{len(shared)} 个）：{detail}")
    assert len(shared) <= MAX_SHARED_ALIASES, (
        f"共用别名过多（{len(shared)} 个，上限 {MAX_SHARED_ALIASES}）：{detail}"
    )


def test_seed_entries_are_preserved(exercises, equipment):
    exercise_by_id = {e["id"]: e for e in exercises}
    for eid, (name, aliases) in SEED_EXERCISES.items():
        assert eid in exercise_by_id, f"种子动作 {eid} 被删除或改了 id"
        entry = exercise_by_id[eid]
        assert entry["name"] == name, f"{eid} 的标准名被改：{entry['name']!r} != {name!r}"
        missing = set(aliases) - set(entry["aliases"])
        assert not missing, f"{eid} 的别名被删除：{missing}"

    equipment_by_id = {item["id"]: item for item in equipment}
    for eid, (name, aliases) in SEED_EQUIPMENT.items():
        assert eid in equipment_by_id, f"种子器械 {eid} 被删除或改了 id"
        item = equipment_by_id[eid]
        assert item["name"] == name, f"{eid} 的标准名被改：{item['name']!r} != {name!r}"
        missing = set(aliases) - set(item["aliases"])
        assert not missing, f"{eid} 的别名被删除：{missing}"


def test_equipment_required_fields_are_filled(equipment):
    for item in equipment:
        eid = item["id"]
        for field in ("name", "category", "breathing"):
            assert _filled(item.get(field)), f"{eid}: {field} 为空"
        # alternatives 是 {name, reason} 对象列表，在专门的用例里检查
        for field in ("aliases", "target_muscles", "setup", "steps"):
            values = item.get(field)
            assert isinstance(values, list) and values, f"{eid}: {field} 为空"
            assert all(_filled(v) for v in values), f"{eid}: {field} 含空值"
        assert isinstance(item.get("alternatives"), list) and item["alternatives"], (
            f"{eid}: alternatives 为空"
        )
        assert isinstance(item.get("avoid_if"), list), f"{eid}: avoid_if 应为列表"
        assert isinstance(item.get("exercise_ids"), list), f"{eid}: exercise_ids 应为列表"
        assert isinstance(item.get("notes"), str), f"{eid}: notes 应为字符串（可以为空）"
        assert len(item["aliases"]) == len(set(item["aliases"])), f"{eid}: 别名重复"
        normalized = [_norm(alias) for alias in item["aliases"]]
        assert len(normalized) == len(set(normalized)), (
            f"{eid}: 别名在忽略大小写、空白后重复 {item['aliases']}"
        )


def test_equipment_has_enough_common_errors_with_fix_and_risks(equipment):
    thin = []
    for item in equipment:
        errors = item["common_errors"]
        if len(errors) < MIN_COMMON_ERRORS:
            thin.append(f"{item['id']} 只有 {len(errors)} 条")
        for index, error in enumerate(errors, 1):
            for field in ("error", "fix", "short_term_risk", "long_term_risk"):
                if not _filled(error.get(field)):
                    thin.append(f"{item['id']} 第 {index} 条缺 {field}")
    assert not thin, "common_errors 不完整：" + "；".join(thin)


def test_equipment_alternatives_and_variations_are_usable(equipment):
    # alternatives 的 name 会被直接拼进提醒句（“如有不适可换成 X”），必须有名字和理由
    bad = []
    for item in equipment:
        for alt in item["alternatives"]:
            if not (_filled(alt.get("name")) and _filled(alt.get("reason"))):
                bad.append(f"{item['id']} 的替代方案缺 name 或 reason")
        variations = item.get("variations")
        if not isinstance(variations, dict):
            bad.append(f"{item['id']} 缺 variations")
            continue
        for key in ("easier", "harder"):
            if not _filled(variations.get(key)):
                bad.append(f"{item['id']} 缺 variations.{key}")
    assert not bad, "\n".join(bad)


def test_equipment_aliases_are_unambiguous(equipment):
    # 器械 lookup 没有消歧逻辑：别名一旦共用，识别结果就无法落到唯一条目
    names = {_norm(item["name"]) for item in equipment}
    owners: dict[str, set[str]] = defaultdict(set)
    clashes = []
    for item in equipment:
        own = _norm(item["name"])
        for alias in item["aliases"]:
            owners[_norm(alias)].add(item["name"])
            if _norm(alias) != own and _norm(alias) in names:
                clashes.append(f"{item['id']} 的别名“{alias}”是别的器械的标准名")
    shared = {alias: sorted(items) for alias, items in owners.items() if len(items) > 1}
    assert not shared, f"器械别名被多个条目共用：{shared}"
    assert not clashes, "\n".join(clashes)


def test_risk_wording_stays_cautious(equipment):
    bad = []
    for item in equipment:
        for error in item["common_errors"]:
            for field in ("short_term_risk", "long_term_risk"):
                for word in ABSOLUTE_WORDS:
                    if word in error[field]:
                        bad.append(f"{item['id']}: “{error[field]}”含绝对化措辞“{word}”")
    assert not bad, "\n".join(bad)
