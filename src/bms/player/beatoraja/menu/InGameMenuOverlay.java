package bms.player.beatoraja.menu;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.InputListener;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Stack;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.viewport.ScreenViewport;

import bms.model.Mode;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayConfig;
import bms.player.beatoraja.PlaySide;
import bms.player.beatoraja.menu.MenuTheme.Symbol;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import bms.player.beatoraja.play.PlayProvenance;
import bms.player.beatoraja.skin.SystemFontFactory;

import static bms.player.beatoraja.menu.MenuTheme.truncate;

/**
 * Render-thread LibGDX Scene2D overlay for the unified native ESC Settings Center and ESC
 * long-press abort HUD.
 *
 * <p>Architecture (Phase 7F):
 * <ul>
 *   <li>Dual-column dark settings center (left category sidebar + right header, fixed-height
 *       external alert bar, scrollable content, and footer). In
 *       {@link MenuInputMode#LIVE_PLAY_MENU} no full-screen dimmer is drawn so the live chart
 *       remains clearly visible behind and around the shell.</li>
 *   <li>Zero-jump reactive refresh: structural changes rebuild the tree once, while value edits,
 *       focus changes, banners, and status updates run strictly in-place via
 *       {@link #inPlaceUpdaters} and a fixed-height ({@code 38px}) external alert bar so
 *       {@code ScrollPane} scroll position and widget coordinates never drift ({@code 0.0px}).</li>
 *   <li>Skin Settings hides the centered shell and displays ONLY the floating draggable
 *       {@link SkinSettingsPanel} without blocking the playfield.</li>
 * </ul>
 */
public final class InGameMenuOverlay implements Disposable {

	private static final float ALERT_BAR_HEIGHT = 38f;

	private record StructuralKey(
			InGameMenuController.View view,
			SystemSettingsController.Tab systemTab,
			Mode rtMode,
			int rtSide,
			int visualDeckSide,
			RandomTrainerConfig.ArrangementMode rtArrangementMode,
			boolean rtIncludeScratch,
			boolean rtGroup,
			boolean rtLockRandom,
			boolean rtStoredMismatch,
			int rtRecentCount,
			Mode playMode,
			int viewportW,
			int viewportH,
			MenuInputMode menuInputMode,
			boolean draggable,
			boolean lightTheme,
			MenuI18n.UiLanguage uiLanguage,
			String menuLangPref,
			String selectedModId,
			long modSessionEpoch,
			int modCount,
			int playRowCount,
			int sysRowCount,
			int playerCount,
			int libActionCount,
			int rootActionCount) {
		boolean matchesLightweight(
				InGameMenuController.View view,
				SystemSettingsController.Tab systemTab,
				Mode rtMode,
				int rtSide,
				int visualDeckSide,
				RandomTrainerConfig.ArrangementMode rtArrangementMode,
				boolean rtIncludeScratch,
				boolean rtGroup,
				boolean rtLockRandom,
				Mode playMode,
				int viewportW,
				int viewportH,
				MenuInputMode inputMode,
				boolean draggable,
				boolean lightTheme,
				MenuI18n.UiLanguage uiLanguage,
				String menuLangPref,
				String selectedModId,
				long modSessionEpoch) {
			return this.view == view
					&& this.systemTab == systemTab
					&& this.rtMode == rtMode
					&& this.rtSide == rtSide
					&& this.visualDeckSide == visualDeckSide
					&& this.rtArrangementMode == rtArrangementMode
					&& this.rtIncludeScratch == rtIncludeScratch
					&& this.rtGroup == rtGroup
					&& this.rtLockRandom == rtLockRandom
					&& this.playMode == playMode
					&& this.viewportW == viewportW
					&& this.viewportH == viewportH
					&& this.menuInputMode == inputMode
					&& this.draggable == draggable
					&& this.lightTheme == lightTheme
					&& this.uiLanguage == uiLanguage
					&& Objects.equals(this.menuLangPref, menuLangPref)
					&& Objects.equals(this.selectedModId, selectedModId)
					&& this.modSessionEpoch == modSessionEpoch;
		}
	}

	private record AlertSnapshot(int kind, String message, String buttonLabel, String buttonName) {
	}

	private final MainController main;
	private final InGameMenuController controller;
	private final Stage stage;
	private final MenuTheme darkTheme;
	private final MenuTheme lightTheme;
	private MenuTheme theme;
	private Drawable dim, divider, activeStrip, transparent;
	private TextButton.TextButtonStyle leaveRow, focusedRow, focusedRowCompact, focusedLeave;
	private final Table centeredWrapper;
	private final SkinSettingsPanel skinSettingsPanel;

	private final Matrix4 hudProjection = new Matrix4();
	private final GlyphLayout hudGlyphLayout = new GlyphLayout();
	private final Vector2 tmpScrollCoords = new Vector2();
	private final String[] abortLabels = new String[101];
	private MenuI18n.UiLanguage abortLabelsLanguage;

	private final List<Runnable> inPlaceUpdaters = new ArrayList<>();
	private ScrollPane activeScrollPane;
	private Table activeContentTable;
	private Table alertBar;
	private AlertSnapshot lastAlertSnapshot;
	private Actor focusedScrollTarget;
	private MenuWidgets.KeyDeckWidget activeKeyDeck;
	private String cachedModId;
	private long cachedModEpoch = Long.MIN_VALUE;
	private ModMenuRegistry.ModStateSnapshot cachedModState;
	private String modInlineStatus;
	private boolean modInlineStatusError;
	private String pendingConfirmActionKey;
	private StructuralKey lastStructuralKey;
	private MainState lastBuiltScreen;
	private int lastViewportWidth;
	private int lastViewportHeight;
	private boolean disposed;

	public InGameMenuOverlay(MainController main, InGameMenuController controller) {
		this.main = Objects.requireNonNull(main, "main");
		this.controller = Objects.requireNonNull(controller, "controller");
		MenuI18n.syncActive(controller.getEffectiveUiLanguage());
		stage = new Stage(new ScreenViewport());
		stage.addCaptureListener(new InputListener() {
			@Override
			public boolean keyDown(InputEvent event, int keycode) {
				if (keycode == Input.Keys.ESCAPE && cancelActiveKeyDrag()) {
					event.stop();
					return true;
				}
				return false;
			}
		});
		darkTheme = createTheme(main, MenuTheme.PaletteMode.DARK);
		lightTheme = MenuTheme.withSharedAtlas(darkTheme, MenuTheme.PaletteMode.LIGHT);
		centeredWrapper = new Table();
		centeredWrapper.setFillParent(true);
		centeredWrapper.setVisible(false);
		stage.addActor(centeredWrapper);
		applyActiveTheme(controller.isLightMenuTheme());
		skinSettingsPanel = new SkinSettingsPanel(controller.getSkinSettingsController(), theme, () -> {
			controller.handleBackAction();
			rebuildIfNeeded(true);
		}, controller::closeMenu);
		Actor panel = skinSettingsPanel.getRootActor();
		panel.setVisible(false);
		stage.addActor(panel);
	}

	private void applyActiveTheme(boolean light) {
		final MenuTheme next = light ? lightTheme : darkTheme;
		if (this.theme == next && dim != null) {
			return;
		}
		this.theme = next;
		this.dim = theme.dimDrawable;
		this.divider = theme.dividerDrawable;
		this.activeStrip = theme.round(5, theme.mode == MenuTheme.PaletteMode.LIGHT
				? Color.valueOf("0c4a6e22") : Color.valueOf("0f323b44"));
		this.transparent = theme.transparentDrawable;
		this.leaveRow = theme.leaveRow;
		this.focusedRow = theme.focusRow;
		this.focusedRowCompact = theme.focusRowCompact;
		this.focusedLeave = theme.focusedLeave;
		if (skinSettingsPanel != null) {
			skinSettingsPanel.setTheme(theme);
		}
	}

	public boolean cancelActiveKeyDrag() {
		if (activeKeyDeck != null && activeKeyDeck.cancelActiveDrag()) {
			return true;
		}
		return false;
	}

	MenuWidgets.KeyDeckWidget activeKeyDeck() {
		return activeKeyDeck;
	}

	static String[] discoverSystemCjkFallbackFonts() {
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

	static MenuTheme createTheme(MainController main) {
		return createTheme(main, MenuTheme.PaletteMode.DARK);
	}

	static MenuTheme createTheme(MainController main, MenuTheme.PaletteMode mode) {
		Config config = main.getConfig();
		String face = config != null ? config.getSystemfontpath() : null;
		String[] fallbacks = discoverSystemCjkFallbackFonts();
		float scale = displayScale(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
		return new MenuTheme(createMenuFont(face, 16, fallbacks, scale), createMenuFont(face, 22, fallbacks, scale),
				createMenuFont(face, 13, fallbacks, scale), mode);
	}

	MenuTheme theme() {
		return theme;
	}

	static float displayScale(int width, int height) {
		return Math.max(1f, Math.min(2.5f, Math.min(width / 1600f, height / 900f)));
	}

	private static BitmapFont createMenuFont(String path, int size, String[] fallbacks, float scale) {
		BitmapFont font = createMenuFont(path, Math.round(size * scale), fallbacks, size >= 21);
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
		final MenuI18n.UiLanguage lang = controller.getEffectiveUiLanguage();
		MenuI18n.syncActive(lang);
		if (abortLabelsLanguage != lang) {
			Arrays.fill(abortLabels, null);
			abortLabelsLanguage = lang;
		}
		applyActiveTheme(controller.isLightMenuTheme());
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
		if (abortLabels[percent] == null) abortLabels[percent] = MenuI18n.tf(lang, "ui.abort.progress", percent);
		BitmapFont font = theme.small;
		batch.begin();
		try {
			batch.setColor(Color.WHITE);
			theme.panel.draw(batch, x, y, barW, 44f);
			font.setColor(theme.cText);
			hudGlyphLayout.setText(font, abortLabels[percent]);
			font.draw(batch, hudGlyphLayout, Math.round((w - hudGlyphLayout.width) * .5f), y + 35f);
			batch.setColor(theme.cRule);
			theme.solid.draw(batch, x + 16f, y + 10f, barW - 32f, 4f);
			batch.setColor(theme.cDanger);
			theme.solid.draw(batch, x + 16f, y + 10f, (barW - 32f) * fraction, 4f);
		} finally {
			batch.setColor(Color.WHITE);
			batch.end();
		}
	}

	// ---- Structural Key & Reactive Rebuild Engine ----------------------------------------------

	private StructuralKey computeStructuralKey(
			InGameMenuController.View view,
			SystemSettingsController sys,
			SystemSettingsController.Tab sysTab,
			RandomTrainerMenuController rt,
			Mode rtMode,
			int rtSide,
			int visualDeckSide,
			RandomTrainerConfig.ArrangementMode rtArr,
			boolean rtScratch,
			boolean rtGroup,
			boolean rtLock,
			Mode playMode,
			int viewportW,
			int viewportH,
			MenuInputMode inputMode,
			boolean draggable,
			boolean lightTheme,
			MenuI18n.UiLanguage uiLanguage,
			String menuLangPref,
			String selectedModId,
			long modSessionEpoch) {
		final boolean isRt = view == InGameMenuController.View.RANDOM_TRAINER && rt != null;
		final boolean rtMismatch = isRt && rt.isStoredFixedLanesLengthMismatch(rtSide);
		final int rtRecent = isRt ? rt.getRecentPatterns(rtSide).size() : 0;
		final int modCount = view == InGameMenuController.View.MODS
				? controller.getModMenuRegistry().getLoadedMods().size() : 0;
		final int playRows = view == InGameMenuController.View.PLAY_SETTINGS ? controller.getSettingRows().size() : 0;
		final int sysRows = (view == InGameMenuController.View.SYSTEM_SETTINGS && sys != null) ? sys.getActiveRows().size() : 0;
		final int playerCount = view == InGameMenuController.View.PLAYER_PROFILE ? controller.getAvailablePlayerIds().size() : 0;
		final int libCount = view == InGameMenuController.View.LIBRARY ? controller.getLibraryActions().size() : 0;
		final int rootCount = controller.getRootActions().size();
		return new StructuralKey(
				view,
				sysTab,
				rtMode,
				rtSide,
				visualDeckSide,
				rtArr,
				rtScratch,
				rtGroup,
				rtLock,
				rtMismatch,
				rtRecent,
				playMode,
				viewportW,
				viewportH,
				inputMode,
				draggable,
				lightTheme,
				uiLanguage,
				menuLangPref,
				selectedModId,
				modSessionEpoch,
				modCount,
				playRows,
				sysRows,
				playerCount,
				libCount,
				rootCount);
	}

	private void rebuildIfNeeded(boolean force) {
		final InGameMenuState menuState = main.getInGameMenuState();
		if (menuState == null || !menuState.isOpen()) {
			return;
		}
		final MenuI18n.UiLanguage uiLanguage = controller.getEffectiveUiLanguage();
		MenuI18n.syncActive(uiLanguage);
		final String menuLangPref = controller.getMenuLanguage();
		final boolean dirty = controller.consumeDirty();
		final boolean focusChanged = controller.consumeFocusChanged();

		// Never tear down actors while the user is dragging a SmoothSlider or KeyDeck key; skip full key assembly on idle drag frames.
		if (MenuWidgets.isAnySliderDragging() || MenuWidgets.isAnyKeyDragging()) {
			if (dirty || focusChanged) {
				refreshInPlace(false);
			}
			return;
		}

		// Skip row-list assembly, mod registry copy, and player-directory enumeration on idle frames.
		final InGameMenuController.View view = controller.getCurrentView();
		final SystemSettingsController sys = controller.getSystemSettingsController();
		final SystemSettingsController.Tab sysTab = (view == InGameMenuController.View.SYSTEM_SETTINGS && sys != null)
				? sys.getActiveTab() : null;
		final RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
		final boolean isRt = view == InGameMenuController.View.RANDOM_TRAINER && rt != null;
		final Mode rtMode = isRt ? rt.getActiveMode() : null;
		final int rtSide = isRt ? rt.getActiveSide() : 0;
		final int visualDeckSide = isRt ? rt.getVisualDeckSide() : 0;
		final RandomTrainerConfig.ArrangementMode rtArr = isRt ? rt.getArrangementMode(rtSide) : null;
		final boolean rtScratch = isRt && rt.getConfig().isIncludeScratch();
		final boolean rtGroup = isRt && rt.isToolboxGroupActive(rtSide);
		final boolean rtLock = isRt && rt.isToolboxLockRandomActive(rtSide);
		final Mode playMode = controller.getActiveMode();
		final int stageW = Math.round(stage.getWidth());
		final int stageH = Math.round(stage.getHeight());
		final MenuInputMode inputMode = menuState.getInputMode();
		final boolean draggable = menuState.isDraggablePanelActive();
		final boolean lightTheme = controller.isLightMenuTheme();
		final String selectedModId = view == InGameMenuController.View.MODS ? controller.getSelectedModId() : null;
		final long modSessionEpoch = view == InGameMenuController.View.MODS ? controller.getModSessionEpoch() : 0L;
		final MainState currentScreen = main.getCurrentState();

		if (!force && !dirty && !focusChanged && lastStructuralKey != null
				&& lastBuiltScreen == currentScreen
				&& lastStructuralKey.matchesLightweight(
						view, sysTab, rtMode, rtSide, visualDeckSide, rtArr, rtScratch, rtGroup, rtLock,
						playMode, stageW, stageH, inputMode, draggable, lightTheme, uiLanguage, menuLangPref,
						selectedModId, modSessionEpoch)) {
			return;
		}

		final StructuralKey key = computeStructuralKey(
				view, sys, sysTab, rt, rtMode, rtSide, visualDeckSide, rtArr, rtScratch, rtGroup, rtLock,
				playMode, stageW, stageH, inputMode, draggable, lightTheme, uiLanguage, menuLangPref,
				selectedModId, modSessionEpoch);

		if (!force && lastBuiltScreen == currentScreen && key.equals(lastStructuralKey)) {
			if (dirty || focusChanged) {
				if (key.draggable()) {
					skinSettingsPanel.rebuild();
				} else {
					refreshInPlace(focusChanged);
				}
			}
			return;
		}

		if (view != InGameMenuController.View.MODS || selectedModId == null) {
			modInlineStatus = null;
			modInlineStatusError = false;
			pendingConfirmActionKey = null;
		}

		final boolean preserveScroll = activeScrollPane != null
				&& lastStructuralKey != null
				&& !key.draggable()
				&& key.view() == lastStructuralKey.view()
				&& Objects.equals(key.systemTab(), lastStructuralKey.systemTab())
				&& Objects.equals(key.rtMode(), lastStructuralKey.rtMode())
				&& Objects.equals(key.selectedModId(), lastStructuralKey.selectedModId());
		final float savedScrollY = preserveScroll ? activeScrollPane.getScrollY() : 0f;

		applyActiveTheme(key.lightTheme());
		lastStructuralKey = key;
		lastBuiltScreen = currentScreen;

		final Actor skinActor = skinSettingsPanel.getRootActor();
		if (key.draggable()) {
			MenuWidgets.resetSliderDrags();
			MenuWidgets.resetKeyDrags();
			activeKeyDeck = null;
			centeredWrapper.setVisible(false);
			centeredWrapper.clearChildren();
			inPlaceUpdaters.clear();
			activeScrollPane = null;
			activeContentTable = null;
			alertBar = null;
			lastAlertSnapshot = null;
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
		rebuildDualColumnShell(key, savedScrollY, focusChanged);
	}

	private void refreshInPlace(boolean scrollToFocus) {
		focusedScrollTarget = null;
		for (int i = 0; i < inPlaceUpdaters.size(); i++) {
			inPlaceUpdaters.get(i).run();
		}
		updateAlertBar();
		if (scrollToFocus && focusedScrollTarget != null && activeScrollPane != null && activeContentTable != null) {
			scrollTargetIntoView();
		}
	}

	private void scrollTargetIntoView() {
		if (controller.getFocusedIndex() == 0) {
			activeScrollPane.setScrollY(0f);
		} else {
			tmpScrollCoords.setZero();
			focusedScrollTarget.localToAscendantCoordinates(activeContentTable, tmpScrollCoords);
			activeScrollPane.scrollTo(0f, tmpScrollCoords.y, focusedScrollTarget.getWidth(),
					focusedScrollTarget.getHeight(), false, true);
		}
		activeScrollPane.updateVisualScroll();
	}

	// ---- Dual-Column Shell Builder -------------------------------------------------------------

	private void rebuildDualColumnShell(StructuralKey key, float restoreScrollY, boolean scrollToFocus) {
		centeredWrapper.clearChildren();
		centeredWrapper.setVisible(true);
		centeredWrapper.setBackground(key.menuInputMode() == MenuInputMode.MODAL ? dim : null);
		inPlaceUpdaters.clear();
		activeKeyDeck = null;
		focusedScrollTarget = null;
		lastAlertSnapshot = null;

		final float stageW = Math.max(320f, stage.getWidth());
		final float stageH = Math.max(280f, stage.getHeight());
		final boolean wide = stageW >= 760f;
		final boolean compact = !wide;
		final boolean shortScreen = stageH < 600f;

		final float shellW = wide ? Math.min(1040f, stageW - 28f) : Math.max(320f, stageW - 12f);
		final float shellH = wide ? Math.min(690f, stageH - 32f) : Math.max(280f, stageH - 12f);
		final float sidebarW = wide ? 208f : 148f;
		final float innerShellW = shellW - 2f;
		final float innerShellH = shellH - 2f - 3f; // rim 2px + topAccent 3px
		final float rightPanelW = Math.max(160f, innerShellW - sidebarW - 1f);
		final float rightPad = compact ? 10f : 16f;
		final float rightInnerW = Math.max(140f, rightPanelW - rightPad * 2f);
		final float contentW = Math.max(120f, rightInnerW - 10f);

		final Table frame = new Table();
		frame.setBackground(theme.rim);
		frame.pad(1f);

		final Image topAccent = new Image(theme.topAccent);
		topAccent.setTouchable(Touchable.disabled);
		frame.add(topAccent).width(Math.max(40f, innerShellW - 20f)).height(3f).padLeft(10f).padRight(10f).row();

		final Table split = new Table();
		final Table sidebar = buildSidebar(key, sidebarW, compact, shortScreen);
		final Image vDivider = new Image(divider);
		vDivider.setTouchable(Touchable.disabled);

		final Table rightCol = new Table();
		rightCol.setBackground(theme.panel);
		rightCol.pad(compact ? 8f : 12f, rightPad, compact ? 8f : 10f, rightPad);
		rightCol.top().left();

		final float headH = shortScreen ? 44f : 50f;
		final float footH = 26f;
		final float gapHead = shortScreen ? 6f : 8f;
		final float gapAlert = shortScreen ? 6f : 8f;
		final float gapFoot = shortScreen ? 6f : 8f;
		final float rightVertPad = (compact ? 8f : 12f) + (compact ? 8f : 10f);
		final float scrollH = Math.max(80f,
				innerShellH - rightVertPad - headH - ALERT_BAR_HEIGHT - footH - gapHead - gapAlert - gapFoot);

		rightCol.add(buildHeader(key, rightInnerW, shortScreen))
				.width(rightInnerW).height(headH).spaceBottom(gapHead).row();

		alertBar = new Table();
		alertBar.left();
		rightCol.add(alertBar).width(rightInnerW).height(ALERT_BAR_HEIGHT).spaceBottom(gapAlert).row();

		final Table content = new Table();
		content.top().left();
		content.defaults().width(contentW).spaceBottom(shortScreen ? 5f : 7f);
		activeContentTable = content;

		switch (key.view()) {
			case ROOT, SKIN_SETTINGS -> buildRootOverviewBody(content, contentW, compact, shortScreen);
			case LIBRARY -> buildLibraryBody(content, compact);
			case PLAY_SETTINGS -> buildPlaySettingsBody(content, contentW, compact);
			case RANDOM_TRAINER -> buildRandomTrainerBody(content, contentW, compact);
			case PRESETS -> buildPresetsBody(content, compact);
			case SYSTEM_SETTINGS -> buildSystemSettingsBody(content, contentW, compact);
			case PLAYER_PROFILE -> buildPlayerProfileBody(content, compact);
			case MODS -> buildModsBody(content, contentW, compact);
		}

		final ScrollPane scroll = new ScrollPane(content, theme.scroll);
		scroll.setScrollingDisabled(true, false);
		scroll.setFadeScrollBars(false);
		scroll.setOverscroll(false, false);
		scroll.setSmoothScrolling(false);
		activeScrollPane = scroll;
		stage.setScrollFocus(scroll);

		rightCol.add(scroll).width(rightInnerW).height(scrollH).spaceBottom(gapFoot).row();
		rightCol.add(buildFooter(key, rightInnerW)).width(rightInnerW).height(footH).row();

		split.add(sidebar).width(sidebarW).height(innerShellH);
		split.add(vDivider).width(1f).height(innerShellH);
		split.add(rightCol).width(rightPanelW).height(innerShellH);
		frame.add(split).width(innerShellW).height(innerShellH);

		final Table shade = new Table();
		shade.pad(6f, 0f, 0f, 0f);
		final Table base = new Table();
		base.setBackground(theme.shadow);
		shade.add(base).grow();
		shade.setTouchable(Touchable.disabled);
		final Table front = new Table();
		front.add(frame).grow().padBottom(6f);

		centeredWrapper.center().add(new Stack(shade, front)).width(shellW).height(shellH + 6f);

		// Populate all reactive widgets and alert bar before final layout pass.
		refreshInPlace(false);

		centeredWrapper.validate();
		scroll.validate();
		if (scrollToFocus && focusedScrollTarget != null) {
			scrollTargetIntoView();
		} else if (restoreScrollY > 0f) {
			scroll.setScrollY(restoreScrollY);
			scroll.updateVisualScroll();
		}
	}

	// ---- Left Sidebar Navigation ---------------------------------------------------------------

	private Table buildSidebar(StructuralKey key, float sidebarW, boolean compact, boolean shortScreen) {
		final Table sidebar = new Table();
		sidebar.setBackground(theme.sidebarBg);
		sidebar.top().left();
		sidebar.pad(compact ? 8f : 12f, compact ? 6f : 10f, compact ? 8f : 10f, compact ? 6f : 10f);
		final float innerW = sidebarW - (compact ? 12f : 20f);

		// Brand + mode/player header
		final Table brand = new Table();
		brand.left();
		final Label logo = truncate("beatoraja-e", theme.emphasis);
		brand.add(logo).growX().minWidth(0f).left();
		final Label modeText = !compact ? truncate("", theme.accent) : null;
		if (!compact) {
			final Table modePill = new Table();
			modePill.setBackground(theme.keycap);
			modePill.pad(2f, 6f, 2f, 6f);
			modePill.add(modeText);
			modePill.setTouchable(Touchable.disabled);
			brand.add(modePill).right().padLeft(4f);
		}
		brand.row();
		final Label playerLbl = truncate("", theme.faint);
		brand.add(playerLbl).colspan(compact ? 1 : 2).growX().minWidth(0f).left().padTop(2f).row();
		sidebar.add(brand).width(innerW).padBottom(shortScreen ? 6f : 10f).row();

		inPlaceUpdaters.add(() -> {
			final String ml = modeLabel(activeDisplayMode(key.view()));
			if (modeText != null) {
				modeText.setText(ml);
			}
			playerLbl.setText(compact ? (ml + " · " + controller.getActivePlayerId()) : controller.getActivePlayerId());
		});

		final Image hDiv = new Image(divider);
		hDiv.setTouchable(Touchable.disabled);
		sidebar.add(hDiv).width(innerW).height(1f).padBottom(shortScreen ? 5f : 8f).row();

		// Scrollable category nav list so even 640x480 never clips vertically
		final Table navList = new Table();
		navList.top().left();
		final float btnH = shortScreen ? 32f : 38f;

		// 1. Overview (View.ROOT)
		addSidebarNavItem(navList, innerW, btnH, compact,
				MenuI18n.t("ui.nav.overview"), "NAV_ROOT", Symbol.HOME, true,
				InGameMenuController.View.ROOT, null,
				() -> controller.openView(InGameMenuController.View.ROOT));

		// 2. Category entries from controller.getRootActions()
		final List<InGameMenuController.RootAction> actions = controller.getRootActions();
		for (int i = 0; i < actions.size(); i++) {
			final InGameMenuController.RootAction a = actions.get(i);
			if (!isSidebarCategoryAction(a.id())) {
				continue;
			}
			final String label = switch (a.id()) {
				case PLAY_SETTINGS -> MenuI18n.t("ui.nav.playSettings");
				case RANDOM_TRAINER -> MenuI18n.t("ui.nav.randomTrainer");
				case SKIN_SETTINGS -> MenuI18n.t("ui.nav.skinSettings");
				case HOTKEY_SETTINGS -> MenuI18n.t("ui.nav.hotkeySettings");
				case PRESETS -> MenuI18n.t("ui.nav.presets");
				case SYSTEM_SETTINGS -> MenuI18n.t("ui.nav.systemSettings");
				case PLAYER_PROFILE -> MenuI18n.t("ui.nav.playerProfile");
				case LIBRARY -> MenuI18n.t("ui.nav.library");
				case MODS -> MenuI18n.t("ui.nav.mods");
				default -> a.label();
			};
			final Symbol symbol = symbolForRootAction(a.id());
			final InGameMenuController.View mappedView = viewForRootAction(a.id());
			final int rootActionIdx = i;
			addSidebarNavItem(navList, innerW, btnH, compact,
					label, a.id().name(), symbol, a.enabled(),
					mappedView, a.id(),
					() -> controller.executeRootAction(a.id()),
					rootActionIdx);
		}

		final ScrollPane navScroll = new ScrollPane(navList, theme.scroll);
		navScroll.setScrollingDisabled(true, false);
		navScroll.setFadeScrollBars(true);
		navScroll.setOverscroll(false, false);
		navScroll.setSmoothScrolling(false);
		sidebar.add(navScroll).width(innerW).growY().row();
		return sidebar;
	}

	private void addSidebarNavItem(
			Table navList, float width, float height, boolean compact,
			String label, String actorName, Symbol symbol, boolean enabled,
			InGameMenuController.View mappedView, InGameMenuController.RootActionId actionId,
			Runnable onClick) {
		addSidebarNavItem(navList, width, height, compact, label, actorName, symbol, enabled,
				mappedView, actionId, onClick, -1);
	}

	private void addSidebarNavItem(
			Table navList, float width, float height, boolean compact,
			String label, String actorName, Symbol symbol, boolean enabled,
			InGameMenuController.View mappedView, InGameMenuController.RootActionId actionId,
			Runnable onClick, int rootActionIdx) {
		final Table row = new Table();
		final Image strip = new Image(theme.accentStripV);
		strip.setTouchable(Touchable.disabled);
		final TextButton.TextButtonStyle idleStyle = compact ? theme.navIdleCompact : theme.navIdle;
		final TextButton.TextButtonStyle activeStyle = compact ? theme.navActiveCompact : theme.navActive;
		final TextButton.TextButtonStyle focusStyle = compact ? focusedRowCompact : focusedRow;
		final TextButton btn = button(label, idleStyle, onClick, compact);
		btn.setName(actorName);
		btn.setDisabled(!enabled);
		final Label text = btn.getLabel();
		text.setAlignment(Align.left);
		text.setEllipsis(true);
		final Image icon = theme.icon(symbol, theme.cSoft);
		final Image badgeDot = new Image(theme.circle);
		badgeDot.setColor(theme.cGold);
		badgeDot.setTouchable(Touchable.disabled);
		badgeDot.setVisible(false);

		btn.clearChildren();
		btn.pad(0f, compact ? 6f : 10f, 0f, compact ? 5f : 8f);
		btn.add(icon).size(compact ? 15f : 18f).spaceRight(compact ? 5f : 9f);
		btn.add(text).growX().minWidth(0f).left();
		btn.add(badgeDot).size(compact ? 6f : 7f).padLeft(compact ? 2f : 4f);

		row.add(strip).width(3f).height(height - 8f).padRight(compact ? 3f : 5f);
		row.add(btn).width(Math.max(40f, width - 3f - (compact ? 3f : 5f))).height(height);
		navList.add(row).width(width).spaceBottom(3f).row();

		inPlaceUpdaters.add(() -> {
			final InGameMenuController.View curView = controller.getCurrentView();
			final boolean isActive = mappedView != null && curView == mappedView;
			final boolean isRootFocused = curView == InGameMenuController.View.ROOT
					&& rootActionIdx >= 0 && controller.getFocusedIndex() == rootActionIdx;
			strip.setDrawable(isActive ? theme.accentStripV : transparent);
			if (isRootFocused) {
				btn.setStyle(focusStyle);
				icon.setColor(theme.cAccent);
			} else if (isActive) {
				btn.setStyle(activeStyle);
				icon.setColor(theme.cOnAccent);
			} else {
				btn.setStyle(idleStyle);
				icon.setColor(enabled ? theme.cSoft : theme.cMuted);
			}
			badgeDot.setVisible(shouldShowAmberDot(actionId));
		});
	}

	private boolean shouldShowAmberDot(InGameMenuController.RootActionId id) {
		if (id == null) {
			return false;
		}
		return switch (id) {
			case RANDOM_TRAINER -> {
				RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
				yield rt != null && (!rt.previewProvenance().localScoreEligible()
						|| !rt.getConfig().isDefaultInactive());
			}
			case SYSTEM_SETTINGS -> {
				SystemSettingsController sys = controller.getSystemSettingsController();
				yield sys != null && sys.hasPendingRestartSettings();
			}
			case PLAYER_PROFILE -> controller.isPendingRestartSwitch();
			default -> false;
		};
	}

	private static boolean isSidebarCategoryAction(InGameMenuController.RootActionId id) {
		return switch (id) {
			case LIBRARY, PLAY_SETTINGS, RANDOM_TRAINER, SKIN_SETTINGS,
					HOTKEY_SETTINGS, PRESETS, SYSTEM_SETTINGS, PLAYER_PROFILE, MODS -> true;
			default -> false;
		};
	}

	private static Symbol symbolForRootAction(InGameMenuController.RootActionId id) {
		return switch (id) {
			case RESUME -> Symbol.PLAY;
			case RESTART_PLAY -> Symbol.RETRY;
			case ABORT_PLAY -> Symbol.STOP;
			case LIBRARY -> Symbol.LIBRARY;
			case PLAY_SETTINGS -> Symbol.MIXER;
			case RANDOM_TRAINER -> Symbol.RANDOM;
			case SKIN_SETTINGS -> Symbol.LAYERS;
			case PRESETS -> Symbol.PRESET;
			case HOTKEY_SETTINGS -> Symbol.KEYS;
			case SYSTEM_SETTINGS -> Symbol.SYSTEM;
			case PLAYER_PROFILE -> Symbol.USER;
			case MODS -> Symbol.PLUG;
			case QUIT_GAME -> Symbol.POWER;
		};
	}

	private static InGameMenuController.View viewForRootAction(InGameMenuController.RootActionId id) {
		return switch (id) {
			case LIBRARY -> InGameMenuController.View.LIBRARY;
			case PLAY_SETTINGS -> InGameMenuController.View.PLAY_SETTINGS;
			case RANDOM_TRAINER -> InGameMenuController.View.RANDOM_TRAINER;
			case SKIN_SETTINGS -> InGameMenuController.View.SKIN_SETTINGS;
			case PRESETS -> InGameMenuController.View.PRESETS;
			case SYSTEM_SETTINGS -> InGameMenuController.View.SYSTEM_SETTINGS;
			case PLAYER_PROFILE -> InGameMenuController.View.PLAYER_PROFILE;
			case MODS -> InGameMenuController.View.MODS;
			default -> null;
		};
	}

	// ---- Right Header, Fixed External Alert Bar & Footer ---------------------------------------

	private Table buildHeader(StructuralKey key, float width, boolean tight) {
		final boolean root = key.view() == InGameMenuController.View.ROOT;
		final Table h = new Table();
		h.left();

		final Table copy = new Table();
		copy.left();
		final String titleText = root
				? (key.menuInputMode() == MenuInputMode.LIVE_PLAY_MENU ? MenuI18n.t("ui.header.inPlay") : controller.getScreenTitle())
				: key.view().title();
		final Label titleLbl = truncate(titleText, theme.title);
		final Label subLbl = truncate("", theme.faint);
		copy.add(titleLbl).growX().minWidth(0f).left().row();
		copy.add(subLbl).growX().minWidth(0f).left().padTop(tight ? 1f : 3f).row();
		h.add(copy).growX().minWidth(0f).padRight(8f);

		final boolean isLight = theme.mode == MenuTheme.PaletteMode.LIGHT;
		final TextButton themeBtn = button(MenuI18n.t(isLight ? "ui.theme.dark" : "ui.theme.light"),
				theme.quiet, controller::toggleMenuTheme, true);
		themeBtn.setName("MENU_THEME_TOGGLE");
		final Label themeBtnLbl = themeBtn.getLabel();
		themeBtn.clearChildren();
		themeBtn.pad(0f, 8f, 0f, 8f);
		themeBtn.add(theme.icon(isLight ? Symbol.MOON : Symbol.SUN, theme.cSoft)).size(14f).spaceRight(4f);
		themeBtn.add(themeBtnLbl);
		h.add(themeBtn).height(32f).spaceRight(6f);

		if (!root) {
			h.add(symbolButton(Symbol.BACK, "MENU_BACK", () -> controller.openView(InGameMenuController.View.ROOT)))
					.size(32f).spaceRight(6f);
		}
		h.add(symbolButton(Symbol.CLOSE, "MENU_CLOSE", controller::closeMenu)).size(32f);

		inPlaceUpdaters.add(() -> {
			final String player = controller.getActivePlayerId();
			final Mode m = activeDisplayMode(key.view());
			String info;
			boolean highlight = false;
			if (key.view() == InGameMenuController.View.RANDOM_TRAINER) {
				info = MenuI18n.tf("ui.header.rtSub", modeLabel(m), player);
			} else if (key.view() == InGameMenuController.View.MODS) {
				info = MenuI18n.tf(controller.getSelectedModId() != null ? "ui.header.modDetailSub" : "ui.header.modListSub",
						modeLabel(m), player);
			} else {
				info = modeLabel(m) + "  ·  " + player;
				final boolean pendingSwitch = controller.isPendingRestartSwitch();
				final SystemSettingsController sys = controller.getSystemSettingsController();
				final boolean pendingSys = key.view() == InGameMenuController.View.SYSTEM_SETTINGS
						&& sys != null && sys.hasPendingRestartSettings();
				highlight = pendingSwitch || pendingSys;
				if (pendingSwitch && pendingSys) {
					info += "  " + MenuI18n.tf("ui.header.pendingBoth", controller.getPendingPlayerSwitchId());
				} else if (pendingSwitch) {
					info += "  " + MenuI18n.tf("ui.header.pendingPlayer", controller.getPendingPlayerSwitchId());
				} else if (pendingSys) {
					info += "  " + MenuI18n.t("ui.header.pendingSys");
				}
			}
			subLbl.setText(info);
			subLbl.setStyle(highlight ? theme.hint : theme.faint);
		});
		return h;
	}

	private void updateAlertBar() {
		if (alertBar == null || lastStructuralKey == null) {
			return;
		}
		final InGameMenuController.View view = controller.getCurrentView();
		final RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
		final SystemSettingsController sys = controller.getSystemSettingsController();

		int kind = 0; // 0=idle, 1=warn, 2=error, 3=accent
		String msg;
		String btnLabel = null;
		String btnName = null;
		Runnable btnAction = null;

		if (view == InGameMenuController.View.RANDOM_TRAINER && rt != null && !rt.previewProvenance().localScoreEligible()) {
			kind = 1;
			msg = MenuI18n.t("ui.alert.training");
			btnLabel = MenuI18n.t("ui.alert.resetTraining");
			btnName = "RT_BANNER_RESET_TRAINING";
			btnAction = () -> {
				rt.resetTraining();
				controller.markDirty();
			};
		} else if (view == InGameMenuController.View.SYSTEM_SETTINGS && sys != null && sys.hasPendingRestartSettings()) {
			kind = 1;
			List<String> pendingItems = sys.getPendingRestartSummary();
			msg = pendingItems.isEmpty()
					? MenuI18n.t("ui.alert.pendingSysGeneric")
					: MenuI18n.tf("ui.alert.pendingSysCount", pendingItems.size(), String.join(" / ", pendingItems));
			btnLabel = MenuI18n.t("ui.alert.revertPending");
			btnName = "SYS_REVERT_PENDING";
			btnAction = () -> {
				sys.revertPendingRestartSettings();
				controller.markDirty();
			};
		} else if (view == InGameMenuController.View.PLAYER_PROFILE && controller.isPendingRestartSwitch()) {
			kind = 1;
			msg = MenuI18n.tf("ui.alert.pendingPlayer", controller.getActivePlayerId(), controller.getPendingPlayerSwitchId());
			btnLabel = MenuI18n.t("ui.alert.cancelSwitch");
			btnName = "PROFILE_CANCEL_SWITCH";
			btnAction = controller::cancelPendingSwitch;
		} else if (view == InGameMenuController.View.MODS && modInlineStatus != null && !modInlineStatus.isBlank()) {
			kind = modInlineStatusError ? 2 : 3;
			msg = modInlineStatus;
		} else {
			String status = controller.getStatusMessage();
			boolean statusError = controller.isStatusError();
			if (view == InGameMenuController.View.SYSTEM_SETTINGS && sys != null
					&& sys.getStatusMessage() != null && !sys.getStatusMessage().isBlank()) {
				status = sys.getStatusMessage();
				statusError = sys.isStatusError();
			} else if (view == InGameMenuController.View.RANDOM_TRAINER && rt != null
					&& rt.getStatusMessage() != null && !rt.getStatusMessage().isBlank()) {
				status = rt.getStatusMessage();
				statusError = rt.isStatusError();
			}
			if (status != null && !status.isBlank()) {
				kind = statusError ? 2 : 3;
				msg = status;
			} else if (view == InGameMenuController.View.RANDOM_TRAINER && rt != null) {
				kind = 0;
				msg = MenuI18n.t("ui.alert.rtIdle");
			} else if (view == InGameMenuController.View.MODS) {
				kind = 0;
				msg = MenuI18n.t(controller.getSelectedModId() != null ? "ui.alert.modDetailIdle" : "ui.alert.modListIdle");
			} else {
				kind = 0;
				msg = MenuI18n.t("ui.alert.autoSave");
			}
		}

		final AlertSnapshot next = new AlertSnapshot(kind, msg, btnLabel, btnName);
		if (next.equals(lastAlertSnapshot)) {
			return;
		}
		lastAlertSnapshot = next;

		alertBar.clearChildren();
		alertBar.setBackground(switch (kind) {
			case 1 -> theme.alertWarn;
			case 2 -> theme.alertError;
			case 3 -> theme.alertAccent;
			default -> theme.alertIdle;
		});
		alertBar.pad(0f, 10f, 0f, 8f);

		final Label.LabelStyle textStyle = switch (kind) {
			case 1 -> theme.hint;
			case 2 -> theme.error;
			case 3 -> theme.accent;
			default -> theme.secondary;
		};
		final Label lbl = truncate(msg, textStyle);
		lbl.setAlignment(Align.left);
		alertBar.add(lbl).growX().minWidth(0f).left();

		if (btnLabel != null && btnAction != null) {
			final TextButton actionBtn = button(btnLabel, theme.quiet, btnAction, true);
			if (btnName != null) {
				actionBtn.setName(btnName);
			}
			actionBtn.getLabel().setEllipsis(true);
			alertBar.add(actionBtn).height(26f).padLeft(8f).right();
		}
		alertBar.layout();
	}

	private Table buildFooter(StructuralKey key, float width) {
		final Table footer = new Table();
		footer.left();
		if (key.menuInputMode() == MenuInputMode.LIVE_PLAY_MENU) {
			footer.add(theme.icon(Symbol.SOUND, theme.cAccent)).size(16f).spaceRight(6f);
			footer.add(new Label(MenuI18n.t("ui.footer.livePlay"), theme.accent));
			footer.add().expandX();
			footer.add(theme.badge("ESC", theme.secondary, theme.keycap));
			footer.add(new Label(MenuI18n.t("ui.footer.back"), theme.secondary)).padLeft(6f);
		} else {
			final Label navBadgeLbl = new Label("↑ ↓", theme.secondary);
			final Table navBadge = new Table();
			navBadge.setBackground(theme.keycap);
			navBadge.pad(2f, 6f, 2f, 6f);
			navBadge.add(navBadgeLbl);
			navBadge.setTouchable(Touchable.disabled);
			final Label navHintLbl = new Label(MenuI18n.t("ui.footer.select"), theme.faint);
			footer.add(navBadge);
			footer.add(navHintLbl).padLeft(6f);
			footer.add().expandX();
			footer.add(theme.badge(MenuI18n.t("ui.footer.whiteKey"), theme.secondary, theme.keycap));
			footer.add(new Label(MenuI18n.t("ui.footer.confirm"), theme.faint)).padLeft(5f).spaceRight(10f);
			footer.add(theme.badge(MenuI18n.t("ui.footer.blackKey"), theme.secondary, theme.keycap));
			footer.add(new Label(MenuI18n.t("ui.footer.back"), theme.faint)).padLeft(5f);

			inPlaceUpdaters.add(() -> {
				final boolean adj = controller.isAdjustMode();
				navBadgeLbl.setText(adj ? "← →" : "↑ ↓");
				navHintLbl.setText(MenuI18n.t(adj ? "ui.footer.adjust" : "ui.footer.select"));
			});
		}
		return footer;
	}

	// ---- View.ROOT: DJMAX-Inspired Quick Overview Hub ------------------------------------------

	private void buildRootOverviewBody(Table content, float contentW, boolean compact, boolean tight) {
		final List<InGameMenuController.RootAction> actions = controller.getRootActions();

		// 1. Hero Action Card (RESUME + RESTART_PLAY/ABORT_PLAY or QUIT_GAME + waveform)
		final Table hero = new Table();
		hero.setBackground(theme.cardBg);
		hero.pad(compact ? 10f : 14f);

		final Table actionCol = new Table();
		actionCol.left();
		for (int i = 0; i < actions.size(); i++) {
			final InGameMenuController.RootAction a = actions.get(i);
			if (isSidebarCategoryAction(a.id())) {
				continue;
			}
			final int actionIdx = i;
			final boolean isResume = a.id() == InGameMenuController.RootActionId.RESUME;
			final boolean isLeave = a.id() == InGameMenuController.RootActionId.QUIT_GAME
					|| a.id() == InGameMenuController.RootActionId.ABORT_PLAY;
			final String label = switch (a.id()) {
				case ABORT_PLAY -> MenuI18n.t("ui.root.abortShort");
				default -> a.label();
			};
			final TextButton btn = button(label, isResume ? theme.primary : (isLeave ? leaveRow : theme.action),
					() -> controller.executeRootAction(a.id()), compact);
			btn.setName(a.id().name());
			btn.setDisabled(!a.enabled());
			final Label text = btn.getLabel();
			text.setAlignment(Align.left);
			text.setEllipsis(true);
			final Image icon = theme.icon(symbolForRootAction(a.id()),
					isResume ? theme.cOnAccent : (isLeave ? theme.cDanger : theme.cSoft));
			btn.clearChildren();
			btn.pad(0f, compact ? 10f : 14f, 0f, compact ? 10f : 12f);
			btn.add(icon).size(18f).spaceRight(10f);
			btn.add(text).growX().minWidth(0f).left();
			if (isResume) {
				btn.add(theme.badge("ESC", new Label.LabelStyle(theme.small, theme.cOnAccent), activeStrip)).padLeft(6f);
			} else if (a.id() == InGameMenuController.RootActionId.ABORT_PLAY) {
				btn.add(new Label(MenuI18n.t("menu.root.holdEsc"), theme.faint)).padLeft(6f);
			}
			actionCol.add(btn).growX().minWidth(0f).height(isResume ? (tight ? 40f : 46f) : (tight ? 34f : 38f))
					.spaceBottom(6f).row();

			inPlaceUpdaters.add(() -> {
				final boolean focused = controller.getCurrentView() == InGameMenuController.View.ROOT
						&& controller.getFocusedIndex() == actionIdx;
				if (isResume) {
					btn.setStyle(theme.primary);
					icon.setColor(theme.cOnAccent);
				} else if (isLeave) {
					btn.setStyle(focused ? focusedLeave : leaveRow);
					icon.setColor(theme.cDanger);
				} else {
					btn.setStyle(focused ? focusedRow : theme.action);
					icon.setColor(focused ? theme.cAccent : theme.cSoft);
				}
				if (focused) {
					focusedScrollTarget = btn;
				}
			});
		}

		hero.add(actionCol).growX().minWidth(0f);
		if (!compact) {
			final Image wave = theme.waveform();
			hero.add(wave).width(Math.min(260f, contentW * 0.34f)).height(88f).padLeft(16f).right();
		}
		content.add(hero).row();

		// 2. Real-time Read-only Status Summary Cards (2x2 wide, 1-column compact, 3 lines each)
		final Table grid = new Table();
		final Table cardPlay = buildSummaryCard(MenuI18n.t("ui.root.card.play"), Symbol.MIXER, theme.cAccent, compact);
		final Label playLine1 = cardLine(cardPlay, theme.normal);
		final Label playLine2 = cardLine(cardPlay, theme.secondary);
		final Label playLine3 = cardLine(cardPlay, theme.faint);

		final Table cardTrainer = buildSummaryCard(MenuI18n.t("ui.root.card.trainer"), Symbol.RANDOM, theme.cAccent, compact);
		final Label trainerLine1 = cardLine(cardTrainer, theme.normal);
		final Label trainerLine2 = cardLine(cardTrainer, theme.secondary);
		final Label trainerLine3 = cardLine(cardTrainer, theme.faint);

		final Table cardSystem = buildSummaryCard(MenuI18n.t("ui.root.card.system"), Symbol.SYSTEM, theme.cAccent, compact);
		final Label sysLine1 = cardLine(cardSystem, theme.normal);
		final Label sysLine2 = cardLine(cardSystem, theme.secondary);
		final Label sysLine3 = cardLine(cardSystem, theme.faint);

		final Table cardProfile = buildSummaryCard(MenuI18n.t("ui.root.card.profile"), Symbol.USER, theme.cAccent, compact);
		final Label profLine1 = cardLine(cardProfile, theme.normal);
		final Label profLine2 = cardLine(cardProfile, theme.secondary);
		final Label profLine3 = cardLine(cardProfile, theme.faint);

		if (compact) {
			grid.add(cardPlay).growX().minWidth(0f).padBottom(6f).row();
			grid.add(cardTrainer).growX().minWidth(0f).padBottom(6f).row();
			grid.add(cardSystem).growX().minWidth(0f).padBottom(6f).row();
			grid.add(cardProfile).growX().minWidth(0f).row();
		} else {
			grid.add(cardPlay).uniformX().growX().fill().minWidth(0f).spaceRight(10f).padBottom(10f);
			grid.add(cardTrainer).uniformX().growX().fill().minWidth(0f).padBottom(10f).row();
			grid.add(cardSystem).uniformX().growX().fill().minWidth(0f).spaceRight(10f);
			grid.add(cardProfile).uniformX().growX().fill().minWidth(0f).row();
		}
		content.add(grid).growX().row();

		inPlaceUpdaters.add(() -> {
			final List<InGameMenuController.SettingRow> playRows = controller.getSettingRows();
			final String hs = findSettingFormatted(playRows, PlaySettingKey.HISPEED, "-");
			final String dur = findSettingFormatted(playRows, PlaySettingKey.DURATION, "-");
			final String fixHs = findSettingFormatted(playRows, PlaySettingKey.FIX_HISPEED, "-");
			final String lc = findSettingFormatted(playRows, PlaySettingKey.LANECOVER, "-");
			final String lift = findSettingFormatted(playRows, PlaySettingKey.LIFT, "-");
			final String hidden = findSettingFormatted(playRows, PlaySettingKey.HIDDEN, "-");
			playLine1.setText(modeLabel(controller.getActiveMode()) + "  ·  HI-SPEED " + hs);
			playLine2.setText(MenuI18n.tf("ui.root.playLine2", dur, fixHs));
			playLine3.setText(MenuI18n.tf("ui.root.playLine3", lc, lift, hidden));

			final RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
			if (rt != null) {
				final RandomTrainerConfig rtc = rt.getConfig();
				final PlayProvenance prov = rt.previewProvenance();
				if (rt.isDoublePlayMode()) {
					trainerLine1.setText("1P  " + rt.getSideSummary(0));
					trainerLine2.setText("2P  " + rt.getSideSummary(1));
				} else {
					trainerLine1.setText(modeLabel(rt.getActiveMode()) + "  ·  1P " + rt.getSideSummary(0));
					trainerLine2.setText("2P: " + rt.getSideSummary(1));
				}
				final String irTag = MenuI18n.t(!prov.localScoreEligible()
						? "ui.root.ir.training"
						: (prov.irUploadEligible() ? "ui.root.ir.allow" : "ui.root.ir.block"));
				trainerLine3.setText(MenuI18n.tf("ui.root.trainerLine3",
						rtc.getTrainingSpeedPercent(),
						RandomTrainerMenuController.formatJudgeRank(rtc.getTrainingJudgeRank()),
						irTag));
				trainerLine3.setStyle(!prov.localScoreEligible() ? theme.hint : theme.faint);
			}

			final Config cfg = main.getConfig();
			final SystemSettingsController sys = controller.getSystemSettingsController();
			if (cfg != null) {
				final AudioConfig ac = cfg.getAudioConfig();
				final int sysVol = ac != null ? Math.round(ac.getSystemvolume() * 100f) : 50;
				final int keyVol = ac != null ? Math.round(ac.getKeyvolume() * 100f) : 50;
				final int bgVol = ac != null ? Math.round(ac.getBgvolume() * 100f) : 50;
				final String resStr = cfg.getResolution() != null
						? (cfg.getResolution().width + "x" + cfg.getResolution().height) : "-";
				final String fps = cfg.getMaxFramePerSecond() <= 0
						? MenuI18n.t("ui.root.fpsUnlimited")
						: cfg.getMaxFramePerSecond() + " FPS";
				sysLine1.setText(cfg.getDisplaymode().name() + "  ·  " + resStr + "  ·  " + fps);
				sysLine2.setText(MenuI18n.tf("ui.root.sysVolLine", sysVol, keyVol, bgVol));
				final boolean hasPending = sys != null && sys.hasPendingRestartSettings();
				sysLine3.setText("VSync " + MenuI18n.t(cfg.isVsync() ? "common.on" : "common.off")
						+ "  " + MenuI18n.t(hasPending ? "ui.root.sysPending" : "ui.root.sysSynced"));
				sysLine3.setStyle(hasPending ? theme.hint : theme.faint);
			}

			int savedPresets = 0;
			for (var p : controller.getPresetRows()) {
				if (!p.empty()) savedPresets++;
			}
			profLine1.setText(MenuI18n.tf("ui.root.profLine1", controller.getActivePlayerId(), savedPresets));
			final String skinPath = controller.getActiveSkinPath();
			profLine2.setText(MenuI18n.tf("ui.root.profLine2", shortSkinLabel(skinPath)));
			if (controller.isPendingRestartSwitch()) {
				profLine3.setText(MenuI18n.tf("ui.root.profPending", controller.getPendingPlayerSwitchId()));
				profLine3.setStyle(theme.hint);
			} else {
				profLine3.setText(MenuI18n.t("ui.alert.autoSave"));
				profLine3.setStyle(theme.faint);
			}
		});
	}

	private static String shortSkinLabel(String skinPath) {
		if (skinPath == null || skinPath.isBlank()) {
			return MenuI18n.t("ui.root.defaultSkin");
		}
		final String normalized = skinPath.replace('\\', '/');
		final int slash = normalized.lastIndexOf('/');
		return slash >= 0 && slash + 1 < normalized.length() ? normalized.substring(slash + 1) : normalized;
	}

	private Table buildSummaryCard(String title, Symbol iconSymbol, Color accentColor, boolean compact) {
		final Table card = new Table();
		card.setBackground(theme.cardBg);
		card.pad(compact ? 10f : 14f, compact ? 12f : 16f, compact ? 10f : 14f, compact ? 12f : 16f);
		card.top().left();
		final Table head = new Table();
		head.left();
		head.add(theme.icon(iconSymbol, accentColor)).size(16f).spaceRight(6f);
		head.add(truncate(title, theme.accent)).growX().minWidth(0f).left();
		card.add(head).growX().minWidth(0f).padBottom(compact ? 5f : 7f).row();
		return card;
	}

	private static Label cardLine(Table card, Label.LabelStyle style) {
		final Label lbl = truncate("", style);
		lbl.setAlignment(Align.left);
		card.add(lbl).growX().minWidth(0f).left().padTop(2f).row();
		return lbl;
	}

	private static String findSettingFormatted(
			List<InGameMenuController.SettingRow> rows, PlaySettingKey key, String fallback) {
		for (var r : rows) {
			if (r.key() == key) {
				return r.formattedValue();
			}
		}
		return fallback;
	}

	// ---- View.LIBRARY --------------------------------------------------------------------------

	private void buildLibraryBody(Table content, boolean compact) {
		final List<InGameMenuController.LibraryAction> initial = controller.getLibraryActions();
		for (int i = 0; i < initial.size(); i++) {
			final int idx = i;
			final var a = initial.get(i);
			final Symbol symbol = switch (a.id()) {
				case SORT_RECENT_PLAYED, CYCLE_SORT -> Symbol.MIXER;
				case LOOKUP_TABLES_AND_COURSES -> Symbol.LAYERS;
				case SCAN_ALL_SONGS, REFRESH_CURRENT_TABLE -> Symbol.RETRY;
			};
			final Table card = new Table();
			card.setBackground(theme.row);
			card.pad(8f, 12f, 8f, 10f);
			final Image icon = theme.icon(symbol, theme.cSoft);
			final TextButton btn = button(a.label(), theme.navIdle, () -> controller.executeLibraryAction(a.id()), compact);
			btn.setName(a.id().name());
			btn.setDisabled(!a.enabled());
			final Label text = btn.getLabel();
			text.setAlignment(Align.left);
			text.setEllipsis(true);
			final Label hint = truncate(a.hint() != null ? a.hint() : "", theme.faint);
			hint.setAlignment(Align.right);

			btn.clearChildren();
			btn.pad(0f, 8f, 0f, 8f);
			btn.add(icon).size(18f).spaceRight(10f);
			btn.add(text).growX().minWidth(0f).left();
			btn.add(hint).maxWidth(compact ? 140f : 240f).padLeft(8f).right();

			card.add(btn).growX().minWidth(0f).height(compact ? 36f : 42f);
			content.add(card).row();

			inPlaceUpdaters.add(() -> {
				final List<InGameMenuController.LibraryAction> latest = controller.getLibraryActions();
				if (idx >= latest.size()) return;
				final var cur = latest.get(idx);
				final boolean focused = controller.getFocusedIndex() == idx;
				card.setBackground(focused ? theme.selected : theme.row);
				btn.setStyle(focused ? focusedRow : theme.navIdle);
				btn.setDisabled(!cur.enabled());
				icon.setColor(!cur.enabled() ? theme.cMuted : (focused ? theme.cAccent : theme.cSoft));
				final String hText = (cur.hint() != null && !cur.hint().isBlank())
						? cur.hint() : (!cur.enabled() ? MenuI18n.t("ui.library.unavailable") : "");
				hint.setText(hText);
				hint.setStyle(cur.enabled() ? (focused ? theme.accent : theme.secondary) : theme.faint);
				if (focused) focusedScrollTarget = card;
			});
		}
	}

	// ---- View.PLAY_SETTINGS (De-noised + Sliders / Toggles / SegmentedBar) ---------------------

	private void buildPlaySettingsBody(Table content, float contentW, boolean compact) {
		final float ctrlH = compact ? 26f : 28f;

		// Top compact scope & mode bar
		final Table controls = new Table();
		controls.setBackground(theme.cardBg);
		controls.pad(8f, 10f, 8f, 10f);

		final Table line1 = new Table();
		line1.left();
		if (!controller.isModeLocked()) {
			line1.add(button("<", theme.miniIconBtn, () -> controller.stepSelectedMode(-1), true))
					.size(28f, ctrlH).spaceRight(5f);
		}
		final Label modeLbl = new Label(modeLabel(controller.getActiveMode()), theme.emphasis);
		line1.add(modeLbl).spaceRight(5f);
		if (!controller.isModeLocked()) {
			line1.add(button(">", theme.miniIconBtn, () -> controller.stepSelectedMode(1), true))
					.size(28f, ctrlH);
		}
		line1.add().expandX();
		line1.add(new Label(MenuI18n.t("ui.play.skinOverride"), theme.secondary)).padRight(6f);
		final MenuWidgets.ToggleSwitch skinToggle = new MenuWidgets.ToggleSwitch(
				theme, controller.isSkinOverrideEnabled(), next -> controller.setSkinOverrideEnabled(next));
		skinToggle.setName("PLAY_SKIN_OVERRIDE");
		line1.add(skinToggle).padRight(8f);
		final TextButton undoAllBtn = button(MenuI18n.t("ui.play.undoAll"), theme.quiet, controller::undoAllSession, true);
		line1.add(undoAllBtn).height(ctrlH);
		controls.add(line1).growX().row();

		final Table line2 = new Table();
		line2.left();
		line2.add(new Label(MenuI18n.t("ui.play.defaultSave"), theme.faint)).spaceRight(5f);
		final TextButton saveTargetBtn = button("", theme.quiet, () -> controller.cycleDefaultSaveTarget(1), true);
		saveTargetBtn.getLabel().setEllipsis(true);
		line2.add(saveTargetBtn).height(ctrlH).minWidth(0f).spaceRight(10f);
		line2.add(new Label(MenuI18n.t("ui.play.editTarget"), theme.faint)).spaceRight(5f);
		final TextButton editTargetBtn = button("", theme.focusAction, () -> controller.cycleExplicitEditTarget(1), true);
		editTargetBtn.getLabel().setEllipsis(true);
		line2.add(editTargetBtn).height(ctrlH).minWidth(0f);
		line2.add().expandX();
		controls.add(line2).growX().padTop(6f).row();
		content.add(controls).row();

		inPlaceUpdaters.add(() -> {
			modeLbl.setText(modeLabel(controller.getActiveMode()));
			skinToggle.setChecked(controller.isSkinOverrideEnabled());
			skinToggle.setDisabled(controller.getActiveSkinPath() == null);
			saveTargetBtn.setText(InGameMenuController.formatDefaultSaveTarget(controller.getDefaultSaveTarget()));
			editTargetBtn.setText(InGameMenuController.formatExplicitEditTarget(controller.getExplicitEditTarget()));
		});

		// Setting groups
		int globalIdx = 0;
		for (var group : InGameMenuController.SettingGroup.values()) {
			addSectionHeading(content, group.label());
			final List<InGameMenuController.SettingRow> groupRows = controller.getSettingRows(group);
			for (var initialRow : groupRows) {
				final int rowIdx = globalIdx++;
				final PlaySettingKey key = initialRow.key();
				buildPlaySettingRow(content, group, key, rowIdx, initialRow, compact);
			}
		}
	}

	private void buildPlaySettingRow(
			Table content,
			InGameMenuController.SettingGroup group,
			PlaySettingKey key,
			int rowIdx,
			InGameMenuController.SettingRow initialRow,
			boolean compact) {
		final Table item = new Table();
		item.setBackground(theme.row);
		item.pad(7f, 10f, 7f, 8f);

		final Label nameLbl = truncate(initialRow.label(), theme.normal);
		final Label badgeLbl = truncate("", theme.faint);
		final Table badgeBox = new Table();
		badgeBox.setBackground(theme.keycap);
		badgeBox.pad(2f, compact ? 4f : 6f, 2f, compact ? 4f : 6f);
		badgeBox.add(badgeLbl).minWidth(0f);
		badgeBox.setTouchable(Touchable.disabled);

		final Table resetBox = new Table();
		resetBox.defaults().height(24f).spaceRight(compact ? 2f : 4f);
		final TextButton undoBtn = button(MenuI18n.t("ui.play.undo"), theme.quiet, () -> controller.undoSession(key), true);
		final TextButton followBtn = button(MenuI18n.t("ui.play.follow"), theme.link, () -> controller.resetToInherit(key), true);
		final TextButton defBtn = button(MenuI18n.t("ui.play.default"), theme.link, () -> controller.resetToDefault(key), true);
		resetBox.add(undoBtn);
		resetBox.add(followBtn);
		resetBox.add(defBtn).spaceRight(0f);

		// Control widget + its in-place updater
		final Table controlHolder = new Table();
		final java.util.function.Consumer<InGameMenuController.SettingRow> controlUpdater =
				createPlaySettingControl(controlHolder, key, initialRow, compact);

		if (compact) {
			final Table top = new Table();
			top.left();
			top.add(nameLbl).growX().minWidth(0f).left().padRight(4f);
			top.add(badgeBox).padRight(4f);
			top.add(resetBox).right();
			item.add(top).growX().minWidth(0f).row();
			item.add(controlHolder).growX().minWidth(0f).padTop(5f).row();
		} else {
			final Table left = new Table();
			left.left();
			left.add(nameLbl).left().spaceRight(8f);
			left.add(badgeBox).left();
			item.add(left).growX().minWidth(0f).left().padRight(8f);
			item.add(controlHolder).right().padRight(8f);
			item.add(resetBox).right();
		}
		content.add(item).row();

		inPlaceUpdaters.add(() -> {
			final InGameMenuController.SettingRow row = findPlaySettingRow(group, key);
			if (row == null) return;
			final boolean focused = controller.getFocusedIndex() == rowIdx;
			final boolean editable = row.isEditableAtTarget();
			item.setBackground(focused ? theme.selected : theme.row);
			nameLbl.setStyle(focused ? theme.emphasis : theme.normal);

			final String pillText;
			final Label.LabelStyle pillStyle;
			if (!editable) {
				pillText = controller.getExplicitEditTarget() == SettingTier.SKIN && key.allows(SettingTier.SKIN)
						? MenuI18n.t("ui.play.needSkinOverride")
						: MenuI18n.tf("ui.play.onlyTiers", InGameMenuController.allowedTiersLabel(key));
				pillStyle = theme.hint;
			} else {
				pillText = InGameMenuController.tierLabel(row.sourceTier()) + (compact ? "·" : " · ")
						+ shortTimingLabel(row.applyTiming());
				pillStyle = row.hasSessionOverride() ? theme.hint : theme.faint;
			}
			badgeLbl.setText(pillText);
			badgeLbl.setStyle(pillStyle);

			undoBtn.setVisible(row.hasSessionOverride());
			undoBtn.setDisabled(!row.hasSessionOverride());
			followBtn.setDisabled(!editable);
			defBtn.setDisabled(!editable);

			controlUpdater.accept(row);
			if (focused) focusedScrollTarget = item;
		});
	}

	private java.util.function.Consumer<InGameMenuController.SettingRow> createPlaySettingControl(
			Table holder, PlaySettingKey key, InGameMenuController.SettingRow initial, boolean compact) {
		final float h = compact ? 26f : 28f;

		// 1. BOOL -> ToggleSwitch
		if (key.type() == PlaySettingKey.Type.BOOL) {
			final MenuWidgets.ToggleSwitch sw = new MenuWidgets.ToggleSwitch(
					theme, Boolean.TRUE.equals(initial.effectiveValue()),
					next -> controller.setSettingValue(key, next));
			sw.setName("PLAY_TOGGLE_" + key.name());
			holder.add(sw).right();
			return row -> {
				sw.setChecked(Boolean.TRUE.equals(row.effectiveValue()));
				sw.setDisabled(!row.isEditableAtTarget());
			};
		}

		// 2. FIX_HISPEED / NOTE_VISIBILITY -> SegmentedBar (wide) or < val > stepper (compact)
		if (key == PlaySettingKey.FIX_HISPEED && !compact) {
			final List<MenuWidgets.SegmentedBar.Option<Integer>> opts = List.of(
					new MenuWidgets.SegmentedBar.Option<>(PlayConfig.FIX_HISPEED_OFF, "OFF", "PLAY_FIX_HS_0"),
					new MenuWidgets.SegmentedBar.Option<>(PlayConfig.FIX_HISPEED_STARTBPM, "START", "PLAY_FIX_HS_1"),
					new MenuWidgets.SegmentedBar.Option<>(PlayConfig.FIX_HISPEED_MAXBPM, "MAX", "PLAY_FIX_HS_2"),
					new MenuWidgets.SegmentedBar.Option<>(PlayConfig.FIX_HISPEED_MAINBPM, "MAIN", "PLAY_FIX_HS_3"),
					new MenuWidgets.SegmentedBar.Option<>(PlayConfig.FIX_HISPEED_MINBPM, "MIN", "PLAY_FIX_HS_4"));
			final int initVal = initial.effectiveValue() instanceof Number n ? n.intValue() : PlayConfig.FIX_HISPEED_MAINBPM;
			final MenuWidgets.SegmentedBar<Integer> bar = new MenuWidgets.SegmentedBar<>(
					theme, opts, initVal, h - 2f, v -> controller.setSettingValue(key, v));
			holder.add(bar).width(280f).right();
			return row -> {
				int v = row.effectiveValue() instanceof Number n ? n.intValue() : PlayConfig.FIX_HISPEED_MAINBPM;
				bar.setSelected(v);
				bar.setDisabled(!row.isEditableAtTarget());
			};
		}
		if (key == PlaySettingKey.NOTE_VISIBILITY && !compact) {
			final List<MenuWidgets.SegmentedBar.Option<Integer>> opts = List.of(
					new MenuWidgets.SegmentedBar.Option<>(0, MenuI18n.t("ui.play.noteVis.all"), "PLAY_VIS_0"),
					new MenuWidgets.SegmentedBar.Option<>(1, MenuI18n.t("ui.play.noteVis.hideNormal"), "PLAY_VIS_1"),
					new MenuWidgets.SegmentedBar.Option<>(2, MenuI18n.t("ui.play.noteVis.hideLn"), "PLAY_VIS_2"),
					new MenuWidgets.SegmentedBar.Option<>(3, MenuI18n.t("ui.play.noteVis.hideAll"), "PLAY_VIS_3"));
			final int initVal = initial.effectiveValue() instanceof Number n ? n.intValue() : 0;
			final MenuWidgets.SegmentedBar<Integer> bar = new MenuWidgets.SegmentedBar<>(
					theme, opts, initVal, h - 2f, v -> controller.setSettingValue(key, v));
			holder.add(bar).width(248f).right();
			return row -> {
				int v = row.effectiveValue() instanceof Number n ? n.intValue() : 0;
				bar.setSelected(v);
				bar.setDisabled(!row.isEditableAtTarget());
			};
		}

		// 3. SmoothSlider keys
		final float[] sliderSpec = playSliderSpec(key);
		if (sliderSpec != null) {
			final float initVal = initial.effectiveValue() instanceof Number n ? n.floatValue() : sliderSpec[0];
			final MenuWidgets.SmoothSlider slider = new MenuWidgets.SmoothSlider(
					theme,
					sliderSpec[0], sliderSpec[1], sliderSpec[2],
					initVal, initial.formattedValue(),
					compact ? 64f : 68f,
					"PLAY_MINUS_" + key.name(),
					"PLAY_PLUS_" + key.name(),
					() -> controller.stepSetting(key, -1),
					() -> controller.stepSetting(key, 1),
					v -> {
						Object boxed = key.type() == PlaySettingKey.Type.INT
								? Integer.valueOf(Math.round(v)) : Float.valueOf(v);
						controller.setSettingValue(key, boxed);
					});
			slider.setTrackName("PLAY_SLIDER_" + key.name());
			if (compact) {
				holder.add(slider).growX().minWidth(0f);
			} else {
				holder.add(slider).width(252f).right();
			}
			return row -> {
				float v = row.effectiveValue() instanceof Number n ? n.floatValue() : sliderSpec[0];
				boolean focusedAdj = controller.isAdjustMode();
				slider.updateState(v, row.formattedValue(), !row.isEditableAtTarget(),
						row.hasSessionOverride(), focusedAdj);
			};
		}

		// 4. Compact stepper fallback
		final TextButton minus = button(compact && (key == PlaySettingKey.FIX_HISPEED || key == PlaySettingKey.NOTE_VISIBILITY) ? "<" : "-",
				theme.miniIconBtn, () -> controller.stepSetting(key, -1), true);
		final TextButton plus = button(compact && (key == PlaySettingKey.FIX_HISPEED || key == PlaySettingKey.NOTE_VISIBILITY) ? ">" : "+",
				theme.miniIconBtn, () -> controller.stepSetting(key, 1), true);
		final Label val = truncate(initial.formattedValue(), theme.normal);
		val.setAlignment(Align.center);
		holder.add(minus).size(28f, h).spaceRight(5f);
		holder.add(val).width(compact ? 116f : 110f);
		holder.add(plus).size(28f, h).padLeft(5f);
		return row -> {
			boolean editable = row.isEditableAtTarget();
			minus.setDisabled(!editable);
			plus.setDisabled(!editable);
			val.setText(row.formattedValue());
			val.setStyle(!editable ? theme.faint : (row.hasSessionOverride() ? theme.hint : theme.normal));
		};
	}

	private static float[] playSliderSpec(PlaySettingKey key) {
		return switch (key) {
			case HISPEED -> new float[] { 0.5f, 10.0f, 0.05f };
			case DURATION -> new float[] { 100f, 2000f, 10f };
			case LANECOVER, LIFT, HIDDEN -> new float[] { 0.0f, 1.0f, 0.01f };
			case HISPEED_MARGIN -> new float[] { 0.05f, 2.0f, 0.05f };
			case CONSTANT_FADEIN_TIME -> new float[] { 0f, 1000f, 10f };
			case JUDGETIMING -> new float[] { -200f, 200f, 1f };
			case ESC_ABORT_PRESS_DURATION -> new float[] { 300f, 5000f, 100f };
			default -> null;
		};
	}

	private InGameMenuController.SettingRow findPlaySettingRow(
			InGameMenuController.SettingGroup group, PlaySettingKey key) {
		for (var r : controller.getSettingRows(group)) {
			if (r.key() == key) {
				return r;
			}
		}
		return null;
	}

	private static String shortTimingLabel(ApplyTiming timing) {
		if (timing == null) return "";
		return switch (timing) {
			case IMMEDIATE -> MenuI18n.t("ui.play.timing.immediate");
			case NEXT_PLAY -> MenuI18n.t("ui.play.timing.nextPlay");
			case RESTART -> MenuI18n.t("ui.play.timing.restart");
		};
	}

	// ---- View.RANDOM_TRAINER (Toolbox Single-Row KeyDeck + SmoothSlider + Zero-Jump) -----------

	private void buildRandomTrainerBody(Table content, float contentW, boolean compact) {
		final RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
		if (rt == null) {
			content.add(new Label(MenuI18n.t("rt.ui.notReady"), theme.faint)).row();
			return;
		}
		final RandomTrainerConfig rtc = rt.getConfig();
		final int side = rt.getActiveSide();
		final int visualDeckSide = rt.getVisualDeckSide();
		final String visualSideLabel = rt.getVisualSideLabel();
		final String sideLabel = visualSideLabel;
		final boolean dp = rt.isDoublePlayMode();
		final Mode activeMode = rt.getActiveMode();
		final RandomTrainerConfig.ArrangementMode sideMode = rt.getArrangementMode(side);
		final boolean groupActive = rt.isToolboxGroupActive(side);
		final boolean lockActive = rt.isToolboxLockRandomActive(side);
		final int laneCount = rt.getLaneCount(side);
		final float btnH = compact ? 27f : 30f;

		// 1. Static fixed-height provenance & restricted-Dan info strip (in-place text only, 0px height change!)
		final Table infoCard = new Table();
		infoCard.setBackground(theme.cardBg);
		infoCard.pad(7f, 10f, 7f, 10f);
		final Label provLine = truncate("", theme.accent);
		final Label danLine = truncate("", theme.faint);
		infoCard.add(provLine).growX().minWidth(0f).left().row();
		infoCard.add(danLine).growX().minWidth(0f).left().padTop(2f).row();
		content.add(infoCard).row();

		inPlaceUpdaters.add(() -> {
			final PlayProvenance prov = rt.previewProvenance();
			final boolean restricted = rt.isRestrictedCourseContext();
			if (!prov.localScoreEligible()) {
				provLine.setText(MenuI18n.t("rt.ui.prov.training"));
				provLine.setStyle(theme.error);
			} else if (prov.source() == PlayProvenance.Source.ASSIST_MODIFIER) {
				provLine.setText(MenuI18n.t("rt.ui.prov.assist"));
				provLine.setStyle(theme.hint);
			} else {
				provLine.setText(MenuI18n.t(prov.isManualMarked() ? "rt.ui.prov.manual" : "rt.ui.prov.normal")
						+ " " + MenuI18n.t(prov.irUploadEligible() ? "rt.ui.prov.irAllow" : "rt.ui.prov.irBlock"));
				provLine.setStyle(prov.irUploadEligible() ? theme.accent : theme.hint);
			}
			danLine.setText(restricted ? MenuI18n.t("rt.ui.danRestricted") : "");
			danLine.setStyle(restricted ? theme.hint : theme.faint);
		});

		// 2. DP Side Switcher (1P/2P) or SP Mode Line
		final Table sideRow = new Table();
		sideRow.setBackground(theme.cardBg);
		sideRow.pad(7f, 10f, 7f, 10f);
		final MenuWidgets.SegmentedBar<Integer> sideBar;
		if (dp) {
			sideBar = new MenuWidgets.SegmentedBar<>(
					theme,
					List.of(
							new MenuWidgets.SegmentedBar.Option<>(0, compactSideBarLabel(rt, 0), "RT_SIDE_1P"),
							new MenuWidgets.SegmentedBar.Option<>(1, compactSideBarLabel(rt, 1), "RT_SIDE_2P")),
					side, btnH - 2f,
					s -> {
						rt.setActiveSide(s);
						controller.markDirty();
					});
			sideRow.add(sideBar).growX().minWidth(0f);
		} else {
			sideBar = null;
			final Label spLbl = truncate(
					MenuI18n.tf("rt.ui.modeLabel", modeLabel(activeMode))
							+ (PlaySide.supports(activeMode) ? " · " + visualSideLabel : ""),
					theme.secondary);
			sideRow.add(spLbl).growX().minWidth(0f).left();
		}
		content.add(sideRow).row();

		// 3. Toolbox Key-Order Card (theme.cardBg -> theme.keyWellBg + 5 mode pills + KeyDeck)
		final boolean is24k = activeMode == Mode.KEYBOARD_24K || activeMode == Mode.KEYBOARD_24K_DOUBLE;
		final Table keyOrderCard = new Table();
		keyOrderCard.setBackground(theme.cardBg);
		keyOrderCard.pad(compact ? 8f : 10f);

		final Table keyWell = new Table();
		keyWell.setBackground(theme.keyWellBg);
		keyWell.pad(compact ? 8f : 10f);

		// 3a. Top header inside key well: code box (full-width 2-line wrap for 24K/48K) + 5 compact 30x27 mode buttons
		final Table codeBox = new Table();
		codeBox.setBackground(theme.keyCodeBox);
		final Label codeLbl;
		if (is24k) {
			codeBox.pad(4f, 8f, 4f, 8f);
			codeLbl = new Label("", theme.secondary);
			codeLbl.setWrap(true);
			codeLbl.setName("RT_CODE_BOX");
			codeLbl.setAlignment(Align.left);
			codeBox.add(codeLbl).growX().minWidth(0f).left();
			keyWell.add(codeBox).growX().minWidth(0f).minHeight(compact ? 38f : 36f).padBottom(6f).row();
		} else {
			codeBox.pad(3f, 8f, 3f, 8f);
			codeLbl = truncate("", theme.emphasis);
			codeLbl.setName("RT_CODE_BOX");
			codeLbl.setAlignment(Align.left);
			codeBox.add(codeLbl).growX().minWidth(0f).left();
		}

		final Table tbHeader = new Table();
		tbHeader.left();
		final Label tbSideLbl = new Label(sideLabel, theme.accent);
		tbHeader.add(tbSideLbl).left().spaceRight(compact ? 6f : 8f);
		if (is24k) {
			tbHeader.add().growX();
		} else {
			tbHeader.add(codeBox).growX().minWidth(0f).height(27f).spaceRight(compact ? 6f : 10f);
		}

		final float tbBtnW = (!compact && MenuI18n.getActive() == MenuI18n.UiLanguage.EN) ? 34f : 30f;

		final TextButton tbNormalBtn = button(MenuI18n.t("rt.ui.tb.normal"), theme.tbModeIdle, () -> {
			rt.applyToolboxNormal(side);
			controller.markDirty();
		}, true);
		tbNormalBtn.setName("RT_PRESET_IDENTITY");
		tbNormalBtn.pad(0f);

		final TextButton tbMirrorBtn = button(MenuI18n.t("rt.ui.tb.mirror"), theme.tbModeIdle, () -> {
			rt.applyToolboxMirror(side);
			controller.markDirty();
		}, true);
		tbMirrorBtn.setName("RT_PRESET_MIRROR");
		tbMirrorBtn.pad(0f);

		final TextButton tbRandomBtn = button(MenuI18n.t("rt.ui.tb.random"), theme.tbModeIdle, () -> {
			rt.applyToolboxRandom(side);
			controller.markDirty();
		}, true);
		tbRandomBtn.setName("RT_MODE_OFF");
		tbRandomBtn.pad(0f);

		final TextButton tbGroupBtn = button(MenuI18n.t("rt.ui.tb.group"), theme.tbModeIdle, () -> {
			rt.toggleToolboxGroup(side);
			controller.markDirty();
		}, true);
		tbGroupBtn.setName("RT_TB_GROUP");
		tbGroupBtn.pad(0f);

		final TextButton tbLockBtn = button(MenuI18n.t("rt.ui.tb.lock"), theme.tbModeIdle, () -> {
			rt.toggleToolboxLockRandom(side);
			controller.markDirty();
		}, true);
		tbLockBtn.setName("RT_TB_LOCK");
		tbLockBtn.pad(0f);

		tbHeader.add(tbNormalBtn).size(tbBtnW, 27f).spaceRight(3f);
		tbHeader.add(tbMirrorBtn).size(tbBtnW, 27f).spaceRight(3f);
		tbHeader.add(tbRandomBtn).size(tbBtnW, 27f).spaceRight(3f);
		tbHeader.add(tbGroupBtn).size(tbBtnW, 27f).spaceRight(3f);
		tbHeader.add(tbLockBtn).size(tbBtnW, 27f);
		keyWell.add(tbHeader).growX().minWidth(0f).padBottom(6f).row();

		// 3b. Fixed 1-line terse active state/warning cue (0px height jump!)
		final Label cueLbl = truncate("", theme.faint);
		cueLbl.setAlignment(Align.left);
		keyWell.add(cueLbl).growX().minWidth(0f).left().padBottom(compact ? 6f : 8f).row();

		// 3c. Optional stored-length mismatch notice
		if (rt.isStoredFixedLanesLengthMismatch(side)) {
			final Label mismatch = new Label(MenuI18n.t("rt.ui.mismatch"), theme.hint);
			mismatch.setWrap(true);
			keyWell.add(mismatch).growX().minWidth(0f).left().padBottom(6f).row();
		}

		// 3d. Single-row draggable Toolbox KeyDeckWidget + RT_FLIP button (visualDeckSide controls left/right SC/wheel)
		final MenuWidgets.KeyDeckWidget deck = new MenuWidgets.KeyDeckWidget(
				theme, activeMode, visualDeckSide, rtc.isIncludeScratch(), compact,
				slotIdx -> {
					rt.clickLaneSlot(slotIdx);
					controller.markDirty();
				},
				(fromSlot, toSlot) -> {
					rt.dragMoveLaneSlot(side, fromSlot, toSlot);
					controller.markDirty();
				},
				() -> {
					rt.flipCurrentArrangement(side);
					controller.markDirty();
				});
		activeKeyDeck = deck;
		keyWell.add(deck).growX().minWidth(0f).row();
		keyOrderCard.add(keyWell).growX().minWidth(0f).row();
		content.add(keyOrderCard).row();

		// 4. Separate Quieter Utility Row BELOW Key-Order Card
		final Table utilityCard = new Table();
		utilityCard.setBackground(theme.cardBg);
		utilityCard.pad(8f, 10f, 8f, 10f);

		final Table utilRow = new Table();
		final TextButton shiftLeftBtn = button(MenuI18n.t("rt.ui.shiftLeft"), theme.quiet, () -> {
			rt.applyShiftPreset(side, 1);
			controller.markDirty();
		}, true);
		shiftLeftBtn.setName("RT_PRESET_SHIFT_LEFT");
		shiftLeftBtn.getLabel().setEllipsis(true);

		final TextButton shiftRightBtn = button(MenuI18n.t("rt.ui.shiftRight"), theme.quiet, () -> {
			rt.applyShiftPreset(side, -1);
			controller.markDirty();
		}, true);
		shiftRightBtn.setName("RT_PRESET_SHIFT_RIGHT");
		shiftRightBtn.getLabel().setEllipsis(true);

		final TextButton randomOnceBtn = button(MenuI18n.t("rt.ui.randomOnce"), theme.primary, () -> {
			rt.applyRandomPreset(side);
			controller.markDirty();
		}, true);
		randomOnceBtn.setName("RT_PRESET_RANDOM");
		randomOnceBtn.getLabel().setEllipsis(true);

		final TextButton fromReplayBtn = button(MenuI18n.t("rt.ui.fromReplay"), theme.quiet, () -> {
			rt.extractFromCurrentReplay(side);
			controller.markDirty();
		}, true);
		fromReplayBtn.setName("RT_PRESET_FROM_REPLAY");
		fromReplayBtn.getLabel().setEllipsis(true);

		utilRow.add(shiftLeftBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(5f);
		utilRow.add(shiftRightBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(5f);
		utilRow.add(randomOnceBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(5f);
		utilRow.add(fromReplayBtn).uniformX().fillX().minWidth(0f).height(btnH);
		utilityCard.add(utilRow).growX().minWidth(0f).padBottom(6f).row();

		// Mode quick-access strip (RT_MODE_MANUAL_FIXED / RT_MODE_CONSTRAINED_RANDOM) + RT_INCLUDE_SCRATCH toggle
		final TextButton manualModeBtn = button(MenuI18n.t(compact ? "rt.ui.modeManual" : "rt.ui.modeManualWide"), theme.quiet, () -> {
			rt.setArrangementMode(side, RandomTrainerConfig.ArrangementMode.MANUAL_FIXED);
			controller.markDirty();
		}, true);
		manualModeBtn.setName("RT_MODE_MANUAL_FIXED");
		manualModeBtn.getLabel().setEllipsis(true);

		final TextButton constrainedModeBtn = button(MenuI18n.t(compact ? "rt.ui.modeConstrained" : "rt.ui.modeConstrainedWide"), theme.quiet, () -> {
			rt.setArrangementMode(side, RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM);
			controller.markDirty();
		}, true);
		constrainedModeBtn.setName("RT_MODE_CONSTRAINED_RANDOM");
		constrainedModeBtn.getLabel().setEllipsis(true);

		final Table scratchRow = new Table();
		scratchRow.setBackground(theme.row);
		scratchRow.pad(5f, 8f, 5f, 8f);
		final Label scratchLbl = truncate(MenuI18n.t("rt.ui.scratch"), theme.normal);
		final MenuWidgets.ToggleSwitch scratchSwitch = new MenuWidgets.ToggleSwitch(
				theme, rtc.isIncludeScratch(),
				next -> {
					rt.setIncludeScratch(next);
					controller.markDirty();
				});
		scratchSwitch.setName("RT_INCLUDE_SCRATCH");

		final Table modeRow = new Table();
		if (compact) {
			modeRow.add(manualModeBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(5f);
			modeRow.add(constrainedModeBtn).uniformX().fillX().minWidth(0f).height(btnH);
			utilityCard.add(modeRow).growX().minWidth(0f).padBottom(6f).row();
			scratchRow.add(scratchLbl).growX().minWidth(0f).left().padRight(8f);
			scratchRow.add(scratchSwitch).right();
			utilityCard.add(scratchRow).growX().minWidth(0f).row();
		} else {
			modeRow.add(manualModeBtn).height(btnH).spaceRight(5f);
			modeRow.add(constrainedModeBtn).height(btnH).spaceRight(10f);
			scratchRow.add(scratchLbl).growX().minWidth(0f).left().padRight(8f);
			scratchRow.add(scratchSwitch).right();
			modeRow.add(scratchRow).growX().minWidth(0f);
			utilityCard.add(modeRow).growX().minWidth(0f).row();
		}

		// Recent-10 1-Click Lock Chips
		final List<int[]> recent = rt.getRecentPatterns(side);
		if (!recent.isEmpty()) {
			utilityCard.add(new Label(MenuI18n.t("rt.ui.recent"), theme.faint)).left().padTop(8f).padBottom(4f).row();
			final int recentPerRow = compact ? 2 : 4;
			final Table recentGrid = new Table();
			for (int i = 0; i < recent.size(); i++) {
				final int rIdx = i;
				final int[] pat = recent.get(i);
				final boolean matchLen = pat != null && pat.length == laneCount;
				final String digits = RandomTrainerConfig.formatLaneDigits(pat);
				final String text = matchLen ? digits : MenuI18n.tf("rt.ui.recentLanes", digits, pat != null ? pat.length : 0);
				final TextButton recBtn = button(text, theme.quiet, () -> {
					rt.lockRecentPattern(side, rIdx);
					controller.markDirty();
				}, true);
				recBtn.setName("RT_RECENT_" + i);
				recBtn.setDisabled(!matchLen);
				recBtn.getLabel().setEllipsis(true);
				final boolean endOfRow = ((i + 1) % recentPerRow == 0) || (i + 1 == recent.size());
				recentGrid.add(recBtn).uniformX().fillX().minWidth(0f).height(btnH)
						.spaceRight(endOfRow ? 0f : 5f)
						.padBottom(i + recentPerRow < recent.size() ? 5f : 0f);
				if (endOfRow) {
					recentGrid.row();
				}
			}
			utilityCard.add(recentGrid).growX().row();
		}
		content.add(utilityCard).row();

		inPlaceUpdaters.add(() -> {
			final RandomTrainerMenuController.RowId fId = focusedRandomTrainerRowId(rt);
			final RandomTrainerConfig curCfg = rt.getConfig();
			final RandomTrainerConfig.ArrangementMode curMode = rt.getArrangementMode(side);
			final boolean normOn = rt.isToolboxNormalActive(side);
			final boolean mirrOn = rt.isToolboxMirrorActive(side);
			final boolean randOn = rt.isToolboxRandomActive(side);
			final boolean grpOn = rt.isToolboxGroupActive(side);
			final boolean lckOn = rt.isToolboxLockRandomActive(side);

			if (sideBar != null) {
				sideBar.setSelected(rt.getActiveSide());
				sideBar.setOptionLabel(0, compactSideBarLabel(rt, 0));
				sideBar.setOptionLabel(1, compactSideBarLabel(rt, 1));
			}
			sideRow.setBackground(fId == RandomTrainerMenuController.RowId.SIDE_SWITCH ? theme.selected : theme.cardBg);
			if (fId == RandomTrainerMenuController.RowId.SIDE_SWITCH) focusedScrollTarget = sideRow;

			final int[] lanes = rt.getEffectiveFixedLanes(side);
			final int[] locks = lckOn ? rt.getEffectiveLockedPositions(side) : null;
			codeLbl.setText(randOn
					? "RANDOM"
					: formatDisplayArrangementCode(rt, activeMode, side, visualDeckSide, curCfg.isIncludeScratch(), lanes));
			codeLbl.setStyle(randOn ? theme.faint : (is24k ? theme.secondary : theme.emphasis));

			tbNormalBtn.setStyle(normOn ? theme.tbModeActive
					: (fId == RandomTrainerMenuController.RowId.PRESET_IDENTITY ? theme.focusAction : theme.tbModeIdle));
			tbMirrorBtn.setStyle(mirrOn ? theme.tbModeActive
					: (fId == RandomTrainerMenuController.RowId.PRESET_MIRROR ? theme.focusAction : theme.tbModeIdle));
			tbRandomBtn.setStyle(randOn ? theme.tbModeActive : theme.tbModeIdle);
			tbGroupBtn.setStyle(grpOn ? theme.tbModeActive : theme.tbModeIdle);
			tbLockBtn.setStyle(lckOn ? theme.tbModeActive : theme.tbModeIdle);

			final boolean needsRandomHint = (grpOn || lckOn) && !rt.isSideOptionRandom(side);
			int lockCount = 0;
			if (locks != null) {
				for (int v : locks) {
					if (v >= 0) lockCount++;
				}
			}
			final String cueText;
			final Label.LabelStyle cueStyle;
			if (needsRandomHint) {
				cueText = MenuI18n.t("rt.ui.cue.needRandom");
				cueStyle = theme.hint;
			} else if (lckOn && curCfg.isPendingManualOnce(side)) {
				cueText = MenuI18n.t("rt.ui.cue.nextPlayFixed");
				cueStyle = theme.accent;
			} else if (rt.getSelectedSwapSlot() >= 0) {
				cueText = MenuI18n.tf("rt.ui.cue.swapping", rt.getSelectedSwapSlot() + 1);
				cueStyle = theme.hint;
			} else if (lckOn) {
				cueText = MenuI18n.tf("rt.ui.cue.lockedCount", lockCount, lanes.length);
				cueStyle = theme.accent;
			} else if (grpOn) {
				cueText = MenuI18n.t("rt.ui.cue.group");
				cueStyle = theme.accent;
			} else {
				cueText = "";
				cueStyle = theme.faint;
			}
			cueLbl.setText(cueText);
			cueLbl.setStyle(cueStyle);

			deck.refreshToolbox(lanes, locks, grpOn, lckOn, randOn,
					rt.getSelectedSwapSlot(), idx -> rt.getLaneLabel(side, idx));

			shiftLeftBtn.setStyle(fId == RandomTrainerMenuController.RowId.PRESET_SHIFT_LEFT ? theme.focusAction : theme.quiet);
			shiftRightBtn.setStyle(fId == RandomTrainerMenuController.RowId.PRESET_SHIFT_RIGHT ? theme.focusAction : theme.quiet);
			randomOnceBtn.setStyle(theme.primary);
			fromReplayBtn.setStyle(fId == RandomTrainerMenuController.RowId.PRESET_FROM_REPLAY ? theme.focusAction : theme.quiet);
			if (fId == RandomTrainerMenuController.RowId.PRESET_SHIFT_LEFT) focusedScrollTarget = shiftLeftBtn;
			else if (fId == RandomTrainerMenuController.RowId.PRESET_SHIFT_RIGHT) focusedScrollTarget = shiftRightBtn;
			else if (fId == RandomTrainerMenuController.RowId.PRESET_RANDOM) focusedScrollTarget = randomOnceBtn;
			else if (fId == RandomTrainerMenuController.RowId.PRESET_FROM_REPLAY) focusedScrollTarget = fromReplayBtn;

			final boolean modeFoc = fId == RandomTrainerMenuController.RowId.ARRANGEMENT_MODE;
			manualModeBtn.setStyle(curMode == RandomTrainerConfig.ArrangementMode.MANUAL_FIXED ? theme.focusAction : theme.quiet);
			constrainedModeBtn.setStyle(curMode == RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM ? theme.focusAction : theme.quiet);
			modeRow.setBackground(modeFoc ? theme.selected : null);
			if (modeFoc) focusedScrollTarget = modeRow;

			final boolean scFoc = fId == RandomTrainerMenuController.RowId.INCLUDE_SCRATCH;
			scratchRow.setBackground(scFoc ? theme.selected : theme.row);
			scratchLbl.setStyle(scFoc ? theme.emphasis : theme.normal);
			scratchSwitch.setChecked(curCfg.isIncludeScratch());
			if (scFoc) focusedScrollTarget = scratchRow;
		});

		// 5. Constrained Random Section (Toolbox preview strip for GRP/LCK, full constraint controls for legacy CONSTRAINED_RANDOM)
		if (sideMode == RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM) {
			final boolean toolboxConstrained = groupActive || lockActive;
			addSectionHeading(content, MenuI18n.tf(
					toolboxConstrained ? "rt.ui.heading.sample" : "rt.ui.heading.constrained",
					sideLabel));
			final Table constrainedCard = new Table();
			constrainedCard.setBackground(theme.cardBg);
			constrainedCard.pad(8f, 10f, 8f, 10f);

			final Table sameColorRow;
			final Label scLbl;
			final MenuWidgets.ToggleSwitch scSwitch;
			final Table maxOrigRow;
			final Label moLbl;
			final Label moVal;
			final MenuWidgets.KeyDeckWidget lockDeck;

			if (!toolboxConstrained) {
				// Same-color ToggleSwitch
				sameColorRow = new Table();
				sameColorRow.setBackground(theme.row);
				sameColorRow.pad(6f, 10f, 6f, 8f);
				scLbl = truncate(MenuI18n.t("rt.ui.sameColor"), theme.normal);
				scSwitch = new MenuWidgets.ToggleSwitch(
						theme, rtc.isSameColor(side),
						next -> {
							rt.setSameColor(side, next);
							controller.markDirty();
						});
				scSwitch.setName("RT_SAME_COLOR");
				sameColorRow.add(scLbl).growX().minWidth(0f).left().padRight(8f);
				sameColorRow.add(scSwitch).right();
				constrainedCard.add(sameColorRow).growX().padBottom(6f).row();

				// Max original positions stepper
				maxOrigRow = new Table();
				maxOrigRow.setBackground(theme.row);
				maxOrigRow.pad(6f, 10f, 6f, 8f);
				moLbl = truncate(MenuI18n.t("rt.ui.maxOrig"), theme.normal);
				final Table moControls = new Table();
				moControls.defaults().spaceRight(4f);
				final TextButton moMinus = button("-", theme.miniIconBtn, () -> {
					rt.stepMaxOriginalPositions(-1);
					controller.markDirty();
				}, true);
				moMinus.setName("RT_MAX_ORIG_MINUS");
				moVal = truncate("", theme.normal);
				moVal.setAlignment(Align.center);
				final TextButton moPlus = button("+", theme.miniIconBtn, () -> {
					rt.stepMaxOriginalPositions(1);
					controller.markDirty();
				}, true);
				moPlus.setName("RT_MAX_ORIG_PLUS");
				moControls.add(moMinus).size(28f, btnH);
				moControls.add(moVal).width(compact ? 92f : 112f);
				moControls.add(moPlus).size(28f, btnH).spaceRight(0f);
				maxOrigRow.add(moLbl).growX().minWidth(0f).left().padRight(8f);
				maxOrigRow.add(moControls).right();
				constrainedCard.add(maxOrigRow).growX().padBottom(8f).row();

				// Legacy KeyDeckWidget in lockedMode (RT_LOCK_0..N)
				lockDeck = new MenuWidgets.KeyDeckWidget(
						theme, activeMode, visualDeckSide, rtc.isIncludeScratch(), true, compact,
						slotIdx -> {
							rt.cycleLockedPosition(side, slotIdx);
							controller.markDirty();
						});
				constrainedCard.add(lockDeck).growX().minWidth(0f).padBottom(8f).row();
			} else {
				sameColorRow = null;
				scLbl = null;
				scSwitch = null;
				maxOrigRow = null;
				moLbl = null;
				moVal = null;
				lockDeck = null;
			}

			// Fixed-structure feasibility preview row (always keeps label + RT_REROLL_PREVIEW + RT_CLEAR_LOCKS!)
			final Table previewRow = new Table();
			previewRow.pad(4f, 6f, 4f, 6f);
			final Label previewLbl = truncate("", theme.accent);
			final TextButton rerollBtn = button(MenuI18n.t("rt.ui.reroll"), theme.quiet, () -> {
				rt.rerollConstrainedPreview();
				controller.markDirty();
			}, true);
			rerollBtn.setName("RT_REROLL_PREVIEW");
			rerollBtn.getLabel().setEllipsis(true);
			final TextButton clearLocksBtn = button(MenuI18n.t("rt.ui.clearLocks"), theme.quiet, () -> {
				rt.clearLockedPositions(side);
				controller.markDirty();
			}, true);
			clearLocksBtn.setName("RT_CLEAR_LOCKS");
			clearLocksBtn.getLabel().setEllipsis(true);
			if (compact) {
				previewRow.add(previewLbl).colspan(2).growX().minWidth(0f).left().padBottom(5f).row();
				previewRow.add(rerollBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(5f);
				previewRow.add(clearLocksBtn).uniformX().fillX().minWidth(0f).height(btnH);
			} else {
				previewRow.add(previewLbl).growX().minWidth(0f).left().padRight(8f);
				previewRow.add(rerollBtn).height(btnH).spaceRight(6f);
				previewRow.add(clearLocksBtn).height(btnH);
			}
			constrainedCard.add(previewRow).growX().row();
			content.add(constrainedCard).row();

			inPlaceUpdaters.add(() -> {
				final RandomTrainerMenuController.RowId fId = focusedRandomTrainerRowId(rt);
				final RandomTrainerConfig curCfg = rt.getConfig();

				if (sameColorRow != null) {
					final boolean scFoc = fId == RandomTrainerMenuController.RowId.SAME_COLOR;
					sameColorRow.setBackground(scFoc ? theme.selected : theme.row);
					scLbl.setStyle(scFoc ? theme.emphasis : theme.normal);
					scSwitch.setChecked(curCfg.isSameColor(side));
					if (scFoc) focusedScrollTarget = sameColorRow;
				}
				if (maxOrigRow != null) {
					final boolean moFoc = fId == RandomTrainerMenuController.RowId.MAX_ORIGINAL_POSITIONS;
					maxOrigRow.setBackground(moFoc ? theme.selected : theme.row);
					moLbl.setStyle(moFoc ? theme.emphasis : theme.normal);
					moVal.setText(RandomTrainerMenuController.formatMaxOriginalPositions(curCfg.getMaxOriginalPositions()));
					moVal.setStyle(moFoc && controller.isAdjustMode() ? theme.accent : theme.normal);
					if (moFoc) focusedScrollTarget = maxOrigRow;
				}

				final int[] locks = rt.getEffectiveLockedPositions(side);
				int lockedCount = 0;
				for (int v : locks) {
					if (v >= 0) lockedCount++;
				}
				if (lockDeck != null) {
					lockDeck.refreshLocked(locks, idx -> rt.getLaneLabel(side, idx));
				}

				final boolean clFoc = fId == RandomTrainerMenuController.RowId.CLEAR_LOCKS;
				previewRow.setBackground(clFoc ? theme.selected : null);
				if (clFoc) focusedScrollTarget = previewRow;
				clearLocksBtn.setDisabled(lockedCount == 0);
				final int[] sample = rt.previewConstrainedPermutation(side);
				if (sample != null) {
					previewLbl.setText(MenuI18n.tf("rt.ui.samplePrefix", RandomTrainerConfig.formatLaneDigits(sample)));
					previewLbl.setStyle(theme.accent);
					rerollBtn.setDisabled(false);
				} else {
					previewLbl.setText(MenuI18n.t("rt.ui.infeasible"));
					previewLbl.setStyle(theme.error);
					rerollBtn.setDisabled(true);
				}
			});
		}

		// 6. Training Section (SmoothSlider for Speed + Stepper for Judge Rank)
		addSectionHeading(content, MenuI18n.t("rt.ui.heading.training"));
		final Table speedRow = new Table();
		speedRow.setBackground(theme.row);
		speedRow.pad(7f, 10f, 7f, 8f);
		final Label speedLbl = truncate(MenuI18n.t("rt.ui.speed"), theme.normal);
		final MenuWidgets.SmoothSlider speedSlider = new MenuWidgets.SmoothSlider(
				theme,
				RandomTrainerConfig.SPEED_MIN, RandomTrainerConfig.SPEED_MAX, 5f,
				rtc.getTrainingSpeedPercent(), rtc.getTrainingSpeedPercent() + "%",
				48f,
				"RT_SPEED_MINUS", "RT_SPEED_PLUS",
				() -> {
					rt.stepTrainingSpeed(-1);
					controller.markDirty();
				},
				() -> {
					rt.stepTrainingSpeed(1);
					controller.markDirty();
				},
				v -> {
					rt.setTrainingSpeedPercent(Math.round(v));
					controller.markDirty();
				});
		speedSlider.setTrackName("RT_SPEED_TRACK");
		final TextButton speedResetBtn = button(MenuI18n.t("rt.ui.speedReset"), theme.quiet, () -> {
			rt.setTrainingSpeedPercent(RandomTrainerConfig.SPEED_DEFAULT);
			controller.markDirty();
		}, true);
		speedResetBtn.setName("RT_SPEED_RESET");
		if (compact) {
			speedRow.add(speedLbl).colspan(2).growX().minWidth(0f).left().padBottom(5f).row();
			speedRow.add(speedSlider).growX().minWidth(0f).padRight(6f);
			speedRow.add(speedResetBtn).height(btnH).right();
		} else {
			speedRow.add(speedLbl).width(164f).left().padRight(8f);
			speedRow.add(speedSlider).growX().minWidth(0f).padRight(8f);
			speedRow.add(speedResetBtn).height(btnH).right();
		}
		content.add(speedRow).row();

		final Table judgeRow = new Table();
		judgeRow.setBackground(theme.row);
		judgeRow.pad(7f, 10f, 7f, 8f);
		final Label judgeLbl = truncate(MenuI18n.t("rt.ui.judge"), theme.normal);
		final Table judgeControls = new Table();
		judgeControls.defaults().spaceRight(4f);
		final TextButton judgeMinus = button("-", theme.miniIconBtn, () -> {
			rt.stepTrainingJudgeRank(-1);
			controller.markDirty();
		}, true);
		judgeMinus.setName("RT_JUDGE_MINUS");
		final Label judgeVal = truncate("", theme.normal);
		judgeVal.setAlignment(Align.center);
		final TextButton judgePlus = button("+", theme.miniIconBtn, () -> {
			rt.stepTrainingJudgeRank(1);
			controller.markDirty();
		}, true);
		judgePlus.setName("RT_JUDGE_PLUS");
		judgeControls.add(judgeMinus).size(28f, btnH);
		judgeControls.add(judgeVal).width(compact ? 116f : 148f);
		judgeControls.add(judgePlus).size(28f, btnH).spaceRight(0f);
		judgeRow.add(judgeLbl).growX().minWidth(0f).left().padRight(8f);
		judgeRow.add(judgeControls).right();
		content.add(judgeRow).row();

		inPlaceUpdaters.add(() -> {
			final RandomTrainerMenuController.RowId fId = focusedRandomTrainerRowId(rt);
			final RandomTrainerConfig curCfg = rt.getConfig();
			final int pct = curCfg.getTrainingSpeedPercent();
			final boolean speedMod = pct != RandomTrainerConfig.SPEED_DEFAULT;
			final boolean spFoc = fId == RandomTrainerMenuController.RowId.TRAINING_SPEED;
			speedRow.setBackground(spFoc ? theme.selected : theme.row);
			speedLbl.setStyle(spFoc ? theme.emphasis : theme.normal);
			speedSlider.updateState(pct, pct + "%", false, speedMod, spFoc && controller.isAdjustMode());
			speedResetBtn.setDisabled(!speedMod);
			if (spFoc) focusedScrollTarget = speedRow;

			final int jRank = curCfg.getTrainingJudgeRank();
			final boolean jFoc = fId == RandomTrainerMenuController.RowId.TRAINING_JUDGE_RANK;
			judgeRow.setBackground(jFoc ? theme.selected : theme.row);
			judgeLbl.setStyle(jFoc ? theme.emphasis : theme.normal);
			judgeVal.setText(RandomTrainerMenuController.formatJudgeRank(jRank));
			judgeVal.setStyle(jRank >= 0 ? theme.hint : (jFoc && controller.isAdjustMode() ? theme.accent : theme.normal));
			if (jFoc) focusedScrollTarget = judgeRow;
		});

		// 5. IR & Training Policy Section (3 ToggleSwitch rows with short status capsules)
		addSectionHeading(content, MenuI18n.t("rt.ui.heading.irPolicy"));
		buildRtPolicyToggleRow(content, rt,
				MenuI18n.t("rt.ui.manualIr"), "RT_MANUAL_IR", RandomTrainerMenuController.RowId.MANUAL_IR_POLICY,
				() -> rt.getConfig().getEffectiveManualIrPolicy() == RandomTrainerConfig.ManualIrPolicy.ALLOW_IR,
				checked -> { rt.toggleManualIrPolicy(); controller.markDirty(); },
				checked -> MenuI18n.t(checked
						? (!rt.previewProvenance().irUploadEligible() ? "rt.ui.ir.disabledThisPlay" : "rt.ui.ir.allowed")
						: "rt.ui.ir.blocked"),
				checked -> checked ? (!rt.previewProvenance().irUploadEligible() ? theme.hint : theme.accent) : theme.hint);

		buildRtPolicyToggleRow(content, rt,
				MenuI18n.t("rt.ui.constrainedIr"), "RT_CONSTRAINED_IR", RandomTrainerMenuController.RowId.CONSTRAINED_IR_POLICY,
				() -> rt.getConfig().getEffectiveConstrainedIrPolicy() == RandomTrainerConfig.ManualIrPolicy.ALLOW_IR,
				checked -> { rt.toggleConstrainedIrPolicy(); controller.markDirty(); },
				checked -> MenuI18n.t(checked
						? (!rt.previewProvenance().irUploadEligible() ? "rt.ui.ir.disabledThisPlay" : "rt.ui.ir.allowed")
						: "rt.ui.ir.blocked"),
				checked -> checked ? (!rt.previewProvenance().irUploadEligible() ? theme.hint : theme.accent) : theme.hint);

		buildRtPolicyToggleRow(content, rt,
				MenuI18n.t("rt.ui.constrainedTraining"), "RT_CONSTRAINED_TRAINING", RandomTrainerMenuController.RowId.CONSTRAINED_AS_TRAINING,
				() -> rt.getConfig().isConstrainedTreatedAsTraining(),
				checked -> { rt.toggleConstrainedAsTraining(); controller.markDirty(); },
				checked -> MenuI18n.t(checked ? "rt.ui.policy.training" : "rt.ui.policy.ranked"),
				checked -> checked ? theme.error : theme.faint);

		// 6. Bottom Reset Strip
		final Table resetRow = new Table();
		resetRow.pad(6f, 4f, 2f, 4f);
		final TextButton resetSideBtn = button(MenuI18n.t("rt.ui.resetSide"), theme.quiet, () -> {
			rt.resetSide(side);
			controller.markDirty();
		}, true);
		resetSideBtn.setName("RT_RESET_SIDE");
		resetSideBtn.getLabel().setEllipsis(true);
		final TextButton resetTrainBtn = button(MenuI18n.t("rt.ui.resetTraining"), theme.quiet, () -> {
			rt.resetTraining();
			controller.markDirty();
		}, true);
		resetTrainBtn.setName("RT_RESET_TRAINING");
		resetTrainBtn.getLabel().setEllipsis(true);
		final TextButton resetAllBtn = button(MenuI18n.t("rt.ui.resetAll"), theme.danger, () -> {
			rt.resetAll();
			controller.markDirty();
		}, true);
		resetAllBtn.setName("RT_RESET_ALL");
		resetAllBtn.getLabel().setEllipsis(true);
		resetRow.add(resetSideBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(6f);
		resetRow.add(resetTrainBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(6f);
		resetRow.add(resetAllBtn).uniformX().fillX().minWidth(0f).height(btnH);
		content.add(resetRow).row();

		inPlaceUpdaters.add(() -> {
			final RandomTrainerMenuController.RowId fId = focusedRandomTrainerRowId(rt);
			final boolean rs = fId == RandomTrainerMenuController.RowId.RESET_SIDE;
			final boolean rtF = fId == RandomTrainerMenuController.RowId.RESET_TRAINING;
			final boolean ra = fId == RandomTrainerMenuController.RowId.RESET_ALL;
			resetRow.setBackground((rs || rtF || ra) ? theme.selected : null);
			resetSideBtn.setStyle(rs ? theme.focusAction : theme.quiet);
			resetTrainBtn.setStyle(rtF ? theme.focusAction : theme.quiet);
			if (rs || rtF || ra) focusedScrollTarget = resetRow;
		});
	}

	private void buildRtPolicyToggleRow(
			Table content,
			RandomTrainerMenuController rt,
			String labelText,
			String switchName,
			RandomTrainerMenuController.RowId rowId,
			java.util.function.BooleanSupplier checkedSupplier,
			java.util.function.Consumer<Boolean> onToggle,
			java.util.function.Function<Boolean, String> pillTextFn,
			java.util.function.Function<Boolean, Label.LabelStyle> pillStyleFn) {
		final Table row = new Table();
		row.setBackground(theme.row);
		row.pad(7f, 10f, 7f, 8f);
		final Label label = truncate(labelText, theme.normal);
		final Label pillLbl = truncate("", theme.faint);
		final Table pill = new Table();
		pill.setBackground(theme.keycap);
		pill.pad(2f, 7f, 2f, 7f);
		pill.add(pillLbl);
		pill.setTouchable(Touchable.disabled);
		final MenuWidgets.ToggleSwitch sw = new MenuWidgets.ToggleSwitch(
				theme, checkedSupplier.getAsBoolean(), onToggle);
		sw.setName(switchName);
		row.add(label).growX().minWidth(0f).left().padRight(8f);
		row.add(pill).padRight(8f).right();
		row.add(sw).right();
		content.add(row).row();

		inPlaceUpdaters.add(() -> {
			final boolean checked = checkedSupplier.getAsBoolean();
			final boolean foc = focusedRandomTrainerRowId(rt) == rowId;
			row.setBackground(foc ? theme.selected : theme.row);
			label.setStyle(foc ? theme.emphasis : theme.normal);
			pillLbl.setText(pillTextFn.apply(checked));
			pillLbl.setStyle(pillStyleFn.apply(checked));
			sw.setChecked(checked);
			if (foc) focusedScrollTarget = row;
		});
	}

	private static String formatDisplayArrangementCode(
			RandomTrainerMenuController rt,
			Mode mode,
			int logicalSide,
			int visualDeckSide,
			boolean includeScratch,
			int[] lanes) {
		if (lanes == null || lanes.length == 0) {
			return "";
		}
		if (!includeScratch || mode == null) {
			return RandomTrainerConfig.formatLaneDigits(lanes);
		}
		final boolean isBeat = mode == Mode.BEAT_5K || mode == Mode.BEAT_7K
				|| mode == Mode.BEAT_10K || mode == Mode.BEAT_14K;
		final boolean is24k = mode == Mode.KEYBOARD_24K || mode == Mode.KEYBOARD_24K_DOUBLE;
		if (!isBeat && !is24k) {
			return RandomTrainerConfig.formatLaneDigits(lanes);
		}
		final int n = lanes.length;
		final int[] order = new int[n];
		if (isBeat) {
			final int playable = (mode == Mode.BEAT_5K || mode == Mode.BEAT_10K) ? 5 : 7;
			if (n > playable && visualDeckSide == 0) {
				order[0] = playable;
				for (int i = 0; i < playable; i++) {
					order[i + 1] = i;
				}
			} else {
				for (int i = 0; i < n; i++) {
					order[i] = i;
				}
			}
		} else {
			if (n >= 26 && visualDeckSide == 0) {
				order[0] = 24;
				order[1] = 25;
				for (int i = 0; i < 24; i++) {
					order[i + 2] = i;
				}
			} else {
				for (int i = 0; i < n; i++) {
					order[i] = i;
				}
			}
		}
		final StringBuilder sb = new StringBuilder(n * 3);
		for (int i = 0; i < n; i++) {
			if (i > 0) {
				sb.append(',');
			}
			sb.append(rt.getLaneLabel(logicalSide, lanes[order[i]]));
		}
		return sb.toString();
	}

	private static String compactSideBarLabel(RandomTrainerMenuController rt, int s) {
		final String prefix = s == 0 ? "1P" : "2P";
		final RandomTrainerConfig.ArrangementMode mode = rt.getArrangementMode(s);
		if (mode == RandomTrainerConfig.ArrangementMode.OFF) {
			return prefix + " · " + MenuI18n.t("rt.ui.sideBar.random");
		}
		if (mode == RandomTrainerConfig.ArrangementMode.MANUAL_FIXED) {
			if (rt.isStoredFixedLanesLengthMismatch(s)) {
				return prefix + " · " + MenuI18n.t("rt.ui.sideBar.mismatch");
			}
			final String digits = RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(s));
			return prefix + " · " + (digits.length() <= 7 ? digits : MenuI18n.t("rt.ui.sideBar.fixed"));
		}
		final boolean grp = rt.isToolboxGroupActive(s);
		final boolean lck = rt.isToolboxLockRandomActive(s);
		final String shortTag = MenuI18n.t((grp && lck) ? "rt.ui.sideBar.groupLock"
				: (lck ? "rt.ui.sideBar.lock" : (grp ? "rt.ui.sideBar.group" : "rt.ui.sideBar.constrained")));
		int lockCount = 0;
		for (int v : rt.getEffectiveLockedPositions(s)) {
			if (v >= 0) lockCount++;
		}
		final StringBuilder sb = new StringBuilder(prefix).append(" · ").append(shortTag);
		if (lockCount > 0) {
			sb.append(' ').append(lockCount);
		}
		if ((grp || lck) && !rt.isSideOptionRandom(s)) {
			sb.append('*');
		}
		return sb.toString();
	}

	private RandomTrainerMenuController.RowId focusedRandomTrainerRowId(RandomTrainerMenuController rt) {
		final List<RandomTrainerMenuController.NavRow> navRows = rt.getNavRows();
		final int idx = controller.getFocusedIndex();
		return (idx >= 0 && idx < navRows.size()) ? navRows.get(idx).id() : null;
	}

	// ---- View.SYSTEM_SETTINGS (SegmentedBar Tabs + ToggleSwitch + Volume SmoothSliders) --------

	private void buildSystemSettingsBody(Table content, float contentW, boolean compact) {
		final SystemSettingsController sys = controller.getSystemSettingsController();
		if (sys == null) {
			content.add(new Label(MenuI18n.t("sys.ui.notReady"), theme.faint)).row();
			return;
		}
		final float tabH = compact ? 28f : 31f;
		final List<MenuWidgets.SegmentedBar.Option<SystemSettingsController.Tab>> tabOpts = new ArrayList<>();
		for (SystemSettingsController.Tab t : SystemSettingsController.Tab.values()) {
			tabOpts.add(new MenuWidgets.SegmentedBar.Option<>(t, t.label(), "SYSTEM_TAB_" + t.name()));
		}
		final MenuWidgets.SegmentedBar<SystemSettingsController.Tab> tabBar = new MenuWidgets.SegmentedBar<>(
				theme, tabOpts, sys.getActiveTab(), tabH,
				tab -> controller.selectSystemSettingsTab(tab));
		content.add(tabBar).row();

		inPlaceUpdaters.add(() -> tabBar.setSelected(sys.getActiveTab()));

		// UI Language 3-way switcher at top of Display tab (persisted to config_player.json only; never touches config_sys.json)
		final int rowOffset = sys.getActiveTab() == SystemSettingsController.Tab.DISPLAY ? 1 : 0;
		if (rowOffset > 0) {
			buildMenuLanguageRow(content, compact);
		}

		final List<SystemSettingsController.SettingRow> rows = sys.getActiveRows();
		if (rows.isEmpty()) {
			content.add(new Label(MenuI18n.t("sys.ui.empty"), theme.faint)).padTop(8f).row();
			return;
		}

		for (int i = 0; i < rows.size(); i++) {
			final int idx = i;
			final int focusIdx = i + rowOffset;
			final SystemSettingsController.SettingRow initial = rows.get(i);
			buildSystemSettingRow(content, sys, idx, focusIdx, initial, compact);
		}
	}

	private void buildMenuLanguageRow(Table content, boolean compact) {
		final float h = compact ? 26f : 28f;
		final Table item = new Table();
		item.setBackground(theme.row);
		item.pad(7f, 10f, 7f, 8f);

		final Label nameLbl = truncate(MenuI18n.t("sys.menuLanguage"), theme.normal);
		final Label autoTagLbl = new Label("", theme.accent);
		final Label hintLbl = truncate(MenuI18n.t("sys.menuLanguageHint"), theme.faint);

		final MenuWidgets.SegmentedBar<String> langBar = new MenuWidgets.SegmentedBar<>(
				theme,
				List.of(
						new MenuWidgets.SegmentedBar.Option<>("AUTO", "AUTO", "MENU_LANG_AUTO"),
						new MenuWidgets.SegmentedBar.Option<>("JA", MenuI18n.t("menu.lang.pref.ja"), "MENU_LANG_JA"),
						new MenuWidgets.SegmentedBar.Option<>("EN", MenuI18n.t("menu.lang.pref.en"), "MENU_LANG_EN")),
				controller.getMenuLanguage(),
				h - 2f,
				pref -> controller.setMenuLanguage(pref));

		if (compact) {
			final Table top = new Table();
			top.left();
			top.add(nameLbl).growX().minWidth(0f).left();
			top.add(autoTagLbl).right().padLeft(6f);
			item.add(top).growX().minWidth(0f).row();
			item.add(langBar).growX().minWidth(0f).padTop(5f).row();
			item.add(hintLbl).growX().minWidth(0f).left().padTop(3f).row();
		} else {
			final Table info = new Table();
			info.left();
			final Table titleLine = new Table();
			titleLine.left();
			titleLine.add(nameLbl).left();
			titleLine.add(autoTagLbl).left().padLeft(8f);
			info.add(titleLine).growX().minWidth(0f).left().row();
			info.add(hintLbl).growX().minWidth(0f).left().padTop(3f);
			item.add(info).growX().minWidth(0f);
			item.add(langBar).width(248f).right().padLeft(10f);
		}
		content.add(item).row();

		inPlaceUpdaters.add(() -> {
			final boolean foc = controller.getFocusedIndex() == 0;
			item.setBackground(foc ? theme.selected : theme.row);
			nameLbl.setStyle(foc ? theme.emphasis : theme.normal);
			final String pref = controller.getMenuLanguage();
			langBar.setSelected(pref);
			final boolean isAuto = "AUTO".equals(pref);
			autoTagLbl.setText(isAuto ? MenuI18n.tf("sys.menuLanguageAutoTag", controller.getEffectiveLanguageTag()) : "");
			autoTagLbl.setVisible(isAuto);
			if (foc) focusedScrollTarget = item;
		});
	}

	private void buildSystemSettingRow(
			Table content,
			SystemSettingsController sys,
			int idx,
			int focusIdx,
			SystemSettingsController.SettingRow initial,
			boolean compact) {
		final Table item = new Table();
		item.setBackground(theme.row);
		item.pad(7f, 10f, 7f, 8f);

		final Label nameLbl = truncate(initial.label(), theme.normal);
		final Label timingLbl = new Label(initial.timing().label(), timingStyle(initial.timing()));
		final Table pendingBadge = theme.badge(MenuI18n.t("sys.ui.pendingBadge"), theme.hint, theme.keycap);
		final Label hintLbl = truncate("", theme.faint);
		final Table metaLine = new Table();
		metaLine.left();
		metaLine.add(timingLbl).left();
		metaLine.add(pendingBadge).padLeft(6f);
		metaLine.add(hintLbl).growX().minWidth(0f).left().padLeft(6f);

		final Table ctrlHolder = new Table();
		final java.util.function.Consumer<SystemSettingsController.SettingRow> ctrlUpdater =
				createSystemRowControl(ctrlHolder, sys, initial, focusIdx, compact);

		final boolean sliderRow = isVolumeSetting(initial.id());
		if (compact) {
			if (sliderRow) {
				item.add(nameLbl).growX().minWidth(0f).left().row();
				item.add(ctrlHolder).growX().minWidth(0f).padTop(5f).row();
				item.add(metaLine).growX().minWidth(0f).left().padTop(4f).row();
			} else {
				item.add(nameLbl).growX().minWidth(0f).left();
				item.add(ctrlHolder).right().padLeft(6f).row();
				item.add(metaLine).colspan(2).growX().minWidth(0f).left().padTop(4f).row();
			}
		} else {
			final Table info = new Table();
			info.left();
			info.add(nameLbl).growX().minWidth(0f).left().row();
			info.add(metaLine).growX().minWidth(0f).left().padTop(3f);
			item.add(info).growX().minWidth(0f);
			item.add(ctrlHolder).right().padLeft(10f);
		}
		content.add(item).row();

		inPlaceUpdaters.add(() -> {
			final List<SystemSettingsController.SettingRow> curRows = sys.getActiveRows();
			if (idx >= curRows.size()) return;
			final SystemSettingsController.SettingRow cur = curRows.get(idx);
			final boolean foc = controller.getFocusedIndex() == focusIdx;
			item.setBackground(foc ? theme.selected : theme.row);
			nameLbl.setStyle(foc ? theme.emphasis : theme.normal);
			timingLbl.setText(cur.timing().label());
			timingLbl.setStyle(timingStyle(cur.timing()));
			pendingBadge.setVisible(cur.pendingRestart());
			hintLbl.setText(cur.hint() != null && !cur.hint().isBlank() ? "· " + cur.hint() : "");
			ctrlUpdater.accept(cur);
			if (foc) focusedScrollTarget = item;
		});
	}

	private java.util.function.Consumer<SystemSettingsController.SettingRow> createSystemRowControl(
			Table holder, SystemSettingsController sys,
			SystemSettingsController.SettingRow initial, int idx, boolean compact) {
		final float h = compact ? 26f : 29f;
		final SystemSettingsController.SettingId id = initial.id();

		// Volume rows -> SmoothSlider (0..1, step 0.05)
		if (isVolumeSetting(id)) {
			final float initVol = readVolumeValue(id);
			final MenuWidgets.SmoothSlider slider = new MenuWidgets.SmoothSlider(
					theme, 0f, 1f, SystemSettingsController.VOLUME_STEP,
					initVol, initial.formattedValue(),
					52f,
					"SYS_MINUS_" + id.name(),
					"SYS_PLUS_" + id.name(),
					() -> { sys.step(id, -1); controller.markDirty(); },
					() -> { sys.step(id, 1); controller.markDirty(); },
					v -> {
						applyVolumeValue(sys, id, v);
						controller.markDirty();
					});
			slider.setTrackName("SYS_SLIDER_" + id.name());
			if (compact) {
				holder.add(slider).growX().minWidth(0f);
			} else {
				holder.add(slider).width(248f).right();
			}
			return row -> slider.updateState(
					readVolumeValue(id), row.formattedValue(), !row.enabled(),
					row.pendingRestart(), controller.getFocusedIndex() == idx && controller.isAdjustMode());
		}

		switch (initial.kind()) {
			case TOGGLE -> {
				final MenuWidgets.ToggleSwitch sw = new MenuWidgets.ToggleSwitch(
						theme, isSystemToggleOn(initial.formattedValue()),
						next -> {
							sys.activate(id);
							controller.markDirty();
						});
				sw.setName("SYS_" + id.name());
				holder.add(sw).right();
				return row -> {
					sw.setChecked(isSystemToggleOn(row.formattedValue()));
					sw.setDisabled(!row.enabled());
				};
			}
			case CHOICE -> {
				final TextButton minus = button("-", theme.miniIconBtn, () -> {
					sys.step(id, -1);
					controller.markDirty();
				}, true);
				final TextButton plus = button("+", theme.miniIconBtn, () -> {
					sys.step(id, 1);
					controller.markDirty();
				}, true);
				final Label val = truncate(initial.formattedValue(), theme.normal);
				val.setAlignment(Align.center);
				holder.add(minus).size(28f, h).spaceRight(4f);
				holder.add(val).width(compact ? 116f : 164f);
				holder.add(plus).size(28f, h).padLeft(4f);
				return row -> {
					minus.setDisabled(!row.enabled());
					plus.setDisabled(!row.enabled());
					val.setText(row.formattedValue());
					val.setStyle(!row.enabled() ? theme.faint
							: (controller.getFocusedIndex() == idx && controller.isAdjustMode() ? theme.accent : theme.normal));
				};
			}
			case STEPPER -> {
				final boolean fine = !compact && hasFineStep(id);
				final TextButton coarseMinus = fine ? button("<<", theme.miniIconBtn, () -> {
					sys.step(id, -1);
					controller.markDirty();
				}, true) : null;
				final TextButton minus = button("-", theme.miniIconBtn, () -> {
					if (fine) sys.stepFine(id, -1); else sys.step(id, -1);
					controller.markDirty();
				}, true);
				final Label val = truncate(initial.formattedValue(), theme.normal);
				val.setAlignment(Align.center);
				final TextButton plus = button("+", theme.miniIconBtn, () -> {
					if (fine) sys.stepFine(id, 1); else sys.step(id, 1);
					controller.markDirty();
				}, true);
				final TextButton coarsePlus = fine ? button(">>", theme.miniIconBtn, () -> {
					sys.step(id, 1);
					controller.markDirty();
				}, true) : null;
				if (fine) {
					holder.add(coarseMinus).size(30f, h).spaceRight(3f);
					holder.add(minus).size(26f, h).spaceRight(4f);
					holder.add(val).width(96f);
					holder.add(plus).size(26f, h).padLeft(4f).spaceRight(3f);
					holder.add(coarsePlus).size(30f, h);
				} else {
					holder.add(minus).size(28f, h).spaceRight(4f);
					holder.add(val).width(compact ? 94f : 112f);
					holder.add(plus).size(28f, h).padLeft(4f);
				}
				return row -> {
					if (coarseMinus != null) coarseMinus.setDisabled(!row.enabled());
					minus.setDisabled(!row.enabled());
					plus.setDisabled(!row.enabled());
					if (coarsePlus != null) coarsePlus.setDisabled(!row.enabled());
					val.setText(row.formattedValue());
					val.setStyle(!row.enabled() ? theme.faint
							: (controller.getFocusedIndex() == idx && controller.isAdjustMode() ? theme.accent : theme.normal));
				};
			}
			case ACTION -> {
				final TextButton actionBtn = button(initial.formattedValue(),
						initial.enabled() ? theme.primary : theme.quiet, () -> {
							sys.activate(id);
							controller.markDirty();
						}, true);
				actionBtn.setName("SYS_" + id.name());
				actionBtn.getLabel().setEllipsis(true);
				holder.add(actionBtn).minWidth(compact ? 100f : 124f).height(h);
				return row -> {
					actionBtn.setText(row.formattedValue());
					actionBtn.setDisabled(!row.enabled());
					actionBtn.setStyle(row.enabled() ? theme.primary : theme.quiet);
				};
			}
			case INFO -> {
				final Label val = truncate(initial.formattedValue(), theme.secondary);
				val.setAlignment(Align.right);
				holder.add(val).width(compact ? 136f : 220f).right();
				return row -> val.setText(row.formattedValue());
			}
		}
		return row -> {};
	}

	private static boolean isSystemToggleOn(String formatted) {
		if (formatted == null || formatted.isEmpty()) {
			return false;
		}
		final String onEn = MenuI18n.t(MenuI18n.UiLanguage.EN, "common.on");
		final String onJa = MenuI18n.t(MenuI18n.UiLanguage.JA, "common.on");
		return formatted.equals(onEn) || formatted.equals(onJa)
				|| formatted.startsWith(onEn + " ") || formatted.startsWith(onJa + " ")
				|| formatted.startsWith(onEn + "(") || formatted.startsWith(onJa + "(");
	}

	private static boolean isVolumeSetting(SystemSettingsController.SettingId id) {
		return id == SystemSettingsController.SettingId.SYSTEM_VOLUME
				|| id == SystemSettingsController.SettingId.KEY_VOLUME
				|| id == SystemSettingsController.SettingId.BG_VOLUME;
	}

	private float readVolumeValue(SystemSettingsController.SettingId id) {
		final Config cfg = main.getConfig();
		final AudioConfig audio = cfg != null ? cfg.getAudioConfig() : null;
		if (audio == null) return 0.5f;
		return switch (id) {
			case SYSTEM_VOLUME -> audio.getSystemvolume();
			case KEY_VOLUME -> audio.getKeyvolume();
			case BG_VOLUME -> audio.getBgvolume();
			default -> 0.5f;
		};
	}

	private static void applyVolumeValue(
			SystemSettingsController sys, SystemSettingsController.SettingId id, float v) {
		switch (id) {
			case SYSTEM_VOLUME -> sys.setSystemVolume(v);
			case KEY_VOLUME -> sys.setKeyVolume(v);
			case BG_VOLUME -> sys.setBgVolume(v);
			default -> {}
		}
	}

	private Label.LabelStyle timingStyle(SystemSettingsController.Timing timing) {
		if (timing == null) return theme.faint;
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

	// ---- View.PRESETS --------------------------------------------------------------------------

	private void buildPresetsBody(Table content, boolean compact) {
		final Table targetRow = new Table();
		targetRow.setBackground(theme.cardBg);
		targetRow.pad(8f, 10f, 8f, 10f);
		targetRow.add(new Label(MenuI18n.t("ui.preset.target"), theme.secondary)).spaceRight(8f);
		final TextButton targetBtn = button("", theme.focusAction, () -> controller.cyclePresetApplyTarget(1), true);
		targetRow.add(targetBtn).height(28f);
		targetRow.add().expandX();
		content.add(targetRow).row();

		inPlaceUpdaters.add(() -> targetBtn.setText(InGameMenuController.tierLabel(controller.getPresetApplyTarget())));

		final List<InGameMenuController.PresetRow> initial = controller.getPresetRows();
		for (int i = 0; i < initial.size(); i++) {
			final int idx = i;
			final var r = initial.get(i);
			final Table card = new Table();
			card.setBackground(theme.row);
			card.pad(10f, 12f, 10f, 10f);

			final Label nameLbl = truncate(r.name(), theme.normal);
			final Label sumLbl = truncate(r.empty() ? MenuI18n.t("ui.preset.empty") : r.summary(), theme.faint);
			final Table info = new Table();
			info.left();
			info.add(nameLbl).growX().minWidth(0f).left().row();
			info.add(sumLbl).growX().minWidth(0f).left().padTop(3f);

			final Table actions = new Table();
			actions.defaults().spaceRight(6f).height(28f);
			final TextButton saveBtn = button(MenuI18n.t("ui.preset.save"), theme.quiet, () -> controller.savePreset(r.slot()), true);
			final TextButton applyBtn = button(MenuI18n.t("ui.preset.apply"), theme.focusAction,
					() -> controller.applyPreset(r.slot(), controller.getPresetApplyTarget()), true);
			final TextButton clearBtn = button(MenuI18n.t("ui.preset.clear"), theme.danger, () -> controller.clearPreset(r.slot()), true);
			actions.add(saveBtn);
			actions.add(applyBtn);
			actions.add(clearBtn).spaceRight(0f);

			card.add(info).growX().minWidth(0f);
			if (compact) card.row();
			card.add(actions).right().padTop(compact ? 6f : 0f);
			content.add(card).row();

			inPlaceUpdaters.add(() -> {
				final List<InGameMenuController.PresetRow> latest = controller.getPresetRows();
				if (idx >= latest.size()) return;
				final var cur = latest.get(idx);
				final boolean foc = controller.getFocusedIndex() == idx;
				card.setBackground(foc ? theme.selected : theme.row);
				nameLbl.setText(cur.name());
				nameLbl.setStyle(foc ? theme.emphasis : theme.normal);
				sumLbl.setText(cur.empty() ? MenuI18n.t("ui.preset.empty") : cur.summary());
				applyBtn.setDisabled(cur.empty());
				clearBtn.setDisabled(cur.empty());
				if (foc) focusedScrollTarget = card;
			});
		}
	}

	// ---- View.PLAYER_PROFILE -------------------------------------------------------------------

	private void buildPlayerProfileBody(Table content, boolean compact) {
		final List<String> players = controller.getAvailablePlayerIds();
		if (players.isEmpty()) {
			content.add(new Label(MenuI18n.t("ui.profile.empty"), theme.faint)).row();
			return;
		}
		content.add(truncate(MenuI18n.t("ui.profile.restartNote"), theme.secondary)).padBottom(4f).row();
		for (int i = 0; i < players.size(); i++) {
			final int idx = i;
			final String id = players.get(i);
			final Table row = new Table();
			row.setBackground(theme.row);
			row.pad(10f, 12f, 10f, 10f);
			final Image icon = theme.icon(Symbol.USER, theme.cMuted);
			final Label nameLbl = truncate(id, theme.normal);
			final Label statusLbl = new Label("", theme.accent);
			final TextButton switchBtn = button(MenuI18n.t("ui.profile.switch"), theme.quiet, () -> controller.requestSwitchToPlayer(id), true);

			row.add(icon).size(20f).spaceRight(10f);
			row.add(nameLbl).growX().minWidth(0f).left();
			row.add(statusLbl).padRight(6f);
			row.add(switchBtn).height(30f);
			content.add(row).row();

			inPlaceUpdaters.add(() -> {
				final String activeId = controller.getActivePlayerId();
				final String pendingId = controller.getPendingPlayerSwitchId();
				final boolean isActive = id.equals(activeId);
				final boolean isPending = id.equals(pendingId);
				final boolean foc = controller.getFocusedIndex() == idx;
				row.setBackground(foc ? theme.selected : theme.row);
				icon.setColor(foc ? theme.cAccent : (isActive ? theme.cAccent : theme.cMuted));
				nameLbl.setStyle(foc ? theme.emphasis : theme.normal);
				if (isPending || isActive) {
					statusLbl.setVisible(true);
					statusLbl.setText(MenuI18n.t(isPending ? "ui.profile.nextLaunch" : "ui.profile.active"));
					statusLbl.setStyle(isPending ? theme.hint : theme.accent);
					switchBtn.setVisible(false);
					switchBtn.setDisabled(true);
				} else {
					statusLbl.setVisible(false);
					switchBtn.setVisible(true);
					switchBtn.setDisabled(false);
				}
				if (foc) focusedScrollTarget = row;
			});
		}
	}

	// ---- View.MODS (In-Memory Extension Seam: List & Detail View) ------------------------------

	private void buildModsBody(Table content, float contentW, boolean compact) {
		final String selectedId = controller.getSelectedModId();
		if (selectedId != null) {
			buildModDetailBody(content, selectedId, compact);
			return;
		}
		final List<ModMenuRegistry.RegisteredMod> mods = controller.getModMenuRegistry().getLoadedMods();
		if (mods.isEmpty()) {
			final Table emptyCard = new Table();
			emptyCard.setBackground(theme.cardBg);
			emptyCard.pad(compact ? 14f : 18f);
			emptyCard.left();
			final Table head = new Table();
			head.left();
			head.add(theme.icon(Symbol.PLUG, theme.cMuted)).size(18f).spaceRight(8f);
			head.add(truncate(MenuI18n.t("mods.ui.empty"), theme.secondary)).growX().minWidth(0f).left();
			emptyCard.add(head).growX().minWidth(0f).row();
			content.add(emptyCard).row();
			return;
		}

		for (int i = 0; i < mods.size(); i++) {
			final int idx = i;
			final ModMenuRegistry.RegisteredMod mod = mods.get(i);
			final Table card = new Table();
			card.setBackground(theme.row);
			card.pad(10f, 12f, 10f, 10f);

			final boolean isError = mod.isReadOnlyError();
			final boolean hasGroups = !mod.groups().isEmpty();
			final Image icon = theme.icon(Symbol.PLUG, isError ? theme.cDanger : theme.cAccent);
			final String title = mod.name() != null && !mod.name().isBlank() ? mod.name() : String.valueOf(mod.id());
			final String ver = (mod.version() != null && !mod.version().isBlank()) ? "  " + mod.version() : "";
			final Label nameLbl = truncate(title + ver, theme.normal);
			final String subText;
			final Label.LabelStyle subStyle;
			if (isError) {
				subText = mod.conflictOrError();
				subStyle = theme.error;
			} else if (!hasGroups) {
				final String fb = mod.fallbackHint();
				subText = (fb != null && !fb.isBlank()) ? fb : MenuI18n.t("mods.ui.fallback");
				subStyle = theme.secondary;
			} else {
				subText = MenuI18n.tf("mods.ui.groupCount", mod.id(), mod.groups().size());
				subStyle = theme.faint;
			}
			final Label subLbl = truncate(subText, subStyle);

			final Table info = new Table();
			info.left();
			info.add(nameLbl).growX().minWidth(0f).left().row();
			info.add(subLbl).growX().minWidth(0f).left().padTop(3f);

			card.add(icon).size(18f).spaceRight(10f);
			card.add(info).growX().minWidth(0f).padRight(8f);

			if (!isError && hasGroups) {
				final TextButton openBtn = button(MenuI18n.t("mods.ui.open"), theme.focusAction, () -> controller.openModDetail(mod.id()), true);
				openBtn.setName("MOD_OPEN_" + mod.id());
				card.add(openBtn).height(30f).right();
			} else if (isError) {
				card.add(theme.badge(MenuI18n.t("mods.ui.errorReadOnly"), theme.error, theme.keycap)).right();
			} else {
				card.add(theme.badge(MenuI18n.t("mods.ui.readOnly"), theme.faint, theme.keycap)).right();
			}
			content.add(card).row();

			inPlaceUpdaters.add(() -> {
				final boolean foc = controller.getFocusedIndex() == idx;
				card.setBackground(foc ? theme.selected : theme.row);
				nameLbl.setStyle(foc ? theme.emphasis : theme.normal);
				if (foc) focusedScrollTarget = card;
			});
		}
	}

	private void buildModDetailBody(Table content, String selectedId, boolean compact) {
		final float btnH = compact ? 27f : 30f;
		final ModMenuRegistry.RegisteredMod mod = controller.getModMenuRegistry().findById(selectedId);
		if (mod == null) {
			final Table missing = new Table();
			missing.setBackground(theme.cardBg);
			missing.pad(14f);
			missing.add(truncate(MenuI18n.t("mods.ui.notFound"), theme.error)).growX().minWidth(0f).left().padBottom(8f).row();
			final TextButton back = button(MenuI18n.t("mods.ui.backList"), theme.quiet, controller::closeModDetail, true);
			back.setName("MOD_BACK");
			missing.add(back).height(btnH).left();
			content.add(missing).row();
			return;
		}

		loadOrRefreshModState(mod, controller.getModSessionEpoch(), false);

		// Detail Header Bar
		final Table headerCard = new Table();
		headerCard.setBackground(theme.cardBg);
		headerCard.pad(8f, 10f, 8f, 10f);
		final TextButton backBtn = button(MenuI18n.t("mods.ui.backList"), theme.quiet, controller::closeModDetail, true);
		backBtn.setName("MOD_BACK");
		final String ver = (mod.version() != null && !mod.version().isBlank()) ? "  " + mod.version() : "";
		final Label titleLbl = truncate(mod.name() + ver, theme.emphasis);
		final TextButton refreshBtn = button(MenuI18n.t("mods.ui.refresh"), theme.quiet, () -> {
			loadOrRefreshModState(mod, controller.getModSessionEpoch(), true);
			controller.markDirty();
		}, true);
		refreshBtn.setName("MOD_REFRESH");

		headerCard.add(backBtn).height(btnH).spaceRight(8f);
		headerCard.add(titleLbl).growX().minWidth(0f).left().padRight(8f);
		headerCard.add(refreshBtn).height(btnH).right();
		content.add(headerCard).row();

		if (mod.isReadOnlyError()) {
			final Table errCard = new Table();
			errCard.setBackground(theme.cardBg);
			errCard.pad(12f);
			final Label err = new Label(mod.conflictOrError(), theme.error);
			err.setWrap(true);
			errCard.add(err).growX().minWidth(0f).left();
			content.add(errCard).row();
			return;
		}
		if (mod.groups().isEmpty()) {
			final Table fbCard = new Table();
			fbCard.setBackground(theme.cardBg);
			fbCard.pad(12f);
			final String fb = mod.fallbackHint();
			final Label msg = new Label(
					(fb != null && !fb.isBlank()) ? fb : MenuI18n.t("mods.ui.fallback"),
					theme.secondary);
			msg.setWrap(true);
			fbCard.add(msg).growX().minWidth(0f).left();
			content.add(fbCard).row();
			return;
		}

		for (ModMenuRegistry.ModGroup group : mod.groups()) {
			final String heading = (group.title() != null && !group.title().isBlank()) ? group.title() : group.id();
			addSectionHeading(content, heading);
			for (ModMenuRegistry.ModItem item : group.items()) {
				buildModItemRow(content, mod, item, compact, btnH);
			}
		}
	}

	private void loadOrRefreshModState(ModMenuRegistry.RegisteredMod mod, long epoch, boolean forceReload) {
		if (!forceReload && Objects.equals(cachedModId, mod.id()) && cachedModEpoch == epoch && cachedModState != null) {
			return;
		}
		cachedModId = mod.id();
		cachedModEpoch = epoch;
		cachedModState = ModMenuRegistry.safeReadState(mod);
		pendingConfirmActionKey = null;
		if (cachedModState.errorMessage() != null && !cachedModState.errorMessage().isBlank()) {
			modInlineStatus = cachedModState.errorMessage();
			modInlineStatusError = true;
		} else if (forceReload) {
			modInlineStatus = MenuI18n.tf("mods.ui.refreshed", mod.name());
			modInlineStatusError = false;
		} else {
			modInlineStatus = null;
			modInlineStatusError = false;
		}
	}

	private String currentModRevision() {
		return cachedModState != null ? cachedModState.revision() : null;
	}

	private void applyModResult(ModMenuRegistry.ModActionResult res, String fallbackOkMsg) {
		if (res == null) {
			return;
		}
		final Map<String, Object> mergedValues = new LinkedHashMap<>(
				cachedModState != null ? cachedModState.values() : Map.of());
		if (res.values() != null && !res.values().isEmpty()) {
			mergedValues.putAll(res.values());
		}
		final Map<String, ModMenuRegistry.StatusValue> mergedStatus = new LinkedHashMap<>(
				cachedModState != null ? cachedModState.status() : Map.of());
		if (res.status() != null && !res.status().isEmpty()) {
			mergedStatus.putAll(res.status());
		}
		final String nextRev = res.revision() != null ? res.revision() : currentModRevision();
		cachedModState = new ModMenuRegistry.ModStateSnapshot(
				nextRev, mergedValues, mergedStatus, res.ok() ? null : res.message());
		modInlineStatus = (res.message() != null && !res.message().isBlank())
				? res.message() : (res.ok() ? fallbackOkMsg : MenuI18n.t("mods.ui.actionFailed"));
		modInlineStatusError = !res.ok();
		pendingConfirmActionKey = null;
		controller.markDirty();
	}

	private void buildModItemRow(
			Table content,
			ModMenuRegistry.RegisteredMod mod,
			ModMenuRegistry.ModItem item,
			boolean compact,
			float btnH) {
		final Table row = new Table();
		row.setBackground(theme.row);
		row.pad(7f, 10f, 7f, 8f);

		final Label nameLbl = truncate(item.label(), theme.normal);
		final boolean hasTiming = item.applyTiming() != null && !item.applyTiming().isBlank();
		final boolean hasHint = item.hint() != null && !item.hint().isBlank();
		final Table leftInfo = new Table();
		leftInfo.left();
		leftInfo.add(nameLbl).growX().minWidth(0f).left().row();
		if (hasTiming || hasHint) {
			final String meta = (hasTiming ? item.applyTiming() : "")
					+ (hasTiming && hasHint ? " · " : "")
					+ (hasHint ? item.hint() : "");
			leftInfo.add(truncate(meta, theme.faint)).growX().minWidth(0f).left().padTop(2f);
		}

		final Table ctrl = new Table();
		final boolean ro = item.readOnly() || mod.isReadOnlyError();
		final String key = item.key();

		switch (item.type()) {
			case TOGGLE -> {
				final boolean init = readModBoolean(key);
				final MenuWidgets.ToggleSwitch sw = new MenuWidgets.ToggleSwitch(
						theme, init,
						next -> applyModResult(
								ModMenuRegistry.safeApplyValue(mod, key, Boolean.valueOf(next), currentModRevision()),
								MenuI18n.tf(next ? "mods.ui.itemOn" : "mods.ui.itemOff", item.label())));
				sw.setName("MOD_ITEM_" + key);
				sw.setDisabled(ro);
				ctrl.add(sw).right();
				inPlaceUpdaters.add(() -> {
					sw.setChecked(readModBoolean(key));
					sw.setDisabled(ro);
				});
			}
			case SLIDER -> {
				final float min = (float) item.min();
				final float max = (float) Math.max(item.min() + 0.001, item.max());
				final float step = (float) (item.step() > 0 ? item.step() : 1.0);
				final float initVal = (float) readModDouble(key, min);
				final MenuWidgets.SmoothSlider slider = new MenuWidgets.SmoothSlider(
						theme, min, max, step,
						initVal, formatModNumber(initVal, step, item.unit()),
						56f,
						"MOD_MINUS_" + key, "MOD_PLUS_" + key,
						() -> {
							double cur = readModDouble(key, min);
							double next = Math.max(min, cur - step);
							applyModResult(ModMenuRegistry.safeApplyValue(mod, key, next, currentModRevision()),
									item.label() + ": " + formatModNumber(next, step, item.unit()));
						},
						() -> {
							double cur = readModDouble(key, min);
							double next = Math.min(max, cur + step);
							applyModResult(ModMenuRegistry.safeApplyValue(mod, key, next, currentModRevision()),
									item.label() + ": " + formatModNumber(next, step, item.unit()));
						},
						v -> applyModResult(ModMenuRegistry.safeApplyValue(mod, key, (double) v, currentModRevision()),
								item.label() + ": " + formatModNumber(v, step, item.unit())));
				slider.setTrackName("MOD_SLIDER_" + key);
				if (compact) {
					ctrl.add(slider).growX().minWidth(0f);
				} else {
					ctrl.add(slider).width(248f).right();
				}
				inPlaceUpdaters.add(() -> {
					double cur = readModDouble(key, min);
					slider.updateState((float) cur, formatModNumber(cur, step, item.unit()), ro, false, false);
				});
			}
			case STEPPER -> {
				final double min = item.min();
				final double max = Math.max(min, item.max());
				final double step = item.step() > 0 ? item.step() : 1.0;
				final TextButton minus = button("-", theme.miniIconBtn, () -> {
					double next = Math.max(min, readModDouble(key, min) - step);
					applyModResult(ModMenuRegistry.safeApplyValue(mod, key, next, currentModRevision()),
							item.label() + ": " + formatModNumber(next, step, item.unit()));
				}, true);
				minus.setName("MOD_MINUS_" + key);
				final Label valLbl = truncate(formatModNumber(readModDouble(key, min), step, item.unit()), theme.normal);
				valLbl.setAlignment(Align.center);
				final TextButton plus = button("+", theme.miniIconBtn, () -> {
					double next = Math.min(max, readModDouble(key, min) + step);
					applyModResult(ModMenuRegistry.safeApplyValue(mod, key, next, currentModRevision()),
							item.label() + ": " + formatModNumber(next, step, item.unit()));
				}, true);
				plus.setName("MOD_PLUS_" + key);
				ctrl.add(minus).size(28f, btnH).spaceRight(4f);
				ctrl.add(valLbl).width(compact ? 84f : 104f);
				ctrl.add(plus).size(28f, btnH).padLeft(4f);
				inPlaceUpdaters.add(() -> {
					minus.setDisabled(ro);
					plus.setDisabled(ro);
					valLbl.setText(formatModNumber(readModDouble(key, min), step, item.unit()));
					valLbl.setStyle(ro ? theme.faint : theme.normal);
				});
			}
			case SELECT -> {
				final List<ModMenuRegistry.SelectOption> opts = item.options();
				if (opts.isEmpty()) {
					ctrl.add(new Label("-", theme.faint)).right();
				} else if (!compact && opts.size() >= 2 && opts.size() <= 4) {
					final List<MenuWidgets.SegmentedBar.Option<String>> segOpts = new ArrayList<>(opts.size());
					for (ModMenuRegistry.SelectOption o : opts) {
						segOpts.add(new MenuWidgets.SegmentedBar.Option<>(
								o.value(), o.label() != null ? o.label() : o.value(), "MOD_OPT_" + key + "_" + o.value()));
					}
					final String initSel = readModString(key, opts.get(0).value());
					final MenuWidgets.SegmentedBar<String> bar = new MenuWidgets.SegmentedBar<>(
							theme, segOpts, initSel, btnH - 2f,
							v -> applyModResult(ModMenuRegistry.safeApplyValue(mod, key, v, currentModRevision()),
									MenuI18n.tf("mods.ui.itemUpdated", item.label())));
					bar.setDisabled(ro);
					ctrl.add(bar).width(Math.min(270f, opts.size() * 68f)).right();
					inPlaceUpdaters.add(() -> {
						bar.setSelected(readModString(key, opts.get(0).value()));
						bar.setDisabled(ro);
					});
				} else {
					final TextButton prev = button("<", theme.miniIconBtn, () -> {
						final int curIdx = findSelectIndex(opts, readModString(key, opts.get(0).value()));
						final ModMenuRegistry.SelectOption next = opts.get(Math.floorMod(curIdx - 1, opts.size()));
						applyModResult(ModMenuRegistry.safeApplyValue(mod, key, next.value(), currentModRevision()),
								item.label() + ": " + next.label());
					}, true);
					prev.setName("MOD_PREV_" + key);
					final Label valLbl = truncate("", theme.normal);
					valLbl.setAlignment(Align.center);
					final TextButton nextBtn = button(">", theme.miniIconBtn, () -> {
						final int curIdx = findSelectIndex(opts, readModString(key, opts.get(0).value()));
						final ModMenuRegistry.SelectOption next = opts.get(Math.floorMod(curIdx + 1, opts.size()));
						applyModResult(ModMenuRegistry.safeApplyValue(mod, key, next.value(), currentModRevision()),
								item.label() + ": " + next.label());
					}, true);
					nextBtn.setName("MOD_NEXT_" + key);
					ctrl.add(prev).size(28f, btnH).spaceRight(4f);
					ctrl.add(valLbl).width(compact ? 110f : 148f);
					ctrl.add(nextBtn).size(28f, btnH).padLeft(4f);
					inPlaceUpdaters.add(() -> {
						prev.setDisabled(ro);
						nextBtn.setDisabled(ro);
						final int curIdx = findSelectIndex(opts, readModString(key, opts.get(0).value()));
						final ModMenuRegistry.SelectOption o = opts.get(curIdx);
						valLbl.setText(o.label() != null ? o.label() : o.value());
						valLbl.setStyle(ro ? theme.faint : theme.normal);
					});
				}
			}
			case STATUS -> {
				final Label statusLbl = truncate("", theme.secondary);
				statusLbl.setAlignment(Align.right);
				ctrl.add(statusLbl).width(compact ? 136f : 220f).right();
				inPlaceUpdaters.add(() -> {
					final ModMenuRegistry.StatusValue sv = cachedModState != null ? cachedModState.status().get(key) : null;
					if (sv != null) {
						statusLbl.setText(sv.text());
						statusLbl.setStyle(switch (sv.tone()) {
							case ACCENT -> theme.accent;
							case WARN -> theme.hint;
							case ERROR -> theme.error;
							case NEUTRAL -> theme.secondary;
						});
					} else {
						statusLbl.setText(readModString(key, "-"));
						statusLbl.setStyle(theme.secondary);
					}
				});
			}
			case ACTION -> {
				final TextButton actionBtn = button(item.label(), ro ? theme.quiet : theme.focusAction, () -> {
					if (item.confirm() && !key.equals(pendingConfirmActionKey)) {
						pendingConfirmActionKey = key;
						modInlineStatus = MenuI18n.tf("mods.ui.confirmPrompt", item.label());
						modInlineStatusError = false;
						controller.markDirty();
						return;
					}
					applyModResult(ModMenuRegistry.safeTriggerAction(mod, key, currentModRevision()),
							MenuI18n.tf("mods.ui.actionDone", item.label()));
				}, true);
				actionBtn.setName("MOD_ACTION_" + key);
				actionBtn.setDisabled(ro);
				actionBtn.getLabel().setEllipsis(true);
				ctrl.add(actionBtn).minWidth(compact ? 96f : 120f).height(btnH).right();
				inPlaceUpdaters.add(() -> {
					final boolean armed = item.confirm() && key.equals(pendingConfirmActionKey);
					actionBtn.setText(armed ? MenuI18n.t("mods.ui.confirmBtn") : item.label());
					actionBtn.setStyle(ro ? theme.quiet : (armed ? theme.danger : theme.focusAction));
					actionBtn.setDisabled(ro);
				});
			}
		}

		final boolean sliderCompact = compact && item.type() == ModMenuRegistry.ItemType.SLIDER;
		if (sliderCompact) {
			row.add(leftInfo).growX().minWidth(0f).left().row();
			row.add(ctrl).growX().minWidth(0f).padTop(5f).row();
		} else {
			row.add(leftInfo).growX().minWidth(0f).left().padRight(8f);
			row.add(ctrl).right();
		}
		content.add(row).row();
	}

	private boolean readModBoolean(String key) {
		final Object v = cachedModState != null ? cachedModState.values().get(key) : null;
		if (v instanceof Boolean b) return b;
		if (v instanceof Number n) return n.doubleValue() != 0.0;
		return v != null && Boolean.parseBoolean(v.toString());
	}

	private double readModDouble(String key, double fallback) {
		final Object v = cachedModState != null ? cachedModState.values().get(key) : null;
		if (v instanceof Number n) return n.doubleValue();
		if (v != null) {
			try {
				return Double.parseDouble(v.toString());
			} catch (NumberFormatException ignored) {
			}
		}
		return fallback;
	}

	private String readModString(String key, String fallback) {
		final Object v = cachedModState != null ? cachedModState.values().get(key) : null;
		return v != null ? v.toString() : fallback;
	}

	private static int findSelectIndex(List<ModMenuRegistry.SelectOption> opts, String value) {
		for (int i = 0; i < opts.size(); i++) {
			if (Objects.equals(opts.get(i).value(), value)) {
				return i;
			}
		}
		return 0;
	}

	private static String formatModNumber(double value, double step, String unit) {
		final String suffix = (unit != null && !unit.isBlank()) ? " " + unit : "";
		if (step >= 1.0 && Math.abs(step - Math.rint(step)) < 1e-6) {
			return Math.round(value) + suffix;
		}
		return String.format(Locale.ROOT, "%.2f", value) + suffix;
	}

	// ---- Shared Helpers ------------------------------------------------------------------------

	private Mode activeDisplayMode(InGameMenuController.View view) {
		if (view == InGameMenuController.View.PLAY_SETTINGS) {
			return controller.getActiveMode();
		}
		final RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
		return rt != null ? rt.getActiveMode() : controller.getActiveMode();
	}

	private static String modeLabel(Mode mode) {
		if (mode == null) return "SP  7K";
		return switch (mode) {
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

	private void addSectionHeading(Table content, String title) {
		final Table heading = new Table();
		heading.add(truncate(title, theme.accent)).left().spaceRight(10f);
		final Image rule = new Image(divider);
		rule.setTouchable(Touchable.disabled);
		heading.add(rule).growX().height(1f);
		content.add(heading).padTop(6f).padBottom(2f).row();
	}

	private TextButton symbolButton(Symbol symbol, String name, Runnable action) {
		final TextButton button = button("", theme.miniIconBtn, action, true);
		button.setName(name);
		button.clearChildren();
		button.add(theme.icon(symbol, theme.cText)).size(17f);
		return button;
	}

	private TextButton button(String text, TextButton.TextButtonStyle style, Runnable action, boolean compact) {
		final TextButton btn = new TextButton(text, style);
		btn.pad(0f, compact ? 7f : 11f, 0f, compact ? 7f : 11f);
		btn.addListener(new ChangeListener() {
			@Override
			public void changed(ChangeEvent event, Actor actor) {
				if (!btn.isDisabled()) action.run();
			}
		});
		return btn;
	}

	@Override
	public void dispose() {
		if (disposed) return;
		disposed = true;
		MenuWidgets.resetSliderDrags();
		MenuWidgets.resetKeyDrags();
		activeKeyDeck = null;
		stage.dispose();
		darkTheme.dispose();
	}
}
