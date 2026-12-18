package bms.player.beatoraja.menu;

/**
 * Tiers of the hierarchical play settings, in resolution order (later tiers win).
 * <p>
 * {@link #DEFAULT} is never stored: it only reports that no tier provides a value and the
 * built-in {@link PlaySettingKey#defaultValue()} is in effect.
 */
public enum SettingTier {
	/** Built-in default of the key (never persisted). */
	DEFAULT,
	/** Player-wide layer shared by every mode. */
	GLOBAL,
	/** Per key-mode layer (backed by the legacy {@code PlayModeConfig.playconfig}). */
	MODE,
	/** Explicit opt-in per (mode, skin) override stored in the player profile. */
	SKIN,
	/** Transient layer for the current run of the current profile. Never persisted. */
	SESSION;

	/** Whether values may be written to this tier. */
	public boolean isWritable() {
		return this != DEFAULT;
	}

	/** Whether values of this tier are written to {@code config_player.json}. */
	public boolean isPersistent() {
		return this == GLOBAL || this == MODE || this == SKIN;
	}

	/** Lenient parse used for JSON fields; unknown names fall back to {@code fallback}. */
	public static SettingTier parse(String name, SettingTier fallback) {
		if (name != null) {
			for (SettingTier tier : values()) {
				if (tier.name().equalsIgnoreCase(name.trim())) {
					return tier;
				}
			}
		}
		return fallback;
	}
}
