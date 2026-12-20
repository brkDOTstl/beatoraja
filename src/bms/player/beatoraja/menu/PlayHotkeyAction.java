package bms.player.beatoraja.menu;

/**
 * Configurable in-play digit hotkey actions ({@code 1-7 / 8-9 / 0}).
 */
public enum PlayHotkeyAction {
	NONE("hotkey.action.none"),
	TOGGLE_LANECOVER("hotkey.action.toggleLanecover"),
	TOGGLE_LIFT("hotkey.action.toggleLift"),
	TOGGLE_HIDDEN("hotkey.action.toggleHidden"),
	TOGGLE_AUTO_JUDGE_CALIBRATION("hotkey.action.toggleAutoJudge"),
	CYCLE_TRANSLUCENT_LANECOVER("hotkey.action.cycleTranslucent"),
	TOGGLE_NO_BLINK("hotkey.action.toggleNoBlink"),
	TOGGLE_PGREAT_FIX("hotkey.action.togglePgreatFix"),
	JUDGE_TIMING_MINUS("hotkey.action.judgeMinus"),
	JUDGE_TIMING_PLUS("hotkey.action.judgePlus"),
	LIFT_DOWN("hotkey.action.liftDown"),
	LIFT_UP("hotkey.action.liftUp"),
	LANECOVER_DOWN("hotkey.action.lanecoverDown"),
	LANECOVER_UP("hotkey.action.lanecoverUp"),
	HIDDEN_DOWN("hotkey.action.hiddenDown"),
	HIDDEN_UP("hotkey.action.hiddenUp"),
	TOGGLE_HOTKEY_MENU("hotkey.action.toggleMenu"),
	ADJUST_LANE_POSITION("hotkey.action.lanePos"),
	ADJUST_LANE_SCALE("hotkey.action.laneScale"),
	ADJUST_JUDGE_POSITION("hotkey.action.judgePos"),
	ADJUST_NOTE_SIZE("hotkey.action.noteSize"),
	CYCLE_DARK("hotkey.action.cycleDark"),
	ADJUST_BOMB("hotkey.action.bomb"),
	ADJUST_BEAM("hotkey.action.beam");

	public boolean isAdjustment() {
		return switch (this) {
			case ADJUST_LANE_POSITION, ADJUST_LANE_SCALE, ADJUST_JUDGE_POSITION,
					ADJUST_NOTE_SIZE, CYCLE_DARK, ADJUST_BOMB, ADJUST_BEAM -> true;
			default -> false;
		};
	}

	private final String labelKey;

	PlayHotkeyAction(String labelKey) {
		this.labelKey = labelKey;
	}

	public String label() {
		return MenuI18n.t(labelKey);
	}

	public static PlayHotkeyAction parse(String name, PlayHotkeyAction fallback) {
		if (name != null) {
			final String trimmed = name.trim();
			for (PlayHotkeyAction action : values()) {
				if (action.name().equalsIgnoreCase(trimmed)) {
					return action;
				}
			}
		}
		return fallback;
	}
}
