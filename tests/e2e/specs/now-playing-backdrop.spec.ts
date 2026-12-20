import { test, expect } from '@playwright/test';
import { decode, isInstalled, key, mediaState, screenshot, shell, sleep, viewVisible, regionMeanDiff, Rect } from '../lib/tv';

// Regression for docs/decisions/ADR-008-now-playing-backdrop-state-from-artkey.md:
// the album-art backdrop must not stick when Spotify stops and HOME lands inside the 450 ms art fade-out.

const SPOTIFY = 'com.spotify.tv.android';
const KEY_HOME = 3;
const KEY_MEDIA_PLAY = 126;
const STATE_PLAYING = 3;
// Right side, away from clock, card, dock and top pills (1920x1080 coordinates).
const REGION: Rect = { x: 1450, y: 200, w: 400, h: 500 };

async function homeAndSettle(ms = 4000) {
  key(KEY_HOME);
  await sleep(ms);
}

test('album art backdrop does not stick after Spotify stops and HOME is pressed mid-fade', async ({}, testInfo) => {
  test.skip(!isInstalled(SPOTIFY), `${SPOTIFY} is not installed`);

  try {
    await homeAndSettle();
    if (mediaState(SPOTIFY) === STATE_PLAYING) {
      shell(`am force-stop ${SPOTIFY}`);
      await homeAndSettle();
    }
    const baselineBuf = screenshot();
    const baseline = decode(baselineBuf);
    await testInfo.attach('baseline', { body: baselineBuf, contentType: 'image/png' });

    shell(`am start -n ${SPOTIFY}/.SpotifyTVActivity`);
    await sleep(8000);
    key(KEY_MEDIA_PLAY);
    let playing = false;
    for (let i = 0; i < 20 && !playing; i++) {
      await sleep(500);
      playing = mediaState(SPOTIFY) === STATE_PLAYING;
    }
    test.skip(!playing, 'Spotify never started playing (not logged in?)');

    await homeAndSettle();
    const playingBuf = screenshot();
    const playingImg = decode(playingBuf);
    await testInfo.attach('playing', { body: playingBuf, contentType: 'image/png' });
    expect(viewVisible('NowPlayingCard'), 'NowPlayingCard visible while playing').toBe(true);
    expect(regionMeanDiff(baseline, playingImg, REGION), 'art backdrop differs from wallpaper').toBeGreaterThan(12);

    // Re-open Spotify, then stop it and press HOME inside the 450 ms art fade-out.
    shell(`am start -n ${SPOTIFY}/.SpotifyTVActivity`);
    await sleep(2000);
    shell(`am force-stop ${SPOTIFY}`);
    key(KEY_HOME);
    await sleep(4000);
    const afterBuf = screenshot();
    const after = decode(afterBuf);
    await testInfo.attach('after', { body: afterBuf, contentType: 'image/png' });

    expect(viewVisible('NowPlayingCard'), 'NowPlayingCard hidden after stop').toBe(false);
    expect(regionMeanDiff(baseline, after, REGION), 'backdrop back to wallpaper').toBeLessThan(8);
    expect(regionMeanDiff(playingImg, after, REGION), 'backdrop changed from playing state').toBeGreaterThan(12);
  } finally {
    try {
      shell(`am force-stop ${SPOTIFY}`);
      key(KEY_HOME);
    } catch {
      /* best effort cleanup */
    }
  }
});
