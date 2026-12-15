package bms.player.beatoraja.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.lwjgl.system.JNI;
import org.lwjgl.system.Library;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.system.windows.Kernel32;

/**
 * Zero-DLL 64-bit Windows Core Audio WASAPI COM implementation of WasapiBackend using pure LWJGL3 JNI.
 *
 * Strictly lazy-loaded via getOrCreate() (never loads native libraries in static initializers).
 * Hot-path render loop calls (WaitForMultipleObjects, GetCurrentPadding, GetBuffer, sample write,
 * ReleaseBuffer, SetEvent) use direct LWJGL3 JNI + pre-allocated off-heap buffers with zero allocations.
 */
final class WindowsWasapiNativeBackend implements WasapiBackend {
    private static final int COINIT_MULTITHREADED = 0x0;
    private static final int CLSCTX_ALL = 23;
    private static final int E_RENDER = 0;
    private static final int E_CONSOLE = 0;
    private static final int DEVICE_STATE_ACTIVE = 1;
    private static final int STGM_READ = 0;
    private static final int VT_LPWSTR = 31;

    private static final int AUDCLNT_SHAREMODE_SHARED = 0;
    private static final int AUDCLNT_SHAREMODE_EXCLUSIVE = 1;
    private static final int AUDCLNT_STREAMFLAGS_EVENTCALLBACK = 0x00040000;

    private static final int WAIT_OBJECT_0 = 0x00000000;
    private static final int WAIT_TIMEOUT = 0x00000102;
    private static final int AVRT_PRIORITY_CRITICAL = 2;

    // GUIDs in Windows little-endian binary layout (16 bytes)
    // CLSID_MMDeviceEnumerator = {BCDE0395-E52F-467C-8E3D-C4579291692E}
    private static final byte[] CLSID_MMDEVICE_ENUMERATOR = guid(
            0xBCDE0395, 0xE52F, 0x467C, 0x8E, 0x3D, 0xC4, 0x57, 0x92, 0x91, 0x69, 0x2E);
    // IID_IMMDeviceEnumerator = {A95664D2-9614-4F35-A746-DE8DB63617E6}
    private static final byte[] IID_IMMDEVICE_ENUMERATOR = guid(
            0xA95664D2, 0x9614, 0x4F35, 0xA7, 0x46, 0xDE, 0x8D, 0xB6, 0x36, 0x17, 0xE6);
    // IID_IAudioClient = {1CB9AD4C-DBFA-4C32-B178-C2F568A703B2}
    private static final byte[] IID_IAUDIO_CLIENT = guid(
            0x1CB9AD4C, 0xDBFA, 0x4C32, 0xB1, 0x78, 0xC2, 0xF5, 0x68, 0xA7, 0x03, 0xB2);
    // IID_IAudioClient3 = {7ED4EE07-8E67-4CD4-8C1A-2B7A5987AD42}
    private static final byte[] IID_IAUDIO_CLIENT3 = guid(
            0x7ED4EE07, 0x8E67, 0x4CD4, 0x8C, 0x1A, 0x2B, 0x7A, 0x59, 0x87, 0xAD, 0x42);
    // IID_IAudioRenderClient = {F294ACFC-3146-4483-A7BF-ADDCA7C260E2}
    private static final byte[] IID_IAUDIO_RENDER_CLIENT = guid(
            0xF294ACFC, 0x3146, 0x4483, 0xA7, 0xBF, 0xAD, 0xDC, 0xA7, 0xC2, 0x60, 0xE2);
    // PKEY_Device_FriendlyName = {A45C254E-DF1C-4EFD-8020-67D146A850E0}, pid=14
    private static final byte[] PKEY_FRIENDLY_NAME_GUID = guid(
            0xA45C254E, 0xDF1C, 0x4EFD, 0x80, 0x20, 0x67, 0xD1, 0x46, 0xA8, 0x50, 0xE0);
    private static final int PKEY_FRIENDLY_NAME_PID = 14;

    private static volatile WindowsWasapiNativeBackend cachedInstance;
    private static volatile boolean cachedInitAttempted;

    private final SharedLibrary ole32;
    private final SharedLibrary avrt; // optional
    private final long fnCoInitializeEx;
    private final long fnCoUninitialize;
    private final long fnCoCreateInstance;
    private final long fnCoTaskMemFree;
    private final long fnPropVariantClear;
    private final long fnCreateEventW;
    private final long fnSetEvent;
    private final long fnWaitForMultipleObjects;
    private final long fnCloseHandle;
    private final long fnAvSetMmThreadCharacteristicsW;
    private final long fnAvSetMmThreadPriority;
    private final long fnAvRevertMmThreadCharacteristics;

    static WindowsWasapiNativeBackend getOrCreate() {
        if (cachedInitAttempted) {
            return cachedInstance;
        }
        synchronized (WindowsWasapiNativeBackend.class) {
            if (!cachedInitAttempted) {
                cachedInstance = create();
                cachedInitAttempted = true;
            }
            return cachedInstance;
        }
    }

    static WindowsWasapiNativeBackend create() {
        if (!System.getProperty("os.name", "").startsWith("Windows")) {
            return null;
        }
        if (org.lwjgl.system.Pointer.POINTER_SIZE != 8 || ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN) {
            Logger.getGlobal().warning("Windows WASAPI disabled: 64-bit little-endian Win32 ABI required");
            return null;
        }
        try {
            return new WindowsWasapiNativeBackend();
        } catch (RuntimeException | LinkageError error) {
            Logger.getGlobal().log(Level.WARNING, "Windows WASAPI native libraries unavailable; falling back to PortAudio", error);
            return null;
        }
    }

    private WindowsWasapiNativeBackend() {
        this.ole32 = Library.loadNative(WindowsWasapiNativeBackend.class, "org.lwjgl", "ole32");
        SharedLibrary k32 = Kernel32.getLibrary();
        this.fnCoInitializeEx = requireFunction(ole32, "CoInitializeEx");
        this.fnCoUninitialize = requireFunction(ole32, "CoUninitialize");
        this.fnCoCreateInstance = requireFunction(ole32, "CoCreateInstance");
        this.fnCoTaskMemFree = requireFunction(ole32, "CoTaskMemFree");
        this.fnPropVariantClear = requireFunction(ole32, "PropVariantClear");
        this.fnCreateEventW = requireFunction(k32, "CreateEventW");
        this.fnSetEvent = requireFunction(k32, "SetEvent");
        this.fnWaitForMultipleObjects = requireFunction(k32, "WaitForMultipleObjects");
        this.fnCloseHandle = requireFunction(k32, "CloseHandle");

        SharedLibrary loadedAvrt = null;
        long setMm = 0L, setMmPrio = 0L, revMm = 0L;
        try {
            loadedAvrt = Library.loadNative(WindowsWasapiNativeBackend.class, "org.lwjgl", "avrt");
            setMm = loadedAvrt.getFunctionAddress("AvSetMmThreadCharacteristicsW");
            setMmPrio = loadedAvrt.getFunctionAddress("AvSetMmThreadPriority");
            revMm = loadedAvrt.getFunctionAddress("AvRevertMmThreadCharacteristics");
        } catch (Throwable ignored) {
            loadedAvrt = null;
            setMm = 0L;
            setMmPrio = 0L;
            revMm = 0L;
        }
        this.avrt = loadedAvrt;
        this.fnAvSetMmThreadCharacteristicsW = setMm;
        this.fnAvSetMmThreadPriority = setMmPrio;
        this.fnAvRevertMmThreadCharacteristics = revMm;
    }

    @Override
    public SessionContext beginThreadSession() {
        int coHr = JNI.callPI(0L, COINIT_MULTITHREADED, fnCoInitializeEx);
        boolean shouldUninit = (coHr == S_OK || coHr == S_FALSE);
        if (!shouldUninit && coHr != RPC_E_CHANGED_MODE) {
            throw new IllegalStateException("CoInitializeEx(COINIT_MULTITHREADED) failed hr=" + WasapiBackend.formatHr(coHr));
        }

        long hStop = 0L;
        long hAudio = 0L;
        long mmcssHandle = 0L;
        long enumerator = 0L;
        ByteBuffer handlesBuf = null;
        ByteBuffer scratchInt = null;
        ByteBuffer scratchPtr = null;
        ByteBuffer wfxBuf = null;
        boolean ok = false;
        try {
            // Stop event: manual-reset (1), initially non-signaled (0)
            hStop = JNI.callPPP(0L, 1, 0, 0L, fnCreateEventW);
            // Audio event: auto-reset (0), initially non-signaled (0)
            hAudio = JNI.callPPP(0L, 0, 0, 0L, fnCreateEventW);
            if (hStop == 0L || hAudio == 0L) {
                throw new IllegalStateException("CreateEventW failed for WASAPI session");
            }

            if (fnAvSetMmThreadCharacteristicsW != 0L && fnAvRevertMmThreadCharacteristics != 0L) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    ByteBuffer taskName = stack.UTF16("Pro Audio");
                    ByteBuffer taskIndex = stack.calloc(4).order(ByteOrder.nativeOrder());
                    mmcssHandle = JNI.callPPP(MemoryUtil.memAddress(taskName), MemoryUtil.memAddress(taskIndex),
                            fnAvSetMmThreadCharacteristicsW);
                }
                if (mmcssHandle != 0L && fnAvSetMmThreadPriority != 0L) {
                    // Best-effort elevation to AVRT_PRIORITY_CRITICAL (2); keep Pro Audio registration on failure.
                    JNI.callPI(mmcssHandle, AVRT_PRIORITY_CRITICAL, fnAvSetMmThreadPriority);
                }
            }

            try (MemoryStack stack = MemoryStack.stackPush()) {
                long clsidAddr = pushBytes(stack, CLSID_MMDEVICE_ENUMERATOR);
                long iidAddr = pushBytes(stack, IID_IMMDEVICE_ENUMERATOR);
                ByteBuffer ppv = stack.calloc(8).order(ByteOrder.nativeOrder());
                int hr = JNI.callPPPPI(clsidAddr, 0L, CLSCTX_ALL, iidAddr, MemoryUtil.memAddress(ppv),
                        fnCoCreateInstance);
                if (hr < 0) {
                    throw new IllegalStateException("CoCreateInstance(MMDeviceEnumerator) failed hr="
                            + WasapiBackend.formatHr(hr));
                }
                enumerator = ppv.getLong(0);
            }

            handlesBuf = MemoryUtil.memAlloc(16).order(ByteOrder.nativeOrder());
            handlesBuf.putLong(0, hStop);
            handlesBuf.putLong(8, hAudio);
            scratchInt = MemoryUtil.memCalloc(4).order(ByteOrder.nativeOrder());
            scratchPtr = MemoryUtil.memCalloc(8).order(ByteOrder.nativeOrder());
            wfxBuf = MemoryUtil.memCalloc(WasapiSampleConverter.WAVEFORMATEXTENSIBLE_SIZE).order(ByteOrder.nativeOrder());

            NativeSession session = new NativeSession(shouldUninit, hStop, hAudio, mmcssHandle, enumerator,
                    handlesBuf, scratchInt, scratchPtr, wfxBuf);
            ok = true;
            return session;
        } finally {
            if (!ok) {
                if (enumerator != 0L) comRelease(enumerator);
                if (mmcssHandle != 0L && fnAvRevertMmThreadCharacteristics != 0L) {
                    JNI.callPI(mmcssHandle, fnAvRevertMmThreadCharacteristics);
                }
                if (hAudio != 0L) JNI.callPI(hAudio, fnCloseHandle);
                if (hStop != 0L) JNI.callPI(hStop, fnCloseHandle);
                if (handlesBuf != null) MemoryUtil.memFree(handlesBuf);
                if (scratchInt != null) MemoryUtil.memFree(scratchInt);
                if (scratchPtr != null) MemoryUtil.memFree(scratchPtr);
                if (wfxBuf != null) MemoryUtil.memFree(wfxBuf);
                if (shouldUninit) JNI.callV(fnCoUninitialize);
            }
        }
    }

    @Override
    public List<WasapiConfig.EndpointInfo> enumerateRenderEndpoints(SessionContext ctx) {
        NativeSession session = (NativeSession) ctx;
        List<WasapiConfig.EndpointInfo> result = new ArrayList<>();
        String defaultId = null;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer ptrOut = stack.calloc(8).order(ByteOrder.nativeOrder());
            long ptrOutAddr = MemoryUtil.memAddress(ptrOut);

            // IMMDeviceEnumerator::GetDefaultAudioEndpoint (vtable 4)
            int defHr = JNI.callPPI(session.enumerator, E_RENDER, E_CONSOLE, ptrOutAddr,
                    vtableFn(session.enumerator, 4));
            if (defHr >= 0) {
                long defDev = ptrOut.getLong(0);
                if (defDev != 0L) {
                    try {
                        defaultId = readDeviceId(defDev, stack);
                    } finally {
                        comRelease(defDev);
                    }
                }
            }

            // IMMDeviceEnumerator::EnumAudioEndpoints (vtable 3)
            ptrOut.putLong(0, 0L);
            int enumHr = JNI.callPPI(session.enumerator, E_RENDER, DEVICE_STATE_ACTIVE, ptrOutAddr,
                    vtableFn(session.enumerator, 3));
            if (enumHr < 0) return result;
            long collection = ptrOut.getLong(0);
            if (collection == 0L) return result;
            try {
                ByteBuffer countBuf = stack.calloc(4).order(ByteOrder.nativeOrder());
                // IMMDeviceCollection::GetCount (vtable 3)
                if (JNI.callPPI(collection, MemoryUtil.memAddress(countBuf), vtableFn(collection, 3)) < 0) {
                    return result;
                }
                int count = countBuf.getInt(0);
                for (int i = 0; i < count; i++) {
                    ptrOut.putLong(0, 0L);
                    // IMMDeviceCollection::Item (vtable 4)
                    if (JNI.callPPI(collection, i, ptrOutAddr, vtableFn(collection, 4)) < 0) continue;
                    long dev = ptrOut.getLong(0);
                    if (dev == 0L) continue;
                    try {
                        String id = readDeviceId(dev, stack);
                        String name = readFriendlyName(dev, stack);
                        if (id != null && !id.isBlank()) {
                            result.add(new WasapiConfig.EndpointInfo(id, name != null ? name : "",
                                    id.equals(defaultId)));
                        }
                    } finally {
                        comRelease(dev);
                    }
                }
            } finally {
                comRelease(collection);
            }
        }
        return result;
    }

    @Override
    public ClientHandle activateAudioClient(SessionContext ctx, String endpointId) {
        NativeSession session = (NativeSession) ctx;
        if (endpointId == null || endpointId.isBlank()) return null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer idUtf16 = stack.UTF16(endpointId);
            ByteBuffer ptrOut = stack.calloc(8).order(ByteOrder.nativeOrder());
            long ptrOutAddr = MemoryUtil.memAddress(ptrOut);
            // IMMDeviceEnumerator::GetDevice (vtable 5)
            int hr = JNI.callPPPI(session.enumerator, MemoryUtil.memAddress(idUtf16), ptrOutAddr,
                    vtableFn(session.enumerator, 5));
            if (hr < 0) return null;
            long device = ptrOut.getLong(0);
            if (device == 0L) return null;
            try {
                long iidAcAddr = pushBytes(stack, IID_IAUDIO_CLIENT);
                ptrOut.putLong(0, 0L);
                // IMMDevice::Activate (vtable 3): (this, REFIID, DWORD dwClsCtx, PROPVARIANT*, void**)
                int actHr = JNI.callPPPPI(device, iidAcAddr, CLSCTX_ALL, 0L, ptrOutAddr, vtableFn(device, 3));
                if (actHr < 0) return null;
                long audioClient = ptrOut.getLong(0);
                if (audioClient == 0L) return null;

                // Optional QueryInterface for IAudioClient3 (vtable 0)
                long audioClient3 = 0L;
                long iidAc3Addr = pushBytes(stack, IID_IAUDIO_CLIENT3);
                ptrOut.putLong(0, 0L);
                if (JNI.callPPPI(audioClient, iidAc3Addr, ptrOutAddr, vtableFn(audioClient, 0)) >= 0) {
                    audioClient3 = ptrOut.getLong(0);
                }
                return new NativeClientHandle(session, audioClient, audioClient3);
            } finally {
                comRelease(device);
            }
        }
    }

    private String readDeviceId(long device, MemoryStack stack) {
        ByteBuffer strPtrOut = stack.calloc(8).order(ByteOrder.nativeOrder());
        // IMMDevice::GetId (vtable 5)
        if (JNI.callPPI(device, MemoryUtil.memAddress(strPtrOut), vtableFn(device, 5)) < 0) return null;
        long strPtr = strPtrOut.getLong(0);
        if (strPtr == 0L) return null;
        try {
            return MemoryUtil.memUTF16(strPtr);
        } finally {
            JNI.callPV(strPtr, fnCoTaskMemFree);
        }
    }

    private String readFriendlyName(long device, MemoryStack stack) {
        ByteBuffer storePtrOut = stack.calloc(8).order(ByteOrder.nativeOrder());
        // IMMDevice::OpenPropertyStore (vtable 4)
        if (JNI.callPPI(device, STGM_READ, MemoryUtil.memAddress(storePtrOut), vtableFn(device, 4)) < 0) {
            return null;
        }
        long store = storePtrOut.getLong(0);
        if (store == 0L) return null;
        try {
            ByteBuffer pkey = stack.calloc(20).order(ByteOrder.nativeOrder());
            for (int i = 0; i < 16; i++) pkey.put(i, PKEY_FRIENDLY_NAME_GUID[i]);
            pkey.putInt(16, PKEY_FRIENDLY_NAME_PID);
            ByteBuffer propVar = stack.calloc(24).order(ByteOrder.nativeOrder());
            long pvAddr = MemoryUtil.memAddress(propVar);
            // IPropertyStore::GetValue (vtable 5)
            int hr = JNI.callPPPI(store, MemoryUtil.memAddress(pkey), pvAddr, vtableFn(store, 5));
            if (hr < 0) return null;
            try {
                int vt = propVar.getShort(0) & 0xFFFF;
                long valPtr = propVar.getLong(8);
                if (vt == VT_LPWSTR && valPtr != 0L) {
                    return MemoryUtil.memUTF16(valPtr);
                }
                return null;
            } finally {
                JNI.callPI(pvAddr, fnPropVariantClear);
            }
        } finally {
            comRelease(store);
        }
    }

    private final class NativeSession implements SessionContext {
        private final boolean shouldUninitCom;
        private final Object eventLock = new Object();
        private boolean closed;
        private boolean eventsClosed;
        private long hStopEvent;
        private long hAudioEvent;
        private long mmcssHandle;
        private long enumerator;
        private ByteBuffer handlesBuf;
        private ByteBuffer scratchInt;
        private ByteBuffer scratchPtr;
        private ByteBuffer wfxBuf;

        NativeSession(boolean shouldUninitCom, long hStopEvent, long hAudioEvent, long mmcssHandle,
                long enumerator, ByteBuffer handlesBuf, ByteBuffer scratchInt,
                ByteBuffer scratchPtr, ByteBuffer wfxBuf) {
            this.shouldUninitCom = shouldUninitCom;
            this.hStopEvent = hStopEvent;
            this.hAudioEvent = hAudioEvent;
            this.mmcssHandle = mmcssHandle;
            this.enumerator = enumerator;
            this.handlesBuf = handlesBuf;
            this.scratchInt = scratchInt;
            this.scratchPtr = scratchPtr;
            this.wfxBuf = wfxBuf;
        }

        @Override
        public boolean isMmcssProAudioActive() {
            return mmcssHandle != 0L;
        }

        @Override
        public void signalStop() {
            synchronized (eventLock) {
                if (!eventsClosed && hStopEvent != 0L) {
                    JNI.callPI(hStopEvent, fnSetEvent);
                }
            }
        }

        @Override
        public WaitOutcome waitNext(long timeoutMs) {
            // Win64 ABI: DWORD nCount (ECX), const HANDLE* lpHandles (RDX), BOOL bWaitAll (R8D), DWORD dwMilliseconds (R9D)
            int res = JNI.callJI(2, MemoryUtil.memAddress(handlesBuf), 0, (int) Math.max(1L, timeoutMs),
                    fnWaitForMultipleObjects);
            if (res == WAIT_OBJECT_0) return WaitOutcome.STOP_REQUESTED;
            if (res == WAIT_OBJECT_0 + 1) return WaitOutcome.AUDIO_READY;
            if (res == WAIT_TIMEOUT) return WaitOutcome.TIMEOUT;
            return WaitOutcome.ERROR;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (enumerator != 0L) {
                comRelease(enumerator);
                enumerator = 0L;
            }
            if (mmcssHandle != 0L && fnAvRevertMmThreadCharacteristics != 0L) {
                JNI.callPI(mmcssHandle, fnAvRevertMmThreadCharacteristics);
                mmcssHandle = 0L;
            }
            synchronized (eventLock) {
                eventsClosed = true;
                if (hAudioEvent != 0L) {
                    JNI.callPI(hAudioEvent, fnCloseHandle);
                    hAudioEvent = 0L;
                }
                if (hStopEvent != 0L) {
                    JNI.callPI(hStopEvent, fnCloseHandle);
                    hStopEvent = 0L;
                }
            }
            if (handlesBuf != null) { MemoryUtil.memFree(handlesBuf); handlesBuf = null; }
            if (scratchInt != null) { MemoryUtil.memFree(scratchInt); scratchInt = null; }
            if (scratchPtr != null) { MemoryUtil.memFree(scratchPtr); scratchPtr = null; }
            if (wfxBuf != null) { MemoryUtil.memFree(wfxBuf); wfxBuf = null; }
            if (shouldUninitCom) {
                JNI.callV(fnCoUninitialize);
            }
        }
    }

    private final class NativeClientHandle implements ClientHandle {
        private final NativeSession session;
        private long audioClient;
        private long audioClient3;
        private long mixFormatPtr; // CoTaskMemFree'd on close()
        private int negotiatedChannels = 2;
        private WasapiSampleFormat negotiatedFormat;

        NativeClientHandle(NativeSession session, long audioClient, long audioClient3) {
            this.session = session;
            this.audioClient = audioClient;
            this.audioClient3 = audioClient3;
        }

        @Override
        public DevicePeriods getDevicePeriods() {
            if (audioClient == 0L) return null;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer defBuf = stack.calloc(8).order(ByteOrder.nativeOrder());
                ByteBuffer minBuf = stack.calloc(8).order(ByteOrder.nativeOrder());
                // IAudioClient::GetDevicePeriod (vtable 9)
                int hr = JNI.callPPPI(audioClient, MemoryUtil.memAddress(defBuf), MemoryUtil.memAddress(minBuf),
                        vtableFn(audioClient, 9));
                if (hr < 0) return null;
                return new DevicePeriods(defBuf.getLong(0), minBuf.getLong(0));
            }
        }

        @Override
        public SharedPeriodInfo querySharedEnginePeriod() {
            if (audioClient == 0L) return null;
            ensureMixFormatLoaded();
            if (mixFormatPtr == 0L) return null;
            // Read 18-byte WAVEFORMATEX header first so plain 18-byte formats are never over-read.
            ByteBuffer header = MemoryUtil.memByteBuffer(mixFormatPtr, 18).order(ByteOrder.LITTLE_ENDIAN);
            int cbSize = header.getShort(16) & 0xFFFF;
            int viewBytes = Math.min(18 + cbSize, 256);
            ByteBuffer view = MemoryUtil.memByteBuffer(mixFormatPtr, viewBytes).order(ByteOrder.LITTLE_ENDIAN);
            WasapiSampleConverter.ParsedFormat parsed = WasapiSampleConverter.parseStereoWaveFormat(view);
            if (parsed == null) return null;
            negotiatedChannels = parsed.channels();
            negotiatedFormat = parsed.sampleFormat();

            if (audioClient3 == 0L) return null;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer defF = stack.calloc(4).order(ByteOrder.nativeOrder());
                ByteBuffer fundF = stack.calloc(4).order(ByteOrder.nativeOrder());
                ByteBuffer minF = stack.calloc(4).order(ByteOrder.nativeOrder());
                ByteBuffer maxF = stack.calloc(4).order(ByteOrder.nativeOrder());
                // IAudioClient3::GetSharedModeEnginePeriod (vtable 18): 6 pointer args
                int hr = JNI.callPPPPPPI(
                        audioClient3,
                        mixFormatPtr,
                        MemoryUtil.memAddress(defF),
                        MemoryUtil.memAddress(fundF),
                        MemoryUtil.memAddress(minF),
                        MemoryUtil.memAddress(maxF),
                        vtableFn(audioClient3, 18));
                if (hr < 0) return null;
                return new SharedPeriodInfo(
                        parsed.sampleRate(),
                        parsed.channels(),
                        parsed.channelMask(),
                        parsed.sampleFormat(),
                        defF.getInt(0),
                        fundF.getInt(0),
                        minF.getInt(0),
                        maxF.getInt(0));
            }
        }

        private void ensureMixFormatLoaded() {
            if (mixFormatPtr != 0L || audioClient == 0L) return;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer ptrOut = stack.calloc(8).order(ByteOrder.nativeOrder());
                // IAudioClient::GetMixFormat (vtable 8)
                int hr = JNI.callPPI(audioClient, MemoryUtil.memAddress(ptrOut), vtableFn(audioClient, 8));
                if (hr >= 0) {
                    mixFormatPtr = ptrOut.getLong(0);
                }
            }
        }

        @Override
        public boolean isExclusiveFormatSupported(int sampleRate, int channels, WasapiSampleFormat format) {
            if (audioClient == 0L) return false;
            WasapiSampleConverter.writeWaveFormatExtensible(session.wfxBuf, sampleRate, channels, format);
            // IAudioClient::IsFormatSupported (vtable 7): (this, ShareMode, pFormat, ppClosestMatch=NULL)
            int hr = JNI.callPPPI(audioClient, AUDCLNT_SHAREMODE_EXCLUSIVE,
                    MemoryUtil.memAddress(session.wfxBuf), 0L, vtableFn(audioClient, 7));
            return hr == S_OK;
        }

        @Override
        public int initializeExclusive(int sampleRate, int channels, WasapiSampleFormat format,
                long bufferHns, long periodHns) {
            if (audioClient == 0L) return -1;
            negotiatedChannels = channels;
            negotiatedFormat = format;
            WasapiSampleConverter.writeWaveFormatExtensible(session.wfxBuf, sampleRate, channels, format);
            // IAudioClient::Initialize (vtable 3) on Win64 ABI:
            // (void* this, int ShareMode, int StreamFlags, int64 hnsBuffer, int64 hnsPeriod, void* pFormat, void* pGuid)
            return JNI.callPPPPPI(
                    audioClient,
                    AUDCLNT_SHAREMODE_EXCLUSIVE,
                    AUDCLNT_STREAMFLAGS_EVENTCALLBACK,
                    bufferHns,
                    periodHns,
                    MemoryUtil.memAddress(session.wfxBuf),
                    0L,
                    vtableFn(audioClient, 3));
        }

        @Override
        public int initializeSharedLowLatency(int periodFrames) {
            if (audioClient3 == 0L || mixFormatPtr == 0L) return -1;
            // IAudioClient3::InitializeSharedAudioStream (vtable 20):
            // (this, DWORD StreamFlags, UINT32 PeriodInFrames, WAVEFORMATEX* pFormat, GUID* AudioSessionGuid)
            return JNI.callPPPI(audioClient3, AUDCLNT_STREAMFLAGS_EVENTCALLBACK, periodFrames,
                    mixFormatPtr, 0L, vtableFn(audioClient3, 20));
        }

        @Override
        public int getBufferSize() {
            if (audioClient == 0L) return -1;
            // IAudioClient::GetBufferSize (vtable 4)
            int hr = JNI.callPPI(audioClient, MemoryUtil.memAddress(session.scratchInt), vtableFn(audioClient, 4));
            return hr >= 0 ? session.scratchInt.getInt(0) : hr;
        }

        @Override
        public long getStreamLatencyHns() {
            if (audioClient == 0L) return -1L;
            // IAudioClient::GetStreamLatency (vtable 5)
            int hr = JNI.callPPI(audioClient, MemoryUtil.memAddress(session.scratchPtr), vtableFn(audioClient, 5));
            return hr >= 0 ? session.scratchPtr.getLong(0) : -1L;
        }

        @Override
        public int setEventHandle(SessionContext ctx) {
            if (audioClient == 0L) return -1;
            NativeSession ns = (NativeSession) ctx;
            // IAudioClient::SetEventHandle (vtable 13)
            return JNI.callPPI(audioClient, ns.hAudioEvent, vtableFn(audioClient, 13));
        }

        @Override
        public int getCurrentPadding() {
            if (audioClient == 0L) return -1;
            // Hot-path: IAudioClient::GetCurrentPadding (vtable 6)
            int hr = JNI.callPPI(audioClient, MemoryUtil.memAddress(session.scratchInt), vtableFn(audioClient, 6));
            return hr >= 0 ? session.scratchInt.getInt(0) : hr;
        }

        @Override
        public RenderClientHandle getRenderClient() {
            if (audioClient == 0L || negotiatedFormat == null) return null;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long iidAddr = pushBytes(stack, IID_IAUDIO_RENDER_CLIENT);
                ByteBuffer ptrOut = stack.calloc(8).order(ByteOrder.nativeOrder());
                // IAudioClient::GetService (vtable 14)
                int hr = JNI.callPPPI(audioClient, iidAddr, MemoryUtil.memAddress(ptrOut), vtableFn(audioClient, 14));
                if (hr < 0) return null;
                long rc = ptrOut.getLong(0);
                if (rc == 0L) return null;
                return new NativeRenderClientHandle(session, rc, negotiatedFormat.bytesPerFrame(negotiatedChannels));
            }
        }

        @Override
        public int start() {
            return audioClient != 0L ? JNI.callPI(audioClient, vtableFn(audioClient, 10)) : -1;
        }

        @Override
        public int stop() {
            return audioClient != 0L ? JNI.callPI(audioClient, vtableFn(audioClient, 11)) : -1;
        }

        @Override
        public int reset() {
            return audioClient != 0L ? JNI.callPI(audioClient, vtableFn(audioClient, 12)) : -1;
        }

        @Override
        public void close() {
            if (mixFormatPtr != 0L) {
                JNI.callPV(mixFormatPtr, fnCoTaskMemFree);
                mixFormatPtr = 0L;
            }
            if (audioClient3 != 0L) {
                comRelease(audioClient3);
                audioClient3 = 0L;
            }
            if (audioClient != 0L) {
                comRelease(audioClient);
                audioClient = 0L;
            }
        }
    }

    private static final class NativeRenderClientHandle implements RenderClientHandle {
        private final NativeSession session;
        private long renderClient;
        private final int bytesPerFrame;
        private final long fnGetBuffer;
        private final long fnReleaseBuffer;
        private long acquiredPtr;
        private int acquiredCapacityBytes;

        NativeRenderClientHandle(NativeSession session, long renderClient, int bytesPerFrame) {
            this.session = session;
            this.renderClient = renderClient;
            this.bytesPerFrame = bytesPerFrame;
            this.fnGetBuffer = vtableFn(renderClient, 3);
            this.fnReleaseBuffer = vtableFn(renderClient, 4);
        }

        @Override
        public int acquireBuffer(int frames) {
            acquiredPtr = 0L;
            acquiredCapacityBytes = 0;
            if (renderClient == 0L || frames <= 0 || frames > Integer.MAX_VALUE / bytesPerFrame) {
                return -1;
            }
            session.scratchPtr.putLong(0, 0L);
            // Hot-path: IAudioRenderClient::GetBuffer (vtable 3), zero Java allocations.
            int hr = JNI.callPPI(renderClient, frames, MemoryUtil.memAddress(session.scratchPtr), fnGetBuffer);
            if (hr < 0) {
                return hr;
            }
            long dataPtr = session.scratchPtr.getLong(0);
            if (dataPtr == 0L) {
                return -1;
            }
            acquiredPtr = dataPtr;
            acquiredCapacityBytes = frames * bytesPerFrame;
            return hr;
        }

        @Override
        public void writeAcquiredStereo(float[] interleavedStereo, int frames, WasapiSampleFormat format) {
            if (frames <= 0) return;
            int samples = frames * 2;
            int requiredBytes = frames * format.bytesPerFrame(2);
            if (acquiredPtr == 0L || requiredBytes > acquiredCapacityBytes) {
                throw new IllegalStateException("WASAPI render buffer not acquired or too small: required="
                        + requiredBytes + ", capacity=" + acquiredCapacityBytes);
            }
            if (interleavedStereo == null || interleavedStereo.length < samples) {
                throw new IllegalArgumentException("Source buffer too small: need " + samples);
            }
            long addr = acquiredPtr;
            switch (format) {
                case FLOAT32 -> {
                    for (int i = 0; i < samples; i++) {
                        MemoryUtil.memPutFloat(addr, WasapiSampleConverter.sanitizeSample(interleavedStereo[i]));
                        addr += 4L;
                    }
                }
                case PCM16 -> {
                    for (int i = 0; i < samples; i++) {
                        MemoryUtil.memPutShort(addr,
                                WasapiSampleConverter.toSigned16(WasapiSampleConverter.sanitizeSample(interleavedStereo[i])));
                        addr += 2L;
                    }
                }
                case PCM24_PACKED -> {
                    for (int i = 0; i < samples; i++) {
                        int v = WasapiSampleConverter.toSigned24(WasapiSampleConverter.sanitizeSample(interleavedStereo[i]));
                        MemoryUtil.memPutByte(addr, (byte) v);
                        MemoryUtil.memPutByte(addr + 1L, (byte) (v >>> 8));
                        MemoryUtil.memPutByte(addr + 2L, (byte) (v >>> 16));
                        addr += 3L;
                    }
                }
                case PCM24_IN_32 -> {
                    for (int i = 0; i < samples; i++) {
                        int v = WasapiSampleConverter.toSigned24(WasapiSampleConverter.sanitizeSample(interleavedStereo[i]));
                        MemoryUtil.memPutInt(addr, v << 8);
                        addr += 4L;
                    }
                }
                case PCM32 -> {
                    for (int i = 0; i < samples; i++) {
                        MemoryUtil.memPutInt(addr,
                                WasapiSampleConverter.toSigned32(WasapiSampleConverter.sanitizeSample(interleavedStereo[i])));
                        addr += 4L;
                    }
                }
            }
        }

        @Override
        public int releaseBuffer(int frames, int flags) {
            acquiredPtr = 0L;
            acquiredCapacityBytes = 0;
            if (renderClient == 0L) return -1;
            // Hot-path: IAudioRenderClient::ReleaseBuffer (vtable 4)
            return JNI.callPI(renderClient, frames, flags, fnReleaseBuffer);
        }

        @Override
        public void close() {
            acquiredPtr = 0L;
            acquiredCapacityBytes = 0;
            if (renderClient != 0L) {
                comRelease(renderClient);
                renderClient = 0L;
            }
        }
    }

    private static long vtableFn(long comPtr, int index) {
        long vtable = MemoryUtil.memGetAddress(comPtr);
        return MemoryUtil.memGetAddress(vtable + (long) index * 8L);
    }

    private static void comRelease(long comPtr) {
        if (comPtr != 0L) {
            JNI.callPI(comPtr, vtableFn(comPtr, 2));
        }
    }

    private static long pushBytes(MemoryStack stack, byte[] data) {
        ByteBuffer buf = stack.malloc(data.length);
        buf.put(data).flip();
        return MemoryUtil.memAddress(buf);
    }

    private static long requireFunction(SharedLibrary lib, String name) {
        long addr = lib.getFunctionAddress(name);
        if (addr == 0L) throw new UnsatisfiedLinkError(name);
        return addr;
    }

    private static byte[] guid(int d1, int d2, int d3, int b0, int b1, int b2, int b3, int b4, int b5, int b6, int b7) {
        ByteBuffer b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(d1);
        b.putShort((short) d2);
        b.putShort((short) d3);
        b.put((byte) b0).put((byte) b1).put((byte) b2).put((byte) b3)
         .put((byte) b4).put((byte) b5).put((byte) b6).put((byte) b7);
        return b.array();
    }
}
