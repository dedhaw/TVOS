# ADR-007: Art Mode, Now Playing Backdrop, and D-Pad Focus Navigation

- **Status:** Accepted
- **Date:** 2026-12-19
- **Context:** Codifies standalone Art Mode, Now Playing artwork backdrops, 6-column tvOS grid wrap/sidebar focus routing, and synthesized UI audio introduced in PR #1 (`2c81e07`) and refined across subsequent Home navigation fixes.

## Context

Halo Home targets 10-foot Fire TV remote navigation on 1.5 GB RAM Fire OS 7 hardware. Screensavers, live music backdrops, edge focus traversal, and navigation audio must behave predictably like tvOS without leaking hardware video decoders, flashing low-res album placeholders, or colliding with Android's stock click sounds.

## Decisions & Invariants

### 1. Standalone `ArtModeActivity` and `ArtModeDream` screensaver
- **Rule:** Both `ArtModeActivity` (interactive: `FLAG_KEEP_SCREEN_ON`, `DPAD_LEFT`/`DPAD_RIGHT` stepping, `Guard.preCover()` in `onUserLeaveHint()`) and `ArtModeDream` (`DreamService`, `setInteractive(false)`, `setFullscreen(true)`, wired via `screensaver_components` in `Makefile`) MUST share `ArtFrameView`, reading `getExternalFilesDir("art")` + `getExternalFilesDir("wallpapers")`, crossfading every `CHANGE_MS` (3 minutes) with `>= 1920` `inSampleSize` decoding, and calling `video.pause()`, cancelling animations, and recycling `current` in `stop()`.
- **Why:** Reuses one low-memory gallery/video engine across on-demand Art Mode and the system screensaver while releasing `VideoBackdrop`'s hardware decoder immediately on exit.

### 2. Now Playing artwork backdrop deduplication and placeholder guard
- **Rule:**
  - `NowPlayingCard` (via `MediaListener` `NotificationListenerService`) suppresses silent remote-device sessions (`isRemote()`), and `HomeActivity.onArtwork(Bitmap)` MUST ignore placeholder bitmaps (`Math.max(w, h) < 300`), deduplicate re-emitted bitmaps via `artKey(Bitmap)` (dimensions + 3×3 pixel sample, cached in 2-entry `artCache`), abort stale worker results if `!key.equals(artKey)`, and coordinate `bgArt`, `bgFrost`, `rebuildGlass()`, and `syncVideo()`.
  - `NowPlayingCard.Progress.onDraw(Canvas)` MUST allocate zero objects per frame.
  - All `bgArt`/`bgFrost`/`rebuildGlass()` transitions and `inputsLive` guards align with [ADR-001](docs/decisions/ADR-001-liquid-glass-invariants.md) <!-- SOURCE: sageox adr:docs/decisions/ADR-001-liquid-glass-invariants.md -->.
- **Why:** Media players frequently resend identical bitmaps or tiny temporary thumbnails; filtering and `artKey` prevent costly re-blurs, flicker, and backdrop corruption over live video.

### 3. Six-column `GridPanel` row wrap, left-edge `Sidebar`, and `FrostDock` Z-order
- **Rule:**
  - `GridPanel` lays out `COLS = 6` tiles (`TILE_W = 124`, `TILE_H = 74.6f`, `FOCUS_SCALE = 1.18f`) with `dock.setTranslationZ(-Ui.dp(6))` so settling tile springs never dip behind `FrostDock`.
  - `HomeActivity.dispatchKeyEvent(KeyEvent)` wraps `FOCUS_RIGHT` at end-of-row (`(idx + 1) % GridPanel.COLS == 0 && idx + 1 < grid.tiles.size()`) to the next row's first tile, intercepts `FOCUS_LEFT` at the grid/top-bar edge (including blocking jumps to `weather`) to call `openSidebar(cur)` (whose `FrostDrawable` backdrop follows [ADR-001](docs/decisions/ADR-001-liquid-glass-invariants.md) <!-- SOURCE: sageox adr:docs/decisions/ADR-001-liquid-glass-invariants.md -->), and triggers `AppTile.nudge(...)` + `fx.edge()` on dead ends.
- **Why:** Matches tvOS remote ergonomics where right-arrow traverses rows continuously and left-edge opens the navigation drawer instead of trapping focus or misrouting to the top bar.

### 4. Toggleable `SoundFx` (`SoundPool`) with system click sounds disabled
- **Rule:** `SoundFx` synthesizes four mono 44.1 kHz PCM WAV cues (`focus.wav`, `select.wav`, `back.wav`, `edge.wav`) into `getCacheDir()/halo-sfx-v1` off the main thread, throttles `focus()` to `28` ms, persists its toggle under `SoundFx.PREF` (`"nav_sounds"` in `HomeSettings`), and `Makefile` `deploy` sets `settings put system sound_effects_enabled 0`.
- **Why:** Delivers low-latency tvOS cues without asset bloat and prevents Android's stock click sound from double-firing alongside `SoundFx`.

## Consequences & Non-Goals

- **Consequences:** Now Playing requires notification-listener permission (`cmd notification allow_listener` in `Makefile`); Art Mode requires local media in `files/art/` or `files/wallpapers/`.
- **Non-Goals:** No continuous parallax sway in `GridPanel`/`AppTile` (removed upstream to eliminate D-pad input lag) and no remote-device takeover when local TV audio is inactive.

## Verification Checklist
1. Verify `make build` compiles against `android-28/android.jar` and `ArtModeActivity` / `ArtModeDream` release `VideoBackdrop` on exit.
2. Play audio via a TV media app and verify `NowPlayingCard` and `bgArt` update without flashing small placeholders or breaking live glass.
3. Verify D-pad Right wraps across 6-column rows, D-pad Left at column 0 opens `Sidebar`, and `SoundFx` toggles cleanly with `sound_effects_enabled` at `0`.
