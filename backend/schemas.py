"""Request validation (Pydantic v2). Every upload item carries a client-generated UUID so retries are safe."""
from __future__ import annotations

import time
from typing import Literal, Optional

from pydantic import BaseModel, Field, field_validator, model_validator

from . import config as C

UUID_RE = r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
HAZARD_ID_RE = r"^[A-Za-z0-9_.:-]{1,64}$"
OSM_HAZARD_ID_RE = r"^osm-[A-Za-z0-9_.:-]{1,60}$"
HazardType = Literal["sharp_curve", "speed_breaker", "pothole", "broken_road", "poor_lighting", "crossing"]
MIN_TIME_MS = 1_704_067_200_000  # 2024-01-01


def now_ms() -> int:
    return int(time.time() * 1000)


def _check_time(v: int) -> int:
    if v < MIN_TIME_MS or v > now_ms() + 86_400_000:
        raise ValueError("time_ms out of range")
    return v


class _Timed(BaseModel):
    time_ms: int

    @field_validator("time_ms")
    @classmethod
    def _t(cls, v: int) -> int:
        return _check_time(v)


class PassIn(_Timed):
    client_id: str = Field(pattern=UUID_RE)
    hazard_id: str = Field(pattern=HAZARD_ID_RE)
    approach_kmh: Optional[float] = Field(default=None, ge=0, le=200)
    spot_kmh: float = Field(ge=0, le=200)
    safe_kmh: float = Field(gt=0, le=120)
    alerted: bool
    alert_level: Optional[Literal["gentle", "warn", "strong"]] = None
    rain: bool = False
    fog: bool = False
    jolted: bool = False
    simulated: bool = False


class VoteIn(_Timed):
    client_id: str = Field(pattern=UUID_RE)
    hazard_id: str = Field(pattern=HAZARD_ID_RE)
    risky: bool
    reason: Optional[HazardType] = None
    simulated: bool = False


class JoltIn(_Timed):
    client_id: str = Field(pattern=UUID_RE)
    lat: float = Field(ge=-90, le=90)
    lon: float = Field(ge=-180, le=180)
    speed_kmh: float = Field(ge=10, le=200)  # jolts below 10 km/h are ignored on the phone
    magnitude: float = Field(ge=0, le=100)
    hazard_id: Optional[str] = Field(default=None, pattern=HAZARD_ID_RE)
    simulated: bool = False


class ReportIn(_Timed):
    client_id: str = Field(pattern=UUID_RE)
    hazard_id: str = Field(pattern=HAZARD_ID_RE)
    lat: float = Field(ge=-90, le=90)
    lon: float = Field(ge=-180, le=180)
    type: HazardType
    heading_deg: Optional[float] = Field(default=None, ge=0, lt=360)
    simulated: bool = False


class OsmHazardIn(BaseModel):
    """An OpenStreetMap-derived spot the phone passed. Registered so passes/votes for it can be graded.
    The ID is deterministic (OSM node/way IDs), so every phone derives the same ID for the same spot."""
    id: str = Field(pattern=OSM_HAZARD_ID_RE)
    name: str = Field(default="", max_length=160)
    lat: float = Field(ge=-90, le=90)
    lon: float = Field(ge=-180, le=180)
    heading_deg: Optional[float] = Field(default=None, ge=0, lt=360)
    type: HazardType
    safe_speed_kmh: float = Field(ge=5, le=80)
    known_dangerous: bool = False
    source: Literal["openstreetmap"] = "openstreetmap"


class UploadIn(BaseModel):
    device_id: str = Field(pattern=UUID_RE)
    batch_id: str = Field(pattern=UUID_RE)
    hazards: list[OsmHazardIn] = Field(default_factory=list, max_length=C.MAX_ITEMS_PER_LIST)
    passes: list[PassIn] = Field(default_factory=list, max_length=C.MAX_ITEMS_PER_LIST)
    votes: list[VoteIn] = Field(default_factory=list, max_length=C.MAX_ITEMS_PER_LIST)
    jolts: list[JoltIn] = Field(default_factory=list, max_length=C.MAX_ITEMS_PER_LIST)
    reports: list[ReportIn] = Field(default_factory=list, max_length=C.MAX_ITEMS_PER_LIST)


class BBox(BaseModel):
    min_lat: float = Field(ge=-90, le=90)
    min_lon: float = Field(ge=-180, le=180)
    max_lat: float = Field(ge=-90, le=90)
    max_lon: float = Field(ge=-180, le=180)

    @model_validator(mode="after")
    def _check(self):
        if self.min_lat >= self.max_lat or self.min_lon >= self.max_lon:
            raise ValueError("min must be below max")
        if self.max_lat - self.min_lat > C.MAX_BBOX_DEG or self.max_lon - self.min_lon > C.MAX_BBOX_DEG:
            raise ValueError(f"area too large (max {C.MAX_BBOX_DEG} degree per side)")
        return self
