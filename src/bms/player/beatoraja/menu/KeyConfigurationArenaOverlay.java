package bms.player.beatoraja.menu;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Button;
import com.badlogic.gdx.scenes.scene2d.ui.Cell;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.ui.Value;
import com.badlogic.gdx.scenes.scene2d.ui.Widget;
import com.badlogic.gdx.scenes.scene2d.ui.WidgetGroup;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.viewport.ScreenViewport;

import bms.player.beatoraja.Config;
import bms.player.beatoraja.MainController;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.config.KeyConfiguration;
import bms.player.beatoraja.menu.KeyConfigurationArenaTheme.Variant;

/**
 * Native LibGDX Scene2D Dual-Theme Minimalist Key 6 Arena UI + Interruptible Arcade Motion Engine.
 *
 * <p>Implements both Swiss minimalist themes with strictly zero cyan/blue accents:
 * <ul>
 *   <li>{@link Variant#DARK_MONOCHROME} (Theme A): dark architectural monochrome surfaces with
 *       right-hand device &amp; action inspector rail.</li>
 *   <li>{@link Variant#LIGHT_PAPER_INK} (Theme C): warm paper-white surfaces with carbon ink,
 *       narrow right action column, and full-width bottom horizontal device strip.</li>
 * </ul>
 *
 * <p>Never claims {@code stage.setKeyboardFocus(...)} so {@link KeyConfiguration}'s raw input
 * processor retains complete ownership of capture, shortcuts, and arcade key navigation.
 */
public final class KeyConfigurationArenaOverlay implements Disposable {

	// Motion durations (T925 Interruptible Arcade Motion Engine)
	private static final float MAX_DT = 1f / 30f;
	private static final float PAGE_ENTRY_DUR = 0.150f;
	private static final float FOCUS_GLIDE_DUR = 0.090f;
	private static final float KEY_PRESS_DUR = 0.045f;
	private static final float KEY_RELEASE_DUR = 0.100f;
	private static final float RESULT_FEEDBACK_DUR = 0.180f;
	private static final float CONTENT_SWITCH_DUR = 0.150f;
	private static final float WAIT_PULSE_PERIOD = 1.600f;
	private static final float WAIT_DOT_PERIOD = 1.000f;

	private static final float WAITING_DIM_ALPHA_DARK = 0.42f;
	private static final float WAITING_DIM_ALPHA_LIGHT = 0.56f;
	private static final float INACTIVE_HALF_ALPHA_DARK = 0.36f;
	private static final float INACTIVE_HALF_ALPHA_LIGHT = 0.40f;
	private static final float INACTIVE_HALF_ALPHA_WAITING = 0.20f;
	private static final float KEY_DEPRESS_PX = 2.0f;
	private static final float CONFLICT_SHAKE_PX = 3.0f;
	private static final float PAGE_ENTRY_SLIDE_PX = 6.0f;
	private static final float CONTENT_SWITCH_SLIDE_PX = 10.0f;

	private static final int[] ALL_SLOTS = {
			KeyConfiguration.SLOT_KEYBOARD,
			KeyConfiguration.SLOT_CONTROLLER1,
			KeyConfiguration.SLOT_CONTROLLER2,
			KeyConfiguration.SLOT_MIDI
	};

	private static final boolean[] PIANO_IS_BLACK = {
			false, true, false, true, false,
			false, true, false, true, false, true, false
	};

	private record StructuralKey(
			int modeSlot,
			boolean editingRightSide,
			boolean editingShortcuts,
			boolean listView,
			Variant themeVariant,
			boolean hasCtrl2,
			int worldW,
			int worldH,
			MenuI18n.UiLanguage language,
			int shortcutCount) {
	}

	private final KeyConfiguration owner;
	private final MainController main;
	private final Stage stage;
	private final Table rootTable;
	private final FocusFrameOverlay focusOverlay;

	private KeyConfigurationArenaTheme darkTheme;
	private KeyConfigurationArenaTheme lightTheme;
	private KeyConfigurationArenaTheme theme;
	private Variant themeVariant;
	private float bakedRasterScale = 1f;
	private int lastViewportW;
	private int lastViewportH;
	private int lastBackBufferW;
	private int lastBackBufferH;
	private boolean listView;
	private boolean reducedMotion;
	private boolean disposed;

	private StructuralKey lastKey;
	private int lastModeSlot = -1;
	private int lastModeIdx = -1;
	private boolean lastEditingRightSide;
	private boolean lastListView;
	private boolean lastEditingShortcuts;
	private Variant lastThemeVariant;

	// Motion state (zero per-frame allocations)
	private float pageEntryElapsed;
	private boolean pageEntryActive = true;
	private float contentSwitchElapsed = CONTENT_SWITCH_DUR;
	private float contentSwitchDir;
	private float waitingPhase;
	private long lastOutcomeSeq = -1L;
	private float assignFlashTimer;
	private float conflictShakeTimer;
	private float currentShakeOffsetX;
	private int lastCursorRow = -1;

	// Gliding Focus Frame state (deck view)
	private final Vector2 tmpVec = new Vector2();
	private final Vector2 clipVec = new Vector2();
	private boolean focusRectInitialized;
	private float focusStartX, focusStartY, focusStartW, focusStartH;
	private float focusCurX, focusCurY, focusCurW, focusCurH;
	private float focusTargetX, focusTargetY, focusTargetW, focusTargetH;
	private float focusGlideElapsed = FOCUS_GLIDE_DUR;

	// Live references rebuilt only on StructuralKey change, updated in-place every frame
	private SlidingContentTable workspaceContentTable;
	private float currentContentSlideX;
	private final List<KeycapCell> keycapCells = new ArrayList<>(64);
	private final List<KeycapCell> inactiveKeycapCells = new ArrayList<>(16);
	private Table inactiveHalfWrapper;
	private final List<TurntableWidget> turntables = new ArrayList<>(2);
	private final List<ListRowWidgets> listRows = new ArrayList<>(64);
	private final List<ShortcutRowWidgets> shortcutRows = new ArrayList<>(32);
	private final SlotCard[] slotCards = new SlotCard[4];
	private final List<Button> disableOnWaitButtons = new ArrayList<>(24);

	// Top bar dynamic widgets
	private Label topTitleLabel;
	private Label topModeLabel;
	private TextButton btnModePrev;
	private TextButton btnModeNext;
	private TextButton btnSideToggle;
	private Image statusDotImage;
	private Label statusPillLabel;
	private Table statusPillBox;
	private TextButton btnViewToggle;
	private TextButton btnThemeToggle;
	private TextButton btnShortcuts;
	private TextButton btnSaveBack;

	// Workspace header & meta widgets
	private Label deckHeaderTitle;
	private Label deckFocusLabel;
	private Label deckMetaLabel;
	private ScrollPane deck48ScrollPane;
	private ScrollPane listScrollPane;
	private ScrollPane shortcutScrollPane;

	// Inspector / Theme C strip dynamic widgets
	private Label heroEyebrowLabel;
	private Label heroKeyLabel;
	private Table heroBadgeBox;
	private Label heroBadgeLabel;
	private Table inlineBannerBox;
	private Label inlineBannerLabel;
	private Cell<Table> inlineBannerCell;
	private boolean inlineBannerShown;
	private float inlineBannerPadTop;
	private Table conflictStripBox;
	private Label conflictStripLabel;
	private Cell<Table> conflictStripCell;
	private boolean conflictStripShown;
	private boolean tightLayout;
	private TextButton btnAssign;
	private TextButton btnDelete;
	private TextButton btnCancel;
	private Label ctrl1NameLabel;
	private Label ctrl2NameLabel;
	private TextButton btnNextDev1;
	private TextButton btnPressDev1;
	private TextButton btnNextDev2;
	private TextButton btnPressDev2;
	private TextButton btnSelectInput;
	private TextButton btnRestoreKb;
	private TextButton btnRestoreCtrl;
	private TextButton btnRestoreMidi;
	private TextButton btnRestoreShortcuts;

	// Shortcut editor action widgets
	private Label scStatusLabel;
	private Label scPositionLabel;
	private TextButton btnScAssign;
	private TextButton btnScDisable;
	private TextButton btnScDefault;
	private TextButton btnScResetAll;
	private TextButton btnScCancel;
	private TextButton btnScBack;

	// Footer
	private Label footerLegendLabel;

	public KeyConfigurationArenaOverlay(KeyConfiguration owner, MainController main) {
		this.owner = Objects.requireNonNull(owner, "owner");
		this.main = Objects.requireNonNull(main, "main");
		MenuI18n.syncActive(resolveUiLanguage());

		final PlayerConfig pc = getPlayerConfig();
		this.themeVariant = (pc != null && pc.isLightMenuTheme())
				? Variant.LIGHT_PAPER_INK
				: Variant.DARK_MONOCHROME;
		this.lastThemeVariant = this.themeVariant;

		this.stage = new Stage(new ScreenViewport());
		final int initW = Gdx.graphics != null && Gdx.graphics.getWidth() > 0 ? Gdx.graphics.getWidth() : 1280;
		final int initH = Gdx.graphics != null && Gdx.graphics.getHeight() > 0 ? Gdx.graphics.getHeight() : 720;
		final int initBbW = Gdx.graphics != null && Gdx.graphics.getBackBufferWidth() > 0 ? Gdx.graphics.getBackBufferWidth() : initW;
		final int initBbH = Gdx.graphics != null && Gdx.graphics.getBackBufferHeight() > 0 ? Gdx.graphics.getBackBufferHeight() : initH;
		this.bakedRasterScale = computeRasterScale(initW, initH, initBbW, initBbH);
		this.lastBackBufferW = initBbW;
		this.lastBackBufferH = initBbH;

		buildThemes(this.bakedRasterScale);
		applyActiveTheme();

		this.rootTable = new Table();
		this.rootTable.setFillParent(true);
		this.stage.addActor(this.rootTable);

		this.focusOverlay = new FocusFrameOverlay();
		this.focusOverlay.setFillParent(true);
		this.focusOverlay.setTouchable(Touchable.disabled);
		this.stage.addActor(this.focusOverlay);

		this.lastOutcomeSeq = owner.getOutcomeSequence();
		syncViewport(initW, initH, initBbW, initBbH, false);
		syncFromState();
	}

	public Stage stage() {
		return stage;
	}

	public Variant getThemeVariant() {
		return themeVariant;
	}

	public void setThemeVariant(Variant variant) {
		if (variant == null || this.themeVariant == variant) {
			return;
		}
		this.themeVariant = variant;
		applyActiveTheme();
		triggerContentSwitch(variant == Variant.LIGHT_PAPER_INK ? 1f : -1f);
		if (!disposed) {
			syncFromState();
		}
	}

	public boolean isListView() {
		return listView;
	}

	public void setListView(boolean listView) {
		if (this.listView == listView) {
			return;
		}
		this.listView = listView;
		triggerContentSwitch(listView ? 1f : -1f);
		if (!disposed) {
			syncFromState();
		}
	}

	public boolean isReducedMotion() {
		return reducedMotion;
	}

	public void setReducedMotion(boolean reducedMotion) {
		this.reducedMotion = reducedMotion;
		if (reducedMotion) {
			pageEntryActive = false;
			pageEntryElapsed = PAGE_ENTRY_DUR;
			rootTable.getColor().a = 1f;
			rootTable.setY(0f);
			contentSwitchElapsed = CONTENT_SWITCH_DUR;
			contentSwitchDir = 0f;
			currentContentSlideX = 0f;
			if (workspaceContentTable != null) {
				workspaceContentTable.getColor().a = 1f;
			}
			focusGlideElapsed = FOCUS_GLIDE_DUR;
			if (focusRectInitialized) {
				focusCurX = focusTargetX;
				focusCurY = focusTargetY;
				focusCurW = focusTargetW;
				focusCurH = focusTargetH;
			}
			waitingPhase = 0f;
			if (statusDotImage != null) {
				statusDotImage.getColor().a = 1f;
			}
			assignFlashTimer = 0f;
			conflictShakeTimer = 0f;
			currentShakeOffsetX = 0f;
		}
	}

	public void resize(int width, int height) {
		if (disposed || width <= 0 || height <= 0) {
			return;
		}
		final int bbW = Gdx.graphics != null && Gdx.graphics.getBackBufferWidth() > 0 ? Gdx.graphics.getBackBufferWidth() : width;
		final int bbH = Gdx.graphics != null && Gdx.graphics.getBackBufferHeight() > 0 ? Gdx.graphics.getBackBufferHeight() : height;
		if (width == lastViewportW && height == lastViewportH && bbW == lastBackBufferW && bbH == lastBackBufferH) {
			return;
		}
		syncViewport(width, height, bbW, bbH, true);
		focusRectInitialized = false;
		syncFromState();
	}

	public void syncFromState() {
		if (disposed) {
			return;
		}
		// Never steal keyboard focus from KeyConfiguration's raw input handler.
		if (stage.getKeyboardFocus() != null) {
			stage.setKeyboardFocus(null);
		}

		if (Gdx.graphics != null) {
			final int gw = Gdx.graphics.getWidth();
			final int gh = Gdx.graphics.getHeight();
			final int bbW = Gdx.graphics.getBackBufferWidth();
			final int bbH = Gdx.graphics.getBackBufferHeight();
			if (gw > 0 && gh > 0 && (gw != lastViewportW || gh != lastViewportH || bbW != lastBackBufferW || bbH != lastBackBufferH)) {
				syncViewport(gw, gh, bbW > 0 ? bbW : gw, bbH > 0 ? bbH : gh, true);
			}
		}

		final MenuI18n.UiLanguage lang = resolveUiLanguage();
		MenuI18n.syncActive(lang);

		final float rawDt = Gdx.graphics != null ? Gdx.graphics.getDeltaTime() : (1f / 60f);
		final float dt = Math.min(MAX_DT, Math.max(0f, Float.isFinite(rawDt) ? rawDt : (1f / 60f)));

		final ScreenViewport vp = (ScreenViewport) stage.getViewport();
		final int worldW = Math.max(320, Math.round(vp.getWorldWidth()));
		final int worldH = Math.max(240, Math.round(vp.getWorldHeight()));

		final int modeSlot = owner.getModeSlot();
		final int modeIdx = owner.getModeIndex();
		final boolean editingRight = owner.isEditingRightSide();
		final boolean editingShortcuts = owner.isEditingShortcuts();
		final boolean hasCtrl2 = owner.hasController2();
		final int shortcutCount = owner.getShortcutCount();

		final StructuralKey nextKey = new StructuralKey(
				modeSlot, editingRight, editingShortcuts, listView, themeVariant,
				hasCtrl2, worldW, worldH, lang, shortcutCount);

		if (!nextKey.equals(lastKey)) {
			final boolean crossCabinetFlip = lastKey != null
					&& !editingShortcuts && !lastEditingShortcuts
					&& !listView && !lastListView
					&& themeVariant == lastThemeVariant
					&& modeIdx == lastModeIdx
					&& (modeIdx == 0 || modeIdx == 1)
					&& editingRight != lastEditingRightSide;
			if (!crossCabinetFlip) {
				detectTransitionDirection(modeSlot, editingRight, editingShortcuts);
			}
			lastKey = nextKey;
			lastModeSlot = modeSlot;
			lastModeIdx = modeIdx;
			lastEditingRightSide = editingRight;
			lastEditingShortcuts = editingShortcuts;
			lastListView = listView;
			lastThemeVariant = themeVariant;
			rebuildLayout(worldW, worldH, editingShortcuts, hasCtrl2);
			rootTable.validate();
			// On 5K/7K cross-cabinet flip, preserve focusRectInitialized so the 90ms gliding focus
			// frame smoothly glides across the cabinet from the old half to the newly active half!
			if (!crossCabinetFlip) {
				focusRectInitialized = false;
			}
			lastCursorRow = -1;
		}

		syncInPlace(dt);
		advanceMotion(dt);
	}

	/** Package-private deterministic motion step hook for tests. */
	void stepMotionForTest(float dt) {
		if (disposed) {
			return;
		}
		final float clamped = Math.min(MAX_DT, Math.max(0f, dt));
		syncInPlace(clamped);
		advanceMotion(clamped);
	}

	@Override
	public void dispose() {
		if (disposed) {
			return;
		}
		disposed = true;
		stage.dispose();
		disposeThemes();
	}

	// =========================================================================
	// Theme & Viewport Management
	// =========================================================================

	private void buildThemes(float rasterScale) {
		final Config cfg = main.getConfig();
		final String fontPath = cfg != null ? cfg.getSystemfontpath() : null;
		darkTheme = KeyConfigurationArenaTheme.create(fontPath, Variant.DARK_MONOCHROME, rasterScale);
		lightTheme = KeyConfigurationArenaTheme.withSharedResources(darkTheme, Variant.LIGHT_PAPER_INK);
	}

	private void disposeThemes() {
		if (lightTheme != null) {
			lightTheme.dispose();
			lightTheme = null;
		}
		if (darkTheme != null) {
			darkTheme.dispose();
			darkTheme = null;
		}
		theme = null;
	}

	private void applyActiveTheme() {
		theme = (themeVariant == Variant.LIGHT_PAPER_INK) ? lightTheme : darkTheme;
	}

	private void syncViewport(int width, int height, int bbW, int bbH, boolean allowRebake) {
		lastViewportW = width;
		lastViewportH = height;
		lastBackBufferW = bbW;
		lastBackBufferH = bbH;

		final float stageScale = displayScale(width, height);
		final float targetRaster = computeRasterScale(width, height, bbW, bbH);
		if (allowRebake && Math.abs(targetRaster - bakedRasterScale) >= 0.20f) {
			bakedRasterScale = targetRaster;
			disposeThemes();
			buildThemes(bakedRasterScale);
			applyActiveTheme();
			lastKey = null;
		}
		final ScreenViewport vp = (ScreenViewport) stage.getViewport();
		vp.setUnitsPerPixel(1f / stageScale);
		vp.update(width, height, true);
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

	private PlayerConfig getPlayerConfig() {
		if (main.getPlayerResource() != null && main.getPlayerResource().getPlayerConfig() != null) {
			return main.getPlayerResource().getPlayerConfig();
		}
		return main.getPlayerConfig();
	}

	private MenuI18n.UiLanguage resolveUiLanguage() {
		final PlayerConfig pc = getPlayerConfig();
		final String pref = pc != null ? pc.getMenuLanguage() : "AUTO";
		return MenuI18n.resolve(pref, Locale.getDefault());
	}

	// =========================================================================
	// Structural Tree Construction (Rebuilt ONLY on StructuralKey changes)
	// =========================================================================

	private void rebuildLayout(int worldW, int worldH, boolean editingShortcuts, boolean hasCtrl2) {
		rootTable.clearChildren();
		keycapCells.clear();
		inactiveKeycapCells.clear();
		inactiveHalfWrapper = null;
		turntables.clear();
		listRows.clear();
		shortcutRows.clear();
		disableOnWaitButtons.clear();
		for (int i = 0; i < slotCards.length; i++) {
			slotCards[i] = null;
		}
		workspaceContentTable = null;
		deck48ScrollPane = null;
		listScrollPane = null;
		shortcutScrollPane = null;
		conflictStripBox = null;
		conflictStripLabel = null;
		conflictStripCell = null;
		conflictStripShown = false;
		inlineBannerBox = null;
		inlineBannerLabel = null;
		inlineBannerCell = null;
		inlineBannerShown = false;
		ctrl2NameLabel = null;
		btnNextDev2 = null;
		btnPressDev2 = null;

		final boolean compact = worldW < 920 || worldH < 580;
		final boolean tight = worldW < 760 || worldH < 520;
		this.tightLayout = tight;
		final boolean isThemeC = (themeVariant == Variant.LIGHT_PAPER_INK);

		rootTable.setBackground(theme.bgBase);
		rootTable.top().left();

		// 1. Top Navigation & Status Bar
		final float topH = tight ? 38f : (compact ? 44f : 52f);
		final Table topBar = buildTopBar(editingShortcuts, compact, tight);
		rootTable.add(topBar).growX().height(topH).row();
		rootTable.add(hairline()).growX().height(1f).row();

		// 2. Main Body
		if (editingShortcuts) {
			final Table scBody = buildShortcutEditorBody(compact, tight);
			rootTable.add(scBody).grow().row();
		} else if (isThemeC) {
			buildThemeCBody(worldW, worldH, hasCtrl2, compact, tight);
		} else {
			buildThemeABody(worldW, worldH, hasCtrl2, compact, tight);
		}

		// 3. Bottom Legend Footer
		rootTable.add(hairline()).growX().height(1f).row();
		final float footerH = tight ? 24f : 32f;
		final Table footer = buildFooter(compact, tight);
		rootTable.add(footer).growX().height(footerH).row();
	}

	private Table buildTopBar(boolean editingShortcuts, boolean compact, boolean tight) {
		final Table bar = new Table();
		bar.setBackground(theme.bgPanel);
		final float padH = tight ? 6f : (compact ? 12f : 18f);
		final float gap = tight ? 4f : (compact ? 6f : 10f);
		bar.pad(0f, padH, 0f, padH);
		bar.align(Align.left | Align.center);

		// Brand mark square + Title
		final Image brandMark = new Image(theme.tagInverted);
		final float markSz = tight ? 12f : 16f;
		bar.add(brandMark).size(markSz).padRight(tight ? 4f : 8f);

		topTitleLabel = new Label(
				MenuI18n.t(editingShortcuts ? "kc6.shortcutTitle" : "kc6.title"),
				tight ? theme.smallBoldLbl : theme.bodyBoldLbl);
		topTitleLabel.setEllipsis(true);
		if (tight) {
			bar.add(topTitleLabel).minWidth(0f).maxWidth(74f).padRight(gap);
		} else {
			bar.add(topTitleLabel).minWidth(0f).padRight(gap);
		}

		// Vertical hairline divider
		bar.add(hairline()).width(1f).height(tight ? 18f : 24f).padRight(gap);

		if (!editingShortcuts) {
			// Mode switcher: < MODE >
			btnModePrev = makeSmallButton("<", "KC6_MODE_PREV",
					tight ? theme.btnTightSecondary : theme.btnSmallSecondary, () -> {
				if (isBusy()) return;
				owner.changeMode(-1);
			});
			disableOnWaitButtons.add(btnModePrev);

			topModeLabel = new Label(formatTopModeName(tight), tight ? theme.tightMicroBoldLbl : theme.smallBoldLbl);
			topModeLabel.setName("KC6_MODE_LABEL");
			topModeLabel.setAlignment(Align.center);
			topModeLabel.setEllipsis(true);

			btnModeNext = makeSmallButton(">", "KC6_MODE_NEXT",
					tight ? theme.btnTightSecondary : theme.btnSmallSecondary, () -> {
				if (isBusy()) return;
				owner.changeMode(1);
			});
			disableOnWaitButtons.add(btnModeNext);

			final Table modeBox = new Table();
			modeBox.setBackground(theme.cardSlotIdle);
			final float btnW = tight ? 20f : 26f;
			final float btnH = tight ? 24f : 28f;
			modeBox.add(btnModePrev).size(btnW, btnH);
			modeBox.add(topModeLabel).width(tight ? 60f : (compact ? 104f : 132f)).height(btnH).pad(0f, 3f, 0f, 3f);
			modeBox.add(btnModeNext).size(btnW, btnH);
			bar.add(modeBox).padRight(gap);

			// Conditional 1P / 2P side toggle (always visible on 5K, 7K, 24K)
			if (owner.canTogglePlaySide()) {
				btnSideToggle = makeSmallButton(
						owner.isEditingRightSide() ? "2P" : "1P",
						"KC6_SIDE_TOGGLE",
						tight ? theme.btnTightInverted : theme.btnSmallInverted,
						() -> {
							if (isBusy()) return;
							owner.togglePlaySide();
						});
				disableOnWaitButtons.add(btnSideToggle);
				bar.add(btnSideToggle).height(btnH).width(tight ? 28f : 40f).padRight(gap);
			} else {
				btnSideToggle = null;
			}
		} else {
			btnModePrev = null;
			btnModeNext = null;
			topModeLabel = null;
			btnSideToggle = null;
		}

		// Live Status Pill (prefWidth=0 so it absorbs remaining space without ever pushing right controls past 640px)
		statusPillBox = new Table();
		statusPillBox.setBackground(theme.tagSubtle);
		statusPillBox.pad(tight ? 2f : 4f, tight ? 5f : 10f, tight ? 2f : 4f, tight ? 5f : 10f);
		statusDotImage = new Image(theme.circle);
		statusDotImage.setColor(theme.cInk);
		final float dotSz = tight ? 6f : 8f;
		statusPillBox.add(statusDotImage).size(dotSz).padRight(tight ? 4f : 7f);
		statusPillLabel = new Label("", tight ? theme.tightMicroBoldLbl : theme.smallLbl);
		statusPillLabel.setEllipsis(true);
		statusPillBox.add(statusPillLabel).minWidth(0f).prefWidth(0f).growX();
		bar.add(statusPillBox).minWidth(0f).prefWidth(0f).growX().maxWidth(compact ? 260f : 380f).padRight(gap);

		// Spacer only on roomy widths (on tight 640px, statusPillBox already fills available space cleanly)
		if (!tight) {
			bar.add().expandX().minWidth(0f);
		}

		// Right-side Swiss tool buttons
		final float toolH = tight ? 24f : 28f;
		final float toolPadH = tight ? 4f : 10f;

		if (!editingShortcuts) {
			btnViewToggle = makeToolButton(
					MenuI18n.t(listView ? "kc6.viewDeck" : "kc6.viewList"),
					"KC6_VIEW_TOGGLE",
					tight ? theme.btnTightSecondary : theme.btnSecondary,
					toolPadH,
					() -> {
						if (isBusy()) return;
						setListView(!listView);
					});
			disableOnWaitButtons.add(btnViewToggle);
			if (tight) {
				bar.add(btnViewToggle).height(toolH).minWidth(0f).maxWidth(62f).padRight(gap);
			} else {
				bar.add(btnViewToggle).height(toolH).padRight(gap);
			}
		} else {
			btnViewToggle = null;
		}

		btnThemeToggle = makeToolButton(
				MenuI18n.t(themeVariant == Variant.DARK_MONOCHROME ? "kc6.themeLight" : "kc6.themeDark"),
				"KC6_THEME_TOGGLE",
				tight ? theme.btnTightSecondary : theme.btnSecondary,
				toolPadH,
				() -> {
					if (isBusy()) return;
					setThemeVariant(themeVariant == Variant.DARK_MONOCHROME
							? Variant.LIGHT_PAPER_INK
							: Variant.DARK_MONOCHROME);
				});
		disableOnWaitButtons.add(btnThemeToggle);
		if (tight) {
			bar.add(btnThemeToggle).height(toolH).minWidth(0f).maxWidth(58f).padRight(gap);
		} else {
			bar.add(btnThemeToggle).height(toolH).padRight(gap);
		}

		if (!editingShortcuts) {
			btnShortcuts = makeToolButton(
					MenuI18n.t("kc6.shortcuts"),
					"KC6_SHORTCUTS",
					tight ? theme.btnTightSecondary : theme.btnSecondary,
					toolPadH,
					() -> {
						if (isBusy()) return;
						owner.openShortcuts();
					});
			disableOnWaitButtons.add(btnShortcuts);
			if (tight) {
				bar.add(btnShortcuts).height(toolH).minWidth(0f).maxWidth(68f).padRight(gap);
			} else {
				bar.add(btnShortcuts).height(toolH).padRight(gap);
			}

			btnSaveBack = makeToolButton(
					MenuI18n.t("kc6.saveBack"),
					"KC6_SAVE_BACK",
					tight ? theme.btnTightInverted : theme.btnPrimary,
					toolPadH,
					() -> {
						if (isBusy()) return;
						owner.back();
					});
			disableOnWaitButtons.add(btnSaveBack);
			if (tight) {
				bar.add(btnSaveBack).height(toolH).minWidth(0f).maxWidth(74f);
			} else {
				bar.add(btnSaveBack).height(toolH);
			}
		} else {
			btnShortcuts = null;
			btnSaveBack = makeToolButton(
					MenuI18n.t("kc6.backToKeys"),
					"KC6_SC_BACK",
					tight ? theme.btnTightInverted : theme.btnPrimary,
					toolPadH,
					() -> {
						if (owner.isCapturingShortcut()) {
							owner.cancelShortcutCapture();
						} else {
							owner.closeShortcuts();
						}
					});
			btnScBack = btnSaveBack;
			disableOnWaitButtons.add(btnSaveBack);
			if (tight) {
				bar.add(btnSaveBack).height(toolH).minWidth(0f).maxWidth(86f);
			} else {
				bar.add(btnSaveBack).height(toolH);
			}
		}

		return bar;
	}

	// =========================================================================
	// Theme A (DARK_MONOCHROME) Body: Left Workspace + Right 420px Inspector Rail
	// =========================================================================

	private void buildThemeABody(int worldW, int worldH, boolean hasCtrl2, boolean compact, boolean tight) {
		final Table body = new Table();
		body.top().left();

		// Left workspace
		final Table leftWorkspace = buildWorkspacePanel(compact, tight, false);
		body.add(leftWorkspace).grow().minWidth(0f).minHeight(0f);

		// Vertical hairline divider
		body.add(hairline()).width(1f).growY();

		// Right inspector rail (scrollable vertically if height is tight so nothing clips at 640x480)
		final float railW = tight ? 224f : (worldW < 1100 ? 310f : (worldW < 1380 ? 375f : 420f));
		final Table inspectorContent = buildThemeAInspector(worldH, hasCtrl2, compact, tight);
		final ScrollPane railScroll = new ScrollPane(inspectorContent, theme.scrollStyle);
		railScroll.setFadeScrollBars(false);
		railScroll.setScrollingDisabled(true, false);
		railScroll.setForceScroll(false, false);
		railScroll.setOverscroll(false, false);

		final Table railWrap = new Table();
		railWrap.setBackground(theme.bgPanel);
		railWrap.add(railScroll).grow().minWidth(0f).minHeight(0f);
		body.add(railWrap).width(railW).minWidth(railW).maxWidth(railW).growY().minHeight(0f);

		rootTable.add(body).grow().minHeight(0f).row();
	}

	private Table buildThemeAInspector(int worldH, boolean hasCtrl2, boolean compact, boolean tight) {
		final Table rail = new Table();
		rail.top().left();
		rail.defaults().minWidth(0f).prefWidth(0f);
		final boolean denseRail = tight || (hasCtrl2 && worldH <= 800);
		final float pad = tight ? 4f : (denseRail ? 10f : (compact ? 12f : 16f));
		final float gap = tight ? 2f : (denseRail ? 6f : (compact ? 8f : 12f));
		final float slotGap = tight ? 2f : (denseRail ? 3f : 6f);
		rail.pad(pad);

		// 1. Hero Selected / Capturing Channel Card
		rail.add(buildHeroChannelCard(compact, tight, denseRail)).growX().minWidth(0f).prefWidth(0f).padBottom(gap).row();

		// 2. Device Bindings Section
		final Label devHeader = new Label(MenuI18n.t("kc6.deviceBindings"),
				tight ? theme.dynTightMicroBold : theme.dynMicroBold);
		devHeader.setColor(theme.cSecondary);
		devHeader.setEllipsis(true);
		rail.add(devHeader).left().growX().minWidth(0f).prefWidth(0f).padBottom(tight ? 1f : (denseRail ? 3f : 6f)).row();

		for (int slot : ALL_SLOTS) {
			if (slot == KeyConfiguration.SLOT_CONTROLLER2 && !hasCtrl2) {
				continue;
			}
			final SlotCard card = new SlotCard(slot, false, denseRail, compact, tight);
			slotCards[slot] = card;
			if (tight) {
				rail.add(card).growX().minWidth(0f).prefWidth(0f).height(21f).padBottom(slotGap).row();
			} else {
				rail.add(card).growX().minWidth(0f).prefWidth(0f).padBottom(slotGap).row();
			}
		}

		// 3. Key Actions
		rail.add(hairline()).growX().minWidth(0f).prefWidth(0f).height(1f).padBottom(gap).row();
		final Label actHeader = new Label(MenuI18n.t("kc6.keyActions"),
				tight ? theme.dynTightMicroBold : theme.dynMicroBold);
		actHeader.setColor(theme.cSecondary);
		actHeader.setEllipsis(true);
		rail.add(actHeader).left().growX().minWidth(0f).prefWidth(0f).padBottom(tight ? 1f : (denseRail ? 3f : 6f)).row();

		final Table actionRow = new Table();
		actionRow.defaults().minWidth(0f).prefWidth(0f);
		final float actH = tight ? 19f : (denseRail ? 26f : 32f);
		btnAssign = makeToolButton(MenuI18n.t("kc6.action.assign"), "KC6_ASSIGN",
				tight ? theme.btnTightInverted : theme.btnPrimary, tight ? 3f : 6f, () -> {
			if (isBusy()) return;
			owner.setKeyAssignMode(owner.getCursor());
		});
		disableOnWaitButtons.add(btnAssign);

		btnDelete = makeToolButton(MenuI18n.t("kc6.action.delete"), "KC6_DELETE",
				tight ? theme.btnTightSecondary : theme.btnSecondary, tight ? 3f : 6f, () -> {
			if (isBusy()) return;
			owner.deleteAssign();
		});
		disableOnWaitButtons.add(btnDelete);

		btnCancel = makeToolButton(MenuI18n.t("kc6.action.cancel"), "KC6_CANCEL",
				tight ? theme.btnTightGhost : theme.btnGhost, tight ? 3f : 6f, () -> {
			owner.cancel();
		});

		actionRow.add(btnAssign).growX().uniformX().minWidth(0f).prefWidth(0f).height(actH).padRight(tight ? 3f : 5f);
		actionRow.add(btnDelete).growX().uniformX().minWidth(0f).prefWidth(0f).height(actH).padRight(tight ? 3f : 5f);
		actionRow.add(btnCancel).growX().uniformX().minWidth(0f).prefWidth(0f).height(actH);
		rail.add(actionRow).growX().minWidth(0f).prefWidth(0f).padBottom(gap).row();

		// 4. Controller Tools + Music Select Input
		rail.add(hairline()).growX().minWidth(0f).prefWidth(0f).height(1f).padBottom(gap).row();
		rail.add(buildControllerToolsSection(hasCtrl2, denseRail, compact, tight)).growX().minWidth(0f).prefWidth(0f).padBottom(gap).row();

		// 5. Restore Defaults (2x2 grid in BOTH Theme A and Theme C, clamped mathematically <= railW in EN/ZH/JA)
		rail.add(hairline()).growX().minWidth(0f).prefWidth(0f).height(1f).padBottom(gap).row();
		rail.add(buildRestoreDefaultsSection(denseRail, compact, tight)).growX().minWidth(0f).prefWidth(0f).row();

		return rail;
	}

	// =========================================================================
	// Theme C (LIGHT_PAPER_INK) Body: Upper Split + Full-Width Bottom Device Strip
	// =========================================================================

	private void buildThemeCBody(int worldW, int worldH, boolean hasCtrl2, boolean compact, boolean tight) {
		// Upper row: Left Hardware Deck / List + Right Narrow Action Rail
		final Table upperRow = new Table();
		upperRow.top().left();

		final Table leftWorkspace = buildWorkspacePanel(compact, tight, true);
		upperRow.add(leftWorkspace).grow().minWidth(0f).minHeight(0f);

		upperRow.add(hairline()).width(1f).growY();

		final float narrowW = tight ? 176f : (worldW < 1100 ? 216f : 252f);
		final Table rightActionRail = buildThemeCRightRail(hasCtrl2, compact, tight);
		final ScrollPane railScroll = new ScrollPane(rightActionRail, theme.scrollStyle);
		railScroll.setFadeScrollBars(false);
		railScroll.setScrollingDisabled(true, false);
		railScroll.setForceScroll(false, false);
		railScroll.setOverscroll(false, false);

		final Table railWrap = new Table();
		railWrap.setBackground(theme.bgPanel);
		railWrap.add(railScroll).grow().minWidth(0f).minHeight(0f);
		upperRow.add(railWrap).width(narrowW).minWidth(narrowW).maxWidth(narrowW).growY().minHeight(0f);

		rootTable.add(upperRow).grow().minHeight(0f).row();

		// Conditional Full-Width Conflict Banner (collapses Scene2D Cell to 0px height when idle)
		conflictStripBox = new Table();
		conflictStripBox.setBackground(theme.cardConflict);
		conflictStripBox.pad(tight ? 3f : 5f, tight ? 10f : 18f, tight ? 3f : 5f, tight ? 10f : 18f);
		conflictStripLabel = new Label("", tight ? theme.conflictMicroBold : theme.conflictSmallBold);
		conflictStripLabel.setEllipsis(true);
		conflictStripBox.add(conflictStripLabel).left().growX().minWidth(0f);
		conflictStripBox.setVisible(false);
		conflictStripShown = false;
		conflictStripCell = rootTable.add(conflictStripBox).growX().height(0f).padTop(0f).padBottom(0f);
		rootTable.row();

		// Hairline divider above bottom horizontal device strip
		rootTable.add(hairline()).growX().height(1f).row();

		// Full-Width Bottom Horizontal Device Strip (3 cols in 1P, 4 cols in 2P/DP with Ctrl 2)
		final Table bottomStrip = new Table();
		bottomStrip.setBackground(theme.bgPanel);
		final float stripPadH = tight ? 8f : (compact ? 12f : 18f);
		final float stripPadV = tight ? 5f : 8f;
		bottomStrip.pad(stripPadV, stripPadH, stripPadV, stripPadH);

		final Label stripTitle = new Label(MenuI18n.t("kc6.currentBindings"), theme.dynMicroBold);
		stripTitle.setColor(theme.cSecondary);
		bottomStrip.add(stripTitle).left().colspan(hasCtrl2 ? 4 : 3).padBottom(tight ? 3f : 5f).row();

		final float cardGap = tight ? 5f : 10f;
		boolean firstCard = true;
		for (int slot : ALL_SLOTS) {
			if (slot == KeyConfiguration.SLOT_CONTROLLER2 && !hasCtrl2) {
				continue;
			}
			final SlotCard card = new SlotCard(slot, true, false, compact, tight);
			slotCards[slot] = card;
			final float padL = firstCard ? 0f : cardGap;
			firstCard = false;
			bottomStrip.add(card).growX().uniformX().height(tight ? 44f : (compact ? 52f : 58f)).padLeft(padL);
		}
		bottomStrip.row();

		rootTable.add(bottomStrip).growX().row();
	}

	private Table buildThemeCRightRail(boolean hasCtrl2, boolean compact, boolean tight) {
		final Table rail = new Table();
		rail.top().left();
		rail.defaults().minWidth(0f).prefWidth(0f);
		final boolean denseRail = hasCtrl2 && tight;
		final float pad = tight ? 5f : (compact ? 10f : 14f);
		final float gap = tight ? 3f : (compact ? 8f : 10f);
		rail.pad(pad);

		// 1. Selected / Capturing Hero Card
		rail.add(buildHeroChannelCard(compact, tight, denseRail)).growX().minWidth(0f).prefWidth(0f).padBottom(gap).row();

		// 2. Key Actions
		final Label actHeader = new Label(MenuI18n.t("kc6.keyActions"),
				tight ? theme.dynTightMicroBold : theme.dynMicroBold);
		actHeader.setColor(theme.cSecondary);
		actHeader.setEllipsis(true);
		rail.add(actHeader).left().growX().minWidth(0f).prefWidth(0f).padBottom(tight ? 2f : 5f).row();

		final float actH = tight ? 20f : 28f;
		btnAssign = makeToolButton(MenuI18n.t("kc6.action.assign"), "KC6_ASSIGN",
				tight ? theme.btnTightInverted : theme.btnPrimary, tight ? 3f : 6f, () -> {
			if (isBusy()) return;
			owner.setKeyAssignMode(owner.getCursor());
		});
		disableOnWaitButtons.add(btnAssign);
		rail.add(btnAssign).growX().minWidth(0f).prefWidth(0f).height(actH).padBottom(tight ? 3f : 4f).row();

		final Table subActRow = new Table();
		subActRow.defaults().minWidth(0f).prefWidth(0f);
		btnDelete = makeToolButton(MenuI18n.t("kc6.action.delete"), "KC6_DELETE",
				tight ? theme.btnTightSecondary : theme.btnSecondary, tight ? 3f : 4f, () -> {
			if (isBusy()) return;
			owner.deleteAssign();
		});
		disableOnWaitButtons.add(btnDelete);

		btnCancel = makeToolButton(MenuI18n.t("kc6.action.cancel"), "KC6_CANCEL",
				tight ? theme.btnTightGhost : theme.btnGhost, tight ? 3f : 4f, () -> {
			owner.cancel();
		});
		subActRow.add(btnDelete).growX().uniformX().minWidth(0f).prefWidth(0f).height(actH).padRight(tight ? 3f : 4f);
		subActRow.add(btnCancel).growX().uniformX().minWidth(0f).prefWidth(0f).height(actH);
		rail.add(subActRow).growX().minWidth(0f).prefWidth(0f).padBottom(gap).row();

		// 3. Controller Tools + Music Select Input
		rail.add(hairline()).growX().minWidth(0f).prefWidth(0f).height(1f).padBottom(gap).row();
		rail.add(buildControllerToolsSection(hasCtrl2, denseRail, compact, tight)).growX().minWidth(0f).prefWidth(0f).padBottom(gap).row();

		// 4. Restore Defaults (2x2 grid clamped mathematically <= narrowW in EN/ZH/JA)
		rail.add(hairline()).growX().minWidth(0f).prefWidth(0f).height(1f).padBottom(gap).row();
		rail.add(buildRestoreDefaultsSection(denseRail, compact, tight)).growX().minWidth(0f).prefWidth(0f).row();

		return rail;
	}

	// =========================================================================
	// Shared Inspector Sub-Sections
	// =========================================================================

	private Table buildHeroChannelCard(boolean compact, boolean tight, boolean dense) {
		final Table card = new Table();
		card.setBackground(theme.cardSlotIdle);
		card.defaults().minWidth(0f).prefWidth(0f);
		final float padV = tight ? 3f : (dense ? 5f : (compact ? 8f : 12f));
		final float padH = tight ? 5f : (dense ? 10f : (compact ? 8f : 12f));
		card.pad(padV, padH, padV, padH);
		card.top().left();

		final Table topRow = new Table();
		heroEyebrowLabel = new Label(tight ? "KEY" : MenuI18n.t("kc6.selectedChannel"), theme.dynMicroBold);
		heroEyebrowLabel.setColor(theme.cSecondary);
		heroEyebrowLabel.setEllipsis(true);
		topRow.add(heroEyebrowLabel).left().growX().minWidth(0f).prefWidth(0f).padRight(4f);

		heroBadgeBox = new Table();
		heroBadgeBox.setBackground(theme.tagInverted);
		heroBadgeBox.pad(tight ? 1f : 2f, tight ? 4f : 6f, tight ? 1f : 2f, tight ? 4f : 6f);
		heroBadgeLabel = new Label(MenuI18n.t("kc6.badge.ready"), theme.invertedMicroBold);
		heroBadgeBox.add(heroBadgeLabel);
		topRow.add(heroBadgeBox).right();
		card.add(topRow).growX().minWidth(0f).prefWidth(0f).padBottom(tight ? 1f : (dense ? 2f : 4f)).row();

		heroKeyLabel = new Label(owner.getTargetName(), tight ? theme.smallBoldLbl : (dense ? theme.bodyBoldLbl : theme.heroKey));
		heroKeyLabel.setEllipsis(true);
		card.add(heroKeyLabel).left().growX().minWidth(0f).prefWidth(0f).row();

		// Inline waiting/conflict banner (collapses Scene2D Cell to 0px height when idle)
		inlineBannerBox = new Table();
		inlineBannerBox.setBackground(theme.cardConflict);
		inlineBannerBox.pad(tight || dense ? 2f : 5f, tight ? 5f : 8f, tight || dense ? 2f : 5f, tight ? 5f : 8f);
		inlineBannerLabel = new Label("", tight || dense ? theme.conflictMicroBold : theme.conflictSmallBold);
		inlineBannerLabel.setEllipsis(true);
		inlineBannerBox.add(inlineBannerLabel).left().growX().minWidth(0f).prefWidth(0f);
		inlineBannerBox.setVisible(false);
		inlineBannerShown = false;
		inlineBannerPadTop = tight ? 2f : (dense ? 3f : 6f);
		inlineBannerCell = card.add(inlineBannerBox).growX().minWidth(0f).prefWidth(0f).height(0f).padTop(0f).padBottom(0f);
		card.row();

		return card;
	}

	private Table buildControllerToolsSection(boolean hasCtrl2, boolean dense, boolean compact, boolean tight) {
		final Table sec = new Table();
		sec.top().left();
		sec.defaults().minWidth(0f).prefWidth(0f);
		final float btnH = tight ? 18f : (dense ? 22f : 26f);
		final float rowGap = tight ? 2f : (dense ? 3f : 5f);

		final Label header = new Label(MenuI18n.t("kc6.controllerTools"),
				tight ? theme.dynTightMicroBold : theme.dynMicroBold);
		header.setColor(theme.cSecondary);
		header.setEllipsis(true);
		sec.add(header).left().growX().minWidth(0f).prefWidth(0f).padBottom(tight ? 1f : (dense ? 2f : 5f)).row();

		// Controller 1
		ctrl1NameLabel = new Label("", tight ? theme.dynTightMicroBold : theme.dynMicro);
		ctrl1NameLabel.setColor(theme.cSecondary);
		ctrl1NameLabel.setEllipsis(true);
		sec.add(ctrl1NameLabel).left().growX().minWidth(0f).prefWidth(0f).padBottom(tight ? 1f : 2f).row();

		final Table c1Row = new Table();
		c1Row.defaults().minWidth(0f).prefWidth(0f);
		final TextButton.TextButtonStyle ctrlBtnStyle = tight ? theme.btnTightSecondary : theme.btnSmallSecondary;
		btnNextDev1 = makeToolButton(MenuI18n.t("kc6.nextDevice"), "KC6_NEXT_DEV_1", ctrlBtnStyle, tight ? 2f : 4f, () -> {
			if (isBusy()) return;
			owner.cycleController(0);
		});
		disableOnWaitButtons.add(btnNextDev1);
		btnPressDev1 = makeToolButton(MenuI18n.t("kc6.pressSelect"), "KC6_PRESS_DEV_1", ctrlBtnStyle, tight ? 2f : 4f, () -> {
			if (isBusy()) return;
			owner.selectControllerByPress(0);
		});
		disableOnWaitButtons.add(btnPressDev1);
		c1Row.add(btnNextDev1).growX().uniformX().minWidth(0f).prefWidth(0f).height(btnH).padRight(tight ? 3f : 4f);
		c1Row.add(btnPressDev1).growX().uniformX().minWidth(0f).prefWidth(0f).height(btnH);
		sec.add(c1Row).growX().minWidth(0f).prefWidth(0f).padBottom(rowGap).row();

		// Controller 2 (strictly conditional on owner.hasController2())
		if (hasCtrl2) {
			ctrl2NameLabel = new Label("", tight ? theme.dynTightMicroBold : theme.dynMicro);
			ctrl2NameLabel.setColor(theme.cSecondary);
			ctrl2NameLabel.setEllipsis(true);
			sec.add(ctrl2NameLabel).left().growX().minWidth(0f).prefWidth(0f).padBottom(tight ? 1f : 2f).row();

			final Table c2Row = new Table();
			c2Row.defaults().minWidth(0f).prefWidth(0f);
			btnNextDev2 = makeToolButton(MenuI18n.t("kc6.nextDevice"), "KC6_NEXT_DEV_2", ctrlBtnStyle, tight ? 2f : 4f, () -> {
				if (isBusy()) return;
				owner.cycleController(1);
			});
			disableOnWaitButtons.add(btnNextDev2);
			btnPressDev2 = makeToolButton(MenuI18n.t("kc6.pressSelect"), "KC6_PRESS_DEV_2", ctrlBtnStyle, tight ? 2f : 4f, () -> {
				if (isBusy()) return;
				owner.selectControllerByPress(1);
			});
			disableOnWaitButtons.add(btnPressDev2);
			c2Row.add(btnNextDev2).growX().uniformX().minWidth(0f).prefWidth(0f).height(btnH).padRight(tight ? 3f : 4f);
			c2Row.add(btnPressDev2).growX().uniformX().minWidth(0f).prefWidth(0f).height(btnH);
			sec.add(c2Row).growX().minWidth(0f).prefWidth(0f).padBottom(rowGap).row();
		}

		// Music Select Input
		btnSelectInput = makeToolButton(
				MenuI18n.t("kc6.selectInput") + ": " + formatMusicSelectInputName(owner.getMusicSelectInputName()),
				"KC6_SELECT_INPUT",
				ctrlBtnStyle,
				tight ? 3f : 6f,
				() -> {
					if (isBusy()) return;
					owner.changeMusicSelectInput(1);
				});
		disableOnWaitButtons.add(btnSelectInput);
		sec.add(btnSelectInput).growX().minWidth(0f).prefWidth(0f).height(btnH).row();

		return sec;
	}

	private Table buildRestoreDefaultsSection(boolean dense, boolean compact, boolean tight) {
		final Table sec = new Table();
		sec.top().left();
		sec.defaults().minWidth(0f).prefWidth(0f);
		final float btnH = tight ? 18f : (dense ? 22f : 26f);

		final Label header = new Label(MenuI18n.t("kc6.restoreDefaults"),
				tight ? theme.dynTightMicroBold : theme.dynMicroBold);
		header.setColor(theme.cSecondary);
		header.setEllipsis(true);
		sec.add(header).left().growX().minWidth(0f).prefWidth(0f).padBottom(tight ? 1f : (dense ? 2f : 5f)).row();

		final Table grid = new Table();
		grid.defaults().minWidth(0f).prefWidth(0f);
		final TextButton.TextButtonStyle restoreStyle = tight ? theme.btnTightGhost : theme.btnSmallGhost;
		btnRestoreKb = makeToolButton(MenuI18n.t("kc6.restore.kb"), "KC6_RESTORE_KB", restoreStyle, tight ? 2f : 4f, () -> {
			if (isBusy()) return;
			owner.restoreDefault(KeyConfiguration.SLOT_KEYBOARD);
		});
		btnRestoreCtrl = makeToolButton(MenuI18n.t("kc6.restore.ctrl"), "KC6_RESTORE_CTRL", restoreStyle, tight ? 2f : 4f, () -> {
			if (isBusy()) return;
			owner.restoreDefault(KeyConfiguration.SLOT_CONTROLLER1);
		});
		btnRestoreMidi = makeToolButton(MenuI18n.t("kc6.restore.midi"), "KC6_RESTORE_MIDI", restoreStyle, tight ? 2f : 4f, () -> {
			if (isBusy()) return;
			owner.restoreDefault(KeyConfiguration.SLOT_MIDI);
		});
		btnRestoreShortcuts = makeToolButton(MenuI18n.t("kc6.restore.shortcuts"), "KC6_RESTORE_SHORTCUTS", restoreStyle, tight ? 2f : 4f, () -> {
			if (isBusy()) return;
			owner.openShortcuts();
		});
		disableOnWaitButtons.add(btnRestoreKb);
		disableOnWaitButtons.add(btnRestoreCtrl);
		disableOnWaitButtons.add(btnRestoreMidi);
		disableOnWaitButtons.add(btnRestoreShortcuts);

		// Always 2x2 grid clamped with minWidth(0f).prefWidth(0f) so EN/ZH/JA never overflow 176px or 224px rail
		final float padR = tight ? 2f : 4f;
		final float padB = tight ? 2f : (dense ? 3f : 4f);
		grid.add(btnRestoreKb).growX().uniformX().minWidth(0f).prefWidth(0f).height(btnH).padRight(padR).padBottom(padB);
		grid.add(btnRestoreCtrl).growX().uniformX().minWidth(0f).prefWidth(0f).height(btnH).padBottom(padB).row();
		grid.add(btnRestoreMidi).growX().uniformX().minWidth(0f).prefWidth(0f).height(btnH).padRight(padR);
		grid.add(btnRestoreShortcuts).growX().uniformX().minWidth(0f).prefWidth(0f).height(btnH);

		sec.add(grid).growX().minWidth(0f).prefWidth(0f).row();
		return sec;
	}

	// =========================================================================
	// Left Workspace: Header + Hardware Deck (All 7 Modes) OR List View + Meta
	// =========================================================================

	private Table buildWorkspacePanel(boolean compact, boolean tight, boolean isThemeC) {
		final Table workspace = new Table();
		workspace.top().left();
		final float padH = tight ? 8f : (compact ? 14f : 22f);
		final float padV = tight ? 6f : (compact ? 10f : 16f);
		workspace.pad(padV, padH, padV, padH);

		// Header row: Deck Title (left) + FOCUS / CAPTURING badge (right)
		final Table hdr = new Table();
		deckHeaderTitle = new Label(
				listView
						? MenuI18n.t("kc6.list.target") + " \u00B7 " + formatArenaModeName()
						: MenuI18n.tf("kc6.deckTitle", formatArenaModeName()),
				tight ? theme.dynMicroBold : theme.dynSmallBold);
		deckHeaderTitle.setName("KC6_DECK_TITLE");
		deckHeaderTitle.setColor(theme.cSecondary);
		deckHeaderTitle.setEllipsis(true);
		hdr.add(deckHeaderTitle).left().growX().minWidth(0f).padRight(8f);

		deckFocusLabel = new Label(MenuI18n.tf("kc6.focusLabel", owner.getTargetName()),
				tight ? theme.microBoldLbl : theme.smallBoldLbl);
		deckFocusLabel.setAlignment(Align.right);
		deckFocusLabel.setEllipsis(true);
		hdr.add(deckFocusLabel).right();
		workspace.add(hdr).growX().padBottom(tight ? 5f : 10f).row();

		// Animated content container (slides cleanly on mode/side/view/theme change)
		workspaceContentTable = new SlidingContentTable();
		workspaceContentTable.top().left();
		if (listView) {
			buildListViewContent(workspaceContentTable, compact, tight);
		} else {
			buildHardwareDeckContent(workspaceContentTable, compact, tight);
		}
		workspace.add(workspaceContentTable).grow().minWidth(0f).minHeight(0f).row();

		// Bottom profile metadata strip (upgraded to crisp 12px square bold at >=760px, 10px square bold at 640x480)
		deckMetaLabel = new Label("", tight ? theme.dynTightMicroBold : theme.dynSmallBold);
		deckMetaLabel.setName("KC6_DECK_META");
		deckMetaLabel.setColor(theme.cMuted);
		deckMetaLabel.setEllipsis(true);
		workspace.add(deckMetaLabel).left().growX().minWidth(0f).padTop(tight ? 4f : 8f).row();

		return workspace;
	}

	private void buildHardwareDeckContent(Table container, boolean compact, boolean tight) {
		final int modeIdx = owner.getModeIndex();
		final int keyCount = owner.getKeyCount();
		final boolean rightSide = owner.isEditingRightSide();

		// Top-level System Keys Row for 9K / 10K / DP / 24K / 48K (5K & SP render per-side rows inside KC6_HALF_1P/2P)
		if (modeIdx != 0 && modeIdx != 1 && keyCount >= 3) {
			final Table sysBar = new Table();
			sysBar.left();
			final Label sysLbl = new Label(MenuI18n.t("kc6.systemKeys"), theme.dynMicroBold);
			sysLbl.setColor(theme.cMuted);
			sysBar.add(sysLbl).left().padRight(tight ? 6f : 12f);

			final float sysH = tight ? 28f : (compact ? 32f : 38f);
			final int sysStart = keyCount - 3;
			for (int r = sysStart; r < keyCount; r++) {
				final KeycapCell cell = createKeycapCell(r, KeycapKind.SYSTEM, compact, tight);
				sysBar.add(cell).growX().uniformX().maxWidth(tight ? 110f : 152f).height(sysH)
						.padRight(r < keyCount - 1 ? (tight ? 4f : 8f) : 0f);
			}
			sysBar.add().expandX();
			container.add(sysBar).growX().padBottom(tight ? 6f : 12f).row();
		}

		// Architectural deck frame
		final Table deckFrame = new Table();
		deckFrame.setBackground(theme.cardPanel);
		final float framePad = tight ? 6f : (compact ? 10f : 16f);
		deckFrame.pad(framePad);

		switch (modeIdx) {
			case 0 -> { // 5K Dual-Side Cabinet (1P left + 2P right; active half bright, inactive half dimmed)
				buildDualCabinetSingleSide(deckFrame, container, 5, 5, 6, keyCount, rightSide, compact, tight);
			}
			case 1 -> { // SP/7K Dual-Side Cabinet (1P left + 2P right; active half bright, inactive half dimmed)
				buildDualCabinetSingleSide(deckFrame, container, 7, 7, 8, keyCount, rightSide, compact, tight);
			}
			case 2 -> { // 9K Pop'n (0..8 staggered 4-over-5)
				final PopnDeckGroup deck = new PopnDeckGroup(compact, tight);
				deckFrame.add(deck).grow().minHeight(0f);
				container.add(deckFrame).grow().minHeight(0f).row();
			}
			case 3 -> { // 10K DP (1P 0..4 + 5,6 SCR; 2P 7..11 + 12,13 SCR)
				final Table dpRow = new Table();
				dpRow.add(new IidxSingleDeckGroup(5, 0, 5, 6, false, 0, true, tight, true, false, false))
						.grow().minHeight(0f).padRight(tight ? 4f : 10f);
				dpRow.add(hairline()).width(1f).growY().padRight(tight ? 4f : 10f);
				dpRow.add(new IidxSingleDeckGroup(5, 7, 12, 13, true, 1, true, tight, true, false, true))
						.grow().minHeight(0f);
				deckFrame.add(dpRow).grow().minHeight(0f);
				container.add(deckFrame).grow().minHeight(0f).row();
			}
			case 4 -> { // 14K DP (1P 0..6 + 7,8 SCR; 2P 9..15 + 16,17 SCR)
				final Table dpRow = new Table();
				dpRow.add(new IidxSingleDeckGroup(7, 0, 7, 8, false, 0, true, tight, true, false, false))
						.grow().minHeight(0f).padRight(tight ? 4f : 10f);
				dpRow.add(hairline()).width(1f).growY().padRight(tight ? 4f : 10f);
				dpRow.add(new IidxSingleDeckGroup(7, 9, 16, 17, true, 1, true, tight, true, false, true))
						.grow().minHeight(0f);
				deckFrame.add(dpRow).grow().minHeight(0f);
				container.add(deckFrame).grow().minHeight(0f).row();
			}
			case 5 -> { // 24K (0..23 keys + 24 WHEEL-UP, 25 WHEEL-DOWN)
				final Keyboard24DeckGroup deck = new Keyboard24DeckGroup(0, 24, 25, rightSide, compact, tight);
				deckFrame.add(deck).grow().minHeight(0f);
				container.add(deckFrame).grow().minHeight(0f).row();
			}
			case 6 -> { // 48K (1P 0..23 + 24,25 wheel; 2P 26..49 + 50,51 wheel)
				final Table stack48 = new Table();
				stack48.top().left();
				final Label lbl1p = new Label("1P · 24K", theme.dynMicroBold);
				lbl1p.setColor(theme.cSecondary);
				stack48.add(lbl1p).left().padBottom(3f).row();
				stack48.add(new Keyboard24DeckGroup(0, 24, 25, false, true, tight))
						.growX().height(tight ? 120f : (compact ? 148f : 185f)).padBottom(tight ? 6f : 10f).row();

				stack48.add(hairline()).growX().height(1f).padBottom(tight ? 5f : 8f).row();

				final Label lbl2p = new Label("2P · 24K", theme.dynMicroBold);
				lbl2p.setColor(theme.cSecondary);
				stack48.add(lbl2p).left().padBottom(3f).row();
				stack48.add(new Keyboard24DeckGroup(26, 50, 51, true, true, tight))
						.growX().height(tight ? 120f : (compact ? 148f : 185f)).row();

				final ScrollPane sp48 = new ScrollPane(stack48, theme.scrollStyle);
				sp48.setFadeScrollBars(false);
				sp48.setScrollingDisabled(true, false);
				sp48.setOverscroll(false, false);
				deck48ScrollPane = sp48;
				deckFrame.add(sp48).grow().minHeight(0f);
				container.add(deckFrame).grow().minHeight(0f).row();
			}
			default -> {
				// Graceful fallback to List View if an unexpected mode index appears
				buildListViewContent(container, compact, tight);
			}
		}
	}

	private void buildDualCabinetSingleSide(
			Table deckFrame, Table container, int keysPerSide, int fScrRow, int rScrRow,
			int keyCount, boolean editingRight, boolean compact, boolean tight) {
		final Table dpRow = new Table();

		final Table half1p = new Table();
		half1p.setName("KC6_HALF_1P");
		half1p.setTouchable(Touchable.enabled);
		final boolean active1p = !editingRight;
		if (keyCount >= 3) {
			half1p.add(buildDualSideSystemRow(keyCount, active1p, false, compact, tight))
					.growX().minWidth(0f).padBottom(tight ? 4f : 8f).row();
		}
		half1p.add(new IidxSingleDeckGroup(keysPerSide, 0, fScrRow, rScrRow, false, 0, true, tight,
				active1p, true, false)).grow().minWidth(0f).minHeight(0f);
		if (!active1p) {
			inactiveHalfWrapper = half1p;
			half1p.addListener(new ClickListener() {
				@Override
				public void clicked(InputEvent event, float x, float y) {
					if (isBusy()) return;
					owner.setEditingRightSide(false);
				}
			});
		}

		final Table half2p = new Table();
		half2p.setName("KC6_HALF_2P");
		half2p.setTouchable(Touchable.enabled);
		final boolean active2p = editingRight;
		if (keyCount >= 3) {
			half2p.add(buildDualSideSystemRow(keyCount, active2p, true, compact, tight))
					.growX().minWidth(0f).padBottom(tight ? 4f : 8f).row();
		}
		half2p.add(new IidxSingleDeckGroup(keysPerSide, 0, fScrRow, rScrRow, true, 1, true, tight,
				active2p, true, true)).grow().minWidth(0f).minHeight(0f);
		if (!active2p) {
			inactiveHalfWrapper = half2p;
			half2p.addListener(new ClickListener() {
				@Override
				public void clicked(InputEvent event, float x, float y) {
					if (isBusy()) return;
					owner.setEditingRightSide(true);
				}
			});
		}

		dpRow.add(half1p).grow().uniformX().minWidth(0f).minHeight(0f).padRight(tight ? 4f : 10f);
		dpRow.add(hairline()).width(1f).growY().padRight(tight ? 4f : 10f);
		dpRow.add(half2p).grow().uniformX().minWidth(0f).minHeight(0f);
		deckFrame.add(dpRow).grow().minHeight(0f);
		container.add(deckFrame).grow().minHeight(0f).row();
	}

	private Table buildDualSideSystemRow(int keyCount, boolean activeHalf, boolean halfRightSide,
			boolean compact, boolean tight) {
		final Table row = new Table();
		row.align(Align.left | Align.center);
		final float sysH = tight ? 28f : (compact ? 34f : 38f);
		final float badgeW = tight ? 20f : 26f;
		final String sideText = halfRightSide ? "2P" : "1P";

		if (activeHalf) {
			final Table badge = new Table();
			badge.setBackground(theme.tagInverted);
			final Label lbl = new Label(sideText, theme.invertedMicroBold);
			lbl.setAlignment(Align.center);
			badge.add(lbl).center();
			row.add(badge).width(badgeW).height(tight ? 18f : 22f).padRight(tight ? 3f : 6f);
		} else {
			final Label lbl = new Label(sideText, tight ? theme.dynTightMicroBold : theme.dynMicroBold);
			lbl.setColor(theme.cMuted);
			lbl.setAlignment(Align.center);
			row.add(lbl).width(badgeW).height(tight ? 18f : 22f).padRight(tight ? 3f : 6f);
		}

		final int sysStart = keyCount - 3;
		final float capGap = tight ? 3f : 6f;
		for (int r = sysStart; r < keyCount; r++) {
			final KeycapCell cell = activeHalf
					? createKeycapCell(r, KeycapKind.SYSTEM, true, tight)
					: createInactiveKeycapCell(r, KeycapKind.SYSTEM, true, tight, halfRightSide);
			row.add(cell).growX().uniformX().minWidth(0f).height(sysH)
					.padRight(r < keyCount - 1 ? capGap : 0f);
		}
		return row;
	}

	private void buildListViewContent(Table container, boolean compact, boolean tight) {
		final boolean hasCtrl2 = owner.hasController2();
		final Table outer = new Table();
		outer.setBackground(theme.cardPanel);
		outer.top().left();

		// Column header row
		final Table header = new Table();
		header.setBackground(theme.bgElevated);
		header.pad(tight ? 4f : 6f, tight ? 6f : 10f, tight ? 4f : 6f, tight ? 6f : 10f);
		final float targetColW = tight ? 72f : (compact ? 94f : 118f);
		header.add(mutedMicro(MenuI18n.t("kc6.list.target"))).width(targetColW).left();
		header.add(mutedMicro(MenuI18n.t("kc6.slot.keyboard"))).growX().uniformX().left().padLeft(6f);
		header.add(mutedMicro(MenuI18n.t("kc6.slot.ctrl1"))).growX().uniformX().left().padLeft(6f);
		if (hasCtrl2) {
			header.add(mutedMicro(MenuI18n.t("kc6.slot.ctrl2"))).growX().uniformX().left().padLeft(6f);
		}
		header.add(mutedMicro(MenuI18n.t("kc6.slot.midi"))).growX().uniformX().left().padLeft(6f);
		outer.add(header).growX().row();
		outer.add(hairline()).growX().height(1f).row();

		// Rows
		final Table rowsTable = new Table();
		rowsTable.top().left();
		final int keyCount = owner.getKeyCount();
		final float rowH = tight ? 24f : (compact ? 28f : 32f);
		for (int r = 0; r < keyCount; r++) {
			final int rowIdx = r;
			final Table rowTable = new Table();
			rowTable.setName("KC6_KEY_" + rowIdx);
			rowTable.setTouchable(Touchable.enabled);
			rowTable.pad(2f, tight ? 6f : 10f, 2f, tight ? 6f : 10f);

			final Label keyLbl = new Label(safe(owner.getKeyLabel(rowIdx)),
					tight ? theme.dynMicroBold : theme.dynSmallBold);
			keyLbl.setColor(theme.cInk);
			keyLbl.setEllipsis(true);
			rowTable.add(keyLbl).width(targetColW).left();

			final Label[] slotLabels = new Label[4];
			for (int slot : ALL_SLOTS) {
				if (slot == KeyConfiguration.SLOT_CONTROLLER2 && !hasCtrl2) {
					continue;
				}
				final int slotId = slot;
				final Label valLbl = new Label("", tight ? theme.dynMicro : theme.dynSmall);
				valLbl.setColor(theme.cInk);
				valLbl.setEllipsis(true);
				valLbl.setTouchable(Touchable.enabled);
				valLbl.addListener(new ClickListener() {
					@Override
					public void clicked(InputEvent event, float x, float y) {
						if (isBusy()) return;
						owner.selectKey(rowIdx);
						if (getTapCount() >= 2) {
							owner.startKeyAssign(rowIdx, slotId);
						}
					}
				});
				slotLabels[slot] = valLbl;
				rowTable.add(valLbl).growX().uniformX().minWidth(0f).left().padLeft(6f);
			}

			rowTable.addListener(new ClickListener() {
				@Override
				public void clicked(InputEvent event, float x, float y) {
					if (isBusy()) return;
					owner.selectKey(rowIdx);
					if (getTapCount() >= 2) {
						owner.setKeyAssignMode(rowIdx);
					}
				}
			});

			listRows.add(new ListRowWidgets(rowIdx, rowTable, keyLbl, slotLabels));
			rowsTable.add(rowTable).growX().height(rowH).row();
			if (r < keyCount - 1) {
				rowsTable.add(hairline()).growX().height(1f).row();
			}
		}

		listScrollPane = new ScrollPane(rowsTable, theme.scrollStyle);
		listScrollPane.setFadeScrollBars(false);
		listScrollPane.setScrollingDisabled(true, false);
		listScrollPane.setOverscroll(false, false);
		outer.add(listScrollPane).grow().minHeight(0f).row();

		container.add(outer).grow().minHeight(0f).row();
	}

	// =========================================================================
	// Shortcut Editor View (owner.isEditingShortcuts() == true)
	// =========================================================================

	private Table buildShortcutEditorBody(boolean compact, boolean tight) {
		final Table body = new Table();
		body.top().left();
		final float padH = tight ? 8f : (compact ? 14f : 22f);
		final float padV = tight ? 6f : (compact ? 10f : 16f);
		body.pad(padV, padH, padV, padH);

		// Sub-header: status + position + action buttons
		final Table topStrip = new Table();
		topStrip.setBackground(theme.cardPanel);
		topStrip.pad(tight ? 6f : 10f, tight ? 8f : 14f, tight ? 6f : 10f, tight ? 8f : 14f);

		scStatusLabel = new Label("", tight ? theme.dynMicroBold : theme.dynSmallBold);
		scStatusLabel.setColor(theme.cInk);
		scStatusLabel.setEllipsis(true);
		topStrip.add(scStatusLabel).left().growX().minWidth(0f).padRight(8f);

		scPositionLabel = new Label("", tight ? theme.dynMicro : theme.dynSmall);
		scPositionLabel.setColor(theme.cSecondary);
		topStrip.add(scPositionLabel).right().padRight(tight ? 8f : 14f);

		final float btnH = tight ? 24f : 28f;
		final float gap = tight ? 4f : 6f;

		btnScAssign = makeToolButton(MenuI18n.t("kc6.action.assign"), "KC6_SC_ASSIGN", theme.btnPrimary, 8f, () -> {
			if (owner.isCapturingShortcut()) return;
			owner.startShortcutCapture();
		});
		disableOnWaitButtons.add(btnScAssign);

		btnScDisable = makeToolButton(MenuI18n.t("kc6.shortcut.disable"), "KC6_SC_DISABLE", theme.btnSecondary, 8f, () -> {
			if (owner.isCapturingShortcut()) return;
			owner.disableShortcut();
		});
		disableOnWaitButtons.add(btnScDisable);

		btnScDefault = makeToolButton(MenuI18n.t("kc6.shortcut.default"), "KC6_SC_DEFAULT", theme.btnSecondary, 8f, () -> {
			if (owner.isCapturingShortcut()) return;
			owner.restoreShortcutDefault();
		});
		disableOnWaitButtons.add(btnScDefault);

		btnScResetAll = makeToolButton(MenuI18n.t("kc6.shortcut.resetAll"), "KC6_SC_RESET_ALL", theme.btnDanger, 8f, () -> {
			if (owner.isCapturingShortcut()) return;
			owner.resetAllShortcuts();
		});
		disableOnWaitButtons.add(btnScResetAll);

		btnScCancel = makeToolButton(MenuI18n.t("kc6.action.cancel"), "KC6_SC_CANCEL", theme.btnGhost, 8f, () -> {
			owner.cancelShortcutCapture();
		});

		topStrip.add(btnScAssign).height(btnH).padRight(gap);
		topStrip.add(btnScDisable).height(btnH).padRight(gap);
		topStrip.add(btnScDefault).height(btnH).padRight(gap);
		topStrip.add(btnScResetAll).height(btnH).padRight(gap);
		topStrip.add(btnScCancel).height(btnH);

		body.add(topStrip).growX().padBottom(tight ? 6f : 12f).row();

		// Scrollable Shortcut Table
		final SlidingContentTable outer = new SlidingContentTable();
		outer.setBackground(theme.cardPanel);
		outer.top().left();

		final Table colHdr = new Table();
		colHdr.setBackground(theme.bgElevated);
		colHdr.pad(tight ? 4f : 7f, tight ? 8f : 14f, tight ? 4f : 7f, tight ? 8f : 14f);
		colHdr.add(mutedMicro(MenuI18n.t("kc6.shortcut.colAction"))).growX().left();
		colHdr.add(mutedMicro(MenuI18n.t("kc6.shortcut.colBinding"))).width(tight ? 110f : 170f).left().padLeft(10f);
		colHdr.add(mutedMicro(MenuI18n.t("kc6.shortcut.colScope"))).width(tight ? 100f : 160f).left().padLeft(10f);
		outer.add(colHdr).growX().row();
		outer.add(hairline()).growX().height(1f).row();

		final Table rowsTable = new Table();
		rowsTable.top().left();
		final int count = owner.getShortcutCount();
		final float rowH = tight ? 26f : (compact ? 30f : 36f);

		for (int i = 0; i < count; i++) {
			final int idx = i;
			final Table row = new Table();
			row.setName("KC6_SHORTCUT_ROW_" + idx);
			row.setTouchable(Touchable.enabled);
			row.pad(2f, tight ? 8f : 14f, 2f, tight ? 8f : 14f);

			final Label actLbl = new Label(safe(owner.getShortcutLabelAt(idx)),
					tight ? theme.smallLbl : theme.bodyLbl);
			actLbl.setEllipsis(true);
			final Label bindLbl = new Label(safe(owner.getShortcutBindingAt(idx)),
					tight ? theme.smallBoldLbl : theme.bodyBoldLbl);
			bindLbl.setEllipsis(true);
			final Label scopeLbl = new Label(safe(owner.getShortcutScopeAt(idx)),
					tight ? theme.dynMicro : theme.dynSmall);
			scopeLbl.setColor(theme.cSecondary);
			scopeLbl.setEllipsis(true);

			row.add(actLbl).growX().minWidth(0f).left();
			row.add(bindLbl).width(tight ? 110f : 170f).left().padLeft(10f);
			row.add(scopeLbl).width(tight ? 100f : 160f).left().padLeft(10f);

			row.addListener(new ClickListener() {
				@Override
				public void clicked(InputEvent event, float x, float y) {
					if (owner.isCapturingShortcut()) return;
					owner.selectShortcutIndex(idx);
					if (getTapCount() >= 2) {
						owner.startShortcutCapture();
					}
				}
			});

			shortcutRows.add(new ShortcutRowWidgets(idx, row, actLbl, bindLbl, scopeLbl));
			rowsTable.add(row).growX().height(rowH).row();
			if (i < count - 1) {
				rowsTable.add(hairline()).growX().height(1f).row();
			}
		}

		shortcutScrollPane = new ScrollPane(rowsTable, theme.scrollStyle);
		shortcutScrollPane.setFadeScrollBars(false);
		shortcutScrollPane.setScrollingDisabled(true, false);
		shortcutScrollPane.setOverscroll(false, false);
		outer.add(shortcutScrollPane).grow().minHeight(0f).row();

		workspaceContentTable = outer;
		body.add(outer).grow().minHeight(0f).row();
		return body;
	}

	private Table buildFooter(boolean compact, boolean tight) {
		final Table footer = new Table();
		footer.setBackground(theme.bgPanel);
		footer.pad(0f, compact ? 10f : 18f, 0f, compact ? 10f : 18f);
		footerLegendLabel = new Label("", tight ? theme.dynTightMicroBold : theme.dynSmallBold);
		footerLegendLabel.setColor(theme.cMuted);
		footerLegendLabel.setEllipsis(true);
		footer.add(footerLegendLabel).left().growX().minWidth(0f);
		return footer;
	}

	// =========================================================================
	// In-Place Per-Frame State Sync (Zero Structural Rebuilds)
	// =========================================================================

	private void syncInPlace(float dt) {
		final boolean editingShortcuts = owner.isEditingShortcuts();
		final boolean waitingKey = !editingShortcuts && owner.isWaitingInput();
		final boolean selectingDev = !editingShortcuts && owner.isSelectingDevice();
		final boolean capturingShortcut = editingShortcuts && owner.isCapturingShortcut();
		final boolean busy = waitingKey || selectingDev || capturingShortcut;

		// Observe assignment outcome sequence (ASSIGNED flash / CONFLICT shake)
		final long seq = owner.getOutcomeSequence();
		if (seq != lastOutcomeSeq) {
			lastOutcomeSeq = seq;
			final KeyConfiguration.AssignmentOutcome outcome = owner.getLastOutcome();
			if (!reducedMotion) {
				if (outcome == KeyConfiguration.AssignmentOutcome.ASSIGNED) {
					assignFlashTimer = RESULT_FEEDBACK_DUR;
				} else if (outcome == KeyConfiguration.AssignmentOutcome.CONFLICT) {
					conflictShakeTimer = RESULT_FEEDBACK_DUR;
				}
			}
		}

		// Disable all non-cancel interactive controls while waiting/capturing
		for (int i = 0; i < disableOnWaitButtons.size(); i++) {
			disableOnWaitButtons.get(i).setDisabled(busy);
		}

		// Update Top Bar Status Pill
		final String targetName = safe(owner.getTargetName());
		final KeyConfiguration.BindingConflict conflict = (!editingShortcuts)
				? owner.findBindingConflict(owner.getCursor())
				: null;
		final String statusNow = waitingKey ? safe(owner.getStatus()) : "";
		final String outcomeMsg = waitingKey ? safe(owner.getLastOutcomeMessage()) : "";
		final String liveRejectReason = (waitingKey
				&& owner.getLastOutcome() == KeyConfiguration.AssignmentOutcome.CONFLICT
				&& !outcomeMsg.isEmpty()
				&& outcomeMsg.equals(statusNow))
				? outcomeMsg
				: "";
		final String rejectBannerText = liveRejectReason.isEmpty()
				? ""
				: ("! " + MenuI18n.t("kc6.badge.conflict") + " · " + liveRejectReason);

		if (topModeLabel != null) {
			topModeLabel.setText(formatTopModeName(tightLayout));
		}
		if (btnSideToggle != null) {
			btnSideToggle.setText(owner.isEditingRightSide() ? "2P" : "1P");
		}
		if (statusPillLabel != null && statusPillBox != null) {
			if (!rejectBannerText.isEmpty()) {
				statusPillBox.setBackground(theme.cardConflict);
				statusPillLabel.setStyle(tightLayout ? theme.conflictMicroBold : theme.conflictSmallBold);
				statusDotImage.setColor(theme.cConflictBorder);
				statusPillLabel.setText(rejectBannerText + " · Esc");
			} else if (capturingShortcut || selectingDev || waitingKey) {
				statusPillBox.setBackground(theme.tagInverted);
				statusPillLabel.setStyle(tightLayout ? theme.invertedMicroBold : theme.invertedSmallBold);
				statusDotImage.setColor(theme.variant == Variant.LIGHT_PAPER_INK
						? theme.cWaitingDot : theme.cInvertedInk);
				if (capturingShortcut) {
					final String scStatus = safe(owner.getShortcutStatus());
					statusPillLabel.setText(scStatus.isEmpty() ? MenuI18n.t("kc6.status.waiting") : scStatus);
				} else if (selectingDev) {
					statusPillLabel.setText(MenuI18n.tf("kc6.status.deviceSelect", owner.getDeviceSelectionSlot() + 1));
				} else {
					statusPillLabel.setText(MenuI18n.t("kc6.status.waiting"));
				}
			} else if (editingShortcuts) {
				statusPillBox.setBackground(theme.tagSubtle);
				statusPillLabel.setStyle(tightLayout ? theme.microLbl : theme.smallLbl);
				statusDotImage.setColor(theme.cInk);
				final String scPos = safe(owner.getShortcutPosition());
				statusPillLabel.setText(scPos.isEmpty() ? MenuI18n.t("kc6.shortcutTitle") : scPos);
			} else if (conflict != null) {
				statusPillBox.setBackground(theme.cardConflict);
				statusPillLabel.setStyle(tightLayout ? theme.conflictMicroBold : theme.conflictSmallBold);
				statusDotImage.setColor(theme.cConflictBorder);
				statusPillLabel.setText(MenuI18n.tf("kc6.banner.conflict",
						safe(conflict.bindingText), safe(conflict.otherKeyLabel)));
			} else {
				statusPillBox.setBackground(theme.tagSubtle);
				statusPillLabel.setStyle(tightLayout ? theme.microLbl : theme.smallLbl);
				statusDotImage.setColor(theme.cInk);
				statusPillLabel.setText(MenuI18n.tf("kc6.status.selected", targetName));
			}
		}

		// Update Footer Legend (concise 4-action legend at 640x480 tight so bold square sans never ellipsizes)
		if (footerLegendLabel != null) {
			if (editingShortcuts) {
				footerLegendLabel.setText(MenuI18n.t(capturingShortcut ? "kc6.footer.waiting" : "kc6.footer.shortcuts"));
			} else if (busy) {
				footerLegendLabel.setText(MenuI18n.t("kc6.footer.waiting"));
			} else if (tightLayout) {
				footerLegendLabel.setText("Enter " + MenuI18n.t("kc6.action.assign")
						+ "  \u00B7  Del " + MenuI18n.t("kc6.action.delete")
						+ "  \u00B7  Esc " + MenuI18n.t("kc6.saveBack")
						+ "  \u00B7  0 " + MenuI18n.t("kc6.shortcuts"));
			} else {
				footerLegendLabel.setText(MenuI18n.t("kc6.footer.idle"));
			}
		}

		if (editingShortcuts) {
			syncShortcutsInPlace(capturingShortcut);
			return;
		}

		// Sync Key Config View (Deck / List + Inspector / Theme C Strip)
		final int cursorRow = owner.getCursor();
		final int captureSlot = owner.getCaptureSlot();

		if (deckHeaderTitle != null) {
			deckHeaderTitle.setText(listView
					? MenuI18n.t("kc6.list.target") + " \u00B7 " + formatArenaModeName()
					: MenuI18n.tf("kc6.deckTitle", formatArenaModeName()));
		}
		if (deckFocusLabel != null) {
			deckFocusLabel.setText(MenuI18n.tf(
					waitingKey ? "kc6.capturingLabel" : "kc6.focusLabel", targetName));
		}
		if (deckMetaLabel != null) {
			final String c1 = safe(owner.getControllerName(0));
			final String activeDev = c1.isEmpty() ? MenuI18n.t("kc6.slot.keyboard") : c1;
			deckMetaLabel.setText(MenuI18n.tf("kc6.profileMeta", formatArenaModeName(), activeDev));
		}

		// Sync Hero Card + Badges + Conflict / Waiting Banners
		if (heroEyebrowLabel != null) {
			heroEyebrowLabel.setText(tightLayout
					? (waitingKey ? "WAIT" : "KEY")
					: MenuI18n.t(waitingKey ? "kc6.capturingChannel" : "kc6.selectedChannel"));
		}
		if (heroKeyLabel != null) {
			heroKeyLabel.setText(targetName);
		}
		if (heroBadgeBox != null && heroBadgeLabel != null) {
			if (!rejectBannerText.isEmpty()) {
				heroBadgeBox.setBackground(theme.tagConflict);
				heroBadgeLabel.setStyle(theme.invertedMicroBold);
				heroBadgeLabel.setText(MenuI18n.t("kc6.badge.conflict"));
			} else if (waitingKey || selectingDev) {
				heroBadgeBox.setBackground(theme.tagInverted);
				heroBadgeLabel.setStyle(theme.invertedMicroBold);
				heroBadgeLabel.setText(MenuI18n.t("kc6.badge.listening"));
			} else if (conflict != null) {
				heroBadgeBox.setBackground(theme.tagConflict);
				heroBadgeLabel.setStyle(theme.invertedMicroBold);
				heroBadgeLabel.setText(MenuI18n.t("kc6.badge.conflict"));
			} else {
				heroBadgeBox.setBackground(theme.tagSubtle);
				heroBadgeLabel.setStyle(theme.microBoldLbl);
				heroBadgeLabel.setText(MenuI18n.t("kc6.badge.ready"));
			}
		}

		final boolean isThemeC = (themeVariant == Variant.LIGHT_PAPER_INK);
		boolean bannerLayoutChanged = false;
		if (inlineBannerBox != null && inlineBannerLabel != null && inlineBannerCell != null) {
			final boolean wantInlineBanner = waitingKey || selectingDev || (conflict != null && !isThemeC);
			if (wantInlineBanner) {
				if (!rejectBannerText.isEmpty()) {
					inlineBannerBox.setBackground(theme.cardConflict);
					inlineBannerLabel.setStyle(theme.conflictMicroBold);
					inlineBannerLabel.setText(rejectBannerText);
				} else if (waitingKey) {
					inlineBannerBox.setBackground(theme.cardSlotActive);
					inlineBannerLabel.setStyle(theme.microBoldLbl);
					inlineBannerLabel.setText(MenuI18n.t("kc6.banner.waiting"));
				} else if (selectingDev) {
					inlineBannerBox.setBackground(theme.cardSlotActive);
					inlineBannerLabel.setStyle(theme.microBoldLbl);
					inlineBannerLabel.setText(MenuI18n.tf("kc6.status.deviceSelect", owner.getDeviceSelectionSlot() + 1));
				} else {
					inlineBannerBox.setBackground(theme.cardConflict);
					inlineBannerLabel.setStyle(theme.conflictMicroBold);
					inlineBannerLabel.setText(MenuI18n.tf("kc6.banner.conflict",
							safe(conflict.bindingText), safe(conflict.otherKeyLabel)));
				}
			}
			if (wantInlineBanner != inlineBannerShown) {
				inlineBannerShown = wantInlineBanner;
				inlineBannerBox.setVisible(wantInlineBanner);
				if (wantInlineBanner) {
					inlineBannerCell.height(Value.prefHeight).padTop(inlineBannerPadTop).padBottom(0f);
				} else {
					inlineBannerCell.height(0f).padTop(0f).padBottom(0f);
				}
				inlineBannerBox.invalidateHierarchy();
				bannerLayoutChanged = true;
			}
		}

		// Theme C Full-Width Conflict Banner Strip above bottom horizontal device bar
		if (conflictStripBox != null && conflictStripLabel != null && conflictStripCell != null) {
			final boolean wantConflictStrip = !rejectBannerText.isEmpty() || (conflict != null && !waitingKey && !selectingDev);
			if (wantConflictStrip) {
				if (!rejectBannerText.isEmpty()) {
					conflictStripLabel.setText(rejectBannerText + " · " + MenuI18n.t("kc6.banner.waiting"));
				} else {
					conflictStripLabel.setText(MenuI18n.tf("kc6.banner.conflict",
							safe(conflict.bindingText), safe(conflict.otherKeyLabel)));
				}
			}
			if (wantConflictStrip != conflictStripShown) {
				conflictStripShown = wantConflictStrip;
				conflictStripBox.setVisible(wantConflictStrip);
				if (wantConflictStrip) {
					conflictStripCell.height(Value.prefHeight).padTop(0f).padBottom(0f);
				} else {
					conflictStripCell.height(0f).padTop(0f).padBottom(0f);
				}
				conflictStripBox.invalidateHierarchy();
				bannerLayoutChanged = true;
			}
		}
		if (bannerLayoutChanged) {
			// Immediately re-layout rootTable BEFORE reading FocusFrameOverlay stage coordinates!
			rootTable.validate();
		}

		// Sync Slot Cards (KC6_SLOT_0..3)
		for (int slot = 0; slot < slotCards.length; slot++) {
			final SlotCard card = slotCards[slot];
			if (card != null) {
				card.syncState(waitingKey, selectingDev, captureSlot, conflict);
			}
		}

		// Sync Key Action Buttons (Cancel is the SOLE highlighted enabled action during capture!)
		if (btnAssign != null) {
			btnAssign.setText(MenuI18n.t(waitingKey ? "kc6.action.assignWaiting" : "kc6.action.assign"));
		}
		if (btnCancel != null) {
			btnCancel.setDisabled(!busy);
			if (tightLayout) {
				btnCancel.setStyle(busy ? theme.btnTightInverted : theme.btnTightGhost);
			} else {
				btnCancel.setStyle(busy ? theme.btnPrimary : theme.btnGhost);
			}
		}

		// Sync Controller Names & Music Select Input
		if (ctrl1NameLabel != null) {
			final String c1 = safe(owner.getControllerName(0));
			if (tightLayout) {
				ctrl1NameLabel.setText(slotDisplayName(KeyConfiguration.SLOT_CONTROLLER1, true) + ": "
						+ (c1.isEmpty() ? "\u2014" : c1));
			} else {
				ctrl1NameLabel.setText(MenuI18n.t("kc6.slot.ctrl1") + ": "
						+ (c1.isEmpty() ? MenuI18n.t("kc6.unassigned") : c1));
			}
		}
		if (ctrl2NameLabel != null) {
			final String c2 = safe(owner.getControllerName(1));
			if (tightLayout) {
				ctrl2NameLabel.setText(slotDisplayName(KeyConfiguration.SLOT_CONTROLLER2, true) + ": "
						+ (c2.isEmpty() ? "\u2014" : c2));
			} else {
				ctrl2NameLabel.setText(MenuI18n.t("kc6.slot.ctrl2") + ": "
						+ (c2.isEmpty() ? MenuI18n.t("kc6.unassigned") : c2));
			}
		}
		if (btnSelectInput != null) {
			btnSelectInput.setText(MenuI18n.t("kc6.selectInput") + ": "
					+ formatMusicSelectInputName(owner.getMusicSelectInputName()));
		}

		// Sync Deck Keycaps & Turntables OR List Rows
		if (!listView) {
			KeycapCell selectedCell = null;
			for (int i = 0; i < keycapCells.size(); i++) {
				final KeycapCell cell = keycapCells.get(i);
				final boolean selected = cell.row == cursorRow;
				final boolean pressed = owner.isRowPhysicallyPressed(cell.row);
				cell.syncState(selected, waitingKey || selectingDev, pressed, dt);
				if (selected) {
					selectedCell = cell;
				}
			}
			for (int i = 0; i < turntables.size(); i++) {
				turntables.get(i).syncState(cursorRow, waitingKey || selectingDev, dt);
			}
			// Sync dimmed opposite half on 5K/7K dual-side cabinet
			if (inactiveHalfWrapper != null) {
				inactiveHalfWrapper.getColor().a = inactiveHalfAlpha(waitingKey || selectingDev);
			}
			for (int i = 0; i < inactiveKeycapCells.size(); i++) {
				inactiveKeycapCells.get(i).syncInactiveState();
			}
			// 48K ScrollPane focus-follow BEFORE reading stage coordinates for FocusFrameOverlay
			if (deck48ScrollPane != null && selectedCell != null && cursorRow != lastCursorRow
					&& deck48ScrollPane.getActor() != null && selectedCell.isDescendantOf(deck48ScrollPane.getActor())) {
				tmpVec.set(0f, 0f);
				selectedCell.localToAscendantCoordinates(deck48ScrollPane.getActor(), tmpVec);
				final float cellH = selectedCell.getHeight();
				final float pad = Math.min(16f, Math.max(0f, (deck48ScrollPane.getHeight() - cellH) * 0.25f));
				deck48ScrollPane.scrollTo(
						tmpVec.x,
						Math.max(0f, tmpVec.y - pad),
						selectedCell.getWidth(),
						cellH + pad * 2f);
				deck48ScrollPane.updateVisualScroll();
				deck48ScrollPane.layout();
			}
			updateFocusFrameTarget(selectedCell, cursorRow);
		} else {
			for (int i = 0; i < listRows.size(); i++) {
				listRows.get(i).syncState(cursorRow, waitingKey || selectingDev, captureSlot);
			}
			if (cursorRow != lastCursorRow) {
				lastCursorRow = cursorRow;
				scrollSelectedListRowIntoView(cursorRow);
			}
		}
	}

	private void syncShortcutsInPlace(boolean capturing) {
		final int curIdx = owner.getShortcutCursorIndex();
		if (scStatusLabel != null) {
			final String st = safe(owner.getShortcutStatus());
			final boolean scConflict = capturing && owner.getLastOutcome() == KeyConfiguration.AssignmentOutcome.CONFLICT;
			scStatusLabel.setColor(scConflict ? theme.cConflictInk : theme.cInk);
			scStatusLabel.setText(st.isEmpty()
					? MenuI18n.t(capturing ? "kc6.banner.waiting" : "kc6.shortcutTitle")
					: st);
		}
		if (scPositionLabel != null) {
			scPositionLabel.setText(safe(owner.getShortcutPosition()));
		}
		if (btnScAssign != null) {
			btnScAssign.setText(MenuI18n.t(capturing ? "kc6.action.assignWaiting" : "kc6.action.assign"));
		}
		if (btnScCancel != null) {
			btnScCancel.setDisabled(!capturing);
			btnScCancel.setStyle(capturing ? theme.btnPrimary : theme.btnGhost);
		}
		for (int i = 0; i < shortcutRows.size(); i++) {
			shortcutRows.get(i).syncState(curIdx, capturing);
		}
		if (curIdx != lastCursorRow) {
			lastCursorRow = curIdx;
			scrollSelectedShortcutIntoView(curIdx);
		}
	}

	// =========================================================================
	// 6-Part Interruptible Arcade Motion Engine (T925)
	// =========================================================================

	private void detectTransitionDirection(int modeSlot, boolean editingRight, boolean editingShortcuts) {
		if (lastKey == null) {
			return;
		}
		if (editingShortcuts != lastEditingShortcuts) {
			triggerContentSwitch(editingShortcuts ? 1f : -1f);
		} else if (themeVariant != lastThemeVariant) {
			triggerContentSwitch(themeVariant == Variant.LIGHT_PAPER_INK ? 1f : -1f);
		} else if (listView != lastListView) {
			triggerContentSwitch(listView ? 1f : -1f);
		} else if (editingRight != lastEditingRightSide) {
			triggerContentSwitch(editingRight ? 1f : -1f);
		} else if (modeSlot != lastModeSlot && lastModeSlot >= 0) {
			final int delta = modeSlot - lastModeSlot;
			triggerContentSwitch(delta >= 0 ? 1f : -1f);
		}
	}

	private void triggerContentSwitch(float dir) {
		if (reducedMotion) {
			contentSwitchElapsed = CONTENT_SWITCH_DUR;
			contentSwitchDir = 0f;
			return;
		}
		contentSwitchElapsed = 0f;
		contentSwitchDir = dir;
	}

	private void updateFocusFrameTarget(KeycapCell selectedCell, int cursorRow) {
		if (selectedCell == null || selectedCell.getWidth() <= 0.5f || selectedCell.getHeight() <= 0.5f) {
			return;
		}
		tmpVec.set(0f, 0f);
		selectedCell.localToStageCoordinates(tmpVec);
		final float tx = tmpVec.x;
		final float ty = tmpVec.y;
		final float tw = selectedCell.getWidth();
		final float th = selectedCell.getHeight();

		if (!focusRectInitialized || reducedMotion) {
			focusStartX = focusCurX = focusTargetX = tx;
			focusStartY = focusCurY = focusTargetY = ty;
			focusStartW = focusCurW = focusTargetW = tw;
			focusStartH = focusCurH = focusTargetH = th;
			focusGlideElapsed = FOCUS_GLIDE_DUR;
			focusRectInitialized = true;
			lastCursorRow = cursorRow;
			return;
		}

		if (cursorRow != lastCursorRow || Math.abs(tx - focusTargetX) > 24f) {
			// Interruptible re-targeting: start smoothly from the CURRENT interpolated rect!
			focusStartX = focusCurX;
			focusStartY = focusCurY;
			focusStartW = focusCurW;
			focusStartH = focusCurH;
			focusTargetX = tx;
			focusTargetY = ty;
			focusTargetW = tw;
			focusTargetH = th;
			focusGlideElapsed = 0f;
			lastCursorRow = cursorRow;
		} else {
			// Keep tracking target cleanly if layout adjusted slightly
			focusTargetX = tx;
			focusTargetY = ty;
			focusTargetW = tw;
			focusTargetH = th;
			if (focusGlideElapsed >= FOCUS_GLIDE_DUR) {
				focusCurX = tx;
				focusCurY = ty;
				focusCurW = tw;
				focusCurH = th;
			}
		}
	}

	private void advanceMotion(float dt) {
		// 1. Page Entry (150ms ease-out cubic: 6px settle + alpha)
		if (pageEntryActive) {
			if (reducedMotion) {
				pageEntryActive = false;
				rootTable.getColor().a = 1f;
				rootTable.setY(0f);
			} else {
				pageEntryElapsed = Math.min(PAGE_ENTRY_DUR, pageEntryElapsed + dt);
				final float p = easeOutCubic(pageEntryElapsed / PAGE_ENTRY_DUR);
				rootTable.getColor().a = p;
				rootTable.setY(-PAGE_ENTRY_SLIDE_PX * (1f - p));
				if (pageEntryElapsed >= PAGE_ENTRY_DUR) {
					pageEntryActive = false;
					rootTable.getColor().a = 1f;
					rootTable.setY(0f);
				}
			}
		}

		// 2. Gliding Focus Frame (90ms ease-out cubic)
		if (focusRectInitialized && focusGlideElapsed < FOCUS_GLIDE_DUR) {
			focusGlideElapsed = Math.min(FOCUS_GLIDE_DUR, focusGlideElapsed + dt);
			final float p = easeOutCubic(focusGlideElapsed / FOCUS_GLIDE_DUR);
			focusCurX = lerp(focusStartX, focusTargetX, p);
			focusCurY = lerp(focusStartY, focusTargetY, p);
			focusCurW = lerp(focusStartW, focusTargetW, p);
			focusCurH = lerp(focusStartH, focusTargetH, p);
		}

		// 4. Waiting Breathing Pulse (1600ms sine + 1000ms status dot blink)
		final boolean busy = isBusy();
		if (busy && !reducedMotion) {
			waitingPhase += dt;
			if (waitingPhase > 1600f) {
				waitingPhase -= 1600f;
			}
			if (statusDotImage != null) {
				final float dotAlpha = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(waitingPhase * Math.PI * 2.0 / WAIT_DOT_PERIOD));
				statusDotImage.getColor().a = dotAlpha;
			}
		} else {
			waitingPhase = 0f;
			if (statusDotImage != null) {
				statusDotImage.getColor().a = 1f;
			}
		}

		// 5. Result Feedback (180ms ASSIGNED flash / 180ms CONFLICT +-3px damped shake)
		if (assignFlashTimer > 0f) {
			assignFlashTimer = Math.max(0f, assignFlashTimer - dt);
		}
		if (conflictShakeTimer > 0f) {
			conflictShakeTimer = Math.max(0f, conflictShakeTimer - dt);
			final float p = 1f - (conflictShakeTimer / RESULT_FEEDBACK_DUR);
			currentShakeOffsetX = (conflictShakeTimer > 0f && !reducedMotion)
					? CONFLICT_SHAKE_PX * (1f - p) * (float) Math.sin(p * Math.PI * 6.0)
					: 0f;
		} else {
			currentShakeOffsetX = 0f;
		}

		// 6. Mode / Side / View / Theme Switch (150ms directional fade-slide, zero hitbox shift)
		if (workspaceContentTable != null) {
			if (contentSwitchElapsed < CONTENT_SWITCH_DUR && !reducedMotion) {
				contentSwitchElapsed = Math.min(CONTENT_SWITCH_DUR, contentSwitchElapsed + dt);
				final float p = easeOutCubic(contentSwitchElapsed / CONTENT_SWITCH_DUR);
				workspaceContentTable.getColor().a = 0.35f + 0.65f * p;
				currentContentSlideX = CONTENT_SWITCH_SLIDE_PX * (1f - p) * contentSwitchDir;
				if (contentSwitchElapsed >= CONTENT_SWITCH_DUR) {
					workspaceContentTable.getColor().a = 1f;
					currentContentSlideX = 0f;
				}
			} else {
				workspaceContentTable.getColor().a = 1f;
				currentContentSlideX = 0f;
			}
		}
	}

	private float computeWaitingPulseAlpha() {
		if (reducedMotion) {
			return 0.90f;
		}
		return 0.55f + 0.45f * (0.5f + 0.5f * (float) Math.sin(waitingPhase * Math.PI * 2.0 / WAIT_PULSE_PERIOD));
	}

	private static float easeOutCubic(float t) {
		final float c = Math.max(0f, Math.min(1f, t));
		final float inv = 1f - c;
		return 1f - inv * inv * inv;
	}

	private static float lerp(float a, float b, float t) {
		return a + (b - a) * t;
	}

	private float waitingDimAlpha() {
		return themeVariant == Variant.LIGHT_PAPER_INK ? WAITING_DIM_ALPHA_LIGHT : WAITING_DIM_ALPHA_DARK;
	}

	private float inactiveHalfAlpha(boolean waiting) {
		if (waiting) {
			return INACTIVE_HALF_ALPHA_WAITING;
		}
		return themeVariant == Variant.LIGHT_PAPER_INK ? INACTIVE_HALF_ALPHA_LIGHT : INACTIVE_HALF_ALPHA_DARK;
	}

	private boolean isBusy() {
		return owner.isWaitingInput() || owner.isSelectingDevice() || owner.isCapturingShortcut();
	}

	private void scrollSelectedListRowIntoView(int rowIdx) {
		if (listScrollPane == null || rowIdx < 0 || rowIdx >= listRows.size()) {
			return;
		}
		final Table row = listRows.get(rowIdx).rowTable;
		listScrollPane.scrollTo(row.getX(), row.getY(), row.getWidth(), row.getHeight());
		listScrollPane.updateVisualScroll();
		listScrollPane.layout();
	}

	private void scrollSelectedShortcutIntoView(int idx) {
		if (shortcutScrollPane == null || idx < 0 || idx >= shortcutRows.size()) {
			return;
		}
		final Table row = shortcutRows.get(idx).rowTable;
		shortcutScrollPane.scrollTo(row.getX(), row.getY(), row.getWidth(), row.getHeight());
		shortcutScrollPane.updateVisualScroll();
		shortcutScrollPane.layout();
	}

	// =========================================================================
	// Custom Swiss Deck Layout Groups (Zero Clipping from 640x480 to 4K)
	// =========================================================================

	private enum KeycapKind {
		WHITE,
		BLACK,
		SCRATCH,
		SYSTEM,
		POPN_TOP,
		POPN_BOTTOM
	}

	private KeycapCell createKeycapCell(int row, KeycapKind kind, boolean compact, boolean tight) {
		final KeycapCell cell = new KeycapCell(row, kind, compact, tight, true, owner.isEditingRightSide());
		keycapCells.add(cell);
		return cell;
	}

	private KeycapCell createInactiveKeycapCell(int row, KeycapKind kind, boolean compact, boolean tight, boolean sideRight) {
		final KeycapCell cell = new KeycapCell(row, kind, compact, tight, false, sideRight);
		inactiveKeycapCells.add(cell);
		return cell;
	}

	/**
	 * Single-side IIDX deck (5K or 7K, or one half of 10K/14K DP or 5K/7K dual-side cabinet):
	 * asymmetric procedural Turntable + F-SCR/R-SCR paired with staggered arcade black/white keycaps.
	 */
	private final class IidxSingleDeckGroup extends WidgetGroup {
		private final int keyCount;
		private final boolean rightSide;
		private final boolean compact;
		private final boolean tight;
		private final Actor ttCaptionActor;
		private final TurntableWidget turntable;
		private final KeycapCell fScrCell;
		private final KeycapCell rScrCell;
		private final KeycapCell[] keyCells;

		IidxSingleDeckGroup(int keyCount, int keyStartRow, int fScrRow, int rScrRow,
				boolean rightSide, int playerSide, boolean compact, boolean tight,
				boolean activeHalf, boolean dualCabinetMode, boolean halfRightSide) {
			this.keyCount = keyCount;
			this.rightSide = rightSide;
			this.compact = compact;
			this.tight = tight;

			final String sideText = rightSide ? "2P" : "1P";
			final String capText = tight ? sideText : MenuI18n.tf("kc6.turntable", sideText);
			if (dualCabinetMode && activeHalf) {
				final Table activeCapBox = new Table();
				activeCapBox.setBackground(theme.tagInverted);
				activeCapBox.pad(0f, tight ? 4f : 6f, 0f, tight ? 4f : 6f);
				final Label activeCapLbl = new Label(capText, theme.invertedMicroBold);
				activeCapLbl.setAlignment(Align.center);
				activeCapLbl.setEllipsis(true);
				activeCapBox.add(activeCapLbl).minWidth(0f).growX();
				this.ttCaptionActor = activeCapBox;
			} else {
				final Label plainCap = new Label(capText, tight ? theme.dynTightMicroBold : theme.dynMicroBold);
				plainCap.setColor(theme.cMuted);
				plainCap.setAlignment(Align.center);
				plainCap.setEllipsis(true);
				this.ttCaptionActor = plainCap;
			}
			addActor(this.ttCaptionActor);

			this.turntable = new TurntableWidget(fScrRow, rScrRow, playerSide,
					sideText, compact, tight, activeHalf, halfRightSide);
			if (activeHalf) {
				turntables.add(this.turntable);
			}
			addActor(this.turntable);

			if (activeHalf) {
				this.fScrCell = createKeycapCell(fScrRow, KeycapKind.SCRATCH, compact, tight);
				this.rScrCell = createKeycapCell(rScrRow, KeycapKind.SCRATCH, compact, tight);
			} else {
				this.fScrCell = createInactiveKeycapCell(fScrRow, KeycapKind.SCRATCH, compact, tight, halfRightSide);
				this.rScrCell = createInactiveKeycapCell(rScrRow, KeycapKind.SCRATCH, compact, tight, halfRightSide);
			}
			addActor(this.fScrCell);
			addActor(this.rScrCell);

			this.keyCells = new KeycapCell[keyCount];
			for (int i = 0; i < keyCount; i++) {
				final boolean isBlack = (i % 2) == 1;
				final KeycapKind k = isBlack ? KeycapKind.BLACK : KeycapKind.WHITE;
				this.keyCells[i] = activeHalf
						? createKeycapCell(keyStartRow + i, k, compact, tight)
						: createInactiveKeycapCell(keyStartRow + i, k, compact, tight, halfRightSide);
				addActor(this.keyCells[i]);
			}
		}

		@Override
		public void layout() {
			final float w = getWidth();
			final float h = getHeight();
			if (w <= 4f || h <= 4f) {
				return;
			}
			final float gap = tight ? 4f : (compact ? 6f : 10f);
			final float sectionGap = tight ? 8f : (compact ? 12f : 22f);

			final int whiteCount = (keyCount + 1) / 2; // 3 for 5K, 4 for 7K
			final float ttZoneW = Math.max(58f, Math.min(h * 0.68f, w * 0.30f));
			final float keysZoneW = Math.max(80f, w - ttZoneW - sectionGap);

			final float ttX = rightSide ? (keysZoneW + sectionGap) : 0f;
			final float keysX = rightSide ? 0f : (ttZoneW + sectionGap);

			// Turntable + caption + F-SCR / R-SCR caps underneath
			final float capH = tight ? 15f : 18f;
			final float scrCapH = Math.max(24f, Math.min(44f, h * 0.16f));
			final float ttAvailH = Math.max(36f, h - scrCapH - capH - gap * 2f);
			final float ttSize = Math.min(ttZoneW, ttAvailH);
			final float totalTtH = capH + 2f + ttSize + gap + scrCapH;
			final float scrY = Math.round((h - totalTtH) * 0.5f);
			final float ttTopY = scrY + scrCapH + gap;

			ttCaptionActor.setBounds(Math.round(ttX), Math.round(ttTopY + ttSize + 2f),
					Math.round(ttZoneW), Math.round(capH));
			turntable.setBounds(
					Math.round(ttX + (ttZoneW - ttSize) * 0.5f),
					Math.round(ttTopY),
					Math.round(ttSize),
					Math.round(ttSize));

			final float scrW = (ttZoneW - gap) * 0.5f;
			fScrCell.setBounds(Math.round(ttX), scrY, Math.round(scrW), Math.round(scrCapH));
			rScrCell.setBounds(Math.round(ttX + scrW + gap), scrY, Math.round(scrW), Math.round(scrCapH));

			// Staggered IIDX keycaps (Upper Black row + Lower White row)
			final float keyGapX = tight ? 4f : (compact ? 6f : 10f);
			final float keyGapY = tight ? 6f : (compact ? 10f : 14f);
			final float maxKeyW = tight ? 58f : (compact ? 78f : 106f);
			final float keyW = Math.max(24f, Math.min(maxKeyW, (keysZoneW - keyGapX * (whiteCount - 1)) / whiteCount));
			final float totalKeysW = keyW * whiteCount + keyGapX * (whiteCount - 1);
			final float keysOriginX = keysX + (keysZoneW - totalKeysW) * 0.5f;

			final float maxKeyH = tight ? 64f : (compact ? 94f : 136f);
			final float keyH = Math.max(36f, Math.min(maxKeyH, (h - keyGapY - 8f) * 0.46f));
			final float totalKeysH = keyH * 2f + keyGapY;
			final float bottomRowY = Math.round((h - totalKeysH) * 0.5f);
			final float topRowY = Math.round(bottomRowY + keyH + keyGapY);

			for (int i = 0; i < keyCount; i++) {
				final boolean isBlack = (i % 2) == 1;
				if (!isBlack) {
					final int wIdx = i / 2;
					final float kx = keysOriginX + wIdx * (keyW + keyGapX);
					keyCells[i].setBounds(Math.round(kx), bottomRowY, Math.round(keyW), Math.round(keyH));
				} else {
					final int bIdx = i / 2;
					final float kx = keysOriginX + (bIdx + 0.5f) * (keyW + keyGapX);
					keyCells[i].setBounds(Math.round(kx), topRowY, Math.round(keyW), Math.round(keyH));
				}
			}
		}
	}

	/**
	 * 9K Pop'n Music deck: authentic staggered 4-over-5 layout (top: 1,3,5,7; bottom: 0,2,4,6,8).
	 */
	private final class PopnDeckGroup extends WidgetGroup {
		private final boolean compact;
		private final boolean tight;
		private final KeycapCell[] cells = new KeycapCell[9];

		PopnDeckGroup(boolean compact, boolean tight) {
			this.compact = compact;
			this.tight = tight;
			for (int i = 0; i < 9; i++) {
				final boolean top = (i % 2) == 1;
				cells[i] = createKeycapCell(i, top ? KeycapKind.POPN_TOP : KeycapKind.POPN_BOTTOM, compact, tight);
				addActor(cells[i]);
			}
		}

		@Override
		public void layout() {
			final float w = getWidth();
			final float h = getHeight();
			if (w <= 4f || h <= 4f) return;

			final float gapX = tight ? 5f : (compact ? 8f : 14f);
			final float gapY = tight ? 8f : (compact ? 12f : 18f);
			final float btnW = Math.max(30f, Math.min(tight ? 68f : 112f, (w - gapX * 4f) / 5f));
			final float btnH = Math.max(34f, Math.min(tight ? 58f : 96f, (h - gapY - 8f) * 0.45f));
			final float totalW = btnW * 5f + gapX * 4f;
			final float totalH = btnH * 2f + gapY;
			final float startX = (w - totalW) * 0.5f;
			final float botY = Math.round((h - totalH) * 0.5f);
			final float topY = Math.round(botY + btnH + gapY);

			for (int i = 0; i < 9; i++) {
				final boolean top = (i % 2) == 1;
				if (!top) {
					final int idx = i / 2;
					cells[i].setBounds(Math.round(startX + idx * (btnW + gapX)), botY,
							Math.round(btnW), Math.round(btnH));
				} else {
					final int idx = i / 2;
					cells[i].setBounds(Math.round(startX + (idx + 0.5f) * (btnW + gapX)), topY,
							Math.round(btnW), Math.round(btnH));
				}
			}
		}
	}

	/**
	 * 24K / 48K-half 2-octave staggered keyboard (14 white keys bottom + 10 black keys top)
	 * paired with WHEEL-UP / WHEEL-DOWN caps.
	 */
	private final class Keyboard24DeckGroup extends WidgetGroup {
		private final boolean rightSide;
		private final boolean compact;
		private final boolean tight;
		private final Label wheelCaption;
		private final KeycapCell wheelUp;
		private final KeycapCell wheelDown;
		private final KeycapCell[] keys = new KeycapCell[24];

		Keyboard24DeckGroup(int keyStartRow, int wheelUpRow, int wheelDownRow,
				boolean rightSide, boolean compact, boolean tight) {
			this.rightSide = rightSide;
			this.compact = compact;
			this.tight = tight;

			this.wheelCaption = new Label(
					tight ? (rightSide ? "2P" : "1P") : MenuI18n.tf("kc6.wheel", rightSide ? "2P" : "1P"),
					theme.dynMicroBold);
			this.wheelCaption.setColor(theme.cMuted);
			this.wheelCaption.setAlignment(Align.center);
			this.wheelCaption.setEllipsis(true);
			addActor(this.wheelCaption);

			this.wheelUp = createKeycapCell(wheelUpRow, KeycapKind.SCRATCH, true, tight);
			this.wheelDown = createKeycapCell(wheelDownRow, KeycapKind.SCRATCH, true, tight);
			addActor(this.wheelUp);
			addActor(this.wheelDown);

			for (int i = 0; i < 24; i++) {
				final boolean isBlack = PIANO_IS_BLACK[i % 12];
				keys[i] = createKeycapCell(keyStartRow + i,
						isBlack ? KeycapKind.BLACK : KeycapKind.WHITE, true, tight);
				addActor(keys[i]);
			}
		}

		@Override
		public void layout() {
			final float w = getWidth();
			final float h = getHeight();
			if (w <= 4f || h <= 4f) return;

			final float gap = tight ? 2f : 4f;
			final float wheelW = tight ? 32f : Math.max(44f, Math.min(76f, w * 0.11f));
			final float sectionGap = tight ? 3f : 10f;
			final float keysW = Math.max(140f, w - wheelW - sectionGap);
			final float wheelX = rightSide ? (keysW + sectionGap) : 0f;
			final float keysX = rightSide ? 0f : (wheelW + sectionGap);

			final float capH = tight ? 12f : 14f;
			final float totalH = Math.min(h - capH - 2f, tight ? 114f : 186f);
			final float baseY = (h - totalH - capH) * 0.5f;
			final float rowGap = tight ? 4f : 8f;
			final float halfH = (totalH - rowGap) * 0.5f;

			wheelCaption.setBounds(Math.round(wheelX), Math.round(baseY + totalH + 2f),
					Math.round(wheelW), Math.round(capH));
			// Wheel UP / DOWN stacked cleanly
			wheelUp.setBounds(Math.round(wheelX), Math.round(baseY + halfH + rowGap),
					Math.round(wheelW), Math.round(halfH));
			wheelDown.setBounds(Math.round(wheelX), Math.round(baseY),
					Math.round(wheelW), Math.round(halfH));

			// 14 white keys across bottom tier, 10 black keys aligned on authentic semitone boundaries on top tier
			final int whiteTotal = 14;
			final float whiteW = (keysW - gap * (whiteTotal - 1)) / whiteTotal;
			final float blackW = tight ? (whiteW * 0.98f) : (whiteW * 0.88f);

			int whiteIdx = 0;
			for (int i = 0; i < 24; i++) {
				final boolean isBlack = PIANO_IS_BLACK[i % 12];
				if (!isBlack) {
					final float kx = keysX + whiteIdx * (whiteW + gap);
					keys[i].setBounds(Math.round(kx), Math.round(baseY),
							Math.max(12f, Math.round(whiteW)), Math.round(halfH));
					whiteIdx++;
				} else {
					// Positioned cleanly over the seam between whiteIdx - 1 and whiteIdx
					final float seamX = keysX + whiteIdx * (whiteW + gap) - gap * 0.5f;
					final float kx = seamX - blackW * 0.5f;
					keys[i].setBounds(Math.round(kx), Math.round(baseY + halfH + rowGap),
							Math.max(11f, Math.round(blackW)), Math.round(halfH));
				}
			}
		}
	}

	// =========================================================================
	// Interactive Hardware Keycap Cell (Tactile Press + Waiting Dim + Flash)
	// =========================================================================

	private final class KeycapCell extends Table {
		final int row;
		final KeycapKind kind;
		final boolean activeHalf;
		final boolean sideRight;
		private final boolean compact;
		private final boolean tight;
		private final boolean compactCap;
		private final Label nameLabel;
		private final Label bindLabel;
		private final Table badgePill;
		private final Label badgeLabel;
		private Cell<Table> badgePillCell;
		private boolean badgeShown;

		private boolean selected;
		private boolean waitingGlobal;
		private boolean physicallyPressed;
		private float pressAnim;

		KeycapCell(int row, KeycapKind kind, boolean compact, boolean tight, boolean activeHalf, boolean sideRight) {
			this.row = row;
			this.kind = kind;
			this.compact = compact;
			this.tight = tight;
			this.activeHalf = activeHalf;
			this.sideRight = sideRight;
			this.compactCap = compact || tight || kind == KeycapKind.SCRATCH;

			setName((activeHalf ? "KC6_KEY_" : "KC6_INACTIVE_KEY_") + row);
			setTouchable(Touchable.enabled);
			final boolean tightPianoCap = tight && (owner.getModeIndex() == 5 || owner.getModeIndex() == 6)
					&& (kind == KeycapKind.BLACK || kind == KeycapKind.WHITE);
			if (tightPianoCap) {
				pad(0f);
			} else {
				pad(tight ? 2f : 4f);
			}
			align(Align.center);

			nameLabel = new Label(abbreviateDeckKeyLabel(safe(owner.getKeyLabel(row)), compactCap, tight, owner.getModeIndex()),
					tight ? theme.dynTightMicroBold
							: ((kind == KeycapKind.SYSTEM || kind == KeycapKind.SCRATCH)
									? theme.dynMicroBold : theme.dynSmallBold));
			nameLabel.setColor(theme.cInk);
			nameLabel.setAlignment(Align.center);
			nameLabel.setEllipsis(!tightPianoCap);

			bindLabel = new Label("", tight ? theme.dynTightMicroBold
					: ((kind == KeycapKind.SCRATCH || (kind == KeycapKind.SYSTEM && compact))
							? theme.dynMicroBold : theme.dynSmallBold));
			bindLabel.setColor(theme.cInk);
			bindLabel.setAlignment(Align.center);
			bindLabel.setEllipsis(true);

			if (kind == KeycapKind.SYSTEM) {
				badgePill = null;
				badgeLabel = null;
				if (compact) {
					// Stack vertically on dual-side 5K/SP halves and compact viewports so START/SELECT/FUNCTION never ellipsize
					add(nameLabel).growX().minWidth(0f).padBottom(tight ? 0f : 2f).row();
					add(bindLabel).growX().minWidth(0f);
				} else {
					add(nameLabel).growX().minWidth(0f).padRight(4f);
					add(bindLabel).growX().minWidth(0f);
				}
			} else if (kind == KeycapKind.SCRATCH) {
				// Stack F-SCR / R-SCR / WU / WD vertically (name top, binding bottom) matching Stitch 7K & 14K
				badgePill = null;
				badgeLabel = null;
				add(nameLabel).growX().minWidth(0f).padBottom(tight ? 0f : 2f).row();
				add(bindLabel).growX().minWidth(0f);
			} else if (!activeHalf) {
				// Inactive half keycap NEVER renders SEL/WAIT badge
				badgePill = null;
				badgeLabel = null;
				add(nameLabel).growX().minWidth(0f).padBottom(tight ? 1f : 2f).row();
				add(bindLabel).growX().minWidth(0f);
			} else {
				// Dedicated centered non-overlapping top micro-pill row (collapses to 0px height when idle)
				badgePill = new Table();
				badgePill.setBackground(theme.tagSelBadge);
				badgePill.pad(1f, tight ? 3f : 4f, 1f, tight ? 3f : 4f);
				badgeLabel = new Label("", theme.selBadgeMicroBold);
				badgeLabel.setAlignment(Align.center);
				badgePill.add(badgeLabel);
				badgePill.setVisible(false);
				badgeShown = false;

				badgePillCell = add(badgePill).center().width(0f).height(0f).padBottom(0f);
				row();
				add(nameLabel).growX().minWidth(0f).padBottom(tight ? 1f : 2f).row();
				add(bindLabel).growX().minWidth(0f);
			}

			addListener(new ClickListener() {
				@Override
				public void clicked(InputEvent event, float x, float y) {
					if (isBusy()) return;
					if (!activeHalf) {
						// STRICT RULE: clicking inactive dimmed half switches side & selects that key ONLY
						// (NEVER enters capture on a cross-side click, ignoring getTapCount() and avoiding
						// selectKey(row) when setEditingRightSide already preserved cursorpos == row).
						owner.setEditingRightSide(sideRight);
						if (row != owner.getCursor()) {
							owner.selectKey(row);
						}
						event.stop();
						return;
					}
					owner.selectKey(row);
					if (getTapCount() >= 2) {
						owner.setKeyAssignMode(row);
					}
				}
			});
		}

		void syncInactiveState() {
			this.selected = false;
			this.waitingGlobal = false;
			this.physicallyPressed = false;
			this.pressAnim = 0f;

			nameLabel.setText(abbreviateDeckKeyLabel(safe(owner.getKeyLabel(row)), compactCap, tight, owner.getModeIndex()));
			bindLabel.setVisible(true);
			bindLabel.setText(compactBindingSummaryForSide(row, compactCap, tight, sideRight));

			final boolean isBlackCap = (kind == KeycapKind.BLACK || kind == KeycapKind.POPN_TOP);
			if (isBlackCap) {
				setBackground(theme.keyBlackIdle);
				nameLabel.setColor(theme.cKeyBlackInk);
				bindLabel.setColor(theme.cKeyBlackInk);
			} else {
				setBackground(theme.keyWhiteIdle);
				nameLabel.setColor(theme.cKeyWhiteInk);
				bindLabel.setColor(theme.cKeyWhiteInk);
			}
			getColor().a = 1f;
		}

		void syncState(boolean selected, boolean waitingGlobal, boolean pressed, float dt) {
			this.selected = selected;
			this.waitingGlobal = waitingGlobal;
			this.physicallyPressed = pressed;

			// 3. Tactile Key Press animation (45ms depress, 100ms release)
			if (reducedMotion) {
				pressAnim = pressed ? 1f : 0f;
			} else if (pressed) {
				pressAnim = Math.min(1f, pressAnim + dt / KEY_PRESS_DUR);
			} else {
				pressAnim = Math.max(0f, pressAnim - dt / KEY_RELEASE_DUR);
			}

			final String keyName = abbreviateDeckKeyLabel(safe(owner.getKeyLabel(row)), compactCap, tight, owner.getModeIndex());
			nameLabel.setText(keyName);

			final boolean isTargetWaiting = selected && waitingGlobal;
			// Always preserve the existing binding text (dimmed during waiting, never replaced with long localized text)
			final boolean hideUltraNarrowBind = tight
					&& kind != KeycapKind.SYSTEM && kind != KeycapKind.SCRATCH
					&& getWidth() > 0.5f && getWidth() < 24f;
			bindLabel.setVisible(!hideUltraNarrowBind);
			if (!hideUltraNarrowBind) {
				bindLabel.setText(compactBindingSummary(row, compactCap, tight));
			}

			// SEL / WAIT micro-pill on deck keycaps (collapses cleanly to 0px when not selected)
			if (badgePill != null && badgeLabel != null && badgePillCell != null) {
				final boolean wantBadge = selected && (!tight || getWidth() <= 0.5f || getWidth() >= 26f);
				if (wantBadge) {
					if (isTargetWaiting) {
						badgePill.setBackground(theme.tagInverted);
						badgeLabel.setStyle(theme.invertedMicroBold);
						badgeLabel.setText("WAIT");
					} else {
						badgePill.setBackground(theme.tagSelBadge);
						badgeLabel.setStyle(theme.selBadgeMicroBold);
						badgeLabel.setText("SEL");
					}
				}
				if (wantBadge != badgeShown) {
					badgeShown = wantBadge;
					badgePill.setVisible(wantBadge);
					if (wantBadge) {
						badgePillCell.width(Value.prefWidth).height(Value.prefHeight).padBottom(tight ? 1f : 2f);
					} else {
						badgePillCell.width(0f).height(0f).padBottom(0f);
					}
					badgePill.invalidateHierarchy();
				}
			}

			// Visual state styling (uses white-base dyn* LabelStyles so setColor renders true RGB!)
			final boolean flashActive = selected && assignFlashTimer > 0f;
			final boolean pressedInvert = pressAnim > 0.25f;
			final boolean isBlackCap = (kind == KeycapKind.BLACK || kind == KeycapKind.POPN_TOP);

			if (pressedInvert || flashActive) {
				setBackground(theme.keyPressedInvertBg);
				nameLabel.setColor(theme.cInvertedInk);
				bindLabel.setColor(theme.cInvertedInk);
			} else if (isTargetWaiting) {
				setBackground(theme.keyWaitingBg);
				nameLabel.setColor(theme.cInk);
				bindLabel.setColor(theme.cMuted);
			} else if (selected) {
				setBackground(theme.keySelectedBg);
				nameLabel.setColor(theme.cSelectedInk);
				bindLabel.setColor(theme.cSelectedInk);
			} else if (isBlackCap) {
				setBackground(theme.keyBlackIdle);
				nameLabel.setColor(theme.cKeyBlackInk);
				bindLabel.setColor(theme.cKeyBlackInk);
			} else {
				setBackground(theme.keyWhiteIdle);
				nameLabel.setColor(theme.cKeyWhiteInk);
				bindLabel.setColor(theme.cKeyWhiteInk);
			}

			// Waiting protection dimming: 0.56 in Theme C (readable on paper), 0.42 in Theme A
			final float targetAlpha = (waitingGlobal && !selected) ? waitingDimAlpha() : 1f;
			getColor().a = targetAlpha;
		}

		@Override
		public void draw(Batch batch, float parentAlpha) {
			// Strictly visual-only offsets (2px press depress + conflict shake): zero hitbox shift!
			final float savedX = getX();
			final float savedY = getY();
			final float dx = (selected ? currentShakeOffsetX : 0f);
			final float dy = -KEY_DEPRESS_PX * pressAnim;
			if (dx != 0f || dy != 0f) {
				setPosition(savedX + dx, savedY + dy);
				super.draw(batch, parentAlpha);
				setPosition(savedX, savedY);
			} else {
				super.draw(batch, parentAlpha);
			}
		}
	}

	// =========================================================================
	// Procedural Asymmetric Rotating Turntable Widget
	// =========================================================================

	private final class TurntableWidget extends Widget {
		private final int fScrRow;
		private final int rScrRow;
		private final int playerSide;
		private final String sideTag;
		private final boolean compact;
		private final boolean tight;
		private final boolean activeHalf;
		private final boolean sideRight;

		private float angleDeg;
		private float angularVelocityDeg;
		private boolean activeFocus;
		private boolean waitingGlobal;

		TurntableWidget(int fScrRow, int rScrRow, int playerSide, String sideTag,
				boolean compact, boolean tight, boolean activeHalf, boolean sideRight) {
			this.fScrRow = fScrRow;
			this.rScrRow = rScrRow;
			this.playerSide = playerSide;
			this.sideTag = sideTag;
			this.compact = compact;
			this.tight = tight;
			this.activeHalf = activeHalf;
			this.sideRight = sideRight;
			setTouchable(Touchable.enabled);
			addListener(new ClickListener() {
				@Override
				public void clicked(InputEvent event, float x, float y) {
					if (isBusy()) return;
					if (!activeHalf) {
						owner.setEditingRightSide(sideRight);
						event.stop();
						return;
					}
					final int nextRow = (owner.getCursor() == fScrRow) ? rScrRow : fScrRow;
					owner.selectKey(nextRow);
					if (getTapCount() >= 2) {
						owner.setKeyAssignMode(nextRow);
					}
				}
			});
		}

		void syncState(int cursorRow, boolean waitingGlobal, float dt) {
			this.activeFocus = (cursorRow == fScrRow || cursorRow == rScrRow);
			this.waitingGlobal = waitingGlobal;

			final int liveDir = owner.getScratchLiveDirection(playerSide);
			if (reducedMotion) {
				if (liveDir != 0) {
					angleDeg = (angleDeg - liveDir * 15f) % 360f;
				}
				angularVelocityDeg = 0f;
			} else {
				if (liveDir != 0) {
					// CW = negative LibGDX angle, CCW = positive
					final float targetVel = -liveDir * 240f;
					angularVelocityDeg = lerp(angularVelocityDeg, targetVel, Math.min(1f, dt * 16f));
				} else {
					angularVelocityDeg *= Math.max(0f, 1f - dt * 10f);
					if (Math.abs(angularVelocityDeg) < 2f) {
						angularVelocityDeg = 0f;
					}
				}
				angleDeg = (angleDeg + angularVelocityDeg * dt) % 360f;
			}

			getColor().a = (waitingGlobal && !activeFocus) ? waitingDimAlpha() : 1f;
		}

		@Override
		public void draw(Batch batch, float parentAlpha) {
			validate();
			final float alpha = getColor().a * parentAlpha;
			if (alpha <= 0.005f) return;

			final float x = getX();
			final float y = getY();
			final float w = getWidth();
			final float h = getHeight();
			final float sz = Math.min(w, h);
			final float ox = x + (w - sz) * 0.5f;
			final float oy = y + (h - sz) * 0.5f;

			final Color prev = batch.getColor();
			final float pr = prev.r, pg = prev.g, pb = prev.b, pa = prev.a;

			final Color tint = activeFocus ? theme.cPlatterActiveTint : theme.cPlatterTint;
			final float platterAlpha = alpha * (activeFocus ? 1.0f : 0.72f);
			batch.setColor(tint.r, tint.g, tint.b, platterAlpha);

			final TextureRegion reg = theme.platterRegion.getRegion();
			batch.draw(reg, ox, oy, sz * 0.5f, sz * 0.5f, sz, sz, 1f, 1f, angleDeg);

			batch.setColor(pr, pg, pb, pa);
		}
	}

	// =========================================================================
	// Device Slot Card (Vertical in Theme A / Horizontal in Theme C)
	// =========================================================================

	private final class SlotCard extends Table {
		final int slot;
		private final boolean horizontal;
		private final Label titleLabel;
		private final Label subtitleLabel;
		private final Label valueLabel;
		private boolean capturingThisSlot;
		private boolean hasConflictThisSlot;

		SlotCard(int slot, boolean horizontal, boolean dense, boolean compact, boolean tight) {
			this.slot = slot;
			this.horizontal = horizontal;
			setName("KC6_SLOT_" + slot);
			setTouchable(Touchable.enabled);
			setBackground(theme.cardSlotIdle);
			final float padV = tight ? 2f : (dense ? 3f : (compact ? 6f : 8f));
			final float padH = tight ? 5f : (dense ? 8f : 10f);
			pad(padV, padH, padV, padH);

			titleLabel = new Label(slotDisplayName(slot, tight), tight || dense ? theme.dynMicroBold : theme.dynSmallBold);
			titleLabel.setColor(theme.cInk);
			titleLabel.setEllipsis(true);
			subtitleLabel = new Label(slotSubtitle(slot), theme.dynMicro);
			subtitleLabel.setColor(theme.cMuted);
			subtitleLabel.setEllipsis(true);
			valueLabel = new Label("", tight ? theme.dynMicroBold : (dense ? theme.dynSmallBold : theme.dynBodyBold));
			valueLabel.setColor(theme.cInk);
			valueLabel.setEllipsis(true);

			if (horizontal) {
				// Theme C bottom strip: compact 2-line architectural card (omit subtitle at 640x480 so title never clips)
				if (tight) {
					add(titleLabel).left().growX().minWidth(0f).prefWidth(0f).padBottom(1f).row();
				} else {
					final Table top = new Table();
					top.add(titleLabel).left().growX().minWidth(0f).prefWidth(0f).padRight(4f);
					top.add(subtitleLabel).right();
					add(top).growX().minWidth(0f).prefWidth(0f).padBottom(4f).row();
				}
				valueLabel.setAlignment(Align.left);
				add(valueLabel).left().growX().minWidth(0f).prefWidth(0f);
			} else if (dense) {
				// Dense Theme A inspector (1280x720 w/ Ctrl2 or 640x480): crisp 1-line card for zero cutoff
				add(titleLabel).left().growX().minWidth(0f).prefWidth(0f).padRight(tight ? 4f : 8f);
				valueLabel.setAlignment(Align.right);
				if (tight) {
					add(valueLabel).right().minWidth(44f).prefWidth(0f);
				} else {
					add(valueLabel).right().minWidth(104f);
				}
			} else {
				// Theme A right inspector: left title+subtitle, right bold key badge
				final Table leftCol = new Table();
				leftCol.add(titleLabel).left().growX().minWidth(0f).prefWidth(0f).row();
				leftCol.add(subtitleLabel).left().growX().minWidth(0f).prefWidth(0f);
				add(leftCol).left().growX().minWidth(0f).prefWidth(0f).padRight(8f);
				valueLabel.setAlignment(Align.right);
				add(valueLabel).right().minWidth(104f);
			}

			addListener(new ClickListener() {
				@Override
				public void clicked(InputEvent event, float x, float y) {
					if (isBusy() || !owner.isSlotAvailable(slot)) return;
					owner.startSlotAssign(slot);
				}
			});
		}

		void syncState(boolean waitingKey, boolean selectingDev, int captureSlot, KeyConfiguration.BindingConflict conflict) {
			final boolean available = owner.isSlotAvailable(slot);
			this.capturingThisSlot = waitingKey && (captureSlot < 0 || captureSlot == slot);
			this.hasConflictThisSlot = !waitingKey && conflict != null && conflict.slot == slot;

			subtitleLabel.setText(slotSubtitle(slot));
			titleLabel.setColor(hasConflictThisSlot ? theme.cConflictInk : theme.cInk);
			subtitleLabel.setColor(hasConflictThisSlot ? theme.cConflictInk : theme.cMuted);

			if (capturingThisSlot) {
				valueLabel.setText(MenuI18n.t("kc6.listening"));
				valueLabel.setColor(theme.cInk);
				setBackground(theme.cardSlotActive);
			} else if (hasConflictThisSlot) {
				valueLabel.setText(formatSlotValue(owner.getSlotText(slot)));
				valueLabel.setColor(theme.cConflictInk);
				setBackground(theme.cardConflict);
			} else {
				final String raw = safe(owner.getSlotText(slot)).trim();
				final boolean empty = isUnassignedText(raw);
				valueLabel.setText(empty ? MenuI18n.t("kc6.unassigned") : raw);
				valueLabel.setColor(empty ? theme.cMuted : theme.cInk);
				setBackground(theme.cardSlotIdle);
			}

			// Dim non-capturing slots while waiting for a specific slot
			final boolean dimSlot = (waitingKey && !capturingThisSlot) || selectingDev || !available;
			getColor().a = dimSlot ? waitingDimAlpha() : 1f;
		}

		@Override
		public void draw(Batch batch, float parentAlpha) {
			final float savedX = getX();
			final float shake = hasConflictThisSlot ? currentShakeOffsetX : 0f;
			if (shake != 0f) {
				setX(savedX + shake);
				super.draw(batch, parentAlpha);
				setX(savedX);
			} else {
				super.draw(batch, parentAlpha);
			}
			// Animated dashed border on actively capturing slot card
			if (capturingThisSlot) {
				theme.drawDashedRect(batch, getX(), getY(), getWidth(), getHeight(),
						2f, 6f, 4f, waitingPhase * 28f,
						theme.cWaitingBorder, computeWaitingPulseAlpha() * parentAlpha);
			} else if (assignFlashTimer > 0f) {
				final float flashAlpha = (assignFlashTimer / RESULT_FEEDBACK_DUR) * 0.85f * parentAlpha;
				theme.drawSolidFrame(batch, getX(), getY(), getWidth(), getHeight(),
						2f, theme.cInk, flashAlpha);
			}
		}
	}

	// =========================================================================
	// List Row & Shortcut Row In-Place Updaters
	// =========================================================================

	private final class ListRowWidgets {
		final int row;
		final Table rowTable;
		final Label keyLabel;
		final Label[] slotLabels;

		ListRowWidgets(int row, Table rowTable, Label keyLabel, Label[] slotLabels) {
			this.row = row;
			this.rowTable = rowTable;
			this.keyLabel = keyLabel;
			this.slotLabels = slotLabels;
		}

		void syncState(int cursorRow, boolean waitingGlobal, int captureSlot) {
			final boolean selected = (row == cursorRow);
			final boolean isTargetWaiting = selected && waitingGlobal;
			rowTable.setBackground(selected ? theme.cardSlotActive : theme.bgTransparent);
			rowTable.getColor().a = (waitingGlobal && !selected) ? waitingDimAlpha() : 1f;

			keyLabel.setText(safe(owner.getKeyLabel(row)));
			keyLabel.setColor(selected ? theme.cInk : theme.cSecondary);

			for (int slot = 0; slot < slotLabels.length; slot++) {
				final Label lbl = slotLabels[slot];
				if (lbl == null) continue;
				if (isTargetWaiting && (captureSlot < 0 || captureSlot == slot)) {
					lbl.setText(MenuI18n.t("kc6.listening"));
					lbl.setColor(theme.cInk);
				} else {
					final String raw = safe(owner.getKeyText(row, slot));
					final boolean empty = raw.isEmpty() || "---".equals(raw);
					lbl.setText(empty ? "---" : raw);
					lbl.setColor(empty ? theme.cMuted : theme.cInk);
				}
			}
		}
	}

	private final class ShortcutRowWidgets {
		final int index;
		final Table rowTable;
		final Label actionLabel;
		final Label bindingLabel;
		final Label scopeLabel;

		ShortcutRowWidgets(int index, Table rowTable, Label actionLabel, Label bindingLabel, Label scopeLabel) {
			this.index = index;
			this.rowTable = rowTable;
			this.actionLabel = actionLabel;
			this.bindingLabel = bindingLabel;
			this.scopeLabel = scopeLabel;
		}

		void syncState(int cursorIdx, boolean capturing) {
			final boolean selected = (index == cursorIdx);
			rowTable.setBackground(selected ? theme.cardSlotActive : theme.bgTransparent);
			rowTable.getColor().a = (capturing && !selected) ? waitingDimAlpha() : 1f;

			actionLabel.setText(safe(owner.getShortcutLabelAt(index)));
			bindingLabel.setText(selected && capturing
					? MenuI18n.t("kc6.listening")
					: safe(owner.getShortcutBindingAt(index)));
			scopeLabel.setText(safe(owner.getShortcutScopeAt(index)));
		}
	}

	// =========================================================================
	// Visual-Only Directional Sliding Content Table (Zero Hitbox Shift)
	// =========================================================================

	private final class SlidingContentTable extends Table {
		@Override
		public void draw(Batch batch, float parentAlpha) {
			if (currentContentSlideX != 0f) {
				final float savedX = getX();
				setX(savedX + currentContentSlideX);
				super.draw(batch, parentAlpha);
				setX(savedX);
			} else {
				super.draw(batch, parentAlpha);
			}
		}
	}

	// =========================================================================
	// Gliding Focus Frame Overlay (Zero Hitbox Interference)
	// =========================================================================

	private final class FocusFrameOverlay extends Widget {
		@Override
		public void draw(Batch batch, float parentAlpha) {
			if (!focusRectInitialized || listView || owner.isEditingShortcuts()) {
				return;
			}
			if (focusCurW <= 2f || focusCurH <= 2f) {
				return;
			}
			final float x = focusCurX + currentShakeOffsetX;
			final float y = focusCurY;
			final float w = focusCurW;
			final float h = focusCurH;
			final boolean waiting = owner.isWaitingInput() || owner.isSelectingDevice();

			// Clip focus border strictly inside 48K ScrollPane bounds when focusing scrolled keys.
			// Flush batch BEFORE clipBegin so buffered footer glyphs from rootTable are never clipped!
			final boolean clipTo48 = deck48ScrollPane != null && owner.getCursor() < owner.getKeyCount() - 3;
			if (clipTo48) {
				clipVec.set(0f, 0f);
				deck48ScrollPane.localToStageCoordinates(clipVec);
				batch.flush();
				if (clipBegin(clipVec.x, clipVec.y, deck48ScrollPane.getWidth(), deck48ScrollPane.getHeight())) {
					try {
						drawFocusRect(batch, x, y, w, h, waiting, parentAlpha);
						batch.flush();
					} finally {
						clipEnd();
					}
				}
			} else {
				drawFocusRect(batch, x, y, w, h, waiting, parentAlpha);
			}
		}

		private void drawFocusRect(Batch batch, float x, float y, float w, float h, boolean waiting, float parentAlpha) {
			if (waiting) {
				theme.drawDashedRect(batch, x - 2f, y - 2f, w + 4f, h + 4f,
						2f, 7f, 4f, waitingPhase * 28f,
						theme.cWaitingBorder, computeWaitingPulseAlpha() * parentAlpha);
			} else {
				final KeyConfiguration.BindingConflict conflict = owner.findBindingConflict(owner.getCursor());
				final Color frameColor = conflict != null ? theme.cConflictBorder : theme.cSelectedBorder;
				theme.drawSolidFrame(batch, x - 2f, y - 2f, w + 4f, h + 4f,
						2f, frameColor, 0.92f * parentAlpha);
			}
		}
	}

	// =========================================================================
	// UI Helpers & Text Formatters
	// =========================================================================

	private TextButton makeSmallButton(String text, String name, TextButton.TextButtonStyle style, Runnable action) {
		final TextButton btn = new TextButton(text, style);
		btn.setName(name);
		btn.getLabel().setEllipsis(true);
		btn.getLabelCell().minWidth(0f).growX();
		btn.addListener(new ChangeListener() {
			@Override
			public void changed(ChangeEvent event, Actor actor) {
				action.run();
			}
		});
		return btn;
	}

	private TextButton makeToolButton(String text, String name, TextButton.TextButtonStyle style, float padH, Runnable action) {
		final TextButton btn = makeSmallButton(text, name, style, action);
		btn.pad(0f, padH, 0f, padH);
		return btn;
	}

	private Image hairline() {
		return new Image(theme.bgHairline);
	}

	private Label mutedMicro(String text) {
		final Label lbl = new Label(text, theme.dynMicroBold);
		lbl.setColor(theme.cSecondary);
		lbl.setEllipsis(true);
		return lbl;
	}

	private String formatArenaModeName() {
		return switch (owner.getModeIndex()) {
			case 0 -> owner.isEditingRightSide() ? "5K (2P)" : "5K (1P)";
			case 1 -> owner.isEditingRightSide() ? "SP (2P)" : "SP (1P)";
			case 2 -> "9K";
			case 3 -> "10K";
			case 4 -> "DP";
			case 5 -> owner.isEditingRightSide() ? "24K (2P)" : "24K (1P)";
			case 6 -> "48K";
			default -> owner.getModeName();
		};
	}

	private String formatTopModeName(boolean tight) {
		return formatArenaModeName();
	}

	private static String formatMusicSelectInputName(String raw) {
		final String s = safe(raw).trim();
		if ("7 KEYS".equals(s)) {
			return "SP";
		}
		if ("9 KEYS".equals(s)) {
			return "9K";
		}
		if ("14 KEYS".equals(s)) {
			return "DP";
		}
		return safe(raw);
	}

	private String slotDisplayName(int slot, boolean tight) {
		String full = switch (slot) {
			case KeyConfiguration.SLOT_KEYBOARD -> MenuI18n.t("kc6.slot.keyboard");
			case KeyConfiguration.SLOT_CONTROLLER1 -> MenuI18n.t("kc6.slot.ctrl1");
			case KeyConfiguration.SLOT_CONTROLLER2 -> MenuI18n.t("kc6.slot.ctrl2");
			case KeyConfiguration.SLOT_MIDI -> MenuI18n.t("kc6.slot.midi");
			default -> "";
		};
		if (!tight) {
			return full;
		}
		final int slash = full.indexOf(" / ");
		if (slash > 0) {
			full = full.substring(0, slash).trim();
		}
		if ("Keyboard".equalsIgnoreCase(full)) {
			return "KB";
		}
		if ("Controller 1".equalsIgnoreCase(full)) {
			return "Ctrl 1";
		}
		if ("Controller 2".equalsIgnoreCase(full)) {
			return "Ctrl 2";
		}
		return full;
	}

	private String slotSubtitle(int slot) {
		return switch (slot) {
			case KeyConfiguration.SLOT_KEYBOARD -> MenuI18n.t("kc6.slot.keyboardSub");
			case KeyConfiguration.SLOT_CONTROLLER1 -> {
				final String name = safe(owner.getControllerName(0));
				yield name.isEmpty() ? MenuI18n.t("kc6.unassigned") : name;
			}
			case KeyConfiguration.SLOT_CONTROLLER2 -> {
				final String name = safe(owner.getControllerName(1));
				yield name.isEmpty() ? MenuI18n.t("kc6.unassigned") : name;
			}
			case KeyConfiguration.SLOT_MIDI -> MenuI18n.t("kc6.slot.midiSub");
			default -> "";
		};
	}

	private String compactBindingSummary(int row, boolean compactCap, boolean tightCap) {
		return compactBindingSummaryForSide(row, compactCap, tightCap, owner.isEditingRightSide());
	}

	private String compactBindingSummaryForSide(int row, boolean compactCap, boolean tightCap, boolean rightSide) {
		// Prefer keyboard binding; fall back to Controller 1, Controller 2, MIDI
		String chosen = "";
		for (int slot : ALL_SLOTS) {
			if (slot == KeyConfiguration.SLOT_CONTROLLER2 && !owner.hasController2()) {
				continue;
			}
			final String val = safe(owner.getKeyTextForSide(row, slot, rightSide)).trim();
			if (!isUnassignedText(val)) {
				chosen = val;
				break;
			}
		}
		if (chosen.isEmpty()) {
			return "\u2014";
		}
		if (compactCap) {
			final String upper = chosen.toUpperCase(Locale.ROOT);
			if (upper.startsWith("NOTE ")) {
				final String noteNum = chosen.substring(5).trim();
				return tightCap ? noteNum : ("N" + noteNum);
			}
			if (upper.contains("PITCH")) {
				if (upper.endsWith("+") || upper.endsWith("UP")) {
					return tightCap ? "P+" : "PB+";
				}
				if (upper.endsWith("-") || upper.endsWith("DOWN")) {
					return tightCap ? "P-" : "PB-";
				}
			}
			if (tightCap) {
				if ("L-SHIFT".equals(upper)) return "LS";
				if ("L-CTRL".equals(upper)) return "LC";
				if ("R-SHIFT".equals(upper)) return "RS";
				if ("R-CTRL".equals(upper)) return "RC";
			}
		}
		return chosen;
	}

	private static boolean isUnassignedText(String s) {
		return s.isEmpty() || "---".equals(s) || "Unknown".equalsIgnoreCase(s);
	}

	private String formatSlotValue(String raw) {
		final String s = safe(raw).trim();
		return isUnassignedText(s) ? MenuI18n.t("kc6.unassigned") : s;
	}

	private static String abbreviateDeckKeyLabel(String rawLabel, boolean compactCap, boolean tightCap, int modeIndex) {
		if (rawLabel.isEmpty()) {
			return rawLabel;
		}
		String label = rawLabel;
		if (label.startsWith("1P-") || label.startsWith("2P-")) {
			label = label.substring(3);
		}
		if (tightCap) {
			if (modeIndex == 6 && label.length() == 3 && label.charAt(1) == '#' && Character.isDigit(label.charAt(2))) {
				return label.substring(0, 2);
			}
			if (label.endsWith(" KEY") && label.length() == 5 && Character.isDigit(label.charAt(0))) {
				return label.substring(0, 1);
			}
			if ("FUNCTION".equals(label)) {
				return "FUNC";
			}
			if ("F-SCR".equals(label)) {
				return "FS";
			}
			if ("R-SCR".equals(label)) {
				return "RS";
			}
			if ("WHEEL-UP".equals(label)) {
				return "WU";
			}
			if ("WHEEL-DOWN".equals(label)) {
				return "WD";
			}
		} else {
			if ("WHEEL-UP".equals(label)) {
				return compactCap ? "WU" : "W-UP";
			}
			if ("WHEEL-DOWN".equals(label)) {
				return compactCap ? "WD" : "W-DN";
			}
		}
		if (label.startsWith("BUTTON ") && label.length() == 8 && Character.isDigit(label.charAt(7))) {
			return "B" + label.substring(7);
		}
		return label;
	}

	private static String safe(String s) {
		return s == null ? "" : s;
	}
}
