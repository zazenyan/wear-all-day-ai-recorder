#!/usr/bin/env python3
"""
Lists pending recordings waiting in ~/WatchVoiceMemo/queue/ sorted chronologically,
including computed end_at and gap_from_prev_sec to assist continuous-conversation merging.
"""

import datetime
import json
import re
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

items.sort(key=lambda x: x.get("recorded_at", x.get("stem", "")))

prev_end_dt = None
for item in items:
    rec_str = item.get("recorded_at", "")
    dur_str = str(item.get("duration", "0s"))
    m = re.match(r"(\d+)", dur_str)
    dur_sec = int(m.group(1)) if m else 0
    item["duration_sec"] = dur_sec
    try:
        start_dt = datetime.datetime.strptime(rec_str, "%Y-%m-%d %H:%M:%S")
        end_dt = start_dt + datetime.timedelta(seconds=dur_sec)
        item["end_at"] = end_dt.strftime("%Y-%m-%d %H:%M:%S")
        if prev_end_dt is not None:
            gap = int((start_dt - prev_end_dt).total_seconds())
            item["gap_from_prev_sec"] = gap
        else:
            item["gap_from_prev_sec"] = None
        prev_end_dt = end_dt
    except Exception:
        item["end_at"] = ""
        item["gap_from_prev_sec"] = None

print(json.dumps({"count": len(items), "items": items}, ensure_ascii=False, indent=2))
