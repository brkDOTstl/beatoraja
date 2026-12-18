package bms.player.beatoraja.menu;

import java.util.Locale;
import java.util.Objects;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.math.Matrix4;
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
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.viewport.ScreenViewport;

import bms.player.beatoraja.MainController;
import bms.player.beatoraja.skin.CoreVisualSettings;
import bms.player.beatoraja.skin.CoreVisualSettings.Tune;

/** A separate draggable panel for engine-wide controls, independent of the selected skin's options. */
public final class HotkeyMenuOverlay implements Disposable {
	private final MainController main;
	private final HotkeyMenuController controller;
	private final Stage stage = new Stage(new ScreenViewport());
	private final MenuTheme theme;
	private final boolean ownsTheme;
	private final Table root = new Table();
	private final Table contentFrame = new Table();
	private ScrollPane activeScrollPane;
	private HotkeyMenuController.Tab lastBuiltTab;
	private final GlyphLayout hintLayout = new GlyphLayout();
	private final Matrix4 hintProjection = new Matrix4();
	private int lastViewportWidth;
	private int lastViewportHeight;
	private boolean disposed;

	public HotkeyMenuOverlay(MainController main, HotkeyMenuController controller) {
		this(main, controller, null);
	}

	public HotkeyMenuOverlay(MainController main, HotkeyMenuController controller, InGameMenuOverlay menu) {
		this.main = Objects.requireNonNull(main);
		this.controller = Objects.requireNonNull(controller);
		this.ownsTheme = menu == null;
		this.theme = ownsTheme ? InGameMenuOverlay.createTheme(main) : menu.theme();
		root.setBackground(theme.rim);
		root.pad(1f);
		contentFrame.setBackground(theme.panel);
		contentFrame.pad(10f);
		contentFrame.top().left();
		root.add(contentFrame).grow();
		stage.addActor(root);
	}

	public Stage stage() {
		return stage;
	}

	public void resize(int width, int height) {
		if (disposed || width <= 0 || height <= 0) {
			return;
		}
		lastViewportWidth = width;
		lastViewportHeight = height;
		ScreenViewport vp = (ScreenViewport)stage.getViewport();
		vp.setUnitsPerPixel(1f / InGameMenuOverlay.displayScale(width, height));
		vp.update(width, height, true);
		clampToViewport(vp.getWorldWidth(), vp.getWorldHeight());
		controller.markDirty();
	}

	/** In-play digit feedback has no input processor, backdrop, or interactive panel. */
	public void drawHint(long now) {
		if (disposed || Gdx.graphics == null) return;
		String text = controller.hintAt(now);
		if (text == null) return;
		int width = Gdx.graphics.getWidth(), height = Gdx.graphics.getHeight();
		if (width < 96 || height < 64) return;
		float scale = InGameMenuOverlay.displayScale(width, height);
		float w = width / scale, h = height / scale;
		var batch = stage.getBatch();
		var font = theme.body;
		hintLayout.setText(font, text, 0, text.length(), MenuTheme.TEXT, w - 64, Align.left, false, "…");
		float x = Math.round((w - hintLayout.width) / 2f);
		batch.setProjectionMatrix(hintProjection.setToOrtho2D(0, 0, w, h));
		batch.begin();
		try {
			batch.setColor(1, 1, 1, .87f);
			theme.panel.draw(batch, x - 18, h - 56, hintLayout.width + 36, 38);
			batch.setColor(Color.WHITE);
			font.draw(batch, hintLayout, x, Math.round(h - 37f + hintLayout.height * .5f));
		} finally {
			batch.setColor(Color.WHITE);
			batch.end();
		}
	}

	public void draw() {
		if (disposed || Gdx.graphics == null || !main.isHotkeyMenuOpen()) {
			return;
		}
		final int w = Gdx.graphics.getWidth();
		final int h = Gdx.graphics.getHeight();
		if (w <= 0 || h <= 0) {
			return;
		}
		if (w != lastViewportWidth || h != lastViewportHeight) {
			resize(w, h);
		}
		final HotkeyMenuController.Tab tab = controller.getActiveTab();
		if (controller.consumeDirty() || tab != lastBuiltTab) {
			rebuild();
		}
		stage.getViewport().apply();
		stage.act(Math.min(Gdx.graphics.getDeltaTime(), 1f / 30f));
		stage.draw();
	}

	private void clampToViewport(float viewportWidth, float viewportHeight) {
		final float targetW = Math.min(HotkeyMenuController.DEFAULT_PANEL_WIDTH, Math.max(300f, viewportWidth - 20f));
		final float targetH = Math.min(514f, viewportHeight - 20f);
		controller.setPanelSize(targetW, targetH);
		controller.clampToViewport(viewportWidth, viewportHeight);
		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		root.setPosition(controller.getPanelX(), controller.getPanelY());
	}

	private void rebuild() {
		final HotkeyMenuController.Tab tab = controller.getActiveTab();
		clampToViewport(stage.getWidth(), stage.getHeight());
		final float savedScrollY = (activeScrollPane != null && tab == lastBuiltTab) ? activeScrollPane.getScrollY() : 0f;
		lastBuiltTab = tab;

		contentFrame.clearChildren();
		contentFrame.defaults().growX().spaceBottom(5f);

		// 1. Draggable title bar
		final Table titleBar = new Table();
		titleBar.add(theme.icon(MenuTheme.Symbol.GRIP, MenuTheme.MUTED)).size(18f).spaceRight(6f);
		titleBar.pad(6f, 8f, 6f, 6f);
		titleBar.setTouchable(Touchable.enabled);

		final Label titleLabel = new Label("快捷键菜单", theme.title);
		titleLabel.setEllipsis(true);
		final Label modeLabel = new Label("通用设置", theme.accent);
		final TextButton closeButton = button("×", theme.quiet, controller::closeMenu);

		titleBar.add(titleLabel).growX().left().minWidth(0f).spaceRight(6f);
		titleBar.add(modeLabel).right().spaceRight(6f);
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
				final float sx = event.getStageX();
				final float sy = event.getStageY();
				final float dx = sx - lastStageX;
				final float dy = sy - lastStageY;
				lastStageX = sx;
				lastStageY = sy;
				final float vpW = stage.getViewport().getWorldWidth() > 0f ? stage.getViewport().getWorldWidth() : lastViewportWidth;
				final float vpH = stage.getViewport().getWorldHeight() > 0f ? stage.getViewport().getWorldHeight() : lastViewportHeight;
				controller.dragBy(dx, dy, vpW, vpH);
				root.setPosition(controller.getPanelX(), controller.getPanelY());
			}

			@Override
			public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
				dragging = false;
			}
		});
		contentFrame.add(titleBar).growX().row();

		Table tabs = new Table();
		tabs.defaults().height(32f).spaceRight(5f).uniformX().growX();
		for (var t : HotkeyMenuController.Tab.values()) {
			tabs.add(button(t.label(), t == tab ? theme.focusAction : theme.quiet, () -> controller.setActiveTab(t)));
		}
		contentFrame.add(tabs).growX().row();

		final Table body = new Table();
		body.top().left().pad(4f, 0f, 4f, 6f);
		body.defaults().growX().spaceBottom(6f);
		switch (tab) {
			case VISUAL -> buildVisualBody(body);
			case PLAY_TUNING -> buildPlayTuningBody(body);
			case HOTKEYS -> buildHotkeysBody(body);
		}

		final ScrollPane scroll = new ScrollPane(body, theme.scroll);
		scroll.setScrollingDisabled(true, false);
		scroll.setFadeScrollBars(false);
		scroll.setSmoothScrolling(false);
		scroll.setOverscroll(false, false);
		contentFrame.add(scroll).grow().minHeight(80f).row();
		activeScrollPane = scroll;

		// 4. Footer status + close hint
		final Table footer = new Table();
		footer.setBackground(theme.section);
		footer.pad(6f, 8f, 6f, 8f);
		final String status = controller.getStatusMessage();
		if (status != null && !status.isEmpty()) {
			final Label statusLabel = new Label(status, controller.isStatusError() ? theme.error : theme.accent);
			statusLabel.setWrap(true);
			footer.add(statusLabel).growX().left().spaceBottom(3f).row();
		}
		final Label hint = new Label("按住数字键配合方向键调节    ·    ESC 关闭", theme.faint);
		hint.setWrap(true);
		footer.add(hint).growX().left();
		contentFrame.add(footer).growX().spaceBottom(0f);

		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		root.setPosition(controller.getPanelX(), controller.getPanelY());
		root.validate();
		if (savedScrollY > 0f) {
			scroll.layout();
			scroll.setScrollY(savedScrollY);
			scroll.updateVisualScroll();
		}
		stage.setScrollFocus(scroll);
	}

	private void addTune(Table parent, Tune t) {
		int value = controller.getCoreVisualSettings().get(t);
		addSteppedRow(parent, t.label, t.format(value),
				() -> controller.stepVisual(t, -1), () -> controller.stepVisual(t, 1));
	}

	private void addAdjustment(Table parent, PlayHotkeyAction action) {
		switch (action) {
			case ADJUST_LANE_POSITION -> { addTune(parent, Tune.LANE_X); addTune(parent, Tune.LANE_Y); }
			case ADJUST_LANE_SCALE -> { addTune(parent, Tune.LANE_WIDTH); addTune(parent, Tune.LANE_HEIGHT); }
			case ADJUST_JUDGE_POSITION -> { addTune(parent, Tune.JUDGE_X); addTune(parent, Tune.JUDGE_Y); }
			case ADJUST_NOTE_SIZE -> { addTune(parent, Tune.NOTE_WIDTH); addTune(parent, Tune.NOTE_HEIGHT); }
			case ADJUST_BOMB -> {
				CoreVisualSettings v = controller.getCoreVisualSettings();
				addSteppedRow(parent, "爆炸不透明度", pct(v.getBombAlpha()),
						() -> controller.stepBombAlpha(-1), () -> controller.stepBombAlpha(1));
				addSteppedRow(parent, "爆炸大小", pct(v.getBombScale()),
						() -> controller.stepBombScale(-1), () -> controller.stepBombScale(1));
			}
			case ADJUST_BEAM -> { addTune(parent, Tune.BEAM_ALPHA); addTune(parent, Tune.BEAM_HEIGHT); }
			default -> throw new IllegalArgumentException("No adjustable axes for " + action);
		}
	}

	private void buildVisualBody(Table body) {
		CoreVisualSettings v = controller.getCoreVisualSettings();
		Table group = sectionTable();
		group.add(new Label("轨道与音符", theme.accent)).left().row();
		addAdjustment(group, PlayHotkeyAction.ADJUST_LANE_POSITION);
		addAdjustment(group, PlayHotkeyAction.ADJUST_LANE_SCALE);
		addAdjustment(group, PlayHotkeyAction.ADJUST_NOTE_SIZE);
		addTune(group, Tune.DARK);
		group.add(new Label("判定与特效", theme.accent)).padTop(8).left().row();
		addAdjustment(group, PlayHotkeyAction.ADJUST_JUDGE_POSITION);
		addTune(group, Tune.JUDGE_ALPHA);
		addAdjustment(group, PlayHotkeyAction.ADJUST_BOMB);
		addAdjustment(group, PlayHotkeyAction.ADJUST_BEAM);
		addSteppedRow(group, "长条特效不透明度", pct(v.getHoldAlpha()),
				() -> { controller.stepHoldAlpha(-1); },
				() -> { controller.stepHoldAlpha(1); });
		addSteppedRow(group, "长条特效大小", pct(v.getHoldScale()),
				() -> { controller.stepHoldScale(-1); },
				() -> { controller.stepHoldScale(1); });

		// Translucent lane cover row with quick 50%/100% toggle
		final Table lcRow = rowTable();
		final Label lcLabel = new Label("上挡板不透明度", theme.secondary);
		lcLabel.setEllipsis(true);
		lcRow.add(lcLabel).growX().left().minWidth(0f).spaceRight(4f);
		lcRow.add(button("-", theme.quiet, () -> { controller.stepLaneCoverAlpha(-1); })).size(27f, 26f);
		final Label lcVal = new Label(pct(v.getLaneCoverAlpha()), theme.secondary);
		lcVal.setAlignment(Align.center);
		lcRow.add(lcVal).width(46f);
		lcRow.add(button("+", theme.quiet, () -> { controller.stepLaneCoverAlpha(1); })).size(24f, 24f);
		lcRow.add(button(v.getLaneCoverAlpha() > 0.75f ? "50%" : "100%", theme.quiet, () -> {
			controller.toggleTranslucentLaneCover();
		})).size(44f, 24f).padLeft(4f);
		group.add(lcRow).growX().row();

		addToggleRow(group, "NO BLINK（关闭判定闪烁）", v.isNoBlink(), () -> {
			controller.toggleNoBlink();
		});
		addToggleRow(group, "PGREAT FIX（固定 PGREAT）", v.isPgreatFix(), () -> {
			controller.togglePgreatFix();
		});

		group.add(button("恢复画面默认值", theme.quiet, () -> {
			controller.resetVisualDefaults();
		})).height(26f).padTop(4f).row();
		body.add(group).growX().row();
	}

	private void buildPlayTuningBody(Table body) {
		final Table judgeGroup = sectionTable();
		judgeGroup.add(new Label("判定偏移与校准", theme.accent)).left().row();

		final int jt = controller.getJudgeTimingMs();
		final String jtText = (jt > 0 ? "+" : "") + jt + " ms";
		final Table jtRow = rowTable();
		jtRow.add(new Label("判定偏移", theme.secondary)).growX().left();
		jtRow.add(button("-5", theme.quiet, () -> { controller.stepJudgeTiming(-5); })).size(32f, 24f);
		jtRow.add(button("-1", theme.quiet, () -> { controller.stepJudgeTiming(-1); })).size(28f, 24f);
		final Label jtVal = new Label(jtText, theme.accent);
		jtVal.setAlignment(Align.center);
		jtRow.add(jtVal).width(66f);
		jtRow.add(button("+1", theme.quiet, () -> { controller.stepJudgeTiming(1); })).size(28f, 24f);
		jtRow.add(button("+5", theme.quiet, () -> { controller.stepJudgeTiming(5); })).size(32f, 24f);
		judgeGroup.add(jtRow).growX().row();

		addToggleRow(judgeGroup, "自动判定校准开关", controller.isAutoJudgeTimingEnabled(), () -> {
			controller.toggleAutoJudgeTiming();
		});

		final Table algoRow = rowTable();
		algoRow.add(new Label("校准算法", theme.secondary)).growX().left();
		algoRow.add(button("<", theme.quiet, () -> { controller.cycleAutoJudgeCalibrationMode(-1); })).size(24f, 24f);
		final Label algoVal = new Label(controller.getAutoJudgeCalibrationModeLabel(), theme.secondary);
		algoVal.setAlignment(Align.center);
		algoVal.setEllipsis(true);
		algoRow.add(algoVal).width(138f);
		algoRow.add(button(">", theme.quiet, () -> { controller.cycleAutoJudgeCalibrationMode(1); })).size(24f, 24f);
		judgeGroup.add(algoRow).growX().row();

		final HotkeyMenuController.CalibratorStatus cal = controller.getCalibratorStatus();
		final Table calRow = rowTable();
		final Label calLabel = new Label(cal.summary(), cal.available() ? theme.accent : theme.faint);
		calLabel.setWrap(true);
		calRow.add(calLabel).growX().left().spaceRight(6f);
		final TextButton resetCal = button("重置", theme.quiet, () -> {
			controller.resetAutoJudgeCalibrator();
		});
		resetCal.setDisabled(!cal.available());
		calRow.add(resetCal).size(48f, 24f);
		judgeGroup.add(calRow).growX().row();
		body.add(judgeGroup).growX().row();

		final Table coverGroup = sectionTable();
		coverGroup.add(new Label("挡板高度", theme.accent)).left().row();
		addCoverRow(coverGroup, "SUDDEN+", controller.isLaneCoverEnabled(), controller.getLaneCover(),
				() -> { controller.toggleLaneCover(); },
				() -> { controller.stepLaneCover(-1); },
				() -> { controller.stepLaneCover(1); });
		addCoverRow(coverGroup, "LIFT", controller.isLiftEnabled(), controller.getLift(),
				() -> { controller.toggleLift(); },
				() -> { controller.stepLift(-1); },
				() -> { controller.stepLift(1); });
		addCoverRow(coverGroup, "HIDDEN", controller.isHiddenEnabled(), controller.getHidden(),
				() -> { controller.toggleHidden(); },
				() -> { controller.stepHidden(-1); },
				() -> { controller.stepHidden(1); });
		body.add(coverGroup).growX().row();
	}

	private void buildHotkeysBody(Table body) {
		final Table group = sectionTable();
		group.add(new Label("数字键绑定", theme.accent)).left().row();
		addToggleRow(group, "启用游玩数字热键", controller.isPlayHotkeysEnabled(), () -> {
			controller.togglePlayHotkeysEnabled();
		});

		for (HotkeyMenuController.HotkeySlotRow row : controller.getHotkeySlotRows()) {
			final int digit = row.digit();
			final Table line = rowTable();
			final Label keyLbl = new Label(row.keyLabel(), theme.secondary);
			line.add(keyLbl).width(68f).left();
			line.add(button("<", theme.quiet, () -> { controller.stepHotkeyAction(digit, -1); })).size(24f, 24f);
			final Label actLbl = new Label(row.actionLabel(), row.hasConflict() ? theme.hint : theme.secondary);
			actLbl.setAlignment(Align.center);
			actLbl.setEllipsis(true);
			line.add(actLbl).growX().minWidth(0f);
			line.add(button(">", theme.quiet, () -> { controller.stepHotkeyAction(digit, 1); })).size(24f, 24f);
			if (row.hasConflict()) {
				line.row();
				final Label badge = new Label("[!] " + row.conflictBadge() + "（游玩按键/倍速优先）", theme.hint);
				badge.setWrap(true);
				line.add(badge).colspan(4).growX().left().padTop(2f);
			}
			group.add(line).growX().row();
		}

		group.add(button("恢复默认热键映射", theme.quiet, () -> {
			controller.resetHotkeysToDefaults();
		})).height(26f).padTop(4f).row();
		body.add(group).growX().row();
	}

	private Table sectionTable() {
		final Table t = new Table();
		t.setBackground(theme.section);
		t.pad(7f);
		t.defaults().growX().spaceBottom(4f);
		return t;
	}

	private Table rowTable() {
		final Table t = new Table();
		t.setBackground(theme.panel);
		t.pad(4f, 6f, 4f, 6f);
		t.defaults().space(3f);
		return t;
	}

	private void addSteppedRow(Table parent, String label, String valueText, Runnable dec, Runnable inc) {
		final Table row = rowTable();
		final Label lbl = new Label(label, theme.secondary);
		lbl.setEllipsis(true);
		final Label val = new Label(valueText, theme.secondary);
		val.setAlignment(Align.center);
		row.add(lbl).growX().left().minWidth(0f).spaceRight(4f);
		row.add(button("-", theme.quiet, dec)).size(24f, 24f);
		row.add(val).width(75f);
		row.add(button("+", theme.quiet, inc)).size(24f, 24f);
		parent.add(row).growX().row();
	}

	private void addToggleRow(Table parent, String label, boolean on, Runnable toggle) {
		final Table row = rowTable();
		final Label lbl = new Label(label, theme.secondary);
		lbl.setEllipsis(true);
		row.add(lbl).growX().left().minWidth(0f).spaceRight(6f);
		row.add(button(on ? "开" : "关", on ? theme.focusAction : theme.quiet, toggle)).size(54f, 24f);
		parent.add(row).growX().row();
	}

	private void addCoverRow(Table parent, String name, boolean enabled, float value,
			Runnable toggle, Runnable dec, Runnable inc) {
		final Table row = rowTable();
		row.add(new Label(name, theme.secondary)).width(78f).left();
		row.add(button(enabled ? "开" : "关", enabled ? theme.focusAction : theme.quiet, toggle)).size(42f, 24f);
		row.add().growX();
		row.add(button("-", theme.quiet, dec)).size(24f, 24f);
		final Label val = new Label(String.format(Locale.ROOT, "%.1f%%", value * 100f), theme.secondary);
		val.setAlignment(Align.center);
		row.add(val).width(56f);
		row.add(button("+", theme.quiet, inc)).size(24f, 24f);
		parent.add(row).growX().row();
	}

	private static String pct(float v) {
		return Math.round(v * 100f) + "%";
	}

	private static TextButton button(String text, TextButton.TextButtonStyle style, Runnable action) {
		final TextButton btn = new TextButton(text, style);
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

	@Override public void dispose() {
		if (disposed) return;
		disposed = true;
		stage.dispose();
		if (ownsTheme) theme.dispose();
	}
}
