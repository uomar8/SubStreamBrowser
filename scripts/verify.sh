#!/usr/bin/env bash
# AI-NOTE: ONE command to prove a change is safe. Run before saying "done" and before uploading an APK.
#   scripts/verify.sh          -> JS check, compile (warnings = errors), unit tests, APK build, dex register guard
#   scripts/verify.sh --quick  -> skip APK build + dex guard (compile + tests only)
# Exit code 0 = all PASS. Any FAIL stops with a non-zero exit code.
set -uo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
QUICK=0; [ "${1:-}" = "--quick" ] && QUICK=1
fail=0
step() { # name, command...
  local name="$1"; shift
  if "$@" >/tmp/verify_step.log 2>&1; then echo "PASS  $name"; else echo "FAIL  $name"; tail -25 /tmp/verify_step.log; fail=1; fi
}
EXT=app/src/main/assets/extensions/media_extractor
step "JS syntax (url_utils.js)"    node --check "$EXT/url_utils.js"
step "JS syntax (dedupe_store.js)" node --check "$EXT/dedupe_store.js"
step "JS syntax (manifest_parser.js)" node --check "$EXT/manifest_parser.js"
step "JS syntax (background.js)"   node --check "$EXT/background.js"
step "JS syntax (content.js)"      node --check "$EXT/content.js"
# AI-NOTE: lightweight size guard (detekt is not used: it lags behind Kotlin 2.3). New files must stay < 600 lines.
# Existing big files are frozen in scripts/file_size_baseline.txt — they may shrink but must not grow.
step "File size guard"            scripts/check_file_sizes.sh
step "Kotlin compile (warnings are errors)" ./gradlew compileDebugKotlin --console=plain -q
step "Unit tests (incl. architecture boundaries)" ./gradlew testDebugUnitTest --console=plain -q
step "Instrumented test compiles"  ./gradlew compileDebugAndroidTestKotlin --console=plain -q
if [ "$QUICK" = 0 ]; then
  step "Assemble debug APK"      ./gradlew assembleDebug --console=plain -q
  step "Dex register guard (<=220)" scripts/check_dex_registers.sh
fi
if [ "$fail" = 0 ]; then echo "=== VERIFY: ALL PASS ==="; else echo "=== VERIFY: FAILED ==="; fi
exit $fail
