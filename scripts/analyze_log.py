#!/usr/bin/env python3
"""AI-NOTE: Summarizes an exported SubStream `substream_debug_report.txt` so an AI (or you) starts from facts
instead of reading thousands of lines. URLs are already redacted by the app; this script never prints raw URLs.

Usage: scripts/analyze_log.py path/to/substream_debug_report.txt [--events]
Log line format: `  [HH:MM:SS] TAG: message` (newest first). Sections: header, Videos, Subtitles, Logs, Last Crash.
"""
import re, sys, collections

LINE = re.compile(r"^\s*\[(\d\d:\d\d:\d\d)\]\s+([A-Z_0-9]+):\s*(.*)$")

def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    path, show_events = sys.argv[1], "--events" in sys.argv
    text = open(path, encoding="utf-8", errors="replace").read()
    lines = text.splitlines()
    events = []
    for l in lines:
        m = LINE.match(l)
        if m:
            events.append(m.groups())
    events.reverse()  # chronological (log is newest-first)
    tags = collections.Counter(t for _, t, _ in events)

    def grab(prefix):
        return next((l.strip() for l in lines if l.startswith(prefix)), None)

    print("=== SubStream log summary ===")
    for key in ("Page:", "Lifecycle:", "Video Telemetry:", "Stability:", "Decoders:", "Perf:", "Last Subtitle Load:"):
        v = grab(key)
        if v:
            print(v)
    vids = grab("Videos (")
    subs = grab("Subtitles (")
    print(f"{vids or 'Videos: ?'} | {subs or 'Subtitles: ?'}")

    if "=== Last Crash ===" in text:
        crash = text.split("=== Last Crash ===", 1)[1].strip().splitlines()
        first = next((c for c in crash if c.startswith(("java.", "kotlin.", "android.")) or "Exception" in c or "Error" in c), "")
        print(f"\nCRASH: {first[:200]}")
        print(f"  {crash[0] if crash else ''}")

    print(f"\nEvents: {len(events)}  by tag: " + ", ".join(f"{t}={n}" for t, n in tags.most_common()))
    if events:
        print(f"Time span: {events[0][0]} -> {events[-1][0]}")

    errs = [(ts, m) for ts, t, m in events if t.endswith("_ERR") or "ERROR" in t or "FAIL" in m.upper()]
    if errs:
        print(f"\nERRORS ({len(errs)}):")
        for ts, m in errs[:15]:
            print(f"  {ts} {m[:150]}")

    switches = [(ts, m) for ts, t, m in events if t in ("AUTO_FALLBACK", "PLAYER_LOAD")]
    loads = sum(1 for _, t, _ in events if t == "PLAYER_LOAD")
    fb = sum(1 for _, t, _ in events if t == "AUTO_FALLBACK")
    ready = sum(1 for _, t, _ in events if t == "PLAYER_READY")
    resumes = sum(1 for _, t, _ in events if t == "PLAYER_RESUME")
    print(f"\nPlayback: loads={loads} fallbacks={fb} ready_events={ready} resumes_after_stall_or_seek={resumes}")
    if ready > 3 * max(loads, 1):
        print("  WARN: many PLAYER_READY per load (old app <1.3.3 logs every resume as READY)")
    if resumes > 15:
        print("  WARN: many PLAYER_RESUME events -> heavy seeking or network stalls (check Rebuf= in Stability)")
    if fb:
        print("  Stream switches:")
        for ts, m in switches:
            if "FALLBACK" in m.upper() or m.lower().startswith("auto"):
                print(f"   {ts} {m[:120]}")

    rescans = [ts for ts, t, m in events if t == "GECKO" and "rescan" in m.lower()]
    if rescans:
        print(f"\nRescans: {len(rescans)} (at {', '.join(rescans[:6])})")

    ai_events = [(ts, t, m) for ts, t, m in events if t.startswith(("LLM_", "WHISPER_"))]
    if ai_events:
        print(f"\nOn-Device AI ({len(ai_events)} events):")
        for ts, t, m in ai_events[:15]:
            print(f"  {ts} {t}: {m[:150]}")

    if show_events:
        print("\n--- chronological events ---")
        for ts, t, m in events:
            print(f"{ts} {t}: {m[:160]}")

if __name__ == "__main__":
    main()
