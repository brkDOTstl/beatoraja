package bms.player.beatoraja.play;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import bms.model.BMSModel;
import bms.model.BMSModelUtils;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.Note;
import bms.model.TimeLine;
import bms.player.beatoraja.audio.AudioBus;
import bms.player.beatoraja.audio.AudioDriver;

/**
 * Verifies Phase 4A-2 KeySoundProcessor BGM AutoplayThread lifecycle:
 * 1) Empty BGM & all-notes-before-starttime charts exit immediately;
 * 2) Normal chart dispatches all BG notes and exits immediately after the last BG note
 *    (eliminating the 5-second TIME_MARGIN busy-spin);
 * 3) Long gap (30s) wakes immediately via interrupt() on stopBGPlay();
 * 4) Stop mid-burst inside a single TimeLine halts inner loop immediately;
 * 5) Quick restart stops prior thread cleanly with isolated stop flags;
 * 6) Rate-changed chart dispatches at scaled times and exits promptly.
 */
public final class Phase4A2KeySoundProcessorTest {

	@FunctionalInterface
	private interface PlayObserver {
		void onPlay(Note n, float volume, int pitch, AudioBus bus);
	}

	public static void main(String[] args) throws Exception {
		verifyEmptyAndPastStartExitImmediately();
		verifyImmediateExitAfterLastBgNoteNoSpin();
		verifyLongGapStopWakesImmediately();
		verifyStopMidBurstHaltsInnerLoop();
		verifyQuickRestartIsolation();
		verifyRateChangeSchedule();
		System.out.println("Phase4A2KeySoundProcessorTest passed");
	}

	private static void verifyEmptyAndPastStartExitImmediately() throws Exception {
		AtomicInteger played = new AtomicInteger();
		AudioDriver driver = stubAudio((n, v, p, b) -> played.incrementAndGet());
		AtomicLong clock = new AtomicLong(0);
		KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0f);

		// Empty BGM chart
		BMSModel empty = buildModelWithBgNotes(new long[0], new int[0]);
		proc.startBGPlay(empty, 0);
		Thread t = proc.currentThreadForTest();
		t.join(500);
		check(!t.isAlive() && played.get() == 0, "empty BGM thread must exit immediately");

		// All BG notes earlier than starttime
		BMSModel earlier = buildModelWithBgNotes(new long[] { 100_000L, 200_000L }, new int[] { 1, 2 });
		proc.startBGPlay(earlier, 500_000L);
		t = proc.currentThreadForTest();
		t.join(500);
		check(!t.isAlive() && played.get() == 0, "past-starttime BGM thread must exit immediately");
	}

	private static void verifyImmediateExitAfterLastBgNoteNoSpin() throws Exception {
		List<Integer> wavIds = Collections.synchronizedList(new ArrayList<>());
		CountDownLatch done = new CountDownLatch(2);
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			check(b == AudioBus.BG, "must dispatch on AudioBus.BG");
			wavIds.add(n.getWav());
			done.countDown();
		});
		// Clock stays at 150_000 us (well before lasttime = 100_000 + 5_000_000 TIME_MARGIN!)
		AtomicLong clock = new AtomicLong(150_000L);
		KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 0.8f);

		BMSModel model = buildModelWithBgNotes(new long[] { 50_000L, 100_000L }, new int[] { 10, 20 });
		proc.startBGPlay(model, 0L);
		Thread t = proc.currentThreadForTest();
		check(done.await(1, TimeUnit.SECONDS), "both BG notes must be dispatched");
		t.join(500);
		check(!t.isAlive(), "AutoplayThread must exit immediately after last BG note without waiting 5s TIME_MARGIN");
		check(wavIds.equals(List.of(10, 20)), "exact dispatch order preserved: " + wavIds);
	}

	private static void verifyLongGapStopWakesImmediately() throws Exception {
		CountDownLatch firstPlayed = new CountDownLatch(1);
		AtomicInteger totalPlayed = new AtomicInteger();
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			totalPlayed.incrementAndGet();
			firstPlayed.countDown();
		});
		AtomicLong clock = new AtomicLong(10_000L);
		KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0f);

		// Second note is 30 seconds in the future
		BMSModel model = buildModelWithBgNotes(new long[] { 0L, 30_000_000L }, new int[] { 1, 2 });
		proc.startBGPlay(model, 0L);
		Thread t = proc.currentThreadForTest();
		check(firstPlayed.await(1, TimeUnit.SECONDS), "first BG note must play");
		Thread.sleep(30); // let thread enter 30s sleep

		long t0 = System.nanoTime();
		proc.stopBGPlay();
		t.join(500);
		long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
		check(!t.isAlive() && elapsedMs < 500, "stopBGPlay must wake 30s sleep immediately: elapsedMs=" + elapsedMs);
		check(totalPlayed.get() == 1, "second note must not play after stop");
	}

	private static void verifyStopMidBurstHaltsInnerLoop() throws Exception {
		AtomicInteger played = new AtomicInteger();
		final KeySoundProcessor[] procRef = new KeySoundProcessor[1];
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			if (played.incrementAndGet() == 1) {
				procRef[0].stopBGPlay();
			}
		});
		AtomicLong clock = new AtomicLong(1_000_000L);
		KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0f);
		procRef[0] = proc;

		// 50 BG notes on the SAME timeline
		BMSModel model = new BMSModel();
		model.setMode(Mode.BEAT_7K);
		TimeLine tl = new TimeLine(0.0, 100_000L, 8);
		for (int i = 0; i < 50; i++) {
			tl.addBackGroundNote(new NormalNote(i));
		}
		model.setAllTimeLine(new TimeLine[] { tl });

		proc.startBGPlay(model, 0L);
		Thread t = proc.currentThreadForTest();
		if (t != null) t.join(500);
		check(played.get() == 1, "inner BG note burst loop must stop immediately on stopBGPlay: played=" + played.get());
	}

	private static void verifyQuickRestartIsolation() throws Exception {
		CountDownLatch songAFirst = new CountDownLatch(1);
		CountDownLatch songBDone = new CountDownLatch(2);
		List<Integer> songBIds = Collections.synchronizedList(new ArrayList<>());
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			if (n.getWav() < 100) {
				songAFirst.countDown();
			} else {
				songBIds.add(n.getWav());
				songBDone.countDown();
			}
		});
		AtomicLong clock = new AtomicLong(10_000L);
		KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0f);

		BMSModel songA = buildModelWithBgNotes(new long[] { 0L, 30_000_000L }, new int[] { 1, 2 });
		proc.startBGPlay(songA, 0L);
		Thread threadA = proc.currentThreadForTest();
		check(songAFirst.await(1, TimeUnit.SECONDS), "song A first note played");

		// Quick restart with song B while song A is sleeping
		BMSModel songB = buildModelWithBgNotes(new long[] { 0L, 5_000L }, new int[] { 101, 102 });
		proc.startBGPlay(songB, 0L);
		Thread threadB = proc.currentThreadForTest();

		threadA.join(500);
		check(!threadA.isAlive(), "old song A thread must be stopped on restart");
		check(songBDone.await(1, TimeUnit.SECONDS), "new song B must play all its notes");
		threadB.join(500);
		check(!threadB.isAlive(), "song B thread must finish cleanly");
		check(songBIds.equals(List.of(101, 102)), "song B notes intact: " + songBIds);
	}

	private static void verifyRateChangeSchedule() throws Exception {
		BMSModel model = buildModelWithBgNotes(new long[] { 300_000L, 600_000L }, new int[] { 7, 8 });
		BMSModelUtils.changeFrequency(model, 2.0f); // times halve to 150_000 and 300_000

		List<Integer> played = Collections.synchronizedList(new ArrayList<>());
		CountDownLatch first = new CountDownLatch(1);
		CountDownLatch both = new CountDownLatch(2);
		AudioDriver driver = stubAudio((n, v, p, b) -> {
			played.add(n.getWav());
			first.countDown();
			both.countDown();
		});
		AtomicLong clock = new AtomicLong(200_000L); // past 150ms, before 300ms
		KeySoundProcessor proc = new KeySoundProcessor(driver, clock::get, () -> 1.0f);
		proc.startBGPlay(model, 0L);
		Thread t = proc.currentThreadForTest();

		check(first.await(1, TimeUnit.SECONDS), "first rate-scaled note must play at 200ms");
		Thread.sleep(30);
		check(played.equals(List.of(7)), "second rate-scaled note must wait until 300ms: " + played);

		clock.set(310_000L);
		check(both.await(1, TimeUnit.SECONDS), "second rate-scaled note must play once clock passes 300ms");
		t.join(500);
		check(!t.isAlive() && played.equals(List.of(7, 8)), "rate-changed thread exits cleanly after last note");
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

	private static void check(boolean cond, String msg) {
		if (!cond) throw new AssertionError(msg);
	}
}
