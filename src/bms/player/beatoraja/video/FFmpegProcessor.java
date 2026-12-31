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

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.FrameGrabber.ImageMode;
import org.bytedeco.javacv.FrameGrabber.Exception;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.utils.GdxRuntimeException;

import bms.player.beatoraja.song.SeekableSongResource;
import bms.player.beatoraja.song.SongResource;
import bms.player.beatoraja.song.SongResources;

/**
 * ffmpegを使用した動画表示用クラス
 *
 * @author exch
 */
public class FFmpegProcessor implements VideoProcessor {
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
	 * 現在表示中のフレームのTexture
	 */
	private volatile Texture showingtex;
	/**
	 * 動画のフレーム表示率(1/n)
	 */
	private int fpsd = 1;
	/**
	 * 動画再生用スレッド
	 */
	private volatile MovieSeekThread movieseek;
	private final Object pixmapLock = new Object();
	/** 使える環境では、最初のフレーム以降を Pixmap の代わりにここへ書く。 / Where available, frames after the first are written here instead of the Pixmap. */
	private final MovieUploadBuffers uploadBuffers = new MovieUploadBuffers();

	private volatile long time;
	/**
	 * dispose()を呼び出した後にprocessorDisposedはtrueになる
	 */
	private volatile ProcessorStatus processorStatus = ProcessorStatus.TEXTURE_INACTIVE;

	public FFmpegProcessor(int fpsd) {
		this.fpsd = fpsd;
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
		Texture retired;
		boolean inFlight;
		synchronized (pixmapLock) {
			if (processorStatus == ProcessorStatus.DISPOSED) return;
			processorStatus = ProcessorStatus.DISPOSED;
			worker = movieseek;
			movieseek = null;
			// An in-flight GL upload owns the texture and upload buffers until its finally block.
			inFlight = worker != null && worker.uploadInProgress;
			retired = inFlight ? null : showingtex;
			showingtex = null;
		}
		if (worker != null) worker.exec(Command.HALT);
		if (retired != null) retired.dispose();
		if (!inFlight) uploadBuffers.dispose();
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

		/**
		 * ffmpegアクセサ
		 */
		private FFmpegFrameGrabber grabber;
		private BgrFrameConverter converter = new BgrFrameConverter(4);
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
		private boolean uploadPending;
		private boolean uploadInProgress;
		private boolean invalidateUpload;
		private boolean buffersClosed;
		/** 最新のフレームが pixmap にある(false なら uploadBuffers)。 / The newest frame is in pixmap, not in uploadBuffers. */
		private boolean pixmapFresh;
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
							phase = "convert";
							Frame converted = converter.convert(frame);
							try {
								phase = "pixmap-copy";
								publishFrame(converted);
							} catch (Throwable e) {
								throw new GdxRuntimeException("Couldn't load pixmap from image data", e);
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

		void publishFrame(Frame frame) {
			// ロックを持たずに書くので、描画スレッドはコピーを待たない。 / Written without the lock, so the render thread never waits for the copy.
			final boolean buffered = uploadBuffers.write(frame);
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
			synchronized (pixmapLock) {
				buffersClosed = true;
				uploadPending = false;
				ready = pixmap;
				spare = uploadPixmap;
				pixmap = uploadPixmap = null;
				if (processorStatus != ProcessorStatus.DISPOSED) processorStatus = ProcessorStatus.TEXTURE_INACTIVE;
			}
			if (ready != null) ready.dispose();
			if (spare != null) spare.dispose();
			if (writePixmap != null) {
				writePixmap.dispose();
				writePixmap = null;
			}
		}

		private void uploadLatestFrame() {
			final Pixmap frame;
			final boolean usePixmap;
			Texture texture;
			synchronized (pixmapLock) {
				if (!uploadPending || processorStatus == ProcessorStatus.DISPOSED || uploadFailure != null) return;
				uploadPending = false;
				uploadInProgress = true;
				invalidateUpload = false;
				usePixmap = pixmapFresh;
				if (usePixmap) {
					frame = pixmap;
					pixmap = uploadPixmap;
					uploadPixmap = null;
					pixmapFresh = false;
				} else {
					frame = null;
				}
				texture = showingtex;
			}
			boolean post;
			boolean uploaded = false;
			boolean pboPrepared = false;
			try {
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
						pboPrepared = uploadBuffers.prepare(frame.getWidth(), frame.getHeight());
					}
				} else if (texture != null && uploadBuffers.upload(texture)) {
					uploaded = true;
				}
			} catch (Throwable e) {
				// 描画スレッドで投げ直すとゲームごと終了するので、この動画だけを止める。 / Rethrowing on the render thread would end the game.
				uploadFailure = e;
				logFailure("texture-upload", e);
				exec(Command.HALT);
			} finally {
				boolean disposed, releaseFrame;
				Pixmap extraSpare = null;
				synchronized (pixmapLock) {
					uploadInProgress = false;
					disposed = processorStatus == ProcessorStatus.DISPOSED;
					releaseFrame = frame != null && (disposed || buffersClosed || uploadFailure != null || pboPrepared);
					if (!disposed) showingtex = texture;
					if (pboPrepared && !pixmapFresh && pixmap != null) {
						extraSpare = pixmap;
						pixmap = null;
					}
					if (frame != null && !releaseFrame) {
						uploadPixmap = frame;
					}
					if (uploaded && !disposed && !buffersClosed && uploadFailure == null) {
						if (!invalidateUpload) processorStatus = ProcessorStatus.TEXTURE_ACTIVE;
						uploadCount++;
					}
					post = !disposed && !buffersClosed && uploadFailure == null && uploadPending;
				}
				if (releaseFrame) frame.dispose();
				if (extraSpare != null) extraSpare.dispose();
				if (disposed) {
					if (texture != null) texture.dispose();
					uploadBuffers.dispose();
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
