package bms.player.beatoraja.input.keyboard;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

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
 * - Immediate RIDEV_REMOVE on focus loss, minimize, overlay, textmode (empty keys), and dispose
 * - Zero legacy KeyboardEventQueue overflow while Raw Input is active
 * - Startup & runtime per-process (0x01, 0x06) conflict detection + clean fallback to GLFW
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
        runOptInLifecycleAndConflictPhase();
        check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                "Zero lingering OS raw keyboard registrations after all phases");
        System.out.println("Lwjgl3WindowsRawKeyboardTest passed (opt-in default off, dynamic RIDEV_INPUTSINK/RIDEV_REMOVE lifecycle, conflict fallback, clean shutdown)");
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

    private static void runOptInLifecycleAndConflictPhase() {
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

                // Focus loss -> immediate RIDEV_REMOVE
                KeyboardQueueTestSupport.windowActivity(input, false, false);
                check(raw.awaitSync(2000), "Focus-loss sync completes");
                check(!raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                        "Focus loss immediately unregisters (0x01, 0x06) from OS");

                // Focus regain -> re-register
                KeyboardQueueTestSupport.windowActivity(input, true, false);
                check(raw.awaitSync(2000), "Focus-regain sync completes");
                check(raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 1,
                        "Focus regain re-registers (0x01, 0x06)");

                // Minimize -> immediate RIDEV_REMOVE
                KeyboardQueueTestSupport.windowActivity(input, true, true);
                check(raw.awaitSync(2000), "Minimize sync completes");
                check(!raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                        "Minimize immediately unregisters (0x01, 0x06) from OS");

                // Restore -> re-register
                KeyboardQueueTestSupport.windowActivity(input, true, false);
                check(raw.awaitSync(2000), "Restore sync completes");
                check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 1, "Restore re-registers");

                // Overlay open -> immediate RIDEV_REMOVE
                KeyboardQueueTestSupport.setOverlayActive(input, true);
                check(raw.awaitSync(2000), "Overlay-open sync completes");
                check(!raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                        "Overlay open immediately unregisters (0x01, 0x06) from OS");

                // Overlay close -> re-register
                KeyboardQueueTestSupport.setOverlayActive(input, false);
                check(raw.awaitSync(2000), "Overlay-close sync completes");
                check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 1, "Overlay close re-registers");

                // Text/IME mode (empty assignments) -> immediate RIDEV_REMOVE
                input.configureKeyboardEvents(new int[0]);
                check(raw.awaitSync(2000), "Textmode-enter sync completes");
                check(!raw.isRegisteredForTest() && WindowsRawKeyboard.countRegisteredRawKeyboards() == 0,
                        "Text/IME mode immediately unregisters (0x01, 0x06) from OS");

                // Exit text/IME mode -> re-register
                input.configureKeyboardEvents(lanes);
                check(raw.awaitSync(2000), "Textmode-exit sync completes");
                check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 1, "Text/IME exit re-registers");

                // windowHandleChanged -> re-registers cleanly
                input.windowHandleChanged(glfwHandle);
                check(raw.awaitSync(2000), "windowHandleChanged sync completes");
                check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 1,
                        "windowHandleChanged retains single clean registration");

                // Runtime conflict detection: deactivate, register (0x01, 0x06) externally on GLFW HWND, then reactivate
                KeyboardQueueTestSupport.windowActivity(input, false, false);
                check(raw.awaitSync(2000), "Deactivate before conflict test");
                check(WindowsRawKeyboard.countRegisteredRawKeyboards() == 0, "Unregistered before external claim");

                long gameHwnd = GLFWNativeWin32.glfwGetWin32Window(glfwHandle);
                check(registerExternalRawKeyboard(gameHwnd), "External (0x01, 0x06) claim on gameHwnd succeeds");
                try {
                    // Startup conflict check must also reject a fresh instance cleanly
                    WindowsRawKeyboard blocked = WindowsRawKeyboard.create(glfwHandle, input::getGdxKeyCode);
                    check(blocked == null, "Startup conflict check refuses duplicate (0x01, 0x06) cleanly");

                    // Reactivating existing instance must detect conflict and fall back to GLFW
                    KeyboardQueueTestSupport.windowActivity(input, true, false);
                    check(raw.awaitSync(2000), "Conflict reactivation sync completes");
                    check(!raw.isAvailable() && !raw.isRegisteredForTest(),
                            "Runtime conflict marks WindowsRawKeyboard unavailable");
                    input.update();
                    check(!input.isRawKeyboardActive(),
                            "PollingLwjgl3Input falls back to legacy GLFW KeyboardEventQueue on conflict");

                    // Verify legacy GLFW queue resumed accepting lane events after fallback
                    keyCb.invoke(glfwHandle, GLFW.GLFW_KEY_Z, 0x2C, GLFW.GLFW_PRESS, 0);
                    input.update();
                    check(input.getKeyboardEvents().pollReady(Keys.Z, false, 1000L, Long.MIN_VALUE, 0) == 1,
                            "Legacy KeyboardEventQueue delivers Z press after fallback");
                } finally {
                    unregisterExternalRawKeyboard();
                }
            });
        } finally {
            System.clearProperty(WindowsRawKeyboard.ENABLED_PROPERTY);
        }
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
