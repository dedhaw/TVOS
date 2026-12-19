# ADR-004: Video Wallpapers, Local Media Storage, and Unified Wallpaper Picker

- **Status:** Accepted
- **Date:** 2026-12-19
- **Context:** No prior team decision record existed for video wallpapers or media storage (`ox decision enrich` returned 0 related records). This ADR codifies the architecture established across PRs #2, #11, #17, #20, #21, #30, and #32.

## Context

Halo Home brings Apple tvOS-style looping aerials and high-resolution still wallpapers to Fire OS 7 (Android 9, SDK 28) televisions with ~1.5 GB RAM and a single hardware video decoder shared with streaming apps and HDMI inputs. Distributing copyrighted Apple media or large binaries in git is unacceptable, and early wallpaper selection flows suffered from duplicated entry points and D-pad lag when decoding full-resolution thumbnails.

## Decisions & Invariants

### 1. Muted looping `TextureView` + `MediaPlayer` with off-thread decoder release
- **Rule:** `VideoBackdrop` renders looping (`setLooping(true)`), muted (`setVolume(0f, 0f)`), `CENTER_CROP`-transformed (`crop()`) video in a `TextureView`, fading in over `FADE_IN_MS` (`600L`) on `MEDIA_INFO_VIDEO_RENDERING_START` while preserving playback `position` for `seekTo(position)` on resume (PR #2).
- **Rule:** `HomeActivity.onPause()`, `onTrimMemory()`, and `syncVideo()` MUST call `VideoBackdrop.pause()`, which dispatches `setSurface(null)` and `MediaPlayer.release()` on the serialized single-thread `DECODER_EXEC` (also serializing `open()` and `Surface.release()`).
- **Why:** Releasing on `DECODER_EXEC` frees the TV's hardware video decoder immediately for streaming apps and HDMI inputs without stalling the UI thread during `onPause()`.

### 2. Standalone on-TV local media storage with zero copyrighted assets in git
- **Rule:** `Scenery.all()` and `Scenery.files()` read exclusively from app-external storage (`getExternalFilesDir("wallpapers")` and `getExternalFilesDir("art")` — `/sdcard/Android/data/com.halo.tvhome/files/{wallpapers,art}/`) for `.mp4`/`.mov` (`Scenery.videos()`) and `.jpg`/`.jpeg`/`.png`/`.webp` (`Scenery.photos()`), falling back to `Scenery.defaultWallpaper()` (`0xFF0A0C14`) when absent (PR #17). Static video keyframes for blur/dock passes use `MediaMetadataRetriever` (`Scenery.videoFrame()`).
- **Rule:** Never commit `.mp4`, `.mov`, or downloaded wallpaper images to git. Helper scripts (`install-apple-wallpapers.sh` via `make apple-wallpapers` in PR #30, `set-video-wallpaper.sh`, `set-wallpaper.sh`, documented in `docs/WALLPAPER_SOURCES.md`) cache downloads locally on the host (`~/.cache/...`), transcode videos to muted 1080p H.264, and push assets directly to the TV for personal use.
- **Why:** Keeps the launcher 100% standalone on the TV at runtime while keeping the repository free of copyrighted or bulky media.

### 3. Unified `WallpaperPicker` overlay with live backdrop wiring
- **Rule:** After evolving from the preview grid (PR #11), local-library unification (PR #17), and direct entry (PR #20) into a dedicated full-screen `WallpaperPicker` overlay (PR #21), all entry points (`HomeSettings`, `Sidebar`, `SpotlightOverlay`) MUST route through `HomeActivity.openWallpaperPicker()`.
- **Rule:** `WallpaperPicker` MUST implement `updateLiveBackdrop(Bitmap)` without taking ownership of the caller-owned buffer, and wallpaper changes MUST trigger `FrostDrawable.clearBakedCache()` and `markSnapDirty()` per `ADR-001` <!-- SOURCE: sageox adr:docs/decisions/ADR-001-liquid-glass-invariants.md -->.
- **Why:** Eliminates fragmented picker UIs and keeps live-video glass consistent when switching wallpapers.

### 4. Outward-ordered, near-display-size thumbnail decoding with cancellation
- **Rule:** `WallpaperPicker.buildGrid()` queues `loadThumb()` outward (`start + d`, `start - d`) from the selected wallpaper and drops stale work whenever `generation != taskGeneration`. `Scenery.thumb()` decodes `RGB_565` bitmaps near `THUMB_W x THUMB_H` (`480x270`) via `inSampleSize` (`photoThumb`) or `getScaledFrameAtTime` (`videoThumb`) and caches JPEGs under `getCacheDir()/wallpaper-thumbs/` (PR #32).
- **Why:** Decoding full-4K/1080p assets sequentially stalled the picker and risked OOM on 1.5 GB TVs.

### 5. Host-side wallpaper fitting, letterbox cropping, and stdin-safe ADB/ffmpeg loops
- **Rule:** `fit-wallpapers.sh` (invoked via `make fit-wallpapers`) walks `files/wallpapers/` and its category subfolders (skipping `art/` to preserve high-res Art Mode assets), detects baked-in letterbox bars via 3-channel RGB row-brightness sampling (`sum(row) // (w * 3) > 8`), crops and cover-scales assets to the TV's `wm size`, and skips already-fitted stills and videos without redundant re-encoding.
- **Rule:** All host-side ADB/ffmpeg loops MUST read from FD 3 (`<&3 ... 3< <(...)`) with `adb shell -n`, `tr -d '\r'`, `ffmpeg -nostdin`, and `</dev/null` so child processes cannot consume stdin and truncate paths (PR #45).
- **Why:** Piping directly into `while read` lets `adb`/`ffmpeg` drain buffered paths from stdin, and re-encoding already-fitted assets wastes time and degrades quality.

## Consequences & Non-Goals

- **Non-Goal:** The launcher never fetches wallpapers over the network on-TV; curation happens via host-side `make` / shell scripts.
- **Consequence:** Switching from Home to another video app briefly pauses and re-seeks the wallpaper aerial on return rather than holding a second decoder open.

## Verification Checklist

1. Confirm `git status` and `git diff` contain zero `.mp4`, `.mov`, or pushed wallpaper image assets.
2. Switch to an animated wallpaper, launch a streaming app or HDMI input, and verify smooth playback with zero decoder conflicts (`logcat` clean) and seamless resume on Home return.
3. Open `WallpaperPicker` via Settings or Sidebar on a video wallpaper, verify outward thumbnail population without D-pad lag, and close mid-load to confirm stale decode tasks are dropped.
