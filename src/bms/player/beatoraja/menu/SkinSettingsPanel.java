package bms.player.beatoraja.menu;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import com.badlogic.gdx.Gdx;
import static bms.player.beatoraja.menu.MenuTheme.*;
import bms.player.beatoraja.menu.MenuTheme.Symbol;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.InputListener;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Align;

/**
 * Right-edge hover-to-expand, auto-retracting, pinnable (and optionally detachable free-floating)
 * LibGDX Scene2D drawer for Skin Settings (Rice IR Obsidian Monochrome / Paper Ink).
 *
 * <p>Never fills the parent stage, draws no full-screen dimmer, and shifts only its own drawer X
 * coordinate (0px playfield or viewport displacement) so the playfield remains completely visible
 * and stable while adjusting live offsets or switching skins. Edge hover activates strictly while
 * Skin Settings mode is visible.
 */
public final class SkinSettingsPanel {

	private static final String[] AXIS_KEYS = {
			"skin.ui.axis.0", "skin.ui.axis.1", "skin.ui.axis.2",
			"skin.ui.axis.3", "skin.ui.axis.4", "skin.ui.axis.5"
	};

	static final float HOVER_EXPAND_DELAY_SECONDS = 0.105f;
	static final float HOVER_RETRACT_DELAY_SECONDS = 0.320f;
	static final float DRAWER_ANIM_SECONDS = 0.180f;
	static final float EDGE_HOTZONE_WIDTH = 30f;
	static final float HANDLE_WIDTH = 30f;
	static final float HANDLE_HEIGHT = 128f;
	private static final float DRAG_DETACH_THRESHOLD_PX = 3f;

	private static final float DROPDOWN_FADE_SECONDS = 0.10f;
	private static final float DROPDOWN_MARGIN = 8f;
	private static final float DROPDOWN_ITEM_HEIGHT = 28f;
	private static final float DROPDOWN_MAX_HEIGHT = 260f;

	private static final float TRANSITION_FADE_OUT_SECONDS = 0.11f;
	private static final float TRANSITION_FADE_IN_SECONDS = 0.18f;
	private static final float TRANSITION_MAX_ALPHA = 0.85f;

	enum TransitionPhase {
		IDLE,
		FADING_OUT,
		SWAPPING,
		FADING_IN
	}

	private MenuTheme theme;
	private Label.LabelStyle smallTextStyle;
	private final SkinSettingsController controller;
	private final Runnable onBack, onClose;
	private Consumer<Boolean> numericEditStateListener;
	private Consumer<Float> liveScaleListener;
	private Runnable scaleCommittedListener;
	private boolean cornerScalingActive;
	private boolean edgeResizingActive;
	private boolean headerDraggingActive;
	private TextButton activeCloseButton;
	private TextButton activeResetLayoutButton;
	private TextButton activePinButton;
	private TextButton activeCollapseButton;

	// Right-edge hover/retract/pin drawer state (active ONLY while root.isVisible() && isDockedDrawer())
	private boolean drawerExpanded = true;
	private boolean drawerPinned;
	private float drawerSlideT = 1f;
	private float hoverExpandTimer;
	private float hoverRetractTimer;
	private boolean pointerKnown;
	private boolean pointerHasEnteredDrawerSinceOpen;
	private float lastPointerStageX = -1f;
	private float lastPointerStageY = -1f;
	private int lastRawGdxX = Integer.MIN_VALUE;
	private int lastRawGdxY = Integer.MIN_VALUE;
	private boolean retractAfterApply;
	private boolean drawerSteppedExternally;
	private Table drawerHandle;
	private Image drawerHandleDirtyDot;
	private boolean drawerHandleHovered;
	private Stage pointerListenerStage;
	private InputListener stagePointerListener;

	private final Table root = new Table() {
		@Override
		public void act(float delta) {
			super.act(delta);
			actDropdownFade(delta);
			if (drawerSteppedExternally) {
				drawerSteppedExternally = false;
			} else {
				stepDrawer(delta);
			}
			if (transitionSteppedExternally) {
				transitionSteppedExternally = false;
			} else {
				stepTransition(delta);
			}
		}

		@Override
		public void draw(Batch batch, float parentAlpha) {
			super.draw(batch, parentAlpha);
			if (theme == null) {
				return;
			}
			final float alpha = parentAlpha * getColor().a;
			if (isDockedDrawer()) {
				// Crisp 1px left architectural hairline separating drawer from unobstructed playfield
				batch.setColor(theme.cRule.r, theme.cRule.g, theme.cRule.b, alpha);
				theme.solid.draw(batch, getX(), getY(), 1f, getHeight());
				batch.setColor(Color.WHITE);
			} else if (theme.resizeCornerGrip != null) {
				batch.setColor(theme.cMuted.r, theme.cMuted.g, theme.cMuted.b, 0.72f * alpha);
				theme.resizeCornerGrip.draw(batch, getX() + getWidth() - 14f, getY() + 4f, 10f, 10f);
				batch.setColor(Color.WHITE);
			}
		}

		@Override
		public void setVisible(boolean visible) {
			final boolean wasVisible = isVisible();
			super.setVisible(visible);
			if (!visible) {
				cornerScalingActive = false;
				edgeResizingActive = false;
				headerDraggingActive = false;
				retractAfterApply = false;
				closeDropdown();
				cancelTransition();
				detachDrawerOverlay();
			} else if (!wasVisible) {
				attachDrawerOverlay();
				syncDrawerPositionImmediate();
			}
		}

		@Override
		protected void setStage(Stage stage) {
			if (stage == null) {
				cornerScalingActive = false;
				edgeResizingActive = false;
				headerDraggingActive = false;
				retractAfterApply = false;
				closeDropdown();
				cancelTransition();
				detachDrawerOverlay();
			}
			super.setStage(stage);
			if (stage != null && isVisible()) {
				attachDrawerOverlay();
				syncDrawerPositionImmediate();
			}
		}
	};
	private final Table contentFrame = new Table();
	private ScrollPane activeScrollPane;
	private float preferredHeight = SkinSettingsController.DEFAULT_PANEL_HEIGHT;
	private float lastViewportWidth = 1280f;
	private float lastViewportHeight = 720f;

	// Floating scrollable dropdown popover state
	private Actor dropdownBackdrop;
	private Table dropdownPopover;
	private TextButton dropdownTriggerButton;
	private TextButton.TextButtonStyle dropdownTriggerOriginalStyle;
	private String openDropdownTriggerName;
	private float dropdownFadeElapsed;

	// 3-stage skin-switch curtain transition state (strictly behind root)
	private TransitionPhase transitionPhase = TransitionPhase.IDLE;
	private float transitionElapsed;
	private float transitionAlpha;
	private boolean transitionSteppedExternally;
	private Table transitionCurtain;
	private Table transitionLoadingPill;

	public SkinSettingsPanel(SkinSettingsController controller, BitmapFont font,
			TextureRegionDrawable whiteDrawable, Runnable onBack, Runnable onClose) {
		this(controller, new MenuTheme(font, font, font, Objects.requireNonNull(whiteDrawable)), onBack, onClose);
	}

	SkinSettingsPanel(SkinSettingsController controller, MenuTheme theme, Runnable onBack, Runnable onClose) {
		this.controller = Objects.requireNonNull(controller, "controller");
		this.theme = Objects.requireNonNull(theme);
		this.smallTextStyle = new Label.LabelStyle(theme.small, theme.cText);
		this.onBack = onBack != null ? onBack : () -> {};
		this.onClose = onClose != null ? onClose : () -> {};
		root.setTouchable(Touchable.enabled);
		updateRootSurfaceBackground();
		contentFrame.top().left().pad(12f, 14f, 12f, 14f);
		root.add(contentFrame).grow();
		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		root.setPosition(controller.getPanelX(), controller.getPanelY());
		attachResizeAndScaleGestures();
	}

	private void attachResizeAndScaleGestures() {
		FloatingPanelLayout.attachResizeAndScaleListener(root, new FloatingPanelLayout.GestureHost() {
			@Override
			public float getPanelX() {
				return controller.getPanelX();
			}

			@Override
			public float getPanelY() {
				return controller.getPanelY();
			}

			@Override
			public float getPanelWidth() {
				return controller.getPanelWidth();
			}

			@Override
			public float getPanelHeight() {
				return controller.getPanelHeight();
			}

			@Override
			public float getUserScale() {
				return controller.getPanelScale();
			}

			@Override
			public int getLogicalViewportWidth() {
				if (Gdx.graphics != null && Gdx.graphics.getWidth() > 0) {
					return Gdx.graphics.getWidth();
				}
				return Math.max(1, Math.round(resolveViewportWidth()));
			}

			@Override
			public int getLogicalViewportHeight() {
				if (Gdx.graphics != null && Gdx.graphics.getHeight() > 0) {
					return Gdx.graphics.getHeight();
				}
				return Math.max(1, Math.round(resolveViewportHeight()));
			}

			@Override
			public boolean isProtectedTarget(Actor target) {
				return isDescendant(target, activeCloseButton)
						|| isDescendant(target, activeResetLayoutButton)
						|| isDescendant(target, activePinButton)
						|| isDescendant(target, activeCollapseButton);
			}

			@Override
			public void onGestureStart(FloatingPanelLayout.Handle handle) {
				closeDropdown();
				MenuWidgets.cancelAllNumericEdits();
				edgeResizingActive = true;
				if (handle.isCorner()) {
					cornerScalingActive = true;
				}
				root.toFront();
			}

			@Override
			public void onEdgeResized(float newX, float newY, float newW, float newH, float worldW, float worldH) {
				controller.setUserPanelBounds(newX, newY, newW, newH, worldW, worldH);
				updateRootSurfaceBackground();
				detachDrawerHandleOnly();
				root.setBounds(controller.getPanelX(), controller.getPanelY(),
						controller.getPanelWidth(), controller.getPanelHeight());
				root.invalidateHierarchy();
				root.validate();
			}

			@Override
			public void onLiveScaled(float newUserScale, float newEffScale,
					float newX, float newY, float newWorldW, float newWorldH) {
				controller.setPanelScale(newUserScale);
				controller.setPanelPosition(newX, newY, newWorldW, newWorldH);
				updateRootSurfaceBackground();
				detachDrawerHandleOnly();
				lastViewportWidth = newWorldW;
				lastViewportHeight = newWorldH;
				if (liveScaleListener != null) {
					liveScaleListener.accept(newEffScale);
				}
				if (transitionCurtain != null) {
					transitionCurtain.setBounds(0f, 0f, newWorldW, newWorldH);
				}
				root.setPosition(controller.getPanelX(), controller.getPanelY());
			}

			@Override
			public void onGestureEnd(FloatingPanelLayout.Handle handle, boolean scaleChanged) {
				cornerScalingActive = false;
				edgeResizingActive = false;
				controller.commitPanelLayout();
				if (handle.isCorner() && scaleChanged) {
					if (scaleCommittedListener != null) {
						scaleCommittedListener.run();
					}
				} else if (handle.isEdge()) {
					rebuild();
				}
			}
		});
	}

	private static boolean isDescendant(Actor target, Actor ancestor) {
		return target != null && ancestor != null && (target == ancestor || target.isDescendantOf(ancestor));
	}

	void setScaleCallbacks(Consumer<Float> onLiveScaleChanged, Runnable onScaleCommitted) {
		this.liveScaleListener = onLiveScaleChanged;
		this.scaleCommittedListener = onScaleCommitted;
	}

	boolean isCornerScaling() {
		return cornerScalingActive;
	}

	public Actor getRootActor() {
		return root;
	}

	public boolean isDockedDrawer() {
		return controller.isDockedDrawer();
	}

	public boolean isDrawerExpanded() {
		return !isDockedDrawer() || drawerExpanded;
	}

	public boolean isDrawerPinned() {
		return drawerPinned;
	}

	public void setDrawerPinned(boolean pinned) {
		this.drawerPinned = pinned;
		if (pinned) {
			drawerExpanded = true;
			hoverRetractTimer = 0f;
			hoverExpandTimer = 0f;
			retractAfterApply = false;
			syncDrawerPositionImmediate();
		}
		if (root.isVisible() && contentFrame.getChildren().size > 0) {
			rebuild();
		}
	}

	public void expandDrawer() {
		drawerExpanded = true;
		pointerHasEnteredDrawerSinceOpen = true;
		hoverExpandTimer = 0f;
		hoverRetractTimer = 0f;
		retractAfterApply = false;
		root.setTouchable(Touchable.enabled);
		if (drawerHandle != null) {
			drawerHandle.setVisible(false);
		}
	}

	public void collapseDrawer() {
		if (!isDockedDrawer() || drawerPinned) {
			return;
		}
		closeDropdown();
		MenuWidgets.cancelAllNumericEdits();
		drawerExpanded = false;
		hoverExpandTimer = 0f;
		hoverRetractTimer = 0f;
	}

	public float getDrawerSlideProgress() {
		return isDockedDrawer() ? drawerSlideT : 1f;
	}

	public void onPanelOpened() {
		drawerExpanded = true;
		drawerSlideT = 1f;
		hoverExpandTimer = 0f;
		hoverRetractTimer = 0f;
		pointerKnown = false;
		pointerHasEnteredDrawerSinceOpen = false;
		lastRawGdxX = Gdx.input != null ? Gdx.input.getX() : Integer.MIN_VALUE;
		lastRawGdxY = Gdx.input != null ? Gdx.input.getY() : Integer.MIN_VALUE;
		retractAfterApply = false;
		attachDrawerOverlay();
		syncDrawerPositionImmediate();
	}

	public void onPanelClosed() {
		closeDropdown();
		cancelTransition();
		retractAfterApply = false;
		detachDrawerOverlay();
	}

	public void actDrawer(float delta) {
		drawerSteppedExternally = true;
		stepDrawer(delta);
	}

	Actor getDrawerHandleActorForTest() {
		return drawerHandle;
	}

	private boolean canAutoRetract() {
		if (!isDockedDrawer() || drawerPinned) {
			return false;
		}
		if (isDropdownOpen() || isTransitionActive()) {
			return false;
		}
		if (MenuWidgets.isAnySliderDragging() || MenuWidgets.isAnyNumericEditing()) {
			return false;
		}
		if (activeScrollPane != null && (activeScrollPane.isDragging() || activeScrollPane.isPanning())) {
			return false;
		}
		if (headerDraggingActive || edgeResizingActive || cornerScalingActive) {
			return false;
		}
		if (isAnyButtonPressed(root)) {
			return false;
		}
		return true;
	}

	private static boolean isAnyButtonPressed(Actor actor) {
		if (actor == null || !actor.isVisible()) {
			return false;
		}
		if (actor instanceof com.badlogic.gdx.scenes.scene2d.ui.Button b
				&& b.getClickListener().getPressedPointer() != -1) {
			return true;
		}
		if (actor instanceof Group group) {
			final var children = group.getChildren();
			for (int i = 0; i < children.size; i++) {
				if (isAnyButtonPressed(children.get(i))) {
					return true;
				}
			}
		}
		return false;
	}

	private boolean isPointInsideDrawerOrPopover(float stageX, float stageY) {
		final float rx = root.getX();
		final float ry = root.getY();
		final float rw = root.getWidth();
		final float rh = root.getHeight();
		if (stageX >= rx - 4f && stageX <= rx + rw + 4f && stageY >= ry - 2f && stageY <= ry + rh + 2f) {
			return true;
		}
		if (dropdownPopover != null) {
			final float px = dropdownPopover.getX();
			final float py = dropdownPopover.getY();
			final float pw = dropdownPopover.getWidth();
			final float ph = dropdownPopover.getHeight();
			if (stageX >= px - 4f && stageX <= px + pw + 4f && stageY >= py - 4f && stageY <= py + ph + 4f) {
				return true;
			}
		}
		return false;
	}

	private void attachDrawerOverlay() {
		final Stage stage = root.getStage();
		if (stage == null || !root.isVisible()) {
			return;
		}
		if (pointerListenerStage != stage) {
			detachStagePointerListener();
			pointerListenerStage = stage;
			lastRawGdxX = Gdx.input != null ? Gdx.input.getX() : Integer.MIN_VALUE;
			lastRawGdxY = Gdx.input != null ? Gdx.input.getY() : Integer.MIN_VALUE;
			stagePointerListener = new InputListener() {
				@Override
				public boolean mouseMoved(InputEvent event, float x, float y) {
					recordPointerPosition(event.getStageX(), event.getStageY());
					return false;
				}

				@Override
				public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
					final float sx = event.getStageX();
					final float sy = event.getStageY();
					recordPointerPosition(sx, sy);
					final Actor target = event.getTarget();
					if (drawerHandle != null && isDescendant(target, drawerHandle)) {
						return false;
					}
					if (drawerExpanded && isDockedDrawer() && canAutoRetract()
							&& !isPointInsideDrawerOrPopover(sx, sy)) {
						collapseDrawer();
					}
					return false;
				}

				@Override
				public void touchDragged(InputEvent event, float x, float y, int pointer) {
					recordPointerPosition(event.getStageX(), event.getStageY());
				}

				@Override
				public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
					recordPointerPosition(event.getStageX(), event.getStageY());
				}
			};
			stage.addCaptureListener(stagePointerListener);
		}
		if (isDockedDrawer()) {
			ensureDrawerHandleAttached(stage);
		} else {
			detachDrawerHandleOnly();
		}
	}

	private void recordPointerPosition(float stageX, float stageY) {
		if (!Float.isFinite(stageX) || !Float.isFinite(stageY)) {
			return;
		}
		lastPointerStageX = stageX;
		lastPointerStageY = stageY;
		pointerKnown = true;
		if (drawerExpanded && isDockedDrawer() && isPointInsideDrawerOrPopover(stageX, stageY)) {
			pointerHasEnteredDrawerSinceOpen = true;
		}
	}

	private void detachStagePointerListener() {
		if (pointerListenerStage != null && stagePointerListener != null) {
			pointerListenerStage.removeCaptureListener(stagePointerListener);
		}
		pointerListenerStage = null;
		stagePointerListener = null;
	}

	private void detachDrawerHandleOnly() {
		if (drawerHandle != null) {
			drawerHandle.remove();
			drawerHandle = null;
		}
		drawerHandleDirtyDot = null;
		drawerHandleHovered = false;
	}

	private void detachDrawerOverlay() {
		detachStagePointerListener();
		detachDrawerHandleOnly();
		hoverExpandTimer = 0f;
		hoverRetractTimer = 0f;
		pointerKnown = false;
		pointerHasEnteredDrawerSinceOpen = false;
	}

	private void ensureDrawerHandleAttached(Stage stage) {
		if (stage == null || !root.isVisible() || !isDockedDrawer()) {
			detachDrawerHandleOnly();
			return;
		}
		if (drawerHandle == null) {
			drawerHandle = buildDrawerHandle();
		}
		if (drawerHandle.getStage() != stage) {
			stage.addActor(drawerHandle);
		}
		layoutDrawerHandle();
		refreshDrawerHandleState();
	}

	private Table buildDrawerHandle() {
		final Table handle = new Table() {
			@Override
			public void draw(Batch batch, float parentAlpha) {
				super.draw(batch, parentAlpha);
				if (theme != null) {
					final float alpha = parentAlpha * getColor().a;
					batch.setColor(theme.cBtnBorder.r, theme.cBtnBorder.g, theme.cBtnBorder.b, alpha);
					theme.solid.draw(batch, getX(), getY(), 1f, getHeight());
					theme.solid.draw(batch, getX(), getY(), getWidth(), 1f);
					theme.solid.draw(batch, getX(), getY() + getHeight() - 1f, getWidth(), 1f);
					batch.setColor(Color.WHITE);
				}
			}
		};
		handle.setName("SKIN_DRAWER_HANDLE");
		handle.setTouchable(Touchable.enabled);
		handle.center().pad(8f, 3f, 8f, 3f);

		drawerHandleDirtyDot = new Image(theme.circle);
		drawerHandleDirtyDot.setTouchable(Touchable.disabled);
		handle.add(drawerHandleDirtyDot).size(6f, 6f).padBottom(6f).row();

		final Image expandIcon = theme.icon(Symbol.DRAWER_EXPAND, theme.cText);
		handle.add(expandIcon).size(14f, 14f).padBottom(6f).row();

		final String tag = MenuI18n.t("skin.ui.handleTag");
		final Label.LabelStyle tagStyle = new Label.LabelStyle(theme.smallBold, theme.cSoft);
		final int maxChars = Math.min(tag.length(), 4);
		for (int i = 0; i < maxChars; i++) {
			final Label ch = new Label(String.valueOf(tag.charAt(i)), tagStyle);
			ch.setAlignment(Align.center);
			ch.setTouchable(Touchable.disabled);
			handle.add(ch).center().padBottom(i + 1 < maxChars ? 1f : 0f).row();
		}

		handle.addListener(new InputListener() {
			@Override
			public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
				if (pointer == -1) {
					drawerHandleHovered = true;
					refreshDrawerHandleState();
				}
			}

			@Override
			public void exit(InputEvent event, float x, float y, int pointer, Actor toActor) {
				if (pointer == -1) {
					drawerHandleHovered = false;
					refreshDrawerHandleState();
				}
			}

			@Override
			public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
				expandDrawer();
				root.toFront();
				event.stop();
				return true;
			}
		});
		return handle;
	}

	private void layoutDrawerHandle() {
		if (drawerHandle == null) {
			return;
		}
		final float vpW = resolveViewportWidth();
		final float vpH = resolveViewportHeight();
		final float h = Math.max(72f, Math.min(HANDLE_HEIGHT, vpH - 16f));
		final float x = Math.round(vpW - HANDLE_WIDTH);
		final float y = Math.round((vpH - h) * 0.5f);
		drawerHandle.setBounds(x, y, HANDLE_WIDTH, h);
	}

	private void refreshDrawerHandleState() {
		if (drawerHandle == null || theme == null) {
			return;
		}
		final Color bg = drawerHandleHovered ? theme.cHover : theme.cSidebar;
		drawerHandle.setBackground(theme.solid.tint(bg));
		if (drawerHandleDirtyDot != null) {
			final Color dotColor = controller.hasPendingChanges() ? theme.cDanger : theme.cTeal;
			drawerHandleDirtyDot.setColor(dotColor);
		}
		drawerHandle.setVisible(root.isVisible() && isDockedDrawer() && !drawerExpanded && drawerSlideT < 0.25f);
	}

	private void updateRootSurfaceBackground() {
		if (theme == null) {
			return;
		}
		root.setBackground(isDockedDrawer() ? theme.solid.tint(theme.cSidebar) : theme.cardBg);
	}

	private void syncDrawerPositionImmediate() {
		if (!isDockedDrawer()) {
			drawerSlideT = 1f;
			root.setPosition(Math.round(controller.getPanelX()), Math.round(controller.getPanelY()));
			root.setTouchable(Touchable.enabled);
			detachDrawerHandleOnly();
			return;
		}
		final float vpW = resolveViewportWidth();
		final float anchoredX = controller.getPanelX();
		final float hiddenX = vpW + 4f;
		final float t = Math.max(0f, Math.min(1f, drawerSlideT));
		final float eased = drawerExpanded
				? (1f - (1f - t) * (1f - t) * (1f - t))
				: (t * t * (3f - 2f * t));
		final float visualX = hiddenX + (anchoredX - hiddenX) * eased;
		root.setPosition(Math.round(visualX), Math.round(controller.getPanelY()));
		root.setTouchable(t > 0.15f ? Touchable.enabled : Touchable.disabled);
		if (drawerHandle != null) {
			layoutDrawerHandle();
			refreshDrawerHandleState();
		}
	}

	private void stepDrawer(float delta) {
		final Stage stage = root.getStage();
		if (!root.isVisible() || stage == null) {
			detachDrawerOverlay();
			return;
		}
		if (!isDockedDrawer()) {
			drawerExpanded = true;
			drawerSlideT = 1f;
			hoverExpandTimer = 0f;
			hoverRetractTimer = 0f;
			detachDrawerHandleOnly();
			root.setTouchable(Touchable.enabled);
			return;
		}
		attachDrawerOverlay();

		// Only poll hardware Gdx.input when the real OS cursor actually moved so synthetic Stage.mouseMoved() tests stay exact.
		if (Gdx.input != null) {
			final int rawX = Gdx.input.getX();
			final int rawY = Gdx.input.getY();
			if (lastRawGdxX == Integer.MIN_VALUE) {
				lastRawGdxX = rawX;
				lastRawGdxY = rawY;
			} else if (rawX != lastRawGdxX || rawY != lastRawGdxY) {
				lastRawGdxX = rawX;
				lastRawGdxY = rawY;
				final Vector2 stagePos = stage.screenToStageCoordinates(new Vector2(rawX, rawY));
				recordPointerPosition(stagePos.x, stagePos.y);
			}
		}

		final float safeDt = Float.isFinite(delta) ? Math.max(0f, delta) : 0f;
		final float vpW = resolveViewportWidth();
		final float vpH = resolveViewportHeight();
		final boolean inDrawer = pointerKnown && isPointInsideDrawerOrPopover(lastPointerStageX, lastPointerStageY);
		final boolean inEdgeZone = pointerKnown
				&& lastPointerStageX >= vpW - EDGE_HOTZONE_WIDTH
				&& lastPointerStageX <= vpW + 4f
				&& lastPointerStageY >= 0f
				&& lastPointerStageY <= vpH;

		if (drawerExpanded) {
			hoverExpandTimer = 0f;
			if (inDrawer) {
				pointerHasEnteredDrawerSinceOpen = true;
				hoverRetractTimer = 0f;
			} else if (pointerHasEnteredDrawerSinceOpen && canAutoRetract()) {
				hoverRetractTimer += safeDt;
				if (hoverRetractTimer >= HOVER_RETRACT_DELAY_SECONDS) {
					drawerExpanded = false;
					hoverRetractTimer = 0f;
				}
			} else {
				hoverRetractTimer = 0f;
			}
		} else {
			hoverRetractTimer = 0f;
			if (inEdgeZone) {
				hoverExpandTimer += safeDt;
				if (hoverExpandTimer >= HOVER_EXPAND_DELAY_SECONDS) {
					drawerExpanded = true;
					pointerHasEnteredDrawerSinceOpen = true;
					hoverExpandTimer = 0f;
				}
			} else {
				hoverExpandTimer = 0f;
			}
		}

		final float targetT = drawerExpanded ? 1f : 0f;
		if (Math.abs(drawerSlideT - targetT) > 0.0001f) {
			final float step = safeDt / DRAWER_ANIM_SECONDS;
			if (drawerExpanded) {
				drawerSlideT = Math.min(1f, drawerSlideT + step);
			} else {
				drawerSlideT = Math.max(0f, drawerSlideT - step);
			}
		}
		drawerHandleHovered = !drawerExpanded && inEdgeZone;
		syncDrawerPositionImmediate();
	}

	public boolean isDropdownOpen() {
		return dropdownPopover != null;
	}

	public boolean closeDropdown() {
		if (dropdownPopover == null && dropdownBackdrop == null) {
			return false;
		}
		if (dropdownPopover != null) {
			dropdownPopover.remove();
			dropdownPopover = null;
		}
		if (dropdownBackdrop != null) {
			dropdownBackdrop.remove();
			dropdownBackdrop = null;
		}
		if (dropdownTriggerButton != null && dropdownTriggerOriginalStyle != null) {
			dropdownTriggerButton.setStyle(dropdownTriggerOriginalStyle);
		}
		dropdownTriggerButton = null;
		dropdownTriggerOriginalStyle = null;
		openDropdownTriggerName = null;
		dropdownFadeElapsed = 0f;
		final Stage stage = root.getStage();
		if (stage != null && activeScrollPane != null && activeScrollPane.getStage() == stage) {
			stage.setScrollFocus(activeScrollPane);
		}
		return true;
	}

	public boolean isTransitionActive() {
		return transitionPhase != TransitionPhase.IDLE;
	}

	public void cancelTransition() {
		if (transitionCurtain != null) {
			transitionCurtain.remove();
			transitionCurtain = null;
		}
		transitionLoadingPill = null;
		transitionPhase = TransitionPhase.IDLE;
		transitionElapsed = 0f;
		transitionAlpha = 0f;
		transitionSteppedExternally = false;
	}

	public void requestAnimatedApply() {
		closeDropdown();
		retractAfterApply = isDockedDrawer() && !drawerPinned;
		final Stage stage = root.getStage();
		if (stage == null) {
			controller.applyLive();
			rebuild();
			if (retractAfterApply && !controller.isStatusError()) {
				retractAfterApply = false;
				collapseDrawer();
				drawerSlideT = 0f;
				syncDrawerPositionImmediate();
			} else {
				retractAfterApply = false;
			}
			return;
		}
		if (transitionPhase == TransitionPhase.FADING_OUT || transitionPhase == TransitionPhase.SWAPPING) {
			// Coalesce rapid clicks/switches: keep curtain running and apply ONLY the latest target once.
			refreshTransitionCurtainVisual();
			return;
		}
		if (transitionPhase == TransitionPhase.FADING_IN) {
			// Smoothly reverse from current curtain alpha back toward full veil with zero visual pop.
			final float progress = Math.max(0f, Math.min(1f, transitionAlpha / TRANSITION_MAX_ALPHA));
			final float t = 1f - (float) Math.sqrt(Math.max(0f, 1f - progress));
			transitionElapsed = t * TRANSITION_FADE_OUT_SECONDS;
			transitionPhase = TransitionPhase.FADING_OUT;
			ensureCurtainAttached(stage);
			if (transitionLoadingPill != null) {
				transitionLoadingPill.setVisible(true);
			}
			refreshTransitionCurtainVisual();
			return;
		}
		transitionPhase = TransitionPhase.FADING_OUT;
		transitionElapsed = 0f;
		transitionAlpha = 0f;
		ensureCurtainAttached(stage);
		if (transitionLoadingPill != null) {
			transitionLoadingPill.setVisible(true);
		}
		applyCurtainAlpha(0f);
	}

	public void actTransition(float delta) {
		transitionSteppedExternally = true;
		stepTransition(delta);
	}

	TransitionPhase getTransitionPhaseForTest() {
		return transitionPhase;
	}

	void setNumericEditStateListener(Consumer<Boolean> listener) {
		this.numericEditStateListener = listener;
	}

	void setTheme(MenuTheme nextTheme) {
		if (nextTheme == null || nextTheme == this.theme) {
			return;
		}
		this.theme = nextTheme;
		this.smallTextStyle = new Label.LabelStyle(theme.small, theme.cText);
		closeDropdown();
		detachDrawerHandleOnly();
		root.setTouchable(Touchable.enabled);
		updateRootSurfaceBackground();
		if (transitionCurtain != null) {
			refreshTransitionCurtainVisual();
		}
		if (root.isVisible() && contentFrame.getChildren().size > 0) {
			rebuild();
		}
	}

	public void clampToViewport(float viewportWidth, float viewportHeight) {
		final boolean viewportChanged = (Float.isFinite(viewportWidth) && viewportWidth > 0f
				&& Math.abs(viewportWidth - lastViewportWidth) > 0.5f)
				|| (Float.isFinite(viewportHeight) && viewportHeight > 0f
				&& Math.abs(viewportHeight - lastViewportHeight) > 0.5f);
		if (Float.isFinite(viewportWidth) && viewportWidth > 0f) {
			lastViewportWidth = viewportWidth;
		}
		if (Float.isFinite(viewportHeight) && viewportHeight > 0f) {
			lastViewportHeight = viewportHeight;
		}
		if (viewportChanged) {
			closeDropdown();
		}
		if (transitionCurtain != null) {
			transitionCurtain.setBounds(0f, 0f, lastViewportWidth, lastViewportHeight);
		}
		controller.applyViewportLayout(
				lastViewportWidth,
				lastViewportHeight,
				SkinSettingsController.DEFAULT_PANEL_WIDTH,
				preferredHeight);
		updateRootSurfaceBackground();
		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		syncDrawerPositionImmediate();
	}

	public void rebuild() {
		rebuild(true);
	}

	private void rebuild(boolean preserveTop) {
		closeDropdown();
		MenuWidgets.cancelAllNumericEdits();
		this.smallTextStyle = new Label.LabelStyle(theme.small, theme.cText);
		final float savedScrollY = activeScrollPane != null ? activeScrollPane.getScrollY() : 0f;
		final boolean docked = isDockedDrawer();
		final float vpWNow = resolveViewportWidth();
		final float vpHNow = resolveViewportHeight();
		if (docked) {
			controller.applyViewportLayout(vpWNow, vpHNow,
					SkinSettingsController.DEFAULT_PANEL_WIDTH, vpHNow);
		}
		final boolean narrow = controller.getPanelWidth() < 340f;
		final boolean shortPanel = controller.getPanelHeight() < 260f;
		root.setTouchable(drawerSlideT > 0.15f || !docked ? Touchable.enabled : Touchable.disabled);
		updateRootSurfaceBackground();
		contentFrame.clearChildren();
		contentFrame.pad(shortPanel ? 8f : 12f, narrow ? 10f : 14f, shortPanel ? 8f : 12f, narrow ? 10f : 14f);
		contentFrame.defaults().growX().spaceBottom(shortPanel ? 4f : 8f);

		// 1. Header (eyebrow pills + title + Pin / Hide / Reset / Close)
		final Table titleBar = new Table();
		titleBar.pad(0f, 0f, shortPanel ? 4f : 8f, 0f);
		titleBar.setTouchable(Touchable.enabled);

		final Table headerLeft = new Table();
		headerLeft.left().top();
		headerLeft.setTouchable(Touchable.disabled);

		final Table eyebrow = new Table();
		eyebrow.left();
		if (!narrow) {
			eyebrow.add(tagPill(
					MenuI18n.t(docked ? "skin.ui.drawerTag" : "skin.ui.floatingTag"),
					theme.tagKicker, theme.kicker)).spaceRight(6f);
		}
		if (controller.isSwitchingToDifferentSkin()) {
			eyebrow.add(statusCapsule(theme.capsuleWarn, theme.cGold,
					MenuI18n.t("skin.ui.pendingSkin"), theme.hint)).spaceRight(6f);
		} else if (controller.hasPendingChanges()) {
			eyebrow.add(statusCapsule(theme.capsuleWarn, theme.cGold,
					MenuI18n.t("skin.ui.unsavedDraft"), theme.hint)).spaceRight(6f);
		} else {
			eyebrow.add(statusCapsule(theme.capsuleOk, theme.cTeal,
					MenuI18n.t("ui.play.timing.immediate"), theme.teal)).spaceRight(6f);
		}
		final String sideMeta = narrow
				? controller.getSideLabel()
				: (controller.getScreenLabel() + " · " + controller.getSideLabel());
		final Label screenInfo = truncate(sideMeta, theme.faint);
		eyebrow.add(screenInfo).minWidth(0f).growX().left();
		headerLeft.add(eyebrow).left().growX().spaceBottom(shortPanel ? 2f : 4f).row();

		final Table titleRow = new Table();
		titleRow.left();
		titleRow.add(theme.icon(Symbol.GRIP, theme.cMuted)).size(narrow ? 14f : 16f).spaceRight(narrow ? 5f : 6f);
		titleRow.add(truncate(MenuI18n.t("skin.ui.title"), narrow ? theme.emphasis : theme.title))
				.minWidth(0f).growX().left();
		headerLeft.add(titleRow).left().growX();

		final TextButton pinBtn = iconActionButton(
				Symbol.PIN,
				drawerPinned ? theme.primarySmall : theme.miniIconBtn,
				drawerPinned ? theme.cOnAccent : theme.cSoft,
				() -> setDrawerPinned(!drawerPinned));
		pinBtn.setName("SKIN_DRAWER_PIN");

		final TextButton collapseBtn = iconActionButton(
				Symbol.DRAWER_COLLAPSE,
				theme.miniIconBtn,
				theme.cSoft,
				() -> {
					if (drawerPinned) {
						drawerPinned = false;
					}
					collapseDrawer();
				});
		collapseBtn.setName("SKIN_DRAWER_COLLAPSE");

		final Runnable resetLayoutAction = () -> {
			closeDropdown();
			final int logicalW = Gdx.graphics != null && Gdx.graphics.getWidth() > 0
					? Gdx.graphics.getWidth()
					: Math.max(1, Math.round(resolveViewportWidth()));
			final int logicalH = Gdx.graphics != null && Gdx.graphics.getHeight() > 0
					? Gdx.graphics.getHeight()
					: Math.max(1, Math.round(resolveViewportHeight()));
			final float baseScale = FloatingPanelLayout.baseFloatingScale(logicalW, logicalH);
			final float resetWorldW = logicalW / baseScale;
			final float resetWorldH = logicalH / baseScale;
			controller.resetPanelLayout(resetWorldW, resetWorldH);
			drawerExpanded = true;
			drawerSlideT = 1f;
			drawerPinned = false;
			hoverExpandTimer = 0f;
			hoverRetractTimer = 0f;
			lastViewportWidth = resetWorldW;
			lastViewportHeight = resetWorldH;
			if (liveScaleListener != null) {
				liveScaleListener.accept(baseScale);
			}
			if (scaleCommittedListener != null) {
				scaleCommittedListener.run();
			}
			rebuild(false);
		};
		final boolean iconResetBtn = narrow && docked;
		final TextButton resetLayoutBtn = iconResetBtn
				? iconActionButton(Symbol.RESET, theme.miniIconBtn, theme.cSoft, resetLayoutAction)
				: button(MenuI18n.t("floating.ui.resetLayout"), theme.quiet, resetLayoutAction);
		resetLayoutBtn.setName("SKIN_RESET_LAYOUT");
		if (!iconResetBtn) {
			resetLayoutBtn.pad(2f, narrow ? 5f : 8f, 2f, narrow ? 5f : 8f);
		}

		final TextButton closeButton = iconActionButton(Symbol.CLOSE, theme.miniIconBtn, theme.cSoft, () -> {
			closeDropdown();
			cancelTransition();
			onClose.run();
		});
		closeButton.setName("SKIN_CLOSE");

		activePinButton = docked ? pinBtn : null;
		activeCollapseButton = docked ? collapseBtn : null;
		activeResetLayoutButton = resetLayoutBtn;
		activeCloseButton = closeButton;

		titleBar.add(headerLeft).growX().minWidth(0f).left().spaceRight(6f);
		if (docked) {
			titleBar.add(pinBtn).size(26f, 26f).top().right().spaceRight(4f);
			titleBar.add(collapseBtn).size(26f, 26f).top().right().spaceRight(4f);
		}
		if (iconResetBtn) {
			titleBar.add(resetLayoutBtn).size(26f, 26f).top().right().spaceRight(4f);
		} else {
			titleBar.add(resetLayoutBtn).height(26f).top().right().spaceRight(4f);
		}
		titleBar.add(closeButton).size(26f, 26f).top().right();

		titleBar.addListener(new InputListener() {
			private float startStageX;
			private float startStageY;
			private float lastStageX;
			private float lastStageY;
			private boolean dragging;
			private boolean movedPastThreshold;

			@Override
			public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
				final Actor target = event.getTarget();
				if (isDescendant(target, closeButton)
						|| isDescendant(target, resetLayoutBtn)
						|| isDescendant(target, activePinButton)
						|| isDescendant(target, activeCollapseButton)) {
					dragging = false;
					return false;
				}
				closeDropdown();
				startStageX = event.getStageX();
				startStageY = event.getStageY();
				lastStageX = startStageX;
				lastStageY = startStageY;
				dragging = true;
				movedPastThreshold = !isDockedDrawer();
				headerDraggingActive = true;
				root.toFront();
				event.stop();
				return true;
			}

			@Override
			public void touchDragged(InputEvent event, float x, float y, int pointer) {
				if (!dragging) {
					return;
				}
				final float stageX = event.getStageX();
				final float stageY = event.getStageY();
				if (!movedPastThreshold) {
					if (Math.hypot(stageX - startStageX, stageY - startStageY) < DRAG_DETACH_THRESHOLD_PX) {
						return;
					}
					movedPastThreshold = true;
					final float dx = stageX - startStageX;
					final float dy = stageY - startStageY;
					lastStageX = stageX;
					lastStageY = stageY;
					final float vpW = resolveViewportWidth();
					final float vpH = resolveViewportHeight();
					controller.dragBy(dx, dy, vpW, vpH);
					updateRootSurfaceBackground();
					detachDrawerHandleOnly();
					root.setPosition(controller.getPanelX(), controller.getPanelY());
					event.stop();
					return;
				}
				final float dx = stageX - lastStageX;
				final float dy = stageY - lastStageY;
				lastStageX = stageX;
				lastStageY = stageY;
				final float vpW = resolveViewportWidth();
				final float vpH = resolveViewportHeight();
				controller.dragBy(dx, dy, vpW, vpH);
				root.setPosition(controller.getPanelX(), controller.getPanelY());
				event.stop();
			}

			@Override
			public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
				if (dragging) {
					dragging = false;
					headerDraggingActive = false;
					if (movedPastThreshold) {
						controller.commitPanelLayout();
					}
					event.stop();
				}
			}
		});
		contentFrame.add(titleBar).growX().spaceBottom(0f).row();
		addHairline(contentFrame, 0f, 8f);

		// 2. Scrollable body
		final Table body = new Table();
		body.top().left().pad(0f, 0f, 0f, 6f);
		body.defaults().growX().spaceBottom(8f);

		buildSkinSelectorSection(body);
		if (controller.isSwitchingToDifferentSkin()) {
			final Label switchHint = new Label(MenuI18n.t("skin.ui.switchHint"), theme.hint);
			switchHint.setWrap(true);
			final Table hintBox = new Table();
			hintBox.setBackground(theme.alertWarn);
			hintBox.pad(8f, 10f, 8f, 10f);
			hintBox.add(switchHint).growX().left();
			body.add(hintBox).growX().row();
		} else {
			final List<SkinSettingsController.OffsetRow> offsetRows = controller.getOffsetRows();
			final List<SkinSettingsController.OptionRow> optionRows = controller.getOptionRows();
			final List<SkinSettingsController.FileRow> fileRows = controller.getFileRows();

			if (!offsetRows.isEmpty()) {
				buildOffsetsSection(body, offsetRows);
			}
			if (!optionRows.isEmpty()) {
				buildOptionsSection(body, optionRows);
			}
			if (!fileRows.isEmpty()) {
				buildFilesSection(body, fileRows);
			}
			if (offsetRows.isEmpty() && optionRows.isEmpty() && fileRows.isEmpty()) {
				final Label empty = new Label(MenuI18n.t("skin.ui.noOptions"), theme.secondary);
				empty.setWrap(true);
				body.add(empty).growX().left().padTop(4f).row();
			}
		}

		final ScrollPane scroll = new ScrollPane(body, theme.scroll);
		scroll.setSmoothScrolling(false);
		scroll.setScrollingDisabled(true, false);
		scroll.setFadeScrollBars(false);
		scroll.setOverscroll(false, false);
		contentFrame.add(scroll).grow().minHeight(0f).spaceBottom(0f).row();
		activeScrollPane = scroll;

		// 3. Footer (hairline divider + optional status + Revert / Menu / primary Apply)
		addHairline(contentFrame, shortPanel ? 4f : 8f, shortPanel ? 4f : 8f);
		final Table footer = new Table();
		footer.defaults().growX().spaceBottom(shortPanel ? 4f : 6f);

		final String status = controller.getStatusMessage();
		if (status != null && !status.isEmpty()) {
			final Label statusLabel = new Label(status, controller.isStatusError() ? theme.error : theme.accent);
			statusLabel.setWrap(true);
			footer.add(statusLabel).growX().left().row();
		}

		final Table actions = new Table();
		final TextButton revertBtn = button(MenuI18n.t("skin.ui.revert"), theme.quiet, () -> {
			closeDropdown();
			cancelTransition();
			controller.cancel();
			rebuild();
		});
		revertBtn.setName("SKIN_REVERT");
		final TextButton backBtn = button(MenuI18n.t("skin.ui.back"), theme.quiet, () -> {
			closeDropdown();
			cancelTransition();
			onBack.run();
		});
		backBtn.setName("SKIN_BACK");
		final TextButton applyBtn = button(
				MenuI18n.t(controller.isSwitchingToDifferentSkin() ? "skin.ui.switchSkin" : "skin.ui.apply"),
				theme.primarySmall, this::requestAnimatedApply);
		applyBtn.setName("SKIN_APPLY");

		for (TextButton actionBtn : new TextButton[] { revertBtn, backBtn, applyBtn }) {
			actionBtn.pad(2f, narrow ? 6f : 10f, 2f, narrow ? 6f : 10f);
			actionBtn.getLabel().setEllipsis(true);
			actionBtn.getLabelCell().minWidth(0f);
		}
		final float btnH = shortPanel ? 26f : 30f;
		if (narrow) {
			actions.add(revertBtn).height(btnH).minWidth(54f).maxWidth(80f).left();
			actions.add().growX().minWidth(4f);
			actions.add(backBtn).height(btnH).minWidth(50f).maxWidth(76f).spaceRight(4f);
			actions.add(applyBtn).height(btnH).minWidth(68f).maxWidth(104f).right();
		} else {
			actions.add(revertBtn).height(btnH).minWidth(74f).left();
			actions.add().growX();
			actions.add(backBtn).height(btnH).minWidth(70f).spaceRight(8f);
			actions.add(applyBtn).height(btnH).minWidth(92f).right();
		}
		footer.add(actions).growX().spaceBottom(0f);

		contentFrame.add(footer).growX().spaceBottom(0f);

		// Short skins and the switch preview do not need a full-height empty panel in detached mode;
		// docked right-edge drawers fill full viewport height cleanly.
		final float availableWidth = Math.max(220f, controller.getPanelWidth() - 36f);
		body.setWidth(availableWidth);
		body.validate();
		footer.setWidth(availableWidth);
		footer.validate();
		final float vpW = resolveViewportWidth();
		final float vpH = resolveViewportHeight();
		preferredHeight = docked
				? SkinSettingsController.defaultDrawerHeight(vpH)
				: Math.min(SkinSettingsController.DEFAULT_PANEL_HEIGHT,
						Math.max(268f, 64f + titleBar.getPrefHeight() + footer.getPrefHeight() + body.getPrefHeight()));
		final float oldTop = controller.getPanelY() + controller.getPanelHeight();
		clampToViewport(vpW, vpH);
		if (preserveTop && !docked && !controller.hasUserSize()) {
			controller.adjustPositionWithoutUserPin(0f, oldTop - controller.getPanelY() - controller.getPanelHeight(), vpW, vpH);
		}
		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		syncDrawerPositionImmediate();
		root.validate();
		if (savedScrollY > 0f) {
			scroll.layout();
			scroll.setScrollY(savedScrollY);
			scroll.updateVisualScroll();
		}
		final Stage stage = root.getStage();
		if (stage != null) {
			if (root.isVisible()) {
				attachDrawerOverlay();
			}
			stage.setScrollFocus(scroll);
		}
	}

	private void buildSkinSelectorSection(Table body) {
		final Table strip = new Table();
		strip.setBackground(theme.subCardBg);
		strip.pad(8f, 10f, 8f, 10f);

		final int count = controller.getAvailableSkins().size();
		final int index = controller.getSelectedSkinIndex();
		final Table topRow = new Table();
		topRow.add(new Label(MenuI18n.t(
				controller.isSwitchingToDifferentSkin() ? "skin.ui.pendingSkin" : "skin.ui.currentSkin"),
				theme.secondary)).left().growX();
		if (count > 0 && index >= 0) {
			topRow.add(new Label((index + 1) + " / " + count, theme.faint)).right();
		}
		strip.add(topRow).colspan(3).growX().spaceBottom(6f).row();

		final TextButton prev = button("<", theme.miniIconBtn, () -> {
			controller.stepSkin(-1);
			rebuild();
		});
		final TextButton next = button(">", theme.miniIconBtn, () -> {
			controller.stepSkin(1);
			rebuild();
		});
		if (count <= 1) {
			prev.setDisabled(true);
			next.setDisabled(true);
		}
		final List<String> skinNames = controller.getAvailableSkinNames();
		final TextButton skinTrigger = dropdownTriggerButton(
				"SKIN_SELECT_DROPDOWN",
				controller.getSelectedSkinName(),
				controller.isSwitchingToDifferentSkin(),
				skinNames,
				index,
				controller::selectSkin);

		strip.add(prev).size(26f, 26f).spaceRight(6f);
		strip.add(skinTrigger).growX().minWidth(0f).height(26f);
		strip.add(next).size(26f, 26f).spaceLeft(6f).row();

		body.add(strip).growX().row();
	}

	private void buildOffsetsSection(Table body, List<SkinSettingsController.OffsetRow> rows) {
		final Table section = new Table();
		section.defaults().growX();

		final Label heading = new Label(MenuI18n.t("skin.ui.offsets"), theme.kicker);
		section.add(heading).left().padBottom(4f).row();

		for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
			final int rIdx = rowIndex;
			final SkinSettingsController.OffsetRow row = rows.get(rowIndex);

			final Table elemHeader = new Table();
			elemHeader.setBackground(theme.subCardBg);
			elemHeader.pad(5f, 8f, 5f, 8f);
			final Label nameLabel = new Label(row.name(), theme.normal);
			nameLabel.setEllipsis(true);
			elemHeader.add(nameLabel).growX().left().minWidth(0f);
			section.add(elemHeader).growX().padTop(rowIndex > 0 ? 6f : 0f).padBottom(2f).row();

			boolean firstAxis = true;
			for (int axis = 0; axis < SkinSettingsController.AXIS_COUNT; axis++) {
				if (!row.isAxisEnabled(axis)) {
					continue;
				}
				if (!firstAxis) {
					addHairline(section, 0f, 0f);
				}
				firstAxis = false;

				final int axisIdx = axis;
				final Table line = new Table();
				line.setBackground(theme.row);
				line.pad(5f, 4f, 5f, 4f);

				final Table labelCol = new Table();
				labelCol.left();
				labelCol.add(new Label(MenuI18n.t(AXIS_KEYS[axis]), theme.normal)).left().spaceRight(6f);
				labelCol.add(tagPill(MenuI18n.t("ui.play.timing.immediate"), theme.tagLive, theme.teal)).left();

				final int currentAxisVal = row.value(axis);
				final MenuWidgets.NumericInput valueInput = new MenuWidgets.NumericInput(
						theme,
						-4000.0,
						4000.0,
						false,
						true,
						1.0,
						Integer.toString(currentAxisVal),
						() -> Integer.toString(currentAxisVal),
						v -> {
							final int target = (int) Math.round(v);
							final int delta = target - currentAxisVal;
							if (delta != 0) {
								controller.stepOffset(rIdx, axisIdx, delta);
								rebuild();
							}
						},
						numericEditStateListener);
				valueInput.setAlignment(Align.center);
				valueInput.setName("SKIN_OFFSET_" + rIdx + "_" + axisIdx);
				valueInput.updateDisplay(Integer.toString(currentAxisVal), false, theme.normal);

				line.add(labelCol).growX().left().minWidth(0f).spaceRight(4f);
				line.add(button("-10", theme.miniIconBtn, () -> {
					controller.stepOffset(rIdx, axisIdx, -10);
					rebuild();
				})).size(34f, 24f).spaceRight(3f);
				line.add(button("-", theme.miniIconBtn, () -> {
					controller.stepOffset(rIdx, axisIdx, -1);
					rebuild();
				})).size(24f, 24f).spaceRight(3f);
				line.add(valueInput).width(52f).height(24f).spaceRight(3f);
				line.add(button("+", theme.miniIconBtn, () -> {
					controller.stepOffset(rIdx, axisIdx, 1);
					rebuild();
				})).size(24f, 24f).spaceRight(3f);
				line.add(button("+10", theme.miniIconBtn, () -> {
					controller.stepOffset(rIdx, axisIdx, 10);
					rebuild();
				})).size(34f, 24f);
				section.add(line).growX().row();
			}
		}
		body.add(section).growX().row();
	}

	private void buildOptionsSection(Table body, List<SkinSettingsController.OptionRow> rows) {
		final Table section = new Table();
		section.defaults().growX();
		section.add(new Label(MenuI18n.t("skin.ui.options"), theme.kicker)).left().padBottom(4f).row();

		for (int i = 0; i < rows.size(); i++) {
			if (i > 0) {
				addHairline(section, 0f, 0f);
			}
			final int rowIndex = i;
			final SkinSettingsController.OptionRow row = rows.get(i);
			final Table line = new Table();
			line.setBackground(theme.row);
			line.pad(5f, 4f, 5f, 4f);

			final Label nameLabel = new Label(row.name(), smallTextStyle);
			nameLabel.setEllipsis(true);
			final TextButton valueTrigger = dropdownTriggerButton(
					"SKIN_OPT_DROPDOWN_" + rowIndex,
					row.currentLabel(),
					false,
					row.labels(),
					row.selectedIndex(),
					optIdx -> controller.selectOption(rowIndex, optIdx));

			final float nameW = Math.max(76f, Math.min(132f, (controller.getPanelWidth() - 36f) * 0.34f));
			line.add(nameLabel).width(nameW).left().minWidth(0f).spaceRight(4f);
			line.add(button("<", theme.miniIconBtn, () -> {
				controller.stepOption(rowIndex, -1);
				rebuild();
			})).size(24f, 24f).spaceRight(4f);
			line.add(valueTrigger).growX().minWidth(0f).height(24f).spaceRight(4f);
			line.add(button(">", theme.miniIconBtn, () -> {
				controller.stepOption(rowIndex, 1);
				rebuild();
			})).size(24f, 24f);
			section.add(line).growX().row();
		}
		body.add(section).growX().row();
	}

	private void buildFilesSection(Table body, List<SkinSettingsController.FileRow> rows) {
		final Table section = new Table();
		section.defaults().growX();
		section.add(new Label(MenuI18n.t("skin.ui.files"), theme.kicker)).left().padBottom(4f).row();

		for (int i = 0; i < rows.size(); i++) {
			if (i > 0) {
				addHairline(section, 0f, 0f);
			}
			final int rowIndex = i;
			final SkinSettingsController.FileRow row = rows.get(i);
			final Table line = new Table();
			line.setBackground(theme.row);
			line.pad(5f, 4f, 5f, 4f);

			final Label nameLabel = new Label(row.name(), smallTextStyle);
			nameLabel.setEllipsis(true);
			final TextButton valueTrigger = dropdownTriggerButton(
					"SKIN_FILE_DROPDOWN_" + rowIndex,
					row.currentChoice(),
					false,
					row.choices(),
					row.selectedIndex(),
					choiceIdx -> controller.selectFile(rowIndex, choiceIdx));

			final float nameW = Math.max(76f, Math.min(132f, (controller.getPanelWidth() - 36f) * 0.34f));
			line.add(nameLabel).width(nameW).left().minWidth(0f).spaceRight(4f);
			line.add(button("<", theme.miniIconBtn, () -> {
				controller.stepFile(rowIndex, -1);
				rebuild();
			})).size(24f, 24f).spaceRight(4f);
			line.add(valueTrigger).growX().minWidth(0f).height(24f).spaceRight(4f);
			line.add(button(">", theme.miniIconBtn, () -> {
				controller.stepFile(rowIndex, 1);
				rebuild();
			})).size(24f, 24f);
			section.add(line).growX().row();
		}
		body.add(section).growX().row();
	}

	// ---- Clickable Scrollable Dropdown Popover -------------------------------------------------

	private TextButton dropdownTriggerButton(
			String triggerName,
			String currentText,
			boolean highlighted,
			List<String> items,
			int selectedIndex,
			IntConsumer onSelect) {
		final String safeText = (currentText != null && !currentText.isEmpty()) ? currentText : "-";
		final TextButton.TextButtonStyle baseStyle = highlighted ? theme.focusAction : theme.quiet;
		final TextButton trigger = new TextButton(safeText, baseStyle);
		trigger.setName(triggerName);
		final Label lbl = trigger.getLabel();
		lbl.setAlignment(Align.left);
		lbl.setEllipsis(true);
		final Image chevron = theme.icon(Symbol.CHEVRON_DOWN, highlighted ? theme.cText : theme.cSoft);
		trigger.clearChildren();
		trigger.pad(2f, 8f, 2f, 6f);
		trigger.add(lbl).growX().minWidth(0f).left().spaceRight(4f);
		trigger.add(chevron).size(12f, 12f).right();
		trigger.addListener(new ChangeListener() {
			@Override
			public void changed(ChangeEvent event, Actor actor) {
				if (!trigger.isDisabled()) {
					openDropdown(triggerName, trigger, baseStyle, items, selectedIndex, onSelect);
				}
			}
		});
		return trigger;
	}

	private void openDropdown(
			String triggerName,
			TextButton trigger,
			TextButton.TextButtonStyle triggerOriginalStyle,
			List<String> items,
			int selectedIndex,
			IntConsumer onSelect) {
		final boolean wasSame = isDropdownOpen() && Objects.equals(openDropdownTriggerName, triggerName);
		closeDropdown();
		if (wasSame || items == null || items.isEmpty()) {
			return;
		}
		final Stage stage = root.getStage();
		if (stage == null) {
			return;
		}

		final float vpW = resolveViewportWidth();
		final float vpH = resolveViewportHeight();

		final Actor backdrop = new Actor();
		backdrop.setName("SKIN_DROPDOWN_BACKDROP");
		backdrop.setBounds(0f, 0f, vpW, vpH);
		backdrop.setTouchable(Touchable.enabled);
		backdrop.addListener(new InputListener() {
			@Override
			public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
				closeDropdown();
				event.stop();
				return true;
			}
		});

		final Vector2 triggerOrigin = trigger.localToStageCoordinates(new Vector2(0f, 0f));
		final float triggerW = Math.max(80f, trigger.getWidth());
		final float triggerH = Math.max(24f, trigger.getHeight());
		final float popW = Math.min(Math.max(300f, triggerW + 120f), Math.max(220f, vpW - 16f));
		final float maxH = Math.max(80f, Math.min(DROPDOWN_MAX_HEIGHT, vpH - 40f));

		final TextButton.TextButtonStyle itemStyle = new TextButton.TextButtonStyle(theme.link);
		itemStyle.font = theme.small;
		itemStyle.fontColor = theme.cText;
		itemStyle.overFontColor = theme.cText;
		itemStyle.downFontColor = theme.cAccent;

		final Table listTable = new Table();
		listTable.top().left().pad(4f);
		listTable.defaults().growX().spaceBottom(2f);
		final float innerItemW = Math.max(160f, popW - 36f);
		for (int i = 0; i < items.size(); i++) {
			final int itemIdx = i;
			final String itemLabel = items.get(i) != null && !items.get(i).isEmpty() ? items.get(i) : "-";
			final boolean isSelected = itemIdx == selectedIndex;
			final TextButton itemBtn = button(itemLabel, isSelected ? theme.focusAction : itemStyle, () -> {
				closeDropdown();
				if (onSelect != null) {
					onSelect.accept(itemIdx);
				}
				rebuild();
			});
			itemBtn.setName("SKIN_DROPDOWN_ITEM_" + itemIdx);
			itemBtn.pad(4f, 8f, 4f, 8f);
			itemBtn.getLabel().setAlignment(Align.left);
			itemBtn.getLabel().setWrap(true);
			itemBtn.getLabel().setEllipsis(false);
			itemBtn.getLabelCell().minWidth(0f).growX();
			listTable.add(itemBtn).width(innerItemW).minHeight(DROPDOWN_ITEM_HEIGHT).row();
		}

		final ScrollPane popScroll = new ScrollPane(listTable, theme.scroll);
		popScroll.setSmoothScrolling(false);
		popScroll.setScrollingDisabled(true, false);
		popScroll.setFadeScrollBars(false);
		popScroll.setOverscroll(false, false);

		final Table popover = new Table();
		popover.setName("SKIN_DROPDOWN_POPOVER");
		popover.setBackground(theme.cardBg);
		popover.pad(6f);
		popover.setTouchable(Touchable.enabled);
		popover.add(popScroll).grow();

		listTable.setWidth(innerItemW + 8f);
		listTable.validate();
		final float contentH = Math.max(items.size() * (DROPDOWN_ITEM_HEIGHT + 2f) + 20f,
				listTable.getPrefHeight() + 18f);
		final float popH = Math.min(maxH, Math.max(48f, contentH));

		float popX = triggerOrigin.x + (triggerW - popW) * 0.5f;
		final float maxPopX = Math.max(DROPDOWN_MARGIN, vpW - DROPDOWN_MARGIN - popW);
		popX = Math.max(DROPDOWN_MARGIN, Math.min(maxPopX, popX));

		final float spaceBelow = triggerOrigin.y - DROPDOWN_MARGIN - 4f;
		final float spaceAbove = vpH - DROPDOWN_MARGIN - (triggerOrigin.y + triggerH + 4f);
		float popY = (spaceBelow >= popH || spaceBelow >= spaceAbove)
				? (triggerOrigin.y - 4f - popH)
				: (triggerOrigin.y + triggerH + 4f);
		final float maxPopY = Math.max(DROPDOWN_MARGIN, vpH - DROPDOWN_MARGIN - popH);
		popY = Math.max(DROPDOWN_MARGIN, Math.min(maxPopY, popY));

		popover.setSize(popW, popH);
		popover.setPosition(Math.round(popX), Math.round(popY));
		popover.getColor().a = 0.05f;

		stage.addActor(backdrop);
		stage.addActor(popover);
		backdrop.toFront();
		popover.toFront();
		popover.validate();
		popScroll.layout();

		if (selectedIndex >= 0 && selectedIndex < items.size() && popScroll.getMaxY() > 0f) {
			final float itemTop = selectedIndex * (DROPDOWN_ITEM_HEIGHT + 2f);
			final float targetScrollY = Math.max(0f,
					Math.min(popScroll.getMaxY(), itemTop - (popH - DROPDOWN_ITEM_HEIGHT) * 0.5f));
			popScroll.setScrollY(targetScrollY);
			popScroll.updateVisualScroll();
		}
		stage.setScrollFocus(popScroll);

		trigger.setStyle(theme.focusAction);
		this.dropdownBackdrop = backdrop;
		this.dropdownPopover = popover;
		this.dropdownTriggerButton = trigger;
		this.dropdownTriggerOriginalStyle = triggerOriginalStyle;
		this.openDropdownTriggerName = triggerName;
		this.dropdownFadeElapsed = 0f;
	}

	private void actDropdownFade(float delta) {
		if (dropdownPopover == null) {
			return;
		}
		if (dropdownFadeElapsed >= DROPDOWN_FADE_SECONDS) {
			if (dropdownPopover.getColor().a < 1f) {
				dropdownPopover.getColor().a = 1f;
			}
			return;
		}
		dropdownFadeElapsed = Math.min(DROPDOWN_FADE_SECONDS, dropdownFadeElapsed + Math.max(0f, delta));
		final float t = dropdownFadeElapsed / DROPDOWN_FADE_SECONDS;
		final float eased = 1f - (1f - t) * (1f - t);
		dropdownPopover.getColor().a = 0.05f + 0.95f * eased;
	}

	// ---- Smooth 3-Stage Skin-Switch Curtain Transition -----------------------------------------

	private void stepTransition(float delta) {
		if (transitionPhase == TransitionPhase.IDLE) {
			return;
		}
		final float safeDt = Float.isFinite(delta) ? Math.max(0f, delta) : 0f;
		switch (transitionPhase) {
			case FADING_OUT -> {
				transitionElapsed += safeDt;
				final float t = Math.min(1f, transitionElapsed / TRANSITION_FADE_OUT_SECONDS);
				final float eased = 1f - (1f - t) * (1f - t);
				applyCurtainAlpha(TRANSITION_MAX_ALPHA * eased);
				if (transitionElapsed >= TRANSITION_FADE_OUT_SECONDS) {
					transitionPhase = TransitionPhase.SWAPPING;
					applyCurtainAlpha(TRANSITION_MAX_ALPHA);
				}
			}
			case SWAPPING -> {
				// One full curtain frame at max alpha has rendered; apply latest coalesced selection ONCE.
				final boolean appliedOk = controller.applyLive();
				if (!appliedOk || controller.isStatusError()) {
					retractAfterApply = false;
				}
				rebuild();
				if (transitionPhase != TransitionPhase.SWAPPING || root.getStage() == null || !root.isVisible()) {
					cancelTransition();
					return;
				}
				transitionPhase = TransitionPhase.FADING_IN;
				transitionElapsed = 0f;
				if (transitionLoadingPill != null) {
					transitionLoadingPill.setVisible(false);
				}
				applyCurtainAlpha(TRANSITION_MAX_ALPHA);
			}
			case FADING_IN -> {
				transitionElapsed += safeDt;
				final float t = Math.min(1f, transitionElapsed / TRANSITION_FADE_IN_SECONDS);
				final float eased = 1f - (1f - t) * (1f - t);
				applyCurtainAlpha(TRANSITION_MAX_ALPHA * (1f - eased));
				if (transitionElapsed >= TRANSITION_FADE_IN_SECONDS) {
					final boolean shouldRetract = retractAfterApply;
					retractAfterApply = false;
					cancelTransition();
					if (shouldRetract && isDockedDrawer() && !drawerPinned) {
						collapseDrawer();
					}
				}
			}
			default -> {
			}
		}
	}

	private void ensureCurtainAttached(Stage stage) {
		final float vpW = resolveViewportWidth();
		final float vpH = resolveViewportHeight();
		if (transitionCurtain == null) {
			transitionCurtain = new Table();
			transitionCurtain.setName("SKIN_SWITCH_CURTAIN");
			transitionCurtain.setTouchable(Touchable.disabled);
			refreshTransitionCurtainVisual();
		}
		transitionCurtain.setBounds(0f, 0f, vpW, vpH);
		final Group stageRoot = stage.getRoot();
		if (transitionCurtain.getParent() == stageRoot) {
			transitionCurtain.remove();
		}
		final int rootIndex = stageRoot.getChildren().indexOf(root, true);
		if (rootIndex >= 0) {
			stageRoot.addActorAt(rootIndex, transitionCurtain);
		} else {
			stage.addActor(transitionCurtain);
			root.toFront();
		}
	}

	private void refreshTransitionCurtainVisual() {
		if (transitionCurtain == null) {
			return;
		}
		final Color veilColor = theme.mode == PaletteMode.LIGHT
				? Color.valueOf("F6F4EF")
				: Color.valueOf("111214");
		transitionCurtain.setBackground(theme.solid.tint(veilColor));
		final boolean pillVisible = transitionLoadingPill == null || transitionLoadingPill.isVisible();
		transitionCurtain.clearChildren();
		final Table pill = new Table();
		pill.setName("SKIN_SWITCH_LOADING_PILL");
		pill.setBackground(theme.cardBg);
		pill.pad(8f, 16f, 8f, 16f);
		pill.add(new Image(theme.circle.tint(theme.cAccent))).size(8f).spaceRight(8f);
		pill.add(new Label(switchingBannerText(), smallTextStyle));
		pill.setVisible(pillVisible);
		transitionLoadingPill = pill;
		transitionCurtain.center().add(pill);
		applyCurtainAlpha(transitionAlpha);
	}

	private void applyCurtainAlpha(float alpha) {
		transitionAlpha = Math.max(0f, Math.min(1f, alpha));
		if (transitionCurtain != null) {
			transitionCurtain.getColor().a = transitionAlpha;
		}
	}

	private String switchingBannerText() {
		final String resolved = MenuI18n.t("skin.ui.switching");
		if (!"skin.ui.switching".equals(resolved)) {
			return resolved;
		}
		final String baseKey = controller.isSwitchingToDifferentSkin() ? "skin.ui.switchSkin" : "skin.ui.apply";
		return MenuI18n.t(baseKey) + "...";
	}

	private Table tagPill(String text, com.badlogic.gdx.scenes.scene2d.utils.Drawable bg, Label.LabelStyle style) {
		final Table pill = new Table();
		pill.setBackground(bg);
		pill.pad(1f, 5f, 1f, 5f);
		pill.add(new Label(text, style));
		return pill;
	}

	private Table statusCapsule(com.badlogic.gdx.scenes.scene2d.utils.Drawable bg,
			com.badlogic.gdx.graphics.Color dotColor, String text, Label.LabelStyle style) {
		final Table cap = new Table();
		cap.setBackground(bg);
		cap.pad(1f, 7f, 1f, 7f);
		final Image dot = new Image(theme.circle.tint(dotColor));
		cap.add(dot).size(6f).spaceRight(4f);
		cap.add(new Label(text, style));
		return cap;
	}

	private void addHairline(Table parent, float padTop, float padBottom) {
		final Image line = new Image(theme.hairlineBg);
		line.setTouchable(Touchable.disabled);
		parent.add(line).growX().height(1f).padTop(padTop).padBottom(padBottom).spaceBottom(0f).row();
	}

	private float resolveViewportWidth() {
		final Stage stage = root.getStage();
		if (stage != null && stage.getViewport() != null && stage.getViewport().getWorldWidth() > 0f) {
			return stage.getViewport().getWorldWidth();
		}
		if (Gdx.graphics != null && Gdx.graphics.getWidth() > 0) {
			return Gdx.graphics.getWidth();
		}
		return lastViewportWidth;
	}

	private float resolveViewportHeight() {
		final Stage stage = root.getStage();
		if (stage != null && stage.getViewport() != null && stage.getViewport().getWorldHeight() > 0f) {
			return stage.getViewport().getWorldHeight();
		}
		if (Gdx.graphics != null && Gdx.graphics.getHeight() > 0) {
			return Gdx.graphics.getHeight();
		}
		return lastViewportHeight;
	}

	private TextButton iconActionButton(
			Symbol symbol, TextButton.TextButtonStyle style, Color iconTint, Runnable action) {
		final TextButton btn = new TextButton("", style);
		btn.clearChildren();
		btn.center().pad(0f);
		btn.add(theme.icon(symbol, iconTint)).size(14f, 14f);
		btn.addListener(new ChangeListener() {
			@Override
			public void changed(ChangeEvent event, Actor actor) {
				if (!btn.isDisabled() && action != null) {
					action.run();
				}
			}
		});
		return btn;
	}

	private static TextButton button(String text, TextButton.TextButtonStyle style, Runnable action) {
		final TextButton button = new TextButton(text, style);
		button.addListener(new ChangeListener() {
			@Override
			public void changed(ChangeEvent event, Actor actor) {
				if (!button.isDisabled() && action != null) {
					action.run();
				}
			}
		});
		return button;
	}
}
