# ADR-003: TV Inputs Live Preview, Passthrough Retry, and Clear Liquid Glass Cards

- **Status:** Accepted
- **Date:** 2026-12-19
- **Context:** Codifies the passthrough `TvView` preview/fullscreen switcher and clear Liquid Glass dock card design across PRs #7, #15, #22, #23, #25, #26, #28, #29, #31, and #33, aligning with `ADR-001` <!-- SOURCE: sageox adr:docs/decisions/ADR-001-liquid-glass-invariants.md -->.

## Context

Halo Home discovers HDMI, AV, and passthrough inputs via `Inputs.list(Context)` (`TvInputManager.getTvInputList()`, filtering `isPassthroughInput()`, `getParentId() == null`, and `!isHidden(c)`, sorting `TYPE_HDMI` first). Users browse live `TvView` previews inside `HomeActivity` via `InputsController` (PR #7) or via standalone `InputActivity`, requiring instant D-pad switching, resilience to transient HDMI tune failures, and legible Liquid Glass cards over both static wallpapers and live video.

## Decisions & Invariants

### 1. Run live TV previews inside `HomeActivity` (`InputsController`); keep `InputActivity` for standalone entry
- **Rule:** Route `Inputs.open(Context)` from `HomeActivity` to `HomeActivity.openInputs()` -> `InputsController.open()` (PR #7), reserving `InputActivity` (`MODE_PREVIEW` / `MODE_FULLSCREEN` + `InputBackdropView` `EVEN_ODD` cutout) for external callers and `Inputs.openFullscreen(...)`. Keep focus on the bottom `FrostDock` (no top-left TV Inputs pill; PR #15), suppress `HorizontalScrollView` auto-scroll (`computeScrollDeltaToGetChildRectOnScreen` returning `0` with explicit `scrollCardIntoView`), and keep `dockScroll` at `dp(6)` elevation above `FrostDock`.
- **Why:** Hosting `TvView` in `HomeActivity`'s `tvLayer` avoids Activity-switch black flashes while supporting seamless fullscreen transitions and an in-HDMI quick switcher (`KEYCODE_MENU`, `KEYCODE_INFO`, `KEYCODE_TV_INPUT`, `KEYCODE_AVR_INPUT`), and manual scroll centering prevents D-pad focus jumps.

### 2. Debounce preview tuning and retry transient `TvView` connection failures once
- **Rule:** Debounce dock card focus changes before calling `tvView.tune(...)` (`PREVIEW_DEBOUNCE_MS = 320L` in `InputsController`, `280L` in `InputActivity`; `SIGNAL_MS = 6000L` timeout). On `TvView.TvInputCallback.onConnectionFailed`, `InputsController.retryTune(String)` and `InputActivity.retryTune(String)` MUST cancel `noSignalTask`/`noSignal` and retry once after `350L` ms (`tuneAttempts < 2`) before showing `FAILED` (`"Could not open input"`) (PR #23). Always call `tvView.reset()` and abandon audio focus on exit (`finishTeardown()` / `onStop()`).
- **Why:** Rapid D-pad navigation and HDMI handshake races can emit transient `onConnectionFailed` callbacks; a single `350L` ms retry recovers live video cleanly, and `tvView.reset()` releases the hardware tuner/decoder.

### 3. Style dock cards with `Glass.clearCard`, focus-gated shadows, and clean port icons
- **Rule:** Input cards MUST use `Glass.clearCard(14, barColor)` (`LiquidGlassDrawable` idle tint + `settingsWhite` focus fill), computing `barColor` via `Glass.barColor(Bitmap, ...)` over the resting `FrostDock` bounds only when frost or layout changes (or `LIVE_BAR_COLOR = 0xFF181C26` during live video) — never during draw (PR #28, PR #31). Card `ViewOutlineProvider` MUST set `Outline.setAlpha(...)` to `0f` when idle (`v.isFocused() ? 1f : 0f` in `InputActivity`, `glow` in `InputsController.InputCard`) (PR #29). Use clean minimalist vector icons (`ic_input_hdmi.xml`, `ic_input_tv.xml`) without inner boxes or pin lines (PR #22, PR #25, PR #26).
- **Why:** Translucent idle cards expose Android elevation shadows beneath them as a dark inner rectangle unless `Outline` alpha is gated on focus, and `Glass.clearCard` lets the frosted dock show through while deepening over bright bars to keep white labels readable.

### 4. Switch dock and pill glass cleanly to translucent live-video mode over active HDMI
- **Rule:** Aligning with `ADR-001` (Invariant 4) <!-- SOURCE: sageox adr:docs/decisions/ADR-001-liquid-glass-invariants.md -->, when `onVideoAvailable` fires in `InputsController`, `setLiveGlass(true)` MUST call `FrostDock.setLiveVideo(true)`, reconfigure `topRightPill` (`applyPillFrost`) as translucent `FrostDrawable` with `snap = null`, and retint cards to `LIVE_BAR_COLOR`; `InputActivity.onResume()` MUST reload backdrop and glass if the `"wallpaper"` preference changed (PR #33). `InputBackdropView.onDraw` MUST remain allocation-free.
- **Why:** Ensures live HDMI video shows through the dock and clock pill instead of stale static wallpaper refraction, and keeps `InputActivity` consistent after wallpaper changes.

## Consequences / Non-Goals

- **Consequences:** `InputsController` and `InputActivity` share `Inputs.list`, `Glass.clearCard`, `Glass.barColor`, `FrostDock`, and port icon drawables while allowing `InputActivity` to retain its `InputBackdropView` cutout and card status dots (`DOT_LIVE`, `DOT_CONNECTED`, `DOT_STANDBY`).
- **Non-Goals:** Non-passthrough tuner channels (`!isPassthroughInput()`) or Android API > 28 blur effects.

## Verification Checklist

1. `make build` compiles cleanly against `android-28/android.jar`, and `InputBackdropView.onDraw` / `FrostDock.onDraw` have zero allocations.
2. Opening TV Inputs from `HomeActivity` previews live HDMI with smooth D-pad focus/scroll, enters fullscreen on OK, and toggles the quick switcher on Menu/Info/Input.
3. Scrubbing across connected/standby HDMI inputs debounces tuning and recovers from transient `onConnectionFailed` via `retryTune`.
4. Idle dock cards render clear dock-tinted Liquid Glass with clean port icons and zero dark inner shadow boxes; focused cards elevate smoothly with bright white glass.
5. Active HDMI video shows through translucent `FrostDock` (`setLiveVideo(true)`) and `topRightPill`, and `InputActivity.onResume()` reflects wallpaper changes.
