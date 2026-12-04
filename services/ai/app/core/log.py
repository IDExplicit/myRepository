"""日志：统一格式，并给每个请求带一个 request_id，方便在日志里串起一次执行里的全部模型调用。"""
from __future__ import annotations

import contextvars
import logging
import sys
import uuid

_request_id = contextvars.ContextVar("request_id", default="-")


def new_request_id() -> str:
    request_id = uuid.uuid4().hex[:12]
    _request_id.set(request_id)
    return request_id


def get_request_id() -> str:
    return _request_id.get()


def set_request_id(request_id: str) -> None:
    """沿用调用方传来的 request_id（例如请求头里的），让日志能和上游对上。"""
    _request_id.set(request_id)


class _Formatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        record.request_id = _request_id.get()
        return super().format(record)


def configure_logging(level: str = "INFO") -> None:
    handler = logging.StreamHandler(sys.stdout)
    handler.setFormatter(
        _Formatter("%(asctime)s %(levelname)-7s [%(request_id)s] %(name)s: %(message)s")
    )
    root = logging.getLogger()
    root.handlers.clear()
    root.addHandler(handler)
    root.setLevel(level.upper())
    for name in ("httpx", "httpcore", "openai", "watchfiles"):
        logging.getLogger(name).setLevel(logging.WARNING)


def get_logger(name: str) -> logging.Logger:
    return logging.getLogger(name)
