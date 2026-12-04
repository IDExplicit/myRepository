import json

import pytest

from app.core.structured import extract_json, schema_hint
from app.schemas.extraction import EXAMPLE_OUTPUT, ExtractedLog


def test_extract_json_plain():
    assert extract_json('{"a": 1}') == {"a": 1}


def test_extract_json_in_code_fence():
    assert extract_json('```json\n{"a": 1}\n```') == {"a": 1}


def test_extract_json_with_surrounding_text():
    assert extract_json('好的，结果如下：{"a": [1, 2]} 请查收') == {"a": [1, 2]}


def test_extract_json_ignores_thinking_before_answer():
    # 思考模型把推理过程（含草稿）放进正文，最终答案在 </think> 之后
    text = '{\n  "name": "草稿"\n}\n</think>\n\n{\n  "name": "最终答案"\n}'
    assert extract_json(text) == {"name": "最终答案"}
    assert extract_json('<think>先想想 {"a": 1} 再看看</think>\n{"a": 2}') == {"a": 2}


def test_extract_json_picks_the_last_complete_value():
    assert extract_json("初步分析 {\"a\": 1} 修正后才是答案：{\"a\": 2}") == {"a": 2}


def test_extract_json_keeps_outer_object_not_its_last_field():
    assert extract_json('前言 {"a": {"b": 1}, "c": {"d": 2}} 后记') == {"a": {"b": 1}, "c": {"d": 2}}


def test_extract_json_with_broken_braces_in_prose():
    # 说明文字里有不成对的括号，“第一个 { 到最后一个 }”整体解析不了
    assert extract_json("注意 {这里不是 JSON} 结果：{\"a\": 1}") == {"a": 1}


def test_extract_json_invalid_raises():
    with pytest.raises(ValueError):
        extract_json("这里没有 JSON")
    with pytest.raises(ValueError):
        extract_json("")


def test_schema_hint_covers_every_field_with_types():
    hint = schema_hint(ExtractedLog)
    for name in ExtractedLog.model_fields:
        assert f'"{name}"' in hint
    assert '"reps": integer' in hint
    assert '"unit": "kg"|"lb"|null' in hint
    assert '"rpe": number|null' in hint


def test_example_output_is_valid_for_schema():
    ExtractedLog.model_validate(json.loads(EXAMPLE_OUTPUT))
