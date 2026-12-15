package bms.player.beatoraja.skin;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.glutils.GLOnlyTextureData;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Array;

import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.skin.Skin.SkinObjectRenderer;

/** Verifies Phase 1.5 render batching (setFilter cache, SDF/Linear shader retention) and GPU HitErrorVisualizer. */
public final class SkinRenderHotPathTest {

    public static void main(String[] args) throws Exception {
        testSetFilterAndShaderBatching();
        testMixedPageBitmapFontBilinearTextureSize();
        testLegacyFallbackFlags();
        testGpuHitErrorVisualizerParityAndZeroUpload();
        testGpuHitErrorPixelEquivalenceEdgeClipAndTranslucentFallback();
        testHitErrorAlphaTransitions();
        System.out.println("SkinRenderHotPathTest passed (setFilter cache, linear/SDF shader batching, mixed-page BitmapFont bilinear u_textureSize, GPU HitErrorVisualizer pixel parity, edge clip & translucent fallback)");
    }

    private static void testMixedPageBitmapFontBilinearTextureSize() throws Exception {
        System.clearProperty(SkinObjectRenderer.RENDER_BATCH_OPT_PROPERTY);
        try (var env = new CountingGlEnvironment(new AtomicInteger())) {
            Texture page0Large = env.createTexture(2048, 2048);
            Texture page1Small = env.createTexture(116, 120);
            Texture page1Large = env.createTexture(2048, 2048);
            BitmapFont mixedFont = createTwoPageFont(page0Large, page1Small);
            BitmapFont uniformFont = createTwoPageFont(page0Large, page1Large);
            try {
                List<String> events = new ArrayList<>();
                TrackingBatch batch = TrackingBatch.create(events);
                TrackingShader bilinearShader = TrackingShader.create(events);
                TrackingShader sdfShader = TrackingShader.create(events);
                SkinObjectRenderer renderer = createRenderer(batch, sdfShader, bilinearShader);

                // Verify both GlyphLayout and String overloads for mixed-size multi-page font under TYPE_BILINEAR
                for (boolean useLayout : new boolean[] { true, false }) {
                    String mode = useLayout ? "GlyphLayout" : "String";
                    resetBilinearCache();
                    events.clear();

                    // 1) Page-0-only text: strictly u_textureSize=(2048, 2048), NEVER (116, 120)
                    renderer.setType(SkinObjectRenderer.TYPE_BILINEAR);
                    drawText(renderer, mixedFont, "AA", useLayout);
                    check(events.equals(List.of(
                            "FLUSH",
                            "UNIFORM:u_textureSize=2048x2048",
                            "DRAW:2048x2048:verts=40")),
                            mode + " page-0-only first draw unexpected events: " + events);

                    // 1b) Consecutive page-0-only draw: ZERO extra flushes and ZERO extra uniform updates!
                    events.clear();
                    renderer.setType(SkinObjectRenderer.TYPE_BILINEAR);
                    drawText(renderer, mixedFont, "AA", useLayout);
                    check(events.equals(List.of("DRAW:2048x2048:verts=40")),
                            mode + " consecutive page-0-only draw must do 0 extra flushes: " + events);

                    // 2) Page-1-only text: strictly u_textureSize=(116, 120)
                    events.clear();
                    renderer.setType(SkinObjectRenderer.TYPE_BILINEAR);
                    drawText(renderer, mixedFont, "B", useLayout);
                    check(events.equals(List.of(
                            "FLUSH",
                            "UNIFORM:u_textureSize=116x120",
                            "DRAW:116x120:verts=20")),
                            mode + " page-1-only draw unexpected events: " + events);

                    // 3) Mixed page-0 + page-1 text in the SAME draw: page 0 flushed under 2048x2048, page 1 under 116x120
                    events.clear();
                    renderer.setType(SkinObjectRenderer.TYPE_BILINEAR);
                    drawText(renderer, mixedFont, "AAB", useLayout);
                    check(events.equals(List.of(
                            "FLUSH",
                            "UNIFORM:u_textureSize=2048x2048",
                            "DRAW:2048x2048:verts=40",
                            "FLUSH",
                            "UNIFORM:u_textureSize=116x120",
                            "DRAW:116x120:verts=20")),
                            mode + " mixed page-0+page-1 draw unexpected events: " + events);

                    // 4) Empty text on mixed font: zero draws, zero uniform updates, zero flushes
                    events.clear();
                    renderer.setType(SkinObjectRenderer.TYPE_BILINEAR);
                    drawText(renderer, mixedFont, "", useLayout);
                    check(events.isEmpty(), mode + " empty mixed-font text should emit 0 events: " + events);

                    // 5) Uniform multi-page font (2048x2048 + 2048x2048): normal path with 1 uniform set & 0 inter-page flushes
                    events.clear();
                    renderer.setType(SkinObjectRenderer.TYPE_BILINEAR);
                    drawText(renderer, uniformFont, "AAB", useLayout);
                    check(events.equals(List.of(
                            "FLUSH",
                            "UNIFORM:u_textureSize=2048x2048",
                            "DRAW:2048x2048:verts=40",
                            "DRAW:2048x2048:verts=20")),
                            mode + " uniform multi-page first draw unexpected events: " + events);

                    events.clear();
                    renderer.setType(SkinObjectRenderer.TYPE_BILINEAR);
                    drawText(renderer, uniformFont, "AB", useLayout);
                    check(events.equals(List.of(
                            "DRAW:2048x2048:verts=20",
                            "DRAW:2048x2048:verts=20")),
                            mode + " uniform multi-page repeat draw must do 0 flushes/uniforms: " + events);

                    // 6) Non-bilinear modes (TYPE_NORMAL, TYPE_LINEAR, TYPE_DISTANCE_FIELD) on mixed-size font: never touch u_textureSize
                    for (int nonBilinear : new int[] {
                            SkinObjectRenderer.TYPE_NORMAL,
                            SkinObjectRenderer.TYPE_LINEAR,
                            SkinObjectRenderer.TYPE_DISTANCE_FIELD }) {
                        events.clear();
                        renderer.setType(nonBilinear);
                        drawText(renderer, mixedFont, "AB", useLayout);
                        check(events.stream().noneMatch(e -> e.startsWith("UNIFORM:")),
                                mode + " non-bilinear type=" + nonBilinear + " must not set u_textureSize: " + events);
                        check(events.equals(List.of(
                                "DRAW:2048x2048:verts=20",
                                "DRAW:116x120:verts=20")),
                                mode + " non-bilinear type=" + nonBilinear + " must still draw both pages: " + events);
                    }
                }
            } finally {
                resetBilinearCache();
                page0Large.dispose();
                page1Small.dispose();
                page1Large.dispose();
            }
        }
    }

    private static void drawText(SkinObjectRenderer renderer, BitmapFont font, String text, boolean useLayout) {
        if (useLayout) {
            GlyphLayout layout = new GlyphLayout(font, text);
            renderer.draw(font, layout, 10f, 50f, null);
        } else {
            renderer.draw(font, text, 10f, 50f, Color.WHITE);
        }
    }

    private static BitmapFont createTwoPageFont(Texture page0Tex, Texture page1Tex) {
        BitmapFont.BitmapFontData data = new BitmapFont.BitmapFontData();
        data.lineHeight = 32f;
        data.capHeight = 24f;
        data.ascent = 24f;
        data.descent = -8f;
        data.down = -32f;
        data.imagePaths = new String[] { "page0.png", "page1.png" };

        BitmapFont.Glyph glyphA = new BitmapFont.Glyph();
        glyphA.id = 'A';
        glyphA.page = 0;
        glyphA.srcX = 0;
        glyphA.srcY = 0;
        glyphA.width = 16;
        glyphA.height = 24;
        glyphA.xadvance = 18;
        data.setGlyph('A', glyphA);

        BitmapFont.Glyph glyphB = new BitmapFont.Glyph();
        glyphB.id = 'B';
        glyphB.page = 1;
        glyphB.srcX = 0;
        glyphB.srcY = 0;
        glyphB.width = 16;
        glyphB.height = 24;
        glyphB.xadvance = 18;
        data.setGlyph('B', glyphB);

        Array<TextureRegion> regions = new Array<>(2);
        regions.add(new TextureRegion(page0Tex));
        regions.add(new TextureRegion(page1Tex));
        return new BitmapFont(data, regions, true);
    }

    private static void resetBilinearCache() throws Exception {
        KeyboardQueueTestSupport.set(null, SkinObjectRenderer.class, "bilinearProgram", null);
        KeyboardQueueTestSupport.set(null, SkinObjectRenderer.class, "bilinearWidth", 0);
        KeyboardQueueTestSupport.set(null, SkinObjectRenderer.class, "bilinearHeight", 0);
    }

    private static void testHitErrorAlphaTransitions() throws Exception {
        var uploads = new AtomicInteger();
        try (var env = new CountingGlEnvironment(new AtomicInteger(), new AtomicInteger(), uploads)) {
            var v = createVisualizer();
            try {
                var renderer = createRenderer(TrackingBatch.create(), null);
                long[] recent = new long[100];
                Arrays.fill(recent, Long.MIN_VALUE);
                int[] area = {-18, 18, -40, 40, -100, 100, -200, 200};
                recent[0] = 100;
                injectHitErrorState(v, recent, 0, area);
                v.draw(renderer);
                check((Long) getField(v, "ema") == 10L, "First sample advances EMA");
                v.color.a = 0.5f;
                v.draw(renderer);
                check((Long) getField(v, "ema") == 10L, "First fallback must not repeat the GPU sample");

                // The cached Pixmap contains sample 0. Sample 1 arrives while fully opaque.
                int before = uploads.get();
                v.color.a = 1f;
                recent[1] = -90;
                injectHitErrorState(v, recent, 1, area);
                v.draw(renderer);
                check(uploads.get() == before, "GPU sample should not upload a Pixmap");
                v.color.a = 0.5f;
                v.draw(renderer);
                v.draw(renderer);
                check(uploads.get() == before + 1, "Refresh stale fallback pixels exactly once after a GPU sample");
                check((Long) getField(v, "ema") == 0L, "Fading must not count a judgment twice");
                var pixels = (com.badlogic.gdx.graphics.Pixmap) getField(v, "shape");
                check((pixels.getPixel(158, 30) & 255) != 0, "Fallback displays the latest hit");
            } finally {
                v.dispose();
            }
        }
    }

    private static void testSetFilterAndShaderBatching() throws Exception {
        System.clearProperty(SkinObjectRenderer.RENDER_BATCH_OPT_PROPERTY);
        AtomicInteger texParamCalls = new AtomicInteger();
        try (var env = new CountingGlEnvironment(texParamCalls)) {
            Texture texture = env.createTexture();
            TextureRegion region = new TextureRegion(texture);
            texParamCalls.set(0);
            try {
                TrackingBatch batch = TrackingBatch.create();
                ShaderProgram sdfShader = KeyboardQueueTestSupport.allocate(ShaderProgram.class);
                SkinObjectRenderer renderer = createRenderer(batch, sdfShader);

                // 1) TYPE_LINEAR: setFilter only called on first draw (Nearest -> Linear); 0 redundant setShader(null).
                for (int i = 0; i < 6; i++) {
                    renderer.setType(SkinObjectRenderer.TYPE_LINEAR);
                    renderer.draw(region, i * 10f, 0f, 10f, 10f);
                    check(renderer.getType() == SkinObjectRenderer.TYPE_NORMAL,
                            "postDraw must still reset type to TYPE_NORMAL");
                }
                check(texParamCalls.get() == 2,
                        "Expected exactly 2 glTexParameterf calls (min+mag once), got " + texParamCalls.get());
                check(batch.setShaderCalls == 0,
                        "TYPE_LINEAR must not trigger redundant setShader(null) flushes, got " + batch.setShaderCalls);

                // 2) Consecutive TYPE_DISTANCE_FIELD: shader switches once on entry, stays bound across runs.
                for (int i = 0; i < 4; i++) {
                    renderer.setType(SkinObjectRenderer.TYPE_DISTANCE_FIELD);
                    renderer.draw(region, i * 10f, 20f, 10f, 10f);
                    check(renderer.getType() == SkinObjectRenderer.TYPE_NORMAL,
                            "postDraw must still reset SDF type to TYPE_NORMAL");
                }
                check(batch.setShaderCalls == 1 && batch.currentShader == sdfShader,
                        "Consecutive SDF draws should bind shader once, got calls=" + batch.setShaderCalls);

                // 3) Next TYPE_NORMAL draw lazily restores null shader.
                renderer.draw(region, 0f, 40f, 10f, 10f);
                check(batch.setShaderCalls == 2 && batch.currentShader == null,
                        "Switching to TYPE_NORMAL must restore null shader, got calls=" + batch.setShaderCalls);

                // 4) Ending skin with SDF active restores null shader in restoreNormalBlend().
                renderer.setType(SkinObjectRenderer.TYPE_DISTANCE_FIELD);
                renderer.draw(region, 0f, 60f, 10f, 10f);
                check(batch.currentShader == sdfShader, "SDF shader active before restoreNormalBlend");
                renderer.restoreNormalBlend();
                check(batch.currentShader == null, "restoreNormalBlend must restore default shader");

                // 5) getSpriteBatch() also restores default shader before external FBO/batch use.
                renderer.setType(SkinObjectRenderer.TYPE_DISTANCE_FIELD);
                renderer.draw(region, 0f, 80f, 10f, 10f);
                check(batch.currentShader == sdfShader, "SDF shader active before getSpriteBatch");
                renderer.getSpriteBatch();
                check(batch.currentShader == null, "getSpriteBatch must restore default shader");
            } finally {
                texture.dispose();
            }
        }
    }

    private static void testLegacyFallbackFlags() throws Exception {
        System.setProperty(SkinObjectRenderer.RENDER_BATCH_OPT_PROPERTY, "false");
        try {
            AtomicInteger texParamCalls = new AtomicInteger();
            try (var env = new CountingGlEnvironment(texParamCalls)) {
                Texture texture = env.createTexture();
                TextureRegion region = new TextureRegion(texture);
                texParamCalls.set(0);
                try {
                    TrackingBatch batch = TrackingBatch.create();
                    ShaderProgram sdfShader = KeyboardQueueTestSupport.allocate(ShaderProgram.class);
                    SkinObjectRenderer renderer = createRenderer(batch, sdfShader);

                    for (int i = 0; i < 3; i++) {
                        renderer.setType(SkinObjectRenderer.TYPE_LINEAR);
                        renderer.draw(region, 0f, 0f, 10f, 10f);
                    }
                    check(texParamCalls.get() == 6,
                            "Legacy opt-out should call setFilter on every draw (6 glTexParameterf), got " + texParamCalls.get());
                    check(batch.setShaderCalls == 3,
                            "Legacy opt-out should call setShader(null) in postDraw on every LINEAR draw, got " + batch.setShaderCalls);
                } finally {
                    texture.dispose();
                }
            }
        } finally {
            System.clearProperty(SkinObjectRenderer.RENDER_BATCH_OPT_PROPERTY);
        }
    }

    private static void testGpuHitErrorVisualizerParityAndZeroUpload() throws Exception {
        com.badlogic.gdx.utils.GdxNativesLoader.load();
        System.clearProperty(SkinHitErrorVisualizer.GPU_HIT_ERROR_PROPERTY);
        AtomicInteger texSubImageCalls = new AtomicInteger();
        AtomicInteger texImageCalls = new AtomicInteger();
        try (var env = new CountingGlEnvironment(new AtomicInteger(), texImageCalls, texSubImageCalls)) {
            long[] recent = new long[100];
            Arrays.fill(recent, Long.MIN_VALUE);
            int[] judgeArea = new int[] { -18, 18, -40, 40, -100, 100, -200, 200 };

            SkinHitErrorVisualizer gpuVis = createVisualizer();
            SkinHitErrorVisualizer legacyVis = createVisualizer();
            try {
                TrackingBatch gpuBatch = TrackingBatch.create();
                TrackingBatch legacyBatch = TrackingBatch.create();
                SkinObjectRenderer gpuRenderer = createRenderer(gpuBatch, null);
                SkinObjectRenderer legacyRenderer = createRenderer(legacyBatch, null);

                long[] samples = { 10, -25, 50, Long.MIN_VALUE, -5, 120, -15, 0, 35, -80 };
                for (int i = 0; i < samples.length; i++) {
                    recent[i] = samples[i];
                    injectHitErrorState(gpuVis, recent, i, judgeArea);
                    injectHitErrorState(legacyVis, recent, i, judgeArea);

                    // Draw twice per index in GPU mode to confirm EMA only updates once per index change
                    System.clearProperty(SkinHitErrorVisualizer.GPU_HIT_ERROR_PROPERTY);
                    gpuVis.draw(gpuRenderer);
                    int drawsFirst = gpuBatch.draws.size();
                    gpuVis.draw(gpuRenderer);
                    check(gpuBatch.draws.size() > drawsFirst, "GPU HitErrorVisualizer should emit quad draws");

                    System.setProperty(SkinHitErrorVisualizer.GPU_HIT_ERROR_PROPERTY, "false");
                    legacyVis.draw(legacyRenderer);
                    System.clearProperty(SkinHitErrorVisualizer.GPU_HIT_ERROR_PROPERTY);

                    long gpuEma = (Long) getField(gpuVis, "ema");
                    long legacyEma = (Long) getField(legacyVis, "ema");
                    check(gpuEma == legacyEma,
                            "EMA mismatch at sample " + i + ": gpu=" + gpuEma + " legacy=" + legacyEma);
                }

                // Confirm GPU visualizer never created a CPU shape Pixmap or shapetex, and all quads stay in bounds.
                check(getField(gpuVis, "shape") == null && getField(gpuVis, "shapetex") == null,
                        "GPU HitErrorVisualizer must not allocate CPU shape Pixmap/shapetex");
                check(getField(legacyVis, "shape") != null && getField(legacyVis, "shapetex") != null,
                        "Legacy opt-out must retain CPU Pixmap/shapetex path");
                check(!gpuBatch.draws.isEmpty(), "Expected recorded GPU quads");
                for (float[] d : gpuBatch.draws) {
                    check(Float.isFinite(d[0]) && Float.isFinite(d[1]) && Float.isFinite(d[2]) && Float.isFinite(d[3]),
                            "Non-finite quad geometry");
                    check(d[2] > 0f && d[3] > 0f, "Positive quad dimensions expected");
                    // Vertical bounds must strictly lie within [region.y, region.y + region.height]
                    check(d[1] >= 200f - 0.05f && d[1] + d[3] <= 260f + 0.05f,
                            "Quad y out of region bounds: y=" + d[1] + " h=" + d[3]);
                    check(d[0] >= 100f - 0.05f && d[0] + d[2] <= 500f + 0.05f,
                            "Quad x out of region bounds: x=" + d[0] + " w=" + d[2]);
                }

                // Zero glTexSubImage2D from GPU path alone (verify isolated fresh GPU run).
                texSubImageCalls.set(0);
                texImageCalls.set(0);
                SkinHitErrorVisualizer isolatedGpu = createVisualizer();
                try {
                    TrackingBatch isolatedBatch = TrackingBatch.create();
                    SkinObjectRenderer isolatedRenderer = createRenderer(isolatedBatch, null);
                    for (int i = 0; i < samples.length; i++) {
                        injectHitErrorState(isolatedGpu, recent, i, judgeArea);
                        isolatedGpu.draw(isolatedRenderer);
                    }
                    check(texSubImageCalls.get() == 0,
                            "GPU HitErrorVisualizer must perform 0 glTexSubImage2D uploads, got " + texSubImageCalls.get());
                    check(texImageCalls.get() == 2,
                            "GPU HitErrorVisualizer (emaMode=3) should upload static white+triangle textures only once (2), got " + texImageCalls.get());
                } finally {
                    isolatedGpu.dispose();
                }
            } finally {
                gpuVis.dispose();
                legacyVis.dispose();
                System.clearProperty(SkinHitErrorVisualizer.GPU_HIT_ERROR_PROPERTY);
            }
        }
    }

    private static void testGpuHitErrorPixelEquivalenceEdgeClipAndTranslucentFallback() throws Exception {
        com.badlogic.gdx.utils.GdxNativesLoader.load();
        System.clearProperty(SkinHitErrorVisualizer.GPU_HIT_ERROR_PROPERTY);
        try (var env = new CountingGlEnvironment(new AtomicInteger())) {
            int width = 100;
            int winLen = 20;
            int height = winLen * 2;
            long[] recent = new long[100];
            Arrays.fill(recent, Long.MIN_VALUE);
            int[] judgeArea = new int[] { -18, 18, -40, 40, -100, 100, -200, 200 };

            // 1) Extreme left & right EMA values (-150ms and +150ms) must clip triangle strictly inside [region.x, region.x+width].
            for (long extreme : new long[] { -150L, 150L, 0L }) {
                SkinHitErrorVisualizer gpu = new SkinHitErrorVisualizer(
                        width, 150, 2, 1, 1, 3,
                        "FFFFFF80", "FFFFFFFF",
                        "00FF00FF", "FFFF00FF", "FF8800FF", "FF0000FF", "880000FF",
                        "00FFFFFF", 1.0f, winLen, 0, 1);
                SkinHitErrorVisualizer legacy = new SkinHitErrorVisualizer(
                        width, 150, 2, 1, 1, 3,
                        "FFFFFF80", "FFFFFFFF",
                        "00FF00FF", "FFFF00FF", "FF8800FF", "FF0000FF", "880000FF",
                        "00FFFFFF", 1.0f, winLen, 0, 1);
                try {
                    gpu.region.set(0f, 0f, width, height);
                    gpu.color.set(1f, 1f, 1f, 1f);
                    legacy.region.set(0f, 0f, width, height);
                    legacy.color.set(1f, 1f, 1f, 1f);

                    Arrays.fill(recent, Long.MIN_VALUE);
                    recent[0] = 0L;
                    recent[1] = 0L; // overlaps recent[0] + center line
                    recent[2] = extreme; // pushes EMA to extreme edge (alpha=1.0)
                    injectHitErrorState(gpu, recent, 2, judgeArea);
                    injectHitErrorState(legacy, recent, 2, judgeArea);

                    TrackingBatch gpuBatch = TrackingBatch.create();
                    SkinObjectRenderer gpuRenderer = createRenderer(gpuBatch, null);
                    System.clearProperty(SkinHitErrorVisualizer.GPU_HIT_ERROR_PROPERTY);
                    gpu.draw(gpuRenderer);

                    TrackingBatch legacyBatch = TrackingBatch.create();
                    SkinObjectRenderer legacyRenderer = createRenderer(legacyBatch, null);
                    System.setProperty(SkinHitErrorVisualizer.GPU_HIT_ERROR_PROPERTY, "false");
                    legacy.draw(legacyRenderer);
                    System.clearProperty(SkinHitErrorVisualizer.GPU_HIT_ERROR_PROPERTY);

                    // Verify EVERY GPU draw (including clipped EMA triangle) lies strictly inside [0, width] x [0, height].
                    for (float[] d : gpuBatch.draws) {
                        check(d[0] >= -0.05f && d[0] + d[2] <= width + 0.05f,
                                "Clipped GPU draw x overflow at extreme=" + extreme + ": x=" + d[0] + " w=" + d[2]);
                        check(d[1] >= -0.05f && d[1] + d[3] <= height + 0.05f,
                                "Clipped GPU draw y overflow at extreme=" + extreme + ": y=" + d[1] + " h=" + d[3]);
                    }

                    // Pixel-level raster equivalence check (excluding triangle rasterizer sub-pixel edge):
                    // verify opaque overlapping lines + center line match legacy Pixmap pixel-for-pixel.
                    com.badlogic.gdx.graphics.Pixmap legacyPixmap = (com.badlogic.gdx.graphics.Pixmap) getField(legacy, "shape");
                    check(legacyPixmap != null, "Legacy Pixmap expected");
                    // Composite GPU whiteTex quads onto black background and compare center line & note bar rows
                    int[][] gpuRgb = new int[height][width];
                    for (int i = 0; i < gpuBatch.draws.size(); i++) {
                        TextureRegion tr = gpuBatch.drawRegions.get(i);
                        TextureRegion white = (TextureRegion) getField(gpu, "whiteTex");
                        if (tr != white) continue;
                        float[] d = gpuBatch.draws.get(i);
                        Color c = gpuBatch.drawColors.get(i);
                        int x0 = Math.max(0, Math.round(d[0]));
                        int x1 = Math.min(width, Math.round(d[0] + d[2]));
                        int py0 = Math.max(0, height - Math.round(d[1] + d[3]));
                        int py1 = Math.min(height, height - Math.round(d[1]));
                        for (int py = py0; py < py1; py++) {
                            for (int px = x0; px < x1; px++) {
                                gpuRgb[py][px] = blendOver(gpuRgb[py][px], c);
                            }
                        }
                    }
                    // Check bottom half rows (below EMA triangle height = height/3) where only bars + center line live:
                    int triBottom = height / 3 + 2;
                    for (int py = triBottom; py < height; py++) {
                        for (int px = 0; px < width; px++) {
                            int legacyRgba = legacyPixmap.getPixel(px, py);
                            int legacyPremul = blendPixmapPixelOverBlack(legacyRgba);
                            check(gpuRgb[py][px] == legacyPremul,
                                    "Pixel mismatch at extreme=" + extreme + " (" + px + "," + py
                                            + "): gpu=" + Integer.toHexString(gpuRgb[py][px])
                                            + " legacy=" + Integer.toHexString(legacyPremul));
                        }
                    }
                } finally {
                    gpu.dispose();
                    legacy.dispose();
                    System.clearProperty(SkinHitErrorVisualizer.GPU_HIT_ERROR_PROPERTY);
                }
            }

            // 2) Translucent object alpha (color.a = 0.5) MUST fall back to legacy Pixmap so overlapping opaque lines stay 0.5 (not 0.75).
            SkinHitErrorVisualizer translucent = createVisualizer();
            try {
                translucent.color.set(1f, 1f, 1f, 0.5f);
                recent[0] = 0L;
                injectHitErrorState(translucent, recent, 0, judgeArea);
                TrackingBatch batch = TrackingBatch.create();
                translucent.draw(createRenderer(batch, null));
                check(getField(translucent, "shape") != null && getField(translucent, "shapetex") != null,
                        "Translucent color.a < 1 must fall back to legacy Pixmap compositing");
                check(getField(translucent, "whiteTex") == null,
                        "Translucent fallback should not allocate GPU quad textures");
            } finally {
                translucent.dispose();
            }

            // 3) Non-normal blend mode (additive blend = 2) MUST fall back to legacy Pixmap.
            SkinHitErrorVisualizer additive = createVisualizer();
            try {
                KeyboardQueueTestSupport.set(additive, SkinObject.class, "dstblend", 2);
                recent[0] = 0L;
                injectHitErrorState(additive, recent, 0, judgeArea);
                TrackingBatch batch = TrackingBatch.create();
                additive.draw(createRenderer(batch, null));
                check(getField(additive, "shape") != null && getField(additive, "shapetex") != null,
                        "Non-normal blend mode must fall back to legacy Pixmap compositing");
            } finally {
                additive.dispose();
            }
        }
    }

    private static int blendOver(int dstRgb, Color src) {
        int dr = (dstRgb >>> 16) & 0xFF;
        int dg = (dstRgb >>> 8) & 0xFF;
        int db = dstRgb & 0xFF;
        float a = src.a;
        int r = Math.round(src.r * 255f * a + dr * (1f - a));
        int g = Math.round(src.g * 255f * a + dg * (1f - a));
        int b = Math.round(src.b * 255f * a + db * (1f - a));
        return (r << 16) | (g << 8) | b;
    }

    private static int blendPixmapPixelOverBlack(int rgba8888) {
        int sr = (rgba8888 >>> 24) & 0xFF;
        int sg = (rgba8888 >>> 16) & 0xFF;
        int sb = (rgba8888 >>> 8) & 0xFF;
        float a = (rgba8888 & 0xFF) / 255f;
        int r = Math.round(sr * a);
        int g = Math.round(sg * a);
        int b = Math.round(sb * a);
        return (r << 16) | (g << 8) | b;
    }

    private static SkinHitErrorVisualizer createVisualizer() {
        SkinHitErrorVisualizer v = new SkinHitErrorVisualizer(
                200, 150, 2, 1, 1, 3,
                "FFFFFF80", "FFFFFFFF",
                "00FF00FF", "FFFF00FF", "FF8800FF", "FF0000FF", "880000FF",
                "00FFFFFF", 0.1f, 30, 0, 1);
        v.region.set(100f, 200f, 400f, 60f);
        v.color.set(1f, 1f, 1f, 1f);
        return v;
    }

    private static void injectHitErrorState(SkinHitErrorVisualizer v, long[] recent, int index, int[] judgeArea) throws Exception {
        KeyboardQueueTestSupport.set(v, SkinHitErrorVisualizer.class, "recent", recent);
        KeyboardQueueTestSupport.set(v, SkinHitErrorVisualizer.class, "index", index);
        KeyboardQueueTestSupport.set(v, SkinHitErrorVisualizer.class, "judgeArea", judgeArea);
    }

    private static Object getField(Object target, String name) throws Exception {
        var f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static SkinObjectRenderer createRenderer(TrackingBatch batch, ShaderProgram sdfShader) throws Exception {
        return createRenderer(batch, sdfShader, null);
    }

    private static SkinObjectRenderer createRenderer(TrackingBatch batch, ShaderProgram sdfShader, ShaderProgram bilinearShader) throws Exception {
        SkinObjectRenderer r = KeyboardQueueTestSupport.allocate(SkinObjectRenderer.class);
        KeyboardQueueTestSupport.set(r, SkinObjectRenderer.class, "sprite", batch);
        ShaderProgram[] shaders = new ShaderProgram[6];
        shaders[SkinObjectRenderer.TYPE_BILINEAR] = bilinearShader;
        shaders[SkinObjectRenderer.TYPE_DISTANCE_FIELD] = sdfShader;
        KeyboardQueueTestSupport.set(r, SkinObjectRenderer.class, "shaders", shaders);
        KeyboardQueueTestSupport.set(r, SkinObjectRenderer.class, "color", new Color(Color.WHITE));
        KeyboardQueueTestSupport.set(r, SkinObjectRenderer.class, "orgcolor", new Color(Color.WHITE));
        return r;
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    static final class TrackingShader extends ShaderProgram {
        List<String> eventLog;

        private TrackingShader() {
            super("", "");
        }

        static TrackingShader create(List<String> eventLog) throws Exception {
            TrackingShader s = KeyboardQueueTestSupport.allocate(TrackingShader.class);
            s.eventLog = eventLog;
            return s;
        }

        @Override
        public void setUniformf(String name, float value1, float value2) {
            if (eventLog != null) {
                eventLog.add("UNIFORM:" + name + "=" + Math.round(value1) + "x" + Math.round(value2));
            }
        }
    }

    static final class TrackingBatch extends SpriteBatch {
        List<float[]> draws;
        List<TextureRegion> drawRegions;
        List<Color> drawColors;
        List<String> eventLog;
        Color color;
        ShaderProgram currentShader;
        int setShaderCalls;
        int flushCalls;

        static TrackingBatch create() throws Exception {
            return create(null);
        }

        static TrackingBatch create(List<String> eventLog) throws Exception {
            TrackingBatch b = KeyboardQueueTestSupport.allocate(TrackingBatch.class);
            b.draws = new ArrayList<>();
            b.drawRegions = new ArrayList<>();
            b.drawColors = new ArrayList<>();
            b.eventLog = eventLog;
            b.color = new Color(Color.WHITE);
            return b;
        }

        @Override public Color getColor() { return color; }
        @Override public void setColor(Color tint) { color.set(tint); }
        @Override public void setBlendFunction(int srcFunc, int dstFunc) { }
        @Override public void flush() {
            flushCalls++;
            if (eventLog != null) {
                eventLog.add("FLUSH");
            }
        }
        @Override public void setShader(ShaderProgram shader) {
            setShaderCalls++;
            currentShader = shader;
        }
        @Override public void draw(TextureRegion region, float x, float y, float width, float height) {
            draws.add(new float[] { x, y, width, height });
            drawRegions.add(region);
            drawColors.add(new Color(color));
        }
        @Override public void draw(Texture texture, float x, float y, float width, float height) {
            draws.add(new float[] { x, y, width, height });
            drawRegions.add(null);
            drawColors.add(new Color(color));
        }
        @Override public void draw(Texture texture, float[] spriteVertices, int offset, int count) {
            if (eventLog != null) {
                eventLog.add("DRAW:" + texture.getWidth() + "x" + texture.getHeight() + ":verts=" + count);
            }
        }
    }

    private static final class CountingGlEnvironment implements AutoCloseable {
        private final GL20 prevGl = Gdx.gl;
        private final GL20 prevGl20 = Gdx.gl20;
        private final com.badlogic.gdx.Graphics prevGraphics = Gdx.graphics;
        private int nextHandle = 1;

        CountingGlEnvironment(AtomicInteger texParamCalls) {
            this(texParamCalls, new AtomicInteger(), new AtomicInteger());
        }

        CountingGlEnvironment(AtomicInteger texParamCalls, AtomicInteger texImageCalls, AtomicInteger texSubImageCalls) {
            GL20 gl = (GL20) Proxy.newProxyInstance(GL20.class.getClassLoader(), new Class<?>[] { GL20.class },
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "glGenTexture" -> { return nextHandle++; }
                            case "glTexParameterf", "glTexParameteri" -> texParamCalls.incrementAndGet();
                            case "glTexImage2D" -> texImageCalls.incrementAndGet();
                            case "glTexSubImage2D" -> texSubImageCalls.incrementAndGet();
                            default -> { }
                        }
                        return method.getReturnType() == int.class ? 0 : null;
                    });
            Gdx.gl = gl;
            Gdx.gl20 = gl;
            Gdx.graphics = MockTextureEnvironment.graphicsWithoutExtensions();
        }

        Texture createTexture() {
            return createTexture(16, 16);
        }

        Texture createTexture(int width, int height) {
            return new Texture(new GLOnlyTextureData(width, height, 0,
                    GL20.GL_RGBA, GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE));
        }

        @Override
        public void close() {
            Gdx.gl = prevGl;
            Gdx.gl20 = prevGl20;
            Gdx.graphics = prevGraphics;
        }
    }
}
