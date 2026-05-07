#!/usr/bin/env bash
# Run the reproducer three times across cold launches, capture logcat, and write
# the logs to logs/<tag>/run-{1,2,3}.log.
#
# Usage:
#   ./run-three-launches.sh <tag> [device-serial]
#
# Requires the app already installed on the device.
set -euo pipefail

TAG_NAME="${1:?usage: $0 <tag> [device]}"
DEVICE="${2:-emulator-5554}"
ADB="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"
PKG="com.example.repro"
ACTIVITY="$PKG/.MainActivity"
LOG_TAG="TraceIDRepro"

OUT_DIR="logs/$TAG_NAME"
mkdir -p "$OUT_DIR"

for i in 1 2 3; do
    echo "=== [$TAG_NAME] Launch $i ==="
    "$ADB" -s "$DEVICE" shell am force-stop "$PKG"
    sleep 1
    "$ADB" -s "$DEVICE" logcat -c
    "$ADB" -s "$DEVICE" shell am start -W -n "$ACTIVITY" >/dev/null
    sleep 2
    "$ADB" -s "$DEVICE" logcat -d -s "$LOG_TAG:*" > "$OUT_DIR/run-$i.log"
    echo "Wrote $OUT_DIR/run-$i.log ($(wc -l < "$OUT_DIR/run-$i.log") lines)"
done

"$ADB" -s "$DEVICE" shell am force-stop "$PKG"

echo
echo "=== [$TAG_NAME] trace IDs across runs ==="
for i in 1 2 3; do
    echo "--- run-$i ---"
    # Show every full log line that contains a trace_id, preserving the
    # complete payload (name, trace_id_long, trace_id_hex, span_id,
    # wall_clock_ms, nano_time).
    grep -oE "name=[a-zA-Z0-9_-]+ trace_id_long=[0-9-]+ trace_id_hex=[0-9a-f]+ span_id=[0-9-]+ wall_clock_ms=[0-9]+ nano_time=[0-9]+" "$OUT_DIR/run-$i.log" \
        || echo "(no matches)"
done

echo
echo "=== [$TAG_NAME] Repetition check ==="
ALL=$(grep -hoE "trace_id_long=[0-9-]+" "$OUT_DIR/run-"*.log | sort)
TOTAL=$(echo "$ALL" | wc -l | tr -d ' ')
UNIQUE=$(echo "$ALL" | sort -u | wc -l | tr -d ' ')
echo "Total: $TOTAL, Unique: $UNIQUE"
if [ "$TOTAL" -ne "$UNIQUE" ]; then
    echo "*** REPETITION DETECTED ***"
    echo "$ALL" | sort | uniq -c | sort -rn | awk '$1>1'
else
    echo "(no repetitions across runs)"
fi
