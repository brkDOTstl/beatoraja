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
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Stage;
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
import bms.player.beatoraja.skin.SystemFontFactory;

/**
 * Render-thread LibGDX Scene2D overlay for the unified native ESC menu and the ESC long-press abort HUD.
 *
 * <p>Layout separation:
 * <ul>
 *   <li>Root / Play Settings / Presets / Player Profile render as a centered pause-style card.
 *       In {@link MenuInputMode#LIVE_PLAY_MENU} no full-screen opaque dimmer is drawn so the live chart
 *       remains clearly visible behind and around the card.</li>
 *   <li>Skin Settings hides the centered card and displays ONLY the floating draggable
 *       {@link SkinSettingsPanel} without blocking the playfield.</li>
 *   <li>{@link #drawEscAbortProgress(float, long)} renders a compact, non-blocking top-center progress bar
 *       whenever the player holds ESC to abort, even while the menu is closed.</li>
 * </ul>
 */
public final class InGameMenuOverlay implements Disposable {

	private static final Color COLOR_MODAL_BACKDROP = new Color(0f, 0f, 0f, 0.45f);
	private static final Color COLOR_CARD_BG = Color.valueOf("141c24ee");
	private static final Color COLOR_CARD_BORDER = Color.valueOf("32485cff");
	private static final Color COLOR_SECTION_BG = Color.valueOf("1b2733ee");
	private static final Color COLOR_ROW_BG = Color.valueOf("1f2c39d8");
	private static final Color COLOR_ROW_FOCUSED_BG = Color.valueOf("294761ee");
	private static final Color COLOR_BANNER_BG = Color.valueOf("473114ee");
	private static final Color COLOR_HUD_BG = new Color(0.07f, 0.10f, 0.14f, 0.88f);
	private static final Color COLOR_HUD_TRACK = new Color(0.20f, 0.25f, 0.30f, 0.95f);

	private final MainController main;
	private final InGameMenuController controller;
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
	private final TextButton.TextButtonStyle dangerButtonStyle;
	private final TextButton.TextButtonStyle compactButtonStyle;
	private final ScrollPane.ScrollPaneStyle scrollStyle;

	private final Table centeredWrapper;
	private final SkinSettingsPanel skinSettingsPanel;

	private final Matrix4 hudProjection = new Matrix4();
	private final GlyphLayout hudGlyphLayout = new GlyphLayout();
	private final Vector2 tmpScrollCoords = new Vector2();

	private ScrollPane activeScrollPane;
	private Actor focusedScrollTarget;
	private InGameMenuController.View lastBuiltView;
	private boolean lastBuiltDraggable;
	private MenuInputMode lastBuiltMode;
	private int lastViewportWidth;
	private int lastViewportHeight;
	private boolean disposed;

	public InGameMenuOverlay(MainController main, InGameMenuController controller) {
		this.main = Objects.requireNonNull(main, "main");
		this.controller = Objects.requireNonNull(controller, "controller");
		this.stage = new Stage(new ScreenViewport());

		final Config config = main.getConfig();
		this.font = createMenuFont(config != null ? config.getSystemfontpath() : null);

		final Pixmap pixmap = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
		try {
			pixmap.setColor(Color.WHITE);
			pixmap.fill();
			this.pixel = new Texture(pixmap);
		} finally {
			pixmap.dispose();
		}
		this.whiteDrawable = new TextureRegionDrawable(new TextureRegion(pixel));

		this.titleStyle = new Label.LabelStyle(font, Color.WHITE);
		this.bodyStyle = new Label.LabelStyle(font, Color.valueOf("e8eef5"));
		this.mutedStyle = new Label.LabelStyle(font, Color.valueOf("9ab0c4"));
		this.accentStyle = new Label.LabelStyle(font, Color.valueOf("6ad3ff"));
		this.successStyle = new Label.LabelStyle(font, Color.valueOf("72f09a"));
		this.warnStyle = new Label.LabelStyle(font, Color.valueOf("ffb85c"));
		this.errorStyle = new Label.LabelStyle(font, Color.valueOf("ff7373"));

		this.buttonStyle = makeButtonStyle("253340", "364b5e", "1a252f", "1a2229", Color.WHITE, Color.valueOf("6f8090"));
		this.primaryButtonStyle = makeButtonStyle("29577a", "36709c", "1d405b", "1c2b38", Color.WHITE, Color.valueOf("8aa0b2"));
		this.dangerButtonStyle = makeButtonStyle("5c262b", "7a3339", "421b1e", "2c1b1d", Color.WHITE, Color.valueOf("9c7c7f"));
		this.compactButtonStyle = makeButtonStyle("2a3947", "3d5469", "1e2933", "1a2229", Color.valueOf("e8eef5"), Color.valueOf("627280"));

		final Drawable track = whiteDrawable.tint(Color.valueOf("18222b"));
		final Drawable knob = whiteDrawable.tint(Color.valueOf("4f6a82"));
		track.setMinWidth(8f);
		knob.setMinWidth(8f);
		knob.setMinHeight(24f);
		this.scrollStyle = new ScrollPane.ScrollPaneStyle(null, null, null, track, knob);

		this.centeredWrapper = new Table();
		this.centeredWrapper.setFillParent(true);
		this.centeredWrapper.setVisible(false);
		this.stage.addActor(centeredWrapper);

		this.skinSettingsPanel = new SkinSettingsPanel(
				controller.getSkinSettingsController(),
				font,
				whiteDrawable,
				() -> {
					controller.handleBackAction();
					rebuildIfNeeded(true);
				},
				controller::closeMenu);
		final Actor skinActor = skinSettingsPanel.getRootActor();
		if (skinActor != null) {
			skinActor.setVisible(false);
			this.stage.addActor(skinActor);
		}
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

	static String[] discoverSystemCjkFallbackFonts() {
		final List<String> candidates = new ArrayList<>();
		final String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		if (os.contains("win")) {
			final String winDir = System.getenv("WINDIR");
			final Path fontsDir = Path.of(winDir != null && !winDir.isBlank() ? winDir : "C:\\Windows", "Fonts");
			// Prefer crisp regular-weight Simplified Chinese & CJK system fonts before variable fonts.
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

	private static BitmapFont createMenuFont(String fontPath) {
		final String[] cjkFallbacks = discoverSystemCjkFallbackFonts();
		if (fontPath != null && !fontPath.isBlank() && Gdx.files != null) {
			try {
				final FreeTypeFontGenerator.FreeTypeFontParameter param = new FreeTypeFontGenerator.FreeTypeFontParameter();
				param.size = 17;
				param.incremental = true;
				final BitmapFont generated = SystemFontFactory.createFont(Gdx.files.internal(fontPath), param, cjkFallbacks);
				if (generated != null) {
					return generated;
				}
			} catch (RuntimeException e) {
				java.util.logging.Logger.getGlobal().warning("In-game menu font unavailable: " + fontPath + " (" + e.getMessage() + ")");
			}
		}
		if (cjkFallbacks.length > 0 && Gdx.files != null) {
			try {
				final FreeTypeFontGenerator.FreeTypeFontParameter param = new FreeTypeFontGenerator.FreeTypeFontParameter();
				param.size = 17;
				param.incremental = true;
				final BitmapFont generated = SystemFontFactory.createFont(Gdx.files.absolute(cjkFallbacks[0]), param, cjkFallbacks);
				if (generated != null) {
					return generated;
				}
			} catch (RuntimeException e) {
				java.util.logging.Logger.getGlobal().warning("Fallback CJK menu font unavailable: " + e.getMessage());
			}
		}
		return new BitmapFont();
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
		stage.getViewport().update(width, height, true);
		skinSettingsPanel.clampToViewport(width, height);
		controller.markDirty();
	}

	public void draw() {
		if (disposed || Gdx.graphics == null) {
			return;
		}
		final InGameMenuState menuState = main.getInGameMenuState();
		if (menuState == null || !menuState.isOpen()) {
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
			skinSettingsPanel.clampToViewport(w, h);
			controller.markDirty();
		}
		rebuildIfNeeded(false);
		stage.getViewport().apply();
		stage.act(Math.min(Gdx.graphics.getDeltaTime(), 1f / 30f));
		stage.draw();
	}

	/**
	 * Renders a compact, non-blocking top-center progress bar while holding ESC to abort play.
	 * Safe to call even when the menu is closed.
	 */
	public void drawEscAbortProgress(float progress, long abortDurationMs) {
		if (disposed || Gdx.graphics == null || progress <= 0f) {
			return;
		}
		final int screenW = Gdx.graphics.getWidth();
		final int screenH = Gdx.graphics.getHeight();
		if (screenW <= 0 || screenH <= 0) {
			return;
		}
		final float clamped = Math.max(0f, Math.min(1f, progress));
		final float barW = Math.min(340f, screenW - 40f);
		final float barH = 44f;
		final float x = (screenW - barW) * 0.5f;
		final float y = screenH - barH - 26f;

		final Batch batch = stage.getBatch();
		hudProjection.setToOrtho2D(0, 0, screenW, screenH);
		batch.setProjectionMatrix(hudProjection);
		batch.begin();
		try {
			// Background pill
			batch.setColor(COLOR_HUD_BG);
			batch.draw(pixel, x, y, barW, barH);
			// Border
			batch.setColor(COLOR_CARD_BORDER);
			batch.draw(pixel, x, y, barW, 1f);
			batch.draw(pixel, x, y + barH - 1f, barW, 1f);
			batch.draw(pixel, x, y, 1f, barH);
			batch.draw(pixel, x + barW - 1f, y, 1f, barH);
			// Progress track & fill
			final float pad = 10f;
			final float trackW = barW - pad * 2f;
			final float trackH = 8f;
			batch.setColor(COLOR_HUD_TRACK);
			batch.draw(pixel, x + pad, y + 8f, trackW, trackH);
			batch.setColor(1.0f, 0.72f - 0.42f * clamped, 0.25f, 1.0f);
			batch.draw(pixel, x + pad, y + 8f, trackW * clamped, trackH);
			batch.setColor(Color.WHITE);
			// Label
			final int percent = Math.min(100, Math.round(clamped * 100f));
			final String text = "长按 ESC 中止本局... " + percent + "%";
			font.setColor(Color.WHITE);
			hudGlyphLayout.setText(font, text);
			final float textX = x + (barW - hudGlyphLayout.width) * 0.5f;
			final float textY = y + barH - 10f;
			font.draw(batch, hudGlyphLayout, textX, textY);
		} finally {
			batch.end();
		}
	}

	private void rebuildIfNeeded(boolean force) {
		final InGameMenuState menuState = main.getInGameMenuState();
		if (menuState == null || !menuState.isOpen()) {
			return;
		}
		final InGameMenuController.View view = controller.getCurrentView();
		final boolean draggable = menuState.isDraggablePanelActive();
		final MenuInputMode mode = menuState.getInputMode();
		final boolean dirty = controller.consumeDirty();
		final boolean focusChanged = controller.consumeFocusChanged();
		if (!force && !dirty && !focusChanged && view == lastBuiltView && draggable == lastBuiltDraggable && mode == lastBuiltMode) {
			return;
		}
		final float savedScrollY = (activeScrollPane != null && view == lastBuiltView && !draggable)
				? activeScrollPane.getScrollY() : 0f;

		lastBuiltView = view;
		lastBuiltDraggable = draggable;
		lastBuiltMode = mode;

		final Actor skinActor = skinSettingsPanel.getRootActor();
		if (draggable) {
			centeredWrapper.setVisible(false);
			centeredWrapper.clearChildren();
			activeScrollPane = null;
			focusedScrollTarget = null;
			skinSettingsPanel.rebuild();
			final int w = Gdx.graphics != null ? Gdx.graphics.getWidth() : 1280;
			final int h = Gdx.graphics != null ? Gdx.graphics.getHeight() : 720;
			skinSettingsPanel.clampToViewport(w, h);
			if (skinActor != null) {
				skinActor.setVisible(true);
				skinActor.toFront();
			}
			return;
		}

		if (skinActor != null) {
			skinActor.setVisible(false);
		}
		rebuildCenteredCard(view, mode, savedScrollY, focusChanged);
	}

	private void rebuildCenteredCard(InGameMenuController.View view, MenuInputMode mode, float restoreScrollY, boolean scrollToFocus) {
		centeredWrapper.clearChildren();
		centeredWrapper.setVisible(true);
		centeredWrapper.setBackground(mode == MenuInputMode.MODAL ? whiteDrawable.tint(COLOR_MODAL_BACKDROP) : null);
		focusedScrollTarget = null;

		final float vpW = Gdx.graphics != null ? Gdx.graphics.getWidth() : 1280f;
		final float vpH = Gdx.graphics != null ? Gdx.graphics.getHeight() : 720f;
		final boolean compact = vpW < 820f;
		final float cardPad = compact ? 8f : 14f;
		final float cardW = compact ? Math.max(300f, vpW - 20f) : Math.min(900f, vpW - 48f);
		final float cardMaxH = compact ? Math.max(240f, vpH - 20f) : Math.max(320f, vpH - 48f);
		final float innerContentW = Math.max(260f, cardW - cardPad * 2f - 24f);

		final Table frame = new Table();
		frame.setBackground(whiteDrawable.tint(COLOR_CARD_BORDER));
		frame.pad(1.5f);

		final Table card = new Table();
		card.setBackground(whiteDrawable.tint(COLOR_CARD_BG));
		card.pad(cardPad);
		card.defaults().growX().spaceBottom(compact ? 6f : 8f);

		// 1. Header bar
		final Table header = new Table();
		header.defaults().spaceRight(compact ? 6f : 10f);
		final Label titleLabel = new Label(controller.getScreenTitle() + " · " + view.title(), titleStyle);
		titleLabel.setEllipsis(true);
		header.add(titleLabel).left().minWidth(0f);
		header.add(new Label("[" + controller.getActiveMode().name() + "]", accentStyle)).left();
		if (!compact) {
			header.add(new Label("玩家: " + controller.getActivePlayerId(), mutedStyle)).left();
			if (controller.isPendingRestartSwitch()) {
				header.add(new Label("重启生效 → " + controller.getPendingPlayerSwitchId(), warnStyle)).left();
			}
		}
		header.add().expandX();
		header.add(button("ESC / ×", compactButtonStyle, controller::closeMenu, compact)).height(compact ? 26f : 28f).padLeft(4f);
		card.add(header).growX().row();
		if (compact) {
			final Table subHeader = new Table();
			subHeader.defaults().spaceRight(8f).left();
			subHeader.add(new Label("玩家: " + controller.getActivePlayerId(), mutedStyle));
			if (controller.isPendingRestartSwitch()) {
				final Label pendingLbl = new Label("重启生效 → " + controller.getPendingPlayerSwitchId(), warnStyle);
				pendingLbl.setEllipsis(true);
				subHeader.add(pendingLbl).expandX().fillX().minWidth(0f);
			} else {
				subHeader.add().expandX();
			}
			card.add(subHeader).growX().row();
		}

		// 2. Navigation tab bar
		final Table tabs = new Table();
		tabs.defaults().height(compact ? 28f : 30f).spaceRight(compact ? 4f : 6f).uniformX().fillX();
		for (InGameMenuController.View tab : InGameMenuController.View.values()) {
			final boolean active = tab == view;
			final TextButton tabBtn = button(tab.title(), active ? primaryButtonStyle : buttonStyle, () -> controller.openView(tab), compact);
			if (tab == InGameMenuController.View.SKIN_SETTINGS
					&& (main.getCurrentState() == null || !main.getCurrentState().canSwitchSkinFromMenu())) {
				tabBtn.setDisabled(true);
			}
			tabs.add(tabBtn);
		}
		card.add(tabs).growX().row();

		// 3. Scrollable content body
		final Table content = new Table();
		content.top().left().pad(4f);
		content.defaults().width(innerContentW).spaceBottom(6f);
		switch (view) {
			case ROOT -> buildRootBody(content, compact);
			case PLAY_SETTINGS -> buildPlaySettingsBody(content, compact);
			case PRESETS -> buildPresetsBody(content, compact);
			case PLAYER_PROFILE -> buildPlayerProfileBody(content, compact);
			case SKIN_SETTINGS -> buildRootBody(content, compact);
		}

		final ScrollPane scroll = new ScrollPane(content, scrollStyle);
		scroll.setScrollingDisabled(true, false);
		scroll.setFadeScrollBars(false);
		scroll.setOverscroll(false, false);
		final float chromeHeight = compact ? 185f : 165f;
		final float bodyMaxH = Math.max(150f, cardMaxH - chromeHeight);
		card.add(scroll).growX().maxHeight(bodyMaxH).prefHeight(Math.min(bodyMaxH, content.getPrefHeight() + 12f)).row();
		activeScrollPane = scroll;
		stage.setScrollFocus(scroll);

		// 4. Footer status + control hint
		final Table footer = new Table();
		footer.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
		footer.pad(compact ? 6f : 8f);
		final String status = controller.getStatusMessage();
		if (status != null && !status.isEmpty()) {
			final Label statusLabel = new Label(status, controller.isStatusError() ? errorStyle : successStyle);
			statusLabel.setWrap(true);
			footer.add(statusLabel).growX().minWidth(0f).left().row();
		}
		final String hintText = mode == MenuInputMode.LIVE_PLAY_MENU
				? "游玩中按键与长条保持实时生效 · 长按 ESC 中止本局 · 短按 ESC 返回上级/关闭"
				: "方向键 / 转盘移动 · 白键 / Enter 确认 · 黑键 / ESC 返回上级";
		final Label hintLabel = new Label(hintText, mutedStyle);
		hintLabel.setWrap(true);
		footer.add(hintLabel).growX().minWidth(0f).left();
		card.add(footer).growX().spaceBottom(0f);

		frame.add(card).width(cardW).maxHeight(cardMaxH);
		centeredWrapper.center().add(frame);
		centeredWrapper.validate();
		scroll.validate();
		if (scrollToFocus && focusedScrollTarget != null) {
			if (controller.getFocusedIndex() == 0) {
				scroll.setScrollY(0f);
			} else {
				tmpScrollCoords.set(0f, 0f);
				focusedScrollTarget.localToAscendantCoordinates(content, tmpScrollCoords);
				scroll.scrollTo(0f, tmpScrollCoords.y, focusedScrollTarget.getWidth(), focusedScrollTarget.getHeight(), false, true);
			}
			scroll.updateVisualScroll();
		} else if (restoreScrollY > 0f) {
			scroll.setScrollY(restoreScrollY);
			scroll.updateVisualScroll();
		}
	}

	private void buildRootBody(Table content, boolean compact) {
		final List<InGameMenuController.RootAction> actions = controller.getRootActions();
		final int focused = controller.getFocusedIndex();
		for (int i = 0; i < actions.size(); i++) {
			final InGameMenuController.RootAction action = actions.get(i);
			final boolean isDanger = action.id() == InGameMenuController.RootActionId.QUIT_GAME
					|| action.id() == InGameMenuController.RootActionId.ABORT_PLAY;
			final TextButton.TextButtonStyle style = isDanger ? dangerButtonStyle
					: (i == focused ? primaryButtonStyle : buttonStyle);
			final String text = action.hint().isEmpty()
					? action.label()
					: (action.label() + "   [" + action.hint() + "]");
			final TextButton btn = button(text, style, () -> controller.executeRootAction(action.id()), compact);
			btn.setDisabled(!action.enabled());
			content.add(btn).height(compact ? 34f : 38f).growX().row();
			if (i == focused) {
				focusedScrollTarget = btn;
			}
		}
	}

	private void buildPlaySettingsBody(Table content, boolean compact) {
		// Control strip: Mode, Single-Skin Override toggle, Default Save Target, Explicit Edit Target, Undo All Session
		final Table controls = new Table();
		controls.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
		controls.pad(compact ? 6f : 8f);
		controls.defaults().space(compact ? 4f : 6f).left();

		// Row 1: Mode + Skin override toggle (+ Undo All Session on wide viewports)
		final Table r1 = new Table();
		r1.defaults().spaceRight(6f).left();
		r1.add(new Label("模式:", mutedStyle));
		if (!controller.isModeLocked()) {
			r1.add(button("<", compactButtonStyle, () -> controller.stepSelectedMode(-1), compact)).size(26f, 26f);
		}
		final Label modeLbl = new Label(controller.getActiveMode().name() + (controller.isModeLocked() ? " (当前谱面)" : ""), accentStyle);
		modeLbl.setEllipsis(true);
		r1.add(modeLbl).minWidth(0f);
		if (!controller.isModeLocked()) {
			r1.add(button(">", compactButtonStyle, () -> controller.stepSelectedMode(1), compact)).size(26f, 26f);
		}
		final boolean skinOverride = controller.isSkinOverrideEnabled();
		final TextButton skinToggle = button(
				"单皮肤覆盖:" + (skinOverride ? "开" : "关"),
				skinOverride ? primaryButtonStyle : compactButtonStyle,
				() -> controller.setSkinOverrideEnabled(!skinOverride),
				compact);
		if (controller.getActiveSkinPath() == null) {
			skinToggle.setDisabled(true);
		}
		r1.add(skinToggle).height(26f);
		r1.add().expandX();
		if (!compact) {
			r1.add(button("撤销全部本局", compactButtonStyle, controller::undoAllSession, false)).height(26f);
		}
		controls.add(r1).growX().row();

		// Row 2: Default Save Target + Explicit Edit Target
		final Table r2 = new Table();
		r2.defaults().spaceRight(6f).left();
		r2.add(new Label("默认保存:", mutedStyle));
		r2.add(button(
				InGameMenuController.formatDefaultSaveTarget(controller.getDefaultSaveTarget()),
				compactButtonStyle,
				() -> controller.cycleDefaultSaveTarget(1),
				compact)).height(26f);
		r2.add(new Label("编辑目标:", mutedStyle));
		r2.add(button(
				InGameMenuController.formatExplicitEditTarget(controller.getExplicitEditTarget()),
				controller.getExplicitEditTarget() != null ? primaryButtonStyle : compactButtonStyle,
				() -> controller.cycleExplicitEditTarget(1),
				compact)).height(26f);
		r2.add().expandX();
		controls.add(r2).growX().row();

		if (compact) {
			final Table r3 = new Table();
			r3.defaults().spaceRight(6f).left();
			r3.add(button("撤销全部本局", compactButtonStyle, controller::undoAllSession, true)).height(26f);
			r3.add().expandX();
			controls.add(r3).growX().row();
		}

		content.add(controls).growX().row();

		// Grouped setting rows
		int globalRowIndex = 0;
		final int focused = controller.getFocusedIndex();
		for (InGameMenuController.SettingGroup group : InGameMenuController.SettingGroup.values()) {
			final Label groupHeader = new Label("▸ " + group.label(), accentStyle);
			content.add(groupHeader).left().padTop(4f).row();
			for (InGameMenuController.SettingRow row : controller.getSettingRows(group)) {
				final boolean isFocused = globalRowIndex == focused;
				final boolean editable = row.isEditableAtTarget();
				final Table item = new Table();
				item.setBackground(whiteDrawable.tint(isFocused ? COLOR_ROW_FOCUSED_BG : COLOR_ROW_BG));
				item.pad(6f, 8f, 6f, 8f);

				final String targetText;
				if (editable) {
					targetText = InGameMenuController.tierLabel(row.saveTarget());
				} else if (controller.getExplicitEditTarget() == SettingTier.SKIN && row.key().allows(SettingTier.SKIN)) {
					targetText = "需开单皮肤覆盖";
				} else {
					targetText = "不支持(仅" + InGameMenuController.allowedTiersLabel(row.key()) + ")";
				}
				final String meta = "来源:" + InGameMenuController.tierLabel(row.sourceTier())
						+ " · 保存:" + targetText
						+ " · " + InGameMenuController.timingLabel(row.applyTiming());
				final Label.LabelStyle metaStyle = !editable ? warnStyle : (row.hasSessionOverride() ? warnStyle : mutedStyle);

				final TextButton undoBtn = button("撤销本次", compactButtonStyle, () -> controller.undoSession(row.key()), compact);
				undoBtn.setDisabled(!row.hasSessionOverride());
				final TextButton inheritBtn = button("恢复跟随", compactButtonStyle, () -> controller.resetToInherit(row.key()), compact);
				inheritBtn.setDisabled(!editable);
				final TextButton defaultBtn = button("恢复默认", compactButtonStyle, () -> controller.resetToDefault(row.key()), compact);
				defaultBtn.setDisabled(!editable);

				if (compact) {
					// 2-line responsive card: guarantees zero horizontal clipping even on 640x480.
					final Table topLine = new Table();
					topLine.defaults().spaceRight(4f);
					final Label nameLbl = new Label(row.label(), bodyStyle);
					nameLbl.setEllipsis(true);
					topLine.add(nameLbl).expandX().fillX().minWidth(0f).left();
					addValueControls(topLine, row, editable, true);
					item.add(topLine).growX().row();

					final Table bottomLine = new Table();
					bottomLine.defaults().spaceRight(4f);
					final Label metaLbl = new Label(meta, metaStyle);
					metaLbl.setEllipsis(true);
					bottomLine.add(metaLbl).expandX().fillX().minWidth(0f).left();
					bottomLine.add(undoBtn).height(24f);
					bottomLine.add(inheritBtn).height(24f);
					bottomLine.add(defaultBtn).height(24f).spaceRight(0f);
					item.add(bottomLine).growX().padTop(4f).row();
				} else {
					item.defaults().spaceRight(6f);
					final Table leftInfo = new Table();
					leftInfo.left();
					final Label nameLbl = new Label(row.label(), bodyStyle);
					nameLbl.setEllipsis(true);
					leftInfo.add(nameLbl).expandX().fillX().minWidth(0f).left().row();
					final Label metaLbl = new Label(meta, metaStyle);
					metaLbl.setEllipsis(true);
					leftInfo.add(metaLbl).expandX().fillX().minWidth(0f).left();
					item.add(leftInfo).expandX().fillX().minWidth(0f).left();

					addValueControls(item, row, editable, false);
					item.add(undoBtn).height(26f);
					item.add(inheritBtn).height(26f);
					item.add(defaultBtn).height(26f).spaceRight(0f);
				}

				content.add(item).growX().row();
				if (isFocused) {
					focusedScrollTarget = item;
				}
				globalRowIndex++;
			}
		}
	}

	private void addValueControls(Table container, InGameMenuController.SettingRow row, boolean editable, boolean compact) {
		final float btnH = compact ? 24f : 26f;
		if (row.key().type() == PlaySettingKey.Type.BOOL) {
			final boolean on = Boolean.TRUE.equals(row.effectiveValue());
			final TextButton toggleBtn = button(on ? "开" : "关", on ? primaryButtonStyle : compactButtonStyle,
					() -> controller.toggleSetting(row.key()), compact);
			toggleBtn.setDisabled(!editable);
			container.add(toggleBtn).width(compact ? 54f : 64f).height(btnH);
		} else {
			final TextButton minusBtn = button("-", compactButtonStyle, () -> controller.stepSetting(row.key(), -1), compact);
			minusBtn.setDisabled(!editable);
			final Label val = new Label(row.formattedValue(), titleStyle);
			val.setAlignment(Align.center);
			final TextButton plusBtn = button("+", compactButtonStyle, () -> controller.stepSetting(row.key(), 1), compact);
			plusBtn.setDisabled(!editable);
			container.add(minusBtn).size(26f, btnH);
			container.add(val).width(compact ? 74f : 86f);
			container.add(plusBtn).size(26f, btnH);
		}
	}

	private void buildPresetsBody(Table content, boolean compact) {
		final Table top = new Table();
		top.setBackground(whiteDrawable.tint(COLOR_SECTION_BG));
		top.pad(compact ? 6f : 8f);
		top.defaults().spaceRight(6f).left();
		top.add(new Label("应用目标层级:", mutedStyle));
		top.add(button(
				InGameMenuController.tierLabel(controller.getPresetApplyTarget()),
				primaryButtonStyle,
				() -> controller.cyclePresetApplyTarget(1),
				compact)).height(28f);
		final Label noteLbl = new Label("（点击切换：模式 / 单皮肤 / 本局 / 全局）", mutedStyle);
		noteLbl.setEllipsis(true);
		top.add(noteLbl).expandX().fillX().minWidth(0f);
		content.add(top).growX().row();

		final List<InGameMenuController.PresetRow> rows = controller.getPresetRows();
		final int focused = controller.getFocusedIndex();
		for (int i = 0; i < rows.size(); i++) {
			final InGameMenuController.PresetRow row = rows.get(i);
			final Table card = new Table();
			card.setBackground(whiteDrawable.tint(i == focused ? COLOR_ROW_FOCUSED_BG : COLOR_ROW_BG));
			card.pad(compact ? 8f : 10f);

			final Table info = new Table();
			info.left();
			final Label nameLbl = new Label(row.name(), titleStyle);
			nameLbl.setEllipsis(true);
			info.add(nameLbl).expandX().fillX().minWidth(0f).left().row();
			final Label sumLbl = new Label(row.summary(), row.empty() ? mutedStyle : accentStyle);
			sumLbl.setEllipsis(true);
			info.add(sumLbl).expandX().fillX().minWidth(0f).left();

			final TextButton saveBtn = button("保存当前", buttonStyle, () -> controller.savePreset(row.slot()), compact);
			final TextButton applyBtn = button("应用", primaryButtonStyle,
					() -> controller.applyPreset(row.slot(), controller.getPresetApplyTarget()), compact);
			applyBtn.setDisabled(row.empty());
			final TextButton clearBtn = button("清空", dangerButtonStyle, () -> controller.clearPreset(row.slot()), compact);
			clearBtn.setDisabled(row.empty());

			if (compact) {
				card.add(info).growX().row();
				final Table actions = new Table();
				actions.defaults().spaceRight(6f).height(26f);
				actions.add().expandX();
				actions.add(saveBtn);
				actions.add(applyBtn);
				actions.add(clearBtn).spaceRight(0f);
				card.add(actions).growX().padTop(6f).row();
			} else {
				card.defaults().spaceRight(8f);
				card.add(info).expandX().fillX().minWidth(0f).left();
				card.add(saveBtn).height(30f);
				card.add(applyBtn).height(30f);
				card.add(clearBtn).height(30f).spaceRight(0f);
			}

			content.add(card).growX().row();
			if (i == focused) {
				focusedScrollTarget = card;
			}
		}
	}

	private void buildPlayerProfileBody(Table content, boolean compact) {
		final List<String> players = controller.getAvailablePlayerIds();
		final int focused = controller.getFocusedIndex();

		if (controller.isPendingRestartSwitch()) {
			final Table banner = new Table();
			banner.setBackground(whiteDrawable.tint(COLOR_BANNER_BG));
			banner.pad(compact ? 8f : 10f);
			banner.defaults().spaceRight(8f);
			final Label bannerLabel = new Label("【重启生效】 " + controller.getPendingRestartBannerText(), warnStyle);
			bannerLabel.setWrap(true);
			banner.add(bannerLabel).expandX().fillX().minWidth(0f).left();
			banner.add(button("取消待切换", dangerButtonStyle, controller::cancelPendingSwitch, compact)).height(28f).spaceRight(0f);
			content.add(banner).growX().row();
			if (focused == players.size()) {
				focusedScrollTarget = banner;
			}
		}

		final Label infoNote = new Label("切换玩家将写入下次启动配置并在重启游戏后生效，当前档案与本局设置保持独立不串档。", mutedStyle);
		infoNote.setWrap(true);
		content.add(infoNote).growX().minWidth(0f).left().padBottom(6f).row();

		final String activeId = controller.getActivePlayerId();
		final String pendingId = controller.getPendingPlayerSwitchId();

		if (players.isEmpty()) {
			content.add(new Label("未找到可用玩家档案。", mutedStyle)).left().row();
			return;
		}
		for (int i = 0; i < players.size(); i++) {
			final String id = players.get(i);
			final boolean isActive = id.equals(activeId);
			final boolean isPending = id.equals(pendingId);
			final Table row = new Table();
			row.setBackground(whiteDrawable.tint(i == focused ? COLOR_ROW_FOCUSED_BG : COLOR_ROW_BG));
			row.pad(compact ? 6f : 8f, compact ? 8f : 10f, compact ? 6f : 8f, compact ? 8f : 10f);
			row.defaults().spaceRight(8f);

			final StringBuilder title = new StringBuilder(id);
			if (isActive) title.append("  [当前玩家]");
			if (isPending) title.append("  [下次启动生效]");
			final Label titleLbl = new Label(title.toString(), isPending ? warnStyle : (isActive ? successStyle : bodyStyle));
			titleLbl.setEllipsis(true);
			row.add(titleLbl).expandX().fillX().minWidth(0f).left();

			if (isPending) {
				row.add(button("取消待切换", dangerButtonStyle, controller::cancelPendingSwitch, compact)).height(28f).spaceRight(0f);
			} else if (isActive) {
				final TextButton currentBtn = button("当前使用中", compactButtonStyle, () -> {}, compact);
				currentBtn.setDisabled(true);
				row.add(currentBtn).height(28f).spaceRight(0f);
			} else {
				row.add(button("切换（重启生效）", primaryButtonStyle, () -> controller.requestSwitchToPlayer(id), compact)).height(28f).spaceRight(0f);
			}
			content.add(row).growX().row();
			if (i == focused) {
				focusedScrollTarget = row;
			}
		}
	}

	private TextButton button(String text, TextButton.TextButtonStyle style, Runnable action, boolean compact) {
		final TextButton btn = new TextButton(" " + text + " ", style);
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

	@Override
	public void dispose() {
		if (disposed) {
			return;
		}
		disposed = true;
		stage.dispose();
		font.dispose();
		pixel.dispose();
	}
}
