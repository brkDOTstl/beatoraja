package bms.player.beatoraja.audio;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Worker-owned Windows WASAPI low-latency audio engine supporting Exclusive Event-Driven mode
 * and IAudioClient3 Shared Low-Latency mode, with strict single-thread COM MTA ownership,
 * init-time fallback, deterministic runtime fault termination, and zero-allocation rendering.
 *
 * State machine:
 *   CREATED -> INITIALIZING -> READY -> RUNNING -> STOPPING -> CLOSED
 *                          \-> FAILED -> CLOSED
 *
 * Ownership guarantee:
 * - All COM interfaces, native render buffers, event handles, and MMCSS registration are created,
 *   used, and released exclusively on the dedicated "WASAPI Mixer" thread.
 * - Even if dispose() times out joining the worker thread, the caller never frees native
 *   resources that the worker thread could still be using.
 */
final class WindowsWasapiEngine {
    static final int CHANNELS = 2;
    static final int MAX_CONSECUTIVE_TIMEOUTS = 20;
    static final int MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS = 10;
    private static final long DEFAULT_INIT_TIMEOUT_MS = 3000L;
    private static final long DEFAULT_JOIN_TIMEOUT_MS = 2000L;

    enum State {
        CREATED, INITIALIZING, READY, RUNNING, STOPPING, FAILED, CLOSED
    }

    enum OpenOutcome {
        READY,
        SKIPPED,
        FALLBACK_SAFE,
        DEVICE_IDENTITY_UNRESOLVED,
        CLEANUP_UNCONFIRMED
    }

    record OpenAttempt(OpenOutcome outcome, WindowsWasapiEngine engine, String detail) { }

    record OpenInfo(
            WasapiConfig.Mode activeMode,
            String endpointId,
            String endpointName,
            int sampleRate,
            int channels,
            WasapiSampleFormat format,
            int requestedBufferFrames,
            int actualBufferFrames,
            int periodFrames,
            double periodMs,
            double reportedStreamLatencyMs,
            boolean mmcssProAudio) { }

    record Summary(
            long attempts,
            long completed,
            long underflow,
            long timeout,
            long fatal,
            long cancelled,
            long delayedWakes,
            double stopToExitMs,
            String terminationReason,
            long paddingZeroCount,
            long oversizedRefillCount,
            long maxWakeGapUs,
            int maxFramesWritten) { }

    @FunctionalInterface
    interface MixCallback {
        void mix(float[] out, int frames, float globalPitch, int sampleRate);
    }

    private final WasapiBackend backend;
    private final WasapiConfig config;
    private final String configuredDriverName;
    private final String pinnedEndpointId;
    private final int configuredSampleRate;
    private final MixCallback mixCallback;
    private final DoubleSupplier globalPitchSupplier;
    private final DoubleSupplier timeStretchSupplier;
    private final LongSupplier nanoClock;
    private final long joinTimeoutMs;
    private final Runnable onWorkerExit;

    private volatile AudioDiagnostics diagnostics;
    private volatile State state = State.CREATED;
    private volatile boolean stopRequested;
    private volatile long stopRequestedNanos;
    private volatile OpenInfo openInfo;
    private volatile Throwable initFailure;
    private volatile String initFailureReason;
    private volatile boolean explicitEndpointResolved;
    private volatile boolean startSucceeded;
    private volatile boolean deviceInvalidated;
    private volatile int fatalHr;
    private volatile Summary summary;

    private final Object exitHookLock = new Object();
    private boolean workerExited;
    private boolean exitHookArmed;
    private boolean ownershipRevoked;

    private final AtomicBoolean startCalled = new AtomicBoolean();
    private final AtomicReference<WasapiBackend.SessionContext> activeSession = new AtomicReference<>();
    private final CountDownLatch initLatch = new CountDownLatch(1);
    private final CountDownLatch startGate = new CountDownLatch(1);
    private final CountDownLatch startResultLatch = new CountDownLatch(1);
    private final Thread worker;

    private WindowsWasapiEngine(
            WasapiBackend backend,
            WasapiConfig config,
            String configuredDriverName,
            String pinnedEndpointId,
            int configuredSampleRate,
            MixCallback mixCallback,
            DoubleSupplier globalPitchSupplier,
            DoubleSupplier timeStretchSupplier,
            LongSupplier nanoClock,
            long joinTimeoutMs,
            Runnable onWorkerExit) {
        this.backend = backend;
        this.config = config;
        this.configuredDriverName = configuredDriverName;
        this.pinnedEndpointId = pinnedEndpointId;
        this.configuredSampleRate = configuredSampleRate;
        this.mixCallback = mixCallback;
        this.globalPitchSupplier = globalPitchSupplier;
        this.timeStretchSupplier = timeStretchSupplier;
        this.nanoClock = nanoClock != null ? nanoClock : System::nanoTime;
        this.joinTimeoutMs = joinTimeoutMs > 0L ? joinTimeoutMs : DEFAULT_JOIN_TIMEOUT_MS;
        this.onWorkerExit = onWorkerExit;
        this.worker = new Thread(this::runWorker, "WASAPI Mixer");
        this.worker.setDaemon(true);
        this.worker.setPriority(Thread.MAX_PRIORITY);
    }

    /**
     * Attempts to initialize the WASAPI stream on a dedicated COM MTA worker thread, returning a
     * structured outcome so callers can distinguish safe PortAudio fallback from unconfirmed
     * cleanup or unresolved explicit device identity.
     */
    static OpenAttempt openAttempt(
            WasapiBackend backend,
            WasapiConfig config,
            String configuredDriverName,
            int configuredSampleRate,
            MixCallback mixCallback,
            DoubleSupplier globalPitchSupplier,
            DoubleSupplier timeStretchSupplier,
            LongSupplier nanoClock,
            long initTimeoutMs,
            long joinTimeoutMs,
            Runnable onWorkerExit) {
        return openAttempt(backend, config, configuredDriverName, null, configuredSampleRate,
                mixCallback, globalPitchSupplier, timeStretchSupplier, nanoClock,
                initTimeoutMs, joinTimeoutMs, onWorkerExit, null);
    }

    static OpenAttempt openAttempt(
            WasapiBackend backend,
            WasapiConfig config,
            String configuredDriverName,
            String pinnedEndpointId,
            int configuredSampleRate,
            MixCallback mixCallback,
            DoubleSupplier globalPitchSupplier,
            DoubleSupplier timeStretchSupplier,
            LongSupplier nanoClock,
            long initTimeoutMs,
            long joinTimeoutMs,
            Runnable onWorkerExit,
            Consumer<WindowsWasapiEngine> onEngineCreated) {
        if (backend == null || config == null || !config.isEnabled()) {
            return new OpenAttempt(OpenOutcome.SKIPPED, null, "WASAPI disabled or native backend unavailable");
        }
        final boolean hasPinned = pinnedEndpointId != null && !pinnedEndpointId.isBlank();
        if (!hasPinned && WasapiConfig.isExplicitNonWasapiHostApi(configuredDriverName)) {
            Logger.getGlobal().info("WASAPI skipped: configured audio device uses non-WASAPI host API ("
                    + configuredDriverName + ")");
            return new OpenAttempt(OpenOutcome.SKIPPED, null,
                    "configured device uses non-WASAPI host API (" + configuredDriverName + ")");
        }

        WindowsWasapiEngine engine = new WindowsWasapiEngine(backend, config, configuredDriverName,
                pinnedEndpointId, configuredSampleRate, mixCallback, globalPitchSupplier, timeStretchSupplier,
                nanoClock, joinTimeoutMs, onWorkerExit);
        engine.state = State.INITIALIZING;
        if (onEngineCreated != null) {
            onEngineCreated.accept(engine);
        }
        if (engine.stopRequested) {
            engine.state = State.FAILED;
            engine.initLatch.countDown();
            engine.startResultLatch.countDown();
            return new OpenAttempt(OpenOutcome.FALLBACK_SAFE, null, "cancelled before worker start");
        }
        engine.worker.start();

        long waitMs = initTimeoutMs > 0L ? initTimeoutMs : DEFAULT_INIT_TIMEOUT_MS;
        boolean ready = false;
        boolean interrupted = false;
        try {
            ready = engine.initLatch.await(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            interrupted = true;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }

        boolean explicitTarget = hasPinned || (configuredDriverName != null && !configuredDriverName.isBlank());
        if (!ready || engine.openInfo == null || engine.state != State.READY) {
            boolean exited = engine.abortAndConfirmExited();
            String reason = engine.initFailureReason != null ? engine.initFailureReason
                    : (engine.initFailure != null ? engine.initFailure.toString()
                            : (!ready ? "WASAPI initialization timed out after " + waitMs + "ms"
                                    : "unknown initialization failure"));
            if (!exited) {
                Logger.getGlobal().warning("WASAPI initialization did not complete cleanly (" + reason
                        + "); worker still alive after " + engine.joinTimeoutMs + "ms");
                return new OpenAttempt(OpenOutcome.CLEANUP_UNCONFIRMED, null,
                        reason + " (worker still alive after " + engine.joinTimeoutMs + "ms)");
            }
            if (explicitTarget && !engine.explicitEndpointResolved) {
                Logger.getGlobal().warning("WASAPI explicit device identity not confirmed (" + reason + ")");
                return new OpenAttempt(OpenOutcome.DEVICE_IDENTITY_UNRESOLVED, null, reason);
            }
            Logger.getGlobal().warning("WASAPI initialization failed (" + reason + "); falling back to PortAudio");
            return new OpenAttempt(OpenOutcome.FALLBACK_SAFE, null, reason);
        }
        return new OpenAttempt(OpenOutcome.READY, engine, "ready");
    }

    /** Convenience wrapper returning the READY engine or null when not READY. */
    static WindowsWasapiEngine open(
            WasapiBackend backend,
            WasapiConfig config,
            String configuredDriverName,
            int configuredSampleRate,
            MixCallback mixCallback,
            DoubleSupplier globalPitchSupplier,
            DoubleSupplier timeStretchSupplier,
            LongSupplier nanoClock,
            long initTimeoutMs,
            long joinTimeoutMs,
            Runnable onWorkerExit) {
        OpenAttempt attempt = openAttempt(backend, config, configuredDriverName, configuredSampleRate,
                mixCallback, globalPitchSupplier, timeStretchSupplier, nanoClock,
                initTimeoutMs, joinTimeoutMs, onWorkerExit);
        return attempt.outcome() == OpenOutcome.READY ? attempt.engine() : null;
    }

    static WindowsWasapiEngine open(
            WasapiBackend backend,
            WasapiConfig config,
            String configuredDriverName,
            int configuredSampleRate,
            MixCallback mixCallback,
            DoubleSupplier globalPitchSupplier,
            DoubleSupplier timeStretchSupplier,
            Runnable onWorkerExit) {
        return open(backend, config, configuredDriverName, configuredSampleRate, mixCallback,
                globalPitchSupplier, timeStretchSupplier, System::nanoTime,
                DEFAULT_INIT_TIMEOUT_MS, DEFAULT_JOIN_TIMEOUT_MS, onWorkerExit);
    }

    static WindowsWasapiEngine open(
            WasapiBackend backend,
            WasapiConfig config,
            String configuredDriverName,
            int configuredSampleRate,
            MixCallback mixCallback,
            DoubleSupplier globalPitchSupplier,
            DoubleSupplier timeStretchSupplier) {
        return open(backend, config, configuredDriverName, configuredSampleRate, mixCallback,
                globalPitchSupplier, timeStretchSupplier, System::nanoTime,
                DEFAULT_INIT_TIMEOUT_MS, DEFAULT_JOIN_TIMEOUT_MS, null);
    }

    OpenInfo getOpenInfo() {
        return openInfo;
    }

    State getState() {
        return state;
    }

    Summary getSummary() {
        return summary;
    }

    boolean isWorkerAlive() {
        return worker.isAlive();
    }

    boolean hasWorkerExited() {
        synchronized (exitHookLock) {
            return workerExited;
        }
    }

    boolean wasDeviceInvalidated() {
        return deviceInvalidated;
    }

    int getFatalHr() {
        return fatalHr;
    }

    boolean awaitWorkerExit(long timeoutMs) {
        if (worker == Thread.currentThread()) {
            return false;
        }
        if (worker.isAlive()) {
            long wait = timeoutMs > 0L ? timeoutMs : joinTimeoutMs;
            boolean interrupted = false;
            try {
                worker.join(wait);
            } catch (InterruptedException e) {
                interrupted = true;
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
        return !worker.isAlive();
    }

    private void recordRuntimeFatalHr(int hr) {
        this.fatalHr = hr;
        if (hr == WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED) {
            this.deviceInvalidated = true;
        }
    }

    void setDiagnostics(AudioDiagnostics diagnostics) {
        this.diagnostics = diagnostics;
    }

    /**
     * Releases the initialized worker to call IAudioClient::Start() and enter the render loop.
     * Waits up to joinTimeoutMs for IAudioClient::Start() to confirm startup.
     *
     * @return true if IAudioClient::Start() succeeded; false if start failed, timed out, or was cancelled
     */
    boolean start() {
        if (stopRequested || state != State.READY || !startCalled.compareAndSet(false, true)) {
            throw new IllegalStateException("WASAPI engine is not ready to start (state=" + state + ")");
        }
        startGate.countDown();
        boolean done = false;
        boolean interrupted = false;
        try {
            done = startResultLatch.await(joinTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            interrupted = true;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
        synchronized (exitHookLock) {
            if (done && startSucceeded && !stopRequested && !ownershipRevoked) {
                return true;
            }
            ownershipRevoked = true;
            exitHookArmed = false;
        }
        if (!stopRequested) {
            stopRequestedNanos = nanoClock.getAsLong();
            stopRequested = true;
        }
        WasapiBackend.SessionContext session = activeSession.get();
        if (session != null) {
            session.signalStop();
        }
        return false;
    }

    /**
     * Commits ownership of shared driver resources (AudioMixer / AudioDiagnostics) to this
     * running WASAPI worker. Until called, worker exit will never invoke onWorkerExit, preventing
     * a failed or timed-out WASAPI attempt from closing a fallback PortAudio backend.
     */
    void confirmActiveOwner() {
        boolean runNow = false;
        synchronized (exitHookLock) {
            if (ownershipRevoked || stopRequested) {
                return;
            }
            exitHookArmed = true;
            if (workerExited) {
                runNow = true;
                exitHookArmed = false;
            }
        }
        if (runNow && onWorkerExit != null) {
            try { onWorkerExit.run(); } catch (Throwable ignored) { }
        }
    }

    /**
     * Unconditionally arms the worker-exit hook for deferred cleanup of driver-owned resources
     * (AudioMixer / AudioDiagnostics) once this worker finishes native teardown, even if
     * stopRequested or ownershipRevoked was previously set during a concurrent dispose() or
     * interrupted start(). Must ONLY be used once PortAudio fallback is impossible.
     */
    void armDeferredExitHook() {
        boolean runNow = false;
        synchronized (exitHookLock) {
            ownershipRevoked = false;
            if (workerExited) {
                runNow = true;
                exitHookArmed = false;
            } else {
                exitHookArmed = true;
            }
        }
        if (runNow && onWorkerExit != null) {
            try { onWorkerExit.run(); } catch (Throwable ignored) { }
        }
    }

    /**
     * Permanently disarms onWorkerExit, requests shutdown, and waits up to joinTimeoutMs for the
     * worker thread to exit. Returns true only when worker cleanup is confirmed complete.
     */
    boolean abortAndConfirmExited() {
        synchronized (exitHookLock) {
            ownershipRevoked = true;
            exitHookArmed = false;
        }
        dispose();
        return !worker.isAlive();
    }

    /**
     * Signals the worker thread to exit cleanly and joins it up to joinTimeoutMs.
     * Idempotent and safe to call before start(), during playback, or after runtime failure.
     * Never frees native handles directly from the caller thread.
     */
    void dispose() {
        if (!stopRequested) {
            stopRequestedNanos = nanoClock.getAsLong();
            stopRequested = true;
        }
        if (state == State.READY || state == State.RUNNING) {
            state = State.STOPPING;
        }
        startGate.countDown();
        WasapiBackend.SessionContext session = activeSession.get();
        if (session != null) {
            session.signalStop();
        }
        if (worker != Thread.currentThread() && worker.isAlive()) {
            boolean interrupted = false;
            try {
                worker.join(joinTimeoutMs);
            } catch (InterruptedException e) {
                interrupted = true;
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
            if (worker.isAlive()) {
                Logger.getGlobal().warning("WASAPI mixer worker did not exit within " + joinTimeoutMs
                        + "ms; native cleanup remains owned by worker thread");
            }
        }
    }

    private void runWorker() {
        WasapiBackend.SessionContext session = null;
        WasapiBackend.ClientHandle client = null;
        WasapiBackend.RenderClientHandle renderClient = null;
        boolean started = false;
        long attempts = 0L, completed = 0L, underflow = 0L, timeout = 0L, fatal = 0L, cancelled = 0L, delayedWakes = 0L;
        long paddingZeroCount = 0L, oversizedRefillCount = 0L, maxWakeGapNanos = 0L;
        int maxFramesWritten = 0;
        String terminationReason = "init-failed";

        try {
            session = backend.beginThreadSession();
            activeSession.set(session);
            if (stopRequested) {
                initFailureReason = "cancelled during session init";
                state = State.FAILED;
                return;
            }

            List<WasapiConfig.EndpointInfo> endpoints = backend.enumerateRenderEndpoints(session);
            WasapiConfig.EndpointMatch match = (pinnedEndpointId != null && !pinnedEndpointId.isBlank())
                    ? WasapiConfig.matchPinnedEndpoint(pinnedEndpointId, endpoints)
                    : WasapiConfig.matchEndpoint(configuredDriverName, endpoints);
            if (match.status() != WasapiConfig.MatchStatus.MATCHED || match.endpoint() == null) {
                initFailureReason = match.status() + ": " + match.detail();
                state = State.FAILED;
                return;
            }
            explicitEndpointResolved = true;

            WasapiConfig.EndpointInfo endpoint = match.endpoint();
            NegotiatedStream negotiated = negotiateAndOpen(session, endpoint);
            if (negotiated == null) {
                state = State.FAILED;
                return;
            }
            client = negotiated.client;
            renderClient = negotiated.renderClient;
            openInfo = negotiated.info;

            if (stopRequested) {
                initFailureReason = "cancelled before ready";
                openInfo = null;
                state = State.FAILED;
                return;
            }

            state = State.READY;
            logOpenedStream(negotiated.info);
            initLatch.countDown();

            // Wait for PortAudioDriver to finish wiring AudioDiagnostics and call start() (or dispose()).
            try {
                startGate.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                terminationReason = "interrupted-before-start";
                return;
            }
            if (stopRequested) {
                terminationReason = "cancelled-before-start";
                return;
            }

            int startHr = client.start();
            if (startHr < 0) {
                fatal++;
                terminationReason = "start-failed(" + WasapiBackend.formatHr(startHr) + ")";
                Logger.getGlobal().warning("WASAPI IAudioClient::Start failed hr="
                        + WasapiBackend.formatHr(startHr) + " on endpoint=" + endpoint.id());
                return;
            }
            started = true;
            synchronized (exitHookLock) {
                if (ownershipRevoked || stopRequested) {
                    terminationReason = "cancelled-during-start";
                    return;
                }
                startSucceeded = true;
                state = State.RUNNING;
            }
            startResultLatch.countDown();
            terminationReason = "stopped";

            // Pre-allocate stereo float mix scratch ONCE before entering the real-time render loop.
            final int maxFrames = negotiated.info.actualBufferFrames();
            final int periodFrames = negotiated.info.periodFrames();
            final float[] mixScratch = new float[maxFrames * CHANNELS];
            final int sampleRate = negotiated.info.sampleRate();
            final WasapiSampleFormat format = negotiated.info.format();
            final boolean exclusive = negotiated.info.activeMode() == WasapiConfig.Mode.EXCLUSIVE;
            final long periodNanos = Math.max(1_000_000L,
                    Math.round(periodFrames * 1_000_000_000.0 / sampleRate));
            final long delayedWakeThresholdNanos = periodNanos + (periodNanos >>> 1); // > 1.5 * periodNanos
            final long waitTimeoutMs = Math.max(100L, Math.min(500L, (periodNanos * 4L) / 1_000_000L));

            int consecutiveTimeouts = 0;
            int consecutiveTransientErrors = 0;
            long lastWakeNanos = 0L;

            while (!stopRequested) {
                WasapiBackend.WaitOutcome waitOutcome = session.waitNext(waitTimeoutMs);
                if (waitOutcome == WasapiBackend.WaitOutcome.STOP_REQUESTED || stopRequested) {
                    cancelled++;
                    terminationReason = "stop-requested";
                    break;
                }
                if (waitOutcome == WasapiBackend.WaitOutcome.TIMEOUT) {
                    long now = nanoClock.getAsLong();
                    attempts++;
                    timeout++;
                    AudioDiagnostics diag = diagnostics;
                    if (diag != null) {
                        diag.stream(now, now, now, 0, AudioDiagnostics.TIMEOUT,
                                (float) globalPitchSupplier.getAsDouble(),
                                (float) timeStretchSupplier.getAsDouble());
                    }
                    if (++consecutiveTimeouts == 1) {
                        Logger.getGlobal().warning("WASAPI event wait timed out (" + waitTimeoutMs + "ms)");
                    }
                    if (consecutiveTimeouts >= MAX_CONSECUTIVE_TIMEOUTS) {
                        fatal++;
                        terminationReason = "consecutive-wait-timeouts(" + consecutiveTimeouts + ")";
                        Logger.getGlobal().warning("WASAPI stopping after " + consecutiveTimeouts
                                + " consecutive wait timeouts on endpoint=" + endpoint.id());
                        break;
                    }
                    continue;
                }
                if (waitOutcome == WasapiBackend.WaitOutcome.ERROR) {
                    long now = nanoClock.getAsLong();
                    attempts++;
                    fatal++;
                    AudioDiagnostics diag = diagnostics;
                    if (diag != null) {
                        diag.stream(now, now, now, 0, AudioDiagnostics.FAILED,
                                (float) globalPitchSupplier.getAsDouble(),
                                (float) timeStretchSupplier.getAsDouble());
                    }
                    terminationReason = "wait-error";
                    Logger.getGlobal().warning("WASAPI WaitForMultipleObjects failed; stopping audio engine");
                    break;
                }

                // AUDIO_READY
                if (consecutiveTimeouts > 0) {
                    Logger.getGlobal().info("WASAPI event wait recovered after " + consecutiveTimeouts + " timeout(s)");
                    consecutiveTimeouts = 0;
                }

                long wakeNow = nanoClock.getAsLong();
                long wakeGapNanos = lastWakeNanos != 0L ? Math.max(0L, wakeNow - lastWakeNanos) : 0L;
                boolean delayedWake = lastWakeNanos != 0L && wakeGapNanos > delayedWakeThresholdNanos;
                if (delayedWake) {
                    delayedWakes++;
                }
                if (wakeGapNanos > maxWakeGapNanos) {
                    maxWakeGapNanos = wakeGapNanos;
                }
                lastWakeNanos = wakeNow;

                int padding = -1;
                int framesToWrite;
                if (exclusive) {
                    framesToWrite = maxFrames;
                } else {
                    padding = client.getCurrentPadding();
                    if (padding < 0) {
                        attempts++;
                        fatal++;
                        recordRuntimeFatalHr(padding);
                        recordFailureDiag(wakeNow);
                        terminationReason = "padding-failed(" + WasapiBackend.formatHr(padding) + ")";
                        Logger.getGlobal().warning("WASAPI GetCurrentPadding failed hr="
                                + WasapiBackend.formatHr(padding) + "; stopping audio engine");
                        break;
                    }
                    framesToWrite = Math.min(maxFrames, maxFrames - padding);
                    if (framesToWrite <= 0) {
                        if (delayedWake) {
                            recordSkippedWakeDiag(wakeNow, wakeGapNanos, padding, periodFrames, maxFrames, true);
                        }
                        continue;
                    }
                }

                boolean paddingZero = !exclusive && padding == 0;
                boolean oversizedRefill = !exclusive && framesToWrite > periodFrames;
                if (paddingZero) {
                    paddingZeroCount++;
                }
                if (oversizedRefill) {
                    oversizedRefillCount++;
                }

                // Acquire WASAPI render buffer BEFORE mixing so transient GetBuffer errors never discard
                // mixed PCM or advance voice playheads.
                float gpitch = (float) globalPitchSupplier.getAsDouble();
                attempts++;
                int acqHr = renderClient.acquireBuffer(framesToWrite);
                if (acqHr < 0) {
                    long errNow = nanoClock.getAsLong();
                    if (isTransientBufferError(acqHr)) {
                        underflow++;
                        if (++consecutiveTransientErrors >= MAX_CONSECUTIVE_TRANSIENT_BUFFER_ERRORS) {
                            fatal++;
                            recordWasapiDiag(wakeNow, wakeNow, errNow, 0, AudioDiagnostics.FAILED, gpitch,
                                    wakeNow, wakeGapNanos, padding, framesToWrite, periodFrames, maxFrames,
                                    paddingZero, oversizedRefill, delayedWake);
                            terminationReason = "transient-buffer-errors(" + WasapiBackend.formatHr(acqHr) + ")";
                            Logger.getGlobal().warning("WASAPI stopping after " + consecutiveTransientErrors
                                    + " consecutive transient buffer errors hr=" + WasapiBackend.formatHr(acqHr));
                            break;
                        }
                        recordWasapiDiag(wakeNow, wakeNow, errNow, 0, AudioDiagnostics.UNDERFLOW, gpitch,
                                wakeNow, wakeGapNanos, padding, framesToWrite, periodFrames, maxFrames,
                                paddingZero, oversizedRefill, delayedWake);
                        continue;
                    }
                    fatal++;
                    recordRuntimeFatalHr(acqHr);
                    recordWasapiDiag(wakeNow, wakeNow, errNow, 0, AudioDiagnostics.FAILED, gpitch,
                            wakeNow, wakeGapNanos, padding, framesToWrite, periodFrames, maxFrames,
                            paddingZero, oversizedRefill, delayedWake);
                    terminationReason = "getBuffer-failed(" + WasapiBackend.formatHr(acqHr) + ")";
                    Logger.getGlobal().warning("WASAPI GetBuffer fatal error hr="
                            + WasapiBackend.formatHr(acqHr) + " on endpoint=" + endpoint.id()
                            + "; stopping audio engine (no silent device switch)");
                    break;
                }
                consecutiveTransientErrors = 0;

                long mixStarted = nanoClock.getAsLong();
                long writeStarted = mixStarted;
                int relHr;
                boolean bufferReleased = false;
                try {
                    mixCallback.mix(mixScratch, framesToWrite, gpitch, sampleRate);
                    writeStarted = nanoClock.getAsLong();
                    renderClient.writeAcquiredStereo(mixScratch, framesToWrite, format);
                    bufferReleased = true;
                    relHr = renderClient.releaseBuffer(framesToWrite, 0);
                } catch (Throwable mixOrWriteError) {
                    if (!bufferReleased) {
                        bufferReleased = true;
                        try {
                            renderClient.releaseBuffer(framesToWrite, WasapiBackend.AUDCLNT_BUFFERFLAGS_SILENT);
                        } catch (Throwable ignored) { }
                    }
                    throw mixOrWriteError;
                }
                long writeEnded = nanoClock.getAsLong();
                if (relHr < 0) {
                    fatal++;
                    recordRuntimeFatalHr(relHr);
                    recordWasapiDiag(mixStarted, writeStarted, writeEnded, 0, AudioDiagnostics.FAILED, gpitch,
                            wakeNow, wakeGapNanos, padding, framesToWrite, periodFrames, maxFrames,
                            paddingZero, oversizedRefill, delayedWake, 0, 0, 0f);
                    terminationReason = "releaseBuffer-failed(" + WasapiBackend.formatHr(relHr) + ")";
                    Logger.getGlobal().warning("WASAPI ReleaseBuffer fatal error hr="
                            + WasapiBackend.formatHr(relHr) + "; stopping audio engine");
                    break;
                }

                completed++;
                if (framesToWrite > maxFramesWritten) {
                    maxFramesWritten = framesToWrite;
                }
                // Diagnostics-only pre-clamp clipping/peak scan (runs after ReleaseBuffer, zero cost when
                // diagnostics == null, never mutates mixScratch so normal output stays 100% bit-exact).
                AudioDiagnostics diag = diagnostics;
                if (diag != null) {
                    int clippedSamples = 0;
                    int clipRuns = 0;
                    float maxPreClampPeak = 0f;
                    int samples = framesToWrite * CHANNELS;
                    boolean inClipRun = false;
                    for (int i = 0; i < samples; i++) {
                        float abs = Math.abs(mixScratch[i]);
                        if (Float.isFinite(abs) && abs > maxPreClampPeak) {
                            maxPreClampPeak = abs;
                        }
                        if (abs > 1.0f) {
                            clippedSamples++;
                            if (!inClipRun) {
                                clipRuns++;
                                inClipRun = true;
                            }
                        } else {
                            inClipRun = false;
                        }
                    }
                    diag.streamWasapi(mixStarted, writeStarted, writeEnded, framesToWrite, AudioDiagnostics.RETURNED,
                            gpitch, (float) timeStretchSupplier.getAsDouble(), wakeNow, wakeGapNanos, padding,
                            framesToWrite, periodFrames, maxFrames, paddingZero, oversizedRefill, delayedWake,
                            clippedSamples, clipRuns, maxPreClampPeak);
                }
            }
        } catch (Throwable error) {
            if (state == State.INITIALIZING) {
                initFailure = error;
                initFailureReason = error.getMessage() != null ? error.getMessage() : error.toString();
                state = State.FAILED;
            } else {
                fatal++;
                terminationReason = "exception(" + error.getClass().getSimpleName() + ")";
                Logger.getGlobal().log(Level.WARNING, "WASAPI mixer worker failed", error);
            }
        } finally {
            // Release latches in all paths so caller never hangs on unexpected init/start errors.
            initLatch.countDown();
            startResultLatch.countDown();
            if (started && client != null) {
                try { client.stop(); } catch (Throwable ignored) { }
            }
            if (renderClient != null) {
                try { renderClient.close(); } catch (Throwable ignored) { }
            }
            if (client != null) {
                try { client.close(); } catch (Throwable ignored) { }
            }
            activeSession.set(null);
            if (session != null) {
                try { session.close(); } catch (Throwable ignored) { }
            }
            double stopToExitMs = stopRequested
                    ? Math.max(0L, nanoClock.getAsLong() - stopRequestedNanos) / 1_000_000.0 : 0.0;
            long maxWakeGapUs = maxWakeGapNanos / 1000L;
            summary = new Summary(attempts, completed, underflow, timeout, fatal, cancelled, delayedWakes,
                    stopToExitMs, terminationReason, paddingZeroCount, oversizedRefillCount,
                    maxWakeGapUs, maxFramesWritten);
            if (state != State.FAILED) {
                state = State.CLOSED;
            }
            if (openInfo != null) {
                Logger.getGlobal().info(String.format(Locale.ROOT,
                        "WASAPI write summary [hardwareLatencyMeasured=false, hardwareUnderrunsMeasured=false]: "
                                + "mode=%s, endpointId=%s, attempts=%d, completed=%d, underflow=%d, timeout=%d, "
                                + "fatal=%d, cancelled=%d, delayedWakes=%d, paddingZero=%d, oversizedRefill=%d, "
                                + "maxWakeGapUs=%d, maxFramesWritten=%d, stopToExitMs=%.3f, reason=%s",
                        openInfo.activeMode(), openInfo.endpointId(), attempts, completed, underflow, timeout,
                        fatal, cancelled, delayedWakes, paddingZeroCount, oversizedRefillCount,
                        maxWakeGapUs, maxFramesWritten, stopToExitMs, terminationReason));
            }
            boolean runExitHook = false;
            synchronized (exitHookLock) {
                workerExited = true;
                if (exitHookArmed && !ownershipRevoked) {
                    runExitHook = true;
                    exitHookArmed = false;
                }
            }
            if (runExitHook && onWorkerExit != null) {
                try { onWorkerExit.run(); } catch (Throwable ignored) { }
            }
        }
    }

    private record NegotiatedStream(
            WasapiBackend.ClientHandle client,
            WasapiBackend.RenderClientHandle renderClient,
            OpenInfo info) { }

    private NegotiatedStream negotiateAndOpen(WasapiBackend.SessionContext session,
            WasapiConfig.EndpointInfo endpoint) {
        if (config.mode() == WasapiConfig.Mode.EXCLUSIVE) {
            NegotiatedStream excl = tryOpenExclusive(session, endpoint);
            if (excl != null) return excl;
            Logger.getGlobal().warning("WASAPI Exclusive failed on endpointId=" + endpoint.id()
                    + " (" + endpoint.friendlyName() + "), reason=" + initFailureReason
                    + "; trying SHARED_LOWLATENCY fallback on the same endpoint");
            NegotiatedStream shared = tryOpenSharedLowLatency(session, endpoint);
            if (shared != null) return shared;
            return null;
        }
        if (config.mode() == WasapiConfig.Mode.SHARED_LOWLATENCY) {
            return tryOpenSharedLowLatency(session, endpoint);
        }
        initFailureReason = "unsupported mode: " + config.mode();
        return null;
    }

    private NegotiatedStream tryOpenExclusive(WasapiBackend.SessionContext session,
            WasapiConfig.EndpointInfo endpoint) {
        WasapiBackend.ClientHandle probeClient = backend.activateAudioClient(session, endpoint.id());
        if (probeClient == null) {
            initFailureReason = "activateAudioClient returned null for endpointId=" + endpoint.id();
            return null;
        }
        int deviceDefaultRate = 0;
        WasapiBackend.DevicePeriods periods;
        try {
            periods = probeClient.getDevicePeriods();
            WasapiBackend.SharedPeriodInfo sharedInfo = probeClient.querySharedEnginePeriod();
            if (sharedInfo != null && sharedInfo.sampleRate() > 0) {
                deviceDefaultRate = sharedInfo.sampleRate();
            }
        } finally {
            probeClient.close();
        }
        if (periods == null || (periods.minPeriodHns() <= 0L && periods.defaultPeriodHns() <= 0L)) {
            initFailureReason = "GetDevicePeriod failed on endpointId=" + endpoint.id();
            return null;
        }

        int[] rates = WasapiConfig.candidateSampleRates(configuredSampleRate, deviceDefaultRate);
        String lastDetail = "no supported Exclusive stereo format";

        for (int rate : rates) {
            for (WasapiSampleFormat format : WasapiSampleFormat.EXCLUSIVE_NEGOTIATION_ORDER) {
                if (stopRequested) {
                    initFailureReason = "cancelled during Exclusive negotiation";
                    return null;
                }
                WasapiBackend.ClientHandle client = backend.activateAudioClient(session, endpoint.id());
                if (client == null) {
                    initFailureReason = "activateAudioClient failed during Exclusive negotiation";
                    return null;
                }
                boolean keepClient = false;
                WasapiBackend.RenderClientHandle renderClient = null;
                try {
                    if (!client.isExclusiveFormatSupported(rate, CHANNELS, format)) {
                        lastDetail = "unsupported format " + format + "@" + rate + "Hz";
                        continue;
                    }
                    long periodHns = WasapiConfig.selectExclusivePeriodHns(
                            config.requestedBufferFrames(), rate,
                            periods.minPeriodHns(), periods.defaultPeriodHns());
                    // Exclusive event-driven protocol requires bufferDuration == periodicity.
                    int hr = client.initializeExclusive(rate, CHANNELS, format, periodHns, periodHns);
                    if (hr == WasapiBackend.AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED) {
                        int alignedFrames = client.getBufferSize();
                        long alignedHns = WasapiConfig.alignedFramesToHns(alignedFrames, rate);
                        // Per MSDN: must release old IAudioClient and re-activate pinned endpoint before retry.
                        client.close();
                        client = null;
                        if (alignedHns <= 0L) {
                            lastDetail = "invalid aligned buffer frames=" + alignedFrames;
                            continue;
                        }
                        client = backend.activateAudioClient(session, endpoint.id());
                        if (client == null) {
                            initFailureReason = "re-activate failed after BUFFER_SIZE_NOT_ALIGNED";
                            return null;
                        }
                        hr = client.initializeExclusive(rate, CHANNELS, format, alignedHns, alignedHns);
                    }
                    if (hr < 0) {
                        lastDetail = "Initialize(EXCLUSIVE, " + format + "@" + rate + "Hz) hr="
                                + WasapiBackend.formatHr(hr);
                        if (hr == WasapiBackend.AUDCLNT_E_EXCLUSIVE_MODE_NOT_ALLOWED
                                || hr == WasapiBackend.AUDCLNT_E_DEVICE_IN_USE
                                || hr == WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED) {
                            initFailureReason = lastDetail;
                            return null;
                        }
                        continue;
                    }

                    int actualBufFrames = client.getBufferSize();
                    if (actualBufFrames <= 0) {
                        lastDetail = "invalid Exclusive GetBufferSize=" + actualBufFrames;
                        continue;
                    }
                    int evHr = client.setEventHandle(session);
                    if (evHr < 0) {
                        lastDetail = "SetEventHandle failed hr=" + WasapiBackend.formatHr(evHr);
                        continue;
                    }
                    renderClient = client.getRenderClient();
                    if (renderClient == null) {
                        lastDetail = "GetService(IAudioRenderClient) failed";
                        continue;
                    }
                    String primeError = primeSilentBuffer(renderClient, actualBufFrames);
                    if (primeError != null) {
                        lastDetail = primeError;
                        continue;
                    }
                    long streamLatHns = client.getStreamLatencyHns();
                    double periodMs = actualBufFrames * 1000.0 / rate;
                    double streamLatMs = streamLatHns >= 0L ? streamLatHns / 10_000.0 : -1.0;
                    OpenInfo info = new OpenInfo(
                            WasapiConfig.Mode.EXCLUSIVE,
                            endpoint.id(),
                            endpoint.friendlyName(),
                            rate,
                            CHANNELS,
                            format,
                            config.requestedBufferFrames(),
                            actualBufFrames,
                            actualBufFrames,
                            periodMs,
                            streamLatMs,
                            session.isMmcssProAudioActive());
                    keepClient = true;
                    return new NegotiatedStream(client, renderClient, info);
                } finally {
                    if (!keepClient) {
                        if (renderClient != null) {
                            try { renderClient.close(); } catch (Throwable ignored) { }
                        }
                        if (client != null) {
                            client.close();
                        }
                    }
                }
            }
        }
        initFailureReason = lastDetail;
        return null;
    }

    private NegotiatedStream tryOpenSharedLowLatency(WasapiBackend.SessionContext session,
            WasapiConfig.EndpointInfo endpoint) {
        WasapiBackend.ClientHandle client = backend.activateAudioClient(session, endpoint.id());
        if (client == null) {
            initFailureReason = "activateAudioClient returned null for SHARED_LOWLATENCY on endpointId="
                    + endpoint.id();
            return null;
        }
        boolean keepClient = false;
        WasapiBackend.RenderClientHandle renderClient = null;
        try {
            WasapiBackend.SharedPeriodInfo sp = client.querySharedEnginePeriod();
            if (sp == null || sp.format() == null || sp.channels() != CHANNELS || sp.sampleRate() <= 0) {
                initFailureReason = "IAudioClient3 shared mix format unavailable or non-stereo on endpointId="
                        + endpoint.id();
                return null;
            }
            int periodFrames = WasapiConfig.selectSharedEnginePeriod(
                    config.requestedBufferFrames(),
                    sp.defaultPeriodFrames(),
                    sp.fundamentalPeriodFrames(),
                    sp.minPeriodFrames(),
                    sp.maxPeriodFrames());
            if (periodFrames <= 0) {
                initFailureReason = "invalid shared engine period bounds [min=" + sp.minPeriodFrames()
                        + ", max=" + sp.maxPeriodFrames() + ", fundamental=" + sp.fundamentalPeriodFrames() + "]";
                return null;
            }
            int hr = client.initializeSharedLowLatency(periodFrames);
            if (hr < 0) {
                initFailureReason = "InitializeSharedAudioStream(period=" + periodFrames + ") failed hr="
                        + WasapiBackend.formatHr(hr);
                return null;
            }
            int actualBufFrames = client.getBufferSize();
            if (actualBufFrames <= 0) {
                initFailureReason = "invalid Shared GetBufferSize=" + actualBufFrames;
                return null;
            }
            int evHr = client.setEventHandle(session);
            if (evHr < 0) {
                initFailureReason = "Shared SetEventHandle failed hr=" + WasapiBackend.formatHr(evHr);
                return null;
            }
            renderClient = client.getRenderClient();
            if (renderClient == null) {
                initFailureReason = "Shared GetService(IAudioRenderClient) failed";
                return null;
            }
            String primeError = primeSilentBuffer(renderClient, actualBufFrames);
            if (primeError != null) {
                initFailureReason = "Shared " + primeError;
                return null;
            }
            long streamLatHns = client.getStreamLatencyHns();
            double periodMs = periodFrames * 1000.0 / sp.sampleRate();
            double streamLatMs = streamLatHns >= 0L ? streamLatHns / 10_000.0 : -1.0;
            OpenInfo info = new OpenInfo(
                    WasapiConfig.Mode.SHARED_LOWLATENCY,
                    endpoint.id(),
                    endpoint.friendlyName(),
                    sp.sampleRate(),
                    CHANNELS,
                    sp.format(),
                    config.requestedBufferFrames(),
                    actualBufFrames,
                    periodFrames,
                    periodMs,
                    streamLatMs,
                    session.isMmcssProAudioActive());
            keepClient = true;
            return new NegotiatedStream(client, renderClient, info);
        } finally {
            if (!keepClient) {
                if (renderClient != null) {
                    try { renderClient.close(); } catch (Throwable ignored) { }
                }
                client.close();
            }
        }
    }

    private static String primeSilentBuffer(WasapiBackend.RenderClientHandle renderClient, int frames) {
        int primeHr = renderClient.acquireBuffer(frames);
        if (primeHr < 0) {
            return "pre-fill GetBuffer failed hr=" + WasapiBackend.formatHr(primeHr);
        }
        int primeRelHr = renderClient.releaseBuffer(frames, WasapiBackend.AUDCLNT_BUFFERFLAGS_SILENT);
        if (primeRelHr < 0) {
            return "pre-fill ReleaseBuffer failed hr=" + WasapiBackend.formatHr(primeRelHr);
        }
        return null;
    }

    private void recordFailureDiag(long now) {
        recordDiag(now, now, now, 0, AudioDiagnostics.FAILED, (float) globalPitchSupplier.getAsDouble());
    }

    private void recordDiag(long started, long writeStarted, long ended, int frames, int outcome, float gpitch) {
        AudioDiagnostics diag = diagnostics;
        if (diag != null) {
            diag.stream(started, writeStarted, ended, frames, outcome, gpitch,
                    (float) timeStretchSupplier.getAsDouble());
        }
    }

    private void recordWasapiDiag(long started, long writeStarted, long ended, int submittedFrames, int outcome,
            float gpitch, long wakeMonoNanos, long wakeGapNanos, int paddingFrames, int attemptedFrames,
            int periodFrames, int actualBufferFrames, boolean paddingZero, boolean oversizedRefill,
            boolean delayedWake) {
        recordWasapiDiag(started, writeStarted, ended, submittedFrames, outcome, gpitch,
                wakeMonoNanos, wakeGapNanos, paddingFrames, attemptedFrames, periodFrames, actualBufferFrames,
                paddingZero, oversizedRefill, delayedWake, 0, 0, 0f);
    }

    private void recordWasapiDiag(long started, long writeStarted, long ended, int submittedFrames, int outcome,
            float gpitch, long wakeMonoNanos, long wakeGapNanos, int paddingFrames, int attemptedFrames,
            int periodFrames, int actualBufferFrames, boolean paddingZero, boolean oversizedRefill,
            boolean delayedWake, int clippedSamples, int clipRuns, float maxPreClampPeak) {
        AudioDiagnostics diag = diagnostics;
        if (diag != null) {
            diag.streamWasapi(started, writeStarted, ended, submittedFrames, outcome, gpitch,
                    (float) timeStretchSupplier.getAsDouble(), wakeMonoNanos, wakeGapNanos, paddingFrames,
                    attemptedFrames, periodFrames, actualBufferFrames, paddingZero, oversizedRefill, delayedWake,
                    clippedSamples, clipRuns, maxPreClampPeak);
        }
    }

    private void recordSkippedWakeDiag(long wakeMonoNanos, long wakeGapNanos, int paddingFrames,
            int periodFrames, int actualBufferFrames, boolean delayedWake) {
        AudioDiagnostics diag = diagnostics;
        if (diag != null) {
            diag.recordWasapiSkippedWake(wakeMonoNanos, wakeGapNanos, paddingFrames,
                    periodFrames, actualBufferFrames, delayedWake);
        }
    }

    private static boolean isTransientBufferError(int hr) {
        return hr == WasapiBackend.AUDCLNT_E_BUFFER_ERROR
                || hr == WasapiBackend.AUDCLNT_E_BUFFER_TOO_LARGE
                || hr == WasapiBackend.AUDCLNT_E_BUFFER_OPERATION_PENDING;
    }

    private static void logOpenedStream(OpenInfo info) {
        Logger.getGlobal().info(String.format(Locale.ROOT,
                "WASAPI stream opened [hardwareLatencyMeasured=false, reportedByOSOnly=true]: "
                        + "mode=%s, endpointId=%s, endpointName=%s, sampleRate=%d, channels=%d, format=%s, "
                        + "requestedBufferFrames=%d, actualBufferFrames=%d (%.2fms), periodFrames=%d (%.2fms), "
                        + "reportedStreamLatencyMs=%.2f, mmcssProAudio=%s",
                info.activeMode(), info.endpointId(), info.endpointName(), info.sampleRate(), info.channels(),
                info.format(), info.requestedBufferFrames(), info.actualBufferFrames(),
                info.actualBufferFrames() * 1000.0 / info.sampleRate(),
                info.periodFrames(), info.periodMs(), info.reportedStreamLatencyMs(), info.mmcssProAudio()));
    }
}
