#!/usr/bin/env bash
# Zero-LLM-cost pass-through gate for Antigravity watch-voice-memo automation.
# - Exits 0 immediately (without spawning any agent conversation) when ~/WatchVoiceMemo/queue/ has no ready files.
# - Debounces 15 seconds after the latest upload so multi-clip sync batches arrive together for continuous-conversation merging.
# - Prevents overlapping agent runs via a 15-minute stale-safe lockfile.
set -euo pipefail

BASE_DIR="$HOME/WatchVoiceMemo"
QUEUE_DIR="$BASE_DIR/queue"
LOCK_FILE="$BASE_DIR/.processing.lock"
DEBOUNCE_SEC=15
LOCK_TTL_SEC=900

if [ "${WATCHMEMO_FORCE_OPEN:-0}" != "1" ]; then
  if [ ! -d "$QUEUE_DIR" ]; then
    exit 0
  fi

  # Check if any non-hidden .json exists and wait 15s after newest file mtime for batch completion
  READY="$(/usr/bin/python3 - "$QUEUE_DIR" "$LOCK_FILE" "$DEBOUNCE_SEC" "$LOCK_TTL_SEC" <<'PY'
import os, sys, time
from pathlib import Path

qdir = Path(sys.argv[1])
lock = Path(sys.argv[2])
debounce = int(sys.argv[3])
ttl = int(sys.argv[4])
now = time.time()

files = [p for p in qdir.glob("*.json") if not p.name.startswith(".")]
if not files:
    if lock.exists():
        try: lock.unlink()
        except Exception: pass
    print("EMPTY")
    raise SystemExit(0)

if lock.exists() and (now - lock.stat().st_mtime) < ttl:
    print("LOCKED")
    raise SystemExit(0)

newest = max(p.stat().st_mtime for p in files)
if (now - newest) < debounce:
    print("DEBOUNCING")
    raise SystemExit(0)

lock.write_text(str(int(now)), encoding="utf-8")
print("READY")
PY
)"

  if [ "$READY" != "READY" ]; then
    exit 0
  fi
fi

exec "$@"
