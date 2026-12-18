package bms.player.beatoraja.menu;

/**
 * Result of resolving one {@link PlaySettingKey} through the tiers
 * {@code DEFAULT -> GLOBAL -> MODE -> SKIN -> SESSION} (later tiers win).
 *
 * @param key               resolved key
 * @param effectiveValue    value in effect (canonical type of the key, never {@code null})
 * @param sourceTier        tier that provides {@code effectiveValue} ({@link SettingTier#DEFAULT} if none)
 * @param saveTarget        tier a change of this value is written to (never {@link SettingTier#DEFAULT})
 * @param applyTiming       when a change takes effect
 * @param hasSessionOverride the session layer holds a value for the key
 * @param hasSkinOverride   an <em>enabled</em> skin override holds a value for the key
 * @param hasModeOverride   the mode tier holds an explicit value (mode does not follow global)
 * @param hasGlobalOverride the global tier holds a value for the key
 */
public record ResolvedSetting<T>(PlaySettingKey key, T effectiveValue, SettingTier sourceTier, SettingTier saveTarget,
		ApplyTiming applyTiming, boolean hasSessionOverride, boolean hasSkinOverride, boolean hasModeOverride,
		boolean hasGlobalOverride) {

	/** Whether the value comes from a tier above the persistent profile layers. */
	public boolean isTransient() {
		return sourceTier == SettingTier.SESSION;
	}

	/** Whether {@code effectiveValue} differs from the built-in default. */
	public boolean differsFromDefault() {
		return !key.sameValue(effectiveValue, key.defaultValue());
	}
}
