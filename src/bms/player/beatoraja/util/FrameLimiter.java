package bms.player.beatoraja.util;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.windows.WindowsLibrary;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.LifecycleListener;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Graphics;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Window;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3WindowAdapter;

/**
 * Keeps the frame rate at its limit by sleeping, with a short spin for the last part of each wait.
 *
 * libGDX's own limiter sleeps only while the time left exceeds the average of its recent sleeps, and that average
 * only changes when it sleeps. At a high limit one slow sleep therefore makes it spin on a full CPU core, possibly for
 * the rest of the session. Here a single slow sleep does not count, and sleeping is always tried again after a while.
 */
public final class FrameLimiter implements AutoCloseable {

    public static final String ENABLED_PROPERTY = "beatoraja.frameLimiter";
    public static final String HIGH_RES_TIMER_PROPERTY = "beatoraja.frameLimiter.highResTimer";

    static final long LEGACY_WINDOWS_STEP_NS = 1_000_000L;
    static final long HIGH_RES_WINDOWS_STEP_NS = 100L;

    interface Time {
        long now();
        void sleep(long nanos);
        void pause();
        default long step(long defaultStep) { return defaultStep; }
        default void close() {}
    }

    /** Testable abstraction over Win32 waitable timer syscalls (kernel32.dll). */
    interface Win32TimerOps {
        long createHighResTimer();
        boolean setWaitableTimer(long handle, long dueTimeAddress);
        int waitForSingleObject(long handle, int timeoutMs);
        void closeHandle(long handle);
    }

    /** Spin at least this long, since sleeps vary a little */
    static final long SLACK = 50_000;
    /** Shorter sleeps are not worth it */
    static final long MIN_SLEEP = 50_000;
    /** Time without a sleep after which one is tried again */
    static final long RETRY = 1_000_000_000;
    private static final int HISTORY = 9;
    private static final AtomicBoolean PRECISION_TIMER_STARTED = new AtomicBoolean();
    private static final Map<Lwjgl3Window, FrameLimiter> ATTACHED = new IdentityHashMap<>();

    private final Time time;
    private volatile long period;
    private final long defaultStep;
    /** How much longer than requested the last sleeps took */
    private final long[] overshoots = new long[HISTORY];
    private final long[] sorted = new long[HISTORY];
    private int index;
    private long margin;
    private long next;
    private long lastSleep;
    private volatile boolean resetNext;
    private final AtomicBoolean closed = new AtomicBoolean();

    /** @param step sleeps are requested in multiples of this many nanoseconds */
    FrameLimiter(int fps, Time time, long step) {
        this.time = time;
        this.period = fps > 0 ? 1_000_000_000L / fps : 0;
        this.defaultStep = Math.max(1L, step);
        next = lastSleep = time.now();
        Arrays.fill(overshoots, 300_000);
        updateMargin();
    }

    public static boolean isEnabled() {
        return Boolean.parseBoolean(System.getProperty(ENABLED_PROPERTY, "true"));
    }

    public static boolean isHighResTimerEnabled() {
        return Boolean.parseBoolean(System.getProperty(HIGH_RES_TIMER_PROPERTY, "true"));
    }

    /**
     * Sets the frame rate limit of the game window; 0 means no limit. -Dbeatoraja.frameLimiter=false selects libGDX's
     * own limiter.
     */
    public static void configure(Lwjgl3ApplicationConfiguration config, int fps) {
        if (fps <= 0 || !isEnabled()) {
            config.setForegroundFPS(Math.max(0, fps));
            return;
        }
        config.setForegroundFPS(0);
        config.setWindowListener(new WindowLimiterListener(fps));
    }

    /**
     * Updates the runtime frame rate limit on an active LWJGL3 window without re-enabling libGDX's busy-spin limiter.
     */
    public static void applyRuntimeFps(Lwjgl3Graphics graphics, int fps) {
        int clamped = Math.max(0, fps);
        if (!isEnabled()) {
            graphics.setForegroundFPS(clamped);
            return;
        }
        graphics.setForegroundFPS(0);
        Lwjgl3Window window = graphics.getWindow();
        if (window == null) {
            return;
        }
        FrameLimiter existing;
        synchronized (ATTACHED) {
            existing = ATTACHED.get(window);
        }
        if (existing != null && !existing.isClosed()) {
            existing.setFps(clamped);
        } else if (clamped > 0) {
            attach(window, clamped);
        }
    }

    /** Disposes the limiter attached to {@code window}, releasing any native timer handle immediately. */
    public static void dispose(Lwjgl3Window window) {
        if (window == null) {
            return;
        }
        FrameLimiter limiter;
        synchronized (ATTACHED) {
            limiter = ATTACHED.remove(window);
        }
        if (limiter != null) {
            limiter.close();
        }
    }

    /** Disposes all attached frame limiters (called from shutdown and GameLauncher finally guards). */
    public static void disposeAll() {
        List<FrameLimiter> toClose;
        synchronized (ATTACHED) {
            if (ATTACHED.isEmpty()) {
                return;
            }
            toClose = new ArrayList<>(ATTACHED.values());
            ATTACHED.clear();
        }
        for (FrameLimiter limiter : toClose) {
            limiter.close();
        }
    }

    static int activeAttachedCountForTest() {
        synchronized (ATTACHED) {
            return ATTACHED.size();
        }
    }

    /** Package/test inspection helper returning the target FPS attached to {@code config}, or 0 if unlimited/unattached. */
    public static int configuredTargetFps(Lwjgl3ApplicationConfiguration config) {
        if (config == null) return 0;
        try {
            var listenerField = config.getClass().getSuperclass().getDeclaredField("windowListener");
            listenerField.setAccessible(true);
            if (listenerField.get(config) instanceof WindowLimiterListener listener) {
                return listener.fps;
            }
            var fpsField = config.getClass().getDeclaredField("foregroundFPS");
            fpsField.setAccessible(true);
            return (int) fpsField.get(config);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unable to inspect configured frame rate", e);
        }
    }

    private static void attach(Lwjgl3Window window, int fps) {
        final FrameLimiter limiter;
        synchronized (ATTACHED) {
            FrameLimiter existing = ATTACHED.get(window);
            if (existing != null && !existing.isClosed()) {
                existing.setFps(fps);
                return;
            }
            limiter = createPlatformLimiter(fps);
            ATTACHED.put(window, limiter);
        }
        if (Gdx.app != null) {
            Gdx.app.addLifecycleListener(new LifecycleListener() {
                @Override public void pause() {}
                @Override public void resume() {}
                @Override public void dispose() { FrameLimiter.dispose(window); }
            });
        }
        // Runs at the start of every frame, after the events were polled and before input is published:
        // the same place in the frame as libGDX's limiter
        window.postRunnable(new Runnable() {
            @Override
            public void run() {
                if (limiter.isClosed()) {
                    return;
                }
                window.postRunnable(this);
                limiter.await();
            }
        });
    }

    static FrameLimiter createPlatformLimiter(int fps) {
        boolean windows = System.getProperty("os.name", "").startsWith("Win");
        if (windows) {
            if (isHighResTimerEnabled()) {
                WindowsHighResTime highRes = WindowsHighResTime.tryCreate();
                if (highRes != null) {
                    return new FrameLimiter(fps, highRes, HIGH_RES_WINDOWS_STEP_NS);
                }
            }
            keepTimerPrecise();
            return new FrameLimiter(fps, new SystemTime(), LEGACY_WINDOWS_STEP_NS);
        }
        return new FrameLimiter(fps, new SystemTime(), 1L);
    }

    boolean isClosed() {
        return closed.get();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            time.close();
        }
    }

    /** Dynamically updates the target FPS; {@code <= 0} disables waiting while keeping the frame hook attached. */
    void setFps(int fps) {
        long newPeriod = fps > 0 ? 1_000_000_000L / fps : 0;
        if (newPeriod != period) {
            period = newPeriod;
            resetNext = true;
        }
    }

    /** Waits until the next frame is due. */
    void await() {
        if (closed.get()) {
            return;
        }
        long targetPeriod = period;
        if (targetPeriod <= 0) {
            return;
        }
        long step = Math.max(1L, time.step(defaultStep));
        long now = time.now();
        if (resetNext) {
            resetNext = false;
            next = now + targetPeriod;
        }
        long left = next - now;
        if (left >= SLACK + Math.max(step, MIN_SLEEP)) {
            long request = (left - margin) / step * step;
            boolean retry = request < MIN_SLEEP && now - lastSleep >= RETRY;
            if (retry) request = Math.max(left / 2 / step * step, Math.max(step, MIN_SLEEP));
            if (request >= MIN_SLEEP) sleep(now, request, retry);
        }
        while (!closed.get() && time.now() - next < 0) time.pause();
        // After a slow frame, continue from now instead of catching up
        now = time.now();
        next += targetPeriod;
        if (next - now < 0) next = now;
    }

    private void sleep(long start, long request, boolean retry) {
        time.sleep(request);
        lastSleep = time.now();
        long overshoot = lastSleep - start - request;
        // An early return, such as after an interrupt, says nothing about the timer
        if (overshoot < 0) return;
        if (retry && overshoot < margin) {
            Arrays.fill(overshoots, overshoot);
        } else {
            overshoots[index] = overshoot;
            index = (index + 1) % HISTORY;
        }
        updateMargin();
    }

    private void updateMargin() {
        System.arraycopy(overshoots, 0, sorted, 0, HISTORY);
        Arrays.sort(sorted);
        margin = sorted[HISTORY / 2] + SLACK;
    }

    /** Windows uses its precise timer while a thread sleeps for a time that is not a multiple of 10 ms. */
    private static void keepTimerPrecise() {
        if (!PRECISION_TIMER_STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread timer = new Thread(() -> {
            try {
                Thread.sleep(Long.MAX_VALUE);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "Frame limiter timer");
        timer.setDaemon(true);
        timer.start();
    }

    private static final class WindowLimiterListener extends Lwjgl3WindowAdapter {
        final int fps;

        WindowLimiterListener(int fps) {
            this.fps = fps;
        }

        @Override
        public void created(Lwjgl3Window window) {
            attach(window, fps);
        }
    }

    private static final class SystemTime implements Time {
        @Override public long now() { return System.nanoTime(); }
        @Override public void sleep(long nanos) { LockSupport.parkNanos(nanos); }
        @Override public void pause() { Thread.yield(); }
    }

    /**
     * Windows 10 1803+/11 high-resolution waitable timer backed by kernel32 CreateWaitableTimerExW
     * (CREATE_WAITABLE_TIMER_HIGH_RESOLUTION). Requests are expressed in 100ns Win32 LARGE_INTEGER ticks
     * without rounding to 0.5ms/1ms; any SetWaitableTimer or WaitForSingleObject failure immediately
     * closes the native handle and falls back to LockSupport.parkNanos for only the remaining deadline.
     */
    static final class WindowsHighResTime implements Time {
        static final int WAIT_OBJECT_0 = 0;
        static final int WAIT_TIMEOUT_MARGIN_MS = 100;
        static final int MAX_WAIT_TIMEOUT_MS = Integer.MAX_VALUE / 2;

        private final Win32TimerOps ops;
        private final Time fallback;
        private final boolean managePrecisionThread;
        private final AtomicBoolean released = new AtomicBoolean();
        private volatile boolean degraded;
        private long handle;
        private ByteBuffer dueTimeBuf;
        private long dueTimeAddress;

        WindowsHighResTime(Win32TimerOps ops, long handle, Time fallback, boolean managePrecisionThread) {
            this.ops = ops;
            this.handle = handle;
            this.fallback = fallback;
            this.managePrecisionThread = managePrecisionThread;
            this.dueTimeBuf = MemoryUtil.memAlloc(8).order(ByteOrder.LITTLE_ENDIAN);
            this.dueTimeAddress = MemoryUtil.memAddress(this.dueTimeBuf);
        }

        static WindowsHighResTime tryCreate() {
            Kernel32TimerOps ops = Kernel32TimerOps.tryLoad();
            if (ops == null) {
                return null;
            }
            long handle = 0L;
            try {
                handle = ops.createHighResTimer();
                if (handle == 0L) {
                    return null;
                }
                return new WindowsHighResTime(ops, handle, new SystemTime(), true);
            } catch (Throwable t) {
                if (handle != 0L) {
                    try { ops.closeHandle(handle); } catch (Throwable ignored) {}
                }
                Logger.getGlobal().log(Level.FINE, "Windows high-res waitable timer unavailable; falling back to legacy limiter", t);
                return null;
            }
        }

        boolean isDegraded() {
            return degraded;
        }

        boolean isReleased() {
            return released.get();
        }

        @Override
        public long now() {
            return fallback.now();
        }

        @Override
        public long step(long defaultStep) {
            return degraded ? LEGACY_WINDOWS_STEP_NS : HIGH_RES_WINDOWS_STEP_NS;
        }

        @Override
        public void sleep(long nanos) {
            if (nanos <= 0L) {
                return;
            }
            if (degraded || released.get()) {
                fallback.sleep(nanos);
                return;
            }
            long deadline = fallback.now() + nanos;
            long ticks100ns = -Math.max(1L, nanos / 100L);
            dueTimeBuf.putLong(0, ticks100ns);
            boolean setOk;
            try {
                setOk = ops.setWaitableTimer(handle, dueTimeAddress);
            } catch (Throwable t) {
                degradeAndSleepRemaining(deadline, "SetWaitableTimer threw", t);
                return;
            }
            if (!setOk) {
                degradeAndSleepRemaining(deadline, "SetWaitableTimer returned false", null);
                return;
            }
            int timeoutMs = computeWaitTimeoutMs(nanos);
            int waitResult;
            try {
                waitResult = ops.waitForSingleObject(handle, timeoutMs);
            } catch (Throwable t) {
                degradeAndSleepRemaining(deadline, "WaitForSingleObject threw", t);
                return;
            }
            if (waitResult != WAIT_OBJECT_0) {
                degradeAndSleepRemaining(deadline, "WaitForSingleObject returned " + waitResult, null);
            }
        }

        @Override
        public void pause() {
            fallback.pause();
        }

        @Override
        public void close() {
            degraded = true;
            releaseNativeResources();
        }

        static int computeWaitTimeoutMs(long nanos) {
            if (nanos <= 0L) {
                return WAIT_TIMEOUT_MARGIN_MS;
            }
            long ceilMs = (nanos - 1L) / 1_000_000L + 1L;
            long bounded = ceilMs + WAIT_TIMEOUT_MARGIN_MS;
            if (bounded < 0L || bounded > MAX_WAIT_TIMEOUT_MS) {
                return MAX_WAIT_TIMEOUT_MS;
            }
            return (int) bounded;
        }

        private void degradeAndSleepRemaining(long deadline, String reason, Throwable error) {
            degraded = true;
            releaseNativeResources();
            if (managePrecisionThread) {
                keepTimerPrecise();
            }
            Logger.getGlobal().log(Level.FINE, "Windows high-res frame limiter degraded to legacy fallback: " + reason, error);
            long remaining = deadline - fallback.now();
            if (remaining > 0L) {
                fallback.sleep(remaining);
            }
        }

        private void releaseNativeResources() {
            if (!released.compareAndSet(false, true)) {
                return;
            }
            long h = handle;
            handle = 0L;
            ByteBuffer buf = dueTimeBuf;
            dueTimeBuf = null;
            dueTimeAddress = 0L;
            try {
                if (h != 0L) {
                    ops.closeHandle(h);
                }
            } finally {
                if (buf != null) {
                    MemoryUtil.memFree(buf);
                }
            }
        }
    }

    private static final class Kernel32TimerOps implements Win32TimerOps {
        private static final int CREATE_WAITABLE_TIMER_HIGH_RESOLUTION = 0x00000002;
        private static final int TIMER_ALL_ACCESS = 0x001F0003;
        private static volatile boolean initialized;
        private static volatile Kernel32TimerOps instance;

        private final long pCreateWaitableTimerExW;
        private final long pSetWaitableTimer;
        private final long pWaitForSingleObject;
        private final long pCloseHandle;

        private Kernel32TimerOps(long createAddr, long setAddr, long waitAddr, long closeAddr) {
            this.pCreateWaitableTimerExW = createAddr;
            this.pSetWaitableTimer = setAddr;
            this.pWaitForSingleObject = waitAddr;
            this.pCloseHandle = closeAddr;
        }

        static Kernel32TimerOps tryLoad() {
            if (initialized) {
                return instance;
            }
            synchronized (Kernel32TimerOps.class) {
                if (initialized) {
                    return instance;
                }
                try {
                    WindowsLibrary kernel32 = new WindowsLibrary("kernel32");
                    long createAddr = kernel32.getFunctionAddress("CreateWaitableTimerExW");
                    long setAddr = kernel32.getFunctionAddress("SetWaitableTimer");
                    long waitAddr = kernel32.getFunctionAddress("WaitForSingleObject");
                    long closeAddr = kernel32.getFunctionAddress("CloseHandle");
                    if (createAddr != 0L && setAddr != 0L && waitAddr != 0L && closeAddr != 0L) {
                        instance = new Kernel32TimerOps(createAddr, setAddr, waitAddr, closeAddr);
                    }
                } catch (Throwable t) {
                    Logger.getGlobal().log(Level.FINE, "Unable to resolve kernel32 waitable timer functions", t);
                } finally {
                    initialized = true;
                }
                return instance;
            }
        }

        @Override
        public long createHighResTimer() {
            return JNI.invokePPP(0L, 0L, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, TIMER_ALL_ACCESS, pCreateWaitableTimerExW);
        }

        @Override
        public boolean setWaitableTimer(long handle, long dueTimeAddress) {
            return JNI.invokePPPPI(handle, dueTimeAddress, 0, 0L, 0L, 0, pSetWaitableTimer) != 0;
        }

        @Override
        public int waitForSingleObject(long handle, int timeoutMs) {
            return JNI.invokePI(handle, timeoutMs, pWaitForSingleObject);
        }

        @Override
        public void closeHandle(long handle) {
            JNI.invokePI(handle, pCloseHandle);
        }
    }
}
