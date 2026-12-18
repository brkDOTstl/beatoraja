package bms.player.beatoraja.menu;

import java.util.Arrays;

/**
 * JSON-serializable per-player configuration for in-play digit hotkeys {@code 0..9}.
 *
 * <p>Default mapping:
 * {@code 1=TOGGLE_LANECOVER}, {@code 2=TOGGLE_LIFT}, {@code 3=TOGGLE_HIDDEN},
 * {@code 4=TOGGLE_AUTO_JUDGE_CALIBRATION}, {@code 5=CYCLE_TRANSLUCENT_LANECOVER},
 * {@code 6=TOGGLE_NO_BLINK}, {@code 7=TOGGLE_PGREAT_FIX},
 * {@code 8=JUDGE_TIMING_MINUS}, {@code 9=JUDGE_TIMING_PLUS}, {@code 0=TOGGLE_HOTKEY_MENU}.
 */
public final class PlayHotkeyConfig {

	public static final int SLOT_COUNT = 10;

	private static final PlayHotkeyAction[] DEFAULT_ACTIONS = {
			PlayHotkeyAction.TOGGLE_HOTKEY_MENU,            // 0
			PlayHotkeyAction.TOGGLE_LANECOVER,              // 1
			PlayHotkeyAction.TOGGLE_LIFT,                   // 2
			PlayHotkeyAction.TOGGLE_HIDDEN,                 // 3
			PlayHotkeyAction.TOGGLE_AUTO_JUDGE_CALIBRATION, // 4
			PlayHotkeyAction.CYCLE_TRANSLUCENT_LANECOVER,   // 5
			PlayHotkeyAction.TOGGLE_NO_BLINK,               // 6
			PlayHotkeyAction.TOGGLE_PGREAT_FIX,             // 7
			PlayHotkeyAction.JUDGE_TIMING_MINUS,            // 8
			PlayHotkeyAction.JUDGE_TIMING_PLUS              // 9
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
