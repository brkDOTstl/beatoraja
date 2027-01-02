package bms.player.beatoraja.menu;

import java.util.Objects;

import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.InputListener;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.utils.viewport.ScreenViewport;

/**
 * Shared layout math, persistence model, hit-zone detection, and full-direction resize/scale
 * gesture controller for draggable floating panels ({@link SkinSettingsPanel} and
 * {@link HotkeyMenuOverlay}).
 */
public final class FloatingPanelLayout {

	public static final float BASE_SCALE_MIN = 1.0f;
	public static final float BASE_SCALE_MAX = 1.6f;
	public static final float USER_SCALE_MIN = 0.65f;
	public static final float USER_SCALE_MAX = 1.85f;
	public static final float DEFAULT_USER_SCALE = 1.0f;

	public static final float MIN_PANEL_WIDTH = 280f;
	public static final float MAX_PANEL_WIDTH = 920f;
	public static final float MIN_PANEL_HEIGHT = 220f;

	public static final float EDGE_HIT_ZONE = 8f;
	public static final float CORNER_HIT_ZONE = 14f;

	public enum Handle {
		NONE,
		LEFT,
		RIGHT,
		TOP,
		BOTTOM,
		TOP_LEFT,
		TOP_RIGHT,
		BOTTOM_LEFT,
		BOTTOM_RIGHT;

		public boolean isCorner() {
			return this == TOP_LEFT || this == TOP_RIGHT || this == BOTTOM_LEFT || this == BOTTOM_RIGHT;
		}

		public boolean isEdge() {
			return this == LEFT || this == RIGHT || this == TOP || this == BOTTOM;
		}
	}

	/**
	 * JSON-serializable floating panel geometry stored independently on {@code PlayerConfig}.
	 */
	public static final class FloatingPanelPrefs {
		private float x;
		private float y;
		private float width;
		private float height;
		private float scale = DEFAULT_USER_SCALE;
		private float dockedWidth;

		public float getDockedWidth() { return dockedWidth; }

		public void setDockedWidth(float value) {
			dockedWidth = Float.isFinite(value) && value >= MIN_PANEL_WIDTH ? Math.min(value, MAX_PANEL_WIDTH) : 0f;
		}
		private boolean hasPosition;
		private boolean hasSize;

		public FloatingPanelPrefs() {
		}

		public float getX() {
			return x;
		}

		public void setX(float x) {
			this.x = x;
		}

		public float getY() {
			return y;
		}

		public void setY(float y) {
			this.y = y;
		}

		public float getWidth() {
			return width;
		}

		public void setWidth(float width) {
			this.width = width;
		}

		public float getHeight() {
			return height;
		}

		public void setHeight(float height) {
			this.height = height;
		}

		public float getScale() {
			return scale;
		}

		public void setScale(float scale) {
			this.scale = clampUserScale(scale);
		}

		public boolean isHasPosition() {
			return hasPosition;
		}

		public void setHasPosition(boolean hasPosition) {
			this.hasPosition = hasPosition;
		}

		public boolean isHasSize() {
			return hasSize;
		}

		public void setHasSize(boolean hasSize) {
			this.hasSize = hasSize;
		}

		public void validate() {
			if (!Float.isFinite(x)) {
				x = 0f;
				hasPosition = false;
			}
			if (!Float.isFinite(y)) {
				y = 0f;
				hasPosition = false;
			}
			if (!Float.isFinite(width) || width < MIN_PANEL_WIDTH || width > MAX_PANEL_WIDTH) {
				if (hasSize) {
					width = Float.isFinite(width) && width > 0f
							? Math.max(MIN_PANEL_WIDTH, Math.min(MAX_PANEL_WIDTH, width))
							: 0f;
					if (width <= 0f) {
						hasSize = false;
					}
				} else {
					width = 0f;
				}
			}
			if (!Float.isFinite(height) || height < MIN_PANEL_HEIGHT) {
				if (hasSize) {
					height = Float.isFinite(height) && height > 0f
							? Math.max(MIN_PANEL_HEIGHT, height)
							: 0f;
					if (height <= 0f) {
						hasSize = false;
					}
				} else {
					height = 0f;
				}
			}
			scale = clampUserScale(scale);
			setDockedWidth(dockedWidth);
		}

		public void reset() {
			x = 0f;
			y = 0f;
			width = 0f;
			height = 0f;
			dockedWidth = 0f;
			scale = DEFAULT_USER_SCALE;
			hasPosition = false;
			hasSize = false;
		}

		public void copyFrom(FloatingPanelPrefs other) {
			if (other == null) {
				reset();
				return;
			}
			this.x = other.x;
			this.y = other.y;
			this.width = other.width;
			this.height = other.height;
			this.dockedWidth = other.dockedWidth;
			this.scale = other.scale;
			this.hasPosition = other.hasPosition;
			this.hasSize = other.hasSize;
			validate();
		}
	}

	interface GestureHost {
		float getPanelX();

		float getPanelY();

		float getPanelWidth();

		float getPanelHeight();

		float getUserScale();

		int getLogicalViewportWidth();

		int getLogicalViewportHeight();

		boolean isProtectedTarget(Actor target);

		default boolean resizeFromLeftOnly() { return false; }

		void onGestureStart(Handle handle);

		void onEdgeResized(float newX, float newY, float newW, float newH, float worldW, float worldH);

		void onLiveScaled(float newUserScale, float newEffScale, float newX, float newY, float newWorldW, float newWorldH);

		default void onGestureCancelled(Handle handle, boolean scaleChanged) {
			onGestureEnd(handle, scaleChanged);
		}

		void onGestureEnd(Handle handle, boolean scaleChanged);
	}

	private FloatingPanelLayout() {
	}

	/**
	 * Shared initial floating panel scale curve across all window sizes:
	 * {@code 640x480 -> 1.0}, {@code 1920x1080 -> 1.2}, {@code 3840x2055 -> 1.6}.
	 */
	public static float baseFloatingScale(int logicalW, int logicalH) {
		if (logicalW <= 0 || logicalH <= 0) {
			return BASE_SCALE_MIN;
		}
		return Math.max(BASE_SCALE_MIN, Math.min(BASE_SCALE_MAX, Math.min(logicalW / 1600f, logicalH / 900f)));
	}

	public static float clampUserScale(float userScale) {
		if (!Float.isFinite(userScale) || userScale <= 0f) {
			return DEFAULT_USER_SCALE;
		}
		return Math.max(USER_SCALE_MIN, Math.min(USER_SCALE_MAX, userScale));
	}

	public static float effectiveScale(int logicalW, int logicalH, float userScale) {
		return baseFloatingScale(logicalW, logicalH) * clampUserScale(userScale);
	}

	public static float clampWidth(float width, float worldWidth) {
		final float limit = Float.isFinite(worldWidth) && worldWidth > 0f
				? Math.min(MAX_PANEL_WIDTH, Math.max(120f, worldWidth - 12f))
				: MAX_PANEL_WIDTH;
		final float minW = Math.min(MIN_PANEL_WIDTH, limit);
		final float safe = Float.isFinite(width) && width > 0f ? width : minW;
		return Math.max(minW, Math.min(limit, safe));
	}

	public static float clampHeight(float height, float worldHeight) {
		final float limit = Float.isFinite(worldHeight) && worldHeight > 0f
				? Math.max(120f, worldHeight - 12f)
				: 10000f;
		final float minH = Math.min(MIN_PANEL_HEIGHT, limit);
		final float safe = Float.isFinite(height) && height > 0f ? height : minH;
		return Math.max(minH, Math.min(limit, safe));
	}

	public static float clampX(float x, float panelWidth, float worldWidth) {
		if (!Float.isFinite(x)) {
			return 0f;
		}
		if (!Float.isFinite(worldWidth) || worldWidth <= 0f) {
			return Math.max(0f, x);
		}
		final float maxX = Math.max(0f, worldWidth - panelWidth);
		return Math.max(0f, Math.min(maxX, x));
	}

	public static float clampY(float y, float panelHeight, float worldHeight) {
		if (!Float.isFinite(y)) {
			return 0f;
		}
		if (!Float.isFinite(worldHeight) || worldHeight <= 0f) {
			return Math.max(0f, y);
		}
		final float maxY = Math.max(0f, worldHeight - panelHeight);
		return Math.max(0f, Math.min(maxY, y));
	}

	/**
	 * Detects corner (~14px) or edge (~8px) resize/scale handle in actor-local Y-up coordinates.
	 */
	public static Handle detectHandle(float localX, float localY, float width, float height) {
		if (!Float.isFinite(localX) || !Float.isFinite(localY) || width <= 0f || height <= 0f) {
			return Handle.NONE;
		}
		if (localX < 0f || localX > width || localY < 0f || localY > height) {
			return Handle.NONE;
		}
		final float corner = Math.min(CORNER_HIT_ZONE, Math.min(width, height) * 0.25f);
		final boolean cLeft = localX <= corner;
		final boolean cRight = localX >= width - corner;
		final boolean cBottom = localY <= corner;
		final boolean cTop = localY >= height - corner;
		if (cLeft && cTop) {
			return Handle.TOP_LEFT;
		}
		if (cRight && cTop) {
			return Handle.TOP_RIGHT;
		}
		if (cLeft && cBottom) {
			return Handle.BOTTOM_LEFT;
		}
		if (cRight && cBottom) {
			return Handle.BOTTOM_RIGHT;
		}
		final float edge = Math.min(EDGE_HIT_ZONE, Math.min(width, height) * 0.2f);
		if (localX <= edge) {
			return Handle.LEFT;
		}
		if (localX >= width - edge) {
			return Handle.RIGHT;
		}
		if (localY <= edge) {
			return Handle.BOTTOM;
		}
		if (localY >= height - edge) {
			return Handle.TOP;
		}
		return Handle.NONE;
	}

	/**
	 * Installs a capture listener on {@code root} handling 4-edge logical resize and 4-corner
	 * uniform proportional scaling while consuming pointer events so nothing leaks to the game.
	 */
	static InputListener attachResizeAndScaleListener(Table root, GestureHost host) {
		Objects.requireNonNull(root, "root");
		Objects.requireNonNull(host, "host");
		final InputListener listener = new InputListener() {
			private Handle activeHandle = Handle.NONE;
			private float startStageX, startStageY;
			private float startX, startY, startW, startH;
			private int logicalW, logicalH;
			private float baseScale, startUserScale, startEffScale, liveEffScale;
			private float anchorX, anchorY, startPx, startPy, sx, sy;
			private boolean scaleChanged;

			private float resolveCurrentScale(Stage stage) {
				if (stage != null && stage.getViewport() instanceof ScreenViewport sv && sv.getUnitsPerPixel() > 0f) {
					return 1f / sv.getUnitsPerPixel();
				}
				return liveEffScale > 0f ? liveEffScale : 1f;
			}

			@Override
			public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
				if (pointer != 0 || button != 0) {
					return false;
				}
				final Handle handle = host.resizeFromLeftOnly()
						? (x >= 0f && x <= 12f ? Handle.LEFT : Handle.NONE)
						: detectHandle(x, y, root.getWidth(), root.getHeight());
				if (handle == Handle.NONE || host.isProtectedTarget(event.getTarget())) {
					return false;
				}
				activeHandle = handle;
				scaleChanged = false;
				host.onGestureStart(handle);

				startX = host.getPanelX();
				startY = host.getPanelY();
				startW = host.getPanelWidth();
				startH = host.getPanelHeight();
				startStageX = event.getStageX();
				startStageY = event.getStageY();

				if (handle.isCorner()) {
					final Stage stage = root.getStage();
					logicalW = Math.max(1, host.getLogicalViewportWidth());
					logicalH = Math.max(1, host.getLogicalViewportHeight());
					baseScale = baseFloatingScale(logicalW, logicalH);
					startUserScale = clampUserScale(host.getUserScale());
					startEffScale = baseScale * startUserScale;
					liveEffScale = resolveCurrentScale(stage);
					sx = (handle == Handle.TOP_RIGHT || handle == Handle.BOTTOM_RIGHT) ? 1f : -1f;
					sy = (handle == Handle.TOP_RIGHT || handle == Handle.TOP_LEFT) ? 1f : -1f;
					final float leftPx = startX * startEffScale;
					final float bottomPx = startY * startEffScale;
					final float rightPx = (startX + startW) * startEffScale;
					final float topPx = (startY + startH) * startEffScale;
					anchorX = sx > 0f ? leftPx : rightPx;
					anchorY = sy > 0f ? bottomPx : topPx;
					startPx = event.getStageX() * liveEffScale;
					startPy = event.getStageY() * liveEffScale;
				}

				event.stop();
				return true;
			}

			@Override
			public void touchDragged(InputEvent event, float x, float y, int pointer) {
				if (activeHandle == Handle.NONE || pointer != 0) {
					return;
				}
				final Stage stage = root.getStage();
				if (activeHandle.isEdge()) {
					final float worldW = stage != null && stage.getViewport().getWorldWidth() > 0f
							? stage.getViewport().getWorldWidth()
							: Math.max(1f, host.getLogicalViewportWidth());
					final float worldH = stage != null && stage.getViewport().getWorldHeight() > 0f
							? stage.getViewport().getWorldHeight()
							: Math.max(1f, host.getLogicalViewportHeight());
					final float dx = event.getStageX() - startStageX;
					final float dy = event.getStageY() - startStageY;
					final float minW = clampWidth(MIN_PANEL_WIDTH, worldW);
					final float maxW = clampWidth(MAX_PANEL_WIDTH, worldW);
					final float minH = clampHeight(MIN_PANEL_HEIGHT, worldH);
					final float maxH = clampHeight(worldH, worldH);
					float newX = startX;
					float newY = startY;
					float newW = startW;
					float newH = startH;
					switch (activeHandle) {
						case RIGHT -> {
							final float limit = Math.max(minW, Math.min(maxW, worldW - startX));
							newW = Math.max(minW, Math.min(limit, startW + dx));
						}
						case LEFT -> {
							final float rightEdge = startX + startW;
							final float limit = Math.max(minW, Math.min(maxW, rightEdge));
							newW = Math.max(minW, Math.min(limit, startW - dx));
							newX = clampX(rightEdge - newW, newW, worldW);
						}
						case TOP -> {
							final float limit = Math.max(minH, Math.min(maxH, worldH - startY));
							newH = Math.max(minH, Math.min(limit, startH + dy));
						}
						case BOTTOM -> {
							final float topEdge = startY + startH;
							final float limit = Math.max(minH, Math.min(maxH, topEdge));
							newH = Math.max(minH, Math.min(limit, startH - dy));
							newY = clampY(topEdge - newH, newH, worldH);
						}
						default -> {
						}
					}
					host.onEdgeResized(newX, newY, newW, newH, worldW, worldH);
				} else if (activeHandle.isCorner()) {
					final float curScale = resolveCurrentScale(stage);
					final float curPx = event.getStageX() * curScale;
					final float curPy = event.getStageY() * curScale;
					final float dpx = (curPx - startPx) * sx;
					final float dpy = (curPy - startPy) * sy;
					final float spanW = Math.max(1f, startW * startEffScale);
					final float spanH = Math.max(1f, startH * startEffScale);
					final float diagLen = (float) Math.hypot(spanW, spanH);
					final float proj = (dpx * spanW + dpy * spanH) / diagLen;
					final float ratio = Math.max(0.1f, (diagLen + proj) / diagLen);
					float newUserScale = clampUserScale(startUserScale * ratio);
					final float maxFitUserScale = Math.min(
							(logicalW - 12f) / Math.max(1f, startW),
							(logicalH - 12f) / Math.max(1f, startH)) / baseScale;
					if (Float.isFinite(maxFitUserScale) && maxFitUserScale > 0f) {
						newUserScale = Math.min(newUserScale, Math.max(USER_SCALE_MIN, maxFitUserScale));
					}
					final float newEffScale = baseScale * newUserScale;
					final float newWorldW = logicalW / newEffScale;
					final float newWorldH = logicalH / newEffScale;
					final float newLeftPx = sx > 0f ? anchorX : (anchorX - startW * newEffScale);
					final float newBottomPx = sy > 0f ? anchorY : (anchorY - startH * newEffScale);
					final float newPanelX = clampX(newLeftPx / newEffScale, startW, newWorldW);
					final float newPanelY = clampY(newBottomPx / newEffScale, startH, newWorldH);
					if (Math.abs(newUserScale - startUserScale) > 0.001f) {
						scaleChanged = true;
					}
					liveEffScale = newEffScale;
					host.onLiveScaled(newUserScale, newEffScale, newPanelX, newPanelY, newWorldW, newWorldH);
				}
				event.stop();
			}

			@Override
			public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
				if (activeHandle == Handle.NONE || pointer != 0) {
					return;
				}
				final Handle finished = activeHandle;
				final boolean changed = scaleChanged;
				activeHandle = Handle.NONE;
				scaleChanged = false;
				if (event.isTouchFocusCancel()) host.onGestureCancelled(finished, changed);
				else host.onGestureEnd(finished, changed);
				event.stop();
			}
		};
		root.addCaptureListener(listener);
		return listener;
	}
}
