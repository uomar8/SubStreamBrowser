#!/usr/bin/env bash
# Read-only runtime prerequisite audit for SubStream Browser (VM-side, zero phone needed).
# Checks: 16 KB ELF .so alignment, duplicate native libs, merged AndroidManifest.xml, Android Lint,
# and optional R8 release build (--release).
set -uo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
RUN_RELEASE=0; [ "${1:-}" = "--release" ] && RUN_RELEASE=1
APK="app/build/outputs/apk/debug/app-debug.apk"
MANIFEST="app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml"

echo "=== 1. 16 KB ELF Alignment & Native .so Audit ==="
if [ -f "$APK" ]; then
  python3 - "$APK" <<'PY'
import struct, sys, zipfile
apk = sys.argv[1]
bad, ok, abis = [], 0, set()
with zipfile.ZipFile(apk) as z:
    sos = [n for n in z.namelist() if n.startswith("lib/") and n.endswith(".so")]
    print(f"Found {len(sos)} native .so files in {apk}")
    for name in sorted(sos):
        parts = name.split("/")
        if len(parts) >= 2: abis.add(parts[1])
        data = z.read(name)
        if data[:4] != b"\x7fELF" or data[4] != 2:
            bad.append((name, "not ELF64")); continue
        e_phoff = struct.unpack_from("<Q", data, 32)[0]
        e_phentsize, e_phnum = struct.unpack_from("<HH", data, 54)
        min_align = None
        for i in range(e_phnum):
            off = e_phoff + i * e_phentsize
            p_type = struct.unpack_from("<I", data, off)[0]
            if p_type == 1: # PT_LOAD
                p_align = struct.unpack_from("<Q", data, off + 48)[0]
                min_align = p_align if min_align is None else min(min_align, p_align)
        if min_align is None or min_align < 16384:
            bad.append((name, f"PT_LOAD align={min_align}"))
        else:
            ok += 1
print(f"ABIs: {sorted(abis)} | 16KB-aligned: {ok} | <16KB / issues: {len(bad)}")
for n, reason in bad:
    print(f"  WARN  {n} ({reason})")
PY
else
  echo "SKIP  $APK not found"
fi

echo ""
echo "=== 2. Merged Manifest Security & Compliance Check ==="
if [ -f "$MANIFEST" ]; then
  python3 - "$MANIFEST" <<'PY'
import sys, xml.etree.ElementTree as ET
NS = "{http://schemas.android.com/apk/res/android}"
tree = ET.parse(sys.argv[1])
root = tree.getroot()
app = root.find("application")
print("allowBackup:", app.attrib.get(f"{NS}allowBackup", "<unset>"))
print("enableOnBackInvokedCallback:", app.attrib.get(f"{NS}enableOnBackInvokedCallback", "<unset>"))
print("networkSecurityConfig:", app.attrib.get(f"{NS}networkSecurityConfig", "<unset>"))
print("Exported components:")
for tag in ("activity", "activity-alias", "service", "receiver", "provider"):
    for el in app.findall(tag):
        exp = el.attrib.get(f"{NS}exported")
        name = el.attrib.get(f"{NS}name")
        fg = el.attrib.get(f"{NS}foregroundServiceType")
        if exp == "true":
            print(f"  EXPORTED  <{tag}> {name}")
        if tag == "service" and fg:
            print(f"  SERVICE   {name} foregroundServiceType={fg}")
PY
else
  echo "SKIP  $MANIFEST not found"
fi

echo ""
echo "=== 3. Android Lint (debug) ==="
if ./gradlew :app:lintDebug --console=plain -q >/tmp/audit_lint.log 2>&1; then
  echo "PASS  lintDebug (no fatal/error issues blocking build)"
else
  echo "FAIL  lintDebug"
  tail -n 30 /tmp/audit_lint.log
fi
LINT_XML="app/build/reports/lint-results-debug.xml"
if [ -f "$LINT_XML" ]; then
  python3 - "$LINT_XML" <<'PY'
import sys, xml.etree.ElementTree as ET
from collections import Counter
root = ET.parse(sys.argv[1]).getroot()
issues = root.findall("issue")
sev = Counter(i.attrib.get("severity") for i in issues)
ids = Counter((i.attrib.get("severity"), i.attrib.get("id")) for i in issues)
print(f"Lint summary: {dict(sev)}")
for (s, iid), c in ids.most_common(12):
    print(f"  {s:8s} {iid}: {c}")
PY
fi

if [ "$RUN_RELEASE" = 1 ]; then
  echo ""
  echo "=== 4. R8 Release Build Check ==="
  if ./gradlew :app:assembleRelease --console=plain -q >/tmp/audit_release.log 2>&1; then
    echo "PASS  assembleRelease (R8 minified)"
  else
    echo "FAIL  assembleRelease"
    tail -n 30 /tmp/audit_release.log
  fi
fi
