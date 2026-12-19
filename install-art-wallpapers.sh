#!/bin/bash
# Download a curated set of public-domain artworks from Wikimedia Commons into a
# local cache and push them to the TV's Art Mode collection
# (Android/data/com.halo.tvhome/files/wallpapers/art/).
#
# Filenames use "Title - Artist, year.jpg" so Art Mode captions read
# "Title  ·  Artist, year". Media is never committed to this repository.
#
# Usage: ./install-art-wallpapers.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

CACHE="${ART_WALLPAPER_CACHE:-$HOME/.cache/halo-art-wallpapers}"
DIR=/sdcard/Android/data/com.halo.tvhome/files/wallpapers/art

# name|url triples. All works are public domain (Wikimedia Commons).
ART=(
    "The Great Wave - Hokusai, 1831|https://thumb.wikimedia.org/wikipedia/commons/thumb/0/0a/The_Great_Wave_off_Kanagawa.jpg/3840px-The_Great_Wave_off_Kanagawa.jpg"
    "The Starry Night - Van Gogh, 1889|https://upload.wikimedia.org/wikipedia/commons/a/a7/The_Starry_Night.jpg"
    "The Scream - Munch, 1893|https://upload.wikimedia.org/wikipedia/commons/f/f4/The_Scream.jpg"
    "Girl with a Pearl Earring - Vermeer, c. 1665|https://upload.wikimedia.org/wikipedia/commons/c/ce/Girl_with_a_Pearl_Earring.jpg"
    "The Persistence of Memory - Dalí, 1931|https://upload.wikimedia.org/wikipedia/commons/6/64/Dargenta_%26_Salvador_Dali_The_persistance_of_Memory.png"
    "Water Lilies - Monet, 1906|https://upload.wikimedia.org/wikipedia/commons/e/e1/Claude_Monet_-_Seerosen.jpg"
    "The Kiss - Klimt, 1907|https://thumb.wikimedia.org/wikipedia/commons/thumb/c/c8/Klimt_-_The_Kiss.jpg/3840px-Klimt_-_The_Kiss.jpg"
    "Wanderer above the Sea of Fog - Friedrich, 1818|https://thumb.wikimedia.org/wikipedia/commons/thumb/a/af/Caspar_David_Friedrich_-_Wanderer_above_the_Sea_of_Fog.jpeg/3840px-Caspar_David_Friedrich_-_Wanderer_above_the_Sea_of_Fog.jpeg"
    "The Night Watch - Rembrandt, 1642|https://thumb.wikimedia.org/wikipedia/commons/thumb/5/5a/The_Night_Watch_-_HD.jpg/3840px-The_Night_Watch_-_HD.jpg"
    "Sunflowers - Van Gogh, 1888|https://upload.wikimedia.org/wikipedia/commons/9/9d/Vincent_van_Gogh_-_Sunflowers_-_VGM_F458.jpg"
    "Mona Lisa - Leonardo da Vinci, 1503|https://upload.wikimedia.org/wikipedia/commons/6/6a/Mona_Lisa.jpg"
    "The Birth of Venus - Botticelli, 1486|https://thumb.wikimedia.org/wikipedia/commons/thumb/0/0b/Sandro_Botticelli_-_La_nascita_di_Venere_-_Google_Art_Project_-_edited.jpg/3840px-Sandro_Botticelli_-_La_nascita_di_Venere_-_Google_Art_Project_-_edited.jpg"
    "The Thinker - Rodin, 1902|https://thumb.wikimedia.org/wikipedia/commons/thumb/e/e4/Auguste_Rodin_-_The_Thinker_-_1917.42_-_Cleveland_Museum_of_Art.tif/lossy-page1-3840px-Auguste_Rodin_-_The_Thinker_-_1917.42_-_Cleveland_Museum_of_Art.tif.jpg"
    "The Last Supper - Leonardo da Vinci, 1498|https://thumb.wikimedia.org/wikipedia/commons/thumb/0/08/Leonardo_da_Vinci_%281452-1519%29_-_The_Last_Supper_%281495-1498%29.jpg/3840px-Leonardo_da_Vinci_%281452-1519%29_-_The_Last_Supper_%281495-1498%29.jpg"
    "The Creation of Adam - Michelangelo, 1512|https://upload.wikimedia.org/wikipedia/commons/5/5b/Michelangelo_-_Creation_of_Adam_%28cropped%29.jpg"
    "The Garden of Earthly Delights - Bosch, 1505|https://thumb.wikimedia.org/wikipedia/commons/thumb/6/6d/The_Garden_of_Earthly_Delights_by_Bosch_High_Resolution.jpg/3840px-The_Garden_of_Earthly_Delights_by_Bosch_High_Resolution.jpg"
)

ADB=(adb)
if [ -n "${ADB_SERIAL:-}" ]; then
    ADB+=(-s "$ADB_SERIAL")
elif [ -n "${ANDROID_SERIAL:-}" ]; then
    ADB+=(-s "$ANDROID_SERIAL")
fi

mkdir -p "$CACHE"

"${ADB[@]}" shell mkdir -p "$DIR"

for entry in "${ART[@]}"; do
    name="${entry%%|*}"
    url="${entry#*|}"
    file="$CACHE/${name}.jpg"
    if [ ! -f "$file" ]; then
        echo "downloading $name..."
        curl -fSL -A "TVOS-wallpaper-installer/1.0" -o "$file" "$url"
    fi
    "${ADB[@]}" push "$file" "$DIR/${name}.jpg" >/dev/null && echo "pushed ${name}.jpg"
done

echo "done — ${#ART[@]} artworks in Art Mode and the wallpaper picker ($DIR)"
