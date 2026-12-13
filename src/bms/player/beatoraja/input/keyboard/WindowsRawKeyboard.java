package bms.player.beatoraja.input.keyboard;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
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
 * Optional, foreground-gated Windows WM_INPUT (Raw Input) keyboard receiver running on a dedicated
 * message-only window thread (HWND_MESSAGE + GetMessageW, 0% idle CPU).
 *
 * Security, locking & compatibility invariants:
 * - Strictly opt-in via -Dbeatoraja.windowsRawKeyboard=true (default false).
 * - Never sets RIDEV_NOLEGACY (menus, UI, shortcuts, IME/textmode, KeyConfiguration stay on GLFW).
 * - Single-lock discipline (stateLock -> queue; never reversed) prevents lock-order deadlocks.
 * - Deactivation (focus loss, minimize, overlay, textmode, handle change, close) synchronously cuts
 *   off application enqueueing via volatile ActiveState and posts asynchronous WM_APP_SYNC to run
 *   RIDEV_REMOVE on the worker thread. (During the brief async window before RIDEV_REMOVE executes,
 *   WM_INPUT skips GetRawInputData and calls DefWindowProcW only.)
 * - Checks GetRegisteredRawInputDevices ownership before registration, periodically while active
 *   (250ms delayed detection of mid-run external takeover on the same process — keypresses during
 *   the detection window prior to fallback are not guaranteed lossless), and before RIDEV_REMOVE
 *   (never unregistering another HWND's registration). Note: Win32 provides no atomic check-and-register
 *   CAS for RegisterRawInputDevices, so a concurrent registration race between check and register
 *   is mitigated by post-registration and periodic ownership verification rather than prevented atomically.
 * - Arrival timestamps record System.nanoTime() when the app receives WM_INPUT (NOT hardware latency).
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
    private static final long OWNERSHIP_POLL_INTERVAL_NANOS = 250_000_000L;

    private static final AtomicInteger CLASS_SEQUENCE = new AtomicInteger();
    // Retain native WindowProc callback if worker thread fails to join on shutdown.
    private static final Set<WindowsRawKeyboard> RETAINED = new HashSet<>();

    enum RawOwnership { NONE, OWNED_BY_SELF, OWNED_BY_OTHER }

    private record ActiveState(long sessionEpoch, boolean active, long gameHwnd) {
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

    // Single synchronization monitor (strict lock order: stateLock -> queue).
    private final Object stateLock = new Object();
    private volatile ActiveState activeState = ActiveState.INACTIVE;
    private volatile boolean available = true;
    private volatile boolean closed;

    // Desired state & sync generation counters guarded solely by stateLock.
    private long desiredGameHwnd;
    private boolean desiredWindowActive;
    private boolean desiredOverlayActive;
    private boolean desiredHasAssignedKeys;
    private boolean[] pendingGlfwHeldSnapshot;
    private long requestedSyncGen;
    private long completedSyncGen;
    private long lastOwnershipCheckNanos;

    // Owned by worker thread after start
    private volatile long rawHwnd;
    private long hInstance;
    private volatile boolean registered;
    private WindowProc windowProc;
    private final Thread workerThread;
    private final CountDownLatch readyLatch = new CountDownLatch(1);
    private volatile Throwable startupError;

    // Reusable off-heap buffers owned exclusively by worker thread
    private ByteBuffer rawBuffer;
    private ByteBuffer rawSizeBuffer;
    private ByteBuffer deviceBuffer;

    // Lightweight diagnostic counters (no hot-path allocations)
    private volatile long eventsDroppedInactive;
    private volatile long eventsDroppedForegroundMismatch;
    private volatile long foregroundCheckCount;
    private volatile long foregroundCheckTotalNanos;
    private volatile long registrations;
    private volatile long unregistrations;
    private volatile long unregisterFailures;
    private volatile long conflicts;
    private volatile long runtimeTakeovers;
    private volatile long workerCpuNanos = -1L;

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

            if (inspectRawKeyboardOwnership(fnGetRegistered, 0L) == RawOwnership.OWNED_BY_OTHER) {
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
            Logger.getGlobal().info("Windows raw keyboard initialized (opt-in WM_INPUT, foreground-gated dynamic RIDEV_INPUTSINK)");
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

    /**
     * Periodically verifies on the GLFW render thread that no other in-process HWND has replaced
     * our (0x01, 0x06) Raw Input registration while active. Returns false if ownership was lost.
     */
    public boolean verifyOwnershipIfDue(long nowNanos) {
        if (!available || closed) return false;
        if (nowNanos - lastOwnershipCheckNanos < OWNERSHIP_POLL_INTERVAL_NANOS) {
            return true;
        }
        lastOwnershipCheckNanos = nowNanos;
        return verifyOwnershipNow();
    }

    /** Deterministic ownership verification (safe from GLFW thread and tests). */
    public boolean verifyOwnershipNow() {
        if (!available || closed) return false;
        ActiveState state = activeState;
        long selfHwnd = rawHwnd;
        if (!state.active || selfHwnd == 0L) {
            return available && !closed;
        }
        RawOwnership owner = inspectRawKeyboardOwnership(fnGetRegisteredRawInputDevices, selfHwnd);
        if (owner == RawOwnership.OWNED_BY_SELF) {
            return true;
        }
        long postHwnd = 0L;
        synchronized (stateLock) {
            // Re-check under stateLock in case deactivation or handle change ran concurrently.
            if (!available || closed || !activeState.active || rawHwnd != selfHwnd) {
                return available && !closed;
            }
            if (owner == RawOwnership.OWNED_BY_OTHER) {
                runtimeTakeovers++;
                conflicts++;
                available = false;
                deactivateImmediateLocked();
                postHwnd = markSyncRequestedLocked();
                Logger.getGlobal().warning("Windows raw keyboard ownership of (0x01, 0x06) was replaced by another HWND in this process; preserving external registration and falling back to GLFW");
            } else {
                // Unexpected external RIDEV_REMOVE while we believed we were active; fall back safely.
                runtimeTakeovers++;
                available = false;
                deactivateImmediateLocked();
                postHwnd = markSyncRequestedLocked();
                Logger.getGlobal().warning("Windows raw keyboard registration for (0x01, 0x06) disappeared unexpectedly; falling back to GLFW");
            }
        }
        postSyncMessage(postHwnd);
        return false;
    }

    public void configureAssignments(int[] assignments, boolean[] glfwHeldSnapshot) {
        long postHwnd = 0L;
        synchronized (stateLock) {
            boolean wasDesired = desiredActiveLocked();
            boolean any = queue.configureNow(assignments);
            desiredHasAssignedKeys = any;
            boolean nowDesired = desiredActiveLocked();
            if (!nowDesired) {
                deactivateImmediateLocked();
            } else if (!wasDesired) {
                pendingGlfwHeldSnapshot = glfwHeldSnapshot != null ? glfwHeldSnapshot.clone() : null;
                activeState = new ActiveState(queue.currentSessionEpoch(), false, desiredGameHwnd);
            }
            if (wasDesired != nowDesired) {
                postHwnd = markSyncRequestedLocked();
            }
        }
        postSyncMessage(postHwnd);
    }

    public void clearPending() {
        synchronized (stateLock) {
            // clearPending keeps sessionEpoch unchanged so in-flight BREAKs reconcile physical state.
            queue.clearPendingNow();
        }
    }

    public void updateActivity(boolean windowActive, boolean overlayActive, boolean[] glfwHeldSnapshot) {
        long postHwnd = 0L;
        synchronized (stateLock) {
            if (desiredWindowActive == windowActive && desiredOverlayActive == overlayActive) return;
            boolean wasDesired = desiredActiveLocked();
            desiredWindowActive = windowActive;
            desiredOverlayActive = overlayActive;
            boolean nowDesired = desiredActiveLocked();
            if (!nowDesired) {
                deactivateImmediateLocked();
                if (wasDesired) {
                    postHwnd = markSyncRequestedLocked();
                }
            } else {
                // Always suppress held keys across focus/overlay reactivation even if already registered.
                pendingGlfwHeldSnapshot = glfwHeldSnapshot != null ? glfwHeldSnapshot.clone() : null;
                activeState = new ActiveState(queue.currentSessionEpoch(), false, desiredGameHwnd);
                postHwnd = markSyncRequestedLocked();
            }
        }
        postSyncMessage(postHwnd);
    }

    public void resetSuppressHeld(boolean[] glfwHeldSnapshot) {
        long postHwnd = 0L;
        synchronized (stateLock) {
            if (desiredActiveLocked()) {
                pendingGlfwHeldSnapshot = glfwHeldSnapshot != null ? glfwHeldSnapshot.clone() : null;
                activeState = new ActiveState(queue.currentSessionEpoch(), false, desiredGameHwnd);
                postHwnd = markSyncRequestedLocked();
            } else {
                deactivateImmediateLocked();
            }
        }
        postSyncMessage(postHwnd);
    }

    public void updateWindowHandle(long glfwWindow, boolean[] glfwHeldSnapshot) {
        long newHwnd = glfwWindow != 0L ? GLFWNativeWin32.glfwGetWin32Window(glfwWindow) : 0L;
        long postHwnd = 0L;
        synchronized (stateLock) {
            desiredGameHwnd = newHwnd;
            deactivateImmediateLocked();
            if (desiredActiveLocked()) {
                pendingGlfwHeldSnapshot = glfwHeldSnapshot != null ? glfwHeldSnapshot.clone() : null;
            }
            postHwnd = markSyncRequestedLocked();
        }
        postSyncMessage(postHwnd);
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

    private long markSyncRequestedLocked() {
        long hwnd = rawHwnd;
        if (closed || hwnd == 0L) return 0L;
        requestedSyncGen++;
        return hwnd;
    }

    private static void postSyncMessage(long hwnd) {
        if (hwnd != 0L) {
            User32.PostMessage(null, hwnd, WM_APP_SYNC, 0L, 0L);
        }
    }

    /** Package-private deterministic synchronization barrier for Win32 lifecycle tests. */
    boolean awaitSync(long timeoutMs) throws InterruptedException {
        synchronized (stateLock) {
            long target = requestedSyncGen;
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (completedSyncGen < target && !closed) {
                long remainingNs = deadline - System.nanoTime();
                if (remainingNs <= 0L) return false;
                long ms = remainingNs / 1_000_000L;
                int ns = (int) (remainingNs % 1_000_000L);
                stateLock.wait(ms, ns);
            }
            return completedSyncGen >= target;
        }
    }

    boolean isRegisteredForTest() {
        return registered;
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
            workerCpuNanos = queryCurrentThreadCpuNanos();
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
            synchronized (stateLock) {
                completedSyncGen = requestedSyncGen;
                stateLock.notifyAll();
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
        long fgStart = System.nanoTime();
        long fgHwnd = JNI.callP(fnGetForegroundWindow);
        foregroundCheckCount++;
        foregroundCheckTotalNanos += Math.max(0L, System.nanoTime() - fgStart);
        if (fgHwnd != state.gameHwnd) {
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
        queue.offerRawScancode(scancode, gdxKey, down, arrivalNanos, state.sessionEpoch);
    }

    private void applyRegistrationState() {
        long genObserved;
        boolean wantActive;
        long targetGameHwnd;
        boolean[] glfwHeld;
        synchronized (stateLock) {
            genObserved = requestedSyncGen;
            wantActive = desiredActiveLocked();
            if (genObserved <= completedSyncGen && registered == wantActive) {
                return;
            }
            targetGameHwnd = desiredGameHwnd;
            glfwHeld = pendingGlfwHeldSnapshot;
            pendingGlfwHeldSnapshot = null;
        }

        try {
            if (!wantActive) {
                activeState = ActiveState.INACTIVE;
                if (registered) {
                    unregisterRawKeyboardOnWorker();
                }
                return;
            }

            // Always check current OS ownership (both before initial registration and when already registered).
            RawOwnership owner = inspectRawKeyboardOwnership(fnGetRegisteredRawInputDevices, rawHwnd);
            if (owner == RawOwnership.OWNED_BY_OTHER) {
                conflicts++;
                if (registered) runtimeTakeovers++;
                registered = false;
                available = false;
                activeState = ActiveState.INACTIVE;
                Logger.getGlobal().warning("Windows raw keyboard conflict on (0x01, 0x06) (owned by another HWND in this process, e.g. JINPUT/DirectInput; select an SDL controller backend such as SDL_RAW to use Windows Raw Input keyboard); falling back to GLFW");
                return;
            }
            if (owner == RawOwnership.NONE) {
                registered = false;
            }

            boolean[] osHeld = sampleOsHeldByScancode();
            long newSessionEpoch = queue.bumpEpochAndResetSuppressHeld(osHeld, scancodeToGdxKey, glfwHeld);

            if (!registered) {
                if (!registerRawKeyboardOnWorker(rawHwnd)) {
                    available = false;
                    activeState = ActiveState.INACTIVE;
                    Logger.getGlobal().warning("RegisterRawInputDevices(RIDEV_INPUTSINK) failed; falling back to GLFW");
                    return;
                }
                // Post-registration verification catches concurrent takeover in the check->register window.
                if (inspectRawKeyboardOwnership(fnGetRegisteredRawInputDevices, rawHwnd) != RawOwnership.OWNED_BY_SELF) {
                    conflicts++;
                    runtimeTakeovers++;
                    registered = false;
                    available = false;
                    activeState = ActiveState.INACTIVE;
                    Logger.getGlobal().warning("Windows raw keyboard ownership lost immediately after registration; falling back to GLFW");
                    return;
                }
            }

            boolean shouldUnregister = false;
            synchronized (stateLock) {
                if (desiredActiveLocked() && desiredGameHwnd == targetGameHwnd) {
                    activeState = new ActiveState(newSessionEpoch, true, targetGameHwnd);
                } else {
                    activeState = ActiveState.INACTIVE;
                    shouldUnregister = registered;
                }
            }
            if (shouldUnregister) {
                unregisterRawKeyboardOnWorker();
            }
        } finally {
            synchronized (stateLock) {
                if (genObserved > completedSyncGen) {
                    completedSyncGen = genObserved;
                }
                stateLock.notifyAll();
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
        // Verify we still own (0x01, 0x06) before RIDEV_REMOVE so we never clobber another HWND's registration.
        RawOwnership owner = inspectRawKeyboardOwnership(fnGetRegisteredRawInputDevices, rawHwnd);
        if (owner == RawOwnership.OWNED_BY_OTHER) {
            boolean newlyDetected = available;
            registered = false;
            available = false;
            if (newlyDetected) {
                runtimeTakeovers++;
                conflicts++;
            }
            Logger.getGlobal().warning("Windows raw keyboard skipped RIDEV_REMOVE because another HWND now owns (0x01, 0x06)");
            return;
        }
        if (owner == RawOwnership.NONE) {
            registered = false;
            return;
        }
        deviceBuffer.putShort(0, USAGE_PAGE_GENERIC);
        deviceBuffer.putShort(2, USAGE_GENERIC_KEYBOARD);
        deviceBuffer.putInt(4, RIDEV_REMOVE);
        deviceBuffer.putLong(8, 0L); // Win32 requires hwndTarget == NULL for RIDEV_REMOVE
        int ok = JNI.callPI(MemoryUtil.memAddress(deviceBuffer), 1, RAWINPUTDEVICE_SIZE, fnRegisterRawInputDevices);
        if (ok != 0) {
            registered = false;
            unregistrations++;
        } else {
            unregisterFailures++;
            registered = inspectRawKeyboardOwnership(fnGetRegisteredRawInputDevices, rawHwnd) == RawOwnership.OWNED_BY_SELF;
            Logger.getGlobal().warning("RegisterRawInputDevices(RIDEV_REMOVE) returned 0; registeredStillOwned=" + registered);
        }
    }

    @Override
    public void close() {
        long hwndToClose;
        synchronized (stateLock) {
            if (closed) return;
            closed = true;
            deactivateImmediateLocked();
            hwndToClose = rawHwnd;
            stateLock.notifyAll();
        }
        if (hwndToClose != 0L) {
            User32.PostMessage(null, hwndToClose, WM_APP_CLOSE, 0L, 0L);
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
        double fgMeanUs = foregroundCheckCount > 0
                ? (double) foregroundCheckTotalNanos / (foregroundCheckCount * 1000.0) : 0.0;
        double workerCpuMs = workerCpuNanos >= 0L ? workerCpuNanos / 1_000_000.0 : -1.0;
        Logger.getGlobal().info(String.format(
                "Windows raw keyboard summary [arrivalIsAppReceiveTime=true, hardwareLatencyMeasured=false]: "
                        + "accepted=%d, suppressedRepeat=%d, suppressedHeld=%d, droppedInactive=%d, "
                        + "droppedForeground=%d, droppedEpoch=%d, droppedPreClear=%d, reconciledPreClearBreak=%d, "
                        + "droppedDisabled=%d, registrations=%d, unregistrations=%d, unregisterFailures=%d, "
                        + "conflicts=%d, runtimeTakeovers=%d, fgChecks=%d, fgCheckMeanUs=%.2f, workerCpuMs=%.2f, "
                        + "rawToPollCount=%d, rawToPollMeanUs=%.1f, rawToPollP50<=%d, rawToPollP95<=%d, "
                        + "rawToPollP99<=%d, rawToPollMaxUs=%d",
                stats.eventsAccepted(), stats.eventsSuppressedRepeat(), stats.eventsSuppressedHeld(),
                eventsDroppedInactive, eventsDroppedForegroundMismatch, stats.eventsDroppedEpoch(),
                stats.eventsDroppedPreClear(), stats.eventsReconciledPreClearBreak(),
                stats.eventsDroppedDisabled(), registrations, unregistrations, unregisterFailures,
                conflicts, runtimeTakeovers, foregroundCheckCount, fgMeanUs, workerCpuMs,
                stats.pollDelayCount(), stats.meanPollDelayUs(), stats.pollDelayP50UpperUs(),
                stats.pollDelayP95UpperUs(), stats.pollDelayP99UpperUs(), stats.pollDelayMaxUs()));
    }

    static RawOwnership inspectRawKeyboardOwnership(long fnGetRegistered, long selfHwnd) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer countBuf = stack.calloc(4).order(ByteOrder.nativeOrder());
            long countAddr = MemoryUtil.memAddress(countBuf);
            int query = JNI.callPPI(0L, countAddr, RAWINPUTDEVICE_SIZE, fnGetRegistered);
            int count = countBuf.getInt(0);
            if (count <= 0) return RawOwnership.NONE;
            if (count > 256) count = 256;
            ByteBuffer listBuf = MemoryUtil.memAlloc(count * RAWINPUTDEVICE_SIZE).order(ByteOrder.nativeOrder());
            try {
                countBuf.putInt(0, count);
                int returned = JNI.callPPI(MemoryUtil.memAddress(listBuf), countAddr, RAWINPUTDEVICE_SIZE, fnGetRegistered);
                if (returned <= 0) {
                    return query == -1 ? RawOwnership.OWNED_BY_OTHER : RawOwnership.NONE;
                }
                RawOwnership found = RawOwnership.NONE;
                for (int i = 0; i < returned; i++) {
                    int base = i * RAWINPUTDEVICE_SIZE;
                    short page = listBuf.getShort(base);
                    short usage = listBuf.getShort(base + 2);
                    long target = listBuf.getLong(base + 8);
                    if (page == USAGE_PAGE_GENERIC && usage == USAGE_GENERIC_KEYBOARD) {
                        if (selfHwnd != 0L && target == selfHwnd) {
                            found = RawOwnership.OWNED_BY_SELF;
                        } else {
                            return RawOwnership.OWNED_BY_OTHER;
                        }
                    }
                }
                return found;
            } finally {
                MemoryUtil.memFree(listBuf);
            }
        }
    }

    /** Package-private diagnostic query for tests verifying OS raw keyboard registration counts. */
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

    private static long queryCurrentThreadCpuNanos() {
        try {
            ThreadMXBean bean = ManagementFactory.getThreadMXBean();
            if (bean.isCurrentThreadCpuTimeSupported()) {
                return bean.getCurrentThreadCpuTime();
            }
        } catch (RuntimeException ignored) { }
        return -1L;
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
