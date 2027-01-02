package bms.player.beatoraja.menu;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.NinePatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.utils.BaseDrawable;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.scenes.scene2d.utils.NinePatchDrawable;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Disposable;

/**
 * Shared Scene2D palette, typography and dual procedural texture atlases supporting
 * Rice IR Dark Monochrome A (Obsidian Minimal) and Light Paper Ink C themes at 1x/2x/3x HiDPI scale:
 * <ul>
 *   <li>{@code uiAtlas}: non-mipmapped {@code (1024*S)x(512*S)} {@code Linear} texture for razor-sharp
 *       anti-aliased rounded borders, shadows, keycaps, dot-grid, and circles.</li>
 *   <li>{@code iconAtlas}: mipmapped {@code 1024x512} {@code MipMapLinearLinear} texture for 3x
 *       {@link Symbol} icons, neutral monochrome waveform, and hairline accent strip.</li>
 * </ul>
 */
final class MenuTheme implements Disposable {

	enum PaletteMode {
		DARK,
		LIGHT
	}

	// Legacy static constants aligned to Obsidian Dark Monochrome A (zero cyan/blue).
	static final Color INK = Color.valueOf("111214"),
			TEXT = Color.valueOf("F0EFEA"),
			SOFT = Color.valueOf("A09E97"),
			MUTED = Color.valueOf("74736E"),
			MINT = Color.valueOf("F2F1EC"),
			COBALT = Color.valueOf("D8D6CF"),
			PINK = Color.valueOf("E5533D"),
			GOLD = Color.valueOf("D9911E"),
			OUTLINE = Color.valueOf("2B2D32"),
			SURFACE = Color.valueOf("111214"),
			SIDEBAR = Color.valueOf("17181B"),
			SUBTLE = Color.valueOf("1C1D21"),
			ROW_BG = Color.valueOf("1C1D21"),
			ACTIVE = Color.valueOf("24262B"),
			RULE = Color.valueOf("2B2D32");

	enum Symbol {
		PLAY, RETRY, STOP, MIXER, LAYERS, PRESET, USER, POWER, BACK, NEXT,
		CLOSE, GRIP, SOUND, KEYS, SYSTEM, HOME, RANDOM, RESET, LOCK, LIBRARY,
		PLUG, FLIP, SUN, MOON,
		SPEED, COVER_TOP, COVER_LIFT, COVER_HIDDEN, JUDGE_TIMING, OVERRIDE_LAYER,
		CHEVRON_DOWN, PIN, DRAWER_COLLAPSE, DRAWER_EXPAND
	}

	// Base logical atlas layout constants (uiAtlas is scaled by atlasScale S in 1..3; iconAtlas stays 1024x512)
	// Space after the first ten symbols. A pin state shares the atlas without changing Symbol ordinals.
	private static final int PIN_FILLED_X = 10 * 72, PIN_FILLED_Y = 48;
	private static final int ATLAS_W = 1024;
	private static final int ATLAS_H = 512;
	private static final int BORDER_R4_X = 732, BORDER_R4_Y = 4, BORDER_R4_SZ = 13;
	private static final int BORDER_R6_X = 752, BORDER_R6_Y = 4, BORDER_R6_SZ = 17;
	private static final int BORDER_R8_X = 776, BORDER_R8_Y = 4, BORDER_R8_SZ = 21;
	private static final int BORDER_R10_X = 804, BORDER_R10_Y = 4, BORDER_R10_SZ = 25;
	private static final int BORDER_R12_X = 836, BORDER_R12_Y = 4, BORDER_R12_SZ = 29;
	private static final int BORDER_R5_X = 872, BORDER_R5_Y = 4, BORDER_R5_SZ = 15;
	private static final int LOCK_RIM_R6_X = 894, LOCK_RIM_R6_Y = 4, LOCK_RIM_R6_SZ = 21;
	private static final int KEY_LIP_R6_X = 922, KEY_LIP_R6_Y = 4, KEY_LIP_R6_SZ = 21;
	private static final int CARD_SHADOW_X = 732, CARD_SHADOW_Y = 48, CARD_SHADOW_SZ = 36;
	private static final int SLANT_X = 732, SLANT_Y = 96, SLANT_W = 76, SLANT_H = 36;
	private static final int DOT_GRID_X = 740, DOT_GRID_Y = 200, DOT_GRID_W = 220, DOT_GRID_H = 110;
	private static final int CIRCLE_X = 4, CIRCLE_Y = 324, CIRCLE_SZ = 24;
	private static final int TURNTABLE_X = 4, TURNTABLE_Y = 356, TURNTABLE_SZ = 68;
	private static final int TURNTABLE_PAT_X = 132, TURNTABLE_PAT_Y = 356, TURNTABLE_PAT_SZ = 68;
	private static final int SHARP_BORDER_X = 108, SHARP_BORDER_Y = 356, SHARP_BORDER_SZ = 16;
	private static final int ROUND_LEFT_R9_X = 4, ROUND_LEFT_R9_Y = 52, ROUND_SIDE_R9_SZ = 21;
	private static final int ROUND_RIGHT_R9_X = 32, ROUND_RIGHT_R9_Y = 52;
	private static final int CORNER_GRIP_X = 64, CORNER_GRIP_Y = 52, CORNER_GRIP_SZ = 14;

	final PaletteMode mode;
	final int atlasScale;
	final Color cText, cSoft, cMuted, cAccent, cOnAccent, cGold, cDanger, cRule;
	final Color cSurface, cSidebar, cCard, cKeyWell, cRow, cControl, cHover, cDim;
	final Color cKeyLockRim, cKeyBlackRim, cKeyWhiteFill, cKeyWhiteInk, cKeyBlackFill, cKeyBlackInk;
	final Color cInvalidBg;

	// Stitch E/F extended palette tokens
	final Color cPanelSoft, cKeyWellBorder, cBorderStrong, cBtnBorder;
	final Color cAccentBright, cAccentSoft, cYellowDot;
	final Color cTeal, cTealSoft, cAmberSoft, cDangerSoft;
	final Color cDevKeyboard, cDevCtrl1, cDevCtrl2, cDevMidi;
	final Color cKeyWhiteBorder, cKeyBlackBottomLip;
	final Color cKeyWhiteDisabledInk, cKeyBlackDisabledInk, cKeyScratchDisabledInk, cKeyDisabledIcon;

	final BitmapFont body, headline, small;
	final BitmapFont bodyBold, smallBold;
	BitmapFont latin;

	BitmapFont rowFont(String text) {
		if (latin != null && text != null && text.chars().allMatch(c -> c >= 32 && c <= 126)) return latin;
		return body;
	}
	final Label.LabelStyle title, normal, emphasis, secondary, faint, accent, hint, error;
	final Label.LabelStyle teal, kicker, onAccentSmall, whiteKey, blackKey;
	final TextButton.TextButtonStyle action, primary, primarySmall, quiet, danger, link, focusAction;
	final TextButton.TextButtonStyle navIdle, navActive, navDanger;
	final TextButton.TextButtonStyle navIdleCompact, navActiveCompact, navDangerCompact;
	final TextButton.TextButtonStyle miniIconBtn;
	final TextButton.TextButtonStyle segmentedItem, segmentedItemActive;
	final TextButton.TextButtonStyle focusRow, focusRowCompact, leaveRow, focusedLeave;
	final TextButton.TextButtonStyle tbModeIdle, tbModeActive, tbFlipBtn;
	final TextButton.TextButtonStyle keyWhite, keyWhiteSelected, keyWhiteLocked;
	final TextButton.TextButtonStyle keyBlue, keyBlueSelected, keyBlueLocked;
	final TextButton.TextButtonStyle keyScratch, keyScratchSelected, keyScratchLocked;
	final TextButton.TextButtonStyle[] keyPopn;
	final TextButton.TextButtonStyle keySelected, keyLocked;

	final ScrollPane.ScrollPaneStyle scroll;
	final TextureRegionDrawable solid, circle, turntable, turntablePattern, dotGrid, resizeCornerGrip;
	final Drawable panel, rim, shadow, section, row, selected, banner, keycap;
	final Drawable sidebarBg, cardBg, cardBorder, accentStripV, topAccent;
	final Drawable dividerDrawable, dimDrawable, transparentDrawable;
	final Drawable subCardBg, hairlineBg, pillBarBg, shellFrame, shellBorderOverlay;
	final Drawable capsuleBg, capsuleOk, capsuleWarn, capsuleDanger;
	final Drawable tagKicker, tagNeutral, tagLive, tagNext, tagRestart;
	final Drawable alertIdle, alertWarn, alertError, alertAccent;
	final Drawable pillTrackOff, pillTrackOn, pillTrackDisabled;
	final Drawable sliderTrack, sliderFill, sliderFillWarn, segmentedBg;
	final Drawable numInputIdle, numInputHover, numInputFocused;
	final Drawable keyWellBg, keyCodeBox, keyCodeBoxInvalid;
	final Drawable keyWhitePad, keyBlackPad, keyWhiteLockedPad, keyBlackLockedPad;
	final Drawable keyWhiteDisabledPad, keyBlackDisabledPad;
	final Drawable keyScratchPad, keyScratchLockedPad, keyScratchSwapPad, keyScratchDisabledPad;
	final Drawable keyBlankWhite, keyBlankBlack, keyDropSlot;
	final Drawable kcConflictBar, kcConflictTile, kcOccupiedTile, kcTurntableDisc;
	final Drawable kcPressedWhitePad, kcPressedBlackPad, kcPressedScratchPad, kcPressedUtilityPad;

	private final Texture uiAtlas;
	private final Texture iconAtlas;
	private final boolean ownsResources;

	MenuTheme(BitmapFont body, BitmapFont headline, BitmapFont small) {
		this(body, headline, small, null, null, PaletteMode.DARK, 1f, null, null, null, true);
	}

	MenuTheme(BitmapFont body, BitmapFont headline, BitmapFont small, PaletteMode mode) {
		this(body, headline, small, null, null, mode, 1f, null, null, null, true);
	}

	MenuTheme(BitmapFont body, BitmapFont headline, BitmapFont small, PaletteMode mode, float rasterScale) {
		this(body, headline, small, null, null, mode, rasterScale, null, null, null, true);
	}

	MenuTheme(
			BitmapFont body,
			BitmapFont headline,
			BitmapFont small,
			BitmapFont bodyBold,
			BitmapFont smallBold,
			PaletteMode mode,
			float rasterScale) {
		this(body, headline, small, bodyBold, smallBold, mode, rasterScale, null, null, null, true);
	}

	/** The public SkinSettingsPanel constructor can still borrow its original one-pixel drawable. */
	MenuTheme(BitmapFont body, BitmapFont headline, BitmapFont small, TextureRegionDrawable borrowed) {
		this(body, headline, small, null, null, PaletteMode.DARK, 1f, borrowed, null, null, false);
	}

	/** Creates a secondary theme sharing the primary theme's GPU atlases, scale, and fonts (never double-disposes). */
	static MenuTheme withSharedAtlas(MenuTheme primary, PaletteMode mode) {
		MenuTheme shared = new MenuTheme(
				primary.body, primary.headline, primary.small,
				primary.bodyBold, primary.smallBold,
				mode != null ? mode : PaletteMode.DARK,
				primary.atlasScale,
				primary.uiAtlas == null ? primary.solid : null,
				primary.uiAtlas,
				primary.iconAtlas,
				false);
		shared.latin = primary.latin;
		return shared;
	}

	static int computeAtlasScale(float rasterScale) {
		if (!Float.isFinite(rasterScale)) {
			return 1;
		}
		return Math.max(1, Math.min(3, (int) Math.ceil(rasterScale - 0.05f)));
	}

	private MenuTheme(
			BitmapFont body,
			BitmapFont headline,
			BitmapFont small,
			BitmapFont bodyBold,
			BitmapFont smallBold,
			PaletteMode mode,
			float rasterScale,
			TextureRegionDrawable borrowed,
			Texture sharedUiAtlas,
			Texture sharedIconAtlas,
			boolean ownsResources) {
		this.mode = mode != null ? mode : PaletteMode.DARK;
		this.atlasScale = computeAtlasScale(rasterScale);
		this.body = body;
		this.headline = headline;
		this.small = small;
		this.bodyBold = bodyBold != null ? bodyBold : body;
		this.smallBold = smallBold != null ? smallBold : small;
		this.ownsResources = ownsResources;

		final boolean light = this.mode == PaletteMode.LIGHT;
		// Rice IR Precision Monochrome: Dark Monochrome A (Obsidian) & Light Paper Ink C (zero cyan/blue)
		cSurface = Color.valueOf(light ? "F6F4EF" : "111214F5");
		cSidebar = Color.valueOf(light ? "FFFFFF" : "17181B");
		cCard = Color.valueOf(light ? "FFFFFF" : "1C1D21");
		cPanelSoft = Color.valueOf(light ? "EFEDE7" : "17181B");
		cKeyWell = Color.valueOf(light ? "E5E1D8" : "0E0F12");
		cKeyWellBorder = Color.valueOf(light ? "CFCBC0" : "2B2D32");
		cRule = Color.valueOf(light ? "DDD9D0" : "2B2D32");
		cBorderStrong = Color.valueOf(light ? "8A877F" : "5E5D58");
		cBtnBorder = Color.valueOf(light ? "C8C4B9" : "3A3C42");
		cRow = Color.valueOf(light ? "FFFFFF" : "1C1D21");
		cControl = Color.valueOf(light ? "EFEDE7" : "24262B");
		cHover = Color.valueOf(light ? "E4E1D8" : "2E3036");
		cAccent = Color.valueOf(light ? "2658C5" : "F2F1EC");
		cAccentBright = Color.valueOf(light ? "2658C5" : "F2F1EC");
		cAccentSoft = light ? Color.valueOf("E5EBFA") : rgba(242, 241, 236, 0.11f);
		cOnAccent = Color.valueOf(light ? "FAF9F6" : "121316");
		cText = Color.valueOf(light ? "181816" : "F0EFEA");
		cSoft = Color.valueOf(light ? "4F4D47" : "B8B6AE");
		cMuted = Color.valueOf(light ? "65625A" : "94928B");
		cGold = Color.valueOf(light ? "B45309" : "D9911E");
		cYellowDot = Color.valueOf(light ? "B45309" : "D9911E");
		cTeal = Color.valueOf(light ? "165332" : "63C27A");
		cTealSoft = Color.valueOf(light ? "E8F5ED" : "132D1E");
		cAmberSoft = Color.valueOf(light ? "FDF4E3" : "33240C");
		cDanger = Color.valueOf(light ? "B91C1C" : "E5533D");
		cDangerSoft = Color.valueOf(light ? "FDECE9" : "361814");
		cDevKeyboard = Color.valueOf(light ? "181816" : "F2F1EC");
		cDevCtrl1 = Color.valueOf(light ? "165332" : "2D8A56");
		cDevCtrl2 = Color.valueOf(light ? "B45309" : "D9911E");
		cDevMidi = Color.valueOf(light ? "8B3A52" : "C06C84");
		cInvalidBg = cDangerSoft.cpy();
		cKeyWhiteFill = Color.valueOf(light ? "FFFFFF" : "EAE8E1");
		cKeyWhiteInk = Color.valueOf(light ? "181816" : "121316");
		cKeyWhiteBorder = Color.valueOf(light ? "C4BFB4" : "C4C1B8");
		cKeyBlackFill = Color.valueOf(light ? "262624" : "24262B");
		cKeyBlackInk = Color.valueOf(light ? "FAF9F6" : "F0EFEA");
		cKeyBlackRim = Color.valueOf(light ? "181816" : "3A3C42");
		cKeyBlackBottomLip = Color.valueOf(light ? "11110F" : "111214");
		cKeyLockRim = Color.valueOf(light ? "181816" : "F2F1EC");
		cKeyWhiteDisabledInk = Color.valueOf(light ? "85827A" : "8A8882");
		cKeyBlackDisabledInk = Color.valueOf(light ? "DFDCD4" : "5E5D58");
		cKeyScratchDisabledInk = Color.valueOf(light ? "E8E5DE" : "8A8882");
		cKeyDisabledIcon = Color.valueOf(light ? "85827A" : "5E5D58");
		cDim = Color.valueOf(light ? "18181648" : "090A0C88");

		if (sharedUiAtlas != null || sharedIconAtlas != null) {
			this.uiAtlas = sharedUiAtlas;
			this.iconAtlas = sharedIconAtlas;
		} else if (borrowed == null) {
			this.uiAtlas = makeUiAtlas(this.atlasScale);
			this.iconAtlas = makeIconAtlas();
		} else {
			this.uiAtlas = null;
			this.iconAtlas = null;
		}

		final int s = this.atlasScale;
		solid = borrowed != null ? borrowed
				: new TextureRegionDrawable(new TextureRegion(uiAtlas, (16 * 42 + 17) * s, 19 * s, 1, 1));
		if (uiAtlas == null) {
			circle = solid;
			turntable = circle;
			turntablePattern = circle;
			dotGrid = solid;
			resizeCornerGrip = solid;
		} else {
			circle = new TextureRegionDrawable(new TextureRegion(
					uiAtlas, CIRCLE_X * s, CIRCLE_Y * s, CIRCLE_SZ * s, CIRCLE_SZ * s));
			circle.setMinWidth(CIRCLE_SZ);
			circle.setMinHeight(CIRCLE_SZ);
			turntable = new TextureRegionDrawable(new TextureRegion(
					uiAtlas, TURNTABLE_X * s, TURNTABLE_Y * s, TURNTABLE_SZ * s, TURNTABLE_SZ * s));
			turntable.setMinWidth(TURNTABLE_SZ);
			turntable.setMinHeight(TURNTABLE_SZ);
			turntablePattern = new TextureRegionDrawable(new TextureRegion(
					uiAtlas, TURNTABLE_PAT_X * s, TURNTABLE_PAT_Y * s, TURNTABLE_PAT_SZ * s, TURNTABLE_PAT_SZ * s));
			turntablePattern.setMinWidth(TURNTABLE_PAT_SZ);
			turntablePattern.setMinHeight(TURNTABLE_PAT_SZ);
			dotGrid = new TextureRegionDrawable(new TextureRegion(
					uiAtlas, DOT_GRID_X * s, DOT_GRID_Y * s, DOT_GRID_W * s, DOT_GRID_H * s));
			dotGrid.setMinWidth(DOT_GRID_W);
			dotGrid.setMinHeight(DOT_GRID_H);
			resizeCornerGrip = new TextureRegionDrawable(new TextureRegion(
					uiAtlas, CORNER_GRIP_X * s, CORNER_GRIP_Y * s, CORNER_GRIP_SZ * s, CORNER_GRIP_SZ * s));
			resizeCornerGrip.setMinWidth(CORNER_GRIP_SZ);
			resizeCornerGrip.setMinHeight(CORNER_GRIP_SZ);
		}
		topAccent = iconAtlas == null ? solid.tint(cAccent)
				: new TextureRegionDrawable(new TextureRegion(iconAtlas, 4, 312, 460, 4));

		title = new Label.LabelStyle(headline, cText);
		normal = new Label.LabelStyle(body, cText);
		emphasis = new Label.LabelStyle(this.bodyBold, cText);
		secondary = new Label.LabelStyle(small, cSoft);
		faint = new Label.LabelStyle(small, cMuted);
		accent = new Label.LabelStyle(small, cAccent);
		hint = new Label.LabelStyle(small, cGold);
		error = new Label.LabelStyle(small, cDanger);
		teal = new Label.LabelStyle(small, cTeal);
		kicker = new Label.LabelStyle(small, cSoft);
		onAccentSmall = new Label.LabelStyle(small, cOnAccent);
		whiteKey = new Label.LabelStyle(this.bodyBold, cKeyWhiteInk);
		blackKey = new Label.LabelStyle(this.bodyBold, cKeyBlackInk);

		final Color disabledFill = Color.valueOf(light ? "EAE7DF" : "17181B");
		final Color disabledInk = Color.valueOf(light ? "9B988F" : "5E5D58");
		final Color downFill = Color.valueOf(light ? "DCD8CE" : "141518");
		final Color accentHover = Color.valueOf(light ? "214EAB" : "FFFFFF");
		final Color accentDown = Color.valueOf(light ? "1B408E" : "DCDAD2");
		final Color dangerHover = Color.valueOf(light ? "FADBD5" : "471F1A");
		final Color dangerDown = Color.valueOf(light ? "F5C3B9" : "592620");
		final Color clear = Color.valueOf("00000000");

		// Obsidian Minimal / Paper Ink anti-aliased rounded surfaces, hairline cards & semantic capsules
		panel = solid.tint(cSurface);
		rim = solid.tint(cRule);
		shadow = round(10, light ? rgba(24, 24, 22, 0.12f) : rgba(0, 0, 0, 0.42f));
		sidebarBg = roundSide(9, cSidebar, true, false);
		shellFrame = solid.tint(clear);
		shellBorderOverlay = roundedBordered(10, rgba(0, 0, 0, 0f), cRule);
		cardBg = cardWithShadow(10, cCard, cRule);
		cardBorder = solid.tint(cRule);
		section = cardWithShadow(10, cCard, cRule);
		subCardBg = roundedBordered(6, cPanelSoft, cRule);
		hairlineBg = solid.tint(cRule);
		dividerDrawable = solid.tint(cRule);
		dimDrawable = solid.tint(cDim);
		transparentDrawable = solid.tint(clear);
		// Flat clean setting rows; subtle neutral tint on selection
		row = transparentDrawable;
		selected = round(5, cAccentSoft);
		banner = roundedBordered(6, cAmberSoft, cGold);
		keycap = roundedBordered(4, cControl, cRule);
		accentStripV = solid.tint(cAccent);

		pillBarBg = transparentDrawable;
		// Radius <= 6 keeps NinePatch top+bottom cap height strictly below pill height (zero seam)
		capsuleBg = roundedBordered(5, cControl, cRule);
		capsuleOk = round(6, cTealSoft);
		capsuleWarn = round(6, cAmberSoft);
		capsuleDanger = round(6, cDangerSoft);

		tagKicker = roundedBordered(4, cControl, cRule);
		tagNeutral = round(4, cControl);
		tagLive = round(4, cTealSoft);
		tagNext = roundedBordered(4, cControl, cRule);
		tagRestart = round(4, cAmberSoft);

		alertIdle = roundedBordered(6, cPanelSoft, cRule);
		alertWarn = roundedBordered(6, cAmberSoft, cGold);
		alertError = roundedBordered(6, cDangerSoft, cDanger);
		alertAccent = roundedBordered(6, cControl, cBorderStrong);

		// ToggleSwitch track height is 20px -> r=8 keeps cap height 18px <= 20px (zero overlap)
		pillTrackOff = round(8, Color.valueOf(light ? "D5D1C7" : "2B2D32"));
		pillTrackOn = round(8, cAccentBright);
		pillTrackDisabled = round(8, disabledFill);
		sliderTrack = solid.tint(Color.valueOf(light ? "CAC7BE" : "3B3B3C"));
		sliderFill = solid.tint(cAccentBright);
		sliderFillWarn = solid.tint(cGold);
		segmentedBg = roundedBordered(6, cPanelSoft, cRule);

		// Click-to-type numeric input pill states
		numInputIdle = transparentDrawable;
		numInputHover = roundedBordered(5, cCard, cBorderStrong);
		numInputFocused = roundedThickBordered(cCard, cAccentBright);

		keyWellBg = roundedBordered(6, cKeyWell, cKeyWellBorder);
		keyCodeBox = roundedBordered(5, cControl, cBorderStrong);
		keyCodeBoxInvalid = roundedBordered(5, cDangerSoft, cDanger);

		// Primary buttons: crisp inverted monochrome fill (r=5)
		primary = solidRoundedButton(this.bodyBold, 5, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);
		primarySmall = solidRoundedButton(this.smallBold, 5, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);

		// Ordinary controls: crisp r=5 rounded buttons with delicate 1px hairline border
		action = roundedButton(body, 5, cControl, cHover, downFill, cBtnBorder, disabledFill, cText, cText, disabledInk);
		quiet = roundedButton(small, 5, cControl, cHover, downFill, cBtnBorder, disabledFill, cText, cText, disabledInk);
		miniIconBtn = roundedButton(small, 5, clear, cHover, downFill, clear, clear, cSoft, cText, disabledInk);
		danger = roundedButton(small, 5, cDangerSoft, dangerHover, dangerDown, Color.valueOf(light ? "F3C6BE" : "6E2C23"), disabledFill, cDanger, cDanger, disabledInk);
		focusAction = roundedButton(small, 5, cHover, cHover, downFill, cBorderStrong, disabledFill, cText, cText, disabledInk);
		link = roundedButton(small, 5, clear, cHover, downFill, clear, clear, cSoft, cText, disabledInk);

		final Color navIdleInk = light ? Color.valueOf("3A3935") : cSoft;
		navIdle = roundedButton(body, 5, clear, cHover, downFill, clear, clear, navIdleInk, cText, disabledInk);
		navDanger = roundedButton(body, 5, clear, dangerHover, dangerDown, clear, clear, cDanger, cDanger, disabledInk);
		navIdleCompact = roundedButton(small, 5, clear, cHover, downFill, clear, clear, navIdleInk, cText, disabledInk);
		navDangerCompact = roundedButton(small, 5, clear, dangerHover, dangerDown, clear, clear, cDanger, cDanger, disabledInk);

		segmentedItem = roundedButton(small, 4, clear, cHover, downFill, clear, clear, cSoft, cText, disabledInk);
		tbModeIdle = roundedButton(small, 5, cControl, cHover, downFill, cBtnBorder, disabledFill, cText, cText, disabledInk);
		tbFlipBtn = roundedButton(small, 5, cControl, cHover, downFill, cBtnBorder, disabledFill, cText, cText, disabledInk);
		tbFlipBtn.disabled = roundedBordered(5,
				Color.valueOf(light ? "EAE7DF" : "17181B"),
				Color.valueOf(light ? "D5D1C7" : "2B2D32"));

		focusRow = roundedButton(body, 5, cHover, cHover, downFill, cBorderStrong, disabledFill, cText, cText, disabledInk);
		focusRowCompact = roundedButton(small, 5, cHover, cHover, downFill, cBorderStrong, disabledFill, cText, cText, disabledInk);
		leaveRow = roundedButton(body, 5, cDangerSoft, dangerHover, dangerDown, clear, disabledFill, cDanger, cDanger, disabledInk);
		focusedLeave = roundedButton(body, 5, dangerHover, dangerHover, dangerDown, cDanger, disabledFill, cDanger, cDanger, disabledInk);

		// Inverted monochrome active navigation & segmented tabs (ZERO slanted cyan pills!)
		navActive = solidRoundedButton(this.bodyBold, 0, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);
		navActiveCompact = solidRoundedButton(this.smallBold, 0, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);
		tbModeActive = solidRoundedButton(this.smallBold, 5, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);
		segmentedItemActive = solidRoundedButton(this.smallBold, 4, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);

		// Piano keycaps: r=6 rounded with 1px rim + 3px darker bottom lip + 2px lock ring when locked
		keyWhitePad = keycapDrawable(cKeyWhiteFill, cKeyWhiteBorder, cKeyWhiteBorder, false);
		keyBlackPad = keycapDrawable(cKeyBlackFill, cKeyBlackRim, cKeyBlackBottomLip, false);
		keyWhiteLockedPad = keycapDrawable(cKeyWhiteFill, cKeyLockRim, cKeyWhiteBorder, true);
		keyBlackLockedPad = keycapDrawable(cKeyBlackFill, cKeyLockRim, cKeyBlackBottomLip, true);
		keyWhiteDisabledPad = keycapDrawable(
				Color.valueOf(light ? "E6E3DA" : "34363C"),
				Color.valueOf(light ? "CFCBC0" : "45474F"),
				Color.valueOf(light ? "C0BBB0" : "24262B"),
				false);
		keyBlackDisabledPad = keycapDrawable(
				Color.valueOf(light ? "B3AEA3" : "1B1C20"),
				Color.valueOf(light ? "9E998E" : "2B2D32"),
				Color.valueOf(light ? "8F8A7F" : "141518"),
				false);
		final Color scDisc = Color.valueOf("B82538");
		final Color scRing = Color.valueOf(light ? "9F1D2E" : "E5533D");
		keyScratchPad = scratchKeycapDrawable(scDisc, scRing, false);
		keyScratchLockedPad = scratchKeycapDrawable(scDisc, cKeyLockRim, true);
		keyScratchSwapPad = scratchKeycapDrawable(scDisc, cGold, true);
		keyScratchDisabledPad = scratchKeycapDrawable(
				Color.valueOf(light ? "A39E93" : "32343A"),
				Color.valueOf(light ? "8A857B" : "45474F"),
				false);
		keyBlankWhite = keycapDrawable(cKeyWhiteFill, cKeyWhiteBorder, cKeyWhiteBorder, false);
		keyBlankBlack = keycapDrawable(cKeyBlackFill, cKeyBlackRim, cKeyBlackBottomLip, false);
		keyDropSlot = roundedBordered(6, cAccentSoft, cBorderStrong);
		kcConflictBar = roundedBordered(6, cDangerSoft, cDanger);
		kcConflictTile = keycapDrawable(cDangerSoft, cDanger,
				Color.valueOf(light ? "991B1B" : "9E2A1C"), true);
		kcOccupiedTile = keycapDrawable(cAmberSoft, cGold,
				Color.valueOf(light ? "92400E" : "9A6412"), true);
		kcTurntableDisc = scratchKeycapDrawable(
				Color.valueOf(light ? "262624" : "15161A"),
				cAccentBright, true);
		kcPressedWhitePad = keycapDrawable(
				Color.valueOf(light ? "DFDCD4" : "E6E4DC"),
				cAccentBright,
				cBorderStrong, true);
		kcPressedBlackPad = keycapDrawable(
				Color.valueOf(light ? "B45309" : "D9911E"),
				cGold,
				Color.valueOf(light ? "92400E" : "9A6412"), true);
		kcPressedScratchPad = roundedThickBordered(cAmberSoft, cGold);
		kcPressedUtilityPad = roundedThickBordered(cHover, cAccentBright);

		// Legacy key styles preserved for compatibility
		keyWhite = keycapButton(small, cKeyWhiteFill, Color.WHITE, Color.valueOf("E6E3DA"), cKeyWhiteBorder, cKeyWhiteInk);
		keyWhiteSelected = keycapButton(small, cKeyWhiteFill, Color.WHITE, cKeyWhiteFill, cGold, cKeyWhiteInk);
		keyWhiteLocked = keycapButton(small, cKeyWhiteFill, Color.WHITE, cKeyWhiteFill, cKeyLockRim, cKeyWhiteInk);
		keyBlue = keycapButton(small, cKeyBlackFill, Color.valueOf("32343A"), Color.valueOf("1B1C20"), cKeyBlackRim, cKeyBlackInk);
		keyBlueSelected = keycapButton(small, cKeyBlackFill, Color.valueOf("32343A"), cKeyBlackFill, cGold, cKeyBlackInk);
		keyBlueLocked = keycapButton(small, cKeyBlackFill, Color.valueOf("32343A"), cKeyBlackFill, cKeyLockRim, cKeyBlackInk);
		keyScratch = singleDrawableButton(small, keyScratchPad, Color.WHITE);
		keyScratchSelected = singleDrawableButton(small, keyScratchSwapPad, Color.WHITE);
		keyScratchLocked = singleDrawableButton(small, keyScratchLockedPad, Color.WHITE);
		keyPopn = new TextButton.TextButtonStyle[] {
				keycapButton(small, Color.valueOf("F6F4EF"), Color.WHITE, Color.valueOf("DFDCD4"), cKeyWhiteBorder, Color.valueOf("181816")),
				keycapButton(small, Color.valueOf("EAB308"), Color.valueOf("FACC15"), Color.valueOf("CA8A04"), Color.valueOf("A16207"), Color.valueOf("181816")),
				keycapButton(small, Color.valueOf("2D8A56"), Color.valueOf("3AA66A"), Color.valueOf("216A41"), Color.valueOf("165332"), Color.WHITE),
				keycapButton(small, Color.valueOf("2563EB"), Color.valueOf("3B82F6"), Color.valueOf("1D4ED8"), Color.valueOf("1E40AF"), Color.WHITE),
				keycapButton(small, Color.valueOf("DC2626"), Color.valueOf("EF4444"), Color.valueOf("B91C1C"), Color.valueOf("991B1B"), Color.WHITE)
		};
		keySelected = keyWhiteSelected;
		keyLocked = keyWhiteLocked;

		final Drawable track = round(3, Color.valueOf(light ? "EAE7DF" : "141518"));
		final Drawable knob = round(3, Color.valueOf(light ? "A6A298" : "45474F"));
		track.setMinWidth(6f);
		knob.setMinWidth(6f);
		knob.setMinHeight(28f);
		scroll = new ScrollPane.ScrollPaneStyle(null, null, null, track, knob);
	}

	private static Color rgba(int r, int g, int b, float a) {
		return new Color(r / 255f, g / 255f, b / 255f, a);
	}

	TextButton.TextButtonStyle button(BitmapFont font, String up, String hover, String down, Color color) {
		return roundedButton(font, 5, Color.valueOf(up), Color.valueOf(hover), Color.valueOf(down),
				cBtnBorder, Color.valueOf(mode == PaletteMode.LIGHT ? "EAE7DF" : "17181B"), color, color, cMuted);
	}

	TextButton.TextButtonStyle buttonRadius(BitmapFont font, int radius, String up, String hover, String down, Color color) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		s.up = round(radius, Color.valueOf(up));
		s.over = round(radius, Color.valueOf(hover));
		s.down = round(radius, Color.valueOf(down));
		s.disabled = round(radius, Color.valueOf(mode == PaletteMode.LIGHT ? "EAE7DF" : "17181B"));
		s.font = font;
		s.fontColor = color;
		s.disabledFontColor = cMuted;
		return s;
	}

	private TextButton.TextButtonStyle solidRoundedButton(
			BitmapFont font, int radius,
			Color up, Color over, Color down, Color disabled,
			Color ink, Color disabledInk) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		s.up = round(radius, up);
		s.over = round(radius, over);
		s.down = round(radius, down);
		s.disabled = round(radius, disabled);
		s.font = font;
		s.fontColor = ink;
		s.overFontColor = ink;
		s.downFontColor = ink;
		s.disabledFontColor = disabledInk;
		return s;
	}

	private TextButton.TextButtonStyle roundedButton(
			BitmapFont font, int radius,
			Color up, Color over, Color down, Color border, Color disabled,
			Color ink, Color overInk, Color disabledInk) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		final boolean hasBorder = border != null && border.a > 0.01f;
		s.up = hasBorder ? roundedBordered(radius, up, border) : (up.a > 0.01f ? round(radius, up) : transparentDrawable);
		s.over = hasBorder ? roundedBordered(radius, over, border) : (over.a > 0.01f ? round(radius, over) : transparentDrawable);
		s.down = hasBorder ? roundedBordered(radius, down, border) : (down.a > 0.01f ? round(radius, down) : transparentDrawable);
		s.disabled = hasBorder ? roundedBordered(radius, disabled, cRule) : (disabled.a > 0.01f ? round(radius, disabled) : transparentDrawable);
		s.font = font;
		s.fontColor = ink;
		s.overFontColor = overInk;
		s.downFontColor = overInk;
		s.disabledFontColor = disabledInk;
		return s;
	}

	private TextButton.TextButtonStyle slantedButton(
			BitmapFont font,
			Color up, Color over, Color down, Color disabled,
			Color ink, Color disabledInk) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		s.up = slanted(up);
		s.over = slanted(over);
		s.down = slanted(down);
		s.disabled = slanted(disabled);
		s.font = font;
		s.fontColor = ink;
		s.overFontColor = ink;
		s.downFontColor = ink;
		s.disabledFontColor = disabledInk;
		return s;
	}

	private TextButton.TextButtonStyle keycapButton(
			BitmapFont font, Color up, Color over, Color down, Color border, Color ink) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		s.up = keycapDrawable(up, border, false);
		s.over = keycapDrawable(over, border, false);
		s.down = keycapDrawable(down, border, false);
		s.disabled = keycapDrawable(up, border, false);
		s.font = font;
		s.fontColor = ink;
		s.disabledFontColor = cMuted;
		return s;
	}

	private TextButton.TextButtonStyle singleDrawableButton(BitmapFont font, Drawable drawable, Color ink) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		s.up = drawable;
		s.over = drawable;
		s.down = drawable;
		s.disabled = drawable;
		s.font = font;
		s.fontColor = ink;
		s.disabledFontColor = cMuted;
		return s;
	}

	private NinePatchDrawable scaledPatchDrawable(
			int x, int y, int w, int h,
			int left, int right, int top, int bottom,
			Color color) {
		final int s = atlasScale;
		final NinePatch patch = new NinePatch(
				new TextureRegion(uiAtlas, x * s, y * s, w * s, h * s),
				left * s, right * s, top * s, bottom * s);
		if (s > 1) {
			patch.scale(1f / s, 1f / s);
		}
		patch.setColor(color);
		patch.setPadding(0f, 0f, 0f, 0f);
		final NinePatchDrawable out = new NinePatchDrawable(patch);
		out.setMinWidth(0f);
		out.setMinHeight(0f);
		return out;
	}

	Drawable scratchKeycapDrawable(Color discColor, Color ringColor, boolean thickRim) {
		if (uiAtlas == null) {
			return solid.tint(discColor);
		}
		return new TurntableKeycapDrawable(circle.getRegion(), discColor, ringColor, thickRim);
	}

	Drawable sharpBordered(Color fill, Color border) {
		if (uiAtlas == null) {
			return solid.tint(fill);
		}
		final Drawable fillDraw = solid.tint(fill);
		final NinePatchDrawable borderDraw = scaledPatchDrawable(
				SHARP_BORDER_X, SHARP_BORDER_Y, SHARP_BORDER_SZ, SHARP_BORDER_SZ,
				2, 2, 2, 2, border);
		return new LayeredDrawable(fillDraw, borderDraw);
	}

	/**
	 * Anti-aliased rounded fill + crisp 1px rounded border for radii 4, 5, 6, 8, 10, 12.
	 */
	Drawable roundedBordered(int radius, Color fill, Color border) {
		final boolean transparentFill = fill == null || fill.a <= 0.005f;
		final Drawable fillDraw = transparentFill
				? (transparentDrawable != null ? transparentDrawable : solid.tint(Color.CLEAR))
				: round(radius, fill);
		if (uiAtlas == null || border == null || border.a <= 0.005f) {
			return fillDraw;
		}
		final int rx, ry, sz, split;
		if (radius <= 4) {
			rx = BORDER_R4_X; ry = BORDER_R4_Y; sz = BORDER_R4_SZ; split = 5;
		} else if (radius == 5) {
			rx = BORDER_R5_X; ry = BORDER_R5_Y; sz = BORDER_R5_SZ; split = 6;
		} else if (radius <= 6) {
			rx = BORDER_R6_X; ry = BORDER_R6_Y; sz = BORDER_R6_SZ; split = 7;
		} else if (radius <= 8) {
			rx = BORDER_R8_X; ry = BORDER_R8_Y; sz = BORDER_R8_SZ; split = 9;
		} else if (radius <= 10) {
			rx = BORDER_R10_X; ry = BORDER_R10_Y; sz = BORDER_R10_SZ; split = 11;
		} else {
			rx = BORDER_R12_X; ry = BORDER_R12_Y; sz = BORDER_R12_SZ; split = 13;
		}
		final NinePatchDrawable borderDraw = scaledPatchDrawable(rx, ry, sz, sz, split, split, split, split, border);
		return transparentFill ? borderDraw : new LayeredDrawable(fillDraw, borderDraw);
	}

	/**
	 * Anti-aliased r=6 rounded fill + crisp 2px focus/lock border (reusing {@code LOCK_RIM_R6}).
	 */
	Drawable roundedThickBordered(Color fill, Color border) {
		final Drawable fillDraw = round(6, fill);
		if (uiAtlas == null || border == null || border.a <= 0.005f) {
			return fillDraw;
		}
		final NinePatchDrawable borderDraw = scaledPatchDrawable(
				LOCK_RIM_R6_X, LOCK_RIM_R6_Y, LOCK_RIM_R6_SZ, LOCK_RIM_R6_SZ,
				8, 8, 8, 8, border);
		return new LayeredDrawable(fillDraw, borderDraw);
	}

	/**
	 * Elevated rounded card surface with subtle soft drop shadow behind it (zero layout offset).
	 */
	Drawable cardWithShadow(int radius, Color fill, Color border) {
		final Drawable card = roundedBordered(radius, fill, border);
		if (uiAtlas == null) {
			return card;
		}
		final boolean light = mode == PaletteMode.LIGHT;
		final Color shadowColor = light ? rgba(24, 24, 22, 0.05f) : rgba(0, 0, 0, 0.26f);
		final NinePatchDrawable shadowDraw = scaledPatchDrawable(
				CARD_SHADOW_X, CARD_SHADOW_Y, CARD_SHADOW_SZ, CARD_SHADOW_SZ,
				15, 15, 15, 15, shadowColor);
		return new ShadowedCardDrawable(shadowDraw, card);
	}

	Drawable keycapDrawable(Color fill, Color border, boolean thickBorder) {
		return keycapDrawable(fill, border, border, thickBorder);
	}

	/**
	 * Tactile r=6 rounded piano keycap with crisp 3px darker bottom lip + 1px rim (or 2px lock ring).
	 */
	Drawable keycapDrawable(Color fill, Color border, Color bottomLip, boolean thickBorder) {
		final Drawable fillDraw = round(6, fill);
		if (uiAtlas == null) {
			return fillDraw;
		}
		final NinePatchDrawable lipDraw = scaledPatchDrawable(
				KEY_LIP_R6_X, KEY_LIP_R6_Y, KEY_LIP_R6_SZ, KEY_LIP_R6_SZ,
				7, 7, 7, 7, bottomLip != null ? bottomLip : border);

		final int rimX = thickBorder ? LOCK_RIM_R6_X : BORDER_R6_X;
		final int rimY = thickBorder ? LOCK_RIM_R6_Y : BORDER_R6_Y;
		final int rimSz = thickBorder ? LOCK_RIM_R6_SZ : BORDER_R6_SZ;
		final int rimSplit = thickBorder ? 8 : 7;
		final NinePatchDrawable rimDraw = scaledPatchDrawable(
				rimX, rimY, rimSz, rimSz, rimSplit, rimSplit, rimSplit, rimSplit, border);

		return new TriLayerDrawable(fillDraw, lipDraw, rimDraw);
	}

	/**
	 * Anti-aliased 10-degree slanted parallelogram pill with 3px corner rounding and
	 * safe 10px logical horizontal padding baked in so letters NEVER clip against slanted edges.
	 */
	Drawable slanted(Color color) {
		if (uiAtlas == null) {
			final Drawable d = solid.tint(color);
			d.setLeftWidth(10f);
			d.setRightWidth(10f);
			d.setMinWidth(0f);
			d.setMinHeight(0f);
			return d;
		}
		final int s = atlasScale;
		final NinePatch patch = new NinePatch(
				new TextureRegion(uiAtlas, SLANT_X * s, SLANT_Y * s, SLANT_W * s, SLANT_H * s),
				12 * s, 12 * s, 5 * s, 5 * s);
		if (s > 1) {
			patch.scale(1f / s, 1f / s);
		}
		patch.setColor(color);
		patch.setPadding(10f, 10f, 0f, 0f);
		final NinePatchDrawable out = new NinePatchDrawable(patch);
		out.setLeftWidth(10f);
		out.setRightWidth(10f);
		out.setTopHeight(0f);
		out.setBottomHeight(0f);
		out.setMinWidth(0f);
		out.setMinHeight(0f);
		return out;
	}

	Drawable round(int radius, Color color) {
		if (radius <= 0 || uiAtlas == null) return solid.tint(color);
		final int clampedR = Math.max(3, Math.min(16, radius));
		final int size = clampedR * 2 + 3;
		final int split = clampedR + 1;
		return scaledPatchDrawable(clampedR * 42, 2, size, size, split, split, split, split, color);
	}

	/**
	 * Rounded-fill NinePatch rounding ONLY the selected vertical side(s) while keeping the opposite
	 * edge strictly 90-degree square (e.g. {@code sidebarBg} with {@code r=9} left corners inside
	 * the {@code r=10} outer shell).
	 */
	Drawable roundSide(int radius, Color color, boolean roundLeft, boolean roundRight) {
		if (roundLeft && roundRight) {
			return round(radius, color);
		}
		if (!roundLeft && !roundRight) {
			return solid.tint(color);
		}
		if (uiAtlas == null) {
			return solid.tint(color);
		}
		if (roundLeft) {
			return scaledPatchDrawable(ROUND_LEFT_R9_X, ROUND_LEFT_R9_Y, ROUND_SIDE_R9_SZ, ROUND_SIDE_R9_SZ,
					10, 2, 10, 10, color);
		}
		return scaledPatchDrawable(ROUND_RIGHT_R9_X, ROUND_RIGHT_R9_Y, ROUND_SIDE_R9_SZ, ROUND_SIDE_R9_SZ,
				2, 10, 10, 10, color);
	}

	private static int iconAtlasX(int index) {
		return index < 20 ? (index % 10) * 72 : (index - 20) * 72;
	}

	private static int iconAtlasY(int index) {
		return index < 20 ? (48 + (index / 10) * 72) : 432;
	}

	Image icon(Symbol symbol, Color tint) {
		return iconAt(iconAtlasX(symbol.ordinal()), iconAtlasY(symbol.ordinal()), tint);
	}

	Image filledPin(Color tint) {
		return iconAt(PIN_FILLED_X, PIN_FILLED_Y, tint);
	}

	private Image iconAt(int x, int y, Color tint) {
		if (iconAtlas == null) return new Image();
		Image icon = new Image(new TextureRegion(iconAtlas, x, y, 72, 72));
		icon.setColor(tint);
		icon.setTouchable(Touchable.disabled);
		return icon;
	}

	Image dot(Color tint) {
		Image img = new Image(circle);
		if (tint != null) {
			img.setColor(tint);
		}
		img.setTouchable(Touchable.disabled);
		return img;
	}

	TextureRegion iconRegion(Symbol symbol) {
		if (iconAtlas == null) return solid.getRegion();
		int index = symbol.ordinal();
		return new TextureRegion(iconAtlas, iconAtlasX(index), iconAtlasY(index), 72, 72);
	}

	Image waveform() {
		Image image = iconAtlas == null ? new Image() : new Image(new TextureRegion(iconAtlas, 0, 200, 460, 100));
		image.setTouchable(Touchable.disabled);
		return image;
	}

	/** Ready-to-place top-right dot-grid accent tinted to the active Paper Ink / Obsidian Monochrome palette. */
	Image dotGridImage() {
		Image image = uiAtlas == null ? new Image() : new Image(dotGrid);
		image.setColor(mode == PaletteMode.LIGHT ? new Color(1f, 1f, 1f, 0.42f) : new Color(1f, 1f, 1f, 0.24f));
		image.setTouchable(Touchable.disabled);
		return image;
	}

	static Label truncate(String text, Label.LabelStyle style) {
		Label label = new Label(text, style);
		label.setEllipsis(true);
		return label;
	}

	Table badge(String text, Label.LabelStyle style, Drawable surface) {
		Table badge = new Table();
		badge.setBackground(surface);
		badge.pad(3, 8, 3, 8);
		badge.add(truncate(text, style)).minWidth(0f).growX();
		badge.setTouchable(Touchable.disabled);
		return badge;
	}

	Table solidBadge(String text, Label.LabelStyle style, Drawable surface) {
		Table badge = new Table();
		badge.setBackground(surface);
		badge.pad(2f, 6f, 2f, 6f);
		badge.add(new Label(text, style));
		badge.setTouchable(Touchable.disabled);
		return badge;
	}

	private static final class LayeredDrawable extends BaseDrawable {
		private final Drawable base;
		private final Drawable overlay;

		LayeredDrawable(Drawable base, Drawable overlay) {
			this.base = base;
			this.overlay = overlay;
			setMinWidth(0f);
			setMinHeight(0f);
		}

		@Override
		public void draw(Batch batch, float x, float y, float width, float height) {
			base.draw(batch, x, y, width, height);
			overlay.draw(batch, x, y, width, height);
		}
	}

	private static final class TriLayerDrawable extends BaseDrawable {
		private final Drawable base;
		private final Drawable mid;
		private final Drawable top;

		TriLayerDrawable(Drawable base, Drawable mid, Drawable top) {
			this.base = base;
			this.mid = mid;
			this.top = top;
			setMinWidth(0f);
			setMinHeight(0f);
		}

		@Override
		public void draw(Batch batch, float x, float y, float width, float height) {
			base.draw(batch, x, y, width, height);
			mid.draw(batch, x, y, width, height);
			top.draw(batch, x, y, width, height);
		}
	}

	/** Paints a subtle soft drop shadow cleanly behind a rounded card without altering layout bounds. */
	private static final class ShadowedCardDrawable extends BaseDrawable {
		private final Drawable shadowDraw;
		private final Drawable cardDraw;

		ShadowedCardDrawable(Drawable shadowDraw, Drawable cardDraw) {
			this.shadowDraw = shadowDraw;
			this.cardDraw = cardDraw;
			setMinWidth(0f);
			setMinHeight(0f);
		}

		@Override
		public void draw(Batch batch, float x, float y, float width, float height) {
			// LibGDX Y-up: shift shadow 2px down and 3px outward for soft elevation halo
			shadowDraw.draw(batch, x - 3f, y - 5f, width + 6f, height + 6f);
			cardDraw.draw(batch, x, y, width, height);
		}
	}

	/**
	 * Dedicated turntable/scratch keycap composed purely from existing shared-atlas circle regions:
	 * pure clean circular disc with crisp circular rim (zero rectangular outer box, zero groove lines).
	 */
	private static final class TurntableKeycapDrawable extends BaseDrawable {
		private final TextureRegion circleRegion;
		private final Color discColor;
		private final Color ringColor;
		private final boolean thickRim;

		TurntableKeycapDrawable(
				TextureRegion circleRegion,
				Color discColor,
				Color ringColor,
				boolean thickRim) {
			this.circleRegion = circleRegion;
			this.discColor = new Color(discColor);
			this.ringColor = new Color(ringColor);
			this.thickRim = thickRim;
			setMinWidth(0f);
			setMinHeight(0f);
		}

		@Override
		public void draw(Batch batch, float x, float y, float width, float height) {
			final Color prev = batch.getColor();
			final float pr = prev.r, pg = prev.g, pb = prev.b, pa = prev.a;

			final float minDim = Math.min(width, height);
			final float ringSize = Math.max(10f, minDim - 1f);
			final float rimThickness = thickRim ? 5f : 3f;
			final float discSize = Math.max(6f, ringSize - rimThickness);
			final float cx = x + width * 0.5f;
			final float cy = y + height * 0.5f;

			// 1. Crisp circular rim
			batch.setColor(ringColor.r, ringColor.g, ringColor.b, ringColor.a * pa);
			batch.draw(circleRegion, cx - ringSize * 0.5f, cy - ringSize * 0.5f, ringSize, ringSize);

			// 2. Clean flat circular disc fill
			batch.setColor(discColor.r, discColor.g, discColor.b, discColor.a * pa);
			batch.draw(circleRegion, cx - discSize * 0.5f, cy - discSize * 0.5f, discSize, discSize);

			batch.setColor(pr, pg, pb, pa);
		}
	}

	/**
	 * Builds the non-mipmapped HiDPI UI primitives atlas at {@code (1024*scale) x (512*scale)}
	 * with {@code Linear/Linear} filtering so 1px borders, keycaps, slanted pills, shadows,
	 * dot-grid, and circles stay razor sharp without mipmap blur.
	 */
	private static Texture makeUiAtlas(int scale) {
		final int s = Math.max(1, Math.min(3, scale));
		final Pixmap pix = new Pixmap(ATLAS_W * s, ATLAS_H * s, Pixmap.Format.RGBA8888);
		pix.setBlending(Pixmap.Blending.None);
		try {
			// Logical y = 2..36, x = 0..719: rounded NinePatch solid masks (r = 3..16) + 1x1 white at (689*s, 19*s)
			for (int r = 3; r <= 16; r++) {
				final int physSize = (2 * r + 3) * s;
				drawRoundedSolidMask(pix, (r * 42) * s, 2 * s, physSize, r * (double) s);
			}

			// Logical y = 4..32, x = 732..942: anti-aliased rounded 1px borders (r = 4, 5, 6, 8, 10, 12),
			// 2px lock/focus rim (r = 6), and 3px tactile bottom lip (r = 6)
			final double stroke1 = 1.0 * s;
			final double stroke2 = 2.0 * s;
			drawRoundedBorderMask(pix, BORDER_R4_X * s, BORDER_R4_Y * s, BORDER_R4_SZ * s, 4.0 * s, stroke1);
			drawRoundedBorderMask(pix, BORDER_R5_X * s, BORDER_R5_Y * s, BORDER_R5_SZ * s, 5.0 * s, stroke1);
			drawRoundedBorderMask(pix, BORDER_R6_X * s, BORDER_R6_Y * s, BORDER_R6_SZ * s, 6.0 * s, stroke1);
			drawRoundedBorderMask(pix, BORDER_R8_X * s, BORDER_R8_Y * s, BORDER_R8_SZ * s, 8.0 * s, stroke1);
			drawRoundedBorderMask(pix, BORDER_R10_X * s, BORDER_R10_Y * s, BORDER_R10_SZ * s, 10.0 * s, stroke1);
			drawRoundedBorderMask(pix, BORDER_R12_X * s, BORDER_R12_Y * s, BORDER_R12_SZ * s, 12.0 * s, stroke1);
			drawRoundedBorderMask(pix, LOCK_RIM_R6_X * s, LOCK_RIM_R6_Y * s, LOCK_RIM_R6_SZ * s, 6.0 * s, stroke2);
			drawKeycapBottomLipMask(pix, KEY_LIP_R6_X * s, KEY_LIP_R6_Y * s, KEY_LIP_R6_SZ * s, 6.0 * s, 3.0 * s);

			// Logical y = 52..72, x = 4..77: left/right single-side rounded NinePatch masks (r = 9) + resize grip
			drawRoundedSideMask(pix, ROUND_LEFT_R9_X * s, ROUND_LEFT_R9_Y * s, ROUND_SIDE_R9_SZ * s, 9.0 * s, true, false);
			drawRoundedSideMask(pix, ROUND_RIGHT_R9_X * s, ROUND_RIGHT_R9_Y * s, ROUND_SIDE_R9_SZ * s, 9.0 * s, false, true);
			drawCornerResizeGrip(pix, CORNER_GRIP_X * s, CORNER_GRIP_Y * s, CORNER_GRIP_SZ * s, s);

			// Logical y = 48..83, x = 732..767: soft rounded-10px drop-shadow mask (36*s x 36*s)
			drawSoftShadowMask(pix, CARD_SHADOW_X * s, CARD_SHADOW_Y * s, CARD_SHADOW_SZ * s, 10.0 * s, 4.5 * s);

			// Logical y = 96..131, x = 732..807: anti-aliased 10-degree slanted parallelogram pill (76*s x 36*s)
			drawSlantedPillMask(pix, SLANT_X * s, SLANT_Y * s, SLANT_W * s, SLANT_H * s, 3.0 * s, s);

			// Logical y = 200..309, x = 740..959: radial dot-grid with diagonal top-right alpha falloff (220*s x 110*s)
			drawDotGridMask(pix, DOT_GRID_X * s, DOT_GRID_Y * s, DOT_GRID_W * s, DOT_GRID_H * s, s);

			// Logical y = 324..347, x = 4..27: anti-aliased pure-white circle (24*s x 24*s)
			final int circlePhys = CIRCLE_SZ * s;
			final double circleHalf = (circlePhys - 1) * 0.5;
			final double circleR = 11.2 * s;
			for (int dy = 0; dy < circlePhys; dy++) {
				for (int dx = 0; dx < circlePhys; dx++) {
					final double dist = Math.hypot(dx - circleHalf, dy - circleHalf);
					final int a = (int) Math.round(255.0 * Math.min(1.0, Math.max(0.0, circleR - dist)));
					if (a > 0) {
						pix.drawPixel(CIRCLE_X * s + dx, CIRCLE_Y * s + dy, 0xffffff00 | a);
					}
				}
			}

			// Logical y = 356..423, x = 4..71: anti-aliased vinyl turntable disc (68*s x 68*s)
			drawTurntableDisc(pix, TURNTABLE_X * s, TURNTABLE_Y * s, TURNTABLE_SZ * s, s);
			// Logical y = 356..423, x = 132..199: asymmetric rotating turntable pattern overlay (68*s x 68*s)
			drawTurntablePatternOverlay(pix, TURNTABLE_PAT_X * s, TURNTABLE_PAT_Y * s, TURNTABLE_PAT_SZ * s, s);

			// Logical y = 356..371, x = 108..123: legacy 1px sharp rect border frame (16*s x 16*s)
			final int sharpPhys = SHARP_BORDER_SZ * s;
			for (int y = 0; y < sharpPhys; y++) {
				for (int x = 0; x < sharpPhys; x++) {
					if (x < s || x >= sharpPhys - s || y < s || y >= sharpPhys - s) {
						pix.drawPixel(SHARP_BORDER_X * s + x, SHARP_BORDER_Y * s + y, 0xffffffff);
					}
				}
			}

			final Texture texture = new Texture(pix, false);
			texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
			return texture;
		} finally {
			pix.dispose();
		}
	}

	/**
	 * Builds the mipmapped 1024x512 icon & artwork atlas ({@link Symbol} icons at 3x, waveform,
	 * and top accent strip) so small icons stay smooth under downscaling.
	 */
	private static Texture makeIconAtlas() {
		final Pixmap pix = new Pixmap(ATLAS_W, ATLAS_H, Pixmap.Format.RGBA8888);
		pix.setBlending(Pixmap.Blending.None);
		try {
			// y = 48..191 (0..19) & y = 432..503 (20..33): 72x72 icons drawn at 3x
			pix.setColor(Color.WHITE);
			for (Symbol sym : Symbol.values()) {
				drawIcon(new Pen(pix, sym.ordinal()), sym);
			}

			final Pen locked = new Pen(pix, PIN_FILLED_X, PIN_FILLED_Y);
			drawIcon(locked, Symbol.PIN);
			// Fill the head, neck and base inside the same outline. The needle stays thin.
			locked.triangle(13, 3, 21, 11, 19, 13);
			locked.triangle(13, 3, 19, 13, 11, 5);
			locked.triangle(12, 6, 18, 12, 13, 16);
			locked.triangle(12, 6, 13, 16, 8, 11);
			locked.triangle(5, 11, 13, 19, 13, 11);

			// y = 200..299: warm neutral monochrome waveform artwork (zero cyan/blue)
			for (int i = 0; i < 65; i++) {
				double t = i / 64.0;
				double envelope = Math.sin(Math.PI * t);
				double beat = .15 + .52 * Math.pow(Math.cos(t * 8 + 1), 4)
						+ .27 * Math.pow(Math.sin(41 * t), 2) + .12 * Math.cos(133 * t);
				int h = (int) (2 + 46 * envelope * beat);
				float r = (float) (0.88 - 0.22 * t);
				float g = (float) (0.87 - 0.22 * t);
				float b = (float) (0.84 - 0.22 * t);
				pix.setColor(r, g, b, (float) (.58 * envelope));
				pix.fillRectangle(3 + i * 7, 250 - h, 3, 2 * h);
			}

			// y = 312..315: horizontal 4px top accent gradient (#F2F1EC -> #9E9C95, zero cyan/blue)
			for (int i = 0; i < 460; i++) {
				float t = i / 459f;
				float r = (0xf2 + (0x9e - 0xf2) * t) / 255f;
				float g = (0xf1 + (0x9c - 0xf1) * t) / 255f;
				float b = (0xec + (0x95 - 0xec) * t) / 255f;
				pix.setColor(r, g, b, 1f);
				pix.fillRectangle(4 + i, 312, 1, 4);
			}

			final Texture texture = new Texture(pix, true);
			texture.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
			return texture;
		} finally {
			pix.dispose();
		}
	}

	private static void drawRoundedSolidMask(Pixmap pix, int ox, int oy, int size, double r) {
		final double half = (size - 1) * 0.5;
		final double bx = half - r;
		final double by = half - r;
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				final double qx = Math.abs(x - half) - bx;
				final double qy = Math.abs(y - half) - by;
				final double sd = Math.hypot(Math.max(qx, 0.0), Math.max(qy, 0.0)) + Math.min(Math.max(qx, qy), 0.0) - r;
				final int a = (int) Math.round(255.0 * Math.min(1.0, Math.max(0.0, 0.5 - sd)));
				if (a > 0) {
					pix.drawPixel(ox + x, oy + y, 0xffffff00 | a);
				}
			}
		}
	}

	private static void drawRoundedSideMask(
			Pixmap pix, int ox, int oy, int size, double r, boolean roundLeft, boolean roundRight) {
		final double cxLeft = r;
		final double cxRight = (size - 1) - r;
		final double cyTop = r;
		final double cyBot = (size - 1) - r;
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				final double sd;
				if (roundLeft && x < cxLeft && y < cyTop) {
					sd = Math.hypot(cxLeft - x, cyTop - y) - r;
				} else if (roundLeft && x < cxLeft && y > cyBot) {
					sd = Math.hypot(cxLeft - x, y - cyBot) - r;
				} else if (roundRight && x > cxRight && y < cyTop) {
					sd = Math.hypot(x - cxRight, cyTop - y) - r;
				} else if (roundRight && x > cxRight && y > cyBot) {
					sd = Math.hypot(x - cxRight, y - cyBot) - r;
				} else {
					sd = -1.0;
				}
				final int a = (int) Math.round(255.0 * Math.min(1.0, Math.max(0.0, 0.5 - sd)));
				if (a > 0) {
					pix.drawPixel(ox + x, oy + y, 0xffffff00 | a);
				}
			}
		}
	}

	/** Subtle 3-diagonal-line corner resize grip indicator (bottom-right). */
	private static void drawCornerResizeGrip(Pixmap pix, int ox, int oy, int size, int scale) {
		final double halfW = 0.65 * scale;
		final double[] offsets = { 3.5 * scale, 7.0 * scale, 10.5 * scale };
		final double maxCoord = size - 1.0 - 1.0 * scale;
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				if (x > maxCoord || y > maxCoord) {
					continue;
				}
				// Diagonal lines parallel to (x + y = const) in bottom-right (Pixmap y-down -> bottom-right is large x & y)
				final double sum = (maxCoord - x) + (maxCoord - y);
				double cov = 0.0;
				for (double off : offsets) {
					final double dist = Math.abs(sum - off) / Math.sqrt(2.0);
					final double endMargin = Math.min(maxCoord - x, maxCoord - y);
					if (endMargin >= 0.0 && (maxCoord - x) <= off + scale * 0.5 && (maxCoord - y) <= off + scale * 0.5) {
						cov = Math.max(cov, Math.min(1.0, Math.max(0.0, halfW + 0.5 - dist)));
					}
				}
				final int a = (int) Math.round(255.0 * cov);
				if (a > 0) {
					pix.drawPixel(ox + x, oy + y, 0xffffff00 | a);
				}
			}
		}
	}

	private static void drawRoundedBorderMask(Pixmap pix, int ox, int oy, int size, double r, double stroke) {
		final double half = (size - 1) * 0.5;
		final double bx = half - r;
		final double by = half - r;
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				double qx = Math.abs(x - half) - bx;
				double qy = Math.abs(y - half) - by;
				double sd = Math.hypot(Math.max(qx, 0.0), Math.max(qy, 0.0)) + Math.min(Math.max(qx, qy), 0.0) - r;
				double band = Math.min(Math.min(1.0, Math.max(0.0, 0.5 - sd)),
						Math.min(1.0, Math.max(0.0, sd + stroke + 0.5)));
				int a = (int) Math.round(255.0 * Math.max(0.0, Math.min(1.0, band)));
				if (a > 0) {
					pix.drawPixel(ox + x, oy + y, 0xffffff00 | a);
				}
			}
		}
	}

	/**
	 * Anti-aliased bottom-lip mask (strictly inside the rounded-r keycap silhouette, bottom {@code lipHeight} px).
	 * In Pixmap coordinates y=0 is top and y=size-1 is bottom, so the bottom 7*S px NinePatch strip keeps
	 * the lip height crisp and unstretched across all keycap heights.
	 */
	private static void drawKeycapBottomLipMask(Pixmap pix, int ox, int oy, int size, double r, double lipHeight) {
		final double half = (size - 1) * 0.5;
		final double bx = half - r;
		final double by = half - r;
		final double lipTopY = (size - 1) - lipHeight + 0.5;
		for (int y = 0; y < size; y++) {
			final double lipCov = Math.min(1.0, Math.max(0.0, (y + 0.5) - lipTopY));
			if (lipCov <= 0.0) {
				continue;
			}
			for (int x = 0; x < size; x++) {
				double qx = Math.abs(x - half) - bx;
				double qy = Math.abs(y - half) - by;
				double sd = Math.hypot(Math.max(qx, 0.0), Math.max(qy, 0.0)) + Math.min(Math.max(qx, qy), 0.0) - r;
				double shapeCov = Math.min(1.0, Math.max(0.0, 0.5 - sd));
				int a = (int) Math.round(255.0 * Math.max(0.0, Math.min(1.0, shapeCov * lipCov)));
				if (a > 0) {
					pix.drawPixel(ox + x, oy + y, 0xffffff00 | a);
				}
			}
		}
	}

	/** Soft radial falloff rounded-box shadow mask for elevated Stitch cards. */
	private static void drawSoftShadowMask(Pixmap pix, int ox, int oy, int size, double r, double blur) {
		final double half = (size - 1) * 0.5;
		final double innerHalf = half - blur;
		final double bx = Math.max(0.0, innerHalf - r);
		final double by = Math.max(0.0, innerHalf - r);
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				double qx = Math.abs(x - half) - bx;
				double qy = Math.abs(y - half) - by;
				double sd = Math.hypot(Math.max(qx, 0.0), Math.max(qy, 0.0)) + Math.min(Math.max(qx, qy), 0.0) - r;
				double cov;
				if (sd <= 0.0) {
					cov = 1.0;
				} else if (sd >= blur) {
					cov = 0.0;
				} else {
					double t = 1.0 - sd / blur;
					cov = t * t * (3.0 - 2.0 * t); // smoothstep falloff
				}
				int a = (int) Math.round(255.0 * Math.max(0.0, Math.min(1.0, cov)));
				if (a > 0) {
					pix.drawPixel(ox + x, oy + y, 0xffffff00 | a);
				}
			}
		}
	}

	/**
	 * Anti-aliased 10-degree slanted parallelogram pill with {@code cornerR} corner rounding,
	 * strictly inset inside {@code [0, w) x [0, h)} so hitboxes never bleed into neighbors.
	 */
	private static void drawSlantedPillMask(Pixmap pix, int ox, int oy, int w, int h, double cornerR, int scale) {
		final double inset = scale;
		final double slope = Math.tan(Math.toRadians(10.0)); // ~0.1763
		final double skew = (h - 2.0 * inset) * slope;
		final double rectW = (w - 2.0 * inset) - skew;
		final double rectH = h - 2.0 * inset;
		final double cx = inset + rectW * 0.5;
		final double cy = inset + rectH * 0.5;
		final double bx = rectW * 0.5 - cornerR;
		final double by = rectH * 0.5 - cornerR;
		for (int y = 0; y < h; y++) {
			final double py = y + 0.5;
			final double tTop = 1.0 - py / h;
			final double shift = skew * tTop;
			for (int x = 0; x < w; x++) {
				final double ux = (x + 0.5) - shift;
				final double qx = Math.abs(ux - cx) - bx;
				final double qy = Math.abs(py - cy) - by;
				final double sd = Math.hypot(Math.max(qx, 0.0), Math.max(qy, 0.0))
						+ Math.min(Math.max(qx, qy), 0.0) - cornerR;
				final double cov = Math.min(1.0, Math.max(0.0, 0.5 - sd));
				int a = (int) Math.round(255.0 * cov);
				if (a > 0) {
					pix.drawPixel(ox + x, oy + y, 0xffffff00 | a);
				}
			}
		}
	}

	/**
	 * Procedural radial dot-grid matching Stitch {@code .ba-dot-grid}: 1.15*S px radius dots
	 * spaced 14*S px apart with diagonal top-right to bottom-left alpha falloff.
	 */
	private static void drawDotGridMask(Pixmap pix, int ox, int oy, int w, int h, int scale) {
		final double spacing = 14.0 * scale;
		final double dotR = 1.15 * scale;
		for (int y = 0; y < h; y++) {
			final double ny = y / (double) (h - 1); // 0 = top, 1 = bottom
			for (int x = 0; x < w; x++) {
				final double nx = x / (double) (w - 1); // 0 = left, 1 = right
				// Linear gradient 225deg from top-right (nx=1, ny=0) -> fading to 0 by 72% diagonal
				final double diag = ((1.0 - nx) + ny) * 0.5;
				final double gradAlpha = Math.max(0.0, Math.min(1.0, (0.72 - diag) / 0.72)) * 0.45;
				if (gradAlpha <= 0.002) {
					continue;
				}
				final double gx = ((x + 0.5) % spacing) - spacing * 0.5;
				final double gy = ((y + 0.5) % spacing) - spacing * 0.5;
				final double dist = Math.hypot(gx, gy);
				final double dotCov = Math.min(1.0, Math.max(0.0, dotR + 0.5 - dist));
				if (dotCov > 0.0) {
					int a = (int) Math.round(255.0 * dotCov * gradAlpha);
					if (a > 0) {
						// Warm neutral stone #8A8882 dots with diagonal alpha baked in (zero blue-slate)
						pix.drawPixel(ox + x, oy + y, 0x8a888200 | a);
					}
				}
			}
		}
	}

	private static void drawTurntableDisc(Pixmap pix, int ox, int oy, int size, int scale) {
		final double s = scale;
		final double c = (size - 1) * 0.5;
		final double outerR = c - s;
		final double[] grooveRadii = { 29.0 * s, 24.5 * s, 20.0 * s, 15.5 * s };
		final double grooveHalf = 0.85 * s;
		for (int dy = 0; dy < size; dy++) {
			for (int dx = 0; dx < size; dx++) {
				final double rx = dx - c;
				final double ry = dy - c;
				final double dist = Math.hypot(rx, ry);
				final double alphaF = Math.min(1.0, Math.max(0.0, outerR + 0.6 - dist));
				if (alphaF <= 0.0) {
					continue;
				}
				double shade = 1.0;
				if (dist > outerR - 1.5 * s) {
					shade = 0.88;
				}
				for (double gr : grooveRadii) {
					final double d = Math.abs(dist - gr);
					if (d < grooveHalf) {
						shade = Math.min(shade, 0.80 + 0.20 * (d / grooveHalf));
					}
				}
				if (dist >= 12.5 * s && dist <= outerR - 2.0 * s) {
					final double angle = Math.atan2(ry, rx);
					final double sector = Math.abs(Math.sin(angle * 4.0));
					if (sector < 0.045) {
						shade = Math.min(shade, 0.90 + 0.10 * (sector / 0.045));
					}
				}
				if (dist <= 11.5 * s) {
					if (dist >= 9.6 * s) {
						shade = Math.min(shade, 0.70);
					} else if (dist <= 3.3 * s) {
						shade = 0.45;
					} else {
						shade = 0.86;
					}
				}
				final int gray = Math.max(0, Math.min(255, (int) Math.round(shade * 255.0)));
				final int a = Math.max(0, Math.min(255, (int) Math.round(alphaF * 255.0)));
				pix.drawPixel(ox + dx, oy + dy, (gray << 24) | (gray << 16) | (gray << 8) | a);
			}
		}
	}

	/**
	 * Draws a pure-white alpha mask of an asymmetric turntable pattern (dashed vinyl groove ring,
	 * 4 cardinal radial ticks, a 90-degree asymmetric top arc, and a single crisp triangular
	 * 12-o'clock index marker) so rotation direction (CW vs CCW) is unmistakable when tinted & rotated.
	 */
	private static void drawTurntablePatternOverlay(Pixmap pix, int ox, int oy, int size, int scale) {
		final double s = scale;
		final double c = (size - 1) * 0.5;
		final double outerLimit = c - 1.5 * s;
		final double hubR = 12.2 * s;
		for (int dy = 0; dy < size; dy++) {
			for (int dx = 0; dx < size; dx++) {
				final double rx = dx - c;
				// Pixmap y increases downward, so top (12 o'clock) is ry < 0.
				final double ry = dy - c;
				final double dist = Math.hypot(rx, ry);
				if (dist > outerLimit || dist < hubR) {
					continue;
				}
				// Angle where 0 = 12 o'clock (top), positive = clockwise, in [-PI, PI]
				final double angleTop = Math.atan2(rx, -ry);
				double alpha = 0.0;

				// 1. Subtle dashed vinyl groove ring (r = 22.5*s, 12 dashes)
				final double dashBand = Math.abs(dist - 22.5 * s);
				if (dashBand < 1.1 * s) {
					final double dashWave = Math.sin(angleTop * 12.0);
					if (dashWave > 0.15) {
						final double edgeA = Math.min(1.0, (1.1 * s - dashBand) / (0.8 * s));
						alpha = Math.max(alpha, 0.34 * edgeA);
					}
				}

				// 2. Four cardinal radial ticks (0/90/180/270 deg) between hub and outer groove
				final double tickHalf = 0.85 * s;
				final boolean onVertTick = Math.abs(rx) <= tickHalf && dist >= 16.0 * s && dist <= 25.5 * s;
				final boolean onHorizTick = Math.abs(ry) <= tickHalf && dist >= 16.0 * s && dist <= 25.5 * s;
				if (onVertTick || onHorizTick) {
					final double dLine = onVertTick ? Math.abs(rx) : Math.abs(ry);
					final double edgeA = Math.min(1.0, Math.max(0.0, (tickHalf + 0.5 - dLine) / (0.85 * s)));
					alpha = Math.max(alpha, (ry < 0 ? 0.82 : 0.45) * edgeA);
				}

				// 3. Asymmetric 100-degree glowing arc near outer rim centered on 12 o'clock ([-50 deg, +50 deg])
				final double arcSpan = Math.toRadians(50.0);
				final double arcBand = Math.abs(dist - 28.0 * s);
				if (arcBand < 1.65 * s && Math.abs(angleTop) <= arcSpan) {
					final double radialA = Math.min(1.0, (1.65 * s - arcBand) / (0.85 * s));
					final double endFade = Math.min(1.0, (arcSpan - Math.abs(angleTop)) / Math.toRadians(8.0));
					alpha = Math.max(alpha, 0.88 * radialA * endFade);
				}

				// 4. Single crisp outward triangular pointer / index marker at 12 o'clock (r = 21.5*s..31.0*s)
				if (ry < 0 && dist >= 21.0 * s && dist <= 31.2 * s) {
					final double up = -ry;
					if (up >= 21.0 * s && up <= 31.2 * s) {
						final double frac = (up - 21.0 * s) / (10.2 * s); // 0 at base, 1 at tip
						final double halfW = (1.0 - frac) * 4.4 * s;
						final double edgeD = halfW - Math.abs(rx);
						if (edgeD > -0.6) {
							final double triA = Math.min(1.0, Math.max(0.0, (edgeD + 0.6) / (1.0 * s)));
							alpha = Math.max(alpha, triA);
						}
					}
				}

				if (alpha > 0.005) {
					final int a = Math.max(0, Math.min(255, (int) Math.round(alpha * 255.0)));
					pix.drawPixel(ox + dx, oy + dy, 0xffffff00 | a);
				}
			}
		}
	}

	/** Icons are drawn once at 3x. Mipmaps keep thin strokes legible on small surfaces. */
	private record Pen(Pixmap pix, int x, int y) {
		Pen(Pixmap p, int i) {
			this(p, iconAtlasX(i), iconAtlasY(i));
		}
		void triangle(int ax, int ay, int bx, int by, int cx, int cy) {
			pix.fillTriangle(x + 3 * ax, y + 3 * ay, x + 3 * bx, y + 3 * by, x + 3 * cx, y + 3 * cy);
		}
		void dot(int a, int b) { pix.fillCircle(x + 3 * a, y + 3 * b, 3); }
		void dot(float a, float b) { pix.fillCircle(x + Math.round(3f * a), y + Math.round(3f * b), 3); }
		void line(int... points) {
			for (int i = 2; i < points.length; i += 2) {
				int x0 = x + 3 * points[i - 2], y0 = y + 3 * points[i - 1];
				int dx = 3 * (points[i] - points[i - 2]), dy = 3 * (points[i + 1] - points[i - 1]);
				int n = Math.max(1, Math.max(Math.abs(dx), Math.abs(dy)));
				for (int j = 0; j <= n; j++) pix.fillCircle(x0 + dx * j / n, y0 + dy * j / n, 2);
			}
		}
		void line(float... points) {
			for (int i = 2; i < points.length; i += 2) {
				int x0 = x + Math.round(3f * points[i - 2]), y0 = y + Math.round(3f * points[i - 1]);
				int x1 = x + Math.round(3f * points[i]), y1 = y + Math.round(3f * points[i + 1]);
				int dx = x1 - x0, dy = y1 - y0;
				int n = Math.max(1, Math.max(Math.abs(dx), Math.abs(dy)));
				for (int j = 0; j <= n; j++) pix.fillCircle(x0 + dx * j / n, y0 + dy * j / n, 2);
			}
		}
		void arc(int cx, int cy, int radius, int start, int end) {
			for (int a = start; a <= end; a += 2) {
				double rad = Math.toRadians(a);
				pix.fillCircle(x + cx * 3 + (int) Math.round(3 * radius * Math.cos(rad)),
						y + cy * 3 + (int) Math.round(3 * radius * Math.sin(rad)), 2);
			}
		}
		void fillAlphaRect(int ox, int oy, int w, int h, float alpha) {
			pix.setColor(1f, 1f, 1f, alpha);
			pix.fillRectangle(x + ox, y + oy, w, h);
			pix.setColor(Color.WHITE);
		}
	}

	private static void drawIcon(Pen p, Symbol s) {
		switch (s) {
			case PLAY -> p.pix.fillTriangle(p.x + 19, p.y + 10, p.x + 19, p.y + 62, p.x + 61, p.y + 36);
			case RETRY -> { p.arc(12, 12, 8, -148, 144); p.line(4, 3, 4, 9, 10, 9); }
			case STOP -> { p.line(4, 5, 4, 19); p.line(20, 12, 9, 12, 14, 7); p.line(9, 12, 14, 17); }
			case MIXER -> {
				p.line(4, 6, 20, 6); p.line(4, 12, 20, 12); p.line(4, 18, 20, 18);
				p.line(9, 4, 9, 8); p.line(15, 10, 15, 14); p.line(9, 16, 9, 20);
			}
			case LAYERS -> { p.line(3, 8, 12, 3, 21, 8, 12, 13, 3, 8);
				p.line(3, 12, 12, 17, 21, 12); p.line(3, 16, 12, 21, 21, 16); }
			case PRESET -> { for (int i : new int[] { 4, 14 }) for (int j : new int[] { 4, 14 })
				p.line(i, j, i + 6, j, i + 6, j + 6, i, j + 6, i, j); }
			case USER -> { p.arc(12, 8, 4, 0, 360); p.arc(12, 21, 8, 180, 360); }
			case POWER -> { p.arc(12, 13, 8, -54, 234); p.line(12, 3, 12, 11); }
			case BACK -> p.line(14, 5, 7, 12, 14, 19);
			case NEXT -> p.line(9, 5, 16, 12, 9, 19);
			case CLOSE -> { p.line(6, 6, 18, 18); p.line(6, 18, 18, 6); }
			case GRIP -> { for (int i : new int[] { 8, 15 }) for (int j : new int[] { 5, 12, 19 }) p.dot(i, j); }
			case KEYS -> {
				p.line(2, 5, 22, 5, 22, 19, 2, 19, 2, 5);
				for (int i = 6; i <= 18; i += 4) { p.dot(i, 9); p.dot(i, 12); }
				p.line(8, 16, 16, 16);
			}
			case SOUND -> { p.line(3, 10, 3, 14); p.line(8, 6, 8, 18); p.line(13, 3, 13, 21);
				p.line(18, 7, 18, 17); p.line(22, 10, 22, 14); }
			case SYSTEM -> {
				p.arc(12, 12, 3, 0, 360);
				p.arc(12, 12, 7, 0, 360);
				for (int a = 0; a < 360; a += 45) {
					double rad = Math.toRadians(a);
					int x1 = 12 + (int) Math.round(7.2 * Math.cos(rad));
					int y1 = 12 + (int) Math.round(7.2 * Math.sin(rad));
					int x2 = 12 + (int) Math.round(10.0 * Math.cos(rad));
					int y2 = 12 + (int) Math.round(10.0 * Math.sin(rad));
					p.line(x1, y1, x2, y2);
				}
			}
			case HOME -> {
				p.line(3, 11, 12, 4, 21, 11);
				p.line(6, 11, 6, 20, 18, 20, 18, 11);
				p.line(10, 20, 10, 14, 14, 14, 14, 20);
			}
			case RANDOM -> {
				p.line(3, 7, 8, 7, 16, 17, 21, 17);
				p.line(18, 14, 21, 17, 18, 20);
				p.line(3, 17, 8, 17, 16, 7, 21, 7);
				p.line(18, 4, 21, 7, 18, 10);
			}
			case RESET -> {
				p.arc(12, 12, 7, -30, 225);
				p.line(5, 11, 5, 6, 10, 6);
				p.dot(12, 12);
			}
			case LOCK -> {
				p.arc(12, 9, 4, 180, 360);
				p.line(8, 9, 8, 11);
				p.line(16, 9, 16, 11);
				p.line(5, 11, 19, 11, 19, 20, 5, 20, 5, 11);
				p.dot(12, 15);
			}
			case LIBRARY -> {
				p.line(4, 4, 8, 4, 8, 20, 4, 20, 4, 4);
				p.line(10, 6, 14, 6, 14, 20, 10, 20, 10, 6);
				p.line(16, 5, 20, 19);
			}
			case PLUG -> {
				// Crisp plug / extension connector icon
				p.line(9, 4, 9, 9);
				p.line(15, 4, 15, 9);
				p.line(6, 9, 18, 9, 18, 14, 15, 17, 9, 17, 6, 14, 6, 9);
				p.line(12, 17, 12, 21);
			}
			case FLIP -> {
				// Crisp horizontal double-arrow (right-arrow top, left-arrow bottom)
				p.line(4, 8, 20, 8);
				p.line(16, 5, 20, 8, 16, 11);
				p.line(20, 16, 4, 16);
				p.line(8, 13, 4, 16, 8, 19);
			}
			case SUN -> {
				p.arc(12, 12, 4, 0, 360);
				for (int a = 0; a < 360; a += 45) {
					double rad = Math.toRadians(a);
					int x1 = 12 + (int) Math.round(6.8 * Math.cos(rad));
					int y1 = 12 + (int) Math.round(6.8 * Math.sin(rad));
					int x2 = 12 + (int) Math.round(9.8 * Math.cos(rad));
					int y2 = 12 + (int) Math.round(9.8 * Math.sin(rad));
					p.line(x1, y1, x2, y2);
				}
			}
			case MOON -> {
				p.arc(12, 12, 7, 45, 315);
				p.arc(15, 11, 5, 65, 295);
			}
			case SPEED -> {
				p.arc(12, 13, 9, -220, 40);
				p.line(12, 13, 17, 8);
				p.dot(12, 13);
				p.line(7, 18, 17, 18);
			}
			case COVER_TOP -> {
				p.fillAlphaRect(18, 15, 36, 18, 0.38f);
				p.line(5, 4, 19, 4, 19, 20, 5, 20, 5, 4);
				p.line(5, 12, 19, 12);
			}
			case COVER_LIFT -> {
				p.fillAlphaRect(18, 42, 36, 18, 0.38f);
				p.line(5, 4, 19, 4, 19, 20, 5, 20, 5, 4);
				p.line(12, 11, 12, 6);
				p.line(9, 9, 12, 6, 15, 9);
			}
			case COVER_HIDDEN -> {
				p.fillAlphaRect(18, 42, 36, 18, 0.38f);
				p.line(5, 4, 19, 4, 19, 20, 5, 20, 5, 4);
				p.line(7, 11, 10, 11);
				p.line(14, 11, 17, 11);
			}
			case JUDGE_TIMING -> {
				p.line(12, 4, 12, 20);
				p.line(12, 7, 17, 12, 12, 17, 7, 12, 12, 7);
				p.line(4, 12, 6, 12);
				p.line(18, 12, 20, 12);
			}
			case OVERRIDE_LAYER -> {
				p.line(12f, 5f, 19.5f, 8.6f, 12f, 12.2f, 4.5f, 8.6f, 12f, 5f);
				p.line(4.5f, 12.6f, 12f, 16.2f, 19.5f, 12.6f);
				p.line(4.5f, 16.4f, 12f, 20f, 19.5f, 16.4f);
				p.dot(19.5f, 4.2f);
			}
			case CHEVRON_DOWN -> p.line(5, 9, 12, 16, 19, 9);
			case PIN -> {
				p.line(13, 3, 21, 11, 19, 13, 18, 12, 13, 16, 13, 19, 5, 11, 8, 11, 12, 6, 11, 5, 13, 3);
				p.line(9, 15, 3, 21);
			}
			case DRAWER_COLLAPSE -> p.line(8, 4, 16, 12, 8, 20);
			case DRAWER_EXPAND -> {
				p.line(18, 5, 18, 19);
				p.line(14, 12, 5, 12);
				p.line(9, 8, 5, 12, 9, 16);
			}
		}
	}

	@Override
	public void dispose() {
		if (ownsResources) {
			if (uiAtlas != null) {
				uiAtlas.dispose();
			}
			if (iconAtlas != null) {
				iconAtlas.dispose();
			}
			if (uiAtlas != null || iconAtlas != null) {
				if (latin != null) latin.dispose();
				body.dispose();
				headline.dispose();
				small.dispose();
				if (bodyBold != null && bodyBold != body && bodyBold != headline && bodyBold != small) {
					bodyBold.dispose();
				}
				if (smallBold != null && smallBold != small && smallBold != body
						&& smallBold != headline && smallBold != bodyBold) {
					smallBold.dispose();
				}
			}
		}
	}
}
