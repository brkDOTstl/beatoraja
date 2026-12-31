package bms.player.beatoraja.audio;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.bytedeco.ffmpeg.global.avcodec;
import org.bytedeco.javacv.FFmpegFrameRecorder;

import com.badlogic.gdx.backends.lwjgl3.audio.OggInputStream;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.model.NormalNote;
import bms.model.Note;
import bms.model.TimeLine;
import bms.player.beatoraja.song.SongResource;
import bms.player.beatoraja.song.SongResources;

/**
 * Verifies Phase 4A-2 audio decoding & DirectByteBuffer lifecycle:
 * 1) Pure-heap OggVorbisDecoder matches LibGDX OggInputStream bit-for-bit across:
 *    - multi-page 44.1kHz & 48kHz Vorbis streams (tail packets, cross-page packets),
 *    - 1-byte short reads & available()==0 streams,
 *    - chained logical bitstreams (same-rate and rate-switched),
 *    - corrupt/truncated streams (clean IOException with zero cross-call pollution),
 *    - 16-thread parallelStream() concurrent decoding,
 *    - zero DirectByteBuffer allocation inside OggVorbisDecoder;
 * 2) PCM.PCMLoader allocates at most ONE exact-sized little-endian DirectByteBuffer for 16-bit PCM
 *    AFTER trailing-silence trimming and channel/sample-rate conversion (capacity == limit),
 *    preserving 8-bit BytePCM, 24-bit sign-extended FloatPCM, 32-bit FloatPCM, >2-channel frame
 *    alignment, all-silence 1-frame retention, and invalid-header rejection.
 */
public final class Phase4A2OggAndPcmTest {

	private static final class DummyDriver extends AbstractAudioDriver<PCM> {
		DummyDriver(int channels, int sampleRate) {
			super(1);
			this.channels = channels;
			setSampleRate(sampleRate);
		}
		@Override protected PCM getKeySound(Path p) { return PCM.load(p, this); }
		@Override protected PCM getKeySound(SongResource r) { return PCM.load(r, this); }
		@Override protected PCM getKeySound(PCM pcm) { return pcm; }
		@Override protected void disposeKeySound(PCM pcm) {}
		@Override protected void play(PCM wav, int ch, float vol, float pitch, AudioBus bus) {}
		@Override protected void play(AudioElement<PCM> id, float vol, boolean loop) {}
		@Override protected void setVolume(AudioElement<PCM> id, float vol) {}
		@Override protected boolean isPlaying(PCM id) { return false; }
		@Override protected void stop(PCM id) {}
		@Override protected void stop(PCM id, int ch) {}
		@Override protected void setVolume(PCM id, int ch, float vol) {}
	}

	public static void main(String[] args) throws Exception {
		byte[] ogg44 = synthesizeVorbisOgg(44100, 440.0, 1.20);
		byte[] ogg48 = synthesizeVorbisOgg(48000, 660.0, 0.80);

		verifyOggBitExactSingleAndShortRead(ogg44, "44.1kHz");
		verifyOggBitExactSingleAndShortRead(ogg48, "48kHz");
		verifyOggChainedStreams(ogg44, ogg48);
		verifyOggCorruptAndTruncatedNoPollution(ogg44);
		verifyOggParallelThreadSafety(ogg44, ogg48);
		verifyOggZeroDirectBufferAllocation(ogg48);
		verifyPlaybackNativeAndToggle(ogg44, ogg48);
		verifyPlaybackChainedCorruptTruncatedFallback(ogg44, ogg48);
		verifyPlaybackTailAndSliceBoundaries();
		verifySetModelDualOrderNullSliceRetention();
		verifyFast16BitResamplerParity();
		verifyPcmSingleExactDirectAllocationAndTrimming(ogg44);
		verifyPcmFormatsAndBoundaries();
		System.out.println("Phase4A2OggAndPcmTest passed");
	}

	private static byte[] decodeWithLegacyOggInputStream(byte[] oggBytes) throws IOException {
		try (OggInputStream in = new OggInputStream(new ByteArrayInputStream(oggBytes))) {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buf = new byte[4096];
			while (!in.atEnd()) {
				int n = in.read(buf);
				if (n == -1) break;
				out.write(buf, 0, n);
			}
			return out.toByteArray();
		}
	}

	private static void verifyOggBitExactSingleAndShortRead(byte[] oggBytes, String label) throws Exception {
		byte[] expected = decodeWithLegacyOggInputStream(oggBytes);
		check(expected.length > 16384, label + " should span multiple pages: " + expected.length);

		// Normal ByteArrayInputStream
		OggVorbisDecoder.DecodedOgg actual = OggVorbisDecoder.decode(new ByteArrayInputStream(oggBytes));
		byte[] actualBytes = Arrays.copyOf(actual.data, actual.size);
		check(Arrays.equals(expected, actualBytes), label + " normal stream must match OggInputStream bit-for-bit");

		// 1-byte short reads + available() == 0 stream (simulates ZipInputStream / piped stream)
		InputStream trickle = new InputStream() {
			int pos = 0;
			@Override public int read() { return pos < oggBytes.length ? (oggBytes[pos++] & 0xff) : -1; }
			@Override public int read(byte[] b, int off, int len) {
				if (pos >= oggBytes.length) return -1;
				int step = Math.min(len, Math.min(7, oggBytes.length - pos));
				System.arraycopy(oggBytes, pos, b, off, step);
				pos += step;
				return step;
			}
			@Override public int available() { return 0; }
		};
		OggVorbisDecoder.DecodedOgg trickleActual = OggVorbisDecoder.decode(trickle);
		check(Arrays.equals(expected, Arrays.copyOf(trickleActual.data, trickleActual.size)),
				label + " short-read + available()==0 must match OggInputStream bit-for-bit");
	}

	private static void verifyOggChainedStreams(byte[] ogg44, byte[] ogg48) throws Exception {
		byte[] single44 = decodeWithLegacyOggInputStream(ogg44);
		byte[] single48 = decodeWithLegacyOggInputStream(ogg48);

		// Chained logical bitstreams: legacy OggInputStream throws on concatenated chained streams,
		// whereas OggVorbisDecoder decodes each logical stream in sequence matching individually-decoded-then-concatenated PCM.
		byte[] chainedSame = concat(ogg44, ogg44);
		byte[] expectedSame = concat(single44, single44);
		OggVorbisDecoder.DecodedOgg actualSame = OggVorbisDecoder.decode(new ByteArrayInputStream(chainedSame));
		check(Arrays.equals(expectedSame, Arrays.copyOf(actualSame.data, actualSame.size)),
				"chained same-rate OGG must match individually decoded & concatenated segments bit-for-bit");

		// Rate-switched chained logical bitstreams (metadata reflects last logical stream without intermediate resampling)
		byte[] chainedMixed = concat(ogg44, ogg48);
		byte[] expectedMixed = concat(single44, single48);
		OggVorbisDecoder.DecodedOgg actualMixed = OggVorbisDecoder.decode(new ByteArrayInputStream(chainedMixed));
		check(Arrays.equals(expectedMixed, Arrays.copyOf(actualMixed.data, actualMixed.size)),
				"chained rate-switched OGG must match individually decoded & concatenated segments bit-for-bit");
		check(actualMixed.sampleRate == 48000 && actualMixed.channels == 2,
				"chained rate-switched OGG metadata should reflect last logical stream");
	}

	private static void verifyOggCorruptAndTruncatedNoPollution(byte[] validOgg) throws Exception {
		byte[] expectedValid = decodeWithLegacyOggInputStream(validOgg);

		// 1. Non-Ogg garbage -> IOException
		boolean threw = false;
		try {
			OggVorbisDecoder.decode(new ByteArrayInputStream("NOT_AN_OGG_FILE_AT_ALL_0123456789".getBytes()));
		} catch (IOException expected) {
			threw = true;
		}
		check(threw, "non-Ogg garbage must throw IOException");

		// 2. Truncated inside headers -> IOException
		threw = false;
		try {
			OggVorbisDecoder.decode(new ByteArrayInputStream(Arrays.copyOf(validOgg, 80)));
		} catch (IOException expected) {
			threw = true;
		}
		check(threw, "header-truncated OGG must throw IOException");

		// 3. Truncated mid-audio body (after at least one complete audio page past headers) -> decodes prefix cleanly
		int page3 = findOggPageOffset(validOgg, 3); // page 0=ID, page 1=comment+setup, page 2=audio#1, page 3+=audio#2+
		check(page3 > 0 && page3 < validOgg.length - 256,
				"expected >= 4 OggS pages (headers + >=2 audio pages): page3=" + page3 + " len=" + validOgg.length);
		int bodyCut = page3 + (validOgg.length - page3) / 2;
		byte[] bodyTrunc = Arrays.copyOf(validOgg, bodyCut);
		OggVorbisDecoder.DecodedOgg partial = OggVorbisDecoder.decode(new ByteArrayInputStream(bodyTrunc));
		check(partial.size > 0 && partial.size < expectedValid.length,
				"body-truncated OGG should cleanly decode prefix: " + partial.size + " / " + expectedValid.length);

		// 4. Corrupt page bytes injected mid-audio body -> skips corrupt page and continues cleanly without Gdx.app NPE
		byte[] corrupted = validOgg.clone();
		int mid = page3 + 32;
		for (int i = mid; i < Math.min(corrupted.length, mid + 32); i++) {
			corrupted[i] ^= (byte) 0xA5;
		}
		OggVorbisDecoder.DecodedOgg recovered = OggVorbisDecoder.decode(new ByteArrayInputStream(corrupted));
		check(recovered.size > 0, "corrupt mid-page OGG should recover without crash");

		// 5. Subsequent valid decode has zero cross-call pollution
		OggVorbisDecoder.DecodedOgg cleanAfter = OggVorbisDecoder.decode(new ByteArrayInputStream(validOgg));
		check(Arrays.equals(expectedValid, Arrays.copyOf(cleanAfter.data, cleanAfter.size)),
				"valid OGG decoded after failures must match bit-for-bit");
	}

	private static void verifyOggParallelThreadSafety(byte[] ogg44, byte[] ogg48) throws Exception {
		byte[] exp44 = decodeWithLegacyOggInputStream(ogg44);
		byte[] exp48 = decodeWithLegacyOggInputStream(ogg48);
		AtomicInteger mismatches = new AtomicInteger();

		IntStream.range(0, 64).parallel().forEach(i -> {
			try {
				byte[] src = (i & 1) == 0 ? ogg44 : ogg48;
				byte[] exp = (i & 1) == 0 ? exp44 : exp48;
				OggVorbisDecoder.DecodedOgg dec = OggVorbisDecoder.decode(new ByteArrayInputStream(src));
				if (!Arrays.equals(exp, Arrays.copyOf(dec.data, dec.size))) {
					mismatches.incrementAndGet();
				}
			} catch (Exception e) {
				mismatches.incrementAndGet();
			}
		});
		check(mismatches.get() == 0, "parallel OggVorbisDecoder must have 0 mismatches, got " + mismatches.get());
	}

	private static void verifyOggZeroDirectBufferAllocation(byte[] ogg48) throws Exception {
		// Warmup once
		OggVorbisDecoder.decode(new ByteArrayInputStream(ogg48));
		System.gc();
		Thread.sleep(30);
		long[] before = directStats();
		for (int i = 0; i < 40; i++) {
			OggVorbisDecoder.DecodedOgg d = OggVorbisDecoder.decode(new ByteArrayInputStream(ogg48));
			check(d.size > 0, "decoded non-empty");
		}
		long[] after = directStats();
		check(after[0] == before[0] && after[1] == before[1],
				"OggVorbisDecoder must allocate 0 DirectByteBuffers: before=" + Arrays.toString(before)
						+ " after=" + Arrays.toString(after));
	}

	private static void verifyPlaybackNativeAndToggle(byte[] ogg44, byte[] ogg48) throws Exception {
		String prev = System.getProperty(OggVorbisDecoder.DECODER_PROPERTY);
		try {
			System.clearProperty(OggVorbisDecoder.DECODER_PROPERTY);
			check(OggVorbisDecoder.isNativeDecoderEnabled(), "native OGG decoder must be enabled by default");
			OggVorbisDecoder.resetStatsForTest();

			// Warmup LWJGL STB native library load before direct buffer stats check
			OggVorbisDecoder.DecodedOgg warm = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(ogg48));
			check(warm.size > 0, "native warmup decoded non-empty");
			OggVorbisDecoder.DecodeStats warmStats = OggVorbisDecoder.snapshotStats();
			check(warmStats.nativeSuccess == 1 && warmStats.jorbisFallback == 0,
					"clean single Vorbis stream must use native STBVorbis path: native=" + warmStats.nativeSuccess
							+ " fallback=" + warmStats.jorbisFallback + " err=" + warmStats.nativeErrorFallback);

			// Verify <= 1 LSB float IMDCT rounding tolerance (with <0.5% differing samples) on dense noisy streams
			assertPlaybackCommonParity(ogg44, "44.1kHz stereo", 1, 0.005);
			assertPlaybackCommonParity(ogg48, "48kHz stereo", 1, 0.005);

			// Trickle short-read stream with available()==0 still takes native path cleanly
			InputStream trickle = new InputStream() {
				int pos = 0;
				@Override public int read() { return pos < ogg48.length ? (ogg48[pos++] & 0xff) : -1; }
				@Override public int read(byte[] b, int off, int len) {
					if (pos >= ogg48.length) return -1;
					int step = Math.min(len, Math.min(11, ogg48.length - pos));
					System.arraycopy(ogg48, pos, b, off, step);
					pos += step;
					return step;
				}
				@Override public int available() { return 0; }
			};
			OggVorbisDecoder.DecodedOgg normal48 = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(ogg48));
			OggVorbisDecoder.DecodedOgg trickle48 = OggVorbisDecoder.decodeForPlayback(trickle);
			check(Arrays.equals(Arrays.copyOf(normal48.data, normal48.size), Arrays.copyOf(trickle48.data, trickle48.size)),
					"trickle decodeForPlayback must match normal decodeForPlayback bit-for-bit");

			// Zero JVM DirectByteBuffer pool churn inside decodeForPlayback
			System.gc();
			Thread.sleep(30);
			long[] before = directStats();
			for (int i = 0; i < 40; i++) {
				OggVorbisDecoder.DecodedOgg d = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(ogg48));
				check(d.size > 0, "native loop decoded non-empty");
			}
			long[] after = directStats();
			check(after[0] == before[0] && after[1] == before[1],
					"decodeForPlayback must allocate 0 JVM DirectByteBuffers: before=" + Arrays.toString(before)
							+ " after=" + Arrays.toString(after));

			// Toggle -Dbeatoraja.audio.oggDecoder=jorbis forces exact JOrbis output
			OggVorbisDecoder.resetStatsForTest();
			System.setProperty(OggVorbisDecoder.DECODER_PROPERTY, "jorbis");
			check(!OggVorbisDecoder.isNativeDecoderEnabled(), "oggDecoder=jorbis must disable native path");
			OggVorbisDecoder.DecodedOgg jorbisRef = OggVorbisDecoder.decode(new ByteArrayInputStream(ogg44));
			OggVorbisDecoder.DecodedOgg forcedJorbis = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(ogg44));
			OggVorbisDecoder.DecodeStats toggleStats = OggVorbisDecoder.snapshotStats();
			check(toggleStats.nativeSuccess == 0 && toggleStats.jorbisFallback == 1,
					"oggDecoder=jorbis must route to JOrbis fallback");
			check(Arrays.equals(Arrays.copyOf(jorbisRef.data, jorbisRef.size),
					Arrays.copyOf(forcedJorbis.data, forcedJorbis.size)),
					"oggDecoder=jorbis must match OggVorbisDecoder.decode bit-for-bit");
		} finally {
			if (prev == null) System.clearProperty(OggVorbisDecoder.DECODER_PROPERTY);
			else System.setProperty(OggVorbisDecoder.DECODER_PROPERTY, prev);
		}
	}

	private static void assertPlaybackCommonParity(byte[] oggBytes, String label, int maxAllowedDiff, double maxDiffRatio) throws Exception {
		OggVorbisDecoder.DecodedOgg legacy = OggVorbisDecoder.decode(new ByteArrayInputStream(oggBytes));
		OggVorbisDecoder.DecodedOgg playback = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(oggBytes));
		check(playback.channels == legacy.channels && playback.sampleRate == legacy.sampleRate,
				label + " metadata mismatch: " + playback.channels + "/" + playback.sampleRate);
		int commonBytes = Math.min(legacy.size, playback.size);
		check(commonBytes > 0 && (commonBytes % (legacy.channels * 2)) == 0,
				label + " common bytes must be positive frame-aligned: " + commonBytes);
		int maxDiff = 0;
		int diffCount = 0;
		int totalSamples = commonBytes / 2;
		for (int i = 0; i < commonBytes; i += 2) {
			short a = (short) ((legacy.data[i] & 0xff) | (legacy.data[i + 1] << 8));
			short b = (short) ((playback.data[i] & 0xff) | (playback.data[i + 1] << 8));
			int diff = Math.abs(a - b);
			if (diff > 0) diffCount++;
			if (diff > maxDiff) maxDiff = diff;
		}
		double ratio = (double) diffCount / Math.max(1, totalSamples);
		check(maxDiff <= maxAllowedDiff && ratio <= maxDiffRatio,
				label + " float+legacy quantization parity failed: maxDiff=" + maxDiff
						+ " diffCount=" + diffCount + "/" + totalSamples + " (" + ratio + ")");
	}

	private static void verifyPlaybackChainedCorruptTruncatedFallback(byte[] ogg44, byte[] ogg48) throws Exception {
		OggVorbisDecoder.resetStatsForTest();
		byte[] chainedSame = concat(ogg44, ogg44);
		byte[] chainedMixed = concat(ogg44, ogg48);

		// 1. Chained same-rate & rate-switched -> scanner rejects -> JOrbis fallback matches decode() bit-for-bit
		OggVorbisDecoder.DecodedOgg expSame = OggVorbisDecoder.decode(new ByteArrayInputStream(chainedSame));
		OggVorbisDecoder.DecodedOgg gotSame = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(chainedSame));
		check(Arrays.equals(Arrays.copyOf(expSame.data, expSame.size), Arrays.copyOf(gotSame.data, gotSame.size)),
				"decodeForPlayback chained same-rate must fall back to JOrbis bit-for-bit");

		OggVorbisDecoder.DecodedOgg expMixed = OggVorbisDecoder.decode(new ByteArrayInputStream(chainedMixed));
		OggVorbisDecoder.DecodedOgg gotMixed = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(chainedMixed));
		check(Arrays.equals(Arrays.copyOf(expMixed.data, expMixed.size), Arrays.copyOf(gotMixed.data, gotMixed.size)),
				"decodeForPlayback chained rate-switched must fall back to JOrbis bit-for-bit");
		check(gotMixed.sampleRate == 48000 && gotMixed.channels == 2, "chained mixed metadata preserved");

		// 2. Non-Ogg garbage -> IOException
		boolean threw = false;
		try {
			OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream("NOT_AN_OGG_PLAYBACK".getBytes()));
		} catch (IOException expected) {
			threw = true;
		}
		check(threw, "decodeForPlayback non-Ogg must throw IOException");

		// 3. Header-truncated -> IOException
		threw = false;
		try {
			OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(Arrays.copyOf(ogg44, 80)));
		} catch (IOException expected) {
			threw = true;
		}
		check(threw, "decodeForPlayback header-truncated must throw IOException");

		// 4. Body-truncated -> falls back cleanly to JOrbis prefix decode
		int page3 = findOggPageOffset(ogg44, 3);
		byte[] bodyTrunc = Arrays.copyOf(ogg44, page3 + (ogg44.length - page3) / 2);
		OggVorbisDecoder.DecodedOgg expTrunc = OggVorbisDecoder.decode(new ByteArrayInputStream(bodyTrunc));
		OggVorbisDecoder.DecodedOgg gotTrunc = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(bodyTrunc));
		check(Arrays.equals(Arrays.copyOf(expTrunc.data, expTrunc.size), Arrays.copyOf(gotTrunc.data, gotTrunc.size)),
				"decodeForPlayback body-truncated must fall back to JOrbis cleanly");

		// 5. Mid-page byte corruption (CRC mismatch) -> falls back to JOrbis recovery with zero cross-call pollution
		byte[] corrupted = ogg44.clone();
		int mid = page3 + 32;
		for (int i = mid; i < Math.min(corrupted.length, mid + 32); i++) {
			corrupted[i] ^= (byte) 0xA5;
		}
		check(!OggVorbisDecoder.isCleanSingleVorbisStream(corrupted, corrupted.length),
				"corrupted page CRC must be rejected by Ogg scanner");
		OggVorbisDecoder.DecodedOgg expCorrupt = OggVorbisDecoder.decode(new ByteArrayInputStream(corrupted));
		OggVorbisDecoder.DecodedOgg gotCorrupt = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(corrupted));
		check(Arrays.equals(Arrays.copyOf(expCorrupt.data, expCorrupt.size), Arrays.copyOf(gotCorrupt.data, gotCorrupt.size)),
				"decodeForPlayback corrupt page must fall back to JOrbis bit-for-bit");

		OggVorbisDecoder.DecodeStats st = OggVorbisDecoder.snapshotStats();
		check(st.nativeSuccess == 0 && st.irregularFallback >= 6 && st.jorbisFallback >= 6,
				"all irregular streams must route through JOrbis fallback: irregular=" + st.irregularFallback);

		// 6. Parallel mixed clean + chained + corrupt thread-safety
		AtomicInteger mismatches = new AtomicInteger();
		IntStream.range(0, 64).parallel().forEach(i -> {
			try {
				if (i % 4 == 0) {
					OggVorbisDecoder.DecodedOgg d = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(chainedMixed));
					if (!Arrays.equals(Arrays.copyOf(expMixed.data, expMixed.size), Arrays.copyOf(d.data, d.size))) {
						mismatches.incrementAndGet();
					}
				} else if (i % 4 == 1) {
					OggVorbisDecoder.DecodedOgg d = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(corrupted));
					if (!Arrays.equals(Arrays.copyOf(expCorrupt.data, expCorrupt.size), Arrays.copyOf(d.data, d.size))) {
						mismatches.incrementAndGet();
					}
				} else {
					byte[] src = (i & 1) == 0 ? ogg44 : ogg48;
					OggVorbisDecoder.DecodedOgg d = OggVorbisDecoder.decodeForPlayback(new ByteArrayInputStream(src));
					if (d.size <= 0) mismatches.incrementAndGet();
				}
			} catch (Exception e) {
				mismatches.incrementAndGet();
			}
		});
		check(mismatches.get() == 0, "parallel mixed decodeForPlayback must have 0 mismatches, got " + mismatches.get());
	}

	private static void verifyPlaybackTailAndSliceBoundaries() throws Exception {
		Path tmp = Files.createTempDirectory("p4a2-stb-bounds-");
		try {
			DummyDriver drvRaw = new DummyDriver(0, 0);
			DummyDriver drv48Stereo = new DummyDriver(2, 48000);

			// 1. Low-amplitude tail inside a block-aligned (5120-frame) stream: float+legacy quantization matches JOrbis trim & slice==null
			short[] lowTailSamples = new short[5120 * 2];
			for (int f = 0; f < 3072; f++) {
				short v = (short) (Math.sin(2.0 * Math.PI * 330.0 * f / 48000.0) * 6000.0);
				lowTailSamples[f * 2] = v;
				lowTailSamples[f * 2 + 1] = v;
			}
			byte[] lowTailOgg = encodeVorbisOgg(48000, 2, lowTailSamples);
			Path lowTailPath = tmp.resolve("low-tail.ogg");
			Files.write(lowTailPath, lowTailOgg);

			String prev = System.getProperty(OggVorbisDecoder.DECODER_PROPERTY);
			try {
				System.setProperty(OggVorbisDecoder.DECODER_PROPERTY, "jorbis");
				PCM legacyLow = PCM.load(lowTailPath, drvRaw);
				System.setProperty(OggVorbisDecoder.DECODER_PROPERTY, "stb");
				PCM nativeLow = PCM.load(lowTailPath, drvRaw);
				check(legacyLow instanceof ShortDirectPCM && nativeLow instanceof ShortDirectPCM,
						"low-tail must load as ShortDirectPCM");
				check(legacyLow.len == nativeLow.len && nativeLow.len < 5120 * 2,
						"float+legacy quantization must preserve low-tail trimmed length: legacy=" + legacyLow.len + " native=" + nativeLow.len);
				check(legacyLow.slice(99_000L, 0L) == null && nativeLow.slice(99_000L, 0L) == null,
						"low-tail slice(99ms, 0) must be null on both paths");

				// 2. Short 129-frame Vorbis stream: STB obeys exact EOS granulepos without JOrbis trailing block padding
				short[] end129Samples = new short[129 * 2];
				end129Samples[128 * 2] = 20000;
				end129Samples[128 * 2 + 1] = -20000;
				byte[] end129Ogg = encodeVorbisOgg(48000, 2, end129Samples);
				Path end129Path = tmp.resolve("end129.ogg");
				Files.write(end129Path, end129Ogg);
				System.setProperty(OggVorbisDecoder.DECODER_PROPERTY, "jorbis");
				PCM legacyEnd129 = PCM.load(end129Path, drvRaw);
				System.setProperty(OggVorbisDecoder.DECODER_PROPERTY, "stb");
				PCM nativeEnd129 = PCM.load(end129Path, drvRaw);
				check(legacyEnd129 instanceof ShortDirectPCM && nativeEnd129 instanceof ShortDirectPCM,
						"end129 must load as ShortDirectPCM");
				check(nativeEnd129.len > 0 && nativeEnd129.len <= legacyEnd129.len,
						"end129 native decode obeys EOS without exceeding JOrbis padded length: native="
								+ nativeEnd129.len + " legacy=" + legacyEnd129.len);
				check(nativeEnd129.slice(0L, 0L).len == nativeEnd129.len, "end129 full slice keeps exact length");

				// 3. All-silence OGG retains 1 frame + exact slice microsecond boundaries (20us -> null, 21us -> 1 frame)
				short[] silentSamples = new short[4800 * 2];
				byte[] silentOgg = encodeVorbisOgg(48000, 2, silentSamples);
				Path silentPath = tmp.resolve("silence.ogg");
				Files.write(silentPath, silentOgg);
				PCM silentPcm = PCM.load(silentPath, drvRaw);
				check(silentPcm instanceof ShortDirectPCM && silentPcm.len == 2,
						"all-silence OGG must retain 1 frame (2 samples), got " + (silentPcm == null ? "null" : silentPcm.len));
				check(silentPcm.slice(0L, 20L) == null, "48kHz 20us slice must be null");
				PCM slice21 = silentPcm.slice(0L, 21L);
				check(slice21 != null && slice21.len == 2, "48kHz 21us slice must retain 1 frame");
				check(silentPcm.slice(-1L, 0L) == null && silentPcm.slice(0L, -1L) == null, "negative slice bounds return null");

				// 4. Stereo 44.1kHz OGG -> stereo 48kHz via PCM.load (full decode + trim + fast 16-bit resample + single direct alloc)
				short[] stereo44 = new short[2205 * 2];
				for (int i = 0; i < 2205; i++) {
					short v = (short) (Math.sin(2.0 * Math.PI * 500.0 * i / 44100.0) * 14000.0);
					stereo44[i * 2] = v;
					stereo44[i * 2 + 1] = (short) -v;
				}
				Path stereo44Path = tmp.resolve("stereo44.ogg");
				Files.write(stereo44Path, encodeVorbisOgg(44100, 2, stereo44));
				OggVorbisDecoder.resetStatsForTest();
				PCM converted = PCM.load(stereo44Path, drv48Stereo);
				check(OggVorbisDecoder.snapshotStats().nativeSuccess == 1, "44.1kHz OGG must hit native STBVorbis path");
				check(converted instanceof ShortDirectPCM
						&& converted.channels == 2 && converted.sampleRate == 48000 && converted.len > 0,
						"44.1kHz OGG must convert cleanly to stereo 48kHz ShortDirectPCM");
				ShortDirectPCM sdp = (ShortDirectPCM) converted;
				check(sdp.sample.capacity() == sdp.sample.limit(), "converted OGG DirectByteBuffer capacity == limit");
			} finally {
				if (prev == null) System.clearProperty(OggVorbisDecoder.DECODER_PROPERTY);
				else System.setProperty(OggVorbisDecoder.DECODER_PROPERTY, prev);
			}
		} finally {
			deleteRecursively(tmp);
		}
	}

	/**
	 * Verifies that an empty/out-of-bounds slice on a wavId (e.g. a tail slice beyond strict Vorbis EOS)
	 * never aborts registration of subsequent full keysounds or valid partial slices on the same wavId,
	 * regardless of note ordering (tail-first vs tail-last) and across both stb and jorbis decoders.
	 */
	private static void verifySetModelDualOrderNullSliceRetention() throws Exception {
		Path tmp = Files.createTempDirectory("p4a2-setmodel-order-");
		String prev = System.getProperty(OggVorbisDecoder.DECODER_PROPERTY);
		try {
			// Short 48kHz stereo clip (129 active frames, ~2.687ms) so a 10ms tail slice is always null
			// while full (0,0) and partial (0,1000us) are valid.
			short[] samples = new short[129 * 2];
			for (int f = 0; f < 129; f++) {
				short v = (short) (Math.sin(2.0 * Math.PI * 1000.0 * f / 48000.0) * 18000.0);
				samples[f * 2] = v;
				samples[f * 2 + 1] = v;
			}
			Files.write(tmp.resolve("short.ogg"), encodeVorbisOgg(48000, 2, samples));

			for (String mode : new String[] { "jorbis", "stb" }) {
				System.setProperty(OggVorbisDecoder.DECODER_PROPERTY, mode);
				// 10ms exceeds strict Vorbis EOS (2.687ms) on stb while 50ms exceeds JOrbis block padding (~21.3ms) too.
				long[] tailStarts = "stb".equals(mode) ? new long[] { 10_000L, 50_000L } : new long[] { 50_000L };
				for (long tailStartUs : tailStarts) {
					for (boolean tailFirst : new boolean[] { true, false }) {
						DummyDriver drv = new DummyDriver(2, 48000);
						try {
							BMSModel model = new BMSModel();
							model.setMode(Mode.BEAT_7K);
							model.setWavList(new String[] { "short.ogg" });
							Note tail = new NormalNote(0, tailStartUs, 0L);
							Note full = new NormalNote(0);
							Note part = new NormalNote(0, 0L, 1_000L);
							Note[] order = tailFirst ? new Note[] { tail, full, part } : new Note[] { full, part, tail };
							TimeLine[] tls = new TimeLine[3];
							for (int i = 0; i < 3; i++) {
								tls[i] = new TimeLine(i, i * 100_000L, 8);
								tls[i].setNote(0, order[i]);
							}
							model.setAllTimeLine(tls);
							drv.setModel(model, SongResources.local(tmp.resolve("test.bms")));
							long tailUs = drv.getNoteDurationMicros(tail);
							long fullUs = drv.getNoteDurationMicros(full);
							long partUs = drv.getNoteDurationMicros(part);
							check(tailUs == 0L, mode + " " + (tailFirst ? "tail-first" : "tail-last")
									+ " start=" + tailStartUs + " out-of-bounds tail slice must be 0us, got " + tailUs);
							check(fullUs > 0L, mode + " " + (tailFirst ? "tail-first" : "tail-last")
									+ " full keysound must not be dropped after null slice: fullUs=" + fullUs);
							check(partUs == 1_000L, mode + " " + (tailFirst ? "tail-first" : "tail-last")
									+ " valid partial slice must not be dropped after null slice: partUs=" + partUs);
							check(drv.getProgress() == 1.0f, "setModel progress must reach 1.0");
						} finally {
							drv.dispose();
						}
					}
				}
			}
		} finally {
			if (prev == null) System.clearProperty(OggVorbisDecoder.DECODER_PROPERTY);
			else System.setProperty(OggVorbisDecoder.DECODER_PROPERTY, prev);
			deleteRecursively(tmp);
		}
	}

	private static void verifyFast16BitResamplerParity() {
		int[][] cases = {
			{ 1, 44100, 48000, 777 },
			{ 2, 44100, 48000, 1500 },
			{ 2, 48000, 44100, 1500 },
			{ 1, 22050, 48000, 513 },
			{ 4, 96000, 44100, 999 },
			{ 2, 44100, 44100, 256 }
		};
		for (int[] c : cases) {
			int ch = c[0], srcRate = c[1], dstRate = c[2], frames = c[3];
			int bytes = frames * ch * 2;
			byte[] raw = new byte[bytes];
			long rng = 0x123456789ABCDEFL ^ (ch * 31L + srcRate * 7L + dstRate);
			for (int i = 0; i < bytes; i += 2) {
				rng = rng * 6364136223846793005L + 1442695040888963407L;
				short v = (short) (rng >>> 48);
				raw[i] = (byte) v;
				raw[i + 1] = (byte) (v >>> 8);
			}
			// Heap ByteBuffer -> exercises fast 16-bit array resampler; DirectByteBuffer -> exercises generic reference path
			ByteBuffer heapSrc = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
			ByteBuffer directSrc = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN);
			directSrc.put(raw);
			directSrc.flip();

			ByteBuffer fastOut = PCM.PCMLoader.changeSampleRate(heapSrc, ch, srcRate, dstRate, 16);
			ByteBuffer refOut = PCM.PCMLoader.changeSampleRate(directSrc, ch, srcRate, dstRate, 16);
			check(fastOut.limit() == refOut.limit(),
					"resampler length mismatch for " + Arrays.toString(c) + ": " + fastOut.limit() + " vs " + refOut.limit());
			byte[] fastBytes = new byte[fastOut.limit()];
			byte[] refBytes = new byte[refOut.limit()];
			fastOut.duplicate().get(fastBytes);
			refOut.duplicate().get(refBytes);
			check(Arrays.equals(fastBytes, refBytes),
					"fast 16-bit resampler must match generic reference bit-for-bit for " + Arrays.toString(c));
		}
	}

	private static byte[] encodeVorbisOgg(int rate, int channels, short[] interleavedPcm) throws Exception {
		Path tmp = Files.createTempFile("p4a2-vorbis-custom-", ".ogg");
		try {
			FFmpegFrameRecorder rec = new FFmpegFrameRecorder(tmp.toFile(), channels);
			rec.setFormat("ogg");
			rec.setAudioCodec(avcodec.AV_CODEC_ID_VORBIS);
			rec.setSampleRate(rate);
			rec.setAudioBitrate(96000);
			rec.start();
			rec.recordSamples(rate, channels, ShortBuffer.wrap(interleavedPcm));
			rec.stop();
			rec.release();
			return Files.readAllBytes(tmp);
		} finally {
			Files.deleteIfExists(tmp);
		}
	}

	private static void verifyPcmSingleExactDirectAllocationAndTrimming(byte[] ogg44) throws Exception {
		Path tmp = Files.createTempDirectory("p4a2-pcm-");
		try {
			// 1. 16-bit mono 44.1kHz WAV with 90% trailing silence -> converted to 2ch 48kHz
			int activeFrames = 441;
			int silenceFrames = 4410; // 10x trailing silence
			byte[] wavBytes = buildWav16(1, 44100, activeFrames, silenceFrames);
			Path wavPath = tmp.resolve("trimmed.wav");
			Files.write(wavPath, wavBytes);

			DummyDriver drv48 = new DummyDriver(2, 48000);
			// Warmup driver classloading
			PCM warm = PCM.load(wavPath, drv48);
			check(warm instanceof ShortDirectPCM, "16-bit WAV must load as ShortDirectPCM");
			warm = null;
			System.gc();
			Thread.sleep(40);

			long[] before = directStats();
			PCM loaded = PCM.load(wavPath, drv48);
			long[] after = directStats();

			check(loaded instanceof ShortDirectPCM, "expected ShortDirectPCM");
			ShortDirectPCM sdp = (ShortDirectPCM) loaded;
			check(sdp.sample.isDirect(), "sample must be DirectByteBuffer");
			check(sdp.sample.order() == ByteOrder.LITTLE_ENDIAN, "sample must be LITTLE_ENDIAN");
			check(sdp.sample.position() == 0, "sample position must be 0");
			check(sdp.sample.capacity() == sdp.sample.limit(),
					"DirectByteBuffer capacity must equal trimmed/converted limit: cap=" + sdp.sample.capacity()
							+ " lim=" + sdp.sample.limit());
			int expectedFrames = (int) (((long) activeFrames) * 48000L / 44100L);
			int expectedBytes = expectedFrames * 2 * 2;
			check(sdp.sample.capacity() == expectedBytes,
					"trailing silence must be compacted before direct alloc: expected=" + expectedBytes + " got=" + sdp.sample.capacity());
			check(after[0] - before[0] == 1 && after[1] - before[1] == expectedBytes,
					"PCM.load must allocate EXACTLY 1 DirectByteBuffer of exact final bytes: dCount=" + (after[0] - before[0])
							+ " dBytes=" + (after[1] - before[1]) + " expected=" + expectedBytes);
			java.lang.ref.Reference.reachabilityFence(sdp);

			// 2. OGG 44.1kHz -> 48kHz through PCM.load also allocates EXACTLY 1 DirectByteBuffer
			Path oggPath = tmp.resolve("clip.ogg");
			Files.write(oggPath, ogg44);
			System.gc();
			Thread.sleep(40);
			before = directStats();
			PCM oggLoaded = PCM.load(oggPath, drv48);
			after = directStats();
			check(oggLoaded instanceof ShortDirectPCM, "OGG must load as ShortDirectPCM");
			ShortDirectPCM oggSdp = (ShortDirectPCM) oggLoaded;
			check(oggSdp.sample.capacity() == oggSdp.sample.limit(), "OGG DirectByteBuffer capacity == limit");
			check(after[0] - before[0] == 1 && after[1] - before[1] == oggSdp.sample.capacity(),
					"OGG PCM.load must allocate EXACTLY 1 DirectByteBuffer (0 OggInputStream 2MB direct churn): dCount="
							+ (after[0] - before[0]) + " dBytes=" + (after[1] - before[1]) + " cap=" + oggSdp.sample.capacity());
			java.lang.ref.Reference.reachabilityFence(oggSdp);
		} finally {
			deleteRecursively(tmp);
		}
	}

	private static void verifyPcmFormatsAndBoundaries() throws Exception {
		Path tmp = Files.createTempDirectory("p4a2-pcm-fmt-");
		try {
			DummyDriver rawDrv = new DummyDriver(0, 0);

			// 1. All-silence 16-bit WAV retains at least 1 frame (not 0 samples)
			Path silentWav = tmp.resolve("silent16.wav");
			Files.write(silentWav, buildWav16(2, 48000, 0, 100));
			PCM silentPcm = PCM.load(silentWav, rawDrv);
			check(silentPcm instanceof ShortDirectPCM && silentPcm.len == 2,
					"all-silence 16-bit WAV must keep 1 frame (2 samples), got " + (silentPcm == null ? "null" : silentPcm.len));

			// 2. 8-bit WAV -> BytePCM (heap, preserves 0x80 behavior)
			Path wav8 = tmp.resolve("pcm8.wav");
			Files.write(wav8, buildRawWav(1, 1, 44100, 8, new byte[] { (byte) 0x80, (byte) 0xC0, (byte) 0x40, (byte) 0x80 }));
			PCM pcm8 = PCM.load(wav8, rawDrv);
			check(pcm8 instanceof BytePCM && pcm8.len == 4, "8-bit WAV must stay BytePCM with 0x80 untouched");

			// 3. 24-bit WAV -> FloatPCM with negative sign extension preserved
			byte[] data24 = new byte[] {
				0x00, 0x00, 0x40,       // +0.5
				0x00, 0x00, (byte) 0xC0 // -0.5 (negative 24-bit sign extension!)
			};
			Path wav24 = tmp.resolve("pcm24.wav");
			Files.write(wav24, buildRawWav(1, 1, 48000, 24, data24));
			PCM pcm24 = PCM.load(wav24, rawDrv);
			check(pcm24 instanceof FloatPCM, "24-bit WAV must stay FloatPCM");
			FloatPCM fp24 = (FloatPCM) pcm24;
			check(fp24.sample[0] > 0.49f && fp24.sample[1] < -0.49f,
					"24-bit sign extension preserved: " + Arrays.toString(fp24.sample));

			// 4. 32-bit IEEE float WAV -> FloatPCM
			ByteBuffer fbuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
			fbuf.putFloat(0.25f).putFloat(-0.75f);
			Path wav32 = tmp.resolve("pcm32.wav");
			Files.write(wav32, buildRawWav(3, 1, 48000, 32, fbuf.array()));
			PCM pcm32 = PCM.load(wav32, rawDrv);
			check(pcm32 instanceof FloatPCM, "32-bit float WAV must stay FloatPCM");
			FloatPCM fp32 = (FloatPCM) pcm32;
			check(Math.abs(fp32.sample[0] - 0.25f) < 1e-6f && Math.abs(fp32.sample[1] + 0.75f) < 1e-6f,
					"32-bit float samples preserved: " + Arrays.toString(fp32.sample));

			// 5. >2 channels (4ch 16-bit WAV with 2 extra trailing garbage bytes) aligns on full frameBytes (8 B)
			byte[] data4ch = new byte[18]; // 2 full 4ch frames (16B) + 2 truncated bytes
			ByteBuffer bb4 = ByteBuffer.wrap(data4ch).order(ByteOrder.LITTLE_ENDIAN);
			bb4.putShort(0, (short) 1000).putShort(2, (short) 2000).putShort(4, (short) 3000).putShort(6, (short) 4000);
			bb4.putShort(8, (short) 5000).putShort(10, (short) 6000).putShort(12, (short) 7000).putShort(14, (short) 8000);
			bb4.putShort(16, (short) 9999);
			Path wav4ch = tmp.resolve("pcm4ch.wav");
			Files.write(wav4ch, buildRawWav(1, 4, 48000, 16, data4ch));
			PCM pcm4ch = PCM.load(wav4ch, rawDrv);
			check(pcm4ch instanceof ShortDirectPCM && pcm4ch.channels == 4 && pcm4ch.len == 8,
					"4ch 16-bit WAV must align to full 8-byte frame boundary: len=" + (pcm4ch == null ? "null" : pcm4ch.len));

			// 6. Zero sample rate rejects cleanly (returns null via PCM.load / throws in PCMLoader)
			Path badRate = tmp.resolve("badrate.wav");
			Files.write(badRate, buildRawWav(1, 2, 0, 16, new byte[] { 1, 2, 3, 4 }));
			boolean threw = false;
			try {
				new PCM.PCMLoader(rawDrv).loadPCM(badRate);
			} catch (IOException expected) {
				threw = true;
			}
			check(threw, "zero sample rate WAV must throw IOException");
		} finally {
			deleteRecursively(tmp);
		}
	}

	private static byte[] synthesizeVorbisOgg(int rate, double freq, double secs) throws Exception {
		Path tmp = Files.createTempFile("p4a2-vorbis-", ".ogg");
		try {
			FFmpegFrameRecorder rec = new FFmpegFrameRecorder(tmp.toFile(), 2);
			rec.setFormat("ogg");
			rec.setAudioCodec(avcodec.AV_CODEC_ID_VORBIS);
			rec.setSampleRate(rate);
			rec.setAudioBitrate(96000);
			rec.start();
			int frames = (int) (rate * secs);
			short[] pcm = new short[frames * 2];
			long rng = 0x5DEECE66DL ^ rate;
			for (int i = 0; i < frames; i++) {
				double t = (double) i / rate;
				rng = rng * 6364136223846793005L + 1442695040888963407L;
				double noiseL = ((double) ((int) (rng >>> 33)) / (double) Integer.MAX_VALUE) * 2.0 - 1.0;
				rng = rng * 6364136223846793005L + 1442695040888963407L;
				double noiseR = ((double) ((int) (rng >>> 33)) / (double) Integer.MAX_VALUE) * 2.0 - 1.0;
				double l = Math.sin(2.0 * Math.PI * freq * t) * 18000.0 + noiseL * 11000.0;
				double r = Math.cos(2.0 * Math.PI * (freq * 1.5) * t) * 16000.0 + noiseR * 12000.0;
				pcm[i * 2] = (short) Math.max(-32768, Math.min(32767, (int) l));
				pcm[i * 2 + 1] = (short) Math.max(-32768, Math.min(32767, (int) r));
			}
			rec.recordSamples(rate, 2, ShortBuffer.wrap(pcm));
			rec.stop();
			rec.release();
			return Files.readAllBytes(tmp);
		} finally {
			Files.deleteIfExists(tmp);
		}
	}

	private static byte[] buildWav16(int channels, int rate, int activeFrames, int silenceFrames) {
		int totalFrames = activeFrames + silenceFrames;
		byte[] pcm = new byte[totalFrames * channels * 2];
		ByteBuffer bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
		for (int f = 0; f < activeFrames; f++) {
			short val = (short) ((f % 32 == 0) ? 12000 : ((f % 32) * 300 - 4000));
			if (val == 0) val = 100;
			for (int c = 0; c < channels; c++) {
				bb.putShort((f * channels + c) * 2, val);
			}
		}
		return buildRawWav(1, channels, rate, 16, pcm);
	}

	private static byte[] buildRawWav(int formatTag, int channels, int rate, int bitsPerSample, byte[] data) {
		int blockAlign = channels * (bitsPerSample / 8);
		int byteRate = rate * blockAlign;
		ByteBuffer bb = ByteBuffer.allocate(44 + data.length).order(ByteOrder.LITTLE_ENDIAN);
		bb.put(new byte[] { 'R', 'I', 'F', 'F' });
		bb.putInt(36 + data.length);
		bb.put(new byte[] { 'W', 'A', 'V', 'E' });
		bb.put(new byte[] { 'f', 'm', 't', ' ' });
		bb.putInt(16);
		bb.putShort((short) formatTag);
		bb.putShort((short) channels);
		bb.putInt(rate);
		bb.putInt(byteRate);
		bb.putShort((short) blockAlign);
		bb.putShort((short) bitsPerSample);
		bb.put(new byte[] { 'd', 'a', 't', 'a' });
		bb.putInt(data.length);
		bb.put(data);
		return bb.array();
	}

	private static int findOggPageOffset(byte[] data, int pageIndex) {
		int found = 0;
		for (int i = 0; i <= data.length - 4; i++) {
			if (data[i] == 'O' && data[i + 1] == 'g' && data[i + 2] == 'g' && data[i + 3] == 'S') {
				if (found == pageIndex) {
					return i;
				}
				found++;
			}
		}
		return -1;
	}

	private static byte[] concat(byte[] a, byte[] b) {
		byte[] r = new byte[a.length + b.length];
		System.arraycopy(a, 0, r, 0, a.length);
		System.arraycopy(b, 0, r, a.length, b.length);
		return r;
	}

	private static long[] directStats() {
		for (BufferPoolMXBean b : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
			if ("direct".equals(b.getName())) {
				return new long[] { b.getCount(), b.getMemoryUsed() };
			}
		}
		return new long[] { 0, 0 };
	}

	private static void deleteRecursively(Path root) throws IOException {
		try (var stream = Files.walk(root)) {
			stream.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
				try { Files.deleteIfExists(p); } catch (IOException ignored) {}
			});
		}
	}

	private static void check(boolean cond, String msg) {
		if (!cond) throw new AssertionError(msg);
	}
}
