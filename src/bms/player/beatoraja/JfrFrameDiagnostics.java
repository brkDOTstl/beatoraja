package bms.player.beatoraja;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

import com.badlogic.gdx.ApplicationListener;

/**
 * Opt-in lightweight JFR frame, frame-phase, and preload-asset instrumentation sharing the
 * exact same HotSpot JFR tick timeline as {@code jdk.GCPhasePause}, {@code jdk.GarbageCollection},
 * and {@code jdk.SystemGC}.
 * <p>
 * Disabled by default ({@code -Dbeatoraja.jfrFrameEvents=true} to enable). When disabled,
 * {@link #wrap} returns the original listener untouched and all helper methods collapse to
 * a single {@code static final boolean} branch with zero allocations.
 * <p>
 * References to {@code jdk.jfr.*} are isolated inside {@link JfrBridge} so stripped runtimes
 * without {@code jdk.jfr} degrade cleanly without {@code NoClassDefFoundError}.
 */
public final class JfrFrameDiagnostics {

	public static final String ENABLED_PROPERTY = "beatoraja.jfrFrameEvents";
	public static final String MIN_FRAME_MICROS_PROPERTY = "beatoraja.jfrFrameEvents.minFrameMicros";

	private static final boolean ENABLED = resolveEnabled();
	private static final long MIN_FRAME_NANOS = resolveMinFrameNanos();
	private static volatile long currentFrameIndex;

	private JfrFrameDiagnostics() {
	}

	private static boolean resolveEnabled() {
		if (!Boolean.getBoolean(ENABLED_PROPERTY)) {
			return false;
		}
		try {
			Class.forName("jdk.jfr.Event");
			return JfrBridge.isAvailable();
		} catch (Throwable t) {
			Logger.getGlobal().warning("JFR frame events unavailable (jdk.jfr missing): " + t.getClass().getSimpleName());
			return false;
		}
	}

	private static long resolveMinFrameNanos() {
		long micros = Math.max(0L, Long.getLong(MIN_FRAME_MICROS_PROPERTY, 0L));
		return micros > Long.MAX_VALUE / 1000L ? Long.MAX_VALUE : micros * 1000L;
	}

	public static boolean isEnabled() {
		return ENABLED;
	}

	public static long currentFrameIndex() {
		return currentFrameIndex;
	}

	/**
	 * Wraps an {@link ApplicationListener} to emit {@code beatoraja.Frame} JFR events for every
	 * render frame when enabled; returns {@code listener} unchanged when disabled.
	 */
	public static ApplicationListener wrap(ApplicationListener listener,
			Supplier<String> stateSupplier,
			Supplier<String> subStateSupplier) {
		if (!ENABLED || listener == null) {
			return listener;
		}
		return wrapInternal(listener, System::nanoTime, stateSupplier, subStateSupplier, MIN_FRAME_NANOS);
	}

	static ApplicationListener wrapForTest(ApplicationListener listener,
			LongSupplier clock,
			Supplier<String> stateSupplier,
			Supplier<String> subStateSupplier,
			long minFrameNanos) {
		if (listener == null || !isJfrRuntimeAvailable()) {
			return listener;
		}
		return wrapInternal(listener, clock, stateSupplier, subStateSupplier, Math.max(0L, minFrameNanos));
	}

	static boolean isJfrRuntimeAvailable() {
		try {
			Class.forName("jdk.jfr.Event");
			return JfrBridge.isAvailable();
		} catch (Throwable t) {
			return false;
		}
	}

	private static ApplicationListener wrapInternal(ApplicationListener listener,
			LongSupplier clock,
			Supplier<String> stateSupplier,
			Supplier<String> subStateSupplier,
			long minFrameNanos) {
		return new ApplicationListener() {
			private long frameSeq;
			private long prevStart;
			private long prevEnd;
			private boolean hasPrev;

			@Override public void create() { listener.create(); }
			@Override public void resize(int width, int height) { listener.resize(width, height); }
			@Override public void pause() { listener.pause(); }
			@Override public void resume() { listener.resume(); }
			@Override public void dispose() { listener.dispose(); }

			@Override
			public void render() {
				final long seq = ++frameSeq;
				currentFrameIndex = seq;
				final long start = clock.getAsLong();
				final long gap = hasPrev ? Math.max(0L, start - prevStart) : 0L;
				final long outside = hasPrev ? Math.max(0L, start - prevEnd) : 0L;
				final Object ev = JfrBridge.beginFrame();
				boolean failed = true;
				try {
					listener.render();
					failed = false;
				} finally {
					final long end = clock.getAsLong();
					final long dur = Math.max(0L, end - start);
					if (ev != null && (minFrameNanos <= 0L || dur >= minFrameNanos || failed)) {
						final String st = stateSupplier != null ? safeTag(stateSupplier.get()) : "UNKNOWN";
						final String sub = subStateSupplier != null ? safeTag(subStateSupplier.get()) : "";
						JfrBridge.commitFrame(ev, seq, st, sub, gap, outside, failed);
					}
					prevStart = start;
					prevEnd = end;
					hasPrev = true;
				}
			}
		};
	}

	public static Object beginPhase(String state, String phase, String detail) {
		if (!ENABLED) {
			return null;
		}
		return JfrBridge.beginPhase(currentFrameIndex, safeTag(state), safeTag(phase), safeTag(detail));
	}

	static Object beginPhaseForceForTest(long frameIndex, String state, String phase, String detail) {
		if (!isJfrRuntimeAvailable()) {
			return null;
		}
		return JfrBridge.beginPhase(frameIndex, safeTag(state), safeTag(phase), safeTag(detail));
	}

	public static void endPhase(Object token) {
		if (token != null) {
			JfrBridge.endPhase(token);
		}
	}

	public static Object beginPreloadAsset(String assetType) {
		if (!ENABLED) {
			return null;
		}
		return JfrBridge.beginPreloadAsset(safeTag(assetType));
	}

	static Object beginPreloadAssetForceForTest(String assetType) {
		if (!isJfrRuntimeAvailable()) {
			return null;
		}
		return JfrBridge.beginPreloadAsset(safeTag(assetType));
	}

	public static void commitPreloadAsset(Object token, int itemCount, int evictedCount,
			long directBytesBefore, long directBytesAfter) {
		if (token != null) {
			JfrBridge.commitPreloadAsset(token, itemCount, evictedCount, directBytesBefore, directBytesAfter);
		}
	}

	public static long directBufferMemoryUsed() {
		for (BufferPoolMXBean pool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
			if ("direct".equals(pool.getName())) {
				return Math.max(0L, pool.getMemoryUsed());
			}
		}
		return 0L;
	}

	private static String safeTag(String value) {
		return value == null ? "" : value;
	}

	/** Isolated inner holder so {@code jdk.jfr.*} classes are only loaded when enabled and present. */
	private static final class JfrBridge {
		private JfrBridge() {
		}

		static boolean isAvailable() {
			return jdk.jfr.FlightRecorder.isAvailable();
		}

		static Object beginFrame() {
			FrameEvent ev = new FrameEvent();
			if (!ev.isEnabled()) {
				return null;
			}
			ev.begin();
			return ev;
		}

		static void commitFrame(Object token, long frameIndex, String state, String subState,
				long gapNanos, long outsideRenderNanos, boolean failed) {
			FrameEvent ev = (FrameEvent) token;
			ev.end();
			if (ev.shouldCommit()) {
				ev.frameIndex = frameIndex;
				ev.state = state;
				ev.subState = subState;
				ev.gapNanos = gapNanos;
				ev.outsideRenderNanos = outsideRenderNanos;
				ev.failed = failed;
				ev.commit();
			}
		}

		static Object beginPhase(long frameIndex, String state, String phase, String detail) {
			FramePhaseEvent ev = new FramePhaseEvent();
			if (!ev.isEnabled()) {
				return null;
			}
			ev.frameIndex = frameIndex;
			ev.state = state;
			ev.phase = phase;
			ev.detail = detail;
			ev.begin();
			return ev;
		}

		static void endPhase(Object token) {
			FramePhaseEvent ev = (FramePhaseEvent) token;
			ev.end();
			if (ev.shouldCommit()) {
				ev.commit();
			}
		}

		static Object beginPreloadAsset(String assetType) {
			PreloadAssetEvent ev = new PreloadAssetEvent();
			if (!ev.isEnabled()) {
				return null;
			}
			ev.assetType = assetType;
			ev.begin();
			return ev;
		}

		static void commitPreloadAsset(Object token, int itemCount, int evictedCount,
				long directBytesBefore, long directBytesAfter) {
			PreloadAssetEvent ev = (PreloadAssetEvent) token;
			ev.end();
			if (ev.shouldCommit()) {
				ev.itemCount = itemCount;
				ev.evictedCount = evictedCount;
				ev.directBytesBefore = directBytesBefore;
				ev.directBytesAfter = directBytesAfter;
				ev.commit();
			}
		}

		@jdk.jfr.Name("beatoraja.Frame")
		@jdk.jfr.Label("Beatoraja Render Frame")
		@jdk.jfr.Category({"Beatoraja", "Frame"})
		@jdk.jfr.StackTrace(false)
		static final class FrameEvent extends jdk.jfr.Event {
			@jdk.jfr.Label("Frame Index")
			long frameIndex;
			@jdk.jfr.Label("Main State")
			String state;
			@jdk.jfr.Label("Sub State")
			String subState;
			@jdk.jfr.Label("Frame Gap (ns)")
			@jdk.jfr.Timespan(jdk.jfr.Timespan.NANOSECONDS)
			long gapNanos;
			@jdk.jfr.Label("Outside Render (ns)")
			@jdk.jfr.Timespan(jdk.jfr.Timespan.NANOSECONDS)
			long outsideRenderNanos;
			@jdk.jfr.Label("Failed")
			boolean failed;
		}

		@jdk.jfr.Name("beatoraja.FramePhase")
		@jdk.jfr.Label("Beatoraja Frame Phase")
		@jdk.jfr.Category({"Beatoraja", "Frame"})
		@jdk.jfr.StackTrace(false)
		static final class FramePhaseEvent extends jdk.jfr.Event {
			@jdk.jfr.Label("Frame Index")
			long frameIndex;
			@jdk.jfr.Label("Main State")
			String state;
			@jdk.jfr.Label("Phase")
			String phase;
			@jdk.jfr.Label("Detail")
			String detail;
		}

		@jdk.jfr.Name("beatoraja.PreloadAsset")
		@jdk.jfr.Label("Beatoraja Preload Asset")
		@jdk.jfr.Category({"Beatoraja", "Preload"})
		@jdk.jfr.StackTrace(false)
		static final class PreloadAssetEvent extends jdk.jfr.Event {
			@jdk.jfr.Label("Asset Type")
			String assetType;
			@jdk.jfr.Label("Item Count")
			int itemCount;
			@jdk.jfr.Label("Evicted Count")
			int evictedCount;
			@jdk.jfr.Label("Direct Bytes Before")
			@jdk.jfr.DataAmount
			long directBytesBefore;
			@jdk.jfr.Label("Direct Bytes After")
			@jdk.jfr.DataAmount
			long directBytesAfter;
		}
	}
}
