package bms.player.beatoraja.input.keyboard;

import java.util.Arrays;

/**
 * Epoch-guarded, immediately-committed per-key FIFO for Windows Raw Input gameplay lane keys.
 *
 * Unlike KeyboardEventQueue, edges become visible to the polling thread immediately upon
 * WM_INPUT arrival without waiting for the render-thread GLFW publish boundary, while preserving
 * repeat suppression, held-key suppression across focus/overlay/IME boundaries, JIS dual-scancode
 * OR-release semantics, per-key duration chatter collapse, overflow safety, and global
 * chronological multi-lane draining.
 */
public final class RawKeyboardQueue {
    public static final int KEYS = WindowsRawKeyTranslator.GDX_KEY_COUNT;
    public static final int SCANCODES = WindowsRawKeyTranslator.SCANCODE_TABLE_SIZE;
    public static final int DEFAULT_CAPACITY = 256;

    private final int capacity;
    private final boolean[] events;
    private final long[] eventNanos;
    private final int[] head = new int[KEYS];
    private final int[] size = new int[KEYS];
    private final boolean[] enabled = new boolean[KEYS];

    private final boolean[] physicalHeldByScancode = new boolean[SCANCODES];
    private final int[] heldCountByKey = new int[KEYS];
    private final boolean[] suppressedUntilRelease = new boolean[KEYS];

    private long epoch = 1L;
    private boolean overflow;

    // Lightweight diagnostic counters (no hot-path allocations)
    private long eventsAccepted;
    private long eventsSuppressedRepeat;
    private long eventsSuppressedHeld;
    private long eventsDroppedEpoch;
    private long eventsDroppedDisabled;
    private long pollDelayCount;
    private long pollDelayTotalUs;
    private long pollDelayMaxUs;

    public RawKeyboardQueue() {
        this(DEFAULT_CAPACITY);
    }

    public RawKeyboardQueue(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity");
        this.capacity = capacity;
        this.events = new boolean[KEYS * capacity];
        this.eventNanos = new long[KEYS * capacity];
    }

    public synchronized long currentEpoch() {
        return epoch;
    }

    /**
     * Bumps the epoch, clears all pending events, resets physical tracking, and marks any keys
     * already physically held at activation time as suppressed until their physical release.
     */
    public synchronized long bumpEpochAndResetSuppressHeld(boolean[] osHeldByScancode,
            int[] scancodeToGdxKey, boolean[] glfwHeldByKey) {
        clearRingBuffers();
        epoch++;
        Arrays.fill(physicalHeldByScancode, false);
        Arrays.fill(heldCountByKey, 0);
        Arrays.fill(suppressedUntilRelease, false);

        if (osHeldByScancode != null && scancodeToGdxKey != null) {
            int limit = Math.min(SCANCODES, Math.min(osHeldByScancode.length, scancodeToGdxKey.length));
            for (int scan = 1; scan < limit; scan++) {
                if (!osHeldByScancode[scan]) continue;
                int key = scancodeToGdxKey[scan];
                if (key > 0 && key < KEYS) {
                    // Only suppress until physical release; do not inflate heldCountByKey across
                    // dual-scancode aliases (e.g. Backslash + Yen sharing one VK).
                    suppressedUntilRelease[key] = true;
                }
            }
        }
        if (glfwHeldByKey != null) {
            int limit = Math.min(KEYS, glfwHeldByKey.length);
            for (int key = 1; key < limit; key++) {
                if (glfwHeldByKey[key]) {
                    suppressedUntilRelease[key] = true;
                }
            }
        }
        return epoch;
    }

    /**
     * Configures assigned lane keys, bumps epoch to discard stale queued events, and seeds the
     * logical held baseline for enabled keys (matching KeyboardEventQueue.configure semantics).
     *
     * @return true if at least one valid gameplay lane key is enabled
     */
    public synchronized boolean configure(int[] assignments, long nowNanos) {
        Arrays.fill(enabled, false);
        boolean anyEnabled = false;
        if (assignments != null) {
            for (int key : assignments) {
                if (key > 0 && key < KEYS) {
                    enabled[key] = true;
                    anyEnabled = true;
                }
            }
        }
        clearRingBuffers();
        epoch++;
        seedLogicalState(nowNanos);
        return anyEnabled;
    }

    /**
     * Clears pending pre-song/pre-clear queued events on kbinput.clear() / setStartTime() while
     * preserving live physical held tracking and seeding logical held state at nowNanos.
     */
    public synchronized long clearPending(long nowNanos) {
        clearRingBuffers();
        epoch++;
        seedLogicalState(nowNanos);
        return epoch;
    }

    private void seedLogicalState(long nowNanos) {
        if (overflow) return;
        for (int key = 1; key < KEYS; key++) {
            if (!enabled[key]) continue;
            boolean logicalDown = heldCountByKey[key] > 0 && !suppressedUntilRelease[key];
            int slot = key * capacity;
            events[slot] = logicalDown;
            eventNanos[slot] = nowNanos;
            size[key] = 1;
        }
    }

    private void clearRingBuffers() {
        Arrays.fill(head, 0);
        Arrays.fill(size, 0);
    }

    /**
     * Offers a translated raw keyboard scancode edge from the Win32 WM_INPUT thread.
     * Tracks physical held state across all scancodes (even when temporarily disabled) so
     * repeat filtering and JIS dual-scancode aliases remain exact across reconfigurations.
     */
    public synchronized void offerRawScancode(int scancode, int gdxKey, boolean down,
            long arrivalNanos, long expectedEpoch) {
        if (overflow) return;
        if (expectedEpoch != epoch) {
            eventsDroppedEpoch++;
            return;
        }
        if (scancode <= 0 || scancode >= SCANCODES || gdxKey <= 0 || gdxKey >= KEYS) return;

        if (down) {
            if (physicalHeldByScancode[scancode]) {
                eventsSuppressedRepeat++;
                return;
            }
            physicalHeldByScancode[scancode] = true;
            int prevHeld = heldCountByKey[gdxKey];
            heldCountByKey[gdxKey] = prevHeld + 1;
            if (suppressedUntilRelease[gdxKey]) {
                eventsSuppressedHeld++;
                return;
            }
            if (prevHeld > 0) {
                return;
            }
            enqueueLocked(gdxKey, true, arrivalNanos);
        } else {
            boolean wasHeldScan = physicalHeldByScancode[scancode];
            if (wasHeldScan) {
                physicalHeldByScancode[scancode] = false;
                if (heldCountByKey[gdxKey] > 0) {
                    heldCountByKey[gdxKey]--;
                }
            }
            if (heldCountByKey[gdxKey] > 0) {
                // Another physical key mapped to the same GDX keycode (e.g. Backslash + Yen) is still held.
                return;
            }
            // Clear suppression and still enqueue UP so heldDigitsAtEntry or keystate can unblock cleanly.
            suppressedUntilRelease[gdxKey] = false;
            enqueueLocked(gdxKey, false, arrivalNanos);
        }
    }

    private void enqueueLocked(int key, boolean down, long arrivalNanos) {
        if (!enabled[key]) {
            eventsDroppedDisabled++;
            return;
        }
        if (size[key] == capacity) {
            overflow = true;
            return;
        }
        int slot = key * capacity + (head[key] + size[key]) % capacity;
        events[slot] = down;
        eventNanos[slot] = arrivalNanos;
        size[key]++;
        eventsAccepted++;
    }

    private int peekLocked(int key) {
        return overflow || key <= 0 || key >= KEYS || size[key] == 0 ? -1
                : events[key * capacity + head[key]] ? 1 : 0;
    }

    private void removeLocked(int key) {
        if (key <= 0 || key >= KEYS || size[key] == 0) return;
        head[key] = (head[key] + 1) % capacity;
        size[key]--;
    }

    /** Keep only the latest edge, and drop it too when it returns to the accepted state. */
    private void collapseLocked(int key, boolean current) {
        while (size[key] > 1) removeLocked(key);
        if (size[key] == 1 && events[key * capacity + head[key]] == current) removeLocked(key);
    }

    /**
     * Single-key poll matching KeyboardEventQueue.pollReady semantics (used e.g. for heldDigitsAtEntry
     * release probing and focused single-key tests).
     */
    public synchronized int pollReady(int key, boolean current, long nowMicro, long lastTimeMicro,
            int durationMs, long[] outEventNanos) {
        int value;
        while ((value = peekLocked(key)) != -1) {
            if ((value != 0) == current) {
                removeLocked(key);
                continue;
            }
            if (durationMs > 0 && lastTimeMicro != Long.MIN_VALUE
                    && nowMicro < lastTimeMicro + durationMs * 1000L) {
                collapseLocked(key, current);
                return peekLocked(key) == -1 ? -1 : -2;
            }
            if (outEventNanos != null && outEventNanos.length > 0) {
                outEventNanos[0] = eventNanos[key * capacity + head[key]];
            }
            removeLocked(key);
            return value;
        }
        return -1;
    }

    /**
     * Atomically selects and consumes the single earliest-timestamp eligible edge across all assigned
     * lanes, collapsing chatter on duration-deferred lanes. Zero allocations on the polling path.
     *
     * @return lane index (0..laneKeys.length-1) if an edge was consumed; -1 if no eligible edge remains.
     */
    public synchronized int pollEarliestReady(int[] laneKeys, boolean[] keystate, long[] lastEventTime,
            boolean[] skipLane, long nowMicro, long originMicro, int durationMs, long pollNowNanos,
            long[] outEventNanos, boolean[] outPressed, boolean[] outDeferred) {
        if (overflow || laneKeys == null) return -1;

        int bestLane = -1;
        long bestEffectiveMicro = Long.MAX_VALUE;
        long bestArrivalNanos = Long.MAX_VALUE;

        for (int i = 0; i < laneKeys.length; i++) {
            int key = laneKeys[i];
            if (key <= 0 || key >= KEYS || (skipLane != null && skipLane[i])) continue;

            boolean current = keystate[key];
            while (size[key] > 0 && events[key * capacity + head[key]] == current) {
                removeLocked(key);
            }
            if (size[key] == 0) continue;

            long lastTime = lastEventTime[key];
            long eligibleMicro = (durationMs > 0 && lastTime != Long.MIN_VALUE)
                    ? lastTime + durationMs * 1000L : Long.MIN_VALUE;
            if (eligibleMicro != Long.MIN_VALUE && nowMicro < eligibleMicro) {
                collapseLocked(key, current);
                if (size[key] > 0 && outDeferred != null && i < outDeferred.length) {
                    outDeferred[i] = true;
                }
                continue;
            }

            long rawNanos = eventNanos[key * capacity + head[key]];
            long rawMicro = Math.min(nowMicro, rawNanos / 1000L - originMicro);
            long effectiveMicro = eligibleMicro != Long.MIN_VALUE
                    ? Math.max(rawMicro, eligibleMicro) : rawMicro;
            if (effectiveMicro > nowMicro) effectiveMicro = nowMicro;

            if (bestLane == -1 || effectiveMicro < bestEffectiveMicro
                    || (effectiveMicro == bestEffectiveMicro && rawNanos < bestArrivalNanos)) {
                bestLane = i;
                bestEffectiveMicro = effectiveMicro;
                bestArrivalNanos = rawNanos;
            }
        }

        if (bestLane < 0) return -1;

        int key = laneKeys[bestLane];
        int slot = key * capacity + head[key];
        boolean pressed = events[slot];
        long rawNanos = eventNanos[slot];
        removeLocked(key);

        outPressed[0] = pressed;
        outEventNanos[0] = rawNanos;
        if (pollNowNanos > 0L && rawNanos > 0L && pollNowNanos >= rawNanos) {
            long delayUs = (pollNowNanos - rawNanos) / 1000L;
            pollDelayCount++;
            pollDelayTotalUs += delayUs;
            if (delayUs > pollDelayMaxUs) pollDelayMaxUs = delayUs;
        }
        return bestLane;
    }

    public synchronized boolean isOverflowed() {
        return overflow;
    }

    public synchronized Stats statsSnapshot() {
        return new Stats(eventsAccepted, eventsSuppressedRepeat, eventsSuppressedHeld,
                eventsDroppedEpoch, eventsDroppedDisabled, pollDelayCount, pollDelayTotalUs, pollDelayMaxUs);
    }

    public record Stats(long eventsAccepted, long eventsSuppressedRepeat, long eventsSuppressedHeld,
            long eventsDroppedEpoch, long eventsDroppedDisabled,
            long pollDelayCount, long pollDelayTotalUs, long pollDelayMaxUs) {
        public double meanPollDelayUs() {
            return pollDelayCount > 0 ? (double) pollDelayTotalUs / pollDelayCount : 0.0;
        }
    }
}
