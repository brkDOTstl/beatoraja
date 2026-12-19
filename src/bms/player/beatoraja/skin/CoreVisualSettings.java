package bms.player.beatoraja.skin;

import bms.player.beatoraja.Validatable;

/**
 * Core visual presentation overrides applied at render time using {@link SkinPropertyMapper}
 * component grouping (zero-allocation on the render hot path, never mutates skin files on disk).
 */
public class CoreVisualSettings implements Validatable {

	public static final float ALPHA_MIN = 0.0f;
	public static final float ALPHA_MAX = 1.0f;
	public static final float ALPHA_DEFAULT = 1.0f;

	public static final float SCALE_MIN = 0.25f;
	public static final float SCALE_MAX = 2.0f;
	public static final float SCALE_DEFAULT = 1.0f;

	/** Controls shared by the digit shortcuts and the menu. Pixel offsets are in skin coordinates. */
	public enum Tune {
		LANE_X("画面水平", -320, 320, 0, 2), LANE_Y("画面垂直", -240, 240, 0, 2),
		LANE_WIDTH("画面宽度", 50, 160, 100, 1), LANE_HEIGHT("画面高度", 50, 160, 100, 1),
		JUDGE_X("判定字水平", -320, 320, 0, 2), JUDGE_Y("判定字垂直", -240, 240, 0, 2),
		NOTE_WIDTH("音符宽度", 25, 200, 100, 5), NOTE_HEIGHT("音符厚度", 25, 300, 100, 5),
		DARK("DARK", 0, 2, 0, 1), BEAM_ALPHA("键光不透明度", 0, 100, 100, 5),
		BEAM_HEIGHT("键光高度", 25, 200, 100, 5), JUDGE_ALPHA("判定字不透明度", 0, 100, 100, 5);

		public final String label;
		final int min, max, initial, step;
		Tune(String label, int min, int max, int initial, int step) {
			this.label = label;
			this.min = min;
			this.max = max;
			this.initial = initial;
			this.step = step;
		}
		public String format(int value) {
			if (this == DARK) return value == 0 ? "OFF" : value == 1 ? "DARK1" : "DARK2";
			return value + (min < 0 ? " px" : "%");
		}
	}

	// Append new entries to Tune to keep the serialized positions stable.
	private static final Tune[] TUNES = Tune.values();
	private static int[] defaults() {
		int[] values = new int[TUNES.length];
		for (Tune t : TUNES) values[t.ordinal()] = t.initial;
		return values;
	}
	private int[] tuning = defaults();
	public int get(Tune t) { return tuning[t.ordinal()]; }
	public void set(Tune t, int value) { tuning[t.ordinal()] = Math.max(t.min, Math.min(t.max, value)); }
	public void step(Tune t, int direction) { set(t, get(t) + Integer.signum(direction) * t.step); }
	/** Legacy API name. The first four tuning slots now control the entire play screen. */
	public boolean movesLane() {
		return get(Tune.LANE_X) != 0 || get(Tune.LANE_Y) != 0
				|| get(Tune.LANE_WIDTH) != 100 || get(Tune.LANE_HEIGHT) != 100;
	}

	private float bombAlpha = ALPHA_DEFAULT;
	private float bombScale = SCALE_DEFAULT;
	private float holdAlpha = ALPHA_DEFAULT;
	private float holdScale = SCALE_DEFAULT;
	private float laneCoverAlpha = ALPHA_DEFAULT;
	private boolean noBlink = false;
	private boolean pgreatFix = false;

	public CoreVisualSettings() {
	}

	public float getBombAlpha() {
		return bombAlpha;
	}

	public void setBombAlpha(float bombAlpha) {
		this.bombAlpha = clamp(bombAlpha, ALPHA_MIN, ALPHA_MAX, ALPHA_DEFAULT);
	}

	public float getBombScale() {
		return bombScale;
	}

	public void setBombScale(float bombScale) {
		this.bombScale = clamp(bombScale, SCALE_MIN, SCALE_MAX, SCALE_DEFAULT);
	}

	public float getHoldAlpha() {
		return holdAlpha;
	}

	public void setHoldAlpha(float holdAlpha) {
		this.holdAlpha = clamp(holdAlpha, ALPHA_MIN, ALPHA_MAX, ALPHA_DEFAULT);
	}

	public float getHoldScale() {
		return holdScale;
	}

	public void setHoldScale(float holdScale) {
		this.holdScale = clamp(holdScale, SCALE_MIN, SCALE_MAX, SCALE_DEFAULT);
	}

	public float getLaneCoverAlpha() {
		return laneCoverAlpha;
	}

	public void setLaneCoverAlpha(float laneCoverAlpha) {
		this.laneCoverAlpha = clamp(laneCoverAlpha, ALPHA_MIN, ALPHA_MAX, ALPHA_DEFAULT);
	}

	public boolean isNoBlink() {
		return noBlink;
	}

	public void setNoBlink(boolean noBlink) {
		this.noBlink = noBlink;
	}

	public boolean isPgreatFix() {
		return pgreatFix;
	}

	public void setPgreatFix(boolean pgreatFix) {
		this.pgreatFix = pgreatFix;
	}

	@Override
	public boolean validate() {
		if (tuning == null || tuning.length != TUNES.length) {
			int[] saved = tuning;
			tuning = defaults();
			if (saved != null) System.arraycopy(saved, 0, tuning, 0, Math.min(saved.length, tuning.length));
		}
		for (Tune t : TUNES) set(t, get(t));
		bombAlpha = clamp(bombAlpha, ALPHA_MIN, ALPHA_MAX, ALPHA_DEFAULT);
		bombScale = clamp(bombScale, SCALE_MIN, SCALE_MAX, SCALE_DEFAULT);
		holdAlpha = clamp(holdAlpha, ALPHA_MIN, ALPHA_MAX, ALPHA_DEFAULT);
		holdScale = clamp(holdScale, SCALE_MIN, SCALE_MAX, SCALE_DEFAULT);
		laneCoverAlpha = clamp(laneCoverAlpha, ALPHA_MIN, ALPHA_MAX, ALPHA_DEFAULT);
		return true;
	}

	public void resetToDefaults() {
		tuning = defaults();
		bombAlpha = ALPHA_DEFAULT;
		bombScale = SCALE_DEFAULT;
		holdAlpha = ALPHA_DEFAULT;
		holdScale = SCALE_DEFAULT;
		laneCoverAlpha = ALPHA_DEFAULT;
		noBlink = false;
		pgreatFix = false;
	}

	public boolean isDefault() {
		for (Tune t : TUNES) if (get(t) != t.initial) return false;
		return Math.abs(bombAlpha - ALPHA_DEFAULT) <= 1e-5f
				&& Math.abs(bombScale - SCALE_DEFAULT) <= 1e-5f
				&& Math.abs(holdAlpha - ALPHA_DEFAULT) <= 1e-5f
				&& Math.abs(holdScale - SCALE_DEFAULT) <= 1e-5f
				&& Math.abs(laneCoverAlpha - ALPHA_DEFAULT) <= 1e-5f
				&& !noBlink
				&& !pgreatFix;
	}

	public CoreVisualSettings copy() {
		final CoreVisualSettings out = new CoreVisualSettings();
		out.tuning = tuning.clone();
		out.bombAlpha = bombAlpha;
		out.bombScale = bombScale;
		out.holdAlpha = holdAlpha;
		out.holdScale = holdScale;
		out.laneCoverAlpha = laneCoverAlpha;
		out.noBlink = noBlink;
		out.pgreatFix = pgreatFix;
		return out;
	}

	private static float clamp(float value, float min, float max, float fallback) {
		if (!Float.isFinite(value)) {
			return fallback;
		}
		if (value < min) {
			return min;
		}
		if (value > max) {
			return max;
		}
		return value;
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj) {
			return true;
		}
		if (!(obj instanceof CoreVisualSettings other)) {
			return false;
		}
		return java.util.Arrays.equals(tuning, other.tuning)
				&& Float.compare(bombAlpha, other.bombAlpha) == 0
				&& Float.compare(bombScale, other.bombScale) == 0
				&& Float.compare(holdAlpha, other.holdAlpha) == 0
				&& Float.compare(holdScale, other.holdScale) == 0
				&& Float.compare(laneCoverAlpha, other.laneCoverAlpha) == 0
				&& noBlink == other.noBlink
				&& pgreatFix == other.pgreatFix;
	}

	@Override
	public int hashCode() {
		int result = Float.floatToIntBits(bombAlpha);
		result = 31 * result + Float.floatToIntBits(bombScale);
		result = 31 * result + Float.floatToIntBits(holdAlpha);
		result = 31 * result + Float.floatToIntBits(holdScale);
		result = 31 * result + Float.floatToIntBits(laneCoverAlpha);
		result = 31 * result + Boolean.hashCode(noBlink);
		result = 31 * result + Boolean.hashCode(pgreatFix);
		return 31 * result + java.util.Arrays.hashCode(tuning);
	}
}
