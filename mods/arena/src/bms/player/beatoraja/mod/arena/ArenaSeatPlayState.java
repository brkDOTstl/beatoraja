package bms.player.beatoraja.mod.arena;

import java.util.Locale;

/**
 * Explicit per-seat playback/loading state aligned with Rice IR {@code ArenaRoomDO} (#delivery #1438/#1439).
 * Prevents a client still loading or failed to load from ever being mislabeled as {@link #PLAYING}.
 */
public enum ArenaSeatPlayState {
	IDLE,
	READY,
	LOADING,
	LOADED,
	PLAYING,
	FINISHED,
	FORFEITED,
	LOAD_FAILED,
	DISCONNECTED;

	/**
	 * Terminal per-stage states that cannot be overwritten back to {@link #PLAYING} by late
	 * progress packets; only an authoritative stage transition or rematch resets them.
	 */
	public boolean isTerminalForStage() {
		return this == FINISHED || this == FORFEITED || this == LOAD_FAILED;
	}

	public static ArenaSeatPlayState fromWireName(String raw) {
		if (raw == null || raw.isBlank()) {
			return IDLE;
		}
		final String upper = raw.trim().toUpperCase(Locale.ROOT);
		for (ArenaSeatPlayState st : values()) {
			if (st.name().equals(upper)) {
				return st;
			}
		}
		return IDLE;
	}
}
