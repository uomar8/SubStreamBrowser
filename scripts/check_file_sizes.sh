#!/usr/bin/env bash
# AI-NOTE: Fails if a Kotlin file exceeds 600 lines (new files) or grows beyond its frozen baseline size.
# Baseline lines: "<path> <max_lines>". Lower a number when you shrink a file (never raise it — split instead).
cd "$(dirname "$0")/.."
LIMIT=600; BASE=scripts/file_size_baseline.txt; bad=0
while read -r n f; do
  max=$LIMIT; b=$(grep -F "$f " "$BASE" 2>/dev/null | awk '{print $2}'); [ -n "$b" ] && max=$b
  if [ "$n" -gt "$max" ]; then echo "TOO BIG: $f has $n lines (max $max) — split it into a new file"; bad=1; fi
done < <(find app/src/main -name '*.kt' -exec wc -l {} + | grep -v ' total$')
exit $bad
