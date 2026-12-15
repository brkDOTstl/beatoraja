package bms.player.beatoraja.audio;

/**
 * 出力段のピークリミッター(ステレオリンク、即時アタック)。ミキサースレッドからのみ使う。
 * <p>
 * 信号が {@link #CEILING} を超えないようにゲインを下げ、{@link #RELEASE_SECONDS} で戻す。
 * ゲインが1のときは {@link #CEILING} 以下の有限サンプルに一切手を加えない(ビット単位でそのまま)。
 * 非有限サンプル(NaN/±Inf)はチャンネルごとに 0 へ無害化してからピーク検出を行い、
 * 他チャンネルの過大入力の見逃しやゲインの 0 落ちを防ぐ。
 */
final class OutputLimiter {

	static final float CEILING = 0.98f;
	static final double RELEASE_SECONDS = 0.15;

	private final int channels;
	private double gain = 1.0;

	// Lightweight primitive telemetry published once per process() block (zero allocations).
	private volatile long overCeilingFrames;
	private volatile long overUnityFrames;
	private volatile long limitedFrames;
	private volatile long nonFiniteSamples;
	private volatile float maxPreLimiterPeak;
	private volatile double minGain = 1.0;

	OutputLimiter(int channels) {
		this.channels = channels;
	}

	/** ゲインが1(何もしていない状態)か */
	boolean isIdle() {
		return gain == 1.0;
	}

	double getGain() {
		return gain;
	}

	/** ゲインとテレメトリを初期状態に戻す(ストリーム開始・再オープン用)。 */
	void reset() {
		gain = 1.0;
		resetTelemetry();
	}

	/** テレメトリカウンタのみ初期化する(現在のゲイン状態は維持)。 */
	void resetTelemetry() {
		overCeilingFrames = 0L;
		overUnityFrames = 0L;
		limitedFrames = 0L;
		nonFiniteSamples = 0L;
		maxPreLimiterPeak = 0f;
		minGain = 1.0;
	}

	long getOverCeilingFrames() {
		return overCeilingFrames;
	}

	long getOverUnityFrames() {
		return overUnityFrames;
	}

	long getLimitedFrames() {
		return limitedFrames;
	}

	long getNonFiniteSamples() {
		return nonFiniteSamples;
	}

	float getMaxPreLimiterPeak() {
		return maxPreLimiterPeak;
	}

	double getMinGain() {
		return minGain;
	}

	void process(float[] buf, int frames, int sampleRate) {
		if (sampleRate <= 0 || frames <= 0) {
			return;
		}
		final double release = 1.0 - Math.exp(-1.0 / (RELEASE_SECONDS * sampleRate));
		double g = gain;
		float blockMaxPeak = 0f;
		double blockMinGain = 1.0;
		long blockOverCeiling = 0L;
		long blockOverUnity = 0L;
		long blockLimited = 0L;
		long blockNonFinite = 0L;

		for (int n = 0, i = 0; n < frames; n++, i += channels) {
			float s0 = buf[i];
			if (!Float.isFinite(s0)) {
				s0 = 0f;
				buf[i] = 0f;
				blockNonFinite++;
			}
			float peak = Math.abs(s0);
			float s1 = 0f;
			if (channels == 2) {
				s1 = buf[i + 1];
				if (!Float.isFinite(s1)) {
					s1 = 0f;
					buf[i + 1] = 0f;
					blockNonFinite++;
				}
				float abs1 = Math.abs(s1);
				if (abs1 > peak) {
					peak = abs1;
				}
			}
			if (peak > blockMaxPeak) {
				blockMaxPeak = peak;
			}
			if (peak > CEILING) {
				blockOverCeiling++;
				if (peak > 1.0f) {
					blockOverUnity++;
				}
			}
			if (peak * g > CEILING) {
				g = (double) CEILING / (double) peak;
			}
			if (g < 1.0) {
				blockLimited++;
				if (g < blockMinGain) {
					blockMinGain = g;
				}
				final float fg = (float) g;
				buf[i] = s0 * fg;
				if (channels == 2) {
					buf[i + 1] = s1 * fg;
				}
				g += (1.0 - g) * release;
				if (1.0 - g < 1e-6) {
					g = 1.0;
				}
			}
		}
		gain = g;
		if (blockMaxPeak > maxPreLimiterPeak) {
			maxPreLimiterPeak = blockMaxPeak;
		}
		if (blockMinGain < minGain) {
			minGain = blockMinGain;
		}
		if (blockOverCeiling > 0L) {
			overCeilingFrames += blockOverCeiling;
		}
		if (blockOverUnity > 0L) {
			overUnityFrames += blockOverUnity;
		}
		if (blockLimited > 0L) {
			limitedFrames += blockLimited;
		}
		if (blockNonFinite > 0L) {
			nonFiniteSamples += blockNonFinite;
		}
	}
}
