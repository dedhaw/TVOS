# ADR-006: App Discovery, App Store Routing, and Icon Customization

- **Status:** Accepted
- **Date:** 2026-12-19
- **Context:** Codifies app discovery, store routing, and custom icon workflows introduced in PR #1 (`2c81e07`), expanded with the on-TV App Store and `IconPicker` in PR #16 (`b84f498`), and refined for Fire OS compatibility in PR #24 (`5c70215`).

## Context

Fire OS 7 TVs ship with competing Amazon launcher/store components and mixed-density Android TV banners or phone icons. Halo Home must present crisp 5:3 tvOS tiles offline, route "App Store" actions to a device-compatible storefront without trapping users in incompatible APK downloads, and let users replace low-res icons locally without touching `/system` or relying on a Mac tether.

## Decisions & Invariants

### 1. Supersampled discovery, launcher exclusions, and custom layout state (`AppRepo`)
- **Rule:**
  - `AppRepo.loadAll()` queries `CATEGORY_LEANBACK_LAUNCHER` plus non-system `CATEGORY_LAUNCHER` activities, appends synthetic `STORE_PKG` (`com.halo.tvhome.store`) and `SETTINGS_PKG` (`com.android.tv.settings`) entries, and skips `EXCLUDED` packages (`com.amazon.tv.launcher`, `tv.dumbtv.home`, `com.apple.airplay.amazon.airplay`).
  - Tile artwork MUST be supersampled to `artW >= 500` and `artH >= 300` (5:3 aspect, raised in PR #16 from PR #1's `440×264` floor) via `loadBestDrawable(...)` at `DisplayMetrics.DENSITY_XXXHIGH`, preferring `AdaptiveIconDrawable` / `VectorDrawable` or higher-area drawables (`banner` vs `icon`), flagging non-scalable `< 240` px sources in `lowResPkgs`, and rounding via `Art.round(...)`.
  - User `order` (`savedOrder()`/`saveOrder(...)`), `PRIORITY` dock slotting, `LAST` tail ordering, and `hidden()` (with one-time `KEY_HIDDEN_V2_MIGRATED` adding `com.amazon.venezia`, `dnsfilter.android`, and `APTOIDE_TV_PKG` to `DEFAULT_HIDDEN`) MUST persist in `SharedPreferences` (`"halo"`).
- **Why:** Prevents low-DPI TV icons from blurring under 1.18× focus scale, hides unwanted system/utility tiles without uninstalling packages, and preserves user layout across reloads.

### 2. Prefer Amazon Appstore (`ADEHomeActivity`) with Halo catalog fallback
- **Rule:** `HomeActivity.openAppStore()`, `HomeActivity.launchApp(AppEntry)`, and `AppRepo.add(...)` MUST prefer `com.amazon.venezia` targeting `com.amazon.venezia.ade.ADEHomeActivity` (`FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_RESET_TASK_IF_NEEDED`) whenever `resolveActivity(...)` succeeds, falling back to `AppStoreOverlay` (`AppCatalog` + `ApkInstaller` streaming 32 KB chunks into `PackageInstaller.Session`) only if the Fire TV store is absent or throws (PR #24).
- **Why:** Fire OS's Amazon Appstore filters listings against the TV's Android 9 (SDK 28) API level, ABI, and hardware features, avoiding incompatible sideloads while keeping `AppStoreOverlay` available for sideloaded TV essentials and LAN APK drops.

### 3. Icon customization (`IconPicker`, `IconFetcher`) and LAN drop lifecycle (`LanDropServer`)
- **Rule:**
  - `IconPicker` searches Apple's directory (`IconFetcher.search` via `normalizeQuery`, bounded to `MAX_DIM_PX = 512`), previews `Art.STYLE_LABELS` (`STYLE_AUTO`, `STYLE_BLEED`, `STYLE_CARD`, `STYLE_DARK_GLASS`), and writes PNGs to `getExternalFilesDir("icons")/<pkg>.png` with `KEY_STYLE_PREFIX` (`icon_style_`).
  - Both `IconPicker.showDropView()` (fixed-package icon-only mode) and `AppStoreOverlay.startDropServer()` (APK + icon drop) bind `LanDropServer` on port `8888` (falling back to `0`) and render `QrCode.encode(...)` for the LAN URL.
  - `HomeActivity.onPause()` MUST invoke `appStore.stopServer()` and `iconPicker.stopServer()` (alongside `close()`, `hideDropView()`, and leaving `TAB_DROP`) to close `ServerSocket` and call `clientPool.shutdownNow()`.
- **Why:** Ensures on-demand LAN upload servers never hold sockets, threads, or ports open after the user exits or backgrounds Halo Home.

## Consequences & Non-Goals

- **Consequences:** Custom icons survive app updates (`forget(pkg)` refreshes on change); `AppStoreOverlay` and `IconPicker` require no companion Mac script once deployed.
- **Non-Goals:** No automated silent APK installs without `REQUEST_INSTALL_PACKAGES` / framework `PackageInstaller` confirmation, and no background HTTP server daemon when overlays are closed.

## Verification Checklist
1. Verify `make build` compiles cleanly against `android-28/android.jar`.
2. Verify the App Store tile launches `ADEHomeActivity` on Fire OS 7 and falls back to `AppStoreOverlay` when unavailable.
3. Open `IconPicker`, preview an `IconFetcher` result and a `LanDropServer` QR upload, press HOME or Back, and confirm the port `8888` socket closes immediately.
