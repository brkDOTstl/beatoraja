package bms.player.beatoraja.play;

/**
 * Lunatic Rave 2 (LR2) target EX score and per-note ghost pace calculator.
 * <p>
 * Models static target rate quantization, target-EX rounding, explicit PG/GR
 * count pacing, and note-by-note ghost replay pacing.
 */
public final class LunaticRave2ScorePace {

	public enum Source {
		STATIC_RATE,
		TARGET_EX,
		COUNTS,
		GHOST
	}

	private final Source source;
	private final int notes;
	private final int pg;
	private final int gr;
	private final int finalEx;
	private final int[] ghostPrefix;

	private LunaticRave2ScorePace(Source source, int notes, int pg, int gr, int finalEx, int[] ghostPrefix) {
		this.source = source;
		this.notes = notes;
		this.pg = pg;
		this.gr = gr;
		this.finalEx = finalEx;
		this.ghostPrefix = ghostPrefix;
	}

	/**
	 * Resolves a beatoraja static target ID to an LR2 integer rate in {@code [50, 100]},
	 * or {@code null} if the ID does not map to an LR2 static target rate.
	 */
	public static Integer resolveStaticRate(String targetId) {
		if (targetId == null) {
			return null;
		}
		switch (targetId) {
			case "RATE_AAA":
				return 88;
			case "RATE_AA":
				return 77;
			case "RATE_A":
				return 66;
			case "MAX":
				return 100;
			default:
				break;
		}
		if (targetId.startsWith("RATE_")) {
			try {
				float v = Float.parseFloat(targetId.substring(5));
				if (Float.isFinite(v) && v >= 50f && v <= 100f && Math.floor(v) == v) {
					return (int) v;
				}
			} catch (NumberFormatException ignored) {
				return null;
			}
		}
		return null;
	}

	/**
	 * Constructs an LR2 pace from a static rate in {@code [50, 100]}.
	 */
	public static LunaticRave2ScorePace fromStaticRate(int notes, int rate) {
		if (notes <= 0 || notes > Integer.MAX_VALUE / 2 || rate < 50 || rate > 100) {
			return null;
		}
		final long num;
		final long den;
		if (rate == 88) {
			num = 7L;
			den = 9L;
		} else if (rate == 77) {
			num = 5L;
			den = 9L;
		} else if (rate == 66) {
			num = 3L;
			den = 9L;
		} else {
			num = 2L * rate - 100L;
			den = 100L;
		}
		int pg = (int) ((long) notes * num / den);
		int gr = notes - pg;
		int finalEx = (int) Math.max(0L, (long) gr + 2L * pg);
		return new LunaticRave2ScorePace(Source.STATIC_RATE, notes, pg, gr, finalEx, null);
	}

	/**
	 * Constructs an LR2 pace from a target EX score using LR2's floating-point round-up.
	 */
	public static LunaticRave2ScorePace fromTargetEx(int notes, int targetEx) {
		if (notes <= 0 || notes > Integer.MAX_VALUE / 2 || targetEx < 0 || (long) targetEx > 2L * notes) {
			return null;
		}
		int pg = lr2RoundUp(((double) targetEx / (double) notes - 1.0) * (double) notes);
		int gr = notes - pg;
		int finalEx = (int) Math.max(0L, (long) gr + 2L * pg);
		return new LunaticRave2ScorePace(Source.TARGET_EX, notes, pg, gr, finalEx, null);
	}

	/**
	 * Constructs an LR2 pace from explicit PGREAT and GREAT counts.
	 */
	public static LunaticRave2ScorePace fromCounts(int notes, int pgreat, int great) {
		if (notes <= 0 || notes > Integer.MAX_VALUE / 2 || pgreat < 0 || great < 0 || (long) pgreat + great > notes) {
			return null;
		}
		int finalEx = (int) Math.max(0L, (long) great + 2L * pgreat);
		return new LunaticRave2ScorePace(Source.COUNTS, notes, pgreat, great, finalEx, null);
	}

	/**
	 * Constructs an LR2 pace from a per-note ghost judgment array ({@code 0=PG, 1=GR}).
	 */
	public static LunaticRave2ScorePace fromGhost(int[] ghost) {
		if (ghost == null || ghost.length == 0) {
			return null;
		}
		int[] prefix = new int[ghost.length + 1];
		for (int i = 0; i < ghost.length; i++) {
			prefix[i + 1] = prefix[i] + (ghost[i] == 0 ? 2 : ghost[i] == 1 ? 1 : 0);
		}
		return new LunaticRave2ScorePace(Source.GHOST, ghost.length, 0, 0, prefix[prefix.length - 1], prefix);
	}

	/**
	 * Returns the paced EX score after {@code judgedNotes} judged notes.
	 */
	public int scoreAt(int judgedNotes) {
		if (source == Source.GHOST) {
			return ghostPrefix[Math.max(0, Math.min(judgedNotes, ghostPrefix.length - 1))];
		}
		if (judgedNotes <= 1 || notes <= 0) {
			return 0;
		}
		long t = Math.min(judgedNotes, notes);
		long value = ((long) gr * t / notes) + 2L * ((long) pg * t / notes);
		return (int) Math.max(0L, value);
	}

	public Source source() {
		return source;
	}

	public int notes() {
		return notes;
	}

	public int pg() {
		return pg;
	}

	public int gr() {
		return gr;
	}

	public int finalEx() {
		return finalEx;
	}

	private static int lr2RoundUp(double x) {
		int t = (int) x;
		return ((double) t) == x ? t : t + 1;
	}
}
