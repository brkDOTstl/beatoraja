package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.badlogic.gdx.Input;
import com.badlogic.gdx.graphics.Color;

import bms.model.Mode;
import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayModeConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.input.keyboard.KeyBoardInputProcesseor.ControlKeys;
import bms.player.beatoraja.play.AutoJudgeCalibrator;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.preview.PreviewGuard;
import bms.player.beatoraja.skin.CoreVisualSettings;
import bms.player.beatoraja.skin.CoreVisualSettings.Tune;
import bms.player.beatoraja.skin.SkinType;

/**
 * Pure-Java, headless-testable controller for the separate non-blocking Hotkey Menu
 * ({@code 快捷键菜单}).
 *
 * <p>Strictly separated from {@link SkinSettingsController} (native skin options/files/offsets).
 * Shares single backing storage on {@link PlayerConfig} ({@link CoreVisualSettings},
 * {@link HierarchicalSettingsConfig}, {@link PlayHotkeyConfig}) with the ESC menu and in-play hotkeys.
 */
public final class HotkeyMenuController {

	public enum Tab {
		VISUAL("hotkey.tab.visual"),
		PLAY_TUNING("hotkey.tab.playTuning"),
		HOTKEYS("hotkey.tab.hotkeys");

		private final String labelKey;

		Tab(String labelKey) {
			this.labelKey = labelKey;
		}

		public String label() {
			return MenuI18n.t(labelKey);
		}
	}

	public record CalibratorStatus(
			boolean available,
			int sampleCount,
			double lastMeanOffsetMs,
			int totalAppliedDeltaMs,
			String summary) {
	}

	public record HotkeySlotRow(
			int digit,
			String keyLabel,
			PlayHotkeyAction action,
			String actionLabel,
			String conflictBadge) {
		public boolean hasConflict() {
			return conflictBadge != null && !conflictBadge.isEmpty();
		}
	}

	public static final int[] DISPLAY_DIGIT_ORDER = { 1, 2, 3, 4, 5, 6, 7, 8, 9, 0 };
	public static final float ALPHA_STEP = 0.05f;
	public static final float SCALE_STEP = 0.05f;
	public static final float DEFAULT_PANEL_WIDTH = 440f;
	public static final float DEFAULT_PANEL_HEIGHT = 450f;

	private final MainController main;
	private Tab activeTab = Tab.VISUAL;
	private PlayHotkeyAction adjustment;
	private CoreVisualSettings adjustmentStart;
	private String hint;
	private long hintUntil;
	private int lastX, lastY;
	private long nextRepeat;
	private String statusMessage = "";
	private boolean statusError;
	private boolean dirty = true;

	private static final float DEFAULT_PANEL_X = 20f;
	private static final float DEFAULT_PANEL_Y = 20f;

	private float panelX = DEFAULT_PANEL_X;
	private float panelY = DEFAULT_PANEL_Y;
	private float panelWidth = DEFAULT_PANEL_WIDTH;
	private float panelHeight = DEFAULT_PANEL_HEIGHT;
	private float panelScale = FloatingPanelLayout.DEFAULT_USER_SCALE;
	private float preferredPanelX = DEFAULT_PANEL_X;
	private float preferredPanelY = DEFAULT_PANEL_Y;
	private float preferredPanelWidth = DEFAULT_PANEL_WIDTH;
	private float preferredPanelHeight = DEFAULT_PANEL_HEIGHT;
	private boolean hasUserPosition;
	private boolean hasUserSize;
	private PlayerConfig loadedLayoutProfile;

	public HotkeyMenuController(MainController main) {
		this.main = Objects.requireNonNull(main, "main");
		loadLayoutFromProfileIfNeeded();
	}

	public Tab getActiveTab() {
		return activeTab;
	}

	public void setActiveTab(Tab tab) {
		if (tab != null && (tab != activeTab || adjustment != null)) {
			clearHint();
			activeTab = tab;
			clearStatus();
			dirty = true;
		}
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

	public void onOpened() {
		clearHint();
		clearStatus();
		loadLayoutFromProfileIfNeeded();
		dirty = true;
	}

	public PlayHotkeyAction getAdjustment() { return adjustment; }

	public void selectAdjustment(PlayHotkeyAction action) {
		selectAdjustment(action, System.nanoTime());
	}

	public void selectAdjustment(PlayHotkeyAction action, long now) {
		if (action == null || !action.isAdjustment()) return;
		if (adjustment == null) adjustmentStart = getCoreVisualSettings().copy();
		adjustment = action;
		lastX = lastY = 0;
		nextRepeat = 0;
		updateHint(action, now);
	}

	public void endAdjustment(long now) {
		if (adjustment == null) return;
		adjustment = null;
		hintUntil = now + 850_000_000L;
		// Compare once on release. No serialization or filesystem I/O while a key repeats.
		CoreVisualSettings before = adjustmentStart;
		adjustmentStart = null;
		if (before != null && !before.equals(getCoreVisualSettings())) saveHotkeyChange();
	}

	public void saveHotkeyChange() {
		if (!persistPlayerConfig(MenuI18n.t("hotkey.status.saved"))) {
			// The menu or state transition that flushes this change can also clear the digit hint.
			if (main.getMessageRenderer() != null) {
				main.getMessageRenderer().addMessage(statusMessage, 3500, Color.ORANGE, 0);
			}
			hint = statusMessage;
			dirty = true;
		}
	}

	public void clearHint() {
		endAdjustment(0);
		hint = null;
		hintUntil = 0;
	}

	public String hintAt(long now) {
		return adjustment != null || now - hintUntil < 0 ? hint : null;
	}

	private String axes(CoreVisualSettings visual, Tune x, Tune y) {
		return "← →  " + x.format(visual.get(x)) + "      ↑ ↓  " + y.format(visual.get(y));
	}

	private static String coverValue(boolean enabled, float amount) {
		return enabled ? Integer.toString(Math.round(amount * 1000)) : "OFF";
	}

	public void updateHint(PlayHotkeyAction action, long now) {
		CoreVisualSettings v = getCoreVisualSettings();
		PlayerConfig p = main.getPlayerConfig();
		if (p == null) return;
		// Replay and autoplay can adjust a temporary play config without changing the player's stored values.
		var lane = main.getCurrentState() instanceof BMSPlayer play && play.isPlayerReady()
				? play.getLanerender() : null;
		hint = switch (action) {
			case ADJUST_LANE_POSITION -> "SCREEN POSITION    " + axes(v, Tune.LANE_X, Tune.LANE_Y);
			case ADJUST_LANE_SCALE -> "SCREEN SCALE    " + axes(v, Tune.LANE_WIDTH, Tune.LANE_HEIGHT);
			case ADJUST_JUDGE_POSITION -> "JUDGE POSITION    " + axes(v, Tune.JUDGE_X, Tune.JUDGE_Y);
			case ADJUST_NOTE_SIZE -> "NOTE SIZE    " + axes(v, Tune.NOTE_WIDTH, Tune.NOTE_HEIGHT);
			case ADJUST_BOMB -> "BOMB    ← → OPACITY " + Math.round(v.getBombAlpha() * 100)
					+ "%    ↑ ↓ SIZE " + Math.round(v.getBombScale() * 100) + "%";
			case ADJUST_BEAM -> "KEY BEAM    ← → OPACITY " + v.get(Tune.BEAM_ALPHA)
					+ "%    ↑ ↓ HEIGHT " + v.get(Tune.BEAM_HEIGHT) + "%";
			case CYCLE_DARK -> "DARK    ←  " + Tune.DARK.format(v.get(Tune.DARK)) + "  →";
			case JUDGE_TIMING_MINUS, JUDGE_TIMING_PLUS -> "JUDGE OFFSET    " + p.getJudgetiming() + " ms";
			case TOGGLE_AUTO_JUDGE_CALIBRATION -> "AUTO ADJUST    " +
					(!p.isNotesDisplayTimingAutoAdjust() ? "OFF" : switch (getAutoJudgeCalibrationMode()) {
						case PlayerConfig.AUTO_JUDGE_CALIBRATION_BEATORAJA -> "beatoraja";
						case PlayerConfig.AUTO_JUDGE_CALIBRATION_LR2 -> "LR2";
						case PlayerConfig.AUTO_JUDGE_CALIBRATION_IIDX -> "Arcade";
						default -> "OFF";
					});
			case TOGGLE_LANECOVER, LANECOVER_DOWN, LANECOVER_UP -> "SUDDEN+    " + (lane != null
					? coverValue(lane.isEnableLanecover(), lane.getFullLaneLanecover()) : coverValue(isLaneCoverEnabled(), getLaneCover()));
			case TOGGLE_LIFT, LIFT_DOWN, LIFT_UP -> "LIFT    " + (lane != null
					? coverValue(lane.isEnableLift(), lane.getLiftRegion()) : coverValue(isLiftEnabled(), getLift()));
			case TOGGLE_HIDDEN, HIDDEN_DOWN, HIDDEN_UP -> "HIDDEN    " + (lane != null
					? coverValue(lane.isEnableHidden(), lane.getHiddenCover()) : coverValue(isHiddenEnabled(), getHidden()));
			case CYCLE_TRANSLUCENT_LANECOVER -> "COVER OPACITY    " + Math.round(v.getLaneCoverAlpha() * 100) + "%";
			case TOGGLE_NO_BLINK -> "NO BLINK    " + (v.isNoBlink() ? "ON" : "OFF");
			case TOGGLE_PGREAT_FIX -> "PGREAT FIX    " + (v.isPgreatFix() ? "ON" : "OFF");
			case TOGGLE_HOTKEY_MENU, NONE -> null;
		};
		hintUntil = now + 1_050_000_000L;
		dirty = true;
	}

	public boolean stepVisual(Tune key, int delta) {
		if (key == null || delta == 0) return false;
		CoreVisualSettings settings = getCoreVisualSettings();
		settings.step(key, delta);
		dirty = true;
		return persistPlayerConfig(key.label + "    " + key.format(settings.get(key)));
	}

	boolean setVisual(Tune key, int value) {
		if (key == null) return false;
		final CoreVisualSettings settings = getCoreVisualSettings();
		settings.set(key, value);
		dirty = true;
		return persistPlayerConfig(key.label + "    " + key.format(settings.get(key)));
	}

	/** Held note bindings win over arrows. Key repeat never writes a profile on the render loop. */
	public void applyArrowInput(BMSPlayerInputProcessor input) {
		applyArrowInput(input, System.nanoTime());
	}

	public void applyArrowInput(BMSPlayerInputProcessor input, long now) {
		if (adjustment == null || input == null) return;
		var left = ControlKeys.LEFT;
		var right = ControlKeys.RIGHT;
		var up = ControlKeys.UP;
		var down = ControlKeys.DOWN;
		int dx = arrow(input, right) - arrow(input, left);
		int dy = arrow(input, up) - arrow(input, down);
		boolean fresh = dx != lastX || dy != lastY;
		lastX = dx;
		lastY = dy;
		if (dx == 0 && dy == 0) return;
		if (adjustment == PlayHotkeyAction.CYCLE_DARK) {
			// A discrete switch: holding the arrow must not run through all three modes.
			if (!fresh) return;
			var v = getCoreVisualSettings();
			int direction = dx != 0 ? dx : dy;
			v.set(Tune.DARK, Math.floorMod(v.get(Tune.DARK) + direction, 3));
			updateHint(adjustment, now);
			return;
		}
		if (!fresh && now - nextRepeat < 0) return;
		nextRepeat = now + (fresh ? 280_000_000L : 48_000_000L);
		CoreVisualSettings s = getCoreVisualSettings();
		switch (adjustment) {
			case ADJUST_LANE_POSITION -> { s.step(Tune.LANE_X, dx); s.step(Tune.LANE_Y, dy); }
			case ADJUST_LANE_SCALE -> { s.step(Tune.LANE_WIDTH, dx); s.step(Tune.LANE_HEIGHT, dy); }
			case ADJUST_JUDGE_POSITION -> { s.step(Tune.JUDGE_X, dx); s.step(Tune.JUDGE_Y, dy); }
			case ADJUST_NOTE_SIZE -> { s.step(Tune.NOTE_WIDTH, dx); s.step(Tune.NOTE_HEIGHT, dy); }
			case ADJUST_BOMB -> {
				s.setBombAlpha(round2(s.getBombAlpha() + dx * ALPHA_STEP));
				s.setBombScale(round2(s.getBombScale() + dy * SCALE_STEP));
			}
			case ADJUST_BEAM -> { s.step(Tune.BEAM_ALPHA, dx); s.step(Tune.BEAM_HEIGHT, dy); }
			default -> { return; }
		}
		updateHint(adjustment, now);
	}

	private static int arrow(BMSPlayerInputProcessor input,
			ControlKeys key) {
		return (input.getControlKeyState(key) || input.isPlayControlTap(key)) && !input.isActivePlayKey(key.keycode) ? 1 : 0;
	}

	public void closeMenu() {
		main.closeHotkeyMenu();
	}

	// ---- Section 1: Core Visual Grouping (CoreVisualSettings via SkinPropertyMapper) -----------

	public CoreVisualSettings getCoreVisualSettings() {
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null) {
			return new CoreVisualSettings();
		}
		CoreVisualSettings settings = player.getCoreVisualSettings();
		if (settings == null) {
			settings = new CoreVisualSettings();
			player.setCoreVisualSettings(settings);
		}
		return settings;
	}

	public boolean stepBombAlpha(int steps) {
		if (steps == 0) {
			return false;
		}
		final CoreVisualSettings s = getCoreVisualSettings();
		return setBombAlpha(round2(s.getBombAlpha() + steps * ALPHA_STEP));
	}

	public boolean setBombAlpha(float alpha) {
		final CoreVisualSettings s = getCoreVisualSettings();
		s.setBombAlpha(alpha);
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.bombAlpha", s.getBombAlpha() * 100f));
	}

	public boolean stepBombScale(int steps) {
		if (steps == 0) {
			return false;
		}
		final CoreVisualSettings s = getCoreVisualSettings();
		return setBombScale(round2(s.getBombScale() + steps * SCALE_STEP));
	}

	public boolean setBombScale(float scale) {
		final CoreVisualSettings s = getCoreVisualSettings();
		s.setBombScale(scale);
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.bombScale", s.getBombScale() * 100f));
	}

	public boolean stepHoldAlpha(int steps) {
		if (steps == 0) {
			return false;
		}
		final CoreVisualSettings s = getCoreVisualSettings();
		return setHoldAlpha(round2(s.getHoldAlpha() + steps * ALPHA_STEP));
	}

	public boolean setHoldAlpha(float alpha) {
		final CoreVisualSettings s = getCoreVisualSettings();
		s.setHoldAlpha(alpha);
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.holdAlpha", s.getHoldAlpha() * 100f));
	}

	public boolean stepHoldScale(int steps) {
		if (steps == 0) {
			return false;
		}
		final CoreVisualSettings s = getCoreVisualSettings();
		return setHoldScale(round2(s.getHoldScale() + steps * SCALE_STEP));
	}

	public boolean setHoldScale(float scale) {
		final CoreVisualSettings s = getCoreVisualSettings();
		s.setHoldScale(scale);
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.holdScale", s.getHoldScale() * 100f));
	}

	public boolean stepLaneCoverAlpha(int steps) {
		if (steps == 0) {
			return false;
		}
		final CoreVisualSettings s = getCoreVisualSettings();
		return setLaneCoverAlpha(round2(s.getLaneCoverAlpha() + steps * ALPHA_STEP));
	}

	public boolean setLaneCoverAlpha(float alpha) {
		final CoreVisualSettings s = getCoreVisualSettings();
		s.setLaneCoverAlpha(alpha);
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.coverAlpha", s.getLaneCoverAlpha() * 100f));
	}

	public boolean toggleTranslucentLaneCover() {
		final CoreVisualSettings s = getCoreVisualSettings();
		final float next = s.getLaneCoverAlpha() > 0.75f ? 0.50f : 1.00f;
		return setLaneCoverAlpha(next);
	}

	public boolean toggleNoBlink() {
		return setNoBlink(!getCoreVisualSettings().isNoBlink());
	}

	public boolean setNoBlink(boolean enabled) {
		final CoreVisualSettings s = getCoreVisualSettings();
		s.setNoBlink(enabled);
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.noBlink", MenuI18n.t(enabled ? "common.on" : "common.off")));
	}

	public boolean togglePgreatFix() {
		return setPgreatFix(!getCoreVisualSettings().isPgreatFix());
	}

	public boolean setPgreatFix(boolean enabled) {
		final CoreVisualSettings s = getCoreVisualSettings();
		s.setPgreatFix(enabled);
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.pgreatFix", MenuI18n.t(enabled ? "common.on" : "common.off")));
	}

	public boolean resetVisualDefaults() {
		final CoreVisualSettings s = getCoreVisualSettings();
		s.resetToDefaults();
		dirty = true;
		return persistPlayerConfig(MenuI18n.t("hotkey.status.visualReset"));
	}

	// ---- Section 2: Play Tuning & Auto Judge Calibration (Single Backing Storage) --------------

	public Mode getActiveMode() {
		final MainState current = main.getCurrentState();
		if (current instanceof BMSPlayer play && play.getMode() != null) {
			return HierarchicalSettingsConfig.canonicalMode(play.getMode());
		}
		final PlayerResource resource = main.getPlayerResource();
		if (resource != null && resource.getBMSModel() != null && resource.getBMSModel().getMode() != null) {
			return HierarchicalSettingsConfig.canonicalMode(resource.getBMSModel().getMode());
		}
		return Mode.BEAT_7K;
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
		final PlaySide side = current != null && current.getActiveSkinPlaySide() != null
				? current.getActiveSkinPlaySide()
				: PlaySide.P1;
		return SettingsResolver.skinPathFor(player, SkinType.getPlaySkinType(getActiveMode(), false), side);
	}

	public int getJudgeTimingMs() {
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null) {
			return 0;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final Object val = resolver.resolve(PlaySettingKey.JUDGETIMING, getActiveMode(), getActiveSkinPath()).effectiveValue();
		return val instanceof Number n ? n.intValue() : player.getJudgetiming();
	}

	public boolean stepJudgeTiming(int deltaMs) {
		if (deltaMs == 0 || main.getPlayerConfig() == null) {
			return false;
		}
		return setJudgeTimingMs(getJudgeTimingMs() + deltaMs);
	}

	boolean setJudgeTimingMs(int targetMs) {
		if (main.getPlayerConfig() == null) {
			return false;
		}
		final int next = Math.max(PlayerConfig.JUDGETIMING_MIN,
				Math.min(PlayerConfig.JUDGETIMING_MAX, targetMs));
		final SettingsResolver resolver = main.createSettingsResolver();
		resolver.set(PlaySettingKey.JUDGETIMING, next, SettingTier.GLOBAL, getActiveMode(), getActiveSkinPath());
		dirty = true;
		final String formatted = (next > 0 ? "+" : "") + next + " ms";
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.judgeTiming", formatted));
	}

	public boolean isAutoJudgeTimingEnabled() {
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null) {
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		final Object val = resolver.resolve(PlaySettingKey.AUTO_JUDGETIMING, getActiveMode(), getActiveSkinPath()).effectiveValue();
		return Boolean.TRUE.equals(val);
	}

	public boolean toggleAutoJudgeTiming() {
		return setAutoJudgeTimingEnabled(!isAutoJudgeTimingEnabled());
	}

	private void clearTimingWindow() {
		if (main.getCurrentState() instanceof BMSPlayer play && play.getAutoJudgeCalibrator() != null) {
			play.getAutoJudgeCalibrator().reset();
		}
	}

	public boolean setAutoJudgeTimingEnabled(boolean enabled) {
		if (main.getPlayerConfig() == null) {
			return false;
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		clearTimingWindow();
		resolver.set(PlaySettingKey.AUTO_JUDGETIMING, enabled, SettingTier.GLOBAL, getActiveMode(), getActiveSkinPath());
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.autoJudge", MenuI18n.t(enabled ? "common.on" : "common.off")));
	}

	public int getAutoJudgeCalibrationMode() {
		final PlayerConfig player = main.getPlayerConfig();
		return player != null ? player.getAutoJudgeCalibrationMode() : PlayerConfig.AUTO_JUDGE_CALIBRATION_BEATORAJA;
	}

	public String getAutoJudgeCalibrationModeLabel() {
		return switch (getAutoJudgeCalibrationMode()) {
			case PlayerConfig.AUTO_JUDGE_CALIBRATION_OFF -> MenuI18n.t("hotkey.cal.off");
			case PlayerConfig.AUTO_JUDGE_CALIBRATION_BEATORAJA -> MenuI18n.t("hotkey.cal.beatoraja");
			case PlayerConfig.AUTO_JUDGE_CALIBRATION_LR2 -> MenuI18n.t("hotkey.cal.lr2");
			default -> MenuI18n.t("hotkey.cal.iidx");
		};
	}

	public boolean cycleAutoJudgeCalibrationMode(int delta) {
		if (delta == 0) {
			return false;
		}
		final int[] modes = {
				PlayerConfig.AUTO_JUDGE_CALIBRATION_LR2,
				PlayerConfig.AUTO_JUDGE_CALIBRATION_IIDX,
				PlayerConfig.AUTO_JUDGE_CALIBRATION_BEATORAJA
		};
		final int cur = getAutoJudgeCalibrationMode();
		int idx = 0;
		for (int i = 0; i < modes.length; i++) {
			if (modes[i] == cur) {
				idx = i;
				break;
			}
		}
		final int nextIdx = Math.floorMod(idx + (delta > 0 ? 1 : -1), modes.length);
		return setAutoJudgeCalibrationMode(modes[nextIdx]);
	}

	public boolean setAutoJudgeCalibrationMode(int mode) {
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null) {
			return false;
		}
		player.setAutoJudgeCalibrationMode(mode);
		clearTimingWindow();
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.calMode", getAutoJudgeCalibrationModeLabel()));
	}

	public CalibratorStatus getCalibratorStatus() {
		final MainState current = main.getCurrentState();
		if (current instanceof BMSPlayer play) {
			final AutoJudgeCalibrator cal = play.getAutoJudgeCalibrator();
			if (cal != null) {
				final int samples = cal.getSampleCount();
				final double mean = cal.getLastMeanOffsetMs();
				final int delta = cal.getTotalAppliedDeltaMs();
				final String summary = MenuI18n.tf("hotkey.cal.summary", samples, mean, delta);
				return new CalibratorStatus(true, samples, mean, delta, summary);
			}
		}
		return new CalibratorStatus(false, 0, 0.0, 0, MenuI18n.t("hotkey.cal.idle"));
	}

	public boolean resetAutoJudgeCalibrator() {
		final MainState current = main.getCurrentState();
		if (current instanceof BMSPlayer play && play.getAutoJudgeCalibrator() != null) {
			play.getAutoJudgeCalibrator().reset();
			setStatus(MenuI18n.t("hotkey.status.calReset"), false);
			dirty = true;
			return true;
		}
		setStatus(MenuI18n.t("hotkey.status.calNotPlaying"), false);
		dirty = true;
		return false;
	}

	public boolean isLaneCoverEnabled() {
		return Boolean.TRUE.equals(resolvePlayKey(PlaySettingKey.ENABLE_LANECOVER));
	}

	public float getLaneCover() {
		final Object val = resolvePlayKey(PlaySettingKey.LANECOVER);
		return val instanceof Number n ? n.floatValue() : 0.2f;
	}

	public boolean toggleLaneCover() {
		final boolean next = !isLaneCoverEnabled();
		return writePlayKey(PlaySettingKey.ENABLE_LANECOVER, next,
				MenuI18n.tf("hotkey.status.suddenToggle", MenuI18n.t(next ? "common.on" : "common.off")));
	}

	public boolean stepLaneCover(int deltaPercent) {
		if (deltaPercent == 0) {
			return false;
		}
		return setLaneCover(getLaneCover() + deltaPercent * 0.01f);
	}

	boolean setLaneCover(float value) {
		final float next = round3(Math.max(0f, Math.min(1f, Float.isFinite(value) ? value : getLaneCover())));
		return writePlayKey(PlaySettingKey.LANECOVER, next,
				MenuI18n.tf("hotkey.status.suddenVal", next * 100f));
	}

	public boolean isLiftEnabled() {
		return Boolean.TRUE.equals(resolvePlayKey(PlaySettingKey.ENABLE_LIFT));
	}

	public float getLift() {
		final Object val = resolvePlayKey(PlaySettingKey.LIFT);
		return val instanceof Number n ? n.floatValue() : 0.1f;
	}

	public boolean toggleLift() {
		final boolean next = !isLiftEnabled();
		return writePlayKey(PlaySettingKey.ENABLE_LIFT, next,
				MenuI18n.tf("hotkey.status.liftToggle", MenuI18n.t(next ? "common.on" : "common.off")));
	}

	public boolean stepLift(int deltaPercent) {
		if (deltaPercent == 0) {
			return false;
		}
		return setLift(getLift() + deltaPercent * 0.01f);
	}

	boolean setLift(float value) {
		final float next = round3(Math.max(0f, Math.min(1f, Float.isFinite(value) ? value : getLift())));
		return writePlayKey(PlaySettingKey.LIFT, next,
				MenuI18n.tf("hotkey.status.liftVal", next * 100f));
	}

	public boolean isHiddenEnabled() {
		return Boolean.TRUE.equals(resolvePlayKey(PlaySettingKey.ENABLE_HIDDEN));
	}

	public float getHidden() {
		final Object val = resolvePlayKey(PlaySettingKey.HIDDEN);
		return val instanceof Number n ? n.floatValue() : 0.1f;
	}

	public boolean toggleHidden() {
		final boolean next = !isHiddenEnabled();
		return writePlayKey(PlaySettingKey.ENABLE_HIDDEN, next,
				MenuI18n.tf("hotkey.status.hiddenToggle", MenuI18n.t(next ? "common.on" : "common.off")));
	}

	public boolean stepHidden(int deltaPercent) {
		if (deltaPercent == 0) {
			return false;
		}
		return setHidden(getHidden() + deltaPercent * 0.01f);
	}

	boolean setHidden(float value) {
		final float next = round3(Math.max(0f, Math.min(1f, Float.isFinite(value) ? value : getHidden())));
		return writePlayKey(PlaySettingKey.HIDDEN, next,
				MenuI18n.tf("hotkey.status.hiddenVal", next * 100f));
	}

	// ---- Section 3: Configurable In-Play Digit Hotkeys (1-7 / 8-9 / 0) -------------------------

	public PlayHotkeyConfig getPlayHotkeys() {
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null) {
			return new PlayHotkeyConfig();
		}
		PlayHotkeyConfig cfg = player.getPlayHotkeys();
		if (cfg == null) {
			cfg = new PlayHotkeyConfig();
			player.setPlayHotkeys(cfg);
		}
		return cfg;
	}

	public boolean isPlayHotkeysEnabled() {
		return getPlayHotkeys().isEnabled();
	}

	public boolean togglePlayHotkeysEnabled() {
		return setPlayHotkeysEnabled(!isPlayHotkeysEnabled());
	}

	public boolean setPlayHotkeysEnabled(boolean enabled) {
		getPlayHotkeys().setEnabled(enabled);
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.masterToggle", MenuI18n.t(enabled ? "common.on" : "common.off")));
	}

	public List<HotkeySlotRow> getHotkeySlotRows() {
		final PlayHotkeyConfig cfg = getPlayHotkeys();
		final List<HotkeySlotRow> rows = new ArrayList<>(DISPLAY_DIGIT_ORDER.length);
		for (int digit : DISPLAY_DIGIT_ORDER) {
			final PlayHotkeyAction action = cfg.getAction(digit);
			final String conflict = detectConflictBadge(digit);
			rows.add(new HotkeySlotRow(digit, MenuI18n.tf("hotkey.slot.digit", digit), action, action.label(), conflict));
		}
		return rows;
	}

	public boolean stepHotkeyAction(int digit, int delta) {
		if (digit < 0 || digit >= PlayHotkeyConfig.SLOT_COUNT || delta == 0) {
			return false;
		}
		final PlayHotkeyAction[] all = PlayHotkeyAction.values();
		final PlayHotkeyAction current = getPlayHotkeys().getAction(digit);
		int idx = 0;
		for (int i = 0; i < all.length; i++) {
			if (all[i] == current) {
				idx = i;
				break;
			}
		}
		final int nextIdx = Math.floorMod(idx + (delta > 0 ? 1 : -1), all.length);
		return setHotkeyAction(digit, all[nextIdx]);
	}

	public boolean setHotkeyAction(int digit, PlayHotkeyAction action) {
		if (digit < 0 || digit >= PlayHotkeyConfig.SLOT_COUNT) {
			return false;
		}
		final PlayHotkeyAction effective = action != null ? action : PlayHotkeyAction.NONE;
		getPlayHotkeys().setAction(digit, effective);
		dirty = true;
		return persistPlayerConfig(MenuI18n.tf("hotkey.status.slotMapped", digit, effective.label()));
	}

	public boolean resetHotkeysToDefaults() {
		getPlayHotkeys().resetToDefaults();
		dirty = true;
		return persistPlayerConfig(MenuI18n.t("hotkey.status.resetDefaults"));
	}

	// ---- Floating Draggable Panel Geometry -----------------------------------------------------

	public float getPanelX() {
		return panelX;
	}

	public float getPanelY() {
		return panelY;
	}

	public float getPanelWidth() {
		return panelWidth;
	}

	public float getPanelHeight() {
		return panelHeight;
	}

	public float getPanelScale() {
		loadLayoutFromProfileIfNeeded();
		return panelScale;
	}

	public boolean hasUserPosition() {
		loadLayoutFromProfileIfNeeded();
		return hasUserPosition;
	}

	public boolean hasUserSize() {
		loadLayoutFromProfileIfNeeded();
		return hasUserSize;
	}

	public void setPanelScale(float scale) {
		loadLayoutFromProfileIfNeeded();
		panelScale = FloatingPanelLayout.clampUserScale(scale);
	}

	public void setPanelSize(float width, float height) {
		if (Float.isFinite(width) && width > 0f) {
			panelWidth = width;
		}
		if (Float.isFinite(height) && height > 0f) {
			panelHeight = height;
		}
	}

	public void setPanelPosition(float x, float y, float viewportWidth, float viewportHeight) {
		loadLayoutFromProfileIfNeeded();
		if (Float.isFinite(x)) {
			panelX = x;
		}
		if (Float.isFinite(y)) {
			panelY = y;
		}
		clampToViewport(viewportWidth, viewportHeight);
		preferredPanelX = panelX;
		preferredPanelY = panelY;
		hasUserPosition = true;
	}

	public void setUserPanelBounds(float x, float y, float width, float height,
			float viewportWidth, float viewportHeight) {
		loadLayoutFromProfileIfNeeded();
		panelWidth = FloatingPanelLayout.clampWidth(width, viewportWidth);
		panelHeight = FloatingPanelLayout.clampHeight(height, viewportHeight);
		panelX = FloatingPanelLayout.clampX(x, panelWidth, viewportWidth);
		panelY = FloatingPanelLayout.clampY(y, panelHeight, viewportHeight);
		preferredPanelX = panelX;
		preferredPanelY = panelY;
		preferredPanelWidth = panelWidth;
		preferredPanelHeight = panelHeight;
		hasUserPosition = true;
		hasUserSize = true;
	}

	/**
	 * Applies persisted or default geometry clamped to the current viewport WITHOUT overwriting
	 * stored preferred coordinates across temporary window shrinks ({@code 3840 -> 640 -> 3840}).
	 */
	public void applyViewportLayout(float viewportWidth, float viewportHeight,
			float defaultWidth, float defaultHeight) {
		loadLayoutFromProfileIfNeeded();
		final float targetW = hasUserSize ? preferredPanelWidth : defaultWidth;
		final float targetH = hasUserSize ? preferredPanelHeight : defaultHeight;
		panelWidth = FloatingPanelLayout.clampWidth(targetW, viewportWidth);
		panelHeight = FloatingPanelLayout.clampHeight(targetH, viewportHeight);
		panelX = hasUserPosition ? preferredPanelX : DEFAULT_PANEL_X;
		panelY = hasUserPosition ? preferredPanelY : DEFAULT_PANEL_Y;
		clampToViewport(viewportWidth, viewportHeight);
	}

	public void commitPanelLayout() {
		loadLayoutFromProfileIfNeeded();
		final PlayerConfig profile = main.getPlayerConfig();
		if (profile == null) {
			return;
		}
		final FloatingPanelLayout.FloatingPanelPrefs prefs = profile.getHotkeyPanelLayout();
		prefs.setX(preferredPanelX);
		prefs.setY(preferredPanelY);
		prefs.setWidth(preferredPanelWidth);
		prefs.setHeight(preferredPanelHeight);
		prefs.setScale(panelScale);
		prefs.setHasPosition(hasUserPosition);
		prefs.setHasSize(hasUserSize);
		prefs.validate();
		persistProfileLayoutSilently(profile);
	}

	public void resetPanelLayout(float viewportWidth, float viewportHeight) {
		panelX = DEFAULT_PANEL_X;
		panelY = DEFAULT_PANEL_Y;
		panelWidth = DEFAULT_PANEL_WIDTH;
		panelHeight = DEFAULT_PANEL_HEIGHT;
		panelScale = FloatingPanelLayout.DEFAULT_USER_SCALE;
		preferredPanelX = DEFAULT_PANEL_X;
		preferredPanelY = DEFAULT_PANEL_Y;
		preferredPanelWidth = DEFAULT_PANEL_WIDTH;
		preferredPanelHeight = DEFAULT_PANEL_HEIGHT;
		hasUserPosition = false;
		hasUserSize = false;
		final float defaultH = viewportHeight >= 600f ? 520f : DEFAULT_PANEL_HEIGHT;
		applyViewportLayout(viewportWidth, viewportHeight, DEFAULT_PANEL_WIDTH, defaultH);
		final PlayerConfig profile = main.getPlayerConfig();
		if (profile != null) {
			loadedLayoutProfile = profile;
			profile.getHotkeyPanelLayout().reset();
			persistProfileLayoutSilently(profile);
		}
		setStatus(MenuI18n.t("floating.status.layoutReset"), false);
		dirty = true;
	}

	public void clampToViewport(float viewportWidth, float viewportHeight) {
		if (Float.isFinite(viewportWidth) && viewportWidth > 0f) {
			final float maxX = Math.max(0f, viewportWidth - panelWidth);
			panelX = Math.max(0f, Math.min(maxX, panelX));
		}
		if (Float.isFinite(viewportHeight) && viewportHeight > 0f) {
			final float maxY = Math.max(0f, viewportHeight - panelHeight);
			panelY = Math.max(0f, Math.min(maxY, panelY));
		}
	}

	public void dragBy(float dx, float dy, float viewportWidth, float viewportHeight) {
		if (Float.isFinite(dx)) {
			panelX += dx;
		}
		if (Float.isFinite(dy)) {
			panelY += dy;
		}
		clampToViewport(viewportWidth, viewportHeight);
		preferredPanelX = panelX;
		preferredPanelY = panelY;
		hasUserPosition = true;
	}

	private void loadLayoutFromProfileIfNeeded() {
		final PlayerConfig profile = main.getPlayerConfig();
		if (profile == null || profile == loadedLayoutProfile) {
			return;
		}
		loadedLayoutProfile = profile;
		final FloatingPanelLayout.FloatingPanelPrefs prefs = profile.getHotkeyPanelLayout();
		prefs.validate();
		panelScale = prefs.getScale();
		hasUserPosition = prefs.isHasPosition();
		hasUserSize = prefs.isHasSize();
		preferredPanelX = hasUserPosition ? prefs.getX() : DEFAULT_PANEL_X;
		preferredPanelY = hasUserPosition ? prefs.getY() : DEFAULT_PANEL_Y;
		preferredPanelWidth = hasUserSize ? prefs.getWidth() : DEFAULT_PANEL_WIDTH;
		preferredPanelHeight = hasUserSize ? prefs.getHeight() : DEFAULT_PANEL_HEIGHT;
		panelX = preferredPanelX;
		panelY = preferredPanelY;
		panelWidth = preferredPanelWidth;
		panelHeight = preferredPanelHeight;
	}

	private void persistProfileLayoutSilently(PlayerConfig profile) {
		if (profile == null || PreviewGuard.blocks("player config write")) {
			return;
		}
		final Config config = main.getConfig();
		if (config != null && config.getPlayerpath() != null) {
			PlayerConfig.writeWithResult(config.getPlayerpath(), profile);
		}
	}

	// ---- Internal Helpers ----------------------------------------------------------------------

	private Object resolvePlayKey(PlaySettingKey key) {
		if (main.getPlayerConfig() == null) {
			return key.defaultValue();
		}
		final SettingsResolver resolver = main.createSettingsResolver();
		return resolver.resolve(key, getActiveMode(), getActiveSkinPath()).effectiveValue();
	}

	private boolean writePlayKey(PlaySettingKey key, Object value, String successMessage) {
		final PlayerConfig player = main.getPlayerConfig();
		if (player == null) {
			setStatus(MenuI18n.t("common.playerNotReady"), true);
			dirty = true;
			return false;
		}
		final Mode mode = getActiveMode();
		final String skinPath = getActiveSkinPath();
		final SettingsResolver resolver = main.createSettingsResolver();
		final ResolvedSetting<Object> resolved = resolver.resolve(key, mode, skinPath);
		SettingTier target = resolved.saveTarget();
		if (target == SettingTier.SKIN && player.getHierarchicalSettings().activeSkin(mode, skinPath) == null) {
			target = SettingTier.MODE;
		}
		resolver.adjust(key, value, target, mode, skinPath);
		if (main.getCurrentState() instanceof BMSPlayer play) {
			play.applyLivePlaySettingFromMenu(key);
		}
		dirty = true;
		if (target.isPersistent()) {
			return persistPlayerConfig(successMessage);
		}
		setStatus(MenuI18n.tf("hotkey.status.sessionSuffix", successMessage), false);
		return true;
	}

	private String detectConflictBadge(int digit) {
		final int keycode = Input.Keys.NUM_0 + digit;
		final BMSPlayerInputProcessor input = main.getInputProcessor();
		if (input != null && input.isActivePlayKey(keycode, false)) {
			return MenuI18n.t("hotkey.conflict.playKey");
		}
		final PlayerConfig player = main.getPlayerConfig();
		if (player != null) {
			final PlayModeConfig pmc = player.getPlayConfig(getActiveMode());
			if (pmc != null && pmc.getKeyboardConfig() != null) {
				final PlayModeConfig.KeyboardConfig kb = pmc.getKeyboardConfig();
				if (kb.getStart() == keycode || kb.getSelect() == keycode || kb.getFunction() == keycode) {
					return MenuI18n.t("hotkey.conflict.controlKey");
				}
				final int[] keys = kb.getKeyAssign();
				if (keys != null) {
					for (int k : keys) {
						if (k == keycode) {
							return MenuI18n.t("hotkey.conflict.playKey");
						}
					}
				}
			}
		}
		if (digit >= 1 && digit <= 4) {
			if (input != null && input.isReplaySpeedKeysActive()) {
				return MenuI18n.t("hotkey.conflict.replaySpeed");
			}
			final PlayerResource resource = main.getPlayerResource();
			if (main.getCurrentState() instanceof BMSPlayer && resource != null && resource.getPlayMode() != null) {
				final BMSPlayerMode.Mode m = resource.getPlayMode().mode;
				if (m == BMSPlayerMode.Mode.AUTOPLAY || m == BMSPlayerMode.Mode.REPLAY) {
					return MenuI18n.t("hotkey.conflict.replaySpeed");
				}
			}
		}
		return "";
	}

	private boolean persistPlayerConfig(String successMessage) {
		final Config config = main.getConfig();
		final PlayerConfig player = main.getPlayerConfig();
		if (config == null || player == null) {
			setStatus(MenuI18n.t("common.playerNotReady"), true);
			return false;
		}
		if (PreviewGuard.blocks("player config write")) {
			setStatus(MenuI18n.tf("hotkey.status.previewSuffix", successMessage), false);
			return true;
		}
		final boolean saved = PlayerConfig.writeWithResult(config.getPlayerpath(), player);
		if (!saved) {
			setStatus(MenuI18n.t("hotkey.status.saveFailed"), true);
			return false;
		}
		setStatus(successMessage, false);
		return true;
	}

	private void setStatus(String message, boolean error) {
		this.statusMessage = message != null ? message : "";
		this.statusError = error;
	}

	private void clearStatus() {
		this.statusMessage = "";
		this.statusError = false;
	}

	private static float round2(float value) {
		return Math.round(value * 100f) / 100f;
	}

	private static float round3(float value) {
		return Math.round(value * 1000f) / 1000f;
	}
}
