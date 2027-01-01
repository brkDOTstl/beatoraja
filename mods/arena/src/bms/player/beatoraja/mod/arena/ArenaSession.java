package bms.player.beatoraja.mod.arena;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Authoritative client-side Arena session state machine owned by {@code MainController}
 * (surviving {@code MainController.changeState()} transitions that clear {@code InGameMenuState}).
 * <p>
 * Enforces all T1062 / #delivery #1420–#1439 invariants:
 * <ul>
 *   <li>Every match, stage, and load attempt carries monotonic {@code (matchId, stageIndex, attemptId)}
 *       and online snapshots carry monotonic {@code roomRevision}. Stale callbacks never mutate active state.</li>
 *   <li>{@code WAIT -> LOADING} and {@code LOADING -> PLAY} are strictly idempotent (ready/deadline races
 *       trigger at most 1 load and 1 play).</li>
 *   <li>Each stage settles at most once ({@code settledStages}); late finish events from prior stages
 *       or duplicate finish events for the current stage are ignored.</li>
 *   <li>{@code RESULT -> WAIT / FINAL} advances at most once under continue/deadline permutations.</li>
 *   <li>{@code leave()} invalidates identity FIRST so any late load/deadline/finish callbacks are dropped,
 *       then invokes the restore hook exactly once.</li>
 *   <li>Opponent blind picks remain hidden until all seats have locked.</li>
 * </ul>
 */
public final class ArenaSession {

	public static final long READY_WAIT_MS = 10_000L;
	public static final long RESULT_AUTO_ADVANCE_MS = 10_000L;
	public static final int UNSEATED = -1;

	public interface Hooks {
		void onRequestChartLoad(long matchId, int stageIndex, int attemptId, ArenaModels.ArenaStageTrack track);
		void onStartPlay(long matchId, int stageIndex, int attemptId, ArenaModels.ArenaStageTrack track, ArenaPlayContext playContext);
		void onAdvanceScreen(ArenaPhase newPhase, long matchId, int stageIndex);
		void onRestorePreArenaState();
		void onRecoveryNotice(String message);

		Hooks NOOP = new Hooks() {
			@Override public void onRequestChartLoad(long matchId, int stageIndex, int attemptId, ArenaModels.ArenaStageTrack track) {}
			@Override public void onStartPlay(long matchId, int stageIndex, int attemptId, ArenaModels.ArenaStageTrack track, ArenaPlayContext playContext) {}
			@Override public void onAdvanceScreen(ArenaPhase newPhase, long matchId, int stageIndex) {}
			@Override public void onRestorePreArenaState() {}
			@Override public void onRecoveryNotice(String message) {}
		};
	}

	private final LongSupplier monoClockMs;
	private final Hooks hooks;

	private boolean active;
	private boolean online;
	private String roomCode = "";
	private String roomName = "";
	private ArenaMode mode = ArenaMode.SCORE_4P;
	private String diffRange = "";
	private ArenaPhase phase = ArenaPhase.IDLE;
	private ArenaPlayPolicy playPolicy = ArenaPlayPolicy.ARENA_DEFAULT;

	private long roomRevision;
	private long matchId;
	private String wireMatchId = "";
	private String wireStageId = "";
	private int stageIndex;
	private int totalStages = 4;
	private int attemptId;
	private int localSeatIndex = UNSEATED;
	private long deadlineMonoMs;
	private long startAtMonoMs;

	private final List<ArenaModels.ArenaSeat> seats = new ArrayList<>();
	private ArenaCandidatePool rawLocalPool = ArenaCandidatePool.empty();
	private ArenaCandidatePool candidatePool = ArenaCandidatePool.empty();
	private boolean onlineIntersectionKnown;
	private int onlineCommonChartCount = -1;
	private long onlineCommonRevision;
	private final Map<Integer, ArenaModels.ArenaCandidate> sealedPicks = new HashMap<>();
	private ArenaModels.ArenaCandidate localSelectedCandidate;
	private boolean emptyPoolHint;
	private final List<ArenaModels.ArenaStageTrack> revealedTracks = new ArrayList<>();
	private final List<ArenaMatchRules.StageSettlement> stageResults = new ArrayList<>();
	private final Set<Integer> settledStages = new HashSet<>();
	private final Set<Integer> abandonedSeats = new HashSet<>();

	private String statusBanner = "";
	private boolean recoveryNotice;
	private boolean localChartLoaded;
	private boolean localLoadRequestedForAttempt;
	private boolean localStageFailedForAttempt;
	private boolean pendingOnlinePlayStart;
	private boolean stagePlayLaunched;

	public ArenaSession() {
		this(() -> System.nanoTime() / 1_000_000L, Hooks.NOOP);
	}

	public ArenaSession(LongSupplier monoClockMs, Hooks hooks) {
		this.monoClockMs = Objects.requireNonNull(monoClockMs, "monoClockMs");
		this.hooks = hooks == null ? Hooks.NOOP : hooks;
	}

	public synchronized void enterHub() {
		invalidateIdentityAndClearMatch();
		this.active = true;
		this.online = false;
		this.phase = ArenaPhase.HUB;
		this.statusBanner = "";
		this.recoveryNotice = false;
	}

	public synchronized long openLocalMatch(
			String roomName,
			ArenaMode mode,
			String diffRange,
			List<ArenaModels.ArenaSeat> initialSeats,
			ArenaCandidatePool pool,
			ArenaPlayPolicy policy) {
		Objects.requireNonNull(mode, "mode");
		Objects.requireNonNull(initialSeats, "initialSeats");
		this.active = true;
		this.online = false;
		this.roomCode = "LOCAL";
		this.roomName = roomName == null || roomName.isBlank() ? "LOCAL ARENA" : roomName.trim();
		this.mode = mode;
		this.diffRange = diffRange == null ? "" : diffRange.trim();
		this.playPolicy = policy == null ? ArenaPlayPolicy.ARENA_DEFAULT : policy;
		this.rawLocalPool = pool == null ? ArenaCandidatePool.empty() : pool;
		this.candidatePool = this.rawLocalPool;
		this.onlineIntersectionKnown = true;
		this.onlineCommonChartCount = this.candidatePool.size();
		this.onlineCommonRevision = 0L;
		this.totalStages = mode.defaultTracks();
		this.matchId = Math.max(1L, this.matchId + 1L);
		this.roomRevision++;
		this.stageIndex = 0;
		this.attemptId = 0;
		this.localSeatIndex = findLocalSeatIndex(initialSeats);
		this.seats.clear();
		this.seats.addAll(initialSeats);
		this.sealedPicks.clear();
		this.localSelectedCandidate = this.candidatePool.isEmpty() ? null : this.candidatePool.candidates().get(0);
		this.emptyPoolHint = this.candidatePool.isEmpty();
		this.revealedTracks.clear();
		this.stageResults.clear();
		this.settledStages.clear();
		this.abandonedSeats.clear();
		this.recoveryNotice = false;
		this.statusBanner = "";
		this.deadlineMonoMs = 0L;
		this.startAtMonoMs = 0L;
		this.phase = ArenaPhase.LOBBY;
		return this.matchId;
	}

	/**
	 * Direct deterministic entry point for black-box trace and unit verification (e.g. T1062 traces).
	 */
	public synchronized void resetForTrace(
			ArenaPhase startingPhase,
			long matchId,
			int stageIndex,
			int attemptId,
			List<ArenaModels.ArenaSeat> initialSeats,
			List<ArenaModels.ArenaStageTrack> tracks,
			List<ArenaMatchRules.StageSettlement> priorSettlements,
			ArenaCandidatePool pool) {
		this.active = true;
		this.online = false;
		this.roomCode = "TRACE";
		this.roomName = "TRACE";
		this.mode = ArenaMode.SCORE_4P;
		this.playPolicy = ArenaPlayPolicy.ARENA_DEFAULT;
		this.matchId = matchId;
		this.stageIndex = stageIndex;
		this.totalStages = Math.max(1, tracks == null || tracks.isEmpty() ? 4 : tracks.size());
		this.attemptId = attemptId;
		this.roomRevision++;
		this.seats.clear();
		this.seats.addAll(initialSeats);
		this.localSeatIndex = findLocalSeatIndex(initialSeats);
		this.rawLocalPool = pool == null ? ArenaCandidatePool.empty() : pool;
		this.candidatePool = this.rawLocalPool;
		this.onlineIntersectionKnown = true;
		this.onlineCommonChartCount = this.candidatePool.size();
		this.onlineCommonRevision = 0L;
		this.localSelectedCandidate = this.candidatePool.isEmpty() ? null : this.candidatePool.candidates().get(0);
		this.emptyPoolHint = false;
		this.sealedPicks.clear();
		this.revealedTracks.clear();
		if (tracks != null) {
			this.revealedTracks.addAll(tracks);
		}
		this.stageResults.clear();
		this.settledStages.clear();
		this.abandonedSeats.clear();
		for (ArenaModels.ArenaSeat s : this.seats) {
			if (s.abandonedMatch()) {
				this.abandonedSeats.add(s.seatIndex());
			}
		}
		if (priorSettlements != null) {
			for (ArenaMatchRules.StageSettlement st : priorSettlements) {
				this.stageResults.add(st);
				this.settledStages.add(st.stageIndex());
			}
			recomputeSeatTotals();
		}
		this.recoveryNotice = false;
		this.statusBanner = "";
		this.phase = startingPhase;
		this.deadlineMonoMs = (startingPhase == ArenaPhase.WAIT || startingPhase == ArenaPhase.RESULT)
				? (monoClockMs.getAsLong() + READY_WAIT_MS)
				: 0L;
	}

	/**
	 * Replaces the raw local candidate library.
	 * In local mode, the pickable pool updates immediately; in online mode, the pickable pool
	 * stays gated until explicit {@code commonHashes} are received for the active room.
	 */
	public synchronized void setCandidatePool(ArenaCandidatePool pool) {
		this.rawLocalPool = pool == null ? ArenaCandidatePool.empty() : pool;
		if (!this.online) {
			applyActivePickPool(this.rawLocalPool, true, this.rawLocalPool.size());
			this.roomRevision++;
		} else {
			this.onlineIntersectionKnown = false;
			applyActivePickPool(ArenaCandidatePool.empty(), false, this.onlineCommonChartCount);
		}
	}

	/**
	 * Applies an explicit online common-chart hash list against {@link #rawLocalPool} (never
	 * intersecting incrementally on top of a prior narrowed subset), guarding against late
	 * responses from an old room or stale {@code roomRevision}.
	 * Passing an empty list explicitly marks the intersection as known-empty and blocks locking.
	 */
	public synchronized boolean applyOnlineCommonHashes(
			String expectedRoomCode,
			long expectedRevision,
			List<String> commonHashes) {
		if (!active || !online) {
			return false;
		}
		if (expectedRoomCode != null && !expectedRoomCode.isBlank()
				&& !this.roomCode.equalsIgnoreCase(expectedRoomCode.trim())) {
			return false;
		}
		if (expectedRevision > 0 && expectedRevision < this.onlineCommonRevision) {
			return false;
		}
		if (commonHashes == null) {
			if (expectedRevision > 0) {
				this.onlineCommonRevision = Math.max(this.onlineCommonRevision, expectedRevision);
			}
			this.onlineIntersectionKnown = false;
			applyActivePickPool(ArenaCandidatePool.empty(), false, -1);
			return true;
		}
		if (expectedRevision > 0) {
			this.onlineCommonRevision = Math.max(this.onlineCommonRevision, expectedRevision);
		}
		final ArenaCandidatePool narrowed = this.rawLocalPool.intersectBySha256(commonHashes);
		this.onlineIntersectionKnown = true;
		this.onlineCommonChartCount = commonHashes.size();
		applyActivePickPool(narrowed, true, commonHashes.size());
		return true;
	}

	private void applyActivePickPool(ArenaCandidatePool effective, boolean intersectionKnown, int reportedCommonCount) {
		this.candidatePool = effective == null ? ArenaCandidatePool.empty() : effective;
		this.onlineCommonChartCount = reportedCommonCount;
		if (!intersectionKnown || this.candidatePool.isEmpty()) {
			this.localSelectedCandidate = null;
			this.emptyPoolHint = true;
			if (this.online) {
				this.statusBanner = intersectionKnown ? "NO_COMMON_CHARTS" : "COMMON_CHARTS_UNKNOWN";
			}
		} else {
			this.emptyPoolHint = false;
			if ("NO_COMMON_CHARTS".equals(this.statusBanner) || "COMMON_CHARTS_UNKNOWN".equals(this.statusBanner)) {
				this.statusBanner = "";
			}
			if (this.localSelectedCandidate == null
					|| this.candidatePool.findByKey(this.localSelectedCandidate.identity().canonicalKey()) == null) {
				this.localSelectedCandidate = this.candidatePool.candidates().get(0);
			}
		}
	}

	public synchronized boolean beginPick(long expectedMatchId) {
		if (!active || matchId != expectedMatchId || phase != ArenaPhase.LOBBY) {
			return false;
		}
		this.phase = ArenaPhase.PICK;
		this.stageIndex = 1;
		this.attemptId = 1;
		this.sealedPicks.clear();
		this.revealedTracks.clear();
		this.emptyPoolHint = candidatePool.isEmpty();
		this.recoveryNotice = false;
		for (int i = 0; i < seats.size(); i++) {
			seats.set(i, seats.get(i).withPickLocked(false).withPlayState(ArenaSeatPlayState.IDLE));
		}
		this.roomRevision++;
		hooks.onAdvanceScreen(phase, matchId, stageIndex);
		return true;
	}

	public synchronized boolean selectLocalCandidate(ArenaModels.ArenaCandidate candidate) {
		if (!active || phase != ArenaPhase.PICK) {
			return false;
		}
		if (isLocalPickLocked()) {
			return false;
		}
		if (candidate == null || candidatePool.findByKey(candidate.identity().canonicalKey()) == null) {
			return false;
		}
		this.localSelectedCandidate = candidate;
		this.emptyPoolHint = false;
		return true;
	}

	public synchronized boolean lockLocalPick(long expectedMatchId) {
		if (!active || matchId != expectedMatchId || phase != ArenaPhase.PICK || localSeatIndex < 0) {
			return false;
		}
		if (online && !onlineIntersectionKnown) {
			this.emptyPoolHint = true;
			this.statusBanner = "COMMON_CHARTS_UNKNOWN";
			return false;
		}
		if (candidatePool.isEmpty() || localSelectedCandidate == null) {
			this.emptyPoolHint = true;
			this.statusBanner = online ? "NO_COMMON_CHARTS" : "NO_PLAYABLE_CHARTS";
			return false;
		}
		return submitSeatPick(expectedMatchId, localSeatIndex, localSelectedCandidate);
	}

	public synchronized boolean cancelLocalPick(long expectedMatchId) {
		if (!active || matchId != expectedMatchId || phase != ArenaPhase.PICK || localSeatIndex < 0) {
			return false;
		}
		if (!sealedPicks.containsKey(localSeatIndex)) {
			return false;
		}
		sealedPicks.remove(localSeatIndex);
		final int pos = findSeatPos(localSeatIndex);
		if (pos >= 0) {
			seats.set(pos, seats.get(pos).withPickLocked(false));
		}
		this.roomRevision++;
		return true;
	}

	/**
	 * Records one seat's sealed pick during {@link ArenaPhase#PICK}.
	 * Opponent picks are never exposed in {@link #snapshot()} until all seats lock.
	 */
	public synchronized boolean submitSeatPick(long expectedMatchId, int seatIndex, ArenaModels.ArenaCandidate candidate) {
		if (!active || matchId != expectedMatchId || phase != ArenaPhase.PICK) {
			return false;
		}
		final int pos = findSeatPos(seatIndex);
		if (pos < 0 || candidate == null) {
			return false;
		}
		if (candidatePool.isEmpty()) {
			this.emptyPoolHint = true;
			return false;
		}
		sealedPicks.put(seatIndex, candidate);
		seats.set(pos, seats.get(pos).withPickLocked(true));
		this.roomRevision++;

		if (sealedPicks.size() == seats.size()) {
			revealTracksAndEnterWait();
		}
		return true;
	}

	private void revealTracksAndEnterWait() {
		revealedTracks.clear();
		final int trackCount = Math.min(totalStages, seats.size());
		for (int i = 0; i < trackCount; i++) {
			final ArenaModels.ArenaCandidate c = sealedPicks.get(i);
			revealedTracks.add(new ArenaModels.ArenaStageTrack(i + 1, i, c));
		}
		this.totalStages = revealedTracks.size();
		this.stageIndex = 1;
		this.attemptId = Math.max(1, this.attemptId);
		this.phase = ArenaPhase.WAIT;
		this.deadlineMonoMs = monoClockMs.getAsLong() + READY_WAIT_MS;
		this.localChartLoaded = false;
		this.localLoadRequestedForAttempt = false;
		this.localStageFailedForAttempt = false;
		this.pendingOnlinePlayStart = false;
		this.stagePlayLaunched = false;
		for (int i = 0; i < seats.size(); i++) {
			final ArenaModels.ArenaSeat s = seats.get(i);
			if (s.abandonedMatch() || abandonedSeats.contains(s.seatIndex())) {
				seats.set(i, s.withAbandonedMatch(true).withLive(ArenaModels.ArenaLiveTelemetry.EMPTY));
			} else {
				seats.set(i, s.withPlayState(ArenaSeatPlayState.IDLE).withLive(ArenaModels.ArenaLiveTelemetry.EMPTY));
			}
		}
		this.roomRevision++;
		hooks.onAdvanceScreen(phase, matchId, stageIndex);
	}

	/**
	 * Unified transition from {@link ArenaPhase#WAIT} to {@link ArenaPhase#LOADING}.
	 * Shared by manual Ready click, repeat click, and 10s deadline expiry — strictly idempotent.
	 */
	public synchronized boolean triggerStageLoad(long expectedMatchId, int expectedStage, int expectedAttempt) {
		if (!matchesActive(expectedMatchId, expectedStage, expectedAttempt) || phase != ArenaPhase.WAIT) {
			return false;
		}
		final ArenaModels.ArenaStageTrack track = currentTrackInternal();
		if (track == null || track.candidate() == null) {
			this.recoveryNotice = true;
			this.statusBanner = "CHART_MISSING";
			hooks.onRecoveryNotice(this.statusBanner);
			return false;
		}
		this.phase = ArenaPhase.LOADING;
		this.deadlineMonoMs = 0L;
		updateLocalPlayState(ArenaSeatPlayState.LOADING);
		this.roomRevision++;
		hooks.onRequestChartLoad(matchId, stageIndex, attemptId, track);
		return true;
	}

	public synchronized boolean onWaitDeadline(long expectedMatchId, int expectedStage, int expectedAttempt) {
		return triggerStageLoad(expectedMatchId, expectedStage, expectedAttempt);
	}

	/**
	 * Marks that the local client has verified and loaded the current stage chart.
	 * In online mode, if the server has already entered {@code PLAYING}, immediately attempts to
	 * release the {@code startAt} barrier once {@code monoClockMs >= startAtMonoMs} (#delivery #1486).
	 */
	public synchronized boolean markLocalChartLoaded(long expectedMatchId, int expectedStage, int expectedAttempt) {
		if (!active || this.matchId != expectedMatchId || this.stageIndex != expectedStage) {
			return false;
		}
		if (expectedAttempt > 0 && this.attemptId != expectedAttempt) {
			return false;
		}
		this.localChartLoaded = true;
		updateLocalPlayState(ArenaSeatPlayState.LOADED);
		if (online && phase == ArenaPhase.PLAY && pendingOnlinePlayStart) {
			tryReleasePendingOnlinePlayStart();
		}
		return true;
	}

	/**
	 * Returns true while {@code MusicDecide} must stay held: during {@code WAIT}/{@code LOADING},
	 * or during online {@code PLAY} while awaiting local chart load and/or {@code startAtMonoMs} (#1486).
	 */
	public synchronized boolean shouldHoldDecideNow() {
		if (!active || isLocalSeatTerminalForStage()) {
			return false;
		}
		if (phase == ArenaPhase.WAIT || phase == ArenaPhase.LOADING) {
			return true;
		}
		return online && phase == ArenaPhase.PLAY && pendingOnlinePlayStart;
	}

	/**
	 * Returns true when the local seated player is already in a terminal state for the current stage
	 * ({@code LOAD_FAILED}, {@code FORFEITED}, {@code DISCONNECTED}, or {@code FINISHED}) and must
	 * never report {@code LOADED}, send {@code setReady(true)}, or launch Decide/Play for this stage (#1527).
	 */
	public synchronized boolean isLocalSeatTerminalForStage() {
		if (!active || !isLocalSeated()) {
			return false;
		}
		if (localStageFailedForAttempt) {
			return true;
		}
		final int pos = findSeatPos(localSeatIndex);
		if (pos < 0) {
			return false;
		}
		final ArenaSeatPlayState st = seats.get(pos).playState();
		return st.isTerminalForStage() || st == ArenaSeatPlayState.DISCONNECTED;
	}

	/**
	 * Idempotently verifies/loads the revealed stage chart in online mode at most once per
	 * {@code (matchId, stageIndex, attemptId)} so {@code TITLE_WAIT} reports {@code LOADED}
	 * without waiting for the 10s server timeout (#delivery #1525).
	 */
	public synchronized boolean requestOnlineChartLoadIfNeeded() {
		if (!active || !online || !isLocalSeated() || isLocalSeatTerminalForStage()
				|| localChartLoaded || localLoadRequestedForAttempt) {
			return false;
		}
		if (phase != ArenaPhase.WAIT && phase != ArenaPhase.LOADING && phase != ArenaPhase.PLAY) {
			return false;
		}
		final ArenaModels.ArenaStageTrack track = currentTrackInternal();
		if (track == null || track.candidate() == null) {
			return false;
		}
		this.localLoadRequestedForAttempt = true;
		hooks.onRequestChartLoad(this.matchId, this.stageIndex, this.attemptId, track);
		return true;
	}

	public synchronized boolean isLocalChartLoaded() {
		return localChartLoaded;
	}

	public synchronized boolean isPendingOnlinePlayStart() {
		return pendingOnlinePlayStart;
	}

	/**
	 * Transitions {@link ArenaPhase#LOADING} -> {@link ArenaPhase#PLAY} exactly once per valid attempt.
	 */
	public synchronized boolean onChartLoaded(long expectedMatchId, int expectedStage, int expectedAttempt) {
		if (!matchesActive(expectedMatchId, expectedStage, expectedAttempt) || phase != ArenaPhase.LOADING) {
			return false;
		}
		final ArenaModels.ArenaStageTrack track = currentTrackInternal();
		if (track == null || track.candidate() == null) {
			return onChartLoadFailed(expectedMatchId, expectedStage, expectedAttempt, "CHART_MISSING");
		}
		this.localChartLoaded = true;
		this.phase = ArenaPhase.PLAY;
		if (online && startAtMonoMs > 0L && monoClockMs.getAsLong() < startAtMonoMs) {
			this.pendingOnlinePlayStart = true;
			this.stagePlayLaunched = false;
			updateLocalPlayState(ArenaSeatPlayState.LOADED);
			this.roomRevision++;
			return true;
		}
		this.pendingOnlinePlayStart = false;
		this.stagePlayLaunched = true;
		updateLocalPlayState(ArenaSeatPlayState.PLAYING);
		this.roomRevision++;
		final ArenaPlayContext ctx = createPlayContextInternal(track.candidate().identity().canonicalKey());
		hooks.onStartPlay(matchId, stageIndex, attemptId, track, ctx);
		return true;
	}

	private void tryReleasePendingOnlinePlayStart() {
		if (!active || !online || phase != ArenaPhase.PLAY || !pendingOnlinePlayStart || stagePlayLaunched) {
			return;
		}
		if (!isLocalSeated() || isLocalSeatTerminalForStage() || !localChartLoaded) {
			return;
		}
		if (startAtMonoMs > 0L && monoClockMs.getAsLong() < startAtMonoMs) {
			return;
		}
		final ArenaModels.ArenaStageTrack track = currentTrackInternal();
		if (track == null || track.candidate() == null) {
			return;
		}
		this.pendingOnlinePlayStart = false;
		this.stagePlayLaunched = true;
		updateLocalPlayState(ArenaSeatPlayState.PLAYING);
		final ArenaPlayContext ctx = createPlayContextInternal(track.candidate().identity().canonicalKey());
		hooks.onStartPlay(matchId, stageIndex, attemptId, track, ctx);
	}

	/**
	 * Handles missing/unreadable/hash-changed charts during {@link ArenaPhase#LOADING} or
	 * {@code MainController.playableState} fallback: prevents starting PLAY, keeps session recoverable.
	 */
	public synchronized boolean onChartLoadFailed(long expectedMatchId, int expectedStage, int expectedAttempt, String reason) {
		if (!matchesActive(expectedMatchId, expectedStage, expectedAttempt)
				|| (phase != ArenaPhase.WAIT && phase != ArenaPhase.LOADING && phase != ArenaPhase.PLAY)) {
			return false;
		}
		this.recoveryNotice = true;
		this.statusBanner = reason == null || reason.isBlank() ? "CHART_LOAD_FAILED" : reason;
		updateLocalPlayState(ArenaSeatPlayState.LOAD_FAILED);
		if (online) {
			// Online mode: keep server roomRevision & room phase aligned so other players finish & settle normally (#1527),
			// while locking this seat terminal for the current stage (never resurrecting LOADED / Play).
			this.localStageFailedForAttempt = true;
			this.localChartLoaded = false;
			this.localLoadRequestedForAttempt = true;
			this.pendingOnlinePlayStart = false;
			this.stagePlayLaunched = false;
			hooks.onRecoveryNotice(this.statusBanner);
			return true;
		}
		this.attemptId++;
		this.phase = ArenaPhase.PICK;
		this.deadlineMonoMs = 0L;
		this.sealedPicks.clear();
		for (int i = 0; i < seats.size(); i++) {
			seats.set(i, seats.get(i).withPickLocked(false));
		}
		this.roomRevision++;
		hooks.onRecoveryNotice(this.statusBanner);
		return true;
	}

	public synchronized boolean onChartHashChanged(long expectedMatchId, int expectedStage, int expectedAttempt) {
		return onChartLoadFailed(expectedMatchId, expectedStage, expectedAttempt, "CHART_HASH_CHANGED");
	}

	/**
	 * Marks ONLY the current stage as forfeited/dead for the local seated player (e.g. mid-song
	 * long-press ESC in Online Arena), keeping the player in the room to wait for others and
	 * continue on subsequent stages (#general #1422).
	 */
	public synchronized boolean markLocalStageForfeited(long expectedMatchId, int expectedStage, int expectedAttempt) {
		if (!matchesActive(expectedMatchId, expectedStage, expectedAttempt) || !isLocalSeated()) {
			return false;
		}
		final int pos = findSeatPos(localSeatIndex);
		if (pos < 0) {
			return false;
		}
		final ArenaModels.ArenaSeat cur = seats.get(pos);
		final long nextSeq = cur.live() != null ? (cur.live().seq() + 1L) : 1L;
		final int totalNotes = cur.live() != null ? cur.live().totalNotes() : 0;
		final ArenaModels.ArenaLiveTelemetry dead = new ArenaModels.ArenaLiveTelemetry(
				0,
				cur.live() != null ? cur.live().judgedNotes() : 0,
				totalNotes,
				cur.live() != null ? cur.live().bp() : 0,
				0,
				"DEAD",
				0.0f,
				false,
				false,
				true,
				nextSeq);
		seats.set(pos, cur.withPlayState(ArenaSeatPlayState.FORFEITED).withLive(dead));
		this.localStageFailedForAttempt = true;
		this.pendingOnlinePlayStart = false;
		this.statusBanner = "STAGE FAILED (DEAD) - WAITING FOR OTHER PLAYERS";
		this.roomRevision++;
		return true;
	}

	/**
	 * Marks a seat as having voluntarily abandoned the entire match (e.g. leaving while waiting):
	 * zeros its points and EX across every prior settled stage and overall standings without
	 * changing other players' locked historical points, and prevents resurrection on future stages
	 * (#general #1422 / aligned with Rice IR {@code abandonedMatch}).
	 */
	public synchronized boolean markSeatAbandonedMatch(long expectedMatchId, int seatIndex) {
		if (!active || matchId != expectedMatchId || seatIndex < 0) {
			return false;
		}
		final int pos = findSeatPos(seatIndex);
		if (pos < 0) {
			return false;
		}
		abandonedSeats.add(seatIndex);
		final ArenaModels.ArenaSeat cur = seats.get(pos);
		final ArenaModels.ArenaLiveTelemetry dead = new ArenaModels.ArenaLiveTelemetry(
				0, 0, cur.live() != null ? cur.live().totalNotes() : 0, 0, 0,
				"DEAD", 0.0f, false, false, true,
				cur.live() != null ? (cur.live().seq() + 1L) : 1L);
		seats.set(pos, cur.withAbandonedMatch(true).withLive(dead));
		for (int i = 0; i < stageResults.size(); i++) {
			stageResults.set(i, ArenaMatchRules.zeroSeatOutcomeInSettlement(stageResults.get(i), seatIndex));
		}
		recomputeSeatTotals();
		this.roomRevision++;
		return true;
	}

	public synchronized boolean isSeatAbandonedMatch(int seatIndex) {
		if (abandonedSeats.contains(seatIndex)) {
			return true;
		}
		final int pos = findSeatPos(seatIndex);
		return pos >= 0 && seats.get(pos).abandonedMatch();
	}

	/**
	 * Updates live telemetry for a seat during {@link ArenaPhase#PLAY}, rejecting stale revisions/seqs.
	 */
	public synchronized boolean updateSeatTelemetry(
			long expectedMatchId,
			int expectedStage,
			int seatIndex,
			ArenaModels.ArenaLiveTelemetry telemetry) {
		if (!active || matchId != expectedMatchId || stageIndex != expectedStage || phase != ArenaPhase.PLAY) {
			return false;
		}
		final int pos = findSeatPos(seatIndex);
		if (pos < 0 || telemetry == null) {
			return false;
		}
		final ArenaModels.ArenaSeat current = seats.get(pos);
		if (current.abandonedMatch() || abandonedSeats.contains(seatIndex) || current.playState().isTerminalForStage()) {
			return false;
		}
		if (current.live() != null && telemetry.seq() > 0 && telemetry.seq() < current.live().seq()) {
			return false;
		}
		final ArenaSeatPlayState ps = telemetry.forfeited()
				? ArenaSeatPlayState.FORFEITED
				: (telemetry.finished() ? ArenaSeatPlayState.FINISHED : ArenaSeatPlayState.PLAYING);
		seats.set(pos, current.withLive(telemetry).withPlayState(ps));
		return true;
	}

	/**
	 * Settles the current stage strictly once per {@code stageIndex}, rejecting stale matches,
	 * late events from earlier stages, or duplicate finish signals.
	 */
	public synchronized boolean settleCurrentStage(
			long expectedMatchId,
			int expectedStage,
			int expectedAttempt,
			int totalNotes,
			List<ArenaMatchRules.SeatStageInput> inputs) {
		if (!matchesActive(expectedMatchId, expectedStage, expectedAttempt) || phase != ArenaPhase.PLAY) {
			return false;
		}
		if (settledStages.contains(expectedStage)) {
			return false;
		}
		final ArenaMatchRules.StageSettlement settlement = ArenaMatchRules.settleStage(expectedStage, totalNotes, inputs);
		settledStages.add(expectedStage);
		stageResults.add(settlement);
		recomputeSeatTotals();
		for (ArenaMatchRules.SeatStageOutcome out : settlement.bySeat()) {
			final int pos = findSeatPos(out.seatIndex());
			if (pos >= 0) {
				final ArenaSeatPlayState ps = out.disconnected()
						? ArenaSeatPlayState.DISCONNECTED
						: (out.forfeited() ? ArenaSeatPlayState.FORFEITED : ArenaSeatPlayState.FINISHED);
				seats.set(pos, seats.get(pos).withPlayState(ps));
			}
		}
		this.phase = ArenaPhase.RESULT;
		this.deadlineMonoMs = monoClockMs.getAsLong() + RESULT_AUTO_ADVANCE_MS;
		this.roomRevision++;
		hooks.onAdvanceScreen(phase, matchId, stageIndex);
		return true;
	}

	/**
	 * Advances from {@link ArenaPhase#RESULT} to either {@link ArenaPhase#WAIT} (next stage) or
	 * {@link ArenaPhase#FINAL} (after final track). Strictly idempotent across continue/deadline races.
	 */
	public synchronized boolean advanceFromResult(long expectedMatchId, int expectedStage, int expectedAttempt) {
		if (!matchesActive(expectedMatchId, expectedStage, expectedAttempt) || phase != ArenaPhase.RESULT) {
			return false;
		}
		this.deadlineMonoMs = 0L;
		if (stageIndex >= totalStages) {
			this.phase = ArenaPhase.FINAL;
			this.roomRevision++;
			hooks.onAdvanceScreen(phase, matchId, stageIndex);
			return true;
		}
		this.stageIndex++;
		this.attemptId++;
		this.phase = ArenaPhase.WAIT;
		this.deadlineMonoMs = monoClockMs.getAsLong() + READY_WAIT_MS;
		this.localChartLoaded = false;
		this.localLoadRequestedForAttempt = false;
		this.localStageFailedForAttempt = false;
		this.pendingOnlinePlayStart = false;
		this.stagePlayLaunched = false;
		for (int i = 0; i < seats.size(); i++) {
			final ArenaModels.ArenaSeat s = seats.get(i);
			if (s.abandonedMatch() || abandonedSeats.contains(s.seatIndex())) {
				seats.set(i, s.withAbandonedMatch(true).withLive(ArenaModels.ArenaLiveTelemetry.EMPTY));
			} else {
				seats.set(i, s.withPlayState(ArenaSeatPlayState.IDLE).withLive(ArenaModels.ArenaLiveTelemetry.EMPTY));
			}
		}
		this.roomRevision++;
		hooks.onAdvanceScreen(phase, matchId, stageIndex);
		return true;
	}

	public synchronized boolean onResultDeadline(long expectedMatchId, int expectedStage, int expectedAttempt) {
		return advanceFromResult(expectedMatchId, expectedStage, expectedAttempt);
	}

	/**
	 * Advances deadline-driven phases and online {@code startAt} barriers when the monotonic clock advances.
	 */
	public synchronized void tick() {
		if (!active) {
			return;
		}
		if (online) {
			// Server owns WAIT/RESULT deadlines in online mode; local tick drives startAt barrier release (#1486/#1525).
			if (phase == ArenaPhase.PLAY && pendingOnlinePlayStart) {
				tryReleasePendingOnlinePlayStart();
			}
			return;
		}
		if (deadlineMonoMs <= 0L) {
			return;
		}
		if (monoClockMs.getAsLong() < deadlineMonoMs) {
			return;
		}
		if (phase == ArenaPhase.WAIT) {
			onWaitDeadline(matchId, stageIndex, attemptId);
		} else if (phase == ArenaPhase.RESULT) {
			onResultDeadline(matchId, stageIndex, attemptId);
		}
	}

	/**
	 * Starts a fresh match in the same room with a strictly incremented {@code matchId},
	 * clearing all prior picks, timers, stage results, and telemetry.
	 */
	public synchronized long rematchSameRoom() {
		if (!active || seats.isEmpty()) {
			return 0L;
		}
		this.matchId++;
		this.stageIndex = 0;
		this.attemptId = 0;
		this.deadlineMonoMs = 0L;
		this.startAtMonoMs = 0L;
		this.localChartLoaded = false;
		this.localLoadRequestedForAttempt = false;
		this.localStageFailedForAttempt = false;
		this.pendingOnlinePlayStart = false;
		this.stagePlayLaunched = false;
		this.sealedPicks.clear();
		this.revealedTracks.clear();
		this.stageResults.clear();
		this.settledStages.clear();
		this.abandonedSeats.clear();
		this.recoveryNotice = false;
		this.statusBanner = "";
		for (int i = 0; i < seats.size(); i++) {
			seats.set(i, seats.get(i)
					.withAbandonedMatch(false)
					.withReady(false)
					.withPickLocked(false)
					.withPlayState(ArenaSeatPlayState.IDLE)
					.withTotals(0, 0, 0)
					.withLive(ArenaModels.ArenaLiveTelemetry.EMPTY));
		}
		this.phase = ArenaPhase.LOBBY;
		this.roomRevision++;
		hooks.onAdvanceScreen(phase, matchId, stageIndex);
		return this.matchId;
	}

	/**
	 * Applies an authoritative online room snapshot from Rice IR {@code ArenaRoomDO},
	 * strictly rejecting stale {@code roomRevision} or out-of-order match rollbacks.
	 */
	public synchronized boolean applyRemoteRoomState(
			long incomingRevision,
			String code,
			String name,
			ArenaMode remoteMode,
			String remoteDiffRange,
			ArenaPhase remotePhase,
			long remoteMatchId,
			int remoteStageIndex,
			int remoteTotalStages,
			List<ArenaModels.ArenaSeat> remoteSeats,
			long remoteDeadlineMs,
			List<String> commonHashes) {
		return applyRemoteRoomState(
				incomingRevision,
				code,
				name,
				remoteMode,
				remoteDiffRange,
				remotePhase,
				remoteMatchId,
				"",
				"",
				remoteStageIndex,
				remoteTotalStages,
				remoteSeats,
				null,
				null,
				remoteDeadlineMs,
				commonHashes);
	}

	/**
	 * Full online snapshot application preserving wire {@code matchId}/{@code stageId},
	 * revealed tracks, and authoritative stage settlements from {@code ArenaRoomDO}.
	 */
	public synchronized boolean applyRemoteRoomState(
			long incomingRevision,
			String code,
			String name,
			ArenaMode remoteMode,
			String remoteDiffRange,
			ArenaPhase remotePhase,
			long remoteMatchId,
			String remoteWireMatchId,
			String remoteWireStageId,
			int remoteStageIndex,
			int remoteTotalStages,
			List<ArenaModels.ArenaSeat> remoteSeats,
			List<ArenaModels.ArenaStageTrack> remoteTracks,
			List<ArenaMatchRules.StageSettlement> remoteStageResults,
			long remoteDeadlineMs,
			List<String> commonHashes) {
		return applyRemoteRoomState(
				incomingRevision,
				code,
				name,
				remoteMode,
				remoteDiffRange,
				remotePhase,
				remoteMatchId,
				remoteWireMatchId,
				remoteWireStageId,
				remoteStageIndex,
				remoteTotalStages,
				remoteSeats,
				remoteTracks,
				remoteStageResults,
				remoteDeadlineMs,
				commonHashes,
				commonHashes == null ? -1 : commonHashes.size());
	}

	public synchronized boolean applyRemoteRoomState(
			long incomingRevision,
			String code,
			String name,
			ArenaMode remoteMode,
			String remoteDiffRange,
			ArenaPhase remotePhase,
			long remoteMatchId,
			String remoteWireMatchId,
			String remoteWireStageId,
			int remoteStageIndex,
			int remoteTotalStages,
			List<ArenaModels.ArenaSeat> remoteSeats,
			List<ArenaModels.ArenaStageTrack> remoteTracks,
			List<ArenaMatchRules.StageSettlement> remoteStageResults,
			long remoteDeadlineMs,
			List<String> commonHashes,
			int reportedCommonChartCount) {
		return applyRemoteRoomState(
				incomingRevision, code, name, remoteMode, remoteDiffRange, remotePhase,
				remoteMatchId, remoteWireMatchId, remoteWireStageId, remoteStageIndex, remoteTotalStages,
				remoteSeats, remoteTracks, remoteStageResults, remoteDeadlineMs,
				commonHashes, reportedCommonChartCount, false);
	}

	public synchronized boolean applyRemoteRoomState(
			long incomingRevision,
			String code,
			String name,
			ArenaMode remoteMode,
			String remoteDiffRange,
			ArenaPhase remotePhase,
			long remoteMatchId,
			String remoteWireMatchId,
			String remoteWireStageId,
			int remoteStageIndex,
			int remoteTotalStages,
			List<ArenaModels.ArenaSeat> remoteSeats,
			List<ArenaModels.ArenaStageTrack> remoteTracks,
			List<ArenaMatchRules.StageSettlement> remoteStageResults,
			long remoteDeadlineMs,
			List<String> commonHashes,
			int reportedCommonChartCount,
			boolean explicitCommonUnknown) {
		return applyRemoteRoomState(
				incomingRevision, code, name, remoteMode, remoteDiffRange, remotePhase,
				remoteMatchId, remoteWireMatchId, remoteWireStageId, remoteStageIndex, remoteTotalStages,
				remoteSeats, remoteTracks, remoteStageResults, remoteDeadlineMs, 0L,
				commonHashes, reportedCommonChartCount, explicitCommonUnknown);
	}

	/**
	 * Full online snapshot application preserving wire {@code matchId}/{@code stageId},
	 * {@code startAtMonoMs}, revealed tracks, authoritative stage settlements, and strict
	 * common-chart intersection semantics distinguishing "explicit UNKNOWN" from "EMPTY".
	 */
	public synchronized boolean applyRemoteRoomState(
			long incomingRevision,
			String code,
			String name,
			ArenaMode remoteMode,
			String remoteDiffRange,
			ArenaPhase remotePhase,
			long remoteMatchId,
			String remoteWireMatchId,
			String remoteWireStageId,
			int remoteStageIndex,
			int remoteTotalStages,
			List<ArenaModels.ArenaSeat> remoteSeats,
			List<ArenaModels.ArenaStageTrack> remoteTracks,
			List<ArenaMatchRules.StageSettlement> remoteStageResults,
			long remoteDeadlineMs,
			long remoteStartAtMonoMs,
			List<String> commonHashes,
			int reportedCommonChartCount,
			boolean explicitCommonUnknown) {
		final ArenaPhase previousPhase = this.phase;
		final int previousStage = this.stageIndex;
		final String previousCode = this.roomCode;
		final String nextCode = code == null ? "" : code.trim();
		final boolean enteringNewOnlineRoom = !this.online
				|| previousCode == null || previousCode.isBlank()
				|| (!nextCode.isEmpty() && !previousCode.equalsIgnoreCase(nextCode));
		if (!enteringNewOnlineRoom && incomingRevision > 0 && incomingRevision < this.roomRevision) {
			return false;
		}
		if (!enteringNewOnlineRoom && remoteMatchId > 0 && this.matchId > 0 && remoteMatchId < this.matchId) {
			return false;
		}
		if (!enteringNewOnlineRoom && this.active && this.phase == ArenaPhase.FINAL
				&& remoteMatchId == this.matchId && remotePhase != ArenaPhase.FINAL) {
			return false;
		}
		this.active = true;
		this.online = true;
		if (enteringNewOnlineRoom) {
			this.roomRevision = incomingRevision > 0 ? incomingRevision : 1L;
			this.onlineIntersectionKnown = false;
			this.onlineCommonChartCount = -1;
			this.onlineCommonRevision = 0L;
			resetLocalStageFlags();
			this.stageResults.clear();
			this.settledStages.clear();
			this.abandonedSeats.clear();
			this.revealedTracks.clear();
			this.sealedPicks.clear();
			applyActivePickPool(ArenaCandidatePool.empty(), false, -1);
		} else {
			this.roomRevision = Math.max(this.roomRevision, incomingRevision > 0 ? incomingRevision : (this.roomRevision + 1));
		}
		this.roomCode = code == null ? this.roomCode : code;
		this.roomName = name == null ? this.roomName : name;
		if (remoteMode != null) {
			this.mode = remoteMode;
		}
		if (remoteDiffRange != null) {
			this.diffRange = remoteDiffRange;
		}
		if (remoteMatchId > 0) {
			if (remoteMatchId != this.matchId) {
				this.stageResults.clear();
				this.settledStages.clear();
				this.revealedTracks.clear();
				this.sealedPicks.clear();
				this.attemptId = 1;
				resetLocalStageFlags();
			}
			this.matchId = remoteMatchId;
		}
		if (remoteWireMatchId != null && !remoteWireMatchId.isBlank()) {
			this.wireMatchId = remoteWireMatchId;
		}
		if (remoteWireStageId != null) {
			this.wireStageId = remoteWireStageId;
		}
		if (remoteStageIndex >= 0) {
			if (remoteStageIndex != this.stageIndex && remoteStageIndex > 0) {
				this.attemptId = Math.max(1, this.attemptId + 1);
				resetLocalStageFlags();
			}
			this.stageIndex = remoteStageIndex;
		}
		if (remoteTotalStages > 0) {
			this.totalStages = remoteTotalStages;
		}
		if (remoteSeats != null) {
			this.seats.clear();
			for (ArenaModels.ArenaSeat rs : remoteSeats) {
				if (rs.abandonedMatch() || this.abandonedSeats.contains(rs.seatIndex())) {
					this.abandonedSeats.add(rs.seatIndex());
					this.seats.add(rs.withAbandonedMatch(true));
				} else {
					this.seats.add(rs);
				}
			}
			this.localSeatIndex = findLocalSeatIndex(this.seats);
		}
		if (remoteTracks != null) {
			this.revealedTracks.clear();
			this.revealedTracks.addAll(remoteTracks);
		}
		if (remoteStageResults != null) {
			this.stageResults.clear();
			this.settledStages.clear();
			for (ArenaMatchRules.StageSettlement st : remoteStageResults) {
				if (st != null) {
					this.stageResults.add(st);
					this.settledStages.add(st.stageIndex());
				}
			}
			recomputeSeatTotals();
		}
		if (explicitCommonUnknown) {
			// Explicit READY -> UNKNOWN must always clear pickable pool and raise revision floor
			// so older pre-UNKNOWN responses cannot resurrect stale charts (T1075).
			this.onlineIntersectionKnown = false;
			this.onlineCommonRevision = Math.max(this.onlineCommonRevision, this.roomRevision);
			applyActivePickPool(ArenaCandidatePool.empty(), false, -1);
		} else if (commonHashes != null) {
			// Always intersect from immutable rawLocalPool (supports [A,B] -> [] -> [B]).
			this.onlineIntersectionKnown = true;
			this.onlineCommonRevision = Math.max(this.onlineCommonRevision, this.roomRevision);
			applyActivePickPool(this.rawLocalPool.intersectBySha256(commonHashes), true, commonHashes.size());
		} else if (reportedCommonChartCount == 0) {
			// Count-only snapshot explicitly reporting zero shared charts -> known-empty, block lock.
			this.onlineIntersectionKnown = true;
			this.onlineCommonRevision = Math.max(this.onlineCommonRevision, this.roomRevision);
			applyActivePickPool(ArenaCandidatePool.empty(), true, 0);
		} else if (reportedCommonChartCount > 0) {
			// Count-only snapshot without concrete hashes: if unknown or count drifted, invalidate
			// pickable subset until fetchCommonCharts()/syncLibrary() supplies the authoritative list.
			if (!this.onlineIntersectionKnown || this.onlineCommonChartCount != reportedCommonChartCount) {
				this.onlineIntersectionKnown = false;
				applyActivePickPool(ArenaCandidatePool.empty(), false, reportedCommonChartCount);
			}
		} else if (!this.onlineIntersectionKnown) {
			applyActivePickPool(ArenaCandidatePool.empty(), false, -1);
		}
		this.deadlineMonoMs = remoteDeadlineMs;
		this.startAtMonoMs = remoteStartAtMonoMs;
		if (remotePhase != null && remotePhase != ArenaPhase.IDLE) {
			// Preserve local LOADING state while server is still in TITLE_WAIT awaiting ready barrier.
			if (!(this.phase == ArenaPhase.LOADING && remotePhase == ArenaPhase.WAIT && this.stageIndex == previousStage)) {
				this.phase = remotePhase;
			}
		}
		if (this.phase == ArenaPhase.WAIT && (previousPhase != ArenaPhase.WAIT || this.stageIndex != previousStage)) {
			resetLocalStageFlags();
		}
		if (this.phase == ArenaPhase.WAIT) {
			// #delivery #1534/#1535: Do NOT auto-send LOADED on TITLE_WAIT arrival (D9 6e70c27 treats LOADED
			// as ready=true, which would skip the 10s MusicDecide prep screen!). Wait for actual host Decide
			// launch check + player confirm (onDecideInput), or fallback load on server PLAYING timeout.
		} else if (this.phase == ArenaPhase.PLAY && !this.stagePlayLaunched) {
			if (isLocalSeatTerminalForStage()) {
				this.pendingOnlinePlayStart = false;
				this.localChartLoaded = false;
			} else {
				// Online PLAYING must NOT release Decide until BOTH local seat LOADED AND monoClock >= startAtMonoMs (#1486).
				this.pendingOnlinePlayStart = true;
				requestOnlineChartLoadIfNeeded();
				tryReleasePendingOnlinePlayStart();
			}
		} else if (this.phase != ArenaPhase.PLAY) {
			this.pendingOnlinePlayStart = false;
		}
		if (this.phase != previousPhase || this.stageIndex != previousStage) {
			hooks.onAdvanceScreen(this.phase, this.matchId, this.stageIndex);
		}
		return true;
	}

	/**
	 * Updates live telemetry for a seat addressed by handle (used by online WS {@code progress} frames).
	 */
	public synchronized boolean updateSeatTelemetryByHandle(
			String expectedWireMatchId,
			int expectedStage,
			String handle,
			ArenaModels.ArenaLiveTelemetry telemetry,
			ArenaSeatPlayState explicitState) {
		return updateSeatTelemetryByHandle(expectedWireMatchId, "", expectedStage, handle, telemetry, explicitState);
	}

	public synchronized boolean updateSeatTelemetryByHandle(
			String expectedWireMatchId,
			String expectedWireStageId,
			int expectedStage,
			String handle,
			ArenaModels.ArenaLiveTelemetry telemetry,
			ArenaSeatPlayState explicitState) {
		if (!active || phase != ArenaPhase.PLAY || handle == null || handle.isBlank() || telemetry == null) {
			return false;
		}
		if (expectedWireMatchId != null && !expectedWireMatchId.isBlank()
				&& !this.wireMatchId.isBlank() && !this.wireMatchId.equals(expectedWireMatchId)) {
			return false;
		}
		if (expectedWireStageId != null && !expectedWireStageId.isBlank()
				&& !this.wireStageId.isBlank() && !this.wireStageId.equals(expectedWireStageId)) {
			return false;
		}
		if (expectedStage > 0 && expectedStage != this.stageIndex) {
			return false;
		}
		for (int i = 0; i < seats.size(); i++) {
			final ArenaModels.ArenaSeat seat = seats.get(i);
			if (handle.equals(seat.handle())) {
				if (seat.abandonedMatch() || abandonedSeats.contains(seat.seatIndex())
						|| seat.playState().isTerminalForStage()) {
					return false;
				}
				if (seat.live() != null && telemetry.seq() > 0 && telemetry.seq() <= seat.live().seq()) {
					return false;
				}
				final ArenaSeatPlayState ps = explicitState != null ? explicitState
						: (telemetry.forfeited() ? ArenaSeatPlayState.FORFEITED
								: (telemetry.finished() ? ArenaSeatPlayState.FINISHED : ArenaSeatPlayState.PLAYING));
				seats.set(i, seat.withLive(telemetry).withPlayState(ps));
				return true;
			}
		}
		return false;
	}

	/**
	 * Called when an online room is closed/deleted remotely.
	 */
	public synchronized void onRemoteRoomDeleted(String message) {
		final boolean wasActive = this.active;
		invalidateIdentityAndClearMatch();
		this.statusBanner = message == null ? "ROOM_CLOSED" : message;
		this.recoveryNotice = true;
		if (wasActive) {
			hooks.onRecoveryNotice(this.statusBanner);
			hooks.onRestorePreArenaState();
		}
	}

	/**
	 * Leaves the active Arena match/room.
	 * Invalidates {@code (matchId, attemptId)} FIRST so late background callbacks cannot fire,
	 * then triggers the pre-Arena state restore callback exactly once.
	 */
	public synchronized void leaveMatch() {
		final boolean wasActive = this.active;
		invalidateIdentityAndClearMatch();
		if (wasActive) {
			hooks.onRestorePreArenaState();
		}
	}

	private void invalidateIdentityAndClearMatch() {
		this.active = false;
		this.online = false;
		this.roomCode = "";
		this.roomName = "";
		this.phase = ArenaPhase.IDLE;
		this.matchId++;
		this.wireMatchId = "";
		this.wireStageId = "";
		this.attemptId++;
		this.stageIndex = 0;
		this.deadlineMonoMs = 0L;
		this.startAtMonoMs = 0L;
		this.localChartLoaded = false;
		this.localLoadRequestedForAttempt = false;
		this.localStageFailedForAttempt = false;
		this.pendingOnlinePlayStart = false;
		this.stagePlayLaunched = false;
		this.roomRevision++;
		this.sealedPicks.clear();
		this.revealedTracks.clear();
		this.stageResults.clear();
		this.settledStages.clear();
		this.abandonedSeats.clear();
		this.seats.clear();
		this.localSeatIndex = UNSEATED;
		this.localSelectedCandidate = null;
		this.onlineIntersectionKnown = false;
		this.onlineCommonChartCount = -1;
		this.onlineCommonRevision = 0L;
		this.candidatePool = ArenaCandidatePool.empty();
		this.emptyPoolHint = false;
		this.recoveryNotice = false;
		this.statusBanner = "";
	}

	public synchronized boolean isActive() {
		return active;
	}

	public synchronized boolean isInMatch() {
		return active && phase != ArenaPhase.IDLE && phase != ArenaPhase.HUB;
	}

	public synchronized ArenaPhase getPhase() {
		return phase;
	}

	public synchronized long getMatchId() {
		return matchId;
	}

	public synchronized String getWireMatchId() {
		return wireMatchId;
	}

	public synchronized String getWireStageId() {
		return wireStageId;
	}

	public synchronized String getRoomCode() {
		return roomCode;
	}

	public synchronized int getStageIndex() {
		return stageIndex;
	}

	public synchronized int getAttemptId() {
		return attemptId;
	}

	public synchronized long getRoomRevision() {
		return roomRevision;
	}

	public synchronized ArenaCandidatePool getCandidatePool() {
		return candidatePool;
	}

	public synchronized ArenaCandidatePool getRawLocalPool() {
		return rawLocalPool;
	}

	public synchronized boolean isOnlineIntersectionKnown() {
		return !online || onlineIntersectionKnown;
	}

	public synchronized int getOnlineCommonChartCount() {
		return onlineCommonChartCount;
	}

	public synchronized boolean isLocalSeated() {
		return localSeatIndex >= 0 && findSeatPos(localSeatIndex) >= 0;
	}

	public synchronized int getLocalSeatIndex() {
		return localSeatIndex;
	}

	public synchronized ArenaPlayContext currentPlayContext() {
		if (!active || localSeatIndex < 0 || (phase != ArenaPhase.LOADING && phase != ArenaPhase.PLAY)) {
			return ArenaPlayContext.NONE;
		}
		final ArenaModels.ArenaStageTrack track = currentTrackInternal();
		final String key = track != null && track.candidate() != null ? track.candidate().identity().canonicalKey() : "";
		return createPlayContextInternal(key);
	}

	public synchronized ArenaModels.ArenaSessionSnapshot snapshot() {
		final List<Boolean> lockFlags = new ArrayList<>(seats.size());
		for (ArenaModels.ArenaSeat s : seats) {
			lockFlags.add(s.pickLocked());
		}
		final boolean revealed = phase != ArenaPhase.PICK && !revealedTracks.isEmpty();
		final ArenaModels.ArenaBlindPickView blindPick = new ArenaModels.ArenaBlindPickView(
				revealed,
				localSelectedCandidate,
				isLocalPickLocked(),
				List.copyOf(lockFlags),
				candidatePool.size(),
				emptyPoolHint);
		return new ArenaModels.ArenaSessionSnapshot(
				active,
				online,
				roomCode,
				roomName,
				mode,
				diffRange,
				phase,
				roomRevision,
				matchId,
				stageIndex,
				totalStages,
				attemptId,
				localSeatIndex,
				deadlineMonoMs,
				startAtMonoMs,
				List.copyOf(seats),
				revealed ? List.copyOf(revealedTracks) : List.of(),
				List.copyOf(stageResults),
				ArenaMatchRules.computeStandingsForSeats(activeSeatIndices(), stageResults, abandonedSeats),
				blindPick,
				statusBanner,
				recoveryNotice);
	}

	private void resetLocalStageFlags() {
		this.localChartLoaded = false;
		this.localLoadRequestedForAttempt = false;
		this.localStageFailedForAttempt = false;
		this.pendingOnlinePlayStart = false;
		this.stagePlayLaunched = false;
	}

	private boolean matchesActive(long expectedMatchId, int expectedStage, int expectedAttempt) {
		return active
				&& this.matchId == expectedMatchId
				&& this.stageIndex == expectedStage
				&& this.attemptId == expectedAttempt;
	}

	private int findSeatPos(int seatIndex) {
		for (int i = 0; i < seats.size(); i++) {
			if (seats.get(i).seatIndex() == seatIndex) {
				return i;
			}
		}
		return -1;
	}

	private boolean isLocalPickLocked() {
		final int pos = findSeatPos(localSeatIndex);
		return pos >= 0 && seats.get(pos).pickLocked();
	}

	private ArenaModels.ArenaStageTrack currentTrackInternal() {
		if (stageIndex <= 0 || stageIndex > revealedTracks.size()) {
			return null;
		}
		return revealedTracks.get(stageIndex - 1);
	}

	private void updateLocalPlayState(ArenaSeatPlayState state) {
		final int pos = findSeatPos(localSeatIndex);
		if (pos >= 0) {
			seats.set(pos, seats.get(pos).withPlayState(state));
		}
	}

	private List<Integer> activeSeatIndices() {
		final List<Integer> idx = new ArrayList<>(seats.size());
		for (ArenaModels.ArenaSeat s : seats) {
			idx.add(s.seatIndex());
		}
		return idx;
	}

	private void recomputeSeatTotals() {
		final List<ArenaMatchRules.StandingRow> rows = ArenaMatchRules.computeStandingsForSeats(
				activeSeatIndices(), stageResults, abandonedSeats);
		for (ArenaMatchRules.StandingRow row : rows) {
			final int pos = findSeatPos(row.seatIndex());
			if (pos >= 0) {
				final ArenaModels.ArenaSeat cur = seats.get(pos);
				if (abandonedSeats.contains(row.seatIndex()) || cur.abandonedMatch()) {
					seats.set(pos, cur.withAbandonedMatch(true));
				} else {
					seats.set(pos, cur.withTotals(
							row.totalPoints(), row.totalEx(), row.totalBp()));
				}
			}
		}
	}

	private ArenaPlayContext createPlayContextInternal(String chartKey) {
		return ArenaPlayContext.forArenaAttempt(
				matchId,
				Math.max(1, stageIndex),
				Math.max(1, attemptId),
				Math.max(0, localSeatIndex),
				chartKey,
				playPolicy);
	}

	private static int findLocalSeatIndex(List<ArenaModels.ArenaSeat> list) {
		for (ArenaModels.ArenaSeat seat : list) {
			if (seat.localHuman()) {
				return seat.seatIndex();
			}
		}
		return UNSEATED;
	}
}
