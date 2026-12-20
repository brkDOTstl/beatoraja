package bms.player.beatoraja.play;

import bms.player.beatoraja.ReplayData;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import bms.player.beatoraja.pattern.RandomTrainerConfig.ManualIrPolicy;

/**
 * Immutable provenance decision for a played stage, governing local score persistence,
 * automatic replay saving, IR upload eligibility, and DB provenance tagging.
 */
public final class PlayProvenance {

	public enum Source {
		STANDARD,
		MANUAL_FIXED,
		CONSTRAINED_RANDOM,
		ASSIST_MODIFIER,
		TRAINING
	}

	private static final PlayProvenance STANDARD_INSTANCE = new PlayProvenance(
			Source.STANDARD, true, true, true, "", null);

	private final Source source;
	private final boolean localScoreEligible;
	private final boolean autoReplayEligible;
	private final boolean irUploadEligible;
	private final String reason;
	private final int[][] appliedLanePattern;

	private PlayProvenance(
			Source source,
			boolean localScoreEligible,
			boolean autoReplayEligible,
			boolean irUploadEligible,
			String reason,
			int[][] appliedLanePattern) {
		this.source = source;
		this.localScoreEligible = localScoreEligible;
		this.autoReplayEligible = autoReplayEligible;
		this.irUploadEligible = irUploadEligible;
		this.reason = reason != null ? reason : "";
		this.appliedLanePattern = ReplayData.copyLanePattern(appliedLanePattern);
	}

	public static PlayProvenance standard() {
		return STANDARD_INSTANCE;
	}

	public static PlayProvenance courseConstraintViolation(int[][] appliedLanePattern) {
		return new PlayProvenance(Source.TRAINING, false, false, false, "courseConstraintViolated", appliedLanePattern);
	}

	public static PlayProvenance resolve(
			RandomTrainerConfig config,
			boolean manualFixedApplied,
			boolean constrainedApplied,
			boolean scratchModified,
			int assistLevel,
			boolean trainingSpeedActive,
			boolean trainingJudgeActive,
			int[][] appliedLanePattern) {
		final ManualIrPolicy manualPolicy = config != null
				? config.getEffectiveManualIrPolicy()
				: RandomTrainerConfig.DEFAULT_MANUAL_IR_POLICY;
		final ManualIrPolicy constrainedPolicy = config != null
				? config.getEffectiveConstrainedIrPolicy()
				: RandomTrainerConfig.DEFAULT_CONSTRAINED_IR_POLICY;
		final boolean constrainedAsTraining = constrainedApplied
				&& config != null && config.isConstrainedTreatedAsTraining();

		if (trainingSpeedActive || trainingJudgeActive || constrainedAsTraining) {
			final StringBuilder sb = new StringBuilder();
			if (trainingSpeedActive) {
				sb.append("trainingSpeed");
			}
			if (trainingJudgeActive) {
				if (sb.length() > 0) sb.append(',');
				sb.append("trainingJudge");
			}
			if (constrainedAsTraining) {
				if (sb.length() > 0) sb.append(',');
				sb.append("constrainedAsTraining");
			}
			return new PlayProvenance(Source.TRAINING, false, false, false, sb.toString(), appliedLanePattern);
		}
		if (assistLevel > 0 || scratchModified) {
			final String r = scratchModified ? "scratchModified" : "assistModifier";
			return new PlayProvenance(Source.ASSIST_MODIFIER, true, true, false, r, appliedLanePattern);
		}
		if (manualFixedApplied && constrainedApplied) {
			final boolean allowIr = manualPolicy == ManualIrPolicy.ALLOW_IR
					&& constrainedPolicy == ManualIrPolicy.ALLOW_IR;
			return new PlayProvenance(
					Source.CONSTRAINED_RANDOM,
					true,
					true,
					allowIr,
					allowIr ? "mixedManualConstrainedAllowIr" : "mixedManualConstrainedBlockIr",
					appliedLanePattern);
		}
		if (constrainedApplied) {
			final boolean allowIr = constrainedPolicy == ManualIrPolicy.ALLOW_IR;
			return new PlayProvenance(
					Source.CONSTRAINED_RANDOM,
					true,
					true,
					allowIr,
					allowIr ? "constrainedAllowIr" : "constrainedBlockIr",
					appliedLanePattern);
		}
		if (manualFixedApplied) {
			final boolean allowIr = manualPolicy == ManualIrPolicy.ALLOW_IR;
			return new PlayProvenance(
					Source.MANUAL_FIXED,
					true,
					true,
					allowIr,
					allowIr ? "manualFixedAllowIr" : "manualFixedBlockIr",
					appliedLanePattern);
		}
		if (appliedLanePattern == null) {
			return STANDARD_INSTANCE;
		}
		return new PlayProvenance(Source.STANDARD, true, true, true, "", appliedLanePattern);
	}

	public Source source() {
		return source;
	}

	public boolean localScoreEligible() {
		return localScoreEligible;
	}

	public boolean autoReplayEligible() {
		return autoReplayEligible;
	}

	public boolean irUploadEligible() {
		return irUploadEligible;
	}

	public String reason() {
		return reason;
	}

	public int[][] appliedLanePattern() {
		return ReplayData.copyLanePattern(appliedLanePattern);
	}

	public boolean isManualMarked() {
		return source == Source.MANUAL_FIXED || source == Source.CONSTRAINED_RANDOM;
	}

	public String dbTag() {
		return switch (source) {
			case STANDARD -> "STANDARD";
			case MANUAL_FIXED -> "MANUAL";
			case CONSTRAINED_RANDOM -> "CONSTRAINED";
			case ASSIST_MODIFIER -> "ASSIST";
			case TRAINING -> "TRAINING";
		};
	}

	public static String formatPatternTag(int[][] pattern) {
		if (pattern == null || pattern.length == 0) {
			return "";
		}
		final String p0 = pattern[0] != null && pattern[0].length > 0
				? RandomTrainerConfig.formatLaneDigits(pattern[0]) : "";
		if (pattern.length == 1) {
			return p0;
		}
		final String p1 = pattern[1] != null && pattern[1].length > 0
				? RandomTrainerConfig.formatLaneDigits(pattern[1]) : "";
		if (p1.isEmpty()) {
			return p0;
		}
		return p0 + "|" + p1;
	}
}
