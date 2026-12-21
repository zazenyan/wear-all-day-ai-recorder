#!/usr/bin/env python3
"""
Marks one or more queued watch recordings as processed after the Obsidian note is written,
cleans up temporary .mp3/.json from ~/WatchVoiceMemo/queue/ (keeping original .mp4 in audio/ and merged/),
releases the gate lockfile if the queue is now empty, and sends a gentle Bark notification.

Usage:
  python3 ~/WatchVoiceMemo/bin/mark_done.py "<note_filename>" "<one_line_summary>" <stem1> [stem2 ...]
  (Also supports legacy single-stem signature: mark_done.py <stem> "<note_filename>" "<summary>")
"""

import datetime
import json
import sys
import urllib.parse
import urllib.request
from pathlib import Path

BASE_DIR = Path.home() / "WatchVoiceMemo"
QUEUE_DIR = BASE_DIR / "queue"
PROCESSED_DIR = BASE_DIR / "processed"
LOCK_FILE = BASE_DIR / ".processing.lock"
BARK_CONFIG = BASE_DIR / "bark_url.txt"


def send_bark(title: str, body: str) -> None:
    if not BARK_CONFIG.exists():
        return
    base = BARK_CONFIG.read_text(encoding="utf-8").strip().rstrip("/")
    if not base or "YOUR_BARK_KEY" in base:
        return
    try:
        t = urllib.parse.quote(title, safe="")
        b = urllib.parse.quote(body[:120], safe="")
        url = f"{base}/{t}/{b}?group=%E6%89%8B%E8%A1%A8%E5%A3%B0%E8%AE%B0&level=timeSensitive&sound=minuet"
        req = urllib.request.Request(url, method="GET")
        with urllib.request.urlopen(req, timeout=6) as resp:
            resp.read()
    except Exception as exc:
        print(f"Bark notify skipped: {exc}", file=sys.stderr)


def main() -> None:
    if len(sys.argv) < 3:
        print("Usage: mark_done.py <note_filename> <summary> <stem1> [stem2 ...]", file=sys.stderr)
        sys.exit(1)

    # Support both new multi-stem format (arg1 ends with .md) and legacy format (arg2 ends with .md)
    if sys.argv[1].endswith(".md"):
        note_name = sys.argv[1]
        summary = sys.argv[2]
        stems = sys.argv[3:]
    else:
        stems = [sys.argv[1]]
        note_name = sys.argv[2]
        summary = sys.argv[3] if len(sys.argv) > 3 else "新录音笔记已写入 Obsidian 日常录音"

    if not stems:
        print("Error: at least one stem is required", file=sys.stderr)
        sys.exit(1)

    PROCESSED_DIR.mkdir(parents=True, exist_ok=True)
    now_iso = datetime.datetime.now().isoformat(timespec="seconds")

    for stem in stems:
        meta_src = QUEUE_DIR / f"{stem}.json"
        mp3_src = QUEUE_DIR / f"{stem}.mp3"

        record = {"stem": stem}
        if meta_src.exists():
            try:
                record = json.loads(meta_src.read_text(encoding="utf-8"))
            except Exception:
                pass

        record["note_filename"] = note_name
        record["merged_stems"] = stems
        record["summary"] = summary
        record["processed_at"] = now_iso

        done_dst = PROCESSED_DIR / f"{stem}.json"
        done_dst.write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")

        if meta_src.exists():
            meta_src.unlink()
        if mp3_src.exists():
            mp3_src.unlink()

    # Release processing lock once queue is empty
    remaining = [f for f in QUEUE_DIR.glob("*.json") if not f.name.startswith(".")]
    if not remaining and LOCK_FILE.exists():
        LOCK_FILE.unlink(missing_ok=True)

    send_bark(f"声记：{note_name.replace('.md', '')}", summary)
    print(f"Marked done ({len(stems)} clips): {stems} -> {note_name}")


if __name__ == "__main__":
    main()
