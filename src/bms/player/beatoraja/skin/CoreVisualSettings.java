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
		bombAlpha = clamp(bombAlpha, ALPHA_MIN, ALPHA_MAX, ALPHA_DEFAULT);
		bombScale = clamp(bombScale, SCALE_MIN, SCALE_MAX, SCALE_DEFAULT);
		holdAlpha = clamp(holdAlpha, ALPHA_MIN, ALPHA_MAX, ALPHA_DEFAULT);
		holdScale = clamp(holdScale, SCALE_MIN, SCALE_MAX, SCALE_DEFAULT);
		laneCoverAlpha = clamp(laneCoverAlpha, ALPHA_MIN, ALPHA_MAX, ALPHA_DEFAULT);
		return true;
	}

	public void resetToDefaults() {
		bombAlpha = ALPHA_DEFAULT;
		bombScale = SCALE_DEFAULT;
		holdAlpha = ALPHA_DEFAULT;
		holdScale = SCALE_DEFAULT;
		laneCoverAlpha = ALPHA_DEFAULT;
		noBlink = false;
		pgreatFix = false;
	}

	public boolean isDefault() {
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
		return Float.compare(bombAlpha, other.bombAlpha) == 0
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
		return result;
	}
}
