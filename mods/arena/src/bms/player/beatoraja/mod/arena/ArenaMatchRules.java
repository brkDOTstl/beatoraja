package bms.player.beatoraja.mod.arena;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Pure deterministic scoring and standings rules for 4P Score Arena.
 * <p>
 * Rules locked by owner decision (#general #1238):
 * <ul>
 *   <li>Per-stage points use standard 4P Arena tiers: 1st = 2 pts, 2nd = 1 pt, 3rd/4th = 0 pts.</li>
 *   <li>EX ties on a stage directly share the higher point tier without using BP to break stage ties
 *       (e.g. two tied for 1st receive 2/2/0/0; one 1st + two tied for 2nd receive 2/1/1/0).</li>
 *   <li>Forfeited or disconnected seats always score 0 points for the stage and rank below all
 *       non-forfeited finishers.</li>
 *   <li>Final standings rank by {@code totalPoints DESC -> totalEx DESC -> totalBp ASC}. Ties on
 *       all three metrics share the same standing rank (seat index never awards extra rank/points).</li>
 * </ul>
 */
public final class ArenaMatchRules {

	private static final int[] TIER_POINTS = {2, 1, 0, 0};

	private ArenaMatchRules() {
	}

	public record SeatStageInput(
			int seatIndex,
			int exScore,
			int bp,
			int totalNotes,
			boolean forfeited,
			boolean disconnected) {

		public SeatStageInput {
			if (seatIndex < 0) {
				throw new IllegalArgumentException("seatIndex must be >= 0");
			}
			if (totalNotes < 0) {
				throw new IllegalArgumentException("totalNotes must be >= 0");
			}
		}

		public boolean inactive() {
			return forfeited || disconnected;
		}

		public int clampedEx() {
			final int maxEx = totalNotes > 0 ? totalNotes * 2 : Integer.MAX_VALUE;
			return Math.max(0, Math.min(exScore, maxEx));
		}

		public int clampedBp() {
			return Math.max(0, bp);
		}
	}

	public record SeatStageOutcome(
			int seatIndex,
			int exScore,
			int bp,
			int rank,
			int points,
			boolean forfeited,
			boolean disconnected) {
	}

	public record StageSettlement(
			int stageIndex,
			int totalNotes,
			List<SeatStageOutcome> bySeat) {
	}

	public record StandingRow(
			int seatIndex,
			int rank,
			int totalPoints,
			int totalEx,
			int totalBp,
			int stagesPlayed,
			int forfeits) {
	}

	public static int computeExScore(int pgreat, int great) {
		return Math.max(0, pgreat) * 2 + Math.max(0, great);
	}

	/**
	 * Settles one Arena stage using EX-only shared-high-tier competition ranking.
	 * Returned outcomes are ordered by {@code seatIndex} (0..N-1).
	 */
	public static StageSettlement settleStage(int stageIndex, int totalNotes, List<SeatStageInput> rawInputs) {
		Objects.requireNonNull(rawInputs, "rawInputs");
		if (rawInputs.isEmpty()) {
			throw new IllegalArgumentException("Stage settlement requires at least one seat");
		}
		final int count = rawInputs.size();
		final SeatStageInput[] bySeat = new SeatStageInput[count];
		for (SeatStageInput in : rawInputs) {
			if (in == null || in.seatIndex() < 0 || in.seatIndex() >= count || bySeat[in.seatIndex()] != null) {
				throw new IllegalArgumentException("Seats must be dense unique indices 0.." + (count - 1));
			}
			bySeat[in.seatIndex()] = in;
		}

		final List<SeatStageInput> active = new ArrayList<>(count);
		final List<SeatStageInput> inactive = new ArrayList<>(count);
		for (SeatStageInput in : bySeat) {
			if (in.inactive()) {
				inactive.add(in);
			} else {
				active.add(in);
			}
		}

		// Sort active finishers strictly by EX descending (BP does not split stage EX ties).
		active.sort(Comparator.comparingInt(SeatStageInput::clampedEx).reversed()
				.thenComparingInt(SeatStageInput::seatIndex));

		final int[] ranks = new int[count];
		final int[] points = new int[count];

		int position = 1;
		int i = 0;
		while (i < active.size()) {
			final int tieEx = active.get(i).clampedEx();
			int j = i + 1;
			while (j < active.size() && active.get(j).clampedEx() == tieEx) {
				j++;
			}
			final int tierPoints = pointsForRank(position);
			for (int k = i; k < j; k++) {
				final int seat = active.get(k).seatIndex();
				ranks[seat] = position;
				points[seat] = tierPoints;
			}
			position += (j - i);
			i = j;
		}

		final int inactiveRank = active.isEmpty() ? 1 : (active.size() + 1);
		for (SeatStageInput in : inactive) {
			ranks[in.seatIndex()] = Math.min(count, inactiveRank);
			points[in.seatIndex()] = 0;
		}

		final List<SeatStageOutcome> outcomes = new ArrayList<>(count);
		for (int seat = 0; seat < count; seat++) {
			final SeatStageInput in = bySeat[seat];
			outcomes.add(new SeatStageOutcome(
					seat,
					in.clampedEx(),
					in.clampedBp(),
					ranks[seat],
					points[seat],
					in.forfeited(),
					in.disconnected()));
		}
		return new StageSettlement(stageIndex, Math.max(0, totalNotes), List.copyOf(outcomes));
	}

	/**
	 * Computes final standings across settled stages ordered by rank
	 * ({@code totalPoints DESC -> totalEx DESC -> totalBp ASC}).
	 */
	public static List<StandingRow> computeStandings(int seatCount, List<StageSettlement> stages) {
		if (seatCount <= 0) {
			return List.of();
		}
		final int[] sumPoints = new int[seatCount];
		final int[] sumEx = new int[seatCount];
		final int[] sumBp = new int[seatCount];
		final int[] played = new int[seatCount];
		final int[] forfeits = new int[seatCount];

		if (stages != null) {
			for (StageSettlement stage : stages) {
				if (stage == null) {
					continue;
				}
				for (SeatStageOutcome out : stage.bySeat()) {
					final int seat = out.seatIndex();
					if (seat < 0 || seat >= seatCount) {
						continue;
					}
					sumPoints[seat] += out.points();
					sumEx[seat] += out.exScore();
					sumBp[seat] += out.bp();
					played[seat]++;
					if (out.forfeited() || out.disconnected()) {
						forfeits[seat]++;
					}
				}
			}
		}

		final Integer[] order = new Integer[seatCount];
		for (int s = 0; s < seatCount; s++) {
			order[s] = s;
		}
		Arrays.sort(order, (a, b) -> {
			int cmp = Integer.compare(sumPoints[b], sumPoints[a]);
			if (cmp != 0) return cmp;
			cmp = Integer.compare(sumEx[b], sumEx[a]);
			if (cmp != 0) return cmp;
			cmp = Integer.compare(sumBp[a], sumBp[b]);
			if (cmp != 0) return cmp;
			return Integer.compare(a, b);
		});

		final List<StandingRow> rows = new ArrayList<>(seatCount);
		int rank = 1;
		for (int idx = 0; idx < seatCount; idx++) {
			final int seat = order[idx];
			if (idx > 0) {
				final int prev = order[idx - 1];
				final boolean same = sumPoints[seat] == sumPoints[prev]
						&& sumEx[seat] == sumEx[prev]
						&& sumBp[seat] == sumBp[prev];
				if (!same) {
					rank = idx + 1;
				}
			}
			rows.add(new StandingRow(
					seat,
					rank,
					sumPoints[seat],
					sumEx[seat],
					sumBp[seat],
					played[seat],
					forfeits[seat]));
		}
		return List.copyOf(rows);
	}

	public static int pointsForRank(int rank) {
		if (rank <= 0 || rank > TIER_POINTS.length) {
			return 0;
		}
		return TIER_POINTS[rank - 1];
	}
}
