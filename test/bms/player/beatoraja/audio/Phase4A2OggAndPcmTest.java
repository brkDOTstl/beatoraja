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

import bms.player.beatoraja.song.SongResource;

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
