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
	static final Color INK = Color.valueOf("0a2226"), TEXT = Color.valueOf("f2f6fc"),
			SOFT = Color.valueOf("b5c1d4"), MUTED = Color.valueOf("98a8be"),
			MINT = Color.valueOf("64ebce"), PINK = Color.valueOf("ff9299"),
			GOLD = Color.valueOf("ffcd87"), OUTLINE = Color.valueOf("384557"),
			SURFACE = Color.valueOf("121925"), SUBTLE = Color.valueOf("192332"),
			ACTIVE = Color.valueOf("1d393f"), RULE = Color.valueOf("2b3545");

	enum Symbol { PLAY, RETRY, STOP, MIXER, LAYERS, PRESET, USER, POWER, BACK, NEXT, CLOSE, GRIP, SOUND, KEYS, SYSTEM }

	final BitmapFont body, headline, small;
	final Label.LabelStyle title, normal, emphasis, secondary, faint, accent, hint, error;
	final TextButton.TextButtonStyle action, primary, quiet, danger, link, focusAction;
	final ScrollPane.ScrollPaneStyle scroll;
	final TextureRegionDrawable solid;
	final Drawable panel, rim, shadow, section, row, selected, banner, keycap;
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
		shadow = round(16, Color.valueOf("04091673"));
		section = round(10, SUBTLE);
		row = round(8, Color.valueOf("1a2534"));
		selected = round(8, ACTIVE);
		banner = round(8, Color.valueOf("362e28"));
		keycap = round(5, Color.valueOf("2c3849"));
		action = button(body, "223043", "2e4057", "182232", TEXT);
		primary = button(body, "64ebce", "91ffe5", "44cbb0", INK);
		quiet = button(small, "293647", "3a4e66", "202936", TEXT);
		danger = button(small, "382731", "5d353f", "2e2029", PINK);
		focusAction = button(small, "225049", "2a6459", "193c36", MINT);
		link = button(small, "00000000", "304053", "202936", SOFT);
		Drawable track = solid.tint(Color.valueOf("1d2839"));
		Drawable knob = round(3, Color.valueOf("56687e"));
		track.setMinWidth(6f);
		knob.setMinWidth(6f);
		knob.setMinHeight(28f);
		scroll = new ScrollPane.ScrollPaneStyle(null, null, null, track, knob);
	}

	TextButton.TextButtonStyle button(BitmapFont font, String up, String hover, String down, Color color) {
		TextButton.TextButtonStyle s = new TextButton.TextButtonStyle();
		s.up = round(7, Color.valueOf(up));
		s.over = round(7, Color.valueOf(hover));
		s.down = round(7, Color.valueOf(down));
		s.disabled = round(7, Color.valueOf("202a38"));
		s.font = font;
		s.fontColor = color;
		s.disabledFontColor = Color.valueOf("768599");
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
		Pixmap pix = new Pixmap(720, 304, Pixmap.Format.RGBA8888);
		pix.setBlending(Pixmap.Blending.None);
		try {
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
			pix.setColor(Color.WHITE);
			for (Symbol s : Symbol.values()) drawIcon(new Pen(pix, s.ordinal()), s);
			// Fixed artwork, independent of song content and play timing.
			for (int i = 0; i < 65; i++) {
				double t = i / 64.0;
				double envelope = Math.sin(Math.PI * t);
				double beat = .15 + .52 * Math.pow(Math.cos(t * 8 + 1), 4)
						+ .27 * Math.pow(Math.sin(41 * t), 2) + .12 * Math.cos(133 * t);
				int h = (int) (2 + 46 * envelope * beat);
				pix.setColor(.35f, (float)(.93 - .31 * t), .92f, (float)(.68 * envelope));
				pix.fillRectangle(3 + i * 7, 250 - h, 3, 2 * h);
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
				pix.fillCircle(x + cx * 3 + (int)Math.round(3 * radius * Math.cos(rad)),
						y + cy * 3 + (int)Math.round(3 * radius * Math.sin(rad)), 2);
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
			case PRESET -> { for (int i : new int[]{4, 14}) for (int j : new int[]{4, 14})
				p.line(i, j, i+6, j, i+6, j+6, i, j+6, i, j); }
			case USER -> { p.arc(12, 8, 4, 0, 360); p.arc(12, 21, 8, 180, 360); }
			case POWER -> { p.arc(12, 13, 8, -54, 234); p.line(12, 3, 12, 11); }
			case BACK -> p.line(14, 5, 7, 12, 14, 19);
			case NEXT -> p.line(9, 5, 16, 12, 9, 19);
			case CLOSE -> { p.line(6, 6, 18, 18); p.line(6, 18, 18, 6); }
			case GRIP -> { for (int i : new int[]{8, 15}) for (int j : new int[]{5, 12, 19}) p.dot(i, j); }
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
