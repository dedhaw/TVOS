#!/bin/bash
# Install Apple's animated aerials and still wallpapers to the TV.
#
# Apple media is not committed to this repository (see docs/WALLPAPER_SOURCES.md).
# This script downloads the animated aerials and converts the stills locally, then
# pushes them to Android/data/com.halo.tvhome/files/wallpapers/ on the TV via the
# existing set-video-wallpaper.sh / set-wallpaper.sh helpers (personal use).
#
# Usage: ./install-apple-wallpapers.sh [--videos] [--stills]
#   --videos   install only the animated aerials
#   --stills   install only the still wallpapers
#   (default)  install both
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

CACHE="${APPLE_WALLPAPER_CACHE:-$HOME/.cache/halo-apple-wallpapers}"
DESKTOP_PICTURES="/System/Library/Desktop Pictures"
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

# name|url|cache-file triples for the animated aerials (4K .mov; set-video-wallpaper.sh
# transcodes each to 1080p H.264 for Fire OS 7 / Android 9).
VIDEOS=(
    "Mac Blue|https://sylvan.apple.com/itunes-assets/Aerials116/v4/cb/5b/50/cb5b5035-6701-619f-9065-3d7d0e5fbef4/Blue_Comp_2x_Crop_v0041_4xFRC_sdr_4k_rate10000_240p_t3524_grover74_tsa.mov|MacBlue.mov"
    "Tahoe Day|https://sylvan.apple.com/itunes-assets/Aerials116/v4/cb/5b/50/cb5b5035-6701-619f-9065-3d7d0e5fbef4/LIGHT02_20250613_V2_sdr_4k_rate12000_240p_t2160_grover74_tsa_MTE-Modified.mov|TahoeDay.mov"
    "California to Vegas|https://sylvan.apple.com/itunes-assets/Aerials116/v4/cb/5b/50/cb5b5035-6701-619f-9065-3d7d0e5fbef4/comp_GMT306_139NC_139J_3066_CALI_TO_VEGAS_v08_SDR_PS_20180824_FRC_sdr_4k_qp24_240p_t2160_tsa.mov|CaliforniaToVegas.mov"
    "Hawaii|https://sylvan.apple.com/itunes-assets/Aerials116/v4/cb/5b/50/cb5b5035-6701-619f-9065-3d7d0e5fbef4/comp_H004_C009_PS_v01_SDR_PS_20180925_FRC240fps_sdr_4k_qp19_240p_t2160_tsa.mov|Hawaii.mov"
    "Africa Night|https://sylvan.apple.com/itunes-assets/Aerials116/v4/cb/5b/50/cb5b5035-6701-619f-9065-3d7d0e5fbef4/comp_GMT312_162NC_139M_1041_AFRICA_NIGHT_v14_SDR_FINAL_20180706_FRC240fps_sdr_4k_qp23_240p_t2160_tsa.mov|AfricaNight.mov"
)

# Apple stills from /System/Library/Desktop Pictures (converted to 1920px JPEG).
STILLS=(
    "iMac Blue"
    "iMac Green"
    "iMac Orange"
    "iMac Pink"
    "iMac Purple"
    "iMac Silver"
    "iMac Yellow"
    "Mac Yellow"
    "Sonoma"
    "Radial Sky Blue"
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
            curl -fSL -o "$file" "$url"
        fi
        echo "installing animated wallpaper: $name"
        ./set-video-wallpaper.sh "$file" "$name"
    done
fi

if [ "$DO_STILLS" -eq 1 ]; then
    tmp=$(mktemp -d)
    trap 'rm -rf "$tmp"' EXIT
    stills=()
    for name in "${STILLS[@]}"; do
        src="$DESKTOP_PICTURES/$name.heic"
        if [ ! -f "$src" ]; then
            echo "skipping $name (not found: $src)" >&2
            continue
        fi
        out="$tmp/${name// /}.jpg"
        sips -s format jpeg -s formatOptions 85 --resampleWidth 1920 "$src" --out "$out" >/dev/null
        stills+=("$out")
    done
    if [ "${#stills[@]}" -gt 0 ]; then
        echo "installing ${#stills[@]} still wallpaper(s)..."
        ./set-wallpaper.sh "${stills[@]}"
    else
        echo "error: no stills were available to install" >&2
        exit 1
    fi
fi

# The last animated wallpaper installed is the background; leave it selected.
if [ "$DO_VIDEOS" -eq 1 ]; then
    last_name="${VIDEOS[$((${#VIDEOS[@]} - 1))]%%|*}"
    echo "setting background to: $last_name"
    "${ADB[@]}" shell "am start -n com.halo.tvhome/.HomeActivity --es wallpaper 'Video: ${last_name}.mp4'" >/dev/null
fi

echo "done"
