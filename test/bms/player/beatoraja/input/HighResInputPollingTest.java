package bms.player.beatoraja.input;

import bms.player.beatoraja.PlayModeConfig.ControllerConfig;
import bms.player.beatoraja.input.controller.BMControllerInputProcessor;
import bms.player.beatoraja.input.controller.BMControllerInputProcessor.BMKeys;
import com.badlogic.gdx.controllers.Controller;
import com.badlogic.gdx.controllers.ControllerListener;
import com.badlogic.gdx.controllers.ControllerMapping;
import com.badlogic.gdx.controllers.ControllerPowerLevel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Verifies Phase 2A high-resolution input polling cadence, stall clamp, handle lifecycle, and legacy opt-out. */
public final class HighResInputPollingTest {

    public static void main(String[] args) throws Exception {
        testDeterministicDriftFreeCadenceAndStallClamp();
        testEarlyWakeupLoopsUntilDeadline();
        testPacerClosedOnWorkerThreadEvenOnPollFailure();
        testPropertyParsingAndOptOut();
        testAnalogScratchV1V2PollRateInvariance();
        testRealPlatformPacerLifecycleAndCadence();
        System.out.println("HighResInputPollingTest passed (1000Hz cadence, early-wakeup guard, stall clamp, analog scratch rate invariance, worker-owned handle lifecycle, opt-out)");
    }

    private static void testDeterministicDriftFreeCadenceAndStallClamp() throws Exception {
        final long period = 1_000_000L; // 1000 Hz
        final AtomicLong clock = new AtomicLong(10_000_000L);
        final List<Long> pollTimes = new ArrayList<>();
        final CountDownLatch done = new CountDownLatch(6);
        final AtomicInteger closedCount = new AtomicInteger();
        final AtomicReference<Thread> openThread = new AtomicReference<>();
        final AtomicReference<Thread> closeThread = new AtomicReference<>();

        HighResPacer fakePacer = new HighResPacer() {
            @Override
            public void waitUntil(long deadlineNanos, BooleanSupplier stopping) {
                // Jump clock cleanly to deadline; on tick 3 simulate a 15ms OS stall to verify burst clamp
                if (pollTimes.size() == 3) {
                    clock.set(deadlineNanos + 15_000_000L);
                } else {
                    clock.set(deadlineNanos);
                }
            }

            @Override
            public void close() {
                closeThread.set(Thread.currentThread());
                closedCount.incrementAndGet();
            }
        };

        var workerRef = new AtomicReference<Thread>();
        var loop = new InputPollingThread(() -> {
            long t = clock.get();
            synchronized (pollTimes) {
                if (pollTimes.size() < 6) {
                    pollTimes.add(t);
                    done.countDown();
                }
            }
        }, () -> { }, task -> {
            Thread th = new Thread(task, "TestHighResPoll");
            workerRef.set(th);
            return th;
        }, clock::get, () -> {
            openThread.set(Thread.currentThread());
            return fakePacer;
        }, period, 2000);

        loop.start();
        check(done.await(5, TimeUnit.SECONDS), "Expected 6 polls");
        loop.close();

        check(openThread.get() == workerRef.get(), "Pacer must be opened on worker thread");
        check(closeThread.get() == workerRef.get(), "Pacer must be closed on worker thread");
        check(closedCount.get() == 1, "Pacer must be closed exactly once, got " + closedCount.get());

        // Verify strict 1ms ticks before stall: 10ms, 11ms, 12ms
        check(pollTimes.get(0) == 10_000_000L, "Initial poll at start time");
        check(pollTimes.get(1) == 11_000_000L, "Second poll at +1ms, got " + pollTimes.get(1));
        check(pollTimes.get(2) == 12_000_000L, "Third poll at +2ms, got " + pollTimes.get(2));
        // Poll 3 ran after 15ms stall at 28ms; stall clamp must jump nextDeadline to 29ms (NOT burst 15 back-to-back polls!)
        check(pollTimes.get(3) == 28_000_000L, "Stalled poll at 28ms, got " + pollTimes.get(3));
        check(pollTimes.get(4) == 29_000_000L, "Post-stall poll clamped to +1ms (29ms), got " + pollTimes.get(4));
        check(pollTimes.get(5) == 30_000_000L, "Subsequent poll stays at +1ms (30ms), got " + pollTimes.get(5));
    }

    private static void testEarlyWakeupLoopsUntilDeadline() throws Exception {
        final long period = 1_000_000L;
        final AtomicLong clock = new AtomicLong(10_000_000L);
        final AtomicInteger waitCalls = new AtomicInteger();
        final List<Long> pollTimes = new ArrayList<>();
        final CountDownLatch done = new CountDownLatch(3);

        HighResPacer earlyPacer = new HighResPacer() {
            @Override
            public void waitUntil(long deadlineNanos, BooleanSupplier stopping) {
                waitCalls.incrementAndGet();
                // Simulate premature parkNanos wakeups advancing only 300us at a time
                long next = clock.get() + 300_000L;
                clock.set(Math.min(next, deadlineNanos));
            }

            @Override
            public void close() { }
        };

        var loop = new InputPollingThread(() -> {
            long t = clock.get();
            synchronized (pollTimes) {
                if (pollTimes.size() < 3) {
                    pollTimes.add(t);
                    done.countDown();
                }
            }
        }, () -> { }, task -> new Thread(task, "TestEarlyWake"), clock::get, () -> earlyPacer, period, 2000);

        loop.start();
        check(done.await(5, TimeUnit.SECONDS), "Expected 3 polls despite premature wakeups");
        loop.close();

        // Poll 0 runs immediately at 10.0ms; polls 1 and 2 must NOT fire prematurely at 10.3ms or 10.6ms!
        check(pollTimes.get(0) == 10_000_000L, "Initial poll at 10.0ms");
        check(pollTimes.get(1) >= 11_000_000L - HighResPacer.EARLY_TOLERANCE_NANOS,
                "Poll 1 fired early on premature wakeup: " + pollTimes.get(1));
        check(pollTimes.get(2) >= 12_000_000L - HighResPacer.EARLY_TOLERANCE_NANOS,
                "Poll 2 fired early on premature wakeup: " + pollTimes.get(2));
        check(waitCalls.get() >= 6,
                "Expected multiple waitUntil calls across premature wakeups, got " + waitCalls.get());
    }

    private static void testAnalogScratchV1V2PollRateInvariance() throws Exception {
        System.clearProperty(BMControllerInputProcessor.TIME_BASED_ANALOG_SCRATCH_PROPERTY);
        int threshold = 100; // V1 nominal ~50ms, V2 nominal ~100ms
        for (int mode : new int[] { ControllerConfig.ANALOG_SCRATCH_VER_1, ControllerConfig.ANALOG_SCRATCH_VER_2 }) {
            long rel500 = measureScratchReleaseMicros(mode, threshold, 2000L);
            long rel1000 = measureScratchReleaseMicros(mode, threshold, 1000L);
            long rel2000 = measureScratchReleaseMicros(mode, threshold, 500L);
            long expectedMin = mode == ControllerConfig.ANALOG_SCRATCH_VER_1 ? 50_000L : 100_000L;
            check(rel500 >= expectedMin && rel1000 >= expectedMin && rel2000 >= expectedMin,
                    "Scratch mode " + mode + " released too early: 500Hz=" + rel500 + " 1000Hz=" + rel1000 + " 2000Hz=" + rel2000);
            // Release time must stay invariant across 500Hz / 1000Hz / 2000Hz within one coarse 500Hz poll step (<= 2ms)!
            check(Math.abs(rel1000 - rel2000) <= 1000L,
                    "Scratch mode " + mode + " drifted between 1000Hz (" + rel1000 + "us) and 2000Hz (" + rel2000 + "us)");
            check(Math.abs(rel1000 - rel500) <= 2000L,
                    "Scratch mode " + mode + " drifted between 1000Hz (" + rel1000 + "us) and 500Hz (" + rel500 + "us)");
            System.out.printf("  Analog scratch V%d (threshold=%d) release: 500Hz=%.1fms, 1000Hz=%.1fms, 2000Hz=%.1fms%n",
                    scratchVersion(mode), threshold, rel500 / 1000.0, rel1000 / 1000.0, rel2000 / 1000.0);
        }
    }

    private static int scratchVersion(int mode) {
        return mode == ControllerConfig.ANALOG_SCRATCH_VER_1 ? 1 : 2;
    }

    private static long measureScratchReleaseMicros(int scratchMode, int threshold, long stepUs) throws Exception {
        long continuous = measureScratchReleaseMicros(scratchMode, threshold, stepUs, false);
        long acrossStart = measureScratchReleaseMicros(scratchMode, threshold, stepUs, true);
        check(acrossStart == continuous, "Song start changed scratch V" + scratchVersion(scratchMode)
                + " at " + stepUs + " us: expected " + continuous + ", got " + acrossStart);
        return continuous;
    }

    private static long measureScratchReleaseMicros(int scratchMode, int threshold, long stepUs, boolean startSong)
            throws Exception {
        final float[] axisValue = { 0.0f };
        Controller fakeController = new Controller() {
            @Override public boolean getButton(int buttonCode) { return false; }
            @Override public float getAxis(int axisCode) { return axisCode == 0 ? axisValue[0] : 0f; }
            @Override public String getName() { return "FakeTurntable"; }
            @Override public String getUniqueId() { return "fake-tt"; }
            @Override public int getMinButtonIndex() { return 0; }
            @Override public int getMaxButtonIndex() { return 0; }
            @Override public int getAxisCount() { return 1; }
            @Override public boolean isConnected() { return true; }
            @Override public boolean canVibrate() { return false; }
            @Override public boolean isVibrating() { return false; }
            @Override public void startVibration(int duration, float strength) { }
            @Override public void cancelVibration() { }
            @Override public boolean supportsPlayerIndex() { return false; }
            @Override public int getPlayerIndex() { return PLAYER_IDX_UNSET; }
            @Override public void setPlayerIndex(int playerIndex) { }
            @Override public ControllerMapping getMapping() { return null; }
            @Override public ControllerPowerLevel getPowerLevel() { return ControllerPowerLevel.POWER_UNKNOWN; }
            @Override public void addListener(ControllerListener listener) { }
            @Override public void removeListener(ControllerListener listener) { }
        };

        final boolean[] keyStates = new boolean[16];
        final long[] releaseMicro = { -1L };
        ScratchCaptureInput input = KeyboardQueueTestSupport.allocate(ScratchCaptureInput.class);
        input.keyStates = keyStates;
        input.releaseMicro = releaseMicro;

        ControllerConfig cfg = new ControllerConfig();
        cfg.setName("FakeTurntable");
        cfg.setDuration(0);
        cfg.setJKOC(false);
        cfg.setAnalogScratch(true);
        cfg.setAnalogScratchMode(scratchMode);
        cfg.setAnalogScratchThreshold(threshold);
        int[] assign = new int[9];
        java.util.Arrays.fill(assign, -1);
        assign[7] = BMKeys.AXIS1_PLUS;
        assign[8] = BMKeys.AXIS1_MINUS;
        cfg.setKeyAssign(assign);

        BMControllerInputProcessor proc = new BMControllerInputProcessor(input, "FakeTurntable", fakeController, cfg);
        proc.setEnable(true);

        // Move once and hold still. Optionally change from uptime to chart time 10 ms later.
        long moveStart = startSong ? 60_000_000L : 10_000L;
        proc.poll(0L);
        axisValue[0] = 0.125f;
        proc.poll(moveStart);
        check(keyStates[7], "Scratch V" + scratchVersion(scratchMode) + " should activate on 0->0.125 movement");
        long origin = 0L;
        for (long t = moveStart + stepUs; t <= moveStart + 300_000L; t += stepUs) {
            if (startSong && t == moveStart + 10_000L) {
                origin = t;
                KeyboardQueueTestSupport.set(input, BMSPlayerInputProcessor.class, "starttime", origin);
                proc.clear();
            }
            proc.poll(t - origin);
            if (releaseMicro[0] >= 0) {
                return releaseMicro[0] + origin - moveStart;
            }
        }
        throw new AssertionError("Scratch V" + scratchVersion(scratchMode) + " never released within 300ms (stepUs=" + stepUs + ")");
    }

    private static void testPacerClosedOnWorkerThreadEvenOnPollFailure() throws Exception {
        final AtomicInteger closedCount = new AtomicInteger();
        final AtomicInteger releasedCount = new AtomicInteger();
        final AtomicReference<Thread> workerRef = new AtomicReference<>();
        final AtomicReference<Thread> closeThread = new AtomicReference<>();

        HighResPacer fakePacer = new HighResPacer() {
            @Override public void waitUntil(long deadlineNanos, BooleanSupplier stopping) { }
            @Override public void close() {
                closeThread.set(Thread.currentThread());
                closedCount.incrementAndGet();
            }
        };

        var loop = new InputPollingThread(() -> {
            throw new IllegalStateException("Simulated poll error");
        }, releasedCount::incrementAndGet, task -> {
            Thread th = new Thread(task, "TestFailPoll");
            workerRef.set(th);
            return th;
        }, System::nanoTime, () -> fakePacer, 1_000_000L, 2000);

        loop.start();
        workerRef.get().join(5000);
        loop.close();

        check(!workerRef.get().isAlive(), "Worker thread must exit on failure");
        check(closedCount.get() == 1 && closeThread.get() == workerRef.get(),
                "Pacer must still close once on worker thread after poll failure");
        check(releasedCount.get() == 1, "Device release must still run once after failure");
    }

    private static void testPropertyParsingAndOptOut() {
        try {
            System.clearProperty(InputPollingThread.HIGH_RES_POLLING_PROPERTY);
            System.clearProperty(InputPollingThread.POLL_HZ_PROPERTY);
            check(InputPollingThread.isHighResPollingEnabled(), "High-res polling enabled by default");
            check(InputPollingThread.configuredPollHz() == 1000, "Default poll rate is 1000Hz");

            System.setProperty(InputPollingThread.HIGH_RES_POLLING_PROPERTY, "false");
            check(!InputPollingThread.isHighResPollingEnabled(), "Opt-out disables high-res polling");

            System.setProperty(InputPollingThread.POLL_HZ_PROPERTY, "50");
            check(InputPollingThread.configuredPollHz() == InputPollingThread.MIN_POLL_HZ, "Clamp below min Hz");
            System.setProperty(InputPollingThread.POLL_HZ_PROPERTY, "99999");
            check(InputPollingThread.configuredPollHz() == InputPollingThread.MAX_POLL_HZ, "Clamp above max Hz");
            System.setProperty(InputPollingThread.POLL_HZ_PROPERTY, "not-a-number");
            check(InputPollingThread.configuredPollHz() == InputPollingThread.DEFAULT_POLL_HZ, "Fallback on invalid Hz");
        } finally {
            System.clearProperty(InputPollingThread.HIGH_RES_POLLING_PROPERTY);
            System.clearProperty(InputPollingThread.POLL_HZ_PROPERTY);
        }
    }

    private static void testRealPlatformPacerLifecycleAndCadence() throws Exception {
        System.clearProperty(InputPollingThread.HIGH_RES_POLLING_PROPERTY);
        System.clearProperty(InputPollingThread.POLL_HZ_PROPERTY);
        final CountDownLatch firstPoll = new CountDownLatch(1);
        final AtomicInteger polls = new AtomicInteger();
        final AtomicInteger released = new AtomicInteger();
        var loop = new InputPollingThread(() -> {
            if (polls.incrementAndGet() == 1) {
                firstPoll.countDown();
            }
        }, released::incrementAndGet);
        loop.start();
        check(firstPoll.await(5, TimeUnit.SECONDS), "Expected initial poll after pacer startup");
        int startCount = polls.get();
        long t0 = System.nanoTime();
        Thread.sleep(150);
        long t1 = System.nanoTime();
        int endCount = polls.get();
        loop.close();
        long elapsedMs = (t1 - t0) / 1_000_000L;
        int count = endCount - startCount;
        check(released.get() == 1, "Clean close must release once");
        // Conservative lower bound (expect ~150 polls in 150ms on Windows 10/11 HighRes timer; allow CI jitter >= 60)
        check(count >= 60, "Expected high-res polling cadence (>=60 polls in " + elapsedMs + "ms), got " + count);
        System.out.println("  Real platform 1000Hz pacer steady sample: " + count + " polls in " + elapsedMs + "ms");
    }

    private static final class ScratchCaptureInput extends BMSPlayerInputProcessor {
        boolean[] keyStates;
        long[] releaseMicro;

        private ScratchCaptureInput() {
            super(null, null);
        }

        @Override
        public void controllerKeyChanged(BMControllerInputProcessor device, long presstime, int key, boolean pressed) {
            keyStates[key] = pressed;
            if (key == 7 && !pressed && releaseMicro[0] < 0) {
                releaseMicro[0] = presstime;
            }
        }

        @Override public void setAnalogState(int i, boolean isAnalog, float value) { }
        @Override public void resetAnalogInput(int i) { }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
