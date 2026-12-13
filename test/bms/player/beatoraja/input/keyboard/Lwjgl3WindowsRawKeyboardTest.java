package bms.player.beatoraja.input.keyboard;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import bms.player.beatoraja.input.KeyboardQueueTestSupport;
import bms.player.beatoraja.input.PollingLwjgl3Input;
import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Graphics;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Input;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Window;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.windows.User32;

/**
 * Live Win32 + GLFW lifecycle test for Phase 2C WindowsRawKeyboard:
 * - Opt-in disabled by default (zero Raw Input registrations)
 * - Dynamic RIDEV_INPUTSINK registration ONLY while focused + non-minimized + non-overlay + assigned
 * - Synchronous enqueue cutoff + asynchronous RIDEV_REMOVE verified after awaitSync on focus loss,
 *   minimize, overlay, textmode (empty keys), and dispose
 * - Concurrent state/sync stress test verifying zero lock-order deadlocks via ThreadMXBean
 * - Active runtime external takeover (WITHOUT deactivating first!): verifies fallback to GLFW,
 *   held-key parity across handoff (no duplicate DOWN / no lost UP), AND preservation of external
 *   owner's registration after Raw shutdown
 * - Startup conflict detection & clean shutdown
 */
public final class Lwjgl3WindowsRawKeyboardTest {
    private static final int RAWINPUTDEVICE_SIZE = 16;
    private static final int RIDEV_REMOVE = 0x00000001;

    public static void main(String[] args) {
        if (!System.getProperty("os.name", "").startsWith("Windows")) {
            System.out.println("Lwjgl3WindowsRawKeyboardTest skipped (non-Windows)");
            return;
        }
        runDefaultOptOutPhase();
        runOptInLifecycleConcurrencyAndActiveTakeoverPhase();
        check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                "Zero lingering OS raw keyboard registrations after all phases");
        System.out.println("Lwjgl3WindowsRawKeyboardTest passed (opt-in default off, dynamic RIDEV_INPUTSINK/async RIDEV_REMOVE lifecycle, deadlock-free concurrency stress, active takeover fallback preserving external owner, held-key handoff parity)");
    }

    private static void runDefaultOptOutPhase() {
        System.clearProperty(WindowsRawKeyboard.ENABLED_PROPERTY);
        runWindowedTest("Phase 2C Raw Keyboard Default-Off", input -> {
            check(KeyboardQueueTestSupport.getWindowsRawKeyboard(input) == null,
                    "Default opt-in OFF must not create WindowsRawKeyboard");
            check(!input.isRawKeyboardActive(), "Raw keyboard inactive by default");
            check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                    "OS must have 0 raw keyboard devices registered when opt-in is off");
        });
    }

    private static void runOptInLifecycleConcurrencyAndActiveTakeoverPhase() {
        System.setProperty(WindowsRawKeyboard.ENABLED_PROPERTY, "true");
        try {
            runWindowedTest("Phase 2C Raw Keyboard Lifecycle", input -> {
                long glfwHandle = ((Lwjgl3Graphics) Gdx.graphics).getWindow().getWindowHandle();
                WindowsRawKeyboard raw = KeyboardQueueTestSupport.getWindowsRawKeyboard(input);
                check(raw != null && raw.isAvailable(), "Opt-in ON initializes WindowsRawKeyboard");
                check(raw.awaitSync(2000), "Initial sync completes");
                check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                        "No registration before gameplay lane keys are assigned");

                // Assign lane keys + ensure active focus
                int[] lanes = new int[]{Keys.Z, Keys.S, Keys.X, Keys.D};
                KeyboardQueueTestSupport.windowActivity(input, true, false);
                input.configureKeyboardEvents(lanes);
                check(raw.awaitSync(2000), "Activation sync completes");
                check(input.isRawKeyboardActive(), "Raw keyboard active once focused and assigned");
                check(raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 1,
                        "OS reports exactly 1 registered raw keyboard device while active");

                // Legacy GLFW queue must NOT overflow even after 200 synthetic GLFW presses while raw owns lanes
                var keyCb = GLFW.glfwSetKeyCallback(glfwHandle, null);
                GLFW.glfwSetKeyCallback(glfwHandle, keyCb);
                for (int i = 0; i < 200; i++) {
                    keyCb.invoke(glfwHandle, GLFW.GLFW_KEY_Z, 0x2C, GLFW.GLFW_PRESS, 0);
                    keyCb.invoke(glfwHandle, GLFW.GLFW_KEY_Z, 0x2C, GLFW.GLFW_RELEASE, 0);
                }
                input.update();
                check(!input.getKeyboardEvents().isOverflowed(),
                        "Legacy KeyboardEventQueue stays empty and never overflows while raw owns lanes");

                // Focus loss -> synchronous enqueue cutoff + async RIDEV_REMOVE
                KeyboardQueueTestSupport.windowActivity(input, false, false);
                check(raw.awaitSync(2000), "Focus-loss async sync completes");
                check(!raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                        "Focus loss unregisters (0x01, 0x06) from OS after async sync");

                // Focus regain -> re-register
                KeyboardQueueTestSupport.windowActivity(input, true, false);
                check(raw.awaitSync(2000), "Focus-regain sync completes");
                check(raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 1,
                        "Focus regain re-registers (0x01, 0x06)");

                // Minimize -> async RIDEV_REMOVE
                KeyboardQueueTestSupport.windowActivity(input, true, true);
                check(raw.awaitSync(2000), "Minimize async sync completes");
                check(!raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                        "Minimize unregisters (0x01, 0x06) from OS after async sync");

                // Restore -> re-register
                KeyboardQueueTestSupport.windowActivity(input, true, false);
                check(raw.awaitSync(2000), "Restore sync completes");
                check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 1, "Restore re-registers");

                // Overlay open -> async RIDEV_REMOVE
                KeyboardQueueTestSupport.setOverlayActive(input, true);
                check(raw.awaitSync(2000), "Overlay-open async sync completes");
                check(!raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                        "Overlay open unregisters (0x01, 0x06) from OS after async sync");

                // Overlay close -> re-register
                KeyboardQueueTestSupport.setOverlayActive(input, false);
                check(raw.awaitSync(2000), "Overlay-close sync completes");
                check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 1, "Overlay close re-registers");

                // Text/IME mode (empty assignments) -> async RIDEV_REMOVE
                input.configureKeyboardEvents(new int[0]);
                check(raw.awaitSync(2000), "Textmode-enter async sync completes");
                check(!raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                        "Text/IME mode unregisters (0x01, 0x06) from OS after async sync");

                // Exit text/IME mode -> re-register
                input.configureKeyboardEvents(lanes);
                check(raw.awaitSync(2000), "Textmode-exit sync completes");
                check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 1, "Text/IME exit re-registers");

                // windowHandleChanged -> re-registers cleanly
                input.windowHandleChanged(glfwHandle);
                check(raw.awaitSync(2000), "windowHandleChanged sync completes");
                check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 1,
                        "windowHandleChanged retains single clean registration");

                // Codex P1 #1 regression: concurrent config/activity/clear/sync stress must NEVER deadlock
                runConcurrencyDeadlockStress(raw, lanes);
                raw.configureAssignments(lanes, null);
                raw.updateActivity(true, false, null);
                check(raw.awaitSync(2000), "Post-stress reactivation sync completes");
                check(raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 1,
                        "Clean active state restored after concurrency stress");

                // Codex P1 #2 regression: ACTIVE external takeover (WITHOUT deactivating Raw Input first!)
                // Hold S in GLFW before takeover to verify held-key handoff parity (no duplicate DOWN / no lost UP).
                keyCb.invoke(glfwHandle, GLFW.GLFW_KEY_S, 0x1F, GLFW.GLFW_PRESS, 0);
                input.update();
                check(raw.isRegisteredForTest() && input.isRawKeyboardActive(),
                        "Raw keyboard remains ACTIVE right before external takeover");

                long gameHwnd = GLFWNativeWin32.glfwGetWin32Window(glfwHandle);
                check(registerExternalRawKeyboard(gameHwnd),
                        "External component takes over (0x01, 0x06) on gameHwnd while Raw Input is ACTIVE");
                try {
                    // Startup conflict check must also refuse a fresh instance cleanly
                    WindowsRawKeyboard blocked = WindowsRawKeyboard.create(glfwHandle, input::getGdxKeyCode);
                    check(blocked == null, "Startup conflict check refuses duplicate (0x01, 0x06) cleanly");

                    // Ownership check detects active takeover immediately; update() closes Raw and falls back to GLFW
                    check(!raw.verifyOwnershipNow(), "verifyOwnershipNow detects active external takeover");
                    check(!raw.isAvailable(), "Active takeover marks WindowsRawKeyboard unavailable");
                    input.update();
                    check(!input.isRawKeyboardActive(),
                            "PollingLwjgl3Input falls back to legacy GLFW KeyboardEventQueue after active takeover");

                    // CRITICAL (Codex P1 #2): Raw cleanup/close MUST NOT unregister the external owner!
                    check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 1,
                            "External owner's (0x01, 0x06) registration preserved after Raw fallback & close");

                    // Held-key handoff parity: S was already held -> current=true produces NO duplicate DOWN,
                    // and physical GLFW release delivers clean UP!
                    check(input.getKeyboardEvents().pollReady(Keys.S, true, 1000L, Long.MIN_VALUE, 0) == -1,
                            "Already-held S emits NO duplicate DOWN after Raw->GLFW fallback");
                    keyCb.invoke(glfwHandle, GLFW.GLFW_KEY_S, 0x1F, GLFW.GLFW_RELEASE, 0);
                    input.update();
                    check(input.getKeyboardEvents().pollReady(Keys.S, true, 1100L, Long.MIN_VALUE, 0) == 0,
                            "Already-held S delivers clean UP after Raw->GLFW fallback");

                    // Fresh press on Z also works on legacy GLFW after fallback
                    keyCb.invoke(glfwHandle, GLFW.GLFW_KEY_Z, 0x2C, GLFW.GLFW_PRESS, 0);
                    input.update();
                    check(input.getKeyboardEvents().pollReady(Keys.Z, false, 1200L, Long.MIN_VALUE, 0) == 1,
                            "Legacy KeyboardEventQueue delivers fresh Z press after active takeover fallback");
                    keyCb.invoke(glfwHandle, GLFW.GLFW_KEY_Z, 0x2C, GLFW.GLFW_RELEASE, 0);
                    input.update();
                } finally {
                    unregisterExternalRawKeyboard();
                }
            });
        } finally {
            System.clearProperty(WindowsRawKeyboard.ENABLED_PROPERTY);
        }
    }

    private static void runConcurrencyDeadlockStress(WindowsRawKeyboard raw, int[] lanes) throws Exception {
        int[] empty = new int[0];
        AtomicBoolean stop = new AtomicBoolean();
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(3);

        Thread tConfig = new Thread(() -> {
            started.countDown();
            try {
                for (int i = 0; i < 200 && !stop.get(); i++) {
                    raw.configureAssignments((i & 1) == 0 ? lanes : empty, null);
                    raw.clearPending();
                }
            } catch (Throwable t) {
                error.compareAndSet(null, t);
            }
        }, "raw-stress-config");

        Thread tActivity = new Thread(() -> {
            started.countDown();
            try {
                for (int i = 0; i < 200 && !stop.get(); i++) {
                    raw.updateActivity((i & 1) == 0, (i & 2) != 0, null);
                    raw.resetSuppressHeld(null);
                }
            } catch (Throwable t) {
                error.compareAndSet(null, t);
            }
        }, "raw-stress-activity");

        Thread tAwait = new Thread(() -> {
            started.countDown();
            try {
                for (int i = 0; i < 80 && !stop.get(); i++) {
                    raw.awaitSync(200);
                }
            } catch (Throwable t) {
                error.compareAndSet(null, t);
            }
        }, "raw-stress-await");

        tConfig.start();
        tActivity.start();
        tAwait.start();
        check(started.await(2, TimeUnit.SECONDS), "Stress threads started");

        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while ((tConfig.isAlive() || tActivity.isAlive() || tAwait.isAlive()) && System.nanoTime() < deadline) {
            long[] deadlocked = mx.findDeadlockedThreads();
            if (deadlocked != null && deadlocked.length > 0) {
                stop.set(true);
                throw new AssertionError("Deadlock detected during WindowsRawKeyboard stress test!");
            }
            Thread.sleep(10);
        }
        stop.set(true);
        tConfig.join(2000);
        tActivity.join(2000);
        tAwait.join(2000);
        check(!tConfig.isAlive() && !tActivity.isAlive() && !tAwait.isAlive(),
                "All concurrency stress threads finished cleanly without deadlock");
        check(error.get() == null, "Zero errors during concurrency stress: " + error.get());
        check(mx.findDeadlockedThreads() == null, "No deadlocked threads after stress");
    }

    private interface TestBody {
        void run(PollingLwjgl3Input input) throws Exception;
    }

    private static void runWindowedTest(String title, TestBody body) {
        var config = new Lwjgl3ApplicationConfiguration();
        config.setTitle(title);
        config.setWindowedMode(240, 180);
        config.disableAudio(true);
        config.setForegroundFPS(60);
        new Lwjgl3Application(new ApplicationAdapter() {
            int frames;
            @Override public void render() {
                if (++frames != 5) return;
                try {
                    body.run((PollingLwjgl3Input) Gdx.input);
                } catch (Throwable t) {
                    throw new AssertionError(t);
                } finally {
                    Gdx.app.exit();
                }
            }
        }, config) {
            @Override public Lwjgl3Input createInput(Lwjgl3Window window) {
                return KeyboardQueueTestSupport.windowsKeyboardInput(window);
            }
        };
    }

    private static boolean registerExternalRawKeyboard(long targetHwnd) {
        long fnRegister = User32.getLibrary().getFunctionAddress("RegisterRawInputDevices");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer buf = stack.calloc(RAWINPUTDEVICE_SIZE).order(ByteOrder.nativeOrder());
            buf.putShort(0, (short) 0x01);
            buf.putShort(2, (short) 0x06);
            buf.putInt(4, 0); // foreground on gameHwnd
            buf.putLong(8, targetHwnd);
            return JNI.callPI(MemoryUtil.memAddress(buf), 1, RAWINPUTDEVICE_SIZE, fnRegister) != 0;
        }
    }

    private static void unregisterExternalRawKeyboard() {
        long fnRegister = User32.getLibrary().getFunctionAddress("RegisterRawInputDevices");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer buf = stack.calloc(RAWINPUTDEVICE_SIZE).order(ByteOrder.nativeOrder());
            buf.putShort(0, (short) 0x01);
            buf.putShort(2, (short) 0x06);
            buf.putInt(4, RIDEV_REMOVE);
            buf.putLong(8, 0L);
            JNI.callPI(MemoryUtil.memAddress(buf), 1, RAWINPUTDEVICE_SIZE, fnRegister);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
