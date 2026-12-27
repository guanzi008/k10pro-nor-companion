#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
app=ios/.build/Build/Products/Debug-iphonesimulator/K10ProCompanion.app
bundle=io.github.guanzi008.k10companion
directory="${RUNNER_TEMP:-$PWD/ios/.build}/iPhone-UI"
mkdir -p "$directory"
xcrun simctl list devices available -j > "$directory/devices.json"
udid=$(python3 - "$directory/devices.json" <<'PY'
import json,sys
devices=json.load(open(sys.argv[1]))['devices']
phones=[d for key in sorted(devices,key=lambda k: (not k.endswith("iOS-18-6"),k)) if 'iOS-' in key for d in devices[key] if 'iPhone' in d['name'] and d.get('isAvailable')]
print(next((d for d in phones if 'iPhone 16'==d['name']),phones[0])['udid'])
PY
)
echo "Testing $udid"
xcrun simctl boot "$udid" || true
trap 'xcrun simctl shutdown "$udid" || true' EXIT
xcrun simctl bootstatus "$udid" -b
xcrun simctl install "$udid" "$app"
data=$(xcrun simctl get_app_container "$udid" "$bundle" data)
xcrun simctl launch --terminate-running-process "$udid" "$bundle" --check-workbench
for _ in {1..120}; do
    [[ -f "$data/Documents/UI/result" ]] && break
    sleep 1
done
xcrun simctl io "$udid" screenshot "$directory/screen.png" || true
cp -R "$data/Documents/UI/." "$directory/"
cat "$directory/result"
test "$(cat "$directory/result")" = OK
