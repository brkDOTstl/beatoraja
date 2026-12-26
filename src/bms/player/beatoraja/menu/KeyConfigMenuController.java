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
	private int modeSlot = 1;
	private boolean editingRightSide;
	private int selectedRow;
	private int selectedShortcutIndex;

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
		lastCapturedSummary = "";
		stopAllCapturesQuietly();
		selectModeInternal(preferredMode != null ? preferredMode : Mode.BEAT_7K);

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

	public String getModeLabel() {
		syncActiveMode();
		return MODE_NAMES[mode] + (editingRightSide ? " (2P)" : "");
	}

	public void stepMode(int delta) {
		if (delta == 0) {
			return;
		}
		activeConflict = null;
		stopAllCapturesQuietly();
		final int count = modeCount();
		modeSlot = Math.floorMod(modeSlot + (delta > 0 ? 1 : -1), count);
		syncActiveMode();
		clearStatus();
		dirty = true;
	}

	public void selectMode(Mode preferredMode) {
		activeConflict = null;
		stopAllCapturesQuietly();
		selectModeInternal(preferredMode != null ? preferredMode : Mode.BEAT_7K);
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
					formatKeyboardSlotText(codeIdx),
					formatControllerSlotText(0, codeIdx),
					ctrl2Available ? formatControllerSlotText(1, codeIdx) : "",
					formatMidiSlotText(codeIdx),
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
				if (controllerConfigs == null || devIdx >= controllerConfigs.length || controllerConfigs[devIdx] == null) {
					yield false;
				}
				final String name = getControllerName(devIdx);
				if (name.isBlank() || input == null) {
					yield false;
				}
				final BMControllerInputProcessor[] detected = input.getBMInputProcessor();
				if (detected == null) {
					yield false;
				}
				for (BMControllerInputProcessor c : detected) {
					if (c != null && matchesControllerName(name, c.getName()) && c.isConnected()) {
						yield true;
					}
				}
				yield false;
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
					if (!formatKeyboardSlotText(codeIdx).isEmpty()) {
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
					if (getControllerKeyAssign(devIdx, codeIdx) != -1) {
						yield true;
					}
				}
				yield false;
			}
			case MIDI -> {
				for (int codeIdx : KEYSA[mode]) {
					if (getMidiKeyAssign(codeIdx) != null) {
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
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig);
		final int keyIndex = KEYSA[mode][rowIndex];
		switch (targetSlot) {
			case KEYBOARD -> clearKeyboardOnly(keyIndex);
			case CONTROLLER_1 -> clearControllerSlot(0, keyIndex);
			case CONTROLLER_2 -> clearControllerSlot(1, keyIndex);
			case MIDI -> clearMidiOnly(keyIndex);
			case ALL -> {
				clearKeyboardOnly(keyIndex);
				for (int i = 0; i < controllerConfigs.length; i++) {
					clearControllerSlot(i, keyIndex);
				}
				clearMidiOnly(keyIndex);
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
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig);
		final Mode activeMode = MODE_HINT[mode];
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
		final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig);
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
					final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig);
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
					final String rejection = KeyConfiguration.validateKeyboardAssignment(player, keyboardConfig, keyCodeIndex, pressedKey);
					if (rejection != null) {
						setStatus(rejection, true);
						dirty = true;
						return true;
					}
					final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig);
					clearKeyboardOnly(keyCodeIndex);
					setKeyboardOnly(keyCodeIndex, pressedKey);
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
					final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig);
					clearKeyboardOnly(keyCodeIndex);
					setMouseScratchOnly(keyCodeIndex, scratchCode);
					stopAllCapturesQuietly();
					final String msName = formatKeyboardSlotText(keyCodeIndex);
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
						final int conflictRow = findControllerSlotConflictRow(matchedSlot, selectedRow, button);
						if (conflictRow >= 0) {
							stopAllCapturesQuietly();
							final DeviceSlot assignedSlot = matchedSlot == 0 ? DeviceSlot.CONTROLLER_1 : DeviceSlot.CONTROLLER_2;
							final String btnName = BMControllerInputProcessor.BMKeys.toString(button);
							activeConflict = new CaptureConflict(
									selectedRow, assignedSlot, button, btnName, conflictRow, KEYS[mode][conflictRow]);
							setStatus(MenuI18n.tf("kc.status.captureConflict",
									assignedSlot.label(), btnName, KEYS[mode][conflictRow]), true);
							dirty = true;
							return true;
						}
						final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig);
						setControllerSlotOnly(matchedSlot, keyCodeIndex, button);
						stopAllCapturesQuietly();
						final DeviceSlot assignedSlot = matchedSlot == 0 ? DeviceSlot.CONTROLLER_1 : DeviceSlot.CONTROLLER_2;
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
					final PlayModeSnapshot snapshot = PlayModeSnapshot.capture(activePlayModeConfig);
					setMidiOnly(keyCodeIndex, midiKey);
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

	private boolean persistWithRollback(Runnable rollback, String successMessage) {
		final boolean saved = main.saveConfigAndReportPlayerResult();
		if (!saved) {
			rollback.run();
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
		final PlayerConfig player = resolvePlayerConfig();
		return player != null && player.isIndependentPlaySides() ? INDEPENDENT_MODE_ORDER.length : MODE_NAMES.length;
	}

	private static int modeIdAt(int slot, boolean independentSides) {
		return independentSides ? INDEPENDENT_MODE_ORDER[slot] : slot;
	}

	private void selectModeInternal(Mode preferredMode) {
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
		final PlayerConfig player = resolvePlayerConfig();
		final boolean independent = player != null && player.isIndependentPlaySides();
		final int count = independent ? INDEPENDENT_MODE_ORDER.length : MODE_NAMES.length;
		int resolvedSlot = targetModeIndex;
		for (int s = 0; s < count; s++) {
			if (modeIdAt(s, independent) == targetModeIndex) {
				resolvedSlot = s;
				break;
			}
		}
		modeSlot = resolvedSlot;
		syncActiveMode();
	}

	private boolean syncActiveMode() {
		final PlayerConfig player = resolvePlayerConfig();
		final boolean independent = player != null && player.isIndependentPlaySides();
		final int count = independent ? INDEPENDENT_MODE_ORDER.length : MODE_NAMES.length;
		if (modeSlot < 0 || modeSlot >= count) {
			modeSlot = Math.floorMod(modeSlot, count);
		}
		final int modeId = modeIdAt(modeSlot, independent);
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
			if (controllerConfigs[slot] != null && deviceName.equals(controllerConfigs[slot].getName())) {
				return slot;
			}
		}
		return -1;
	}

	private int findControllerSlotConflictRow(int matchedSlot, int targetRow, int button) {
		final int[] assigns = KEYSA[mode];
		for (int r = 0; r < assigns.length; r++) {
			if (r == targetRow) {
				continue;
			}
			final int existing = getControllerKeyAssign(matchedSlot, assigns[r]);
			if (existing >= 0 && existing == button) {
				return r;
			}
		}
		return -1;
	}

	private String formatKeyboardSlotText(int keyCodeIndex) {
		if (keyboardConfig == null) {
			return "";
		}
		final MouseScratchConfig ms = keyboardConfig.getMouseScratchConfig();
		if (ms != null) {
			final String msText = switch (keyCodeIndex) {
				case -1 -> ms.getStartString();
				case -2 -> ms.getSelectString();
				case -3 -> ms.getFunctionString();
				default -> keyCodeIndex >= 0 && keyCodeIndex < ms.getKeyAssign().length ? ms.getKeyString(keyCodeIndex) : null;
			};
			if (msText != null) {
				return msText;
			}
		}
		final int key = getKeyboardKeyAssign(keyCodeIndex);
		if (key == -1) {
			return "";
		}
		final String name = KeyConfiguration.formatKeyboardKeyName(key);
		return name != null ? name : "";
	}

	private String formatControllerSlotText(int device, int keyCodeIndex) {
		if (controllerConfigs == null || device < 0 || device >= controllerConfigs.length || controllerConfigs[device] == null) {
			return "";
		}
		final int btn = getControllerKeyAssign(device, keyCodeIndex);
		if (btn == -1) {
			return "";
		}
		final String name = BMControllerInputProcessor.BMKeys.toString(btn);
		return name != null ? name : "";
	}

	private String formatMidiSlotText(int keyCodeIndex) {
		if (midiConfig == null) {
			return "";
		}
		final MidiConfig.Input midi = getMidiKeyAssign(keyCodeIndex);
		if (midi == null) {
			return "";
		}
		final String name = midi.toString();
		return name != null ? name : "";
	}

	private int getKeyboardKeyAssign(int index) {
		if (keyboardConfig == null) {
			return -1;
		}
		if (index >= 0) {
			return index < keyboardConfig.getKeyAssign().length ? keyboardConfig.getKeyAssign()[index] : -1;
		}
		return switch (index) {
			case -1 -> keyboardConfig.getStart();
			case -2 -> keyboardConfig.getSelect();
			case -3 -> keyboardConfig.getFunction();
			default -> -1;
		};
	}

	private int getControllerKeyAssign(int device, int index) {
		final ControllerConfig cc = controllerConfigs[device];
		if (index >= 0) {
			return index < cc.getKeyAssign().length ? cc.getKeyAssign()[index] : -1;
		}
		return switch (index) {
			case -1 -> cc.getStart();
			case -2 -> cc.getSelect();
			case -3 -> cc.getFunction();
			default -> -1;
		};
	}

	private MidiConfig.Input getMidiKeyAssign(int index) {
		if (midiConfig == null) {
			return null;
		}
		if (index >= 0) {
			return index < midiConfig.getKeys().length ? midiConfig.getKeyAssign(index) : null;
		}
		return switch (index) {
			case -1 -> midiConfig.getStart();
			case -2 -> midiConfig.getSelect();
			case -3 -> midiConfig.getFunction();
			default -> null;
		};
	}

	private void clearKeyboardOnly(int index) {
		if (keyboardConfig == null) {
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

	private void setKeyboardOnly(int index, int key) {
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

	private void clearControllerSlot(int device, int index) {
		if (controllerConfigs == null || device < 0 || device >= controllerConfigs.length || controllerConfigs[device] == null) {
			return;
		}
		setControllerSlotOnly(device, index, -1);
	}

	private void setControllerSlotOnly(int device, int index, int button) {
		final ControllerConfig cc = controllerConfigs[device];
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

	private void clearMidiOnly(int index) {
		setMidiOnly(index, null);
	}

	private void setMidiOnly(int index, MidiConfig.Input value) {
		if (midiConfig == null) {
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
		private final int[] kbKeys;
		private final int kbStart, kbSelect, kbFunction;
		private final int[] msKeys;
		private final int msStart, msSelect, msFunction;
		private final ControllerSnapshot[] controllers;
		private final MidiConfig.Input[] midiKeys;
		private final MidiConfig.Input midiStart, midiSelect, midiFunction;

		private PlayModeSnapshot(
				int[] kbKeys, int kbStart, int kbSelect, int kbFunction,
				int[] msKeys, int msStart, int msSelect, int msFunction,
				ControllerSnapshot[] controllers,
				MidiConfig.Input[] midiKeys, MidiConfig.Input midiStart, MidiConfig.Input midiSelect, MidiConfig.Input midiFunction) {
			this.kbKeys = kbKeys;
			this.kbStart = kbStart;
			this.kbSelect = kbSelect;
			this.kbFunction = kbFunction;
			this.msKeys = msKeys;
			this.msStart = msStart;
			this.msSelect = msSelect;
			this.msFunction = msFunction;
			this.controllers = controllers;
			this.midiKeys = midiKeys;
			this.midiStart = midiStart;
			this.midiSelect = midiSelect;
			this.midiFunction = midiFunction;
		}

		static PlayModeSnapshot capture(PlayModeConfig pc) {
			final KeyboardConfig kb = pc.getKeyboardConfig();
			final int[] kbKeys = kb != null && kb.getKeyAssign() != null ? kb.getKeyAssign().clone() : null;
			final int kbStart = kb != null ? kb.getStart() : -1;
			final int kbSelect = kb != null ? kb.getSelect() : -1;
			final int kbFunction = kb != null ? kb.getFunction() : -1;

			final MouseScratchConfig ms = kb != null ? kb.getMouseScratchConfig() : null;
			final int[] msKeys = ms != null && ms.getKeyAssign() != null ? ms.getKeyAssign().clone() : null;
			final int msStart = ms != null ? ms.getStart() : -1;
			final int msSelect = ms != null ? ms.getSelect() : -1;
			final int msFunction = ms != null ? ms.getFunction() : -1;

			final ControllerConfig[] ccs = pc.getController();
			final ControllerSnapshot[] ctrlSnaps = ccs != null ? new ControllerSnapshot[ccs.length] : null;
			if (ccs != null) {
				for (int i = 0; i < ccs.length; i++) {
					ctrlSnaps[i] = ccs[i] != null ? ControllerSnapshot.capture(ccs[i]) : null;
				}
			}

			final MidiConfig midi = pc.getMidiConfig();
			final MidiConfig.Input[] midiKeys;
			if (midi != null && midi.getKeys() != null) {
				final MidiConfig.Input[] src = midi.getKeys();
				midiKeys = new MidiConfig.Input[src.length];
				for (int i = 0; i < src.length; i++) {
					midiKeys[i] = src[i] != null ? new MidiConfig.Input(src[i]) : null;
				}
			} else {
				midiKeys = null;
			}
			final MidiConfig.Input midiStart = midi != null && midi.getStart() != null ? new MidiConfig.Input(midi.getStart()) : null;
			final MidiConfig.Input midiSelect = midi != null && midi.getSelect() != null ? new MidiConfig.Input(midi.getSelect()) : null;
			final MidiConfig.Input midiFunction = midi != null && midi.getFunction() != null ? new MidiConfig.Input(midi.getFunction()) : null;

			return new PlayModeSnapshot(
					kbKeys, kbStart, kbSelect, kbFunction,
					msKeys, msStart, msSelect, msFunction,
					ctrlSnaps,
					midiKeys, midiStart, midiSelect, midiFunction);
		}

		void restore(PlayModeConfig pc) {
			if (pc == null) {
				return;
			}
			final KeyboardConfig kb = pc.getKeyboardConfig();
			if (kb != null) {
				if (kbKeys != null) {
					kb.setKeyAssign(kbKeys.clone());
				}
				kb.setStart(kbStart);
				kb.setSelect(kbSelect);
				kb.setFunction(kbFunction);
				final MouseScratchConfig ms = kb.getMouseScratchConfig();
				if (ms != null) {
					if (msKeys != null) {
						ms.setKeyAssign(msKeys.clone());
					}
					ms.setStart(msStart);
					ms.setSelect(msSelect);
					ms.setFunction(msFunction);
				}
			}
			final ControllerConfig[] ccs = pc.getController();
			if (controllers != null && ccs != null) {
				final int len = Math.min(controllers.length, ccs.length);
				for (int i = 0; i < len; i++) {
					if (controllers[i] != null && ccs[i] != null) {
						controllers[i].restore(ccs[i]);
					}
				}
				pc.setController(ccs);
			}
			final MidiConfig midi = pc.getMidiConfig();
			if (midi != null) {
				if (midiKeys != null) {
					final MidiConfig.Input[] copy = new MidiConfig.Input[midiKeys.length];
					for (int i = 0; i < midiKeys.length; i++) {
						copy[i] = midiKeys[i] != null ? new MidiConfig.Input(midiKeys[i]) : null;
					}
					midi.setKeys(copy);
				}
				midi.setStart(midiStart != null ? new MidiConfig.Input(midiStart) : null);
				midi.setSelect(midiSelect != null ? new MidiConfig.Input(midiSelect) : null);
				midi.setFunction(midiFunction != null ? new MidiConfig.Input(midiFunction) : null);
			}
		}
	}

	private static final class ControllerSnapshot {
		private final String name;
		private final int[] keys;
		private final int start, select, function;

		private ControllerSnapshot(String name, int[] keys, int start, int select, int function) {
			this.name = name;
			this.keys = keys;
			this.start = start;
			this.select = select;
			this.function = function;
		}

		static ControllerSnapshot capture(ControllerConfig cc) {
			return new ControllerSnapshot(
					cc.getName(),
					cc.getKeyAssign() != null ? cc.getKeyAssign().clone() : null,
					cc.getStart(),
					cc.getSelect(),
					cc.getFunction());
		}

		void restore(ControllerConfig cc) {
			cc.setName(name);
			if (keys != null) {
				cc.setKeyAssign(keys.clone());
			}
			cc.setStart(start);
			cc.setSelect(select);
			cc.setFunction(function);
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
