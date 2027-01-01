package bms.player.beatoraja.audio;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import com.badlogic.gdx.utils.StreamUtils.OptimizedByteArrayOutputStream;
import com.jcraft.jogg.Packet;
import com.jcraft.jogg.Page;
import com.jcraft.jogg.StreamState;
import com.jcraft.jogg.SyncState;
import com.jcraft.jorbis.Block;
import com.jcraft.jorbis.Comment;
import com.jcraft.jorbis.DspState;
import com.jcraft.jorbis.Info;

/**
 * Ogg Vorbis decoder providing:
 * <ul>
 *   <li>{@link #decode(InputStream)}: pure-heap {@code jogg}/{@code jorbis} reference path matching
 *       LibGDX {@code OggInputStream} bit-for-bit with zero off-heap {@code DirectByteBuffer}s.</li>
 *   <li>{@link #decodeForPlayback(InputStream)}: native {@code lwjgl-stb} ({@code STBVorbis}) fast path
 *       for clean single logical Vorbis streams using float interleaved decoding plus exact legacy
 *       quantization ({@code (int) ((double) sample * 32767.0)} clamped to {@code [-32768, 32767]}),
 *       obeying RFC Vorbis EOS {@code granulepos} while automatically falling back to {@link #decode(InputStream)}
 *       on chained streams, trailing data, missing EOS, bad page CRC32, corrupt/truncated files, native
 *       errors, or {@code -Dbeatoraja.audio.oggDecoder=jorbis}.</li>
 * </ul>
 * <p>
 * Both paths allocate zero JVM {@code DirectByteBuffer}s counted by {@code BufferPoolMXBean("direct")}
 * and keep all decoding state strictly per-invocation so {@code parallelStream()} song loading is thread-safe.
 */
final class OggVorbisDecoder {

	static final String DECODER_PROPERTY = "beatoraja.audio.oggDecoder";

	private static final int READ_CHUNK_SIZE = 4096;
	private static final int RAW_SLAB_SIZE = 64 * 1024;
	private static final int MIN_INITIAL_BUFFER = 4096;
	private static final int DEFAULT_INITIAL_BUFFER = 16384;
	private static final int MAX_INITIAL_BUFFER = 256 * 1024;
	private static final int MAX_RAW_INITIAL_BUFFER = 1024 * 1024;
	private static final int MAX_PREALLOC_PCM_BYTES = 32 * 1024 * 1024;
	private static final int BASE_CONV_BYTES = 4096;
	private static final int STB_CHUNK_FRAMES = 4096;
	private static final int OGG_PAGE_HEADER_BYTES = 27;

	private static final int[] OGG_CRC_TABLE = buildOggCrcTable();

	private static final AtomicLong NATIVE_SUCCESS_COUNT = new AtomicLong();
	private static final AtomicLong JORBIS_FALLBACK_COUNT = new AtomicLong();
	private static final AtomicLong IRREGULAR_FALLBACK_COUNT = new AtomicLong();
	private static final AtomicLong NATIVE_ERROR_FALLBACK_COUNT = new AtomicLong();

	static final class DecodedOgg {
		final byte[] data;
		final int size;
		final int channels;
		final int sampleRate;

		DecodedOgg(byte[] data, int size, int channels, int sampleRate) {
			this.data = data;
			this.size = size;
			this.channels = channels;
			this.sampleRate = sampleRate;
		}
	}

	static final class DecodedDirectPcm {
		final ByteBuffer directPcm;
		final DecodedOgg fallbackHeap;
		final int channels;
		final int sampleRate;

		private DecodedDirectPcm(ByteBuffer directPcm, DecodedOgg fallbackHeap, int channels, int sampleRate) {
			this.directPcm = directPcm;
			this.fallbackHeap = fallbackHeap;
			this.channels = channels;
			this.sampleRate = sampleRate;
		}

		static DecodedDirectPcm direct(ByteBuffer directPcm, int channels, int sampleRate) {
			return new DecodedDirectPcm(directPcm, null, channels, sampleRate);
		}

		static DecodedDirectPcm heap(DecodedOgg fallbackHeap) {
			return new DecodedDirectPcm(null, fallbackHeap, fallbackHeap.channels, fallbackHeap.sampleRate);
		}
	}

	static final class DecodeStats {
		final long nativeSuccess;
		final long jorbisFallback;
		final long irregularFallback;
		final long nativeErrorFallback;

		DecodeStats(long nativeSuccess, long jorbisFallback, long irregularFallback, long nativeErrorFallback) {
			this.nativeSuccess = nativeSuccess;
			this.jorbisFallback = jorbisFallback;
			this.irregularFallback = irregularFallback;
			this.nativeErrorFallback = nativeErrorFallback;
		}
	}

	private OggVorbisDecoder() {
	}

	static boolean isNativeDecoderEnabled() {
		String prop = System.getProperty(DECODER_PROPERTY);
		if (prop == null || prop.isBlank()) {
			return true;
		}
		String mode = prop.trim().toLowerCase(Locale.ROOT);
		return !"jorbis".equals(mode) && !"legacy".equals(mode)
				&& !"false".equals(mode) && !"off".equals(mode) && !"0".equals(mode);
	}

	static DecodeStats snapshotStats() {
		return new DecodeStats(
				NATIVE_SUCCESS_COUNT.get(),
				JORBIS_FALLBACK_COUNT.get(),
				IRREGULAR_FALLBACK_COUNT.get(),
				NATIVE_ERROR_FALLBACK_COUNT.get());
	}

	static void resetStatsForTest() {
		NATIVE_SUCCESS_COUNT.set(0L);
		JORBIS_FALLBACK_COUNT.set(0L);
		IRREGULAR_FALLBACK_COUNT.set(0L);
		NATIVE_ERROR_FALLBACK_COUNT.set(0L);
	}

	/**
	 * Decodes an Ogg Vorbis stream for 16-bit playback directly into a single exact-sized
	 * little-endian {@code DirectByteBuffer} using chunked non-humongous input reads (64 KiB slabs)
	 * and deterministically freed native {@code MemoryUtil} staging, avoiding G1 humongous heap
	 * {@code byte[]} allocations for large OGG files. Falls back transparently to pure-heap JOrbis
	 * on chained, corrupt, truncated, irregular, or disabled streams.
	 */
	static DecodedDirectPcm decodeForDirectPcm(InputStream input, int preferredChannels, int preferredSampleRate)
			throws IOException {
		if (input == null) {
			throw new IOException("Ogg input stream is null");
		}
		if (!isNativeDecoderEnabled()) {
			JORBIS_FALLBACK_COUNT.incrementAndGet();
			return DecodedDirectPcm.heap(decode(input));
		}

		final List<byte[]> slabs = new ArrayList<>();
		long totalLenLong = 0L;
		byte[] current = new byte[RAW_SLAB_SIZE];
		int currentUsed = 0;
		int read;
		while ((read = input.read(current, currentUsed, current.length - currentUsed)) >= 0) {
			if (read > 0) {
				currentUsed += read;
				totalLenLong += read;
				if (currentUsed == current.length) {
					slabs.add(current);
					current = new byte[RAW_SLAB_SIZE];
					currentUsed = 0;
				}
			}
		}
		if (currentUsed > 0) {
			slabs.add(current);
		}
		final int lastSlabLen = currentUsed > 0 ? currentUsed : RAW_SLAB_SIZE;
		if (totalLenLong > Integer.MAX_VALUE) {
			throw new IOException("Ogg stream too large: " + totalLenLong);
		}
		final int rawLen = (int) totalLenLong;

		DecodedDirectPcm directResult = null;
		boolean cleanStream = false;
		if (rawLen >= OGG_PAGE_HEADER_BYTES + 30) {
			ByteBuffer nativeInput = null;
			try {
				nativeInput = MemoryUtil.memAlloc(rawLen);
				for (int i = 0; i < slabs.size(); i++) {
					byte[] slab = slabs.get(i);
					int len = (i == slabs.size() - 1) ? lastSlabLen : slab.length;
					nativeInput.put(slab, 0, len);
				}
				nativeInput.flip();

				cleanStream = isCleanSingleVorbisStream(nativeInput, rawLen);
				if (cleanStream) {
					directResult = tryDecodeNativeStbDirect(nativeInput, preferredChannels, preferredSampleRate);
				}
			} finally {
				if (nativeInput != null) {
					MemoryUtil.memFree(nativeInput);
				}
			}
		}

		if (directResult != null) {
			NATIVE_SUCCESS_COUNT.incrementAndGet();
			return directResult;
		}
		if (!cleanStream) {
			IRREGULAR_FALLBACK_COUNT.incrementAndGet();
		}
		JORBIS_FALLBACK_COUNT.incrementAndGet();
		return DecodedDirectPcm.heap(decode(new ChunkedInputStream(slabs, lastSlabLen, rawLen)));
	}

	/**
	 * Decodes an Ogg Vorbis stream for audio playback, using native {@code STBVorbis} float decoding
	 * with legacy quantization on clean single logical Vorbis streams and falling back transparently
	 * to {@link #decode(InputStream)} on chained, corrupt, truncated, non-Vorbis, or disabled paths.
	 */
	static DecodedOgg decodeForPlayback(InputStream input) throws IOException {
		if (input == null) {
			throw new IOException("Ogg input stream is null");
		}
		if (!isNativeDecoderEnabled()) {
			JORBIS_FALLBACK_COUNT.incrementAndGet();
			return decode(input);
		}
		int available = 0;
		try {
			available = input.available();
		} catch (IOException ignored) {
		}
		int initialCap = available > 0
				? Math.max(MIN_INITIAL_BUFFER, Math.min(available, MAX_RAW_INITIAL_BUFFER))
				: DEFAULT_INITIAL_BUFFER;
		OptimizedByteArrayOutputStream rawOut = new OptimizedByteArrayOutputStream(initialCap);
		byte[] readBuf = new byte[8192];
		int read;
		while ((read = input.read(readBuf)) >= 0) {
			if (read > 0) {
				rawOut.write(readBuf, 0, read);
			}
		}
		byte[] raw = rawOut.getBuffer();
		int rawLen = rawOut.size();

		if (isCleanSingleVorbisStream(raw, rawLen)) {
			DecodedOgg decoded = tryDecodeNativeStb(raw, rawLen);
			if (decoded != null) {
				NATIVE_SUCCESS_COUNT.incrementAndGet();
				return decoded;
			}
		} else {
			IRREGULAR_FALLBACK_COUNT.incrementAndGet();
		}

		JORBIS_FALLBACK_COUNT.incrementAndGet();
		return decode(new ByteArrayInputStream(raw, 0, rawLen));
	}

	/**
	 * Verifies in O(N) with zero heap allocations that {@code data[0..length)} is a single,
	 * structurally intact, CRC32-valid Ogg Vorbis logical bitstream terminating cleanly at EOS
	 * with no chained logical bitstreams or trailing garbage.
	 */
	static boolean isCleanSingleVorbisStream(byte[] data, int length) {
		if (data == null || length < OGG_PAGE_HEADER_BYTES + 30) {
			return false;
		}
		int pos = 0;
		int serialNo = 0;
		int expectedSeq = 0;
		int pageCount = 0;
		boolean sawEos = false;

		while (pos < length) {
			if (sawEos) {
				// Chained logical bitstream or trailing bytes after EOS -> route to JOrbis.
				return false;
			}
			if (pos + OGG_PAGE_HEADER_BYTES > length) {
				return false;
			}
			if (data[pos] != 'O' || data[pos + 1] != 'g' || data[pos + 2] != 'g' || data[pos + 3] != 'S') {
				return false;
			}
			if (data[pos + 4] != 0) {
				return false;
			}
			int headerType = data[pos + 5] & 0xFF;
			int pageSerial = readIntLE(data, pos + 14);
			int pageSeq = readIntLE(data, pos + 18);
			int expectedCrc = readIntLE(data, pos + 22);
			int segCount = data[pos + 26] & 0xFF;

			int segTableEnd = pos + OGG_PAGE_HEADER_BYTES + segCount;
			if (segTableEnd > length) {
				return false;
			}
			int bodySize = 0;
			for (int i = pos + OGG_PAGE_HEADER_BYTES; i < segTableEnd; i++) {
				bodySize += data[i] & 0xFF;
			}
			int pageLen = OGG_PAGE_HEADER_BYTES + segCount + bodySize;
			if (pos + pageLen > length) {
				return false;
			}

			boolean bos = (headerType & 0x02) != 0;
			boolean continued = (headerType & 0x01) != 0;
			boolean eos = (headerType & 0x04) != 0;

			if (pageCount == 0) {
				if (!bos || continued || bodySize < 30) {
					return false;
				}
				if (data[segTableEnd] != 1
						|| data[segTableEnd + 1] != 'v' || data[segTableEnd + 2] != 'o'
						|| data[segTableEnd + 3] != 'r' || data[segTableEnd + 4] != 'b'
						|| data[segTableEnd + 5] != 'i' || data[segTableEnd + 6] != 's') {
					return false;
				}
				serialNo = pageSerial;
			} else {
				if (bos || pageSerial != serialNo) {
					return false;
				}
			}
			if (pageSeq != expectedSeq) {
				return false;
			}
			if (!verifyPageCrc(data, pos, pageLen, expectedCrc)) {
				return false;
			}
			if (eos) {
				sawEos = true;
			}
			pos += pageLen;
			expectedSeq++;
			pageCount++;
		}

		return sawEos && pageCount >= 2 && pos == length;
	}

	static boolean isCleanSingleVorbisStream(ByteBuffer data, int length) {
		if (data == null || length < OGG_PAGE_HEADER_BYTES + 30) {
			return false;
		}
		int pos = 0;
		int serialNo = 0;
		int expectedSeq = 0;
		int pageCount = 0;
		boolean sawEos = false;

		while (pos < length) {
			if (sawEos) {
				return false;
			}
			if (pos + OGG_PAGE_HEADER_BYTES > length) {
				return false;
			}
			if (data.get(pos) != 'O' || data.get(pos + 1) != 'g'
					|| data.get(pos + 2) != 'g' || data.get(pos + 3) != 'S') {
				return false;
			}
			if (data.get(pos + 4) != 0) {
				return false;
			}
			int headerType = data.get(pos + 5) & 0xFF;
			int pageSerial = readIntLE(data, pos + 14);
			int pageSeq = readIntLE(data, pos + 18);
			int expectedCrc = readIntLE(data, pos + 22);
			int segCount = data.get(pos + 26) & 0xFF;

			int segTableEnd = pos + OGG_PAGE_HEADER_BYTES + segCount;
			if (segTableEnd > length) {
				return false;
			}
			int bodySize = 0;
			for (int i = pos + OGG_PAGE_HEADER_BYTES; i < segTableEnd; i++) {
				bodySize += data.get(i) & 0xFF;
			}
			int pageLen = OGG_PAGE_HEADER_BYTES + segCount + bodySize;
			if (pos + pageLen > length) {
				return false;
			}

			boolean bos = (headerType & 0x02) != 0;
			boolean continued = (headerType & 0x01) != 0;
			boolean eos = (headerType & 0x04) != 0;

			if (pageCount == 0) {
				if (!bos || continued || bodySize < 30) {
					return false;
				}
				if (data.get(segTableEnd) != 1
						|| data.get(segTableEnd + 1) != 'v' || data.get(segTableEnd + 2) != 'o'
						|| data.get(segTableEnd + 3) != 'r' || data.get(segTableEnd + 4) != 'b'
						|| data.get(segTableEnd + 5) != 'i' || data.get(segTableEnd + 6) != 's') {
					return false;
				}
				serialNo = pageSerial;
			} else {
				if (bos || pageSerial != serialNo) {
					return false;
				}
			}
			if (pageSeq != expectedSeq) {
				return false;
			}
			if (!verifyPageCrc(data, pos, pageLen, expectedCrc)) {
				return false;
			}
			if (eos) {
				sawEos = true;
			}
			pos += pageLen;
			expectedSeq++;
			pageCount++;
		}

		return sawEos && pageCount >= 2 && pos == length;
	}

	private static DecodedDirectPcm tryDecodeNativeStbDirect(ByteBuffer nativeInput,
			int preferredChannels, int preferredSampleRate) {
		FloatBuffer nativeFloatBuf = null;
		ByteBuffer nativePcm = null;
		long decoder = 0L;
		try {
			int[] error = new int[1];
			decoder = STBVorbis.stb_vorbis_open_memory(nativeInput, error, null);
			if (decoder == 0L || error[0] != STBVorbis.VORBIS__no_error) {
				NATIVE_ERROR_FALLBACK_COUNT.incrementAndGet();
				return null;
			}

			int channels;
			int sampleRate;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				STBVorbisInfo info = STBVorbisInfo.calloc(stack);
				STBVorbis.stb_vorbis_get_info(decoder, info);
				channels = info.channels();
				sampleRate = info.sample_rate();
			}
			if (channels <= 0 || channels > 255 || sampleRate <= 0) {
				NATIVE_ERROR_FALLBACK_COUNT.incrementAndGet();
				return null;
			}

			int estimatedFrames = STBVorbis.stb_vorbis_stream_length_in_samples(decoder);
			int nativeCap = DEFAULT_INITIAL_BUFFER;
			if (estimatedFrames > 0) {
				long bytes = (long) estimatedFrames * channels * 2L;
				nativeCap = (int) Math.max(MIN_INITIAL_BUFFER, Math.min(bytes, MAX_PREALLOC_PCM_BYTES));
			}
			nativePcm = MemoryUtil.memAlloc(nativeCap).order(ByteOrder.LITTLE_ENDIAN);

			int chunkFrames = channels <= 2 ? STB_CHUNK_FRAMES : Math.max(256, 8192 / channels);
			int chunkSamples = chunkFrames * channels;
			nativeFloatBuf = MemoryUtil.memAllocFloat(chunkSamples);
			float[] heapFloats = new float[chunkSamples];
			byte[] convBytes = new byte[chunkSamples * 2];

			int writtenBytes = 0;
			int framesRead;
			while ((framesRead = STBVorbis.stb_vorbis_get_samples_float_interleaved(decoder, channels, nativeFloatBuf)) > 0) {
				int sampleCount = framesRead * channels;
				nativeFloatBuf.position(0);
				nativeFloatBuf.get(heapFloats, 0, sampleCount);
				nativeFloatBuf.clear();
				int outPos = 0;
				for (int i = 0; i < sampleCount; i++) {
					int val = (int) ((double) heapFloats[i] * 32767.0);
					if (val > 32767) {
						val = 32767;
					} else if (val < -32768) {
						val = -32768;
					}
					if (val < 0) {
						val |= 0x8000;
					}
					convBytes[outPos] = (byte) val;
					convBytes[outPos + 1] = (byte) (val >>> 8);
					outPos += 2;
				}
				long needed = (long) writtenBytes + outPos;
				if (needed > Integer.MAX_VALUE) {
					NATIVE_ERROR_FALLBACK_COUNT.incrementAndGet();
					return null;
				}
				if (needed > nativeCap) {
					long grown = Math.max(needed, (long) nativeCap + (nativeCap >>> 1));
					if (grown > Integer.MAX_VALUE) {
						grown = needed;
					}
					nativePcm = MemoryUtil.memRealloc(nativePcm, (int) grown).order(ByteOrder.LITTLE_ENDIAN);
					nativeCap = (int) grown;
				}
				nativePcm.position(writtenBytes);
				nativePcm.put(convBytes, 0, outPos);
				writtenBytes += outPos;
			}

			int postError = STBVorbis.stb_vorbis_get_error(decoder);
			if (postError != STBVorbis.VORBIS__no_error || writtenBytes == 0) {
				NATIVE_ERROR_FALLBACK_COUNT.incrementAndGet();
				return null;
			}

			// Exact trailing-silence trimming matching PCM.PCMLoader (retains at least 1 frame).
			final int frameBytes = channels * 2;
			int bytes = writtenBytes - (writtenBytes % frameBytes);
			while (bytes > frameBytes) {
				boolean zero = true;
				for (int i = 0; i < frameBytes; i++) {
					if (nativePcm.get(bytes - i - 1) != 0) {
						zero = false;
						break;
					}
				}
				if (zero) {
					bytes -= frameBytes;
				} else {
					break;
				}
			}
			if (bytes < frameBytes) {
				return null;
			}

			// Optional channel conversion in native staging (exact parity with PCM.PCMLoader.changeChannels).
			if (preferredChannels != 0 && preferredChannels != channels) {
				int sourceFrames = bytes / frameBytes;
				long chCapLong = (long) sourceFrames * preferredChannels * 2L;
				if (chCapLong <= 0 || chCapLong > Integer.MAX_VALUE) {
					return null;
				}
				int chCap = (int) chCapLong;
				ByteBuffer converted = MemoryUtil.memAlloc(chCap).order(ByteOrder.LITTLE_ENDIAN);
				try {
					for (int frame = 0; frame < sourceFrames; frame++) {
						short s = nativePcm.getShort(frame * frameBytes);
						int dstBase = frame * preferredChannels * 2;
						for (int c = 0; c < preferredChannels; c++) {
							converted.putShort(dstBase + (c << 1), s);
						}
					}
				} catch (Throwable t) {
					MemoryUtil.memFree(converted);
					throw t;
				}
				MemoryUtil.memFree(nativePcm);
				nativePcm = converted;
				channels = preferredChannels;
				bytes = chCap;
			}

			// Optional 16-bit resampling straight into the single exact-sized DirectByteBuffer.
			final ByteBuffer direct;
			int outSampleRate = sampleRate;
			if (preferredSampleRate != 0 && preferredSampleRate != sampleRate) {
				int outFrameBytes = channels * 2;
				int sourceFrames = bytes / outFrameBytes;
				long targetFramesLong = (((long) sourceFrames) * preferredSampleRate) / sampleRate;
				long targetBytesLong = targetFramesLong * outFrameBytes;
				if (targetFramesLong <= 0 || targetBytesLong <= 0 || targetBytesLong > Integer.MAX_VALUE) {
					return null;
				}
				int targetFrames = (int) targetFramesLong;
				int targetBytes = (int) targetBytesLong;
				direct = PCM.getDirectByteBuffer(targetBytes);
				resample16BitNativeToDirect(nativePcm, sourceFrames, direct, targetFrames,
						channels, sampleRate, preferredSampleRate);
				direct.position(0);
				direct.limit(targetBytes);
				outSampleRate = preferredSampleRate;
			} else {
				direct = PCM.getDirectByteBuffer(bytes);
				nativePcm.position(0);
				nativePcm.limit(bytes);
				direct.position(0);
				direct.put(nativePcm);
				direct.position(0);
				direct.limit(bytes);
			}
			return DecodedDirectPcm.direct(direct, channels, outSampleRate);
		} catch (Throwable t) {
			NATIVE_ERROR_FALLBACK_COUNT.incrementAndGet();
			return null;
		} finally {
			if (decoder != 0L) {
				try {
					STBVorbis.stb_vorbis_close(decoder);
				} catch (Throwable ignored) {
				}
			}
			if (nativeFloatBuf != null) {
				MemoryUtil.memFree(nativeFloatBuf);
			}
			if (nativePcm != null) {
				MemoryUtil.memFree(nativePcm);
			}
		}
	}

	private static void resample16BitNativeToDirect(ByteBuffer src, int sourceFrames,
			ByteBuffer dst, int targetFrames,
			int channels, int sourceSampleRate, int targetSampleRate) {
		final int frameBytes = channels * 2;
		final int step = sourceSampleRate / targetSampleRate;
		final int rem = sourceSampleRate % targetSampleRate;
		int pos = 0;
		int mod = 0;
		int dstOff = 0;
		for (int frame = 0; frame < targetFrames; frame++) {
			final int srcFrameOff = pos * frameBytes;
			if (mod == 0 || pos + 1 >= sourceFrames) {
				for (int channel = 0; channel < channels; channel++) {
					dst.putShort(dstOff, src.getShort(srcFrameOff + (channel << 1)));
					dstOff += 2;
				}
			} else {
				final int nextFrameOff = srcFrameOff + frameBytes;
				final long weightPrev = targetSampleRate - mod;
				final long weightNext = mod;
				for (int channel = 0; channel < channels; channel++) {
					final int chOff = channel << 1;
					final double sample = src.getShort(srcFrameOff + chOff);
					final double nextSample = src.getShort(nextFrameOff + chOff);
					int interpolated = (int) ((sample * weightPrev + nextSample * weightNext) / targetSampleRate);
					if (interpolated > Short.MAX_VALUE) {
						interpolated = Short.MAX_VALUE;
					} else if (interpolated < Short.MIN_VALUE) {
						interpolated = Short.MIN_VALUE;
					}
					dst.putShort(dstOff, (short) interpolated);
					dstOff += 2;
				}
			}
			pos += step;
			mod += rem;
			if (mod >= targetSampleRate) {
				mod -= targetSampleRate;
				pos++;
			}
		}
	}

	private static int readIntLE(ByteBuffer data, int off) {
		return (data.get(off) & 0xFF)
				| ((data.get(off + 1) & 0xFF) << 8)
				| ((data.get(off + 2) & 0xFF) << 16)
				| ((data.get(off + 3) & 0xFF) << 24);
	}

	private static boolean verifyPageCrc(ByteBuffer data, int pos, int pageLen, int expectedCrc) {
		int crc = 0;
		for (int i = 0; i < 22; i++) {
			crc = (crc << 8) ^ OGG_CRC_TABLE[((crc >>> 24) ^ (data.get(pos + i) & 0xFF)) & 0xFF];
		}
		for (int i = 0; i < 4; i++) {
			crc = (crc << 8) ^ OGG_CRC_TABLE[(crc >>> 24) & 0xFF];
		}
		for (int i = 26; i < pageLen; i++) {
			crc = (crc << 8) ^ OGG_CRC_TABLE[((crc >>> 24) ^ (data.get(pos + i) & 0xFF)) & 0xFF];
		}
		return crc == expectedCrc;
	}

	private static final class ChunkedInputStream extends InputStream {
		private final List<byte[]> slabs;
		private final int lastSlabLen;
		private int remaining;
		private int slabIndex;
		private int slabOffset;

		ChunkedInputStream(List<byte[]> slabs, int lastSlabLen, int totalLen) {
			this.slabs = slabs;
			this.lastSlabLen = lastSlabLen;
			this.remaining = totalLen;
		}

		@Override
		public int available() {
			return remaining;
		}

		@Override
		public int read() {
			if (remaining <= 0) {
				return -1;
			}
			byte[] slab = slabs.get(slabIndex);
			int slabLimit = (slabIndex == slabs.size() - 1) ? lastSlabLen : slab.length;
			int b = slab[slabOffset++] & 0xFF;
			remaining--;
			if (slabOffset >= slabLimit) {
				slabIndex++;
				slabOffset = 0;
			}
			return b;
		}

		@Override
		public int read(byte[] dst, int off, int len) {
			if (len <= 0) {
				return 0;
			}
			if (remaining <= 0) {
				return -1;
			}
			int total = 0;
			while (total < len && remaining > 0) {
				byte[] slab = slabs.get(slabIndex);
				int slabLimit = (slabIndex == slabs.size() - 1) ? lastSlabLen : slab.length;
				int copy = Math.min(len - total, slabLimit - slabOffset);
				System.arraycopy(slab, slabOffset, dst, off + total, copy);
				slabOffset += copy;
				total += copy;
				remaining -= copy;
				if (slabOffset >= slabLimit) {
					slabIndex++;
					slabOffset = 0;
				}
			}
			return total;
		}
	}

	private static DecodedOgg tryDecodeNativeStb(byte[] raw, int rawLen) {
		ByteBuffer nativeInput = null;
		FloatBuffer nativeFloatBuf = null;
		long decoder = 0L;
		try {
			nativeInput = MemoryUtil.memAlloc(rawLen);
			nativeInput.put(raw, 0, rawLen);
			nativeInput.flip();

			int[] error = new int[1];
			decoder = STBVorbis.stb_vorbis_open_memory(nativeInput, error, null);
			if (decoder == 0L || error[0] != STBVorbis.VORBIS__no_error) {
				NATIVE_ERROR_FALLBACK_COUNT.incrementAndGet();
				return null;
			}

			int channels;
			int sampleRate;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				STBVorbisInfo info = STBVorbisInfo.calloc(stack);
				STBVorbis.stb_vorbis_get_info(decoder, info);
				channels = info.channels();
				sampleRate = info.sample_rate();
			}
			if (channels <= 0 || channels > 255 || sampleRate <= 0) {
				NATIVE_ERROR_FALLBACK_COUNT.incrementAndGet();
				return null;
			}

			int estimatedFrames = STBVorbis.stb_vorbis_stream_length_in_samples(decoder);
			int initialPcmBytes = DEFAULT_INITIAL_BUFFER;
			if (estimatedFrames > 0) {
				long bytes = (long) estimatedFrames * channels * 2L;
				initialPcmBytes = (int) Math.max(MIN_INITIAL_BUFFER, Math.min(bytes, MAX_PREALLOC_PCM_BYTES));
			}
			OptimizedByteArrayOutputStream output = new OptimizedByteArrayOutputStream(initialPcmBytes);

			int chunkFrames = channels <= 2 ? STB_CHUNK_FRAMES : Math.max(256, 8192 / channels);
			int chunkSamples = chunkFrames * channels;
			nativeFloatBuf = MemoryUtil.memAllocFloat(chunkSamples);
			float[] heapFloats = new float[chunkSamples];
			byte[] convBytes = new byte[chunkSamples * 2];

			int framesRead;
			while ((framesRead = STBVorbis.stb_vorbis_get_samples_float_interleaved(decoder, channels, nativeFloatBuf)) > 0) {
				int sampleCount = framesRead * channels;
				nativeFloatBuf.position(0);
				nativeFloatBuf.get(heapFloats, 0, sampleCount);
				nativeFloatBuf.clear();
				int outPos = 0;
				for (int i = 0; i < sampleCount; i++) {
					int val = (int) ((double) heapFloats[i] * 32767.0);
					if (val > 32767) {
						val = 32767;
					} else if (val < -32768) {
						val = -32768;
					}
					if (val < 0) {
						val |= 0x8000;
					}
					convBytes[outPos] = (byte) val;
					convBytes[outPos + 1] = (byte) (val >>> 8);
					outPos += 2;
				}
				output.write(convBytes, 0, outPos);
			}

			int postError = STBVorbis.stb_vorbis_get_error(decoder);
			if (postError != STBVorbis.VORBIS__no_error || output.size() == 0) {
				NATIVE_ERROR_FALLBACK_COUNT.incrementAndGet();
				return null;
			}
			return new DecodedOgg(output.getBuffer(), output.size(), channels, sampleRate);
		} catch (Throwable t) {
			NATIVE_ERROR_FALLBACK_COUNT.incrementAndGet();
			return null;
		} finally {
			if (decoder != 0L) {
				try {
					STBVorbis.stb_vorbis_close(decoder);
				} catch (Throwable ignored) {
				}
			}
			if (nativeFloatBuf != null) {
				MemoryUtil.memFree(nativeFloatBuf);
			}
			if (nativeInput != null) {
				MemoryUtil.memFree(nativeInput);
			}
		}
	}

	private static int readIntLE(byte[] data, int off) {
		return (data[off] & 0xFF)
				| ((data[off + 1] & 0xFF) << 8)
				| ((data[off + 2] & 0xFF) << 16)
				| ((data[off + 3] & 0xFF) << 24);
	}

	private static boolean verifyPageCrc(byte[] data, int pos, int pageLen, int expectedCrc) {
		int crc = 0;
		for (int i = 0; i < 22; i++) {
			crc = (crc << 8) ^ OGG_CRC_TABLE[((crc >>> 24) ^ (data[pos + i] & 0xFF)) & 0xFF];
		}
		// Header bytes 22..25 are the CRC field itself and are zeroed during computation.
		for (int i = 0; i < 4; i++) {
			crc = (crc << 8) ^ OGG_CRC_TABLE[(crc >>> 24) & 0xFF];
		}
		for (int i = 26; i < pageLen; i++) {
			crc = (crc << 8) ^ OGG_CRC_TABLE[((crc >>> 24) ^ (data[pos + i] & 0xFF)) & 0xFF];
		}
		return crc == expectedCrc;
	}

	private static int[] buildOggCrcTable() {
		int[] table = new int[256];
		for (int i = 0; i < 256; i++) {
			int r = i << 24;
			for (int j = 0; j < 8; j++) {
				r = (r & 0x80000000) != 0 ? ((r << 1) ^ 0x04c11db7) : (r << 1);
			}
			table[i] = r;
		}
		return table;
	}

	static DecodedOgg decode(InputStream input) throws IOException {
		if (input == null) {
			throw new IOException("Ogg input stream is null");
		}
		int available = 0;
		try {
			available = input.available();
		} catch (IOException ignored) {
		}
		int initialCapacity = available > 0
				? Math.max(MIN_INITIAL_BUFFER, Math.min((int) Math.min((long) available * 8L, MAX_INITIAL_BUFFER), MAX_INITIAL_BUFFER))
				: DEFAULT_INITIAL_BUFFER;
		OptimizedByteArrayOutputStream output = new OptimizedByteArrayOutputStream(initialCapacity);

		SyncState syncState = new SyncState();
		Page page = new Page();
		syncState.init();
		byte[] convbuffer = new byte[BASE_CONV_BYTES];
		int decodedChannels = 0;
		int decodedSampleRate = 0;
		boolean decodedAnyStream = false;

		try {
			while (true) {
				// Instantiate fresh per-bitstream jogg/jorbis state: StreamState.clear() and Info.clear()
				// leave stale counters across chained logical bitstreams and NPE if headers are incomplete.
				StreamState streamState = new StreamState();
				Packet packet = new Packet();
				Info oggInfo = new Info();
				Comment comment = new Comment();
				DspState dspState = new DspState();
				Block vorbisBlock = new Block(dspState);
				boolean synthesisInitialized = false;
				try {
					if (!readHeaders(input, syncState, streamState, page, packet, oggInfo, comment, decodedAnyStream)) {
						break;
					}
					int channels = oggInfo.channels;
					int sampleRate = oggInfo.rate;
					if (channels <= 0 || sampleRate <= 0) {
						throw new IOException("Invalid Vorbis header: channels=" + channels + ", sampleRate=" + sampleRate);
					}
					decodedChannels = channels;
					decodedSampleRate = sampleRate;
					decodedAnyStream = true;

					int convsize = Math.max(1, 2048 / channels);
					int neededConvBytes = convsize * 2 * channels;
					if (convbuffer.length < neededConvBytes) {
						convbuffer = new byte[neededConvBytes];
					}

					dspState.synthesis_init(oggInfo);
					vorbisBlock.init(dspState);
					synthesisInitialized = true;

					float[][][] pcmHolder = new float[1][][];
					int[] index = new int[channels];
					boolean endOfBitStream = false;

					while (!endOfBitStream) {
						while (!endOfBitStream) {
							int pageResult = syncState.pageout(page);
							if (pageResult == 0) {
								break;
							}
							if (pageResult == -1) {
								// Corrupt or missing data in bitstream; skip and resync (matches OggInputStream).
								continue;
							}
							streamState.pagein(page);
							while (true) {
								int packetResult = streamState.packetout(packet);
								if (packetResult == 0) {
									break;
								}
								if (packetResult == -1) {
									continue;
								}
								if (vorbisBlock.synthesis(packet) == 0) {
									dspState.synthesis_blockin(vorbisBlock);
								}
								int samples;
								while ((samples = dspState.synthesis_pcmout(pcmHolder, index)) > 0) {
									float[][] pcm = pcmHolder[0];
									int bout = Math.min(samples, convsize);
									int frameStride = 2 * channels;
									for (int c = 0; c < channels; c++) {
										int ptr = c * 2;
										float[] mono = pcm[c];
										int monoOffset = index[c];
										for (int j = 0; j < bout; j++) {
											int val = (int) ((double) mono[monoOffset + j] * 32767.0);
											if (val > 32767) {
												val = 32767;
											}
											if (val < -32768) {
												val = -32768;
											}
											if (val < 0) {
												val |= 0x8000;
											}
											convbuffer[ptr] = (byte) val;
											convbuffer[ptr + 1] = (byte) (val >>> 8);
											ptr += frameStride;
										}
									}
									output.write(convbuffer, 0, frameStride * bout);
									dspState.synthesis_read(bout);
								}
							}
							if (page.eos() != 0) {
								endOfBitStream = true;
							}
						}

						if (!endOfBitStream) {
							int read = fillSyncBuffer(input, syncState);
							if (read < 0) {
								endOfBitStream = true;
							}
						}
					}
				} finally {
					streamState.clear();
					if (synthesisInitialized) {
						vorbisBlock.clear();
						dspState.clear();
						oggInfo.clear();
					}
				}
			}
		} finally {
			syncState.clear();
		}

		if (!decodedAnyStream) {
			throw new IOException("Input does not appear to be an Ogg Vorbis bitstream.");
		}
		return new DecodedOgg(output.getBuffer(), output.size(), decodedChannels, decodedSampleRate);
	}

	private static boolean readHeaders(InputStream input, SyncState syncState, StreamState streamState, Page page,
			Packet packet, Info oggInfo, Comment comment, boolean allowEof) throws IOException {
		// Locate BOS page, draining any buffered bytes in syncState before reading more from input
		// (essential for chained logical bitstreams whose BOS page arrived in the previous read chunk).
		while (true) {
			int pageResult = syncState.pageout(page);
			if (pageResult == 1) {
				break;
			}
			if (pageResult == -1) {
				if (allowEof) {
					continue;
				}
				throw new IOException("Input does not appear to be an Ogg bitstream.");
			}
			int read = fillSyncBuffer(input, syncState);
			if (read < 0) {
				return false;
			}
		}

		streamState.init(page.serialno());
		oggInfo.init();
		comment.init();

		if (streamState.pagein(page) < 0) {
			throw new IOException("Error reading first page of Ogg bitstream.");
		}
		if (streamState.packetout(packet) != 1) {
			throw new IOException("Error reading initial header packet.");
		}
		if (oggInfo.synthesis_headerin(comment, packet) < 0) {
			throw new IOException("Ogg bitstream does not contain Vorbis audio data.");
		}

		int secondaryHeadersRead = 0;
		while (secondaryHeadersRead < 2) {
			while (secondaryHeadersRead < 2) {
				int pageResult = syncState.pageout(page);
				if (pageResult == 0) {
					break;
				}
				if (pageResult == 1) {
					streamState.pagein(page);
					while (secondaryHeadersRead < 2) {
						int packetResult = streamState.packetout(packet);
						if (packetResult == 0) {
							break;
						}
						if (packetResult == -1) {
							throw new IOException("Corrupt secondary header.");
						}
						if (oggInfo.synthesis_headerin(comment, packet) < 0) {
							throw new IOException("Corrupt secondary Vorbis header.");
						}
						secondaryHeadersRead++;
					}
				}
			}
			if (secondaryHeadersRead < 2) {
				int read = fillSyncBuffer(input, syncState);
				if (read < 0) {
					throw new IOException("End of file before finding all Vorbis headers.");
				}
			}
		}
		return true;
	}

	private static int fillSyncBuffer(InputStream input, SyncState syncState) throws IOException {
		int index = syncState.buffer(READ_CHUNK_SIZE);
		if (index < 0) {
			return -1;
		}
		int read = input.read(syncState.data, index, READ_CHUNK_SIZE);
		if (read > 0) {
			syncState.wrote(read);
		}
		return read;
	}
}
