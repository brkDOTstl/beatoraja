package bms.player.beatoraja.skin;

import static bms.player.beatoraja.skin.SkinProperty.OFFSET_LANECOVER;
import static bms.player.beatoraja.skin.SkinProperty.OFFSET_LANECOVER_2P;
import static bms.player.beatoraja.skin.SkinProperty.OFFSET_LANECOVER_OBSOLETE;
import static bms.player.beatoraja.skin.SkinProperty.SLIDER_LANECOVER;
import static bms.player.beatoraja.skin.SkinProperty.SLIDER_LANECOVER2;

import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.play.SkinJudge;
import bms.player.beatoraja.skin.property.TimerProperty;

/**
 * Classifies {@link SkinObject} instances into core visual groups strictly from
 * {@link SkinPropertyMapper}, {@link SkinProperty} constants, and object structure.
 * Uses zero filename/string heuristics and runs once during {@link Skin#prepare}.
 */
public final class SkinVisualGroupClassifier {

	private SkinVisualGroupClassifier() {
	}

	public static SkinVisualGroup classify(SkinObject obj, Skin skin) {
		if (obj == null) {
			return SkinVisualGroup.NONE;
		}
		final int timerId = extractTimerId(obj);
		// HOLD / HCN strictly separated from BOMB
		if (SkinPropertyMapper.isHoldOrHcnTimerId(timerId)) {
			return SkinVisualGroup.HOLD;
		}
		if (SkinPropertyMapper.isBombTimerId(timerId)) {
			return SkinVisualGroup.BOMB;
		}
		if (SkinPropertyMapper.isKeyBeamTimerId(timerId)) {
			return SkinVisualGroup.KEY_BEAM;
		}
		// LANE_COVER (strictly excludes HIDDEN cover / SkinHidden / OFFSET_HIDDEN_COVER)
		if (skin instanceof PlaySkin ps && obj == ps.laneCover) {
			return SkinVisualGroup.LANE_COVER;
		}
		if (obj instanceof SkinSlider slider) {
			final int sliderType = slider.getSliderType();
			if (sliderType == SLIDER_LANECOVER || sliderType == SLIDER_LANECOVER2) {
				return SkinVisualGroup.LANE_COVER;
			}
		}
		final int[] offsets = obj.getOffsetID();
		if (offsets != null) {
			for (int offsetId : offsets) {
				if (offsetId == OFFSET_LANECOVER
						|| offsetId == OFFSET_LANECOVER_2P
						|| offsetId == OFFSET_LANECOVER_OBSOLETE) {
					return SkinVisualGroup.LANE_COVER;
				}
			}
		}
		// JUDGE (judge text + combo)
		if (obj instanceof SkinJudge || SkinPropertyMapper.isJudgeTimerId(timerId)) {
			return SkinVisualGroup.JUDGE;
		}
		return SkinVisualGroup.NONE;
	}

	public static void classifySkin(Skin skin) {
		if (skin == null) {
			return;
		}
		final SkinObject[] all = skin.getAllSkinObjects();
		if (all == null) {
			return;
		}
		for (SkinObject obj : all) {
			if (obj == null) {
				continue;
			}
			obj.setVisualGroup(classify(obj, skin));
			if (skin instanceof PlaySkin play) obj.darkVisibility = PlaySkinDark.classify(obj, play, all);
			obj.laneElement = obj.getVisualGroup() != SkinVisualGroup.NONE
					|| obj instanceof bms.player.beatoraja.play.SkinNote
					|| obj instanceof bms.player.beatoraja.play.SkinHidden;
			if (!obj.laneElement && obj.getOffsetID() != null) {
				for (int offset : obj.getOffsetID()) {
					if (offset == SkinProperty.OFFSET_LIFT || offset == SkinProperty.OFFSET_NOTES_1P
							|| offset == SkinProperty.OFFSET_NOTES_2P
							|| offset == SkinProperty.OFFSET_HIDDEN_COVER || offset == SkinProperty.OFFSET_LIFT_OBSOLETE) {
						obj.laneElement = true;
						break;
					}
				}
			}
			if (obj instanceof SkinJudge judge) {
				for (int i = 0; i < 7; i++) {
					final SkinImage jImg = judge.getJudge(i);
					if (jImg != null) {
						jImg.setVisualGroup(SkinVisualGroup.JUDGE);
					}
					final SkinNumber jCnt = judge.getJudgeCount(i);
					if (jCnt != null) {
						jCnt.setVisualGroup(SkinVisualGroup.JUDGE);
					}
				}
			}
		}
	}

	private static int extractTimerId(SkinObject obj) {
		final TimerProperty dstTimer = obj.getDestinationTimer();
		int timerId = dstTimer != null ? dstTimer.getTimerId() : Integer.MIN_VALUE;
		if (timerId == Integer.MIN_VALUE && obj instanceof SkinImage image) {
			timerId = image.getPrimarySourceTimerId();
		}
		return timerId;
	}
}
