#!/bin/bash
# Download high-resolution nature scenes (public domain, Wikimedia Commons) into a
# local cache and push them to the TV's wallpaper collection
# (Android/data/com.halo.tvhome/files/wallpapers/).
#
# Sources are 3840px+ so they downsample cleanly to the TV's 1920x1080. Media is never
# committed to this repository.
#
# Usage: ./install-nature-wallpapers.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

CACHE="${NATURE_WALLPAPER_CACHE:-$HOME/.cache/halo-nature-wallpapers}"
DIR=/sdcard/Android/data/com.halo.tvhome/files/wallpapers/nature

# name|url triples (public domain).
NATURE=(
    "Northern Lights - Mývatn, Iceland|https://thumb.wikimedia.org/wikipedia/commons/thumb/9/99/039_Northern_lights_over_M%C3%BDvatn_%28Iceland%29_Photo_by_Giles_Laurent.jpg/3840px-039_Northern_lights_over_M%C3%BDvatn_%28Iceland%29_Photo_by_Giles_Laurent.jpg"
    "Half Dome - Yosemite|https://thumb.wikimedia.org/wikipedia/commons/thumb/6/63/Half_Dome_with_Eastern_Yosemite_Valley.jpg/3840px-Half_Dome_with_Eastern_Yosemite_Valley.jpg"
    "Glacier Point - Yosemite Valley|https://thumb.wikimedia.org/wikipedia/commons/thumb/0/0f/Panoramic_Overview_from_Glacier_Point_over_Yosemite_Valley_2013_Alternative.jpg/3840px-Panoramic_Overview_from_Glacier_Point_over_Yosemite_Valley_2013_Alternative.jpg"
    "Tunnel View - Yosemite Valley|https://thumb.wikimedia.org/wikipedia/commons/thumb/1/13/Tunnel_View%2C_Yosemite_Valley%2C_Yosemite_NP_-_Diliff.jpg/3840px-Tunnel_View%2C_Yosemite_Valley%2C_Yosemite_NP_-_Diliff.jpg"
    "Valley View - Yosemite|https://thumb.wikimedia.org/wikipedia/commons/thumb/f/f0/Valley_View_Yosemite_August_2013_002.jpg/3840px-Valley_View_Yosemite_August_2013_002.jpg"
)

ADB=(adb)
if [ -n "${ADB_SERIAL:-}" ]; then
    ADB+=(-s "$ADB_SERIAL")
elif [ -n "${ANDROID_SERIAL:-}" ]; then
    ADB+=(-s "$ANDROID_SERIAL")
fi

mkdir -p "$CACHE"

"${ADB[@]}" shell mkdir -p "$DIR"

for entry in "${NATURE[@]}"; do
    name="${entry%%|*}"
    url="${entry#*|}"
    file="$CACHE/${name}.jpg"
    if [ ! -f "$file" ]; then
        echo "downloading $name..."
        curl -fSL -A "TVOS-wallpaper-installer/1.0" -o "$file" "$url"
    fi
    "${ADB[@]}" push "$file" "$DIR/${name}.jpg" >/dev/null && echo "pushed ${name}.jpg"
done

echo "done — ${#NATURE[@]} nature scenes in the wallpaper picker ($DIR)"
