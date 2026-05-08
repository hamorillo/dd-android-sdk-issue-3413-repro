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

# Helper: strip the logcat date/pid/level/tag prefix from each line so the
# inline output focuses on the diagnostic content. Falls back to the raw line
# if the prefix isn't recognised.
strip_logcat_prefix() {
    sed -E 's/^[0-9]{2}-[0-9]{2} [0-9:.]+ +[0-9]+ +[0-9]+ +[A-Z] +'"$LOG_TAG"': //'
}

echo
echo "=== [$TAG_NAME] RNG diagnostics across runs ==="
echo "(emitted from Application.attachBaseContext() and Application.onCreate(),"
echo " before the Datadog SDK is initialised — see RngDiagnostic.kt)"
for i in 1 2 3; do
    echo
    echo "--- run-$i ---"
    grep -E " RNG (attach|onCreate-pre-sdk) " "$OUT_DIR/run-$i.log" | strip_logcat_prefix \
        || echo "(no RNG lines)"
done

echo
echo "=== [$TAG_NAME] trace IDs across runs ==="
for i in 1 2 3; do
    echo
    echo "--- run-$i ---"
    # Show every full log line that contains a trace_id, preserving the
    # complete payload (name, trace_id_long, trace_id_hex, span_id,
    # wall_clock_ms, nano_time).
    grep -oE "name=[a-zA-Z0-9_-]+ trace_id_long=[0-9-]+ trace_id_hex=[0-9a-f]+ span_id=[0-9-]+ wall_clock_ms=[0-9]+ nano_time=[0-9]+" "$OUT_DIR/run-$i.log" \
        || echo "(no matches)"
done

echo
echo "=== [$TAG_NAME] Repetition check (trace_id_long) ==="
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

echo
echo "=== [$TAG_NAME] Repetition check (RNG self-tests) ==="
echo "(One row per diagnostic. 'unique=3' means the values differ across runs"
echo " — that's the healthy outcome. 'unique=1' means the values are identical"
echo " across cold launches — concerning unless it's the Random(42) positive"
echo " control row, where unique=1 is *expected*.)"
echo
# For each diagnostic that emits a comma-separated list of longs, compare the
# sets of values across runs. If any of these are constant across cold starts,
# the random source is compromised at that layer. We use fgrep (-F) so the
# parentheses in names like "Random()" don't get interpreted as regex.
check_rng_diagnostic() {
    local diag="$1"
    local should_be_deterministic="$2"   # 1 = positive control; 0 = expect variation
    local needle=" RNG attach $diag "
    local values
    values=$(grep -hF "$needle" "$OUT_DIR/run-"*.log \
        | awk -v key="$needle" '{
            i = index($0, key); if (i == 0) next;
            print substr($0, i + length(key));
        }' \
        | sed -E 's/^algorithm=[^ ]+ provider=[^ ]+ values=//' \
        | sort)
    if [ -z "$values" ]; then
        echo "$diag: (no data)"
        return
    fi
    local total unique
    total=$(echo "$values" | wc -l | tr -d ' ')
    unique=$(echo "$values" | sort -u | wc -l | tr -d ' ')
    if [ "$unique" -eq 1 ] && [ "$should_be_deterministic" = "1" ]; then
        echo "$diag: total=$total unique=$unique  (positive control — identical as expected)"
    elif [ "$unique" -eq 1 ]; then
        echo "$diag: total=$total unique=$unique  *** IDENTICAL ACROSS RUNS — DETERMINISTIC ***"
    elif [ "$should_be_deterministic" = "1" ]; then
        echo "$diag: total=$total unique=$unique  *** EXPECTED IDENTICAL BUT VARIES — Random class may be patched ***"
    else
        echo "$diag: total=$total unique=$unique  (varies across runs as expected)"
    fi
}
check_rng_diagnostic "TLR.nextLong"        0
check_rng_diagnostic "Random()"            0
check_rng_diagnostic "Random(42)"          1
check_rng_diagnostic "SecureRandom()"      0
check_rng_diagnostic "SecureRandom.strong" 0

echo
echo "=== [$TAG_NAME] Random(42) vs JDK reference ==="
# OpenJDK's Random(42L).nextLong() x 5 reference values. Any deviation from
# this means java.util.Random itself has been patched on the device.
JDK_REF="-5025562857975149833,-5843495416241995736,5694868678511409995,5111195811822994797,-6169532649852302182"
needle=" RNG attach Random(42) "
RUN1_R42=$(grep -hF "$needle" "$OUT_DIR/run-1.log" \
    | awk -v key="$needle" '{
        i = index($0, key); if (i == 0) next;
        print substr($0, i + length(key));
    }' \
    | head -1)
if [ -z "$RUN1_R42" ]; then
    echo "(could not extract Random(42) values from run-1)"
elif [ "$RUN1_R42" = "$JDK_REF" ]; then
    echo "Random(42) matches the JDK reference values — java.util.Random itself looks unpatched."
else
    echo "*** Random(42) DOES NOT match the JDK reference values ***"
    echo "  expected: $JDK_REF"
    echo "  observed: $RUN1_R42"
fi
