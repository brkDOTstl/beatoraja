package bms.player.beatoraja.audio;

import java.io.IOException;
import java.io.InputStream;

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
 * Pure-heap Ogg Vorbis decoder built directly on the bundled {@code jogg}/{@code jorbis} classes.
 * <p>
 * Unlike LibGDX's {@code OggInputStream}, this decoder allocates zero off-heap {@code DirectByteBuffer}s,
 * writes decoded 16-bit little-endian PCM chunks in bulk instead of one byte at a time, and keeps all
 * decoding state strictly per-invocation so {@code parallelStream()} song loading is thread-safe.
 * Sample quantization matches {@code OggInputStream} bit-for-bit ({@code (int) ((double) sample * 32767.0)}
 * truncated toward zero and clamped to {@code [-32768, 32767]}).
 */
final class OggVorbisDecoder {

	private static final int READ_CHUNK_SIZE = 4096;
	private static final int MIN_INITIAL_BUFFER = 4096;
	private static final int DEFAULT_INITIAL_BUFFER = 16384;
	private static final int MAX_INITIAL_BUFFER = 256 * 1024;
	private static final int BASE_CONV_BYTES = 4096;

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

	private OggVorbisDecoder() {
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
