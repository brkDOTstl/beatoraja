package bms.player.beatoraja.menu;

/**
 * Lightweight on-screen performance monitor modes rendered by {@link bms.player.beatoraja.MainController}
 * with zero per-frame heap allocations.
 */
public enum PerformanceHudMode {
	OFF("perf.hud.off"),
	FPS("perf.hud.fps"),
	DETAILED("perf.hud.detailed");

	private static final PerformanceHudMode[] VALUES = values();

	private final String labelKey;

	PerformanceHudMode(String labelKey) {
		this.labelKey = labelKey;
	}

	public String label() {
		return MenuI18n.t(labelKey);
	}

	public boolean isVisible() {
		return this != OFF;
	}

	public PerformanceHudMode next() {
		return VALUES[(ordinal() + 1) % VALUES.length];
	}

	public PerformanceHudMode previous() {
		return VALUES[(ordinal() - 1 + VALUES.length) % VALUES.length];
	}
}
