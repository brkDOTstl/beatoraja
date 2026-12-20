package bms.player.beatoraja.menu;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.NinePatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.scenes.scene2d.utils.NinePatchDrawable;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Disposable;

/** Shared Scene2D palette, typography and one small, skin-independent texture atlas. */
final class MenuTheme implements Disposable {
	static final Color INK = Color.valueOf("06181c"),
			TEXT = Color.valueOf("f3f7fd"),
			SOFT = Color.valueOf("b8c6da"),
			MUTED = Color.valueOf("7f91ab"),
			MINT = Color.valueOf("32e8d8"),
			COBALT = Color.valueOf("3b8cff"),
			PINK = Color.valueOf("ff5d78"),
			GOLD = Color.valueOf("ffbe55"),
			OUTLINE = Color.valueOf("263549"),
			SURFACE = Color.valueOf("0f141e"),
			SIDEBAR = Color.valueOf("0a0e16"),
			SUBTLE = Color.valueOf("141c28"),
			ROW_BG = Color.valueOf("192232"),
			ACTIVE = Color.valueOf("163344"),
			RULE = Color.valueOf("1e2a3c");

	enum Symbol {
		PLAY, RETRY, STOP, MIXER, LAYERS, PRESET, USER, POWER, BACK, NEXT,
		CLOSE, GRIP, SOUND, KEYS, SYSTEM, HOME, RANDOM, RESET, LOCK, LIBRARY
	}

	final BitmapFont body, headline, small;
	final Label.LabelStyle title, normal, emphasis, secondary, faint, accent, hint, error;
	final TextButton.TextButtonStyle action, primary, quiet, danger, link, focusAction;
	final TextButton.TextButtonStyle navIdle, navActive, navDanger, miniIconBtn;
	final TextButton.TextButtonStyle navIdleCompact, navActiveCompact, navDangerCompact;
	final TextButton.TextButtonStyle segmentedItem, segmentedItemActive;
	final TextButton.TextButtonStyle keyWhite, keyWhiteSelected, keyWhiteLocked;
	final TextButton.TextButtonStyle keyBlue, keyBlueSelected, keyBlueLocked;
	final TextButton.TextButtonStyle keyScratch, keyScratchSelected, keyScratchLocked;
	final TextButton.TextButtonStyle[] keyPopn;
	final TextButton.TextButtonStyle keySelected, keyLocked;
	final ScrollPane.ScrollPaneStyle scroll;
	final TextureRegionDrawable solid, circle, turntable;
	final Drawable panel, rim, shadow, section, row, selected, banner, keycap;
	final Drawable sidebarBg, cardBg, cardBorder, accentStripV, topAccent;
	final Drawable alertIdle, alertWarn, alertError, alertAccent;
	final Drawable pillTrackOff, pillTrackOn, pillTrackDisabled;
	final Drawable sliderTrack, sliderFill, sliderFillWarn, segmentedBg;
	private final Texture atlas;

	MenuTheme(BitmapFont body, BitmapFont headline, BitmapFont small) {
		this(body, headline, small, null);
	}

	/** The public SkinSettingsPanel constructor can still borrow its original one-pixel drawable. */
	MenuTheme(BitmapFont body, BitmapFont headline, BitmapFont small, TextureRegionDrawable borrowed) {
		this.body = body;
		this.headline = headline;
		this.small = small;
		atlas = borrowed == null ? makeAtlas() : null;
		solid = borrowed != null ? borrowed : new TextureRegionDrawable(new TextureRegion(atlas, 16 * 42 + 17, 19, 1, 1));
		circle = atlas == null ? solid : new TextureRegionDrawable(new TextureRegion(atlas, 4, 324, 24, 24));
		turntable = atlas == null ? circle : new TextureRegionDrawable(new TextureRegion(atlas, 4, 356, 68, 68));
		topAccent = atlas == null ? solid.tint(MINT) : new TextureRegionDrawable(new TextureRegion(atlas, 4, 312, 460, 4));

		title = new Label.LabelStyle(headline, TEXT);
		normal = new Label.LabelStyle(body, TEXT);
		emphasis = new Label.LabelStyle(body, MINT);
		secondary = new Label.LabelStyle(small, SOFT);
		faint = new Label.LabelStyle(small, MUTED);
		accent = new Label.LabelStyle(small, MINT);
		hint = new Label.LabelStyle(small, GOLD);
		error = new Label.LabelStyle(small, PINK);

		panel = round(16, SURFACE);
		rim = round(16, OUTLINE);
		shadow = round(16, Color.valueOf("04091688"));
		section = round(10, SUBTLE);
		row = round(8, ROW_BG);
		selected = round(8, ACTIVE);
		banner = round(8, Color.valueOf("362816"));
		keycap = round(5, Color.valueOf("233044"));

		sidebarBg = round(12, SIDEBAR);
		cardBg = round(10, SUBTLE);
		cardBorder = round(10, Color.valueOf("212f42"));
		accentStripV = solid.tint(MINT);
		alertIdle = round(8, Color.valueOf("131c29"));
		alertWarn = round(8, Color.valueOf("362816"));
		alertError = round(8, Color.valueOf("381b25"));
		alertAccent = round(8, Color.valueOf("122c33"));

		pillTrackOff = round(12, Color.valueOf("2a374b"));
		pillTrackOn = round(12, Color.valueOf("20bcae"));
		pillTrackDisabled = round(12, Color.valueOf("1c2533"));
		sliderTrack = round(3, Color.valueOf("233044"));
		sliderFill = round(3, MINT);
		sliderFillWarn = round(3, GOLD);
		segmentedBg = round(8, Color.valueOf("0c1119"));

		action = button(body, "1b2637", "26354c", "151e2c", TEXT);
		primary = button(body, "32e8d8", "68f4e8", "20c4b6", INK);
		quiet = button(small, "202c3d", "2d3d54", "17202e", TEXT);
		danger = button(small, "381e28", "542a38", "2b161e", PINK);
		focusAction = button(small, "173e48", "1f505d", "123139", MINT);
		link = button(small, "00000000", "253449", "192332", SOFT);

		navIdle = button(body, "0a0e1600", "172233", "121b29", SOFT);
		navActive = button(body, "162c3b", "1c3749", "122532", TEXT);
		navDanger = button(body, "0a0e1600", "381f29", "2b1720", PINK);
		navIdleCompact = buttonRadius(small, 7, "0a0e1600", "172233", "121b29", SOFT);
		navActiveCompact = buttonRadius(small, 7, "162c3b", "1c3749", "122532", TEXT);
		navDangerCompact = buttonRadius(small, 7, "0a0e1600", "381f29", "2b1720", PINK);
		miniIconBtn = button(small, "1d2838", "2b3b52", "16202d", SOFT);
		segmentedItem = button(small, "00000000", "1b2738", "15202e", SOFT);
		segmentedItemActive = button(small, "18424d", "1f525f", "143740", MINT);

		keyWhite = buttonRadius(small, 5, "e9eff8", "f7faff", "cfd9e8", INK);
		keyWhiteSelected = buttonRadius(small, 5, "ffbe55", "ffd080", "e0a038", INK);
		keyWhiteLocked = buttonRadius(small, 5, "32e8d8", "68f4e8", "20c4b6", INK);
		keyBlue = buttonRadius(small, 5, "2a6be0", "3e80f5", "1e55ba", TEXT);
		keyBlueSelected = buttonRadius(small, 5, "ffbe55", "ffd080", "e0a038", INK);
		keyBlueLocked = buttonRadius(small, 5, "25c4d8", "4ad8ea", "1aa2b5", INK);
		keyScratch = discButton(small, "d93c5c", "eb4f6f", "b82d4a", TEXT);
		keyScratchSelected = discButton(small, "ffbe55", "ffd080", "e0a038", INK);
		keyScratchLocked = discButton(small, "32e8d8", "68f4e8", "20c4b6", INK);
		keyPopn = new TextButton.TextButtonStyle[] {
				buttonRadius(small, 5, "eef3fa", "ffffff", "d2dceb", INK),
				buttonRadius(small, 5, "f5cd47", "ffdc6b", "d6ae2e", INK),
				buttonRadius(small, 5, "3ec96b", "58de84", "2da654", INK),
				buttonRadius(small, 5, "3a86ff", "5c9cff", "276ad9", TEXT),
				buttonRadius(small, 5, "eb4d68", "ff6982", "c93850", TEXT)
		};
		keySelected = keyWhiteSelected;
		keyLocked = keyWhiteLocked;

		Drawable track = solid.tint(Color.valueOf("151e2c"));
		Drawable knob = round(3, Color.valueOf("3d506b"));
		track.setMinWidth(6f);
		knob.setMinWidth(6f);
		knob.setMinHeight(28f);
		scroll = new ScrollPane.ScrollPaneStyle(null, null, null, track, knob);
	}

	TextButton.TextButtonStyle button(BitmapFont font, String up, String hover, String down, Color color) {
		return buttonRadius(font, 7, up, hover, down, color);
	}

	TextButton.TextButtonStyle buttonRadius(BitmapFont font, int radius, String up, String hover, String down, Color color) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		s.up = round(radius, Color.valueOf(up));
		s.over = round(radius, Color.valueOf(hover));
		s.down = round(radius, Color.valueOf(down));
		s.disabled = round(radius, Color.valueOf("1a2330"));
		s.font = font;
		s.fontColor = color;
		s.disabledFontColor = Color.valueOf("61728a");
		return s;
	}

	private TextButton.TextButtonStyle discButton(BitmapFont font, String up, String hover, String down, Color color) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		s.up = turntable.tint(Color.valueOf(up));
		s.over = turntable.tint(Color.valueOf(hover));
		s.down = turntable.tint(Color.valueOf(down));
		s.disabled = turntable.tint(Color.valueOf("1a2330"));
		s.font = font;
		s.fontColor = color;
		s.disabledFontColor = Color.valueOf("61728a");
		return s;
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
		Image icon = new Image(new TextureRegion(atlas, (index % 10) * 72, 48 + (index / 10) * 72, 72, 72));
		icon.setColor(tint);
		icon.setTouchable(Touchable.disabled);
		return icon;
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

	private static Texture makeAtlas() {
		Pixmap pix = new Pixmap(720, 456, Pixmap.Format.RGBA8888);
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

			// y = 48..192: 20 crisp 72x72 icons (2 rows x 10 cols)
			pix.setColor(Color.WHITE);
			for (Symbol s : Symbol.values()) drawIcon(new Pen(pix, s.ordinal()), s);

			// y = 200..300: fixed electric-cyan -> cobalt waveform artwork
			for (int i = 0; i < 65; i++) {
				double t = i / 64.0;
				double envelope = Math.sin(Math.PI * t);
				double beat = .15 + .52 * Math.pow(Math.cos(t * 8 + 1), 4)
						+ .27 * Math.pow(Math.sin(41 * t), 2) + .12 * Math.cos(133 * t);
				int h = (int) (2 + 46 * envelope * beat);
				float r = (float) (0.20 + 0.03 * t);
				float g = (float) (0.91 - 0.36 * t);
				float b = (float) (0.85 + 0.15 * t);
				pix.setColor(r, g, b, (float) (.70 * envelope));
				pix.fillRectangle(3 + i * 7, 250 - h, 3, 2 * h);
			}

			// y = 312..316: horizontal 4px top accent gradient (#2ce6d6 -> #3b8cff)
			for (int i = 0; i < 460; i++) {
				float t = i / 459f;
				float r = (0x2c + (0x3b - 0x2c) * t) / 255f;
				float g = (0xe6 + (0x8c - 0xe6) * t) / 255f;
				float b = (0xd6 + (0xff - 0xd6) * t) / 255f;
				pix.setColor(r, g, b, 1f);
				pix.fillRectangle(4 + i, 312, 1, 4);
			}

			// y = 324..348: anti-aliased 24x24 pure-white circle at x = 4..28
			for (int dy = 0; dy < 24; dy++) {
				for (int dx = 0; dx < 24; dx++) {
					double dist = Math.hypot(dx - 11.5, dy - 11.5);
					int a = (int) Math.round(255.0 * Math.min(1.0, Math.max(0.0, 11.2 - dist)));
					if (a > 0) {
						pix.drawPixel(4 + dx, 324 + dy, 0xffffff00 | a);
					}
				}
			}

			// y = 356..424: anti-aliased 68x68 circular vinyl turntable disc at x = 4..72 (pure white grayscale for tinting)
			final double[] grooveRadii = { 15.5, 19.5, 23.5, 27.5 };
			for (int dy = 0; dy < 68; dy++) {
				for (int dx = 0; dx < 68; dx++) {
					double rx = dx - 33.5;
					double ry = dy - 33.5;
					double dist = Math.hypot(rx, ry);
					double alpha = Math.min(1.0, Math.max(0.0, 33.0 - dist));
					if (alpha <= 0.0) {
						continue;
					}
					double lum;
					if (dist < 3.6) {
						double holeFade = Math.min(1.0, Math.max(0.0, (dist - 2.8) / 0.8));
						lum = 0.50 + 0.30 * holeFade;
					} else if (dist < 9.5) {
						lum = 0.82;
					} else if (dist < 11.5) {
						lum = 0.66;
					} else if (dist < 30.2) {
						lum = 0.91;
						for (double gr : grooveRadii) {
							double gd = Math.abs(dist - gr);
							if (gd < 0.85) {
								lum -= 0.14 * (1.0 - gd / 0.85);
							}
						}
						if (dist >= 13.0 && dist <= 29.0) {
							double deg = Math.toDegrees(Math.atan2(ry, rx));
							double mod = Math.abs(((deg % 45.0) + 67.5) % 45.0 - 22.5);
							if (mod < 2.2) {
								lum += 0.06 * (1.0 - mod / 2.2);
							}
						}
					} else {
						lum = 0.98;
					}
					int v = Math.max(0, Math.min(255, (int) Math.round(lum * 255.0)));
					int a = Math.max(0, Math.min(255, (int) Math.round(alpha * 255.0)));
					pix.drawPixel(4 + dx, 356 + dy, (v << 24) | (v << 16) | (v << 8) | a);
				}
			}

			Texture texture = new Texture(pix, true);
			texture.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
			return texture;
		} finally {
			pix.dispose();
		}
	}

	/** Icons are drawn once at 3x. Mipmaps keep thin strokes legible on small surfaces. */
	private record Pen(Pixmap pix, int x, int y) {
		Pen(Pixmap p, int i) { this(p, i % 10 * 72, 48 + i / 10 * 72); }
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
				p.line(3, 20, 21, 20);
			}
		}
	}

	@Override public void dispose() {
		if (atlas != null) {
			atlas.dispose();
			body.dispose();
			headline.dispose();
			small.dispose();
		}
	}
}
