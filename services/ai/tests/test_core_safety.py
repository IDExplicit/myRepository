from app.core.safety import disclaimer_for, new_pain_areas, red_flag_advisories, safety_flags


def test_soreness_is_not_treated_as_pain():
    assert safety_flags("练完胸有点酸，腿也很酸") == []
    assert red_flag_advisories("腿很酸") == []


def test_pain_and_injury_terms_are_flagged():
    assert safety_flags("深蹲的时候膝盖疼") == ["pain_or_injury_mentioned"]
    assert safety_flags("上次查出来腰突") == ["pain_or_injury_mentioned"]


def test_medical_terms_are_flagged():
    assert "medical_topic" in safety_flags("要不要吃点药")


def test_clean_text_has_no_flags():
    assert safety_flags("今天卧推 60 公斤 5x5", "状态不错") == []


def test_red_flag_symptoms_get_advisory():
    advisories = red_flag_advisories("练到一半突然胸痛，还有点胸闷")
    assert len(advisories) == 1
    assert "就医" in advisories[0]


def test_disclaimer_only_when_needed():
    assert disclaimer_for(["pain_or_injury_mentioned"])
    assert disclaimer_for([]) is None


def test_new_pain_area_is_detected(sample_context):
    assert new_pain_areas("今天深蹲的时候膝盖有点疼", sample_context) == ["膝盖"]


def test_known_pain_area_is_not_new(sample_context):
    assert new_pain_areas("卧推底部右肩还是有点疼", sample_context) == []


def test_soreness_does_not_report_new_pain(sample_context):
    assert new_pain_areas("腿很酸", sample_context) == []


def test_longer_area_name_wins():
    assert new_pain_areas("手腕疼", None) == ["手腕"]
