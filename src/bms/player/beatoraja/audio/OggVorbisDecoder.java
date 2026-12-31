package bms.player.beatoraja.audio;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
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
