package bms.player.beatoraja.menu;

/**
 * Lightweight on-screen performance monitor modes rendered by {@link bms.player.beatoraja.MainController}
 * with zero per-frame heap allocations.
 */
public enum PerformanceHudMode {
	OFF("关闭"),
	FPS("FPS"),
	DETAILED("详细 (FPS / 帧耗时 / 堆内存)");

	private static final PerformanceHudMode[] VALUES = values();

	private final String label;

	PerformanceHudMode(String label) {
		this.label = label;
	}

	public String label() {
		return label;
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
