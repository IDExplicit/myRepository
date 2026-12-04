"""结构化输出：从模型文本里稳健地取出 JSON，并用 Pydantic 校验。"""
from __future__ import annotations

import json
import re
from types import NoneType, UnionType
from typing import Any, Literal, Union, get_args, get_origin

from pydantic import BaseModel

_FENCE_RE = re.compile(r"```(?:json)?\s*(.*?)```", re.DOTALL)
_THINK_END = "</think>"


def _json_values(text: str) -> list[tuple[int, int, Any]]:
    """文本里每个能独立解析的 JSON 对象或数组：(起点, 终点, 值)。"""
    decoder = json.JSONDecoder()
    found = []
    for opener in ("{", "["):
        for match in re.finditer(re.escape(opener), text):
            try:
                value, end = decoder.raw_decode(text, match.start())
            except json.JSONDecodeError:
                continue
            found.append((match.start(), end, value))
    return found


def extract_json(text: str) -> Any:
    """容忍 Markdown 代码块、前后多余文字、混进正文的思考过程，取出其中的 JSON。失败时抛 ValueError。"""
    stripped = (text or "").strip()
    # 思考模型偶尔把推理过程和草稿一起放进正文：最终答案在最后一个 </think> 之后
    if _THINK_END in stripped:
        stripped = stripped.rsplit(_THINK_END, 1)[1].strip()
    fenced = _FENCE_RE.search(stripped)
    if fenced:
        stripped = fenced.group(1).strip()
    try:
        return json.loads(stripped)
    except json.JSONDecodeError:
        pass
    for opener, closer in (("{", "}"), ("[", "]")):
        start, end = stripped.find(opener), stripped.rfind(closer)
        if start != -1 and end > start:
            try:
                return json.loads(stripped[start : end + 1])
            except json.JSONDecodeError:
                continue
    # 正文里有好几段 JSON（中间夹着说明文字）：取结束位置最靠后的那个，起点相同取最外层
    values = _json_values(stripped)
    if values:
        return max(values, key=lambda item: (item[1], -item[0]))[2]
    raise ValueError(f"输出中没有可解析的 JSON：{stripped[:200]!r}")


def _plain(ann: Any) -> str:
    if ann is Any:
        return "any"
    if ann in (None, NoneType):
        return "null"
    if ann is bool:
        return "true|false"
    if ann is int:
        return "integer"
    if ann is float:
        return "number"
    if ann is str:
        return "string"
    return getattr(ann, "__name__", str(ann))


def _hint(ann: Any) -> str:
    origin = get_origin(ann)
    if origin is Literal:
        return "|".join(json.dumps(v, ensure_ascii=False) for v in get_args(ann))
    if origin in (Union, UnionType):
        args = list(get_args(ann))
        nullable = NoneType in args
        args = [a for a in args if a is not NoneType]
        parts = [_inline(a) if _is_model(a) else _hint(a) for a in args]
        return "|".join(parts) + ("|null" if nullable else "")
    if origin is list:
        (item,) = get_args(ann) or (Any,)
        inner = _inline(item) if _is_model(item) else _hint(item)
        return f"[{inner}, ...]"
    if _is_model(ann):
        return _inline(ann)
    return _plain(ann)


def _is_model(ann: Any) -> bool:
    return isinstance(ann, type) and issubclass(ann, BaseModel)


def _inline(model: type[BaseModel]) -> str:
    body = ", ".join(f'"{name}": {_hint(f.annotation)}' for name, f in model.model_fields.items())
    return "{" + body + "}"


def schema_hint(model: type[BaseModel]) -> str:
    """由 Pydantic 模型生成给模型看的 JSON 结构说明，避免结构定义和代码两处维护。"""
    fields = model.model_fields
    if not fields:
        return "{}"
    lines = ["{"]
    for index, (name, f) in enumerate(fields.items()):
        comma = "," if index < len(fields) - 1 else ""
        lines.append(f'  "{name}": {_hint(f.annotation)}{comma}')
    lines.append("}")
    return "\n".join(lines)
