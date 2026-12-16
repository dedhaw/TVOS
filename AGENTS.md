# AGENTS.md

Instructions for coding agents working on this fork (`dedhaw/TVOS`) of **Halo Home** — an Apple tvOS-inspired home screen ported to **Fire OS 7 (Android 9, SDK 28)** and Android TV / Google TV.

Read this file before making changes or running ADB commands.

## Repository overview

- **App package:** `com.halo.tvhome` (Halo Home)
- **Target platform:** Fire OS 7 (Android 9, SDK 28, `armeabi-v7a` / ARMv8) and Android TV / Google TV
- **Architecture:** Plain Java (`--source 8 --target 8`), zero Gradle, zero external libraries. Built directly with `aapt2`, `javac`, `d8`, `zipalign`, and `apksigner` via [halo/build.sh](halo/build.sh).
- **Standalone on-TV philosophy:** Once deployed, the launcher runs **100% locally on the television** with no reliance on a Mac or cloud server.

### Key files (`halo/src/com/halo/tvhome/`)

| File | Responsibility |
|---|---|
| `HomeActivity.java` | Main home screen, D-pad/right-edge grid wrap, wallpaper & `VideoBackdrop` lifecycle, Control Center, Sidebar, `SoundFx`, `Guard`/`Filter` hooks |
| `GridPanel.java` | 6-column tvOS layout + frosted `FrostDock` |
| `AppTile.java` | Sculpted macOS/tvOS 3D tiles (elevation, focus spring, bevel rim, specular glow) |
| `AppRepo.java` | App discovery (`DENSITY_XXXHIGH` banners/icons, supersampled `>= 440×264`), Fire OS Appstore (`ADEHomeActivity`), launcher exclusions |
| `Art.java` | Rounded tile sculpting (`sculpt`), `fromIcon` drop shadows, `1920×1080` `ARGB_8888` screen scaling, `dockBlur` / `glassBlur` |
| `Scenery.java` | `1920×1080` painted landscapes (`Coast`, `Alpine`, `Dunes`), photo decoding, and `.mp4`/`.mov` video wallpaper discovery + `MediaMetadataRetriever` keyframes |
| `VideoBackdrop.java` | Hardware-accelerated muted looping `TextureView` + `MediaPlayer` backdrop; frees the hardware decoder immediately in `onPause()` |
| `FrostDock.java`, `FrostDrawable.java`, `Glass.java` | Pure-Java software blur + `BitmapShader` Liquid Glass panels (SDK 28 compatible) |
| `ControlBar.java`, `Dropdown.java`, `Sidebar.java` | Top-right tvOS capsule, Control Center panels, slide-out frosted Sidebar |
| `SoundFx.java` | Synthesized Apple tvOS-style `SoundPool` focus/select/back/edge cues (toggleable in Home Screen settings) |
| `Guard.java`, `OwnWindow.java`, `HomeRetry.java` | Fire OS 7 HOME-button takeover (`AccessibilityService`, label `Halo home button`) |
| `Filter.java`, `BootReceiver.java` | Keeps on-TV `personalDNSfilter` (`dnsfilter.android`) alive on HOME, boot, and 15-minute alarms |
| `InputActivity.java`, `Inputs.java` | Fire TV Edition `TvView` HDMI input switcher + picker dialog |
| `Actions.java` | System shortcuts (`LEANBACK_SETTINGS` first on Fire OS 7) |

## Hard rules

1. **Never write to `/system` or `/vendor`.** No `adb remount`, no `adb root`, no hosts-file edits. Fire TV enforces `dm-verity` and modifying `/system` bricks the television.
2. **Never factory-reset the TV.**
3. **Never commit personal identifiers, secrets, or copyrighted media.**
   - Never commit IP addresses, MAC addresses, serial numbers, Wi-Fi names, or account emails. Keep TV connection details strictly in git-ignored `.tv.env` (`TV_IP=...`, `ADB_SERIAL=...`).
   - Never commit `halo/halo.keystore`, `halo/build/`, or `.mp4`/`.mov`/wallpaper image files pushed to the TV.
4. **Never break Android 9 / Fire OS 7 (SDK 28) compatibility.**
   - [halo/build.sh](halo/build.sh) compiles against `platforms/android-28/android.jar` (`--min-sdk-version 28 --target-sdk-version 28`).
   - Guard or avoid any Android API > 28 symbols (e.g., `AudioDeviceInfo.TYPE_BLE_HEADSET`, `RenderEffect`, `Window.setBackgroundBlurRadius`).
   - Keep `onDraw()` allocation-free and release bitmaps/decoders promptly (`VideoBackdrop.pause()` in `onPause()`) — target TVs often have ~1.5 GB total RAM.
5. **Keep Fire OS HOME takeover & DNS filter healthy.**
   - Do not rename `Guard`'s label (`Halo home button`) without updating [Makefile](Makefile).
   - Never run `am force-stop dnsfilter.android` manually (it leaves the VPN up without filtering until reboot).
   - Keep `com.amazon.vizzini` untouched (required for Fire TV remote pairing).
6. **PRs target `dedhaw/TVOS:main`, not upstream `areenyapa1/TVOS`.** Always verify `gh repo set-default dedhaw/TVOS` or pass `--repo dedhaw/TVOS`.

## Build & deploy workflow

Prerequisites on macOS:
- `brew install --cask android-platform-tools android-commandlinetools`
- `brew install openjdk@17`
- `sdkmanager "platforms;android-28" "build-tools;34.0.0"`

Create a local git-ignored `.tv.env` in the repo root (optional if ADB is already connected):
```sh
TV_IP=<your-tv-ip>
```

Common commands via [Makefile](Makefile):
```sh
make build                                      # Compile & sign halo/build/HaloHome.apk (SDK 28)
make deploy                                     # Build, install, push font, grant permissions, re-bind Guard, launch
make wallpaper FILE=~/Pictures/photo.jpg        # Push & activate a static 1080p photo wallpaper
make video-wallpaper FILE=~/Movies/aerial.mov   # Transcode to 1080p H.264, push & activate animated wallpaper
make font                                       # Push halo/fonts/InterVariable.ttf
make screenshot OUT=/tmp/tvos-screen.png        # Capture clean PNG screenshot from the TV
make logs                                       # Stream AndroidRuntime / HaloHome logs
make clean                                      # Remove halo/build
```

## Verification checklist before merging a PR

1. `make build` succeeds cleanly against `android-28/android.jar`.
2. `bash -n halo/build.sh set-video-wallpaper.sh set-wallpaper.sh set-icon.sh set-avatar.sh install-font.sh` exits `0`.
3. `git diff` / `git status` contains zero IP addresses, MACs, serials, keystores, or media assets.
4. After `make deploy`:
   - `dumpsys accessibility` confirms `Halo home button` is bound.
   - `adb shell logcat -d -t 30 AndroidRuntime:E *:S` shows zero crashes.
   - `make screenshot` confirms the home screen renders cleanly with no visual regressions.

## Using parallel agent fleets

When making multi-file UI or feature changes, prefer fanning out non-overlapping file edits to lightweight parallel agents (`flash` / `flash_lite`) against an explicit package-private API contract, then running build/review checks in parallel before serializing live ADB commands against the single television.
