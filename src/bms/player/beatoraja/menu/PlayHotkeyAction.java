package bms.player.beatoraja.menu;

/**
 * Configurable in-play digit hotkey actions ({@code 1-7 / 8-9 / 0}).
 */
public enum PlayHotkeyAction {
	NONE("无"),
	TOGGLE_LANECOVER("开关遮挡帘 (SUDDEN+)"),
	TOGGLE_LIFT("开关判定线抬高 (LIFT)"),
	TOGGLE_HIDDEN("开关底部隐藏 (HIDDEN)"),
	TOGGLE_AUTO_JUDGE_CALIBRATION("开关自动判定校准"),
	CYCLE_TRANSLUCENT_LANECOVER("切换半透明遮挡"),
	TOGGLE_NO_BLINK("开关 NO BLINK"),
	TOGGLE_PGREAT_FIX("开关 PGREAT FIX"),
	JUDGE_TIMING_MINUS("判定偏移 -1ms"),
	JUDGE_TIMING_PLUS("判定偏移 +1ms"),
	LIFT_DOWN("LIFT -10"),
	LIFT_UP("LIFT +10"),
	LANECOVER_DOWN("SUDDEN+ -10"),
	LANECOVER_UP("SUDDEN+ +10"),
	HIDDEN_DOWN("HIDDEN -10"),
	HIDDEN_UP("HIDDEN +10"),
	TOGGLE_HOTKEY_MENU("打开/关闭热键菜单");

	private final String label;

	PlayHotkeyAction(String label) {
		this.label = label;
	}

	public String label() {
		return label;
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
