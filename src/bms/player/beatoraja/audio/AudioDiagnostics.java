package bms.player.beatoraja.audio;

import java.util.Locale;
import java.util.logging.Logger;
import bms.player.beatoraja.AudioConfig;

/** Opt-in application-side observations. No audio data, native error consumption or playback control. */
final class AudioDiagnostics implements AutoCloseable {
    static final int RETURNED = 0, FAILED = 1, CANCELLED = 2, UNDERFLOW = 3, TIMEOUT = 4;
    private static final long WARMUP_MIN_WRITES = 4L;
    private static final double NANOS_PER_SECOND = 1_000_000_000.0;
    private static final double MILLIS_PER_SECOND = 1_000.0;
    private static final double PPM_PER_MS_PER_SECOND = 1_000.0;

    private final String description;
    private final int sampleRate, framesPerWrite;
    private final long intervalMillis;
    private final Timing mix = new Timing(), write = new Timing(), producerGap = new Timing(), play = new Timing();
    private long attempts, completed, failed, cancelled, underflow, timeout, frames, firstStart, lastEnd;
    private boolean haveWrite;
    private long mixOverBudget, producerGapOverBudget, playAttempts, playRejected, playExceptions;
    private float lastPitch = 1, lastStretch = 1;
    // Post-warmup submission-clock drift state (primitives only; zero allocations in stream()).
    private boolean steadyAnchored;
    private double startupOffsetMs = Double.NaN;
    private long steadyStartFrames, steadyStartWallNanos, steadyLastFrames, steadyLastWallNanos;
    private double maxAbsSteadyOffsetDeltaMs;
    private long postWarmupDiscontinuities;
    private long windowStartFrames, windowStartWallNanos, windowDiscontinuities;
    private volatile boolean closed;
    private Thread reporter;

    static AudioDiagnostics createIfEnabled(String backend, AudioConfig config, int rate, int channels, int framesPerWrite) {
        if (!Boolean.getBoolean("beatoraja.audioDiagnostics")) return null;
        return new AudioDiagnostics(backend + ", configuredRate=" + config.getSampleRate()
                + ", configuredBuffer=" + config.getDeviceBufferSize() + ", sources=" + config.getDeviceSimultaneousSources()
                + ", pcmRate=" + rate + ", channels=" + channels + ", framesPerWrite=" + framesPerWrite
                + ", freqOption=" + config.getFreqOption() + ", fastForward=" + config.getFastForward(),
                rate, framesPerWrite, intervalMillis());
    }

    static long intervalMillis() {
        return Math.max(1000, Math.min(60000, Long.getLong("beatoraja.audioDiagnostics.intervalMillis", 5000L)));
    }

    static double latencyMillis(int frames, int rate) {
        return rate > 0 && frames >= 0 ? frames * 1000.0 / rate : Double.NaN;
    }

    /** Call only on the existing OpenAL context owner at driver construction, never the reporting thread. */
    static void openALInfo() {
        try {
            long context = org.lwjgl.openal.ALC10.alcGetCurrentContext();
            if (context == 0) {
                Logger.getGlobal().info("Audio diagnostics OpenAL : currentContext=false");
                return;
            }
            long device = org.lwjgl.openal.ALC10.alcGetContextsDevice(context);
            Logger.getGlobal().info("Audio diagnostics OpenAL : backend=" + com.badlogic.gdx.Gdx.audio.getClass().getName()
                    + ", vendor=" + org.lwjgl.openal.AL10.alGetString(org.lwjgl.openal.AL10.AL_VENDOR)
                    + ", renderer=" + org.lwjgl.openal.AL10.alGetString(org.lwjgl.openal.AL10.AL_RENDERER)
                    + ", version=" + org.lwjgl.openal.AL10.alGetString(org.lwjgl.openal.AL10.AL_VERSION)
                    + ", contextRate=" + org.lwjgl.openal.ALC10.alcGetInteger(device, org.lwjgl.openal.ALC10.ALC_FREQUENCY)
                    + ", contextRateIsHardwareRate=false");
        } catch (RuntimeException | LinkageError e) {
            Logger.getGlobal().warning("Audio diagnostics OpenAL info unavailable : " + e);
        }
    }

    AudioDiagnostics(String description, int rate, int framesPerWrite, long intervalMillis) {
        this.description = description;
        this.sampleRate = rate;
        this.framesPerWrite = framesPerWrite;
        this.intervalMillis = intervalMillis;
    }

    synchronized void start() {
        if (reporter != null || closed) return;
        reporter = new Thread(() -> {
            try {
                Logger.getGlobal().info("Audio diagnostics enabled [submissionClockOnly=true, writeReturnNotAudible=true,"
                        + " hardwareLatencyMeasured=false, hardwareUnderrunsMeasured=false, PCMNotLogged=true] "
                        + description);
                while (!closed) {
                    Thread.sleep(intervalMillis);
                    if (!closed) report();
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally { report(); }
        }, "Audio diagnostics");
        reporter.setDaemon(true);
        reporter.start();
    }

    synchronized void stream(long started, long writeStarted, long ended, int submittedFrames, int outcome,
            float pitch, float stretch) {
        if (closed) return;
        long budget = sampleRate > 0 ? (long) framesPerWrite * 1_000_000_000L / sampleRate : 0;
        if (!haveWrite) { firstStart = started; haveWrite = true; }
        else {
            long gap = Math.max(0, started - lastEnd);
            producerGap.add(gap);
            if (budget > 0 && gap > budget) producerGapOverBudget++;
        }
        long mixing = Math.max(0, writeStarted - started);
        mix.add(mixing);
        if (budget > 0 && mixing > budget) mixOverBudget++;
        write.add(Math.max(0, ended - writeStarted));
        lastEnd = ended;
        attempts++;
        if (outcome == RETURNED || outcome == UNDERFLOW) {
            completed++;
            frames += submittedFrames;
            if (outcome == UNDERFLOW) underflow++;
        } else if (outcome == CANCELLED) {
            cancelled++;
        } else {
            failed++;
            if (outcome == TIMEOUT) timeout++;
        }
        lastPitch = pitch; lastStretch = stretch;
        recordClockDrift(ended, outcome);
    }

    /**
     * Tracks submission-clock drift strictly from submitted sample frames / sampleRate vs monotonic write-return
     * wall nanos (never scaled by pitch or stretch, and with zero allocations).
     *
     * <p>Warmup anchors once {@code sampleRate > 0} on the first {@link #RETURNED} write after at least 1.0s of
     * returned audio ({@code frames >= sampleRate}) and at least {@value #WARMUP_MIN_WRITES} completed writes,
     * isolating one-time startup ring-buffer prefill/delay in {@code startupOffsetMs}. After warmup, any
     * {@link #FAILED}, {@link #TIMEOUT}, or {@link #UNDERFLOW} increments both cumulative
     * {@code postWarmupDiscontinuities} (so cumulative steady offsets are never mistaken for pure crystal drift)
     * and per-window {@code windowDiscontinuities} (while subsequent clean report windows isolate the clean
     * post-discontinuity slope).
     */
    private void recordClockDrift(long ended, int outcome) {
        if (sampleRate <= 0 || outcome == CANCELLED) return;
        if (!steadyAnchored) {
            if (outcome == RETURNED && frames >= sampleRate && completed >= WARMUP_MIN_WRITES) {
                steadyAnchored = true;
                steadyStartFrames = frames;
                steadyStartWallNanos = ended;
                steadyLastFrames = frames;
                steadyLastWallNanos = ended;
                windowStartFrames = frames;
                windowStartWallNanos = ended;
                double submittedSec = frames / (double) sampleRate;
                double elapsedSec = Math.max(0L, ended - firstStart) / NANOS_PER_SECOND;
                startupOffsetMs = (submittedSec - elapsedSec) * MILLIS_PER_SECOND;
            }
            return;
        }
        if (outcome != RETURNED) {
            postWarmupDiscontinuities++;
            windowDiscontinuities++;
        }
        steadyLastFrames = frames;
        steadyLastWallNanos = ended;
        double steadySubmittedSec = Math.max(0L, steadyLastFrames - steadyStartFrames) / (double) sampleRate;
        double steadyElapsedSec = Math.max(0L, steadyLastWallNanos - steadyStartWallNanos) / NANOS_PER_SECOND;
        double offsetDeltaMs = (steadySubmittedSec - steadyElapsedSec) * MILLIS_PER_SECOND;
        double absOffsetDeltaMs = Math.abs(offsetDeltaMs);
        if (absOffsetDeltaMs > maxAbsSteadyOffsetDeltaMs) {
            maxAbsSteadyOffsetDeltaMs = absOffsetDeltaMs;
        }
    }

    synchronized void sound(long started, long ended, long id, boolean threw, float pitch) {
        if (closed) return;
        playAttempts++;
        if (threw) playExceptions++;
        else if (id == -1) playRejected++;
        lastPitch = pitch;
        play.add(Math.max(0, ended - started));
    }

    synchronized Snapshot snapshot() {
        return snapshotLocked();
    }

    private Snapshot snapshotLocked() {
        double seconds = sampleRate > 0 ? frames / (double) sampleRate : 0;
        double elapsed = haveWrite ? Math.max(0, lastEnd - firstStart) / NANOS_PER_SECOND : 0;
        return new Snapshot(attempts, completed, failed, cancelled, frames, seconds, elapsed,
                elapsed > 0 ? seconds / elapsed : 0, mixOverBudget, producerGapOverBudget,
                playAttempts, playRejected, playExceptions, lastPitch, lastStretch,
                mix.snapshot(), write.snapshot(), producerGap.snapshot(), play.snapshot(),
                underflow, timeout, failed - timeout);
    }

    synchronized ClockDriftSnapshot driftSnapshot() {
        return driftSnapshotLocked(false);
    }

    synchronized ClockDriftSnapshot driftSnapshot(boolean advanceWindow) {
        return driftSnapshotLocked(advanceWindow);
    }

    synchronized ClockDriftSnapshot consumeIntervalDrift() {
        return driftSnapshotLocked(true);
    }

    private ClockDriftSnapshot driftSnapshotLocked(boolean advanceWindow) {
        if (!steadyAnchored) {
            return new ClockDriftSnapshot(
                    false, Double.NaN,
                    0.0, 0.0, 0.0, Double.NaN, 0.0, 0L,
                    0.0, 0.0, 0.0, Double.NaN, 0L);
        }
        double steadySubmittedSec = Math.max(0L, steadyLastFrames - steadyStartFrames) / (double) sampleRate;
        double steadyElapsedSec = Math.max(0L, steadyLastWallNanos - steadyStartWallNanos) / NANOS_PER_SECOND;
        double steadyOffsetDeltaMs = (steadySubmittedSec - steadyElapsedSec) * MILLIS_PER_SECOND;
        double steadyDriftPpm = steadyElapsedSec > 0.0
                ? (steadyOffsetDeltaMs * PPM_PER_MS_PER_SECOND) / steadyElapsedSec
                : Double.NaN;

        double windowSubmittedSec = Math.max(0L, steadyLastFrames - windowStartFrames) / (double) sampleRate;
        double windowElapsedSec = Math.max(0L, steadyLastWallNanos - windowStartWallNanos) / NANOS_PER_SECOND;
        double windowOffsetDeltaMs = (windowSubmittedSec - windowElapsedSec) * MILLIS_PER_SECOND;
        double windowDriftPpm = windowElapsedSec > 0.0
                ? (windowOffsetDeltaMs * PPM_PER_MS_PER_SECOND) / windowElapsedSec
                : Double.NaN;
        long winDiscontinuities = windowDiscontinuities;

        if (advanceWindow) {
            windowStartFrames = steadyLastFrames;
            windowStartWallNanos = steadyLastWallNanos;
            windowDiscontinuities = 0L;
        }

        return new ClockDriftSnapshot(
                true, startupOffsetMs,
                steadySubmittedSec, steadyElapsedSec, steadyOffsetDeltaMs, steadyDriftPpm,
                maxAbsSteadyOffsetDeltaMs, postWarmupDiscontinuities,
                windowSubmittedSec, windowElapsedSec, windowOffsetDeltaMs, windowDriftPpm,
                winDiscontinuities);
    }

    void report() {
        Snapshot snapshot;
        ClockDriftSnapshot drift;
        boolean isFinal;
        synchronized (this) {
            snapshot = snapshotLocked();
            drift = driftSnapshotLocked(true);
            isFinal = closed;
        }
        // Formatting and logging never hold the producer's monitor.
        Logger.getGlobal().info("Audio diagnostics [cumulative, submissionClockOnly=true, writeReturnNotAudible=true,"
                + " hardwareLatencyMeasured=false, hardwareUnderrunsMeasured=false, final=" + isFinal + "] "
                + description + " " + snapshot + " " + formatDrift(drift));
    }

    static String formatDrift(ClockDriftSnapshot drift) {
        return "ClockDriftSnapshot[steadyReady=" + drift.steadyReady()
                + ", startupOffsetMs=" + formatDouble(drift.startupOffsetMs(), "%.3f")
                + ", steadySubmittedSeconds=" + formatDouble(drift.steadySubmittedSeconds(), "%.3f")
                + ", steadyElapsedSeconds=" + formatDouble(drift.steadyElapsedSeconds(), "%.3f")
                + ", steadyOffsetDeltaMs=" + formatDouble(drift.steadyOffsetDeltaMs(), "%.3f")
                + ", steadyDriftPpm=" + formatDouble(drift.steadyDriftPpm(), "%.2f")
                + ", maxAbsSteadyOffsetDeltaMs=" + formatDouble(drift.maxAbsSteadyOffsetDeltaMs(), "%.3f")
                + ", postWarmupDiscontinuities=" + drift.postWarmupDiscontinuities()
                + ", windowSubmittedSeconds=" + formatDouble(drift.windowSubmittedSeconds(), "%.3f")
                + ", windowElapsedSeconds=" + formatDouble(drift.windowElapsedSeconds(), "%.3f")
                + ", windowOffsetDeltaMs=" + formatDouble(drift.windowOffsetDeltaMs(), "%.3f")
                + ", windowDriftPpm=" + formatDouble(drift.windowDriftPpm(), "%.2f")
                + ", windowDiscontinuities=" + drift.windowDiscontinuities() + "]";
    }

    private static String formatDouble(double value, String pattern) {
        if (!Double.isFinite(value)) return Double.toString(value);
        return String.format(Locale.ROOT, pattern, value == 0.0 ? 0.0 : value);
    }

    @Override public synchronized void close() {
        closed = true;
        if (reporter != null) reporter.interrupt();
    }

    record Snapshot(long writes, long returned, long failed, long cancelled, long returnedFrames,
            double submittedSeconds, double producerElapsedSeconds, double submissionRatio,
            long mixOverBudget, long producerGapOverBudget, long playAttempts, long playRejected,
            long playExceptions, float lastPitch, float lastStretch,
            Times mix, Times write, Times producerGap, Times play,
            long underflow, long timeout, long fatal) { }
    record Times(long count, double meanUs, long maxUs, long p95UpperUs) { }
    record ClockDriftSnapshot(boolean steadyReady, double startupOffsetMs,
            double steadySubmittedSeconds, double steadyElapsedSeconds,
            double steadyOffsetDeltaMs, double steadyDriftPpm,
            double maxAbsSteadyOffsetDeltaMs, long postWarmupDiscontinuities,
            double windowSubmittedSeconds, double windowElapsedSeconds,
            double windowOffsetDeltaMs, double windowDriftPpm,
            long windowDiscontinuities) { }

    private static final class Timing {
        private final long[] buckets = new long[32];
        private long count, total, max;
        void add(long nanos) {
            count++; total += nanos; max = Math.max(max, nanos);
            long us = nanos / 1000 + (nanos % 1000 == 0 ? 0 : 1);
            int bucket = us <= 1 ? 0 : Math.min(31, 64 - Long.numberOfLeadingZeros(us - 1));
            buckets[bucket]++;
        }
        Times snapshot() {
            long rank = (long) Math.ceil(count * 0.95), seen = 0, p95 = 0;
            if (count > 0) for (int i = 0; i < buckets.length; i++) {
                seen += buckets[i];
                if (seen >= rank) { p95 = i == 31 ? Long.MAX_VALUE : 1L << i; break; }
            }
            return new Times(count, count > 0 ? total / (double) count / 1000 : 0, max / 1000, p95);
        }
    }
}
