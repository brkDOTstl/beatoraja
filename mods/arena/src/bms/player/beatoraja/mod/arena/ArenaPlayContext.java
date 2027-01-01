package bms.player.beatoraja.mod.arena;

import java.util.Objects;

/**
 * Immutable per-{@code BMSPlayer} attempt context captured at player creation.
 * <p>
 * Because {@code BMSPlayer.dispose()} invokes {@code clearPlaySessionOnce()} before {@code stopJudging()},
 * persistence isolation MUST read this immutable per-instance context rather than querying a mutable
 * global "currently in Arena" flag on {@code MainController}.
 */
public record ArenaPlayContext(
		boolean arenaActive,
		long matchId,
		int stageIndex,
		int attemptId,
		int localSeatIndex,
		String expectedChartKey,
		ArenaPlayPolicy policy) {

	public static final ArenaPlayContext NONE = new ArenaPlayContext(
			false, 0L, 0, 0, -1, "", ArenaPlayPolicy.NORMAL_PLAY);

	public ArenaPlayContext {
		policy = Objects.requireNonNull(policy, "policy");
		expectedChartKey = expectedChartKey == null ? "" : expectedChartKey;
	}

	public static ArenaPlayContext forArenaAttempt(
			long matchId,
			int stageIndex,
			int attemptId,
			int localSeatIndex,
			String expectedChartKey,
			ArenaPlayPolicy policy) {
		if (matchId <= 0L) {
			throw new IllegalArgumentException("matchId must be positive");
		}
		if (stageIndex <= 0) {
			throw new IllegalArgumentException("stageIndex must be positive");
		}
		if (attemptId <= 0) {
			throw new IllegalArgumentException("attemptId must be positive");
		}
		return new ArenaPlayContext(true, matchId, stageIndex, attemptId, localSeatIndex, expectedChartKey, policy);
	}

	public boolean matches(long matchId, int stageIndex, int attemptId) {
		return arenaActive
				&& this.matchId == matchId
				&& this.stageIndex == stageIndex
				&& this.attemptId == attemptId;
	}

	public boolean isolateLocalScoreDb() {
		return arenaActive && policy.isolateLocalScoreDb();
	}

	public boolean isolateKeyPressStats() {
		return arenaActive && policy.isolateKeyPressStats();
	}

	public boolean isolateReplayPersistence() {
		return arenaActive && policy.isolateReplayPersistence();
	}

	public boolean isolateConfigWriteback() {
		return arenaActive && policy.isolateConfigWriteback();
	}

	public boolean disableQuickRestart() {
		return arenaActive && policy.disableQuickRestart();
	}

	public boolean allowEligibleHumanIrUpload() {
		return !arenaActive || policy.allowEligibleHumanIrUpload();
	}
}
