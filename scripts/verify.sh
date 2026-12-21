#!/usr/bin/env bash
# Repeatable laptop-to-phone verification for Drainwise.
# Installs the debug APK, grants permissions over ADB, simulates a full 100% -> 0% discharge with
# `dumpsys battery`, then pulls the ledger database and checks the session split and range SOT.
#
# Everything the phone reports (serial, logs, database) is written to verification-output/, which is
# git-ignored. Do not commit it.
#
# Usage: scripts/verify.sh [seconds-per-step]   (default 20; SOT per range = steps × seconds)
set -euo pipefail

ADB="${ADB:-adb}"
PKG="${PKG:-app.drainwise.debug}"
APK="${APK:-app/build/outputs/apk/debug/app-debug.apk}"
STEP="${1:-20}"
OUT="verification-output"
mkdir -p "$OUT"
sh() { "$ADB" shell "$@"; }

echo "== Device"
"$ADB" get-state >/dev/null
for p in ro.product.manufacturer ro.product.model ro.build.version.release ro.build.version.sdk ro.vivo.os.build.display.id ro.vivo.product.release.name; do
  printf '%-28s %s\n' "$p" "$(sh getprop "$p" | tr -d '\r')"
done

echo "== Install $APK"
"$ADB" install -r "$APK" | tail -1
sh dumpsys package "$PKG" | grep -m2 -E "versionName|versionCode" | sed 's/^ */  /'

echo "== Grant (ADB only; on the phone these are Settings toggles)"
sh appops set --uid "$PKG" GET_USAGE_STATS allow  # plain form is a silent no-op on OriginOS
sh pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
sh dumpsys deviceidle whitelist +"$PKG" >/dev/null
sh cmd appops set "$PKG" RUN_ANY_IN_BACKGROUND allow

echo "== Launch and keep the screen on"
sh input keyevent KEYCODE_WAKEUP
sh svc power stayon true
sh am start -n "$PKG/app.drainwise.MainActivity" >/dev/null
sleep 4
"$ADB" logcat -c

echo "== Simulate: charge at 100%, unplug, drain 100 -> 0 (${STEP}s screen-on per step), plug in"
trap 'sh dumpsys battery reset; sh svc power stayon false' EXIT
sh dumpsys battery set ac 1
sh dumpsys battery set level 100
sleep 5
sh dumpsys battery unplug
sleep "$STEP"
for lvl in 90 80 75 70 50 20 10 1 0; do
  sh dumpsys battery set level "$lvl"
  echo "  level $lvl"
  sleep "$STEP"
done
sh dumpsys battery set ac 1
sleep 5
sh dumpsys battery reset
trap - EXIT
sh svc power stayon false

echo "== Logs"
"$ADB" logcat -d -s Drainwise:* > "$OUT/logcat-drainwise.txt" || true
grep -E "power (connected|disconnected)|monitor" "$OUT/logcat-drainwise.txt" | tail -5 || true
sh dumpsys batterystats --charged "$PKG" > "$OUT/batterystats-drainwise.txt" 2>/dev/null || true
echo "  batterystats for $PKG: $(wc -l < "$OUT/batterystats-drainwise.txt") lines saved"

echo "== Pull ledger"
for f in ledger.db ledger.db-wal ledger.db-shm; do
  "$ADB" exec-out run-as "$PKG" cat "databases/$f" > "$OUT/$f" 2>/dev/null || rm -f "$OUT/$f"
done
DB="$OUT/ledger.db"
q() { sqlite3 -header -column "$DB" "$1"; }

echo "-- last 3 sessions (strict split: charge | discharge | charge)"
q "SELECT id, kind, startLevel, endLevel, (endMillis-startMillis)/1000 AS secs, screenOnMs/1000 AS sot_s FROM sessions ORDER BY startMillis DESC LIMIT 3;"

D=$(sqlite3 "$DB" "SELECT id FROM sessions WHERE kind='DISCHARGE' AND endMillis IS NOT NULL ORDER BY startMillis DESC LIMIT 1;")
range() { # from to expected_steps
  sqlite3 "$DB" "SELECT '$1% -> $2%', (SELECT screenOnMs FROM samples WHERE sessionId=$D AND level<=$2 ORDER BY atMillis LIMIT 1)/1000 - (SELECT screenOnMs FROM samples WHERE sessionId=$D AND level<=$1 ORDER BY atMillis LIMIT 1)/1000, $3*$STEP;"
}
echo "-- range SOT in session $D: range | measured s | expected s (±3)"
range 80 70 2
range 80 20 4
range 100 80 2
range 100 1 8

echo "Done. Open the app's Ranges tab to see the same numbers. Raw output: $OUT/"
