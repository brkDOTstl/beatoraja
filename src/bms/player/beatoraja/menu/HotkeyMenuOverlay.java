package bms.player.beatoraja.menu;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.DoubleConsumer;
import java.util.function.Supplier;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator;
import com.badlogic.gdx.math.Matrix4;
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
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.viewport.ScreenViewport;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.skin.CoreVisualSettings;
import bms.player.beatoraja.skin.SystemFontFactory;

/**
 * Compact, draggable, non-blocking LibGDX Scene2D floating overlay for the Hotkey Menu
 * (Stitch E Crisp Day / F Schale Dusk).
 *
 * <p>Self-contained lifecycle with dual Light/Dark {@link MenuTheme} sharing a single procedural
 * atlas so it never blocks the playfield and tracks live theme/language switches automatically.
 */
public final class HotkeyMenuOverlay implements Disposable {

	private final MainController main;
	private final HotkeyMenuController controller;
	private final Stage stage;
	private MenuTheme darkTheme;
	private MenuTheme lightTheme;
	private MenuTheme theme;
	private float bakedRasterScale = 1f;

	private final Table root;
	private final Table contentFrame;
	private ScrollPane activeScrollPane;
	private HotkeyMenuController.Tab lastBuiltTab;
	private MenuI18n.UiLanguage lastBuiltLanguage;
	private boolean lastBuiltLightTheme;
	private int lastViewportWidth;
	private int lastViewportHeight;
	private int lastBackBufferWidth;
	private int lastBackBufferHeight;
	private boolean disposed;
	private final GlyphLayout hintLayout = new GlyphLayout();
	private final Matrix4 hintProjection = new Matrix4();
	private BitmapFont hintFont;
	private int hintFontSize;

	/** Retain the Wave 3 constructor for callers without coupling the two panels' lifecycles. */
	public HotkeyMenuOverlay(MainController main, HotkeyMenuController controller, InGameMenuOverlay menu) {
		this(main, controller);
	}

	public HotkeyMenuOverlay(MainController main, HotkeyMenuController controller) {
		this.main = Objects.requireNonNull(main, "main");
		this.controller = Objects.requireNonNull(controller, "controller");
		this.stage = new Stage(new ScreenViewport());

		updateHintFont();
		rebuildThemesForScale(currentRasterScale());
		this.lastBuiltLightTheme = isLightThemeActive();
		this.theme = lastBuiltLightTheme ? lightTheme : darkTheme;

		this.root = new Table();
		this.root.setFillParent(false);
		this.root.setBackground(theme.cardBg);

		this.contentFrame = new Table();
		this.contentFrame.top().left().pad(12f, 14f, 10f, 14f);
		this.root.add(contentFrame).grow();

		this.root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		this.root.setPosition(controller.getPanelX(), controller.getPanelY());
		this.stage.addActor(root);
	}

	private static float currentRasterScale() {
		if (Gdx.graphics == null || Gdx.graphics.getWidth() <= 0 || Gdx.graphics.getHeight() <= 0) {
			return 1f;
		}
		final int lw = Gdx.graphics.getWidth();
		final int lh = Gdx.graphics.getHeight();
		final int bw = Gdx.graphics.getBackBufferWidth();
		final int bh = Gdx.graphics.getBackBufferHeight();
		if (bw <= 0 || bh <= 0) {
			return 1f;
		}
		final float density = Math.max(1f, Math.min(4f, Math.max((float) bw / lw, (float) bh / lh)));
		return Math.max(1f, Math.min(3.5f, density));
	}

	private void rebuildThemesForScale(float rasterScale) {
		final Config config = main.getConfig();
		final String fontPath = config != null ? config.getSystemfontpath() : null;
		final BitmapFont body = createMenuFont(fontPath, 14, rasterScale);
		final BitmapFont title = createMenuFont(fontPath, 16, rasterScale);
		final BitmapFont small = createMenuFont(fontPath, 12, rasterScale);
		final MenuTheme nextDark = new MenuTheme(body, title, small, MenuTheme.PaletteMode.DARK, rasterScale);
		final MenuTheme nextLight = MenuTheme.withSharedAtlas(nextDark, MenuTheme.PaletteMode.LIGHT);
		if (this.darkTheme != null) {
			this.darkTheme.dispose();
		}
		this.darkTheme = nextDark;
		this.lightTheme = nextLight;
		this.bakedRasterScale = rasterScale;
		this.theme = isLightThemeActive() ? lightTheme : darkTheme;
	}

	private boolean ensureThemeForCurrentDensity() {
		if (Gdx.graphics == null) {
			return false;
		}
		final float nextScale = currentRasterScale();
		if (Math.abs(nextScale - bakedRasterScale) <= 0.04f) {
			return false;
		}
		MenuWidgets.cancelAllNumericEdits();
		onNumericEditStateChanged(false);
		contentFrame.clearChildren();
		rebuildThemesForScale(nextScale);
		root.setBackground(theme.cardBg);
		controller.markDirty();
		return true;
	}

	private void onNumericEditStateChanged(boolean editing) {
		final InGameMenuState state = main.getInGameMenuState();
		if (state != null) {
			state.setTextInputActive(editing || MenuWidgets.isAnyNumericEditing());
		}
	}

	private boolean isLightThemeActive() {
		final PlayerConfig pc = main.getPlayerConfig();
		return pc != null && pc.isLightMenuTheme();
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
		if (Gdx.graphics != null) {
			lastBackBufferWidth = Gdx.graphics.getBackBufferWidth();
			lastBackBufferHeight = Gdx.graphics.getBackBufferHeight();
		}
		ensureThemeForCurrentDensity();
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
		final int bw = Gdx.graphics.getBackBufferWidth();
		final int bh = Gdx.graphics.getBackBufferHeight();
		if (w <= 0 || h <= 0) {
			return;
		}
		if (w != lastViewportWidth || h != lastViewportHeight || bw != lastBackBufferWidth || bh != lastBackBufferHeight) {
			lastViewportWidth = w;
			lastViewportHeight = h;
			lastBackBufferWidth = bw;
			lastBackBufferHeight = bh;
			ensureThemeForCurrentDensity();
			stage.getViewport().update(w, h, true);
			clampToViewport(w, h);
			controller.markDirty();
		}
		if (!MenuWidgets.isAnyNumericEditing()) {
			final HotkeyMenuController.Tab tab = controller.getActiveTab();
			final MenuI18n.UiLanguage lang = MenuI18n.getActive();
			final boolean isLight = isLightThemeActive();
			if (controller.consumeDirty() || tab != lastBuiltTab || lang != lastBuiltLanguage || isLight != lastBuiltLightTheme) {
				rebuild();
			}
		}
		stage.getViewport().apply();
		stage.act(Math.min(Gdx.graphics.getDeltaTime(), 1f / 30f));
		stage.draw();
	}

	private void clampToViewport(float viewportWidth, float viewportHeight) {
		final float targetW = Math.min(HotkeyMenuController.DEFAULT_PANEL_WIDTH, Math.max(300f, viewportWidth - 20f));
		final float preferredPanelH = viewportHeight >= 600f ? 520f : HotkeyMenuController.DEFAULT_PANEL_HEIGHT;
		final float targetH = Math.min(preferredPanelH, Math.max(260f, viewportHeight - 20f));
		controller.setPanelSize(targetW, targetH);
		controller.clampToViewport(viewportWidth, viewportHeight);
		root.setSize(controller.getPanelWidth(), controller.getPanelHeight());
		root.setPosition(controller.getPanelX(), controller.getPanelY());
	}

	private void rebuild() {
		MenuWidgets.cancelAllNumericEdits();
		final HotkeyMenuController.Tab tab = controller.getActiveTab();
		final float savedScrollY = (activeScrollPane != null && tab == lastBuiltTab) ? activeScrollPane.getScrollY() : 0f;
		lastBuiltTab = tab;
		lastBuiltLanguage = MenuI18n.getActive();
		lastBuiltLightTheme = isLightThemeActive();
		theme = lastBuiltLightTheme ? lightTheme : darkTheme;

		root.setBackground(theme.cardBg);
		contentFrame.clearChildren();
		contentFrame.defaults().growX().spaceBottom(8f);

		// 1. Draggable Stitch E/F header (HOTKEY pill + title + mode badge + rounded close)
		final Table titleBar = new Table();
		titleBar.pad(0f, 0f, 4f, 0f);
		titleBar.setTouchable(Touchable.enabled);

		final Table leftTitle = new Table();
		leftTitle.left();
		leftTitle.setTouchable(Touchable.disabled);
		leftTitle.add(tagPill("HOTKEY", theme.tagKicker, theme.kicker)).spaceRight(8f);
		final Label titleLabel = new Label(MenuI18n.t("hotkey.ui.title"), theme.title);
		titleLabel.setEllipsis(true);
		leftTitle.add(titleLabel).growX().left().minWidth(0f);

		final Table modePill = tagPill(controller.getActiveMode().name(), theme.tagNeutral, theme.secondary);
		modePill.setTouchable(Touchable.disabled);
		final TextButton closeButton = button("×", theme.miniIconBtn, controller::closeMenu);

		titleBar.add(leftTitle).growX().left().minWidth(0f).spaceRight(6f);
		titleBar.add(modePill).right().spaceRight(6f);
		titleBar.add(closeButton).size(26f, 26f).right();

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

		// 2. Stitch pill tab bar (SegmentedBar with skewed active blue pill)
		final List<MenuWidgets.SegmentedBar.Option<HotkeyMenuController.Tab>> tabOptions = new ArrayList<>();
		for (HotkeyMenuController.Tab t : HotkeyMenuController.Tab.values()) {
			tabOptions.add(new MenuWidgets.SegmentedBar.Option<>(t, t.label(), null));
		}
		final MenuWidgets.SegmentedBar<HotkeyMenuController.Tab> tabBar = new MenuWidgets.SegmentedBar<>(
				theme, tabOptions, tab, 28f, nextTab -> {
					MenuWidgets.cancelAllNumericEdits();
					onNumericEditStateChanged(false);
					controller.setActiveTab(nextTab);
					rebuild();
				}, true);
		contentFrame.add(tabBar).growX().row();

		// 3. Scrollable hairline-divided body
		final Table body = new Table();
		body.top().left().pad(2f, 0f, 2f, 6f);
		body.defaults().growX().spaceBottom(8f);

		switch (tab) {
			case VISUAL -> buildVisualBody(body);
			case PLAY_TUNING -> buildPlayTuningBody(body);
			case HOTKEYS -> buildHotkeysBody(body);
		}

		final ScrollPane scroll = new ScrollPane(body, theme.scroll);
		scroll.setSmoothScrolling(false);
		scroll.setScrollingDisabled(true, false);
		scroll.setFadeScrollBars(false);
		scroll.setOverscroll(false, false);
		contentFrame.add(scroll).grow().minHeight(100f).spaceBottom(0f).row();
		activeScrollPane = scroll;

		// 4. Clean hairline-separated footer (no heavy dark slab)
		addHairline(contentFrame, 8f, 6f);
		final Table footer = new Table();
		footer.defaults().growX();
		final String status = controller.getStatusMessage();
		if (status != null && !status.isEmpty()) {
			final Label statusLabel = new Label(status, controller.isStatusError() ? theme.error : theme.accent);
			statusLabel.setWrap(true);
			footer.add(statusLabel).growX().left().spaceBottom(4f).row();
		}
		final Label hint = new Label(MenuI18n.t("hotkey.ui.footerHint"), theme.faint);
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
		group.add(new Label(MenuI18n.t("hotkey.ui.visualGroup"), theme.kicker)).left().padBottom(4f).row();

		addNumericSteppedRow(group, MenuI18n.t("hotkey.ui.bombAlpha"), pct(v.getBombAlpha()),
				CoreVisualSettings.ALPHA_MIN, CoreVisualSettings.ALPHA_MAX, false, false, 100.0,
				() -> Integer.toString(Math.round(v.getBombAlpha() * 100f)),
				val -> { controller.setBombAlpha((float) val); rebuild(); },
				"HK_INPUT_BOMB_ALPHA", true, true,
				() -> { controller.stepBombAlpha(-1); rebuild(); },
				() -> { controller.stepBombAlpha(1); rebuild(); });
		addNumericSteppedRow(group, MenuI18n.t("hotkey.ui.bombScale"), pct(v.getBombScale()),
				CoreVisualSettings.SCALE_MIN, CoreVisualSettings.SCALE_MAX, false, false, 100.0,
				() -> Integer.toString(Math.round(v.getBombScale() * 100f)),
				val -> { controller.setBombScale((float) val); rebuild(); },
				"HK_INPUT_BOMB_SCALE", true, false,
				() -> { controller.stepBombScale(-1); rebuild(); },
				() -> { controller.stepBombScale(1); rebuild(); });
		addNumericSteppedRow(group, MenuI18n.t("hotkey.ui.holdAlpha"), pct(v.getHoldAlpha()),
				CoreVisualSettings.ALPHA_MIN, CoreVisualSettings.ALPHA_MAX, false, false, 100.0,
				() -> Integer.toString(Math.round(v.getHoldAlpha() * 100f)),
				val -> { controller.setHoldAlpha((float) val); rebuild(); },
				"HK_INPUT_HOLD_ALPHA", true, false,
				() -> { controller.stepHoldAlpha(-1); rebuild(); },
				() -> { controller.stepHoldAlpha(1); rebuild(); });
		addNumericSteppedRow(group, MenuI18n.t("hotkey.ui.holdScale"), pct(v.getHoldScale()),
				CoreVisualSettings.SCALE_MIN, CoreVisualSettings.SCALE_MAX, false, false, 100.0,
				() -> Integer.toString(Math.round(v.getHoldScale() * 100f)),
				val -> { controller.setHoldScale((float) val); rebuild(); },
				"HK_INPUT_HOLD_SCALE", true, false,
				() -> { controller.stepHoldScale(-1); rebuild(); },
				() -> { controller.stepHoldScale(1); rebuild(); });

		// Translucent lane cover row with clickable numeric input + quick 50%/100% toggle
		addHairline(group, 0f, 0f);
		final Table lcRow = rowTable();
		final Table lcLabelCol = new Table();
		lcLabelCol.left();
		final Label lcLabel = new Label(MenuI18n.t("hotkey.ui.laneCover"), theme.normal);
		lcLabel.setEllipsis(true);
		lcLabelCol.add(lcLabel).minWidth(0f).left().spaceRight(6f);
		lcLabelCol.add(liveTag()).left();
		lcRow.add(lcLabelCol).growX().left().minWidth(0f).spaceRight(4f);
		lcRow.add(button("-", theme.miniIconBtn, () -> { controller.stepLaneCoverAlpha(-1); rebuild(); })).size(24f, 24f);
		final MenuWidgets.NumericInput lcInput = new MenuWidgets.NumericInput(
				theme, CoreVisualSettings.ALPHA_MIN, CoreVisualSettings.ALPHA_MAX, false, false, 100.0,
				pct(v.getLaneCoverAlpha()),
				() -> Integer.toString(Math.round(v.getLaneCoverAlpha() * 100f)),
				val -> { controller.setLaneCoverAlpha((float) val); rebuild(); },
				this::onNumericEditStateChanged);
		lcInput.setAlignment(Align.center);
		lcInput.setName("HK_INPUT_LANE_COVER_ALPHA");
		lcInput.updateDisplay(pct(v.getLaneCoverAlpha()), false, theme.normal);
		lcRow.add(lcInput).width(52f).height(24f);
		lcRow.add(button("+", theme.miniIconBtn, () -> { controller.stepLaneCoverAlpha(1); rebuild(); })).size(24f, 24f);
		lcRow.add(button(v.getLaneCoverAlpha() > 0.75f ? "50%" : "100%", theme.quiet, () -> {
			controller.toggleTranslucentLaneCover();
			rebuild();
		})).size(42f, 24f).padLeft(4f);
		group.add(lcRow).growX().row();

		addToggleRow(group, MenuI18n.t("hotkey.ui.noBlink"), v.isNoBlink(), true, () -> {
			controller.toggleNoBlink();
			rebuild();
		});
		addToggleRow(group, MenuI18n.t("hotkey.ui.pgreatFix"), v.isPgreatFix(), true, () -> {
			controller.togglePgreatFix();
			rebuild();
		});

		addVisualTuning(group, v);

		group.add(button(MenuI18n.t("hotkey.ui.resetVisual"), theme.quiet, () -> {
			controller.resetVisualDefaults();
			rebuild();
		})).height(28f).padTop(8f).row();
		body.add(group).growX().row();
	}

	private void addVisualTuning(Table group, CoreVisualSettings settings) {
		for (var tune : CoreVisualSettings.Tune.values()) {
			if (tune == CoreVisualSettings.Tune.DARK) {
				addSteppedRow(group, MenuI18n.t("hotkey.tune." + tune.name()), tune.format(settings.get(tune)), true, false,
						() -> { controller.stepVisual(tune, -1); rebuild(); },
						() -> { controller.stepVisual(tune, 1); rebuild(); });
			} else {
				final int[] range = tuneRange(tune);
				final int curVal = settings.get(tune);
				addNumericSteppedRow(group, MenuI18n.t("hotkey.tune." + tune.name()), tune.format(curVal),
						range[0], range[1], false, range[0] < 0, 1.0,
						() -> Integer.toString(controller.getCoreVisualSettings().get(tune)),
						val -> { controller.setVisual(tune, (int) Math.round(val)); rebuild(); },
						"HK_INPUT_" + tune.name(), true, false,
						() -> { controller.stepVisual(tune, -1); rebuild(); },
						() -> { controller.stepVisual(tune, 1); rebuild(); });
			}
		}
	}

	private static int[] tuneRange(CoreVisualSettings.Tune tune) {
		return switch (tune) {
			case LANE_X, JUDGE_X -> new int[] { -320, 320 };
			case LANE_Y, JUDGE_Y -> new int[] { -240, 240 };
			case LANE_WIDTH, LANE_HEIGHT -> new int[] { 50, 160 };
			case NOTE_WIDTH, BEAM_HEIGHT -> new int[] { 25, 200 };
			case NOTE_HEIGHT -> new int[] { 25, 300 };
			case BEAM_ALPHA, JUDGE_ALPHA -> new int[] { 0, 100 };
			case DARK -> new int[] { 0, 2 };
		};
	}

	private void buildPlayTuningBody(Table body) {
		final Table judgeGroup = sectionTable();
		judgeGroup.add(new Label(MenuI18n.t("hotkey.ui.judgeGroup"), theme.kicker)).left().padBottom(4f).row();

		final int jt = controller.getJudgeTimingMs();
		final String jtText = (jt > 0 ? "+" : "") + jt + " ms";
		final Table jtRow = rowTable();
		final Label jtLbl = new Label(MenuI18n.t("hotkey.ui.judgeOffset"), theme.normal);
		jtLbl.setEllipsis(true);
		jtRow.add(jtLbl).growX().left().minWidth(0f).spaceRight(4f);
		jtRow.add(button("-5", theme.miniIconBtn, () -> { controller.stepJudgeTiming(-5); rebuild(); })).size(30f, 24f);
		jtRow.add(button("-1", theme.miniIconBtn, () -> { controller.stepJudgeTiming(-1); rebuild(); })).size(26f, 24f);
		final MenuWidgets.NumericInput jtInput = new MenuWidgets.NumericInput(
				theme, -500.0, 500.0, false, true, 1.0,
				jtText,
				() -> Integer.toString(controller.getJudgeTimingMs()),
				val -> { controller.setJudgeTimingMs((int) Math.round(val)); rebuild(); },
				this::onNumericEditStateChanged);
		jtInput.setAlignment(Align.center);
		jtInput.setName("HK_INPUT_JUDGE_OFFSET");
		jtInput.updateDisplay(jtText, false, theme.emphasis);
		jtRow.add(jtInput).width(62f).height(24f);
		jtRow.add(button("+1", theme.miniIconBtn, () -> { controller.stepJudgeTiming(1); rebuild(); })).size(26f, 24f);
		jtRow.add(button("+5", theme.miniIconBtn, () -> { controller.stepJudgeTiming(5); rebuild(); })).size(30f, 24f);
		judgeGroup.add(jtRow).growX().row();

		addToggleRow(judgeGroup, MenuI18n.t("hotkey.ui.autoJudge"), controller.isAutoJudgeTimingEnabled(), false, () -> {
			controller.toggleAutoJudgeTiming();
			rebuild();
		});

		addHairline(judgeGroup, 0f, 0f);
		final Table algoRow = rowTable();
		final Label algoLbl = new Label(MenuI18n.t("hotkey.ui.calAlgo"), theme.normal);
		algoLbl.setEllipsis(true);
		algoRow.add(algoLbl).growX().left().minWidth(0f).spaceRight(4f);
		algoRow.add(button("<", theme.miniIconBtn, () -> { controller.cycleAutoJudgeCalibrationMode(-1); rebuild(); })).size(24f, 24f);
		final Label algoVal = new Label(controller.getAutoJudgeCalibrationModeLabel(), theme.secondary);
		algoVal.setAlignment(Align.center);
		algoVal.setEllipsis(true);
		algoRow.add(algoVal).width(126f);
		algoRow.add(button(">", theme.miniIconBtn, () -> { controller.cycleAutoJudgeCalibrationMode(1); rebuild(); })).size(24f, 24f);
		judgeGroup.add(algoRow).growX().row();

		final HotkeyMenuController.CalibratorStatus cal = controller.getCalibratorStatus();
		final Table calRow = new Table();
		calRow.setBackground(theme.subCardBg);
		calRow.pad(6f, 8f, 6f, 8f);
		final Label calLabel = new Label(cal.summary(), cal.available() ? theme.accent : theme.faint);
		calLabel.setWrap(true);
		calRow.add(calLabel).growX().left().spaceRight(6f);
		final TextButton resetCal = button(MenuI18n.t("hotkey.ui.reset"), theme.quiet, () -> {
			controller.resetAutoJudgeCalibrator();
			rebuild();
		});
		resetCal.setDisabled(!cal.available());
		calRow.add(resetCal).size(54f, 24f);
		judgeGroup.add(calRow).growX().padTop(4f).row();
		body.add(judgeGroup).growX().row();

		final Table coverGroup = sectionTable();
		coverGroup.add(new Label(MenuI18n.t("hotkey.ui.coverGroup"), theme.kicker)).left().padBottom(4f).row();
		addCoverRow(coverGroup, "SUDDEN+", "HK_INPUT_LANECOVER", controller.isLaneCoverEnabled(), controller.getLaneCover(), true,
				() -> { controller.toggleLaneCover(); rebuild(); },
				val -> { controller.setLaneCover((float) val); rebuild(); },
				() -> controller.getLaneCover());
		addCoverRow(coverGroup, "LIFT", "HK_INPUT_LIFT", controller.isLiftEnabled(), controller.getLift(), false,
				() -> { controller.toggleLift(); rebuild(); },
				val -> { controller.setLift((float) val); rebuild(); },
				() -> controller.getLift());
		addCoverRow(coverGroup, "HIDDEN", "HK_INPUT_HIDDEN", controller.isHiddenEnabled(), controller.getHidden(), false,
				() -> { controller.toggleHidden(); rebuild(); },
				val -> { controller.setHidden((float) val); rebuild(); },
				() -> controller.getHidden());
		body.add(coverGroup).growX().row();
	}

	private void buildHotkeysBody(Table body) {
		final Table group = sectionTable();
		group.add(new Label(MenuI18n.t("hotkey.ui.hotkeysGroup"), theme.kicker)).left().padBottom(4f).row();
		addToggleRow(group, MenuI18n.t("hotkey.ui.enableHotkeys"), controller.isPlayHotkeysEnabled(), false, () -> {
			controller.togglePlayHotkeysEnabled();
			rebuild();
		}, true);

		for (HotkeyMenuController.HotkeySlotRow row : controller.getHotkeySlotRows()) {
			addHairline(group, 0f, 0f);
			final int digit = row.digit();
			final Table line = rowTable();
			final Label keyLbl = new Label(row.keyLabel(), theme.normal);
			line.add(keyLbl).width(74f).left();
			line.add(button("<", theme.miniIconBtn, () -> { controller.stepHotkeyAction(digit, -1); rebuild(); })).size(24f, 24f);
			final Label actLbl = new Label(row.actionLabel(), row.hasConflict() ? theme.hint : theme.normal);
			actLbl.setAlignment(Align.center);
			actLbl.setEllipsis(true);
			line.add(actLbl).growX().minWidth(0f);
			line.add(button(">", theme.miniIconBtn, () -> { controller.stepHotkeyAction(digit, 1); rebuild(); })).size(24f, 24f);
			if (row.hasConflict()) {
				line.row();
				final Table warnCap = new Table();
				warnCap.setBackground(theme.capsuleWarn);
				warnCap.pad(2f, 8f, 2f, 8f);
				final Label badge = new Label(MenuI18n.tf("hotkey.ui.conflictNote", row.conflictBadge()), theme.hint);
				badge.setWrap(true);
				warnCap.add(badge).growX().left();
				line.add(warnCap).colspan(4).growX().left().padTop(4f);
			}
			group.add(line).growX().row();
		}

		group.add(button(MenuI18n.t("hotkey.ui.resetHotkeys"), theme.quiet, () -> {
			controller.resetHotkeysToDefaults();
			rebuild();
		})).height(28f).padTop(8f).row();
		body.add(group).growX().row();
	}

	private Table sectionTable() {
		final Table t = new Table();
		t.defaults().growX();
		return t;
	}

	private Table rowTable() {
		final Table t = new Table();
		t.setBackground(theme.row);
		t.pad(4f, 6f, 4f, 6f);
		t.defaults().space(4f);
		return t;
	}

	private void addNumericSteppedRow(
			Table parent, String label, String valueText,
			double min, double max, boolean allowDecimal, boolean allowNegative, double displayScale,
			Supplier<String> rawSupplier, DoubleConsumer onCommit, String inputName,
			boolean showLiveTag, boolean firstRow, Runnable dec, Runnable inc) {
		if (!firstRow) {
			addHairline(parent, 0f, 0f);
		}
		final Table row = rowTable();
		final Table labelCol = new Table();
		labelCol.left();
		final Label lbl = new Label(label, theme.normal);
		lbl.setEllipsis(true);
		labelCol.add(lbl).minWidth(0f).left().spaceRight(showLiveTag ? 6f : 0f);
		if (showLiveTag) {
			labelCol.add(liveTag()).left();
		}
		final MenuWidgets.NumericInput input = new MenuWidgets.NumericInput(
				theme, min, max, allowDecimal, allowNegative, displayScale,
				valueText, rawSupplier, onCommit, this::onNumericEditStateChanged);
		input.setAlignment(Align.center);
		if (inputName != null) {
			input.setName(inputName);
		}
		input.updateDisplay(valueText, false, theme.normal);
		row.add(labelCol).growX().left().minWidth(0f).spaceRight(4f);
		row.add(button("-", theme.miniIconBtn, dec)).size(24f, 24f);
		row.add(input).width(56f).height(24f);
		row.add(button("+", theme.miniIconBtn, inc)).size(24f, 24f);
		parent.add(row).growX().row();
	}

	private void addSteppedRow(Table parent, String label, String valueText,
			boolean showLiveTag, boolean firstRow, Runnable dec, Runnable inc) {
		if (!firstRow) {
			addHairline(parent, 0f, 0f);
		}
		final Table row = rowTable();
		final Table labelCol = new Table();
		labelCol.left();
		final Label lbl = new Label(label, theme.normal);
		lbl.setEllipsis(true);
		labelCol.add(lbl).minWidth(0f).left().spaceRight(showLiveTag ? 6f : 0f);
		if (showLiveTag) {
			labelCol.add(liveTag()).left();
		}
		final Label val = new Label(valueText, theme.normal);
		val.setAlignment(Align.center);
		row.add(labelCol).growX().left().minWidth(0f).spaceRight(4f);
		row.add(button("-", theme.miniIconBtn, dec)).size(24f, 24f);
		row.add(val).width(54f);
		row.add(button("+", theme.miniIconBtn, inc)).size(24f, 24f);
		parent.add(row).growX().row();
	}

	private void addToggleRow(Table parent, String label, boolean on, boolean showLiveTag, Runnable toggle) {
		addToggleRow(parent, label, on, showLiveTag, toggle, false);
	}

	private void addToggleRow(Table parent, String label, boolean on, boolean showLiveTag,
			Runnable toggle, boolean firstRow) {
		if (!firstRow) {
			addHairline(parent, 0f, 0f);
		}
		final Table row = rowTable();
		final Table labelCol = new Table();
		labelCol.left();
		final Label lbl = new Label(label, theme.normal);
		lbl.setEllipsis(true);
		labelCol.add(lbl).minWidth(0f).left().spaceRight(showLiveTag ? 6f : 0f);
		if (showLiveTag) {
			labelCol.add(liveTag()).left();
		}
		row.add(labelCol).growX().left().minWidth(0f).spaceRight(8f);
		final MenuWidgets.ToggleSwitch sw = new MenuWidgets.ToggleSwitch(theme, on, checked -> {
			if (toggle != null) {
				toggle.run();
			}
		});
		row.add(sw).right();
		parent.add(row).growX().row();
	}

	private void addCoverRow(Table parent, String name, String inputName, boolean enabled, float value, boolean firstRow,
			Runnable toggle, DoubleConsumer onSetValue, Supplier<Float> valueSupplier) {
		if (!firstRow) {
			addHairline(parent, 0f, 0f);
		}
		final Table row = rowTable();
		row.add(new Label(name, theme.normal)).width(76f).left();
		final MenuWidgets.ToggleSwitch sw = new MenuWidgets.ToggleSwitch(theme, enabled, checked -> {
			if (toggle != null) {
				toggle.run();
			}
		});
		row.add(sw).spaceRight(6f);
		row.add().growX();
		row.add(button("-", theme.miniIconBtn, () -> {
			final float step = MenuWidgets.isShiftHeld() ? 0.01f : 0.001f;
			onSetValue.accept(valueSupplier.get() - step);
		})).size(24f, 24f);
		final String formatted = String.format(Locale.ROOT, "%.1f%%", value * 100f);
		final MenuWidgets.NumericInput input = new MenuWidgets.NumericInput(
				theme, 0.0, 1.0, true, false, 100.0,
				formatted,
				() -> String.format(Locale.ROOT, "%.1f", valueSupplier.get() * 100f),
				onSetValue,
				this::onNumericEditStateChanged);
		input.setAlignment(Align.center);
		if (inputName != null) {
			input.setName(inputName);
		}
		input.updateDisplay(formatted, false, theme.normal);
		row.add(input).width(58f).height(24f);
		row.add(button("+", theme.miniIconBtn, () -> {
			final float step = MenuWidgets.isShiftHeld() ? 0.01f : 0.001f;
			onSetValue.accept(valueSupplier.get() + step);
		})).size(24f, 24f);
		parent.add(row).growX().row();
	}

	private Table liveTag() {
		return tagPill(MenuI18n.t("ui.play.timing.immediate"), theme.tagLive, theme.teal);
	}

	private Table tagPill(String text, Drawable bg, Label.LabelStyle style) {
		final Table pill = new Table();
		pill.setBackground(bg);
		pill.pad(1f, 5f, 1f, 5f);
		pill.add(new Label(text, style));
		return pill;
	}

	private void addHairline(Table parent, float padTop, float padBottom) {
		final Image line = new Image(theme.hairlineBg);
		line.setTouchable(Touchable.disabled);
		parent.add(line).growX().height(1f).padTop(padTop).padBottom(padBottom).spaceBottom(0f).row();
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
		return createMenuFont(fontPath, size, 1f);
	}

	private static BitmapFont createMenuFont(String fontPath, int logicalSize, float rasterScale) {
		final float clampedScale = Float.isFinite(rasterScale) ? Math.max(1f, Math.min(3.5f, rasterScale)) : 1f;
		final int rasterSize = Math.max(8, Math.round(logicalSize * clampedScale));
		final String[] cjkFallbacks = discoverSystemCjkFallbackFonts();
		BitmapFont generated = null;
		if (fontPath != null && !fontPath.isBlank() && Gdx.files != null) {
			try {
				final FreeTypeFontGenerator.FreeTypeFontParameter param = new FreeTypeFontGenerator.FreeTypeFontParameter();
				param.size = rasterSize;
				param.hinting = FreeTypeFontGenerator.Hinting.Full;
				param.minFilter = Texture.TextureFilter.Linear;
				param.magFilter = Texture.TextureFilter.Linear;
				param.incremental = true;
				generated = SystemFontFactory.createFont(Gdx.files.internal(fontPath), param, cjkFallbacks);
			} catch (RuntimeException e) {
				java.util.logging.Logger.getGlobal().warning("Hotkey menu font unavailable: " + fontPath + " (" + e.getMessage() + ")");
			}
		}
		if (generated == null && cjkFallbacks.length > 0 && Gdx.files != null) {
			try {
				final FreeTypeFontGenerator.FreeTypeFontParameter param = new FreeTypeFontGenerator.FreeTypeFontParameter();
				param.size = rasterSize;
				param.hinting = FreeTypeFontGenerator.Hinting.Full;
				param.minFilter = Texture.TextureFilter.Linear;
				param.magFilter = Texture.TextureFilter.Linear;
				param.incremental = true;
				generated = SystemFontFactory.createFont(Gdx.files.absolute(cjkFallbacks[0]), param, cjkFallbacks);
			} catch (RuntimeException e) {
				java.util.logging.Logger.getGlobal().warning("Fallback CJK hotkey menu font unavailable: " + e.getMessage());
			}
		}
		if (generated == null) {
			generated = new BitmapFont();
		}
		if (clampedScale > 1.01f) {
			generated.getData().setScale(1f / clampedScale);
			generated.setUseIntegerPositions(false);
		} else {
			generated.setUseIntegerPositions(true);
		}
		return generated;
	}

	@Override
	public void dispose() {
		if (disposed) {
			return;
		}
		disposed = true;
		MenuWidgets.cancelAllNumericEdits();
		onNumericEditStateChanged(false);
		stage.dispose();
		if (hintFont != null) hintFont.dispose();
		if (darkTheme != null) darkTheme.dispose();
	}
}
