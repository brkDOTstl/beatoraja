package bms.player.beatoraja.mod.arena;

/**
 * Explicit persistence and upload isolation policy for an Arena play attempt.
 * <p>
 * Per owner decision (#general #1238) and T1062/T1069 review constraints:
 * <ul>
 *   <li>Local single-player databases ({@code score.db}, alternate-rule DB, {@code KeyPressStats}),
 *       replays, and persistent player configuration remain strictly isolated during Arena play.</li>
 *   <li>The local human player's own eligible single-song play may still be uploaded to configured
 *       IR services (score/BP/clear), strictly subject to normal {@code PlayProvenance} and
 *       {@code IRStatus} eligibility checks. Bot and remote opponent results never touch IR or local DB.</li>
 * </ul>
 */
public record ArenaPlayPolicy(
		boolean isolateLocalScoreDb,
		boolean isolateKeyPressStats,
		boolean isolateReplayPersistence,
		boolean isolateConfigWriteback,
		boolean disableQuickRestart,
		boolean allowEligibleHumanIrUpload) {

	/**
	 * Default Phase 7I Arena policy (#general #1238 / #delivery #1433):
	 * local DB, key stats, replays, config writeback, and quick-restart are isolated;
	 * eligible human single-song IR upload is allowed.
	 */
	public static final ArenaPlayPolicy ARENA_DEFAULT = new ArenaPlayPolicy(
			true, true, true, true, true, true);

	/**
	 * Fully isolated policy (including IR upload suppression), useful for offline dry-run tests.
	 */
	public static final ArenaPlayPolicy STRICT_NO_IR = new ArenaPlayPolicy(
			true, true, true, true, true, false);

	/**
	 * Normal non-Arena single-player policy (no Arena restrictions).
	 */
	public static final ArenaPlayPolicy NORMAL_PLAY = new ArenaPlayPolicy(
			false, false, false, false, false, true);
}
