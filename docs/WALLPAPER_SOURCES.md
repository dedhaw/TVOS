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
