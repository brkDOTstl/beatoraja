package bms.player.beatoraja.arena;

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
