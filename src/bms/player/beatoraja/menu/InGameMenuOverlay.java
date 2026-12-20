package bms.player.beatoraja.menu;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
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
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Stack;
import bms.player.beatoraja.menu.MenuTheme.Symbol;
import static bms.player.beatoraja.menu.MenuTheme.*;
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

	private final MainController main;
	private final InGameMenuController controller;
	private final Stage stage;
	private final MenuTheme theme;
	private final Drawable dim, divider, activeStrip;
	private final TextButton.TextButtonStyle menuRow, leaveRow, focusedRow, focusedLeave;
	private final Table centeredWrapper;
	private final SkinSettingsPanel skinSettingsPanel;

	private final Matrix4 hudProjection = new Matrix4();
	private final GlyphLayout hudGlyphLayout = new GlyphLayout();
	private final Vector2 tmpScrollCoords = new Vector2();
	private final String[] abortLabels = new String[101];

	private ScrollPane activeScrollPane;
	private Actor focusedScrollTarget;
	private InGameMenuController.View lastBuiltView;
	private SystemSettingsController.Tab lastBuiltSystemTab;
	private boolean lastBuiltDraggable;
	private MenuInputMode lastBuiltMode;
	private int lastViewportWidth;
	private int lastViewportHeight;
	private boolean disposed;

	public InGameMenuOverlay(MainController main, InGameMenuController controller) {
		this.main = Objects.requireNonNull(main, "main");
		this.controller = Objects.requireNonNull(controller, "controller");
		stage = new Stage(new ScreenViewport());
		theme = createTheme(main);
		dim = theme.solid.tint(Color.valueOf("04081388"));
		divider = theme.solid.tint(RULE);
		activeStrip = theme.round(5, Color.valueOf("12393226"));
		menuRow = theme.button(theme.body, "1b2535", "2b3c53", "111d2e", TEXT);
		leaveRow = theme.button(theme.body, "1b2535", "402935", "331f2b", PINK);
		focusedRow = theme.button(theme.body, "20433f", "26514b", "162e2e", MINT);
		focusedLeave = theme.button(theme.body, "4e2d3b", "613340", "351f29", PINK);
		centeredWrapper = new Table();
		centeredWrapper.setFillParent(true);
		centeredWrapper.setVisible(false);
		stage.addActor(centeredWrapper);
		skinSettingsPanel = new SkinSettingsPanel(controller.getSkinSettingsController(), theme, () -> {
			controller.handleBackAction();
			rebuildIfNeeded(true);
		}, controller::closeMenu);
		Actor panel = skinSettingsPanel.getRootActor();
		panel.setVisible(false);
		stage.addActor(panel);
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

	static MenuTheme createTheme(MainController main) {
		Config config = main.getConfig();
		String face = config != null ? config.getSystemfontpath() : null;
		String[] fallbacks = discoverSystemCjkFallbackFonts();
		float scale = displayScale(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
		return new MenuTheme(createMenuFont(face, 17, fallbacks, scale), createMenuFont(face, 24, fallbacks, scale),
				createMenuFont(face, 14, fallbacks, scale));
	}

	MenuTheme theme() { return theme; }

	static float displayScale(int width, int height) {
		return Math.max(1f, Math.min(2.5f, Math.min(width / 1600f, height / 900f)));
	}

	private static BitmapFont createMenuFont(String path, int size, String[] fallbacks, float scale) {
		BitmapFont font = createMenuFont(path, Math.round(size * scale), fallbacks, size >= 22);
		if (scale > 1f) font.getData().setScale(1f / scale);
		return font;
	}

	private static BitmapFont createMenuFont(String path, int size, String[] fallbacks, boolean heading) {
		if (Gdx.files == null) return new BitmapFont();
		FreeTypeFontGenerator.FreeTypeFontParameter param = new FreeTypeFontGenerator.FreeTypeFontParameter();
		param.size = size;
		param.minFilter = param.magFilter = com.badlogic.gdx.graphics.Texture.TextureFilter.Linear;
		param.incremental = true;
		boolean bundled = path == null || path.isBlank() || path.replace('\\', '/').endsWith("VL-Gothic-Regular.ttf");
		// Use one typeface for both Latin and CJK where the stock game font lacks Chinese.
		if (bundled && fallbacks.length > 0) {
			String first = fallbacks[0];
			if (heading && first.endsWith("msyh.ttc")) {
				Path bold = Path.of(first).resolveSibling("msyhbd.ttc");
				if (Files.isReadable(bold)) first = bold.toString();
			}
			BitmapFont generated = loadFont(Gdx.files.absolute(first), param, fallbacks);
			if (generated != null) return generated;
		}
		if (path != null && !path.isBlank()) {
			BitmapFont generated = loadFont(Gdx.files.internal(path), param, fallbacks);
			if (generated != null) return generated;
		}
		if (!bundled && fallbacks.length > 0) {
			BitmapFont generated = loadFont(Gdx.files.absolute(fallbacks[0]), param, fallbacks);
			if (generated != null) return generated;
		}
		return new BitmapFont();
	}

	private static BitmapFont loadFont(com.badlogic.gdx.files.FileHandle file,
			FreeTypeFontGenerator.FreeTypeFontParameter param, String[] fallbacks) {
		try {
			return SystemFontFactory.createFont(file, param, fallbacks);
		} catch (RuntimeException e) {
			java.util.logging.Logger.getGlobal().warning("Cannot load menu font " + file + ": " + e.getMessage());
			return null;
		}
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
		ScreenViewport viewport = (ScreenViewport) stage.getViewport();
		viewport.setUnitsPerPixel(1f / displayScale(width, height));
		viewport.update(width, height, true);
		skinSettingsPanel.clampToViewport(viewport.getWorldWidth(), viewport.getWorldHeight());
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
			resize(w, h);
		}
		rebuildIfNeeded(false);
		stage.getViewport().apply();
		stage.act(Math.min(Gdx.graphics.getDeltaTime(), 1f / 30f));
		stage.draw();
	}

	/** The abort hint uses the game's hold tracker, including custom thresholds. */
	public void drawEscAbortProgress(float progress, long abortDurationMs) {
		if (disposed || Gdx.graphics == null || !(progress > 0f)) return;
		int w = Gdx.graphics.getWidth(), h = Gdx.graphics.getHeight();
		float scale = displayScale(w, h);
		w = Math.round(w / scale);
		h = Math.round(h / scale);
		if (w < 120 || h < 56) return;
		float fraction = Math.min(1f, progress);
		float barW = Math.min(300f, w - 40f);
		float x = Math.round((w - barW) / 2f), y = h - 58f;
		Batch batch = stage.getBatch();
		batch.setProjectionMatrix(hudProjection.setToOrtho2D(0, 0, w, h));
		int percent = Math.round(fraction * 100);
		if (abortLabels[percent] == null) abortLabels[percent] = "长按 ESC 中止本局    " + percent + "%";
		BitmapFont font = theme.small;
		batch.begin();
		try {
			batch.setColor(Color.WHITE);
			theme.panel.draw(batch, x, y, barW, 44f);
			font.setColor(TEXT);
			hudGlyphLayout.setText(font, abortLabels[percent]);
			font.draw(batch, hudGlyphLayout, Math.round((w - hudGlyphLayout.width) * .5f), y + 35f);
			batch.setColor(OUTLINE);
			theme.solid.draw(batch, x + 16f, y + 10f, barW - 32f, 4f);
			batch.setColor(PINK);
			theme.solid.draw(batch, x + 16f, y + 10f, (barW - 32f) * fraction, 4f);
		} finally {
			batch.setColor(Color.WHITE);
			batch.end();
		}
	}

	private void rebuildIfNeeded(boolean force) {
		final InGameMenuState menuState = main.getInGameMenuState();
		if (menuState == null || !menuState.isOpen()) {
			return;
		}
		final InGameMenuController.View view = controller.getCurrentView();
		final SystemSettingsController sys = controller.getSystemSettingsController();
		final SystemSettingsController.Tab currentSystemTab = view == InGameMenuController.View.SYSTEM_SETTINGS && sys != null
				? sys.getActiveTab() : null;
		final boolean draggable = menuState.isDraggablePanelActive();
		final MenuInputMode mode = menuState.getInputMode();
		final boolean dirty = controller.consumeDirty();
		final boolean focusChanged = controller.consumeFocusChanged();
		if (!force && !dirty && !focusChanged && view == lastBuiltView && currentSystemTab == lastBuiltSystemTab
				&& draggable == lastBuiltDraggable && mode == lastBuiltMode) {
			return;
		}
		final float savedScrollY = (activeScrollPane != null && view == lastBuiltView
				&& currentSystemTab == lastBuiltSystemTab && !draggable)
				? activeScrollPane.getScrollY() : 0f;

		lastBuiltView = view;
		lastBuiltSystemTab = currentSystemTab;
		lastBuiltDraggable = draggable;
		lastBuiltMode = mode;

		final Actor skinActor = skinSettingsPanel.getRootActor();
		if (draggable) {
			centeredWrapper.setVisible(false);
			centeredWrapper.clearChildren();
			activeScrollPane = null;
			focusedScrollTarget = null;
			skinSettingsPanel.rebuild();
			skinSettingsPanel.clampToViewport(stage.getWidth(), stage.getHeight());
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

	private void rebuildCenteredCard(InGameMenuController.View view, MenuInputMode mode,
			float restoreScrollY, boolean scrollToFocus) {
		centeredWrapper.clearChildren();
		centeredWrapper.setVisible(true);
		centeredWrapper.setBackground(mode == MenuInputMode.MODAL ? dim : null);
		focusedScrollTarget = null;
		float w = stage.getWidth(), h = stage.getHeight();
		boolean root = view == InGameMenuController.View.ROOT;
		boolean wide = view == InGameMenuController.View.PLAY_SETTINGS
				|| view == InGameMenuController.View.SYSTEM_SETTINGS;
		boolean shortScreen = h < 600;
		float cardW = Math.min(root ? 510f : wide ? 870f : 685f, w - 20f);
		float pad = shortScreen || cardW < 500 ? 12f : 20f;
		float innerW = cardW - pad * 2f - 2f;
		boolean compact = innerW < 755f;

		Table frame = new Table();
		frame.setBackground(theme.rim);
		frame.pad(1f);
		Table card = new Table();
		card.setBackground(theme.panel);
		card.pad(pad - 2f, pad, pad - 4f, pad);
		card.defaults().growX();
		float headH = shortScreen ? 46f : root ? 62f : 52f;
		card.add(header(view, innerW, shortScreen)).height(headH).spaceBottom(shortScreen ? 10f : 16f).row();

		Table content = new Table();
		content.top().left();
		// Reserve the scrollbar gutter on the long editors, not on the short home menu.
		content.defaults().width(innerW - (root ? 0f : 10f)).spaceBottom(shortScreen ? 4f : 6f);
		switch (view) {
			case ROOT, SKIN_SETTINGS -> buildRootBody(content, shortScreen);
			case LIBRARY -> buildLibraryBody(content, shortScreen);
			case PLAY_SETTINGS -> buildPlaySettingsBody(content, compact);
			case PRESETS -> buildPresetsBody(content, innerW < 550);
			case SYSTEM_SETTINGS -> buildSystemSettingsBody(content, compact);
			case PLAYER_PROFILE -> buildPlayerProfileBody(content, innerW < 550);
		}
		ScrollPane scroll = new ScrollPane(content, theme.scroll);
		scroll.setScrollingDisabled(true, false);
		scroll.setFadeScrollBars(false);
		scroll.setOverscroll(false, false);
		scroll.setSmoothScrolling(false);
		if (root) scroll.setScrollbarsOnTop(true);
		activeScrollPane = scroll;
		stage.setScrollFocus(scroll);

		Table footer = footer(view, mode, innerW);
		footer.setWidth(innerW);
		footer.validate();
		float footH = Math.max(27, footer.getPrefHeight());
		float chrome = 2 * pad - 4f + headH + footH + (shortScreen ? 20f : 32f);
		float bodyMaxH = Math.max(94f, Math.min(h - (shortScreen ? 20f : 48f), 820f) - chrome);
		float bodyH = wide ? bodyMaxH : Math.min(bodyMaxH, content.getPrefHeight());
		card.add(scroll).height(bodyH).spaceBottom(shortScreen ? 10f : 16f).row();
		card.add(footer).minWidth(0).height(footH).row();
		frame.add(card).width(cardW - 2f);
		Table shade = new Table();
		shade.pad(8, 0, 0, 0);
		Table base = new Table();
		base.setBackground(theme.shadow);
		shade.add(base).grow();
		shade.setTouchable(com.badlogic.gdx.scenes.scene2d.Touchable.disabled);
		Table front = new Table();
		front.add(frame).grow().padBottom(8);
		centeredWrapper.center().add(new Stack(shade, front)).width(cardW).height(bodyH + chrome + 8);
		centeredWrapper.validate();
		scroll.validate();
		if (scrollToFocus && focusedScrollTarget != null) {
			if (controller.getFocusedIndex() == 0) {
				scroll.setScrollY(0f);
			} else {
				tmpScrollCoords.setZero();
				focusedScrollTarget.localToAscendantCoordinates(content, tmpScrollCoords);
				scroll.scrollTo(0, tmpScrollCoords.y, focusedScrollTarget.getWidth(),
						focusedScrollTarget.getHeight(), false, true);
			}
			scroll.updateVisualScroll();
		} else if (restoreScrollY > 0) {
			scroll.setScrollY(restoreScrollY);
			scroll.updateVisualScroll();
		}
	}

	private Table header(InGameMenuController.View view, float width, boolean tight) {
		boolean root = view == InGameMenuController.View.ROOT;
		Table h = new Table();
		h.defaults().left();
		if (!root) {
			h.add(symbolButton(Symbol.BACK, "返回菜单", () -> controller.openView(InGameMenuController.View.ROOT)))
					.size(34).spaceRight(14f);
		}
		Table copy = new Table();
		copy.defaults().left();
		String name = root ? (lastBuiltMode == MenuInputMode.LIVE_PLAY_MENU ? "游戏菜单" : controller.getScreenTitle()) : view.title();
		copy.add(truncate(name, theme.title)).growX().minWidth(0).row();
		String player = controller.getActivePlayerId();
		boolean compactHeaderInfo = view == InGameMenuController.View.PLAY_SETTINGS
				|| view == InGameMenuController.View.SYSTEM_SETTINGS;
		String info = compactHeaderInfo ? player : modeLabel() + "   /   " + player;
		boolean pendingSwitch = controller.isPendingRestartSwitch();
		SystemSettingsController sys = view == InGameMenuController.View.SYSTEM_SETTINGS
				? controller.getSystemSettingsController() : null;
		boolean pendingSys = sys != null && sys.hasPendingRestartSettings();
		boolean highlightHint = pendingSwitch || pendingSys;
		if (pendingSwitch && pendingSys) {
			info += "    →    " + controller.getPendingPlayerSwitchId() + "  ·  含待重启系统设置  ·  重启生效";
		} else if (pendingSwitch) {
			info += "    →    " + controller.getPendingPlayerSwitchId() + "  ·  重启生效";
		} else if (pendingSys) {
			info += "    ·    有待重启系统设置";
		}
		copy.add(truncate(info, highlightHint ? theme.hint : theme.faint))
				.growX().minWidth(0).padTop(tight ? 2f : 5f);
		h.add(copy).minWidth(0f).growX();
		if (root && width >= 430 && !controller.isPendingRestartSwitch()) {
			h.add(theme.waveform()).width(width * .40f).height(tight ? 38f : 48f).padRight(16f);
		}
		h.add(symbolButton(Symbol.CLOSE, "关闭菜单", controller::closeMenu)).size(34f);
		return h;
	}

	private String modeLabel() {
		return switch (controller.getActiveMode()) {
			case BEAT_5K -> "5K";
			case BEAT_7K -> "SP  7K";
			case BEAT_10K -> "10K";
			case BEAT_14K -> "DP  14K";
			case POPN_5K -> "PMS  5K";
			case POPN_9K -> "PMS  9K";
			case KEYBOARD_24K -> "24K";
			case KEYBOARD_24K_DOUBLE -> "48K";
		};
	}

	private TextButton symbolButton(Symbol symbol, String name, Runnable action) {
		TextButton button = button("", theme.quiet, action, true);
		button.setName(name);
		button.clearChildren();
		button.add(theme.icon(symbol, TEXT)).size(18f);
		return button;
	}

	private Table footer(InGameMenuController.View view, MenuInputMode mode, float width) {
		Table footer = new Table();
		footer.left();
		String status = controller.getStatusMessage();
		boolean statusError = controller.isStatusError();
		if (view == InGameMenuController.View.SYSTEM_SETTINGS) {
			SystemSettingsController sys = controller.getSystemSettingsController();
			if (sys != null && sys.getStatusMessage() != null && !sys.getStatusMessage().isBlank()) {
				status = sys.getStatusMessage();
				statusError = sys.isStatusError();
			}
		}
		if (status != null && !status.isBlank()) {
			Label label = new Label(status, statusError ? theme.error : theme.accent);
			label.setWrap(true);
			label.setWidth(width);
			footer.add(label).width(width).maxHeight(theme.small.getLineHeight() * 3f).left();
		} else if (mode == MenuInputMode.LIVE_PLAY_MENU) {
			footer.add(theme.icon(Symbol.SOUND, MINT)).size(18f).spaceRight(8f);
			footer.add(new Label("乐曲播放中", theme.accent));
			footer.add().expandX();
			if (view == InGameMenuController.View.ROOT) {
				footer.add(new Label("打歌按键仍可使用", theme.faint));
			} else {
				footer.add(theme.badge("ESC", theme.secondary, theme.keycap));
				footer.add(new Label("返回", theme.secondary)).padLeft(7);
			}
		} else {
			footer.add(theme.badge(controller.isAdjustMode() ? "← →" : "↑ ↓", theme.secondary, theme.keycap));
			footer.add(new Label(controller.isAdjustMode() ? "调节" : "选择", theme.faint)).padLeft(6);
			footer.add().expandX();
			footer.add(theme.badge("白键", theme.secondary, theme.keycap));
			footer.add(new Label("确认", theme.faint)).padLeft(6).spaceRight(14);
			footer.add(theme.badge("黑键", theme.secondary, theme.keycap));
			footer.add(new Label("返回", theme.faint)).padLeft(6);
		}
		return footer;
	}

	private void buildRootBody(Table content, boolean tight) {
		List<InGameMenuController.RootAction> actions = controller.getRootActions();
		int focused = controller.getFocusedIndex();
		for (int i = 0; i < actions.size(); i++) {
			var a = actions.get(i);
			boolean selected = i == focused;
			boolean first = a.id() == InGameMenuController.RootActionId.RESUME;
			boolean leave = a.id() == InGameMenuController.RootActionId.QUIT_GAME
					|| a.id() == InGameMenuController.RootActionId.ABORT_PLAY;
			Symbol symbol = switch (a.id()) {
				case RESUME -> Symbol.PLAY;
				case RESTART_PLAY -> Symbol.RETRY;
				case ABORT_PLAY -> Symbol.STOP;
				case LIBRARY -> Symbol.PRESET;
				case PLAY_SETTINGS -> Symbol.MIXER;
				case SKIN_SETTINGS -> Symbol.LAYERS;
				case PRESETS -> Symbol.PRESET;
				case HOTKEY_SETTINGS -> Symbol.KEYS;
				case SYSTEM_SETTINGS -> Symbol.SYSTEM;
				case PLAYER_PROFILE -> Symbol.USER;
				case QUIT_GAME -> Symbol.POWER;
			};
			boolean hero = first && selected;
			var style = hero ? theme.primary : leave ? (selected ? focusedLeave : leaveRow)
					: selected ? focusedRow : menuRow;
			Color iconColor = !a.enabled() ? MUTED : hero ? INK : leave ? PINK : selected ? MINT : SOFT;
			String label = switch (a.id()) {
				case ABORT_PLAY -> "返回选曲";
				case PRESETS -> "自定义预设";
				default -> a.label();
			};
			TextButton btn = button(label, style, () -> controller.executeRootAction(a.id()), tight);
			btn.setName(a.id().name());
			btn.setDisabled(!a.enabled());
			Label text = btn.getLabel();
			text.setAlignment(Align.left);
			text.setEllipsis(true);
			btn.clearChildren();
			btn.pad(0, tight ? 13 : 17, 0, tight ? 12 : 16);
			btn.add(theme.icon(symbol, iconColor)).size(22f).spaceRight(14f);
			btn.add(text).growX().minWidth(0).left();
			if (first) {
				btn.add(theme.badge("ESC", hero ? new Label.LabelStyle(theme.small, INK) : theme.secondary,
						hero ? activeStrip : theme.keycap));
			} else if (!a.enabled()) {
				btn.add(truncate("暂不可用", theme.faint)).maxWidth(96);
			} else if (leave && a.id() == InGameMenuController.RootActionId.ABORT_PLAY) {
				btn.add(new Label("长按 ESC", theme.faint));
			} else if (!leave && symbol != Symbol.RETRY) {
				btn.add(theme.icon(Symbol.NEXT, selected ? MINT : MUTED)).size(17f);
			}
			boolean separate = symbol == Symbol.MIXER || symbol == Symbol.POWER;
			content.add(btn).height(tight ? 38f : first ? 54f : 48f).padTop(separate ? (tight ? 4f : 9f) : 0f).row();
			if (selected) focusedScrollTarget = btn;
		}
	}

	private void buildLibraryBody(Table content, boolean tight) {
		List<InGameMenuController.LibraryAction> actions = controller.getLibraryActions();
		int focused = controller.getFocusedIndex();
		for (int i = 0; i < actions.size(); i++) {
			var a = actions.get(i);
			boolean selected = i == focused;
			Symbol symbol = switch (a.id()) {
				case SORT_RECENT_PLAYED, CYCLE_SORT -> Symbol.MIXER;
				case LOOKUP_TABLES_AND_COURSES -> Symbol.LAYERS;
				case SCAN_ALL_SONGS, REFRESH_CURRENT_TABLE -> Symbol.RETRY;
			};
			var style = selected ? focusedRow : menuRow;
			Color iconColor = !a.enabled() ? MUTED : selected ? MINT : SOFT;
			TextButton btn = button(a.label(), style, () -> controller.executeLibraryAction(a.id()), tight);
			btn.setName(a.id().name());
			btn.setDisabled(!a.enabled());
			Label text = btn.getLabel();
			text.setAlignment(Align.left);
			text.setEllipsis(true);
			btn.clearChildren();
			btn.pad(0, tight ? 13 : 17, 0, tight ? 12 : 16);
			btn.add(theme.icon(symbol, iconColor)).size(22f).spaceRight(14f);
			btn.add(text).growX().minWidth(0).left();
			if (a.hint() != null && !a.hint().isBlank()) {
				Label hint = truncate(a.hint(), a.enabled() ? (selected ? theme.accent : theme.secondary) : theme.faint);
				hint.setAlignment(Align.right);
				btn.add(hint).maxWidth(tight ? 180f : 260f).padLeft(10f);
			} else if (!a.enabled()) {
				btn.add(truncate("暂不可用", theme.faint)).maxWidth(96f).padLeft(10f);
			}
			content.add(btn).height(tight ? 40f : 48f).row();
			if (selected) focusedScrollTarget = btn;
		}
	}
	private void buildPlaySettingsBody(Table content, boolean compact) {
		Table controls = new Table();
		controls.setBackground(theme.section);
		controls.pad(10f, 12f, 10f, 12f);
		Table line = new Table();
		line.defaults().height(29f).spaceRight(7f);
		if (!controller.isModeLocked()) {
			line.add(button("<", theme.quiet, () -> controller.stepSelectedMode(-1), true)).width(30);
		}
		line.add(new Label(modeLabel(), theme.normal));
		if (!controller.isModeLocked()) {
			line.add(button(">", theme.quiet, () -> controller.stepSelectedMode(1), true)).width(30);
		}
		line.add().expandX();
		boolean skin = controller.isSkinOverrideEnabled();
		TextButton toggle = button(skin ? "单皮肤覆盖  开" : "单皮肤覆盖  关",
				skin ? theme.focusAction : theme.quiet, () -> controller.setSkinOverrideEnabled(!skin), true);
		toggle.setDisabled(controller.getActiveSkinPath() == null);
		line.add(toggle);
		line.add(button("撤销本局", theme.quiet, controller::undoAllSession, true)).spaceRight(0);
		controls.add(line).growX().row();

		Table scope = new Table();
		scope.defaults().height(29f).spaceRight(8f);
		scope.add(new Label("默认保存", theme.faint));
		scope.add(button(InGameMenuController.formatDefaultSaveTarget(controller.getDefaultSaveTarget()),
				theme.quiet, () -> controller.cycleDefaultSaveTarget(1), true));
		scope.add(new Label("编辑目标", theme.faint)).padLeft(10);
		scope.add(button(InGameMenuController.formatExplicitEditTarget(controller.getExplicitEditTarget()),
				theme.focusAction, () -> controller.cycleExplicitEditTarget(1), true));
		scope.add().expandX();
		controls.add(scope).growX().padTop(6f);
		content.add(controls).row();

		int idx = 0;
		for (var group : InGameMenuController.SettingGroup.values()) {
			Table heading = new Table();
			heading.add(new Label(group.label(), theme.accent)).left().spaceRight(12);
			heading.add(new Image(divider)).growX().height(1);
			content.add(heading).padTop(8f).padBottom(2f).row();
			for (var row : controller.getSettingRows(group)) {
				boolean focused = idx++ == controller.getFocusedIndex();
				boolean editable = row.isEditableAtTarget();
				Table item = new Table();
				item.setBackground(focused ? theme.selected : theme.row);
				item.pad(8f, 12f, 8f, 10f);
				String target = editable ? InGameMenuController.tierLabel(row.saveTarget())
						: controller.getExplicitEditTarget() == SettingTier.SKIN && row.key().allows(SettingTier.SKIN)
								? "需开启单皮肤覆盖" : "仅支持" + InGameMenuController.allowedTiersLabel(row.key());
				String source = InGameMenuController.tierLabel(row.sourceTier());
				String meta = (editable && source.equals(target) ? source + "设置" :
						"来自" + source + "   ·   " + (editable ? "保存到" : "") + target)
						+ "   ·   " + InGameMenuController.timingLabel(row.applyTiming());
				Label name = truncate(row.label(), focused ? theme.emphasis : theme.normal);
				Label detail = truncate(meta, !editable || row.hasSessionOverride() ? theme.hint : theme.faint);
				Table info = new Table();
				info.add(name).growX().minWidth(0).left().row();
				Table actions = new Table();
				actions.defaults().spaceRight(5f).height(27f);
				if (row.hasSessionOverride()) {
					actions.add(button("撤销本次", theme.quiet, () -> controller.undoSession(row.key()), true));
				}
				TextButton follow = button("恢复跟随", theme.link, () -> controller.resetToInherit(row.key()), true);
				TextButton reset = button("恢复默认", theme.link, () -> controller.resetToDefault(row.key()), true);
				follow.setDisabled(!editable);
				reset.setDisabled(!editable);
				actions.add(follow);
				actions.add(reset).spaceRight(0);
				Table value = new Table();
				value.defaults().spaceRight(5f);
				addValueControls(value, row, editable, compact);
				if (compact) {
					item.add(info).growX().minWidth(0);
					item.add(value).right().row();
					Table bottom = new Table();
					bottom.add(detail).minWidth(0).growX();
					bottom.add(actions).right();
					item.add(bottom).colspan(2).growX().padTop(4f).row();
				} else {
					info.add(detail).growX().minWidth(0).left().padTop(4f);
					item.add(info).growX().minWidth(0);
					item.add(value).right().padLeft(8f);
					item.add(actions).right().minWidth(166f).padLeft(10f);
				}
				content.add(item).row();
				if (focused) focusedScrollTarget = item;
			}
		}
	}

	private void addValueControls(Table group, InGameMenuController.SettingRow row, boolean editable, boolean compact) {
		final float height = compact ? 28 : 31;
		if (row.key().type() == PlaySettingKey.Type.BOOL) {
			boolean on = Boolean.TRUE.equals(row.effectiveValue());
			TextButton toggle = button(on ? "开" : "关", on ? theme.focusAction : theme.quiet,
					() -> controller.toggleSetting(row.key()), true);
			toggle.setDisabled(!editable);
			group.add(toggle).width(64).height(height);
			return;
		}
		TextButton minus = button("-", theme.quiet, () -> controller.stepSetting(row.key(), -1), true);
		TextButton plus = button("+", theme.quiet, () -> controller.stepSetting(row.key(), 1), true);
		minus.setDisabled(!editable);
		plus.setDisabled(!editable);
		Label val = truncate(row.formattedValue(), editable ? theme.normal : theme.faint);
		val.setAlignment(Align.center);
		group.add(minus).size(31, height);
		group.add(val).width(compact ? 92 : 102);
		group.add(plus).size(31, height).spaceRight(0);
	}

	private void buildPresetsBody(Table content, boolean compact) {
		Table target = new Table();
		target.add(new Label("应用到", theme.faint)).spaceRight(10);
		target.add(button(InGameMenuController.tierLabel(controller.getPresetApplyTarget()),
				theme.focusAction, () -> controller.cyclePresetApplyTarget(1), true)).height(30);
		target.add().expandX();
		content.add(target).padBottom(6).row();

		int i = 0;
		for (var row : controller.getPresetRows()) {
			boolean selected = i++ == controller.getFocusedIndex();
			Table card = new Table();
			card.setBackground(selected ? theme.selected : theme.row);
			card.pad(14);
			Table info = new Table();
			info.add(truncate(row.name(), selected ? theme.emphasis : theme.normal)).growX().minWidth(0).row();
			String summary = row.empty() ? "尚未保存" : row.summary();
			info.add(truncate(summary, theme.faint)).growX().minWidth(0).padTop(5);
			Table actions = new Table();
			actions.defaults().spaceRight(6f).height(30f);
			actions.add(button("保存当前", theme.quiet, () -> controller.savePreset(row.slot()), true));
			TextButton apply = button("应用", theme.focusAction,
					() -> controller.applyPreset(row.slot(), controller.getPresetApplyTarget()), true);
			apply.setDisabled(row.empty());
			actions.add(apply);
			TextButton clear = button("清空", theme.danger, () -> controller.clearPreset(row.slot()), true);
			clear.setDisabled(row.empty());
			actions.add(clear).spaceRight(0f);
			card.add(info).growX().minWidth(0);
			if (compact) card.row();
			card.add(actions).right().padTop(compact ? 8 : 0);
			content.add(card).row();
			if (selected) focusedScrollTarget = card;
		}
	}

	private void buildSystemSettingsBody(Table content, boolean compact) {
		final SystemSettingsController sys = controller.getSystemSettingsController();
		if (sys == null) {
			content.add(new Label("系统设置未就绪", theme.faint)).row();
			return;
		}
		if (sys.hasPendingRestartSettings()) {
			List<String> pendingItems = sys.getPendingRestartSummary();
			String summaryText = pendingItems.isEmpty()
					? "部分系统设置将在下次重启游戏后生效"
					: pendingItems.size() + " 项待重启生效：" + String.join(" / ", pendingItems);
			Table banner = new Table();
			banner.setBackground(theme.banner);
			banner.pad(8f, 12f, 8f, 10f);
			Label copy = new Label(summaryText, theme.hint);
			copy.setWrap(true);
			banner.add(copy).expandX().fillX().minWidth(0).padRight(8f);
			banner.add(button("撤销待重启", theme.quiet, () -> {
				sys.revertPendingRestartSettings();
				controller.markDirty();
			}, true)).height(29f);
			content.add(banner).row();
		}

		Table tabs = new Table();
		tabs.setBackground(theme.section);
		tabs.pad(6f, 8f, 6f, 8f);
		SystemSettingsController.Tab activeTab = sys.getActiveTab();
		SystemSettingsController.Tab[] allTabs = SystemSettingsController.Tab.values();
		for (int i = 0; i < allTabs.length; i++) {
			final SystemSettingsController.Tab tab = allTabs[i];
			boolean active = tab == activeTab;
			TextButton tabBtn = button(tab.label(), active ? theme.focusAction : theme.quiet,
					() -> controller.selectSystemSettingsTab(tab), true);
			tabBtn.setName("SYSTEM_TAB_" + tab.name());
			tabBtn.getLabel().setEllipsis(true);
			tabs.add(tabBtn).uniformX().fillX().minWidth(0).height(compact ? 30f : 33f)
					.spaceRight(i + 1 < allTabs.length ? 6f : 0f);
		}
		content.add(tabs).row();

		List<SystemSettingsController.SettingRow> rows = sys.getActiveRows();
		if (rows.isEmpty()) {
			content.add(new Label("当前分类下没有可显示的系统设置", theme.faint)).padTop(8f).row();
			return;
		}

		int idx = 0;
		for (var row : rows) {
			boolean focused = idx++ == controller.getFocusedIndex();
			Table item = new Table();
			item.setBackground(focused ? theme.selected : theme.row);
			item.pad(8f, 12f, 8f, 10f);

			Label name = truncate(row.label(), focused ? theme.emphasis : theme.normal);
			Table metaLine = new Table();
			metaLine.left();
			metaLine.add(new Label(row.timing().label(), timingStyle(row.timing()))).left();
			if (row.pendingRestart()) {
				metaLine.add(theme.badge("待重启", theme.hint, theme.keycap)).padLeft(7f);
			}
			if (row.hint() != null && !row.hint().isBlank()) {
				metaLine.add(truncate("·   " + row.hint(), theme.faint)).growX().minWidth(0).left().padLeft(7f);
			}

			Table controls = new Table();
			controls.defaults().spaceRight(compact ? 4f : 5f);
			addSystemRowControls(controls, sys, row, focused, compact);

			if (compact) {
				item.add(name).growX().minWidth(0).left();
				item.add(controls).right().padLeft(6f).row();
				item.add(metaLine).colspan(2).growX().minWidth(0).left().padTop(4f).row();
			} else {
				Table info = new Table();
				info.left();
				info.add(name).growX().minWidth(0).left().row();
				info.add(metaLine).growX().minWidth(0).left().padTop(4f);
				item.add(info).growX().minWidth(0);
				item.add(controls).right().padLeft(10f);
			}
			content.add(item).row();
			if (focused) focusedScrollTarget = item;
		}
	}

	private void addSystemRowControls(Table group, SystemSettingsController sys,
			SystemSettingsController.SettingRow row, boolean focused, boolean compact) {
		final float height = compact ? 28f : 31f;
		final boolean enabled = row.enabled();
		final Label.LabelStyle valStyle = !enabled ? theme.faint
				: (focused && controller.isAdjustMode() ? theme.accent : theme.normal);
		switch (row.kind()) {
			case TOGGLE -> {
				boolean on = "开".equals(row.formattedValue());
				TextButton toggle = button(row.formattedValue(), on ? theme.focusAction : theme.quiet, () -> {
					sys.activate(row.id());
					controller.markDirty();
				}, true);
				toggle.setName("SYS_" + row.id().name());
				toggle.setDisabled(!enabled);
				group.add(toggle).width(compact ? 64f : 72f).height(height).spaceRight(0f);
			}
			case CHOICE -> {
				TextButton minus = button("-", theme.quiet, () -> {
					sys.step(row.id(), -1);
					controller.markDirty();
				}, true);
				TextButton plus = button("+", theme.quiet, () -> {
					sys.step(row.id(), 1);
					controller.markDirty();
				}, true);
				minus.setDisabled(!enabled);
				plus.setDisabled(!enabled);
				Label val = truncate(row.formattedValue(), valStyle);
				val.setAlignment(Align.center);
				group.add(minus).size(30f, height);
				group.add(val).width(compact ? 124f : 168f);
				group.add(plus).size(30f, height).spaceRight(0f);
			}
			case STEPPER -> {
				boolean fine = !compact && hasFineStep(row.id());
				if (fine) {
					TextButton coarseMinus = button("<<", theme.quiet, () -> {
						sys.step(row.id(), -1);
						controller.markDirty();
					}, true);
					TextButton fineMinus = button("-", theme.quiet, () -> {
						sys.stepFine(row.id(), -1);
						controller.markDirty();
					}, true);
					TextButton finePlus = button("+", theme.quiet, () -> {
						sys.stepFine(row.id(), 1);
						controller.markDirty();
					}, true);
					TextButton coarsePlus = button(">>", theme.quiet, () -> {
						sys.step(row.id(), 1);
						controller.markDirty();
					}, true);
					coarseMinus.setDisabled(!enabled);
					fineMinus.setDisabled(!enabled);
					finePlus.setDisabled(!enabled);
					coarsePlus.setDisabled(!enabled);
					Label val = truncate(row.formattedValue(), valStyle);
					val.setAlignment(Align.center);
					group.add(coarseMinus).size(32f, height);
					group.add(fineMinus).size(28f, height);
					group.add(val).width(104f);
					group.add(finePlus).size(28f, height);
					group.add(coarsePlus).size(32f, height).spaceRight(0f);
				} else {
					TextButton minus = button("-", theme.quiet, () -> {
						sys.step(row.id(), -1);
						controller.markDirty();
					}, true);
					TextButton plus = button("+", theme.quiet, () -> {
						sys.step(row.id(), 1);
						controller.markDirty();
					}, true);
					minus.setDisabled(!enabled);
					plus.setDisabled(!enabled);
					Label val = truncate(row.formattedValue(), valStyle);
					val.setAlignment(Align.center);
					group.add(minus).size(30f, height);
					group.add(val).width(compact ? 104f : 116f);
					group.add(plus).size(30f, height).spaceRight(0f);
				}
			}
			case ACTION -> {
				TextButton actionBtn = button(row.formattedValue(), enabled ? theme.primary : theme.quiet, () -> {
					sys.activate(row.id());
					controller.markDirty();
				}, true);
				actionBtn.setName("SYS_" + row.id().name());
				actionBtn.setDisabled(!enabled);
				group.add(actionBtn).minWidth(compact ? 108f : 128f).height(height).spaceRight(0f);
			}
			case INFO -> {
				Label val = truncate(row.formattedValue(), theme.secondary);
				val.setAlignment(Align.right);
				group.add(val).width(compact ? 170f : 240f).right().spaceRight(0f);
			}
		}
	}

	private Label.LabelStyle timingStyle(SystemSettingsController.Timing timing) {
		if (timing == null) {
			return theme.faint;
		}
		return switch (timing) {
			case IMMEDIATE -> theme.accent;
			case NEXT_VOICE, NEXT_SONG, NEXT_SCREEN -> theme.secondary;
			case RESTART_REQUIRED -> theme.hint;
			case READ_ONLY -> theme.faint;
		};
	}

	private static boolean hasFineStep(SystemSettingsController.SettingId id) {
		return id == SystemSettingsController.SettingId.MAX_FPS
				|| id == SystemSettingsController.SettingId.SCROLL_DURATION_LOW
				|| id == SystemSettingsController.SettingId.SCROLL_DURATION_HIGH;
	}

	private void buildPlayerProfileBody(Table content, boolean compact) {
		List<String> players = controller.getAvailablePlayerIds();
		int focused = controller.getFocusedIndex();
		String activeId = controller.getActivePlayerId();
		String pendingId = controller.getPendingPlayerSwitchId();
		if (controller.isPendingRestartSwitch()) {
			Table banner = new Table();
			banner.setBackground(theme.banner);
			banner.pad(10f, 12f, 10f, 10f);
			Label copy = new Label(activeId + "  →  " + pendingId + "    重启后生效", theme.hint);
			copy.setWrap(true);
			banner.add(copy).expandX().fillX().minWidth(0).padRight(8);
			banner.add(button("取消待切换", theme.quiet, controller::cancelPendingSwitch, true)).height(30);
			content.add(banner).row();
			if (focused == players.size()) focusedScrollTarget = banner;
		} else {
			content.add(truncate("切换玩家将在下次启动游戏时生效。", theme.secondary)).padBottom(8).row();
		}
		if (players.isEmpty()) {
			content.add(new Label("没有可用的玩家档案", theme.faint)).row();
			return;
		}
		for (int i = 0; i < players.size(); i++) {
			String id = players.get(i);
			boolean isActive = id.equals(activeId), isPending = id.equals(pendingId);
			Table row = new Table();
			row.setBackground(i == focused ? theme.selected : theme.row);
			row.pad(11f, 14f, 11f, 12f);
			row.add(theme.icon(Symbol.USER, i == focused ? MINT : MUTED)).size(22f).spaceRight(12);
			row.add(truncate(id, theme.normal)).growX().minWidth(0);
			if (isPending || isActive) {
				row.add(new Label(isPending ? "下次启动" : "当前玩家", isPending ? theme.hint : theme.accent)).height(32);
			} else {
				row.add(button("切换玩家", theme.quiet, () -> controller.requestSwitchToPlayer(id), true)).height(32);
			}
			content.add(row).row();
			if (i == focused) focusedScrollTarget = row;
		}
	}

	private TextButton button(String text, TextButton.TextButtonStyle style, Runnable action, boolean compact) {
		TextButton btn = new TextButton(text, style);
		btn.pad(0f, compact ? 8f : 12f, 0f, compact ? 8f : 12f);
		btn.addListener(new ChangeListener() {
			@Override public void changed(ChangeEvent event, Actor actor) {
				if (!btn.isDisabled()) action.run();
			}
		});
		return btn;
	}

	@Override public void dispose() {
		if (disposed) return;
		disposed = true;
		stage.dispose();
		theme.dispose();
	}
}
