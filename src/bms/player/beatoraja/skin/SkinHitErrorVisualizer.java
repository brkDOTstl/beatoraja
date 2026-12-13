package bms.player.beatoraja.skin;

import bms.model.BMSModel;
import bms.player.beatoraja.CourseData;
import bms.player.beatoraja.MainState;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.PlayerResource;
import bms.player.beatoraja.play.BMSPlayer;
import bms.player.beatoraja.play.BMSPlayerRule;
import bms.player.beatoraja.play.JudgeProperty;
import bms.player.beatoraja.skin.Skin.SkinObjectRenderer;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.MathUtils;

import java.util.Optional;

/**
 * Early/Late HitError Visualization with EMA
 *
 * @author hadronyche
 */
public final class SkinHitErrorVisualizer extends SkinObject {

	static final String GPU_HIT_ERROR_PROPERTY = "beatoraja.gpuHitError";

	private TextureRegion shapetex = null;
	private Pixmap shape = null;
	private TextureRegion whiteTex = null;
	private TextureRegion emaTriangleTex = null;
	private final TextureRegion emaTriangleDrawRegion = new TextureRegion();
	private final Color drawColor = new Color();

	private Color[] JColor;

	private final Color lineColor;
	private final Color centerColor;
	private final Color emaColor;

	private final int lineWidth;
	private final int width;
	private final int center;
	private final int windowLength;
	private final int emaMode;
	private final float judgeWidthRate;
	private final boolean hiterrorMode;
	private final boolean colorMode;
	private final boolean drawDecay;

	private BMSModel model;
	private int[] judgeArea;

	private int currentindex = -1;
	private boolean textureDirty = true;

	private int index;
	private long[] recent;
	private Long ema = null;
	private float alpha;

	public SkinHitErrorVisualizer(int width, int judgeWidthMillis, int lineWidth, int colorMode,
								  int hiterrorMode, int emaMode, String lineColor, String centerColor,
								  String PGColor, String GRColor, String GDColor, String BDColor, String PRColor,
								  String emaColor, float alpha, int windowLength, int transparent, int drawDecay) {

		this.lineWidth = MathUtils.clamp(lineWidth, 1, 4);
		this.width = width;
		this.center = judgeWidthMillis;
		this.alpha = alpha;
		this.ema = 0L;
		this.emaMode = emaMode;
		this.windowLength = MathUtils.clamp(windowLength, 1, 100);
		this.judgeWidthRate = width / (float) (judgeWidthMillis * 2 + 1);
		this.lineColor = Color.valueOf(colorStringValidation(lineColor));
		this.centerColor = Color.valueOf(colorStringValidation(centerColor));
		this.emaColor = Color.valueOf(colorStringValidation(emaColor));
		JColor = new Color[] {
				Color.valueOf(colorStringValidation(PGColor)),
				Color.valueOf(colorStringValidation(GRColor)),
				Color.valueOf(colorStringValidation(GDColor)),
				Color.valueOf(colorStringValidation(BDColor)),
				transparent == 1 ? Color.CLEAR : Color.valueOf(PRColor)
		};
		this.hiterrorMode = hiterrorMode == 1 ? true : false;
		this.colorMode    = colorMode == 1 ? true : false;
		this.drawDecay    = drawDecay == 1 ? true : false;
	}

	public void prepare(long time, MainState state) {
		if(!(state instanceof BMSPlayer)) {
			draw = false;
			return;
		}
		super.prepare(time, state);
		final PlayerResource resource = state.resource;
		int[] currentArea = ((BMSPlayer) state).getJudgeManager().getTimingJudgeArea();
		if(resource.getBMSModel() != model || !java.util.Arrays.equals(judgeArea, currentArea)) {
			model = resource.getBMSModel();
			judgeArea = currentArea;
			currentindex = -1;
			textureDirty = true;
			ema = 0L;
		}
		
		index = ((BMSPlayer)state).getJudgeManager().getRecentJudgesIndex();
		recent = ((BMSPlayer)state).getJudgeManager().getRecentJudges();
	}

	static boolean isGpuHitErrorEnabled() {
		return !"false".equalsIgnoreCase(System.getProperty(GPU_HIT_ERROR_PROPERTY));
	}

	private void updateEMA (long value) {
		ema = ema + (long) (alpha * (value - ema));
	}

	private void updateEMAIfIndexChanged() {
		if (currentindex == index) {
			return;
		}
		if (emaMode != 0 && recent != null && index >= 0 && index < recent.length && judgeArea != null && judgeArea.length > 7) {
			long last = recent[index];
			// Ignore misses
			if (last != Long.MIN_VALUE && (last > judgeArea[6] && last < judgeArea[7])) {
				updateEMA(last);
			}
		}
		currentindex = index;
		textureDirty = true;
	}

	private boolean canDrawGpuQuads() {
		StretchType st = getStretch();
		// Overlapping quads only match Pixmap offscreen compositing when object alpha is opaque
		// (alpha=1) and normal alpha blending (blend=0) is used; translucent/additive skins fall back.
		return isGpuHitErrorEnabled()
				&& angle == 0
				&& color.a >= 1f
				&& getBlend() == 0
				&& (st == null || st == StretchType.STRETCH)
				&& width > 0 && windowLength > 0;
	}

	private void ensureGpuTextures() {
		if (whiteTex == null) {
			Pixmap px = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
			px.setColor(Color.WHITE);
			px.fill();
			whiteTex = new TextureRegion(new Texture(px));
			px.dispose();
		}
		if ((emaMode == 2 || emaMode == 3) && emaTriangleTex == null) {
			int w = (int) (width * 0.01);
			if (w % 2 != 0) {
				w++;
			}
			int triW = Math.max(1, w * 2 + 1);
			int triH = Math.max(1, (windowLength * 2) / 3 + 1);
			Pixmap px = new Pixmap(triW, triH, Pixmap.Format.RGBA8888);
			px.setColor(Color.CLEAR);
			px.fill();
			px.setColor(Color.WHITE);
			px.fillTriangle(w, (windowLength * 2) / 3, w * 2, 0, 0, 0);
			emaTriangleTex = new TextureRegion(new Texture(px));
			px.dispose();
		}
	}

	private void drawClippedQuad(SkinObjectRenderer sprite, float scaleX, float scaleY, int totalH,
			int px, int py, int pw, int ph, float r, float g, float b, float a) {
		int x0 = Math.max(0, px);
		int x1 = Math.min(width, px + pw);
		int y0 = Math.max(0, py);
		int y1 = Math.min(totalH, py + ph);
		if (x1 <= x0 || y1 <= y0) {
			return;
		}
		float finalAlpha = a * color.a;
		if (finalAlpha <= 0f) {
			return;
		}
		drawColor.set(r * color.r, g * color.g, b * color.b, finalAlpha);
		float sx = region.x + x0 * scaleX;
		float sy = region.y + (totalH - y1) * scaleY;
		float sw = (x1 - x0) * scaleX;
		float sh = (y1 - y0) * scaleY;
		sprite.setColor(drawColor);
		sprite.draw(whiteTex, sx, sy, sw, sh);
	}

	private void drawGpuQuads(SkinObjectRenderer sprite) {
		if (color.a == 0f || recent == null || recent.length == 0) {
			return;
		}
		ensureGpuTextures();

		final int totalH = windowLength * 2;
		final float scaleX = region.width / width;
		final float scaleY = region.height / totalH;

		sprite.setBlend(getBlend());
		sprite.setType(getImageType());

		// Individual note hiterror
		if (hiterrorMode) {
			for (int i = windowLength; i > 0; i--) {
				int j = -windowLength + i + index;
				int cycle = ((j % recent.length + recent.length) % recent.length);
				long judge = recent[cycle];
				if (judge == Long.MIN_VALUE) {
					continue;
				}
				float cr, cg, cb, ca;
				if (colorMode) {
					if (judgeArea == null || judgeArea.length < 8) {
						continue;
					}
					Color jc;
					if (judge > judgeArea[0] && judge < judgeArea[1]) {
						jc = JColor[0];
					} else if (judge > judgeArea[2] && judge < judgeArea[3]) {
						jc = JColor[1];
					} else if (judge > judgeArea[4] && judge < judgeArea[5]) {
						jc = JColor[2];
					} else if (judge > judgeArea[6] && judge < judgeArea[7]) {
						jc = JColor[3];
					} else {
						jc = JColor[4];
					}
					cr = jc.r; cg = jc.g; cb = jc.b; ca = jc.a;
				} else {
					cr = lineColor.r; cg = lineColor.g; cb = lineColor.b;
					ca = MathUtils.clamp(lineColor.a * i / (1.0f * windowLength / 2), 0f, 1f);
				}
				int x = (width - lineWidth) / 2
						+ (int) (MathUtils.clamp(judge, -center, center) * -judgeWidthRate);
				if (drawDecay) {
					drawClippedQuad(sprite, scaleX, scaleY, totalH, x, windowLength - i, lineWidth, i * 2, cr, cg, cb, ca);
				} else {
					drawClippedQuad(sprite, scaleX, scaleY, totalH, x, 0, lineWidth, recent.length * 2, cr, cg, cb, ca);
				}
			}
		}

		// Centre line
		drawClippedQuad(sprite, scaleX, scaleY, totalH,
				(width - lineWidth) / 2, 0, lineWidth, totalH,
				centerColor.r, centerColor.g, centerColor.b, centerColor.a);

		if (emaMode != 0) {
			int x = (width - lineWidth) / 2
					+ (int) (MathUtils.clamp(ema.intValue(), -center, center) * -judgeWidthRate);
			if (emaMode == 1 || emaMode == 3) {
				drawClippedQuad(sprite, scaleX, scaleY, totalH, x, 0, lineWidth, totalH,
						emaColor.r, emaColor.g, emaColor.b, emaColor.a);
			}
			if ((emaMode == 2 || emaMode == 3) && emaTriangleTex != null) {
				int w = (int) (width * 0.01);
				if (w % 2 != 0) {
					w++;
				}
				int cx = x + (lineWidth / 2);
				int triW = emaTriangleTex.getRegionWidth();
				int triH = emaTriangleTex.getRegionHeight();
				int triLeft = cx - w;
				int clipL = Math.max(0, -triLeft);
				int clipR = Math.max(0, (triLeft + triW) - width);
				int visW = triW - clipL - clipR;
				float finalAlpha = emaColor.a * color.a;
				if (visW > 0 && finalAlpha > 0f) {
					drawColor.set(emaColor.r * color.r, emaColor.g * color.g, emaColor.b * color.b, finalAlpha);
					sprite.setColor(drawColor);
					emaTriangleDrawRegion.setRegion(emaTriangleTex, clipL, 0, visW, triH);
					sprite.draw(emaTriangleDrawRegion,
							region.x + (triLeft + clipL) * scaleX,
							region.y + (totalH - triH) * scaleY,
							visW * scaleX,
							triH * scaleY);
				}
			}
		}
	}

	public void draw(SkinObjectRenderer sprite) {
		// A fade can switch paths between two draws of the same judgment.
		// Advance EMA once, even if the Pixmap needs a separate refresh.
		updateEMAIfIndexChanged();
		if (canDrawGpuQuads()) {
			drawGpuQuads(sprite);
			return;
		}
		if (shape == null) {
			shape = new Pixmap(width, windowLength * 2, Pixmap.Format.RGBA8888);
		}

		if (shapetex == null || textureDirty) {
			updateTexture();
			textureDirty = false;
		}

		draw(sprite, shapetex);
	}

	private void updateTexture() {
		// Clear canvas
		shape.setColor(Color.CLEAR);
		shape.fill();

		// Individual note hiterror
		if (hiterrorMode) {
			for (int i = windowLength; i > 0; i--) {
				int j = -windowLength + i + index;
				int cycle = ((j % recent.length + recent.length) % recent.length);

				if (recent[cycle] == Long.MIN_VALUE) {
					continue;
				}
				// Judge color or single color
				if (colorMode) {
					long judge = recent[cycle];
					if (judge > judgeArea[0] && judge < judgeArea[1]) {
						shape.setColor(JColor[0]);
					} else if (judge > judgeArea[2] && judge < judgeArea[3]) {
						shape.setColor(JColor[1]);
					} else if (judge > judgeArea[4] && judge < judgeArea[5]) {
						shape.setColor(JColor[2]);
					} else if (judge > judgeArea[6] && judge < judgeArea[7]) {
						shape.setColor(JColor[3]);
					} else {//(judge > judgeArea[4][0] && judge < judgeArea[4][1]) {
						shape.setColor(JColor[4]);
					}
				} else {
					shape.setColor(
							Color.rgba8888(lineColor.r, lineColor.g, lineColor.b, (lineColor.a * i / (1.0f * windowLength / 2))));
				}
				int x = (width - lineWidth) / 2
						+ (int) (MathUtils.clamp(recent[cycle], -center, center) * -judgeWidthRate);
				// Draw decay shortens older hiterror lines
				if (drawDecay) {
					shape.fillRectangle(x, windowLength - i, lineWidth, i * 2);
				} else {
					shape.fillRectangle(x, 0, lineWidth, recent.length * 2);
				}
			}
		}

		// Centre line
		shape.setColor(centerColor);
		shape.fillRectangle((width - lineWidth) / 2, 0, lineWidth, windowLength * 2);

		if (emaMode != 0) {
			int x = (width - lineWidth) / 2
					+ (int) (MathUtils.clamp(ema.intValue(), -center, center) * -judgeWidthRate);
			int w = (int) (width * 0.01);

			// Line and/or Triangle style
			shape.setColor(emaColor);
			if (emaMode == 1 || emaMode == 3) {
				shape.fillRectangle(x, 0, lineWidth, windowLength * 2);
			}
			if (emaMode == 2 || emaMode == 3) {
				x = x+(lineWidth/2);
				if(w%2!=0) {
					w++;
				}
				shape.fillTriangle(x, (windowLength * 2) / 3, x + w, 0, x - w, 0);
			}
		}

		if (shapetex == null) {
			shapetex = new TextureRegion(new Texture(shape));
		} else {
			shapetex.getTexture().draw(shape, 0, 0);
		}
	}


	@Override
	public void dispose() {
		Optional.ofNullable(shapetex).ifPresent(t -> t.getTexture().dispose());
		shapetex = null;
		Optional.ofNullable(shape).ifPresent(Pixmap::dispose);
		shape = null;
		Optional.ofNullable(whiteTex).ifPresent(t -> t.getTexture().dispose());
		whiteTex = null;
		Optional.ofNullable(emaTriangleTex).ifPresent(t -> t.getTexture().dispose());
		emaTriangleTex = null;
	}

	/**
	 * @return 文字列が16進以外の情報を持つか、長さ6未満の場合 異常を示す不透明赤
	 */
	static String colorStringValidation(String cs) {
		if (cs.replaceAll("[^0-9a-fA-F]", "").length() != cs.length() || cs.length() < 6) {
			return "FF0000FF";
		} else {
			return cs;
		}
	}
}
