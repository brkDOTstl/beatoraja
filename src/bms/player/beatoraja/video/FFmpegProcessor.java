package bms.player.beatoraja.video;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.FrameGrabber.ImageMode;
import org.bytedeco.javacv.FrameGrabber.Exception;
import org.lwjgl.system.MemoryUtil;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.GLOnlyTextureData;
import com.badlogic.gdx.utils.GdxRuntimeException;

import bms.player.beatoraja.ShaderManager;
import bms.player.beatoraja.song.SeekableSongResource;
import bms.player.beatoraja.song.SongResource;
import bms.player.beatoraja.song.SongResources;

/**
 * ffmpegを使用した動画表示用クラス
 *
 * @author exch
 */
public class FFmpegProcessor implements VideoProcessor {
	public static final String YUV_SHADER_PROPERTY = "beatoraja.video.yuvShader";

	/** Explicit per-frame upload route counts for benchmark/review verification. */
	public record UploadRouteStats(long yuvPboUploads, long yuvDirectUploads, long bgraPboUploads, long pixmapUploads) {
		public long totalUploads() {
			return yuvPboUploads + yuvDirectUploads + bgraPboUploads + pixmapUploads;
		}
	}

	public static boolean isYuvShaderEnabled() {
		return Boolean.parseBoolean(System.getProperty(YUV_SHADER_PROPERTY, "true"));
	}

	/** Hard upper bound for in-memory buffering of compressed/non-seekable archived videos. */
	static final long MAX_BUFFERED_ARCHIVE_MOVIE_BYTES = 256L * 1024 * 1024;
	private static volatile long maxBufferedArchiveMovieBytes = MAX_BUFFERED_ARCHIVE_MOVIE_BYTES;

	static void setMaxBufferedArchiveMovieBytesForTest(long limit) {
		maxBufferedArchiveMovieBytes = limit > 0 ? limit : MAX_BUFFERED_ARCHIVE_MOVIE_BYTES;
	}

	static void resetMaxBufferedArchiveMovieBytesForTest() {
		maxBufferedArchiveMovieBytes = MAX_BUFFERED_ARCHIVE_MOVIE_BYTES;
	}

	/** JavaCV 1.5.14 exposes the borrowed AVFrame through processed RAW frames without owning their planes. */
	static Frame grabDecodedFrame(FFmpegFrameGrabber grabber) throws Exception {
		return grabber.grabImage();
	}
	private enum ProcessorStatus {
		TEXTURE_INACTIVE,
		TEXTURE_ACTIVE,
		DISPOSED,
	}

	/**
	 * 現在表示中のフレームのTexture (YUV420P 経路では Y 平面テクスチャ)
	 */
	private volatile Texture showingtex;
	private volatile Texture showingUTex;
	private volatile Texture showingVTex;
	private volatile YuvFrame showingYuvFrame;
	/**
	 * 動画のフレーム表示率(1/n)
	 */
	private int fpsd = 1;
	/** Only multi-plane YUV consumers (such as BGAProcessor) opt into 3-plane YUV420P output. */
	private final boolean allowYuvOutput;
	/**
	 * 動画再生用スレッド
	 */
	private volatile MovieSeekThread movieseek;
	private final Object pixmapLock = new Object();
	/** 使える環境では、最初のフレーム以降を Pixmap の代わりにここへ書く。 / Where available, frames after the first are written here instead of the Pixmap. */
	private final MovieUploadBuffers uploadBuffers = new MovieUploadBuffers();
	private final YuvUploadBuffers yuvUploadBuffers = new YuvUploadBuffers();
	private volatile boolean yuvGlUnsupported;
	private volatile long yuvPboUploads;
	private volatile long yuvDirectUploads;
	private volatile long bgraPboUploads;
	private volatile long pixmapUploads;

	private volatile long time;
	/**
	 * dispose()を呼び出した後にprocessorDisposedはtrueになる
	 */
	private volatile ProcessorStatus processorStatus = ProcessorStatus.TEXTURE_INACTIVE;

	public FFmpegProcessor(int fpsd) {
		this(fpsd, false);
	}

	/**
	 * @param fpsd frame skip divisor
	 * @param allowYuvOutput {@code true} only when the caller renders {@link #getYuvFrame(long)} via the 3-plane YUV shader
	 */
	public FFmpegProcessor(int fpsd, boolean allowYuvOutput) {
		this.fpsd = fpsd;
		this.allowYuvOutput = allowYuvOutput;
	}

	public void create(String filepath) {
		create(SongResources.fromPath(java.nio.file.Path.of(filepath)));
	}

	/** Starts decoding from a resource without extracting its containing archive. */
	public void create(SongResource resource) {
		movieseek = new MovieSeekThread(resource);
		movieseek.start();
	}

	@Override
	public Texture getFrame(long time) {
		this.time = time;
		MovieSeekThread worker = movieseek;
		if (worker != null && time * 1000 >= worker.wakeAtMicros) {
			worker.signalPlaybackUpdate();
		}
		if (processorStatus == ProcessorStatus.TEXTURE_ACTIVE) {
			return showingtex;
		} else {
			return null;
		}
	}

	@Override
	public YuvFrame getYuvFrame(long time) {
		this.time = time;
		MovieSeekThread worker = movieseek;
		if (worker != null && time * 1000 >= worker.wakeAtMicros) {
			worker.signalPlaybackUpdate();
		}
		return processorStatus == ProcessorStatus.TEXTURE_ACTIVE ? showingYuvFrame : null;
	}

	public UploadRouteStats getUploadRouteStats() {
		return new UploadRouteStats(yuvPboUploads, yuvDirectUploads, bgraPboUploads, pixmapUploads);
	}
	
	public void play(long time, boolean loop) {
		MovieSeekThread worker = movieseek;
		if (worker == null || processorStatus == ProcessorStatus.DISPOSED) return;
		this.time = time;
		worker.exec(loop ? Command.LOOP : Command.PLAY);
	}

	public void stop() {
		MovieSeekThread worker = movieseek;
		if (worker != null && processorStatus != ProcessorStatus.DISPOSED) worker.exec(Command.STOP);
	}

	@Override
	public void dispose() {
		MovieSeekThread worker;
		Texture retiredY;
		Texture retiredU;
		Texture retiredV;
		boolean inFlight;
		synchronized (pixmapLock) {
			if (processorStatus == ProcessorStatus.DISPOSED) return;
			processorStatus = ProcessorStatus.DISPOSED;
			worker = movieseek;
			movieseek = null;
			// An in-flight GL upload owns the texture and upload buffers until its finally block.
			inFlight = worker != null && worker.uploadInProgress;
			retiredY = inFlight ? null : showingtex;
			retiredU = inFlight ? null : showingUTex;
			retiredV = inFlight ? null : showingVTex;
			showingtex = null;
			showingUTex = null;
			showingVTex = null;
			showingYuvFrame = null;
		}
		if (worker != null) worker.exec(Command.HALT);
		if (retiredY != null) retiredY.dispose();
		if (retiredU != null) retiredU.dispose();
		if (retiredV != null) retiredV.dispose();
		if (!inFlight) {
			uploadBuffers.dispose();
			yuvUploadBuffers.dispose();
		}
	}

	/** Returns the compressed movie bytes currently retained for stream-backed decoding. */
	public long getRetainedMovieBytes() {
		MovieSeekThread seekThread = movieseek;
		return seekThread != null ? seekThread.getRetainedMovieBytes() : 0;
	}

	/** Returns {@code true} when decoding directly from a STORE-mode pack byte range via FFmpeg {@code subfile}. */
	boolean isUsingDirectSliceForTest() {
		MovieSeekThread seekThread = movieseek;
		return seekThread != null && seekThread.usingDirectSlice;
	}

	/**
	 * 動画再生用スレッド
	 *
	 * @author exch
	 */
	class MovieSeekThread extends Thread {
		/**
		 * FFmpegFrameGrabber::setVideoFrameNumber
		 * 1.4.1以前のJavaCVには存在しない
		 */
		private static final Method setVideoFrameNumber;
		static {
			Method method = null;
			try {
				method = FFmpegFrameGrabber.class.getMethod("setVideoFrameNumber", int.class);
			} catch (NoSuchMethodException | SecurityException ignored) {}
			setVideoFrameNumber = method;
		}

		private static final class YuvStaging {
			final ByteBuffer buffer;
			final int width;
			final int height;
			boolean bt709;
			boolean fullRange;

			YuvStaging(int width, int height) {
				this.width = width;
				this.height = height;
				this.buffer = MemoryUtil.memAlloc(YuvUploadBuffers.totalByteSize(width, height));
			}

			void free() {
				MemoryUtil.memFree(buffer);
			}
		}

		/**
		 * ffmpegアクセサ
		 */
		private FFmpegFrameGrabber grabber;
		private BgrFrameConverter converter;
		/**
		 * コマンドキュー
		 */
		private LinkedBlockingDeque<Command> commands = new LinkedBlockingDeque<>(4);

		private boolean eof = true;
		private volatile boolean haltRequested;
		private volatile boolean finished;
		private volatile Throwable uploadFailure;
		private volatile String phase = "resource-read";
		private volatile Command lastCommand;
		private volatile long uploadCount;
		private volatile long restartCount;
		private volatile long waitMillis;
		private volatile long wakeAtMicros = Long.MAX_VALUE;

		// The decoder writes privately. Only references cross the lock. A busy renderer
		// can hold a third buffer while the decoder overwrites the latest ready frame.
		private Pixmap writePixmap;
		private Pixmap pixmap;
		private Pixmap uploadPixmap;
		private YuvStaging writeYuv;
		private YuvStaging readyYuv;
		private YuvStaging uploadYuv;
		private boolean uploadPending;
		private boolean uploadInProgress;
		private boolean invalidateUpload;
		private boolean buffersClosed;
		/** 最新のフレームが pixmap にある(false なら uploadBuffers)。 / The newest frame is in pixmap, not in uploadBuffers. */
		private boolean pixmapFresh;
		private boolean yuvModePending;
		private boolean yuvStagingFresh;
		private boolean hasPublishedFrame;
		private boolean lastPublishedYuv;
		private final boolean[] yuvColorMeta = new boolean[2];
		private volatile byte[] movieBytes;
		private volatile boolean usingDirectSlice;
		private File movieFile;

		private final SongResource resource;
		
		private long offset;
		private long framecount;

		public MovieSeekThread(SongResource resource) {
			this.resource = resource;
		}

		public void run() {
			String exitReason = "halt";
			boolean cleanupFailed = false;
			try {
				if (haltRequested) return;
				movieFile = resource.localPath().map(Path::toFile).orElse(null);
				if (movieFile == null && !hasDirectSliceCandidate()) {
					movieBytes = readBoundedMovieBytes(resource, maxBufferedArchiveMovieBytes);
				}
				if (haltRequested) return;
				phase = "initialize";
				openGrabber();
				if (haltRequested) return;
				Logger.getGlobal()
						.info("movie decode - fps : " + grabber.getFrameRate() + " format : " + grabber.getFormat()
								+ " size : " + grabber.getImageWidth() + " x " + grabber.getImageHeight()
								+ " length (frame / time) : " + grabber.getLengthInFrames() + " / "
								+ grabber.getLengthInTime() + " memory : " + getRetainedMovieBytes() + " bytes");

				offset = grabber.getTimestamp();
				Frame frame = null;
				boolean loop = false;
				while (!haltRequested) {
					Command command = null;
					final long microtime = time * 1000 + offset;
					if (eof) {
						synchronized (pixmapLock) {
							// STOP/EOF may arrive during a slow draw. Do not reactivate that frame.
							if (uploadInProgress) invalidateUpload = true;
							if (processorStatus != ProcessorStatus.DISPOSED) {
								processorStatus = ProcessorStatus.TEXTURE_INACTIVE;
							}
						}
						waitMillis = -1;
						phase = "command-wait";
						command = commands.takeFirst();
					} else if (microtime >= grabber.getTimestamp()) {
						phase = "decode";
						while (!haltRequested && (microtime >= grabber.getTimestamp() || framecount % fpsd != 0)) {
							frame = grabDecodedFrame(grabber);
							if (frame == null) {
								break;
							}
							framecount++;
							// System.out.println("time : " + grabber.getTimestamp() + " --- " + time);
						}
						if (frame == null) {
							eof = true;
							if (loop) {
								commands.offerLast(Command.LOOP);
							}
						} else {
							AVFrame rawAv = frame.opaque instanceof AVFrame av ? av : null;
							if (allowYuvOutput && isYuvShaderEnabled() && !yuvGlUnsupported && YuvUploadBuffers.isYuv420pCandidate(rawAv)) {
								try {
									phase = "yuv-copy";
									publishYuvFrame(rawAv);
								} catch (Throwable e) {
									throw new GdxRuntimeException("Couldn't stage YUV420P frame", e);
								}
							} else {
								phase = "convert";
								if (converter == null) {
									converter = new BgrFrameConverter(4);
								}
								Frame converted = converter.convert(frame);
								try {
									phase = "pixmap-copy";
									publishFrame(converted);
								} catch (Throwable e) {
									throw new GdxRuntimeException("Couldn't load pixmap from image data", e);
								}
							}
						}
					} else {
						awaitFrameTime(grabber.getTimestamp() - offset);
					}

					if (command == null) {
						command = commands.pollFirst();
					}
					if (!haltRequested && command != null) {
						lastCommand = command;
						switch (command) {
							case PLAY -> {
								loop = false;
								phase = "seek";
								restart();
							}
							case LOOP -> {
								loop = true;
								phase = "seek";
								restart();
							}
							case STOP -> eof = true;
							case HALT -> haltRequested = true;
						}
					}
				}
			} catch (Throwable e) {
				exitReason = e instanceof InterruptedException ? "interrupted" : "failure";
				// The worker is exiting; clear external interruption before native cleanup.
				Thread.interrupted();
				logFailure(phase, e);
			} finally {
				try {
					closePixmaps();
				} catch (Throwable e) {
					cleanupFailed = true;
					logFailure("pixmap-cleanup", e);
				} finally {
					try {
						closeGrabber();
					} catch (Throwable e) {
						cleanupFailed = true;
						logFailure("grabber-cleanup", e);
					} finally {
						try { if (converter != null) converter.close(); }
						catch (Throwable e) { cleanupFailed = true; logFailure("converter-cleanup", e); }
						converter = null;
						movieBytes = null;
						usingDirectSlice = false;
						synchronized (this) {
							finished = true;
							commands.clear();
						}
						if (uploadFailure != null) exitReason = "upload-failure";
						else if (exitReason.equals("halt") && processorStatus == ProcessorStatus.DISPOSED) exitReason = "disposed";
						Logger.getGlobal().info("動画リソースの開放 : " + resource.displayPath()
								+ " reason=" + exitReason + " phase=" + phase + " lastCommand=" + lastCommand
								+ " frameCount=" + framecount + " uploads=" + uploadCount + " restarts=" + restartCount
								+ " routes=[yuvPbo=" + yuvPboUploads + ",yuvDirect=" + yuvDirectUploads
								+ ",bgraPbo=" + bgraPboUploads + ",pixmap=" + pixmapUploads + "]"
								+ " waitMillis=" + waitMillis + " haltRequested=" + haltRequested + " cleanupFailed=" + cleanupFailed);
					}
				}
			}
		}

		private synchronized void awaitFrameTime(long frameTimeMicros) throws InterruptedException {
			phase = "frame-wait";
			waitMillis = (frameTimeMicros - time * 1000) / 1000;
			wakeAtMicros = frameTimeMicros;
			try {
				// Only getFrame or a playback command can advance the externally supplied clock.
				while (!haltRequested && commands.isEmpty() && time * 1000 < frameTimeMicros) {
					wait();
				}
			} finally {
				wakeAtMicros = Long.MAX_VALUE;
			}
		}

		private synchronized void signalPlaybackUpdate() {
			notifyAll();
		}

		void publishYuvFrame(AVFrame raw) {
			final int frameW = raw.width();
			final int frameH = raw.height();
			// Always force staging on route entry/transition so uploadLatestFrame creates fresh Y/U/V textures.
			final boolean routeTransition = !hasPublishedFrame || !lastPublishedYuv;
			final boolean buffered = !routeTransition && yuvUploadBuffers.write(raw);
			hasPublishedFrame = true;
			lastPublishedYuv = true;
			if (buffered) {
				if (writeYuv != null) {
					writeYuv.free();
					writeYuv = null;
				}
			} else {
				if (writeYuv == null) {
					synchronized (pixmapLock) {
						writeYuv = uploadYuv;
						uploadYuv = null;
					}
				}
				if (writeYuv != null && (writeYuv.width != frameW || writeYuv.height != frameH)) {
					writeYuv.free();
					writeYuv = null;
				}
				if (writeYuv == null) {
					writeYuv = new YuvStaging(frameW, frameH);
				}
				YuvUploadBuffers.copyYuvPlanes(raw, writeYuv.buffer, frameW, frameH);
				writeYuv.bt709 = YuvUploadBuffers.isBt709(raw);
				writeYuv.fullRange = YuvUploadBuffers.isFullRange(raw);
			}
			boolean post;
			synchronized (pixmapLock) {
				if (processorStatus == ProcessorStatus.DISPOSED || uploadFailure != null) return;
				uploadBuffers.discardReady();
				pixmapFresh = false;
				yuvModePending = true;
				if (!buffered) {
					YuvStaging previous = readyYuv;
					readyYuv = writeYuv;
					writeYuv = previous;
					yuvUploadBuffers.discardReady();
					yuvStagingFresh = true;
				} else {
					yuvStagingFresh = false;
				}
				post = !uploadPending && !uploadInProgress;
				uploadPending = true;
			}
			if (post) Gdx.app.postRunnable(this::uploadLatestFrame);
		}

		void publishFrame(Frame frame) {
			// Always force Pixmap staging on route entry/transition so uploadLatestFrame creates a fresh BGRA texture.
			final boolean routeTransition = !hasPublishedFrame || lastPublishedYuv;
			// ロックを持たずに書くので、描画スレッドはコピーを待たない。 / Written without the lock, so the render thread never waits for the copy.
			final boolean buffered = !routeTransition && uploadBuffers.write(frame);
			hasPublishedFrame = true;
			lastPublishedYuv = false;
			if (buffered) {
				if (writePixmap != null) {
					writePixmap.dispose();
					writePixmap = null;
				}
			} else {
				if (writePixmap == null) {
					synchronized (pixmapLock) {
						writePixmap = uploadPixmap;
						uploadPixmap = null;
					}
				}
				if (writePixmap != null && (writePixmap.getWidth() != frame.imageWidth || writePixmap.getHeight() != frame.imageHeight)) {
					writePixmap.dispose();
					writePixmap = null;
				}
				if (writePixmap == null) {
					writePixmap = new Pixmap(frame.imageWidth, frame.imageHeight, Pixmap.Format.RGBA8888);
				}
				copyFrameToPixmap(frame, writePixmap);
			}
			boolean post;
			synchronized (pixmapLock) {
				if (processorStatus == ProcessorStatus.DISPOSED || uploadFailure != null) return;
				yuvUploadBuffers.discardReady();
				yuvModePending = false;
				yuvStagingFresh = false;
				if (!buffered) {
					Pixmap previous = pixmap;
					pixmap = writePixmap;
					writePixmap = previous;
					uploadBuffers.discardReady();
					pixmapFresh = true;
				} else {
					pixmapFresh = false;
				}
				post = !uploadPending && !uploadInProgress;
				uploadPending = true;
			}
			if (post) Gdx.app.postRunnable(this::uploadLatestFrame);
		}

		// Called only by the decoder, after it stops publishing. A pixmap being
		// uploaded is held in a render-thread local, never in one of these slots.
		void closePixmaps() {
			Pixmap ready, spare;
			YuvStaging yuvReady, yuvSpare;
			synchronized (pixmapLock) {
				buffersClosed = true;
				uploadPending = false;
				ready = pixmap;
				spare = uploadPixmap;
				pixmap = uploadPixmap = null;
				yuvReady = readyYuv;
				yuvSpare = uploadYuv;
				readyYuv = uploadYuv = null;
				if (processorStatus != ProcessorStatus.DISPOSED) processorStatus = ProcessorStatus.TEXTURE_INACTIVE;
			}
			if (ready != null) ready.dispose();
			if (spare != null) spare.dispose();
			if (writePixmap != null) {
				writePixmap.dispose();
				writePixmap = null;
			}
			if (yuvReady != null) yuvReady.free();
			if (yuvSpare != null) yuvSpare.free();
			if (writeYuv != null) {
				writeYuv.free();
				writeYuv = null;
			}
		}

		private static Texture createR8Texture(int width, int height) {
			Texture tex = new Texture(new GLOnlyTextureData(width, height, 0, GL30.GL_R8, GL30.GL_RED, GL20.GL_UNSIGNED_BYTE));
			tex.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
			tex.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
			return tex;
		}

		private static Pixmap convertYuvStagingToBgraPixmap(YuvStaging yuv) {
			int w = yuv.width;
			int h = yuv.height;
			int uvW = w / 2;
			int ySize = w * h;
			int uvSize = uvW * (h / 2);
			Pixmap pixmap = new Pixmap(w, h, Pixmap.Format.RGBA8888);
			ByteBuffer dst = pixmap.getPixels();
			ByteBuffer src = yuv.buffer;
			float yOffset = yuv.fullRange ? 0.0f : (16.0f / 255.0f);
			float yScale = yuv.fullRange ? 1.0f : (255.0f / 219.0f);
			float cScale = yuv.fullRange ? 1.0f : (255.0f / 224.0f);
			for (int row = 0; row < h; row++) {
				int uvRow = (row >> 1) * uvW;
				for (int col = 0; col < w; col++) {
					float y = (((src.get(row * w + col) & 0xFF) / 255.0f) - yOffset) * yScale;
					float u = (((src.get(ySize + uvRow + (col >> 1)) & 0xFF) / 255.0f) - (128.0f / 255.0f)) * cScale;
					float v = (((src.get(ySize + uvSize + uvRow + (col >> 1)) & 0xFF) / 255.0f) - (128.0f / 255.0f)) * cScale;
					float r = Math.max(0.0f, Math.min(1.0f, y + (yuv.bt709 ? 1.5748f : 1.402f) * v));
					float g = Math.max(0.0f, Math.min(1.0f, y - (yuv.bt709 ? 0.187324f : 0.344136f) * u - (yuv.bt709 ? 0.468124f : 0.714136f) * v));
					float b = Math.max(0.0f, Math.min(1.0f, y + (yuv.bt709 ? 1.8556f : 1.772f) * u));
					int out = (row * w + col) * 4;
					// Match TYPE_FFMPEG BGRA byte order so single-texture fallback draws identically.
					dst.put(out, (byte) Math.round(b * 255.0f));
					dst.put(out + 1, (byte) Math.round(g * 255.0f));
					dst.put(out + 2, (byte) Math.round(r * 255.0f));
					dst.put(out + 3, (byte) 255);
				}
			}
			dst.position(0);
			dst.limit(w * h * 4);
			return pixmap;
		}

		private void uploadLatestFrame() {
			final Pixmap frame;
			final YuvStaging yuvFrame;
			final boolean useYuv;
			final boolean useYuvStaging;
			final boolean usePixmap;
			Texture texture;
			Texture uTex;
			Texture vTex;
			synchronized (pixmapLock) {
				if (!uploadPending || processorStatus == ProcessorStatus.DISPOSED || uploadFailure != null) return;
				uploadPending = false;
				uploadInProgress = true;
				invalidateUpload = false;
				useYuv = yuvModePending;
				useYuvStaging = useYuv && yuvStagingFresh;
				usePixmap = !useYuv && pixmapFresh;
				if (useYuvStaging) {
					yuvFrame = readyYuv;
					readyYuv = uploadYuv;
					uploadYuv = null;
					yuvStagingFresh = false;
					frame = null;
				} else if (usePixmap) {
					frame = pixmap;
					pixmap = uploadPixmap;
					uploadPixmap = null;
					pixmapFresh = false;
					yuvFrame = null;
				} else {
					frame = null;
					yuvFrame = null;
				}
				texture = showingtex;
				uTex = showingUTex;
				vTex = showingVTex;
			}
			boolean post;
			boolean uploaded = false;
			boolean pboPrepared = false;
			boolean yuvPboPrepared = false;
			boolean uploadedYuvPbo = false;
			boolean uploadedYuvDirect = false;
			boolean uploadedBgraPbo = false;
			boolean uploadedPixmap = false;
			boolean bt709 = false;
			boolean fullRange = false;
			try {
				if (useYuv) {
					if (!YuvUploadBuffers.isRgTextureSupported() || ShaderManager.getShader("ffmpeg_yuv") == null) {
						yuvGlUnsupported = true;
						if (yuvFrame != null) {
							// Ancient GL2 / headless mock GL fallback: convert staged YUV420P frame 0 directly to RGBA Pixmap
							// so frame 0 is never dropped while subsequent frames take the BGRA converter path.
							Pixmap fallbackPixmap = convertYuvStagingToBgraPixmap(yuvFrame);
							try {
								if (texture != null) { texture.dispose(); texture = null; }
								if (uTex != null) { uTex.dispose(); uTex = null; }
								if (vTex != null) { vTex.dispose(); vTex = null; }
								texture = new Texture(fallbackPixmap);
								uploaded = true;
								uploadedPixmap = true;
							} finally {
								fallbackPixmap.dispose();
							}
						}
					} else if (useYuvStaging) {
						if (yuvFrame != null) {
							int w = yuvFrame.width;
							int h = yuvFrame.height;
							if (texture == null || uTex == null || vTex == null
									|| texture.getWidth() != w || texture.getHeight() != h) {
								if (uTex == null && vTex == null && texture != null) {
									uploadBuffers.reset();
								}
								if (texture != null) { texture.dispose(); texture = null; }
								if (uTex != null) { uTex.dispose(); uTex = null; }
								if (vTex != null) { vTex.dispose(); vTex = null; }
								texture = createR8Texture(w, h);
								uTex = createR8Texture(w / 2, h / 2);
								vTex = createR8Texture(w / 2, h / 2);
							}
							YuvUploadBuffers.uploadDirect(yuvFrame.buffer, w, h, texture, uTex, vTex);
							bt709 = yuvFrame.bt709;
							fullRange = yuvFrame.fullRange;
							uploaded = true;
							uploadedYuvDirect = true;
							yuvPboPrepared = yuvUploadBuffers.prepare(w, h);
						}
					} else if (texture != null && uTex != null && vTex != null
							&& yuvUploadBuffers.upload(texture, uTex, vTex, yuvColorMeta)) {
						bt709 = yuvColorMeta[0];
						fullRange = yuvColorMeta[1];
						uploaded = true;
						uploadedYuvPbo = true;
					} else if (texture == null || uTex == null || vTex == null) {
						yuvUploadBuffers.reset();
					}
				} else {
					if (uTex != null || vTex != null) {
						if (texture != null) { texture.dispose(); texture = null; }
						if (uTex != null) { uTex.dispose(); uTex = null; }
						if (vTex != null) { vTex.dispose(); vTex = null; }
						yuvUploadBuffers.reset();
						uploadBuffers.reset();
					}
					if (usePixmap) {
						if (frame != null) {
							preparePixmapForDraw(frame);
							if (texture != null && texture.getWidth() == frame.getWidth() && texture.getHeight() == frame.getHeight()) {
								texture.draw(frame, 0, 0);
							} else {
								if (texture != null) {
									texture.dispose();
									texture = null;
								}
								texture = new Texture(frame);
							}
							uploaded = true;
							uploadedPixmap = true;
							pboPrepared = uploadBuffers.prepare(frame.getWidth(), frame.getHeight());
						}
					} else if (texture != null && uploadBuffers.upload(texture)) {
						uploaded = true;
						uploadedBgraPbo = true;
					} else if (texture == null) {
						uploadBuffers.reset();
					}
				}
			} catch (Throwable e) {
				// 描画スレッドで投げ直すとゲームごと終了するので、この動画だけを止める。 / Rethrowing on the render thread would end the game.
				uploadFailure = e;
				logFailure("texture-upload", e);
				exec(Command.HALT);
			} finally {
				boolean disposed, releaseFrame, releaseYuv;
				Pixmap extraSpare = null;
				YuvStaging extraSpareYuv = null;
				synchronized (pixmapLock) {
					uploadInProgress = false;
					disposed = processorStatus == ProcessorStatus.DISPOSED;
					releaseFrame = frame != null && (disposed || buffersClosed || uploadFailure != null || pboPrepared);
					releaseYuv = yuvFrame != null && (disposed || buffersClosed || uploadFailure != null || yuvPboPrepared || yuvGlUnsupported);
					if (!disposed) {
						showingtex = texture;
						showingUTex = uTex;
						showingVTex = vTex;
						if (useYuv && !yuvGlUnsupported && uploaded && texture != null && uTex != null && vTex != null) {
							YuvFrame current = showingYuvFrame;
							if (current == null || current.yPlane() != texture || current.uPlane() != uTex
									|| current.vPlane() != vTex || current.bt709() != bt709 || current.fullRange() != fullRange) {
								showingYuvFrame = new YuvFrame(texture, uTex, vTex, bt709, fullRange);
							}
						} else if (!useYuv || yuvGlUnsupported) {
							showingYuvFrame = null;
						}
					}
					if (pboPrepared && !pixmapFresh && pixmap != null) {
						extraSpare = pixmap;
						pixmap = null;
					}
					if (yuvPboPrepared && !yuvStagingFresh && readyYuv != null) {
						extraSpareYuv = readyYuv;
						readyYuv = null;
					}
					if (frame != null && !releaseFrame) {
						uploadPixmap = frame;
					}
					if (yuvFrame != null && !releaseYuv) {
						uploadYuv = yuvFrame;
					}
					if (uploaded && !disposed && !buffersClosed && uploadFailure == null) {
						if (!invalidateUpload) processorStatus = ProcessorStatus.TEXTURE_ACTIVE;
						uploadCount++;
						if (uploadedYuvPbo) yuvPboUploads++;
						else if (uploadedYuvDirect) yuvDirectUploads++;
						else if (uploadedBgraPbo) bgraPboUploads++;
						else if (uploadedPixmap) pixmapUploads++;
					}
					post = !disposed && !buffersClosed && uploadFailure == null && uploadPending;
				}
				if (releaseFrame) frame.dispose();
				if (extraSpare != null) extraSpare.dispose();
				if (releaseYuv) yuvFrame.free();
				if (extraSpareYuv != null) extraSpareYuv.free();
				if (disposed) {
					if (texture != null) texture.dispose();
					if (uTex != null) uTex.dispose();
					if (vTex != null) vTex.dispose();
					uploadBuffers.dispose();
					yuvUploadBuffers.dispose();
				}
			}
			if (post) Gdx.app.postRunnable(this::uploadLatestFrame);
		}

		private void logFailure(String failurePhase, Throwable error) {
			// XMLFormatter records only the outer exception; retain causes and suppressed failures too.
			StringWriter details = new StringWriter();
			error.printStackTrace(new PrintWriter(details));
			Logger.getGlobal().log(Level.WARNING, "Movie processing failed : file=" + resource.displayPath()
					+ " phase=" + failurePhase + " lastCommand=" + lastCommand + " frameCount=" + framecount
					+ System.lineSeparator() + details, error);
		}

		private boolean hasDirectSliceCandidate() throws IOException {
			if (resource instanceof SeekableSongResource seekable) {
				var slice = seekable.storedSlice();
				return slice.isPresent() && slice.get().size() > 0;
			}
			return false;
		}

		private SeekableSongResource.StoredSlice resolveFreshStoredSlice() {
			if (!(resource instanceof SeekableSongResource seekable)) {
				return null;
			}
			try {
				return seekable.storedSlice().filter(slice -> slice.size() > 0).orElse(null);
			} catch (IOException e) {
				Logger.getGlobal().log(Level.FINE, "Direct slice lookup failed for " + resource.displayPath(), e);
				return null;
			}
		}

		private void openGrabber() throws Exception {
			usingDirectSlice = false;
			if (movieFile != null) {
				grabber = new FFmpegFrameGrabber(movieFile);
				grabber.setImageMode(ImageMode.RAW);
				grabber.start();
			} else {
				// Always resolve storedSlice fresh so initial open, stream probe, and reopen observe current offsets.
				SeekableSongResource.StoredSlice slice = resolveFreshStoredSlice();
				if (slice != null) {
					FFmpegFrameGrabber sliceGrabber = new FFmpegFrameGrabber(
							"subfile:file:" + slice.archive().toAbsolutePath());
					sliceGrabber.setOption("start", Long.toString(slice.dataOffset()));
					sliceGrabber.setOption("end", Long.toString(slice.dataOffset() + slice.size()));
					sliceGrabber.setImageMode(ImageMode.RAW);
					try {
						sliceGrabber.start();
						grabber = sliceGrabber;
						movieBytes = null;
						usingDirectSlice = true;
					} catch (Throwable subfileFailure) {
						closeGrabberQuietly(sliceGrabber);
						Logger.getGlobal().log(Level.FINE,
								"FFmpeg subfile open failed, falling back to bounded memory stream: "
										+ resource.displayPath(),
								subfileFailure);
						openBufferedGrabber();
					}
				} else {
					openBufferedGrabber();
				}
			}
			int probeAttempts = 0;
			boolean switchedToBuffered = false;
			while (!haltRequested && probeAttempts++ < 6 && grabber.getVideoBitrate() < 10
					&& (grabber.getImageWidth() <= 0 || grabber.getImageHeight() <= 0)) {
				final int videoStream = grabber.getVideoStream();
				try {
					if (usingDirectSlice && !refreshDirectSliceOptions(grabber)) {
						if (switchedToBuffered) {
							break;
						}
						switchedToBuffered = true;
						FFmpegFrameGrabber stale = grabber;
						grabber = null;
						usingDirectSlice = false;
						closeGrabberQuietly(stale);
						movieBytes = null;
						openBufferedGrabber();
						continue;
					}
					if (videoStream < 5) {
						grabber.setVideoStream(videoStream + 1);
						grabber.restart();
					} else {
						grabber.setVideoStream(-1);
						grabber.restart();
						break;
					}
				} catch (Throwable e) {
					logFailure("stream-probe", e);
					if (grabber == null) {
						throw e instanceof Exception ge ? ge : new Exception("Stream probe fallback failed", e);
					}
					break;
				}
			}
		}

		private boolean refreshDirectSliceOptions(FFmpegFrameGrabber currentGrabber) {
			SeekableSongResource.StoredSlice fresh = resolveFreshStoredSlice();
			if (fresh == null) {
				return false;
			}
			currentGrabber.setOption("start", Long.toString(fresh.dataOffset()));
			currentGrabber.setOption("end", Long.toString(fresh.dataOffset() + fresh.size()));
			return true;
		}

		private void openBufferedGrabber() throws Exception {
			if (movieBytes == null) {
				try {
					movieBytes = readBoundedMovieBytes(resource, maxBufferedArchiveMovieBytes);
				} catch (IOException e) {
					throw new Exception("Failed to buffer archived movie: " + resource.displayPath(), e);
				}
			}
			grabber = new FFmpegFrameGrabber(new ByteArrayInputStream(movieBytes));
			grabber.setImageMode(ImageMode.RAW);
			grabber.start();
		}

		private static void closeGrabberQuietly(FFmpegFrameGrabber failed) {
			if (failed == null) {
				return;
			}
			try {
				failed.stop();
			} catch (Throwable ignored) {
			} finally {
				try {
					failed.close();
				} catch (Throwable ignored) {
				}
			}
		}

		private static byte[] readBoundedMovieBytes(SongResource resource, long maxBytes) throws IOException {
			long declaredSize = -1L;
			try {
				declaredSize = resource.size();
				if (declaredSize > maxBytes) {
					throw new IOException("Archived video exceeds memory buffer limit (" + declaredSize + " > "
							+ maxBytes + " bytes); store uncompressed in .bmsz/.zip for direct streaming: "
							+ resource.displayPath());
				}
			} catch (UnsupportedOperationException ignored) {
				// Lightweight test SongResource proxies may omit size(); streaming read below still enforces maxBytes.
			}
			try (InputStream input = resource.openStream()) {
				// Single-allocation fast path when declaredSize matches stream length (avoids 2x ByteArrayOutputStream copy).
				if (declaredSize > 0 && declaredSize <= Integer.MAX_VALUE) {
					int expected = (int) declaredSize;
					byte[] exact = new byte[expected];
					int offset = 0;
					while (offset < expected) {
						int n = input.read(exact, offset, expected - offset);
						if (n < 0) {
							return java.util.Arrays.copyOf(exact, offset);
						}
						offset += n;
					}
					int extra = input.read();
					if (extra < 0) {
						return exact;
					}
					if ((long) offset + 1L > maxBytes) {
						throw new IOException("Archived video exceeds memory buffer limit (" + ((long) offset + 1L)
								+ " > " + maxBytes + " bytes); store uncompressed in .bmsz/.zip for direct streaming: "
								+ resource.displayPath());
					}
					ByteArrayOutputStream overflow = new ByteArrayOutputStream(
							(int) Math.min(maxBytes, Math.max(expected + 65536L, 65536L)));
					overflow.write(exact);
					overflow.write(extra);
					return drainBoundedStream(input, overflow, (long) offset + 1L, maxBytes, resource);
				}
				return drainBoundedStream(input, new ByteArrayOutputStream(), 0L, maxBytes, resource);
			}
		}

		private static byte[] drainBoundedStream(InputStream input, ByteArrayOutputStream output, long initialTotal,
				long maxBytes, SongResource resource) throws IOException {
			byte[] buffer = new byte[65536];
			long total = initialTotal;
			int read;
			while ((read = input.read(buffer)) >= 0) {
				total += read;
				if (total > maxBytes) {
					throw new IOException("Archived video exceeds memory buffer limit (" + total + " > "
							+ maxBytes + " bytes); store uncompressed in .bmsz/.zip for direct streaming: "
							+ resource.displayPath());
				}
				output.write(buffer, 0, read);
			}
			return output.toByteArray();
		}

		private void reopenGrabber() throws Exception {
			closeGrabber();
			if (resource instanceof SeekableSongResource) {
				movieBytes = null;
			}
			openGrabber();
		}

		private void closeGrabber() throws Exception {
			if (grabber != null) {
				FFmpegFrameGrabber closing = grabber;
				grabber = null;
				try {
					closing.stop();
				} finally {
					closing.close();
				}
			}
		}
		
		private void restart() throws Exception {
			if (setVideoFrameNumber != null) {
				try {
					setVideoFrameNumber.invoke(grabber, 0);
				} catch (IllegalAccessException | InvocationTargetException e) {
					logFailure("seek-reopen", e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e);
					reopenGrabber();
				}
			} else {
				try {
					if (usingDirectSlice && !refreshDirectSliceOptions(grabber)) {
						reopenGrabber();
					} else {
						grabber.restart();
						grabDecodedFrame(grabber);
					}
				} catch (Throwable e) {
					logFailure("restart-reopen", e);
					reopenGrabber();
				}
			}
			eof = false;
			offset = grabber.getTimestamp() - time * 1000;
			framecount = 1;
			restartCount++;
			// System.out.println("movie restart - starttime : " + start);
		}

		private void copyFrameToPixmap(Frame frame, Pixmap pixmap) {
			final ByteBuffer source = (ByteBuffer) frame.image[0];
			final ByteBuffer pixels = pixmap.getPixels();
			final int channels = pixmap.getFormat() == Pixmap.Format.RGBA8888 ? 4 : 3;
			if (frame.imageChannels != channels || frame.imageWidth != pixmap.getWidth() || frame.imageHeight != pixmap.getHeight()) {
				throw new IllegalArgumentException("Frame and pixmap format or dimensions differ");
			}
			final int rowBytes = frame.imageWidth * channels;
			final int sourceStride = frame.imageStride;
			final int byteCount = rowBytes * frame.imageHeight;

			pixels.clear();
			if (sourceStride == rowBytes) {
				pixels.put(0, source, 0, byteCount);
			} else {
				for (int y = 0; y < frame.imageHeight; y++) {
					pixels.put(y * rowBytes, source, y * sourceStride, rowBytes);
				}
			}
			pixels.limit(byteCount);
		}

		private long getRetainedMovieBytes() {
			byte[] bytes = movieBytes;
			return bytes != null ? bytes.length : 0;
		}

		private void preparePixmapForDraw(Pixmap pixmap) {
			ByteBuffer pixels = pixmap.getPixels();
			pixels.position(0);
			pixels.limit(pixmap.getWidth() * pixmap.getHeight() * (pixmap.getFormat() == Pixmap.Format.RGBA8888 ? 4 : 3));
		}

		public synchronized void exec(Command com) {
			if (haltRequested || finished) return;
			if (com == Command.HALT) {
				// Wake both idle and frame-clock waits without interrupting JavaCPP/file I/O.
				haltRequested = true;
				commands.clear();
				commands.offerFirst(Command.HALT);
			} else {
				commands.offerLast(com);
			}
			notifyAll();
		}
	}

	enum Command {
		PLAY, LOOP, STOP, HALT;
	}
	
	public interface TimerObserver {
		
		public long getMicroTime();
	}
}
