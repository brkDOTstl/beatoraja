package bms.player.beatoraja.audio;

import java.lang.invoke.VarHandle;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;
import javax.management.Notification;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;
import bms.player.beatoraja.AudioConfig;

/** Opt-in application-side observations. No audio data, native error consumption or playback control. */
final class AudioDiagnostics implements AutoCloseable {
    static final int RETURNED = 0, FAILED = 1, CANCELLED = 2, UNDERFLOW = 3, TIMEOUT = 4;
    private static final long WARMUP_MIN_WRITES = 4L;
    private static final double NANOS_PER_SECOND = 1_000_000_000.0;
    private static final double MILLIS_PER_SECOND = 1_000.0;
    private static final double PPM_PER_MS_PER_SECOND = 1_000.0;
    private static final int SEQLOCK_MAX_RETRIES = 4096;
    private static final int ANOMALY_RING_CAPACITY = 32; // power of two
    private static final long ANOMALY_MIN_INTERVAL_NANOS = 50_000_000L; // 50ms burst rate limit
    private static final int ANOM_PADDING_ZERO = 1;
    private static final int ANOM_DELAYED_WAKE = 2;
    private static final int ANOM_OVERSIZED_REFILL = 4;

    private final String description;
    private final int sampleRate, framesPerWrite;
    private final long intervalMillis;
    // Single calibrated (System.nanoTime, System.currentTimeMillis) anchor shared by WASAPI anomalies and GcPauseMonitor.
    private final long anchorMonoNanos;
    private final long anchorWallMillis;

    // Stream producer state: single-producer wait-free updates published via streamSeq seqlock (zero locks/allocs).
    private volatile long streamSeq;
    private final Timing mix = new Timing(), write = new Timing(), producerGap = new Timing();
    private long attempts, completed, failed, cancelled, underflow, timeout, frames, firstStart, lastEnd;
    private boolean haveWrite;
    private long mixOverBudget, producerGapOverBudget;
    private float lastStretch = 1;
    // Post-warmup submission-clock drift state (producer-only cumulative primitives).
    private boolean steadyAnchored;
    private double startupOffsetMs = Double.NaN;
    private long steadyStartFrames, steadyStartWallNanos, steadyLastFrames, steadyLastWallNanos;
    private double maxAbsSteadyOffsetDeltaMs;
    private long postWarmupDiscontinuities;
    // WASAPI wake/padding/clipping telemetry (producer-only primitives; per-window max rotates on wasapiWindowGen).
    // paddingZeroCount, oversizedRefillCount, and delayedWakeCount are tracked as separate software observations.
    private long wasapiObservations, wasapiPaddingZeroCount, wasapiOversizedRefillCount, wasapiDelayedWakeCount;
    private long wasapiMaxWakeGapNanos, wasapiCurWinMaxWakeGapNanos;
    private int wasapiMaxFramesWritten, wasapiCurWinMaxFramesWritten;
    private long wasapiClippedSamples, wasapiClipRuns;
    private float wasapiMaxPreClampPeak, wasapiCurWinMaxPreClampPeak;
    private int producerSeenWasapiGen;
    private volatile int wasapiWindowGen;

    // Lock-free SPSC primitive ring buffer for timestamped WASAPI anomaly lines (drained only by reporter/report()).
    private final long[] anomMonoNanos = new long[ANOMALY_RING_CAPACITY];
    private final long[] anomWallMillis = new long[ANOMALY_RING_CAPACITY];
    private final long[] anomWakeGapNanos = new long[ANOMALY_RING_CAPACITY];
    private final int[] anomPadding = new int[ANOMALY_RING_CAPACITY];
    private final int[] anomFramesToWrite = new int[ANOMALY_RING_CAPACITY];
    private final int[] anomPeriodFrames = new int[ANOMALY_RING_CAPACITY];
    private final int[] anomActualBufferFrames = new int[ANOMALY_RING_CAPACITY];
    private final int[] anomFlags = new int[ANOMALY_RING_CAPACITY];
    private final long[] anomSuppressed = new long[ANOMALY_RING_CAPACITY];
    private volatile long anomWriteIdx;
    private volatile long anomReadIdx;
    private volatile long anomTotalDropped;
    private long lastAnomMonoNanos;
    private int lastAnomFlags;
    private boolean hasAnomTime;
    private long anomSuppressedSinceEmit;

    // Multi-threaded sound() state (never contended by WASAPI/PortAudio stream producer).
    private final Object soundLock = new Object();
    private final Timing play = new Timing();
    private long playAttempts, playRejected, playExceptions;
    private volatile float lastPitch = 1;

    // Reader-side state (never touched by audio producer thread).
    // Double-buffered seqlock frames: readers write into scratchFrame and swap into lastGoodFrame ONLY on s1 == s2.
    private final Object readerLock = new Object();
    private ReadFrame scratchFrame = new ReadFrame();
    private ReadFrame lastGoodFrame = new ReadFrame();
    private boolean lastReadConsistent;
    private boolean driftWindowCursorInitialized;
    private long driftWindowStartFrames, driftWindowStartWallNanos, driftWindowStartPostDisc;
    private long wasapiWindowStartPaddingZero, wasapiWindowStartOversizedRefill, wasapiWindowStartDelayedWake;
    private long wasapiWindowStartClippedSamples, wasapiWindowStartClipRuns;
    private long limiterWindowStartOverCeiling, limiterWindowStartOverUnity, limiterWindowStartLimited;
    private final Object anomalyDrainLock = new Object();

    private volatile AudioMixer attachedMixer;
    private volatile boolean closed;
    private volatile long reporterOomCount;
    private volatile long reporterRuntimeFailures;
    private Thread reporter;
    private AutoCloseable gcMonitor;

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
        long monoBefore = System.nanoTime();
        long wallNow = System.currentTimeMillis();
        long monoAfter = System.nanoTime();
        this.anchorMonoNanos = monoBefore + ((monoAfter - monoBefore) >>> 1);
        this.anchorWallMillis = wallNow;
    }

    AudioDiagnostics(String description, int rate, int framesPerWrite, long intervalMillis,
            long anchorMonoNanos, long anchorWallMillis) {
        this.description = description;
        this.sampleRate = rate;
        this.framesPerWrite = framesPerWrite;
        this.intervalMillis = intervalMillis;
        this.anchorMonoNanos = anchorMonoNanos;
        this.anchorWallMillis = anchorWallMillis;
    }

    long anchorMonoNanos() {
        return anchorMonoNanos;
    }

    long anchorWallMillis() {
        return anchorWallMillis;
    }

    long monoToWallMillis(long monoNanos) {
        return anchorWallMillis + Math.floorDiv((monoNanos - anchorMonoNanos) + 500_000L, 1_000_000L);
    }

    synchronized void start() {
        if (reporter != null || closed) return;
        try {
            gcMonitor = GcPauseMonitor.tryAttach(anchorMonoNanos, anchorWallMillis);
        } catch (RuntimeException | LinkageError e) {
            Logger.getGlobal().info("Audio diagnostics GC listener unavailable: " + e);
        }
        final Runnable bannerAction = this::logStartBanner;
        final Runnable reportAction = this::report;
        reporter = new Thread(() -> {
            try {
                runReporterActionSafely(bannerAction);
                while (!closed) {
                    Thread.sleep(intervalMillis);
                    if (!closed) runReporterActionSafely(reportAction);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                runReporterActionSafely(reportAction);
            }
        }, "Audio diagnostics");
        reporter.setDaemon(true);
        reporter.start();
    }

    private void logStartBanner() {
        long monoNanos = System.nanoTime();
        long wallMillis = monoToWallMillis(monoNanos);
        Logger.getGlobal().info(String.format(Locale.ROOT,
                "Audio diagnostics enabled [monoMs=%.3f, wallMs=%d, submissionClockOnly=true,"
                        + " writeReturnNotAudible=true, hardwareLatencyMeasured=false,"
                        + " hardwareUnderrunsMeasured=false, PCMNotLogged=true] %s",
                monoNanos / 1_000_000.0, wallMillis, description));
    }

    boolean runReporterActionSafely(Runnable action) {
        try {
            action.run();
            return true;
        } catch (OutOfMemoryError oom) {
            // Zero-allocation recovery under heap exhaustion; resume on the next periodic tick.
            reporterOomCount++;
            return false;
        } catch (RuntimeException e) {
            reporterRuntimeFailures++;
            try {
                Logger.getGlobal().warning("Audio diagnostics reporter tick failed (continuing): " + e);
            } catch (OutOfMemoryError oom) {
                reporterOomCount++;
            } catch (RuntimeException ignored) {
                // Keep reporter loop alive if logger itself fails transiently.
            }
            return false;
        }
    }

    void attachMixer(AudioMixer mixer) {
        this.attachedMixer = mixer;
    }

    long reporterOomCount() {
        return reporterOomCount;
    }

    long reporterRuntimeFailures() {
        return reporterRuntimeFailures;
    }

    /** Wait-free, zero-allocation single-producer stream observation (never acquires any monitor). */
    void stream(long started, long writeStarted, long ended, int submittedFrames, int outcome,
            float pitch, float stretch) {
        if (closed) return;
        long seq = streamSeq;
        streamSeq = seq + 1L;
        VarHandle.storeStoreFence();
        recordStreamSample(started, writeStarted, ended, submittedFrames, outcome, stretch);
        streamSeq = seq + 2L;
        lastPitch = pitch;
    }

    /**
     * Wait-free, zero-allocation single-producer WASAPI stream + wake/padding observation.
     * Enqueues a rate-limited primitive anomaly entry only when {@code paddingZero || delayedWake}.
     */
    void streamWasapi(long started, long writeStarted, long ended, int submittedFrames, int outcome,
            float pitch, float stretch, long wakeMonoNanos, long wakeGapNanos, int paddingFrames,
            int attemptedFrames, int periodFrames, int actualBufferFrames,
            boolean paddingZero, boolean oversizedRefill, boolean delayedWake) {
        streamWasapi(started, writeStarted, ended, submittedFrames, outcome, pitch, stretch,
                wakeMonoNanos, wakeGapNanos, paddingFrames, attemptedFrames, periodFrames, actualBufferFrames,
                paddingZero, oversizedRefill, delayedWake, 0, 0, 0f);
    }

    /**
     * Wait-free, zero-allocation single-producer WASAPI stream + wake/padding + pre-clamp clipping observation.
     * Enqueues a rate-limited primitive anomaly entry only when {@code paddingZero || delayedWake}.
     */
    void streamWasapi(long started, long writeStarted, long ended, int submittedFrames, int outcome,
            float pitch, float stretch, long wakeMonoNanos, long wakeGapNanos, int paddingFrames,
            int attemptedFrames, int periodFrames, int actualBufferFrames,
            boolean paddingZero, boolean oversizedRefill, boolean delayedWake,
            int clippedSamples, int clipRuns, float maxPreClampPeak) {
        if (closed) return;
        int framesWritten = (outcome == RETURNED) ? submittedFrames : 0;
        long seq = streamSeq;
        streamSeq = seq + 1L;
        VarHandle.storeStoreFence();
        recordStreamSample(started, writeStarted, ended, submittedFrames, outcome, stretch);
        recordWasapiMetrics(wakeGapNanos, framesWritten, paddingZero, oversizedRefill, delayedWake,
                clippedSamples, clipRuns, maxPreClampPeak);
        streamSeq = seq + 2L;
        lastPitch = pitch;
        if (paddingZero || delayedWake) {
            enqueueAnomalyWaitFree(wakeMonoNanos, wakeGapNanos, paddingFrames, attemptedFrames,
                    periodFrames, actualBufferFrames, paddingZero, oversizedRefill, delayedWake);
        }
    }

    /** Wait-free WASAPI delayed-wake observation when a wake had zero available buffer frames. */
    void recordWasapiSkippedWake(long wakeMonoNanos, long wakeGapNanos, int paddingFrames,
            int periodFrames, int actualBufferFrames, boolean delayedWake) {
        if (closed) return;
        long seq = streamSeq;
        streamSeq = seq + 1L;
        VarHandle.storeStoreFence();
        recordWasapiMetrics(wakeGapNanos, 0, false, false, delayedWake, 0, 0, 0f);
        streamSeq = seq + 2L;
        if (delayedWake) {
            enqueueAnomalyWaitFree(wakeMonoNanos, wakeGapNanos, paddingFrames, 0,
                    periodFrames, actualBufferFrames, false, false, true);
        }
    }

    private void recordStreamSample(long started, long writeStarted, long ended, int submittedFrames,
            int outcome, float stretch) {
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
        lastStretch = stretch;
        recordClockDrift(ended, outcome);
    }

    private void recordWasapiMetrics(long wakeGapNanos, int framesWritten,
            boolean paddingZero, boolean oversizedRefill, boolean delayedWake,
            int clippedSamples, int clipRuns, float maxPreClampPeak) {
        wasapiObservations++;
        if (paddingZero) wasapiPaddingZeroCount++;
        if (oversizedRefill) wasapiOversizedRefillCount++;
        if (delayedWake) wasapiDelayedWakeCount++;
        if (clippedSamples > 0) wasapiClippedSamples += clippedSamples;
        if (clipRuns > 0) wasapiClipRuns += clipRuns;
        if (wakeGapNanos > wasapiMaxWakeGapNanos) wasapiMaxWakeGapNanos = wakeGapNanos;
        if (framesWritten > wasapiMaxFramesWritten) wasapiMaxFramesWritten = framesWritten;
        float finitePeak = Float.isFinite(maxPreClampPeak) && maxPreClampPeak > 0f ? maxPreClampPeak : 0f;
        if (finitePeak > wasapiMaxPreClampPeak) wasapiMaxPreClampPeak = finitePeak;
        int gen = wasapiWindowGen;
        if (gen != producerSeenWasapiGen) {
            producerSeenWasapiGen = gen;
            wasapiCurWinMaxWakeGapNanos = 0L;
            wasapiCurWinMaxFramesWritten = 0;
            wasapiCurWinMaxPreClampPeak = 0f;
        }
        if (wakeGapNanos > wasapiCurWinMaxWakeGapNanos) wasapiCurWinMaxWakeGapNanos = wakeGapNanos;
        if (framesWritten > wasapiCurWinMaxFramesWritten) wasapiCurWinMaxFramesWritten = framesWritten;
        if (finitePeak > wasapiCurWinMaxPreClampPeak) wasapiCurWinMaxPreClampPeak = finitePeak;
    }

    private void enqueueAnomalyWaitFree(long monoNanos, long wakeGapNanos, int paddingFrames,
            int framesToWrite, int periodFrames, int actualBufferFrames,
            boolean paddingZero, boolean oversizedRefill, boolean delayedWake) {
        int flags = (paddingZero ? ANOM_PADDING_ZERO : 0)
                | (delayedWake ? ANOM_DELAYED_WAKE : 0)
                | (oversizedRefill ? ANOM_OVERSIZED_REFILL : 0);
        boolean escalated = paddingZero && (lastAnomFlags & ANOM_PADDING_ZERO) == 0;
        if (hasAnomTime && !escalated && (monoNanos - lastAnomMonoNanos) < ANOMALY_MIN_INTERVAL_NANOS) {
            anomSuppressedSinceEmit++;
            anomTotalDropped = anomTotalDropped + 1L;
            return;
        }
        long w = anomWriteIdx;
        long r = anomReadIdx;
        if (w - r >= ANOMALY_RING_CAPACITY) {
            anomSuppressedSinceEmit++;
            anomTotalDropped = anomTotalDropped + 1L;
            return;
        }
        int slot = (int) (w & (ANOMALY_RING_CAPACITY - 1));
        anomMonoNanos[slot] = monoNanos;
        anomWallMillis[slot] = monoToWallMillis(monoNanos);
        anomWakeGapNanos[slot] = wakeGapNanos;
        anomPadding[slot] = paddingFrames;
        anomFramesToWrite[slot] = framesToWrite;
        anomPeriodFrames[slot] = periodFrames;
        anomActualBufferFrames[slot] = actualBufferFrames;
        anomFlags[slot] = flags;
        anomSuppressed[slot] = anomSuppressedSinceEmit;
        anomSuppressedSinceEmit = 0L;
        lastAnomMonoNanos = monoNanos;
        lastAnomFlags = flags;
        hasAnomTime = true;
        anomWriteIdx = w + 1L;
    }

    /**
     * Tracks submission-clock drift strictly from submitted sample frames / sampleRate vs monotonic write-return
     * wall nanos (never scaled by pitch or stretch, and with zero allocations).
     *
     * <p>Warmup anchors once {@code sampleRate > 0} on the first {@link #RETURNED} write after at least 1.0s of
     * returned audio ({@code frames >= sampleRate}) and at least {@value #WARMUP_MIN_WRITES} completed writes,
     * isolating one-time startup ring-buffer prefill/delay in {@code startupOffsetMs}. After warmup, any
     * {@link #FAILED}, {@link #TIMEOUT}, or {@link #UNDERFLOW} increments cumulative
     * {@code postWarmupDiscontinuities} (so cumulative steady offsets are never mistaken for pure crystal drift),
     * while reader-owned per-report windows isolate clean post-discontinuity intervals without mutating producer state.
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
                double submittedSec = frames / (double) sampleRate;
                double elapsedSec = Math.max(0L, ended - firstStart) / NANOS_PER_SECOND;
                startupOffsetMs = (submittedSec - elapsedSec) * MILLIS_PER_SECOND;
            }
            return;
        }
        if (outcome != RETURNED) {
            postWarmupDiscontinuities++;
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

    void sound(long started, long ended, long id, boolean threw, float pitch) {
        if (closed) return;
        synchronized (soundLock) {
            if (closed) return;
            playAttempts++;
            if (threw) playExceptions++;
            else if (id == -1) playRejected++;
            play.add(Math.max(0, ended - started));
        }
        lastPitch = pitch;
    }

    Snapshot snapshot() {
        synchronized (readerLock) {
            ReadFrame frame = readStreamConsistentLocked();
            return buildSnapshot(frame);
        }
    }

    private Snapshot buildSnapshot(ReadFrame f) {
        long pAttempts, pRejected, pExceptions;
        Times playTimes;
        synchronized (soundLock) {
            pAttempts = playAttempts;
            pRejected = playRejected;
            pExceptions = playExceptions;
            playTimes = play.snapshot();
        }
        double seconds = sampleRate > 0 ? f.frames / (double) sampleRate : 0;
        double elapsed = f.haveWrite ? Math.max(0, f.lastEnd - f.firstStart) / NANOS_PER_SECOND : 0;
        return new Snapshot(f.attempts, f.completed, f.failed, f.cancelled, f.frames, seconds, elapsed,
                elapsed > 0 ? seconds / elapsed : 0, f.mixOverBudget, f.producerGapOverBudget,
                pAttempts, pRejected, pExceptions, lastPitch, f.lastStretch,
                f.mix.toTimes(), f.write.toTimes(), f.producerGap.toTimes(), playTimes,
                f.underflow, f.timeout, f.failed - f.timeout);
    }

    ClockDriftSnapshot driftSnapshot() {
        return driftSnapshot(false);
    }

    ClockDriftSnapshot driftSnapshot(boolean advanceWindow) {
        synchronized (readerLock) {
            ReadFrame frame = readStreamConsistentLocked();
            return buildDriftSnapshotLocked(frame, advanceWindow && lastReadConsistent);
        }
    }

    ClockDriftSnapshot consumeIntervalDrift() {
        return driftSnapshot(true);
    }

    WasapiTelemetrySnapshot wasapiSnapshot() {
        return wasapiSnapshot(false);
    }

    WasapiTelemetrySnapshot wasapiSnapshot(boolean advanceWindow) {
        synchronized (readerLock) {
            ReadFrame frame = readStreamConsistentLocked();
            return buildWasapiSnapshotLocked(frame, advanceWindow && lastReadConsistent);
        }
    }

    OutputLimiterSnapshot outputLimiterSnapshot() {
        return outputLimiterSnapshot(false);
    }

    OutputLimiterSnapshot outputLimiterSnapshot(boolean advanceWindow) {
        synchronized (readerLock) {
            AudioMixer mixer = attachedMixer;
            return mixer != null ? buildLimiterSnapshotLocked(mixer, advanceWindow) : null;
        }
    }

    private ReadFrame readStreamConsistentLocked() {
        ReadFrame dst = scratchFrame;
        for (int attempt = 0; attempt < SEQLOCK_MAX_RETRIES; attempt++) {
            long s1 = streamSeq;
            if ((s1 & 1L) != 0L) {
                if (attempt < 8) Thread.onSpinWait(); else Thread.yield();
                continue;
            }
            dst.attempts = attempts;
            dst.completed = completed;
            dst.failed = failed;
            dst.cancelled = cancelled;
            dst.underflow = underflow;
            dst.timeout = timeout;
            dst.frames = frames;
            dst.firstStart = firstStart;
            dst.lastEnd = lastEnd;
            dst.haveWrite = haveWrite;
            dst.mixOverBudget = mixOverBudget;
            dst.producerGapOverBudget = producerGapOverBudget;
            dst.lastStretch = lastStretch;
            dst.steadyAnchored = steadyAnchored;
            dst.startupOffsetMs = startupOffsetMs;
            dst.steadyStartFrames = steadyStartFrames;
            dst.steadyStartWallNanos = steadyStartWallNanos;
            dst.steadyLastFrames = steadyLastFrames;
            dst.steadyLastWallNanos = steadyLastWallNanos;
            dst.maxAbsSteadyOffsetDeltaMs = maxAbsSteadyOffsetDeltaMs;
            dst.postWarmupDiscontinuities = postWarmupDiscontinuities;
            dst.wasapiObservations = wasapiObservations;
            dst.wasapiPaddingZeroCount = wasapiPaddingZeroCount;
            dst.wasapiOversizedRefillCount = wasapiOversizedRefillCount;
            dst.wasapiDelayedWakeCount = wasapiDelayedWakeCount;
            dst.wasapiMaxWakeGapNanos = wasapiMaxWakeGapNanos;
            dst.wasapiCurWinMaxWakeGapNanos = wasapiCurWinMaxWakeGapNanos;
            dst.wasapiMaxFramesWritten = wasapiMaxFramesWritten;
            dst.wasapiCurWinMaxFramesWritten = wasapiCurWinMaxFramesWritten;
            dst.wasapiClippedSamples = wasapiClippedSamples;
            dst.wasapiClipRuns = wasapiClipRuns;
            dst.wasapiMaxPreClampPeak = wasapiMaxPreClampPeak;
            dst.wasapiCurWinMaxPreClampPeak = wasapiCurWinMaxPreClampPeak;
            dst.producerSeenWasapiGen = producerSeenWasapiGen;
            mix.copyTo(dst.mix);
            write.copyTo(dst.write);
            producerGap.copyTo(dst.producerGap);
            VarHandle.loadLoadFence();
            long s2 = streamSeq;
            if (s1 == s2) {
                // Publish consistent read by swapping scratchFrame into lastGoodFrame (zero allocations).
                scratchFrame = lastGoodFrame;
                lastGoodFrame = dst;
                lastReadConsistent = true;
                return dst;
            }
            if (attempt < 8) Thread.onSpinWait(); else Thread.yield();
        }
        // Exhausted retries: return last guaranteed-consistent frame and signal callers NOT to advance cursors.
        lastReadConsistent = false;
        return lastGoodFrame;
    }

    private ClockDriftSnapshot buildDriftSnapshotLocked(ReadFrame f, boolean advanceWindow) {
        if (!f.steadyAnchored) {
            return new ClockDriftSnapshot(
                    false, Double.NaN,
                    0.0, 0.0, 0.0, Double.NaN, 0.0, 0L,
                    0.0, 0.0, 0.0, Double.NaN, 0L);
        }
        double steadySubmittedSec = Math.max(0L, f.steadyLastFrames - f.steadyStartFrames) / (double) sampleRate;
        double steadyElapsedSec = Math.max(0L, f.steadyLastWallNanos - f.steadyStartWallNanos) / NANOS_PER_SECOND;
        double steadyOffsetDeltaMs = (steadySubmittedSec - steadyElapsedSec) * MILLIS_PER_SECOND;
        double steadyDriftPpm = steadyElapsedSec > 0.0
                ? (steadyOffsetDeltaMs * PPM_PER_MS_PER_SECOND) / steadyElapsedSec
                : Double.NaN;

        long winStartFrames = driftWindowCursorInitialized ? driftWindowStartFrames : f.steadyStartFrames;
        long winStartWallNanos = driftWindowCursorInitialized ? driftWindowStartWallNanos : f.steadyStartWallNanos;
        long winStartPostDisc = driftWindowCursorInitialized ? driftWindowStartPostDisc : 0L;

        double windowSubmittedSec = Math.max(0L, f.steadyLastFrames - winStartFrames) / (double) sampleRate;
        double windowElapsedSec = Math.max(0L, f.steadyLastWallNanos - winStartWallNanos) / NANOS_PER_SECOND;
        double windowOffsetDeltaMs = (windowSubmittedSec - windowElapsedSec) * MILLIS_PER_SECOND;
        double windowDriftPpm = windowElapsedSec > 0.0
                ? (windowOffsetDeltaMs * PPM_PER_MS_PER_SECOND) / windowElapsedSec
                : Double.NaN;
        long winDiscontinuities = Math.max(0L, f.postWarmupDiscontinuities - winStartPostDisc);

        if (advanceWindow) {
            driftWindowCursorInitialized = true;
            driftWindowStartFrames = f.steadyLastFrames;
            driftWindowStartWallNanos = f.steadyLastWallNanos;
            driftWindowStartPostDisc = f.postWarmupDiscontinuities;
        }

        return new ClockDriftSnapshot(
                true, f.startupOffsetMs,
                steadySubmittedSec, steadyElapsedSec, steadyOffsetDeltaMs, steadyDriftPpm,
                f.maxAbsSteadyOffsetDeltaMs, f.postWarmupDiscontinuities,
                windowSubmittedSec, windowElapsedSec, windowOffsetDeltaMs, windowDriftPpm,
                winDiscontinuities);
    }

    private WasapiTelemetrySnapshot buildWasapiSnapshotLocked(ReadFrame f, boolean advanceWindow) {
        long winPaddingZero = Math.max(0L, f.wasapiPaddingZeroCount - wasapiWindowStartPaddingZero);
        long winOversizedRefill = Math.max(0L, f.wasapiOversizedRefillCount - wasapiWindowStartOversizedRefill);
        long winDelayedWake = Math.max(0L, f.wasapiDelayedWakeCount - wasapiWindowStartDelayedWake);
        long winClippedSamples = Math.max(0L, f.wasapiClippedSamples - wasapiWindowStartClippedSamples);
        long winClipRuns = Math.max(0L, f.wasapiClipRuns - wasapiWindowStartClipRuns);
        int curGen = wasapiWindowGen;
        boolean hasCurWindowData = f.wasapiObservations > 0L && f.producerSeenWasapiGen == curGen;
        long winMaxWakeGapUs = hasCurWindowData ? f.wasapiCurWinMaxWakeGapNanos / 1000L : 0L;
        int winMaxFramesWritten = hasCurWindowData ? f.wasapiCurWinMaxFramesWritten : 0;
        float winMaxPreClampPeak = hasCurWindowData ? f.wasapiCurWinMaxPreClampPeak : 0f;

        if (advanceWindow) {
            wasapiWindowStartPaddingZero = f.wasapiPaddingZeroCount;
            wasapiWindowStartOversizedRefill = f.wasapiOversizedRefillCount;
            wasapiWindowStartDelayedWake = f.wasapiDelayedWakeCount;
            wasapiWindowStartClippedSamples = f.wasapiClippedSamples;
            wasapiWindowStartClipRuns = f.wasapiClipRuns;
            wasapiWindowGen = curGen + 1;
        }

        return new WasapiTelemetrySnapshot(
                f.wasapiObservations,
                f.wasapiPaddingZeroCount, winPaddingZero,
                f.wasapiOversizedRefillCount, winOversizedRefill,
                f.wasapiDelayedWakeCount, winDelayedWake,
                f.wasapiMaxWakeGapNanos / 1000L, winMaxWakeGapUs,
                f.wasapiMaxFramesWritten, winMaxFramesWritten,
                f.wasapiClippedSamples, winClippedSamples,
                f.wasapiClipRuns, winClipRuns,
                f.wasapiMaxPreClampPeak, winMaxPreClampPeak,
                anomTotalDropped);
    }

    void report() {
        drainWasapiAnomalies();
        Snapshot snapshot;
        ClockDriftSnapshot drift;
        WasapiTelemetrySnapshot wasapi;
        OutputLimiterSnapshot limiterSnapshot = null;
        boolean isFinal;
        synchronized (readerLock) {
            ReadFrame frame = readStreamConsistentLocked();
            boolean canAdvance = lastReadConsistent;
            snapshot = buildSnapshot(frame);
            drift = buildDriftSnapshotLocked(frame, canAdvance);
            wasapi = buildWasapiSnapshotLocked(frame, canAdvance);
            AudioMixer mixer = attachedMixer;
            if (mixer != null) {
                limiterSnapshot = buildLimiterSnapshotLocked(mixer, canAdvance);
            }
            isFinal = closed;
        }
        // Formatting and logging never hold any lock.
        StringBuilder sb = new StringBuilder(512);
        sb.append("Audio diagnostics [cumulative, submissionClockOnly=true, writeReturnNotAudible=true,"
                + " hardwareLatencyMeasured=false, hardwareUnderrunsMeasured=false, final=")
                .append(isFinal).append("] ")
                .append(description).append(' ')
                .append(snapshot).append(' ')
                .append(formatDrift(drift));
        if (wasapi.observations() > 0L) {
            sb.append(' ').append(formatWasapi(wasapi));
        }
        if (limiterSnapshot != null) {
            sb.append(' ').append(formatOutputLimiter(limiterSnapshot));
        }
        long oomCount = reporterOomCount;
        if (oomCount > 0L) {
            sb.append(" reporterOomCount=").append(oomCount);
        }
        Logger.getGlobal().info(sb.toString());
    }

    private OutputLimiterSnapshot buildLimiterSnapshotLocked(AudioMixer mixer, boolean advanceWindow) {
        OutputLimiter limiter = mixer.getOutputLimiter();
        long overCeiling = limiter.getOverCeilingFrames();
        long overUnity = limiter.getOverUnityFrames();
        long limited = limiter.getLimitedFrames();
        long nonFinite = limiter.getNonFiniteSamples();
        float maxPreLimiterPeak = limiter.getMaxPreLimiterPeak();
        double minGain = limiter.getMinGain();
        long winOverCeiling = Math.max(0L, overCeiling - limiterWindowStartOverCeiling);
        long winOverUnity = Math.max(0L, overUnity - limiterWindowStartOverUnity);
        long winLimited = Math.max(0L, limited - limiterWindowStartLimited);
        if (advanceWindow) {
            limiterWindowStartOverCeiling = overCeiling;
            limiterWindowStartOverUnity = overUnity;
            limiterWindowStartLimited = limited;
        }
        return new OutputLimiterSnapshot(mixer.isAlwaysLimitOutput(),
                overCeiling, winOverCeiling, overUnity, winOverUnity,
                limited, winLimited, nonFinite, maxPreLimiterPeak, minGain);
    }

    static String formatOutputLimiter(OutputLimiterSnapshot limiter) {
        return "OutputLimiter[alwaysOn=" + limiter.alwaysOn()
                + ", overCeiling=" + limiter.overCeilingFrames()
                + ", winOverCeiling=" + limiter.windowOverCeilingFrames()
                + ", overUnity=" + limiter.overUnityFrames()
                + ", winOverUnity=" + limiter.windowOverUnityFrames()
                + ", limited=" + limiter.limitedFrames()
                + ", winLimited=" + limiter.windowLimitedFrames()
                + ", nonFinite=" + limiter.nonFiniteSamples()
                + ", maxPreLimiterPeak=" + formatDouble(limiter.maxPreLimiterPeak(), "%.4f")
                + ", minGain=" + formatDouble(limiter.minGain(), "%.4f") + "]";
    }

    record OutputLimiterSnapshot(boolean alwaysOn, long overCeilingFrames, long windowOverCeilingFrames,
            long overUnityFrames, long windowOverUnityFrames, long limitedFrames, long windowLimitedFrames,
            long nonFiniteSamples, float maxPreLimiterPeak, double minGain) { }

    int drainWasapiAnomalies() {
        int emitted = 0;
        while (true) {
            long monoNanos, wallMillis, wakeGapNanos, suppressed;
            int padding, ftw, periodF, bufF, flags;
            synchronized (anomalyDrainLock) {
                long r = anomReadIdx;
                long w = anomWriteIdx;
                if (r >= w) break;
                int slot = (int) (r & (ANOMALY_RING_CAPACITY - 1));
                monoNanos = anomMonoNanos[slot];
                wallMillis = anomWallMillis[slot];
                wakeGapNanos = anomWakeGapNanos[slot];
                padding = anomPadding[slot];
                ftw = anomFramesToWrite[slot];
                periodF = anomPeriodFrames[slot];
                bufF = anomActualBufferFrames[slot];
                flags = anomFlags[slot];
                suppressed = anomSuppressed[slot];
                anomReadIdx = r + 1L;
            }
            emitted++;
            Logger.getGlobal().warning(formatWasapiAnomaly(
                    monoNanos, wallMillis, wakeGapNanos, padding, ftw, periodF, bufF, flags, suppressed));
        }
        return emitted;
    }

    static String formatWasapi(WasapiTelemetrySnapshot wasapi) {
        return "WasapiTelemetry[observations=" + wasapi.observations()
                + ", paddingZero=" + wasapi.paddingZeroCount()
                + ", winPaddingZero=" + wasapi.windowPaddingZeroCount()
                + ", oversizedRefill=" + wasapi.oversizedRefillCount()
                + ", winOversizedRefill=" + wasapi.windowOversizedRefillCount()
                + ", delayedWakes=" + wasapi.delayedWakeCount()
                + ", winDelayedWakes=" + wasapi.windowDelayedWakeCount()
                + ", maxWakeGapUs=" + wasapi.maxWakeGapUs()
                + ", winMaxWakeGapUs=" + wasapi.windowMaxWakeGapUs()
                + ", maxFramesWritten=" + wasapi.maxFramesWritten()
                + ", winMaxFramesWritten=" + wasapi.windowMaxFramesWritten()
                + ", clippedSamples=" + wasapi.clippedSamples()
                + ", winClippedSamples=" + wasapi.windowClippedSamples()
                + ", clipRuns=" + wasapi.clipRuns()
                + ", winClipRuns=" + wasapi.windowClipRuns()
                + ", maxPreClampPeak=" + formatDouble(wasapi.maxPreClampPeak(), "%.4f")
                + ", winMaxPreClampPeak=" + formatDouble(wasapi.windowMaxPreClampPeak(), "%.4f")
                + ", anomaliesDropped=" + wasapi.anomaliesDropped() + "]";
    }

    /** Distinguishes stop-the-world GC pauses from concurrent GC cycles (e.g. ZGC/G1/Shenandoah cycles). */
    static boolean isStwGcPause(String gcName, String gcAction) {
        String nameLower = gcName != null ? gcName.toLowerCase(Locale.ROOT) : "";
        String actionLower = gcAction != null ? gcAction.toLowerCase(Locale.ROOT) : "";
        if (nameLower.contains("cycles") || nameLower.contains("concurrent")) return false;
        if (actionLower.contains("cycle") || actionLower.contains("concurrent")) return false;
        return true;
    }

    /** Formats a GC notification anchored from once-calibrated JVM-start monotonic & wall clocks. */
    static String formatGcEvent(long jvmStartMonoNanos, long jvmStartWallMs,
            long gcStartUptimeMs, long gcEndUptimeMs, long durationMs,
            String gcName, String gcAction, String gcCause, long suppressed) {
        String name = gcName != null ? gcName : "unknown";
        String action = gcAction != null ? gcAction : "unknown";
        String cause = gcCause != null ? gcCause : "unknown";
        boolean stwPause = isStwGcPause(name, action);
        double monoStartMs = (jvmStartMonoNanos + gcStartUptimeMs * 1_000_000L) / 1_000_000.0;
        double monoEndMs = (jvmStartMonoNanos + gcEndUptimeMs * 1_000_000L) / 1_000_000.0;
        long wallStartMs = jvmStartWallMs + gcStartUptimeMs;
        long wallEndMs = jvmStartWallMs + gcEndUptimeMs;
        return String.format(Locale.ROOT,
                "Audio diagnostics GC event [monoStartMs=%.3f, monoEndMs=%.3f,"
                        + " wallStartMs=%d, wallEndMs=%d]:"
                        + " gc=%s, stwPause=%s, durationMs=%d, action=%s, cause=%s, suppressed=%d",
                monoStartMs, monoEndMs, wallStartMs, wallEndMs,
                name, stwPause, durationMs, action, cause, suppressed);
    }

    static String formatWasapiAnomaly(long monoNanos, long wallMillis, long wakeGapNanos,
            int paddingFrames, int framesToWrite, int periodFrames, int actualBufferFrames,
            int flags, long suppressed) {
        StringBuilder reason = new StringBuilder(48);
        if ((flags & ANOM_PADDING_ZERO) != 0) reason.append("PADDING_ZERO");
        if ((flags & ANOM_DELAYED_WAKE) != 0) {
            if (reason.length() > 0) reason.append('+');
            reason.append("DELAYED_WAKE");
        }
        if ((flags & ANOM_OVERSIZED_REFILL) != 0) {
            if (reason.length() > 0) reason.append('+');
            reason.append("OVERSIZED_REFILL");
        }
        if (reason.length() == 0) reason.append("ANOMALY");
        return String.format(Locale.ROOT,
                "Audio diagnostics WASAPI anomaly [monoMs=%.3f, wallMs=%d, hardwareLatencyMeasured=false,"
                        + " hardwareUnderrunsMeasured=false]: reason=%s, padding=%d, framesToWrite=%d,"
                        + " periodFrames=%d, actualBufferFrames=%d, wakeGapMs=%.3f, suppressed=%d",
                monoNanos / 1_000_000.0, wallMillis, reason, paddingFrames, framesToWrite,
                periodFrames, actualBufferFrames, wakeGapNanos / 1_000_000.0, suppressed);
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
        AutoCloseable monitor = gcMonitor;
        gcMonitor = null;
        if (monitor != null) {
            try { monitor.close(); } catch (Exception ignored) { }
        }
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
    record WasapiTelemetrySnapshot(long observations,
            long paddingZeroCount, long windowPaddingZeroCount,
            long oversizedRefillCount, long windowOversizedRefillCount,
            long delayedWakeCount, long windowDelayedWakeCount,
            long maxWakeGapUs, long windowMaxWakeGapUs,
            int maxFramesWritten, int windowMaxFramesWritten,
            long clippedSamples, long windowClippedSamples,
            long clipRuns, long windowClipRuns,
            float maxPreClampPeak, float windowMaxPreClampPeak,
            long anomaliesDropped) { }

    private static final class ReadFrame {
        long attempts, completed, failed, cancelled, underflow, timeout, frames, firstStart, lastEnd;
        boolean haveWrite;
        long mixOverBudget, producerGapOverBudget;
        float lastStretch = 1;
        boolean steadyAnchored;
        double startupOffsetMs = Double.NaN;
        long steadyStartFrames, steadyStartWallNanos, steadyLastFrames, steadyLastWallNanos;
        double maxAbsSteadyOffsetDeltaMs;
        long postWarmupDiscontinuities;
        long wasapiObservations, wasapiPaddingZeroCount, wasapiOversizedRefillCount, wasapiDelayedWakeCount;
        long wasapiMaxWakeGapNanos, wasapiCurWinMaxWakeGapNanos;
        int wasapiMaxFramesWritten, wasapiCurWinMaxFramesWritten;
        long wasapiClippedSamples, wasapiClipRuns;
        float wasapiMaxPreClampPeak, wasapiCurWinMaxPreClampPeak;
        int producerSeenWasapiGen;
        final TimingCopy mix = new TimingCopy();
        final TimingCopy write = new TimingCopy();
        final TimingCopy producerGap = new TimingCopy();
    }

    private static final class TimingCopy {
        final long[] buckets = new long[32];
        long count, total, max;
        Times toTimes() {
            return Timing.toTimes(count, total, max, buckets);
        }
    }

    private static final class Timing {
        private final long[] buckets = new long[32];
        private long count, total, max;
        void add(long nanos) {
            count++; total += nanos; max = Math.max(max, nanos);
            long us = nanos / 1000 + (nanos % 1000 == 0 ? 0 : 1);
            int bucket = us <= 1 ? 0 : Math.min(31, 64 - Long.numberOfLeadingZeros(us - 1));
            buckets[bucket]++;
        }
        void copyTo(TimingCopy dst) {
            dst.count = count;
            dst.total = total;
            dst.max = max;
            System.arraycopy(buckets, 0, dst.buckets, 0, buckets.length);
        }
        Times snapshot() {
            return toTimes(count, total, max, buckets);
        }
        static Times toTimes(long count, long total, long max, long[] buckets) {
            long rank = (long) Math.ceil(count * 0.95), seen = 0, p95 = 0;
            if (count > 0) for (int i = 0; i < buckets.length; i++) {
                seen += buckets[i];
                if (seen >= rank) { p95 = i == 31 ? Long.MAX_VALUE : 1L << i; break; }
            }
            return new Times(count, count > 0 ? total / (double) count / 1000 : 0, max / 1000, p95);
        }
    }

    /**
     * Optional GarbageCollectorMXBean listener whose JVM-start-to-monotonic offset is calibrated ONCE
     * at attach time, deriving exact {@code monoStartMs}/{@code monoEndMs} and {@code wallStartMs}/{@code wallEndMs}
     * directly from {@code GcInfo.getStartTime()}/{@code getEndTime()}. Runs strictly on the JVM
     * notification dispatcher thread (zero work or allocation on any audio thread) and degrades
     * gracefully if {@code java.management}/{@code jdk.management} is unavailable.
     */
    static final class GcPauseMonitor implements AutoCloseable {
        private static final long RATE_LIMIT_WINDOW_NANOS = 1_000_000_000L;
        private static final int MAX_SMALL_LOGS_PER_SECOND = 64;

        private final List<NotificationEmitter> emitters;
        private final NotificationListener listener;
        private final long jvmStartMonoNanos;
        private final long jvmStartWallMs;
        private volatile boolean detached;
        private long rateWindowStartNanos;
        private int rateWindowLogged;
        private long suppressedEvents;

        private GcPauseMonitor(List<NotificationEmitter> emitters, long jvmStartMonoNanos, long jvmStartWallMs) {
            this.emitters = emitters;
            this.jvmStartMonoNanos = jvmStartMonoNanos;
            this.jvmStartWallMs = jvmStartWallMs;
            this.listener = this::onNotification;
        }

        static AutoCloseable tryAttach(long anchorMonoNanos, long anchorWallMillis) {
            try {
                List<GarbageCollectorMXBean> beans = ManagementFactory.getGarbageCollectorMXBeans();
                if (beans == null || beans.isEmpty()) return null;
                RuntimeMXBean runtimeBean = ManagementFactory.getRuntimeMXBean();
                // Calibrate JVM-start -> System.nanoTime() ONCE using bracketed monotonic uptime, then project
                // jvmStartWallMs through the shared (anchorMonoNanos, anchorWallMillis) anchor so GC and WASAPI
                // anomaly timestamps share one exact linear monotonic/wall clock mapping.
                long monoBefore = System.nanoTime();
                long uptimeAtCalMs = runtimeBean.getUptime();
                long monoAfter = System.nanoTime();
                long monoAtCalNanos = monoBefore + ((monoAfter - monoBefore) >>> 1);
                long jvmStartMonoNanos = monoAtCalNanos - uptimeAtCalMs * 1_000_000L;
                long jvmStartWallMs = anchorWallMillis
                        + Math.floorDiv((jvmStartMonoNanos - anchorMonoNanos) + 500_000L, 1_000_000L);

                List<NotificationEmitter> candidates = new ArrayList<>(beans.size());
                for (GarbageCollectorMXBean bean : beans) {
                    if (bean instanceof NotificationEmitter emitter) {
                        candidates.add(emitter);
                    }
                }
                return attachToEmitters(candidates, jvmStartMonoNanos, jvmStartWallMs);
            } catch (RuntimeException | LinkageError e) {
                Logger.getGlobal().info("Audio diagnostics GC listener unavailable: " + e);
                return null;
            }
        }

        /**
         * Registers this monitor on every candidate emitter with partial-failure rollback: if registering
         * a later emitter throws, every already-registered listener is removed before propagating.
         */
        static AutoCloseable attachToEmitters(List<? extends NotificationEmitter> candidates,
                long jvmStartMonoNanos, long jvmStartWallMs) {
            if (candidates == null || candidates.isEmpty()) return null;
            List<NotificationEmitter> attached = new ArrayList<>(candidates.size());
            GcPauseMonitor monitor = new GcPauseMonitor(attached, jvmStartMonoNanos, jvmStartWallMs);
            boolean ok = false;
            try {
                for (NotificationEmitter emitter : candidates) {
                    if (emitter != null) {
                        emitter.addNotificationListener(monitor.listener, null, null);
                        attached.add(emitter);
                    }
                }
                ok = true;
                return attached.isEmpty() ? null : monitor;
            } finally {
                if (!ok) {
                    monitor.close();
                }
            }
        }

        private void onNotification(Notification notification, Object handback) {
            if (detached || notification == null) return;
            try {
                if (!com.sun.management.GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION
                        .equals(notification.getType())) {
                    return;
                }
                Object userData = notification.getUserData();
                if (!(userData instanceof CompositeData cd)) return;
                var info = com.sun.management.GarbageCollectionNotificationInfo.from(cd);
                var gcInfo = info.getGcInfo();
                if (gcInfo == null) return;

                long durationMs = gcInfo.getDuration();
                String gcName = info.getGcName() != null ? info.getGcName() : "unknown";
                String gcAction = info.getGcAction() != null ? info.getGcAction() : "unknown";
                String gcCause = info.getGcCause() != null ? info.getGcCause() : "unknown";
                boolean stwPause = isStwGcPause(gcName, gcAction);
                if (!stwPause && durationMs <= 0L) return;

                long nowMonoNanos = System.nanoTime();
                long suppressed;
                synchronized (this) {
                    if (detached) return;
                    if (rateWindowStartNanos == 0L
                            || (nowMonoNanos - rateWindowStartNanos) >= RATE_LIMIT_WINDOW_NANOS) {
                        rateWindowStartNanos = nowMonoNanos;
                        rateWindowLogged = 0;
                    }
                    if (rateWindowLogged >= MAX_SMALL_LOGS_PER_SECOND && (!stwPause || durationMs < 5L)) {
                        suppressedEvents++;
                        return;
                    }
                    rateWindowLogged++;
                    suppressed = suppressedEvents;
                    suppressedEvents = 0L;
                }
                Logger.getGlobal().info(formatGcEvent(
                        jvmStartMonoNanos, jvmStartWallMs,
                        gcInfo.getStartTime(), gcInfo.getEndTime(), durationMs,
                        gcName, gcAction, gcCause, suppressed));
            } catch (RuntimeException | LinkageError | OutOfMemoryError ignored) {
            }
        }

        @Override
        public void close() {
            detached = true;
            for (NotificationEmitter emitter : emitters) {
                try {
                    emitter.removeNotificationListener(listener);
                } catch (Exception ignored) {
                }
            }
        }
    }
}
