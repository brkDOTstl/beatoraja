package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input.Keys;

import bms.model.Mode;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.MainState.MainStateType;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlayModeConfig.ControllerConfig;
import bms.player.beatoraja.PlayModeConfig.KeyboardConfig;
import bms.player.beatoraja.PlayModeConfig.MidiConfig;
import bms.player.beatoraja.PlayModeConfig.MouseScratchConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.config.KeyConfiguration;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.controller.BMControllerInputProcessor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;
import bms.player.beatoraja.input.keyboard.KeyboardShortcut;
import bms.player.beatoraja.input.midi.MidiInputProcessor;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.preview.PreviewGuard;

/**
 * Pure-Java, headless-testable controller for the native in-game Key Configuration panel.
 *
 * <p>Supports all 7 BMS key modes plus independent 2P side layouts, single-device capture and
 * clearing (never wiping unrelated devices), live controller discovery/selection by button press,
 * music-select input mode switching, and keyboard shortcut chord editing with atomic disk
 * persistence and rollback on save failure.
 */
public final class KeyConfigMenuController {

	public enum Tab {
		PLAY_KEYS("kc.tab.playKeys"),
		SHORTCUTS("kc.tab.shortcuts");

		private final String labelKey;

		Tab(String labelKey) {
			this.labelKey = labelKey;
		}

		public String label() {
			return MenuI18n.t(labelKey);
		}
	}

	public enum DeviceSlot {
		ALL(-1, "kc.slot.all"),
		KEYBOARD(0, "kc.slot.keyboard"),
		CONTROLLER_1(1, "kc.slot.controller1"),
		CONTROLLER_2(2, "kc.slot.controller2"),
		MIDI(3, "kc.slot.midi");

		private final int slotIndex;
		private final String labelKey;

		DeviceSlot(int slotIndex, String labelKey) {
			this.slotIndex = slotIndex;
			this.labelKey = labelKey;
		}

		public int slotIndex() {
			return slotIndex;
		}

		public String label() {
			return MenuI18n.t(labelKey);
		}
	}

	public record KeyItem(
			int rowIndex,
			int keyCodeIndex,
			String label,
			String keyboardText,
			String controller1Text,
			String controller2Text,
			String midiText,
			boolean selected,
			boolean waiting,
			DeviceSlot waitingSlot) {
	}

	public record ShortcutRow(
			int index,
			KeyboardShortcut shortcut,
			String label,
			String bindingText,
			String scopeText,
			boolean selected,
			boolean capturing) {
	}

	public record CaptureConflict(
			int targetRow,
			DeviceSlot slot,
			int inputCode,
			String inputName,
			int conflictingRow,
			String conflictingLabel) {
	}

	private static final String[] MODE_NAMES = {
			"5 KEYS", "7 KEYS", "9 KEYS", "10 KEYS", "14 KEYS", "24 KEYS", "24 KEYS DOUBLE"
	};

	private static final Mode[] MODE_HINT = {
			Mode.BEAT_5K, Mode.BEAT_7K, Mode.POPN_9K, Mode.BEAT_10K, Mode.BEAT_14K,
			Mode.KEYBOARD_24K, Mode.KEYBOARD_24K_DOUBLE
	};

	private static final int[] INDEPENDENT_MODE_ORDER = {
			0, MODE_NAMES.length, 1, MODE_NAMES.length + 1, 2, 3, 4, 5, MODE_NAMES.length + 5, 6
	};

	private static final String[] SELECT_KEY_LABELS = { "7 KEYS", "9 KEYS", "14 KEYS" };

	private static final String[][] KEYS = {
			{ "1 KEY", "2 KEY", "3 KEY", "4 KEY", "5 KEY", "F-SCR", "R-SCR", "START", "SELECT", "FUNCTION" },
			{ "1 KEY", "2 KEY", "3 KEY", "4 KEY", "5 KEY", "6 KEY", "7 KEY", "F-SCR", "R-SCR", "START", "SELECT", "FUNCTION" },
			{ "1 KEY", "2 KEY", "3 KEY", "4 KEY", "5 KEY", "6 KEY", "7 KEY", "8 KEY", "9 KEY", "START", "SELECT", "FUNCTION" },
			{ "1P-1 KEY", "1P-2 KEY", "1P-3 KEY", "1P-4 KEY", "1P-5 KEY", "1P-F-SCR",
					"1P-R-SCR", "2P-1 KEY", "2P-2 KEY", "2P-3 KEY", "2P-4 KEY", "2P-5 KEY",
					"2P-F-SCR", "2P-R-SCR", "START", "SELECT", "FUNCTION" },
			{ "1P-1 KEY", "1P-2 KEY", "1P-3 KEY", "1P-4 KEY", "1P-5 KEY", "1P-6 KEY", "1P-7 KEY", "1P-F-SCR",
					"1P-R-SCR", "2P-1 KEY", "2P-2 KEY", "2P-3 KEY", "2P-4 KEY", "2P-5 KEY", "2P-6 KEY", "2P-7 KEY",
					"2P-F-SCR", "2P-R-SCR", "START", "SELECT", "FUNCTION" },
			{ "C1", "C#1", "D1", "D#1", "E1", "F1", "F#1", "G1", "G#1", "A1", "A#1", "B1", "C2", "C#2", "D2", "D#2",
					"E2", "F2", "F#2", "G2", "G#2", "A2", "A#2", "B2", "WHEEL-UP", "WHEEL-DOWN", "START", "SELECT", "FUNCTION" },
			{ "1P-C1", "1P-C#1", "1P-D1", "1P-D#1", "1P-E1", "1P-F1", "1P-F#1", "1P-G1", "1P-G#1", "1P-A1", "1P-A#1",
					"1P-B1", "1P-C2", "1P-C#2", "1P-D2", "1P-D#2", "1P-E2", "1P-F2", "1P-F#2", "1P-G2", "1P-G#2",
					"1P-A2", "1P-A#2", "1P-B2", "1P-WHEEL-UP", "1P-WHEEL-DOWN", "2P-C1", "2P-C#1", "2P-D1", "2P-D#1",
					"2P-E1", "2P-F1", "2P-F#1", "2P-G1", "2P-G#1", "2P-A1", "2P-A#1", "2P-B1", "2P-C2", "2P-C#2",
					"2P-D2", "2P-D#2", "2P-E2", "2P-F2", "2P-F#2", "2P-G2", "2P-G#2", "2P-A2", "2P-A#2", "2P-B2",
					"2P-WHEEL-UP", "2P-WHEEL-DOWN", "START", "SELECT", "FUNCTION" }
	};

	private static final int[][] KEYSA = {
			{ 0, 1, 2, 3, 4, 5, 6, -1, -2, -3 },
			{ 0, 1, 2, 3, 4, 5, 6, 7, 8, -1, -2, -3 },
			{ 0, 1, 2, 3, 4, 5, 6, 7, 8, -1, -2, -3 },
			{ 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, -1, -2, -3 },
			{ 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, -1, -2, -3 },
			{ 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, -1, -2, -3 },
			{ 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28,
					29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42, 43, 44, 45, 46, 47, 48, 49, 50, 51, -1, -2, -3 }
	};

	private static final int PLAYER_OFFSET = 100;
	private static final KeyboardShortcut[] SHORTCUTS = KeyboardShortcut.values();

	private final MainController main;

	private Tab activeTab = Tab.PLAY_KEYS;
	private int mode = 1; // Default Mode.BEAT_7K
	private int modeSlot = 2; // INDEPENDENT_MODE_ORDER[2] == 1 (BEAT_7K 1P)
	private boolean editingRightSide;
	private int selectedRow;
	private int selectedShortcutIndex;
	private int activeBindingColumn = 0; // 0 = Column 1, 1 = Column 2
	private int pendingEmptyProfileSlot = -1;

	private boolean capturingKey;
	private DeviceSlot captureSlot = DeviceSlot.ALL;
	private boolean capturingShortcut;
	private int deviceSelectionSlot = -1;
	private CaptureConflict activeConflict;
	private String lastCapturedSummary = "";
	private boolean mirrorView;

	private PlayModeConfig activePlayModeConfig;
	private KeyboardConfig keyboardConfig;
	private ControllerConfig[] controllerConfigs;
	private MidiConfig midiConfig;
	private BMControllerInputProcessor[] knownControllers;

	private String statusMessage = "";
	private boolean statusError;
	private boolean dirty = true;

	public KeyConfigMenuController(MainController main) {
		this.main = Objects.requireNonNull(main, "main");
	}

	// ---- Lifecycle -----------------------------------------------------------------------------

	public void onOpen(Mode preferredMode) {
		activeConflict = null;
		pendingEmptyProfileSlot = -1;
		lastCapturedSummary = "";
		stopAllCapturesQuietly();
		final PlayerConfig player = resolvePlayerConfig();
		final Mode targetMode = preferredMode != null ? preferredMode : Mode.BEAT_7K;
		final PlaySide preferredSide = player != null && PlaySide.supports(targetMode)
				? player.getActivePlaySide() : PlaySide.P1;
		selectModeInternal(targetMode, preferredSide);

		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (input != null) {
			final BMControllerInputProcessor[] controllers = input.getBMInputProcessor();
			knownControllers = controllers;
			if (controllers != null) {
				for (BMControllerInputProcessor controller : controllers) {
					if (controller != null) {
						controller.setEnable(true);
						controller.setAssignmentTrace(false);
						controller.setDeviceSelectionCapture(false);
						controller.setLastPressedButton(-1);
					}
				}
			}
			final KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();
			if (kb != null) {
				kb.setLastPressedKey(-1);
				if (kb.getMouseScratchInput() != null) {
					kb.getMouseScratchInput().setLastMouseScratch(-1);
				}
				kb.setShortcutEditorActive(activeTab == Tab.SHORTCUTS);
			}
			final MidiInputProcessor midi = input.getMidiInputProcessor();
			if (midi != null) {
				midi.clearLastPressedKey();
			}
		}

		clearStatus();
		dirty = true;
	}

	public void onClose() {
		activeConflict = null;
		stopAllCapturesQuietly();
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (input != null) {
			final KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();
			if (kb != null) {
				kb.setShortcutEditorActive(false);
			}
			reapplyActiveInputConfig(input);
		}
		dirty = true;
	}

	// ---- State & Queries -----------------------------------------------------------------------

	public Tab getActiveTab() {
		return activeTab;
	}

	public void setActiveTab(Tab tab) {
		if (tab == null) {
			return;
		}
		if (tab != activeTab) {
			activeConflict = null;
			stopAllCapturesQuietly();
			activeTab = tab;
			clearStatus();
			dirty = true;
		}
		final KeyBoardInputProcesseor kb = getKeyboardProcessor();
		if (kb != null) {
			kb.setShortcutEditorActive(activeTab == Tab.SHORTCUTS);
		}
	}

	public Mode getActiveMode() {
		syncActiveMode();
		return MODE_HINT[mode];
	}

	public int getModeIndex() {
		syncActiveMode();
		return mode;
	}

	public boolean isEditingRightSide() {
		syncActiveMode();
		return editingRightSide;
	}

	public boolean supportsSideSwitch() {
		syncActiveMode();
		return PlaySide.supports(MODE_HINT[mode]);
	}

	public PlaySide getActivePlaySide() {
		syncActiveMode();
		return PlaySide.supports(MODE_HINT[mode]) && editingRightSide ? PlaySide.P2 : PlaySide.P1;
	}

	public boolean togglePlaySide() {
		syncActiveMode();
		if (!PlaySide.supports(MODE_HINT[mode])) {
			return false;
		}
		return switchPlaySide(editingRightSide ? PlaySide.P1 : PlaySide.P2);
	}

	public boolean switchPlaySide(PlaySide targetSide) {
		syncActiveMode();
		if (!PlaySide.supports(MODE_HINT[mode]) || targetSide == null) {
			return false;
		}
		final boolean wantRight = targetSide == PlaySide.P2;
		activeConflict = null;
		pendingEmptyProfileSlot = -1;
		stopAllCapturesQuietly();
		final int targetModeId = wantRight ? (mode + MODE_NAMES.length) : mode;
		for (int s = 0; s < INDEPENDENT_MODE_ORDER.length; s++) {
			if (INDEPENDENT_MODE_ORDER[s] == targetModeId) {
				modeSlot = s;
				break;
			}
		}
		syncActiveMode();
		final PlayerConfig player = resolvePlayerConfig();
		if (player != null) {
			player.setActivePlaySide(targetSide);
			if (main.getCurrentState() instanceof bms.player.beatoraja.select.MusicSelector selector) {
				selector.setSelectedPlaySide(targetSide);
			}
			main.saveConfigAndReportPlayerResult();
		}
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (input != null) {
			input.resetAllKeyState();
			input.resetStartSelect();
			reapplyActiveInputConfig(input);
		}
		clearStatus();
		dirty = true;
		return true;
	}

	public int getActiveBindingColumn() {
		return activeBindingColumn;
	}

	public void setActiveBindingColumn(int column) {
		final int clamped = column == 1 ? 1 : 0;
		activeConflict = null;
		if (isCapturingAny()) {
			stopAllCapturesQuietly();
		}
		if (activeBindingColumn != clamped) {
			activeBindingColumn = clamped;
			clearStatus();
			dirty = true;
		}
	}

	public int getActiveProfileSlot() {
		syncActiveMode();
		final PlayerConfig player = resolvePlayerConfig();
		return player != null ? player.getActiveKeyBindingSlot(MODE_HINT[mode], getActivePlaySide()) : 0;
	}

	public boolean isProfileSlotPopulated(int slotIndex) {
		syncActiveMode();
		final PlayerConfig player = resolvePlayerConfig();
		return player != null && player.isKeyBindingSlotPopulated(MODE_HINT[mode], getActivePlaySide(), slotIndex);
	}

	public int getPopulatedProfileSlotCount() {
		syncActiveMode();
		final PlayerConfig player = resolvePlayerConfig();
		return player != null ? player.getPopulatedKeyBindingSlotCount(MODE_HINT[mode], getActivePlaySide()) : 1;
	}

	public int getPendingEmptyProfileSlot() {
		return pendingEmptyProfileSlot;
	}

	public void clearPendingEmptyProfileSlot() {
		if (pendingEmptyProfileSlot != -1) {
			pendingEmptyProfileSlot = -1;
			dirty = true;
		}
	}

	public String getActiveSlotDefaultDescriptionKey() {
		final int slot = getActiveProfileSlot();
		return switch (slot) {
			case 0 -> "kc.slot.default.keyboard";
			case 1 -> "kc.slot.default.controller";
			case 2 -> "kc.slot.default.midi";
			default -> "kc.slot.default.empty";
		};
	}

	public boolean selectProfileSlot(int slotIndex) {
		if (blockedByPreview()) {
			return false;
		}
		if (!syncActiveMode() || slotIndex < 0 || slotIndex >= PlayerConfig.MAX_KEY_BINDING_SLOTS) {
			return false;
		}
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			return false;
		}
		activeConflict = null;
		stopAllCapturesQuietly();
		final Mode activeMode = MODE_HINT[mode];
		final PlaySide side = getActivePlaySide();
		if (!player.isKeyBindingSlotPopulated(activeMode, side, slotIndex)) {
			pendingEmptyProfileSlot = slotIndex;
			setStatus(MenuI18n.tf("kc.status.slotEmptyPrompt", slotIndex + 1), false);
			dirty = true;
			return false;
		}
		pendingEmptyProfileSlot = -1;
		final int prevSlot = player.getActiveKeyBindingSlot(activeMode, side);
		if (prevSlot == slotIndex) {
			dirty = true;
			return true;
		}
		final PlayerConfig.KeyBindingSlotBank bankSnapshot = player.copyKeyBindingSlotBank(activeMode, side);
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, activeMode);
		if (!player.switchKeyBindingSlot(activeMode, side, slotIndex)) {
			return false;
		}
		syncActiveMode();
		final boolean ok = persistSlotBankWithRollback(
				activeMode, side, bankSnapshot, snapshot,
				MenuI18n.tf("kc.status.slotSwitched", slotIndex + 1));
		if (ok) {
			rebindLiveInputAfterSlotChange();
		}
		return ok;
	}

	public boolean copyCurrentToProfileSlot(int slotIndex) {
		if (blockedByPreview() || !syncActiveMode()
				|| slotIndex < 0 || slotIndex >= PlayerConfig.MAX_KEY_BINDING_SLOTS) {
			return false;
		}
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			return false;
		}
		activeConflict = null;
		stopAllCapturesQuietly();
		final Mode activeMode = MODE_HINT[mode];
		final PlaySide side = getActivePlaySide();
		final PlayerConfig.KeyBindingSlotBank bankSnapshot = player.copyKeyBindingSlotBank(activeMode, side);
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, activeMode);
		player.copyCurrentToKeyBindingSlot(activeMode, side, slotIndex);
		pendingEmptyProfileSlot = -1;
		syncActiveMode();
		final boolean ok = persistSlotBankWithRollback(
				activeMode, side, bankSnapshot, snapshot,
				MenuI18n.tf("kc.status.slotCopied", slotIndex + 1));
		if (ok) {
			rebindLiveInputAfterSlotChange();
		}
		return ok;
	}

	public boolean createEmptyProfileSlot(int slotIndex) {
		if (blockedByPreview() || !syncActiveMode()
				|| slotIndex < 0 || slotIndex >= PlayerConfig.MAX_KEY_BINDING_SLOTS) {
			return false;
		}
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			return false;
		}
		activeConflict = null;
		stopAllCapturesQuietly();
		final Mode activeMode = MODE_HINT[mode];
		final PlaySide side = getActivePlaySide();
		final PlayerConfig.KeyBindingSlotBank bankSnapshot = player.copyKeyBindingSlotBank(activeMode, side);
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, activeMode);
		player.createEmptyKeyBindingSlot(activeMode, side, slotIndex);
		pendingEmptyProfileSlot = -1;
		syncActiveMode();
		final boolean ok = persistSlotBankWithRollback(
				activeMode, side, bankSnapshot, snapshot,
				MenuI18n.tf("kc.status.slotCreatedEmpty", slotIndex + 1));
		if (ok) {
			rebindLiveInputAfterSlotChange();
		}
		return ok;
	}

	public boolean deleteProfileSlot(int slotIndex) {
		if (blockedByPreview() || !syncActiveMode()
				|| slotIndex < 0 || slotIndex >= PlayerConfig.MAX_KEY_BINDING_SLOTS) {
			return false;
		}
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			return false;
		}
		final Mode activeMode = MODE_HINT[mode];
		final PlaySide side = getActivePlaySide();
		if (player.getPopulatedKeyBindingSlotCount(activeMode, side) <= 1) {
			setStatus(MenuI18n.t("kc.status.slotDeleteLastBlocked"), true);
			dirty = true;
			return false;
		}
		activeConflict = null;
		pendingEmptyProfileSlot = -1;
		stopAllCapturesQuietly();
		final PlayerConfig.KeyBindingSlotBank bankSnapshot = player.copyKeyBindingSlotBank(activeMode, side);
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, activeMode);
		if (!player.deleteKeyBindingSlot(activeMode, side, slotIndex)) {
			return false;
		}
		syncActiveMode();
		final boolean ok = persistSlotBankWithRollback(
				activeMode, side, bankSnapshot, snapshot,
				MenuI18n.tf("kc.status.slotDeleted", slotIndex + 1));
		if (ok) {
			rebindLiveInputAfterSlotChange();
		}
		return ok;
	}

	/**
	 * Explicit user Reset Default for the active profile slot (#1028):
	 * Slot 1 = Keyboard default, Slot 2 = Controller default, Slot 3 = MIDI default, Slots 4-8 = Empty unbound.
	 */
	public boolean restoreActiveSlotDefault() {
		if (blockedByPreview() || !syncActiveMode()) {
			return false;
		}
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			return false;
		}
		activeConflict = null;
		pendingEmptyProfileSlot = -1;
		stopAllCapturesQuietly();
		final Mode activeMode = MODE_HINT[mode];
		final PlaySide side = getActivePlaySide();
		final int slotIdx = player.getActiveKeyBindingSlot(activeMode, side);
		final PlayerConfig.KeyBindingSlotBank bankSnapshot = player.copyKeyBindingSlotBank(activeMode, side);
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, activeMode);
		player.resetKeyBindingSlotToDefault(activeMode, side, slotIdx);
		syncActiveMode();
		final String desc = MenuI18n.t(getActiveSlotDefaultDescriptionKey());
		final boolean ok = persistSlotBankWithRollback(
				activeMode, side, bankSnapshot, snapshot,
				MenuI18n.tf("kc.status.slotResetDefault", slotIdx + 1, desc));
		if (ok) {
			rebindLiveInputAfterSlotChange();
		}
		return ok;
	}

	private boolean persistSlotBankWithRollback(
			Mode activeMode,
			PlaySide side,
			PlayerConfig.KeyBindingSlotBank bankSnapshot,
			PlayModeSnapshot liveSnapshot,
			String successMessage) {
		final PlayerConfig player = resolvePlayerConfig();
		final boolean saved = main.saveConfigAndReportPlayerResult();
		if (!saved) {
			if (player != null) {
				player.restoreKeyBindingSlotBank(activeMode, side, bankSnapshot);
				if (liveSnapshot != null) {
					liveSnapshot.restore(player.getPlayInputConfig(activeMode, side));
				}
			}
			syncActiveMode();
			setStatus(MenuI18n.t("kc.status.saveFailed"), true);
			dirty = true;
			return false;
		}
		setStatus(successMessage, false);
		dirty = true;
		return true;
	}

	private void rebindLiveInputAfterSlotChange() {
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (input != null) {
			input.resetAllKeyState();
			input.resetStartSelect();
			reapplyActiveInputConfig(input);
		}
	}

	public String getSlotBindingText(int rowIndex, DeviceSlot slot, int column) {
		syncActiveMode();
		if (slot == null || rowIndex < 0 || rowIndex >= KEYSA[mode].length) {
			return "";
		}
		final int codeIdx = KEYSA[mode][rowIndex];
		final int col = column == 1 ? 1 : 0;
		return switch (slot) {
			case KEYBOARD -> formatKeyboardSlotText(codeIdx, col);
			case CONTROLLER_1 -> formatControllerSlotText(0, codeIdx, col);
			case CONTROLLER_2 -> hasController2() ? formatControllerSlotText(1, codeIdx, col) : "";
			case MIDI -> formatMidiSlotText(codeIdx, col);
			case ALL -> "";
		};
	}

	/**
	 * Pure read-only slot binding lookup for a specific {@link PlaySide} (e.g. rendering both 1P
	 * and 2P decks simultaneously on SP key-config screens).
	 *
	 * <p>Guaranteed side-effect free: never switches play side, never writes to disk, never resets
	 * live input, never cancels an active capture/conflict, and never mutates {@link PlayerConfig}
	 * or controller state. For DP modes (where {@link PlaySide#supports(Mode)} is {@code false}),
	 * {@code side} is ignored and the existing mode row mapping is used directly.
	 */
	public String getSlotBindingText(PlaySide side, int rowIndex, DeviceSlot slot, int column) {
		if (slot == null || slot == DeviceSlot.ALL) {
			return "";
		}
		final int safeSlot = Math.floorMod(modeSlot, INDEPENDENT_MODE_ORDER.length);
		final int modeId = modeIdAt(safeSlot, true);
		final int currentMode = modeId % MODE_NAMES.length;
		if (rowIndex < 0 || rowIndex >= KEYSA[currentMode].length) {
			return "";
		}
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			return "";
		}
		final Mode activeMode = MODE_HINT[currentMode];
		final PlaySide effectiveSide;
		if (!PlaySide.supports(activeMode)) {
			effectiveSide = PlaySide.P1;
		} else if (side != null) {
			effectiveSide = side;
		} else {
			effectiveSide = modeId >= MODE_NAMES.length ? PlaySide.P2 : PlaySide.P1;
		}
		final PlayModeConfig pmc = player.peekPlayInputConfig(activeMode, effectiveSide);
		if (pmc == null) {
			return "";
		}
		final int codeIdx = KEYSA[currentMode][rowIndex];
		final int col = column == 1 ? 1 : 0;
		return switch (slot) {
			case KEYBOARD -> formatKeyboardSlotText(pmc.getKeyboardConfig(), codeIdx, col);
			case CONTROLLER_1 -> formatControllerSlotText(pmc.getController(), 0, codeIdx, col);
			case CONTROLLER_2 -> formatControllerSlotText(pmc.getController(), 1, codeIdx, col);
			case MIDI -> formatMidiSlotText(pmc.getMidiConfig(), codeIdx, col);
			case ALL -> "";
		};
	}

	public int getRowTotalBindingCount(int rowIndex) {
		syncActiveMode();
		if (rowIndex < 0 || rowIndex >= KEYSA[mode].length) {
			return 0;
		}
		final int codeIdx = KEYSA[mode][rowIndex];
		int count = 0;
		if (!formatKeyboardSlotText(codeIdx, 0).isEmpty()) count++;
		if (!formatKeyboardSlotText(codeIdx, 1).isEmpty()) count++;
		if (!formatControllerSlotText(0, codeIdx, 0).isEmpty()) count++;
		if (!formatControllerSlotText(0, codeIdx, 1).isEmpty()) count++;
		if (hasController2()) {
			if (!formatControllerSlotText(1, codeIdx, 0).isEmpty()) count++;
			if (!formatControllerSlotText(1, codeIdx, 1).isEmpty()) count++;
		}
		if (!formatMidiSlotText(codeIdx, 0).isEmpty()) count++;
		if (!formatMidiSlotText(codeIdx, 1).isEmpty()) count++;
		return count;
	}

	/** Distinct count of devices (Keyboard, C1, C2, MIDI) that have at least one column bound on {@code rowIndex}. */
	public int getBoundDeviceCount(int rowIndex) {
		int count = 0;
		if (isDeviceBoundOnRow(rowIndex, DeviceSlot.KEYBOARD)) count++;
		if (isDeviceBoundOnRow(rowIndex, DeviceSlot.CONTROLLER_1)) count++;
		if (hasController2() && isDeviceBoundOnRow(rowIndex, DeviceSlot.CONTROLLER_2)) count++;
		if (isDeviceBoundOnRow(rowIndex, DeviceSlot.MIDI)) count++;
		return count;
	}

	/** Whether {@code slot} has a binding in either Column 1 or Column 2 for {@code rowIndex}. */
	public boolean isDeviceBoundOnRow(int rowIndex, DeviceSlot slot) {
		syncActiveMode();
		if (slot == null || slot == DeviceSlot.ALL || rowIndex < 0 || rowIndex >= KEYSA[mode].length) {
			return false;
		}
		if (slot == DeviceSlot.CONTROLLER_2 && !hasController2()) {
			return false;
		}
		final int codeIdx = KEYSA[mode][rowIndex];
		return switch (slot) {
			case KEYBOARD -> !formatKeyboardSlotText(codeIdx, 0).isEmpty()
					|| !formatKeyboardSlotText(codeIdx, 1).isEmpty();
			case CONTROLLER_1 -> !formatControllerSlotText(0, codeIdx, 0).isEmpty()
					|| !formatControllerSlotText(0, codeIdx, 1).isEmpty();
			case CONTROLLER_2 -> !formatControllerSlotText(1, codeIdx, 0).isEmpty()
					|| !formatControllerSlotText(1, codeIdx, 1).isEmpty();
			case MIDI -> !formatMidiSlotText(codeIdx, 0).isEmpty()
					|| !formatMidiSlotText(codeIdx, 1).isEmpty();
			case ALL -> false;
		};
	}

	/**
	 * Live non-capturing physical press state across all devices and both binding columns for {@code rowIndex}.
	 * Always returns {@code false} while capturing, when disconnected, or when focus is lost.
	 */
	public boolean isRowPhysicallyPressed(int rowIndex) {
		if (isCapturingAny() || !syncActiveMode() || rowIndex < 0 || rowIndex >= KEYSA[mode].length) {
			return false;
		}
		final int codeIdx = KEYSA[mode][rowIndex];
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (input == null) {
			return false;
		}
		// 1. Keyboard (Column 1 & Column 2)
		if (Gdx.input != null && keyboardConfig != null) {
			final int k0 = getKeyboardKeyAssign(codeIdx, 0);
			if (k0 >= 0 && Gdx.input.isKeyPressed(k0)) {
				return true;
			}
			final int k1 = getKeyboardKeyAssign(codeIdx, 1);
			if (k1 >= 0 && Gdx.input.isKeyPressed(k1)) {
				return true;
			}
		}
		// 2. Controllers (Column 1 & Column 2 on matched connected device)
		if (controllerConfigs != null) {
			for (int devIdx = 0; devIdx < controllerConfigs.length; devIdx++) {
				final BMControllerInputProcessor liveCtrl = resolveLiveControllerForDeviceIndex(input, devIdx);
				if (liveCtrl == null || !liveCtrl.isConnected()) {
					continue;
				}
				final int b0 = getControllerKeyAssign(devIdx, codeIdx, 0);
				if (b0 >= 0 && liveCtrl.isButtonPhysicallyPressed(b0)) {
					return true;
				}
				final int b1 = getControllerKeyAssign(devIdx, codeIdx, 1);
				if (b1 >= 0 && liveCtrl.isButtonPhysicallyPressed(b1)) {
					return true;
				}
			}
		}
		// 3. MIDI (Column 1 & Column 2)
		final MidiInputProcessor midi = input.getMidiInputProcessor();
		if (midi != null && midiConfig != null) {
			final MidiConfig.Input m0 = getMidiKeyAssign(codeIdx, 0);
			if (m0 != null && midi.isInputPhysicallyPressed(m0)) {
				return true;
			}
			final MidiConfig.Input m1 = getMidiKeyAssign(codeIdx, 1);
			if (m1 != null && midi.isInputPhysicallyPressed(m1)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Live non-capturing turntable spin direction for side {@code 0} (1P) or {@code 1} (2P):
	 * {@code +1} = F-SCR active (clockwise), {@code -1} = R-SCR active (counter-clockwise),
	 * {@code 0} = idle, capturing, or both simultaneously active.
	 */
	public int getTurntableSpinDirection(int side) {
		if (isCapturingAny() || !syncActiveMode()) {
			return 0;
		}
		final int[] rows = resolveScratchRows(side);
		if (rows == null) {
			return 0;
		}
		final boolean fActive = rows[0] >= 0 && isRowPhysicallyPressed(rows[0]);
		final boolean rActive = rows[1] >= 0 && isRowPhysicallyPressed(rows[1]);
		if (fActive && !rActive) {
			return 1;
		}
		if (rActive && !fActive) {
			return -1;
		}
		return 0;
	}

	private int[] resolveScratchRows(int side) {
		return switch (MODE_HINT[mode]) {
			case BEAT_5K -> side == 0 ? new int[] { 5, 6 } : null;
			case BEAT_7K -> side == 0 ? new int[] { 7, 8 } : null;
			case BEAT_10K -> side == 0 ? new int[] { 5, 6 } : (side == 1 ? new int[] { 12, 13 } : null);
			case BEAT_14K -> side == 0 ? new int[] { 7, 8 } : (side == 1 ? new int[] { 16, 17 } : null);
			case KEYBOARD_24K -> side == 0 ? new int[] { 24, 25 } : null;
			case KEYBOARD_24K_DOUBLE -> side == 0 ? new int[] { 24, 25 } : (side == 1 ? new int[] { 50, 51 } : null);
			default -> null;
		};
	}

	/**
	 * Swaps 1P and 2P controller ownership in DP modes (10K / 14K / 48K) in one click (#1061).
	 * Swaps saved device names when distinct, or swaps controller bindings when both share an identical name.
	 */
	public boolean swapControllerSides() {
		if (blockedByPreview() || !syncActiveMode() || !hasController2()) {
			return false;
		}
		activeConflict = null;
		stopAllCapturesQuietly();
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, MODE_HINT[mode]);
		final ControllerConfig c0 = controllerConfigs[0];
		final ControllerConfig c1 = controllerConfigs[1];
		final String n0 = c0.getName() != null ? c0.getName() : "";
		final String n1 = c1.getName() != null ? c1.getName() : "";
		if (!n0.equals(n1) && (!n0.isBlank() || !n1.isBlank())) {
			c0.setName(n1);
			c1.setName(n0);
		} else {
			final int[] k0 = c0.getKeyAssign() != null ? c0.getKeyAssign().clone() : null;
			final int[] sk0 = c0.getSecondaryKeyAssign() != null ? c0.getSecondaryKeyAssign().clone() : null;
			final int st0 = c0.getStart(), sel0 = c0.getSelect(), fn0 = c0.getFunction();
			final int sst0 = c0.getSecondaryStart(), ssel0 = c0.getSecondarySelect(), sfn0 = c0.getSecondaryFunction();
			c0.setKeyAssign(c1.getKeyAssign() != null ? c1.getKeyAssign().clone() : null);
			c0.setSecondaryKeyAssign(c1.getSecondaryKeyAssign() != null ? c1.getSecondaryKeyAssign().clone() : null);
			c0.setStart(c1.getStart());
			c0.setSelect(c1.getSelect());
			c0.setFunction(c1.getFunction());
			c0.setSecondaryStart(c1.getSecondaryStart());
			c0.setSecondarySelect(c1.getSecondarySelect());
			c0.setSecondaryFunction(c1.getSecondaryFunction());
			c1.setKeyAssign(k0);
			c1.setSecondaryKeyAssign(sk0);
			c1.setStart(st0);
			c1.setSelect(sel0);
			c1.setFunction(fn0);
			c1.setSecondaryStart(sst0);
			c1.setSecondarySelect(ssel0);
			c1.setSecondaryFunction(sfn0);
		}
		final boolean ok = persistWithRollback(
				() -> snapshot.restore(activePlayModeConfig),
				MenuI18n.t("kc.status.controllersSwapped"));
		if (ok) {
			rebindLiveInputAfterSlotChange();
		}
		return ok;
	}

	private BMControllerInputProcessor resolveLiveControllerForDeviceIndex(BMSPlayerInputProcessor input, int devIdx) {
		if (input == null || controllerConfigs == null || devIdx < 0 || devIdx >= controllerConfigs.length
				|| controllerConfigs[devIdx] == null) {
			return null;
		}
		final BMControllerInputProcessor[] detected = input.getBMInputProcessor();
		final String savedName = getControllerName(devIdx);
		if (detected != null && !savedName.isBlank()) {
			for (BMControllerInputProcessor c : detected) {
				if (c != null && matchesControllerName(savedName, c.getName()) && c.isConnected()) {
					return c;
				}
			}
		}
		final BMControllerInputProcessor runtime = input.getActiveControllerForSlot(devIdx);
		if (runtime != null && runtime.isConnected()) {
			return runtime;
		}
		if (controllerConfigs.length == 1 && devIdx == 0 && detected != null) {
			for (BMControllerInputProcessor c : detected) {
				if (c != null && c.isConnected()) {
					return c;
				}
			}
		}
		return null;
	}

	public String getDeviceDisplayName(DeviceSlot slot) {
		syncActiveMode();
		if (slot == null) return "";
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		return switch (slot) {
			case KEYBOARD -> MenuI18n.t("kc.device.systemKeyboard");
			case CONTROLLER_1 -> {
				final BMControllerInputProcessor live = resolveLiveControllerForDeviceIndex(input, 0);
				final String liveName = live != null ? displayDeviceName(live.getName()) : "";
				if (!liveName.isBlank()) {
					yield liveName;
				}
				final String saved = displayDeviceName(getControllerName(0));
				yield saved.isBlank() ? MenuI18n.t("kc.device.unselected") : saved;
			}
			case CONTROLLER_2 -> {
				final BMControllerInputProcessor live = resolveLiveControllerForDeviceIndex(input, 1);
				final String liveName = live != null ? displayDeviceName(live.getName()) : "";
				if (!liveName.isBlank()) {
					yield liveName;
				}
				final String saved = displayDeviceName(getControllerName(1));
				yield saved.isBlank() ? MenuI18n.t("kc.device.unselected") : saved;
			}
			case MIDI -> {
				final String summary = input != null && input.getMidiInputProcessor() != null
						? displayDeviceName(input.getMidiInputProcessor().getOpenedDeviceSummary()) : "";
				yield summary.isBlank() ? MenuI18n.t("kc.device.midiSummary") : summary;
			}
			case ALL -> "";
		};
	}

	public String getModeLabel() {
		syncActiveMode();
		return MODE_NAMES[mode] + (editingRightSide ? " (2P)" : "");
	}

	public void stepMode(int delta) {
		if (delta == 0) {
			return;
		}
		activeConflict = null;
		pendingEmptyProfileSlot = -1;
		stopAllCapturesQuietly();
		final int nextMode = Math.floorMod(mode + (delta > 0 ? 1 : -1), MODE_NAMES.length);
		final PlayerConfig player = resolvePlayerConfig();
		final PlaySide preferredSide = player != null && PlaySide.supports(MODE_HINT[nextMode])
				? player.getActivePlaySide() : PlaySide.P1;
		selectModeInternal(MODE_HINT[nextMode], preferredSide);
		clearStatus();
		dirty = true;
	}

	public void selectMode(Mode preferredMode) {
		activeConflict = null;
		pendingEmptyProfileSlot = -1;
		stopAllCapturesQuietly();
		final Mode target = preferredMode != null ? preferredMode : Mode.BEAT_7K;
		final PlayerConfig player = resolvePlayerConfig();
		final PlaySide preferredSide = player != null && PlaySide.supports(target)
				? player.getActivePlaySide() : PlaySide.P1;
		selectModeInternal(target, preferredSide);
		clearStatus();
		dirty = true;
	}

	public List<KeyItem> getKeyItems() {
		syncActiveMode();
		final String[] labels = KEYS[mode];
		final int[] assigns = KEYSA[mode];
		final List<KeyItem> items = new ArrayList<>(labels.length);
		final boolean ctrl2Available = hasController2();
		for (int i = 0; i < labels.length; i++) {
			final int codeIdx = assigns[i];
			final boolean sel = i == selectedRow;
			final boolean wait = capturingKey && sel;
			items.add(new KeyItem(
					i,
					codeIdx,
					labels[i],
					formatKeyboardSlotText(codeIdx, activeBindingColumn),
					formatControllerSlotText(0, codeIdx, activeBindingColumn),
					ctrl2Available ? formatControllerSlotText(1, codeIdx, activeBindingColumn) : "",
					formatMidiSlotText(codeIdx, activeBindingColumn),
					sel,
					wait,
					wait ? captureSlot : null));
		}
		return items;
	}

	public int getSelectedRow() {
		syncActiveMode();
		return selectedRow;
	}

	public KeyItem getSelectedKeyItem() {
		final List<KeyItem> items = getKeyItems();
		return selectedRow >= 0 && selectedRow < items.size() ? items.get(selectedRow) : null;
	}

	public void selectKey(int rowIndex) {
		syncActiveMode();
		if (rowIndex < 0 || rowIndex >= KEYS[mode].length) {
			return;
		}
		if (activeConflict != null) {
			activeConflict = null;
			dirty = true;
		}
		if (capturingKey && rowIndex != selectedRow) {
			stopAllCapturesQuietly();
		}
		if (selectedRow != rowIndex) {
			selectedRow = rowIndex;
			dirty = true;
		}
	}

	public CaptureConflict getActiveConflict() {
		return activeConflict;
	}

	public boolean hasActiveConflict() {
		return activeConflict != null;
	}

	public boolean isClearDisabled(int rowIndex, DeviceSlot slot) {
		final DeviceSlot resolved = slot != null ? slot : DeviceSlot.ALL;
		return activeConflict != null
				&& activeConflict.targetRow() == rowIndex
				&& (resolved == DeviceSlot.ALL || activeConflict.slot() == resolved);
	}

	public boolean retryConflictCapture() {
		if (activeConflict == null) {
			return false;
		}
		final int targetRow = activeConflict.targetRow();
		final DeviceSlot slot = activeConflict.slot();
		activeConflict = null;
		return startCapture(targetRow, slot);
	}

	public boolean isMirrorView() {
		return mirrorView;
	}

	public void toggleMirrorView() {
		mirrorView = !mirrorView;
		dirty = true;
	}

	public String getLastCapturedSummary() {
		return lastCapturedSummary;
	}

	public int getTotalDeviceSlotCount() {
		return hasController2() ? 4 : 3;
	}

	public boolean isDeviceSlotOnline(DeviceSlot slot) {
		if (slot == null || slot == DeviceSlot.ALL) {
			return false;
		}
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		return switch (slot) {
			case KEYBOARD -> input != null && input.getKeyBoardInputProcesseor() != null;
			case CONTROLLER_1, CONTROLLER_2 -> {
				final int devIdx = slot == DeviceSlot.CONTROLLER_1 ? 0 : 1;
				syncActiveMode();
				yield resolveLiveControllerForDeviceIndex(input, devIdx) != null;
			}
			case MIDI -> input != null
					&& input.getMidiInputProcessor() != null
					&& input.getMidiInputProcessor().hasOpenedDevices();
			case ALL -> false;
		};
	}

	public int getOnlineDeviceCount() {
		int count = 0;
		if (isDeviceSlotOnline(DeviceSlot.KEYBOARD)) {
			count++;
		}
		if (isDeviceSlotOnline(DeviceSlot.CONTROLLER_1)) {
			count++;
		}
		if (hasController2() && isDeviceSlotOnline(DeviceSlot.CONTROLLER_2)) {
			count++;
		}
		if (isDeviceSlotOnline(DeviceSlot.MIDI)) {
			count++;
		}
		return count;
	}

	public boolean hasSavedConfigForSlot(DeviceSlot slot) {
		if (slot == null || slot == DeviceSlot.ALL || !syncActiveMode()) {
			return false;
		}
		return switch (slot) {
			case KEYBOARD -> {
				for (int codeIdx : KEYSA[mode]) {
					if (!formatKeyboardSlotText(codeIdx, 0).isEmpty() || !formatKeyboardSlotText(codeIdx, 1).isEmpty()) {
						yield true;
					}
				}
				yield false;
			}
			case CONTROLLER_1, CONTROLLER_2 -> {
				final int devIdx = slot == DeviceSlot.CONTROLLER_1 ? 0 : 1;
				if (controllerConfigs == null || devIdx >= controllerConfigs.length || controllerConfigs[devIdx] == null) {
					yield false;
				}
				if (!getControllerName(devIdx).isBlank()) {
					yield true;
				}
				for (int codeIdx : KEYSA[mode]) {
					if (getControllerKeyAssign(devIdx, codeIdx, 0) != -1
							|| getControllerKeyAssign(devIdx, codeIdx, 1) != -1) {
						yield true;
					}
				}
				yield false;
			}
			case MIDI -> {
				for (int codeIdx : KEYSA[mode]) {
					if (getMidiKeyAssign(codeIdx, 0) != null || getMidiKeyAssign(codeIdx, 1) != null) {
						yield true;
					}
				}
				yield false;
			}
			case ALL -> false;
		};
	}

	public boolean isCapturingAny() {
		return capturingKey || capturingShortcut || deviceSelectionSlot >= 0;
	}

	public boolean isCapturingKey() {
		return capturingKey;
	}

	public boolean isCapturingShortcut() {
		return capturingShortcut;
	}

	public int getDeviceSelectionSlot() {
		return deviceSelectionSlot;
	}

	public DeviceSlot getCaptureSlot() {
		return capturingKey ? captureSlot : DeviceSlot.ALL;
	}

	public boolean hasController2() {
		syncActiveMode();
		return controllerConfigs != null && controllerConfigs.length > 1;
	}

	public String getControllerName(int device) {
		syncActiveMode();
		if (controllerConfigs == null || device < 0 || device >= controllerConfigs.length || controllerConfigs[device] == null) {
			return "";
		}
		final String name = controllerConfigs[device].getName();
		return name != null ? name : "";
	}

	public String getMusicSelectInputLabel() {
		return SELECT_KEY_LABELS[getMusicSelectInputIndex()];
	}

	public int getMusicSelectInputIndex() {
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			return 0;
		}
		final int raw = player.getMusicselectinput();
		return raw >= 0 && raw < SELECT_KEY_LABELS.length ? raw : 0;
	}

	public List<ShortcutRow> getShortcutRows() {
		final PlayerConfig player = resolvePlayerConfig();
		final List<ShortcutRow> rows = new ArrayList<>(SHORTCUTS.length);
		for (int i = 0; i < SHORTCUTS.length; i++) {
			final KeyboardShortcut sc = SHORTCUTS[i];
			final int binding = player != null ? player.getShortcutBinding(sc) : sc.defaultBinding();
			rows.add(new ShortcutRow(
					i,
					sc,
					sc.label(),
					KeyConfiguration.formatShortcutBinding(binding),
					sc.scopeLabel(),
					i == selectedShortcutIndex,
					capturingShortcut && i == selectedShortcutIndex));
		}
		return rows;
	}

	public int getSelectedShortcutIndex() {
		return selectedShortcutIndex;
	}

	public String getStatusMessage() {
		return statusMessage;
	}

	public boolean isStatusError() {
		return statusError;
	}

	public boolean consumeDirty() {
		final boolean was = dirty;
		dirty = false;
		return was;
	}

	public void markDirty() {
		dirty = true;
	}

	// ---- Actions -------------------------------------------------------------------------------

	public boolean startCapture(int rowIndex, DeviceSlot slot) {
		if (blockedByPreview()) {
			return false;
		}
		if (!syncActiveMode()) {
			setStatus(MenuI18n.t("kc.status.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		if (rowIndex < 0 || rowIndex >= KEYSA[mode].length) {
			return false;
		}
		final DeviceSlot targetSlot = slot != null ? slot : DeviceSlot.ALL;
		if (!isSlotAvailable(targetSlot)) {
			setStatus(MenuI18n.t("kc.status.slotUnavailable"), true);
			dirty = true;
			return false;
		}
		activeConflict = null;
		stopAllCapturesQuietly();
		clearHardwareLatches(true);
		selectedRow = rowIndex;
		capturingKey = true;
		captureSlot = targetSlot;
		if (targetSlot == DeviceSlot.ALL) {
			setStatus(MenuI18n.tf("kc.status.waitingAny", KEYS[mode][rowIndex]), false);
		} else {
			setStatus(MenuI18n.tf("kc.status.waitingSlot", KEYS[mode][rowIndex], targetSlot.label()), false);
		}
		dirty = true;
		return true;
	}

	public boolean cancelCapture() {
		if (!isCapturingAny() && activeConflict == null) {
			return false;
		}
		final boolean wasDeviceSelection = deviceSelectionSlot >= 0;
		activeConflict = null;
		stopAllCapturesQuietly();
		suppressHeldControlKeysSafe();
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (input != null) {
			input.consumeEscapeTapThisFrame();
		}
		setStatus(MenuI18n.t(wasDeviceSelection ? "kc.status.deviceSelectCancelled" : "kc.status.captureCancelled"), false);
		dirty = true;
		return true;
	}

	public boolean clearSlot(int rowIndex, DeviceSlot slot) {
		if (blockedByPreview()) {
			return false;
		}
		if (!syncActiveMode()) {
			setStatus(MenuI18n.t("kc.status.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		if (rowIndex < 0 || rowIndex >= KEYSA[mode].length) {
			return false;
		}
		final DeviceSlot targetSlot = slot != null ? slot : DeviceSlot.ALL;
		if (!isSlotAvailable(targetSlot)) {
			setStatus(MenuI18n.t("kc.status.slotUnavailable"), true);
			dirty = true;
			return false;
		}
		if (isClearDisabled(rowIndex, targetSlot)) {
			setStatus(MenuI18n.t("kc.status.clearDisabledConflict"), true);
			dirty = true;
			return false;
		}
		activeConflict = null;
		stopAllCapturesQuietly();
		selectedRow = rowIndex;
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, MODE_HINT[mode]);
		final int keyIndex = KEYSA[mode][rowIndex];
		final int col = activeBindingColumn;
		switch (targetSlot) {
			case KEYBOARD -> clearKeyboardOnly(keyIndex, col);
			case CONTROLLER_1 -> clearControllerSlot(0, keyIndex, col);
			case CONTROLLER_2 -> clearControllerSlot(1, keyIndex, col);
			case MIDI -> clearMidiOnly(keyIndex, col);
			case ALL -> {
				clearKeyboardOnly(keyIndex, 0);
				clearKeyboardOnly(keyIndex, 1);
				for (int i = 0; i < controllerConfigs.length; i++) {
					clearControllerSlot(i, keyIndex, 0);
					clearControllerSlot(i, keyIndex, 1);
				}
				clearMidiOnly(keyIndex, 0);
				clearMidiOnly(keyIndex, 1);
			}
		}
		return persistWithRollback(
				() -> snapshot.restore(activePlayModeConfig),
				MenuI18n.tf("kc.status.cleared", KEYS[mode][rowIndex], targetSlot.label()));
	}

	public boolean restoreDefaults(DeviceSlot slot) {
		if (blockedByPreview()) {
			return false;
		}
		if (slot == null) {
			return false;
		}
		if (!syncActiveMode()) {
			setStatus(MenuI18n.t("kc.status.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		if (!isSlotAvailable(slot)) {
			setStatus(MenuI18n.t("kc.status.slotUnavailable"), true);
			dirty = true;
			return false;
		}
		activeConflict = null;
		stopAllCapturesQuietly();
		final Mode activeMode = MODE_HINT[mode];
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, activeMode);
		switch (slot) {
			case KEYBOARD -> {
				keyboardConfig.setKeyAssign(activeMode, true);
				if (keyboardConfig.getMouseScratchConfig() != null) {
					keyboardConfig.getMouseScratchConfig().setKeyAssign(activeMode);
				}
			}
			case CONTROLLER_1 -> {
				for (int i = 0; i < controllerConfigs.length; i++) {
					controllerConfigs[i].setKeyAssign(activeMode, i, true);
				}
			}
			case CONTROLLER_2 -> {
				if (controllerConfigs.length > 1) {
					controllerConfigs[1].setKeyAssign(activeMode, 1, true);
				}
			}
			case MIDI -> midiConfig.setKeyAssign(activeMode, true);
			case ALL -> {
				keyboardConfig.setKeyAssign(activeMode, true);
				if (keyboardConfig.getMouseScratchConfig() != null) {
					keyboardConfig.getMouseScratchConfig().setKeyAssign(activeMode);
				}
				for (int i = 0; i < controllerConfigs.length; i++) {
					controllerConfigs[i].setKeyAssign(activeMode, i, true);
				}
				midiConfig.setKeyAssign(activeMode, true);
			}
		}
		validateLengths();
		return persistWithRollback(
				() -> snapshot.restore(activePlayModeConfig),
				MenuI18n.tf("kc.status.defaultsRestored", slot.label()));
	}

	public boolean cycleController(int device) {
		if (blockedByPreview()) {
			return false;
		}
		if (!syncActiveMode()) {
			setStatus(MenuI18n.t("kc.status.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		if (controllerConfigs == null || device < 0 || device >= controllerConfigs.length) {
			setStatus(MenuI18n.t("kc.status.slotUnavailable"), true);
			dirty = true;
			return false;
		}
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		final BMControllerInputProcessor[] controllers = input != null ? input.getBMInputProcessor() : null;
		if (controllers == null || controllers.length == 0) {
			setStatus(MenuI18n.t("kc.status.noControllers"), true);
			dirty = true;
			return false;
		}
		activeConflict = null;
		stopAllCapturesQuietly();
		final String currentName = controllerConfigs[device].getName();
		int idx = 0;
		for (; idx < controllers.length; idx++) {
			if (controllers[idx] != null && Objects.equals(controllers[idx].getName(), currentName)) {
				break;
			}
		}
		final String nextName = controllers[idx == controllers.length ? 0 : (idx + 1) % controllers.length].getName();
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, MODE_HINT[mode]);
		controllerConfigs[device].setName(nextName);
		activePlayModeConfig.setController(controllerConfigs);
		return persistWithRollback(
				() -> snapshot.restore(activePlayModeConfig),
				MenuI18n.tf("kc.status.controllerSelected", device + 1, displayDeviceName(nextName)));
	}

	public boolean startSelectControllerByPress(int device) {
		if (blockedByPreview()) {
			return false;
		}
		if (!syncActiveMode()) {
			setStatus(MenuI18n.t("kc.status.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		if (controllerConfigs == null || device < 0 || device >= controllerConfigs.length) {
			setStatus(MenuI18n.t("kc.status.slotUnavailable"), true);
			dirty = true;
			return false;
		}
		activeConflict = null;
		stopAllCapturesQuietly();
		final KeyBoardInputProcesseor kb = getKeyboardProcessor();
		if (kb != null) {
			kb.setLastPressedKey(-1);
		}
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		final BMControllerInputProcessor[] controllers = input != null ? input.getBMInputProcessor() : null;
		knownControllers = controllers;
		if (controllers != null) {
			for (BMControllerInputProcessor controller : controllers) {
				if (controller != null) {
					controller.setEnable(true);
					controller.setDeviceSelectionCapture(true);
				}
			}
		}
		deviceSelectionSlot = device;
		setStatus(MenuI18n.tf("kc.status.pressControllerButton", device + 1), false);
		dirty = true;
		return true;
	}

	public boolean stepMusicSelectInput(int delta) {
		if (blockedByPreview()) {
			return false;
		}
		if (delta == 0) {
			return false;
		}
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			setStatus(MenuI18n.t("kc.status.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		final int previous = player.getMusicselectinput();
		final int next = Math.floorMod(previous + (delta > 0 ? 1 : -1), SELECT_KEY_LABELS.length);
		player.setMusicselectinput(next);
		return persistWithRollback(
				() -> player.setMusicselectinput(previous),
				MenuI18n.tf("kc.status.musicSelectInput", SELECT_KEY_LABELS[next]));
	}

	public void selectShortcut(int index) {
		if (index < 0 || index >= SHORTCUTS.length) {
			return;
		}
		if (capturingShortcut && index != selectedShortcutIndex) {
			stopAllCapturesQuietly();
		}
		if (selectedShortcutIndex != index) {
			selectedShortcutIndex = index;
			dirty = true;
		}
	}

	public boolean startShortcutCapture(int index) {
		if (blockedByPreview()) {
			return false;
		}
		if (index < 0 || index >= SHORTCUTS.length) {
			return false;
		}
		if (resolvePlayerConfig() == null) {
			setStatus(MenuI18n.t("kc.status.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		stopAllCapturesQuietly();
		selectedShortcutIndex = index;
		capturingShortcut = true;
		final KeyBoardInputProcesseor kb = getKeyboardProcessor();
		if (kb != null) {
			kb.setShortcutEditorActive(true);
			kb.setLastPressedKey(-1);
		}
		setStatus(MenuI18n.tf("kc.status.waitingShortcut", SHORTCUTS[index].label()), false);
		dirty = true;
		return true;
	}

	public boolean disableShortcut(int index) {
		if (blockedByPreview()) {
			return false;
		}
		if (index < 0 || index >= SHORTCUTS.length) {
			return false;
		}
		selectedShortcutIndex = index;
		return applyShortcutBinding(SHORTCUTS[index], KeyboardShortcut.DISABLED);
	}

	public boolean restoreShortcutDefault(int index) {
		if (blockedByPreview()) {
			return false;
		}
		if (index < 0 || index >= SHORTCUTS.length) {
			return false;
		}
		selectedShortcutIndex = index;
		return applyShortcutBinding(SHORTCUTS[index], SHORTCUTS[index].defaultBinding());
	}

	public boolean resetAllShortcuts() {
		if (blockedByPreview()) {
			return false;
		}
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			setStatus(MenuI18n.t("kc.status.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		stopAllCapturesQuietly();
		final ShortcutsSnapshot snapshot = ShortcutsSnapshot.capture(player);
		player.resetShortcuts();
		return persistWithRollback(
				() -> snapshot.restore(player),
				MenuI18n.t("kc.status.shortcutsReset"));
	}

	public boolean openLegacyKeyConfigScreen() {
		if (blockedByPreview()) {
			return false;
		}
		if (main.getCurrentState() instanceof BMSPlayer) {
			setStatus(MenuI18n.t("kc.status.legacyInPlay"), true);
			dirty = true;
			return false;
		}
		onClose();
		final InGameMenuState menuState = main.getInGameMenuState();
		if (menuState != null) {
			menuState.close();
		}
		main.changeState(MainStateType.CONFIG);
		return true;
	}

	// ---- Live Hardware Polling -----------------------------------------------------------------

	public boolean pollCapture() {
		if (!isCapturingAny()) {
			return false;
		}
		if (blockedByPreview()) {
			stopAllCapturesQuietly();
			return true;
		}
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			stopAllCapturesQuietly();
			setStatus(MenuI18n.t("kc.status.playerUnavailable"), true);
			dirty = true;
			return true;
		}

		final BMSPlayerInputProcessor input = main.getInputProcessor();
		final KeyBoardInputProcesseor keyboard = input != null ? input.getKeyBoardInputProcesseor() : null;
		final BMControllerInputProcessor[] controllers = syncDetectedControllers(input);
		final MidiInputProcessor midi = input != null ? input.getMidiInputProcessor() : null;

		// 1. Select Controller by Press
		if (deviceSelectionSlot >= 0) {
			if (!syncActiveMode() || deviceSelectionSlot >= controllerConfigs.length) {
				cancelCapture();
				return true;
			}
			if (isEscapePressed(input, keyboard)) {
				cancelCapture();
				return true;
			}
			if (controllers != null) {
				for (BMControllerInputProcessor controller : controllers) {
					if (controller == null || controller.takeDeviceSelectionButton() < 0) {
						continue;
					}
					final int slot = deviceSelectionSlot;
					final String deviceName = controller.getName();
					final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, MODE_HINT[mode]);
					controllerConfigs[slot].setName(deviceName);
					activePlayModeConfig.setController(controllerConfigs);
					stopAllCapturesQuietly();
					persistWithRollback(
							() -> snapshot.restore(activePlayModeConfig),
							MenuI18n.tf("kc.status.controllerSelected", slot + 1, displayDeviceName(deviceName)));
					return true;
				}
			}
			return false;
		}

		// 2. Shortcut Chord Capture
		if (capturingShortcut) {
			final boolean escControl = input != null && input.isControlKeyPressed(ControlKeys.ESCAPE);
			final int key = keyboard != null ? keyboard.getLastPressedKey() : -1;
			if (escControl || key == Keys.ESCAPE) {
				if (keyboard != null && key != -1) {
					keyboard.setLastPressedKey(-1);
				}
				cancelCapture();
				return true;
			}
			if (key != -1) {
				final int mods = keyboard.getLastPressedModifiers();
				keyboard.setLastPressedKey(-1);
				if (!KeyboardShortcut.isModifier(key)) {
					applyShortcutBinding(SHORTCUTS[selectedShortcutIndex], KeyboardShortcut.chord(key, mods));
					return true;
				}
			}
			return false;
		}

		// 3. Play Key Capture (strict single-device slot writes)
		if (capturingKey) {
			if (!syncActiveMode() || selectedRow < 0 || selectedRow >= KEYSA[mode].length) {
				cancelCapture();
				return true;
			}
			final boolean escControl = input != null && input.isControlKeyPressed(ControlKeys.ESCAPE);
			final int pressedKey = keyboard != null ? keyboard.getLastPressedKey() : -1;
			if (escControl || pressedKey == Keys.ESCAPE) {
				if (keyboard != null && pressedKey != -1) {
					keyboard.setLastPressedKey(-1);
				}
				cancelCapture();
				return true;
			}

			final int keyCodeIndex = KEYSA[mode][selectedRow];
			final String keyLabel = KEYS[mode][selectedRow];

			// 3a. Keyboard key
			if (keyboard != null && pressedKey != -1) {
				keyboard.setLastPressedKey(-1);
				if (acceptsSlot(DeviceSlot.KEYBOARD)) {
					final int col = activeBindingColumn;
					final int otherCol = col == 0 ? 1 : 0;
					if (getKeyboardKeyAssign(keyCodeIndex, otherCol) == pressedKey) {
						stopAllCapturesQuietly();
						setStatus(MenuI18n.t("kc.status.duplicateSameKey"), true);
						dirty = true;
						return true;
					}
					if (!canWriteBindingAt(selectedRow, DeviceSlot.KEYBOARD, col)) {
						stopAllCapturesQuietly();
						setStatus(MenuI18n.t("kc.status.maxBindingsReached"), true);
						dirty = true;
						return true;
					}
					final String rejection = KeyConfiguration.validateKeyboardAssignment(player, keyboardConfig, keyCodeIndex, pressedKey);
					if (rejection != null) {
						setStatus(rejection, true);
						dirty = true;
						return true;
					}
					final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, MODE_HINT[mode]);
					clearKeyboardOnly(keyCodeIndex, col);
					setKeyboardOnly(keyCodeIndex, col, pressedKey);
					stopAllCapturesQuietly();
					suppressHeldControlKeysSafe();
					final String keyName = KeyConfiguration.formatKeyboardKeyName(pressedKey);
					if (persistWithRollback(
							() -> snapshot.restore(activePlayModeConfig),
							MenuI18n.tf("kc.status.assigned", keyLabel, DeviceSlot.KEYBOARD.label(), keyName))) {
						lastCapturedSummary = keyName + " \u00b7 " + DeviceSlot.KEYBOARD.label() + " \u00b7 " + keyLabel;
					}
					return true;
				}
			}

			// 3b. Mouse scratch
			if (keyboard != null && keyboard.getMouseScratchInput() != null
					&& keyboard.getMouseScratchInput().getLastMouseScratch() != -1) {
				final int scratchCode = keyboard.getMouseScratchInput().getLastMouseScratch();
				keyboard.getMouseScratchInput().setLastMouseScratch(-1);
				if (acceptsSlot(DeviceSlot.KEYBOARD)) {
					if (!canWriteBindingAt(selectedRow, DeviceSlot.KEYBOARD, 0)) {
						stopAllCapturesQuietly();
						setStatus(MenuI18n.t("kc.status.maxBindingsReached"), true);
						dirty = true;
						return true;
					}
					final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, MODE_HINT[mode]);
					clearKeyboardOnly(keyCodeIndex, 0);
					setMouseScratchOnly(keyCodeIndex, scratchCode);
					stopAllCapturesQuietly();
					final String msName = formatKeyboardSlotText(keyCodeIndex, 0);
					if (persistWithRollback(
							() -> snapshot.restore(activePlayModeConfig),
							MenuI18n.tf("kc.status.assigned", keyLabel, DeviceSlot.KEYBOARD.label(), msName))) {
						lastCapturedSummary = msName + " \u00b7 " + DeviceSlot.KEYBOARD.label() + " \u00b7 " + keyLabel;
					}
					return true;
				}
			}

			// 3c. Controller buttons
			if (controllers != null) {
				for (BMControllerInputProcessor bmc : controllers) {
					if (bmc == null) {
						continue;
					}
					final int button = bmc.takeLastPressedButton();
					if (button < 0) {
						continue;
					}
					if (captureSlot == DeviceSlot.KEYBOARD || captureSlot == DeviceSlot.MIDI) {
						continue;
					}
					final int onlySlot = captureSlot == DeviceSlot.CONTROLLER_1 ? 0
							: captureSlot == DeviceSlot.CONTROLLER_2 ? 1 : -1;
					final int matchedSlot = findMatchingControllerSlot(bmc.getName(), onlySlot);
					if (matchedSlot >= 0) {
						final int col = activeBindingColumn;
						final int otherCol = col == 0 ? 1 : 0;
						final DeviceSlot assignedSlot = matchedSlot == 0 ? DeviceSlot.CONTROLLER_1 : DeviceSlot.CONTROLLER_2;
						final int conflictRow = findControllerSlotConflictRow(matchedSlot, selectedRow, button);
						if (conflictRow >= 0) {
							stopAllCapturesQuietly();
							final String btnName = BMControllerInputProcessor.BMKeys.toString(button);
							activeConflict = new CaptureConflict(
									selectedRow, assignedSlot, button, btnName, conflictRow, KEYS[mode][conflictRow]);
							setStatus(MenuI18n.tf("kc.status.captureConflict",
									assignedSlot.label(), btnName, KEYS[mode][conflictRow]), true);
							dirty = true;
							return true;
						}
						if (getControllerKeyAssign(matchedSlot, keyCodeIndex, otherCol) == button) {
							stopAllCapturesQuietly();
							setStatus(MenuI18n.t("kc.status.duplicateSameKey"), true);
							dirty = true;
							return true;
						}
						if (!canWriteBindingAt(selectedRow, assignedSlot, col)) {
							stopAllCapturesQuietly();
							setStatus(MenuI18n.t("kc.status.maxBindingsReached"), true);
							dirty = true;
							return true;
						}
						final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, MODE_HINT[mode]);
						setControllerSlotOnly(matchedSlot, keyCodeIndex, col, button);
						stopAllCapturesQuietly();
						final String btnName = BMControllerInputProcessor.BMKeys.toString(button);
						if (persistWithRollback(
								() -> snapshot.restore(activePlayModeConfig),
								MenuI18n.tf("kc.status.assigned", keyLabel, assignedSlot.label(), btnName))) {
							lastCapturedSummary = btnName + " \u00b7 " + assignedSlot.label() + " \u00b7 " + keyLabel;
						}
						return true;
					}
					if (onlySlot >= 0) {
						setStatus(MenuI18n.tf("kc.status.wrongController", displayDeviceName(bmc.getName()), onlySlot + 1), true);
					} else {
						setStatus(MenuI18n.tf("kc.status.controllerNotSelected", displayDeviceName(bmc.getName())), true);
					}
					dirty = true;
					return true;
				}
			}

			// 3d. MIDI
			if (midi != null && midi.hasLastPressedKey()) {
				final MidiConfig.Input midiKey = midi.getLastPressedKey();
				midi.clearLastPressedKey();
				if (acceptsSlot(DeviceSlot.MIDI) && midiKey != null) {
					final int col = activeBindingColumn;
					final int otherCol = col == 0 ? 1 : 0;
					final MidiConfig.Input other = getMidiKeyAssign(keyCodeIndex, otherCol);
					if (other != null && other.type == midiKey.type && other.value == midiKey.value) {
						stopAllCapturesQuietly();
						setStatus(MenuI18n.t("kc.status.duplicateSameKey"), true);
						dirty = true;
						return true;
					}
					if (!canWriteBindingAt(selectedRow, DeviceSlot.MIDI, col)) {
						stopAllCapturesQuietly();
						setStatus(MenuI18n.t("kc.status.maxBindingsReached"), true);
						dirty = true;
						return true;
					}
					final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig, MODE_HINT[mode]);
					setMidiOnly(keyCodeIndex, col, midiKey);
					stopAllCapturesQuietly();
					final String midiName = midiKey.toString();
					if (persistWithRollback(
							() -> snapshot.restore(activePlayModeConfig),
							MenuI18n.tf("kc.status.assigned", keyLabel, DeviceSlot.MIDI.label(), midiName))) {
						lastCapturedSummary = midiName + " \u00b7 " + DeviceSlot.MIDI.label() + " \u00b7 " + keyLabel;
					}
					return true;
				}
			}
		}

		return false;
	}

	// ---- Internal Helpers ----------------------------------------------------------------------

	private boolean applyShortcutBinding(KeyboardShortcut action, int binding) {
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			setStatus(MenuI18n.t("kc.status.playerUnavailable"), true);
			dirty = true;
			return false;
		}
		final KeyboardShortcut conflict = player.getShortcutConflict(action, binding);
		if (conflict != null) {
			setStatus(MenuI18n.tf("kc.status.shortcutConflict", conflict.label()), true);
			dirty = true;
			return false;
		}
		if (binding >= 0 && KeyConfiguration.conflictsWithShortcutLayout(player, action, KeyboardShortcut.key(binding))) {
			setStatus(MenuI18n.t("kc.status.shortcutLayoutConflict"), true);
			dirty = true;
			return false;
		}
		final ShortcutsSnapshot snapshot = ShortcutsSnapshot.capture(player);
		if (!player.setShortcutBinding(action, binding)) {
			setStatus(MenuI18n.t("kc.status.shortcutReserved"), true);
			dirty = true;
			return false;
		}
		capturingShortcut = false;
		suppressHeldControlKeysSafe();
		final String okMsg = binding == KeyboardShortcut.DISABLED
				? MenuI18n.tf("kc.status.shortcutDisabled", action.label())
				: MenuI18n.tf("kc.status.shortcutUpdated", action.label(), KeyConfiguration.formatShortcutBinding(binding));
		return persistWithRollback(() -> snapshot.restore(player), okMsg);
	}

	private boolean canWriteBindingAt(int rowIndex, DeviceSlot slot, int column) {
		// Per #1070-#1072: each device independently owns Column 1 and Column 2 (no cross-device cap).
		return slot != null && slot != DeviceSlot.ALL && (column == 0 || column == 1);
	}

	private boolean persistWithRollback(Runnable rollback, String successMessage) {
		final PlayerConfig player = resolvePlayerConfig();
		if (player != null && activePlayModeConfig != null) {
			player.syncActivePlayInputToSlotBank(MODE_HINT[mode], getActivePlaySide());
		}
		final boolean saved = main.saveConfigAndReportPlayerResult();
		if (!saved) {
			rollback.run();
			if (player != null && activePlayModeConfig != null) {
				player.syncActivePlayInputToSlotBank(MODE_HINT[mode], getActivePlaySide());
			}
			syncActiveMode();
			setStatus(MenuI18n.t("kc.status.saveFailed"), true);
			dirty = true;
			return false;
		}
		setStatus(successMessage, false);
		dirty = true;
		return true;
	}

	private boolean blockedByPreview() {
		if (PreviewGuard.blocks("key config")) {
			setStatus(MenuI18n.t("kc.status.previewBlocked"), true);
			dirty = true;
			return true;
		}
		return false;
	}

	private PlayerConfig resolvePlayerConfig() {
		final PlayerConfig player = main.getPlayerConfig();
		if (player != null) {
			return player;
		}
		final PlayerResource resource = main.getPlayerResource();
		return resource != null ? resource.getPlayerConfig() : null;
	}

	private KeyBoardInputProcesseor getKeyboardProcessor() {
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		return input != null ? input.getKeyBoardInputProcesseor() : null;
	}

	private int modeCount() {
		return INDEPENDENT_MODE_ORDER.length;
	}

	private static int modeIdAt(int slot, boolean independentSides) {
		return independentSides ? INDEPENDENT_MODE_ORDER[slot] : slot;
	}

	private void selectModeInternal(Mode preferredMode) {
		selectModeInternal(preferredMode, PlaySide.P1);
	}

	private void selectModeInternal(Mode preferredMode, PlaySide preferredSide) {
		final Mode canonical = preferredMode == Mode.POPN_5K ? Mode.POPN_9K : preferredMode;
		int targetModeIndex = 1; // Default Mode.BEAT_7K
		if (canonical != null) {
			for (int i = 0; i < MODE_HINT.length; i++) {
				if (MODE_HINT[i] == canonical) {
					targetModeIndex = i;
					break;
				}
			}
		}
		final boolean wantRight = PlaySide.supports(MODE_HINT[targetModeIndex]) && preferredSide == PlaySide.P2;
		final int wantedModeId = wantRight ? (targetModeIndex + MODE_NAMES.length) : targetModeIndex;
		int resolvedSlot = targetModeIndex;
		for (int s = 0; s < INDEPENDENT_MODE_ORDER.length; s++) {
			if (INDEPENDENT_MODE_ORDER[s] == wantedModeId) {
				resolvedSlot = s;
				break;
			}
		}
		modeSlot = resolvedSlot;
		syncActiveMode();
	}

	private boolean syncActiveMode() {
		final PlayerConfig player = resolvePlayerConfig();
		final int count = INDEPENDENT_MODE_ORDER.length;
		if (modeSlot < 0 || modeSlot >= count) {
			modeSlot = Math.floorMod(modeSlot, count);
		}
		final int modeId = modeIdAt(modeSlot, true);
		editingRightSide = modeId >= MODE_NAMES.length;
		mode = modeId % MODE_NAMES.length;
		if (selectedRow >= KEYS[mode].length) {
			selectedRow = 0;
		}
		if (player == null) {
			activePlayModeConfig = null;
			keyboardConfig = null;
			controllerConfigs = null;
			midiConfig = null;
			return false;
		}
		activePlayModeConfig = player.getPlayInputConfig(MODE_HINT[mode], editingRightSide ? PlaySide.P2 : PlaySide.P1);
		if (activePlayModeConfig == null) {
			keyboardConfig = null;
			controllerConfigs = null;
			midiConfig = null;
			return false;
		}
		keyboardConfig = activePlayModeConfig.getKeyboardConfig();
		controllerConfigs = activePlayModeConfig.getController();
		midiConfig = activePlayModeConfig.getMidiConfig();
		validateLengths();
		return true;
	}

	private void validateLengths() {
		if (activePlayModeConfig == null) {
			return;
		}
		validateKeyboardLength();
		validateControllerLength();
		validateMidiLength();
	}

	private void validateKeyboardLength() {
		if (keyboardConfig == null) {
			keyboardConfig = new KeyboardConfig(MODE_HINT[mode], false);
			activePlayModeConfig.setKeyboardConfig(keyboardConfig);
		}
		int maxKey = 0;
		for (int key : KEYSA[mode]) {
			if (key > maxKey) {
				maxKey = key;
			}
		}
		final int[] existing = keyboardConfig.getKeyAssign();
		if (existing == null || existing.length <= maxKey) {
			final int[] expanded = new int[maxKey + 1];
			Arrays.fill(expanded, -1);
			if (existing != null) {
				System.arraycopy(existing, 0, expanded, 0, existing.length);
			}
			keyboardConfig.setKeyAssign(expanded);
		}
		final MouseScratchConfig ms = keyboardConfig.getMouseScratchConfig();
		if (ms != null) {
			final int[] msKeys = ms.getKeyAssign();
			if (msKeys == null || msKeys.length <= maxKey) {
				final int[] expanded = new int[maxKey + 1];
				Arrays.fill(expanded, -1);
				if (msKeys != null) {
					System.arraycopy(msKeys, 0, expanded, 0, msKeys.length);
				}
				ms.setKeyAssign(expanded);
			}
		}
	}

	private void validateControllerLength() {
		int maxPlayer = 0;
		int maxKey = 0;
		for (int key : KEYSA[mode]) {
			if (key / PLAYER_OFFSET > maxPlayer) {
				maxPlayer = key / PLAYER_OFFSET;
			}
			if (key % PLAYER_OFFSET > maxKey) {
				maxKey = key % PLAYER_OFFSET;
			}
		}
		if (controllerConfigs == null || controllerConfigs.length <= maxPlayer) {
			final ControllerConfig[] configs = new ControllerConfig[maxPlayer + 1];
			for (int i = 0; i < configs.length; i++) {
				configs[i] = (controllerConfigs != null && i < controllerConfigs.length && controllerConfigs[i] != null)
						? controllerConfigs[i]
						: new ControllerConfig(MODE_HINT[mode], i, false);
			}
			activePlayModeConfig.setController(configs);
			controllerConfigs = configs;
		}
		for (int c = 0; c < controllerConfigs.length; c++) {
			if (controllerConfigs[c] == null) {
				controllerConfigs[c] = new ControllerConfig(MODE_HINT[mode], c, false);
			}
			final int[] existing = controllerConfigs[c].getKeyAssign();
			if (existing == null || existing.length <= maxKey) {
				final int[] expanded = new int[maxKey + 1];
				Arrays.fill(expanded, -1);
				if (existing != null) {
					System.arraycopy(existing, 0, expanded, 0, existing.length);
				}
				controllerConfigs[c].setKeyAssign(expanded);
			}
		}
	}

	private void validateMidiLength() {
		if (midiConfig == null) {
			return;
		}
		int maxKey = 0;
		for (int key : KEYSA[mode]) {
			if (key > maxKey) {
				maxKey = key;
			}
		}
		final MidiConfig.Input[] existing = midiConfig.getKeys();
		if (existing == null || existing.length <= maxKey) {
			final MidiConfig.Input[] expanded = new MidiConfig.Input[maxKey + 1];
			if (existing != null) {
				System.arraycopy(existing, 0, expanded, 0, existing.length);
			}
			midiConfig.setKeys(expanded);
		}
	}

	private boolean isSlotAvailable(DeviceSlot slot) {
		if (slot == null) {
			return false;
		}
		return switch (slot) {
			case ALL, KEYBOARD, MIDI -> true;
			case CONTROLLER_1 -> controllerConfigs != null && controllerConfigs.length > 0;
			case CONTROLLER_2 -> controllerConfigs != null && controllerConfigs.length > 1;
		};
	}

	private boolean acceptsSlot(DeviceSlot slot) {
		return captureSlot == DeviceSlot.ALL || captureSlot == slot;
	}

	private int findMatchingControllerSlot(String deviceName, int onlySlot) {
		if (deviceName == null || controllerConfigs == null) {
			return -1;
		}
		for (int slot = 0; slot < controllerConfigs.length; slot++) {
			if (onlySlot >= 0 && slot != onlySlot) {
				continue;
			}
			if (controllerConfigs[slot] != null && matchesControllerName(controllerConfigs[slot].getName(), deviceName)) {
				return slot;
			}
		}
		// SP single-controller auto-takeover / blank slot binding fallback:
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (onlySlot >= 0 && onlySlot < controllerConfigs.length && controllerConfigs[onlySlot] != null) {
			final String saved = controllerConfigs[onlySlot].getName();
			final BMControllerInputProcessor live = input != null ? input.getActiveControllerForSlot(onlySlot) : null;
			if (saved == null || saved.isBlank()
					|| (live != null && matchesControllerName(live.getName(), deviceName))
					|| controllerConfigs.length == 1) {
				controllerConfigs[onlySlot].setName(deviceName);
				return onlySlot;
			}
		}
		if (onlySlot < 0 && controllerConfigs.length == 1 && controllerConfigs[0] != null) {
			controllerConfigs[0].setName(deviceName);
			return 0;
		}
		return -1;
	}

	private int findControllerSlotConflictRow(int matchedSlot, int targetRow, int button) {
		final int[] assigns = KEYSA[mode];
		for (int r = 0; r < assigns.length; r++) {
			if (r == targetRow) {
				continue;
			}
			final int existing0 = getControllerKeyAssign(matchedSlot, assigns[r], 0);
			final int existing1 = getControllerKeyAssign(matchedSlot, assigns[r], 1);
			if ((existing0 >= 0 && existing0 == button) || (existing1 >= 0 && existing1 == button)) {
				return r;
			}
		}
		return -1;
	}

	private String formatKeyboardSlotText(int keyCodeIndex) {
		return formatKeyboardSlotText(keyCodeIndex, 0);
	}

	private String formatKeyboardSlotText(int keyCodeIndex, int column) {
		return formatKeyboardSlotText(keyboardConfig, keyCodeIndex, column);
	}

	private static String formatKeyboardSlotText(KeyboardConfig kb, int keyCodeIndex, int column) {
		if (kb == null) {
			return "";
		}
		if (column == 0) {
			final MouseScratchConfig ms = kb.getMouseScratchConfig();
			if (ms != null) {
				final int[] msKeys = ms.getKeyAssign();
				final String msText = switch (keyCodeIndex) {
					case -1 -> ms.getStartString();
					case -2 -> ms.getSelectString();
					case -3 -> ms.getFunctionString();
					default -> keyCodeIndex >= 0 && msKeys != null && keyCodeIndex < msKeys.length
							? ms.getKeyString(keyCodeIndex) : null;
				};
				if (msText != null) {
					return msText;
				}
			}
		}
		final int key = getKeyboardKeyAssign(kb, keyCodeIndex, column);
		if (key == -1) {
			return "";
		}
		final String name = KeyConfiguration.formatKeyboardKeyName(key);
		return name != null ? name : "";
	}

	private String formatControllerSlotText(int device, int keyCodeIndex) {
		return formatControllerSlotText(device, keyCodeIndex, 0);
	}

	private String formatControllerSlotText(int device, int keyCodeIndex, int column) {
		return formatControllerSlotText(controllerConfigs, device, keyCodeIndex, column);
	}

	private static String formatControllerSlotText(ControllerConfig[] ctrls, int device, int keyCodeIndex, int column) {
		if (ctrls == null || device < 0 || device >= ctrls.length || ctrls[device] == null) {
			return "";
		}
		final int btn = getControllerKeyAssign(ctrls[device], keyCodeIndex, column);
		if (btn == -1) {
			return "";
		}
		final String name = BMControllerInputProcessor.BMKeys.toString(btn);
		return name != null ? name : "";
	}

	private String formatMidiSlotText(int keyCodeIndex) {
		return formatMidiSlotText(keyCodeIndex, 0);
	}

	private String formatMidiSlotText(int keyCodeIndex, int column) {
		return formatMidiSlotText(midiConfig, keyCodeIndex, column);
	}

	private static String formatMidiSlotText(MidiConfig midiCfg, int keyCodeIndex, int column) {
		if (midiCfg == null) {
			return "";
		}
		final MidiConfig.Input midi = getMidiKeyAssign(midiCfg, keyCodeIndex, column);
		if (midi == null) {
			return "";
		}
		final String name = midi.toString();
		return name != null ? name : "";
	}

	private int getKeyboardKeyAssign(int index, int column) {
		return getKeyboardKeyAssign(keyboardConfig, index, column);
	}

	private static int getKeyboardKeyAssign(KeyboardConfig kb, int index, int column) {
		if (kb == null) {
			return -1;
		}
		if (column == 1) {
			if (index >= 0) {
				final int[] sec = kb.getSecondaryKeyAssign();
				return sec != null && index < sec.length ? sec[index] : -1;
			}
			return switch (index) {
				case -1 -> kb.getSecondaryStart();
				case -2 -> kb.getSecondarySelect();
				case -3 -> kb.getSecondaryFunction();
				default -> -1;
			};
		}
		if (index >= 0) {
			final int[] keys = kb.getKeyAssign();
			return keys != null && index < keys.length ? keys[index] : -1;
		}
		return switch (index) {
			case -1 -> kb.getStart();
			case -2 -> kb.getSelect();
			case -3 -> kb.getFunction();
			default -> -1;
		};
	}

	private int getControllerKeyAssign(int device, int index, int column) {
		return controllerConfigs != null && device >= 0 && device < controllerConfigs.length
				? getControllerKeyAssign(controllerConfigs[device], index, column)
				: -1;
	}

	private static int getControllerKeyAssign(ControllerConfig cc, int index, int column) {
		if (cc == null) {
			return -1;
		}
		if (column == 1) {
			if (index >= 0) {
				final int[] sec = cc.getSecondaryKeyAssign();
				return sec != null && index < sec.length ? sec[index] : -1;
			}
			return switch (index) {
				case -1 -> cc.getSecondaryStart();
				case -2 -> cc.getSecondarySelect();
				case -3 -> cc.getSecondaryFunction();
				default -> -1;
			};
		}
		if (index >= 0) {
			final int[] keys = cc.getKeyAssign();
			return keys != null && index < keys.length ? keys[index] : -1;
		}
		return switch (index) {
			case -1 -> cc.getStart();
			case -2 -> cc.getSelect();
			case -3 -> cc.getFunction();
			default -> -1;
		};
	}

	private MidiConfig.Input getMidiKeyAssign(int index, int column) {
		return getMidiKeyAssign(midiConfig, index, column);
	}

	private static MidiConfig.Input getMidiKeyAssign(MidiConfig midiCfg, int index, int column) {
		if (midiCfg == null) {
			return null;
		}
		if (column == 1) {
			if (index >= 0) {
				final MidiConfig.Input[] sec = midiCfg.getSecondaryKeys();
				return sec != null && index < sec.length ? sec[index] : null;
			}
			return switch (index) {
				case -1 -> midiCfg.getSecondaryStart();
				case -2 -> midiCfg.getSecondarySelect();
				case -3 -> midiCfg.getSecondaryFunction();
				default -> null;
			};
		}
		if (index >= 0) {
			final MidiConfig.Input[] keys = midiCfg.getKeys();
			return keys != null && index < keys.length ? midiCfg.getKeyAssign(index) : null;
		}
		return switch (index) {
			case -1 -> midiCfg.getStart();
			case -2 -> midiCfg.getSelect();
			case -3 -> midiCfg.getFunction();
			default -> null;
		};
	}

	private void clearKeyboardOnly(int index, int column) {
		if (keyboardConfig == null) {
			return;
		}
		if (column == 1) {
			if (index >= 0) {
				final int[] sec = keyboardConfig.getSecondaryKeyAssign();
				if (sec != null && index < sec.length) {
					sec[index] = -1;
				}
			} else if (index == -1) {
				keyboardConfig.setSecondaryStart(-1);
			} else if (index == -2) {
				keyboardConfig.setSecondarySelect(-1);
			} else if (index == -3) {
				keyboardConfig.setSecondaryFunction(-1);
			}
			return;
		}
		final MouseScratchConfig ms = keyboardConfig.getMouseScratchConfig();
		if (index >= 0) {
			keyboardConfig.getKeyAssign()[index] = -1;
			if (ms != null && ms.getKeyAssign() != null && index < ms.getKeyAssign().length) {
				ms.getKeyAssign()[index] = -1;
			}
		} else if (index == -1) {
			keyboardConfig.setStart(-1);
			if (ms != null) ms.setStart(-1);
		} else if (index == -2) {
			keyboardConfig.setSelect(-1);
			if (ms != null) ms.setSelect(-1);
		} else if (index == -3) {
			keyboardConfig.setFunction(-1);
			if (ms != null) ms.setFunction(-1);
		}
	}

	private void setKeyboardOnly(int index, int column, int key) {
		if (column == 1) {
			if (index >= 0) {
				final int[] sec = keyboardConfig.ensureSecondaryKeyAssign();
				if (index < sec.length) {
					sec[index] = key;
				}
			} else if (index == -1) {
				keyboardConfig.setSecondaryStart(key);
			} else if (index == -2) {
				keyboardConfig.setSecondarySelect(key);
			} else if (index == -3) {
				keyboardConfig.setSecondaryFunction(key);
			}
			return;
		}
		if (index >= 0) {
			keyboardConfig.getKeyAssign()[index] = key;
		} else if (index == -1) {
			keyboardConfig.setStart(key);
		} else if (index == -2) {
			keyboardConfig.setSelect(key);
		} else if (index == -3) {
			keyboardConfig.setFunction(key);
		}
	}

	private void setMouseScratchOnly(int index, int scratchCode) {
		final MouseScratchConfig ms = keyboardConfig.getMouseScratchConfig();
		if (ms == null) {
			return;
		}
		if (index >= 0) {
			ms.getKeyAssign()[index] = scratchCode;
		} else if (index == -1) {
			ms.setStart(scratchCode);
		} else if (index == -2) {
			ms.setSelect(scratchCode);
		} else if (index == -3) {
			ms.setFunction(scratchCode);
		}
	}

	private void clearControllerSlot(int device, int index, int column) {
		if (controllerConfigs == null || device < 0 || device >= controllerConfigs.length || controllerConfigs[device] == null) {
			return;
		}
		setControllerSlotOnly(device, index, column, -1);
	}

	private void setControllerSlotOnly(int device, int index, int column, int button) {
		final ControllerConfig cc = controllerConfigs[device];
		if (column == 1) {
			if (index >= 0) {
				final int[] sec = cc.ensureSecondaryKeyAssign();
				if (index < sec.length) {
					sec[index] = button;
				}
			} else if (index == -1) {
				cc.setSecondaryStart(button);
			} else if (index == -2) {
				cc.setSecondarySelect(button);
			} else if (index == -3) {
				cc.setSecondaryFunction(button);
			}
			return;
		}
		if (index >= 0) {
			cc.getKeyAssign()[index] = button;
		} else if (index == -1) {
			cc.setStart(button);
		} else if (index == -2) {
			cc.setSelect(button);
		} else if (index == -3) {
			cc.setFunction(button);
		}
	}

	private void clearMidiOnly(int index, int column) {
		setMidiOnly(index, column, null);
	}

	private void setMidiOnly(int index, int column, MidiConfig.Input value) {
		if (midiConfig == null) {
			return;
		}
		if (column == 1) {
			if (index >= 0) {
				final MidiConfig.Input[] sec = midiConfig.ensureSecondaryKeys();
				if (index < sec.length) {
					sec[index] = value != null ? new MidiConfig.Input(value) : null;
				}
			} else if (index == -1) {
				midiConfig.setSecondaryStart(value != null ? new MidiConfig.Input(value) : null);
			} else if (index == -2) {
				midiConfig.setSecondarySelect(value != null ? new MidiConfig.Input(value) : null);
			} else if (index == -3) {
				midiConfig.setSecondaryFunction(value != null ? new MidiConfig.Input(value) : null);
			}
			return;
		}
		if (index >= 0) {
			midiConfig.setKeyAssign(index, value);
		} else if (index == -1) {
			midiConfig.setStart(value);
		} else if (index == -2) {
			midiConfig.setSelect(value);
		} else if (index == -3) {
			midiConfig.setFunction(value);
		}
	}

	private void clearHardwareLatches(boolean enableAssignmentTrace) {
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (input == null) {
			return;
		}
		final KeyBoardInputProcesseor kb = input.getKeyBoardInputProcesseor();
		if (kb != null) {
			kb.setLastPressedKey(-1);
			if (kb.getMouseScratchInput() != null) {
				kb.getMouseScratchInput().setLastMouseScratch(-1);
			}
		}
		final BMControllerInputProcessor[] controllers = input.getBMInputProcessor();
		knownControllers = controllers;
		if (controllers != null) {
			for (BMControllerInputProcessor bmc : controllers) {
				if (bmc != null) {
					bmc.setEnable(true);
					bmc.setLastPressedButton(-1);
					bmc.setAssignmentTrace(enableAssignmentTrace);
				}
			}
		}
		final MidiInputProcessor midi = input.getMidiInputProcessor();
		if (midi != null) {
			midi.clearLastPressedKey();
		}
	}

	private BMControllerInputProcessor[] syncDetectedControllers(BMSPlayerInputProcessor input) {
		if (input == null) {
			return null;
		}
		final BMControllerInputProcessor[] detected = input.getBMInputProcessor();
		if (detected != null && detected != knownControllers) {
			for (BMControllerInputProcessor controller : detected) {
				if (controller == null) {
					continue;
				}
				controller.setEnable(true);
				boolean known = false;
				if (knownControllers != null) {
					for (BMControllerInputProcessor prev : knownControllers) {
						if (prev == controller) {
							known = true;
							break;
						}
					}
				}
				if (!known) {
					controller.setAssignmentTrace(capturingKey);
					controller.setDeviceSelectionCapture(deviceSelectionSlot >= 0);
				}
			}
			knownControllers = detected;
		}
		return detected;
	}

	private void stopAllCapturesQuietly() {
		capturingKey = false;
		captureSlot = DeviceSlot.ALL;
		capturingShortcut = false;
		deviceSelectionSlot = -1;
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (input != null) {
			final BMControllerInputProcessor[] controllers = input.getBMInputProcessor();
			if (controllers != null) {
				for (BMControllerInputProcessor controller : controllers) {
					if (controller != null) {
						controller.setAssignmentTrace(false);
						controller.setDeviceSelectionCapture(false);
					}
				}
			}
		}
	}

	private void suppressHeldControlKeysSafe() {
		final KeyBoardInputProcesseor kb = getKeyboardProcessor();
		if (kb != null && Gdx.input != null) {
			kb.suppressHeldControlKeys();
		}
	}

	private static boolean isEscapePressed(BMSPlayerInputProcessor input, KeyBoardInputProcesseor keyboard) {
		final boolean controlEsc = input != null && input.isControlKeyPressed(ControlKeys.ESCAPE);
		final boolean kbEsc = keyboard != null && keyboard.getLastPressedKey() == Keys.ESCAPE;
		if (kbEsc) {
			keyboard.setLastPressedKey(-1);
		}
		return controlEsc || kbEsc;
	}

	private void reapplyActiveInputConfig(BMSPlayerInputProcessor input) {
		final PlayerConfig player = resolvePlayerConfig();
		if (player == null) {
			return;
		}
		final MainState current = main.getCurrentState();
		PlayModeConfig targetConfig = null;
		if (current instanceof BMSPlayer play && play.getMode() != null) {
			final PlaySide side = play.getActiveSkinPlaySide() != null ? play.getActiveSkinPlaySide() : PlaySide.P1;
			targetConfig = player.getPlayInputConfig(play.getMode(), side);
		} else if (current != null) {
			final PlaySide side = current.getActiveSkinPlaySide() != null ? current.getActiveSkinPlaySide() : PlaySide.P1;
			targetConfig = player.getMusicSelectInputConfig(side);
		} else {
			targetConfig = activePlayModeConfig;
		}
		if (targetConfig == null) {
			return;
		}
		// Apply per-device configs directly without calling setPlayConfig (which wipes cross-device keys).
		if (targetConfig.getKeyboardConfig() != null && input.getKeyBoardInputProcesseor() != null) {
			input.setKeyboardConfig(targetConfig.getKeyboardConfig());
		}
		if (targetConfig.getController() != null && input.getBMInputProcessor() != null) {
			input.setControllerConfig(targetConfig.getController());
		}
		if (targetConfig.getMidiConfig() != null && input.getMidiInputProcessor() != null) {
			input.setMidiConfig(targetConfig.getMidiConfig());
		}
	}

	private static String displayDeviceName(String name) {
		return name == null ? "" : name.replace('\r', ' ').replace('\n', ' ');
	}

	private static boolean matchesControllerName(String configured, String detected) {
		if (configured == null || detected == null) {
			return false;
		}
		if (configured.equals(detected)) {
			return true;
		}
		return configured.equals(new String(
				detected.getBytes(java.nio.charset.Charset.forName("EUC_JP")),
				java.nio.charset.StandardCharsets.UTF_8));
	}

	private void setStatus(String message, boolean error) {
		this.statusMessage = message != null ? message : "";
		this.statusError = error;
	}

	private void clearStatus() {
		this.statusMessage = "";
		this.statusError = false;
	}

	// ---- Atomic Snapshots for Rollback ---------------------------------------------------------

	private static final class PlayModeSnapshot {
		private final PlayModeConfig savedCopy;
		private final Mode snapshotMode;

		private PlayModeSnapshot(PlayModeConfig savedCopy, Mode snapshotMode) {
			this.savedCopy = savedCopy;
			this.snapshotMode = Objects.requireNonNull(snapshotMode, "snapshotMode");
		}

		static PlayModeSnapshot capture(PlayModeConfig pc, Mode mode) {
			return new PlayModeSnapshot(pc != null ? pc.copyInputs() : null, Objects.requireNonNull(mode, "mode"));
		}

		void restore(PlayModeConfig pc) {
			if (pc == null || savedCopy == null) {
				return;
			}
			pc.copyInputsFrom(savedCopy, snapshotMode);
		}
	}

	private static final class ShortcutsSnapshot {
		private final int[] bindings;

		private ShortcutsSnapshot(int[] bindings) {
			this.bindings = bindings;
		}

		static ShortcutsSnapshot capture(PlayerConfig player) {
			final int[] arr = new int[SHORTCUTS.length];
			for (int i = 0; i < SHORTCUTS.length; i++) {
				arr[i] = player.getShortcutBinding(SHORTCUTS[i]);
			}
			return new ShortcutsSnapshot(arr);
		}

		void restore(PlayerConfig player) {
			player.resetShortcuts();
			for (int i = 0; i < SHORTCUTS.length; i++) {
				player.setShortcutBinding(SHORTCUTS[i], bindings[i]);
			}
		}
	}
}
