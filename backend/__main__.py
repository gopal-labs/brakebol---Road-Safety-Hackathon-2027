"""Run with:  python -m backend   (from the repository root)   or   ./backend/run.sh"""
import argparse

import uvicorn

from . import config as C
from .main import create_app


def main():
    ap = argparse.ArgumentParser(description="BrakeBol backend")
    ap.add_argument("--host", default="0.0.0.0", help="0.0.0.0 so a phone on the same Wi-Fi can reach it")
    ap.add_argument("--port", type=int, default=8000)
    ap.add_argument("--db", default=None, help="SQLAlchemy URL or SQLite file (default: $DATABASE_URL or backend/brakebol.db)")
    ap.add_argument("--seed-demo", action="store_true", help="load the clearly-labelled fallback demo hazards")
    a = ap.parse_args()
    uvicorn.run(create_app(a.db, C.DEMO_SEED_PATH if a.seed_demo else None), host=a.host, port=a.port)


if __name__ == "__main__":
    main()
