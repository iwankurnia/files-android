#!/bin/zsh
# Copies the Files test media onto a running emulator and has Android index it.
#
#   tools/test-media/seed-emulator.sh [-s emulator-5554]           # push test-media/out/* to /sdcard and scan
#   tools/test-media/seed-emulator.sh [-s emulator-5554] --remove  # delete exactly those files (and the big file) again
#
# Make the files first: python3 tools/test-media/make_files.py
# Also creates /sdcard/Movies/Disk image.img (520 MB of zeros) for the "Large files" rule.
set -euo pipefail
REPO="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$REPO/test-media/out"
ADB=("${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb")
if [[ "${1:-}" == "-s" ]]; then ADB+=(-s "$2"); shift 2; fi
[[ -d "$OUT" ]] || { echo "no test media in $OUT"; exit 1; }
"${ADB[@]}" get-state >/dev/null

cd "$OUT"
if [[ "${1:-}" == "--remove" ]]; then
    find . -type f | sed 's#^\./##' | while read -r f; do "${ADB[@]}" shell rm -f "\"/sdcard/$f\"" </dev/null; done
    find . -type d -empty | sed 's#^\./##' | while read -r d; do "${ADB[@]}" shell rmdir "\"/sdcard/$d\"" </dev/null || true; done
    "${ADB[@]}" shell rm -f "\"/sdcard/Movies/Disk image.img\"" </dev/null
else
    find . -type f | sed 's#^\./##' | while read -r f; do
        "${ADB[@]}" shell mkdir -p "\"/sdcard/$(dirname "$f")\"" </dev/null
        "${ADB[@]}" push -q -a "$f" "/sdcard/$f" </dev/null  # -a keeps file times
    done
    find . -type d -empty | sed 's#^\./##' | while read -r d; do "${ADB[@]}" shell mkdir -p "\"/sdcard/$d\"" </dev/null; done
    "${ADB[@]}" shell "dd if=/dev/zero of='/sdcard/Movies/Disk image.img' bs=1048576 count=520 2>/dev/null; touch -d 2026-07-01T10:00:00 '/sdcard/Movies/Disk image.img'" </dev/null
fi
# Ask MediaStore to rescan shared storage so the app sees the change at once.
"${ADB[@]}" shell content call --uri content://media/ --method scan_volume --arg external_primary >/dev/null
echo "done: $(find . -type f | wc -l | tr -d ' ') files ${1:+removed}"
