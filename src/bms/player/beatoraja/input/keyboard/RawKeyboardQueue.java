package bms.player.beatoraja.input.keyboard;

import java.util.Arrays;
import java.util.function.LongSupplier;

/**
 * Session-epoch-guarded, immediately-committed per-key FIFO for Windows Raw Input gameplay lane keys.
 *
 * Unlike KeyboardEventQueue, edges become visible to the polling thread immediately upon
 * WM_INPUT arrival without waiting for the render-thread GLFW publish boundary, while preserving:
 * - Two-level epoch isolation: sessionEpoch drops events from dead focus/overlay/textmode sessions,
 *   while clearWatermarkNanos isolates pre-clear/pre-song judgments WITHOUT dropping in-flight
 *   physical state updates or causing stuck keys on cross-clear BREAK edges.
 * - Per-scancode OS auto-repeat filtering and dual-scancode alias OR-release (e.g. Backslash/Yen).
 * - Activation held-key suppression (without inflating heldCountByKey) + clean release unblock.
 * - Per-key duration chatter collapse, overflow safety, global chronological multi-lane draining,
 *   and zero-allocation raw-to-poll latency percentile tracking.
 */
public final class RawKeyboardQueue {
    public static final int KEYS = WindowsRawKeyTranslator.GDX_KEY_COUNT;
    public static final int SCANCODES = WindowsRawKeyTranslator.SCANCODE_TABLE_SIZE;
    public static final int DEFAULT_CAPACITY = 256;

    // Upper-bound histogram buckets in microseconds for zero-alloc raw->poll delay percentiles.
    static final long[] DELAY_BUCKET_UPPER_US = {
        50L, 100L, 250L, 500L, 750L, 1000L, 1500L, 2000L, 4000L, 8000L, Long.MAX_VALUE
    };

    private final int capacity;
    private final LongSupplier nanoClock;
    private final boolean[] events;
    private final long[] eventNanos;
    private final int[] head = new int[KEYS];
    private final int[] size = new int[KEYS];
    private final boolean[] enabled = new boolean[KEYS];

    private final boolean[] physicalHeldByScancode = new boolean[SCANCODES];
    private final boolean[] physicalHeldSuppressedByScancode = new boolean[SCANCODES];
    private final boolean[] suppressedByScancode = new boolean[SCANCODES];
    private final int[] unsuppressedHeldCountByKey = new int[KEYS];
    private final int[] suppressedHeldCountByKey = new int[KEYS];
    private final boolean[] suppressedUntilReleaseByKey = new boolean[KEYS];

    /** Incremented ONLY on focus/overlay/textmode/handle/close deactivation or reactivation. */
    private long sessionEpoch = 1L;
    /** Monotonic watermark set on clearPending()/configure(); isolates pre-clear judgment presses. */
    private long clearWatermarkNanos = Long.MIN_VALUE;
    private boolean overflow;

    // Lightweight diagnostic counters (no hot-path allocations)
    private long eventsAccepted;
    private long eventsSuppressedRepeat;
    private long eventsSuppressedHeld;
    private long eventsDroppedEpoch;
    private long eventsDroppedPreClear;
    private long eventsReconciledPreClearBreak;
    private long eventsDroppedDisabled;
    private long pollDelayCount;
    private long pollDelayTotalUs;
    private long pollDelayMaxUs;
    private final long[] pollDelayBuckets = new long[DELAY_BUCKET_UPPER_US.length];

    public RawKeyboardQueue() {
        this(DEFAULT_CAPACITY, System::nanoTime);
    }

    public RawKeyboardQueue(int capacity) {
        this(capacity, System::nanoTime);
    }

    RawKeyboardQueue(int capacity, LongSupplier nanoClock) {
        if (capacity < 1) throw new IllegalArgumentException("capacity");
        this.capacity = capacity;
        this.nanoClock = nanoClock != null ? nanoClock : System::nanoTime;
        this.events = new boolean[KEYS * capacity];
        this.eventNanos = new long[KEYS * capacity];
    }

    public synchronized long currentSessionEpoch() {
        return sessionEpoch;
    }

    /** Backwards-compatible alias for tests querying the active session epoch. */
    public synchronized long currentEpoch() {
        return sessionEpoch;
    }

    /**
     * Bumps sessionEpoch (hard focus/overlay/textmode boundary), clears all pending events, resets
     * physical tracking, and marks keys physically held at activation time as suppressed until release.
     */
    public synchronized long bumpEpochAndResetSuppressHeld(boolean[] osHeldByScancode,
            int[] scancodeToGdxKey, boolean[] glfwHeldByKey) {
        clearRingBuffers();
        sessionEpoch++;
        clearWatermarkNanos = Long.MIN_VALUE;
        Arrays.fill(physicalHeldByScancode, false);
        Arrays.fill(physicalHeldSuppressedByScancode, false);
        Arrays.fill(suppressedByScancode, false);
        Arrays.fill(unsuppressedHeldCountByKey, 0);
        Arrays.fill(suppressedHeldCountByKey, 0);
        Arrays.fill(suppressedUntilReleaseByKey, false);

        boolean[] hasScancodeSuppressionForKey = null;
        if (osHeldByScancode != null && scancodeToGdxKey != null) {
            hasScancodeSuppressionForKey = new boolean[KEYS];
            int limit = Math.min(SCANCODES, Math.min(osHeldByScancode.length, scancodeToGdxKey.length));
            for (int scan = 1; scan < limit; scan++) {
                if (!osHeldByScancode[scan]) continue;
                int key = scancodeToGdxKey[scan];
                if (key > 0 && key < KEYS) {
                    // Track suppression per physical scancode so releasing one alias (e.g. 0x2B)
                    // cannot prematurely unsuppress a still-held alias (e.g. 0x7D), while also
                    // avoiding inflated heldCountByKey on single-key shared-VK releases.
                    suppressedByScancode[scan] = true;
                    hasScancodeSuppressionForKey[key] = true;
                }
            }
        }
        if (glfwHeldByKey != null) {
            int limit = Math.min(KEYS, glfwHeldByKey.length);
            for (int key = 1; key < limit; key++) {
                if (glfwHeldByKey[key] && (hasScancodeSuppressionForKey == null || !hasScancodeSuppressionForKey[key])) {
                    suppressedUntilReleaseByKey[key] = true;
                }
            }
        }
        return sessionEpoch;
    }

    public synchronized boolean configureNow(int[] assignments) {
        return configure(assignments, nanoClock.getAsLong());
    }

    /**
     * Configures assigned lane keys, advances clearWatermarkNanos to discard stale queued events,
     * and seeds the logical held baseline for enabled keys (without dropping physical state tracking).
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
        advanceClearWatermarkLocked(nowNanos);
        seedLogicalStateLocked(clearWatermarkNanos);
        return anyEnabled;
    }

    public synchronized long clearPendingNow() {
        return clearPending(nanoClock.getAsLong());
    }

    /**
     * Clears pending pre-song/pre-clear queued events on kbinput.clear() / setStartTime() while
     * keeping sessionEpoch intact so in-flight BREAK packets reconcile physical state cleanly
     * instead of leaving keys stuck down.
     */
    public synchronized long clearPending(long nowNanos) {
        clearRingBuffers();
        advanceClearWatermarkLocked(nowNanos);
        seedLogicalStateLocked(clearWatermarkNanos);
        return sessionEpoch;
    }

    private void advanceClearWatermarkLocked(long nowNanos) {
        if (clearWatermarkNanos == Long.MIN_VALUE || nowNanos - clearWatermarkNanos > 0L) {
            clearWatermarkNanos = nowNanos;
        }
    }

    private void seedLogicalStateLocked(long baselineNanos) {
        if (overflow) return;
        for (int key = 1; key < KEYS; key++) {
            if (!enabled[key]) continue;
            boolean logicalDown = unsuppressedHeldCountByKey[key] > 0;
            int slot = key * capacity;
            events[slot] = logicalDown;
            eventNanos[slot] = baselineNanos;
            size[key] = 1;
        }
    }

    private void clearRingBuffers() {
        Arrays.fill(head, 0);
        Arrays.fill(size, 0);
    }

    /**
     * Offers a translated raw keyboard scancode edge from the Win32 WM_INPUT thread.
     *
     * Events from an obsolete focus/overlay/textmode sessionEpoch are dropped completely.
     * Events in the active sessionEpoch ALWAYS update physical scancode tracking so clearPending()
     * (e.g. setStartTime()) can never desynchronize held state or strand a held key; pre-clear
     * MAKE edges are discarded after updating physical state, while pre-clear BREAK edges reconcile
     * the baseline at clearWatermarkNanos so held keys release cleanly without phantom pre-song presses.
     */
    public synchronized void offerRawScancode(int scancode, int gdxKey, boolean down,
            long arrivalNanos, long expectedSessionEpoch) {
        if (overflow) return;
        if (expectedSessionEpoch != sessionEpoch) {
            eventsDroppedEpoch++;
            return;
        }
        if (scancode <= 0 || scancode >= SCANCODES || gdxKey <= 0 || gdxKey >= KEYS) return;

        boolean preClear = clearWatermarkNanos != Long.MIN_VALUE && arrivalNanos - clearWatermarkNanos < 0L;

        if (down) {
            if (physicalHeldByScancode[scancode]) {
                eventsSuppressedRepeat++;
                return;
            }
            physicalHeldByScancode[scancode] = true;
            boolean suppressed = suppressedByScancode[scancode] || suppressedUntilReleaseByKey[gdxKey];
            physicalHeldSuppressedByScancode[scancode] = suppressed;
            if (suppressed) {
                suppressedHeldCountByKey[gdxKey]++;
                eventsSuppressedHeld++;
                return;
            }
            int prevUnsuppressed = unsuppressedHeldCountByKey[gdxKey];
            unsuppressedHeldCountByKey[gdxKey] = prevUnsuppressed + 1;
            if (prevUnsuppressed > 0) {
                return;
            }
            if (preClear) {
                // Physical state updated, but do not leak a pre-song press into the cleared stream.
                eventsDroppedPreClear++;
                return;
            }
            enqueueLocked(gdxKey, true, arrivalNanos);
        } else {
            boolean wasHeldScan = physicalHeldByScancode[scancode];
            boolean wasSuppressedHeld = physicalHeldSuppressedByScancode[scancode];
            physicalHeldByScancode[scancode] = false;
            physicalHeldSuppressedByScancode[scancode] = false;
            suppressedByScancode[scancode] = false;
            if (wasHeldScan && !wasSuppressedHeld) {
                if (unsuppressedHeldCountByKey[gdxKey] > 0) {
                    unsuppressedHeldCountByKey[gdxKey]--;
                }
                if (unsuppressedHeldCountByKey[gdxKey] > 0) {
                    // Another active (unsuppressed) physical alias is still holding this key down.
                    return;
                }
                // Active logical press transitioned DOWN -> UP; never let a suppressed alias extend it.
            } else {
                if (wasHeldScan && suppressedHeldCountByKey[gdxKey] > 0) {
                    suppressedHeldCountByKey[gdxKey]--;
                }
                if (unsuppressedHeldCountByKey[gdxKey] > 0 || suppressedHeldCountByKey[gdxKey] > 0) {
                    // Either an active alias is still held or another observed suppressed alias remains down.
                    return;
                }
                suppressedUntilReleaseByKey[gdxKey] = false;
            }
            if (preClear) {
                eventsReconciledPreClearBreak++;
                reconcilePreClearReleaseLocked(gdxKey, clearWatermarkNanos);
                return;
            }
            enqueueLocked(gdxKey, false, arrivalNanos);
        }
    }

    /**
     * Reconciles an in-flight physical BREAK whose arrivalNanos preceded clearWatermarkNanos.
     * Replaces an unpolled synthetic DOWN baseline in-place (preventing phantom pre-song taps),
     * or enqueues UP at clearWatermarkNanos so a previously held key releases cleanly at t >= 0.
     */
    private void reconcilePreClearReleaseLocked(int key, long baselineNanos) {
        if (!enabled[key]) {
            eventsDroppedDisabled++;
            return;
        }
        int base = key * capacity;
        if (size[key] == 1 && events[base + head[key]] && eventNanos[base + head[key]] == baselineNanos) {
            events[base + head[key]] = false;
            return;
        }
        enqueueLocked(key, false, baselineNanos);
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
     * lanes, collapsing chatter on duration-deferred lanes (never dispatching early when
     * eligibleMicro > nowMicro). Zero allocations on the polling path.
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
            recordPollDelayLocked((pollNowNanos - rawNanos) / 1000L);
        }
        return bestLane;
    }

    private void recordPollDelayLocked(long delayUs) {
        pollDelayCount++;
        pollDelayTotalUs += delayUs;
        if (delayUs > pollDelayMaxUs) pollDelayMaxUs = delayUs;
        for (int i = 0; i < DELAY_BUCKET_UPPER_US.length; i++) {
            if (delayUs <= DELAY_BUCKET_UPPER_US[i]) {
                pollDelayBuckets[i]++;
                break;
            }
        }
    }

    public synchronized boolean isOverflowed() {
        return overflow;
    }

    public synchronized Stats statsSnapshot() {
        return new Stats(eventsAccepted, eventsSuppressedRepeat, eventsSuppressedHeld,
                eventsDroppedEpoch, eventsDroppedPreClear, eventsReconciledPreClearBreak,
                eventsDroppedDisabled, pollDelayCount, pollDelayTotalUs, pollDelayMaxUs,
                percentileUpperUsLocked(0.50), percentileUpperUsLocked(0.95), percentileUpperUsLocked(0.99));
    }

    private long percentileUpperUsLocked(double quantile) {
        if (pollDelayCount == 0L) return 0L;
        long target = Math.max(1L, (long) Math.ceil(pollDelayCount * quantile));
        long cumulative = 0L;
        for (int i = 0; i < pollDelayBuckets.length; i++) {
            cumulative += pollDelayBuckets[i];
            if (cumulative >= target) {
                long upper = DELAY_BUCKET_UPPER_US[i];
                return upper == Long.MAX_VALUE ? pollDelayMaxUs : upper;
            }
        }
        return pollDelayMaxUs;
    }

    public record Stats(long eventsAccepted, long eventsSuppressedRepeat, long eventsSuppressedHeld,
            long eventsDroppedEpoch, long eventsDroppedPreClear, long eventsReconciledPreClearBreak,
            long eventsDroppedDisabled, long pollDelayCount, long pollDelayTotalUs, long pollDelayMaxUs,
            long pollDelayP50UpperUs, long pollDelayP95UpperUs, long pollDelayP99UpperUs) {
        public double meanPollDelayUs() {
            return pollDelayCount > 0 ? (double) pollDelayTotalUs / pollDelayCount : 0.0;
        }
    }
}
