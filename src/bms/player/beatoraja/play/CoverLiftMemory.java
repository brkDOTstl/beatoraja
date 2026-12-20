package bms.player.beatoraja.play;

/**
 * Tracks transient LIFT/LANECOVER overflow memory so raising LIFT past zero lane cover
 * and lowering it back restores the original cover position without altering persisted
 * {@link bms.player.beatoraja.PlayConfig} fields.
 */
public final class CoverLiftMemory {

	private static final double EPS = 1e-6;

	/** Unconsumed lift distance ({@code d}): lift changes made without a linked cover move. */
	private double pastCover;
	/** Unsaturated cover coordinate minus stored cover ({@code q}), negative while in overflow debt. */
	private double coverOffset;

	public void reset() {
		pastCover = 0.0;
		coverOffset = 0.0;
	}

	public double getCoverOffset() {
		return coverOffset;
	}

	public double getPastCover() {
		return pastCover;
	}

	/**
	 * Records a direct lane-cover edit. Only a real change clears overflow debt ({@code coverOffset});
	 * boundary no-ops retain debt and {@code pastCover} is always preserved.
	 */
	public float onCoverEdit(float prevCover, float nextCover) {
		final double prevC = clamp01(prevCover);
		final double nextC = clamp01(nextCover);
		if (Math.abs(nextC - prevC) > EPS) {
			coverOffset = 0.0;
		}
		return (float) nextC;
	}

	/**
	 * Applies a LIFT transition and returns the updated lane cover value.
	 */
	public float applyLift(float prevCover, float prevLift, float nextLift, boolean liftEnabled, boolean coverLinked) {
		final double prevC = clamp01(prevCover);
		final double prevL = clamp01(prevLift);
		final double nextL = clamp01(nextLift);
		final double delta = nextL - prevL;
		final double maxCover = Math.max(0.0, 1.0 - nextL);
		if (liftEnabled && coverLinked) {
			final double movement;
			if (delta >= 0.0) {
				movement = -delta;
			} else {
				final double lower = -delta;
				final double debt = Math.min(lower, Math.max(0.0, -coverOffset));
				final double credit = Math.max(0.0, prevL - pastCover);
				movement = debt + Math.min(lower - debt, credit);
			}
			final double coordinate = prevC + coverOffset + movement;
			final double nextC = Math.max(0.0, Math.min(maxCover, coordinate));
			coverOffset = snapZero(coordinate - nextC);
			pastCover = snapZero(pastCover + delta + (nextC - prevC));
			return (float) nextC;
		} else {
			pastCover = snapZero(pastCover + delta);
			return (float) prevC;
		}
	}

	private static double snapZero(double v) {
		return Math.abs(v) < EPS ? 0.0 : v;
	}

	private static double clamp01(double v) {
		return Math.max(0.0, Math.min(1.0, v));
	}
}
