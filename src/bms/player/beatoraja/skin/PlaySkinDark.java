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
		return id == TIMER_FADEOUT || id == TIMER_FAILED
				|| id == TIMER_FULLCOMBO_1P || id == TIMER_FULLCOMBO_2P
				|| SkinPropertyMapper.isBombTimerId(id) || SkinPropertyMapper.isHoldOrHcnTimerId(id)
				|| SkinPropertyMapper.isJudgeTimerId(id);
	}

	private static boolean gaugeTimer(int id) {
		return id >= TIMER_GAUGE_INCLEASE_1P && id <= TIMER_GAUGE_MAX_2P;
	}

	static Visibility classify(SkinObject obj, PlaySkin skin) {
		return classify(obj, skin, skin.getAllSkinObjects());
	}

	static Visibility classify(SkinObject obj, PlaySkin skin, SkinObject[] objects) {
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
			if (image.isJudgeLine() || notes || hidden || keepTimer(src) || keepTimer(dst)) return Visibility.KEEP;
			// A top board may also follow LIFT. Keep the board's own mask and motion.
			if (cover) return Visibility.COVER;
			// Gauge and rhythm timers also drive decorative lights, logos and turntables.
			if (obj.gaugeCondition || gaugeTimer(src) || gaugeTimer(dst)) {
				return nearGauge(obj, objects) ? Visibility.KEEP : Visibility.DECORATION;
			}
			if (src == TIMER_RHYTHM || dst == TIMER_RHYTHM) {
				return isLaneLine(image, skin, false) ? Visibility.KEEP : Visibility.DECORATION;
			}
			if (lift || isLaneLine(image, skin, true)) return Visibility.KEEP;
			return src > 0 || dst > 0 || (timer != null && dst < 0) || image.hasDynamicSource() || image.getClickevent() != null
					? Visibility.HUD : Visibility.DECORATION;
		}
		return Visibility.HUD;
	}

	/** Compare with the settled gauge, not an offscreen entrance frame or the texture's padding. */
	private static boolean nearGauge(SkinObject candidate, SkinObject[] objects) {
		boolean hasGauge = false;
		for (SkinObject obj : objects) {
			if (!(obj instanceof SkinGauge)) continue;
			var frames = obj.getAllDestination();
			if (frames.length == 0) continue;
			var bar = frames[frames.length - 1].region;
			if (bar == null || bar.width == 0 || bar.height == 0) continue;
			hasGauge = true;
			float pad = Math.max(4f, Math.min(Math.abs(bar.width), Math.abs(bar.height)));
			float left = Math.min(bar.x, bar.x + bar.width) - pad;
			float right = Math.max(bar.x, bar.x + bar.width) + pad;
			float bottom = Math.min(bar.y, bar.y + bar.height) - pad;
			float top = Math.max(bar.y, bar.y + bar.height) + pad;
			for (var frame : candidate.getAllDestination()) {
				var r = frame.region;
				if (r == null || r.width == 0 || r.height == 0 || frame.color.a <= 0) continue;
				float x = r.x + r.width * .5f, y = r.y + r.height * .5f;
				if (x >= left && x <= right && y >= bottom && y <= top) return true;
			}
		}
		// Image-only gauges have no native bar against which to check their helpers.
		return !hasGauge;
	}

	/** Static judge lines sit at the base; beat lines can occur anywhere inside the lane.
	 * A 3-pixel entrance frame that expands into a full-height background is not a line. */
	private static boolean isLaneLine(SkinImage image, PlaySkin skin, boolean atBase) {
		var lanes = skin.getLaneRegion();
		if (lanes == null || lanes.length == 0) return false;
		boolean visible = false;
		for (var frame : image.getAllDestination()) {
			var r = frame.region;
			if (r == null || r.height == 0 || r.width == 0 || frame.color.a <= 0) continue;
			float width = Math.abs(r.width), height = Math.abs(r.height);
			if (width < height * 4) return false;
			float left = Math.min(r.x, r.x + r.width), bottom = Math.min(r.y, r.y + r.height);
			boolean onLane = false;
			for (var lane : lanes) {
				if (lane == null || lane.width <= 0 || lane.height <= 0) continue;
				if (height > Math.max(3f, lane.height * (atBase ? .08f : .04f))) continue;
				if (left > lane.x + 1 || left + width < lane.x + lane.width - 1) continue;
				if (bottom + height < lane.y - 2 || bottom > lane.y + (atBase ? 2 : lane.height)) continue;
				onLane = true;
				break;
			}
			if (!onLane) return false;
			visible = true;
		}
		return visible;
	}
}
