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
				if (controller.isPersistent()) {
					final Color grip = edgeResizingActive ? theme.cAccent : theme.cMuted;
					batch.setColor(grip.r, grip.g, grip.b, alpha * (edgeResizingActive ? 1f : .6f));
					theme.solid.draw(batch, getX() + 4f, getY() + getHeight() / 2 - 23f, 2f, 46f);
				}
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
			public boolean resizeFromLeftOnly() {
				return controller.isPersistent() && isDockedDrawer();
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
				if (resizeFromLeftOnly()) {
					controller.resizeDockedWidth(newW, worldW, worldH);
					root.setBounds(controller.getPanelX(), 0f, controller.getPanelWidth(), worldH);
					root.invalidateHierarchy();
					root.validate();
					return;
				}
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
			public void onGestureCancelled(FloatingPanelLayout.Handle handle, boolean scaleChanged) {
				if (handle != FloatingPanelLayout.Handle.LEFT || !resizeFromLeftOnly()) {
					onGestureEnd(handle, scaleChanged);
					return;
				}
				edgeResizingActive = false;
				controller.cancelDockedWidth(resolveViewportWidth(), resolveViewportHeight());
				root.setBounds(controller.getPanelX(), 0f, controller.getPanelWidth(), controller.getPanelHeight());
			}

			@Override
			public void onGestureEnd(FloatingPanelLayout.Handle handle, boolean scaleChanged) {
				cornerScalingActive = false;
				edgeResizingActive = false;
				if (handle == FloatingPanelLayout.Handle.LEFT && resizeFromLeftOnly()) {
					controller.commitDockedWidth();
					rebuild();
					return;
				}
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
		page = null;
		groupIndex = 0;
		resetScroll = true;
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
		Color surface = theme.mode == MenuTheme.PaletteMode.DARK ? Color.valueOf("0D0D0FFA") : theme.cSurface;
		root.setBackground(isDockedDrawer() ? theme.solid.tint(surface) : theme.cardBg);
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
		if (!Objects.equals(boundPath, controller.getDisplayedPath())) {
			boundPath = controller.getDisplayedPath();
			groupIndex = 0;
			page = null;
			resetScroll = true;
		}
		final float savedScrollY = !resetScroll && activeScrollPane != null ? activeScrollPane.getScrollY() : 0f;
		resetScroll = false;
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
		final boolean pinnedLayout = docked && controller.isPersistent() && controller.getPanelHeight() >= 400f;
		final boolean spacious = pinnedLayout && vpHNow >= 670f && !narrow;
		final float inset = spacious ? Math.min(28f, controller.getPanelWidth() * .063f) : narrow ? 14f : 21f;
		if (pinnedLayout) contentFrame.pad(spacious ? 36f : 18f, inset, spacious ? 29f : 16f, inset);
		else contentFrame.pad(shortPanel ? 8f : 12f, narrow ? 10f : 14f, shortPanel ? 8f : 12f, narrow ? 10f : 14f);
		contentFrame.defaults().growX().spaceBottom(shortPanel ? 4f : 8f);

		// Keep drag, pin and window controls outside the scrollable rows.
		final Table titleBar = new Table();
		titleBar.pad(0f, 0f, spacious ? 18f : shortPanel ? 4f : 8f, 0f);
		titleBar.setTouchable(Touchable.enabled);

		final Table headerLeft = new Table();
		headerLeft.left().top();
		headerLeft.setTouchable(Touchable.disabled);

		if (!shortPanel) {
			final Label screenInfo = truncate(controller.drawerContext(),
					spacious ? new Label.LabelStyle(theme.smallBold, theme.cSoft) : theme.faint);
			if (spacious) screenInfo.setFontScale(theme.smallBold.getData().scaleX * 1.1f);
			headerLeft.add(screenInfo).growX().minWidth(0f).left().spaceBottom(spacious ? 8f : 4f).row();
		}
		final Label heading = truncate(MenuI18n.t("skin.live.title"), narrow ? theme.emphasis : theme.title);
		if (spacious) heading.setFontScale(theme.headline.getData().scaleX * 1.3f);
		headerLeft.add(heading).minWidth(0f).growX().left();

		final boolean light = theme.mode == MenuTheme.PaletteMode.LIGHT;
		final Color pinInk = Color.valueOf(light ? "191918" : "F4F3F0");
		final Color pinWash = Color.valueOf(light ? "E6E3DC" : "1E1E1F");
		final var pinStyle = new TextButton.TextButtonStyle(theme.miniIconBtn);
		pinStyle.over = pinStyle.down = theme.solid.tint(pinWash);
		if (drawerPinned) pinStyle.up = pinStyle.over;
		final TextButton pinBtn = iconActionButton(Symbol.PIN, pinStyle, drawerPinned ? pinInk : theme.cSoft,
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
		final TextButton resetLayoutBtn = iconActionButton(Symbol.RESET, theme.miniIconBtn, theme.cSoft, resetLayoutAction);
		resetLayoutBtn.setName("SKIN_RESET_LAYOUT");

		final TextButton closeButton = iconActionButton(Symbol.CLOSE, theme.miniIconBtn, theme.cSoft, () -> {
			closeDropdown();
			cancelTransition();
			if (controller.discardPreviews()) onClose.run();
			else rebuild();
		});
		closeButton.setName("SKIN_CLOSE");

		activePinButton = docked ? pinBtn : null;
		activeCollapseButton = docked ? collapseBtn : null;
		activeResetLayoutButton = resetLayoutBtn;
		activeCloseButton = closeButton;

		titleBar.add(headerLeft).growX().minWidth(0f).left().spaceRight(6f);
		if (docked) {
			final float size = spacious ? 41f : 26f;
			titleBar.add(pinBtn).size(size).right().spaceRight(4f);
			titleBar.add(collapseBtn).size(size).right();
		}
		if (!pinnedLayout) titleBar.add(resetLayoutBtn).size(26f, 26f).top().right();
		if (!docked) titleBar.add(closeButton).size(26f, 26f).top().right().spaceLeft(4f);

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
		if (!pinnedLayout) addHairline(contentFrame, 0f, 8f);

		// The skin selector and page tabs stay accessible while scrolling long lists.
		final Table toolbar = new Table();
		toolbar.defaults().growX();
		if (pinnedLayout) contentFrame.add(toolbar).growX().row();
		final Table body = new Table();
		body.top().left().pad(0f, 0f, 0f, 6f);
		body.defaults().growX().spaceBottom(0f);
		addChoice(pinnedLayout ? toolbar : body, MenuI18n.t("skin.ui.currentSkin"), "SKIN_SELECT_DROPDOWN",
				controller.drawerSkinName(), controller.getAvailableSkinNames(), controller.getSelectedSkinIndex(),
				index -> {
					if (controller.previewSkin(index)) {
						page = null;
						resetScroll = true;
					}
				});
		buildPage(body, pinnedLayout ? toolbar : body);

		final ScrollPane scroll = new ScrollPane(body, theme.scroll);
		scroll.setSmoothScrolling(false);
		scroll.setScrollingDisabled(true, false);
		scroll.setFadeScrollBars(false);
		scroll.setOverscroll(false, false);
		contentFrame.add(scroll).grow().minHeight(0f).spaceBottom(0f).row();
		activeScrollPane = scroll;

		// Keep reset and save reachable even in a detached 280 x 220 panel.
		addHairline(contentFrame, shortPanel ? 2f : 8f, spacious ? 17f : shortPanel ? 2f : 8f);
		final Table footer = new Table();
		liveStatus = truncate("", theme.faint);
		liveStatus.setName("SKIN_LIVE_STATUS");
		updateLiveStatus();
		final TextButton backBtn = button(MenuI18n.t("skin.live.discard"), theme.link, () -> {
			closeDropdown();
			cancelTransition();
			if (!controller.discardPreviews()) rebuild();
			else if (controller.isPersistent()) onClose.run();
			else onBack.run();
		});
		backBtn.setName("SKIN_BACK");
		backBtn.pad(0f, 4f, 0f, 4f);
		footer.add(liveStatus).growX().minWidth(0f).left().spaceRight(4f);
		footer.add(backBtn).height(shortPanel ? 21f : 26f).right().row();

		final Table actions = new Table();
		final TextButton revertBtn = button(MenuI18n.t("skin.live.reset"), theme.quiet, () -> {
			closeDropdown();
			cancelTransition();
			controller.resetPreview();
			rebuild();
		});
		revertBtn.setName("SKIN_REVERT");
		if (pinnedLayout) {
			var resetStyle = squareAction(theme.quiet, Color.CLEAR, theme.cText);
			resetStyle.up = theme.sharpBordered(Color.CLEAR, theme.cRule);
			resetStyle.font = narrow ? theme.small : theme.body;
			revertBtn.setStyle(resetStyle);
		}
		final TextButton applyBtn = button(MenuI18n.t("skin.live.save"), theme.primarySmall, () -> {
			closeDropdown();
			cancelTransition();
			if (controller.savePreviews()) onClose.run();
			else rebuild();
		});
		applyBtn.setName("SKIN_APPLY");
		if (pinnedLayout) {
			var saveStyle = squareAction(theme.primarySmall, theme.cAccent, theme.cOnAccent);
			saveStyle.font = narrow ? theme.smallBold : theme.bodyBold;
			applyBtn.setStyle(saveStyle);
		}
		final float btnH = shortPanel ? 26f : spacious ? 44f : 35f;
		actions.add(revertBtn).height(btnH).width(pinnedLayout ? controller.getPanelWidth() * .322f : narrow ? 76f : 104f).spaceRight(10f);
		actions.add(applyBtn).height(btnH).growX();
		footer.add(actions).colspan(2).growX().padTop(shortPanel ? 3f : spacious ? 27f : 10f);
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

	private TextButton.TextButtonStyle squareAction(TextButton.TextButtonStyle template, Color fill, Color ink) {
		var style = new TextButton.TextButtonStyle(template);
		style.up = theme.solid.tint(fill);
		style.over = theme.solid.tint(new Color(fill).lerp(ink, .12f));
		style.down = theme.solid.tint(new Color(fill).lerp(ink, .22f));
		style.fontColor = style.overFontColor = style.downFontColor = ink;
		return style;
	}

	private float rowHeight() {
		return controller.isPersistent() && isDockedDrawer()
				? Math.max(40f, Math.min(72f, controller.getPanelHeight() * .058f - 1f)) : 40f;
	}

	private enum Page {
		OPTIONS("skin.live.options"), FILES("skin.live.files"), OFFSETS("skin.live.offsets"), GENERAL("skin.live.general");

		final String key;

		Page(String key) {
			this.key = key;
		}
	}

	private Page page;
	private boolean resetScroll;
	private Label liveStatus;

	private void updateLiveStatus() {
		if (liveStatus == null) return;
		if (controller.isStatusError()) {
			liveStatus.setStyle(theme.error);
			liveStatus.setText(controller.getStatusMessage());
		} else {
			liveStatus.setStyle(new Label.LabelStyle(theme.small, theme.cSoft));
			final String mode = MenuI18n.t(drawerPinned ? "skin.ui.pinned" : "skin.live.auto");
			final String state = MenuI18n.t(controller.hasPendingChanges() ? "skin.live.dirty" : "skin.live.now");
			liveStatus.setText(mode + " · " + state);
		}
	}

	private int groupIndex;
	private String boundPath;

	private void changeGroup(int next) {
		groupIndex = next;
		resetScroll = true;
		rebuild();
	}

	private void addGroupSelector(Table toolbar, List<SkinSettingsController.AuthorGroup> groups) {
		groupIndex = Math.min(groupIndex, groups.size() - 1);
		final var labels = new java.util.ArrayList<String>(groups.size());
		for (var group : groups) labels.add(group.name() == null || group.name().isBlank()
				? MenuI18n.t("skin.group.other") : group.name());
		final Table row = new Table();
		final TextButton selector = dropdownTriggerButton("SKIN_GROUP_SELECT", labels.get(groupIndex),
				false, labels, groupIndex, index -> {
					groupIndex = index;
					resetScroll = true;
				});
		selector.getLabel().setAlignment(Align.left);
		selector.getLabel().setEllipsis(false);
		selector.getLabel().setWrap(true);
		selector.getLabelCell().minWidth(0f);
		selector.pad(4f, 7f, 4f, 6f);
		final Table groupInfo = new Table();
		groupInfo.add(new Label(String.format(java.util.Locale.ROOT, "%02d", groupIndex + 1),
				new Label.LabelStyle(theme.smallBold, theme.cDanger))).padRight(10f);
		groupInfo.add(new Label(MenuI18n.t("skin.group.title"), theme.secondary)).left();
		groupInfo.add(new Image(theme.hairlineBg)).growX().height(1f).padLeft(9f).padRight(9f);
		groupInfo.add(new Label((groupIndex+1) + " / " + groups.size(), theme.faint)).right();
		if (controller.isPersistent() && isDockedDrawer()) {
			final TextButton resetWidth = button(MenuI18n.t("skin.live.defaultWidth"), theme.link, this::resetWidth);
			resetWidth.setName("SKIN_WIDTH_RESET");
			groupInfo.add(resetWidth).padLeft(10f).height(27f);
		}
		toolbar.add(groupInfo).growX().padTop(rowHeight() * .42f).padBottom(6f).row();
		row.add(selector).growX().minWidth(0f).minHeight(rowHeight() * .92f);
		if (groups.size() > 1) {
			final TextButton back = iconActionButton(Symbol.BACK, theme.miniIconBtn, theme.cSoft,
					() -> changeGroup(Math.floorMod(groupIndex - 1, groups.size())));
			final TextButton next = iconActionButton(Symbol.NEXT, theme.miniIconBtn, theme.cSoft,
					() -> changeGroup((groupIndex + 1) % groups.size()));
			back.setName("SKIN_GROUP_PREV");
			next.setName("SKIN_GROUP_NEXT");
			row.add(back).size(28f).padLeft(6f);
			row.add(next).size(28f);
		}
		toolbar.add(row).growX().padBottom(8f).row();
	}

	private void resetWidth() {
		controller.restoreDefaultWidth(resolveViewportWidth(), resolveViewportHeight());
		rebuild();
	}

	private void buildPage(Table body, Table toolbar) {
		final var options = controller.getOptionRows();
		final var files = controller.getFileRows();
		final var offsets = controller.getOffsetRows();
		final var numbers = controller.getNumberRows();
		final var groups = controller.getAuthorGroups();
		if (!groups.isEmpty()) {
			addGroupSelector(toolbar, groups);
			boolean first = true;
			for (var item : groups.get(groupIndex).rows()) {
				final int i = item.index();
				switch (item.kind()) {
					case OPTION -> addOption(body, i, options.get(i));
					case FILE -> addFile(body, i, files.get(i));
					case NUMBER -> addNumber(body, i, numbers.get(i));
					case OFFSET -> addOffset(body, i, offsets.get(i), first);
				}
				first = false;
			}
			return;
		}
		final var counts = new java.util.EnumMap<Page, Integer>(Page.class);
		if (!options.isEmpty() || !numbers.isEmpty()) counts.put(Page.OPTIONS, options.size() + numbers.size());
		if (!files.isEmpty()) counts.put(Page.FILES, files.size());
		if (!offsets.isEmpty()) counts.put(Page.OFFSETS, offsets.size());
		if (controller.isPersistent() && isDockedDrawer()) counts.put(Page.GENERAL, 0);
		if (counts.isEmpty()) {
			final Label empty = new Label(MenuI18n.t("skin.ui.noOptions"), theme.secondary);
			empty.setWrap(true);
			body.add(empty).growX().padTop(6f).row();
			return;
		}
		if (!counts.containsKey(page)) page = counts.keySet().iterator().next();
		final Table tabs = new Table();
		final boolean roomy = controller.getPanelWidth() >= 370f && controller.getPanelHeight() >= 670f;
		tabs.left().padTop(roomy ? 21f : 8f);
		for (var entry : counts.entrySet()) {
			final Page target = entry.getKey();
			final boolean selected = target == page;
			final var style = new TextButton.TextButtonStyle(theme.link);
			style.font = roomy ? (selected ? theme.bodyBold : theme.body) : (selected ? theme.smallBold : theme.small);
			style.fontColor = selected ? theme.cText : theme.cSoft;
			final TextButton tab = button(MenuI18n.t(target.key) + (target == Page.GENERAL ? "" : " " + entry.getValue()), style, () -> {
				if (target != page) {
					page = target;
					resetScroll = true;
					rebuild();
				}
			});
			tab.pad(0f);
			tab.setName("SKIN_TAB_" + target);
			tab.getLabel().setEllipsis(true);
			tab.getLabelCell().minWidth(0f);
			final Table column = new Table();
			column.add(tab).minWidth(0f).growX().height(roomy ? 44f : 30f).row();
			if (selected) column.add(new Image(theme.solid.tint(theme.cText))).height(2f).growX();
			else column.add().height(2f);
			tabs.add(column).minWidth(0f).spaceRight(roomy ? 23f : 12f);
		}
		toolbar.add(tabs).growX().padBottom(roomy ? 34f : 10f).row();
		final Table section = new Table();
		section.add(new Label("01", new Label.LabelStyle(theme.smallBold, theme.cDanger))).padRight(11f);
		section.add(new Label(MenuI18n.t(page == Page.GENERAL ? "skin.live.drawerWidth" : "skin.live.customize"),
				new Label.LabelStyle(roomy ? theme.body : theme.small, theme.cSoft))).padRight(12f);
		section.add(new Image(theme.hairlineBg)).growX().height(1f);
		body.add(section).growX().padBottom(roomy ? 9f : 4f).row();
		switch (page) {
			case GENERAL -> {
				final Label help = new Label(MenuI18n.t("skin.live.widthHelp"), theme.secondary);
				help.setWrap(true);
				body.add(help).growX().padTop(10f).padBottom(18f).row();
				final TextButton reset = button(MenuI18n.t("skin.live.defaultWidth"), theme.quiet, this::resetWidth);
				reset.setName("SKIN_WIDTH_RESET");
				body.add(reset).growX().height(rowHeight()).row();
			}
			case OPTIONS -> {
				for (int i = 0; i < options.size(); i++) addOption(body, i, options.get(i));
				for (int i = 0; i < numbers.size(); i++) addNumber(body, i, numbers.get(i));
			}
			case FILES -> {
				for (int i = 0; i < files.size(); i++) addFile(body, i, files.get(i));
			}
			case OFFSETS -> {
				for (int i = 0; i < offsets.size(); i++) addOffset(body, i, offsets.get(i), i == 0);
			}
		}
	}

	private void addOption(Table body, int i, SkinSettingsController.OptionRow option) {
		addChoice(body, option.name(), "SKIN_OPT_DROPDOWN_" + i, option.currentLabel(),
				option.labels(), option.selectedIndex(), value -> controller.previewOption(i, value));
	}

	private void addFile(Table body, int i, SkinSettingsController.FileRow file) {
		addChoice(body, file.name(), "SKIN_FILE_DROPDOWN_" + i, file.currentChoice(),
				file.choices(), file.selectedIndex(), value -> controller.previewFile(i, value));
	}

	private void addNumber(Table body, int i, SkinSettingsController.NumberRow number) {
		addSlider(body, number.name(), "SKIN_NUMBER_" + i, number.value(), number.min(), number.max(),
				number.min(), number.max(), true, false, false, value -> controller.previewNumber(i, value));
	}

	private void addOffset(Table body, int index, SkinSettingsController.OffsetRow row, boolean first) {
		final Table heading = new Table();
		final Label label = new Label(row.name(), theme.emphasis);
		label.setWrap(true);
		heading.add(label).minWidth(0f).growX().left().spaceRight(12f);
		heading.add(new Image(theme.hairlineBg)).width(30f).height(1f);
		body.add(heading).growX().padTop(first ? 2f : 16f).padBottom(4f).row();
		final String required = controller.requiredCustomChoice(index);
		if (required != null) {
			final Label hint = new Label(MenuI18n.tf("skin.live.customOnly", required), theme.hint);
			hint.setWrap(true);
			body.add(hint).growX().minWidth(0f).padBottom(4f).row();
		}
		for (int axis = 0; axis < SkinSettingsController.AXIS_COUNT; axis++) {
			if (!row.isAxisEnabled(axis)) continue;
			final int current = axis;
			final int limit = axis == SkinSettingsController.AXIS_A ? 255 : 360;
			final boolean percent = controller.percentAxis(index, axis);
			addSlider(body, percent ? MenuI18n.t("skin.live.percent") : MenuI18n.t(AXIS_KEYS[axis]),
					"SKIN_OFFSET_" + index + "_" + axis, row.value(axis), percent ? 0 : -limit, percent ? 100 : limit,
					percent ? 0 : SkinSettingsController.OFFSET_MIN, percent ? 100 : SkinSettingsController.OFFSET_MAX,
					controller.reloadForOffset(index, axis), percent, required != null,
					value -> controller.previewOffset(index, current, value));
		}
	}

	private void addChoice(Table body, String name, String id, String current, List<String> items,
			int selected, IntConsumer choose) {
		final Table line = new Table();
		final boolean currentSkin = id.equals("SKIN_SELECT_DROPDOWN");
		final Label label = new Label(name, currentSkin ? new Label.LabelStyle(theme.small, theme.cSoft) : rowStyle(name));
		if (currentSkin && controller.getPanelWidth() >= 370f) label.setFontScale(theme.small.getData().scaleX * 1.13f);
		label.setWrap(true);
		line.add(label).width(Math.max(70f, (controller.getPanelWidth() - 56f) * (currentSkin ? .28f : .44f))).left().pad(7f, 0f, 7f, 0f);
		final TextButton trigger = dropdownTriggerButton(id, current, false, items, selected, choose);
		line.add(trigger).growX().minWidth(0f).minHeight(rowHeight() * (currentSkin ? 1.17f : 1f)).spaceLeft(8f);
		body.add(line).growX().row();
		addHairline(body, 0f, 0f);
	}

	private void addSlider(Table body, String name, String id, int initial, int min, int max,
			int inputMin, int inputMax, boolean onRelease, boolean percent, boolean disabled,
			java.util.function.IntPredicate preview) {
		final Table line = new Table();
		line.add(truncate(name, smallTextStyle)).left().growX().minWidth(0f).spaceRight(6f);
		// Updating just this row keeps Scene2D touch focus for the entire drag.
		final class Binding {
			int value = initial;
			int pending = initial;

			String formatted(int number) {
				return percent ? Math.max(0, Math.min(100, number)) + "%" : Integer.toString(number);
			}

			final MenuWidgets.SmoothSlider slider = new MenuWidgets.SmoothSlider(
					theme, min, max, 1f, initial, Integer.toString(initial), 58f, null, null, null, null,
					this::commit, inputMin, inputMax, false, inputMin < 0, 1.0,
					() -> Integer.toString(percent ? Math.max(0, Math.min(100, value)) : value), numericEditStateListener, id);

			Binding() {
				slider.updateState(value, formatted(value), disabled, false, false);
				if (onRelease) slider.onDragFinished(accept -> {
					if (accept) apply(pending);
					else slider.updateState(value, formatted(value), disabled, false, false);
				});
			}

			void commit(float next) {
				pending = Math.round(next);
				if (onRelease && slider.isDragging()) {
					slider.updateState(pending, formatted(pending), false, false, false);
					return;
				}
				apply(pending);
			}

			void apply(int requested) {
				if (!disabled && requested != value && preview.test(requested)) value = requested;
				pending = value;
				slider.updateState(value, formatted(value), disabled, false, false);
				updateLiveStatus();
				refreshDrawerHandleState();
			}
		}
		final MenuWidgets.SmoothSlider slider = new Binding().slider;
		slider.setTrackName(id + "_TRACK");
		line.add(slider).width(Math.max(155f, controller.getPanelWidth() * 0.56f)).height(Math.max(36f, rowHeight() * .88f)).right();
		body.add(line).growX().row();
		addHairline(body, 0f, 0f);
	}

	// ---- Clickable Scrollable Dropdown Popover -------------------------------------------------

	private Label.LabelStyle rowStyle(String value) {
		return controller.getPanelWidth() >= 370f ? new Label.LabelStyle(theme.rowFont(value), theme.cText) : smallTextStyle;
	}

	private Label.LabelStyle drawerTextStyle() {
		return controller.getPanelWidth() >= 370f ? theme.normal : smallTextStyle;
	}

	private TextButton dropdownTriggerButton(
			String triggerName,
			String currentText,
			boolean highlighted,
			List<String> items,
			int selectedIndex,
			IntConsumer onSelect) {
		final String safeText = (currentText != null && !currentText.isEmpty()) ? currentText : "-";
		final TextButton.TextButtonStyle baseStyle = new TextButton.TextButtonStyle(
				highlighted ? theme.focusAction : theme.link);
		boolean large = controller.getPanelWidth() >= 370f;
		final boolean title = "SKIN_GROUP_SELECT".equals(triggerName) || "SKIN_SELECT_DROPDOWN".equals(triggerName);
		baseStyle.font = title ? (large ? theme.bodyBold : theme.smallBold) : rowStyle(safeText).font;
		baseStyle.fontColor = theme.cText;
		final TextButton trigger = new TextButton(safeText, baseStyle);
		trigger.setName(triggerName);
		final Label lbl = trigger.getLabel();
		lbl.setAlignment(Align.right);
		lbl.setEllipsis(true);
		final Image chevron = theme.icon(Symbol.CHEVRON_DOWN, theme.cText);
		trigger.clearChildren();
		trigger.pad(2f, 0f, 2f, 0f);
		trigger.add(lbl).growX().minWidth(0f).left().spaceRight(4f);
		trigger.add(chevron).size(large ? 18f : 14f).right();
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
		final boolean groupSelector = "SKIN_GROUP_SELECT".equals(triggerName);
		final float idealWidth = groupSelector ? Math.max(218f, root.getWidth() - 32f) : Math.max(300f, triggerW + 120f);
		final float popW = Math.min(idealWidth, Math.max(220f, vpW - 16f));
		final float maxH = Math.max(80f, Math.min(groupSelector ? 390f : DROPDOWN_MAX_HEIGHT, vpH - 40f));

		final TextButton.TextButtonStyle itemStyle = new TextButton.TextButtonStyle(theme.link);
		itemStyle.font = drawerTextStyle().font;
		itemStyle.fontColor = theme.cText;
		itemStyle.overFontColor = theme.cText;
		itemStyle.downFontColor = theme.cAccent;

		final var selectedStyle = new TextButton.TextButtonStyle(theme.focusAction);
		selectedStyle.font = controller.getPanelWidth() >= 370f ? theme.bodyBold : theme.smallBold;
		final Table listTable = new Table();
		listTable.top().left().pad(4f);
		listTable.defaults().growX().spaceBottom(2f);
		final float innerItemW = Math.max(160f, popW - 36f);
		for (int i = 0; i < items.size(); i++) {
			final int itemIdx = i;
			final String itemLabel = items.get(i) != null && !items.get(i).isEmpty() ? items.get(i) : "-";
			final boolean isSelected = itemIdx == selectedIndex;
			final TextButton itemBtn = button(itemLabel, isSelected ? selectedStyle : itemStyle, () -> {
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

		float popX = groupSelector ? root.getX() + (root.getWidth() - popW) * .5f
				: triggerOrigin.x + (triggerW - popW) * 0.5f;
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

		final var openStyle = new TextButton.TextButtonStyle(theme.focusAction);
		openStyle.font = trigger.getStyle().font;
		trigger.setStyle(openStyle);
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
		boolean large = (symbol == Symbol.PIN || symbol == Symbol.DRAWER_COLLAPSE)
				&& isDockedDrawer() && controller.getPanelHeight() >= 670f && controller.getPanelWidth() >= 340f;
		final Image icon = symbol == Symbol.PIN && drawerPinned ? theme.filledPin(iconTint) : theme.icon(symbol, iconTint);
		btn.add(icon).size(large ? 23f : 14f);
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
