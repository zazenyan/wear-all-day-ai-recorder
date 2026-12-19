#!/usr/bin/env python3
"""
Lists pending recordings waiting in ~/WatchVoiceMemo/queue/ as clean JSON.
"""

import json
from pathlib import Path

QUEUE_DIR = Path.home() / "WatchVoiceMemo" / "queue"
items = []
if QUEUE_DIR.exists():
    for meta_file in sorted(QUEUE_DIR.glob("*.json")):
        if meta_file.name.startswith("."):
            continue
        try:
            items.append(json.loads(meta_file.read_text(encoding="utf-8")))
        except Exception:
            pass

print(json.dumps({"count": len(items), "items": items}, ensure_ascii=False, indent=2))
