package bms.player.beatoraja.mod;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.math.Rectangle;

import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.play.SkinBGA;
import bms.player.beatoraja.play.SkinGauge;
import bms.player.beatoraja.play.SkinJudge;
import bms.player.beatoraja.play.SkinNote;
import bms.player.beatoraja.skin.SkinGraph;
import bms.player.beatoraja.skin.SkinObject;

/**
 * Generic runtime layout inspector for any loaded {@link PlaySkin} (7K, DP, 5K, 9K, 24K, JSON/Lua/LR2).
 * <p>
 * Dynamically locates the skin's own non-lane scoregraph bounding box or, if absent, the largest
 * safe non-overlapping margin rectangle outside lanes, gauge, judge, and BGA — never hardcoding
 * skin names or pixel coordinates.
 */
public final class PlaySkinLayoutMetrics {

	public enum PlacementSource {
		SKIN_SCORE_GRAPH,
		SAFE_MARGIN_FALLBACK,
		NONE
	}

	public record OverlayPlacement(
			boolean available,
			PlacementSource source,
			Rectangle skinRect,
			float skinWidth,
			float skinHeight) {

		public static final OverlayPlacement UNAVAILABLE = new OverlayPlacement(
				false, PlacementSource.NONE, new Rectangle(), 0f, 0f);
	}

	private static final float MIN_FALLBACK_WIDTH = 170f;
	private static final float MIN_FALLBACK_HEIGHT = 160f;
	private static final float MARGIN_PAD = 8f;

	private final float skinWidth;
	private final float skinHeight;
	private final List<Rectangle> protectedRects;
	private final OverlayPlacement overlayPlacement;

	private PlaySkinLayoutMetrics(
			float skinWidth,
			float skinHeight,
			List<Rectangle> protectedRects,
			OverlayPlacement overlayPlacement) {
		this.skinWidth = skinWidth;
		this.skinHeight = skinHeight;
		this.protectedRects = List.copyOf(protectedRects);
		this.overlayPlacement = overlayPlacement;
	}

	public float skinWidth() {
		return skinWidth;
	}

	public float skinHeight() {
		return skinHeight;
	}

	public List<Rectangle> protectedRects() {
		return protectedRects;
	}

	public OverlayPlacement overlayPlacement() {
		return overlayPlacement;
	}

	public static PlaySkinLayoutMetrics inspect(PlaySkin skin) {
		if (skin == null || skin.getWidth() <= 0f || skin.getHeight() <= 0f) {
			return new PlaySkinLayoutMetrics(0f, 0f, List.of(), OverlayPlacement.UNAVAILABLE);
		}
		final float sw = skin.getWidth();
		final float sh = skin.getHeight();
		final List<Rectangle> lanesAndGauge = new ArrayList<>();
		final List<Rectangle> allProtected = new ArrayList<>();
		final List<Rectangle> scoreGraphRects = new ArrayList<>();

		addValidRects(lanesAndGauge, skin.getLaneRegion());
		addValidRects(lanesAndGauge, skin.getLaneGroupRegion());
		allProtected.addAll(lanesAndGauge);

		final SkinObject[] objs = skin.getAllSkinObjects();
		if (objs != null) {
			for (SkinObject obj : objs) {
				if (obj == null) {
					continue;
				}
				final Rectangle bounds = unionObjectDestinations(obj);
				if (bounds == null || bounds.width <= 1f || bounds.height <= 1f) {
					continue;
				}
				if (obj instanceof SkinNote || obj instanceof SkinGauge) {
					lanesAndGauge.add(bounds);
					allProtected.add(bounds);
				} else if (obj instanceof SkinJudge || obj instanceof SkinBGA) {
					allProtected.add(bounds);
				} else if (obj instanceof SkinGraph graph && graph.isScoreGraphBar()) {
					scoreGraphRects.add(bounds);
				}
			}
		}

		// 1) Prefer the skin's own declared scoregraph rectangle when it does not collide with lanes or gauge.
		final Rectangle graphUnion = unionNonEmpty(scoreGraphRects);
		if (graphUnion != null && graphUnion.width >= 80f && graphUnion.height >= 120f
				&& !overlapsAny(graphUnion, lanesAndGauge)) {
			final Rectangle padded = expandSafely(graphUnion, sw, sh, lanesAndGauge);
			return new PlaySkinLayoutMetrics(sw, sh, allProtected,
					new OverlayPlacement(true, PlacementSource.SKIN_SCORE_GRAPH, padded, sw, sh));
		}

		// 2) Fallback: search left and right outer margins outside all protected regions (lanes, gauge, judge, BGA).
		final Rectangle fallback = findSafeMarginRect(sw, sh, allProtected, lanesAndGauge);
		if (fallback != null) {
			return new PlaySkinLayoutMetrics(sw, sh, allProtected,
					new OverlayPlacement(true, PlacementSource.SAFE_MARGIN_FALLBACK, fallback, sw, sh));
		}

		// 3) No safe non-overlapping placement (e.g. wide DP / 24K skin): hide cleanly instead of covering lanes.
		return new PlaySkinLayoutMetrics(sw, sh, allProtected, OverlayPlacement.UNAVAILABLE);
	}

	private static void addValidRects(List<Rectangle> target, Rectangle[] rects) {
		if (rects == null) {
			return;
		}
		for (Rectangle r : rects) {
			if (r != null && r.width > 1f && r.height > 1f) {
				target.add(new Rectangle(r));
			}
		}
	}

	private static Rectangle unionObjectDestinations(SkinObject obj) {
		final SkinObject.SkinObjectDestination[] dsts = obj.getAllDestination();
		if (dsts == null || dsts.length == 0) {
			return obj.region != null && obj.region.width > 1f && obj.region.height > 1f
					? new Rectangle(obj.region) : null;
		}
		float minX = Float.POSITIVE_INFINITY;
		float minY = Float.POSITIVE_INFINITY;
		float maxX = Float.NEGATIVE_INFINITY;
		float maxY = Float.NEGATIVE_INFINITY;
		boolean found = false;
		for (SkinObject.SkinObjectDestination d : dsts) {
			if (d == null || d.region == null || d.region.width <= 0f || d.region.height <= 0f) {
				continue;
			}
			minX = Math.min(minX, d.region.x);
			minY = Math.min(minY, d.region.y);
			maxX = Math.max(maxX, d.region.x + d.region.width);
			maxY = Math.max(maxY, d.region.y + d.region.height);
			found = true;
		}
		return found ? new Rectangle(minX, minY, maxX - minX, maxY - minY) : null;
	}

	private static Rectangle unionNonEmpty(List<Rectangle> rects) {
		if (rects == null || rects.isEmpty()) {
			return null;
		}
		float minX = Float.POSITIVE_INFINITY;
		float minY = Float.POSITIVE_INFINITY;
		float maxX = Float.NEGATIVE_INFINITY;
		float maxY = Float.NEGATIVE_INFINITY;
		for (Rectangle r : rects) {
			minX = Math.min(minX, r.x);
			minY = Math.min(minY, r.y);
			maxX = Math.max(maxX, r.x + r.width);
			maxY = Math.max(maxY, r.y + r.height);
		}
		return new Rectangle(minX, minY, maxX - minX, maxY - minY);
	}

	private static Rectangle expandSafely(Rectangle base, float sw, float sh, List<Rectangle> forbidden) {
		final float x = Math.max(0f, base.x - 6f);
		final float y = Math.max(0f, base.y - 6f);
		final float maxX = Math.min(sw, base.x + base.width + 6f);
		final float maxY = Math.min(sh, base.y + base.height + 6f);
		final Rectangle candidate = new Rectangle(x, y, maxX - x, maxY - y);
		return overlapsAny(candidate, forbidden) ? new Rectangle(base) : candidate;
	}

	private static Rectangle findSafeMarginRect(
			float sw,
			float sh,
			List<Rectangle> allProtected,
			List<Rectangle> lanesAndGauge) {
		if (lanesAndGauge.isEmpty()) {
			return null;
		}
		float minLaneX = sw;
		float maxLaneX = 0f;
		for (Rectangle r : lanesAndGauge) {
			minLaneX = Math.min(minLaneX, r.x);
			maxLaneX = Math.max(maxLaneX, r.x + r.width);
		}
		final List<Rectangle> candidates = new ArrayList<>();
		// Left outer strip
		if (minLaneX - MARGIN_PAD * 2f >= MIN_FALLBACK_WIDTH) {
			final float w = Math.min(288f, minLaneX - MARGIN_PAD * 2f);
			final float h = Math.min(360f, sh * 0.52f);
			candidates.add(new Rectangle(MARGIN_PAD, sh - h - 48f, w, h));
			candidates.add(new Rectangle(MARGIN_PAD, Math.max(MARGIN_PAD, (sh - h) * 0.5f), w, h));
		}
		// Right outer strip
		final float rightSpace = sw - maxLaneX - MARGIN_PAD * 2f;
		if (rightSpace >= MIN_FALLBACK_WIDTH) {
			final float w = Math.min(288f, rightSpace);
			final float h = Math.min(360f, sh * 0.52f);
			candidates.add(new Rectangle(sw - w - MARGIN_PAD, sh - h - 48f, w, h));
			candidates.add(new Rectangle(sw - w - MARGIN_PAD, Math.max(MARGIN_PAD, (sh - h) * 0.5f), w, h));
		}

		// Prefer candidate avoiding ALL protected rects (incl. BGA/judge)
		for (Rectangle c : candidates) {
			if (c.width >= MIN_FALLBACK_WIDTH && c.height >= MIN_FALLBACK_HEIGHT && !overlapsAny(c, allProtected)) {
				return c;
			}
		}
		// Second pass: at least strictly avoiding lanes and gauge
		for (Rectangle c : candidates) {
			if (c.width >= MIN_FALLBACK_WIDTH && c.height >= MIN_FALLBACK_HEIGHT && !overlapsAny(c, lanesAndGauge)) {
				return c;
			}
		}
		return null;
	}

	private static boolean overlapsAny(Rectangle rect, List<Rectangle> others) {
		for (Rectangle o : others) {
			if (rect.overlaps(o)) {
				return true;
			}
		}
		return false;
	}
}
