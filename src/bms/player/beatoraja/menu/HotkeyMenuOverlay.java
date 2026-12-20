package bms.player.beatoraja.menu;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator;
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
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.viewport.ScreenViewport;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.skin.CoreVisualSettings;
import bms.player.beatoraja.skin.SystemFontFactory;

/**
 * Compact, draggable, non-blocking LibGDX Scene2D floating overlay for the Hotkey Menu
 * ({@code 快捷键菜单}).
 *
 * <p>Kept self-contained and cleanly decoupled from {@code InGameMenuOverlay} so it never blocks
 * the playfield and can be independently themed.
 */
public final class HotkeyMenuOverlay implements Disposable {

	private static final Color COLOR_BORDER = Color.valueOf("26364cff");
	private static final Color COLOR_BG = Color.valueOf("101722f2");
	private static final Color COLOR_TITLE_BG = Color.valueOf("141c27f7");
	private static final Color COLOR_SECTION_BG = Color.valueOf("1b2534f0");
	private static final Color COLOR_ROW_BG = Color.valueOf("1d293ae6");

	private final MainController main;
	private final HotkeyMenuController controller;
	private final Stage stage;
	private final BitmapFont font;
	private final Texture pixel;
	private final TextureRegionDrawable whiteDrawable;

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
	private HotkeyMenuController.Tab lastBuiltTab;
	private MenuI18n.UiLanguage lastBuiltLanguage;
	private int lastViewportWidth;
	private int lastViewportHeight;
	private boolean disposed;
	private final GlyphLayout hintLayout = new GlyphLayout();
	private final Matrix4 hintProjection = new Matrix4();
	private BitmapFont hintFont;
	private int hintFontSize;

	/** Retain the Wave 3 constructor for callers without coupling the two panels' styles. */
	public HotkeyMenuOverlay(MainController main, HotkeyMenuController controller, InGameMenuOverlay menu) {
		this(main, controller);
	}

	public HotkeyMenuOverlay(MainController main, HotkeyMenuController controller) {
		this.main = Objects.requireNonNull(main, "main");
		this.controller = Objects.requireNonNull(controller, "controller");
		this.stage = new Stage(new ScreenViewport());

		final Config config = main.getConfig();
		this.font = createMenuFont(config != null ? config.getSystemfontpath() : null, 15);
		updateHintFont();

		final Pixmap pixmap = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
		try {
			pixmap.setColor(Color.WHITE);
			pixmap.fill();
			this.pixel = new Texture(pixmap);
		} finally {
			pixmap.dispose();
		}
		this.whiteDrawable = new TextureRegionDrawable(new TextureRegion(pixel));

		this.titleStyle = new Label.LabelStyle(font, Color.valueOf("f1f5f9"));
		this.bodyStyle = new Label.LabelStyle(font, Color.valueOf("f1f5f9"));
		this.mutedStyle = new Label.LabelStyle(font, Color.valueOf("72859e"));
		this.accentStyle = new Label.LabelStyle(font, Color.valueOf("38bdf8"));
		this.successStyle = new Label.LabelStyle(font, Color.valueOf("38bdf8"));
		this.warnStyle = new Label.LabelStyle(font, Color.valueOf("facc15"));
		this.errorStyle = new Label.LabelStyle(font, Color.valueOf("f87171"));

		this.buttonStyle = makeButtonStyle("243246", "2f415b", "1a2434", "182230", Color.valueOf("f1f5f9"), Color.valueOf("64748b"));
		this.primaryButtonStyle = makeButtonStyle("38bdf8", "56c8fa", "0ea5e9", "182230", Color.valueOf("0b1220"), Color.valueOf("64748b"));
		this.compactButtonStyle = makeButtonStyle("1f2c3f", "2f415b", "182230", "182230", Color.valueOf("a8b9ce"), Color.valueOf("64748b"));

		final Drawable track = whiteDrawable.tint(Color.valueOf("141c27"));
		final Drawable knob = whiteDrawable.tint(Color.valueOf("3b516e"));
		track.setMinWidth(7f);
		knob.setMinWidth(7f);
		knob.setMinHeight(20f);
		this.scrollStyle = new ScrollPane.ScrollPaneStyle(null, null, null, track, knob);

		this.root = new Table();
		this.root.setFillParent(false);
		this.root.setBackground(whiteDrawable.tint(COLOR_BORDER));
		this.root.pad(1f);

		this.contentFrame = new Table();
		this.contentFrame.setBackground(whiteDrawable.tint(COLOR_BG));
		this.contentFrame.top().left();
		this.root.add(contentFrame).grow();

		this.root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		this.root.setPosition(controller.getPanelX(), controller.getPanelY());
		this.stage.addActor(root);
	}

	public Stage stage() {
		return stage;
	}

	public void resize(int width, int height) {
		if (disposed || width <= 0 || height <= 0) {
			return;
		}
		updateHintFont();
		lastViewportWidth = width;
		lastViewportHeight = height;
		stage.getViewport().update(width, height, true);
		clampToViewport(width, height);
		controller.markDirty();
	}

	/** Rasterize at the framebuffer's pixel size, independently of the settings panel. */
	private void updateHintFont() {
		if (Gdx.graphics == null) return;
		int width = Gdx.graphics.getBackBufferWidth(), height = Gdx.graphics.getBackBufferHeight();
		int size = Math.round(17f * InGameMenuOverlay.displayScale(width, height));
		if (hintFont != null && size == hintFontSize) return;
		Config config = main.getConfig();
		BitmapFont next = createMenuFont(config != null ? config.getSystemfontpath() : null, size);
		if (hintFont != null) hintFont.dispose();
		hintFont = next;
		hintFontSize = size;
	}

	/** Plain text only. The play skin stays visible between and around the glyphs. */
	public void drawHint(long now) {
		if (disposed || Gdx.graphics == null) return;
		String text = controller.hintAt(now);
		if (text == null) return;
		int width = Gdx.graphics.getBackBufferWidth(), height = Gdx.graphics.getBackBufferHeight();
		if (width < 96 || height < 64) return;
		if (hintFont == null) updateHintFont();
		var batch = stage.getBatch();
		hintLayout.setText(hintFont, text, 0, text.length(), Color.WHITE, width - 32, Align.left, false, "…");
		float x = Math.round((width - hintLayout.width) / 2f);
		batch.setProjectionMatrix(hintProjection.setToOrtho2D(0, 0, width, height));
		batch.begin();
		try {
			hintFont.draw(batch, hintLayout, x, height - hintFontSize);
		} finally {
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
			lastViewportWidth = w;
			lastViewportHeight = h;
			stage.getViewport().update(w, h, true);
			clampToViewport(w, h);
			controller.markDirty();
		}
		final HotkeyMenuController.Tab tab = controller.getActiveTab();
		final MenuI18n.UiLanguage lang = MenuI18n.getActive();
		if (controller.consumeDirty() || tab != lastBuiltTab || lang != lastBuiltLanguage) {
			rebuild();
		}
		stage.getViewport().apply();
		stage.act(Math.min(Gdx.graphics.getDeltaTime(), 1f / 30f));
		stage.draw();
	}

	private void clampToViewport(float viewportWidth, float viewportHeight) {
		final float targetW = Math.min(HotkeyMenuController.DEFAULT_PANEL_WIDTH, Math.max(300f, viewportWidth - 20f));
		final float targetH = Math.min(HotkeyMenuController.DEFAULT_PANEL_HEIGHT, Math.max(260f, viewportHeight - 20f));
		controller.setPanelSize(targetW, targetH);
		controller.clampToViewport(viewportWidth, viewportHeight);
		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		root.setPosition(controller.getPanelX(), controller.getPanelY());
	}

	private void rebuild() {
		final HotkeyMenuController.Tab tab = controller.getActiveTab();
		final float savedScrollY = (activeScrollPane != null && tab == lastBuiltTab) ? activeScrollPane.getScrollY() : 0f;
		lastBuiltTab = tab;
		lastBuiltLanguage = MenuI18n.getActive();

		contentFrame.clearChildren();
		contentFrame.defaults().growX().spaceBottom(5f);

		// 1. Draggable title bar
		final Table titleBar = new Table();
		titleBar.setBackground(whiteDrawable.tint(COLOR_TITLE_BG));
		titleBar.pad(6f, 8f, 6f, 6f);
		titleBar.setTouchable(Touchable.enabled);

		final Label titleLabel = new Label(MenuI18n.t("hotkey.ui.title"), titleStyle);
		titleLabel.setEllipsis(true);
		final Label modeLabel = new Label("[" + controller.getActiveMode().name() + "]", accentStyle);
		final TextButton closeButton = button("×", compactButtonStyle, controller::closeMenu);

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

		// 2. Tab bar
		final Table tabs = new Table();
		tabs.pad(0f, 8f, 0f, 8f);
		tabs.defaults().height(26f).spaceRight(4f).growX();
		for (HotkeyMenuController.Tab t : HotkeyMenuController.Tab.values()) {
			tabs.add(button(t.label(), t == tab ? primaryButtonStyle : buttonStyle, () -> {
				controller.setActiveTab(t);
				rebuild();
			}));
		}
		contentFrame.add(tabs).growX().row();

		// 3. Scrollable content body
		final Table body = new Table();
		body.top().left().pad(4f, 8f, 4f, 8f);
		body.defaults().growX().spaceBottom(5f);

		switch (tab) {
			case VISUAL -> buildVisualBody(body);
			case PLAY_TUNING -> buildPlayTuningBody(body);
			case HOTKEYS -> buildHotkeysBody(body);
		}

		final ScrollPane scroll = new ScrollPane(body, scrollStyle);
		scroll.setScrollingDisabled(true, false);
		scroll.setFadeScrollBars(false);
		scroll.setOverscroll(false, false);
		contentFrame.add(scroll).grow().minHeight(100f).row();
		activeScrollPane = scroll;

		// 4. Footer status + close hint
		final Table footer = new Table();
		footer.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
		footer.pad(6f, 8f, 6f, 8f);
		final String status = controller.getStatusMessage();
		if (status != null && !status.isEmpty()) {
			final Label statusLabel = new Label(status, controller.isStatusError() ? errorStyle : successStyle);
			statusLabel.setWrap(true);
			footer.add(statusLabel).growX().left().spaceBottom(3f).row();
		}
		final Label hint = new Label(MenuI18n.t("hotkey.ui.footerHint"), mutedStyle);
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

	private void buildVisualBody(Table body) {
		final CoreVisualSettings v = controller.getCoreVisualSettings();

		final Table group = sectionTable();
		group.add(new Label(MenuI18n.t("hotkey.ui.visualGroup"), accentStyle)).left().row();

		addSteppedRow(group, MenuI18n.t("hotkey.ui.bombAlpha"), pct(v.getBombAlpha()),
				() -> { controller.stepBombAlpha(-1); rebuild(); },
				() -> { controller.stepBombAlpha(1); rebuild(); });
		addSteppedRow(group, MenuI18n.t("hotkey.ui.bombScale"), pct(v.getBombScale()),
				() -> { controller.stepBombScale(-1); rebuild(); },
				() -> { controller.stepBombScale(1); rebuild(); });
		addSteppedRow(group, MenuI18n.t("hotkey.ui.holdAlpha"), pct(v.getHoldAlpha()),
				() -> { controller.stepHoldAlpha(-1); rebuild(); },
				() -> { controller.stepHoldAlpha(1); rebuild(); });
		addSteppedRow(group, MenuI18n.t("hotkey.ui.holdScale"), pct(v.getHoldScale()),
				() -> { controller.stepHoldScale(-1); rebuild(); },
				() -> { controller.stepHoldScale(1); rebuild(); });

		// Translucent lane cover row with quick 50%/100% toggle
		final Table lcRow = rowTable();
		final Label lcLabel = new Label(MenuI18n.t("hotkey.ui.laneCover"), bodyStyle);
		lcLabel.setEllipsis(true);
		lcRow.add(lcLabel).growX().left().minWidth(0f).spaceRight(4f);
		lcRow.add(button("-", compactButtonStyle, () -> { controller.stepLaneCoverAlpha(-1); rebuild(); })).size(24f, 24f);
		final Label lcVal = new Label(pct(v.getLaneCoverAlpha()), bodyStyle);
		lcVal.setAlignment(Align.center);
		lcRow.add(lcVal).width(46f);
		lcRow.add(button("+", compactButtonStyle, () -> { controller.stepLaneCoverAlpha(1); rebuild(); })).size(24f, 24f);
		lcRow.add(button(v.getLaneCoverAlpha() > 0.75f ? "50%" : "100%", buttonStyle, () -> {
			controller.toggleTranslucentLaneCover();
			rebuild();
		})).size(44f, 24f).padLeft(4f);
		group.add(lcRow).growX().row();

		addToggleRow(group, MenuI18n.t("hotkey.ui.noBlink"), v.isNoBlink(), () -> {
			controller.toggleNoBlink();
			rebuild();
		});
		addToggleRow(group, MenuI18n.t("hotkey.ui.pgreatFix"), v.isPgreatFix(), () -> {
			controller.togglePgreatFix();
			rebuild();
		});

		group.add(button(MenuI18n.t("hotkey.ui.resetVisual"), buttonStyle, () -> {
			controller.resetVisualDefaults();
			rebuild();
		})).height(26f).padTop(4f).row();
		addVisualTuning(group, v);
		body.add(group).growX().row();
	}

	private void addVisualTuning(Table group, CoreVisualSettings settings) {
		for (var tune : CoreVisualSettings.Tune.values()) {
			addSteppedRow(group, MenuI18n.t("hotkey.tune." + tune.name()), tune.format(settings.get(tune)),
					() -> { controller.stepVisual(tune, -1); rebuild(); },
					() -> { controller.stepVisual(tune, 1); rebuild(); });
		}
	}

	private void buildPlayTuningBody(Table body) {
		final Table judgeGroup = sectionTable();
		judgeGroup.add(new Label(MenuI18n.t("hotkey.ui.judgeGroup"), accentStyle)).left().row();

		final int jt = controller.getJudgeTimingMs();
		final String jtText = (jt > 0 ? "+" : "") + jt + " ms";
		final Table jtRow = rowTable();
		jtRow.add(new Label(MenuI18n.t("hotkey.ui.judgeOffset"), bodyStyle)).growX().left();
		jtRow.add(button("-5", compactButtonStyle, () -> { controller.stepJudgeTiming(-5); rebuild(); })).size(32f, 24f);
		jtRow.add(button("-1", compactButtonStyle, () -> { controller.stepJudgeTiming(-1); rebuild(); })).size(28f, 24f);
		final Label jtVal = new Label(jtText, accentStyle);
		jtVal.setAlignment(Align.center);
		jtRow.add(jtVal).width(66f);
		jtRow.add(button("+1", compactButtonStyle, () -> { controller.stepJudgeTiming(1); rebuild(); })).size(28f, 24f);
		jtRow.add(button("+5", compactButtonStyle, () -> { controller.stepJudgeTiming(5); rebuild(); })).size(32f, 24f);
		judgeGroup.add(jtRow).growX().row();

		addToggleRow(judgeGroup, MenuI18n.t("hotkey.ui.autoJudge"), controller.isAutoJudgeTimingEnabled(), () -> {
			controller.toggleAutoJudgeTiming();
			rebuild();
		});

		final Table algoRow = rowTable();
		algoRow.add(new Label(MenuI18n.t("hotkey.ui.calAlgo"), bodyStyle)).growX().left();
		algoRow.add(button("<", compactButtonStyle, () -> { controller.cycleAutoJudgeCalibrationMode(-1); rebuild(); })).size(24f, 24f);
		final Label algoVal = new Label(controller.getAutoJudgeCalibrationModeLabel(), bodyStyle);
		algoVal.setAlignment(Align.center);
		algoVal.setEllipsis(true);
		algoRow.add(algoVal).width(138f);
		algoRow.add(button(">", compactButtonStyle, () -> { controller.cycleAutoJudgeCalibrationMode(1); rebuild(); })).size(24f, 24f);
		judgeGroup.add(algoRow).growX().row();

		final HotkeyMenuController.CalibratorStatus cal = controller.getCalibratorStatus();
		final Table calRow = rowTable();
		final Label calLabel = new Label(cal.summary(), cal.available() ? accentStyle : mutedStyle);
		calLabel.setWrap(true);
		calRow.add(calLabel).growX().left().spaceRight(6f);
		final TextButton resetCal = button(MenuI18n.t("hotkey.ui.reset"), compactButtonStyle, () -> {
			controller.resetAutoJudgeCalibrator();
			rebuild();
		});
		resetCal.setDisabled(!cal.available());
		calRow.add(resetCal).size(52f, 24f);
		judgeGroup.add(calRow).growX().row();
		body.add(judgeGroup).growX().row();

		final Table coverGroup = sectionTable();
		coverGroup.add(new Label(MenuI18n.t("hotkey.ui.coverGroup"), accentStyle)).left().row();
		addCoverRow(coverGroup, "SUDDEN+", controller.isLaneCoverEnabled(), controller.getLaneCover(),
				() -> { controller.toggleLaneCover(); rebuild(); },
				() -> { controller.stepLaneCover(-1); rebuild(); },
				() -> { controller.stepLaneCover(1); rebuild(); });
		addCoverRow(coverGroup, "LIFT", controller.isLiftEnabled(), controller.getLift(),
				() -> { controller.toggleLift(); rebuild(); },
				() -> { controller.stepLift(-1); rebuild(); },
				() -> { controller.stepLift(1); rebuild(); });
		addCoverRow(coverGroup, "HIDDEN", controller.isHiddenEnabled(), controller.getHidden(),
				() -> { controller.toggleHidden(); rebuild(); },
				() -> { controller.stepHidden(-1); rebuild(); },
				() -> { controller.stepHidden(1); rebuild(); });
		body.add(coverGroup).growX().row();
	}

	private void buildHotkeysBody(Table body) {
		final Table group = sectionTable();
		group.add(new Label(MenuI18n.t("hotkey.ui.hotkeysGroup"), accentStyle)).left().row();
		addToggleRow(group, MenuI18n.t("hotkey.ui.enableHotkeys"), controller.isPlayHotkeysEnabled(), () -> {
			controller.togglePlayHotkeysEnabled();
			rebuild();
		});

		for (HotkeyMenuController.HotkeySlotRow row : controller.getHotkeySlotRows()) {
			final int digit = row.digit();
			final Table line = rowTable();
			final Label keyLbl = new Label(row.keyLabel(), bodyStyle);
			line.add(keyLbl).width(78f).left();
			line.add(button("<", compactButtonStyle, () -> { controller.stepHotkeyAction(digit, -1); rebuild(); })).size(24f, 24f);
			final Label actLbl = new Label(row.actionLabel(), row.hasConflict() ? warnStyle : bodyStyle);
			actLbl.setAlignment(Align.center);
			actLbl.setEllipsis(true);
			line.add(actLbl).growX().minWidth(0f);
			line.add(button(">", compactButtonStyle, () -> { controller.stepHotkeyAction(digit, 1); rebuild(); })).size(24f, 24f);
			if (row.hasConflict()) {
				line.row();
				final Label badge = new Label(MenuI18n.tf("hotkey.ui.conflictNote", row.conflictBadge()), warnStyle);
				badge.setWrap(true);
				line.add(badge).colspan(4).growX().left().padTop(2f);
			}
			group.add(line).growX().row();
		}

		group.add(button(MenuI18n.t("hotkey.ui.resetHotkeys"), buttonStyle, () -> {
			controller.resetHotkeysToDefaults();
			rebuild();
		})).height(26f).padTop(4f).row();
		body.add(group).growX().row();
	}

	private Table sectionTable() {
		final Table t = new Table();
		t.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
		t.pad(7f);
		t.defaults().growX().spaceBottom(4f);
		return t;
	}

	private Table rowTable() {
		final Table t = new Table();
		t.setBackground(whiteDrawable.tint(COLOR_ROW_BG));
		t.pad(4f, 6f, 4f, 6f);
		t.defaults().space(3f);
		return t;
	}

	private void addSteppedRow(Table parent, String label, String valueText, Runnable dec, Runnable inc) {
		final Table row = rowTable();
		final Label lbl = new Label(label, bodyStyle);
		lbl.setEllipsis(true);
		final Label val = new Label(valueText, bodyStyle);
		val.setAlignment(Align.center);
		row.add(lbl).growX().left().minWidth(0f).spaceRight(4f);
		row.add(button("-", compactButtonStyle, dec)).size(24f, 24f);
		row.add(val).width(52f);
		row.add(button("+", compactButtonStyle, inc)).size(24f, 24f);
		parent.add(row).growX().row();
	}

	private void addToggleRow(Table parent, String label, boolean on, Runnable toggle) {
		final Table row = rowTable();
		final Label lbl = new Label(label, bodyStyle);
		lbl.setEllipsis(true);
		row.add(lbl).growX().left().minWidth(0f).spaceRight(6f);
		row.add(button(MenuI18n.t(on ? "common.on" : "common.off"), on ? primaryButtonStyle : compactButtonStyle, toggle)).size(54f, 24f);
		parent.add(row).growX().row();
	}

	private void addCoverRow(Table parent, String name, boolean enabled, float value,
			Runnable toggle, Runnable dec, Runnable inc) {
		final Table row = rowTable();
		row.add(new Label(name, bodyStyle)).width(78f).left();
		row.add(button(MenuI18n.t(enabled ? "common.on" : "common.off"), enabled ? primaryButtonStyle : compactButtonStyle, toggle)).size(46f, 24f);
		row.add().growX();
		row.add(button("-", compactButtonStyle, dec)).size(24f, 24f);
		final Label val = new Label(String.format(Locale.ROOT, "%.1f%%", value * 100f), bodyStyle);
		val.setAlignment(Align.center);
		row.add(val).width(56f);
		row.add(button("+", compactButtonStyle, inc)).size(24f, 24f);
		parent.add(row).growX().row();
	}

	private static String pct(float v) {
		return Math.round(v * 100f) + "%";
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

	private static String[] discoverSystemCjkFallbackFonts() {
		final List<String> candidates = new ArrayList<>();
		final String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		if (os.contains("win")) {
			final String winDir = System.getenv("WINDIR");
			final Path fontsDir = Path.of(winDir != null && !winDir.isBlank() ? winDir : "C:\\Windows", "Fonts");
			for (String name : new String[] {
					"msyh.ttc", "msyh.ttf", "Deng.ttf", "simhei.ttf", "simsun.ttc",
					"YuGothM.ttc", "meiryo.ttc", "malgun.ttf", "NotoSansSC-VF.ttf" }) {
				addReadableFont(candidates, fontsDir.resolve(name));
			}
		} else if (os.contains("mac")) {
			for (String p : new String[] {
					"/System/Library/Fonts/PingFang.ttc",
					"/System/Library/Fonts/Hiragino Sans GB.ttc",
					"/System/Library/Fonts/STHeiti Medium.ttc",
					"/Library/Fonts/Arial Unicode.ttf" }) {
				addReadableFont(candidates, Path.of(p));
			}
		} else {
			for (String p : new String[] {
					"/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
					"/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
					"/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
					"/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc" }) {
				addReadableFont(candidates, Path.of(p));
			}
		}
		return candidates.toArray(String[]::new);
	}

	private static void addReadableFont(List<String> out, Path path) {
		try {
			if (Files.isRegularFile(path) && Files.isReadable(path)) {
				out.add(path.toAbsolutePath().toString());
			}
		} catch (SecurityException ignored) {
		}
	}

	private static BitmapFont createMenuFont(String fontPath, int size) {
		final String[] cjkFallbacks = discoverSystemCjkFallbackFonts();
		if (fontPath != null && !fontPath.isBlank() && Gdx.files != null) {
			try {
				final FreeTypeFontGenerator.FreeTypeFontParameter param = new FreeTypeFontGenerator.FreeTypeFontParameter();
				param.size = size;
				param.incremental = true;
				final BitmapFont generated = SystemFontFactory.createFont(Gdx.files.internal(fontPath), param, cjkFallbacks);
				if (generated != null) {
					return generated;
				}
			} catch (RuntimeException e) {
				java.util.logging.Logger.getGlobal().warning("Hotkey menu font unavailable: " + fontPath + " (" + e.getMessage() + ")");
			}
		}
		if (cjkFallbacks.length > 0 && Gdx.files != null) {
			try {
				final FreeTypeFontGenerator.FreeTypeFontParameter param = new FreeTypeFontGenerator.FreeTypeFontParameter();
				param.size = size;
				param.incremental = true;
				final BitmapFont generated = SystemFontFactory.createFont(Gdx.files.absolute(cjkFallbacks[0]), param, cjkFallbacks);
				if (generated != null) {
					return generated;
				}
			} catch (RuntimeException e) {
				java.util.logging.Logger.getGlobal().warning("Fallback CJK hotkey menu font unavailable: " + e.getMessage());
			}
		}
		return new BitmapFont();
	}

	@Override
	public void dispose() {
		if (disposed) {
			return;
		}
		disposed = true;
		stage.dispose();
		if (hintFont != null) hintFont.dispose();
		font.dispose();
		pixel.dispose();
	}
}
