package bms.player.beatoraja.menu;

import java.util.List;
import java.util.Objects;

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
 * Floating, draggable LibGDX Scene2D panel for {@code ESC -> 皮肤设置}.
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
	private final Table root = new Table();
	private final Image accentBar;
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
		root.setBackground(theme.rim);
		root.pad(1f);
		this.accentBar = new Image(theme.topAccent);
		this.accentBar.setTouchable(Touchable.disabled);
		root.add(this.accentBar).growX().height(3f).row();
		contentFrame.setBackground(theme.panel);
		contentFrame.top().left().pad(10f, 12f, 12f, 12f);
		root.add(contentFrame).grow();
		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		root.setPosition(controller.getPanelX(), controller.getPanelY());
	}

	public Actor getRootActor() {
		return root;
	}

	void setTheme(MenuTheme nextTheme) {
		if (nextTheme == null || nextTheme == this.theme) {
			return;
		}
		this.theme = nextTheme;
		root.setBackground(theme.rim);
		accentBar.setDrawable(theme.topAccent);
		contentFrame.setBackground(theme.panel);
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
		final float savedScrollY = activeScrollPane != null ? activeScrollPane.getScrollY() : 0f;
		contentFrame.clearChildren();
		contentFrame.defaults().growX().spaceBottom(6f);

		// 1. Draggable title bar
		final Table titleBar = new Table();
		titleBar.pad(1f, 0f, 7f, 0f);
		titleBar.setTouchable(Touchable.enabled);
		titleBar.add(theme.icon(Symbol.GRIP, theme.cMuted)).size(21f).spaceRight(4f);
		titleBar.add(truncate(MenuI18n.t("skin.ui.title"), theme.title)).minWidth(0).growX();
		Label info = truncate(controller.getScreenLabel() + "  /  " + controller.getSideLabel(), theme.faint);
		titleBar.add(info).minWidth(0).maxWidth(137f).right().spaceRight(8f);
		final TextButton closeButton = button("×", theme.quiet, onClose);
		titleBar.add(closeButton).size(30f);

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
		contentFrame.add(titleBar).growX().row();

		// 2. Scrollable body
		final Table body = new Table();
		body.top().left().pad(0f, 0f, 0f, 7f);
		body.defaults().growX().spaceBottom(6f);

		buildSkinSelectorSection(body);
		if (controller.isSwitchingToDifferentSkin()) {
			final Label switchHint = new Label(MenuI18n.t("skin.ui.switchHint"), theme.hint);
			switchHint.setWrap(true);
			final Table hintBox = new Table();
			hintBox.setBackground(theme.section);
			hintBox.pad(8f);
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
		contentFrame.add(scroll).grow().minHeight(120f).row();
		activeScrollPane = scroll;

		// 3. Footer (status + actions)
		final Table footer = new Table();
		footer.padTop(4f);
		footer.defaults().growX().spaceBottom(6f);

		final String status = controller.getStatusMessage();
		if (status != null && !status.isEmpty()) {
			final Label statusLabel = new Label(status, controller.isStatusError() ? theme.error : theme.accent);
			statusLabel.setWrap(true);
			footer.add(statusLabel).growX().left().row();
		}

		final Table actions = new Table();
		actions.defaults().height(36f).spaceRight(7f).growX();
		actions.add(button(MenuI18n.t(controller.isSwitchingToDifferentSkin() ? "skin.ui.switchSkin" : "skin.ui.apply"),
				theme.primary, () -> {
					controller.applyLive();
					rebuild();
				}));
		actions.add(button(MenuI18n.t("skin.ui.revert"), theme.quiet, () -> {
			controller.cancel();
			rebuild();
		}));
		final TextButton backBtn = button(MenuI18n.t("skin.ui.back"), theme.quiet, onBack);
		backBtn.setName("SKIN_BACK");
		actions.add(backBtn).spaceRight(0f);
		footer.add(actions).growX().spaceBottom(0f);

		contentFrame.add(footer).growX().spaceBottom(0f);

		// Short skins and the switch preview do not need a full-height empty panel.
		float availableWidth = Math.max(260f, controller.getPanelWidth() - 34f);
		body.setWidth(availableWidth);
		body.validate();
		footer.setWidth(availableWidth);
		footer.validate();
		preferredHeight = Math.min(SkinSettingsController.DEFAULT_PANEL_HEIGHT,
				Math.max(252f, 64f + titleBar.getPrefHeight() + footer.getPrefHeight() + body.getPrefHeight()));
		float oldTop = controller.getPanelY() + controller.getPanelHeight();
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
		final Table section = new Table();
		section.setBackground(theme.section);
		section.pad(10f);
		section.defaults().space(7f);

		final int count = controller.getAvailableSkins().size();
		final int index = controller.getSelectedSkinIndex();
		final String countSuffix = count > 0 && index >= 0 ? ("    " + (index + 1) + " / " + count) : "";
		section.add(new Label(MenuI18n.t(controller.isSwitchingToDifferentSkin() ? "skin.ui.pendingSkin" : "skin.ui.currentSkin")
				+ countSuffix, theme.accent)).colspan(3).left().row();

		final TextButton prev = button("<", theme.quiet, () -> {
			controller.stepSkin(-1);
			rebuild();
		});
		final TextButton next = button(">", theme.quiet, () -> {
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

		section.add(prev).size(34f, 32f);
		section.add(skinName).growX().minWidth(0f);
		section.add(next).size(34f, 32f).row();

		body.add(section).growX().row();
	}

	private void buildOffsetsSection(Table body, List<SkinSettingsController.OffsetRow> rows) {
		final Table section = new Table();
		section.setBackground(theme.section);
		section.pad(10f);
		section.defaults().growX().spaceBottom(4f);

		section.add(new Label(MenuI18n.t("skin.ui.offsets"), theme.accent)).left().row();

		for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
			final int rIdx = rowIndex;
			final SkinSettingsController.OffsetRow row = rows.get(rowIndex);
			final Table card = new Table();
			card.setBackground(theme.panel);
			card.pad(6f);
			card.defaults().space(4f);

			final Label nameLabel = new Label(row.name(), theme.normal);
			nameLabel.setEllipsis(true);
			card.add(nameLabel).colspan(6).growX().left().minWidth(0f).row();

			for (int axis = 0; axis < SkinSettingsController.AXIS_COUNT; axis++) {
				if (!row.isAxisEnabled(axis)) {
					continue;
				}
				final int axisIdx = axis;
				final Label axisLabel = new Label(MenuI18n.t(AXIS_KEYS[axis]), theme.secondary);
				final Label valueLabel = new Label(Integer.toString(row.value(axis)), theme.normal);
				valueLabel.setAlignment(Align.center);

				card.add(axisLabel).width(44f).left();
				card.add(button("-10", theme.quiet, () -> {
					controller.stepOffset(rIdx, axisIdx, -10);
					rebuild();
				})).size(38f, 24f);
				card.add(button("-", theme.quiet, () -> {
					controller.stepOffset(rIdx, axisIdx, -1);
					rebuild();
				})).size(26f, 24f);
				card.add(valueLabel).growX().minWidth(48f);
				card.add(button("+", theme.quiet, () -> {
					controller.stepOffset(rIdx, axisIdx, 1);
					rebuild();
				})).size(26f, 24f);
				card.add(button("+10", theme.quiet, () -> {
					controller.stepOffset(rIdx, axisIdx, 10);
					rebuild();
				})).size(38f, 24f).row();
			}
			section.add(card).growX().row();
		}
		body.add(section).growX().row();
	}

	private void buildOptionsSection(Table body, List<SkinSettingsController.OptionRow> rows) {
		final Table section = new Table();
		section.setBackground(theme.section);
		section.pad(10f);
		section.defaults().growX().spaceBottom(4f);

		section.add(new Label(MenuI18n.t("skin.ui.options"), theme.accent)).left().row();

		for (int i = 0; i < rows.size(); i++) {
			final int rowIndex = i;
			final SkinSettingsController.OptionRow row = rows.get(i);
			final Table line = new Table();
			line.setBackground(theme.row);
			line.pad(5f, 6f, 5f, 6f);
			line.defaults().space(4f);

			final Label nameLabel = new Label(row.name(), theme.normal);
			nameLabel.setEllipsis(true);
			final Label valueLabel = new Label(row.currentLabel(), theme.secondary);
			valueLabel.setAlignment(Align.center);
			valueLabel.setEllipsis(true);

			line.add(nameLabel).width(132f).left().minWidth(0f);
			line.add(button("<", theme.quiet, () -> {
				controller.stepOption(rowIndex, -1);
				rebuild();
			})).size(26f, 24f);
			line.add(valueLabel).growX().minWidth(0f);
			line.add(button(">", theme.quiet, () -> {
				controller.stepOption(rowIndex, 1);
				rebuild();
			})).size(26f, 24f);
			section.add(line).growX().row();
		}
		body.add(section).growX().row();
	}

	private void buildFilesSection(Table body, List<SkinSettingsController.FileRow> rows) {
		final Table section = new Table();
		section.setBackground(theme.section);
		section.pad(10f);
		section.defaults().growX().spaceBottom(4f);

		section.add(new Label(MenuI18n.t("skin.ui.files"), theme.accent)).left().row();

		for (int i = 0; i < rows.size(); i++) {
			final int rowIndex = i;
			final SkinSettingsController.FileRow row = rows.get(i);
			final Table line = new Table();
			line.setBackground(theme.row);
			line.pad(5f, 6f, 5f, 6f);
			line.defaults().space(4f);

			final Label nameLabel = new Label(row.name(), theme.normal);
			nameLabel.setEllipsis(true);
			final Label valueLabel = new Label(row.currentChoice(), theme.secondary);
			valueLabel.setAlignment(Align.center);
			valueLabel.setEllipsis(true);

			line.add(nameLabel).width(132f).left().minWidth(0f);
			line.add(button("<", theme.quiet, () -> {
				controller.stepFile(rowIndex, -1);
				rebuild();
			})).size(26f, 24f);
			line.add(valueLabel).growX().minWidth(0f);
			line.add(button(">", theme.quiet, () -> {
				controller.stepFile(rowIndex, 1);
				rebuild();
			})).size(26f, 24f);
			section.add(line).growX().row();
		}
		body.add(section).growX().row();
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
