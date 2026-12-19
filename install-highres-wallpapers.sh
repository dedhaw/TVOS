#!/bin/bash
# Download high-resolution NASA SVS assets and install them as Halo Home wallpapers.
#
# Animated aerials/videos are transcoded to 1080p H.264 by set-video-wallpaper.sh
# (Fire OS 7 / Android 9); stills are converted to 1920px JPEG by set-wallpaper.sh.
# Assets are cached in ~/.cache/halo-highres-wallpapers and never committed.
#
# Usage: ./install-highres-wallpapers.sh [--videos] [--stills]
#   --videos   install only the animated aerials
#   --stills   install only the stills
#   (default)  install both
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

CACHE="${HIGHRES_WALLPAPER_CACHE:-$HOME/.cache/halo-highres-wallpapers}"
DO_VIDEOS=1
DO_STILLS=1

for arg in "$@"; do
    case "$arg" in
        --videos) DO_STILLS=0 ;;
        --stills) DO_VIDEOS=0 ;;
        -h|--help)
            grep '^#' "$0" | sed 's/^# \{0,1\}//'
            exit 0
            ;;
        *)
            echo "error: unknown option: $arg" >&2
            exit 1
            ;;
    esac
done

mkdir -p "$CACHE"

# name|url|cache-file triples for the animated aerials (4K; transcoded to 1080p).
VIDEOS=(
    "Earthrise 4K|https://assets.science.nasa.gov/content/dam/science/cds/svs/a000000/a004100/a004129/earthrise_2160p30.mp4|Earthrise4K.mp4"
    "ISS Red Camera 4K|https://assets.science.nasa.gov/content/dam/science/cds/svs/a030000/a030600/a030623/iss_red_camera_2015_3840x1920.mp4|ISSRedCamera4K.mp4"
    "Earth at Night|https://assets.science.nasa.gov/content/dam/science/cds/svs/a000000/a000500/a000556/a000556.mp4|EarthAtNight.mp4"
    "ISS View of Earth 4K|https://assets.science.nasa.gov/content/dam/science/cds/svs/a030000/a030700/a030771/ISS_View_of_Planet_Earth_2160p.mp4|ISSViewOfEarth4K.mp4"
)

# Stills (2400px / 3840x1920 JPEG; set-wallpaper.sh converts to 1920px).
STILLS=(
    "Earthrise|https://assets.science.nasa.gov/content/dam/science/cds/svs/a000000/a004100/a004129/earthrise-2400.jpg|Earthrise.jpg"
    "ISS Red Camera|https://assets.science.nasa.gov/content/dam/science/cds/svs/a030000/a030600/a030623/iss_red_camera_2015_print.jpg|ISSRedCamera.jpg"
)

ADB=(adb)
if [ -n "${ADB_SERIAL:-}" ]; then
    ADB+=(-s "$ADB_SERIAL")
elif [ -n "${ANDROID_SERIAL:-}" ]; then
    ADB+=(-s "$ANDROID_SERIAL")
fi

if [ "$DO_VIDEOS" -eq 1 ]; then
    for entry in "${VIDEOS[@]}"; do
        name="${entry%%|*}"
        rest="${entry#*|}"
        url="${rest%%|*}"
        file="$CACHE/${rest#*|}"
        if [ ! -f "$file" ]; then
            echo "downloading $name..."
            curl -fSL -A "TVOS-wallpaper-installer/1.0" -o "$file" "$url"
        fi
        echo "installing animated wallpaper: $name"
        ./set-video-wallpaper.sh --subfolder space "$file" "$name"
    done
fi

if [ "$DO_STILLS" -eq 1 ]; then
    stills=()
    for entry in "${STILLS[@]}"; do
        name="${entry%%|*}"
        rest="${entry#*|}"
        url="${rest%%|*}"
        file="$CACHE/${rest#*|}"
        if [ ! -f "$file" ]; then
            echo "downloading $name..."
            curl -fSL -A "TVOS-wallpaper-installer/1.0" -o "$file" "$url"
        fi
        stills+=("$file")
    done
    if [ "${#stills[@]}" -gt 0 ]; then
        echo "installing ${#stills[@]} still wallpaper(s)..."
        ./set-wallpaper.sh --subfolder space "${stills[@]}"
    fi
fi

# The last animated wallpaper installed is the background; leave it selected.
if [ "$DO_VIDEOS" -eq 1 ]; then
    last_name="${VIDEOS[$((${#VIDEOS[@]} - 1))]%%|*}"
    echo "setting background to: $last_name"
    "${ADB[@]}" shell "am start -n com.halo.tvhome/.HomeActivity --es wallpaper 'Video: ${last_name}.mp4'" >/dev/null
fi

echo "done"
