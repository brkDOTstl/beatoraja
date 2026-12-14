package bms.player.beatoraja;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.nio.ByteBuffer;
import java.util.Random;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.utils.GdxNativesLoader;

/**
 * Verifies byte-for-byte parity between bulk {@link PixmapResourcePool#toPixmap(BufferedImage)}
 * and the legacy per-pixel {@code Pixmap.drawPixel} loop across all tricky color models, alpha
 * edge cases, subimage strides, and odd dimensions.
 */
public final class Phase4APixmapParityTest {

	private Phase4APixmapParityTest() {
	}

	public static void main(String[] args) {
		GdxNativesLoader.load();

		verifyImage("1x1 opaque", singlePixel(BufferedImage.TYPE_INT_ARGB, 0xFF123456));
		verifyImage("1x1 alpha=0 non-zero RGB", singlePixel(BufferedImage.TYPE_INT_ARGB, 0x00ABCDEF));
		verifyImage("1x1 alpha=1", singlePixel(BufferedImage.TYPE_INT_ARGB, 0x01FF8040));
		verifyImage("1x1 alpha=128", singlePixel(BufferedImage.TYPE_INT_ARGB, 0x80345678));

		verifyImage("TYPE_INT_ARGB odd 37x29 with alpha=0 RGB", syntheticAlphaImage(BufferedImage.TYPE_INT_ARGB, 37, 29));
		verifyImage("TYPE_INT_ARGB_PRE odd 37x29", syntheticPremultipliedImage(BufferedImage.TYPE_INT_ARGB_PRE, 37, 29));
		verifyImage("TYPE_INT_RGB odd 35x23", syntheticAlphaImage(BufferedImage.TYPE_INT_RGB, 35, 23));
		verifyImage("TYPE_INT_BGR odd 31x19", syntheticAlphaImage(BufferedImage.TYPE_INT_BGR, 31, 19));
		verifyImage("TYPE_3BYTE_BGR odd 41x27", syntheticAlphaImage(BufferedImage.TYPE_3BYTE_BGR, 41, 27));
		verifyImage("TYPE_4BYTE_ABGR odd 43x25", syntheticAlphaImage(BufferedImage.TYPE_4BYTE_ABGR, 43, 25));
		verifyImage("TYPE_4BYTE_ABGR_PRE odd 29x17", syntheticPremultipliedImage(BufferedImage.TYPE_4BYTE_ABGR_PRE, 29, 17));
		verifyImage("TYPE_BYTE_GRAY odd 33x21", syntheticAlphaImage(BufferedImage.TYPE_BYTE_GRAY, 33, 21));
		verifyImage("TYPE_BYTE_INDEXED with transparent entry", syntheticIndexedImage(39, 27));

		BufferedImage fullArgb = syntheticAlphaImage(BufferedImage.TYPE_INT_ARGB, 113, 89);
		verifyImage("subimage ARGB offset+stride", fullArgb.getSubimage(7, 5, 37, 29));
		BufferedImage fullBgr = syntheticAlphaImage(BufferedImage.TYPE_3BYTE_BGR, 113, 89);
		verifyImage("subimage 3BYTE_BGR offset+stride", fullBgr.getSubimage(9, 11, 41, 31));
		BufferedImage fullPre = syntheticPremultipliedImage(BufferedImage.TYPE_INT_ARGB_PRE, 97, 73);
		verifyImage("subimage ARGB_PRE offset+stride", fullPre.getSubimage(5, 7, 33, 25));

		// Chunk boundary stress: larger than 65536 pixels (e.g. 513x257 = 131,841 px)
		verifyImage("multi-chunk odd 513x257", syntheticAlphaImage(BufferedImage.TYPE_INT_ARGB, 513, 257));

		benchmark1080p();
		System.out.println("Phase4APixmapParityTest passed");
	}

	private static Pixmap legacyToPixmap(BufferedImage image) {
		Pixmap pixmap = new Pixmap(image.getWidth(), image.getHeight(), Pixmap.Format.RGBA8888);
		for (int x = 0; x < image.getWidth(); x++) {
			for (int y = 0; y < image.getHeight(); y++) {
				int argb = image.getRGB(x, y);
				pixmap.drawPixel(x, y, argb << 8 | (argb >>> 24 & 0x000000ff));
			}
		}
		return pixmap;
	}

	private static void verifyImage(String label, BufferedImage image) {
		Pixmap expected = legacyToPixmap(image);
		Pixmap actual = PixmapResourcePool.toPixmap(image);
		try {
			check(expected.getWidth() == actual.getWidth() && expected.getHeight() == actual.getHeight(),
					label + ": dimensions differ");
			check(expected.getFormat() == actual.getFormat(), label + ": format differs");

			ByteBuffer eb = expected.getPixels();
			ByteBuffer ab = actual.getPixels();
			int totalBytes = image.getWidth() * image.getHeight() * 4;
			check(eb.capacity() >= totalBytes && ab.capacity() >= totalBytes, label + ": buffer too small");
			for (int i = 0; i < totalBytes; i++) {
				byte e = eb.get(i);
				byte a = ab.get(i);
				if (e != a) {
					int pixel = i / 4;
					int x = pixel % image.getWidth();
					int y = pixel / image.getWidth();
					throw new AssertionError(String.format(
							"%s: byte mismatch at (%d,%d) ch=%d expected=0x%02x actual=0x%02x (inARGB=0x%08x)",
							label, x, y, i % 4, e & 0xff, a & 0xff, image.getRGB(x, y)));
				}
			}
		} finally {
			expected.dispose();
			actual.dispose();
		}
	}

	private static BufferedImage singlePixel(int type, int argb) {
		BufferedImage img = new BufferedImage(1, 1, type);
		img.setRGB(0, 0, argb);
		return img;
	}

	private static BufferedImage syntheticAlphaImage(int type, int w, int h) {
		BufferedImage img = new BufferedImage(w, h, type);
		Random rng = new Random(0x4A000000L ^ type ^ ((long) w << 16) ^ h);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				int a;
				int mode = (x + y * 3) % 6;
				if (mode == 0) a = 0x00;
				else if (mode == 1) a = 0x01;
				else if (mode == 2) a = 0x7F;
				else if (mode == 3) a = 0x80;
				else if (mode == 4) a = 0xFE;
				else a = 0xFF;
				int rgb = rng.nextInt() & 0x00FFFFFF;
				// Guarantee non-zero RGB even on alpha == 0 pixels
				if (rgb == 0) rgb = 0x00336699;
				img.setRGB(x, y, (a << 24) | rgb);
			}
		}
		return img;
	}

	private static BufferedImage syntheticPremultipliedImage(int type, int w, int h) {
		BufferedImage img = new BufferedImage(w, h, type);
		Graphics2D g = img.createGraphics();
		try {
			g.setColor(new Color(0, 0, 0, 0));
			g.fillRect(0, 0, w, h);
			g.setColor(new Color(220, 90, 40, 128));
			g.fillRect(2, 2, w / 2, h / 2);
			g.setColor(new Color(30, 200, 250, 64));
			g.fillOval(w / 4, h / 4, w / 2, h / 2);
			g.setColor(new Color(255, 255, 255, 255));
			g.drawLine(0, 0, w - 1, h - 1);
		} finally {
			g.dispose();
		}
		// Also write explicit alpha=0 non-zero RGB & alpha=1 pixels via setRGB
		img.setRGB(0, h - 1, 0x00445566);
		img.setRGB(w - 1, 0, 0x01F0C080);
		return img;
	}

	private static BufferedImage syntheticIndexedImage(int w, int h) {
		byte[] r = new byte[16];
		byte[] g = new byte[16];
		byte[] b = new byte[16];
		byte[] a = new byte[16];
		for (int i = 0; i < 16; i++) {
			r[i] = (byte) (i * 17);
			g[i] = (byte) (255 - i * 15);
			b[i] = (byte) ((i * 53) & 0xff);
			a[i] = (byte) ((i == 0) ? 0 : (i == 1 ? 128 : 255));
		}
		// Put non-zero RGB at transparent palette index 0
		r[0] = (byte) 0xAA;
		g[0] = (byte) 0xBB;
		b[0] = (byte) 0xCC;
		IndexColorModel icm = new IndexColorModel(8, 16, r, g, b, a);
		BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_INDEXED, icm);
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				img.getRaster().setSample(x, y, 0, (x * 7 + y * 11) & 15);
			}
		}
		return img;
	}

	private static void benchmark1080p() {
		BufferedImage fullHd = syntheticAlphaImage(BufferedImage.TYPE_3BYTE_BGR, 1920, 1080);
		// Warmup
		Pixmap w1 = legacyToPixmap(fullHd);
		w1.dispose();
		Pixmap w2 = PixmapResourcePool.toPixmap(fullHd);
		w2.dispose();

		long t0 = System.nanoTime();
		Pixmap legacy = legacyToPixmap(fullHd);
		long legacyNs = System.nanoTime() - t0;
		legacy.dispose();

		long t1 = System.nanoTime();
		Pixmap bulk = PixmapResourcePool.toPixmap(fullHd);
		long bulkNs = System.nanoTime() - t1;
		bulk.dispose();

		System.out.printf("toPixmap 1920x1080 benchmark: legacy=%.2f ms, bulk=%.2f ms (%.1fx faster)%n",
				legacyNs / 1e6, bulkNs / 1e6, legacyNs / (double) Math.max(1L, bulkNs));
	}

	private static void check(boolean ok, String message) {
		if (!ok) {
			throw new AssertionError(message);
		}
	}
}
