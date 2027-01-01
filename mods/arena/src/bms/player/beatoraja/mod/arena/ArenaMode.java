package bms.player.beatoraja.mod.arena;

/**
 * Supported Arena match rulesets matching the Rice IR {@code ArenaRoomDO} wire contract.
 */
public enum ArenaMode {
	SCORE_4P("4P_SCORE", 4, 4),
	SURVIVAL_4P("4P_SURVIVAL", 4, 4),
	BPL_1V1("BPL_1V1", 2, 2);

	private final String wireName;
	private final int maxPlayers;
	private final int defaultTracks;

	ArenaMode(String wireName, int maxPlayers, int defaultTracks) {
		this.wireName = wireName;
		this.maxPlayers = maxPlayers;
		this.defaultTracks = defaultTracks;
	}

	public String wireName() {
		return wireName;
	}

	public int maxPlayers() {
		return maxPlayers;
	}

	public int defaultTracks() {
		return defaultTracks;
	}

	public static ArenaMode fromWireName(String raw) {
		if (raw != null) {
			for (ArenaMode mode : values()) {
				if (mode.wireName.equalsIgnoreCase(raw.trim())) {
					return mode;
				}
			}
		}
		return SCORE_4P;
	}
}
