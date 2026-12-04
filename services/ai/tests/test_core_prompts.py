import pytest

from app.context.render import render_context
from app.core.structured import schema_hint
from app.prompts import prompt_sha, prompt_version, render_prompt
from app.prompts.manager import TEMPLATES_DIR
from app.prompts.registry import CURRENT
from app.schemas.equipment import EquipmentIdentification
from app.schemas.extraction import EXAMPLE_OUTPUT, ExtractedLog


def test_extraction_system_prompt_has_catalog_schema_and_example():
    system = render_prompt(
        "training_extraction",
        exercise_catalog="胸：杠铃卧推、哑铃卧推\n背：高位下拉",
        schema_text=schema_hint(ExtractedLog),
        example_output=EXAMPLE_OUTPUT,
    )

    assert "胸：杠铃卧推、哑铃卧推" in system
    assert '"raw_name": string' in system
    assert "高位下拉" in system  # 示例被完整带入


def test_extraction_user_prompt_has_today_and_text():
    user = render_prompt("training_extraction", "user", today="2026-12-03", text="卧推 60kg 5x5")

    assert "今天是 2026-12-03" in user
    assert user.endswith("卧推 60kg 5x5")


def test_extraction_date_rule_points_at_the_workout_time():
    # v2：实测模型把“昨晚睡得不错”里说睡眠的“昨晚”抄成了训练时间；时段说法（早上、晚上）代码已经能解析
    system = render_prompt(
        "training_extraction",
        exercise_catalog="胸：杠铃卧推",
        schema_text=schema_hint(ExtractedLog),
        example_output=EXAMPLE_OUTPUT,
    )

    assert "抄录这次训练的日期或时间" in system
    assert "“早上”“晚上”" in system
    assert "不要自己换算成具体日期" in system
    assert "没提到训练的日期或时间就填 null" in system


def test_extraction_duration_rule_only_copies_a_stated_total():
    # v3：实测模型对“椭圆机 40 分钟、动感单车 20 分钟”有时填 60、有时填 null；相加应该由应用层做
    system = render_prompt(
        "training_extraction",
        exercise_catalog="胸：杠铃卧推",
        schema_text=schema_hint(ExtractedLog),
        example_output=EXAMPLE_OUTPUT,
    )

    assert "duration_min 只抄原话里明说的整次训练时长" in system
    assert "不要把它们相加当成整次时长" in system


def test_equipment_identify_prompt_omits_hint_when_absent():
    text = render_prompt(
        "equipment_identify",
        "user",
        schema_text=schema_hint(EquipmentIdentification),
        equipment_catalog="杠铃平板卧推架、高位下拉机",
        user_hint=None,
    )

    assert "用户提示" not in text
    assert "杠铃平板卧推架、高位下拉机" in text
    assert '"confidence": number' in text


def test_equipment_identify_prompt_includes_hint_when_given():
    text = render_prompt(
        "equipment_identify", "user", schema_text="结构", equipment_catalog="无", user_hint="这是练背的"
    )

    assert "用户提示：这是练背的" in text


def test_equipment_personalize_prompts_render():
    render_prompt("equipment_personalize", "system")
    user = render_prompt(
        "equipment_personalize",
        "user",
        equipment_json='{"name": "杠铃平板卧推架"}',
        context_block=render_context(None),
        schema_text="结构",
    )

    assert "杠铃平板卧推架" in user
    assert "（暂无用户档案）" in user


def test_coach_chat_system_prompt_contains_context_and_safety_rules():
    system = render_prompt("coach_chat", "system", context_block=render_context(None))

    assert "（暂无用户档案）" in system
    assert "不做医疗诊断" in system


def test_summary_prompts_render_with_and_without_previous_summary():
    render_prompt("conversation_summary", "system")
    first = render_prompt("conversation_summary", "user", previous_summary=None, transcript="用户：你好")
    second = render_prompt(
        "conversation_summary", "user", previous_summary="目标增肌", transcript="用户：你好"
    )

    assert "之前的摘要" not in first
    assert "之前的摘要" in second


def test_every_registered_scenario_has_templates():
    for scenario, version in CURRENT.items():
        folder = TEMPLATES_DIR / scenario
        assert folder.is_dir(), scenario
        has_system = (folder / f"{version}.system.j2").exists()
        has_user = (folder / f"{version}.user.j2").exists()
        assert has_system or has_user, scenario


def test_missing_variable_fails_loudly():
    from jinja2 import UndefinedError

    with pytest.raises(UndefinedError):
        render_prompt("training_extraction", "user", today="2026-12-03")  # 缺少 text


def test_prompt_version_and_hash():
    assert prompt_version("coach_chat") == "coach_chat@v1"
    assert len(prompt_sha("任意文本")) == 10
