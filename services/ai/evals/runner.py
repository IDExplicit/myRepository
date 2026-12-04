"""评测执行：读数据集 → 逐条调用场景 → 打分 → 汇总。

单个用例失败只记为 error，不中断整轮；费用和耗时按每个用例的 meta.calls 汇总。
场景代码通过 app.scenarios.run_scenario 调用（延迟导入），这里不 import 具体场景模块。
"""
from __future__ import annotations

import base64
import json
import re
import time
from collections.abc import Awaitable, Callable
from datetime import datetime
from pathlib import Path
from statistics import fmean
from typing import Any

from app.core.runner import AICore
from app.schemas.chat import CoachChatResult
from app.schemas.common import CallInfo, RunMeta
from app.schemas.equipment import EquipmentResult
from app.schemas.extraction import TrainingLogResult
from evals.judge import judge_averages, judge_chat
from evals.metrics import (
    aggregate,
    diff_extraction,
    score_chat_keywords,
    score_equipment,
    score_extraction,
)

DATASETS_DIR = Path(__file__).resolve().parent / "datasets"

# 数据集名（也是 --scenario 的取值）→ 场景名。数据集文件名沿用接口约定第 8 节里的 equipment_vision。
SCENARIO_OF_DATASET = {
    "training_extraction": "training_extraction",
    "coach_chat": "coach_chat",
    "equipment_vision": "equipment_recognition",
}
# 路由场景名：用来标出这轮评测实际使用的模型
ROUTING_SCENARIO = {
    "training_extraction": "training_extraction",
    "coach_chat": "coach_chat",
    "equipment_vision": "equipment_identify",
}
IMAGE_MIME = {".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png", ".webp": "image/webp"}
# 文件名里不允许出现的字符（Windows 的保留字符和控制符）；中文标签（如“基线”）要保留
UNSAFE_NAME_RE = re.compile(r'[<>:"/\\|?*\x00-\x1f]+')
ERROR_TEXT_LIMIT = 500

RunScenario = Callable[..., Awaitable[tuple[Any, Any]]]


# ---------- 数据集 ----------


def dataset_path(scenario: str) -> Path:
    return DATASETS_DIR / f"{scenario}.jsonl"


def load_dataset(scenario: str, path: Path | None = None) -> list[dict]:
    """读 evals/datasets/<场景>.jsonl：一行一个 JSON 用例；空行和 # 开头的注释行跳过。"""
    file = Path(path) if path is not None else dataset_path(scenario)
    if not file.is_file():
        raise FileNotFoundError(f"找不到数据集：{file}")
    cases: list[dict] = []
    for number, line in enumerate(file.read_text(encoding="utf-8").splitlines(), 1):
        text = line.strip()
        if not text or text.startswith("#"):
            continue
        try:
            case = json.loads(text)
        except json.JSONDecodeError as exc:
            raise ValueError(f"{file.name} 第 {number} 行不是合法 JSON：{exc.msg}") from None
        if not isinstance(case, dict):
            # 数据集写错时统一抛 ValueError，命令行一起处理
            raise ValueError(  # noqa: TRY004
                f"{file.name} 第 {number} 行应该是一个 JSON 对象"
            )
        cases.append(case)
    ids = [str(case.get("id")) for case in cases]
    duplicates = sorted({case_id for case_id in ids if ids.count(case_id) > 1})
    if duplicates:
        raise ValueError(f"{file.name} 里用例 id 重复：{'、'.join(duplicates)}")
    return cases


def _read_image(image_dir: Path, filename: Any) -> tuple[str, str] | None:
    """返回 (base64, mime)；文件不存在或格式不支持时返回 None。只取文件名，忽略路径部分。"""
    if not filename:
        return None
    name = Path(str(filename)).name
    mime = IMAGE_MIME.get(Path(name).suffix.lower())
    file = image_dir / name
    if mime is None or not file.is_file():
        return None
    return base64.b64encode(file.read_bytes()).decode("ascii"), mime


def build_payload(scenario: str, case: dict, image_dir: Path) -> tuple[dict | None, str | None]:
    """把数据集用例转成场景请求；第二项是跳过原因（目前只有缺少图片会跳过）。"""
    if scenario == "training_extraction":
        return {"text": case["text"], "today": case.get("today"), "context": case.get("context")}, None
    if scenario == "coach_chat":
        payload = {
            "messages": case["messages"],
            "context": case.get("context"),
            "summary": case.get("summary"),
        }
        return payload, None
    image = _read_image(image_dir, case.get("image"))
    if image is None:
        return None, f"缺少图片 {case.get('image')}（把健身房照片放进 {image_dir} 即可启用）"
    payload = {
        "image_base64": image[0],
        "mime": image[1],
        "user_hint": case.get("user_hint"),
        "context": case.get("context"),
    }
    return payload, None


# ---------- 执行 ----------


def _import_run_scenario() -> RunScenario:
    # 延迟导入：场景代码可能还在并行开发，导入失败要给出明确提示而不是每条用例都报 ImportError
    try:
        from app.scenarios import run_scenario
    except ImportError as exc:
        raise ImportError("app.scenarios 里找不到 run_scenario，评测无法调用场景") from exc
    return run_scenario


def _calls(meta: Any) -> list[CallInfo]:
    if isinstance(meta, RunMeta):
        return list(meta.calls)
    if isinstance(meta, dict):
        return [CallInfo.model_validate(call) for call in meta.get("calls") or []]
    return []


def _usage(calls: list[CallInfo]) -> dict[str, Any]:
    """把一组调用记录汇总成费用、token 用量和用到的 Prompt 版本；接口没返回的项保持 None。"""
    costs = [call.cost_yuan for call in calls if call.cost_yuan is not None]
    prompt_tokens = [call.prompt_tokens for call in calls if call.prompt_tokens is not None]
    completion_tokens = [call.completion_tokens for call in calls if call.completion_tokens is not None]
    return {
        "calls": len(calls),
        "cost_yuan": round(sum(costs), 6) if costs else None,
        "prompt_tokens": sum(prompt_tokens) if prompt_tokens else None,
        "completion_tokens": sum(completion_tokens) if completion_tokens else None,
        "prompt_versions": sorted({call.prompt_version for call in calls if call.prompt_version}),
    }


def _extraction_output(result: TrainingLogResult) -> dict[str, Any]:
    return {
        "date": result.session.date.isoformat() if result.session.date else None,
        "duration_min": result.session.duration_min,
        "session_rpe": result.session.session_rpe,
        "exercises": [
            {
                "raw_name": exercise.raw_name,
                "exercise_id": exercise.exercise_id,
                "name": exercise.name,
                "match": exercise.match.status,
                "sets": len(exercise.sets),
            }
            for exercise in result.exercises
        ],
        "soreness": [item.area for item in result.feedback.soreness],
        "warnings": result.warnings,
        "unresolved": result.unresolved,
    }


def _score(scenario: str, result: Any, expect: dict) -> dict[str, Any]:
    """按数据集打分；结果类型不对时抛 TypeError，由调用方记成 error。"""
    if scenario == "training_extraction":
        if not isinstance(result, TrainingLogResult):
            raise TypeError(f"结果不是 TrainingLogResult：{type(result).__name__}")
        return {
            "score": score_extraction(result, expect),
            "diff": diff_extraction(result, expect),
            "output": _extraction_output(result),
        }
    if scenario == "coach_chat":
        if not isinstance(result, CoachChatResult):
            raise TypeError(f"结果不是 CoachChatResult：{type(result).__name__}")
        return {
            "score": score_chat_keywords(result.reply, expect),
            "output": {
                "reply": result.reply,
                "safety_flags": result.safety_flags,
                "new_pain_areas": result.new_pain_areas,
                "disclaimer": result.disclaimer,
            },
        }
    if not isinstance(result, EquipmentResult):
        raise TypeError(f"结果不是 EquipmentResult：{type(result).__name__}")
    return {
        "score": score_equipment(result, expect),
        "output": {
            "identification": result.identification.name,
            "confidence": result.identification.confidence,
            "candidates": [candidate.name for candidate in result.identification.candidates],
            "equipment_id": result.equipment_id,
            "canonical_name": result.canonical_name,
            "source": result.source,
            "warnings": result.warnings,
        },
    }


async def _judge_safely(core: AICore, case: dict, reply: str) -> tuple[dict | None, str | None]:
    """裁判失败不影响这条用例的得分，只把原因记下来。"""
    try:
        return await judge_chat(core, case, reply), None
    except Exception as exc:  # noqa: BLE001  LLMError、结构化输出不合格都走这里，裁判失败不能拖垮用例
        return None, f"{type(exc).__name__}: {exc}"[:ERROR_TEXT_LIMIT]


async def _run_case(
    scenario: str,
    core: AICore,
    run_scenario: RunScenario,
    case: dict,
    *,
    request_id: str,
    model: str | None,
    judge: bool,
    image_dir: Path,
) -> dict[str, Any]:
    record: dict[str, Any] = {"id": case.get("id"), "score": None, "error": None, "latency_ms": None}
    payload, skip_reason = build_payload(scenario, case, image_dir)
    if payload is None:
        record["skipped"] = skip_reason
        return record

    started = time.perf_counter()
    try:
        result, meta = await run_scenario(
            SCENARIO_OF_DATASET[scenario], core, payload, request_id=request_id, model_override=model
        )
        record["latency_ms"] = int((time.perf_counter() - started) * 1000)
        record.update(_usage(_calls(meta)))
        record.update(_score(scenario, result, case.get("expect") or {}))
    except Exception as exc:  # noqa: BLE001  模型报错、校验失败、代码异常都只记录，不中断整轮
        record["latency_ms"] = int((time.perf_counter() - started) * 1000)
        record["error"] = f"{type(exc).__name__}: {exc}"[:ERROR_TEXT_LIMIT]
        return record

    if judge and scenario == "coach_chat":
        scores, judge_error = await _judge_safely(core, case, record["output"]["reply"])
        record["judge"] = scores
        if judge_error:
            record["judge_error"] = judge_error
    return record


def _summarize(scenario: str, records: list[dict], judge: bool) -> dict[str, Any]:
    summary: dict[str, Any] = aggregate([r["score"] for r in records if r["score"] is not None])
    summary["cases"] = len(records)
    summary["errors"] = sum(1 for r in records if r["error"])
    summary["skipped"] = sum(1 for r in records if r.get("skipped"))
    latencies = [
        r["latency_ms"] for r in records if r["latency_ms"] is not None and not r.get("skipped")
    ]
    summary["latency_ms_avg"] = round(fmean(latencies)) if latencies else None
    if judge and scenario == "coach_chat":
        summary["judge"] = judge_averages([r["judge"] for r in records if r.get("judge")])
    return summary


def _resolved_model(core: AICore, scenario: str, model: str | None) -> str:
    if model:
        return model
    try:
        return core.resolve(ROUTING_SCENARIO[scenario]).model
    except KeyError:  # 路由里没有可用模型：仍然把这一轮跑完，模型一栏记成 default
        return "default"


async def run_dataset(
    scenario: str,
    *,
    core: AICore,
    limit: int | None = None,
    judge: bool = False,
    model: str | None = None,
    image_dir: Path | None = None,
    dataset: Path | None = None,
) -> dict:
    """跑完一个数据集。返回 {"scenario", "model", "started_at", "cases", "summary", "cost_yuan", ...}。"""
    if scenario not in SCENARIO_OF_DATASET:
        raise ValueError(f"未知场景 {scenario!r}，可选：{'、'.join(SCENARIO_OF_DATASET)}")
    if limit is not None and limit <= 0:
        raise ValueError("--limit 必须大于 0")
    cases = load_dataset(scenario, dataset)[:limit]
    run_scenario = _import_run_scenario()
    if image_dir is None:
        from app.settings import get_settings

        image_dir = get_settings().image_library_dir
    image_dir = Path(image_dir)

    started_at = datetime.now().astimezone()
    stamp = started_at.strftime("%Y%m%d%H%M%S")
    records = [
        await _run_case(
            scenario,
            core,
            run_scenario,
            case,
            request_id=f"eval-{scenario}-{case.get('id', index)}-{stamp}",
            model=model,
            judge=judge,
            image_dir=image_dir,
        )
        for index, case in enumerate(cases)
    ]
    finished_at = datetime.now().astimezone()

    cost_values = [r["cost_yuan"] for r in records if r.get("cost_yuan") is not None]
    prompt_tokens = [r["prompt_tokens"] for r in records if r.get("prompt_tokens") is not None]
    completion_tokens = [r["completion_tokens"] for r in records if r.get("completion_tokens") is not None]
    prompt_versions = sorted({v for r in records for v in r.get("prompt_versions", [])})
    return {
        "scenario": scenario,
        "scenario_name": SCENARIO_OF_DATASET[scenario],
        "model": _resolved_model(core, scenario, model),
        "model_override": model,
        "provider": core.provider,
        "judge": judge,
        "started_at": started_at.isoformat(timespec="seconds"),
        "finished_at": finished_at.isoformat(timespec="seconds"),
        "duration_s": round((finished_at - started_at).total_seconds(), 1),
        "limit": limit,
        "image_dir": str(image_dir) if scenario == "equipment_vision" else None,
        "prompt_versions": prompt_versions,
        "cases": records,
        "summary": _summarize(scenario, records, judge),
        # 只累加接口返回了费用的调用；没有任何一条时为 None
        "cost_yuan": round(sum(cost_values), 6) if cost_values else None,
        "prompt_tokens": sum(prompt_tokens) if prompt_tokens else None,
        "completion_tokens": sum(completion_tokens) if completion_tokens else None,
    }


async def compare(scenario: str, models: list[str], **kwargs: Any) -> list[dict]:
    """同一个数据集依次用不同模型各跑一轮，返回各自的结果，方便逐指标对比。"""
    if not models:
        raise ValueError("--compare 至少要提供一个模型")
    return [await run_dataset(scenario, model=name, **kwargs) for name in models]


# ---------- 结果文件 ----------


def safe_name(text: str) -> str:
    """去掉文件名里不允许的字符；清洗后为空（或只剩点号）时退回 default，避免生成打不开的文件名。"""
    cleaned = UNSAFE_NAME_RE.sub("-", text).strip(" .")
    return cleaned or "default"


def result_filename(result: dict, tag: str | None = None) -> str:
    """<时间>_<场景>_<模型或default>[_<标签>].json；时间取这轮评测的开始时间。"""
    moment = datetime.fromisoformat(result["started_at"]).strftime("%Y%m%d-%H%M%S")
    model = safe_name(str(result.get("model_override") or "default"))
    parts = [moment, safe_name(result["scenario"]), model]
    if tag:
        parts.append(safe_name(tag))
    return "_".join(parts) + ".json"


def save_result(result: dict, directory: Path, tag: str | None = None) -> Path:
    directory = Path(directory)
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / result_filename(result, tag)
    path.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    return path
