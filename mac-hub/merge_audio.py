#!/usr/bin/env python3
"""
Losslessly stitches multiple continuous .mp4 clips from ~/WatchVoiceMemo/audio/
into a single merged .mp4 file in ~/WatchVoiceMemo/merged/ while keeping raw clips intact.

Usage:
  python3 ~/WatchVoiceMemo/bin/merge_audio.py <merged_stem> <stem1> <stem2> [stem3 ...]
"""

import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

BASE_DIR = Path.home() / "WatchVoiceMemo"
AUDIO_DIR = BASE_DIR / "audio"
MERGED_DIR = BASE_DIR / "merged"
FFMPEG_BIN = "/opt/homebrew/bin/ffmpeg"


def main() -> None:
    if len(sys.argv) < 4:
        print("Usage: merge_audio.py <merged_stem> <stem1> <stem2> [stem3 ...]", file=sys.stderr)
        sys.exit(1)

    raw_out = re.sub(r"[^A-Za-z0-9_\-\u4e00-\u9fff]+", "_", sys.argv[1]).strip("_")
    stems = sys.argv[2:]
    MERGED_DIR.mkdir(parents=True, exist_ok=True)

    inputs = []
    for s in stems:
        p = AUDIO_DIR / f"{s}.mp4"
        if not p.exists():
            print(json.dumps({"ok": False, "error": f"missing {p}"}, ensure_ascii=False))
            sys.exit(1)
        inputs.append(p)

    out_mp4 = MERGED_DIR / f"{raw_out}.mp4"
    tmp_mp4 = MERGED_DIR / f".{raw_out}.tmp.mp4"
    ffmpeg = FFMPEG_BIN if os.path.exists(FFMPEG_BIN) else "ffmpeg"

    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8") as lf:
        list_path = lf.name
        for p in inputs:
            safe = str(p).replace("'", "'\\''")
            lf.write(f"file '{safe}'\n")

    try:
        res = subprocess.run(
            [ffmpeg, "-y", "-f", "concat", "-safe", "0", "-i", list_path, "-c", "copy", str(tmp_mp4)],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.PIPE,
            text=True,
        )
        if res.returncode != 0 or not tmp_mp4.exists():
            # Fallback to re-encode AAC if stream parameters ever differ
            res = subprocess.run(
                [ffmpeg, "-y", "-f", "concat", "-safe", "0", "-i", list_path, "-c:a", "aac", "-b:a", "24k", str(tmp_mp4)],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.PIPE,
                text=True,
            )
        if res.returncode != 0 or not tmp_mp4.exists():
            print(json.dumps({"ok": False, "error": res.stderr[-300:]}, ensure_ascii=False))
            sys.exit(1)

        tmp_mp4.replace(out_mp4)
        print(json.dumps({
            "ok": True,
            "merged_mp4": str(out_mp4),
            "clips": len(inputs),
            "size_bytes": out_mp4.stat().st_size,
        }, ensure_ascii=False))
    finally:
        if os.path.exists(list_path):
            os.unlink(list_path)
        if tmp_mp4.exists():
            tmp_mp4.unlink(missing_ok=True)


if __name__ == "__main__":
    main()
