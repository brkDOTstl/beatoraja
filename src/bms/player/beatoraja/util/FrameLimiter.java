package bms.player.beatoraja.util;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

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
public final class FrameLimiter {

    interface Time {
        long now();
        void sleep(long nanos);
        void pause();
    }

    /** Spin at least this long, since sleeps vary a little */
    static final long SLACK = 50_000;
    /** Shorter sleeps are not worth it */
    static final long MIN_SLEEP = 50_000;
    /** Time without a sleep after which one is tried again */
    static final long RETRY = 1_000_000_000;
    private static final int HISTORY = 9;
    private static final AtomicBoolean PRECISION_TIMER_STARTED = new AtomicBoolean();
    private static final Map<Lwjgl3Window, FrameLimiter> ATTACHED = Collections.synchronizedMap(new WeakHashMap<>());

    private final Time time;
    private volatile long period;
    private final long step;
    /** How much longer than requested the last sleeps took */
    private final long[] overshoots = new long[HISTORY];
    private final long[] sorted = new long[HISTORY];
    private int index;
    private long margin;
    private long next;
    private long lastSleep;
    private volatile boolean resetNext;

    /** @param step sleeps are requested in multiples of this many nanoseconds */
    FrameLimiter(int fps, Time time, long step) {
        this.time = time;
        this.period = fps > 0 ? 1_000_000_000L / fps : 0;
        this.step = step;
        next = lastSleep = time.now();
        Arrays.fill(overshoots, 300_000);
        updateMargin();
    }

    public static boolean isEnabled() {
        return Boolean.parseBoolean(System.getProperty("beatoraja.frameLimiter", "true"));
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
        FrameLimiter existing = ATTACHED.get(window);
        if (existing != null) {
            existing.setFps(clamped);
        } else if (clamped > 0) {
            attach(window, clamped);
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
        boolean windows = System.getProperty("os.name", "").startsWith("Win");
        if (windows) keepTimerPrecise();
        // Java on Windows sleeps in whole milliseconds
        FrameLimiter limiter = new FrameLimiter(fps, new SystemTime(), windows ? 1_000_000 : 1);
        ATTACHED.put(window, limiter);
        // Runs at the start of every frame, after the events were polled and before input is published:
        // the same place in the frame as libGDX's limiter
        window.postRunnable(new Runnable() {
            @Override
            public void run() {
                window.postRunnable(this);
                limiter.await();
            }
        });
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
        long targetPeriod = period;
        if (targetPeriod <= 0) {
            return;
        }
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
        while (time.now() - next < 0) time.pause();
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
}
