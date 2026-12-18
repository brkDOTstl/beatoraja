package bms.player.beatoraja.menu;

import java.util.Arrays;

/**
 * JSON-serializable per-player configuration for in-play digit hotkeys {@code 0..9}.
 *
 * <p>Changing defaults never overwrites an explicitly stored action.
 */
public final class PlayHotkeyConfig {
	public static final int SLOT_COUNT = 10;

	private static final PlayHotkeyAction[] DEFAULT_ACTIONS = {
			PlayHotkeyAction.TOGGLE_AUTO_JUDGE_CALIBRATION, // 0
			PlayHotkeyAction.ADJUST_LANE_POSITION, // 1
			PlayHotkeyAction.ADJUST_LANE_SCALE, // 2
			PlayHotkeyAction.ADJUST_JUDGE_POSITION, // 3
			PlayHotkeyAction.ADJUST_NOTE_SIZE, // 4
			PlayHotkeyAction.CYCLE_DARK, // 5
			PlayHotkeyAction.ADJUST_BOMB, // 6
			PlayHotkeyAction.ADJUST_BEAM, // 7
			PlayHotkeyAction.JUDGE_TIMING_MINUS, // 8
			PlayHotkeyAction.JUDGE_TIMING_PLUS // 9
	};

	private boolean enabled = true;
	private String[] actions = defaultActionNames();

	public PlayHotkeyConfig() {
	}

	private static String[] defaultActionNames() {
		final String[] out = new String[SLOT_COUNT];
		for (int i = 0; i < SLOT_COUNT; i++) {
			out[i] = DEFAULT_ACTIONS[i].name();
		}
		return out;
	}

	public boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public PlayHotkeyAction getAction(int digit) {
		if (digit < 0 || digit >= SLOT_COUNT) {
			return PlayHotkeyAction.NONE;
		}
		ensureActionsArray();
		return PlayHotkeyAction.parse(actions[digit], DEFAULT_ACTIONS[digit]);
	}

	public void setAction(int digit, PlayHotkeyAction action) {
		if (digit < 0 || digit >= SLOT_COUNT) {
			return;
		}
		ensureActionsArray();
		actions[digit] = (action != null ? action : PlayHotkeyAction.NONE).name();
	}

	public void resetToDefaults() {
		enabled = true;
		actions = defaultActionNames();
	}

	public void validate() {
		ensureActionsArray();
		for (int i = 0; i < SLOT_COUNT; i++) {
			actions[i] = PlayHotkeyAction.parse(actions[i], DEFAULT_ACTIONS[i]).name();
		}
	}

	public PlayHotkeyConfig copy() {
		final PlayHotkeyConfig copy = new PlayHotkeyConfig();
		copy.enabled = this.enabled;
		ensureActionsArray();
		copy.actions = Arrays.copyOf(this.actions, SLOT_COUNT);
		return copy;
	}

	private void ensureActionsArray() {
		if (actions == null || actions.length != SLOT_COUNT) {
			final String[] resized = defaultActionNames();
			if (actions != null) {
				final int limit = Math.min(actions.length, SLOT_COUNT);
				for (int i = 0; i < limit; i++) {
					if (actions[i] != null) {
						resized[i] = actions[i];
					}
				}
			}
			actions = resized;
		}
	}
}
