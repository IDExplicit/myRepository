"""安全规则：用关键词在代码层面兜底，不依赖模型自觉。

三类判断：
- safety_flags：这次对话是否涉及疼痛/伤病、医疗话题（客户端据此展示免责声明）
- red_flag_advisories：用户消息里出现警示症状时，必须展示的就医提醒
- new_pain_areas：用户这次新提到的疼痛部位（档案里还没有的），用于提示用户更新档案
"""
from __future__ import annotations

import re

from app.context.schema import UserContextSnapshot

# “酸痛/酸胀”是训练后的正常反应，不算疼痛；用负向回顾把“酸痛”排除
PAIN_RE = re.compile(r"疼|(?<!酸)痛")
INJURY_RE = re.compile(r"拉伤|扭伤|受伤|伤到|骨折|脱位|错位|韧带|半月板|撕裂|肌腱炎|滑囊炎|肩袖|腰突|椎间盘")
MEDICAL_RE = re.compile(r"吃药|吃点药|吃些药|用药|药物|止痛药|消炎药|处方|医院|就医|医生|诊断|治疗|手术|病历|拍片|核磁|CT|B超|康复科")
RED_FLAG_RE = re.compile(
    r"胸痛|胸闷|呼吸困难|喘不上气|晕厥|晕倒|昏厥|眼前发黑|剧烈疼痛|剧痛|突然剧痛"
    r"|啪的一声|咔嚓一声|无法站立|无法负重|畸形|心跳异常|心悸"
)
# 长的放前面，匹配时优先取更具体的说法
AREA_WORDS = (
    "肩膀", "肩胛", "肩", "颈椎", "脖子", "颈部", "腰", "下背", "上背", "后背", "背",
    "膝盖", "膝", "肘", "手腕", "腕", "髋", "臀部", "臀", "脚踝", "踝", "小腿", "大腿",
    "胸", "肋", "脚底", "足底", "脚跟", "跟腱", "头",
)

RED_FLAG_ADVISORY = "你描述的情况可能需要及时就医评估：请先停止引起症状的运动，如症状持续或加重，请尽快就医。"
DISCLAIMER = "以上为一般性健身建议，不构成医疗诊断。如疼痛持续或加重，请及时就医。"


def safety_flags(*texts: str | None) -> list[str]:
    text = "\n".join(t for t in texts if t)
    flags = []
    if PAIN_RE.search(text) or INJURY_RE.search(text):
        flags.append("pain_or_injury_mentioned")
    if MEDICAL_RE.search(text):
        flags.append("medical_topic")
    return flags


def red_flag_advisories(text: str | None) -> list[str]:
    return [RED_FLAG_ADVISORY] if text and RED_FLAG_RE.search(text) else []


def disclaimer_for(flags: list[str]) -> str | None:
    return DISCLAIMER if "pain_or_injury_mentioned" in flags or "medical_topic" in flags else None


def mentioned_pain_areas(text: str | None) -> list[str]:
    """从提到疼痛/伤病的句子里找出部位词。"""
    areas: list[str] = []
    for clause in re.split(r"[，。！？；,.!?;\n]|但是|不过", text or ""):
        if not (PAIN_RE.search(clause) or INJURY_RE.search(clause)):
            continue
        for word in AREA_WORDS:
            # 已经记了更具体的说法（如“膝盖”）时，不再记它的一部分（如“膝”）
            is_covered = any(word in area and area != word for area in areas)
            if word in clause and word not in areas and not is_covered:
                areas.append(word)
    return areas


def new_pain_areas(text: str | None, snapshot: UserContextSnapshot | None) -> list[str]:
    """用户这次提到的疼痛部位里，档案中还没有记录的。"""
    known: list[str] = []
    for note in (snapshot.injuries if snapshot else []) + (snapshot.pain_notes if snapshot else []):
        known.append(note.area)
        known.extend(word for word in AREA_WORDS if word in note.area)
    return [
        area for area in mentioned_pain_areas(text)
        if not any(area in k or k in area for k in known)
    ]
