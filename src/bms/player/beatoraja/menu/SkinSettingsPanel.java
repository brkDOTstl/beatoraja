package bms.player.beatoraja.menu;

import java.util.List;
import java.util.Objects;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.InputListener;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Align;

/**
 * Floating, draggable LibGDX Scene2D panel for {@code ESC -> 皮肤设置}.
 *
 * <p>Never fills the parent stage and draws no full-screen dimmer so the playfield or screen
 * remains fully visible while adjusting offsets or switching skins.
 */
public final class SkinSettingsPanel {

	private static final Color COLOR_BORDER = Color.valueOf("3b566eff");
	private static final Color COLOR_BG = Color.valueOf("141c24ee");
	private static final Color COLOR_TITLE_BG = Color.valueOf("1d2e3ef5");
	private static final Color COLOR_SECTION_BG = Color.valueOf("1b2733ee");
	private static final Color COLOR_ROW_BG = Color.valueOf("1f2c39d8");

	private final SkinSettingsController controller;
	private final BitmapFont font;
	private final TextureRegionDrawable whiteDrawable;
	private final Runnable onBack;
	private final Runnable onClose;

	private final Label.LabelStyle titleStyle;
	private final Label.LabelStyle bodyStyle;
	private final Label.LabelStyle mutedStyle;
	private final Label.LabelStyle accentStyle;
	private final Label.LabelStyle successStyle;
	private final Label.LabelStyle warnStyle;
	private final Label.LabelStyle errorStyle;

	private final TextButton.TextButtonStyle buttonStyle;
	private final TextButton.TextButtonStyle primaryButtonStyle;
	private final TextButton.TextButtonStyle compactButtonStyle;
	private final ScrollPane.ScrollPaneStyle scrollStyle;

	private final Table root;
	private final Table contentFrame;
	private ScrollPane activeScrollPane;
	private float lastViewportWidth = 1280f;
	private float lastViewportHeight = 720f;

	public SkinSettingsPanel(
			SkinSettingsController controller,
			BitmapFont font,
			TextureRegionDrawable whiteDrawable,
			Runnable onBack,
			Runnable onClose) {
		this.controller = Objects.requireNonNull(controller, "controller");
		this.font = Objects.requireNonNull(font, "font");
		this.whiteDrawable = Objects.requireNonNull(whiteDrawable, "whiteDrawable");
		this.onBack = onBack != null ? onBack : () -> {};
		this.onClose = onClose != null ? onClose : () -> {};

		this.titleStyle = new Label.LabelStyle(font, Color.WHITE);
		this.bodyStyle = new Label.LabelStyle(font, Color.valueOf("e8eef5"));
		this.mutedStyle = new Label.LabelStyle(font, Color.valueOf("9ab0c4"));
		this.accentStyle = new Label.LabelStyle(font, Color.valueOf("6ad3ff"));
		this.successStyle = new Label.LabelStyle(font, Color.valueOf("72f09a"));
		this.warnStyle = new Label.LabelStyle(font, Color.valueOf("ffb85c"));
		this.errorStyle = new Label.LabelStyle(font, Color.valueOf("ff7373"));

		this.buttonStyle = makeButtonStyle("253340", "364b5e", "1a252f", "1a2229", Color.WHITE, Color.valueOf("6f8090"));
		this.primaryButtonStyle = makeButtonStyle("29577a", "36709c", "1d405b", "1c2b38", Color.WHITE, Color.valueOf("8aa0b2"));
		this.compactButtonStyle = makeButtonStyle("2a3947", "3d5469", "1e2933", "1a2229", Color.valueOf("e8eef5"), Color.valueOf("627280"));

		final Drawable track = whiteDrawable.tint(Color.valueOf("18222b"));
		final Drawable knob = whiteDrawable.tint(Color.valueOf("4f6a82"));
		track.setMinWidth(7f);
		knob.setMinWidth(7f);
		knob.setMinHeight(22f);
		this.scrollStyle = new ScrollPane.ScrollPaneStyle(null, null, null, track, knob);

		this.root = new Table();
		this.root.setFillParent(false);
		this.root.setBackground(whiteDrawable.tint(COLOR_BORDER));
		this.root.pad(1.5f);

		this.contentFrame = new Table();
		this.contentFrame.setBackground(whiteDrawable.tint(COLOR_BG));
		this.contentFrame.top().left();
		this.root.add(contentFrame).grow();

		this.root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		this.root.setPosition(controller.getPanelX(), controller.getPanelY());
	}

	public Actor getRootActor() {
		return root;
	}

	public void clampToViewport(float viewportWidth, float viewportHeight) {
		if (Float.isFinite(viewportWidth) && viewportWidth > 0f) {
			lastViewportWidth = viewportWidth;
		}
		if (Float.isFinite(viewportHeight) && viewportHeight > 0f) {
			lastViewportHeight = viewportHeight;
		}
		final float targetW = Math.min(SkinSettingsController.DEFAULT_PANEL_WIDTH, Math.max(300f, lastViewportWidth - 20f));
		final float targetH = Math.min(SkinSettingsController.DEFAULT_PANEL_HEIGHT, Math.max(260f, lastViewportHeight - 20f));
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
		titleBar.setBackground(whiteDrawable.tint(COLOR_TITLE_BG));
		titleBar.pad(8f, 10f, 8f, 8f);
		titleBar.setTouchable(Touchable.enabled);

		final Label titleLabel = new Label("皮肤设置（拖动标题栏移动）", titleStyle);
		titleLabel.setEllipsis(true);
		final Label metaLabel = new Label("[" + controller.getScreenLabel() + " / " + controller.getSideLabel() + "]", accentStyle);
		final TextButton closeButton = button("×", compactButtonStyle, onClose);

		titleBar.add(titleLabel).growX().left().minWidth(0f).spaceRight(6f);
		titleBar.add(metaLabel).right().spaceRight(6f);
		titleBar.add(closeButton).size(26f, 24f).right();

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
		body.top().left().pad(6f, 10f, 6f, 10f);
		body.defaults().growX().spaceBottom(6f);

		buildSkinSelectorSection(body);
		if (controller.isSwitchingToDifferentSkin()) {
			final Label switchHint = new Label(
					"切换至「" + controller.getSelectedSkinName() + "」时将沿用该皮肤的独立配置，点击下方「立即应用/切换」立即生效。",
					warnStyle);
			switchHint.setWrap(true);
			final Table hintBox = new Table();
			hintBox.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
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
				final Label empty = new Label("当前皮肤未声明自定义选项、文件或偏移。", mutedStyle);
				empty.setWrap(true);
				body.add(empty).growX().left().padTop(4f).row();
			}
		}

		final ScrollPane scroll = new ScrollPane(body, scrollStyle);
		scroll.setScrollingDisabled(true, false);
		scroll.setFadeScrollBars(false);
		scroll.setOverscroll(false, false);
		contentFrame.add(scroll).grow().minHeight(120f).row();
		activeScrollPane = scroll;

		// 3. Footer (status + actions)
		final Table footer = new Table();
		footer.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
		footer.pad(8f, 10f, 8f, 10f);
		footer.defaults().growX().spaceBottom(6f);

		final String status = controller.getStatusMessage();
		if (status != null && !status.isEmpty()) {
			final Label statusLabel = new Label(status, controller.isStatusError() ? errorStyle : successStyle);
			statusLabel.setWrap(true);
			footer.add(statusLabel).growX().left().row();
		}

		final Table actions = new Table();
		actions.defaults().height(30f).spaceRight(6f).growX();
		actions.add(button(controller.isSwitchingToDifferentSkin() ? "立即切换皮肤" : "立即应用/切换",
				primaryButtonStyle, () -> {
					controller.applyLive();
					rebuild();
				}));
		actions.add(button("撤销改动", buttonStyle, () -> {
			controller.cancel();
			rebuild();
		}));
		actions.add(button("返回菜单", buttonStyle, onBack));
		actions.add(button("关闭", compactButtonStyle, onClose)).spaceRight(0f);
		footer.add(actions).growX().spaceBottom(0f);

		contentFrame.add(footer).growX().spaceBottom(0f);

		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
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
		section.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
		section.pad(8f);
		section.defaults().space(4f);

		final int count = controller.getAvailableSkins().size();
		final int index = controller.getSelectedSkinIndex();
		final String countSuffix = count > 0 && index >= 0 ? (" (" + (index + 1) + "/" + count + ")") : "";
		section.add(new Label("皮肤选择" + countSuffix, accentStyle)).colspan(3).left().row();

		final TextButton prev = button("<", compactButtonStyle, () -> {
			controller.stepSkin(-1);
			rebuild();
		});
		final TextButton next = button(">", compactButtonStyle, () -> {
			controller.stepSkin(1);
			rebuild();
		});
		if (count <= 1) {
			prev.setDisabled(true);
			next.setDisabled(true);
		}
		final Label skinName = new Label(
				controller.getSelectedSkinName(),
				controller.isSwitchingToDifferentSkin() ? warnStyle : bodyStyle);
		skinName.setAlignment(Align.center);
		skinName.setEllipsis(true);

		section.add(prev).size(30f, 28f);
		section.add(skinName).growX().minWidth(0f);
		section.add(next).size(30f, 28f).row();

		body.add(section).growX().row();
	}

	private void buildOffsetsSection(Table body, List<SkinSettingsController.OffsetRow> rows) {
		final Table section = new Table();
		section.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
		section.pad(8f);
		section.defaults().growX().spaceBottom(4f);

		section.add(new Label("自定义偏移（实时预览，点击应用后保存）", accentStyle)).left().row();

		for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
			final int rIdx = rowIndex;
			final SkinSettingsController.OffsetRow row = rows.get(rowIndex);
			final Table card = new Table();
			card.setBackground(whiteDrawable.tint(COLOR_ROW_BG));
			card.pad(6f);
			card.defaults().space(4f);

			final Label nameLabel = new Label(row.name(), bodyStyle);
			nameLabel.setEllipsis(true);
			card.add(nameLabel).colspan(6).growX().left().minWidth(0f).row();

			for (int axis = 0; axis < SkinSettingsController.AXIS_COUNT; axis++) {
				if (!row.isAxisEnabled(axis)) {
					continue;
				}
				final int axisIdx = axis;
				final Label axisLabel = new Label(SkinSettingsController.AXIS_LABELS[axis], mutedStyle);
				final Label valueLabel = new Label(Integer.toString(row.value(axis)), bodyStyle);
				valueLabel.setAlignment(Align.center);

				card.add(axisLabel).width(24f).left();
				card.add(button("-10", compactButtonStyle, () -> {
					controller.stepOffset(rIdx, axisIdx, -10);
					rebuild();
				})).size(38f, 24f);
				card.add(button("-", compactButtonStyle, () -> {
					controller.stepOffset(rIdx, axisIdx, -1);
					rebuild();
				})).size(26f, 24f);
				card.add(valueLabel).growX().minWidth(48f);
				card.add(button("+", compactButtonStyle, () -> {
					controller.stepOffset(rIdx, axisIdx, 1);
					rebuild();
				})).size(26f, 24f);
				card.add(button("+10", compactButtonStyle, () -> {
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
		section.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
		section.pad(8f);
		section.defaults().growX().spaceBottom(4f);

		section.add(new Label("自定义选项（点击应用后生效）", accentStyle)).left().row();

		for (int i = 0; i < rows.size(); i++) {
			final int rowIndex = i;
			final SkinSettingsController.OptionRow row = rows.get(i);
			final Table line = new Table();
			line.setBackground(whiteDrawable.tint(COLOR_ROW_BG));
			line.pad(5f, 6f, 5f, 6f);
			line.defaults().space(4f);

			final Label nameLabel = new Label(row.name(), bodyStyle);
			nameLabel.setEllipsis(true);
			final Label valueLabel = new Label(row.currentLabel(), mutedStyle);
			valueLabel.setAlignment(Align.center);
			valueLabel.setEllipsis(true);

			line.add(nameLabel).width(145f).left().minWidth(0f);
			line.add(button("<", compactButtonStyle, () -> {
				controller.stepOption(rowIndex, -1);
				rebuild();
			})).size(26f, 24f);
			line.add(valueLabel).growX().minWidth(0f);
			line.add(button(">", compactButtonStyle, () -> {
				controller.stepOption(rowIndex, 1);
				rebuild();
			})).size(26f, 24f);
			section.add(line).growX().row();
		}
		body.add(section).growX().row();
	}

	private void buildFilesSection(Table body, List<SkinSettingsController.FileRow> rows) {
		final Table section = new Table();
		section.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
		section.pad(8f);
		section.defaults().growX().spaceBottom(4f);

		section.add(new Label("自定义文件（点击应用后生效）", accentStyle)).left().row();

		for (int i = 0; i < rows.size(); i++) {
			final int rowIndex = i;
			final SkinSettingsController.FileRow row = rows.get(i);
			final Table line = new Table();
			line.setBackground(whiteDrawable.tint(COLOR_ROW_BG));
			line.pad(5f, 6f, 5f, 6f);
			line.defaults().space(4f);

			final Label nameLabel = new Label(row.name(), bodyStyle);
			nameLabel.setEllipsis(true);
			final Label valueLabel = new Label(row.currentChoice(), mutedStyle);
			valueLabel.setAlignment(Align.center);
			valueLabel.setEllipsis(true);

			line.add(nameLabel).width(145f).left().minWidth(0f);
			line.add(button("<", compactButtonStyle, () -> {
				controller.stepFile(rowIndex, -1);
				rebuild();
			})).size(26f, 24f);
			line.add(valueLabel).growX().minWidth(0f);
			line.add(button(">", compactButtonStyle, () -> {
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

	private TextButton.TextButtonStyle makeButtonStyle(
			String upHex, String overHex, String downHex, String disabledHex, Color fontColor, Color disabledColor) {
		final TextButton.TextButtonStyle style = new TextButton.TextButtonStyle();
		style.up = whiteDrawable.tint(Color.valueOf(upHex));
		style.over = whiteDrawable.tint(Color.valueOf(overHex));
		style.down = whiteDrawable.tint(Color.valueOf(downHex));
		style.disabled = whiteDrawable.tint(Color.valueOf(disabledHex));
		style.font = font;
		style.fontColor = fontColor;
		style.disabledFontColor = disabledColor;
		return style;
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
