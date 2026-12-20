package bms.player.beatoraja.pattern;

import java.util.stream.IntStream;

import bms.model.BMSModel;
import bms.model.Mode;

/**
 * Deterministic lane shuffle modifier applying an explicit bijection permutation on one play side.
 *
 * <p>Preserves scratch lanes when {@code isScratchLaneModify == false} and preserves the opposite
 * play side on DP modes (10K / 14K / 24K_DOUBLE). Sets {@link AssistLevel#NONE} when scratch is
 * untouched and {@link AssistLevel#LIGHT_ASSIST} when scratch is included.
 */
public final class FixedLaneShuffleModifier extends LaneShuffleModifier {

	private final int[] keyPermutation;
	private boolean applied;

	public FixedLaneShuffleModifier(int player, boolean isScratchLaneModify, int[] keyPermutation) {
		super(player, isScratchLaneModify, true);
		setAssistLevel(isScratchLaneModify ? AssistLevel.LIGHT_ASSIST : AssistLevel.NONE);
		this.keyPermutation = keyPermutation != null ? keyPermutation.clone() : null;
	}

	/** Returns {@code true} iff {@code perm} is a strict bijection over {@code 0..expectedLength-1}. */
	public static boolean isValidPermutation(int[] perm, int expectedLength) {
		if (perm == null || expectedLength <= 0 || perm.length != expectedLength) {
			return false;
		}
		final boolean[] seen = new boolean[expectedLength];
		for (int v : perm) {
			if (v < 0 || v >= expectedLength || seen[v]) {
				return false;
			}
			seen[v] = true;
		}
		return true;
	}

	/** Returns the exact modifiable key count matching {@link PatternModifier#getKeys(Mode, int, boolean)}. */
	public static int expectedKeyCount(Mode mode, int player, boolean includeScratch) {
		if (mode == null || player < 0 || player >= mode.player) {
			return 0;
		}
		final int keysPerSide = mode.key / mode.player;
		final int startKey = keysPerSide * player;
		int count = 0;
		for (int i = startKey; i < startKey + keysPerSide; i++) {
			if (includeScratch || !mode.isScratchKey(i)) {
				count++;
			}
		}
		return count;
	}

	public int[] getKeyPermutation() {
		return keyPermutation != null ? keyPermutation.clone() : null;
	}

	public boolean wasApplied() {
		return applied;
	}

	@Override
	protected int[] makeRandom(int[] keys, BMSModel model) {
		final int[] result = IntStream.range(0, model.getMode().key).toArray();
		if (keys == null || !isValidPermutation(keyPermutation, keys.length)) {
			applied = false;
			return result;
		}
		applied = true;
		for (int lane = 0; lane < keys.length; lane++) {
			result[keys[lane]] = keys[keyPermutation[lane]];
		}
		return result;
	}
}
