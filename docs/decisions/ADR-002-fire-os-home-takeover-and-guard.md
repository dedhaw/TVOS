# ADR-002: Fire OS 7 Home Takeover, Guard Cover, and DNS Filter Continuity

- **Status:** Accepted
- **Date:** 2026-12-19
- **Context:** Codifies the Fire OS 7 (Android 9, SDK 28) HOME-button takeover, zero-flash overlay guard, and `personalDNSfilter` continuity architecture established across PRs #3, #18, #19, and #34.

## Context

Fire OS 7 binds the `HOME` key to Amazon's protected launcher (`com.amazon.tv.launcher`) before any accessibility key filter sees it, and enforces `dm-verity` on `/system` and `/vendor`. Halo Home (`com.halo.tvhome`) must replace Amazon's launcher seamlessly across `HOME` presses, app exits, boots, and standby wakes without modifying protected partitions, breaking remote pairing (`com.amazon.vizzini`), or letting `personalDNSfilter` (`dnsfilter.android`) die silently under memory pressure.

## Decisions & Invariants

### 1. Intercept Amazon Home via `Guard` (`AccessibilityService`) without touching `/system` or `/vendor`
- **Rule:** Bind `Guard` (manifest label `Halo home button`) to `TYPE_WINDOW_STATE_CHANGED` for `com.amazon.tv.launcher` (`HomeActivity_vNext` / `HomeActivity`), `com.amazon.firehomestarter`, and `com.amazon.ftv.profilepicker` (PR #3), launching `HomeActivity` via an exact `AlarmManager.ELAPSED_REALTIME_WAKEUP` `PendingIntent` (`Guard.home`) with `alarm_manager_constants` `min_futurity=0` (configured by `Makefile`). Never run `adb remount`, `adb root`, or edit `/system` or `/vendor`, never rename `Halo home button` without updating `Makefile`, and keep `com.amazon.vizzini` untouched.
- **Why:** Writing `/system` or `/vendor` bricks `dm-verity` Fire TVs, `com.amazon.vizzini` is required for Fire TV remote pairing, and `system_server`-dispatched wakeup alarms bypass Android's 5-second app-switch delay and Fire OS standby holds.

### 2. Pre-warm an invisible `Guard` cover (`lp.alpha = 0f`) and ignore non-front window noise
- **Rule:** `Guard` keeps a `TYPE_ACCESSIBILITY_OVERLAY` `cover` view attached at `coverLp.alpha = 0f` (tinted with `COVER_FALLBACK_COLOR` or cached `guard_cover.jpg` via `Guard.setCoverBackdrop`), snapping it opaque immediately on Amazon Home events (`COVER_MAX_MS = 2500`), `ACTION_CLOSE_SYSTEM_DIALOGS` (`reason="homekey"`), and `Guard.preCover()` (`PRE_COVER_MAX_MS = 1200`, raised even when `HomeActivity.inFront` is true; PR #34). Ignore `OwnWindow.showsWhatIsInFront(...)` for the cover/stale `HomeActivity` events and `isAmazonTransientSubwindow(...)` inside `com.amazon.tv.launcher`, and gate `HomeActivity.scheduleHomeReveal` (`160L` fallback) with `hasWindowFocus()` before calling `Guard.shown()` (PR #34).
- **Why:** SurfaceFlinger culls the `alpha = 0f` overlay at zero idle cost while raising it in a single VSYNC (<16 ms), preventing any Amazon Fire TV Home flash before `HomeActivity` draws and holds focus.

### 3. Coalesce HOME transition bursts with leading + trailing debounce
- **Rule:** `HomeRetry` fires the first request (or any request after `QUIET_MS = 350` ms) at `0` ms delay and coalesces follow-up burst events to `now + QUIET_MS` (replacing PR #18's `500` ms trailing-only delay in PR #34). When HOME is pressed while `HomeActivity.inFront` is true, `Guard.onHomeKeyPressed()` calls `HomeActivity.pressHome()` (`resetHome(false)`) to return to the top row without a bounce loop (PR #19, PR #34).
- **Why:** Eliminates first-press launch lag while absorbing multi-window Fire OS HOME bursts.

### 4. Keep `personalDNSfilter` (`dnsfilter.android`) alive via `Filter` and `BootReceiver`
- **Rule:** Call `Filter.watch(this)` in `Guard.onServiceConnected()` and `BootReceiver.onReceive(...)` (gated on `UserManager.isUserUnlocked()`), and `Filter.wake(this)` in `HomeActivity.onResume()` and `BootReceiver` on `Filter.CHECK` (`INTERVAL_FIFTEEN_MINUTES`) alarms, sending an explicit broadcast to `dnsfilter.android/.BootUpReceiver` (via `RECEIVE_BOOT_COMPLETED`). Never run `am force-stop dnsfilter.android`.
- **Why:** Android does not restart a VPN service killed by `lmkd`; `BootUpReceiver` restarts `personalDNSfilter` invisibly if dead and no-ops if alive, whereas `am force-stop dnsfilter.android` leaves the VPN interface up with zero DNS filtering until reboot.

## Consequences / Non-Goals

- **Consequences:** Home takeover is 100% user-space and reversible (`Guard.amazon(Context)` calls `Guard.pause()` to yield to Amazon Home when requested; `debloat.sh` / `restore.sh` guard core packages including `com.amazon.vizzini`, `com.amazon.tv.launcher`, and `dnsfilter.android`).
- **Non-Goals:** Root/system-partition launcher replacement or intercepting `KEYCODE_HOME` via `dispatchKeyEvent` (Fire OS intercepts `HOME` prior to app key dispatch).

## Verification Checklist

1. `make build` compiles cleanly against `android-28/android.jar`.
2. After `make deploy`, `dumpsys accessibility` confirms `Halo home button` (`com.halo.tvhome/.Guard`) is bound and `alarm_manager_constants` has `min_futurity=0`.
3. Pressing HOME from apps, from standby wake, and while at Halo Home produces zero Amazon Home flash and no bounce loops.
4. `dumpsys activity service com.halo.tvhome/.Guard` and `adb shell logcat -d -t 30 AndroidRuntime:E *:S` show clean traces with zero crashes, and `dnsfilter.android` remains active across resumes and 15-minute `Filter.CHECK` alarms.
