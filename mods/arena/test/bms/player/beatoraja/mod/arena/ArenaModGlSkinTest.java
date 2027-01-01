package bms.player.beatoraja.mod.arena;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.utils.ScreenUtils;

import bms.player.beatoraja.Resolution;
import bms.player.beatoraja.mod.ModTextPromptOverlay;
import bms.player.beatoraja.mod.PlaySkinLayoutMetrics;
import bms.player.beatoraja.play.PlaySkin;
import bms.player.beatoraja.play.SkinGauge;
import bms.player.beatoraja.skin.SkinGraph;
import bms.player.beatoraja.skin.SkinHeader;
import bms.player.beatoraja.skin.SkinProperty;

/**
 * Real offscreen LWJGL3 OpenGL multi-resolution visual &amp; pixel-contract verification for
 * {@link ArenaOverlayRenderer}, {@link PlaySkinLayoutMetrics}, and {@link ModTextPromptOverlay}.
 * <p>
 * Runs with an invisible window ({@code setInitialVisible(false)}, {@code disableAudio(true)}) across
 * {@code 640x480}, {@code 1280x720}, {@code 1920x1080}, and {@code 3840x2160}, asserting:
 * <ul>
 *   <li>Zero OpenGL errors across every resolution and Theme A (Dark) / Theme C (Paper-Ink).</li>
 *   <li>Zero cyan pixels ({@code g > 180 && b > 180 && r < 90}) across all rendered Arena overlays and modal text prompt.</li>
 *   <li>Pixel-exact zero overlap inside PlaySkin lane and gauge rectangles (and 0 drawn pixels on wide DP {@code NONE}).</li>
 *   <li>Clean OpenGL texture/font disposal via {@link ArenaOverlayRenderer#close()} and {@link ModTextPromptOverlay#close()}.</li>
 * </ul>
 */
public final class ArenaModGlSkinTest extends ApplicationAdapter {

	private static final int[][] RESOLUTIONS = {
			{640, 480},
			{1280, 720},
			{1920, 1080},
			{3840, 2160}
	};

	private final Path shotDir;
	private final AtomicReference<Throwable> failure = new AtomicReference<>();

	public ArenaModGlSkinTest(Path shotDir) {
		this.shotDir = shotDir;
	}

	public static void main(String[] args) throws Throwable {
		final String shotProp = System.getProperty("beatoraja.arena.shotDir", "");
		final Path shotDir = shotProp != null && !shotProp.isBlank() ? Path.of(shotProp.trim()) : null;
		final ArenaModGlSkinTest app = new ArenaModGlSkinTest(shotDir);
		final Lwjgl3ApplicationConfiguration cfg = new Lwjgl3ApplicationConfiguration();
		cfg.setTitle("ArenaModGlSkinTest");
		cfg.setInitialVisible(false);
		cfg.disableAudio(true);
		cfg.setWindowedMode(640, 480);
		new Lwjgl3Application(app, cfg);
		if (app.failure.get() != null) {
			throw app.failure.get();
		}
		System.out.println("ArenaModGlSkinTest PASS (640x480 / 1280x720 / 1920x1080 / 3840x2160, 0 GL err, 0 cyan, 0 lane overlap)");
	}

	@Override
	public void create() {
		SpriteBatch batch = null;
		final ArenaOverlayRenderer renderer = new ArenaOverlayRenderer();
		final ModTextPromptOverlay prompt = new ModTextPromptOverlay();
		try {
			if (shotDir != null) {
				Files.createDirectories(shotDir);
			}
			batch = new SpriteBatch();
			final ArenaModels.ArenaSessionSnapshot playSnap = sampleSnapshot(ArenaPhase.PLAY);
			final ArenaModels.ArenaSessionSnapshot resultSnap = sampleSnapshot(ArenaPhase.RESULT);
			final ArenaModels.ArenaSessionSnapshot finalSnap = sampleSnapshot(ArenaPhase.FINAL);
			final ArenaModels.ArenaSessionSnapshot hubSnap = sampleSnapshot(ArenaPhase.LOBBY);

			final PlaySkinLayoutMetrics scoregraphLayout = buildScoregraphMetrics();
			final PlaySkinLayoutMetrics fallbackLayout = buildFallbackMetrics();
			final PlaySkinLayoutMetrics dpNoneLayout = buildWideDpMetrics();

			for (int[] res : RESOLUTIONS) {
				final int w = res[0];
				final int h = res[1];
				final FrameBuffer fbo = new FrameBuffer(Pixmap.Format.RGBA8888, w, h, false);
				try {
					batch.setProjectionMatrix(new Matrix4().setToOrtho2D(0, 0, w, h));

					for (ArenaOverlayRenderer.Polarity pol : ArenaOverlayRenderer.Polarity.values()) {
						// 1a) Compact Corner Select Strip
						renderClear(fbo, w, h);
						renderer.renderSelectStrip(batch, w, h, hubSnap, pol, "ONLINE - ROOM AB12CD");
						auditFbo(fbo, w, h, "select_strip_" + pol + "_" + w + "x" + h, null, null, true,
								w == 1280 ? "select_strip_" + pol.name().toLowerCase() + ".png" : null);

						// 1b) Pre-Song Decide Barrier Overlay
						renderClear(fbo, w, h);
						renderer.renderDecideOverlay(batch, w, h, playSnap, 8L, pol);
						auditFbo(fbo, w, h, "decide_barrier_" + pol + "_" + w + "x" + h, null, null, true,
								w == 1280 ? "decide_barrier_" + pol.name().toLowerCase() + ".png" : null);

						// 2) Play 4P HUD inside SKIN_SCORE_GRAPH (pixel-exact 0 overlap with lane & gauge!)
						renderClear(fbo, w, h);
						renderer.renderPlayHudOverlay(batch, w, h, scoregraphLayout, playSnap, pol);
						final Rectangle laneScaled = scaleRect(new Rectangle(425f, 140f, 372f, 580f), w / 1280f, h / 720f);
						final Rectangle gaugeScaled = scaleRect(new Rectangle(60f, 40f, 360f, 36f), w / 1280f, h / 720f);
						auditFbo(fbo, w, h, "play_scoregraph_" + pol + "_" + w + "x" + h, laneScaled, gaugeScaled, true,
								w == 1280 ? "play_hud_" + pol.name().toLowerCase() + ".png" : null);

						// 3) Play 4P HUD inside SAFE_MARGIN_FALLBACK (pixel-exact 0 overlap with lane!)
						renderClear(fbo, w, h);
						renderer.renderPlayHudOverlay(batch, w, h, fallbackLayout, playSnap, pol);
						final Rectangle fbLaneScaled = scaleRect(new Rectangle(450f, 140f, 380f, 580f), w / 1280f, h / 720f);
						auditFbo(fbo, w, h, "play_fallback_" + pol + "_" + w + "x" + h, fbLaneScaled, null, true, null);

						// 4) Wide DP skin (NONE) -> 0 non-background pixels drawn!
						renderClear(fbo, w, h);
						renderer.renderPlayHudOverlay(batch, w, h, dpNoneLayout, playSnap, pol);
						auditFbo(fbo, w, h, "play_dp_none_" + pol + "_" + w + "x" + h, null, null, false, null);

						// 5) Stage Result & Final Standings overlays (incl. sparse seat indices [0, 2, 3])
						renderClear(fbo, w, h);
						renderer.renderResultOverlay(batch, w, h, resultSnap, "ELIGIBLE (CHECKED BY IR GATE)", 12L, pol);
						auditFbo(fbo, w, h, "result_" + pol + "_" + w + "x" + h, null, null, true,
								w == 1280 ? "stage_result_" + pol.name().toLowerCase() + ".png" : null);

						renderClear(fbo, w, h);
						renderer.renderResultOverlay(batch, w, h, finalSnap, "", 0L, pol);
						auditFbo(fbo, w, h, "final_" + pol + "_" + w + "x" + h, null, null, true,
								w == 1280 ? "final_standings_" + pol.name().toLowerCase() + ".png" : null);
					}

					// 6) Generic Host ModTextPromptOverlay (Room Code input)
					prompt.open("beatoraja.arena", "Join Arena Room by Code", "Enter room code (4-12 letters/digits)",
							"ab12cd34", 12, v -> {}, null);
					renderClear(fbo, w, h);
					prompt.render(batch, null, w, h);
					auditFbo(fbo, w, h, "text_prompt_" + w + "x" + h, null, null, true,
							w == 1280 ? "room_code_prompt.png" : null);
					prompt.cancel(null);
				} finally {
					fbo.end();
					fbo.dispose();
				}
			}
		} catch (Throwable t) {
			failure.set(t);
		} finally {
			prompt.close();
			renderer.close();
			if (batch != null) {
				batch.dispose();
			}
			Gdx.app.exit();
		}
	}

	private void renderClear(FrameBuffer fbo, int w, int h) {
		fbo.begin();
		Gdx.gl.glViewport(0, 0, w, h);
		Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
		Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
	}

	private void auditFbo(
			FrameBuffer fbo,
			int w,
			int h,
			String label,
			Rectangle forbiddenLane,
			Rectangle forbiddenGauge,
			boolean expectNonEmpty,
			String savePngName) {
		final int glErr = Gdx.gl.glGetError();
		if (glErr != GL20.GL_NO_ERROR) {
			throw new AssertionError("GL error " + glErr + " on " + label);
		}
		final byte[] pixels = ScreenUtils.getFrameBufferPixels(0, 0, w, h, false);
		int drawnCount = 0;
		int cyanCount = 0;
		int overlapCount = 0;
		for (int y = 0; y < h; y++) {
			for (int x = 0; x < w; x++) {
				final int idx = (y * w + x) * 4;
				final int r = pixels[idx] & 0xFF;
				final int g = pixels[idx + 1] & 0xFF;
				final int b = pixels[idx + 2] & 0xFF;
				final boolean nonBlack = r > 3 || g > 3 || b > 3;
				if (nonBlack) {
					drawnCount++;
					if (g > 180 && b > 180 && r < 90) {
						cyanCount++;
					}
					if (inside(forbiddenLane, x, y) || inside(forbiddenGauge, x, y)) {
						overlapCount++;
					}
				}
			}
		}
		if (cyanCount > 0) {
			throw new AssertionError(label + " violated zero-cyan rule: " + cyanCount + " cyan pixels");
		}
		if (overlapCount > 0) {
			throw new AssertionError(label + " overlapped forbidden PlaySkin lane/gauge region: " + overlapCount + " pixels");
		}
		if (expectNonEmpty && drawnCount == 0) {
			throw new AssertionError(label + " rendered 0 visible pixels");
		}
		if (!expectNonEmpty && drawnCount > 0) {
			throw new AssertionError(label + " expected 0 pixels (NONE placement) but drew " + drawnCount);
		}
		if (shotDir != null && savePngName != null) {
			final Pixmap pm = new Pixmap(w, h, Pixmap.Format.RGBA8888);
			final ByteBuffer dst = pm.getPixels();
			// Flip Y for top-down PNG
			for (int y = 0; y < h; y++) {
				final int srcRow = (h - 1 - y) * w * 4;
				dst.put(pixels, srcRow, w * 4);
			}
			dst.rewind();
			PixmapIO.writePNG(new FileHandle(shotDir.resolve(savePngName).toFile()), pm);
			pm.dispose();
		}
	}

	private static boolean inside(Rectangle r, int x, int y) {
		return r != null && x >= r.x && x < r.x + r.width && y >= r.y && y < r.y + r.height;
	}

	private static Rectangle scaleRect(Rectangle r, float sx, float sy) {
		return new Rectangle(r.x * sx, r.y * sy, r.width * sx, r.height * sy);
	}

	private static PlaySkin newHdPlaySkin() {
		final SkinHeader h = new SkinHeader();
		h.setSourceResolution(Resolution.HD);
		h.setDestinationResolution(Resolution.HD);
		return new PlaySkin(h);
	}

	private static PlaySkinLayoutMetrics buildScoregraphMetrics() {
		final PlaySkin skin = newHdPlaySkin();
		skin.setLaneRegion(new Rectangle[]{new Rectangle(425f, 140f, 372f, 580f)});
		final SkinGauge gauge = new SkinGauge(null, 0, 0, 0, 0, 0, 0);
		gauge.setDestination(0, 60f, 40f, 360f, 36f, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, new int[0]);
		skin.add(gauge);
		final SkinGraph g1 = new SkinGraph(new TextureRegion[0], 0, 0, SkinProperty.BARGRAPH_SCORERATE, 1);
		g1.setDestination(0, 15f, 180f, 80f, 480f, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, new int[0]);
		final SkinGraph g2 = new SkinGraph(new TextureRegion[0], 0, 0, SkinProperty.BARGRAPH_BESTSCORERATE_NOW, 1);
		g2.setDestination(0, 110f, 180f, 80f, 480f, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, new int[0]);
		final SkinGraph g3 = new SkinGraph(new TextureRegion[0], 0, 0, SkinProperty.BARGRAPH_TARGETSCORERATE_NOW, 1);
		g3.setDestination(0, 200f, 180f, 80f, 480f, 0, 255, 255, 255, 255, 0, 0, 0, 0, 0, 0, new int[0]);
		skin.add(g1);
		skin.add(g2);
		skin.add(g3);
		return PlaySkinLayoutMetrics.inspect(skin);
	}

	private static PlaySkinLayoutMetrics buildFallbackMetrics() {
		final PlaySkin skin = newHdPlaySkin();
		skin.setLaneRegion(new Rectangle[]{new Rectangle(450f, 140f, 380f, 580f)});
		return PlaySkinLayoutMetrics.inspect(skin);
	}

	private static PlaySkinLayoutMetrics buildWideDpMetrics() {
		final PlaySkin skin = newHdPlaySkin();
		skin.setLaneRegion(new Rectangle[]{
				new Rectangle(60f, 140f, 540f, 580f),
				new Rectangle(680f, 140f, 540f, 580f)
		});
		return PlaySkinLayoutMetrics.inspect(skin);
	}

	private static ArenaModels.ArenaSessionSnapshot sampleSnapshot(ArenaPhase phase) {
		final List<ArenaModels.ArenaSeat> seats = List.of(
				new ArenaModels.ArenaSeat(0, "p1", "Buranka", true, false, 1.0, true, true,
						ArenaSeatPlayState.PLAYING, 4, 7500, 20,
						new ArenaModels.ArenaLiveTelemetry(2800, 1500, 2000, 8, 420, "HARD", 92f, true, false, false, 10)),
				new ArenaModels.ArenaSeat(2, "p3", "Astra", false, true, 0.92, true, true,
						ArenaSeatPlayState.PLAYING, 3, 7300, 26,
						new ArenaModels.ArenaLiveTelemetry(2740, 1500, 2000, 11, 310, "NORMAL", 84f, true, false, false, 10)),
				new ArenaModels.ArenaSeat(3, "p4", "Tools", false, true, 0.88, true, true,
						ArenaSeatPlayState.PLAYING, 1, 6900, 38,
						new ArenaModels.ArenaLiveTelemetry(2600, 1500, 2000, 19, 180, "NORMAL", 70f, true, false, false, 10)));
		final ArenaMatchRules.StageSettlement st1 = ArenaMatchRules.settleStage(1, 2000, List.of(
				new ArenaMatchRules.SeatStageInput(0, 3800, 10, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(2, 3720, 14, 2000, false, false),
				new ArenaMatchRules.SeatStageInput(3, 3500, 28, 2000, false, false)));
		return new ArenaModels.ArenaSessionSnapshot(
				true, true, "ab12cd34", "After Hours", ArenaMode.SCORE_4P, "sl10~st1",
				phase, 5L, 1L, 2, 4, 1, 0, 0L, 0L, seats, List.of(), List.of(st1),
				ArenaMatchRules.computeStandingsForSeats(List.of(0, 2, 3), List.of(st1)),
				new ArenaModels.ArenaBlindPickView(true, null, true, List.of(true, true, true), 4, false),
				"", false);
	}
}
