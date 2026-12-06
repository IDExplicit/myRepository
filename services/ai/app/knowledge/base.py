"""知识库：加载动作库 / 器械库（JSON 数据），并做名称归一化和伤病提醒。

事实和规则都放在 data/*.json 里，改效果改数据不改代码；这里只负责读写和匹配。
"""
from __future__ import annotations

import json
import re
import unicodedata
from collections.abc import Callable
from difflib import SequenceMatcher
from pathlib import Path
from typing import Any

from app.context.schema import UserContextSnapshot
from app.core.log import get_logger
from app.core.safety import PAIN_RE
from app.schemas.common import CandidateRef, MatchInfo, MatchStatus

log = get_logger(__name__)

DATA_DIR = Path(__file__).resolve().parent / "data"
EXERCISES_FILE = DATA_DIR / "exercises.json"
EQUIPMENT_FILE = DATA_DIR / "equipment.json"

# 主部位的展示顺序，与数据约束里的取值一致；不在其中的部位排在最后
MUSCLE_ORDER = (
    "胸", "背", "肩", "斜方肌", "肱二头肌", "肱三头肌", "前臂", "核心", "腹", "下背",
    "臀", "股四头肌", "腘绳肌", "内收肌", "小腿", "心肺", "全身",
)
JOINTS = ("肩", "肘", "腕", "腰", "膝", "踝", "髋", "颈")
STRESS_LEVELS = ("高", "中", "低")

SCORE_EXACT = 1.0
SCORE_ALIAS = 0.95
SCORE_CONTAINS = 0.85
# 原话里只是包含了某个别名，还带着动作库没见过的词（如“瑜伽球卷腹”）：仍然归到那个动作，但要让用户确认
SCORE_COMPOUND = 0.7
FUZZY_MIN = 0.66
FUZZY_SCALE = 0.8
FUZZY_GAP = 0.05
# 包含匹配和模糊匹配的最短长度：单个汉字太容易误匹配
MIN_TERM_LENGTH = 2

# 消歧用的器械词。数据里各动作的 equipment 字段也会并进来，这里只补充口语里常见的说法
BUILTIN_EQUIPMENT_WORDS = (
    "哑铃", "杠铃", "绳索", "固定器械", "器械", "自重", "徒手", "单杠", "双杠", "壶铃",
    "弹力带", "史密斯机",
)
# 消歧用的部位词：用户口语 → 动作库里 muscles 的规范写法（可以对应多个）
_BODY_WORDS: tuple[tuple[tuple[str, ...], frozenset[str]], ...] = (
    (("胸", "胸部", "胸肌"), frozenset({"胸"})),
    (("背", "背部", "背阔肌"), frozenset({"背"})),
    (("肩", "肩膀", "三角肌"), frozenset({"肩"})),
    (("二头", "肱二头肌"), frozenset({"肱二头肌"})),
    (("三头", "肱三头肌"), frozenset({"肱三头肌"})),
    (("小臂", "前臂"), frozenset({"前臂"})),
    (("腹", "腹肌", "核心"), frozenset({"腹", "核心"})),
    (("下背", "腰", "竖脊肌"), frozenset({"下背"})),
    (("臀", "屁股", "髋"), frozenset({"臀"})),
    (("小腿",), frozenset({"小腿"})),
    (("腘绳肌", "大腿后"), frozenset({"腘绳肌"})),
    (("股四头肌", "大腿前", "股四"), frozenset({"股四头肌"})),
    (("大腿", "腿", "下肢"), frozenset({"股四头肌", "腘绳肌", "臀", "内收肌", "小腿"})),
    (("手臂", "胳膊", "上肢"), frozenset({"肱二头肌", "肱三头肌", "前臂"})),
    (("有氧", "心肺"), frozenset({"心肺"})),
    (("全身",), frozenset({"全身"})),
)
# 不含规范部位名的肌肉写法 → 规范部位
_MUSCLE_SYNONYMS = {
    "三角肌": "肩", "三角肌前束": "肩", "三角肌中束": "肩", "三角肌后束": "肩",
    "上背": "背", "背阔肌": "背",
    "二头": "肱二头肌", "二头肌": "肱二头肌", "三头": "肱三头肌", "三头肌": "肱三头肌",
    "腹肌": "腹", "腹直肌": "腹", "腹斜肌": "腹",
    "竖脊肌": "下背", "下背部": "下背",
    "臀大肌": "臀", "臀中肌": "臀", "臀部": "臀",
    "大腿": "股四头肌", "大腿前侧": "股四头肌", "大腿后侧": "腘绳肌",
    "腓肠肌": "小腿", "比目鱼肌": "小腿",
    "有氧": "心肺",
}

_EDGE_PUNCT = " \t\r\n,.;:!?\"'()[]{}<>「」『』“”‘’、，。；：！？…·"
_PAIN_SUFFIX_RE = re.compile(r"(?:疼痛|痛|疼)$")
_WHITESPACE_RE = re.compile(r"\s+")
# 会改变动作性质的器械词。包含匹配时，原话里出现了该动作本身不用的器械（瑜伽球卷腹、弹力带面拉），
# 说明是动作库没收录的另一个变式：仍然归到那个动作，但降级为模糊匹配，让用户在确认卡片上核对。
# 纯描述性的前后缀（宽站距、带支架的）不在其中，不影响匹配等级
APPARATUS_WORDS = (
    *BUILTIN_EQUIPMENT_WORDS,
    "史密斯", "曲杆", "杠铃片", "配重片", "药球", "实心球", "瑜伽球", "瑞士球", "健身球", "波速球",
    "bosu", "trx", "悬吊", "吊环", "沙袋", "战绳", "跳绳", "轮胎", "铁链", "负重背心",
)


def clean_name(raw: str | None) -> str:
    """统一写法：全角转半角、去掉空白和大小写、去掉首尾标点，便于比较。"""
    text = unicodedata.normalize("NFKC", raw or "").lower()
    return _WHITESPACE_RE.sub("", text).strip(_EDGE_PUNCT)


def _muscle_groups(muscles: list[str] | None) -> set[str]:
    groups: set[str] = set()
    for muscle in muscles or []:
        mapped = _MUSCLE_SYNONYMS.get(muscle)
        if mapped:
            groups.add(mapped)
            continue
        canonical = next((m for m in MUSCLE_ORDER if m in muscle), None)
        groups.add(canonical or muscle)
    return groups


def _body_parts_in(text: str) -> set[str]:
    groups: set[str] = set()
    for words, targets in _BODY_WORDS:
        if any(word in text for word in words):
            groups |= targets
    return groups


def _profile_texts(snapshot: UserContextSnapshot) -> list[tuple[str, bool]]:
    """用户档案里可能与伤病相关的文本。第二项表示这条文本本身就是在描述疼痛。"""
    texts: list[tuple[str, bool]] = []
    for injury in snapshot.injuries:
        texts.append((f"{injury.area} {injury.description} {injury.medical_advice or ''}", False))
    for pain in snapshot.pain_notes:
        texts.append((f"{pain.area} {pain.when or ''}", True))
    if snapshot.notes:
        texts.append((snapshot.notes, False))
    return texts


def _keyword_hit(keyword: str, text: str, *, pain: bool) -> bool:
    if keyword in text:
        return True
    # “膝痛”“下背痛”这类“部位 + 痛”的写法：档案里部位和疼痛经常分开写，按部位 + 疼痛字样再匹配一次
    stem = _PAIN_SUFFIX_RE.sub("", keyword)
    return stem != keyword and stem in text and (pain or bool(PAIN_RE.search(text)))


def _stress_joints(stress: dict[str, str] | None) -> tuple[list[str], list[str]]:
    """(高负荷关节, 中负荷关节)，按 JOINTS 的顺序。"""
    high = [j for j in JOINTS if (stress or {}).get(j) == "高"]
    medium = [j for j in JOINTS if (stress or {}).get(j) == "中"]
    return high, medium


class _NameMatcher:
    """标准名 + 别名的倒排索引，按 exact → alias → 包含 → 模糊 的顺序匹配。

    entries 里的条目按对象身份区分，所以要求数据里 id、标准名都不重复（由 load 校验）。
    """

    def __init__(
        self,
        entries: list[dict[str, Any]],
        disambiguate: Callable[[str, list[dict[str, Any]]], dict[str, Any] | None] | None = None,
        is_compound: Callable[[str, dict[str, Any]], bool] | None = None,
    ) -> None:
        self.entries = entries
        self._disambiguate = disambiguate
        # 包含匹配的额外判断：原话是不是另一个没收录的变式（只有动作库需要）
        self._is_compound = is_compound
        self.by_name: dict[str, dict[str, Any]] = {}
        self.by_term: dict[str, list[dict[str, Any]]] = {}
        self._terms_of: dict[int, list[str]] = {}
        for entry in entries:
            self.by_name[clean_name(entry["name"])] = entry
            own: list[str] = []
            for raw in (entry["name"], *entry.get("aliases", [])):
                term = clean_name(raw)
                if not term:
                    continue
                if term not in own:
                    own.append(term)
                    self.by_term.setdefault(term, []).append(entry)
            self._terms_of[id(entry)] = own

    @staticmethod
    def _info(entry: dict[str, Any], status: MatchStatus, score: float) -> MatchInfo:
        return MatchInfo(id=entry["id"], name=entry["name"], status=status, score=score)

    @staticmethod
    def _ambiguous(shown: str, score: float, entries: list[dict[str, Any]]) -> MatchInfo:
        seen: set[str] = set()
        candidates = []
        for entry in entries:
            if entry["id"] not in seen:
                seen.add(entry["id"])
                candidates.append(CandidateRef(id=entry["id"], name=entry["name"]))
        return MatchInfo(id=None, name=shown, status="ambiguous", score=score, candidates=candidates)

    def _pick(self, raw: str, entries: list[dict[str, Any]]) -> dict[str, Any] | None:
        if len(entries) == 1:
            return entries[0]
        return self._disambiguate(raw, entries) if self._disambiguate else None

    def _contained(self, raw: str) -> list[dict[str, Any]]:
        """原文包含的标准名 / 别名里最长的那些，对应的所有条目。"""
        longest, hits = 0, []
        for term, entries in self.by_term.items():
            if len(term) < MIN_TERM_LENGTH or term not in raw:
                continue
            if len(term) > longest:
                longest, hits = len(term), list(entries)
            elif len(term) == longest:
                hits.extend(e for e in entries if not any(e is h for h in hits))
        return hits

    def _fuzzy(self, raw: str) -> tuple[float, list[dict[str, Any]]]:
        """(最高相似度, 与最高分相差不到 FUZZY_GAP 的条目)。"""
        if len(raw) < MIN_TERM_LENGTH:
            return 0.0, []
        scored: list[tuple[float, dict[str, Any]]] = []
        for entry in self.entries:
            similarity = max(
                SequenceMatcher(None, raw, term).ratio() for term in self._terms_of[id(entry)]
            )
            if similarity >= FUZZY_MIN:
                scored.append((similarity, entry))
        if not scored:
            return 0.0, []
        scored.sort(key=lambda item: -item[0])
        best = scored[0][0]
        return best, [entry for similarity, entry in scored if best - similarity < FUZZY_GAP]

    def match(self, raw_name: str) -> tuple[dict[str, Any] | None, MatchInfo]:
        """返回 (命中的条目, 匹配信息)。ambiguous / unknown 时条目为 None。"""
        raw = clean_name(raw_name)
        shown = (raw_name or "").strip()
        if not raw:
            return None, MatchInfo(id=None, name=shown, status="unknown", score=0.0)

        entry = self.by_name.get(raw)
        if entry is not None:
            return entry, self._info(entry, "exact", SCORE_EXACT)

        hits = self.by_term.get(raw)
        if hits:
            picked = self._pick(raw, hits)
            if picked is not None:
                return picked, self._info(picked, "alias", SCORE_ALIAS)
            return None, self._ambiguous(shown, SCORE_ALIAS, hits)

        hits = self._contained(raw)
        if hits:
            picked = self._pick(raw, hits)
            if picked is not None:
                if self._is_compound and self._is_compound(raw, picked):
                    return picked, self._info(picked, "fuzzy", SCORE_COMPOUND)
                return picked, self._info(picked, "alias", SCORE_CONTAINS)
            return None, self._ambiguous(shown, SCORE_CONTAINS, hits)

        best, near = self._fuzzy(raw)
        if not near:
            return None, MatchInfo(id=None, name=shown, status="unknown", score=0.0)
        score = round(best * FUZZY_SCALE, 4)
        if len(near) > 1:
            return None, self._ambiguous(shown, score, near)
        return near[0], self._info(near[0], "fuzzy", score)


class KnowledgeDataError(Exception):
    """知识库数据本身有问题（结构不对、ID 重复）。

    刻意不继承 ValueError：HTTP 层把 ValueError 当成“调用方的输入不合法”返回 422，而数据错误是服务端的问题。
    """


def _load_json(path: Path) -> Any:
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        raise FileNotFoundError(f"知识库文件不存在：{path}") from None
    except json.JSONDecodeError as exc:
        raise KnowledgeDataError(f"知识库文件不是合法的 JSON：{path}（第 {exc.lineno} 行）") from exc


def _check_entries(entries: list[Any], path: Path, label: str) -> None:
    """结构问题直接抛错：这些问题会让查找结果悄悄出错，必须在加载数据时就暴露。"""
    for index, entry in enumerate(entries):
        if not isinstance(entry, dict):
            raise KnowledgeDataError(f"{label}第 {index + 1} 项不是对象：{entry!r}（{path}）")
    missing = [
        entry.get("name", "?") for entry in entries if not entry.get("id") or not entry.get("name")
    ]
    if missing:
        raise KnowledgeDataError(f"{label}存在缺少 id 或 name 的条目：{_join(map(str, missing))}")
    for field, field_label in (("id", "ID"), ("name", "标准名")):
        duplicates = _unique([entry[field] for entry in entries])
        if duplicates:
            raise KnowledgeDataError(f"{label}存在重复{field_label}：{_join(duplicates)}")


def _unique(values: list[str]) -> list[str]:
    seen: set[str] = set()
    duplicates: list[str] = []
    for value in values:
        if value in seen and value not in duplicates:
            duplicates.append(value)
        seen.add(value)
    return duplicates


def _string_list(value: Any) -> list[str]:
    return [item for item in (value or []) if isinstance(item, str) and item]


def _easier_ids(exercises: list[dict[str, Any]]) -> set[str]:
    return {easier for entry in exercises for easier in _string_list(entry.get("easier"))}


def _join(names: list[str]) -> str:
    return "、".join(names)


class ExerciseKB:
    """动作库。进程内共享一个实例（见 get_exercise_kb），条目是原始 dict。"""

    def __init__(self, exercises: list[dict[str, Any]]) -> None:
        self.exercises = exercises
        self._by_id: dict[str, dict[str, Any]] = {entry["id"]: entry for entry in exercises}
        self._matcher = _NameMatcher(
            exercises, disambiguate=self._disambiguate, is_compound=self._uses_other_apparatus
        )
        vocabulary = {clean_name(word) for word in BUILTIN_EQUIPMENT_WORDS}
        for entry in exercises:
            vocabulary.update(clean_name(word) for word in _string_list(entry.get("equipment")))
        self._equipment_vocab = tuple(sorted(vocabulary))
        self._equipment_of = {
            id(entry): self._equipment_mentions(entry["name"])
            | {clean_name(word) for word in _string_list(entry.get("equipment"))}
            for entry in exercises
        }

    @classmethod
    def load(cls, path: Path | None = None) -> ExerciseKB:
        path = Path(path) if path is not None else EXERCISES_FILE
        data = _load_json(path)
        exercises = data.get("exercises") if isinstance(data, dict) else data
        if not isinstance(exercises, list):
            raise KnowledgeDataError(f"动作库格式不正确：{path}")
        _check_entries(exercises, path, "动作库")

        # 下面这些只提示数据维护者，不阻止加载：它们不会让查找悄悄出错
        ids = {entry["id"] for entry in exercises}
        stresses = [entry.get("stress") or {} for entry in exercises]
        cls._warn("动作 easier 指向不存在的动作", _easier_ids(exercises) - ids)
        cls._warn("动作 stress 用了约定之外的关节名", set().union(*stresses) - set(JOINTS))
        levels = {level for stress in stresses for level in stress.values()}
        cls._warn("动作 stress 的负荷不是 高/中/低", levels - set(STRESS_LEVELS))
        primaries = {entry["muscles"][0] for entry in exercises if entry.get("muscles")}
        cls._warn("动作主部位不在约定取值内", primaries - set(MUSCLE_ORDER))
        return cls(exercises)

    @staticmethod
    def _warn(problem: str, values: set[Any]) -> None:
        # 这些问题不会让匹配出错，只提示数据维护者；id / 标准名重复才会破坏查找，那种直接抛错
        if values:
            log.warning("%s：%s", problem, _join(sorted(map(str, values))))

    def get(self, exercise_id: str) -> dict[str, Any] | None:
        return self._by_id.get(exercise_id)

    def normalize(self, raw_name: str) -> MatchInfo:
        return self._matcher.match(raw_name)[1]

    def _uses_other_apparatus(self, raw: str, entry: dict[str, Any]) -> bool:
        """原话里是否出现了该动作本身不用的器械。"""
        own = self._equipment_of[id(entry)]
        return any(
            word in raw and not any(word in item or item in word for item in own)
            for word in APPARATUS_WORDS
        )

    def catalog_text(self) -> str:
        groups: dict[str, list[str]] = {}
        for entry in self.exercises:
            muscles = entry.get("muscles") or []
            groups.setdefault(muscles[0] if muscles else "其他", []).append(entry["name"])
        ordered = [muscle for muscle in MUSCLE_ORDER if muscle in groups]
        ordered += [muscle for muscle in groups if muscle not in MUSCLE_ORDER]
        return "\n".join(f"{muscle}：{_join(groups[muscle])}" for muscle in ordered)

    def caution_keyword(
        self, exercise: dict[str, Any] | None, snapshot: UserContextSnapshot | None
    ) -> str | None:
        """avoid_if 里第一个命中用户档案的关键词；没有命中返回 None。"""
        if not exercise or snapshot is None:
            return None
        texts = _profile_texts(snapshot)
        for keyword in _string_list(exercise.get("avoid_if")):
            if any(_keyword_hit(keyword, text, pain=pain) for text, pain in texts):
                return keyword
        return None

    def caution_for(
        self, exercise: dict[str, Any] | None, snapshot: UserContextSnapshot | None
    ) -> str | None:
        """结合用户档案给出一句伤病提醒。器械条目也可以传进来（没有 stress 时取其关联动作的关节负荷）。"""
        hit = self.caution_keyword(exercise, snapshot)
        if hit is None or exercise is None:
            return None
        name = exercise.get("name") or "这个动作"
        high, medium = self._load_joints(exercise)
        alternatives = self._alternative_names(exercise)

        if high:
            load = f"{name}对{_join(high)}负荷较高，建议减轻重量、注意动作幅度"
        elif medium:
            load = f"{name}对{_join(medium)}有一定负荷，注意动作幅度"
        else:
            load = ""
        switch = f"如有不适可换成{_join(alternatives)}。"
        if alternatives and load:
            advice = switch
        elif alternatives:
            advice = f"做{name}时{switch}"
        elif load:
            advice = "出现不适立即停止。"
        else:
            advice = f"做{name}时请留意身体反应，出现不适立即停止。"
        return f"你的档案提到「{hit}」，{load}；{advice}" if load else f"你的档案提到「{hit}」，{advice}"

    def _load_joints(self, exercise: dict[str, Any]) -> tuple[list[str], list[str]]:
        stress = exercise.get("stress")
        if stress:
            return _stress_joints(stress)
        # 器械条目没有 stress：用它的关联动作里最高的关节负荷
        merged: dict[str, str] = {}
        for exercise_id in _string_list(exercise.get("exercise_ids")):
            linked = self._by_id.get(exercise_id)
            for joint, level in (linked or {}).get("stress", {}).items():
                if level not in STRESS_LEVELS:
                    continue
                current = merged.get(joint)
                if current is None or STRESS_LEVELS.index(level) < STRESS_LEVELS.index(current):
                    merged[joint] = level
        return _stress_joints(merged)

    def _alternative_names(self, exercise: dict[str, Any]) -> list[str]:
        names = [
            self._by_id[easier]["name"]
            for easier in _string_list(exercise.get("easier"))
            if easier in self._by_id
        ]
        for item in exercise.get("alternatives") or []:
            # 动作库的 easier 是 ID，器械库的 alternatives 是 {name, reason}
            name = item.get("name") if isinstance(item, dict) else item
            if isinstance(name, str) and name and name not in names:
                names.append(name)
        return names

    def _equipment_mentions(self, text: str) -> set[str]:
        return {word for word in self._equipment_vocab if word in text}

    def _disambiguate(self, raw: str, entries: list[dict[str, Any]]) -> dict[str, Any] | None:
        """多个动作共用同一个别名时，先用原文里的器械词、再用部位词筛选；筛不出唯一结果就返回 None。"""
        mentioned = self._equipment_mentions(raw)
        if mentioned:
            hits = [entry for entry in entries if mentioned & self._equipment_of[id(entry)]]
            if len(hits) == 1:
                return hits[0]
            if hits:
                entries = hits
        parts = _body_parts_in(raw)
        if parts:
            hits = [entry for entry in entries if parts & _muscle_groups(entry.get("muscles"))]
            if len(hits) == 1:
                return hits[0]
        return None


class EquipmentKB:
    """器械库。"""

    def __init__(self, equipment: list[dict[str, Any]]) -> None:
        self.equipment = equipment
        self._by_id: dict[str, dict[str, Any]] = {entry["id"]: entry for entry in equipment}
        self._matcher = _NameMatcher(equipment)

    @classmethod
    def load(cls, path: Path | None = None) -> EquipmentKB:
        path = Path(path) if path is not None else EQUIPMENT_FILE
        data = _load_json(path)
        equipment = data.get("equipment") if isinstance(data, dict) else data
        if not isinstance(equipment, list):
            raise KnowledgeDataError(f"器械库格式不正确：{path}")
        _check_entries(equipment, path, "器械库")
        return cls(equipment)

    def get(self, equipment_id: str) -> dict[str, Any] | None:
        return self._by_id.get(equipment_id)

    def lookup(self, name: str) -> MatchInfo:
        return self._matcher.match(name)[1]

    def catalog_text(self) -> str:
        lines = []
        for entry in self.equipment:
            aliases = _string_list(entry.get("aliases"))
            lines.append(f"{entry['name']}（{_join(aliases)}）" if aliases else entry["name"])
        return "\n".join(lines)


_exercise_kb: ExerciseKB | None = None
_equipment_kb: EquipmentKB | None = None


def get_exercise_kb() -> ExerciseKB:
    global _exercise_kb
    if _exercise_kb is None:
        _exercise_kb = ExerciseKB.load()
    return _exercise_kb


def get_equipment_kb() -> EquipmentKB:
    global _equipment_kb
    if _equipment_kb is None:
        _equipment_kb = EquipmentKB.load()
    return _equipment_kb


def clear_knowledge_cache() -> None:
    """清掉进程内缓存，下次取用时重新读文件（改了数据或测试时用）。"""
    global _exercise_kb, _equipment_kb
    _exercise_kb = None
    _equipment_kb = None
