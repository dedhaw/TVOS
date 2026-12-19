package com.halo.tvhome;

/**
 * Leading-edge + trailing-edge coalescer for HOME window event bursts. Times are monotonic uptime.
 *
 * <p>The first request (or any request at least {@link #QUIET_MS} after the last launch) fires
 * immediately (0 ms delay) so Halo Home appears without waiting. Follow-up events within the burst
 * window coalesce to the trailing edge after {@link #QUIET_MS} of quiet.
 */
final class HomeRetry {
    /** Cooldown / trailing-edge quiet window for Fire OS HOME transition bursts. */
    static final long QUIET_MS = 350;
    private long lastLaunch = Long.MIN_VALUE;
    private long settleAt = Long.MIN_VALUE;
    private boolean pending;

    void request(long now) {
        pending = true;
        if (lastLaunch == Long.MIN_VALUE || (now - lastLaunch >= QUIET_MS && now >= settleAt)) {
            settleAt = now;
        } else {
            settleAt = now + QUIET_MS;
        }
    }

    /** Milliseconds until the pending attempt, or -1 when there is no request. */
    long delay(long now) {
        return pending ? Math.max(0, settleAt - now) : -1;
    }

    boolean take(long now) {
        if (delay(now) != 0) return false;
        pending = false;
        lastLaunch = now;
        return true;
    }

    /** Records an external launch so any burst events immediately following it are coalesced. */
    void markLaunched(long now) {
        pending = false;
        lastLaunch = now;
    }

    void cancel() {
        pending = false;
    }

    /** Clears pending state and launch history so the next request fires immediately. */
    void reset() {
        pending = false;
        lastLaunch = Long.MIN_VALUE;
        settleAt = Long.MIN_VALUE;
    }
}
