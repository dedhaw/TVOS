#!/bin/bash
# Re-fit every wallpaper on the TV so it fills the screen, on any TV size.
#
# Videos are letterbox-cropped (baked-in black bars are removed) and cover-scaled to the
# target resolution; stills are cover-scaled to the same and get a clock depth mask
# ("<still>.depth", see wallpaper-lib.sh) so the Clock home screen can tuck the time behind
# the subject. Run this after connecting to a new TV, whenever the TV's resolution changes,
# or after installing wallpapers some other way.
#
# Usage: ./fit-wallpapers.sh [--size WIDTHxHEIGHT] [--dry-run] [--no-depth]
#   --size WIDTHxHEIGHT   target resolution (default: the TV's current size via adb)
#   --dry-run             report what would be done without pushing anything
#   --no-depth            do not build or push clock depth masks
#   --stills              only stills (skip pulling every video)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"
# shellcheck source=wallpaper-lib.sh
source "$ROOT/wallpaper-lib.sh"

ADB=(adb)
if [ -n "${ADB_SERIAL:-}" ]; then
    ADB+=(-s "$ADB_SERIAL")
elif [ -n "${ANDROID_SERIAL:-}" ]; then
    ADB+=(-s "$ANDROID_SERIAL")
fi

SIZE=""
DRY_RUN=0
DEPTH=1
STILLS_ONLY=0
while [ $# -gt 0 ]; do
    case "$1" in
        --size) SIZE="$2"; shift 2 ;;
        --dry-run) DRY_RUN=1; shift ;;
        --no-depth) DEPTH=0; shift ;;
        --stills) STILLS_ONLY=1; shift ;;
        -h|--help)
            grep '^#' "$0" | sed 's/^# \{0,1\}//'
            exit 0
            ;;
        *)
            echo "error: unknown option: $1" >&2
            exit 1
            ;;
    esac
done

# Resolve the target size from the TV (override size, e.g. 1920x1080).
if [ -z "$SIZE" ]; then
    SIZE="$("${ADB[@]}" shell -n wm size 2>/dev/null | tr -d '\r' | grep -oE '[0-9]+x[0-9]+' | tail -1)"
fi
if [ -z "$SIZE" ]; then
    echo "error: could not resolve the TV size (pass --size WIDTHxHEIGHT)" >&2
    exit 1
fi
TARGET_W="${SIZE%x*}"
TARGET_H="${SIZE#*x}"
echo "target size: ${TARGET_W}x${TARGET_H}"

DIR=/sdcard/Android/data/com.halo.tvhome/files/wallpapers

TMP_DIR=$(mktemp -d)
trap 'rm -rf "$TMP_DIR"' EXIT

# Walk the wallpapers dir and its category subfolders.
list_files() {
    local dir="$1"
    "${ADB[@]}" shell "cd '$dir' && find . -maxdepth 1 -type f \( -iname '*.jpg' -o -iname '*.jpeg' -o -iname '*.png' -o -iname '*.webp' -o -iname '*.mp4' -o -iname '*.mov' \)" | sed "s|^\./||"
}

# ---- stills ------------------------------------------------------------------
# The listing is saved first: streaming it from a live `adb shell` while the loop runs more adb
# commands cut it short.
"${ADB[@]}" shell -n "cd '$DIR' && find . -maxdepth 2 -type f \( -iname '*.jpg' -o -iname '*.jpeg' -o -iname '*.png' -o -iname '*.webp' \) ! -path './art/*'" </dev/null \
    | tr -d '\r' | sed 's|^\./||' > "$TMP_DIR/stills.txt"
# The art subfolder is intentionally skipped: artworks are kept at high resolution
# (art mode decodes them at up to 1920px) and are never downsampled to fit.
while IFS= read -r rel <&3; do
    [ -z "$rel" ] && continue
    name="$(basename "$rel")"
    echo "still: $rel"
    if [ "$DRY_RUN" -eq 1 ]; then
        echo "  (dry-run) would cover-resize to ${TARGET_W}x${TARGET_H} and build its depth mask"
        continue
    fi
    "${ADB[@]}" pull "$DIR/$rel" "$TMP_DIR/src" </dev/null >/dev/null
    read -r src_w src_h < <(sips -g pixelWidth -g pixelHeight "$TMP_DIR/src" </dev/null | awk '/pixelWidth/{w=$2} /pixelHeight/{h=$2} END{print w+0, h+0}')
    if [ "$src_w" -eq "$TARGET_W" ] && [ "$src_h" -eq "$TARGET_H" ] && [[ "$rel" == *.jpg ]]; then
        echo "  already ${TARGET_W}x${TARGET_H}"
        [ "$DEPTH" -eq 1 ] && wp_push_depth "$TMP_DIR/src" "$DIR/$rel"
        continue
    fi
    sips -s format jpeg -s formatOptions 88 --resampleWidth "$TARGET_W" "$TMP_DIR/src" --out "$TMP_DIR/out.jpg" </dev/null >/dev/null
    h=$(sips -g pixelHeight "$TMP_DIR/out.jpg" | awk '/pixelHeight/{print $2}')
    if [ "$h" -gt "$TARGET_H" ]; then
        sips -c "$TARGET_H" "$TARGET_W" "$TMP_DIR/out.jpg" </dev/null >/dev/null
    fi
    "${ADB[@]}" push "$TMP_DIR/out.jpg" "$DIR/${rel%.*}.jpg" </dev/null >/dev/null && echo "  pushed ${rel%.*}.jpg"
    [ "$DEPTH" -eq 1 ] && wp_push_depth "$TMP_DIR/out.jpg" "$DIR/${rel%.*}.jpg"
done 3< "$TMP_DIR/stills.txt"

# ---- art: depth masks only ---------------------------------------------------------
# Artworks are never resized (see above), but they can still be home wallpapers: the mask tool
# crops its mask to the screen the same way the TV cover-fits the picture.
if [ "$DEPTH" -eq 1 ]; then
    "${ADB[@]}" shell -n "cd '$DIR' && find ./art -maxdepth 1 -type f \( -iname '*.jpg' -o -iname '*.jpeg' -o -iname '*.png' -o -iname '*.webp' \)" </dev/null 2>/dev/null \
        | tr -d '\r' | sed 's|^\./||' > "$TMP_DIR/art.txt"
    while IFS= read -r rel <&3; do
        [ -z "$rel" ] && continue
        echo "art: $rel"
        if [ "$DRY_RUN" -eq 1 ]; then
            echo "  (dry-run) would build its depth mask"
            continue
        fi
        "${ADB[@]}" pull "$DIR/$rel" "$TMP_DIR/src" </dev/null >/dev/null
        wp_push_depth "$TMP_DIR/src" "$DIR/$rel"
    done 3< "$TMP_DIR/art.txt"
fi

# ---- videos ------------------------------------------------------------------
if [ "$STILLS_ONLY" -eq 1 ]; then
    echo "done (stills only)"
    exit 0
fi
"${ADB[@]}" shell -n "cd '$DIR' && find . -maxdepth 2 -type f \( -iname '*.mp4' -o -iname '*.mov' \) ! -path './art/*'" </dev/null \
    | tr -d '\r' | sed 's|^\./||' > "$TMP_DIR/videos.txt"
while IFS= read -r rel <&3; do
    [ -z "$rel" ] && continue
    name="$(basename "$rel")"
    echo "video: $rel"
    if [ "$DRY_RUN" -eq 1 ]; then
        echo "  (dry-run) would letterbox-crop and cover-scale to ${TARGET_W}x${TARGET_H}"
        continue
    fi
    "${ADB[@]}" pull "$DIR/$rel" "$TMP_DIR/src.mp4" </dev/null >/dev/null
    read SRC_W SRC_H CROP_TOP CROP_H < <(python3 - "$TMP_DIR/src.mp4" << 'PY'
import subprocess, sys
video = sys.argv[1]
info = subprocess.check_output(
    ["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height", "-of", "csv=p=0", video],
    stdin=subprocess.DEVNULL,
).decode().strip()
w, h = map(int, info.split(","))
dur = float(subprocess.check_output(
    ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", video],
    stdin=subprocess.DEVNULL,
).decode().strip())
ts = 0.5 * dur
raw = subprocess.check_output(
    ["ffmpeg", "-nostdin", "-y", "-v", "error", "-i", video, "-ss", str(ts), "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
    stdin=subprocess.DEVNULL,
)
if len(raw) != w*h*3:
    print(f"{w} {h} 0 {h}")
    sys.exit(0)
rows = []
for y in range(h):
    row = raw[y*w*3:(y+1)*w*3]
    avg = sum(row) // (w * 3)
    rows.append((y, avg))
content = [y for y, a in rows if a > 8]
if not content:
    print(f"{w} {h} 0 {h}")
    sys.exit(0)
top, bottom = min(content), max(content)
print(f"{w} {h} {top} {bottom-top+1}")
PY
)
    if [ -z "$CROP_TOP" ] || [ -z "$CROP_H" ] || [ "$CROP_H" -lt 1 ]; then
        CROP_TOP=0
        CROP_H="$SRC_H"
    fi
    if [ "$SRC_W" -eq "$TARGET_W" ] && [ "$SRC_H" -eq "$TARGET_H" ] && [ "$CROP_TOP" -eq 0 ] && [ "$CROP_H" -eq "$SRC_H" ]; then
        echo "  already ${TARGET_W}x${TARGET_H} with no letterbox bars, skipping"
        continue
    fi
    FILTER="crop=${SRC_W}:${CROP_H}:0:${CROP_TOP},scale=${TARGET_W}:${TARGET_H}:force_original_aspect_ratio=increase,crop=${TARGET_W}:${TARGET_H}"
    ffmpeg -nostdin -y -v error -i "$TMP_DIR/src.mp4" -an -c:v libx264 -profile:v high -level 4.1 -pix_fmt yuv420p \
        -vf "$FILTER" -movflags +faststart "$TMP_DIR/out.mp4" </dev/null
    "${ADB[@]}" push "$TMP_DIR/out.mp4" "$DIR/$rel" </dev/null >/dev/null && echo "  pushed $rel"
done 3< "$TMP_DIR/videos.txt"

echo "done"
