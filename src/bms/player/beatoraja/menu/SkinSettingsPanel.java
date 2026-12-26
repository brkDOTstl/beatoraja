package bms.player.beatoraja.menu;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import com.badlogic.gdx.Gdx;
import static bms.player.beatoraja.menu.MenuTheme.*;
import bms.player.beatoraja.menu.MenuTheme.Symbol;
import com.badlogic.gdx.graphics.Color;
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
 * Floating, draggable LibGDX Scene2D panel for Skin Settings (Stitch E Crisp Day / F Schale Dusk).
 *
 * <p>Never fills the parent stage and draws no full-screen dimmer so the playfield or screen
 * remains fully visible while adjusting offsets or switching skins.
 */
public final class SkinSettingsPanel {

	private static final String[] AXIS_KEYS = {
			"skin.ui.axis.0", "skin.ui.axis.1", "skin.ui.axis.2",
			"skin.ui.axis.3", "skin.ui.axis.4", "skin.ui.axis.5"
	};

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
	private final Table root = new Table() {
		@Override
		public void act(float delta) {
			super.act(delta);
			actDropdownFade(delta);
			if (transitionSteppedExternally) {
				transitionSteppedExternally = false;
			} else {
				stepTransition(delta);
			}
		}

		@Override
		public void setVisible(boolean visible) {
			super.setVisible(visible);
			if (!visible) {
				closeDropdown();
				cancelTransition();
			}
		}

		@Override
		protected void setStage(Stage stage) {
			if (stage == null) {
				closeDropdown();
				cancelTransition();
			}
			super.setStage(stage);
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
		root.setBackground(theme.cardBg);
		contentFrame.top().left().pad(12f, 14f, 12f, 14f);
		root.add(contentFrame).grow();
		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		root.setPosition(controller.getPanelX(), controller.getPanelY());
	}

	public Actor getRootActor() {
		return root;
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
		final Stage stage = root.getStage();
		if (stage == null) {
			controller.applyLive();
			rebuild();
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
		root.setBackground(theme.cardBg);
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
		final float targetW = Math.min(SkinSettingsController.DEFAULT_PANEL_WIDTH, Math.max(300f, lastViewportWidth - 20f));
		final float targetH = Math.min(preferredHeight, Math.max(260f, lastViewportHeight - 20f));
		controller.setPanelSize(targetW, targetH);
		controller.clampToViewport(lastViewportWidth, lastViewportHeight);
		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		root.setPosition(controller.getPanelX(), controller.getPanelY());
	}

	public void rebuild() {
		closeDropdown();
		MenuWidgets.cancelAllNumericEdits();
		this.smallTextStyle = new Label.LabelStyle(theme.small, theme.cText);
		final float savedScrollY = activeScrollPane != null ? activeScrollPane.getScrollY() : 0f;
		root.setBackground(theme.cardBg);
		contentFrame.clearChildren();
		contentFrame.defaults().growX().spaceBottom(8f);

		// 1. Draggable Stitch E/F header (eyebrow pills + title + rounded close)
		final Table titleBar = new Table();
		titleBar.pad(0f, 0f, 8f, 0f);
		titleBar.setTouchable(Touchable.enabled);

		final Table headerLeft = new Table();
		headerLeft.left().top();
		headerLeft.setTouchable(Touchable.disabled);

		final Table eyebrow = new Table();
		eyebrow.left();
		eyebrow.add(tagPill("FLOATING", theme.tagKicker, theme.kicker)).spaceRight(6f);
		if (controller.isSwitchingToDifferentSkin()) {
			eyebrow.add(statusCapsule(theme.capsuleWarn, theme.cGold,
					MenuI18n.t("skin.ui.pendingSkin"), theme.hint)).spaceRight(6f);
		} else {
			eyebrow.add(statusCapsule(theme.capsuleOk, theme.cTeal,
					MenuI18n.t("ui.play.timing.immediate"), theme.teal)).spaceRight(6f);
		}
		final Label screenInfo = truncate(controller.getScreenLabel() + " · " + controller.getSideLabel(), theme.faint);
		eyebrow.add(screenInfo).minWidth(0f).growX().left();
		headerLeft.add(eyebrow).left().growX().spaceBottom(4f).row();

		final Table titleRow = new Table();
		titleRow.left();
		titleRow.add(theme.icon(Symbol.GRIP, theme.cMuted)).size(16f).spaceRight(6f);
		titleRow.add(truncate(MenuI18n.t("skin.ui.title"), theme.title)).minWidth(0f).growX().left();
		headerLeft.add(titleRow).left().growX();

		final TextButton closeButton = button("×", theme.miniIconBtn, () -> {
			closeDropdown();
			cancelTransition();
			onClose.run();
		});
		titleBar.add(headerLeft).growX().minWidth(0f).left().spaceRight(8f);
		titleBar.add(closeButton).size(28f, 28f).top().right();

		titleBar.addListener(new InputListener() {
			private float lastStageX;
			private float lastStageY;
			private boolean dragging;

			@Override
			public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
				final Actor target = event.getTarget();
				if (target != null && (target == closeButton || target.isDescendantOf(closeButton))) {
					dragging = false;
					return false;
				}
				closeDropdown();
				lastStageX = event.getStageX();
				lastStageY = event.getStageY();
				dragging = true;
				root.toFront();
				return true;
			}

			@Override
			public void touchDragged(InputEvent event, float x, float y, int pointer) {
				if (!dragging) {
					return;
				}
				final float stageX = event.getStageX();
				final float stageY = event.getStageY();
				final float dx = stageX - lastStageX;
				final float dy = stageY - lastStageY;
				lastStageX = stageX;
				lastStageY = stageY;
				final float vpW = resolveViewportWidth();
				final float vpH = resolveViewportHeight();
				controller.dragBy(dx, dy, vpW, vpH);
				root.setPosition(controller.getPanelX(), controller.getPanelY());
			}

			@Override
			public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
				dragging = false;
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
		contentFrame.add(scroll).grow().minHeight(120f).spaceBottom(0f).row();
		activeScrollPane = scroll;

		// 3. Footer (hairline divider + optional status + Revert / Menu / primary Apply)
		addHairline(contentFrame, 8f, 8f);
		final Table footer = new Table();
		footer.defaults().growX().spaceBottom(6f);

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

		actions.add(revertBtn).height(30f).minWidth(74f).left();
		actions.add().growX();
		actions.add(backBtn).height(30f).minWidth(70f).spaceRight(8f);
		actions.add(applyBtn).height(30f).minWidth(92f).right();
		footer.add(actions).growX().spaceBottom(0f);

		contentFrame.add(footer).growX().spaceBottom(0f);

		// Short skins and the switch preview do not need a full-height empty panel.
		final float availableWidth = Math.max(260f, controller.getPanelWidth() - 36f);
		body.setWidth(availableWidth);
		body.validate();
		footer.setWidth(availableWidth);
		footer.validate();
		preferredHeight = Math.min(SkinSettingsController.DEFAULT_PANEL_HEIGHT,
				Math.max(268f, 64f + titleBar.getPrefHeight() + footer.getPrefHeight() + body.getPrefHeight()));
		final float oldTop = controller.getPanelY() + controller.getPanelHeight();
		clampToViewport(resolveViewportWidth(), resolveViewportHeight());
		controller.dragBy(0f, oldTop - controller.getPanelY() - controller.getPanelHeight(),
				resolveViewportWidth(), resolveViewportHeight());
		root.setPosition(controller.getPanelX(), controller.getPanelY());
		root.validate();
		if (savedScrollY > 0f) {
			scroll.layout();
			scroll.setScrollY(savedScrollY);
			scroll.updateVisualScroll();
		}
		final Stage stage = root.getStage();
		if (stage != null) {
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

			line.add(nameLabel).width(132f).left().minWidth(0f).spaceRight(4f);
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

			line.add(nameLabel).width(132f).left().minWidth(0f).spaceRight(4f);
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
		final TextButton trigger = new TextButton(safeText + dropdownCaret(), baseStyle);
		trigger.setName(triggerName);
		trigger.pad(2f, 8f, 2f, 8f);
		trigger.getLabel().setAlignment(Align.center);
		trigger.getLabel().setEllipsis(true);
		trigger.getLabelCell().minWidth(0f).growX();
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

	private String dropdownCaret() {
		if (theme != null && theme.small != null) {
			final BitmapFont.BitmapFontData data = theme.small.getData();
			if (hasGlyph(data, '\u25BE')) {
				return " \u25BE";
			}
			if (hasGlyph(data, '\u25BC')) {
				return " \u25BC";
			}
		}
		return " v";
	}

	private static boolean hasGlyph(BitmapFont.BitmapFontData data, char ch) {
		if (data == null) {
			return false;
		}
		final BitmapFont.Glyph g = data.getGlyph(ch);
		return g != null && g != data.missingGlyph && g.id == ch;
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
				controller.applyLive();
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
					cancelTransition();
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
				? Color.valueOf("E6EEF8")
				: Color.valueOf("0B1522");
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
