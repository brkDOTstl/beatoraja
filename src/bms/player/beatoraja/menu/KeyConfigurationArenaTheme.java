package bms.player.beatoraja.menu;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.NinePatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.utils.BaseDrawable;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.scenes.scene2d.utils.NinePatchDrawable;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Disposable;

/**
 * Dual-theme Swiss minimalist visual palette, crisp procedural atlas, and 4K-scaled typography for
 * the native Key 6 {@link KeyConfigurationArenaOverlay}:
 * <ul>
 *   <li>{@link Variant#DARK_MONOCHROME} (Theme A): pure monochrome dark surfaces with inverted
 *       high-contrast focus and right-hand device inspector.</li>
 *   <li>{@link Variant#LIGHT_PAPER_INK} (Theme C): warm paper-white surfaces with deep carbon ink,
 *       narrow right action column, and full-width bottom horizontal device strip.</li>
 * </ul>
 *
 * <p>Strictly zero cyan and zero blue accents across both themes.
 */
public final class KeyConfigurationArenaTheme implements Disposable {

	public enum Variant {
		DARK_MONOCHROME,
		LIGHT_PAPER_INK
	}

	private static final int ATLAS_W = 256;
	private static final int ATLAS_H = 256;
	private static final int SOLID_X = 2, SOLID_Y = 2, SOLID_SZ = 8;
	private static final int BORDER1_X = 14, BORDER1_Y = 2, BORDER1_SZ = 12;
	private static final int BORDER2_X = 32, BORDER2_Y = 2, BORDER2_SZ = 12;
	private static final int CIRCLE_X = 52, CIRCLE_Y = 2, CIRCLE_SZ = 24;
	private static final int PLATTER_X = 4, PLATTER_Y = 40, PLATTER_SZ = 180;

	final Variant variant;
	final int atlasScale;

	// Palette tokens (strictly monochrome / paper-ink; zero cyan/blue)
	final Color cBase, cPanel, cElevated, cHover, cDown;
	final Color cHairline, cStrong, cSubBorder;
	final Color cInk, cInvertedInk, cSecondary, cMuted, cDisabledInk;
	final Color cKeyBlackFill, cKeyBlackBorder, cKeyBlackInk;
	final Color cKeyWhiteFill, cKeyWhiteBorder, cKeyWhiteInk;
	final Color cSelectedFill, cSelectedInk, cSelectedBorder;
	final Color cWaitingFill, cWaitingBorder, cWaitingDot;
	final Color cConflictBg, cConflictInk, cConflictBorder;
	final Color cPlatterTint, cPlatterActiveTint;

	// Typography (Square geometric bold sans-serif via CrispMenuFont)
	final BitmapFont titleBold, keyCodeBold, body, bodyBold, small, smallBold, micro, microBold, tightMicro;

	// Label styles (static ink/semantic + white-base dynamic styles for Actor.setColor tinting)
	final Label.LabelStyle title, heroKey, bodyLbl, bodyBoldLbl, secondaryLbl, mutedLbl;
	final Label.LabelStyle smallLbl, smallBoldLbl, microLbl, microBoldLbl, microSecondaryLbl;
	final Label.LabelStyle tightMicroBoldLbl;
	final Label.LabelStyle invertedSmallBold, invertedMicroBold, conflictSmallBold, conflictMicroBold;
	final Label.LabelStyle selBadgeMicroBold;
	final Label.LabelStyle dynBody, dynBodyBold, dynSmall, dynSmallBold, dynMicro, dynMicroBold, dynTightMicroBold;

	// Button styles
	final TextButton.TextButtonStyle btnPrimary, btnSecondary, btnGhost, btnInverted, btnDanger;
	final TextButton.TextButtonStyle btnSmallSecondary, btnSmallInverted, btnSmallGhost;
	final TextButton.TextButtonStyle btnTightSecondary, btnTightInverted, btnTightGhost;

	// Drawables & textures
	final TextureRegionDrawable solid, circle, platterRegion;
	final Drawable bgBase, bgPanel, bgElevated, bgHairline, bgTransparent;
	final Drawable cardPanel, cardElevated, cardSelected, cardConflict, cardSlotIdle, cardSlotActive;
	final Drawable tagInverted, tagSubtle, tagConflict, tagSelBadge;
	final Drawable keyWhiteIdle, keyBlackIdle, keySelectedBg, keyWaitingBg, keyPressedInvertBg;
	final ScrollPane.ScrollPaneStyle scrollStyle;

	private final Texture atlas;
	private final boolean ownsResources;

	static KeyConfigurationArenaTheme create(String fontPath, Variant variant, float rasterScale) {
		final float effScale = Float.isFinite(rasterScale) ? Math.max(1f, Math.min(3.5f, rasterScale)) : 1f;
		final String[] fallbacks = discoverSquareBoldFallbacks();
		final String effectivePath = (fontPath != null && !fontPath.isBlank())
				? fontPath
				: "font/VL-Gothic-Regular.ttf";
		// Default/bundled effectivePath still picks fallbacks[0] (Dengb.ttf) first when OS fonts exist,
		// while falling back cleanly to bundled VL-Gothic-Regular.ttf if an OS has zero CJK system fonts.
		final BitmapFont titleBold = CrispMenuFont.create(effectivePath, 18, fallbacks, effScale, true);
		final BitmapFont bodyBold = CrispMenuFont.create(effectivePath, 14, fallbacks, effScale, true);
		final BitmapFont smallBold = CrispMenuFont.create(effectivePath, 12, fallbacks, effScale, true);
		final BitmapFont microBold = CrispMenuFont.create(effectivePath, 11, fallbacks, effScale, true);
		final BitmapFont tightMicro = CrispMenuFont.create(effectivePath, 10, fallbacks, effScale, true);
		return new KeyConfigurationArenaTheme(
				variant, effScale,
				titleBold, titleBold, bodyBold, bodyBold, smallBold, smallBold, microBold, microBold, tightMicro,
				null, true);
	}

	static KeyConfigurationArenaTheme withSharedResources(KeyConfigurationArenaTheme primary, Variant variant) {
		return new KeyConfigurationArenaTheme(
				variant, primary.atlasScale,
				primary.titleBold, primary.keyCodeBold, primary.body, primary.bodyBold,
				primary.small, primary.smallBold, primary.micro, primary.microBold, primary.tightMicro,
				primary.atlas, false);
	}

	private static String[] discoverSquareBoldFallbacks() {
		final LinkedHashSet<String> ordered = new LinkedHashSet<>();
		final String winDir = System.getenv("WINDIR");
		final Path fontsDir = Path.of((winDir != null && !winDir.isBlank()) ? winDir : "C:\\Windows", "Fonts");
		final String[] preferred = {
				"Dengb.ttf",
				"simhei.ttf",
				"BIZ-UDGothicB.ttc",
				"YuGothB.ttc",
				"msyhbd.ttc"
		};
		for (String name : preferred) {
			final Path candidate = fontsDir.resolve(name);
			if (Files.isReadable(candidate)) {
				ordered.add(candidate.toString());
			}
		}
		for (String fallback : CrispMenuFont.discoverSystemCjkFallbackFonts()) {
			if (fallback != null && !fallback.isBlank()) {
				ordered.add(fallback);
			}
		}
		final List<String> out = new ArrayList<>(ordered);
		return out.toArray(new String[0]);
	}

	private static int computeAtlasScale(float rasterScale) {
		if (!Float.isFinite(rasterScale)) {
			return 1;
		}
		return Math.max(1, Math.min(3, (int) Math.ceil(rasterScale - 0.05f)));
	}

	private KeyConfigurationArenaTheme(
			Variant variant,
			float rasterScale,
			BitmapFont titleBold,
			BitmapFont keyCodeBold,
			BitmapFont body,
			BitmapFont bodyBold,
			BitmapFont small,
			BitmapFont smallBold,
			BitmapFont micro,
			BitmapFont microBold,
			BitmapFont tightMicro,
			Texture sharedAtlas,
			boolean ownsResources) {
		this.variant = variant != null ? variant : Variant.DARK_MONOCHROME;
		this.atlasScale = computeAtlasScale(rasterScale);
		this.titleBold = titleBold;
		this.keyCodeBold = keyCodeBold;
		this.body = body;
		this.bodyBold = bodyBold;
		this.small = small;
		this.smallBold = smallBold;
		this.micro = micro;
		this.microBold = microBold;
		this.tightMicro = tightMicro;
		this.ownsResources = ownsResources;

		final boolean light = this.variant == Variant.LIGHT_PAPER_INK;
		if (light) {
			// Theme C: Light Paper Ink
			cBase = Color.valueOf("F6F4EF");
			cPanel = Color.valueOf("FFFFFF");
			cElevated = Color.valueOf("EFECE4");
			cHover = Color.valueOf("E6E2D8");
			cDown = Color.valueOf("DDD8CC");
			cHairline = Color.valueOf("D8D4C9");
			cStrong = Color.valueOf("B5B0A3");
			cSubBorder = Color.valueOf("9A9589");
			cInk = Color.valueOf("141413");
			cInvertedInk = Color.valueOf("FFFFFF");
			cSecondary = Color.valueOf("3F3C36");
			cMuted = Color.valueOf("524E47");
			cDisabledInk = Color.valueOf("8A857C");
			cKeyBlackFill = Color.valueOf("141413");
			cKeyBlackBorder = Color.valueOf("141413");
			cKeyBlackInk = Color.valueOf("FFFFFF");
			cKeyWhiteFill = Color.valueOf("FFFFFF");
			cKeyWhiteBorder = Color.valueOf("B5B0A3");
			cKeyWhiteInk = Color.valueOf("141413");
			cSelectedFill = Color.valueOf("FFFFFF");
			cSelectedInk = Color.valueOf("141413");
			cSelectedBorder = Color.valueOf("141413");
			cWaitingFill = Color.valueOf("FFFFFF");
			cWaitingBorder = Color.valueOf("141413");
			cWaitingDot = Color.valueOf("E05A47");
			cConflictBg = Color.valueOf("FFFFFF");
			cConflictInk = Color.valueOf("B5442A");
			cConflictBorder = Color.valueOf("B5442A");
			cPlatterTint = Color.valueOf("141413");
			cPlatterActiveTint = Color.valueOf("141413");
		} else {
			// Theme A: Dark Monochrome
			cBase = Color.valueOf("09090B");
			cPanel = Color.valueOf("111114");
			cElevated = Color.valueOf("18181B");
			cHover = Color.valueOf("222227");
			cDown = Color.valueOf("2C2C33");
			cHairline = Color.valueOf("27272A");
			cStrong = Color.valueOf("3F3F46");
			cSubBorder = Color.valueOf("52525B");
			cInk = Color.valueOf("FAFAFA");
			cInvertedInk = Color.valueOf("09090B");
			cSecondary = Color.valueOf("D4D4D8");
			cMuted = Color.valueOf("C2C2CC");
			cDisabledInk = Color.valueOf("767682");
			cKeyBlackFill = Color.valueOf("09090B");
			cKeyBlackBorder = Color.valueOf("3F3F46");
			cKeyBlackInk = Color.valueOf("FAFAFA");
			cKeyWhiteFill = Color.valueOf("18181B");
			cKeyWhiteBorder = Color.valueOf("3F3F46");
			cKeyWhiteInk = Color.valueOf("FAFAFA");
			cSelectedFill = Color.valueOf("FAFAFA");
			cSelectedInk = Color.valueOf("09090B");
			cSelectedBorder = Color.valueOf("FAFAFA");
			cWaitingFill = Color.valueOf("18181B");
			cWaitingBorder = Color.valueOf("FAFAFA");
			cWaitingDot = Color.valueOf("FAFAFA");
			cConflictBg = Color.valueOf("FAFAFA");
			cConflictInk = Color.valueOf("09090B");
			cConflictBorder = Color.valueOf("FAFAFA");
			cPlatterTint = Color.valueOf("FAFAFA");
			cPlatterActiveTint = Color.valueOf("FAFAFA");
		}

		this.atlas = sharedAtlas != null ? sharedAtlas : buildAtlas(this.atlasScale);
		final int s = this.atlasScale;
		// Sample strict interior center of the 8*s x 8*s solid white patch (>= 3*s white margin on all sides)
		// so Linear filtering NEVER bleeds transparent atlas pixels into solid panels/cards/keys.
		this.solid = new TextureRegionDrawable(new TextureRegion(atlas, (SOLID_X + 3) * s, (SOLID_Y + 3) * s, 1, 1));
		this.circle = new TextureRegionDrawable(new TextureRegion(atlas, CIRCLE_X * s, CIRCLE_Y * s, CIRCLE_SZ * s, CIRCLE_SZ * s));
		this.circle.setMinWidth(CIRCLE_SZ);
		this.circle.setMinHeight(CIRCLE_SZ);
		this.platterRegion = new TextureRegionDrawable(new TextureRegion(atlas, PLATTER_X * s, PLATTER_Y * s, PLATTER_SZ * s, PLATTER_SZ * s));
		this.platterRegion.setMinWidth(PLATTER_SZ);
		this.platterRegion.setMinHeight(PLATTER_SZ);

		// Labels
		title = new Label.LabelStyle(titleBold, cInk);
		heroKey = new Label.LabelStyle(titleBold, cInk);
		bodyLbl = new Label.LabelStyle(body, cInk);
		bodyBoldLbl = new Label.LabelStyle(bodyBold, cInk);
		secondaryLbl = new Label.LabelStyle(body, cSecondary);
		mutedLbl = new Label.LabelStyle(small, cMuted);
		smallLbl = new Label.LabelStyle(small, cInk);
		smallBoldLbl = new Label.LabelStyle(smallBold, cInk);
		microLbl = new Label.LabelStyle(micro, cInk);
		microBoldLbl = new Label.LabelStyle(microBold, cInk);
		microSecondaryLbl = new Label.LabelStyle(micro, cSecondary);
		tightMicroBoldLbl = new Label.LabelStyle(tightMicro, cInk);
		invertedSmallBold = new Label.LabelStyle(smallBold, cInvertedInk);
		invertedMicroBold = new Label.LabelStyle(microBold, cInvertedInk);
		conflictSmallBold = new Label.LabelStyle(smallBold, cConflictInk);
		conflictMicroBold = new Label.LabelStyle(microBold, cConflictInk);
		selBadgeMicroBold = light ? invertedMicroBold : new Label.LabelStyle(microBold, cInk);
		dynBody = new Label.LabelStyle(body, Color.WHITE);
		dynBodyBold = new Label.LabelStyle(bodyBold, Color.WHITE);
		dynSmall = new Label.LabelStyle(small, Color.WHITE);
		dynSmallBold = new Label.LabelStyle(smallBold, Color.WHITE);
		dynMicro = new Label.LabelStyle(micro, Color.WHITE);
		dynMicroBold = new Label.LabelStyle(microBold, Color.WHITE);
		dynTightMicroBold = new Label.LabelStyle(tightMicro, Color.WHITE);

		// Surfaces
		final Color clear = new Color(0f, 0f, 0f, 0f);
		bgBase = solid.tint(cBase);
		bgPanel = solid.tint(cPanel);
		bgElevated = solid.tint(cElevated);
		bgHairline = solid.tint(cHairline);
		bgTransparent = solid.tint(clear);

		cardPanel = sharpBordered(cPanel, cHairline, false);
		cardElevated = sharpBordered(cElevated, cStrong, false);
		cardSelected = sharpBordered(light ? cPanel : cElevated, cInk, true);
		cardConflict = sharpBordered(cConflictBg, cConflictBorder, true);
		cardSlotIdle = sharpBordered(light ? cPanel : cElevated, cHairline, false);
		cardSlotActive = sharpBordered(light ? cPanel : cElevated, cInk, true);

		tagInverted = solid.tint(cInk);
		tagSubtle = sharpBordered(cElevated, cHairline, false);
		tagConflict = solid.tint(light ? cConflictBorder : cInk);
		tagSelBadge = light ? tagInverted : solid.tint(cInvertedInk);

		keyWhiteIdle = sharpBordered(cKeyWhiteFill, cKeyWhiteBorder, false);
		keyBlackIdle = sharpBordered(cKeyBlackFill, cKeyBlackBorder, false);
		keySelectedBg = sharpBordered(cSelectedFill, cSelectedBorder, true);
		keyWaitingBg = sharpBordered(cWaitingFill, cStrong, false);
		keyPressedInvertBg = sharpBordered(cInk, cInk, true);

		// Buttons (sharp Swiss geometry, 0-2px crisp hairline borders)
		final Color disabledFill = light ? Color.valueOf("EAE7DF") : Color.valueOf("141417");
		final Color disabledBorder = light ? Color.valueOf("DCD8CE") : Color.valueOf("222226");
		final Color invHover = light ? Color.valueOf("2A2A28") : Color.valueOf("E4E4E7");
		final Color invDown = light ? Color.valueOf("3C3C39") : Color.valueOf("D4D4D8");

		btnPrimary = sharpButton(smallBold, cInk, invHover, invDown, cInk, disabledFill, disabledBorder,
				cInvertedInk, cInvertedInk, cDisabledInk);
		btnInverted = sharpButton(smallBold, cInk, invHover, invDown, cInk, disabledFill, disabledBorder,
				cInvertedInk, cInvertedInk, cDisabledInk);
		btnSecondary = sharpButton(small, cElevated, cHover, cDown, cStrong, disabledFill, disabledBorder,
				cInk, cInk, cDisabledInk);
		btnGhost = sharpButton(small, cPanel, cHover, cDown, cHairline, disabledFill, disabledBorder,
				cInk, cInk, cDisabledInk);
		btnDanger = sharpButton(smallBold, light ? Color.valueOf("FFF5F3") : cElevated, cHover, cDown,
				light ? cConflictBorder : cStrong, disabledFill, disabledBorder,
				light ? cConflictInk : cInk, light ? cConflictInk : cInk, cDisabledInk);

		btnSmallSecondary = sharpButton(microBold, cElevated, cHover, cDown, cStrong, disabledFill, disabledBorder,
				cInk, cInk, cDisabledInk);
		btnSmallInverted = sharpButton(microBold, cInk, invHover, invDown, cInk, disabledFill, disabledBorder,
				cInvertedInk, cInvertedInk, cDisabledInk);
		btnSmallGhost = sharpButton(micro, cPanel, cHover, cDown, cHairline, disabledFill, disabledBorder,
				cSecondary, cInk, cDisabledInk);

		btnTightSecondary = sharpButton(tightMicro, cElevated, cHover, cDown, cStrong, disabledFill, disabledBorder,
				cInk, cInk, cDisabledInk);
		btnTightInverted = sharpButton(tightMicro, cInk, invHover, invDown, cInk, disabledFill, disabledBorder,
				cInvertedInk, cInvertedInk, cDisabledInk);
		btnTightGhost = sharpButton(tightMicro, cPanel, cHover, cDown, cHairline, disabledFill, disabledBorder,
				cSecondary, cInk, cDisabledInk);

		final Drawable track = solid.tint(light ? Color.valueOf("E5E1D7") : Color.valueOf("18181B"));
		final Drawable knob = solid.tint(light ? Color.valueOf("A8A397") : Color.valueOf("52525B"));
		track.setMinWidth(5f);
		knob.setMinWidth(5f);
		knob.setMinHeight(26f);
		scrollStyle = new ScrollPane.ScrollPaneStyle(null, null, null, track, knob);
	}

	Drawable sharpBordered(Color fill, Color border, boolean thick) {
		final Drawable fillDraw = fill != null && fill.a > 0.005f ? solid.tint(fill) : bgTransparent;
		if (border == null || border.a <= 0.005f) {
			return fillDraw;
		}
		final NinePatchDrawable rim = borderPatch(thick, border);
		return fill != null && fill.a > 0.005f ? new LayeredDrawable(fillDraw, rim) : rim;
	}

	private NinePatchDrawable borderPatch(boolean thick, Color color) {
		final int s = atlasScale;
		final int x = thick ? BORDER2_X : BORDER1_X;
		final int y = thick ? BORDER2_Y : BORDER1_Y;
		final int sz = thick ? BORDER2_SZ : BORDER1_SZ;
		final int split = thick ? 3 : 2;
		final NinePatch patch = new NinePatch(
				new TextureRegion(atlas, x * s, y * s, sz * s, sz * s),
				split * s, split * s, split * s, split * s);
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

	private TextButton.TextButtonStyle sharpButton(
			BitmapFont font,
			Color up, Color over, Color down, Color border,
			Color disabledFill, Color disabledBorder,
			Color ink, Color overInk, Color disabledInk) {
		final TextButton.TextButtonStyle st = new TextButton.TextButtonStyle();
		st.font = font;
		st.up = sharpBordered(up, border, false);
		st.over = sharpBordered(over, border, false);
		st.down = sharpBordered(down, border, false);
		st.disabled = sharpBordered(disabledFill, disabledBorder, false);
		st.fontColor = ink;
		st.overFontColor = overInk;
		st.downFontColor = overInk;
		st.disabledFontColor = disabledInk;
		return st;
	}

	/**
	 * Draws a crisp 2px animated dashed outline around {@code [x, y, w, h]} with zero allocations.
	 */
	void drawDashedRect(
			Batch batch, float x, float y, float w, float h,
			float thickness, float dashLen, float gapLen, float phasePx,
			Color color, float alpha) {
		if (w <= 2f || h <= 2f || alpha <= 0.005f) {
			return;
		}
		final Color prev = batch.getColor();
		final float pr = prev.r, pg = prev.g, pb = prev.b, pa = prev.a;
		batch.setColor(color.r, color.g, color.b, color.a * alpha);
		final float step = Math.max(2f, dashLen + gapLen);
		final float offset = ((phasePx % step) + step) % step;

		// Top edge (left -> right)
		drawDashedH(batch, x, y + h - thickness, w, thickness, dashLen, step, offset);
		// Bottom edge (left -> right)
		drawDashedH(batch, x, y, w, thickness, dashLen, step, step - offset);
		// Left edge (bottom -> top)
		drawDashedV(batch, x, y, h, thickness, dashLen, step, offset);
		// Right edge (bottom -> top)
		drawDashedV(batch, x + w - thickness, y, h, thickness, dashLen, step, step - offset);

		batch.setColor(pr, pg, pb, pa);
	}

	private void drawDashedH(Batch batch, float x, float y, float len, float t, float dash, float step, float phase) {
		float pos = -phase;
		while (pos < len) {
			final float segStart = Math.max(0f, pos);
			final float segEnd = Math.min(len, pos + dash);
			if (segEnd > segStart + 0.25f) {
				solid.draw(batch, x + segStart, y, segEnd - segStart, t);
			}
			pos += step;
		}
	}

	private void drawDashedV(Batch batch, float x, float y, float len, float t, float dash, float step, float phase) {
		float pos = -phase;
		while (pos < len) {
			final float segStart = Math.max(0f, pos);
			final float segEnd = Math.min(len, pos + dash);
			if (segEnd > segStart + 0.25f) {
				solid.draw(batch, x, y + segStart, t, segEnd - segStart);
			}
			pos += step;
		}
	}

	/** Draws a crisp solid 2px frame outline around {@code [x, y, w, h]}. */
	void drawSolidFrame(Batch batch, float x, float y, float w, float h, float thickness, Color color, float alpha) {
		if (w <= 2f || h <= 2f || alpha <= 0.005f) {
			return;
		}
		final Color prev = batch.getColor();
		final float pr = prev.r, pg = prev.g, pb = prev.b, pa = prev.a;
		batch.setColor(color.r, color.g, color.b, color.a * alpha);
		solid.draw(batch, x, y + h - thickness, w, thickness);
		solid.draw(batch, x, y, w, thickness);
		solid.draw(batch, x, y, thickness, h);
		solid.draw(batch, x + w - thickness, y, thickness, h);
		batch.setColor(pr, pg, pb, pa);
	}

	private static Texture buildAtlas(int s) {
		final Pixmap pix = new Pixmap(ATLAS_W * s, ATLAS_H * s, Pixmap.Format.RGBA8888);
		pix.setBlending(Pixmap.Blending.None);
		try {
			// 1. Solid white patch (8*s x 8*s so center pixel has >= 3*s opaque white margin on all sides)
			for (int dy = 0; dy < SOLID_SZ * s; dy++) {
				for (int dx = 0; dx < SOLID_SZ * s; dx++) {
					pix.drawPixel(SOLID_X * s + dx, SOLID_Y * s + dy, 0xffffffff);
				}
			}

			// 2. Sharp 1px NinePatch border
			drawSharpBorder(pix, BORDER1_X * s, BORDER1_Y * s, BORDER1_SZ * s, s);

			// 3. Sharp 2px NinePatch border
			drawSharpBorder(pix, BORDER2_X * s, BORDER2_Y * s, BORDER2_SZ * s, 2 * s);

			// 4. Anti-aliased circle (for status dots / spindle)
			final int circlePhys = CIRCLE_SZ * s;
			final double cHalf = (circlePhys - 1) * 0.5;
			final double cRad = 10.8 * s;
			for (int y = 0; y < circlePhys; y++) {
				for (int x = 0; x < circlePhys; x++) {
					final double dist = Math.hypot(x - cHalf, y - cHalf);
					final int a = (int) Math.round(255.0 * Math.min(1.0, Math.max(0.0, cRad - dist)));
					if (a > 0) {
						pix.drawPixel(CIRCLE_X * s + x, CIRCLE_Y * s + y, 0xffffff00 | a);
					}
				}
			}

			// 5. Procedural asymmetric architectural Turntable Platter (monochrome white alpha mask)
			drawTurntablePlatter(pix, PLATTER_X * s, PLATTER_Y * s, PLATTER_SZ * s, s);

			final Texture tex = new Texture(pix, false);
			tex.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
			return tex;
		} finally {
			pix.dispose();
		}
	}

	private static void drawSharpBorder(Pixmap pix, int ox, int oy, int size, int thickness) {
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				if (x < thickness || x >= size - thickness || y < thickness || y >= size - thickness) {
					pix.drawPixel(ox + x, oy + y, 0xffffffff);
				}
			}
		}
	}

	/**
	 * Draws a crisp Swiss asymmetric vinyl platter alpha mask:
	 * outer crisp ring, concentric groove arcs (with asymmetric breaks so live rotation is
	 * immediately readable), radial index notch at 12 o'clock, secondary tick at 6 o'clock,
	 * inner ring, and center spindle.
	 */
	private static void drawTurntablePlatter(Pixmap pix, int ox, int oy, int size, int s) {
		final double cx = (size - 1) * 0.5;
		final double cy = (size - 1) * 0.5;
		final double outerR = (size * 0.5) - 2.0 * s;
		final double strokeThick = 1.6 * s;
		final double strokeFine = 1.0 * s;
		final double groove1 = outerR * 0.84;
		final double groove2 = outerR * 0.68;
		final double groove3 = outerR * 0.52;
		final double hubR = outerR * 0.25;
		final double spindleR = outerR * 0.08;

		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				final double dx = x - cx;
				final double dy = y - cy;
				final double dist = Math.hypot(dx, dy);
				final double angle = Math.atan2(dy, dx); // -PI..PI

				double cov = 0.0;
				// Subtle disc fill (very light translucency so platter reads as physical surface)
				if (dist <= outerR) {
					cov = Math.max(cov, 0.06 * clamp01(outerR - dist + 0.5));
				}
				// Outer rim (crisp 1.6px)
				cov = Math.max(cov, 0.90 * ringCov(dist, outerR - strokeThick * 0.5, strokeThick));
				// Asymmetric groove arc 1 (240 deg arc)
				if (angle > -2.3 && angle < 1.9) {
					cov = Math.max(cov, 0.42 * ringCov(dist, groove1, strokeFine));
				}
				// Asymmetric groove arc 2 (opposite quadrant arc)
				if (angle < -0.4 || angle > 2.1) {
					cov = Math.max(cov, 0.34 * ringCov(dist, groove2, strokeFine));
				}
				// Groove 3 (full subtle ring)
				cov = Math.max(cov, 0.26 * ringCov(dist, groove3, strokeFine));
				// Center hub ring
				cov = Math.max(cov, 0.85 * ringCov(dist, hubR, strokeThick * 0.85));
				// Solid spindle dot
				cov = Math.max(cov, 0.95 * clamp01(spindleR - dist + 0.5));

				// Primary radial index bar (12 o'clock: dy < 0, |dx| <= 1.6*s)
				if (dy < -hubR - 2.0 * s && dy > -outerR + 3.0 * s) {
					final double barCov = clamp01((1.6 * s) - Math.abs(dx) + 0.5);
					cov = Math.max(cov, 0.95 * barCov);
				}
				// Secondary opposing marker tick (6 o'clock, shorter)
				if (dy > groove2 + 2.0 * s && dy < outerR - 3.0 * s) {
					final double barCov = clamp01((1.1 * s) - Math.abs(dx) + 0.5);
					cov = Math.max(cov, 0.55 * barCov);
				}
				// Tertiary 3-o'clock / 9-o'clock subtle ticks
				if (Math.abs(dx) > groove1 + 2.0 * s && Math.abs(dx) < outerR - 3.0 * s) {
					final double barCov = clamp01((0.9 * s) - Math.abs(dy) + 0.5);
					cov = Math.max(cov, 0.40 * barCov);
				}
				// Crisp off-center vinyl positioning dot (~2 o'clock at 70% radius) for unmistakable CW/CCW spin
				final double dotCx = outerR * 0.70 * 0.8660254;
				final double dotCy = -outerR * 0.70 * 0.50;
				final double dotDist = Math.hypot(dx - dotCx, dy - dotCy);
				cov = Math.max(cov, 0.95 * clamp01((4.5 * s) - dotDist + 0.5));

				final int a = (int) Math.round(255.0 * clamp01(cov));
				if (a > 0) {
					pix.drawPixel(ox + x, oy + y, 0xffffff00 | a);
				}
			}
		}
	}

	private static double ringCov(double dist, double radius, double thickness) {
		return clamp01(thickness * 0.5 + 0.5 - Math.abs(dist - radius));
	}

	private static double clamp01(double v) {
		return Math.max(0.0, Math.min(1.0, v));
	}

	@Override
	public void dispose() {
		if (!ownsResources) {
			return;
		}
		if (atlas != null) {
			atlas.dispose();
		}
		disposeFont(titleBold);
		if (keyCodeBold != titleBold) disposeFont(keyCodeBold);
		disposeFont(bodyBold);
		if (body != bodyBold) disposeFont(body);
		disposeFont(smallBold);
		if (small != smallBold) disposeFont(small);
		disposeFont(microBold);
		if (micro != microBold) disposeFont(micro);
		disposeFont(tightMicro);
	}

	private static void disposeFont(BitmapFont font) {
		if (font != null) {
			font.dispose();
		}
	}

	private static final class LayeredDrawable extends BaseDrawable {
		private final Drawable base;
		private final Drawable top;

		LayeredDrawable(Drawable base, Drawable top) {
			this.base = base;
			this.top = top;
			setMinWidth(0f);
			setMinHeight(0f);
		}

		@Override
		public void draw(Batch batch, float x, float y, float width, float height) {
			base.draw(batch, x, y, width, height);
			top.draw(batch, x, y, width, height);
		}
	}
}
