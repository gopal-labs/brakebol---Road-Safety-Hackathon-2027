"""Python port of the engine rules the server needs (vote labels, broken road, report card, points).
The Kotlin engine is the reference; tests in tests/test_rules.py mirror its unit tests."""
from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Callable, Iterable, Optional

from . import config as C

DAY_MS = 86_400_000


# ---------------------------------------------------------------- votes
@dataclass
class VoteSummary:
    label: str
    riders: int
    yes: int
    no: int
    weighted_yes_share: Optional[float]


def summarize_votes(votes: Iterable[dict], now_ms: int, trust: Callable[[str], float] = lambda d: 1.0) -> VoteSummary:
    """votes: dicts with device_id, risky(bool), time_ms. Latest vote per rider; recency-weighted."""
    latest: dict[str, dict] = {}
    for v in votes:
        cur = latest.get(v["device_id"])
        if cur is None or v["time_ms"] > cur["time_ms"]:
            latest[v["device_id"]] = v
    if not latest:
        return VoteSummary("unverified", 0, 0, 0, None)
    yes = sum(1 for v in latest.values() if v["risky"])
    w_yes = w_all = 0.0
    for v in latest.values():
        age_days = max(0, now_ms - v["time_ms"]) / DAY_MS
        w = 0.5 ** (age_days / C.VOTE_HALF_LIFE_DAYS) * min(1.0, max(0.0, trust(v["device_id"])))
        w_all += w
        if v["risky"]:
            w_yes += w
    share = w_yes / w_all if w_all > 0 else 0.0
    if len(latest) < C.MIN_VOTE_RIDERS:
        label = "unverified"
    elif share >= C.RISKY_SHARE - 1e-6:  # tolerance: ms-level recency differences
        label = "risky"
    else:
        label = "low_risk"
    return VoteSummary(label, len(latest), yes, len(latest) - yes, share)


# ---------------------------------------------------------------- broken road
def broken_road(passes: list[dict], currently_broken: bool) -> dict:
    """passes: dicts with device_id, jolted(bool), time_ms."""
    s = sorted(passes, key=lambda p: p["time_ms"])
    jolt_riders = len({p["device_id"] for p in s if p["jolted"]})
    share = (sum(1 for p in s if p["jolted"]) / len(s)) if s else 0.0
    trailing = []
    for p in reversed(s):
        if p["jolted"]:
            break
        trailing.append(p)
    trailing_riders = len({p["device_id"] for p in trailing})
    meets = jolt_riders >= C.BROKEN_MIN_RIDERS and share >= C.BROKEN_MIN_PASS_SHARE
    if not currently_broken:
        broken = meets
    else:
        broken = not (len(trailing) >= C.BROKEN_REMOVE_SMOOTH_PASSES and trailing_riders >= C.BROKEN_REMOVE_MIN_RIDERS)
    return dict(broken=broken, jolt_riders=jolt_riders, passes=len(s), jolt_share=share,
                trailing_smooth_passes=len(trailing), trailing_smooth_riders=trailing_riders)


# ---------------------------------------------------------------- report card
GRADE_TEXT = {
    "not_enough_data": "Not enough data",
    "warning_works": "Warning works",
    "change_alert": "Change the alert",
    "fix_road": "Fix the road",
}


def grade_spot(published_ms: Optional[int], alert_changed_ms: Optional[int], passes: list[dict]) -> dict:
    """passes: dicts with time_ms, approach_kmh(nullable), spot_kmh, safe_kmh, alerted."""
    pub = published_ms
    baseline = [p for p in passes if pub is not None and p["time_ms"] < pub]
    live = passes if pub is None else [p for p in passes if p["time_ms"] >= pub]
    alerted = [p for p in live if p["alerted"]]

    def share(lst):
        return None if not lst else sum(1 for p in lst if p["spot_kmh"] <= p["safe_kmh"]) / len(lst)

    if alert_changed_ms is None:
        s = share(alerted)
        if len(alerted) < C.MIN_ALERTED_PASSES:
            grade, advice = "not_enough_data", f"Need {C.MIN_ALERTED_PASSES} alerted passes, have {len(alerted)}."
        elif s >= C.SUCCESS_SHARE:
            grade, advice = "warning_works", "Most riders slow to the safe speed after the alert."
        else:
            grade, advice = "change_alert", "Try earlier timing or new wording."
    else:
        after = [p for p in alerted if p["time_ms"] >= alert_changed_ms]
        s = share(after)
        if len(after) < C.MIN_ALERTED_PASSES:
            grade, advice = "not_enough_data", (f"Alert was changed; need {C.MIN_ALERTED_PASSES} passes with the "
                                                f"new alert, have {len(after)}.")
        elif s >= C.SUCCESS_SHARE:
            grade, advice = "warning_works", "The changed alert works."
        else:
            grade, advice = "fix_road", "Still below 60% after changing the alert - the road itself needs fixing."
    b = share(baseline)
    if pub is None:
        note = "No baseline: publish date unknown."
    elif not baseline:
        note = "No baseline: no passes were recorded before this spot was published."
    else:
        note = f"Baseline before publishing: {round(b * 100)}% at safe speed over {len(baseline)} passes."
    appr = [p["approach_kmh"] for p in live if p["approach_kmh"] is not None]
    return dict(
        passes=len(live), alerted_passes=len(alerted),
        avg_approach_kmh=(sum(appr) / len(appr)) if appr else None,
        avg_spot_kmh=(sum(p["spot_kmh"] for p in live) / len(live)) if live else None,
        share_at_safe_speed=share(alerted), grade=grade, grade_text=GRADE_TEXT[grade], advice=advice,
        baseline_passes=len(baseline), baseline_share_at_safe_speed=b, baseline_note=note,
    )


# ---------------------------------------------------------------- points
def trust(wrong: int) -> float:
    return max(C.MIN_TRUST, 1.0 - C.TRUST_PENALTY_PER_WRONG * max(0, wrong - C.FREE_WRONG_REPORTS))


def report_status(hazard_type: str, others: VoteSummary, broken: Optional[dict]) -> str:
    if others.label == "risky":
        return "confirmed"
    if hazard_type in ("pothole", "broken_road") and broken and broken["broken"]:
        return "confirmed"
    if others.label == "low_risk":
        return "wrong"
    return "pending"


def summarize_points(contribs: list[dict]) -> dict:
    """contribs: dicts with hazard_id, epoch_day, status, time_ms. Once per spot; daily cap; trust."""
    per_spot: dict[str, dict] = {}
    for c in contribs:
        cur = per_spot.get(c["hazard_id"])
        if cur is None or c["time_ms"] < cur["time_ms"]:
            per_spot[c["hazard_id"]] = c
    vals = list(per_spot.values())
    confirmed = [c for c in vals if c["status"] == "confirmed"]
    wrong = sum(1 for c in vals if c["status"] == "wrong")
    pending = sum(1 for c in vals if c["status"] == "pending")
    t = trust(wrong)
    each = int(math.floor(C.POINTS_PER_CONFIRMED * t + 0.5))
    by_day: dict[int, int] = {}
    for c in confirmed:
        by_day[c["epoch_day"]] = by_day.get(c["epoch_day"], 0) + 1
    points = sum(min(n * each, C.DAILY_POINTS_CAP) for n in by_day.values())
    verified = len(confirmed) >= C.VERIFIED_MIN_CONFIRMED and t >= C.VERIFIED_MIN_TRUST
    return dict(points=points, confirmed=len(confirmed), wrong=wrong, pending=pending, trust=round(t, 3),
                verified=verified)


def haversine_m(lat1, lon1, lat2, lon2) -> float:
    r = 6_371_008.8
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    h = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(min(1.0, math.sqrt(h)))
