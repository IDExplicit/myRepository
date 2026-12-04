"""AI 调用日志：记录每次模型调用的模型、Prompt 版本、耗时、token 与费用，落本地 SQLite。"""
from __future__ import annotations

import sqlite3
from contextlib import closing
from dataclasses import dataclass, fields
from datetime import datetime, timedelta
from pathlib import Path

_SCHEMA = """
CREATE TABLE IF NOT EXISTS ai_call_log (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    ts TEXT NOT NULL,
    request_id TEXT,
    scenario TEXT NOT NULL,
    step TEXT,
    prompt_version TEXT,
    tier TEXT,
    model TEXT,
    attempt INTEGER,
    status TEXT NOT NULL,
    latency_ms INTEGER,
    prompt_tokens INTEGER,
    completion_tokens INTEGER,
    cost_yuan REAL,
    input_preview TEXT,
    output_text TEXT,
    error TEXT
);
CREATE INDEX IF NOT EXISTS idx_ai_call_log_ts ON ai_call_log(ts);
CREATE INDEX IF NOT EXISTS idx_ai_call_log_scenario ON ai_call_log(scenario);
"""

_LIST_FIELDS = (
    "id, ts, request_id, scenario, step, prompt_version, tier, model, status, "
    "latency_ms, prompt_tokens, completion_tokens, cost_yuan, error"
)


@dataclass
class CallLogEntry:
    ts: str
    scenario: str
    step: str = ""
    request_id: str = "-"
    prompt_version: str | None = None
    tier: str | None = None
    model: str | None = None
    attempt: int = 1
    status: str = "ok"
    latency_ms: int | None = None
    prompt_tokens: int | None = None
    completion_tokens: int | None = None
    cost_yuan: float | None = None
    input_preview: str | None = None
    output_text: str | None = None
    error: str | None = None

    @classmethod
    def now(cls, **kwargs: object) -> CallLogEntry:
        return cls(ts=datetime.now().astimezone().isoformat(timespec="seconds"), **kwargs)  # type: ignore[arg-type]


class CallLog:
    def __init__(self, path: Path) -> None:
        self.path = Path(path)

    def init(self) -> CallLog:
        """建表（幂等）。返回 self，支持 CallLog(path).init() 的链式写法。"""
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with closing(self._connect()) as conn:
            conn.executescript(_SCHEMA)
        return self

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(self.path, timeout=10)
        conn.row_factory = sqlite3.Row
        return conn

    def insert(self, entry: CallLogEntry) -> None:
        names = [f.name for f in fields(CallLogEntry)]
        placeholders = ", ".join("?" for _ in names)
        with closing(self._connect()) as conn, conn:
            conn.execute(
                f"INSERT INTO ai_call_log ({', '.join(names)}) VALUES ({placeholders})",
                [getattr(entry, name) for name in names],
            )

    def recent(self, limit: int = 50, scenario: str | None = None) -> list[dict]:
        sql = f"SELECT {_LIST_FIELDS} FROM ai_call_log"
        params: list[object] = []
        if scenario:
            sql += " WHERE scenario = ?"
            params.append(scenario)
        sql += " ORDER BY id DESC LIMIT ?"
        params.append(int(limit))
        with closing(self._connect()) as conn:
            return [dict(row) for row in conn.execute(sql, params)]

    def stats(self, days: int = 30) -> list[dict]:
        """按 场景 × 模型 汇总：调用数、成功数、平均耗时、token、费用。"""
        since = (datetime.now().astimezone() - timedelta(days=days)).isoformat(timespec="seconds")
        sql = """
            SELECT scenario, model,
                   COUNT(*)                         AS calls,
                   SUM(status = 'ok')               AS ok_calls,
                   AVG(latency_ms)                  AS avg_latency_ms,
                   SUM(COALESCE(prompt_tokens, 0))     AS prompt_tokens,
                   SUM(COALESCE(completion_tokens, 0)) AS completion_tokens,
                   SUM(COALESCE(cost_yuan, 0))      AS cost_yuan
            FROM ai_call_log
            WHERE ts >= ?
            GROUP BY scenario, model
            ORDER BY scenario, model
        """
        with closing(self._connect()) as conn:
            return [dict(row) for row in conn.execute(sql, [since])]
