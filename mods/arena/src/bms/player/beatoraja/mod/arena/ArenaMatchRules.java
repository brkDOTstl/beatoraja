package bms.player.beatoraja.mod.arena;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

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
	 * Accepts both dense ({@code 0..N-1}) and sparse unique non-negative seat indices
	 * (e.g. online rooms after a middle seat leaves). Returned outcomes are ordered by {@code seatIndex} ascending.
	 */
	public static StageSettlement settleStage(int stageIndex, int totalNotes, List<SeatStageInput> rawInputs) {
		Objects.requireNonNull(rawInputs, "rawInputs");
		if (rawInputs.isEmpty()) {
			throw new IllegalArgumentException("Stage settlement requires at least one seat");
		}
		final int count = rawInputs.size();
		final TreeMap<Integer, SeatStageInput> bySeat = new TreeMap<>();
		for (SeatStageInput in : rawInputs) {
			if (in == null || in.seatIndex() < 0 || bySeat.put(in.seatIndex(), in) != null) {
				throw new IllegalArgumentException("Seats must be unique non-negative indices");
			}
		}

		final List<SeatStageInput> active = new ArrayList<>(count);
		final List<SeatStageInput> inactive = new ArrayList<>(count);
		for (SeatStageInput in : bySeat.values()) {
			if (in.inactive()) {
				inactive.add(in);
			} else {
				active.add(in);
			}
		}

		// Sort active finishers strictly by EX descending (BP does not split stage EX ties).
		active.sort(Comparator.comparingInt(SeatStageInput::clampedEx).reversed()
				.thenComparingInt(SeatStageInput::seatIndex));

		final Map<Integer, Integer> ranks = new HashMap<>(count * 2);
		final Map<Integer, Integer> points = new HashMap<>(count * 2);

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
				ranks.put(seat, position);
				points.put(seat, tierPoints);
			}
			position += (j - i);
			i = j;
		}

		final int inactiveRank = active.isEmpty() ? 1 : (active.size() + 1);
		for (SeatStageInput in : inactive) {
			ranks.put(in.seatIndex(), Math.min(count, inactiveRank));
			points.put(in.seatIndex(), 0);
		}

		final List<SeatStageOutcome> outcomes = new ArrayList<>(count);
		for (Map.Entry<Integer, SeatStageInput> entry : bySeat.entrySet()) {
			final int seat = entry.getKey();
			final SeatStageInput in = entry.getValue();
			outcomes.add(new SeatStageOutcome(
					seat,
					in.clampedEx(),
					in.clampedBp(),
					ranks.getOrDefault(seat, count),
					points.getOrDefault(seat, 0),
					in.forfeited(),
					in.disconnected()));
		}
		return new StageSettlement(stageIndex, Math.max(0, totalNotes), List.copyOf(outcomes));
	}

	/**
	 * Computes final standings across settled stages ordered by rank
	 * ({@code totalPoints DESC -> totalEx DESC -> totalBp ASC}) for dense seat indices {@code 0..seatCount-1}.
	 */
	public static List<StandingRow> computeStandings(int seatCount, List<StageSettlement> stages) {
		if (seatCount <= 0) {
			return List.of();
		}
		final List<Integer> seatIndices = new ArrayList<>(seatCount);
		for (int s = 0; s < seatCount; s++) {
			seatIndices.add(s);
		}
		return computeStandingsForSeats(seatIndices, stages);
	}

	/**
	 * Computes final standings across settled stages for an explicit (dense or sparse) list of active seat indices.
	 */
	public static List<StandingRow> computeStandingsForSeats(List<Integer> rawSeatIndices, List<StageSettlement> stages) {
		return computeStandingsForSeats(rawSeatIndices, stages, java.util.Set.of());
	}

	/**
	 * Computes final standings across settled stages, forcing any {@code abandonedSeatIndices} to
	 * full-match defeat ({@code 0 pts / 0 EX / 0 BP} ranked strictly below all non-abandoned seats,
	 * preserving every other seat's earned stage points and EX untouched) (#general #1422).
	 */
	public static List<StandingRow> computeStandingsForSeats(
			List<Integer> rawSeatIndices,
			List<StageSettlement> stages,
			java.util.Set<Integer> abandonedSeatIndices) {
		if (rawSeatIndices == null || rawSeatIndices.isEmpty()) {
			return List.of();
		}
		final LinkedHashSet<Integer> uniqueSeats = new LinkedHashSet<>();
		for (Integer s : rawSeatIndices) {
			if (s != null && s >= 0) {
				uniqueSeats.add(s);
			}
		}
		if (uniqueSeats.isEmpty()) {
			return List.of();
		}
		final java.util.Set<Integer> abandoned = abandonedSeatIndices == null ? java.util.Set.of() : abandonedSeatIndices;
		final Map<Integer, Integer> sumPoints = new HashMap<>();
		final Map<Integer, Integer> sumEx = new HashMap<>();
		final Map<Integer, Integer> sumBp = new HashMap<>();
		final Map<Integer, Integer> played = new HashMap<>();
		final Map<Integer, Integer> forfeits = new HashMap<>();
		for (Integer seat : uniqueSeats) {
			sumPoints.put(seat, 0);
			sumEx.put(seat, 0);
			sumBp.put(seat, 0);
			played.put(seat, 0);
			forfeits.put(seat, 0);
		}

		final int stageCount = stages == null ? 0 : stages.size();
		if (stages != null) {
			for (StageSettlement stage : stages) {
				if (stage == null) {
					continue;
				}
				for (SeatStageOutcome out : stage.bySeat()) {
					final int seat = out.seatIndex();
					if (!uniqueSeats.contains(seat)) {
						continue;
					}
					if (abandoned.contains(seat)) {
						played.put(seat, played.get(seat) + 1);
						forfeits.put(seat, forfeits.get(seat) + 1);
						continue;
					}
					sumPoints.put(seat, sumPoints.get(seat) + out.points());
					sumEx.put(seat, sumEx.get(seat) + out.exScore());
					sumBp.put(seat, sumBp.get(seat) + out.bp());
					played.put(seat, played.get(seat) + 1);
					if (out.forfeited() || out.disconnected()) {
						forfeits.put(seat, forfeits.get(seat) + 1);
					}
				}
			}
		}
		for (Integer seat : abandoned) {
			if (uniqueSeats.contains(seat)) {
				sumPoints.put(seat, 0);
				sumEx.put(seat, 0);
				sumBp.put(seat, 0);
				forfeits.put(seat, Math.max(forfeits.get(seat), Math.max(1, stageCount)));
			}
		}

		final List<Integer> order = new ArrayList<>(uniqueSeats);
		order.sort((a, b) -> {
			final boolean aAb = abandoned.contains(a);
			final boolean bAb = abandoned.contains(b);
			if (aAb != bAb) return aAb ? 1 : -1;
			if (aAb && bAb) return Integer.compare(a, b);
			int cmp = Integer.compare(sumPoints.get(b), sumPoints.get(a));
			if (cmp != 0) return cmp;
			cmp = Integer.compare(sumEx.get(b), sumEx.get(a));
			if (cmp != 0) return cmp;
			cmp = Integer.compare(sumBp.get(a), sumBp.get(b));
			if (cmp != 0) return cmp;
			return Integer.compare(a, b);
		});

		final List<StandingRow> rows = new ArrayList<>(order.size());
		int rank = 1;
		for (int idx = 0; idx < order.size(); idx++) {
			final int seat = order.get(idx);
			if (idx > 0) {
				final int prev = order.get(idx - 1);
				final boolean same = (abandoned.contains(seat) && abandoned.contains(prev))
						|| (!abandoned.contains(seat) && !abandoned.contains(prev)
								&& sumPoints.get(seat).equals(sumPoints.get(prev))
								&& sumEx.get(seat).equals(sumEx.get(prev))
								&& sumBp.get(seat).equals(sumBp.get(prev)));
				if (!same) {
					rank = idx + 1;
				}
			}
			rows.add(new StandingRow(
					seat,
					rank,
					sumPoints.get(seat),
					sumEx.get(seat),
					sumBp.get(seat),
					played.get(seat),
					forfeits.get(seat)));
		}
		return List.copyOf(rows);
	}

	/**
	 * Rewrites only {@code abandonedSeatIndex}'s outcome in a prior settled stage to 0 pts / 0 EX /
	 * forfeited while leaving all other seats' locked historical scores, ranks, and points untouched.
	 */
	public static StageSettlement zeroSeatOutcomeInSettlement(StageSettlement stage, int abandonedSeatIndex) {
		if (stage == null) {
			return null;
		}
		final List<SeatStageOutcome> updated = new ArrayList<>(stage.bySeat().size());
		final int lastRank = Math.max(1, stage.bySeat().size());
		for (SeatStageOutcome out : stage.bySeat()) {
			if (out.seatIndex() == abandonedSeatIndex) {
				updated.add(new SeatStageOutcome(
						out.seatIndex(), 0, 0, lastRank, 0, true, out.disconnected()));
			} else {
				updated.add(out);
			}
		}
		return new StageSettlement(stage.stageIndex(), stage.totalNotes(), List.copyOf(updated));
	}

	public static int pointsForRank(int rank) {
		if (rank <= 0 || rank > TIER_POINTS.length) {
			return 0;
		}
		return TIER_POINTS[rank - 1];
	}
}
