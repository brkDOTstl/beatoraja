package bms.player.beatoraja.util;

import java.util.function.LongUnaryOperator;

/** Simulated clock: pacing, dynamic FPS updates, and how much of the waiting time is spent spinning. */
public final class FrameLimiterTest {
    private static final long MS = 1_000_000;

    private static final class Clock implements FrameLimiter.Time {
        long now = Long.MAX_VALUE - 700 * MS; // nanoTime may overflow
        long spun;
        int sleeps;
        LongUnaryOperator actual;
        Clock(LongUnaryOperator actual) { this.actual = actual; }
        @Override public long now() { return now; }
        @Override public void sleep(long nanos) { sleeps++; now += actual.applyAsLong(nanos); }
        @Override public void pause() { now += 1000; spun += 1000; }
    }

    private record Result(double spin, double meanMs, double maxMs, int late, int sleeps) {}

    private static Result run(FrameLimiter limiter, Clock clock, int fps, int frames, long work) {
        long period = fps > 0 ? 1_000_000_000L / fps : 0;
        long start = clock.now, previous = start, max = 0;
        int late = 0, sleeps = clock.sleeps;
        clock.spun = 0;
        for (int i = 0; i < frames; i++) {
            clock.now += work;
            limiter.await();
            long interval = clock.now - previous;
            max = Math.max(max, interval);
            if (period > 0 && interval > period + period / 10) late++;
            previous = clock.now;
        }
        double total = clock.now - start;
        return new Result(clock.spun / total, total / frames / MS, max / 1e6, late, clock.sleeps - sleeps);
    }

    public static void main(String[] args) {
        LongUnaryOperator mac = n -> n + n * 27 / 100;
        for (int fps : new int[] {60, 120, 240, 500, 1000}) {
            var clock = new Clock(mac);
            var limiter = new FrameLimiter(fps, clock, 1);
            run(limiter, clock, fps, 50, 300_000);
            var r = run(limiter, clock, fps, 2000, 300_000);
            check(Math.abs(r.meanMs - 1000.0 / fps) < 0.01 && r.late == 0, "Pacing at " + fps + ": " + r);
            check(r.sleeps == 2000 && r.spin < 0.08, "Mostly sleeping at " + fps + ": " + r);

            // One slow sleep: one late frame, no lasting change
            boolean[] slow = {true};
            clock.actual = n -> { if (slow[0]) { slow[0] = false; return 15 * MS; } return mac.applyAsLong(n); };
            r = run(limiter, clock, fps, 2000, 300_000);
            check(r.late <= 1 && r.sleeps >= 1980 && r.spin < 0.08, "One slow sleep at " + fps + ": " + r);

            // Many slow sleeps: stop sleeping so frames are on time, then recover within a few seconds
            clock.actual = n -> n + 15 * MS;
            r = run(limiter, clock, fps, 10 * fps, 300_000);
            check(r.late <= 9 + 11 || fps == 60, "Coarse timer avoided at " + fps + ": " + r);
            clock.actual = mac;
            run(limiter, clock, fps, 2 * fps, 300_000);
            r = run(limiter, clock, fps, 2000, 300_000);
            check(r.sleeps == 2000 && r.spin < 0.08 && r.late == 0, "Recovered at " + fps + ": " + r);
        }
        windows();
        windowsHighResTimerContract();
        windowsHighResTimerHostSmoke();
        slowFrames();
        interrupted();
        dynamicRuntimeUpdates();
        System.out.println("FrameLimiterTest passed");
    }

    /** Whole milliseconds that end at the next timer tick */
    private static void windows() {
        for (int fps : new int[] {60, 120, 240, 500}) {
            var clock = new Clock(null);
            clock.actual = n -> {
                check(n % MS == 0, "Whole milliseconds: " + n);
                long tick = MS - Math.floorMod(clock.now, MS);
                return n / MS * MS + tick;
            };
            var limiter = new FrameLimiter(fps, clock, MS);
            var r = run(limiter, clock, fps, 5000, 300_000);
            check(Math.abs(r.meanMs - 1000.0 / fps) < 0.02, "Windows pacing at " + fps + ": " + r);
            // A coarse timer must not stop the limiter from sleeping for good
            clock.actual = n -> 15 * MS;
            run(limiter, clock, fps, 5 * fps, 300_000);
            clock.actual = n -> n + 100_000;
            run(limiter, clock, fps, 2 * fps, 300_000);
            r = run(limiter, clock, fps, 1000, 300_000);
            check(r.sleeps == 1000, "Windows recovered at " + fps + ": " + r);
        }
    }

    private static void slowFrames() {
        var clock = new Clock(n -> n + 60_000);
        var limiter = new FrameLimiter(500, clock, 1);
        run(limiter, clock, 500, 100, 300_000);
        var r = run(limiter, clock, 500, 1000, 5 * MS);
        check(r.sleeps == 0 && r.meanMs < 5.001, "No wait when frames take too long: " + r);
        r = run(limiter, clock, 500, 1000, 300_000);
        check(r.meanMs > 1.99, "No catching up after slow frames: " + r);
        // Frames that use nearly the whole period: no pointless retries that delay them
        run(limiter, clock, 500, 1, 1_950_000);
        r = run(limiter, clock, 500, 3000, 1_950_000);
        check(r.sleeps == 0 && r.late == 0, "Short waits only spin: " + r);
    }

    private static void interrupted() {
        var clock = new Clock(n -> 0);
        var limiter = new FrameLimiter(500, clock, 1);
        var r = run(limiter, clock, 500, 1000, 300_000);
        check(Math.abs(r.meanMs - 2) < 0.01 && r.late == 0, "Sleeps that return at once: " + r);
    }

    private static void dynamicRuntimeUpdates() {
        var clock = new Clock(n -> n + 100_000);
        var limiter = new FrameLimiter(500, clock, 1);
        run(limiter, clock, 500, 50, 300_000);
        limiter.setFps(0);
        var unlimited = run(limiter, clock, 0, 200, 300_000);
        check(unlimited.sleeps == 0 && unlimited.spin == 0.0 && Math.abs(unlimited.meanMs - 0.3) < 0.001,
                "Setting fps=0 disables waiting immediately: " + unlimited);
        limiter.setFps(240);
        run(limiter, clock, 240, 20, 300_000);
        var capped = run(limiter, clock, 240, 500, 300_000);
        check(Math.abs(capped.meanMs - 1000.0 / 240) < 0.02 && capped.late == 0,
                "Re-enabling fps=240 paces cleanly without catch-up burst: " + capped);
    }

    private static void windowsHighResTimerContract() {
        // 1. Exact 100ns request granularity (not rounded to 0.5ms or 1ms) + clean idempotent close
        long[] lastDueTicks = { 0L };
        int[] waitCalls = { 0 };
        int[] closeCalls = { 0 };
        long[] nowRef = { 10_000_000L };
        int[] fallbackSleeps = { 0 };
        long[] lastFallbackNanos = { -1L };
        FrameLimiter.Time mockFallback = new FrameLimiter.Time() {
            @Override public long now() { return nowRef[0]; }
            @Override public void sleep(long nanos) { fallbackSleeps[0]++; lastFallbackNanos[0] = nanos; nowRef[0] += nanos; }
            @Override public void pause() { nowRef[0] += 1_000L; }
        };
        FrameLimiter.Win32TimerOps okOps = new FrameLimiter.Win32TimerOps() {
            @Override public long createHighResTimer() { return 0x1234L; }
            @Override public boolean setWaitableTimer(long handle, long dueTimeAddress) {
                check(handle == 0x1234L, "Expected exact handle");
                lastDueTicks[0] = org.lwjgl.system.MemoryUtil.memGetLong(dueTimeAddress);
                return true;
            }
            @Override public int waitForSingleObject(long handle, int timeoutMs) {
                waitCalls[0]++;
                int expectedTimeout = FrameLimiter.WindowsHighResTime.computeWaitTimeoutMs((-lastDueTicks[0]) * 100L);
                check(timeoutMs == expectedTimeout && timeoutMs >= 101 && timeoutMs <= 120,
                        "Wait timeout for 1.3456ms must be tightly bounded [101, 120] and equal ceil(ms)+100: got " + timeoutMs);
                nowRef[0] += (-lastDueTicks[0]) * 100L + 100_000L;
                return FrameLimiter.WindowsHighResTime.WAIT_OBJECT_0;
            }
            @Override public void closeHandle(long handle) { closeCalls[0]++; }
        };
        check(FrameLimiter.WindowsHighResTime.computeWaitTimeoutMs(100_000L) == 101, "0.1ms -> 101ms timeout");
        check(FrameLimiter.WindowsHighResTime.computeWaitTimeoutMs(1_000_000L) == 101, "1.0ms -> 101ms timeout");
        check(FrameLimiter.WindowsHighResTime.computeWaitTimeoutMs(1_500_000L) == 102, "1.5ms -> 102ms timeout");
        check(FrameLimiter.WindowsHighResTime.computeWaitTimeoutMs(500_000_000L) == 600, "500ms -> 600ms timeout");
        check(FrameLimiter.WindowsHighResTime.computeWaitTimeoutMs(Long.MAX_VALUE)
                == FrameLimiter.WindowsHighResTime.MAX_WAIT_TIMEOUT_MS, "Long.MAX_VALUE must clamp cleanly");
        var hiRes = new FrameLimiter.WindowsHighResTime(okOps, 0x1234L, mockFallback, false);
        check(hiRes.step(FrameLimiter.LEGACY_WINDOWS_STEP_NS) == FrameLimiter.HIGH_RES_WINDOWS_STEP_NS,
                "Active high-res timer must report 100ns step");
        hiRes.sleep(1_345_600L);
        check(lastDueTicks[0] == -13_456L, "Expected exact -13456 100ns ticks, got " + lastDueTicks[0]);
        check(waitCalls[0] == 1 && fallbackSleeps[0] == 0 && !hiRes.isDegraded(), "Normal wait must not degrade");
        hiRes.close();
        hiRes.close();
        check(closeCalls[0] == 1 && hiRes.isReleased() && hiRes.isDegraded(),
                "close() must release Win32 handle exactly once: " + closeCalls[0]);

        // 2. SetWaitableTimer returns false -> NEVER call WaitForSingleObject, sleep only remaining deadline
        int[] waitAfterFail = { 0 };
        int[] closeAfterFail = { 0 };
        fallbackSleeps[0] = 0;
        lastFallbackNanos[0] = -1L;
        nowRef[0] = 50_000_000L;
        FrameLimiter.Win32TimerOps setFailOps = new FrameLimiter.Win32TimerOps() {
            @Override public long createHighResTimer() { return 0x2222L; }
            @Override public boolean setWaitableTimer(long handle, long dueTimeAddress) {
                nowRef[0] += 400_000L; // 0.4ms elapsed before failing
                return false;
            }
            @Override public int waitForSingleObject(long handle, int timeoutMs) {
                waitAfterFail[0]++;
                return 0;
            }
            @Override public void closeHandle(long handle) { closeAfterFail[0]++; }
        };
        var setFailTimer = new FrameLimiter.WindowsHighResTime(setFailOps, 0x2222L, mockFallback, false);
        setFailTimer.sleep(1_500_000L);
        check(waitAfterFail[0] == 0, "WaitForSingleObject must NOT run when SetWaitableTimer fails");
        check(closeAfterFail[0] == 1 && setFailTimer.isDegraded(), "Set failure must close handle once and degrade");
        check(fallbackSleeps[0] == 1 && lastFallbackNanos[0] == 1_100_000L,
                "Fallback must sleep only remaining deadline (1.1ms), got " + lastFallbackNanos[0]);
        check(setFailTimer.step(FrameLimiter.HIGH_RES_WINDOWS_STEP_NS) == FrameLimiter.LEGACY_WINDOWS_STEP_NS,
                "Degraded timer must fall back to 1ms Windows step");
        setFailTimer.close();
        check(closeAfterFail[0] == 1, "Subsequent close() after degradation must not double-close");

        // 3. WaitForSingleObject returns non-zero after deadline passed -> close once, zero extra fallback sleep
        int[] closeAfterWaitErr = { 0 };
        fallbackSleeps[0] = 0;
        nowRef[0] = 90_000_000L;
        FrameLimiter.Win32TimerOps waitErrOps = new FrameLimiter.Win32TimerOps() {
            @Override public long createHighResTimer() { return 0x3333L; }
            @Override public boolean setWaitableTimer(long handle, long dueTimeAddress) { return true; }
            @Override public int waitForSingleObject(long handle, int timeoutMs) {
                nowRef[0] += 2_000_000L; // past 1.5ms deadline
                return 0xFFFFFFFF; // WAIT_FAILED
            }
            @Override public void closeHandle(long handle) { closeAfterWaitErr[0]++; }
        };
        var waitErrTimer = new FrameLimiter.WindowsHighResTime(waitErrOps, 0x3333L, mockFallback, false);
        waitErrTimer.sleep(1_500_000L);
        check(closeAfterWaitErr[0] == 1 && waitErrTimer.isDegraded(), "Wait failure must close handle once and degrade");
        check(fallbackSleeps[0] == 0, "Must not re-sleep when deadline already elapsed");
        waitErrTimer.close();
        check(closeAfterWaitErr[0] == 1, "No double-close on wait failure");

        // 4. FrameLimiter.close() suppresses await() native calls
        int[] postCloseSleeps = { 0 };
        FrameLimiter.Time countingTime = new FrameLimiter.Time() {
            long t = 0;
            @Override public long now() { return t; }
            @Override public void sleep(long nanos) { postCloseSleeps[0]++; t += nanos; }
            @Override public void pause() { t += 1000; }
        };
        var closedLimiter = new FrameLimiter(500, countingTime, 100L);
        closedLimiter.close();
        closedLimiter.await();
        check(postCloseSleeps[0] == 0 && closedLimiter.isClosed(), "Closed limiter must not sleep");

        // 5. System property toggle -Dbeatoraja.frameLimiter.highResTimer=false
        String prev = System.getProperty(FrameLimiter.HIGH_RES_TIMER_PROPERTY);
        try {
            System.setProperty(FrameLimiter.HIGH_RES_TIMER_PROPERTY, "false");
            check(!FrameLimiter.isHighResTimerEnabled(), "highResTimer=false must disable high-res timer");
            try (FrameLimiter legacy = FrameLimiter.createPlatformLimiter(500)) {
                check(!legacy.isClosed(), "Legacy platform limiter created");
            }
        } finally {
            if (prev == null) System.clearProperty(FrameLimiter.HIGH_RES_TIMER_PROPERTY);
            else System.setProperty(FrameLimiter.HIGH_RES_TIMER_PROPERTY, prev);
        }
    }

    private static void windowsHighResTimerHostSmoke() {
        if (!System.getProperty("os.name", "").startsWith("Win")) {
            return;
        }
        FrameLimiter.WindowsHighResTime realTimer = FrameLimiter.WindowsHighResTime.tryCreate();
        check(realTimer != null, "Expected Win32 high-res waitable timer on Windows 10 1803+/11 host");
        try (FrameLimiter limiter = new FrameLimiter(500, realTimer, FrameLimiter.HIGH_RES_WINDOWS_STEP_NS)) {
            for (int i = 0; i < 20; i++) {
                limiter.await();
            }
            check(!realTimer.isDegraded(), "Real Win32 high-res timer must not degrade during normal 500fps waits");
            check(realTimer.step(FrameLimiter.LEGACY_WINDOWS_STEP_NS) == FrameLimiter.HIGH_RES_WINDOWS_STEP_NS,
                    "Real Win32 high-res timer must maintain 100ns request step");
        }
        check(realTimer.isReleased(), "Real Win32 high-res timer must release handle on close()");
        realTimer.close(); // idempotent double-close check
    }

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
