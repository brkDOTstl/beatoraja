package bms.player.beatoraja.menu;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter.OutputType;

import bms.model.Mode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.SkinConfig;
import bms.player.beatoraja.preview.PreviewGuard;

/**
 * Atomic player-profile switch support (切玩家不得串档).
 * <p>
 * A switch is two steps so failures never corrupt the active profile or discard its in-memory SESSION draft:
 * <ol>
 * <li>{@link #prepare}: validates {@code targetId}, loads B fresh from disk, verifies zero shared mutable
 * objects between A and B, and flushes A's persistent state to its own {@code config_player.json} WITHOUT
 * discarding A's in-memory SESSION draft. On any failure A and {@code config} remain untouched.</li>
 * <li>{@link #stageForNextLaunch} (for a live {@code MainController} whose final IR/score services require
 * restart) writes a cloned {@code config_sys.json} pointing at B while keeping the live process 100%
 * consistent on A and returning {@link CommitStatus#PENDING_RESTART}; or {@link #commit} /
 * {@link #commitToPath} (for offline/bootstrap callers) verifies the disk write before updating
 * {@code config.playername}.</li>
 * </ol>
 */
public final class PlayerProfileSwitchHelper {

	public static final Path DEFAULT_SYSTEM_CONFIG_PATH = Paths.get("config_sys.json");

	/**
	 * Per-player references that must be rebuilt when activating a new profile (MainController/MusicSelector).
	 * Rebuilding the whole {@code MainController} (or restarting the game process) covers all.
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

	/** Commit outcome status for live or offline player switches. */
	public enum CommitStatus {
		APPLIED_IMMEDIATELY,
		PENDING_RESTART,
		FAILED
	}

	/** Explicit commit result distinguishing immediate apply, safe pending restart, and failure. */
	public record CommitResult(CommitStatus status, String activePlayerId, String pendingPlayerId, List<String> problems) {
		public CommitResult {
			Objects.requireNonNull(status, "status");
			problems = List.copyOf(problems);
		}

		public boolean isSuccess() {
			return status == CommitStatus.APPLIED_IMMEDIATELY || status == CommitStatus.PENDING_RESTART;
		}

		public boolean isRestartRequired() {
			return status == CommitStatus.PENDING_RESTART;
		}
	}

	private PlayerProfileSwitchHelper() {
	}

	/**
	 * Validates {@code targetId}, loads B fresh, verifies isolation, and flushes {@code current} to disk
	 * without modifying {@code config} or discarding {@code current}'s in-memory SESSION draft.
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
		PlayerConfig.StrictLoadResult loaded = PlayerConfig.readPlayerConfigStrict(
				config.getPlayerpath(), targetId, config.getControllerBackend());
		if (!loaded.isOk()) {
			problems.add("could not load target player " + targetId + ": " + loaded.error());
			return new SwitchResult(false, fromId, targetId, null, problems);
		}
		PlayerConfig target = loaded.player();
		if (!targetId.equals(target.getId())) {
			problems.add("loaded profile id " + target.getId() + " != " + targetId);
			return new SwitchResult(false, fromId, targetId, null, problems);
		}
		if (current != null) {
			problems.addAll(verifyIsolation(current, target));
			if (!problems.isEmpty()) {
				return new SwitchResult(false, fromId, targetId, null, problems);
			}
			// SESSION is transient in HierarchicalSettingsConfig so writing current never persists SESSION,
			// while keeping current's in-memory SESSION draft intact if flushing or subsequent commit fails.
			if (!PlayerConfig.writeWithResult(config.getPlayerpath(), current)) {
				problems.add("could not save current player " + fromId + "; switch aborted");
				return new SwitchResult(false, fromId, targetId, null, problems);
			}
		}
		return new SwitchResult(true, fromId, targetId, target, problems);
	}

	/**
	 * Stages {@code result.toId()} into {@code configPath} for the next process launch WITHOUT mutating
	 * the live {@code config.playername} or discarding the current player's in-memory SESSION draft.
	 * Use this from a live {@code MainController} where final per-player services require a safe restart.
	 */
	public static CommitResult stageForNextLaunch(Config config, SwitchResult result, Path configPath) {
		return stageForNextLaunch(config, null, result, configPath);
	}

	/**
	 * Stages {@code result.toId()} into {@code configPath} for the next process launch while preserving
	 * any staged {@link PendingSystemConfig} restart fields and unknown JSON keys.
	 */
	public static CommitResult stageForNextLaunch(
			Config config, PendingSystemConfig pending, SwitchResult result, Path configPath) {
		Objects.requireNonNull(config, "config");
		final String activeId = config.getPlayername();
		if (result == null || !result.ok()) {
			return new CommitResult(CommitStatus.FAILED, activeId, null,
					List.of("cannot commit a failed profile switch"));
		}
		final PlayerConfig.StrictLoadResult recheck = PlayerConfig.readPlayerConfigStrict(
				config.getPlayerpath(), result.toId(), config.getControllerBackend());
		if (!recheck.isOk()) {
			return new CommitResult(CommitStatus.FAILED, activeId, null,
					List.of("target player became unreadable before commit: " + recheck.error()));
		}
		final Path targetPath = configPath != null ? configPath : DEFAULT_SYSTEM_CONFIG_PATH;
		final List<String> problems = new ArrayList<>();
		if (!writeConfigWithPlayerName(config, result.toId(), pending, targetPath, problems)) {
			return new CommitResult(CommitStatus.FAILED, activeId, null, problems);
		}
		return new CommitResult(CommitStatus.PENDING_RESTART, activeId, result.toId(), List.of());
	}

	/**
	 * Writes {@code config} with {@code nextPlayerName} atomically to {@code configPath} using a cloned
	 * copy so live {@code config} is NEVER mutated. Returns {@code false} on any write error or preview block.
	 */
	public static boolean writeConfigWithPlayerName(Config config, String nextPlayerName, Path configPath, List<String> problemsOut) {
		return writeConfigWithPlayerName(config, nextPlayerName, null, configPath, problemsOut);
	}

	/**
	 * Writes {@code config} with {@code nextPlayerName} and any staged {@link PendingSystemConfig}
	 * overrides atomically to {@code configPath} via {@link Config#writeWithResult(Path, Config)}
	 * (preserving unknown JSON keys and using {@link bms.player.beatoraja.SafeFiles}).
	 */
	public static boolean writeConfigWithPlayerName(
			Config config, String nextPlayerName, PendingSystemConfig pending, Path configPath, List<String> problemsOut) {
		if (config == null) {
			if (problemsOut != null) problemsOut.add("config must not be null");
			return false;
		}
		if (!PlayerConfig.isValidPlayerId(nextPlayerName)) {
			if (problemsOut != null) problemsOut.add("invalid player name: " + nextPlayerName);
			return false;
		}
		if (PreviewGuard.blocks("config write")) {
			if (problemsOut != null) problemsOut.add("config write blocked by preview guard");
			return false;
		}
		final Path targetPath = configPath != null ? configPath : DEFAULT_SYSTEM_CONFIG_PATH;
		try {
			final Config copy;
			if (pending != null) {
				copy = pending.buildConfigForDisk(config, nextPlayerName);
			} else {
				final Json json = new Json();
				json.setUsePrototypes(false);
				json.setOutputType(OutputType.json);
				copy = json.fromJson(Config.class, json.toJson(config));
				if (copy == null) {
					if (problemsOut != null) problemsOut.add("failed to clone system config");
					return false;
				}
				copy.setPlayername(nextPlayerName);
				copy.validate();
			}
			final String error = Config.writeWithResult(targetPath, copy);
			if (error != null) {
				if (problemsOut != null) {
					problemsOut.add("could not write system config " + targetPath + ": " + error);
				}
				return false;
			}
			return true;
		} catch (RuntimeException e) {
			if (problemsOut != null) {
				problemsOut.add("could not write system config " + targetPath + ": " + e.getMessage());
			}
			return false;
		}
	}

	/**
	 * Offline/bootstrap commit: writes {@code config_sys.json} first and updates {@code config.playername}
	 * only after the write succeeds. Throws {@link IllegalStateException} if persistence fails.
	 */
	public static void commit(Config config, SwitchResult result) {
		final CommitResult committed = commitToPath(config, result, DEFAULT_SYSTEM_CONFIG_PATH);
		if (!committed.isSuccess()) {
			throw new IllegalStateException("profile switch commit failed: " + String.join("; ", committed.problems()));
		}
	}

	/**
	 * Offline/bootstrap commit to an explicit {@code configPath}. Updates {@code config.playername}
	 * strictly after verifying the atomic write succeeded; on failure {@code config} is untouched.
	 */
	public static CommitResult commitToPath(Config config, SwitchResult result, Path configPath) {
		Objects.requireNonNull(config, "config");
		final String activeId = config.getPlayername();
		if (result == null || !result.ok()) {
			return new CommitResult(CommitStatus.FAILED, activeId, null,
					List.of("cannot commit a failed profile switch"));
		}
		final PlayerConfig.StrictLoadResult recheck = PlayerConfig.readPlayerConfigStrict(
				config.getPlayerpath(), result.toId(), config.getControllerBackend());
		if (!recheck.isOk()) {
			return new CommitResult(CommitStatus.FAILED, activeId, null,
					List.of("target player became unreadable before commit: " + recheck.error()));
		}
		final List<String> problems = new ArrayList<>();
		if (!writeConfigWithPlayerName(config, result.toId(), configPath != null ? configPath : DEFAULT_SYSTEM_CONFIG_PATH, problems)) {
			return new CommitResult(CommitStatus.FAILED, activeId, null, problems);
		}
		config.setPlayername(result.toId());
		return new CommitResult(CommitStatus.APPLIED_IMMEDIATELY, result.toId(), null, List.of());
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
