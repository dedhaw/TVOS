#!/bin/bash
# Shared helpers for the wallpaper scripts (source it; do not run it).
#
#   wp_adb_init                         ADB=(adb [-s serial]) from ADB_SERIAL / ANDROID_SERIAL
#   wp_tv_size                          prints the TV's current WIDTHxHEIGHT
#   wp_fit_still SRC OUT W H            cover-fit any image to a W x H JPEG (centre crop)
#   wp_fit_video SRC OUT W H            letterbox-crop + cover-fit a video to W x H H.264 MP4
#   wp_push_depth LOCAL_JPG REMOTE_JPG  build the clock depth mask and push it as REMOTE_JPG.depth
#                                       (or remove a stale one when the picture has no subject)
#
# Depth masks: tools/depth-mask.swift runs Apple Vision subject lifting on the Mac and writes a
# grey PNG (white = in front of the clock). Halo reads it from "<wallpaper>.jpg.depth" and also
# finds sky/land horizons itself, so a still without a mask still gets landscape depth.
# All adb/ffmpeg calls redirect stdin (AGENTS.md hard rule 7).

WP_ROOT="${WP_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)}"
WP_DIR=/sdcard/Android/data/com.halo.tvhome/files/wallpapers
WP_TOOL_CACHE="${HALO_TOOL_CACHE:-$HOME/.cache/halo-tools}"

wp_adb_init() {
    ADB=(adb)
    if [ -n "${ADB_SERIAL:-}" ]; then
        ADB+=(-s "$ADB_SERIAL")
    elif [ -n "${ANDROID_SERIAL:-}" ]; then
        ADB+=(-s "$ANDROID_SERIAL")
    fi
}

wp_tv_size() {
    "${ADB[@]}" shell -n wm size 2>/dev/null </dev/null | tr -d '\r' | grep -oE '[0-9]+x[0-9]+' | tail -1
}

wp_fit_still() {
    local src="$1" out="$2" w="$3" h="$4"
    local sw sh
    read -r sw sh < <(sips -g pixelWidth -g pixelHeight "$src" </dev/null | awk '/pixelWidth/{a=$2} /pixelHeight/{b=$2} END{print a+0, b+0}')
    if [ "${sw:-0}" -le 0 ] || [ "${sh:-0}" -le 0 ]; then
        echo "error: not an image sips can read: $src" >&2
        return 1
    fi
    # Cover: scale the side that leaves the other one at least as big as the screen.
    if [ $((sw * h)) -ge $((sh * w)) ]; then
        sips -s format jpeg -s formatOptions 88 --resampleHeight "$h" "$src" --out "$out" </dev/null >/dev/null
    else
        sips -s format jpeg -s formatOptions 88 --resampleWidth "$w" "$src" --out "$out" </dev/null >/dev/null
    fi
    sips -c "$h" "$w" "$out" </dev/null >/dev/null
}

wp_fit_video() {
    local src="$1" out="$2" w="$3" h="$4"
    command -v ffmpeg >/dev/null || { echo "error: ffmpeg is required for videos (brew install ffmpeg)" >&2; return 1; }
    local crop
    crop="$(python3 - "$src" <<'PY'
import subprocess, sys
video = sys.argv[1]
def out(*a):
    return subprocess.check_output(list(a), stdin=subprocess.DEVNULL).decode().strip()
w, h = map(int, out("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
                    "stream=width,height", "-of", "csv=p=0", video).split(",")[:2])
try:
    dur = float(out("ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", video))
except ValueError:
    dur = 0.0
raw = subprocess.check_output(["ffmpeg", "-nostdin", "-y", "-v", "error", "-ss", str(0.5 * dur), "-i", video,
                               "-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
                              stdin=subprocess.DEVNULL)
rows = [y for y in range(h) if len(raw) == w * h * 3 and sum(raw[y*w*3:(y+1)*w*3]) // (w * 3) > 8]
top, bottom = (min(rows), max(rows)) if rows else (0, h - 1)
print(f"crop={w}:{bottom - top + 1}:0:{top}")
PY
)" || crop=""
    local filter="scale=${w}:${h}:force_original_aspect_ratio=increase,crop=${w}:${h}"
    [ -n "$crop" ] && filter="${crop},${filter}"
    ffmpeg -nostdin -y -v error -i "$src" -an -c:v libx264 -profile:v high -level 4.1 -pix_fmt yuv420p \
        -vf "$filter" -movflags +faststart "$out" </dev/null
}

# Compiles tools/depth-mask.swift once (cached until the source changes). Prints the binary path,
# or nothing when there is no Swift toolchain (masks are then skipped).
wp_depth_tool() {
    local src="$WP_ROOT/tools/depth-mask.swift" bin="$WP_TOOL_CACHE/depth-mask"
    [ -f "$src" ] || return 0
    command -v swiftc >/dev/null || return 0
    if [ ! -x "$bin" ] || [ "$src" -nt "$bin" ]; then
        mkdir -p "$WP_TOOL_CACHE"
        swiftc -O -o "$bin" "$src" </dev/null >/dev/null 2>&1 || { echo "warning: could not build depth-mask tool" >&2; return 0; }
    fi
    echo "$bin"
}

wp_push_depth() {
    local local_jpg="$1" remote_jpg="$2" tool mask rc=0
    tool="$(wp_depth_tool)"
    if [ -z "$tool" ]; then
        echo "  depth: skipped (needs swiftc / Xcode command line tools)"
        return 0
    fi
    local tmpd
    tmpd="$(mktemp -d)"
    mask="$tmpd/mask.png"
    "$tool" "$local_jpg" "$mask" </dev/null 2>/dev/null && rc=0 || rc=$?
    if [ "$rc" -eq 0 ]; then
        "${ADB[@]}" push "$mask" "$remote_jpg.depth" </dev/null >/dev/null 2>&1 && echo "  depth: subject mask pushed"
    elif [ "$rc" -eq 3 ]; then
        "${ADB[@]}" shell -n "rm -f '$remote_jpg.depth'" </dev/null >/dev/null 2>&1 || true
        echo "  depth: no subject (horizon depth is found on the TV)"
    else
        echo "  depth: mask failed (exit $rc), skipped" >&2
    fi
    rm -rf "$tmpd"
}
