"""评测命令行入口。

    python -m evals --scenario training_extraction [--model M] [--limit N] [--mock] [--judge] [--tag 名]
    python -m evals --scenario coach_chat --compare glm-5.3-flash glm-5.4 --judge

结果写到 settings.eval_results_dir（默认 data/evals/results/），并在终端打印中文汇总表。
"""
from __future__ import annotations

import argparse
import asyncio
import sys
import unicodedata
from pathlib import Path
from typing import Any

from app.core.call_log import CallLog
from app.core.llm import MockClient, build_client
from app.core.routing import RoutingConfig
from app.core.runner import AICore
from app.settings import Settings, get_settings
from evals.judge import DIMENSION_LABELS, JUDGE_DIMENSIONS
from evals.runner import SCENARIO_OF_DATASET, compare, run_dataset, save_result

METRIC_LABELS = {
    "schema_valid": "结构合法率",
    "exercise_f1": "动作 F1",
    "set_count_acc": "组数准确率",
    "set_field_acc": "组内字段准确率",
    "date_ok": "日期正确率",
    "soreness_recall": "酸痛召回率",
    "unknown_exercises": "未收录动作数",
    "keyword_pass": "关键词通过率",
    "equipment_id_ok": "器械识别正确率",
}
# 这些指标的值是“个数”而不是比例，打印时不带百分号
COUNT_METRICS = {"unknown_exercises", "calls", "latency_ms_avg"}
# 汇总里不是“指标平均值”的键，对比表里单独成行
NON_METRIC_KEYS = {"cases", "errors", "skipped", "latency_ms_avg", "judge"}
LABEL_WIDTH = 34
ID_WIDTH = 10


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="python -m evals",
        description="AI 私教评测：改 Prompt、换模型、改路由后跑一轮，和之前的基线对比。",
    )
    parser.add_argument(
        "--scenario",
        required=True,
        choices=list(SCENARIO_OF_DATASET),
        help="数据集名，对应 evals/datasets/<名>.jsonl",
    )
    model_group = parser.add_mutually_exclusive_group()
    model_group.add_argument("--model", help="覆盖场景默认使用的模型")
    model_group.add_argument(
        "--compare", nargs="+", metavar="MODEL", help="依次用这些模型各跑一轮，打印对比表"
    )
    parser.add_argument("--limit", type=int, help="只跑前 N 条用例")
    parser.add_argument(
        "--mock", action="store_true", help="强制使用 MockClient（离线，只验证评测流程本身）"
    )
    parser.add_argument("--judge", action="store_true", help="coach_chat：追加 LLM 裁判打分")
    parser.add_argument("--tag", help="写进结果文件名和内容的标记，例如基线名")
    parser.add_argument("--out", type=Path, help="结果目录（默认 settings.eval_results_dir）")
    parser.add_argument(
        "--verbose", "-v", action="store_true", help="逐条打印用例的得分、差异或错误"
    )
    return parser


def build_core(settings: Settings, mock: bool) -> AICore:
    """--mock 强制离线；否则按 settings 构建，没配 Key 时 build_client 自己会退回 MockClient。"""
    if mock:
        # 不写调用日志：mock 的结果没有回看价值
        return AICore(MockClient(), RoutingConfig.load(), None, provider="mock")
    call_log = CallLog(settings.db_path).init()
    return AICore(
        build_client(settings),
        RoutingConfig.load(overrides=settings.tier_overrides()),
        call_log,
        max_repairs=settings.max_repairs,
        provider=settings.effective_provider,
    )


def _force_utf8_stdout() -> None:
    # Windows 控制台默认 GBK，直接打印中文汇总会抛 UnicodeEncodeError
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure is None:
            continue
        try:
            reconfigure(encoding="utf-8")
        except (ValueError, OSError):  # 被测试工具替换掉的流可能不支持
            pass


def _display_width(text: str) -> int:
    # 中文、全角标点在等宽字体里占两格
    return sum(2 if unicodedata.east_asian_width(char) in ("W", "F") else 1 for char in text)


def _pad(text: str, width: int) -> str:
    return text + " " * max(0, width - _display_width(text))


def format_metric(key: str, value: Any) -> str:
    if value is None:
        return "—"
    if key in COUNT_METRICS:
        return f"{value:g}"
    if key == "cost_yuan":
        return f"{value:.4f}"
    if isinstance(value, bool):
        return f"{value * 100:.0f}%"
    if isinstance(value, (int, float)):
        return f"{value * 100:.2f}%"
    return str(value)


def metric_label(key: str) -> str:
    return f"{key} {METRIC_LABELS.get(key, '')}".strip()


def _effective_counts(result: dict) -> dict[str, int]:
    """每个指标在多少条用例上有值（None 的不计入）。"""
    counts: dict[str, int] = {}
    for record in result["cases"]:
        for key, value in (record.get("score") or {}).items():
            if value is not None:
                counts[key] = counts.get(key, 0) + 1
    return counts


def _header(result: dict) -> list[str]:
    summary = result["summary"]
    tokens = ""
    if result.get("prompt_tokens") is not None:
        tokens = f"，token {result['prompt_tokens']} / {result['completion_tokens']}（输入 / 输出）"
    cost = "—" if result.get("cost_yuan") is None else f"{result['cost_yuan']:.4f} 元"
    latency = format_metric("latency_ms_avg", summary.get("latency_ms_avg"))
    tag = f"    标签：{result['tag']}" if result.get("tag") else ""
    return [
        f"场景：{result['scenario']}    模型：{result['model']}    provider：{result['provider']}{tag}",
        f"开始时间：{result['started_at']}    总耗时：{result['duration_s']} 秒    总费用：{cost}{tokens}",
        (
            f"用例：{summary.get('cases', 0)} 条    出错：{summary.get('errors', 0)} 条    "
            f"跳过：{summary.get('skipped', 0)} 条    平均耗时：{latency} ms"
        ),
        f"Prompt 版本：{'、'.join(result.get('prompt_versions') or []) or '（无调用）'}",
    ]


def _judge_line(result: dict) -> str:
    if not result.get("judge"):
        return "LLM 裁判：未开启（加 --judge 开启）"
    if result["provider"] == "mock":
        return "LLM 裁判：mock 模式没有真实模型，跳过"
    scored = sum(1 for record in result["cases"] if record.get("judge"))
    if not scored:
        return "LLM 裁判：没有拿到任何打分（模型调用失败或回复为空）"
    judge = result["summary"].get("judge") or {}
    parts = [
        f"{DIMENSION_LABELS[key]} {judge[key]:.2f}" for key in JUDGE_DIMENSIONS if judge.get(key) is not None
    ]
    return f"LLM 裁判（{scored} 条有打分）：{'    '.join(parts)}"


def format_summary(result: dict) -> str:
    summary = result["summary"]
    counts = _effective_counts(result)
    lines = _header(result)
    metrics = [key for key in summary if key not in NON_METRIC_KEYS]
    if metrics:
        lines.append("")
        lines.append(f"{_pad('指标', LABEL_WIDTH)}{_pad('平均值', 12)}有效数")
        for key in metrics:
            value = format_metric(key, summary[key])
            lines.append(f"{_pad(metric_label(key), LABEL_WIDTH)}{_pad(value, 12)}{counts.get(key, 0)}")
    else:
        lines.append("")
        lines.append("没有可汇总的指标（用例全部跳过或出错）。")

    errors = [record for record in result["cases"] if record["error"]]
    if errors:
        lines.append("")
        lines.append("出错的用例：")
        lines += [f"  {_pad(str(record['id']), ID_WIDTH)}{record['error']}" for record in errors[:10]]
        if len(errors) > 10:
            lines.append(f"  ……另有 {len(errors) - 10} 条")

    skipped = [record for record in result["cases"] if record.get("skipped")]
    if skipped:
        lines.append("")
        lines.append(f"跳过 {len(skipped)} 条：")
        lines += [f"  {_pad(str(record['id']), ID_WIDTH)}{record['skipped']}" for record in skipped[:3]]
        if len(skipped) > 3:
            lines.append(f"  ……另有 {len(skipped) - 3} 条，原因相同")

    if result["scenario"] == "coach_chat":
        lines.append("")
        lines.append(_judge_line(result))

    with_diff = sum(1 for record in result["cases"] if record.get("diff"))
    if with_diff:
        lines.append("")
        lines.append(f"有 {with_diff} 条用例的字段和期望不完全一致，加 --verbose 查看逐条差异。")
    return "\n".join(lines)


def _case_line(record: dict) -> str:
    head = f"  {_pad(str(record['id']), ID_WIDTH)}"
    if record.get("skipped"):
        return f"{head}跳过：{record['skipped']}"
    if record["error"]:
        return f"{head}错误：{record['error']}"

    parts = [f"{record['latency_ms']} ms"]
    score = record.get("score") or {}
    if "keyword_pass" in score:
        parts.append("通过" if score["keyword_pass"] else "未通过")
        parts += [f"缺少关键词：{word}" for word in score["must_include_missing"]]
        parts += [f"缺少关键词（任选其一）：{' / '.join(group)}" for group in score.get("include_any_missing") or []]
        parts += [f"出现禁用词：{word}" for word in score["must_not_include_hits"]]
    elif "equipment_id_ok" in score:
        output = record.get("output") or {}
        parts.append("正确" if score["equipment_id_ok"] else "错误")
        parts.append(
            f"识别为 {output.get('identification')} → "
            f"{output.get('canonical_name')}（{output.get('source')}）"
        )
    else:
        diff = record.get("diff") or []
        parts.append("与期望一致" if not diff else "；".join(diff))
    if record.get("judge"):
        parts.append("裁判 " + "/".join(str(record["judge"][key]) for key in JUDGE_DIMENSIONS))
    elif record.get("judge_error"):
        parts.append(f"裁判失败：{record['judge_error']}")
    return head + "    ".join(parts)


def format_verbose(result: dict) -> str:
    lines = ["逐条结果："]
    lines += [_case_line(record) for record in result["cases"]]
    return "\n".join(lines)


def _metric_keys(results: list[dict]) -> list[str]:
    keys: list[str] = []
    for result in results:
        for key in result["summary"]:
            if key not in NON_METRIC_KEYS and key not in keys:
                keys.append(key)
    return keys


def format_comparison(results: list[dict]) -> str:
    """对比表：一行一个指标，一列一个模型。行名固定，便于和之前的对比结果对照。"""
    names = [result["model"] for result in results]
    width = max([16, *(_display_width(name) for name in names)])
    lines = [
        f"对比场景：{results[0]['scenario']}（{len(results)} 个模型）",
        f"{_pad('指标', LABEL_WIDTH)}" + "".join(_pad(name, width) for name in names),
    ]

    def row(label: str, values: list[str]) -> None:
        lines.append(f"{_pad(label, LABEL_WIDTH)}" + "".join(_pad(value, width) for value in values))

    row(
        "用例数 / 出错 / 跳过",
        [
            f"{r['summary'].get('cases', 0)} / {r['summary'].get('errors', 0)} / "
            f"{r['summary'].get('skipped', 0)}"
            for r in results
        ],
    )
    for key in _metric_keys(results):
        row(metric_label(key), [format_metric(key, r["summary"].get(key)) for r in results])
    row(
        "latency_ms_avg 平均耗时",
        [format_metric("latency_ms_avg", r["summary"].get("latency_ms_avg")) for r in results],
    )
    row("cost_yuan 总费用", [format_metric("cost_yuan", r.get("cost_yuan")) for r in results])

    if any(r.get("judge") for r in results):
        scored = [sum(1 for record in r["cases"] if record.get("judge")) for r in results]
        for key in JUDGE_DIMENSIONS:
            values = [
                f"{score:.2f}" if score is not None and count else "—"
                for score, count in zip(
                    [(r["summary"].get("judge") or {}).get(key) for r in results], scored
                )
            ]
            row(f"裁判·{DIMENSION_LABELS[key]}", values)
        row("有裁判打分的用例", [str(count) for count in scored])
    return "\n".join(lines)


def all_cases_failed(results: list[dict]) -> bool:
    """所有跑过的用例都出错时返回 True（全部跳过不算）。"""
    ran = [record for result in results for record in result["cases"] if not record.get("skipped")]
    return bool(ran) and all(record["error"] for record in ran)


async def run_cli(args: argparse.Namespace) -> int:
    settings = get_settings()
    core = build_core(settings, args.mock)
    out_dir: Path = args.out or settings.eval_results_dir
    common: dict[str, Any] = {
        "core": core,
        "limit": args.limit,
        "judge": args.judge,
        "image_dir": settings.image_library_dir,
    }
    prefix = "（mock）" if core.provider == "mock" else ""
    print(f"{prefix}评测 {args.scenario}，结果目录：{out_dir}")
    if not args.mock and core.provider == "mock":
        print("提示：没有配置 API Key，实际按 mock 模式运行，下面的数字不代表真实模型效果。")

    if args.compare:
        results = await compare(args.scenario, args.compare, **common)
        print()
        print(format_comparison(results))
    else:
        results = [await run_dataset(args.scenario, model=args.model, **common)]
        print()
        print(format_summary(results[0]))
        if args.verbose:
            print()
            print(format_verbose(results[0]))

    print()
    for result in results:
        result["tag"] = args.tag
        path = save_result(result, out_dir, args.tag)
        print(f"结果已写入：{path}")
    return 1 if all_cases_failed(results) else 0


def main(argv: list[str] | None = None) -> int:
    _force_utf8_stdout()
    args = build_parser().parse_args(argv)
    try:
        return asyncio.run(run_cli(args))
    except (FileNotFoundError, ValueError, ImportError) as exc:
        print(f"错误：{exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
