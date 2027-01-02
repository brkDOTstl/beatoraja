package bms.player.beatoraja.menu;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.InputProcessor;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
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
import com.badlogic.gdx.scenes.scene2d.ui.WidgetGroup;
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
import bms.player.beatoraja.PlayerConfig;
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
			boolean kcMirrorView,
			boolean kcHasConflict,
			boolean kcHasPendingEmptySlot,
			boolean kcHasPendingDeleteSlot,
			InGameMenuController.PlaySettingsPage playPage,
			PlaySettingKey sourcePopoverKey,
			boolean rootQuickSpeed,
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
				boolean kcMirrorView,
				boolean kcHasConflict,
				boolean kcHasPendingEmptySlot,
				boolean kcHasPendingDeleteSlot,
				InGameMenuController.PlaySettingsPage playPage,
				PlaySettingKey sourcePopoverKey,
				boolean rootQuickSpeed,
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
					&& this.kcMirrorView == kcMirrorView
					&& this.kcHasConflict == kcHasConflict
					&& this.kcHasPendingEmptySlot == kcHasPendingEmptySlot
					&& this.kcHasPendingDeleteSlot == kcHasPendingDeleteSlot
					&& this.playPage == playPage
					&& this.sourcePopoverKey == sourcePopoverKey
					&& this.rootQuickSpeed == rootQuickSpeed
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

	private record PendingDeleteSlotContext(String playerId, Mode mode, PlaySide side, int slotIndex) {
		boolean matches(String curPlayerId, Mode curMode, PlaySide curSide, int curSlotIndex) {
			return Objects.equals(playerId, curPlayerId)
					&& mode == curMode
					&& side == curSide
					&& slotIndex == curSlotIndex;
		}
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
	private TextButton.TextButtonStyle sourcePillWarn;
	private final Table centeredWrapper;
	private final SkinSettingsPanel skinSettingsPanel;

	private final Matrix4 hudProjection = new Matrix4();
	private final Vector2 tmpScrollCoords = new Vector2();

	private final List<Runnable> inPlaceUpdaters = new ArrayList<>();
	private ScrollPane activeScrollPane;
	private Table activeContentTable;
	private Table warningBanner;
	private Cell<Table> warningBannerCell;
	private Table statusCapsule;
	private Label statusCapsuleLabel;
	private boolean hideIdleStatusCapsule;
	private int lastKeyConfigOnlineMask = -1;
	private long lastKeyConfigLivePressMask;
	private PendingDeleteSlotContext pendingDeleteProfileSlot;
	private boolean deviceTools;
	private KeyConfigMenuController.DeviceSlot deviceTab = KeyConfigMenuController.DeviceSlot.KEYBOARD;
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
	private MainState lastPersistentDrawerScreen;
	private int lastViewportWidth;
	private int lastViewportHeight;
	private float activeViewportScale = 1f;
	private boolean lastDraggableViewportMode;
	private boolean disposed;

	public InGameMenuOverlay(MainController main, InGameMenuController controller) {
		this.main = Objects.requireNonNull(main, "main");
		this.controller = Objects.requireNonNull(controller, "controller");
		MenuI18n.syncActive(controller.getEffectiveUiLanguage());
		stage = new Stage(new ScreenViewport());
		stage.addCaptureListener(new InputListener() {
			@Override
			public boolean keyDown(InputEvent event, int keycode) {
				if (keycode == Input.Keys.ESCAPE && consumeTransientEscape()) {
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
		centeredWrapper.setRound(false);
		centeredWrapper.setVisible(false);
		stage.addActor(centeredWrapper);
		applyActiveTheme(controller.isLightMenuTheme());
		skinSettingsPanel = new SkinSettingsPanel(controller.getSkinSettingsController(), theme, () -> {
			if (main.isPersistentSkinDrawerActive()
					&& (main.getInGameMenuState() == null || !main.getInGameMenuState().isOpen())) {
				main.toggleInGameMenu();
				return;
			}
			controller.handleBackAction();
			rebuildIfNeeded(true);
		}, this::closeSkinSettingsPanelAndMenu);
		skinSettingsPanel.setNumericEditStateListener(this::onNumericEditStateChanged);
		skinSettingsPanel.setScaleCallbacks(this::onSkinPanelLiveScale, this::onSkinPanelScaleCommitted);
		Actor panel = skinSettingsPanel.getRootActor();
		panel.setVisible(false);
		stage.addActor(panel);
	}

	private void closeSkinSettingsPanelAndMenu() {
		if (main.isPersistentSkinDrawerActive()) {
			main.setPersistentSkinDrawerActive(false);
		} else if (skinSettingsPanel != null) {
			skinSettingsPanel.onPanelClosed();
			skinSettingsPanel.getRootActor().setVisible(false);
		}
		if (main.getInGameMenuState() != null && main.getInGameMenuState().isOpen()) {
			controller.closeMenu();
		}
	}

	private void applyActiveTheme(boolean light) {
		final MenuTheme next = light ? lightTheme : darkTheme;
		if (this.theme == next && dim != null) {
			return;
		}
		this.theme = next;
		this.dim = theme.dimDrawable;
		this.divider = theme.hairlineBg;
		this.activeStrip = theme.round(5, theme.cAccentSoft);
		this.transparent = theme.transparentDrawable;
		this.leaveRow = theme.leaveRow;
		this.focusedRow = theme.focusRow;
		this.focusedRowCompact = theme.focusRowCompact;
		this.focusedLeave = theme.focusedLeave;
		this.sourcePillWarn = new TextButton.TextButtonStyle(
				theme.tagRestart, theme.capsuleWarn, null, theme.small);
		this.sourcePillWarn.over = theme.capsuleWarn;
		this.sourcePillWarn.fontColor = theme.cGold;
		this.sourcePillWarn.overFontColor = theme.cGold;
		this.sourcePillWarn.downFontColor = theme.cGold;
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

	/**
	 * Peels strictly one transient overlay popup on ESC (active key drag, open SkinSettings
	 * dropdown popover, or pending KeyConfig empty-slot prompt) before the host closes a layer.
	 */
	public boolean consumeTransientEscape() {
		if (closeHeaderPopup()) return true;
		if (cancelActiveKeyDrag()) {
			return true;
		}
		if (skinSettingsPanel != null && skinSettingsPanel.isDropdownOpen()) {
			return skinSettingsPanel.closeDropdown();
		}
		if (controller.getCurrentView() == InGameMenuController.View.KEY_CONFIG
				&& pendingDeleteProfileSlot != null) {
			pendingDeleteProfileSlot = null;
			controller.markDirty();
			return true;
		}
		if (controller.getCurrentView() == InGameMenuController.View.KEY_CONFIG
				&& controller.getKeyConfigMenuController() != null
				&& controller.getKeyConfigMenuController().getPendingEmptyProfileSlot() >= 0) {
			controller.getKeyConfigMenuController().clearPendingEmptyProfileSlot();
			controller.markDirty();
			return true;
		}
		return false;
	}

	public SkinSettingsPanel skinSettingsPanel() {
		return skinSettingsPanel;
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
		// Recipe E (msyh.ttc + AutoSlight + gamma=1.0 + renderCount=1 + prewarm + physical-pixel snap)
		// for body/small, paired with Recipe G (msyhbd.ttc) strictly for headings and emphasized buttons.
		final BitmapFont body = CrispMenuFont.create(face, 16, fallbacks, effectiveScale, false);
		final BitmapFont headline = CrispMenuFont.create(face, 22, fallbacks, Math.max(2.75f, effectiveScale), true);
		final BitmapFont small = CrispMenuFont.create(face, 13, fallbacks, effectiveScale, false);
		final BitmapFont bodyBold = CrispMenuFont.create(face, 16, fallbacks, effectiveScale, true);
		final BitmapFont smallBold = CrispMenuFont.create(face, 13, fallbacks, effectiveScale, true);
		final MenuTheme result = new MenuTheme(body, headline, small, bodyBold, smallBold, mode, effectiveScale);
		result.latin = CrispMenuFont.latin(face, effectiveScale);
		return result;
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

	private float targetStageScale(int logicalW, int logicalH, boolean draggable) {
		if (draggable) {
			return FloatingPanelLayout.effectiveScale(
					logicalW, logicalH, controller.getSkinSettingsController().getPanelScale());
		}
		final int physicalWidth = Math.max(logicalW, lastBackBufferWidth);
		final int physicalHeight = Math.max(logicalH, lastBackBufferHeight);
		final float ratio = menuFraction(physicalWidth, physicalHeight, controller.getMenuWidthMode());
		final float designWidth = physicalWidth >= 2400 ? 1320f : 1390f;
		return Math.max(1f, Math.min(logicalW * ratio / designWidth, logicalH / 695f));
	}

	private float targetRasterScale(int logicalW, int logicalH, int backBufferW, int backBufferH, boolean draggable) {
		return Math.max(1f, Math.min(3.5f,
				targetStageScale(logicalW, logicalH, draggable)
						* framebufferDensity(logicalW, logicalH, backBufferW, backBufferH)));
	}

	private void onSkinPanelLiveScale(float liveEffScale) {
		if (disposed || Gdx.graphics == null) {
			return;
		}
		final int w = Gdx.graphics.getWidth();
		final int h = Gdx.graphics.getHeight();
		if (w <= 0 || h <= 0) {
			return;
		}
		final float clamped = Math.max(0.5f, Math.min(4f, liveEffScale));
		final ScreenViewport viewport = (ScreenViewport) stage.getViewport();
		viewport.setUnitsPerPixel(1f / clamped);
		viewport.update(w, h, true);
		activeViewportScale = clamped;
	}

	private void onSkinPanelScaleCommitted() {
		if (disposed || Gdx.graphics == null) {
			return;
		}
		final int w = Gdx.graphics.getWidth();
		final int h = Gdx.graphics.getHeight();
		final int bbW = Gdx.graphics.getBackBufferWidth();
		final int bbH = Gdx.graphics.getBackBufferHeight();
		if (w <= 0 || h <= 0) {
			return;
		}
		final boolean draggable = main.getInGameMenuState() != null && main.getInGameMenuState().isDraggablePanelActive();
		final boolean rebaked = syncViewportAndTheme(w, h, bbW, bbH, draggable, true);
		if (rebaked && draggable) {
			skinSettingsPanel.rebuild();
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
		final boolean draggable = main.getInGameMenuState() != null && main.getInGameMenuState().isDraggablePanelActive();
		return ensureThemeForTargetScale(w, h, bbW, bbH, targetRasterScale(w, h, bbW, bbH, draggable));
	}

	private boolean ensureThemeForTargetScale(int w, int h, int bbW, int bbH, float nextScale) {
		if (disposed || w <= 0 || h <= 0) {
			return false;
		}
		lastBackBufferWidth = bbW;
		lastBackBufferHeight = bbH;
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
		warningBanner = null;
		warningBannerCell = null;
		statusCapsule = null;
		statusCapsuleLabel = null;
		hideIdleStatusCapsule = false;
		lastKeyConfigOnlineMask = -1;
		lastKeyConfigLivePressMask = 0L;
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

	private boolean syncViewportAndTheme(int width, int height, int bbW, int bbH,
			boolean draggable, boolean allowThemeRebake) {
		if (disposed || width <= 0 || height <= 0) {
			return false;
		}
		lastViewportWidth = width;
		lastViewportHeight = height;
		lastBackBufferWidth = bbW;
		lastBackBufferHeight = bbH;
		lastDraggableViewportMode = draggable;
		final float stageScale = targetStageScale(width, height, draggable);
		final float rasterScale = targetRasterScale(width, height, bbW, bbH, draggable);
		final boolean rebaked = allowThemeRebake && ensureThemeForTargetScale(width, height, bbW, bbH, rasterScale);
		final ScreenViewport viewport = (ScreenViewport) stage.getViewport();
		viewport.setUnitsPerPixel(1f / stageScale);
		viewport.update(width, height, true);
		activeViewportScale = stageScale;
		return rebaked;
	}

	public Stage stage() {
		return stage;
	}

	public void resize(int width, int height) {
		if (disposed || width <= 0 || height <= 0) {
			return;
		}
		final int bbW = Gdx.graphics != null ? Gdx.graphics.getBackBufferWidth() : width;
		final int bbH = Gdx.graphics != null ? Gdx.graphics.getBackBufferHeight() : height;
		final boolean draggable = (main.getInGameMenuState() != null && main.getInGameMenuState().isDraggablePanelActive())
				|| main.isPersistentSkinDrawerVisibleOnCurrentState();
		syncViewportAndTheme(width, height, bbW, bbH, draggable, !skinSettingsPanel.isCornerScaling());
		final ScreenViewport viewport = (ScreenViewport) stage.getViewport();
		skinSettingsPanel.clampToViewport(viewport.getWorldWidth(), viewport.getWorldHeight());
		controller.markDirty();
	}

	public void draw() {
		if (disposed || Gdx.graphics == null) {
			return;
		}
		final InGameMenuState menuState = main.getInGameMenuState();
		if (menuState == null || !menuState.isOpen()) {
			closeHeaderPopup();
			if (!main.isPersistentSkinDrawerActive()) {
				final Actor skinActor = skinSettingsPanel.getRootActor();
				if (skinActor != null && skinActor.isVisible()) {
					skinSettingsPanel.onPanelClosed();
					skinActor.setVisible(false);
				}
			}
			return;
		}
		final int w = Gdx.graphics.getWidth();
		final int h = Gdx.graphics.getHeight();
		final int bbW = Gdx.graphics.getBackBufferWidth();
		final int bbH = Gdx.graphics.getBackBufferHeight();
		if (w <= 0 || h <= 0) {
			return;
		}
		final boolean draggableNow = menuState.isDraggablePanelActive();
		final float expectedScale = targetStageScale(w, h, draggableNow);
		if (w != lastViewportWidth || h != lastViewportHeight
				|| bbW != lastBackBufferWidth || bbH != lastBackBufferHeight
				|| draggableNow != lastDraggableViewportMode
				|| (!skinSettingsPanel.isCornerScaling() && Math.abs(expectedScale - activeViewportScale) > 0.002f)) {
			syncViewportAndTheme(w, h, bbW, bbH, draggableNow, !skinSettingsPanel.isCornerScaling());
			final ScreenViewport viewport = (ScreenViewport) stage.getViewport();
			if (draggableNow) {
				skinSettingsPanel.clampToViewport(viewport.getWorldWidth(), viewport.getWorldHeight());
			}
			controller.markDirty();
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
		menuState.setTextInputActive(laneEntry != null || MenuWidgets.isAnyNumericEditing() || isKeyConfigCapturing());
		rebuildIfNeeded(false);
		if (controller.getCurrentView() == InGameMenuController.View.KEY_CONFIG) {
			final KeyConfigMenuController kc = controller.getKeyConfigMenuController();
			if (kc != null) {
				final int curMask = computeKeyConfigOnlineMask(kc);
				final long livePressMask = computeKeyConfigLivePressMask(kc);
				if (curMask != lastKeyConfigOnlineMask || livePressMask != lastKeyConfigLivePressMask) {
					lastKeyConfigOnlineMask = curMask;
					lastKeyConfigLivePressMask = livePressMask;
					refreshInPlace(false);
				}
			}
		} else {
			lastKeyConfigOnlineMask = -1;
			lastKeyConfigLivePressMask = 0L;
		}
		stage.getViewport().apply();
		stage.act(Math.min(Gdx.graphics.getDeltaTime(), 1f / 30f));
		if (!draggableNow) {
			drawFrost(bbW, bbH);
			centeredWrapper.setBackground(skipFrost ? theme.panel : null);
		}
		stage.draw();
	}

	private static final List<String> GAUGE_LABELS = List.of("ASSIST EASY", "EASY", "NORMAL", "HARD", "EX-HARD", "HAZARD");
	private static final long FLASH_NANOS = 150_000_000L;
	private long flashStart;
	private float shellFraction = 1f;
	private FrameBuffer frost;
	private ShaderProgram frostShader;
	private ShaderProgram ringShader;
	private boolean skipFrost, skipRingShader;
	private long lastFrostFrame = Long.MIN_VALUE;
	private long frostStart;
	private static final String MENU_VERTEX = """
			attribute vec4 a_position;
			attribute vec4 a_color;
			attribute vec2 a_texCoord0;
			uniform mat4 u_projTrans;
			varying vec2 uv;
			varying vec4 tint;
			void main() {
				uv = a_texCoord0;
				tint = a_color;
				gl_Position = u_projTrans * a_position;
			}
			""";
	private static final String BLUR_FRAGMENT = """
			varying vec2 uv;
			varying vec4 tint;
			uniform sampler2D u_texture;
			uniform vec2 axis;
			void main() {
				// Linear sampling folds each adjacent tap pair into one texture fetch.
				vec3 value = texture2D(u_texture,uv).rgb * .227027;
				value += (texture2D(u_texture,uv+axis*1.384615).rgb +
				          texture2D(u_texture,uv-axis*1.384615).rgb) * .316216;
				value += (texture2D(u_texture,uv+axis*3.230769).rgb +
				          texture2D(u_texture,uv-axis*3.230769).rgb) * .070270;
				gl_FragColor = vec4(value,1.) * tint;
			}
			""";
	private static final String GLASS_FRAGMENT = """
			varying vec2 uv;
			varying vec4 tint;
			uniform sampler2D u_texture;
			uniform float halfWidth;
			uniform float reveal;
			uniform float paper;
			void main() {
				float x = abs(uv.x - .5);
				// Spread the entire transition across the outside margin. The workspace
				// and its typography never receive a second, translucent copy of the game.
				float edge = smoothstep(max(0., halfWidth - .012), .5, x);
				vec3 base = mix(vec3(.051,.051,.055),vec3(.966,.960,.943),paper);
				vec3 blur = texture2D(u_texture, uv).rgb;
				float l = dot(blur, vec3(.2126,.7152,.0722));
				blur = mix(vec3(l),blur,.64);
				float fill = mix(1., mix(.44,.36,paper),edge);
				gl_FragColor = vec4(mix(blur,base,fill),1. - edge * (1. - reveal)) * tint;
			}
			""";
	private static final String RING_FRAGMENT = """
			varying vec2 uv;
			varying vec4 tint;
			uniform sampler2D u_texture;
			uniform vec2 whiteUv;
			uniform float travel;
			uniform float flash;
			uniform float feather;
			void main() {
				vec2 p = uv * 2. - 1.;
				float rad = length(p);
				float d = abs(rad - .68 - flash*.052);
				float a = fract(atan(p.x,p.y) * .159154943 + 1.);
				float line = 1.-smoothstep(.017-feather,.017+feather,d);
				float filled = 1.-smoothstep(travel-.002,travel+.002,a);
				float tail = exp(-fract(travel - a + 1.) * 10.);
				float tip = length(p - vec2(sin(travel*6.283185),cos(travel*6.283185))*.68);
				float glow = exp(-d * 24.)*(.13+.46*tail) + exp(-tip*23.)*.92;
				vec3 hue = mix(vec3(1.),vec3(1.,.135,.085),smoothstep(.72,.99,travel));
				float alpha = line*(.16+.84*filled)+glow+flash*exp(-d*9.);
				gl_FragColor = vec4(hue, min(1.,alpha)) * tint * texture2D(u_texture,whiteUv);
			}
			""";

	private static ShaderProgram menuShader(String fragment) {
		ShaderProgram program = new ShaderProgram(MENU_VERTEX, fragment);
		if (!program.isCompiled()) {
			String log = program.getLog();
			program.dispose();
			throw new IllegalStateException(log);
		}
		return program;
	}

	private FrameBuffer blurBuffer;
	private ShaderProgram blurShader;

	private void blurPass(Batch batch, FrameBuffer from, FrameBuffer to, float dx, float dy) {
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, to.getFramebufferHandle());
		batch.begin();
		try {
			blurShader.setUniformf("axis", dx, dy);
			batch.draw(from.getColorBufferTexture(), 0f, 0f, from.getWidth(), from.getHeight(), 0f, 0f, 1f, 1f);
		} finally {
			batch.end();
		}
	}

	/** Only two reduced-size render targets, reused across frames and reallocated on resize. */
	private void drawFrost(int w, int h) {
		if (skipFrost || w < 2 || h < 2) return;
		if (!GL.getCapabilities().OpenGL30 || GL11.glGetInteger(GL13.GL_SAMPLES) > 1) {
			skipFrost = true;
			return;
		}
		final int source = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
		final int readTarget = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
		final int tw = Math.max(2, w / 5), th = Math.max(2, h / 5);
		final Batch batch = stage.getBatch();
		final ShaderProgram saved = batch.getShader();
		try {
			if (frostShader == null) frostShader = menuShader(GLASS_FRAGMENT);
			if (blurShader == null) blurShader = menuShader(BLUR_FRAGMENT);
			if (frost == null || frost.getWidth() != tw || frost.getHeight() != th) {
				if (frost != null) frost.dispose();
				if (blurBuffer != null) blurBuffer.dispose();
				frost = blurBuffer = null;
				frost = new FrameBuffer(Pixmap.Format.RGBA8888, tw, th, false);
				blurBuffer = new FrameBuffer(Pixmap.Format.RGBA8888, tw, th, false);
				frost.getColorBufferTexture().setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
				blurBuffer.getColorBufferTexture().setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
			}
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, source);
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, frost.getFramebufferHandle());
			GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, tw, th, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
			GL11.glViewport(0, 0, tw, th);
			batch.setColor(Color.WHITE);
			batch.setProjectionMatrix(hudProjection.setToOrtho2D(0, 0, tw, th));
			batch.setShader(blurShader);
			final int passes = w >= 2350 ? 2 : 1;
			for (int pass = 0; pass < passes; pass++) {
				final float step = pass == 0 ? 1f : 1.7f;
				blurPass(batch, frost, blurBuffer, step / tw, 0f);
				blurPass(batch, blurBuffer, frost, 0f, step / th);
			}
		} catch (RuntimeException | LinkageError ex) {
			skipFrost = true;
			java.util.logging.Logger.getGlobal().warning("Menu blur unavailable: " + ex.getMessage());
			return;
		} finally {
			batch.setShader(saved);
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, source);
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readTarget);
			stage.getViewport().apply();
		}
		batch.setProjectionMatrix(hudProjection.setToOrtho2D(0, 0, w, h));
		batch.setShader(frostShader);
		batch.begin();
		try {
			final long frame = Gdx.graphics.getFrameId();
			final long now = System.nanoTime();
			if (lastFrostFrame == Long.MIN_VALUE || frame > lastFrostFrame + 1) frostStart = now;
			lastFrostFrame = frame;
			final float reveal = Math.min(1f, (now - frostStart) / 260_000_000f);
			frostShader.setUniformf("reveal", reveal * reveal * (3f - 2f * reveal));
			frostShader.setUniformf("halfWidth", shellFraction * .5f);
			frostShader.setUniformf("paper", theme.mode == MenuTheme.PaletteMode.LIGHT ? 1f : 0f);
			batch.draw(frost.getColorBufferTexture(), 0f, 0f, w, h, 0f, 0f, 1f, 1f);
		} finally {
			batch.end();
			batch.setShader(saved);
		}
	}

	/** Existing callers still supply the full hold fraction, including the configured tap interval. */
	public void drawEscAbortProgress(float progress, long abortDurationMs) {
		drawEscAbortProgress(progress, abortDurationMs, false);
	}

	public boolean isEscAbortFlashActive() {
		return flashStart != 0L && System.nanoTime() - flashStart < FLASH_NANOS;
	}

	public void drawEscAbortProgress(float progress, long abortDurationMs, boolean abortTriggered) {
		if (disposed || Gdx.graphics == null) return;
		final long now = System.nanoTime();
		if (abortTriggered) flashStart = now;
		final float flash = flashStart != 0L ? Math.max(0f, 1f - (float)(now - flashStart) / FLASH_NANOS) : 0f;
		final float tap = controller.getEscShortPressDuration();
		final float elapsed = Math.max(0f, progress * abortDurationMs - tap);
		if (flash == 0f && !(elapsed > 0f)) return;
		final float fraction = flash > 0 ? 1f : Math.min(1f, elapsed / Math.max(1f, abortDurationMs - tap));
		final float opacity = flash > 0f ? flash : Math.min(1f, elapsed / 80f);
		final int w = Gdx.graphics.getBackBufferWidth(), h = Gdx.graphics.getBackBufferHeight();
		if (w < 2 || h < 2) return;
		final float radius = Math.max(34f, Math.min(w, h) * .067f);
		if (!skipRingShader && ringShader == null) {
			try {
				ringShader = menuShader(RING_FRAGMENT);
			} catch (RuntimeException ex) {
				skipRingShader = true;
				java.util.logging.Logger.getGlobal().warning("ESC shader unavailable: " + ex.getMessage());
			}
		}
		final Batch batch = stage.getBatch();
		final ShaderProgram saved = batch.getShader();
		batch.setProjectionMatrix(hudProjection.setToOrtho2D(0, 0, w, h));
		if (ringShader != null) batch.setShader(ringShader);
		batch.begin();
		try {
			if (ringShader != null) {
				final var texel = theme.solid.getRegion();
				ringShader.setUniformf("whiteUv", (texel.getU() + texel.getU2()) * .5f, (texel.getV() + texel.getV2()) * .5f);
				ringShader.setUniformf("travel", fraction);
				ringShader.setUniformf("flash", flash);
				ringShader.setUniformf("feather", .8f / radius);
				batch.setColor(1f, 1f, 1f, opacity);
				batch.draw(theme.solid.getRegion().getTexture(), w*.5f-radius, h*.5f-radius,
						radius*2f, radius*2f, 0f, 0f, 1f, 1f);
			} else {
				final float red = Math.max(0, (fraction - .72f) / .28f);
				batch.setColor(1, 1 - red*.85f, 1 - red*.9f, opacity);
				for (int i = 0; i < 128 * fraction; i++) {
					float angle = (float)(Math.PI * i / 64);
					float d = radius * .045f;
					theme.circle.draw(batch, w*.5f + (float)Math.sin(angle)*radius*.68f - d*.5f,
							h*.5f + (float)Math.cos(angle)*radius*.68f - d*.5f, d, d);
				}
			}
		} finally {
			batch.setColor(Color.WHITE);
			batch.end();
			batch.setShader(saved);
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
			boolean kcMirrorView,
			boolean kcHasConflict,
			boolean kcHasPendingEmptySlot,
			boolean kcHasPendingDeleteSlot,
			InGameMenuController.PlaySettingsPage playPage,
			PlaySettingKey sourcePopoverKey,
			boolean rootQuickSpeed,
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
				kcMirrorView,
				kcHasConflict,
				kcHasPendingEmptySlot,
				kcHasPendingDeleteSlot,
				playPage,
				sourcePopoverKey,
				rootQuickSpeed,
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
			closeHeaderPopup();
			if (!main.isPersistentSkinDrawerActive()) {
				final Actor skinActor = skinSettingsPanel.getRootActor();
				if (skinActor != null && skinActor.isVisible()) {
					skinSettingsPanel.onPanelClosed();
					skinActor.setVisible(false);
				}
			}
			return;
		}
		final MenuI18n.UiLanguage uiLanguage = controller.getEffectiveUiLanguage();
		MenuI18n.syncActive(uiLanguage);
		final String menuLangPref = controller.getMenuLanguage();
		final boolean dirty = controller.consumeDirty();
		final boolean focusChanged = controller.consumeFocusChanged();

		if (laneEntry != null && !force && lastBuiltScreen == main.getCurrentState()) return;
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
		final boolean kcMirrorView = isKc && kc.isMirrorView();
		final boolean kcHasConflict = isKc && kc.hasActiveConflict();
		final boolean kcHasPendingEmptySlot = isKc && kc.getPendingEmptyProfileSlot() >= 0;
		if (pendingDeleteProfileSlot != null) {
			final boolean stillValid = isKc
					&& kc.getActiveTab() == KeyConfigMenuController.Tab.PLAY_KEYS
					&& kc.getPopulatedProfileSlotCount() > 1
					&& pendingDeleteProfileSlot.matches(
							controller.getActivePlayerId(),
							kc.getActiveMode(),
							kc.getActivePlaySide(),
							kc.getActiveProfileSlot());
			if (!stillValid) {
				pendingDeleteProfileSlot = null;
			}
		}
		final boolean kcHasPendingDeleteSlot = isKc && pendingDeleteProfileSlot != null;
		final InGameMenuController.PlaySettingsPage playPage = view == InGameMenuController.View.PLAY_SETTINGS
				? controller.getPlaySettingsPage() : null;
		final PlaySettingKey sourcePopoverKey = view == InGameMenuController.View.PLAY_SETTINGS
				? controller.getSourcePopoverKey() : null;
		final boolean rootQuickSpeed = view == InGameMenuController.View.ROOT && controller.isRootQuickSpeedOpen();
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
		final MenuInputMode inputMode = menuState.getInputMode();
		if (!isKc || kcTab != KeyConfigMenuController.Tab.PLAY_KEYS) deviceTools = false;
		final var trainerPage = isRt ? controller.getTrainerPage() : null;
		final boolean pageChanged = lastTrainerPage != trainerPage;
		if (pageChanged) force = true;
		final boolean draggable = menuState.isDraggablePanelActive();
		// The independent drawer hides the ESC shell even when the cached view is still ROOT.
		if (!draggable && !centeredWrapper.isVisible()) force = true;
		if (Gdx.graphics != null && Gdx.graphics.getWidth() > 0 && Gdx.graphics.getHeight() > 0
				&& !skinSettingsPanel.isCornerScaling()
				&& draggable != lastDraggableViewportMode) {
			syncViewportAndTheme(
					Gdx.graphics.getWidth(),
					Gdx.graphics.getHeight(),
					Gdx.graphics.getBackBufferWidth(),
					Gdx.graphics.getBackBufferHeight(),
					draggable,
					true);
		}
		final int stageW = Math.round(stage.getWidth());
		final int stageH = Math.round(stage.getHeight());
		final boolean lightTheme = controller.isLightMenuTheme();
		final String selectedModId = view == InGameMenuController.View.MODS ? controller.getSelectedModId() : null;
		final long modSessionEpoch = view == InGameMenuController.View.MODS ? controller.getModSessionEpoch() : 0L;
		final MainState currentScreen = main.getCurrentState();

		if (!force && !dirty && !focusChanged && lastStructuralKey != null
				&& lastBuiltScreen == currentScreen
				&& lastStructuralKey.matchesLightweight(
						view, sysTab, kcTab, kcModeLabel, kcHasCtrl2, kcMirrorView, kcHasConflict,
						kcHasPendingEmptySlot, kcHasPendingDeleteSlot,
						playPage, sourcePopoverKey, rootQuickSpeed,
						rtMode, rtSide, visualDeckSide, rtArr, rtScratch, rtGroup, rtLock,
						playMode, stageW, stageH, inputMode, draggable, lightTheme, uiLanguage, menuLangPref,
						selectedModId, modSessionEpoch)) {
			return;
		}

		final StructuralKey key = computeStructuralKey(
				view, sys, sysTab, kcTab, kcModeLabel, kcHasCtrl2, kcMirrorView, kcHasConflict,
				kcHasPendingEmptySlot, kcHasPendingDeleteSlot,
				playPage, sourcePopoverKey, rootQuickSpeed,
				rt, rtMode, rtSide, visualDeckSide, rtArr, rtScratch, rtGroup, rtLock,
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

		final boolean preserveScroll = !pageChanged && activeScrollPane != null
				&& lastStructuralKey != null
				&& !key.draggable()
				&& key.view() == lastStructuralKey.view()
				&& Objects.equals(key.systemTab(), lastStructuralKey.systemTab())
				&& Objects.equals(key.kcTab(), lastStructuralKey.kcTab())
				&& Objects.equals(key.kcModeLabel(), lastStructuralKey.kcModeLabel())
				&& Objects.equals(key.playPage(), lastStructuralKey.playPage())
				&& key.sourcePopoverKey() == lastStructuralKey.sourcePopoverKey()
				&& key.rootQuickSpeed() == lastStructuralKey.rootQuickSpeed()
				&& Objects.equals(key.rtMode(), lastStructuralKey.rtMode())
				&& Objects.equals(key.selectedModId(), lastStructuralKey.selectedModId());
		final float savedScrollY = preserveScroll ? activeScrollPane.getScrollY() : 0f;

		lastTrainerPage = trainerPage;
		final boolean enterPage = pageChanged || lastStructuralKey == null || lastStructuralKey.view() != key.view()
				|| lastStructuralKey.playPage() != key.playPage() || lastStructuralKey.systemTab() != key.systemTab()
				|| lastStructuralKey.kcTab() != key.kcTab();
		applyActiveTheme(key.lightTheme());
		lastStructuralKey = key;
		lastBuiltScreen = currentScreen;

		final Actor skinActor = skinSettingsPanel.getRootActor();
		if (key.draggable()) {
			final boolean enteringDraggable = skinActor == null || !skinActor.isVisible();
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
			warningBanner = null;
			warningBannerCell = null;
			statusCapsule = null;
			statusCapsuleLabel = null;
			lastKeyConfigOnlineMask = -1;
			lastWarningSnapshot = null;
			focusedScrollTarget = null;
			if (skinActor != null) {
				skinActor.setVisible(true);
				skinActor.toFront();
			}
			if (enteringDraggable) {
				skinSettingsPanel.onPanelOpened();
			}
			skinSettingsPanel.rebuild();
			skinSettingsPanel.clampToViewport(stage.getWidth(), stage.getHeight());
			return;
		}

		if (skinActor != null && skinActor.isVisible()) {
			if (main.isPersistentSkinDrawerActive()) {
				skinSettingsPanel.closeDropdown();
				skinActor.setVisible(false);
			} else {
				skinSettingsPanel.onPanelClosed();
				skinActor.setVisible(false);
			}
		} else if (skinActor != null) {
			skinActor.setVisible(false);
		}
		closeHeaderPopup();
		rebuildDualColumnShell(key, savedScrollY, focusChanged);
		if (enterPage && activeContentTable != null) {
			// Keep input hitboxes stationary during the page transition.
			activeContentTable.getColor().a = .72f;
			activeContentTable.addAction(com.badlogic.gdx.scenes.scene2d.actions.Actions.fadeIn(
					.14f, com.badlogic.gdx.math.Interpolation.fade));
		}
	}

	// ---- Persistent Cross-Stage Skin Edit Drawer Wiring ---------------------------------------

	public void onPersistentSkinDrawerActivated(boolean alreadyActive) {
		if (disposed) {
			return;
		}
		MenuWidgets.cancelAllNumericEdits();
		onNumericEditStateChanged(false);
		MenuWidgets.resetSliderDrags();
		MenuWidgets.resetKeyDrags();
		centeredWrapper.setVisible(false);
		if (!alreadyActive) controller.getSkinSettingsController().beginDrawerSession();
		MenuI18n.syncActive(controller.getEffectiveUiLanguage());
		applyActiveTheme(controller.isLightMenuTheme());
		if (Gdx.graphics != null && Gdx.graphics.getWidth() > 0 && Gdx.graphics.getHeight() > 0) {
			syncViewportAndTheme(
					Gdx.graphics.getWidth(),
					Gdx.graphics.getHeight(),
					Gdx.graphics.getBackBufferWidth(),
					Gdx.graphics.getBackBufferHeight(),
					true,
					!skinSettingsPanel.isCornerScaling());
		}
		final MainState current = main.getCurrentState();
		lastPersistentDrawerScreen = current;
		final Actor skinActor = skinSettingsPanel.getRootActor();
		if (current == null || !current.canSwitchSkinFromMenu()) {
			if (skinActor != null) {
				skinActor.setVisible(false);
			}
			return;
		}
		controller.getSkinSettingsController().refresh();
		if (skinActor != null) {
			skinActor.setVisible(true);
			skinActor.toFront();
		}
		if (!alreadyActive) {
			skinSettingsPanel.onPanelOpened();
		} else {
			skinSettingsPanel.expandDrawer();
		}
		skinSettingsPanel.rebuild();
		skinSettingsPanel.clampToViewport(stage.getWidth(), stage.getHeight());
	}

	public void onPersistentSkinDrawerDeactivated() {
		if (disposed) {
			return;
		}
		MenuWidgets.cancelAllNumericEdits();
		onNumericEditStateChanged(false);
		lastPersistentDrawerScreen = null;
		controller.getSkinSettingsController().endDrawerSession();
		skinSettingsPanel.closeDropdown();
		skinSettingsPanel.onPanelClosed();
		final Actor skinActor = skinSettingsPanel.getRootActor();
		if (skinActor != null) {
			skinActor.setVisible(false);
		}
	}

	public void onPersistentSkinStageChanged() {
		if (disposed || !main.isPersistentSkinDrawerActive()) {
			return;
		}
		MenuWidgets.cancelAllNumericEdits();
		onNumericEditStateChanged(false);
		skinSettingsPanel.closeDropdown();
		final MainState current = main.getCurrentState();
		lastPersistentDrawerScreen = current;
		final Actor skinActor = skinSettingsPanel.getRootActor();
		if (current == null || !current.canSwitchSkinFromMenu()) {
			if (skinActor != null) {
				skinActor.setVisible(false);
			}
			return;
		}
		MenuI18n.syncActive(controller.getEffectiveUiLanguage());
		applyActiveTheme(controller.isLightMenuTheme());
		controller.getSkinSettingsController().refresh();
		if (main.getInGameMenuState() == null || !main.getInGameMenuState().isOpen()) {
			centeredWrapper.setVisible(false);
			if (skinActor != null) {
				skinActor.setVisible(true);
				skinActor.toFront();
			}
		}
		skinSettingsPanel.rebuild();
		skinSettingsPanel.clampToViewport(stage.getWidth(), stage.getHeight());
	}

	public void drawPersistentSkinDrawer() {
		if (disposed || Gdx.graphics == null || !main.isPersistentSkinDrawerVisibleOnCurrentState()) {
			return;
		}
		final int w = Gdx.graphics.getWidth();
		final int h = Gdx.graphics.getHeight();
		final int bbW = Gdx.graphics.getBackBufferWidth();
		final int bbH = Gdx.graphics.getBackBufferHeight();
		if (w <= 0 || h <= 0) {
			return;
		}
		final float expectedScale = targetStageScale(w, h, true);
		if (w != lastViewportWidth || h != lastViewportHeight
				|| bbW != lastBackBufferWidth || bbH != lastBackBufferHeight
				|| !lastDraggableViewportMode
				|| (!skinSettingsPanel.isCornerScaling() && Math.abs(expectedScale - activeViewportScale) > 0.002f)) {
			syncViewportAndTheme(w, h, bbW, bbH, true, !skinSettingsPanel.isCornerScaling());
			final ScreenViewport viewport = (ScreenViewport) stage.getViewport();
			skinSettingsPanel.clampToViewport(viewport.getWorldWidth(), viewport.getWorldHeight());
		}
		MenuI18n.syncActive(controller.getEffectiveUiLanguage());
		applyActiveTheme(controller.isLightMenuTheme());
		centeredWrapper.setVisible(false);
		final MainState current = main.getCurrentState();
		final Actor skinActor = skinSettingsPanel.getRootActor();
		final boolean stageChanged = current != lastPersistentDrawerScreen;
		if (stageChanged) {
			onPersistentSkinStageChanged();
		} else if (skinActor != null && !skinActor.isVisible()) {
			skinActor.setVisible(true);
			skinActor.toFront();
			skinSettingsPanel.rebuild();
			skinSettingsPanel.clampToViewport(stage.getWidth(), stage.getHeight());
		}
		stage.getViewport().apply();
		stage.act(Math.min(Gdx.graphics.getDeltaTime(), 1f / 30f));
		stage.draw();
	}

	public boolean isPersistentSkinDrawerHit(int screenX, int screenY) {
		if (disposed || !main.isPersistentSkinDrawerVisibleOnCurrentState()) {
			return false;
		}
		if (skinSettingsPanel.isDropdownOpen()) {
			return true;
		}
		final Vector2 stageCoords = stage.screenToStageCoordinates(new Vector2(screenX, screenY));
		final Actor hit = stage.hit(stageCoords.x, stageCoords.y, true);
		return hit != null && hit != centeredWrapper && !hit.isDescendantOf(centeredWrapper);
	}

	public boolean isPersistentSkinDrawerExpanded() {
		return skinSettingsPanel != null && skinSettingsPanel.isDrawerExpanded();
	}

	public boolean isPersistentSkinDrawerNumericEditing() {
		return MenuWidgets.isAnyNumericEditing();
	}

	public boolean consumePersistentSkinDrawerEscape() {
		if (disposed || !main.isPersistentSkinDrawerVisibleOnCurrentState()) {
			return false;
		}
		if (skinSettingsPanel != null && skinSettingsPanel.isDropdownOpen()) {
			return skinSettingsPanel.closeDropdown();
		}
		if (MenuWidgets.isAnyNumericEditing()) {
			MenuWidgets.cancelAllNumericEdits();
			onNumericEditStateChanged(false);
			return true;
		}
		return false;
	}

	public InputProcessor createPersistentSkinDrawerInputFilter(
			BMSPlayerInputProcessor input,
			BooleanSupplier visibleSupplier,
			BooleanSupplier livePlaySupplier,
			BooleanSupplier replayOrAutoplaySupplier) {
		return createPersistentSkinDrawerInputFilter(
				input, visibleSupplier, livePlaySupplier, replayOrAutoplaySupplier, null);
	}

	public InputProcessor createPersistentSkinDrawerInputFilter(
			BMSPlayerInputProcessor input,
			BooleanSupplier visibleSupplier,
			BooleanSupplier livePlaySupplier,
			BooleanSupplier replayOrAutoplaySupplier,
			Runnable onEscapeConsumed) {
		return new PersistentSkinDrawerInputFilter(
				stage,
				input,
				visibleSupplier,
				this::isPersistentSkinDrawerHit,
				skinSettingsPanel::isDropdownOpen,
				MenuWidgets::isAnyNumericEditing,
				() -> {
					MenuWidgets.cancelAllNumericEdits();
					onNumericEditStateChanged(false);
				},
				onEscapeConsumed,
				livePlaySupplier,
				replayOrAutoplaySupplier);
	}

	@FunctionalInterface
	public interface ScreenHitTester {
		boolean isHit(int screenX, int screenY);
	}

	/**
	 * Non-blocking {@link InputProcessor} filter for the persistent cross-stage skin edit drawer.
	 *
	 * <p>NEVER calls {@code input.setOverlayInput(true)}. When collapsed, 100% of gameplay/select
	 * keyboard, controller, mouse clicks outside the right-edge handle, scroll, and ESC pass straight
	 * through. When expanded, only pointer/scroll events inside the drawer/handle/dropdown are
	 * consumed, and keyboard events are consumed strictly for active numeric text editing (still
	 * yielding active play lane keys in {@code STATE_PLAY} so LNs never drop) or closing an open
	 * dropdown on ESC.
	 */
	public static final class PersistentSkinDrawerInputFilter implements InputProcessor {
		private final InputProcessor drawerStage;
		private final BMSPlayerInputProcessor input;
		private final BooleanSupplier visibleSupplier;
		private final ScreenHitTester hitTester;
		private final BooleanSupplier dropdownOpenSupplier;
		private final BooleanSupplier numericEditingSupplier;
		private final Runnable onOutsideTouchDown;
		private final Runnable onEscapeConsumed;
		private final BooleanSupplier livePlaySupplier;
		private final BooleanSupplier replayOrAutoplaySupplier;
		private final Set<Integer> capturedPointers = new HashSet<>();
		private int lastPointerX = Integer.MIN_VALUE;
		private int lastPointerY = Integer.MIN_VALUE;
		private boolean suppressNextKeyTyped;

		public PersistentSkinDrawerInputFilter(
				InputProcessor drawerStage,
				BMSPlayerInputProcessor input,
				BooleanSupplier visibleSupplier,
				ScreenHitTester hitTester,
				BooleanSupplier dropdownOpenSupplier,
				BooleanSupplier numericEditingSupplier,
				Runnable onOutsideTouchDown,
				BooleanSupplier livePlaySupplier,
				BooleanSupplier replayOrAutoplaySupplier) {
			this(drawerStage, input, visibleSupplier, hitTester, dropdownOpenSupplier,
					numericEditingSupplier, onOutsideTouchDown, null, livePlaySupplier, replayOrAutoplaySupplier);
		}

		public PersistentSkinDrawerInputFilter(
				InputProcessor drawerStage,
				BMSPlayerInputProcessor input,
				BooleanSupplier visibleSupplier,
				ScreenHitTester hitTester,
				BooleanSupplier dropdownOpenSupplier,
				BooleanSupplier numericEditingSupplier,
				Runnable onOutsideTouchDown,
				Runnable onEscapeConsumed,
				BooleanSupplier livePlaySupplier,
				BooleanSupplier replayOrAutoplaySupplier) {
			this.drawerStage = Objects.requireNonNull(drawerStage, "drawerStage");
			this.input = input;
			this.visibleSupplier = Objects.requireNonNull(visibleSupplier, "visibleSupplier");
			this.hitTester = Objects.requireNonNull(hitTester, "hitTester");
			this.dropdownOpenSupplier = dropdownOpenSupplier != null ? dropdownOpenSupplier : () -> false;
			this.numericEditingSupplier = numericEditingSupplier != null ? numericEditingSupplier : () -> false;
			this.onOutsideTouchDown = onOutsideTouchDown;
			this.onEscapeConsumed = onEscapeConsumed;
			this.livePlaySupplier = livePlaySupplier != null ? livePlaySupplier : () -> false;
			this.replayOrAutoplaySupplier = replayOrAutoplaySupplier != null ? replayOrAutoplaySupplier : () -> false;
		}

		private boolean isProtectedPlayKey(int keycode) {
			return livePlaySupplier.getAsBoolean()
					&& input != null
					&& input.isActivePlayKey(keycode, replayOrAutoplaySupplier.getAsBoolean());
		}

		private void notifyEscapeConsumed() {
			if (onEscapeConsumed != null) {
				onEscapeConsumed.run();
			} else if (input != null) {
				input.consumeEscapeTapThisFrame();
			}
		}

		@Override
		public boolean keyDown(int keycode) {
			if (!visibleSupplier.getAsBoolean()) {
				suppressNextKeyTyped = false;
				return false;
			}
			if (keycode == Input.Keys.ESCAPE && dropdownOpenSupplier.getAsBoolean()) {
				suppressNextKeyTyped = true;
				drawerStage.keyDown(keycode);
				notifyEscapeConsumed();
				return true;
			}
			if (!numericEditingSupplier.getAsBoolean()) {
				suppressNextKeyTyped = false;
				return false;
			}
			if (isProtectedPlayKey(keycode)) {
				suppressNextKeyTyped = true;
				return false;
			}
			suppressNextKeyTyped = false;
			final boolean handled = drawerStage.keyDown(keycode);
			if (handled && keycode == Input.Keys.ESCAPE) {
				notifyEscapeConsumed();
			}
			return handled;
		}

		@Override
		public boolean keyUp(int keycode) {
			if (!visibleSupplier.getAsBoolean() || !numericEditingSupplier.getAsBoolean()) {
				return false;
			}
			if (isProtectedPlayKey(keycode)) {
				return false;
			}
			return drawerStage.keyUp(keycode);
		}

		@Override
		public boolean keyTyped(char character) {
			if (!visibleSupplier.getAsBoolean() || suppressNextKeyTyped || !numericEditingSupplier.getAsBoolean()) {
				return false;
			}
			return drawerStage.keyTyped(character);
		}

		@Override
		public boolean touchDown(int screenX, int screenY, int pointer, int button) {
			lastPointerX = screenX;
			lastPointerY = screenY;
			if (!visibleSupplier.getAsBoolean()) {
				capturedPointers.remove(pointer);
				return false;
			}
			if (!hitTester.isHit(screenX, screenY)) {
				capturedPointers.remove(pointer);
				if (numericEditingSupplier.getAsBoolean() && onOutsideTouchDown != null) {
					onOutsideTouchDown.run();
				}
				return false;
			}
			capturedPointers.add(pointer);
			drawerStage.touchDown(screenX, screenY, pointer, button);
			return true;
		}

		@Override
		public boolean touchUp(int screenX, int screenY, int pointer, int button) {
			lastPointerX = screenX;
			lastPointerY = screenY;
			if (!capturedPointers.remove(pointer)) {
				return false;
			}
			drawerStage.touchUp(screenX, screenY, pointer, button);
			return true;
		}

		@Override
		public boolean touchCancelled(int screenX, int screenY, int pointer, int button) {
			if (!capturedPointers.remove(pointer)) {
				return false;
			}
			drawerStage.touchCancelled(screenX, screenY, pointer, button);
			return true;
		}

		@Override
		public boolean touchDragged(int screenX, int screenY, int pointer) {
			lastPointerX = screenX;
			lastPointerY = screenY;
			if (!capturedPointers.contains(pointer)) {
				return false;
			}
			if (!visibleSupplier.getAsBoolean()) {
				capturedPointers.remove(pointer);
				return false;
			}
			drawerStage.touchDragged(screenX, screenY, pointer);
			return true;
		}

		@Override
		public boolean mouseMoved(int screenX, int screenY) {
			lastPointerX = screenX;
			lastPointerY = screenY;
			if (visibleSupplier.getAsBoolean()) {
				drawerStage.mouseMoved(screenX, screenY);
			}
			return false;
		}

		@Override
		public boolean scrolled(float amountX, float amountY) {
			if (!visibleSupplier.getAsBoolean()) {
				return false;
			}
			final int px = lastPointerX != Integer.MIN_VALUE
					? lastPointerX : (Gdx.input != null ? Gdx.input.getX() : -1);
			final int py = lastPointerY != Integer.MIN_VALUE
					? lastPointerY : (Gdx.input != null ? Gdx.input.getY() : -1);
			if (px < 0 || py < 0 || !hitTester.isHit(px, py)) {
				return false;
			}
			drawerStage.scrolled(amountX, amountY);
			return true;
		}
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

	static float menuFraction(int width, int height, int mode) {
		if (width <= 920 || height <= 505) return 1f;
		final float auto = width <= 1152 ? 1f : width <= 1920 ? 1f - (width - 1152) * .13f / 768
				: width <= 3840 ? .87f - (width - 1920) * .17f / 1920 : .70f;
		final float requested = switch (mode) {
			case 1 -> .62f;
			case 2 -> .76f;
			case 3 -> .90f;
			case 4 -> 1f;
			default -> auto;
		};
		return Math.min(1f, Math.max(852f, Math.min(width * requested,
				mode == 4 ? width : height * 2.04f)) / width);
	}

	private int widthMode = -1;

	private Table brand(boolean compact) {
		Table brand = new Table();
		brand.left();
		Actor mark = new Actor() {
			@Override public void draw(Batch batch, float parentAlpha) {
				Color ink = theme.cText;
				batch.setColor(ink.r, ink.g, ink.b, ink.a * parentAlpha);
				for (int i = 0; i < 3; i++) {
					float x = getX() + getWidth() * (.09f + .27f * i);
					batch.draw(theme.solid.getRegion(), x, getY(), 0f, 0f,
							getWidth() * .15f, getHeight() * 1.04f, 1, 1, -20f);
				}
				batch.setColor(Color.WHITE);
			}
		};
		brand.add(mark).size(compact ? 23f : 34f, compact ? 17f : 25f).padRight(compact ? 5f : 14f);
		brand.add(truncate("beatoraja-e", compact ? theme.emphasis : theme.title)).growX().left().minWidth(0f);
		return brand;
	}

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
		warningBanner = null;
		warningBannerCell = null;
		statusCapsule = null;
		statusCapsuleLabel = null;
		hideIdleStatusCapsule = false;
		lastKeyConfigOnlineMask = -1;

		final float stageW = Math.max(320f, stage.getWidth());
		final float stageH = Math.max(280f, stage.getHeight());
		widthMode = controller.getMenuWidthMode();
		shellFraction = menuFraction(lastBackBufferWidth, lastBackBufferHeight, widthMode);
		final float shellW = stageW * shellFraction;
		final float shellH = stageH;
		final boolean compact = shellW < 760f;
		final boolean wideSplit = shellW >= WIDE_SPLIT_MIN_WIDTH;
		final boolean shortScreen = stageH < 600f;
		final float gutter = compact ? 6f : Math.min(54f, shellW * .028f);
		final float innerShellW = shellW - gutter * 2;
		final float headH = shortScreen ? 47f : Math.min(92f, stageH * .098f);
		final float sidebarW = compact ? 152f : Math.min(245f, Math.max(174f, innerShellW * .174f));
		final float rightPad = compact ? 7f : Math.min(34f, innerShellW * .021f);
		final float rightPanelW = innerShellW - sidebarW;
		final float rightInnerW = rightPanelW - rightPad;
		final float contentW = Math.max(120f, rightInnerW - 10f);
		final Table frame = new Table();
		frame.setName("MENU_SHELL");
		frame.setBackground(theme.shellFrame);
		frame.pad(0f, gutter, 0f, gutter);
		frame.add(brand(compact)).width(sidebarW).height(headH).left();
		frame.add(buildHeader(key, rightInnerW, compact, wideSplit, shortScreen))
				.width(rightInnerW).height(headH).padLeft(rightPad).row();
		frame.add(new Image(divider)).colspan(2).growX().height(1f).row();
		final Table sidebar = buildSidebar(key, sidebarW, compact, shortScreen);
		final Table rightCol = new Table();
		rightCol.pad(shortScreen ? 5f : 14f, rightPad, 0f, 0f);
		rightCol.top().left();
		final float footH = 24f;
		final float gapFoot = shortScreen ? 5f : 7f;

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

		final float footerHeight = shortScreen ? footH + 4f : Math.min(60f, stageH * .066f);
		final float workspaceHeight = shellH - headH - footerHeight - 2f;
		frame.add(sidebar).width(sidebarW).height(workspaceHeight);
		frame.add(rightCol).width(rightPanelW).height(workspaceHeight).row();
		frame.add(new Image(divider)).colspan(2).growX().height(1f).row();
		frame.add(buildFooter(key, innerShellW, compact)).colspan(2).width(innerShellW).height(footerHeight);
		centeredWrapper.center().add(frame).width(shellW).height(shellH);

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
		sidebar.top().left();
		final float padY = shortScreen ? 6f : Math.min(44f, stage.getHeight() * .045f);
		sidebar.pad(padY, 0f, padY * .48f, 0f);
		final float innerW = sidebarW;

		final Table navList = new Table();
		navList.top().left();
		final float btnH = shortScreen ? 24f : Math.max(29f, Math.min(52f, stage.getHeight() * .055f));
		final boolean compactNav = compact || shortScreen;

		addSidebarNavItem(navList, innerW, btnH, compactNav, shortScreen,
				MenuI18n.t("ui.nav.overview"), "NAV_ROOT", Symbol.HOME, true,
				InGameMenuController.View.ROOT, null,
				() -> controller.openView(InGameMenuController.View.ROOT), -1);

		final List<InGameMenuController.RootAction> actions = controller.getRootActions();
		final var order = List.of("PLAY_SETTINGS", "RANDOM_TRAINER", "SKIN_SETTINGS", "KEY_CONFIG",
				"HOTKEY_SETTINGS", "SYSTEM_SETTINGS", "PLAYER_PROFILE", "LIBRARY", "PRESETS", "MODS");
		for (String category : order) {
			if (!compact && "PLAYER_PROFILE".equals(category)) continue;
			if (!shortScreen && ("KEY_CONFIG".equals(category) || "LIBRARY".equals(category))) {
				final float gap = compact ? 6f : Math.min(14f, stage.getHeight() * .016f);
				navList.add(new Image(divider)).width(innerW - (compact ? 24f : 34f)).height(1f)
						.padTop(gap).padBottom(gap).row();
			}
			if ("KEY_CONFIG".equals(category)) {
				final var sys = controller.getSystemSettingsController();
				addSidebarNavItem(navList, innerW, btnH, compactNav, shortScreen, MenuI18n.t("menu.view.keyConfig"),
						"NAV_KEYS", Symbol.KEYS, sys != null && sys.canOpenKeyConfiguration(),
						InGameMenuController.View.KEY_CONFIG, null,
						() -> controller.openView(InGameMenuController.View.KEY_CONFIG), -1);
				continue;
			}
			int i = 0;
			while (i < actions.size() && !category.equals(actions.get(i).id().name())) i++;
			if (i == actions.size()) continue;
			final InGameMenuController.RootAction a = actions.get(i);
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
			addSidebarNavItem(navList, innerW, btnH, compactNav, shortScreen,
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
			final TextButton resumeBtn = button(ra.label(), theme.link, () -> controller.executeRootAction(ra.id()), compact);
			resumeBtn.setName(ra.id().name());
			resumeBtn.setDisabled(!ra.enabled());
			final Label rLbl = resumeBtn.getLabel();
			rLbl.setAlignment(Align.left);
			rLbl.setEllipsis(true);
			final Image rIcon = theme.icon(Symbol.PLAY, theme.cText);
			final Label escHintLbl = !compact ? new Label("ESC", theme.secondary) : null;
			resumeBtn.clearChildren();
			resumeBtn.pad(0f, compact ? 8f : 11f, 0f, compact ? 7f : 9f);
			resumeBtn.add(rIcon).size(compact ? 14f : 15f).spaceRight(compact ? 5f : 7f);
			resumeBtn.add(rLbl).growX().minWidth(0f).left();
			if (escHintLbl != null) {
				resumeBtn.add(escHintLbl).padLeft(4f).right();
			}
			sessionBox.add(resumeBtn).width(innerW).height(shortScreen ? 27f : 34f).row();
			inPlaceUpdaters.add(() -> {
				final boolean foc = controller.getCurrentView() == InGameMenuController.View.ROOT
						&& controller.getFocusedIndex() == rIdx;
				resumeBtn.setStyle(foc ? theme.focusAction : theme.link);
				rIcon.setColor(theme.cText);
				if (escHintLbl != null) {
					escHintLbl.setStyle(foc ? theme.accent : theme.secondary);
				}
				if (foc) {
					focusedScrollTarget = resumeBtn;
				}
			});
		}

		if (!secondaryActs.isEmpty()) {
			final Table subRow = new Table();
			final float subH = shortScreen ? 24f : 28f;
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
			Table navList, float width, float height, boolean compact, boolean shortScreen,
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
		rightDot.setColor(theme.cGold);
		rightDot.setTouchable(Touchable.disabled);
		rightDot.setVisible(false);
		final float side = compact ? 5f : 7.5f;
		final Image diamond = new Image(theme.solid);
		diamond.setName(actorName + "_SELECTED");
		diamond.setTouchable(Touchable.disabled);
		diamond.setColor(theme.cOnAccent);
		diamond.setOrigin(side / 2, side / 2);
		diamond.setRotation(45f);
		diamond.setVisible(false);

		btn.clearChildren();
		final float wideStart = 214f;
		final boolean roomyNav = !compact && width >= wideStart;
		// Grow both margins only from spare width. At the wide breakpoint the larger
		// icon, label and two state markers already consume most of the extra space.
		final float inset = compact ? 6f : 10f + Math.min(8f, Math.max(0f, width - wideStart) / 2f);
		btn.pad(0f, inset, 0f, inset + (roomyNav ? 4f : 0f));
		btn.add(icon).size(compact ? 14f : roomyNav ? 20f : 16f).spaceRight(compact ? 4f : roomyNav ? 15f : 7f);
		if (roomyNav) text.setFontScale(theme.body.getData().scaleX * 1.09f);
		btn.add(text).growX().minWidth(0f).left();
		btn.add(rightDot).size(compact ? 5f : 6f).padLeft(compact ? 2f : 4f);
		btn.add(diamond).size(side).padLeft(roomyNav ? 8f : 3f);

		navList.add(btn).width(width).height(height).spaceBottom(shortScreen ? 1f : (compact ? 2f : 3f)).row();

		inPlaceUpdaters.add(() -> {
			final InGameMenuController.View curView = controller.getCurrentView();
			final boolean isActive = mappedView != null && curView == mappedView;
			final boolean isRootFocused = curView == InGameMenuController.View.ROOT
					&& rootActionIdx >= 0 && controller.getFocusedIndex() == rootActionIdx;
			rightDot.setVisible(shouldShowAmberDot(actionId));
			diamond.setVisible(isActive && !isRootFocused);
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

		final boolean narrowPlayHeader = !compact && width < 880f && key.view() == InGameMenuController.View.PLAY_SETTINGS;
		final boolean compactEyebrowMeta = !compact && width < 880f
				&& (key.view() == InGameMenuController.View.ROOT
						|| key.view() == InGameMenuController.View.RANDOM_TRAINER
						|| key.view() == InGameMenuController.View.PLAY_SETTINGS
						|| key.view() == InGameMenuController.View.SYSTEM_SETTINGS);
		final Table eyebrow = new Table();
		eyebrow.left();
		final Label subLbl = truncate("", root && !compact ? new Label.LabelStyle(theme.body, theme.cSoft) : theme.faint);
		final Cell<Label> subLblCell = eyebrow.add(subLbl).left().minWidth(0f)
				.maxWidth(compact ? 115f : (compactEyebrowMeta ? 0f : 220f))
				.spaceRight(compactEyebrowMeta ? 0f : 8f);
		if (compactEyebrowMeta) {
			subLbl.setVisible(false);
		}

		statusCapsule = new Table();
		statusCapsule.setBackground(theme.capsuleOk);
		statusCapsule.pad(1f, compact ? 6f : 8f, 1f, compact ? 6f : 8f);
		statusCapsule.setTouchable(Touchable.disabled);
		statusCapsuleLabel = truncate("", theme.teal);
		statusCapsule.add(statusCapsuleLabel).minWidth(0f)
				.maxWidth(compact ? 140f : (narrowPlayHeader ? 120f : 310f));
		eyebrow.add(statusCapsule).left().minWidth(0f);
		hideIdleStatusCapsule = true;

		copy.add(eyebrow).growX().minWidth(0f).left().row();

		if (!root && key.view() != InGameMenuController.View.RANDOM_TRAINER
				&& !(wideSplit && key.view() == InGameMenuController.View.PLAY_SETTINGS)
				&& !(key.view() == InGameMenuController.View.KEY_CONFIG && key.kcTab() == KeyConfigMenuController.Tab.PLAY_KEYS)) {
			final Label titleLbl = truncate(key.view().title(), theme.title);
			copy.add(titleLbl).growX().minWidth(0f).left().padTop(shortScreen ? 1f : 3f).row();
		}
		h.add(copy).growX().minWidth(0f).padRight(8f);

		// Right controls: Mode pill bar (ROOT/RANDOM_TRAINER wide), Play quick-jump pills (PLAY_SETTINGS wideSplit), or System 4-Tab pill bar (wideSplit)
		if (wideSplit && (key.view() == InGameMenuController.View.ROOT
				|| key.view() == InGameMenuController.View.RANDOM_TRAINER)) {
			final Table modeBar = buildHeaderModePillBar(key);
			h.add(modeBar).height(32f).spaceRight(8f);
		} else if (wideSplit && key.view() == InGameMenuController.View.PLAY_SETTINGS) {
			h.add(buildHeaderModePillBar(key)).height(32f).spaceRight(8f);
		} else if (wideSplit && key.view() == InGameMenuController.View.SYSTEM_SETTINGS
				&& controller.getSystemSettingsController() != null) {
			final SystemSettingsController sys = controller.getSystemSettingsController();
			final List<MenuWidgets.SegmentedBar.Option<SystemSettingsController.Tab>> tabOpts = new ArrayList<>();
			for (SystemSettingsController.Tab t : SystemSettingsController.Tab.values()) {
				tabOpts.add(new MenuWidgets.SegmentedBar.Option<>(t, t.label(), "SYSTEM_TAB_" + t.name()));
			}
			final MenuWidgets.SegmentedBar<SystemSettingsController.Tab> tabBar = new MenuWidgets.SegmentedBar<>(
					theme, tabOpts, sys.getActiveTab(), 26f,
					tab -> controller.selectSystemSettingsTab(tab), true, false);
			tabBar.setBackground(theme.pillBarBg);
			h.add(tabBar).height(32f).spaceRight(8f);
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
		if (!compact) {
			final TextButton playerButton = button("", theme.link, () ->
					controller.executeRootAction(InGameMenuController.RootActionId.PLAYER_PROFILE), true);
			playerButton.setName("PLAYER_PROFILE");
			playerButton.clearChildren();
			final Label playerName = truncate(controller.getActivePlayerId(), theme.secondary);
			playerButton.add(theme.icon(Symbol.USER, theme.cSoft)).size(16f).spaceRight(6f);
			playerButton.add(playerName).minWidth(0f).growX().left();
			h.add(playerButton).minWidth(34f).maxWidth(152f).height(30f).spaceRight(8f);
			inPlaceUpdaters.add(() -> playerName.setText(controller.getActivePlayerId()));
			final var widthBtn = button(MenuI18n.t("ui.width." + widthMode), theme.link, () -> {
				final List<String> labels = new ArrayList<>();
				for (int i = 0; i <= 4; i++) labels.add(MenuI18n.t("ui.width." + i));
				openHeaderChoice("MENU_WIDTH", labels, widthMode, controller::setMenuWidthMode);
			}, true);
			widthBtn.setName("MENU_WIDTH");
			widthBtn.pad(0f, 6f, 0f, 6f);
			h.add(widthBtn).height(30f).spaceRight(5f);
		}
		h.add(symbolButton(isLight ? Symbol.MOON : Symbol.SUN, "MENU_THEME_TOGGLE", controller::toggleMenuTheme))
				.size(30f).spaceRight(4f);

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
			String info = compact ? modeLabel(m) + "  /  " + player
					: root ? controller.getScreenTitle() : modeLabel(m);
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
			if (compactEyebrowMeta) {
				final boolean showSub = highlight;
				subLbl.setVisible(showSub);
				subLbl.setText(showSub ? info : "");
				subLblCell.maxWidth(showSub ? 140f : 0f).spaceRight(showSub ? 6f : 0f);
				subLbl.setStyle(theme.hint);
				eyebrow.invalidateHierarchy();
			} else {
				subLbl.setVisible(true);
				subLbl.setText(info);
				subLbl.setStyle(highlight ? theme.hint : theme.faint);
			}
		});
		return h;
	}

	private Table headerPopup;

	private com.badlogic.gdx.scenes.scene2d.ui.TextField laneEntry;

	private void openLaneEntry(RandomTrainerMenuController rt, int side) {
		closeHeaderPopup();
		final Mode mode = rt.getActiveMode();
		final int count = rt.getLaneCount(side);
		final Table mask = new Table();
		mask.setBounds(0, 0, stage.getWidth(), stage.getHeight());
		mask.setBackground(theme.dimDrawable);
		mask.setTouchable(Touchable.enabled);
		final Table dialog = new Table();
		dialog.setBackground(theme.cardBg);
		dialog.pad(20f);
		dialog.defaults().growX().minWidth(0f);
		dialog.add(new Label(MenuI18n.t("rt.page.enter"), theme.title)).left().row();
		final Label info = new Label(MenuI18n.tf("rt.page.digitHint", count), theme.secondary);
		info.setWrap(true);
		dialog.add(info).padTop(9f).row();
		final Drawable fieldBackground = theme.roundedThickBordered(theme.cCard, theme.cAccentBright);
		fieldBackground.setLeftWidth(12f);
		fieldBackground.setRightWidth(12f);
		final var style = new com.badlogic.gdx.scenes.scene2d.ui.TextField.TextFieldStyle(
				theme.body, theme.cText, theme.solid.tint(theme.cAccent), theme.selected, fieldBackground);
		final var field = new com.badlogic.gdx.scenes.scene2d.ui.TextField(
				RandomTrainerConfig.formatLaneDigits(rt.getEffectiveFixedLanes(side)), style);
		field.setName("RT_CODE_FIELD");
		field.setMaxLength(150);
		field.setFocusTraversal(false);
		field.setOnlyFontChars(false);
		field.setTextFieldFilter((input, ch) -> ch >= '0' && ch <= '9' || ch == ',' || ch == '，' || ch == ' ');
		dialog.add(field).height(40f).padTop(14f).row();
		Runnable apply = () -> {
			if (laneEntry != field) return;
			if (rt.getActiveSide() != side || rt.getActiveMode() != mode || rt.getLaneCount(side) != count) {
				closeHeaderPopup();
				controller.markDirty();
				return;
			}
			if (rt.applyLaneDigits(side, field.getText().replace('，', ',').trim())) {
				closeHeaderPopup();
				controller.markDirty();
			} else {
				info.setStyle(theme.error);
				info.setText(rt.getStatusMessage());
				field.selectAll();
				stage.setKeyboardFocus(field);
			}
		};
		field.addCaptureListener(new InputListener() {
			@Override public boolean keyDown(InputEvent event, int keycode) {
				if (keycode == Input.Keys.ESCAPE) closeHeaderPopup();
				else if (keycode == Input.Keys.ENTER || keycode == Input.Keys.NUMPAD_ENTER) apply.run();
				else return false;
				event.stop();
				return true;
			}
		});
		final Table buttons = new Table();
		final TextButton dismiss = button(MenuI18n.t("rt.page.cancel"), theme.link, this::closeHeaderPopup, true);
		final TextButton confirm = button(MenuI18n.t("rt.page.use"), theme.primarySmall, apply, true);
		dismiss.setName("RT_CODE_CANCEL");
		confirm.setName("RT_CODE_APPLY");
		buttons.add().growX();
		buttons.add(dismiss).height(33f).spaceRight(10f);
		buttons.add(confirm).height(33f).minWidth(85f);
		dialog.add(buttons).padTop(14f).row();
		mask.add(dialog).width(Math.min(510f, stage.getWidth() - 36f));
		mask.addListener(new ClickListener() {
			@Override public void clicked(InputEvent event, float x, float y) {
				if (event.getTarget() == mask) closeHeaderPopup();
			}
		});
		headerPopup = mask;
		laneEntry = field;
		stage.addActor(mask);
		stage.setKeyboardFocus(field);
		stage.setScrollFocus(null);
		field.selectAll();
		onNumericEditStateChanged(true);
	}

	private boolean closeHeaderPopup() {
		if (headerPopup == null) return false;
		if (laneEntry != null) {
			if (stage.getKeyboardFocus() == laneEntry) stage.setKeyboardFocus(null);
			laneEntry = null;
			if (activeScrollPane != null && activeScrollPane.getStage() == stage) stage.setScrollFocus(activeScrollPane);
			onNumericEditStateChanged(false);
		}
		headerPopup.remove();
		headerPopup = null;
		return true;
	}

	private void openHeaderChoice(String name, List<String> choices, int active, java.util.function.IntConsumer action) {
		final Actor anchor = centeredWrapper.findActor(name);
		if (anchor == null) return;
		closeHeaderPopup();
		final Table catcher = new Table();
		catcher.setName("MENU_CHOICES");
		catcher.setBounds(0, 0, stage.getWidth(), stage.getHeight());
		catcher.setTouchable(Touchable.enabled);
		catcher.addListener(new ClickListener() {
			@Override public void clicked(InputEvent event, float x, float y) {
				if (event.getTarget() == catcher) closeHeaderPopup();
			}
		});
		final Table choicesTable = new Table();
		choicesTable.setBackground(theme.cardBg);
		choicesTable.setTouchable(Touchable.enabled);
		choicesTable.pad(6f);
		for (int i = 0; i < choices.size(); i++) {
			final int index = i;
			TextButton choice = button(choices.get(i), index == active ? theme.primarySmall : theme.link, () -> {
				closeHeaderPopup();
				action.accept(index);
				rebuildIfNeeded(true);
			}, true);
			choice.setName(name + "_" + i);
			choicesTable.add(choice).width(148f).height(30f).spaceBottom(2f).row();
		}
		choicesTable.pack();
		final Vector2 pos = anchor.localToStageCoordinates(new Vector2(anchor.getWidth(), 0f));
		choicesTable.setPosition(Math.max(4f, Math.min(stage.getWidth()-choicesTable.getWidth()-4f,
				pos.x-choicesTable.getWidth())), Math.max(4f, pos.y-choicesTable.getHeight()-5f));
		catcher.addActor(choicesTable);
		headerPopup = catcher;
		stage.addActor(catcher);
	}

	private Table buildHeaderModePillBar(StructuralKey key) {
		final Table bar = new Table();
		final List<Mode> modes = InGameMenuController.SELECTABLE_MODES;
		final boolean fixed = controller.isModeLocked() || key.view() == InGameMenuController.View.RANDOM_TRAINER;
		final TextButton trigger = button("", theme.link, () -> {
			final List<String> choices = new ArrayList<>();
			for (Mode mode : modes) choices.add(modeLabel(mode));
			openHeaderChoice("MENU_MODE", choices, modes.indexOf(activeDisplayMode(key.view())),
					index -> controller.setSelectedMode(modes.get(index)));
		}, true);
		trigger.setName("MENU_MODE");
		trigger.setDisabled(fixed);
		trigger.pad(0f, 8f, 0f, 8f);
		if (!fixed) trigger.add(theme.icon(Symbol.CHEVRON_DOWN, theme.cSoft)).size(11f).padLeft(6f);
		bar.add(trigger).height(30f);
		inPlaceUpdaters.add(() -> trigger.setText(modeLabel(activeDisplayMode(key.view()))));
		return bar;
	}

	private Table buildPlayQuickJumpBar(boolean compactTab) {
		final int speedCount = InGameMenuController.SettingGroup.SPEED_AND_COVER.keys().size();
		final int lowerCount = InGameMenuController.SettingGroup.JUDGE_AND_TIMING.keys().size()
				+ InGameMenuController.SettingGroup.CONTROLS_AND_ABORT.keys().size();
		final List<MenuWidgets.SegmentedBar.Option<InGameMenuController.PlaySettingsPage>> opts = List.of(
				new MenuWidgets.SegmentedBar.Option<>(
						InGameMenuController.PlaySettingsPage.SPEED_AND_COVER,
						MenuI18n.tf("ui.play.tab.speed", speedCount),
						"PLAY_TAB_SPEED"),
				new MenuWidgets.SegmentedBar.Option<>(
						InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS,
						MenuI18n.tf("ui.play.tab.judge", lowerCount),
						"PLAY_TAB_JUDGE"));
		final MenuWidgets.SegmentedBar<InGameMenuController.PlaySettingsPage> bar = new MenuWidgets.SegmentedBar<>(
				theme, opts, controller.getPlaySettingsPage(), 26f,
				page -> controller.setPlaySettingsPage(page), true, compactTab);
		bar.setBackground(theme.pillBarBg);
		inPlaceUpdaters.add(() -> bar.setSelected(controller.getPlaySettingsPage()));
		return bar;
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
			boolean isIdleAutoSave = false;
			boolean isThemeToggleStatus = false;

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
				} else if (view == InGameMenuController.View.KEY_CONFIG && kc != null && kc.hasActiveConflict()) {
					status = MenuI18n.t("kc.ui.tileConflict");
					statusError = true;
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
					isThemeToggleStatus = !statusError
							&& (status.equals(MenuI18n.t("menu.theme.switchedLight"))
									|| status.equals(MenuI18n.t("menu.theme.switchedDark")));
					final boolean kcCapturing = view == InGameMenuController.View.KEY_CONFIG
							&& kc != null && kc.isCapturingAny() && !statusError;
					capBg = statusError ? theme.capsuleDanger : (kcCapturing ? theme.capsuleWarn : theme.capsuleBg);
					capStyle = statusError ? theme.error : (kcCapturing ? theme.hint : theme.accent);
				} else {
					capText = MenuI18n.t("ui.alert.autoSave");
					capBg = theme.capsuleOk;
					capStyle = theme.teal;
					isIdleAutoSave = true;
				}
			}
			if (hideIdleStatusCapsule && (isIdleAutoSave || isThemeToggleStatus)) {
				statusCapsule.setVisible(false);
				statusCapsule.pad(0f);
				statusCapsuleLabel.setText("");
				statusCapsule.invalidateHierarchy();
			} else {
				final boolean isCompactHdr = lastStructuralKey.viewportW() < 760;
				statusCapsule.setVisible(true);
				statusCapsule.pad(1f, isCompactHdr ? 6f : 8f, 1f, isCompactHdr ? 6f : 8f);
				statusCapsule.setBackground(capBg);
				statusCapsuleLabel.setText(capText);
				statusCapsuleLabel.setStyle(capStyle);
				statusCapsule.invalidateHierarchy();
			}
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
			} else if (view == InGameMenuController.View.KEY_CONFIG && kc != null && kc.isStatusError()
					&& !kc.hasActiveConflict()) {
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

	/** A decorative line field. The song and its properties always come from the active state. */
	private Actor createWave() {
		return new Actor() {
			@Override public void draw(Batch batch, float parentAlpha) {
				final float width = getWidth(), height = getHeight();
				final float t = (System.nanoTime() % 24_000_000_000L) / 24_000_000_000f * 6.283185f;
				final Color ink = theme.cText;
				final var line = theme.solid.getRegion();
				for (int band = 0; band < 26; band++) {
					final float z = band / 25f;
					float px = getX(), py = getY() + height * .5f;
					for (int i = 1; i <= 68; i++) {
						final float u = i / 68f;
						final float x = getX() + width * u;
						final double phase = u * 7.9 - z * 2.35 + .25 * Math.sin(t);
						final float envelope = (float)Math.sin(Math.PI * u);
						final float y = getY() + height * (.5f + envelope * (float)(
								.31 * Math.sin(phase + 3.1) + .073 * Math.cos(phase * 2.9 + t + z * 3.4)));
						final float dx = x - px, dy = y - py;
						final float alpha = .015f + .24f * envelope * (.42f + .58f * z);
						batch.setColor(ink.r, ink.g, ink.b, alpha * parentAlpha);
						batch.draw(line, px, py, 0f, 0f, (float)Math.sqrt(dx*dx + dy*dy)+.38f,
								1.5f, 1f, 1f, (float)Math.toDegrees(Math.atan2(dy, dx)));
						px = x;
						py = y;
					}
				}
				batch.setColor(Color.WHITE);
			}
		};
	}

	private SongData currentMenuSong() {
		if (main.getCurrentState() instanceof MusicSelector selector && selector.getBarManager() != null
				&& selector.getBarManager().getSelected() instanceof SongBar song) return song.getSongData();
		return main.getPlayerResource() != null ? main.getPlayerResource().getSongdata() : null;
	}

	private void addOverviewTitle(Table target, String order, String title, TextButton link, boolean compact) {
		Table heading = new Table();
		Label number = new Label(order, new Label.LabelStyle(theme.smallBold, Color.WHITE));
		number.setColor(theme.mode == MenuTheme.PaletteMode.LIGHT ? theme.cAccent : theme.cDanger);
		heading.add(number).padRight(8f);
		heading.add(truncate(title, theme.emphasis)).growX().minWidth(0f).left();
		if (link != null) {
			link.pad(0f, 5f, 0f, 5f);
			heading.add(link).height(26f).right();
		}
		target.add(heading).growX().height(compact ? 32f : 43f).row();
		addHairline(target);
	}

	private void addOverviewSlider(Table parent, PlaySettingKey key, float width, boolean compact) {
		final var group = key == PlaySettingKey.JUDGETIMING ? InGameMenuController.SettingGroup.JUDGE_AND_TIMING
				: InGameMenuController.SettingGroup.SPEED_AND_COVER;
		final var initial = findPlaySettingRow(group, key);
		final float[] spec = playSliderSpec(key);
		if (initial == null || spec == null) return;
		final boolean green = key == PlaySettingKey.DURATION;
		final boolean percent = key == PlaySettingKey.LANECOVER;
		final Table row = new Table();
		final Label name = truncate(initial.label(), compact ? theme.secondary : theme.normal);
		row.add(name).left().minWidth(0f).growX().padRight(4f).padLeft(compact ? 0f : 10f);
		final var slider = new MenuWidgets.SmoothSlider(theme, spec[0], spec[1], spec[2], spec[0],
				initial.formattedValue(), compact ? 58f : 88f, null, null, null, null,
				value -> commitPlaySettingNumber(key, value, spec[4]),
				green ? InGameMenuController.GREEN_NUMBER_MIN : key.min(),
				green ? InGameMenuController.GREEN_NUMBER_MAX : key.max(),
				key.type() == PlaySettingKey.Type.FLOAT, key.min() < 0, percent ? 100.0 : 1.0,
				() -> formatPlayRawValue(key, percent), this::onNumericEditStateChanged, "HOME_VALUE_" + key);
		if (!compact) slider.emphasizeValue();
		slider.setTrackName("HOME_SLIDER_" + key);
		row.add(slider).width(Math.max(165f, width * .627f)).right();
		parent.add(row).growX().height(compact ? 36f : Math.min(60f, stage.getHeight() * .066f)).row();
		addHairline(parent);
		inPlaceUpdaters.add(() -> {
			final var setting = findPlaySettingRow(group, key);
			if (setting == null) return;
			final float value = setting.effectiveValue() instanceof Number n
					? (green ? InGameMenuController.durationToGreenNumber(n.intValue()) : n.floatValue()) : spec[0];
			slider.updateState(value, setting.formattedValue(), !setting.isEditableAtTarget(),
					setting.hasSessionOverride(), false);
		});
	}

	private Label overviewAction(Table parent, String id, String title, Runnable action, boolean compact) {
		final TextButton row = button("", theme.link, action, compact);
		row.setName(id);
		row.setDisabled(action == null);
		final Label value = truncate("", compact ? theme.secondary : new Label.LabelStyle(theme.body, theme.cSoft));
		value.setAlignment(Align.right);
		row.clearChildren();
		row.pad(0f, compact ? 4f : 10f, 0f, compact ? 6f : 12f);
		row.add(truncate(title, compact ? theme.secondary : theme.normal)).left().minWidth(0f).padRight(6f);
		row.add(value).right().minWidth(0f).growX();
		if (action != null) row.add(theme.icon(Symbol.NEXT, theme.cMuted)).size(11f).spaceLeft(8f);
		parent.add(row).growX().height(compact ? 36f : Math.min(60f, stage.getHeight() * .066f)).row();
		addHairline(parent);
		return value;
	}

	private void buildRootOverviewBody(
			Table content, float contentW, boolean compact, boolean wideSplit, boolean shortScreen) {
		final float qBtnH = compact ? 26f : 28f;
		final Table hero = new Table();
		final Table info = new Table();
		info.left();
		final Label section = truncate(controller.getScreenTitle(), new Label.LabelStyle(theme.smallBold, theme.cSoft));
		final Label song = truncate(resolveCurrentTrackTitle(), theme.title);
		song.setName("HOME_SONG");
		final Label difficulty = truncate("", new Label.LabelStyle(theme.bodyBold, theme.cDanger));
		final Label detail = truncate("", new Label.LabelStyle(theme.smallBold, theme.cSoft));
		final Table metadataRow = new Table();
		metadataRow.add(difficulty).left();
		metadataRow.add(detail).growX().minWidth(0f).left();
		final Table caption = new Table();
		for (int h : new int[]{5, 10, 14, 8}) {
			caption.add(new Image(theme.solid.tint(theme.cDanger))).width(2f).height(h).spaceRight(2f);
		}
		caption.add(section).growX().minWidth(0f).left().padLeft(10f);
		info.add(caption).growX().minWidth(0f).left().padBottom(compact ? 7f : 16f).row();
		info.add(song).growX().minWidth(0f).left().padBottom(compact ? 9f : 23f).row();
		info.add(metadataRow).growX().minWidth(0f).left().row();
		final Actor wave = createWave();
		wave.setTouchable(Touchable.disabled);
		final Table backdrop = new Table();
		backdrop.right().add(wave).width(contentW * (compact ? .41f : .66f)).growY();
		if (!shortScreen && !compact) {
			final Actor ruler = new Actor() {
				@Override public void draw(Batch batch, float parentAlpha) {
					final Color ink = theme.cSoft;
					batch.setColor(ink.r, ink.g, ink.b, .4f * parentAlpha);
					final int count = Math.max(10, (int) (getWidth() / 9f));
					for (int i = 0; i < count; i++) {
						float h = i % 8 == 0 ? 9f : i % 4 == 0 ? 6f : 3f;
						theme.solid.draw(batch, getX() + i * getWidth() / count, getY() + 10f - h, 1f, h);
					}
					batch.setColor(Color.WHITE);
				}
			};
			ruler.setTouchable(Touchable.disabled);
			backdrop.row();
			backdrop.add(ruler).width(contentW * .63f).right().height(18f);
		}
		hero.left().add(info).width(contentW * (compact ? .72f : .76f)).left();
		content.add(new Stack(backdrop, hero)).height(shortScreen ? 92f : Math.min(240f, stage.getHeight() * .255f)).row();
		addHairline(content);

		final TextButton speedQuickBtn = button(MenuI18n.t("ui.root.quickSpeed"), theme.link,
				controller::toggleRootQuickSpeed, true);
		speedQuickBtn.setName("ROOT_BTN_QUICK_SPEED");
		final TextButton judgeQuickBtn = button(MenuI18n.t("ui.root.quickJudge"), theme.link,
				() -> controller.openPlaySettingsPage(InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS), true);
		judgeQuickBtn.setName("ROOT_BTN_JUDGE_TIMING");

		// 1B. Inline Collapsible Quick-Speed Drawer (real live HI-SPEED + unitless Green Number)
		if (controller.isRootQuickSpeedOpen()) {
			final Table qsCard = new Table();
			qsCard.setName("ROOT_QUICK_SPEED_CARD");
			qsCard.setBackground(theme.transparentDrawable);
			qsCard.pad(compact ? 8f : 10f, compact ? 9f : 14f, compact ? 8f : 10f, compact ? 9f : 14f);
			qsCard.top().left();

			final Table qsHead = new Table();
			qsHead.left();
			qsHead.add(theme.icon(Symbol.SPEED, theme.cAccent)).size(15f).spaceRight(7f);
			final Label qsTitleLbl = truncate("", theme.emphasis);
			qsTitleLbl.setName("ROOT_QS_TITLE");
			qsHead.add(qsTitleLbl).growX().minWidth(0f).left().padRight(8f);

			final TextButton qsAllBtn = button(MenuI18n.t("ui.root.quickSpeedAll"), theme.quiet,
					() -> controller.openPlaySettingsPage(InGameMenuController.PlaySettingsPage.SPEED_AND_COVER), true);
			qsAllBtn.setName("ROOT_QUICK_SPEED_ALL");
			qsAllBtn.getLabel().setEllipsis(true);
			qsAllBtn.getLabelCell().minWidth(0f);

			final TextButton qsDoneBtn = button(MenuI18n.t("ui.root.quickSpeedDone"), theme.primarySmall,
					() -> controller.setRootQuickSpeedOpen(false), true);
			qsDoneBtn.setName("ROOT_QUICK_SPEED_DONE");
			qsDoneBtn.getLabel().setEllipsis(true);
			qsDoneBtn.getLabelCell().minWidth(0f);

			qsHead.add(qsAllBtn).height(qBtnH - 2f).padRight(6f).right();
			qsHead.add(qsDoneBtn).height(qBtnH - 2f).right();
			qsCard.add(qsHead).growX().minWidth(0f).padBottom(6f).row();
			addHairline(qsCard);

			buildRootQuickSpeedRow(qsCard, PlaySettingKey.HISPEED, 0, compact);
			addHairline(qsCard);
			buildRootQuickSpeedRow(qsCard, PlaySettingKey.DURATION, 1, compact);

			final Label qsHintLbl = new Label(MenuI18n.t("ui.root.quickSpeedHint"), theme.faint);
			qsHintLbl.setWrap(true);
			qsCard.add(qsHintLbl).growX().minWidth(0f).left().padTop(5f).row();

			inPlaceUpdaters.add(() -> {
				final SettingTier explicit = controller.getExplicitEditTarget();
				if (explicit != null) {
					qsTitleLbl.setText(MenuI18n.tf(
							"ui.root.quickSpeedTitle",
							modeLabel(controller.getActiveMode()),
							InGameMenuController.formatExplicitEditTarget(explicit)));
				} else {
					qsTitleLbl.setText(MenuI18n.tf(
							"ui.root.quickSpeedTitleAuto",
							modeLabel(controller.getActiveMode()),
							InGameMenuController.formatDefaultSaveTarget(controller.getDefaultSaveTarget())));
				}
			});
			content.add(qsCard).growX().row();
		}

		final boolean columns = contentW >= 675f;
		final Table grid = new Table();
		final Table quick = new Table(), session = new Table();
		final float gap = columns ? Math.min(54f, contentW * .05f) : 0f;
		final float quickW = columns ? (contentW - gap) * .5f : contentW;
		addOverviewTitle(quick, "01", MenuI18n.t("ui.home.adjust"), speedQuickBtn, compact);
		for (PlaySettingKey key : List.of(PlaySettingKey.HISPEED, PlaySettingKey.DURATION,
				PlaySettingKey.LANECOVER, PlaySettingKey.JUDGETIMING)) {
			addOverviewSlider(quick, key, quickW, compact);
		}
		addOverviewTitle(session, "02", MenuI18n.t("ui.home.session"), judgeQuickBtn, compact);
		final Label arrange = overviewAction(session, "HOME_ARRANGE", MenuI18n.t("ui.nav.randomTrainer"),
				() -> controller.openView(InGameMenuController.View.RANDOM_TRAINER), compact);
		final Label gauge = overviewAction(session, "HOME_GAUGE", MenuI18n.t("ui.home.gauge"),
				controller.isMenuGaugeEditable() ? () -> openHeaderChoice("HOME_GAUGE", GAUGE_LABELS,
						controller.getMenuGauge(), controller::setMenuGauge) : null, compact);
		final Label skin = overviewAction(session, "HOME_SKIN", MenuI18n.t("ui.root.kv.skin"),
				() -> controller.executeRootAction(InGameMenuController.RootActionId.SKIN_SETTINGS), compact);
		final Label system = overviewAction(session, "HOME_SYSTEM", MenuI18n.t("ui.root.card.system"),
				() -> controller.openView(InGameMenuController.View.SYSTEM_SETTINGS), compact);
		grid.add(quick).width(quickW).top().left();
		if (!columns) grid.row();
		grid.add(session).width(quickW).padLeft(gap).top().right();
		content.add(grid).growX().padTop(shortScreen ? 0f : 10f).row();

		inPlaceUpdaters.add(() -> {
			final String title = resolveCurrentTrackTitle();
			if (!title.equals(song.getUserObject())) {
				song.setText(title);
				final float natural = new GlyphLayout(theme.headline, title).width;
				final float fit = contentW * .7f / Math.max(1f, natural);
				song.setFontScale(theme.headline.getData().scaleX
						* Math.max(compact ? 1.05f : 1.48f, Math.min(compact ? 1.48f : 3.05f, fit)));
				song.setUserObject(title);
			}
			SongData sd = currentMenuSong();
			String rank = sd == null ? "" : switch (sd.getDifficulty()) {
				case 1 -> "BEGINNER";
				case 2 -> "NORMAL";
				case 3 -> "HYPER";
				case 4 -> "ANOTHER";
				case 5 -> "INSANE";
				default -> "";
			};
			difficulty.setText(rank.isEmpty() ? "" : rank + (sd.getLevel() > 0 ? " " + sd.getLevel() : "") + "   ");
			String metadata = modeLabel(activeDisplayMode(InGameMenuController.View.ROOT));
			if (sd != null) {
				if (rank.isEmpty() && sd.getLevel() > 0) metadata += "   ·   LV " + sd.getLevel();
				if (sd.getMaxbpm() > 0) metadata += "   ·   BPM " + sd.getMaxbpm();
				if (sd.getLength() > 0) {
					int seconds = sd.getLength()/1000;
					metadata += "   ·   " + seconds / 60 + ":" + (seconds % 60 < 10 ? "0" : "") + seconds % 60;
				}
			}
			detail.setText(metadata);
			final var rt = controller.getRandomTrainerMenuController();
			if (rt != null) {
				final var prov = rt.previewProvenance();
				section.setText(controller.getScreenTitle() + "    /    " + MenuI18n.t(!prov.localScoreEligible()
						? "ui.root.ir.training" : prov.irUploadEligible() ? "ui.root.ir.allow" : "ui.root.ir.block"));
				arrange.setText(compactRootSideSummary(rt, 0)
						+ (rt.isDoublePlayMode() ? " / " + compactRootSideSummary(rt, 1) : ""));
			}
			gauge.setText(GAUGE_LABELS.get(controller.getMenuGauge()));
			skin.setText(shortSkinLabel(controller.getActiveSkinPath()) + (controller.isLr2Mode() ? "  /  LR2" : "")
					+ (controller.isSyncScoring() ? "  /  Dual" : ""));
			final Config cfg = main.getConfig();
			if (cfg != null) {
				String fps = cfg.getMaxFramePerSecond() > 0 ? cfg.getMaxFramePerSecond() + " FPS"
						: MenuI18n.t("ui.root.fpsUnlimited");
				system.setText(fps + (cfg.getAudioConfig() == null ? "" :
						"  /  " + Math.round(cfg.getAudioConfig().getSystemvolume()*100f) + "%"));
			}
		});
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

	private void buildRootQuickSpeedRow(Table card, PlaySettingKey key, int rowIdx, boolean compact) {
		final InGameMenuController.SettingRow initial = findPlaySettingRow(
				InGameMenuController.SettingGroup.SPEED_AND_COVER, key);
		final float[] sliderSpec = playSliderSpec(key);
		if (initial == null || sliderSpec == null) {
			return;
		}
		final boolean isDuration = key == PlaySettingKey.DURATION;
		final float initVal = initial.effectiveValue() instanceof Number n
				? (isDuration ? InGameMenuController.durationToGreenNumber(n.intValue()) : n.floatValue())
				: sliderSpec[0];
		final float fineStep = sliderSpec[2];
		final float shiftStep = sliderSpec[3];
		final float roundScale = sliderSpec[4];
		final double minBound = isDuration ? InGameMenuController.GREEN_NUMBER_MIN : key.min();
		final double maxBound = isDuration ? InGameMenuController.GREEN_NUMBER_MAX : key.max();

		final Table row = new Table();
		row.setBackground(theme.row);
		row.pad(5f, 6f, 5f, 6f);

		final Label nameLbl = truncate(initial.label(), theme.normal);
		final Label targetLbl = new Label("", theme.secondary);
		targetLbl.setName("ROOT_QS_TARGET_" + key.name());
		final Table targetPill = new Table();
		targetPill.setBackground(theme.tagNeutral);
		targetPill.pad(1f, 6f, 1f, 6f);
		targetPill.add(targetLbl);
		targetPill.setTouchable(Touchable.disabled);

		final Label shadowLbl = new Label("", theme.hint);
		shadowLbl.setName("ROOT_QS_SHADOW_" + key.name());
		final Table shadowPill = new Table();
		shadowPill.setBackground(theme.tagRestart);
		shadowPill.pad(1f, 6f, 1f, 6f);
		shadowPill.add(shadowLbl);
		shadowPill.setTouchable(Touchable.disabled);

		final Table labelLine = new Table();
		labelLine.left();
		labelLine.add(nameLbl).left().minWidth(0f).spaceRight(6f);
		labelLine.add(targetPill).left();
		final Cell<Table> shadowCell = labelLine.add(shadowPill).left().spaceLeft(5f);
		labelLine.add().expandX();

		final MenuWidgets.SmoothSlider slider = new MenuWidgets.SmoothSlider(
				theme,
				sliderSpec[0], sliderSpec[1], fineStep,
				initVal, initial.formattedValue(),
				compact ? 66f : 72f,
				"ROOT_QS_MINUS_" + key.name(),
				"ROOT_QS_PLUS_" + key.name(),
				() -> stepPlaySettingFine(key, -1, fineStep, shiftStep, roundScale),
				() -> stepPlaySettingFine(key, 1, fineStep, shiftStep, roundScale),
				v -> commitPlaySettingNumber(key, v, roundScale),
				minBound, maxBound,
				key.type() == PlaySettingKey.Type.FLOAT,
				false,
				1.0,
				() -> formatPlayRawValue(key, false),
				this::onNumericEditStateChanged,
				"ROOT_QS_INPUT_" + key.name());
		slider.setTrackName("ROOT_QS_SLIDER_" + key.name());

		row.add(labelLine).growX().minWidth(0f).left().padBottom(4f).row();
		row.add(slider).growX().minWidth(0f);
		card.add(row).growX().minWidth(0f).row();

		inPlaceUpdaters.add(() -> {
			final InGameMenuController.SettingRow live = findPlaySettingRow(
					InGameMenuController.SettingGroup.SPEED_AND_COVER, key);
			if (live == null) return;
			final boolean focused = controller.getRootQuickSpeedFocusIndex() == rowIdx;
			row.setBackground(focused ? theme.selected : theme.row);
			nameLbl.setStyle(focused ? theme.emphasis : theme.normal);

			final boolean editable = live.isEditableAtTarget();
			if (!editable) {
				final String reason = controller.getExplicitEditTarget() == SettingTier.SKIN && key.allows(SettingTier.SKIN)
						? MenuI18n.t("ui.play.needSkinOverride")
						: MenuI18n.tf("ui.play.onlyTiers", InGameMenuController.allowedTiersLabel(key));
				targetPill.setBackground(theme.tagRestart);
				targetLbl.setText(reason);
				targetLbl.setStyle(theme.hint);
			} else {
				targetPill.setBackground(theme.tagNeutral);
				targetLbl.setText(MenuI18n.tf("ui.root.quickSpeedWrite", shortTierLabel(live.saveTarget())));
				targetLbl.setStyle(theme.secondary);
			}

			final boolean shadowed = editable
					&& live.saveTarget() != null
					&& live.sourceTier() != null
					&& live.sourceTier().ordinal() > live.saveTarget().ordinal();
			if (shadowed) {
				shadowPill.setVisible(true);
				shadowPill.pad(1f, 6f, 1f, 6f);
				shadowLbl.setText(MenuI18n.tf("ui.root.quickSpeedShadow", shortTierLabel(live.sourceTier())));
				shadowCell.spaceLeft(5f);
			} else {
				shadowPill.setVisible(false);
				shadowPill.pad(0f);
				shadowLbl.setText("");
				shadowCell.spaceLeft(0f);
			}
			labelLine.invalidateHierarchy();

			final float v = live.effectiveValue() instanceof Number n
					? (isDuration ? InGameMenuController.durationToGreenNumber(n.intValue()) : n.floatValue())
					: sliderSpec[0];
			slider.updateState(v, live.formattedValue(), !editable, live.hasSessionOverride(), focused);
		});
	}

	private static String shortTierLabel(SettingTier tier) {
		if (tier == null) {
			return MenuI18n.t("ui.play.pill.default");
		}
		return switch (tier) {
			case DEFAULT -> MenuI18n.t("ui.play.pill.default");
			case GLOBAL -> MenuI18n.t("ui.play.pill.global");
			case MODE -> MenuI18n.t("ui.play.pill.mode");
			case SKIN -> MenuI18n.t("ui.play.pill.skin");
			case SESSION -> MenuI18n.t("ui.play.pill.session");
		};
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
		card.setBackground(theme.transparentDrawable);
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

	// ---- View.PLAY_SETTINGS (2-Page Stitch E/F v2: Speed & Cover | Judge & Controls) -----------

	private void buildPlaySettingsBody(Table content, float contentW, boolean compact, boolean wideSplit) {
		final float ctrlH = 26f;
		final boolean playTwoCol = wideSplit || (!compact && contentW >= 680f);
		final float cardInnerW = playTwoCol
				? (contentW - 10f) * 0.5f - (compact ? 18f : 22f)
				: contentW - (compact ? 18f : 22f);
		final boolean tightCard = compact || cardInnerW < 410f;
		final InGameMenuController.PlaySettingsPage activePage = controller.getPlaySettingsPage();

		// Top compact scope & mode toolbar card (single-line on !compact including 1024x768)
		final Table controls = new Table();
		controls.setBackground(theme.transparentDrawable);
		controls.pad(7f, tightCard ? 9f : 12f, 7f, tightCard ? 9f : 12f);

		if (!wideSplit) {
			controls.add(buildPlayQuickJumpBar(compact)).growX().height(30f).padBottom(6f).row();
		} else {
			final Table heading = new Table();
			final Label name = truncate(MenuI18n.t("ui.nav.playSettings"), theme.title);
			name.setFontScale(theme.headline.getData().scaleX * 1.35f);
			heading.add(name).growX().minWidth(0f).left();
			heading.add(buildPlayQuickJumpBar(false)).height(31f).right();
			content.add(heading).height(40f).growX().row();
			addHairline(content);
		}

		final Label modeLbl = new Label(modeLabel(controller.getActiveMode()), theme.emphasis);
		final TextButton saveTargetBtn = button("", theme.link, () -> controller.cycleDefaultSaveTarget(1), true);
		saveTargetBtn.getLabel().setEllipsis(true);
		saveTargetBtn.getLabelCell().minWidth(0f);
		final TextButton editTargetBtn = button("", theme.link, () -> controller.cycleExplicitEditTarget(1), true);
		editTargetBtn.getLabel().setEllipsis(true);
		editTargetBtn.getLabelCell().minWidth(0f);
		final MenuWidgets.ToggleSwitch skinToggle = new MenuWidgets.ToggleSwitch(
				theme, controller.isSkinOverrideEnabled(), next -> controller.setSkinOverrideEnabled(next));
		skinToggle.setName("PLAY_SKIN_OVERRIDE");
		final TextButton undoAllBtn = button(MenuI18n.t("ui.play.undoAll"), theme.link, controller::undoAllSession, true);
		undoAllBtn.setName("PLAY_UNDO_ALL");
		undoAllBtn.getLabel().setEllipsis(true);
		undoAllBtn.getLabelCell().minWidth(0f);

		if (wideSplit || contentW >= 680f) {
			final float gapSm = tightCard ? 3f : 5f;
			final float gapMd = tightCard ? 6f : 10f;
			final float navBtnW = tightCard ? 22f : 26f;
			if (tightCard) {
				saveTargetBtn.pad(0f, 6f, 0f, 6f);
				editTargetBtn.pad(0f, 6f, 0f, 6f);
				undoAllBtn.pad(0f, 6f, 0f, 6f);
			}
			final Table bar = new Table();
			bar.left();
			if (!wideSplit) {
				if (!controller.isModeLocked()) {
					bar.add(button("<", theme.miniIconBtn, () -> controller.stepSelectedMode(-1), true))
							.size(navBtnW, ctrlH).spaceRight(gapSm);
				}
				bar.add(modeLbl).spaceRight(gapSm);
				if (!controller.isModeLocked()) {
					bar.add(button(">", theme.miniIconBtn, () -> controller.stepSelectedMode(1), true))
							.size(navBtnW, ctrlH).spaceRight(gapMd);
				}
			}
			bar.add(new Label(MenuI18n.t("ui.play.defaultSave"), theme.faint)).spaceRight(gapSm);
			bar.add(saveTargetBtn).height(ctrlH).spaceRight(gapMd);
			bar.add(new Label(MenuI18n.t("ui.play.editTarget"), theme.faint)).spaceRight(gapSm);
			bar.add(editTargetBtn).height(ctrlH);
			bar.add().expandX().minWidth(4f);
			bar.add(new Label(MenuI18n.t("ui.play.skinOverride"), theme.secondary)).padRight(gapSm);
			bar.add(skinToggle).padRight(gapMd);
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
			line2.add(theme.icon(Symbol.OVERRIDE_LAYER, theme.cSoft)).size(14f).spaceRight(5f);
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
			undoAllBtn.setDisabled(!controller.hasAnySessionOverrides());
		});

		final List<InGameMenuController.SettingRow> speedRows =
				controller.getSettingRows(InGameMenuController.SettingGroup.SPEED_AND_COVER);
		final List<InGameMenuController.SettingRow> judgeRows =
				controller.getSettingRows(InGameMenuController.SettingGroup.JUDGE_AND_TIMING);
		final List<InGameMenuController.SettingRow> ctrlRows =
				controller.getSettingRows(InGameMenuController.SettingGroup.CONTROLS_AND_ABORT);

		final boolean isJudgePage = activePage == InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS;
		if (!isJudgePage) {
			// Page 1: Speed & Cover (rows 0..6 | rows 7..13)
			final int splitAt = Math.min(7, speedRows.size());
			final Table leftSpeedCard = buildPlayGroupCard(
					Symbol.SPEED,
					MenuI18n.t("ui.play.speedGroup"),
					InGameMenuController.SettingGroup.SPEED_AND_COVER,
					speedRows.subList(0, splitAt), 0, compact, playTwoCol, cardInnerW, tightCard);
			final Table rightSpeedCard = buildPlayGroupCard(
					Symbol.COVER_HIDDEN,
					MenuI18n.t("ui.play.visibilityGroup"),
					InGameMenuController.SettingGroup.SPEED_AND_COVER,
					speedRows.subList(splitAt, speedRows.size()), splitAt, compact, playTwoCol, cardInnerW, tightCard);

			if (playTwoCol) {
				final Table band1 = new Table();
				band1.add(leftSpeedCard).uniformX().growX().top().fill().minWidth(0f).spaceRight(10f);
				band1.add(rightSpeedCard).uniformX().growX().top().fill().minWidth(0f);
				content.add(band1).growX().row();
			} else {
				content.add(leftSpeedCard).growX().row();
				content.add(rightSpeedCard).growX().row();
			}
		} else {
			// Page 2: Judge & Timing, Summary, and Controls & Abort.
			final int judgeStart = speedRows.size();
			final int ctrlStart = judgeStart + judgeRows.size();
			final Table judgeCard = buildPlayGroupCard(
					Symbol.JUDGE_TIMING,
					InGameMenuController.SettingGroup.JUDGE_AND_TIMING.label(),
					InGameMenuController.SettingGroup.JUDGE_AND_TIMING,
					judgeRows, judgeStart, compact, playTwoCol, cardInnerW, tightCard);
			final Table judgeSummaryCard = buildPlayJudgeSummaryCard(compact);
			final Table ctrlCard = buildPlayGroupCard(
					Symbol.MIXER,
					InGameMenuController.SettingGroup.CONTROLS_AND_ABORT.label(),
					InGameMenuController.SettingGroup.CONTROLS_AND_ABORT,
					ctrlRows, ctrlStart, compact, playTwoCol, cardInnerW, tightCard);

			if (playTwoCol) {
				final Table leftStack = new Table();
				leftStack.top().left();
				leftStack.add(judgeCard).growX().minWidth(0f).padBottom(10f).row();
				leftStack.add(judgeSummaryCard).growX().minWidth(0f).row();

				final Table band2 = new Table();
				band2.add(leftStack).uniformX().growX().top().minWidth(0f).spaceRight(10f);
				band2.add(ctrlCard).uniformX().growX().top().minWidth(0f);
				content.add(band2).growX().row();
			} else {
				content.add(judgeCard).growX().row();
				content.add(ctrlCard).growX().row();
				content.add(judgeSummaryCard).growX().row();
			}
		}

		// Bottom Guidance & Page-Flip Band
		final Table pageBand = new Table();
		pageBand.setName("PLAY_PAGE_BAND");
		pageBand.setBackground(theme.transparentDrawable);
		pageBand.pad(compact ? 7f : 8f, compact ? 9f : 12f, compact ? 7f : 8f, compact ? 9f : 12f);

		final String hintText = MenuI18n.t(isJudgePage ? "ui.play.footer.judgeHint" : "ui.play.footer.speedHint");
		final TextButton flipBtn = button(
				MenuI18n.t(isJudgePage ? "ui.play.footer.toSpeed" : "ui.play.footer.toJudge"),
				theme.primarySmall,
				() -> controller.setPlaySettingsPage(isJudgePage
						? InGameMenuController.PlaySettingsPage.SPEED_AND_COVER
						: InGameMenuController.PlaySettingsPage.JUDGE_AND_CONTROLS),
				true);
		flipBtn.setName("PLAY_PAGE_FLIP");
		flipBtn.getLabel().setEllipsis(true);
		flipBtn.getLabelCell().minWidth(0f);

		if (compact) {
			final Label bandHint = new Label(hintText, theme.faint);
			bandHint.setWrap(true);
			pageBand.add(bandHint).growX().minWidth(0f).left().padBottom(6f).row();
			pageBand.add(flipBtn).growX().minWidth(0f).height(ctrlH);
		} else {
			pageBand.add(truncate(hintText, theme.faint)).growX().minWidth(0f).left().padRight(10f);
			pageBand.add(flipBtn).height(ctrlH).right();
		}
		content.add(pageBand).growX().row();
	}

	private Table buildPlayJudgeSummaryCard(boolean compact) {
		final Table card = new Table();
		card.setName("PLAY_JUDGE_SUMMARY_CARD");
		card.setBackground(theme.transparentDrawable);
		card.pad(compact ? 8f : 11f, compact ? 9f : 12f, compact ? 8f : 11f, compact ? 9f : 12f);
		card.top().left();

		addCardHeader(card, Symbol.OVERRIDE_LAYER, MenuI18n.t("ui.play.judgeSummaryTitle"), null);

		final Label offsetVal = addFlatSummaryRow(card, MenuI18n.t("ui.play.judgeSummaryOffset"), compact);
		addHairline(card);
		final Label tapVal = addFlatSummaryRow(card, MenuI18n.t("ui.play.judgeSummaryTap"), compact);
		addHairline(card);
		final Label escVal = addFlatSummaryRow(card, MenuI18n.t("ui.play.judgeSummaryEsc"), compact);
		addHairline(card);
		final Label comboVal = addFlatSummaryRow(card, MenuI18n.t("ui.play.judgeSummaryCombo"), compact);
		addHairline(card);
		final Label scratchVal = addFlatSummaryRow(card, MenuI18n.t("ui.play.judgeSummaryScratch"), compact);
		addHairline(card);

		final Label noteLbl = new Label(MenuI18n.t("ui.play.tapGap") + "\n" + MenuI18n.t("ui.play.judgeScopeNote"), theme.faint);
		noteLbl.setWrap(true);
		card.add(noteLbl).growX().minWidth(0f).left().padTop(5f).row();

		inPlaceUpdaters.add(() -> {
			final List<InGameMenuController.SettingRow> all = controller.getSettingRows();
			offsetVal.setText(findSettingFormatted(all, PlaySettingKey.JUDGETIMING, "-"));
			tapVal.setText(findSettingFormatted(all, PlaySettingKey.ESC_SHORT_PRESS_DURATION, "-"));
			escVal.setText(findSettingFormatted(all, PlaySettingKey.ESC_ABORT_PRESS_DURATION, "-"));
			comboVal.setText(findSettingFormatted(all, PlaySettingKey.EXIT_PRESS_DURATION, "-"));
			scratchVal.setText(findSettingFormatted(all, PlaySettingKey.ANALOG_SCRATCH_HISPEED, "-"));
		});
		return card;
	}

	private Label addFlatSummaryRow(Table card, String labelText, boolean compact) {
		final Table row = new Table();
		row.pad(compact ? 3f : 4f, 4f, compact ? 3f : 4f, 4f);
		row.add(truncate(labelText, theme.faint)).left().minWidth(0f).padRight(8f);
		final Label val = truncate("-", theme.emphasis);
		val.setAlignment(Align.right);
		row.add(val).growX().minWidth(0f).right();
		card.add(row).growX().minWidth(0f).row();
		return val;
	}

	private Table buildPlayGroupCard(
			Symbol headerIcon,
			String title,
			InGameMenuController.SettingGroup group,
			List<InGameMenuController.SettingRow> rows,
			int startGlobalIdx,
			boolean compact,
			boolean twoColCard,
			float cardInnerW,
			boolean tightCard) {
		final Table card = new Table();
		card.pad(2f, compact ? 4f : 6f, 0f, compact ? 4f : 6f);
		card.top().left();
		final Table head = new Table();
		final Label number = new Label(startGlobalIdx == 0 || headerIcon == Symbol.JUDGE_TIMING ? "01" : "02", theme.kicker);
		number.setColor(theme.mode == MenuTheme.PaletteMode.LIGHT ? theme.cAccent : theme.cDanger);
		head.add(number).spaceRight(9f);
		head.add(truncate(title, theme.emphasis)).minWidth(0f).left().growX();
		card.add(head).growX().height(compact ? 28f : 35f).row();
		addHairline(card);
		for (int i = 0; i < rows.size(); i++) {
			if (i > 0) {
				addHairline(card);
			}
			final InGameMenuController.SettingRow r = rows.get(i);
			buildPlaySettingRow(card, group, r.key(), startGlobalIdx + i, r, compact, twoColCard, cardInnerW, tightCard);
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
			boolean twoColCard,
			float cardInnerW,
			boolean tightCard) {
		final Table item = new Table();
		item.setBackground(theme.row);
		item.pad(tightCard ? 3f : 4f, 6f, tightCard ? 3f : 4f, 6f);


		final Label nameLbl = truncate(initialRow.label(), theme.normal);

		final TextButton sourcePillBtn = new TextButton(shortTierLabel(initialRow.sourceTier()), theme.link);
		sourcePillBtn.setName("PLAY_SOURCE_" + key.name());
		sourcePillBtn.pad(1f, 6f, 1f, 6f);
		sourcePillBtn.addListener(new ChangeListener() {
			@Override
			public void changed(ChangeEvent event, Actor actor) {
				if (!sourcePillBtn.isDisabled()) {
					controller.toggleSourcePopover(key);
				}
			}
		});

		final Table nextTagBox = key.applyTiming() == ApplyTiming.NEXT_PLAY
				? theme.solidBadge(MenuI18n.t("ui.play.timing.nextPlay"), theme.hint, theme.transparentDrawable)
				: null;

		final boolean isSegmentedKey = !compact
				&& (key == PlaySettingKey.FIX_HISPEED || key == PlaySettingKey.NOTE_VISIBILITY);
		final boolean isTightFullWidthKey = tightCard && (isSegmentedKey || playSliderSpec(key) != null);
		final Table controlHolder = new Table();
		final java.util.function.Consumer<InGameMenuController.SettingRow> controlUpdater =
				createPlaySettingControl(controlHolder, key, initialRow, compact, twoColCard, tightCard);

		final boolean stackRow;
		if (compact) {
			stackRow = true;
		} else {
			final float estPillW = Math.max(sourcePillBtn.getPrefWidth(), 44f);
			final float leftPref = nameLbl.getPrefWidth() + 5f + estPillW
					+ (nextTagBox != null ? 4f + nextTagBox.getPrefWidth() : 0f);
			controlHolder.pack();
			final float ctrlPref = Math.max(controlHolder.getPrefWidth(), controlHolder.getMinWidth());
			stackRow = isTightFullWidthKey || (leftPref + ctrlPref + 14f > cardInnerW);
		}

		if (stackRow) {
			final Table top = new Table();
			top.left();
			top.add(nameLbl).left().minWidth(0f).spaceRight(5f);
			top.add(sourcePillBtn).left().height(20f).spaceRight(nextTagBox != null ? 4f : 0f);
			if (nextTagBox != null) {
				top.add(nextTagBox).left();
			}
			top.add().expandX();
			item.add(top).growX().minWidth(0f).row();
			if (isTightFullWidthKey || compact) {
				item.add(controlHolder).growX().minWidth(0f).padTop(3f).row();
			} else {
				item.add(controlHolder).right().padTop(3f).row();
			}
		} else {
			final Table mainLine = new Table();
			mainLine.left();
			final Table left = new Table();
			left.left();
			left.add(nameLbl).left().minWidth(0f).spaceRight(5f);
			left.add(sourcePillBtn).left().height(20f).spaceRight(nextTagBox != null ? 4f : 0f);
			if (nextTagBox != null) {
				left.add(nextTagBox).left();
			}
			left.add().expandX();
			mainLine.add(left).growX().minWidth(0f).left().padRight(6f);
			mainLine.add(controlHolder).right();
			item.add(mainLine).growX().minWidth(0f).row();
		}

		// Inline Source Action Strip (expanded only when this row's source pill is toggled open)
		final boolean popoverOpen = controller.getSourcePopoverKey() == key;
		final Label popInfoLbl;
		final TextButton popUndoBtn;
		final Cell<TextButton> popUndoCell;
		final TextButton popFollowBtn;
		final TextButton popDefBtn;
		final Table popActions;
		if (popoverOpen) {
			final Table pop = new Table();
			pop.setName("PLAY_SOURCE_POPOVER");
			pop.setBackground(theme.subCardBg);
			pop.pad(5f, 8f, 5f, 8f);
			pop.left();

			final boolean stackPop = twoColCard || compact;
			if (stackPop) {
				popInfoLbl = new Label("", theme.secondary);
				popInfoLbl.setWrap(true);
			} else {
				popInfoLbl = truncate("", theme.secondary);
			}
			popUndoBtn = initialRow.hasSessionOverride()
					? button(MenuI18n.t("ui.play.undo"), theme.quiet, () -> controller.undoSession(key), true)
					: null;
			if (popUndoBtn != null) {
				popUndoBtn.setName("PLAY_ROW_UNDO");
				popUndoBtn.pad(0f, 6f, 0f, 6f);
			}
			popFollowBtn = button(MenuI18n.t("ui.play.follow"), theme.quiet, () -> controller.resetToInherit(key), true);
			popFollowBtn.setName("PLAY_ROW_FOLLOW");
			popFollowBtn.pad(0f, 6f, 0f, 6f);
			popDefBtn = button(MenuI18n.t("ui.play.default"), theme.quiet, () -> controller.resetToDefault(key), true);
			popDefBtn.setName("PLAY_ROW_DEFAULT");
			popDefBtn.pad(0f, 6f, 0f, 6f);
			final TextButton popCloseBtn = button(MenuI18n.t("ui.play.popover.close"), theme.link,
					controller::closeSourcePopover, true);
			popCloseBtn.setName("PLAY_ROW_CLOSE");
			popCloseBtn.pad(0f, 5f, 0f, 5f);

			popActions = new Table();
			popActions.defaults().height(22f).spaceRight(4f);
			if (popUndoBtn != null) {
				popUndoCell = popActions.add(popUndoBtn);
			} else {
				popUndoCell = null;
			}
			popActions.add(popFollowBtn);
			popActions.add(popDefBtn);
			popActions.add(popCloseBtn).spaceRight(0f);

			if (stackPop) {
				pop.add(popInfoLbl).growX().minWidth(0f).left().padBottom(4f).row();
				pop.add(popActions).right();
			} else {
				pop.add(popInfoLbl).growX().minWidth(0f).left().padRight(8f);
				pop.add(popActions).right();
			}
			item.add(pop).growX().minWidth(0f).padTop(5f).row();
		} else {
			popInfoLbl = null;
			popUndoBtn = null;
			popUndoCell = null;
			popFollowBtn = null;
			popDefBtn = null;
			popActions = null;
		}
		card.add(item).growX().minWidth(0f).minHeight(compact ? 32f : Math.min(53f, stage.getHeight() * .055f)).row();

		inPlaceUpdaters.add(() -> {
			final InGameMenuController.SettingRow row = findPlaySettingRow(group, key);
			if (row == null) return;
			final boolean focused = controller.getFocusedIndex() == rowIdx;
			final boolean editable = row.isEditableAtTarget();
			item.setBackground(focused ? theme.selected : theme.row);
			nameLbl.setStyle(focused ? theme.emphasis : theme.normal);

			if (!editable) {
				sourcePillBtn.setText(MenuI18n.t("ui.play.pill.readonly"));
				sourcePillBtn.setStyle(sourcePillWarn);
			} else {
				sourcePillBtn.setText(shortTierLabel(row.sourceTier()));
				sourcePillBtn.setStyle(row.hasSessionOverride() ? sourcePillWarn : theme.link);
			}
			if (nextTagBox != null) {
				nextTagBox.setVisible(editable);
			}

			if (popInfoLbl != null) {
				if (!editable) {
					final String reason = controller.getExplicitEditTarget() == SettingTier.SKIN && key.allows(SettingTier.SKIN)
							? MenuI18n.t("ui.play.needSkinOverride")
							: MenuI18n.tf("ui.play.onlyTiers", InGameMenuController.allowedTiersLabel(key));
					popInfoLbl.setText(MenuI18n.tf("ui.play.popover.readonlyInfo",
							row.formattedValue(), shortTierLabel(row.sourceTier()), reason));
					popInfoLbl.setStyle(theme.hint);
				} else {
					popInfoLbl.setText(MenuI18n.tf("ui.play.popover.info",
							row.formattedValue(), shortTierLabel(row.sourceTier()), shortTierLabel(row.saveTarget())));
					popInfoLbl.setStyle(theme.secondary);
				}
				if (popUndoBtn != null && popUndoCell != null) {
					final boolean hasSess = row.hasSessionOverride();
					popUndoBtn.setVisible(hasSess);
					popUndoBtn.setDisabled(!hasSess);
					if (!hasSess) {
						popUndoBtn.setText("");
						popUndoBtn.pad(0f);
						popUndoCell.width(0f).spaceRight(0f);
						if (popActions != null) popActions.invalidateHierarchy();
					}
				}
				if (popFollowBtn != null) {
					popFollowBtn.setDisabled(!editable);
				}
				if (popDefBtn != null) {
					popDefBtn.setDisabled(!editable);
				}
			}

			controlUpdater.accept(row);
			if (focused || popoverOpen) focusedScrollTarget = item;
		});
	}

	private java.util.function.Consumer<InGameMenuController.SettingRow> createPlaySettingControl(
			Table holder, PlaySettingKey key, InGameMenuController.SettingRow initial,
			boolean compact, boolean twoColCard, boolean tightCard) {
		final float h = 25f;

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
					theme, opts, initVal, h - 2f, v -> controller.setSettingValue(key, v), false, tightCard);
			if (tightCard) {
				holder.add(bar).growX().minWidth(0f);
			} else {
				holder.add(bar).right();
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
					theme, opts, initVal, h - 2f, v -> controller.setSettingValue(key, v), false, tightCard);
			if (tightCard) {
				holder.add(bar).growX().minWidth(0f);
			} else {
				holder.add(bar).right();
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
			final float sliderValW = Math.max(compact ? 66f : 62f,
					(float) Math.ceil(measureNormalTextWidth("20.00x")) + 18f);
			final MenuWidgets.SmoothSlider slider = new MenuWidgets.SmoothSlider(
					theme,
					sliderSpec[0], sliderSpec[1], fineStep,
					initVal, initial.formattedValue(),
					sliderValW,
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
			if (compact || tightCard) {
				holder.add(slider).growX().minWidth(0f);
			} else {
				final float sliderW = Math.max(220f,
						(float) Math.ceil(Math.max(slider.getMinWidth(), slider.getPrefWidth())));
				holder.add(slider).width(sliderW).right();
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
			final boolean isDuration = key == PlaySettingKey.DURATION;
			final boolean isPercent = key == PlaySettingKey.LANECOVER
					|| key == PlaySettingKey.LIFT || key == PlaySettingKey.HIDDEN;
			final float fineStep;
			final float shiftStep;
			final float roundScale;
			if (sliderSpec != null) {
				fineStep = sliderSpec[2];
				shiftStep = sliderSpec[3];
				roundScale = sliderSpec[4];
			} else if (key == PlaySettingKey.LANECOVER_MARGIN_LOW) {
				fineStep = 0.001f; shiftStep = 0.01f; roundScale = 1000f;
			} else if (key == PlaySettingKey.LANECOVER_MARGIN_HIGH) {
				fineStep = 0.005f; shiftStep = 0.05f; roundScale = 1000f;
			} else {
				fineStep = 10f; shiftStep = 50f; roundScale = 1f;
			}
			final boolean allowDecimal = key.type() == PlaySettingKey.Type.FLOAT;
			final boolean allowNegative = !isDuration && key.min() < 0.0;
			final double displayScale = isPercent ? 100.0 : 1.0;
			final double minBound = isDuration ? InGameMenuController.GREEN_NUMBER_MIN : key.min();
			final double maxBound = isDuration ? InGameMenuController.GREEN_NUMBER_MAX : key.max();
			final TextButton minus = button("-", theme.miniIconBtn,
					() -> stepPlaySettingFine(key, -1, fineStep, shiftStep, roundScale), true);
			minus.setName("PLAY_MINUS_" + key.name());
			final TextButton plus = button("+", theme.miniIconBtn,
					() -> stepPlaySettingFine(key, 1, fineStep, shiftStep, roundScale), true);
			plus.setName("PLAY_PLUS_" + key.name());
			final MenuWidgets.NumericInput numInput = new MenuWidgets.NumericInput(
					theme,
					minBound, maxBound,
					allowDecimal, allowNegative, displayScale,
					initial.formattedValue(),
					() -> formatPlayRawValue(key, isPercent),
					committed -> commitPlaySettingNumber(key, (float) committed, roundScale),
					this::onNumericEditStateChanged);
			numInput.setAlignment(Align.center);
			numInput.setName("PLAY_INPUT_" + key.name());
			final float btnW = compact ? 26f : (tightCard ? 22f : 24f);
			final float stepGap = compact ? 4f : (tightCard ? 2f : 3f);
			final float inputW = compact
					? Math.max(96f, computePlayNumericInputWidth(key, initial, false))
					: computePlayNumericInputWidth(key, initial, tightCard);
			holder.add(minus).size(btnW, h).spaceRight(stepGap);
			holder.add(numInput).width(inputW).height(h);
			holder.add(plus).size(btnW, h).padLeft(stepGap);
			return row -> {
				boolean editable = row.isEditableAtTarget();
				minus.setDisabled(!editable);
				plus.setDisabled(!editable);
				numInput.updateDisplay(row.formattedValue(), !editable,
						!editable ? theme.faint : (row.hasSessionOverride() ? theme.hint : theme.normal));
			};
		}

		final TextButton minus = button("<", theme.miniIconBtn, () -> controller.stepSetting(key, -1), true);
		final TextButton plus = button(">", theme.miniIconBtn, () -> controller.stepSetting(key, 1), true);
		final Label val = truncate(initial.formattedValue(), theme.normal);
		val.setAlignment(Align.center);
		final float btnW = compact ? 26f : 24f;
		final float stepGap = compact ? 4f : 3f;
		final float valW = compact ? 114f : 68f;
		holder.add(minus).size(btnW, h).spaceRight(stepGap);
		holder.add(val).width(valW);
		holder.add(plus).size(btnW, h).padLeft(stepGap);
		return row -> {
			boolean editable = row.isEditableAtTarget();
			minus.setDisabled(!editable);
			plus.setDisabled(!editable);
			val.setText(row.formattedValue());
			val.setStyle(!editable ? theme.faint : (row.hasSessionOverride() ? theme.hint : theme.normal));
		};
	}

	private float measureNormalTextWidth(String text) {
		if (text == null || text.isEmpty() || theme == null || theme.normal == null || theme.normal.font == null) {
			return 0f;
		}
		final GlyphLayout layout = new GlyphLayout(theme.normal.font, text);
		return layout.width;
	}

	private float computePlayNumericInputWidth(
			PlaySettingKey key, InGameMenuController.SettingRow initial, boolean tightCard) {
		final float baseMin = tightCard ? 72f : 74f;
		if (key == null) {
			return baseMin;
		}
		float maxTextW = 0f;
		maxTextW = Math.max(maxTextW, measureNormalTextWidth(
				InGameMenuController.formatSettingValue(key, Double.valueOf(key.min()))));
		maxTextW = Math.max(maxTextW, measureNormalTextWidth(
				InGameMenuController.formatSettingValue(key, Double.valueOf(key.max()))));
		if (key == PlaySettingKey.DURATION) {
			maxTextW = Math.max(maxTextW, measureNormalTextWidth("6000"));
		}
		if (initial != null && initial.formattedValue() != null) {
			maxTextW = Math.max(maxTextW, measureNormalTextWidth(initial.formattedValue()));
		}
		return Math.max(baseMin, (float) Math.ceil(maxTextW) + 22f);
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
			case ESC_SHORT_PRESS_DURATION -> new float[] { 50f, 500f, 10f, 50f, 1f };
			case ESC_ABORT_PRESS_DURATION -> new float[] { 200f, 10000f, 10f, 100f, 1f };
			case EXIT_PRESS_DURATION -> new float[] { 0f, 100000f, 100f, 1000f, 1f };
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

	// Random & Training: edit, scoring and history share the same controller state.
	private InGameMenuController.TrainerPage lastTrainerPage;

	private void buildRandomTrainerBody(Table content, float contentW, boolean compact, boolean wideSplit) {
		final var rt = controller.getRandomTrainerMenuController();
		if (rt == null) {
			content.add(new Label(MenuI18n.t("rt.ui.notReady"), theme.faint)).row();
			return;
		}
		final var page = controller.getTrainerPage();
		final Table top = new Table();
		final Label title = truncate(MenuI18n.t("ui.nav.randomTrainer"), theme.title);
		title.setFontScale(theme.headline.getData().scaleX * (compact ? 1f : 1.35f));
		final Table tabs = new Table();
		tabs.right();
		for (var next : InGameMenuController.TrainerPage.values()) {
			final boolean selected = page == next;
			final var style = new TextButton.TextButtonStyle(theme.link);
			style.font = selected ? theme.smallBold : theme.small;
			style.fontColor = selected ? theme.cText : theme.cMuted;
			final TextButton tab = button(MenuI18n.t(next.labelKey), style, () -> {
				if (controller.getTrainerPage() == next) return;
				controller.setTrainerPage(next);
				rebuildIfNeeded(true);
			}, compact);
			tab.setName("RT_TAB_" + next);
			tab.pad(0f);
			final Table cell = new Table();
			cell.add(tab).height(compact ? 27f : 32f).growX().row();
			if (selected) cell.add(new Image(theme.solid.tint(theme.cAccent))).height(2f).growX();
			else cell.add().height(2f);
			tabs.add(cell).spaceLeft(compact ? 14f : 24f);
		}
		if (contentW < tabs.getPrefWidth() + 180f) {
			top.add(title).growX().left().row();
			top.add(tabs).left();
		} else {
			top.add(title).growX().minWidth(0f).left();
			top.add(tabs).right();
		}
		content.add(top).growX().padTop(compact ? 1f : 7f).padBottom(compact ? 3f : 11f).row();
		switch (page) {
			case ORDER -> buildArrangement(content, contentW, compact, wideSplit, rt);
			case TRAINING -> buildTraining(content, contentW, compact, rt);
			case RECENT -> buildRecent(content, contentW, compact, rt);
		}
	}

	private void buildTraining(Table content, float contentW, boolean compact, RandomTrainerMenuController rt) {
		final var rtc = rt.getConfig();
		final float btnH = compact ? 26f : 30f;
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
		judgeControls.add(judgeVal).width(compact ? 116f : 154f).height(btnH - 2f);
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

		final Table training = new Table();
		final Table scoring = new Table();
		training.top().left();
		scoring.top().left();
		addOverviewTitle(training, "01", MenuI18n.t("rt.ui.heading.training"), resetTrainBtn, compact);
		addOverviewTitle(scoring, "02", MenuI18n.t("rt.page.scoring"), null, compact);
		final float height = compact ? 40f : 51f;
		for (Table row : new Table[]{speedRow, judgeRow, constrainedTrainRow}) {
			training.add(row).growX().minHeight(height).row();
			addHairline(training);
		}
		for (Table row : new Table[]{manualIrRow, constrainedIrRow}) {
			scoring.add(row).growX().minHeight(height).row();
			addHairline(scoring);
		}
		final Label gauge = overviewAction(scoring, "RT_GAUGE", MenuI18n.t("ui.home.gauge"),
				controller.isMenuGaugeEditable() ? () -> openHeaderChoice("RT_GAUGE", GAUGE_LABELS,
						controller.getMenuGauge(), controller::setMenuGauge) : null, compact);
		addTrainerColumns(content, contentW, training, scoring);
		final Table bottom = new Table();
		final Label note = truncate("", theme.secondary);
		bottom.add(note).growX().minWidth(0f).left().padRight(8f);
		bottom.add(resetAllBtn).height(btnH + 2f).right();
		content.add(bottom).growX().padTop(14f).row();
		inPlaceUpdaters.add(() -> {
			final var fId = focusedRandomTrainerRowId(rt);
			final var curCfg = rt.getConfig();
			gauge.setText(GAUGE_LABELS.get(controller.getMenuGauge()));
			note.setText(rt.previewProvenance().localScoreEligible() ? MenuI18n.t("rt.ui.policy.ranked")
					: MenuI18n.t("ui.alert.training"));
			resetTrainBtn.setStyle(fId == RandomTrainerMenuController.RowId.RESET_TRAINING ? theme.focusAction : theme.quiet);
			if (fId == RandomTrainerMenuController.RowId.RESET_TRAINING) focusedScrollTarget = resetTrainBtn;
			if (fId == RandomTrainerMenuController.RowId.RESET_ALL) focusedScrollTarget = resetAllBtn;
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

	private void addTrainerColumns(Table content, float width, Table left, Table right) {
		if (width < 735f) {
			content.add(left).growX().row();
			content.add(right).growX().padTop(8f).row();
			return;
		}
		final float gap = Math.min(56f, width * .048f);
		final float half = (width - gap) * .5f;
		final Table band = new Table();
		band.add(left).width(half).top().spaceRight(gap);
		band.add(right).width(half).top();
		content.add(band).growX().row();
	}

	private void buildRecent(Table content, float contentW, boolean compact, RandomTrainerMenuController rt) {
		final int side = rt.getActiveSide();
		final var patterns = rt.getRecentPatterns(side);
		final Table heading = new Table();
		if (rt.isDoublePlayMode()) {
			for (int index = 0; index < 2; index++) {
				final int target = index;
				TextButton option = button(index == 0 ? "1P" : "2P",
						index == side ? theme.primarySmall : theme.link, () -> {
							rt.setActiveSide(target);
							controller.markDirty();
						}, true);
				option.setName("RT_HISTORY_SIDE_" + index);
				heading.add(option).height(30f).spaceRight(6f);
			}
		} else heading.add(new Label(rt.getVisualSideLabel(), theme.emphasis)).padRight(10f);
		heading.add(truncate(MenuI18n.t("rt.page.historyHint"), theme.faint)).left().growX().minWidth(0f);
		content.add(heading).growX().padTop(7f).row();
		addHairline(content);
		if (patterns.isEmpty()) {
			Label empty = new Label(MenuI18n.t("rt.page.empty"), theme.secondary);
			empty.setName("RT_HISTORY_EMPTY");
			empty.setWrap(true);
			content.add(empty).growX().padTop(20f).row();
			return;
		}
		for (int i = 0; i < patterns.size(); i++) {
			final int index = i;
			final int[] pat = patterns.get(i);
			final boolean compatible = pat != null && pat.length == rt.getLaneCount(side);
			final String code = pat == null ? "-" : RandomTrainerConfig.formatLaneDigits(pat);
			final TextButton restore = button(MenuI18n.t("rt.page.restore"), theme.link, () -> {
				if (rt.lockRecentPattern(side, index)) controller.setTrainerPage(InGameMenuController.TrainerPage.ORDER);
				controller.markDirty();
			}, true);
			restore.setName("RT_RECENT_" + i);
			restore.setDisabled(!compatible);
			final Table row = new Table();
			row.add(new Label(i < 9 ? "0" + (i+1) : Integer.toString(i+1), theme.faint)).width(34f);
			final Label label = new Label(compatible ? code : MenuI18n.tf("rt.ui.recentLanes", code, pat == null ? 0 : pat.length),
					compatible ? theme.normal : theme.hint);
			label.setWrap(true);
			row.add(label).growX().minWidth(0f).left().padRight(10f);
			row.add(restore).height(32f).right();
			content.add(row).growX().minHeight(compact ? 35f : 42f).row();
			addHairline(content);
			inPlaceUpdaters.add(() -> {
				final boolean selected = controller.getFocusedIndex() == index;
				row.setBackground(selected ? theme.selected : theme.row);
				if (selected) focusedScrollTarget = row;
			});
		}
	}

	private static float toolWidthFor(float width) {
		return Math.min(490f, width * .47f);
	}

	private void buildArrangement(Table content, float contentW, boolean compact, boolean wideSplit,
			RandomTrainerMenuController rt) {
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

		final Table keyWell = new Table();
		keyWell.setBackground(theme.transparentDrawable);
		keyWell.pad(compact ? 7f : 9f);

		final Table codeBox = new Table();
		codeBox.setBackground(theme.transparentDrawable);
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

		final boolean splitControls = !dp && contentW >= 790f
				&& (activeMode == Mode.BEAT_7K || activeMode == Mode.BEAT_5K);
		final Table tbHeader = new Table();
		tbHeader.left();
		final Label tbSideLbl = new Label(sideLabel, theme.accent);
		if (splitControls && visualDeckSide == 1) {
			tbHeader.add(truncate(MenuI18n.t("rt.page.tools"), theme.faint)).width(toolWidthFor(contentW)).left();
		}
		tbHeader.add(tbSideLbl).left().spaceRight(compact ? 5f : 8f);
		if (is24k) tbHeader.add().growX();
		else tbHeader.add(codeBox).growX().minWidth(0f).height(26f).spaceRight(compact ? 5f : 8f);
		final Table toolbox = new Table();
		final TextButton[] actions = {tbNormalBtn, tbMirrorBtn, tbRandomBtn, tbGroupBtn, tbLockBtn};
		final Label[] captions = new Label[actions.length];
		final float toolWidth = toolWidthFor(contentW);
		for (int index = 0; index < actions.length; index++) {
			final TextButton action = actions[index];
			if (splitControls) {
				final Label main = action.getLabel();
				final Label caption = truncate(MenuI18n.t("rt.tool." + index), theme.secondary);
				captions[index] = caption;
				action.clearChildren();
				action.pad(0f);
				main.setFontScale(theme.small.getData().scaleX * 1.38f);
				caption.setAlignment(Align.center);
				action.add(main).center().minWidth(0f).padBottom(5f).row();
				action.add(caption).center().minWidth(0f).growX();
				toolbox.add(action).width((toolWidth-20f) / 5f).height(compact ? 55f : 82f).spaceRight(5f);
			} else {
				toolbox.add(action).size(tbBtnW, 29f).spaceRight(4f);
			}
		}
		if (!splitControls) tbHeader.add(toolbox).right();
		else if (visualDeckSide == 0) {
			tbHeader.add(truncate(MenuI18n.t("rt.page.tools"), theme.faint)).width(toolWidth).left();
		}
		keyWell.add(tbHeader).growX().minWidth(0f).padBottom(8f).row();

		final Label cueLbl = truncate("", theme.faint);
		cueLbl.setAlignment(Align.left);


		if (rt.isStoredFixedLanesLengthMismatch(side)) {
			final Label mismatch = new Label(MenuI18n.t("rt.ui.mismatch"), theme.hint);
			mismatch.setWrap(true);
			keyWell.add(mismatch).growX().minWidth(0f).left().padBottom(4f).row();
		}

		final MenuWidgets.KeyDeckWidget deck = new MenuWidgets.KeyDeckWidget(
				theme, activeMode, visualDeckSide, rtc.isIncludeScratch(), compact,
				is24k ? Math.max(440f, contentW - (compact ? 24f : 44f)) : 0f,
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
		deck.showGroupLabels();
		if (splitControls) {
			final Table pair = new Table();
			pair.setName("RT_SIDE_TOOLS");
			final Table keys = new Table();
			final RotatingTurntableActor idleDisc = new RotatingTurntableActor(theme, null, visualDeckSide, "SC");
			idleDisc.setName("RT_SCRATCH_PREVIEW");
			idleDisc.setTouchable(Touchable.disabled);
			final float disc = Math.max(42f, Math.min(76f, contentW * .071f));
			if (!rtc.isIncludeScratch() && visualDeckSide == 0) keys.add(idleDisc).size(disc).padRight(10f);
			keys.add(deck).minWidth(0f).left();
			if (!rtc.isIncludeScratch() && visualDeckSide == 1) keys.add(idleDisc).size(disc).padLeft(10f);
			if (visualDeckSide == 1) pair.add(toolbox).width(toolWidth).left();
			pair.add(keys).growX().minWidth(0f).align(visualDeckSide == 0 ? Align.left : Align.right);
			if (visualDeckSide == 0) pair.add(toolbox).width(toolWidth).right();
			keyWell.add(pair).growX().minWidth(0f).row();
		} else {
			keyWell.add(deck).growX().minWidth(0f).row();
		}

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
			keyCard.setBackground(theme.transparentDrawable);
			keyCard.pad(compact ? 7f : 10f);
			if (dpSideBar != null) {
				keyCard.add(dpSideBar).growX().minWidth(0f).padBottom(7f).row();
			}
			keyCard.add(keyWell).growX().minWidth(0f).row();
			content.add(keyCard).growX().row();
			band1FocusContainer = keyCard;
		} else if (dp) {
			// Wide DP: 1P Card Left | 2P Card Right (active side gets interactive keyWell, inactive gets summary)
			final float activeW = Math.max(460f, Math.round((contentW - 10f) * .5f));
			final float inactiveW = Math.max(320f, contentW - activeW - 10f);

			final Table card1P = new Table();
			card1P.setBackground(theme.transparentDrawable);
			card1P.pad(9f);
			card1P.top().left();
			final Table head1P = new Table();
			head1P.left();
			head1P.add(dp1pBtn).height(26f).maxWidth(180f).left();
			head1P.add().expandX();
			card1P.add(head1P).growX().minWidth(0f).padBottom(6f).row();

			final Table card2P = new Table();
			card2P.setBackground(theme.transparentDrawable);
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
			final MenuWidgets.KeyDeckWidget secondDeck = new MenuWidgets.KeyDeckWidget(
					theme, activeMode, otherSideIdx, rtc.isIncludeScratch(), false, inactiveW < 420f, ignored -> {});
			secondDeck.showGroupLabels();
			secondDeck.setTouchable(Touchable.disabled);
			secondDeck.setName("RT_OTHER_SIDE");
			for (int i = 0; i < secondDeck.getPadCount(); i++) secondDeck.getPad(i).setName("RT_OTHER_" + i);
			otherWell.add(secondDeck).left().padTop(6f).row();
			inPlaceUpdaters.add(() -> secondDeck.refreshToolbox(rt.getEffectiveFixedLanes(otherSideIdx),
					rt.getEffectiveLockedPositions(otherSideIdx), rt.isToolboxGroupActive(otherSideIdx),
					rt.isToolboxLockRandomActive(otherSideIdx), rt.isToolboxRandomActive(otherSideIdx),
					-1, idx -> rt.getLaneLabel(otherSideIdx, idx)));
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
			content.add(keyWell).growX().minWidth(0f).row();
			band1FocusContainer = keyWell;
		}
		content.add(cueLbl).growX().minWidth(0f).height(17f).row();
		addHairline(content);

		// Arrangement controls. The score rules and history are separate pages.
		final TextButton shiftLeftBtn = button(MenuI18n.t("rt.ui.shiftLeft"), theme.link, () -> {
			rt.applyShiftPreset(side, 1);
			controller.markDirty();
		}, true);
		shiftLeftBtn.setName("RT_PRESET_SHIFT_LEFT");
		shiftLeftBtn.getLabel().setEllipsis(true);

		final TextButton shiftRightBtn = button(MenuI18n.t("rt.ui.shiftRight"), theme.link, () -> {
			rt.applyShiftPreset(side, -1);
			controller.markDirty();
		}, true);
		shiftRightBtn.setName("RT_PRESET_SHIFT_RIGHT");
		shiftRightBtn.getLabel().setEllipsis(true);

		final TextButton randomOnceBtn = button(MenuI18n.t("rt.ui.randomOnce"), theme.primarySmall, () -> {
			rt.applyRandomPreset(side);
			controller.markDirty();
		}, true);
		randomOnceBtn.setName("RT_PRESET_RANDOM");
		randomOnceBtn.getLabel().setEllipsis(true);

		final TextButton fromReplayBtn = button(MenuI18n.t("rt.ui.fromReplay"), theme.link, () -> {
			rt.extractFromCurrentReplay(side);
			controller.markDirty();
		}, true);
		fromReplayBtn.setName("RT_PRESET_FROM_REPLAY");
		fromReplayBtn.getLabel().setEllipsis(true);

		final TextButton resetSideBtn = button(MenuI18n.t("rt.ui.resetSide"), theme.link, () -> {
			rt.resetSide(side);
			controller.markDirty();
		}, true);
		resetSideBtn.setName("RT_RESET_SIDE");
		resetSideBtn.getLabel().setEllipsis(true);
		final TextButton enterCode = button(MenuI18n.t("rt.page.enter"), theme.link,
				() -> openLaneEntry(rt, side), compact);
		enterCode.setName("RT_ENTER_CODE");
		final Table bar = new Table();
		final TextButton[] steps = {randomOnceBtn, shiftLeftBtn, shiftRightBtn, enterCode, fromReplayBtn, resetSideBtn};
		for (int i = 0; i < steps.length; i++) {
			if (compact && i == 3) bar.row();
			final TextButton action = steps[i];
			action.pad(0f, compact ? 5f : 10f, 0f, compact ? 5f : 10f);
			action.getLabel().setEllipsis(true);
			action.getLabelCell().minWidth(0f);
			final Cell<TextButton> cell = bar.add(action).minWidth(0f).height(btnH + 3f).spaceRight(5f);
			if (compact) cell.uniformX().growX();
			else if (i == steps.length-1) cell.expandX().right();
		}
		content.add(bar).growX().row();
		addHairline(content);

		final Table order = new Table(), rules = new Table();
		order.top().left();
		rules.top().left();
		final float rowHeight = compact ? 37f : 46f;
		addOverviewTitle(order, "01", MenuI18n.tf("rt.page.sideOrder", sideLabel),
				clearLocksBtn, compact);
		addOverviewTitle(rules, "02", MenuI18n.t("rt.page.rules"), null, compact);
		final Table scratchWell = new Table();
		scratchWell.setBackground(theme.row);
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
		modeWell.setBackground(theme.row);
		modeWell.pad(4f, 6f, 4f, 6f);
		final TextButton manualModeBtn = button(MenuI18n.t(compact ? "rt.ui.modeManual" : "rt.ui.modeManualWide"), theme.link, () -> {
			rt.setArrangementMode(side, RandomTrainerConfig.ArrangementMode.MANUAL_FIXED);
			controller.markDirty();
		}, true);
		manualModeBtn.setName("RT_MODE_MANUAL_FIXED");
		manualModeBtn.getLabel().setEllipsis(true);
		final TextButton constrainedModeBtn = button(MenuI18n.t(compact ? "rt.ui.modeConstrained" : "rt.ui.modeConstrainedWide"), theme.link, () -> {
			rt.setArrangementMode(side, RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM);
			controller.markDirty();
		}, true);
		constrainedModeBtn.setName("RT_MODE_CONSTRAINED_RANDOM");
		constrainedModeBtn.getLabel().setEllipsis(true);
		modeWell.add(manualModeBtn).uniformX().growX().minWidth(0f).height(btnH - 2f).spaceRight(5f);
		modeWell.add(constrainedModeBtn).uniformX().growX().minWidth(0f).height(btnH - 2f);
		order.add(modeWell).growX().minHeight(rowHeight).row();
		addHairline(order);
		order.add(scratchWell).growX().minHeight(rowHeight).row();
		addHairline(order);
		final TextButton lockToggle = button(MenuI18n.t("rt.page.positions"), theme.link, () -> {
			rt.toggleToolboxLockRandom(side);
			controller.markDirty();
		}, true);
		lockToggle.setName("RT_LOCK_POSITIONS");
		lockToggle.getLabel().setAlignment(Align.left);
		lockToggle.getLabelCell().growX().minWidth(0f);
		final Label lockedTotal = truncate("", theme.secondary);
		lockToggle.add(lockedTotal).right();
		order.add(lockToggle).growX().minHeight(rowHeight).row();
		addHairline(order);

		final Table sameColorRow;
		final Label scLbl;
		final MenuWidgets.ToggleSwitch scSwitch;
		final Table maxOrigRow;
		final Label moLbl;
		final Label moVal;
		final MenuWidgets.KeyDeckWidget lockDeck;
		sameColorRow = new Table();
		sameColorRow.setBackground(theme.row);
		sameColorRow.pad(5f, 6f, 5f, 6f);
		scLbl = truncate(MenuI18n.t("rt.ui.sameColor"), theme.normal);
		scSwitch = new MenuWidgets.ToggleSwitch(theme, rtc.isSameColor(side), next -> {
			rt.editColorRule(side, next);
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
			rt.stepPositionRule(side, -1);
			controller.markDirty();
		}, true);
		moMinus.setName("RT_MAX_ORIG_MINUS");
		moVal = truncate("", theme.normal);
		moVal.setAlignment(Align.center);
		final TextButton moPlus = button("+", theme.miniIconBtn, () -> {
			rt.stepPositionRule(side, 1);
			controller.markDirty();
		}, true);
		moPlus.setName("RT_MAX_ORIG_PLUS");
		moControls.add(moMinus).size(26f, btnH - 2f);
		moControls.add(moVal).width(compact ? 88f : 104f);
		moControls.add(moPlus).size(26f, btnH - 2f).spaceRight(0f);
		maxOrigRow.add(moLbl).growX().minWidth(0f).left().padRight(8f);
		maxOrigRow.add(moControls).right();
		rules.add(sameColorRow).growX().minHeight(rowHeight).row();
		addHairline(rules);
		rules.add(maxOrigRow).growX().minHeight(rowHeight).row();
		addHairline(rules);
		if (previewHolder != null) {
			previewHolder.add(previewLbl).growX().minWidth(0f).left().spaceRight(5f);
			previewHolder.add(rerollBtn).height(btnH).right();
			final TextButton use = button(MenuI18n.t("rt.page.use"), theme.link, () -> {
				final int[] sample = rt.previewConstrainedPermutation(side);
				if (sample != null) rt.applyLaneDigits(side, RandomTrainerConfig.formatLaneDigits(sample));
				controller.markDirty();
			}, true);
			use.setName("RT_USE_SAMPLE");
			previewHolder.add(use).height(btnH).right();
			inPlaceUpdaters.add(() -> use.setDisabled(rt.previewConstrainedPermutation(side) == null));
			rules.add(previewHolder).growX().minWidth(0f).minHeight(rowHeight).row();
		} else {
			TextButton generate = button(MenuI18n.t("rt.page.generate"), theme.link, () -> {
				if (rt.setArrangementMode(side, RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM)) {
					rt.rerollConstrainedPreview();
				}
				controller.markDirty();
			}, true);
			generate.setName("RT_MAKE_SAMPLE");
			rules.add(generate).growX().height(rowHeight).row();
		}
		addHairline(rules);
		addTrainerColumns(content, contentW, order, rules);

		if (legacyConstrained) {
			lockDeck = new MenuWidgets.KeyDeckWidget(
					theme, activeMode, visualDeckSide, rtc.isIncludeScratch(), true, compact,
					slotIdx -> {
						rt.cycleLockedPosition(side, slotIdx);
						controller.markDirty();
					});
			final Table lockWell = new Table();
			lockWell.add(truncate(MenuI18n.t("rt.page.positions"), theme.faint)).left().padRight(12f);
			lockWell.add(lockDeck).growX().minWidth(0f);
			content.add(lockWell).growX().padTop(5f).row();
		} else {
			lockDeck = null;
		}
		inPlaceUpdaters.add(() -> {
			int count = 0;
			for (int value : rt.getEffectiveLockedPositions(side)) if (value >= 0) count++;
			lockedTotal.setText(count + " / " + laneCount);
		});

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
			if (splitControls) {
				for (int i = 0; i < actions.length; i++) {
					captions[i].setStyle(actions[i].getStyle() == theme.tbModeActive ? theme.onAccentSmall : theme.secondary);
				}
			}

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

			shiftLeftBtn.setStyle(fId == RandomTrainerMenuController.RowId.PRESET_SHIFT_LEFT ? theme.focusAction : theme.link);
			shiftRightBtn.setStyle(fId == RandomTrainerMenuController.RowId.PRESET_SHIFT_RIGHT ? theme.focusAction : theme.link);
			randomOnceBtn.setStyle(theme.primarySmall);
			fromReplayBtn.setStyle(fId == RandomTrainerMenuController.RowId.PRESET_FROM_REPLAY ? theme.focusAction : theme.link);
			resetSideBtn.setStyle(fId == RandomTrainerMenuController.RowId.RESET_SIDE ? theme.focusAction : theme.link);
			if (fId == RandomTrainerMenuController.RowId.PRESET_SHIFT_LEFT) focusedScrollTarget = shiftLeftBtn;
			else if (fId == RandomTrainerMenuController.RowId.PRESET_SHIFT_RIGHT) focusedScrollTarget = shiftRightBtn;
			else if (fId == RandomTrainerMenuController.RowId.PRESET_RANDOM) focusedScrollTarget = randomOnceBtn;
			else if (fId == RandomTrainerMenuController.RowId.PRESET_FROM_REPLAY) focusedScrollTarget = fromReplayBtn;
			else if (fId == RandomTrainerMenuController.RowId.RESET_SIDE) focusedScrollTarget = resetSideBtn;

			final boolean modeFoc = fId == RandomTrainerMenuController.RowId.ARRANGEMENT_MODE;
			manualModeBtn.setStyle(curMode == RandomTrainerConfig.ArrangementMode.MANUAL_FIXED ? theme.focusAction : theme.quiet);
			constrainedModeBtn.setStyle(curMode == RandomTrainerConfig.ArrangementMode.CONSTRAINED_RANDOM ? theme.focusAction : theme.quiet);
			modeWell.setBackground(modeFoc ? theme.selected : theme.row);
			if (modeFoc) focusedScrollTarget = modeWell;

			final boolean scFoc = fId == RandomTrainerMenuController.RowId.INCLUDE_SCRATCH;
			scratchWell.setBackground(scFoc ? theme.selected : theme.row);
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
				moVal.setText(grpOn ? MenuI18n.t("rt.page.noLimit") : RandomTrainerMenuController.formatMaxOriginalPositions(curCfg.getMaxOriginalPositions()));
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
				previewHolder.setBackground(clFoc ? theme.selected : theme.row);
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
		// Below wideSplit (< 960px, e.g. 640x480 & 854x480) render full-width tab bar inside body so header title never truncates!
		if (!wideSplit) {
			final List<MenuWidgets.SegmentedBar.Option<SystemSettingsController.Tab>> tabOpts = new ArrayList<>();
			for (SystemSettingsController.Tab t : SystemSettingsController.Tab.values()) {
				tabOpts.add(new MenuWidgets.SegmentedBar.Option<>(t, t.label(), "SYSTEM_TAB_" + t.name()));
			}
			final MenuWidgets.SegmentedBar<SystemSettingsController.Tab> tabBar = new MenuWidgets.SegmentedBar<>(
					theme, tabOpts, sys.getActiveTab(), 27f,
					tab -> controller.selectSystemSettingsTab(tab), true, false);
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
		card.setBackground(theme.transparentDrawable);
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
		card.setBackground(theme.transparentDrawable);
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
			card.setBackground(theme.transparentDrawable);
			card.pad(compact ? 7f : 10f, compact ? 9f : 14f, compact ? 7f : 10f, compact ? 9f : 14f);
			for (int i = 0; i < rows.size(); i++) {
				if (i > 0) addHairline(card);
				buildSystemSettingRow(card, sys, i, i, rows.get(i), compact, false);
			}
			content.add(card).growX().row();
			return;
		}

		final Table leftCard = new Table();
		leftCard.setBackground(theme.transparentDrawable);
		leftCard.pad(10f, 12f, 10f, 12f);
		leftCard.top().left();
		addCardHeader(leftCard, "VOLUME & SOURCES", null);

		final Table rightCard = new Table();
		rightCard.setBackground(theme.transparentDrawable);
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
		mainCard.setBackground(theme.transparentDrawable);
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
			diagCard.setBackground(theme.transparentDrawable);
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
			card.setBackground(theme.transparentDrawable);
			card.pad(compact ? 7f : 10f, compact ? 9f : 14f, compact ? 7f : 10f, compact ? 9f : 14f);
			for (int i = 0; i < rows.size(); i++) {
				if (i > 0) addHairline(card);
				buildSystemSettingRow(card, sys, i, i, rows.get(i), compact, false);
			}
			content.add(card).growX().row();
			return;
		}

		final Table leftCard = new Table();
		leftCard.setBackground(theme.transparentDrawable);
		leftCard.pad(10f, 12f, 10f, 12f);
		leftCard.top().left();
		addCardHeader(leftCard, "HUD & BGA", null);

		final Table rightCard = new Table();
		rightCard.setBackground(theme.transparentDrawable);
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
		final Label hintLbl = truncate(MenuI18n.t("sys.menuLanguageHint"), theme.secondary);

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
			hintLbl = new Label("", theme.secondary);
			hintLbl.setWrap(true);
			hintLbl.setAlignment(Align.left);
		} else {
			hintLbl = truncate("", theme.secondary);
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
		targetRow.setBackground(theme.transparentDrawable);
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
			card.setBackground(theme.transparentDrawable);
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
		scoringCard.setBackground(theme.transparentDrawable);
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
			emptyCard.setBackground(theme.transparentDrawable);
			emptyCard.pad(14f);
			emptyCard.add(new Label(MenuI18n.t("ui.profile.empty"), theme.faint)).left();
			content.add(emptyCard).growX().row();
			return;
		}
		final Table card = new Table();
		card.setBackground(theme.transparentDrawable);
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
			emptyCard.setBackground(theme.transparentDrawable);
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
			card.setBackground(theme.transparentDrawable);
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
			missing.setBackground(theme.transparentDrawable);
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
		headerCard.setBackground(theme.transparentDrawable);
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
			errCard.setBackground(theme.transparentDrawable);
			errCard.pad(12f);
			final Label err = new Label(mod.conflictOrError(), theme.error);
			err.setWrap(true);
			errCard.add(err).growX().minWidth(0f).left();
			content.add(errCard).row();
			return;
		}
		if (mod.groups().isEmpty()) {
			final Table fbCard = new Table();
			fbCard.setBackground(theme.transparentDrawable);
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
			gCard.setBackground(theme.transparentDrawable);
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

	// ---- View.KEY_CONFIG (Native Stitch E/F v2 Visual Key Deck + Per-Device Slots + Shortcuts) ----

	private enum KeyTileKind {
		MAIN_KEY,
		HEADER_PILL,
		PIANO_WHITE,
		PIANO_BLACK
	}

	private record KeyTileRef(
			int rowIndex,
			String shortTitle,
			KeyTileKind kind,
			Table root,
			Label titleLbl,
			Label bindLbl,
			Table dotRow,
			Cell<Table> dotRowCell,
			Image dotKb,
			Image dotC1,
			Image dotC2,
			Image dotMidi,
			Cell<Image> dotKbCell,
			Cell<Image> dotC1Cell,
			Cell<Image> dotC2Cell,
			Cell<Image> dotMidiCell,
			Label.LabelStyle whiteSmallStyle,
			Label.LabelStyle blackSmallStyle,
			boolean isBlack,
			boolean isScratch,
			boolean isUtility) {
	}

	private record SlotRowRef(
			KeyConfigMenuController.DeviceSlot slot,
			Table row,
			Label devNameLbl,
			Table devNamePill,
			TextButton col1Btn,
			TextButton col2Btn,
			Table condPill,
			Label condLbl,
			Cell<Table> condCell,
			boolean condInline,
			TextButton bindBtn,
			TextButton clearBtn) {
	}

	/**
	 * Patterned turntable disc that rotates clockwise on F-SCR and counter-clockwise on R-SCR
	 * during non-capturing live test feedback while keeping the centered 1P/2P badge upright (#1058).
	 */
	static final class RotatingTurntableActor extends Table {
		private final MenuTheme theme;
		private final KeyConfigMenuController kc;
		private final int side;
		private final String sideText;
		private final GlyphLayout hubLayout = new GlyphLayout();
		private float angleDeg;
		private float pulseRemainingDeg;
		private int lastSpinDir;
		private int lastProfileSlot = -1;

		RotatingTurntableActor(MenuTheme theme, KeyConfigMenuController kc, int side, String sideText) {
			this.theme = theme;
			this.kc = kc;
			this.side = side;
			this.sideText = sideText != null ? sideText : "1P";
			setName("KC_TURNTABLE_" + side);
			setTouchable(Touchable.disabled);
		}

		float getAngleDegForTest() {
			return angleDeg;
		}

		void resetSpin() {
			pulseRemainingDeg = 0f;
			lastSpinDir = 0;
		}

		@Override
		public void act(float delta) {
			super.act(delta);
			final float dt = Float.isFinite(delta) ? Math.min(Math.max(delta, 0f), 0.05f) : 0f;
			if (kc == null || kc.isCapturingAny()) {
				resetSpin();
				return;
			}
			final int curSlot = kc.getActiveProfileSlot();
			if (lastProfileSlot != -1 && lastProfileSlot != curSlot) {
				resetSpin();
			}
			lastProfileSlot = curSlot;

			final int dir = kc.getTurntableSpinDirection(side);
			if (dir != 0) {
				if (dir != lastSpinDir) {
					// Immediate crisp angular kick so brief digital key taps visibly spin in direction.
					angleDeg += (dir > 0 ? -14f : 14f);
					pulseRemainingDeg = dir > 0 ? -24f : 24f;
				}
				// LibGDX rotation is CCW positive, so CW (F-SCR, dir=+1) subtracts angle.
				angleDeg += (dir > 0 ? -270f : 270f) * dt;
			} else if (Math.abs(pulseRemainingDeg) > 0.1f && dt > 0f) {
				final float step = Math.signum(pulseRemainingDeg)
						* Math.min(Math.abs(pulseRemainingDeg), 260f * dt);
				angleDeg += step;
				pulseRemainingDeg -= step;
			} else {
				pulseRemainingDeg = 0f;
			}
			lastSpinDir = dir;
			angleDeg = ((angleDeg % 360f) + 360f) % 360f;
		}

		@Override
		public void draw(Batch batch, float parentAlpha) {
			final Color prev = batch.getColor();
			final float prevR = prev.r, prevG = prev.g, prevB = prev.b, prevA = prev.a;
			final float alpha = getColor().a * parentAlpha;
			final float x = getX();
			final float y = getY();
			final float w = getWidth();
			final float h = getHeight();
			final float size = Math.min(w, h);
			final float dx = x + (w - size) * 0.5f;
			final float dy = y + (h - size) * 0.5f;

			// 1. Static dark vinyl base + glowing accent outer rim
			batch.setColor(1f, 1f, 1f, alpha);
			theme.kcTurntableDisc.draw(batch, dx, dy, size, size);

			// 2. Rotated asymmetric pattern overlay (dashed groove + 4 ticks + top arc + 12-o'clock pointer)
			if (theme.turntablePattern != null && theme.turntablePattern.getRegion() != null) {
				final Color c = theme.cAccentBright;
				final float patAlpha = alpha * (lastSpinDir != 0 ? 1.0f : 0.84f);
				batch.setColor(c.r, c.g, c.b, patAlpha);
				batch.draw(theme.turntablePattern.getRegion(),
						dx, dy, size * 0.5f, size * 0.5f, size, size, 1f, 1f, angleDeg);
			}

			// 3. Static center hub circle + non-rotating upright 1P / 2P badge
			final float hubD = Math.max(18f, size * 0.36f);
			final float hubX = dx + (size - hubD) * 0.5f;
			final float hubY = dy + (size - hubD) * 0.5f;
			final Color hubFill = theme.mode == MenuTheme.PaletteMode.LIGHT
					? Color.WHITE : Color.valueOf("18191D");
			batch.setColor(hubFill.r, hubFill.g, hubFill.b, alpha);
			theme.circle.draw(batch, hubX, hubY, hubD, hubD);

			final BitmapFont font = theme.smallBold != null ? theme.smallBold : theme.small;
			final Color ink = theme.mode == MenuTheme.PaletteMode.LIGHT ? theme.cKeyWhiteInk : Color.WHITE;
			font.setColor(ink.r, ink.g, ink.b, alpha);
			hubLayout.setText(font, sideText);
			final float tx = dx + (size - hubLayout.width) * 0.5f;
			final float ty = dy + (size + hubLayout.height) * 0.5f;
			font.draw(batch, hubLayout, tx, ty);

			batch.setColor(prevR, prevG, prevB, prevA);
		}
	}

	private record ShortcutRowRef(
			int index,
			Table row,
			Label labelLbl,
			Table bindPill,
			Label bindLbl,
			TextButton bindBtn) {
	}

	/**
	 * Real 2-octave musical piano keyboard (14 white keys C1..B2 + 10 black keys C#1..A#2).
	 * Black keys occupy the upper 55% in higher z-order; white-key labels and device dots
	 * anchor in the unobstructed bottom 42% so clickable regions and text never overlap.
	 */
	private static final class PianoDeckGroup extends WidgetGroup {
		private static final int[] WHITE_OFFSETS = { 0, 2, 4, 5, 7, 9, 11, 12, 14, 16, 17, 19, 21, 23 };
		private static final int[] BLACK_OFFSETS = { 1, 3, 6, 8, 10, 13, 15, 18, 20, 22 };
		private static final int[] BLACK_BOUNDARIES = { 1, 2, 4, 5, 6, 8, 9, 11, 12, 13 };

		private final Table[] whiteTiles;
		private final Table[] blackTiles;
		private final float prefHeight;

		PianoDeckGroup(Table[] whiteTiles, Table[] blackTiles, float prefHeight) {
			this.whiteTiles = whiteTiles;
			this.blackTiles = blackTiles;
			this.prefHeight = prefHeight;
			for (Table wt : whiteTiles) {
				if (wt != null) addActor(wt);
			}
			for (Table bt : blackTiles) {
				if (bt != null) addActor(bt);
			}
		}

		@Override
		public float getPrefWidth() {
			return 420f;
		}

		@Override
		public float getPrefHeight() {
			return prefHeight;
		}

		@Override
		public float getMinWidth() {
			return 180f;
		}

		@Override
		public float getMinHeight() {
			return prefHeight;
		}

		@Override
		public void layout() {
			final float w = getWidth();
			final float h = getHeight();
			if (w <= 0f || h <= 0f) return;
			final float whiteStep = w / 14f;
			final float whiteW = Math.max(10f, whiteStep - 2f);
			final float blackW = Math.max(10f, whiteW * 0.66f);
			final float blackH = Math.round(h * 0.55f);
			for (int i = 0; i < whiteTiles.length; i++) {
				final Table wt = whiteTiles[i];
				if (wt == null) continue;
				final float x = Math.round(i * whiteStep + 1f);
				final float nextX = Math.round((i + 1) * whiteStep - 1f);
				wt.setBounds(x, 0f, Math.max(10f, nextX - x), h);
				wt.validate();
			}
			for (int i = 0; i < blackTiles.length; i++) {
				final Table bt = blackTiles[i];
				if (bt == null) continue;
				final float bx = Math.round(whiteStep * BLACK_BOUNDARIES[i] - blackW * 0.5f);
				bt.setBounds(bx, h - blackH, Math.round(blackW), blackH);
				bt.validate();
			}
		}
	}

	private static int computeKeyConfigOnlineMask(KeyConfigMenuController kc) {
		if (kc == null) return -1;
		int mask = 0;
		if (kc.isDeviceSlotOnline(KeyConfigMenuController.DeviceSlot.KEYBOARD)) mask |= 1;
		if (kc.isDeviceSlotOnline(KeyConfigMenuController.DeviceSlot.CONTROLLER_1)) mask |= 2;
		if (kc.hasController2() && kc.isDeviceSlotOnline(KeyConfigMenuController.DeviceSlot.CONTROLLER_2)) mask |= 4;
		if (kc.isDeviceSlotOnline(KeyConfigMenuController.DeviceSlot.MIDI)) mask |= 8;
		if (kc.hasController2()) mask |= 16;
		return mask;
	}

	private static long computeKeyConfigLivePressMask(KeyConfigMenuController kc) {
		if (kc == null || kc.isCapturingAny()) {
			return 0L;
		}
		final int count = Math.min(62, kc.getKeyItems().size());
		long mask = 0L;
		for (int i = 0; i < count; i++) {
			if (kc.isRowPhysicallyPressed(i)) {
				mask |= (1L << i);
			}
		}
		return mask;
	}

	private void buildKeyConfigBody(Table content, float contentW, boolean compact, boolean wideSplit) {
		final KeyConfigMenuController kc = controller.getKeyConfigMenuController();
		if (kc == null) {
			final Table emptyCard = new Table();
			emptyCard.setBackground(theme.transparentDrawable);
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

	private Color deviceSlotColor(KeyConfigMenuController.DeviceSlot slot) {
		if (slot == null) return theme.cSoft;
		return switch (slot) {
			case KEYBOARD -> theme.cDevKeyboard;
			case CONTROLLER_1 -> theme.cDevCtrl1;
			case CONTROLLER_2 -> theme.cDevCtrl2;
			case MIDI -> theme.cDevMidi;
			default -> theme.cAccent;
		};
	}

	private String keyConfigOrientationLabel(KeyConfigMenuController kc) {
		return switch (kc.getModeIndex()) {
			case 0, 1 -> MenuI18n.t((kc.isMirrorView() || kc.isEditingRightSide())
					? "kc.ui.orient.rightSide" : "kc.ui.orient.leftSide");
			case 2 -> MenuI18n.t("kc.ui.orient.popn");
			case 3, 4 -> MenuI18n.t("kc.ui.orient.dp");
			case 5 -> MenuI18n.t("kc.ui.orient.piano24");
			case 6 -> MenuI18n.t("kc.ui.orient.piano48");
			default -> kc.getModeLabel();
		};
	}

	private static int sharedSystemStartIndex(int modeIdx) {
		return switch (modeIdx) {
			case 0 -> 7;   // 5K (10 total)
			case 1 -> 9;   // 7K (12 total)
			case 2 -> 9;   // 9K (12 total)
			case 3 -> 14;  // 10K (17 total)
			case 4 -> 18;  // 14K (21 total)
			case 5 -> 26;  // 24K (29 total)
			case 6 -> 52;  // 48K (55 total)
			default -> -1;
		};
	}

	private void buildKeyConfigPlayKeysTab(
			Table content, KeyConfigMenuController kc, float contentW, boolean compact, boolean wideSplit) {
		final float btnH = compact ? 25f : 27f;
		final int modeIdx = kc.getModeIndex();
		final boolean supportsSide = kc.supportsSideSwitch();
		final boolean hasCtrl2Initial = kc.hasController2();
		final List<KeyConfigMenuController.KeyItem> initialItems = kc.getKeyItems();
		final List<KeyTileRef> tileRefs = new ArrayList<>(initialItems.size());

		final List<KeyConfigMenuController.DeviceSlot> slots = new ArrayList<>(4);
		slots.add(KeyConfigMenuController.DeviceSlot.KEYBOARD);
		slots.add(KeyConfigMenuController.DeviceSlot.CONTROLLER_1);
		if (hasCtrl2Initial) {
			slots.add(KeyConfigMenuController.DeviceSlot.CONTROLLER_2);
		}
		slots.add(KeyConfigMenuController.DeviceSlot.MIDI);

		if (kc.getActiveConflict() != null && slots.contains(kc.getActiveConflict().slot())) {
			deviceTools = false;
			deviceTab = kc.getActiveConflict().slot() == KeyConfigMenuController.DeviceSlot.CONTROLLER_2
					? KeyConfigMenuController.DeviceSlot.CONTROLLER_1 : kc.getActiveConflict().slot();
		}
		if (!slots.contains(deviceTab)) deviceTab = KeyConfigMenuController.DeviceSlot.KEYBOARD;
		final Table devices = new Table();
		devices.left();
		for (var choice : slots) {
			if (choice == KeyConfigMenuController.DeviceSlot.CONTROLLER_2) continue;
			final boolean selected = !deviceTools && choice == deviceTab;
			final String deviceLabel = choice == KeyConfigMenuController.DeviceSlot.CONTROLLER_1
					? MenuI18n.t("ui.home.controller") : choice.label();
			final TextButton tab = button(deviceLabel, selected ? theme.primarySmall : theme.link, () -> {
				if (!deviceTools && choice == deviceTab) return;
				kc.cancelCapture();
				deviceTools = false;
				deviceTab = choice;
				if (activeScrollPane != null) activeScrollPane.setScrollY(0f);
				rebuildIfNeeded(true);
			}, true);
			tab.setName("KC_DEVICE_" + choice.name());
			tab.pad(0f, compact ? 4f : 9f, 0f, compact ? 4f : 9f);
			tab.getLabel().setEllipsis(true);
			tab.getLabelCell().minWidth(0f);
			devices.add(tab).minWidth(0f).height(btnH).spaceRight(5f);
		}
		final TextButton tools = button(MenuI18n.t("kc.tab.manage"), deviceTools ? theme.primarySmall : theme.link, () -> {
			if (deviceTools) return;
			kc.cancelCapture();
			deviceTools = true;
			if (activeScrollPane != null) activeScrollPane.setScrollY(0f);
			rebuildIfNeeded(true);
		}, true);
		tools.setName("KC_DEVICE_TOOLS");
		tools.setDisabled(kc.hasActiveConflict() || kc.getPendingEmptyProfileSlot() >= 0 || pendingDeleteProfileSlot != null);
		tools.pad(0f, 7f, 0f, 7f);
		devices.add(tools).height(btnH);
		final Table topBar = new Table();
		topBar.setBackground(theme.transparentDrawable);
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
		final Label orientLbl = new Label(keyConfigOrientationLabel(kc), theme.kicker);
		final Table orientPill = new Table();
		orientPill.setBackground(theme.tagKicker);
		orientPill.pad(2f, 7f, 2f, 7f);
		orientPill.add(orientLbl);
		orientPill.setTouchable(Touchable.disabled);

		modeControls.add(modePrev).size(26f, btnH);
		modeControls.add(modeLbl).width(compact ? 112f : 148f);
		modeControls.add(modeNext).size(26f, btnH).spaceRight(6f);
		modeControls.add(orientPill).left().spaceRight(0f);

		final Table topActions = new Table();
		final TextButton sideSwitchBtn;
		if (supportsSide) {
			// Shows TARGET side ("2P" while editing 1P; "1P" while editing 2P); hidden on 14K/10K/9K/48K (#1038-#1043)
			final String targetSideText = kc.getActivePlaySide() == PlaySide.P2 ? "1P" : "2P";
			sideSwitchBtn = button(targetSideText, theme.quiet, () -> {
				kc.togglePlaySide();
				controller.markDirty();
			}, true);
			sideSwitchBtn.setName("KC_SIDE_SWITCH");
			topActions.add(sideSwitchBtn).minWidth(38f).height(btnH).spaceRight(6f);
		} else {
			sideSwitchBtn = null;
		}
		final TextButton swapCtrlBtn;
		if (hasCtrl2Initial) {
			swapCtrlBtn = button(MenuI18n.t("kc.ui.swapControllers"), theme.quiet, () -> {
				kc.swapControllerSides();
				controller.markDirty();
			}, true);
			swapCtrlBtn.setName("KC_SWAP_CONTROLLERS");
			topActions.add(swapCtrlBtn).height(btnH).spaceRight(6f);
		} else {
			swapCtrlBtn = null;
		}
		final TextButton restoreDefaultBtn = button(MenuI18n.t("kc.ui.restoreDefault"), theme.quiet, () -> {
			kc.restoreActiveSlotDefault();
			controller.markDirty();
		}, true);
		restoreDefaultBtn.setName("KC_RESTORE_DEFAULT");
		if (deviceTools) topActions.add(restoreDefaultBtn).height(btnH).spaceRight(6f);

		final TextButton legacyBtn = button(MenuI18n.t("kc.ui.legacySkin"), theme.quiet, () -> {
			kc.openLegacyKeyConfigScreen();
			controller.markDirty();
		}, true);
		legacyBtn.setName("KC_OPEN_LEGACY");
		legacyBtn.setDisabled(main.getCurrentState() instanceof BMSPlayer);
		if (deviceTools) topActions.add(legacyBtn).height(btnH);

		if (compact || contentW < 640f) {
			topBar.add(modeControls).growX().minWidth(0f).left().padBottom(5f).row();
			topBar.add(topActions).right().padBottom(compact ? 5f : 0f).row();
			if (compact) {
				topBar.add(buildCompactKeyConfigTabBar(kc)).growX().height(30f);
			}
		} else {
			topBar.add(modeControls).left();
			topBar.add().growX().minWidth(6f);
			topBar.add(topActions).right();
		}
		final Table deviceHeading = new Table();
		final Label deviceTitle = truncate(MenuI18n.t("menu.view.keyConfig"), theme.title);
		deviceTitle.setFontScale(theme.headline.getData().scaleX * (compact ? 1f : 1.35f));
		if (contentW < devices.getPrefWidth() + 180f) {
			deviceHeading.add(deviceTitle).left().row();
			deviceHeading.add(devices).left().padTop(5f);
		} else {
			deviceHeading.add(deviceTitle).left().minWidth(0f).growX();
			deviceHeading.add(devices).right();
		}
		content.add(deviceHeading).growX().padTop(5f).padBottom(7f).row();
		addHairline(content);
		content.add(topBar).growX().minWidth(0f).row();

		// 2. Full-Width Visual Hardware Deck Card (Profile Slots 1..8 + Legend + Shared System Group + Deck + Prompts/Conflict)
		final Table deckCard = new Table();
		deckCard.setBackground(theme.transparentDrawable);
		deckCard.pad(compact ? 8f : 10f, compact ? 8f : 12f, compact ? 8f : 10f, compact ? 8f : 12f);

		// Profile Slots 1..8 Bar (#1021-#1030)
		final Table profileBar = new Table();
		profileBar.setBackground(theme.subCardBg);
		profileBar.pad(2f, 6f, 2f, 4f);
		profileBar.add(new Label(MenuI18n.t("kc.ui.profileLabel"), theme.faint)).spaceRight(6f);
		final TextButton[] profileSlotBtns = new TextButton[PlayerConfig.MAX_KEY_BINDING_SLOTS];
		for (int s = 0; s < PlayerConfig.MAX_KEY_BINDING_SLOTS; s++) {
			final int slotIdx = s;
			final TextButton sb = button(String.valueOf(s + 1), theme.quiet, () -> {
				kc.selectProfileSlot(slotIdx);
				controller.markDirty();
			}, true);
			sb.setName("KC_PROFILE_SLOT_" + s);
			sb.pad(0f, 5f, 0f, 5f);
			profileSlotBtns[s] = sb;
			profileBar.add(sb).size(compact ? 22f : 24f, 22f).spaceRight(s + 1 < PlayerConfig.MAX_KEY_BINDING_SLOTS ? 2f : 4f);
		}
		final TextButton deleteSlotBtn = button("×", theme.miniIconBtn, () -> {
			if (kc.getPopulatedProfileSlotCount() <= 1) {
				return;
			}
			final PendingDeleteSlotContext curCtx = new PendingDeleteSlotContext(
					controller.getActivePlayerId(),
					kc.getActiveMode(),
					kc.getActivePlaySide(),
					kc.getActiveProfileSlot());
			pendingDeleteProfileSlot = curCtx.equals(pendingDeleteProfileSlot) ? null : curCtx;
			kc.clearPendingEmptyProfileSlot();
			controller.markDirty();
		}, true);
		deleteSlotBtn.setName("KC_PROFILE_DELETE");
		profileBar.add(deleteSlotBtn).size(22f, 22f);

		// Real Device Color Legend (ONLY supported slots)
		final Table legend = new Table();
		legend.left();
		addKeyConfigLegendItem(legend, KeyConfigMenuController.DeviceSlot.KEYBOARD, false);
		addKeyConfigLegendItem(legend, KeyConfigMenuController.DeviceSlot.CONTROLLER_1, false);
		if (hasCtrl2Initial) {
			addKeyConfigLegendItem(legend, KeyConfigMenuController.DeviceSlot.CONTROLLER_2, false);
		}
		addKeyConfigLegendItem(legend, KeyConfigMenuController.DeviceSlot.MIDI, true);

		// ONE shared System Key Group (START / SELECT / FUNC; plus W-UP / W-DN on 24K)
		final Label.LabelStyle whiteSmallStyle = new Label.LabelStyle(theme.small, theme.cKeyWhiteInk);
		final Label.LabelStyle blackSmallStyle = new Label.LabelStyle(theme.small, theme.cKeyBlackInk);
		final Table sysStrip = new Table();
		final int sysStart = sharedSystemStartIndex(modeIdx);
		final float sysPillH = 26f;
		final boolean stackDeckThreeRows = compact || contentW < 640f;
		final boolean wrapDeckHeader = stackDeckThreeRows || contentW < 920f || (modeIdx == 5 && contentW < 1020f);
		sysStrip.align(stackDeckThreeRows ? Align.left : Align.right);
		if (modeIdx == 5 && 25 < initialItems.size()) {
			final KeyTileRef wUp = createKeyCapTile(kc, 24, "W-UP", KeyTileKind.HEADER_PILL,
					false, true, false, whiteSmallStyle, blackSmallStyle);
			final KeyTileRef wDn = createKeyCapTile(kc, 25, "W-DN", KeyTileKind.HEADER_PILL,
					false, true, false, whiteSmallStyle, blackSmallStyle);
			tileRefs.add(wUp);
			tileRefs.add(wDn);
			if (stackDeckThreeRows) {
				wUp.root().pad(2f, 4f, 2f, 4f);
				wDn.root().pad(2f, 4f, 2f, 4f);
				sysStrip.add(wUp.root()).uniformX().growX().minWidth(0f).height(sysPillH).spaceRight(3f);
				sysStrip.add(wDn.root()).uniformX().growX().minWidth(0f).height(sysPillH).spaceRight(4f);
			} else {
				sysStrip.add(wUp.root()).height(sysPillH).spaceRight(4f);
				sysStrip.add(wDn.root()).height(sysPillH).spaceRight(6f);
			}
		}
		if (sysStart >= 0) {
			final String[] sysLabels = { "START", "SELECT", "FUNC" };
			for (int i = 0; i < 3; i++) {
				final int rowIdx = sysStart + i;
				if (rowIdx >= initialItems.size()) break;
				final KeyTileRef ref = createKeyCapTile(kc, rowIdx, sysLabels[i], KeyTileKind.HEADER_PILL,
						false, false, true, whiteSmallStyle, blackSmallStyle);
				tileRefs.add(ref);
				if (stackDeckThreeRows) {
					ref.root().pad(2f, 4f, 2f, 4f);
					sysStrip.add(ref.root()).uniformX().growX().minWidth(0f).height(sysPillH)
							.spaceRight(i < 2 ? 3f : 0f);
				} else {
					sysStrip.add(ref.root()).height(sysPillH).spaceRight(i < 2 ? 4f : 0f);
				}
			}
		}

		if (stackDeckThreeRows) {
			// Strict 3-row narrow header: Slot 1..8 | Legend | full-width START/SELECT/FUNC (zero 640x480 clip!)
			deckCard.add(profileBar).left().padBottom(4f).row();
			deckCard.add(legend).growX().minWidth(0f).left().padBottom(4f).row();
			if (sysStrip.hasChildren()) {
				deckCard.add(sysStrip).growX().minWidth(0f).padBottom(5f).row();
			}
		} else if (wrapDeckHeader) {
			final Table headTop = new Table();
			headTop.left();
			headTop.add(profileBar).left().spaceRight(8f);
			headTop.add().growX().minWidth(4f);
			if (sysStrip.hasChildren()) {
				headTop.add(sysStrip).right();
			}
			deckCard.add(headTop).growX().minWidth(0f).padBottom(5f).row();
			deckCard.add(legend).growX().minWidth(0f).left().padBottom(5f).row();
		} else {
			final Table head = new Table();
			head.left();
			head.add(profileBar).left().spaceRight(10f);
			head.add().growX().minWidth(6f);
			head.add(legend).right().spaceRight(8f);
			if (sysStrip.hasChildren()) {
				head.add(sysStrip).right();
			}
			deckCard.add(head).growX().minWidth(0f).padBottom(5f).row();
		}

		// Inline 2-step Profile Slot Delete Confirmation Bar (context-bound to player/mode/side/slot!)
		if (pendingDeleteProfileSlot != null) {
			final PendingDeleteSlotContext deleteCtx = pendingDeleteProfileSlot;
			final Table deletePrompt = new Table();
			deletePrompt.setName("KC_SLOT_DELETE_CONFIRM");
			deletePrompt.setBackground(theme.alertError);
			deletePrompt.pad(6f, 10f, 6f, 10f);
			deletePrompt.left();

			final Label delMsg = new Label(MenuI18n.tf("kc.ui.slotDeletePrompt", deleteCtx.slotIndex() + 1), theme.error);
			delMsg.setWrap(true);
			final TextButton delConfirmBtn = button(MenuI18n.t("kc.ui.slotDeleteConfirm"), theme.danger, () -> {
				final PendingDeleteSlotContext armed = pendingDeleteProfileSlot;
				pendingDeleteProfileSlot = null;
				if (armed != null
						&& controller.getCurrentView() == InGameMenuController.View.KEY_CONFIG
						&& kc.getActiveTab() == KeyConfigMenuController.Tab.PLAY_KEYS
						&& armed.matches(
								controller.getActivePlayerId(),
								kc.getActiveMode(),
								kc.getActivePlaySide(),
								kc.getActiveProfileSlot())) {
					kc.deleteProfileSlot(armed.slotIndex());
				}
				controller.markDirty();
			}, true);
			delConfirmBtn.setName("KC_SLOT_DELETE_EXECUTE");
			final TextButton delCancelBtn = button(MenuI18n.t("kc.ui.cancel"), theme.quiet, () -> {
				pendingDeleteProfileSlot = null;
				controller.markDirty();
			}, true);
			delCancelBtn.setName("KC_SLOT_DELETE_CANCEL");

			final Table delBtns = new Table();
			delBtns.add(delConfirmBtn).height(btnH - 2f).spaceRight(5f);
			delBtns.add(delCancelBtn).height(btnH - 2f);

			if (compact || contentW < 700f) {
				deletePrompt.add(delMsg).growX().minWidth(0f).left().padBottom(4f).row();
				deletePrompt.add(delBtns).right();
			} else {
				deletePrompt.add(delMsg).growX().minWidth(0f).left().padRight(8f);
				deletePrompt.add(delBtns).right();
			}
			deckCard.add(deletePrompt).growX().minWidth(0f).padBottom(5f).row();
		}

		// Inline Empty Profile Slot Prompt Bar (clicking an unpopulated slot NEVER wipes/overwrites active bindings!)
		final int pendingEmptySlot = kc.getPendingEmptyProfileSlot();
		if (pendingEmptySlot >= 0) {
			final Table emptyPrompt = new Table();
			emptyPrompt.setName("KC_SLOT_EMPTY_PROMPT");
			emptyPrompt.setBackground(theme.alertAccent);
			emptyPrompt.pad(6f, 10f, 6f, 10f);
			emptyPrompt.left();

			final Label promptMsg = new Label(MenuI18n.tf("kc.status.slotEmptyPrompt", pendingEmptySlot + 1), theme.accent);
			promptMsg.setWrap(true);
			final TextButton copyBtn = button(MenuI18n.t("kc.ui.slotCopyCurrent"), theme.primarySmall, () -> {
				kc.copyCurrentToProfileSlot(pendingEmptySlot);
				controller.markDirty();
			}, true);
			copyBtn.setName("KC_SLOT_COPY_CURRENT");
			final TextButton createBtn = button(MenuI18n.t("kc.ui.slotCreateEmpty"), theme.quiet, () -> {
				kc.createEmptyProfileSlot(pendingEmptySlot);
				controller.markDirty();
			}, true);
			createBtn.setName("KC_SLOT_CREATE_EMPTY");
			final TextButton cancelEmptyBtn = button(MenuI18n.t("kc.ui.cancel"), theme.quiet, () -> {
				kc.clearPendingEmptyProfileSlot();
				controller.markDirty();
			}, true);
			cancelEmptyBtn.setName("KC_SLOT_CANCEL");

			final Table promptBtns = new Table();
			promptBtns.add(copyBtn).height(btnH - 2f).spaceRight(5f);
			promptBtns.add(createBtn).height(btnH - 2f).spaceRight(5f);
			promptBtns.add(cancelEmptyBtn).height(btnH - 2f);

			if (compact || contentW < 720f) {
				emptyPrompt.add(promptMsg).growX().minWidth(0f).left().padBottom(4f).row();
				emptyPrompt.add(promptBtns).right();
			} else {
				emptyPrompt.add(promptMsg).growX().minWidth(0f).left().padRight(8f);
				emptyPrompt.add(promptBtns).right();
			}
			deckCard.add(emptyPrompt).growX().minWidth(0f).padBottom(5f).row();
		}

		addHairline(deckCard);

		final Table deckWell = new Table();
		deckWell.setBackground(theme.transparentDrawable);
		deckWell.pad(compact ? 6f : 8f);
		final float deckWellInnerW = Math.max(240f, contentW - (compact ? 28f : 40f));
		populateKeyConfigDeck(deckWell, kc, initialItems, deckWellInnerW, compact,
				whiteSmallStyle, blackSmallStyle, tileRefs);
		deckCard.add(deckWell).growX().minWidth(0f).row();

		// Inline Conflict Alert Bar (shown ONLY when kc.hasActiveConflict())
		final KeyConfigMenuController.CaptureConflict initialConflict = kc.getActiveConflict();
		final Label conflictBarMsgLbl;
		if (initialConflict != null) {
			final Table conflictBar = new Table();
			conflictBar.setName("KC_CONFLICT_BAR");
			conflictBar.setBackground(theme.kcConflictBar);
			conflictBar.pad(7f, 10f, 7f, 10f);
			conflictBar.left();

			conflictBarMsgLbl = new Label(MenuI18n.tf("kc.ui.conflictBanner",
					initialConflict.slot().label(),
					initialConflict.inputName(),
					initialConflict.conflictingLabel()), theme.error);
			conflictBarMsgLbl.setWrap(true);

			final TextButton retryBtn = button(MenuI18n.t("kc.ui.retryCapture"), theme.primarySmall, () -> {
				kc.retryConflictCapture();
				controller.markDirty();
			}, true);
			retryBtn.setName("KC_CONFLICT_RETRY");

			final TextButton cancelBtn = button(MenuI18n.t("kc.ui.cancel"), theme.quiet, () -> {
				kc.cancelCapture();
				controller.markDirty();
			}, true);
			cancelBtn.setName("KC_CONFLICT_CANCEL");

			final Table conflictBtns = new Table();
			conflictBtns.add(retryBtn).height(btnH - 1f).spaceRight(6f);
			conflictBtns.add(cancelBtn).height(btnH - 1f);

			if (compact || contentW < 700f) {
				conflictBar.add(conflictBarMsgLbl).growX().minWidth(0f).left().padBottom(5f).row();
				conflictBar.add(conflictBtns).right();
			} else {
				conflictBar.add(conflictBarMsgLbl).growX().minWidth(0f).left().padRight(10f);
				conflictBar.add(conflictBtns).right();
			}
			deckCard.add(conflictBar).growX().minWidth(0f).padTop(7f).row();
		} else {
			conflictBarMsgLbl = null;
		}
		if (!deviceTools) content.add(deckCard).growX().minWidth(0f).row();

		// 3. Bottom Selected Key Multi-Device Detail Card (D9 v8 full-width primary card + compact utility strip below)
		final Table slotsCard = new Table();
		slotsCard.setBackground(theme.transparentDrawable);
		slotsCard.pad(compact ? 8f : 10f, compact ? 8f : 12f, compact ? 8f : 10f, compact ? 8f : 12f);

		final Table slotsHead = new Table();
		slotsHead.left();
		final Label selKeyTitleLbl = truncate(MenuI18n.t("kc.ui.selectedKeyTitle"), theme.kicker);
		final Label selKeyPillLbl = new Label("-", theme.accent);
		final Table selKeyPill = new Table();
		selKeyPill.setBackground(theme.tagKicker);
		selKeyPill.pad(2f, 7f, 2f, 7f);
		selKeyPill.add(selKeyPillLbl);
		selKeyPill.setTouchable(Touchable.disabled);

		final Label boundStateLbl = new Label("", theme.accent);
		final Table boundStatePill = new Table();
		boundStatePill.setBackground(theme.tagNeutral);
		boundStatePill.pad(2f, 7f, 2f, 7f);
		boundStatePill.add(boundStateLbl);
		boundStatePill.setTouchable(Touchable.disabled);

		// Dual Binding Column Switcher (Col 1 / Col 2) placed right of header, left of Online Devices (#1050/#1070)
		final Table colToggleBar = new Table();
		colToggleBar.setBackground(theme.subCardBg);
		colToggleBar.pad(2f);
		final TextButton col1Btn = button(MenuI18n.t("kc.ui.col1"),
				kc.getActiveBindingColumn() == 0 ? theme.primarySmall : theme.segmentedItem, () -> {
					kc.setActiveBindingColumn(0);
					rebuildIfNeeded(true);
				}, true);
		col1Btn.setName("KC_COL_1");
		final TextButton col2Btn = button(MenuI18n.t("kc.ui.col2"),
				kc.getActiveBindingColumn() == 1 ? theme.primarySmall : theme.segmentedItem, () -> {
					kc.setActiveBindingColumn(1);
					rebuildIfNeeded(true);
				}, true);
		col2Btn.setName("KC_COL_2");
		colToggleBar.add(col1Btn).height(22f).spaceRight(2f);
		colToggleBar.add(col2Btn).height(22f);

		final Label onlineCountLbl = new Label("", theme.secondary);
		final Table onlineCountPill = new Table();
		onlineCountPill.setBackground(theme.tagNeutral);
		onlineCountPill.pad(2f, 7f, 2f, 7f);
		onlineCountPill.add(onlineCountLbl);
		onlineCountPill.setTouchable(Touchable.disabled);

		final Table slotsHeadLeft = new Table();
		slotsHeadLeft.left();
		slotsHeadLeft.add(selKeyTitleLbl).left().spaceRight(6f);
		slotsHeadLeft.add(selKeyPill).left().spaceRight(6f);
		slotsHeadLeft.add(boundStatePill).left();

		final Table slotsHeadRight = new Table();
		slotsHeadRight.right();
		slotsHeadRight.add(colToggleBar).spaceRight(8f);
		slotsHeadRight.add(onlineCountPill);

		if (compact || contentW < 640f) {
			slotsHead.add(slotsHeadLeft).growX().minWidth(0f).left().padBottom(5f).row();
			slotsHead.add(slotsHeadRight).right();
		} else {
			slotsHead.add(slotsHeadLeft).left();
			slotsHead.add().growX().minWidth(6f);
			slotsHead.add(slotsHeadRight).right();
		}
		slotsCard.add(slotsHead).growX().minWidth(0f).padBottom(5f).row();
		addHairline(slotsCard);

		final boolean condInline = !compact && contentW >= 920f;
		final List<SlotRowRef> slotRows = new ArrayList<>(1);
		for (var slot : slots) {
			if (deviceTab != slot && !(deviceTab == KeyConfigMenuController.DeviceSlot.CONTROLLER_1
					&& slot == KeyConfigMenuController.DeviceSlot.CONTROLLER_2)) continue;
			final Table sRow = new Table();
			sRow.setBackground(theme.row);
			sRow.pad(compact ? 4f : 5f, 6f, compact ? 4f : 5f, 6f);

			final Image slotDot = theme.dot(deviceSlotColor(slot));
			final Label slotLbl = truncate(slot.label(), theme.normal);

			final Label devNameLbl = truncate(kc.getDeviceDisplayName(slot), theme.secondary);
			devNameLbl.setAlignment(Align.left);
			final Table devNamePill = new Table();
			devNamePill.setBackground(theme.subCardBg);
			devNamePill.pad(2f, 7f, 2f, 7f);
			devNamePill.add(devNameLbl).growX().minWidth(0f);
			devNamePill.setTouchable(Touchable.disabled);

			final TextButton c1Pill = button("1: -", theme.focusAction, () -> {
				kc.setActiveBindingColumn(0);
				controller.markDirty();
			}, true);
			c1Pill.setName("KC_COL_BADGE_" + slot.name() + "_0");
			c1Pill.getLabel().setEllipsis(true);
			c1Pill.getLabelCell().minWidth(0f);

			final TextButton c2Pill = button("2: -", theme.quiet, () -> {
				kc.setActiveBindingColumn(1);
				controller.markDirty();
			}, true);
			c2Pill.setName("KC_COL_BADGE_" + slot.name() + "_1");
			c2Pill.getLabel().setEllipsis(true);
			c2Pill.getLabelCell().minWidth(0f);

			final Label condLbl = truncate("", theme.hint);
			final Table condPill = new Table();
			condPill.setBackground(theme.capsuleWarn);
			condPill.pad(0f);
			condPill.add(condLbl).minWidth(0f);
			condPill.setTouchable(Touchable.disabled);
			condPill.setVisible(false);

			final TextButton bindBtn = button(MenuI18n.t("kc.ui.rebind"), theme.focusAction, () -> {
				final KeyConfigMenuController.CaptureConflict cf = kc.getActiveConflict();
				if (cf != null && cf.targetRow() == kc.getSelectedRow() && cf.slot() == slot) {
					kc.retryConflictCapture();
				} else if (kc.isCapturingKey() && kc.getCaptureSlot() == slot) {
					kc.cancelCapture();
				} else {
					kc.startCapture(kc.getSelectedRow(), slot);
				}
				controller.markDirty();
			}, true);
			bindBtn.setName("KC_BIND_" + slot.name());

			final TextButton clearBtn = button(MenuI18n.t("kc.ui.clear"), theme.quiet, () -> {
				kc.clearSlot(kc.getSelectedRow(), slot);
				controller.markDirty();
			}, true);
			clearBtn.setName("KC_CLEAR_" + slot.name());

			final TextButton binding = kc.getActiveBindingColumn() == 0 ? c1Pill : c2Pill;
			final Cell<Table> condCell;
			final Table mainLine = new Table();
			mainLine.left();
			mainLine.add(slotDot).size(8f).spaceRight(6f);
			mainLine.add(slotLbl).width(compact ? 82f : 112f).left().padRight(6f);
			mainLine.add(devNamePill).growX().minWidth(0f).height(btnH - 2f).spaceRight(8f);
			if (condInline) {
				condCell = mainLine.add(condPill).width(0f).padRight(0f);
			} else {
				mainLine.row();
				condCell = mainLine.add(condPill).colspan(3).left().height(0f).padTop(0f);
				mainLine.row();
			}
			mainLine.add(binding).colspan(condInline ? 1 : 2).growX().minWidth(80f).height(btnH).padRight(8f);
			mainLine.add(bindBtn).minWidth(54f).height(btnH).padRight(4f);
			mainLine.add(clearBtn).minWidth(48f).height(btnH).right();
			sRow.add(mainLine).growX().minWidth(0f).row();
			slotsCard.add(sRow).growX().minWidth(0f).row();
			slotRows.add(new SlotRowRef(slot, sRow, devNameLbl, devNamePill, c1Pill, c2Pill,
					condPill, condLbl, condCell, condInline, bindBtn, clearBtn));
		}

		addBindingList(slotsCard, kc, initialItems, contentW - (compact ? 16f : 24f), compact);

		// Footer inside detail card: dual-column semantics left + explicit Reset Default slot target right
		addHairline(slotsCard);
		final Label dualHintLbl = new Label(MenuI18n.t("kc.ui.dualColHint"), theme.faint);
		dualHintLbl.setWrap(true);
		final Label resetTargetLbl = truncate("", theme.secondary);
		resetTargetLbl.setName("KC_RESET_DEFAULT_HINT");
		final Table detailFooter = new Table();
		if (compact || contentW < 760f) {
			detailFooter.add(dualHintLbl).growX().minWidth(0f).left().padBottom(3f).row();
			detailFooter.add(resetTargetLbl).growX().minWidth(0f).left();
		} else {
			detailFooter.add(dualHintLbl).growX().minWidth(0f).left().padRight(10f);
			detailFooter.add(resetTargetLbl).right();
		}
		slotsCard.add(detailFooter).growX().minWidth(0f).padTop(3f).row();

		final Label lastCapLbl = truncate("", theme.secondary);
		lastCapLbl.setVisible(false);
		final Cell<Label> lastCapCell = slotsCard.add(lastCapLbl).growX().minWidth(0f).left().height(0f).padTop(0f);
		if (!deviceTools) content.add(slotsCard).growX().minWidth(0f).row();

		// 4. Compact Bottom Utilities Row: Controller Device Selector & Detect | Music Select Input & Per-Device Quick Reset
		final Table ctrlCard = new Table();
		ctrlCard.setBackground(theme.transparentDrawable);
		ctrlCard.pad(compact ? 8f : 10f, compact ? 8f : 12f, compact ? 8f : 10f, compact ? 8f : 12f);
		addCardHeader(ctrlCard, KeyConfigMenuController.DeviceSlot.CONTROLLER_1.label(), null);

		final int ctrlCount = hasCtrl2Initial ? 2 : 1;
		final Image[] ctrlDots = new Image[ctrlCount];
		final Label[] ctrlNameLbls = new Label[ctrlCount];
		final TextButton[] ctrlDetectBtns = new TextButton[ctrlCount];
		for (int dev = 0; dev < ctrlCount; dev++) {
			if (dev > 0) {
				addHairline(ctrlCard);
				ctrlCard.add(truncate(KeyConfigMenuController.DeviceSlot.CONTROLLER_2.label(), theme.kicker))
						.growX().minWidth(0f).left().padTop(3f).padBottom(3f).row();
			}
			final int deviceIdx = dev;
			final KeyConfigMenuController.DeviceSlot ctrlSlot = dev == 0
					? KeyConfigMenuController.DeviceSlot.CONTROLLER_1
					: KeyConfigMenuController.DeviceSlot.CONTROLLER_2;
			final Table nameBox = new Table();
			nameBox.setBackground(theme.subCardBg);
			nameBox.pad(4f, 8f, 4f, 8f);
			final Image devDot = theme.dot(deviceSlotColor(ctrlSlot));
			final Label devLbl = truncate("", theme.normal);
			nameBox.add(devDot).size(7f).spaceRight(6f);
			nameBox.add(devLbl).growX().minWidth(0f).left();
			ctrlCard.add(nameBox).growX().minWidth(0f).padBottom(5f).row();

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
			ctrlDots[dev] = devDot;
			ctrlNameLbls[dev] = devLbl;
			ctrlDetectBtns[dev] = detectBtn;
		}

		final Table selectDefaultsCard = new Table();
		selectDefaultsCard.setBackground(theme.transparentDrawable);
		selectDefaultsCard.pad(compact ? 8f : 10f, compact ? 8f : 12f, compact ? 8f : 10f, compact ? 8f : 12f);
		addCardHeader(selectDefaultsCard, MenuI18n.t("kc.ui.selectAndDefaultsTitle"), null);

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
		selectDefaultsCard.add(selectRow).growX().minWidth(0f).padBottom(6f).row();
		addHairline(selectDefaultsCard);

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

		final Table resetBtnsRow = new Table();
		resetBtnsRow.add(resetKbBtn).uniformX().growX().minWidth(0f).height(btnH - 1f).spaceRight(5f);
		resetBtnsRow.add(resetCtrlBtn).uniformX().growX().minWidth(0f).height(btnH - 1f).spaceRight(5f);
		resetBtnsRow.add(resetMidiBtn).uniformX().growX().minWidth(0f).height(btnH - 1f);
		selectDefaultsCard.add(resetBtnsRow).growX().minWidth(0f).padTop(4f).row();

		if (deviceTools) {
			addTrainerColumns(content, contentW, ctrlCard, selectDefaultsCard);
		}

		// Unified In-Place Updater (zero scroll jump on selection, column toggle, live press, capture, conflict, or device change)
		inPlaceUpdaters.add(() -> {
			modeLbl.setText(kc.getModeLabel());
			orientLbl.setText(keyConfigOrientationLabel(kc));
			if (sideSwitchBtn != null) {
				sideSwitchBtn.setText(kc.getActivePlaySide() == PlaySide.P2 ? "1P" : "2P");
				sideSwitchBtn.setStyle(kc.getActivePlaySide() == PlaySide.P2 ? theme.focusAction : theme.quiet);
			}
			legacyBtn.setDisabled(main.getCurrentState() instanceof BMSPlayer);

			final int activeSlot = kc.getActiveProfileSlot();
			final int pendingSlot = kc.getPendingEmptyProfileSlot();
			for (int s = 0; s < profileSlotBtns.length; s++) {
				final boolean populated = kc.isProfileSlotPopulated(s);
				if (s == activeSlot) {
					profileSlotBtns[s].setStyle(theme.primarySmall);
				} else if (s == pendingSlot) {
					profileSlotBtns[s].setStyle(theme.focusAction);
				} else if (populated) {
					profileSlotBtns[s].setStyle(theme.quiet);
				} else {
					profileSlotBtns[s].setStyle(theme.segmentedItem);
				}
			}
			deleteSlotBtn.setDisabled(kc.getPopulatedProfileSlotCount() <= 1);

			final int activeCol = kc.getActiveBindingColumn();
			col1Btn.setStyle(activeCol == 0 ? theme.primarySmall : theme.segmentedItem);
			col2Btn.setStyle(activeCol == 1 ? theme.primarySmall : theme.segmentedItem);

			final KeyConfigMenuController.CaptureConflict conflict = kc.getActiveConflict();
			if (conflictBarMsgLbl != null && conflict != null) {
				conflictBarMsgLbl.setText(MenuI18n.tf("kc.ui.conflictBanner",
						conflict.slot().label(), conflict.inputName(), conflict.conflictingLabel()));
			}

			final List<KeyConfigMenuController.KeyItem> liveItems = kc.getKeyItems();
			final boolean hasCtrl2 = kc.hasController2();
			final boolean allowLiveHighlight = !kc.isCapturingAny();
			for (int i = 0; i < tileRefs.size(); i++) {
				final KeyTileRef ref = tileRefs.get(i);
				if (ref.rowIndex() < 0 || ref.rowIndex() >= liveItems.size()) {
					continue;
				}
				final boolean pressed = allowLiveHighlight && kc.isRowPhysicallyPressed(ref.rowIndex());
				updateKeyTileVisual(kc, ref, liveItems.get(ref.rowIndex()), conflict, hasCtrl2, pressed);
			}

			final KeyConfigMenuController.KeyItem sel = kc.getSelectedKeyItem();
			final int selRow = kc.getSelectedRow();
			final String slotSuffix = MenuI18n.tf("kc.ui.slotSuffix", activeSlot + 1);
			selKeyPillLbl.setText((sel != null ? sel.label() : "-") + " \u00b7 " + slotSuffix);

			final int boundDevices = sel != null ? kc.getBoundDeviceCount(selRow) : 0;
			final boolean selHasConflict = conflict != null && conflict.targetRow() == selRow;
			if (selHasConflict) {
				boundStatePill.setBackground(theme.capsuleDanger);
				boundStateLbl.setText(MenuI18n.t("kc.ui.tileConflict"));
				boundStateLbl.setStyle(theme.error);
			} else {
				boundStatePill.setBackground(boundDevices > 0 ? theme.tagKicker : theme.tagNeutral);
				boundStateLbl.setText(boundDevices == 1
						? MenuI18n.t("kc.ui.boundDeviceSingle")
						: MenuI18n.tf("kc.ui.boundDevicesCount", boundDevices));
				boundStateLbl.setStyle(boundDevices > 0 ? theme.accent : theme.faint);
			}
			onlineCountLbl.setText(MenuI18n.tf("kc.ui.onlineDevicesCount",
					kc.getOnlineDeviceCount(), kc.getTotalDeviceSlotCount()));

			for (int i = 0; i < slotRows.size(); i++) {
				final SlotRowRef sr = slotRows.get(i);
				final boolean slotConflict = conflict != null
						&& conflict.targetRow() == selRow
						&& conflict.slot() == sr.slot();
				final boolean slotWaiting = !slotConflict && sel != null && sel.waiting()
						&& (sel.waitingSlot() == sr.slot()
								|| (sr.slot() != null && sel.waitingSlot() == KeyConfigMenuController.DeviceSlot.ALL));
				final boolean exactWaiting = !slotConflict && sel != null && sel.waiting() && sel.waitingSlot() == sr.slot();

				final String devDisplay = kc.getDeviceDisplayName(sr.slot());
				sr.devNameLbl().setText(devDisplay.isBlank() ? MenuI18n.t("kc.device.unselected") : devDisplay);
				sr.devNamePill().setBackground(slotConflict ? theme.capsuleDanger : theme.subCardBg);
				sr.devNameLbl().setStyle(slotConflict ? theme.error : theme.secondary);

				final String rawC1 = kc.getSlotBindingText(selRow, sr.slot(), 0);
				final String rawC2 = kc.getSlotBindingText(selRow, sr.slot(), 1);
				final boolean hasC1 = isBindingAssigned(rawC1);
				final boolean hasC2 = isBindingAssigned(rawC2);
				final boolean anyAssigned = hasC1 || hasC2;
				final boolean online = kc.isDeviceSlotOnline(sr.slot());
				final boolean offlineWithBinding = !slotConflict && !online && anyAssigned;
				final boolean offlineUnbound = !slotConflict && !online && !anyAssigned;

				final String unboundTxt = MenuI18n.t("kc.ui.unassigned");
				String c1Label = "1: " + (hasC1 ? rawC1 : unboundTxt);
				String c2Label = "2: " + (hasC2 ? rawC2 : unboundTxt);
				if (slotConflict) {
					if (activeCol == 0) c1Label = "1: " + MenuI18n.tf("kc.ui.slotConflictValue", conflict.inputName());
					else c2Label = "2: " + MenuI18n.tf("kc.ui.slotConflictValue", conflict.inputName());
				} else if (slotWaiting) {
					if (activeCol == 0) c1Label = "1: ...";
					else c2Label = "2: ...";
				}
				sr.col1Btn().setText(c1Label);
				sr.col2Btn().setText(c2Label);
				sr.col1Btn().setStyle(slotConflict && activeCol == 0 ? theme.danger
						: (activeCol == 0 ? theme.focusAction : theme.quiet));
				sr.col2Btn().setStyle(slotConflict && activeCol == 1 ? theme.danger
						: (activeCol == 1 ? theme.focusAction : theme.quiet));

				sr.row().setBackground(slotConflict ? theme.kcConflictBar : theme.row);
				if (slotConflict) {
					sr.bindBtn().setText(MenuI18n.t("kc.ui.retryCapture"));
					sr.bindBtn().setStyle(theme.primarySmall);
				} else if (slotWaiting) {
					sr.bindBtn().setText(MenuI18n.t(exactWaiting ? "kc.ui.cancel" : "kc.ui.rebind"));
					sr.bindBtn().setStyle(exactWaiting ? theme.primarySmall : theme.focusAction);
				} else {
					sr.bindBtn().setText(MenuI18n.t("kc.ui.rebind"));
					sr.bindBtn().setStyle(sr.slot() == KeyConfigMenuController.DeviceSlot.KEYBOARD
							? theme.primarySmall : theme.quiet);
				}
				sr.clearBtn().setDisabled(kc.isClearDisabled(selRow, sr.slot()));

				if (slotConflict) {
					sr.condPill().setVisible(true);
					sr.condPill().setBackground(theme.capsuleDanger);
					sr.condPill().pad(1f, 6f, 1f, 6f);
					sr.condLbl().setText(MenuI18n.tf("kc.ui.slotOccupiedBadge", conflict.conflictingLabel()));
					sr.condLbl().setStyle(theme.error);
					sr.condPill().invalidate();
					sr.condPill().pack();
					if (sr.condInline()) {
						sr.condCell().width(sr.condPill().getPrefWidth()).padRight(6f);
					} else {
						sr.condCell().height(20f).padTop(3f);
					}
					sr.row().invalidateHierarchy();
				} else if (offlineWithBinding) {
					sr.condPill().setVisible(true);
					sr.condPill().setBackground(theme.tagRestart);
					sr.condPill().pad(1f, 6f, 1f, 6f);
					sr.condLbl().setText(MenuI18n.t("kc.ui.disconnectedKept"));
					sr.condLbl().setStyle(theme.hint);
					sr.condPill().invalidate();
					sr.condPill().pack();
					if (sr.condInline()) {
						sr.condCell().width(sr.condPill().getPrefWidth()).padRight(6f);
					} else {
						sr.condCell().height(20f).padTop(3f);
					}
					sr.row().invalidateHierarchy();
				} else if (offlineUnbound) {
					sr.condPill().setVisible(true);
					sr.condPill().setBackground(theme.tagNeutral);
					sr.condPill().pad(1f, 6f, 1f, 6f);
					sr.condLbl().setText(MenuI18n.t("kc.ui.disconnected"));
					sr.condLbl().setStyle(theme.faint);
					sr.condPill().invalidate();
					sr.condPill().pack();
					if (sr.condInline()) {
						sr.condCell().width(sr.condPill().getPrefWidth()).padRight(6f);
					} else {
						sr.condCell().height(20f).padTop(3f);
					}
					sr.row().invalidateHierarchy();
				} else if (sr.condPill().isVisible()) {
					sr.condPill().setVisible(false);
					sr.condPill().pad(0f);
					sr.condLbl().setText("");
					if (sr.condInline()) {
						sr.condCell().width(0f).padRight(0f);
					} else {
						sr.condCell().height(0f).padTop(0f);
					}
					sr.row().invalidateHierarchy();
				}
			}

			resetTargetLbl.setText(MenuI18n.tf("kc.ui.resetDefaultFooter",
					activeSlot + 1, MenuI18n.t(kc.getActiveSlotDefaultDescriptionKey())));

			final String lastCap = kc.getLastCapturedSummary();
			if (lastCap != null && !lastCap.isBlank()) {
				lastCapLbl.setText(MenuI18n.tf("kc.ui.lastCaptured", lastCap));
				if (!lastCapLbl.isVisible()) {
					lastCapLbl.setVisible(true);
					lastCapCell.height(18f).padTop(3f);
					slotsCard.invalidateHierarchy();
				}
			} else if (lastCapLbl.isVisible()) {
				lastCapLbl.setVisible(false);
				lastCapLbl.setText("");
				lastCapCell.height(0f).padTop(0f);
				slotsCard.invalidateHierarchy();
			}

			for (int dev = 0; dev < ctrlCount; dev++) {
				final KeyConfigMenuController.DeviceSlot ctrlSlot = dev == 0
						? KeyConfigMenuController.DeviceSlot.CONTROLLER_1
						: KeyConfigMenuController.DeviceSlot.CONTROLLER_2;
				final boolean online = kc.isDeviceSlotOnline(ctrlSlot);
				ctrlDots[dev].setColor(online ? deviceSlotColor(ctrlSlot) : theme.cMuted);
				final String name = kc.getDeviceDisplayName(ctrlSlot);
				final boolean hasName = name != null && !name.isBlank()
						&& !name.equals(MenuI18n.t("kc.device.unselected"));
				ctrlNameLbls[dev].setText(hasName ? name : MenuI18n.t("kc.ui.unassigned"));
				ctrlNameLbls[dev].setStyle(hasName ? theme.normal : theme.faint);
				final boolean detecting = kc.getDeviceSelectionSlot() == dev;
				ctrlDetectBtns[dev].setText(MenuI18n.t(detecting ? "kc.ui.cancel" : "kc.ui.detectByPress"));
				ctrlDetectBtns[dev].setStyle(detecting ? theme.primarySmall : theme.focusAction);
			}

			selLbl.setText(kc.getMusicSelectInputLabel());
		});
	}

	private void addKeyConfigLegendItem(Table legend, KeyConfigMenuController.DeviceSlot slot, boolean last) {
		legend.add(theme.dot(deviceSlotColor(slot))).size(6f).spaceRight(4f);
		legend.add(new Label(slot.label(), theme.faint)).spaceRight(last ? 0f : 8f);
	}

	private RotatingTurntableActor createTurntableEmblem(KeyConfigMenuController kc, int side, String sideText) {
		return new RotatingTurntableActor(theme, kc, side, sideText);
	}

	private void bindOtherSide(KeyConfigMenuController kc, PlaySide side, List<KeyTileRef> refs) {
		for (KeyTileRef ref : refs) {
			final int row = ref.rowIndex();
			ref.root().setName("KC_PREVIEW_" + side + "_" + row);
			ref.root().clearListeners();
			ref.root().setBackground(ref.isScratch() ? theme.keyCodeBoxInvalid :
					ref.isBlack() ? theme.keyBlackPad : theme.keyWhitePad);
			ref.root().addListener(new ClickListener() {
				@Override public void clicked(InputEvent event, float x, float y) {
					if (!kc.switchPlaySide(side)) return;
					kc.startCapture(row, deviceTab);
					rebuildIfNeeded(true);
				}
			});
			if (ref.bindLbl() != null) {
				inPlaceUpdaters.add(() -> ref.bindLbl().setText(kc.getSlotBindingText(
						side, row, deviceTab, kc.getActiveBindingColumn())));
			}
		}
	}

	private void populateKeyConfigDeck(
			Table deckWell,
			KeyConfigMenuController kc,
			List<KeyConfigMenuController.KeyItem> items,
			float deckInnerW,
			boolean compact,
			Label.LabelStyle whiteSmallStyle,
			Label.LabelStyle blackSmallStyle,
			List<KeyTileRef> outRefs) {
		final int modeIdx = kc.getModeIndex();
		final boolean singleRight = kc.isEditingRightSide();
		final boolean dpWideRow = !compact && deckInnerW >= 780f;
		switch (modeIdx) {
			case 0, 1 -> {
				final int count = modeIdx == 0 ? 5 : 7;
				final Table pair = new Table();
				final boolean horizontal = deckInnerW >= 682f;
				final float sideWidth = horizontal ? (deckInnerW - 14f) * .5f : deckInnerW;
				for (PlaySide side : PlaySide.values()) {
					final boolean right = side == PlaySide.P2;
					final boolean editable = right == singleRight;
					final Table half = new Table();
					half.setName("KC_DECK_" + side);
					final List<KeyTileRef> refs = editable ? outRefs : new ArrayList<>();
					buildIidxSideDeck(half, kc, items, 0, count, count, count + 1, right, right ? 1 : 0,
							side.label(), side.label(), sideWidth - 8f, true, compact || sideWidth < 410f,
							whiteSmallStyle, blackSmallStyle, refs);
					if (!editable) bindOtherSide(kc, side, refs);
					pair.add(half).width(sideWidth).top().spaceRight(horizontal ? 14f : 0f);
					if (!horizontal) pair.row();
				}
				deckWell.add(pair).growX().minWidth(0f).row();
			}
			case 2 -> buildPopnDeck(deckWell, kc, items, compact, whiteSmallStyle, blackSmallStyle, outRefs);
			case 3 -> { // 10K DP: full twin 5K decks (side-by-side on wide, stacked on narrow)
				if (dpWideRow) {
					final float sideW = Math.max(300f, (deckInnerW - 11f) * 0.5f);
					final Table dpRow = new Table();
					final Table p1 = new Table();
					p1.setBackground(theme.subCardBg);
					p1.pad(6f);
					final Table p2 = new Table();
					p2.setBackground(theme.subCardBg);
					p2.pad(6f);
					buildIidxSideDeck(p1, kc, items, 0, 5, 5, 6, false, 0, "1P", MenuI18n.t("kc.ui.side1pTag"), sideW, true, false,
							whiteSmallStyle, blackSmallStyle, outRefs);
					buildIidxSideDeck(p2, kc, items, 7, 5, 12, 13, true, 1, "2P", MenuI18n.t("kc.ui.side2pTag"), sideW, true, false,
							whiteSmallStyle, blackSmallStyle, outRefs);
					dpRow.add(p1).uniformX().growX().minWidth(0f).top().spaceRight(8f);
					dpRow.add(p2).uniformX().growX().minWidth(0f).top();
					deckWell.add(dpRow).growX().minWidth(0f).row();
				} else {
					buildIidxSideDeck(deckWell, kc, items, 0, 5, 5, 6, false, 0, "1P", MenuI18n.t("kc.ui.side1pTag"), deckInnerW, true, compact,
							whiteSmallStyle, blackSmallStyle, outRefs);
					buildIidxSideDeck(deckWell, kc, items, 7, 5, 12, 13, true, 1, "2P", MenuI18n.t("kc.ui.side2pTag"), deckInnerW, true, compact,
							whiteSmallStyle, blackSmallStyle, outRefs);
				}
			}
			case 4 -> { // 14K DP: full symmetric twin 7K decks matching 7K fidelity (side-by-side on wide, stacked on narrow)
				if (dpWideRow) {
					final float sideW = Math.max(360f, (deckInnerW - 11f) * 0.5f);
					final Table dpRow = new Table();
					final Table p1 = new Table();
					p1.setBackground(theme.subCardBg);
					p1.pad(6f);
					final Table p2 = new Table();
					p2.setBackground(theme.subCardBg);
					p2.pad(6f);
					buildIidxSideDeck(p1, kc, items, 0, 7, 7, 8, false, 0, "1P", MenuI18n.t("kc.ui.side1pTag"), sideW, true, false,
							whiteSmallStyle, blackSmallStyle, outRefs);
					buildIidxSideDeck(p2, kc, items, 9, 7, 16, 17, true, 1, "2P", MenuI18n.t("kc.ui.side2pTag"), sideW, true, false,
							whiteSmallStyle, blackSmallStyle, outRefs);
					dpRow.add(p1).uniformX().growX().minWidth(0f).top().spaceRight(8f);
					dpRow.add(p2).uniformX().growX().minWidth(0f).top();
					deckWell.add(dpRow).growX().minWidth(0f).row();
				} else {
					buildIidxSideDeck(deckWell, kc, items, 0, 7, 7, 8, false, 0, "1P", MenuI18n.t("kc.ui.side1pTag"), deckInnerW, true, compact,
							whiteSmallStyle, blackSmallStyle, outRefs);
					buildIidxSideDeck(deckWell, kc, items, 9, 7, 16, 17, true, 1, "2P", MenuI18n.t("kc.ui.side2pTag"), deckInnerW, true, compact,
							whiteSmallStyle, blackSmallStyle, outRefs);
				}
			}
			case 5 -> {
				for (PlaySide side : PlaySide.values()) {
					final boolean editable = side == kc.getActivePlaySide();
					final List<KeyTileRef> refs = editable ? outRefs : new ArrayList<>();
					final Table half = new Table();
					half.setName("KC_DECK_" + side);
					buildPianoSideDeck(half, kc, items, 0, side.label(), false, compact ? 72f : 92f, compact,
							whiteSmallStyle, blackSmallStyle, refs);
					if (!editable) bindOtherSide(kc, side, refs);
					deckWell.add(half).growX().minWidth(0f).padBottom(6f).row();
				}
			}
			case 6 -> { // 48K (24K DP: 1P/2P W-UP & W-DN in each side header, ONE shared START/SELECT/FUNC in top header)
				buildPianoSideDeck(deckWell, kc, items, 0, "1P", true, compact ? 68f : 74f, compact,
						whiteSmallStyle, blackSmallStyle, outRefs);
				buildPianoSideDeck(deckWell, kc, items, 26, "2P", true, compact ? 68f : 74f, compact,
						whiteSmallStyle, blackSmallStyle, outRefs);
			}
			default -> {
				final Table grid = new Table();
				for (int i = 0; i < items.size(); i++) {
					final KeyTileRef ref = createKeyCapTile(kc, i, shortKeyTileLabel(items.get(i).label()),
							KeyTileKind.MAIN_KEY, false, false, false, whiteSmallStyle, blackSmallStyle);
					outRefs.add(ref);
					grid.add(ref.root()).uniformX().growX().minWidth(0f).height(48f).pad(2f);
					if ((i + 1) % 4 == 0) grid.row();
				}
				deckWell.add(grid).growX().minWidth(0f).row();
			}
		}
	}

	private void buildIidxSideDeck(
			Table parent, KeyConfigMenuController kc, List<KeyConfigMenuController.KeyItem> items,
			int keyStart, int keyCount, int fScrIdx, int rScrIdx, boolean scratchOnRight,
			int turntableSide, String discLabel, String sideHeader, float availW, boolean dpMode, boolean compact,
			Label.LabelStyle whiteSmallStyle, Label.LabelStyle blackSmallStyle, List<KeyTileRef> outRefs) {
		if (sideHeader != null) {
			final Label sh = truncate(sideHeader, theme.kicker);
			sh.setAlignment(scratchOnRight ? Align.right : Align.left);
			parent.add(sh).growX().minWidth(0f).padBottom(4f).row();
		}
		final boolean tightSide = compact || availW < 410f;
		final float keyH = compact ? 44f : (dpMode ? 50f : 56f);
		final float gap = tightSide ? 3f : 5f;
		final float scrW = tightSide ? 56f : (dpMode ? 64f : 78f);
		final float discD = tightSide ? 56f : (availW >= 540f ? 76f : 64f);

		final Table scrCol = new Table();
		final KeyTileRef fScr = createKeyCapTile(kc, fScrIdx, "F-SCR", KeyTileKind.MAIN_KEY,
				false, true, false, whiteSmallStyle, blackSmallStyle);
		final KeyTileRef rScr = createKeyCapTile(kc, rScrIdx, "R-SCR", KeyTileKind.MAIN_KEY,
				false, true, false, whiteSmallStyle, blackSmallStyle);
		outRefs.add(fScr);
		outRefs.add(rScr);
		scrCol.add(fScr.root()).width(scrW).height(keyH).padBottom(gap).row();
		scrCol.add(rScr.root()).width(scrW).height(keyH);

		final RotatingTurntableActor discEmblem = createTurntableEmblem(kc, turntableSide, discLabel != null ? discLabel : "1P");
		final Table turntableCluster = new Table();
		if (scratchOnRight) {
			turntableCluster.add(scrCol).top().spaceRight(tightSide ? 4f : 7f);
			turntableCluster.add(discEmblem).size(discD).center();
		} else {
			turntableCluster.add(discEmblem).size(discD).center().spaceRight(tightSide ? 4f : 7f);
			turntableCluster.add(scrCol).top();
		}

		final Table keysPanel = new Table();
		final Table upperRow = new Table();
		final Table lowerRow = new Table();
		for (int k = 0; k < keyCount; k++) {
			final int rowIdx = keyStart + k;
			final boolean black = (k % 2) == 1;
			final String shortLbl = String.valueOf(k + 1);
			final KeyTileRef ref = createKeyCapTile(kc, rowIdx, shortLbl, KeyTileKind.MAIN_KEY,
					black, false, false, whiteSmallStyle, blackSmallStyle);
			outRefs.add(ref);
			if (black) {
				upperRow.add(ref.root()).uniformX().growX().minWidth(0f).height(keyH)
						.spaceRight(k + 2 < keyCount ? gap : 0f);
			} else {
				lowerRow.add(ref.root()).uniformX().growX().minWidth(0f).height(keyH)
						.spaceRight(k + 2 < keyCount ? gap : 0f);
			}
		}
		final float keysWidth = availW - discD - scrW - (tightSide ? 9f : 17f);
		final float staggerPad = Math.max(0f, (keysWidth + gap) / (keyCount + 1));
		keysPanel.add(upperRow).growX().minWidth(0f).padLeft(staggerPad).padRight(staggerPad).padBottom(gap).row();
		keysPanel.add(lowerRow).growX().minWidth(0f);

		final Table sideRow = new Table();
		if (scratchOnRight) {
			sideRow.add(keysPanel).growX().minWidth(0f).spaceRight(tightSide ? 5f : 10f);
			sideRow.add(turntableCluster).center();
		} else {
			sideRow.add(turntableCluster).center().spaceRight(tightSide ? 5f : 10f);
			sideRow.add(keysPanel).growX().minWidth(0f);
		}
		parent.add(sideRow).growX().minWidth(0f).padBottom(sideHeader != null && (compact || availW < 780f) ? 6f : 0f).row();
	}

	private void buildPopnDeck(
			Table parent, KeyConfigMenuController kc, List<KeyConfigMenuController.KeyItem> items,
			boolean compact, Label.LabelStyle whiteSmallStyle, Label.LabelStyle blackSmallStyle,
			List<KeyTileRef> outRefs) {
		final float keyH = compact ? 44f : 52f;
		final float gap = 4f;
		final Table upperRow = new Table();
		final Table lowerRow = new Table();
		for (int k = 0; k < 9 && k < items.size(); k++) {
			final boolean upper = (k % 2) == 1;
			final KeyTileRef ref = createKeyCapTile(kc, k, String.valueOf(k + 1), KeyTileKind.MAIN_KEY,
					upper, false, false, whiteSmallStyle, blackSmallStyle);
			outRefs.add(ref);
			if (upper) {
				upperRow.add(ref.root()).uniformX().growX().minWidth(0f).height(keyH).spaceRight(k < 7 ? gap : 0f);
			} else {
				lowerRow.add(ref.root()).uniformX().growX().minWidth(0f).height(keyH).spaceRight(k < 8 ? gap : 0f);
			}
		}
		final float staggerPad = compact ? 14f : 32f;
		parent.add(upperRow).growX().minWidth(0f).padLeft(staggerPad).padRight(staggerPad).padBottom(gap).row();
		parent.add(lowerRow).growX().minWidth(0f).row();
	}

	private void buildPianoSideDeck(
			Table parent, KeyConfigMenuController kc, List<KeyConfigMenuController.KeyItem> items,
			int offset, String sideHeader, boolean includeSideWheels, float pianoHeight,
			boolean compact, Label.LabelStyle whiteSmallStyle, Label.LabelStyle blackSmallStyle,
			List<KeyTileRef> outRefs) {
		if (sideHeader != null || includeSideWheels) {
			final Table subHead = new Table();
			subHead.left();
			if (sideHeader != null) {
				subHead.add(theme.solidBadge(sideHeader, theme.kicker, theme.tagKicker)).left().spaceRight(6f);
			}
			subHead.add().growX().minWidth(4f);
			if (includeSideWheels && offset + 25 < items.size()) {
				final String upLbl = sideHeader != null ? (sideHeader + " W-UP") : "W-UP";
				final String dnLbl = sideHeader != null ? (sideHeader + " W-DN") : "W-DN";
				final KeyTileRef wUp = createKeyCapTile(kc, offset + 24, upLbl, KeyTileKind.HEADER_PILL,
						false, true, false, whiteSmallStyle, blackSmallStyle);
				final KeyTileRef wDn = createKeyCapTile(kc, offset + 25, dnLbl, KeyTileKind.HEADER_PILL,
						false, true, false, whiteSmallStyle, blackSmallStyle);
				outRefs.add(wUp);
				outRefs.add(wDn);
				subHead.add(wUp.root()).height(28f).spaceRight(4f);
				subHead.add(wDn.root()).height(28f).right();
			}
			parent.add(subHead).growX().minWidth(0f).padTop(offset > 0 ? 6f : 0f).padBottom(4f).row();
		}

		final Table[] whiteTiles = new Table[PianoDeckGroup.WHITE_OFFSETS.length];
		final Table[] blackTiles = new Table[PianoDeckGroup.BLACK_OFFSETS.length];
		for (int i = 0; i < PianoDeckGroup.WHITE_OFFSETS.length; i++) {
			final int rowIdx = offset + PianoDeckGroup.WHITE_OFFSETS[i];
			if (rowIdx >= items.size()) continue;
			final String lbl = shortKeyTileLabel(items.get(rowIdx).label());
			final KeyTileRef ref = createKeyCapTile(kc, rowIdx, lbl, KeyTileKind.PIANO_WHITE,
					false, false, false, whiteSmallStyle, blackSmallStyle);
			outRefs.add(ref);
			whiteTiles[i] = ref.root();
		}
		for (int i = 0; i < PianoDeckGroup.BLACK_OFFSETS.length; i++) {
			final int rowIdx = offset + PianoDeckGroup.BLACK_OFFSETS[i];
			if (rowIdx >= items.size()) continue;
			final String lbl = shortKeyTileLabel(items.get(rowIdx).label());
			final KeyTileRef ref = createKeyCapTile(kc, rowIdx, lbl, KeyTileKind.PIANO_BLACK,
					true, false, false, whiteSmallStyle, blackSmallStyle);
			outRefs.add(ref);
			blackTiles[i] = ref.root();
		}
		final PianoDeckGroup piano = new PianoDeckGroup(whiteTiles, blackTiles, pianoHeight);
		parent.add(piano).growX().minWidth(0f).height(pianoHeight).row();
	}

	private KeyTileRef createKeyCapTile(
			KeyConfigMenuController kc, int rowIndex, String shortTitle, KeyTileKind kind,
			boolean isBlack, boolean isScratch, boolean isUtility,
			Label.LabelStyle whiteSmallStyle, Label.LabelStyle blackSmallStyle) {
		final Table tile = new Table();
		tile.setName("KC_KEY_" + rowIndex);
		tile.setTouchable(Touchable.enabled);

		final Table dotRow = new Table();
		dotRow.center();
		dotRow.setTouchable(Touchable.disabled);
		final Image dotKb = theme.dot(theme.cDevKeyboard);
		final Image dotC1 = theme.dot(theme.cDevCtrl1);
		final Image dotC2 = theme.dot(theme.cDevCtrl2);
		final Image dotMidi = theme.dot(theme.cDevMidi);
		dotKb.setVisible(false);
		dotC1.setVisible(false);
		dotC2.setVisible(false);
		dotMidi.setVisible(false);
		final Cell<Image> dotKbCell = dotRow.add(dotKb).size(0f).spaceRight(0f);
		final Cell<Image> dotC1Cell = dotRow.add(dotC1).size(0f).spaceRight(0f);
		final Cell<Image> dotC2Cell = dotRow.add(dotC2).size(0f).spaceRight(0f);
		final Cell<Image> dotMidiCell = dotRow.add(dotMidi).size(0f).spaceRight(0f);

		final Label.LabelStyle baseStyle = isUtility ? theme.secondary
				: (isScratch ? theme.error : (isBlack ? blackSmallStyle : whiteSmallStyle));
		final Label titleLbl;
		final Label bindLbl;
		final Cell<Table> dotRowCell;

		switch (kind) {
			case HEADER_PILL -> {
				tile.center();
				tile.pad(3f, 8f, 3f, 8f);
				titleLbl = new Label(shortTitle, baseStyle);
				titleLbl.setAlignment(Align.center);
				titleLbl.setTouchable(Touchable.disabled);
				bindLbl = null;
				tile.add(titleLbl).center();
				dotRowCell = tile.add(dotRow).center().height(6f).padLeft(0f);
			}
			case PIANO_WHITE -> {
				tile.bottom();
				tile.pad(0f, 1f, 4f, 1f);
				titleLbl = truncate(shortTitle, whiteSmallStyle);
				titleLbl.setAlignment(Align.center);
				titleLbl.setTouchable(Touchable.disabled);
				bindLbl = null;
				dotRowCell = tile.add(dotRow).center().height(6f).padBottom(2f);
				tile.row();
				tile.add(titleLbl).growX().minWidth(0f);
			}
			case PIANO_BLACK -> {
				tile.center();
				tile.pad(2f, 1f, 3f, 1f);
				titleLbl = truncate(shortTitle, blackSmallStyle);
				titleLbl.setAlignment(Align.center);
				titleLbl.setTouchable(Touchable.disabled);
				bindLbl = null;
				tile.add(titleLbl).growX().minWidth(0f).row();
				dotRowCell = tile.add(dotRow).center().height(6f).padTop(2f);
			}
			default -> {
				tile.center();
				tile.pad(4f, 4f, 5f, 4f);
				titleLbl = truncate(shortTitle, baseStyle);
				titleLbl.setAlignment(Align.center);
				titleLbl.setTouchable(Touchable.disabled);
				bindLbl = truncate("-", isScratch ? theme.secondary : baseStyle);
				bindLbl.setAlignment(Align.center);
				bindLbl.setTouchable(Touchable.disabled);
				tile.add(titleLbl).growX().minWidth(0f).row();
				tile.add(bindLbl).growX().minWidth(0f).row();
				dotRowCell = tile.add(dotRow).center().height(6f).padTop(2f);
			}
		}

		tile.addListener(new ClickListener() {
			@Override
			public void clicked(InputEvent event, float x, float y) {
				if (kc.isCapturingKey() && kc.getSelectedRow() == rowIndex) {
					kc.cancelCapture();
				} else {
					kc.startCapture(rowIndex, bindingDevice(kc, rowIndex));
				}
				controller.markDirty();
			}
		});
		return new KeyTileRef(rowIndex, shortTitle, kind, tile, titleLbl, bindLbl,
				dotRow, dotRowCell, dotKb, dotC1, dotC2, dotMidi,
				dotKbCell, dotC1Cell, dotC2Cell, dotMidiCell,
				whiteSmallStyle, blackSmallStyle,
				isBlack, isScratch, isUtility);
	}

	/** Both sides are visible. Reading the inactive bank must not switch the active player
	 * or modify input state. Only an explicit click on a binding starts capture. */
	private void addBindingList(Table parent, KeyConfigMenuController kc,
			List<KeyConfigMenuController.KeyItem> items, float width, boolean compact) {
		final boolean separate = kc.supportsSideSwitch();
		final int modeIndex = kc.getModeIndex();
		final int split = sharedSystemStartIndex(modeIndex);
		final boolean twoDecks = modeIndex == 3 || modeIndex == 4 || modeIndex == 6;
		final boolean pair = separate || twoDecks;
		final Table grid = new Table();
		final float gap = Math.min(36f, width * .04f);
		final boolean horizontal = pair && width > 580f;
		final float colWidth = horizontal ? (width - gap) * .5f : width;
		for (int lane = 0; lane < (pair ? 2 : 1); lane++) {
			final PlaySide side = lane == 0 ? PlaySide.P1 : PlaySide.P2;
			final int start = twoDecks && lane == 1 ? split / 2 : 0;
			final int end = twoDecks ? (lane == 0 ? split / 2 : split) : items.size();
			final Table list = new Table();
			list.top().left();
			final Table heading = new Table();
			final String device = deviceTab == KeyConfigMenuController.DeviceSlot.CONTROLLER_1
					? MenuI18n.t("ui.home.controller") : deviceTab.label();
			final Label name = truncate((pair ? side.label() + "   /   " : "") + device, theme.secondary);
			heading.add(name).growX().minWidth(0f).left();
			heading.add(new Label(MenuI18n.t("ui.home.currentBinding"), theme.faint)).right().padRight(28f);
			list.add(heading).height(31f).growX().row();
			addHairline(list);
			for (int row = start; row < end; row++) {
				addBindingRow(list, kc, items.get(row), side, separate, compact);
			}
			if (lane == 1 && !horizontal) grid.row();
			grid.add(list).width(colWidth).top().padLeft(horizontal && lane == 1 ? gap : 0f);
		}
		if (twoDecks && split < items.size()) {
			final Table shared = new Table();
			for (int row = split; row < items.size(); row++) {
				addBindingRow(shared, kc, items.get(row), PlaySide.P1, false, compact);
			}
			grid.row();
			grid.add(shared).colspan(horizontal ? 2 : 1).growX().padTop(8f);
		}
		parent.add(grid).growX().minWidth(0f).padTop(7f).row();
	}

	private void addBindingRow(Table list, KeyConfigMenuController kc, KeyConfigMenuController.KeyItem item,
			PlaySide side, boolean switchable, boolean compact) {
		final int rowIndex = item.rowIndex();
		final var slot = bindingDevice(kc, rowIndex);
		final String suffix = side.name() + "_" + rowIndex;
		final Table line = new Table();
		final TextButton bind = button("", theme.link, () -> {
			if (switchable && side != kc.getActivePlaySide() && !kc.switchPlaySide(side)) return;
			if (kc.isCapturingKey() && kc.getSelectedRow() == rowIndex && kc.getCaptureSlot() == slot) kc.cancelCapture();
			else kc.startCapture(rowIndex, slot);
			controller.markDirty();
		}, true);
		bind.setName("KC_MAP_" + suffix);
		bind.clearChildren();
		bind.pad(0f, 5f, 0f, 6f);
		final Label value = truncate("", theme.secondary);
		value.setAlignment(Align.right);
		bind.add(truncate(item.label(), compact ? theme.secondary : theme.normal)).minWidth(0f).growX().left();
		bind.add(value).minWidth(0f).growX().right().spaceLeft(6f);
		TextButton clear = symbolButton(Symbol.CLOSE, "KC_UNBIND_" + suffix, () -> {
			if (switchable && kc.getActivePlaySide() != side) return;
			kc.clearSlot(rowIndex, slot);
			controller.markDirty();
		});
		line.add(bind).growX().minWidth(0f).height(compact ? 29f : 35f);
		line.add(clear).size(26f);
		list.add(line).growX().row();
		addHairline(list);
		inPlaceUpdaters.add(() -> {
			final boolean current = !switchable || kc.getActivePlaySide() == side;
			final boolean selected = current && kc.getSelectedRow() == rowIndex;
			final boolean waiting = selected && kc.isCapturingKey() && kc.getCaptureSlot() == slot;
			final String text = kc.getSlotBindingText(side, rowIndex, slot, kc.getActiveBindingColumn());
			value.setText(waiting ? "..." : isBindingAssigned(text) ? text : "-");
			value.setStyle(selected ? theme.accent : theme.secondary);
			line.setBackground(selected ? theme.selected : theme.transparentDrawable);
			clear.setDisabled(!current || kc.isClearDisabled(rowIndex, slot) || !isBindingAssigned(text));
			clear.setVisible(!clear.isDisabled());
		});
	}

	private KeyConfigMenuController.DeviceSlot bindingDevice(KeyConfigMenuController kc, int row) {
		if (deviceTab == KeyConfigMenuController.DeviceSlot.CONTROLLER_1 && kc.hasController2()) {
			final int length = sharedSystemStartIndex(kc.getModeIndex());
			if (row >= length / 2 && row < length) return KeyConfigMenuController.DeviceSlot.CONTROLLER_2;
		}
		return deviceTab;
	}

	private static boolean updateDeviceDotCell(Image dot, Cell<Image> cell, boolean show, boolean addGapAfter) {
		final boolean changed = dot.isVisible() != show;
		dot.setVisible(show);
		if (show) {
			cell.size(5f).spaceRight(addGapAfter ? 2f : 0f);
		} else {
			cell.size(0f).spaceRight(0f);
		}
		return changed;
	}

	private void updateKeyTileVisual(
			KeyConfigMenuController kc,
			KeyTileRef ref,
			KeyConfigMenuController.KeyItem item,
			KeyConfigMenuController.CaptureConflict conflict,
			boolean hasCtrl2,
			boolean livePressed) {
		final int rowIdx = ref.rowIndex();
		final boolean hasKb = kc.isDeviceBoundOnRow(rowIdx, KeyConfigMenuController.DeviceSlot.KEYBOARD);
		final boolean hasC1 = kc.isDeviceBoundOnRow(rowIdx, KeyConfigMenuController.DeviceSlot.CONTROLLER_1);
		final boolean hasC2 = hasCtrl2 && kc.isDeviceBoundOnRow(rowIdx, KeyConfigMenuController.DeviceSlot.CONTROLLER_2);
		final boolean hasMidi = kc.isDeviceBoundOnRow(rowIdx, KeyConfigMenuController.DeviceSlot.MIDI);
		final boolean anyDot = hasKb || hasC1 || hasC2 || hasMidi;
		boolean dotsChanged = false;
		dotsChanged |= updateDeviceDotCell(ref.dotKb(), ref.dotKbCell(), hasKb, hasC1 || hasC2 || hasMidi);
		dotsChanged |= updateDeviceDotCell(ref.dotC1(), ref.dotC1Cell(), hasC1, hasC2 || hasMidi);
		dotsChanged |= updateDeviceDotCell(ref.dotC2(), ref.dotC2Cell(), hasC2, hasMidi);
		dotsChanged |= updateDeviceDotCell(ref.dotMidi(), ref.dotMidiCell(), hasMidi, false);
		if (ref.kind() == KeyTileKind.HEADER_PILL) {
			ref.dotRowCell().padLeft(anyDot ? 5f : 0f);
		}
		if (dotsChanged) {
			ref.dotRow().invalidateHierarchy();
		}

		final boolean isConflictTarget = conflict != null && conflict.targetRow() == rowIdx;
		final boolean isConflictOwner = conflict != null && conflict.conflictingRow() == rowIdx;
		final boolean waiting = item.waiting();
		final boolean selected = item.selected();
		final Label bindLbl = ref.bindLbl();

		if (isConflictTarget) {
			ref.root().setBackground(theme.kcConflictTile);
			ref.titleLbl().setText(ref.shortTitle());
			ref.titleLbl().setStyle(theme.error);
			if (bindLbl != null) {
				bindLbl.setText(MenuI18n.t("kc.ui.tileConflict"));
				bindLbl.setStyle(theme.error);
			}
			return;
		}
		if (isConflictOwner) {
			ref.root().setBackground(theme.kcOccupiedTile);
			ref.titleLbl().setText(ref.shortTitle());
			ref.titleLbl().setStyle(theme.hint);
			if (bindLbl != null) {
				bindLbl.setText(MenuI18n.t("kc.ui.tileOccupied"));
				bindLbl.setStyle(theme.hint);
			}
			return;
		}
		if (waiting) {
			ref.root().setBackground(theme.banner);
			ref.titleLbl().setStyle(theme.hint);
			if (bindLbl != null) {
				ref.titleLbl().setText(ref.shortTitle());
				bindLbl.setText("...");
				bindLbl.setStyle(theme.hint);
			} else {
				ref.titleLbl().setText("...");
			}
			return;
		}
		ref.titleLbl().setText(ref.shortTitle());
		final String summary = kc.getSlotBindingText(rowIdx, bindingDevice(kc, rowIdx), kc.getActiveBindingColumn());
		if (ref.isUtility()) {
			ref.root().setBackground(livePressed ? theme.kcPressedUtilityPad : (selected ? theme.selected : theme.subCardBg));
			ref.titleLbl().setStyle((livePressed || selected) ? theme.accent : theme.secondary);
			if (bindLbl != null) {
				bindLbl.setText(summary);
				bindLbl.setStyle((livePressed || selected) ? theme.accent : (isBindingAssigned(summary) ? theme.secondary : theme.faint));
			}
		} else if (ref.isScratch()) {
			ref.root().setBackground(livePressed ? theme.kcPressedScratchPad
					: (selected ? theme.numInputFocused : theme.keyCodeBoxInvalid));
			ref.titleLbl().setStyle(livePressed ? theme.accent : theme.error);
			if (bindLbl != null) {
				bindLbl.setText(summary);
				bindLbl.setStyle((livePressed || selected) ? theme.accent : (isBindingAssigned(summary) ? theme.secondary : theme.faint));
			}
		} else if (ref.isBlack()) {
			ref.root().setBackground(livePressed ? theme.kcPressedBlackPad
					: (selected ? theme.keyBlackLockedPad : theme.keyBlackPad));
			ref.titleLbl().setStyle(ref.blackSmallStyle());
			if (bindLbl != null) {
				bindLbl.setText(summary);
				bindLbl.setStyle(ref.blackSmallStyle());
			}
		} else {
			ref.root().setBackground(livePressed ? theme.kcPressedWhitePad
					: (selected ? theme.keyWhiteLockedPad : theme.keyWhitePad));
			ref.titleLbl().setStyle(ref.whiteSmallStyle());
			if (bindLbl != null) {
				bindLbl.setText(summary);
				bindLbl.setStyle(ref.whiteSmallStyle());
			}
		}
	}

	private void buildKeyConfigShortcutsTab(
			Table content, KeyConfigMenuController kc, float contentW, boolean compact) {
		final float btnH = compact ? 24f : 26f;
		if (compact) {
			final Table tabCard = new Table();
			tabCard.setBackground(theme.transparentDrawable);
			tabCard.pad(6f, 8f, 6f, 8f);
			tabCard.add(buildCompactKeyConfigTabBar(kc)).growX().height(30f);
			content.add(tabCard).growX().minWidth(0f).row();
		}

		final Table scCard = new Table();
		scCard.setBackground(theme.transparentDrawable);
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
			final Table scopePill = theme.solidBadge(initial.scopeText(), theme.secondary, theme.tagNeutral);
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

	private static boolean isBindingAssigned(String text) {
		return text != null && !text.isBlank() && !"-".equals(text.trim()) && !"---".equals(text.trim())
				&& !"NONE".equalsIgnoreCase(text.trim()) && !"DISABLED".equalsIgnoreCase(text.trim());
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
		addCardHeader(card, null, title, rightAccessory);
	}

	private void addCardHeader(Table card, Symbol icon, String title, Actor rightAccessory) {
		final Table head = new Table();
		head.left();
		if (icon != null) {
			head.add(theme.icon(icon, theme.cAccent)).size(14f).spaceRight(6f);
		}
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

	static String modeLabel(Mode mode) {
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
		final TextButton button = button("", theme.link, action, true);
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
		if (blurBuffer != null) blurBuffer.dispose();
		if (blurShader != null) blurShader.dispose();
		if (frostShader != null) frostShader.dispose();
		if (frost != null) frost.dispose();
		if (ringShader != null) ringShader.dispose();
		stage.dispose();
		if (darkTheme != null) {
			darkTheme.dispose();
		}
	}
}
