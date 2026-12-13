package bms.player.beatoraja.input;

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
        testPacerClosedOnWorkerThreadEvenOnPollFailure();
        testPropertyParsingAndOptOut();
        testRealPlatformPacerLifecycleAndCadence();
        System.out.println("HighResInputPollingTest passed (1000Hz cadence, stall clamp, worker-owned handle lifecycle, opt-out)");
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

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
