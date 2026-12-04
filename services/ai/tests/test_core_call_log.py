from app.core.call_log import CallLog, CallLogEntry


def test_init_returns_self_so_chained_construction_works(tmp_path):
    # 应用入口用的是 CallLog(path).init() 的返回值；init() 不返回 self 会让调用日志静默变成 None
    call_log = CallLog(tmp_path / "nested" / "calls.db").init()

    assert call_log is not None and call_log.path.exists()
    call_log.insert(CallLogEntry.now(scenario="training_extraction", step="extract", status="ok"))
    assert call_log.recent()[0]["scenario"] == "training_extraction"


def test_init_is_idempotent(tmp_path):
    path = tmp_path / "calls.db"
    CallLog(path).init()
    CallLog(path).insert(CallLogEntry.now(scenario="coach_chat", status="ok"))
    CallLog(path).init()

    assert len(CallLog(path).recent()) == 1


def test_stats_groups_by_scenario_and_model(tmp_path):
    call_log = CallLog(tmp_path / "calls.db").init()
    call_log.insert(CallLogEntry.now(scenario="coach_chat", model="a", status="ok", latency_ms=100, cost_yuan=0.5))
    call_log.insert(CallLogEntry.now(scenario="coach_chat", model="a", status="error", latency_ms=300, cost_yuan=0.1))
    call_log.insert(CallLogEntry.now(scenario="coach_chat", model="b", status="ok", latency_ms=200, cost_yuan=0.2))

    stats = call_log.stats(days=7)

    assert [(s["model"], s["calls"], s["ok_calls"]) for s in stats] == [("a", 2, 1), ("b", 1, 1)]
    assert stats[0]["avg_latency_ms"] == 200
