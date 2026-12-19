# Wallpaper sources

Halo Home can use local stills and video. The picker reads files from
`Android/data/com.halo.tvhome/files/wallpapers/`; nothing is downloaded by the launcher.
Use `make wallpaper FILE=<path>` for a still, or `make video-wallpaper FILE=<path>` for a
video. When `ffmpeg` is installed, the video target converts it to muted 1080p H.264 for Fire OS 7
and Android 9.

## Apple aerials and stills (local install)

Apple’s animated aerials and stills are not packaged with Halo Home (Apple media). To install
them for personal use on the TV, run:

```sh
make apple-wallpapers
# or: ./install-apple-wallpapers.sh [--videos] [--stills]
```

The script downloads five aerials (Mac Blue, Tahoe Day, California to Vegas, Hawaii and
Africa Night), transcodes each to 1080p H.264 with `ffmpeg` (falling back to `avconvert`),
pushes them to the TV, and converts ten stills from `/System/Library/Desktop Pictures`
(iMac Blue/Green/Orange/Pink/Purple/Silver/Yellow, Mac Yellow, Sonoma and Radial Sky Blue)
to 1920px JPEG. Downloaded files are cached in `~/.cache/halo-apple-wallpapers/` and the
stills are converted locally; nothing is committed to this repository.

## Animated options

- [Ultra-High-Definition Video from the International Space Station](https://svs.gsfc.nasa.gov/30623/)
  — NASA publishes a 3840×1920 MP4 (about 145 MB) and a matching 3840×1920 still. This is
  the closest NASA option to a calm aerial view.
- [4K Video from the ISS, April 2016](https://svs.gsfc.nasa.gov/30771/) — a 3840×2160 MP4
  (about 80 MB) of Earth observations from orbit.
- [Earthrise in 4K](https://svs.gsfc.nasa.gov/4593/) — a slow lunar orbit visualization; the
  3840×2160 MP4 is about 500 MB, so convert it with the video-wallpaper target before copying
  it to the TV.
- [Earth at Night](https://svs.gsfc.nasa.gov/4019/) — 1080p regional orbit animations, with
  several available clips.

## Still options

- [Earthrise in 4K](https://svs.gsfc.nasa.gov/4593/) — 3840×2160 still frame.
- [ISS camera view](https://svs.gsfc.nasa.gov/30623/) — 3840×1920 still image.
- Apple’s **Sonoma Dark** and **Aerial** wallpapers match the Mac look most closely. They are
  Apple media, so Halo Home does not package them. You can import media you already have for
  personal use with the same commands above. [Aerial](https://aerialscreensaver.github.io/)
  is a Mac app for managing Apple’s aerial videos and user supplied videos.

NASA SVS says its visualizations are public domain unless an item is marked otherwise; some
videos have licensed music. Check the individual item page before redistribution. Source files
stay outside this repository; the ffmpeg import path removes audio.

## High-resolution NASA assets (local install)

```sh
./install-highres-wallpapers.sh [--videos] [--stills]
```

Downloads NASA SVS assets into `~/.cache/halo-highres-wallpapers/` and installs them for
personal use on the TV:

- **Earthrise 4K** (`earthrise_2160p30.mp4`, ~96 MB) — a slow lunar-orbit visualization; transcoded to 1080p H.264.
- **ISS Red Camera 4K** (`iss_red_camera_2015_3840x1920.mp4`, ~152 MB) — 3840×1920 view from the ISS; transcoded to 1080p H.264.
- **Earth at Night** (`a000556.mp4`, ~5 MB) — 1080p regional orbit animation.
- **ISS View of Earth 4K** (`ISS_View_of_Planet_Earth_2160p.mp4`, ~113 MB) — 3840×2160 view from the ISS; transcoded to 1080p H.264.
- **Earthrise** still (`earthrise-2400.jpg`, 2400px) and **ISS Red Camera** still
  (`iss_red_camera_2015_print.jpg`, 3840×1920) — converted to 1920px JPEG.

The last animated wallpaper installed becomes the background.

## Art Mode collection (public-domain art)

```sh
./install-art-wallpapers.sh
```

Downloads public-domain masterpieces from Wikimedia Commons into
`~/.cache/halo-art-wallpapers/` and pushes them to the TV's Art Mode collection
(`Android/data/com.halo.tvhome/files/art/`). Filenames use "Title - Artist, year.jpg" so Art Mode
captions read "Title · Artist, year". Current collection: The Great Wave (Hokusai), The Starry Night
(Van Gogh), The Scream (Munch), Girl with a Pearl Earring (Vermeer), The Persistence of Memory
(Dalí), Water Lilies (Monet), The Kiss (Klimt), Wanderer above the Sea of Fog (Friedrich), The Night
Watch (Rembrandt), Sunflowers (Van Gogh), Mona Lisa (Leonardo da Vinci), The Birth of Venus
(Botticelli), The Thinker (Rodin), The Last Supper (Leonardo da Vinci), The Creation of Adam
(Michelangelo) and The Garden of Earthly Delights (Bosch). Sources are 2560–3840px; Art Mode decodes at up to 1920px
(native resolution).

## Nature scenes (local install)

```sh
./install-nature-wallpapers.sh
```

Downloads public-domain nature photos from Wikimedia Commons into
`~/.cache/halo-nature-wallpapers/` and pushes them to the wallpaper collection
(`Android/data/com.halo.tvhome/files/wallpapers/`). Sources are 3840px+ so they downsample cleanly
to the TV's 1920×1080: Northern Lights over Mývatn, Iceland; Half Dome, Yosemite; Glacier Point over
Yosemite Valley; Tunnel View, Yosemite Valley; and Valley View, Yosemite.

## More wallpapers (10 stills + 3 videos per category)

```sh
./install-more-wallpapers.sh [--stills] [--videos] [--skip-push]
```

Downloads 50 public-domain stills (10 per category — nature, art, modern, space, aerial) from
Wikimedia Commons into `~/.cache/halo-more-wallpapers/` and pushes them to the matching category
subfolders. Videos come in two flavors:

- **aerial / nature / space** — real public-domain footage from Wikimedia Commons (e.g. Staircase
  Falls timelapse, Volcano eruption of Litli-Hrútur, Galaxy Collision Animation, Mars Horizon Views,
  Journey into the Orion Nebula, Chat Mami Beach Aerial, Portobello Beach Aerial, Ober Mountain Aerial
  Tramway).
- **modern / art** — slow Ken Burns zooms generated locally with `ffmpeg` over public-domain stills
  (e.g. Sky Gradient, Blue-Orange Gradient Sunset, High Sky Minimal, La Grande Jatte, The Night Café,
  Slave Ship).

Videos are transcoded to 1080p H.264 for Fire OS 7 and pushed to the category subfolders. All
media stays in the local cache and is never committed to this repository.
