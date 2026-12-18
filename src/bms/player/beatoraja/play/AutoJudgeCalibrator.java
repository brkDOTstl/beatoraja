package bms.player.beatoraja.play;

import bms.player.beatoraja.PlayerConfig;

/**
 * Visual timing adjustment. The LR2 sign estimator and the IIDX-inspired mean estimator use separate windows.
 *
 * <p>Bounded only by {@link PlayerConfig#JUDGETIMING_MIN}..{@link PlayerConfig#JUDGETIMING_MAX} ({@code ±2000ms}).
 * The mean estimator filters hits to {@code judge <= 2} (PGREAT/GREAT/GOOD) and {@code |mfastMicros| <= 200_000L} (200ms).
 * Sign convention matches vanilla {@link AbstractJudgeManager}: {@code mfast > 0} decreases {@code judgetiming},
 * {@code mfast < 0} increases {@code judgetiming}.
 */
public final class AutoJudgeCalibrator {

	public static final int DEFAULT_WINDOW_SIZE = 10;
	public static final double DEFAULT_GAIN = 0.5;
	public static final long DEFAULT_OUTLIER_LIMIT_MICROS = 200_000L;
	private static final double MIN_NUDGE_MEAN_MS = 1.5;

	private final int windowSize;
	private final double gain;
	private final long outlierLimitMicros;

	private long windowSumMicros;
	private int windowCount;
	private long lastLr2Step = Long.MIN_VALUE;
	private int activeMode = -1;
	private volatile int sampleCount;
	private volatile double lastMeanOffsetMs;
	private volatile int totalAppliedDeltaMs;

	public AutoJudgeCalibrator() {
		this(DEFAULT_WINDOW_SIZE, DEFAULT_GAIN, DEFAULT_OUTLIER_LIMIT_MICROS);
	}

	public AutoJudgeCalibrator(int windowSize, double gain, long outlierLimitMicros) {
		this.windowSize = Math.max(1, windowSize);
		this.gain = gain > 0.0 && Double.isFinite(gain) ? gain : DEFAULT_GAIN;
		this.outlierLimitMicros = Math.max(1_000L, outlierLimitMicros);
	}

	/**
	 * Records one judged note hit and returns the updated {@code judgetiming} in milliseconds.
	 *
	 * @param judge                judgment index ({@code 0=PGREAT, 1=GREAT, 2=GOOD, >=3 ignored})
	 * @param mfastMicros          timing offset in microseconds ({@code >0} decreases judgetiming, {@code <0} increases judgetiming)
	 * @param currentJudgeTimingMs current {@code player.getJudgetiming()} value
	 * @return updated judge timing clamped to {@link PlayerConfig#JUDGETIMING_MIN}..{@link PlayerConfig#JUDGETIMING_MAX}
	 */
	public synchronized int recordHit(int judge, long mfastMicros, int currentJudgeTimingMs) {
		if (judge < 0 || judge > 2 || mfastMicros < -outlierLimitMicros || mfastMicros > outlierLimitMicros) {
			return clampJudgeTiming(currentJudgeTimingMs);
		}
		windowSumMicros += mfastMicros;
		windowCount++;
		sampleCount++;

		if (windowCount < windowSize) {
			return clampJudgeTiming(currentJudgeTimingMs);
		}

		final double meanMs = (windowSumMicros / (double) windowCount) / 1000.0;
		windowSumMicros = 0L;
		windowCount = 0;
		lastMeanOffsetMs = meanMs;

		int stepMs = -(int) Math.round(meanMs * gain);
		if (stepMs == 0 && Math.abs(meanMs) >= MIN_NUDGE_MEAN_MS) {
			stepMs = meanMs > 0.0 ? -1 : 1;
		}
		final int updated = clampJudgeTiming(currentJudgeTimingMs + stepMs);
		totalAppliedDeltaMs += (updated - currentJudgeTimingMs);
		return updated;
	}

	/** A switch must not carry a partial sample window into the next estimator. */
	public synchronized void useMode(int mode) {
		if (activeMode == mode) return;
		reset();
		activeMode = mode;
	}

	/** LR2-style sign adjustment. mfast is note time minus press time. */
	public synchronized int recordLr2Hit(int judge, long mfastMicros, int currentMs, long frame) {
		if (judge < 0 || judge > 3) return clampJudgeTiming(currentMs);
		windowSumMicros += mfastMicros;
		windowCount++;
		sampleCount++;
		if (windowCount < windowSize) return clampJudgeTiming(currentMs);
		lastMeanOffsetMs = windowSumMicros / (windowCount * 1000.0);
		int step = -Long.signum(windowSumMicros);
		windowCount = 0;
		windowSumMicros = 0;
		if (frame == lastLr2Step || step == 0) return clampJudgeTiming(currentMs);
		lastLr2Step = frame;
		int adjusted = clampJudgeTiming(currentMs + step);
		totalAppliedDeltaMs += adjusted - currentMs;
		return adjusted;
	}

	public int getSampleCount() {
		return sampleCount;
	}

	public double getLastMeanOffsetMs() {
		return lastMeanOffsetMs;
	}

	public int getTotalAppliedDeltaMs() {
		return totalAppliedDeltaMs;
	}

	public synchronized void reset() {
		lastLr2Step = Long.MIN_VALUE;
		windowSumMicros = 0L;
		windowCount = 0;
		sampleCount = 0;
		lastMeanOffsetMs = 0.0;
		totalAppliedDeltaMs = 0;
	}

	private static int clampJudgeTiming(int value) {
		return Math.max(PlayerConfig.JUDGETIMING_MIN, Math.min(PlayerConfig.JUDGETIMING_MAX, value));
	}
}
