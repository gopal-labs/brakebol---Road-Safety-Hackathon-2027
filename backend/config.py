"""Backend settings and thresholds.

Rule thresholds mirror engine/src/main/kotlin/com/brakebol/engine/EngineConfig.kt (keep in sync).
Deployment settings come from environment variables so the same code runs locally (SQLite) and in Docker
(PostgreSQL via DATABASE_URL).
"""
import os
from pathlib import Path

APP_NAME = "BrakeBol API"
APP_VERSION = "2.0.0"
REPO_ROOT = Path(__file__).resolve().parent.parent

# ---------------------------------------------------------------- deployment
#: SQLAlchemy URL. Default: a SQLite file next to this package. Docker sets postgresql+psycopg://...
DATABASE_URL = os.environ.get("DATABASE_URL", f"sqlite:///{REPO_ROOT / 'backend' / 'brakebol.db'}")
#: Load the clearly-labelled demo hazards (fallback demo area) on start. Off unless asked for.
SEED_DEMO = os.environ.get("BRAKEBOL_SEED_DEMO", "0") == "1"
DEMO_SEED_PATH = REPO_ROOT / "data" / "demo" / "fallback_demo_hazards.json"

# ---------------------------------------------------------------- votes
MIN_VOTE_RIDERS = 5
RISKY_SHARE = 0.6
VOTE_HALF_LIFE_DAYS = 30.0

# ---------------------------------------------------------------- broken road / jolts
BROKEN_MIN_RIDERS = 3
BROKEN_MIN_PASS_SHARE = 0.5
BROKEN_REMOVE_SMOOTH_PASSES = 10
BROKEN_REMOVE_MIN_RIDERS = 3
JOLT_CLUSTER_RADIUS_M = 25.0

# ---------------------------------------------------------------- report card
MIN_ALERTED_PASSES = 5
SUCCESS_SHARE = 0.6

# ---------------------------------------------------------------- points
POINTS_PER_CONFIRMED = 10
DAILY_POINTS_CAP = 30
FREE_WRONG_REPORTS = 1
TRUST_PENALTY_PER_WRONG = 0.15
MIN_TRUST = 0.2
VERIFIED_MIN_CONFIRMED = 5
VERIFIED_MIN_TRUST = 0.8

# ---------------------------------------------------------------- API limits
MAX_ITEMS_PER_LIST = 500
MAX_BBOX_DEG = 1.0
UPLOADS_PER_MIN_PER_DEVICE = 30
REQUESTS_PER_MIN_PER_IP = 240
