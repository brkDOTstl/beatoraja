package bms.player.beatoraja.play;

import static bms.player.beatoraja.skin.SkinProperty.TIMER_PLAY;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.Note;
import bms.model.TimeLine;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.TimerManager;
import bms.player.beatoraja.TimerManager.PlayClockSnapshot;
import bms.player.beatoraja.audio.AudioBus;
import bms.player.beatoraja.audio.AudioDriver;
import bms.player.beatoraja.input.HighResPacer;
import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.play.KeySoundProcessor.BgmDispatchSummary;

/**
 * Verifies Phase 3C realtime BGM clock decoupling, HighResPacer scheduling, mid-gap playspeed
 * transitions (25/50/100/200/300%), 0% pause/resume, fallback opt-out paths, lifecycle/playGate
 * preservation, and opt-in BGM dispatch diagnostics.
 */
public final class Phase3CBgmClockAndDriftTest {

	private static final String AUDIO_DIAGNOSTICS_PROPERTY = "beatoraja.audioDiagnostics";

	@FunctionalInterface
	private interface PlayObserver {
		void onPlay(Note n, float volume, int pitch, AudioBus bus);
	}

	public static void main(String[] args) throws Exception {
		String prevRealtimeJudge = System.getProperty(TimerManager.REALTIME_JUDGE_CLOCK_PROPERTY);
		String prevRealtimeBgm = System.getProperty(KeySoundProcessor.REALTIME_BGM_CLOCK_PROPERTY);
		String prevAudioDiag = System.getProperty(AUDIO_DIAGNOSTICS_PROPERTY);
		try {
			System.clearProperty(TimerManager.REALTIME_JUDGE_CLOCK_PROPERTY);
			System.clearProperty(KeySoundProcessor.REALTIME_BGM_CLOCK_PROPERTY);
			System.clearProperty(AUDIO_DIAGNOSTICS_PROPERTY);

			testPlayClockSnapshotAndWaitScalingMath();
			testFrozenRenderSnapshotDeterministic();
			testFrozenRenderSnapshotRealClock();
			testMidGapSpeedTransitionsDeterministicAllFiveRates();
			testMidGapSpeedupAndSlowdownRealClock();
			testPauseAtZeroPercentLowCpuAndResume();
			testFallbacksClearAnchorAndOptOutProperties();
			testTailExitRapidRestartAndCrossInstancePlayGateRealtime();
			testPlayGateContentionAndRewindSemantics();
			testOptInBgmDispatchDiagnostics();
		} finally {
			restoreProperty(TimerManager.REALTIME_JUDGE_CLOCK_PROPERTY, prevRealtimeJudge);
			restoreProperty(KeySoundProcessor.REALTIME_BGM_CLOCK_PROPERTY, prevRealtimeBgm);
			restoreProperty(AUDIO_DIAGNOSTICS_PROPERTY, prevAudioDiag);
		}
		System.out.println("Phase3CBgmClockAndDriftTest passed");
	}

	private static void testPlayClockSnapshotAndWaitScalingMath() {
		AtomicLong fakeNanos = new AtomicLong(5_000_000_000L);
		AtomicInteger clockReads = new AtomicInteger();
		TimerManager timer = new TimerManager(() -> {
			clockReads.incrementAndGet();
			return fakeNanos.get();
		});
		timer.setMainState(null);
		timer.update();
		timer.setMicroTimer(TIMER_PLAY, 0L);
		timer.startPlayClock(0L, 100_000L, 100);

		fakeNanos.addAndGet(12_345_000L);
		clockReads.set(0);
		PlayClockSnapshot snap1 = timer.getPlayClockSnapshot();
		check(clockReads.get() == 1, "getPlayClockSnapshot must read clock exactly once when realtime, got " + clockReads.get());
		check(snap1.realtime(), "snapshot must report realtime=true");
		check(snap1.playMicro() == 112_345L, "playMicro expected 112345, got " + snap1.playMicro());
		check(snap1.playSpeedPercent() == 100, "speed expected 100, got " + snap1.playSpeedPercent());
		check(snap1.wallNanos() == fakeNanos.get(), "wallNanos must match sampled clock");
		long epoch1 = snap1.epoch();

		timer.updatePlayClockRate(200);
		fakeNanos.addAndGet(5_000_000L);
		clockReads.set(0);
		PlayClockSnapshot snap2 = timer.getPlayClockSnapshot();
		check(clockReads.get() == 1, "single clock read after rate update");
		check(snap2.realtime() && snap2.playSpeedPercent() == 200, "speed updated to 200");
		check(snap2.epoch() > epoch1, "epoch must advance on rate update");
		check(snap2.playMicro() == 122_345L, "5ms at 200% adds 10000us, got " + snap2.playMicro());

		timer.clearPlayClock();
		PlayClockSnapshot snapFallback = timer.getPlayClockSnapshot();
		check(!snapFallback.realtime(), "cleared anchor must produce realtime=false snapshot");
		check(snapFallback.playMicro() == 0L, "fallback playMicro must match frozen TIMER_PLAY=0");
		check(snapFallback.playSpeedPercent() == 100, "TimerManager fallback speed defaults to 100");

		// Wait-scaling exactness across 25 / 50 / 100 / 200 / 300% and overflow safety
		check(KeySoundProcessor.computeWallRemainingNanos(100_000L, 25) == 400_000_000L, "25% wait scaling");
		check(KeySoundProcessor.computeWallRemainingNanos(100_000L, 50) == 200_000_000L, "50% wait scaling");
		check(KeySoundProcessor.computeWallRemainingNanos(100_000L, 100) == 100_000_000L, "100% wait scaling");
		check(KeySoundProcessor.computeWallRemainingNanos(100_000L, 200) == 50_000_000L, "200% wait scaling");
		check(KeySoundProcessor.computeWallRemainingNanos(100_000L, 300) == 33_333_334L, "300% wait scaling rounds up");
		check(KeySoundProcessor.computeWallRemainingNanos(100_000L, 0) == 0L, "0% returns 0");
		check(KeySoundProcessor.computeWallRemainingNanos(0L, 100) == 0L, "0 remaining returns 0");
		check(KeySoundProcessor.computeWallRemainingNanos(-5L, 100) == 0L, "negative remaining returns 0");
		check(KeySoundProcessor.computeWallRemainingNanos(Long.MAX_VALUE, 100) == Long.MAX_VALUE, "100% overflow clamp");
		check(KeySoundProcessor.computeWallRemainingNanos(Long.MAX_VALUE, 25) == Long.MAX_VALUE, "25% overflow clamp");
		check(KeySoundProcessor.computeWallRemainingNanos(Long.MAX_VALUE, 300) == Long.MAX_VALUE, "300% overflow clamp");
		check(KeySoundProcessor.computeWallRemainingNanos(Long.MAX_VALUE, Integer.MAX_VALUE) > 0L, "max speed overflow safe");
	}

	private static void testFrozenRenderSnapshotDeterministic() throws Exception {
		AtomicLong fakeNanos = new AtomicLong(10_000_000_000L);
		TimerManager timer = new TimerManager(fakeNanos::get);
		timer.setMainState(null);
		timer.update();
		timer.setMicroTimer(TIMER_PLAY, 0L);
		timer.startPlayClock(0L, 0L, 100);

		long[] noteTimes = { 5_000L, 15_000L, 30_000L, 45_000L, 60_000L };
		int[] wavIds = { 11, 12, 13, 14, 15 };
		List<Integer> playedIds = Collections.synchronizedList(new ArrayList<>());
		List<Long> playedMicros = Collections.synchronizedList(new ArrayList<>());
		CountDownLatch done = new CountDownLatch(noteTimes.length);
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			check(b == AudioBus.BG, "must dispatch on AudioBus.BG");
			check(timer.getNowMicroTime(TIMER_PLAY) == 0L, "render TIMER_PLAY must remain frozen at 0");
			playedIds.add(n.getWav());
			playedMicros.add(timer.getRealtimePlayMicroTime());
			done.countDown();
		});

		AtomicReference<Thread> openThread = new AtomicReference<>();
		AtomicReference<Thread> closeThread = new AtomicReference<>();
		AtomicInteger closeCount = new AtomicInteger();
		AtomicInteger waitCalls = new AtomicInteger();

		KeySoundProcessor proc = new KeySoundProcessor(
				driver,
				timer,
				() -> 100,
				() -> 1.0,
				new ReentrantLock(),
				() -> {
					openThread.set(Thread.currentThread());
					return new HighResPacer() {
						@Override
						public void waitUntil(long deadlineNanos, BooleanSupplier stopping) {
							waitCalls.incrementAndGet();
							// Never jump past deadline; exact synthetic step
							if (deadlineNanos > fakeNanos.get()) {
								fakeNanos.set(deadlineNanos);
							}
						}

						@Override
						public void close() {
							closeThread.set(Thread.currentThread());
							closeCount.incrementAndGet();
						}
					};
				});

		proc.startBGPlay(buildModelWithBgNotes(noteTimes, wavIds), 0L);
		Thread t = proc.currentThreadForTest();
		check(done.await(2, TimeUnit.SECONDS), "all deterministic frozen-render BG notes must dispatch");
		t.join(1000);
		check(!t.isAlive(), "AutoplayThread must exit cleanly after last BG note");
		check(openThread.get() == t && closeThread.get() == t && closeCount.get() == 1,
				"HighResPacer must be opened and closed once on AutoplayThread");
		check(waitCalls.get() == noteTimes.length, "expected pacer wait per 5-15ms gap, got " + waitCalls.get());
		check(timer.getNowMicroTime(TIMER_PLAY) == 0L, "TIMER_PLAY stayed frozen at 0 throughout");
		check(playedIds.equals(List.of(11, 12, 13, 14, 15)), "exact note order: " + playedIds);
		for (int i = 0; i < noteTimes.length; i++) {
			check(playedMicros.get(i) >= noteTimes[i],
					"note " + i + " dispatched early: " + playedMicros.get(i) + " < " + noteTimes[i]);
			check(playedMicros.get(i) == noteTimes[i],
					"deterministic note " + i + " expected exact target " + noteTimes[i] + ", got " + playedMicros.get(i));
		}
	}

	private static void testFrozenRenderSnapshotRealClock() throws Exception {
		// Headless test JVMs have not initialized GLFW/LWJGL yet; warm up kernel32 native loading once
		// before starting the realtime play clock so cold DLL extraction does not skew note 0.
		try (HighResPacer warmup = HighResPacer.openForCurrentThread()) {
			check(warmup != null, "HighResPacer.openForCurrentThread() must return non-null pacer");
		}

		TimerManager timer = new TimerManager();
		timer.setMainState(null);
		timer.update();
		long startMicro = timer.getNowMicroTime();
		timer.setMicroTimer(TIMER_PLAY, startMicro);
		timer.startPlayClock(startMicro, 0L, 100);

		int count = 12;
		long[] noteTimes = new long[count];
		int[] wavIds = new int[count];
		for (int i = 0; i < count; i++) {
			noteTimes[i] = 40_000L + i * 15_000L; // 40ms..205ms
			wavIds[i] = 100 + i;
		}
		List<Long> actualPlayMicros = Collections.synchronizedList(new ArrayList<>());
		List<Integer> actualWavs = Collections.synchronizedList(new ArrayList<>());
		CountDownLatch done = new CountDownLatch(count);
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			actualWavs.add(n.getWav());
			actualPlayMicros.add(timer.getRealtimePlayMicroTime());
			done.countDown();
		});

		KeySoundProcessor proc = new KeySoundProcessor(
				driver, timer, () -> 100, () -> 1.0, new ReentrantLock(), null);
		long wallStart = System.nanoTime();
		proc.startBGPlay(buildModelWithBgNotes(noteTimes, wavIds), 0L);
		Thread t = proc.currentThreadForTest();
		check(done.await(3, TimeUnit.SECONDS), "all real-clock frozen-render BG notes must dispatch");
		long wallElapsedMs = (System.nanoTime() - wallStart) / 1_000_000L;
		t.join(1000);
		check(!t.isAlive(), "real-clock AutoplayThread must exit cleanly");
		check(timer.getNowMicroTime(TIMER_PLAY) == 0L,
				"TIMER_PLAY snapshot remained frozen at 0 while realtime BGM ran");
		check(wallElapsedMs >= 190L && wallElapsedMs < 700L,
				"real-clock schedule wall duration expected ~205ms, got " + wallElapsedMs + "ms");

		long maxLatenessUs = 0L;
		StringBuilder detail = new StringBuilder();
		for (int i = 0; i < count; i++) {
			check(actualWavs.get(i) == wavIds[i], "real-clock order mismatch at " + i);
			long latenessUs = actualPlayMicros.get(i) - noteTimes[i];
			if (i > 0) detail.append(',');
			detail.append(latenessUs);
			check(latenessUs >= 0L, "real-clock note " + i + " dispatched early: latenessUs=" + latenessUs);
			maxLatenessUs = Math.max(maxLatenessUs, latenessUs);
		}
		check(maxLatenessUs < 50_000L,
				"real-clock BGM lateness too high: maxLatenessUs=" + maxLatenessUs + " perNoteUs=[" + detail + "]");
	}

	private static void testMidGapSpeedTransitionsDeterministicAllFiveRates() throws Exception {
		int[] targetRates = { 25, 50, 100, 200, 300 };
		for (int targetRate : targetRates) {
			AtomicLong fakeNanos = new AtomicLong(20_000_000_000L);
			TimerManager timer = new TimerManager(fakeNanos::get);
			timer.setMainState(null);
			timer.update();
			timer.setMicroTimer(TIMER_PLAY, 0L);
			int initialRate = targetRate == 100 ? 200 : 100;
			timer.startPlayClock(0L, 0L, initialRate);

			long targetNoteMicro = 5_000L; // 5ms chart gap -> <=20ms wall even at 25% (all hit HighResPacer directly)
			AtomicLong dispatchedPlayMicro = new AtomicLong(-1L);
			CountDownLatch notePlayed = new CountDownLatch(1);
			AudioDriver driver = stubAudio((n, v, p, b) -> {
				dispatchedPlayMicro.set(timer.getRealtimePlayMicroTime());
				notePlayed.countDown();
			});

			CountDownLatch firstWaitEntered = new CountDownLatch(1);
			AtomicBoolean abortedCleanlyWithoutInterrupt = new AtomicBoolean();
			AtomicLong scaledWaitRequestedNanos = new AtomicLong(-1L);
			AtomicInteger waitInvocation = new AtomicInteger();

			KeySoundProcessor proc = new KeySoundProcessor(
					driver,
					timer,
					() -> timer.getPlayClockSnapshot().playSpeedPercent(),
					() -> 1.0,
					new ReentrantLock(),
					() -> new HighResPacer() {
						@Override
						public void waitUntil(long deadlineNanos, BooleanSupplier stopping) {
							int call = waitInvocation.incrementAndGet();
							long deltaNanos = deadlineNanos - fakeNanos.get();
							if (call == 1) {
								firstWaitEntered.countDown();
								long timeout = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
								while (!stopping.getAsBoolean() && System.nanoTime() < timeout) {
									LockSupport.parkNanos(100_000L);
								}
								if (stopping.getAsBoolean() && !Thread.currentThread().isInterrupted()) {
									abortedCleanlyWithoutInterrupt.set(true);
								}
							} else {
								if (call == 2) {
									scaledWaitRequestedNanos.set(deltaNanos);
								}
								fakeNanos.set(deadlineNanos);
							}
						}

						@Override
						public void close() {
						}
					});

			proc.startBGPlay(buildModelWithBgNotes(new long[] { targetNoteMicro }, new int[] { 77 }), 0L);
			Thread t = proc.currentThreadForTest();
			check(firstWaitEntered.await(2, TimeUnit.SECONDS),
					"rate " + targetRate + ": must enter first waitUntil");

			// Switch mid-gap at t=0 (full 5_000us chart remaining) and notify without interrupt
			timer.updatePlayClockRate(targetRate);
			proc.notifyPlayClockChanged();

			check(notePlayed.await(2, TimeUnit.SECONDS),
					"rate " + targetRate + ": note must dispatch after mid-gap speed switch");
			t.join(1000);
			check(!t.isAlive(), "rate " + targetRate + ": thread must exit cleanly");
			check(abortedCleanlyWithoutInterrupt.get(),
					"rate " + targetRate + ": notifyPlayClockChanged must flip abortCheck without Thread.interrupt()");
			long expectedScaledNanos = KeySoundProcessor.computeWallRemainingNanos(targetNoteMicro, targetRate);
			check(scaledWaitRequestedNanos.get() == expectedScaledNanos,
					"rate " + targetRate + ": expected scaled wait " + expectedScaledNanos
							+ "ns, got " + scaledWaitRequestedNanos.get() + "ns");
			check(dispatchedPlayMicro.get() >= targetNoteMicro,
					"rate " + targetRate + ": note dispatched early (" + dispatchedPlayMicro.get() + " < " + targetNoteMicro + ")");
		}
	}

	private static void testMidGapSpeedupAndSlowdownRealClock() throws Exception {
		// Case A: 100% -> 200% over 700ms gap routed through BMSPlayer.setPlaySpeed() + public KeySoundProcessor(BMSPlayer)
		verifyRealClockSpeedupViaBmsPlayer(700_000L, 80L, 200, 560L);

		// Case B: 100% -> 300% over 900ms gap via TimerManager + notifyPlayClockChanged()
		verifyRealClockSpeedupDirect(900_000L, 90L, 300, 550L);

		// Case C: 100% -> 25% slowdown mid-gap, verify zero early dispatch, then 25% -> 50%
		TimerManager timer = new TimerManager();
		timer.setMainState(null);
		timer.update();
		long startMicro = timer.getNowMicroTime();
		timer.setMicroTimer(TIMER_PLAY, startMicro);
		timer.startPlayClock(startMicro, 0L, 100);

		CountDownLatch firstPlayed = new CountDownLatch(1);
		CountDownLatch secondPlayed = new CountDownLatch(1);
		AtomicLong secondPlayMicro = new AtomicLong(-1L);
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			if (n.getWav() == 1) {
				firstPlayed.countDown();
			} else if (n.getWav() == 2) {
				secondPlayMicro.set(timer.getRealtimePlayMicroTime());
				secondPlayed.countDown();
			}
		});
		KeySoundProcessor proc = new KeySoundProcessor(
				driver, timer, () -> timer.getPlayClockSnapshot().playSpeedPercent(), () -> 1.0, new ReentrantLock(), null);
		proc.startBGPlay(buildModelWithBgNotes(new long[] { 0L, 80_000L }, new int[] { 1, 2 }), 0L);
		Thread t = proc.currentThreadForTest();
		try {
			check(firstPlayed.await(1, TimeUnit.SECONDS), "slowdown note 1 must play");
			Thread.sleep(20);
			timer.updatePlayClockRate(25);
			proc.notifyPlayClockChanged();

			// Wait 100ms wall (~25ms chart at 25%, total chart ~45ms < 80ms; past original 80ms wall time!)
			Thread.sleep(100);
			check(secondPlayed.getCount() == 1,
					"note 2 must NOT dispatch early after slowing 100%->25%");

			// Speed up slightly 25% -> 50% for remaining ~35ms chart (~70ms wall)
			timer.updatePlayClockRate(50);
			proc.notifyPlayClockChanged();
			check(secondPlayed.await(1, TimeUnit.SECONDS), "note 2 must dispatch after 25%->50%");
			long lateUs = secondPlayMicro.get() - 80_000L;
			check(lateUs >= 0L, "slowdown note 2 dispatched early: lateUs=" + lateUs);
			check(lateUs < 50_000L, "slowdown note 2 too late: lateUs=" + lateUs);
		} finally {
			proc.stopBGPlay();
			t.join(1000);
		}
	}

	private static void verifyRealClockSpeedupViaBmsPlayer(
			long gapMicro, long switchAfterWallMs, int newSpeedPercent, long maxTotalWallMs) throws Exception {
		TimerManager timer = new TimerManager();
		timer.setMainState(null);
		timer.update();
		long startMicro = timer.getNowMicroTime();
		timer.setMicroTimer(TIMER_PLAY, startMicro);
		timer.startPlayClock(startMicro, 0L, 100);

		CountDownLatch firstPlayed = new CountDownLatch(1);
		CountDownLatch secondPlayed = new CountDownLatch(1);
		AtomicLong secondPlayMicro = new AtomicLong(-1L);
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			if (n.getWav() == 1) {
				firstPlayed.countDown();
			} else if (n.getWav() == 2) {
				secondPlayMicro.set(timer.getRealtimePlayMicroTime());
				secondPlayed.countDown();
			}
		});

		Config config = new Config();
		config.setAudioConfig(new AudioConfig());
		MainController controller = KeyboardQueueTestSupport.allocate(MainController.class);
		KeyboardQueueTestSupport.set(controller, MainController.class, "audio", driver);
		KeyboardQueueTestSupport.set(controller, MainController.class, "config", config);
		PlayerResource resource = KeyboardQueueTestSupport.allocate(PlayerResource.class);
		KeyboardQueueTestSupport.set(resource, PlayerResource.class, "config", config);
		BMSPlayer player = KeyboardQueueTestSupport.allocate(BMSPlayer.class);
		KeyboardQueueTestSupport.set(player, MainState.class, "main", controller);
		KeyboardQueueTestSupport.set(player, MainState.class, "timer", timer);
		KeyboardQueueTestSupport.set(player, MainState.class, "resource", resource);
		KeyboardQueueTestSupport.set(player, BMSPlayer.class, "playspeed", 100);

		KeySoundProcessor proc = new KeySoundProcessor(player);
		KeyboardQueueTestSupport.set(player, BMSPlayer.class, "keysound", proc);

		long wallStart = System.nanoTime();
		proc.startBGPlay(buildModelWithBgNotes(new long[] { 0L, gapMicro }, new int[] { 1, 2 }), 0L);
		Thread t = proc.currentThreadForTest();
		try {
			check(firstPlayed.await(1, TimeUnit.SECONDS), "BMSPlayer speedup note 1 must play");
			Thread.sleep(switchAfterWallMs);
			player.setPlaySpeed(newSpeedPercent);
			check(player.getPlaySpeed() == newSpeedPercent, "BMSPlayer.getPlaySpeed must reflect updated speed");

			check(secondPlayed.await(2, TimeUnit.SECONDS),
					"BMSPlayer speedup 100%->" + newSpeedPercent + "% note 2 must dispatch");
			long wallElapsedMs = (System.nanoTime() - wallStart) / 1_000_000L;
			long lateUs = secondPlayMicro.get() - gapMicro;
			check(lateUs >= 0L, "BMSPlayer speedup dispatched early: lateUs=" + lateUs);
			check(lateUs < 50_000L, "BMSPlayer speedup 100%->" + newSpeedPercent + "% lateUs=" + lateUs);
			check(wallElapsedMs < maxTotalWallMs,
					"BMSPlayer speedup 100%->" + newSpeedPercent + "% did not wake promptly: wallMs=" + wallElapsedMs);
		} finally {
			proc.stopBGPlay();
			t.join(1000);
		}
	}

	private static void verifyRealClockSpeedupDirect(
			long gapMicro, long switchAfterWallMs, int newSpeedPercent, long maxTotalWallMs) throws Exception {
		TimerManager timer = new TimerManager();
		timer.setMainState(null);
		timer.update();
		long startMicro = timer.getNowMicroTime();
		timer.setMicroTimer(TIMER_PLAY, startMicro);
		timer.startPlayClock(startMicro, 0L, 100);

		CountDownLatch firstPlayed = new CountDownLatch(1);
		CountDownLatch secondPlayed = new CountDownLatch(1);
		AtomicLong secondPlayMicro = new AtomicLong(-1L);
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			if (n.getWav() == 1) {
				firstPlayed.countDown();
			} else if (n.getWav() == 2) {
				secondPlayMicro.set(timer.getRealtimePlayMicroTime());
				secondPlayed.countDown();
			}
		});
		KeySoundProcessor proc = new KeySoundProcessor(
				driver, timer, () -> timer.getPlayClockSnapshot().playSpeedPercent(), () -> 1.0, new ReentrantLock(), null);
		long wallStart = System.nanoTime();
		proc.startBGPlay(buildModelWithBgNotes(new long[] { 0L, gapMicro }, new int[] { 1, 2 }), 0L);
		Thread t = proc.currentThreadForTest();
		try {
			check(firstPlayed.await(1, TimeUnit.SECONDS), "direct speedup note 1 must play");
			Thread.sleep(switchAfterWallMs);
			timer.updatePlayClockRate(newSpeedPercent);
			proc.notifyPlayClockChanged();

			check(secondPlayed.await(2, TimeUnit.SECONDS),
					"direct speedup 100%->" + newSpeedPercent + "% note 2 must dispatch");
			long wallElapsedMs = (System.nanoTime() - wallStart) / 1_000_000L;
			long lateUs = secondPlayMicro.get() - gapMicro;
			check(lateUs >= 0L, "direct speedup dispatched early: lateUs=" + lateUs);
			check(lateUs < 50_000L, "direct speedup 100%->" + newSpeedPercent + "% lateUs=" + lateUs);
			check(wallElapsedMs < maxTotalWallMs,
					"direct speedup 100%->" + newSpeedPercent + "% did not wake promptly: wallMs=" + wallElapsedMs);
		} finally {
			proc.stopBGPlay();
			t.join(1000);
		}
	}

	private static void testPauseAtZeroPercentLowCpuAndResume() throws Exception {
		AtomicLong clockReads = new AtomicLong();
		TimerManager timer = new TimerManager(() -> {
			clockReads.incrementAndGet();
			return System.nanoTime();
		});
		timer.setMainState(null);
		timer.update();
		long startMicro = timer.getNowMicroTime();
		timer.setMicroTimer(TIMER_PLAY, startMicro);
		timer.startPlayClock(startMicro, 0L, 100);

		AtomicInteger playedCount = new AtomicInteger();
		CountDownLatch note0 = new CountDownLatch(1);
		CountDownLatch note1 = new CountDownLatch(1);
		CountDownLatch note2 = new CountDownLatch(1);
		AtomicLong note1PlayMicro = new AtomicLong(-1L);
		AtomicLong note2PlayMicro = new AtomicLong(-1L);

		AudioDriver driver = stubAudio((n, v, p, b) -> {
			playedCount.incrementAndGet();
			if (n.getWav() == 1) {
				note0.countDown();
			} else if (n.getWav() == 2) {
				note1PlayMicro.set(timer.getRealtimePlayMicroTime());
				note1.countDown();
			} else if (n.getWav() == 3) {
				note2PlayMicro.set(timer.getRealtimePlayMicroTime());
				note2.countDown();
			}
		});

		KeySoundProcessor proc = new KeySoundProcessor(
				driver, timer, () -> timer.getPlayClockSnapshot().playSpeedPercent(), () -> 1.0, new ReentrantLock(), null);
		proc.startBGPlay(buildModelWithBgNotes(new long[] { 0L, 120_000L, 320_000L }, new int[] { 1, 2, 3 }), 0L);
		Thread t = proc.currentThreadForTest();
		try {
			check(note0.await(1, TimeUnit.SECONDS), "note 0 must play");
			Thread.sleep(20);

			// Sudden 0% pause
			timer.updatePlayClockRate(0);
			proc.notifyPlayClockChanged();
			Thread.sleep(25); // let AutoplayThread enter paused park loop

			ThreadMXBean mx = ManagementFactory.getThreadMXBean();
			boolean cpuSupported = mx.isThreadCpuTimeSupported() && mx.isThreadCpuTimeEnabled();
			long cpuBefore = cpuSupported ? mx.getThreadCpuTime(t.getId()) : -1L;
			long readsBefore = clockReads.get();

			Thread.sleep(220); // well past unpaused 120ms note 1

			long readsDuringPause = clockReads.get() - readsBefore;
			long cpuDeltaNs = (cpuSupported && cpuBefore >= 0L) ? (mx.getThreadCpuTime(t.getId()) - cpuBefore) : 0L;

			check(playedCount.get() == 1, "zero notes may dispatch during 0% pause, got total=" + playedCount.get());
			check(readsDuringPause < 60L,
					"0% pause must park rather than busy-spin: clockReads in 220ms=" + readsDuringPause);
			if (cpuSupported && cpuBefore >= 0L) {
				check(cpuDeltaNs < 50_000_000L,
						"0% pause must stay low-CPU: cpuDeltaMs=" + (cpuDeltaNs / 1_000_000.0));
			}

			// Resume to 100% -> ~100ms wall remaining for note 1 (120ms)
			long resume100Wall = System.nanoTime();
			timer.updatePlayClockRate(100);
			proc.notifyPlayClockChanged();
			check(note1.await(1, TimeUnit.SECONDS), "note 1 must dispatch after resuming to 100%");
			long resume100ElapsedMs = (System.nanoTime() - resume100Wall) / 1_000_000L;
			long late1Us = note1PlayMicro.get() - 120_000L;
			check(late1Us >= 0L && late1Us < 50_000L, "resume-100 note 1 timing error: lateUs=" + late1Us);
			check(resume100ElapsedMs < 250L, "resume-100 took too long: " + resume100ElapsedMs + "ms");

			// Second 0% pause before note 2 (320ms), then resume at 200% (~200ms chart -> ~100ms wall)
			timer.updatePlayClockRate(0);
			proc.notifyPlayClockChanged();
			Thread.sleep(150);
			check(playedCount.get() == 2, "note 2 must not dispatch during second 0% pause");

			long resume200Wall = System.nanoTime();
			timer.updatePlayClockRate(200);
			proc.notifyPlayClockChanged();
			check(note2.await(1, TimeUnit.SECONDS), "note 2 must dispatch after resuming to 200%");
			long resume200ElapsedMs = (System.nanoTime() - resume200Wall) / 1_000_000L;
			long late2Us = note2PlayMicro.get() - 320_000L;
			check(late2Us >= 0L && late2Us < 50_000L, "resume-200 note 2 timing error: lateUs=" + late2Us);
			check(resume200ElapsedMs < 220L, "resume-200 expected ~100ms wall, got " + resume200ElapsedMs + "ms");

			t.join(1000);
			check(!t.isAlive(), "thread exits cleanly after final resumed note");
		} finally {
			proc.stopBGPlay();
			t.join(1000);
		}
	}

	private static void testFallbacksClearAnchorAndOptOutProperties() throws Exception {
		// Property parsing sanity
		System.clearProperty(KeySoundProcessor.REALTIME_BGM_CLOCK_PROPERTY);
		check(KeySoundProcessor.isRealtimeBgmClockEnabled(), "realtimeBgmClock defaults to true");
		System.setProperty(KeySoundProcessor.REALTIME_BGM_CLOCK_PROPERTY, "FALSE");
		check(!KeySoundProcessor.isRealtimeBgmClockEnabled(), "realtimeBgmClock=FALSE disables realtime BGM");
		System.setProperty(KeySoundProcessor.REALTIME_BGM_CLOCK_PROPERTY, "true");
		check(KeySoundProcessor.isRealtimeBgmClockEnabled(), "realtimeBgmClock=true enables realtime BGM");
		System.clearProperty(KeySoundProcessor.REALTIME_BGM_CLOCK_PROPERTY);

		// 1) clearPlayClock() fallback to TIMER_PLAY snapshot
		verifyFallbackPath("clearPlayClock", timer -> timer.clearPlayClock(), null);

		// 2) -Dbeatoraja.realtimeBgmClock=false fallback (judge clock still realtime!)
		System.setProperty(KeySoundProcessor.REALTIME_BGM_CLOCK_PROPERTY, "false");
		try {
			verifyFallbackPath("realtimeBgmClock=false", timer -> {
				check(timer.hasRealtimePlayClock(), "realtimeBgmClock=false must leave judge realtime clock active");
			}, timer -> {
				check(timer.getRealtimePlayMicroTime() == 500_000L,
						"judge realtime clock must still advance to 500ms while realtimeBgmClock=false");
			});
		} finally {
			System.clearProperty(KeySoundProcessor.REALTIME_BGM_CLOCK_PROPERTY);
		}

		// 3) -Dbeatoraja.realtimeJudgeClock=false fallback
		System.setProperty(TimerManager.REALTIME_JUDGE_CLOCK_PROPERTY, "false");
		try {
			verifyFallbackPath("realtimeJudgeClock=false", timer -> {
				check(!timer.hasRealtimePlayClock(), "realtimeJudgeClock=false must disable TimerManager realtime clock");
				check(!timer.getPlayClockSnapshot().realtime(), "PlayClockSnapshot must report realtime=false");
			}, null);
		} finally {
			System.clearProperty(TimerManager.REALTIME_JUDGE_CLOCK_PROPERTY);
		}
	}

	private static void verifyFallbackPath(
			String label,
			java.util.function.Consumer<TimerManager> setup,
			java.util.function.Consumer<TimerManager> checkWhileFrozen) throws Exception {
		AtomicLong fakeNanos = new AtomicLong(30_000_000_000L);
		TimerManager timer = new TimerManager(fakeNanos::get);
		timer.setMainState(null);
		timer.update();
		timer.setMicroTimer(TIMER_PLAY, 0L);
		timer.startPlayClock(0L, 0L, 100);
		setup.accept(timer);

		CountDownLatch played = new CountDownLatch(1);
		AudioDriver driver = stubAudio((n, v, p, b) -> played.countDown());
		KeySoundProcessor proc = new KeySoundProcessor(
				driver, timer, () -> 100, () -> 1.0, new ReentrantLock(), null);
		proc.startBGPlay(buildModelWithBgNotes(new long[] { 100_000L }, new int[] { 9 }), 0L);
		Thread t = proc.currentThreadForTest();
		try {
			// Advance monotonic clock by 500ms WITHOUT calling timer.update() -> TIMER_PLAY stays 0!
			fakeNanos.addAndGet(500_000_000L);
			proc.notifyPlayClockChanged();
			if (checkWhileFrozen != null) {
				checkWhileFrozen.accept(timer);
			}
			check(!played.await(80, TimeUnit.MILLISECONDS),
					label + ": BG note must NOT dispatch while TIMER_PLAY snapshot stays 0");

			// Now render frame updates TIMER_PLAY to 500ms -> fallback must dispatch promptly!
			timer.update();
			check(timer.getNowMicroTime(TIMER_PLAY) == 500_000L, label + ": TIMER_PLAY updated to 500ms");
			check(played.await(1, TimeUnit.SECONDS),
					label + ": BG note must dispatch once TIMER_PLAY fallback advances");
			t.join(1000);
			check(!t.isAlive(), label + ": thread must exit cleanly after fallback dispatch");
		} finally {
			proc.stopBGPlay();
			t.join(1000);
		}
	}

	private static void testTailExitRapidRestartAndCrossInstancePlayGateRealtime() throws Exception {
		// 1) Immediate tail exit after last BG note on realtime clock (no 5s TIME_MARGIN spin)
		{
			TimerManager timer = new TimerManager();
			timer.setMainState(null);
			timer.update();
			long start = timer.getNowMicroTime();
			timer.setMicroTimer(TIMER_PLAY, start);
			timer.startPlayClock(start, 0L, 100);

			CountDownLatch done = new CountDownLatch(2);
			AudioDriver driver = stubAudio((n, v, p, b) -> done.countDown());
			KeySoundProcessor proc = new KeySoundProcessor(
					driver, timer, () -> 100, () -> 1.0, new ReentrantLock(), null);
			proc.startBGPlay(buildModelWithBgNotes(new long[] { 5_000L, 20_000L }, new int[] { 1, 2 }), 0L);
			Thread t = proc.currentThreadForTest();
			check(done.await(1, TimeUnit.SECONDS), "tail exit notes must play");
			long afterLast = System.nanoTime();
			t.join(500);
			long exitMs = (System.nanoTime() - afterLast) / 1_000_000L;
			check(!t.isAlive() && exitMs < 500L,
					"realtime AutoplayThread must exit immediately after last BG note: exitMs=" + exitMs);
		}

		// 2) Rapid restart (A -> B -> C) with uninterruptible driver under realtime clock
		{
			TimerManager timer = new TimerManager();
			timer.setMainState(null);
			timer.update();
			long start = timer.getNowMicroTime();
			timer.setMicroTimer(TIMER_PLAY, start);
			timer.startPlayClock(start, 100_000L, 100);

			CountDownLatch aEntered = new CountDownLatch(1);
			CountDownLatch releaseA = new CountDownLatch(1);
			CountDownLatch cDone = new CountDownLatch(1);
			AtomicInteger inFlight = new AtomicInteger();
			AtomicInteger maxConcurrent = new AtomicInteger();
			List<String> events = Collections.synchronizedList(new ArrayList<>());

			AudioDriver driver = blockingDriver(aEntered, releaseA, cDone, 1, 201, inFlight, maxConcurrent, events);
			KeySoundProcessor proc = new KeySoundProcessor(
					driver, timer, () -> 100, () -> 1.0, new ReentrantLock(), null);

			proc.startBGPlay(buildModelWithBgNotes(new long[] { 0L, 1_000L }, new int[] { 1, 2 }), 0L);
			Thread threadA = proc.currentThreadForTest();
			check(aEntered.await(1, TimeUnit.SECONDS), "rapid restart: A must enter play(1)");

			long t0 = System.nanoTime();
			proc.startBGPlay(buildModelWithBgNotes(new long[] { 0L }, new int[] { 101 }), 0L);
			Thread threadB = proc.currentThreadForTest();
			Thread.sleep(25);
			proc.startBGPlay(buildModelWithBgNotes(new long[] { 0L }, new int[] { 201 }), 0L);
			Thread threadC = proc.currentThreadForTest();
			long nonBlockMs = (System.nanoTime() - t0) / 1_000_000L;
			check(nonBlockMs < 300L, "rapid restart startBGPlay must remain non-blocking: " + nonBlockMs + "ms");

			threadB.join(500);
			check(!threadB.isAlive(), "cancelled B must exit while A holds gate");
			Thread.sleep(60);
			check(events.equals(List.of("start1")), "neither B nor C may overlap A: " + events);

			releaseA.countDown();
			check(cDone.await(2, TimeUnit.SECONDS), "C must play once A releases gate");
			threadA.join(500);
			threadC.join(500);
			check(!threadA.isAlive() && !threadC.isAlive(), "A and C must exit cleanly");
			check(maxConcurrent.get() == 1, "rapid restart maxConcurrent must be 1, got " + maxConcurrent.get());
			check(events.equals(List.of("start1", "end1", "start201", "end201")),
					"rapid restart exact order: " + events);
		}

		// 3) Cross-instance shared playGate preservation under realtime clock
		{
			TimerManager timer = new TimerManager();
			timer.setMainState(null);
			timer.update();
			long start = timer.getNowMicroTime();
			timer.setMicroTimer(TIMER_PLAY, start);
			timer.startPlayClock(start, 100_000L, 100);

			CountDownLatch aEntered = new CountDownLatch(1);
			CountDownLatch releaseA = new CountDownLatch(1);
			CountDownLatch bDone = new CountDownLatch(1);
			AtomicInteger inFlight = new AtomicInteger();
			AtomicInteger maxConcurrent = new AtomicInteger();
			List<String> events = Collections.synchronizedList(new ArrayList<>());

			AudioDriver sharedDriver = blockingDriver(aEntered, releaseA, bDone, 1, 101, inFlight, maxConcurrent, events);
			ReentrantLock sharedGate = new ReentrantLock();
			KeySoundProcessor procA = new KeySoundProcessor(
					sharedDriver, timer, () -> 100, () -> 1.0, sharedGate, null);
			KeySoundProcessor procB = new KeySoundProcessor(
					sharedDriver, timer, () -> 100, () -> 1.0, sharedGate, null);

			procA.startBGPlay(buildModelWithBgNotes(new long[] { 0L, 1_000L }, new int[] { 1, 2 }), 0L);
			Thread threadA = procA.currentThreadForTest();
			check(aEntered.await(1, TimeUnit.SECONDS), "cross-instance: procA must enter play(1)");

			procA.stopBGPlay();
			procB.startBGPlay(buildModelWithBgNotes(new long[] { 0L }, new int[] { 101 }), 0L);
			Thread threadB = procB.currentThreadForTest();
			Thread.sleep(80);
			check(events.equals(List.of("start1")), "cross-instance: procB must wait on shared playGate: " + events);

			releaseA.countDown();
			check(bDone.await(2, TimeUnit.SECONDS), "cross-instance: procB must play after procA releases");
			threadA.join(500);
			threadB.join(500);
			check(!threadA.isAlive() && !threadB.isAlive(), "cross-instance threads must finish cleanly");
			check(maxConcurrent.get() == 1, "cross-instance maxConcurrent must be 1");
			check(events.equals(List.of("start1", "end1", "start101", "end101")),
					"cross-instance exact order: " + events);
		}
	}

	private static void testPlayGateContentionAndRewindSemantics() throws Exception {
		String prevAudioDiag = System.getProperty(AUDIO_DIAGNOSTICS_PROPERTY);
		System.setProperty(AUDIO_DIAGNOSTICS_PROPERTY, "true");
		try {
			verifyPlayGateContentionDelayRecorded();
			verifyPlayGateRewindPreventsEarlyDispatch();
			verifyMidTimelineRewindNeverReplaysNote0();
			verifyStopDuringPostPlayGateClockReadSuppressesPlayAndStats();
		} finally {
			restoreProperty(AUDIO_DIAGNOSTICS_PROPERTY, prevAudioDiag);
		}
	}

	private static void verifyPlayGateContentionDelayRecorded() throws Exception {
		ReentrantLock playGate = new ReentrantLock();
		AtomicLong playMicro = new AtomicLong(1_000_000L);
		AtomicLong playedAtMicro = new AtomicLong(-1L);
		CountDownLatch played = new CountDownLatch(1);
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			playedAtMicro.set(playMicro.get());
			played.countDown();
		});
		KeySoundProcessor proc = new KeySoundProcessor(
				driver,
				() -> {
					long pm = playMicro.get();
					return new PlayClockSnapshot(pm, 100, 1L, 1_000_000_000L + pm * 1000L, true);
				},
				() -> 1.0,
				playGate,
				null);

		playGate.lock();
		KeySoundProcessor.AutoplayThread t = null;
		boolean unlocked = false;
		try {
			proc.startBGPlay(buildModelWithBgNotes(new long[] { 1_000_000L }, new int[] { 42 }), 0L);
			t = proc.currentThreadForTest();
			awaitLockWaiter(playGate, "playGate contention: AutoplayThread must queue on playGate");
			// Clock advances +100ms while playGate is held by another thread
			playMicro.set(1_100_000L);
			playGate.unlock();
			unlocked = true;

			check(played.await(2, TimeUnit.SECONDS), "playGate contention: note must play after release");
			t.join(1000);
			check(!t.isAlive(), "playGate contention: AutoplayThread must exit cleanly");
			check(playedAtMicro.get() == 1_100_000L,
					"playGate contention: audio.play must run at 1_100_000us, got " + playedAtMicro.get());

			BgmDispatchSummary summary = proc.lastDispatchSummaryForTest();
			check(summary != null, "playGate contention: diagnostics summary must be present");
			check(summary.timelines() == 1L && summary.notes() == 1L && summary.count() == 1L,
					"playGate contention counts mismatch: " + summary);
			check(summary.maxUs() >= 100_000L && summary.meanUs() >= 100_000.0,
					"playGate contention delay must be captured in meanUs/maxUs (>=100000us): " + summary);
			check(summary.over1ms() == 1L && summary.over5ms() == 1L && summary.earlyCount() == 0L,
					"playGate contention threshold counters mismatch: " + summary);
		} finally {
			if (!unlocked) {
				playGate.unlock();
			}
			proc.stopBGPlay();
			if (t != null) {
				t.join(1000);
			}
		}
	}

	private static void verifyPlayGateRewindPreventsEarlyDispatch() throws Exception {
		ReentrantLock playGate = new ReentrantLock();
		AtomicLong playMicro = new AtomicLong(1_000_000L);
		AtomicLong epoch = new AtomicLong(1L);
		AtomicLong wallNanos = new AtomicLong(10_000_000_000L);
		List<Long> playedTimes = Collections.synchronizedList(new ArrayList<>());
		CountDownLatch played = new CountDownLatch(1);
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			playedTimes.add(playMicro.get());
			played.countDown();
		});
		KeySoundProcessor proc = new KeySoundProcessor(
				driver,
				() -> new PlayClockSnapshot(playMicro.get(), 100, epoch.get(), wallNanos.get(), true),
				() -> 1.0,
				playGate,
				() -> new HighResPacer() {
					@Override
					public void waitUntil(long deadlineNanos, BooleanSupplier stopping) {
						if (!stopping.getAsBoolean()) {
							LockSupport.parkNanos(5_000_000L);
						}
					}

					@Override
					public void close() {
					}
				});

		playGate.lock();
		KeySoundProcessor.AutoplayThread t = null;
		boolean unlocked = false;
		try {
			proc.startBGPlay(buildModelWithBgNotes(new long[] { 1_000_000L }, new int[] { 55 }), 0L);
			t = proc.currentThreadForTest();
			awaitLockWaiter(playGate, "playGate rewind: AutoplayThread must queue on playGate");

			// Rewind play clock to 0 with new epoch before releasing playGate
			playMicro.set(0L);
			epoch.incrementAndGet();
			proc.notifyPlayClockChanged();
			playGate.unlock();
			unlocked = true;

			Thread.sleep(60);
			check(playedTimes.isEmpty(),
					"playGate rewind: 0 notes may dispatch while clock is rewound to 0, got " + playedTimes);
			check(t.isAlive(), "playGate rewind: thread must stay alive waiting for target time");

			// Advance clock back to target 1_000_000us -> note dispatches cleanly
			playMicro.set(1_000_000L);
			wallNanos.addAndGet(1_000_000_000L);
			proc.notifyPlayClockChanged();
			check(played.await(2, TimeUnit.SECONDS),
					"playGate rewind: note must dispatch once clock reaches 1_000_000us again");
			t.join(1000);
			check(!t.isAlive(), "playGate rewind: thread must exit cleanly after dispatch");
			check(playedTimes.equals(List.of(1_000_000L)),
					"playGate rewind: expected single dispatch at 1_000_000us, got " + playedTimes);

			BgmDispatchSummary summary = proc.lastDispatchSummaryForTest();
			check(summary != null && summary.timelines() == 1L && summary.notes() == 1L
					&& summary.count() == 1L && summary.earlyCount() == 0L && summary.maxUs() == 0L,
					"playGate rewind summary mismatch: " + summary);
		} finally {
			if (!unlocked) {
				playGate.unlock();
			}
			proc.stopBGPlay();
			if (t != null) {
				t.join(1000);
			}
		}
	}

	private static void verifyMidTimelineRewindNeverReplaysNote0() throws Exception {
		BMSModel model = new BMSModel();
		model.setMode(Mode.BEAT_7K);
		TimeLine tl = new TimeLine(0, 1_000_000L, 8);
		tl.addBackGroundNote(new NormalNote(10));
		tl.addBackGroundNote(new NormalNote(20));
		model.setAllTimeLine(new TimeLine[] { tl });

		AtomicLong playMicro = new AtomicLong(1_000_000L);
		AtomicLong epoch = new AtomicLong(1L);
		AtomicLong wallNanos = new AtomicLong(20_000_000_000L);
		List<Integer> playedWavs = Collections.synchronizedList(new ArrayList<>());
		List<Long> playedTimes = Collections.synchronizedList(new ArrayList<>());
		CountDownLatch note0Played = new CountDownLatch(1);
		CountDownLatch note1Played = new CountDownLatch(1);
		final KeySoundProcessor[] procRef = new KeySoundProcessor[1];

		AudioDriver driver = stubAudio((n, v, p, b) -> {
			playedWavs.add(n.getWav());
			playedTimes.add(playMicro.get());
			if (n.getWav() == 10) {
				// Rewind clock between note 0 and note 1 of the SAME TimeLine
				playMicro.set(0L);
				epoch.incrementAndGet();
				procRef[0].notifyPlayClockChanged();
				note0Played.countDown();
			} else if (n.getWav() == 20) {
				note1Played.countDown();
			}
		});

		KeySoundProcessor proc = new KeySoundProcessor(
				driver,
				() -> new PlayClockSnapshot(playMicro.get(), 100, epoch.get(), wallNanos.get(), true),
				() -> 1.0,
				new ReentrantLock(),
				() -> new HighResPacer() {
					@Override
					public void waitUntil(long deadlineNanos, BooleanSupplier stopping) {
						if (!stopping.getAsBoolean()) {
							LockSupport.parkNanos(5_000_000L);
						}
					}

					@Override
					public void close() {
					}
				});
		procRef[0] = proc;

		proc.startBGPlay(model, 0L);
		KeySoundProcessor.AutoplayThread t = proc.currentThreadForTest();
		try {
			check(note0Played.await(2, TimeUnit.SECONDS), "mid-timeline rewind: note 0 must dispatch");
			Thread.sleep(60);
			check(playedWavs.equals(List.of(10)),
					"mid-timeline rewind: note 1 must not fire while rewound and note 0 must not replay: " + playedWavs);
			check(t.isAlive(), "mid-timeline rewind: thread must keep waiting for note 1");

			// Advance clock past target again -> ONLY note 1 dispatches (note 0 never replayed)
			playMicro.set(1_000_500L);
			wallNanos.addAndGet(1_000_500_000L);
			proc.notifyPlayClockChanged();
			check(note1Played.await(2, TimeUnit.SECONDS),
					"mid-timeline rewind: note 1 must dispatch once clock reaches target again");
			t.join(1000);
			check(!t.isAlive(), "mid-timeline rewind: thread must exit cleanly after note 1");
			check(playedWavs.equals(List.of(10, 20)),
					"mid-timeline rewind: note 0 must never be replayed, expected [10, 20], got " + playedWavs);
			check(playedTimes.equals(List.of(1_000_000L, 1_000_500L)),
					"mid-timeline rewind dispatch times mismatch: " + playedTimes);

			BgmDispatchSummary summary = proc.lastDispatchSummaryForTest();
			check(summary != null && summary.timelines() == 1L && summary.notes() == 2L
					&& summary.count() == 1L && summary.earlyCount() == 0L,
					"mid-timeline rewind summary mismatch: " + summary);
		} finally {
			proc.stopBGPlay();
			t.join(1000);
		}
	}

	private static void verifyStopDuringPostPlayGateClockReadSuppressesPlayAndStats() throws Exception {
		ReentrantLock playGate = new ReentrantLock();
		AtomicInteger reads = new AtomicInteger();
		AtomicInteger plays = new AtomicInteger();
		AtomicBoolean heldGateOnSecondRead = new AtomicBoolean();
		CountDownLatch secondReadEntered = new CountDownLatch(1);
		CountDownLatch releaseSecondRead = new CountDownLatch(1);
		AudioDriver driver = stubAudio((n, v, p, b) -> plays.incrementAndGet());

		KeySoundProcessor proc = new KeySoundProcessor(
				driver,
				() -> {
					if (reads.incrementAndGet() == 2) {
						heldGateOnSecondRead.set(playGate.isHeldByCurrentThread());
						secondReadEntered.countDown();
						while (releaseSecondRead.getCount() > 0) {
							try {
								releaseSecondRead.await(5, TimeUnit.SECONDS);
							} catch (InterruptedException ignored) {
							}
						}
					}
					return new PlayClockSnapshot(1_000_000L, 100, 1L, 2_000_000_000L, true);
				},
				() -> 1.0,
				playGate,
				null);

		proc.startBGPlay(buildModelWithBgNotes(new long[] { 1_000_000L }, new int[] { 99 }), 0L);
		KeySoundProcessor.AutoplayThread t = proc.currentThreadForTest();
		try {
			check(secondReadEntered.await(2, TimeUnit.SECONDS),
					"stop during post-playGate clock read: AutoplayThread must reach 2nd clock read");
			check(heldGateOnSecondRead.get(),
					"stop during post-playGate clock read: 2nd clock read must occur while holding playGate");
			proc.stopBGPlay();
			releaseSecondRead.countDown();
			t.join(1000);
			check(!t.isAlive(), "stop during post-playGate clock read: worker must exit cleanly");
			check(!playGate.isLocked(), "stop during post-playGate clock read: playGate must be unlocked via finally");
			check(plays.get() == 0,
					"stop during post-playGate clock read: expected 0 plays, got " + plays.get());
			BgmDispatchSummary summary = proc.lastDispatchSummaryForTest();
			check(summary != null && summary.timelines() == 0L && summary.notes() == 0L && summary.count() == 0L,
					"stop during post-playGate clock read: expected 0 timelines/notes/count, got " + summary);
		} finally {
			releaseSecondRead.countDown();
			proc.stopBGPlay();
			t.join(1000);
		}
	}

	private static void awaitLockWaiter(ReentrantLock lock, String failureMsg) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
		while (!lock.hasQueuedThreads() && System.nanoTime() < deadline) {
			Thread.sleep(1);
		}
		check(lock.hasQueuedThreads(), failureMsg);
	}

	private static void testOptInBgmDispatchDiagnostics() throws Exception {
		List<String> logMessages = Collections.synchronizedList(new ArrayList<>());
		Handler handler = new Handler() {
			@Override public void publish(LogRecord record) {
				if (record != null && record.getMessage() != null) {
					logMessages.add(record.getMessage());
				}
			}
			@Override public void flush() {}
			@Override public void close() {}
		};
		Logger global = Logger.getGlobal();
		global.addHandler(handler);
		try {
			// 1) Disabled: no summary recorded, zero BGM dispatch log lines
			System.clearProperty(AUDIO_DIAGNOSTICS_PROPERTY);
			logMessages.clear();
			{
				AudioDriver driver = stubAudio((n, v, p, b) -> {});
				PlayClockSnapshot fixed = new PlayClockSnapshot(50_000L, 100, 1L, 1_000_000_000L, true);
				KeySoundProcessor proc = new KeySoundProcessor(driver, () -> fixed, () -> 1.0, new ReentrantLock(), null);
				proc.startBGPlay(buildModelWithBgNotes(new long[] { 10_000L, 20_000L }, new int[] { 1, 2 }), 0L);
				KeySoundProcessor.AutoplayThread t = proc.currentThreadForTest();
				t.join(1000);
				check(!t.isAlive(), "disabled diag thread must exit");
				check(proc.lastDispatchSummaryForTest() == null && t.dispatchSummaryForTest() == null,
						"disabled audioDiagnostics must allocate/store no BgmDispatchSummary");
				check(countMatching(logMessages, "BGM dispatch diagnostics") == 0,
						"disabled audioDiagnostics must emit zero BGM log lines: " + logMessages);
			}

			// 2) Enabled + deterministic realtime lateness stats (3 timelines, 4 notes: +200us, +1500us, +6000us)
			System.setProperty(AUDIO_DIAGNOSTICS_PROPERTY, "true");
			logMessages.clear();
			{
				BMSModel model = new BMSModel();
				model.setMode(Mode.BEAT_7K);
				TimeLine tl0 = new TimeLine(0, 10_000L, 8);
				tl0.addBackGroundNote(new NormalNote(1));
				TimeLine tl1 = new TimeLine(1, 20_000L, 8);
				tl1.addBackGroundNote(new NormalNote(2));
				tl1.addBackGroundNote(new NormalNote(3));
				TimeLine tl2 = new TimeLine(2, 30_000L, 8);
				tl2.addBackGroundNote(new NormalNote(4));
				model.setAllTimeLine(new TimeLine[] { tl0, tl1, tl2 });

				AtomicLong currentPlayMicro = new AtomicLong(10_200L);
				AudioDriver driver = stubAudio((n, v, p, b) -> {
					if (n.getWav() == 1) {
						currentPlayMicro.set(21_500L);
					} else if (n.getWav() == 3) {
						currentPlayMicro.set(36_000L);
					}
				});
				KeySoundProcessor proc = new KeySoundProcessor(
						driver,
						() -> {
							long pm = currentPlayMicro.get();
							return new PlayClockSnapshot(pm, 100, 1L, 1_000_000_000L + pm * 1000L, true);
						},
						() -> 1.0,
						new ReentrantLock(),
						null);
				proc.startBGPlay(model, 0L);
				KeySoundProcessor.AutoplayThread t = proc.currentThreadForTest();
				t.join(1000);
				check(!t.isAlive(), "enabled realtime diag thread must exit");

				BgmDispatchSummary summary = proc.lastDispatchSummaryForTest();
				check(summary != null && summary.equals(t.dispatchSummaryForTest()),
						"enabled audioDiagnostics must expose BgmDispatchSummary");
				check(summary.timelines() == 3L, "timelines expected 3, got " + summary.timelines());
				check(summary.notes() == 4L, "notes expected 4, got " + summary.notes());
				check(summary.count() == 3L, "realtime count expected 3, got " + summary.count());
				check(Math.abs(summary.meanUs() - ((200.0 + 1500.0 + 6000.0) / 3.0)) < 0.001,
						"meanUs mismatch: " + summary.meanUs());
				check(summary.maxUs() == 6000L, "maxUs expected 6000, got " + summary.maxUs());
				check(summary.p95UpperUs() == 8192L, "p95UpperUs expected 8192, got " + summary.p95UpperUs());
				check(summary.over1ms() == 2L, "over1ms expected 2, got " + summary.over1ms());
				check(summary.over5ms() == 1L, "over5ms expected 1, got " + summary.over5ms());
				check(summary.earlyCount() == 0L, "earlyCount expected 0, got " + summary.earlyCount());

				List<String> bgmLines = matchingLines(logMessages, "BGM dispatch diagnostics");
				check(bgmLines.size() == 1, "expected exactly 1 BGM diagnostics log line, got " + bgmLines.size());
				String line = bgmLines.get(0);
				check(line.contains("[softwareDispatchOnly=true, hardwareLatencyMeasured=false, latenessUnit=chartMicros]"),
						"missing honest telemetry tags: " + line);
				check(line.contains("timelines=3, notes=4, count=3") && line.contains("maxUs=6000")
						&& line.contains("p95UpperUs=8192") && line.contains("over1ms=2")
						&& line.contains("over5ms=1") && line.contains("earlyCount=0"),
						"unexpected BGM diagnostics log contents: " + line);
			}

			// 3) Enabled + non-realtime fallback: counts timelines/notes but count=0 for realtime lateness
			logMessages.clear();
			{
				AudioDriver driver = stubAudio((n, v, p, b) -> {});
				PlayClockSnapshot nonRealtime = new PlayClockSnapshot(50_000L, 100, 0L, 1_000_000_000L, false);
				KeySoundProcessor proc = new KeySoundProcessor(driver, () -> nonRealtime, () -> 1.0, new ReentrantLock(), null);
				proc.startBGPlay(buildModelWithBgNotes(new long[] { 10_000L, 20_000L }, new int[] { 1, 2 }), 0L);
				KeySoundProcessor.AutoplayThread t = proc.currentThreadForTest();
				t.join(1000);
				BgmDispatchSummary summary = proc.lastDispatchSummaryForTest();
				check(summary != null && summary.timelines() == 2L && summary.notes() == 2L && summary.count() == 0L,
						"non-realtime diagnostics summary mismatch: " + summary);
				check(countMatching(logMessages, "BGM dispatch diagnostics") == 1,
						"non-realtime diagnostics must still log one summary line on exit");
			}
		} finally {
			global.removeHandler(handler);
			System.clearProperty(AUDIO_DIAGNOSTICS_PROPERTY);
		}
	}

	private static AudioDriver blockingDriver(
			CountDownLatch aEntered,
			CountDownLatch releaseA,
			CountDownLatch finalDone,
			int blockWavId,
			int finalWavId,
			AtomicInteger inFlight,
			AtomicInteger maxConcurrent,
			List<String> events) {
		return stubAudio((n, v, p, b) -> {
			int cur = inFlight.incrementAndGet();
			maxConcurrent.accumulateAndGet(cur, Math::max);
			int id = n.getWav();
			events.add("start" + id);
			try {
				if (id == blockWavId) {
					aEntered.countDown();
					while (releaseA.getCount() > 0) {
						try {
							releaseA.await(5, TimeUnit.SECONDS);
						} catch (InterruptedException ignored) {
						}
					}
				}
			} finally {
				events.add("end" + id);
				inFlight.decrementAndGet();
				if (id == finalWavId) {
					finalDone.countDown();
				}
			}
		});
	}

	private static BMSModel buildModelWithBgNotes(long[] microTimes, int[] wavIds) {
		BMSModel model = new BMSModel();
		model.setMode(Mode.BEAT_7K);
		TimeLine[] tls = new TimeLine[microTimes.length];
		for (int i = 0; i < microTimes.length; i++) {
			TimeLine tl = new TimeLine(i, microTimes[i], 8);
			tl.addBackGroundNote(new NormalNote(wavIds[i]));
			tls[i] = tl;
		}
		model.setAllTimeLine(tls);
		return model;
	}

	private static AudioDriver stubAudio(PlayObserver observer) {
		return (AudioDriver) Proxy.newProxyInstance(
				AudioDriver.class.getClassLoader(),
				new Class<?>[] { AudioDriver.class },
				(proxy, method, args) -> {
					if ("play".equals(method.getName()) && args != null && args.length == 4 && args[0] instanceof Note n) {
						observer.onPlay(n, (Float) args[1], (Integer) args[2], (AudioBus) args[3]);
						return null;
					}
					Class<?> rt = method.getReturnType();
					if (rt == boolean.class) return false;
					if (rt == int.class) return 0;
					if (rt == float.class) return 0f;
					if (rt == long.class) return 0L;
					return null;
				});
	}

	private static List<String> matchingLines(List<String> lines, String needle) {
		List<String> out = new ArrayList<>();
		synchronized (lines) {
			for (String line : lines) {
				if (line.contains(needle)) {
					out.add(line);
				}
			}
		}
		return out;
	}

	private static int countMatching(List<String> lines, String needle) {
		return matchingLines(lines, needle).size();
	}

	private static void restoreProperty(String key, String value) {
		if (value == null) {
			System.clearProperty(key);
		} else {
			System.setProperty(key, value);
		}
	}

	private static void check(boolean cond, String msg) {
		if (!cond) {
			throw new AssertionError(msg);
		}
	}
}
