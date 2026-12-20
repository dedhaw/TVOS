# ADR-008: Now Playing Backdrop State Derives from `artKey`, Not Animation Callbacks

- **Status:** Accepted
- **Date:** 2026-12-19
- **Context:** Fixes the Spotify album-art backdrop staying stuck on the home screen after playback stops. Amends [ADR-007](ADR-007-art-mode-now-playing-and-focus-navigation.md) §2 <!-- SOURCE: sageox adr:docs/decisions/ADR-007-art-mode-now-playing-and-focus-navigation.md --> and aligns with [ADR-001](ADR-001-liquid-glass-invariants.md) <!-- SOURCE: sageox adr:docs/decisions/ADR-001-liquid-glass-invariants.md -->.

## Context

`HomeActivity` draws the backdrop with two stacked `ImageView`s: `bgSharp` (the wallpaper, below) and `bgArt` (the Now Playing artwork, above). `onArtwork(Bitmap)` sets `artKey`, and the glass (dock, top pills, clock digits) is rebuilt from `bgArt` when `artKey != null`, or from `wallpaper` otherwise.

The two layers were only put into their final state inside `ViewPropertyAnimator.withEndAction(...)`:

- `onArtwork(null)` faded `bgArt` to alpha 0 over 450 ms and cleared its drawable in the end action.
- `applyArt()`'s crossfade put the *old* artwork into `bgSharp`. Its end action restored `bgSharp` to the wallpaper and hid it.

Android does not run `withEndAction` when an animation is cancelled. `ensureBackdropVisible()` (called when HOME is pressed), `restoreHomeFromInputsImmediate()`, `onInputsExited` and `onLiveVideoChanged` all call `bgArt.animate().cancel()`. Stopping music and pressing HOME within about half a second therefore left `bgArt` at full alpha, holding the cover forever. Meanwhile `artKey == null`, so every glass surface showed the real wallpaper over a different picture. On the TV this was the album art "stuck everywhere" with no Now Playing card, under orange Mona Lisa glass.

## Decisions & Invariants

### 1. One canonical backdrop state per `artKey`
- **Rule:** `HomeActivity.settleArtBackdrop()` is the single place that defines what `bgArt` and `bgSharp` hold at rest:

  | State | `bgArt` | `bgSharp` |
  |---|---|---|
  | `artKey == null` | alpha 0, drawable cleared | `wallpaper`, visible, alpha 1 |
  | `artKey != null`, art built | artwork, visible, alpha 1 | `wallpaper`, invisible |
  | `artKey != null`, art still building | alpha 0 | `wallpaper`, visible, alpha 1 |
  | live HDMI input (`inputsActive && inputsLive`) | as above, alpha 0 | as above, alpha 0 |

- **Why:** The glass already derives from `artKey`. The pixels behind the glass must derive from the same source, or they drift apart whenever a transition is interrupted.

### 2. Animations are decoration; settling is mandatory
- **Rule:** Code that cancels a `bgArt`/`bgSharp` animation MUST call `settleArtBackdrop()` before starting any new fade. Fade end actions also call `settleArtBackdrop()` and do not duplicate cleanup. Interrupted and finished transitions then converge on the same state.
- **Why:** On Fire OS, HOME presses, input switches, live-video changes and media callbacks interleave freely. Correctness cannot depend on a 450 ms animation surviving to its end.

### 3. Unchanged from ADR-007
- Placeholder filtering (`< 300` px), `artKey(Bitmap)` deduplication, the two-entry `artCache`, and dropping stale worker results all still apply.

## Consequences & Non-Goals

- **Consequences:** An interrupted transition snaps to its end state instead of finishing its fade. This is visible only when HOME or an input switch lands mid-fade, and it is far better than a stuck backdrop.
- **Non-Goals:** This changes neither when the Now Playing card shows (`NowPlayingCard.refresh()` / `isRemote()`) nor how the artwork is fetched or blurred.

## Verification Checklist
1. `make build` succeeds against `android-28/android.jar`.
2. Play Spotify, open the Spotify app, stop or let playback end, and press HOME right away. The home screen shows the wallpaper, and the glass matches it.
3. Play, pause, resume and skip tracks from the home screen. The artwork crossfades, and the glass follows the visible picture.
4. With music playing, open TV Inputs, select a live HDMI input, then return. The artwork backdrop comes back, or the wallpaper if playback ended meanwhile.
5. `adb logcat -d AndroidRuntime:E *:S` shows no crashes.
6. `make e2e` runs `tests/e2e/specs/now-playing-backdrop.spec.ts` (Playwright Test runner driving the TV over adb). It automates step 2. It fails on the pre-fix build (backdrop diff ≈ 35 against the wallpaper) and passes with `settleArtBackdrop()`.
