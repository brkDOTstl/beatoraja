package bms.player.beatoraja.video;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.glutils.GLOnlyTextureData;
import com.badlogic.gdx.utils.BufferUtils;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.javacv.Frame;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL21;
import bms.player.beatoraja.ShaderManager;
import bms.player.beatoraja.skin.Skin.SkinObjectRenderer;
import static org.bytedeco.ffmpeg.global.avutil.*;

/**
 * Real GL: a second thread keeps writing frames while the render thread uploads, changes sizes and disposes at arbitrary
 * moments. Every uploaded frame must be complete, never older than the previous one, and leave no GL state behind.
 */
public final class Lwjgl3MovieUploadBuffersTest {

    public static void main(String[] args) {
        var config = new Lwjgl3ApplicationConfiguration();
        config.setInitialVisible(false); config.setWindowedMode(320, 240); config.disableAudio(true); config.useVsync(false);
        var failure = new Throwable[1];
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override public void create() {
                try { run(); } catch (Throwable e) { failure[0] = e; } finally { Gdx.app.exit(); }
            }
        }, config);
        if (failure[0] != null) throw new AssertionError("Movie upload buffers", failure[0]);
        System.out.println("Lwjgl3MovieUploadBuffersTest passed (concurrent write/upload, order, resize, disposal while writing, GL state)");
    }

    private static void run() throws Exception {
        int framebuffer = Gdx.gl.glGenFramebuffer();
        var random = new Random(5);
        int uploads = 0, refused = 0;
        for (int round = 0; round < 60; round++) {
            var buffers = new MovieUploadBuffers();
            int[][] sizes = {{66 + random.nextInt(40), 48}, {640, 360}, {1280, 720}};
            for (int s = 0; s < 1 + round % 3; s++) {
                int width = sizes[(round + s) % 3][0], height = sizes[(round + s) % 3][1];
                check(buffers.prepare(width, height) && buffers.prepare(width, height), "Buffers are available and reused");
                var texture = new Texture(width, height, Pixmap.Format.RGBA8888);
                var stop = new AtomicBoolean(); var written = new AtomicInteger(); var error = new Throwable[1];
                boolean padded = round % 2 == 0;
                Thread writer = new Thread(() -> {
                    try {
                        var frame = frame(width, height, padded);
                        for (int value = 1; !stop.get() && value < 250; ) {
                            fill(frame, value);
                            if (buffers.write(frame)) written.set(value++);
                            else Thread.onSpinWait();
                        }
                    } catch (Throwable e) { error[0] = e; }
                });
                writer.start();
                int last = 0;
                long until = System.nanoTime() + 5_000_000L + random.nextInt(20_000_000);
                while (System.nanoTime() < until || last == 0) {
                    check(error[0] == null, "Writer: " + error[0]);
                    if (!buffers.upload(texture)) { refused++; continue; }
                    int value = uniformValue(framebuffer, texture, width, height);
                    check(value >= last && value > 0, "Frames never go back: " + last + " -> " + value);
                    last = value; uploads++;
                }
                // The writer is still running here: resizing or disposing must wait for the copy, then refuse later frames.
                if (s == round % 3) buffers.dispose(); else check(buffers.prepare(width + 2, height), "Resize while writing");
                stop.set(true); writer.join(5000);
                check(!writer.isAlive() && error[0] == null, "Writer ends normally: " + error[0]);
                check(!buffers.write(frame(width, height, false)), "Frames of the old size are refused");
                check(!buffers.upload(texture), "Nothing is left to upload");
                texture.dispose();
            }
            buffers.dispose();
            check(!buffers.prepare(64, 64), "Disposed buffers stay unusable");
        }
        // A leftover pixel buffer binding would make this ordinary upload read from the buffer instead of the Pixmap.
        var pixmap = new Pixmap(8, 8, Pixmap.Format.RGBA8888); pixmap.setColor(0x336699ff); pixmap.fill();
        var plain = new Texture(pixmap); pixmap.dispose();
        check(pixel(framebuffer, plain, 4, 4) == 0x336699ff, "Ordinary textures upload normally afterwards");
        plain.dispose();
        runYuvBuffersAndShaderChecks(framebuffer);
        Gdx.gl.glDeleteFramebuffer(framebuffer);
        check(Gdx.gl.glGetError() == GL20.GL_NO_ERROR, "No GL errors");
        check(uploads > 200, "Enough uploads to be meaningful: " + uploads);
        System.out.println("uploads=" + uploads + ", polls without a new frame=" + refused);
    }

    private static void runYuvBuffersAndShaderChecks(int framebuffer) throws Exception {
        check(YuvUploadBuffers.isRgTextureSupported(), "GL_R8 / ARB_texture_rg supported on real desktop GL");
        int yuvUploads = 0;
        var random = new Random(17);
        int[][] sizes = { { 66, 48 }, { 640, 360 } };
        for (int round = 0; round < 16; round++) {
            final int width = sizes[round % sizes.length][0];
            final int height = sizes[round % sizes.length][1];
            final boolean useBt709 = round % 2 != 0;
            var yuv = new YuvUploadBuffers();
            check(yuv.prepare(width, height) && yuv.prepare(width, height), "YUV PBOs prepared and reused");
            Texture yTex = createR8(width, height);
            Texture uTex = createR8(width / 2, height / 2);
            Texture vTex = createR8(width / 2, height / 2);
            var stop = new AtomicBoolean();
            var error = new Throwable[1];
            Thread writer = new Thread(() -> {
                AVFrame av = av_frame_alloc();
                try {
                    av.width(width).height(height).format(AV_PIX_FMT_YUV420P);
                    av.colorspace(useBt709 ? AVCOL_SPC_BT709 : AVCOL_SPC_BT470BG);
                    av.color_range(AVCOL_RANGE_MPEG);
                    check(av_frame_get_buffer(av, 32) >= 0, "Allocate YUV420P AVFrame");
                    for (int val = 16; !stop.get() && val < 220; ) {
                        fillYuvFrame(av, val, 128, 128);
                        if (yuv.write(av)) val++;
                        else Thread.onSpinWait();
                    }
                } catch (Throwable e) {
                    error[0] = e;
                } finally {
                    av_frame_free(av);
                }
            });
            writer.start();
            int last = 0;
            boolean[] meta = new boolean[2];
            long until = System.nanoTime() + 8_000_000L + random.nextInt(10_000_000);
            while (System.nanoTime() < until || last == 0) {
                check(error[0] == null, "YUV writer: " + error[0]);
                if (!yuv.upload(yTex, uTex, vTex, meta)) continue;
                int yVal = redChannel(framebuffer, yTex, width - 1, height - 1);
                int yCorner = redChannel(framebuffer, yTex, 0, 0);
                check(yVal == yCorner && yVal >= last && yVal >= 16,
                        "YUV PBO frame coherent & monotonic (no odd-width stride bleed): " + yCorner + "/" + yVal + " prev=" + last);
                check(meta[0] == (round % 2 != 0) && !meta[1], "Color space metadata preserved");
                last = yVal;
                yuvUploads++;
            }
            if (round % 2 == 0) yuv.dispose(); else check(yuv.prepare(width + 2, height), "YUV resize while writing");
            stop.set(true);
            writer.join(5000);
            check(!writer.isAlive() && error[0] == null, "YUV writer exited cleanly: " + error[0]);
            yuv.dispose();
            yTex.dispose(); uTex.dispose(); vTex.dispose();
        }
        check(yuvUploads > 40, "Meaningful YUV PBO uploads: " + yuvUploads);
        check(GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT) == 4, "GL_UNPACK_ALIGNMENT restored to 4");
        check(GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) == 0, "PBO binding restored to 0");

        // Verify BT.601 limited, BT.709 limited, and JPEG full-range shader color accuracy on real GL
        var batch = new SpriteBatch();
        var cam = new OrthographicCamera(); cam.setToOrtho(false, 64, 64);
        batch.setProjectionMatrix(cam.combined);
        var renderer = new SkinObjectRenderer(batch, cam);
        Texture target = new Texture(64, 64, Pixmap.Format.RGBA8888);
        Texture yTex = createR8(16, 16);
        Texture uTex = createR8(8, 8);
        Texture vTex = createR8(8, 8);
        AVFrame av = av_frame_alloc();
        try {
            av.width(16).height(16).format(AV_PIX_FMT_YUV420P);
            check(av_frame_get_buffer(av, 32) >= 0, "Allocate shader probe AVFrame");
            var staging = org.lwjgl.system.MemoryUtil.memAlloc(YuvUploadBuffers.totalByteSize(16, 16));
            try {
                // 1) BT.601 limited red: Y=81, U=90, V=240 -> RGB ~= (255, 0, 0)
                fillYuvFrame(av, 81, 90, 240);
                YuvUploadBuffers.copyYuvPlanes(av, staging, 16, 16);
                YuvUploadBuffers.uploadDirect(staging, 16, 16, yTex, uTex, vTex);
                int redPx = renderYuvToPixel(framebuffer, target, batch, renderer, yTex, uTex, vTex, false, false);
                check(((redPx >>> 24) & 255) > 240 && ((redPx >>> 16) & 255) < 15 && ((redPx >>> 8) & 255) < 15,
                        "BT.601 limited red accuracy: 0x" + Integer.toHexString(redPx));

                // 2) BT.709 limited green: Y=173, U=42, V=26 -> RGB ~= (0, 255, 0)
                fillYuvFrame(av, 173, 42, 26);
                YuvUploadBuffers.copyYuvPlanes(av, staging, 16, 16);
                YuvUploadBuffers.uploadDirect(staging, 16, 16, yTex, uTex, vTex);
                int greenPx = renderYuvToPixel(framebuffer, target, batch, renderer, yTex, uTex, vTex, true, false);
                check(((greenPx >>> 24) & 255) < 15 && ((greenPx >>> 16) & 255) > 240 && ((greenPx >>> 8) & 255) < 15,
                        "BT.709 limited green accuracy: 0x" + Integer.toHexString(greenPx));

                // 3) Full-range JPEG white: Y=255, U=128, V=128 -> RGB ~= (255, 255, 255) (LibGDX packs vertex alpha as 254/255)
                fillYuvFrame(av, 255, 128, 128);
                YuvUploadBuffers.copyYuvPlanes(av, staging, 16, 16);
                YuvUploadBuffers.uploadDirect(staging, 16, 16, yTex, uTex, vTex);
                int whitePx = renderYuvToPixel(framebuffer, target, batch, renderer, yTex, uTex, vTex, false, true);
                check(((whitePx >>> 24) & 255) >= 252 && ((whitePx >>> 16) & 255) >= 252 && ((whitePx >>> 8) & 255) >= 252,
                        "JPEG full-range white accuracy: 0x" + Integer.toHexString(whitePx));
                check(GL11.glGetInteger(GL20.GL_ACTIVE_TEXTURE) == GL20.GL_TEXTURE0, "Active texture unit restored to GL_TEXTURE0");
            } finally {
                org.lwjgl.system.MemoryUtil.memFree(staging);
            }
        } finally {
            av_frame_free(av);
            yTex.dispose(); uTex.dispose(); vTex.dispose(); target.dispose();
            batch.dispose();
            ShaderManager.dispose();
        }
        System.out.println("yuvUploads=" + yuvUploads + ", yuvShaderColorAccuracy=OK");
    }

    private static int renderYuvToPixel(int framebuffer, Texture target, SpriteBatch batch, SkinObjectRenderer renderer,
            Texture yTex, Texture uTex, Texture vTex, boolean bt709, boolean fullRange) {
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, framebuffer);
        Gdx.gl.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL20.GL_COLOR_ATTACHMENT0, GL20.GL_TEXTURE_2D, target.getTextureObjectHandle(), 0);
        Gdx.gl.glViewport(0, 0, 64, 64);
        Gdx.gl.glClearColor(0, 0, 0, 1);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        batch.begin();
        renderer.setColor(Color.WHITE);
        renderer.setBlend(0);
        renderer.drawYuv(new TextureRegion(yTex), uTex, vTex, bt709, fullRange, 0, 0, 64, 64);
        batch.end();
        var p = BufferUtils.newByteBuffer(4);
        Gdx.gl.glReadPixels(32, 32, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, p);
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, 0);
        return p.order(ByteOrder.BIG_ENDIAN).getInt(0);
    }

    private static Texture createR8(int w, int h) {
        Texture t = new Texture(new GLOnlyTextureData(w, h, 0, GL30.GL_R8, GL30.GL_RED, GL20.GL_UNSIGNED_BYTE));
        t.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        t.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
        return t;
    }

    private static void fillYuvFrame(AVFrame av, int yVal, int uVal, int vVal) {
        int w = av.width(), h = av.height(), uvW = w / 2, uvH = h / 2;
        fillPlane(av.data(0).capacity((long) av.linesize(0) * h).asByteBuffer(), av.linesize(0), w, h, (byte) yVal);
        fillPlane(av.data(1).capacity((long) av.linesize(1) * uvH).asByteBuffer(), av.linesize(1), uvW, uvH, (byte) uVal);
        fillPlane(av.data(2).capacity((long) av.linesize(2) * uvH).asByteBuffer(), av.linesize(2), uvW, uvH, (byte) vVal);
    }

    private static void fillPlane(ByteBuffer buf, int stride, int rowBytes, int rows, byte value) {
        for (int y = 0; y < rows; y++) {
            int row = y * stride;
            for (int x = 0; x < stride; x++) {
                buf.put(row + x, x < rowBytes ? value : (byte) 0xFF);
            }
        }
    }

    private static int redChannel(int framebuffer, Texture texture, int x, int y) {
        int px = pixel(framebuffer, texture, x, y);
        return (px >>> 24) & 255;
    }

    private static Frame frame(int width, int height, boolean padded) {
        var frame = new Frame();
        frame.imageWidth = width; frame.imageHeight = height; frame.imageChannels = 4; frame.imageDepth = Frame.DEPTH_UBYTE;
        frame.imageStride = width * 4 + (padded ? 24 : 0);
        frame.image = new Buffer[] {ByteBuffer.allocateDirect(frame.imageStride * height).order(ByteOrder.nativeOrder())};
        return frame;
    }

    /** Every pixel holds the same value; the padding holds another one that must never reach the texture. */
    private static void fill(Frame frame, int value) {
        var bytes = (ByteBuffer) frame.image[0];
        int pixel = value * 0x01010101, row = frame.imageWidth * 4;
        for (int y = 0; y < frame.imageHeight; y++) {
            for (int x = 0; x < frame.imageStride; x += 4) bytes.putInt(y * frame.imageStride + x, x < row ? pixel : -1);
        }
    }

    private static int uniformValue(int framebuffer, Texture texture, int width, int height) {
        int first = pixel(framebuffer, texture, 0, 0);
        for (int[] p : new int[][] {{width - 1, 0}, {width / 2, height / 2}, {0, height - 1}, {width - 1, height - 1}, {width - 1, height / 3}}) {
            int other = pixel(framebuffer, texture, p[0], p[1]);
            check(other == first, "Mixed frames: " + Integer.toHexString(first) + " and " + Integer.toHexString(other));
        }
        check(first == (first & 255) * 0x01010101, "Whole pixels: " + Integer.toHexString(first));
        return first & 255;
    }

    private static int pixel(int framebuffer, Texture texture, int x, int y) {
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, framebuffer);
        Gdx.gl.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL20.GL_COLOR_ATTACHMENT0, GL20.GL_TEXTURE_2D, texture.getTextureObjectHandle(), 0);
        var p = BufferUtils.newByteBuffer(4);
        Gdx.gl.glReadPixels(x, y, 1, 1, GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE, p);
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, 0);
        return p.order(ByteOrder.BIG_ENDIAN).getInt(0);
    }

    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
