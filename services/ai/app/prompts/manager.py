"""Prompt 模板管理：每个场景、每个版本、每个角色对应一个 Jinja2 模板文件。

路径：templates/<场景>/<版本>.<role>.j2，例如 templates/coach_chat/v1.system.j2
"""
from __future__ import annotations

from hashlib import sha1
from pathlib import Path
from typing import Any

from jinja2 import Environment, FileSystemLoader, StrictUndefined

from app.prompts.registry import CURRENT

TEMPLATES_DIR = Path(__file__).parent / "templates"

_env = Environment(
    loader=FileSystemLoader(TEMPLATES_DIR),
    trim_blocks=True,
    lstrip_blocks=True,
    undefined=StrictUndefined,
)


def prompt_version(scenario: str) -> str:
    """形如 coach_chat@v1，会随每次调用写进日志。"""
    return f"{scenario}@{CURRENT[scenario]}"


def render_prompt(scenario: str, role: str = "system", **variables: Any) -> str:
    version = CURRENT[scenario]
    template = _env.get_template(f"{scenario}/{version}.{role}.j2")
    return template.render(**variables).strip()


def prompt_sha(text: str) -> str:
    return sha1(text.encode("utf-8")).hexdigest()[:10]
