package bms.player.beatoraja.video;

import static org.bytedeco.ffmpeg.global.avutil.*;

import java.nio.ByteBuffer;
import java.util.logging.Logger;

import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.system.MemoryUtil;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Texture;

/**
 * Double-buffered mapped Pixel Buffer Objects for 3-plane YUV420P video frames.
 * <p>
 * Eliminates CPU {@code sws_scale} BGRA conversion and reduces per-frame upload memory and bandwidth
 * by 62.5% ({@code width * height * 3 / 2} bytes vs {@code width * height * 4}).
 * All GL calls and {@link #dispose()} belong strictly to the render thread; {@link #write(AVFrame)}
 * belongs strictly to the movie decode thread.
 */
final class YuvUploadBuffers {

	private static final int COUNT = 2;
	private static final int TARGET = GL21.GL_PIXEL_UNPACK_BUFFER;

	private enum State {
		FREE,
		WRITING,
		READY,
		UNAVAILABLE,
	}

	private static final class Slot {
		int id;
		ByteBuffer memory;
		State state = State.UNAVAILABLE;
		boolean bt709;
		boolean fullRange;
	}

	private Slot[] slots = {};
	private int width, height;
	private int ySize, uvWidth, uvHeight, uvSize, totalBytes;
	private boolean unsupported = !Boolean.parseBoolean(System.getProperty(MovieUploadBuffers.PROPERTY, "true"));
	private boolean disposed;

	static boolean isYuv420pCandidate(AVFrame raw) {
		if (raw == null || raw.isNull()) {
			return false;
		}
		int fmt = raw.format();
		if (fmt != AV_PIX_FMT_YUV420P && fmt != AV_PIX_FMT_YUVJ420P) {
			return false;
		}
		int w = raw.width();
		int h = raw.height();
		if (w < 2 || h < 2 || (w & 1) != 0 || (h & 1) != 0) {
			return false;
		}
		long bytes = (long) w * h + 2L * (w / 2) * (h / 2);
		if (bytes <= 0L || bytes > Integer.MAX_VALUE) {
			return false;
		}
		int uvW = w / 2;
		return raw.linesize(0) >= w && raw.linesize(1) >= uvW && raw.linesize(2) >= uvW
				&& raw.data(0) != null && !raw.data(0).isNull()
				&& raw.data(1) != null && !raw.data(1).isNull()
				&& raw.data(2) != null && !raw.data(2).isNull();
	}

	static int totalByteSize(int width, int height) {
		int uvW = width / 2;
		int uvH = height / 2;
		return width * height + 2 * uvW * uvH;
	}

	static boolean isBt709(AVFrame raw) {
		return raw.colorspace() == AVCOL_SPC_BT709;
	}

	static boolean isFullRange(AVFrame raw) {
		return raw.format() == AV_PIX_FMT_YUVJ420P || raw.color_range() == AVCOL_RANGE_JPEG;
	}

	static boolean isRgTextureSupported() {
		try {
			final var caps = GL.getCapabilities();
			return caps.OpenGL30 || caps.GL_ARB_texture_rg;
		} catch (IllegalStateException | LinkageError e) {
			return false;
		}
	}

	private static boolean isPboSupported() {
		try {
			final var caps = GL.getCapabilities();
			return (caps.OpenGL21 || caps.GL_ARB_pixel_buffer_object) && (caps.OpenGL30 || caps.GL_ARB_texture_rg);
		} catch (IllegalStateException | LinkageError e) {
			return false;
		}
	}

	/** Packs Y, U, V planes from an {@code AVFrame} without row padding into {@code dest}. */
	static void copyYuvPlanes(AVFrame raw, ByteBuffer dest, int width, int height) {
		final int uvW = width / 2;
		final int uvH = height / 2;
		final int yBytes = width * height;
		final int uvBytes = uvW * uvH;
		copyPlane(raw.data(0).capacity((long) raw.linesize(0) * height).asByteBuffer(),
				raw.linesize(0), width, height, dest, 0);
		copyPlane(raw.data(1).capacity((long) raw.linesize(1) * uvH).asByteBuffer(),
				raw.linesize(1), uvW, uvH, dest, yBytes);
		copyPlane(raw.data(2).capacity((long) raw.linesize(2) * uvH).asByteBuffer(),
				raw.linesize(2), uvW, uvH, dest, yBytes + uvBytes);
	}

	private static void copyPlane(ByteBuffer src, int stride, int rowBytes, int rows, ByteBuffer dest, int destOffset) {
		if (stride == rowBytes) {
			dest.put(destOffset, src, 0, rowBytes * rows);
		} else {
			for (int y = 0; y < rows; y++) {
				dest.put(destOffset + y * rowBytes, src, y * stride, rowBytes);
			}
		}
	}

	/** Uploads packed YUV420P planes from a direct staging buffer when PBOs are not yet prepared or disabled. */
	static void uploadDirect(ByteBuffer staging, int width, int height, Texture yTex, Texture uTex, Texture vTex) {
		final int uvW = width / 2;
		final int uvH = height / 2;
		final int yBytes = width * height;
		final int uvBytes = uvW * uvH;
		final long baseAddr = MemoryUtil.memAddress(staging);
		Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 1);
		try {
			yTex.bind();
			GL11.nglTexSubImage2D(yTex.glTarget, 0, 0, 0, width, height, GL30.GL_RED, GL20.GL_UNSIGNED_BYTE, baseAddr);
			uTex.bind();
			GL11.nglTexSubImage2D(uTex.glTarget, 0, 0, 0, uvW, uvH, GL30.GL_RED, GL20.GL_UNSIGNED_BYTE, baseAddr + yBytes);
			vTex.bind();
			GL11.nglTexSubImage2D(vTex.glTarget, 0, 0, 0, uvW, uvH, GL30.GL_RED, GL20.GL_UNSIGNED_BYTE, baseAddr + yBytes + uvBytes);
		} finally {
			Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 4);
		}
	}

	boolean write(AVFrame raw) {
		final int frameW = raw.width();
		final int frameH = raw.height();
		final Slot slot;
		synchronized (this) {
			slot = frameW == width && frameH == height ? find(State.FREE) : null;
			if (slot == null) {
				return false;
			}
			slot.state = State.WRITING;
		}
		boolean written = false;
		try {
			copyYuvPlanes(raw, slot.memory, frameW, frameH);
			slot.bt709 = isBt709(raw);
			slot.fullRange = isFullRange(raw);
			written = true;
		} finally {
			synchronized (this) {
				if (written) {
					discardReady();
				}
				slot.state = written ? State.READY : State.FREE;
				notifyAll();
			}
		}
		return true;
	}

	synchronized void discardReady() {
		final Slot ready = find(State.READY);
		if (ready != null) {
			ready.state = State.FREE;
		}
	}

	private Slot find(State state) {
		for (Slot slot : slots) {
			if (slot.state == state) {
				return slot;
			}
		}
		return null;
	}

	boolean prepare(int width, int height) {
		synchronized (this) {
			if (disposed || unsupported) {
				return false;
			}
			if (slots.length > 0 && this.width == width && this.height == height) {
				return true;
			}
		}
		release();
		final int newUvW = width / 2;
		final int newUvH = height / 2;
		final int newYSize = width * height;
		final int newUvSize = newUvW * newUvH;
		final int newTotalBytes = newYSize + 2 * newUvSize;
		final Slot[] created = new Slot[COUNT];
		boolean ready = false;
		boolean attemptedGl = false;
		try {
			if (!isPboSupported()) {
				return false;
			}
			attemptedGl = true;
			ready = true;
			for (int i = 0; i < COUNT; i++) {
				created[i] = new Slot();
				created[i].id = Gdx.gl.glGenBuffer();
				map(created[i], newTotalBytes);
				ready &= created[i].memory != null;
			}
			return ready;
		} catch (RuntimeException | LinkageError e) {
			ready = false;
			Logger.getGlobal().warning("YUV movie upload buffers are unavailable: " + e);
			return false;
		} finally {
			synchronized (this) {
				if (ready) {
					for (Slot slot : created) {
						slot.state = State.FREE;
					}
					slots = created;
					this.width = width;
					this.height = height;
					this.ySize = newYSize;
					this.uvWidth = newUvW;
					this.uvHeight = newUvH;
					this.uvSize = newUvSize;
					this.totalBytes = newTotalBytes;
				} else {
					unsupported = true;
				}
			}
			if (!ready && attemptedGl) {
				for (Slot slot : created) {
					if (slot != null && slot.id != 0) {
						Gdx.gl.glDeleteBuffer(slot.id);
					}
				}
				for (int i = 0; i < COUNT && Gdx.gl.glGetError() != GL20.GL_NO_ERROR; i++);
			}
		}
	}

	private static void map(Slot slot, int size) {
		Gdx.gl.glBindBuffer(TARGET, slot.id);
		try {
			Gdx.gl.glBufferData(TARGET, size, null, GL20.GL_STREAM_DRAW);
			slot.memory = GL15.glMapBuffer(TARGET, GL15.GL_WRITE_ONLY, size, slot.memory);
		} finally {
			Gdx.gl.glBindBuffer(TARGET, 0);
		}
	}

	boolean upload(Texture yTex, Texture uTex, Texture vTex, boolean[] colorMetaOut) {
		final Slot slot;
		final int uploadW, uploadH, uploadUvW, uploadUvH, uploadYSize, uploadUvSize, uploadTotalBytes;
		final boolean bt709, fullRange;
		synchronized (this) {
			slot = yTex.getWidth() == width && yTex.getHeight() == height ? find(State.READY) : null;
			if (slot == null) {
				return false;
			}
			slot.state = State.UNAVAILABLE;
			uploadW = width;
			uploadH = height;
			uploadUvW = uvWidth;
			uploadUvH = uvHeight;
			uploadYSize = ySize;
			uploadUvSize = uvSize;
			uploadTotalBytes = totalBytes;
			bt709 = slot.bt709;
			fullRange = slot.fullRange;
		}
		final boolean intact;
		Gdx.gl.glBindBuffer(TARGET, slot.id);
		try {
			intact = GL15.glUnmapBuffer(TARGET);
			if (intact) {
				Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 1);
				try {
					yTex.bind();
					GL11.glTexSubImage2D(yTex.glTarget, 0, 0, 0, uploadW, uploadH, GL30.GL_RED, GL20.GL_UNSIGNED_BYTE, 0L);
					uTex.bind();
					GL11.glTexSubImage2D(uTex.glTarget, 0, 0, 0, uploadUvW, uploadUvH, GL30.GL_RED, GL20.GL_UNSIGNED_BYTE, uploadYSize);
					vTex.bind();
					GL11.glTexSubImage2D(vTex.glTarget, 0, 0, 0, uploadUvW, uploadUvH, GL30.GL_RED, GL20.GL_UNSIGNED_BYTE, uploadYSize + uploadUvSize);
				} finally {
					Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 4);
				}
			}
		} finally {
			Gdx.gl.glBindBuffer(TARGET, 0);
		}
		map(slot, uploadTotalBytes);
		synchronized (this) {
			if (slot.memory != null) {
				slot.state = State.FREE;
			}
		}
		if (intact && colorMetaOut != null && colorMetaOut.length >= 2) {
			colorMetaOut[0] = bt709;
			colorMetaOut[1] = fullRange;
		}
		return intact;
	}

	void dispose() {
		synchronized (this) {
			disposed = true;
		}
		release();
	}

	void reset() {
		release();
	}

	private void release() {
		final Slot[] released;
		boolean interrupted = false;
		synchronized (this) {
			while (find(State.WRITING) != null) {
				try {
					wait();
				} catch (InterruptedException e) {
					interrupted = true;
				}
			}
			released = slots;
			slots = new Slot[0];
			width = height = ySize = uvWidth = uvHeight = uvSize = totalBytes = 0;
		}
		for (Slot slot : released) {
			Gdx.gl.glDeleteBuffer(slot.id);
		}
		if (interrupted) {
			Thread.currentThread().interrupt();
		}
	}
}
