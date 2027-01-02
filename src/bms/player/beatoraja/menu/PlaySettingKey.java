package bms.player.beatoraja.menu;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayerConfig;

/**
 * Strongly typed keys of the hierarchical play settings.
 * <p>
 * Every key has a stable JSON {@link #id()}, a value {@link Type}, a built-in default, a
 * validated range, an {@link ApplyTiming} and the set of tiers it may be stored in.
 * {@link Scope#PLAY_CONFIG} keys live in {@link PlayConfig} (per mode in the legacy profile);
 * {@link Scope#PLAYER} keys live directly in {@link PlayerConfig} (player wide).
 */
public enum PlaySettingKey {
	HISPEED("hispeed", Type.FLOAT, 1.0f, PlayConfig.HISPEED_MIN, PlayConfig.HISPEED_MAX, ApplyTiming.IMMEDIATE,
			PlayConfig::getHispeed, (c, v) -> c.setHispeed((Float) v)),
	DURATION("duration", Type.INT, 500, PlayConfig.DURATION_MIN, PlayConfig.DURATION_MAX, ApplyTiming.IMMEDIATE,
			PlayConfig::getDuration, (c, v) -> c.setDuration((Integer) v)),
	FIX_HISPEED("fixHispeed", Type.INT, PlayConfig.FIX_HISPEED_MAINBPM, PlayConfig.FIX_HISPEED_OFF,
			PlayConfig.FIX_HISPEED_MINBPM, ApplyTiming.NEXT_PLAY,
			PlayConfig::getFixhispeed, (c, v) -> c.setFixhispeed((Integer) v)),
	HISPEED_MARGIN("hispeedMargin", Type.FLOAT, 0.25f, PlayConfig.HISPEEDMARGIN_MIN, PlayConfig.HISPEEDMARGIN_MAX,
			ApplyTiming.NEXT_PLAY, PlayConfig::getHispeedMargin, (c, v) -> c.setHispeedMargin((Float) v)),
	LANECOVER("lanecover", Type.FLOAT, 0.2f, 0f, 1f, ApplyTiming.IMMEDIATE,
			PlayConfig::getLanecover, (c, v) -> c.setLanecover((Float) v)),
	ENABLE_LANECOVER("enableLanecover", Type.BOOL, true, 0, 1, ApplyTiming.IMMEDIATE,
			PlayConfig::isEnablelanecover, (c, v) -> c.setEnablelanecover((Boolean) v)),
	LIFT("lift", Type.FLOAT, 0.1f, 0f, 1f, ApplyTiming.IMMEDIATE,
			PlayConfig::getLift, (c, v) -> c.setLift((Float) v)),
	ENABLE_LIFT("enableLift", Type.BOOL, false, 0, 1, ApplyTiming.IMMEDIATE,
			PlayConfig::isEnablelift, (c, v) -> c.setEnablelift((Boolean) v)),
	HIDDEN("hidden", Type.FLOAT, 0.1f, 0f, 1f, ApplyTiming.IMMEDIATE,
			PlayConfig::getHidden, (c, v) -> c.setHidden((Float) v)),
	ENABLE_HIDDEN("enableHidden", Type.BOOL, false, 0, 1, ApplyTiming.IMMEDIATE,
			PlayConfig::isEnablehidden, (c, v) -> c.setEnablehidden((Boolean) v)),
	LANECOVER_MARGIN_LOW("lanecoverMarginLow", Type.FLOAT, 0.001f, 0f, 1f, ApplyTiming.IMMEDIATE,
			PlayConfig::getLanecovermarginlow, (c, v) -> c.setLanecovermarginlow((Float) v)),
	LANECOVER_MARGIN_HIGH("lanecoverMarginHigh", Type.FLOAT, 0.01f, 0f, 1f, ApplyTiming.IMMEDIATE,
			PlayConfig::getLanecovermarginhigh, (c, v) -> c.setLanecovermarginhigh((Float) v)),
	LANECOVER_SWITCH_DURATION("lanecoverSwitchDuration", Type.INT, 500, 0, 1000000, ApplyTiming.IMMEDIATE,
			PlayConfig::getLanecoverswitchduration, (c, v) -> c.setLanecoverswitchduration((Integer) v)),
	CONSTANT("constant", Type.BOOL, false, 0, 1, ApplyTiming.NEXT_PLAY,
			PlayConfig::isEnableConstant, (c, v) -> c.setEnableConstant((Boolean) v)),
	CONSTANT_FADEIN_TIME("constantFadeinTime", Type.INT, 100, PlayConfig.CONSTANT_FADEIN_MIN,
			PlayConfig.CONSTANT_FADEIN_MAX, ApplyTiming.NEXT_PLAY,
			PlayConfig::getConstantFadeinTime, (c, v) -> c.setConstantFadeinTime((Integer) v)),
	NOTE_VISIBILITY("noteVisibility", Type.INT, 0, 0, 3, ApplyTiming.IMMEDIATE,
			PlayConfig::getNoteVisibility, (c, v) -> c.setNoteVisibility((Integer) v)),
	HISPEED_AUTO_ADJUST("hispeedAutoAdjust", Type.BOOL, false, 0, 1, ApplyTiming.IMMEDIATE,
			PlayConfig::isEnableHispeedAutoAdjust, (c, v) -> c.setHispeedAutoAdjust((Boolean) v)),
	ANALOG_SCRATCH_HISPEED("analogScratchHispeed", Type.BOOL, false, 0, 1, ApplyTiming.NEXT_PLAY,
			PlayConfig::isAnalogScratchHispeed, (c, v) -> c.setAnalogScratchHispeed((Boolean) v)),

	JUDGETIMING("judgetiming", Type.INT, 0, PlayerConfig.JUDGETIMING_MIN, PlayerConfig.JUDGETIMING_MAX,
			ApplyTiming.NEXT_PLAY, EnumSet.of(SettingTier.GLOBAL, SettingTier.SESSION),
			PlayerConfig::getJudgetiming, (p, v) -> p.setJudgetiming((Integer) v)),
	AUTO_JUDGETIMING("notesDisplayTimingAutoAdjust", Type.BOOL, false, 0, 1, ApplyTiming.NEXT_PLAY,
			EnumSet.of(SettingTier.GLOBAL, SettingTier.SESSION),
			PlayerConfig::isNotesDisplayTimingAutoAdjust, (p, v) -> p.setNotesDisplayTimingAutoAdjust((Boolean) v)),
	ESC_SHORT_PRESS_DURATION("escShortPressDuration", Type.INT, PlayerConfig.ESC_SHORT_PRESS_DURATION_DEFAULT,
			PlayerConfig.ESC_SHORT_PRESS_DURATION_MIN, PlayerConfig.ESC_SHORT_PRESS_DURATION_MAX,
			ApplyTiming.IMMEDIATE, EnumSet.of(SettingTier.GLOBAL),
			PlayerConfig::getEscShortPressDuration, (p, v) -> p.setEscShortPressDuration((Integer) v)),
	ESC_ABORT_PRESS_DURATION("escAbortPressDuration", Type.INT, PlayerConfig.ESC_ABORT_PRESS_DURATION_DEFAULT,
			PlayerConfig.ESC_ABORT_PRESS_DURATION_MIN, PlayerConfig.ESC_ABORT_PRESS_DURATION_MAX,
			ApplyTiming.IMMEDIATE, EnumSet.of(SettingTier.GLOBAL),
			PlayerConfig::getEscAbortPressDuration, (p, v) -> p.setEscAbortPressDuration((Integer) v)),
	EXIT_PRESS_DURATION("exitPressDuration", Type.INT, 1000,
			PlayerConfig.EXIT_PRESS_DURATION_MIN, PlayerConfig.EXIT_PRESS_DURATION_MAX,
			ApplyTiming.IMMEDIATE, EnumSet.of(SettingTier.GLOBAL),
			PlayerConfig::getExitPressDuration, (p, v) -> p.setExitPressDuration((Integer) v));

	/** Value type of a key. */
	public enum Type { FLOAT, INT, BOOL }

	/** Where the dense (legacy) value of a key lives. */
	public enum Scope {
		/** Per mode in {@link PlayConfig}. */
		PLAY_CONFIG,
		/** Player wide in {@link PlayerConfig}. */
		PLAYER
	}

	/**
	 * Keys written back from the lane renderer at the end of a play. Covers heights AND the three
	 * cover toggles (the legacy {@code BMSPlayer.saveConfig} only wrote heights, plus
	 * {@code enablelanecover} in BATTLE). Only keys changed during the play are written.
	 */
	public static final Set<PlaySettingKey> PLAY_WRITABLE = Collections.unmodifiableSet(EnumSet.of(
			HISPEED, DURATION, LANECOVER, ENABLE_LANECOVER, LIFT, ENABLE_LIFT, HIDDEN, ENABLE_HIDDEN, NOTE_VISIBILITY));

	private static final Set<SettingTier> PLAY_CONFIG_TIERS = Collections.unmodifiableSet(
			EnumSet.of(SettingTier.GLOBAL, SettingTier.MODE, SettingTier.SKIN, SettingTier.SESSION));

	private final String id;
	private final Type type;
	private final Object defaultValue;
	private final double min;
	private final double max;
	private final ApplyTiming applyTiming;
	private final Scope scope;
	private final Set<SettingTier> tiers;
	private final Function<PlayConfig, Object> playConfigGetter;
	private final BiConsumer<PlayConfig, Object> playConfigSetter;
	private final Function<PlayerConfig, Object> playerGetter;
	private final BiConsumer<PlayerConfig, Object> playerSetter;

	PlaySettingKey(String id, Type type, Object defaultValue, double min, double max, ApplyTiming timing,
			Function<PlayConfig, Object> getter, BiConsumer<PlayConfig, Object> setter) {
		this.id = id;
		this.type = type;
		this.defaultValue = defaultValue;
		this.min = min;
		this.max = max;
		this.applyTiming = timing;
		this.scope = Scope.PLAY_CONFIG;
		// Enum constructors cannot read non-constant static fields; tiers() supplies the shared set.
		this.tiers = null;
		this.playConfigGetter = getter;
		this.playConfigSetter = setter;
		this.playerGetter = null;
		this.playerSetter = null;
	}

	PlaySettingKey(String id, Type type, Object defaultValue, double min, double max, ApplyTiming timing,
			EnumSet<SettingTier> tiers, Function<PlayerConfig, Object> getter, BiConsumer<PlayerConfig, Object> setter) {
		this.id = id;
		this.type = type;
		this.defaultValue = defaultValue;
		this.min = min;
		this.max = max;
		this.applyTiming = timing;
		this.scope = Scope.PLAYER;
		this.tiers = Collections.unmodifiableSet(tiers);
		this.playConfigGetter = null;
		this.playConfigSetter = null;
		this.playerGetter = getter;
		this.playerSetter = setter;
	}

	public String id() { return id; }
	public Type type() { return type; }
	public Object defaultValue() { return defaultValue; }
	public double min() { return min; }
	public double max() { return max; }
	public ApplyTiming applyTiming() { return applyTiming; }
	public Scope scope() { return scope; }

	/** Tiers this key may be stored in. */
	public Set<SettingTier> tiers() {
		return tiers != null ? tiers : PLAY_CONFIG_TIERS;
	}

	public boolean allows(SettingTier tier) {
		return tier != null && tiers().contains(tier);
	}

	public boolean isPlayConfigKey() { return scope == Scope.PLAY_CONFIG; }

	/** Reads the dense value of a {@link Scope#PLAY_CONFIG} key. */
	public Object read(PlayConfig config) {
		if (playConfigGetter == null || config == null) {
			throw new IllegalStateException(this + " is not stored in PlayConfig");
		}
		return normalize(playConfigGetter.apply(config));
	}

	/** Writes a {@link Scope#PLAY_CONFIG} key; invalid values are ignored. */
	public void write(PlayConfig config, Object value) {
		Object v = normalize(value);
		if (playConfigSetter == null || config == null) {
			throw new IllegalStateException(this + " is not stored in PlayConfig");
		}
		if (v != null) {
			playConfigSetter.accept(config, v);
		}
	}

	/** Reads the dense value of a {@link Scope#PLAYER} key. */
	public Object read(PlayerConfig player) {
		if (playerGetter == null || player == null) {
			throw new IllegalStateException(this + " is not stored in PlayerConfig");
		}
		return normalize(playerGetter.apply(player));
	}

	/** Writes a {@link Scope#PLAYER} key; invalid values are ignored. */
	public void write(PlayerConfig player, Object value) {
		Object v = normalize(value);
		if (playerSetter == null || player == null) {
			throw new IllegalStateException(this + " is not stored in PlayerConfig");
		}
		if (v != null) {
			playerSetter.accept(player, v);
		}
	}

	/**
	 * Converts a value to the key type and clamps it to the valid range.
	 *
	 * @return the canonical value, or {@code null} if it cannot represent a valid value
	 */
	public Object normalize(Object value) {
		if (value == null) {
			return null;
		}
		switch (type) {
		case BOOL:
			if (value instanceof Boolean b) {
				return b;
			}
			if (value instanceof String s) {
				String t = s.trim();
				if (t.equalsIgnoreCase("true")) return Boolean.TRUE;
				if (t.equalsIgnoreCase("false")) return Boolean.FALSE;
			}
			return null;
		case INT: {
			double d;
			if (value instanceof Number n) {
				d = n.doubleValue();
			} else if (value instanceof String s) {
				try {
					d = Double.parseDouble(s.trim());
				} catch (NumberFormatException e) {
					return null;
				}
			} else {
				return null;
			}
			if (!Double.isFinite(d)) {
				return null;
			}
			long l = Math.round(d);
			return (int) Math.max((long) min, Math.min((long) max, l));
		}
		case FLOAT: {
			float f;
			if (value instanceof Number n) {
				f = n.floatValue();
			} else if (value instanceof String s) {
				try {
					f = Float.parseFloat(s.trim());
				} catch (NumberFormatException e) {
					return null;
				}
			} else {
				return null;
			}
			if (!Float.isFinite(f)) {
				return null;
			}
			return Math.max((float) min, Math.min((float) max, f));
		}
		default:
			return null;
		}
	}

	/** Canonical JSON string of a value (exact round trip through {@link #parse(String)}). */
	public String format(Object value) {
		Object v = normalize(value);
		return v == null ? null : v.toString();
	}

	/** Parses a JSON string; {@code null} when invalid. */
	public Object parse(String text) {
		return normalize(text);
	}

	/** Bitwise value equality (floats compared by bits so a write is skipped only when truly unchanged). */
	public boolean sameValue(Object a, Object b) {
		Object x = normalize(a);
		Object y = normalize(b);
		if (x == null || y == null) {
			return x == y;
		}
		if (type == Type.FLOAT) {
			return Float.floatToIntBits((Float) x) == Float.floatToIntBits((Float) y);
		}
		return x.equals(y);
	}

	/** Looks a key up by its JSON id. */
	public static PlaySettingKey fromId(String id) {
		if (id != null) {
			for (PlaySettingKey key : values()) {
				if (key.id.equals(id)) {
					return key;
				}
			}
		}
		return null;
	}
}
