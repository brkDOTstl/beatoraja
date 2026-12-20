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
 * Shared Scene2D palette, typography and single procedural texture atlas supporting both
 * F Dark (default) and E Light themes with crisp right-angle ordinary controls and selective
 * 10-degree slanted active pills.
 */
final class MenuTheme implements Disposable {

	enum PaletteMode {
		DARK,
		LIGHT
	}

	// Legacy static constants aligned to F Dark so callers compile cleanly across waves.
	static final Color INK = Color.valueOf("0A1624"),
			TEXT = Color.valueOf("F1F5F9"),
			SOFT = Color.valueOf("A8B9CE"),
			MUTED = Color.valueOf("72859E"),
			MINT = Color.valueOf("38BDF8"),
			COBALT = Color.valueOf("128AFA"),
			PINK = Color.valueOf("F87171"),
			GOLD = Color.valueOf("FACC15"),
			OUTLINE = Color.valueOf("26364C"),
			SURFACE = Color.valueOf("101722"),
			SIDEBAR = Color.valueOf("141C27"),
			SUBTLE = Color.valueOf("1B2534"),
			ROW_BG = Color.valueOf("1D293A"),
			ACTIVE = Color.valueOf("1B3850"),
			RULE = Color.valueOf("26364C");

	enum Symbol {
		PLAY, RETRY, STOP, MIXER, LAYERS, PRESET, USER, POWER, BACK, NEXT,
		CLOSE, GRIP, SOUND, KEYS, SYSTEM, HOME, RANDOM, RESET, LOCK, LIBRARY,
		PLUG, FLIP, SUN, MOON
	}

	final PaletteMode mode;
	final Color cText, cSoft, cMuted, cAccent, cOnAccent, cGold, cDanger, cRule;
	final Color cSurface, cSidebar, cCard, cKeyWell, cRow, cControl, cHover, cDim;
	final Color cKeyLockRim, cKeyBlackRim, cKeyWhiteFill, cKeyWhiteInk, cKeyBlackFill, cKeyBlackInk;
	final Color cInvalidBg;

	final BitmapFont body, headline, small;
	final Label.LabelStyle title, normal, emphasis, secondary, faint, accent, hint, error;
	final TextButton.TextButtonStyle action, primary, quiet, danger, link, focusAction;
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
	final TextureRegionDrawable solid, circle, turntable;
	final Drawable panel, rim, shadow, section, row, selected, banner, keycap;
	final Drawable sidebarBg, cardBg, cardBorder, accentStripV, topAccent;
	final Drawable dividerDrawable, dimDrawable, transparentDrawable;
	final Drawable alertIdle, alertWarn, alertError, alertAccent;
	final Drawable pillTrackOff, pillTrackOn, pillTrackDisabled;
	final Drawable sliderTrack, sliderFill, sliderFillWarn, segmentedBg;
	final Drawable keyWellBg, keyCodeBox, keyCodeBoxInvalid;
	final Drawable keyWhitePad, keyBlackPad, keyWhiteLockedPad, keyBlackLockedPad;
	final Drawable keyScratchPad, keyScratchLockedPad, keyScratchSwapPad;
	final Drawable keyBlankWhite, keyBlankBlack, keyDropSlot;

	private final Texture atlas;
	private final boolean ownsResources;

	MenuTheme(BitmapFont body, BitmapFont headline, BitmapFont small) {
		this(body, headline, small, PaletteMode.DARK, null, null, true);
	}

	MenuTheme(BitmapFont body, BitmapFont headline, BitmapFont small, PaletteMode mode) {
		this(body, headline, small, mode != null ? mode : PaletteMode.DARK, null, null, true);
	}

	/** The public SkinSettingsPanel constructor can still borrow its original one-pixel drawable. */
	MenuTheme(BitmapFont body, BitmapFont headline, BitmapFont small, TextureRegionDrawable borrowed) {
		this(body, headline, small, PaletteMode.DARK, borrowed, null, false);
	}

	/** Creates a secondary theme sharing the primary theme's GPU atlas and fonts (never double-disposes). */
	static MenuTheme withSharedAtlas(MenuTheme primary, PaletteMode mode) {
		return new MenuTheme(
				primary.body, primary.headline, primary.small,
				mode != null ? mode : PaletteMode.DARK,
				primary.atlas == null ? primary.solid : null,
				primary.atlas,
				false);
	}

	private MenuTheme(
			BitmapFont body,
			BitmapFont headline,
			BitmapFont small,
			PaletteMode mode,
			TextureRegionDrawable borrowed,
			Texture sharedAtlas,
			boolean ownsResources) {
		this.mode = mode;
		this.body = body;
		this.headline = headline;
		this.small = small;
		this.ownsResources = ownsResources;

		final boolean light = mode == PaletteMode.LIGHT;
		cSidebar = Color.valueOf(light ? "F7FAFE" : "141C27");
		cSurface = Color.valueOf(light ? "F2F6FB" : "101722");
		cCard = Color.valueOf(light ? "FFFFFF" : "1B2534");
		cKeyWell = Color.valueOf(light ? "DCE6F2" : "0D131C");
		cRow = Color.valueOf(light ? "F8FBFF" : "1D293A");
		cControl = Color.valueOf(light ? "E8EFF7" : "243246");
		cHover = Color.valueOf(light ? "D8E4F2" : "2F415B");
		cRule = Color.valueOf(light ? "D6E2F0" : "26364C");
		cAccent = Color.valueOf(light ? "128AFA" : "38BDF8");
		cOnAccent = Color.valueOf(light ? "FFFFFF" : "0A1624");
		cText = Color.valueOf(light ? "1E2B3D" : "F1F5F9");
		cSoft = Color.valueOf(light ? "475A73" : "A8B9CE");
		cMuted = Color.valueOf(light ? "6E819B" : "72859E");
		cGold = Color.valueOf(light ? "B45309" : "F5B731");
		cDanger = Color.valueOf(light ? "DC2626" : "F87171");
		cInvalidBg = Color.valueOf(light ? "FEE2E2" : "731F1F");
		cKeyWhiteFill = Color.valueOf(light ? "FFFFFF" : "F2F6FB");
		cKeyWhiteInk = Color.valueOf(light ? "1E2B3D" : "141C27");
		cKeyBlackFill = Color.valueOf("233044");
		cKeyBlackInk = Color.valueOf(light ? "F8FAFC" : "F1F5F9");
		cKeyBlackRim = Color.valueOf(light ? "1A2433" : "475B78");
		cKeyLockRim = cAccent.cpy();
		cDim = Color.valueOf(light ? "0F172A4D" : "03071088");

		if (sharedAtlas != null) {
			this.atlas = sharedAtlas;
		} else if (borrowed == null) {
			this.atlas = makeAtlas();
		} else {
			this.atlas = null;
		}

		solid = borrowed != null ? borrowed : new TextureRegionDrawable(new TextureRegion(atlas, 16 * 42 + 17, 19, 1, 1));
		circle = atlas == null ? solid : new TextureRegionDrawable(new TextureRegion(atlas, 4, 324, 24, 24));
		turntable = atlas == null ? circle : new TextureRegionDrawable(new TextureRegion(atlas, 4, 356, 68, 68));
		topAccent = atlas == null ? solid.tint(cAccent) : new TextureRegionDrawable(new TextureRegion(atlas, 4, 312, 460, 4));

		title = new Label.LabelStyle(headline, cText);
		normal = new Label.LabelStyle(body, cText);
		emphasis = new Label.LabelStyle(body, cAccent);
		secondary = new Label.LabelStyle(small, cSoft);
		faint = new Label.LabelStyle(small, cMuted);
		accent = new Label.LabelStyle(small, cAccent);
		hint = new Label.LabelStyle(small, cGold);
		error = new Label.LabelStyle(small, cDanger);

		final Color disabledFill = Color.valueOf(light ? "E2E9F2" : "172130");
		final Color disabledInk = Color.valueOf(light ? "94A3B8" : "586A84");
		final Color downFill = Color.valueOf(light ? "C9D8EB" : "1B2738");
		final Color selectedFill = Color.valueOf(light ? "E3F1FE" : "193247");
		final Color accentHover = Color.valueOf(light ? "339DFB" : "60CEFA");
		final Color accentDown = Color.valueOf(light ? "0D74D6" : "1FA3E0");
		final Color dangerBg = Color.valueOf(light ? "FEE2E2" : "351C24");
		final Color dangerHover = Color.valueOf(light ? "FECACA" : "4C2531");
		final Color dangerDown = Color.valueOf(light ? "FCA5A5" : "2B151D");

		// Crisp right-angle surfaces & containers
		panel = solid.tint(cSurface);
		rim = solid.tint(cRule);
		shadow = round(8, Color.valueOf(light ? "0F172A24" : "02061288"));
		sidebarBg = solid.tint(cSidebar);
		cardBg = sharpBordered(cCard, cRule);
		cardBorder = solid.tint(cRule);
		section = sharpBordered(cCard, cRule);
		row = sharpBordered(cRow, cRule);
		selected = sharpBordered(selectedFill, cAccent);
		banner = sharpBordered(Color.valueOf(light ? "FEF9C3" : "312814"), cGold);
		keycap = sharpBordered(cControl, cRule);
		accentStripV = solid.tint(cAccent);
		dividerDrawable = solid.tint(cRule);
		dimDrawable = solid.tint(cDim);
		transparentDrawable = solid.tint(Color.valueOf("00000000"));

		alertIdle = sharpBordered(Color.valueOf(light ? "EDF3FA" : "151E2B"), cRule);
		alertWarn = sharpBordered(Color.valueOf(light ? "FEF9C3" : "312814"), cGold);
		alertError = sharpBordered(cInvalidBg, cDanger);
		alertAccent = sharpBordered(Color.valueOf(light ? "E0F2FE" : "122B3B"), cAccent);

		pillTrackOff = round(12, Color.valueOf(light ? "CBD5E1" : "2B3B52"));
		pillTrackOn = round(12, cAccent);
		pillTrackDisabled = round(12, disabledFill);
		sliderTrack = round(3, Color.valueOf(light ? "CBD5E1" : "243347"));
		sliderFill = round(3, cAccent);
		sliderFillWarn = round(3, cGold);
		segmentedBg = sharpBordered(cKeyWell, cRule);

		keyWellBg = sharpBordered(cKeyWell, cRule);
		keyCodeBox = sharpBordered(cControl, cRule);
		keyCodeBoxInvalid = sharpBordered(cInvalidBg, cDanger);

		// Ordinary controls: crisp right-angle bordered rects
		action = sharpButton(body, cControl, cHover, downFill, cRule, disabledFill, cText, disabledInk);
		quiet = sharpButton(small, cControl, cHover, downFill, cRule, disabledFill, cText, disabledInk);
		miniIconBtn = sharpButton(small, cControl, cHover, downFill, cRule, disabledFill, cSoft, disabledInk);
		danger = sharpButton(small, dangerBg, dangerHover, dangerDown, cDanger, disabledFill, cDanger, disabledInk);
		focusAction = sharpButton(small, selectedFill, cHover, downFill, cAccent, disabledFill, cAccent, disabledInk);
		link = sharpButton(small, Color.valueOf("00000000"), cHover, downFill, Color.valueOf("00000000"),
				Color.valueOf("00000000"), cSoft, disabledInk);

		navIdle = sharpButton(body, Color.valueOf("00000000"), cHover, downFill, Color.valueOf("00000000"),
				Color.valueOf("00000000"), cSoft, disabledInk);
		navDanger = sharpButton(body, Color.valueOf("00000000"), dangerHover, dangerDown, Color.valueOf("00000000"),
				Color.valueOf("00000000"), cDanger, disabledInk);
		navIdleCompact = sharpButton(small, Color.valueOf("00000000"), cHover, downFill, Color.valueOf("00000000"),
				Color.valueOf("00000000"), cSoft, disabledInk);
		navDangerCompact = sharpButton(small, Color.valueOf("00000000"), dangerHover, dangerDown, Color.valueOf("00000000"),
				Color.valueOf("00000000"), cDanger, disabledInk);

		segmentedItem = sharpButton(small, Color.valueOf("00000000"), cHover, downFill, Color.valueOf("00000000"),
				Color.valueOf("00000000"), cSoft, disabledInk);
		tbModeIdle = sharpButton(small, cControl, cHover, downFill, cRule, disabledFill, cText, disabledInk);
		tbFlipBtn = sharpButton(small, cControl, cHover, downFill, cRule, disabledFill, cSoft, disabledInk);

		focusRow = sharpButton(body, selectedFill, cHover, downFill, cAccent, disabledFill, cAccent, disabledInk);
		focusRowCompact = sharpButton(small, selectedFill, cHover, downFill, cAccent, disabledFill, cAccent, disabledInk);
		leaveRow = sharpButton(body, cRow, dangerHover, dangerDown, cRule, disabledFill, cDanger, disabledInk);
		focusedLeave = sharpButton(body, dangerHover, dangerHover, dangerDown, cDanger, disabledFill, cDanger, disabledInk);

		// Selective 10-degree slanted parallelogram pills ONLY for active/primary accents
		primary = slantedButton(body, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);
		navActive = slantedButton(body, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);
		navActiveCompact = slantedButton(small, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);
		tbModeActive = slantedButton(small, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);
		segmentedItemActive = slantedButton(small, cAccent, accentHover, accentDown, disabledFill, cOnAccent, disabledInk);

		// Piano keycaps (crisp 5px rounded keycaps with clear borders) + SC turntable disc pad
		final Color whiteRim = Color.valueOf(light ? "B8C7DA" : "D0DCEB");
		keyWhitePad = keycapDrawable(cKeyWhiteFill, whiteRim, false);
		keyBlackPad = keycapDrawable(cKeyBlackFill, cKeyBlackRim, false);
		keyWhiteLockedPad = keycapDrawable(cKeyWhiteFill, cKeyLockRim, true);
		keyBlackLockedPad = keycapDrawable(cKeyBlackFill, cKeyLockRim, true);
		final Color scDisc = Color.valueOf("BE123C");
		final Color scRing = Color.valueOf(light ? "E11D48" : "F43F5E");
		keyScratchPad = scratchKeycapDrawable(scDisc, scRing, false);
		keyScratchLockedPad = scratchKeycapDrawable(scDisc, cKeyLockRim, true);
		keyScratchSwapPad = scratchKeycapDrawable(scDisc, cGold, true);
		keyBlankWhite = keycapDrawable(cKeyWhiteFill, whiteRim, false);
		keyBlankBlack = keycapDrawable(cKeyBlackFill, cKeyBlackRim, false);
		keyDropSlot = sharpBordered(Color.valueOf(light ? "128AFA26" : "38BDF826"), cAccent);

		// Legacy key styles preserved for compatibility
		keyWhite = keycapButton(small, cKeyWhiteFill, Color.WHITE, Color.valueOf("D8E2EE"), whiteRim, cKeyWhiteInk);
		keyWhiteSelected = keycapButton(small, cKeyWhiteFill, Color.WHITE, cKeyWhiteFill, cGold, cKeyWhiteInk);
		keyWhiteLocked = keycapButton(small, cKeyWhiteFill, Color.WHITE, cKeyWhiteFill, cKeyLockRim, cKeyWhiteInk);
		keyBlue = keycapButton(small, cKeyBlackFill, Color.valueOf("31435E"), Color.valueOf("1B2638"), cKeyBlackRim, cKeyBlackInk);
		keyBlueSelected = keycapButton(small, cKeyBlackFill, Color.valueOf("31435E"), cKeyBlackFill, cGold, cKeyBlackInk);
		keyBlueLocked = keycapButton(small, cKeyBlackFill, Color.valueOf("31435E"), cKeyBlackFill, cKeyLockRim, cKeyBlackInk);
		keyScratch = singleDrawableButton(small, keyScratchPad, Color.WHITE);
		keyScratchSelected = singleDrawableButton(small, keyScratchSwapPad, Color.WHITE);
		keyScratchLocked = singleDrawableButton(small, keyScratchLockedPad, Color.WHITE);
		keyPopn = new TextButton.TextButtonStyle[] {
				keycapButton(small, Color.valueOf("EEF3FA"), Color.WHITE, Color.valueOf("D2DCEB"), whiteRim, Color.valueOf("141C27")),
				keycapButton(small, Color.valueOf("F5CD47"), Color.valueOf("FFDC6B"), Color.valueOf("D6AE2E"), Color.valueOf("C99E1F"), Color.valueOf("141C27")),
				keycapButton(small, Color.valueOf("3EC96B"), Color.valueOf("58DE84"), Color.valueOf("2DA654"), Color.valueOf("26914A"), Color.valueOf("06181C")),
				keycapButton(small, Color.valueOf("3A86FF"), Color.valueOf("5C9CFF"), Color.valueOf("276AD9"), Color.valueOf("2159B8"), Color.WHITE),
				keycapButton(small, Color.valueOf("EB4D68"), Color.valueOf("FF6982"), Color.valueOf("C93850"), Color.valueOf("B02B42"), Color.WHITE)
		};
		keySelected = keyWhiteSelected;
		keyLocked = keyWhiteLocked;

		final Drawable track = solid.tint(Color.valueOf(light ? "E2E9F2" : "151E2C"));
		final Drawable knob = solid.tint(Color.valueOf(light ? "94A3B8" : "3D506B"));
		track.setMinWidth(6f);
		knob.setMinWidth(6f);
		knob.setMinHeight(28f);
		scroll = new ScrollPane.ScrollPaneStyle(null, null, null, track, knob);
	}

	TextButton.TextButtonStyle button(BitmapFont font, String up, String hover, String down, Color color) {
		return sharpButton(font, Color.valueOf(up), Color.valueOf(hover), Color.valueOf(down),
				cRule, Color.valueOf(mode == PaletteMode.LIGHT ? "E2E9F2" : "172130"), color, cMuted);
	}

	TextButton.TextButtonStyle buttonRadius(BitmapFont font, int radius, String up, String hover, String down, Color color) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		s.up = round(radius, Color.valueOf(up));
		s.over = round(radius, Color.valueOf(hover));
		s.down = round(radius, Color.valueOf(down));
		s.disabled = round(radius, Color.valueOf(mode == PaletteMode.LIGHT ? "E2E9F2" : "172130"));
		s.font = font;
		s.fontColor = color;
		s.disabledFontColor = cMuted;
		return s;
	}

	private TextButton.TextButtonStyle sharpButton(
			BitmapFont font,
			Color up, Color over, Color down, Color border, Color disabled,
			Color ink, Color disabledInk) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		s.up = border.a > 0.01f ? sharpBordered(up, border) : solid.tint(up);
		s.over = border.a > 0.01f ? sharpBordered(over, border) : solid.tint(over);
		s.down = border.a > 0.01f ? sharpBordered(down, border) : solid.tint(down);
		s.disabled = border.a > 0.01f ? sharpBordered(disabled, cRule) : solid.tint(disabled);
		s.font = font;
		s.fontColor = ink;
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

	Drawable scratchKeycapDrawable(Color discColor, Color ringColor, boolean thickRim) {
		if (atlas == null) {
			return solid.tint(discColor);
		}
		return new TurntableKeycapDrawable(circle.getRegion(), discColor, ringColor, thickRim);
	}

	Drawable sharpBordered(Color fill, Color border) {
		if (atlas == null) {
			return solid.tint(fill);
		}
		final Drawable fillDraw = solid.tint(fill);
		final NinePatch borderPatch = new NinePatch(new TextureRegion(atlas, 108, 356, 16, 16), 2, 2, 2, 2);
		borderPatch.setColor(border);
		borderPatch.setPadding(0, 0, 0, 0);
		final NinePatchDrawable borderDraw = new NinePatchDrawable(borderPatch);
		borderDraw.setMinWidth(0);
		borderDraw.setMinHeight(0);
		return new LayeredDrawable(fillDraw, borderDraw);
	}

	Drawable keycapDrawable(Color fill, Color border, boolean thickBorder) {
		final Drawable fillDraw = round(5, fill);
		if (atlas == null) {
			return fillDraw;
		}
		final int regionX = thickBorder ? 156 : 132;
		final NinePatch rimPatch = new NinePatch(new TextureRegion(atlas, regionX, 356, 20, 20), 6, 6, 6, 6);
		rimPatch.setColor(border);
		rimPatch.setPadding(0, 0, 0, 0);
		final NinePatchDrawable rimDraw = new NinePatchDrawable(rimPatch);
		rimDraw.setMinWidth(0);
		rimDraw.setMinHeight(0);
		return new LayeredDrawable(fillDraw, rimDraw);
	}

	Drawable slanted(Color color) {
		if (atlas == null) {
			return solid.tint(color);
		}
		final NinePatch patch = new NinePatch(new TextureRegion(atlas, 192, 356, 64, 36), 10, 10, 4, 4);
		patch.setColor(color);
		patch.setPadding(0, 0, 0, 0);
		final NinePatchDrawable out = new NinePatchDrawable(patch);
		out.setMinWidth(0);
		out.setMinHeight(0);
		return out;
	}

	Drawable round(int radius, Color color) {
		if (atlas == null) return solid.tint(color);
		int size = radius * 2 + 3;
		NinePatch patch = new NinePatch(new TextureRegion(atlas, radius * 42, 2, size, size),
				radius + 1, radius + 1, radius + 1, radius + 1);
		patch.setColor(color);
		patch.setPadding(0, 0, 0, 0);
		NinePatchDrawable out = new NinePatchDrawable(patch);
		out.setMinWidth(0);
		out.setMinHeight(0);
		return out;
	}

	Image icon(Symbol symbol, Color tint) {
		if (atlas == null) return new Image();
		int index = symbol.ordinal();
		int rx = (index % 10) * 72;
		int ry = index < 20 ? (48 + (index / 10) * 72) : 432;
		Image icon = new Image(new TextureRegion(atlas, rx, ry, 72, 72));
		icon.setColor(tint);
		icon.setTouchable(Touchable.disabled);
		return icon;
	}

	TextureRegion iconRegion(Symbol symbol) {
		if (atlas == null) return solid.getRegion();
		int index = symbol.ordinal();
		int rx = (index % 10) * 72;
		int ry = index < 20 ? (48 + (index / 10) * 72) : 432;
		return new TextureRegion(atlas, rx, ry, 72, 72);
	}

	Image waveform() {
		Image image = atlas == null ? new Image() : new Image(new TextureRegion(atlas, 0, 200, 460, 100));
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

	private static Texture makeAtlas() {
		Pixmap pix = new Pixmap(720, 512, Pixmap.Format.RGBA8888);
		pix.setBlending(Pixmap.Blending.None);
		try {
			// y = 2..36: rounded NinePatch masks (r = 3..16) and solid 1x1 white pixel at (16*42+17, 19)
			for (int r = 3; r <= 16; r++) {
				final int size = 2 * r + 3;
				for (int y = 0; y < size; y++) {
					for (int x = 0; x < size; x++) {
						double dx = Math.max(0, Math.abs(x - r - 1) - 1);
						double dy = Math.max(0, Math.abs(y - r - 1) - 1);
						int a = (int) (255 * Math.min(1, Math.max(0, r + .5 - Math.sqrt(dx * dx + dy * dy))));
						pix.drawPixel(r * 42 + x, y + 2, 0xffffff00 | a);
					}
				}
			}

			// y = 48..191 (0..19) & y = 432..503 (20..29): 72x72 icons
			pix.setColor(Color.WHITE);
			for (Symbol s : Symbol.values()) {
				drawIcon(new Pen(pix, s.ordinal()), s);
			}

			// y = 200..299: fixed sky-blue waveform artwork
			for (int i = 0; i < 65; i++) {
				double t = i / 64.0;
				double envelope = Math.sin(Math.PI * t);
				double beat = .15 + .52 * Math.pow(Math.cos(t * 8 + 1), 4)
						+ .27 * Math.pow(Math.sin(41 * t), 2) + .12 * Math.cos(133 * t);
				int h = (int) (2 + 46 * envelope * beat);
				float r = (float) (0.22 - 0.15 * t);
				float g = (float) (0.74 - 0.20 * t);
				float b = (float) (0.97 + 0.01 * t);
				pix.setColor(r, g, b, (float) (.72 * envelope));
				pix.fillRectangle(3 + i * 7, 250 - h, 3, 2 * h);
			}

			// y = 312..315: horizontal 4px top accent gradient (#38BDF8 -> #128AFA)
			for (int i = 0; i < 460; i++) {
				float t = i / 459f;
				float r = (0x38 + (0x12 - 0x38) * t) / 255f;
				float g = (0xbd + (0x8a - 0xbd) * t) / 255f;
				float b = (0xf8 + (0xfa - 0xf8) * t) / 255f;
				pix.setColor(r, g, b, 1f);
				pix.fillRectangle(4 + i, 312, 1, 4);
			}

			// y = 324..347: anti-aliased 24x24 pure-white circle at x = 4..28
			for (int dy = 0; dy < 24; dy++) {
				for (int dx = 0; dx < 24; dx++) {
					double dist = Math.hypot(dx - 11.5, dy - 11.5);
					int a = (int) Math.round(255.0 * Math.min(1.0, Math.max(0.0, 11.2 - dist)));
					if (a > 0) {
						pix.drawPixel(4 + dx, 324 + dy, 0xffffff00 | a);
					}
				}
			}

			// y = 356..423, x = 4..71: 68x68 anti-aliased vinyl turntable disc
			drawTurntableDisc(pix, 4, 356, 68);

			// y = 356..371, x = 108..123: crisp 1px sharp rect border frame (16x16)
			for (int y = 0; y < 16; y++) {
				for (int x = 0; x < 16; x++) {
					if (x == 0 || x == 15 || y == 0 || y == 15) {
						pix.drawPixel(108 + x, 356 + y, 0xffffffff);
					}
				}
			}

			// y = 356..375, x = 132..151: crisp 1px rounded-5px keycap border frame (20x20)
			drawRoundedBorderMask(pix, 132, 356, 20, 5.0, 1.25);

			// y = 356..375, x = 156..175: crisp 2px rounded-5px locked keycap border frame (20x20)
			drawRoundedBorderMask(pix, 156, 356, 20, 5.0, 2.25);

			// y = 356..391, x = 192..255: strictly-inset 10-degree slanted parallelogram pill (64x36)
			drawSlantedPillMask(pix, 192, 356, 64, 36);

			Texture texture = new Texture(pix, true);
			texture.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
			return texture;
		} finally {
			pix.dispose();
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
				// Outer edge at sd = 0, inner edge at sd = -stroke
				double outerCov = Math.min(1.0, Math.max(0.0, 0.5 - sd));
				double innerCov = Math.min(1.0, Math.max(0.0, 0.5 - (-sd - stroke)));
				double cov = Math.max(0.0, outerCov - (1.0 - innerCov));
				// Simpler exact band: sd in [-stroke, 0]
				double band = Math.min(Math.min(1.0, Math.max(0.0, 0.5 - sd)),
						Math.min(1.0, Math.max(0.0, sd + stroke + 0.5)));
				int a = (int) Math.round(255.0 * Math.max(0.0, Math.min(1.0, Math.max(cov * 0.0, band))));
				if (a > 0) {
					pix.drawPixel(ox + x, oy + y, 0xffffff00 | a);
				}
			}
		}
	}

	/**
	 * Anti-aliased 10-degree slanted parallelogram pill strictly inset inside {@code [0, w) x [0, h)}
	 * so button hitboxes never grow or overlap neighboring controls.
	 */
	private static void drawSlantedPillMask(Pixmap pix, int ox, int oy, int w, int h) {
		final double slope = Math.tan(Math.toRadians(10.0)); // ~0.1763
		final double skew = (h - 2.0) * slope; // ~6.0 px
		for (int y = 0; y < h; y++) {
			// Pixmap y=0 is top; top shifts right (+skew), bottom shifts left (0)
			final double tTop = 1.0 - (y + 0.5) / h;
			final double leftEdge = 1.0 + skew * tTop;
			final double rightEdge = (w - 1.0) - skew * (1.0 - tTop);
			final double yCov = Math.min(1.0, Math.min(y + 0.5, h - y - 0.5));
			for (int x = 0; x < w; x++) {
				final double px = x + 0.5;
				final double leftCov = Math.min(1.0, Math.max(0.0, px - leftEdge + 0.5));
				final double rightCov = Math.min(1.0, Math.max(0.0, rightEdge - px + 0.5));
				final double cov = Math.min(yCov, Math.min(leftCov, rightCov));
				int a = (int) Math.round(255.0 * Math.max(0.0, Math.min(1.0, cov)));
				if (a > 0) {
					pix.drawPixel(ox + x, oy + y, 0xffffff00 | a);
				}
			}
		}
	}

	private static void drawTurntableDisc(Pixmap pix, int ox, int oy, int size) {
		final double c = (size - 1) * 0.5;
		final double outerR = c - 1.0;
		final double[] grooveRadii = { 29.0, 24.5, 20.0, 15.5 };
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
				if (dist > outerR - 1.5) {
					shade = 0.88;
				}
				for (double gr : grooveRadii) {
					final double d = Math.abs(dist - gr);
					if (d < 0.85) {
						shade = Math.min(shade, 0.80 + 0.20 * (d / 0.85));
					}
				}
				if (dist >= 12.5 && dist <= outerR - 2.0) {
					final double angle = Math.atan2(ry, rx);
					final double sector = Math.abs(Math.sin(angle * 4.0));
					if (sector < 0.045) {
						shade = Math.min(shade, 0.90 + 0.10 * (sector / 0.045));
					}
				}
				if (dist <= 11.5) {
					if (dist >= 9.6) {
						shade = Math.min(shade, 0.70);
					} else if (dist <= 3.3) {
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

	/** Icons are drawn once at 3x. Mipmaps keep thin strokes legible on small surfaces. */
	private record Pen(Pixmap pix, int x, int y) {
		Pen(Pixmap p, int i) {
			this(p, (i % 10) * 72, i < 20 ? (48 + (i / 10) * 72) : 432);
		}
		void dot(int a, int b) { pix.fillCircle(x + 3 * a, y + 3 * b, 3); }
		void line(int... points) {
			for (int i = 2; i < points.length; i += 2) {
				int x0 = x + 3 * points[i - 2], y0 = y + 3 * points[i - 1];
				int dx = 3 * (points[i] - points[i - 2]), dy = 3 * (points[i + 1] - points[i - 1]);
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
		}
	}

	@Override
	public void dispose() {
		if (ownsResources && atlas != null) {
			atlas.dispose();
			body.dispose();
			headline.dispose();
			small.dispose();
		}
	}
}
