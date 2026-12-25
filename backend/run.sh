#!/usr/bin/env sh
# One-command start:  ./backend/run.sh  [--seed-demo]   (installs requirements on first run, serves on :8000)
set -e
cd "$(dirname "$0")/.."
python3 -m pip install -q -r backend/requirements.txt
exec python3 -m backend "$@"
