package bms.player.beatoraja.skin;

import static bms.player.beatoraja.skin.SkinProperty.*;

import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.play.SkinBGA;
import bms.player.beatoraja.play.SkinGauge;
import bms.player.beatoraja.play.SkinHidden;
import bms.player.beatoraja.play.SkinJudge;
import bms.player.beatoraja.play.SkinNote;

/** Load-time classification. Draw order, skin callbacks and the player's skin files stay intact. */
final class PlaySkinDark {
	private PlaySkinDark() { }

	enum Visibility {
		DECORATION(0), HUD(1), KEEP(2), COVER(2);

		final int lastVisibleLevel;
		Visibility(int level) { lastVisibleLevel = level; }
	}

	static boolean isGaugeOption(int id) {
		return (id >= 42 && id <= 45) || (id >= 63 && id <= 66)
				|| (id >= 230 && id <= 240) || (id >= 250 && id <= 260)
				|| id == OPTION_GAUGE_EX || id == OPTION_GAUGE_EX_2P || id == 1240;
	}

	private static boolean keepTimer(int id) {
		return id == TIMER_FADEOUT || id == TIMER_FAILED || id == TIMER_RHYTHM
				|| id == TIMER_FULLCOMBO_1P || id == TIMER_FULLCOMBO_2P
				|| (id >= TIMER_GAUGE_INCLEASE_1P && id <= TIMER_GAUGE_MAX_2P)
				|| SkinPropertyMapper.isBombTimerId(id) || SkinPropertyMapper.isHoldOrHcnTimerId(id)
				|| SkinPropertyMapper.isJudgeTimerId(id);
	}

	static Visibility classify(SkinObject obj, PlaySkin skin) {
		if (obj instanceof SkinNote || obj instanceof SkinBGA || obj instanceof SkinJudge
				|| obj instanceof SkinGauge) return Visibility.KEEP;
		boolean lift = false, hidden = false, cover = false, notes = false;
		for (int offset : obj.getOffsetID()) {
			switch (offset) {
				case OFFSET_LIFT, OFFSET_LIFT_OBSOLETE -> lift = true;
				case OFFSET_HIDDEN_COVER -> hidden = true;
				case OFFSET_LANECOVER, OFFSET_LANECOVER_2P, OFFSET_LANECOVER_OBSOLETE -> cover = true;
				case OFFSET_NOTES_1P, OFFSET_NOTES_2P -> notes = true;
			}
		}
		if (obj instanceof SkinHidden) return hidden ? Visibility.KEEP : Visibility.COVER;
		if (obj instanceof SkinNumber number) {
			return cover || lift || hidden || number.reads(NUMBER_LANECOVER1)
					|| number.reads(NUMBER_LANECOVER_LR2_2P) || number.reads(NUMBER_LANECOVER2)
					|| number.reads(NUMBER_DURATION_GREEN) || number.reads(NUMBER_LIFT1)
					|| number.reads(NUMBER_HIDDEN1) ? Visibility.KEEP : Visibility.HUD;
		}
		if (obj == skin.laneCover || obj instanceof SkinSlider
				&& obj.getVisualGroup() == SkinVisualGroup.LANE_COVER) return Visibility.COVER;
		if (obj instanceof SkinImage image) {
			int src = image.getPrimarySourceTimerId();
			var timer = obj.getDestinationTimer();
			int dst = timer == null ? 0 : timer.getTimerId();
			if (image.isJudgeLine() || obj.gaugeCondition || keepTimer(src) || keepTimer(dst)
					|| notes || hidden) return Visibility.KEEP;
			// A top board may also follow LIFT. Keep the board's own mask and motion.
			if (cover) return Visibility.COVER;
			if (lift || matchesJudgeLine(image, skin)) return Visibility.KEEP;
			return src > 0 || dst > 0 || (timer != null && dst < 0) || image.hasDynamicSource() || image.getClickevent() != null
					? Visibility.HUD : Visibility.DECORATION;
		}
		return Visibility.HUD;
	}

	// Some JSON skins draw a thin static line spanning a side at the lane's lower edge.
	private static boolean matchesJudgeLine(SkinImage image, PlaySkin skin) {
		var lanes = skin.getLaneRegion();
		if (lanes == null || lanes.length == 0) return false;
		var frames = image.getAllDestination();
		if (frames.length == 0) return false;
		var rect = frames[0].region;
		if (rect == null || rect.height <= 0 || rect.width < rect.height * 4) return false;
		for (var lane : lanes) {
			if (lane == null || lane.width <= 0 || lane.height <= 0 || rect.height > lane.height * .08f) continue;
			if (rect.x <= lane.x + 1 && rect.x + rect.width >= lane.x + lane.width - 1
					&& rect.y <= lane.y + 2 && rect.y + rect.height >= lane.y - 2) return true;
		}
		return false;
	}
}
