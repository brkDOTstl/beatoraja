package bms.player.beatoraja.play;

import bms.model.BMSModel;
import bms.player.beatoraja.ClearType;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.play.GaugeProperty.GaugeElementProperty;
import com.badlogic.gdx.utils.FloatArray;

/** LunaticRave2 single-song and course gauge rules. Unsupported gauges retain their standard calculation. */
public final class LunaticRave2GrooveGauge extends AbstractGrooveGauge {

	private static final int[] AUTO_SHIFT_ORDER = {HAZARD, EXHARD, HARD, NORMAL, EASY};

	private final boolean course;

	LunaticRave2GrooveGauge(BMSModel model, int type, PlayerResource resource) {
		super(resolveInitialType(type, resource), createGauges(model, resource));
		this.course = resource != null && resource.getCourseBMSModels() != null;
		if (this.course) {
			restoreCourseGauges(resource.getGauge());
		}
	}

	static int resolveCourseGaugeType(int type, boolean isClassCourse) {
		if (isClassCourse && (type == EASY || type == NORMAL)) {
			return CLASS;
		}
		return type;
	}

	private static int resolveInitialType(int type, PlayerResource resource) {
		if (resource != null && resource.getCourseBMSModels() != null) {
			boolean isClassCourse = resource.getCourseData() != null && resource.getCourseData().isClassCourse();
			return resolveCourseGaugeType(type, isClassCourse);
		}
		return type;
	}

	private void restoreCourseGauges(FloatArray[] carried) {
		if (carried == null) {
			return;
		}
		final int limit = Math.min(carried.length, getGaugeTypeLength());
		for (int i = 0; i < limit; i++) {
			FloatArray slot = carried[i];
			if (slot != null && slot.size > 0) {
				float v = slot.get(slot.size - 1);
				Gauge gauge = getGauge(i);
				if (gauge instanceof LunaticRave2Gauge lr2 && lr2.failBelowTwo && v < 2f) {
					lr2.value = 0;
				} else {
					gauge.setValue(v);
				}
			}
		}
	}

	@Override
	public boolean isCourseGauge() {
		return course || super.isCourseGauge();
	}

	public static int mapBeatorajaGauge(int type) {
		return switch (type) {
			case ASSISTEASY -> EASY;
			default -> type;
		};
	}

	@Override
	void selectAutoShiftGauge(PlayerConfig config, boolean bestClear) {
		if (course) {
			return;
		}
		int bottom = Math.min(getType(), mapBeatorajaGauge(config.getBottomShiftableGauge()));
		int limit = bestClear ? HAZARD : mapBeatorajaGauge(config.getGauge());
		for (int candidate : AUTO_SHIFT_ORDER) {
			if (candidate <= limit && candidate >= bottom && isAutoShiftCandidate(candidate)) {
				setType(candidate);
				return;
			}
		}
		setType(bottom);
	}

	private static Gauge[] createGauges(BMSModel model, PlayerResource resource) {
		var rules = new LunaticRave2Rules(resource.getChartRuleParameters(), model.getTotalNotes());
		var properties = BMSPlayerRule.LunaticRave2.gauge.values;
		var gauges = new Gauge[properties.length];
		for (int i = 0; i < gauges.length; i++) {
			var clearType = ClearType.getClearTypeByGauge(i);
			double[] changes = rules.gaugeChanges(i, model.getTotalNotes());
			gauges[i] = changes != null
					? new LunaticRave2Gauge(properties[i], clearType, changes, i == HARD || i == HAZARD || i == CLASS,
							i == HARD || i == EXHARD || i == HAZARD || i == CLASS)
					: GrooveGauge.standardGauge(model, properties[i], clearType);
		}
		return gauges;
	}

	private static final class LunaticRave2Gauge extends Gauge {
		private final double[] changes;
		private final boolean lowHealthCorrection;
		private final boolean failBelowTwo;

		LunaticRave2Gauge(GaugeElementProperty element, ClearType clearType, double[] changes,
				boolean lowHealthCorrection, boolean failBelowTwo) {
			super(element, clearType);
			this.changes = changes;
			this.lowHealthCorrection = lowHealthCorrection;
			this.failBelowTwo = failBelowTwo;
		}

		@Override
		public void update(int judge, float rate) {
			double hp = value;
			if (hp < 2) {
				value = 0;
				return;
			}
			double change = changes[judge] * rate;
			// HARD/HAZARD/CLASS low-health correction uses the lower 2% step; EXHARD has no low-health correction.
			if (lowHealthCorrection && change < 0 && hp < 32) change *= 0.6;
			setClampedValue(hp + change);
		}

		@Override
		void applyMine(double damage) {
			// Mine damage bypasses the low-health correction.
			setClampedValue(value - damage);
		}

		@Override
		boolean isFailed() {
			return failBelowTwo ? value < 2 : super.isFailed();
		}
	}
}
