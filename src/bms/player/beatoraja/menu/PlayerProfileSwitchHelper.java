package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import bms.model.Mode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.SkinConfig;

/**
 * Atomic player-profile switch support (切玩家不得串档).
 * <p>
 * A switch is two steps so the caller can tear down per-player services between them:
 * <ol>
 * <li>{@link #prepare}: drops A's SESSION tier, flushes A to its own {@code config_player.json}, loads B fresh
 * from disk (never reusing any A object) and verifies that A and B share no mutable state. Nothing global
 * changes; on failure A stays fully active.</li>
 * <li>{@link #commit}: points {@code config_sys.json} at B ({@code playername}).</li>
 * </ol>
 * Every per-player object held elsewhere must then be rebuilt from B (see {@link #REBIND_CHECKLIST}).
 */
public final class PlayerProfileSwitchHelper {

	/**
	 * Per-player references that must be rebuilt after {@link #commit} (MainController/MusicSelector at
	 * {@code f63b326f}). Rebuilding the whole {@code MainController} (or restarting the game process) covers all.
	 */
	public static final List<String> REBIND_CHECKLIST = Collections.unmodifiableList(Arrays.asList(
			"MainController.player (L97) / getPlayerConfig()",
			"MainController.playdata = new PlayDataAccessor(config) (L199; reads config.getPlayername() at construction -> score.db, replay stores)",
			"MainController.resource = new PlayerResource(audio, config, player) (L498; PlayerResource.pconfig/scoringConfig/BMSResource)",
			"MainController.input = new BMSPlayerInputProcessor(config, player) (L482; key/controller bindings per mode)",
			"MainController.ir / reviewSync / favoriteSync (L202-256; IR login uses player.getIrconfig(), fields are final)",
			"MainController.rivals (L110; rival score caches of the player)",
			"MusicSelector.config (L61) and PrimaryScoreDataCache.config (final, L16)",
			"Loaded skins / SkinConfig of every state (player.getSkin(), rightSideSkin)",
			"Any SettingsResolver instance (bound to one PlayerConfig)"));

	/** Outcome of {@link #prepare}. */
	public record SwitchResult(boolean ok, String fromId, String toId, PlayerConfig target, List<String> problems) {
		public SwitchResult {
			problems = List.copyOf(problems);
		}
	}

	private PlayerProfileSwitchHelper() {
	}

	/**
	 * Flushes {@code current} and loads {@code targetId} fresh. Does not modify {@code config}.
	 *
	 * @param config   system config (player path, controller backend)
	 * @param current  active profile (A); its SESSION tier is discarded
	 * @param targetId profile to activate (B)
	 */
	public static SwitchResult prepare(Config config, PlayerConfig current, String targetId) {
		Objects.requireNonNull(config, "config");
		final List<String> problems = new ArrayList<>();
		final String fromId = current != null ? current.getId() : null;
		if (!PlayerConfig.isValidPlayerId(targetId)) {
			problems.add("invalid target player id: " + targetId);
			return new SwitchResult(false, fromId, targetId, null, problems);
		}
		if (!Arrays.asList(PlayerConfig.readAllPlayerID(config.getPlayerpath())).contains(targetId)) {
			problems.add("target player does not exist: " + targetId);
			return new SwitchResult(false, fromId, targetId, null, problems);
		}
		if (current != null) {
			// SESSION is per run and per profile: it must never survive into another profile or back into A.
			current.getHierarchicalSettings().clearSession();
			if (!PlayerConfig.writeWithResult(config.getPlayerpath(), current)) {
				problems.add("could not save current player " + fromId + "; switch aborted");
				return new SwitchResult(false, fromId, targetId, null, problems);
			}
		}
		PlayerConfig target = PlayerConfig.readPlayerConfig(config.getPlayerpath(), targetId, config.getControllerBackend());
		if (target == null) {
			problems.add("could not load target player " + targetId);
			return new SwitchResult(false, fromId, targetId, null, problems);
		}
		if (!targetId.equals(target.getId())) {
			problems.add("loaded profile id " + target.getId() + " != " + targetId);
		}
		if (current != null) {
			problems.addAll(verifyIsolation(current, target));
		}
		return new SwitchResult(problems.isEmpty(), fromId, targetId, problems.isEmpty() ? target : null, problems);
	}

	/** Makes {@code result.toId()} the active player in {@code config_sys.json}. */
	public static void commit(Config config, SwitchResult result) {
		Objects.requireNonNull(config, "config");
		if (result == null || !result.ok()) {
			throw new IllegalStateException("cannot commit a failed profile switch");
		}
		config.setPlayername(result.toId());
		Config.write(config);
	}

	/**
	 * Lists every mutable object shared between two profiles (empty = isolated). Checks the profile objects,
	 * every mode/2P {@link PlayConfig}, skin configs and the hierarchical settings layers.
	 */
	public static List<String> verifyIsolation(PlayerConfig a, PlayerConfig b) {
		final List<String> problems = new ArrayList<>();
		if (a == null || b == null) {
			return problems;
		}
		if (a == b) {
			problems.add("same PlayerConfig instance");
			return problems;
		}
		final Map<Object, String> owned = new IdentityHashMap<>();
		collect(a, owned);
		final Map<Object, String> other = new IdentityHashMap<>();
		collect(b, other);
		for (Map.Entry<Object, String> e : other.entrySet()) {
			String where = owned.get(e.getKey());
			if (where != null) {
				problems.add("shared " + e.getValue() + " (also " + where + ")");
			}
		}
		return problems;
	}

	private static void collect(PlayerConfig p, Map<Object, String> out) {
		put(out, p.getHierarchicalSettings(), "hierarchicalSettings");
		HierarchicalSettingsConfig h = p.getHierarchicalSettings();
		put(out, h.getGlobal(), "hierarchicalSettings.global");
		for (SkinSettingsOverride s : h.getSkins()) {
			put(out, s, "skin override " + s.getSkinPath());
			put(out, s.getValues(), "skin override values " + s.getSkinPath());
		}
		for (int i = 0; i < HierarchicalSettingsConfig.PRESET_COUNT; i++) {
			put(out, h.getPreset(i), "preset " + i);
			put(out, h.getPreset(i).getValues(), "preset values " + i);
		}
		for (Mode m : Mode.values()) {
			if (HierarchicalSettingsConfig.canonicalMode(m) != m) continue;
			PlayModeConfig mc = p.getPlayConfig(m);
			put(out, mc, "PlayModeConfig " + m);
			put(out, mc.getPlayconfig(), "PlayConfig " + m);
			put(out, mc.getBattle2PPlayconfig(), "battle2P PlayConfig " + m);
			PlaySettingsLayer s = h.sessionIfPresent(m);
			if (s != null) put(out, s, "session " + m);
		}
		SkinConfig[] skins = p.getSkin();
		if (skins != null) {
			put(out, skins, "skin array");
			for (int i = 0; i < skins.length; i++) {
				if (skins[i] != null) {
					put(out, skins[i], "SkinConfig " + i);
					put(out, skins[i].getProperties(), "SkinConfig.properties " + i);
				}
			}
		}
	}

	private static void put(Map<Object, String> out, Object o, String label) {
		if (o != null) {
			out.putIfAbsent(o, label);
		}
	}
}
