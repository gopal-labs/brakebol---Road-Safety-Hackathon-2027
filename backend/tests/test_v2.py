"""v2 additions: OpenStreetMap-derived hazard registration, source filter, SQLAlchemy URLs, no city default."""
import os
import time
import uuid

import pytest
from fastapi.testclient import TestClient

from backend.main import DEFAULT_SEED, create_app

AJMER = dict(min_lat=26.35, min_lon=74.50, max_lat=26.55, max_lon=74.75)
PUNE = dict(min_lat=18.45, min_lon=73.80, max_lat=18.60, max_lon=73.95)


def uid():
    return str(uuid.uuid4())


def now():
    return int(time.time() * 1000)


def osm_hazard(hid="osm-n123456789", lat=18.5204, lon=73.8567, typ="speed_breaker", safe=15.0, heading=None):
    return dict(id=hid, name="Speed breaker (OSM)", lat=lat, lon=lon, heading_deg=heading, type=typ,
                safe_speed_kmh=safe, known_dangerous=False, source="openstreetmap")


def a_pass(hazard, spot=12.0, alerted=True):
    return dict(client_id=uid(), hazard_id=hazard, time_ms=now(), approach_kmh=38.0, spot_kmh=spot, safe_kmh=15.0,
                alerted=alerted, alert_level="warn" if alerted else None)


@pytest.fixture
def empty(tmp_path):
    return TestClient(create_app(str(tmp_path / "e.db")))


def test_no_city_seeded_by_default(empty):
    r = empty.get("/health").json()
    assert r["hazards"] == 0 and r["app"] == "BrakeBol API" and r["db"] == "sqlite"


def test_sqlalchemy_url_accepted(tmp_path):
    c = TestClient(create_app(f"sqlite:///{tmp_path / 'u.db'}", DEFAULT_SEED))
    assert c.get("/health").json()["hazards"] == 12


def test_osm_hazard_registered_with_its_passes(empty):
    dev = uid()
    body = dict(device_id=dev, batch_id=uid(), hazards=[osm_hazard()], passes=[a_pass("osm-n123456789")])
    r = empty.post("/v1/upload", json=body)
    assert r.status_code == 200, r.text
    j = r.json()
    assert j["registered_osm_hazards"] == 1 and j["accepted"]["passes"] == 1 and j["rejected"] == []
    hs = empty.get("/v1/hazards", params=PUNE).json()["hazards"]
    assert len(hs) == 1 and hs[0]["source"] == "openstreetmap" and hs[0]["source_label"] == "OpenStreetMap"
    # a second phone registering the same deterministic OSM id does not duplicate it
    r2 = empty.post("/v1/upload", json=dict(device_id=uid(), batch_id=uid(), hazards=[osm_hazard()],
                                            passes=[a_pass("osm-n123456789")]))
    assert r2.json()["registered_osm_hazards"] == 0 and r2.json()["accepted"]["passes"] == 1
    card = empty.get("/v1/report-card", params={"hazard_id": "osm-n123456789"}).json()["spots"][0]
    assert card["passes"] == 2 and card["source_label"] == "OpenStreetMap"


def test_unregistered_osm_pass_rejected(empty):
    r = empty.post("/v1/upload", json=dict(device_id=uid(), batch_id=uid(), passes=[a_pass("osm-n42")]))
    assert r.status_code == 200 and r.json()["accepted"]["passes"] == 0
    assert r.json()["rejected"][0]["reason"] == "unknown hazard_id"


@pytest.mark.parametrize("mutate", [
    lambda h: h.update(id="rr-123"),               # only osm- ids can be registered this way
    lambda h: h.update(source="rider_report"),     # cannot fake a community/verified source
    lambda h: h.update(safe_speed_kmh=200),
    lambda h: h.update(type="volcano"),
    lambda h: h.update(lat=123),
    lambda h: h.update(heading_deg=360),
])
def test_bad_osm_hazard_rejected(empty, mutate):
    h = osm_hazard()
    mutate(h)
    assert empty.post("/v1/upload", json=dict(device_id=uid(), batch_id=uid(), hazards=[h])).status_code == 422


def test_source_filter(tmp_path):
    c = TestClient(create_app(str(tmp_path / "f.db"), DEFAULT_SEED))
    c.post("/v1/upload", json=dict(device_id=uid(), batch_id=uid(),
                                   hazards=[osm_hazard(hid="osm-n1", lat=26.45, lon=74.62)]))
    all_ = c.get("/v1/hazards", params=AJMER).json()["hazards"]
    osm = c.get("/v1/hazards", params=dict(AJMER, source="openstreetmap")).json()["hazards"]
    assert len(all_) == 13 and [h["id"] for h in osm] == ["osm-n1"]
    assert c.get("/v1/hazards", params=dict(AJMER, source="DROP TABLE")).status_code == 422


def test_votes_on_osm_spot_and_never_full_routes(empty):
    """Uploads carry spot data only: there is no field for a route, and unknown fields are ignored, not stored."""
    dev = uid()
    r = empty.post("/v1/upload", json=dict(device_id=dev, batch_id=uid(), hazards=[osm_hazard()],
                                            votes=[dict(client_id=uid(), hazard_id="osm-n123456789", risky=True,
                                                        reason="speed_breaker", time_ms=now())],
                                            route=[[18.5, 73.8], [18.6, 73.9]]))
    assert r.status_code == 200 and r.json()["accepted"]["votes"] == 1
    assert "route" not in r.text


def test_jolt_with_unknown_hazard_kept_as_free_jolt(empty):
    devs = [uid() for _ in range(3)]
    for i, d in enumerate(devs):
        empty.post("/v1/upload", json=dict(device_id=d, batch_id=uid(), jolts=[dict(
            client_id=uid(), lat=18.52 + i * 0.00005, lon=73.85, time_ms=now(), speed_kmh=30, magnitude=6,
            hazard_id="osm-unknown-1")]))
    hs = empty.get("/v1/hazards", params=PUNE).json()["hazards"]
    assert [h["source_label"] for h in hs] == ["Sensor"]


@pytest.mark.skipif(not os.environ.get("TEST_POSTGRES_URL"), reason="set TEST_POSTGRES_URL to run against PostgreSQL")
def test_postgres_smoke():
    c = TestClient(create_app(os.environ["TEST_POSTGRES_URL"], DEFAULT_SEED))
    assert c.get("/health").json()["db"] == "postgresql"
