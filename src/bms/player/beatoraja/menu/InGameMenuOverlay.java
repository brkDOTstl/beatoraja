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
import com.badlogic.gdx.scenes.scene2d.ui.Cell;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Stack;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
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
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.input.BMSPlayerInputProcessor;
import bms.player.beatoraja.menu.MenuTheme.Symbol;
import bms.player.beatoraja.pattern.RandomTrainerConfig;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.PlayProvenance;
import bms.player.beatoraja.select.BarManager;
import bms.player.beatoraja.select.MusicSelector;
import bms.player.beatoraja.select.bar.Bar;
import bms.player.beatoraja.select.bar.SongBar;
import bms.player.beatoraja.skin.SystemFontFactory;
import bms.player.beatoraja.song.SongData;

import static bms.player.beatoraja.menu.MenuTheme.truncate;

/**
 * Render-thread LibGDX Scene2D overlay for the unified native ESC Settings Center and ESC
 * long-press abort HUD (Stitch E "Crisp Day" Light &amp; Stitch F "Schale Dusk" Dark).
 *
 * <p>Architecture (Phase 7F.2):
 * <ul>
 *   <li>Dual-column tactical settings center ({@code 1248x700} wide shell, {@code 224px} left
 *       navigation sidebar with track identity &amp; bottom-anchored session actions, top-right
 *       radial dot-grid accent, header eyebrow status capsule, scrollable multi-column cards,
 *       zero-height-when-idle actionable warning bar, and compact footer).</li>
 *   <li>Zero-jump reactive refresh: structural changes rebuild the tree once, while value edits,
 *       focus changes, warning bars, and status capsules run strictly in-place via
 *       {@link #inPlaceUpdaters}; the conditional warning bar docks below the {@link ScrollPane}
 *       so toggling {@code RT_BANNER_RESET_TRAINING} never shifts {@code ScrollPane} top Y or
 *       scroll offset ({@code 0.0px} jump).</li>
 *   <li>Skin Settings hides the centered shell and displays ONLY the floating draggable
 *       {@link SkinSettingsPanel} without blocking the playfield.</li>
 * </ul>
 */
public final class InGameMenuOverlay implements Disposable {

	private static final float WARNING_BANNER_HEIGHT = 34f;
	private static final float WIDE_SPLIT_MIN_WIDTH = 1000f;

	private record StructuralKey(
			InGameMenuController.View view,
			SystemSettingsController.Tab systemTab,
			KeyConfigMenuController.Tab kcTab,
			String kcModeLabel,
			boolean kcHasCtrl2,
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
				KeyConfigMenuController.Tab kcTab,
				String kcModeLabel,
				boolean kcHasCtrl2,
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
					&& this.kcTab == kcTab
					&& Objects.equals(this.kcModeLabel, kcModeLabel)
					&& this.kcHasCtrl2 == kcHasCtrl2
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

	private record WarningSnapshot(int kind, String message, String buttonLabel, String buttonName) {
	}

	private final MainController main;
	private final InGameMenuController controller;
	private final Stage stage;
	private MenuTheme darkTheme;
	private MenuTheme lightTheme;
	private MenuTheme theme;
	private float bakedRasterScale = 1f;
	private int lastBackBufferWidth;
	private int lastBackBufferHeight;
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
	private Table playJudgeControlsBand;
	private Table warningBanner;
	private Cell<Table> warningBannerCell;
	private Table statusCapsule;
	private Label statusCapsuleLabel;
	private WarningSnapshot lastWarningSnapshot;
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
		final int initW = Gdx.graphics != null ? Gdx.graphics.getWidth() : 0;
		final int initH = Gdx.graphics != null ? Gdx.graphics.getHeight() : 0;
		final int initBbW = Gdx.graphics != null ? Gdx.graphics.getBackBufferWidth() : 0;
		final int initBbH = Gdx.graphics != null ? Gdx.graphics.getBackBufferHeight() : 0;
		bakedRasterScale = computeRasterScale(initW, initH, initBbW, initBbH);
		lastBackBufferWidth = initBbW;
		lastBackBufferHeight = initBbH;
		darkTheme = createTheme(main, MenuTheme.PaletteMode.DARK, bakedRasterScale);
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
		skinSettingsPanel.setNumericEditStateListener(this::onNumericEditStateChanged);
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
		this.divider = theme.hairlineBg;
		this.activeStrip = theme.round(5, theme.mode == MenuTheme.PaletteMode.LIGHT
				? Color.valueOf("0862C222") : Color.valueOf("38BDF82A"));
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
		final float rasterScale = Gdx.graphics != null
				? computeRasterScale(
						Gdx.graphics.getWidth(), Gdx.graphics.getHeight(),
						Gdx.graphics.getBackBufferWidth(), Gdx.graphics.getBackBufferHeight())
				: 1f;
		return createTheme(main, mode, rasterScale);
	}

	static MenuTheme createTheme(MainController main, MenuTheme.PaletteMode mode, float rasterScale) {
		Config config = main.getConfig();
		String face = config != null ? config.getSystemfontpath() : null;
		String[] fallbacks = discoverSystemCjkFallbackFonts();
		float effectiveScale = Float.isFinite(rasterScale) ? Math.max(1f, Math.min(3.5f, rasterScale)) : 1f;
		return new MenuTheme(
				createMenuFont(face, 16, fallbacks, effectiveScale),
				createMenuFont(face, 22, fallbacks, effectiveScale),
				createMenuFont(face, 13, fallbacks, effectiveScale),
				mode,
				effectiveScale);
	}

	MenuTheme theme() {
		return theme;
	}

	static float displayScale(int width, int height) {
		return Math.max(1f, Math.min(2.5f, Math.min(width / 1600f, height / 900f)));
	}

	static float framebufferDensity(int logicalW, int logicalH, int backBufferW, int backBufferH) {
		if (logicalW <= 0 || logicalH <= 0 || backBufferW <= 0 || backBufferH <= 0) {
			return 1f;
		}
		return Math.max(1f, Math.min(4f, Math.max((float) backBufferW / logicalW, (float) backBufferH / logicalH)));
	}

	static float computeRasterScale(int logicalW, int logicalH, int backBufferW, int backBufferH) {
		return Math.max(1f, Math.min(3.5f,
				displayScale(logicalW, logicalH) * framebufferDensity(logicalW, logicalH, backBufferW, backBufferH)));
	}

	private static BitmapFont createMenuFont(String path, int logicalSize, String[] fallbacks, float rasterScale) {
		final int pixelSize = Math.max(8, Math.round(logicalSize * rasterScale));
		final BitmapFont font = createMenuFont(path, pixelSize, fallbacks, logicalSize >= 21);
		if (rasterScale > 1.01f) {
			font.getData().setScale(1f / rasterScale);
			font.setUseIntegerPositions(false);
		} else {
			font.setUseIntegerPositions(true);
		}
		return font;
	}

	private static BitmapFont createMenuFont(String path, int size, String[] fallbacks, boolean heading) {
		if (Gdx.files == null) return new BitmapFont();
		FreeTypeFontGenerator.FreeTypeFontParameter param = new FreeTypeFontGenerator.FreeTypeFontParameter();
		param.size = size;
		param.hinting = FreeTypeFontGenerator.Hinting.Full;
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

	private boolean isKeyConfigCapturing() {
		if (controller.getCurrentView() != InGameMenuController.View.KEY_CONFIG) {
			return false;
		}
		final KeyConfigMenuController kc = controller.getKeyConfigMenuController();
		return kc != null && kc.isCapturingAny();
	}

	private void onNumericEditStateChanged(boolean editing) {
		final InGameMenuState menuState = main.getInGameMenuState();
		if (menuState != null) {
			menuState.setTextInputActive(editing || MenuWidgets.isAnyNumericEditing() || isKeyConfigCapturing());
		}
	}

	private boolean ensureThemeForCurrentDensity() {
		if (disposed || Gdx.graphics == null) {
			return false;
		}
		final int w = Gdx.graphics.getWidth();
		final int h = Gdx.graphics.getHeight();
		final int bbW = Gdx.graphics.getBackBufferWidth();
		final int bbH = Gdx.graphics.getBackBufferHeight();
		if (w <= 0 || h <= 0) {
			return false;
		}
		lastBackBufferWidth = bbW;
		lastBackBufferHeight = bbH;
		final float nextScale = computeRasterScale(w, h, bbW, bbH);
		if (Math.abs(nextScale - bakedRasterScale) <= 0.04f) {
			return false;
		}
		MenuWidgets.cancelAllNumericEdits();
		onNumericEditStateChanged(false);
		MenuWidgets.resetSliderDrags();
		MenuWidgets.resetKeyDrags();
		centeredWrapper.clearChildren();
		inPlaceUpdaters.clear();
		activeKeyDeck = null;
		activeScrollPane = null;
		activeContentTable = null;
		playJudgeControlsBand = null;
		warningBanner = null;
		warningBannerCell = null;
		statusCapsule = null;
		statusCapsuleLabel = null;
		lastWarningSnapshot = null;
		focusedScrollTarget = null;

		final MenuTheme oldDark = darkTheme;
		darkTheme = createTheme(main, MenuTheme.PaletteMode.DARK, nextScale);
		lightTheme = MenuTheme.withSharedAtlas(darkTheme, MenuTheme.PaletteMode.LIGHT);
		bakedRasterScale = nextScale;
		this.theme = null;
		applyActiveTheme(controller.isLightMenuTheme());
		lastStructuralKey = null;
		if (oldDark != null) {
			oldDark.dispose();
		}
		return true;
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
		ensureThemeForCurrentDensity();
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
		final int bbW = Gdx.graphics.getBackBufferWidth();
		final int bbH = Gdx.graphics.getBackBufferHeight();
		if (w <= 0 || h <= 0) {
			return;
		}
		if (w != lastViewportWidth || h != lastViewportHeight
				|| bbW != lastBackBufferWidth || bbH != lastBackBufferHeight) {
			resize(w, h);
		}
		if (controller.getCurrentView() == InGameMenuController.View.KEY_CONFIG) {
			final KeyConfigMenuController kc = controller.getKeyConfigMenuController();
			if (kc != null) {
				final boolean wasCapturing = kc.isCapturingAny();
				if (kc.pollCapture()) {
					controller.markDirty();
				}
				if (wasCapturing && !kc.isCapturingAny()) {
					final BMSPlayerInputProcessor input = main.getInputProcessor();
					if (input != null) {
						input.consumeEscapeTapThisFrame();
					}
					menuState.captureHeldKeysAsSuppressed(input, controller.getActiveMode());
				}
			}
		}
		menuState.setTextInputActive(MenuWidgets.isAnyNumericEditing() || isKeyConfigCapturing());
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
			theme.cardBg.draw(batch, x, y, barW, 44f);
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
			KeyConfigMenuController.Tab kcTab,
			String kcModeLabel,
			boolean kcHasCtrl2,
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
				kcTab,
				kcModeLabel,
				kcHasCtrl2,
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

		if (MenuWidgets.isAnySliderDragging() || MenuWidgets.isAnyKeyDragging() || MenuWidgets.isAnyNumericEditing()) {
			if (dirty || focusChanged) {
				refreshInPlace(false);
			}
			return;
		}

		final InGameMenuController.View view = controller.getCurrentView();
		final SystemSettingsController sys = controller.getSystemSettingsController();
		final SystemSettingsController.Tab sysTab = (view == InGameMenuController.View.SYSTEM_SETTINGS && sys != null)
				? sys.getActiveTab() : null;
		final KeyConfigMenuController kc = controller.getKeyConfigMenuController();
		final boolean isKc = view == InGameMenuController.View.KEY_CONFIG && kc != null;
		final KeyConfigMenuController.Tab kcTab = isKc ? kc.getActiveTab() : null;
		final String kcModeLabel = isKc ? kc.getModeLabel() : null;
		final boolean kcHasCtrl2 = isKc && kc.hasController2();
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
						view, sysTab, kcTab, kcModeLabel, kcHasCtrl2, rtMode, rtSide, visualDeckSide, rtArr, rtScratch, rtGroup, rtLock,
						playMode, stageW, stageH, inputMode, draggable, lightTheme, uiLanguage, menuLangPref,
						selectedModId, modSessionEpoch)) {
			return;
		}

		final StructuralKey key = computeStructuralKey(
				view, sys, sysTab, kcTab, kcModeLabel, kcHasCtrl2, rt, rtMode, rtSide, visualDeckSide, rtArr, rtScratch, rtGroup, rtLock,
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
				&& Objects.equals(key.kcTab(), lastStructuralKey.kcTab())
				&& Objects.equals(key.kcModeLabel(), lastStructuralKey.kcModeLabel())
				&& Objects.equals(key.rtMode(), lastStructuralKey.rtMode())
				&& Objects.equals(key.selectedModId(), lastStructuralKey.selectedModId());
		final float savedScrollY = preserveScroll ? activeScrollPane.getScrollY() : 0f;

		applyActiveTheme(key.lightTheme());
		lastStructuralKey = key;
		lastBuiltScreen = currentScreen;

		final Actor skinActor = skinSettingsPanel.getRootActor();
		if (key.draggable()) {
			MenuWidgets.cancelAllNumericEdits();
			onNumericEditStateChanged(false);
			MenuWidgets.resetSliderDrags();
			MenuWidgets.resetKeyDrags();
			activeKeyDeck = null;
			centeredWrapper.setVisible(false);
			centeredWrapper.clearChildren();
			inPlaceUpdaters.clear();
			activeScrollPane = null;
			activeContentTable = null;
			playJudgeControlsBand = null;
			warningBanner = null;
			warningBannerCell = null;
			statusCapsule = null;
			statusCapsuleLabel = null;
			lastWarningSnapshot = null;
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
		updateStatusAndWarningBanner();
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

	// ---- Dual-Column Stitch E/F Shell Builder --------------------------------------------------

	private void rebuildDualColumnShell(StructuralKey key, float restoreScrollY, boolean scrollToFocus) {
		MenuWidgets.cancelAllNumericEdits();
		onNumericEditStateChanged(false);
		centeredWrapper.clearChildren();
		centeredWrapper.setVisible(true);
		centeredWrapper.setBackground(key.menuInputMode() == MenuInputMode.MODAL ? dim : null);
		inPlaceUpdaters.clear();
		activeKeyDeck = null;
		focusedScrollTarget = null;
		lastWarningSnapshot = null;
		playJudgeControlsBand = null;
		warningBanner = null;
		warningBannerCell = null;
		statusCapsule = null;
		statusCapsuleLabel = null;

		final float stageW = Math.max(320f, stage.getWidth());
		final float stageH = Math.max(280f, stage.getHeight());
		final boolean wide = stageW >= 760f;
		final boolean compact = !wide;
		final boolean wideSplit = stageW >= WIDE_SPLIT_MIN_WIDTH;
		final boolean shortScreen = stageH < 600f;

		final float shellW = wide ? Math.min(1248f, stageW - 32f) : Math.max(320f, stageW - 12f);
		final float shellH = wide ? Math.min(700f, stageH - 20f) : Math.max(280f, stageH - 12f);
		final float sidebarW = wide ? 224f : 148f;
		final float innerShellW = shellW - 2f;
		final float innerShellH = shellH - 2f;
		final float rightPanelW = Math.max(160f, innerShellW - sidebarW - 1f);
		final float rightPad = compact ? 10f : 18f;
		final float rightInnerW = Math.max(140f, rightPanelW - rightPad * 2f);
		final float contentW = Math.max(120f, rightInnerW - 10f);

		final Table frame = new Table();
		frame.setBackground(theme.shellFrame);
		frame.pad(1f);

		final Table split = new Table();
		final Table sidebar = buildSidebar(key, sidebarW, compact, shortScreen);
		final Image vDivider = new Image(divider);
		vDivider.setTouchable(Touchable.disabled);

		// Right workspace layered behind subtle radial dot-grid accent in top-right corner
		final Table rightBase = new Table();
		rightBase.setBackground(theme.panel);

		final Table dotLayer = new Table();
		dotLayer.top().right();
		dotLayer.setTouchable(Touchable.disabled);
		final Image dotGrid = theme.dotGridImage();
		dotLayer.add(dotGrid).size(compact ? 220f : 440f, compact ? 90f : 170f);

		final Table rightCol = new Table();
		rightCol.pad(compact ? 8f : 12f, rightPad, compact ? 6f : 10f, rightPad);
		rightCol.top().left();

		final float headH = shortScreen ? 46f : 56f;
		final float footH = 24f;
		final float gapHead = shortScreen ? 5f : 8f;
		final float gapFoot = shortScreen ? 5f : 7f;

		rightCol.add(buildHeader(key, rightInnerW, compact, wideSplit, shortScreen))
				.width(rightInnerW).height(headH).spaceBottom(shortScreen ? 4f : 6f).row();

		final Image headRule = new Image(divider);
		headRule.setTouchable(Touchable.disabled);
		rightCol.add(headRule).width(rightInnerW).height(1f).spaceBottom(gapHead).row();

		final Table content = new Table();
		content.top().left();
		content.defaults().width(contentW).spaceBottom(shortScreen ? 6f : 9f);
		activeContentTable = content;

		switch (key.view()) {
			case ROOT, SKIN_SETTINGS -> buildRootOverviewBody(content, contentW, compact, wideSplit, shortScreen);
			case LIBRARY -> buildLibraryBody(content, compact);
			case PLAY_SETTINGS -> buildPlaySettingsBody(content, contentW, compact, wideSplit);
			case RANDOM_TRAINER -> buildRandomTrainerBody(content, contentW, compact, wideSplit);
			case PRESETS -> buildPresetsBody(content, contentW, compact, wideSplit);
			case SYSTEM_SETTINGS -> buildSystemSettingsBody(content, contentW, compact, wideSplit);
			case KEY_CONFIG -> buildKeyConfigBody(content, contentW, compact, wideSplit);
			case PLAYER_PROFILE -> buildPlayerProfileBody(content, compact);
			case MODS -> buildModsBody(content, contentW, compact, wideSplit);
		}

		final ScrollPane scroll = new ScrollPane(content, theme.scroll);
		scroll.setScrollingDisabled(true, false);
		scroll.setFadeScrollBars(false);
		scroll.setOverscroll(false, false);
		scroll.setSmoothScrolling(false);
		activeScrollPane = scroll;
		stage.setScrollFocus(scroll);

		rightCol.add(scroll).width(rightInnerW).growY().minHeight(80f).spaceBottom(gapFoot).row();

		// Actionable warning banner docked BELOW ScrollPane: 0px when idle, and expanding to 34px
		// never shifts ScrollPane top Y or active widget stageY (#690 zero-jump guarantee).
		warningBanner = new Table();
		warningBanner.left();
		warningBanner.setVisible(false);
		warningBannerCell = rightCol.add(warningBanner).width(rightInnerW).height(0f).padBottom(0f);
		rightCol.row();

		rightCol.add(buildFooter(key, rightInnerW, compact)).width(rightInnerW).height(footH).row();

		final Stack rightStack = new Stack(rightBase, dotLayer, rightCol);

		split.add(sidebar).width(sidebarW).height(innerShellH);
		split.add(vDivider).width(1f).height(innerShellH);
		split.add(rightStack).width(rightPanelW).height(innerShellH);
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

	// ---- Left Tactical Sidebar (Brand Card + Skewed Nav + Anchored Session Footer) -------------

	private Table buildSidebar(StructuralKey key, float sidebarW, boolean compact, boolean shortScreen) {
		final Table sidebar = new Table();
		sidebar.setBackground(theme.sidebarBg);
		sidebar.top().left();
		sidebar.pad(compact ? 7f : 12f, compact ? 6f : 10f, compact ? 7f : 10f, compact ? 6f : 10f);
		final float innerW = sidebarW - (compact ? 12f : 20f);

		// 1. Top Brand & Track Identity Card
		final Table brandCard = new Table();
		brandCard.setBackground(theme.subCardBg);
		brandCard.pad(compact ? 6f : 9f, compact ? 7f : 10f, compact ? 6f : 9f, compact ? 7f : 10f);
		brandCard.left();

		final Table kickerRow = new Table();
		kickerRow.left();
		final String brandKicker = compact
				? "SCHALE"
				: (theme.mode == MenuTheme.PaletteMode.LIGHT ? "SCHALE // ESC" : "SCHALE // NIGHT");
		kickerRow.add(truncate(brandKicker, theme.kicker)).growX().minWidth(0f).left();
		final Image brandDot = new Image(theme.circle);
		brandDot.setColor(theme.cYellowDot);
		brandDot.setTouchable(Touchable.disabled);
		kickerRow.add(brandDot).size(compact ? 6f : 8f).padLeft(4f).right();
		brandCard.add(kickerRow).growX().minWidth(0f).row();

		final Label trackLbl = truncate("beatoraja-e", theme.normal);
		trackLbl.setAlignment(Align.left);
		brandCard.add(trackLbl).growX().minWidth(0f).left().padTop(compact ? 2f : 4f).row();

		final Label metaLbl = truncate("", theme.faint);
		metaLbl.setAlignment(Align.left);
		brandCard.add(metaLbl).growX().minWidth(0f).left().padTop(2f).row();

		sidebar.add(brandCard).width(innerW).padBottom(shortScreen ? 6f : 10f).row();

		inPlaceUpdaters.add(() -> {
			trackLbl.setText(resolveCurrentTrackTitle());
			final String ml = modeLabel(activeDisplayMode(key.view()));
			final String player = controller.getActivePlayerId();
			final RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
			final int speedPct = rt != null ? rt.getConfig().getTrainingSpeedPercent() : 100;
			metaLbl.setText(compact
					? (ml + " · " + player)
					: (ml + " · " + player + " · " + speedPct + "%"));
		});

		final Image hDivTop = new Image(divider);
		hDivTop.setTouchable(Touchable.disabled);
		sidebar.add(hDivTop).width(innerW).height(1f).padBottom(shortScreen ? 5f : 8f).row();

		// 2. Scrollable Category Nav List (skewed active pill + right status dot, no left strip)
		final Table navList = new Table();
		navList.top().left();
		final float btnH = shortScreen ? 29f : 34f;

		addSidebarNavItem(navList, innerW, btnH, compact,
				MenuI18n.t("ui.nav.overview"), "NAV_ROOT", Symbol.HOME, true,
				InGameMenuController.View.ROOT, null,
				() -> controller.openView(InGameMenuController.View.ROOT), -1);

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
			final int rootActionIdx = i;
			addSidebarNavItem(navList, innerW, btnH, compact,
					label, a.id().name(), symbolForRootAction(a.id()), a.enabled(),
					viewForRootAction(a.id()), a.id(),
					() -> controller.executeRootAction(a.id()),
					rootActionIdx);
		}

		final ScrollPane navScroll = new ScrollPane(navList, theme.scroll);
		navScroll.setScrollingDisabled(true, false);
		navScroll.setFadeScrollBars(true);
		navScroll.setOverscroll(false, false);
		navScroll.setSmoothScrolling(false);
		sidebar.add(navScroll).width(innerW).growY().minHeight(40f).row();

		// 3. Bottom Anchored Session Action Cluster (RESUME primary + 2-col secondary row)
		final Image hDivBot = new Image(divider);
		hDivBot.setTouchable(Touchable.disabled);
		sidebar.add(hDivBot).width(innerW).height(1f).padTop(shortScreen ? 5f : 8f).padBottom(shortScreen ? 5f : 8f).row();

		final Table sessionBox = new Table();
		sessionBox.left();
		InGameMenuController.RootAction resumeAct = null;
		int resumeIdx = -1;
		final List<InGameMenuController.RootAction> secondaryActs = new ArrayList<>(2);
		final List<Integer> secondaryIndices = new ArrayList<>(2);
		for (int i = 0; i < actions.size(); i++) {
			final InGameMenuController.RootAction a = actions.get(i);
			if (isSidebarCategoryAction(a.id())) {
				continue;
			}
			if (a.id() == InGameMenuController.RootActionId.RESUME) {
				resumeAct = a;
				resumeIdx = i;
			} else {
				secondaryActs.add(a);
				secondaryIndices.add(i);
			}
		}

		if (resumeAct != null) {
			final InGameMenuController.RootAction ra = resumeAct;
			final int rIdx = resumeIdx;
			final TextButton resumeBtn = button(ra.label(), theme.primary, () -> controller.executeRootAction(ra.id()), compact);
			resumeBtn.setName(ra.id().name());
			resumeBtn.setDisabled(!ra.enabled());
			final Label rLbl = resumeBtn.getLabel();
			rLbl.setAlignment(Align.left);
			rLbl.setEllipsis(true);
			final Image rIcon = theme.icon(Symbol.PLAY, theme.cOnAccent);
			resumeBtn.clearChildren();
			resumeBtn.pad(0f, compact ? 8f : 11f, 0f, compact ? 7f : 9f);
			resumeBtn.add(rIcon).size(compact ? 14f : 15f).spaceRight(compact ? 5f : 7f);
			resumeBtn.add(rLbl).growX().minWidth(0f).left();
			if (!compact) {
				resumeBtn.add(new Label("ESC", theme.onAccentSmall)).padLeft(4f).right();
			}
			sessionBox.add(resumeBtn).width(innerW).height(shortScreen ? 30f : 34f).row();
			inPlaceUpdaters.add(() -> {
				final boolean foc = controller.getCurrentView() == InGameMenuController.View.ROOT
						&& controller.getFocusedIndex() == rIdx;
				resumeBtn.setStyle(theme.primary);
				rIcon.setColor(theme.cOnAccent);
				if (foc) {
					focusedScrollTarget = resumeBtn;
				}
			});
		}

		if (!secondaryActs.isEmpty()) {
			final Table subRow = new Table();
			final float subH = shortScreen ? 26f : 28f;
			if (secondaryActs.size() >= 2) {
				for (int j = 0; j < 2; j++) {
					final InGameMenuController.RootAction sa = secondaryActs.get(j);
					final int sIdx = secondaryIndices.get(j);
					final boolean isLeave = sa.id() == InGameMenuController.RootActionId.ABORT_PLAY
							|| sa.id() == InGameMenuController.RootActionId.QUIT_GAME;
					final String sText = sa.id() == InGameMenuController.RootActionId.ABORT_PLAY
							? MenuI18n.t("ui.root.abortShort") : sa.label();
					final TextButton sBtn = button(sText, isLeave ? theme.danger : theme.quiet,
							() -> controller.executeRootAction(sa.id()), true);
					sBtn.setName(sa.id().name());
					sBtn.setDisabled(!sa.enabled());
					sBtn.getLabel().setEllipsis(true);
					sBtn.pad(0f, 5f, 0f, 5f);
					subRow.add(sBtn).uniformX().growX().minWidth(0f).height(subH).spaceRight(j == 0 ? 6f : 0f);
					inPlaceUpdaters.add(() -> {
						final boolean foc = controller.getCurrentView() == InGameMenuController.View.ROOT
								&& controller.getFocusedIndex() == sIdx;
						sBtn.setStyle(isLeave ? (foc ? focusedLeave : theme.danger) : (foc ? theme.focusAction : theme.quiet));
					});
				}
			} else {
				final InGameMenuController.RootAction sa = secondaryActs.get(0);
				final int sIdx = secondaryIndices.get(0);
				final boolean isLeave = sa.id() == InGameMenuController.RootActionId.QUIT_GAME
						|| sa.id() == InGameMenuController.RootActionId.ABORT_PLAY;
				if (!compact) {
					final TextButton quickBtn = button(MenuI18n.t("ui.nav.presets"), theme.quiet,
							() -> controller.openView(InGameMenuController.View.PRESETS), true);
					quickBtn.getLabel().setEllipsis(true);
					quickBtn.pad(0f, 6f, 0f, 6f);
					subRow.add(quickBtn).uniformX().growX().minWidth(0f).height(subH).spaceRight(6f);
				}
				final TextButton sBtn = button(sa.label(), isLeave ? theme.danger : theme.quiet,
						() -> controller.executeRootAction(sa.id()), true);
				sBtn.setName(sa.id().name());
				sBtn.setDisabled(!sa.enabled());
				sBtn.getLabel().setEllipsis(true);
				sBtn.pad(0f, 6f, 0f, 6f);
				subRow.add(sBtn).uniformX().growX().minWidth(0f).height(subH);
				inPlaceUpdaters.add(() -> {
					final boolean foc = controller.getCurrentView() == InGameMenuController.View.ROOT
							&& controller.getFocusedIndex() == sIdx;
					sBtn.setStyle(isLeave ? (foc ? focusedLeave : theme.danger) : (foc ? theme.focusAction : theme.quiet));
				});
			}
			sessionBox.add(subRow).width(innerW).padTop(6f).row();
		}
		sidebar.add(sessionBox).width(innerW).row();
		return sidebar;
	}

	private String resolveCurrentTrackTitle() {
		final MainState state = main.getCurrentState();
		if (state instanceof MusicSelector selector) {
			final BarManager bm = selector.getBarManager();
			final Bar selected = bm != null ? bm.getSelected() : null;
			if (selected instanceof SongBar sb && sb.getSongData() != null) {
				final String t = sb.getSongData().getTitle();
				if (t != null && !t.isBlank()) {
					return t;
				}
			}
		}
		final PlayerResource res = main.getPlayerResource();
		if (res != null) {
			final SongData sd = res.getSongdata();
			if (sd != null && sd.getTitle() != null && !sd.getTitle().isBlank()) {
				return sd.getTitle();
			}
			if (res.getBMSModel() != null && res.getBMSModel().getTitle() != null
					&& !res.getBMSModel().getTitle().isBlank()) {
				return res.getBMSModel().getTitle();
			}
		}
		return "beatoraja-e";
	}

	private void addSidebarNavItem(
			Table navList, float width, float height, boolean compact,
			String label, String actorName, Symbol symbol, boolean enabled,
			InGameMenuController.View mappedView, InGameMenuController.RootActionId actionId,
			Runnable onClick, int rootActionIdx) {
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
		final Image rightDot = new Image(theme.circle);
		rightDot.setColor(theme.cYellowDot);
		rightDot.setTouchable(Touchable.disabled);
		rightDot.setVisible(false);

		btn.clearChildren();
		btn.pad(0f, compact ? 7f : 12f, 0f, compact ? 5f : 10f);
		btn.add(icon).size(compact ? 14f : 16f).spaceRight(compact ? 5f : 8f);
		btn.add(text).growX().minWidth(0f).left();
		btn.add(rightDot).size(compact ? 5f : 6f).padLeft(compact ? 2f : 4f);

		navList.add(btn).width(width).height(height).spaceBottom(compact ? 2f : 3f).row();

		inPlaceUpdaters.add(() -> {
			final InGameMenuController.View curView = controller.getCurrentView();
			final boolean isActive = mappedView != null
					&& (curView == mappedView
							|| (curView == InGameMenuController.View.KEY_CONFIG
									&& mappedView == InGameMenuController.View.SYSTEM_SETTINGS));
			final boolean isRootFocused = curView == InGameMenuController.View.ROOT
					&& rootActionIdx >= 0 && controller.getFocusedIndex() == rootActionIdx;
			final boolean hasAmber = shouldShowAmberDot(actionId);
			if (isRootFocused) {
				btn.setStyle(focusStyle);
				icon.setColor(theme.cAccent);
				rightDot.setVisible(hasAmber);
				rightDot.setColor(theme.cGold);
			} else if (isActive) {
				btn.setStyle(activeStyle);
				icon.setColor(theme.cOnAccent);
				rightDot.setVisible(true);
				rightDot.setColor(theme.mode == MenuTheme.PaletteMode.LIGHT ? theme.cYellowDot : theme.cOnAccent);
			} else {
				btn.setStyle(idleStyle);
				icon.setColor(enabled ? theme.cSoft : theme.cMuted);
				rightDot.setVisible(hasAmber);
				rightDot.setColor(theme.cGold);
			}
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

	// ---- Stitch Header (Eyebrow + Live Status Capsule + Mode/Tab Pill Bars) --------------------

	private Table buildHeader(
			StructuralKey key, float width, boolean compact, boolean wideSplit, boolean shortScreen) {
		final boolean root = key.view() == InGameMenuController.View.ROOT;
		final Table h = new Table();
		h.left();

		// Left stack: Eyebrow (kicker pill + inline meta + live status capsule) + Title
		final Table copy = new Table();
		copy.left();

		final Table eyebrow = new Table();
		eyebrow.left();
		if (!compact) {
			final Table kickerPill = theme.badge(headerKicker(key), theme.kicker, theme.tagKicker);
			eyebrow.add(kickerPill).left().spaceRight(8f);
		}
		final Label subLbl = truncate("", theme.faint);
		eyebrow.add(subLbl).left().maxWidth(compact ? 115f : 220f).spaceRight(8f);

		statusCapsule = new Table();
		statusCapsule.setBackground(theme.capsuleOk);
		statusCapsule.pad(1f, compact ? 6f : 8f, 1f, compact ? 6f : 8f);
		statusCapsule.setTouchable(Touchable.disabled);
		statusCapsuleLabel = truncate("", theme.teal);
		statusCapsule.add(statusCapsuleLabel).minWidth(0f).maxWidth(compact ? 140f : 310f);
		eyebrow.add(statusCapsule).left().minWidth(0f);

		copy.add(eyebrow).growX().minWidth(0f).left().row();

		final String titleText = root
				? (key.menuInputMode() == MenuInputMode.LIVE_PLAY_MENU
						? MenuI18n.t("ui.header.inPlay") : controller.getScreenTitle())
				: key.view().title();
		final Label titleLbl = truncate(titleText, theme.title);
		copy.add(titleLbl).growX().minWidth(0f).left().padTop(shortScreen ? 1f : 3f).row();
		h.add(copy).growX().minWidth(0f).padRight(8f);

		// Right controls: Mode pill bar (ROOT/RANDOM_TRAINER wide), Play quick-jump pills (PLAY_SETTINGS wide), or System 4-Tab pill bar
		if (wideSplit && (key.view() == InGameMenuController.View.ROOT
				|| key.view() == InGameMenuController.View.RANDOM_TRAINER)) {
			final Table modeBar = buildHeaderModePillBar(key);
			h.add(modeBar).height(32f).spaceRight(8f);
		} else if (wideSplit && key.view() == InGameMenuController.View.PLAY_SETTINGS) {
			final Table playJumpBar = buildPlayQuickJumpBar();
			h.add(playJumpBar).height(32f).spaceRight(8f);
		} else if (!compact && key.view() == InGameMenuController.View.SYSTEM_SETTINGS
				&& controller.getSystemSettingsController() != null) {
			final SystemSettingsController sys = controller.getSystemSettingsController();
			final List<MenuWidgets.SegmentedBar.Option<SystemSettingsController.Tab>> tabOpts = new ArrayList<>();
			for (SystemSettingsController.Tab t : SystemSettingsController.Tab.values()) {
				tabOpts.add(new MenuWidgets.SegmentedBar.Option<>(t, t.label(), "SYSTEM_TAB_" + t.name()));
			}
			final MenuWidgets.SegmentedBar<SystemSettingsController.Tab> tabBar = new MenuWidgets.SegmentedBar<>(
					theme, tabOpts, sys.getActiveTab(), 26f,
					tab -> controller.selectSystemSettingsTab(tab), true, !wideSplit);
			tabBar.setBackground(theme.pillBarBg);
			if (wideSplit) {
				h.add(tabBar).height(32f).spaceRight(8f);
			} else {
				h.add(tabBar).width(272f).height(32f).spaceRight(8f);
			}
			inPlaceUpdaters.add(() -> tabBar.setSelected(sys.getActiveTab()));
		} else if (!compact && key.view() == InGameMenuController.View.KEY_CONFIG
				&& controller.getKeyConfigMenuController() != null) {
			final KeyConfigMenuController kc = controller.getKeyConfigMenuController();
			final List<MenuWidgets.SegmentedBar.Option<KeyConfigMenuController.Tab>> kcTabOpts = List.of(
					new MenuWidgets.SegmentedBar.Option<>(KeyConfigMenuController.Tab.PLAY_KEYS,
							KeyConfigMenuController.Tab.PLAY_KEYS.label(), "KC_TAB_PLAY_KEYS"),
					new MenuWidgets.SegmentedBar.Option<>(KeyConfigMenuController.Tab.SHORTCUTS,
							KeyConfigMenuController.Tab.SHORTCUTS.label(), "KC_TAB_SHORTCUTS"));
			final MenuWidgets.SegmentedBar<KeyConfigMenuController.Tab> kcTabBar = new MenuWidgets.SegmentedBar<>(
					theme, kcTabOpts, kc.getActiveTab(), 26f,
					tab -> {
						kc.setActiveTab(tab);
						controller.markDirty();
					}, true, false);
			kcTabBar.setBackground(theme.pillBarBg);
			h.add(kcTabBar).height(32f).spaceRight(8f);
			inPlaceUpdaters.add(() -> kcTabBar.setSelected(kc.getActiveTab()));
		}

		final boolean isLight = theme.mode == MenuTheme.PaletteMode.LIGHT;
		final TextButton themeBtn = button(MenuI18n.t(isLight ? "ui.theme.dark" : "ui.theme.light"),
				theme.quiet, controller::toggleMenuTheme, true);
		themeBtn.setName("MENU_THEME_TOGGLE");
		final Label themeBtnLbl = themeBtn.getLabel();
		themeBtn.clearChildren();
		themeBtn.pad(0f, compact ? 6f : 9f, 0f, compact ? 6f : 9f);
		themeBtn.add(theme.icon(isLight ? Symbol.MOON : Symbol.SUN, theme.cSoft)).size(14f).spaceRight(4f);
		themeBtn.add(themeBtnLbl);
		h.add(themeBtn).height(30f).spaceRight(6f);

		if (!root) {
			final Runnable backAction = key.view() == InGameMenuController.View.KEY_CONFIG
					? () -> {
						final KeyConfigMenuController kc = controller.getKeyConfigMenuController();
						if (kc != null && kc.cancelCapture()) {
							controller.markDirty();
							return;
						}
						controller.openView(InGameMenuController.View.SYSTEM_SETTINGS);
					}
					: () -> controller.openView(InGameMenuController.View.ROOT);
			h.add(symbolButton(Symbol.BACK, "MENU_BACK", backAction))
					.size(30f).spaceRight(6f);
		}
		h.add(symbolButton(Symbol.CLOSE, "MENU_CLOSE", controller::closeMenu)).size(30f);

		inPlaceUpdaters.add(() -> {
			final String player = controller.getActivePlayerId();
			final Mode m = activeDisplayMode(key.view());
			String info = modeLabel(m) + " · " + player;
			boolean highlight = false;
			final boolean pendingSwitch = controller.isPendingRestartSwitch();
			final SystemSettingsController sys = controller.getSystemSettingsController();
			final boolean pendingSys = key.view() == InGameMenuController.View.SYSTEM_SETTINGS
					&& sys != null && sys.hasPendingRestartSettings();
			if (pendingSwitch || pendingSys) {
				highlight = true;
				if (pendingSwitch && pendingSys) {
					info = MenuI18n.tf("ui.header.pendingBoth", controller.getPendingPlayerSwitchId());
				} else if (pendingSwitch) {
					info = MenuI18n.tf("ui.header.pendingPlayer", controller.getPendingPlayerSwitchId());
				} else {
					info = modeLabel(m) + " " + MenuI18n.t("ui.header.pendingSys");
				}
			}
			subLbl.setText(info);
			subLbl.setStyle(highlight ? theme.hint : theme.faint);
		});
		return h;
	}

	private Table buildHeaderModePillBar(StructuralKey key) {
		final Table pillBar = new Table();
		pillBar.setBackground(theme.pillBarBg);
		pillBar.pad(3f);
		final List<Mode> modes = InGameMenuController.SELECTABLE_MODES;
		final List<TextButton> btns = new ArrayList<>(modes.size());
		for (int i = 0; i < modes.size(); i++) {
			final Mode m = modes.get(i);
			final String tag = shortModeTag(m);
			final TextButton b = new TextButton(tag, theme.segmentedItem);
			b.pad(0f, 12f, 0f, 12f);
			b.setClip(true);
			b.addListener(new ClickListener() {
				@Override
				public void clicked(InputEvent event, float x, float y) {
					if (!b.isDisabled() && !controller.isModeLocked()) {
						controller.setSelectedMode(m);
					}
				}
			});
			btns.add(b);
			final float minW = tag.length() >= 3 ? 46f : 42f;
			pillBar.add(b).minWidth(minW).height(26f).padLeft(i > 0 ? 2f : 0f);
		}
		inPlaceUpdaters.add(() -> {
			final Mode cur = activeDisplayMode(key.view());
			final boolean locked = controller.isModeLocked();
			for (int i = 0; i < modes.size(); i++) {
				final boolean active = modes.get(i) == cur;
				final TextButton b = btns.get(i);
				b.setStyle(active ? theme.segmentedItemActive : theme.segmentedItem);
				b.setDisabled(locked);
			}
		});
		return pillBar;
	}

	private Table buildPlayQuickJumpBar() {
		final int speedCount = InGameMenuController.SettingGroup.SPEED_AND_COVER.keys().size();
		final int lowerCount = InGameMenuController.SettingGroup.JUDGE_AND_TIMING.keys().size()
				+ InGameMenuController.SettingGroup.CONTROLS_AND_ABORT.keys().size();
		final String topLabel = InGameMenuController.SettingGroup.SPEED_AND_COVER.label() + " (" + speedCount + ")";
		final String botLabel = InGameMenuController.SettingGroup.JUDGE_AND_TIMING.label() + " (" + lowerCount + ")";

		final TextButton topBtn = new TextButton(topLabel, theme.segmentedItemActive);
		topBtn.pad(0f, 13f, 0f, 13f);
		topBtn.setClip(true);

		final TextButton botBtn = new TextButton(botLabel, theme.segmentedItem);
		botBtn.pad(0f, 13f, 0f, 13f);
		botBtn.setClip(true);

		final Runnable syncActive = () -> {
			final boolean inLower = activeScrollPane != null && activeScrollPane.getScrollY() > 80f;
			topBtn.setStyle(inLower ? theme.segmentedItem : theme.segmentedItemActive);
			botBtn.setStyle(inLower ? theme.segmentedItemActive : theme.segmentedItem);
		};

		final Table pillBar = new Table() {
			@Override
			public void act(float delta) {
				super.act(delta);
				syncActive.run();
			}
		};
		pillBar.setBackground(theme.pillBarBg);
		pillBar.pad(3f);

		topBtn.addListener(new ClickListener() {
			@Override
			public void clicked(InputEvent event, float x, float y) {
				if (activeScrollPane != null) {
					activeScrollPane.setScrollY(0f);
					activeScrollPane.updateVisualScroll();
				}
				syncActive.run();
			}
		});
		botBtn.addListener(new ClickListener() {
			@Override
			public void clicked(InputEvent event, float x, float y) {
				if (activeScrollPane != null && activeContentTable != null && playJudgeControlsBand != null) {
					tmpScrollCoords.setZero();
					playJudgeControlsBand.localToAscendantCoordinates(activeContentTable, tmpScrollCoords);
					final float targetTop = activeContentTable.getHeight()
							- (tmpScrollCoords.y + playJudgeControlsBand.getHeight());
					activeScrollPane.setScrollY(Math.max(0f, Math.min(activeScrollPane.getMaxY(), targetTop)));
					activeScrollPane.updateVisualScroll();
				}
				syncActive.run();
			}
		});

		pillBar.add(topBtn).height(26f).spaceRight(3f);
		pillBar.add(botBtn).height(26f);

		inPlaceUpdaters.add(syncActive);
		return pillBar;
	}

	private static String headerKicker(StructuralKey key) {
		return switch (key.view()) {
			case ROOT, SKIN_SETTINGS -> key.menuInputMode() == MenuInputMode.LIVE_PLAY_MENU ? "LIVE PLAY" : "COMMAND";
			case PLAY_SETTINGS -> "PLAY // 4-TIER";
			case RANDOM_TRAINER -> "TRAINER // DECK";
			case SYSTEM_SETTINGS -> "SYSTEM // " + (key.systemTab() != null ? key.systemTab().name() : "SYS");
			case KEY_CONFIG -> "KEY CONFIG";
			case LIBRARY -> "LIBRARY";
			case PRESETS -> "PRESETS // 1-3";
			case PLAYER_PROFILE -> "PROFILE";
			case MODS -> "PLUGINS";
		};
	}

	private static String shortModeTag(Mode m) {
		if (m == null) return "7K";
		return switch (m) {
			case BEAT_5K -> "5K";
			case BEAT_7K -> "7K";
			case BEAT_10K -> "10K";
			case BEAT_14K -> "14K";
			case POPN_5K -> "5P";
			case POPN_9K -> "9K";
			case KEYBOARD_24K -> "24K";
			case KEYBOARD_24K_DOUBLE -> "48K";
		};
	}

	private void updateStatusAndWarningBanner() {
		if (lastStructuralKey == null) {
			return;
		}
		final InGameMenuController.View view = controller.getCurrentView();
		final RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
		final SystemSettingsController sys = controller.getSystemSettingsController();
		final KeyConfigMenuController kc = controller.getKeyConfigMenuController();

		// 1. Update Header Eyebrow Status Capsule (zero extra vertical space!)
		if (statusCapsule != null && statusCapsuleLabel != null) {
			String capText;
			Drawable capBg;
			Label.LabelStyle capStyle;

			if (view == InGameMenuController.View.RANDOM_TRAINER && rt != null) {
				final PlayProvenance prov = rt.previewProvenance();
				if (!prov.localScoreEligible()) {
					capText = MenuI18n.t("rt.ui.prov.training");
					capBg = theme.capsuleDanger;
					capStyle = theme.error;
				} else if (prov.source() == PlayProvenance.Source.ASSIST_MODIFIER) {
					capText = MenuI18n.t("rt.ui.prov.assist");
					capBg = theme.capsuleWarn;
					capStyle = theme.hint;
				} else {
					capText = MenuI18n.t(prov.isManualMarked() ? "rt.ui.prov.manual" : "rt.ui.prov.normal")
							+ " " + MenuI18n.t(prov.irUploadEligible() ? "rt.ui.prov.irAllow" : "rt.ui.prov.irBlock");
					capBg = prov.irUploadEligible() ? theme.capsuleOk : theme.capsuleWarn;
					capStyle = prov.irUploadEligible() ? theme.teal : theme.hint;
				}
				if (rt.isRestrictedCourseContext()) {
					capText = capText + " · " + MenuI18n.t("rt.ui.danRestricted");
					capBg = theme.capsuleWarn;
					capStyle = theme.hint;
				}
			} else if (view == InGameMenuController.View.MODS && modInlineStatus != null && !modInlineStatus.isBlank()) {
				capText = modInlineStatus;
				capBg = modInlineStatusError ? theme.capsuleDanger : theme.capsuleBg;
				capStyle = modInlineStatusError ? theme.error : theme.accent;
			} else {
				String status = controller.getStatusMessage();
				boolean statusError = controller.isStatusError();
				if (view == InGameMenuController.View.SYSTEM_SETTINGS && sys != null
						&& sys.getStatusMessage() != null && !sys.getStatusMessage().isBlank()) {
					status = sys.getStatusMessage();
					statusError = sys.isStatusError();
				} else if (view == InGameMenuController.View.KEY_CONFIG && kc != null
						&& kc.getStatusMessage() != null && !kc.getStatusMessage().isBlank()) {
					status = kc.getStatusMessage();
					statusError = kc.isStatusError();
				} else if (view == InGameMenuController.View.RANDOM_TRAINER && rt != null
						&& rt.getStatusMessage() != null && !rt.getStatusMessage().isBlank()) {
					status = rt.getStatusMessage();
					statusError = rt.isStatusError();
				}
				if (status != null && !status.isBlank()) {
					capText = status;
					final boolean kcCapturing = view == InGameMenuController.View.KEY_CONFIG
							&& kc != null && kc.isCapturingAny() && !statusError;
					capBg = statusError ? theme.capsuleDanger : (kcCapturing ? theme.capsuleWarn : theme.capsuleBg);
					capStyle = statusError ? theme.error : (kcCapturing ? theme.hint : theme.accent);
				} else {
					capText = MenuI18n.t("ui.alert.autoSave");
					capBg = theme.capsuleOk;
					capStyle = theme.teal;
				}
			}
			statusCapsule.setBackground(capBg);
			statusCapsuleLabel.setText(capText);
			statusCapsuleLabel.setStyle(capStyle);
		}

		// 2. Conditional Actionable Warning Banner (0px when idle; ONLY shown for actionable warnings/errors)
		if (warningBanner == null || warningBannerCell == null) {
			return;
		}
		int kind = 0; // 0=hidden, 1=warn, 2=error
		String msg = null;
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
		} else if (view == InGameMenuController.View.MODS && modInlineStatusError && modInlineStatus != null && !modInlineStatus.isBlank()) {
			kind = 2;
			msg = modInlineStatus;
		} else {
			String err = null;
			if (view == InGameMenuController.View.SYSTEM_SETTINGS && sys != null && sys.isStatusError()) {
				err = sys.getStatusMessage();
			} else if (view == InGameMenuController.View.KEY_CONFIG && kc != null && kc.isStatusError()) {
				err = kc.getStatusMessage();
			} else if (view == InGameMenuController.View.RANDOM_TRAINER && rt != null && rt.isStatusError()) {
				err = rt.getStatusMessage();
			} else if (controller.isStatusError()) {
				err = controller.getStatusMessage();
			}
			if (err != null && !err.isBlank()) {
				kind = 2;
				msg = err;
			}
		}

		final WarningSnapshot next = new WarningSnapshot(kind, msg, btnLabel, btnName);
		if (next.equals(lastWarningSnapshot)) {
			return;
		}
		lastWarningSnapshot = next;

		warningBanner.clearChildren();
		if (kind == 0) {
			warningBanner.setVisible(false);
			warningBanner.setBackground((Drawable) null);
			warningBannerCell.height(0f).padBottom(0f);
			warningBanner.invalidateHierarchy();
			return;
		}

		warningBanner.setVisible(true);
		warningBanner.setBackground(kind == 2 ? theme.alertError : theme.alertWarn);
		warningBanner.pad(0f, 10f, 0f, 8f);

		final Label lbl = truncate(msg, kind == 2 ? theme.error : theme.hint);
		lbl.setAlignment(Align.left);
		warningBanner.add(lbl).growX().minWidth(0f).left();

		if (btnLabel != null && btnAction != null) {
			final TextButton actionBtn = button(btnLabel, theme.quiet, btnAction, true);
			if (btnName != null) {
				actionBtn.setName(btnName);
			}
			actionBtn.getLabel().setEllipsis(true);
			warningBanner.add(actionBtn).height(24f).padLeft(8f).right();
		}
		warningBannerCell.height(WARNING_BANNER_HEIGHT).padBottom(6f);
		warningBanner.invalidateHierarchy();
	}

	private Table buildFooter(StructuralKey key, float width, boolean compact) {
		final Table footer = new Table();
		footer.left();
		if (key.menuInputMode() == MenuInputMode.LIVE_PLAY_MENU) {
			footer.add(theme.icon(Symbol.SOUND, theme.cAccent)).size(14f).spaceRight(6f);
			footer.add(truncate(MenuI18n.t("ui.footer.livePlay"), theme.accent)).minWidth(0f);
			footer.add().expandX();
			footer.add(theme.badge("ESC", theme.secondary, theme.keycap));
			footer.add(new Label(MenuI18n.t("ui.footer.back"), theme.faint)).padLeft(5f);
		} else {
			final Label navBadgeLbl = new Label("↑ ↓", theme.secondary);
			final Table navBadge = new Table();
			navBadge.setBackground(theme.keycap);
			navBadge.pad(1f, 6f, 1f, 6f);
			navBadge.add(navBadgeLbl);
			navBadge.setTouchable(Touchable.disabled);
			final Label navHintLbl = new Label(MenuI18n.t("ui.footer.select"), theme.faint);
			footer.add(navBadge);
			footer.add(navHintLbl).padLeft(5f);
			footer.add().expandX();
			footer.add(theme.badge(MenuI18n.t("ui.footer.whiteKey"), theme.secondary, theme.keycap));
			footer.add(new Label(MenuI18n.t("ui.footer.confirm"), theme.faint)).padLeft(4f).spaceRight(compact ? 6f : 10f);
			footer.add(theme.badge(MenuI18n.t("ui.footer.blackKey"), theme.secondary, theme.keycap));
			footer.add(new Label(MenuI18n.t("ui.footer.back"), theme.faint)).padLeft(4f);

			inPlaceUpdaters.add(() -> {
				final boolean adj = controller.isAdjustMode();
				navBadgeLbl.setText(adj ? "← →" : "↑ ↓");
				navHintLbl.setText(MenuI18n.t(adj ? "ui.footer.adjust" : "ui.footer.select"));
			});
		}
		return footer;
	}

	// ---- View.ROOT: Stitch E/F Tactical Command Dashboard --------------------------------------

	private void buildRootOverviewBody(
			Table content, float contentW, boolean compact, boolean wideSplit, boolean shortScreen) {
		// 1. Compact Session Status Strip
		final Table sessionStrip = new Table();
		sessionStrip.setBackground(theme.cardBg);
		sessionStrip.pad(compact ? 8f : 10f, compact ? 10f : 14f, compact ? 8f : 10f, compact ? 10f : 14f);
		sessionStrip.left();

		final Label stripTrack = truncate("", theme.emphasis);
		final Label stripMeta = truncate("", theme.secondary);
		final Table stripLeft = new Table();
		stripLeft.left();
		stripLeft.add(stripTrack).growX().minWidth(0f).left().row();
		stripLeft.add(stripMeta).growX().minWidth(0f).left().padTop(2f);
		sessionStrip.add(stripLeft).growX().minWidth(0f).padRight(8f);

		final Table irPill = new Table();
		irPill.setBackground(theme.capsuleOk);
		irPill.pad(2f, 9f, 2f, 9f);
		irPill.setTouchable(Touchable.disabled);
		final Label irPillLbl = truncate("", theme.teal);
		irPill.add(irPillLbl);
		sessionStrip.add(irPill).right();
		content.add(sessionStrip).row();

		// 2. 2x2 Clickable Summary Cards (each with 3 rounded KPI wells + bottom meta line)
		final Table grid = new Table();

		final DashboardCard cardPlay = buildDashboardCard(
				MenuI18n.t("ui.root.card.play"), Symbol.MIXER, compact,
				"HI-SPEED", "GREEN", "HS-FIX",
				() -> controller.openView(InGameMenuController.View.PLAY_SETTINGS));

		final DashboardCard cardTrainer = buildDashboardCard(
				MenuI18n.t("ui.root.card.trainer"), Symbol.RANDOM, compact,
				"1P", "SPEED", "JUDGE",
				() -> controller.openView(InGameMenuController.View.RANDOM_TRAINER));

		final DashboardCard cardSystem = buildDashboardCard(
				MenuI18n.t("ui.root.card.system"), Symbol.SYSTEM, compact,
				"DISPLAY", "FPS", "AUDIO",
				() -> controller.openView(InGameMenuController.View.SYSTEM_SETTINGS));

		final DashboardCard cardProfile = buildDashboardCard(
				MenuI18n.t("ui.root.card.profile"), Symbol.USER, compact,
				"PLAYER", "PRESETS", "MODS",
				() -> controller.openView(InGameMenuController.View.PLAYER_PROFILE));

		if (compact) {
			grid.add(cardPlay.root).growX().minWidth(0f).padBottom(6f).row();
			grid.add(cardTrainer.root).growX().minWidth(0f).padBottom(6f).row();
			grid.add(cardSystem.root).growX().minWidth(0f).padBottom(6f).row();
			grid.add(cardProfile.root).growX().minWidth(0f).row();
		} else {
			final float gap = 10f;
			grid.add(cardPlay.root).uniformX().growX().fill().minWidth(0f).spaceRight(gap).padBottom(gap);
			grid.add(cardTrainer.root).uniformX().growX().fill().minWidth(0f).padBottom(gap).row();
			grid.add(cardSystem.root).uniformX().growX().fill().minWidth(0f).spaceRight(gap);
			grid.add(cardProfile.root).uniformX().growX().fill().minWidth(0f).row();
		}
		content.add(grid).growX().row();

		// 3. Bottom Quick-Access Pill Bar (no duplicated sidebar actor names)
		final Table quickCard = new Table();
		quickCard.setBackground(theme.cardBg);
		quickCard.pad(compact ? 7f : 9f, compact ? 9f : 12f, compact ? 7f : 9f, compact ? 9f : 12f);
		quickCard.left();
		final List<InGameMenuController.RootAction> quickTargets = new ArrayList<>();
		for (InGameMenuController.RootAction a : controller.getRootActions()) {
			if (a.id() == InGameMenuController.RootActionId.SKIN_SETTINGS
					|| a.id() == InGameMenuController.RootActionId.HOTKEY_SETTINGS
					|| a.id() == InGameMenuController.RootActionId.PRESETS
					|| a.id() == InGameMenuController.RootActionId.LIBRARY
					|| a.id() == InGameMenuController.RootActionId.MODS) {
				quickTargets.add(a);
			}
		}
		for (int i = 0; i < quickTargets.size(); i++) {
			final InGameMenuController.RootAction qa = quickTargets.get(i);
			final String qLabel = switch (qa.id()) {
				case SKIN_SETTINGS -> MenuI18n.t("ui.nav.skinSettings");
				case HOTKEY_SETTINGS -> MenuI18n.t("ui.nav.hotkeySettings");
				case PRESETS -> MenuI18n.t("ui.nav.presets");
				case LIBRARY -> MenuI18n.t("ui.nav.library");
				case MODS -> MenuI18n.t("ui.nav.mods");
				default -> qa.label();
			};
			final TextButton qb = button(qLabel, theme.quiet, () -> controller.executeRootAction(qa.id()), true);
			qb.setDisabled(!qa.enabled());
			qb.getLabel().setEllipsis(true);
			quickCard.add(qb).uniformX().growX().minWidth(0f).height(shortScreen ? 28f : 30f)
					.spaceRight(i + 1 < quickTargets.size() ? 6f : 0f);
		}
		content.add(quickCard).growX().row();

		inPlaceUpdaters.add(() -> {
			final List<InGameMenuController.SettingRow> playRows = controller.getSettingRows();
			final String hs = findSettingFormatted(playRows, PlaySettingKey.HISPEED, "-");
			final String dur = findSettingFormatted(playRows, PlaySettingKey.DURATION, "-");
			final String fixHs = findSettingFormatted(playRows, PlaySettingKey.FIX_HISPEED, "-");
			final String lc = findSettingFormatted(playRows, PlaySettingKey.LANECOVER, "-");
			final String lift = findSettingFormatted(playRows, PlaySettingKey.LIFT, "-");
			final String hidden = findSettingFormatted(playRows, PlaySettingKey.HIDDEN, "-");

			cardPlay.kpi1.setText(hs);
			cardPlay.kpi2.setText(dur);
			cardPlay.kpi3.setText(fixHs);
			cardPlay.meta.setText(MenuI18n.tf("ui.root.playLine3", lc, lift, hidden));

			final RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
			final String activeModeText = modeLabel(activeDisplayMode(InGameMenuController.View.ROOT));
			stripTrack.setText(resolveCurrentTrackTitle());
			stripMeta.setText(activeModeText + " · " + controller.getActivePlayerId()
					+ " · " + shortSkinLabel(controller.getActiveSkinPath()));

			if (rt != null) {
				final RandomTrainerConfig rtc = rt.getConfig();
				final PlayProvenance prov = rt.previewProvenance();
				cardTrainer.kpi1.setText(compactRootSideSummary(rt, 0));
				cardTrainer.kpi2.setText(rtc.getTrainingSpeedPercent() + "%");
				cardTrainer.kpi2.setStyle(rtc.getTrainingSpeedPercent() != RandomTrainerConfig.SPEED_DEFAULT
						? theme.hint : theme.normal);
				cardTrainer.kpi3.setText(RandomTrainerMenuController.formatJudgeRank(rtc.getTrainingJudgeRank()));
				final String irTag = MenuI18n.t(!prov.localScoreEligible()
						? "ui.root.ir.training"
						: (prov.irUploadEligible() ? "ui.root.ir.allow" : "ui.root.ir.block"));
				if (!prov.localScoreEligible()) {
					irPill.setBackground(theme.capsuleDanger);
					irPillLbl.setText(irTag);
					irPillLbl.setStyle(theme.error);
				} else if (prov.irUploadEligible()) {
					irPill.setBackground(theme.capsuleOk);
					irPillLbl.setText(irTag);
					irPillLbl.setStyle(theme.teal);
				} else {
					irPill.setBackground(theme.capsuleWarn);
					irPillLbl.setText(irTag);
					irPillLbl.setStyle(theme.hint);
				}
				cardTrainer.meta.setText(rt.isDoublePlayMode()
						? ("2P " + compactRootSideSummary(rt, 1) + " · " + irTag)
						: MenuI18n.tf("ui.root.trainerLine3",
								rtc.getTrainingSpeedPercent(),
								RandomTrainerMenuController.formatJudgeRank(rtc.getTrainingJudgeRank()),
								irTag));
				cardTrainer.meta.setStyle(!prov.localScoreEligible() ? theme.hint : theme.faint);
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
				cardSystem.kpi1.setText(resStr);
				cardSystem.kpi2.setText(fps);
				cardSystem.kpi3.setText(keyVol + "% / " + bgVol + "%");
				final boolean hasPending = sys != null && sys.hasPendingRestartSettings();
				final String volCompact = MenuI18n.tf("ui.root.sysVolLine", sysVol, keyVol, bgVol)
						.replace("  \u00B7  ", " \u00B7 ");
				final String syncCompact = stripLeadingBullet(
						MenuI18n.t(hasPending ? "ui.root.sysPending" : "ui.root.sysSynced"));
				cardSystem.meta.setText(cfg.getDisplaymode().name()
						+ " · VSync " + MenuI18n.t(cfg.isVsync() ? "common.on" : "common.off")
						+ " · " + volCompact
						+ " · " + syncCompact);
				cardSystem.meta.setStyle(hasPending ? theme.hint : theme.faint);
			}

			int savedPresets = 0;
			for (var p : controller.getPresetRows()) {
				if (!p.empty()) savedPresets++;
			}
			cardProfile.kpi1.setText(controller.getActivePlayerId());
			cardProfile.kpi2.setText(savedPresets + " / 3");
			cardProfile.kpi3.setText(String.valueOf(controller.getModMenuRegistry().getLoadedMods().size()));
			if (controller.isPendingRestartSwitch()) {
				cardProfile.meta.setText(MenuI18n.tf("ui.root.profPending", controller.getPendingPlayerSwitchId()));
				cardProfile.meta.setStyle(theme.hint);
			} else {
				String profMeta = MenuI18n.tf("ui.root.profLine2", shortSkinLabel(controller.getActiveSkinPath()));
				final boolean lr2On = controller.isLr2Mode();
				final boolean syncOn = controller.isSyncScoring();
				if (lr2On && syncOn) {
					profMeta += " · LR2+Dual";
				} else if (lr2On) {
					profMeta += " · LR2";
				} else if (syncOn) {
					profMeta += " · Dual";
				}
				cardProfile.meta.setText(profMeta);
				cardProfile.meta.setStyle(theme.faint);
			}
		});
	}

	private record DashboardCard(Table root, Label kpi1, Label kpi2, Label kpi3, Label meta) {
	}

	private DashboardCard buildDashboardCard(
			String title, Symbol symbol, boolean compact,
			String k1, String k2, String k3, Runnable onOpen) {
		final Table card = new Table();
		card.setBackground(theme.cardBg);
		card.pad(compact ? 10f : 12f, compact ? 10f : 14f, compact ? 10f : 12f, compact ? 10f : 14f);
		card.top().left();
		card.setTouchable(Touchable.enabled);
		card.addListener(new ClickListener() {
			@Override
			public void clicked(InputEvent event, float x, float y) {
				onOpen.run();
			}
		});

		final Table head = new Table();
		head.left();
		head.add(theme.icon(symbol, theme.cAccent)).size(16f).spaceRight(7f);
		head.add(truncate(title, theme.emphasis)).growX().minWidth(0f).left();
		head.add(theme.icon(Symbol.NEXT, theme.cMuted)).size(13f).padLeft(4f).right();
		card.add(head).growX().minWidth(0f).padBottom(compact ? 7f : 9f).row();

		final Table kpiRow = new Table();
		final Label v1 = addKpiWell(kpiRow, k1, compact, true);
		final Label v2 = addKpiWell(kpiRow, k2, compact, true);
		final Label v3 = addKpiWell(kpiRow, k3, compact, false);
		card.add(kpiRow).growX().minWidth(0f).padBottom(compact ? 6f : 8f).row();

		final Label meta = truncate("", theme.faint);
		meta.setAlignment(Align.left);
		card.add(meta).growX().minWidth(0f).left().row();
		return new DashboardCard(card, v1, v2, v3, meta);
	}

	private Label addKpiWell(Table parent, String keyTitle, boolean compact, boolean spaceRight) {
		final Table well = new Table();
		well.setBackground(theme.subCardBg);
		well.pad(compact ? 5f : 7f, compact ? 6f : 8f, compact ? 5f : 7f, compact ? 6f : 8f);
		well.left();
		well.add(truncate(keyTitle, theme.faint)).growX().minWidth(0f).left().row();
		final Label val = truncate("-", theme.normal);
		val.setAlignment(Align.left);
		well.add(val).growX().minWidth(0f).left().padTop(2f).row();
		parent.add(well).uniformX().growX().minWidth(0f).spaceRight(spaceRight ? 6f : 0f);
		return val;
	}

	private static String compactRootSideSummary(RandomTrainerMenuController rt, int s) {
		final RandomTrainerConfig.ArrangementMode mode = rt.getArrangementMode(s);
		if (mode == RandomTrainerConfig.ArrangementMode.OFF) {
			return MenuI18n.t("common.off");
		}
		if (mode == RandomTrainerConfig.ArrangementMode.MANUAL_FIXED) {
			if (rt.isStoredFixedLanesLengthMismatch(s)) {
				return MenuI18n.t("rt.ui.sideBar.mismatch");
			}
			final String digits = RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(s));
			return digits.length() <= 7 ? digits : MenuI18n.t("rt.ui.sideBar.fixed");
		}
		final boolean grp = rt.isToolboxGroupActive(s);
		final boolean lck = rt.isToolboxLockRandomActive(s);
		final String tag = MenuI18n.t((grp && lck) ? "rt.ui.sideBar.groupLock"
				: (lck ? "rt.ui.sideBar.lock" : (grp ? "rt.ui.sideBar.group" : "rt.ui.sideBar.constrained")));
		int lockCount = 0;
		for (int v : rt.getEffectiveLockedPositions(s)) {
			if (v >= 0) lockCount++;
		}
		return lockCount > 0 ? (tag + " " + lockCount) : tag;
	}

	private static String shortSkinLabel(String skinPath) {
		if (skinPath == null || skinPath.isBlank()) {
			return MenuI18n.t("ui.root.defaultSkin");
		}
		final String normalized = skinPath.replace('\\', '/');
		final int slash = normalized.lastIndexOf('/');
		return slash >= 0 && slash + 1 < normalized.length() ? normalized.substring(slash + 1) : normalized;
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

	// ---- View.LIBRARY (Single Card + Hairline Rows) --------------------------------------------

	private void buildLibraryBody(Table content, boolean compact) {
		final List<InGameMenuController.LibraryAction> initial = controller.getLibraryActions();
		final Table card = new Table();
		card.setBackground(theme.cardBg);
		card.pad(compact ? 6f : 10f, compact ? 8f : 14f, compact ? 6f : 10f, compact ? 8f : 14f);

		for (int i = 0; i < initial.size(); i++) {
			if (i > 0) {
				addHairline(card);
			}
			final int idx = i;
			final var a = initial.get(i);
			final boolean isScan = a.id() == InGameMenuController.LibraryActionId.SCAN_ALL_SONGS;
			final Symbol symbol = switch (a.id()) {
				case SORT_RECENT_PLAYED, CYCLE_SORT -> Symbol.MIXER;
				case LOOKUP_TABLES_AND_COURSES -> Symbol.LAYERS;
				case SCAN_ALL_SONGS, REFRESH_CURRENT_TABLE -> Symbol.RETRY;
			};

			final Table row = new Table();
			row.setBackground(theme.row);
			row.pad(compact ? 6f : 8f, 6f, compact ? 6f : 8f, 6f);

			final Image icon = theme.icon(symbol, isScan ? theme.cAccent : theme.cSoft);
			final Label nameLbl = truncate(a.label(), theme.normal);
			final Label hintLbl = truncate(a.hint() != null ? a.hint() : "", theme.faint);
			final Table info = new Table();
			info.left();
			info.add(nameLbl).growX().minWidth(0f).left().row();
			info.add(hintLbl).growX().minWidth(0f).left().padTop(2f);

			final TextButton btn = button(
					isScan ? MenuI18n.t("menu.library.scanAll") : a.label(),
					isScan ? theme.primary : theme.quiet,
					() -> controller.executeLibraryAction(a.id()), true);
			btn.setName(a.id().name());
			btn.setDisabled(!a.enabled());
			btn.getLabel().setEllipsis(true);

			row.add(icon).size(18f).spaceRight(10f);
			row.add(info).growX().minWidth(0f).padRight(10f);
			row.add(btn).width(compact ? 112f : 168f).height(compact ? 30f : 32f).right();
			card.add(row).growX().minWidth(0f).row();

			inPlaceUpdaters.add(() -> {
				final List<InGameMenuController.LibraryAction> latest = controller.getLibraryActions();
				if (idx >= latest.size()) return;
				final var cur = latest.get(idx);
				final boolean focused = controller.getFocusedIndex() == idx;
				row.setBackground(focused ? theme.selected : theme.row);
				nameLbl.setStyle(focused ? theme.emphasis : theme.normal);
				btn.setDisabled(!cur.enabled());
				btn.setStyle(isScan && cur.enabled() ? theme.primary : (focused ? theme.focusAction : theme.quiet));
				icon.setColor(!cur.enabled() ? theme.cMuted : (focused || isScan ? theme.cAccent : theme.cSoft));
				final String hText = (cur.hint() != null && !cur.hint().isBlank())
						? cur.hint() : (!cur.enabled() ? MenuI18n.t("ui.library.unavailable") : "");
				hintLbl.setText(hText);
				hintLbl.setStyle(cur.enabled() ? (focused ? theme.accent : theme.secondary) : theme.faint);
				if (focused) focusedScrollTarget = row;
			});
		}
		content.add(card).growX().row();
	}

	// ---- View.PLAY_SETTINGS (2-Column Wide Speed/Cover + Judge/Controls Cards) -----------------

	private void buildPlaySettingsBody(Table content, float contentW, boolean compact, boolean wideSplit) {
		final float ctrlH = compact ? 26f : 28f;

		// Top compact scope & mode toolbar card
		final Table controls = new Table();
		controls.setBackground(theme.cardBg);
		controls.pad(compact ? 7f : 8f, compact ? 9f : 12f, compact ? 7f : 8f, compact ? 9f : 12f);

		final Label modeLbl = new Label(modeLabel(controller.getActiveMode()), theme.emphasis);
		final TextButton saveTargetBtn = button("", theme.quiet, () -> controller.cycleDefaultSaveTarget(1), true);
		saveTargetBtn.getLabel().setEllipsis(true);
		final TextButton editTargetBtn = button("", theme.focusAction, () -> controller.cycleExplicitEditTarget(1), true);
		editTargetBtn.getLabel().setEllipsis(true);
		final MenuWidgets.ToggleSwitch skinToggle = new MenuWidgets.ToggleSwitch(
				theme, controller.isSkinOverrideEnabled(), next -> controller.setSkinOverrideEnabled(next));
		skinToggle.setName("PLAY_SKIN_OVERRIDE");
		final TextButton undoAllBtn = button(MenuI18n.t("ui.play.undoAll"), theme.quiet, controller::undoAllSession, true);

		if (wideSplit) {
			final Table bar = new Table();
			bar.left();
			if (!controller.isModeLocked()) {
				bar.add(button("<", theme.miniIconBtn, () -> controller.stepSelectedMode(-1), true))
						.size(26f, ctrlH).spaceRight(5f);
			}
			bar.add(modeLbl).spaceRight(5f);
			if (!controller.isModeLocked()) {
				bar.add(button(">", theme.miniIconBtn, () -> controller.stepSelectedMode(1), true))
						.size(26f, ctrlH).spaceRight(12f);
			} else {
				bar.add().width(8f);
			}
			bar.add(new Label(MenuI18n.t("ui.play.defaultSave"), theme.faint)).spaceRight(5f);
			bar.add(saveTargetBtn).height(ctrlH).minWidth(0f).spaceRight(10f);
			bar.add(new Label(MenuI18n.t("ui.play.editTarget"), theme.faint)).spaceRight(5f);
			bar.add(editTargetBtn).height(ctrlH).minWidth(0f);
			bar.add().expandX();
			bar.add(new Label(MenuI18n.t("ui.play.skinOverride"), theme.secondary)).padRight(6f);
			bar.add(skinToggle).padRight(10f);
			bar.add(undoAllBtn).height(ctrlH);
			controls.add(bar).growX().row();
		} else {
			final Table line1 = new Table();
			line1.left();
			if (!controller.isModeLocked()) {
				line1.add(button("<", theme.miniIconBtn, () -> controller.stepSelectedMode(-1), true))
						.size(26f, ctrlH).spaceRight(5f);
			}
			line1.add(modeLbl).spaceRight(5f);
			if (!controller.isModeLocked()) {
				line1.add(button(">", theme.miniIconBtn, () -> controller.stepSelectedMode(1), true))
						.size(26f, ctrlH);
			}
			line1.add().expandX();
			line1.add(new Label(MenuI18n.t("ui.play.skinOverride"), theme.secondary)).padRight(6f);
			line1.add(skinToggle).padRight(8f);
			line1.add(undoAllBtn).height(ctrlH);
			controls.add(line1).growX().row();

			final Table line2 = new Table();
			line2.left();
			line2.add(new Label(MenuI18n.t("ui.play.defaultSave"), theme.faint)).spaceRight(5f);
			line2.add(saveTargetBtn).height(ctrlH).minWidth(0f).spaceRight(10f);
			line2.add(new Label(MenuI18n.t("ui.play.editTarget"), theme.faint)).spaceRight(5f);
			line2.add(editTargetBtn).height(ctrlH).minWidth(0f);
			line2.add().expandX();
			controls.add(line2).growX().padTop(6f).row();
		}
		content.add(controls).row();

		inPlaceUpdaters.add(() -> {
			modeLbl.setText(modeLabel(controller.getActiveMode()));
			skinToggle.setChecked(controller.isSkinOverrideEnabled());
			skinToggle.setDisabled(controller.getActiveSkinPath() == null);
			saveTargetBtn.setText(InGameMenuController.formatDefaultSaveTarget(controller.getDefaultSaveTarget()));
			editTargetBtn.setText(InGameMenuController.formatExplicitEditTarget(controller.getExplicitEditTarget()));
		});

		final List<InGameMenuController.SettingRow> speedRows =
				controller.getSettingRows(InGameMenuController.SettingGroup.SPEED_AND_COVER);
		final List<InGameMenuController.SettingRow> judgeRows =
				controller.getSettingRows(InGameMenuController.SettingGroup.JUDGE_AND_TIMING);
		final List<InGameMenuController.SettingRow> ctrlRows =
				controller.getSettingRows(InGameMenuController.SettingGroup.CONTROLS_AND_ABORT);

		if (wideSplit) {
			// Band 1: Speed & Cover split 1-7 left | 8-14 right (all 14 visible on screen 1!)
			final int splitAt = Math.min(7, speedRows.size());
			final Table leftSpeedCard = buildPlayGroupCard(
					InGameMenuController.SettingGroup.SPEED_AND_COVER.label() + " · 1-" + splitAt,
					InGameMenuController.SettingGroup.SPEED_AND_COVER,
					speedRows.subList(0, splitAt), 0, false, true);
			final Table rightSpeedCard = buildPlayGroupCard(
					InGameMenuController.SettingGroup.SPEED_AND_COVER.label() + " · " + (splitAt + 1) + "-" + speedRows.size(),
					InGameMenuController.SettingGroup.SPEED_AND_COVER,
					speedRows.subList(splitAt, speedRows.size()), splitAt, false, true);

			final Table band1 = new Table();
			band1.add(leftSpeedCard).uniformX().growX().top().fill().minWidth(0f).spaceRight(10f);
			band1.add(rightSpeedCard).uniformX().growX().top().fill().minWidth(0f);
			content.add(band1).growX().row();

			// Band 2: Judge & Timing (2) left | Controls & Abort (5) right
			final int judgeStart = speedRows.size();
			final int ctrlStart = judgeStart + judgeRows.size();
			final Table judgeCard = buildPlayGroupCard(
					InGameMenuController.SettingGroup.JUDGE_AND_TIMING.label(),
					InGameMenuController.SettingGroup.JUDGE_AND_TIMING,
					judgeRows, judgeStart, false, true);
			final Table ctrlCard = buildPlayGroupCard(
					InGameMenuController.SettingGroup.CONTROLS_AND_ABORT.label(),
					InGameMenuController.SettingGroup.CONTROLS_AND_ABORT,
					ctrlRows, ctrlStart, false, true);

			final Table band2 = new Table();
			band2.add(judgeCard).uniformX().growX().top().fill().minWidth(0f).spaceRight(10f);
			band2.add(ctrlCard).uniformX().growX().top().fill().minWidth(0f);
			playJudgeControlsBand = band2;
			content.add(band2).growX().padTop(18f).row();
		} else {
			int idx = 0;
			content.add(buildPlayGroupCard(
					InGameMenuController.SettingGroup.SPEED_AND_COVER.label(),
					InGameMenuController.SettingGroup.SPEED_AND_COVER,
					speedRows, idx, compact, false)).growX().row();
			idx += speedRows.size();
			content.add(buildPlayGroupCard(
					InGameMenuController.SettingGroup.JUDGE_AND_TIMING.label(),
					InGameMenuController.SettingGroup.JUDGE_AND_TIMING,
					judgeRows, idx, compact, false)).growX().row();
			idx += judgeRows.size();
			content.add(buildPlayGroupCard(
					InGameMenuController.SettingGroup.CONTROLS_AND_ABORT.label(),
					InGameMenuController.SettingGroup.CONTROLS_AND_ABORT,
					ctrlRows, idx, compact, false)).growX().row();
		}
	}

	private Table buildPlayGroupCard(
			String title,
			InGameMenuController.SettingGroup group,
			List<InGameMenuController.SettingRow> rows,
			int startGlobalIdx,
			boolean compact,
			boolean twoColCard) {
		final Table card = new Table();
		card.setBackground(theme.cardBg);
		card.pad(compact ? 8f : 10f, compact ? 9f : 12f, compact ? 8f : 10f, compact ? 9f : 12f);
		card.top().left();

		addCardHeader(card, title, null);
		for (int i = 0; i < rows.size(); i++) {
			if (i > 0) {
				addHairline(card);
			}
			final InGameMenuController.SettingRow r = rows.get(i);
			buildPlaySettingRow(card, group, r.key(), startGlobalIdx + i, r, compact, twoColCard);
		}
		return card;
	}

	private void buildPlaySettingRow(
			Table card,
			InGameMenuController.SettingGroup group,
			PlaySettingKey key,
			int rowIdx,
			InGameMenuController.SettingRow initialRow,
			boolean compact,
			boolean twoColCard) {
		final Table item = new Table();
		item.setBackground(theme.row);
		item.pad(twoColCard ? 6.5f : 6f, 6f, twoColCard ? 6.5f : 6f, 6f);

		final Label nameLbl = truncate(initialRow.label(), theme.normal);
		final Label badgeLbl = truncate("", theme.faint);
		final Table badgeBox = new Table();
		badgeBox.setBackground(theme.tagNeutral);
		badgeBox.pad(1f, compact ? 4f : 6f, 1f, compact ? 4f : 6f);
		badgeBox.add(badgeLbl).minWidth(0f);
		badgeBox.setTouchable(Touchable.disabled);

		final Table resetBox = new Table();
		resetBox.defaults().height(22f).spaceRight(compact ? 2f : 4f);
		final TextButton undoBtn = button(MenuI18n.t("ui.play.undo"), theme.quiet, () -> controller.undoSession(key), true);
		final TextButton followBtn = button(MenuI18n.t("ui.play.follow"), theme.link, () -> controller.resetToInherit(key), true);
		final TextButton defBtn = button(MenuI18n.t("ui.play.default"), theme.link, () -> controller.resetToDefault(key), true);
		undoBtn.pad(0f, 5f, 0f, 5f);
		followBtn.pad(0f, 4f, 0f, 4f);
		defBtn.pad(0f, 4f, 0f, 4f);
		resetBox.add(undoBtn);
		resetBox.add(followBtn);
		resetBox.add(defBtn).spaceRight(0f);

		final Table controlHolder = new Table();
		final java.util.function.Consumer<InGameMenuController.SettingRow> controlUpdater =
				createPlaySettingControl(controlHolder, key, initialRow, compact, twoColCard);

		final boolean isBool = key.type() == PlaySettingKey.Type.BOOL;
		if (compact || (twoColCard && !isBool)) {
			final Table top = new Table();
			top.left();
			top.add(nameLbl).growX().minWidth(0f).left().padRight(5f);
			top.add(badgeBox).padRight(5f);
			top.add(resetBox).right();
			item.add(top).growX().minWidth(0f).row();
			item.add(controlHolder).growX().minWidth(0f).padTop(4f).row();
		} else {
			final Table left = new Table();
			left.left();
			left.add(nameLbl).left().spaceRight(6f);
			left.add(badgeBox).left();
			item.add(left).growX().minWidth(0f).left().padRight(6f);
			item.add(controlHolder).right().padRight(6f);
			item.add(resetBox).right();
		}
		card.add(item).growX().minWidth(0f).row();

		inPlaceUpdaters.add(() -> {
			final InGameMenuController.SettingRow row = findPlaySettingRow(group, key);
			if (row == null) return;
			final boolean focused = controller.getFocusedIndex() == rowIdx;
			final boolean editable = row.isEditableAtTarget();
			item.setBackground(focused ? theme.selected : theme.row);
			nameLbl.setStyle(focused ? theme.emphasis : theme.normal);

			final String pillText;
			final Label.LabelStyle pillStyle;
			final Drawable pillBg;
			if (!editable) {
				pillText = controller.getExplicitEditTarget() == SettingTier.SKIN && key.allows(SettingTier.SKIN)
						? MenuI18n.t("ui.play.needSkinOverride")
						: MenuI18n.tf("ui.play.onlyTiers", InGameMenuController.allowedTiersLabel(key));
				pillStyle = theme.hint;
				pillBg = theme.tagRestart;
			} else {
				pillText = InGameMenuController.tierLabel(row.sourceTier()) + (compact ? "·" : " · ")
						+ shortTimingLabel(row.applyTiming());
				if (row.hasSessionOverride()) {
					pillStyle = theme.hint;
					pillBg = theme.tagRestart;
				} else if (row.applyTiming() == ApplyTiming.IMMEDIATE) {
					pillStyle = theme.teal;
					pillBg = theme.tagLive;
				} else if (row.applyTiming() == ApplyTiming.NEXT_PLAY) {
					pillStyle = theme.accent;
					pillBg = theme.tagNext;
				} else {
					pillStyle = theme.faint;
					pillBg = theme.tagNeutral;
				}
			}
			badgeLbl.setText(pillText);
			badgeLbl.setStyle(pillStyle);
			badgeBox.setBackground(pillBg);

			undoBtn.setVisible(row.hasSessionOverride());
			undoBtn.setDisabled(!row.hasSessionOverride());
			followBtn.setDisabled(!editable);
			defBtn.setDisabled(!editable);

			controlUpdater.accept(row);
			if (focused) focusedScrollTarget = item;
		});
	}

	private java.util.function.Consumer<InGameMenuController.SettingRow> createPlaySettingControl(
			Table holder, PlaySettingKey key, InGameMenuController.SettingRow initial,
			boolean compact, boolean twoColCard) {
		final float h = compact ? 25f : 26f;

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

		// Inline SegmentedBars inside cards use skewedActive=false (non-skewed rounded pills)
		if (key == PlaySettingKey.FIX_HISPEED && !compact) {
			final List<MenuWidgets.SegmentedBar.Option<Integer>> opts = List.of(
					new MenuWidgets.SegmentedBar.Option<>(PlayConfig.FIX_HISPEED_OFF, "OFF", "PLAY_FIX_HS_0"),
					new MenuWidgets.SegmentedBar.Option<>(PlayConfig.FIX_HISPEED_STARTBPM, "START", "PLAY_FIX_HS_1"),
					new MenuWidgets.SegmentedBar.Option<>(PlayConfig.FIX_HISPEED_MAXBPM, "MAX", "PLAY_FIX_HS_2"),
					new MenuWidgets.SegmentedBar.Option<>(PlayConfig.FIX_HISPEED_MAINBPM, "MAIN", "PLAY_FIX_HS_3"),
					new MenuWidgets.SegmentedBar.Option<>(PlayConfig.FIX_HISPEED_MINBPM, "MIN", "PLAY_FIX_HS_4"));
			final int initVal = initial.effectiveValue() instanceof Number n ? n.intValue() : PlayConfig.FIX_HISPEED_MAINBPM;
			final MenuWidgets.SegmentedBar<Integer> bar = new MenuWidgets.SegmentedBar<>(
					theme, opts, initVal, h - 2f, v -> controller.setSettingValue(key, v), false);
			if (twoColCard) {
				holder.add(bar).growX().minWidth(0f);
			} else {
				holder.add(bar).width(280f).right();
			}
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
					theme, opts, initVal, h - 2f, v -> controller.setSettingValue(key, v), false);
			if (twoColCard) {
				holder.add(bar).growX().minWidth(0f);
			} else {
				holder.add(bar).width(248f).right();
			}
			return row -> {
				int v = row.effectiveValue() instanceof Number n ? n.intValue() : 0;
				bar.setSelected(v);
				bar.setDisabled(!row.isEditableAtTarget());
			};
		}

		final float[] sliderSpec = playSliderSpec(key);
		if (sliderSpec != null) {
			final boolean isDuration = key == PlaySettingKey.DURATION;
			final float initVal = initial.effectiveValue() instanceof Number n
					? (isDuration ? InGameMenuController.durationToGreenNumber(n.intValue()) : n.floatValue())
					: sliderSpec[0];
			final float fineStep = sliderSpec[2];
			final float shiftStep = sliderSpec[3];
			final float roundScale = sliderSpec[4];
			final boolean isPercent = key == PlaySettingKey.LANECOVER
					|| key == PlaySettingKey.LIFT || key == PlaySettingKey.HIDDEN;
			final boolean allowDecimal = key.type() == PlaySettingKey.Type.FLOAT;
			final boolean allowNegative = !isDuration && key.min() < 0.0;
			final double displayScale = isPercent ? 100.0 : 1.0;
			final double minBound = isDuration ? InGameMenuController.GREEN_NUMBER_MIN : key.min();
			final double maxBound = isDuration ? InGameMenuController.GREEN_NUMBER_MAX : key.max();
			final MenuWidgets.SmoothSlider slider = new MenuWidgets.SmoothSlider(
					theme,
					sliderSpec[0], sliderSpec[1], fineStep,
					initVal, initial.formattedValue(),
					compact ? 66f : 70f,
					"PLAY_MINUS_" + key.name(),
					"PLAY_PLUS_" + key.name(),
					() -> stepPlaySettingFine(key, -1, fineStep, shiftStep, roundScale),
					() -> stepPlaySettingFine(key, 1, fineStep, shiftStep, roundScale),
					v -> commitPlaySettingNumber(key, v, roundScale),
					minBound, maxBound,
					allowDecimal,
					allowNegative,
					displayScale,
					() -> formatPlayRawValue(key, isPercent),
					this::onNumericEditStateChanged,
					"PLAY_INPUT_" + key.name());
			slider.setTrackName("PLAY_SLIDER_" + key.name());
			if (compact || twoColCard) {
				holder.add(slider).growX().minWidth(0f);
			} else {
				holder.add(slider).width(258f).right();
			}
			return row -> {
				float v = row.effectiveValue() instanceof Number n
						? (isDuration ? InGameMenuController.durationToGreenNumber(n.intValue()) : n.floatValue())
						: sliderSpec[0];
				boolean focusedAdj = controller.isAdjustMode();
				slider.updateState(v, row.formattedValue(), !row.isEditableAtTarget(),
						row.hasSessionOverride(), focusedAdj);
			};
		}

		final boolean isChoiceFallback = key == PlaySettingKey.FIX_HISPEED || key == PlaySettingKey.NOTE_VISIBILITY;
		if (!isChoiceFallback) {
			final float fineStep;
			final float shiftStep;
			final float roundScale;
			if (key == PlaySettingKey.LANECOVER_MARGIN_LOW) {
				fineStep = 0.001f; shiftStep = 0.01f; roundScale = 1000f;
			} else if (key == PlaySettingKey.LANECOVER_MARGIN_HIGH) {
				fineStep = 0.005f; shiftStep = 0.05f; roundScale = 1000f;
			} else {
				fineStep = 10f; shiftStep = 50f; roundScale = 1f;
			}
			final boolean allowDecimal = key.type() == PlaySettingKey.Type.FLOAT;
			final boolean allowNegative = key.min() < 0.0;
			final TextButton minus = button("-", theme.miniIconBtn,
					() -> stepPlaySettingFine(key, -1, fineStep, shiftStep, roundScale), true);
			minus.setName("PLAY_MINUS_" + key.name());
			final TextButton plus = button("+", theme.miniIconBtn,
					() -> stepPlaySettingFine(key, 1, fineStep, shiftStep, roundScale), true);
			plus.setName("PLAY_PLUS_" + key.name());
			final MenuWidgets.NumericInput numInput = new MenuWidgets.NumericInput(
					theme,
					key.min(), key.max(),
					allowDecimal, allowNegative, 1.0,
					initial.formattedValue(),
					() -> formatPlayRawValue(key, false),
					committed -> commitPlaySettingNumber(key, (float) committed, roundScale),
					this::onNumericEditStateChanged);
			numInput.setAlignment(Align.center);
			numInput.setName("PLAY_INPUT_" + key.name());
			holder.add(minus).size(26f, h).spaceRight(4f);
			holder.add(numInput).width(compact ? 96f : 94f).height(h);
			holder.add(plus).size(26f, h).padLeft(4f);
			return row -> {
				boolean editable = row.isEditableAtTarget();
				minus.setDisabled(!editable);
				plus.setDisabled(!editable);
				numInput.updateDisplay(row.formattedValue(), !editable,
						!editable ? theme.faint : (row.hasSessionOverride() ? theme.hint : theme.normal));
			};
		}

		final TextButton minus = button(compact ? "<" : "-",
				theme.miniIconBtn, () -> controller.stepSetting(key, -1), true);
		final TextButton plus = button(compact ? ">" : "+",
				theme.miniIconBtn, () -> controller.stepSetting(key, 1), true);
		final Label val = truncate(initial.formattedValue(), theme.normal);
		val.setAlignment(Align.center);
		holder.add(minus).size(26f, h).spaceRight(4f);
		holder.add(val).width(compact ? 114f : 110f);
		holder.add(plus).size(26f, h).padLeft(4f);
		return row -> {
			boolean editable = row.isEditableAtTarget();
			minus.setDisabled(!editable);
			plus.setDisabled(!editable);
			val.setText(row.formattedValue());
			val.setStyle(!editable ? theme.faint : (row.hasSessionOverride() ? theme.hint : theme.normal));
		};
	}

	/** Returns { sliderMin, sliderMax, fineStep, shiftStep, roundScale } for continuous Play Settings. */
	private static float[] playSliderSpec(PlaySettingKey key) {
		return switch (key) {
			case HISPEED -> new float[] { 0.5f, 10.0f, 0.01f, 0.10f, 100f };
			case DURATION -> new float[] { 60f, 1200f, 1f, 10f, 1f };
			case LANECOVER, LIFT, HIDDEN -> new float[] { 0.0f, 1.0f, 0.001f, 0.01f, 1000f };
			case HISPEED_MARGIN -> new float[] { 0.05f, 2.0f, 0.01f, 0.10f, 100f };
			case CONSTANT_FADEIN_TIME -> new float[] { 0f, 1000f, 1f, 10f, 1f };
			case JUDGETIMING -> new float[] { -200f, 200f, 1f, 10f, 1f };
			case ESC_ABORT_PRESS_DURATION -> new float[] { 300f, 5000f, 10f, 100f, 1f };
			default -> null;
		};
	}

	private Object readPlaySettingValue(PlaySettingKey key) {
		for (InGameMenuController.SettingGroup group : InGameMenuController.SettingGroup.values()) {
			final InGameMenuController.SettingRow row = findPlaySettingRow(group, key);
			if (row != null && row.effectiveValue() != null) {
				return row.effectiveValue();
			}
		}
		return key.defaultValue();
	}

	private void stepPlaySettingFine(PlaySettingKey key, int dir, float fineStep, float shiftStep, float roundScale) {
		final Object curObj = readPlaySettingValue(key);
		if (key == PlaySettingKey.DURATION) {
			final int curMs = curObj instanceof Number n ? n.intValue() : ((Number) key.defaultValue()).intValue();
			final int curGn = InGameMenuController.durationToGreenNumber(curMs);
			final float delta = dir * (MenuWidgets.isShiftHeld() ? shiftStep : fineStep);
			commitPlaySettingNumber(key, curGn + delta, roundScale);
			return;
		}
		final float cur = curObj instanceof Number n ? n.floatValue() : ((Number) key.defaultValue()).floatValue();
		final float delta = dir * (MenuWidgets.isShiftHeld() ? shiftStep : fineStep);
		commitPlaySettingNumber(key, cur + delta, roundScale);
	}

	private void commitPlaySettingNumber(PlaySettingKey key, float rawValue, float roundScale) {
		if (key == PlaySettingKey.DURATION) {
			final int gn = Math.max(InGameMenuController.GREEN_NUMBER_MIN,
					Math.min(InGameMenuController.GREEN_NUMBER_MAX, Math.round(rawValue)));
			controller.setSettingValue(key, Integer.valueOf(InGameMenuController.greenNumberToDuration(gn)));
			return;
		}
		if (key.type() == PlaySettingKey.Type.INT) {
			final int clamped = Math.max((int) key.min(), Math.min((int) key.max(), Math.round(rawValue)));
			controller.setSettingValue(key, Integer.valueOf(clamped));
		} else {
			final float rounded = roundScale > 0f ? (Math.round(rawValue * roundScale) / roundScale) : rawValue;
			final float clamped = Math.max((float) key.min(), Math.min((float) key.max(), rounded));
			controller.setSettingValue(key, Float.valueOf(clamped));
		}
	}

	private String formatPlayRawValue(PlaySettingKey key, boolean isPercent) {
		final Object val = readPlaySettingValue(key);
		final float num = val instanceof Number n ? n.floatValue() : ((Number) key.defaultValue()).floatValue();
		if (key == PlaySettingKey.DURATION) {
			return Integer.toString(InGameMenuController.durationToGreenNumber(Math.round(num)));
		}
		if (key.type() == PlaySettingKey.Type.INT) {
			return Integer.toString(Math.round(num));
		}
		if (isPercent) {
			return String.format(Locale.ROOT, "%.1f", num * 100f);
		}
		if (key == PlaySettingKey.LANECOVER_MARGIN_LOW || key == PlaySettingKey.LANECOVER_MARGIN_HIGH) {
			return String.format(Locale.ROOT, "%.3f", num);
		}
		return String.format(Locale.ROOT, "%.2f", num);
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

	// ---- View.RANDOM_TRAINER (Zero-Scroll Wide 3-Band Stitch E/F Layout) -----------------------

	private void buildRandomTrainerBody(Table content, float contentW, boolean compact, boolean wideSplit) {
		final RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
		if (rt == null) {
			content.add(new Label(MenuI18n.t("rt.ui.notReady"), theme.faint)).row();
			return;
		}
		final RandomTrainerConfig rtc = rt.getConfig();
		final int side = rt.getActiveSide();
		final int visualDeckSide = rt.getVisualDeckSide();
		final String sideLabel = rt.getVisualSideLabel();
		final boolean dp = rt.isDoublePlayMode();
		final Mode activeMode = rt.getActiveMode();
		final boolean is24k = activeMode == Mode.KEYBOARD_24K || activeMode == Mode.KEYBOARD_24K_DOUBLE;
		final RandomTrainerConfig.ArrangementMode sideMode = rt.getArrangementMode(side);
		final boolean groupActive = rt.isToolboxGroupActive(side);
		final boolean lockActive = rt.isToolboxLockRandomActive(side);
		final boolean legacyConstrained = sideMode == RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM
				&& !groupActive && !lockActive;
		final int laneCount = rt.getLaneCount(side);
		final float btnH = compact ? 26f : 28f;

		// NOTE: infoCard & sideRow clutter removed (provenance lives in Header status capsule).
		// Active Key-Order well (always keeps KeyDeckWidget as direct child of keyWell for #792!).
		final Table keyWell = new Table();
		keyWell.setBackground(theme.keyWellBg);
		keyWell.pad(compact ? 7f : 9f);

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
			keyWell.add(codeBox).growX().minWidth(0f).minHeight(compact ? 36f : 34f).padBottom(6f).row();
		} else {
			codeBox.pad(2f, 8f, 2f, 8f);
			codeLbl = truncate("", theme.emphasis);
			codeLbl.setName("RT_CODE_BOX");
			codeLbl.setAlignment(Align.left);
			codeBox.add(codeLbl).growX().minWidth(0f).left();
		}

		// Gate 1: Zero skewed text clipping — EN >= 46f (50f wide / 42f compact), ZH/JA >= 34f (38f wide / 32f compact)
		// NEVER call .pad(0f) on slanted buttons so the 10px slant margin is always respected!
		final boolean isEn = MenuI18n.getActive() == MenuI18n.UiLanguage.EN;
		final float tbBtnW = compact ? (isEn ? 42f : 32f) : (isEn ? 50f : 38f);
		final float tbPadX = compact ? 6f : 10f;

		final TextButton tbNormalBtn = makeToolboxModeButton(MenuI18n.t("rt.ui.tb.normal"), "RT_PRESET_IDENTITY", tbPadX, () -> {
			rt.applyToolboxNormal(side);
			controller.markDirty();
		});
		final TextButton tbMirrorBtn = makeToolboxModeButton(MenuI18n.t("rt.ui.tb.mirror"), "RT_PRESET_MIRROR", tbPadX, () -> {
			rt.applyToolboxMirror(side);
			controller.markDirty();
		});
		final TextButton tbRandomBtn = makeToolboxModeButton(MenuI18n.t("rt.ui.tb.random"), "RT_MODE_OFF", tbPadX, () -> {
			rt.applyToolboxRandom(side);
			controller.markDirty();
		});
		final TextButton tbGroupBtn = makeToolboxModeButton(MenuI18n.t("rt.ui.tb.group"), "RT_TB_GROUP", tbPadX, () -> {
			rt.toggleToolboxGroup(side);
			controller.markDirty();
		});
		final TextButton tbLockBtn = makeToolboxModeButton(MenuI18n.t("rt.ui.tb.lock"), "RT_TB_LOCK", tbPadX, () -> {
			rt.toggleToolboxLockRandom(side);
			controller.markDirty();
		});

		final Table tbHeader = new Table();
		tbHeader.left();
		final Label tbSideLbl = new Label(sideLabel, theme.accent);
		tbHeader.add(tbSideLbl).left().spaceRight(compact ? 5f : 8f);
		if (is24k) {
			tbHeader.add().growX();
		} else {
			tbHeader.add(codeBox).growX().minWidth(0f).height(26f).spaceRight(compact ? 5f : 8f);
		}
		tbHeader.add(tbNormalBtn).size(tbBtnW, 26f).spaceRight(3f);
		tbHeader.add(tbMirrorBtn).size(tbBtnW, 26f).spaceRight(3f);
		tbHeader.add(tbRandomBtn).size(tbBtnW, 26f).spaceRight(3f);
		tbHeader.add(tbGroupBtn).size(tbBtnW, 26f).spaceRight(3f);
		tbHeader.add(tbLockBtn).size(tbBtnW, 26f);
		keyWell.add(tbHeader).growX().minWidth(0f).padBottom(4f).row();

		final Label cueLbl = truncate("", theme.faint);
		cueLbl.setAlignment(Align.left);
		keyWell.add(cueLbl).growX().minWidth(0f).left().padBottom(compact ? 4f : 6f).row();

		if (rt.isStoredFixedLanesLengthMismatch(side)) {
			final Label mismatch = new Label(MenuI18n.t("rt.ui.mismatch"), theme.hint);
			mismatch.setWrap(true);
			keyWell.add(mismatch).growX().minWidth(0f).left().padBottom(4f).row();
		}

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

		// Prepare DP side selector buttons (compact TextButtons with clip=true for #792!)
		final MenuWidgets.SegmentedBar<Integer> dpSideBar;
		final TextButton dp1pBtn;
		final TextButton dp2pBtn;
		final Label dpOtherCodeLbl;
		final Label dpOtherSummaryLbl;

		if (dp && !is24k && wideSplit) {
			dpSideBar = null;
			dp1pBtn = makeDpSideHeaderButton(compactSideBarLabel(rt, 0), "RT_SIDE_1P", side == 0, () -> {
				rt.setActiveSide(0);
				controller.markDirty();
			});
			dp2pBtn = makeDpSideHeaderButton(compactSideBarLabel(rt, 1), "RT_SIDE_2P", side == 1, () -> {
				rt.setActiveSide(1);
				controller.markDirty();
			});
			dpOtherCodeLbl = truncate("", theme.emphasis);
			dpOtherSummaryLbl = truncate("", theme.faint);
		} else if (dp) {
			dpSideBar = new MenuWidgets.SegmentedBar<>(
					theme,
					List.of(
							new MenuWidgets.SegmentedBar.Option<>(0, compactSideBarLabel(rt, 0), "RT_SIDE_1P"),
							new MenuWidgets.SegmentedBar.Option<>(1, compactSideBarLabel(rt, 1), "RT_SIDE_2P")),
					side, btnH - 2f,
					s -> {
						rt.setActiveSide(s);
						controller.markDirty();
					});
			dp1pBtn = null;
			dp2pBtn = null;
			dpOtherCodeLbl = null;
			dpOtherSummaryLbl = null;
		} else {
			dpSideBar = null;
			dp1pBtn = null;
			dp2pBtn = null;
			dpOtherCodeLbl = null;
			dpOtherSummaryLbl = null;
		}

		// Recent chips helper (placed in right card in SP wide, or inside Band 2/3 in DP/24K/compact)
		final List<int[]> recent = rt.getRecentPatterns(side);
		final Table recentGrid = buildRecentPatternsGrid(rt, side, laneCount, recent, compact ? 2 : 3, btnH - 2f);

		// Constrained sample preview controls (always created when in CONSTRAINED_RANDOM!)
		final Label previewLbl;
		final TextButton rerollBtn;
		final TextButton clearLocksBtn;
		final Table previewHolder;
		if (sideMode == RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM) {
			previewLbl = truncate("", theme.accent);
			rerollBtn = button(MenuI18n.t("rt.ui.reroll"), theme.quiet, () -> {
				rt.rerollConstrainedPreview();
				controller.markDirty();
			}, true);
			rerollBtn.setName("RT_REROLL_PREVIEW");
			rerollBtn.getLabel().setEllipsis(true);
			clearLocksBtn = button(MenuI18n.t("rt.ui.clearLocks"), theme.quiet, () -> {
				rt.clearLockedPositions(side);
				controller.markDirty();
			}, true);
			clearLocksBtn.setName("RT_CLEAR_LOCKS");
			clearLocksBtn.getLabel().setEllipsis(true);
			previewHolder = new Table();
		} else {
			previewLbl = null;
			rerollBtn = null;
			clearLocksBtn = null;
			previewHolder = null;
		}

		// ---- BAND 1: Key-Deck Cards --------------------------------------------------------
		final Table band1FocusContainer;
		if (is24k || !wideSplit) {
			final Table keyCard = new Table();
			keyCard.setBackground(theme.cardBg);
			keyCard.pad(compact ? 7f : 10f);
			if (dpSideBar != null) {
				keyCard.add(dpSideBar).growX().minWidth(0f).padBottom(7f).row();
			}
			keyCard.add(keyWell).growX().minWidth(0f).row();
			content.add(keyCard).growX().row();
			band1FocusContainer = keyCard;
		} else if (dp) {
			// Wide DP: 1P Card Left | 2P Card Right (active side gets interactive keyWell, inactive gets summary)
			final float activeW = Math.max(460f, Math.round(contentW * 0.54f));
			final float inactiveW = Math.max(320f, contentW - activeW - 10f);

			final Table card1P = new Table();
			card1P.setBackground(theme.cardBg);
			card1P.pad(9f);
			card1P.top().left();
			final Table head1P = new Table();
			head1P.left();
			head1P.add(dp1pBtn).height(26f).maxWidth(180f).left();
			head1P.add().expandX();
			card1P.add(head1P).growX().minWidth(0f).padBottom(6f).row();

			final Table card2P = new Table();
			card2P.setBackground(theme.cardBg);
			card2P.pad(9f);
			card2P.top().left();
			final Table head2P = new Table();
			head2P.left();
			head2P.add(dp2pBtn).height(26f).maxWidth(180f).left();
			head2P.add().expandX();
			card2P.add(head2P).growX().minWidth(0f).padBottom(6f).row();

			final Table otherWell = new Table();
			otherWell.setBackground(theme.subCardBg);
			otherWell.pad(10f);
			otherWell.left();
			otherWell.add(dpOtherCodeLbl).growX().minWidth(0f).left().padBottom(4f).row();
			otherWell.add(dpOtherSummaryLbl).growX().minWidth(0f).left().row();
			otherWell.setTouchable(Touchable.enabled);
			final int otherSideIdx = side == 0 ? 1 : 0;
			otherWell.addListener(new ClickListener() {
				@Override
				public void clicked(InputEvent event, float x, float y) {
					rt.setActiveSide(otherSideIdx);
					controller.markDirty();
				}
			});

			if (side == 0) {
				card1P.add(keyWell).growX().minWidth(0f).row();
				card2P.add(otherWell).grow().minWidth(0f).row();
			} else {
				card1P.add(otherWell).grow().minWidth(0f).row();
				card2P.add(keyWell).growX().minWidth(0f).row();
			}

			final Table band1 = new Table();
			band1.add(card1P).width(side == 0 ? activeW : inactiveW).top().fillY().spaceRight(10f);
			band1.add(card2P).width(side == 1 ? activeW : inactiveW).top().fillY();
			content.add(band1).growX().row();
			band1FocusContainer = side == 0 ? card1P : card2P;
		} else {
			// Wide SP: Left Card (~58% width = active 1P keyWell) | Right Card (~42% = Recent / Sample summary)
			final float leftW = Math.max(510f, Math.round(contentW * 0.57f));
			final float rightW = Math.max(280f, contentW - leftW - 10f);

			final Table leftCard = new Table();
			leftCard.setBackground(theme.cardBg);
			leftCard.pad(9f);
			leftCard.top().left();
			leftCard.add(keyWell).growX().minWidth(0f).row();

			final Table rightCard = new Table();
			rightCard.setBackground(theme.cardBg);
			rightCard.pad(9f, 11f, 9f, 11f);
			rightCard.top().left();
			addCardHeader(rightCard,
					sideMode == RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM
							? MenuI18n.tf("rt.ui.heading.sample", sideLabel)
							: MenuI18n.t("rt.ui.recent"),
					null);
			if (previewHolder != null && !legacyConstrained) {
				previewHolder.pad(4f, 6f, 4f, 6f);
				previewHolder.setBackground(theme.subCardBg);
				previewHolder.add(previewLbl).colspan(2).growX().minWidth(0f).left().padBottom(6f).row();
				previewHolder.add(rerollBtn).uniformX().fillX().minWidth(0f).height(btnH - 2f).spaceRight(5f);
				previewHolder.add(clearLocksBtn).uniformX().fillX().minWidth(0f).height(btnH - 2f);
				rightCard.add(previewHolder).growX().minWidth(0f).padBottom(recentGrid != null ? 7f : 0f).row();
			}
			if (recentGrid != null) {
				rightCard.add(recentGrid).growX().minWidth(0f).row();
			} else if (previewHolder == null || legacyConstrained) {
				final Table emptyWell = new Table();
				emptyWell.setBackground(theme.subCardBg);
				emptyWell.pad(10f);
				emptyWell.add(truncate(MenuI18n.t("ui.alert.rtIdle"), theme.faint)).growX().minWidth(0f).left();
				rightCard.add(emptyWell).growX().minWidth(0f).row();
			}

			final Table band1 = new Table();
			band1.add(leftCard).width(leftW).top().fillY().spaceRight(10f);
			band1.add(rightCard).width(rightW).top().fillY();
			content.add(band1).growX().row();
			band1FocusContainer = leftCard;
		}

		// ---- Legacy Full-Width Constrained Random Card (only when non-toolbox CONSTRAINED_RANDOM) --
		final Table sameColorRow;
		final Label scLbl;
		final MenuWidgets.ToggleSwitch scSwitch;
		final Table maxOrigRow;
		final Label moLbl;
		final Label moVal;
		final MenuWidgets.KeyDeckWidget lockDeck;

		if (legacyConstrained) {
			final Table constrainedCard = new Table();
			constrainedCard.setBackground(theme.cardBg);
			constrainedCard.pad(compact ? 8f : 10f, compact ? 9f : 12f, compact ? 8f : 10f, compact ? 9f : 12f);
			addCardHeader(constrainedCard, MenuI18n.tf("rt.ui.heading.constrained", sideLabel), null);

			sameColorRow = new Table();
			sameColorRow.setBackground(theme.row);
			sameColorRow.pad(5f, 6f, 5f, 6f);
			scLbl = truncate(MenuI18n.t("rt.ui.sameColor"), theme.normal);
			scSwitch = new MenuWidgets.ToggleSwitch(theme, rtc.isSameColor(side), next -> {
				rt.setSameColor(side, next);
				controller.markDirty();
			});
			scSwitch.setName("RT_SAME_COLOR");
			sameColorRow.add(scLbl).growX().minWidth(0f).left().padRight(8f);
			sameColorRow.add(scSwitch).right();

			maxOrigRow = new Table();
			maxOrigRow.setBackground(theme.row);
			maxOrigRow.pad(5f, 6f, 5f, 6f);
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
			moControls.add(moMinus).size(26f, btnH - 2f);
			moControls.add(moVal).width(compact ? 88f : 104f);
			moControls.add(moPlus).size(26f, btnH - 2f).spaceRight(0f);
			maxOrigRow.add(moLbl).growX().minWidth(0f).left().padRight(8f);
			maxOrigRow.add(moControls).right();

			if (wideSplit) {
				final Table topOpts = new Table();
				topOpts.add(sameColorRow).uniformX().growX().minWidth(0f).spaceRight(10f);
				topOpts.add(maxOrigRow).uniformX().growX().minWidth(0f);
				constrainedCard.add(topOpts).growX().padBottom(6f).row();
			} else {
				constrainedCard.add(sameColorRow).growX().row();
				addHairline(constrainedCard);
				constrainedCard.add(maxOrigRow).growX().padBottom(6f).row();
			}

			lockDeck = new MenuWidgets.KeyDeckWidget(
					theme, activeMode, visualDeckSide, rtc.isIncludeScratch(), true, compact,
					slotIdx -> {
						rt.cycleLockedPosition(side, slotIdx);
						controller.markDirty();
					});
			final Table lockWell = new Table();
			lockWell.setBackground(theme.keyWellBg);
			lockWell.pad(6f);
			lockWell.add(lockDeck).growX().minWidth(0f);
			constrainedCard.add(lockWell).growX().minWidth(0f).padBottom(6f).row();

			previewHolder.pad(4f, 6f, 4f, 6f);
			if (compact) {
				previewHolder.add(previewLbl).colspan(2).growX().minWidth(0f).left().padBottom(4f).row();
				previewHolder.add(rerollBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(5f);
				previewHolder.add(clearLocksBtn).uniformX().fillX().minWidth(0f).height(btnH);
			} else {
				previewHolder.add(previewLbl).growX().minWidth(0f).left().padRight(8f);
				previewHolder.add(rerollBtn).height(btnH).spaceRight(6f);
				previewHolder.add(clearLocksBtn).height(btnH);
			}
			constrainedCard.add(previewHolder).growX().row();
			content.add(constrainedCard).growX().row();
		} else {
			sameColorRow = null;
			scLbl = null;
			scSwitch = null;
			maxOrigRow = null;
			moLbl = null;
			moVal = null;
			lockDeck = null;
		}

		// ---- BAND 2: Presets & Arrangement Rules Card --------------------------------------
		final Table presetCard = new Table();
		presetCard.setBackground(theme.cardBg);
		presetCard.pad(compact ? 7f : 9f, compact ? 9f : 12f, compact ? 7f : 9f, compact ? 9f : 12f);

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

		final TextButton resetSideBtn = button(MenuI18n.t("rt.ui.resetSide"), theme.quiet, () -> {
			rt.resetSide(side);
			controller.markDirty();
		}, true);
		resetSideBtn.setName("RT_RESET_SIDE");
		resetSideBtn.getLabel().setEllipsis(true);

		final Table utilRow = new Table();
		utilRow.add(shiftLeftBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(5f);
		utilRow.add(shiftRightBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(5f);
		utilRow.add(randomOnceBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(5f);
		utilRow.add(fromReplayBtn).uniformX().fillX().minWidth(0f).height(btnH).spaceRight(5f);
		utilRow.add(resetSideBtn).uniformX().fillX().minWidth(0f).height(btnH);
		presetCard.add(utilRow).growX().minWidth(0f).row();

		addHairline(presetCard);

		final Table scratchWell = new Table();
		scratchWell.setBackground(theme.subCardBg);
		scratchWell.pad(5f, 8f, 5f, 8f);
		final Label scratchLbl = truncate(MenuI18n.t("rt.ui.scratch"), theme.normal);
		final MenuWidgets.ToggleSwitch scratchSwitch = new MenuWidgets.ToggleSwitch(
				theme, rtc.isIncludeScratch(),
				next -> {
					rt.setIncludeScratch(next);
					controller.markDirty();
				});
		scratchSwitch.setName("RT_INCLUDE_SCRATCH");
		scratchWell.add(scratchLbl).growX().minWidth(0f).left().padRight(6f);
		scratchWell.add(scratchSwitch).right();

		final Table modeWell = new Table();
		modeWell.setBackground(theme.subCardBg);
		modeWell.pad(4f, 6f, 4f, 6f);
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
		modeWell.add(manualModeBtn).uniformX().growX().minWidth(0f).height(btnH - 2f).spaceRight(5f);
		modeWell.add(constrainedModeBtn).uniformX().growX().minWidth(0f).height(btnH - 2f);

		// In DP / 24K / compact where previewHolder wasn't already placed in Band 1 Right Card:
		final boolean previewPlacedInBand2 = previewHolder != null && !legacyConstrained && (dp || is24k || !wideSplit);
		if (previewPlacedInBand2) {
			previewHolder.setBackground(theme.subCardBg);
			previewHolder.pad(4f, 6f, 4f, 6f);
			if (compact) {
				previewHolder.add(previewLbl).colspan(2).growX().minWidth(0f).left().padBottom(4f).row();
				previewHolder.add(rerollBtn).uniformX().fillX().minWidth(0f).height(btnH - 2f).spaceRight(5f);
				previewHolder.add(clearLocksBtn).uniformX().fillX().minWidth(0f).height(btnH - 2f);
			} else {
				previewHolder.add(previewLbl).growX().minWidth(0f).left().padRight(6f);
				previewHolder.add(rerollBtn).height(btnH - 2f).spaceRight(4f);
				previewHolder.add(clearLocksBtn).height(btnH - 2f);
			}
		}

		if (wideSplit) {
			final Table wellRow = new Table();
			wellRow.add(scratchWell).uniformX().growX().fillY().minWidth(0f).spaceRight(8f);
			wellRow.add(modeWell).uniformX().growX().fillY().minWidth(0f).spaceRight(previewPlacedInBand2 ? 8f : 0f);
			if (previewPlacedInBand2) {
				wellRow.add(previewHolder).uniformX().growX().fillY().minWidth(0f);
			}
			presetCard.add(wellRow).growX().minWidth(0f).row();
		} else {
			presetCard.add(modeWell).growX().minWidth(0f).padBottom(5f).row();
			presetCard.add(scratchWell).growX().minWidth(0f).row();
			if (previewPlacedInBand2) {
				presetCard.add(previewHolder).growX().minWidth(0f).padTop(5f).row();
			}
		}

		if (recentGrid != null && (dp || is24k || !wideSplit)) {
			presetCard.add(new Label(MenuI18n.t("rt.ui.recent"), theme.faint)).left().padTop(6f).padBottom(3f).row();
			presetCard.add(recentGrid).growX().minWidth(0f).row();
		}
		content.add(presetCard).growX().row();

		// ---- BAND 3: Training & IR Policy Card (2-col wide, 1-col compact) -----------------
		final Table trainingCard = new Table();
		trainingCard.setBackground(theme.cardBg);
		trainingCard.pad(compact ? 7f : 9f, compact ? 9f : 12f, compact ? 7f : 9f, compact ? 9f : 12f);

		final Table trainHeader = new Table();
		trainHeader.left();
		trainHeader.add(truncate(MenuI18n.t("rt.ui.heading.training") + " · " + MenuI18n.t("rt.ui.heading.irPolicy"), theme.kicker))
				.growX().minWidth(0f).left();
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
		trainHeader.add(resetTrainBtn).height(25f).spaceRight(6f).right();
		trainHeader.add(resetAllBtn).height(25f).right();
		trainingCard.add(trainHeader).growX().minWidth(0f).row();
		addHairline(trainingCard);

		final Table speedRow = new Table();
		speedRow.setBackground(theme.row);
		speedRow.pad(5f, 6f, 5f, 6f);
		final Label speedLbl = truncate(MenuI18n.t("rt.ui.speed"), theme.normal);
		final MenuWidgets.SmoothSlider speedSlider = new MenuWidgets.SmoothSlider(
				theme,
				RandomTrainerConfig.SPEED_MIN, RandomTrainerConfig.SPEED_MAX, 1f,
				rtc.getTrainingSpeedPercent(), rtc.getTrainingSpeedPercent() + "%",
				52f,
				"RT_SPEED_MINUS", "RT_SPEED_PLUS",
				() -> {
					final int step = MenuWidgets.isShiftHeld() ? 5 : 1;
					rt.setTrainingSpeedPercent(rt.getConfig().getTrainingSpeedPercent() - step);
					controller.markDirty();
				},
				() -> {
					final int step = MenuWidgets.isShiftHeld() ? 5 : 1;
					rt.setTrainingSpeedPercent(rt.getConfig().getTrainingSpeedPercent() + step);
					controller.markDirty();
				},
				v -> {
					rt.setTrainingSpeedPercent(Math.round(v));
					controller.markDirty();
				},
				false, false, 1.0,
				() -> Integer.toString(rt.getConfig().getTrainingSpeedPercent()),
				this::onNumericEditStateChanged,
				"RT_INPUT_SPEED");
		speedSlider.setTrackName("RT_SPEED_TRACK");
		final TextButton speedResetBtn = button(MenuI18n.t("rt.ui.speedReset"), theme.quiet, () -> {
			rt.setTrainingSpeedPercent(RandomTrainerConfig.SPEED_DEFAULT);
			controller.markDirty();
		}, true);
		speedResetBtn.setName("RT_SPEED_RESET");
		if (compact) {
			speedRow.add(speedLbl).colspan(2).growX().minWidth(0f).left().padBottom(4f).row();
			speedRow.add(speedSlider).growX().minWidth(0f).padRight(6f);
			speedRow.add(speedResetBtn).height(btnH - 2f).right();
		} else {
			speedRow.add(speedLbl).width(84f).left().padRight(6f);
			speedRow.add(speedSlider).growX().minWidth(0f).padRight(6f);
			speedRow.add(speedResetBtn).height(btnH - 2f).right();
		}

		final Table judgeRow = new Table();
		judgeRow.setBackground(theme.row);
		judgeRow.pad(5f, 6f, 5f, 6f);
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
		judgeControls.add(judgeMinus).size(26f, btnH - 2f);
		judgeControls.add(judgeVal).width(compact ? 110f : 132f);
		judgeControls.add(judgePlus).size(26f, btnH - 2f).spaceRight(0f);
		judgeRow.add(judgeLbl).growX().minWidth(0f).left().padRight(6f);
		judgeRow.add(judgeControls).right();

		final Table manualIrRow = createRtPolicyToggleRow(rt,
				MenuI18n.t("rt.ui.manualIr"), "RT_MANUAL_IR", RandomTrainerMenuController.RowId.MANUAL_IR_POLICY,
				() -> rt.getConfig().getEffectiveManualIrPolicy() == RandomTrainerConfig.ManualIrPolicy.ALLOW_IR,
				checked -> { rt.toggleManualIrPolicy(); controller.markDirty(); },
				checked -> MenuI18n.t(checked
						? (!rt.previewProvenance().irUploadEligible() ? "rt.ui.ir.disabledThisPlay" : "rt.ui.ir.allowed")
						: "rt.ui.ir.blocked"),
				checked -> checked ? (!rt.previewProvenance().irUploadEligible() ? theme.hint : theme.teal) : theme.hint);

		final Table constrainedIrRow = createRtPolicyToggleRow(rt,
				MenuI18n.t("rt.ui.constrainedIr"), "RT_CONSTRAINED_IR", RandomTrainerMenuController.RowId.CONSTRAINED_IR_POLICY,
				() -> rt.getConfig().getEffectiveConstrainedIrPolicy() == RandomTrainerConfig.ManualIrPolicy.ALLOW_IR,
				checked -> { rt.toggleConstrainedIrPolicy(); controller.markDirty(); },
				checked -> MenuI18n.t(checked
						? (!rt.previewProvenance().irUploadEligible() ? "rt.ui.ir.disabledThisPlay" : "rt.ui.ir.allowed")
						: "rt.ui.ir.blocked"),
				checked -> checked ? (!rt.previewProvenance().irUploadEligible() ? theme.hint : theme.teal) : theme.hint);

		final Table constrainedTrainRow = createRtPolicyToggleRow(rt,
				MenuI18n.t("rt.ui.constrainedTraining"), "RT_CONSTRAINED_TRAINING", RandomTrainerMenuController.RowId.CONSTRAINED_AS_TRAINING,
				() -> rt.getConfig().isConstrainedTreatedAsTraining(),
				checked -> { rt.toggleConstrainedAsTraining(); controller.markDirty(); },
				checked -> MenuI18n.t(checked ? "rt.ui.policy.training" : "rt.ui.policy.ranked"),
				checked -> checked ? theme.error : theme.faint);

		if (wideSplit) {
			final Table leftCol = new Table();
			leftCol.top().left();
			leftCol.add(speedRow).growX().minWidth(0f).row();
			addHairline(leftCol);
			leftCol.add(judgeRow).growX().minWidth(0f).row();
			addHairline(leftCol);
			leftCol.add(constrainedTrainRow).growX().minWidth(0f).row();

			final Table rightCol = new Table();
			rightCol.top().left();
			rightCol.add(manualIrRow).growX().minWidth(0f).row();
			addHairline(rightCol);
			rightCol.add(constrainedIrRow).growX().minWidth(0f).row();

			final Table body2Col = new Table();
			body2Col.add(leftCol).uniformX().growX().top().minWidth(0f).spaceRight(14f);
			body2Col.add(rightCol).uniformX().growX().top().minWidth(0f);
			trainingCard.add(body2Col).growX().minWidth(0f).row();
		} else {
			trainingCard.add(speedRow).growX().minWidth(0f).row();
			addHairline(trainingCard);
			trainingCard.add(judgeRow).growX().minWidth(0f).row();
			addHairline(trainingCard);
			trainingCard.add(manualIrRow).growX().minWidth(0f).row();
			addHairline(trainingCard);
			trainingCard.add(constrainedIrRow).growX().minWidth(0f).row();
			addHairline(trainingCard);
			trainingCard.add(constrainedTrainRow).growX().minWidth(0f).row();
		}
		content.add(trainingCard).growX().row();

		// ---- Unified In-Place Updater for Random Trainer -----------------------------------
		inPlaceUpdaters.add(() -> {
			final RandomTrainerMenuController.RowId fId = focusedRandomTrainerRowId(rt);
			final RandomTrainerConfig curCfg = rt.getConfig();
			final RandomTrainerConfig.ArrangementMode curMode = rt.getArrangementMode(side);
			final boolean normOn = rt.isToolboxNormalActive(side);
			final boolean mirrOn = rt.isToolboxMirrorActive(side);
			final boolean randOn = rt.isToolboxRandomActive(side);
			final boolean grpOn = rt.isToolboxGroupActive(side);
			final boolean lckOn = rt.isToolboxLockRandomActive(side);

			if (dpSideBar != null) {
				dpSideBar.setSelected(rt.getActiveSide());
				dpSideBar.setOptionLabel(0, compactSideBarLabel(rt, 0));
				dpSideBar.setOptionLabel(1, compactSideBarLabel(rt, 1));
			}
			if (dp1pBtn != null && dp2pBtn != null) {
				dp1pBtn.setText(compactSideBarLabel(rt, 0));
				dp2pBtn.setText(compactSideBarLabel(rt, 1));
				dp1pBtn.setStyle(rt.getActiveSide() == 0 ? theme.primarySmall : theme.segmentedItem);
				dp2pBtn.setStyle(rt.getActiveSide() == 1 ? theme.primarySmall : theme.segmentedItem);
				final int otherSide = rt.getActiveSide() == 0 ? 1 : 0;
				final boolean otherRand = rt.isToolboxRandomActive(otherSide);
				final int[] otherLanes = rt.getEffectiveFixedLanes(otherSide);
				dpOtherCodeLbl.setText(otherRand
						? "RANDOM"
						: formatDisplayArrangementCode(rt, activeMode, otherSide, otherSide, curCfg.isIncludeScratch(), otherLanes));
				dpOtherCodeLbl.setStyle(otherRand ? theme.faint : theme.emphasis);
				dpOtherSummaryLbl.setText((otherSide == 0 ? "1P" : "2P") + " · " + rt.getSideSummary(otherSide));
			}
			if (fId == RandomTrainerMenuController.RowId.SIDE_SWITCH) {
				focusedScrollTarget = band1FocusContainer;
			}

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
			resetSideBtn.setStyle(fId == RandomTrainerMenuController.RowId.RESET_SIDE ? theme.focusAction : theme.quiet);
			resetTrainBtn.setStyle(fId == RandomTrainerMenuController.RowId.RESET_TRAINING ? theme.focusAction : theme.quiet);
			if (fId == RandomTrainerMenuController.RowId.PRESET_SHIFT_LEFT) focusedScrollTarget = shiftLeftBtn;
			else if (fId == RandomTrainerMenuController.RowId.PRESET_SHIFT_RIGHT) focusedScrollTarget = shiftRightBtn;
			else if (fId == RandomTrainerMenuController.RowId.PRESET_RANDOM) focusedScrollTarget = randomOnceBtn;
			else if (fId == RandomTrainerMenuController.RowId.PRESET_FROM_REPLAY) focusedScrollTarget = fromReplayBtn;
			else if (fId == RandomTrainerMenuController.RowId.RESET_SIDE) focusedScrollTarget = resetSideBtn;
			else if (fId == RandomTrainerMenuController.RowId.RESET_TRAINING
					|| fId == RandomTrainerMenuController.RowId.RESET_ALL) focusedScrollTarget = trainingCard;

			final boolean modeFoc = fId == RandomTrainerMenuController.RowId.ARRANGEMENT_MODE;
			manualModeBtn.setStyle(curMode == RandomTrainerConfig.ArrangementMode.MANUAL_FIXED ? theme.focusAction : theme.quiet);
			constrainedModeBtn.setStyle(curMode == RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM ? theme.focusAction : theme.quiet);
			modeWell.setBackground(modeFoc ? theme.selected : theme.subCardBg);
			if (modeFoc) focusedScrollTarget = modeWell;

			final boolean scFoc = fId == RandomTrainerMenuController.RowId.INCLUDE_SCRATCH;
			scratchWell.setBackground(scFoc ? theme.selected : theme.subCardBg);
			scratchLbl.setStyle(scFoc ? theme.emphasis : theme.normal);
			scratchSwitch.setChecked(curCfg.isIncludeScratch());
			if (scFoc) focusedScrollTarget = scratchWell;

			if (sameColorRow != null) {
				final boolean sameColFoc = fId == RandomTrainerMenuController.RowId.SAME_COLOR;
				sameColorRow.setBackground(sameColFoc ? theme.selected : theme.row);
				scLbl.setStyle(sameColFoc ? theme.emphasis : theme.normal);
				scSwitch.setChecked(curCfg.isSameColor(side));
				if (sameColFoc) focusedScrollTarget = sameColorRow;
			}
			if (maxOrigRow != null) {
				final boolean moFoc = fId == RandomTrainerMenuController.RowId.MAX_ORIGINAL_POSITIONS;
				maxOrigRow.setBackground(moFoc ? theme.selected : theme.row);
				moLbl.setStyle(moFoc ? theme.emphasis : theme.normal);
				moVal.setText(RandomTrainerMenuController.formatMaxOriginalPositions(curCfg.getMaxOriginalPositions()));
				moVal.setStyle(moFoc && controller.isAdjustMode() ? theme.accent : theme.normal);
				if (moFoc) focusedScrollTarget = maxOrigRow;
			}
			if (previewLbl != null) {
				final int[] effLocks = rt.getEffectiveLockedPositions(side);
				int lockedCount = 0;
				for (int v : effLocks) {
					if (v >= 0) lockedCount++;
				}
				if (lockDeck != null) {
					lockDeck.refreshLocked(effLocks, idx -> rt.getLaneLabel(side, idx));
				}
				final boolean clFoc = fId == RandomTrainerMenuController.RowId.CLEAR_LOCKS;
				previewHolder.setBackground(clFoc ? theme.selected : theme.subCardBg);
				if (clFoc) focusedScrollTarget = previewHolder;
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
			}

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
	}

	private TextButton makeToolboxModeButton(String text, String actorName, float padX, Runnable action) {
		final TextButton btn = new TextButton(text, theme.tbModeIdle);
		btn.setName(actorName);
		btn.pad(0f, padX, 0f, padX);
		btn.addListener(new ChangeListener() {
			@Override
			public void changed(ChangeEvent event, Actor actor) {
				if (!btn.isDisabled()) action.run();
			}
		});
		return btn;
	}

	private TextButton makeDpSideHeaderButton(String text, String actorName, boolean active, Runnable action) {
		final TextButton btn = new TextButton(text, active ? theme.primarySmall : theme.segmentedItem);
		btn.setName(actorName);
		btn.getLabel().setEllipsis(true);
		btn.getLabelCell().minWidth(0f);
		btn.pad(0f, 10f, 0f, 10f);
		btn.setClip(true);
		btn.addListener(new ChangeListener() {
			@Override
			public void changed(ChangeEvent event, Actor actor) {
				if (!btn.isDisabled()) action.run();
			}
		});
		return btn;
	}

	private Table buildRecentPatternsGrid(
			RandomTrainerMenuController rt, int side, int laneCount,
			List<int[]> recent, int perRow, float h) {
		if (recent == null || recent.isEmpty()) {
			return null;
		}
		final Table grid = new Table();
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
			final boolean endOfRow = ((i + 1) % perRow == 0) || (i + 1 == recent.size());
			grid.add(recBtn).uniformX().fillX().minWidth(0f).height(h)
					.spaceRight(endOfRow ? 0f : 5f)
					.padBottom(i + perRow < recent.size() ? 4f : 0f);
			if (endOfRow) {
				grid.row();
			}
		}
		return grid;
	}

	private Table createRtPolicyToggleRow(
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
		row.pad(5f, 6f, 5f, 6f);
		final Label label = truncate(labelText, theme.normal);
		final Label pillLbl = truncate("", theme.faint);
		final Table pill = new Table();
		pill.setBackground(theme.capsuleBg);
		pill.pad(1f, 7f, 1f, 7f);
		pill.add(pillLbl);
		pill.setTouchable(Touchable.disabled);
		final MenuWidgets.ToggleSwitch sw = new MenuWidgets.ToggleSwitch(
				theme, checkedSupplier.getAsBoolean(), onToggle);
		sw.setName(switchName);
		row.add(label).growX().minWidth(0f).left().padRight(6f);
		row.add(pill).padRight(8f).right();
		row.add(sw).right();

		inPlaceUpdaters.add(() -> {
			final boolean checked = checkedSupplier.getAsBoolean();
			final boolean foc = focusedRandomTrainerRowId(rt) == rowId;
			row.setBackground(foc ? theme.selected : theme.row);
			label.setStyle(foc ? theme.emphasis : theme.normal);
			pillLbl.setText(pillTextFn.apply(checked));
			final Label.LabelStyle st = pillStyleFn.apply(checked);
			pillLbl.setStyle(st);
			pill.setBackground(st == theme.error ? theme.capsuleDanger
					: (st == theme.teal ? theme.capsuleOk : (st == theme.hint ? theme.capsuleWarn : theme.capsuleBg)));
			sw.setChecked(checked);
			if (foc) focusedScrollTarget = row;
		});
		return row;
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

	// ---- View.SYSTEM_SETTINGS (Stitch Cards, 4-Way Language, 2-Col Audio/Perf, KPI Cards) ------

	private void buildSystemSettingsBody(Table content, float contentW, boolean compact, boolean wideSplit) {
		final SystemSettingsController sys = controller.getSystemSettingsController();
		if (sys == null) {
			content.add(new Label(MenuI18n.t("sys.ui.notReady"), theme.faint)).row();
			return;
		}
		// In compact (< 760px) render tab bar inside body; in wide it lives in the Header!
		if (compact) {
			final List<MenuWidgets.SegmentedBar.Option<SystemSettingsController.Tab>> tabOpts = new ArrayList<>();
			for (SystemSettingsController.Tab t : SystemSettingsController.Tab.values()) {
				tabOpts.add(new MenuWidgets.SegmentedBar.Option<>(t, t.label(), "SYSTEM_TAB_" + t.name()));
			}
			final MenuWidgets.SegmentedBar<SystemSettingsController.Tab> tabBar = new MenuWidgets.SegmentedBar<>(
					theme, tabOpts, sys.getActiveTab(), 27f,
					tab -> controller.selectSystemSettingsTab(tab), true);
			content.add(tabBar).row();
			inPlaceUpdaters.add(() -> tabBar.setSelected(sys.getActiveTab()));
		}

		final SystemSettingsController.Tab activeTab = sys.getActiveTab();
		final List<SystemSettingsController.SettingRow> rows = sys.getActiveRows();

		switch (activeTab) {
			case DISPLAY -> buildSystemDisplayTab(content, sys, rows, compact, wideSplit);
			case AUDIO -> buildSystemAudioTab(content, sys, rows, compact, wideSplit);
			case INPUT -> buildSystemInputTab(content, sys, rows, compact, wideSplit);
			case PERFORMANCE -> buildSystemPerformanceTab(content, sys, rows, compact, wideSplit);
		}
	}

	private void buildSystemDisplayTab(
			Table content, SystemSettingsController sys,
			List<SystemSettingsController.SettingRow> rows, boolean compact, boolean wideSplit) {
		final Table card = new Table();
		card.setBackground(theme.cardBg);
		card.pad(compact ? 7f : 10f, compact ? 9f : 14f, compact ? 7f : 10f, compact ? 9f : 14f);

		buildMenuLanguageRow(card, compact);
		for (int i = 0; i < rows.size(); i++) {
			addHairline(card);
			buildSystemSettingRow(card, sys, i, i + 1, rows.get(i), compact, false);
		}
		content.add(card).growX().row();

		// 3 KPI summary cards below Display card in wide mode
		if (!compact) {
			final Table kpiGrid = new Table();
			final Label resKpi = addStandaloneKpiCard(kpiGrid, "RESOLUTION", true);
			final Label fpsKpi = addStandaloneKpiCard(kpiGrid, "MAX FPS", true);
			final Label pendKpi = addStandaloneKpiCard(kpiGrid, "RESTART STATUS", false);
			content.add(kpiGrid).growX().row();

			inPlaceUpdaters.add(() -> {
				final Config cfg = main.getConfig();
				if (cfg != null) {
					resKpi.setText(cfg.getResolution() != null
							? (cfg.getResolution().width + "x" + cfg.getResolution().height + " · " + cfg.getDisplaymode().name())
							: "-");
					fpsKpi.setText(cfg.getMaxFramePerSecond() <= 0
							? MenuI18n.t("ui.root.fpsUnlimited")
							: cfg.getMaxFramePerSecond() + " FPS · VSync " + MenuI18n.t(cfg.isVsync() ? "common.on" : "common.off"));
				}
				final boolean pending = sys.hasPendingRestartSettings();
				pendKpi.setText(pending
						? stripLeadingBullet(MenuI18n.tf("ui.alert.pendingSysCount", sys.getPendingRestartSummary().size(),
								String.join(", ", sys.getPendingRestartSummary())))
						: stripLeadingBullet(MenuI18n.t("ui.root.sysSynced")));
				pendKpi.setStyle(pending ? theme.hint : theme.teal);
			});
		}
	}

	private Label addStandaloneKpiCard(Table parent, String kickerText, boolean spaceRight) {
		final Table card = new Table();
		card.setBackground(theme.cardBg);
		card.pad(10f, 12f, 10f, 12f);
		card.left();
		card.add(truncate(kickerText, theme.faint)).growX().minWidth(0f).left().row();
		final Label val = truncate("-", theme.emphasis);
		val.setAlignment(Align.left);
		card.add(val).growX().minWidth(0f).left().padTop(3f).row();
		parent.add(card).uniformX().growX().minWidth(0f).spaceRight(spaceRight ? 10f : 0f);
		return val;
	}

	private void buildSystemAudioTab(
			Table content, SystemSettingsController sys,
			List<SystemSettingsController.SettingRow> rows, boolean compact, boolean wideSplit) {
		if (rows.isEmpty()) {
			content.add(new Label(MenuI18n.t("sys.ui.empty"), theme.faint)).padTop(8f).row();
			return;
		}
		if (!wideSplit) {
			final Table card = new Table();
			card.setBackground(theme.cardBg);
			card.pad(compact ? 7f : 10f, compact ? 9f : 14f, compact ? 7f : 10f, compact ? 9f : 14f);
			for (int i = 0; i < rows.size(); i++) {
				if (i > 0) addHairline(card);
				buildSystemSettingRow(card, sys, i, i, rows.get(i), compact, false);
			}
			content.add(card).growX().row();
			return;
		}

		final Table leftCard = new Table();
		leftCard.setBackground(theme.cardBg);
		leftCard.pad(10f, 12f, 10f, 12f);
		leftCard.top().left();
		addCardHeader(leftCard, "VOLUME & SOURCES", null);

		final Table rightCard = new Table();
		rightCard.setBackground(theme.cardBg);
		rightCard.pad(10f, 12f, 10f, 12f);
		rightCard.top().left();
		addCardHeader(rightCard, "DRIVER & BUFFER", null);

		int leftCount = 0;
		int rightCount = 0;
		for (int i = 0; i < rows.size(); i++) {
			final SystemSettingsController.SettingRow r = rows.get(i);
			final boolean isLeft = isVolumeSetting(r.id())
					|| r.id() == SystemSettingsController.SettingId.AUDIO_SIMULTANEOUS_SOURCES;
			if (isLeft) {
				if (leftCount++ > 0) addHairline(leftCard);
				buildSystemSettingRow(leftCard, sys, i, i, r, false, true);
			} else {
				if (rightCount++ > 0) addHairline(rightCard);
				buildSystemSettingRow(rightCard, sys, i, i, r, false, true);
			}
		}

		final Table pair = new Table();
		pair.add(leftCard).uniformX().growX().top().fill().minWidth(0f).spaceRight(10f);
		pair.add(rightCard).uniformX().growX().top().fill().minWidth(0f);
		content.add(pair).growX().row();
	}

	private void buildSystemInputTab(
			Table content, SystemSettingsController sys,
			List<SystemSettingsController.SettingRow> rows, boolean compact, boolean wideSplit) {
		if (rows.isEmpty()) {
			content.add(new Label(MenuI18n.t("sys.ui.empty"), theme.faint)).padTop(8f).row();
			return;
		}
		final Table mainCard = new Table();
		mainCard.setBackground(theme.cardBg);
		mainCard.pad(compact ? 7f : 8f, compact ? 9f : 12f, compact ? 7f : 8f, compact ? 9f : 12f);

		final List<Integer> diagIndices = new ArrayList<>(4);
		int mainCount = 0;
		for (int i = 0; i < rows.size(); i++) {
			final SystemSettingsController.SettingRow r = rows.get(i);
			if (r.kind() == SystemSettingsController.RowKind.INFO) {
				diagIndices.add(i);
			} else {
				if (mainCount++ > 0) addHairline(mainCard);
				buildSystemSettingRow(mainCard, sys, i, i, r, compact, false, !compact);
			}
		}
		content.add(mainCard).growX().row();

		if (!diagIndices.isEmpty()) {
			final Table diagCard = new Table();
			diagCard.setBackground(theme.cardBg);
			diagCard.pad(compact ? 7f : 8f, compact ? 9f : 12f, compact ? 7f : 8f, compact ? 9f : 12f);
			addCardHeader(diagCard, "DIAGNOSTICS", null);

			final Table grid = new Table();
			final int cols = wideSplit ? 4 : 2;
			for (int k = 0; k < diagIndices.size(); k++) {
				final int rowIdx = diagIndices.get(k);
				final SystemSettingsController.SettingRow initial = rows.get(rowIdx);
				final Table well = new Table();
				well.setBackground(theme.subCardBg);
				well.pad(7f, 9f, 7f, 9f);
				well.left();
				final Label keyLbl = truncate(initial.label(), theme.faint);
				final Label valLbl = truncate(initial.formattedValue(), theme.normal);
				well.add(keyLbl).growX().minWidth(0f).left().row();
				well.add(valLbl).growX().minWidth(0f).left().padTop(3f).row();

				final boolean endOfRow = ((k + 1) % cols == 0) || (k + 1 == diagIndices.size());
				grid.add(well).uniformX().growX().fillY().minWidth(0f)
						.spaceRight(endOfRow ? 0f : 8f)
						.padBottom(k + cols < diagIndices.size() ? 8f : 0f);
				if (endOfRow) grid.row();

				inPlaceUpdaters.add(() -> {
					final List<SystemSettingsController.SettingRow> curRows = sys.getActiveRows();
					if (rowIdx >= curRows.size()) return;
					final SystemSettingsController.SettingRow cur = curRows.get(rowIdx);
					final boolean foc = controller.getFocusedIndex() == rowIdx;
					well.setBackground(foc ? theme.selected : theme.subCardBg);
					valLbl.setText(cur.formattedValue());
					if (foc) focusedScrollTarget = well;
				});
			}
			diagCard.add(grid).growX().minWidth(0f).row();
			content.add(diagCard).growX().row();
		}
	}

	private void buildSystemPerformanceTab(
			Table content, SystemSettingsController sys,
			List<SystemSettingsController.SettingRow> rows, boolean compact, boolean wideSplit) {
		if (rows.isEmpty()) {
			content.add(new Label(MenuI18n.t("sys.ui.empty"), theme.faint)).padTop(8f).row();
			return;
		}
		if (!wideSplit) {
			final Table card = new Table();
			card.setBackground(theme.cardBg);
			card.pad(compact ? 7f : 10f, compact ? 9f : 14f, compact ? 7f : 10f, compact ? 9f : 14f);
			for (int i = 0; i < rows.size(); i++) {
				if (i > 0) addHairline(card);
				buildSystemSettingRow(card, sys, i, i, rows.get(i), compact, false);
			}
			content.add(card).growX().row();
			return;
		}

		final Table leftCard = new Table();
		leftCard.setBackground(theme.cardBg);
		leftCard.pad(10f, 12f, 10f, 12f);
		leftCard.top().left();
		addCardHeader(leftCard, "HUD & BGA", null);

		final Table rightCard = new Table();
		rightCard.setBackground(theme.cardBg);
		rightCard.pad(10f, 12f, 10f, 12f);
		rightCard.top().left();
		addCardHeader(rightCard, "RENDERING & ENGINE", null);

		final int mid = Math.min(4, rows.size());
		for (int i = 0; i < mid; i++) {
			if (i > 0) addHairline(leftCard);
			buildSystemSettingRow(leftCard, sys, i, i, rows.get(i), false, true);
		}
		for (int i = mid; i < rows.size(); i++) {
			if (i > mid) addHairline(rightCard);
			buildSystemSettingRow(rightCard, sys, i, i, rows.get(i), false, true);
		}

		final Table pair = new Table();
		pair.add(leftCard).uniformX().growX().top().fill().minWidth(0f).spaceRight(10f);
		pair.add(rightCard).uniformX().growX().top().fill().minWidth(0f);
		content.add(pair).growX().row();
	}

	private void buildMenuLanguageRow(Table card, boolean compact) {
		final float h = compact ? 26f : 27f;
		final Table item = new Table();
		item.setBackground(theme.row);
		item.pad(6f, 6f, 6f, 6f);

		final Label nameLbl = truncate(MenuI18n.t("sys.menuLanguage"), theme.normal);
		final Label autoTagLbl = new Label("", theme.accent);
		final Label hintLbl = truncate(MenuI18n.t("sys.menuLanguageHint"), theme.faint);

		// 4-way UI Language SegmentedBar: AUTO | ZH | JA | EN (non-skewed inside card, ZERO CJK literals!)
		final MenuWidgets.SegmentedBar<String> langBar = new MenuWidgets.SegmentedBar<>(
				theme,
				List.of(
						new MenuWidgets.SegmentedBar.Option<>("AUTO", "AUTO", "MENU_LANG_AUTO"),
						new MenuWidgets.SegmentedBar.Option<>("ZH", MenuI18n.t("menu.lang.pref.zh"), "MENU_LANG_ZH"),
						new MenuWidgets.SegmentedBar.Option<>("JA", MenuI18n.t("menu.lang.pref.ja"), "MENU_LANG_JA"),
						new MenuWidgets.SegmentedBar.Option<>("EN", MenuI18n.t("menu.lang.pref.en"), "MENU_LANG_EN")),
				controller.getMenuLanguage(),
				h - 2f,
				pref -> controller.setMenuLanguage(pref),
				false);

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
			info.add(hintLbl).growX().minWidth(0f).left().padTop(2f);
			item.add(info).growX().minWidth(0f);
			item.add(langBar).width(304f).right().padLeft(10f);
		}
		card.add(item).growX().minWidth(0f).row();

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
			Table card,
			SystemSettingsController sys,
			int idx,
			int focusIdx,
			SystemSettingsController.SettingRow initial,
			boolean compact,
			boolean twoColCard) {
		buildSystemSettingRow(card, sys, idx, focusIdx, initial, compact, twoColCard, false);
	}

	private void buildSystemSettingRow(
			Table card,
			SystemSettingsController sys,
			int idx,
			int focusIdx,
			SystemSettingsController.SettingRow initial,
			boolean compact,
			boolean twoColCard,
			boolean singleLineWide) {
		final Table item = new Table();
		item.setBackground(theme.row);
		if (singleLineWide) {
			item.pad(4f, 10f, 4f, 10f);
		} else if (twoColCard) {
			item.pad(5f, 10f, 5f, 10f);
		} else {
			item.pad(6f, 6f, 6f, 6f);
		}

		final Label nameLbl = truncate(initial.label(), theme.normal);
		final Label timingLbl = new Label(initial.timing().label(), timingStyle(initial.timing()));
		final Table timingTag = new Table();
		timingTag.setBackground(timingTagBg(initial.timing()));
		timingTag.pad(1f, 6f, 1f, 6f);
		timingTag.add(timingLbl);
		timingTag.setTouchable(Touchable.disabled);

		final Table pendingBadge = theme.badge(MenuI18n.t("sys.ui.pendingBadge"), theme.hint, theme.tagRestart);
		final float pendingBadgeW = pendingBadge.getPrefWidth();
		final Cell<Table> pendingCell;
		final boolean twoColWide = twoColCard && !compact;
		final Label hintLbl;
		if (twoColWide) {
			hintLbl = new Label("", theme.faint);
			hintLbl.setWrap(true);
			hintLbl.setAlignment(Align.left);
		} else {
			hintLbl = truncate("", theme.faint);
		}

		final Table ctrlHolder = new Table();
		final java.util.function.Consumer<SystemSettingsController.SettingRow> ctrlUpdater =
				createSystemRowControl(ctrlHolder, sys, initial, focusIdx, compact, twoColCard);

		final boolean sliderRow = isVolumeSetting(initial.id());
		if (twoColWide) {
			final Table titleRow = new Table();
			titleRow.left();
			titleRow.add(nameLbl).minWidth(0f).left().spaceRight(6f);
			titleRow.add(timingTag).left();
			pendingCell = titleRow.add(pendingBadge).width(initial.pendingRestart() ? pendingBadgeW : 0f)
					.padLeft(initial.pendingRestart() ? 5f : 0f).left();
			if (sliderRow) {
				item.add(titleRow).growX().minWidth(0f).left().row();
				item.add(ctrlHolder).growX().minWidth(0f).padTop(4f).row();
				item.add(hintLbl).growX().minWidth(0f).left().padTop(2f).row();
			} else {
				item.add(titleRow).growX().minWidth(0f).left().padRight(8f);
				item.add(ctrlHolder).right().row();
				item.add(hintLbl).colspan(2).growX().minWidth(0f).left().padTop(3f).row();
			}
		} else {
			final Table metaLine = new Table();
			metaLine.left();
			metaLine.add(timingTag).left();
			pendingCell = metaLine.add(pendingBadge).width(initial.pendingRestart() ? pendingBadgeW : 0f)
					.padLeft(initial.pendingRestart() ? 5f : 0f);
			metaLine.add(hintLbl).growX().minWidth(0f).left().padLeft(6f);
			if (compact) {
				if (sliderRow) {
					item.add(nameLbl).growX().minWidth(0f).left().row();
					item.add(ctrlHolder).growX().minWidth(0f).padTop(4f).row();
					item.add(metaLine).growX().minWidth(0f).left().padTop(3f).row();
				} else {
					item.add(nameLbl).growX().minWidth(0f).left();
					item.add(ctrlHolder).right().padLeft(6f).row();
					item.add(metaLine).colspan(2).growX().minWidth(0f).left().padTop(3f).row();
				}
			} else if (singleLineWide && !sliderRow) {
				item.add(nameLbl).left().spaceRight(8f);
				item.add(metaLine).growX().minWidth(0f).left().padRight(8f);
				item.add(ctrlHolder).right();
			} else {
				final Table info = new Table();
				info.left();
				info.add(nameLbl).growX().minWidth(0f).left().row();
				info.add(metaLine).growX().minWidth(0f).left().padTop(3f);
				item.add(info).growX().minWidth(0f);
				item.add(ctrlHolder).right().padLeft(8f);
			}
		}
		card.add(item).growX().minWidth(0f).row();

		inPlaceUpdaters.add(() -> {
			final List<SystemSettingsController.SettingRow> curRows = sys.getActiveRows();
			if (idx >= curRows.size()) return;
			final SystemSettingsController.SettingRow cur = curRows.get(idx);
			final boolean foc = controller.getFocusedIndex() == focusIdx;
			item.setBackground(foc ? theme.selected : theme.row);
			nameLbl.setStyle(foc ? theme.emphasis : theme.normal);
			timingLbl.setText(cur.timing().label());
			timingLbl.setStyle(timingStyle(cur.timing()));
			timingTag.setBackground(timingTagBg(cur.timing()));
			final boolean showPending = cur.pendingRestart();
			if (pendingBadge.isVisible() != showPending) {
				pendingBadge.setVisible(showPending);
				pendingCell.width(showPending ? pendingBadgeW : 0f).padLeft(showPending ? 5f : 0f);
				pendingBadge.invalidateHierarchy();
			}
			hintLbl.setText(cur.hint() != null && !cur.hint().isBlank() ? cur.hint() : "");
			ctrlUpdater.accept(cur);
			if (foc) focusedScrollTarget = item;
		});
	}

	private java.util.function.Consumer<SystemSettingsController.SettingRow> createSystemRowControl(
			Table holder, SystemSettingsController sys,
			SystemSettingsController.SettingRow initial, int idx, boolean compact, boolean twoColCard) {
		final float h = compact ? 26f : 27f;
		final SystemSettingsController.SettingId id = initial.id();

		if (isVolumeSetting(id)) {
			final float initVol = readVolumeValue(id);
			final MenuWidgets.SmoothSlider slider = new MenuWidgets.SmoothSlider(
					theme, 0f, 1f, 0.01f,
					initVol, initial.formattedValue(),
					54f,
					"SYS_MINUS_" + id.name(),
					"SYS_PLUS_" + id.name(),
					() -> {
						final float delta = MenuWidgets.isShiftHeld() ? 0.05f : 0.01f;
						applyVolumeValue(sys, id, Math.round((readVolumeValue(id) - delta) * 100f) / 100f);
						controller.markDirty();
					},
					() -> {
						final float delta = MenuWidgets.isShiftHeld() ? 0.05f : 0.01f;
						applyVolumeValue(sys, id, Math.round((readVolumeValue(id) + delta) * 100f) / 100f);
						controller.markDirty();
					},
					v -> {
						applyVolumeValue(sys, id, Math.round(v * 100f) / 100f);
						controller.markDirty();
					},
					true, false, 100.0,
					() -> formatRawDecimal(readVolumeValue(id) * 100.0),
					this::onNumericEditStateChanged,
					"SYS_INPUT_" + id.name());
			slider.setTrackName("SYS_SLIDER_" + id.name());
			if (compact || twoColCard) {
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
				holder.add(minus).size(26f, h).spaceRight(4f);
				holder.add(val).width(compact ? 114f : (twoColCard ? 136f : 164f));
				holder.add(plus).size(26f, h).padLeft(4f);
				return row -> {
					minus.setDisabled(!row.enabled());
					plus.setDisabled(!row.enabled());
					val.setText(row.formattedValue());
					val.setStyle(!row.enabled() ? theme.faint
							: (controller.getFocusedIndex() == idx && controller.isAdjustMode() ? theme.accent : theme.normal));
				};
			}
			case STEPPER -> {
				final boolean fine = !compact && !twoColCard && hasFineStep(id);
				final boolean scrollDur = id == SystemSettingsController.SettingId.SCROLL_DURATION_LOW
						|| id == SystemSettingsController.SettingId.SCROLL_DURATION_HIGH;
				final TextButton coarseMinus = fine ? button("<<", theme.miniIconBtn, () -> {
					sys.step(id, -1);
					controller.markDirty();
				}, true) : null;
				final TextButton minus = button("-", theme.miniIconBtn, () -> {
					if (scrollDur) {
						final int delta = MenuWidgets.isShiftHeld() ? 10 : 1;
						applySystemStepperValue(sys, id, readSystemStepperValue(id) - delta);
					} else if (fine) {
						sys.stepFine(id, -1);
					} else {
						sys.step(id, -1);
					}
					controller.markDirty();
				}, true);
				final TextButton plus = button("+", theme.miniIconBtn, () -> {
					if (scrollDur) {
						final int delta = MenuWidgets.isShiftHeld() ? 10 : 1;
						applySystemStepperValue(sys, id, readSystemStepperValue(id) + delta);
					} else if (fine) {
						sys.stepFine(id, 1);
					} else {
						sys.step(id, 1);
					}
					controller.markDirty();
				}, true);
				final TextButton coarsePlus = fine ? button(">>", theme.miniIconBtn, () -> {
					sys.step(id, 1);
					controller.markDirty();
				}, true) : null;
				final int[] bounds = systemStepperBounds(id);
				if (bounds != null) {
					final MenuWidgets.NumericInput numInput = new MenuWidgets.NumericInput(
							theme, bounds[0], bounds[1],
							false, false, 1.0,
							initial.formattedValue(),
							() -> Integer.toString(readSystemStepperValue(id)),
							committed -> {
								applySystemStepperValue(sys, id, (int) Math.round(committed));
								controller.markDirty();
							},
							this::onNumericEditStateChanged);
					numInput.setAlignment(Align.center);
					numInput.setName("SYS_INPUT_" + id.name());
					if (fine) {
						holder.add(coarseMinus).size(28f, h).spaceRight(3f);
						holder.add(minus).size(25f, h).spaceRight(4f);
						holder.add(numInput).width(92f).height(h);
						holder.add(plus).size(25f, h).padLeft(4f).spaceRight(3f);
						holder.add(coarsePlus).size(28f, h);
					} else {
						holder.add(minus).size(26f, h).spaceRight(4f);
						holder.add(numInput).width(compact ? 90f : (twoColCard ? 74f : 104f)).height(h);
						holder.add(plus).size(26f, h).padLeft(4f);
					}
					return row -> {
						if (coarseMinus != null) coarseMinus.setDisabled(!row.enabled());
						minus.setDisabled(!row.enabled());
						plus.setDisabled(!row.enabled());
						if (coarsePlus != null) coarsePlus.setDisabled(!row.enabled());
						numInput.updateDisplay(row.formattedValue(), !row.enabled(),
								!row.enabled() ? theme.faint
										: (controller.getFocusedIndex() == idx && controller.isAdjustMode() ? theme.accent : theme.normal));
					};
				}
				final Label val = truncate(initial.formattedValue(), theme.normal);
				val.setAlignment(Align.center);
				if (fine) {
					holder.add(coarseMinus).size(28f, h).spaceRight(3f);
					holder.add(minus).size(25f, h).spaceRight(4f);
					holder.add(val).width(92f);
					holder.add(plus).size(25f, h).padLeft(4f).spaceRight(3f);
					holder.add(coarsePlus).size(28f, h);
				} else {
					holder.add(minus).size(26f, h).spaceRight(4f);
					holder.add(val).width(compact ? 90f : (twoColCard ? 72f : 104f));
					holder.add(plus).size(26f, h).padLeft(4f);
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
				holder.add(actionBtn).minWidth(compact ? 98f : 124f).height(h);
				return row -> {
					actionBtn.setText(row.formattedValue());
					actionBtn.setDisabled(!row.enabled());
					actionBtn.setStyle(row.enabled() ? theme.primary : theme.quiet);
				};
			}
			case INFO -> {
				final Label val = truncate(initial.formattedValue(), theme.secondary);
				val.setAlignment(Align.right);
				holder.add(val).width(compact ? 132f : 210f).right();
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
		final String onZh = MenuI18n.t(MenuI18n.UiLanguage.ZH, "common.on");
		return matchesOnToken(formatted, onEn) || matchesOnToken(formatted, onJa) || matchesOnToken(formatted, onZh);
	}

	private static boolean matchesOnToken(String formatted, String token) {
		return formatted.equals(token)
				|| formatted.startsWith(token + " ")
				|| formatted.startsWith(token + "(");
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

	private static int[] systemStepperBounds(SystemSettingsController.SettingId id) {
		return switch (id) {
			case MAX_FPS -> new int[] { Config.MAX_FPS_MIN, Config.MAX_FPS_MAX };
			case ANALOG_TICKS_PER_SCROLL -> new int[] { 1, 1000 };
			case SCROLL_DURATION_LOW -> new int[] { 2, 1000 };
			case SCROLL_DURATION_HIGH -> new int[] { 1, 1000 };
			case BGA_FRAMESKIP -> new int[] { 0, 10 };
			default -> null;
		};
	}

	private int readSystemStepperValue(SystemSettingsController.SettingId id) {
		final Config cfg = main.getConfig();
		if (cfg == null) {
			return 0;
		}
		final PendingSystemConfig pending = main.getPendingSystemConfig();
		return switch (id) {
			case MAX_FPS -> cfg.getMaxFramePerSecond();
			case ANALOG_TICKS_PER_SCROLL -> pending != null
					? pending.effectiveAnalogTicksPerScroll(cfg) : cfg.getAnalogTicksPerScroll();
			case SCROLL_DURATION_LOW -> pending != null
					? pending.effectiveScrollDurationLow(cfg) : cfg.getScrollDurationLow();
			case SCROLL_DURATION_HIGH -> pending != null
					? pending.effectiveScrollDurationHigh(cfg) : cfg.getScrollDurationHigh();
			case BGA_FRAMESKIP -> cfg.getFrameskip();
			default -> 0;
		};
	}

	private static void applySystemStepperValue(
			SystemSettingsController sys, SystemSettingsController.SettingId id, int value) {
		switch (id) {
			case MAX_FPS -> sys.setMaxFps(value);
			case ANALOG_TICKS_PER_SCROLL -> sys.setAnalogTicksPerScroll(value);
			case SCROLL_DURATION_LOW -> sys.setScrollDurationLow(value);
			case SCROLL_DURATION_HIGH -> sys.setScrollDurationHigh(value);
			case BGA_FRAMESKIP -> sys.setFrameskip(value);
			default -> {}
		}
	}

	private static String formatRawDecimal(double value) {
		final String s = String.format(Locale.ROOT, "%.2f", value);
		int end = s.length();
		while (end > 1 && s.charAt(end - 1) == '0') {
			end--;
		}
		if (end > 1 && s.charAt(end - 1) == '.') {
			end--;
		}
		return s.substring(0, end);
	}

	private Label.LabelStyle timingStyle(SystemSettingsController.Timing timing) {
		if (timing == null) return theme.faint;
		return switch (timing) {
			case IMMEDIATE -> theme.teal;
			case NEXT_VOICE, NEXT_SONG, NEXT_SCREEN -> theme.accent;
			case RESTART_REQUIRED -> theme.hint;
			case READ_ONLY -> theme.faint;
		};
	}

	private Drawable timingTagBg(SystemSettingsController.Timing timing) {
		if (timing == null) return theme.tagNeutral;
		return switch (timing) {
			case IMMEDIATE -> theme.tagLive;
			case NEXT_VOICE, NEXT_SONG, NEXT_SCREEN -> theme.tagNext;
			case RESTART_REQUIRED -> theme.tagRestart;
			case READ_ONLY -> theme.tagNeutral;
		};
	}

	private static boolean hasFineStep(SystemSettingsController.SettingId id) {
		return id == SystemSettingsController.SettingId.MAX_FPS
				|| id == SystemSettingsController.SettingId.SCROLL_DURATION_LOW
				|| id == SystemSettingsController.SettingId.SCROLL_DURATION_HIGH;
	}

	// ---- View.PRESETS (3-Column Wide Slot Cards) -----------------------------------------------

	private void buildPresetsBody(Table content, float contentW, boolean compact, boolean wideSplit) {
		final Table targetRow = new Table();
		targetRow.setBackground(theme.cardBg);
		targetRow.pad(8f, 12f, 8f, 12f);
		targetRow.add(new Label(MenuI18n.t("ui.preset.target"), theme.secondary)).spaceRight(8f);
		final TextButton targetBtn = button("", theme.focusAction, () -> controller.cyclePresetApplyTarget(1), true);
		targetRow.add(targetBtn).height(28f);
		targetRow.add().expandX();
		content.add(targetRow).row();

		inPlaceUpdaters.add(() -> targetBtn.setText(InGameMenuController.tierLabel(controller.getPresetApplyTarget())));

		final List<InGameMenuController.PresetRow> initial = controller.getPresetRows();
		final Table grid = new Table();
		for (int i = 0; i < initial.size(); i++) {
			final int idx = i;
			final var r = initial.get(i);
			final Table card = new Table();
			card.setBackground(theme.cardBg);
			card.pad(compact ? 10f : 12f);
			card.top().left();

			final Table topHead = new Table();
			topHead.left();
			topHead.add(theme.badge("SLOT 0" + (r.slot() + 1), theme.kicker, theme.tagKicker)).left();
			topHead.add().expandX();
			final Table statusPill = new Table();
			statusPill.setBackground(theme.capsuleBg);
			statusPill.pad(1f, 7f, 1f, 7f);
			statusPill.setTouchable(Touchable.disabled);
			final Label statusLbl = new Label("", theme.faint);
			statusPill.add(statusLbl);
			topHead.add(statusPill).right();
			card.add(topHead).growX().minWidth(0f).padBottom(8f).row();

			final Label nameLbl = truncate(r.name(), theme.emphasis);
			card.add(nameLbl).growX().minWidth(0f).left().padBottom(6f).row();

			final Table summaryWell = new Table();
			summaryWell.setBackground(theme.subCardBg);
			summaryWell.pad(8f);
			summaryWell.left();
			final Label sumLbl = new Label(r.empty() ? MenuI18n.t("ui.preset.empty") : r.summary(), theme.faint);
			sumLbl.setWrap(true);
			sumLbl.setAlignment(Align.left);
			summaryWell.add(sumLbl).growX().minWidth(0f).left();
			card.add(summaryWell).grow().minWidth(0f).minHeight(wideSplit ? 74f : 40f).padBottom(10f).row();

			final Table actions = new Table();
			final TextButton saveBtn = button(MenuI18n.t("ui.preset.save"), theme.quiet, () -> controller.savePreset(r.slot()), true);
			final TextButton applyBtn = button(MenuI18n.t("ui.preset.apply"), theme.primary,
					() -> controller.applyPreset(r.slot(), controller.getPresetApplyTarget()), true);
			final TextButton clearBtn = button(MenuI18n.t("ui.preset.clear"), theme.danger, () -> controller.clearPreset(r.slot()), true);
			saveBtn.getLabel().setEllipsis(true);
			applyBtn.getLabel().setEllipsis(true);
			clearBtn.getLabel().setEllipsis(true);
			actions.add(saveBtn).uniformX().growX().minWidth(0f).height(28f).spaceRight(5f);
			actions.add(applyBtn).uniformX().growX().minWidth(0f).height(28f).spaceRight(5f);
			actions.add(clearBtn).uniformX().growX().minWidth(0f).height(28f);
			card.add(actions).growX().minWidth(0f).row();

			if (wideSplit) {
				grid.add(card).uniformX().growX().fill().minWidth(0f).spaceRight(i + 1 < initial.size() ? 10f : 0f);
			} else {
				grid.add(card).growX().minWidth(0f).padBottom(i + 1 < initial.size() ? 8f : 0f).row();
			}

			inPlaceUpdaters.add(() -> {
				final List<InGameMenuController.PresetRow> latest = controller.getPresetRows();
				if (idx >= latest.size()) return;
				final var cur = latest.get(idx);
				final boolean foc = controller.getFocusedIndex() == idx;
				card.setBackground(foc ? theme.selected : theme.cardBg);
				nameLbl.setText(cur.name());
				nameLbl.setStyle(foc ? theme.emphasis : theme.normal);
				sumLbl.setText(cur.empty() ? MenuI18n.t("ui.preset.empty") : cur.summary());
				statusLbl.setText(cur.empty() ? MenuI18n.t("ui.preset.empty") : "OK");
				statusLbl.setStyle(cur.empty() ? theme.faint : theme.teal);
				statusPill.setBackground(cur.empty() ? theme.capsuleBg : theme.capsuleOk);
				applyBtn.setDisabled(cur.empty());
				applyBtn.setStyle(cur.empty() ? theme.quiet : theme.primary);
				clearBtn.setDisabled(cur.empty());
				if (foc) focusedScrollTarget = card;
			});
		}
		content.add(grid).growX().row();
	}

	// ---- View.PLAYER_PROFILE (Scoring & Rival + Player Switcher Cards) -------------------------

	private void buildPlayerProfileBody(Table content, boolean compact) {
		final Table scoringCard = new Table();
		scoringCard.setBackground(theme.cardBg);
		scoringCard.pad(compact ? 8f : 12f, compact ? 9f : 14f, compact ? 8f : 12f, compact ? 9f : 14f);
		addCardHeader(scoringCard, MenuI18n.t("ui.profile.scoringTitle"), null);

		final float rowPadV = compact ? 5f : 6f;
		final float btnH = compact ? 25f : 27f;
		final float valW = compact ? 114f : 176f;

		// Row 1: LR2 Mode
		final Table lr2Row = new Table();
		lr2Row.setBackground(theme.row);
		lr2Row.pad(rowPadV, 6f, rowPadV, 6f);
		final Table lr2Text = new Table();
		lr2Text.left();
		lr2Text.add(truncate(MenuI18n.t("ui.profile.lr2Mode"), theme.normal)).growX().minWidth(0f).left().row();
		lr2Text.add(truncate(MenuI18n.t("ui.profile.lr2ModeHint"), theme.faint)).growX().minWidth(0f).left().padTop(1f);
		final MenuWidgets.ToggleSwitch lr2Switch = new MenuWidgets.ToggleSwitch(
				theme, controller.isLr2Mode(), controller::setLr2Mode);
		lr2Switch.setName("ESC_TOGGLE_LR2_MODE");
		lr2Row.add(lr2Text).growX().minWidth(0f).left().padRight(8f);
		lr2Row.add(lr2Switch).right();
		scoringCard.add(lr2Row).growX().minWidth(0f).row();

		addHairline(scoringCard);

		// Row 2: Sync Scoring
		final Table syncRow = new Table();
		syncRow.setBackground(theme.row);
		syncRow.pad(rowPadV, 6f, rowPadV, 6f);
		final Table syncText = new Table();
		syncText.left();
		syncText.add(truncate(MenuI18n.t("ui.profile.syncScoring"), theme.normal)).growX().minWidth(0f).left().row();
		syncText.add(truncate(MenuI18n.t("ui.profile.syncScoringHint"), theme.faint)).growX().minWidth(0f).left().padTop(1f);
		final MenuWidgets.ToggleSwitch syncSwitch = new MenuWidgets.ToggleSwitch(
				theme, controller.isSyncScoring(), controller::setSyncScoring);
		syncSwitch.setName("ESC_TOGGLE_SYNC_SCORING");
		syncRow.add(syncText).growX().minWidth(0f).left().padRight(8f);
		syncRow.add(syncSwitch).right();
		scoringCard.add(syncRow).growX().minWidth(0f).row();

		addHairline(scoringCard);

		// Row 3: Select Rival
		final Table rivalRow = new Table();
		rivalRow.setBackground(theme.row);
		rivalRow.pad(rowPadV, 6f, rowPadV, 6f);
		final Label rivalLbl = truncate(MenuI18n.t("ui.profile.selectRival"), theme.normal);
		final Table rivalControls = new Table();
		rivalControls.defaults().spaceRight(4f);
		final TextButton rivalPrev = button("-", theme.miniIconBtn, () -> controller.stepSelectRival(-1), true);
		rivalPrev.setName("ESC_RIVAL_PREV");
		final Label rivalVal = truncate("", theme.normal);
		rivalVal.setAlignment(Align.center);
		rivalVal.setName("ESC_RIVAL_VALUE");
		final TextButton rivalNext = button("+", theme.miniIconBtn, () -> controller.stepSelectRival(1), true);
		rivalNext.setName("ESC_RIVAL_NEXT");
		rivalControls.add(rivalPrev).size(26f, btnH);
		rivalControls.add(rivalVal).width(valW);
		rivalControls.add(rivalNext).size(26f, btnH).spaceRight(0f);
		rivalRow.add(rivalLbl).growX().minWidth(0f).left().padRight(8f);
		rivalRow.add(rivalControls).right();
		scoringCard.add(rivalRow).growX().minWidth(0f).row();

		addHairline(scoringCard);

		// Row 4: Score Graph Target
		final Table targetRow = new Table();
		targetRow.setBackground(theme.row);
		targetRow.pad(rowPadV, 6f, rowPadV, 6f);
		final Label targetLbl = truncate(MenuI18n.t("ui.profile.scoreTarget"), theme.normal);
		final Table targetControls = new Table();
		targetControls.defaults().spaceRight(4f);
		final TextButton targetPrev = button("-", theme.miniIconBtn, () -> controller.stepTarget(-1), true);
		targetPrev.setName("ESC_TARGET_PREV");
		final Label targetVal = truncate("", theme.normal);
		targetVal.setAlignment(Align.center);
		targetVal.setName("ESC_TARGET_VALUE");
		final TextButton targetNext = button("+", theme.miniIconBtn, () -> controller.stepTarget(1), true);
		targetNext.setName("ESC_TARGET_NEXT");
		targetControls.add(targetPrev).size(26f, btnH);
		targetControls.add(targetVal).width(valW);
		targetControls.add(targetNext).size(26f, btnH).spaceRight(0f);
		targetRow.add(targetLbl).growX().minWidth(0f).left().padRight(8f);
		targetRow.add(targetControls).right();
		scoringCard.add(targetRow).growX().minWidth(0f).row();

		content.add(scoringCard).growX().padBottom(compact ? 8f : 10f).row();

		inPlaceUpdaters.add(() -> {
			lr2Switch.setChecked(controller.isLr2Mode());
			syncSwitch.setChecked(controller.isSyncScoring());
			final boolean rivalEnabled = controller.canSwitchSelectRival();
			rivalPrev.setDisabled(!rivalEnabled);
			rivalNext.setDisabled(!rivalEnabled);
			rivalVal.setText(controller.getActiveSelectRivalLabel());
			rivalVal.setStyle(rivalEnabled ? theme.normal : theme.faint);
			targetVal.setText(controller.getActiveTargetLabel());
			targetVal.setStyle(theme.normal);
		});

		final List<String> players = controller.getAvailablePlayerIds();
		if (players.isEmpty()) {
			final Table emptyCard = new Table();
			emptyCard.setBackground(theme.cardBg);
			emptyCard.pad(14f);
			emptyCard.add(new Label(MenuI18n.t("ui.profile.empty"), theme.faint)).left();
			content.add(emptyCard).growX().row();
			return;
		}
		final Table card = new Table();
		card.setBackground(theme.cardBg);
		card.pad(compact ? 8f : 12f, compact ? 9f : 14f, compact ? 8f : 12f, compact ? 9f : 14f);
		addCardHeader(card, MenuI18n.t("ui.profile.restartNote"), null);

		for (int i = 0; i < players.size(); i++) {
			if (i > 0) addHairline(card);
			final int idx = i;
			final String id = players.get(i);
			final Table row = new Table();
			row.setBackground(theme.row);
			row.pad(7f, 6f, 7f, 6f);

			final Table avatar = new Table();
			avatar.setBackground(theme.subCardBg);
			avatar.setTouchable(Touchable.disabled);
			final Label monoLbl = new Label(playerMonogram(id), theme.accent);
			monoLbl.setAlignment(Align.center);
			avatar.add(monoLbl).center();

			final Label nameLbl = truncate(id, theme.normal);
			final Table statusPill = new Table();
			statusPill.setBackground(theme.capsuleOk);
			statusPill.pad(2f, 8f, 2f, 8f);
			statusPill.setTouchable(Touchable.disabled);
			final Label statusLbl = new Label("", theme.teal);
			statusPill.add(statusLbl);

			final TextButton switchBtn = button(MenuI18n.t("ui.profile.switch"), theme.primary,
					() -> controller.requestSwitchToPlayer(id), true);

			row.add(avatar).size(32f).spaceRight(10f);
			row.add(nameLbl).growX().minWidth(0f).left();
			row.add(statusPill).padRight(6f).right();
			row.add(switchBtn).height(28f).right();
			card.add(row).growX().minWidth(0f).row();

			inPlaceUpdaters.add(() -> {
				final String activeId = controller.getActivePlayerId();
				final String pendingId = controller.getPendingPlayerSwitchId();
				final boolean isActive = id.equals(activeId);
				final boolean isPending = id.equals(pendingId);
				final boolean foc = controller.getFocusedIndex() == idx;
				row.setBackground(foc ? theme.selected : theme.row);
				avatar.setBackground(isActive ? theme.tagKicker : theme.subCardBg);
				monoLbl.setStyle(isActive || foc ? theme.accent : theme.secondary);
				nameLbl.setStyle(foc ? theme.emphasis : theme.normal);
				if (isPending || isActive) {
					statusPill.setVisible(true);
					statusPill.setBackground(isPending ? theme.capsuleWarn : theme.capsuleOk);
					statusLbl.setText(MenuI18n.t(isPending ? "ui.profile.nextLaunch" : "ui.profile.active"));
					statusLbl.setStyle(isPending ? theme.hint : theme.teal);
					switchBtn.setVisible(false);
					switchBtn.setDisabled(true);
				} else {
					statusPill.setVisible(false);
					switchBtn.setVisible(true);
					switchBtn.setDisabled(false);
				}
				if (foc) focusedScrollTarget = row;
			});
		}
		content.add(card).growX().row();
	}

	private static String playerMonogram(String id) {
		if (id == null || id.isBlank()) return "P1";
		final String trimmed = id.trim();
		final int len = Math.min(2, trimmed.length());
		return trimmed.substring(0, len).toUpperCase(Locale.ROOT);
	}

	// ---- View.MODS (2-Col List & 2-Col Group Cards in Detail) ----------------------------------

	private void buildModsBody(Table content, float contentW, boolean compact, boolean wideSplit) {
		final String selectedId = controller.getSelectedModId();
		if (selectedId != null) {
			buildModDetailBody(content, selectedId, compact, wideSplit);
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

		final Table grid = new Table();
		final int cols = (wideSplit && mods.size() >= 2) ? 2 : 1;
		for (int i = 0; i < mods.size(); i++) {
			final int idx = i;
			final ModMenuRegistry.RegisteredMod mod = mods.get(i);
			final Table card = new Table();
			card.setBackground(theme.cardBg);
			card.pad(10f, 12f, 10f, 12f);

			final boolean isError = mod.isReadOnlyError();
			final boolean hasGroups = !mod.groups().isEmpty();
			final Image icon = theme.icon(Symbol.PLUG, isError ? theme.cDanger : theme.cAccent);
			final String title = mod.name() != null && !mod.name().isBlank() ? mod.name() : String.valueOf(mod.id());
			final String ver = (mod.version() != null && !mod.version().isBlank()) ? " " + mod.version() : "";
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
				final TextButton openBtn = button(MenuI18n.t("mods.ui.open"), theme.primary, () -> controller.openModDetail(mod.id()), true);
				openBtn.setName("MOD_OPEN_" + mod.id());
				card.add(openBtn).height(28f).right();
			} else if (isError) {
				card.add(theme.badge(MenuI18n.t("mods.ui.errorReadOnly"), theme.error, theme.capsuleDanger)).right();
			} else {
				card.add(theme.badge(MenuI18n.t("mods.ui.readOnly"), theme.faint, theme.capsuleBg)).right();
			}

			final boolean endOfRow = ((i + 1) % cols == 0) || (i + 1 == mods.size());
			grid.add(card).uniformX().growX().fill().minWidth(0f)
					.spaceRight(endOfRow ? 0f : 10f)
					.padBottom(i + cols < mods.size() ? 8f : 0f);
			if (endOfRow) grid.row();

			inPlaceUpdaters.add(() -> {
				final boolean foc = controller.getFocusedIndex() == idx;
				card.setBackground(foc ? theme.selected : theme.cardBg);
				nameLbl.setStyle(foc ? theme.emphasis : theme.normal);
				if (foc) focusedScrollTarget = card;
			});
		}
		content.add(grid).growX().row();
	}

	private void buildModDetailBody(Table content, String selectedId, boolean compact, boolean wideSplit) {
		final float btnH = compact ? 26f : 28f;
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

		final Table headerCard = new Table();
		headerCard.setBackground(theme.cardBg);
		headerCard.pad(8f, 12f, 8f, 12f);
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

		final List<ModMenuRegistry.ModGroup> groups = mod.groups();
		final int cols = (wideSplit && groups.size() >= 2) ? 2 : 1;
		final Table grid = new Table();
		for (int g = 0; g < groups.size(); g++) {
			final ModMenuRegistry.ModGroup group = groups.get(g);
			final Table gCard = new Table();
			gCard.setBackground(theme.cardBg);
			gCard.pad(compact ? 8f : 10f, compact ? 9f : 12f, compact ? 8f : 10f, compact ? 9f : 12f);
			gCard.top().left();
			final String heading = (group.title() != null && !group.title().isBlank()) ? group.title() : group.id();
			addCardHeader(gCard, heading, null);

			final List<ModMenuRegistry.ModItem> items = group.items();
			for (int i = 0; i < items.size(); i++) {
				if (i > 0) addHairline(gCard);
				buildModItemRow(gCard, mod, items.get(i), compact, cols > 1, btnH);
			}

			final boolean endOfRow = ((g + 1) % cols == 0) || (g + 1 == groups.size());
			grid.add(gCard).uniformX().growX().top().fill().minWidth(0f)
					.spaceRight(endOfRow ? 0f : 10f)
					.padBottom(g + cols < groups.size() ? 8f : 0f);
			if (endOfRow) grid.row();
		}
		content.add(grid).growX().row();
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
			Table card,
			ModMenuRegistry.RegisteredMod mod,
			ModMenuRegistry.ModItem item,
			boolean compact,
			boolean twoColCard,
			float btnH) {
		final Table row = new Table();
		row.setBackground(theme.row);
		row.pad(6f, 6f, 6f, 6f);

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
				final boolean allowDecimal = Math.abs(step - Math.rint(step)) > 1e-5f;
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
								item.label() + ": " + formatModNumber(v, step, item.unit())),
						allowDecimal, min < 0f, 1.0,
						() -> allowDecimal ? formatRawDecimal(readModDouble(key, min))
								: Long.toString(Math.round(readModDouble(key, min))),
						this::onNumericEditStateChanged,
						"MOD_INPUT_" + key);
				slider.setTrackName("MOD_SLIDER_" + key);
				if (compact || twoColCard) {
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
				final boolean allowDecimal = Math.abs(step - Math.rint(step)) > 1e-5;
				final TextButton minus = button("-", theme.miniIconBtn, () -> {
					double next = Math.max(min, readModDouble(key, min) - step);
					applyModResult(ModMenuRegistry.safeApplyValue(mod, key, next, currentModRevision()),
							item.label() + ": " + formatModNumber(next, step, item.unit()));
				}, true);
				minus.setName("MOD_MINUS_" + key);
				final MenuWidgets.NumericInput numInput = new MenuWidgets.NumericInput(
						theme, min, max,
						allowDecimal, min < 0.0, 1.0,
						formatModNumber(readModDouble(key, min), step, item.unit()),
						() -> allowDecimal ? formatRawDecimal(readModDouble(key, min))
								: Long.toString(Math.round(readModDouble(key, min))),
						committed -> applyModResult(
								ModMenuRegistry.safeApplyValue(mod, key, committed, currentModRevision()),
								item.label() + ": " + formatModNumber(committed, step, item.unit())),
						this::onNumericEditStateChanged);
				numInput.setAlignment(Align.center);
				numInput.setName("MOD_INPUT_" + key);
				final TextButton plus = button("+", theme.miniIconBtn, () -> {
					double next = Math.min(max, readModDouble(key, min) + step);
					applyModResult(ModMenuRegistry.safeApplyValue(mod, key, next, currentModRevision()),
							item.label() + ": " + formatModNumber(next, step, item.unit()));
				}, true);
				plus.setName("MOD_PLUS_" + key);
				ctrl.add(minus).size(26f, btnH).spaceRight(4f);
				ctrl.add(numInput).width(compact ? 80f : 98f).height(btnH);
				ctrl.add(plus).size(26f, btnH).padLeft(4f);
				inPlaceUpdaters.add(() -> {
					minus.setDisabled(ro);
					plus.setDisabled(ro);
					numInput.updateDisplay(formatModNumber(readModDouble(key, min), step, item.unit()),
							ro, ro ? theme.faint : theme.normal);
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
									MenuI18n.tf("mods.ui.itemUpdated", item.label())),
							false);
					bar.setDisabled(ro);
					ctrl.add(bar).width(Math.min(256f, opts.size() * 66f)).right();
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
					ctrl.add(prev).size(26f, btnH).spaceRight(4f);
					ctrl.add(valLbl).width(compact ? 106f : 138f);
					ctrl.add(nextBtn).size(26f, btnH).padLeft(4f);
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
				ctrl.add(statusLbl).width(compact ? 130f : 190f).right();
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
				ctrl.add(actionBtn).minWidth(compact ? 92f : 114f).height(btnH).right();
				inPlaceUpdaters.add(() -> {
					final boolean armed = item.confirm() && key.equals(pendingConfirmActionKey);
					actionBtn.setText(armed ? MenuI18n.t("mods.ui.confirmBtn") : item.label());
					actionBtn.setStyle(ro ? theme.quiet : (armed ? theme.danger : theme.focusAction));
					actionBtn.setDisabled(ro);
				});
			}
		}

		final boolean stackSlider = (compact || twoColCard) && item.type() == ModMenuRegistry.ItemType.SLIDER;
		if (stackSlider) {
			row.add(leftInfo).growX().minWidth(0f).left().row();
			row.add(ctrl).growX().minWidth(0f).padTop(4f).row();
		} else {
			row.add(leftInfo).growX().minWidth(0f).left().padRight(8f);
			row.add(ctrl).right();
		}
		card.add(row).growX().minWidth(0f).row();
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

	// ---- View.KEY_CONFIG (Native Stitch E/F Visual Key Deck + Per-Device Slots + Shortcuts) ----

	private record KeyTileRef(
			int rowIndex,
			Table root,
			Label titleLbl,
			Label bindLbl,
			boolean isBlack,
			boolean isScratch,
			boolean isUtility) {
	}

	private record SlotRowRef(
			KeyConfigMenuController.DeviceSlot slot,
			Label valueLbl,
			Table valuePill,
			TextButton bindBtn) {
	}

	private record ShortcutRowRef(
			int index,
			Table row,
			Label labelLbl,
			Table bindPill,
			Label bindLbl,
			TextButton bindBtn) {
	}

	private void buildKeyConfigBody(Table content, float contentW, boolean compact, boolean wideSplit) {
		final KeyConfigMenuController kc = controller.getKeyConfigMenuController();
		if (kc == null) {
			final Table emptyCard = new Table();
			emptyCard.setBackground(theme.cardBg);
			emptyCard.pad(14f);
			emptyCard.add(new Label(MenuI18n.t("kc.ui.notReady"), theme.faint)).left();
			content.add(emptyCard).growX().row();
			return;
		}
		if (kc.getActiveTab() == KeyConfigMenuController.Tab.SHORTCUTS) {
			buildKeyConfigShortcutsTab(content, kc, contentW, compact);
		} else {
			buildKeyConfigPlayKeysTab(content, kc, contentW, compact, wideSplit);
		}
	}

	private MenuWidgets.SegmentedBar<KeyConfigMenuController.Tab> buildCompactKeyConfigTabBar(KeyConfigMenuController kc) {
		final List<MenuWidgets.SegmentedBar.Option<KeyConfigMenuController.Tab>> opts = List.of(
				new MenuWidgets.SegmentedBar.Option<>(KeyConfigMenuController.Tab.PLAY_KEYS,
						KeyConfigMenuController.Tab.PLAY_KEYS.label(), "KC_TAB_PLAY_KEYS"),
				new MenuWidgets.SegmentedBar.Option<>(KeyConfigMenuController.Tab.SHORTCUTS,
						KeyConfigMenuController.Tab.SHORTCUTS.label(), "KC_TAB_SHORTCUTS"));
		final MenuWidgets.SegmentedBar<KeyConfigMenuController.Tab> bar = new MenuWidgets.SegmentedBar<>(
				theme, opts, kc.getActiveTab(), 26f,
				tab -> {
					kc.setActiveTab(tab);
					controller.markDirty();
				}, true, true);
		bar.setBackground(theme.pillBarBg);
		inPlaceUpdaters.add(() -> bar.setSelected(kc.getActiveTab()));
		return bar;
	}

	private void buildKeyConfigPlayKeysTab(
			Table content, KeyConfigMenuController kc, float contentW, boolean compact, boolean wideSplit) {
		final float btnH = compact ? 25f : 27f;

		// 1. Top Control Bar: Mode Switcher + optional compact Tab toggle + Legacy Skin button
		final Table topBar = new Table();
		topBar.setBackground(theme.cardBg);
		topBar.pad(compact ? 6f : 8f, compact ? 8f : 12f, compact ? 6f : 8f, compact ? 8f : 12f);

		final Table modeControls = new Table();
		modeControls.defaults().spaceRight(4f);
		final TextButton modePrev = button("<", theme.miniIconBtn, () -> {
			kc.stepMode(-1);
			controller.markDirty();
		}, true);
		modePrev.setName("KC_MODE_PREV");
		final Label modeLbl = truncate(kc.getModeLabel(), theme.emphasis);
		modeLbl.setAlignment(Align.center);
		modeLbl.setName("KC_MODE_LABEL");
		final TextButton modeNext = button(">", theme.miniIconBtn, () -> {
			kc.stepMode(1);
			controller.markDirty();
		}, true);
		modeNext.setName("KC_MODE_NEXT");
		modeControls.add(modePrev).size(26f, btnH);
		modeControls.add(modeLbl).width(compact ? 116f : 168f);
		modeControls.add(modeNext).size(26f, btnH).spaceRight(0f);

		final TextButton legacyBtn = button(MenuI18n.t("kc.ui.legacySkin"), theme.quiet, () -> {
			kc.openLegacyKeyConfigScreen();
			controller.markDirty();
		}, true);
		legacyBtn.setName("KC_OPEN_LEGACY");
		legacyBtn.getLabel().setEllipsis(true);
		legacyBtn.getLabelCell().minWidth(0f);
		legacyBtn.setDisabled(main.getCurrentState() instanceof BMSPlayer);

		topBar.add(modeControls).left();
		topBar.add().growX().minWidth(4f);
		topBar.add(legacyBtn).height(btnH).minWidth(compact ? 84f : 104f).right();
		if (compact) {
			topBar.row();
			topBar.add(buildCompactKeyConfigTabBar(kc)).colspan(3).growX().height(30f).padTop(6f);
		}
		content.add(topBar).growX().minWidth(0f).row();

		// 2. Left Column: Visual Key Deck + Selected Key Device Slots
		final Table leftCol = new Table();
		leftCol.top().left();

		final List<KeyConfigMenuController.KeyItem> initialItems = kc.getKeyItems();
		final List<KeyTileRef> tileRefs = new ArrayList<>(initialItems.size());

		final Table deckCard = new Table();
		deckCard.setBackground(theme.cardBg);
		deckCard.pad(compact ? 8f : 11f, compact ? 8f : 12f, compact ? 8f : 11f, compact ? 8f : 12f);
		final Table modeBadge = theme.badge(kc.getModeLabel(), theme.secondary, theme.tagNeutral);
		addCardHeader(deckCard, MenuI18n.t("kc.ui.deckTitle"), modeBadge);

		final Table deckWell = new Table();
		deckWell.setBackground(theme.keyWellBg);
		deckWell.pad(compact ? 6f : 9f);
		populateKeyConfigDeck(deckWell, kc, initialItems, compact, tileRefs);
		deckCard.add(deckWell).growX().minWidth(0f).row();
		leftCol.add(deckCard).growX().minWidth(0f).padBottom(compact ? 7f : 9f).row();

		// Selected Key Device Slots Card
		final Table slotsCard = new Table();
		slotsCard.setBackground(theme.cardBg);
		slotsCard.pad(compact ? 8f : 11f, compact ? 8f : 12f, compact ? 8f : 11f, compact ? 8f : 12f);
		final Label selKeyPillLbl = truncate("", theme.accent);
		final Table selKeyPill = new Table();
		selKeyPill.setBackground(theme.tagKicker);
		selKeyPill.pad(1f, 8f, 1f, 8f);
		selKeyPill.add(selKeyPillLbl);
		selKeyPill.setTouchable(Touchable.disabled);
		addCardHeader(slotsCard, MenuI18n.t("kc.ui.selectedKeyTitle"), selKeyPill);

		final List<KeyConfigMenuController.DeviceSlot> slots = new ArrayList<>(4);
		slots.add(KeyConfigMenuController.DeviceSlot.KEYBOARD);
		slots.add(KeyConfigMenuController.DeviceSlot.CONTROLLER_1);
		if (kc.hasController2()) {
			slots.add(KeyConfigMenuController.DeviceSlot.CONTROLLER_2);
		}
		slots.add(KeyConfigMenuController.DeviceSlot.MIDI);

		final List<SlotRowRef> slotRows = new ArrayList<>(slots.size());
		for (int i = 0; i < slots.size(); i++) {
			if (i > 0) addHairline(slotsCard);
			final KeyConfigMenuController.DeviceSlot slot = slots.get(i);
			final Table sRow = new Table();
			sRow.setBackground(theme.row);
			sRow.pad(compact ? 4f : 5f, 6f, compact ? 4f : 5f, 6f);

			final Label slotLbl = truncate(slot.label(), theme.secondary);
			final Label valLbl = truncate("-", theme.normal);
			valLbl.setAlignment(Align.center);
			final Table valPill = new Table();
			valPill.setBackground(theme.subCardBg);
			valPill.pad(2f, 8f, 2f, 8f);
			valPill.add(valLbl).growX().minWidth(0f);
			valPill.setTouchable(Touchable.disabled);

			final TextButton bindBtn = button(MenuI18n.t("kc.ui.bind"), theme.focusAction, () -> {
				if (kc.isCapturingKey() && kc.getCaptureSlot() == slot) {
					kc.cancelCapture();
				} else {
					kc.startCapture(kc.getSelectedRow(), slot);
				}
				controller.markDirty();
			}, true);
			bindBtn.setName("KC_BIND_" + slot.name());
			bindBtn.getLabel().setEllipsis(true);
			bindBtn.getLabelCell().minWidth(0f);

			final TextButton clearBtn = button(MenuI18n.t("kc.ui.clear"), theme.quiet, () -> {
				kc.clearSlot(kc.getSelectedRow(), slot);
				controller.markDirty();
			}, true);
			clearBtn.setName("KC_CLEAR_" + slot.name());
			clearBtn.getLabel().setEllipsis(true);
			clearBtn.getLabelCell().minWidth(0f);

			sRow.add(slotLbl).width(compact ? 78f : 94f).left().padRight(6f);
			sRow.add(valPill).growX().minWidth(48f).height(btnH - 2f).padRight(6f);
			sRow.add(bindBtn).minWidth(compact ? 52f : 62f).height(btnH).padRight(4f);
			sRow.add(clearBtn).minWidth(compact ? 48f : 56f).height(btnH).right();
			slotsCard.add(sRow).growX().minWidth(0f).row();
			slotRows.add(new SlotRowRef(slot, valLbl, valPill, bindBtn));
		}
		leftCol.add(slotsCard).growX().minWidth(0f).row();

		// 3. Right Rail: Controller Device(s) + Music Select Input + Per-Device Defaults & Hint
		final Table rightCol = new Table();
		rightCol.top().left();

		// Controller Device Card
		final Table ctrlCard = new Table();
		ctrlCard.setBackground(theme.cardBg);
		ctrlCard.pad(compact ? 8f : 11f, compact ? 8f : 12f, compact ? 8f : 11f, compact ? 8f : 12f);
		addCardHeader(ctrlCard, KeyConfigMenuController.DeviceSlot.CONTROLLER_1.label(), null);

		final int ctrlCount = kc.hasController2() ? 2 : 1;
		final Label[] ctrlNameLbls = new Label[ctrlCount];
		final TextButton[] ctrlDetectBtns = new TextButton[ctrlCount];
		for (int dev = 0; dev < ctrlCount; dev++) {
			if (dev > 0) {
				addHairline(ctrlCard);
				ctrlCard.add(truncate(KeyConfigMenuController.DeviceSlot.CONTROLLER_2.label(), theme.kicker))
						.growX().minWidth(0f).left().padTop(4f).padBottom(3f).row();
			}
			final int deviceIdx = dev;
			final Table nameBox = new Table();
			nameBox.setBackground(theme.subCardBg);
			nameBox.pad(4f, 8f, 4f, 8f);
			final Label devLbl = truncate("", theme.normal);
			nameBox.add(devLbl).growX().minWidth(0f).left();
			ctrlCard.add(nameBox).growX().minWidth(0f).padBottom(6f).row();

			final Table btnRow = new Table();
			final TextButton cycleBtn = button(MenuI18n.t("kc.ui.nextDevice"), theme.quiet, () -> {
				kc.cycleController(deviceIdx);
				controller.markDirty();
			}, true);
			cycleBtn.setName("KC_CTRL_CYCLE_" + deviceIdx);
			cycleBtn.getLabel().setEllipsis(true);
			cycleBtn.getLabelCell().minWidth(0f);

			final TextButton detectBtn = button(MenuI18n.t("kc.ui.detectByPress"), theme.focusAction, () -> {
				if (kc.getDeviceSelectionSlot() == deviceIdx) {
					kc.cancelCapture();
				} else {
					kc.startSelectControllerByPress(deviceIdx);
				}
				controller.markDirty();
			}, true);
			detectBtn.setName("KC_CTRL_DETECT_" + deviceIdx);
			detectBtn.getLabel().setEllipsis(true);
			detectBtn.getLabelCell().minWidth(0f);

			btnRow.add(cycleBtn).uniformX().growX().minWidth(0f).height(btnH).spaceRight(6f);
			btnRow.add(detectBtn).uniformX().growX().minWidth(0f).height(btnH);
			ctrlCard.add(btnRow).growX().minWidth(0f).padBottom(dev + 1 < ctrlCount ? 4f : 0f).row();
			ctrlNameLbls[dev] = devLbl;
			ctrlDetectBtns[dev] = detectBtn;
		}
		rightCol.add(ctrlCard).growX().minWidth(0f).padBottom(compact ? 7f : 9f).row();

		// Music Select Input Card
		final Table selectCard = new Table();
		selectCard.setBackground(theme.cardBg);
		selectCard.pad(compact ? 8f : 11f, compact ? 8f : 12f, compact ? 8f : 11f, compact ? 8f : 12f);
		addCardHeader(selectCard, MenuI18n.t("kc.ui.selectInputTitle"), null);
		final Table selectRow = new Table();
		final TextButton selPrev = button("<", theme.miniIconBtn, () -> {
			kc.stepMusicSelectInput(-1);
			controller.markDirty();
		}, true);
		selPrev.setName("KC_SELECT_PREV");
		final Label selLbl = truncate(kc.getMusicSelectInputLabel(), theme.emphasis);
		selLbl.setAlignment(Align.center);
		selLbl.setName("KC_SELECT_LABEL");
		final TextButton selNext = button(">", theme.miniIconBtn, () -> {
			kc.stepMusicSelectInput(1);
			controller.markDirty();
		}, true);
		selNext.setName("KC_SELECT_NEXT");
		selectRow.add(selPrev).size(26f, btnH).spaceRight(6f);
		selectRow.add(selLbl).growX().minWidth(0f);
		selectRow.add(selNext).size(26f, btnH).padLeft(6f);
		selectCard.add(selectRow).growX().minWidth(0f).row();
		rightCol.add(selectCard).growX().minWidth(0f).padBottom(compact ? 7f : 9f).row();

		// Per-Device Restore Defaults & Capture Hint Card
		final Table defaultsCard = new Table();
		defaultsCard.setBackground(theme.cardBg);
		defaultsCard.pad(compact ? 8f : 11f, compact ? 8f : 12f, compact ? 8f : 11f, compact ? 8f : 12f);
		addCardHeader(defaultsCard, MenuI18n.t("kc.ui.defaultsTitle"), null);

		final TextButton resetKbBtn = button(MenuI18n.t("kc.ui.resetKeyboard"), theme.quiet, () -> {
			kc.restoreDefaults(KeyConfigMenuController.DeviceSlot.KEYBOARD);
			controller.markDirty();
		}, true);
		resetKbBtn.setName("KC_RESET_KEYBOARD");
		resetKbBtn.getLabel().setEllipsis(true);
		resetKbBtn.getLabelCell().minWidth(0f);

		final TextButton resetCtrlBtn = button(MenuI18n.t("kc.ui.resetController1"), theme.quiet, () -> {
			kc.restoreDefaults(KeyConfigMenuController.DeviceSlot.CONTROLLER_1);
			controller.markDirty();
		}, true);
		resetCtrlBtn.setName("KC_RESET_CONTROLLER_1");
		resetCtrlBtn.getLabel().setEllipsis(true);
		resetCtrlBtn.getLabelCell().minWidth(0f);

		final TextButton resetMidiBtn = button(MenuI18n.t("kc.ui.resetMidi"), theme.quiet, () -> {
			kc.restoreDefaults(KeyConfigMenuController.DeviceSlot.MIDI);
			controller.markDirty();
		}, true);
		resetMidiBtn.setName("KC_RESET_MIDI");
		resetMidiBtn.getLabel().setEllipsis(true);
		resetMidiBtn.getLabelCell().minWidth(0f);

		defaultsCard.add(resetKbBtn).growX().minWidth(0f).height(btnH).padBottom(5f).row();
		defaultsCard.add(resetCtrlBtn).growX().minWidth(0f).height(btnH).padBottom(5f).row();
		defaultsCard.add(resetMidiBtn).growX().minWidth(0f).height(btnH).padBottom(7f).row();

		final Label hintLbl = new Label(MenuI18n.t("kc.ui.captureHint"), theme.faint);
		hintLbl.setWrap(true);
		defaultsCard.add(hintLbl).growX().minWidth(0f).left().row();
		rightCol.add(defaultsCard).growX().minWidth(0f).row();

		if (wideSplit) {
			final float gap = 10f;
			final float leftW = Math.round((contentW - gap) * 0.62f);
			final float rightW = Math.max(160f, contentW - leftW - gap);
			final Table splitRow = new Table();
			splitRow.top().left();
			splitRow.add(leftCol).width(leftW).top().spaceRight(gap);
			splitRow.add(rightCol).width(rightW).top();
			content.add(splitRow).growX().minWidth(0f).row();
		} else {
			content.add(leftCol).growX().minWidth(0f).row();
			content.add(rightCol).growX().minWidth(0f).row();
		}

		// Unified In-Place Updater (zero scroll jump on selection, capture, binding, or device change)
		inPlaceUpdaters.add(() -> {
			modeLbl.setText(kc.getModeLabel());
			legacyBtn.setDisabled(main.getCurrentState() instanceof BMSPlayer);

			final List<KeyConfigMenuController.KeyItem> liveItems = kc.getKeyItems();
			for (int i = 0; i < tileRefs.size(); i++) {
				final KeyTileRef ref = tileRefs.get(i);
				if (ref.rowIndex() < 0 || ref.rowIndex() >= liveItems.size()) {
					continue;
				}
				final KeyConfigMenuController.KeyItem item = liveItems.get(ref.rowIndex());
				updateKeyTileVisual(ref, item);
			}

			final KeyConfigMenuController.KeyItem sel = kc.getSelectedKeyItem();
			selKeyPillLbl.setText(sel != null ? sel.label() : "-");
			for (int i = 0; i < slotRows.size(); i++) {
				final SlotRowRef sr = slotRows.get(i);
				final boolean slotWaiting = sel != null && sel.waiting()
						&& (sel.waitingSlot() == sr.slot()
								|| sr.slot() != null && sel.waitingSlot() == KeyConfigMenuController.DeviceSlot.ALL);
				final boolean exactWaiting = sel != null && sel.waiting() && sel.waitingSlot() == sr.slot();
				final String binding = sel != null ? readSlotText(sel, sr.slot()) : "-";
				final boolean assigned = isBindingAssigned(binding);
				if (slotWaiting) {
					sr.valuePill().setBackground(theme.capsuleWarn);
					sr.valueLbl().setText("...");
					sr.valueLbl().setStyle(theme.hint);
				} else {
					sr.valuePill().setBackground(theme.subCardBg);
					sr.valueLbl().setText(assigned ? binding : "-");
					sr.valueLbl().setStyle(assigned ? theme.normal : theme.faint);
				}
				sr.bindBtn().setText(MenuI18n.t(exactWaiting ? "kc.ui.cancel" : "kc.ui.bind"));
				sr.bindBtn().setStyle(exactWaiting ? theme.primarySmall : theme.focusAction);
			}

			for (int dev = 0; dev < ctrlCount; dev++) {
				final String name = kc.getControllerName(dev);
				final boolean hasName = name != null && !name.isBlank();
				ctrlNameLbls[dev].setText(hasName ? name : MenuI18n.t("kc.ui.unassigned"));
				ctrlNameLbls[dev].setStyle(hasName ? theme.normal : theme.faint);
				final boolean detecting = kc.getDeviceSelectionSlot() == dev;
				ctrlDetectBtns[dev].setText(MenuI18n.t(detecting ? "kc.ui.cancel" : "kc.ui.detectByPress"));
				ctrlDetectBtns[dev].setStyle(detecting ? theme.primarySmall : theme.focusAction);
			}

			selLbl.setText(kc.getMusicSelectInputLabel());
		});
	}

	private void populateKeyConfigDeck(
			Table deckWell,
			KeyConfigMenuController kc,
			List<KeyConfigMenuController.KeyItem> items,
			boolean compact,
			List<KeyTileRef> outRefs) {
		final int modeIdx = kc.getModeIndex();
		switch (modeIdx) {
			case 0 -> { // 5K
				buildIidxSideDeck(deckWell, kc, items, 0, 5, 5, 6, false, null, compact, outRefs);
				buildUtilityStrip(deckWell, kc, items, 7, compact, outRefs);
			}
			case 1 -> { // 7K
				buildIidxSideDeck(deckWell, kc, items, 0, 7, 7, 8, false, null, compact, outRefs);
				buildUtilityStrip(deckWell, kc, items, 9, compact, outRefs);
			}
			case 2 -> { // 9K Pop'n
				buildPopnDeck(deckWell, kc, items, compact, outRefs);
				buildUtilityStrip(deckWell, kc, items, 9, compact, outRefs);
			}
			case 3 -> { // 10K DP
				buildIidxSideDeck(deckWell, kc, items, 0, 5, 5, 6, false, "1P", compact, outRefs);
				buildIidxSideDeck(deckWell, kc, items, 7, 5, 12, 13, true, "2P", compact, outRefs);
				buildUtilityStrip(deckWell, kc, items, 14, compact, outRefs);
			}
			case 4 -> { // 14K DP
				buildIidxSideDeck(deckWell, kc, items, 0, 7, 7, 8, false, "1P", compact, outRefs);
				buildIidxSideDeck(deckWell, kc, items, 9, 7, 16, 17, true, "2P", compact, outRefs);
				buildUtilityStrip(deckWell, kc, items, 18, compact, outRefs);
			}
			case 5 -> { // 24K
				buildPianoSideDeck(deckWell, kc, items, 0, null, compact, outRefs);
				buildUtilityStrip(deckWell, kc, items, 26, compact, outRefs);
			}
			case 6 -> { // 24K DP
				buildPianoSideDeck(deckWell, kc, items, 0, "1P", compact, outRefs);
				buildPianoSideDeck(deckWell, kc, items, 26, "2P", compact, outRefs);
				buildUtilityStrip(deckWell, kc, items, 52, compact, outRefs);
			}
			default -> {
				final Table grid = new Table();
				for (int i = 0; i < items.size(); i++) {
					final KeyTileRef ref = createKeyCapTile(kc, i, shortKeyTileLabel(items.get(i).label()), false, false, false);
					outRefs.add(ref);
					grid.add(ref.root()).uniformX().growX().minWidth(0f).height(42f).pad(2f);
					if ((i + 1) % 4 == 0) grid.row();
				}
				deckWell.add(grid).growX().minWidth(0f).row();
			}
		}
	}

	private void buildIidxSideDeck(
			Table parent, KeyConfigMenuController kc, List<KeyConfigMenuController.KeyItem> items,
			int keyStart, int keyCount, int fScrIdx, int rScrIdx, boolean scratchOnRight,
			String sideHeader, boolean compact, List<KeyTileRef> outRefs) {
		if (sideHeader != null) {
			parent.add(truncate(sideHeader, theme.kicker)).growX().minWidth(0f).left().padTop(2f).padBottom(3f).row();
		}
		final float keyH = compact ? 38f : 44f;
		final float scrW = compact ? 64f : 78f;
		final float gap = 4f;

		final Table scrCol = new Table();
		final KeyTileRef fScr = createKeyCapTile(kc, fScrIdx, "F-SCR", false, true, false);
		final KeyTileRef rScr = createKeyCapTile(kc, rScrIdx, "R-SCR", false, true, false);
		outRefs.add(fScr);
		outRefs.add(rScr);
		scrCol.add(fScr.root()).width(scrW).height(keyH).padBottom(gap).row();
		scrCol.add(rScr.root()).width(scrW).height(keyH);

		final Table keysPanel = new Table();
		final Table upperRow = new Table();
		final Table lowerRow = new Table();
		for (int k = 0; k < keyCount; k++) {
			final int rowIdx = keyStart + k;
			final boolean black = (k % 2) == 1;
			final String shortLbl = String.valueOf(k + 1);
			final KeyTileRef ref = createKeyCapTile(kc, rowIdx, shortLbl, black, false, false);
			outRefs.add(ref);
			if (black) {
				upperRow.add(ref.root()).uniformX().growX().minWidth(0f).height(keyH)
						.spaceRight(k + 2 < keyCount ? gap : 0f);
			} else {
				lowerRow.add(ref.root()).uniformX().growX().minWidth(0f).height(keyH)
						.spaceRight(k + 2 < keyCount ? gap : 0f);
			}
		}
		final float staggerPad = compact ? 14f : 26f;
		keysPanel.add(upperRow).growX().minWidth(0f).padLeft(staggerPad).padRight(staggerPad).padBottom(gap).row();
		keysPanel.add(lowerRow).growX().minWidth(0f);

		final Table sideRow = new Table();
		if (scratchOnRight) {
			sideRow.add(keysPanel).growX().minWidth(0f).spaceRight(6f);
			sideRow.add(scrCol).width(scrW).top();
		} else {
			sideRow.add(scrCol).width(scrW).top().spaceRight(6f);
			sideRow.add(keysPanel).growX().minWidth(0f);
		}
		parent.add(sideRow).growX().minWidth(0f).padBottom(6f).row();
	}

	private void buildPopnDeck(
			Table parent, KeyConfigMenuController kc, List<KeyConfigMenuController.KeyItem> items,
			boolean compact, List<KeyTileRef> outRefs) {
		final float keyH = compact ? 38f : 44f;
		final float gap = 4f;
		final Table upperRow = new Table();
		final Table lowerRow = new Table();
		for (int k = 0; k < 9 && k < items.size(); k++) {
			final boolean upper = (k % 2) == 1;
			final KeyTileRef ref = createKeyCapTile(kc, k, String.valueOf(k + 1), upper, false, false);
			outRefs.add(ref);
			if (upper) {
				upperRow.add(ref.root()).uniformX().growX().minWidth(0f).height(keyH).spaceRight(k < 7 ? gap : 0f);
			} else {
				lowerRow.add(ref.root()).uniformX().growX().minWidth(0f).height(keyH).spaceRight(k < 8 ? gap : 0f);
			}
		}
		final float staggerPad = compact ? 14f : 28f;
		parent.add(upperRow).growX().minWidth(0f).padLeft(staggerPad).padRight(staggerPad).padBottom(gap).row();
		parent.add(lowerRow).growX().minWidth(0f).padBottom(6f).row();
	}

	private void buildPianoSideDeck(
			Table parent, KeyConfigMenuController kc, List<KeyConfigMenuController.KeyItem> items,
			int offset, String sideHeader, boolean compact, List<KeyTileRef> outRefs) {
		if (sideHeader != null) {
			parent.add(truncate(sideHeader, theme.kicker)).growX().minWidth(0f).left().padTop(2f).padBottom(3f).row();
		}
		final float keyH = compact ? 34f : 38f;
		final int perRow = compact ? 6 : 12;
		for (int oct = 0; oct < 2; oct++) {
			final Table octGrid = new Table();
			for (int k = 0; k < 12; k++) {
				final int rowIdx = offset + oct * 12 + k;
				if (rowIdx >= items.size()) break;
				final boolean black = k == 1 || k == 3 || k == 6 || k == 8 || k == 10;
				final String lbl = shortKeyTileLabel(items.get(rowIdx).label());
				final KeyTileRef ref = createKeyCapTile(kc, rowIdx, lbl, black, false, false);
				outRefs.add(ref);
				final boolean endOfRow = ((k + 1) % perRow == 0) || k == 11;
				octGrid.add(ref.root()).uniformX().growX().minWidth(0f).height(keyH)
						.spaceRight(endOfRow ? 0f : 3f).padBottom(3f);
				if (endOfRow) {
					octGrid.row();
				}
			}
			parent.add(octGrid).growX().minWidth(0f).padBottom(2f).row();
		}
		final int wheelUpIdx = offset + 24;
		final int wheelDownIdx = offset + 25;
		if (wheelDownIdx < items.size()) {
			final Table wheelRow = new Table();
			final KeyTileRef wUp = createKeyCapTile(kc, wheelUpIdx, "W-UP", false, true, false);
			final KeyTileRef wDn = createKeyCapTile(kc, wheelDownIdx, "W-DN", false, true, false);
			outRefs.add(wUp);
			outRefs.add(wDn);
			wheelRow.add(wUp.root()).uniformX().growX().minWidth(0f).height(compact ? 38f : 40f).spaceRight(4f);
			wheelRow.add(wDn.root()).uniformX().growX().minWidth(0f).height(compact ? 38f : 40f);
			parent.add(wheelRow).growX().minWidth(0f).padBottom(6f).row();
		}
	}

	private void buildUtilityStrip(
			Table parent, KeyConfigMenuController kc, List<KeyConfigMenuController.KeyItem> items,
			int startIdx, boolean compact, List<KeyTileRef> outRefs) {
		final Table utilRow = new Table();
		final String[] labels = { "START", "SELECT", "FUNC" };
		for (int i = 0; i < 3; i++) {
			final int rowIdx = startIdx + i;
			if (rowIdx >= items.size()) break;
			final KeyTileRef ref = createKeyCapTile(kc, rowIdx, labels[i], false, false, true);
			outRefs.add(ref);
			utilRow.add(ref.root()).uniformX().growX().minWidth(0f).height(compact ? 38f : 40f)
					.spaceRight(i < 2 ? 5f : 0f);
		}
		parent.add(utilRow).growX().minWidth(0f).padTop(2f).row();
	}

	private KeyTileRef createKeyCapTile(
			KeyConfigMenuController kc, int rowIndex, String shortTitle,
			boolean isBlack, boolean isScratch, boolean isUtility) {
		final Table tile = new Table();
		tile.setName("KC_KEY_" + rowIndex);
		tile.setTouchable(Touchable.enabled);
		if (isScratch || isUtility) {
			tile.pad(3f, 6f, 3f, 6f);
		} else {
			tile.pad(2f, 3f, 2f, 3f);
		}

		final Label.LabelStyle baseStyle = isUtility ? theme.secondary
				: (isScratch ? theme.error : (isBlack ? theme.blackKey : theme.whiteKey));
		final Label titleLbl = truncate(shortTitle, baseStyle);
		titleLbl.setAlignment(Align.center);
		titleLbl.setTouchable(Touchable.disabled);
		final Label bindLbl = truncate("-", isScratch ? theme.normal : baseStyle);
		bindLbl.setAlignment(Align.center);
		bindLbl.setTouchable(Touchable.disabled);

		tile.add(titleLbl).growX().minWidth(0f).row();
		tile.add(bindLbl).growX().minWidth(0f);

		tile.addListener(new ClickListener() {
			@Override
			public void clicked(InputEvent event, float x, float y) {
				if (kc.isCapturingKey() && kc.getSelectedRow() == rowIndex) {
					kc.cancelCapture();
				} else {
					kc.startCapture(rowIndex, KeyConfigMenuController.DeviceSlot.ALL);
				}
				controller.markDirty();
			}
		});
		return new KeyTileRef(rowIndex, tile, titleLbl, bindLbl, isBlack, isScratch, isUtility);
	}

	private void updateKeyTileVisual(KeyTileRef ref, KeyConfigMenuController.KeyItem item) {
		final boolean waiting = item.waiting();
		final boolean selected = item.selected();
		if (waiting) {
			ref.root().setBackground(theme.banner);
			ref.titleLbl().setStyle(theme.hint);
			ref.bindLbl().setText("...");
			ref.bindLbl().setStyle(theme.hint);
			return;
		}
		final String summary = compactKeyBindingSummary(item);
		if (ref.isUtility()) {
			ref.root().setBackground(selected ? theme.selected : theme.subCardBg);
			ref.titleLbl().setStyle(selected ? theme.emphasis : theme.secondary);
			ref.bindLbl().setText(summary);
			ref.bindLbl().setStyle(selected ? theme.accent : (isBindingAssigned(summary) ? theme.normal : theme.faint));
		} else if (ref.isScratch()) {
			ref.root().setBackground(selected ? theme.numInputFocused : theme.keyCodeBoxInvalid);
			ref.titleLbl().setStyle(theme.error);
			ref.bindLbl().setText(summary);
			ref.bindLbl().setStyle(selected ? theme.accent : (isBindingAssigned(summary) ? theme.normal : theme.faint));
		} else if (ref.isBlack()) {
			ref.root().setBackground(selected ? theme.keyBlackLockedPad : theme.keyBlackPad);
			ref.titleLbl().setStyle(theme.blackKey);
			ref.bindLbl().setText(summary);
			ref.bindLbl().setStyle(theme.blackKey);
		} else {
			ref.root().setBackground(selected ? theme.keyWhiteLockedPad : theme.keyWhitePad);
			ref.titleLbl().setStyle(theme.whiteKey);
			ref.bindLbl().setText(summary);
			ref.bindLbl().setStyle(theme.whiteKey);
		}
	}

	private void buildKeyConfigShortcutsTab(
			Table content, KeyConfigMenuController kc, float contentW, boolean compact) {
		final float btnH = compact ? 24f : 26f;
		if (compact) {
			final Table tabCard = new Table();
			tabCard.setBackground(theme.cardBg);
			tabCard.pad(6f, 8f, 6f, 8f);
			tabCard.add(buildCompactKeyConfigTabBar(kc)).growX().height(30f);
			content.add(tabCard).growX().minWidth(0f).row();
		}

		final Table scCard = new Table();
		scCard.setBackground(theme.cardBg);
		scCard.pad(compact ? 8f : 12f, compact ? 8f : 14f, compact ? 8f : 12f, compact ? 8f : 14f);

		final TextButton resetAllBtn = button(MenuI18n.t("kc.ui.resetAll"), theme.danger, () -> {
			kc.resetAllShortcuts();
			controller.markDirty();
		}, true);
		resetAllBtn.setName("KC_SHORTCUTS_RESET_ALL");
		resetAllBtn.getLabel().setEllipsis(true);
		resetAllBtn.getLabelCell().minWidth(0f);
		addCardHeader(scCard, MenuI18n.t("kc.ui.shortcutsTitle"), resetAllBtn);

		final List<KeyConfigMenuController.ShortcutRow> initialRows = kc.getShortcutRows();
		final List<ShortcutRowRef> refs = new ArrayList<>(initialRows.size());
		for (int i = 0; i < initialRows.size(); i++) {
			if (i > 0) addHairline(scCard);
			final KeyConfigMenuController.ShortcutRow initial = initialRows.get(i);
			final int scIdx = initial.index();
			final Table row = new Table();
			row.setBackground(theme.row);
			row.pad(compact ? 5f : 6f, 6f, compact ? 5f : 6f, 6f);

			final Label lbl = truncate(initial.label(), theme.normal);
			final Table scopePill = theme.badge(initial.scopeText(), theme.secondary, theme.tagNeutral);
			final Label bindLbl = truncate(initial.bindingText(), theme.accent);
			bindLbl.setAlignment(Align.center);
			final Table bindPill = new Table();
			bindPill.setBackground(theme.capsuleBg);
			bindPill.pad(2f, 8f, 2f, 8f);
			bindPill.add(bindLbl).growX().minWidth(0f);
			bindPill.setTouchable(Touchable.disabled);

			final TextButton bindBtn = button(MenuI18n.t("kc.ui.bind"), theme.focusAction, () -> {
				if (kc.isCapturingShortcut() && kc.getSelectedShortcutIndex() == scIdx) {
					kc.cancelCapture();
				} else {
					kc.startShortcutCapture(scIdx);
				}
				controller.markDirty();
			}, true);
			bindBtn.setName("KC_SC_BIND_" + scIdx);
			bindBtn.getLabel().setEllipsis(true);
			bindBtn.getLabelCell().minWidth(0f);

			final TextButton disableBtn = button(MenuI18n.t("kc.ui.disable"), theme.quiet, () -> {
				kc.disableShortcut(scIdx);
				controller.markDirty();
			}, true);
			disableBtn.setName("KC_SC_DISABLE_" + scIdx);
			disableBtn.getLabel().setEllipsis(true);
			disableBtn.getLabelCell().minWidth(0f);

			final TextButton defaultBtn = button(MenuI18n.t("kc.ui.defaultBtn"), theme.quiet, () -> {
				kc.restoreShortcutDefault(scIdx);
				controller.markDirty();
			}, true);
			defaultBtn.setName("KC_SC_DEFAULT_" + scIdx);
			defaultBtn.getLabel().setEllipsis(true);
			defaultBtn.getLabelCell().minWidth(0f);

			if (compact) {
				final Table topLine = new Table();
				topLine.left();
				topLine.add(lbl).growX().minWidth(0f).left().padRight(6f);
				topLine.add(scopePill).right();
				final Table botLine = new Table();
				botLine.left();
				botLine.add(bindPill).growX().minWidth(56f).height(btnH - 2f).padRight(5f);
				botLine.add(bindBtn).minWidth(48f).height(btnH).padRight(4f);
				botLine.add(disableBtn).minWidth(48f).height(btnH).padRight(4f);
				botLine.add(defaultBtn).minWidth(52f).height(btnH).right();
				row.add(topLine).growX().minWidth(0f).padBottom(4f).row();
				row.add(botLine).growX().minWidth(0f);
			} else {
				row.add(lbl).growX().minWidth(0f).left().padRight(6f);
				row.add(scopePill).padRight(8f);
				row.add(bindPill).width(126f).height(btnH - 2f).padRight(8f);
				row.add(bindBtn).minWidth(56f).height(btnH).padRight(4f);
				row.add(disableBtn).minWidth(58f).height(btnH).padRight(4f);
				row.add(defaultBtn).minWidth(60f).height(btnH).right();
			}
			scCard.add(row).growX().minWidth(0f).row();
			refs.add(new ShortcutRowRef(scIdx, row, lbl, bindPill, bindLbl, bindBtn));
		}
		content.add(scCard).growX().minWidth(0f).row();

		inPlaceUpdaters.add(() -> {
			final List<KeyConfigMenuController.ShortcutRow> live = kc.getShortcutRows();
			for (int i = 0; i < refs.size() && i < live.size(); i++) {
				final ShortcutRowRef ref = refs.get(i);
				final KeyConfigMenuController.ShortcutRow sr = live.get(i);
				ref.row().setBackground(sr.selected() ? theme.selected : theme.row);
				ref.labelLbl().setStyle(sr.selected() ? theme.emphasis : theme.normal);
				if (sr.capturing()) {
					ref.bindPill().setBackground(theme.capsuleWarn);
					ref.bindLbl().setText("...");
					ref.bindLbl().setStyle(theme.hint);
					ref.bindBtn().setText(MenuI18n.t("kc.ui.cancel"));
					ref.bindBtn().setStyle(theme.primarySmall);
				} else {
					ref.bindPill().setBackground(theme.capsuleBg);
					ref.bindLbl().setText(sr.bindingText());
					ref.bindLbl().setStyle(isBindingAssigned(sr.bindingText()) ? theme.accent : theme.faint);
					ref.bindBtn().setText(MenuI18n.t("kc.ui.bind"));
					ref.bindBtn().setStyle(theme.focusAction);
				}
			}
		});
	}

	private static String shortKeyTileLabel(String label) {
		if (label == null) return "";
		String s = label;
		if (s.startsWith("1P-") || s.startsWith("2P-")) {
			s = s.substring(3);
		}
		if (s.endsWith(" KEY")) {
			s = s.substring(0, s.length() - 4);
		}
		if ("FUNCTION".equals(s)) return "FUNC";
		if ("WHEEL-UP".equals(s)) return "W-UP";
		if ("WHEEL-DOWN".equals(s)) return "W-DN";
		return s;
	}

	private static String readSlotText(KeyConfigMenuController.KeyItem item, KeyConfigMenuController.DeviceSlot slot) {
		return switch (slot) {
			case KEYBOARD -> item.keyboardText();
			case CONTROLLER_1 -> item.controller1Text();
			case CONTROLLER_2 -> item.controller2Text();
			case MIDI -> item.midiText();
			default -> "-";
		};
	}

	private static boolean isBindingAssigned(String text) {
		return text != null && !text.isBlank() && !"-".equals(text.trim()) && !"---".equals(text.trim())
				&& !"NONE".equalsIgnoreCase(text.trim()) && !"DISABLED".equalsIgnoreCase(text.trim());
	}

	private static String compactKeyBindingSummary(KeyConfigMenuController.KeyItem item) {
		final String kb = item.keyboardText();
		final String c1 = item.controller1Text();
		final String c2 = item.controller2Text();
		final String midi = item.midiText();
		final boolean hasKb = isBindingAssigned(kb);
		final boolean hasC1 = isBindingAssigned(c1);
		final boolean hasC2 = isBindingAssigned(c2);
		final boolean hasMidi = isBindingAssigned(midi);
		if (hasKb && hasC1) {
			return kb + "/" + c1;
		}
		if (hasKb) return kb;
		if (hasC1) return c1;
		if (hasC2) return c2;
		if (hasMidi) return midi;
		return "-";
	}

	// ---- Shared Card & Button Helpers ----------------------------------------------------------

	private static String stripLeadingBullet(String text) {
		if (text == null || text.isEmpty()) {
			return "";
		}
		int i = 0;
		while (i < text.length()) {
			final char c = text.charAt(i);
			if (Character.isWhitespace(c) || c == '\u00B7' || c == '\u2022') {
				i++;
			} else {
				break;
			}
		}
		return text.substring(i);
	}

	private void addCardHeader(Table card, String title, Actor rightAccessory) {
		final Table head = new Table();
		head.left();
		head.add(truncate(title, theme.kicker)).growX().minWidth(0f).left();
		if (rightAccessory != null) {
			head.add(rightAccessory).padLeft(8f).right();
		}
		card.add(head).growX().minWidth(0f).padBottom(6f).row();
		addHairline(card);
	}

	private void addHairline(Table card) {
		final Image rule = new Image(divider);
		rule.setTouchable(Touchable.disabled);
		card.add(rule).growX().height(1f).padTop(2f).padBottom(2f).row();
	}

	private Mode activeDisplayMode(InGameMenuController.View view) {
		if (view == InGameMenuController.View.KEY_CONFIG && controller.getKeyConfigMenuController() != null) {
			return controller.getKeyConfigMenuController().getActiveMode();
		}
		if (view == InGameMenuController.View.PLAY_SETTINGS) {
			return controller.getActiveMode();
		}
		final RandomTrainerMenuController rt = controller.getRandomTrainerMenuController();
		return rt != null ? rt.getActiveMode() : controller.getActiveMode();
	}

	private static String modeLabel(Mode mode) {
		if (mode == null) return "SP 7K";
		return switch (mode) {
			case BEAT_5K -> "5K";
			case BEAT_7K -> "SP 7K";
			case BEAT_10K -> "10K";
			case BEAT_14K -> "DP 14K";
			case POPN_5K -> "PMS 5K";
			case POPN_9K -> "PMS 9K";
			case KEYBOARD_24K -> "24K";
			case KEYBOARD_24K_DOUBLE -> "48K";
		};
	}

	private TextButton symbolButton(Symbol symbol, String name, Runnable action) {
		final TextButton button = button("", theme.miniIconBtn, action, true);
		button.setName(name);
		button.clearChildren();
		button.add(theme.icon(symbol, theme.cText)).size(16f);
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
		MenuWidgets.cancelAllNumericEdits();
		onNumericEditStateChanged(false);
		MenuWidgets.resetSliderDrags();
		MenuWidgets.resetKeyDrags();
		activeKeyDeck = null;
		stage.dispose();
		if (darkTheme != null) {
			darkTheme.dispose();
		}
	}
}
