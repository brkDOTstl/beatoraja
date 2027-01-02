package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

import com.badlogic.gdx.graphics.Color;

import bms.model.Mode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerInformation;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.RivalDataAccessor;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlayProvenance;
import bms.player.beatoraja.play.TargetProperty;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.result.CourseResult;
import bms.player.beatoraja.result.MusicResult;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.BarSorter;
import bms.player.beatoraja.select.MusicSelectCommand;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.ScoreDataCache;
import bms.player.beatoraja.select.VirtualOppositeRuleScoreCache;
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
	public static final String SUBLAYER_KEY_CONFIG = "key-config";
	public static final String SUBLAYER_PLAYER_PROFILE = "player-profile";
	public static final String SUBLAYER_LIBRARY = "library";
	public static final String SUBLAYER_MODS = "mods";

	public static final int GREEN_NUMBER_MIN = 1;
	public static final int GREEN_NUMBER_MAX = 6000;

	public static final int MENU_WIDTH_MODE_AUTO = PlayerConfig.MENU_WIDTH_MODE_AUTO;
	public static final int MENU_WIDTH_MODE_COMPACT = PlayerConfig.MENU_WIDTH_MODE_COMPACT;
	public static final int MENU_WIDTH_MODE_STANDARD = PlayerConfig.MENU_WIDTH_MODE_STANDARD;
	public static final int MENU_WIDTH_MODE_WIDE = PlayerConfig.MENU_WIDTH_MODE_WIDE;
	public static final int MENU_WIDTH_MODE_FULL = PlayerConfig.MENU_WIDTH_MODE_FULL;

	public static final List<Mode> SELECTABLE_MODES = List.of(
			Mode.BEAT_7K,
			Mode.BEAT_5K,
			Mode.BEAT_14K,
			Mode.BEAT_10K,
			Mode.POPN_9K,
			Mode.KEYBOARD_24K,
			Mode.KEYBOARD_24K_DOUBLE);

	public enum View {
		ROOT(null, "menu.view.root"),
		PLAY_SETTINGS(SUBLAYER_PLAY_SETTINGS, "menu.view.playSettings"),
		RANDOM_TRAINER(SUBLAYER_RANDOM_TRAINER, "menu.view.randomTrainer"),
		SKIN_SETTINGS(SUBLAYER_SKIN_SETTINGS, "menu.view.skinSettings"),
		PRESETS(SUBLAYER_PRESETS, "menu.view.presets"),
		SYSTEM_SETTINGS(SUBLAYER_SYSTEM_SETTINGS, "menu.view.systemSettings"),
		KEY_CONFIG(SUBLAYER_KEY_CONFIG, "menu.view.keyConfig"),
		PLAYER_PROFILE(SUBLAYER_PLAYER_PROFILE, "menu.view.playerProfile"),
		LIBRARY(SUBLAYER_LIBRARY, "menu.view.library"),
		MODS(SUBLAYER_MODS, "menu.view.mods");

		private final String subLayerId;
		private final String titleKey;

		View(String subLayerId, String titleKey) {
			this.subLayerId = subLayerId;
			this.titleKey = titleKey;
		}

		public String subLayerId() {
			return subLayerId;
		}

		public String title() {
			return MenuI18n.t(titleKey);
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
		SPEED_AND_COVER("menu.play.group.speedCover", List.of(
				PlaySettingKey.HISPEED,
				PlaySettingKey.DURATION,
				PlaySettingKey.FIX_HISPEED,
				PlaySettingKey.HISPEED_MARGIN,
				PlaySettingKey.HISPEED_AUTO_ADJUST,
				PlaySettingKey.CONSTANT,
				PlaySettingKey.CONSTANT_FADEIN_TIME,
				PlaySettingKey.LANECOVER,
				PlaySettingKey.ENABLE_LANECOVER,
				PlaySettingKey.LIFT,
				PlaySettingKey.ENABLE_LIFT,
				PlaySettingKey.HIDDEN,
				PlaySettingKey.ENABLE_HIDDEN,
				PlaySettingKey.NOTE_VISIBILITY)),
		JUDGE_AND_TIMING("menu.play.group.judgeTiming", List.of(
				PlaySettingKey.JUDGETIMING,
				PlaySettingKey.AUTO_JUDGETIMING)),
		CONTROLS_AND_ABORT("menu.play.group.controlsAbort", List.of(
				PlaySettingKey.ESC_SHORT_PRESS_DURATION,
				PlaySettingKey.ESC_ABORT_PRESS_DURATION,
				PlaySettingKey.EXIT_PRESS_DURATION,
				PlaySettingKey.LANECOVER_MARGIN_LOW,
				PlaySettingKey.LANECOVER_MARGIN_HIGH,
				PlaySettingKey.LANECOVER_SWITCH_DURATION,
				PlaySettingKey.ANALOG_SCRATCH_HISPEED));

		private final String labelKey;
		private final List<PlaySettingKey> keys;

		SettingGroup(String labelKey, List<PlaySettingKey> keys) {
			this.labelKey = labelKey;
			this.keys = keys;
		}

		public String label() {
			return MenuI18n.t(labelKey);
		}

		public List<PlaySettingKey> keys() {
			return keys;
		}
	}

	public enum PlaySettingsPage {
		SPEED_AND_COVER,
		JUDGE_AND_CONTROLS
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
	private static final String[] NOTE_VISIBILITY_KEYS = {
			"menu.play.noteVis.all", "menu.play.noteVis.hideNormal", "menu.play.noteVis.hideLn", "menu.play.noteVis.hideAll"
	};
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
	private final KeyConfigMenuController keyConfigMenuController;
	private final ModMenuRegistry modMenuRegistry = new ModMenuRegistry();

	private View currentView = View.ROOT;
	private PlaySettingsPage playSettingsPage = PlaySettingsPage.SPEED_AND_COVER;
	private boolean rootQuickSpeedOpen;
	private int rootQuickSpeedFocusIndex = 0;
	private PlaySettingKey sourcePopoverKey = null;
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
	private Supplier<Locale> systemLocaleSupplier = Locale::getDefault;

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
		this.keyConfigMenuController = new KeyConfigMenuController(main);
		final InGameMenuState state = main.getInGameMenuState();
		if (state != null) {
			state.setSubLayerPopListener(this::onSubLayerPopped);
			state.setBackInterceptor(this::consumePendingBackInteraction);
		}
		MenuI18n.syncActive(getEffectiveUiLanguage());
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

	public KeyConfigMenuController getKeyConfigMenuController() {
		return keyConfigMenuController;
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
			setStatus(MenuI18n.t("common.previewNoSave"), true);
			dirty = true;
			return false;
		}
		final PlayerConfig player = main.getPlayerConfig();
		final Config config = main.getConfig();
		if (player == null || config == null) {
			setStatus(MenuI18n.t("common.playerUnavailable"), true);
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
			setStatus(MenuI18n.t("menu.theme.saveFailed"), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.t(light ? "menu.theme.switchedLight" : "menu.theme.switchedDark"), false);
		dirty = true;
		return true;
	}

	public boolean toggleMenuTheme() {
		return setLightMenuTheme(!isLightMenuTheme());
	}

	/**
	 * Effective ESC short-press menu-toggle ceiling (ms), clamped into {@code [50..500]} and
	 * strictly below {@link #getEscAbortPressDuration()}. Used by the ESC abort ring HUD to
	 * align its ring start threshold with the user's configured short-press window.
	 */
	public int getEscShortPressDuration() {
		final PlayerConfig player = main.getPlayerConfig();
		return player != null ? player.getEscShortPressDuration() : PlayerConfig.ESC_SHORT_PRESS_DURATION_DEFAULT;
	}

	/** Effective ESC long-press abort threshold (ms), normalized into {@code [200..10000]}. */
	public int getEscAbortPressDuration() {
		final PlayerConfig player = main.getPlayerConfig();
		return player != null ? player.getEscAbortPressDuration() : PlayerConfig.ESC_ABORT_PRESS_DURATION_DEFAULT;
	}

	/**
	 * Persisted 5-level menu width preset ({@code 0=Auto, 1=Compact 62%, 2=Standard 76%,
	 * 3=Wide 90%, 4=Full 100%}). Defaults to {@code 0} for legacy profiles.
	 */
	public int getMenuWidthMode() {
		final PlayerConfig player = main.getPlayerConfig();
		return player != null ? player.getMenuWidthMode() : MENU_WIDTH_MODE_AUTO;
	}

	/**
	 * Persists the menu width mode clamped to {@code [0..4]} and returns whether the value is
	 * persisted cleanly (returning {@code true} on no-op when already at that clamped mode;
	 * rolling back in memory and returning {@code false} on preview block, unavailable player,
	 * or disk write failure).
	 */
	public boolean setMenuWidthMode(int mode) {
		if (PreviewGuard.blocks("menu width")) {
			setStatus(MenuI18n.t("common.previewNoSave"), true);
			dirty = true;
			return false;
		}
		final PlayerConfig player = main.getPlayerConfig();
		final Config config = main.getConfig();
		if (player == null || config == null) {
			setStatus(MenuI18n.t("common.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		final int backup = player.getMenuWidthMode();
		final int next = PlayerConfig.normalizeMenuWidthMode(mode);
		if (backup == next) {
			return true;
		}
		player.setMenuWidthMode(next);
		if (!PlayerConfig.writeWithResult(config.getPlayerpath(), player)) {
			player.setMenuWidthMode(backup);
			setStatus(MenuI18n.t("common.savePlayerFailed"), true);
			dirty = true;
			return false;
		}
		clearStatus();
		dirty = true;
		return true;
	}

	/** Current player groove gauge index ({@code 0..5}: Assist Easy .. Hazard). */
	public int getMenuGauge() {
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null) {
			return 0;
		}
		return Math.max(0, Math.min(5, player.getGauge()));
	}

	/** Whether the groove gauge can be changed from the overview menu (read-only during live play). */
	public boolean isMenuGaugeEditable() {
		return main.getPlayerConfig() != null && !(main.getCurrentState() instanceof BMSPlayer);
	}

	/**
	 * Updates and persists {@link PlayerConfig#setGauge(int)} clamped to {@code [0..5]} outside of
	 * live play. Rejects edits during {@link BMSPlayer} or {@link PreviewGuard}, rolls back in-memory
	 * value on disk write failure, marks {@code dirty}, and returns persistence success.
	 */
	public boolean setMenuGauge(int gauge) {
		if (PreviewGuard.blocks("menu gauge")) {
			setStatus(MenuI18n.t("common.previewNoSave"), true);
			dirty = true;
			return false;
		}
		if (main.getCurrentState() instanceof BMSPlayer) {
			setStatus(MenuI18n.t("common.optionUnavailable"), true);
			dirty = true;
			return false;
		}
		final PlayerConfig player = main.getPlayerConfig();
		final Config config = main.getConfig();
		if (player == null || config == null) {
			setStatus(MenuI18n.t("common.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		final int backup = player.getGauge();
		final int next = Math.max(0, Math.min(5, gauge));
		if (backup == next) {
			return true;
		}
		player.setGauge(next);
		if (!PlayerConfig.writeWithResult(config.getPlayerpath(), player)) {
			player.setGauge(backup);
			setStatus(MenuI18n.t("common.savePlayerFailed"), true);
			dirty = true;
			return false;
		}
		clearStatus();
		dirty = true;
		return true;
	}

	public void setSystemLocaleSupplier(Supplier<Locale> supplier) {
		this.systemLocaleSupplier = supplier != null ? supplier : Locale::getDefault;
		MenuI18n.syncActive(getEffectiveUiLanguage());
		dirty = true;
	}

	public String getMenuLanguage() {
		final PlayerConfig player = main.getPlayerConfig();
		return player != null ? player.getMenuLanguage() : MenuI18n.LanguagePref.AUTO.name();
	}

	public MenuI18n.UiLanguage getEffectiveUiLanguage() {
		final Locale sys = systemLocaleSupplier != null ? systemLocaleSupplier.get() : Locale.getDefault();
		return MenuI18n.resolve(getMenuLanguage(), sys);
	}

	public String getEffectiveLanguageTag() {
		return getEffectiveUiLanguage().tag();
	}

	public boolean setMenuLanguage(String pref) {
		if (PreviewGuard.blocks("menu language")) {
			setStatus(MenuI18n.t("common.previewNoSave"), true);
			dirty = true;
			return false;
		}
		final PlayerConfig player = main.getPlayerConfig();
		final Config config = main.getConfig();
		if (player == null || config == null) {
			setStatus(MenuI18n.t("common.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		final String backup = player.getMenuLanguage();
		final String next = MenuI18n.LanguagePref.fromConfig(pref).name();
		if (backup.equals(next)) {
			MenuI18n.syncActive(getEffectiveUiLanguage());
			return false;
		}
		player.setMenuLanguage(next);
		if (!PlayerConfig.writeWithResult(config.getPlayerpath(), player)) {
			player.setMenuLanguage(backup);
			MenuI18n.syncActive(getEffectiveUiLanguage());
			setStatus(MenuI18n.t("menu.lang.saveFailed"), true);
			dirty = true;
			return false;
		}
		MenuI18n.syncActive(getEffectiveUiLanguage());
		setStatus(MenuI18n.tf("menu.lang.switched", MenuI18n.t("menu.lang.pref." + next.toLowerCase(Locale.ROOT))), false);
		dirty = true;
		return true;
	}

	public boolean stepMenuLanguage(int delta) {
		final MenuI18n.LanguagePref[] values = MenuI18n.LanguagePref.values();
		final MenuI18n.LanguagePref cur = MenuI18n.LanguagePref.fromConfig(getMenuLanguage());
		final int step = delta >= 0 ? 1 : -1;
		final MenuI18n.LanguagePref next = values[Math.floorMod(cur.ordinal() + step, values.length)];
		return setMenuLanguage(next.name());
	}

	public boolean cycleMenuLanguage() {
		return stepMenuLanguage(1);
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
		if (currentView == View.KEY_CONFIG && keyConfigMenuController.consumeDirty()) {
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
		rootQuickSpeedOpen = false;
		rootQuickSpeedFocusIndex = 0;
		playSettingsPage = PlaySettingsPage.SPEED_AND_COVER;
		sourcePopoverKey = null;
		randomTrainerMenuController.cancelSwapSelection();
		clearModDetailAndBumpEpoch();
		focusedIndex = 0;
		focusChanged = true;
		if (nextMode != null && nextMode.isOpen()) {
			MenuI18n.syncActive(getEffectiveUiLanguage());
			currentView = View.ROOT;
			syncInitialMode();
			clearStatus();
		} else {
			if (!main.isPersistentSkinDrawerActive() && skinSettingsController.hasUnsavedOffsetEdits()) {
				skinSettingsController.cancel();
			}
			if (currentView == View.KEY_CONFIG || keyConfigMenuController.isCapturingAny()
					|| keyConfigMenuController.hasActiveConflict()) {
				keyConfigMenuController.onClose();
			}
			currentView = View.ROOT;
		}
		dirty = true;
	}

	private void onSubLayerPopped(String popped) {
		if (SUBLAYER_SKIN_SETTINGS.equals(popped) && !main.isPersistentSkinDrawerActive()
				&& skinSettingsController.hasUnsavedOffsetEdits()) {
			skinSettingsController.cancel();
		}
		if (SUBLAYER_RANDOM_TRAINER.equals(popped)) {
			randomTrainerMenuController.cancelSwapSelection();
		}
		if (SUBLAYER_KEY_CONFIG.equals(popped)) {
			keyConfigMenuController.onClose();
		}
		if (SUBLAYER_MODS.equals(popped)) {
			clearModDetailAndBumpEpoch();
		}
		setAdjustMode(false);
		sourcePopoverKey = null;
		syncViewFromMenuState();
		if (currentView == View.PLAY_SETTINGS) {
			playSettingsPage = PlaySettingsPage.SPEED_AND_COVER;
		}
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
		MenuI18n.syncActive(getEffectiveUiLanguage());
		if (resolved == View.SKIN_SETTINGS && main.isPersistentSkinDrawerActive()) {
			main.setPersistentSkinDrawerActive(true);
			return;
		}
		if (currentView == View.SKIN_SETTINGS && resolved != View.SKIN_SETTINGS
				&& !main.isPersistentSkinDrawerActive()
				&& skinSettingsController.hasUnsavedOffsetEdits()) {
			skinSettingsController.cancel();
		}
		if (currentView == View.RANDOM_TRAINER && resolved != View.RANDOM_TRAINER) {
			randomTrainerMenuController.cancelSwapSelection();
		}
		if (currentView == View.KEY_CONFIG && resolved != View.KEY_CONFIG) {
			keyConfigMenuController.onClose();
		}
		if (currentView == View.MODS || resolved == View.MODS) {
			clearModDetailAndBumpEpoch();
		}
		setAdjustMode(false);
		rootQuickSpeedOpen = false;
		rootQuickSpeedFocusIndex = 0;
		sourcePopoverKey = null;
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
					playSettingsPage = PlaySettingsPage.SPEED_AND_COVER;
					syncInitialMode();
				} else if (resolved == View.RANDOM_TRAINER) {
					trainerPage = TrainerPage.ORDER;
					randomTrainerMenuController.onOpened();
				} else if (resolved == View.SYSTEM_SETTINGS) {
					main.getSystemSettingsController().onOpened();
				} else if (resolved == View.KEY_CONFIG) {
					syncInitialMode();
					keyConfigMenuController.onOpen(getActiveMode());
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

	/**
	 * Enters the persistent cross-stage skin edit drawer mode from the real "皮肤设置" menu entry,
	 * closing the ESC main menu so the player can navigate across stages while adjusting skins.
	 */
	public boolean enterPersistentSkinDrawer() {
		final MainState current = main.getCurrentState();
		if (current == null || !current.canSwitchSkinFromMenu()) {
			setStatus(MenuI18n.t("menu.root.skinOpenFailed"), true);
			return false;
		}
		main.setPersistentSkinDrawerActive(true);
		return true;
	}

	public PlaySettingsPage getPlaySettingsPage() {
		return playSettingsPage;
	}

	public void setPlaySettingsPage(PlaySettingsPage page) {
		if (page == null || page == playSettingsPage) {
			return;
		}
		playSettingsPage = page;
		sourcePopoverKey = null;
		setAdjustMode(false);
		focusedIndex = page == PlaySettingsPage.SPEED_AND_COVER ? 0 : SettingGroup.SPEED_AND_COVER.keys().size();
		focusChanged = true;
		dirty = true;
	}

	public void openPlaySettingsPage(PlaySettingsPage page) {
		final PlaySettingsPage targetPage = page != null ? page : PlaySettingsPage.SPEED_AND_COVER;
		openView(View.PLAY_SETTINGS);
		if (currentView == View.PLAY_SETTINGS) {
			playSettingsPage = targetPage;
			sourcePopoverKey = null;
			focusedIndex = targetPage == PlaySettingsPage.SPEED_AND_COVER ? 0 : SettingGroup.SPEED_AND_COVER.keys().size();
			focusChanged = true;
			dirty = true;
		}
	}

	public boolean isRootQuickSpeedOpen() {
		return rootQuickSpeedOpen;
	}

	public int getRootQuickSpeedFocusIndex() {
		return rootQuickSpeedFocusIndex;
	}

	public void setRootQuickSpeedOpen(boolean open) {
		if (rootQuickSpeedOpen != open) {
			rootQuickSpeedOpen = open;
			rootQuickSpeedFocusIndex = 0;
			dirty = true;
		}
	}

	public void toggleRootQuickSpeed() {
		setRootQuickSpeedOpen(!rootQuickSpeedOpen);
	}

	public PlaySettingKey getSourcePopoverKey() {
		return sourcePopoverKey;
	}

	public void toggleSourcePopover(PlaySettingKey key) {
		final PlaySettingKey next = (key == null || key == sourcePopoverKey) ? null : key;
		if (sourcePopoverKey != next) {
			sourcePopoverKey = next;
			dirty = true;
		}
	}

	public void closeSourcePopover() {
		if (sourcePopoverKey != null) {
			sourcePopoverKey = null;
			dirty = true;
		}
	}

	public boolean hasAnySessionOverrides() {
		for (SettingRow row : getSettingRows()) {
			if (row.hasSessionOverride()) {
				return true;
			}
		}
		return false;
	}

	private boolean consumePendingBackInteraction() {
		if (adjustMode) {
			setAdjustMode(false);
			dirty = true;
			return true;
		}
		if (getCurrentView() == View.ROOT && rootQuickSpeedOpen) {
			rootQuickSpeedOpen = false;
			rootQuickSpeedFocusIndex = 0;
			dirty = true;
			return true;
		}
		if (getCurrentView() == View.PLAY_SETTINGS && sourcePopoverKey != null) {
			sourcePopoverKey = null;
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
		if (getCurrentView() == View.KEY_CONFIG && keyConfigMenuController.cancelCapture()) {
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
		if (currentView == View.SKIN_SETTINGS && !main.isPersistentSkinDrawerActive()
				&& skinSettingsController.hasUnsavedOffsetEdits()) {
			skinSettingsController.cancel();
		}
		final InGameMenuState state = main.getInGameMenuState();
		if (state == null) {
			return InGameMenuState.EscLayerResult.NONE;
		}
		final InGameMenuState.EscLayerResult result = state.handleBack();
		syncViewFromMenuState();
		sourcePopoverKey = null;
		if (currentView == View.PLAY_SETTINGS) {
			playSettingsPage = PlaySettingsPage.SPEED_AND_COVER;
		}
		focusedIndex = 0;
		focusChanged = true;
		dirty = true;
		return result;
	}

	public void closeMenu() {
		if (!main.isPersistentSkinDrawerActive() && skinSettingsController.hasUnsavedOffsetEdits()) {
			skinSettingsController.cancel();
		}
		if (currentView == View.KEY_CONFIG || keyConfigMenuController.isCapturingAny()
				|| keyConfigMenuController.hasActiveConflict()) {
			keyConfigMenuController.onClose();
		}
		randomTrainerMenuController.cancelSwapSelection();
		clearModDetailAndBumpEpoch();
		setAdjustMode(false);
		rootQuickSpeedOpen = false;
		rootQuickSpeedFocusIndex = 0;
		playSettingsPage = PlaySettingsPage.SPEED_AND_COVER;
		sourcePopoverKey = null;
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
				case BMSPlayer.STATE_PRELOAD, BMSPlayer.STATE_READY -> MenuI18n.t("menu.screen.prePlay");
				case BMSPlayer.STATE_PRACTICE -> MenuI18n.t("menu.screen.practice");
				default -> MenuI18n.t("menu.screen.inPlay");
			};
		}
		if (current instanceof MusicSelector) {
			return MenuI18n.t("menu.screen.musicSelect");
		}
		if (current instanceof MusicResult) {
			return MenuI18n.t("menu.screen.musicResult");
		}
		if (current instanceof CourseResult) {
			return MenuI18n.t("menu.screen.courseResult");
		}
		return MenuI18n.t("menu.screen.system");
	}

	public List<RootAction> getRootActions() {
		final MainState current = main.getCurrentState();
		final List<RootAction> actions = new ArrayList<>();
		final boolean canSkin = current != null && current.canSwitchSkinFromMenu();
		final String pendingHint = isPendingRestartSwitch()
				? MenuI18n.tf("menu.root.pendingRestart", getPendingPlayerSwitchId()) : "";
		final String randomTrainerHint = buildRandomTrainerRootHint();
		final String modsHint = buildModsRootHint();

		if (current instanceof BMSPlayer play) {
			final boolean canRestart = play.canRestartFromInGameMenu();
			actions.add(new RootAction(RootActionId.RESUME, MenuI18n.t("menu.root.resumePlay"), true, "ESC"));
			actions.add(new RootAction(RootActionId.RESTART_PLAY, MenuI18n.t("menu.root.restartPlay"), canRestart,
					canRestart ? "" : MenuI18n.t("menu.root.restartUnsupported")));
			actions.add(new RootAction(RootActionId.ABORT_PLAY, MenuI18n.t("menu.root.abortPlay"), true, MenuI18n.t("menu.root.holdEsc")));
			actions.add(new RootAction(RootActionId.PLAY_SETTINGS, MenuI18n.t("menu.root.playSettings"), true, MenuI18n.t("menu.root.playSettingsHint")));
			actions.add(new RootAction(RootActionId.RANDOM_TRAINER, MenuI18n.t("menu.root.randomTrainer"), true, randomTrainerHint));
			actions.add(new RootAction(RootActionId.SKIN_SETTINGS, MenuI18n.t("menu.root.skinSettings"), canSkin,
					MenuI18n.t(canSkin ? "menu.root.skinDraggable" : "menu.root.skinUnavailable")));
			actions.add(new RootAction(RootActionId.HOTKEY_SETTINGS, MenuI18n.t("menu.root.hotkeySettings"), true, ""));
			actions.add(new RootAction(RootActionId.PRESETS, MenuI18n.t("menu.root.presets"), true, ""));
			actions.add(new RootAction(RootActionId.SYSTEM_SETTINGS, MenuI18n.t("menu.root.systemSettings"), true, MenuI18n.t("menu.root.systemSettingsHint")));
			actions.add(new RootAction(RootActionId.MODS, MenuI18n.t("menu.root.mods"), true, modsHint));
			actions.add(new RootAction(RootActionId.PLAYER_PROFILE, MenuI18n.t("menu.root.playerProfile"), true, pendingHint));
		} else if (current instanceof MusicSelector) {
			actions.add(new RootAction(RootActionId.RESUME, MenuI18n.t("menu.root.resumeSelect"), true, "ESC"));
			actions.add(new RootAction(RootActionId.LIBRARY, MenuI18n.t("menu.root.library"), true, MenuI18n.t("menu.root.libraryHint")));
			actions.add(new RootAction(RootActionId.PLAY_SETTINGS, MenuI18n.t("menu.root.playSettings"), true, MenuI18n.t("menu.root.playSettingsHint")));
			actions.add(new RootAction(RootActionId.RANDOM_TRAINER, MenuI18n.t("menu.root.randomTrainer"), true, randomTrainerHint));
			actions.add(new RootAction(RootActionId.SKIN_SETTINGS, MenuI18n.t("menu.root.skinSettings"), canSkin,
					MenuI18n.t(canSkin ? "menu.root.skinDraggable" : "menu.root.skinUnavailable")));
			actions.add(new RootAction(RootActionId.HOTKEY_SETTINGS, MenuI18n.t("menu.root.hotkeySettings"), true, ""));
			actions.add(new RootAction(RootActionId.PRESETS, MenuI18n.t("menu.root.presets"), true, ""));
			actions.add(new RootAction(RootActionId.SYSTEM_SETTINGS, MenuI18n.t("menu.root.systemSettings"), true, MenuI18n.t("menu.root.systemSettingsHint")));
			actions.add(new RootAction(RootActionId.MODS, MenuI18n.t("menu.root.mods"), true, modsHint));
			actions.add(new RootAction(RootActionId.PLAYER_PROFILE, MenuI18n.t("menu.root.playerProfile"), true, pendingHint));
			actions.add(new RootAction(RootActionId.QUIT_GAME, MenuI18n.t("menu.root.quitGame"), true, ""));
		} else {
			actions.add(new RootAction(RootActionId.RESUME, MenuI18n.t("menu.root.resumeResult"), true, "ESC"));
			actions.add(new RootAction(RootActionId.PLAY_SETTINGS, MenuI18n.t("menu.root.playSettings"), true, MenuI18n.t("menu.root.playSettingsHint")));
			actions.add(new RootAction(RootActionId.RANDOM_TRAINER, MenuI18n.t("menu.root.randomTrainer"), true, randomTrainerHint));
			actions.add(new RootAction(RootActionId.SKIN_SETTINGS, MenuI18n.t("menu.root.skinSettings"), canSkin,
					MenuI18n.t(canSkin ? "menu.root.skinDraggable" : "menu.root.skinUnavailable")));
			actions.add(new RootAction(RootActionId.HOTKEY_SETTINGS, MenuI18n.t("menu.root.hotkeySettings"), true, ""));
			actions.add(new RootAction(RootActionId.PRESETS, MenuI18n.t("menu.root.presets"), true, ""));
			actions.add(new RootAction(RootActionId.SYSTEM_SETTINGS, MenuI18n.t("menu.root.systemSettings"), true, MenuI18n.t("menu.root.systemSettingsHint")));
			actions.add(new RootAction(RootActionId.MODS, MenuI18n.t("menu.root.mods"), true, modsHint));
			actions.add(new RootAction(RootActionId.PLAYER_PROFILE, MenuI18n.t("menu.root.playerProfile"), true, pendingHint));
			actions.add(new RootAction(RootActionId.QUIT_GAME, MenuI18n.t("menu.root.quitGame"), true, ""));
		}
		return actions;
	}

	private String buildModsRootHint() {
		final int count = modMenuRegistry.getLoadedMods().size();
		return count > 0 ? MenuI18n.tf("menu.root.modsLoaded", count) : MenuI18n.t("menu.root.modsEmpty");
	}

	private String buildRandomTrainerRootHint() {
		final PlayProvenance provenance = randomTrainerMenuController.previewProvenance();
		if (provenance.source() == PlayProvenance.Source.TRAINING) {
			return MenuI18n.t("menu.root.rtTraining");
		}
		final RandomTrainerConfig rtc = randomTrainerMenuController.getConfig();
		if (!rtc.isDefaultInactive() || provenance.source() != PlayProvenance.Source.STANDARD) {
			return MenuI18n.t("menu.root.rtEnabled");
		}
		return MenuI18n.t("menu.root.rtHint");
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
				setStatus(MenuI18n.t("menu.root.restartFailed"), true);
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
					setStatus(MenuI18n.t("menu.root.libraryOnlySelect"), true);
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
					setStatus(MenuI18n.t("menu.root.skinOpenFailed"), true);
					return false;
				}
				if (main.hasPersistentSkinDrawerHost()) {
					return enterPersistentSkinDrawer();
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
				? (enclosing.getTitle() != null && !enclosing.getTitle().isBlank() ? enclosing.getTitle() : MenuI18n.t("menu.library.currentTable"))
				: (localRefresh ? MenuI18n.t("menu.library.localTable") : MenuI18n.t("menu.library.selectTableFirst"));

		actions.add(new LibraryAction(
				LibraryActionId.SORT_RECENT_PLAYED,
				MenuI18n.t("menu.library.sortRecent"),
				selector != null && player != null,
				MenuI18n.t(recentActive ? "menu.library.sortRecentOn" : "menu.library.sortRecentHint")));
		actions.add(new LibraryAction(
				LibraryActionId.CYCLE_SORT,
				MenuI18n.t("menu.library.cycleSort"),
				selector != null && player != null,
				currentSortId));
		actions.add(new LibraryAction(
				LibraryActionId.LOOKUP_TABLES_AND_COURSES,
				MenuI18n.t("menu.library.lookup"),
				hasSelectedSong,
				MenuI18n.t(hasSelectedSong ? "menu.library.lookupHint" : "menu.library.selectSongFirst")));
		actions.add(new LibraryAction(
				LibraryActionId.SCAN_ALL_SONGS,
				MenuI18n.t("menu.library.scanAll"),
				selector != null,
				MenuI18n.t("menu.library.scanAllHint")));
		actions.add(new LibraryAction(
				LibraryActionId.REFRESH_CURRENT_TABLE,
				MenuI18n.t("menu.library.refreshTable"),
				canRefreshTable,
				refreshHint));
		return actions;
	}

	public boolean executeLibraryAction(LibraryActionId id) {
		if (id == null) {
			return false;
		}
		if (!(main.getCurrentState() instanceof MusicSelector selector)) {
			setStatus(MenuI18n.t("menu.root.libraryOnlySelect"), true);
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
				setStatus(MenuI18n.t(saved ? "menu.library.recentEnabled" : "menu.library.recentSaveFailed"), !saved);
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
				setStatus(MenuI18n.tf(saved ? "menu.library.sortChanged" : "menu.library.sortSaveFailed", nextSort), !saved);
				dirty = true;
				return true;
			}
			case LOOKUP_TABLES_AND_COURSES -> {
				final Bar selected = barManager != null ? barManager.getSelected() : null;
				if (!(selected instanceof SongBar sb) || sb.getSongData() == null) {
					setStatus(MenuI18n.t("menu.library.lookupNeedSong"), true);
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
					setStatus(MenuI18n.t("menu.library.selectTableFirst"), true);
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
			setStatus(MenuI18n.t("menu.play.skinOverrideNoSkin"), true);
			return false;
		}
		final Mode mode = getActiveMode();
		final boolean changed = player.getHierarchicalSettings().setSkinOverrideEnabled(mode, skinPath, enabled);
		if (changed) {
			refreshLivePlayAll();
			if (!persistPlayerConfig()) {
				setStatus(MenuI18n.t("menu.play.skinOverrideSaveFailed"), true);
				dirty = true;
				return false;
			}
			setStatus(MenuI18n.t(enabled ? "menu.play.skinOverrideEnabled" : "menu.play.skinOverrideDisabled"), false);
		} else {
			setStatus(MenuI18n.t(enabled ? "menu.play.skinOverrideAlreadyOn" : "menu.play.skinOverrideAlreadyOff"), false);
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
			setStatus(MenuI18n.t("menu.play.saveTargetNeedSkin"), true);
			dirty = true;
			return false;
		}
		player.getHierarchicalSettings().setDefaultSaveTarget(target);
		if (!persistPlayerConfig()) {
			setStatus(MenuI18n.t("menu.play.saveTargetSaveFailed"), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("menu.play.saveTargetSet", formatDefaultSaveTarget(target)), false);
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
		setStatus(MenuI18n.tf("menu.play.editTargetSet", formatExplicitEditTarget(explicitEditTarget)), false);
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
				setStatus(MenuI18n.tf("menu.play.valueSaveFailed", labelFor(key),
						formatSettingValue(key, resolver.effectiveValue(key, mode, skinPath))), true);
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
				setStatus(MenuI18n.tf("menu.play.valueSaveFailed", labelFor(key),
						formatSettingValue(key, resolver.effectiveValue(key, mode, skinPath))), true);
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
			setStatus(MenuI18n.tf("menu.play.undoSessionDone", labelFor(key)), false);
		} else {
			setStatus(MenuI18n.tf("menu.play.undoSessionNone", labelFor(key)), false);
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
			setStatus(MenuI18n.t("menu.play.undoAllDone"), false);
		} else {
			setStatus(MenuI18n.t("menu.play.undoAllNone"), false);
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
			setStatus(MenuI18n.tf("menu.play.inheritAlreadyDefault", labelFor(key)), false);
			dirty = true;
			return false;
		}

		final boolean changed = resolver.resetToInherit(key, tierToClear, mode, skinPath);
		if (!changed) {
			setStatus(MenuI18n.tf("menu.play.inheritNoOverride", labelFor(key), tierLabel(tierToClear)), false);
			dirty = true;
			return false;
		}
		applyLiveIfImmediate(key);
		if (tierToClear.isPersistent() && !persistPlayerConfig()) {
			setStatus(MenuI18n.tf("menu.play.inheritSaveFailed", labelFor(key)), true);
			dirty = true;
			return false;
		}
		final ResolvedSetting<Object> after = resolver.resolve(key, mode, skinPath);
		setStatus(MenuI18n.tf("menu.play.inheritDone",
				labelFor(key), tierLabel(tierToClear), tierLabel(after.sourceTier()),
				formatSettingValue(key, after.effectiveValue())), false);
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
			setStatus(MenuI18n.tf("menu.play.defaultSaveFailed", labelFor(key)), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("menu.play.defaultDone",
				labelFor(key), tierLabel(target), formatSettingValue(key, key.defaultValue())), false);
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
				setStatus(MenuI18n.t("menu.play.needSkinOverride"), true);
				dirty = true;
				return null;
			}
			return autoTarget;
		}
		if (!key.allows(explicitEditTarget)) {
			setStatus(MenuI18n.tf("menu.play.tierNotAllowed",
					labelFor(key), tierLabel(explicitEditTarget), allowedTiersLabel(key)), true);
			dirty = true;
			return null;
		}
		if (explicitEditTarget == SettingTier.SKIN && (skinPath == null || !isSkinOverrideEnabled())) {
			setStatus(MenuI18n.t("menu.play.needSkinOverrideWrite"), true);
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
			setStatus(MenuI18n.tf("menu.preset.targetSet", tierLabel(tier)), false);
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
			final String displayName = p.getName().isEmpty() ? MenuI18n.tf("menu.preset.defaultName", slot + 1) : p.getName();
			final int count = p.getValues().keys().size();
			final String summary = p.isEmpty()
					? MenuI18n.t("menu.preset.empty")
					: buildPresetSummary(p, count);
			rows.add(new PresetRow(slot, displayName, p.isEmpty(), count, summary));
		}
		return rows;
	}

	private static String buildPresetSummary(CustomPresetSlot slot, int keyCount) {
		final PlaySettingsLayer values = slot.getValues();
		final StringBuilder sb = new StringBuilder();
		sb.append(MenuI18n.tf("menu.preset.itemCount", keyCount));
		final Object hs = values.get(PlaySettingKey.HISPEED);
		final Object dur = values.get(PlaySettingKey.DURATION);
		final Object lc = values.get(PlaySettingKey.LANECOVER);
		if (hs instanceof Float f) {
			sb.append(String.format(Locale.ROOT, " | HS %.2f", f));
		}
		if (dur instanceof Integer d) {
			sb.append(" | GN ").append(durationToGreenNumber(d));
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
				: MenuI18n.tf("menu.preset.defaultNameMode", slot + 1, mode.name());
		resolver.savePreset(slot, name, mode, getActiveSkinPath());
		if (!persistPlayerConfig()) {
			setStatus(MenuI18n.tf("menu.preset.saveFailed", slot + 1), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("menu.preset.saved", slot + 1), false);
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
			setStatus(MenuI18n.t("menu.preset.applyNeedSkin"), true);
			dirty = true;
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final boolean applied = resolver.applyPreset(slot, effectiveTarget, getActiveMode(), skinPath);
		if (!applied) {
			setStatus(MenuI18n.tf("menu.preset.applyEmpty", slot + 1), true);
			dirty = true;
			return false;
		}
		refreshLivePlayAll();
		if (effectiveTarget.isPersistent() && !persistPlayerConfig()) {
			setStatus(MenuI18n.tf("menu.preset.applySaveFailed", slot + 1), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("menu.preset.applied", slot + 1, tierLabel(effectiveTarget)), false);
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
			setStatus(MenuI18n.tf("menu.preset.clearSaveFailed", slot + 1), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("menu.preset.cleared", slot + 1), false);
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
		return MenuI18n.tf("menu.profile.pendingBanner", getActivePlayerId(), pending);
	}

	/**
	 * Prepares and stages a switch to {@code targetPlayerId} while keeping the menu open on
	 * {@link View#PLAYER_PROFILE} so the user immediately sees the pending-restart banner and Cancel button.
	 */
	public PlayerProfileSwitchHelper.CommitResult requestSwitchToPlayer(String targetPlayerId) {
		final String activeId = getActivePlayerId();
		if (targetPlayerId == null || targetPlayerId.isEmpty()) {
			setStatus(MenuI18n.t("menu.profile.invalidId"), true);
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
			setStatus(MenuI18n.tf("menu.profile.alreadyActive", activeId), false);
			dirty = true;
			return new PlayerProfileSwitchHelper.CommitResult(
					PlayerProfileSwitchHelper.CommitStatus.APPLIED_IMMEDIATELY, activeId, null, List.of());
		}

		final PlayerProfileSwitchHelper.SwitchResult prepared = main.preparePlayerProfileSwitch(targetPlayerId);
		if (!prepared.ok()) {
			final String reason = String.join("; ", prepared.problems());
			setStatus(MenuI18n.tf("menu.profile.switchFailed", reason), true);
			dirty = true;
			return new PlayerProfileSwitchHelper.CommitResult(
					PlayerProfileSwitchHelper.CommitStatus.FAILED, activeId, getPendingPlayerSwitchId(), prepared.problems());
		}

		final PlayerProfileSwitchHelper.CommitResult result = main.requestPlayerProfileSwitch(prepared, false);
		if (result.isSuccess()) {
			clearModDetailAndBumpEpoch();
			final String pending = result.pendingPlayerId();
			setStatus(MenuI18n.tf("menu.profile.staged", pending), false);
			if (main.getMessageRenderer() != null) {
				main.getMessageRenderer().addMessage(
						MenuI18n.tf("menu.profile.stagedToast", pending), 4500, Color.LIME, 1);
			}
		} else {
			final String reason = String.join("; ", result.problems());
			setStatus(MenuI18n.tf("menu.profile.switchFailed", reason), true);
		}
		dirty = true;
		return result;
	}

	public boolean cancelPendingSwitch() {
		if (!isPendingRestartSwitch()) {
			setStatus(MenuI18n.t("menu.profile.noPending"), false);
			dirty = true;
			return true;
		}
		final String wasPending = getPendingPlayerSwitchId();
		final boolean ok = main.cancelPendingPlayerProfileSwitch();
		if (ok) {
			setStatus(MenuI18n.tf("menu.profile.cancelled", wasPending, getActivePlayerId()), false);
			if (main.getMessageRenderer() != null) {
				main.getMessageRenderer().addMessage(MenuI18n.t("menu.profile.cancelledToast"), 3000, Color.CYAN, 1);
			}
		} else {
			setStatus(MenuI18n.t("menu.profile.cancelFailed"), true);
		}
		dirty = true;
		return ok;
	}

	// ---- Scoring Rules, Select Rival & Score Graph Target (PLAYER_PROFILE) ---------------------

	public boolean isLr2Mode() {
		final PlayerConfig player = main.getPlayerConfig();
		return player != null && player.isLr2Mode();
	}

	public boolean setLr2Mode(boolean enabled) {
		if (PreviewGuard.blocks("lr2Mode write")) {
			setStatus(MenuI18n.t("common.previewNoSave"), true);
			dirty = true;
			return false;
		}
		final Config config = main.getConfig();
		final PlayerConfig player = main.getPlayerConfig();
		if (config == null || player == null) {
			setStatus(MenuI18n.t("common.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		final boolean previous = player.isLr2Mode();
		if (previous == enabled) {
			setStatus(MenuI18n.tf("menu.profile.lr2ModeStatus",
					MenuI18n.t(enabled ? "common.on" : "common.off")), false);
			dirty = true;
			return true;
		}
		player.setLr2Mode(enabled);
		if (!PlayerConfig.writeWithResult(config.getPlayerpath(), player)) {
			player.setLr2Mode(previous);
			setStatus(MenuI18n.t("common.savePlayerFailed"), true);
			dirty = true;
			return false;
		}
		main.refreshTargetList();
		if (main.getCurrentState() instanceof MusicSelector selector) {
			selector.onScoringRuleConfigChanged();
		}
		setStatus(MenuI18n.tf("menu.profile.lr2ModeStatus",
				MenuI18n.t(enabled ? "common.on" : "common.off")), false);
		dirty = true;
		return true;
	}

	public boolean toggleLr2Mode() {
		return setLr2Mode(!isLr2Mode());
	}

	public boolean isSyncScoring() {
		final PlayerConfig player = main.getPlayerConfig();
		return player != null && player.isSyncScoring();
	}

	public boolean setSyncScoring(boolean enabled) {
		if (PreviewGuard.blocks("syncScoring write")) {
			setStatus(MenuI18n.t("common.previewNoSave"), true);
			dirty = true;
			return false;
		}
		final Config config = main.getConfig();
		final PlayerConfig player = main.getPlayerConfig();
		if (config == null || player == null) {
			setStatus(MenuI18n.t("common.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		final boolean previous = player.isSyncScoring();
		final String previousTargetId = player.getTargetid();
		if (previous == enabled) {
			setStatus(MenuI18n.tf("menu.profile.syncScoringStatus",
					MenuI18n.t(enabled ? "common.on" : "common.off")), false);
			dirty = true;
			return true;
		}
		player.setSyncScoring(enabled);
		if (!enabled && TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID.equals(previousTargetId)) {
			player.setTargetid("MAX");
		}
		if (!PlayerConfig.writeWithResult(config.getPlayerpath(), player)) {
			player.setSyncScoring(previous);
			player.setTargetid(previousTargetId);
			setStatus(MenuI18n.t("common.savePlayerFailed"), true);
			dirty = true;
			return false;
		}
		main.refreshTargetList();
		if (main.getCurrentState() instanceof MusicSelector selector) {
			selector.onScoringRuleConfigChanged();
		}
		setStatus(MenuI18n.tf("menu.profile.syncScoringStatus",
				MenuI18n.t(enabled ? "common.on" : "common.off")), false);
		dirty = true;
		return true;
	}

	public boolean toggleSyncScoring() {
		return setSyncScoring(!isSyncScoring());
	}

	public boolean canSwitchSelectRival() {
		return main.getCurrentState() instanceof MusicSelector;
	}

	public String getActiveSelectRivalLabel() {
		if (!(main.getCurrentState() instanceof MusicSelector selector)) {
			return MenuI18n.t("menu.profile.rivalSelectOnly");
		}
		final PlayerInformation rival = selector.getRival();
		if (rival == null) {
			return MenuI18n.t("menu.profile.rivalNone");
		}
		final ScoreDataCache rivalCache = selector.getRivalScoreDataCache();
		if (rivalCache instanceof VirtualOppositeRuleScoreCache virtualCache) {
			return virtualCache.activeRivalName();
		}
		final RivalDataAccessor rivals = main.getRivalDataAccessor();
		if (rivals != null && rivals.isBoundLocalOppositeRuleRival(rival)) {
			final PlayerConfig player = main.getPlayerConfig();
			return player != null && player.isLr2Mode()
					? VirtualOppositeRuleScoreCache.LABEL_BEATORAJA
					: VirtualOppositeRuleScoreCache.LABEL_LR2;
		}
		final String name = rival.getName();
		return (name != null && !name.isBlank()) ? name : MenuI18n.t("menu.profile.rivalNone");
	}

	public boolean stepSelectRival(int delta) {
		if (!(main.getCurrentState() instanceof MusicSelector selector)) {
			setStatus(MenuI18n.t("menu.profile.rivalSelectOnly"), true);
			dirty = true;
			return false;
		}
		final RivalDataAccessor rivals = main.getRivalDataAccessor();
		final int realCount = rivals != null ? rivals.getRivalCount() : 0;
		final PlayerConfig player = main.getPlayerConfig();
		final PlayerInformation virtualRival = (rivals != null && player != null && player.isSyncScoring())
				? rivals.getLocalOppositeRuleRivalInformation()
				: null;
		final int totalCount = realCount + (virtualRival != null ? 1 : 0);
		final PlayerInformation current = selector.getRival();
		int index = -1;
		for (int i = 0; i < realCount; i++) {
			if (current == rivals.getRivalInformation(i)) {
				index = i;
				break;
			}
		}
		if (index == -1 && virtualRival != null && rivals.isBoundLocalOppositeRuleRival(current)) {
			index = realCount;
		}
		final int step = delta >= 0 ? 1 : -1;
		index = Math.floorMod(index + 1 + step, totalCount + 1) - 1;
		final PlayerInformation next = index == -1 ? null
				: (index < realCount ? rivals.getRivalInformation(index) : virtualRival);
		selector.setRival(next);
		setStatus(MenuI18n.tf("menu.profile.rivalStatus", getActiveSelectRivalLabel()), false);
		dirty = true;
		return true;
	}

	public String getActiveTargetLabel() {
		final PlayerConfig player = main.getPlayerConfig();
		final String rawId = player != null ? player.getTargetid() : null;
		final String id = (rawId != null && !rawId.isBlank()) ? rawId : "MAX";
		if (TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID.equals(id)) {
			final String registeredName = TargetProperty.getTargetName(id);
			if (registeredName != null && !registeredName.isBlank()) {
				return registeredName;
			}
			return player != null && player.isLr2Mode()
					? VirtualOppositeRuleScoreCache.LABEL_BEATORAJA
					: VirtualOppositeRuleScoreCache.LABEL_LR2;
		}
		final String name = TargetProperty.getTargetName(id);
		if (name != null && !name.isBlank()) {
			return name;
		}
		final TargetProperty prop = TargetProperty.getTargetProperty(id);
		if (prop != null && id.equals(prop.id)) {
			final String propName = prop.getName(main);
			if (propName != null && !propName.isBlank()) {
				return propName;
			}
		}
		return id;
	}

	public boolean stepTarget(int delta) {
		if (PreviewGuard.blocks("targetid write")) {
			setStatus(MenuI18n.t("common.previewNoSave"), true);
			dirty = true;
			return false;
		}
		final Config config = main.getConfig();
		final PlayerConfig player = main.getPlayerConfig();
		if (config == null || player == null) {
			setStatus(MenuI18n.t("common.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		final List<String> targets = resolveAvailableTargetIds(player);
		if (targets.isEmpty()) {
			setStatus(MenuI18n.t("common.optionUnavailable"), true);
			dirty = true;
			return false;
		}
		final String previousTargetId = player.getTargetid();
		final int idx = previousTargetId != null ? targets.indexOf(previousTargetId) : -1;
		final int step = delta >= 0 ? 1 : -1;
		final int nextIdx = idx >= 0
				? Math.floorMod(idx + step, targets.size())
				: (step > 0 ? 0 : targets.size() - 1);
		final String nextTargetId = targets.get(nextIdx);
		if (Objects.equals(previousTargetId, nextTargetId)) {
			setStatus(MenuI18n.tf("menu.profile.targetStatus", getActiveTargetLabel()), false);
			dirty = true;
			return true;
		}
		player.setTargetid(nextTargetId);
		if (!PlayerConfig.writeWithResult(config.getPlayerpath(), player)) {
			player.setTargetid(previousTargetId);
			setStatus(MenuI18n.t("common.savePlayerFailed"), true);
			dirty = true;
			return false;
		}
		setStatus(MenuI18n.tf("menu.profile.targetStatus", getActiveTargetLabel()), false);
		dirty = true;
		return true;
	}

	private List<String> resolveAvailableTargetIds(PlayerConfig player) {
		final List<String> result = new ArrayList<>();
		final String[] registered = TargetProperty.getTargets();
		if (registered != null && registered.length > 0) {
			for (String id : registered) {
				if (id != null && !id.isBlank() && !result.contains(id)) {
					result.add(id);
				}
			}
		}
		if (result.isEmpty() && player != null) {
			final String[] configured = player.getTargetlist();
			if (configured != null) {
				for (String id : configured) {
					if (id != null && !id.isBlank() && !result.contains(id)) {
						result.add(id);
					}
				}
			}
			if (player.isSyncScoring() && !result.contains(TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID)) {
				result.add(TargetProperty.LOCAL_OPPOSITE_RULE_TARGET_ID);
			}
		}
		if (result.isEmpty()) {
			result.add("MAX");
		}
		return result;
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
			case KEY_CONFIG -> handleKeyConfigNav(action);
			case SKIN_SETTINGS -> handleSkinSettingsNav(action);
			case LIBRARY -> handleLibraryNav(action);
			case MODS -> handleModsNav(action);
		}
		dirty = true;
	}

	private void handleKeyConfigNav(InGameMenuState.PrePlayNavAction action) {
		if (keyConfigMenuController.isCapturingAny()) {
			return;
		}
		if (keyConfigMenuController.hasActiveConflict() && action == InGameMenuState.PrePlayNavAction.CONFIRM) {
			keyConfigMenuController.retryConflictCapture();
			return;
		}
		if (keyConfigMenuController.getActiveTab() == KeyConfigMenuController.Tab.SHORTCUTS) {
			final List<KeyConfigMenuController.ShortcutRow> rows = keyConfigMenuController.getShortcutRows();
			if (rows.isEmpty()) {
				return;
			}
			final int cur = keyConfigMenuController.getSelectedShortcutIndex();
			switch (action) {
				case UP -> keyConfigMenuController.selectShortcut(Math.floorMod(cur - 1, rows.size()));
				case DOWN -> keyConfigMenuController.selectShortcut(Math.floorMod(cur + 1, rows.size()));
				case CONFIRM -> keyConfigMenuController.startShortcutCapture(cur);
				default -> {
				}
			}
			return;
		}
		final List<KeyConfigMenuController.KeyItem> items = keyConfigMenuController.getKeyItems();
		if (items.isEmpty()) {
			return;
		}
		final int cur = keyConfigMenuController.getSelectedRow();
		switch (action) {
			case UP -> keyConfigMenuController.selectKey(Math.floorMod(cur - 1, items.size()));
			case DOWN -> keyConfigMenuController.selectKey(Math.floorMod(cur + 1, items.size()));
			case LEFT -> keyConfigMenuController.stepMode(-1);
			case RIGHT -> keyConfigMenuController.stepMode(1);
			case CONFIRM -> keyConfigMenuController.startCapture(cur, KeyConfigMenuController.DeviceSlot.ALL);
			default -> {
			}
		}
	}

	private void handleRootNav(InGameMenuState.PrePlayNavAction action) {
		if (rootQuickSpeedOpen) {
			handleRootQuickSpeedNav(action);
			return;
		}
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
					setStatus(selected.hint().isEmpty() ? MenuI18n.t("common.optionUnavailable") : selected.hint(), true);
				}
			}
			default -> {
			}
		}
	}

	private void handleRootQuickSpeedNav(InGameMenuState.PrePlayNavAction action) {
		switch (action) {
			case UP, DOWN -> {
				rootQuickSpeedFocusIndex = rootQuickSpeedFocusIndex == 0 ? 1 : 0;
				focusChanged = true;
				dirty = true;
			}
			case LEFT -> stepSetting(rootQuickSpeedFocusIndex == 0 ? PlaySettingKey.HISPEED : PlaySettingKey.DURATION, -1);
			case RIGHT -> stepSetting(rootQuickSpeedFocusIndex == 0 ? PlaySettingKey.HISPEED : PlaySettingKey.DURATION, 1);
			case CONFIRM -> {
				rootQuickSpeedOpen = false;
				rootQuickSpeedFocusIndex = 0;
				dirty = true;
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
					setStatus(selected.hint().isEmpty() ? MenuI18n.t("common.optionUnavailable") : selected.hint(), true);
				}
			}
			default -> {
			}
		}
	}

	enum TrainerPage {
		ORDER("rt.page.order"), TRAINING("rt.page.training"), RECENT("rt.page.recent");

		final String labelKey;
		TrainerPage(String labelKey) { this.labelKey = labelKey; }
	}

	private TrainerPage trainerPage = TrainerPage.ORDER;

	TrainerPage getTrainerPage() { return trainerPage; }

	void setTrainerPage(TrainerPage page) {
		if (currentView != View.RANDOM_TRAINER || page == null || trainerPage == page) return;
		setAdjustMode(false);
		trainerPage = page;
		focusedIndex = 0;
		if (page != TrainerPage.RECENT) {
			final var rows = randomTrainerMenuController.getNavRows();
			for (int i = 0; i < rows.size(); i++) {
				if (trainerPageFor(rows.get(i).id()) == page) {
					focusedIndex = i;
					break;
				}
			}
		}
		focusChanged = true;
		dirty = true;
	}

	// Keyboard navigation retains the original global row order. Switch the
	// visible page with focus so left / right always adjust the displayed row.
	private static TrainerPage trainerPageFor(RandomTrainerMenuController.RowId id) {
		return switch (id) {
			case TRAINING_SPEED, TRAINING_JUDGE_RANK, MANUAL_IR_POLICY, CONSTRAINED_IR_POLICY,
					CONSTRAINED_AS_TRAINING, RESET_TRAINING, RESET_ALL -> TrainerPage.TRAINING;
			default -> TrainerPage.ORDER;
		};
	}

	private void handleRecentNav(InGameMenuState.PrePlayNavAction action) {
		final var rt = randomTrainerMenuController;
		if (action == InGameMenuState.PrePlayNavAction.LEFT || action == InGameMenuState.PrePlayNavAction.RIGHT) {
			if (rt.isDoublePlayMode()) {
				rt.setActiveSide(1 - rt.getActiveSide());
				focusedIndex = 0;
				focusChanged = true;
				dirty = true;
			}
			return;
		}
		final int side = rt.getActiveSide();
		final int count = rt.getRecentPatterns(side).size();
		if (count == 0) return;
		clampFocus(count);
		switch (action) {
			case UP, DOWN -> {
				focusedIndex = Math.floorMod(focusedIndex + (action == InGameMenuState.PrePlayNavAction.UP ? -1 : 1), count);
				focusChanged = true;
			}
			case CONFIRM -> {
				if (rt.lockRecentPattern(side, focusedIndex)) setTrainerPage(TrainerPage.ORDER);
			}
			default -> {}
		}
	}

	private void adjustTrainerRow(RandomTrainerMenuController.RowId id, int direction) {
		final var rt = randomTrainerMenuController;
		final int side = rt.getActiveSide();
		switch (id) {
			case SAME_COLOR -> rt.editColorRule(side, !rt.getConfig().isSameColor(side));
			case MAX_ORIGINAL_POSITIONS -> rt.stepPositionRule(side, direction);
			default -> rt.stepRow(id, direction);
		}
	}

	private void handleRandomTrainerNav(InGameMenuState.PrePlayNavAction action) {
		if (trainerPage == TrainerPage.RECENT) {
			handleRecentNav(action);
			return;
		}
		final List<RandomTrainerMenuController.NavRow> rows = randomTrainerMenuController.getNavRows();
		if (rows.isEmpty()) {
			return;
		}
		clampFocus(rows.size());
		final RandomTrainerMenuController.NavRow focused = rows.get(focusedIndex);
		switch (action) {
			case UP, DOWN -> {
				setAdjustMode(false);
				final int step = action == InGameMenuState.PrePlayNavAction.UP ? -1 : 1;
				focusedIndex = Math.floorMod(focusedIndex + step, rows.size());
				trainerPage = trainerPageFor(rows.get(focusedIndex).id());
				focusChanged = true;
			}
			case LEFT -> {
				if (focused.enabled() && focused.steppable()) {
					adjustTrainerRow(focused.id(), -1);
				}
			}
			case RIGHT -> {
				if (focused.enabled() && focused.steppable()) {
					adjustTrainerRow(focused.id(), 1);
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
					if (focused.id() == RandomTrainerMenuController.RowId.SAME_COLOR) adjustTrainerRow(focused.id(), 1);
					else randomTrainerMenuController.activateRow(focused.id());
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
				sourcePopoverKey = null;
				focusedIndex = Math.floorMod(focusedIndex - 1, rows.size());
				playSettingsPage = focusedIndex < SettingGroup.SPEED_AND_COVER.keys().size()
						? PlaySettingsPage.SPEED_AND_COVER
						: PlaySettingsPage.JUDGE_AND_CONTROLS;
				focusChanged = true;
			}
			case DOWN -> {
				setAdjustMode(false);
				sourcePopoverKey = null;
				focusedIndex = Math.floorMod(focusedIndex + 1, rows.size());
				playSettingsPage = focusedIndex < SettingGroup.SPEED_AND_COVER.keys().size()
						? PlaySettingsPage.SPEED_AND_COVER
						: PlaySettingsPage.JUDGE_AND_CONTROLS;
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
		final boolean hasLangRow = sys.getActiveTab() == SystemSettingsController.Tab.DISPLAY;
		final int offset = hasLangRow ? 1 : 0;
		final int total = rows.size() + offset;
		if (total <= 0) {
			return;
		}
		clampFocus(total);
		if (action == InGameMenuState.PrePlayNavAction.UP) {
			setAdjustMode(false);
			focusedIndex = Math.floorMod(focusedIndex - 1, total);
			focusChanged = true;
			return;
		}
		if (action == InGameMenuState.PrePlayNavAction.DOWN) {
			setAdjustMode(false);
			focusedIndex = Math.floorMod(focusedIndex + 1, total);
			focusChanged = true;
			return;
		}
		if (hasLangRow && focusedIndex == 0) {
			switch (action) {
				case LEFT -> stepMenuLanguage(-1);
				case RIGHT -> stepMenuLanguage(1);
				case CONFIRM -> cycleMenuLanguage();
				default -> {
				}
			}
			return;
		}
		final SystemSettingsController.SettingRow focused = rows.get(focusedIndex - offset);
		switch (action) {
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

	public static int durationToGreenNumber(int durationMs) {
		return Math.max(GREEN_NUMBER_MIN, Math.max(0, durationMs) * 3 / 5);
	}

	public static int greenNumberToDuration(int greenNumber) {
		final int clamped = Math.max(GREEN_NUMBER_MIN, Math.min(GREEN_NUMBER_MAX, greenNumber));
		final int durationMs = (clamped * 5 + 2) / 3;
		return Math.max(PlayConfig.DURATION_MIN, Math.min(PlayConfig.DURATION_MAX, durationMs));
	}

	public static Object computeSteppedValue(PlaySettingKey key, Object currentValue, int direction) {
		final int dir = direction >= 0 ? 1 : -1;
		return switch (key) {
			case HISPEED -> roundFloat(((Number) currentValue).floatValue() + dir * 0.05f, 100f);
			case DURATION -> greenNumberToDuration(durationToGreenNumber(((Number) currentValue).intValue()) + dir * 5);
			case FIX_HISPEED -> Math.floorMod(((Number) currentValue).intValue() + dir, FIX_HISPEED_LABELS.length);
			case HISPEED_MARGIN -> roundFloat(((Number) currentValue).floatValue() + dir * 0.05f, 100f);
			case LANECOVER, LIFT, HIDDEN -> roundFloat(((Number) currentValue).floatValue() + dir * 0.01f, 1000f);
			case LANECOVER_MARGIN_LOW -> roundFloat(((Number) currentValue).floatValue() + dir * 0.001f, 1000f);
			case LANECOVER_MARGIN_HIGH -> roundFloat(((Number) currentValue).floatValue() + dir * 0.005f, 1000f);
			case LANECOVER_SWITCH_DURATION -> ((Number) currentValue).intValue() + dir * 50;
			case CONSTANT_FADEIN_TIME -> ((Number) currentValue).intValue() + dir * 10;
			case NOTE_VISIBILITY -> Math.floorMod(((Number) currentValue).intValue() + dir, NOTE_VISIBILITY_KEYS.length);
			case JUDGETIMING -> ((Number) currentValue).intValue() + dir;
			case ESC_SHORT_PRESS_DURATION -> ((Number) currentValue).intValue() + dir * 10;
			case ESC_ABORT_PRESS_DURATION, EXIT_PRESS_DURATION -> ((Number) currentValue).intValue() + dir * 100;
			case ENABLE_LANECOVER, ENABLE_LIFT, ENABLE_HIDDEN, CONSTANT, HISPEED_AUTO_ADJUST,
					ANALOG_SCRATCH_HISPEED, AUTO_JUDGETIMING -> !Boolean.TRUE.equals(currentValue);
		};
	}

	private static float roundFloat(float value, float scale) {
		return Math.round(value * scale) / scale;
	}

	public static String labelFor(PlaySettingKey key) {
		return switch (key) {
			case HISPEED -> MenuI18n.t("menu.play.key.hispeed");
			case DURATION -> MenuI18n.t("menu.play.key.duration");
			case FIX_HISPEED -> MenuI18n.t("menu.play.key.fixHispeed");
			case HISPEED_MARGIN -> MenuI18n.t("menu.play.key.hispeedMargin");
			case LANECOVER -> MenuI18n.t("menu.play.key.lanecover");
			case ENABLE_LANECOVER -> MenuI18n.t("menu.play.key.enableLanecover");
			case LIFT -> MenuI18n.t("menu.play.key.lift");
			case ENABLE_LIFT -> MenuI18n.t("menu.play.key.enableLift");
			case HIDDEN -> MenuI18n.t("menu.play.key.hidden");
			case ENABLE_HIDDEN -> MenuI18n.t("menu.play.key.enableHidden");
			case LANECOVER_MARGIN_LOW -> MenuI18n.t("menu.play.key.lanecoverMarginLow");
			case LANECOVER_MARGIN_HIGH -> MenuI18n.t("menu.play.key.lanecoverMarginHigh");
			case LANECOVER_SWITCH_DURATION -> MenuI18n.t("menu.play.key.lanecoverSwitchDuration");
			case CONSTANT -> MenuI18n.t("menu.play.key.constant");
			case CONSTANT_FADEIN_TIME -> MenuI18n.t("menu.play.key.constantFadein");
			case NOTE_VISIBILITY -> MenuI18n.t("menu.play.key.noteVisibility");
			case HISPEED_AUTO_ADJUST -> MenuI18n.t("menu.play.key.hispeedAutoAdjust");
			case ANALOG_SCRATCH_HISPEED -> MenuI18n.t("menu.play.key.analogScratchHispeed");
			case JUDGETIMING -> MenuI18n.t("menu.play.key.judgetiming");
			case AUTO_JUDGETIMING -> MenuI18n.t("menu.play.key.autoJudgetiming");
			case ESC_SHORT_PRESS_DURATION -> labelOrFallback("menu.play.key.escShortDuration", "ESC Menu Tap");
			case ESC_ABORT_PRESS_DURATION -> MenuI18n.t("menu.play.key.escAbortDuration");
			case EXIT_PRESS_DURATION -> labelOrFallback("menu.play.key.exitPressDuration", "START+SELECT Exit");
		};
	}

	private static String labelOrFallback(String key, String fallback) {
		final String localized = MenuI18n.t(key);
		return key.equals(localized) ? fallback : localized;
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
				yield idx >= 0 && idx < NOTE_VISIBILITY_KEYS.length ? MenuI18n.t(NOTE_VISIBILITY_KEYS[idx]) : String.valueOf(idx);
			}
			case DURATION -> Integer.toString(durationToGreenNumber(((Number) value).intValue()));
			case LANECOVER_SWITCH_DURATION, CONSTANT_FADEIN_TIME,
					ESC_SHORT_PRESS_DURATION, ESC_ABORT_PRESS_DURATION, EXIT_PRESS_DURATION ->
					((Number) value).intValue() + " ms";
			case JUDGETIMING -> {
				int v = ((Number) value).intValue();
				yield (v > 0 ? "+" : "") + v + " ms";
			}
			case ENABLE_LANECOVER, ENABLE_LIFT, ENABLE_HIDDEN, CONSTANT, HISPEED_AUTO_ADJUST,
					ANALOG_SCRATCH_HISPEED, AUTO_JUDGETIMING -> MenuI18n.t(Boolean.TRUE.equals(value) ? "common.on" : "common.off");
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
			return MenuI18n.t("menu.play.tier.auto");
		}
		return switch (tier) {
			case DEFAULT -> MenuI18n.t("menu.play.tier.default");
			case GLOBAL -> MenuI18n.t("menu.play.tier.global");
			case MODE -> MenuI18n.t("menu.play.tier.mode");
			case SKIN -> MenuI18n.t("menu.play.tier.skin");
			case SESSION -> MenuI18n.t("menu.play.tier.session");
		};
	}

	public static String timingLabel(ApplyTiming timing) {
		if (timing == null) {
			return "";
		}
		return switch (timing) {
			case IMMEDIATE -> MenuI18n.t("menu.play.timing.immediate");
			case NEXT_PLAY -> MenuI18n.t("menu.play.timing.nextPlay");
			case RESTART -> MenuI18n.t("menu.play.timing.restart");
		};
	}

	public static String formatDefaultSaveTarget(SettingTier tier) {
		if (tier == SettingTier.SESSION) {
			return MenuI18n.t("menu.play.saveTarget.session");
		}
		if (tier == SettingTier.SKIN) {
			return MenuI18n.t("menu.play.saveTarget.skin");
		}
		return MenuI18n.t("menu.play.saveTarget.follow");
	}

	public static String formatExplicitEditTarget(SettingTier tier) {
		if (tier == null) {
			return MenuI18n.t("menu.play.editTarget.auto");
		}
		return switch (tier) {
			case GLOBAL -> MenuI18n.t("menu.play.editTarget.global");
			case MODE -> MenuI18n.t("menu.play.editTarget.mode");
			case SKIN -> MenuI18n.t("menu.play.editTarget.skin");
			case SESSION -> MenuI18n.t("menu.play.editTarget.session");
			default -> MenuI18n.t("menu.play.editTarget.auto");
		};
	}
}
