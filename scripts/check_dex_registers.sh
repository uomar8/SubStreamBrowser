#!/usr/bin/env bash
# AI-NOTE: CI guard against ART `VerifyError` (a single method using > 255 Dalvik registers compiles fine
# but crashes at runtime — this broke the Player tab in v1.1.0). Fails if ANY method in the APK exceeds LIMIT.
# Usage: scripts/check_dex_registers.sh [apk] [limit]
set -euo pipefail
APK="${1:-app/build/outputs/apk/debug/app-debug.apk}"
LIMIT="${2:-220}"
DEXDUMP="${DEXDUMP:-/opt/android-sdk/build-tools/33.0.2/dexdump}"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
unzip -q -o "$APK" 'classes*.dex' -d "$TMP"
bad=0
for dex in "$TMP"/classes*.dex; do
  # Only check our own code (com.substream.*); libraries are out of our control.
  out=$("$DEXDUMP" -d "$dex" | awk -v lim="$LIMIT" '
    /Class descriptor/ { cls=$0 }
    /^ +name +:/ { name=$0 }
    /registers *:/ { if ($3+0 > lim && cls ~ /com\/substream/) print cls " " name " registers=" $3 }')
  if [ -n "$out" ]; then echo "$out"; bad=1; fi
done
if [ "$bad" = 1 ]; then echo "FAIL: methods above $LIMIT registers (split the composable!)"; exit 1; fi
echo "OK: no com.substream method above $LIMIT Dalvik registers"
