package bms.player.beatoraja.mod;

/**
 * Immutable per-play / per-result isolation policy captured at {@code BMSPlayer} construction
 * and carried cleanly into {@code MusicResult} and {@code dispose()} / {@code stopJudging()}.
 * <p>
 * Capturing this record immutably on each play instance ensures that teardown order
 * ({@code clearPlaySessionOnce()} before {@code stopJudging()}) or mid-song mod disable/exit
 * can never leak isolated plays into local score DBs, key-press statistics, replays, or persistent
 * player configuration.
 */
public record ModPlayIsolationPolicy(
		boolean active,
		String ownerModId,
		String attemptKey,
		String expectedChartKey,
		boolean localHumanSeated,
		boolean isolateLocalScoreDb,
		boolean isolateKeyPressStats,
		boolean isolateReplayPersistence,
		boolean isolateConfigWriteback,
		boolean disableQuickRestart,
		boolean allowEligibleHumanIrUpload,
		boolean suppressPlaySkinScoreGraph) {

	/** Default normal single-player policy (zero isolation restrictions). */
	public static final ModPlayIsolationPolicy NONE = new ModPlayIsolationPolicy(
			false, "", "", "", true, false, false, false, false, false, true, false);

	public ModPlayIsolationPolicy {
		ownerModId = ownerModId == null ? "" : ownerModId;
		attemptKey = attemptKey == null ? "" : attemptKey;
		expectedChartKey = expectedChartKey == null ? "" : expectedChartKey;
	}

	/**
	 * Standard isolated mod-session policy (seated local human).
	 */
	public static ModPlayIsolationPolicy isolated(
			String ownerModId,
			String attemptKey,
			String expectedChartKey,
			boolean allowEligibleHumanIrUpload,
			boolean suppressPlaySkinScoreGraph) {
		return isolated(ownerModId, attemptKey, expectedChartKey, true, allowEligibleHumanIrUpload, suppressPlaySkinScoreGraph);
	}

	/**
	 * Isolated mod-session policy with explicit seated-human confirmation.
	 * Unknown identity or unseated spectators ({@code localHumanSeated == false}) are always denied
	 * single-song IR upload by default.
	 */
	public static ModPlayIsolationPolicy isolated(
			String ownerModId,
			String attemptKey,
			String expectedChartKey,
			boolean localHumanSeated,
			boolean allowEligibleHumanIrUpload,
			boolean suppressPlaySkinScoreGraph) {
		return new ModPlayIsolationPolicy(
				true,
				ownerModId,
				attemptKey,
				expectedChartKey,
				localHumanSeated,
				true,
				true,
				true,
				true,
				true,
				localHumanSeated && allowEligibleHumanIrUpload,
				suppressPlaySkinScoreGraph);
	}

	public boolean isolatesLocalScoreDb() {
		return active && isolateLocalScoreDb;
	}

	public boolean isolatesKeyPressStats() {
		return active && isolateKeyPressStats;
	}

	public boolean isolatesReplayPersistence() {
		return active && isolateReplayPersistence;
	}

	public boolean isolatesConfigWriteback() {
		return active && isolateConfigWriteback;
	}

	public boolean disablesQuickRestart() {
		return active && disableQuickRestart;
	}

	public boolean allowsEligibleHumanIrUpload() {
		return !active || (localHumanSeated && allowEligibleHumanIrUpload);
	}

	public boolean suppressesPlaySkinScoreGraph() {
		return active && suppressPlaySkinScoreGraph;
	}

	/**
	 * Verifies 3-way chart identity agreement between the frozen {@link #expectedChartKey()},
	 * the loaded {@code BMSModel} hash, and the {@code ScoreData} hash.
	 */
	public boolean matchesExpectedChart(String modelSha256, String modelMd5, String scoreSha256) {
		return matchesChartKey(expectedChartKey, modelSha256, modelMd5, scoreSha256);
	}

	public static boolean matchesChartKey(String expectedKey, String modelSha256, String modelMd5, String scoreSha256) {
		final String exp = expectedKey == null ? "" : expectedKey.trim();
		final String mSha = modelSha256 == null ? "" : modelSha256.trim();
		final String mMd5 = modelMd5 == null ? "" : modelMd5.trim();
		final String sSha = scoreSha256 == null ? "" : scoreSha256.trim();
		if (exp.isEmpty() || mSha.isEmpty() || sSha.isEmpty()) {
			return false;
		}
		if (!mSha.equalsIgnoreCase(sSha)) {
			return false;
		}
		final String lower = exp.toLowerCase(java.util.Locale.ROOT);
		if (lower.startsWith("sha256:")) {
			final String hex = exp.substring("sha256:".length()).trim();
			return !hex.isEmpty() && hex.equalsIgnoreCase(mSha);
		}
		if (lower.startsWith("md5:")) {
			final String hex = exp.substring("md5:".length()).trim();
			return !hex.isEmpty() && !mMd5.isEmpty() && hex.equalsIgnoreCase(mMd5);
		}
		return exp.equalsIgnoreCase(mSha);
	}
}
