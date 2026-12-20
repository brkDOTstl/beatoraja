package bms.player.beatoraja;

import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

import com.badlogic.gdx.ApplicationListener;

/**
 * Default-on render-loop hang watchdog that captures bounded, PII-free multi-sample thread
 * diagnostics when the render thread stops beating for at least {@code thresholdMs}.
 *
 * <p>Armed only after the first {@link #heartbeat()} on {@code render()}, paused cleanly across
 * OS pause/minimize (stopping and joining the daemon thread until resume), reset on resume/resize
 * and OS sleep/hibernation clock jumps, and capped by a strict process-lifetime UTF-8 byte budget.
 */
public final class RenderHangWatchdog implements AutoCloseable {

	public static final String ENABLED_PROPERTY = "beatoraja.renderHangWatchdog";
	public static final String THRESHOLD_MS_PROPERTY = "beatoraja.renderHangWatchdog.thresholdMs";
	public static final String SAMPLE_INTERVAL_MS_PROPERTY = "beatoraja.renderHangWatchdog.sampleIntervalMs";
	public static final String MAX_SAMPLES_PROPERTY = "beatoraja.renderHangWatchdog.maxSamplesPerHang";
	public static final String MAX_TOTAL_BYTES_PROPERTY = "beatoraja.renderHangWatchdog.maxTotalBytes";

	static final long DEFAULT_THRESHOLD_MS = 5000L;
	static final long MIN_THRESHOLD_MS = 500L;
	static final long MAX_THRESHOLD_MS = 60000L;

	static final long DEFAULT_SAMPLE_INTERVAL_MS = 1000L;
	static final long MIN_SAMPLE_INTERVAL_MS = 100L;
	static final long MAX_SAMPLE_INTERVAL_MS = 10000L;

	static final int DEFAULT_MAX_SAMPLES_PER_HANG = 3;
	static final int MIN_MAX_SAMPLES_PER_HANG = 1;
	static final int MAX_MAX_SAMPLES_PER_HANG = 10;

	static final int DEFAULT_MAX_TOTAL_BYTES = 65536;
	static final int MIN_MAX_TOTAL_BYTES = 1024;
	static final int MAX_MAX_TOTAL_BYTES = 524288;

	static final int MAX_CAPTURED_THREADS = 4;
	static final int MAX_STACK_FRAMES = 24;
	private static final int MAX_STATE_LENGTH = 64;
	private static final long CLOSE_JOIN_TIMEOUT_MS = 2000L;

	static final String ROLE_RENDER = "render";
	static final String ROLE_LOCK_OWNER = "lock-owner";
	static final String ROLE_AUDIO_WASAPI = "audio-wasapi";
	static final String ROLE_AUDIO_PORTAUDIO = "audio-portaudio";
	static final String ROLE_AUDIO_RECONNECT = "audio-reconnect";
	static final String ROLE_JUDGE = "judge";
	static final String ROLE_INPUT = "input";
	static final String ROLE_OTHER = "other";

	static final String BUDGET_EXHAUSTED_NOTICE =
			"RenderHangWatchdog: byte budget exhausted; suppressing further hang diagnostics for this process";
	private static final int BUDGET_NOTICE_BYTES =
			BUDGET_EXHAUSTED_NOTICE.getBytes(StandardCharsets.UTF_8).length;

	private final Object lock = new Object();
	private final LongSupplier nanoClock;
	private final Supplier<String> stateSupplier;
	private final long thresholdMs;
	private final long thresholdNanos;
	private final long sampleIntervalMs;
	private final long sampleIntervalNanos;
	private final long pollIntervalMs;
	private final long pollIntervalNanos;
	private final int maxSamplesPerHang;
	private final int maxTotalBytes;
	private final Consumer<String> logSink;

	private volatile Thread monitoredThread;
	private volatile long lastHeartbeatNanos;
	private final AtomicLong heartbeatCount = new AtomicLong();
	private volatile boolean armed;
	private volatile boolean paused;
	private volatile boolean inHangEpisode;
	private volatile boolean closed;

	private boolean started;
	private Thread worker;
	private int episodeCount;
	private long episodeStartHeartbeatNanos;
	private long episodeStartHeartbeatCount;
	private int currentEpisodeSamples;
	private long lastSampleNanos;
	private int emittedBytes;
	private boolean budgetExhausted;

	public static RenderHangWatchdog createIfEnabled(Supplier<String> stateSupplier) {
		if (!isEnabled()) {
			return null;
		}
		final long threshold = configuredThresholdMs();
		final long sampleInterval = configuredSampleIntervalMs();
		final long pollInterval = Math.min(250L, Math.max(50L, Math.min(threshold, sampleInterval) / 2L));
		final int maxSamples = configuredMaxSamplesPerHang();
		final int maxBytes = configuredMaxTotalBytes();
		return new RenderHangWatchdog(
				System::nanoTime,
				stateSupplier,
				threshold,
				sampleInterval,
				pollInterval,
				maxSamples,
				maxBytes,
				msg -> Logger.getGlobal().warning(msg));
	}

	static boolean isEnabled() {
		return parseEnabled(System.getProperty(ENABLED_PROPERTY));
	}

	static boolean parseEnabled(String value) {
		if (value == null) {
			return true;
		}
		final String trimmed = value.trim().toLowerCase(Locale.ROOT);
		if (trimmed.isEmpty()) {
			return true;
		}
		return !("false".equals(trimmed) || "0".equals(trimmed) || "off".equals(trimmed));
	}

	static long configuredThresholdMs() {
		return clampLong(parseLong(System.getProperty(THRESHOLD_MS_PROPERTY), DEFAULT_THRESHOLD_MS),
				MIN_THRESHOLD_MS, MAX_THRESHOLD_MS);
	}

	static long configuredSampleIntervalMs() {
		return clampLong(parseLong(System.getProperty(SAMPLE_INTERVAL_MS_PROPERTY), DEFAULT_SAMPLE_INTERVAL_MS),
				MIN_SAMPLE_INTERVAL_MS, MAX_SAMPLE_INTERVAL_MS);
	}

	static int configuredMaxSamplesPerHang() {
		return clampInt(parseInt(System.getProperty(MAX_SAMPLES_PROPERTY), DEFAULT_MAX_SAMPLES_PER_HANG),
				MIN_MAX_SAMPLES_PER_HANG, MAX_MAX_SAMPLES_PER_HANG);
	}

	static int configuredMaxTotalBytes() {
		return clampInt(parseInt(System.getProperty(MAX_TOTAL_BYTES_PROPERTY), DEFAULT_MAX_TOTAL_BYTES),
				MIN_MAX_TOTAL_BYTES, MAX_MAX_TOTAL_BYTES);
	}

	private static long parseLong(String value, long fallback) {
		if (value == null || value.isBlank()) {
			return fallback;
		}
		try {
			return Long.parseLong(value.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static int parseInt(String value, int fallback) {
		if (value == null || value.isBlank()) {
			return fallback;
		}
		try {
			return Integer.parseInt(value.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static long clampLong(long value, long min, long max) {
		return Math.max(min, Math.min(max, value));
	}

	private static int clampInt(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	RenderHangWatchdog(
			LongSupplier nanoClock,
			Supplier<String> stateSupplier,
			long thresholdMs,
			long sampleIntervalMs,
			long pollIntervalMs,
			int maxSamplesPerHang,
			int maxTotalBytes,
			Consumer<String> logSink) {
		this.nanoClock = nanoClock != null ? nanoClock : System::nanoTime;
		this.stateSupplier = stateSupplier != null ? stateSupplier : () -> "UNKNOWN";
		this.thresholdMs = Math.max(1L, thresholdMs);
		this.thresholdNanos = this.thresholdMs * 1_000_000L;
		this.sampleIntervalMs = Math.max(1L, sampleIntervalMs);
		this.sampleIntervalNanos = this.sampleIntervalMs * 1_000_000L;
		this.pollIntervalMs = Math.max(1L, pollIntervalMs);
		this.pollIntervalNanos = this.pollIntervalMs * 1_000_000L;
		this.maxSamplesPerHang = Math.max(1, maxSamplesPerHang);
		this.maxTotalBytes = Math.max(1, maxTotalBytes);
		this.logSink = logSink != null ? logSink : msg -> Logger.getGlobal().warning(msg);
	}

	public static ApplicationListener wrap(ApplicationListener listener, RenderHangWatchdog watchdog) {
		if (listener == null || watchdog == null) {
			return listener;
		}
		return new ApplicationListener() {
			@Override
			public void create() {
				try {
					listener.create();
					watchdog.start();
				} catch (RuntimeException | Error e) {
					watchdog.close();
					throw e;
				}
			}

			@Override
			public void render() {
				watchdog.heartbeat();
				listener.render();
			}

			@Override
			public void resize(int width, int height) {
				try {
					listener.resize(width, height);
				} finally {
					watchdog.onResize();
				}
			}

			@Override
			public void pause() {
				watchdog.onPause();
				listener.pause();
			}

			@Override
			public void resume() {
				try {
					listener.resume();
				} finally {
					watchdog.onResume();
				}
			}

			@Override
			public void dispose() {
				try {
					listener.dispose();
				} finally {
					watchdog.close();
				}
			}
		};
	}

	public void start() {
		synchronized (lock) {
			if (closed) {
				return;
			}
			started = true;
			if (!paused && worker == null) {
				spawnWorkerLocked();
			}
		}
	}

	private void spawnWorkerLocked() {
		final Thread t = new Thread(this::runLoop, "RenderHangWatchdog");
		t.setDaemon(true);
		worker = t;
		t.start();
	}

	void setMonitoredThread(Thread thread) {
		this.monitoredThread = thread;
	}

	/**
	 * Strictly lock-free, zero-allocation hot-path heartbeat called once per {@code render()} frame.
	 * Never acquires {@link #lock} and never writes to {@link #logSink}.
	 */
	public void heartbeat() {
		if (closed) {
			return;
		}
		final long now = nanoClock.getAsLong();
		if (monitoredThread == null) {
			monitoredThread = Thread.currentThread();
		}
		lastHeartbeatNanos = now;
		heartbeatCount.incrementAndGet();
		if (!armed) {
			armed = true;
		}
	}

	public void onPause() {
		final Thread toJoin;
		synchronized (lock) {
			if (closed) {
				return;
			}
			paused = true;
			clearEpisodeLocked();
			toJoin = worker;
			worker = null;
			lock.notifyAll();
		}
		joinWorkerQuietly(toJoin);
	}

	public void onResume() {
		synchronized (lock) {
			if (closed) {
				return;
			}
			lastHeartbeatNanos = nanoClock.getAsLong();
			heartbeatCount.incrementAndGet();
			paused = false;
			clearEpisodeLocked();
			if (started && worker == null) {
				spawnWorkerLocked();
			}
		}
	}

	public void onResize() {
		synchronized (lock) {
			if (closed) {
				return;
			}
			lastHeartbeatNanos = nanoClock.getAsLong();
			heartbeatCount.incrementAndGet();
			if (inHangEpisode) {
				clearEpisodeLocked();
			}
		}
	}

	@Override
	public void close() {
		final Thread toJoin;
		synchronized (lock) {
			closed = true;
			paused = false;
			clearEpisodeLocked();
			toJoin = worker;
			worker = null;
			lock.notifyAll();
		}
		joinWorkerQuietly(toJoin);
	}

	private void clearEpisodeLocked() {
		inHangEpisode = false;
		currentEpisodeSamples = 0;
		lastSampleNanos = 0L;
	}

	private static void joinWorkerQuietly(Thread toJoin) {
		if (toJoin != null && toJoin != Thread.currentThread()) {
			toJoin.interrupt();
			try {
				toJoin.join(CLOSE_JOIN_TIMEOUT_MS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	private void runLoop() {
		final Thread self = Thread.currentThread();
		final long sleepJumpThresholdNanos = Math.max(thresholdNanos, pollIntervalNanos * 4L);
		while (true) {
			final long beforeWait = nanoClock.getAsLong();
			synchronized (lock) {
				if (closed || paused || worker != self) {
					return;
				}
				try {
					lock.wait(pollIntervalMs);
				} catch (InterruptedException e) {
					// Re-check exit condition under lock below.
				}
				if (closed || paused || worker != self) {
					return;
				}
			}
			final long afterWait = nanoClock.getAsLong();
			final long waitElapsed = afterWait - beforeWait;
			pollOnce(waitElapsed >= sleepJumpThresholdNanos);
		}
	}

	boolean pollOnce() {
		return pollOnce(false);
	}

	boolean pollOnce(boolean osSleepJumpDetected) {
		final List<String> linesToEmit = new ArrayList<>(3);
		int sampleEpisode = 0;
		int sampleIndex = 0;
		long sampleStalledMs = 0L;
		boolean captureSample = false;

		synchronized (lock) {
			if (closed || !armed || paused) {
				return false;
			}
			final long now = nanoClock.getAsLong();
			if (osSleepJumpDetected) {
				lastHeartbeatNanos = now;
				heartbeatCount.incrementAndGet();
				clearEpisodeLocked();
				return false;
			}
			final long hbCount = heartbeatCount.get();
			final long hb = lastHeartbeatNanos;
			final long stalledNanos = now - hb;

			if (inHangEpisode && (hbCount != episodeStartHeartbeatCount || stalledNanos < thresholdNanos)) {
				final long recoveryNanos = hbCount != episodeStartHeartbeatCount ? hb : now;
				final long recStalledMs = Math.max(0L, (recoveryNanos - episodeStartHeartbeatNanos) / 1_000_000L);
				final int ep = episodeCount;
				final int samples = currentEpisodeSamples;
				clearEpisodeLocked();
				final String recLine = "RenderHangWatchdog recovered: episode=" + ep
						+ " stalledMs=" + recStalledMs
						+ " samplesTaken=" + samples
						+ " state=" + safeReadState();
				reserveLinesLocked(recLine, linesToEmit);
				if (stalledNanos >= thresholdNanos) {
					episodeCount++;
					inHangEpisode = true;
					episodeStartHeartbeatNanos = hb;
					episodeStartHeartbeatCount = hbCount;
					currentEpisodeSamples = 1;
					lastSampleNanos = now;
					if (!budgetExhausted) {
						captureSample = true;
						sampleEpisode = episodeCount;
						sampleIndex = currentEpisodeSamples;
						sampleStalledMs = Math.max(0L, stalledNanos / 1_000_000L);
					}
				}
			} else if (stalledNanos >= thresholdNanos) {
				if (!inHangEpisode) {
					episodeCount++;
					inHangEpisode = true;
					episodeStartHeartbeatNanos = hb;
					episodeStartHeartbeatCount = hbCount;
					currentEpisodeSamples = 0;
					lastSampleNanos = 0L;
				}
				if (currentEpisodeSamples < maxSamplesPerHang
						&& (currentEpisodeSamples == 0 || (now - lastSampleNanos) >= sampleIntervalNanos)) {
					currentEpisodeSamples++;
					lastSampleNanos = now;
					if (!budgetExhausted) {
						captureSample = true;
						sampleEpisode = episodeCount;
						sampleIndex = currentEpisodeSamples;
						sampleStalledMs = Math.max(0L, stalledNanos / 1_000_000L);
					}
				}
			}
		}

		if (captureSample) {
			final String report = buildSampleReport(sampleEpisode, sampleIndex, sampleStalledMs);
			synchronized (lock) {
				if (!closed && !paused) {
					reserveLinesLocked(report, linesToEmit);
				}
			}
		}

		boolean emittedAny = false;
		for (String line : linesToEmit) {
			safeEmit(line);
			emittedAny = true;
		}
		return emittedAny;
	}

	private void reserveLinesLocked(String line, List<String> out) {
		if (budgetExhausted || line == null) {
			return;
		}
		final byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
		final int payloadBudget = maxTotalBytes - BUDGET_NOTICE_BYTES;
		if (payloadBudget > 0 && emittedBytes + bytes.length <= payloadBudget) {
			emittedBytes += bytes.length;
			out.add(line);
			return;
		}
		if (emittedBytes == 0 && payloadBudget > 16) {
			final String truncated = truncateUtf8(line, payloadBudget);
			final int truncBytes = truncated.getBytes(StandardCharsets.UTF_8).length;
			emittedBytes += truncBytes;
			out.add(truncated);
			reserveBudgetExhaustedLocked(out);
			return;
		}
		reserveBudgetExhaustedLocked(out);
	}

	private void reserveBudgetExhaustedLocked(List<String> out) {
		if (budgetExhausted) {
			return;
		}
		budgetExhausted = true;
		if (emittedBytes + BUDGET_NOTICE_BYTES <= maxTotalBytes) {
			emittedBytes += BUDGET_NOTICE_BYTES;
			out.add(BUDGET_EXHAUSTED_NOTICE);
		}
	}

	private void safeEmit(String line) {
		try {
			logSink.accept(line);
		} catch (Throwable ignored) {
			// Watchdog logging must never disrupt the daemon or render thread.
		}
	}

	private record CapturedThread(String role, ThreadInfo info) {
	}

	private String buildSampleReport(int episode, int sample, long stalledMs) {
		final StringBuilder sb = new StringBuilder(1024);
		sb.append("RenderHangWatchdog hang: episode=").append(episode)
				.append(" sample=").append(sample).append('/').append(maxSamplesPerHang)
				.append(" stalledMs=").append(stalledMs)
				.append(" state=").append(safeReadState());

		final List<CapturedThread> captured = captureTargetThreads();
		if (!captured.isEmpty()) {
			for (CapturedThread entry : captured) {
				appendThreadInfo(sb, entry.role(), entry.info());
			}
		} else {
			final Thread render = monitoredThread;
			if (render != null) {
				appendFallbackThread(sb, render);
			}
		}
		return sb.toString();
	}

	private List<CapturedThread> captureTargetThreads() {
		final List<CapturedThread> result = new ArrayList<>(MAX_CAPTURED_THREADS);
		try {
			final ThreadMXBean mx = ManagementFactory.getThreadMXBean();
			if (mx == null) {
				return result;
			}
			final Set<Long> selectedIds = new LinkedHashSet<>(MAX_CAPTURED_THREADS);
			final Thread render = monitoredThread;
			final long renderId = render != null ? render.getId() : -1L;
			long lockOwnerId = -1L;
			if (renderId > 0) {
				selectedIds.add(renderId);
				final ThreadInfo renderShallow = safeGetSingleThreadInfo(mx, renderId);
				if (renderShallow != null && renderShallow.getLockOwnerId() > 0) {
					lockOwnerId = renderShallow.getLockOwnerId();
					selectedIds.add(lockOwnerId);
				}
			}
			if (selectedIds.size() < MAX_CAPTURED_THREADS) {
				final long[] allIds = mx.getAllThreadIds();
				if (allIds != null && allIds.length > 0) {
					final ThreadInfo[] headers = mx.getThreadInfo(allIds, 0);
					if (headers != null) {
						for (ThreadInfo header : headers) {
							if (selectedIds.size() >= MAX_CAPTURED_THREADS) {
								break;
							}
							if (header == null || selectedIds.contains(header.getThreadId())) {
								continue;
							}
							if (isKeyThreadName(header.getThreadName())) {
								selectedIds.add(header.getThreadId());
							}
						}
					}
				}
			}
			if (selectedIds.isEmpty()) {
				return result;
			}
			final long[] ids = new long[selectedIds.size()];
			int idx = 0;
			for (Long id : selectedIds) {
				ids[idx++] = id;
			}
			final ThreadInfo[] infos = safeGetDetailedThreadInfos(mx, ids);
			if (infos != null) {
				for (ThreadInfo info : infos) {
					if (info != null) {
						final String role = resolveThreadRole(info.getThreadId(), renderId, lockOwnerId, info.getThreadName());
						result.add(new CapturedThread(role, info));
					}
				}
			}
		} catch (Throwable ignored) {
			// Fall back gracefully if ThreadMXBean is restricted or unavailable.
		}
		return result;
	}

	private static ThreadInfo safeGetSingleThreadInfo(ThreadMXBean mx, long id) {
		try {
			return mx.getThreadInfo(id, 0);
		} catch (Throwable ignored) {
			return null;
		}
	}

	private static ThreadInfo[] safeGetDetailedThreadInfos(ThreadMXBean mx, long[] ids) {
		try {
			return mx.getThreadInfo(ids, true, true);
		} catch (UnsupportedOperationException | SecurityException e) {
			try {
				return mx.getThreadInfo(ids, MAX_STACK_FRAMES);
			} catch (Throwable ignored) {
				return null;
			}
		} catch (Throwable ignored) {
			return null;
		}
	}

	static boolean isKeyThreadName(String name) {
		return classifyKeyThreadRole(name) != null;
	}

	static String classifyKeyThreadRole(String name) {
		if (name == null || name.isBlank()) {
			return null;
		}
		final String lower = name.toLowerCase(Locale.ROOT);
		if (lower.contains("wasapi reconnect")) {
			return ROLE_AUDIO_RECONNECT;
		}
		if (lower.contains("wasapi")) {
			return ROLE_AUDIO_WASAPI;
		}
		if (lower.contains("portaudio")) {
			return ROLE_AUDIO_PORTAUDIO;
		}
		if (lower.contains("judge")) {
			return ROLE_JUDGE;
		}
		if (lower.contains("input")) {
			return ROLE_INPUT;
		}
		return null;
	}

	static String resolveThreadRole(long tid, long renderId, long lockOwnerId, String rawName) {
		if (renderId > 0 && tid == renderId) {
			return ROLE_RENDER;
		}
		if (lockOwnerId > 0 && tid == lockOwnerId) {
			return ROLE_LOCK_OWNER;
		}
		final String keyRole = classifyKeyThreadRole(rawName);
		return keyRole != null ? keyRole : ROLE_OTHER;
	}

	private static void appendThreadInfo(StringBuilder sb, String role, ThreadInfo info) {
		sb.append("\n  role=").append(role)
				.append(" tid=").append(info.getThreadId())
				.append(" threadState=").append(info.getThreadState());
		final LockInfo lockInfo = info.getLockInfo();
		if (lockInfo != null && lockInfo.getClassName() != null) {
			sb.append(" lockClass=").append(sanitizeClassName(lockInfo.getClassName()));
		}
		final long ownerTid = info.getLockOwnerId();
		if (ownerTid > 0) {
			sb.append(" lockOwnerTid=").append(ownerTid);
		}
		appendStackFrames(sb, info.getStackTrace());
	}

	private static void appendFallbackThread(StringBuilder sb, Thread thread) {
		sb.append("\n  role=").append(ROLE_RENDER)
				.append(" tid=").append(thread.getId())
				.append(" threadState=").append(thread.getState());
		try {
			appendStackFrames(sb, thread.getStackTrace());
		} catch (Throwable ignored) {
			// Ignore if stack capture is restricted.
		}
	}

	private static void appendStackFrames(StringBuilder sb, StackTraceElement[] stack) {
		if (stack == null || stack.length == 0) {
			return;
		}
		final int limit = Math.min(stack.length, MAX_STACK_FRAMES);
		for (int i = 0; i < limit; i++) {
			final StackTraceElement frame = stack[i];
			if (frame == null) {
				continue;
			}
			sb.append("\n    at ")
					.append(sanitizeClassName(frame.getClassName()))
					.append('.')
					.append(sanitizeIdentifier(frame.getMethodName()))
					.append('(');
			if (frame.isNativeMethod()) {
				sb.append("Native Method");
			} else {
				final String fileName = sanitizeSourceFileName(frame.getFileName());
				sb.append(fileName);
				if (frame.getLineNumber() >= 0) {
					sb.append(':').append(frame.getLineNumber());
				}
			}
			sb.append(')');
		}
		if (stack.length > MAX_STACK_FRAMES) {
			sb.append("\n    ... (+").append(stack.length - MAX_STACK_FRAMES).append(" frames)");
		}
	}

	private String safeReadState() {
		try {
			return sanitizeState(stateSupplier.get());
		} catch (Throwable ignored) {
			return "UNKNOWN";
		}
	}

	static String sanitizeState(String raw) {
		if (raw == null || raw.isBlank()) {
			return "UNKNOWN";
		}
		final StringBuilder out = new StringBuilder(Math.min(raw.length(), MAX_STATE_LENGTH));
		for (int i = 0; i < raw.length() && out.length() < MAX_STATE_LENGTH; i++) {
			final char c = raw.charAt(i);
			if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
				out.append(c);
			}
		}
		return out.length() > 0 ? out.toString() : "UNKNOWN";
	}

	private static String sanitizeClassName(String raw) {
		if (raw == null || raw.isBlank()) {
			return "unknown";
		}
		final StringBuilder out = new StringBuilder(raw.length());
		for (int i = 0; i < raw.length(); i++) {
			final char c = raw.charAt(i);
			if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
					|| c == '.' || c == '_' || c == '$' || c == '[' || c == ';' || c == '/') {
				out.append(c);
			}
		}
		return out.length() > 0 ? out.toString() : "unknown";
	}

	private static String sanitizeIdentifier(String raw) {
		if (raw == null || raw.isBlank()) {
			return "unknown";
		}
		final StringBuilder out = new StringBuilder(raw.length());
		for (int i = 0; i < raw.length(); i++) {
			final char c = raw.charAt(i);
			if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
					|| c == '_' || c == '$' || c == '<' || c == '>') {
				out.append(c);
			}
		}
		return out.length() > 0 ? out.toString() : "unknown";
	}

	private static String sanitizeSourceFileName(String raw) {
		if (raw == null || raw.isBlank()) {
			return "Unknown Source";
		}
		int slash = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
		String base = slash >= 0 ? raw.substring(slash + 1) : raw;
		final StringBuilder out = new StringBuilder(base.length());
		for (int i = 0; i < base.length(); i++) {
			final char c = base.charAt(i);
			if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
					|| c == '.' || c == '_' || c == '-') {
				out.append(c);
			}
		}
		return out.length() > 0 ? out.toString() : "Unknown Source";
	}

	private static String truncateUtf8(String text, int maxBytes) {
		final String suffix = "...";
		final int limit = Math.max(0, maxBytes - suffix.length());
		final StringBuilder out = new StringBuilder();
		int used = 0;
		for (int i = 0; i < text.length(); i++) {
			final char c = text.charAt(i);
			if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
				if (used + 4 > limit) {
					break;
				}
				out.append(c).append(text.charAt(++i));
				used += 4;
				continue;
			}
			final int charBytes = c < 0x80 ? 1 : (c < 0x800 ? 2 : 3);
			if (used + charBytes > limit) {
				break;
			}
			out.append(c);
			used += charBytes;
		}
		out.append(suffix);
		return out.toString();
	}

	boolean isArmed() {
		return armed;
	}

	boolean isPaused() {
		return paused;
	}

	boolean isClosed() {
		return closed;
	}

	boolean isInHangEpisode() {
		return inHangEpisode;
	}

	boolean isBudgetExhausted() {
		synchronized (lock) {
			return budgetExhausted;
		}
	}

	int getEpisodeCount() {
		synchronized (lock) {
			return episodeCount;
		}
	}

	int getEmittedBytes() {
		synchronized (lock) {
			return emittedBytes;
		}
	}

	long getThresholdMs() {
		return thresholdMs;
	}

	long getSampleIntervalMs() {
		return sampleIntervalMs;
	}

	int getMaxSamplesPerHang() {
		return maxSamplesPerHang;
	}

	int getMaxTotalBytes() {
		return maxTotalBytes;
	}

	boolean isWorkerAlive() {
		synchronized (lock) {
			return worker != null && worker.isAlive();
		}
	}
}
