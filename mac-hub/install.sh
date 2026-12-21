#!/usr/bin/env bash
# One-click macOS installer for WatchMemo Mac Hub (launchd auto-start)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
BASE_DIR="$HOME/WatchVoiceMemo"
PLIST_DST="$HOME/Library/LaunchAgents/com.watchmemo.machub.plist"

mkdir -p "$BASE_DIR/bin" "$BASE_DIR/audio" "$BASE_DIR/merged" "$BASE_DIR/queue" "$BASE_DIR/processed" "$BASE_DIR/logs" "$HOME/Library/LaunchAgents"
cp "$SCRIPT_DIR/receiver.py" "$SCRIPT_DIR/list_queue.py" "$SCRIPT_DIR/merge_audio.py" "$SCRIPT_DIR/mark_done.py" "$SCRIPT_DIR/queue_gate.sh" "$BASE_DIR/bin/"
chmod +x "$BASE_DIR/bin/"*.py "$BASE_DIR/bin/"*.sh

cat > "$PLIST_DST" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>Label</key>
    <string>com.watchmemo.machub</string>
    <key>ProgramArguments</key>
    <array>
        <string>/usr/bin/python3</string>
        <string>${BASE_DIR}/bin/receiver.py</string>
    </array>
    <key>RunAtLoad</key>
    <true/>
    <key>KeepAlive</key>
    <true/>
    <key>StandardOutPath</key>
    <string>${BASE_DIR}/logs/receiver.stdout.log</string>
    <key>StandardErrorPath</key>
    <string>${BASE_DIR}/logs/receiver.stderr.log</string>
    <key>EnvironmentVariables</key>
    <dict>
        <key>PATH</key>
        <string>/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin</string>
    </dict>
</dict>
</plist>
EOF

UID_NUM="$(id -u)"
launchctl bootout "gui/${UID_NUM}" "$PLIST_DST" 2>/dev/null || true
launchctl bootstrap "gui/${UID_NUM}" "$PLIST_DST"

sleep 1
echo "==> Checking local Mac Hub health:"
curl -sS http://127.0.0.1:8765/health && echo ""
echo "==> Done! Your Mac is now advertising _watchmemo._tcp on LAN port 8765."
echo "    Optional: put your Bark URL into ${BASE_DIR}/bark_url.txt for iPhone completion alerts."
