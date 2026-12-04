"""Prompt 版本登记：改 Prompt 时新增版本文件并在这里切换，旧版本保留以便用评测对比。"""

CURRENT: dict[str, str] = {
    "training_extraction": "v3",
    "equipment_identify": "v2",
    "equipment_personalize": "v1",
    "coach_chat": "v1",
    "conversation_summary": "v1",
}
