#!/bin/bash
# Install additional public-domain wallpapers to the TV.
#
# Stills: 10 per category (nature, art, modern, space, aerial) from Wikimedia Commons.
# Videos: 3 per category — real public-domain footage (aerial, nature, space) and
# slow Ken Burns zooms over public-domain stills (modern, art).
#
# Everything is downloaded into a local cache and never committed to this repository.
#
# Usage: ./install-more-wallpapers.sh [--stills] [--videos] [--skip-push]
#   --stills     install only the still wallpapers
#   --videos     install only the video wallpapers
#   --skip-push  download and build everything but do not push to the TV
#   (default)    install both
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

CACHE="${MORE_WALLPAPER_CACHE:-$HOME/.cache/halo-more-wallpapers}"
BASE_DIR=/sdcard/Android/data/com.halo.tvhome/files/wallpapers
DO_STILLS=1
DO_VIDEOS=1
SKIP_PUSH=0

for arg in "$@"; do
    case "$arg" in
        --stills) DO_VIDEOS=0 ;;
        --videos) DO_STILLS=0 ;;
        --skip-push) SKIP_PUSH=1 ;;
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

ADB=(adb)
if [ -n "${ADB_SERIAL:-}" ]; then
    ADB+=(-s "$ADB_SERIAL")
elif [ -n "${ANDROID_SERIAL:-}" ]; then
    ADB+=(-s "$ANDROID_SERIAL")
fi

UA="TVOS-wallpaper-installer/1.0"

# name|underscored-Commons-filename triples. All works are public domain or
# CC-BY-SA / CC0 and are used for personal use on the TV.
NATURE=(
    "Peyto Lake, Banff NP|Peyto_Lake-Banff_NP-Canada.jpg"
    "Lake Agnes, Banff NP|Lake_Agnes_im_Banff_National_Park.jpg"
    "Grand Canyon South Rim at Sunset|Grand_Canyon_South_Rim_at_Sunset.jpg"
    "Niagara Falls|Niagara-Falls-Horseshoe-Falls-view.jpg"
    "Montmorency Waterfall|Montmorency_waterfall,_Québec,_Québec.jpg"
    "Aurora in Abisko, Sweden|Aurora_in_Abisko_near_Torneträsk.jpg"
    "Aurora Borealis over Eielson AFB|Aurora_borealis_over_Eielson_Air_Force_Base,_Alaska.jpg"
    "Ethiopia Salt Flats Sunrise|Sunrise_at_Ethiopia´s_salt_flats.jpg"
    "Mount Fuji at Sunset|Mount_Fuji_at_sunset,_March_2025.jpg"
    "Town of Banff from Sulphur Mountain|Town_of_Banff_viewed_from_Sulphur_Mountain.jpg"
)
ART=(
    "La Grande Jatte - Seurat, 1884|A_Sunday_on_La_Grande_Jatte,_Georges_Seurat,_1884.jpg"
    "The Night Café - Van Gogh, 1888|Van_Gogh_-_The_Night_Café_(1888).jpg"
    "The Hay Wain - Constable, 1821|John_Constable_-_The_Hay_Wain_(1821).jpg"
    "The Stone Breakers - Courbet, 1849|Gustave_Courbet_018.jpg"
    "Liberty Leading the People - Delacroix, 1830|Eugène_Delacroix_-_La_liberté_guidant_le_peuple.jpg"
    "The Swing - Fragonard, 1767|Joean_Honoré_Fragonard_-_The_Swing.jpg"
    "The Potato Eaters - Van Gogh, 1885|The_Potato_Eaters_-_Vincent_Van_Gogh.jpg"
    "Haystacks, End of Summer - Monet, 1891|Claude_Monet_-_Haystacks,_end_of_Summer_-_Google_Art_Project.jpg"
    "Slave Ship - Turner, 1840|Slave-ship.jpg"
    "The Raft of the Medusa - Gericault, 1818|JEAN_LOUIS_THÉODORE_GÉRICAULT_-_La_Balsa_de_la_Medusa_(Museo_del_Louvre,_1818-19).jpg"
)
MODERN=(
    "Sky Gradient|Sky_gradient.jpg"
    "Sky Gradient at Dusk|Sky_gradient_at_dusk.jpg"
    "Sky Gradient at Dusk Towards Sunset|Sky_gradient_at_dusk_towards_sunset.jpg"
    "Sky Gradient Mid Afternoon|Sky_gradient_mid_afternoon_looking_north.jpg"
    "Blue-Orange Gradient Sunset|Blue-Orange_Gradient_Sunset.jpg"
    "Post-Sunset Gradient|Post-Sunset_Gradient_(29651902005).jpg"
    "Woodbine Beach Sunset|Blue-pink-orange_sky_at_sunset,_Woodbine_Beach,_Toronto,_Canada.jpg"
    "High Sky Minimal|High_Sky_Minimal_(3920164379).jpg"
    "Pastel Sky over Snowy Roofs|Pastel_sky_over_snowy_roofs_in_Tuntorp_1.jpg"
    "Winter Sky, Pastel Colours|Winter_sky_-_pastel_colours.jpg"
)
SPACE=(
    "Andromeda Galaxy|Andromeda_Galaxy_(with_h-alpha).jpg"
    "Hubble Close-up 2009|Hubble_2009_close-up.jpg"
    "Keyhole Nebula|Keyhole_Nebula_-_Hubble_1999.jpg"
    "Messier 83|Messier83_-_Heic1403a.jpg"
    "Carina Nebula|Carina_Nebula.jpg"
    "OSIRIS Mars True Color|OSIRIS_Mars_true_color.jpg"
    "Saturn from Cassini|Saturn_from_Cassini_Orbiter_(2004-10-06).jpg"
    "Milky Way IR Spitzer|Milky_Way_IR_Spitzer.jpg"
    "Jupiter NIRCam Closeup|Jupiter_Showcases_Auroras,_Hazes_(NIRCam_Closeup).jpg"
    "Flame Nebula|The_hidden_fires_of_the_Flame_Nebula.jpg"
)
AERIAL=(
    "Grand Canyon of the Yellowstone|Aerial_image_of_the_Grand_Canyon_of_the_Yellowstone_(view_from_the_east).jpg"
    "Fish River Canyon|Aerial_view_of_Fish_River_Canyon_(2017).jpg"
    "Montecristo|Aerial_image_of_Montecristo_(view_from_the_west).jpg"
    "Judean Desert|Aerial_view_of_the_Judean_Desert_(near_Masada),_Israel_03.jpg"
    "Namib Desert|Namib_desert_aerial_view_near_Lüderitz.jpg"
    "Cappadocia|Cappadocia_Aerial_View_Landscape.jpg"
    "Rushikonda Beach|Aerial_view_of_Rushikonda_beach.jpg"
    "Caspersen Beach|Caspersen_Beach_top_down_aerial_view.jpg"
    "Forest Hill|Aerial_view,_Forest_Hill,_1959.jpg"
    "Forest Park, Georgia|Aerial_view_of_Forest_Park,_Georgia.jpg"
)

# Videos: name|underscored-Commons-filename (public-domain footage)
VIDEO_AERIAL=(
    "Chat Mami Beach Aerial|Aerial_views_of_Chat_Mami_beach_in_Ras_Jebel,_Tunisia.webm"
    "Portobello Beach Aerial|Portobello_Beach_(Aerial).webm"
    "Ober Mountain Aerial Tramway|Ober_Mountain_aerial_tramway_-_October_2023_-_Sarah_Stierch.webm"
)
VIDEO_NATURE=(
    "Volcano Eruption - Litli-Hrútur|007_Volcano_eruption_of_Litli-Hrútur_in_Iceland_in_2023_Video_by_Giles_Laurent.webm"
    "Staircase Falls Timelapse|Staircase_Falls_timelapse_Yosemite_CA_2023-07-13_07-23-07_1.webm"
    "Svartifoss Long Exposure Timelapse|202_Svartifoss_long_exposure_timelapse_Video_by_Giles_Laurent.webm"
)
VIDEO_SPACE=(
    "Galaxy Collision Animation|Galaxy_Collision_Animation-_James_Webb_Space_Telescope_Science.webm"
    "Mars Horizon Views|PIA26203-Mars-HorizonViews-OdysseyTHEMIS-20230509.webm"
    "Journey into the Orion Nebula|Journey_into_the_Orion_Nebula_(Dome_Version)_(SVS14657).webm"
)
# Ken Burns videos: name|still-name (the still must already be in the cache)
VIDEO_MODERN=(
    "Sky Gradient Zoom|Sky Gradient"
    "Blue-Orange Gradient Sunset Zoom|Blue-Orange Gradient Sunset"
    "High Sky Minimal Zoom|High Sky Minimal"
)
VIDEO_ART=(
    "La Grande Jatte Zoom|La Grande Jatte - Seurat, 1884"
    "The Night Café Zoom|The Night Café - Van Gogh, 1888"
    "Slave Ship Zoom|Slave Ship - Turner, 1840"
)

# Compute a Wikimedia Commons URL (thumb resized to w px, or original when w=0).
commons_url() {
    python3 - "$1" "$2" << 'PY'
import hashlib, urllib.parse, sys
fn, w = sys.argv[1], sys.argv[2]
m = hashlib.md5(fn.encode('utf-8')).hexdigest()
enc = urllib.parse.quote(fn, safe='')
if w == '0':
    print(f'https://upload.wikimedia.org/wikipedia/commons/{m[0]}/{m[0:2]}/{enc}')
else:
    print(f'https://thumb.wikimedia.org/wikipedia/commons/thumb/{m[0]}/{m[0:2]}/{enc}/{w}px-{enc}')
PY
}

download() {
    # $1 = url, $2 = destination file
    if [ ! -s "$2" ]; then
        echo "downloading $(basename "$2")..." >&2
        curl -fSL -A "$UA" -o "$2" "$1" >&2
    fi
}

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT
mkdir -p "$CACHE/stills" "$CACHE/videos"

# ---- stills -----------------------------------------------------------------
still_file() {
    # $1 = name, $2 = underscored filename -> prints cache path
    local name="$1" fn="$2"
    local file="$CACHE/stills/$name.jpg"
    download "$(commons_url "$fn" 1920)" "$file"
    echo "$file"
}

push_still() {
    # $1 = category, $2 = name, $3 = cache file
    local cat="$1" name="$2" file="$3"
    local out="$TMP_DIR/$name.jpg"
    sips -s format jpeg -s formatOptions 88 --resampleWidth 1920 "$file" --out "$out" >/dev/null
    local h
    h=$(sips -g pixelHeight "$out" | awk '/pixelHeight/{print $2}')
    [ "$h" -gt 1080 ] && sips -c 1080 1920 "$out" >/dev/null
    if [ "$SKIP_PUSH" -eq 1 ]; then
        echo "still built: $name ($cat)"
        return
    fi
    "${ADB[@]}" shell mkdir -p "$BASE_DIR/$cat"
    "${ADB[@]}" push "$out" "$BASE_DIR/$cat/$name.jpg" >/dev/null && echo "pushed $name"
}

stills_all() {
    for cat in nature art modern space aerial; do
        local entries=()
        case "$cat" in
            nature) entries=("${NATURE[@]}") ;;
            art) entries=("${ART[@]}") ;;
            modern) entries=("${MODERN[@]}") ;;
            space) entries=("${SPACE[@]}") ;;
            aerial) entries=("${AERIAL[@]}") ;;
        esac
        for entry in "${entries[@]}"; do
            local name="${entry%%|*}" fn="${entry#*|}"
            local file
            file="$(still_file "$name" "$fn")"
            push_still "$cat" "$name" "$file"
        done
    done
}

# ---- videos -----------------------------------------------------------------
transcode_video() {
    # $1 = name, $2 = source file -> prints transcoded 1080p mp4 path
    local name="$1" src="$2"
    local out="$TMP_DIR/$name.mp4"
    ffmpeg -y -v error -i "$src" -an -c:v libx264 -profile:v high -level 4.1 \
        -pix_fmt yuv420p -vf "scale=1920:1080:force_original_aspect_ratio=increase,crop=1920:1080" \
        -movflags +faststart "$out"
    echo "$out"
}

push_video() {
    # $1 = category, $2 = name, $3 = transcoded mp4
    local cat="$1" name="$2" file="$3"
    if [ "$SKIP_PUSH" -eq 1 ]; then
        echo "video built: $name ($cat)"
        return
    fi
    "${ADB[@]}" shell mkdir -p "$BASE_DIR/$cat"
    "${ADB[@]}" push "$file" "$BASE_DIR/$cat/$name.mp4" >/dev/null && echo "pushed $name"
}

video_file() {
    # $1 = name, $2 = underscored filename -> prints cache path
    local name="$1" fn="$2"
    local file="$CACHE/videos/$name.webm"
    download "$(commons_url "$fn" 0)" "$file"
    echo "$file"
}

kenburns() {
    # $1 = name, $2 = still cache file -> prints generated mp4 path
    local name="$1" still="$2"
    local out="$TMP_DIR/$name.mp4"
    ffmpeg -y -v error -loop 1 -t 16 -i "$still" \
        -vf "zoompan=z='min(zoom+0.0018,1.35)':d=1:x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':s=1920x1080:fps=30" \
        -c:v libx264 -profile:v high -level 4.1 -pix_fmt yuv420p -an -t 16 "$out"
    echo "$out"
}

videos_all() {
    # real footage: aerial / nature / space
    for cat in aerial nature space; do
        local entries=()
        case "$cat" in
            aerial) entries=("${VIDEO_AERIAL[@]}") ;;
            nature) entries=("${VIDEO_NATURE[@]}") ;;
            space) entries=("${VIDEO_SPACE[@]}") ;;
        esac
        for entry in "${entries[@]}"; do
            local name="${entry%%|*}" fn="${entry#*|}"
            local src
            src="$(video_file "$name" "$fn")"
            local out
            out="$(transcode_video "$name" "$src")"
            push_video "$cat" "$name" "$out"
        done
    done
    # Ken Burns zooms: modern / art (stills must already be in the cache)
    for cat in modern art; do
        local entries=()
        case "$cat" in
            modern) entries=("${VIDEO_MODERN[@]}") ;;
            art) entries=("${VIDEO_ART[@]}") ;;
        esac
        for entry in "${entries[@]}"; do
            local name="${entry%%|*}" still_name="${entry#*|}"
            local still="$CACHE/stills/$still_name.jpg"
            if [ ! -s "$still" ]; then
                echo "error: Ken Burns still not cached: $still (run with stills first)" >&2
                exit 1
            fi
            local out
            out="$(kenburns "$name" "$still")"
            push_video "$cat" "$name" "$out"
        done
    done
}

if [ "$DO_STILLS" -eq 1 ]; then
    stills_all
fi
if [ "$DO_VIDEOS" -eq 1 ]; then
    videos_all
fi

# ---- background --------------------------------------------------------------
if [ "$SKIP_PUSH" -eq 0 ] && [ "$DO_STILLS" -eq 1 ]; then
    "${ADB[@]}" shell "am start -n com.halo.tvhome/.HomeActivity --es wallpaper 'Photo: Peyto Lake, Banff NP.jpg'" >/dev/null
    echo "background set to Peyto Lake, Banff NP.jpg"
fi

echo "done"
