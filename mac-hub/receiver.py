#!/usr/bin/env python3
"""
WatchMemo Mac Hub Receiver
- Broadcasts mDNS service `_watchmemo._tcp` on port 8765 via macOS `dns-sd`
- Receives .mp4 recordings over LAN Wi-Fi from OPPO Watch X
- Archives original .mp4 permanently in ~/WatchVoiceMemo/audio/ (double backup)
- Converts audio to lightweight .mp3 in ~/WatchVoiceMemo/queue/ for Antigravity multimodal transcription
- Quietly launches Antigravity in background (`open -ga Antigravity`) if not running when new audio arrives
"""

import atexit
import datetime
import json
import os
import re
import signal
import socket
import subprocess
import sys
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

BASE_DIR = Path.home() / "WatchVoiceMemo"
AUDIO_DIR = BASE_DIR / "audio"
QUEUE_DIR = BASE_DIR / "queue"
PROCESSED_DIR = BASE_DIR / "processed"
LOG_DIR = BASE_DIR / "logs"

HOST = "0.0.0.0"
PORT = int(os.environ.get("WATCHMEMO_PORT", "8765"))
FFMPEG_BIN = "/opt/homebrew/bin/ffmpeg"

dns_sd_proc = None


def log(msg: str) -> None:
    ts = datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    print(f"[{ts}] {msg}", flush=True)


def ensure_dirs() -> None:
    for d in (AUDIO_DIR, QUEUE_DIR, PROCESSED_DIR, LOG_DIR):
        d.mkdir(parents=True, exist_ok=True)


def sanitize_filename(name: str) -> str:
    base = os.path.basename(name or "").strip()
    if not base or not re.match(r"^[A-Za-z0-9._-]+\.mp4$", base):
        ts = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
        return f"{ts}_watch.mp4"
    return base


def start_mdns_advertisement() -> None:
    global dns_sd_proc
    try:
        dns_sd_proc = subprocess.Popen(
            ["/usr/bin/dns-sd", "-R", "WatchMemoMac", "_watchmemo._tcp", "local", str(PORT)],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        log(f"mDNS advertising _watchmemo._tcp on port {PORT} (pid={dns_sd_proc.pid})")
    except Exception as exc:
        log(f"Warning: failed to start dns-sd: {exc}")


def stop_mdns_advertisement() -> None:
    global dns_sd_proc
    if dns_sd_proc and dns_sd_proc.poll() is None:
        try:
            dns_sd_proc.terminate()
            dns_sd_proc.wait(timeout=2)
        except Exception:
            try:
                dns_sd_proc.kill()
            except Exception:
                pass
        dns_sd_proc = None


def ensure_antigravity_running() -> None:
    """Start Antigravity quietly in the background if it isn't already running."""
    try:
        res = subprocess.run(
            ["/usr/bin/pgrep", "-x", "Antigravity"],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        if res.returncode != 0:
            subprocess.Popen(
                ["/usr/bin/open", "-ga", "Antigravity"],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            log("Launched Antigravity quietly in background to process incoming recording")
    except Exception as exc:
        log(f"Note: could not check/launch Antigravity: {exc}")


def enqueue_for_agent(mp4_path: Path, modified_ms: int) -> None:
    stem = mp4_path.stem
    done_marker = PROCESSED_DIR / f"{stem}.json"
    if done_marker.exists():
        log(f"Skip already processed recording: {mp4_path.name}")
        return

    mp3_path = QUEUE_DIR / f"{stem}.mp3"
    tmp_mp3 = QUEUE_DIR / f".{stem}.tmp.mp3"
    ffmpeg = FFMPEG_BIN if os.path.exists(FFMPEG_BIN) else "ffmpeg"
    conv = subprocess.run(
        [ffmpeg, "-y", "-i", str(mp4_path), "-vn", "-ac", "1", "-ar", "16000", "-c:a", "libmp3lame", "-b:a", "64k", str(tmp_mp3)],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.PIPE,
        text=True,
    )
    if conv.returncode == 0 and tmp_mp3.exists():
        tmp_mp3.replace(mp3_path)
    else:
        log(f"Warning: ffmpeg conversion failed for {mp4_path.name}: {conv.stderr[-200:]}")
        if tmp_mp3.exists():
            tmp_mp3.unlink()
        mp3_path = mp4_path

    # Parse recording timestamp & duration from filename if present (yyyyMMdd_HHmmss_42s.mp4)
    recorded_at = datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    duration_label = "未知"
    m = re.match(r"^(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})(?:_M\d+)?_(\d+s)$", stem)
    if m:
        recorded_at = f"{m.group(1)}-{m.group(2)}-{m.group(3)} {m.group(4)}:{m.group(5)}:{m.group(6)}"
        duration_label = m.group(7)
    elif modified_ms > 0:
        recorded_at = datetime.datetime.fromtimestamp(modified_ms / 1000.0).strftime("%Y-%m-%d %H:%M:%S")

    meta = {
        "stem": stem,
        "original_mp4": str(mp4_path),
        "audio_for_agent": str(mp3_path),
        "size_bytes": mp4_path.stat().st_size,
        "recorded_at": recorded_at,
        "duration": duration_label,
        "received_at": datetime.datetime.now().isoformat(timespec="seconds"),
    }
    meta_path = QUEUE_DIR / f"{stem}.json"
    tmp_meta = QUEUE_DIR / f".{stem}.tmp.json"
    tmp_meta.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    tmp_meta.replace(meta_path)
    log(f"Queued for Antigravity agent: {meta_path.name} ({duration_label})")
    ensure_antigravity_running()


class WatchMemoHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt: str, *args) -> None:
        log(f"HTTP {self.client_address[0]} - {fmt % args}")

    def send_json(self, code: int, payload: dict) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/health":
            pending = len(list(QUEUE_DIR.glob("*.json")))
            self.send_json(200, {
                "ok": True,
                "service": "WatchMemoMac",
                "hostname": socket.gethostname(),
                "pending": pending,
            })
        else:
            self.send_json(404, {"ok": False, "error": "not_found"})

    def do_POST(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path != "/upload":
            self.send_json(404, {"ok": False, "error": "not_found"})
            return

        qs = urllib.parse.parse_qs(parsed.query)
        raw_name = qs.get("filename", [""])[0]
        filename = sanitize_filename(raw_name)
        content_len = int(self.headers.get("Content-Length", "0"))
        if content_len <= 0:
            self.send_json(400, {"ok": False, "error": "empty_body"})
            return

        modified_ms = 0
        try:
            modified_ms = int(self.headers.get("X-File-Modified", "0"))
        except ValueError:
            pass

        target_mp4 = AUDIO_DIR / filename
        tmp_mp4 = AUDIO_DIR / f".{filename}.uploading"
        remaining = content_len
        try:
            with open(tmp_mp4, "wb") as out:
                while remaining > 0:
                    chunk = self.rfile.read(min(65536, remaining))
                    if not chunk:
                        break
                    out.write(chunk)
                    remaining -= len(chunk)

            written = tmp_mp4.stat().st_size
            if written != content_len:
                tmp_mp4.unlink(missing_ok=True)
                self.send_json(400, {"ok": False, "error": "incomplete_upload", "written": written})
                return

            tmp_mp4.replace(target_mp4)
            log(f"Archived MP4 from watch: {target_mp4.name} ({written} bytes)")
            enqueue_for_agent(target_mp4, modified_ms)
            self.send_json(200, {"ok": True, "filename": target_mp4.name, "size": written})
        except Exception as exc:
            tmp_mp4.unlink(missing_ok=True)
            log(f"Upload error for {filename}: {exc}")
            self.send_json(500, {"ok": False, "error": str(exc)})


def main() -> None:
    ensure_dirs()
    start_mdns_advertisement()
    atexit.register(stop_mdns_advertisement)

    server = ThreadingHTTPServer((HOST, PORT), WatchMemoHandler)

    def handle_sig(signum, frame):
        log(f"Received signal {signum}, shutting down...")
        stop_mdns_advertisement()
        sys.exit(0)

    signal.signal(signal.SIGTERM, handle_sig)
    signal.signal(signal.SIGINT, handle_sig)

    log(f"WatchMemo Mac Hub listening on {HOST}:{PORT}")
    server.serve_forever()


if __name__ == "__main__":
    main()
