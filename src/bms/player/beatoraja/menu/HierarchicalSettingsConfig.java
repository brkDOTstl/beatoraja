package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import bms.model.Mode;

/**
 * Hierarchical play settings stored on {@code PlayerConfig} (field {@code hierarchicalSettings}).
 * <p>
 * Layout in {@code config_player.json} (all fields optional; old profiles load unchanged):
 * <pre>
 * "hierarchicalSettings": {
 *   "schemaVersion": 1,
 *   "global":  { "values": { "lanecover": "0.25" } },
 *   "modes":   [ { "mode": "BEAT_7K", "followGlobal": [ "lanecover" ] } ],
 *   "skins":   [ { "mode": "BEAT_7K", "skinPath": "skin/x/play7.json", "enabled": true,
 *                  "values": { "values": { "lift": "0.3" } } } ],
 *   "presets": [ { "name": "", "values": {...} }, {...}, {...} ],
 *   "defaultSaveTarget": "MODE"
 * }
 * </pre>
 * The MODE tier of {@link PlaySettingKey.Scope#PLAY_CONFIG} keys is the legacy dense
 * {@code PlayModeConfig.playconfig}; {@code modes[].followGlobal} lists keys for which a mode explicitly
 * inherits GLOBAL instead. The SESSION tier is {@code transient}: never written, and dropped together
 * with the {@code PlayerConfig} instance on profile switch.
 */
public final class HierarchicalSettingsConfig {
	/**
	 * Schema of the stored values. {@code 1} = Wave 1 semantics: {@code lanecover}/{@code lift}/{@code hidden} keep the
	 * legacy remaining-lane meaning of {@code PlayConfig}. A future schema (e.g. full-lane LIFT / SUDDEN+) must bump this
	 * and migrate explicitly; profiles with a higher, unknown schema are left untouched.
	 */
	public static final int CURRENT_SCHEMA_VERSION = 2;
	public static final int PRESET_COUNT = 3;
	static final int MAX_SKIN_OVERRIDES = 256;

	/** Mode-level metadata: keys for which the mode follows GLOBAL. */
	public static final class ModeSettingsEntry {
		private String mode;
		private String[] followGlobal = new String[0];

		public ModeSettingsEntry() {
		}

		ModeSettingsEntry(Mode mode) {
			this.mode = mode.name();
		}

		public String getMode() { return mode; }

		boolean follows(PlaySettingKey key) {
			if (followGlobal == null || key == null) return false;
			for (String id : followGlobal) {
				if (key.id().equals(id)) return true;
			}
			return false;
		}

		boolean setFollows(PlaySettingKey key, boolean follow) {
			Set<String> ids = new LinkedHashSet<>(followGlobal != null ? Arrays.asList(followGlobal) : List.of());
			boolean changed = follow ? ids.add(key.id()) : ids.remove(key.id());
			if (changed) followGlobal = ids.toArray(new String[0]);
			return changed;
		}

		boolean isEmpty() {
			return followGlobal == null || followGlobal.length == 0;
		}

		boolean validate() {
			if (mode == null) return false;
			try {
				Mode parsed = Mode.valueOf(mode);
				if (canonicalMode(parsed) != parsed) return false;
			} catch (IllegalArgumentException e) {
				return false;
			}
			Set<String> ids = new LinkedHashSet<>();
			if (followGlobal != null) {
				for (String id : followGlobal) {
					PlaySettingKey key = PlaySettingKey.fromId(id);
					// Only per-mode PlayConfig keys can follow GLOBAL.
					if (key != null && key.isPlayConfigKey()) ids.add(id);
				}
			}
			followGlobal = ids.toArray(new String[0]);
			return true;
		}

		ModeSettingsEntry copy() {
			ModeSettingsEntry copy = new ModeSettingsEntry();
			copy.mode = mode;
			copy.followGlobal = followGlobal != null ? followGlobal.clone() : new String[0];
			return copy;
		}
	}

	private int schemaVersion = CURRENT_SCHEMA_VERSION;
	private PlaySettingsLayer global = new PlaySettingsLayer();
	private ModeSettingsEntry[] modes = new ModeSettingsEntry[0];
	private SkinSettingsOverride[] skins = new SkinSettingsOverride[0];
	private CustomPresetSlot[] presets = newPresets();
	private String defaultSaveTarget = SettingTier.MODE.name();

	/** SESSION tier per {@link Mode#name()}; never serialized. */
	private transient HashMap<String, PlaySettingsLayer> session;

	public HierarchicalSettingsConfig() {
	}

	/**
	 * Mode whose legacy {@code PlayModeConfig} stores the MODE tier, mirroring {@code PlayerConfig.getPlayConfig(Mode)}
	 * (modes without their own config, e.g. {@code POPN_5K}, share BEAT_7K).
	 */
	public static Mode canonicalMode(Mode mode) {
		if (mode == null) return Mode.BEAT_7K;
		return switch (mode) {
		case BEAT_5K, BEAT_7K, BEAT_10K, BEAT_14K, POPN_9K, KEYBOARD_24K, KEYBOARD_24K_DOUBLE -> mode;
		default -> Mode.BEAT_7K;
		};
	}

	private static CustomPresetSlot[] newPresets() {
		CustomPresetSlot[] slots = new CustomPresetSlot[PRESET_COUNT];
		for (int i = 0; i < slots.length; i++) slots[i] = new CustomPresetSlot();
		return slots;
	}

	public int getSchemaVersion() { return schemaVersion; }

	public void setSchemaVersion(int schemaVersion) {
		if (schemaVersion > 0) {
			this.schemaVersion = schemaVersion;
		}
	}

	public PlaySettingsLayer getGlobal() {
		if (global == null) global = new PlaySettingsLayer();
		return global;
	}

	// ---- MODE ----------------------------------------------------------------------------------

	public boolean isModeFollowingGlobal(Mode mode, PlaySettingKey key) {
		ModeSettingsEntry e = findMode(mode);
		return e != null && e.follows(key);
	}

	/** @return {@code true} if changed. Only {@link PlaySettingKey.Scope#PLAY_CONFIG} keys can follow. */
	public boolean setModeFollowsGlobal(Mode mode, PlaySettingKey key, boolean follow) {
		if (mode == null || key == null || !key.isPlayConfigKey()) return false;
		mode = canonicalMode(mode);
		ModeSettingsEntry e = findMode(mode);
		if (e == null) {
			if (!follow) return false;
			e = new ModeSettingsEntry(mode);
			modes = append(modes(), e);
		}
		boolean changed = e.setFollows(key, follow);
		if (e.isEmpty()) modes = Arrays.stream(modes()).filter(m -> m != null && !m.isEmpty()).toArray(ModeSettingsEntry[]::new);
		return changed;
	}

	/** Keys for which {@code mode} follows GLOBAL. */
	public List<PlaySettingKey> modeFollowGlobalKeys(Mode mode) {
		List<PlaySettingKey> keys = new ArrayList<>();
		ModeSettingsEntry e = findMode(mode);
		if (e != null) {
			for (PlaySettingKey key : PlaySettingKey.values()) if (e.follows(key)) keys.add(key);
		}
		return keys;
	}

	private ModeSettingsEntry[] modes() {
		if (modes == null) modes = new ModeSettingsEntry[0];
		return modes;
	}

	private ModeSettingsEntry findMode(Mode mode) {
		if (mode == null) return null;
		final String name = canonicalMode(mode).name();
		for (ModeSettingsEntry e : modes()) {
			if (e != null && name.equals(e.mode)) return e;
		}
		return null;
	}

	// ---- SKIN ----------------------------------------------------------------------------------

	/** Override entry for (mode, skin), enabled or not; {@code null} if none. */
	public SkinSettingsOverride findSkin(Mode mode, String skinPath) {
		if (mode == null || skinPath == null) return null;
		mode = canonicalMode(mode);
		for (SkinSettingsOverride s : skins()) {
			if (s != null && s.matches(mode, skinPath)) return s;
		}
		return null;
	}

	/** Override entry that currently applies (exists and enabled); {@code null} otherwise. */
	public SkinSettingsOverride activeSkin(Mode mode, String skinPath) {
		SkinSettingsOverride s = findSkin(mode, skinPath);
		return s != null && s.isEnabled() ? s : null;
	}

	/**
	 * Returns the entry for (mode, skin), creating a <em>disabled</em> one if missing.
	 *
	 * @return the entry, or {@code null} if the key is invalid or the table is full
	 */
	public SkinSettingsOverride getOrCreateSkin(Mode mode, String skinPath) {
		SkinSettingsOverride s = findSkin(mode, skinPath);
		if (s != null) return s;
		if (mode == null || SkinSettingsOverride.normalizeSkinPath(skinPath) == null
				|| skins().length >= MAX_SKIN_OVERRIDES) {
			return null;
		}
		s = new SkinSettingsOverride(canonicalMode(mode), skinPath, false);
		skins = append(skins(), s);
		return s;
	}

	/** Explicit opt-in switch of a skin override. @return {@code true} if changed */
	public boolean setSkinOverrideEnabled(Mode mode, String skinPath, boolean enabled) {
		SkinSettingsOverride s = enabled ? getOrCreateSkin(mode, skinPath) : findSkin(mode, skinPath);
		if (s == null || s.isEnabled() == enabled) return false;
		s.setEnabled(enabled);
		return true;
	}

	/** Deletes the override entry (values included). @return {@code true} if removed */
	public boolean removeSkin(Mode mode, String skinPath) {
		SkinSettingsOverride s = findSkin(mode, skinPath);
		if (s == null) return false;
		skins = Arrays.stream(skins()).filter(x -> x != s).toArray(SkinSettingsOverride[]::new);
		return true;
	}

	public SkinSettingsOverride[] getSkins() {
		return skins().clone();
	}

	private SkinSettingsOverride[] skins() {
		if (skins == null) skins = new SkinSettingsOverride[0];
		return skins;
	}

	// ---- SESSION -------------------------------------------------------------------------------

	/** Session layer of {@code mode}, created on demand. */
	public PlaySettingsLayer session(Mode mode) {
		if (session == null) session = new HashMap<>();
		return session.computeIfAbsent(modeKey(mode), k -> new PlaySettingsLayer());
	}

	/** Session layer of {@code mode} if present; never creates one. */
	public PlaySettingsLayer sessionIfPresent(Mode mode) {
		return session == null ? null : session.get(modeKey(mode));
	}

	/** Player-wide session layer (for {@link PlaySettingKey.Scope#PLAYER} keys). */
	public PlaySettingsLayer playerSession() {
		if (session == null) session = new HashMap<>();
		return session.computeIfAbsent(PLAYER_SESSION_KEY, k -> new PlaySettingsLayer());
	}

	public PlaySettingsLayer playerSessionIfPresent() {
		return session == null ? null : session.get(PLAYER_SESSION_KEY);
	}

	/** Drops every session value of this profile. */
	public void clearSession() {
		if (session != null) session.clear();
	}

	public boolean hasSessionValues() {
		if (session == null) return false;
		for (PlaySettingsLayer l : session.values()) if (l != null && !l.isEmpty()) return true;
		return false;
	}

	private static final String PLAYER_SESSION_KEY = "*player";

	private static String modeKey(Mode mode) {
		return canonicalMode(mode).name();
	}

	// ---- PRESETS -------------------------------------------------------------------------------

	public CustomPresetSlot getPreset(int slot) {
		if (slot < 0 || slot >= PRESET_COUNT) throw new IndexOutOfBoundsException("preset slot " + slot);
		return presets()[slot];
	}

	private CustomPresetSlot[] presets() {
		if (presets == null || presets.length != PRESET_COUNT) {
			CustomPresetSlot[] slots = newPresets();
			if (presets != null) {
				for (int i = 0; i < Math.min(presets.length, PRESET_COUNT); i++) {
					if (presets[i] != null) slots[i] = presets[i];
				}
			}
			presets = slots;
		}
		for (int i = 0; i < presets.length; i++) if (presets[i] == null) presets[i] = new CustomPresetSlot();
		return presets;
	}

	// ---- save target ---------------------------------------------------------------------------

	public SettingTier getDefaultSaveTarget() {
		SettingTier tier = SettingTier.parse(defaultSaveTarget, SettingTier.MODE);
		return tier.isWritable() ? tier : SettingTier.MODE;
	}

	public void setDefaultSaveTarget(SettingTier tier) {
		defaultSaveTarget = (tier != null && tier.isWritable() ? tier : SettingTier.MODE).name();
	}

	// ---- lifecycle -----------------------------------------------------------------------------

	/** Repairs a loaded (possibly hand-edited or newer) structure in place. */
	public void validate() {
		if (schemaVersion <= 0) schemaVersion = CURRENT_SCHEMA_VERSION;
		getGlobal().validate();
		List<ModeSettingsEntry> m = new ArrayList<>();
		Set<String> seenModes = new LinkedHashSet<>();
		for (ModeSettingsEntry e : modes()) {
			if (e != null && e.validate() && !e.isEmpty() && seenModes.add(e.mode)) m.add(e);
		}
		modes = m.toArray(new ModeSettingsEntry[0]);
		List<SkinSettingsOverride> s = new ArrayList<>();
		Set<String> seenSkins = new LinkedHashSet<>();
		for (SkinSettingsOverride o : skins()) {
			if (o != null && o.validate() && seenSkins.add(o.getMode() + '\n' + o.getSkinPath())
					&& s.size() < MAX_SKIN_OVERRIDES) {
				s.add(o);
			}
		}
		skins = s.toArray(new SkinSettingsOverride[0]);
		for (CustomPresetSlot p : presets()) p.validate();
		defaultSaveTarget = getDefaultSaveTarget().name();
	}

	/** Deep copy of the persistent tiers (the SESSION tier is not copied). */
	public HierarchicalSettingsConfig copy() {
		HierarchicalSettingsConfig c = new HierarchicalSettingsConfig();
		c.schemaVersion = schemaVersion;
		c.global = getGlobal().copy();
		c.modes = Arrays.stream(modes()).filter(e -> e != null).map(ModeSettingsEntry::copy).toArray(ModeSettingsEntry[]::new);
		c.skins = Arrays.stream(skins()).filter(e -> e != null).map(SkinSettingsOverride::copy).toArray(SkinSettingsOverride[]::new);
		CustomPresetSlot[] p = presets();
		c.presets = new CustomPresetSlot[PRESET_COUNT];
		for (int i = 0; i < PRESET_COUNT; i++) c.presets[i] = p[i].copy();
		c.defaultSaveTarget = defaultSaveTarget;
		return c;
	}

	private static <T> T[] append(T[] array, T value) {
		T[] out = Arrays.copyOf(array, array.length + 1);
		out[array.length] = value;
		return out;
	}
}
