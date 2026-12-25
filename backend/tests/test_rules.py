from backend import rules

DAY = rules.DAY_MS
NOW = 100 * DAY


def v(d, risky, t=NOW):
    return dict(device_id=d, risky=risky, time_ms=t)


def test_votes_unverified_risky_low():
    assert rules.summarize_votes([v(f"r{i}", True) for i in range(4)], NOW).label == "unverified"
    assert rules.summarize_votes([v(f"y{i}", True) for i in range(3)] + [v(f"n{i}", False) for i in range(2)], NOW).label == "risky"
    assert rules.summarize_votes([v(f"y{i}", True) for i in range(2)] + [v(f"n{i}", False) for i in range(3)], NOW).label == "low_risk"


def test_recent_votes_count_more():
    s = rules.summarize_votes([v(f"y{i}", True, NOW - 90 * DAY) for i in range(3)] + [v(f"n{i}", False) for i in range(2)], NOW)
    assert s.label == "low_risk" and s.weighted_yes_share < 0.3


def test_broken_road_rule():
    p = lambda d, j, t: dict(device_id=d, jolted=j, time_ms=t)
    assert not rules.broken_road([p("a", True, 1), p("b", True, 2)], False)["broken"]
    assert rules.broken_road([p("a", True, 1), p("b", True, 2), p("c", True, 3)], False)["broken"]
    base = [p("a", True, 1), p("b", True, 2), p("c", True, 3)]
    assert rules.broken_road(base + [p("solo", False, 10 + i) for i in range(12)], True)["broken"]
    assert not rules.broken_road(base + [p(f"r{i % 3}", False, 10 + i) for i in range(10)], True)["broken"]


def test_grades():
    mk = lambda t, s, a=True: dict(time_ms=t, approach_kmh=40.0, spot_kmh=s, safe_kmh=25.0, alerted=a)
    assert rules.grade_spot(0, None, [mk(1, 20)] * 4)["grade"] == "not_enough_data"
    assert rules.grade_spot(0, None, [mk(1, 20)] * 3 + [mk(2, 30)] * 2)["grade"] == "warning_works"
    bad = [mk(1, 20)] * 2 + [mk(2, 30)] * 3
    assert rules.grade_spot(0, None, bad)["grade"] == "change_alert"
    assert rules.grade_spot(0, 5, bad + [mk(6, 40)] * 5)["grade"] == "fix_road"
    g = rules.grade_spot(10, None, [mk(1, 20, False), mk(2, 40, False), mk(11, 20)])
    assert g["baseline_passes"] == 2 and g["baseline_share_at_safe_speed"] == 0.5


def test_points_rules():
    c = lambda h, day, s, t=None: dict(hazard_id=h, epoch_day=day, status=s, time_ms=t if t is not None else day * DAY)
    assert rules.summarize_points([c("a", 1, "confirmed"), c("b", 1, "pending")])["points"] == 10
    assert rules.summarize_points([c("a", 1, "confirmed", 1), c("a", 2, "confirmed", 2)])["points"] == 10
    assert rules.summarize_points([c(f"h{i}", 7, "confirmed") for i in range(5)])["points"] == 30
    s = rules.summarize_points([c("a", 1, "confirmed")] + [c(f"w{i}", 1, "wrong") for i in range(3)])
    assert s["points"] == 7 and s["trust"] == 0.7
    assert rules.summarize_points([c(f"h{i}", i, "confirmed") for i in range(5)])["verified"]
