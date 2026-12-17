package bms.player.beatoraja.song;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Strictly lossless L2 hybrid binary + zlib-6 codec for {@link SongInformation} graph blobs
 * ({@code distribution}, {@code speedchange}, {@code lanenotes}) stored in {@code songlib_v2.db}.
 *
 * <p>Wire layout:
 * <ul>
 *   <li>3-byte header magic: {@code {'C', 'G', 2}}</li>
 *   <li>{@link Deflater} level 6 compressed stream of:
 *     <ol>
 *       <li>{@code distribution} section:
 *         tag {@code 0}=empty string, {@code 4}=null,
 *         {@code 1}=canonical {@code '#'}-prefixed 7-column lowercase base-36 varints,
 *         {@code 2}=canonical legacy 5-column lowercase base-36 varints (mapped to columns {@code [0,2,3,5,6]}),
 *         {@code 3}=raw UTF-8 lossless fallback</li>
 *       <li>{@code speedchange} section:
 *         mode {@code 0}=empty string, {@code 4}=null,
 *         {@code 1}={@code INT64_DELTA_T} (8-byte LE raw IEEE-754 {@code bpm} + zig-zag varint delta {@code long t}),
 *         {@code 2}={@code RAW_DOUBLE} (8-byte LE raw IEEE-754 {@code bpm} + 8-byte LE raw IEEE-754 {@code t}),
 *         {@code 3}={@code RAW_UTF8} lossless fallback</li>
 *       <li>{@code lanenotes} section:
 *         mode {@code 0}=empty string, {@code 3}=null,
 *         {@code 1}=zig-zag varint triples {@code (a, b, c)},
 *         {@code 2}={@code RAW_UTF8} lossless fallback</li>
 *     </ol>
 *   </li>
 * </ul>
 *
 * <p>Compressed modes are selected ONLY when re-serializing the decoded values reproduces the
 * exact input string character-for-character and identical typed arrays ({@code int[][]} /
 * {@code double[][]} with identical {@code Double.doubleToRawLongBits}). All edge cases and
 * malformed strings fall back to verbatim UTF-8 so round-trip fidelity is 100% guaranteed.
 */
public final class ChartGraphCodec {

	public static final int FORMAT_VERSION = 2;
	private static final byte MAGIC_0 = 'C';
	private static final byte MAGIC_1 = 'G';
	private static final byte MAGIC_2 = (byte) FORMAT_VERSION;

	private static final int DIST_EMPTY = 0;
	private static final int DIST_7COL_VARINT = 1;
	private static final int DIST_5COL_VARINT = 2;
	private static final int DIST_RAW_UTF8 = 3;
	private static final int DIST_NULL = 4;

	private static final int SPEED_EMPTY = 0;
	private static final int SPEED_INT64_DELTA_T = 1;
	private static final int SPEED_RAW_DOUBLE = 2;
	private static final int SPEED_RAW_UTF8 = 3;
	private static final int SPEED_NULL = 4;

	private static final int LANE_EMPTY = 0;
	private static final int LANE_VARINT = 1;
	private static final int LANE_RAW_UTF8 = 2;
	private static final int LANE_NULL = 3;

	private static final long NEGATIVE_ZERO_BITS = Double.doubleToRawLongBits(-0.0d);
	private static final long MAX_EXACT_DOUBLE_INT = 1L << 53;
	private static final char[] BASE36_LOWER = "0123456789abcdefghijklmnopqrstuvwxyz".toCharArray();
	private static final int[] LEGACY_5COL_INDEX = { 0, 2, 3, 5, 6 };
	private static final int[] FULL_7COL_INDEX = { 0, 1, 2, 3, 4, 5, 6 };

	private ChartGraphCodec() {
	}

	/**
	 * Decoded graph payload containing both verbatim strings and ready-to-use typed arrays.
	 */
	public record DecodedGraph(
			String distribution,
			int[][] distributionValues,
			String speedchange,
			double[][] speedchangeValues,
			String lanenotes,
			int[][] lanenotesValues) {

		public static final DecodedGraph EMPTY = new DecodedGraph(
				"", new int[0][7],
				"", new double[0][2],
				"", new int[0][3]);
	}

	public static boolean hasMagicHeader(byte[] blob) {
		return blob != null && blob.length >= 4
				&& blob[0] == MAGIC_0 && blob[1] == MAGIC_1 && blob[2] == MAGIC_2;
	}

	public static byte[] encode(SongInformation info) {
		if (info == null) {
			return encode("", "", "");
		}
		return encode(info.getDistribution(), info.getSpeedchange(), info.getLanenotes());
	}

	public static byte[] encode(String distribution, String speedchange, String lanenotes) {
		ByteArrayOutputStream raw = new ByteArrayOutputStream(256);
		encodeDistribution(raw, distribution);
		encodeSpeedchange(raw, speedchange);
		encodeLanenotes(raw, lanenotes);
		return compress(raw.toByteArray());
	}

	public static DecodedGraph decode(byte[] blob) {
		if (!hasMagicHeader(blob)) {
			throw new IllegalArgumentException("Invalid chart_graph header");
		}
		byte[] raw = decompress(blob, 3, blob.length - 3);
		ByteReader reader = new ByteReader(raw);

		// 1. distribution
		int distTag = reader.readUnsignedByte();
		final String distribution;
		final int[][] distributionValues;
		switch (distTag) {
			case DIST_EMPTY -> {
				distribution = "";
				distributionValues = new int[0][7];
			}
			case DIST_NULL -> {
				distribution = null;
				distributionValues = new int[0][7];
			}
			case DIST_7COL_VARINT -> {
				int count = reader.readUnsignedVarInt();
				distributionValues = new int[count][7];
				char[] chars = new char[1 + count * 14];
				chars[0] = '#';
				int pos = 1;
				for (int i = 0; i < count; i++) {
					int[] row = distributionValues[i];
					for (int j = 0; j < 7; j++) {
						int v = reader.readUnsignedVarInt();
						if (v < 0 || v >= 36 * 36) {
							throw new IllegalArgumentException("Out-of-range distribution bucket: " + v);
						}
						row[j] = v;
						chars[pos++] = BASE36_LOWER[v / 36];
						chars[pos++] = BASE36_LOWER[v % 36];
					}
				}
				distribution = new String(chars);
			}
			case DIST_5COL_VARINT -> {
				int count = reader.readUnsignedVarInt();
				distributionValues = new int[count][7];
				char[] chars = new char[count * 10];
				int pos = 0;
				for (int i = 0; i < count; i++) {
					int[] row = distributionValues[i];
					for (int j = 0; j < 5; j++) {
						int v = reader.readUnsignedVarInt();
						if (v < 0 || v >= 36 * 36) {
							throw new IllegalArgumentException("Out-of-range legacy distribution bucket: " + v);
						}
						row[LEGACY_5COL_INDEX[j]] = v;
						chars[pos++] = BASE36_LOWER[v / 36];
						chars[pos++] = BASE36_LOWER[v % 36];
					}
				}
				distribution = new String(chars);
			}
			case DIST_RAW_UTF8 -> {
				distribution = reader.readUtf8();
				distributionValues = parseDistributionFallback(distribution);
			}
			default -> throw new IllegalArgumentException("Unknown distribution tag: " + distTag);
		}

		// 2. speedchange
		int speedMode = reader.readUnsignedByte();
		final String speedchange;
		final double[][] speedchangeValues;
		switch (speedMode) {
			case SPEED_EMPTY -> {
				speedchange = "";
				speedchangeValues = new double[0][2];
			}
			case SPEED_NULL -> {
				speedchange = null;
				speedchangeValues = new double[0][2];
			}
			case SPEED_INT64_DELTA_T -> {
				int count = reader.readUnsignedVarInt();
				speedchangeValues = new double[count][2];
				StringBuilder sb = new StringBuilder(count * 16);
				long tLong = 0L;
				for (int i = 0; i < count; i++) {
					long bpmBits = reader.readLongLE();
					double bpm = Double.longBitsToDouble(bpmBits);
					long delta = reader.readZigZagVarLong();
					tLong = (i == 0) ? delta : Math.addExact(tLong, delta);
					double t = (double) tLong;
					speedchangeValues[i][0] = bpm;
					speedchangeValues[i][1] = t;
					if (i > 0) {
						sb.append(',');
					}
					sb.append(bpm).append(',').append(t);
				}
				speedchange = sb.toString();
			}
			case SPEED_RAW_DOUBLE -> {
				int count = reader.readUnsignedVarInt();
				speedchangeValues = new double[count][2];
				StringBuilder sb = new StringBuilder(count * 16);
				for (int i = 0; i < count; i++) {
					double bpm = Double.longBitsToDouble(reader.readLongLE());
					double t = Double.longBitsToDouble(reader.readLongLE());
					speedchangeValues[i][0] = bpm;
					speedchangeValues[i][1] = t;
					if (i > 0) {
						sb.append(',');
					}
					sb.append(bpm).append(',').append(t);
				}
				speedchange = sb.toString();
			}
			case SPEED_RAW_UTF8 -> {
				speedchange = reader.readUtf8();
				speedchangeValues = parseSpeedchangeFallback(speedchange);
			}
			default -> throw new IllegalArgumentException("Unknown speedchange mode: " + speedMode);
		}

		// 3. lanenotes
		int laneMode = reader.readUnsignedByte();
		final String lanenotes;
		final int[][] lanenotesValues;
		switch (laneMode) {
			case LANE_EMPTY -> {
				lanenotes = "";
				lanenotesValues = new int[0][3];
			}
			case LANE_NULL -> {
				lanenotes = null;
				lanenotesValues = new int[0][3];
			}
			case LANE_VARINT -> {
				int count = reader.readUnsignedVarInt();
				lanenotesValues = new int[count][3];
				StringBuilder sb = new StringBuilder(count * 12);
				for (int i = 0; i < count; i++) {
					int a = reader.readZigZagVarInt();
					int b = reader.readZigZagVarInt();
					int c = reader.readZigZagVarInt();
					lanenotesValues[i][0] = a;
					lanenotesValues[i][1] = b;
					lanenotesValues[i][2] = c;
					if (i > 0) {
						sb.append(',');
					}
					sb.append(a).append(',').append(b).append(',').append(c);
				}
				lanenotes = sb.toString();
			}
			case LANE_RAW_UTF8 -> {
				lanenotes = reader.readUtf8();
				lanenotesValues = parseLanenotesFallback(lanenotes);
			}
			default -> throw new IllegalArgumentException("Unknown lanenotes mode: " + laneMode);
		}

		if (reader.remaining() != 0) {
			throw new IllegalArgumentException("Trailing bytes in chart_graph payload: " + reader.remaining());
		}

		return new DecodedGraph(
				distribution, distributionValues,
				speedchange, speedchangeValues,
				lanenotes, lanenotesValues);
	}

	private static void encodeDistribution(ByteArrayOutputStream out, String s) {
		if (s == null) {
			out.write(DIST_NULL);
			return;
		}
		if (s.isEmpty()) {
			out.write(DIST_EMPTY);
			return;
		}
		int len = s.length();
		if (s.charAt(0) == '#' && len > 1 && (len - 1) % 14 == 0 && isStrictLowerBase36(s, 1, len)) {
			int count = (len - 1) / 14;
			out.write(DIST_7COL_VARINT);
			writeUnsignedVarInt(out, count);
			for (int pos = 1; pos < len; pos += 2) {
				int v = base36LowerDigit(s.charAt(pos)) * 36 + base36LowerDigit(s.charAt(pos + 1));
				writeUnsignedVarInt(out, v);
			}
			return;
		}
		if (len % 10 == 0 && isStrictLowerBase36(s, 0, len)) {
			int count = len / 10;
			out.write(DIST_5COL_VARINT);
			writeUnsignedVarInt(out, count);
			for (int pos = 0; pos < len; pos += 2) {
				int v = base36LowerDigit(s.charAt(pos)) * 36 + base36LowerDigit(s.charAt(pos + 1));
				writeUnsignedVarInt(out, v);
			}
			return;
		}
		out.write(DIST_RAW_UTF8);
		writeUtf8(out, s);
	}

	private static void encodeSpeedchange(ByteArrayOutputStream out, String s) {
		if (s == null) {
			out.write(SPEED_NULL);
			return;
		}
		if (s.isEmpty()) {
			out.write(SPEED_EMPTY);
			return;
		}
		String[] tokens = s.split(",", -1);
		if (tokens.length >= 2 && (tokens.length & 1) == 0) {
			int count = tokens.length / 2;
			double[] bpms = new double[count];
			double[] times = new double[count];
			StringBuilder canonical = new StringBuilder(s.length());
			boolean parsedCanonical = true;
			for (int i = 0; i < count; i++) {
				String tb = tokens[i * 2];
				String tt = tokens[i * 2 + 1];
				if (tb.isEmpty() || tt.isEmpty()) {
					parsedCanonical = false;
					break;
				}
				try {
					double bpm = Double.parseDouble(tb);
					double t = Double.parseDouble(tt);
					bpms[i] = bpm;
					times[i] = t;
					if (i > 0) {
						canonical.append(',');
					}
					canonical.append(bpm).append(',').append(t);
				} catch (NumberFormatException e) {
					parsedCanonical = false;
					break;
				}
			}
			if (parsedCanonical && canonical.toString().equals(s)) {
				long[] tLongs = new long[count];
				long[] deltas = new long[count];
				boolean int64DeltaEligible = true;
				for (int i = 0; i < count; i++) {
					double t = times[i];
					if (!Double.isFinite(t)
							|| Double.doubleToRawLongBits(t) == NEGATIVE_ZERO_BITS
							|| Math.abs(t) > MAX_EXACT_DOUBLE_INT) {
						int64DeltaEligible = false;
						break;
					}
					long tl = (long) t;
					double back = (double) tl;
					if (back != t || Double.doubleToRawLongBits(back) != Double.doubleToRawLongBits(t)) {
						int64DeltaEligible = false;
						break;
					}
					tLongs[i] = tl;
					if (i == 0) {
						deltas[0] = tl;
					} else {
						try {
							deltas[i] = Math.subtractExact(tl, tLongs[i - 1]);
						} catch (ArithmeticException overflow) {
							int64DeltaEligible = false;
							break;
						}
					}
				}
				if (int64DeltaEligible) {
					out.write(SPEED_INT64_DELTA_T);
					writeUnsignedVarInt(out, count);
					for (int i = 0; i < count; i++) {
						writeLongLE(out, Double.doubleToRawLongBits(bpms[i]));
						writeZigZagVarLong(out, deltas[i]);
					}
					return;
				}
				out.write(SPEED_RAW_DOUBLE);
				writeUnsignedVarInt(out, count);
				for (int i = 0; i < count; i++) {
					writeLongLE(out, Double.doubleToRawLongBits(bpms[i]));
					writeLongLE(out, Double.doubleToRawLongBits(times[i]));
				}
				return;
			}
		}
		out.write(SPEED_RAW_UTF8);
		writeUtf8(out, s);
	}

	private static void encodeLanenotes(ByteArrayOutputStream out, String s) {
		if (s == null) {
			out.write(LANE_NULL);
			return;
		}
		if (s.isEmpty()) {
			out.write(LANE_EMPTY);
			return;
		}
		String[] tokens = s.split(",", -1);
		if (tokens.length >= 3 && tokens.length % 3 == 0) {
			int count = tokens.length / 3;
			int[] vals = new int[tokens.length];
			StringBuilder canonical = new StringBuilder(s.length());
			boolean parsedCanonical = true;
			for (int i = 0; i < tokens.length; i++) {
				String tok = tokens[i];
				if (tok.isEmpty()) {
					parsedCanonical = false;
					break;
				}
				try {
					int v = Integer.parseInt(tok);
					vals[i] = v;
					if (i > 0) {
						canonical.append(',');
					}
					canonical.append(v);
				} catch (NumberFormatException e) {
					parsedCanonical = false;
					break;
				}
			}
			if (parsedCanonical && canonical.toString().equals(s)) {
				out.write(LANE_VARINT);
				writeUnsignedVarInt(out, count);
				for (int v : vals) {
					writeZigZagVarInt(out, v);
				}
				return;
			}
		}
		out.write(LANE_RAW_UTF8);
		writeUtf8(out, s);
	}

	/** Exact fallback parser matching {@link SongInformation#setDistribution(String)}. */
	static int[][] parseDistributionFallback(String distribution) {
		if (distribution == null || distribution.isEmpty()) {
			return new int[0][7];
		}
		int[] index = LEGACY_5COL_INDEX;
		String body = distribution;
		if (body.startsWith("#")) {
			index = FULL_7COL_INDEX;
			body = body.substring(1);
		}
		int stride = index.length * 2;
		int count = body.length() % stride == 0 ? body.length() / stride : 0;
		int[][] values = new int[count][7];
		for (int i = 0; i < count; i++) {
			for (int j = 0; j < index.length; j++) {
				int pos = i * stride + j * 2;
				int v = parseInt36Permissive(body, pos);
				if (v >= 0) {
					values[i][index[j]] = v;
				}
			}
		}
		return values;
	}

	/** Exact fallback parser matching {@link SongInformation#setSpeedchange(String)}. */
	static double[][] parseSpeedchangeFallback(String speedchange) {
		if (speedchange == null) {
			return new double[0][2];
		}
		ArrayList<double[]> result = new ArrayList<>();
		int index = 0;
		double[] pair = new double[2];
		try {
			for (String s : speedchange.split(",", -1)) {
				pair[index++] = Double.parseDouble(s);
				if (index == pair.length) {
					index = 0;
					result.add(pair);
					pair = new double[2];
				}
			}
		} catch (Throwable e) {
			result.clear();
		}
		return result.toArray(new double[result.size()][]);
	}

	/** Exact fallback parser matching {@link SongInformation#setLanenotes(String)}. */
	static int[][] parseLanenotesFallback(String lanenotes) {
		if (lanenotes == null) {
			return new int[0][3];
		}
		ArrayList<int[]> result = new ArrayList<>();
		int index = 0;
		int[] triple = new int[3];
		try {
			for (String s : lanenotes.split(",", -1)) {
				triple[index++] = Integer.parseInt(s);
				if (index == triple.length) {
					index = 0;
					result.add(triple);
					triple = new int[3];
				}
			}
		} catch (Throwable e) {
			result.clear();
		}
		return result.toArray(new int[result.size()][]);
	}

	private static boolean isStrictLowerBase36(String s, int from, int to) {
		for (int i = from; i < to; i++) {
			char c = s.charAt(i);
			if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z'))) {
				return false;
			}
		}
		return true;
	}

	private static int base36LowerDigit(char c) {
		return c <= '9' ? (c - '0') : (c - 'a' + 10);
	}

	private static int parseInt36Permissive(String s, int index) {
		int d1 = base36PermissiveDigit(s.charAt(index));
		if (d1 < 0) {
			return -1;
		}
		int d2 = base36PermissiveDigit(s.charAt(index + 1));
		if (d2 < 0) {
			return -1;
		}
		return d1 * 36 + d2;
	}

	private static int base36PermissiveDigit(char c) {
		if (c >= '0' && c <= '9') return c - '0';
		if (c >= 'a' && c <= 'z') return c - 'a' + 10;
		if (c >= 'A' && c <= 'Z') return c - 'A' + 10;
		return -1;
	}

	private static byte[] compress(byte[] raw) {
		Deflater deflater = new Deflater(6);
		try {
			deflater.setInput(raw);
			deflater.finish();
			ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(32, raw.length / 2 + 16));
			out.write(MAGIC_0);
			out.write(MAGIC_1);
			out.write(MAGIC_2);
			byte[] buf = new byte[4096];
			while (!deflater.finished()) {
				int n = deflater.deflate(buf);
				if (n > 0) {
					out.write(buf, 0, n);
				} else if (deflater.needsInput()) {
					break;
				}
			}
			return out.toByteArray();
		} finally {
			deflater.end();
		}
	}

	private static byte[] decompress(byte[] blob, int offset, int length) {
		Inflater inflater = new Inflater();
		try {
			inflater.setInput(blob, offset, length);
			ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, length * 2));
			byte[] buf = new byte[4096];
			while (!inflater.finished()) {
				int n = inflater.inflate(buf);
				if (n > 0) {
					out.write(buf, 0, n);
				} else {
					if (inflater.needsInput() || inflater.needsDictionary()) {
						throw new IllegalArgumentException("Truncated or invalid zlib chart_graph stream");
					}
				}
			}
			if (inflater.getRemaining() != 0) {
				throw new IllegalArgumentException("Trailing bytes after zlib chart_graph stream: " + inflater.getRemaining());
			}
			return out.toByteArray();
		} catch (DataFormatException e) {
			throw new IllegalArgumentException("Corrupt zlib chart_graph stream", e);
		} finally {
			inflater.end();
		}
	}

	private static void writeUtf8(ByteArrayOutputStream out, String s) {
		byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
		writeUnsignedVarInt(out, bytes.length);
		out.write(bytes, 0, bytes.length);
	}

	private static void writeLongLE(ByteArrayOutputStream out, long value) {
		out.write((int) (value & 0xFFL));
		out.write((int) ((value >>> 8) & 0xFFL));
		out.write((int) ((value >>> 16) & 0xFFL));
		out.write((int) ((value >>> 24) & 0xFFL));
		out.write((int) ((value >>> 32) & 0xFFL));
		out.write((int) ((value >>> 40) & 0xFFL));
		out.write((int) ((value >>> 48) & 0xFFL));
		out.write((int) ((value >>> 56) & 0xFFL));
	}

	private static void writeUnsignedVarInt(ByteArrayOutputStream out, int value) {
		int v = value;
		while ((v & ~0x7F) != 0) {
			out.write((v & 0x7F) | 0x80);
			v >>>= 7;
		}
		out.write(v);
	}

	private static void writeZigZagVarInt(ByteArrayOutputStream out, int value) {
		int encoded = (value << 1) ^ (value >> 31);
		writeUnsignedVarInt(out, encoded);
	}

	private static void writeZigZagVarLong(ByteArrayOutputStream out, long value) {
		long v = (value << 1) ^ (value >> 63);
		while ((v & ~0x7FL) != 0L) {
			out.write((int) ((v & 0x7FL) | 0x80L));
			v >>>= 7;
		}
		out.write((int) v);
	}

	private static final class ByteReader {
		private final byte[] data;
		private int pos;

		ByteReader(byte[] data) {
			this.data = data;
		}

		int remaining() {
			return data.length - pos;
		}

		int readUnsignedByte() {
			if (pos >= data.length) {
				throw new IllegalArgumentException("Unexpected EOF reading byte");
			}
			return data[pos++] & 0xFF;
		}

		long readLongLE() {
			if (pos + 8 > data.length) {
				throw new IllegalArgumentException("Unexpected EOF reading long");
			}
			long v = (data[pos] & 0xFFL)
					| ((data[pos + 1] & 0xFFL) << 8)
					| ((data[pos + 2] & 0xFFL) << 16)
					| ((data[pos + 3] & 0xFFL) << 24)
					| ((data[pos + 4] & 0xFFL) << 32)
					| ((data[pos + 5] & 0xFFL) << 40)
					| ((data[pos + 6] & 0xFFL) << 48)
					| ((data[pos + 7] & 0xFFL) << 56);
			pos += 8;
			return v;
		}

		int readUnsignedVarInt() {
			int result = 0;
			int shift = 0;
			while (shift < 35) {
				int b = readUnsignedByte();
				result |= (b & 0x7F) << shift;
				if ((b & 0x80) == 0) {
					return result;
				}
				shift += 7;
			}
			throw new IllegalArgumentException("Malformed varint");
		}

		int readZigZagVarInt() {
			int encoded = readUnsignedVarInt();
			return (encoded >>> 1) ^ -(encoded & 1);
		}

		long readZigZagVarLong() {
			long result = 0L;
			int shift = 0;
			while (shift < 70) {
				long b = readUnsignedByte();
				result |= (b & 0x7FL) << shift;
				if ((b & 0x80L) == 0L) {
					return (result >>> 1) ^ -(result & 1L);
				}
				shift += 7;
			}
			throw new IllegalArgumentException("Malformed varlong");
		}

		String readUtf8() {
			int len = readUnsignedVarInt();
			if (len < 0 || pos + len > data.length) {
				throw new IllegalArgumentException("Invalid UTF-8 length: " + len);
			}
			String s = new String(data, pos, len, StandardCharsets.UTF_8);
			pos += len;
			return s;
		}
	}
}
