package bms.player.beatoraja.menu;

/** When a changed setting takes effect. */
public enum ApplyTiming {
	/** Applied to the running play/select state right away. */
	IMMEDIATE,
	/** Stored now, used from the next play (or the next chart load). */
	NEXT_PLAY,
	/** Stored now, used after the game (or the active profile) is restarted. */
	RESTART
}
