package bms.player.beatoraja.audio;

import java.util.List;

/**
 * Injectable boundary over Windows Core Audio COM, MMCSS, and wait events.
 * Allows deterministic headless testing of the full WindowsWasapiEngine state machine,
 * failure cleanup table, format/period negotiation, and shutdown semantics without touching
 * native libraries or audio hardware.
 */
interface WasapiBackend {
    int S_OK = 0;
    int S_FALSE = 1;
    int RPC_E_CHANGED_MODE = 0x80010106;

    int AUDCLNT_E_DEVICE_INVALIDATED = 0x88890004;
    int AUDCLNT_E_BUFFER_TOO_LARGE = 0x88890006;
    int AUDCLNT_E_OUT_OF_ORDER = 0x88890007;
    int AUDCLNT_E_UNSUPPORTED_FORMAT = 0x88890008;
    int AUDCLNT_E_DEVICE_IN_USE = 0x8889000A;
    int AUDCLNT_E_BUFFER_OPERATION_PENDING = 0x8889000B;
    int AUDCLNT_E_EXCLUSIVE_MODE_NOT_ALLOWED = 0x8889000E;
    int AUDCLNT_E_SERVICE_NOT_RUNNING = 0x88890010;
    int AUDCLNT_E_BUFFER_ERROR = 0x88890018;
    int AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED = 0x88890019;
    int AUDCLNT_E_RESOURCES_INVALIDATED = 0x88890026;

    int AUDCLNT_BUFFERFLAGS_SILENT = 0x00000002;

    enum WaitOutcome {
        AUDIO_READY,
        STOP_REQUESTED,
        TIMEOUT,
        ERROR
    }

    record DevicePeriods(long defaultPeriodHns, long minPeriodHns) { }

    record SharedPeriodInfo(
            int sampleRate,
            int channels,
            int channelMask,
            WasapiSampleFormat format,
            int defaultPeriodFrames,
            int fundamentalPeriodFrames,
            int minPeriodFrames,
            int maxPeriodFrames) { }

    interface SessionContext extends AutoCloseable {
        boolean isMmcssProAudioActive();
        /** Thread-safe stop wakeup; must remain safe if called concurrently with worker exit. */
        void signalStop();
        WaitOutcome waitNext(long timeoutMs);
        /** Must ONLY be invoked on the owning worker thread during teardown. */
        @Override void close();
    }

    interface ClientHandle extends AutoCloseable {
        DevicePeriods getDevicePeriods();
        /** Returns null if IAudioClient3 or compatible stereo mix format is unavailable. */
        SharedPeriodInfo querySharedEnginePeriod();
        boolean isExclusiveFormatSupported(int sampleRate, int channels, WasapiSampleFormat format);
        int initializeExclusive(int sampleRate, int channels, WasapiSampleFormat format,
                long bufferHns, long periodHns);
        int initializeSharedLowLatency(int periodFrames);
        int getBufferSize();
        long getStreamLatencyHns();
        int setEventHandle(SessionContext session);
        /** Returns non-negative padding frames, or negative HRESULT on failure. */
        int getCurrentPadding();
        RenderClientHandle getRenderClient();
        int start();
        int stop();
        int reset();
        @Override void close();
    }

    interface RenderClientHandle extends AutoCloseable {
        /** Acquires the next WASAPI render buffer for frames; returns HRESULT (>=0 on success). */
        int acquireBuffer(int frames);
        /** Converts and copies interleaved stereo floats into the currently acquired render buffer. */
        void writeAcquiredStereo(float[] interleavedStereo, int frames, WasapiSampleFormat format);
        int releaseBuffer(int frames, int flags);
        @Override void close();
    }

    /** Initializes worker-thread COM MTA, stop/audio events, and optional MMCSS Pro Audio boost. */
    SessionContext beginThreadSession();

    /** Enumerates active WASAPI render endpoints (id, UTF-16 friendlyName, isDefault). */
    List<WasapiConfig.EndpointInfo> enumerateRenderEndpoints(SessionContext session);

    /** Activates an IAudioClient (and optional IAudioClient3) for the exact pinned endpoint ID. */
    ClientHandle activateAudioClient(SessionContext session, String endpointId);

    static String formatHr(int hr) {
        return String.format("0x%08X", hr);
    }
}
