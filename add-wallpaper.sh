#!/bin/bash
# Add a wallpaper from a local file or a URL — image or video — ready for Halo Home.
#
# Stills are cover-fitted to the TV's resolution and get a clock depth mask (Apple Vision subject
# lifting, run here on the Mac) so the Clock home screen can tuck the time behind the subject.
# Videos are letterbox-cropped and cover-fitted to H.264; depth needs a still, so videos get none.
#
# Usage: ./add-wallpaper.sh [options] <file-or-url> [more files/urls...]
#   --category NAME   nature | aerial | space | modern | art (default: the top-level folder)
#   --name NAME       wallpaper name (single input only; default: from the file or URL)
#   --set             make it the current wallpaper
#   --size WxH        target size (default: the TV's current size)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=wallpaper-lib.sh
source "$ROOT/wallpaper-lib.sh"
wp_adb_init

CATEGORY=""
NAME=""
SET=0
SIZE=""
INPUTS=()
while [ $# -gt 0 ]; do
    case "$1" in
        --category) CATEGORY="$2"; shift 2 ;;
        --name) NAME="$2"; shift 2 ;;
        --set) SET=1; shift ;;
        --size) SIZE="$2"; shift 2 ;;
        -h|--help) grep '^#' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        -*) echo "error: unknown option: $1" >&2; exit 1 ;;
        *) INPUTS+=("$1"); shift ;;
    esac
done
if [ "${#INPUTS[@]}" -eq 0 ]; then
    echo "usage: $0 [--category NAME] [--name NAME] [--set] <file-or-url> [...]" >&2
    exit 1
fi
if [ -n "$NAME" ] && [ "${#INPUTS[@]}" -gt 1 ]; then
    echo "error: --name needs a single input" >&2
    exit 1
fi
case "$CATEGORY" in
    ""|nature|aerial|space|modern|art) ;;
    *) echo "error: unknown category '$CATEGORY' (nature, aerial, space, modern, art)" >&2; exit 1 ;;
esac

[ -z "$SIZE" ] && SIZE="$(wp_tv_size)"
[ -n "$SIZE" ] || { echo "error: could not read the TV size (is it connected? or pass --size)" >&2; exit 1; }
W="${SIZE%x*}"
H="${SIZE#*x}"
DIR="$WP_DIR${CATEGORY:+/$CATEGORY}"
"${ADB[@]}" shell -n "mkdir -p '$DIR'" </dev/null

TMP_DIR=$(mktemp -d)
trap 'rm -rf "$TMP_DIR"' EXIT

# Names go through the TV's shell inside single quotes: keep them to safe characters.
clean_name() {
    python3 -c 'import re,sys,urllib.parse as u
n = u.unquote(sys.argv[1]).replace("_", " ")
n = re.sub(r"[^\w .,()&+-]", " ", n)
print(re.sub(r"\s+", " ", n).strip(" .") or "Wallpaper")' "$1"
}

first=""
i=0
for input in "${INPUTS[@]}"; do
    i=$((i + 1))
    work="$TMP_DIR/$i"
    mkdir -p "$work"
    if [[ "$input" =~ ^https?:// ]]; then
        base="${input%%[?#]*}"
        base="${base##*/}"
        echo "download: $input"
        curl -fsSL --retry 2 --max-time 600 -A "halo-wallpaper-tool/1.0" -o "$work/src" "$input" </dev/null
    else
        [ -f "$input" ] || { echo "error: no such file: $input" >&2; exit 1; }
        base="$(basename "$input")"
        cp "$input" "$work/src"
    fi
    name="$(clean_name "${NAME:-${base%.*}}")"
    mime="$(file -b --mime-type "$work/src")"
    case "$mime" in
        image/*)
            out="$name.jpg"
            echo "still: $out -> ${CATEGORY:-(top level)}"
            if [ "$CATEGORY" = "art" ]; then
                # Art mode shows artworks whole at up to 1920px: convert, do not crop.
                sips -s format jpeg -s formatOptions 90 -Z 1920 "$work/src" --out "$work/$out" </dev/null >/dev/null
            else
                wp_fit_still "$work/src" "$work/$out" "$W" "$H"
            fi
            "${ADB[@]}" push "$work/$out" "$DIR/$out" </dev/null >/dev/null 2>&1
            echo "  pushed $DIR/$out"
            [ "$CATEGORY" = "art" ] || wp_push_depth "$work/$out" "$DIR/$out"
            label="Photo: $out"
            ;;
        video/*)
            out="$name.mp4"
            echo "video: $out -> ${CATEGORY:-(top level)}"
            wp_fit_video "$work/src" "$work/$out" "$W" "$H"
            "${ADB[@]}" push "$work/$out" "$DIR/$out" </dev/null >/dev/null 2>&1
            echo "  pushed $DIR/$out (videos have no clock depth)"
            label="Video: $out"
            ;;
        *)
            echo "error: $input is $mime, not an image or video" >&2
            exit 1
            ;;
    esac
    [ -z "$first" ] && first="$label"
done

if [ "$SET" -eq 1 ]; then
    "${ADB[@]}" shell -n "am start -n com.halo.tvhome/.HomeActivity --es wallpaper '$first'" </dev/null >/dev/null
    echo "wallpaper set to $first"
fi
