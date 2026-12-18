package bms.player.beatoraja.menu;

import java.util.Locale;

import bms.model.Mode;

/**
 * Explicit opt-in per-skin override, stored as a keyed diff inside the player profile
 * ({@code config_player.json}). Skin files are never modified.
 * <p>
 * The key is {@code (mode, normalizedSkinPath)}; values only apply while {@link #isEnabled()} is
 * {@code true}, so disabling an override keeps its values for later without affecting play.
 */
public final class SkinSettingsOverride {
	static final int MAX_PATH_LENGTH = 512;

	/** {@link Mode#name()} of the key mode. */
	private String mode;
	/** Normalized skin path ({@link #normalizeSkinPath(String)}). */
	private String skinPath;
	private boolean enabled;
	private PlaySettingsLayer values = new PlaySettingsLayer();

	public SkinSettingsOverride() {
	}

	public SkinSettingsOverride(Mode mode, String skinPath, boolean enabled) {
		this.mode = mode != null ? mode.name() : null;
		this.skinPath = normalizeSkinPath(skinPath);
		this.enabled = enabled;
	}

	public String getMode() { return mode; }
	public String getSkinPath() { return skinPath; }
	public boolean isEnabled() { return enabled; }
	public void setEnabled(boolean enabled) { this.enabled = enabled; }

	public PlaySettingsLayer getValues() {
		if (values == null) {
			values = new PlaySettingsLayer();
		}
		return values;
	}

	public boolean matches(Mode mode, String skinPath) {
		String normalized = normalizeSkinPath(skinPath);
		return mode != null && normalized != null && mode.name().equals(this.mode) && normalized.equals(this.skinPath);
	}

	/** Valid entries have a known mode and a usable skin path. */
	public boolean validate() {
		skinPath = normalizeSkinPath(skinPath);
		if (skinPath == null || mode == null) {
			return false;
		}
		try {
			mode = HierarchicalSettingsConfig.canonicalMode(Mode.valueOf(mode)).name();
		} catch (IllegalArgumentException e) {
			return false;
		}
		getValues().validate();
		return true;
	}

	public SkinSettingsOverride copy() {
		SkinSettingsOverride copy = new SkinSettingsOverride();
		copy.mode = mode;
		copy.skinPath = skinPath;
		copy.enabled = enabled;
		copy.values = getValues().copy();
		return copy;
	}

	/**
	 * Canonical skin key: forward slashes, no leading {@code ./}, collapsed separators, lower case
	 * (Windows paths are case-insensitive).
	 *
	 * @return normalized path, or {@code null} if blank/too long
	 */
	public static String normalizeSkinPath(String path) {
		if (path == null) {
			return null;
		}
		String p = path.trim().replace('\\', '/');
		while (p.contains("//")) {
			p = p.replace("//", "/");
		}
		while (p.startsWith("./")) {
			p = p.substring(2);
		}
		p = p.toLowerCase(Locale.ROOT);
		return p.isEmpty() || p.length() > MAX_PATH_LENGTH ? null : p;
	}
}
