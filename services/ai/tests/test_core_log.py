from app.core.log import get_request_id, new_request_id, set_request_id


def test_new_request_id_is_set_in_context():
    request_id = new_request_id()

    assert get_request_id() == request_id
    assert len(request_id) == 12


def test_set_request_id_overrides_for_log_correlation():
    # 沿用上游（例如 Java 传来的 X-Request-Id），两边的日志才能对上
    set_request_id("java-req-42")

    assert get_request_id() == "java-req-42"
