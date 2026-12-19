#!/usr/bin/env python3
"""
Marks a queued watch recording as processed after the Obsidian note is written,
cleans up the temporary .mp3 copy (preserving original .mp4 in ~/WatchVoiceMemo/audio/),
and sends a gentle Bark notification to iPhone SE3.

Usage:
  python3 ~/WatchVoiceMemo/bin/mark_done.py <stem> "<note_filename>" "<one_line_summary>"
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
        print("Usage: mark_done.py <stem> <note_filename> [summary]", file=sys.stderr)
        sys.exit(1)

    stem = sys.argv[1]
    note_name = sys.argv[2]
    summary = sys.argv[3] if len(sys.argv) > 3 else "新录音笔记已写入 Obsidian 日常录音"

    PROCESSED_DIR.mkdir(parents=True, exist_ok=True)
    meta_src = QUEUE_DIR / f"{stem}.json"
    mp3_src = QUEUE_DIR / f"{stem}.mp3"

    record = {"stem": stem}
    if meta_src.exists():
        try:
            record = json.loads(meta_src.read_text(encoding="utf-8"))
        except Exception:
            pass

    record["note_filename"] = note_name
    record["summary"] = summary
    record["processed_at"] = datetime.datetime.now().isoformat(timespec="seconds")

    done_dst = PROCESSED_DIR / f"{stem}.json"
    done_dst.write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")

    if meta_src.exists():
        meta_src.unlink()
    if mp3_src.exists():
        mp3_src.unlink()

    send_bark(f"声记：{note_name.replace('.md', '')}", summary)
    print(f"Marked done: {stem} -> {note_name}")


if __name__ == "__main__":
    main()
