package bms.player.beatoraja.mod;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import bms.player.beatoraja.BMSPlayerMode;
import bms.player.beatoraja.IRConfig;
import bms.player.beatoraja.ScoreData;
import bms.player.beatoraja.play.PlayProvenance;

/**
 * Thread-safe, deduplicated eligibility gate for local human single-song IR uploads during
 * isolated mod play sessions.
 * <p>
 * Enforces all 15 submission-policy invariants (T1069 {@code policy-cases.json}) plus:
 * <ul>
 *   <li>3-way chart identity check: frozen {@code policy.expectedChartKey} == loaded {@code BMSModel}
 *       == {@code ScoreData.sha256} (#delivery #1480).</li>
 *   <li>Two-phase async send tracking ({@code PENDING} vs server-confirmed {@code ACKNOWLEDGED} vs
 *       {@code OUTCOME_UNKNOWN}), ensuring queuing an async send is never conflated with a server ACK.</li>
 *   <li>Policy evaluation ({@code IR_SEND_COMPLETE_SONG} / {@code IR_SEND_UPDATE_SCORE}) compares
 *       against a strictly read-only {@code previousBest} snapshot without mutating local DBs.</li>
 * </ul>
 */
public final class ModSingleSongIrGate {

	public enum UploadStatus {
		NOT_APPLICABLE,
		SKIPPED_POLICY,
		SKIPPED_DUPLICATE,
		SKIPPED_STALE,
		PENDING,
		UPLOADED,
		FAILED
	}

	private enum EntryState {
		PENDING,
		ACKNOWLEDGED,
		OUTCOME_UNKNOWN
	}

	public record DestinationSpec(
			String destinationId,
			boolean enabled,
			int sendPolicy) {
	}

	public record SubmissionRequest(
			String ownerModId,
			String attemptKey,
			String activeAttemptKey,
			boolean localHuman,
			boolean spectator,
			boolean aggregateOrRoomTotal,
			BMSPlayerMode.Mode playMode,
			boolean exitedEarly,
			boolean judgeSucceeded,
			boolean updateScoreEligible,
			PlayProvenance provenance,
			String expectedChartKey,
			String loadedModelSha256,
			String loadedModelMd5,
			String ruleId,
			ScoreData score,
			ScoreData readOnlyPreviousBest,
			boolean completed,
			boolean policyAllowIrUpload) {

		/** Convenience constructor when expectedChartKey is already a verified SHA-256 matching the loaded model. */
		public SubmissionRequest(
				String ownerModId,
				String attemptKey,
				String activeAttemptKey,
				boolean localHuman,
				boolean spectator,
				boolean aggregateOrRoomTotal,
				BMSPlayerMode.Mode playMode,
				boolean exitedEarly,
				boolean judgeSucceeded,
				boolean updateScoreEligible,
				PlayProvenance provenance,
				String expectedChartSha256,
				String ruleId,
				ScoreData score,
				ScoreData readOnlyPreviousBest,
				boolean completed,
				boolean policyAllowIrUpload) {
			this(ownerModId, attemptKey, activeAttemptKey, localHuman, spectator, aggregateOrRoomTotal,
					playMode, exitedEarly, judgeSucceeded, updateScoreEligible, provenance,
					expectedChartSha256, expectedChartSha256, "", ruleId, score, readOnlyPreviousBest,
					completed, policyAllowIrUpload);
		}
	}

	public record SubmissionOutcome(
			String destinationId,
			UploadStatus status,
			String reason) {
	}

	@FunctionalInterface
	public interface IrDestinationSink {
		/**
		 * Delivers one verified single-song score snapshot to a destination synchronously.
		 * Returning {@code true} confirms server ACK and prevents duplicate re-sends for that attempt.
		 */
		boolean submit(String destinationId, ScoreData score);
	}

	private final Map<String, EntryState> entryStates = new ConcurrentHashMap<>();

	/**
	 * Phase 1 of async IR submission: validates eligibility & send policy and atomically reserves
	 * the attempt/destination key as {@link UploadStatus#PENDING} (NOT yet acknowledged).
	 * Callers MUST subsequently invoke {@link #markAsyncAcknowledged} on confirmed server success
	 * or {@link #markAsyncFailed} when delivery terminates without confirmation.
	 */
	public SubmissionOutcome reserveForAsyncSend(SubmissionRequest req, DestinationSpec dest) {
		Objects.requireNonNull(req, "req");
		if (dest == null || dest.destinationId() == null || dest.destinationId().isBlank()) {
			return new SubmissionOutcome("", UploadStatus.NOT_APPLICABLE, "INVALID_DESTINATION");
		}
		final String globalReject = validateRequest(req);
		if (globalReject != null) {
			final UploadStatus st = "STALE_ATTEMPT".equals(globalReject)
					? UploadStatus.SKIPPED_STALE
					: UploadStatus.NOT_APPLICABLE;
			return new SubmissionOutcome(dest.destinationId(), st, globalReject);
		}
		if (!dest.enabled()) {
			return new SubmissionOutcome(dest.destinationId(), UploadStatus.NOT_APPLICABLE, "IR_DISABLED");
		}
		if (!matchesSendPolicy(req.score(), req.readOnlyPreviousBest(), req.completed(), dest.sendPolicy())) {
			return new SubmissionOutcome(dest.destinationId(), UploadStatus.SKIPPED_POLICY, "POLICY_NOT_SATISFIED");
		}
		final String key = dedupKey(req, dest.destinationId());
		final EntryState existing = entryStates.putIfAbsent(key, EntryState.PENDING);
		if (existing != null) {
			final String reason = switch (existing) {
				case ACKNOWLEDGED -> "ALREADY_ACKNOWLEDGED";
				case PENDING -> "ALREADY_PENDING";
				case OUTCOME_UNKNOWN -> "OUTCOME_UNKNOWN";
			};
			return new SubmissionOutcome(dest.destinationId(), UploadStatus.SKIPPED_DUPLICATE, reason);
		}
		return new SubmissionOutcome(dest.destinationId(), UploadStatus.PENDING, "RESERVED");
	}

	/**
	 * Phase 2a of async IR submission: promotes a reserved send to server-confirmed {@code ACKNOWLEDGED}.
	 */
	public void markAsyncAcknowledged(SubmissionRequest req, String destinationId) {
		if (req == null || destinationId == null || destinationId.isBlank()) {
			return;
		}
		entryStates.put(dedupKey(req, destinationId), EntryState.ACKNOWLEDGED);
	}

	/**
	 * Phase 2b of async IR submission: resolves a reserved send that did not receive server confirmation.
	 * When {@code outcomeUnknown} is true, records {@code OUTCOME_UNKNOWN} (not acknowledged, blocks blind
	 * auto-resend); otherwise removes the {@code PENDING} reservation so a legitimate retry is not blocked.
	 */
	public void markAsyncFailed(SubmissionRequest req, String destinationId, boolean outcomeUnknown) {
		if (req == null || destinationId == null || destinationId.isBlank()) {
			return;
		}
		final String key = dedupKey(req, destinationId);
		if (outcomeUnknown) {
			entryStates.compute(key, (k, cur) -> cur == EntryState.ACKNOWLEDGED ? EntryState.ACKNOWLEDGED : EntryState.OUTCOME_UNKNOWN);
		} else {
			entryStates.remove(key, EntryState.PENDING);
		}
	}

	/**
	 * Synchronous evaluate-and-submit helper for direct sinks that return true ONLY after server ACK.
	 */
	public List<SubmissionOutcome> evaluateAndSubmit(
			SubmissionRequest req,
			List<DestinationSpec> destinations,
			IrDestinationSink sink) {
		Objects.requireNonNull(req, "req");
		if (destinations == null || destinations.isEmpty()) {
			return List.of();
		}

		final List<SubmissionOutcome> outcomes = new ArrayList<>(destinations.size());
		for (DestinationSpec dest : destinations) {
			if (dest == null || dest.destinationId() == null || dest.destinationId().isBlank()) {
				continue;
			}
			final SubmissionOutcome reserved = reserveForAsyncSend(req, dest);
			if (reserved.status() != UploadStatus.PENDING) {
				outcomes.add(reserved);
				continue;
			}

			boolean ok = false;
			if (sink != null) {
				try {
					ok = sink.submit(dest.destinationId(), req.score());
				} catch (RuntimeException ex) {
					ok = false;
				}
			}
			if (ok) {
				markAsyncAcknowledged(req, dest.destinationId());
				outcomes.add(new SubmissionOutcome(dest.destinationId(), UploadStatus.UPLOADED, "OK"));
			} else {
				markAsyncFailed(req, dest.destinationId(), false);
				outcomes.add(new SubmissionOutcome(dest.destinationId(), UploadStatus.FAILED, "SINK_FAILED"));
			}
		}
		return List.copyOf(outcomes);
	}

	public boolean isAcknowledged(String ownerModId, String attemptKey, String chartSha256, String ruleId, String destinationId) {
		return entryStates.get(canonicalDedupKey(ownerModId, attemptKey, chartSha256, ruleId, destinationId))
				== EntryState.ACKNOWLEDGED;
	}

	public boolean isPending(String ownerModId, String attemptKey, String chartSha256, String ruleId, String destinationId) {
		return entryStates.get(canonicalDedupKey(ownerModId, attemptKey, chartSha256, ruleId, destinationId))
				== EntryState.PENDING;
	}

	public void clearForMod(String ownerModId) {
		if (ownerModId == null || ownerModId.isBlank()) {
			return;
		}
		final String prefix = ownerModId.trim() + "|";
		entryStates.keySet().removeIf(k -> k.startsWith(prefix));
	}

	private static String validateRequest(SubmissionRequest req) {
		if (!req.policyAllowIrUpload()) {
			return "POLICY_DISABLED";
		}
		if (req.aggregateOrRoomTotal()) {
			return "AGGREGATE_NOT_SINGLE_SONG";
		}
		if (!req.localHuman() || req.spectator()) {
			return "NON_LOCAL_HUMAN";
		}
		if (req.playMode() != BMSPlayerMode.Mode.PLAY) {
			return "NON_PLAY_MODE";
		}
		if (req.exitedEarly()) {
			return "EXITED_EARLY";
		}
		if (!req.judgeSucceeded()) {
			return "JUDGE_FAILED";
		}
		if (!req.updateScoreEligible()) {
			return "SCORE_UPDATE_INELIGIBLE";
		}
		if (req.provenance() == null || !req.provenance().irUploadEligible()) {
			return "PROVENANCE_INELIGIBLE";
		}
		if (req.attemptKey() == null || req.attemptKey().isBlank()
				|| req.activeAttemptKey() == null || !req.attemptKey().equals(req.activeAttemptKey())) {
			return "STALE_ATTEMPT";
		}
		final ScoreData score = req.score();
		if (score == null) {
			return "NO_SCORE";
		}
		if (!ModPlayIsolationPolicy.matchesChartKey(
				req.expectedChartKey(), req.loadedModelSha256(), req.loadedModelMd5(), score.getSha256())) {
			return "SCORE_IDENTITY_MISMATCH";
		}
		return null;
	}

	private static boolean matchesSendPolicy(
			ScoreData score,
			ScoreData previousBest,
			boolean completed,
			int sendPolicy) {
		final ScoreData prev = previousBest != null ? previousBest : new ScoreData();
		return switch (sendPolicy) {
			case IRConfig.IR_SEND_ALWAYS -> true;
			case IRConfig.IR_SEND_COMPLETE_SONG -> completed;
			case IRConfig.IR_SEND_UPDATE_SCORE -> score.getExscore() > prev.getExscore()
					|| score.getClear() > prev.getClear()
					|| score.getCombo() > prev.getCombo()
					|| (prev.getMinbp() > 0 && score.getMinbp() < prev.getMinbp())
					|| (prev.getClear() == 0 && prev.getExscore() == 0);
			default -> false;
		};
	}

	private static String dedupKey(SubmissionRequest req, String destinationId) {
		final String canonicalSha = req.score() != null && req.score().getSha256() != null && !req.score().getSha256().isBlank()
				? req.score().getSha256()
				: req.loadedModelSha256();
		return canonicalDedupKey(req.ownerModId(), req.attemptKey(), canonicalSha, req.ruleId(), destinationId);
	}

	private static String canonicalDedupKey(
			String ownerModId, String attemptKey, String chartSha256, String ruleId, String destinationId) {
		String sha = safe(chartSha256).toLowerCase(Locale.ROOT);
		if (sha.startsWith("sha256:")) {
			sha = sha.substring("sha256:".length()).trim();
		}
		return safe(ownerModId) + "|"
				+ safe(attemptKey) + "|"
				+ sha + "|"
				+ safe(ruleId) + "|"
				+ safe(destinationId);
	}

	private static String safe(String s) {
		return s == null ? "" : s.trim();
	}
}
