package bms.player.beatoraja.play;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.audio.AbstractAudioDriver;
import bms.player.beatoraja.audio.AudioDriver;
import bms.player.beatoraja.audio.PartAAudioMixerAndDriverTest;
import bms.player.beatoraja.song.SongResources;

/**
 * Verifies BMSPlayer.shouldRunPreloadGc(boolean, AudioDriver) policy for Part A Track 2:
 * - New-song decode and cache-eviction-only trigger GC when enabled;
 * - Quick-retry (no setModel) and 100% cache-hit reload (0 evictions) skip GC;
 * - playPreloadGc=false skips GC WITHOUT consuming/losing the dirty flag;
 * - Non-AbstractAudioDriver or null driver falls back safely to the boolean enabled flag.
 */
public final class PartAPreloadGcPolicyTest {

	public static void main(String[] args) throws Exception {
		verifyNonAbstractAndNullFallback();
		verifySongLoadRetryCacheHitEvictionAndDisabledPreservation();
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
		check(BMSPlayer.shouldRunPreloadGc(true, null), "null driver + enabled=true runs GC");
		check(!BMSPlayer.shouldRunPreloadGc(false, null), "null driver + enabled=false skips GC");
		check(BMSPlayer.shouldRunPreloadGc(true, nonAbstract), "non-AbstractAudioDriver + enabled=true runs GC");
		check(!BMSPlayer.shouldRunPreloadGc(false, nonAbstract), "non-AbstractAudioDriver + enabled=false skips GC");
	}

	private static void verifySongLoadRetryCacheHitEvictionAndDisabledPreservation() throws Exception {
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

			AbstractAudioDriver<?> driver = PartAAudioMixerAndDriverTest.createHeadlessTestDriver(1);

			// 1) Clean driver (no decode/eviction yet) -> skip GC
			check(!BMSPlayer.shouldRunPreloadGc(true, driver), "fresh driver with no load skips GC");

			// 2) New song A decode -> run GC once
			driver.setModel(modelA, SongResources.local(chartA));
			check(BMSPlayer.shouldRunPreloadGc(true, driver), "new song A decode must run preload GC");

			// 3) Quick-retry (same song without setModel, mirroring reloadBMSFile) -> skip GC
			check(!BMSPlayer.shouldRunPreloadGc(true, driver), "quick-retry without setModel must skip preload GC");

			// 4) 100% cache-hit reload of song A (0 new decodes, 0 evictions) -> skip GC
			driver.setModel(modelA, SongResources.local(chartA));
			check(!BMSPlayer.shouldRunPreloadGc(true, driver),
					"100% cache-hit reload with 0 evictions must skip preload GC");

			// 5) New song B decode while -Dbeatoraja.playPreloadGc=false (enabled=false):
			//    must skip GC WITHOUT consuming dirty state so subsequent enabled=true STILL triggers GC!
			driver.setModel(modelB, SongResources.local(chartB));
			check(!BMSPlayer.shouldRunPreloadGc(false, driver),
					"enabled=false must skip preload GC even when dirty");
			check(BMSPlayer.shouldRunPreloadGc(true, driver),
					"enabled=false must NOT consume dirty flag; subsequent enabled=true must run GC");
			check(!BMSPlayer.shouldRunPreloadGc(true, driver),
					"dirty flag consumed after running GC");

			// 6) Cache-eviction-only (disposeOld evicts aged entry with 0 new decodes) -> run GC
			driver.disposeOld();
			check(BMSPlayer.shouldRunPreloadGc(true, driver),
					"cache eviction alone must trigger preload GC");
			check(!BMSPlayer.shouldRunPreloadGc(true, driver),
					"eviction flag cleared after consume");

			// 7) Verify System property parsing pattern matches BMSPlayer (-Dbeatoraja.playPreloadGc=false)
			String prev = System.getProperty("beatoraja.playPreloadGc");
			try {
				driver.setModel(modelC, SongResources.local(chartC));
				System.setProperty("beatoraja.playPreloadGc", "false");
				boolean enabledFalse = Boolean.parseBoolean(System.getProperty("beatoraja.playPreloadGc", "true"));
				check(!BMSPlayer.shouldRunPreloadGc(enabledFalse, driver),
						"property=false skips preload GC without consuming dirty state");
				System.clearProperty("beatoraja.playPreloadGc");
				boolean enabledDefault = Boolean.parseBoolean(System.getProperty("beatoraja.playPreloadGc", "true"));
				check(BMSPlayer.shouldRunPreloadGc(enabledDefault, driver),
						"restoring default property=true consumes preserved dirty state and runs GC");
			} finally {
				if (prev == null) System.clearProperty("beatoraja.playPreloadGc");
				else System.setProperty("beatoraja.playPreloadGc", prev);
			}
			driver.dispose();
		} finally {
			deleteRecursively(dir);
		}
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
