package bms.player.beatoraja.menu;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

import bms.model.Mode;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.SkinConfig;
import bms.player.beatoraja.play.CoverLiftMemory;
import bms.player.beatoraja.skin.SkinType;

/**
 * Resolves and edits the 4-tier play settings of one {@link PlayerConfig}:
 * {@code DEFAULT -> GLOBAL -> MODE -> SKIN (explicit, enabled override only) -> SESSION}; later tiers win.
 * <p>
 * Storage of each tier for {@link PlaySettingKey.Scope#PLAY_CONFIG} keys:
 * <ul>
 * <li>GLOBAL: sparse {@link HierarchicalSettingsConfig#getGlobal()}</li>
 * <li>MODE: the legacy dense {@code PlayModeConfig.playconfig} (unless the mode follows GLOBAL for the key)</li>
 * <li>SKIN: enabled {@link SkinSettingsOverride} for (mode, normalized skin path)</li>
 * <li>SESSION: transient per-mode layer</li>
 * </ul>
 * {@link PlaySettingKey.Scope#PLAYER} keys use the dense {@link PlayerConfig} field as GLOBAL and an optional
 * player-wide SESSION layer.
 * <p>
 * A profile without hierarchical data resolves bit-identically to the legacy behaviour: every PLAY_CONFIG key
 * comes from MODE, and {@link #writeBackFromPlay} only differs from the old {@code BMSPlayer.saveConfig} by skipping
 * values that did not change during the play.
 */
public final class SettingsResolver {

	/** Which tier each changed key was written to by {@link #writeBackFromPlay}. */
	public record WriteBackResult(Map<PlaySettingKey, SettingTier> written) {
		public WriteBackResult {
			written = Collections.unmodifiableMap(new EnumMap<>(written.isEmpty()
					? new EnumMap<PlaySettingKey, SettingTier>(PlaySettingKey.class) : written));
		}

		public boolean isEmpty() {
			return written.isEmpty();
		}

		public SettingTier tierOf(PlaySettingKey key) {
			return written.get(key);
		}
	}

	private record CoverLiftScope(SettingTier tier, Mode mode, String skinPath) {}

	private static final Map<PlayerConfig, Map<CoverLiftScope, CoverLiftMemory>> COVER_LIFT_MEMORIES =
			Collections.synchronizedMap(new WeakHashMap<>());

	private final PlayerConfig player;

	public SettingsResolver(PlayerConfig player) {
		this.player = Objects.requireNonNull(player, "player");
	}

	private static CoverLiftScope coverLiftScope(SettingTier tier, Mode mode, String skinPath) {
		return switch (tier) {
			case GLOBAL -> new CoverLiftScope(SettingTier.GLOBAL, null, null);
			case MODE -> new CoverLiftScope(SettingTier.MODE, HierarchicalSettingsConfig.canonicalMode(mode), null);
			case SESSION -> new CoverLiftScope(SettingTier.SESSION, HierarchicalSettingsConfig.canonicalMode(mode), null);
			case SKIN -> new CoverLiftScope(SettingTier.SKIN, HierarchicalSettingsConfig.canonicalMode(mode),
					SkinSettingsOverride.normalizeSkinPath(skinPath));
			default -> new CoverLiftScope(tier, HierarchicalSettingsConfig.canonicalMode(mode), null);
		};
	}

	private Map<CoverLiftScope, CoverLiftMemory> playerCoverLiftMap(boolean create) {
		synchronized (COVER_LIFT_MEMORIES) {
			Map<CoverLiftScope, CoverLiftMemory> map = COVER_LIFT_MEMORIES.get(player);
			if (map == null && create) {
				map = new HashMap<>();
				COVER_LIFT_MEMORIES.put(player, map);
			}
			return map;
		}
	}

	private void clearCoverLiftMemory(CoverLiftScope scope) {
		final Map<CoverLiftScope, CoverLiftMemory> map = playerCoverLiftMap(false);
		if (map != null) {
			synchronized (map) {
				map.remove(scope);
			}
		}
	}

	public PlayerConfig player() {
		return player;
	}

	private HierarchicalSettingsConfig h() {
		return player.getHierarchicalSettings();
	}

	/** Canonical skin key of the skin the profile has selected for {@code type} (1P side). */
	public static String skinPathFor(PlayerConfig player, SkinType type) {
		return skinPathFor(player, type, PlaySide.P1);
	}

	/** Canonical skin key of the skin the profile has selected for {@code type} on {@code side}. */
	public static String skinPathFor(PlayerConfig player, SkinType type, PlaySide side) {
		if (player == null || type == null) return null;
		SkinConfig sc = player.getSkinConfig(type, side != null ? side : PlaySide.P1);
		return sc != null ? SkinSettingsOverride.normalizeSkinPath(sc.getPath()) : null;
	}

	// ---- resolution ----------------------------------------------------------------------------

	/** Resolves {@code key} for (mode, skin). {@code skinPath} may be {@code null} (no skin tier). */
	public ResolvedSetting<Object> resolve(PlaySettingKey key, Mode mode, String skinPath) {
		Objects.requireNonNull(key, "key");
		final HierarchicalSettingsConfig h = h();
		final Mode m = HierarchicalSettingsConfig.canonicalMode(mode);
		Object session = null, skin = null, modeValue = null, global = null;

		if (key.isPlayConfigKey()) {
			PlaySettingsLayer s = h.sessionIfPresent(m);
			session = s != null ? s.get(key) : null;
			SkinSettingsOverride o = h.activeSkin(m, skinPath);
			skin = o != null ? o.getValues().get(key) : null;
			if (!h.isModeFollowingGlobal(m, key)) {
				modeValue = key.read(player.getPlayConfig(m).getPlayconfig());
			}
			global = h.getGlobal().get(key);
		} else {
			PlaySettingsLayer s = key.allows(SettingTier.SESSION) ? h.playerSessionIfPresent() : null;
			session = s != null ? s.get(key) : null;
			global = key.read(player);
		}

		final SettingTier source;
		final Object value;
		if (session != null) { source = SettingTier.SESSION; value = session; }
		else if (skin != null) { source = SettingTier.SKIN; value = skin; }
		else if (modeValue != null) { source = SettingTier.MODE; value = modeValue; }
		else if (global != null) { source = SettingTier.GLOBAL; value = global; }
		else { source = SettingTier.DEFAULT; value = key.normalize(key.defaultValue()); }

		return new ResolvedSetting<>(key, value, source, saveTargetFor(key, m, skinPath, source), key.applyTiming(),
				session != null, skin != null, modeValue != null, global != null);
	}

	/** Effective value of {@code key}. */
	public Object effectiveValue(PlaySettingKey key, Mode mode, String skinPath) {
		return resolve(key, mode, skinPath).effectiveValue();
	}

	/**
	 * Tier a change originating from play/menu adjustment is written to. The tier that provides the value wins
	 * (SESSION/SKIN/MODE/GLOBAL); a DEFAULT value goes to GLOBAL when the mode follows GLOBAL, otherwise MODE.
	 * {@link HierarchicalSettingsConfig#getDefaultSaveTarget()} may then redirect MODE/GLOBAL writes to SESSION
	 * ("this run only") or to an existing enabled skin override.
	 */
	private SettingTier saveTargetFor(PlaySettingKey key, Mode mode, String skinPath, SettingTier source) {
		final HierarchicalSettingsConfig h = h();
		SettingTier target = source;
		if (target == SettingTier.DEFAULT) {
			target = !key.isPlayConfigKey() || h.isModeFollowingGlobal(mode, key) ? SettingTier.GLOBAL : SettingTier.MODE;
		}
		if (target == SettingTier.MODE || target == SettingTier.GLOBAL) {
			SettingTier pref = h.getDefaultSaveTarget();
			if (pref == SettingTier.SESSION && key.allows(SettingTier.SESSION)) {
				target = SettingTier.SESSION;
			} else if (pref == SettingTier.SKIN && key.allows(SettingTier.SKIN) && h.activeSkin(mode, skinPath) != null) {
				target = SettingTier.SKIN;
			}
		}
		if (!key.allows(target)) {
			target = key.isPlayConfigKey() ? SettingTier.MODE : SettingTier.GLOBAL;
		}
		return target;
	}

	/**
	 * Effective {@link PlayConfig} for a play: a clone of the mode's legacy {@code PlayConfig} with every
	 * tier applied. Never aliases profile objects, so the caller may mutate it freely.
	 */
	public PlayConfig resolvePlayConfig(Mode mode, String skinPath) {
		final Mode m = HierarchicalSettingsConfig.canonicalMode(mode);
		PlayConfig pc = player.getPlayConfig(m).getPlayconfig().clone();
		applyToPlayConfig(pc, m, skinPath);
		return pc;
	}

	/** Writes every effective PLAY_CONFIG value into {@code target}. */
	public void applyToPlayConfig(PlayConfig target, Mode mode, String skinPath) {
		for (PlaySettingKey key : PlaySettingKey.values()) {
			if (key.isPlayConfigKey()) applyKeyToPlayConfig(target, key, mode, skinPath);
		}
	}

	/**
	 * Writes the effective value of one key into {@code target} (e.g. a live lane renderer config after a
	 * menu change) without touching any other in-play adjustment.
	 */
	public void applyKeyToPlayConfig(PlayConfig target, PlaySettingKey key, Mode mode, String skinPath) {
		if (target == null || key == null || !key.isPlayConfigKey()) return;
		key.write(target, effectiveValue(key, mode, skinPath));
	}

	// ---- explicit edits ------------------------------------------------------------------------

	/**
	 * Stores {@code value} explicitly at {@code tier}. Writing SKIN creates (but does not enable) the override
	 * entry when missing; writing MODE makes the mode stop following GLOBAL for the key.
	 *
	 * @return {@code true} if anything changed
	 * @throws IllegalArgumentException if the key cannot be stored at {@code tier}
	 */
	public boolean set(PlaySettingKey key, Object value, SettingTier tier, Mode mode, String skinPath) {
		final boolean changed = setInternal(key, value, tier, mode, skinPath);
		if (key == PlaySettingKey.LIFT || key == PlaySettingKey.LANECOVER) {
			clearCoverLiftMemory(coverLiftScope(tier, mode, skinPath));
		}
		return changed;
	}

	private boolean setInternal(PlaySettingKey key, Object value, SettingTier tier, Mode mode, String skinPath) {
		Objects.requireNonNull(key, "key");
		if (!key.allows(tier)) {
			throw new IllegalArgumentException(key + " cannot be stored at " + tier);
		}
		final Object v = key.normalize(value);
		if (v == null) return false;
		final HierarchicalSettingsConfig h = h();
		final Mode m = HierarchicalSettingsConfig.canonicalMode(mode);
		switch (tier) {
		case SESSION:
			return (key.isPlayConfigKey() ? h.session(m) : h.playerSession()).set(key, v);
		case SKIN: {
			SkinSettingsOverride o = h.getOrCreateSkin(m, skinPath);
			if (o == null) throw new IllegalArgumentException("invalid or full skin override key: " + skinPath);
			return o.getValues().set(key, v);
		}
		case MODE: {
			PlayConfig pc = player.getPlayConfig(m).getPlayconfig();
			boolean changed = !key.sameValue(key.read(pc), v);
			key.write(pc, v);
			return h.setModeFollowsGlobal(m, key, false) | changed;
		}
		case GLOBAL:
			if (key.isPlayConfigKey()) {
				boolean changed = h.getGlobal().set(key, v);
				materializeModesFollowingGlobal(key);
				return changed;
			} else {
				Object before = key.read(player);
				key.write(player, v);
				return !key.sameValue(before, key.read(player));
			}
		default:
			throw new IllegalArgumentException("not writable: " + tier);
		}
	}

	/**
	 * Apply an interactive edit. SUDDEN+ and LIFT use full-track units and belong to the
	 * same edit target. Bulk loads and preset restoration already contain the final pair.
	 */
	public boolean adjust(PlaySettingKey key, Object value, SettingTier tier, Mode mode, String skinPath) {
		if (key != PlaySettingKey.LIFT && key != PlaySettingKey.LANECOVER) {
			return set(key, value, tier, mode, skinPath);
		}
		Object normalized = key.normalize(value);
		if (normalized == null) return false;
		float amount = (Float) normalized;
		Mode m = HierarchicalSettingsConfig.canonicalMode(mode);
		boolean enableLift = Boolean.TRUE.equals(valueAt(PlaySettingKey.ENABLE_LIFT, tier, m, skinPath));
		boolean enableCover = Boolean.TRUE.equals(valueAt(PlaySettingKey.ENABLE_LANECOVER, tier, m, skinPath));
		CoverLiftScope scope = coverLiftScope(tier, m, skinPath);
		Map<CoverLiftScope, CoverLiftMemory> map = playerCoverLiftMap(true);
		if (key == PlaySettingKey.LANECOVER) {
			float prevCover = (Float) valueAt(PlaySettingKey.LANECOVER, tier, m, skinPath);
			float lift = (Float) valueAt(PlaySettingKey.LIFT, tier, m, skinPath);
			float clamped = (enableLift && enableCover) ? Math.min(1f - lift, amount) : amount;
			synchronized (map) {
				CoverLiftMemory mem = map.computeIfAbsent(scope, k -> new CoverLiftMemory());
				mem.onCoverEdit(prevCover, clamped);
			}
			return setInternal(key, clamped, tier, m, skinPath);
		}
		float lift = (Float) valueAt(PlaySettingKey.LIFT, tier, m, skinPath);
		float cover = (Float) valueAt(PlaySettingKey.LANECOVER, tier, m, skinPath);
		if (!setInternal(key, amount, tier, m, skinPath)) return false;
		final float nextCover;
		synchronized (map) {
			CoverLiftMemory mem = map.computeIfAbsent(scope, k -> new CoverLiftMemory());
			nextCover = mem.applyLift(cover, lift, amount, enableLift, enableCover);
		}
		if (enableLift && enableCover && !PlaySettingKey.LANECOVER.sameValue(cover, nextCover)) {
			setInternal(PlaySettingKey.LANECOVER, nextCover, tier, m, skinPath);
		}
		return true;
	}

	// Never derive a parent setting from a lower-level override or a one-song trial.
	private Object valueAt(PlaySettingKey key, SettingTier tier, Mode mode, String path) {
		if (tier == SettingTier.SESSION) return effectiveValue(key, mode, path);
		if (tier == SettingTier.SKIN) {
			var override = h().activeSkin(mode, path);
			Object value = override != null ? override.getValues().get(key) : null;
			if (value != null) return value;
		}
		if (tier != SettingTier.GLOBAL && !h().isModeFollowingGlobal(mode, key)) {
			return key.read(player.getPlayConfig(mode).getPlayconfig());
		}
		Object global = h().getGlobal().get(key);
		return global != null ? global : key.defaultValue();
	}

	/** Undo temporary edits for this mode and for the current player. */
	public boolean undoSession(Mode mode) {
		final HierarchicalSettingsConfig h = h();
		boolean changed = false;
		PlaySettingsLayer s = h.sessionIfPresent(mode);
		if (s != null && !s.isEmpty()) { s.clear(); changed = true; }
		PlaySettingsLayer p = h.playerSessionIfPresent();
		if (p != null && !p.isEmpty()) { p.clear(); changed = true; }
		clearCoverLiftMemory(coverLiftScope(SettingTier.SESSION, mode, null));
		return changed;
	}

	/** Undo Session (撤销本次) for one key. */
	public boolean undoSession(PlaySettingKey key, Mode mode) {
		PlaySettingsLayer s = key.isPlayConfigKey() ? h().sessionIfPresent(mode) : h().playerSessionIfPresent();
		boolean changed = s != null && s.remove(key);
		if (key == PlaySettingKey.LIFT || key == PlaySettingKey.LANECOVER) {
			clearCoverLiftMemory(coverLiftScope(SettingTier.SESSION, mode, null));
		}
		return changed;
	}

	/**
	 * Reset to Inherit (恢复跟随): removes the explicit value at {@code tier} so the value comes from the
	 * parent tier. MODE starts following GLOBAL. GLOBAL values of PLAYER keys (dense legacy fields) inherit
	 * the built-in default.
	 *
	 * @return {@code true} if anything changed
	 */
	public boolean resetToInherit(PlaySettingKey key, SettingTier tier, Mode mode, String skinPath) {
		Objects.requireNonNull(key, "key");
		if (!key.allows(tier)) return false;
		final HierarchicalSettingsConfig h = h();
		final Mode m = HierarchicalSettingsConfig.canonicalMode(mode);
		if (key == PlaySettingKey.LIFT || key == PlaySettingKey.LANECOVER) {
			clearCoverLiftMemory(coverLiftScope(tier, m, skinPath));
		}
		switch (tier) {
		case SESSION:
			return undoSession(key, m);
		case SKIN: {
			SkinSettingsOverride o = h.findSkin(m, skinPath);
			return o != null && o.getValues().remove(key);
		}
		case MODE: {
			boolean changed = h.setModeFollowsGlobal(m, key, true);
			materializeModesFollowingGlobal(key);
			return changed;
		}
		case GLOBAL:
			if (key.isPlayConfigKey()) {
				boolean changed = h.getGlobal().remove(key);
				materializeModesFollowingGlobal(key);
				return changed;
			} else {
				boolean changed = !key.sameValue(key.read(player), key.defaultValue());
				key.write(player, key.defaultValue());
				return changed;
			}
		default:
			return false;
		}
	}

	/**
	 * Reset to Default (恢复默认) for the key's current {@link ResolvedSetting#saveTarget()} tier.
	 * <p>
	 * Unlike the old behaviour, this NEVER clears a skin override only to overwrite parent MODE/GLOBAL
	 * tiers or affect sibling skins, and NEVER deletes disabled skin overrides.
	 *
	 * @return tier the built-in default was written to
	 */
	public SettingTier resetToDefault(PlaySettingKey key, Mode mode, String skinPath) {
		Objects.requireNonNull(key, "key");
		final Mode m = HierarchicalSettingsConfig.canonicalMode(mode);
		final SettingTier target = resolve(key, m, skinPath).saveTarget();
		return resetToDefault(key, target, m, skinPath);
	}

	/**
	 * Reset to Default (恢复默认) strictly on {@code targetTier}.
	 * <p>
	 * Only writes {@code key.defaultValue()} to {@code targetTier} (clearing transient SESSION when
	 * resetting a persistent tier so the reset takes effect immediately). Parent tiers, sibling skins,
	 * and disabled skin overrides are NEVER modified or deleted.
	 *
	 * @return {@code targetTier}
	 * @throws IllegalArgumentException if {@code targetTier} is null, {@link SettingTier#DEFAULT}, or not writable for {@code key}
	 */
	public SettingTier resetToDefault(PlaySettingKey key, SettingTier targetTier, Mode mode, String skinPath) {
		Objects.requireNonNull(key, "key");
		if (targetTier == null || targetTier == SettingTier.DEFAULT || !key.allows(targetTier)) {
			throw new IllegalArgumentException(key + " cannot reset to default at " + targetTier);
		}
		final Mode m = HierarchicalSettingsConfig.canonicalMode(mode);
		if (targetTier != SettingTier.SESSION) {
			undoSession(key, m);
		}
		set(key, key.defaultValue(), targetTier, m, skinPath);
		return targetTier;
	}

	// ---- presets -------------------------------------------------------------------------------

	/** Saves the effective PLAY_CONFIG values of (mode, skin) into preset {@code slot}. */
	public void savePreset(int slot, String name, Mode mode, String skinPath) {
		PlaySettingsLayer layer = new PlaySettingsLayer();
		for (PlaySettingKey key : PlaySettingKey.values()) {
			if (key.isPlayConfigKey()) layer.set(key, effectiveValue(key, mode, skinPath));
		}
		CustomPresetSlot p = h().getPreset(slot);
		p.setName(name);
		p.setValues(layer);
	}

	/**
	 * Applies preset {@code slot} by storing each of its values at {@code tier}.
	 *
	 * @return {@code false} if the slot is empty
	 */
	public boolean applyPreset(int slot, SettingTier tier, Mode mode, String skinPath) {
		CustomPresetSlot p = h().getPreset(slot);
		if (p.isEmpty()) return false;
		for (PlaySettingKey key : p.getValues().keys()) {
			if (key.allows(tier)) set(key, p.getValues().get(key), tier, mode, skinPath);
		}
		clearCoverLiftMemory(coverLiftScope(tier, mode, skinPath));
		return true;
	}

	public void clearPreset(int slot) {
		h().getPreset(slot).clear();
	}

	// ---- play write-back -----------------------------------------------------------------------

	/**
	 * Target-aware replacement for the body of {@code BMSPlayer.saveConfig(0)}.
	 * <p>
	 * For each {@link PlaySettingKey#PLAY_WRITABLE} key whose value changed between {@code start} (the
	 * effective config the play started with, see {@link #resolvePlayConfig}) and {@code end} (the lane
	 * renderer's live config), the new value is written to that key's {@link ResolvedSetting#saveTarget()}.
	 * Unchanged keys are never written, so SESSION/SKIN-provided values can no longer clobber MODE/GLOBAL.
	 * As before, HISPEED is replaced by DURATION while HI-SPEED fix is active (hispeed is derived then).
	 * Callers keep the existing {@code NO_SPEED} course-constraint early return.
	 */
	public WriteBackResult writeBackFromPlay(Mode mode, String skinPath, PlayConfig start, PlayConfig end) {
		Objects.requireNonNull(start, "start");
		Objects.requireNonNull(end, "end");
		final Mode m = HierarchicalSettingsConfig.canonicalMode(mode);
		final boolean fixed = end.getFixhispeed() != PlayConfig.FIX_HISPEED_OFF;
		final EnumMap<PlaySettingKey, SettingTier> written = new EnumMap<>(PlaySettingKey.class);
		for (PlaySettingKey key : PlaySettingKey.PLAY_WRITABLE) {
			if (key == PlaySettingKey.HISPEED && fixed) continue;
			if (key == PlaySettingKey.DURATION && !fixed) continue;
			Object before = key.read(start);
			Object after = key.read(end);
			if (key.sameValue(before, after)) continue;
			SettingTier target = resolve(key, m, skinPath).saveTarget();
			set(key, after, target, m, skinPath);
			written.put(key, target);
		}
		return new WriteBackResult(written);
	}

	/**
	 * Diff-only write-back for a single legacy {@code PlayConfig} target (e.g. the BATTLE 2P
	 * {@code battle2PPlayconfig}). Writes the PLAY_WRITABLE values that changed between {@code start} and
	 * {@code end} into {@code target}; nothing else is touched.
	 *
	 * @return number of keys written
	 */
	public static int writeBackChanged(PlayConfig target, PlayConfig start, PlayConfig end) {
		Objects.requireNonNull(target, "target");
		final boolean fixed = end.getFixhispeed() != PlayConfig.FIX_HISPEED_OFF;
		int n = 0;
		for (PlaySettingKey key : PlaySettingKey.PLAY_WRITABLE) {
			if (key == PlaySettingKey.HISPEED && fixed) continue;
			if (key == PlaySettingKey.DURATION && !fixed) continue;
			Object after = key.read(end);
			if (key.sameValue(key.read(start), after)) continue;
			key.write(target, after);
			n++;
		}
		return n;
	}

	/**
	 * Replay "HS option reproduction" without persisting: puts the replay's play-writable values into the
	 * SESSION layer of {@code mode} instead of replacing the profile's {@code PlayConfig}
	 * (legacy {@code BMSPlayer.create()} line {@code config.getPlayConfig(mode).setPlayconfig(HSReplay.config)}).
	 * Undo with {@link #undoSession(Mode)}.
	 */
	public void applyReplaySession(Mode mode, PlayConfig replayConfig) {
		if (replayConfig == null) return;
		final Mode m = HierarchicalSettingsConfig.canonicalMode(mode);
		PlaySettingsLayer s = h().session(m);
		for (PlaySettingKey key : PlaySettingKey.values()) {
			if (key.isPlayConfigKey()) s.set(key, key.read(replayConfig));
		}
		clearCoverLiftMemory(coverLiftScope(SettingTier.SESSION, m, null));
	}

	// ---- legacy coherence ----------------------------------------------------------------------

	/**
	 * Keeps the legacy dense {@code PlayConfig} of every mode that follows GLOBAL equal to the inherited value,
	 * so code, skins and older builds that read {@code PlayModeConfig.playconfig} directly see the effective
	 * mode value. Called from {@code PlayerConfig.validate()}.
	 */
	public void materializeModesFollowingGlobal() {
		for (PlaySettingKey key : PlaySettingKey.values()) {
			if (key.isPlayConfigKey()) materializeModesFollowingGlobal(key);
		}
	}

	/** Upgrade each stored ratio in its own scope. Do not create overrides when a value is inherited. */
	public void migrateRelativeCoverLayers() {
		if (h().getSchemaVersion() != 1) return;
		normalizeLayerCover(h().getGlobal(), null);
		for (SkinSettingsOverride skin : h().getSkins()) {
			normalizeLayerCover(skin.getValues(), Mode.valueOf(skin.getMode()));
		}
		for (int i = 0; i < HierarchicalSettingsConfig.PRESET_COUNT; i++) {
			normalizeLayerCover(h().getPreset(i).getValues(), null);
		}
	}

	private void normalizeLayerCover(PlaySettingsLayer layer, Mode mode) {
		Object raw = layer.get(PlaySettingKey.LANECOVER);
		if (!(raw instanceof Float cover)) return;
		if (!Boolean.TRUE.equals(legacyLayerValue(layer, PlaySettingKey.ENABLE_LIFT, mode))
				|| !Boolean.TRUE.equals(legacyLayerValue(layer, PlaySettingKey.ENABLE_LANECOVER, mode))) return;
		float lift = (Float) legacyLayerValue(layer, PlaySettingKey.LIFT, mode);
		layer.set(PlaySettingKey.LANECOVER, cover * (1f - lift));
	}

	private Object legacyLayerValue(PlaySettingsLayer layer, PlaySettingKey key, Mode mode) {
		Object value = layer.get(key);
		if (value != null) return value;
		return mode == null ? key.defaultValue() : valueAt(key, SettingTier.MODE, mode, null);
	}

	private void materializeModesFollowingGlobal(PlaySettingKey key) {
		final HierarchicalSettingsConfig h = h();
		Object inherited = h.getGlobal().get(key);
		if (inherited == null) inherited = key.defaultValue();
		for (Mode m : Mode.values()) {
			if (HierarchicalSettingsConfig.canonicalMode(m) == m && h.isModeFollowingGlobal(m, key)) {
				key.write(player.getPlayConfig(m).getPlayconfig(), inherited);
			}
		}
	}
}
