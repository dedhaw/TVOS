#!/bin/bash
# Usage: ./set-video-wallpaper.sh [--no-transcode] [--subfolder FOLDER] <video.mov|mp4> [name]
# Transcodes a video to 1080p H.264 MP4, pushes it to the TV, and sets it as the live wallpaper.
set -euo pipefail

BASE_DIR=/sdcard/Android/data/com.halo.tvhome/files/wallpapers
NO_TRANSCODE=0
SUBFOLDER=""
ARGS=()

while [ $# -gt 0 ]; do
    case "$1" in
        --no-transcode) NO_TRANSCODE=1; shift ;;
        --subfolder) SUBFOLDER="$2"; shift 2 ;;
        -h|--help)
            echo "Usage: $0 [--no-transcode] [--subfolder FOLDER] <video.mov|mp4> [name]"
            exit 0
            ;;
        *) ARGS+=("$1"); shift ;;
    esac
done

if [ "${#ARGS[@]}" -lt 1 ] || [ "${#ARGS[@]}" -gt 2 ]; then
    echo "Usage: $0 [--no-transcode] [--subfolder FOLDER] <video.mov|mp4> [name]" >&2
    exit 1
fi

DIR="$BASE_DIR"
[ -n "$SUBFOLDER" ] && DIR="$BASE_DIR/$SUBFOLDER"

SRC="${ARGS[0]}"
if [ ! -f "$SRC" ]; then
    echo "error: file not found: $SRC" >&2
    exit 1
fi

NAME="${ARGS[1]:-$(basename "${SRC%.*}")}"
OUT="${NAME%.mp4}.mp4"

ADB=(adb)
if [ -n "${ADB_SERIAL:-}" ]; then
    ADB+=(-s "$ADB_SERIAL")
elif [ -n "${ANDROID_SERIAL:-}" ]; then
    ADB+=(-s "$ANDROID_SERIAL")
fi

TMP_DIR=$(mktemp -d)
trap 'rm -rf "$TMP_DIR"' EXIT
TMP="$TMP_DIR/$OUT"

if [ "$NO_TRANSCODE" -eq 1 ]; then
    case "$SRC" in
        *.mp4|*.MP4) PUSH_SRC="$SRC" ;;
        *)
            echo "error: --no-transcode requires an .mp4 input" >&2
            exit 1
            ;;
    esac
elif command -v ffmpeg >/dev/null 2>&1; then
    ffmpeg -y -i "$SRC" -an -c:v libx264 -profile:v high -level 4.1 -pix_fmt yuv420p \
        -vf "scale=1920:1080:force_original_aspect_ratio=increase,crop=1920:1080" \
        -movflags +faststart "$TMP"
    PUSH_SRC="$TMP"
elif command -v avconvert >/dev/null 2>&1; then
    avconvert --source "$SRC" --preset Preset1920x1080 --output "$TMP" --replace
    PUSH_SRC="$TMP"
else
    echo "error: neither ffmpeg nor avconvert found (or pass --no-transcode with an .mp4)" >&2
    exit 1
fi

"${ADB[@]}" shell mkdir -p "$DIR"
"${ADB[@]}" push "$PUSH_SRC" "$DIR/$OUT" >/dev/null && echo "copied $OUT"
# Quote for the TV's shell too, or the space in "Video: x" splits the argument.
"${ADB[@]}" shell "am start -n com.halo.tvhome/.HomeActivity --es wallpaper 'Video: $OUT'" >/dev/null
echo "video wallpaper set to $OUT"
