package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.badlogic.gdx.graphics.Color;

import bms.model.Mode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlayProvenance;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.BarSorter;
import bms.player.beatoraja.select.MusicSelectCommand;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.select.bar.TableBar;
import bms.player.beatoraja.skin.SkinType;

/**
 * Pure-Java, headless-testable controller for the unified native ESC in-game menu.
 *
 * <p>Owns navigation views ({@code ROOT}, {@code PLAY_SETTINGS}, {@code SKIN_SETTINGS},
 * {@code PRESETS}, {@code PLAYER_PROFILE}), 4-tier setting edits, custom presets (1-3),
 * {@code PENDING_RESTART} player-profile switching UX, and pre-play/modal controller navigation.
 */
public final class InGameMenuController {

	public static final String SUBLAYER_PLAY_SETTINGS = "play-settings";
	public static final String SUBLAYER_RANDOM_TRAINER = InGameMenuState.SUBLAYER_RANDOM_TRAINER;
	public static final String SUBLAYER_SKIN_SETTINGS = SkinSettingsController.SUBLAYER_ID;
	public static final String SUBLAYER_PRESETS = "presets";
	public static final String SUBLAYER_SYSTEM_SETTINGS = InGameMenuState.SUBLAYER_SYSTEM_SETTINGS;
	public static final String SUBLAYER_PLAYER_PROFILE = "player-profile";
	public static final String SUBLAYER_LIBRARY = "library";
	public static final String SUBLAYER_MODS = "mods";

	public static final List<Mode> SELECTABLE_MODES = List.of(
			Mode.BEAT_7K,
			Mode.BEAT_5K,
			Mode.BEAT_14K,
			Mode.BEAT_10K,
			Mode.POPN_9K,
			Mode.KEYBOARD_24K,
			Mode.KEYBOARD_24K_DOUBLE);

	public enum View {
		ROOT(null, "主菜单"),
		PLAY_SETTINGS(SUBLAYER_PLAY_SETTINGS, "游玩设置"),
		RANDOM_TRAINER(SUBLAYER_RANDOM_TRAINER, "随机与训练"),
		SKIN_SETTINGS(SUBLAYER_SKIN_SETTINGS, "皮肤设置"),
		PRESETS(SUBLAYER_PRESETS, "自定义预设"),
		SYSTEM_SETTINGS(SUBLAYER_SYSTEM_SETTINGS, "系统设置"),
		PLAYER_PROFILE(SUBLAYER_PLAYER_PROFILE, "切换玩家"),
		LIBRARY(SUBLAYER_LIBRARY, "曲库与工具"),
		MODS(SUBLAYER_MODS, "MOD / 插件");

		private final String subLayerId;
		private final String title;

		View(String subLayerId, String title) {
			this.subLayerId = subLayerId;
			this.title = title;
		}

		public String subLayerId() {
			return subLayerId;
		}

		public String title() {
			return title;
		}

		public static View fromSubLayerId(String id) {
			if (id == null) {
				return ROOT;
			}
			for (View v : values()) {
				if (id.equals(v.subLayerId)) {
					return v;
				}
			}
			return ROOT;
		}
	}

	public enum RootActionId {
		RESUME,
		RESTART_PLAY,
		ABORT_PLAY,
		LIBRARY,
		PLAY_SETTINGS,
		RANDOM_TRAINER,
		SKIN_SETTINGS,
		PRESETS,
		SYSTEM_SETTINGS,
		MODS,
		PLAYER_PROFILE,
		QUIT_GAME,
		HOTKEY_SETTINGS
	}

	public record RootAction(RootActionId id, String label, boolean enabled, String hint) {
	}

	public enum LibraryActionId {
		SORT_RECENT_PLAYED,
		CYCLE_SORT,
		LOOKUP_TABLES_AND_COURSES,
		SCAN_ALL_SONGS,
		REFRESH_CURRENT_TABLE
	}

	public record LibraryAction(LibraryActionId id, String label, boolean enabled, String hint) {
	}

	public enum SettingGroup {
		SPEED_AND_COVER("速度与遮挡", List.of(
				PlaySettingKey.HISPEED,
				PlaySettingKey.DURATION,
				PlaySettingKey.FIX_HISPEED,
				PlaySettingKey.HISPEED_MARGIN,
				PlaySettingKey.LANECOVER,
				PlaySettingKey.ENABLE_LANECOVER,
				PlaySettingKey.LIFT,
				PlaySettingKey.ENABLE_LIFT,
				PlaySettingKey.HIDDEN,
				PlaySettingKey.ENABLE_HIDDEN,
				PlaySettingKey.CONSTANT,
				PlaySettingKey.CONSTANT_FADEIN_TIME,
				PlaySettingKey.NOTE_VISIBILITY,
				PlaySettingKey.HISPEED_AUTO_ADJUST)),
		JUDGE_AND_TIMING("判定与时间", List.of(
				PlaySettingKey.JUDGETIMING,
				PlaySettingKey.AUTO_JUDGETIMING)),
		CONTROLS_AND_ABORT("操作与中止", List.of(
				PlaySettingKey.ESC_ABORT_PRESS_DURATION,
				PlaySettingKey.LANECOVER_MARGIN_LOW,
				PlaySettingKey.LANECOVER_MARGIN_HIGH,
				PlaySettingKey.LANECOVER_SWITCH_DURATION,
				PlaySettingKey.ANALOG_SCRATCH_HISPEED));

		private final String label;
		private final List<PlaySettingKey> keys;

		SettingGroup(String label, List<PlaySettingKey> keys) {
			this.label = label;
			this.keys = keys;
		}

		public String label() {
			return label;
		}

		public List<PlaySettingKey> keys() {
			return keys;
		}
	}

	public record SettingRow(
			PlaySettingKey key,
			SettingGroup group,
			String label,
			String formattedValue,
			Object effectiveValue,
			SettingTier sourceTier,
			SettingTier saveTarget,
			ApplyTiming applyTiming,
			boolean hasSessionOverride,
			boolean hasSkinOverride,
			boolean hasModeOverride,
			boolean hasGlobalOverride) {
		public boolean isEditableAtTarget() {
			return saveTarget != null;
		}
	}

	public record PresetRow(int slot, String name, boolean empty, int keyCount, String summary) {
	}

	private static final String[] FIX_HISPEED_LABELS = { "OFF", "START BPM", "MAX BPM", "MAIN BPM", "MIN BPM" };
	private static final String[] NOTE_VISIBILITY_LABELS = { "全部显示", "仅隐藏普通音符", "隐藏长条", "全隐藏" };
	private static final SettingTier[] DEFAULT_SAVE_TARGETS = {
			SettingTier.MODE, SettingTier.SESSION, SettingTier.SKIN
	};
	private static final SettingTier[] EXPLICIT_EDIT_TARGETS = {
			null, SettingTier.GLOBAL, SettingTier.MODE, SettingTier.SKIN, SettingTier.SESSION
	};
	private static final SettingTier[] PRESET_APPLY_TARGETS = {
			SettingTier.MODE, SettingTier.SKIN, SettingTier.SESSION, SettingTier.GLOBAL
	};

	private final MainController main;
	private final SkinSettingsController skinSettingsController;
	private final RandomTrainerMenuController randomTrainerMenuController;
	private final ModMenuRegistry modMenuRegistry = new ModMenuRegistry();

	private View currentView = View.ROOT;
	private Mode selectedMode = Mode.BEAT_7K;
	private SettingTier explicitEditTarget = null; // null = follow resolved saveTarget
	private SettingTier presetApplyTarget = SettingTier.MODE;
	private int focusedIndex;
	private boolean focusChanged = true;
	private boolean adjustMode;
	private String selectedModId;
	private long modSessionEpoch;
	private String statusMessage = "";
	private boolean statusError;
	private boolean dirty = true;

	public InGameMenuController(MainController main) {
		this(main, new SkinSettingsController(main));
	}

	public InGameMenuController(MainController main, SkinSettingsController skinSettingsController) {
		this(main, skinSettingsController, new RandomTrainerMenuController(main));
	}

	InGameMenuController(MainController main, SkinSettingsController skinSettingsController,
			RandomTrainerMenuController randomTrainerMenuController) {
		this.main = Objects.requireNonNull(main, "main");
		this.skinSettingsController = Objects.requireNonNull(skinSettingsController, "skinSettingsController");
		this.randomTrainerMenuController = Objects.requireNonNull(randomTrainerMenuController, "randomTrainerMenuController");
		final InGameMenuState state = main.getInGameMenuState();
		if (state != null) {
			state.setSubLayerPopListener(this::onSubLayerPopped);
			state.setBackInterceptor(this::consumePendingBackInteraction);
		}
	}

	public SkinSettingsController getSkinSettingsController() {
		return skinSettingsController;
	}

	public RandomTrainerMenuController getRandomTrainerMenuController() {
		return randomTrainerMenuController;
	}

	public SystemSettingsController getSystemSettingsController() {
		return main.getSystemSettingsController();
	}

	public ModMenuRegistry getModMenuRegistry() {
		return modMenuRegistry;
	}

	public String getSelectedModId() {
		return selectedModId;
	}

	public long getModSessionEpoch() {
		return modSessionEpoch;
	}

	public boolean openModDetail(String modId) {
		if (modId == null || modId.isBlank() || modMenuRegistry.findById(modId) == null) {
			return false;
		}
		selectedModId = modId;
		modSessionEpoch++;
		dirty = true;
		return true;
	}

	public boolean closeModDetail() {
		if (selectedModId == null) {
			return false;
		}
		selectedModId = null;
		modSessionEpoch++;
		dirty = true;
		return true;
	}

	private void clearModDetailAndBumpEpoch() {
		selectedModId = null;
		modSessionEpoch++;
	}

	public boolean isLightMenuTheme() {
		final PlayerConfig player = main.getPlayerConfig();
		return player != null && player.isLightMenuTheme();
	}

	public boolean setLightMenuTheme(boolean light) {
		if (PreviewGuard.blocks("menu theme")) {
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
		final String backup = player.getMenuTheme();
		final String next = light ? "LIGHT" : "DARK";
		if (backup.equals(next)) {
			return false;
		}
		player.setMenuTheme(next);
		if (!PlayerConfig.writeWithResult(config.getPlayerpath(), player)) {
			player.setMenuTheme(backup);
			setStatus("保存菜单主题失败，已还原修改", true);
			dirty = true;
			return false;
		}
		setStatus(light ? "菜单主题已切换为亮色 (Light)" : "菜单主题已切换为暗色 (Dark)", false);
		dirty = true;
		return true;
	}

	public boolean toggleMenuTheme() {
		return setLightMenuTheme(!isLightMenuTheme());
	}

	public View getCurrentView() {
		syncViewFromMenuState();
		return currentView;
	}

	public int getFocusedIndex() {
		return focusedIndex;
	}

	public boolean isAdjustMode() {
		return adjustMode;
	}

	public String getStatusMessage() {
		return statusMessage;
	}

	public boolean isStatusError() {
		return statusError;
	}

	public boolean consumeDirty() {
		boolean wasDirty = dirty;
		dirty = false;
		if (currentView == View.SYSTEM_SETTINGS && main.getSystemSettingsController().consumeDirty()) {
			wasDirty = true;
		}
		if (currentView == View.RANDOM_TRAINER && randomTrainerMenuController.consumeDirty()) {
			wasDirty = true;
		}
		return wasDirty;
	}

	public boolean consumeFocusChanged() {
		final boolean wasChanged = focusChanged;
		focusChanged = false;
		return wasChanged;
	}

	public void markDirty() {
		dirty = true;
	}

	/**
	 * Called by {@link MainController} whenever the unified menu transitions between
	 * {@link MenuInputMode#CLOSED}, {@link MenuInputMode#MODAL}, and {@link MenuInputMode#LIVE_PLAY_MENU}.
	 */
	public void onMenuModeChanged(MenuInputMode nextMode) {
		setAdjustMode(false);
		randomTrainerMenuController.cancelSwapSelection();
		clearModDetailAndBumpEpoch();
		focusedIndex = 0;
		focusChanged = true;
		if (nextMode != null && nextMode.isOpen()) {
			currentView = View.ROOT;
			syncInitialMode();
			clearStatus();
		} else {
			if (skinSettingsController.hasUnsavedOffsetEdits()) {
				skinSettingsController.cancel();
			}
			currentView = View.ROOT;
		}
		dirty = true;
	}

	private void onSubLayerPopped(String popped) {
		if (SUBLAYER_SKIN_SETTINGS.equals(popped) && skinSettingsController.hasUnsavedOffsetEdits()) {
			skinSettingsController.cancel();
		}
		if (SUBLAYER_RANDOM_TRAINER.equals(popped)) {
			randomTrainerMenuController.cancelSwapSelection();
		}
		if (SUBLAYER_MODS.equals(popped)) {
			clearModDetailAndBumpEpoch();
		}
		setAdjustMode(false);
		syncViewFromMenuState();
		focusedIndex = 0;
		focusChanged = true;
		dirty = true;
	}

	private void syncViewFromMenuState() {
		final InGameMenuState state = main.getInGameMenuState();
		if (state == null || !state.isOpen()) {
			currentView = View.ROOT;
			return;
		}
		currentView = View.fromSubLayerId(state.getTopSubLayer());
	}

	private void syncInitialMode() {
		final MainState current = main.getCurrentState();
		if (current instanceof BMSPlayer play) {
			final Mode playMode = RandomTrainerMenuController.safePlayMode(play);
			if (playMode != null) {
				selectedMode = HierarchicalSettingsConfig.canonicalMode(playMode);
				return;
			}
		}
		if (current instanceof MusicSelector selector) {
			final Mode selectorMode = RandomTrainerMenuController.resolveSelectorMode(
					selector, main.getPlayerResource());
			if (selectorMode != null) {
				selectedMode = HierarchicalSettingsConfig.canonicalMode(selectorMode);
				return;
			}
		}
		final PlayerResource resource = main.getPlayerResource();
		if (resource != null && resource.getBMSModel() != null && resource.getBMSModel().getMode() != null) {
			selectedMode = HierarchicalSettingsConfig.canonicalMode(resource.getBMSModel().getMode());
		}
	}

	// ---- View navigation -----------------------------------------------------------------------

	public void openView(View target) {
		final View resolved = target != null ? target : View.ROOT;
		final InGameMenuState state = main.getInGameMenuState();
		if (state == null || !state.isOpen()) {
			return;
		}
		if (currentView == View.SKIN_SETTINGS && resolved != View.SKIN_SETTINGS
				&& skinSettingsController.hasUnsavedOffsetEdits()) {
			skinSettingsController.cancel();
		}
		if (currentView == View.RANDOM_TRAINER && resolved != View.RANDOM_TRAINER) {
			randomTrainerMenuController.cancelSwapSelection();
		}
		if (currentView == View.MODS || resolved == View.MODS) {
			clearModDetailAndBumpEpoch();
		}
		setAdjustMode(false);
		clearStatus();
		// Normalize sub-layer stack: ROOT = depth 1, any tab = depth 2.
		while (state.getTopSubLayer() != null) {
			state.popSubLayer();
		}
		if (resolved == View.ROOT) {
			state.setDraggablePanelActive(false);
			currentView = View.ROOT;
		} else {
			state.pushSubLayer(resolved.subLayerId());
			currentView = resolved;
			if (resolved == View.SKIN_SETTINGS) {
				state.setDraggablePanelActive(true);
				skinSettingsController.refresh();
			} else {
				state.setDraggablePanelActive(false);
				if (resolved == View.PLAY_SETTINGS) {
					syncInitialMode();
				} else if (resolved == View.RANDOM_TRAINER) {
					randomTrainerMenuController.onOpened();
				} else if (resolved == View.SYSTEM_SETTINGS) {
					main.getSystemSettingsController().onOpened();
				}
			}
		}
		focusedIndex = 0;
		focusChanged = true;
		dirty = true;
	}

	public void openSkinSettings() {
		openView(View.SKIN_SETTINGS);
	}

	private boolean consumePendingBackInteraction() {
		if (adjustMode) {
			setAdjustMode(false);
			dirty = true;
			return true;
		}
		if (getCurrentView() == View.MODS && closeModDetail()) {
			return true;
		}
		if (getCurrentView() == View.RANDOM_TRAINER && randomTrainerMenuController.cancelSwapSelection()) {
			dirty = true;
			return true;
		}
		return false;
	}

	/**
	 * Exits adjust mode or pending lane swap selection first; otherwise peels strictly 1 layer via
	 * {@link InGameMenuState#handleBack()}.
	 */
	public InGameMenuState.EscLayerResult handleBackAction() {
		if (consumePendingBackInteraction()) {
			return InGameMenuState.EscLayerResult.NONE;
		}
		if (currentView == View.SKIN_SETTINGS && skinSettingsController.hasUnsavedOffsetEdits()) {
			skinSettingsController.cancel();
		}
		final InGameMenuState state = main.getInGameMenuState();
		if (state == null) {
			return InGameMenuState.EscLayerResult.NONE;
		}
		final InGameMenuState.EscLayerResult result = state.handleBack();
		syncViewFromMenuState();
		focusedIndex = 0;
		focusChanged = true;
		dirty = true;
		return result;
	}

	public void closeMenu() {
		if (skinSettingsController.hasUnsavedOffsetEdits()) {
			skinSettingsController.cancel();
		}
		randomTrainerMenuController.cancelSwapSelection();
		clearModDetailAndBumpEpoch();
		setAdjustMode(false);
		final InGameMenuState state = main.getInGameMenuState();
		if (state != null) {
			state.close();
		}
		currentView = View.ROOT;
		focusedIndex = 0;
		focusChanged = true;
		dirty = true;
	}

	// ---- Screen metadata & ROOT actions --------------------------------------------------------

	public String getScreenTitle() {
		final MainState current = main.getCurrentState();
		if (current instanceof BMSPlayer play) {
			return switch (play.getState()) {
				case BMSPlayer.STATE_PRELOAD, BMSPlayer.STATE_READY -> "开局前菜单";
				case BMSPlayer.STATE_PRACTICE -> "练习模式菜单";
				default -> "游玩中菜单";
			};
		}
		if (current instanceof MusicSelector) {
			return "选曲菜单";
		}
		if (current instanceof MusicResult) {
			return "单曲结算菜单";
		}
		if (current instanceof CourseResult) {
			return "段位结算菜单";
		}
		return "系统菜单";
	}

	public List<RootAction> getRootActions() {
		final MainState current = main.getCurrentState();
		final List<RootAction> actions = new ArrayList<>();
		final boolean canSkin = current != null && current.canSwitchSkinFromMenu();
		final String pendingHint = isPendingRestartSwitch() ? "重启生效: " + getPendingPlayerSwitchId() : "";
		final String randomTrainerHint = buildRandomTrainerRootHint();
		final String modsHint = buildModsRootHint();

		if (current instanceof BMSPlayer play) {
			final boolean canRestart = play.canRestartFromInGameMenu();
			actions.add(new RootAction(RootActionId.RESUME, "继续游玩", true, "ESC"));
			actions.add(new RootAction(RootActionId.RESTART_PLAY, "重新开始本曲", canRestart,
					canRestart ? "" : "当前模式不支持重开"));
			actions.add(new RootAction(RootActionId.ABORT_PLAY, "返回选曲 / 结束本局", true, "长按ESC"));
			actions.add(new RootAction(RootActionId.PLAY_SETTINGS, "游玩设置", true, "4层设置"));
			actions.add(new RootAction(RootActionId.RANDOM_TRAINER, "随机与训练", true, randomTrainerHint));
			actions.add(new RootAction(RootActionId.SKIN_SETTINGS, "皮肤设置", canSkin,
					canSkin ? "可拖动浮窗" : "当前不可切换"));
			actions.add(new RootAction(RootActionId.HOTKEY_SETTINGS, "快捷键菜单", true, ""));
			actions.add(new RootAction(RootActionId.PRESETS, "自定义预设 (1-3)", true, ""));
			actions.add(new RootAction(RootActionId.SYSTEM_SETTINGS, "系统设置", true, "显示、音频、输入设备、性能监控与按键配置"));
			actions.add(new RootAction(RootActionId.MODS, "MOD / 插件", true, modsHint));
			actions.add(new RootAction(RootActionId.PLAYER_PROFILE, "切换玩家", true, pendingHint));
		} else if (current instanceof MusicSelector) {
			actions.add(new RootAction(RootActionId.RESUME, "继续选曲", true, "ESC"));
			actions.add(new RootAction(RootActionId.LIBRARY, "曲库与工具", true, "最近游玩 / 反查 / 扫描 / 刷新表"));
			actions.add(new RootAction(RootActionId.PLAY_SETTINGS, "游玩设置", true, "4层设置"));
			actions.add(new RootAction(RootActionId.RANDOM_TRAINER, "随机与训练", true, randomTrainerHint));
			actions.add(new RootAction(RootActionId.SKIN_SETTINGS, "皮肤设置", canSkin,
					canSkin ? "可拖动浮窗" : "当前不可切换"));
			actions.add(new RootAction(RootActionId.HOTKEY_SETTINGS, "快捷键菜单", true, ""));
			actions.add(new RootAction(RootActionId.PRESETS, "自定义预设 (1-3)", true, ""));
			actions.add(new RootAction(RootActionId.SYSTEM_SETTINGS, "系统设置", true, "显示、音频、输入设备、性能监控与按键配置"));
			actions.add(new RootAction(RootActionId.MODS, "MOD / 插件", true, modsHint));
			actions.add(new RootAction(RootActionId.PLAYER_PROFILE, "切换玩家", true, pendingHint));
			actions.add(new RootAction(RootActionId.QUIT_GAME, "退出游戏", true, ""));
		} else {
			actions.add(new RootAction(RootActionId.RESUME, "继续结算", true, "ESC"));
			actions.add(new RootAction(RootActionId.PLAY_SETTINGS, "游玩设置", true, "4层设置"));
			actions.add(new RootAction(RootActionId.RANDOM_TRAINER, "随机与训练", true, randomTrainerHint));
			actions.add(new RootAction(RootActionId.SKIN_SETTINGS, "皮肤设置", canSkin,
					canSkin ? "可拖动浮窗" : "当前不可切换"));
			actions.add(new RootAction(RootActionId.HOTKEY_SETTINGS, "快捷键菜单", true, ""));
			actions.add(new RootAction(RootActionId.PRESETS, "自定义预设 (1-3)", true, ""));
			actions.add(new RootAction(RootActionId.SYSTEM_SETTINGS, "系统设置", true, "显示、音频、输入设备、性能监控与按键配置"));
			actions.add(new RootAction(RootActionId.MODS, "MOD / 插件", true, modsHint));
			actions.add(new RootAction(RootActionId.PLAYER_PROFILE, "切换玩家", true, pendingHint));
			actions.add(new RootAction(RootActionId.QUIT_GAME, "退出游戏", true, ""));
		}
		return actions;
	}

	private String buildModsRootHint() {
		final int count = modMenuRegistry.getLoadedMods().size();
		return count > 0 ? "已加载 " + count + " 个扩展" : "未检测到外部插件";
	}

	private String buildRandomTrainerRootHint() {
		final PlayProvenance provenance = randomTrainerMenuController.previewProvenance();
		if (provenance.source() == PlayProvenance.Source.TRAINING) {
			return "训练中 · 不计成绩";
		}
		final RandomTrainerConfig rtc = randomTrainerMenuController.getConfig();
		if (!rtc.isDefaultInactive() || provenance.source() != PlayProvenance.Source.STANDARD) {
			return "已启用";
		}
		return "固定/条件随机与变速判定训练";
	}

	public boolean executeRootAction(RootActionId id) {
		if (id == null) {
			return false;
		}
		final MainState current = main.getCurrentState();
		switch (id) {
			case RESUME -> {
				closeMenu();
				return true;
			}
			case RESTART_PLAY -> {
				if (current instanceof BMSPlayer play && play.canRestartFromInGameMenu()) {
					closeMenu();
					return play.restartFromInGameMenu();
				}
				setStatus("当前模式或状态下无法重新开始本曲", true);
				return false;
			}
			case ABORT_PLAY -> {
				if (current instanceof BMSPlayer play) {
					closeMenu();
					play.stopPlay();
					return true;
				}
				return false;
			}
			case LIBRARY -> {
				if (!(current instanceof MusicSelector)) {
					setStatus("曲库与工具仅在选曲界面可用", true);
					return false;
				}
				openView(View.LIBRARY);
				return true;
			}
			case PLAY_SETTINGS -> {
				openView(View.PLAY_SETTINGS);
				return true;
			}
			case RANDOM_TRAINER -> {
				openView(View.RANDOM_TRAINER);
				return true;
			}
			case SKIN_SETTINGS -> {
				if (current == null || !current.canSwitchSkinFromMenu()) {
					setStatus("当前界面无法打开皮肤设置", true);
					return false;
				}
				openView(View.SKIN_SETTINGS);
				return true;
			}
			case PRESETS -> {
				openView(View.PRESETS);
				return true;
			}
			case SYSTEM_SETTINGS -> {
				main.getSystemSettingsController().onOpened();
				openView(View.SYSTEM_SETTINGS);
				return true;
			}
			case MODS -> {
				openView(View.MODS);
				return true;
			}
			case PLAYER_PROFILE -> {
				openView(View.PLAYER_PROFILE);
				return true;
			}
			case HOTKEY_SETTINGS -> {
				main.toggleHotkeyMenu();
				return true;
			}
			case QUIT_GAME -> {
				main.requestExitFromInGameMenu();
				return true;
			}
		}
		return false;
	}

	// ---- LIBRARY (MusicSelect-only Song Library Tools) -----------------------------------------

	public List<LibraryAction> getLibraryActions() {
		final List<LibraryAction> actions = new ArrayList<>(5);
		final MainState current = main.getCurrentState();
		final MusicSelector selector = current instanceof MusicSelector ms ? ms : null;
		final PlayerConfig player = main.getPlayerConfig();
		final String currentSortId = player != null && player.getSortid() != null
				? player.getSortid() : BarSorter.TITLE.name();
		final boolean recentActive = BarSorter.RECENT_PLAYED.name().equals(currentSortId);
		final BarManager barManager = selector != null ? selector.getBarManager() : null;
		final Bar selected = barManager != null ? barManager.getSelected() : null;
		final boolean hasSelectedSong = selected instanceof SongBar sb && sb.getSongData() != null;
		final TableBar enclosing = barManager != null ? barManager.findEnclosingTableBar(selected) : null;
		final boolean localRefresh = enclosing == null && barManager != null && barManager.canHandleLocalTableUpdate(selected);
		final boolean canRefreshTable = enclosing != null || localRefresh;
		final String refreshHint = enclosing != null
				? (enclosing.getTitle() != null && !enclosing.getTitle().isBlank() ? enclosing.getTitle() : "当前难度表")
				: (localRefresh ? "本地难度表" : "请先进入或选中难度表");

		actions.add(new LibraryAction(
				LibraryActionId.SORT_RECENT_PLAYED,
				"最近游玩排序",
				selector != null && player != null,
				recentActive ? "当前已启用" : "按最近游玩降序"));
		actions.add(new LibraryAction(
				LibraryActionId.CYCLE_SORT,
				"切换排序方式",
				selector != null && player != null,
				currentSortId));
		actions.add(new LibraryAction(
				LibraryActionId.LOOKUP_TABLES_AND_COURSES,
				"难度表 / 段位反查",
				hasSelectedSong,
				hasSelectedSong ? "查看所属难度表与段位" : "请先选中谱面"));
		actions.add(new LibraryAction(
				LibraryActionId.SCAN_ALL_SONGS,
				"全根增量扫描曲库",
				selector != null,
				"仅更新有变更的曲目"));
		actions.add(new LibraryAction(
				LibraryActionId.REFRESH_CURRENT_TABLE,
				"刷新当前难度表",
				canRefreshTable,
				refreshHint));
		return actions;
	}

	public boolean executeLibraryAction(LibraryActionId id) {
		if (id == null) {
			return false;
		}
		if (!(main.getCurrentState() instanceof MusicSelector selector)) {
			setStatus("曲库与工具仅在选曲界面可用", true);
			dirty = true;
			return false;
		}
		final PlayerConfig player = main.getPlayerConfig();
		final BarManager barManager = selector.getBarManager();
		switch (id) {
			case SORT_RECENT_PLAYED -> {
				if (player == null) {
					return false;
				}
				player.setSortid(BarSorter.RECENT_PLAYED.name());
				final boolean saved = persistPlayerConfig();
				if (barManager != null) {
					barManager.updateBar();
				}
				setStatus(saved ? "已启用最近游玩排序 (RECENT_PLAYED)" : "已切换为最近游玩排序（保存配置失败）", !saved);
				dirty = true;
				return true;
			}
			case CYCLE_SORT -> {
				if (player == null) {
					return false;
				}
				player.cycleBarSorter(1);
				final String nextSort = player.getSortid() != null ? player.getSortid() : BarSorter.TITLE.name();
				final boolean saved = persistPlayerConfig();
				if (barManager != null) {
					barManager.updateBar();
				}
				setStatus(saved ? "当前排序：" + nextSort : "当前排序：" + nextSort + "（保存配置失败）", !saved);
				dirty = true;
				return true;
			}
			case LOOKUP_TABLES_AND_COURSES -> {
				final Bar selected = barManager != null ? barManager.getSelected() : null;
				if (!(selected instanceof SongBar sb) || sb.getSongData() == null) {
					setStatus("请先选中一首谱面再反查", true);
					dirty = true;
					return false;
				}
				closeMenu();
				selector.execute(MusicSelectCommand.SHOW_TABLES_CONTAINING_SONG);
				return true;
			}
			case SCAN_ALL_SONGS -> {
				closeMenu();
				main.updateSong(null);
				return true;
			}
			case REFRESH_CURRENT_TABLE -> {
				final Bar selected = barManager != null ? barManager.getSelected() : null;
				final TableBar enclosing = barManager != null ? barManager.findEnclosingTableBar(selected) : null;
				final boolean localRefresh = enclosing == null && barManager != null
						&& barManager.canHandleLocalTableUpdate(selected);
				if (enclosing == null && !localRefresh) {
					setStatus("请先进入或选中难度表", true);
					dirty = true;
					return false;
				}
				closeMenu();
				if (enclosing != null) {
					main.updateTable(enclosing);
				} else {
					barManager.handleLocalTableUpdate(selected);
				}
				return true;
			}
		}
		return false;
	}

	// ---- PLAY_SETTINGS (4-tier hierarchical settings) ------------------------------------------

	public boolean isModeLocked() {
		return main.getCurrentState() instanceof BMSPlayer;
	}

	public Mode getActiveMode() {
		final MainState current = main.getCurrentState();
		if (current instanceof BMSPlayer play) {
			final Mode playMode = RandomTrainerMenuController.safePlayMode(play);
			if (playMode != null) {
				return HierarchicalSettingsConfig.canonicalMode(playMode);
			}
		}
		return HierarchicalSettingsConfig.canonicalMode(selectedMode);
	}

	public void setSelectedMode(Mode mode) {
		if (isModeLocked() || mode == null) {
			return;
		}
		selectedMode = HierarchicalSettingsConfig.canonicalMode(mode);
		dirty = true;
	}

	public void stepSelectedMode(int delta) {
		if (isModeLocked() || delta == 0) {
			return;
		}
		final int currentIndex = Math.max(0, SELECTABLE_MODES.indexOf(getActiveMode()));
		final int nextIndex = Math.floorMod(currentIndex + delta, SELECTABLE_MODES.size());
		selectedMode = SELECTABLE_MODES.get(nextIndex);
		dirty = true;
	}

	public String getActiveSkinPath() {
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null) {
			return null;
		}
		final MainState current = main.getCurrentState();
		if (current instanceof BMSPlayer play) {
			return SettingsResolver.skinPathFor(player, play.getActiveSkinType(), play.getActiveSkinPlaySide());
		}
		final PlaySide side = current != null ? current.getActiveSkinPlaySide() : PlaySide.P1;
		final SkinType playSkinType = SkinType.getPlaySkinType(getActiveMode(), false);
		return SettingsResolver.skinPathFor(player, playSkinType, side);
	}

	public boolean isSkinOverrideEnabled() {
		final PlayerConfig player = main.getPlayerConfig();
		final String skinPath = getActiveSkinPath();
		if (player == null || skinPath == null) {
			return false;
		}
		return player.getHierarchicalSettings().activeSkin(getActiveMode(), skinPath) != null;
	}

	public boolean setSkinOverrideEnabled(boolean enabled) {
		final PlayerConfig player = main.getPlayerConfig();
		final String skinPath = getActiveSkinPath();
		if (player == null || skinPath == null) {
			setStatus("当前模式未选择皮肤，无法切换单皮肤覆盖", true);
			return false;
		}
		final Mode mode = getActiveMode();
		final boolean changed = player.getHierarchicalSettings().setSkinOverrideEnabled(mode, skinPath, enabled);
		if (changed) {
			refreshLivePlayAll();
			if (!persistPlayerConfig()) {
				setStatus("单皮肤覆盖状态已在内存中切换，但保存到磁盘失败（请检查玩家目录权限）", true);
				dirty = true;
				return false;
			}
			setStatus(enabled ? "已开启单皮肤覆盖（仅保存在玩家档案，不改皮肤文件）" : "已关闭单皮肤覆盖（已恢复跟随上级）", false);
		} else {
			setStatus(enabled ? "单皮肤覆盖已开启" : "单皮肤覆盖已关闭", false);
		}
		dirty = true;
		return changed;
	}

	public SettingTier getDefaultSaveTarget() {
		final PlayerConfig player = main.getPlayerConfig();
		return player != null ? player.getHierarchicalSettings().getDefaultSaveTarget() : SettingTier.MODE;
	}

	public boolean setDefaultSaveTarget(SettingTier target) {
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null || target == null) {
			return false;
		}
		if (target == SettingTier.SKIN && !isSkinOverrideEnabled()) {
			setStatus("请先开启「单皮肤覆盖开关」，再将默认保存目标设为单皮肤", true);
			dirty = true;
			return false;
		}
		player.getHierarchicalSettings().setDefaultSaveTarget(target);
		if (!persistPlayerConfig()) {
			setStatus("默认保存目标已修改但保存到磁盘失败（请检查玩家目录权限）", true);
			dirty = true;
			return false;
		}
		setStatus("默认保存目标: " + formatDefaultSaveTarget(target), false);
		dirty = true;
		return true;
	}

	public void cycleDefaultSaveTarget(int delta) {
		final SettingTier current = getDefaultSaveTarget();
		int idx = 0;
		for (int i = 0; i < DEFAULT_SAVE_TARGETS.length; i++) {
			if (DEFAULT_SAVE_TARGETS[i] == current) {
				idx = i;
				break;
			}
		}
		for (int attempt = 0; attempt < DEFAULT_SAVE_TARGETS.length; attempt++) {
			idx = Math.floorMod(idx + (delta >= 0 ? 1 : -1), DEFAULT_SAVE_TARGETS.length);
			final SettingTier candidate = DEFAULT_SAVE_TARGETS[idx];
			if (candidate == SettingTier.SKIN && !isSkinOverrideEnabled()) {
				continue;
			}
			setDefaultSaveTarget(candidate);
			return;
		}
	}

	/** Explicit edit target tier; {@code null} means automatic (follow each key's {@code saveTarget}). */
	public SettingTier getExplicitEditTarget() {
		return explicitEditTarget;
	}

	public void setExplicitEditTarget(SettingTier tier) {
		if (tier == SettingTier.DEFAULT) {
			explicitEditTarget = null;
		} else {
			explicitEditTarget = tier;
		}
		setStatus("编辑目标层级: " + formatExplicitEditTarget(explicitEditTarget), false);
		dirty = true;
	}

	public void cycleExplicitEditTarget(int delta) {
		int idx = 0;
		for (int i = 0; i < EXPLICIT_EDIT_TARGETS.length; i++) {
			if (EXPLICIT_EDIT_TARGETS[i] == explicitEditTarget) {
				idx = i;
				break;
			}
		}
		idx = Math.floorMod(idx + (delta >= 0 ? 1 : -1), EXPLICIT_EDIT_TARGETS.length);
		setExplicitEditTarget(EXPLICIT_EDIT_TARGETS[idx]);
	}

	public List<SettingRow> getSettingRows() {
		final List<SettingRow> all = new ArrayList<>();
		for (SettingGroup group : SettingGroup.values()) {
			all.addAll(getSettingRows(group));
		}
		return all;
	}

	public List<SettingRow> getSettingRows(SettingGroup group) {
		final List<SettingRow> rows = new ArrayList<>();
		if (group == null || main.getPlayerConfig() == null) {
			return rows;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final Mode mode = getActiveMode();
		final String skinPath = getActiveSkinPath();
		for (PlaySettingKey key : group.keys()) {
			final ResolvedSetting<Object> r = resolver.resolve(key, mode, skinPath);
			final SettingTier effectiveSaveTarget = peekEffectiveWriteTarget(key, r, skinPath);
			rows.add(new SettingRow(
					key,
					group,
					labelFor(key),
					formatSettingValue(key, r.effectiveValue()),
					r.effectiveValue(),
					r.sourceTier(),
					effectiveSaveTarget,
					r.applyTiming(),
					r.hasSessionOverride(),
					r.hasSkinOverride(),
					r.hasModeOverride(),
					r.hasGlobalOverride()));
		}
		return rows;
	}

	public boolean toggleSetting(PlaySettingKey key) {
		if (key == null || key.type() != PlaySettingKey.Type.BOOL) {
			return false;
		}
		return stepSetting(key, 1);
	}

	public boolean stepSetting(PlaySettingKey key, int direction) {
		if (key == null || direction == 0 || main.getPlayerConfig() == null) {
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final Mode mode = getActiveMode();
		final String skinPath = getActiveSkinPath();
		final ResolvedSetting<Object> resolved = resolver.resolve(key, mode, skinPath);
		final SettingTier target = resolveEffectiveWriteTarget(key, resolved, skinPath);
		if (target == null) {
			return false;
		}
		final Object nextValue = computeSteppedValue(key, resolved.effectiveValue(), direction);
		if (nextValue == null) {
			return false;
		}
		final boolean changed = resolver.adjust(key, nextValue, target, mode, skinPath);
		if (changed) {
			applyLiveIfImmediate(key);
			if (target.isPersistent() && !persistPlayerConfig()) {
				setStatus("「" + labelFor(key) + "」已在内存中更新为 " + formatSettingValue(key, resolver.effectiveValue(key, mode, skinPath))
						+ "，但保存到磁盘失败（请检查玩家目录权限）", true);
				dirty = true;
				return false;
			}
			setStatus(labelFor(key) + " = " + formatSettingValue(key, nextValue)
					+ " [" + tierLabel(target) + " / " + timingLabel(key.applyTiming()) + "]", false);
		}
		dirty = true;
		return changed;
	}

	public boolean setSettingValue(PlaySettingKey key, Object value) {
		if (key == null || value == null || main.getPlayerConfig() == null) {
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final Mode mode = getActiveMode();
		final String skinPath = getActiveSkinPath();
		final ResolvedSetting<Object> resolved = resolver.resolve(key, mode, skinPath);
		final SettingTier target = resolveEffectiveWriteTarget(key, resolved, skinPath);
		if (target == null) {
			return false;
		}
		final Object normalized = key.normalize(value);
		if (normalized == null || key.sameValue(resolved.effectiveValue(), normalized)) {
			return false;
		}
		final boolean changed = resolver.adjust(key, normalized, target, mode, skinPath);
		if (changed) {
			applyLiveIfImmediate(key);
			if (target.isPersistent() && !persistPlayerConfig()) {
				setStatus("「" + labelFor(key) + "」已在内存中更新为 " + formatSettingValue(key, resolver.effectiveValue(key, mode, skinPath))
						+ "，但保存到磁盘失败（请检查玩家目录权限）", true);
				dirty = true;
				return false;
			}
			setStatus(labelFor(key) + " = " + formatSettingValue(key, normalized)
					+ " [" + tierLabel(target) + " / " + timingLabel(key.applyTiming()) + "]", false);
			dirty = true;
		}
		return changed;
	}

	/** Undo Session (撤销本次) for a single key. Never writes to disk. */
	public boolean undoSession(PlaySettingKey key) {
		if (key == null || main.getPlayerConfig() == null) {
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final boolean changed = resolver.undoSession(key, getActiveMode());
		if (changed) {
			applyLiveIfImmediate(key);
			setStatus("已撤销「" + labelFor(key) + "」的本局临时覆盖", false);
		} else {
			setStatus("「" + labelFor(key) + "」当前无本局临时覆盖", false);
		}
		dirty = true;
		return changed;
	}

	/** Undo Session (撤销本次) for all keys of the active mode + player-wide session. Never writes to disk. */
	public boolean undoAllSession() {
		if (main.getPlayerConfig() == null) {
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final boolean changed = resolver.undoSession(getActiveMode());
		if (changed) {
			refreshLivePlayAll();
			setStatus("已撤销当前模式的全部本局临时修改", false);
		} else {
			setStatus("当前无本局临时修改", false);
		}
		dirty = true;
		return changed;
	}

	/**
	 * Reset to Inherit (恢复跟随).
	 * <p>Strictly clears ONLY the key's actual displayed save target resolved by
	 * {@link #resolveEffectiveWriteTarget(PlaySettingKey, ResolvedSetting, String)} — both when an
	 * explicit edit target is selected and when automatic mode ({@code explicitEditTarget == null})
	 * routes saves to {@code SKIN} or {@code SESSION} via {@code defaultSaveTarget}. If that target
	 * tier has no override for {@code key}, this is a safe no-op and NEVER silently clears parent
	 * {@code MODE}/{@code GLOBAL} tiers or affects sibling skins.
	 */
	public boolean resetToInherit(PlaySettingKey key) {
		if (key == null || main.getPlayerConfig() == null) {
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final Mode mode = getActiveMode();
		final String skinPath = getActiveSkinPath();
		final ResolvedSetting<Object> resolved = resolver.resolve(key, mode, skinPath);
		final SettingTier tierToClear = resolveEffectiveWriteTarget(key, resolved, skinPath);
		if (tierToClear == null) {
			return false;
		}
		if (tierToClear == SettingTier.DEFAULT || !key.allows(tierToClear)) {
			setStatus("「" + labelFor(key) + "」已处于默认继承状态", false);
			dirty = true;
			return false;
		}

		final boolean changed = resolver.resetToInherit(key, tierToClear, mode, skinPath);
		if (!changed) {
			setStatus("「" + labelFor(key) + "」在「" + tierLabel(tierToClear) + "」层无独立覆盖，已在跟随上级", false);
			dirty = true;
			return false;
		}
		applyLiveIfImmediate(key);
		if (tierToClear.isPersistent() && !persistPlayerConfig()) {
			setStatus("「" + labelFor(key) + "」已在内存中恢复跟随，但保存到磁盘失败（请检查玩家目录权限）", true);
			dirty = true;
			return false;
		}
		final ResolvedSetting<Object> after = resolver.resolve(key, mode, skinPath);
		setStatus("「" + labelFor(key) + "」已清除「" + tierLabel(tierToClear) + "」覆盖 → 跟随 "
				+ tierLabel(after.sourceTier()) + " (" + formatSettingValue(key, after.effectiveValue()) + ")", false);
		dirty = true;
		return true;
	}

	/**
	 * Reset to Default (恢复默认) strictly scoped to the selected explicit target tier
	 * (via 4-arg {@link SettingsResolver#resetToDefault(PlaySettingKey, SettingTier, Mode, String)}),
	 * NEVER clobbering parent tiers or sibling skins.
	 */
	public boolean resetToDefault(PlaySettingKey key) {
		if (key == null || main.getPlayerConfig() == null) {
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final Mode mode = getActiveMode();
		final String skinPath = getActiveSkinPath();
		final ResolvedSetting<Object> resolved = resolver.resolve(key, mode, skinPath);
		final SettingTier target = resolveEffectiveWriteTarget(key, resolved, skinPath);
		if (target == null) {
			return false;
		}
		resolver.resetToDefault(key, target, mode, skinPath);
		applyLiveIfImmediate(key);
		if (target.isPersistent() && !persistPlayerConfig()) {
			setStatus("「" + labelFor(key) + "」已在内存中恢复默认，但保存到磁盘失败（请检查玩家目录权限）", true);
			dirty = true;
			return false;
		}
		setStatus("「" + labelFor(key) + "」已在 " + tierLabel(target) + " 层恢复默认值 ("
				+ formatSettingValue(key, key.defaultValue()) + ")", false);
		dirty = true;
		return true;
	}

	/** Read-only mirror of {@link #resolveEffectiveWriteTarget} for UI display (no status mutation). */
	private SettingTier peekEffectiveWriteTarget(PlaySettingKey key, ResolvedSetting<Object> resolved, String skinPath) {
		if (explicitEditTarget == null) {
			final SettingTier autoTarget = resolved.saveTarget();
			if (autoTarget == SettingTier.SKIN && (skinPath == null || !isSkinOverrideEnabled())) {
				return null;
			}
			return autoTarget;
		}
		if (!key.allows(explicitEditTarget)) {
			return null;
		}
		if (explicitEditTarget == SettingTier.SKIN && (skinPath == null || !isSkinOverrideEnabled())) {
			return null;
		}
		return explicitEditTarget;
	}

	/**
	 * Resolves the exact write tier. Never silently falls back to GLOBAL/MODE when an explicit edit
	 * target is selected for a key that does not support that tier.
	 */
	private SettingTier resolveEffectiveWriteTarget(PlaySettingKey key, ResolvedSetting<Object> resolved, String skinPath) {
		if (explicitEditTarget == null) {
			final SettingTier autoTarget = resolved.saveTarget();
			if (autoTarget == SettingTier.SKIN && (skinPath == null || !isSkinOverrideEnabled())) {
				setStatus("单皮肤覆盖未开启，请先开启「单皮肤覆盖开关」", true);
				dirty = true;
				return null;
			}
			return autoTarget;
		}
		if (!key.allows(explicitEditTarget)) {
			setStatus("「" + labelFor(key) + "」不支持写入「" + tierLabel(explicitEditTarget)
					+ "」层（仅支持：" + allowedTiersLabel(key) + "）", true);
			dirty = true;
			return null;
		}
		if (explicitEditTarget == SettingTier.SKIN && (skinPath == null || !isSkinOverrideEnabled())) {
			setStatus("请先开启「单皮肤覆盖开关」，再写入单皮肤层（不改皮肤文件）", true);
			dirty = true;
			return null;
		}
		return explicitEditTarget;
	}

	// ---- PRESETS (3 custom slots) --------------------------------------------------------------

	public SettingTier getPresetApplyTarget() {
		return presetApplyTarget;
	}

	public void setPresetApplyTarget(SettingTier tier) {
		if (tier != null && tier.isWritable()) {
			presetApplyTarget = tier;
			setStatus("预设应用目标层级: " + tierLabel(tier), false);
			dirty = true;
		}
	}

	public void cyclePresetApplyTarget(int delta) {
		int idx = 0;
		for (int i = 0; i < PRESET_APPLY_TARGETS.length; i++) {
			if (PRESET_APPLY_TARGETS[i] == presetApplyTarget) {
				idx = i;
				break;
			}
		}
		idx = Math.floorMod(idx + (delta >= 0 ? 1 : -1), PRESET_APPLY_TARGETS.length);
		setPresetApplyTarget(PRESET_APPLY_TARGETS[idx]);
	}

	public List<PresetRow> getPresetRows() {
		final List<PresetRow> rows = new ArrayList<>(HierarchicalSettingsConfig.PRESET_COUNT);
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null) {
			return rows;
		}
		final HierarchicalSettingsConfig h = player.getHierarchicalSettings();
		for (int slot = 0; slot < HierarchicalSettingsConfig.PRESET_COUNT; slot++) {
			final CustomPresetSlot p = h.getPreset(slot);
			final String displayName = p.getName().isEmpty() ? ("预设 " + (slot + 1)) : p.getName();
			final int count = p.getValues().keys().size();
			final String summary = p.isEmpty()
					? "空槽位"
					: buildPresetSummary(p, count);
			rows.add(new PresetRow(slot, displayName, p.isEmpty(), count, summary));
		}
		return rows;
	}

	private static String buildPresetSummary(CustomPresetSlot slot, int keyCount) {
		final PlaySettingsLayer values = slot.getValues();
		final StringBuilder sb = new StringBuilder();
		sb.append(keyCount).append(" 项");
		final Object hs = values.get(PlaySettingKey.HISPEED);
		final Object dur = values.get(PlaySettingKey.DURATION);
		final Object lc = values.get(PlaySettingKey.LANECOVER);
		if (hs instanceof Float f) {
			sb.append(String.format(Locale.ROOT, " | HS %.2f", f));
		}
		if (dur instanceof Integer d) {
			sb.append(" | GN ").append(d);
		}
		if (lc instanceof Float f) {
			sb.append(String.format(Locale.ROOT, " | LC %.0f%%", f * 100f));
		}
		return sb.toString();
	}

	public boolean savePreset(int slot) {
		return savePreset(slot, null);
	}

	public boolean savePreset(int slot, String customName) {
		if (main.getPlayerConfig() == null || slot < 0 || slot >= HierarchicalSettingsConfig.PRESET_COUNT) {
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final Mode mode = getActiveMode();
		final String name = (customName != null && !customName.isBlank())
				? customName
				: ("预设 " + (slot + 1) + " (" + mode.name() + ")");
		resolver.savePreset(slot, name, mode, getActiveSkinPath());
		if (!persistPlayerConfig()) {
			setStatus("预设 " + (slot + 1) + " 已写入内存，但保存到磁盘失败（请检查玩家目录权限）", true);
			dirty = true;
			return false;
		}
		setStatus("已将当前生效设置保存到预设 " + (slot + 1), false);
		dirty = true;
		return true;
	}

	public boolean applyPreset(int slot, SettingTier targetTier) {
		if (main.getPlayerConfig() == null || slot < 0 || slot >= HierarchicalSettingsConfig.PRESET_COUNT) {
			return false;
		}
		final SettingTier effectiveTarget = (targetTier != null && targetTier.isWritable()) ? targetTier : presetApplyTarget;
		final String skinPath = getActiveSkinPath();
		if (effectiveTarget == SettingTier.SKIN && (skinPath == null || !isSkinOverrideEnabled())) {
			setStatus("应用到单皮肤层前请先开启「单皮肤覆盖开关」", true);
			dirty = true;
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final boolean applied = resolver.applyPreset(slot, effectiveTarget, getActiveMode(), skinPath);
		if (!applied) {
			setStatus("预设 " + (slot + 1) + " 为空，无法应用", true);
			dirty = true;
			return false;
		}
		refreshLivePlayAll();
		if (effectiveTarget.isPersistent() && !persistPlayerConfig()) {
			setStatus("预设 " + (slot + 1) + " 已在内存中生效，但保存到磁盘失败（请检查玩家目录权限）", true);
			dirty = true;
			return false;
		}
		setStatus("已将预设 " + (slot + 1) + " 应用到 " + tierLabel(effectiveTarget) + " 层", false);
		dirty = true;
		return true;
	}

	public boolean clearPreset(int slot) {
		if (main.getPlayerConfig() == null || slot < 0 || slot >= HierarchicalSettingsConfig.PRESET_COUNT) {
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		resolver.clearPreset(slot);
		if (!persistPlayerConfig()) {
			setStatus("预设 " + (slot + 1) + " 已在内存中清空，但保存到磁盘失败（请检查玩家目录权限）", true);
			dirty = true;
			return false;
		}
		setStatus("已清空预设 " + (slot + 1), false);
		dirty = true;
		return true;
	}

	// ---- PLAYER_PROFILE (PENDING_RESTART UX) ---------------------------------------------------

	public List<String> getAvailablePlayerIds() {
		final Config config = main.getConfig();
		if (config == null) {
			return List.of();
		}
		final String[] ids = PlayerConfig.readAllPlayerID(config.getPlayerpath());
		return ids != null ? Arrays.asList(ids) : List.of();
	}

	public String getActivePlayerId() {
		final PlayerConfig player = main.getPlayerConfig();
		if (player != null && player.getId() != null && !player.getId().isEmpty()) {
			return player.getId();
		}
		final Config config = main.getConfig();
		return config != null && config.getPlayername() != null ? config.getPlayername() : "";
	}

	public String getPendingPlayerSwitchId() {
		return main.getPendingPlayerSwitchId();
	}

	public boolean isPendingRestartSwitch() {
		return getPendingPlayerSwitchId() != null;
	}

	public String getPendingRestartBannerText() {
		final String pending = getPendingPlayerSwitchId();
		if (pending == null) {
			return "";
		}
		return "当前玩家: " + getActivePlayerId() + " → 下次启动玩家: " + pending + "（重启游戏后生效）";
	}

	/**
	 * Prepares and stages a switch to {@code targetPlayerId} while keeping the menu open on
	 * {@link View#PLAYER_PROFILE} so the user immediately sees the「重启生效」banner and Cancel button.
	 */
	public PlayerProfileSwitchHelper.CommitResult requestSwitchToPlayer(String targetPlayerId) {
		final String activeId = getActivePlayerId();
		if (targetPlayerId == null || targetPlayerId.isEmpty()) {
			setStatus("请选择有效的玩家档案", true);
			dirty = true;
			return new PlayerProfileSwitchHelper.CommitResult(
					PlayerProfileSwitchHelper.CommitStatus.FAILED, activeId, getPendingPlayerSwitchId(),
					List.of("empty target player id"));
		}
		if (targetPlayerId.equals(activeId)) {
			if (isPendingRestartSwitch()) {
				final boolean cancelled = cancelPendingSwitch();
				return new PlayerProfileSwitchHelper.CommitResult(
						cancelled ? PlayerProfileSwitchHelper.CommitStatus.APPLIED_IMMEDIATELY : PlayerProfileSwitchHelper.CommitStatus.FAILED,
						activeId, getPendingPlayerSwitchId(),
						cancelled ? List.of() : List.of("could not cancel pending player switch"));
			}
			setStatus("当前已处于玩家档案「" + activeId + "」", false);
			dirty = true;
			return new PlayerProfileSwitchHelper.CommitResult(
					PlayerProfileSwitchHelper.CommitStatus.APPLIED_IMMEDIATELY, activeId, null, List.of());
		}

		final PlayerProfileSwitchHelper.SwitchResult prepared = main.preparePlayerProfileSwitch(targetPlayerId);
		if (!prepared.ok()) {
			final String reason = String.join("; ", prepared.problems());
			setStatus("切换玩家失败: " + reason, true);
			dirty = true;
			return new PlayerProfileSwitchHelper.CommitResult(
					PlayerProfileSwitchHelper.CommitStatus.FAILED, activeId, getPendingPlayerSwitchId(), prepared.problems());
		}

		final PlayerProfileSwitchHelper.CommitResult result = main.requestPlayerProfileSwitch(prepared, false);
		if (result.isSuccess()) {
			clearModDetailAndBumpEpoch();
			final String pending = result.pendingPlayerId();
			setStatus("已预设下次启动切换至「" + pending + "」（重启游戏后生效）", false);
			if (main.getMessageRenderer() != null) {
				main.getMessageRenderer().addMessage(
						"下次启动将切换玩家: " + pending + "（重启生效）", 4500, Color.LIME, 1);
			}
		} else {
			final String reason = String.join("; ", result.problems());
			setStatus("切换玩家失败: " + reason, true);
		}
		dirty = true;
		return result;
	}

	public boolean cancelPendingSwitch() {
		if (!isPendingRestartSwitch()) {
			setStatus("当前无待生效的玩家切换", false);
			dirty = true;
			return true;
		}
		final String wasPending = getPendingPlayerSwitchId();
		final boolean ok = main.cancelPendingPlayerProfileSwitch();
		if (ok) {
			setStatus("已取消切换至「" + wasPending + "」，继续保持当前玩家「" + getActivePlayerId() + "」", false);
			if (main.getMessageRenderer() != null) {
				main.getMessageRenderer().addMessage("已取消待生效的玩家切换", 3000, Color.CYAN, 1);
			}
		} else {
			setStatus("取消待切换失败，请检查 config_sys.json 写入权限", true);
		}
		dirty = true;
		return ok;
	}

	// ---- Modal / Pre-Play Controller Navigation ------------------------------------------------

	public void handleNavAction(InGameMenuState.PrePlayNavAction action) {
		if (action == null || action == InGameMenuState.PrePlayNavAction.NONE) {
			return;
		}
		syncViewFromMenuState();
		if (action == InGameMenuState.PrePlayNavAction.BACK) {
			handleBackAction();
			return;
		}

		switch (currentView) {
			case ROOT -> handleRootNav(action);
			case PLAY_SETTINGS -> handlePlaySettingsNav(action);
			case RANDOM_TRAINER -> handleRandomTrainerNav(action);
			case PRESETS -> handlePresetsNav(action);
			case PLAYER_PROFILE -> handlePlayerProfileNav(action);
			case SYSTEM_SETTINGS -> handleSystemSettingsNav(action);
			case SKIN_SETTINGS -> handleSkinSettingsNav(action);
			case LIBRARY -> handleLibraryNav(action);
			case MODS -> handleModsNav(action);
		}
		dirty = true;
	}

	private void handleRootNav(InGameMenuState.PrePlayNavAction action) {
		final List<RootAction> actions = getRootActions();
		if (actions.isEmpty()) {
			return;
		}
		clampFocus(actions.size());
		switch (action) {
			case UP -> {
				focusedIndex = Math.floorMod(focusedIndex - 1, actions.size());
				focusChanged = true;
			}
			case DOWN -> {
				focusedIndex = Math.floorMod(focusedIndex + 1, actions.size());
				focusChanged = true;
			}
			case CONFIRM -> {
				final RootAction selected = actions.get(focusedIndex);
				if (selected.enabled()) {
					executeRootAction(selected.id());
				} else {
					setStatus(selected.hint().isEmpty() ? "当前选项不可用" : selected.hint(), true);
				}
			}
			default -> {
			}
		}
	}

	private void handleModsNav(InGameMenuState.PrePlayNavAction action) {
		if (selectedModId != null) {
			return;
		}
		final List<ModMenuRegistry.RegisteredMod> mods = modMenuRegistry.getLoadedMods();
		if (mods.isEmpty()) {
			return;
		}
		clampFocus(mods.size());
		switch (action) {
			case UP -> {
				focusedIndex = Math.floorMod(focusedIndex - 1, mods.size());
				focusChanged = true;
			}
			case DOWN -> {
				focusedIndex = Math.floorMod(focusedIndex + 1, mods.size());
				focusChanged = true;
			}
			case CONFIRM -> openModDetail(mods.get(focusedIndex).id());
			default -> {
			}
		}
	}

	private void handleLibraryNav(InGameMenuState.PrePlayNavAction action) {
		final List<LibraryAction> actions = getLibraryActions();
		if (actions.isEmpty()) {
			return;
		}
		clampFocus(actions.size());
		switch (action) {
			case UP -> {
				focusedIndex = Math.floorMod(focusedIndex - 1, actions.size());
				focusChanged = true;
			}
			case DOWN -> {
				focusedIndex = Math.floorMod(focusedIndex + 1, actions.size());
				focusChanged = true;
			}
			case CONFIRM -> {
				final LibraryAction selected = actions.get(focusedIndex);
				if (selected.enabled()) {
					executeLibraryAction(selected.id());
				} else {
					setStatus(selected.hint().isEmpty() ? "当前选项不可用" : selected.hint(), true);
				}
			}
			default -> {
			}
		}
	}

	private void handleRandomTrainerNav(InGameMenuState.PrePlayNavAction action) {
		final List<RandomTrainerMenuController.NavRow> rows = randomTrainerMenuController.getNavRows();
		if (rows.isEmpty()) {
			return;
		}
		clampFocus(rows.size());
		final RandomTrainerMenuController.NavRow focused = rows.get(focusedIndex);
		switch (action) {
			case UP -> {
				setAdjustMode(false);
				focusedIndex = Math.floorMod(focusedIndex - 1, rows.size());
				focusChanged = true;
			}
			case DOWN -> {
				setAdjustMode(false);
				focusedIndex = Math.floorMod(focusedIndex + 1, rows.size());
				focusChanged = true;
			}
			case LEFT -> {
				if (focused.enabled() && focused.steppable()) {
					randomTrainerMenuController.stepRow(focused.id(), -1);
				}
			}
			case RIGHT -> {
				if (focused.enabled() && focused.steppable()) {
					randomTrainerMenuController.stepRow(focused.id(), 1);
				}
			}
			case CONFIRM -> {
				if (!focused.enabled()) {
					return;
				}
				if (focused.steppable() && (focused.id() == RandomTrainerMenuController.RowId.ARRANGEMENT_MODE
						|| focused.id() == RandomTrainerMenuController.RowId.MAX_ORIGINAL_POSITIONS
						|| focused.id() == RandomTrainerMenuController.RowId.TRAINING_SPEED
						|| focused.id() == RandomTrainerMenuController.RowId.TRAINING_JUDGE_RANK)) {
					setAdjustMode(!adjustMode);
				} else {
					randomTrainerMenuController.activateRow(focused.id());
				}
			}
			default -> {
			}
		}
	}

	private void handlePlaySettingsNav(InGameMenuState.PrePlayNavAction action) {
		final List<SettingRow> rows = getSettingRows();
		if (rows.isEmpty()) {
			return;
		}
		clampFocus(rows.size());
		final PlaySettingKey focusedKey = rows.get(focusedIndex).key();
		switch (action) {
			case UP -> {
				setAdjustMode(false);
				focusedIndex = Math.floorMod(focusedIndex - 1, rows.size());
				focusChanged = true;
			}
			case DOWN -> {
				setAdjustMode(false);
				focusedIndex = Math.floorMod(focusedIndex + 1, rows.size());
				focusChanged = true;
			}
			case LEFT -> stepSetting(focusedKey, -1);
			case RIGHT -> stepSetting(focusedKey, 1);
			case CONFIRM -> {
				if (focusedKey.type() == PlaySettingKey.Type.BOOL) {
					toggleSetting(focusedKey);
				} else {
					setAdjustMode(!adjustMode);
				}
			}
			default -> {
			}
		}
	}

	private void handlePresetsNav(InGameMenuState.PrePlayNavAction action) {
		final List<PresetRow> rows = getPresetRows();
		if (rows.isEmpty()) {
			return;
		}
		clampFocus(rows.size());
		switch (action) {
			case UP -> {
				focusedIndex = Math.floorMod(focusedIndex - 1, rows.size());
				focusChanged = true;
			}
			case DOWN -> {
				focusedIndex = Math.floorMod(focusedIndex + 1, rows.size());
				focusChanged = true;
			}
			case LEFT -> cyclePresetApplyTarget(-1);
			case RIGHT -> cyclePresetApplyTarget(1);
			case CONFIRM -> {
				final PresetRow row = rows.get(focusedIndex);
				if (row.empty()) {
					savePreset(row.slot());
				} else {
					applyPreset(row.slot(), presetApplyTarget);
				}
			}
			default -> {
			}
		}
	}

	private void handlePlayerProfileNav(InGameMenuState.PrePlayNavAction action) {
		final List<String> players = getAvailablePlayerIds();
		final int totalRows = players.size() + (isPendingRestartSwitch() ? 1 : 0);
		if (totalRows == 0) {
			return;
		}
		clampFocus(totalRows);
		switch (action) {
			case UP -> {
				focusedIndex = Math.floorMod(focusedIndex - 1, totalRows);
				focusChanged = true;
			}
			case DOWN -> {
				focusedIndex = Math.floorMod(focusedIndex + 1, totalRows);
				focusChanged = true;
			}
			case CONFIRM -> {
				if (isPendingRestartSwitch() && focusedIndex == players.size()) {
					cancelPendingSwitch();
				} else if (focusedIndex < players.size()) {
					requestSwitchToPlayer(players.get(focusedIndex));
				}
			}
			default -> {
			}
		}
	}

	private void handleSkinSettingsNav(InGameMenuState.PrePlayNavAction action) {
		switch (action) {
			case UP, LEFT -> skinSettingsController.stepSkin(-1);
			case DOWN, RIGHT -> skinSettingsController.stepSkin(1);
			case CONFIRM -> skinSettingsController.applyLive();
			default -> {
			}
		}
	}

	private void handleSystemSettingsNav(InGameMenuState.PrePlayNavAction action) {
		final SystemSettingsController sys = main.getSystemSettingsController();
		final List<SystemSettingsController.SettingRow> rows = sys.getActiveRows();
		if (rows.isEmpty()) {
			return;
		}
		clampFocus(rows.size());
		final SystemSettingsController.SettingRow focused = rows.get(focusedIndex);
		switch (action) {
			case UP -> {
				setAdjustMode(false);
				focusedIndex = Math.floorMod(focusedIndex - 1, rows.size());
				focusChanged = true;
			}
			case DOWN -> {
				setAdjustMode(false);
				focusedIndex = Math.floorMod(focusedIndex + 1, rows.size());
				focusChanged = true;
			}
			case LEFT -> {
				if (focused.enabled() && (focused.kind() == SystemSettingsController.RowKind.CHOICE
						|| focused.kind() == SystemSettingsController.RowKind.STEPPER)) {
					sys.step(focused.id(), -1);
				} else if (!adjustMode) {
					stepSystemSettingsTab(sys, -1);
				}
			}
			case RIGHT -> {
				if (focused.enabled() && (focused.kind() == SystemSettingsController.RowKind.CHOICE
						|| focused.kind() == SystemSettingsController.RowKind.STEPPER)) {
					sys.step(focused.id(), 1);
				} else if (!adjustMode) {
					stepSystemSettingsTab(sys, 1);
				}
			}
			case CONFIRM -> {
				if (!focused.enabled()) {
					return;
				}
				switch (focused.kind()) {
					case TOGGLE, ACTION -> sys.activate(focused.id());
					case CHOICE, STEPPER -> setAdjustMode(!adjustMode);
					case INFO -> {
					}
				}
			}
			default -> {
			}
		}
	}

	public void selectSystemSettingsTab(SystemSettingsController.Tab tab) {
		final SystemSettingsController sys = main.getSystemSettingsController();
		if (sys == null || tab == null) {
			return;
		}
		if (tab != sys.getActiveTab()) {
			setAdjustMode(false);
			sys.setActiveTab(tab);
			focusedIndex = 0;
			focusChanged = true;
			dirty = true;
		}
	}

	private void stepSystemSettingsTab(SystemSettingsController sys, int delta) {
		final SystemSettingsController.Tab[] tabs = SystemSettingsController.Tab.values();
		final int idx = sys.getActiveTab().ordinal();
		selectSystemSettingsTab(tabs[Math.floorMod(idx + (delta >= 0 ? 1 : -1), tabs.length)]);
	}

	private void clampFocus(int size) {
		if (size <= 0) {
			focusedIndex = 0;
		} else if (focusedIndex < 0 || focusedIndex >= size) {
			focusedIndex = Math.floorMod(focusedIndex, size);
		}
	}

	private void setAdjustMode(boolean enabled) {
		this.adjustMode = enabled;
		main.setInGameMenuAdjustMode(enabled);
	}

	// ---- Helpers & Formatting ------------------------------------------------------------------

	private boolean persistPlayerConfig() {
		final Config config = main.getConfig();
		final PlayerConfig player = main.getPlayerConfig();
		if (PreviewGuard.blocks("player config write")) {
			return true;
		}
		if (config == null || player == null) {
			return false;
		}
		return PlayerConfig.writeWithResult(config.getPlayerpath(), player);
	}

	private void applyLiveIfImmediate(PlaySettingKey key) {
		if (key != null && key.applyTiming() == ApplyTiming.IMMEDIATE
				&& main.getCurrentState() instanceof BMSPlayer play) {
			play.applyLivePlaySettingFromMenu(key);
		}
	}

	private void refreshLivePlayAll() {
		if (main.getCurrentState() instanceof BMSPlayer play) {
			play.refreshAllLivePlaySettingsFromMenu();
		}
	}

	private void setStatus(String message, boolean error) {
		this.statusMessage = message != null ? message : "";
		this.statusError = error;
	}

	private void clearStatus() {
		this.statusMessage = "";
		this.statusError = false;
	}

	public static Object computeSteppedValue(PlaySettingKey key, Object currentValue, int direction) {
		final int dir = direction >= 0 ? 1 : -1;
		return switch (key) {
			case HISPEED -> roundFloat(((Number) currentValue).floatValue() + dir * 0.05f, 100f);
			case DURATION -> ((Number) currentValue).intValue() + dir * 10;
			case FIX_HISPEED -> Math.floorMod(((Number) currentValue).intValue() + dir, FIX_HISPEED_LABELS.length);
			case HISPEED_MARGIN -> roundFloat(((Number) currentValue).floatValue() + dir * 0.05f, 100f);
			case LANECOVER, LIFT, HIDDEN -> roundFloat(((Number) currentValue).floatValue() + dir * 0.01f, 1000f);
			case LANECOVER_MARGIN_LOW -> roundFloat(((Number) currentValue).floatValue() + dir * 0.001f, 1000f);
			case LANECOVER_MARGIN_HIGH -> roundFloat(((Number) currentValue).floatValue() + dir * 0.005f, 1000f);
			case LANECOVER_SWITCH_DURATION -> ((Number) currentValue).intValue() + dir * 50;
			case CONSTANT_FADEIN_TIME -> ((Number) currentValue).intValue() + dir * 10;
			case NOTE_VISIBILITY -> Math.floorMod(((Number) currentValue).intValue() + dir, NOTE_VISIBILITY_LABELS.length);
			case JUDGETIMING -> ((Number) currentValue).intValue() + dir;
			case ESC_ABORT_PRESS_DURATION -> ((Number) currentValue).intValue() + dir * 100;
			case ENABLE_LANECOVER, ENABLE_LIFT, ENABLE_HIDDEN, CONSTANT, HISPEED_AUTO_ADJUST,
					ANALOG_SCRATCH_HISPEED, AUTO_JUDGETIMING -> !Boolean.TRUE.equals(currentValue);
		};
	}

	private static float roundFloat(float value, float scale) {
		return Math.round(value * scale) / scale;
	}

	public static String labelFor(PlaySettingKey key) {
		return switch (key) {
			case HISPEED -> "变速倍率 (HI-SPEED)";
			case DURATION -> "绿数字 (DURATION)";
			case FIX_HISPEED -> "变速固定方式 (HS-FIX)";
			case HISPEED_MARGIN -> "变速调整步长";
			case LANECOVER -> "遮挡帘高度 (LANECOVER)";
			case ENABLE_LANECOVER -> "启用遮挡帘";
			case LIFT -> "判定线抬高 (LIFT)";
			case ENABLE_LIFT -> "启用 LIFT";
			case HIDDEN -> "底部隐藏 (HIDDEN)";
			case ENABLE_HIDDEN -> "启用 HIDDEN";
			case LANECOVER_MARGIN_LOW -> "遮挡微调步长";
			case LANECOVER_MARGIN_HIGH -> "遮挡快速步长";
			case LANECOVER_SWITCH_DURATION -> "遮挡加速阈值 (ms)";
			case CONSTANT -> "恒定流速 (CONSTANT)";
			case CONSTANT_FADEIN_TIME -> "恒定渐入时间 (ms)";
			case NOTE_VISIBILITY -> "音符可见模式";
			case HISPEED_AUTO_ADJUST -> "改遮挡自动调速";
			case ANALOG_SCRATCH_HISPEED -> "模拟皿调速";
			case JUDGETIMING -> "判定偏移 (ms)";
			case AUTO_JUDGETIMING -> "判定偏移自动调整";
			case ESC_ABORT_PRESS_DURATION -> "长按 ESC 中止时长 (ms)";
		};
	}

	public static String formatSettingValue(PlaySettingKey key, Object value) {
		if (value == null) {
			return "-";
		}
		return switch (key) {
			case HISPEED, HISPEED_MARGIN -> String.format(Locale.ROOT, "%.2fx", ((Number) value).floatValue());
			case LANECOVER, LIFT, HIDDEN -> String.format(Locale.ROOT, "%.1f%%", ((Number) value).floatValue() * 100f);
			case LANECOVER_MARGIN_LOW, LANECOVER_MARGIN_HIGH -> String.format(Locale.ROOT, "%.3f", ((Number) value).floatValue());
			case FIX_HISPEED -> {
				int idx = ((Number) value).intValue();
				yield idx >= 0 && idx < FIX_HISPEED_LABELS.length ? FIX_HISPEED_LABELS[idx] : String.valueOf(idx);
			}
			case NOTE_VISIBILITY -> {
				int idx = ((Number) value).intValue();
				yield idx >= 0 && idx < NOTE_VISIBILITY_LABELS.length ? NOTE_VISIBILITY_LABELS[idx] : String.valueOf(idx);
			}
			case DURATION, LANECOVER_SWITCH_DURATION, CONSTANT_FADEIN_TIME, ESC_ABORT_PRESS_DURATION ->
					((Number) value).intValue() + " ms";
			case JUDGETIMING -> {
				int v = ((Number) value).intValue();
				yield (v > 0 ? "+" : "") + v + " ms";
			}
			case ENABLE_LANECOVER, ENABLE_LIFT, ENABLE_HIDDEN, CONSTANT, HISPEED_AUTO_ADJUST,
					ANALOG_SCRATCH_HISPEED, AUTO_JUDGETIMING -> Boolean.TRUE.equals(value) ? "开" : "关";
		};
	}

	public static String allowedTiersLabel(PlaySettingKey key) {
		if (key == null) {
			return "";
		}
		final StringBuilder sb = new StringBuilder();
		for (SettingTier t : new SettingTier[] { SettingTier.GLOBAL, SettingTier.MODE, SettingTier.SKIN, SettingTier.SESSION }) {
			if (key.allows(t)) {
				if (sb.length() > 0) sb.append("/");
				sb.append(tierLabel(t));
			}
		}
		return sb.toString();
	}

	public static String tierLabel(SettingTier tier) {
		if (tier == null) {
			return "自动";
		}
		return switch (tier) {
			case DEFAULT -> "默认";
			case GLOBAL -> "全局";
			case MODE -> "模式";
			case SKIN -> "单皮肤";
			case SESSION -> "本局";
		};
	}

	public static String timingLabel(ApplyTiming timing) {
		if (timing == null) {
			return "";
		}
		return switch (timing) {
			case IMMEDIATE -> "立即生效";
			case NEXT_PLAY -> "下局生效";
			case RESTART -> "重启生效";
		};
	}

	public static String formatDefaultSaveTarget(SettingTier tier) {
		if (tier == SettingTier.SESSION) {
			return "本局临时";
		}
		if (tier == SettingTier.SKIN) {
			return "仅当前皮肤";
		}
		return "跟随来源";
	}

	public static String formatExplicitEditTarget(SettingTier tier) {
		if (tier == null) {
			return "自动跟随目标";
		}
		return switch (tier) {
			case GLOBAL -> "全局";
			case MODE -> "当前模式";
			case SKIN -> "单皮肤";
			case SESSION -> "仅本局";
			default -> "自动跟随目标";
		};
	}
}
