package bms.player.beatoraja.input;

import bms.player.beatoraja.input.mouse.MouseMotionQueue;
import bms.player.beatoraja.input.mouse.MouseScratchGeometry;
import bms.player.beatoraja.input.mouse.MouseScratchPosition;

import bms.player.beatoraja.input.keyboard.KeyboardEventQueue;
import bms.player.beatoraja.input.keyboard.KeyboardTimingTrace;
import bms.player.beatoraja.input.keyboard.RawKeyboardQueue;
import bms.player.beatoraja.input.keyboard.WindowsKeyboardMapping;
import bms.player.beatoraja.input.keyboard.WindowsRawKeyboard;

import java.util.concurrent.atomic.AtomicIntegerArray;

import com.badlogic.gdx.backends.lwjgl3.DefaultLwjgl3Input;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Window;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Graphics;
import com.badlogic.gdx.Gdx;
import bms.player.beatoraja.FramePacingDiagnostics;
import bms.player.beatoraja.GlfwWindowSupport;
import org.lwjgl.glfw.GLFW;

/** Publishes GLFW input to the polling thread without calling GLFW from that thread. */
public final class PollingLwjgl3Input extends DefaultLwjgl3Input {
    private final Thread owner = Thread.currentThread();
    private final FramePacingDiagnostics frameDiagnostics;
    private final Lwjgl3Window window;
    private final AtomicIntegerArray keys = new AtomicIntegerArray(pressedKeys.length);
    private final AtomicIntegerArray buttons = new AtomicIntegerArray(5);
    private volatile int pressedCount;
    private volatile int x, y;
    private final MouseDeltas scratch = new MouseDeltas();
    private volatile boolean scratchEnabled;
    private volatile boolean windowInputActive = true;
    private boolean focused;
    private boolean iconified;
    private final boolean[] suppressedKeys = new boolean[256];
    private volatile java.util.function.Consumer<Boolean> activityListener;
    private final InputDiagnostics diagnostics = InputDiagnostics.createIfEnabled();
    private Lwjgl3InputCallbacks callbacks;
    private static final int[] EMPTY_KEYBOARD_ASSIGNMENTS = new int[0];
    private final KeyboardTimingTrace keyboardTrace;
    private final KeyboardEventQueue keyboardEvents;
    private volatile WindowsRawKeyboard rawKeyboard;
    private volatile RawKeyboardQueue testRawKeyboardQueue;
    private int[] assignedKeyboardKeys = EMPTY_KEYBOARD_ASSIGNMENTS;
    private volatile boolean rawKeyboardBound;
    private boolean overflowReported;
    private boolean scratchOverflowReported;
    private final WindowDiagnostics windowDiagnostics = WindowDiagnostics.createIfEnabled();
    private final MouseScratchGeometry scratchGeometry = new MouseScratchGeometry();
    private final MouseScratchPosition scratchPosition = new MouseScratchPosition();
    private final boolean windowPositionSupported;
    private final boolean windowsKeyboard;
    private boolean captureUnavailable;
    private final int[] scratchWindowX = new int[1], scratchWindowY = new int[1];
    private final float[] scratchScaleX = new float[1], scratchScaleY = new float[1];

    public PollingLwjgl3Input(Lwjgl3Window window) {
        this(window, null);
    }

    public PollingLwjgl3Input(Lwjgl3Window window, FramePacingDiagnostics frameDiagnostics) {
        this(window, frameDiagnostics, GlfwWindowSupport.hasWindowPosition());
    }

    PollingLwjgl3Input(Lwjgl3Window window, FramePacingDiagnostics frameDiagnostics, boolean windowPositionSupported) {
        this(window, frameDiagnostics, windowPositionSupported, System.getProperty("os.name", "").startsWith("Windows"));
    }

    PollingLwjgl3Input(Lwjgl3Window window, FramePacingDiagnostics frameDiagnostics, boolean windowPositionSupported,
            boolean windowsKeyboard) {
        super(window);
        this.frameDiagnostics = frameDiagnostics;
        this.window = window;
        this.windowPositionSupported = windowPositionSupported;
        this.windowsKeyboard = windowsKeyboard;
        keyboardTrace = KeyboardTimingTrace.createIfEnabled(windowsKeyboard);
        keyboardEvents = new KeyboardEventQueue(diagnostics != null, keyboardTrace != null);
        long handle = window.getWindowHandle();
        focused = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE;
        iconified = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_ICONIFIED) == GLFW.GLFW_TRUE;
        windowInputActive = focused && !iconified;
        callbacks = new Lwjgl3InputCallbacks(window.getWindowHandle(), this, diagnostics);
        rawKeyboard = WindowsRawKeyboard.createIfEnabled(windowsKeyboard, handle, this::getGdxKeyCode);
        if (rawKeyboard != null) {
            rawKeyboard.updateActivity(windowInputActive, overlayActive, null);
        }
    }

    @Override public void update() {
        long started = frameDiagnostics != null ? System.nanoTime() : 0;
        if (callbacks != null && callbacks.attachWindowCallbacks()) {
            // Fullscreen can acquire focus before libGDX installs its window callbacks.
            long handle = window.getWindowHandle();
            windowActivity(GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE,
                    GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_ICONIFIED) == GLFW.GLFW_TRUE);
        }
        super.update();
        if (rawKeyboardBound) {
            WindowsRawKeyboard raw = rawKeyboard;
            if (raw == null || !raw.isAvailable() || !raw.verifyOwnershipIfDue(System.nanoTime())) {
                fallbackToLegacyKeyboard();
            }
        }
        if (windowDiagnostics != null) windowDiagnostics.sample();
        if ((keyboardEvents.isOverflowed()
                || (rawKeyboard != null && rawKeyboard.isOverflowed())
                || (testRawKeyboardQueue != null && testRawKeyboardQueue.isOverflowed())) && !overflowReported) {
            overflowReported = true;
            java.util.logging.Logger.getGlobal().severe("Keyboard event queue overflow; stopping to avoid lost releases or invalid scores");
            Gdx.app.exit();
        }
        if (diagnostics == null) publishState();
        else synchronized (diagnostics) {
            publishState();
            diagnostics.publish(keys, buttons, focused, System.nanoTime());
        }
        if (frameDiagnostics != null) frameDiagnostics.inputUpdated(started, System.nanoTime());
    }

    private void publishState() {
        int count = 0;
        boolean focused = windowInputActive && !overlayActive;
        for (int i = 0; i < keys.length(); i++) {
            if (!super.isKeyPressed(i)) suppressedKeys[i] = false;
            int pressed = focused && !suppressedKeys[i] && super.isKeyPressed(i) ? 1 : 0;
            keys.set(i, pressed);
            count += pressed;
        }
        pressedCount = count;
        for (int i = 0; i < buttons.length(); i++) buttons.set(i, focused && super.isButtonPressed(i) ? 1 : 0);
        keyboardEvents.publish(focused, keys);
        x = super.getX();
        y = super.getY();
        boolean deliver = false;
        boolean drawable = Gdx.graphics.getWidth() > 0 && Gdx.graphics.getHeight() > 0
                && Gdx.graphics.getBackBufferWidth() > 0 && Gdx.graphics.getBackBufferHeight() > 0;
        boolean scratchActive = scratchEnabled && !overlayActive && !liveMenuActive;
        if (scratchActive) {
            long handle = window.getWindowHandle();
            if (windowPositionSupported) GLFW.glfwGetWindowPos(handle, scratchWindowX, scratchWindowY);
            GLFW.glfwGetWindowContentScale(handle, scratchScaleX, scratchScaleY);
            boolean iconified = GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_ICONIFIED) != 0;
            drawable &= !iconified;
            deliver = scratchGeometry.sample(handle, GLFW.glfwGetWindowMonitor(handle),
                    Gdx.graphics.getWidth(), Gdx.graphics.getHeight(),
                    Gdx.graphics.getBackBufferWidth(), Gdx.graphics.getBackBufferHeight(),
                    scratchWindowX[0], scratchWindowY[0], scratchScaleX[0], scratchScaleY[0], focused, iconified);
        }
        boolean sample = scratchActive && focused && drawable;
        if (sample) scratchPosition.sample(windowPositionSupported || super.isCursorCatched(), deliver,
                x, y, Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
        else scratchPosition.invalidate();
        if (diagnostics != null) diagnostics.mouseScratch().sample(scratchEnabled, focused, x, y,
                ((Lwjgl3Graphics) Gdx.graphics).getLogicalWidth(), ((Lwjgl3Graphics) Gdx.graphics).getLogicalHeight(),
                Gdx.graphics.getWidth(), Gdx.graphics.getHeight(), Gdx.graphics.getBackBufferWidth(),
                Gdx.graphics.getBackBufferHeight(), System.nanoTime(), scratchPosition.delivered(),
                scratchPosition.dx(), scratchPosition.dy());
        if (sample) {
            int centerX = Gdx.graphics.getWidth() / 2;
            int centerY = Gdx.graphics.getHeight() / 2;
            // Already queued samples are real pre-transition movement; do not clear or reinterpret them.
            if (scratchPosition.delivered()) scratch.add(scratchPosition.dx(), scratchPosition.dy());
            checkMouseScratchOverflow();
            if (scratchPosition.delivered() && diagnostics != null) diagnostics.scratchPublished(scratchPosition.dx(), scratchPosition.dy(), System.nanoTime());
            if (scratchPosition.recenter()) {
                if (diagnostics != null) diagnostics.mouseScratch().warp(centerX, centerY);
                // GLFW_CURSOR_DISABLED changes only virtual position, including on Wayland.
                super.setCursorPosition(centerX, centerY);
                x = centerX;
                y = centerY;
            }
        }
    }

    public boolean isWindowInputActive() { return windowInputActive; }
    /** MainController captures immediately for continuous Wayland scratch during play, not in text/config UIs. */
    public boolean requiresMouseScratchCapture() { return !windowPositionSupported && scratchEnabled && !captureUnavailable && !liveMenuActive; }

    @Override public void setCursorCatched(boolean catched) {
        if ((!windowPositionSupported && captureUnavailable && catched) || super.isCursorCatched() == catched) return;
        invalidateMouseScratchCenter();
        try {
            if (windowPositionSupported || !catched) { super.setCursorCatched(catched); return; }
            // GLFW's requested mode is not proof that the compositor supports pointer locking.
            boolean[] refused = {false};
            var previous = GLFW.glfwSetErrorCallback(null);
            org.lwjgl.glfw.GLFWErrorCallback observer = null;
            try {
                observer = org.lwjgl.glfw.GLFWErrorCallback.create((error, message) -> {
                    if (error == GLFW.GLFW_FEATURE_UNAVAILABLE || error == GLFW.GLFW_FEATURE_UNIMPLEMENTED
                            || error == GLFW.GLFW_PLATFORM_ERROR) refused[0] = true;
                    if (previous != null) previous.invoke(error, message);
                });
                GLFW.glfwSetErrorCallback(observer);
                super.setCursorCatched(true);
            } finally {
                GLFW.glfwSetErrorCallback(previous);
                if (observer != null) observer.free();
            }
            if (refused[0]) {
                captureUnavailable = true;
                super.setCursorCatched(false);
                java.util.logging.Logger.getGlobal().warning("Wayland cursor capture unavailable; using bounded cursor movement without warping");
            }
        } finally { invalidateMouseScratchCenter(); }
    }

    synchronized void setActivityListener(java.util.function.Consumer<Boolean> listener) { activityListener = listener; }
    synchronized void clearActivityListener(java.util.function.Consumer<Boolean> listener) {
        if (activityListener == listener) activityListener = null;
    }

    /** Called on the GLFW owner thread, including loss/regain within one event-loop iteration. */
    void windowActivity(boolean focused, boolean minimized) {
        this.focused = focused;
        iconified = minimized;
        boolean active = focused && !minimized;
        if (active == windowInputActive) return;
        windowInputActive = active;
        if (callbacks != null) callbacks.clearKeyboardMessage();
        for (int i = 0; i < keys.length(); i++) {
            suppressedKeys[i] = super.isKeyPressed(i);
            keys.set(i, 0);
        }
        for (int i = 0; i < buttons.length(); i++) buttons.set(i, 0);
        pressedCount = 0;
        keyboardEvents.reset(keys);
        if (rawKeyboard != null) {
            rawKeyboard.updateActivity(active, overlayActive, snapshotGlfwHeldKeys());
        }
        resetMouseScratchDeltas();
        invalidateMouseScratchCenter();
        var listener = activityListener;
        if (listener != null) listener.accept(active);
    }

    void windowFocus(boolean focused) { windowActivity(focused, iconified); }
    void windowIconified(boolean minimized) { windowActivity(focused, minimized); }

    void keyboardEdge(int key, boolean down, long time) {
        keyboardEdge(key, down, time, null);
    }

    void keyboardEdge(int key, boolean down, long time, KeyboardTimingTrace.Edge trace) {
        if (key < 0 || key >= suppressedKeys.length) return;
        if (!down) suppressedKeys[key] = false;
        boolean accepted = windowInputActive && !overlayActive && !suppressedKeys[key];
        if (bms.player.beatoraja.input.keyboard.WindowsConversionKeyDiagnostics.enabledFor(key))
            bms.player.beatoraja.input.keyboard.WindowsConversionKeyDiagnostics.log("fifo", key,
                "down=" + down + ", accepted=" + accepted + ", active=" + windowInputActive
                        + ", overlay=" + overlayActive + ", heldSuppressed=" + suppressedKeys[key]);
        if (accepted) keyboardEvents.offer(key, down, time, trace);
    }

    KeyboardTimingTrace keyboardTrace() { return keyboardTrace; }

    @Override public boolean isKeyPressed(int key) {
        if (Thread.currentThread() == owner) return super.isKeyPressed(key);
        if (diagnostics == null || key < 0 || key >= keys.length())
            return key == -1 ? pressedCount > 0 : key >= 0 && key < keys.length() && keys.get(key) != 0;
        synchronized (diagnostics) {
            boolean down = keys.get(key) != 0;
            diagnostics.read(key, down, System.nanoTime());
            return down;
        }
    }

    @Override public boolean isButtonPressed(int button) {
        if (Thread.currentThread() == owner) return super.isButtonPressed(button);
        if (diagnostics == null || button < 0 || button >= buttons.length())
            return button >= 0 && button < buttons.length() && buttons.get(button) != 0;
        synchronized (diagnostics) {
            boolean down = buttons.get(button) != 0;
            diagnostics.read(InputDiagnostics.KEY_COUNT + button, down, System.nanoTime());
            return down;
        }
    }

    @Override public int getX() { return Thread.currentThread() == owner ? super.getX() : x; }
    @Override public int getY() { return Thread.currentThread() == owner ? super.getY() : y; }

    private boolean overlayActive;
    private volatile boolean liveMenuActive;

    void setOverlayActive(boolean active) {
        overlayActive = active;
        resetBindingInputInternal(false);
        if (rawKeyboard != null) {
            rawKeyboard.updateActivity(windowInputActive, overlayActive, snapshotGlfwHeldKeysIfOwner());
        }
    }

    /**
     * Non-disruptive live-play menu flag: keeps cursor unlocked and pauses mouse-scratch
     * recentering without touching {@code keys[]}, {@code suppressedKeys[]}, {@code keyboardEvents},
     * or {@code rawKeyboard}.
     */
    public void setLiveMenuActive(boolean active) {
        if (liveMenuActive == active) return;
        liveMenuActive = active;
        invalidateMouseScratchCenter();
    }

    public boolean isLiveMenuActive() {
        return liveMenuActive;
    }

    void resetBindingInput() {
        resetBindingInputInternal(true);
    }

    private void resetBindingInputInternal(boolean syncRaw) {
        for (int i = 0; i < keys.length(); i++) {
            suppressedKeys[i] = super.isKeyPressed(i);
            keys.set(i, 0);
        }
        pressedCount = 0;
        invalidateMouseScratchCenter();
        resetMouseScratchDeltas();
        if (syncRaw && rawKeyboard != null) {
            rawKeyboard.resetSuppressHeld(snapshotGlfwHeldKeysIfOwner());
        }
    }

    public void setMouseScratchEnabled(boolean enabled) {
        scratchEnabled = enabled;
        invalidateMouseScratchCenter();
        resetMouseScratchDeltas();
    }

    /** No GLFW calls, queue clearing, algorithm reset or judgment events. Safe for configuration callers. */
    public void invalidateMouseScratchCenter() {
        if (scratchGeometry != null) scratchGeometry.invalidate();
    }

    public void resetMouseScratchDeltas() {
        if (diagnostics == null) scratch.clear();
        else synchronized (diagnostics) {
            scratch.clear();
            diagnostics.resetScratch();
            diagnostics.mouseScratch().reset();
        }
    }

    public void consumeMouseScratchDeltas(MouseMotionQueue.Batch batch) {
        if (diagnostics == null) scratch.drain(batch);
        else synchronized (diagnostics) {
            scratch.drain(batch);
            diagnostics.scratchConsumed(System.nanoTime());
            diagnostics.mouseScratch().consumedQueue(batch, System.nanoTime());
        }
        checkMouseScratchOverflow();
    }

    public boolean isMouseScratchBatchCurrent(MouseMotionQueue.Batch batch) { return scratch.isCurrent(batch); }

    private synchronized void checkMouseScratchOverflow() {
        if (scratch.isOverflowed() && !scratchOverflowReported) {
            scratchOverflowReported = true;
            java.util.logging.Logger.getGlobal().severe("Mouse scratch motion queue overflow; stopping to avoid invalid scores");
            if (Gdx.app != null) Gdx.app.exit();
        }
    }

    /** Legacy aggregate diagnostic probe; gameplay must consume the FIFO batch instead. */
    public long consumeMouseScratchDelta() {
        if (diagnostics == null) return scratch.drain();
        synchronized (diagnostics) {
            long delta = scratch.drain();
            diagnostics.scratchConsumed(System.nanoTime());
            diagnostics.mouseScratch().consumed((int) (delta >> 32), (int) delta, System.nanoTime());
            return delta;
        }
    }

    public InputDiagnostics getDiagnostics() { return diagnostics; }
    boolean usesWindowsKeyboard() { return windowsKeyboard; }
    int resolveKeyboardKey(int key, int scancode) { return WindowsKeyboardMapping.resolveImeFallback(windowsKeyboard, key, scancode); }

    @Override public int getGdxKeyCode(int key) {
        if (windowsKeyboard && key < GLFW.GLFW_KEY_UNKNOWN) return WindowsKeyboardMapping.conversionKey(key);
        return super.getGdxKeyCode(key);
    }

    public void suppressHeldConversionKeys() {
        if (!windowsKeyboard) return;
        suppressHeldConversionKey(WindowsKeyboardMapping.NONCONVERT);
        suppressHeldConversionKey(WindowsKeyboardMapping.CONVERT);
    }

    private void suppressHeldConversionKey(int key) {
        if (super.isKeyPressed(key)) {
            bms.player.beatoraja.input.keyboard.WindowsConversionKeyDiagnostics.log("ime-exit", key,
                    "heldSuppressed=true");
            suppressedKeys[key] = true;
            keys.set(key, 0);
        }
    }
    public String keyName(int key) { return WindowsKeyboardMapping.keyName(windowsKeyboard, key); }
    public FramePacingDiagnostics getFrameDiagnostics() { return frameDiagnostics; }
    public KeyboardEventQueue getKeyboardEvents() { return keyboardEvents; }
    public KeyboardTimingTrace getKeyboardTrace() { return keyboardTrace; }

    public RawKeyboardQueue getActiveRawKeyboardQueue() {
        RawKeyboardQueue testQueue = testRawKeyboardQueue;
        if (testQueue != null) return testQueue;
        WindowsRawKeyboard raw = rawKeyboard;
        return raw != null && rawKeyboardBound && raw.isAvailable() ? raw.getQueue() : null;
    }

    public boolean isRawKeyboardActive() {
        return getActiveRawKeyboardQueue() != null;
    }

    void setTestRawKeyboardQueue(RawKeyboardQueue queue) {
        testRawKeyboardQueue = queue;
        if (queue != null) {
            keyboardEvents.configure(EMPTY_KEYBOARD_ASSIGNMENTS, keys);
            queue.configureNow(assignedKeyboardKeys);
        } else {
            keyboardEvents.configure(assignedKeyboardKeys, keys);
        }
    }

    WindowsRawKeyboard getWindowsRawKeyboardForTest() { return rawKeyboard; }

    public void configureKeyboardEvents(int[] assignments) {
        assignedKeyboardKeys = assignments == null ? EMPTY_KEYBOARD_ASSIGNMENTS : assignments.clone();
        if (testRawKeyboardQueue != null) {
            keyboardEvents.configure(EMPTY_KEYBOARD_ASSIGNMENTS, keys);
            testRawKeyboardQueue.configureNow(assignedKeyboardKeys);
            return;
        }
        if (rawKeyboard != null && rawKeyboard.isAvailable()) {
            if (!rawKeyboardBound) {
                rawKeyboardBound = true;
                keyboardEvents.configure(EMPTY_KEYBOARD_ASSIGNMENTS, keys);
            }
            rawKeyboard.configureAssignments(assignedKeyboardKeys, snapshotGlfwHeldKeysIfOwner());
        } else {
            rawKeyboardBound = false;
            keyboardEvents.configure(assignedKeyboardKeys, keys);
        }
    }

    public void resetKeyboardEvents() {
        if (testRawKeyboardQueue != null) {
            testRawKeyboardQueue.clearPendingNow();
            return;
        }
        if (rawKeyboard != null && rawKeyboardBound && rawKeyboard.isAvailable()) {
            rawKeyboard.clearPending();
        } else {
            keyboardEvents.reset(keys);
        }
    }

    private void fallbackToLegacyKeyboard() {
        rawKeyboardBound = false;
        WindowsRawKeyboard failed = rawKeyboard;
        rawKeyboard = null;
        if (failed != null) {
            failed.close();
        }
        keyboardEvents.configure(assignedKeyboardKeys, keys);
    }

    private boolean[] snapshotGlfwHeldKeys() {
        boolean[] held = new boolean[keys.length()];
        for (int i = 0; i < held.length; i++) {
            held[i] = super.isKeyPressed(i);
        }
        return held;
    }

    private boolean[] snapshotGlfwHeldKeysIfOwner() {
        if (Thread.currentThread() == owner) return snapshotGlfwHeldKeys();
        boolean[] held = new boolean[keys.length()];
        for (int i = 0; i < held.length; i++) {
            held[i] = keys.get(i) != 0;
        }
        return held;
    }

    @Override public void windowHandleChanged(long handle) {
        // Called by the superclass constructor before our fields are initialized.
        if (callbacks != null) {
            callbacks.close(callbacks.handle == handle);
            callbacks = null;
        }
        super.windowHandleChanged(handle);
        captureUnavailable = false;
        if (scratch != null) resetMouseScratchDeltas();
        invalidateMouseScratchCenter();
        if (diagnostics != null) diagnostics.mouseScratch().resetCallbacks();
        if (keyboardEvents != null) callbacks = new Lwjgl3InputCallbacks(handle, this, diagnostics);
        if (rawKeyboard != null) rawKeyboard.updateWindowHandle(handle, snapshotGlfwHeldKeysIfOwner());
    }

    @Override public void dispose() {
        try {
            activityListener = null;
            resetMouseScratchDeltas();
            if (rawKeyboard != null) {
                rawKeyboard.close();
                rawKeyboard = null;
                rawKeyboardBound = false;
            }
            if (callbacks != null) {
                callbacks.close(true);
                callbacks = null;
            }
        } finally {
            if (diagnostics != null) diagnostics.close();
            if (keyboardTrace != null) keyboardTrace.close();
            super.dispose();
        }
    }

    /** Compatibility name for existing aggregate probes and test fixtures. */
    public static final class MouseDeltas extends MouseMotionQueue { }
}
