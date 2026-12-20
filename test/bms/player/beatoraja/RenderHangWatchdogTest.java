package bms.player.beatoraja;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationListener;

/**
 * Headless regression tests for {@link RenderHangWatchdog} (T688 Track C-1):
 * <ol>
 *   <li>Default-ON + opt-out properties &amp; parameter clamping</li>
 *   <li>Startup grace period before first {@code render()} heartbeat</li>
 *   <li>Multi-sample hang capture, recovery, &amp; second independent episode</li>
 *   <li>Pause/Resume/Resize/OS-sleep resets, real daemon lifecycle, &amp; {@code wrap()} failure safety</li>
 *   <li>Slow-sink non-blocking lock-free {@code heartbeat()}</li>
 *   <li>Zero-PII strict fixed-role &amp; TID-only output (render, lock-owner, key audio threads)</li>
 *   <li>Hard process-lifetime UTF-8 byte budget &amp; single exhaustion notice</li>
 *   <li>Live daemon thread end-to-end smoke</li>
 * </ol>
 */
public final class RenderHangWatchdogTest {

	private static int passedSections = 0;

	public static void main(String[] args) throws Exception {
		testSection1DefaultOnOptOutAndClamping();
		testSection2StartupBeforeFirstFrame();
		testSection3MultiSampleRecoveryAndSecondEpisode();
		testSection4PauseResumeResizeSleepAndWrapLifecycle();
		testSection5SlowSinkNonBlockingHeartbeat();
		testSection6ZeroPiiStrictRoleAndTidOutput();
		testSection7HardUtf8ByteBudget();
		testSection8LiveDaemonEndToEndSmoke();
		System.out.println("RenderHangWatchdogTest PASSED (" + passedSections
				+ "/8 sections: default-on/opt-out/clamping, pre-frame grace, multi-sample/recovery/2nd-episode, "
				+ "pause/resume/resize/sleep/wrap lifecycle, slow-sink non-blocking heartbeat, "
				+ "zero-PII role+TID capture, hard UTF-8 byte budget, live daemon smoke)");
	}

	// ============================================================================================
	// 1. Default-ON + opt-out & clamping
	// ============================================================================================

	private static void testSection1DefaultOnOptOutAndClamping() {
		String prevEnabled = System.getProperty(RenderHangWatchdog.ENABLED_PROPERTY);
		String prevThreshold = System.getProperty(RenderHangWatchdog.THRESHOLD_MS_PROPERTY);
		String prevSample = System.getProperty(RenderHangWatchdog.SAMPLE_INTERVAL_MS_PROPERTY);
		String prevMaxSamples = System.getProperty(RenderHangWatchdog.MAX_SAMPLES_PROPERTY);
		String prevMaxBytes = System.getProperty(RenderHangWatchdog.MAX_TOTAL_BYTES_PROPERTY);
		try {
			System.clearProperty(RenderHangWatchdog.ENABLED_PROPERTY);
			System.clearProperty(RenderHangWatchdog.THRESHOLD_MS_PROPERTY);
			System.clearProperty(RenderHangWatchdog.SAMPLE_INTERVAL_MS_PROPERTY);
			System.clearProperty(RenderHangWatchdog.MAX_SAMPLES_PROPERTY);
			System.clearProperty(RenderHangWatchdog.MAX_TOTAL_BYTES_PROPERTY);

			RenderHangWatchdog def = RenderHangWatchdog.createIfEnabled(() -> "MUSICSELECT");
			check(def != null, "createIfEnabled returns non-null by default");
			checkEq(5000L, def.getThresholdMs(), "default thresholdMs=5000");
			checkEq(1000L, def.getSampleIntervalMs(), "default sampleIntervalMs=1000");
			checkEq(3, def.getMaxSamplesPerHang(), "default maxSamplesPerHang=3");
			checkEq(65536, def.getMaxTotalBytes(), "default maxTotalBytes=65536");
			def.close();

			// Opt-out values: false / 0 / off (case-insensitive & whitespace-trimmed)
			for (String disabled : new String[] { "false", "FALSE", " 0 ", "off", "Off" }) {
				System.setProperty(RenderHangWatchdog.ENABLED_PROPERTY, disabled);
				check(RenderHangWatchdog.createIfEnabled(() -> "PLAY") == null,
						"opt-out value '" + disabled + "' returns null");
			}
			// Blank or true stays enabled
			for (String enabled : new String[] { "", "  ", "true", "1", "on" }) {
				System.setProperty(RenderHangWatchdog.ENABLED_PROPERTY, enabled);
				RenderHangWatchdog w = RenderHangWatchdog.createIfEnabled(() -> "PLAY");
				check(w != null, "enabled value '" + enabled + "' returns non-null");
				w.close();
			}
			System.clearProperty(RenderHangWatchdog.ENABLED_PROPERTY);

			// Lower clamping
			System.setProperty(RenderHangWatchdog.THRESHOLD_MS_PROPERTY, "10");
			System.setProperty(RenderHangWatchdog.SAMPLE_INTERVAL_MS_PROPERTY, "5");
			System.setProperty(RenderHangWatchdog.MAX_SAMPLES_PROPERTY, "0");
			System.setProperty(RenderHangWatchdog.MAX_TOTAL_BYTES_PROPERTY, "64");
			RenderHangWatchdog low = RenderHangWatchdog.createIfEnabled(() -> "PLAY");
			check(low != null, "low clamped watchdog created");
			checkEq(500L, low.getThresholdMs(), "thresholdMs clamped to min 500");
			checkEq(100L, low.getSampleIntervalMs(), "sampleIntervalMs clamped to min 100");
			checkEq(1, low.getMaxSamplesPerHang(), "maxSamplesPerHang clamped to min 1");
			checkEq(1024, low.getMaxTotalBytes(), "maxTotalBytes clamped to min 1024");
			low.close();

			// Upper clamping
			System.setProperty(RenderHangWatchdog.THRESHOLD_MS_PROPERTY, "999999");
			System.setProperty(RenderHangWatchdog.SAMPLE_INTERVAL_MS_PROPERTY, "999999");
			System.setProperty(RenderHangWatchdog.MAX_SAMPLES_PROPERTY, "99");
			System.setProperty(RenderHangWatchdog.MAX_TOTAL_BYTES_PROPERTY, "9999999");
			RenderHangWatchdog high = RenderHangWatchdog.createIfEnabled(() -> "PLAY");
			check(high != null, "high clamped watchdog created");
			checkEq(60000L, high.getThresholdMs(), "thresholdMs clamped to max 60000");
			checkEq(10000L, high.getSampleIntervalMs(), "sampleIntervalMs clamped to max 10000");
			checkEq(10, high.getMaxSamplesPerHang(), "maxSamplesPerHang clamped to max 10");
			checkEq(524288, high.getMaxTotalBytes(), "maxTotalBytes clamped to max 524288");
			high.close();
		} finally {
			restoreProp(RenderHangWatchdog.ENABLED_PROPERTY, prevEnabled);
			restoreProp(RenderHangWatchdog.THRESHOLD_MS_PROPERTY, prevThreshold);
			restoreProp(RenderHangWatchdog.SAMPLE_INTERVAL_MS_PROPERTY, prevSample);
			restoreProp(RenderHangWatchdog.MAX_SAMPLES_PROPERTY, prevMaxSamples);
			restoreProp(RenderHangWatchdog.MAX_TOTAL_BYTES_PROPERTY, prevMaxBytes);
		}
		passedSections++;
	}

	// ============================================================================================
	// 2. Startup before first frame
	// ============================================================================================

	private static void testSection2StartupBeforeFirstFrame() {
		AtomicLong clock = new AtomicLong(1_000_000_000L);
		List<String> logs = new ArrayList<>();
		RenderHangWatchdog w = new RenderHangWatchdog(
				clock::get, () -> "BOOT", 5000L, 1000L, 250L, 3, 65536, logs::add);
		try {
			check(!w.isArmed(), "unarmed before first heartbeat");
			clock.addAndGet(60_000_000_000L); // 60 seconds during create()
			check(!w.pollOnce(), "pollOnce emits nothing before first frame");
			w.onResize(); // resize must NOT arm watchdog
			check(!w.isArmed(), "onResize does not arm watchdog");
			clock.addAndGet(60_000_000_000L);
			check(!w.pollOnce(), "still emits nothing after resize before first heartbeat");
			checkEq(0, logs.size(), "zero logs before first render() heartbeat");
		} finally {
			w.close();
		}
		passedSections++;
	}

	// ============================================================================================
	// 3. Multi-sample capture, recovery & second independent episode
	// ============================================================================================

	private static void testSection3MultiSampleRecoveryAndSecondEpisode() {
		AtomicLong clock = new AtomicLong(10_000_000_000L);
		List<String> logs = new ArrayList<>();
		RenderHangWatchdog w = new RenderHangWatchdog(
				clock::get, () -> "BMSPlayer", 5000L, 1000L, 250L, 3, 65536, logs::add);
		try {
			w.heartbeat();
			check(w.isArmed(), "armed after first heartbeat");

			// thresholdMs - 1 -> nothing
			clock.addAndGet(4_999_000_000L);
			check(!w.pollOnce(), "thresholdMs - 1 does not trigger hang");
			checkEq(0, logs.size(), "0 logs at thresholdMs - 1");

			// Reach thresholdMs (5000ms) -> episode=1 sample=1/3
			clock.addAndGet(1_000_000L);
			check(w.pollOnce(), "reaching thresholdMs emits sample 1/3");
			check(w.isInHangEpisode(), "inHangEpisode == true");
			checkEq(1, w.getEpisodeCount(), "episodeCount == 1");
			checkEq(1, logs.size(), "1 log emitted");
			String s1 = logs.get(0);
			check(s1.contains("episode=1") && s1.contains("sample=1/3") && s1.contains("state=BMSPlayer"),
					"sample 1 header accurate: " + s1);
			check(s1.contains("threadState=") && s1.contains("\n    at "),
					"sample 1 includes real stack trace");
			check(countOccurrences(s1, "\n    at ") <= RenderHangWatchdog.MAX_STACK_FRAMES * RenderHangWatchdog.MAX_CAPTURED_THREADS,
					"stack frames bounded");

			// Before sampleIntervalMs -> no extra sample
			clock.addAndGet(999_000_000L);
			check(!w.pollOnce(), "before sampleIntervalMs emits nothing");
			checkEq(1, logs.size(), "still 1 log before sampleIntervalMs");

			// Sample 2/3
			clock.addAndGet(1_000_000L);
			check(w.pollOnce(), "sample 2/3 emitted");
			check(logs.get(1).contains("episode=1") && logs.get(1).contains("sample=2/3"), "sample 2/3 content");

			// Sample 3/3
			clock.addAndGet(1_000_000_000L);
			check(w.pollOnce(), "sample 3/3 emitted");
			check(logs.get(2).contains("episode=1") && logs.get(2).contains("sample=3/3"), "sample 3/3 content");

			// Beyond maxSamplesPerHang=3 -> stops capturing
			clock.addAndGet(5_000_000_000L);
			check(!w.pollOnce(), "stops sampling after maxSamplesPerHang=3");
			checkEq(3, logs.size(), "capped at 3 samples for episode 1");

			// Recovery: heartbeat() + pollOnce() emits ONE recovery line and clears isInHangEpisode()
			clock.addAndGet(500_000_000L);
			w.heartbeat();
			check(w.pollOnce(), "pollOnce after heartbeat emits recovery");
			check(!w.isInHangEpisode(), "isInHangEpisode cleared after recovery");
			checkEq(4, logs.size(), "4 logs total (3 samples + 1 recovery)");
			String rec1 = logs.get(3);
			check(rec1.contains("recovered") && rec1.contains("episode=1") && rec1.contains("samplesTaken=3"),
					"recovery line accurate: " + rec1);
			// Second poll without hang emits nothing
			check(!w.pollOnce(), "no duplicate recovery line");
			checkEq(4, logs.size(), "still 4 logs");

			// Second independent hang -> episode=2
			clock.addAndGet(5_000_000_000L);
			check(w.pollOnce(), "second hang emits episode=2 sample=1/3");
			checkEq(2, w.getEpisodeCount(), "episodeCount == 2");
			check(logs.get(4).contains("episode=2") && logs.get(4).contains("sample=1/3"), "episode=2 sample=1/3");

			// Recover episode=2 cleanly
			clock.addAndGet(200_000_000L);
			w.heartbeat();
			check(w.pollOnce(), "episode=2 recovery emitted");
			check(!w.isInHangEpisode(), "isInHangEpisode false after episode 2 recovery");
			check(logs.get(5).contains("recovered") && logs.get(5).contains("episode=2") && logs.get(5).contains("samplesTaken=1"),
					"episode 2 recovery line accurate: " + logs.get(5));
		} finally {
			w.close();
		}
		passedSections++;
	}

	// ============================================================================================
	// 4. Pause/Resume/Resize/OS-sleep baseline resets & real daemon lifecycle (wrap)
	// ============================================================================================

	private static void testSection4PauseResumeResizeSleepAndWrapLifecycle() throws Exception {
		AtomicLong clock = new AtomicLong(20_000_000_000L);
		List<String> logs = Collections.synchronizedList(new ArrayList<>());
		RenderHangWatchdog w = new RenderHangWatchdog(
				clock::get, () -> "MUSICSELECT", 5000L, 1000L, 50L, 3, 65536, logs::add);
		try {
			w.start();
			check(w.isWorkerAlive(), "daemon worker alive after start()");
			w.heartbeat();

			// onPause() stops & joins real daemon thread; long advance during pause emits nothing
			w.onPause();
			check(w.isPaused(), "isPaused() == true after onPause()");
			check(!w.isWorkerAlive(), "daemon worker stopped & joined on onPause()");
			clock.addAndGet(3_600_000_000_000L); // 1 hour paused
			check(!w.pollOnce(), "paused pollOnce emits nothing");
			checkEq(0, logs.size(), "zero logs across 1-hour pause");

			// onResume() restarts daemon thread and resets baseline
			w.onResume();
			check(!w.isPaused(), "isPaused() == false after onResume()");
			check(w.isWorkerAlive(), "daemon worker restarted on onResume()");
			clock.addAndGet(4_000_000_000L); // < 5s since resume
			check(!w.pollOnce(), "no false fire within threshold after resume");

			// onResize() resets baseline
			w.onResize();
			clock.addAndGet(4_000_000_000L); // 8s since resume, but only 4s since resize
			check(!w.pollOnce(), "onResize resets baseline without false fire");

			// OS sleep jump (pollOnce(true)) resets baseline instead of false-firing
			clock.addAndGet(10_000_000_000L); // 10s jump (would exceed 5s threshold!)
			check(!w.pollOnce(true), "OS sleep jump resets baseline instead of false-firing");
			clock.addAndGet(4_000_000_000L);
			check(!w.pollOnce(false), "baseline stayed reset after OS sleep jump");
			checkEq(0, logs.size(), "still 0 logs after pause/resume/resize/sleep-jump");

			// close() stops & joins daemon thread; onResume() & start() after close() NEVER resurrect it
			w.close();
			check(w.isClosed(), "isClosed() == true after close()");
			check(!w.isWorkerAlive(), "daemon worker dead after close()");
			w.onResume();
			w.start();
			check(!w.isWorkerAlive(), "onResume()/start() after close() NEVER resurrects daemon thread");
		} finally {
			w.close();
		}

		// wrap(listener, watchdog) closes watchdog cleanly on normal dispose AND when listener.create() throws!
		List<String> wrapLogs = Collections.synchronizedList(new ArrayList<>());
		RenderHangWatchdog wOk = new RenderHangWatchdog(
				System::nanoTime, () -> "WRAP_OK", 5000L, 1000L, 50L, 3, 65536, wrapLogs::add);
		ApplicationListener wrappedOk = RenderHangWatchdog.wrap(new NoopListener(), wOk);
		wrappedOk.create();
		check(wOk.isWorkerAlive(), "wrap.create() starts watchdog daemon");
		wrappedOk.render();
		check(wOk.isArmed(), "wrap.render() arms watchdog");
		wrappedOk.pause();
		check(wOk.isPaused() && !wOk.isWorkerAlive(), "wrap.pause() pauses & joins daemon");
		wrappedOk.resume();
		check(!wOk.isPaused() && wOk.isWorkerAlive(), "wrap.resume() restarts daemon");
		wrappedOk.resize(1280, 720);
		wrappedOk.dispose();
		check(wOk.isClosed() && !wOk.isWorkerAlive(), "wrap.dispose() closes & joins daemon");

		RenderHangWatchdog wFail = new RenderHangWatchdog(
				System::nanoTime, () -> "WRAP_FAIL", 5000L, 1000L, 50L, 3, 65536, wrapLogs::add);
		ApplicationListener failing = RenderHangWatchdog.wrap(new NoopListener() {
			@Override
			public void create() {
				throw new IllegalStateException("create boom");
			}
		}, wFail);
		boolean threw = false;
		try {
			failing.create();
		} catch (IllegalStateException expected) {
			threw = true;
		}
		check(threw, "wrap.create() rethrows RuntimeException");
		check(wFail.isClosed() && !wFail.isWorkerAlive(), "wrap.create() exception closes watchdog cleanly");
		passedSections++;
	}

	// ============================================================================================
	// 5. Slow-sink non-blocking heartbeat()
	// ============================================================================================

	private static void testSection5SlowSinkNonBlockingHeartbeat() throws Exception {
		AtomicLong clock = new AtomicLong(30_000_000_000L);
		CountDownLatch sinkEntered = new CountDownLatch(1);
		CountDownLatch releaseSink = new CountDownLatch(1);
		List<String> logs = new CopyOnWriteArrayList<>();
		List<Thread> sinkCallerThreads = new CopyOnWriteArrayList<>();

		RenderHangWatchdog w = new RenderHangWatchdog(
				clock::get,
				() -> "PLAY",
				5000L,
				1000L,
				250L,
				3,
				65536,
				line -> {
					sinkCallerThreads.add(Thread.currentThread());
					logs.add(line);
					if (logs.size() == 1) {
						sinkEntered.countDown();
						try {
							releaseSink.await(5, TimeUnit.SECONDS);
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
						}
					}
				});

		try {
			AtomicReference<Thread> renderThreadRef = new AtomicReference<>();
			CountDownLatch firstBeatDone = new CountDownLatch(1);
			CountDownLatch doSecondBeat = new CountDownLatch(1);
			CountDownLatch secondBeatDone = new CountDownLatch(1);
			AtomicLong secondBeatDurationMs = new AtomicLong(-1L);

			Thread simRender = new Thread(() -> {
				renderThreadRef.set(Thread.currentThread());
				w.heartbeat();
				firstBeatDone.countDown();
				try {
					if (doSecondBeat.await(5, TimeUnit.SECONDS)) {
						long t0 = System.nanoTime();
						w.heartbeat();
						secondBeatDurationMs.set((System.nanoTime() - t0) / 1_000_000L);
					}
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				} finally {
					secondBeatDone.countDown();
				}
			}, "SimRenderThread");
			simRender.setDaemon(true);
			simRender.start();
			check(firstBeatDone.await(5, TimeUnit.SECONDS), "first render heartbeat completed");

			// Trigger pollOnce() on a background poller thread that will block inside the slow logSink!
			clock.addAndGet(5_000_000_000L);
			Thread poller = new Thread(() -> w.pollOnce(), "SimPollerThread");
			poller.setDaemon(true);
			poller.start();
			check(sinkEntered.await(5, TimeUnit.SECONDS), "poller entered slow logSink");

			// While poller is blocked in logSink, render thread calls heartbeat() -> MUST complete < 200ms!
			clock.addAndGet(100_000_000L);
			doSecondBeat.countDown();
			check(secondBeatDone.await(1, TimeUnit.SECONDS), "render heartbeat did not block on slow sink");
			check(secondBeatDurationMs.get() >= 0 && secondBeatDurationMs.get() < 200L,
					"heartbeat completed immediately (<200ms), actual=" + secondBeatDurationMs.get() + "ms");

			// Unblock slow sink and join poller
			releaseSink.countDown();
			poller.join(5000L);
			simRender.join(5000L);

			// Subsequent pollOnce() emits recovery on polling thread (NEVER on render thread!)
			check(w.pollOnce(), "subsequent pollOnce emits recovery");
			checkEq(2, logs.size(), "2 logs emitted (1 hang + 1 recovery)");
			check(logs.get(1).contains("recovered"), "second log is recovery");
			for (Thread caller : sinkCallerThreads) {
				check(caller != renderThreadRef.get(), "logSink was NEVER invoked on the render thread");
			}
		} finally {
			releaseSink.countDown();
			w.close();
		}
		passedSections++;
	}

	// ============================================================================================
	// 6. Zero-PII strict role/TID-only output
	// ============================================================================================

	private static void testSection6ZeroPiiStrictRoleAndTidOutput() throws Exception {
		Object sharedMonitor = new Object();
		CountDownLatch lockHeld = new CountDownLatch(1);
		CountDownLatch renderContending = new CountDownLatch(1);
		CountDownLatch releaseAll = new CountDownLatch(1);

		// Sensitive-named WASAPI key thread
		Thread wasapiThread = new Thread(() -> {
			try {
				releaseAll.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}, "WASAPI MockName1234 - MockDevice0123");
		wasapiThread.setDaemon(true);

		// Sensitive-named lock holder thread
		Thread lockOwnerThread = new Thread(() -> {
			synchronized (sharedMonitor) {
				lockHeld.countDown();
				try {
					releaseAll.await(5, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
		}, "Owner C:\\Users\\SecretPlayer\\SecretDevice999");
		lockOwnerThread.setDaemon(true);

		// Sensitive-named simulated render thread that blocks on sharedMonitor
		Thread renderThread = new Thread(() -> {
			try {
				lockHeld.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
			renderContending.countDown();
			synchronized (sharedMonitor) {
				// Acquired only after releaseAll
			}
		}, "Render C:\\Sandbox\\Test Profile\\LabelABC\\dummy.bms");
		renderThread.setDaemon(true);

		AtomicLong clock = new AtomicLong(40_000_000_000L);
		List<String> logs = new ArrayList<>();
		RenderHangWatchdog w = new RenderHangWatchdog(
				clock::get, () -> "BMSPlayer", 5000L, 1000L, 250L, 3, 65536, logs::add);

		try {
			wasapiThread.start();
			lockOwnerThread.start();
			check(lockHeld.await(5, TimeUnit.SECONDS), "lock owner acquired monitor");
			renderThread.start();
			check(renderContending.await(5, TimeUnit.SECONDS), "render thread attempting monitor entry");

			// Wait briefly until renderThread enters BLOCKED state on sharedMonitor
			long deadline = System.currentTimeMillis() + 3000L;
			while (renderThread.getState() != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) {
				Thread.sleep(5L);
			}
			checkEq(Thread.State.BLOCKED, renderThread.getState(), "render thread is BLOCKED on lock owner");

			w.setMonitoredThread(renderThread);
			w.heartbeat();
			clock.addAndGet(5_000_000_000L);
			check(w.pollOnce(), "PII test hang captured");
			checkEq(1, logs.size(), "1 hang sample emitted");

			String report = logs.get(0);
			check(report.contains("role=render tid=" + renderThread.getId()),
					"contains fixed role=render + render tid");
			check(report.contains("lockOwnerTid=" + lockOwnerThread.getId()),
					"contains lockOwnerTid");
			check(report.contains("role=lock-owner tid=" + lockOwnerThread.getId()),
					"contains fixed role=lock-owner + lockOwner tid");
			check(report.contains("role=audio-wasapi tid=" + wasapiThread.getId()),
					"contains fixed role=audio-wasapi + wasapi tid");

			// Assert ZERO PII leakage
			for (String forbidden : new String[] {
					"MockName1234", "MockDevice0123", "LabelABC", "dummy.bms",
					"C:\\", "Sandbox", "Test Profile", "SecretPlayer", "SecretDevice999"
			}) {
				check(!report.contains(forbidden), "ZERO PII: report must NOT contain '" + forbidden + "'");
			}
		} finally {
			releaseAll.countDown();
			w.close();
			wasapiThread.join(3000L);
			lockOwnerThread.join(3000L);
			renderThread.join(3000L);
		}
		passedSections++;
	}

	// ============================================================================================
	// 7. Hard UTF-8 process-lifetime byte budget
	// ============================================================================================

	private static void testSection7HardUtf8ByteBudget() {
		AtomicLong clock = new AtomicLong(50_000_000_000L);
		List<String> logs = new ArrayList<>();
		int maxBytes = 1024;
		RenderHangWatchdog w = new RenderHangWatchdog(
				clock::get, () -> "PLAY", 5000L, 1000L, 250L, 3, maxBytes, logs::add);
		try {
			w.heartbeat();
			for (int cycle = 0; cycle < 10; cycle++) {
				clock.addAndGet(5_000_000_000L);
				w.pollOnce();
				clock.addAndGet(1_000_000_000L);
				w.pollOnce();
				clock.addAndGet(1_000_000_000L);
				w.pollOnce();
				clock.addAndGet(100_000_000L);
				w.heartbeat();
				w.pollOnce();
			}
			check(w.isBudgetExhausted(), "isBudgetExhausted() == true after repeated hangs");

			int totalUtf8 = 0;
			int noticeCount = 0;
			for (String line : logs) {
				totalUtf8 += line.getBytes(StandardCharsets.UTF_8).length;
				if (RenderHangWatchdog.BUDGET_EXHAUSTED_NOTICE.equals(line)) {
					noticeCount++;
				}
			}
			check(totalUtf8 <= maxBytes, "total emitted UTF-8 bytes (" + totalUtf8 + ") <= " + maxBytes);
			checkEq(w.getEmittedBytes(), totalUtf8, "getEmittedBytes() matches actual UTF-8 total");
			check(noticeCount == 1, "at most ONE (exact 1) BUDGET_EXHAUSTED_NOTICE emitted, got " + noticeCount);

			int countAfterExhaust = logs.size();
			clock.addAndGet(10_000_000_000L);
			check(!w.pollOnce(), "all subsequent logs suppressed after budget exhaustion");
			checkEq(countAfterExhaust, logs.size(), "zero additional logs after exhaustion");
		} finally {
			w.close();
		}
		passedSections++;
	}

	// ============================================================================================
	// 8. Live daemon thread end-to-end smoke
	// ============================================================================================

	private static void testSection8LiveDaemonEndToEndSmoke() throws Exception {
		List<String> logs = new CopyOnWriteArrayList<>();
		RenderHangWatchdog w = new RenderHangWatchdog(
				System::nanoTime, () -> "LIVE_SMOKE", 80L, 40L, 15L, 3, 65536, logs::add);
		try {
			w.start();
			check(w.isWorkerAlive(), "live daemon started");

			// Wait 180ms (> 2x threshold) BEFORE first frame -> 0 logs!
			Thread.sleep(180L);
			checkEq(0, logs.size(), "live daemon emits 0 logs before first heartbeat");

			// Beat once, let live daemon capture >= 1 sample of episode=1, then beat to recover
			w.heartbeat();
			awaitCondition(() -> logs.stream().anyMatch(s -> s.contains("episode=1") && s.contains("sample=1/3")),
					2000L, "live daemon captures episode=1 sample=1/3");
			w.heartbeat();
			awaitCondition(() -> logs.stream().anyMatch(s -> s.contains("recovered") && s.contains("episode=1")),
					2000L, "live daemon emits episode=1 recovery");

			// Second hang: let live daemon capture all 3 samples of episode=2 and cap at 3
			awaitCondition(() -> logs.stream().anyMatch(s -> s.contains("episode=2") && s.contains("sample=3/3")),
					3000L, "live daemon captures episode=2 sample=3/3");
			long ep2SamplesBefore = logs.stream()
					.filter(s -> s.contains("hang: episode=2")).count();
			checkEq(3L, ep2SamplesBefore, "episode=2 captured exactly 3 samples");
			Thread.sleep(120L);
			long ep2SamplesAfter = logs.stream()
					.filter(s -> s.contains("hang: episode=2")).count();
			checkEq(3L, ep2SamplesAfter, "episode=2 capped at 3 samples");

			// close() joins daemon and stops all emissions
			w.close();
			check(!w.isWorkerAlive(), "live daemon joined on close()");
			int countAtClose = logs.size();
			Thread.sleep(100L);
			checkEq(countAtClose, logs.size(), "zero emissions after close()");
		} finally {
			w.close();
		}
		passedSections++;
	}

	// ============================================================================================
	// Helpers
	// ============================================================================================

	private static class NoopListener implements ApplicationListener {
		@Override public void create() {}
		@Override public void resize(int width, int height) {}
		@Override public void render() {}
		@Override public void pause() {}
		@Override public void resume() {}
		@Override public void dispose() {}
	}

	private static void restoreProp(String key, String prev) {
		if (prev == null) {
			System.clearProperty(key);
		} else {
			System.setProperty(key, prev);
		}
	}

	private static int countOccurrences(String text, String sub) {
		int count = 0;
		int idx = 0;
		while ((idx = text.indexOf(sub, idx)) >= 0) {
			count++;
			idx += sub.length();
		}
		return count;
	}

	private static void awaitCondition(java.util.function.BooleanSupplier cond, long timeoutMs, String desc)
			throws InterruptedException {
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (System.currentTimeMillis() < deadline) {
			if (cond.getAsBoolean()) {
				return;
			}
			Thread.sleep(10L);
		}
		throw new AssertionError("Timed out waiting for: " + desc);
	}

	private static void check(boolean cond, String msg) {
		if (!cond) {
			throw new AssertionError("FAILED: " + msg);
		}
	}

	private static void checkEq(Object expected, Object actual, String msg) {
		if (!Objects.equals(expected, actual)) {
			throw new AssertionError("FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
		}
	}
}
