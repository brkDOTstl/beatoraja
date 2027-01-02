package bms.player.beatoraja.menu;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.BitmapFontCache;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.Array;

import bms.player.beatoraja.skin.SystemFontFactory;

/**
 * Crisp Stitch E/F menu font factory (Recipe E Regular + Recipe G Selective Bold) with
 * UI glyph pre-warming and true physical-framebuffer-pixel quad snapping.
 *
 * <p>All primary UI glyphs are rasterized at {@code Math.round(logicalSize * rasterScale)} using
 * {@link FreeTypeFontGenerator.Hinting#AutoSlight}, {@code gamma = 1.0f}, {@code renderCount = 1},
 * and {@link Texture.TextureFilter#Linear}, while dynamic song/skin text still resolves lazily via
 * {@link SystemFontFactory}'s on-demand fallback chain. At draw time, {@link PhysicalSnappedFontCache}
 * snaps each glyph quad's origin to exact {@code 0.00px} integer physical framebuffer coordinates
 * without mutating the underlying un-snapped float cache.</p>
 */
final class CrispMenuFont {

	private static final String[] UI_BUNDLES = {
			"resources/InGameMenu.properties",
			"resources/InGameMenu_zh.properties",
			"resources/InGameMenu_ja.properties"
	};

	// Common UI punctuation & symbols pre-warmed alongside ASCII + i18n bundles (pure ASCII escapes).
	private static final String EXTRA_UI_SYMBOLS =
			"\u00B7\u00D7\u21C4\u2190\u2192\u2191\u2193\u25B2\u25BC\u25BE\u25B8"
					+ "\u25CF\u25CB\u2605\u2606\u2713\u2717\u2014\u2013\u2026"
					+ "\uFF08\uFF09\u300C\u300D\u3010\u3011\u3001\uFF0C\u3002\uFF1A\uFF1B\uFF1F\uFF01\u30FB";

	private static volatile String cachedPrewarmedChars;

	private CrispMenuFont() {
	}

	/**
	 * Creates a crisp Recipe E ({@code bold=false}) or Recipe G ({@code bold=true}) menu font
	 * rasterized at {@code rasterScale} with physical-pixel-aligned quad snapping.
	 */
	static BitmapFont create(
			String configuredPath,
			int logicalSize,
			String[] fallbacks,
			float rasterScale,
			boolean bold) {
		final float clampedScale = Float.isFinite(rasterScale)
				? Math.max(1f, Math.min(3.5f, rasterScale))
				: 1f;
		final int pixelSize = Math.max(8, Math.round(logicalSize * clampedScale));
		if (Gdx.files == null) {
			return new BitmapFont();
		}

		final String[] effectiveFallbacks = (fallbacks != null && fallbacks.length > 0)
				? fallbacks
				: discoverSystemCjkFallbackFonts();

		final FreeTypeFontGenerator.FreeTypeFontParameter param = new FreeTypeFontGenerator.FreeTypeFontParameter();
		param.size = pixelSize;
		param.hinting = FreeTypeFontGenerator.Hinting.AutoSlight;
		param.gamma = 1.0f;
		param.renderCount = 1;
		param.minFilter = Texture.TextureFilter.Linear;
		param.magFilter = Texture.TextureFilter.Linear;
		param.characters = buildPrewarmedUiCharacters();
		param.incremental = false;

		final boolean bundled = configuredPath == null || configuredPath.isBlank()
				|| configuredPath.replace('\\', '/').endsWith("VL-Gothic-Regular.ttf");

		BitmapFont delegate = null;
		if (bundled && effectiveFallbacks.length > 0) {
			final String primary = resolveBoldSibling(effectiveFallbacks[0], bold);
			delegate = loadFont(Gdx.files.absolute(primary), param,
					selectMenuFallbacks(primary, effectiveFallbacks));
		}
		if (delegate == null && configuredPath != null && !configuredPath.isBlank()) {
			final String resolvedConfigured = resolveBoldSibling(configuredPath, bold);
			if (!resolvedConfigured.equals(configuredPath)) {
				delegate = loadFont(Gdx.files.absolute(resolvedConfigured), param,
						selectMenuFallbacks(resolvedConfigured, effectiveFallbacks));
			}
			if (delegate == null) {
				delegate = loadFont(Gdx.files.internal(configuredPath), param,
						selectMenuFallbacks(configuredPath, effectiveFallbacks));
			}
		}
		if (delegate == null && !bundled && effectiveFallbacks.length > 0) {
			final String primary = resolveBoldSibling(effectiveFallbacks[0], bold);
			delegate = loadFont(Gdx.files.absolute(primary), param,
					selectMenuFallbacks(primary, effectiveFallbacks));
		}
		if (delegate == null) {
			delegate = new BitmapFont();
		}

		if (clampedScale > 1.01f) {
			delegate.getData().setScale(1f / clampedScale);
		}
		// Keep raw un-snapped float layout coordinates; PhysicalSnappedFontCache performs exact
		// physical-pixel snapping taking Batch transform translation into account.
		delegate.setUseIntegerPositions(false);
		return new PhysicalSnappedBitmapFont(delegate, clampedScale);
	}

	/** The web design uses a narrower face for Latin text. Keep explicit user fonts intact. */
	static BitmapFont latin(String face, float scale) {
		if (Gdx.files == null || (face != null && !face.isBlank()
				&& !face.replace('\\', '/').endsWith("VL-Gothic-Regular.ttf"))) return null;
		final String win = System.getenv("WINDIR");
		if (win == null || win.isBlank()) return null;
		final FileHandle file = Gdx.files.absolute(Path.of(win, "Fonts", "bahnschrift.ttf").toString());
		if (!file.exists()) return null;
		final var params = new FreeTypeFontGenerator.FreeTypeFontParameter();
		params.size = Math.round(18f * scale);
		params.hinting = FreeTypeFontGenerator.Hinting.AutoSlight;
		params.renderCount = 1;
		params.minFilter = Texture.TextureFilter.Linear;
		params.magFilter = Texture.TextureFilter.Linear;
		params.characters = FreeTypeFontGenerator.DEFAULT_CHARS + "\u2026";
		BitmapFont font = loadFont(file, params, new String[0]);
		if (font == null) return null;
		font.getData().setScale(1f / scale);
		font.setUseIntegerPositions(false);
		return new PhysicalSnappedBitmapFont(font, scale);
	}

	/**
	 * Snaps a logical vertex coordinate (with active Batch transform offset) so that
	 * {@code (result + transformOffset) * snapScale} lands on an exact integer physical pixel.
	 */
	static float snapPhysical(float logicalCoord, float transformOffset, float snapScale) {
		if (!Float.isFinite(snapScale) || snapScale <= 0f) {
			return logicalCoord;
		}
		return Math.round((logicalCoord + transformOffset) * snapScale) / snapScale - transformOffset;
	}

	/**
	 * Returns the statically cached union of {@link FreeTypeFontGenerator#DEFAULT_CHARS},
	 * every distinct BMP character in the EN/ZH/JA menu i18n bundles, and common UI symbols.
	 */
	static String buildPrewarmedUiCharacters() {
		final String existing = cachedPrewarmedChars;
		if (existing != null) {
			return existing;
		}
		final boolean[] seen = new boolean[65536];
		final StringBuilder out = new StringBuilder(2048);
		appendDistinctBmp(out, seen, FreeTypeFontGenerator.DEFAULT_CHARS);
		appendDistinctBmp(out, seen, EXTRA_UI_SYMBOLS);
		for (String bundle : UI_BUNDLES) {
			try (InputStream in = openResource(bundle)) {
				if (in == null) {
					continue;
				}
				try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
					String line;
					while ((line = reader.readLine()) != null) {
						if (line.isEmpty() || line.charAt(0) == '#') {
							continue;
						}
						final int eq = line.indexOf('=');
						final String value = eq >= 0 ? line.substring(eq + 1) : line;
						appendDistinctBmp(out, seen, value);
					}
				}
			} catch (IOException ignored) {
			}
		}
		final String result = out.toString();
		cachedPrewarmedChars = result;
		return result;
	}

	/** Discovers readable OS CJK fallback font files in priority order. */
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

	private static String resolveBoldSibling(String fontPath, boolean bold) {
		if (!bold || fontPath == null || fontPath.isBlank()) {
			return fontPath;
		}
		final String lower = fontPath.toLowerCase(Locale.ROOT);
		final String siblingName;
		if (lower.endsWith("msyh.ttc")) {
			siblingName = "msyhbd.ttc";
		} else if (lower.endsWith("msyh.ttf")) {
			siblingName = "msyhbd.ttf";
		} else {
			return fontPath;
		}
		try {
			final Path candidate = Path.of(fontPath).resolveSibling(siblingName);
			if (Files.isRegularFile(candidate) && Files.isReadable(candidate)) {
				return candidate.toAbsolutePath().toString();
			}
		} catch (RuntimeException ignored) {
		}
		return fontPath;
	}

	private static void addReadableFont(List<String> out, Path path) {
		try {
			if (Files.isRegularFile(path) && Files.isReadable(path)) {
				out.add(path.toAbsolutePath().toString());
			}
		} catch (SecurityException ignored) {
		}
	}

	private static InputStream openResource(String path) {
		final ClassLoader cl = CrispMenuFont.class.getClassLoader();
		InputStream in = cl != null ? cl.getResourceAsStream(path) : null;
		if (in == null) {
			in = CrispMenuFont.class.getResourceAsStream("/" + path);
		}
		return in;
	}

	private static void appendDistinctBmp(StringBuilder out, boolean[] seen, String text) {
		if (text == null || text.isEmpty()) {
			return;
		}
		for (int i = 0; i < text.length(); i++) {
			final char c = text.charAt(i);
			if (c < 0x20 || Character.isSurrogate(c)) {
				continue;
			}
			if (!seen[c]) {
				seen[c] = true;
				out.append(c);
			}
		}
	}

	/**
	 * Filters redundant OS CJK fallback TTCs for menu fonts so startup does not eagerly read 6+
	 * duplicate 10-19 MiB Chinese/Japanese font collections while preserving 100% CJK BMP coverage:
	 * - Never equates SC with JP (keeps 1 distinct JP font if primary is not JP, or NotoSansSC-VF
	 *   which covers extended CJK/Bopomofo/Reiwa U+32FF/U+312E-312F/U+31B8-31BB when present);
	 * - Keeps 1 distinct KR font (malgun.ttf) when primary is not KR;
	 * - Bundled VL-Gothic + NotoEmoji remain attached automatically via global fallbacks.
	 */
	static String[] selectMenuFallbacks(String primaryPath, String[] candidates) {
		if (candidates == null || candidates.length == 0) {
			return new String[0];
		}
		final String primaryNorm = normalizePathKey(primaryPath);
		final String primaryFamily = classifyCjkFamily(primaryNorm);
		boolean hasSc = "SC".equals(primaryFamily);
		boolean hasJp = "JP".equals(primaryFamily);
		boolean hasKr = "KR".equals(primaryFamily);
		boolean hasNotoExtended = isExtendedNotoCjk(primaryNorm);
		// Check whether an extended CJK font (e.g. NotoSansSC-VF.ttf) is available in candidates;
		// per D2 T1176, retaining it preserves full 40,122/40,122 CJK BMP coverage (incl. U+32FF Reiwa).
		String extendedCandidate = null;
		for (String candidate : candidates) {
			if (candidate == null || candidate.isBlank()) continue;
			final String norm = normalizePathKey(candidate);
			if (!norm.equals(primaryNorm) && isExtendedNotoCjk(norm)) {
				extendedCandidate = candidate;
				break;
			}
		}
		final List<String> selected = new ArrayList<>(4);
		for (String candidate : candidates) {
			if (candidate == null || candidate.isBlank()) {
				continue;
			}
			final String norm = normalizePathKey(candidate);
			if (norm.equals(primaryNorm)) {
				continue;
			}
			if (isExtendedNotoCjk(norm)) {
				if (!hasNotoExtended) {
					hasNotoExtended = true;
					hasSc = true;
					selected.add(candidate);
				}
				continue;
			}
			final String family = classifyCjkFamily(norm);
			if ("SC".equals(family)) {
				if (hasSc) continue;
				hasSc = true;
				selected.add(candidate);
			} else if ("JP".equals(family)) {
				// If extended Noto CJK is present, skip redundant 13-17 MiB legacy JP TTCs unless
				// primary is neither SC nor JP; otherwise keep 1 distinct JP fallback.
				if (hasJp || (extendedCandidate != null && "SC".equals(primaryFamily))) continue;
				hasJp = true;
				selected.add(candidate);
			} else if ("KR".equals(family)) {
				if (hasKr) continue;
				hasKr = true;
				selected.add(candidate);
			} else {
				selected.add(candidate);
			}
		}
		return selected.toArray(String[]::new);
	}

	private static boolean isExtendedNotoCjk(String normalizedLowerPath) {
		return normalizedLowerPath.endsWith("notosanssc-vf.ttf")
				|| normalizedLowerPath.endsWith("notosanscjk-regular.ttc");
	}

	private static String normalizePathKey(String path) {
		return path == null ? "" : path.replace('\\', '/').toLowerCase(Locale.ROOT);
	}

	private static String classifyCjkFamily(String normalizedLowerPath) {
		if (normalizedLowerPath.endsWith("msyh.ttc")
				|| normalizedLowerPath.endsWith("msyh.ttf")
				|| normalizedLowerPath.endsWith("msyhbd.ttc")
				|| normalizedLowerPath.endsWith("msyhbd.ttf")
				|| normalizedLowerPath.endsWith("deng.ttf")
				|| normalizedLowerPath.endsWith("simhei.ttf")
				|| normalizedLowerPath.endsWith("simsun.ttc")
				|| normalizedLowerPath.endsWith("pingfang.ttc")
				|| normalizedLowerPath.endsWith("stheitimedium.ttc")
				|| normalizedLowerPath.endsWith("stheit medium.ttc")
				|| normalizedLowerPath.endsWith("wqy-zenhei.ttc")
				|| normalizedLowerPath.endsWith("notosanssc-vf.ttf")
				|| normalizedLowerPath.endsWith("notosanscjk-regular.ttc")) {
			return "SC";
		}
		if (normalizedLowerPath.endsWith("yugothm.ttc")
				|| normalizedLowerPath.endsWith("meiryo.ttc")
				|| normalizedLowerPath.endsWith("hiragino sans gb.ttc")
				|| normalizedLowerPath.endsWith("vl-gothic-regular.ttf")) {
			return "JP";
		}
		if (normalizedLowerPath.endsWith("malgun.ttf")) {
			return "KR";
		}
		return "OTHER";
	}

	private static BitmapFont loadFont(
			FileHandle file,
			FreeTypeFontGenerator.FreeTypeFontParameter param,
			String[] fallbacks) {
		try {
			return SystemFontFactory.createFont(file, param, fallbacks);
		} catch (RuntimeException e) {
			Logger.getGlobal().warning("Cannot load crisp menu font " + file + ": " + e.getMessage());
			return null;
		}
	}

	/**
	 * {@link BitmapFont} wrapper sharing the delegate's {@link BitmapFontData} and live
	 * {@link TextureRegion} list (preserving on-demand fallback glyph resolution) while vending
	 * {@link PhysicalSnappedFontCache} instances for exact physical-pixel alignment.
	 */
	static final class PhysicalSnappedBitmapFont extends BitmapFont {
		private final BitmapFont delegate;
		private final float snapScale;
		private boolean disposed;

		PhysicalSnappedBitmapFont(BitmapFont delegate, float snapScale) {
			super(delegate.getData(), delegate.getRegions(), false);
			this.delegate = delegate;
			this.snapScale = Float.isFinite(snapScale) && snapScale > 0f ? snapScale : 1f;
			setOwnsTexture(false);
		}

		float snapScale() {
			return snapScale;
		}

		@Override
		public BitmapFontCache newFontCache() {
			return new PhysicalSnappedFontCache(this);
		}

		@Override
		public void dispose() {
			if (disposed) {
				return;
			}
			disposed = true;
			delegate.dispose();
		}
	}

	/**
	 * {@link BitmapFontCache} that snaps each axis-aligned glyph quad's origin to an exact integer
	 * physical framebuffer pixel in a reusable scratch buffer, leaving the cached layout vertices
	 * completely untouched across scrolls and group translations.
	 */
	static final class PhysicalSnappedFontCache extends BitmapFontCache {
		private static final int FLOATS_PER_GLYPH = 20;
		private static final float AXIS_EPS = 1e-4f;

		private float[] scratch = new float[0];

		PhysicalSnappedFontCache(PhysicalSnappedBitmapFont font) {
			super(font, false);
		}

		@Override
		public void draw(Batch spriteBatch) {
			final BitmapFont font = getFont();
			if (!(font instanceof PhysicalSnappedBitmapFont snappedFont)) {
				super.draw(spriteBatch);
				return;
			}
			final float snapScale = snappedFont.snapScale();
			final Matrix4 tm = spriteBatch.getTransformMatrix();
			if (!Float.isFinite(snapScale) || snapScale <= 0f || tm == null) {
				super.draw(spriteBatch);
				return;
			}
			final float[] m = tm.val;
			final boolean axisAligned = Math.abs(m[Matrix4.M00] - 1f) < AXIS_EPS
					&& Math.abs(m[Matrix4.M11] - 1f) < AXIS_EPS
					&& Math.abs(m[Matrix4.M01]) < AXIS_EPS
					&& Math.abs(m[Matrix4.M10]) < AXIS_EPS;
			if (!axisAligned) {
				super.draw(spriteBatch);
				return;
			}

			final float tx = m[Matrix4.M03];
			final float ty = m[Matrix4.M13];
			final Array<TextureRegion> regions = font.getRegions();
			final int pageCount = Math.min(getPageCount(), regions.size);
			for (int p = 0; p < pageCount; p++) {
				final int count = getVertexCount(p);
				if (count <= 0) {
					continue;
				}
				final float[] src = getVertices(p);
				if (scratch.length < count) {
					scratch = new float[count];
				}
				System.arraycopy(src, 0, scratch, 0, count);
				for (int i = 0; i + 19 < count; i += FLOATS_PER_GLYPH) {
					final float x1 = scratch[i];
					final float y1 = scratch[i + 1];
					final float dx = snapPhysical(x1, tx, snapScale) - x1;
					final float dy = snapPhysical(y1, ty, snapScale) - y1;
					if (dx != 0f || dy != 0f) {
						scratch[i] = x1 + dx;
						scratch[i + 1] = y1 + dy;
						scratch[i + 5] += dx;
						scratch[i + 6] += dy;
						scratch[i + 10] += dx;
						scratch[i + 11] += dy;
						scratch[i + 15] += dx;
						scratch[i + 16] += dy;
					}
				}
				spriteBatch.draw(regions.get(p).getTexture(), scratch, 0, count);
			}
		}
	}
}
