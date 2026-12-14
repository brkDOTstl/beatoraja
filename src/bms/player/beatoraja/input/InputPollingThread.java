package bms.player.beatoraja.input;

import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Owns the input polling cadence and a bounded shutdown, without changing input event clocks. */
final class InputPollingThread implements AutoCloseable {
    static final String HIGH_RES_POLLING_PROPERTY = "beatoraja.highResInputPolling";
    static final String POLL_HZ_PROPERTY = "beatoraja.inputPollHz";
    static final int DEFAULT_POLL_HZ = 1000;
    static final int MIN_POLL_HZ = 250;
    static final int MAX_POLL_HZ = 2000;

    private final Runnable poll, release;
    private final ThreadFactory threads;
    private final LongSupplier milliseconds;
    private final LongSupplier clockNanos;
    private final Supplier<HighResPacer> pacerFactory;
    private final long periodNanos;
    private final long joinMillis;
    private final AtomicBoolean released = new AtomicBoolean();
    private volatile boolean stopping;
    private Thread thread;
    private boolean finished, deferred;

    InputPollingThread(Runnable poll, Runnable release) {
        this(poll, release, task -> new Thread(task, "Input polling"),
                isHighResPollingEnabled() ? null : () -> System.nanoTime() / 1_000_000,
                System::nanoTime,
                isHighResPollingEnabled() ? HighResPacer::openForCurrentThread : null,
                1_000_000_000L / configuredPollHz(),
                2000);
    }

    /** Preserves exact injected-millisecond cadence for existing unit tests (e.g. InputShutdownTest). */
    InputPollingThread(Runnable poll, Runnable release, ThreadFactory threads, LongSupplier milliseconds, long joinMillis) {
        this(poll, release, threads, milliseconds, System::nanoTime, null, 0L, joinMillis);
    }

    /** Package-private high-resolution constructor for deterministic cadence and pacer tests. */
    InputPollingThread(Runnable poll, Runnable release, ThreadFactory threads,
            LongSupplier clockNanos, Supplier<HighResPacer> pacerFactory, long periodNanos, long joinMillis) {
        this(poll, release, threads, null, clockNanos, pacerFactory, Math.max(100_000L, periodNanos), joinMillis);
    }

    private InputPollingThread(Runnable poll, Runnable release, ThreadFactory threads,
            LongSupplier milliseconds, LongSupplier clockNanos, Supplier<HighResPacer> pacerFactory,
            long periodNanos, long joinMillis) {
        this.poll = poll;
        this.release = release;
        this.threads = threads;
        this.milliseconds = milliseconds;
        this.clockNanos = clockNanos;
        this.pacerFactory = pacerFactory;
        this.periodNanos = periodNanos;
        this.joinMillis = Math.max(1, joinMillis);
    }

    static boolean isHighResPollingEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty(HIGH_RES_POLLING_PROPERTY));
    }

    static int configuredPollHz() {
        String raw = System.getProperty(POLL_HZ_PROPERTY);
        if (raw == null || raw.isBlank()) {
            return DEFAULT_POLL_HZ;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.max(MIN_POLL_HZ, Math.min(MAX_POLL_HZ, parsed));
        } catch (NumberFormatException ignored) {
            return DEFAULT_POLL_HZ;
        }
    }

    synchronized void start() {
        if (thread != null || stopping) return;
        try {
            thread = threads.newThread(this::run);
            thread.start();
        } catch (RuntimeException | Error e) {
            stopping = true; finished = true;
            releaseOnce();
            throw e;
        }
    }

    private void run() {
        boolean failed = false;
        try {
            if (pacerFactory != null) {
                runHighRes();
            } else {
                runLegacy();
            }
        } catch (Throwable e) {
            failed = true;
            Logger.getGlobal().log(Level.WARNING, "Input polling failed; stopping input", e);
        } finally {
            boolean cleanup;
            synchronized (this) { stopping = true; finished = true; cleanup = deferred || failed; }
            if (cleanup) releaseOnce();
        }
    }

    private void runHighRes() {
        final BooleanSupplier stopRequested = () -> stopping;
        try (HighResPacer pacer = pacerFactory.get()) {
            long nextDeadline = clockNanos.getAsLong();
            while (!stopping) {
                long now = clockNanos.getAsLong();
                while (!stopping && now < nextDeadline - HighResPacer.EARLY_TOLERANCE_NANOS) {
                    pacer.waitUntil(nextDeadline, stopRequested);
                    now = clockNanos.getAsLong();
                }
                if (stopping) {
                    break;
                }
                poll.run();
                nextDeadline += periodNanos;
                // Clamp catch-up after an OS/GC stall (> 2 periods behind) to prevent burst storms.
                if (now - nextDeadline > periodNanos * 2L) {
                    nextDeadline = now + periodNanos;
                }
            }
        }
    }

    private void runLegacy() throws InterruptedException {
        long time = 0;
        while (!stopping) {
            final long now = milliseconds.getAsLong();
            if (time != now) {
                time = now;
                poll.run();
            } else {
                try { Thread.sleep(0, 500000); }
                catch (InterruptedException e) { if (stopping) break; }
            }
        }
    }

    /** Never called while holding the keyboard or controller polling monitors. */
    boolean stopAndJoin() {
        Thread worker;
        synchronized (this) {
            stopping = true;
            worker = thread;
            if (worker == null) return true;
            worker.interrupt();
        }
        if (worker != Thread.currentThread()) {
            try { worker.join(joinMillis); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        synchronized (this) {
            if (!worker.isAlive() || finished) return true;
            deferred = true;
        }
        Logger.getGlobal().warning("Input polling is still stopping; device cleanup deferred until poll returns");
        return false;
    }

    @Override public void close() { if (stopAndJoin()) releaseOnce(); }

    private void releaseOnce() {
        if (!released.compareAndSet(false, true)) return;
        try { release.run(); }
        catch (Throwable e) { Logger.getGlobal().log(Level.WARNING, "Input device cleanup failed", e); }
    }
}
