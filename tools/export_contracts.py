"""导出服务间契约：AI 服务的 OpenAPI 和用户上下文快照的 JSON Schema，写入 contracts/。

用法（在项目根目录执行）：
    services\\ai\\.venv\\Scripts\\python.exe tools\\export_contracts.py

Java 业务后端用导出的文件生成客户端代码。改了 AI 服务的接口或数据结构后要重新导出并提交。
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
AI_SERVICE_DIR = REPO_ROOT / "services" / "ai"
CONTRACTS_DIR = REPO_ROOT / "contracts"

# 给 Java 的契约只包含内部接口和健康检查，调试台不属于服务间契约
INCLUDED_PATH_PREFIXES = ("/internal/", "/healthz")


def export_openapi() -> dict:
    from app.main import app

    schema = app.openapi()
    paths = {
        path: item
        for path, item in schema.get("paths", {}).items()
        if path.startswith(INCLUDED_PATH_PREFIXES)
    }
    return {**schema, "paths": paths}


def export_context_schema() -> dict:
    from app.context.schema import UserContextSnapshot

    return UserContextSnapshot.model_json_schema()


def main() -> int:
    sys.path.insert(0, str(AI_SERVICE_DIR))
    CONTRACTS_DIR.mkdir(parents=True, exist_ok=True)
    targets = {
        "ai-service.openapi.json": export_openapi(),
        "user-context.schema.json": export_context_schema(),
    }
    for name, payload in targets.items():
        path = CONTRACTS_DIR / name
        # 固定写 LF：仓库的 .gitattributes 规定了 eol=lf，否则 Windows 上导出的文件一提交就会出现换行差异
        path.write_text(
            json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n"
        )
        print(f"已导出 {path.relative_to(REPO_ROOT)}")
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    raise SystemExit(main())
