package bms.player.beatoraja.pattern;

/**
 * Exact 32-bit MT19937-1998 random generator matching Lunatic Rave 2's static {@code RANDOM}
 * lane permutation algorithm (32-bit unsigned multiply-shift scaling, 24-bit seed packing).
 */
public final class LR2Random {

	public static final String ALGORITHM_LR2_MT19937 = "lr2_mt19937";
	public static final long SEED_PACK_MODULUS = 65536L * 256L;

	private static final int N = 624;
	private static final int M = 397;
	private static final int MATRIX_A = 0x9908b0df;

	private final int[] mt = new int[N + 1];
	private final int[] mtr = new int[N];
	private int mti;

	public LR2Random(int seed) {
		setSeed(seed);
	}

	public void setSeed(int seed) {
		for (int i = 0; i < N; ) {
			mt[i] = seed & 0xffff0000;
			seed = 69069 * seed + 1;
			final int n = i++;
			mt[n] |= (seed & 0xffff0000) >>> 16;
			seed = 69069 * seed + 1;
		}
		generateMT();
	}

	private void generateMT() {
		final int[] mag01 = { 0, MATRIX_A };
		int y;
		int kk;
		for (kk = 0; kk < N - M; ++kk) {
			y = (mt[kk] & 0x80000000) | (mt[kk + 1] & 0x7fffffff);
			mt[kk] = mt[kk + M] ^ (y >>> 1) ^ mag01[y & 1];
		}
		mt[N] = mt[0];
		while (kk < N) {
			y = (mt[kk] & 0x80000000) | (mt[kk + 1] & 0x7fffffff);
			mt[kk] = mt[kk + (M - N)] ^ (y >>> 1) ^ mag01[y & 1];
			++kk;
		}
		for (kk = 0; kk < N; ++kk) {
			y = mt[kk];
			y ^= y >>> 11;
			y ^= (y << 7) & 0x9d2c5680;
			y ^= (y << 15) & 0xefc60000;
			y ^= y >>> 18;
			mtr[kk] = y;
		}
		mti = 0;
	}

	public int nextInt32() {
		if (mti >= N) {
			generateMT();
		}
		return mtr[mti++];
	}

	public int nextInt(int max) {
		return (int) ((Integer.toUnsignedLong(nextInt32()) * (long) max) >>> 32);
	}

	/**
	 * Computes the 0-based lane permutation {@code perm[displayLane] = origLane} for {@code laneCount}
	 * playable lanes (scratch excluded) using LR2's MT19937-1998 shuffle and inverse mapping.
	 */
	public static int[] lanePermutation(int seed, int laneCount) {
		if (laneCount <= 0) {
			return new int[0];
		}
		final LR2Random rng = new LR2Random(seed);
		final int[] a = new int[laneCount + 1];
		final int[] inv = new int[laneCount + 1];
		for (int i = 0; i <= laneCount; ++i) {
			a[i] = i;
		}
		for (int i = 1; i < laneCount; ++i) {
			final int j = i + rng.nextInt(laneCount - i + 1);
			final int t = a[i];
			a[i] = a[j];
			a[j] = t;
		}
		for (int i = 1; i <= laneCount; ++i) {
			inv[a[i]] = i;
		}
		final int[] perm = new int[laneCount];
		for (int i = 1; i <= laneCount; ++i) {
			perm[i - 1] = inv[i] - 1;
		}
		return perm;
	}

	/**
	 * Formats {@link #lanePermutation(int, int)} as 1-based lane digits (e.g. {@code 12345 -> "7263514"}).
	 */
	public static String lanePatternString(int seed, int laneCount) {
		final int[] perm = lanePermutation(seed, laneCount);
		final StringBuilder sb = new StringBuilder(perm.length);
		for (int i = 0; i < perm.length; i++) {
			if (laneCount > 9 && i > 0) {
				sb.append(',');
			}
			sb.append(perm[i] + 1);
		}
		return sb.toString();
	}

	public static boolean isLr2Algorithm(String algorithm) {
		return ALGORITHM_LR2_MT19937.equals(algorithm);
	}
}
