package bms.player.beatoraja.mod.arena;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Pure offline, zero-network Arena transport using deterministic seeded bots for seats P2..P4.
 * <p>
 * Design guarantees:
 * <ul>
 *   <li>Zero network I/O, zero external threads, and deterministic outcomes given the same seed,
 *       candidate pool, and match/stage sequence.</li>
 *   <li>Bots NEVER inspect or rubber-band against the local human player's live score or BP.</li>
 *   <li>Bot picks come strictly from the validated local {@link ArenaCandidatePool}.</li>
 * </ul>
 */
public final class LocalBotArenaTransport implements ArenaSessionTransport {

	private static final String[] BOT_NAMES = {"BOT-ALPHA", "BOT-BETA", "BOT-GAMMA"};
	private static final double[] BOT_DEFAULT_SKILLS = {0.915, 0.865, 0.815};

	private final ArenaSession session;
	private final String localHandle;
	private final String localDisplayName;
	private final long baseSeed;
	private final ArenaPlayPolicy playPolicy;
	private final double[] botSkillTargets;

	private long lastPreparedMatchId = -1L;
	private int lastPreparedStage = -1;
	private final List<BotStageProfile> activeBotProfiles = new ArrayList<>();
	private long botTelemetrySeq;

	private record BotStageProfile(
			int seatIndex,
			int totalNotes,
			int targetFinalEx,
			int targetFinalBp,
			boolean survives,
			double failProgress) {
	}

	public LocalBotArenaTransport(ArenaSession session, String localDisplayName, long baseSeed) {
		this(session, "local_p1", localDisplayName, baseSeed, ArenaPlayPolicy.ARENA_DEFAULT, BOT_DEFAULT_SKILLS);
	}

	public LocalBotArenaTransport(
			ArenaSession session,
			String localHandle,
			String localDisplayName,
			long baseSeed,
			ArenaPlayPolicy playPolicy,
			double[] botSkillTargets) {
		this.session = Objects.requireNonNull(session, "session");
		this.localHandle = (localHandle == null || localHandle.isBlank()) ? "local_p1" : localHandle.trim();
		this.localDisplayName = (localDisplayName == null || localDisplayName.isBlank()) ? "YOU" : localDisplayName.trim();
		this.baseSeed = baseSeed;
		this.playPolicy = playPolicy == null ? ArenaPlayPolicy.ARENA_DEFAULT : playPolicy;
		this.botSkillTargets = (botSkillTargets == null || botSkillTargets.length == 0)
				? BOT_DEFAULT_SKILLS.clone()
				: botSkillTargets.clone();
	}

	@Override
	public boolean isOnline() {
		return false;
	}

	@Override
	public CompletableFuture<List<ArenaModels.ArenaRoomSummary>> listRooms() {
		return CompletableFuture.completedFuture(List.of());
	}

	@Override
	public CompletableFuture<Void> createRoom(
			String roomName,
			ArenaMode mode,
			String diffRange,
			ArenaCandidatePool pool) {
		final ArenaMode resolvedMode = mode == null ? ArenaMode.SCORE_4P : mode;
		final List<ArenaModels.ArenaSeat> seats = buildInitialSeats(resolvedMode);
		session.openLocalMatch(roomName, resolvedMode, diffRange, seats, pool, playPolicy);
		activeBotProfiles.clear();
		lastPreparedMatchId = -1L;
		lastPreparedStage = -1;
		return CompletableFuture.completedFuture(null);
	}

	@Override
	public CompletableFuture<Void> joinRoom(String roomCode, ArenaCandidatePool pool) {
		return createRoom(roomCode == null || roomCode.isBlank() ? "LOCAL ARENA" : roomCode,
				ArenaMode.SCORE_4P, "", pool);
	}

	@Override
	public CompletableFuture<Void> leaveRoom() {
		activeBotProfiles.clear();
		session.leaveMatch();
		return CompletableFuture.completedFuture(null);
	}

	@Override
	public CompletableFuture<Void> deleteRoom() {
		return leaveRoom();
	}

	@Override
	public CompletableFuture<Void> setReady(boolean ready) {
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (!snap.active()) {
			return CompletableFuture.completedFuture(null);
		}
		if (snap.phase() == ArenaPhase.LOBBY && ready) {
			session.beginPick(snap.matchId());
		} else if (snap.phase() == ArenaPhase.WAIT && ready) {
			session.triggerStageLoad(snap.matchId(), snap.stageIndex(), snap.attemptId());
		} else if (snap.phase() == ArenaPhase.RESULT && ready) {
			session.advanceFromResult(snap.matchId(), snap.stageIndex(), snap.attemptId());
		}
		return CompletableFuture.completedFuture(null);
	}

	@Override
	public CompletableFuture<List<String>> syncLibrary(ArenaCandidatePool pool) {
		session.setCandidatePool(pool);
		return CompletableFuture.completedFuture(pool == null ? List.of() : pool.exportWireSha256List(4000));
	}

	@Override
	public CompletableFuture<Void> submitBlindPick(ArenaModels.ArenaCandidate candidate) {
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (!snap.active() || snap.phase() != ArenaPhase.PICK) {
			return CompletableFuture.completedFuture(null);
		}
		if (candidate != null) {
			session.selectLocalCandidate(candidate);
		}
		if (!session.lockLocalPick(snap.matchId())) {
			return CompletableFuture.completedFuture(null);
		}
		lockDeterministicBotPicks(snap.matchId(), candidate);
		return CompletableFuture.completedFuture(null);
	}

	private void lockDeterministicBotPicks(long matchId, ArenaModels.ArenaCandidate humanPick) {
		final ArenaCandidatePool pool = session.getCandidatePool();
		if (pool.isEmpty()) {
			return;
		}
		final List<ArenaModels.ArenaCandidate> all = pool.candidates();
		final Set<String> chosenKeys = new HashSet<>();
		if (humanPick != null) {
			chosenKeys.add(humanPick.identity().canonicalKey());
		}
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		long rng = mix64(baseSeed ^ (matchId * 0x9E3779B97F4A7C15L) ^ 0x517CC1B727220A95L);
		for (ArenaModels.ArenaSeat seat : snap.seats()) {
			if (!seat.bot() || seat.pickLocked()) {
				continue;
			}
			ArenaModels.ArenaCandidate chosen = null;
			final int n = all.size();
			rng = mix64(rng + (seat.seatIndex() + 1L) * 0x9E3779B97F4A7C15L);
			final int start = (int) (Long.remainderUnsigned(rng, n));
			// Pass 1: pick a distinct, lazily-verified readable chart (checking only chosen slots, not full DB)
			// and bind an independent playable SongData copy (#delivery #1871/#1872).
			for (int offset = 0; offset < n; offset++) {
				final ArenaModels.ArenaCandidate cand = all.get((start + offset) % n);
				if (!chosenKeys.contains(cand.identity().canonicalKey())) {
					final ArenaModels.ArenaCandidate resolved = resolveUsableBotCandidate(cand);
					if (resolved != null) {
						chosen = resolved;
						chosenKeys.add(resolved.identity().canonicalKey());
						break;
					}
				}
			}
			// Pass 2: if all distinct candidates were exhausted, reuse any lazily-verified readable chart.
			if (chosen == null) {
				for (int offset = 0; offset < n; offset++) {
					final ArenaModels.ArenaCandidate cand = all.get((start + offset) % n);
					final ArenaModels.ArenaCandidate resolved = resolveUsableBotCandidate(cand);
					if (resolved != null) {
						chosen = resolved;
						break;
					}
				}
			}
			if (chosen == null) {
				chosen = all.get(start);
			}
			session.submitSeatPick(matchId, seat.seatIndex(), chosen);
		}
	}

	private static ArenaModels.ArenaCandidate resolveUsableBotCandidate(ArenaModels.ArenaCandidate cand) {
		if (cand == null || !cand.identity().isValid()) {
			return null;
		}
		// Pure metadata synthetic test candidates carry localPath == null and songData == null.
		if (cand.localPath() == null && cand.songData() == null) {
			return cand;
		}
		if (cand.songData() == null) {
			final java.nio.file.Path verified = ArenaCandidatePool.resolveVerifiedPlayablePath(cand);
			return verified != null ? cand.withResolvedPlayable(verified, null) : null;
		}
		return ArenaCandidatePool.resolvePlayableCandidate(cand);
	}

	@Override
	public CompletableFuture<Void> reportLoadState(ArenaSeatPlayState state) {
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (!snap.active() || state == null) {
			return CompletableFuture.completedFuture(null);
		}
		if (state == ArenaSeatPlayState.LOADED) {
			final ArenaModels.ArenaStageTrack track = snap.currentTrack();
			final int notes = track != null && track.candidate() != null ? Math.max(1, track.candidate().totalNotes()) : 1000;
			ensureBotProfiles(snap, notes);
			session.onChartLoaded(snap.matchId(), snap.stageIndex(), snap.attemptId());
		} else if (state == ArenaSeatPlayState.LOAD_FAILED) {
			session.onChartLoadFailed(snap.matchId(), snap.stageIndex(), snap.attemptId(), "CHART_LOAD_FAILED");
		}
		return CompletableFuture.completedFuture(null);
	}

	@Override
	public void sendLiveProgress(ArenaModels.ArenaLiveTelemetry telemetry) {
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (!snap.active() || snap.phase() != ArenaPhase.PLAY || telemetry == null) {
			return;
		}
		session.updateSeatTelemetry(snap.matchId(), snap.stageIndex(), snap.localSeatIndex(), telemetry);
		final int totalNotes = telemetry.totalNotes() > 0
				? telemetry.totalNotes()
				: (snap.currentTrack() != null && snap.currentTrack().candidate() != null
						? Math.max(1, snap.currentTrack().candidate().totalNotes())
						: 1000);
		final double ratio = telemetry.totalNotes() > 0
				? Math.max(0.0, Math.min(1.0, (double) telemetry.judgedNotes() / (double) totalNotes))
				: 0.0;
		advanceBotsToProgress(snap, totalNotes, ratio);
	}

	/**
	 * Advances bot live telemetry monotonically using ONLY chart progress ratio and the
	 * precomputed deterministic per-stage bot profiles (never reading human score/BP).
	 */
	public void advanceBotsToProgress(ArenaModels.ArenaSessionSnapshot snap, int totalNotes, double progressRatio) {
		if (snap == null || !snap.active() || snap.phase() != ArenaPhase.PLAY) {
			return;
		}
		final int notes = Math.max(1, totalNotes);
		ensureBotProfiles(snap, notes);
		final double clamped = Math.max(0.0, Math.min(1.0, progressRatio));
		botTelemetrySeq++;
		for (BotStageProfile profile : activeBotProfiles) {
			final double effectiveProgress = profile.survives()
					? clamped
					: Math.min(clamped, profile.failProgress());
			final int judged = (int) Math.round(profile.totalNotes() * effectiveProgress);
			final int maxExNow = judged * 2;
			final double wave = 0.004 * Math.sin(effectiveProgress * Math.PI * 3.0 + profile.seatIndex());
			final double targetRate = profile.totalNotes() > 0
					? ((double) profile.targetFinalEx() / (profile.totalNotes() * 2.0))
					: 0.85;
			final int ex = Math.max(0, Math.min(maxExNow,
					(int) Math.round(maxExNow * Math.max(0.0, Math.min(1.0, targetRate + wave)))));
			final int bp = Math.max(0, Math.min(judged, (int) Math.round(profile.targetFinalBp() * effectiveProgress)));
			final boolean alive = profile.survives() || clamped < profile.failProgress();
			final float gaugePct = alive
					? (float) Math.max(10.0, Math.min(100.0, 78.0 + (targetRate - 0.80) * 90.0 - (bp * 0.25)))
					: 0.0f;
			final int combo = alive ? Math.max(0, judged - bp * 3) : 0;
			final ArenaModels.ArenaLiveTelemetry botLive = new ArenaModels.ArenaLiveTelemetry(
					ex,
					judged,
					profile.totalNotes(),
					bp,
					combo,
					snap.mode() == ArenaMode.SURVIVAL_4P ? (alive ? "HAZARD" : "DEAD") : "NORMAL",
					gaugePct,
					alive,
					effectiveProgress >= 1.0,
					!alive && snap.mode() == ArenaMode.SURVIVAL_4P,
					botTelemetrySeq);
			session.updateSeatTelemetry(snap.matchId(), snap.stageIndex(), profile.seatIndex(), botLive);
		}
	}

	@Override
	public CompletableFuture<Void> submitStageFinish(
			ArenaMatchRules.SeatStageInput localResult,
			int totalNotes,
			String gaugeType,
			boolean alive) {
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (!snap.active() || snap.phase() != ArenaPhase.PLAY) {
			return CompletableFuture.completedFuture(null);
		}
		final int notes = Math.max(1, totalNotes);
		ensureBotProfiles(snap, notes);

		final List<ArenaMatchRules.SeatStageInput> inputs = new ArrayList<>(snap.seats().size());
		for (ArenaModels.ArenaSeat seat : snap.seats()) {
			if (seat.seatIndex() == snap.localSeatIndex()) {
				inputs.add(new ArenaMatchRules.SeatStageInput(
						seat.seatIndex(),
						localResult.exScore(),
						localResult.bp(),
						notes,
						localResult.forfeited(),
						localResult.disconnected()));
			} else {
				final BotStageProfile p = findProfile(seat.seatIndex(), notes);
				inputs.add(new ArenaMatchRules.SeatStageInput(
						seat.seatIndex(),
						p.targetFinalEx(),
						p.targetFinalBp(),
						notes,
						!p.survives() && snap.mode() == ArenaMode.SURVIVAL_4P,
						false));
			}
		}
		session.settleCurrentStage(snap.matchId(), snap.stageIndex(), snap.attemptId(), notes, inputs);
		return CompletableFuture.completedFuture(null);
	}

	@Override
	public CompletableFuture<Void> advanceStage() {
		final ArenaModels.ArenaSessionSnapshot snap = session.snapshot();
		if (snap.active() && snap.phase() == ArenaPhase.RESULT) {
			session.advanceFromResult(snap.matchId(), snap.stageIndex(), snap.attemptId());
		}
		return CompletableFuture.completedFuture(null);
	}

	@Override
	public CompletableFuture<Void> requestRematch() {
		activeBotProfiles.clear();
		lastPreparedMatchId = -1L;
		lastPreparedStage = -1;
		session.rematchSameRoom();
		return CompletableFuture.completedFuture(null);
	}

	@Override
	public void tick() {
		session.tick();
	}

	@Override
	public void close() {
		activeBotProfiles.clear();
	}

	private List<ArenaModels.ArenaSeat> buildInitialSeats(ArenaMode mode) {
		final int count = mode.maxPlayers();
		final List<ArenaModels.ArenaSeat> seats = new ArrayList<>(count);
		seats.add(new ArenaModels.ArenaSeat(
				0,
				localHandle,
				localDisplayName,
				true,
				false,
				1.0,
				false,
				false,
				ArenaSeatPlayState.IDLE,
				0,
				0,
				0,
				ArenaModels.ArenaLiveTelemetry.EMPTY));
		for (int i = 1; i < count; i++) {
			final String botName = BOT_NAMES[(i - 1) % BOT_NAMES.length];
			final double skill = botSkillTargets[(i - 1) % botSkillTargets.length];
			seats.add(new ArenaModels.ArenaSeat(
					i,
					"bot_" + i,
					botName,
					false,
					true,
					skill,
					true,
					false,
					ArenaSeatPlayState.READY,
					0,
					0,
					0,
					ArenaModels.ArenaLiveTelemetry.EMPTY));
		}
		return seats;
	}

	private void ensureBotProfiles(ArenaModels.ArenaSessionSnapshot snap, int totalNotes) {
		if (lastPreparedMatchId == snap.matchId()
				&& lastPreparedStage == snap.stageIndex()
				&& !activeBotProfiles.isEmpty()
				&& activeBotProfiles.get(0).totalNotes() == totalNotes) {
			return;
		}
		activeBotProfiles.clear();
		lastPreparedMatchId = snap.matchId();
		lastPreparedStage = snap.stageIndex();
		botTelemetrySeq = 0L;
		for (ArenaModels.ArenaSeat seat : snap.seats()) {
			if (!seat.bot()) {
				continue;
			}
			activeBotProfiles.add(buildBotProfile(snap.matchId(), snap.stageIndex(), seat, totalNotes, snap.mode()));
		}
	}

	private BotStageProfile findProfile(int seatIndex, int fallbackNotes) {
		for (BotStageProfile p : activeBotProfiles) {
			if (p.seatIndex() == seatIndex) {
				return p;
			}
		}
		final int maxEx = fallbackNotes * 2;
		return new BotStageProfile(seatIndex, fallbackNotes, (int) Math.round(maxEx * 0.85), Math.max(1, fallbackNotes / 40), true, 1.0);
	}

	private BotStageProfile buildBotProfile(
			long matchId,
			int stageIndex,
			ArenaModels.ArenaSeat seat,
			int totalNotes,
			ArenaMode mode) {
		final long s1 = mix64(baseSeed ^ (matchId * 0x9E3779B97F4A7C15L) ^ (stageIndex * 0xBF58476D1CE4E5B9L) ^ (seat.seatIndex() * 0x94D049BB133111EBL));
		final long s2 = mix64(s1 + 0x9E3779B97F4A7C15L);
		final long s3 = mix64(s2 + 0x9E3779B97F4A7C15L);
		final double u1 = ((s1 >>> 11) * 0x1.0p-53);
		final double u2 = ((s2 >>> 11) * 0x1.0p-53);
		final double u3 = ((s3 >>> 11) * 0x1.0p-53);

		final double baseSkill = seat.botSkillTarget() > 0.0 ? seat.botSkillTarget() : 0.85;
		final double variance = (u1 - 0.5) * 0.05; // +/- 2.5% deterministic per-stage variance
		final double rate = Math.max(0.55, Math.min(0.985, baseSkill + variance));
		final int maxEx = totalNotes * 2;
		final int finalEx = Math.max(0, Math.min(maxEx, (int) Math.round(maxEx * rate)));
		final double missRate = Math.max(0.002, (1.0 - rate) * (0.20 + u2 * 0.14));
		final int finalBp = Math.max(0, Math.min(totalNotes, (int) Math.round(totalNotes * missRate)));
		final boolean survives = mode != ArenaMode.SURVIVAL_4P || u3 > 0.12;
		final double failAt = survives ? 1.0 : (0.45 + u2 * 0.40);
		return new BotStageProfile(seat.seatIndex(), totalNotes, finalEx, finalBp, survives, failAt);
	}

	private static long mix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}
}
