from app.context.render import NO_CONTEXT, render_context
from app.context.schema import UserContextSnapshot


def test_render_includes_injuries_goal_and_volume(sample_context):
    text = render_context(sample_context)

    assert "肩峰撞击综合征" in text
    assert "避免大重量过顶推举" in text
    assert "目标：增肌" in text
    assert "右肩前侧（卧推底部）" in text
    assert "胸 12 组" in text
    assert "上/下分化 第 3 周" in text


def test_render_none_gives_placeholder():
    assert render_context(None) == NO_CONTEXT


def test_render_empty_snapshot_has_only_title():
    assert render_context(UserContextSnapshot()) == "【用户档案】"


def test_render_sample_is_compact(sample_context):
    # 目标是 300–500 token，按中文 1.6 字一个 token 换算，字符数应远低于 1000
    assert len(render_context(sample_context)) < 900


def test_snapshot_ignores_unknown_fields():
    snapshot = UserContextSnapshot.model_validate({"nickname": "小明", "future_field": 123})
    assert snapshot.nickname == "小明"


def test_snapshot_rejects_invalid_values():
    import pytest

    with pytest.raises(ValueError):
        UserContextSnapshot.model_validate({"sex": "unknown"})
    with pytest.raises(ValueError):
        UserContextSnapshot.model_validate({"pain_notes": [{"area": "腰", "severity": 9}]})
