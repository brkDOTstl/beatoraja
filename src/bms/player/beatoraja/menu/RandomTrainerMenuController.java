package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import bms.model.BMSModel;
import bms.model.Mode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.CourseData.CourseDataConstraint;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayDataAccessor;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.pattern.FixedLaneShuffleModifier;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import bms.player.beatoraja.pattern.RandomTrainerConfig.ArrangementMode;
import bms.player.beatoraja.pattern.RandomTrainerConfig.ExtractedPermutation;
import bms.player.beatoraja.pattern.RandomTrainerConfig.ManualIrPolicy;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlayProvenance;
import bms.player.beatoraja.play.SecondaryScoringRule;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.GradeBar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.song.SongData;

/**
 * Pure-Java, headless-testable controller for the native In-Game Random Trainer &amp; Practice
 * Training menu ({@code 随机与训练}).
 *
 * <p>Strictly writes only {@code config_player.json} via
 * {@link PlayerConfig#writeWithResult(String, PlayerConfig)}, rolls back in-memory state on disk
 * write failure, honors {@link PreviewGuard} before any in-memory mutation, and never touches
 * {@code config_sys.json}.
 */
public final class RandomTrainerMenuController {

	public static final int[] JUDGE_RANK_PRESETS = { -1, 25, 50, 75, 100, 125 };
	private static final int SPEED_STEP = 5;
	private static final int REPLAY_SLOT_COUNT = 4;

	public enum RowId {
		SIDE_SWITCH,
		ARRANGEMENT_MODE,
		INCLUDE_SCRATCH,
		PRESET_IDENTITY,
		PRESET_MIRROR,
		PRESET_SHIFT_LEFT,
		PRESET_SHIFT_RIGHT,
		PRESET_RANDOM,
		PRESET_FROM_REPLAY,
		SAME_COLOR,
		MAX_ORIGINAL_POSITIONS,
		CLEAR_LOCKS,
		TRAINING_SPEED,
		TRAINING_JUDGE_RANK,
		MANUAL_IR_POLICY,
		CONSTRAINED_IR_POLICY,
		CONSTRAINED_AS_TRAINING,
		RESET_SIDE,
		RESET_TRAINING,
		RESET_ALL
	}

	public record NavRow(RowId id, String label, String value, String hint, boolean enabled, boolean steppable) {
	}

	private final MainController main;
	private final LongSupplier seedSupplier;

	private int activeSide = 0;
	private int selectedSwapSlot = -1;
	private Mode swapSelectionMode;
	private int swapSelectionSide = -1;
	private long previewSeed;
	private String statusMessage = "";
	private boolean statusError;
	private boolean dirty = true;

	public RandomTrainerMenuController(MainController main) {
		this(main, System::nanoTime);
	}

	RandomTrainerMenuController(MainController main, LongSupplier seedSupplier) {
		this.main = Objects.requireNonNull(main, "main");
		this.seedSupplier = seedSupplier != null ? seedSupplier : System::nanoTime;
		this.previewSeed = this.seedSupplier.getAsLong();
	}

	// ---- Lifecycle & Status --------------------------------------------------------------------

	public void onOpened() {
		clearSwapSelectionInternal();
		previewSeed = seedSupplier.getAsLong();
		clearStatus();
		dirty = true;
	}

	public boolean consumeDirty() {
		final boolean wasDirty = dirty;
		dirty = false;
		return wasDirty;
	}

	public void markDirty() {
		dirty = true;
	}

	public String getStatusMessage() {
		return statusMessage;
	}

	public boolean isStatusError() {
		return statusError;
	}

	public void clearStatus() {
		statusMessage = "";
		statusError = false;
	}

	public RandomTrainerConfig getConfig() {
		final PlayerConfig player = main.getPlayerConfig();
		return player != null ? player.getRandomTrainer() : new RandomTrainerConfig();
	}

	// ---- Active Mode & SP/DP Side Synchronization ----------------------------------------------

	static Mode safePlayMode(BMSPlayer play) {
		if (play == null) {
			return null;
		}
		try {
			return play.getMode();
		} catch (NullPointerException ignored) {
			return null;
		}
	}

	public Mode getActiveMode() {
		final MainState current = main.getCurrentState();
		final PlayerResource resource = main.getPlayerResource();
		if (current instanceof BMSPlayer play) {
			final Mode playMode = safePlayMode(play);
			if (playMode != null) {
				return playMode;
			}
		} else if (current instanceof MusicSelector selector) {
			final Mode selectorMode = resolveSelectorMode(selector, resource);
			if (selectorMode != null) {
				return selectorMode;
			}
		}
		if (resource != null) {
			if (resource.getBMSModel() != null && resource.getBMSModel().getMode() != null) {
				return resource.getBMSModel().getMode();
			}
			if (resource.getSongdata() != null) {
				final Mode resourceSongMode = resolveSongDataMode(resource.getSongdata(), resource);
				if (resourceSongMode != null) {
					return resourceSongMode;
				}
			}
		}
		return Mode.BEAT_7K;
	}

	static Mode resolveSelectorMode(MusicSelector selector, PlayerResource resource) {
		final Bar selected = safeSelectedBar(selector);
		if (selected instanceof SongBar sb && sb.getSongData() != null) {
			return resolveSongDataMode(sb.getSongData(), resource);
		}
		if (selected instanceof GradeBar gb && gb.getSongDatas() != null) {
			for (SongData song : gb.getSongDatas()) {
				if (song != null) {
					final Mode courseSongMode = resolveSongDataMode(song, resource);
					if (courseSongMode != null) {
						return courseSongMode;
					}
				}
			}
		}
		return null;
	}

	static Mode resolveSongDataMode(SongData song, PlayerResource resource) {
		if (song == null) {
			return null;
		}
		final BMSModel songModel = song.getBMSModel();
		if (songModel != null && songModel.getMode() != null) {
			return songModel.getMode();
		}
		if (resource != null && resource.getBMSModel() != null && resource.getBMSModel().getMode() != null
				&& isSameChart(song, resource.getSongdata(), resource.getBMSModel())) {
			return resource.getBMSModel().getMode();
		}
		return modeFromId(song.getMode());
	}

	static Mode modeFromId(int modeId) {
		if (modeId <= 0) {
			return null;
		}
		if (modeId == Mode.POPN_9K.id) {
			return Mode.POPN_9K;
		}
		for (Mode m : Mode.values()) {
			if (m.id == modeId) {
				return m;
			}
		}
		return null;
	}

	private static boolean isSameChart(SongData song, SongData resourceSong, BMSModel resourceModel) {
		if (song == null || resourceModel == null) {
			return false;
		}
		final String songSha = nonEmpty(song.getSha256());
		if (songSha != null) {
			final String modelSha = nonEmpty(resourceModel.getSHA256());
			if (modelSha != null) {
				return songSha.equalsIgnoreCase(modelSha);
			}
			final String resSha = resourceSong != null ? nonEmpty(resourceSong.getSha256()) : null;
			if (resSha != null) {
				return songSha.equalsIgnoreCase(resSha);
			}
		}
		final String songMd5 = nonEmpty(song.getMd5());
		if (songMd5 != null) {
			final String modelMd5 = nonEmpty(resourceModel.getMD5());
			if (modelMd5 != null) {
				return songMd5.equalsIgnoreCase(modelMd5);
			}
			final String resMd5 = resourceSong != null ? nonEmpty(resourceSong.getMd5()) : null;
			if (resMd5 != null) {
				return songMd5.equalsIgnoreCase(resMd5);
			}
		}
		final String songPath = nonEmpty(song.getPath());
		if (songPath != null) {
			final String modelPath = nonEmpty(resourceModel.getPath());
			if (modelPath != null) {
				return samePath(songPath, modelPath);
			}
			final String resPath = resourceSong != null ? nonEmpty(resourceSong.getPath()) : null;
			if (resPath != null) {
				return samePath(songPath, resPath);
			}
		}
		return false;
	}

	private static String nonEmpty(String value) {
		return value != null && !value.isEmpty() ? value : null;
	}

	private static boolean samePath(String a, String b) {
		return a.equalsIgnoreCase(b)
				|| a.replace('\\', '/').equalsIgnoreCase(b.replace('\\', '/'));
	}

	public boolean isDoublePlayMode() {
		return getActiveMode().player == 2;
	}

	public int getActiveSide() {
		return isDoublePlayMode() ? (activeSide == 1 ? 1 : 0) : 0;
	}

	public PlaySide getActivePhysicalSide() {
		final Mode mode = getActiveMode();
		if (!PlaySide.supports(mode)) {
			return getActiveSide() == 1 ? PlaySide.P2 : PlaySide.P1;
		}
		if (main.getCurrentState() instanceof MusicSelector selector) {
			final PlaySide selected = selector.getSelectedPlaySide();
			return selected != null ? selected : PlaySide.P1;
		}
		final PlayerResource resource = main.getPlayerResource();
		if (resource != null && resource.getPlaySide() != null) {
			return resource.getPlaySide();
		}
		return PlaySide.P1;
	}

	public int getVisualDeckSide() {
		if (isDoublePlayMode()) {
			return getActiveSide();
		}
		return getActivePhysicalSide() == PlaySide.P2 ? 1 : 0;
	}

	private int visualDeckSideForLogicalSide(int logicalSide) {
		return isDoublePlayMode() ? logicalSide : (getActivePhysicalSide() == PlaySide.P2 ? 1 : 0);
	}

	static int[] buildPhysicalSlotOrder(Mode mode, int visualSide, boolean includeScratch, int laneCount) {
		if (laneCount <= 0) {
			return new int[0];
		}
		final int[] order = new int[laneCount];
		if (includeScratch && visualSide == 0) {
			if (mode == Mode.BEAT_5K || mode == Mode.BEAT_7K
					|| mode == Mode.BEAT_10K || mode == Mode.BEAT_14K) {
				final int playable = (mode == Mode.BEAT_5K || mode == Mode.BEAT_10K) ? 5 : 7;
				if (laneCount > playable) {
					order[0] = playable;
					for (int i = 0; i < playable; i++) {
						order[i + 1] = i;
					}
					for (int i = playable + 1; i < laneCount; i++) {
						order[i] = i;
					}
					return order;
				}
			} else if ((mode == Mode.KEYBOARD_24K || mode == Mode.KEYBOARD_24K_DOUBLE)
					&& laneCount >= 26) {
				order[0] = 24;
				order[1] = 25;
				for (int i = 0; i < 24; i++) {
					order[i + 2] = i;
				}
				for (int i = 26; i < laneCount; i++) {
					order[i] = i;
				}
				return order;
			}
		}
		for (int i = 0; i < laneCount; i++) {
			order[i] = i;
		}
		return order;
	}

	public String getVisualSideLabel() {
		if (isDoublePlayMode()) {
			return sideLabel(getActiveSide());
		}
		if (PlaySide.supports(getActiveMode())) {
			return getActivePhysicalSide().label();
		}
		return "1P";
	}

	public void setActiveSide(int side) {
		if (!isDoublePlayMode()) {
			activeSide = 0;
		} else {
			activeSide = side == 1 ? 1 : 0;
		}
		clearSwapSelectionInternal();
		dirty = true;
	}

	public void toggleActiveSide() {
		if (!isDoublePlayMode()) {
			if (selectedSwapSlot >= 0) {
				clearSwapSelectionInternal();
				dirty = true;
			}
			return;
		}
		setActiveSide(getActiveSide() == 0 ? 1 : 0);
	}

	public int getLaneCount(int side) {
		return FixedLaneShuffleModifier.expectedKeyCount(
				getActiveMode(), side, getConfig().isIncludeScratch());
	}

	public int getActiveLaneCount() {
		return getLaneCount(getActiveSide());
	}

	public int[] getKeyColorGroups(int side) {
		return RandomTrainerConfig.keyColorGroups(
				getActiveMode(), normalizeSide(side), getConfig().isIncludeScratch());
	}

	public String getLaneLabel(int side, int laneIndex) {
		final Mode mode = getActiveMode();
		final int s = normalizeSide(side);
		if (s >= mode.player || laneIndex < 0) {
			return String.valueOf(laneIndex + 1);
		}
		final boolean includeScratch = getConfig().isIncludeScratch();
		final int keysPerSide = mode.key / mode.player;
		final int startKey = keysPerSide * s;
		int outIdx = 0;
		int playableNum = 0;
		int scratchNum = 0;
		for (int i = startKey; i < startKey + keysPerSide; i++) {
			final boolean isScratch = mode.isScratchKey(i);
			if (isScratch && !includeScratch) {
				continue;
			}
			if (isScratch) {
				scratchNum++;
			} else {
				playableNum++;
			}
			if (outIdx == laneIndex) {
				if (isScratch) {
					return (mode == Mode.KEYBOARD_24K || mode == Mode.KEYBOARD_24K_DOUBLE)
							? (scratchNum == 1 ? "WU" : "WD")
							: "SC";
				}
				return String.valueOf(playableNum);
			}
			outIdx++;
		}
		return String.valueOf(laneIndex + 1);
	}

	// ---- 1P/2P Explicit Side Mode Isolation & Reset --------------------------------------------

	public ArrangementMode getArrangementMode(int side) {
		return getConfig().getArrangementMode(normalizeSide(side));
	}

	public boolean setArrangementMode(int side, ArrangementMode mode) {
		final int s = normalizeSide(side);
		final ArrangementMode target = mode != null ? mode : ArrangementMode.OFF;
		final int expectedLen = getLaneCount(s);
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setArrangementMode(s, target);
			if (target != ArrangementMode.CONSTRAINED_RANDOM) {
				rtc.setGroupColor(s, false);
				rtc.setLockRandom(s, false);
				rtc.setPendingManualOnce(s, false);
			}
			if (target == ArrangementMode.MANUAL_FIXED && expectedLen > 0) {
				final int[] existing = rtc.getFixedLanes(s);
				if (!FixedLaneShuffleModifier.isValidPermutation(existing, expectedLen)) {
					rtc.setFixedLanes(s, identityPermutation(expectedLen));
				}
			}
		}, sideLabel(s) + " 排列模式: " + formatArrangementMode(target));
	}

	public boolean cycleArrangementMode(int side, int delta) {
		final int s = normalizeSide(side);
		final ArrangementMode[] values = ArrangementMode.values();
		final ArrangementMode current = getArrangementMode(s);
		final int nextIdx = Math.floorMod(current.ordinal() + (delta >= 0 ? 1 : -1), values.length);
		return setArrangementMode(s, values[nextIdx]);
	}

	public boolean resetSide(int side) {
		final int s = normalizeSide(side);
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setArrangementMode(s, ArrangementMode.OFF);
			rtc.setFixedLanes(s, null);
			rtc.setSameColor(s, false);
			rtc.setGroupColor(s, false);
			rtc.setLockRandom(s, false);
			rtc.setPendingManualOnce(s, false);
			rtc.setLockedPositions(s, null);
		}, "已重置 " + sideLabel(s) + " 排列设置");
	}

	public boolean resetTraining() {
		return mutateAndPersist(rtc -> {
			rtc.setTrainingSpeedPercent(RandomTrainerConfig.SPEED_DEFAULT);
			rtc.setTrainingJudgeRank(-1);
			rtc.setConstrainedAsTraining(null);
		}, "已重置训练变速、判定与条件随机训练模式");
	}

	public boolean resetAll() {
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			rtc.setArrangementMode(ArrangementMode.OFF);
			rtc.setArrangementMode1P(ArrangementMode.OFF);
			rtc.setArrangementMode2P(ArrangementMode.OFF);
			rtc.setFixedLanes1P(null);
			rtc.setFixedLanes2P(null);
			rtc.setIncludeScratch(false);
			rtc.setSameColor1P(false);
			rtc.setSameColor2P(false);
			rtc.setGroupColor1P(false);
			rtc.setGroupColor2P(false);
			rtc.setLockRandom1P(false);
			rtc.setLockRandom2P(false);
			rtc.setPendingManualOnce1P(false);
			rtc.setPendingManualOnce2P(false);
			rtc.setLockedPositions1P(null);
			rtc.setLockedPositions2P(null);
			rtc.setMaxOriginalPositions(-1);
			rtc.setTrainingSpeedPercent(RandomTrainerConfig.SPEED_DEFAULT);
			rtc.setTrainingJudgeRank(-1);
			rtc.setManualIrPolicy(null);
			rtc.setConstrainedIrPolicy(null);
			rtc.setConstrainedAsTraining(null);
		}, "已恢复随机与训练全部默认设置");
	}

	// ---- Toolbox 5-Button Mode, Lock, Drag & Flip ----------------------------------------------

	public boolean isToolboxNormalActive(int side) {
		final int s = normalizeSide(side);
		final RandomTrainerConfig rtc = getConfig();
		final int laneCount = getLaneCount(s);
		return laneCount > 0
				&& rtc.getArrangementMode(s) == ArrangementMode.MANUAL_FIXED
				&& !rtc.isLockRandom(s)
				&& !rtc.isGroupColor(s)
				&& isIdentity(getEffectiveFixedLanes(s));
	}

	public boolean applyToolboxNormal(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (laneCount <= 0) {
			return false;
		}
		final int[] identity = identityPermutation(laneCount);
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setLockRandom(s, false);
			rtc.setGroupColor(s, false);
			rtc.setPendingManualOnce(s, false);
			rtc.setLockedPositions(s, null);
			rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			rtc.setFixedLanes(s, identity);
		}, sideLabel(s) + " 正规固定: " + RandomTrainerConfig.formatLaneDigits(identity));
	}

	public boolean isToolboxMirrorActive(int side) {
		final int s = normalizeSide(side);
		final RandomTrainerConfig rtc = getConfig();
		final int laneCount = getLaneCount(s);
		if (laneCount <= 1
				|| rtc.getArrangementMode(s) != ArrangementMode.MANUAL_FIXED
				|| rtc.isLockRandom(s)
				|| rtc.isGroupColor(s)) {
			return false;
		}
		return Arrays.equals(getEffectiveFixedLanes(s), RandomTrainerConfig.mirrorPermutation(laneCount));
	}

	public boolean applyToolboxMirror(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		final int[] mirror = RandomTrainerConfig.mirrorPermutation(laneCount);
		if (mirror == null) {
			return false;
		}
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setLockRandom(s, false);
			rtc.setGroupColor(s, false);
			rtc.setPendingManualOnce(s, false);
			rtc.setLockedPositions(s, null);
			rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			rtc.setFixedLanes(s, mirror);
		}, sideLabel(s) + " 镜像固定: " + RandomTrainerConfig.formatLaneDigits(mirror));
	}

	public boolean isToolboxRandomActive(int side) {
		final int s = normalizeSide(side);
		final RandomTrainerConfig rtc = getConfig();
		return rtc.getArrangementMode(s) == ArrangementMode.OFF
				&& !rtc.isLockRandom(s)
				&& !rtc.isGroupColor(s);
	}

	public boolean applyToolboxRandom(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		final boolean turningOffToManual = isToolboxRandomActive(s);
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setLockRandom(s, false);
			rtc.setGroupColor(s, false);
			rtc.setPendingManualOnce(s, false);
			rtc.setLockedPositions(s, null);
			if (turningOffToManual && laneCount > 0) {
				rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
				final int[] existing = rtc.getFixedLanes(s);
				if (!FixedLaneShuffleModifier.isValidPermutation(existing, laneCount)) {
					rtc.setFixedLanes(s, identityPermutation(laneCount));
				}
			} else {
				rtc.setArrangementMode(s, ArrangementMode.OFF);
			}
		}, turningOffToManual
				? sideLabel(s) + " 已切换为手动固定排列"
				: sideLabel(s) + " 已恢复普通随机 (关闭自定义排键)");
	}

	public boolean isToolboxGroupActive(int side) {
		final int s = normalizeSide(side);
		final RandomTrainerConfig rtc = getConfig();
		return rtc.getArrangementMode(s) == ArrangementMode.CONSTRAINED_RANDOM && rtc.isGroupColor(s);
	}

	public boolean toggleToolboxGroup(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (laneCount <= 0) {
			return false;
		}
		final boolean nextGroup = !getConfig().isGroupColor(s);
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			final int[] existing = rtc.getFixedLanes(s);
			if (!FixedLaneShuffleModifier.isValidPermutation(existing, laneCount)) {
				rtc.setFixedLanes(s, identityPermutation(laneCount));
			}
			rtc.setGroupColor(s, nextGroup);
			if (nextGroup) {
				rtc.setSameColor(s, false);
				rtc.setArrangementMode(s, ArrangementMode.CONSTRAINED_RANDOM);
			} else {
				rtc.setArrangementMode(s, rtc.isLockRandom(s)
						? ArrangementMode.CONSTRAINED_RANDOM
						: ArrangementMode.MANUAL_FIXED);
			}
		}, sideLabel(s) + (nextGroup ? " 已开启分组同色随机 (組)" : " 已关闭分组同色随机 (組)"));
	}

	public boolean isToolboxLockRandomActive(int side) {
		final int s = normalizeSide(side);
		final RandomTrainerConfig rtc = getConfig();
		return rtc.getArrangementMode(s) == ArrangementMode.CONSTRAINED_RANDOM && rtc.isLockRandom(s);
	}

	public boolean isSideOptionRandom(int side) {
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null) {
			return false;
		}
		final Mode mode = getActiveMode();
		final int rawOption = normalizeSide(side) == 1 ? player.getRandom2() : player.getRandom();
		return bms.player.beatoraja.pattern.Random.getRandom(rawOption, mode)
				== bms.player.beatoraja.pattern.Random.RANDOM;
	}

	public boolean toggleToolboxLockRandom(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (laneCount <= 0) {
			return false;
		}
		final boolean nextLock = !getConfig().isLockRandom(s);
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			if (nextLock) {
				final int[] existing = rtc.getFixedLanes(s);
				if (!FixedLaneShuffleModifier.isValidPermutation(existing, laneCount)) {
					rtc.setFixedLanes(s, identityPermutation(laneCount));
				}
				rtc.setLockRandom(s, true);
				rtc.setPendingManualOnce(s, false);
				rtc.setArrangementMode(s, ArrangementMode.CONSTRAINED_RANDOM);
			} else {
				rtc.setLockRandom(s, false);
				rtc.setLockedPositions(s, null);
				rtc.setPendingManualOnce(s, false);
				rtc.setArrangementMode(s, rtc.isGroupColor(s)
						? ArrangementMode.CONSTRAINED_RANDOM
						: ArrangementMode.MANUAL_FIXED);
			}
		}, sideLabel(s) + (nextLock ? " 已开启锁轨随机 (鎖)" : " 已关闭锁轨随机 (鎖)"));
	}

	public boolean toggleLockAtSlot(int side, int slot) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (slot < 0 || slot >= laneCount) {
			return false;
		}
		final int[] displayed = getEffectiveFixedLanes(s);
		final int[] locks = getEffectiveLockedPositions(s);
		final boolean unpinning = locks[slot] >= 0;
		if (unpinning) {
			locks[slot] = -1;
		} else {
			final int pinnedKey = displayed[slot];
			for (int i = 0; i < laneCount; i++) {
				if (i != slot && locks[i] == pinnedKey) {
					locks[i] = -1;
				}
			}
			locks[slot] = pinnedKey;
		}
		final int[] toStore = hasAnyLock(locks) ? locks : null;
		final String msg = unpinning
				? sideLabel(s) + " 已解除第 " + (slot + 1) + " 轨锁定"
				: sideLabel(s) + " 已锁定第 " + (slot + 1) + " 轨 (" + getLaneLabel(s, displayed[slot]) + ")";
		return mutateAndPersist(rtc -> {
			if (!FixedLaneShuffleModifier.isValidPermutation(rtc.getFixedLanes(s), laneCount)) {
				rtc.setFixedLanes(s, displayed);
			}
			rtc.setLockedPositions(s, toStore);
		}, msg);
	}

	public boolean dragMoveLaneSlot(int side, int fromSlot, int toSlot) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (fromSlot < 0 || fromSlot >= laneCount || toSlot < 0 || toSlot >= laneCount) {
			return false;
		}
		if (PreviewGuard.blocks("random trainer setting")) {
			setStatus("皮肤预览中不保存设置", true);
			dirty = true;
			return false;
		}
		final boolean lockRandomOn = isToolboxLockRandomActive(s);
		final boolean groupColorOn = isToolboxGroupActive(s);
		final int[] locks = lockRandomOn ? getEffectiveLockedPositions(s) : null;
		if (locks != null && fromSlot < locks.length && locks[fromSlot] >= 0) {
			setStatus("已锁定轨道不可拖动，请先点击解锁", true);
			dirty = true;
			return false;
		}
		final int[] current = getEffectiveFixedLanes(s);
		final int[] order = buildPhysicalSlotOrder(
				getActiveMode(), visualDeckSideForLogicalSide(s), getConfig().isIncludeScratch(), laneCount);
		int fromVis = -1;
		int toVis = -1;
		final int[] screenLanes = new int[laneCount];
		final int[] screenLocks = locks != null ? new int[laneCount] : null;
		for (int v = 0; v < laneCount; v++) {
			final int logSlot = order[v];
			screenLanes[v] = current[logSlot];
			if (screenLocks != null) {
				screenLocks[v] = logSlot < locks.length ? locks[logSlot] : -1;
			}
			if (logSlot == fromSlot) {
				fromVis = v;
			}
			if (logSlot == toSlot) {
				toVis = v;
			}
		}
		if (fromVis < 0 || toVis < 0) {
			return false;
		}
		final int[] movedScreen = RandomTrainerConfig.moveLaneSkipLocked(
				screenLanes, screenLocks, fromVis, toVis);
		if (movedScreen == null) {
			return false;
		}
		final int[] next = new int[laneCount];
		for (int v = 0; v < laneCount; v++) {
			next[order[v]] = movedScreen[v];
		}
		if (Arrays.equals(current, next)) {
			return false;
		}
		clearSwapSelectionInternal();
		final String okMsg = lockRandomOn
				? "下局使用本排: " + RandomTrainerConfig.formatLaneDigits(next)
				: sideLabel(s) + " 固定排列: " + RandomTrainerConfig.formatLaneDigits(next);
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setFixedLanes(s, next);
			if (lockRandomOn) {
				rtc.setArrangementMode(s, ArrangementMode.CONSTRAINED_RANDOM);
				rtc.setPendingManualOnce(s, true);
			} else if (groupColorOn) {
				rtc.setArrangementMode(s, ArrangementMode.CONSTRAINED_RANDOM);
			} else {
				rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			}
		}, okMsg);
	}

	public boolean flipCurrentArrangement(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (laneCount <= 1) {
			return false;
		}
		final boolean lockRandomOn = isToolboxLockRandomActive(s);
		final boolean groupColorOn = isToolboxGroupActive(s);
		final int[] current = getEffectiveFixedLanes(s);
		final int[] rawLocks = getEffectiveLockedPositions(s);
		final int[] order = buildPhysicalSlotOrder(
				getActiveMode(), visualDeckSideForLogicalSide(s), getConfig().isIncludeScratch(), laneCount);
		final int[] screenLanes = new int[laneCount];
		final int[] screenLocks = new int[laneCount];
		for (int v = 0; v < laneCount; v++) {
			final int logSlot = order[v];
			screenLanes[v] = current[logSlot];
			screenLocks[v] = (rawLocks != null && logSlot < rawLocks.length) ? rawLocks[logSlot] : -1;
		}
		final int[] flipped = new int[laneCount];
		final int[] mirroredLocksArr = new int[laneCount];
		for (int v = 0; v < laneCount; v++) {
			final int srcV = laneCount - 1 - v;
			flipped[order[v]] = screenLanes[srcV];
			mirroredLocksArr[order[v]] = screenLocks[srcV];
		}
		final int[] mirroredLocks = hasAnyLock(mirroredLocksArr) ? mirroredLocksArr : null;
		clearSwapSelectionInternal();
		final String okMsg = lockRandomOn
				? "下局使用本排: " + RandomTrainerConfig.formatLaneDigits(flipped)
				: sideLabel(s) + " 翻转排列: " + RandomTrainerConfig.formatLaneDigits(flipped);
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setFixedLanes(s, flipped);
			rtc.setLockedPositions(s, mirroredLocks);
			if (lockRandomOn) {
				rtc.setArrangementMode(s, ArrangementMode.CONSTRAINED_RANDOM);
				rtc.setPendingManualOnce(s, true);
			} else if (groupColorOn) {
				rtc.setArrangementMode(s, ArrangementMode.CONSTRAINED_RANDOM);
			} else {
				rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			}
		}, okMsg);
	}

	// ---- Fixed Lane Editor, Presets, Recent-10, Replay Extraction ------------------------------

	public int[] getEffectiveFixedLanes(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (laneCount <= 0) {
			return new int[0];
		}
		final int[] stored = getConfig().getFixedLanes(s);
		if (FixedLaneShuffleModifier.isValidPermutation(stored, laneCount)) {
			return stored;
		}
		return identityPermutation(laneCount);
	}

	public boolean isStoredFixedLanesLengthMismatch(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		final int[] stored = getConfig().getFixedLanes(s);
		return stored != null && stored.length > 0 && laneCount > 0 && stored.length != laneCount;
	}

	public int getSelectedSwapSlot() {
		invalidateStaleSwapSelection();
		return selectedSwapSlot;
	}

	public boolean cancelSwapSelection() {
		invalidateStaleSwapSelection();
		if (selectedSwapSlot >= 0) {
			clearSwapSelectionInternal();
			setStatus("已取消轨道交换选择", false);
			dirty = true;
			return true;
		}
		return false;
	}

	public boolean clickLaneSlot(int slot) {
		invalidateStaleSwapSelection();
		final Mode mode = getActiveMode();
		final int side = getActiveSide();
		final int laneCount = getLaneCount(side);
		if (slot < 0 || slot >= laneCount) {
			return false;
		}
		if (isToolboxLockRandomActive(side)) {
			return toggleLockAtSlot(side, slot);
		}
		if (PreviewGuard.blocks("random trainer setting")) {
			clearSwapSelectionInternal();
			setStatus("皮肤预览中不保存设置", true);
			dirty = true;
			return false;
		}
		if (selectedSwapSlot < 0 || selectedSwapSlot >= laneCount) {
			selectedSwapSlot = slot;
			swapSelectionMode = mode;
			swapSelectionSide = side;
			setStatus("已选中第 " + (slot + 1) + " 轨，点击另一轨交换位置", false);
			dirty = true;
			return true;
		}
		if (selectedSwapSlot == slot) {
			clearSwapSelectionInternal();
			setStatus("已取消轨道交换选择", false);
			dirty = true;
			return true;
		}
		final int first = selectedSwapSlot;
		final int[] perm = getEffectiveFixedLanes(side);
		final int tmp = perm[first];
		perm[first] = perm[slot];
		perm[slot] = tmp;
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setArrangementMode(side, ArrangementMode.MANUAL_FIXED);
			rtc.setFixedLanes(side, perm);
		}, sideLabel(side) + " 固定排列: " + RandomTrainerConfig.formatLaneDigits(perm));
	}

	public boolean applyLaneDigits(int side, String digits) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		final int[] parsed = RandomTrainerConfig.parseLaneDigits(digits, laneCount);
		if (parsed == null) {
			setStatus("排列格式无效，请输入 " + laneCount + " 轨不重复排列", true);
			dirty = true;
			return false;
		}
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setLockRandom(s, false);
			rtc.setGroupColor(s, false);
			rtc.setPendingManualOnce(s, false);
			rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			rtc.setFixedLanes(s, parsed);
		}, sideLabel(s) + " 固定排列: " + RandomTrainerConfig.formatLaneDigits(parsed));
	}

	public boolean applyIdentityPreset(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (laneCount <= 0) {
			return false;
		}
		final int[] perm = identityPermutation(laneCount);
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			rtc.setFixedLanes(s, perm);
		}, sideLabel(s) + " 已设为原排列: " + RandomTrainerConfig.formatLaneDigits(perm));
	}

	public boolean applyMirrorPreset(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		final int[] perm = RandomTrainerConfig.mirrorPermutation(laneCount);
		if (perm == null) {
			return false;
		}
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			rtc.setFixedLanes(s, perm);
		}, sideLabel(s) + " 已设为镜像排列: " + RandomTrainerConfig.formatLaneDigits(perm));
	}

	public boolean applyShiftPreset(int side, int delta) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (laneCount <= 0) {
			return false;
		}
		final int[] current = getEffectiveFixedLanes(s);
		final int[] shifted = new int[laneCount];
		for (int i = 0; i < laneCount; i++) {
			shifted[i] = current[Math.floorMod(i + delta, laneCount)];
		}
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			rtc.setFixedLanes(s, shifted);
		}, sideLabel(s) + " 排列移位: " + RandomTrainerConfig.formatLaneDigits(shifted));
	}

	public boolean applyRandomPreset(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (laneCount <= 0) {
			return false;
		}
		final int[] perm = identityPermutation(laneCount);
		if (laneCount > 1) {
			final java.util.Random rng = new java.util.Random(seedSupplier.getAsLong());
			for (int i = laneCount - 1; i > 0; i--) {
				final int j = rng.nextInt(i + 1);
				final int tmp = perm[i];
				perm[i] = perm[j];
				perm[j] = tmp;
			}
			if (isIdentity(perm)) {
				final int tmp = perm[0];
				perm[0] = perm[1];
				perm[1] = tmp;
			}
		}
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			rtc.setFixedLanes(s, perm);
		}, sideLabel(s) + " 已随机生成排列: " + RandomTrainerConfig.formatLaneDigits(perm));
	}

	public List<int[]> getRecentPatterns(int side) {
		return getConfig().getRecentPatterns(normalizeSide(side));
	}

	public boolean lockRecentPattern(int side, int recentIndex) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		final List<int[]> recent = getRecentPatterns(s);
		if (recentIndex < 0 || recentIndex >= recent.size()) {
			setStatus("最近排列索引无效", true);
			dirty = true;
			return false;
		}
		final int[] pattern = recent.get(recentIndex);
		if (!FixedLaneShuffleModifier.isValidPermutation(pattern, laneCount)) {
			setStatus("该历史排列轨数(" + (pattern != null ? pattern.length : 0)
					+ ")与当前模式(" + laneCount + ")不匹配", true);
			dirty = true;
			return false;
		}
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			ensureExplicitSideModes(rtc);
			rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			rtc.setFixedLanes(s, pattern);
		}, sideLabel(s) + " 已锁定历史排列: " + RandomTrainerConfig.formatLaneDigits(pattern));
	}

	public boolean extractFromCurrentReplay(int side) {
		final int s = normalizeSide(side);
		final Mode mode = getActiveMode();
		if (s >= mode.player) {
			setStatus("当前模式不支持 " + sideLabel(s), true);
			dirty = true;
			return false;
		}
		final ExtractedPermutation extracted = resolveReplayPermutationForCurrentContext(mode, s);
		if (extracted == null) {
			setStatus("当前曲目无可用单排列回放（缺档或为逐音随机 S-RAN/H-RAN）", true);
			dirty = true;
			return false;
		}
		clearSwapSelectionInternal();
		final boolean nextScratch = extracted.includeScratch();
		final int[] perm = extracted.permutation();
		return mutateAndPersist(rtc -> {
			final boolean prevScratch = rtc.isIncludeScratch();
			if (prevScratch != nextScratch) {
				adaptScratchChange(rtc, mode, prevScratch, nextScratch);
			}
			ensureExplicitSideModes(rtc);
			rtc.setArrangementMode(s, ArrangementMode.MANUAL_FIXED);
			rtc.setFixedLanes(s, perm);
		}, sideLabel(s) + " 已从回放提取排列: " + RandomTrainerConfig.formatLaneDigits(perm)
				+ (nextScratch ? " (含皿)" : ""));
	}

	private ExtractedPermutation resolveReplayPermutationForCurrentContext(Mode mode, int side) {
		if (main.getCurrentState() instanceof MusicSelector selector) {
			final Bar selected = safeSelectedBar(selector);
			if (!(selected instanceof SongBar sb) || sb.getSongData() == null) {
				return null;
			}
			final SongData song = sb.getSongData();
			final String sha256 = song.getSha256();
			final PlayerConfig player = main.getPlayerConfig();
			final PlayDataAccessor pda = main.getPlayDataAccessor();
			if (sha256 == null || sha256.isEmpty() || player == null || pda == null) {
				return null;
			}
			SecondaryScoringRule effectiveRule = selector.getSelectedPrimaryScoringRule(false);
			if (effectiveRule == null) {
				effectiveRule = SecondaryScoringRule.BEATORAJA;
			}
			final BMSModel lookupModel = createReplayLookupModel(song);
			final int lnmode = player.getLnmode();
			for (int slot = 0; slot < REPLAY_SLOT_COUNT; slot++) {
				final ReplayData rd = pda.readReplayData(lookupModel, lnmode, slot, effectiveRule);
				if (isPopulatedReplay(rd)) {
					final ExtractedPermutation ext = RandomTrainerConfig.extractReplayPermutation(rd, mode, side);
					if (ext != null) {
						return ext;
					}
				}
			}
			return null;
		}

		final PlayerResource resource = main.getPlayerResource();
		final ReplayData rd = resource != null ? resource.getReplayData() : null;
		if (!isPopulatedReplay(rd) || rd.sha256 == null || rd.sha256.isEmpty()) {
			return null;
		}
		final BMSModel model = resource.getBMSModel();
		final SongData song = resource.getSongdata();
		String currentSha = null;
		if (model != null && model.getSHA256() != null && !model.getSHA256().isEmpty()) {
			currentSha = model.getSHA256();
		} else if (song != null && song.getSha256() != null && !song.getSha256().isEmpty()) {
			currentSha = song.getSha256();
		}
		if (currentSha == null || !rd.sha256.equalsIgnoreCase(currentSha)) {
			return null;
		}
		final boolean hasUndefinedLn = (model != null && model.containsUndefinedLongNote())
				|| (song != null && song.hasUndefinedLongNote());
		final PlayerConfig player = main.getPlayerConfig();
		if (hasUndefinedLn && player != null && rd.mode != player.getLnmode()) {
			return null;
		}
		return RandomTrainerConfig.extractReplayPermutation(rd, mode, side);
	}

	private static boolean isPopulatedReplay(ReplayData rd) {
		if (rd == null) {
			return false;
		}
		return (rd.sha256 != null && !rd.sha256.isEmpty())
				|| rd.fixedLanePattern != null
				|| rd.date > 0
				|| (rd.keylog != null && rd.keylog.length > 0)
				|| (rd.keyinput != null && !rd.keyinput.isEmpty());
	}

	private static BMSModel createReplayLookupModel(SongData song) {
		final BMSModel cached = song.getBMSModel();
		if (cached != null && song.getSha256().equals(cached.getSHA256())) {
			return cached;
		}
		final boolean hasUndefinedLn = song.hasUndefinedLongNote();
		final BMSModel lookup = new BMSModel() {
			@Override
			public boolean containsUndefinedLongNote() {
				return hasUndefinedLn;
			}
		};
		lookup.setSHA256(song.getSha256());
		return lookup;
	}

	// ---- Constrained Random Controls & Real-Time Feasibility -----------------------------------

	public boolean setIncludeScratch(boolean enabled) {
		final Mode mode = getActiveMode();
		clearSwapSelectionInternal();
		return mutateAndPersist(rtc -> {
			final boolean prev = rtc.isIncludeScratch();
			if (prev != enabled) {
				adaptScratchChange(rtc, mode, prev, enabled);
			} else {
				rtc.setIncludeScratch(enabled);
			}
		}, enabled ? "已开启含皿排列（将视为辅助，禁止上传 IR）" : "已关闭含皿排列");
	}

	public boolean toggleIncludeScratch() {
		return setIncludeScratch(!getConfig().isIncludeScratch());
	}

	public boolean toggleSameColor(int side) {
		final int s = normalizeSide(side);
		return setSameColor(s, !getConfig().isSameColor(s));
	}

	public boolean setSameColor(int side, boolean enabled) {
		final int s = normalizeSide(side);
		return mutateAndPersist(
				rtc -> rtc.setSameColor(s, enabled),
				sideLabel(s) + (enabled ? " 已开启同色随机" : " 已关闭同色随机"));
	}

	public int[] getEffectiveLockedPositions(int side) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (laneCount <= 0) {
			return new int[0];
		}
		final int[] out = new int[laneCount];
		Arrays.fill(out, -1);
		final int[] stored = getConfig().getLockedPositions(s);
		if (stored != null && stored.length == laneCount) {
			for (int i = 0; i < laneCount; i++) {
				if (stored[i] >= 0 && stored[i] < laneCount) {
					out[i] = stored[i];
				}
			}
		}
		return out;
	}

	public boolean setLockedPosition(int side, int slot, int targetLane) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (slot < 0 || slot >= laneCount || targetLane < -1 || targetLane >= laneCount) {
			setStatus("锁轨参数超出当前轨数范围", true);
			dirty = true;
			return false;
		}
		final int[] locks = getEffectiveLockedPositions(s);
		if (targetLane >= 0) {
			for (int i = 0; i < laneCount; i++) {
				if (i != slot && locks[i] == targetLane) {
					setStatus("目标轨道 " + (targetLane + 1) + " 已被第 " + (i + 1) + " 轨锁定", true);
					dirty = true;
					return false;
				}
			}
			final RandomTrainerConfig currentCfg = getConfig();
			if (currentCfg.isSameColor(s) && !currentCfg.isGroupColor(s) && !currentCfg.isLockRandom(s)) {
				final int[] colors = getKeyColorGroups(s);
				if (colors.length == laneCount && colors[targetLane] != colors[slot]) {
					setStatus("同色模式下无法将第 " + (slot + 1) + " 轨锁定到异色轨道", true);
					dirty = true;
					return false;
				}
			}
		}
		locks[slot] = targetLane;
		final int[] toStore = hasAnyLock(locks) ? locks : null;
		final String msg = targetLane < 0
				? sideLabel(s) + " 已解除第 " + (slot + 1) + " 轨锁定"
				: sideLabel(s) + " 第 " + (slot + 1) + " 轨锁定为 -> 轨道 " + (targetLane + 1);
		return mutateAndPersist(rtc -> rtc.setLockedPositions(s, toStore), msg);
	}

	public boolean cycleLockedPosition(int side, int slot) {
		final int s = normalizeSide(side);
		final int laneCount = getLaneCount(s);
		if (slot < 0 || slot >= laneCount) {
			return false;
		}
		final int[] locks = getEffectiveLockedPositions(s);
		final int current = locks[slot];
		final boolean[] usedByOther = new boolean[laneCount];
		for (int i = 0; i < laneCount; i++) {
			if (i != slot && locks[i] >= 0 && locks[i] < laneCount) {
				usedByOther[locks[i]] = true;
			}
		}
		final boolean sameColor = getConfig().isSameColor(s);
		final int[] colors = sameColor ? getKeyColorGroups(s) : null;

		final List<Integer> candidates = new ArrayList<>(laneCount + 1);
		candidates.add(-1);
		if (!usedByOther[slot]) {
			candidates.add(slot);
		}
		for (int lane = 0; lane < laneCount; lane++) {
			if (lane == slot || usedByOther[lane]) {
				continue;
			}
			if (colors != null && colors.length == laneCount && colors[lane] != colors[slot]) {
				continue;
			}
			candidates.add(lane);
		}
		final int idx = candidates.indexOf(current);
		final int nextTarget = idx >= 0
				? candidates.get((idx + 1) % candidates.size())
				: (candidates.size() > 1 ? candidates.get(1) : -1);
		return setLockedPosition(s, slot, nextTarget);
	}

	public boolean clearLockedPositions(int side) {
		final int s = normalizeSide(side);
		return mutateAndPersist(rtc -> rtc.setLockedPositions(s, null), sideLabel(s) + " 已清空所有锁轨");
	}

	public boolean stepMaxOriginalPositions(int delta) {
		final int maxLanes = Math.max(1, getMaxLaneCountForActiveMode());
		final int totalStates = maxLanes + 2; // -1, 0, 1, ..., maxLanes
		final int current = getConfig().getMaxOriginalPositions();
		final int curIdx = current < 0 ? 0 : Math.min(current, maxLanes) + 1;
		final int nextIdx = Math.floorMod(curIdx + (delta >= 0 ? 1 : -1), totalStates);
		final int nextVal = nextIdx == 0 ? -1 : nextIdx - 1;
		return setMaxOriginalPositions(nextVal);
	}

	public boolean setMaxOriginalPositions(int maxOriginal) {
		final int normalized = maxOriginal < 0 ? -1 : maxOriginal;
		return mutateAndPersist(
				rtc -> rtc.setMaxOriginalPositions(normalized),
				"原位上限: " + formatMaxOriginalPositions(normalized));
	}

	public int[] previewConstrainedPermutation(int side) {
		final int s = normalizeSide(side);
		final Mode mode = getActiveMode();
		final RandomTrainerConfig rtc = getConfig();
		final int laneCount = getLaneCount(s);
		if (laneCount <= 0) {
			return null;
		}
		final int[] locks = getEffectiveLockedPositions(s);
		if (rtc.isGroupColor(s)) {
			final int[] base = getEffectiveFixedLanes(s);
			final int[] keyColors = RandomTrainerConfig.keyColorGroups(mode, s, rtc.isIncludeScratch());
			return RandomTrainerConfig.generateGroupPermutation(base, locks, keyColors, previewSeed);
		}
		final int[] colorGroups = rtc.isSameColor(s)
				? RandomTrainerConfig.keyColorGroups(mode, s, rtc.isIncludeScratch())
				: null;
		return RandomTrainerConfig.generateConstrainedPermutation(
				laneCount, locks, rtc.getMaxOriginalPositions(), colorGroups, previewSeed);
	}

	public boolean isConstrainedFeasible(int side) {
		return previewConstrainedPermutation(side) != null;
	}

	public void rerollConstrainedPreview() {
		previewSeed = seedSupplier.getAsLong();
		dirty = true;
	}

	// ---- Training Controls & Live PlayProvenance -----------------------------------------------

	public boolean stepTrainingSpeed(int delta) {
		if (delta == 0) {
			return false;
		}
		final int cur = getConfig().getTrainingSpeedPercent();
		final int next = Math.max(
				RandomTrainerConfig.SPEED_MIN,
				Math.min(RandomTrainerConfig.SPEED_MAX, cur + (delta > 0 ? SPEED_STEP : -SPEED_STEP)));
		return setTrainingSpeedPercent(next);
	}

	public boolean setTrainingSpeedPercent(int percent) {
		final int clamped = Math.max(
				RandomTrainerConfig.SPEED_MIN,
				Math.min(RandomTrainerConfig.SPEED_MAX, percent));
		return mutateAndPersist(
				rtc -> rtc.setTrainingSpeedPercent(clamped),
				clamped == RandomTrainerConfig.SPEED_DEFAULT
						? "训练变速: 100%（恢复原速）"
						: "训练变速: " + clamped + "%（训练模式，不计成绩/回放/IR）");
	}

	public boolean stepTrainingJudgeRank(int delta) {
		if (delta == 0) {
			return false;
		}
		final int cur = getConfig().getTrainingJudgeRank();
		int idx = -1;
		for (int i = 0; i < JUDGE_RANK_PRESETS.length; i++) {
			if (JUDGE_RANK_PRESETS[i] == cur) {
				idx = i;
				break;
			}
		}
		final int nextIdx;
		if (idx >= 0) {
			nextIdx = Math.floorMod(idx + (delta > 0 ? 1 : -1), JUDGE_RANK_PRESETS.length);
		} else if (delta > 0) {
			int found = 0;
			for (int i = 1; i < JUDGE_RANK_PRESETS.length; i++) {
				if (JUDGE_RANK_PRESETS[i] > cur) {
					found = i;
					break;
				}
			}
			nextIdx = found;
		} else {
			int found = JUDGE_RANK_PRESETS.length - 1;
			for (int i = JUDGE_RANK_PRESETS.length - 1; i >= 1; i--) {
				if (JUDGE_RANK_PRESETS[i] < cur) {
					found = i;
					break;
				}
			}
			nextIdx = found;
		}
		return setTrainingJudgeRank(JUDGE_RANK_PRESETS[nextIdx]);
	}

	public boolean setTrainingJudgeRank(int rank) {
		final int normalized = rank < 0 ? -1 : rank;
		return mutateAndPersist(
				rtc -> rtc.setTrainingJudgeRank(normalized),
				normalized < 0
						? "训练判定: 默认（跟随谱面）"
						: "训练判定: " + formatJudgeRank(normalized) + "（训练模式，不计成绩/回放/IR）");
	}

	public static String formatJudgeRank(int rank) {
		if (rank < 0) {
			return "默认";
		}
		return switch (rank) {
			case 25 -> "VERY HARD (25)";
			case 50 -> "HARD (50)";
			case 75 -> "NORMAL (75)";
			case 100 -> "EASY (100)";
			case 125 -> "VERY EASY (125)";
			default -> "自定义 (" + rank + ")";
		};
	}

	public boolean toggleManualIrPolicy() {
		final ManualIrPolicy next = getConfig().getEffectiveManualIrPolicy() == ManualIrPolicy.ALLOW_IR
				? ManualIrPolicy.BLOCK_IR : ManualIrPolicy.ALLOW_IR;
		return mutateAndPersist(
				rtc -> rtc.setManualIrPolicy(next),
				"固定排列 IR 策略: " + formatIrPolicy(next));
	}

	public boolean toggleConstrainedIrPolicy() {
		final ManualIrPolicy next = getConfig().getEffectiveConstrainedIrPolicy() == ManualIrPolicy.ALLOW_IR
				? ManualIrPolicy.BLOCK_IR : ManualIrPolicy.ALLOW_IR;
		return mutateAndPersist(
				rtc -> rtc.setConstrainedIrPolicy(next),
				"条件随机 IR 策略: " + formatIrPolicy(next));
	}

	public boolean toggleConstrainedAsTraining() {
		final boolean next = !getConfig().isConstrainedTreatedAsTraining();
		return mutateAndPersist(
				rtc -> rtc.setConstrainedAsTraining(next),
				next ? "条件随机已设为训练模式（不计成绩/回放/IR）" : "条件随机已恢复正常计分");
	}

	public PlayProvenance previewProvenance() {
		final Mode mode = getActiveMode();
		final RandomTrainerConfig rtc = getConfig();
		final boolean suppressedByRestrictedCourse = isRestrictedCourseContext();
		boolean manualFixedApplied = false;
		boolean constrainedApplied = false;
		if (!suppressedByRestrictedCourse) {
			final int sides = mode.player == 2 ? 2 : 1;
			for (int s = 0; s < sides; s++) {
				final ArrangementMode sm = rtc.getArrangementMode(s);
				if (sm == ArrangementMode.MANUAL_FIXED) {
					manualFixedApplied = true;
				} else if (sm == ArrangementMode.CONSTRAINED_RANDOM) {
					final boolean toolboxPolicy = rtc.isLockRandom(s) || rtc.isGroupColor(s);
					if (!toolboxPolicy || isSideOptionRandom(s)) {
						constrainedApplied = true;
					}
				}
			}
		}
		final boolean scratchModified = !suppressedByRestrictedCourse
				&& (manualFixedApplied || constrainedApplied)
				&& rtc.isIncludeScratch();
		final boolean trainingSpeedActive = rtc.getTrainingSpeedPercent() != RandomTrainerConfig.SPEED_DEFAULT;
		final boolean trainingJudgeActive = rtc.getTrainingJudgeRank() >= 0;
		return PlayProvenance.resolve(
				rtc,
				manualFixedApplied,
				constrainedApplied,
				scratchModified,
				0,
				trainingSpeedActive,
				trainingJudgeActive,
				null);
	}

	public boolean isRestrictedCourseContext() {
		final PlayerResource resource = main.getPlayerResource();
		if (resource != null && hasRestrictedCourseConstraint(resource.getCourseData())) {
			return true;
		}
		if (main.getCurrentState() instanceof MusicSelector selector) {
			final Bar selected = safeSelectedBar(selector);
			if (selected instanceof GradeBar gb && hasRestrictedCourseConstraint(gb.getCourseData())) {
				return true;
			}
		}
		return false;
	}

	public String getSideSummary(int side) {
		final int s = normalizeSide(side);
		final RandomTrainerConfig rtc = getConfig();
		final ArrangementMode mode = rtc.getArrangementMode(s);
		if (mode == ArrangementMode.OFF) {
			return "关闭";
		}
		if (mode == ArrangementMode.MANUAL_FIXED) {
			if (isStoredFixedLanesLengthMismatch(s)) {
				return "固定排列 (轨数不匹配)";
			}
			final int[] lanes = getEffectiveFixedLanes(s);
			return "固定排列 " + RandomTrainerConfig.formatLaneDigits(lanes)
					+ (rtc.isIncludeScratch() ? " (含皿)" : "");
		}
		final List<String> parts = new ArrayList<>();
		parts.add("每局重抽");
		if (rtc.isGroupColor(s)) {
			parts.add("分组同色(組)");
		} else if (rtc.isSameColor(s)) {
			parts.add("同色");
		}
		final int lockCount = countLockedSlots(getEffectiveLockedPositions(s));
		if (rtc.isLockRandom(s)) {
			parts.add(lockCount > 0 ? "鎖轨随机·锁" + lockCount + "轨" : "鎖轨随机");
		} else if (lockCount > 0) {
			parts.add("锁" + lockCount + "轨");
		}
		if (rtc.getMaxOriginalPositions() >= 0) {
			parts.add("原位≤" + rtc.getMaxOriginalPositions());
		}
		if (rtc.isIncludeScratch()) {
			parts.add("含皿");
		}
		final boolean toolboxPolicy = rtc.isLockRandom(s) || rtc.isGroupColor(s);
		if (toolboxPolicy && !isSideOptionRandom(s)) {
			parts.add("需选RANDOM生效");
		}
		return "条件随机(" + String.join(" · ", parts) + ")";
	}

	// ---- Navigable Row Model (MODAL Controller/Keyboard) ---------------------------------------

	public List<NavRow> getNavRows() {
		final RandomTrainerConfig rtc = getConfig();
		final boolean dp = isDoublePlayMode();
		final int side = getActiveSide();
		final int laneCount = getLaneCount(side);
		final int lockCount = countLockedSlots(getEffectiveLockedPositions(side));
		final ArrangementMode sideMode = rtc.getArrangementMode(side);
		final List<NavRow> rows = new ArrayList<>(20);

		rows.add(new NavRow(
				RowId.SIDE_SWITCH,
				"编辑侧 (1P / 2P)",
				dp ? sideLabel(side) : "1P (SP)",
				dp ? "1P: " + getSideSummary(0) + " / 2P: " + getSideSummary(1)
						: "单人模式仅 1P 生效（2P 设置已保留）",
				dp,
				dp));
		rows.add(new NavRow(
				RowId.ARRANGEMENT_MODE,
				sideLabel(side) + " 排列模式",
				formatArrangementMode(sideMode),
				"关闭 / 固定排列 / 条件随机",
				true,
				true));
		rows.add(new NavRow(
				RowId.INCLUDE_SCRATCH,
				"含皿排列 (Scratch)",
				rtc.isIncludeScratch() ? "开" : "关",
				"1P/2P 共用；开启将视为辅助且不上传 IR",
				true,
				true));
		rows.add(new NavRow(
				RowId.PRESET_IDENTITY,
				"预设: 原排列",
				laneCount > 0 ? RandomTrainerConfig.formatLaneDigits(identityPermutation(laneCount)) : "-",
				"切换为固定排列并重置为原顺序",
				laneCount > 0,
				false));
		rows.add(new NavRow(
				RowId.PRESET_MIRROR,
				"预设: 镜像 (MIRROR)",
				laneCount > 0 ? RandomTrainerConfig.formatLaneDigits(RandomTrainerConfig.mirrorPermutation(laneCount)) : "-",
				"左右反转当前侧轨道",
				laneCount > 0,
				false));
		rows.add(new NavRow(
				RowId.PRESET_SHIFT_LEFT,
				"预设: 左移一轨",
				"Shift -1",
				"循环左移当前固定排列",
				laneCount > 1,
				false));
		rows.add(new NavRow(
				RowId.PRESET_SHIFT_RIGHT,
				"预设: 右移一轨",
				"Shift +1",
				"循环右移当前固定排列",
				laneCount > 1,
				false));
		rows.add(new NavRow(
				RowId.PRESET_RANDOM,
				"预设: 随机生成一版",
				"随机固定",
				"生成非原位固定排列",
				laneCount > 1,
				false));
		rows.add(new NavRow(
				RowId.PRESET_FROM_REPLAY,
				"从当前回放提取排列",
				"提取",
				"仅支持单排列回放（不支持 S-RAN/H-RAN）",
				laneCount > 0,
				false));
		rows.add(new NavRow(
				RowId.SAME_COLOR,
				sideLabel(side) + " 同色随机",
				rtc.isSameColor(side) ? "开" : "关",
				"仅在相同键色轨道之间互换",
				true,
				true));
		rows.add(new NavRow(
				RowId.MAX_ORIGINAL_POSITIONS,
				"原位上限",
				formatMaxOriginalPositions(rtc.getMaxOriginalPositions()),
				"1P/2P 共用；0 = 完全错排",
				true,
				true));
		rows.add(new NavRow(
				RowId.CLEAR_LOCKS,
				sideLabel(side) + " 清空锁轨",
				lockCount > 0 ? "已锁 " + lockCount + " 轨" : "无锁轨",
				"解除当前侧所有锁定轨道",
				lockCount > 0,
				false));
		rows.add(new NavRow(
				RowId.TRAINING_SPEED,
				"训练变速 (BPM)",
				rtc.getTrainingSpeedPercent() + "%",
				rtc.getTrainingSpeedPercent() != RandomTrainerConfig.SPEED_DEFAULT
						? "训练模式 · 不保存成绩/回放/IR" : "100% 原速（标准计分）",
				true,
				true));
		rows.add(new NavRow(
				RowId.TRAINING_JUDGE_RANK,
				"训练判定宽严",
				formatJudgeRank(rtc.getTrainingJudgeRank()),
				rtc.getTrainingJudgeRank() >= 0
						? "训练模式 · 不保存成绩/回放/IR" : "默认跟随谱面判定",
				true,
				true));
		rows.add(new NavRow(
				RowId.MANUAL_IR_POLICY,
				"固定排列 IR 策略",
				formatIrPolicy(rtc.getEffectiveManualIrPolicy()),
				"可随时切为仅本地保存、不上传 IR",
				true,
				true));
		rows.add(new NavRow(
				RowId.CONSTRAINED_IR_POLICY,
				"条件随机 IR 策略",
				formatIrPolicy(rtc.getEffectiveConstrainedIrPolicy()),
				"可随时切为仅本地保存、不上传 IR",
				true,
				true));
		rows.add(new NavRow(
				RowId.CONSTRAINED_AS_TRAINING,
				"条件随机视为训练",
				rtc.isConstrainedTreatedAsTraining() ? "是（不计成绩）" : "否（正常计分）",
				"开启后条件随机不计本地成绩/回放/IR",
				true,
				true));
		rows.add(new NavRow(
				RowId.RESET_SIDE,
				"重置 " + sideLabel(side) + " 排列",
				"重置单侧",
				"仅重置当前侧，保留另一侧与训练设置",
				true,
				false));
		rows.add(new NavRow(
				RowId.RESET_TRAINING,
				"重置训练变速/判定",
				"恢复默认",
				"变速 100% / 默认判定 / 关闭条件随机训练模式",
				rtc.isTrainingActive() || rtc.isConstrainedTreatedAsTraining(),
				false));
		final boolean anyModified = !rtc.isDefaultInactive()
				|| rtc.isIncludeScratch()
				|| rtc.getMaxOriginalPositions() >= 0
				|| rtc.getManualIrPolicy() != null
				|| rtc.getConstrainedIrPolicy() != null
				|| rtc.getConstrainedAsTraining() != null;
		rows.add(new NavRow(
				RowId.RESET_ALL,
				"恢复全部默认",
				"全部重置",
				"关闭双侧排列与训练，保留最近排列历史",
				anyModified,
				false));
		return rows;
	}

	public boolean stepRow(RowId id, int delta) {
		if (id == null) {
			return false;
		}
		final int side = getActiveSide();
		return switch (id) {
			case SIDE_SWITCH -> {
				if (!isDoublePlayMode()) {
					yield false;
				}
				toggleActiveSide();
				yield true;
			}
			case ARRANGEMENT_MODE -> cycleArrangementMode(side, delta);
			case INCLUDE_SCRATCH -> toggleIncludeScratch();
			case SAME_COLOR -> toggleSameColor(side);
			case MAX_ORIGINAL_POSITIONS -> stepMaxOriginalPositions(delta);
			case TRAINING_SPEED -> stepTrainingSpeed(delta);
			case TRAINING_JUDGE_RANK -> stepTrainingJudgeRank(delta);
			case MANUAL_IR_POLICY -> toggleManualIrPolicy();
			case CONSTRAINED_IR_POLICY -> toggleConstrainedIrPolicy();
			case CONSTRAINED_AS_TRAINING -> toggleConstrainedAsTraining();
			default -> false;
		};
	}

	public boolean activateRow(RowId id) {
		if (id == null) {
			return false;
		}
		final int side = getActiveSide();
		return switch (id) {
			case SIDE_SWITCH -> {
				if (!isDoublePlayMode()) {
					yield false;
				}
				toggleActiveSide();
				yield true;
			}
			case ARRANGEMENT_MODE -> cycleArrangementMode(side, 1);
			case INCLUDE_SCRATCH -> toggleIncludeScratch();
			case PRESET_IDENTITY -> applyIdentityPreset(side);
			case PRESET_MIRROR -> applyMirrorPreset(side);
			case PRESET_SHIFT_LEFT -> applyShiftPreset(side, 1);
			case PRESET_SHIFT_RIGHT -> applyShiftPreset(side, -1);
			case PRESET_RANDOM -> applyRandomPreset(side);
			case PRESET_FROM_REPLAY -> extractFromCurrentReplay(side);
			case SAME_COLOR -> toggleSameColor(side);
			case MAX_ORIGINAL_POSITIONS -> stepMaxOriginalPositions(1);
			case CLEAR_LOCKS -> clearLockedPositions(side);
			case TRAINING_SPEED -> stepTrainingSpeed(1);
			case TRAINING_JUDGE_RANK -> stepTrainingJudgeRank(1);
			case MANUAL_IR_POLICY -> toggleManualIrPolicy();
			case CONSTRAINED_IR_POLICY -> toggleConstrainedIrPolicy();
			case CONSTRAINED_AS_TRAINING -> toggleConstrainedAsTraining();
			case RESET_SIDE -> resetSide(side);
			case RESET_TRAINING -> resetTraining();
			case RESET_ALL -> resetAll();
		};
	}

	// ---- Formatting Helpers --------------------------------------------------------------------

	public static String formatArrangementMode(ArrangementMode mode) {
		if (mode == null) {
			return "关闭";
		}
		return switch (mode) {
			case OFF -> "关闭";
			case MANUAL_FIXED -> "固定排列";
			case CONSTRAINED_RANDOM -> "条件随机";
		};
	}

	public static String formatMaxOriginalPositions(int maxOriginal) {
		if (maxOriginal < 0) {
			return "不限";
		}
		if (maxOriginal == 0) {
			return "0 (完全错排)";
		}
		return String.valueOf(maxOriginal);
	}

	public static String formatIrPolicy(ManualIrPolicy policy) {
		return policy == ManualIrPolicy.BLOCK_IR ? "禁止上传 IR" : "允许上传 IR";
	}

	// ---- Internal Persistence & Adaptation Helpers ---------------------------------------------

	private boolean mutateAndPersist(Consumer<RandomTrainerConfig> mutator, String okMsg) {
		if (PreviewGuard.blocks("random trainer setting")) {
			setStatus("皮肤预览中不保存设置", true);
			dirty = true;
			return false;
		}
		final PlayerConfig player = main.getPlayerConfig();
		final Config config = main.getConfig();
		if (player == null || config == null) {
			setStatus("玩家配置不可用", true);
			dirty = true;
			return false;
		}
		final Mode activeMode = getActiveMode();
		final Mode evalMode0 = evaluationModeForSide(activeMode, 0);
		final Mode evalMode1 = evaluationModeForSide(activeMode, 1);
		final RandomTrainerConfig backup = player.getRandomTrainer().copy();
		final boolean wasInfeasible0 = backup.getArrangementMode(0) == ArrangementMode.CONSTRAINED_RANDOM
				&& !isConstrainedFeasibleFor(backup, evalMode0, 0);
		final boolean wasInfeasible1 = backup.getArrangementMode(1) == ArrangementMode.CONSTRAINED_RANDOM
				&& !isConstrainedFeasibleFor(backup, evalMode1, 1);

		final RandomTrainerConfig rtc = player.getRandomTrainer();
		mutator.accept(rtc);
		rtc.validate();

		final boolean nowInfeasible0 = rtc.getArrangementMode(0) == ArrangementMode.CONSTRAINED_RANDOM
				&& !isConstrainedFeasibleFor(rtc, evalMode0, 0);
		final boolean nowInfeasible1 = rtc.getArrangementMode(1) == ArrangementMode.CONSTRAINED_RANDOM
				&& !isConstrainedFeasibleFor(rtc, evalMode1, 1);
		if ((nowInfeasible0 && !wasInfeasible0) || (nowInfeasible1 && !wasInfeasible1)) {
			player.setRandomTrainer(backup);
			setStatus("当前条件随机约束无解，已取消修改（请调整同色/锁轨/原位上限）", true);
			dirty = true;
			return false;
		}

		if (!PlayerConfig.writeWithResult(config.getPlayerpath(), player)) {
			player.setRandomTrainer(backup);
			setStatus("保存玩家配置失败，已还原修改", true);
			dirty = true;
			return false;
		}
		if (okMsg != null) {
			setStatus(okMsg, false);
		}
		dirty = true;
		return true;
	}

	private static Mode evaluationModeForSide(Mode activeMode, int side) {
		if (activeMode == null) {
			return null;
		}
		if (side == 0 || activeMode.player == 2) {
			return activeMode;
		}
		return switch (activeMode) {
			case BEAT_7K -> Mode.BEAT_14K;
			case BEAT_5K -> Mode.BEAT_10K;
			case KEYBOARD_24K -> Mode.KEYBOARD_24K_DOUBLE;
			default -> null;
		};
	}

	private static boolean isConstrainedFeasibleFor(RandomTrainerConfig cfg, Mode evalMode, int side) {
		if (cfg == null || evalMode == null || side < 0 || side >= evalMode.player) {
			return true;
		}
		final int laneCount = FixedLaneShuffleModifier.expectedKeyCount(evalMode, side, cfg.isIncludeScratch());
		if (laneCount <= 0) {
			return true;
		}
		final int[] storedLocks = cfg.getLockedPositions(side);
		final int[] locks = (storedLocks != null && storedLocks.length == laneCount) ? storedLocks : null;
		if (cfg.isGroupColor(side)) {
			int[] base = cfg.getFixedLanes(side);
			if (!FixedLaneShuffleModifier.isValidPermutation(base, laneCount)) {
				base = identityPermutation(laneCount);
			}
			final int[] keyColors = RandomTrainerConfig.keyColorGroups(evalMode, side, cfg.isIncludeScratch());
			return RandomTrainerConfig.generateGroupPermutation(base, locks, keyColors, 0L) != null;
		}
		final int[] colors = cfg.isSameColor(side)
				? RandomTrainerConfig.keyColorGroups(evalMode, side, cfg.isIncludeScratch())
				: null;
		return RandomTrainerConfig.generateConstrainedPermutation(
				laneCount, locks, cfg.getMaxOriginalPositions(), colors, 0L) != null;
	}

	private void clearSwapSelectionInternal() {
		selectedSwapSlot = -1;
		swapSelectionMode = null;
		swapSelectionSide = -1;
	}

	private void invalidateStaleSwapSelection() {
		if (selectedSwapSlot < 0) {
			return;
		}
		if (!Objects.equals(swapSelectionMode, getActiveMode())
				|| swapSelectionSide != getActiveSide()
				|| selectedSwapSlot >= getActiveLaneCount()) {
			clearSwapSelectionInternal();
		}
	}

	private static void ensureExplicitSideModes(RandomTrainerConfig rtc) {
		final ArrangementMode m1 = rtc.getArrangementMode(0);
		final ArrangementMode m2 = rtc.getArrangementMode(1);
		rtc.setArrangementMode(ArrangementMode.OFF);
		rtc.setArrangementMode1P(m1);
		rtc.setArrangementMode2P(m2);
	}

	private static void adaptScratchChange(
			RandomTrainerConfig rtc, Mode mode, boolean prevScratch, boolean nextScratch) {
		rtc.setIncludeScratch(nextScratch);
		rtc.setGroupColor1P(false);
		rtc.setGroupColor2P(false);
		rtc.setLockRandom1P(false);
		rtc.setLockRandom2P(false);
		rtc.setPendingManualOnce1P(false);
		rtc.setPendingManualOnce2P(false);
		if (mode == null) {
			return;
		}
		for (int s = 0; s < 2; s++) {
			final Mode sideMode = evaluationModeForSide(mode, s);
			if (sideMode == null || s >= sideMode.player) {
				continue;
			}
			final int keysPerSide = sideMode.key / sideMode.player;
			final int oldLen = FixedLaneShuffleModifier.expectedKeyCount(sideMode, s, prevScratch);
			final int newLen = FixedLaneShuffleModifier.expectedKeyCount(sideMode, s, nextScratch);
			if (oldLen == newLen) {
				continue;
			}
			final int startKey = keysPerSide * s;
			final int[] oldFixed = rtc.getFixedLanes(s);
			final int[] oldLocks = rtc.getLockedPositions(s);
			if (nextScratch && !prevScratch) {
				final int[] nonScratchPos = new int[oldLen];
				int p = 0;
				for (int k = 0; k < keysPerSide; k++) {
					if (!sideMode.isScratchKey(startKey + k)) {
						nonScratchPos[p++] = k;
					}
				}
				if (FixedLaneShuffleModifier.isValidPermutation(oldFixed, oldLen)) {
					final int[] adapted = new int[newLen];
					int pi = 0;
					for (int k = 0; k < keysPerSide; k++) {
						if (sideMode.isScratchKey(startKey + k)) {
							adapted[k] = k;
						} else {
							adapted[k] = nonScratchPos[oldFixed[pi++]];
						}
					}
					rtc.setFixedLanes(s, adapted);
				}
				if (oldLocks != null && oldLocks.length == oldLen) {
					final int[] adaptedLocks = new int[newLen];
					Arrays.fill(adaptedLocks, -1);
					int pi = 0;
					for (int k = 0; k < keysPerSide; k++) {
						if (!sideMode.isScratchKey(startKey + k)) {
							final int target = oldLocks[pi++];
							if (target >= 0 && target < oldLen) {
								adaptedLocks[k] = nonScratchPos[target];
							}
						}
					}
					rtc.setLockedPositions(s, hasAnyLock(adaptedLocks) ? adaptedLocks : null);
				}
			} else if (!nextScratch && prevScratch) {
				final int[] fullToPlayable = new int[oldLen];
				Arrays.fill(fullToPlayable, -1);
				int p = 0;
				for (int k = 0; k < keysPerSide; k++) {
					if (!sideMode.isScratchKey(startKey + k)) {
						fullToPlayable[k] = p++;
					}
				}
				if (FixedLaneShuffleModifier.isValidPermutation(oldFixed, oldLen)) {
					boolean scratchFixedInPlace = true;
					for (int k = 0; k < keysPerSide; k++) {
						if (sideMode.isScratchKey(startKey + k) && oldFixed[k] != k) {
							scratchFixedInPlace = false;
							break;
						}
					}
					if (scratchFixedInPlace) {
						final int[] stripped = new int[newLen];
						int pi = 0;
						boolean valid = true;
						for (int k = 0; k < keysPerSide; k++) {
							if (!sideMode.isScratchKey(startKey + k)) {
								final int mapped = fullToPlayable[oldFixed[k]];
								if (mapped < 0) {
									valid = false;
									break;
								}
								stripped[pi++] = mapped;
							}
						}
						rtc.setFixedLanes(s, valid && FixedLaneShuffleModifier.isValidPermutation(stripped, newLen)
								? stripped : null);
					} else {
						rtc.setFixedLanes(s, null);
					}
				}
				if (oldLocks != null && oldLocks.length == oldLen) {
					final int[] strippedLocks = new int[newLen];
					Arrays.fill(strippedLocks, -1);
					int pi = 0;
					boolean compatible = true;
					for (int k = 0; k < keysPerSide; k++) {
						if (!sideMode.isScratchKey(startKey + k)) {
							final int target = oldLocks[k];
							if (target >= 0) {
								if (target >= oldLen || fullToPlayable[target] < 0) {
									compatible = false;
									break;
								}
								strippedLocks[pi] = fullToPlayable[target];
							}
							pi++;
						}
					}
					rtc.setLockedPositions(s, compatible && hasAnyLock(strippedLocks) ? strippedLocks : null);
				}
			}
		}
	}

	private int getMaxLaneCountForActiveMode() {
		final Mode mode = getActiveMode();
		final boolean incScratch = getConfig().isIncludeScratch();
		int max = FixedLaneShuffleModifier.expectedKeyCount(mode, 0, incScratch);
		if (mode.player == 2) {
			max = Math.max(max, FixedLaneShuffleModifier.expectedKeyCount(mode, 1, incScratch));
		}
		return max;
	}

	private static Bar safeSelectedBar(MusicSelector selector) {
		if (selector == null) {
			return null;
		}
		try {
			final Bar direct = selector.getSelectedBar();
			if (direct != null) {
				return direct;
			}
		} catch (RuntimeException ignored) {
		}
		try {
			final BarManager manager = selector.getBarManager();
			return manager != null ? manager.getSelected() : null;
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	private static boolean hasRestrictedCourseConstraint(CourseData course) {
		if (course == null || course.getConstraint() == null) {
			return false;
		}
		for (CourseDataConstraint constraint : course.getConstraint()) {
			if (constraint == CourseDataConstraint.CLASS || constraint == CourseDataConstraint.MIRROR) {
				return true;
			}
		}
		return false;
	}

	private static int[] identityPermutation(int laneCount) {
		final int[] perm = new int[laneCount];
		for (int i = 0; i < laneCount; i++) {
			perm[i] = i;
		}
		return perm;
	}

	private static boolean isIdentity(int[] perm) {
		for (int i = 0; i < perm.length; i++) {
			if (perm[i] != i) {
				return false;
			}
		}
		return true;
	}

	private static boolean hasAnyLock(int[] locks) {
		if (locks == null) {
			return false;
		}
		for (int v : locks) {
			if (v >= 0) {
				return true;
			}
		}
		return false;
	}

	private static int countLockedSlots(int[] locks) {
		if (locks == null) {
			return 0;
		}
		int count = 0;
		for (int v : locks) {
			if (v >= 0) {
				count++;
			}
		}
		return count;
	}

	private static int normalizeSide(int side) {
		return side == 1 ? 1 : 0;
	}

	private static String sideLabel(int side) {
		return side == 1 ? "2P" : "1P";
	}

	private void setStatus(String message, boolean error) {
		this.statusMessage = message != null ? message : "";
		this.statusError = error;
	}
}
