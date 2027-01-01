package bms.player.beatoraja;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.bytedeco.ffmpeg.global.avcodec;
import org.bytedeco.javacv.FFmpegFrameRecorder;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.ApplicationListener;
import com.badlogic.gdx.Audio;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.audio.AudioDevice;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Files;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.utils.GdxNativesLoader;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.TimeLine;
import bms.player.beatoraja.audio.AbstractAudioDriver;
import bms.player.beatoraja.audio.GdxAudioDeviceDriver;
import bms.player.beatoraja.audio.PCM;
import bms.player.beatoraja.audio.PracticeBgmResumeAudioTestSupport;
import bms.player.beatoraja.audio.ShortDirectPCM;
import bms.player.beatoraja.skin.FontGeneratorPool;
import bms.player.beatoraja.skin.SkinFontSource;
import bms.player.beatoraja.song.SongResources;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/**
 * Verifies Priority #2 Core Performance improvements (T1171):
 * 1) SkinFontSource primary font pooling via FontGeneratorPool (0 duplicate native faces or file reads
 *    across standard FileHandle/path instances, while custom FileHandle subclasses preserve direct capture)
 *    + CrispMenuFont redundant CJK fallback deduplication;
 * 2) Zero-humongous native-staged OGG direct decode parity vs pure-heap decode + exact single DirectByteBuffer;
 * 3) T1167-safe PCM ownership across shared slices, resume tails, AudioMixer mixing past eviction,
 *    pressure-gated eviction byte accumulation, and AbstractAudioDriver.dispose() full reference clearing;
 * 4) Same-stream JFR events (beatoraja.Frame, beatoraja.FramePhase, beatoraja.PreloadAsset) sharing the
 *    exact HotSpot JFR timeline with jdk.GCPhasePause for exact overlap calculation.
 */
public final class CorePerfGcAndJfrTest {

	private static int checks;

	public static void main(String[] args) throws Exception {
		verifyFontPrimaryPoolingAndFallbackDedup();
		verifyZeroHumongousOggDirectDecodeParity();
		verifyAudioLifetimeEvictionThresholdAndDisposeCleanup();
		verifySameStreamJfrFramePhaseAndGcOverlap();
		System.out.println("CorePerfGcAndJfrTest passed checks=" + checks);
	}

	private static void verifyFontPrimaryPoolingAndFallbackDedup() throws Exception {
		GdxNativesLoader.load();
		Gdx.files = new Lwjgl3Files();
		List<Runnable> pending = new ArrayList<>();
		Gdx.app = (Application) Proxy.newProxyInstance(
				Application.class.getClassLoader(),
				new Class<?>[] { Application.class },
				(proxy, method, values) -> {
					if ("postRunnable".equals(method.getName())) {
						pending.add((Runnable) values[0]);
						return null;
					}
					throw new UnsupportedOperationException(method.getName());
				});

		// Reset global source so activeCount starts clean.
		Method resetGlobal = Class.forName("bms.player.beatoraja.skin.SystemFallbackGlyphs")
				.getDeclaredMethod("resetGlobalSource");
		resetGlobal.setAccessible(true);
		resetGlobal.invoke(null);
		drain(pending);

		Method activeCountMethod = FontGeneratorPool.class.getDeclaredMethod("activeCount");
		activeCountMethod.setAccessible(true);
		int baseActive = (Integer) activeCountMethod.invoke(null);

		String fontPath = "font/VL-Gothic-Regular.ttf";
		SkinFontSource s1 = new SkinFontSource(new FileHandle(fontPath), new String[0]);
		SkinFontSource s2 = new SkinFontSource(new FileHandle(fontPath), new String[0]);
		SkinFontSource s3 = new SkinFontSource(fontPath, new String[0]);
		try {
			check(s1.isAvailable() && s2.isAvailable() && s3.isAvailable(), "pooled primary sources available");
			Method getPrimary = SkinFontSource.class.getDeclaredMethod("getPrimaryGenerator");
			getPrimary.setAccessible(true);
			Object g1 = getPrimary.invoke(s1);
			Object g2 = getPrimary.invoke(s2);
			Object g3 = getPrimary.invoke(s3);
			check(g1 != null && g1 == g2 && g2 == g3,
					"standard FileHandle and String SkinFontSource must share one pooled FreeTypeFontGenerator");
			int duringActive = (Integer) activeCountMethod.invoke(null);
			// Only 1 entry for VL-Gothic primary (plus any global fallback entries already counted in global source).
			SkinFontSource s4 = new SkinFontSource(new FileHandle(fontPath), new String[0]);
			check(s4.isAvailable() && getPrimary.invoke(s4) == g1, "fourth borrower shares exact same generator");
			check((Integer) activeCountMethod.invoke(null) == duringActive,
					"borrowing existing primary font must NOT increase FontGeneratorPool activeCount");
			s4.dispose();
		} finally {
			s1.dispose();
			s2.dispose();
			s3.dispose();
			resetGlobal.invoke(null);
			drain(pending);
		}
		check((Integer) activeCountMethod.invoke(null) == baseActive,
				"disposing all SkinFontSource instances returns FontGeneratorPool activeCount to baseline");

		// Custom FileHandle subclass (e.g. test spy overriding read()) still reads directly once.
		AtomicInteger customReads = new AtomicInteger();
		FileHandle spy = new FileHandle(fontPath) {
			@Override public java.io.InputStream read() {
				customReads.incrementAndGet();
				return super.read();
			}
		};
		SkinFontSource custom = new SkinFontSource(spy, new String[0]);
		try {
			check(custom.isAvailable() && customReads.get() == 1,
					"custom FileHandle subclass preserves single direct snapshot read: " + customReads.get());
		} finally {
			custom.dispose();
			resetGlobal.invoke(null);
			drain(pending);
		}

		// CrispMenuFont fallback deduplication: removes primary & redundant SC/JP TTCs, keeps KR.
		Method selectFallbacks = Class.forName("bms.player.beatoraja.menu.CrispMenuFont")
				.getDeclaredMethod("selectMenuFallbacks", String.class, String[].class);
		selectFallbacks.setAccessible(true);
		String[] winCandidates = {
				"C:\\Windows\\Fonts\\msyh.ttc",
				"C:\\Windows\\Fonts\\Deng.ttf",
				"C:\\Windows\\Fonts\\simhei.ttf",
				"C:\\Windows\\Fonts\\simsun.ttc",
				"C:\\Windows\\Fonts\\YuGothM.ttc",
				"C:\\Windows\\Fonts\\meiryo.ttc",
				"C:\\Windows\\Fonts\\malgun.ttf"
		};
		// Without NotoSansSC-VF: never equates SC with JP -> retains 1 JP + 1 KR (drops 3 redundant SC + 1 dup JP).
		String[] forMsyhNoNoto = (String[]) selectFallbacks.invoke(null, "C:\\Windows\\Fonts\\msyh.ttc", winCandidates);
		check(forMsyhNoNoto.length == 2
						&& forMsyhNoNoto[0].endsWith("YuGothM.ttc")
						&& forMsyhNoNoto[1].endsWith("malgun.ttf"),
				"msyh without Noto should keep 1 JP + 1 KR fallback, got " + Arrays.toString(forMsyhNoNoto));
		// With NotoSansSC-VF: retains KR + NotoSansSC-VF (covers U+32FF Reiwa & extended CJK BMP).
		String[] winWithNoto = {
				"C:\\Windows\\Fonts\\msyh.ttc",
				"C:\\Windows\\Fonts\\Deng.ttf",
				"C:\\Windows\\Fonts\\simhei.ttf",
				"C:\\Windows\\Fonts\\simsun.ttc",
				"C:\\Windows\\Fonts\\YuGothM.ttc",
				"C:\\Windows\\Fonts\\meiryo.ttc",
				"C:\\Windows\\Fonts\\malgun.ttf",
				"C:\\Windows\\Fonts\\NotoSansSC-VF.ttf"
		};
		String[] forMsyhWithNoto = (String[]) selectFallbacks.invoke(null, "C:\\Windows\\Fonts\\msyh.ttc", winWithNoto);
		check(forMsyhWithNoto.length == 2
						&& forMsyhWithNoto[0].endsWith("malgun.ttf")
						&& forMsyhWithNoto[1].endsWith("NotoSansSC-VF.ttf"),
				"msyh with Noto should keep KR + NotoSansSC-VF, got " + Arrays.toString(forMsyhWithNoto));
		String[] forMsyhBd = (String[]) selectFallbacks.invoke(null, "C:\\Windows\\Fonts\\msyhbd.ttc", winWithNoto);
		check(forMsyhBd.length == 2
						&& forMsyhBd[0].endsWith("malgun.ttf")
						&& forMsyhBd[1].endsWith("NotoSansSC-VF.ttf"),
				"msyhbd with Noto should keep KR + NotoSansSC-VF, got " + Arrays.toString(forMsyhBd));
		String[] forCustomLatin = (String[]) selectFallbacks.invoke(null, "skin/custom_latin.ttf", winCandidates);
		check(forCustomLatin.length == 3
						&& forCustomLatin[0].endsWith("msyh.ttc")
						&& forCustomLatin[1].endsWith("YuGothM.ttc")
						&& forCustomLatin[2].endsWith("malgun.ttf"),
				"latin primary without Noto should keep 1 SC + 1 JP + 1 KR, got " + Arrays.toString(forCustomLatin));
	}

	private static void verifyZeroHumongousOggDirectDecodeParity() throws Exception {
		byte[] ogg44 = synthesizeVorbisOgg(44100, 440.0, 4.0); // ~705 KiB raw PCM @44.1kHz, >768 KiB @48kHz
		Path dir = Files.createTempDirectory("coreperf-ogg-direct-");
		try {
			Path f44 = dir.resolve("long44.ogg");
			Files.write(f44, ogg44);

			TestPcmDriver driver48 = new TestPcmDriver(1, 2, 48000);
			TestPcmDriver driver44 = new TestPcmDriver(1, 2, 44100);

			// Load via native-staged direct path (default STB)
			PCM<?> native48 = PCM.load(f44, driver48.driver);
			PCM<?> native44 = PCM.load(f44, driver44.driver);
			check(native48 instanceof ShortDirectPCM, "48kHz resampled OGG produces ShortDirectPCM");
			check(native44 instanceof ShortDirectPCM, "44.1kHz native OGG produces ShortDirectPCM");
			ShortDirectPCM d48 = (ShortDirectPCM) native48;
			ShortDirectPCM d44 = (ShortDirectPCM) native44;
			check(d48.sample.isDirect() && d48.sample.capacity() == d48.sample.limit(),
					"48kHz ShortDirectPCM uses exact-sized DirectByteBuffer");
			check(d44.sample.isDirect() && d44.sample.capacity() == d44.sample.limit(),
					"44.1kHz ShortDirectPCM uses exact-sized DirectByteBuffer");

			// Compare against legacy decodeForPlayback + heap path via JOrbis reference tolerance
			String prevProp = System.getProperty("beatoraja.audio.oggDecoder");
			try {
				System.setProperty("beatoraja.audio.oggDecoder", "jorbis");
				PCM<?> jorbis48 = PCM.load(f44, driver48.driver);
				PCM<?> jorbis44 = PCM.load(f44, driver44.driver);
				check(jorbis48 instanceof ShortDirectPCM && jorbis44 instanceof ShortDirectPCM,
						"jorbis fallback produces ShortDirectPCM");
				assertPcmClose((ShortDirectPCM) jorbis44, d44, 1, "44.1kHz native-direct vs jorbis");
				assertPcmClose((ShortDirectPCM) jorbis48, d48, 2, "48kHz native-direct resampled vs jorbis");
			} finally {
				if (prevProp == null) System.clearProperty("beatoraja.audio.oggDecoder");
				else System.setProperty("beatoraja.audio.oggDecoder", prevProp);
			}

			// Verify zero >= 512 KiB heap allocations during native-staged direct OGG decode via JFR
			Path jfrFile = dir.resolve("ogg-alloc.jfr");
			try (Recording rec = new Recording()) {
				rec.enable("jdk.ObjectAllocationOutsideTLAB").withStackTrace();
				rec.start();
				for (int i = 0; i < 6; i++) {
					PCM<?> loaded = PCM.load(f44, driver48.driver);
					check(loaded instanceof ShortDirectPCM && loaded.len == d48.len, "repeated direct OGG load ok");
				}
				rec.stop();
				rec.dump(jfrFile);
			}
			int bigOggHeapAllocs = 0;
			try (RecordingFile rf = new RecordingFile(jfrFile)) {
				while (rf.hasMoreEvents()) {
					RecordedEvent ev = rf.readEvent();
					if ("jdk.ObjectAllocationOutsideTLAB".equals(ev.getEventType().getName())) {
						long sz = ev.getLong("allocationSize");
						if (sz >= 512 * 1024 && ev.getStackTrace() != null) {
							String stack = ev.getStackTrace().toString();
							if (stack.contains("OggVorbisDecoder") || stack.contains("PCMLoader")) {
								bigOggHeapAllocs++;
							}
						}
					}
				}
			}
			check(bigOggHeapAllocs == 0,
					"native-staged direct OGG decode must allocate 0 heap arrays >= 512 KiB, got " + bigOggHeapAllocs);

			driver48.dispose();
			driver44.dispose();
		} finally {
			deleteRecursively(dir);
		}
	}

	private static void verifyAudioLifetimeEvictionThresholdAndDisposeCleanup() throws Exception {
		Path dir = Files.createTempDirectory("coreperf-pcm-lifetime-");
		try {
			// Build 3 distinct 1-second stereo 48kHz 16-bit WAVs (192,000 bytes PCM each)
			Path wavA = dir.resolve("a.wav");
			Path wavB = dir.resolve("b.wav");
			Path wavC = dir.resolve("c.wav");
			writeSynthWav(wavA, 48000, 2, 48000, 1000);
			writeSynthWav(wavB, 48000, 2, 48000, 2000);
			writeSynthWav(wavC, 48000, 2, 48000, 3000);
			Path chartA = dir.resolve("a.bms");
			Path chartB = dir.resolve("b.bms");
			Path chartC = dir.resolve("c.bms");
			Files.writeString(chartA, "#PLAYER 1\n");
			Files.writeString(chartB, "#PLAYER 1\n");
			Files.writeString(chartC, "#PLAYER 1\n");

			TestPcmDriver driver = new TestPcmDriver(1, 2, 48000);
			PracticeBgmResumeAudioTestSupport.MemPcmDriver mixerHarness =
					new PracticeBgmResumeAudioTestSupport.MemPcmDriver(48000, 16, 2);

			// 1) Fresh load with 2 slices sharing one 192,000-byte DirectByteBuffer
			BMSModel modelA = slicedWavModel("a.wav", 0L, 400_000L, 400_000L, 400_000L);
			driver.driver.setModel(modelA, SongResources.local(chartA));
			check(!driver.driver.consumePreloadGcIfThresholdReached(0L),
					"fresh load with 0 evictions must not request preload GC");

			// Extract slices and create a secondary resume tail sharing the exact same backing DirectByteBuffer
			ShortDirectPCM slice0 = (ShortDirectPCM) driver.getSliceWavForTest(0, 0);
			ShortDirectPCM slice1 = (ShortDirectPCM) driver.getSliceWavForTest(0, 1);
			check(slice0 != null && slice1 != null && slice0.sample == slice1.sample,
					"two slices share one backing DirectByteBuffer");
			ShortDirectPCM resumeTail = slice0.slice(100_000L, 200_000L);
			check(resumeTail != null && resumeTail.sample == slice0.sample,
					"secondary resume tail shares exact same backing DirectByteBuffer");
			short expectedTailFirst = resumeTail.sample.getShort(resumeTail.start * 2);

			// 2) 25 same-song retries -> 0 evictions, 0 preload GC requests
			for (int i = 0; i < 25; i++) {
				driver.driver.setModel(modelA, SongResources.local(chartA));
				check(!driver.driver.consumePreloadGcIfThresholdReached(0L), "retry " + i + " must not request preload GC");
			}

			// Start playing resumeTail on the real AudioMixer BEFORE switching & evicting A's slices!
			mixerHarness.playSystemSound(resumeTail, 1.0f);
			float firstMixedBeforeEvict = mixerHarness.mixFirstSample(1.0f);
			check(Math.abs(firstMixedBeforeEvict) > 0f, "AudioMixer mixes non-zero resumeTail before eviction");

			// 3) Switch A -> B -> C to evict A's slices while resumeTail is actively mixing!
			driver.driver.setModel(singleWavModel("b.wav"), SongResources.local(chartB));
			driver.driver.setModel(singleWavModel("c.wav"), SongResources.local(chartC));
			check(driver.getEvictedEntryCount() >= 2, "switching A->B->C evicts A's 2 slices: " + driver.getEvictedEntryCount());
			// Verify resumeTail in AudioMixer & external PCM.sample remain 100% readable and bit-identical after eviction!
			float firstMixedAfterEvict = mixerHarness.mixFirstSample(1.0f);
			check(Math.abs(firstMixedAfterEvict) > 0f, "AudioMixer keeps mixing resumeTail cleanly after eviction");
			check(resumeTail.sample.getShort(resumeTail.start * 2) == expectedTailFirst,
					"eviction must never invalidate shared resumeTail DirectByteBuffer");

			// Threshold accumulation: high threshold preserves pending state; threshold <= evicted bytes triggers once.
			check(!driver.driver.consumePreloadGcIfThresholdReached(1024L * 1024L * 1024L),
					"eviction below high threshold defers without losing pending state");
			check(driver.driver.consumePreloadGcIfThresholdReached(192_000L),
					"evicted direct bytes >= 192,000 triggers threshold once");
			check(!driver.driver.consumePreloadGcIfThresholdReached(0L),
					"threshold consumption clears pending flag");

			// 4) Shared-backing 201-slice dedup & live-cache exclusion (D2 T1184 Pressure catch):
			//    1 backing ShortDirectPCM (192,000 B) sliced into 201 slices; evict 200 while 1 stays cached.
			//    Evicted direct bytes MUST be 0 (not 200 * 192,000 = 38,400,000), and 32 MiB threshold MUST NOT fire!
			TestPcmDriver sliceDriver = new TestPcmDriver(1, 2, 48000);
			try {
				BMSModel model201 = multiSliceModel("a.wav", 201);
				BMSModel modelKeep0 = multiSliceModel("a.wav", 1);
				sliceDriver.driver.setModel(model201, SongResources.local(chartA));
				PCM keepSlice0 = sliceDriver.getSliceWavForTest(0, 0);
				check(keepSlice0 instanceof ShortDirectPCM, "201-slice model produces ShortDirectPCM");
				sliceDriver.driver.consumePreloadGcNeeded();
				// Switch to modelKeep0: touches slice 0 (gen->0), evicts slices 1..200 (200 entries) while backing stays live!
				sliceDriver.driver.setModel(modelKeep0, SongResources.local(chartA));
				check(sliceDriver.getEvictedEntryCount() == 200L,
						"200 sibling slices evicted, got " + sliceDriver.getEvictedEntryCount());
				check(sliceDriver.getEstimateCachedDirectBytes() == 192_000L,
						"live cached backing must stay deduplicated at 192,000 B, got " + sliceDriver.getEstimateCachedDirectBytes());
				check(sliceDriver.getEvictedDirectBytesEstimate() == 0L,
						"evicting 200 slices of a still-cached backing must report 0 reclaimable bytes, got "
								+ sliceDriver.getEvictedDirectBytesEstimate());
				check(!sliceDriver.driver.consumePreloadGcIfThresholdReached(32L * 1024L * 1024L),
						"still-cached backing must NOT falsely trigger 32 MiB threshold");
				// Live 34 MiB non-audio DirectByteBuffer (e.g. BGA/FFmpeg/GL PBO) must NOT trigger audio GC when evictedAudio==0!
				ByteBuffer liveNonAudioDirect = ByteBuffer.allocateDirect(34 * 1024 * 1024);
				liveNonAudioDirect.put(0, (byte) 42);
				check(!sliceDriver.driver.consumePreloadGcIfThresholdReached(32L * 1024L * 1024L),
						"live 34 MiB non-audio DirectByteBuffer must NOT trigger audio preload GC when evicted audio bytes == 0");
				check(liveNonAudioDirect.get(0) == 42, "non-audio direct buffer stays intact");
				// Now evict the final slice #0 too (keep local ref keepSlice0 so backing stays alive for exact byte check).
				sliceDriver.driver.setModel(singleWavModel("b.wav"), SongResources.local(chartB));
				check(sliceDriver.getEvictedDirectBytesEstimate() == 192_000L,
						"after final slice eviction, backing must count exactly once (192,000 B), got "
								+ sliceDriver.getEvictedDirectBytesEstimate());
				check(!sliceDriver.driver.consumePreloadGcIfThresholdReached(32L * 1024L * 1024L),
						"single 192,000 B backing must remain below 32 MiB threshold");
				check(sliceDriver.driver.consumePreloadGcIfThresholdReached(192_000L),
						"single 192,000 B backing triggers when threshold == 192,000");
				// Keep keepSlice0 reachable across the assertion above.
				check(((ShortDirectPCM) keepSlice0).sample.capacity() == 192_000, "keepSlice0 backing capacity intact");
			} finally {
				sliceDriver.dispose();
			}

			// 5) AbstractAudioDriver.dispose() clears wavmap, slicesound, and AudioCache completely (T1167 fix!)
			driver.dispose();
			mixerHarness.dispose();
			check(driver.getCacheSizeForTest() == 0, "dispose() must clear AudioCache completely");
			check(driver.getWavmapLengthForTest() == 0, "dispose() must clear wavmap completely");
			check(driver.getSlicesoundLengthForTest() == 0, "dispose() must clear slicesound completely");
			// Even after driver.dispose(), external holder resumeTail.sample stays JVM-safe!
			check(resumeTail.sample.getShort(resumeTail.start * 2) == expectedTailFirst,
					"driver.dispose() must stay JVM-safe for external PCM.sample holders");
		} finally {
			deleteRecursively(dir);
		}
	}

	private static void verifySameStreamJfrFramePhaseAndGcOverlap() throws Exception {
		Path jfrFile = Files.createTempFile("coreperf-samestream-", ".jfr");
		try {
			AtomicLong fakeClock = new AtomicLong(1_000_000L);
			AtomicInteger frameNum = new AtomicInteger();
			ApplicationListener base = new ApplicationListener() {
				@Override public void create() {}
				@Override public void resize(int w, int h) {}
				@Override public void pause() {}
				@Override public void resume() {}
				@Override public void dispose() {}
				@Override public void render() {
					int n = frameNum.incrementAndGet();
					Object phase = JfrFrameDiagnostics.beginPhaseForceForTest(n, "PLAY", "state_render", "test");
					try {
						fakeClock.addAndGet(500_000L);
						if (n == 2) {
							Object gcPhase = JfrFrameDiagnostics.beginPhaseForceForTest(n, "PLAY", "preload_gc", "sync");
							try {
								System.gc();
							} finally {
								JfrFrameDiagnostics.endPhase(gcPhase);
							}
						}
					} finally {
						JfrFrameDiagnostics.endPhase(phase);
					}
				}
			};
			ApplicationListener wrapped = JfrFrameDiagnostics.wrapForTest(
					base, fakeClock::get, () -> "PLAY", () -> "PRELOAD", 0L);

			try (Recording rec = new Recording()) {
				rec.enable("beatoraja.Frame");
				rec.enable("beatoraja.FramePhase");
				rec.enable("beatoraja.PreloadAsset");
				rec.enable("jdk.GCPhasePause");
				rec.enable("jdk.SystemGC");
				rec.start();

				Object assetToken = JfrFrameDiagnostics.beginPreloadAssetForceForTest("audio_set_model");
				JfrFrameDiagnostics.commitPreloadAsset(assetToken, 42, 3, 1024L, 2048L);
				for (int i = 0; i < 4; i++) {
					fakeClock.addAndGet(1_500_000L);
					wrapped.render();
				}
				rec.stop();
				rec.dump(jfrFile);
			}

			List<long[]> frames = new ArrayList<>();
			List<long[]> pauses = new ArrayList<>();
			int phaseCount = 0;
			int preloadAssetCount = 0;
			int gcPhaseTagCount = 0;
			try (RecordingFile rf = new RecordingFile(jfrFile)) {
				while (rf.hasMoreEvents()) {
					RecordedEvent e = rf.readEvent();
					String name = e.getEventType().getName();
					long startNs = toEpochNanos(e.getStartTime());
					long endNs = toEpochNanos(e.getEndTime());
					if ("beatoraja.Frame".equals(name)) {
						check("PLAY".equals(e.getString("state")), "Frame state recorded");
						check("PRELOAD".equals(e.getString("subState")), "Frame subState recorded");
						check(!e.getBoolean("failed"), "Frame failed=false");
						frames.add(new long[] { e.getLong("frameIndex"), startNs, endNs });
					} else if ("beatoraja.FramePhase".equals(name)) {
						phaseCount++;
						if ("preload_gc".equals(e.getString("phase"))) {
							gcPhaseTagCount++;
						}
					} else if ("beatoraja.PreloadAsset".equals(name)) {
						preloadAssetCount++;
						check("audio_set_model".equals(e.getString("assetType")), "PreloadAsset type recorded");
						check(e.getInt("itemCount") == 42 && e.getInt("evictedCount") == 3, "PreloadAsset counts recorded");
					} else if ("jdk.GCPhasePause".equals(name)) {
						pauses.add(new long[] { startNs, endNs });
					}
				}
			}

			check(frames.size() == 4, "expected 4 beatoraja.Frame events, got " + frames.size());
			check(phaseCount >= 5 && gcPhaseTagCount == 1,
					"expected >=5 FramePhase events incl 1 preload_gc, got " + phaseCount + "/" + gcPhaseTagCount);
			check(preloadAssetCount == 1, "expected 1 PreloadAsset event, got " + preloadAssetCount);
			check(!pauses.isEmpty(), "expected >=1 jdk.GCPhasePause in same JFR stream");

			long frame2OverlapNs = 0L;
			long[] f2 = frames.get(1);
			for (long[] p : pauses) {
				long lo = Math.max(f2[1], p[0]);
				long hi = Math.min(f2[2], p[1]);
				if (hi > lo) {
					frame2OverlapNs += (hi - lo);
				}
			}
			check(frame2OverlapNs > 0L,
					"jdk.GCPhasePause must overlap frame 2 interval on the exact same JFR timeline: overlapNs=" + frame2OverlapNs);
		} finally {
			Files.deleteIfExists(jfrFile);
		}
	}

	private static long toEpochNanos(Instant ts) {
		return ts.getEpochSecond() * 1_000_000_000L + ts.getNano();
	}

	private static void drain(List<Runnable> pending) {
		while (!pending.isEmpty()) {
			List<Runnable> batch = new ArrayList<>(pending);
			pending.clear();
			for (Runnable r : batch) r.run();
		}
	}

	private static void assertPcmClose(ShortDirectPCM expected, ShortDirectPCM actual, int maxDiff, String label) {
		check(expected.channels == actual.channels && expected.sampleRate == actual.sampleRate,
				label + " format mismatch");
		check(expected.len == actual.len, label + " len mismatch: exp=" + expected.len + " act=" + actual.len);
		int worst = 0;
		for (int i = 0; i < expected.len; i++) {
			int a = expected.sample.getShort((expected.start + i) * 2);
			int b = actual.sample.getShort((actual.start + i) * 2);
			int d = Math.abs(a - b);
			if (d > worst) worst = d;
		}
		check(worst <= maxDiff, label + " worst sample diff " + worst + " > " + maxDiff);
	}

	private static void writeSynthWav(Path path, int sampleRate, int channels, int frames, int baseAmp) throws Exception {
		int dataBytes = frames * channels * 2;
		ByteBuffer bb = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
		bb.put(new byte[] { 'R', 'I', 'F', 'F' });
		bb.putInt(36 + dataBytes);
		bb.put(new byte[] { 'W', 'A', 'V', 'E', 'f', 'm', 't', ' ' });
		bb.putInt(16);
		bb.putShort((short) 1);
		bb.putShort((short) channels);
		bb.putInt(sampleRate);
		bb.putInt(sampleRate * channels * 2);
		bb.putShort((short) (channels * 2));
		bb.putShort((short) 16);
		bb.put(new byte[] { 'd', 'a', 't', 'a' });
		bb.putInt(dataBytes);
		for (int f = 0; f < frames; f++) {
			short s = (short) (baseAmp + (f % 500));
			for (int c = 0; c < channels; c++) {
				bb.putShort(s);
			}
		}
		Files.write(path, bb.array());
	}

	private static byte[] synthesizeVorbisOgg(int sampleRate, double freqHz, double seconds) throws Exception {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		int totalFrames = (int) Math.round(sampleRate * seconds);
		short[] interleaved = new short[totalFrames * 2];
		for (int i = 0; i < totalFrames; i++) {
			double t = (double) i / sampleRate;
			double env = i > totalFrames - sampleRate / 20 ? 0.0 : 0.6;
			double v = env * Math.sin(2.0 * Math.PI * freqHz * t);
			short s = (short) Math.round(v * Short.MAX_VALUE);
			interleaved[i * 2] = s;
			interleaved[i * 2 + 1] = s;
		}
		try (FFmpegFrameRecorder rec = new FFmpegFrameRecorder(out, 2)) {
			rec.setFormat("ogg");
			rec.setAudioCodec(avcodec.AV_CODEC_ID_VORBIS);
			rec.setSampleRate(sampleRate);
			rec.setAudioChannels(2);
			rec.setAudioBitrate(128000);
			rec.start();
			rec.recordSamples(sampleRate, 2, ShortBuffer.wrap(interleaved));
			rec.stop();
		}
		return out.toByteArray();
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

	private static BMSModel slicedWavModel(String wavFile, long s1, long d1, long s2, long d2) {
		BMSModel model = new BMSModel();
		model.setMode(Mode.BEAT_7K);
		model.setWavList(new String[] { wavFile });
		TimeLine tl1 = new TimeLine(0.0, 100_000L, 8);
		NormalNote n1 = new NormalNote(0);
		n1.setMicroStarttime(s1);
		n1.setMicroDuration(d1);
		tl1.setNote(0, n1);
		TimeLine tl2 = new TimeLine(0.5, 500_000L, 8);
		NormalNote n2 = new NormalNote(0);
		n2.setMicroStarttime(s2);
		n2.setMicroDuration(d2);
		tl2.setNote(1, n2);
		model.setAllTimeLine(new TimeLine[] { tl1, tl2 });
		return model;
	}

	private static BMSModel multiSliceModel(String wavFile, int sliceCount) {
		BMSModel model = new BMSModel();
		model.setMode(Mode.BEAT_7K);
		model.setWavList(new String[] { wavFile });
		TimeLine[] tls = new TimeLine[sliceCount];
		for (int i = 0; i < sliceCount; i++) {
			TimeLine tl = new TimeLine(i * 0.01, i * 1000L, 8);
			NormalNote n = new NormalNote(0);
			n.setMicroStarttime(i * 1000L);
			n.setMicroDuration(1000L);
			tl.setNote(0, n);
			tls[i] = tl;
		}
		model.setAllTimeLine(tls);
		return model;
	}

	private static final class TestPcmDriver {
		final GdxAudioDeviceDriver driver;
		private final java.util.concurrent.CountDownLatch stopLatch = new java.util.concurrent.CountDownLatch(1);

		TestPcmDriver(int maxgen, int ch, int sr) {
			Config cfg = new Config();
			cfg.setAudioConfig(new AudioConfig());
			cfg.setSongResourceGen(maxgen);
			cfg.getAudioConfig().setSampleRate(sr);
			cfg.getAudioConfig().setDeviceBufferSize(1024);
			cfg.getAudioConfig().setDeviceSimultaneousSources(16);
			AudioDevice silentDevice = (AudioDevice) Proxy.newProxyInstance(
					AudioDevice.class.getClassLoader(),
					new Class<?>[] { AudioDevice.class },
					(proxy, method, args) -> {
						switch (method.getName()) {
							case "isMono" -> { return ch == 1; }
							case "getLatency" -> { return 1024; }
							case "writeSamples" -> {
								try { stopLatch.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
								return null;
							}
							case "dispose" -> { stopLatch.countDown(); return null; }
							default -> { return null; }
						}
					});
			Audio fakeAudio = (Audio) Proxy.newProxyInstance(
					Audio.class.getClassLoader(),
					new Class<?>[] { Audio.class },
					(proxy, method, args) -> {
						if ("newAudioDevice".equals(method.getName())) return silentDevice;
						throw new UnsupportedOperationException(method.getName());
					});
			Audio prev = Gdx.audio;
			Gdx.audio = fakeAudio;
			try {
				this.driver = new GdxAudioDeviceDriver(cfg);
			} finally {
				Gdx.audio = prev;
			}
		}

		void dispose() {
			stopLatch.countDown();
			driver.dispose();
		}

		long getEvictedEntryCount() throws Exception {
			Method m = AbstractAudioDriver.class.getDeclaredMethod("getEvictedEntryCount");
			m.setAccessible(true);
			return (Long) m.invoke(driver);
		}

		long getEvictedDirectBytesEstimate() throws Exception {
			Method m = AbstractAudioDriver.class.getDeclaredMethod("getEvictedDirectBytesEstimate");
			m.setAccessible(true);
			return (Long) m.invoke(driver);
		}

		long getEstimateCachedDirectBytes() throws Exception {
			Method m = AbstractAudioDriver.class.getDeclaredMethod("estimateCachedDirectBytes");
			m.setAccessible(true);
			return (Long) m.invoke(driver);
		}

		PCM getSliceWavForTest(int wavId, int sliceIndex) throws Exception {
			Field f = AbstractAudioDriver.class.getDeclaredField("slicesound");
			f.setAccessible(true);
			Object[][] arr = (Object[][]) f.get(driver);
			Object sliceObj = arr[wavId][sliceIndex];
			Field wf = sliceObj.getClass().getDeclaredField("wav");
			wf.setAccessible(true);
			return (PCM) wf.get(sliceObj);
		}

		int getCacheSizeForTest() throws Exception {
			Field f = AbstractAudioDriver.class.getDeclaredField("cache");
			f.setAccessible(true);
			Object cache = f.get(driver);
			return (Integer) cache.getClass().getMethod("size").invoke(cache);
		}

		int getWavmapLengthForTest() throws Exception {
			Field f = AbstractAudioDriver.class.getDeclaredField("wavmap");
			f.setAccessible(true);
			return ((Object[]) f.get(driver)).length;
		}

		int getSlicesoundLengthForTest() throws Exception {
			Field f = AbstractAudioDriver.class.getDeclaredField("slicesound");
			f.setAccessible(true);
			return ((Object[][]) f.get(driver)).length;
		}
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
		checks++;
	}
}
