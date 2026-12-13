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
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.glutils.GLOnlyTextureData;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;

import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.skin.Skin.SkinObjectRenderer;

/** Verifies Phase 1.5 render batching (setFilter cache, SDF/Linear shader retention) and GPU HitErrorVisualizer. */
public final class SkinRenderHotPathTest {

    public static void main(String[] args) throws Exception {
        testSetFilterAndShaderBatching();
        testLegacyFallbackFlags();
        testGpuHitErrorVisualizerParityAndZeroUpload();
        System.out.println("SkinRenderHotPathTest passed (setFilter cache, linear/SDF shader batching, GPU HitErrorVisualizer & opt-outs)");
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
        SkinObjectRenderer r = KeyboardQueueTestSupport.allocate(SkinObjectRenderer.class);
        KeyboardQueueTestSupport.set(r, SkinObjectRenderer.class, "sprite", batch);
        ShaderProgram[] shaders = new ShaderProgram[6];
        shaders[SkinObjectRenderer.TYPE_DISTANCE_FIELD] = sdfShader;
        KeyboardQueueTestSupport.set(r, SkinObjectRenderer.class, "shaders", shaders);
        KeyboardQueueTestSupport.set(r, SkinObjectRenderer.class, "color", new Color(Color.WHITE));
        KeyboardQueueTestSupport.set(r, SkinObjectRenderer.class, "orgcolor", new Color(Color.WHITE));
        return r;
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    static final class TrackingBatch extends SpriteBatch {
        List<float[]> draws;
        Color color;
        ShaderProgram currentShader;
        int setShaderCalls;
        int flushCalls;

        static TrackingBatch create() throws Exception {
            TrackingBatch b = KeyboardQueueTestSupport.allocate(TrackingBatch.class);
            b.draws = new ArrayList<>();
            b.color = new Color(Color.WHITE);
            return b;
        }

        @Override public Color getColor() { return color; }
        @Override public void setColor(Color tint) { color.set(tint); }
        @Override public void setBlendFunction(int srcFunc, int dstFunc) { }
        @Override public void flush() { flushCalls++; }
        @Override public void setShader(ShaderProgram shader) {
            setShaderCalls++;
            currentShader = shader;
        }
        @Override public void draw(TextureRegion region, float x, float y, float width, float height) {
            draws.add(new float[] { x, y, width, height });
        }
        @Override public void draw(Texture texture, float x, float y, float width, float height) {
            draws.add(new float[] { x, y, width, height });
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
            return new Texture(new GLOnlyTextureData(16, 16, 0,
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
