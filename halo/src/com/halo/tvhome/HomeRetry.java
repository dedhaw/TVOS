package com.halo.tvhome;

/** Coalesces a burst of HOME window events. Times are monotonic uptime. */
final class HomeRetry {
    /** Wait for Fire OS's repeated HOME transitions to settle before raising Halo again. */
    private static final long QUIET_MS = 500;
    private long lastRequest;
    private boolean pending;

    void request(long now) {
        pending = true;
        lastRequest = now;
    }

    /** Milliseconds until the pending attempt, or -1 when there is no request. */
    long delay(long now) {
        return pending ? Math.max(0, lastRequest + QUIET_MS - now) : -1;
    }

    boolean take(long now) {
        if (delay(now) != 0) return false;
        pending = false;
        return true;
    }

    void cancel() {
        pending = false;
    }

    /** Clears the pending request after Halo Home appears. */
    void reset() {
        pending = false;
    }
}
