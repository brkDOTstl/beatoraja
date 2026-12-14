package bms.player.beatoraja.video;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

import org.bytedeco.javacv.Frame;
import static org.bytedeco.ffmpeg.global.avutil.*;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.utils.GdxNativesLoader;
import com.badlogic.gdx.utils.GdxRuntimeException;
import bms.player.beatoraja.song.SongResources;

/** Real native Pixmaps, a controllable render queue and GL calls that never open a window. */
public final class Phase4BVideoTest {
    public static void main(String[] args) throws Exception {
        GdxNativesLoader.load();
        try (MockGL gl = new MockGL()) {
            conversionAndResize(gl);
            yuvParity(gl);
            concurrentUpload(gl);
            failedUpload(gl);
            check(gl.created.get() == gl.deleted.get(), "GL texture leaked");
        }
        System.out.println("Phase4BVideoTest passed");
    }

    private static void conversionAndResize(MockGL gl) throws Exception {
        FFmpegProcessor player = new FFmpegProcessor(1);
        var worker = worker(player);
        try (var bgr = new BgrFrameConverter(); var bgra = new BgrFrameConverter(4)) {
            for (int width : new int[] { 7, 17, 7 }) {
                var raw = av_frame_alloc();
                try {
                    raw.width(width).height(3).format(AV_PIX_FMT_BGRA);
                    check(av_frame_get_buffer(raw, 32) >= 0, "native image allocation");
                    int stride = raw.linesize(0);
                    ByteBuffer bytes = raw.data(0).capacity(3L * stride).asByteBuffer();
                    for (int y = 0; y < 3; y++) for (int x = 0; x < width; x++) {
                        int i = y * stride + x * 4;
                        bytes.put(i, (byte) x).put(i+1, (byte) y).put(i+2, (byte) 195).put(i+3, (byte) 27);
                    }
                    Frame input = new Frame();
                    input.opaque = raw;
                    Frame converted = bgra.convert(input);
                    check(bgr.convert(input).imageChannels == 3 && converted.imageChannels == 4, "channel contract");
                    check(converted.imageStride > width * 4, "alignment coverage");
                    worker.publishFrame(converted);
                    gl.drainOne();
                    check(gl.pixels.length == width * 3 * 4, "upload size");
                    for (int y = 0; y < 3; y++) for (int x = 0; x < width; x++) {
                        int p = (y * width + x) * 4;
                        check(gl.pixels[p] == x && gl.pixels[p+1] == y && (gl.pixels[p+2] & 255) == 195
                                && (gl.pixels[p+3] & 255) == 255, "BGRA row or opaque alpha mismatch");
                    }
                } finally {
                    av_frame_free(raw);
                }
            }
        } finally {
            player.dispose();
            worker.closePixmaps();
        }
    }

    private static void yuvParity(MockGL gl) throws Exception {
        var player = new FFmpegProcessor(1);
        var worker = worker(player);
        var raw = av_frame_alloc();
        try (var legacy = new BgrFrameConverter(); var video = new BgrFrameConverter(4)) {
            raw.width(66).height(32).format(AV_PIX_FMT_YUV420P);
            check(av_frame_get_buffer(raw, 32) >= 0, "YUV allocation");
            for (int plane = 0; plane < 3; plane++) {
                int height = plane == 0 ? 32 : 16;
                int width = plane == 0 ? 66 : 33;
                int stride = raw.linesize(plane);
                var data = raw.data(plane).capacity((long) stride * height).asByteBuffer();
                for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                    data.put(y * stride + x, (byte)(16 + (x * 7 + y * 13 + plane * 73) % 216));
                }
            }
            Frame input = new Frame();
            input.opaque = raw;
            Frame expected = legacy.convert(input);
            ByteBuffer bgr = (ByteBuffer) expected.image[0];
            worker.publishFrame(video.convert(input));
            gl.drainOne();
            for (int y = 0; y < 32; y++) for (int x = 0; x < 66; x++) {
                int index = (y * 66 + x) * 4;
                for (int c = 0; c < 3; c++) {
                    check(gl.pixels[index+c] == bgr.get(y * expected.imageStride + 3*x+c), "YUV channel parity");
                }
                check((gl.pixels[index+3] & 255) == 255, "YUV opaque alpha");
            }
        } finally {
            av_frame_free(raw);
            player.dispose();
            worker.closePixmaps();
        }
    }

    private static FFmpegProcessor.MovieSeekThread worker(FFmpegProcessor player) throws Exception {
        var worker = player.new MovieSeekThread(SongResources.fromPath(Path.of("unused.avi")));
        var field = FFmpegProcessor.class.getDeclaredField("movieseek");
        field.setAccessible(true);
        field.set(player, worker);
        return worker;
    }

    private static Frame frame(int value) {
        Frame frame = new Frame();
        frame.imageWidth = 8;
        frame.imageHeight = 4;
        frame.imageStride = 32;
        frame.imageChannels = 4;
        frame.image = new ByteBuffer[] { ByteBuffer.allocate(128).put(0, (byte) value) };
        return frame;
    }

    private static void concurrentUpload(MockGL gl) throws Exception {
        var player = new FFmpegProcessor(1);
        var worker = worker(player);
        worker.publishFrame(frame(1));
        worker.publishFrame(frame(2));
        worker.publishFrame(frame(3));
        check(gl.queue.size() == 1, "coalesced render callback");
        gl.drainOne();
        check(gl.pixels[0] == 3, "latest frame wins");
        gl.beforeSubImage = unused -> {
            worker.publishFrame(frame(22));
            worker.publishFrame(frame(23));
            check(gl.queue.isEmpty(), "no nested callbacks during upload");
        };
        worker.publishFrame(frame(21));
        gl.drainOne();
        check(gl.pixels[0] == 21 && gl.queue.size() == 1, "one follow-up after concurrent publishes");
        gl.beforeSubImage = null;
        gl.drainOne();
        check(gl.pixels[0] == 23, "follow-up uses the newest frame");
        int deleted = gl.deleted.get();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        gl.beforeSubImage = handle -> {
            started.countDown();
            try {
                check(release.await(4, TimeUnit.SECONDS), "decoder blocked behind GL");
            } catch (InterruptedException e) { throw new AssertionError(e); }
        };
        worker.publishFrame(frame(4));
        FutureTask<Void> render = new FutureTask<>(gl.queue.remove(), null);
        Thread thread = new Thread(render, "test-texture-upload");
        thread.start();
        try {
            check(started.await(2, TimeUnit.SECONDS), "upload not started");
            for (int i = 5; i < 12; i++) worker.publishFrame(frame(i));
            player.dispose();
            player.dispose();
            worker.closePixmaps();
            check(gl.deleted.get() == deleted, "texture freed during draw");
        } finally {
            release.countDown();
            thread.join(5000);
            gl.beforeSubImage = null;
        }
        render.get(1, TimeUnit.SECONDS);
        check(gl.pixels[0] == 4, "upload buffer overwritten while GL was reading");
        check(gl.deleted.get() == deleted + 1 && player.getFrame(10) == null, "delayed disposal");
        check(gl.queue.isEmpty(), "callback survived shutdown");
    }

    private static void failedUpload(MockGL gl) throws Exception {
        FFmpegProcessor player = new FFmpegProcessor(1);
        var worker = worker(player);
        try {
            worker.publishFrame(frame(12));
            gl.drainOne();
            gl.beforeSubImage = ignored -> { throw new IllegalStateException("intentional simulated GL failure"); };
            worker.publishFrame(frame(13));
            try {
                gl.drainOne();
                throw new AssertionError("failure swallowed");
            } catch (GdxRuntimeException expected) {
                check(expected.getCause() instanceof IllegalStateException, "original error preserved");
            }
            worker.publishFrame(frame(14));
            check(gl.queue.isEmpty(), "failed upload must halt publishing");
        } finally {
            gl.beforeSubImage = null;
            player.dispose();
            worker.closePixmaps();
        }
    }

    public static final class MockGL implements AutoCloseable {
        private final GL20 previous = Gdx.gl, previous20 = Gdx.gl20;
        private final Application app = Gdx.app;
        private final Graphics graphics = Gdx.graphics;
        private final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        private volatile IntConsumer beforeSubImage;
        public final AtomicInteger created = new AtomicInteger(), deleted = new AtomicInteger();
        public int width, height, x;
        public byte[] pixels;

        public MockGL() {
            GdxNativesLoader.load();
            Gdx.graphics = (Graphics) Proxy.newProxyInstance(Graphics.class.getClassLoader(), new Class<?>[]{Graphics.class},
                    (proxy, method, args) -> method.getName().equals("supportsExtension") ? Boolean.FALSE : null);
            Gdx.app = (Application) Proxy.newProxyInstance(Application.class.getClassLoader(), new Class<?>[]{Application.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("postRunnable")) queue.add((Runnable) args[0]);
                        if (method.getName().equals("getType")) return Application.ApplicationType.Desktop;
                        return null;
                    });
            Gdx.gl = Gdx.gl20 = (GL20) Proxy.newProxyInstance(GL20.class.getClassLoader(), new Class<?>[]{GL20.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "glGenTexture": return created.incrementAndGet();
                            case "glDeleteTexture": deleted.incrementAndGet(); break;
                            case "glTexImage2D":
                            case "glTexSubImage2D":
                                boolean sub = method.getName().equals("glTexSubImage2D");
                                x = sub ? (int) args[2] : 0;
                                width = (int) args[sub ? 4 : 3];
                                height = (int) args[sub ? 5 : 4];
                                if (sub && beforeSubImage != null) beforeSubImage.accept(x);
                                ByteBuffer src = ((ByteBuffer) args[8]).duplicate();
                                pixels = new byte[src.remaining()];
                                src.get(pixels);
                                break;
                        }
                        return null;
                    });
        }
        void drainOne() { queue.remove().run(); }
        @Override public void close() { Gdx.gl = previous; Gdx.gl20 = previous20; Gdx.app = app; Gdx.graphics = graphics; }
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
