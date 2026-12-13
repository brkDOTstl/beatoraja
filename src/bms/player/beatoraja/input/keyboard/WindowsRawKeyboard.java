package bms.player.beatoraja.input.keyboard;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Pointer;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.system.windows.MSG;
import org.lwjgl.system.windows.User32;
import org.lwjgl.system.windows.WNDCLASSEX;
import org.lwjgl.system.windows.WinBase;
import org.lwjgl.system.windows.WindowProc;

/**
 * Optional, foreground-only Windows WM_INPUT (Raw Input) keyboard receiver running on a dedicated
 * message-only window thread (HWND_MESSAGE + GetMessageW, 0% idle CPU).
 *
 * Security & compatibility invariants:
 * - Strictly opt-in via -Dbeatoraja.windowsRawKeyboard=true (default false).
 * - Never sets RIDEV_NOLEGACY (menus, UI, shortcuts, IME/textmode, KeyConfiguration stay on GLFW).
 * - Registers RIDEV_INPUTSINK dynamically ONLY while focused, non-minimized, non-overlay, and
 *   having assigned gameplay lane keys (textmode empties assignments and immediately unregisters).
 * - Immediately calls RIDEV_REMOVE upon focus loss, minimize, overlay, textmode, handle change,
 *   or close, and verifies GetForegroundWindow() == gameHwnd before reading GetRawInputData.
 * - Verifies GetRegisteredRawInputDevices has no other HWND owning (0x01, 0x06) before registering;
 *   automatically falls back to GLFW KeyboardEventQueue on any conflict or Win32 failure.
 */
public final class WindowsRawKeyboard implements AutoCloseable {
    public static final String ENABLED_PROPERTY = "beatoraja.windowsRawKeyboard";

    private static final int WM_INPUT = User32.WM_INPUT;
    private static final int WM_APP_SYNC = User32.WM_APP + 1;
    private static final int WM_APP_CLOSE = User32.WM_APP + 2;

    private static final long HWND_MESSAGE = -3L;
    private static final short USAGE_PAGE_GENERIC = 0x01;
    private static final short USAGE_GENERIC_KEYBOARD = 0x06;
    private static final int RIDEV_REMOVE = 0x00000001;
    private static final int RIDEV_INPUTSINK = 0x00000100;
    private static final int RID_INPUT = 0x10000003;
    private static final int RIM_TYPEKEYBOARD = 1;
    private static final int MAPVK_VSC_TO_VK_EX = 3;

    // 64-bit Win32 struct sizes/offsets (enforced by Pointer.POINTER_SIZE == 8 check)
    private static final int RAWINPUTDEVICE_SIZE = 16;
    private static final int RAWINPUTHEADER_SIZE = 24;
    private static final int RAWINPUT_KEYBOARD_SIZE = 40;
    private static final int RAW_BUFFER_CAPACITY = 64;

    private static final AtomicInteger CLASS_SEQUENCE = new AtomicInteger();
    // Retain native WindowProc callback if worker thread fails to join on shutdown.
    private static final Set<WindowsRawKeyboard> RETAINED = new HashSet<>();

    private record ActiveState(long epoch, boolean active, long gameHwnd) {
        static final ActiveState INACTIVE = new ActiveState(0L, false, 0L);
    }

    private final RawKeyboardQueue queue = new RawKeyboardQueue();
    private final int[] scancodeToGdxKey;
    private final int[] scancodeToVk;
    private final String className;

    private final long fnRegisterRawInputDevices;
    private final long fnGetRawInputData;
    private final long fnGetRegisteredRawInputDevices;
    private final long fnGetForegroundWindow;
    private final long fnPostQuitMessage;

    private final Object stateLock = new Object();
    private final Object syncLock = new Object();
    private volatile ActiveState activeState = ActiveState.INACTIVE;
    private volatile boolean available = true;
    private volatile boolean closed;

    // Desired state guarded by stateLock
    private long desiredGameHwnd;
    private boolean desiredWindowActive;
    private boolean desiredOverlayActive;
    private boolean desiredHasAssignedKeys;
    private boolean[] pendingGlfwHeldSnapshot;
    private long requestedSyncGen;
    private long completedSyncGen;

    // Owned by worker thread after start
    private volatile long rawHwnd;
    private long hInstance;
    private boolean registered;
    private WindowProc windowProc;
    private final Thread workerThread;
    private final CountDownLatch readyLatch = new CountDownLatch(1);
    private volatile Throwable startupError;

    // Reusable off-heap buffers owned exclusively by worker thread
    private ByteBuffer rawBuffer;
    private ByteBuffer rawSizeBuffer;
    private ByteBuffer deviceBuffer;

    // Lightweight diagnostic counters (written by worker thread / read at close)
    private volatile long eventsDroppedInactive;
    private volatile long eventsDroppedForegroundMismatch;
    private volatile long registrations;
    private volatile long unregistrations;
    private volatile long conflicts;

    public static boolean isEnabledProperty() {
        return Boolean.getBoolean(ENABLED_PROPERTY);
    }

    /**
     * Creates and starts the Windows Raw Input keyboard receiver if opted in on 64-bit Windows.
     * Must be invoked on the GLFW owner thread. Returns null to use legacy GLFW KeyboardEventQueue.
     */
    public static WindowsRawKeyboard createIfEnabled(boolean windowsKeyboard, long glfwWindow,
            IntUnaryOperator glfwKeyToGdxKey) {
        if (!windowsKeyboard || !isWindowsOs() || !isEnabledProperty()) {
            return null;
        }
        return create(glfwWindow, glfwKeyToGdxKey);
    }

    static WindowsRawKeyboard create(long glfwWindow, IntUnaryOperator glfwKeyToGdxKey) {
        if (!isWindowsOs()) return null;
        if (Pointer.POINTER_SIZE != 8) {
            Logger.getGlobal().warning("Windows raw keyboard disabled: 64-bit Win32 ABI required");
            return null;
        }
        long gameHwnd = GLFWNativeWin32.glfwGetWin32Window(glfwWindow);
        if (gameHwnd == 0L) {
            Logger.getGlobal().warning("Windows raw keyboard disabled: no Win32 HWND for GLFW window");
            return null;
        }
        try {
            SharedLibrary user = User32.getLibrary();
            long fnRegister = requireFunction(user, "RegisterRawInputDevices");
            long fnGetData = requireFunction(user, "GetRawInputData");
            long fnGetRegistered = requireFunction(user, "GetRegisteredRawInputDevices");
            long fnGetForeground = requireFunction(user, "GetForegroundWindow");
            long fnMapVirtualKey = requireFunction(user, "MapVirtualKeyW");
            long fnPostQuit = requireFunction(user, "PostQuitMessage");

            if (hasOtherRawKeyboardOwner(fnGetRegistered, 0L)) {
                Logger.getGlobal().warning("Windows raw keyboard disabled: (0x01, 0x06) already registered by another HWND in this process (e.g. JINPUT/DirectInput; select an SDL controller backend such as SDL_RAW to use Windows Raw Input keyboard); falling back to GLFW");
                return null;
            }

            int[] scanToGdx = WindowsRawKeyTranslator.buildScancodeToGdxKeyTable(
                    GLFW::glfwGetKeyScancode, glfwKeyToGdxKey);
            int[] scanToVk = WindowsRawKeyTranslator.buildScancodeToVkTable(
                    scanToGdx, vsc -> JNI.callI(vsc, MAPVK_VSC_TO_VK_EX, fnMapVirtualKey));

            WindowsRawKeyboard raw = new WindowsRawKeyboard(gameHwnd, scanToGdx, scanToVk,
                    fnRegister, fnGetData, fnGetRegistered, fnGetForeground, fnPostQuit);
            if (!raw.awaitStartup()) {
                raw.close();
                return null;
            }
            Logger.getGlobal().info("Windows raw keyboard initialized (opt-in WM_INPUT, foreground-only dynamic RIDEV_INPUTSINK)");
            return raw;
        } catch (RuntimeException | LinkageError error) {
            Logger.getGlobal().log(Level.WARNING, "Windows raw keyboard disabled; falling back to GLFW", error);
            return null;
        }
    }

    private WindowsRawKeyboard(long initialGameHwnd, int[] scancodeToGdxKey, int[] scancodeToVk,
            long fnRegisterRawInputDevices, long fnGetRawInputData, long fnGetRegisteredRawInputDevices,
            long fnGetForegroundWindow, long fnPostQuitMessage) {
        this.desiredGameHwnd = initialGameHwnd;
        this.scancodeToGdxKey = scancodeToGdxKey;
        this.scancodeToVk = scancodeToVk;
        this.fnRegisterRawInputDevices = fnRegisterRawInputDevices;
        this.fnGetRawInputData = fnGetRawInputData;
        this.fnGetRegisteredRawInputDevices = fnGetRegisteredRawInputDevices;
        this.fnGetForegroundWindow = fnGetForegroundWindow;
        this.fnPostQuitMessage = fnPostQuitMessage;
        this.className = "BeatorajaRawKeyboard_" + CLASS_SEQUENCE.incrementAndGet();

        this.workerThread = new Thread(this::runMessageLoop, "Windows Raw Keyboard");
        this.workerThread.setDaemon(true);
        this.workerThread.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 2));
        this.workerThread.start();
    }

    private boolean awaitStartup() {
        boolean interrupted = false;
        try {
            if (!readyLatch.await(2000L, TimeUnit.MILLISECONDS)) {
                Logger.getGlobal().warning("Windows raw keyboard startup timed out; falling back to GLFW");
                return false;
            }
        } catch (InterruptedException e) {
            interrupted = true;
            Logger.getGlobal().warning("Windows raw keyboard startup interrupted; falling back to GLFW");
            return false;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (startupError != null || rawHwnd == 0L || !available) {
            Logger.getGlobal().log(Level.WARNING, "Windows raw keyboard failed to initialize; falling back to GLFW",
                    startupError);
            return false;
        }
        return true;
    }

    public RawKeyboardQueue getQueue() {
        return queue;
    }

    public boolean isAvailable() {
        return available && !closed;
    }

    public boolean isOverflowed() {
        return queue.isOverflowed();
    }

    public void configureAssignments(int[] assignments, boolean[] glfwHeldSnapshot) {
        synchronized (stateLock) {
            boolean wasDesired = desiredActiveLocked();
            boolean any = queue.configure(assignments, System.nanoTime());
            long newEpoch = queue.currentEpoch();
            desiredHasAssignedKeys = any;
            boolean nowDesired = desiredActiveLocked();
            if (!nowDesired) {
                deactivateImmediateLocked();
            } else if (!wasDesired) {
                pendingGlfwHeldSnapshot = glfwHeldSnapshot != null ? glfwHeldSnapshot.clone() : null;
                activeState = new ActiveState(newEpoch, false, desiredGameHwnd);
            } else if (activeState.active) {
                activeState = new ActiveState(newEpoch, true, activeState.gameHwnd);
            }
            if (wasDesired != nowDesired) {
                requestSyncLocked();
            }
        }
    }

    public void clearPending() {
        synchronized (stateLock) {
            long newEpoch = queue.clearPending(System.nanoTime());
            ActiveState cur = activeState;
            if (cur.active) {
                activeState = new ActiveState(newEpoch, true, cur.gameHwnd);
            }
        }
    }

    public void updateActivity(boolean windowActive, boolean overlayActive, boolean[] glfwHeldSnapshot) {
        synchronized (stateLock) {
            if (desiredWindowActive == windowActive && desiredOverlayActive == overlayActive) return;
            boolean wasDesired = desiredActiveLocked();
            desiredWindowActive = windowActive;
            desiredOverlayActive = overlayActive;
            boolean nowDesired = desiredActiveLocked();
            if (!nowDesired) {
                deactivateImmediateLocked();
                if (wasDesired) {
                    requestSyncLocked();
                }
            } else {
                // Always suppress held keys across focus/overlay reactivation even if already registered.
                pendingGlfwHeldSnapshot = glfwHeldSnapshot != null ? glfwHeldSnapshot.clone() : null;
                activeState = new ActiveState(queue.currentEpoch(), false, desiredGameHwnd);
                requestSyncLocked();
            }
        }
    }

    public void resetSuppressHeld(boolean[] glfwHeldSnapshot) {
        synchronized (stateLock) {
            if (desiredActiveLocked()) {
                pendingGlfwHeldSnapshot = glfwHeldSnapshot != null ? glfwHeldSnapshot.clone() : null;
                activeState = new ActiveState(queue.currentEpoch(), false, desiredGameHwnd);
                requestSyncLocked();
            } else {
                deactivateImmediateLocked();
            }
        }
    }

    public void updateWindowHandle(long glfwWindow, boolean[] glfwHeldSnapshot) {
        long newHwnd = glfwWindow != 0L ? GLFWNativeWin32.glfwGetWin32Window(glfwWindow) : 0L;
        synchronized (stateLock) {
            desiredGameHwnd = newHwnd;
            deactivateImmediateLocked();
            if (desiredActiveLocked()) {
                pendingGlfwHeldSnapshot = glfwHeldSnapshot != null ? glfwHeldSnapshot.clone() : null;
            }
            requestSyncLocked();
        }
    }

    private boolean desiredActiveLocked() {
        return available && !closed && desiredWindowActive && !desiredOverlayActive
                && desiredHasAssignedKeys && desiredGameHwnd != 0L;
    }

    private void deactivateImmediateLocked() {
        activeState = ActiveState.INACTIVE;
        pendingGlfwHeldSnapshot = null;
        queue.bumpEpochAndResetSuppressHeld(null, null, null);
    }

    private void requestSyncLocked() {
        long hwnd = rawHwnd;
        if (closed || hwnd == 0L) return;
        synchronized (syncLock) {
            requestedSyncGen++;
        }
        User32.PostMessage(null, hwnd, WM_APP_SYNC, 0L, 0L);
    }

    /** Package-private deterministic synchronization barrier for Win32 lifecycle tests. */
    boolean awaitSync(long timeoutMs) throws InterruptedException {
        long target;
        synchronized (syncLock) {
            target = requestedSyncGen;
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (completedSyncGen < target && !closed) {
                long remainingNs = deadline - System.nanoTime();
                if (remainingNs <= 0L) return false;
                long ms = remainingNs / 1_000_000L;
                int ns = (int) (remainingNs % 1_000_000L);
                syncLock.wait(ms, ns);
            }
            return completedSyncGen >= target;
        }
    }

    boolean isRegisteredForTest() {
        return registered;
    }

    private boolean desiredActiveSnapshot() {
        synchronized (stateLock) {
            return desiredActiveLocked();
        }
    }

    private void runMessageLoop() {
        boolean classRegistered = false;
        long hwnd = 0L;
        try {
            hInstance = WinBase.GetModuleHandle(null, (ByteBuffer) null);
            rawBuffer = MemoryUtil.memAlloc(RAW_BUFFER_CAPACITY).order(ByteOrder.nativeOrder());
            rawSizeBuffer = MemoryUtil.memAlloc(4).order(ByteOrder.nativeOrder());
            deviceBuffer = MemoryUtil.memAlloc(RAWINPUTDEVICE_SIZE).order(ByteOrder.nativeOrder());

            windowProc = WindowProc.create(this::handleWindowMessage);

            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer classNameBuf = stack.UTF16(className);
                WNDCLASSEX wc = WNDCLASSEX.calloc(stack)
                        .cbSize(WNDCLASSEX.SIZEOF)
                        .lpfnWndProc(windowProc)
                        .hInstance(hInstance)
                        .lpszClassName(classNameBuf);
                short atom = User32.RegisterClassEx(null, wc);
                if (atom == 0) {
                    throw new IllegalStateException("RegisterClassExW failed for " + className);
                }
                classRegistered = true;

                hwnd = User32.CreateWindowEx(null, 0, className, "", 0,
                        0, 0, 0, 0, HWND_MESSAGE, 0L, hInstance, 0L);
                if (hwnd == 0L) {
                    throw new IllegalStateException("CreateWindowExW(HWND_MESSAGE) failed");
                }
                rawHwnd = hwnd;
            }
            readyLatch.countDown();

            // Sync initial desired state in case caller configured before readyLatch returned.
            applyRegistrationState();

            try (MemoryStack stack = MemoryStack.stackPush()) {
                MSG msg = MSG.calloc(stack);
                long msgAddr = msg.address();
                while (!closed) {
                    int res = User32.nGetMessage(0L, msgAddr, 0L, 0, 0);
                    if (res <= 0) {
                        if (res < 0 && !closed) {
                            available = false;
                            Logger.getGlobal().warning("Windows raw keyboard GetMessageW returned -1; falling back to GLFW");
                        }
                        break;
                    }
                    User32.DispatchMessage(msg);
                }
            }
        } catch (Throwable error) {
            startupError = error;
            available = false;
            readyLatch.countDown();
            if (!closed) {
                Logger.getGlobal().log(Level.WARNING, "Windows raw keyboard thread terminated unexpectedly; falling back to GLFW", error);
            }
        } finally {
            activeState = ActiveState.INACTIVE;
            try {
                if (registered) {
                    unregisterRawKeyboardOnWorker();
                }
            } catch (Throwable ignored) { }
            if (rawHwnd != 0L) {
                long toDestroy = rawHwnd;
                rawHwnd = 0L;
                try { User32.DestroyWindow(null, toDestroy); } catch (Throwable ignored) { }
            }
            if (classRegistered) {
                try { User32.UnregisterClass(null, className, hInstance); } catch (Throwable ignored) { }
            }
            if (rawBuffer != null) { MemoryUtil.memFree(rawBuffer); rawBuffer = null; }
            if (rawSizeBuffer != null) { MemoryUtil.memFree(rawSizeBuffer); rawSizeBuffer = null; }
            if (deviceBuffer != null) { MemoryUtil.memFree(deviceBuffer); deviceBuffer = null; }
            synchronized (syncLock) {
                completedSyncGen = requestedSyncGen;
                syncLock.notifyAll();
            }
        }
    }

    private long handleWindowMessage(long hwnd, int msg, long wParam, long lParam) {
        if (msg == WM_INPUT) {
            handleRawInput(lParam);
            return User32.DefWindowProc(hwnd, msg, wParam, lParam);
        }
        if (msg == WM_APP_SYNC) {
            applyRegistrationState();
            return 0L;
        }
        if (msg == WM_APP_CLOSE) {
            if (registered) {
                unregisterRawKeyboardOnWorker();
            }
            if (rawHwnd != 0L) {
                long toDestroy = rawHwnd;
                rawHwnd = 0L;
                User32.DestroyWindow(null, toDestroy);
            }
            JNI.callV(0, fnPostQuitMessage);
            return 0L;
        }
        return User32.DefWindowProc(hwnd, msg, wParam, lParam);
    }

    private void handleRawInput(long hRawInput) {
        long arrivalNanos = System.nanoTime();
        ActiveState state = activeState;
        if (!state.active || state.gameHwnd == 0L || closed) {
            eventsDroppedInactive++;
            return;
        }
        if (JNI.callP(fnGetForegroundWindow) != state.gameHwnd) {
            eventsDroppedForegroundMismatch++;
            return;
        }
        if (rawBuffer == null || rawSizeBuffer == null) return;

        rawSizeBuffer.putInt(0, RAW_BUFFER_CAPACITY);
        int bytes = JNI.callPPPI(hRawInput, RID_INPUT, MemoryUtil.memAddress(rawBuffer),
                MemoryUtil.memAddress(rawSizeBuffer), RAWINPUTHEADER_SIZE, fnGetRawInputData);
        if (bytes < RAWINPUT_KEYBOARD_SIZE) return;
        if (rawBuffer.getInt(0) != RIM_TYPEKEYBOARD) return;

        int makeCode = rawBuffer.getShort(24) & 0xFFFF;
        int flags = rawBuffer.getShort(26) & 0xFFFF;
        int vKey = rawBuffer.getShort(30) & 0xFFFF;
        int scancode = WindowsRawKeyTranslator.normalizeScancode(makeCode, flags, vKey);
        if (scancode <= 0 || scancode >= WindowsRawKeyTranslator.SCANCODE_TABLE_SIZE) return;

        int gdxKey = scancodeToGdxKey[scancode];
        if (gdxKey <= 0 || gdxKey >= WindowsRawKeyTranslator.GDX_KEY_COUNT) return;

        boolean down = WindowsRawKeyTranslator.isDown(flags);
        queue.offerRawScancode(scancode, gdxKey, down, arrivalNanos, state.epoch);
    }

    private void applyRegistrationState() {
        long genObserved;
        synchronized (syncLock) {
            genObserved = requestedSyncGen;
            if (genObserved <= completedSyncGen && registered == desiredActiveSnapshot()) {
                return;
            }
        }
        try {
            boolean wantActive;
            long targetGameHwnd;
            boolean[] glfwHeld;
            synchronized (stateLock) {
                wantActive = desiredActiveLocked();
                targetGameHwnd = desiredGameHwnd;
                glfwHeld = pendingGlfwHeldSnapshot;
                pendingGlfwHeldSnapshot = null;
            }

            if (!wantActive) {
                activeState = ActiveState.INACTIVE;
                if (registered) {
                    unregisterRawKeyboardOnWorker();
                }
                return;
            }

            // Re-verify conflict before every registration (in case another component registered dynamically).
            if (!registered && hasOtherRawKeyboardOwner(fnGetRegisteredRawInputDevices, rawHwnd)) {
                conflicts++;
                available = false;
                activeState = ActiveState.INACTIVE;
                Logger.getGlobal().warning("Windows raw keyboard conflict on (0x01, 0x06) (owned by another HWND in this process, e.g. JINPUT/DirectInput; select an SDL controller backend such as SDL_RAW to use Windows Raw Input keyboard); falling back to GLFW");
                return;
            }

            boolean[] osHeld = sampleOsHeldByScancode();
            long newEpoch = queue.bumpEpochAndResetSuppressHeld(osHeld, scancodeToGdxKey, glfwHeld);

            if (!registered) {
                if (!registerRawKeyboardOnWorker(rawHwnd)) {
                    available = false;
                    activeState = ActiveState.INACTIVE;
                    Logger.getGlobal().warning("RegisterRawInputDevices(RIDEV_INPUTSINK) failed; falling back to GLFW");
                    return;
                }
            }

            synchronized (stateLock) {
                if (desiredActiveLocked() && desiredGameHwnd == targetGameHwnd) {
                    // Use currentEpoch() in case configureAssignments/clearPending ran during registration.
                    activeState = new ActiveState(queue.currentEpoch(), true, targetGameHwnd);
                } else {
                    activeState = ActiveState.INACTIVE;
                    if (registered) {
                        unregisterRawKeyboardOnWorker();
                    }
                }
            }
        } finally {
            synchronized (syncLock) {
                if (genObserved > completedSyncGen) {
                    completedSyncGen = genObserved;
                }
                syncLock.notifyAll();
            }
        }
    }

    private boolean[] sampleOsHeldByScancode() {
        boolean[] held = new boolean[WindowsRawKeyTranslator.SCANCODE_TABLE_SIZE];
        for (int scan = 1; scan < scancodeToVk.length; scan++) {
            int vk = scancodeToVk[scan];
            if (vk > 0 && (User32.GetAsyncKeyState(vk) & 0x8000) != 0) {
                held[scan] = true;
            }
        }
        return held;
    }

    private boolean registerRawKeyboardOnWorker(long targetHwnd) {
        if (targetHwnd == 0L || deviceBuffer == null) return false;
        deviceBuffer.putShort(0, USAGE_PAGE_GENERIC);
        deviceBuffer.putShort(2, USAGE_GENERIC_KEYBOARD);
        deviceBuffer.putInt(4, RIDEV_INPUTSINK);
        deviceBuffer.putLong(8, targetHwnd);
        int ok = JNI.callPI(MemoryUtil.memAddress(deviceBuffer), 1, RAWINPUTDEVICE_SIZE, fnRegisterRawInputDevices);
        if (ok != 0) {
            registered = true;
            registrations++;
            return true;
        }
        return false;
    }

    private void unregisterRawKeyboardOnWorker() {
        if (!registered || deviceBuffer == null) return;
        deviceBuffer.putShort(0, USAGE_PAGE_GENERIC);
        deviceBuffer.putShort(2, USAGE_GENERIC_KEYBOARD);
        deviceBuffer.putInt(4, RIDEV_REMOVE);
        deviceBuffer.putLong(8, 0L); // Win32 requires hwndTarget == NULL for RIDEV_REMOVE
        JNI.callPI(MemoryUtil.memAddress(deviceBuffer), 1, RAWINPUTDEVICE_SIZE, fnRegisterRawInputDevices);
        registered = false;
        unregistrations++;
    }

    @Override
    public void close() {
        synchronized (stateLock) {
            if (closed) return;
            closed = true;
            deactivateImmediateLocked();
        }
        long hwnd = rawHwnd;
        if (hwnd != 0L) {
            User32.PostMessage(null, hwnd, WM_APP_CLOSE, 0L, 0L);
        }
        boolean joined = false;
        boolean interrupted = false;
        try {
            workerThread.join(2000L);
            joined = !workerThread.isAlive();
        } catch (InterruptedException e) {
            interrupted = true;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (joined) {
            if (windowProc != null) {
                windowProc.free();
                windowProc = null;
            }
        } else {
            synchronized (RETAINED) {
                RETAINED.add(this);
            }
            Logger.getGlobal().warning("Windows raw keyboard worker did not exit cleanly; retaining WindowProc callback");
        }
        RawKeyboardQueue.Stats stats = queue.statsSnapshot();
        Logger.getGlobal().info(String.format(
                "Windows raw keyboard summary: accepted=%d, suppressedRepeat=%d, suppressedHeld=%d, "
                        + "droppedInactive=%d, droppedForeground=%d, droppedEpoch=%d, droppedDisabled=%d, "
                        + "registrations=%d, unregistrations=%d, conflicts=%d, rawToPollCount=%d, "
                        + "rawToPollMeanUs=%.1f, rawToPollMaxUs=%d",
                stats.eventsAccepted(), stats.eventsSuppressedRepeat(), stats.eventsSuppressedHeld(),
                eventsDroppedInactive, eventsDroppedForegroundMismatch, stats.eventsDroppedEpoch(),
                stats.eventsDroppedDisabled(), registrations, unregistrations, conflicts,
                stats.pollDelayCount(), stats.meanPollDelayUs(), stats.pollDelayMaxUs()));
    }

    static boolean hasOtherRawKeyboardOwner(long fnGetRegistered, long selfHwnd) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer countBuf = stack.calloc(4).order(ByteOrder.nativeOrder());
            long countAddr = MemoryUtil.memAddress(countBuf);
            int query = JNI.callPPI(0L, countAddr, RAWINPUTDEVICE_SIZE, fnGetRegistered);
            int count = countBuf.getInt(0);
            if (count <= 0) return false;
            // Safety cap against absurd OS value
            if (count > 256) count = 256;
            ByteBuffer listBuf = MemoryUtil.memAlloc(count * RAWINPUTDEVICE_SIZE).order(ByteOrder.nativeOrder());
            try {
                countBuf.putInt(0, count);
                int returned = JNI.callPPI(MemoryUtil.memAddress(listBuf), countAddr, RAWINPUTDEVICE_SIZE, fnGetRegistered);
                if (returned <= 0) return query == -1;
                for (int i = 0; i < returned; i++) {
                    int base = i * RAWINPUTDEVICE_SIZE;
                    short page = listBuf.getShort(base);
                    short usage = listBuf.getShort(base + 2);
                    long target = listBuf.getLong(base + 8);
                    if (page == USAGE_PAGE_GENERIC && usage == USAGE_GENERIC_KEYBOARD && target != selfHwnd) {
                        return true;
                    }
                }
                return false;
            } finally {
                MemoryUtil.memFree(listBuf);
            }
        }
    }

    /** Package-private diagnostic query for tests verifying zero lingering Win32 registrations. */
    static int countRegisteredRawKeyboards() {
        if (!isWindowsOs() || Pointer.POINTER_SIZE != 8) return 0;
        long fnGetRegistered = requireFunction(User32.getLibrary(), "GetRegisteredRawInputDevices");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer countBuf = stack.calloc(4).order(ByteOrder.nativeOrder());
            long countAddr = MemoryUtil.memAddress(countBuf);
            JNI.callPPI(0L, countAddr, RAWINPUTDEVICE_SIZE, fnGetRegistered);
            int count = countBuf.getInt(0);
            if (count <= 0) return 0;
            if (count > 256) count = 256;
            ByteBuffer listBuf = MemoryUtil.memAlloc(count * RAWINPUTDEVICE_SIZE).order(ByteOrder.nativeOrder());
            try {
                countBuf.putInt(0, count);
                int returned = JNI.callPPI(MemoryUtil.memAddress(listBuf), countAddr, RAWINPUTDEVICE_SIZE, fnGetRegistered);
                if (returned <= 0) return 0;
                int keyboards = 0;
                for (int i = 0; i < returned; i++) {
                    int base = i * RAWINPUTDEVICE_SIZE;
                    if (listBuf.getShort(base) == USAGE_PAGE_GENERIC
                            && listBuf.getShort(base + 2) == USAGE_GENERIC_KEYBOARD) {
                        keyboards++;
                    }
                }
                return keyboards;
            } finally {
                MemoryUtil.memFree(listBuf);
            }
        }
    }

    private static long requireFunction(SharedLibrary library, String name) {
        long addr = library.getFunctionAddress(name);
        if (addr == 0L) throw new UnsatisfiedLinkError(name);
        return addr;
    }

    private static boolean isWindowsOs() {
        return System.getProperty("os.name", "").startsWith("Windows");
    }
}
