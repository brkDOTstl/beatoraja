package bms.player.beatoraja.menu;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import com.badlogic.gdx.Gdx;
import static bms.player.beatoraja.menu.MenuTheme.*;
import bms.player.beatoraja.menu.MenuTheme.Symbol;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.scenes.scene2d.Actor;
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

	private MenuTheme theme;
	private final SkinSettingsController controller;
	private final Runnable onBack, onClose;
	private Consumer<Boolean> numericEditStateListener;
	private final Table root = new Table();
	private final Table contentFrame = new Table();
	private ScrollPane activeScrollPane;
	private float preferredHeight = SkinSettingsController.DEFAULT_PANEL_HEIGHT;
	private float lastViewportWidth = 1280f;
	private float lastViewportHeight = 720f;

	public SkinSettingsPanel(SkinSettingsController controller, BitmapFont font,
			TextureRegionDrawable whiteDrawable, Runnable onBack, Runnable onClose) {
		this(controller, new MenuTheme(font, font, font, Objects.requireNonNull(whiteDrawable)), onBack, onClose);
	}

	SkinSettingsPanel(SkinSettingsController controller, MenuTheme theme, Runnable onBack, Runnable onClose) {
		this.controller = Objects.requireNonNull(controller, "controller");
		this.theme = Objects.requireNonNull(theme);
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

	void setNumericEditStateListener(Consumer<Boolean> listener) {
		this.numericEditStateListener = listener;
	}

	void setTheme(MenuTheme nextTheme) {
		if (nextTheme == null || nextTheme == this.theme) {
			return;
		}
		this.theme = nextTheme;
		root.setBackground(theme.cardBg);
		if (root.isVisible() && contentFrame.getChildren().size > 0) {
			rebuild();
		}
	}

	public void clampToViewport(float viewportWidth, float viewportHeight) {
		if (Float.isFinite(viewportWidth) && viewportWidth > 0f) {
			lastViewportWidth = viewportWidth;
		}
		if (Float.isFinite(viewportHeight) && viewportHeight > 0f) {
			lastViewportHeight = viewportHeight;
		}
		final float targetW = Math.min(SkinSettingsController.DEFAULT_PANEL_WIDTH, Math.max(300f, lastViewportWidth - 20f));
		final float targetH = Math.min(preferredHeight, Math.max(260f, lastViewportHeight - 20f));
		controller.setPanelSize(targetW, targetH);
		controller.clampToViewport(lastViewportWidth, lastViewportHeight);
		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		root.setPosition(controller.getPanelX(), controller.getPanelY());
	}

	public void rebuild() {
		MenuWidgets.cancelAllNumericEdits();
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

		final TextButton closeButton = button("×", theme.miniIconBtn, onClose);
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
			controller.cancel();
			rebuild();
		});
		final TextButton backBtn = button(MenuI18n.t("skin.ui.back"), theme.quiet, onBack);
		backBtn.setName("SKIN_BACK");
		final TextButton applyBtn = button(
				MenuI18n.t(controller.isSwitchingToDifferentSkin() ? "skin.ui.switchSkin" : "skin.ui.apply"),
				theme.primary, () -> {
					controller.applyLive();
					rebuild();
				});

		actions.add(revertBtn).height(32f).minWidth(76f).left();
		actions.add().growX();
		actions.add(backBtn).height(32f).minWidth(72f).spaceRight(8f);
		actions.add(applyBtn).height(32f).minWidth(96f).right();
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
		final Label skinName = new Label(
				controller.getSelectedSkinName(),
				controller.isSwitchingToDifferentSkin() ? theme.hint : theme.normal);
		skinName.setAlignment(Align.center);
		skinName.setEllipsis(true);

		strip.add(prev).size(26f, 26f).spaceRight(6f);
		strip.add(skinName).growX().minWidth(0f);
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

			final Label nameLabel = new Label(row.name(), theme.normal);
			nameLabel.setEllipsis(true);
			final Label valueLabel = new Label(row.currentLabel(), theme.secondary);
			valueLabel.setAlignment(Align.center);
			valueLabel.setEllipsis(true);

			line.add(nameLabel).width(136f).left().minWidth(0f).spaceRight(4f);
			line.add(button("<", theme.miniIconBtn, () -> {
				controller.stepOption(rowIndex, -1);
				rebuild();
			})).size(24f, 24f).spaceRight(4f);
			line.add(valueLabel).growX().minWidth(0f).spaceRight(4f);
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

			final Label nameLabel = new Label(row.name(), theme.normal);
			nameLabel.setEllipsis(true);
			final Label valueLabel = new Label(row.currentChoice(), theme.secondary);
			valueLabel.setAlignment(Align.center);
			valueLabel.setEllipsis(true);

			line.add(nameLabel).width(136f).left().minWidth(0f).spaceRight(4f);
			line.add(button("<", theme.miniIconBtn, () -> {
				controller.stepFile(rowIndex, -1);
				rebuild();
			})).size(24f, 24f).spaceRight(4f);
			line.add(valueLabel).growX().minWidth(0f).spaceRight(4f);
			line.add(button(">", theme.miniIconBtn, () -> {
				controller.stepFile(rowIndex, 1);
				rebuild();
			})).size(24f, 24f);
			section.add(line).growX().row();
		}
		body.add(section).growX().row();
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
