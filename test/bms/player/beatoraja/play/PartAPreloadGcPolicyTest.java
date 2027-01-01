package bms.player.beatoraja.play;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.audio.AbstractAudioDriver;
import bms.player.beatoraja.audio.AudioDriver;
import bms.player.beatoraja.audio.PartAAudioMixerAndDriverTest;
import bms.player.beatoraja.song.SongResources;

/**
 * Verifies BMSPlayer preload GC policy (eviction/pressure-gated + non-blocking background reclaim):
 * - Clean fresh-song load with 0 evictions/orphans and quick/cache-hit retries skip GC completely;
 * - Cache evictions set pending state; threshold=0 consumes immediately, while non-zero thresholds
 *   defer without losing accumulated pressure until met;
 * - playPreloadGc=false skips GC WITHOUT consuming/losing pending eviction state;
 * - playPreloadGc=sync selects legacy synchronous mode; default/auto selects non-blocking coalesced
 *   background reclamation;
 * - Non-AbstractAudioDriver or null driver falls back safely to the boolean enabled flag.
 */
public final class PartAPreloadGcPolicyTest {

	public static void main(String[] args) throws Exception {
		verifyNonAbstractAndNullFallback();
		verifySongLoadRetryEvictionThresholdAndDisabledPreservation();
		verifyBackgroundReclaimNonBlockingAndCoalescing();
		System.out.println("PartAPreloadGcPolicyTest passed");
	}

	private static void verifyNonAbstractAndNullFallback() {
		AudioDriver nonAbstract = (AudioDriver) Proxy.newProxyInstance(
				AudioDriver.class.getClassLoader(),
				new Class<?>[] { AudioDriver.class },
				(proxy, method, args) -> {
					Class<?> rt = method.getReturnType();
					if (rt == boolean.class) return false;
					if (rt == int.class) return 0;
					if (rt == float.class) return 0f;
					if (rt == long.class) return 0L;
					return null;
				});
		check(BMSPlayer.shouldRunPreloadGc(true, null, 0L), "null driver + enabled=true runs GC");
		check(!BMSPlayer.shouldRunPreloadGc(false, null, 0L), "null driver + enabled=false skips GC");
		check(BMSPlayer.shouldRunPreloadGc(true, nonAbstract, 0L), "non-AbstractAudioDriver + enabled=true runs GC");
		check(!BMSPlayer.shouldRunPreloadGc(false, nonAbstract, 0L), "non-AbstractAudioDriver + enabled=false skips GC");
		check(BMSPlayer.isPlayPreloadGcEnabled(null), "null property defaults to enabled");
		check(BMSPlayer.isPlayPreloadGcEnabled("true"), "true enables preload GC");
		check(BMSPlayer.isPlayPreloadGcEnabled("sync"), "sync enables preload GC");
		check(BMSPlayer.isPlayPreloadGcSyncMode("sync"), "sync selects synchronous mode");
		check(!BMSPlayer.isPlayPreloadGcSyncMode("true"), "true selects async mode");
		check(!BMSPlayer.isPlayPreloadGcEnabled("false"), "false disables preload GC");
		check(!BMSPlayer.isPlayPreloadGcEnabled("off"), "off disables preload GC");
	}

	private static void verifySongLoadRetryEvictionThresholdAndDisabledPreservation() throws Exception {
		Path dir = Files.createTempDirectory("parta-bmsplayer-gc-");
		try {
			Path chartA = dir.resolve("a.bms");
			Path chartB = dir.resolve("b.bms");
			Path chartC = dir.resolve("c.bms");
			Files.writeString(chartA, "#PLAYER 1\n");
			Files.writeString(chartB, "#PLAYER 1\n");
			Files.writeString(chartC, "#PLAYER 1\n");
			Files.write(dir.resolve("a.wav"), new byte[] { 1, 2, 3 });
			Files.write(dir.resolve("b.wav"), new byte[] { 4, 5, 6 });
			Files.write(dir.resolve("c.wav"), new byte[] { 7, 8, 9 });

			BMSModel modelA = singleWavModel("a.wav");
			BMSModel modelB = singleWavModel("b.wav");
			BMSModel modelC = singleWavModel("c.wav");

			AbstractAudioDriver<?> driver = PartAAudioMixerAndDriverTest.createHeadlessTestDriver(2);

			// 1) Clean driver (no decode/eviction yet) -> skip GC
			check(!BMSPlayer.shouldRunPreloadGc(true, driver, 0L), "fresh driver with no load skips GC");

			// 2) Clean fresh song A load (0 evictions, 0 orphaned direct buffers) -> skip GC!
			driver.setModel(modelA, SongResources.local(chartA));
			check(!BMSPlayer.shouldRunPreloadGc(true, driver, 0L),
					"clean fresh song A decode with 0 evictions must skip preload GC");

			// 3) Quick-retry (same song without setModel, mirroring reloadBMSFile) -> skip GC
			check(!BMSPlayer.shouldRunPreloadGc(true, driver, 0L), "quick-retry without setModel must skip preload GC");

			// 4) 100% cache-hit reload of song A (0 new decodes, 0 evictions) -> skip GC
			driver.setModel(modelA, SongResources.local(chartA));
			check(!BMSPlayer.shouldRunPreloadGc(true, driver, 0L),
					"100% cache-hit reload with 0 evictions must skip preload GC");

			// 5) Song switch A -> B (maxgen=2 ages A from gen 1 -> 2 without evicting yet) -> skip GC
			driver.setModel(modelB, SongResources.local(chartB));
			check(!BMSPlayer.shouldRunPreloadGc(true, driver, 0L),
					"song B load before A reaches maxgen eviction must skip preload GC");

			// 6) Song switch B -> C evicts A!
			//    While enabled=false: must skip WITHOUT consuming eviction state!
			driver.setModel(modelC, SongResources.local(chartC));
			check(!BMSPlayer.shouldRunPreloadGc(false, driver, 0L),
					"enabled=false must skip preload GC even after eviction");
			//    With an unreachable high threshold: must defer WITHOUT losing pending eviction state!
			check(!BMSPlayer.shouldRunPreloadGc(true, driver, Long.MAX_VALUE / 4),
					"eviction below high direct-byte threshold must defer without consuming pending flag");
			//    With threshold=0: consumes preserved pending eviction state once!
			check(BMSPlayer.shouldRunPreloadGc(true, driver, 0L),
					"preserved eviction flag must trigger preload GC when threshold is reached");
			check(!BMSPlayer.shouldRunPreloadGc(true, driver, 0L),
					"eviction flag cleared after consumption");

			// 7) Cache-eviction-only (disposeOld evicts aged entry with 0 new decodes) -> triggers at threshold=0
			driver.disposeOld(); // evicts B (gen 2) and ages C (1 -> 2)
			check(BMSPlayer.shouldRunPreloadGc(true, driver, 0L),
					"cache eviction alone must trigger preload GC when threshold met");
			check(!BMSPlayer.shouldRunPreloadGc(true, driver, 0L),
					"eviction flag cleared after consume");
			driver.disposeOld(); // evicts C (gen 2)
			check(BMSPlayer.shouldRunPreloadGc(true, driver, 0L),
					"second disposeOld evicting C must also trigger preload GC at threshold=0");
			check(!BMSPlayer.shouldRunPreloadGc(true, driver, 0L),
					"eviction flag cleared after second consume");

			// 8) Verify System property parsing pattern (-Dbeatoraja.playPreloadGc=false & threshold=0)
			String prevMode = System.getProperty(BMSPlayer.PLAY_PRELOAD_GC_PROPERTY);
			String prevThresh = System.getProperty(BMSPlayer.PLAY_PRELOAD_GC_DIRECT_THRESHOLD_MB_PROPERTY);
			try {
				System.setProperty(BMSPlayer.PLAY_PRELOAD_GC_DIRECT_THRESHOLD_MB_PROPERTY, "0");
				driver.setModel(modelA, SongResources.local(chartA));
				driver.disposeOld();
				driver.disposeOld(); // evicts A
				System.setProperty(BMSPlayer.PLAY_PRELOAD_GC_PROPERTY, "false");
				boolean enabledFalse = BMSPlayer.isPlayPreloadGcEnabled(
						System.getProperty(BMSPlayer.PLAY_PRELOAD_GC_PROPERTY, "true"));
				check(!BMSPlayer.shouldRunPreloadGc(enabledFalse, driver),
						"property=false skips preload GC without consuming pending eviction");
				System.clearProperty(BMSPlayer.PLAY_PRELOAD_GC_PROPERTY);
				boolean enabledDefault = BMSPlayer.isPlayPreloadGcEnabled(
						System.getProperty(BMSPlayer.PLAY_PRELOAD_GC_PROPERTY, "true"));
				check(BMSPlayer.shouldRunPreloadGc(enabledDefault, driver),
						"restoring default property=true consumes preserved eviction and triggers GC");
			} finally {
				if (prevMode == null) System.clearProperty(BMSPlayer.PLAY_PRELOAD_GC_PROPERTY);
				else System.setProperty(BMSPlayer.PLAY_PRELOAD_GC_PROPERTY, prevMode);
				if (prevThresh == null) System.clearProperty(BMSPlayer.PLAY_PRELOAD_GC_DIRECT_THRESHOLD_MB_PROPERTY);
				else System.setProperty(BMSPlayer.PLAY_PRELOAD_GC_DIRECT_THRESHOLD_MB_PROPERTY, prevThresh);
			}
			driver.dispose();
		} finally {
			deleteRecursively(dir);
		}
	}

	private static void verifyBackgroundReclaimNonBlockingAndCoalescing() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicInteger runs = new AtomicInteger();

		long t0 = System.nanoTime();
		boolean started = BMSPlayer.requestBackgroundPreloadGc(() -> {
			int n = runs.incrementAndGet();
			if (n == 1) {
				entered.countDown();
				try {
					release.await(2, TimeUnit.SECONDS);
				} catch (InterruptedException ignored) {
					Thread.currentThread().interrupt();
				}
			}
		});
		long submitElapsedMs = (System.nanoTime() - t0) / 1_000_000L;
		check(started, "first background reclaim submit spawns worker");
		check(submitElapsedMs < 50L, "background submit must be non-blocking, took " + submitElapsedMs + "ms");
		check(entered.await(2, TimeUnit.SECONDS), "background worker entered GC action");

		// Burst of 5 requests while first run is active must coalesce cleanly without spawning extra threads.
		for (int i = 0; i < 5; i++) {
			check(!BMSPlayer.requestBackgroundPreloadGc(runs::incrementAndGet),
					"in-flight background reclaim must coalesce burst request " + i);
		}
		release.countDown();
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
		while (runs.get() < 2 && System.nanoTime() < deadline) {
			Thread.sleep(5);
		}
		// Coalescing guarantees at most 2 runs total (the active run + 1 coalesced rerun for the 5 burst requests).
		Thread.sleep(25);
		check(runs.get() == 2, "burst of 5 pending requests should coalesce to exactly 1 follow-up run, got " + runs.get());
	}

	private static BMSModel singleWavModel(String wavFile) {
		BMSModel model = new BMSModel();
		model.setMode(Mode.BEAT_7K);
		model.setWavList(new String[] { wavFile });
		TimeLine tl = new TimeLine(0.0, 100_000L, 8);
		tl.setNote(0, new NormalNote(0));
		model.setAllTimeLine(new TimeLine[] { tl });
		return model;
	}

	private static void deleteRecursively(Path dir) throws Exception {
		if (!Files.exists(dir)) return;
		try (var stream = Files.walk(dir)) {
			for (Path p : stream.sorted((a, b) -> b.compareTo(a)).toList()) {
				Files.deleteIfExists(p);
			}
		}
	}

	private static void check(boolean ok, String msg) {
		if (!ok) {
			throw new AssertionError(msg);
		}
	}
}
