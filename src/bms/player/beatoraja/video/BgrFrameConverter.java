package bms.player.beatoraja.video;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import org.bytedeco.javacpp.DoublePointer;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.ffmpeg.swscale.SwsContext;
import org.bytedeco.javacv.Frame;
import static org.bytedeco.ffmpeg.global.avutil.*;
import static org.bytedeco.ffmpeg.global.swscale.*;

/** Worker-owned, aligned BGR24/BGRA conversion. Input AVFrames are borrowed until the next grab. */
final class BgrFrameConverter implements AutoCloseable {
    static final int BYTES_PER_PIXEL = 4;
    private final int channels;
    private final int pixelFormat;
    private int sourceFormat = AV_PIX_FMT_NONE;
    private boolean discardAlpha;
    private AVFrame destination;
    private SwsContext context;
    private final Frame result = new Frame();
    private boolean closed;

    BgrFrameConverter() {
        this(3);
    }

    BgrFrameConverter(int channels) {
        if (channels != 3 && channels != 4) throw new IllegalArgumentException("Expected BGR or BGRA");
        this.channels = channels;
        pixelFormat = channels == 4 ? AV_PIX_FMT_BGRA : AV_PIX_FMT_BGR24;
    }

    Frame convert(Frame source) {
        if (closed) throw new IllegalStateException("Converter closed");
        if (source == null || !(source.opaque instanceof AVFrame raw) || raw.isNull())
            throw new IllegalArgumentException("Decoded AVFrame required");
        int width = raw.width(), height = raw.height(), format = raw.format();
        if (width <= 0 || height <= 0 || format < 0 || (long)width * height > Integer.MAX_VALUE / channels)
            throw new IllegalArgumentException("Invalid/oversized decoded image");
        if (destination == null || destination.width() != width || destination.height() != height) {
            freeImage();
            destination = av_frame_alloc();
            if (destination == null || destination.isNull()) throw new IllegalStateException("Cannot allocate output AVFrame");
            destination.width(width).height(height).format(pixelFormat);
            if (av_frame_get_buffer(destination, 32) < 0) throw new IllegalStateException("Cannot allocate aligned output image");
            long capacity = (long)destination.linesize(0) * height;
            if (capacity <= 0 || capacity > Integer.MAX_VALUE) throw new IllegalArgumentException("Oversized output stride");
            result.image = new Buffer[] {destination.data(0).capacity(capacity).asByteBuffer()};
            result.imageWidth = width; result.imageHeight = height; result.imageDepth = Frame.DEPTH_UBYTE;
            result.imageChannels = channels; result.imageStride = destination.linesize(0); result.opaque = destination;
        }
        context = sws_getCachedContext(context, width, height, format, width, height, pixelFormat,
                SWS_BILINEAR, null, null, (DoublePointer)null);
        if (context == null || context.isNull()) throw new IllegalStateException("Cannot create color conversion context");
        if (sws_scale(context, raw.data(), raw.linesize(), 0, height, destination.data(), destination.linesize()) != height)
            throw new IllegalStateException("Incomplete converted image");
        // Some consumers (notably the miss layer) sample the texture without the
        // video shader. Preserve the implicit opaque alpha of the old RGB texture.
        if (channels == 4 && format != sourceFormat) {
            var descriptor = av_pix_fmt_desc_get(format);
            discardAlpha = format == AV_PIX_FMT_PAL8 || (descriptor != null && (descriptor.flags() & AV_PIX_FMT_FLAG_ALPHA) != 0);
            sourceFormat = format;
        }
        if (discardAlpha) {
            ByteBuffer pixels = (ByteBuffer) result.image[0];
            for (int y = 0; y < height; y++) {
                int row = y * result.imageStride;
                for (int p = row + 3; p < row + 4 * width; p += 4) pixels.put(p, (byte) 255);
            }
        }
        result.timestamp = source.timestamp; result.keyFrame = source.keyFrame;
        return result;
    }

    private void freeImage() {
        result.image = null; result.opaque = null;
        if (destination != null) { av_frame_free(destination); destination = null; }
    }
    @Override public void close() {
        if (closed) return; closed = true;
        try { if (context != null) { sws_freeContext(context); context = null; } }
        finally { freeImage(); }
    }
}
