<!-- ox:prime-check -->
Run `ox agent prime` at session start to load SageOx team context — it's fine to read the user's request first.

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
| `Scenery.java` | `1920×1080` painted landscapes (`Tahoe Sunset`, `Aurora Veil`, `Mojave Dusk`, `Sonoma Drift`, `Sequoia Peaks`, `Lagoon`), photo decoding, and `.mp4`/`.mov` video wallpaper discovery + `MediaMetadataRetriever` keyframes |
| `VideoBackdrop.java` | Hardware-accelerated muted looping `TextureView` + `MediaPlayer` backdrop; frees the hardware decoder immediately in `onPause()` |
| `FrostDock.java`, `FrostDrawable.java`, `Glass.java` | Pure-Java software blur + `BitmapShader` Liquid Glass panels (SDK 28 compatible) |
| `ControlBar.java`, `Dropdown.java`, `Sidebar.java` | Top-right tvOS capsule, Control Center panels, slide-out frosted Sidebar |
| `SoundFx.java` | Synthesized Apple tvOS-style `SoundPool` focus/select/back/edge cues (toggleable in Home Screen settings) |
| `Guard.java`, `OwnWindow.java`, `HomeRetry.java` | Fire OS 7 HOME-button takeover (`AccessibilityService`, label `Halo home button`) |
| `Filter.java`, `BootReceiver.java` | Keeps on-TV `personalDNSfilter` (`dnsfilter.android`) alive on HOME, boot, and 15-minute alarms |
| `InputActivity.java`, `Inputs.java` | Fire TV Edition `TvView` HDMI input switcher + picker dialog |
| `ClockScreen.java`, `ClockTextView.java`, `DepthMask.java` | Clock home screen mode (Home Settings → Home screen): Liquid Glass digits, and iOS-style depth: sky/land horizon found on the TV (`DepthMask`, pure Java, desktop-testable) merged with an optional Mac-built subject mask `<still>.depth` |
| `wallpaper-lib.sh`, `add-wallpaper.sh`, `tools/depth-mask.swift` | Wallpaper pipeline: fit any image/video (file or URL) to the TV, Vision subject mask → `<still>.depth` sidecar |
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
7. **Isolate stdin in host-side ADB / ffmpeg shell loops.** Never pipe directly into `while IFS= read -r ...` when running `adb` or `ffmpeg` inside the loop (they consume stdin and truncate later filenames). Read from FD 3 (`while IFS= read -r rel <&3; do ... done 3< <(...)`), use `adb shell -n`, strip `\r` (`tr -d '\r'`), pass `-nostdin` to `ffmpeg`, and redirect `</dev/null`.
8. **Claim the TV before touching it, release it when done — via SageOx murmurs.** There is one television and parallel agents clobber each other's installs and tests.
   - **Before any ADB command that touches the TV** (deploy, install, keyevents, sleep/wake, wallpaper/font pushes, `logcat -c`, even screenshots during a test), run `make tv-status`. If another agent holds it, wait for its `TV RELEASED` murmur or ask the user — never deploy over it. `TV_FORCE=1` only when the user explicitly says to take over.
   - **Claim:** `make tv-claim NOTE="what you are testing"` (publishes a critical `tv` murmur: `TV CLAIMED by <agent>`). Every Makefile target that writes to the TV runs `tv-check` and refuses while another agent holds it; if the TV is free it auto-claims for you.
   - **Release:** `make tv-release NOTE="what is on the TV now"` as soon as you are done — including when you stop early, hit an error, or hand back to the user. Leave the TV on a known-good build (normally `main`) before releasing.
   - Claims expire after 30 minutes (`TV_CLAIM_TTL_MIN`); re-run `make tv-claim` to extend a long session. Raw `adb` calls bypass the Makefile check, so claim first anyway.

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
make fit-wallpapers                             # Crop letterbox bars, cover-scale to TV size, (re)build clock depth masks
make add-wallpaper SRC=<file-or-url> [SET=1]    # Any image/video, local or URL: fit, push, + depth mask for stills
make font                                       # Push halo/fonts/InterVariable.ttf
make screenshot OUT=/tmp/tvos-screen.png        # Capture clean PNG screenshot from the TV
make tv-status                                  # Who holds the TV (SageOx `tv` murmurs)
make tv-claim NOTE="testing X"                  # Announce you are using the TV
make tv-release NOTE="main deployed"            # Announce you are done with the TV
make logs                                       # Stream AndroidRuntime / HaloHome logs
make clean                                      # Remove halo/build
```

## Verification checklist before merging a PR

1. `make build` succeeds cleanly against `android-28/android.jar`.
2. `bash -n add-wallpaper.sh wallpaper-lib.sh fit-wallpapers.sh halo/build.sh set-video-wallpaper.sh set-wallpaper.sh set-icon.sh set-avatar.sh install-font.sh tv-lock.sh` exits `0`.
3. `git diff` / `git status` contains zero IP addresses, MACs, serials, keystores, or media assets.
4. After `make deploy`:
   - `dumpsys accessibility` confirms `Halo home button` is bound.
   - `adb shell logcat -d -t 30 AndroidRuntime:E *:S` shows zero crashes.
   - `make screenshot` confirms the home screen renders cleanly with no visual regressions.

## Parallel agent fleets (default execution strategy)

Default to **fleets of smaller, cheaper agents running in parallel** (`run_workflow` / parallel subagents) to save tokens and finish faster, with the main agent acting as architect, contract owner, and final integrator:

1. **Wave 0 — Exploration fleet (`flash_lite`, parallel, read-only):**
   - Fan out 2–4 read-only research agents over independent areas (e.g., rendering/glass, input/actions, manifest/build, tests) instead of reading large files sequentially in the main context.
2. **Wave 1 — Implementation fleet (`flash`, parallel, strictly disjoint files):**
   - Define a crisp package-private API contract upfront so every worker compiles cleanly together on the first pass.
   - Assign **disjoint file ownership** per worker (never let two concurrent workers edit the same file) and run all workers concurrently.
3. **Wave 2 — Build & independent review fleet (`flash_lite` / `flash`, parallel):**
   - Run `make build` and `bash -n` checks alongside 2–3 independent review agents checking:
     - Android 9 / SDK 28 compatibility, zero `onDraw` allocations, and memory/decoder cleanup.
     - D-pad focus navigation, clipping, animations, and Fire OS 7 runtime safety.
     - Privacy & hard-rule audit (`git status` / `git diff` free of IPs, MACs, serials, keystores, and media).
   - Main agent fixes any review findings and rebuilds before touching the TV.
4. **Wave 3 — Live TV deployment (strictly serialized):**
   - Live ADB steps (`make deploy`, `make screenshot`, `logcat` checks, wallpaper pushes) MUST run sequentially against the single television — never parallelize ADB writes or reboots.
   - Bracket the whole wave with `make tv-claim NOTE=...` and `make tv-release NOTE=...` (hard rule 8) so other sessions know the TV is busy.

<!-- ox:murmur -->
## Share What You're Working On

When starting significant work or making architectural decisions:

    ox murmur --topic=wip "what you're building, which files"

Murmurs are lightweight, ephemeral coordination signals. Your teammates'
murmurs appear as whispers in your context — read them to avoid conflicts.

`ox murmur` writes the note to your Ledger or Team Context checkout, which the
daemon commits and syncs — it never touches your project's files or git history.
That is what makes it safe to run from a plan-mode session, which is when
teammates most need to know what you are about to touch.
<!-- /ox:murmur -->

<!-- ox:prime --> Run SageOx `ox agent prime` on session start, after compaction, or clear. (DO NOT REMOVE)

<!-- ox:prime:pi:start -->
## SageOx Team Context

This project uses [SageOx](https://sageox.ai) for team context. Run the following command at the start of every session to load team knowledge:

```bash
ox agent prime
```

This provides architectural decisions, coding conventions, and session history from your team.
<!-- ox:prime:pi:end -->
