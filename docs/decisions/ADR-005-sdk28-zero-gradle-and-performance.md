# ADR-005: SDK 28 Target, Zero-Gradle Toolchain, and Rendering Performance

- **Status:** Accepted
- **Date:** 2026-12-19
- **Context:** No prior team decision record existed for the build toolchain or performance invariants (`ox decision enrich` returned 0 related records). This ADR codifies the constraints and optimizations established across PRs #8, #13, and #32.

## Context

Halo Home targets Fire OS 7 (Android 9, SDK 28) televisions equipped with ~1.5 GB RAM and low-power GPUs (some supporting OpenGL ES 2.0 only). Carrying Gradle and AndroidX/third-party dependencies bloated iteration and masked API-level regressions, while naive per-frame squircle path drawing and eager blur captures caused visible D-pad input lag.

## Decisions & Invariants

### 1. Plain Java 8, zero Gradle, compiled directly against `android-28/android.jar`
- **Rule:** Keep the codebase pure Java 8 (`--source 8 --target 8`) with zero Gradle and zero external libraries. All builds MUST run through `halo/build.sh` (`aapt2 compile`/`link` with `--min-sdk-version 28 --target-sdk-version 28` -> `javac` with `platforms/android-28/android.jar` -> `d8 --min-api 28 --release` -> `zipalign` -> `apksigner`).
- **Rule:** Never introduce unguarded Android API > 28 symbols (such as `RenderEffect` or `Window.setBackgroundBlurRadius`); guard any newer API checks with `Build.VERSION.SDK_INT` (as in `Guard.java`) and verify `make build` against SDK 28, aligning with `ADR-001` <!-- SOURCE: sageox adr:docs/decisions/ADR-001-liquid-glass-invariants.md -->.
- **Why:** Deterministic ~second-scale builds, tiny APK footprint, and compile-time enforcement of Fire OS 7 compatibility.

### 2. GPU-first GLES30 `LiquidGlassGl` with exact CPU `MipPyramid` fallback
- **Rule:** `LiquidGlass.bakeFromSnapshot(...)` / `bakeInternal(...)` MUST clamp glass bake dimensions (`maxDim <= 480`) and dispatch `LiquidGlassGl.render(...)` (EGL14 + GLES30 `#version 300 es`) on the single-thread `LiquidGlass.EXECUTOR` with a `2.5s` `GlJob` timeout (transferring `cropBmp` ownership to the timed-out task for cleanup). Whenever GLES30 is unavailable or returns `null`, fall back seamlessly to `LiquidGlass.renderCpu(...)` using the 6-level (`MAX_LEVELS = 6`) box-downsampled `MipPyramid` (`sampleLod` + `CPU_FROST_TAPS = 8`) (PR #8, PR #13).
- **Why:** Delivers full optical refraction/dispersion on GLES30 hardware without crashing or dropping glass surfaces on ES 2.0-only TVs.

### 3. Pre-baked shared `TileLight` bitmaps and zero `onDraw()` allocations
- **Rule:** `AppTile.onDraw(Canvas)` MUST reuse pre-allocated `Paint` (`bmp`, `bmpFocus`, `light`) and `RectF rect`, never allocating objects or rasterizing live squircle paths on focus spring frames.
- **Rule:** `TileLight.get(w, h, radius, prism)` pre-bakes shared `rest`, `focus`, and `press` (`GridPanel.FOCUS_SCALE`) bitmaps (`prepareToDraw()`), `Art.round()` / `Art.sculpt()` pre-bake tile corners and glass sheen, and `AppTile` avoids endless idle sway animations (PR #32). `HomeActivity.snapRefreshTask` defers background blur capture until remote presses pause (`SNAP_IDLE_MS = 600`).
- **Why:** GPU rasterization of up to six squircle paths per tile per spring frame—and mid-navigation blur readbacks—stalled remote input on Fire TV GPUs.

### 4. Strict ~1.5 GB RAM bitmap recycling discipline
- **Rule:** Every transient or superseded bitmap MUST be recycled promptly once unreferenced: `Art` (`toScreen`, `round`, `fromBanner`, `dominantColor`), `LiquidGlass` (`cropBmp` and abandoned `GlJob` outputs), `WallpaperPicker` (`clearGrid()`, `clearSnapshot()`), and `HomeActivity` (`buildWallpaper` recycling `full`, `recycleBitmapSafe`, `onDestroy()`).
- **Why:** Prevents native heap exhaustion and GC pauses during wallpaper switches and overlay transitions on 1.5 GB RAM devices.

## Consequences & Non-Goals

- **Non-Goal:** Adding Gradle, Kotlin, Jetpack Compose, or external AAR dependencies; any new UI or shader feature is written in plain SDK 28 Java/GLES30.
- **Consequence:** CPU fallback renders `8` frost taps instead of the GPU shader's `32` taps to keep fallback latency bounded.

## Verification Checklist

1. Run `make build` and `bash -n halo/build.sh` and confirm zero warnings/errors against `platforms/android-28/android.jar`.
2. Inspect `AppTile.onDraw(Canvas)` and custom `onDraw` paths for zero heap/path allocations and confirm `TileLight` caches match tile dimensions.
3. Verify rapid D-pad navigation, repeated wallpaper changes, and overlay open/close cycles on-TV show smooth frame pacing and zero `OutOfMemoryError` / `AndroidRuntime` errors in `logcat`.
