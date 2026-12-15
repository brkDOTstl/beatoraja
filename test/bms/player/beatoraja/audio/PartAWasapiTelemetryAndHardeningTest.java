package bms.player.beatoraja.audio;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.management.ListenerNotFoundException;
import javax.management.MBeanNotificationInfo;
import javax.management.NotificationEmitter;
import javax.management.NotificationFilter;
import javax.management.NotificationListener;

import bms.player.beatoraja.audio.AudioDiagnostics.ClockDriftSnapshot;
import bms.player.beatoraja.audio.AudioDiagnostics.Snapshot;
import bms.player.beatoraja.audio.AudioDiagnostics.WasapiTelemetrySnapshot;

/**
 * Native-free headless regression tests for Part A Track 1 (WASAPI hardening, honest underrun/wake/clip
 * telemetry, rate-limited anomaly lines, JVM-start-calibrated GC correlation, and wait-free seqlock):
 * 1) Acquire-before-mix (0 mix calls on transient GetBuffer errors) + SILENT release without double-release;
 * 2) padding==0, oversized refill (>periodFrames), and >1.5*periodNanos delayed-wake threshold (session + window);
 * 3) Diagnostics-only pre-clamp clipping/peak telemetry with bit-exact normal output;
 * 4) Rate-limited timestamped WASAPI anomaly lines (escalation + suppression) + GcPauseMonitor calibration/lifecycle;
 * 5) Multi-threaded seqlock stress test (wait-free producer vs concurrent readers + soundLock isolation).
 */
public final class PartAWasapiTelemetryAndHardeningTest {

	public static void main(String[] args) throws Exception {
		testAcquireBeforeMixOnTransientBufferErrors();
		testSilentReleaseOnMixOrWriteFailureWithoutDoubleRelease();
		testPaddingZeroOversizedRefillAndDelayedWakeThreshold();
		testPreClampClippingAndPeakTelemetryWithBitExactOutput();
		testRateLimitedWasapiAnomalyLinesAndEscalation();
		testSingleAnchorWakeMonoToWallMillisAlignment();
		testGcCalibrationConcurrentTaggingAndMonitorLifecycle();
		testGcPauseMonitorPartialAttachRollback();
		testSeqlockExhaustionLastGoodFrameFallbackWithoutAdvancingWindow();
		testMultithreadedSeqlockStressNoTornSnapshots();
		testReporterOomAndRuntimeExceptionGuard();
		System.out.println("PartAWasapiTelemetryAndHardeningTest passed");
	}

	private static void testAcquireBeforeMixOnTransientBufferErrors() throws Exception {
		MiniWasapiBackend backend = new MiniWasapiBackend();
		backend.sharedBufferFrames = 738;
		backend.paddingQueue.addAll(List.of(402, 402, 402)); // 336 frames each
		backend.runtimeAcquireHrQueue.addAll(List.of(
				WasapiBackend.AUDCLNT_E_BUFFER_ERROR,
				WasapiBackend.AUDCLNT_E_BUFFER_TOO_LARGE,
				WasapiBackend.S_OK));

		AtomicInteger mixCalls = new AtomicInteger();
		CountDownLatch renderedOnce = new CountDownLatch(1);
		WindowsWasapiEngine engine = WindowsWasapiEngine.open(
				backend,
				new WasapiConfig(WasapiConfig.Mode.SHARED_LOWLATENCY, 336),
				"",
				48_000,
				(out, frames, pitch, rate) -> {
					mixCalls.incrementAndGet();
					out[0] = 0.25f;
					out[1] = -0.25f;
					renderedOnce.countDown();
				},
				() -> 1.0,
				() -> 1.0,
				System::nanoTime,
				3000L,
				2000L,
				null);
		check(engine != null, "shared engine should open");

		backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
		backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
		backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
		check(engine.start(), "engine must start");
		check(renderedOnce.await(5, TimeUnit.SECONDS), "third S_OK wake must render once");
		engine.dispose();

		check(mixCalls.get() == 1,
				"acquire-before-mix must invoke mixCallback 0 times on BUFFER_ERROR/BUFFER_TOO_LARGE and 1 time on S_OK, got "
						+ mixCalls.get());
		var summary = engine.getSummary();
		check(summary.attempts() == 3L && summary.underflow() == 2L && summary.completed() == 1L && summary.fatal() == 0L,
				"transient acquire summary mismatch: " + summary);
		backend.assertZeroLeaks("acquire-before-mix transient errors");
	}

	private static void testSilentReleaseOnMixOrWriteFailureWithoutDoubleRelease() throws Exception {
		// Case A: mixCallback throws in EXCLUSIVE mode -> single releaseBuffer(144, AUDCLNT_BUFFERFLAGS_SILENT)
		{
			MiniWasapiBackend backend = new MiniWasapiBackend();
			backend.exclusiveBufferFrames = 144;
			CountDownLatch exited = new CountDownLatch(1);
			WindowsWasapiEngine engine = WindowsWasapiEngine.open(
					backend,
					new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
					"",
					48_000,
					(out, frames, pitch, rate) -> {
						throw new RuntimeException("injected exclusive mix failure");
					},
					() -> 1.0,
					() -> 1.0,
					System::nanoTime,
					3000L,
					2000L,
					exited::countDown);
			check(engine != null, "exclusive engine opened");
			backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
			check(engine.start(), "started");
			engine.confirmActiveOwner();
			check(exited.await(5, TimeUnit.SECONDS), "worker exited after mix exception");
			engine.dispose();

			check(backend.runtimeReleaseCalls.size() == 1,
					"mix throw must call releaseBuffer exactly once, got " + backend.runtimeReleaseCalls);
			check(backend.runtimeReleaseCalls.get(0).equals(new ReleaseCall(144, WasapiBackend.AUDCLNT_BUFFERFLAGS_SILENT)),
					"mix throw must release (framesToWrite, AUDCLNT_BUFFERFLAGS_SILENT), never (0, 0): "
							+ backend.runtimeReleaseCalls);
			check(engine.getSummary().fatal() == 1L
					&& engine.getSummary().terminationReason().startsWith("exception("),
					"mix throw fatal summary mismatch: " + engine.getSummary());
			backend.assertZeroLeaks("exclusive mix throw");
		}

		// Case B: writeAcquiredStereo throws in SHARED_LOWLATENCY mode -> single releaseBuffer(336, SILENT)
		{
			MiniWasapiBackend backend = new MiniWasapiBackend();
			backend.sharedBufferFrames = 738;
			backend.paddingQueue.add(402); // framesToWrite == 336
			backend.throwOnWriteAcquired = true;
			CountDownLatch exited = new CountDownLatch(1);
			WindowsWasapiEngine engine = WindowsWasapiEngine.open(
					backend,
					new WasapiConfig(WasapiConfig.Mode.SHARED_LOWLATENCY, 336),
					"",
					48_000,
					(out, frames, pitch, rate) -> {
						out[0] = 0.5f;
					},
					() -> 1.0,
					() -> 1.0,
					System::nanoTime,
					3000L,
					2000L,
					exited::countDown);
			check(engine != null, "shared engine opened");
			backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
			check(engine.start(), "started");
			engine.confirmActiveOwner();
			check(exited.await(5, TimeUnit.SECONDS), "worker exited after writeAcquiredStereo throw");
			engine.dispose();

			check(backend.runtimeReleaseCalls.size() == 1,
					"writeAcquiredStereo throw must release exactly once, got " + backend.runtimeReleaseCalls);
			check(backend.runtimeReleaseCalls.get(0).equals(new ReleaseCall(336, WasapiBackend.AUDCLNT_BUFFERFLAGS_SILENT)),
					"writeAcquiredStereo throw must release (336, SILENT): " + backend.runtimeReleaseCalls);
			backend.assertZeroLeaks("shared write throw");
		}

		// Case C: releaseBuffer(framesToWrite, 0) itself throws -> NEVER double-released!
		{
			MiniWasapiBackend backend = new MiniWasapiBackend();
			backend.exclusiveBufferFrames = 144;
			backend.throwOnRuntimeRelease = true;
			CountDownLatch exited = new CountDownLatch(1);
			WindowsWasapiEngine engine = WindowsWasapiEngine.open(
					backend,
					new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
					"",
					48_000,
					(out, frames, pitch, rate) -> { },
					() -> 1.0,
					() -> 1.0,
					System::nanoTime,
					3000L,
					2000L,
					exited::countDown);
			check(engine != null, "exclusive engine opened");
			backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
			check(engine.start(), "started");
			engine.confirmActiveOwner();
			check(exited.await(5, TimeUnit.SECONDS), "worker exited after releaseBuffer throw");
			engine.dispose();

			check(backend.runtimeReleaseCalls.size() == 1
					&& backend.runtimeReleaseCalls.get(0).equals(new ReleaseCall(144, 0)),
					"releaseBuffer throw must NOT trigger double-release: " + backend.runtimeReleaseCalls);
			backend.assertZeroLeaks("releaseBuffer throw no double release");
		}

		// Case D: releaseBuffer(framesToWrite, 0) returns negative HRESULT -> fatal stop, NO double-release
		{
			MiniWasapiBackend backend = new MiniWasapiBackend();
			backend.exclusiveBufferFrames = 144;
			backend.runtimeReleaseHr = WasapiBackend.AUDCLNT_E_DEVICE_INVALIDATED;
			CountDownLatch exited = new CountDownLatch(1);
			WindowsWasapiEngine engine = WindowsWasapiEngine.open(
					backend,
					new WasapiConfig(WasapiConfig.Mode.EXCLUSIVE, 144),
					"",
					48_000,
					(out, frames, pitch, rate) -> { },
					() -> 1.0,
					() -> 1.0,
					System::nanoTime,
					3000L,
					2000L,
					exited::countDown);
			check(engine != null, "exclusive engine opened");
			backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
			check(engine.start(), "started");
			engine.confirmActiveOwner();
			check(exited.await(5, TimeUnit.SECONDS), "worker exited after releaseBuffer HRESULT failure");
			engine.dispose();

			check(backend.runtimeReleaseCalls.size() == 1
					&& backend.runtimeReleaseCalls.get(0).equals(new ReleaseCall(144, 0)),
					"releaseBuffer HRESULT error must NOT double-release: " + backend.runtimeReleaseCalls);
			check(engine.getSummary().fatal() == 1L
					&& engine.getSummary().terminationReason().startsWith("releaseBuffer-failed"),
					"releaseBuffer HRESULT fatal summary mismatch: " + engine.getSummary());
			backend.assertZeroLeaks("releaseBuffer HRESULT no double release");
		}
	}

	private static void testPaddingZeroOversizedRefillAndDelayedWakeThreshold() throws Exception {
		// Shared period = 336f @ 48kHz = 7.0ms -> delayedWake threshold = 1.5 * 7.0ms = 10.5ms (10_500_000ns)
		MiniWasapiBackend backend = new MiniWasapiBackend();
		backend.sharedBufferFrames = 738;
		// Wake 1: pad=402 (ftw=336, baseline)
		// Wake 2: +10.0ms (<=10.5ms NOT delayed!), pad=402 (ftw=336)
		// Wake 3: +11.0ms (>10.5ms DELAYED!), pad=200 (ftw=538 > 336 OVERSIZED!)
		// Wake 4: +12.0ms (>10.5ms DELAYED!), pad=0 (PADDING_ZERO + ftw=738 OVERSIZED!)
		// [report() advances window here]
		// Wake 5: +7.0ms (clean), pad=402 (ftw=336)
		backend.paddingQueue.addAll(List.of(402, 402, 200, 0, 402));
		Deque<Long> wakeGapsNs = new ArrayDeque<>(List.of(
				0L,
				10_000_000L, // 10.0ms <= 10.5ms -> NOT delayed
				11_000_000L, // 11.0ms >  10.5ms -> delayed
				12_000_000L, // 12.0ms >  10.5ms -> delayed + padding==0 + oversized
				7_000_000L   // 7.0ms clean window 2
		));
		AtomicLong fakeClock = new AtomicLong(5_000_000_000L);
		backend.beforeAudioReadyReturn = () -> {
			Long delta = wakeGapsNs.pollFirst();
			if (delta != null && delta > 0L) {
				fakeClock.addAndGet(delta);
			}
		};

		CountDownLatch wake4Done = new CountDownLatch(4);
		CountDownLatch wake5Done = new CountDownLatch(5);
		backend.onReleaseBuffer = () -> {
			wake4Done.countDown();
			wake5Done.countDown();
		};

		WindowsWasapiEngine engine = WindowsWasapiEngine.open(
				backend,
				new WasapiConfig(WasapiConfig.Mode.SHARED_LOWLATENCY, 336),
				"",
				48_000,
				(out, frames, pitch, rate) -> { },
				() -> 1.0,
				() -> 1.0,
				fakeClock::get,
				3000L,
				2000L,
				null);
		check(engine != null, "shared engine opened");

		AudioDiagnostics diag = new AudioDiagnostics("wasapi-thresholds", 48_000, 336, 60_000);
		engine.setDiagnostics(diag);

		List<String> logMessages = Collections.synchronizedList(new ArrayList<>());
		Handler handler = captureLogs(logMessages);
		Logger global = Logger.getGlobal();
		global.addHandler(handler);
		try {
			for (int i = 0; i < 4; i++) backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
			check(engine.start(), "started");
			check(wake4Done.await(5, TimeUnit.SECONDS), "first 4 wakes must complete");

			// Wait briefly for streamWasapi() after releaseBuffer on wake 4
			awaitCondition(() -> diag.wasapiSnapshot().observations() == 4L,
					"diagnostics must record all 4 wakes");

			WasapiTelemetrySnapshot w1Peek = diag.wasapiSnapshot();
			check(w1Peek.observations() == 4L
					&& w1Peek.paddingZeroCount() == 1L && w1Peek.windowPaddingZeroCount() == 1L
					&& w1Peek.oversizedRefillCount() == 2L && w1Peek.windowOversizedRefillCount() == 2L
					&& w1Peek.delayedWakeCount() == 2L && w1Peek.windowDelayedWakeCount() == 2L
					&& w1Peek.maxWakeGapUs() == 12_000L && w1Peek.windowMaxWakeGapUs() == 12_000L
					&& w1Peek.maxFramesWritten() == 738 && w1Peek.windowMaxFramesWritten() == 738,
					"Window 1 WasapiTelemetrySnapshot mismatch: " + w1Peek);

			// report() logs WasapiTelemetry[...] with separate counters and resets per-window metrics
			logMessages.clear();
			diag.report();
			String summaryLine = logMessages.stream()
					.filter(m -> m.contains("WasapiTelemetry["))
					.findFirst().orElse(null);
			check(summaryLine != null, "report() must append WasapiTelemetry[...] when observations > 0");
			check(summaryLine.contains("paddingZero=1, winPaddingZero=1")
					&& summaryLine.contains("oversizedRefill=2, winOversizedRefill=2")
					&& summaryLine.contains("delayedWakes=2, winDelayedWakes=2")
					&& summaryLine.contains("maxWakeGapUs=12000, winMaxWakeGapUs=12000")
					&& summaryLine.contains("maxFramesWritten=738, winMaxFramesWritten=738"),
					"report() WasapiTelemetry fields mismatch: " + summaryLine);

			// Immediately after report(), window counters reset to 0 while session totals remain
			WasapiTelemetrySnapshot postReport = diag.wasapiSnapshot();
			check(postReport.paddingZeroCount() == 1L && postReport.windowPaddingZeroCount() == 0L
					&& postReport.oversizedRefillCount() == 2L && postReport.windowOversizedRefillCount() == 0L
					&& postReport.delayedWakeCount() == 2L && postReport.windowDelayedWakeCount() == 0L
					&& postReport.maxWakeGapUs() == 12_000L && postReport.windowMaxWakeGapUs() == 0L
					&& postReport.maxFramesWritten() == 738 && postReport.windowMaxFramesWritten() == 0,
					"post-report window reset mismatch: " + postReport);

			// Wake 5 (clean 7ms wake in Window 2) updates window maxes cleanly without bumping anomaly counts
			backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
			check(wake5Done.await(5, TimeUnit.SECONDS), "wake 5 must complete");
			awaitCondition(() -> diag.wasapiSnapshot().observations() == 5L,
					"diagnostics must record wake 5");

			WasapiTelemetrySnapshot w2 = diag.wasapiSnapshot();
			check(w2.paddingZeroCount() == 1L && w2.windowPaddingZeroCount() == 0L
					&& w2.oversizedRefillCount() == 2L && w2.windowOversizedRefillCount() == 0L
					&& w2.delayedWakeCount() == 2L && w2.windowDelayedWakeCount() == 0L
					&& w2.maxWakeGapUs() == 12_000L && w2.windowMaxWakeGapUs() == 7_000L
					&& w2.maxFramesWritten() == 738 && w2.windowMaxFramesWritten() == 336,
					"Window 2 clean wake telemetry mismatch: " + w2);

			engine.dispose();
			var sum = engine.getSummary();
			check(sum.completed() == 5L && sum.delayedWakes() == 2L
					&& sum.paddingZeroCount() == 1L && sum.oversizedRefillCount() == 2L
					&& sum.maxWakeGapUs() == 12_000L && sum.maxFramesWritten() == 738,
					"WindowsWasapiEngine.Summary mismatch: " + sum);
		} finally {
			global.removeHandler(handler);
			engine.dispose();
			diag.close();
		}
		backend.assertZeroLeaks("thresholds & telemetry");
	}

	private static void testPreClampClippingAndPeakTelemetryWithBitExactOutput() throws Exception {
		// Stereo 16-frame buffer (32 floats):
		//   [0]=0.5f, [1]=-0.75f  (normal)
		//   [2]=1.25f, [3]=-1.80f (clip run #1: 2 clipped samples, peak 1.80)
		//   [4]=0.25f             (normal)
		//   [5]=1.50f             (clip run #2: 1 clipped sample)
		//   [6]=Float.NaN         (non-finite ignored for finite peak)
		//   [7..31]=0.0f
		float[] clipPattern = new float[16 * 2];
		clipPattern[0] = 0.5f;
		clipPattern[1] = -0.75f;
		clipPattern[2] = 1.25f;
		clipPattern[3] = -1.80f;
		clipPattern[4] = 0.25f;
		clipPattern[5] = 1.50f;
		clipPattern[6] = Float.NaN;

		float[] cleanPattern = new float[16 * 2];
		cleanPattern[0] = 0.625f;
		cleanPattern[1] = -0.375f;

		// Reference bit-exact conversion via WasapiSampleConverter (without diagnostics/limiter)
		ByteBuffer expectedClipBuf = ByteBuffer.allocate(16 * 8).order(ByteOrder.LITTLE_ENDIAN);
		WasapiSampleConverter.convertStereo(clipPattern, 16, WasapiSampleFormat.FLOAT32, expectedClipBuf);
		byte[] expectedClipBytes = expectedClipBuf.array();

		MiniWasapiBackend backend = new MiniWasapiBackend();
		backend.sharedPeriodInfo = new WasapiBackend.SharedPeriodInfo(
				48_000, 2, WasapiSampleConverter.SPEAKER_STEREO_MASK, WasapiSampleFormat.FLOAT32,
				16, 16, 16, 32);
		backend.sharedBufferFrames = 32;
		backend.paddingQueue.addAll(List.of(16, 16)); // 16 frames per wake

		AtomicInteger mixIdx = new AtomicInteger();
		CountDownLatch done1 = new CountDownLatch(1);
		CountDownLatch done2 = new CountDownLatch(2);
		backend.onReleaseBuffer = () -> {
			done1.countDown();
			done2.countDown();
		};

		WindowsWasapiEngine engine = WindowsWasapiEngine.open(
				backend,
				new WasapiConfig(WasapiConfig.Mode.SHARED_LOWLATENCY, 16),
				"",
				48_000,
				(out, frames, pitch, rate) -> {
					float[] src = mixIdx.getAndIncrement() == 0 ? clipPattern : cleanPattern;
					System.arraycopy(src, 0, out, 0, frames * 2);
				},
				() -> 1.0,
				() -> 1.0,
				System::nanoTime,
				3000L,
				2000L,
				null);
		check(engine != null, "clip test engine opened");
		AudioDiagnostics diag = new AudioDiagnostics("clip-test", 48_000, 16, 60_000);
		engine.setDiagnostics(diag);
		try {
			backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
			check(engine.start(), "started");
			check(done1.await(5, TimeUnit.SECONDS), "buffer 1 rendered");
			awaitCondition(() -> diag.wasapiSnapshot().observations() == 1L, "obs 1 recorded");

			// Output bytes MUST be 100% bit-exact to WasapiSampleConverter (no limiter alteration!)
			check(java.util.Arrays.equals(backend.lastReleasedBytes, expectedClipBytes),
					"pre-clamp telemetry must keep rendered PCM 100% bit-exact");

			WasapiTelemetrySnapshot s1 = diag.wasapiSnapshot(true); // advance window
			check(s1.clippedSamples() == 3L && s1.windowClippedSamples() == 3L,
					"expected 3 clippedSamples, got " + s1);
			check(s1.clipRuns() == 2L && s1.windowClipRuns() == 2L,
					"expected 2 clipRuns, got " + s1);
			check(Math.abs(s1.maxPreClampPeak() - 1.80f) < 1e-6f
					&& Math.abs(s1.windowMaxPreClampPeak() - 1.80f) < 1e-6f,
					"expected maxPreClampPeak=1.80, got " + s1);

			// Window 2: clean buffer (0 clipped, window peak = 0.625, session peak stays 1.80)
			backend.enqueueWait(WasapiBackend.WaitOutcome.AUDIO_READY);
			check(done2.await(5, TimeUnit.SECONDS), "buffer 2 rendered");
			awaitCondition(() -> diag.wasapiSnapshot().observations() == 2L, "obs 2 recorded");

			WasapiTelemetrySnapshot s2 = diag.wasapiSnapshot();
			check(s2.clippedSamples() == 3L && s2.windowClippedSamples() == 0L
					&& s2.clipRuns() == 2L && s2.windowClipRuns() == 0L
					&& Math.abs(s2.maxPreClampPeak() - 1.80f) < 1e-6f
					&& Math.abs(s2.windowMaxPreClampPeak() - 0.625f) < 1e-6f,
					"Window 2 clip/peak telemetry mismatch: " + s2);

			String formatted = AudioDiagnostics.formatWasapi(s2);
			check(formatted.contains("clippedSamples=3, winClippedSamples=0")
					&& formatted.contains("clipRuns=2, winClipRuns=0")
					&& formatted.contains("maxPreClampPeak=1.8000, winMaxPreClampPeak=0.6250"),
					"formatWasapi clip fields mismatch: " + formatted);
		} finally {
			engine.dispose();
			diag.close();
		}
		backend.assertZeroLeaks("pre-clamp clip telemetry");
	}

	private static void testRateLimitedWasapiAnomalyLinesAndEscalation() {
		AudioDiagnostics d = new AudioDiagnostics("anom-test", 48_000, 336, 60_000);
		List<String> logged = Collections.synchronizedList(new ArrayList<>());
		Handler handler = captureLogs(logged);
		Logger global = Logger.getGlobal();
		global.addHandler(handler);
		try {
			// 1) t=1000ms: DELAYED_WAKE -> emitted (suppressed=0)
			d.streamWasapi(0, 100_000, 200_000, 336, AudioDiagnostics.RETURNED, 1f, 1f,
					1_000_000_000L, 12_000_000L, 200, 336, 336, 738, false, false, true);
			// 2) t=1010ms (+10ms < 50ms): DELAYED_WAKE -> suppressed (#1)
			d.streamWasapi(0, 100_000, 200_000, 336, AudioDiagnostics.RETURNED, 1f, 1f,
					1_010_000_000L, 13_000_000L, 180, 336, 336, 738, false, false, true);
			// 3) t=1020ms (+20ms < 50ms): DELAYED_WAKE -> suppressed (#2)
			d.streamWasapi(0, 100_000, 200_000, 336, AudioDiagnostics.RETURNED, 1f, 1f,
					1_020_000_000L, 14_000_000L, 160, 336, 336, 738, false, false, true);
			// 4) t=1025ms (+25ms < 50ms): escalation DELAYED_WAKE -> PADDING_ZERO bypasses 50ms limit! (suppressed=2)
			d.streamWasapi(0, 100_000, 200_000, 738, AudioDiagnostics.RETURNED, 1f, 1f,
					1_025_000_000L, 18_500_000L, 0, 738, 336, 738, true, true, true);
			// 5) t=1035ms (+10ms after PADDING_ZERO): same severity -> suppressed (#1 since last emit, total dropped=3)
			d.streamWasapi(0, 100_000, 200_000, 738, AudioDiagnostics.RETURNED, 1f, 1f,
					1_035_000_000L, 15_000_000L, 0, 738, 336, 738, true, true, true);
			// 6) t=1085ms (+60ms >= 50ms after #4): rate window expired -> emitted (suppressed=1)
			d.streamWasapi(0, 100_000, 200_000, 738, AudioDiagnostics.RETURNED, 1f, 1f,
					1_085_000_000L, 7_000_000L, 0, 738, 336, 738, true, false, false);

			int emitted = d.drainWasapiAnomalies();
			check(emitted == 3, "expected 3 emitted anomaly lines (initial + escalation + post-50ms), got " + emitted);
			check(d.wasapiSnapshot().anomaliesDropped() == 3L,
					"expected anomaliesDropped==3, got " + d.wasapiSnapshot().anomaliesDropped());
			check(logged.size() == 3, "expected 3 logged warning messages, got " + logged.size());

			String l0 = logged.get(0);
			check(l0.contains("monoMs=1000.000, wallMs=")
					&& l0.contains("reason=DELAYED_WAKE")
					&& l0.contains("padding=200, framesToWrite=336, periodFrames=336, actualBufferFrames=738")
					&& l0.contains("wakeGapMs=12.000, suppressed=0"),
					"anomaly line 0 mismatch: " + l0);

			String l1 = logged.get(1);
			check(l1.contains("monoMs=1025.000, wallMs=")
					&& l1.contains("reason=PADDING_ZERO+DELAYED_WAKE+OVERSIZED_REFILL")
					&& l1.contains("padding=0, framesToWrite=738, periodFrames=336, actualBufferFrames=738")
					&& l1.contains("wakeGapMs=18.500, suppressed=2"),
					"anomaly line 1 (escalation) mismatch: " + l1);

			String l2 = logged.get(2);
			check(l2.contains("monoMs=1085.000, wallMs=")
					&& l2.contains("reason=PADDING_ZERO,")
					&& l2.contains("padding=0")
					&& l2.contains("suppressed=1"),
					"anomaly line 2 (post-50ms) mismatch: " + l2);
		} finally {
			global.removeHandler(handler);
			d.close();
		}
	}

	private static void testGcCalibrationConcurrentTaggingAndMonitorLifecycle() throws Exception {
		// 1) Concurrent cycles MUST be tagged stwPause=false; STW pauses MUST be tagged stwPause=true
		check(!AudioDiagnostics.isStwGcPause("ZGC Cycles", "end of GC cycle"), "ZGC Cycles -> stwPause=false");
		check(!AudioDiagnostics.isStwGcPause("G1 Concurrent GC", "end of GC cycle"), "G1 Concurrent GC -> stwPause=false");
		check(!AudioDiagnostics.isStwGcPause("Shenandoah Cycles", "end of GC cycle"), "Shenandoah Cycles -> stwPause=false");
		check(!AudioDiagnostics.isStwGcPause("CustomGC", "concurrent marking"), "concurrent action -> stwPause=false");
		check(AudioDiagnostics.isStwGcPause("G1 Young Generation", "end of minor GC"), "G1 Young -> stwPause=true");
		check(AudioDiagnostics.isStwGcPause("G1 Old Generation", "end of major GC"), "G1 Old -> stwPause=true");
		check(AudioDiagnostics.isStwGcPause("ZGC Pauses", "end of GC pause"), "ZGC Pauses -> stwPause=true");

		// 2) Exact JVM-start-calibrated timestamp derivation from GcInfo start/end uptime ms
		long jvmStartMonoNanos = 100_000_000_000L; // 100000.000 ms
		long jvmStartWallMs = 1_700_000_000_000L;
		String stwLine = AudioDiagnostics.formatGcEvent(
				jvmStartMonoNanos, jvmStartWallMs, 5_000L, 5_042L, 42L,
				"G1 Young Generation", "end of minor GC", "G1 Evacuation Pause", 3L);
		check(stwLine.contains("monoStartMs=105000.000, monoEndMs=105042.000")
				&& stwLine.contains("wallStartMs=1700000005000, wallEndMs=1700000005042")
				&& stwLine.contains("gc=G1 Young Generation, stwPause=true, durationMs=42")
				&& stwLine.contains("suppressed=3"),
				"calibrated STW GC event format mismatch: " + stwLine);

		String cycleLine = AudioDiagnostics.formatGcEvent(
				jvmStartMonoNanos, jvmStartWallMs, 10_000L, 10_250L, 250L,
				"ZGC Cycles", "end of GC cycle", "Warmup", 0L);
		check(cycleLine.contains("monoStartMs=110000.000, monoEndMs=110250.000")
				&& cycleLine.contains("wallStartMs=1700000010000, wallEndMs=1700000010250")
				&& cycleLine.contains("gc=ZGC Cycles, stwPause=false, durationMs=250"),
				"calibrated concurrent GC cycle format mismatch: " + cycleLine);

		// 3) Live attach/detach lifecycle on AudioDiagnostics.start() / close() (zero crash even if no emitter)
		AudioDiagnostics d = new AudioDiagnostics("gc-lifecycle", 48_000, 336, 60_000);
		Field gcMonitorField = AudioDiagnostics.class.getDeclaredField("gcMonitor");
		gcMonitorField.setAccessible(true);
		Field reporterField = AudioDiagnostics.class.getDeclaredField("reporter");
		reporterField.setAccessible(true);

		boolean hasEmitter = false;
		for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
			if (bean instanceof NotificationEmitter) {
				hasEmitter = true;
				break;
			}
		}

		d.start();
		Thread reporter = (Thread) reporterField.get(d);
		Object monitor = gcMonitorField.get(d);
		if (hasEmitter) {
			check(monitor != null, "GcPauseMonitor must attach when GarbageCollectorMXBean NotificationEmitter exists");
		}
		d.close();
		d.close(); // idempotent close
		check(gcMonitorField.get(d) == null, "close() must detach and clear gcMonitor");
		if (reporter != null) {
			reporter.join(2000);
			check(!reporter.isAlive(), "reporter thread must terminate promptly on close()");
		}
	}

	private static void testSingleAnchorWakeMonoToWallMillisAlignment() throws Exception {
		// Calibrate synthetic anchor far from real wall time so any System.currentTimeMillis() leak fails loudly
		long anchorMonoNanos = 10_000_000_000L; // 10000.000 ms
		long anchorWallMs = 1_700_000_000_000L;
		AudioDiagnostics d = new AudioDiagnostics(
				"single-anchor-test", 48_000, 336, 60_000, anchorMonoNanos, anchorWallMs);
		check(d.anchorMonoNanos() == anchorMonoNanos && d.anchorWallMillis() == anchorWallMs,
				"anchor accessors must return calibrated pair");
		check(d.monoToWallMillis(10_000_000_000L) == 1_700_000_000_000L, "0 offset mapping");
		check(d.monoToWallMillis(10_025_000_000L) == 1_700_000_000_025L, "+25ms offset mapping");
		check(d.monoToWallMillis(9_980_000_000L) == 1_699_999_999_980L, "-20ms offset mapping");

		List<String> logged = Collections.synchronizedList(new ArrayList<>());
		Handler handler = captureLogs(logged);
		Logger global = Logger.getGlobal();
		global.addHandler(handler);
		try {
			// Sleep 30ms real wall time, then report a wakeMonoNanos at +25ms while ended is +60ms (35ms mid-mix stall)
			Thread.sleep(30);
			d.streamWasapi(
					10_025_000_000L, 10_055_000_000L, 10_060_000_000L,
					738, AudioDiagnostics.RETURNED, 1f, 1f,
					10_025_000_000L, 15_000_000L, 0, 738, 336, 738,
					true, true, true);
			int emitted = d.drainWasapiAnomalies();
			check(emitted == 1 && logged.size() == 1, "expected 1 anomaly line, got " + emitted);
			String line = logged.get(0);
			check(line.contains("monoMs=10025.000, wallMs=1700000000025"),
					"anomaly wallMs must derive from wakeMonoNanos via single anchor (not post-write currentTimeMillis): "
							+ line);
		} finally {
			global.removeHandler(handler);
			d.close();
		}
	}

	private static void testGcPauseMonitorPartialAttachRollback() throws Exception {
		RecordingEmitter e1 = new RecordingEmitter(false);
		RecordingEmitter e2 = new RecordingEmitter(false);
		RecordingEmitter e3Failing = new RecordingEmitter(true);

		boolean threw = false;
		try {
			AudioDiagnostics.GcPauseMonitor.attachToEmitters(
					List.of(e1, e2, e3Failing), 10_000_000_000L, 1_700_000_000_000L);
		} catch (IllegalStateException expected) {
			threw = true;
		}
		check(threw, "attachToEmitters must propagate failure from 3rd emitter");
		check(e1.addCount == 1 && e1.removeCount == 1 && e1.activeListeners.isEmpty(),
				"emitter 1 listener must be rolled back on partial failure: add=" + e1.addCount
						+ " rem=" + e1.removeCount + " active=" + e1.activeListeners.size());
		check(e2.addCount == 1 && e2.removeCount == 1 && e2.activeListeners.isEmpty(),
				"emitter 2 listener must be rolled back on partial failure: add=" + e2.addCount
						+ " rem=" + e2.removeCount + " active=" + e2.activeListeners.size());

		// Clean attach + explicit close removes all listeners
		RecordingEmitter ok1 = new RecordingEmitter(false);
		RecordingEmitter ok2 = new RecordingEmitter(false);
		AutoCloseable handle = AudioDiagnostics.GcPauseMonitor.attachToEmitters(
				List.of(ok1, ok2), 10_000_000_000L, 1_700_000_000_000L);
		check(handle != null && ok1.activeListeners.size() == 1 && ok2.activeListeners.size() == 1,
				"clean attach registers listener on all emitters");
		handle.close();
		check(ok1.activeListeners.isEmpty() && ok2.activeListeners.isEmpty(),
				"close() removes all registered listeners cleanly");
	}

	private static void testSeqlockExhaustionLastGoodFrameFallbackWithoutAdvancingWindow() throws Exception {
		AudioDiagnostics d = new AudioDiagnostics("seqlock-fallback", 48_000, 480, 60_000);
		long t = 10_000_000_000L;
		// 100 warmup writes (1.0s) + 5 post-warmup writes (0.05s) with 1 paddingZero & 2 clipped samples
		for (int i = 0; i < 105; i++) {
			boolean padZero = (i == 102);
			int clipped = (i == 103) ? 2 : 0;
			int runs = (i == 103) ? 1 : 0;
			float peak = (i == 103) ? 1.25f : 0.5f;
			d.streamWasapi(t, t + 500_000L, t + 10_000_000L, 480, AudioDiagnostics.RETURNED,
					1f, 1f, t, 10_000_000L, padZero ? 0 : 402, 480, 336, 738,
					padZero, padZero, false, clipped, runs, peak);
			t += 10_000_000L;
		}

		// Populate lastGoodFrame with a clean non-advancing read (window cursors remain at warmup/0)
		Snapshot goodSnap = d.snapshot();
		ClockDriftSnapshot goodDrift = d.driftSnapshot(false);
		WasapiTelemetrySnapshot goodWasapi = d.wasapiSnapshot(false);
		check(goodSnap.writes() == 105L && goodDrift.steadyReady()
				&& Math.abs(goodDrift.windowSubmittedSeconds() - 0.05) < 1e-9
				&& goodWasapi.paddingZeroCount() == 1L && goodWasapi.windowPaddingZeroCount() == 1L
				&& goodWasapi.windowClippedSamples() == 2L,
				"baseline good snapshots mismatch: " + goodDrift + " / " + goodWasapi);

		// Simulate producer permanently mid-write (odd streamSeq + torn mutated producer fields)
		Field seqField = AudioDiagnostics.class.getDeclaredField("streamSeq");
		Field attemptsField = AudioDiagnostics.class.getDeclaredField("attempts");
		Field padZeroField = AudioDiagnostics.class.getDeclaredField("wasapiPaddingZeroCount");
		seqField.setAccessible(true);
		attemptsField.setAccessible(true);
		padZeroField.setAccessible(true);

		long savedSeq = seqField.getLong(d);
		long savedAttempts = attemptsField.getLong(d);
		long savedPadZero = padZeroField.getLong(d);

		List<String> ignoredLogs = Collections.synchronizedList(new ArrayList<>());
		Handler handler = captureLogs(ignoredLogs);
		Logger global = Logger.getGlobal();
		boolean prevParent = global.getUseParentHandlers();
		global.setUseParentHandlers(false);
		global.addHandler(handler);
		try {
			seqField.setLong(d, savedSeq + 1L); // odd -> writer in progress
			attemptsField.setLong(d, 999_999L);
			padZeroField.setLong(d, 777L);

			// Exhausting all 4096 retries must return lastGoodFrame and NEVER advance window cursors
			Snapshot fallbackSnap = d.snapshot();
			ClockDriftSnapshot fallbackDrift = d.driftSnapshot(true);
			WasapiTelemetrySnapshot fallbackWasapi = d.wasapiSnapshot(true);
			d.report();

			check(fallbackSnap.writes() == 105L && fallbackSnap.returned() == 105L,
					"exhausted seqlock must return lastGoodFrame, not torn 999999: " + fallbackSnap);
			check(fallbackDrift.steadyReady() && Math.abs(fallbackDrift.windowSubmittedSeconds() - 0.05) < 1e-9,
					"exhausted seqlock driftSnapshot(true) must return lastGoodFrame: " + fallbackDrift);
			check(fallbackWasapi.paddingZeroCount() == 1L && fallbackWasapi.windowPaddingZeroCount() == 1L
					&& fallbackWasapi.windowClippedSamples() == 2L,
					"exhausted seqlock wasapiSnapshot(true) must return lastGoodFrame, not torn 777: " + fallbackWasapi);

			// Restore producer to consistent even state and verify window cursors were NOT advanced during fallback!
			attemptsField.setLong(d, savedAttempts);
			padZeroField.setLong(d, savedPadZero);
			seqField.setLong(d, savedSeq + 2L);

			ClockDriftSnapshot stillUnadvancedDrift = d.driftSnapshot(false);
			WasapiTelemetrySnapshot stillUnadvancedWasapi = d.wasapiSnapshot(false);
			check(Math.abs(stillUnadvancedDrift.windowSubmittedSeconds() - 0.05) < 1e-9,
					"stale fallback must NOT advance drift window cursor: " + stillUnadvancedDrift);
			check(stillUnadvancedWasapi.windowPaddingZeroCount() == 1L
					&& stillUnadvancedWasapi.windowClippedSamples() == 2L,
					"stale fallback must NOT advance WASAPI window cursor: " + stillUnadvancedWasapi);

			// Now a consistent advancing read DOES advance the window cursors cleanly
			d.driftSnapshot(true);
			d.wasapiSnapshot(true);
			check(d.driftSnapshot(false).windowSubmittedSeconds() == 0.0
					&& d.wasapiSnapshot(false).windowPaddingZeroCount() == 0L
					&& d.wasapiSnapshot(false).windowClippedSamples() == 0L,
					"consistent advancing read must advance window cursors once seqlock recovers");
		} finally {
			global.removeHandler(handler);
			global.setUseParentHandlers(prevParent);
			d.close();
		}
	}

	private static final class RecordingEmitter implements NotificationEmitter {
		final boolean failOnAdd;
		int addCount;
		int removeCount;
		final List<NotificationListener> activeListeners = new ArrayList<>();

		RecordingEmitter(boolean failOnAdd) {
			this.failOnAdd = failOnAdd;
		}

		@Override
		public void addNotificationListener(NotificationListener listener, NotificationFilter filter, Object handback) {
			if (failOnAdd) {
				throw new IllegalStateException("injected emitter add failure");
			}
			addCount++;
			activeListeners.add(listener);
		}

		@Override
		public void removeNotificationListener(NotificationListener listener) throws ListenerNotFoundException {
			if (!activeListeners.remove(listener)) {
				throw new ListenerNotFoundException("not registered");
			}
			removeCount++;
		}

		@Override
		public void removeNotificationListener(NotificationListener listener, NotificationFilter filter, Object handback)
				throws ListenerNotFoundException {
			removeNotificationListener(listener);
		}

		@Override
		public MBeanNotificationInfo[] getNotificationInfo() {
			return new MBeanNotificationInfo[0];
		}
	}

	private static void testMultithreadedSeqlockStressNoTornSnapshots() throws Exception {
		AudioDiagnostics d = new AudioDiagnostics("seqlock-stress", 48_000, 480, 60_000);
		final int totalWrites = 40_000;
		AtomicBoolean done = new AtomicBoolean(false);
		AtomicReference<Throwable> failure = new AtomicReference<>();
		CountDownLatch startGate = new CountDownLatch(1);

		// Single lock-free WASAPI stream producer
		Thread producer = new Thread(() -> {
			try {
				startGate.await(2, TimeUnit.SECONDS);
				long t = 10_000_000_000L;
				for (int i = 1; i <= totalWrites; i++) {
					boolean padZero = (i % 500) == 0;
					boolean oversized = padZero || (i % 250) == 0;
					boolean delayed = padZero || (i % 200) == 0;
					int clipped = (i % 100) == 0 ? 4 : 0;
					int runs = clipped > 0 ? 2 : 0;
					float peak = clipped > 0 ? 1.5f : 0.75f;
					long wakeGap = delayed ? 15_000_000L : 10_000_000L;
					d.streamWasapi(t, t + 500_000L, t + 10_000_000L, 480, AudioDiagnostics.RETURNED,
							1.0f, 1.0f, t, wakeGap, padZero ? 0 : 402, 480, 336, 738,
							padZero, oversized, delayed, clipped, runs, peak);
					t += 10_000_000L;
				}
			} catch (Throwable ex) {
				failure.compareAndSet(null, ex);
			} finally {
				done.set(true);
			}
		}, "seqlock-producer");

		// Concurrent sound() producer exercising isolated soundLock
		Thread soundThread = new Thread(() -> {
			try {
				startGate.await(2, TimeUnit.SECONDS);
				int i = 0;
				while (!done.get()) {
					d.sound(0L, 500_000L, (i++ & 7) == 0 ? -1L : 1L, false, 1.0f);
				}
			} catch (Throwable ex) {
				failure.compareAndSet(null, ex);
			}
		}, "seqlock-sound");

		// Concurrent readers hammering snapshot(), driftSnapshot(true), wasapiSnapshot(true), and report()
		AtomicInteger concurrentReports = new AtomicInteger();
		List<Thread> readers = new ArrayList<>();
		for (int r = 0; r < 3; r++) {
			final int readerId = r;
			readers.add(new Thread(() -> {
				try {
					startGate.await(2, TimeUnit.SECONDS);
					long prevWrites = 0L;
					long prevObs = 0L;
					double prevSteadySub = 0.0;
					int iter = 0;
					while (!done.get()) {
						Snapshot s = d.snapshot();
						check(s.writes() >= prevWrites, "non-monotonic writes: " + s.writes() + " < " + prevWrites);
						check(s.returned() == s.writes(), "torn writes vs returned: " + s);
						check(s.returnedFrames() == s.returned() * 480L, "torn returnedFrames: " + s);
						check(s.mix().count() == s.writes() && s.write().count() == s.writes(),
								"torn timing histogram counts: " + s);
						check(s.producerGap().count() == Math.max(0L, s.writes() - 1L),
								"torn producerGap count: " + s);
						prevWrites = s.writes();

						ClockDriftSnapshot dr = d.driftSnapshot(readerId == 0);
						if (dr.steadyReady()) {
							check(Double.isFinite(dr.startupOffsetMs()), "torn startupOffsetMs: " + dr);
							check(dr.steadySubmittedSeconds() >= prevSteadySub - 1e-12,
									"non-monotonic steadySubmittedSeconds: " + dr);
							prevSteadySub = dr.steadySubmittedSeconds();
						}

						WasapiTelemetrySnapshot w = d.wasapiSnapshot(readerId == 1);
						check(w.observations() >= prevObs, "non-monotonic observations: " + w);
						check(w.paddingZeroCount() <= w.observations()
								&& w.oversizedRefillCount() <= w.observations()
								&& w.delayedWakeCount() <= w.observations(),
								"torn WASAPI counters: " + w);
						check(w.windowPaddingZeroCount() <= w.paddingZeroCount()
								&& w.windowOversizedRefillCount() <= w.oversizedRefillCount()
								&& w.windowDelayedWakeCount() <= w.delayedWakeCount()
								&& w.windowMaxWakeGapUs() <= w.maxWakeGapUs()
								&& w.windowClippedSamples() <= w.clippedSamples()
								&& w.windowClipRuns() <= w.clipRuns()
								&& w.windowMaxPreClampPeak() <= w.maxPreClampPeak() + 1e-6f,
								"torn WASAPI window vs session invariants: " + w);
						prevObs = w.observations();

						if (readerId == 2 && (++iter % 200) == 0 && concurrentReports.get() < 6) {
							concurrentReports.incrementAndGet();
							d.report();
						}
					}
				} catch (Throwable ex) {
					failure.compareAndSet(null, ex);
				}
			}, "seqlock-reader-" + r));
		}

		producer.start();
		soundThread.start();
		for (Thread r : readers) r.start();
		startGate.countDown();

		producer.join(15_000);
		soundThread.join(5_000);
		for (Thread r : readers) r.join(5_000);
		check(!producer.isAlive() && !soundThread.isAlive() && readers.stream().noneMatch(Thread::isAlive),
				"all seqlock stress threads must finish cleanly");
		check(failure.get() == null, "seqlock stress detected torn/failed read: " + failure.get());

		Snapshot finalSnap = d.snapshot();
		WasapiTelemetrySnapshot finalWasapi = d.wasapiSnapshot();
		check(finalSnap.writes() == totalWrites && finalSnap.returnedFrames() == totalWrites * 480L,
				"final snapshot exact count mismatch: " + finalSnap);
		check(finalWasapi.observations() == totalWrites
				&& finalWasapi.paddingZeroCount() == totalWrites / 500L
				&& finalWasapi.clippedSamples() == (totalWrites / 100L) * 4L
				&& finalWasapi.clipRuns() == (totalWrites / 100L) * 2L
				&& Math.abs(finalWasapi.maxPreClampPeak() - 1.5f) < 1e-6f,
				"final WASAPI telemetry exactness mismatch: " + finalWasapi);
		d.close();
	}

	private static void testReporterOomAndRuntimeExceptionGuard() {
		AudioDiagnostics d = new AudioDiagnostics("reporter-oom-guard", 48_000, 336, 60_000);
		List<String> logged = Collections.synchronizedList(new ArrayList<>());
		Handler handler = captureLogs(logged);
		Logger global = Logger.getGlobal();
		boolean prevParent = global.getUseParentHandlers();
		global.setUseParentHandlers(false);
		global.addHandler(handler);
		try {
			check(d.reporterOomCount() == 0L && d.reporterRuntimeFailures() == 0L,
					"fresh AudioDiagnostics must start with 0 reporter failure counters");

			// 1) report() must NOT emit reporterOomCount= when reporterOomCount == 0
			d.report();
			String cleanReport = logged.stream()
					.filter(m -> m.contains("Audio diagnostics ["))
					.findFirst().orElse(null);
			check(cleanReport != null, "clean report() must log summary line");
			check(!cleanReport.contains("reporterOomCount="),
					"clean report() must omit reporterOomCount= when count is 0: " + cleanReport);

			// 2) OutOfMemoryError is caught without rethrow, increments reporterOomCount, and allows subsequent ticks
			final OutOfMemoryError syntheticOom = new OutOfMemoryError("injected-heap-exhaustion");
			final Runnable throwOom = () -> { throw syntheticOom; };
			final AtomicInteger okTicks = new AtomicInteger();
			final Runnable okTick = okTicks::incrementAndGet;

			// Warm up catch path on throwaway instance so allocation check measures steady-state recovery
			AudioDiagnostics warmup = new AudioDiagnostics("warmup-oom", 48_000, 336, 60_000);
			warmup.runReporterActionSafely(throwOom);
			warmup.close();

			long allocBefore = -1L;
			long allocAfter = -1L;
			if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean tmx
					&& tmx.isThreadAllocatedMemorySupported()) {
				tmx.setThreadAllocatedMemoryEnabled(true);
				long tid = Thread.currentThread().getId();
				tmx.getThreadAllocatedBytes(tid); // prime MXBean call
				allocBefore = tmx.getThreadAllocatedBytes(tid);
				boolean firstOomOk = d.runReporterActionSafely(throwOom);
				allocAfter = tmx.getThreadAllocatedBytes(tid);
				check(!firstOomOk, "runReporterActionSafely must return false on OutOfMemoryError");
			} else {
				check(!d.runReporterActionSafely(throwOom),
						"runReporterActionSafely must return false on OutOfMemoryError");
			}
			check(allocBefore < 0L || (allocAfter - allocBefore) == 0L,
					"OutOfMemoryError recovery must allocate 0 bytes, allocated " + (allocAfter - allocBefore));
			check(!d.runReporterActionSafely(throwOom), "second OOM must also be caught cleanly");
			check(d.reporterOomCount() == 2L && d.reporterRuntimeFailures() == 0L,
					"expected reporterOomCount=2, runtimeFailures=0; got oom="
							+ d.reporterOomCount() + ", runtime=" + d.reporterRuntimeFailures());
			check(d.runReporterActionSafely(okTick) && okTicks.get() == 1,
					"subsequent reporter ticks must continue cleanly after OutOfMemoryError");

			// 3) report() MUST append reporterOomCount=2 once count > 0
			logged.clear();
			d.report();
			String postOomReport = logged.stream()
					.filter(m -> m.contains("Audio diagnostics ["))
					.findFirst().orElse(null);
			check(postOomReport != null && postOomReport.contains("reporterOomCount=2"),
					"report() must emit reporterOomCount=2 when > 0: " + postOomReport);

			// 4) RuntimeException increments reporterRuntimeFailures, logs warning, and continues cleanly
			logged.clear();
			check(!d.runReporterActionSafely(() -> { throw new IllegalStateException("injected-runtime-failure"); }),
					"runReporterActionSafely must return false on RuntimeException");
			check(d.reporterRuntimeFailures() == 1L && d.reporterOomCount() == 2L,
					"RuntimeException must increment reporterRuntimeFailures only");
			check(logged.stream().anyMatch(m -> m.contains("Audio diagnostics reporter tick failed")),
					"RuntimeException should emit warning log: " + logged);
			check(d.runReporterActionSafely(okTick) && okTicks.get() == 2,
					"subsequent reporter ticks must continue cleanly after RuntimeException");

			// Even if the logger handler itself throws OutOfMemoryError while logging a RuntimeException, keep running
			Handler oomHandler = new Handler() {
				@Override public void publish(LogRecord record) { throw syntheticOom; }
				@Override public void flush() { }
				@Override public void close() { }
			};
			global.addHandler(oomHandler);
			try {
				check(!d.runReporterActionSafely(() -> { throw new RuntimeException("runtime-with-oom-logger"); }),
						"nested OOM in warning logger must still be caught cleanly");
			} finally {
				global.removeHandler(oomHandler);
			}
			check(d.reporterRuntimeFailures() == 2L && d.reporterOomCount() == 3L,
					"nested logger OOM must bump both counters cleanly: runtime="
							+ d.reporterRuntimeFailures() + ", oom=" + d.reporterOomCount());

			// 5) Non-OOM fatal Errors MUST NOT be swallowed (propagate cleanly without bumping counters)
			class FatalTestError extends Error {
				private static final long serialVersionUID = 1L;
				FatalTestError(String msg) { super(msg); }
			}
			for (Error fatal : new Error[]{new AssertionError("injected-assertion-error"),
					new FatalTestError("injected-fatal-error")}) {
				Error caught = null;
				try {
					d.runReporterActionSafely(() -> { throw fatal; });
				} catch (Error e) {
					caught = e;
				}
				check(caught == fatal, "non-OOM Error must propagate untouched: " + fatal);
			}
			check(d.reporterOomCount() == 3L && d.reporterRuntimeFailures() == 2L,
					"propagated non-OOM Errors must not mutate reporter failure counters");
		} finally {
			global.removeHandler(handler);
			global.setUseParentHandlers(prevParent);
			d.close();
		}
	}

	private record ReleaseCall(int frames, int flags) { }

	private static Handler captureLogs(List<String> out) {
		return new Handler() {
			@Override public void publish(LogRecord record) {
				if (record != null && record.getMessage() != null) {
					out.add(record.getMessage());
				}
			}
			@Override public void flush() {}
			@Override public void close() {}
		};
	}

	private static void awaitCondition(java.util.function.BooleanSupplier cond, String msg) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (!cond.getAsBoolean() && System.nanoTime() < deadline) {
			Thread.sleep(1);
		}
		check(cond.getAsBoolean(), msg);
	}

	private static void check(boolean ok, String msg) {
		if (!ok) {
			throw new AssertionError(msg);
		}
	}

	/** Native-free WasapiBackend double with deterministic wake-clock, throw, and releaseBuffer tracking. */
	private static final class MiniWasapiBackend implements WasapiBackend {
		List<WasapiConfig.EndpointInfo> endpoints = List.of(
				new WasapiConfig.EndpointInfo("{ep-test}", "Test DAC", true));
		Set<WasapiSampleFormat> supportedExclusiveFormats = EnumSet.allOf(WasapiSampleFormat.class);
		SharedPeriodInfo sharedPeriodInfo = new SharedPeriodInfo(
				48_000, 2, WasapiSampleConverter.SPEAKER_STEREO_MASK, WasapiSampleFormat.FLOAT32,
				480, 48, 336, 480);

		int exclusiveBufferFrames = 144;
		int sharedBufferFrames = 738;
		int runtimeReleaseHr = S_OK;
		boolean throwOnWriteAcquired;
		boolean throwOnRuntimeRelease;

		final Deque<Integer> paddingQueue = new ArrayDeque<>();
		final Deque<Integer> runtimeAcquireHrQueue = new ArrayDeque<>();
		final Deque<WaitOutcome> waitQueue = new ArrayDeque<>();
		final Object waitLock = new Object();
		volatile Runnable beforeAudioReadyReturn;
		volatile Runnable onReleaseBuffer;

		final List<ReleaseCall> runtimeReleaseCalls = Collections.synchronizedList(new ArrayList<>());
		final AtomicInteger openSessions = new AtomicInteger();
		final AtomicInteger openClients = new AtomicInteger();
		final AtomicInteger openRenderClients = new AtomicInteger();
		volatile byte[] lastReleasedBytes;

		void enqueueWait(WaitOutcome outcome) {
			synchronized (waitLock) {
				waitQueue.add(outcome);
				waitLock.notifyAll();
			}
		}

		void assertZeroLeaks(String ctx) {
			check(openSessions.get() == 0, ctx + ": leaked sessions=" + openSessions.get());
			check(openClients.get() == 0, ctx + ": leaked clients=" + openClients.get());
			check(openRenderClients.get() == 0, ctx + ": leaked renderClients=" + openRenderClients.get());
		}

		@Override
		public SessionContext beginThreadSession() {
			openSessions.incrementAndGet();
			return new MiniSession(Thread.currentThread());
		}

		@Override
		public List<WasapiConfig.EndpointInfo> enumerateRenderEndpoints(SessionContext session) {
			((MiniSession) session).assertOwner();
			return endpoints;
		}

		@Override
		public ClientHandle activateAudioClient(SessionContext session, String endpointId) {
			MiniSession ms = (MiniSession) session;
			ms.assertOwner();
			openClients.incrementAndGet();
			return new MiniClient(ms);
		}

		private final class MiniSession implements SessionContext {
			final Thread owner;
			volatile boolean stopped;
			boolean closed;

			MiniSession(Thread owner) {
				this.owner = owner;
			}

			void assertOwner() {
				check(Thread.currentThread() == owner, "COM call off worker thread");
			}

			@Override public boolean isMmcssProAudioActive() { return true; }

			@Override
			public void signalStop() {
				synchronized (waitLock) {
					stopped = true;
					waitLock.notifyAll();
				}
			}

			@Override
			public WaitOutcome waitNext(long timeoutMs) {
				assertOwner();
				synchronized (waitLock) {
					while (waitQueue.isEmpty() && !stopped) {
						try {
							waitLock.wait(50L);
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
							return WaitOutcome.STOP_REQUESTED;
						}
					}
					if (!waitQueue.isEmpty()) {
						WaitOutcome next = waitQueue.removeFirst();
						if (next == WaitOutcome.AUDIO_READY && beforeAudioReadyReturn != null) {
							beforeAudioReadyReturn.run();
						}
						return next;
					}
					return WaitOutcome.STOP_REQUESTED;
				}
			}

			@Override
			public void close() {
				assertOwner();
				if (!closed) {
					closed = true;
					openSessions.decrementAndGet();
				}
			}
		}

		private final class MiniClient implements ClientHandle {
			final MiniSession session;
			boolean closed;
			int bufferFrames;
			WasapiSampleFormat format = WasapiSampleFormat.FLOAT32;

			MiniClient(MiniSession session) {
				this.session = session;
			}

			@Override public DevicePeriods getDevicePeriods() { session.assertOwner(); return new DevicePeriods(100_000L, 30_000L); }
			@Override public SharedPeriodInfo querySharedEnginePeriod() {
				session.assertOwner();
				format = sharedPeriodInfo.format();
				return sharedPeriodInfo;
			}
			@Override public boolean isExclusiveFormatSupported(int rate, int ch, WasapiSampleFormat fmt) {
				session.assertOwner();
				return ch == 2 && supportedExclusiveFormats.contains(fmt);
			}
			@Override public int initializeExclusive(int rate, int ch, WasapiSampleFormat fmt, long bufHns, long perHns) {
				session.assertOwner();
				format = fmt;
				bufferFrames = exclusiveBufferFrames;
				return S_OK;
			}
			@Override public int initializeSharedLowLatency(int periodFrames) {
				session.assertOwner();
				bufferFrames = sharedBufferFrames;
				return S_OK;
			}
			@Override public int getBufferSize() { session.assertOwner(); return bufferFrames; }
			@Override public long getStreamLatencyHns() { session.assertOwner(); return 30_000L; }
			@Override public int setEventHandle(SessionContext s) { session.assertOwner(); return S_OK; }
			@Override public int getCurrentPadding() {
				session.assertOwner();
				return !paddingQueue.isEmpty() ? paddingQueue.removeFirst() : 0;
			}
			@Override public RenderClientHandle getRenderClient() {
				session.assertOwner();
				openRenderClients.incrementAndGet();
				return new MiniRenderClient(session, format);
			}
			@Override public int start() { session.assertOwner(); return S_OK; }
			@Override public int stop() { session.assertOwner(); return S_OK; }
			@Override public int reset() { session.assertOwner(); return S_OK; }
			@Override public void close() {
				session.assertOwner();
				if (!closed) {
					closed = true;
					openClients.decrementAndGet();
				}
			}
		}

		private final class MiniRenderClient implements RenderClientHandle {
			final MiniSession session;
			final WasapiSampleFormat format;
			boolean closed;
			boolean primed;
			ByteBuffer acquiredBuf;

			MiniRenderClient(MiniSession session, WasapiSampleFormat format) {
				this.session = session;
				this.format = format;
			}

			@Override
			public int acquireBuffer(int frames) {
				session.assertOwner();
				if (!primed) {
					acquiredBuf = ByteBuffer.allocate(frames * format.bytesPerFrame(2)).order(ByteOrder.LITTLE_ENDIAN);
					return S_OK;
				}
				int hr = !runtimeAcquireHrQueue.isEmpty() ? runtimeAcquireHrQueue.removeFirst() : S_OK;
				if (hr < 0) return hr;
				acquiredBuf = ByteBuffer.allocate(frames * format.bytesPerFrame(2)).order(ByteOrder.LITTLE_ENDIAN);
				return S_OK;
			}

			@Override
			public void writeAcquiredStereo(float[] interleavedStereo, int frames, WasapiSampleFormat fmt) {
				session.assertOwner();
				if (throwOnWriteAcquired) {
					throw new IllegalStateException("injected writeAcquiredStereo failure");
				}
				check(acquiredBuf != null, "writeAcquiredStereo without acquired buffer");
				WasapiSampleConverter.convertStereo(interleavedStereo, frames, fmt, acquiredBuf);
			}

			@Override
			public int releaseBuffer(int frames, int flags) {
				session.assertOwner();
				if (!primed) {
					primed = true;
					acquiredBuf = null;
					return S_OK;
				}
				runtimeReleaseCalls.add(new ReleaseCall(frames, flags));
				if (acquiredBuf != null) {
					lastReleasedBytes = acquiredBuf.array().clone();
					acquiredBuf = null;
				}
				if (throwOnRuntimeRelease) {
					throw new RuntimeException("injected releaseBuffer failure");
				}
				if (runtimeReleaseHr < 0) {
					return runtimeReleaseHr;
				}
				if (onReleaseBuffer != null) {
					onReleaseBuffer.run();
				}
				return S_OK;
			}

			@Override
			public void close() {
				session.assertOwner();
				if (!closed) {
					closed = true;
					openRenderClients.decrementAndGet();
				}
			}
		}
	}
}
