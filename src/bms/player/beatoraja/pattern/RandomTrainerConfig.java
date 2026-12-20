package bms.player.beatoraja.pattern;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import bms.model.Mode;
import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.Validatable;

/**
 * Per-player Random Trainer and Practice Training configuration (LibGDX JSON-serializable).
 *
 * <p>All defaults are inactive so existing profiles lacking {@code randomTrainer} preserve
 * 100% standard gameplay, scoring, replay, and IR behavior.
 */
public final class RandomTrainerConfig implements Validatable {

	public enum ArrangementMode {
		OFF,
		MANUAL_FIXED,
		CONSTRAINED_RANDOM
	}

	public enum ManualIrPolicy {
		BLOCK_IR,
		ALLOW_IR
	}

	public record ExtractedPermutation(int[] permutation, boolean includeScratch) {
		public ExtractedPermutation {
			permutation = permutation != null ? permutation.clone() : null;
		}

		@Override
		public int[] permutation() {
			return permutation != null ? permutation.clone() : null;
		}
	}

	public static final ManualIrPolicy DEFAULT_MANUAL_IR_POLICY = ManualIrPolicy.ALLOW_IR;
	public static final ManualIrPolicy DEFAULT_CONSTRAINED_IR_POLICY = ManualIrPolicy.ALLOW_IR;
	public static final boolean DEFAULT_CONSTRAINED_AS_TRAINING = false;
	public static final int SPEED_MIN = 50;
	public static final int SPEED_MAX = 200;
	public static final int SPEED_DEFAULT = 100;
	public static final int MAX_RECENT_PATTERNS = 10;

	private static final int MAX_LANE_COUNT = 64;
	private static final int JUDGE_RANK_MAX = 1000;
	private static final int BACKTRACK_NODE_BUDGET = 200_000;
	private static final int[] POPN5_COLOR_GROUPS = { 0, 1, 2, 1, 0 };
	private static final int[] POPN9_COLOR_GROUPS = { 0, 1, 2, 3, 4, 3, 2, 1, 0 };
	private static final int[] OCTAVE_COLOR_GROUPS = { 0, 1, 0, 1, 0, 0, 1, 0, 1, 0, 1, 0 };

	private ArrangementMode arrangementMode = ArrangementMode.OFF;
	private ArrangementMode arrangementMode1P;
	private ArrangementMode arrangementMode2P;
	private int[] fixedLanes1P;
	private int[] fixedLanes2P;
	private boolean includeScratch;
	private boolean sameColor1P;
	private boolean sameColor2P;
	private boolean groupColor1P;
	private boolean groupColor2P;
	private boolean lockRandom1P;
	private boolean lockRandom2P;
	private boolean pendingManualOnce1P;
	private boolean pendingManualOnce2P;
	private transient long manualOnceVersion1P;
	private transient long manualOnceVersion2P;
	private int[] lockedPositions1P;
	private int[] lockedPositions2P;
	private int maxOriginalPositions = -1;
	private int trainingSpeedPercent = SPEED_DEFAULT;
	private int trainingJudgeRank = -1;
	private ManualIrPolicy manualIrPolicy;
	private ManualIrPolicy constrainedIrPolicy;
	private Boolean constrainedAsTraining;
	private int[][] recentPatterns1P = new int[0][];
	private int[][] recentPatterns2P = new int[0][];

	public RandomTrainerConfig() {
	}

	public ArrangementMode getArrangementMode() {
		return arrangementMode != null ? arrangementMode : ArrangementMode.OFF;
	}

	public void setArrangementMode(ArrangementMode arrangementMode) {
		this.arrangementMode = arrangementMode != null ? arrangementMode : ArrangementMode.OFF;
	}

	public ArrangementMode getArrangementMode1P() {
		return arrangementMode1P;
	}

	public void setArrangementMode1P(ArrangementMode arrangementMode1P) {
		this.arrangementMode1P = arrangementMode1P;
	}

	public ArrangementMode getArrangementMode2P() {
		return arrangementMode2P;
	}

	public void setArrangementMode2P(ArrangementMode arrangementMode2P) {
		this.arrangementMode2P = arrangementMode2P;
	}

	public ArrangementMode getArrangementMode(int player) {
		final ArrangementMode override = player == 1 ? arrangementMode2P : arrangementMode1P;
		return override != null ? override : getArrangementMode();
	}

	public void setArrangementMode(int player, ArrangementMode mode) {
		if (player == 1) {
			arrangementMode2P = mode;
		} else {
			arrangementMode1P = mode;
		}
	}

	public int[] getFixedLanes1P() {
		return fixedLanes1P != null ? fixedLanes1P.clone() : null;
	}

	public void setFixedLanes1P(int[] fixedLanes1P) {
		this.fixedLanes1P = fixedLanes1P != null ? fixedLanes1P.clone() : null;
	}

	public int[] getFixedLanes2P() {
		return fixedLanes2P != null ? fixedLanes2P.clone() : null;
	}

	public void setFixedLanes2P(int[] fixedLanes2P) {
		this.fixedLanes2P = fixedLanes2P != null ? fixedLanes2P.clone() : null;
	}

	public int[] getFixedLanes(int player) {
		return player == 1 ? getFixedLanes2P() : getFixedLanes1P();
	}

	public void setFixedLanes(int player, int[] lanes) {
		if (player == 1) {
			setFixedLanes2P(lanes);
		} else {
			setFixedLanes1P(lanes);
		}
	}

	public boolean isIncludeScratch() {
		return includeScratch;
	}

	public void setIncludeScratch(boolean includeScratch) {
		this.includeScratch = includeScratch;
	}

	public boolean isSameColor1P() {
		return sameColor1P;
	}

	public void setSameColor1P(boolean sameColor1P) {
		this.sameColor1P = sameColor1P;
	}

	public boolean isSameColor2P() {
		return sameColor2P;
	}

	public void setSameColor2P(boolean sameColor2P) {
		this.sameColor2P = sameColor2P;
	}

	public boolean isSameColor(int player) {
		return player == 1 ? sameColor2P : sameColor1P;
	}

	public void setSameColor(int player, boolean sameColor) {
		if (player == 1) {
			sameColor2P = sameColor;
		} else {
			sameColor1P = sameColor;
		}
	}

	public boolean isGroupColor1P() {
		return groupColor1P;
	}

	public void setGroupColor1P(boolean groupColor1P) {
		this.groupColor1P = groupColor1P;
	}

	public boolean isGroupColor2P() {
		return groupColor2P;
	}

	public void setGroupColor2P(boolean groupColor2P) {
		this.groupColor2P = groupColor2P;
	}

	public boolean isGroupColor(int player) {
		return player == 1 ? groupColor2P : groupColor1P;
	}

	public void setGroupColor(int player, boolean groupColor) {
		if (player == 1) {
			groupColor2P = groupColor;
		} else {
			groupColor1P = groupColor;
		}
	}

	public boolean isLockRandom1P() {
		return lockRandom1P;
	}

	public void setLockRandom1P(boolean lockRandom1P) {
		this.lockRandom1P = lockRandom1P;
	}

	public boolean isLockRandom2P() {
		return lockRandom2P;
	}

	public void setLockRandom2P(boolean lockRandom2P) {
		this.lockRandom2P = lockRandom2P;
	}

	public boolean isLockRandom(int player) {
		return player == 1 ? lockRandom2P : lockRandom1P;
	}

	public void setLockRandom(int player, boolean lockRandom) {
		if (player == 1) {
			lockRandom2P = lockRandom;
		} else {
			lockRandom1P = lockRandom;
		}
	}

	public boolean isPendingManualOnce1P() {
		return pendingManualOnce1P;
	}

	public void setPendingManualOnce1P(boolean pendingManualOnce1P) {
		this.pendingManualOnce1P = pendingManualOnce1P;
		if (pendingManualOnce1P) {
			this.manualOnceVersion1P++;
		}
	}

	public boolean isPendingManualOnce2P() {
		return pendingManualOnce2P;
	}

	public void setPendingManualOnce2P(boolean pendingManualOnce2P) {
		this.pendingManualOnce2P = pendingManualOnce2P;
		if (pendingManualOnce2P) {
			this.manualOnceVersion2P++;
		}
	}

	public boolean isPendingManualOnce(int player) {
		return player == 1 ? pendingManualOnce2P : pendingManualOnce1P;
	}

	public void setPendingManualOnce(int player, boolean pendingManualOnce) {
		if (player == 1) {
			setPendingManualOnce2P(pendingManualOnce);
		} else {
			setPendingManualOnce1P(pendingManualOnce);
		}
	}

	public long getManualOnceVersion1P() {
		return manualOnceVersion1P;
	}

	public long getManualOnceVersion2P() {
		return manualOnceVersion2P;
	}

	public long getManualOnceVersion(int player) {
		return player == 1 ? manualOnceVersion2P : manualOnceVersion1P;
	}

	public int[] getLockedPositions1P() {
		return lockedPositions1P != null ? lockedPositions1P.clone() : null;
	}

	public void setLockedPositions1P(int[] lockedPositions1P) {
		this.lockedPositions1P = lockedPositions1P != null ? lockedPositions1P.clone() : null;
	}

	public int[] getLockedPositions2P() {
		return lockedPositions2P != null ? lockedPositions2P.clone() : null;
	}

	public void setLockedPositions2P(int[] lockedPositions2P) {
		this.lockedPositions2P = lockedPositions2P != null ? lockedPositions2P.clone() : null;
	}

	public int[] getLockedPositions(int player) {
		return player == 1 ? getLockedPositions2P() : getLockedPositions1P();
	}

	public void setLockedPositions(int player, int[] locked) {
		if (player == 1) {
			setLockedPositions2P(locked);
		} else {
			setLockedPositions1P(locked);
		}
	}

	public int getMaxOriginalPositions() {
		return maxOriginalPositions;
	}

	public void setMaxOriginalPositions(int maxOriginalPositions) {
		this.maxOriginalPositions = maxOriginalPositions < 0 ? -1 : maxOriginalPositions;
	}

	public int getTrainingSpeedPercent() {
		return clampSpeed(trainingSpeedPercent);
	}

	public void setTrainingSpeedPercent(int trainingSpeedPercent) {
		this.trainingSpeedPercent = clampSpeed(trainingSpeedPercent);
	}

	public int getTrainingJudgeRank() {
		return clampJudgeRank(trainingJudgeRank);
	}

	public void setTrainingJudgeRank(int trainingJudgeRank) {
		this.trainingJudgeRank = clampJudgeRank(trainingJudgeRank);
	}

	public ManualIrPolicy getManualIrPolicy() {
		return manualIrPolicy;
	}

	public void setManualIrPolicy(ManualIrPolicy manualIrPolicy) {
		this.manualIrPolicy = manualIrPolicy;
	}

	public ManualIrPolicy getEffectiveManualIrPolicy() {
		return manualIrPolicy != null ? manualIrPolicy : DEFAULT_MANUAL_IR_POLICY;
	}

	public ManualIrPolicy getConstrainedIrPolicy() {
		return constrainedIrPolicy;
	}

	public void setConstrainedIrPolicy(ManualIrPolicy constrainedIrPolicy) {
		this.constrainedIrPolicy = constrainedIrPolicy;
	}

	public ManualIrPolicy getEffectiveConstrainedIrPolicy() {
		return constrainedIrPolicy != null ? constrainedIrPolicy : DEFAULT_CONSTRAINED_IR_POLICY;
	}

	public Boolean getConstrainedAsTraining() {
		return constrainedAsTraining;
	}

	public void setConstrainedAsTraining(Boolean constrainedAsTraining) {
		this.constrainedAsTraining = constrainedAsTraining;
	}

	public boolean isConstrainedTreatedAsTraining() {
		return constrainedAsTraining != null ? constrainedAsTraining : DEFAULT_CONSTRAINED_AS_TRAINING;
	}

	public void recordRecentPattern(int player, int[] pattern) {
		if (pattern == null || pattern.length == 0 || pattern.length > MAX_LANE_COUNT
				|| !FixedLaneShuffleModifier.isValidPermutation(pattern, pattern.length)) {
			return;
		}
		final int[][] current = player == 1 ? recentPatterns2P : recentPatterns1P;
		final List<int[]> updated = new ArrayList<>(MAX_RECENT_PATTERNS);
		updated.add(pattern.clone());
		if (current != null) {
			for (int[] existing : current) {
				if (updated.size() >= MAX_RECENT_PATTERNS) {
					break;
				}
				if (existing != null && existing.length > 0 && existing.length <= MAX_LANE_COUNT
						&& FixedLaneShuffleModifier.isValidPermutation(existing, existing.length)
						&& !Arrays.equals(existing, pattern)) {
					updated.add(existing.clone());
				}
			}
		}
		final int[][] next = updated.toArray(int[][]::new);
		if (player == 1) {
			recentPatterns2P = next;
		} else {
			recentPatterns1P = next;
		}
	}

	public List<int[]> getRecentPatterns(int player) {
		final int[][] current = player == 1 ? recentPatterns2P : recentPatterns1P;
		if (current == null || current.length == 0) {
			return List.of();
		}
		final List<int[]> out = new ArrayList<>(Math.min(current.length, MAX_RECENT_PATTERNS));
		for (int[] entry : current) {
			if (out.size() >= MAX_RECENT_PATTERNS) {
				break;
			}
			if (entry != null && entry.length > 0 && entry.length <= MAX_LANE_COUNT
					&& FixedLaneShuffleModifier.isValidPermutation(entry, entry.length)) {
				out.add(entry.clone());
			}
		}
		return Collections.unmodifiableList(out);
	}

	public boolean isTrainingActive() {
		return getTrainingSpeedPercent() != SPEED_DEFAULT || getTrainingJudgeRank() >= 0;
	}

	public boolean isArrangementActive() {
		return getArrangementMode(0) != ArrangementMode.OFF || getArrangementMode(1) != ArrangementMode.OFF;
	}

	public boolean isDefaultInactive() {
		return !isArrangementActive() && !isTrainingActive();
	}

	@Override
	public boolean validate() {
		if (arrangementMode == null) {
			arrangementMode = ArrangementMode.OFF;
		}
		fixedLanes1P = sanitizePermutation(fixedLanes1P);
		fixedLanes2P = sanitizePermutation(fixedLanes2P);
		lockedPositions1P = sanitizeLockedPositions(lockedPositions1P);
		lockedPositions2P = sanitizeLockedPositions(lockedPositions2P);
		if (!lockRandom1P) {
			pendingManualOnce1P = false;
		}
		if (!lockRandom2P) {
			pendingManualOnce2P = false;
		}
		if (maxOriginalPositions < 0) {
			maxOriginalPositions = -1;
		}
		trainingSpeedPercent = clampSpeed(trainingSpeedPercent);
		trainingJudgeRank = clampJudgeRank(trainingJudgeRank);
		recentPatterns1P = sanitizeRecentPatterns(recentPatterns1P);
		recentPatterns2P = sanitizeRecentPatterns(recentPatterns2P);
		return true;
	}

	public RandomTrainerConfig copy() {
		final RandomTrainerConfig c = new RandomTrainerConfig();
		c.arrangementMode = getArrangementMode();
		c.arrangementMode1P = this.arrangementMode1P;
		c.arrangementMode2P = this.arrangementMode2P;
		c.fixedLanes1P = getFixedLanes1P();
		c.fixedLanes2P = getFixedLanes2P();
		c.includeScratch = this.includeScratch;
		c.sameColor1P = this.sameColor1P;
		c.sameColor2P = this.sameColor2P;
		c.groupColor1P = this.groupColor1P;
		c.groupColor2P = this.groupColor2P;
		c.lockRandom1P = this.lockRandom1P;
		c.lockRandom2P = this.lockRandom2P;
		c.pendingManualOnce1P = this.pendingManualOnce1P;
		c.pendingManualOnce2P = this.pendingManualOnce2P;
		c.manualOnceVersion1P = this.manualOnceVersion1P;
		c.manualOnceVersion2P = this.manualOnceVersion2P;
		c.lockedPositions1P = getLockedPositions1P();
		c.lockedPositions2P = getLockedPositions2P();
		c.maxOriginalPositions = this.maxOriginalPositions;
		c.trainingSpeedPercent = getTrainingSpeedPercent();
		c.trainingJudgeRank = getTrainingJudgeRank();
		c.manualIrPolicy = this.manualIrPolicy;
		c.constrainedIrPolicy = this.constrainedIrPolicy;
		c.constrainedAsTraining = this.constrainedAsTraining;
		c.recentPatterns1P = clonePatternHistory(this.recentPatterns1P);
		c.recentPatterns2P = clonePatternHistory(this.recentPatterns2P);
		return c;
	}

	/**
	 * Deterministically generates a strict bijection over {@code 0..laneCount-1} honoring all
	 * non-negative {@code lockedPositions[i]} entries and optional {@code maxOriginalPositions}
	 * fixed-point upper bound ({@code perm[i] == i}).
	 */
	public static int[] generateConstrainedPermutation(
			int laneCount,
			int[] lockedPositions,
			int maxOriginalPositions,
			long seed) {
		return generateConstrainedPermutation(laneCount, lockedPositions, maxOriginalPositions, null, seed);
	}

	/**
	 * Deterministically generates a strict bijection over {@code 0..laneCount-1} honoring
	 * {@code lockedPositions}, {@code maxOriginalPositions}, and optional {@code colorGroups}
	 * (requiring {@code colorGroups[perm[i]] == colorGroups[i]}). Returns {@code null} on invalid
	 * locks or unsatisfiable constraints within a bounded backtracking budget.
	 */
	public static int[] generateConstrainedPermutation(
			int laneCount,
			int[] lockedPositions,
			int maxOriginalPositions,
			int[] colorGroups,
			long seed) {
		if (laneCount <= 0 || laneCount > MAX_LANE_COUNT) {
			return null;
		}
		if (colorGroups != null && colorGroups.length != laneCount) {
			return null;
		}
		final int[] perm = new int[laneCount];
		Arrays.fill(perm, -1);
		final boolean[] used = new boolean[laneCount];
		int fixedCount = 0;

		if (lockedPositions != null) {
			for (int i = 0; i < lockedPositions.length; i++) {
				final int lockedVal = lockedPositions[i];
				if (lockedVal < 0) {
					continue;
				}
				if (i >= laneCount || lockedVal >= laneCount || used[lockedVal]) {
					return null;
				}
				if (colorGroups != null && colorGroups[lockedVal] != colorGroups[i]) {
					return null;
				}
				perm[i] = lockedVal;
				used[lockedVal] = true;
				if (lockedVal == i) {
					fixedCount++;
				}
			}
		}

		if (maxOriginalPositions >= 0 && fixedCount > maxOriginalPositions) {
			return null;
		}

		// Partition free slots and values by color group (single group 0 when colorGroups == null).
		final Map<Integer, List<Integer>> slotsByGroup = new LinkedHashMap<>();
		final Map<Integer, List<Integer>> valsByGroup = new LinkedHashMap<>();
		int totalFree = 0;
		int selfEligibleTotal = 0;
		for (int i = 0; i < laneCount; i++) {
			final int g = colorGroups != null ? colorGroups[i] : 0;
			if (perm[i] < 0) {
				slotsByGroup.computeIfAbsent(g, k -> new ArrayList<>()).add(i);
				totalFree++;
				if (!used[i]) {
					selfEligibleTotal++;
				}
			}
			if (!used[i]) {
				valsByGroup.computeIfAbsent(g, k -> new ArrayList<>()).add(i);
			}
		}

		if (totalFree == 0) {
			return perm;
		}

		// Verify every group has matching free slot and free value counts, and count forced singleton fixed points.
		int forcedFixed = 0;
		for (var entry : slotsByGroup.entrySet()) {
			final List<Integer> gSlots = entry.getValue();
			final List<Integer> gVals = valsByGroup.get(entry.getKey());
			if (gVals == null || gVals.size() != gSlots.size()) {
				return null;
			}
			if (gSlots.size() == 1 && gSlots.get(0).equals(gVals.get(0))) {
				forcedFixed++;
			}
		}
		if (maxOriginalPositions >= 0 && fixedCount + forcedFixed > maxOriginalPositions) {
			return null;
		}

		final java.util.Random rng = new java.util.Random(seed);
		final int allowedExtraFixed = maxOriginalPositions < 0 ? laneCount : (maxOriginalPositions - fixedCount);

		// Fast O(N) path when the fixed-point limit cannot possibly be exceeded; shuffle each color group independently.
		if (selfEligibleTotal <= allowedExtraFixed) {
			for (var entry : slotsByGroup.entrySet()) {
				final List<Integer> gSlots = entry.getValue();
				final List<Integer> gVals = valsByGroup.get(entry.getKey());
				final int[] vals = new int[gVals.size()];
				for (int i = 0; i < vals.length; i++) {
					vals[i] = gVals.get(i);
				}
				shuffle(vals, rng);
				for (int i = 0; i < vals.length; i++) {
					perm[gSlots.get(i)] = vals[i];
				}
			}
			return perm;
		}

		// Order groups smallest-first (MRV), and within each group place self-eligible slots first.
		final List<Integer> orderedGroups = new ArrayList<>(slotsByGroup.keySet());
		orderedGroups.sort((a, b) -> Integer.compare(slotsByGroup.get(a).size(), slotsByGroup.get(b).size()));

		final int[] order = new int[totalFree];
		final int[] available = new int[totalFree];
		final int[] slotGroupEnd = new int[totalFree];
		int pos = 0;
		for (int g : orderedGroups) {
			final List<Integer> gSlots = slotsByGroup.get(g);
			final List<Integer> gVals = valsByGroup.get(g);
			final int groupStart = pos;
			final int groupEnd = groupStart + gSlots.size();
			for (int s : gSlots) {
				if (!used[s]) {
					order[pos++] = s;
				}
			}
			for (int s : gSlots) {
				if (used[s]) {
					order[pos++] = s;
				}
			}
			for (int i = 0; i < gVals.size(); i++) {
				available[groupStart + i] = gVals.get(i);
				slotGroupEnd[groupStart + i] = groupEnd;
			}
		}

		final boolean[] availUsed = new boolean[totalFree];
		final int[] budget = { BACKTRACK_NODE_BUDGET };

		if (backtrack(perm, order, slotGroupEnd, colorGroups, 0, available, availUsed,
				fixedCount, maxOriginalPositions, rng, budget)) {
			return perm;
		}
		return null;
	}

	private static boolean backtrack(
			int[] perm,
			int[] order,
			int[] slotGroupEnd,
			int[] colorGroups,
			int depth,
			int[] available,
			boolean[] availUsed,
			int fixedSoFar,
			int maxOriginal,
			java.util.Random rng,
			int[] budget) {
		if (depth == order.length) {
			return true;
		}
		if (budget[0] <= 0) {
			return false;
		}
		budget[0]--;

		final int slot = order[depth];
		final int slotColor = colorGroups != null ? colorGroups[slot] : 0;
		final int groupEnd = slotGroupEnd[depth];
		final int remainingInGroup = groupEnd - depth;

		// Find start of this color group's contiguous range in available[].
		int groupStart = depth;
		while (groupStart > 0 && slotGroupEnd[groupStart - 1] == groupEnd) {
			groupStart--;
		}

		final int[] candidates = new int[remainingInGroup];
		int count = 0;
		for (int i = groupStart; i < groupEnd; i++) {
			if (availUsed[i]) {
				continue;
			}
			final int val = available[i];
			if (colorGroups != null && colorGroups[val] != slotColor) {
				continue;
			}
			if (val == slot && maxOriginal >= 0 && fixedSoFar >= maxOriginal) {
				continue;
			}
			candidates[count++] = i;
		}
		if (count == 0) {
			return false;
		}

		for (int i = count - 1; i > 0; i--) {
			int j = rng.nextInt(i + 1);
			int tmp = candidates[i];
			candidates[i] = candidates[j];
			candidates[j] = tmp;
		}

		for (int c = 0; c < count; c++) {
			final int idx = candidates[c];
			final int val = available[idx];
			final int nextFixed = fixedSoFar + (val == slot ? 1 : 0);

			// Lookahead prune when 1 slot remains in this group and no further fixed points are allowed.
			if (remainingInGroup == 2 && maxOriginal >= 0 && nextFixed >= maxOriginal) {
				final int lastSlot = order[depth + 1];
				int lastVal = -1;
				for (int i = groupStart; i < groupEnd; i++) {
					if (!availUsed[i] && i != idx) {
						lastVal = available[i];
						break;
					}
				}
				if (lastVal == lastSlot) {
					continue;
				}
			}

			perm[slot] = val;
			availUsed[idx] = true;
			if (backtrack(perm, order, slotGroupEnd, colorGroups, depth + 1, available, availUsed,
					nextFixed, maxOriginal, rng, budget)) {
				return true;
			}
			availUsed[idx] = false;
			perm[slot] = -1;
		}
		return false;
	}

	/**
	 * Returns per-key color group IDs for {@code (mode, player, includeScratch)} matching
	 * {@link FixedLaneShuffleModifier#expectedKeyCount(Mode, int, boolean)}.
	 */
	public static int[] keyColorGroups(Mode mode, int player, boolean includeScratch) {
		final int count = FixedLaneShuffleModifier.expectedKeyCount(mode, player, includeScratch);
		if (count <= 0) {
			return new int[0];
		}
		final int[] groups = new int[count];
		final int keysPerSide = mode.key / mode.player;
		final int startKey = keysPerSide * player;
		int out = 0;
		int playable = 0;
		for (int i = startKey; i < startKey + keysPerSide; i++) {
			final boolean isScratch = mode.isScratchKey(i);
			if (isScratch && !includeScratch) {
				continue;
			}
			if (isScratch) {
				groups[out++] = 2;
			} else {
				groups[out++] = switch (mode) {
					case BEAT_5K, BEAT_7K, BEAT_10K, BEAT_14K -> playable % 2;
					case POPN_5K -> POPN5_COLOR_GROUPS[playable % POPN5_COLOR_GROUPS.length];
					case POPN_9K -> POPN9_COLOR_GROUPS[playable % POPN9_COLOR_GROUPS.length];
					case KEYBOARD_24K, KEYBOARD_24K_DOUBLE -> OCTAVE_COLOR_GROUPS[playable % OCTAVE_COLOR_GROUPS.length];
					default -> playable % 2;
				};
				playable++;
			}
		}
		return groups;
	}

	/**
	 * Generates a permutation preserving the screen-order color signature of {@code baseOrder}
	 * ({@code slotColors[i] = keyColors[baseOrder[i]]}) while honoring every pinned key in
	 * {@code lockedPositions}.
	 */
	public static int[] generateGroupPermutation(
			int[] baseOrder,
			int[] lockedPositions,
			int[] keyColors,
			long seed) {
		if (baseOrder == null || baseOrder.length == 0 || baseOrder.length > MAX_LANE_COUNT
				|| !FixedLaneShuffleModifier.isValidPermutation(baseOrder, baseOrder.length)
				|| keyColors == null || keyColors.length != baseOrder.length) {
			return null;
		}
		final int n = baseOrder.length;
		final int[] workingBase = baseOrder.clone();
		final int[] slotLocks = new int[n];
		Arrays.fill(slotLocks, -1);
		final boolean[] pinnedSlot = new boolean[n];
		final boolean[] usedLockVal = new boolean[n];

		if (lockedPositions != null) {
			for (int i = 0; i < lockedPositions.length; i++) {
				final int wanted = lockedPositions[i];
				if (wanted < 0) {
					continue;
				}
				if (i >= n || wanted >= n || usedLockVal[wanted]) {
					return null;
				}
				usedLockVal[wanted] = true;
				pinnedSlot[i] = true;
			}
			for (int i = 0; i < n; i++) {
				if (!pinnedSlot[i]) {
					continue;
				}
				final int wanted = lockedPositions[i];
				if (workingBase[i] != wanted) {
					int found = -1;
					for (int j = 0; j < n; j++) {
						if (workingBase[j] == wanted) {
							found = j;
							break;
						}
					}
					if (found < 0 || pinnedSlot[found]) {
						return null;
					}
					if (keyColors[workingBase[i]] != keyColors[wanted]) {
						return null;
					}
					final int tmp = workingBase[i];
					workingBase[i] = workingBase[found];
					workingBase[found] = tmp;
				}
				slotLocks[i] = i;
			}
		}

		final int[] slotColors = new int[n];
		for (int i = 0; i < n; i++) {
			slotColors[i] = keyColors[workingBase[i]];
		}
		final int[] srcPerm = generateConstrainedPermutation(n, slotLocks, -1, slotColors, seed);
		if (srcPerm == null) {
			return null;
		}
		final int[] next = new int[n];
		for (int i = 0; i < n; i++) {
			next[i] = workingBase[srcPerm[i]];
		}
		if (!FixedLaneShuffleModifier.isValidPermutation(next, n)) {
			return null;
		}
		if (lockedPositions != null) {
			for (int i = 0; i < lockedPositions.length; i++) {
				if (lockedPositions[i] >= 0 && next[i] != lockedPositions[i]) {
					return null;
				}
			}
		}
		return next;
	}

	/**
	 * Moves an unlocked key from {@code fromSlot} to {@code toSlot}, shifting only unlocked
	 * neighbors while keeping every locked slot strictly stationary. Returns {@code null} if
	 * {@code fromSlot} is locked or inputs are invalid.
	 */
	public static int[] moveLaneSkipLocked(int[] current, int[] locks, int fromSlot, int toSlot) {
		if (current == null || current.length == 0 || current.length > MAX_LANE_COUNT
				|| !FixedLaneShuffleModifier.isValidPermutation(current, current.length)) {
			return null;
		}
		final int n = current.length;
		if (fromSlot < 0 || fromSlot >= n || toSlot < 0 || toSlot >= n) {
			return null;
		}
		if (locks != null && fromSlot < locks.length && locks[fromSlot] >= 0) {
			return null;
		}
		if (fromSlot == toSlot) {
			return current.clone();
		}
		final List<Integer> unlockedSlots = new ArrayList<>(n);
		final List<Integer> unlockedVals = new ArrayList<>(n);
		int fromUnlockedIdx = -1;
		for (int i = 0; i < n; i++) {
			final boolean isLocked = locks != null && i < locks.length && locks[i] >= 0;
			if (!isLocked) {
				if (i == fromSlot) {
					fromUnlockedIdx = unlockedSlots.size();
				}
				unlockedSlots.add(i);
				unlockedVals.add(current[i]);
			}
		}
		if (fromUnlockedIdx < 0) {
			return null;
		}

		final boolean toLocked = locks != null && toSlot < locks.length && locks[toSlot] >= 0;
		final int targetUnlockedIdx;
		if (!toLocked) {
			targetUnlockedIdx = unlockedSlots.indexOf(toSlot);
		} else if (toSlot > fromSlot) {
			int idx = 0;
			for (int u = 0; u < unlockedSlots.size(); u++) {
				if (unlockedSlots.get(u) < toSlot) {
					idx = u;
				}
			}
			targetUnlockedIdx = idx;
		} else {
			int idx = unlockedSlots.size() - 1;
			for (int u = 0; u < unlockedSlots.size(); u++) {
				if (unlockedSlots.get(u) > toSlot) {
					idx = u;
					break;
				}
			}
			targetUnlockedIdx = idx;
		}
		if (targetUnlockedIdx < 0) {
			return null;
		}

		final int movingVal = unlockedVals.remove(fromUnlockedIdx);
		unlockedVals.add(targetUnlockedIdx, movingVal);

		final int[] next = current.clone();
		for (int u = 0; u < unlockedSlots.size(); u++) {
			next[unlockedSlots.get(u)] = unlockedVals.get(u);
		}
		return next;
	}

	/**
	 * Mirrors lock slot positions across {@code 0..laneCount-1} while preserving pinned key IDs
	 * ({@code newLocks[laneCount - 1 - i] = oldLocks[i]}). Returns {@code null} if no lock is set.
	 */
	public static int[] mirrorLocks(int[] locks, int laneCount) {
		if (locks == null || laneCount <= 0 || laneCount > MAX_LANE_COUNT) {
			return null;
		}
		final int[] mirrored = new int[laneCount];
		Arrays.fill(mirrored, -1);
		boolean any = false;
		final int limit = Math.min(locks.length, laneCount);
		for (int i = 0; i < limit; i++) {
			final int v = locks[i];
			if (v >= 0 && v < laneCount) {
				mirrored[laneCount - 1 - i] = v;
				any = true;
			}
		}
		return any ? mirrored : null;
	}

	/** Returns the mirror permutation {@code {n-1, ..., 0}}, or {@code null} if {@code laneCount} is invalid. */
	public static int[] mirrorPermutation(int laneCount) {
		if (laneCount <= 0 || laneCount > MAX_LANE_COUNT) {
			return null;
		}
		final int[] perm = new int[laneCount];
		for (int i = 0; i < laneCount; i++) {
			perm[i] = laneCount - 1 - i;
		}
		return perm;
	}

	/** Returns the cyclic shift permutation {@code perm[i] = Math.floorMod(i + shift, laneCount)}. */
	public static int[] shiftPermutation(int laneCount, int shift) {
		if (laneCount <= 0 || laneCount > MAX_LANE_COUNT) {
			return null;
		}
		final int[] perm = new int[laneCount];
		for (int i = 0; i < laneCount; i++) {
			perm[i] = Math.floorMod(i + shift, laneCount);
		}
		return perm;
	}

	/**
	 * Extracts the exact lane permutation produced by standard lane-unit options
	 * ({@code IDENTITY}, {@code MIRROR}/{@code MIRROR_EX}, {@code ROTATE}/{@code ROTATE_EX},
	 * {@code RANDOM}/{@code RANDOM_EX}, {@code CROSS}) for {@code (mode, player, randomOption, seed)}.
	 * Returns {@code null} for per-note options ({@code S-RAN}, {@code H-RAN}, {@code SPIRAL}, etc.)
	 * or invalid inputs.
	 */
	public static ExtractedPermutation extractStandardRandomPermutation(
			Mode mode, int player, int randomOption, long seed) {
		return extractStandardRandomPermutation(mode, player, randomOption, seed, null);
	}

	public static ExtractedPermutation extractStandardRandomPermutation(
			Mode mode, int player, int randomOption, long seed, String randomAlgorithm) {
		if (mode == null || player < 0 || player >= mode.player) {
			return null;
		}
		final Random[] validOptions = (mode == Mode.POPN_5K || mode == Mode.POPN_9K)
				? Random.OPTION_PMS : Random.OPTION_GENERAL;
		if (randomOption < 0 || randomOption >= validOptions.length) {
			return null;
		}
		final Random opt = validOptions[randomOption];
		final boolean includeScratch = opt.isScratchLaneModify;
		final int n = FixedLaneShuffleModifier.expectedKeyCount(mode, player, includeScratch);
		if (n <= 0) {
			return null;
		}
		switch (opt) {
			case IDENTITY -> {
				final int[] id = new int[n];
				for (int i = 0; i < n; i++) id[i] = i;
				return new ExtractedPermutation(id, false);
			}
			case MIRROR, MIRROR_EX -> {
				return new ExtractedPermutation(mirrorPermutation(n), includeScratch);
			}
			case ROTATE, ROTATE_EX -> {
				if (seed < 0 || n < 2) {
					return null;
				}
				final java.util.Random rand = new java.util.Random(seed);
				final boolean inc = rand.nextInt(2) == 1;
				final int start = rand.nextInt(n - 1) + (inc ? 1 : 0);
				final int[] perm = new int[n];
				for (int lane = 0, rlane = start; lane < n; lane++) {
					perm[lane] = rlane;
					rlane = inc ? (rlane + 1) % n : (rlane + n - 1) % n;
				}
				return new ExtractedPermutation(perm, includeScratch);
			}
			case RANDOM, RANDOM_EX -> {
				if (seed < 0) {
					return null;
				}
				if (opt == Random.RANDOM && LR2Random.isLr2Algorithm(randomAlgorithm)) {
					return new ExtractedPermutation(LR2Random.lanePermutation((int) seed, n), false);
				}
				final java.util.Random rand = new java.util.Random(seed);
				final int[] pool = new int[n];
				for (int i = 0; i < n; i++) pool[i] = i;
				int poolSize = n;
				final int[] perm = new int[n];
				for (int lane = 0; lane < n; lane++) {
					final int r = rand.nextInt(poolSize);
					perm[lane] = pool[r];
					System.arraycopy(pool, r + 1, pool, r, poolSize - r - 1);
					poolSize--;
				}
				return new ExtractedPermutation(perm, includeScratch);
			}
			case CROSS -> {
				final int[] perm = new int[n];
				for (int i = 0; i < n; i++) perm[i] = i;
				for (int i = 0; i < n / 2 - 1; i += 2) {
					perm[i] = i + 1;
					perm[i + 1] = i;
					perm[n - i - 1] = n - i - 2;
					perm[n - i - 2] = n - i - 1;
				}
				return new ExtractedPermutation(perm, false);
			}
			default -> {
				return null;
			}
		}
	}

	/**
	 * Extracts the applied lane permutation from a saved {@link ReplayData} for {@code player},
	 * preferring {@code replay.fixedLanePattern} when valid and otherwise reconstructing from
	 * {@code randomoption}/{@code randomoptionseed} (1P) or {@code randomoption2}/{@code randomoption2seed} (2P).
	 */
	public static ExtractedPermutation extractReplayPermutation(ReplayData replay, Mode mode, int player) {
		if (replay == null || mode == null || player < 0 || player >= mode.player) {
			return null;
		}
		if (replay.fixedLanePattern != null && player < replay.fixedLanePattern.length
				&& replay.fixedLanePattern[player] != null) {
			final int expected = FixedLaneShuffleModifier.expectedKeyCount(mode, player, replay.fixedLaneIncludeScratch);
			if (FixedLaneShuffleModifier.isValidPermutation(replay.fixedLanePattern[player], expected)) {
				return new ExtractedPermutation(replay.fixedLanePattern[player], replay.fixedLaneIncludeScratch);
			}
		}
		final int opt = player == 1 ? replay.randomoption2 : replay.randomoption;
		final long seed = player == 1 ? replay.randomoption2seed : replay.randomoptionseed;
		return extractStandardRandomPermutation(mode, player, opt, seed, replay.randomAlgorithm);
	}

	/**
	 * Parses a 1-based lane permutation string (e.g. {@code "1234567"} -> {@code {0,1,2,3,4,5,6}},
	 * or comma/space-separated 1-based integers for {@code expectedLength > 9}).
	 * Returns {@code null} if invalid or not a strict bijection of length {@code expectedLength}.
	 */
	public static int[] parseLaneDigits(String digits, int expectedLength) {
		if (digits == null || expectedLength <= 0 || expectedLength > MAX_LANE_COUNT) {
			return null;
		}
		final String trimmed = digits.trim();
		if (trimmed.isEmpty()) {
			return null;
		}
		final int[] perm = new int[expectedLength];
		if (expectedLength <= 9 && trimmed.indexOf(',') < 0 && trimmed.indexOf(' ') < 0) {
			if (trimmed.length() != expectedLength) {
				return null;
			}
			for (int i = 0; i < expectedLength; i++) {
				char ch = trimmed.charAt(i);
				if (ch < '1' || ch > '9') {
					return null;
				}
				perm[i] = ch - '1';
			}
			return FixedLaneShuffleModifier.isValidPermutation(perm, expectedLength) ? perm : null;
		}
		final String[] tokens = trimmed.split("[,\\s]+");
		if (tokens.length != expectedLength) {
			return null;
		}
		for (int i = 0; i < expectedLength; i++) {
			try {
				int oneBased = Integer.parseInt(tokens[i]);
				perm[i] = oneBased - 1;
			} catch (NumberFormatException e) {
				return null;
			}
		}
		return FixedLaneShuffleModifier.isValidPermutation(perm, expectedLength) ? perm : null;
	}

	/** Formats a 0-based permutation as 1-based digits (e.g. {@code "1234567"} or comma-separated for >9 lanes). */
	public static String formatLaneDigits(int[] perm) {
		if (perm == null || perm.length == 0) {
			return "";
		}
		boolean compact = perm.length <= 9;
		if (compact) {
			for (int v : perm) {
				if (v < 0 || v >= 9) {
					compact = false;
					break;
				}
			}
		}
		final StringBuilder sb = new StringBuilder(compact ? perm.length : perm.length * 3);
		for (int i = 0; i < perm.length; i++) {
			if (!compact && i > 0) {
				sb.append(',');
			}
			sb.append(perm[i] + 1);
		}
		return sb.toString();
	}

	private static int clampSpeed(int speed) {
		return Math.max(SPEED_MIN, Math.min(SPEED_MAX, speed));
	}

	private static int clampJudgeRank(int rank) {
		return rank < 0 ? -1 : Math.min(rank, JUDGE_RANK_MAX);
	}

	private static int[] sanitizePermutation(int[] perm) {
		if (perm == null || perm.length == 0 || perm.length > MAX_LANE_COUNT
				|| !FixedLaneShuffleModifier.isValidPermutation(perm, perm.length)) {
			return null;
		}
		return perm.clone();
	}

	private static int[] sanitizeLockedPositions(int[] locked) {
		if (locked == null || locked.length == 0 || locked.length > MAX_LANE_COUNT) {
			return null;
		}
		final int[] copy = locked.clone();
		for (int i = 0; i < copy.length; i++) {
			if (copy[i] < 0) {
				copy[i] = -1;
			}
		}
		return copy;
	}

	private static int[][] sanitizeRecentPatterns(int[][] patterns) {
		if (patterns == null || patterns.length == 0) {
			return new int[0][];
		}
		final List<int[]> clean = new ArrayList<>(Math.min(patterns.length, MAX_RECENT_PATTERNS));
		for (int[] entry : patterns) {
			if (clean.size() >= MAX_RECENT_PATTERNS) {
				break;
			}
			if (entry != null && entry.length > 0 && entry.length <= MAX_LANE_COUNT
					&& FixedLaneShuffleModifier.isValidPermutation(entry, entry.length)) {
				clean.add(entry.clone());
			}
		}
		return clean.toArray(int[][]::new);
	}

	private static int[][] clonePatternHistory(int[][] patterns) {
		if (patterns == null || patterns.length == 0) {
			return new int[0][];
		}
		final int[][] copy = new int[patterns.length][];
		for (int i = 0; i < patterns.length; i++) {
			copy[i] = patterns[i] != null ? patterns[i].clone() : null;
		}
		return copy;
	}

	private static void shuffle(int[] arr, java.util.Random rng) {
		for (int i = arr.length - 1; i > 0; i--) {
			int j = rng.nextInt(i + 1);
			int tmp = arr[i];
			arr[i] = arr[j];
			arr[j] = tmp;
		}
	}
}
