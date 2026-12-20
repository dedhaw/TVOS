#!/bin/bash
# Usage: ./set-wallpaper.sh [--subfolder FOLDER] <image> [more images...]
# Converts each image to a 1920px JPEG, copies it to the TV with its clock depth mask
# (see wallpaper-lib.sh) and makes the first one the background.
# For URLs, videos or other TV sizes use ./add-wallpaper.sh.
set -e
# shellcheck source=wallpaper-lib.sh
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/wallpaper-lib.sh"
wp_adb_init
BASE_DIR=/sdcard/Android/data/com.halo.tvhome/files/wallpapers
SUBFOLDER=""
ARGS=()
while [ $# -gt 0 ]; do
    case "$1" in
        --subfolder) SUBFOLDER="$2"; shift 2 ;;
        -h|--help)
            echo "Usage: $0 [--subfolder FOLDER] <image> [more images...]"
            exit 0
            ;;
        *) ARGS+=("$1"); shift ;;
    esac
done
DIR="$BASE_DIR"
[ -n "$SUBFOLDER" ] && DIR="$BASE_DIR/$SUBFOLDER"
TMP=$(mktemp -d)
adb shell mkdir -p "$DIR"
first=""
for src in "${ARGS[@]}"; do
    name="$(basename "${src%.*}").jpg"
    sips -s format jpeg -s formatOptions 85 --resampleWidth 1920 "$src" --out "$TMP/$name" >/dev/null
    h=$(sips -g pixelHeight "$TMP/$name" | awk '/pixelHeight/{print $2}')
    [ "$h" -gt 1080 ] && sips -c 1080 1920 "$TMP/$name" >/dev/null  # centre-crop square art to 16:9
    adb push "$TMP/$name" "$DIR/$name" </dev/null >/dev/null && echo "copied $name"
    wp_push_depth "$TMP/$name" "$DIR/$name"
    [ -z "$first" ] && first="$name"
done
rm -rf "$TMP"
# Quote for the TV's shell too, or the space in "Photo: x" splits the argument.
adb shell "am start -n com.halo.tvhome/.HomeActivity --es wallpaper 'Photo: $first'" >/dev/null
echo "background set to $first"
