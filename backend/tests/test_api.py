import time
import uuid

import pytest
from fastapi.testclient import TestClient

from backend.main import DEFAULT_SEED, create_app

AJMER = dict(min_lat=26.35, min_lon=74.50, max_lat=26.55, max_lon=74.75)


def uid():
    return str(uuid.uuid4())


def now():
    return int(time.time() * 1000)


@pytest.fixture
def client(tmp_path):
    app = create_app(str(tmp_path / "t.db"), DEFAULT_SEED)
    return TestClient(app)


def a_pass(hazard="ajm-demo-07", spot=20.0, alerted=True, jolted=False, t=None, simulated=False):
    return dict(client_id=uid(), hazard_id=hazard, time_ms=t or now(), approach_kmh=42.0, spot_kmh=spot,
                safe_kmh=25.0, alerted=alerted, alert_level="warn" if alerted else None, jolted=jolted,
                simulated=simulated)


def upload(client, device, **lists):
    return client.post("/v1/upload", json=dict(device_id=device, batch_id=uid(), **lists))


def test_health_and_seed(client):
    r = client.get("/health")
    assert r.status_code == 200 and r.json()["hazards"] == 12


def test_hazards_by_area(client):
    r = client.get("/v1/hazards", params=AJMER)
    assert r.status_code == 200
    hs = r.json()["hazards"]
    assert len(hs) == 12
    assert all(h["source"] == "sample_demo" and h["label"] == "unverified" for h in hs)
    # an empty area elsewhere
    r = client.get("/v1/hazards", params=dict(min_lat=10, min_lon=10, max_lat=10.5, max_lon=10.5))
    assert r.json()["hazards"] == []


@pytest.mark.parametrize("params", [
    dict(min_lat=26.5, min_lon=74.5, max_lat=26.4, max_lon=74.7),   # min > max
    dict(min_lat=20, min_lon=70, max_lat=28, max_lon=78),           # too large
    dict(min_lat=-95, min_lon=74.5, max_lat=26.4, max_lon=74.7),    # out of range
    dict(min_lat=26.4),                                             # missing
])
def test_hazards_bad_area(client, params):
    assert client.get("/v1/hazards", params=params).status_code == 422


def test_duplicate_batch_is_idempotent(client):
    dev = uid()
    body = dict(device_id=dev, batch_id=uid(), passes=[a_pass(), a_pass()],
                votes=[dict(client_id=uid(), hazard_id="ajm-demo-07", risky=True, reason="sharp_curve", time_ms=now())])
    r1 = client.post("/v1/upload", json=body)
    assert r1.status_code == 200, r1.text
    assert r1.json()["accepted"] == {"passes": 2, "votes": 1, "jolts": 0, "reports": 0}
    r2 = client.post("/v1/upload", json=body)
    assert r2.status_code == 200 and r2.json()["duplicate_batch"] is True
    card = client.get("/v1/report-card", params={"hazard_id": "ajm-demo-07"}).json()["spots"][0]
    assert card["passes"] == 2


def test_duplicate_items_in_new_batch_not_double_counted(client):
    dev = uid()
    p = a_pass()
    upload(client, dev, passes=[p])
    r = upload(client, dev, passes=[p, a_pass()])  # retry with a new batch id containing an old item
    assert r.json()["accepted"]["passes"] == 1
    assert r.json()["duplicates"]["passes"] == 1
    assert client.get("/v1/report-card", params={"hazard_id": "ajm-demo-07"}).json()["spots"][0]["passes"] == 2


@pytest.mark.parametrize("mutate", [
    lambda b: b.update(device_id="Rahul Sharma"),                       # names are not IDs
    lambda b: b.update(device_id="+919876543210"),                      # phone numbers rejected
    lambda b: b["passes"][0].update(spot_kmh=-5),
    lambda b: b["passes"][0].update(spot_kmh=999),
    lambda b: b["passes"][0].update(time_ms=123),
    lambda b: b["passes"][0].update(client_id="not-a-uuid"),
    lambda b: b["passes"][0].update(hazard_id="x" * 100),
    lambda b: b["passes"][0].pop("alerted"),
    lambda b: b.update(votes=[dict(client_id=uid(), hazard_id="ajm-demo-07", risky=True, reason="aliens", time_ms=now())]),
    lambda b: b.update(jolts=[dict(client_id=uid(), lat=95, lon=74.6, time_ms=now(), speed_kmh=30, magnitude=5)]),
    lambda b: b.update(jolts=[dict(client_id=uid(), lat=26.4, lon=74.6, time_ms=now(), speed_kmh=5, magnitude=5)]),
    lambda b: b.update(passes=[a_pass() for _ in range(501)]),
])
def test_bad_input_rejected(client, mutate):
    body = dict(device_id=uid(), batch_id=uid(), passes=[a_pass()])
    mutate(body)
    assert client.post("/v1/upload", json=body).status_code == 422


def test_unknown_hazard_pass_rejected_per_item(client):
    r = upload(client, uid(), passes=[a_pass(hazard="nope-123"), a_pass()])
    j = r.json()
    assert r.status_code == 200 and j["accepted"]["passes"] == 1
    assert j["rejected"][0]["reason"] == "unknown hazard_id"


def test_report_card_grades(client):
    devs = [uid() for _ in range(5)]
    for i, d in enumerate(devs):
        upload(client, d, passes=[a_pass(spot=20.0 if i < 3 else 35.0)])
    card = client.get("/v1/report-card", params={"hazard_id": "ajm-demo-07"}).json()["spots"][0]
    assert card["alerted_passes"] == 5
    assert card["share_at_safe_speed"] == pytest.approx(0.6)
    assert card["grade"] == "warning_works"
    assert card["baseline_note"].startswith("No baseline")
    assert card["avg_approach_kmh"] == pytest.approx(42.0)


def test_simulated_passes_excluded_by_default(client):
    upload(client, uid(), passes=[a_pass(simulated=True) for _ in range(6)])
    r = client.get("/v1/report-card", params={"hazard_id": "ajm-demo-07"}).json()["spots"][0]
    assert r["passes"] == 0
    r2 = client.get("/v1/report-card", params={"hazard_id": "ajm-demo-07", "include_simulated": True}).json()["spots"][0]
    assert r2["passes"] == 6


def test_report_card_unknown_hazard_404(client):
    assert client.get("/v1/report-card", params={"hazard_id": "nope"}).status_code == 404


def test_votes_make_spot_risky(client):
    for i in range(5):
        upload(client, uid(), votes=[dict(client_id=uid(), hazard_id="ajm-demo-03", risky=i < 3, time_ms=now())])
    hs = {h["id"]: h for h in client.get("/v1/hazards", params=AJMER).json()["hazards"]}
    assert hs["ajm-demo-03"]["label"] == "risky"
    assert hs["ajm-demo-03"]["riders"] == 5


def test_manual_report_points_only_after_confirmation(client):
    reporter = uid()
    hid = "rr-" + uid()[:8]
    r = upload(client, reporter, reports=[dict(client_id=uid(), hazard_id=hid, lat=26.45, lon=74.64,
                                               type="sharp_curve", time_ms=now())])
    assert r.json()["accepted"]["reports"] == 1
    p = client.get(f"/v1/points/{reporter}").json()
    assert p["points"] == 0 and p["pending"] == 1
    # reporter's own votes do not confirm their own report
    upload(client, reporter, votes=[dict(client_id=uid(), hazard_id=hid, risky=True, time_ms=now())])
    assert client.get(f"/v1/points/{reporter}").json()["points"] == 0
    for _ in range(5):
        upload(client, uid(), votes=[dict(client_id=uid(), hazard_id=hid, risky=True, time_ms=now())])
    p = client.get(f"/v1/points/{reporter}").json()
    assert p["points"] == 10 and p["confirmed"] == 1
    # same report re-sent: still once per spot
    upload(client, reporter, reports=[dict(client_id=uid(), hazard_id=hid, lat=26.45, lon=74.64,
                                           type="sharp_curve", time_ms=now())])
    assert client.get(f"/v1/points/{reporter}").json()["points"] == 10


def test_pothole_report_confirmed_by_sensors(client):
    reporter = uid()
    hid = "rr-" + uid()[:8]
    upload(client, reporter, reports=[dict(client_id=uid(), hazard_id=hid, lat=26.45, lon=74.64,
                                           type="pothole", time_ms=now())])
    for _ in range(3):
        upload(client, uid(), passes=[a_pass(hazard=hid, jolted=True)])
    assert client.get(f"/v1/points/{reporter}").json()["confirmed"] == 1
    hs = {h["id"]: h for h in client.get("/v1/hazards", params=AJMER).json()["hazards"]}
    assert hs[hid]["broken"] is True


def test_free_jolts_from_three_riders_create_sensor_spot(client):
    for i in range(3):
        upload(client, uid(), jolts=[dict(client_id=uid(), lat=26.4300 + i * 0.00005, lon=74.6500, time_ms=now(),
                                          speed_kmh=30, magnitude=6.5)])
    hs = client.get("/v1/hazards", params=AJMER).json()["hazards"]
    assert any(h["source"] == "sensor_jolts" for h in hs)


def test_points_bad_device_id(client):
    assert client.get("/v1/points/rahul").status_code == 422


def test_upload_rate_limit(tmp_path):
    c = TestClient(create_app(str(tmp_path / "r.db"), DEFAULT_SEED, uploads_per_min=3))
    dev = uid()
    codes = [upload(c, dev, passes=[a_pass()]).status_code for _ in range(5)]
    assert codes == [200, 200, 200, 429, 429]
    assert upload(c, uid(), passes=[a_pass()]).status_code == 200  # other device unaffected


def test_ip_rate_limit(tmp_path):
    c = TestClient(create_app(str(tmp_path / "r2.db"), DEFAULT_SEED, requests_per_min=5))
    codes = [c.get("/health").status_code for _ in range(7)]
    assert codes.count(429) == 2
