package bms.player.beatoraja.input;

import java.nio.LongBuffer;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import org.lwjgl.system.JNI;
import org.lwjgl.system.Library;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.SharedLibrary;

/**
 * Worker-thread-owned sub-millisecond pacer.
 * On Windows 10 1803+ / Windows 11, uses CREATE_WAITABLE_TIMER_HIGH_RESOLUTION via LWJGL's
 * kernel32 bindings (~1.000ms mean, ~0% CPU, no global timeBeginPeriod power penalty).
 * Falls back cleanly to LockSupport.parkNanos on POSIX or when kernel32 is unavailable.
 */
public interface HighResPacer extends AutoCloseable {
    long EARLY_TOLERANCE_NANOS = 50_000L;
    long MAX_SINGLE_WAIT_NANOS = 10_000_000L;

    /** Waits until deadlineNanos (System.nanoTime scale) or until stopping returns true. */
    void waitUntil(long deadlineNanos, BooleanSupplier stopping);

    @Override
    void close();

    /** Opens a pacer owned strictly by the calling worker thread. */
    static HighResPacer openForCurrentThread() {
        HighResPacer win = WindowsWaitableTimerPacer.tryOpen();
        return win != null ? win : ParkPacer.INSTANCE;
    }

    enum ParkPacer implements HighResPacer {
        INSTANCE;

        @Override
        public void waitUntil(long deadlineNanos, BooleanSupplier stopping) {
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= EARLY_TOLERANCE_NANOS || stopping.getAsBoolean()) {
                return;
            }
            LockSupport.parkNanos(Math.min(remaining, MAX_SINGLE_WAIT_NANOS));
        }

        @Override
        public void close() {
        }
    }

    final class WindowsWaitableTimerPacer implements HighResPacer {
        private static final int CREATE_WAITABLE_TIMER_HIGH_RESOLUTION = 0x00000002;
        private static final int TIMER_ALL_ACCESS = 0x001F0003;
        private static final int WAIT_SAFETY_TIMEOUT_MS = 20;

        private static final class Kernel32Holder {
            static final boolean AVAILABLE;
            static final long CREATE_WAITABLE_TIMER_EX_W;
            static final long SET_WAITABLE_TIMER;
            static final long WAIT_FOR_SINGLE_OBJECT;
            static final long CLOSE_HANDLE;

            static {
                boolean ok = false;
                long pCreate = 0L, pSet = 0L, pWait = 0L, pClose = 0L;
                if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
                    try {
                        SharedLibrary k32 = Library.loadNative(HighResPacer.class, "kernel32", "kernel32.dll");
                        pCreate = k32.getFunctionAddress("CreateWaitableTimerExW");
                        pSet = k32.getFunctionAddress("SetWaitableTimer");
                        pWait = k32.getFunctionAddress("WaitForSingleObject");
                        pClose = k32.getFunctionAddress("CloseHandle");
                        ok = pCreate != 0L && pSet != 0L && pWait != 0L && pClose != 0L;
                    } catch (Throwable ignored) {
                        ok = false;
                    }
                }
                AVAILABLE = ok;
                CREATE_WAITABLE_TIMER_EX_W = pCreate;
                SET_WAITABLE_TIMER = pSet;
                WAIT_FOR_SINGLE_OBJECT = pWait;
                CLOSE_HANDLE = pClose;
            }
        }

        private long handle;
        private LongBuffer dueTime;
        private long dueTimeAddress;

        private WindowsWaitableTimerPacer(long handle) {
            this.handle = handle;
            this.dueTime = MemoryUtil.memAllocLong(1);
            this.dueTimeAddress = MemoryUtil.memAddress(this.dueTime);
        }

        static HighResPacer tryOpen() {
            if (!Kernel32Holder.AVAILABLE) {
                return null;
            }
            try {
                long handle = JNI.invokePPP(0L, 0L,
                        CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, TIMER_ALL_ACCESS,
                        Kernel32Holder.CREATE_WAITABLE_TIMER_EX_W);
                if (handle == 0L) {
                    return null;
                }
                try {
                    return new WindowsWaitableTimerPacer(handle);
                } catch (Throwable t) {
                    JNI.invokePI(handle, Kernel32Holder.CLOSE_HANDLE);
                    return null;
                }
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static final long KERNEL_QUANTUM_GUARD_NANOS = 500_000L;

        @Override
        public void waitUntil(long deadlineNanos, BooleanSupplier stopping) {
            long h = handle;
            if (h == 0L || stopping.getAsBoolean()) {
                return;
            }
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= EARLY_TOLERANCE_NANOS) {
                return;
            }
            if (remaining > KERNEL_QUANTUM_GUARD_NANOS) {
                long clampedNs = Math.min(remaining, MAX_SINGLE_WAIT_NANOS);
                // Negative relative time in 100ns units
                dueTime.put(0, -Math.max(1L, clampedNs / 100L));
                int ok = JNI.invokePPPPI(h, dueTimeAddress, 0, 0L, 0L, 0, Kernel32Holder.SET_WAITABLE_TIMER);
                if (ok != 0) {
                    JNI.invokePI(h, WAIT_SAFETY_TIMEOUT_MS, Kernel32Holder.WAIT_FOR_SINGLE_OBJECT);
                } else {
                    ParkPacer.INSTANCE.waitUntil(deadlineNanos, stopping);
                    return;
                }
                remaining = deadlineNanos - System.nanoTime();
            }
            // If the waitable timer woke slightly early (< 500us remaining), finish the short tail
            // without re-arming a second kernel quantum so we neither poll early nor double-sleep.
            while (!stopping.getAsBoolean()
                    && remaining > EARLY_TOLERANCE_NANOS
                    && remaining <= KERNEL_QUANTUM_GUARD_NANOS) {
                Thread.onSpinWait();
                remaining = deadlineNanos - System.nanoTime();
            }
        }

        @Override
        public void close() {
            long h = handle;
            handle = 0L;
            if (dueTime != null) {
                MemoryUtil.memFree(dueTime);
                dueTime = null;
                dueTimeAddress = 0L;
            }
            if (h != 0L) {
                JNI.invokePI(h, Kernel32Holder.CLOSE_HANDLE);
            }
        }
    }
}
