#!/usr/bin/env bash
# AI-NOTE: Safe release helper. Usage: scripts/release.sh X.Y.Z "One-line changelog"
# Bumps versionName + versionCode, appends a ROADMAP stub, runs the FULL scripts/verify.sh, copies the APK as
# SubStreamBrowser-vX.Y.Z-debug.apk in $HOME and (with --upload) uploads it as a NEW Drive file (never overwrite old ones).
set -euo pipefail
cd "$(dirname "$0")/.."
VER="${1:?usage: release.sh X.Y.Z \"changelog\" [--upload]}"; MSG="${2:?changelog message required}"; UP="${3:-}"
[[ "$VER" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "version must look like 1.4.0"; exit 1; }
G=app/build.gradle.kts
CODE=$(grep -oP 'versionCode = \K[0-9]+' $G); NEW=$((CODE+1))
sed -i "s/versionCode = $CODE/versionCode = $NEW/; s/versionName = \"[^\"]*\"/versionName = \"$VER\"/" $G
python3 - "$VER" "$MSG" <<'PY'
import sys,re
ver,msg=sys.argv[1:3]; p='docs/ROADMAP.md'; s=open(p).read()
i=s.index('\n## Next Plan'); s=s[:i]+f'\n- **v{ver}** — {msg}\n'+s[i:]
open(p,'w').write(s)
PY
scripts/verify.sh
OUT="$HOME/SubStreamBrowser-v$VER-debug.apk"
cp app/build/outputs/apk/debug/app-debug.apk "$OUT"; ls -lh "$OUT"
if [ "$UP" = "--upload" ]; then gdrive mutate upload "$OUT"; else echo "Built only. Re-run with --upload to push to Drive."; fi
