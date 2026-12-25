"""Persistence: SQLAlchemy 2.0 ORM models. SQLite by default, PostgreSQL via DATABASE_URL.

Privacy: rows carry only a random device UUID – no names, phone numbers or accounts – and only data near
hazards (passes, votes), single jolt points and manual reports. Full routes are never stored.
"""
from __future__ import annotations

from typing import Optional

from sqlalchemy import (BigInteger, Boolean, Float, Index, String, Text, create_engine, event, select)
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import DeclarativeBase, Mapped, Session, mapped_column, sessionmaker


class Base(DeclarativeBase):
    pass


class Hazard(Base):
    __tablename__ = "hazards"
    id: Mapped[str] = mapped_column(String(64), primary_key=True)
    name: Mapped[str] = mapped_column(String(160), default="")
    lat: Mapped[float] = mapped_column(Float)
    lon: Mapped[float] = mapped_column(Float)
    heading_deg: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    type: Mapped[str] = mapped_column(String(32))
    safe_speed_kmh: Mapped[float] = mapped_column(Float)
    #: sample_demo | openstreetmap | rider_report (community) | sensor_jolts | official
    source: Mapped[str] = mapped_column(String(32))
    known_dangerous: Mapped[bool] = mapped_column(Boolean, default=False)
    created_ms: Mapped[int] = mapped_column(BigInteger)
    published_ms: Mapped[Optional[int]] = mapped_column(BigInteger, nullable=True)
    alert_changed_ms: Mapped[Optional[int]] = mapped_column(BigInteger, nullable=True)
    broken: Mapped[bool] = mapped_column(Boolean, default=False)
    reporter_device: Mapped[Optional[str]] = mapped_column(String(36), nullable=True)
    __table_args__ = (Index("hazards_latlon", "lat", "lon"),)


class Pass(Base):
    __tablename__ = "passes"
    client_id: Mapped[str] = mapped_column(String(36), primary_key=True)
    device_id: Mapped[str] = mapped_column(String(36), index=True)
    hazard_id: Mapped[str] = mapped_column(String(64), index=True)
    time_ms: Mapped[int] = mapped_column(BigInteger)
    approach_kmh: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    spot_kmh: Mapped[float] = mapped_column(Float)
    safe_kmh: Mapped[float] = mapped_column(Float)
    alerted: Mapped[bool] = mapped_column(Boolean)
    alert_level: Mapped[Optional[str]] = mapped_column(String(8), nullable=True)
    rain: Mapped[bool] = mapped_column(Boolean, default=False)
    fog: Mapped[bool] = mapped_column(Boolean, default=False)
    jolted: Mapped[bool] = mapped_column(Boolean, default=False)
    simulated: Mapped[bool] = mapped_column(Boolean, default=False)
    batch_id: Mapped[str] = mapped_column(String(36))
    received_ms: Mapped[int] = mapped_column(BigInteger)


class Vote(Base):
    __tablename__ = "votes"
    client_id: Mapped[str] = mapped_column(String(36), primary_key=True)
    device_id: Mapped[str] = mapped_column(String(36), index=True)
    hazard_id: Mapped[str] = mapped_column(String(64), index=True)
    risky: Mapped[bool] = mapped_column(Boolean)
    reason: Mapped[Optional[str]] = mapped_column(String(32), nullable=True)
    time_ms: Mapped[int] = mapped_column(BigInteger)
    simulated: Mapped[bool] = mapped_column(Boolean, default=False)
    batch_id: Mapped[str] = mapped_column(String(36))
    received_ms: Mapped[int] = mapped_column(BigInteger)


class Jolt(Base):
    __tablename__ = "jolts"
    client_id: Mapped[str] = mapped_column(String(36), primary_key=True)
    device_id: Mapped[str] = mapped_column(String(36), index=True)
    lat: Mapped[float] = mapped_column(Float)
    lon: Mapped[float] = mapped_column(Float)
    time_ms: Mapped[int] = mapped_column(BigInteger)
    speed_kmh: Mapped[float] = mapped_column(Float)
    magnitude: Mapped[float] = mapped_column(Float)
    hazard_id: Mapped[Optional[str]] = mapped_column(String(64), nullable=True, index=True)
    simulated: Mapped[bool] = mapped_column(Boolean, default=False)
    batch_id: Mapped[str] = mapped_column(String(36))
    received_ms: Mapped[int] = mapped_column(BigInteger)


class Report(Base):
    __tablename__ = "reports"
    client_id: Mapped[str] = mapped_column(String(36), primary_key=True)
    device_id: Mapped[str] = mapped_column(String(36), index=True)
    hazard_id: Mapped[str] = mapped_column(String(64), index=True)
    lat: Mapped[float] = mapped_column(Float)
    lon: Mapped[float] = mapped_column(Float)
    type: Mapped[str] = mapped_column(String(32))
    heading_deg: Mapped[Optional[float]] = mapped_column(Float, nullable=True)
    time_ms: Mapped[int] = mapped_column(BigInteger)
    simulated: Mapped[bool] = mapped_column(Boolean, default=False)
    batch_id: Mapped[str] = mapped_column(String(36))
    received_ms: Mapped[int] = mapped_column(BigInteger)


class Batch(Base):
    __tablename__ = "batches"
    batch_id: Mapped[str] = mapped_column(String(36), primary_key=True)
    device_id: Mapped[str] = mapped_column(String(36))
    received_ms: Mapped[int] = mapped_column(BigInteger)
    result: Mapped[str] = mapped_column(Text)


def normalize_url(url_or_path: str) -> str:
    """Accept a full SQLAlchemy URL or a bare SQLite file path (kept for the test-suite and the --db flag)."""
    return url_or_path if "://" in url_or_path else f"sqlite:///{url_or_path}"


def make_sessionmaker(url: str) -> sessionmaker[Session]:
    url = normalize_url(url)
    kw = {"connect_args": {"check_same_thread": False}} if url.startswith("sqlite") else {"pool_pre_ping": True}
    engine = create_engine(url, future=True, **kw)
    if url.startswith("sqlite"):
        @event.listens_for(engine, "connect")
        def _pragmas(dbapi_conn, _):  # WAL makes concurrent readers + one writer safe on SQLite
            cur = dbapi_conn.cursor()
            cur.execute("PRAGMA journal_mode=WAL")
            cur.execute("PRAGMA synchronous=NORMAL")
            cur.close()
    Base.metadata.create_all(engine)
    return sessionmaker(engine, expire_on_commit=False)


def insert_ignore(s: Session, obj: Base) -> bool:
    """Portable INSERT … ON CONFLICT DO NOTHING on the primary key. True when the row was new."""
    mapper = obj.__class__.__mapper__
    pk = tuple(getattr(obj, c.key) for c in mapper.primary_key)
    if s.get(obj.__class__, pk if len(pk) > 1 else pk[0]) is not None:
        return False
    try:
        with s.begin_nested():
            s.add(obj)
        return True
    except IntegrityError:  # a concurrent request inserted it first
        return False


def hazard_exists(s: Session, hazard_id: str) -> bool:
    return s.execute(select(Hazard.id).where(Hazard.id == hazard_id)).first() is not None
