package bms.player.beatoraja.mod.arena;

/**
 * Authoritative Arena session lifecycle phases shared between local matches and Rice IR online rooms.
 */
public enum ArenaPhase {
	IDLE("IDLE"),
	HUB("HUB"),
	LOBBY("LOBBY"),
	PICK("PICKING"),
	WAIT("TITLE_WAIT"),
	LOADING("LOADING"),
	PLAY("PLAYING"),
	RESULT("RESULT"),
	FINAL("FINISHED");

	private final String wireName;

	ArenaPhase(String wireName) {
		this.wireName = wireName;
	}

	public String wireName() {
		return wireName;
	}

	public static ArenaPhase fromWireName(String raw) {
		if (raw == null) {
			return IDLE;
		}
		final String trimmed = raw.trim().toUpperCase(java.util.Locale.ROOT);
		for (ArenaPhase phase : values()) {
			if (phase.wireName.equals(trimmed) || phase.name().equals(trimmed)) {
				return phase;
			}
		}
		return IDLE;
	}
}
