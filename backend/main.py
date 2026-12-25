"""BrakeBol backend: FastAPI + SQLAlchemy (SQLite by default, PostgreSQL via DATABASE_URL) + Pydantic v2.

Privacy: only a random device ID (UUID) – no names, phone numbers or accounts. Clients upload only data
near hazards (passes, votes), single jolt points and manual reports – never full routes.
Uploads are batched and idempotent: every item carries a client-generated UUID, and re-sending the
same batch (or the same items in a new batch) never creates duplicates.
"""
from __future__ import annotations

import json
import re
import threading
import time
from collections import defaultdict, deque
from pathlib import Path
from typing import Optional

from fastapi import FastAPI, HTTPException, Query, Request
from fastapi.responses import JSONResponse
from pydantic import ValidationError
from sqlalchemy import func, select, update
from sqlalchemy.orm import Session

from . import config as C
from . import rules
from .db import Batch, Hazard, Jolt, Pass, Report, Vote, hazard_exists, insert_ignore, make_sessionmaker
from .schemas import HAZARD_ID_RE, UUID_RE, BBox, UploadIn, now_ms

DEFAULT_SEED = C.DEMO_SEED_PATH
DEFAULT_TYPE_SAFE = {"sharp_curve": 25, "speed_breaker": 15, "pothole": 20, "broken_road": 25,
                     "poor_lighting": 30, "crossing": 25}
SOURCE_LABELS = {"openstreetmap": "OpenStreetMap", "rider_report": "Community report",
                 "sensor_jolts": "Sensor", "sample_demo": "Demo (simulated)", "official": "Official record"}


def seed_hazards(sm, path: Path) -> int:
    """Load clearly-labelled demo hazards (publish date unknown → report card says 'no baseline')."""
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    n = 0
    with sm.begin() as s:
        for h in data.get("hazards", []):
            n += insert_ignore(s, Hazard(
                id=h["id"], name=h.get("name", ""), lat=h["lat"], lon=h["lon"], heading_deg=h.get("heading_deg"),
                type=h["type"], safe_speed_kmh=h["safe_speed_kmh"], source=h.get("source", "sample_demo"),
                known_dangerous=bool(h.get("known_dangerous")), created_ms=now_ms(), published_ms=None,
                broken=False))
    return n


class RateLimiter:
    def __init__(self):
        self.hits: dict[str, deque] = defaultdict(deque)
        self.lock = threading.Lock()

    def allow(self, key: str, limit: int, window_s: float = 60.0) -> bool:
        t = time.monotonic()
        with self.lock:
            dq = self.hits[key]
            while dq and t - dq[0] > window_s:
                dq.popleft()
            if len(dq) >= limit:
                return False
            dq.append(t)
            return True


def create_app(db_url: Optional[str] = None, seed_path: Optional[Path] = None,
               uploads_per_min: int = C.UPLOADS_PER_MIN_PER_DEVICE,
               requests_per_min: int = C.REQUESTS_PER_MIN_PER_IP) -> FastAPI:
    """db_url: SQLAlchemy URL or a plain SQLite file path. seed_path: optional demo hazards to load."""
    sm = make_sessionmaker(db_url or C.DATABASE_URL)
    if seed_path is None and C.SEED_DEMO:
        seed_path = C.DEMO_SEED_PATH
    if seed_path and Path(seed_path).exists():
        seed_hazards(sm, Path(seed_path))
    write_lock = threading.Lock()  # one writer at a time keeps SQLite happy; harmless on PostgreSQL
    limiter = RateLimiter()
    app = FastAPI(title=C.APP_NAME, version=C.APP_VERSION,
                  description="Hindi road-safety alerts for two-wheeler riders – community hazards, "
                              "passes, votes, jolts and the Warning Report Card.")
    app.state.sessionmaker = sm

    @app.middleware("http")
    async def ip_limit(request: Request, call_next):
        ip = request.client.host if request.client else "unknown"
        if not limiter.allow("ip:" + ip, requests_per_min):
            return JSONResponse({"detail": "rate limit exceeded"}, status_code=429, headers={"Retry-After": "60"})
        return await call_next(request)

    @app.get("/health")
    def health():
        with sm() as s:
            n = s.scalar(select(func.count()).select_from(Hazard))
        return {"ok": True, "app": C.APP_NAME, "version": C.APP_VERSION, "hazards": n,
                "db": sm.kw["bind"].dialect.name}

    # ------------------------------------------------------------ helpers
    def _trust_fn(s: Session):
        cache: dict[str, float] = {}

        def f(device: str) -> float:
            if device not in cache:
                cache[device] = _points_for(s, device)["trust"]
            return cache[device]
        return f

    def _votes_for(s: Session, hazard_id: str, exclude_device: Optional[str] = None) -> list[dict]:
        q = select(Vote.device_id, Vote.risky, Vote.time_ms).where(Vote.hazard_id == hazard_id, Vote.simulated.is_(False))
        if exclude_device:
            q = q.where(Vote.device_id != exclude_device)
        return [dict(device_id=d, risky=bool(r), time_ms=t) for d, r, t in s.execute(q)]

    def _hazard_view(s: Session, h: Hazard, now: int, trust) -> dict:
        vs = rules.summarize_votes(_votes_for(s, h.id), now, trust)
        return dict(id=h.id, name=h.name, lat=h.lat, lon=h.lon, heading_deg=h.heading_deg, type=h.type,
                    safe_speed_kmh=h.safe_speed_kmh, source=h.source, source_label=SOURCE_LABELS.get(h.source, h.source),
                    known_dangerous=bool(h.known_dangerous), label=vs.label, votes_yes=vs.yes, votes_no=vs.no,
                    riders=vs.riders, broken=bool(h.broken), published_ms=h.published_ms)

    # ------------------------------------------------------------ hazards
    @app.get("/v1/hazards")
    def get_hazards(min_lat: float = Query(), min_lon: float = Query(), max_lat: float = Query(),
                    max_lon: float = Query(), source: Optional[str] = Query(default=None, pattern=r"^[a-z_]{1,32}$")):
        try:
            box = BBox(min_lat=min_lat, min_lon=min_lon, max_lat=max_lat, max_lon=max_lon)
        except ValidationError as e:
            raise HTTPException(422, e.errors()[0]["msg"])
        now = now_ms()
        with sm() as s:
            q = select(Hazard).where(Hazard.lat.between(box.min_lat, box.max_lat),
                                     Hazard.lon.between(box.min_lon, box.max_lon))
            if source:
                q = q.where(Hazard.source == source)
            trust = _trust_fn(s)
            out = [_hazard_view(s, h, now, trust) for h in s.scalars(q)]
        return {"hazards": out, "server_time_ms": now}

    # ------------------------------------------------------------ upload
    @app.post("/v1/upload")
    def upload(body: UploadIn):
        if not limiter.allow("dev:" + body.device_id, uploads_per_min):
            raise HTTPException(429, "rate limit exceeded for this device")
        kinds = ("hazards", "passes", "votes", "jolts", "reports")
        with write_lock, sm.begin() as s:
            prev = s.get(Batch, body.batch_id)
            if prev is not None:
                res = json.loads(prev.result)
                res["duplicate_batch"] = True
                return res
            recv = now_ms()
            result = {"batch_id": body.batch_id, "duplicate_batch": False,
                      "accepted": {k: 0 for k in kinds if k != "hazards"},
                      "duplicates": {k: 0 for k in kinds if k != "hazards"},
                      "registered_osm_hazards": 0, "rejected": []}
            touched: set[str] = set()

            def count(kind: str, new: bool):
                result["accepted" if new else "duplicates"][kind] += 1

            # OSM-derived spots the phone passed: register once so their passes/votes can be graded
            for h in body.hazards:
                result["registered_osm_hazards"] += insert_ignore(s, Hazard(
                    id=h.id, name=h.name, lat=h.lat, lon=h.lon, heading_deg=h.heading_deg, type=h.type,
                    safe_speed_kmh=h.safe_speed_kmh, source="openstreetmap", known_dangerous=h.known_dangerous,
                    created_ms=recv, published_ms=None, broken=False))
            # reports next: they can create the hazards that passes/votes in the same batch refer to
            for r in body.reports:
                if not hazard_exists(s, r.hazard_id):
                    insert_ignore(s, Hazard(id=r.hazard_id, name="Community report", lat=r.lat, lon=r.lon,
                                            heading_deg=r.heading_deg, type=r.type, safe_speed_kmh=DEFAULT_TYPE_SAFE[r.type],
                                            source="rider_report", known_dangerous=False, created_ms=recv,
                                            published_ms=recv, broken=False, reporter_device=body.device_id))
                count("reports", insert_ignore(s, Report(
                    client_id=r.client_id, device_id=body.device_id, hazard_id=r.hazard_id, lat=r.lat, lon=r.lon,
                    type=r.type, heading_deg=r.heading_deg, time_ms=r.time_ms, simulated=r.simulated,
                    batch_id=body.batch_id, received_ms=recv)))
            for p in body.passes:
                if not hazard_exists(s, p.hazard_id):
                    result["rejected"].append({"kind": "pass", "client_id": p.client_id, "reason": "unknown hazard_id"})
                    continue
                new = insert_ignore(s, Pass(
                    client_id=p.client_id, device_id=body.device_id, hazard_id=p.hazard_id, time_ms=p.time_ms,
                    approach_kmh=p.approach_kmh, spot_kmh=p.spot_kmh, safe_kmh=p.safe_kmh, alerted=p.alerted,
                    alert_level=p.alert_level, rain=p.rain, fog=p.fog, jolted=p.jolted, simulated=p.simulated,
                    batch_id=body.batch_id, received_ms=recv))
                count("passes", new)
                if new:
                    touched.add(p.hazard_id)
            for v in body.votes:
                if not hazard_exists(s, v.hazard_id):
                    result["rejected"].append({"kind": "vote", "client_id": v.client_id, "reason": "unknown hazard_id"})
                    continue
                count("votes", insert_ignore(s, Vote(
                    client_id=v.client_id, device_id=body.device_id, hazard_id=v.hazard_id, risky=v.risky,
                    reason=v.reason, time_ms=v.time_ms, simulated=v.simulated, batch_id=body.batch_id,
                    received_ms=recv)))
            for j in body.jolts:
                hid = j.hazard_id if j.hazard_id and hazard_exists(s, j.hazard_id) else None
                count("jolts", insert_ignore(s, Jolt(
                    client_id=j.client_id, device_id=body.device_id, lat=j.lat, lon=j.lon, time_ms=j.time_ms,
                    speed_kmh=j.speed_kmh, magnitude=j.magnitude, hazard_id=hid, simulated=j.simulated,
                    batch_id=body.batch_id, received_ms=recv)))
            s.flush()
            # broken-road rule on hazards that got new passes
            for hid in touched:
                h = s.get(Hazard, hid)
                ps = [dict(device_id=d, jolted=bool(jo), time_ms=t) for d, jo, t in s.execute(
                    select(Pass.device_id, Pass.jolted, Pass.time_ms).where(Pass.hazard_id == hid, Pass.simulated.is_(False)))]
                h.broken = bool(rules.broken_road(ps, bool(h.broken))["broken"])
            result["new_sensor_hazards"] = _cluster_jolts(s, recv)
            s.add(Batch(batch_id=body.batch_id, device_id=body.device_id, received_ms=recv, result=json.dumps(result)))
        return result

    def _cluster_jolts(s: Session, recv: int) -> list[str]:
        """Free jolts (not attached to a hazard) from ≥3 different riders within 25 m → candidate broken-road spot."""
        rows = s.execute(select(Jolt.client_id, Jolt.device_id, Jolt.lat, Jolt.lon)
                         .where(Jolt.hazard_id.is_(None), Jolt.simulated.is_(False))).all()
        created, used = [], set()
        for r in rows:
            if r[0] in used:
                continue
            near = [x for x in rows if x[0] not in used and rules.haversine_m(r[2], r[3], x[2], x[3]) <= C.JOLT_CLUSTER_RADIUS_M]
            if len({x[1] for x in near}) >= C.BROKEN_MIN_RIDERS:
                lat = sum(x[2] for x in near) / len(near)
                lon = sum(x[3] for x in near) / len(near)
                hid = "sensor-" + r[0][:8]
                insert_ignore(s, Hazard(id=hid, name="Jolts from several riders", lat=lat, lon=lon, heading_deg=None,
                                        type="broken_road", safe_speed_kmh=25, source="sensor_jolts",
                                        known_dangerous=False, created_ms=recv, published_ms=recv, broken=False))
                ids = [x[0] for x in near]
                used.update(ids)
                s.execute(update(Jolt).where(Jolt.client_id.in_(ids)).values(hazard_id=hid))
                created.append(hid)
        return created

    # ------------------------------------------------------------ report card
    @app.get("/v1/report-card")
    def report_card(hazard_id: Optional[str] = Query(default=None, pattern=HAZARD_ID_RE),
                    include_simulated: bool = False):
        now = now_ms()
        with sm() as s:
            if hazard_id:
                h = s.get(Hazard, hazard_id)
                if h is None:
                    raise HTTPException(404, "unknown hazard")
                hs = [h]
            else:
                hs = list(s.scalars(select(Hazard)))
            trust = _trust_fn(s)
            out = []
            for h in hs:
                q = select(Pass.time_ms, Pass.approach_kmh, Pass.spot_kmh, Pass.safe_kmh, Pass.alerted).where(Pass.hazard_id == h.id)
                if not include_simulated:
                    q = q.where(Pass.simulated.is_(False))
                ps = [dict(time_ms=t, approach_kmh=a, spot_kmh=sp, safe_kmh=sf, alerted=bool(al)) for t, a, sp, sf, al in s.execute(q)]
                card = rules.grade_spot(h.published_ms, h.alert_changed_ms, ps)
                view = _hazard_view(s, h, now, trust)
                out.append(dict(hazard_id=h.id, name=h.name, type=h.type, safe_speed_kmh=h.safe_speed_kmh,
                                source=h.source, source_label=view["source_label"], label=view["label"],
                                votes_yes=view["votes_yes"], votes_no=view["votes_no"], **card))
        return {"spots": out, "include_simulated": include_simulated}

    # ------------------------------------------------------------ points
    def _points_for(s: Session, device_id: str) -> dict:
        reports = s.execute(select(Report.hazard_id, Report.type, Report.time_ms)
                            .where(Report.device_id == device_id, Report.simulated.is_(False))).all()
        now = now_ms()
        contribs = []
        for hid, typ, t in reports:
            others = rules.summarize_votes(_votes_for(s, hid, exclude_device=device_id), now)
            h = s.get(Hazard, hid)
            broken = {"broken": bool(h.broken)} if h else None
            contribs.append(dict(hazard_id=hid, epoch_day=t // rules.DAY_MS,
                                 status=rules.report_status(typ, others, broken), time_ms=t))
        res = rules.summarize_points(contribs)
        res["contributions"] = [{"hazard_id": c["hazard_id"], "status": c["status"]} for c in contribs]
        return res

    @app.get("/v1/points/{device_id}")
    def points(device_id: str):
        if not re.match(UUID_RE, device_id):
            raise HTTPException(422, "device_id must be a random UUID")
        with sm() as s:
            res = _points_for(s, device_id)
        res["device_id"] = device_id
        res["note"] = "Points are only for reports confirmed by other riders or sensors. No real redemption in this version."
        return res

    return app


def app_factory() -> FastAPI:
    """uvicorn --factory backend.main:app_factory  (used by the Docker image)."""
    return create_app()
