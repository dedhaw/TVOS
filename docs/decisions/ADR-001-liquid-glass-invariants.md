# ADR-001: Liquid Glass Rendering, Live Backdrop, and Control Center Invariants

- **Status:** Accepted
- **Date:** 2026-12-19
- **Context:** No prior team decision record existed for Halo Home Liquid Glass invariants (`ox decision enrich` returned 0 related records). This ADR codifies the architectural invariants established while resolving regressions across PRs #33, #35, #36, #37, and #38.

## Context

Halo Home renders Apple tvOS-inspired Liquid Glass on Fire OS 7 (Android 9, SDK 28) using a GPU-accelerated GLES30 shader (`LiquidGlass.bakeFromSnapshot`) backed by `FrostDrawable` and `FrostDock`. Because SDK 28 lacks platform window blur (`RenderEffect` / `setBackgroundBlurRadius`), every glass surface samples either a screen snapshot or a live `VideoBackdrop` frame. Several subtle regressions occurred when updating glass surfaces dynamically; this record defines the non-negotiable invariants to prevent them from recurring.

## Decisions & Invariants

### 1. Never clear `FrostDrawable.refractedBmp` during live updates
- **Rule:** `FrostDrawable.updateLiveSnapshot(Bitmap)` MUST preserve the currently displayed GPU-rendered `refractedBmp` / `refractedShader` and coalesce an async GPU re-bake (`LiquidGlass.bakeFromSnapshot(...)`, at most one in-flight per drawable, bypassing `BAKED_CACHE`).
- **Why:** Clearing `refractedBmp` drops surfaces onto the unbaked CPU fallback path. On light-washed surfaces like `Sidebar` (`SIDEBAR_WASH_TOP` / `SIDEBAR_WASH_BOTTOM`), losing the GPU refraction, lens bend, and mirror rim turns the sidebar into a flat gray slab (fixed in PR #38).

### 2. Never place opaque focus drawables on `View.setForeground(...)`
- **Rule:** Focus highlights such as `Glass.settingsWhitePx(float)` MUST live inside a `StateListDrawable` on `View.setBackground(...)` alongside the idle `FrostDrawable` (never on `setForeground(...)`).
- **Why:** `View.setForeground(...)` draws on top of child views, whiting out icons and labels on focused Control Center tiles (fixed in PR #35). Any code releasing or live-updating a view's `FrostDrawable` (`releaseFrostDrawable`, `updateFrostDrawableLive`) must unwrap `DrawableContainer.DrawableContainerState.getChildren()` and call `view.invalidate()`.

### 3. Invalidate cached snapshots on background change and capture clean home layers
- **Rule:**
  - `HomeActivity.markSnapDirty()` MUST invalidate `cachedSnap`, and `snapshotBlurred()` MUST ignore `cachedSnap` whenever `snapDirty` is true or `videoBg.isRendering()` is true.
  - `captureHomeSnapshot()` MUST draw only clean home layers (`videoBg`/`bgSharp` or `wallpaper` directly during crossfades, `bgArt`, `bgFrost`, `content`, `controlBar`, `topLeftRow`) — never `root.draw(c)` while overlays may be open.
  - Wallpaper changes MUST evict `FrostDrawable.clearBakedCache()`, cancel superseded queued loads via `wallGen`, and call `refreshBackdrop(...)` on any open overlay.
- **Why:** Prevents stale pre-change wallpapers or half-faded crossfades from sticking behind glass overlays (fixed in PR #33 & PR #36).

### 4. Wire live backdrop updates to every glass overlay and live TV preview
- **Rule:**
  - Every `FrostDrawable`-backed overlay (`Dropdown`, `Sidebar`, `WeatherPanel`, `MenuOverlay`, `AppMenu`, `HomeSettings`, `WallpaperPicker`, `IconPicker`) MUST implement `updateLiveBackdrop(Bitmap)` without taking ownership of or recycling the caller-owned double buffer, and `HomeActivity`'s live glass loop MUST dispatch to all open overlays (PR #36 & PR #37).
  - Over live HDMI `TvView` previews, `FrostDock.setLiveVideo(true)` and `InputsController` MUST suppress the static wallpaper frost/refraction so the live video shows through translucent Liquid Glass, and `InputActivity.onResume()` MUST reload glass if the wallpaper preference changed (PR #33).

### 5. Keep the top-right clock stationary when opening menus
- **Rule:** Do not call `controlBar.slideTime(...)` from `HomeActivity.openPanel(...)` (fixed in PR #35).

## Verification Checklist for Glass Changes
1. Verify on a **video wallpaper** (e.g. Apple aerial) that the dock, top pills, **left Sidebar**, **Control Center**, and sub-menus all retain full GPU refraction/frost while reacting live.
2. Verify focused Control Center tiles show dark icons/text clearly on top of the white Liquid Glass highlight (colored icons keep their hue).
3. Verify switching wallpapers immediately updates open and subsequently opened overlays with zero stale frames.
4. Verify TV Input dock/pill/cards switch cleanly between wallpaper frost and translucent live-video glass.
5. Verify `make build` compiles against `android-28/android.jar`, `onDraw()` has zero allocations, and `logcat` shows zero `AndroidRuntime` errors.
