package bms.player.beatoraja.mod.arena;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import bms.player.beatoraja.song.SongData;

/**
 * Immutable data records for Arena rooms, seats, blind picks, live telemetry, and snapshots.
 */
public final class ArenaModels {

	private ArenaModels() {
	}

	/**
	 * One deduplicated playable chart candidate in the Arena pick pool.
	 * {@code localPath}, {@code songData}, and {@code candidatePaths} remain strictly local
	 * and are never transmitted on the wire.
	 */
	public record ArenaCandidate(
			ArenaChartIdentity identity,
			String title,
			String subtitle,
			String artist,
			int modeId,
			int level,
			int totalNotes,
			int minBpm,
			int maxBpm,
			String difficultyLabel,
			int tableSortOrder,
			Path localPath,
			SongData songData,
			List<Path> candidatePaths) {

		public ArenaCandidate(
				ArenaChartIdentity identity,
				String title,
				String subtitle,
				String artist,
				int modeId,
				int level,
				int totalNotes,
				int minBpm,
				int maxBpm,
				String difficultyLabel,
				int tableSortOrder,
				Path localPath,
				SongData songData) {
			this(identity, title, subtitle, artist, modeId, level, totalNotes, minBpm, maxBpm,
					difficultyLabel, tableSortOrder, localPath, songData,
					ArenaCandidatePool.collectCandidatePaths(localPath, songData, null));
		}

		public ArenaCandidate {
			identity = Objects.requireNonNull(identity, "identity");
			title = title == null ? "" : title;
			subtitle = subtitle == null ? "" : subtitle;
			artist = artist == null ? "" : artist;
			difficultyLabel = difficultyLabel == null ? "" : difficultyLabel;
			candidatePaths = candidatePaths == null ? List.of() : List.copyOf(candidatePaths);
		}

		public String fullTitle() {
			return subtitle.isEmpty() ? title : (title + " " + subtitle);
		}

		public ArenaCandidate withAdditionalPaths(List<Path> extraPaths, SongData fallbackSongData) {
			final List<Path> merged = ArenaCandidatePool.mergeCandidatePaths(candidatePaths, localPath, extraPaths);
			final Path nextLocal = localPath != null ? localPath : (merged.isEmpty() ? null : merged.get(0));
			final SongData nextSong = songData != null ? songData : fallbackSongData;
			return new ArenaCandidate(identity, title, subtitle, artist, modeId, level, totalNotes,
					minBpm, maxBpm, difficultyLabel, tableSortOrder, nextLocal, nextSong, merged);
		}

		public ArenaCandidate withResolvedPlayable(Path verifiedPath, SongData playableSongCopy) {
			return withResolvedPlayable(verifiedPath, verifiedPath, playableSongCopy);
		}

		public ArenaCandidate withResolvedPlayable(Path nextLocalPath, Path prioritizedPath, SongData playableSongCopy) {
			final List<Path> reordered = ArenaCandidatePool.prioritizePath(candidatePaths, prioritizedPath);
			return new ArenaCandidate(identity, title, subtitle, artist, modeId, level, totalNotes,
					minBpm, maxBpm, difficultyLabel, tableSortOrder, nextLocalPath, playableSongCopy, reordered);
		}
	}

	/**
	 * Fixed-seat participant metadata. {@code seatIndex} (0..3 -> P1..P4) never changes across rank updates.
	 */
	public record ArenaSeat(
			int seatIndex,
			String handle,
			String displayName,
			boolean localHuman,
			boolean bot,
			double botSkillTarget,
			boolean ready,
			boolean pickLocked,
			ArenaSeatPlayState playState,
			int totalPoints,
			int totalEx,
			int totalBp,
			ArenaLiveTelemetry live,
			boolean abandonedMatch) {

		public ArenaSeat(
				int seatIndex,
				String handle,
				String displayName,
				boolean localHuman,
				boolean bot,
				double botSkillTarget,
				boolean ready,
				boolean pickLocked,
				ArenaSeatPlayState playState,
				int totalPoints,
				int totalEx,
				int totalBp,
				ArenaLiveTelemetry live) {
			this(seatIndex, handle, displayName, localHuman, bot, botSkillTarget,
					ready, pickLocked, playState, totalPoints, totalEx, totalBp, live, false);
		}

		public ArenaSeat {
			handle = handle == null ? "" : handle;
			displayName = displayName == null ? ("P" + (seatIndex + 1)) : displayName;
			playState = playState == null ? ArenaSeatPlayState.IDLE : playState;
		}

		public ArenaSeat withReady(boolean value) {
			return new ArenaSeat(seatIndex, handle, displayName, localHuman, bot, botSkillTarget,
					value, pickLocked, playState, totalPoints, totalEx, totalBp, live, abandonedMatch);
		}

		public ArenaSeat withPickLocked(boolean value) {
			return new ArenaSeat(seatIndex, handle, displayName, localHuman, bot, botSkillTarget,
					ready, value, playState, totalPoints, totalEx, totalBp, live, abandonedMatch);
		}

		public ArenaSeat withPlayState(ArenaSeatPlayState state) {
			return new ArenaSeat(seatIndex, handle, displayName, localHuman, bot, botSkillTarget,
					ready, pickLocked, state, totalPoints, totalEx, totalBp, live, abandonedMatch);
		}

		public ArenaSeat withTotals(int points, int ex, int bp) {
			return new ArenaSeat(seatIndex, handle, displayName, localHuman, bot, botSkillTarget,
					ready, pickLocked, playState, points, ex, bp, live, abandonedMatch);
		}

		public ArenaSeat withLive(ArenaLiveTelemetry telemetry) {
			return new ArenaSeat(seatIndex, handle, displayName, localHuman, bot, botSkillTarget,
					ready, pickLocked, playState, totalPoints, totalEx, totalBp, telemetry, abandonedMatch);
		}

		public ArenaSeat withAbandonedMatch(boolean value) {
			return new ArenaSeat(seatIndex, handle, displayName, localHuman, bot, botSkillTarget,
					value ? false : ready,
					value ? true : pickLocked,
					value ? ArenaSeatPlayState.FORFEITED : playState,
					value ? 0 : totalPoints,
					value ? 0 : totalEx,
					value ? 0 : totalBp,
					live,
					value);
		}
	}

	/**
	 * Revealed track slot for one stage (1..totalStages).
	 */
	public record ArenaStageTrack(
			int stageIndex,
			int pickedBySeat,
			ArenaCandidate candidate) {
	}

	/**
	 * Read-only live gameplay telemetry for one seat.
	 * {@code progressRatio()} returns {@code null} when {@code judgedNotes == 0} (per T859/T1062).
	 */
	public record ArenaLiveTelemetry(
			int exScore,
			int judgedNotes,
			int totalNotes,
			int bp,
			int combo,
			String gaugeType,
			float gaugePct,
			boolean alive,
			boolean finished,
			boolean forfeited,
			long seq) {

		public static final ArenaLiveTelemetry EMPTY = new ArenaLiveTelemetry(
				0, 0, 0, 0, 0, "NORMAL", 22.0f, true, false, false, 0L);

		/**
		 * Rate against notes judged so far (0..100), or {@code null} before any note is judged.
		 */
		public Double judgedRatePct() {
			if (judgedNotes <= 0) {
				return null;
			}
			final double raw = (exScore * 100.0) / (judgedNotes * 2.0);
			return Math.max(0.0, Math.min(100.0, raw));
		}

		/**
		 * Chart progress ratio (0..1) based on judged notes / total notes, or {@code null} if unknown.
		 */
		public Double chartProgressRatio() {
			if (totalNotes <= 0 || judgedNotes <= 0) {
				return null;
			}
			return Math.max(0.0, Math.min(1.0, (double) judgedNotes / (double) totalNotes));
		}
	}

	/**
	 * Summary of an online Arena room returned by {@code GET /api/arena/rooms}.
	 */
	public record ArenaRoomSummary(
			String code,
			String name,
			ArenaMode mode,
			String diffRange,
			ArenaPhase phase,
			int playerCount,
			int maxPlayers,
			long updatedAtMs) {
	}

	/**
	 * Privacy-safe blind pick view: hides all opponent picks (title, hash, thumbnail, cursor)
	 * until every seat has locked or reveal occurred.
	 */
	public record ArenaBlindPickView(
			boolean revealed,
			ArenaCandidate localSelectedCandidate,
			boolean localLocked,
			List<Boolean> seatLockedFlags,
			int candidateCount,
			boolean emptyPoolHint) {
	}

	/**
	 * Immutable UI/observer snapshot of the active Arena session.
	 */
	public record ArenaSessionSnapshot(
			boolean active,
			boolean online,
			String roomCode,
			String roomName,
			ArenaMode mode,
			String diffRange,
			ArenaPhase phase,
			long roomRevision,
			long matchId,
			int stageIndex,
			int totalStages,
			int attemptId,
			int localSeatIndex,
			long deadlineMonoMs,
			long startAtMonoMs,
			List<ArenaSeat> seats,
			List<ArenaStageTrack> revealedTracks,
			List<ArenaMatchRules.StageSettlement> stageResults,
			List<ArenaMatchRules.StandingRow> standings,
			ArenaBlindPickView blindPick,
			String statusBanner,
			boolean recoveryNotice) {

		public ArenaSeat findSeat(int seatIndex) {
			for (ArenaSeat s : seats) {
				if (s.seatIndex() == seatIndex) {
					return s;
				}
			}
			return null;
		}

		public ArenaStageTrack currentTrack() {
			if (stageIndex <= 0 || stageIndex > revealedTracks.size()) {
				return null;
			}
			return revealedTracks.get(stageIndex - 1);
		}

		public ArenaMatchRules.StageSettlement latestStageResult() {
			if (stageResults.isEmpty()) {
				return null;
			}
			return stageResults.get(stageResults.size() - 1);
		}
	}
}
